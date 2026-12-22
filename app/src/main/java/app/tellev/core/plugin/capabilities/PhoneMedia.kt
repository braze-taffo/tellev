package app.tellev.core.plugin.capabilities

import app.tellev.core.media.MEDIA_TYPE_IMAGE
import app.tellev.core.plugin.PluginHub
import app.tellev.core.storage.DurableFileOps
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WechatStore
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*

/** A phone can share media it actually references. No caller-supplied local path is accepted. */
internal class PhoneMedia(
    private val store: WechatStore,
    private val root: Path,
    private val hub: PluginHub,
) {
    private fun WechatData.media(p: JsonObject): String? = when (p.string("kind")) {
        "self" -> userInfo.avatarPath
        "avatar" -> contacts.singleOrNull { it.id == p.identifier("contactId") }?.avatarPath
        "message" -> chats.singleOrNull { it.id == p.identifier("chatId") }?.messages
            ?.singleOrNull { it.id == p.identifier("messageId") }?.mediaPath
        "moment" -> moments.singleOrNull { it.id == p.identifier("postId") }?.images
            ?.singleOrNull { it.id == p.identifier("imageId") }?.path
        else -> invalid("kind")
    }

    suspend fun open(actor: String, sessionId: String, p: JsonObject): JsonObject {
        val relative = store.read(sessionId).media(p)?.takeIf { it.isNotBlank() } ?: notFound()
        val base = root.toRealPath()
        val path = base.resolve(relative).normalize()
        val dirs = setOf(base.resolve("user/images"), base.resolve("user/avatars"))
        if (path.parent !in dirs || !Files.isRegularFile(path) || path.toRealPath().parent !in dirs) notFound()
        val mime = when (path.fileName.toString().substringAfterLast('.').lowercase()) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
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

    suspend fun setAvatar(actor: String, sessionId: String, p: JsonObject) {
        val (descriptor, source) = hub.resourceRegistry.resolveForRead(actor, p.string("handle"))
        if (descriptor.sizeBytes !in 1..TRANSFER_LIMIT.toLong()) invalid("size")
        val bytes = Files.newInputStream(source).use { it.readBounded() }
        val format = RoutedMediaGenerator.checkedFormat(bytes, descriptor.mimeType, MEDIA_TYPE_IMAGE)
        val relative = "user/avatars/av-${UUID.randomUUID()}.$format"
        val target = root.resolve(relative)
        val contactId = if ("contactId" in p) p.identifier("contactId") else null
        val task = currentCoroutineContext()
        var committed = false
        store.patch(sessionId) { current ->
            p.checkRevision(versionOf(current.asRecord()))
            val updated = if (contactId == null) {
                current.copy(userInfo = current.userInfo.copy(avatarPath = relative))
            } else {
                if (current.contacts.none { it.id == contactId }) notFound()
                current.copy(contacts = current.contacts.map {
                    if (it.id == contactId) it.copy(avatarPath = relative, avatarOriginalPath = "") else it
                })
            }
            task.ensureActive()
            DurableFileOps.write(target, bytes)
            committed = true
            updated
        }
        if (!committed) notFound()
    }
}
