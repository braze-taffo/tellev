package app.tellev.core.plugin

import app.tellev.core.model.ChatMessage
import app.tellev.core.model.ChatSession
import app.tellev.core.plugin.PluginPlatformConstants.Events
import app.tellev.core.plugin.builtin.PluginAwarePromptEngine
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal fun hostEvent(name: String, payload: JsonObject, sessionId: String?) =
    PluginEvent(name = name, sourcePluginId = PluginPermissionStore.HOST_SYSTEM_CALLER, sessionId = sessionId, payload = payload)

/** Compare accepted revisions after a successful commit, never the optimistic UI or a session switch. */
internal fun PluginHub.postChatCommit(before: ChatSession, after: ChatSession) {
    if (before.id == after.id) postMessageChanges(after.id, before.messages, after.messages)
}

internal fun PluginHub.postSessionsDeleted(ids: List<String>) {
    postHostEvents(ids.map { id ->
        hostEvent(Events.CHAT_SESSION_DELETED, buildJsonObject { put("sessionId", id) }, id)
    })
}

internal fun PluginHub.postMessageChanges(sessionId: String, before: List<ChatMessage>, after: List<ChatMessage>) {
    if (before == after) return
    val previous = before.associateByTo(mutableMapOf()) { it.id }
    val changes = mutableListOf<PluginEvent>()
    for (message in after) {
        val old = previous.remove(message.id)
        if (old == null) {
            changes += messageEvent(Events.CHAT_MESSAGE_SAVED, sessionId, message)
        } else if (old.content != message.content || old.swipeIndex != message.swipeIndex) {
            changes += messageEvent(Events.CHAT_MESSAGE_EDITED, sessionId, message)
        }
    }
    for (id in previous.keys) {
        changes += hostEvent(Events.CHAT_MESSAGE_DELETED, buildJsonObject {
            put("sessionId", sessionId)
            put("messageId", id)
        }, sessionId)
    }
    postHostEvents(changes)
}

internal fun PluginHub.postMessageEvent(
    name: String,
    sessionId: String,
    message: ChatMessage,
    isRegeneration: Boolean = false,
    previousMessageId: String? = null,
) = postHostEvents(listOf(messageEvent(name, sessionId, message, isRegeneration, previousMessageId)))

private fun messageEvent(
    name: String, sessionId: String, message: ChatMessage, isRegeneration: Boolean = false, previousMessageId: String? = null,
): PluginEvent =
    hostEvent(name, buildJsonObject {
        put("sessionId", sessionId)
        put("messageId", message.id)
        put("role", PluginAwarePromptEngine.roleToWire(message.role))
        put("name", message.name)
        put("content", message.content)
        put("isRegeneration", isRegeneration)
        if (previousMessageId != null) put("previousMessageId", previousMessageId)
    }, sessionId)
