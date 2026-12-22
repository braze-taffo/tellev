package app.tellev.core.plugin.builtin

import app.tellev.core.model.Attachment
import app.tellev.core.model.MessageRole
import app.tellev.core.plugin.PluginCallContext
import app.tellev.core.plugin.PluginException
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginPermission
import app.tellev.core.plugin.PluginPlatformConstants.Services
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** One command surface for Compose and chat.send. Only the selected engine executes a command. */
sealed class ChatEngineCommand(val action: String, private val resultKey: String) {
    data class Send(
        val text: String,
        val attachments: List<Attachment> = emptyList(),
        val role: MessageRole = MessageRole.User,
        val editMessageId: String? = null,
    ) : ChatEngineCommand("send", "accepted")
    data class Regenerate(val messageId: String) : ChatEngineCommand("regenerate", "started")
    data object Stop : ChatEngineCommand("stop", "stopped")
    data class SelectCharacter(val characterId: String) : ChatEngineCommand("selectCharacter", "selected")
    data class SwitchSession(val sessionId: String) : ChatEngineCommand("switchSession", "switched")
    data object CreateSession : ChatEngineCommand("createSession", "created")

    private fun params() = buildJsonObject {
        put("action", action)
        when (val command = this@ChatEngineCommand) {
            is Send -> {
                put("text", command.text)
                put("role", command.role.name.lowercase())
                command.editMessageId?.let { put("editMessageId", it) }
                if (command.attachments.isNotEmpty()) {
                    put("attachments", PluginAwarePromptEngine.serializeAttachments(command.attachments))
                }
            }
            is SelectCharacter -> put("characterId", command.characterId)
            is SwitchSession -> put("sessionId", command.sessionId)
            is Regenerate -> put("messageId", command.messageId)
            Stop, CreateSession -> Unit
        }
    }

    internal suspend fun dispatch(hub: PluginHub, sessionId: String?, upstream: PluginCallContext? = null): Boolean {
        val response = hub.call(
            callerPluginId = upstream?.callerPluginId ?: CHAT_UI,
            serviceName = Services.CHAT_ENGINE,
            params = params(),
            sessionId = sessionId,
            callChain = upstream?.callChain.orEmpty(),
            callerChain = upstream?.callerChain.orEmpty(),
        ) as? JsonObject
        val result = response?.get(resultKey) as? JsonPrimitive
        if (this is SelectCharacter && result?.contentOrNull == characterId) return true
        if (this is SwitchSession && result?.contentOrNull == this.sessionId) return true
        return result?.takeUnless { it.isString }?.booleanOrNull
            ?: throw PluginException("INVALID_RESPONSE", "chat.engine $action: $resultKey")
    }

    internal fun result(ok: Boolean) = buildJsonObject {
        put("engine", PluginAwarePromptEngine.OFFICIAL_CHAT_ENGINE_ID)
        when (val command = this@ChatEngineCommand) {
            is SelectCharacter -> if (ok) put(resultKey, command.characterId) else put(resultKey, false)
            is SwitchSession -> if (ok) put(resultKey, command.sessionId) else put(resultKey, false)
            is Regenerate -> {
                put(resultKey, ok)
                put("messageId", command.messageId)
            }
            else -> put(resultKey, ok)
        }
    }

    companion object {
        private const val CHAT_UI = "tellev.chat-ui"

        /** Relay using the original consumer's binding and call chain. chat.send is text only. */
        internal suspend fun relaySend(hub: PluginHub, ctx: PluginCallContext, params: JsonObject, sessionId: String?): JsonObject {
            hub.permissionStore.requirePermission("tellev.session", PluginPermission.SERVICE_CALL)
            hub.permissionStore.requirePermission("tellev.session", PluginPermission.CHAT_WRITE)
            val accepted = Send(params.requiredText("text")).dispatch(hub, ctx.sessionId ?: sessionId, ctx)
            return buildJsonObject { put("sent", accepted) }
        }

        internal fun parse(ctx: PluginCallContext, params: JsonObject, snap: LiveChatStateBridge.Snapshot): ChatEngineCommand {
            val action = params.requiredText("action").lowercase()
            if (action != "switchsession" && action != "selectcharacter" &&
                !ctx.sessionId.isNullOrBlank() && ctx.sessionId != snap.session?.id
            ) throw PluginException("SESSION_CHANGED", Services.CHAT_ENGINE)
            return when (action) {
                "send" -> {
                    // Never accept file paths, system roles or edit privileges from script parameters.
                    if (ctx.callerPluginId != CHAT_UI || ctx.callChain.size != 1) return Send(params.requiredText("text"))
                    val attachments = PluginAwarePromptEngine.parseAttachments(params["attachments"] as? JsonArray)
                    val text = (params["text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                    if (text.isBlank() && attachments.isEmpty()) throw PluginException("INVALID_PARAMS", "text")
                    val role = if ((params["role"] as? JsonPrimitive)?.content == "system") MessageRole.System else MessageRole.User
                    Send(text, attachments, role, (params["editMessageId"] as? JsonPrimitive)?.contentOrNull)
                }
                "stop" -> Stop
                "regenerate" -> Regenerate(
                    (params["messageId"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                        ?: snap.session?.messages?.lastOrNull {
                            it.role == MessageRole.Character || it.role == MessageRole.Assistant
                        }?.id ?: throw PluginException("NO_MESSAGE", Services.CHAT_ENGINE),
                )
                "selectcharacter" -> SelectCharacter(params.requiredText("characterId"))
                "switchsession" -> SwitchSession(params.requiredText("sessionId"))
                "createsession" -> CreateSession
                else -> throw PluginException("INVALID_PARAMS", "action")
            }
        }

        private fun JsonObject.requiredText(key: String) =
            (get(key) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw PluginException("INVALID_PARAMS", key)
    }
}
