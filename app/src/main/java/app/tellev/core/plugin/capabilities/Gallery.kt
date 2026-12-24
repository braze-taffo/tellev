package app.tellev.core.plugin.capabilities

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.TellevGraph
import app.tellev.core.media.MediaRecord
import app.tellev.core.model.ChatSession
import app.tellev.core.plugin.*
import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.plugin.PluginPlatformConstants.Events
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.storage.StDataStore
import app.tellev.core.wechat.*
import app.tellev.core.wechat.WechatMediaLibrary.WxMediaEntry
import app.tellev.core.wechat.WechatMediaLibrary.WxStoryFloor
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

internal fun registerGallery(graph: TellevGraph) {
    val permissions = setOf(MEDIA, CHAT_READ, CHAT_WRITE, WECHAT_READ, WECHAT_WRITE)
    graph.pluginManager.registerModule(
        Services.MEDIA_LIBRARY, UiStrings.get(S.wx_media_library_title), permissions, handler = graph.gallery::perform,
    )
    // A replacement can obtain canonical records without recursively calling itself.
    graph.pluginHub.registerHostCapability(
        Services.HOST_GALLERY, { domainPermissions(Services.MEDIA_LIBRARY, it) }, graph.gallery::perform,
    )
}

/** Opaque selection key, not a file capability. Re-resolve against the live album for every read/delete. */
internal fun WxMediaEntry.galleryKey() = versionOf(JsonArray(listOf(
    sessionId, source, path, posterPath, originalPath, recordId, chatId, messageId, postId, imageId, callId, contactId,
    inUse.toString(),
).map(::JsonPrimitive)))

private fun WxMediaEntry.row(floor: Int?) = buildJsonObject {
    put("id", galleryKey())
    put("source", source)
    put("kind", kind)
    put("createdAtMillis", createdAtMillis)
    put("sessionId", sessionId)
    put("sessionTitle", sessionTitle)
    put("poster", posterPath.isNotEmpty())
    put("original", originalPath.isNotEmpty())
    if (floor != null && floor >= 0) put("floor", floor)
    for ((key, value) in listOf(
        "chatId" to chatId, "chatType" to chatType, "contactId" to contactId, "messageId" to messageId,
        "recordId" to recordId, "postId" to postId, "imageId" to imageId, "callId" to callId,
        "declare" to declare, "prompt" to prompt, "ownerName" to ownerName,
    )) if (value.isNotBlank()) put(key, value)
    if (isAvatar) {
        put("inUse", inUse)
        put("ownerIsMe", ownerIsMe)
    }
}

internal class Gallery(
    private val hub: PluginHub,
    private val store: StDataStore,
    private val phones: WechatStore,
    private val current: () -> ChatSession?,
) {
    private val repository = WechatMediaRepository(store, phones)
    private val media = PhoneMedia(phones, store.layout.root, hub)
    @Volatile private var detach: (suspend (List<MediaRecord>) -> List<MediaRecord>)? = null

    fun attach(writer: suspend (List<MediaRecord>) -> List<MediaRecord>): PluginDisposable {
        detach = writer
        return PluginDisposable { if (detach === writer) detach = null }
    }

    private fun active(id: String): ChatSession = current()?.takeIf { it.id == id }
        ?: throw PluginException("STALE_SESSION", "sessionId")

    data class Album(
        val entries: List<WxMediaEntry> = emptyList(),
        val floors: List<WxStoryFloor> = emptyList(),
        val loading: Boolean = false,
    ) {
        fun selected(keys: List<String>): Album {
            val byKey = entries.associateBy { it.galleryKey() }
            val subset = keys.distinct().mapNotNull(byKey::get)
            val byMessage = subset.filter { it.source == WechatMediaLibrary.SRC_STORY }.groupBy { it.messageId }
            return Album(subset, floors.mapNotNull { floor ->
                byMessage[floor.messageId]?.let { floor.copy(entries = it) }
            })
        }
    }

    private suspend fun load(id: String, source: String): Album {
        val session = active(id)
        if (source !in setOf("all", "story", "phone", "avatars")) invalid("source")
        val floors = if (source == "story" || source == "all") repository.floors(id, session.title) else emptyList()
        val entries = buildList {
            if (source == "phone" || source == "all") {
                addAll(WechatMediaLibrary.collectSession(phones.read(id), id, session.title))
            }
            if (source == "avatars" || source == "all") addAll(repository.avatars(id, session.title, session.characterId))
            floors.forEach { addAll(it.entries) }
        }
        active(id)
        return Album(entries, floors)
    }

    suspend fun perform(ctx: PluginCallContext, p: JsonObject): JsonObject = withContext(Dispatchers.IO) {
        val id = p.optionalString("sessionId") ?: ctx.sessionId ?: current()?.id
            ?: throw PluginException("NO_SESSION", "sessionId")
        if (ctx.sessionId != null && ctx.sessionId != id) throw PluginException("STALE_SESSION", "sessionId")
        val source = p.optionalString("source") ?: "all"
        val action = p.string("action")
        val album = load(id, source)
        fun lookup(key: String) = album.entries.singleOrNull { it.galleryKey() == key } ?: notFound()
        when (action) {
            "list" -> {
                val floor = album.floors.associate { it.messageId to it.index }
                val offset = p.number("offset", 0).takeIf { it >= 0 } ?: invalid("offset")
                val limit = p.number("limit", 50).takeIf { it in 1..200 } ?: invalid("limit")
                val rows = album.entries.drop(offset).take(limit).map { it.row(floor[it.messageId]) }
                buildJsonObject {
                    put("items", JsonArray(rows)); put("total", album.entries.size)
                    put("hasMore", offset.toLong() + rows.size < album.entries.size)
                }
            }
            "read" -> {
                val entry = lookup(p.identifier())
                val relative = when (p.optionalString("variant")) {
                    null, "media" -> entry.path
                    "original" -> entry.originalPath
                    "poster" -> entry.posterPath
                    else -> invalid("variant")
                }
                active(id)
                media.expose(ctx.callerPluginId, relative)
            }
            "delete" -> {
                if (!p.flag("confirmed")) invalid("confirmed")
                val keys = p["ids"] as? JsonArray ?: invalid("ids")
                if (keys.size !in 1..500) invalid("ids")
                val index = album.entries.associateBy { it.galleryKey() }
                val selected = keys.distinct().map { value ->
                    val key = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: invalid("ids")
                    index[key] ?: conflict()
                }
                val writer = detach
                if (writer == null && selected.any { it.source == WechatMediaLibrary.SRC_STORY }) {
                    throw PluginException("UNAVAILABLE", "story")
                }
                ensureActive()
                repository.delete(id, active(id).characterId, selected, writer)
                changed(source)
                buildJsonObject { put("ok", true); put("count", selected.size) }
            }
            else -> invalid("action")
        }
    }

    fun changed(source: String) = hub.postHostEvent(Events.MEDIA_LIBRARY_CHANGED, buildJsonObject { put("source", source) })

    /** Only local references can enter the native player. A JS page can display its own resources directly. */
    suspend fun album(actor: String, id: String, source: String): Album = withContext(Dispatchers.IO) {
        val params = buildJsonObject { put("action", "list"); put("source", source); put("sessionId", id) }
        val service = Services.MEDIA_LIBRARY
        val target = hub.resolveProviderId(service, actor)
        val native = hub.useNative(actor, service, params)
        val available = load(id, source)
        val result = if (native) available else {
            val keys = mutableListOf<String>()
            do {
                val page = JsonObject(params + mapOf("offset" to JsonPrimitive(keys.size), "limit" to JsonPrimitive(200)))
                active(id)
                val reply = hub.call(actor, service, page, id, explicitProviderPluginId = target)
                    as? JsonObject ?: invalid("items")
                val rows = reply["items"] as? JsonArray ?: invalid("items")
                if (rows.size > 200 || keys.size + rows.size > available.entries.size) invalid("items")
                keys.addAll(rows.map { (it as? JsonObject)?.identifier() ?: invalid("items") })
                val more = reply["hasMore"] == JsonPrimitive(true)
                if (more && rows.isEmpty()) invalid("hasMore")
            } while (more)
            available.selected(keys)
        }
        ensureActive()
        active(id)
        if (target != hub.resolveProviderId(service, actor) || native != hub.useNative(actor, service, params)) conflict()
        result
    }

    suspend fun delete(actor: String, id: String, source: String, entries: List<WxMediaEntry>) {
        if (entries.isEmpty()) return
        val service = Services.MEDIA_LIBRARY
        val target = hub.resolveProviderId(service, actor) ?: throw PluginServiceNotFoundException(service, actor)
        for (page in entries.map { it.galleryKey() }.distinct().chunked(500)) {
            active(id)
            if (hub.resolveProviderId(service, actor) != target) conflict()
            val result = hub.call(actor, service, buildJsonObject {
                put("action", "delete"); put("source", source); put("confirmed", true); put("sessionId", id)
                put("ids", JsonArray(page.map(::JsonPrimitive)))
            }, id, explicitProviderPluginId = target) as? JsonObject
            if (result?.get("ok") != JsonPrimitive(true)) conflict()
        }
    }
}
