package app.tellev.core.plugin.capabilities

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.plugin.*
import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.plugin.PluginPlatformConstants.Events
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.builtin.LiveChatStateBridge
import app.tellev.core.storage.StDataStore
import app.tellev.core.wechat.WechatStore
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*

internal fun registerPhoneStatus(
    manager: PluginManager,
    data: StDataStore,
    phones: WechatStore,
    live: LiveChatStateBridge,
    enabled: () -> Boolean,
) {
    val service = Services.SOCIAL_WECHAT_STATUS
    val provider = moduleId(service)
    val hub = manager.hub
    manager.registerModule(service, UiStrings.get(S.plugins_phone_status), setOf(WECHAT_READ, WECHAT_WRITE, CHAT_READ, EVENTS),
        listeners = mapOf(Events.CHAT_SESSION_DELETED to { event ->
            val id = event.sessionId
            if (!id.isNullOrBlank() && listOf(STORAGE, WECHAT_READ, WECHAT_WRITE, CHAT_READ).all {
                    hub.permissionStore.isGranted(provider, it)
                }
            ) archivePhone(data, phones, id)
        }),
    ) { ctx, p ->
        if (p["action"] == JsonPrimitive("reconcile")) return@registerModule reconcilePhones(data, phones)
        val liveId = live.current().session?.id
        if (ctx.sessionId != null && ctx.sessionId != liveId) throw PluginException("STALE_SESSION", "sessionId")
        val id = p.optionalString("sessionId") ?: ctx.sessionId ?: liveId
        if (id != null && id != liveId) throw PluginException("STALE_SESSION", "sessionId")
        val phone = id?.let { phones.read(it) }
        buildJsonObject {
            put("enabled", enabled() && selectedPhone(hub) != null)
            put("sessionId", id.orEmpty())
            put("contactCount", phone?.contacts?.size ?: 0)
            put("chatCount", phone?.chats?.size ?: 0)
            put("momentCount", phone?.moments?.size ?: 0)
            put("timeSynced", phone?.timeSynced == true)
        }
    }
}

/** File names in a legacy backup may have escaped characters. Preserve all aliases of live sessions. */
internal suspend fun reconcilePhones(data: StDataStore, phones: WechatStore): JsonObject {
    val live = data.listChatSessionSummaries().mapTo(hashSetOf()) { phones.documentKey(it.id) }
    var archived = 0
    for (id in phones.listIds()) {
        if (id == "default" || phones.documentKey(id) in live) continue
        currentCoroutineContext().ensureActive()
        phones.delete(id)
        archived++
    }
    return buildJsonObject { put("archived", archived) }
}

/** A queued deletion must not take a restored session's phone. Archives use the existing reversible trash. */
internal suspend fun archivePhone(data: StDataStore, phones: WechatStore, id: String): JsonObject {
    if (data.listChatSessionSummaries().any { phones.sameDocument(it.id, id) }) conflict()
    currentCoroutineContext().ensureActive()
    phones.delete(id)
    return buildJsonObject { put("archived", true) }
}
