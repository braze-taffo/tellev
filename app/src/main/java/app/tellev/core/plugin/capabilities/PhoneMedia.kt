package app.tellev.core.plugin.capabilities

import app.tellev.core.media.MEDIA_TYPE_IMAGE
import app.tellev.core.media.MEDIA_TYPE_VIDEO
import app.tellev.core.plugin.PluginHub
import app.tellev.core.storage.DurableFileOps
import app.tellev.core.wechat.*
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*

/** A phone can share media it actually references. No caller-supplied local path is accepted. */
internal class PhoneMedia(
    private val store: WechatStore,
    private val root: Path,
    private val hub: PluginHub,
    private val checkActive: (String) -> Unit = {},
) {
    private fun WechatData.media(p: JsonObject): String? = when (p.string("kind")) {
        "savedAvatar" -> savedAvatars.getOrNull(p.number("index", -1))?.let {
            if (p["original"] == JsonPrimitive(true)) it.originalPath.ifBlank { it.path } else it.path
        }
        "call" -> videoCalls.singleOrNull { it.id == p.identifier("callId") }?.let { call ->
            val index = p.number("index", 0)
            if (p["alternate"] == JsonPrimitive(true)) call.xrayFramePaths.getOrNull(index)
            else call.framePaths.ifEmpty { listOf(call.lastFramePath) }.getOrNull(index)
        }
        "background" -> contacts.singleOrNull { it.id == p.identifier("contactId") }?.callBackgroundPath
        "self" -> userInfo.avatarPath
        "avatar" -> contacts.singleOrNull { it.id == p.identifier("contactId") }?.let {
            if (p["original"] == JsonPrimitive(true)) it.avatarOriginalPath.ifBlank { it.avatarPath } else it.avatarPath
        }
        "message" -> chats.singleOrNull { it.id == p.identifier("chatId") }?.messages
            ?.singleOrNull { it.id == p.identifier("messageId") }?.let {
                if (p["poster"] == JsonPrimitive(true)) it.posterPath else it.mediaPath
            }
        "moment" -> moments.singleOrNull { it.id == p.identifier("postId") }?.images
            ?.singleOrNull { it.id == p.identifier("imageId") }?.let {
                if (p["poster"] == JsonPrimitive(true)) it.posterPath else it.path
            }
        else -> invalid("kind")
    }

    suspend fun open(actor: String, sessionId: String, p: JsonObject): JsonObject {
        val relative = store.read(sessionId).media(p)?.takeIf { it.isNotBlank() } ?: notFound()
        return expose(actor, relative, p.string("kind") == "background")
    }

    suspend fun expose(actor: String, relative: String, background: Boolean = false): JsonObject {
        val base = root.toRealPath()
        val path = base.resolve(relative).normalize()
        val dirs = buildSet {
            add(base.resolve("user/images"))
            add(base.resolve("user/avatars"))
            // Older built-in call pages kept their chosen backgrounds in a separate folder.
            if (background && Regex("""user/call-bg/cb-[a-zA-Z0-9_-]+\.[a-zA-Z0-9]{1,8}""").matches(relative)) {
                add(base.resolve("user/call-bg"))
            }
        }
        if (path.parent !in dirs || !Files.isRegularFile(path) || path.toRealPath() != path) notFound()
        val mime = when (path.fileName.toString().substringAfterLast('.').lowercase()) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "avif" -> "image/avif"
            "bmp" -> "image/bmp"
            "heif", "heic" -> "image/heif"
            "mp4" -> "video/mp4"
            else -> notFound()
        }
        currentCoroutineContext().ensureActive()
        val desc = hub.resourceRegistry.registerExistingFile(actor, path, mime)
        return buildJsonObject {
            put("handle", desc.handle)
            put("mime", mime)
            put("size", desc.sizeBytes)
        }
    }

    private data class Asset(val relative: String, val bytes: ByteArray, val format: String) {
        val type get() = if (format == "mp4") WX_MSG_VIDEO else WX_MSG_IMAGE
    }

    private fun prepare(
        actor: String, handle: String, avatar: Boolean, allowVideo: Boolean, background: Boolean = false,
    ): Asset {
        val (descriptor, source) = hub.resourceRegistry.resolveForRead(actor, handle)
        if (descriptor.sizeBytes !in 1..TRANSFER_LIMIT.toLong()) invalid("size")
        val bytes = Files.newInputStream(source).use { it.readBounded() }
        val type = if (allowVideo && descriptor.mimeType == "video/mp4") MEDIA_TYPE_VIDEO else MEDIA_TYPE_IMAGE
        val format = when {
            background && descriptor.mimeType == "image/gif" && bytes.size >= 6 &&
                String(bytes, 0, 6, Charsets.US_ASCII) in setOf("GIF87a", "GIF89a") -> "gif"
            background && descriptor.mimeType in setOf("image/heic", "image/heif", "image/avif") && bytes.size >= 12 -> {
                when (String(bytes, 4, 8, Charsets.US_ASCII)) {
                    "ftypheic", "ftypheix", "ftypmif1", "ftypmsf1" -> "heic"
                    "ftypavif", "ftypavis" -> "avif"
                    else -> invalid("handle")
                }
            }
            else -> RoutedMediaGenerator.checkedFormat(bytes, descriptor.mimeType, type)
        }
        val prefix = when {
            background -> "user/call-bg/cb-"
            avatar -> "user/avatars/av-"
            else -> "user/images/mag-"
        }
        return Asset("$prefix${UUID.randomUUID()}.$format", bytes, format)
    }

    suspend fun setAvatar(actor: String, sessionId: String, p: JsonObject) = attach(actor, sessionId, p)

    suspend fun attach(actor: String, sessionId: String, p: JsonObject) = withContext(Dispatchers.IO) {
        val action = p.optionalString("action") ?: "avatar.set"
        val avatar = action !in setOf("call.frame", "media.attach")
        if (action == "background.clear") {
            val id = p.identifier("contactId")
            var applied = false
            store.patch(sessionId) { data ->
                p.checkRevision(versionOf(data.asRecord()))
                if (data.contact(id) == null) notFound()
                checkActive(sessionId)
                applied = true
                data.copy(contacts = data.contacts.map { if (it.id == id) it.copy(callBackgroundPath = "") else it })
            }
            if (!applied) notFound()
            return@withContext
        }
        val main = prepare(actor, p.string("handle"), avatar, action == "media.attach", action == "background.set")
        val companionKey = when (action) {
            "avatar.save", "avatar.set" -> "originalHandle"
            "call.frame" -> "alternateHandle"
            "media.attach" -> "posterHandle"
            else -> null
        }
        val other = companionKey?.let { p.optionalString(it) }?.let { prepare(actor, it, avatar, false) }
        val contactId = p.optionalString("contactId")?.let { p.identifier("contactId") }
        val task = currentCoroutineContext()
        val written = mutableListOf<Path>()
        var committed = false
        try {
            withContext(NonCancellable) {
                var found = false
                store.patch(sessionId) { current ->
                    p.checkRevision(versionOf(current.asRecord()))
                    val updated = current.attach(action, contactId, p, main, other?.relative.orEmpty())
                    task.ensureActive()
                    val base = root.toRealPath()
                    for (item in listOfNotNull(main, other)) {
                        val target = base.resolve(item.relative)
                        Files.createDirectories(target.parent)
                        if (target.parent.toRealPath() != target.parent) invalid("handle")
                        DurableFileOps.write(target, item.bytes)
                        written.add(target)
                    }
                    checkActive(sessionId)
                    task.ensureActive()
                    found = true
                    updated
                }
                if (!found) notFound()
                committed = true
            }
        } finally {
            if (!committed) for (path in written) runCatching { Files.deleteIfExists(path) }
        }
    }

    private fun WechatData.attach(
        action: String, contactId: String?, p: JsonObject, main: Asset, other: String,
    ): WechatData {
        val relative = main.relative
        return when (action) {
            "media.attach" -> when (p.string("kind")) {
                "message" -> {
                    val chat = chats.singleOrNull { it.id == p.identifier("chatId") } ?: notFound()
                    val message = chat.messages.singleOrNull { it.id == p.identifier("messageId") } ?: notFound()
                    if (message.type != main.type) invalid("mimeType")
                    val edited = message.copy(
                        mediaStatus = WX_MEDIA_DONE, mediaPath = relative, mediaFormat = main.format,
                        posterPath = other, mediaError = "",
                    )
                    copy(chats = chats.map { item ->
                        if (item.id != chat.id) item else item.copy(messages = item.messages.map {
                            if (it.id == message.id) edited else it
                        })
                    })
                }
                "moment" -> {
                    val post = moments.singleOrNull { it.id == p.identifier("postId") } ?: notFound()
                    val image = post.images.singleOrNull { it.id == p.identifier("imageId") } ?: notFound()
                    if (image.type != main.type) invalid("mimeType")
                    val edited = image.copy(
                        status = WX_MEDIA_DONE, path = relative, format = main.format, posterPath = other, error = "",
                    )
                    copy(moments = moments.map { item ->
                        if (item.id != post.id) item else item.copy(images = item.images.map {
                            if (it.id == image.id) edited else it
                        })
                    })
                }
                else -> invalid("kind")
            }
            "call.frame" -> {
                val callId = p.identifier("callId")
                val old = videoCalls.singleOrNull { it.id == callId } ?: notFound()
                val frames = old.framePaths.ifEmpty { listOf(old.lastFramePath).filter(String::isNotBlank) }
                val alternatives = List(frames.size) { old.xrayFramePaths.getOrNull(it).orEmpty() }
                copy(videoCalls = videoCalls.map {
                    if (it.id != callId) it else it.copy(
                        framePaths = frames + relative, lastFramePath = relative, xrayFramePaths = alternatives + other,
                    )
                })
            }
            "avatar.save" -> {
                val owner = contacts.firstOrNull { it.id == contactId } ?: notFound()
                copy(savedAvatars = savedAvatars + WxSavedAvatar(
                    owner.id, owner.nickname, relative, originalPath = other, prompt = p.optionalString("prompt").orEmpty(),
                ))
            }
            "background.set" -> {
                if (contacts.none { it.id == contactId }) notFound()
                copy(contacts = contacts.map { if (it.id != contactId) it else it.copy(callBackgroundPath = relative) })
            }
            "avatar.set" -> if (contactId == null) {
                if (other.isNotBlank()) invalid("originalHandle")
                copy(userInfo = userInfo.copy(avatarPath = relative))
            } else {
                if (contacts.none { it.id == contactId }) notFound()
                WechatMediaLibrary.withGeneratedAvatar(this, contactId, relative, other, p.optionalString("prompt"))
            }
            else -> invalid("action")
        }
    }
}
