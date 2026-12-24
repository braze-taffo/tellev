package app.tellev.core.plugin.capabilities

import app.tellev.core.model.ChatMessage
import app.tellev.core.plugin.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.wechat.*
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

/** Scoped to one hub invocation. The native adapter reuses the exact source floors and media callbacks.
 * No coroutine, storage handle or Kotlin object ever crosses the JS boundary. */
private class StorySync(
    val owner: String,
    val session: String,
    val merge: suspend () -> WechatReplyAssembler.StoryMerge?,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<StorySync>
    var result: WechatReplyAssembler.StoryMerge? = null
}

internal suspend fun syncService(
    ctx: PluginCallContext,
    params: JsonObject,
    currentSession: String?,
    fallback: suspend (String) -> WechatReplyAssembler.StoryMerge?,
): JsonObject {
    val invocation = currentCoroutineContext()[StorySync]
    val id = params.optionalString("sessionId") ?: ctx.sessionId ?: currentSession
        ?: throw PluginException("NO_SESSION", "sessionId")
    if (ctx.sessionId != null && ctx.sessionId != id) throw PluginException("STALE_SESSION", "sessionId")
    val merged = if (invocation != null && invocation.owner == ctx.callerPluginId && invocation.session == id) {
        invocation.merge().also { invocation.result = it }
    } else {
        if (currentSession != id) throw PluginException("STALE_SESSION", "sessionId")
        fallback(id)
    }
    return buildJsonObject {
        put("synced", merged != null)
        put("changed", merged?.changed == true)
    }
}

internal suspend fun PluginHub.syncStory(
    actor: String,
    upstream: PluginCallContext?,
    sessionId: String,
    messages: List<ChatMessage>,
    readChatId: String?,
    store: WechatStore,
    local: suspend () -> WechatReplyAssembler.StoryMerge?,
): WechatReplyAssembler.StoryMerge? {
    val service = Services.SOCIAL_WECHAT_SYNC
    val selected = resolveProviderId(service, actor) ?: return null
    val native = nativeCheck(selected)
    val before = if (!native) store.read(sessionId) else null
    val request = buildJsonObject {
        put("sessionId", sessionId)
        readChatId?.let { put("readChatId", it) }
        if (!native) putJsonArray("messages") {
            for (floor in messages) addJsonObject {
                put("id", floor.id)
                put("role", floor.role.name.lowercase())
                put("name", floor.name)
                put("content", floor.content)
                put("createdAtMillis", floor.createdAtMillis)
            }
        }
    }
    val op = StorySync(actor, sessionId, local)
    val response = try {
        withContext(op) {
            call(actor, service, request, sessionId, upstream?.callChain.orEmpty(), upstream?.callerChain.orEmpty(),
                explicitProviderPluginId = selected, timeoutMs = 180_000L)
        } as? JsonObject
    } catch (failure: PluginException) {
        if (upstream?.serviceName == Services.HOST_WECHAT) throw failure
        return null
    }
    if (response?.get("synced") != JsonPrimitive(true)) return null
    if (native) return op.result
    val after = store.read(sessionId)
    val previous = before!!.chats.associate { it.id to it.messages.size }
    val added = after.chats.associate { it.id to (it.messages.size - (previous[it.id] ?: 0)) }.filterValues { it > 0 }
    return WechatReplyAssembler.StoryMerge(after, after != before, added)
}
