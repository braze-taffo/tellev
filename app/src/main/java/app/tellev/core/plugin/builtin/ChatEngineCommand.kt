package app.tellev.core.plugin.builtin

import app.tellev.core.plugin.capabilities.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import app.tellev.core.model.Attachment
import app.tellev.core.model.ChatSession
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

/** Local file objects belong to this dispatch only. No plugin ID confers a trusted wire format. */
private class LocalSend(val command: ChatEngineCommand.Send, val caller: String, val request: JsonObject) :
    AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<LocalSend>
}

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
    data object DeselectCharacter : ChatEngineCommand("deselectCharacter", "accepted")
    data class RenameSession(val sessionId: String, val title: String) : ChatEngineCommand("renameSession", "accepted")
    data class DeleteSessions(val sessionIds: List<String>) : ChatEngineCommand("deleteSessions", "accepted")
    data class SwipeMessage(val messageId: String, val direction: Int) : ChatEngineCommand("swipeMessage", "accepted")
    data class EditMessage(val messageId: String, val content: String) : ChatEngineCommand("editMessage", "accepted")

    /** Compare the exact visible candidate. Metadata changes must not re-run macros on the whole floor. */
    data class ReplaceText(
        val messageId: String,
        val previousContent: String,
        val swipeIndex: Int,
        val content: String,
    ) : ChatEngineCommand("replaceText", "accepted") {
        internal fun applyTo(base: ChatSession): ChatSession? {
            val index = base.messages.indexOfFirst { it.id == messageId }
            val original = base.messages.getOrNull(index) ?: return null
            if (original.content != previousContent || original.swipeIndex != swipeIndex) return null
            val swipes = original.swipes.ifEmpty { listOf(original.content) }.toMutableList()
            if (swipeIndex !in swipes.indices) return null
            swipes[swipeIndex] = content
            return base.copy(messages = base.messages.toMutableList().also {
                it[index] = original.copy(content = content, swipes = swipes.toList())
            })
        }
    }
    data class DeleteMessage(val messageId: String) : ChatEngineCommand("deleteMessage", "accepted")
    data class SelectPreset(val presetId: String) : ChatEngineCommand("selectPreset", "accepted")
    data class SelectPersona(val personaId: String) : ChatEngineCommand("selectPersona", "accepted")

    private fun params(handles: Map<String, String>) = buildJsonObject {
        put("action", action)
        when (val command = this@ChatEngineCommand) {
            is Send -> {
                put("text", command.text)
                put("role", command.role.name.lowercase())
                command.editMessageId?.let { put("editMessageId", it) }
                if (command.attachments.isNotEmpty()) {
                    put("attachments", JsonArray(command.attachments.map {
                        buildJsonObject {
                            put("id", it.id); put("name", it.name.substringAfterLast('/').substringAfterLast('\\')); put("mimeType", it.mimeType)
                            handles[it.id]?.let { handle -> put("handle", handle) }
                        }
                    }))
                }
            }
            is SelectCharacter -> put("characterId", command.characterId)
            is SwitchSession -> put("sessionId", command.sessionId)
            is Regenerate -> put("messageId", command.messageId)
            is RenameSession -> { put("sessionId", command.sessionId); put("title", command.title) }
            is DeleteSessions -> { put("sessionIds", JsonArray(command.sessionIds.map(::JsonPrimitive))); put("confirm", true) }
            is SwipeMessage -> { put("messageId", command.messageId); put("direction", command.direction) }
            is EditMessage -> { put("messageId", command.messageId); put("content", command.content) }
            is ReplaceText -> {
                put("messageId", command.messageId)
                put("previousContent", command.previousContent)
                put("swipeIndex", command.swipeIndex)
                put("content", command.content)
            }
            is DeleteMessage -> { put("messageId", command.messageId); put("confirm", true) }
            is SelectPreset -> put("presetId", command.presetId)
            is SelectPersona -> put("personaId", command.personaId)
            Stop, CreateSession, DeselectCharacter -> Unit
        }
    }

    internal suspend fun dispatch(hub: PluginHub, sessionId: String?, upstream: PluginCallContext? = null): Boolean {
        val caller = upstream?.callerPluginId ?: CHAT_UI
        // Compose uses the text-only service once. The relay supplies an upstream
        // context, so a forwarded request reaches the selected engine without re-entry.
        if (this is Send && upstream == null && role == MessageRole.User && attachments.isEmpty() && editMessageId == null) {
            val reply = hub.call(caller, Services.CHAT_SEND, buildJsonObject { put("text", text) }, sessionId) as? JsonObject
            return (reply?.get("sent") as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
                ?: throw PluginException("INVALID_RESPONSE", Services.CHAT_SEND)
        }
        if (this is Send && attachments.isNotEmpty() && upstream == null) {
            hub.resolveProviderId(Services.CHAT_ENGINE, caller)?.let { target ->
                return hub.withOfferedImages(caller, target, emptyList(), attachments) { handles ->
                    dispatchRequest(hub, sessionId, upstream, caller, params(handles))
                }
            }
        }
        return dispatchRequest(hub, sessionId, upstream, caller, params(emptyMap()))
    }

    private suspend fun dispatchRequest(
        hub: PluginHub, sessionId: String?, upstream: PluginCallContext?, caller: String, request: JsonObject,
    ): Boolean {
        suspend fun invoke() = hub.call(
            callerPluginId = caller,
            serviceName = Services.CHAT_ENGINE,
            params = request,
            sessionId = sessionId,
            callChain = upstream?.callChain.orEmpty(),
            callerChain = upstream?.callerChain.orEmpty(),
        ) as? JsonObject
        val stream = currentCoroutineContext()[ChatReplyStream]?.takeIf {
            (this is Send || this is Regenerate) && it.sessionId == sessionId
        }
        val response = stream?.runIfSupported(hub, caller, request, upstream) ?: if (this is Send && upstream == null) {
            withContext(LocalSend(this, caller, request)) { invoke() }
        } else invoke()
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
        internal const val CHAT_UI = "tellev.chat-ui"

        /** Relay using the original consumer's binding and call chain. chat.send is text only. */
        internal suspend fun relaySend(
            hub: PluginHub, ctx: PluginCallContext, params: JsonObject, sessionId: String?, provider: String,
        ): JsonObject {
            hub.permissionStore.requirePermission(provider, PluginPermission.SERVICE_CALL)
            hub.permissionStore.requirePermission(provider, PluginPermission.CHAT_WRITE)
            val origin = ctx.copy(callerChain = (ctx.callerChain + provider).distinct())
            val accepted = Send(params.requiredText("text")).dispatch(hub, ctx.sessionId ?: sessionId, origin)
            return buildJsonObject { put("sent", accepted) }
        }

        internal suspend fun execute(
            hub: PluginHub, live: LiveChatStateBridge, ctx: PluginCallContext, params: JsonObject,
        ): JsonObject {
            val snap = live.current()
            val created = mutableListOf<java.nio.file.Path>()
            var accepted = false
            try {
                val command = parse(ctx, params, snap) { files ->
                    hub.chatImages?.receive(ctx.callerPluginId, files, created) ?: invalid("attachments")
                }
                accepted = with(live) { snap.execute(command) }
                return command.result(accepted)
            } finally {
                if (!accepted) created.forEach { path -> runCatching { java.nio.file.Files.deleteIfExists(path) } }
            }
        }

        internal suspend fun parse(
            ctx: PluginCallContext,
            params: JsonObject,
            snap: LiveChatStateBridge.Snapshot,
            resolveImages: suspend (JsonArray) -> List<Attachment> = { invalid("attachments") },
        ): ChatEngineCommand {
            val action = params.requiredText("action").lowercase()
            if (action != "switchsession" && action != "selectcharacter" &&
                !ctx.sessionId.isNullOrBlank() && ctx.sessionId != snap.session?.id
            ) throw PluginException("SESSION_CHANGED", Services.CHAT_ENGINE)
            return when (action) {
                "send" -> {
                    val local = currentCoroutineContext()[LocalSend]
                    if (local != null && local.request === params && local.caller == ctx.callerPluginId) return local.command
                    val edit = if ("editMessageId" in params) params.identifier("editMessageId") else null
                    val message = edit?.let { id ->
                        snap.session?.messages?.singleOrNull { it.id == id && it.role == MessageRole.User } ?: notFound()
                    }
                    val role = when (params.optionalString("role")?.lowercase()) {
                        null, "user" -> MessageRole.User
                        "system" -> if (message == null) MessageRole.System else invalid("role")
                        else -> invalid("role")
                    }
                    val text = params.optionalString("text").orEmpty()
                    val attachments = if ("attachments" in params) {
                        resolveImages(params["attachments"] as? JsonArray ?: invalid("attachments"))
                    } else message?.attachments.orEmpty()
                    if (text.isBlank() && attachments.isEmpty()) invalid("text")
                    Send(text, attachments, role, edit)
                }
                "stop" -> Stop
                "regenerate" -> Regenerate(
                    (params["messageId"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                        ?: snap.session?.messages?.lastOrNull {
                            it.role == MessageRole.Character || it.role == MessageRole.Assistant
                        }?.id ?: throw PluginException("NO_MESSAGE", Services.CHAT_ENGINE),
                )
                "selectcharacter" -> SelectCharacter(params.identifier("characterId"))
                "switchsession" -> SwitchSession(params.identifier("sessionId"))
                "createsession" -> CreateSession
                "deselectcharacter" -> DeselectCharacter
                "renamesession" -> RenameSession(params.identifier("sessionId"), params.requiredText("title").also {
                    if (it.length > 4096) invalid("title")
                })
                "deletesessions" -> {
                    params.confirm()
                    val ids = (params["sessionIds"] as? JsonArray)?.takeIf { it.size in 1..500 } ?: invalid("sessionIds")
                    DeleteSessions(ids.map { JsonObject(mapOf("id" to it)).identifier() }.distinct())
                }
                "swipemessage" -> SwipeMessage(params.identifier("messageId"), params.number("direction", 0).also {
                    if (it != -1 && it != 1) invalid("direction")
                })
                "editmessage" -> EditMessage(params.identifier("messageId"), params.string("content"))
                "replacetext" -> {
                    if (ctx.sessionId == null) invalid("sessionId")
                    ReplaceText(
                        params.identifier("messageId"), params.string("previousContent"),
                        params.number("swipeIndex", -1).takeIf { it >= 0 } ?: invalid("swipeIndex"), params.string("content"),
                    )
                }
                "deletemessage" -> { params.confirm(); DeleteMessage(params.identifier("messageId")) }
                "selectpreset" -> SelectPreset(params.identifier("presetId"))
                "selectpersona" -> SelectPersona(params.identifier("personaId"))
                else -> throw PluginException("INVALID_PARAMS", "action")
            }
        }

        private fun JsonObject.confirm() {
            if (this["confirm"] != JsonPrimitive(true)) throw PluginException("CONFIRMATION_REQUIRED", "confirm")
        }

        private fun JsonObject.requiredText(key: String) =
            (get(key) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw PluginException("INVALID_PARAMS", key)
    }
}
