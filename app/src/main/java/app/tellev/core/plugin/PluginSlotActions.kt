package app.tellev.core.plugin

import app.tellev.core.model.ChatMessage
import app.tellev.core.plugin.builtin.PluginAwarePromptEngine
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The host builds context after lazy activation. Broadcasts never carry private chat data. */
internal class PluginSlotContext(
    private val sessionId: String? = null,
    private val characterId: String? = null,
) {
    fun payload(hub: PluginHub, entry: RegisteredUiContribution, message: ChatMessage?): JsonObject = buildJsonObject {
        val descriptor = entry.contribution
        put("slot", descriptor.slot)
        put("contributionId", descriptor.id)
        if (descriptor.action == "emit_event") return@buildJsonObject
        if (characterId != null && hub.permissionStore.isGranted(entry.pluginId, PluginPermission.CHARACTER_READ)) {
            put("characterId", characterId)
        }
        if (hub.permissionStore.isGranted(entry.pluginId, PluginPermission.CHAT_READ)) {
            if (sessionId != null) put("sessionId", sessionId)
            if (message != null) {
                put("messageId", message.id)
                put("role", PluginAwarePromptEngine.roleToWire(message.role))
                if (descriptor.action != "open_ui") put("content", message.content)
            }
        }
    }
}

internal suspend fun PluginHub.performSlotAction(
    entry: RegisteredUiContribution,
    context: PluginSlotContext,
    message: ChatMessage?,
    open: (String, String, JsonObject) -> Unit,
    feedback: (PluginUiActionResult) -> Unit,
) {
    val id = entry.pluginId
    val item = entry.contribution
    fun verify() {
        if (entry !in uiContributionsSnapshot.value) throw PluginException("ACCESS_CHANGED", id)
        permissionStore.requirePermission(id, PluginPermission.UI_REGISTER)
    }
    fun payload() = context.payload(this, entry, message)
    verify()
    when (item.action) {
        "open_ui" -> open(id, item.target, payload())
        "emit_event" -> {
            onEnsurePluginActivated?.invoke(id)
            verify()
            emit(id, item.target, payload())
        }
        else -> {
            onEnsurePluginActivated?.invoke(id)
            verify()
            val params = payload()
            val result = calls.protect(listOf(id), {
                verify()
                if (params != payload()) throw PluginException("ACCESS_CHANGED", id)
            }) {
                invokeUiContribution(id, item.target.ifBlank { item.id }, params)
            }
            if (!result.handled) return
            if (!result.openPluginId.isNullOrBlank() || !result.openPage.isNullOrBlank()) {
                open(result.openPluginId?.takeIf { it.isNotBlank() } ?: id, result.openPage.orEmpty(), JsonObject(emptyMap()))
            }
            feedback(result)
        }
    }
}

/** A visible page can be recreated with the original route after a grant has changed. */
internal fun JsonObject.filterPluginPageContext(grants: Set<PluginPermission>): JsonObject {
    if ("contributionId" !in this && "notificationId" !in this) return this
    return JsonObject(filterKeys { key ->
        when (key) {
            "sessionId", "messageId", "role", "content" -> PluginPermission.CHAT_READ in grants
            "characterId" -> PluginPermission.CHARACTER_READ in grants
            else -> true
        }
    })
}
