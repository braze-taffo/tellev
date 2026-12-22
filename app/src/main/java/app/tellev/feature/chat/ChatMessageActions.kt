package app.tellev.feature.chat

import app.tellev.core.model.Attachment
import app.tellev.core.model.ChatMessage
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginPlatformConstants.PipelineStages
import app.tellev.core.plugin.builtin.PluginAwarePromptEngine
import app.tellev.core.plugin.processMessageText
import app.tellev.core.model.ChatSession
import app.tellev.core.model.MessageRole
import app.tellev.core.model.preserveReasoningSwipe
import app.tellev.core.model.selectReasoningSwipe
import app.tellev.core.regex.CharacterRegexApplier
import app.tellev.core.prompt.ChatTextProcessing
import app.tellev.core.prompt.DefaultPromptEngine
import app.tellev.core.prompt.PromptEngine
import app.tellev.feature.chat.ChatSessionInit.withProcessedGreeting
import app.tellev.feature.chat.ChatSessionInit.withScriptRebuiltGreeting
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Handles operations on chat messages: swiping, editing, deleting, and message transformations.
 */
internal class ChatMessageActions(
    private val sessionRuntime: ChatSessionRuntime,
    private val promptEngine: PromptEngine = DefaultPromptEngine(),
    private val getCurrentState: (() -> ChatUiState)? = null,
    private val pluginHub: PluginHub? = null,
    /** Diagnostic sink for the greeting a script's write had reverted; null in tests. */
    private val onGreetingRebuilt: ((String) -> Unit)? = null,
) {
    private val preparations = java.util.concurrent.ConcurrentHashMap.newKeySet<Job>()
    private val actionOrder = Any()
    private var preparationTail: Job? = null

    private fun prepare(onError: (String) -> Unit, action: suspend () -> Unit) {
        // Accepted edits outlive UI teardown just like accepted storage writes.
        val job: Job
        synchronized(actionOrder) {
            val previous = preparationTail
            job = sessionRuntime.sessionWriteScope.launch(start = CoroutineStart.UNDISPATCHED) {
                try { previous?.join(); action() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { onError(error.message.orEmpty()) }
            }
            preparationTail = job
            preparations.add(job)
        }
        job.invokeOnCompletion {
            preparations.remove(job)
            synchronized(actionOrder) { if (preparationTail === job) preparationTail = null }
        }
    }

    suspend fun awaitPreparations() {
        withTimeoutOrNull(5_000L) { preparations.toList().joinAll() }
    }

    /**
     * Floor 0 after a script's swipe-array write ([applyTavernChatMessages]): the greeting is
     * expanded again if the rebuild put the card's raw text back (see
     * [ChatSessionInit.withScriptRebuiltGreeting]). Returns [updated] untouched when the
     * selected text is already the expanded one.
     */
    suspend fun withScriptRebuiltGreeting(
        before: ChatSession,
        updated: ChatSession,
        state: ChatUiState,
        source: String?,
    ): ChatSession {
        val character = state.selectedCharacter ?: return updated
        fun process() = updated.withScriptRebuiltGreeting(
            before, character, state.selectedPersona?.name ?: "User", promptEngine, state.selectedPreset, state.globalRegexScripts,
        )
        val text = updated.messages.firstOrNull()?.content.orEmpty()
        val processed = if (needsWorker(state, text)) withContext(Dispatchers.Default) { process() } else process()
        val repaired = processed.messages.firstOrNull()
        if (repaired != null && repaired != updated.messages.firstOrNull()) {
            onGreetingRebuilt?.invoke(
                "greeting repaired after a script rebuilt floor 0" + (source?.let { " from $it" } ?: "") +
                    ": swipe ${repaired.swipeIndex}, text changed=${repaired.content != text}",
            )
        }
        return processed
    }

    private fun needsWorker(state: ChatUiState, text: String): Boolean {
        // "<%": the template evaluator drives a WebView and refuses the main thread.
        if (text.length > 4096 || "{{" in text || "<%" in text || state.globalRegexScripts.isNotEmpty()) return true
        if ((state.selectedPreset?.extensions?.get("regex_scripts") as? JsonArray)?.isNotEmpty() == true) return true
        val raw = state.selectedCharacter?.raw ?: return false
        val data = raw["data"] as? JsonObject ?: raw
        return ((data["extensions"] as? JsonObject)?.get("regex_scripts") as? JsonArray)?.isNotEmpty() == true
    }

    fun swipeMessage(
        messageIndex: Int,
        direction: Int,
        state: ChatUiState,
        scope: CoroutineScope,
        onSessionUpdated: (ChatSession) -> Unit,
        onError: (String) -> Unit,
        onSwipeCommitted: suspend (updatedMessage: ChatMessage) -> Unit,
    ) {
        if (state.isLoading) return
        val messageId = state.messages.getOrNull(messageIndex)?.id ?: return
        val session = state.currentSession ?: return
        val token = sessionRuntime.currentRuntimeToken(session.id)
        prepare(onError) {
            sessionRuntime.requireMessageRuntime(token, session.id)
            val current = getCurrentState?.invoke() ?: state
            val base = current.currentSession ?: return@prepare
            val index = base.messages.indexOfFirst { it.id == messageId }.takeIf { it >= 0 } ?: return@prepare
            val message = base.messages[index]
            if (message.swipes.isEmpty()) return@prepare
            val newIndex = when (direction) {
                -1 -> (message.swipeIndex - 1).let { if (it < 0) message.swipes.lastIndex else it }
                1 -> (message.swipeIndex + 1).let { if (it > message.swipes.lastIndex) 0 else it }
                else -> return@prepare
            }
            val messages = base.messages.toMutableList().also { it[index] = message.selectReasoningSwipe(newIndex) }
            val selected = base.copy(messages = messages)
            fun processGreeting(): ChatSession =
                if (index == 0) current.selectedCharacter?.let {
                    selected.withProcessedGreeting(it, current.selectedPersona?.name ?: "User", promptEngine, current.selectedPreset, current.globalRegexScripts)
                } ?: selected else selected
            val updated = if (index == 0 && needsWorker(current, messages[index].content))
                withContext(Dispatchers.Default) { processGreeting() } else processGreeting()
            sessionRuntime.requireMessageRuntime(token, base.id)
            val commit = sessionRuntime.scheduleUiMutation(base, updated, onSessionUpdated, onError) ?: return@prepare
            sessionRuntime.launchAfterCommit(scope, commit, onError) { onSwipeCommitted(updated.messages[index]) }
        }
    }

    fun editMessage(
        messageIndex: Int,
        newContent: String,
        state: ChatUiState,
        scope: CoroutineScope,
        onSessionUpdated: (ChatSession) -> Unit,
        onError: (String) -> Unit,
        onEditCommitted: suspend (updatedMessage: ChatMessage) -> Unit,
        onUserMessageEdit: (
            baseSession: ChatSession,
            trimmedSession: ChatSession,
            trimmedMessages: List<ChatMessage>,
            rawContent: String,
            attachments: List<Attachment>,
            updatedMessage: ChatMessage,
        ) -> Unit,
    ) {
        if (state.isLoading) return
        val messages = state.messages.toMutableList()

        if (messageIndex !in messages.indices) return
        val message = messages[messageIndex]

        val session = state.currentSession ?: return

        if (message.role == MessageRole.User) {
            // The send path processes this edit once, after resolving its preset.
            val trimmedMessages = messages.take(messageIndex)
            val trimmedSession = session.copy(messages = trimmedMessages)
            onUserMessageEdit(session, trimmedSession, trimmedMessages, newContent, message.attachments, editedChatMessage(message, newContent))
            return
        }

        val token = sessionRuntime.currentRuntimeToken(session.id)
        prepare(onError) {
            sessionRuntime.requireMessageRuntime(token, session.id)
            val current = getCurrentState?.invoke() ?: state
            val base = current.currentSession ?: return@prepare
            val index = base.messages.indexOfFirst { it.id == message.id }.takeIf { it >= 0 } ?: return@prepare
            val selected = base.messages[index]
            val character = current.selectedCharacter
            fun processEdit() =
                promptEngine.processChatText(newContent, selected.role, character, current.selectedPreset,
                    character?.let { ChatTextProcessing.context(it, base, current.selectedPersona?.name ?: "User", current.selectedPersona, current.globalRegexScripts) }
                        ?: app.tellev.core.prompt.MacroContext(userName = current.selectedPersona?.name ?: "User",
                            localVariables = base.metadata["variables"] as? JsonObject, globalRegexScripts = current.globalRegexScripts),
                    depth = visibleRegexDepth(base.messages, index), isEdit = true)
            val processed = if (needsWorker(current, newContent)) withContext(Dispatchers.Default) { processEdit() } else processEdit()
            val text = pluginHub.processMessageText(
                PipelineStages.REGEX_APPLY, processed.text, base.id, selected.id,
                PluginAwarePromptEngine.roleToWire(selected.role), isEdit = true,
            )
            sessionRuntime.requireMessageRuntime(token, base.id)
            val updatedMessage = editedChatMessage(selected, text)
            val originalVariables = base.metadata["variables"] as? JsonObject ?: JsonObject(emptyMap())
            val updated = base.copy(messages = base.messages.toMutableList().also { it[index] = updatedMessage },
                metadata = if (processed.localVariables == originalVariables) base.metadata
                    else JsonObject(base.metadata + ("variables" to processed.localVariables)))
            val commit = sessionRuntime.scheduleUiMutation(base, updated, onSessionUpdated, onError) ?: return@prepare
            sessionRuntime.launchAfterCommit(scope, commit, onError) { onEditCommitted(updatedMessage) }
        }
    }

    fun deleteMessage(
        messageIndex: Int,
        state: ChatUiState,
        scope: CoroutineScope,
        onSessionUpdated: (ChatSession) -> Unit,
        onError: (String) -> Unit,
        onDeleteCommitted: suspend () -> Unit,
    ) {
        if (state.isLoading) return
        val messages = state.messages.toMutableList()

        if (messageIndex !in messages.indices) return
        messages.removeAt(messageIndex)

        val session = state.currentSession ?: return
        val updatedSession = session.copy(messages = messages)

        val commit = sessionRuntime.scheduleUiMutation(session, updatedSession, onSessionUpdated, onError) ?: return
        sessionRuntime.launchAfterCommit(scope, commit, onError) {
            onDeleteCommitted()
        }
    }

    fun removeTavernMessageWithoutSaving(
        messageIndex: Int,
        state: ChatUiState,
        onSessionUpdated: (ChatSession) -> Unit,
    ): Boolean {
        val session = state.currentSession ?: return false
        if (messageIndex !in state.messages.indices) return false
        val messages = state.messages.toMutableList().also { it.removeAt(messageIndex) }
        val updatedSession = session.copy(messages = messages)
        onSessionUpdated(updatedSession)
        sessionRuntime.scheduleMetadataSave(session, updatedSession, onSessionUpdated)
        return true
    }

    suspend fun setChatMessageFromExtension(
        index: Int,
        field: String,
        value: String,
        state: ChatUiState,
        onSessionUpdated: (ChatSession) -> Unit,
    ): Boolean {
        val session = state.currentSession ?: return false
        val messages = state.messages.toMutableList()
        if (index !in messages.indices) return false

        val original = messages[index]
        val updated = when (field.lowercase()) {
            "message", "mes" -> original.withContent(value)
            "name" -> original.copy(name = value)
            "role" -> {
                val newRole = when (value.lowercase()) {
                    "user" -> MessageRole.User
                    "assistant" -> MessageRole.Assistant
                    "system" -> MessageRole.System
                    "character" -> MessageRole.Character
                    else -> original.role
                }
                original.copy(role = newRole)
            }
            "is_hidden" -> original.copy(isHidden = value.toBooleanStrictOrNull() ?: original.isHidden)
            "data" -> {
                val parsed = runCatching { Json.parseToJsonElement(value) as? JsonObject }.getOrNull()
                    ?: return false
                val vars = original.variables.toMutableList()
                while (vars.size <= original.swipeIndex) vars.add(buildJsonObject { })
                vars[original.swipeIndex] = parsed
                original.copy(variables = vars)
            }
            "swipe_id" -> {
                val swipes = original.swipes.ifEmpty { listOf(original.content) }
                val swipeIndex = value.toIntOrNull()?.coerceIn(0, swipes.lastIndex) ?: original.swipeIndex
                original.copy(
                    swipeIndex = swipeIndex,
                    swipes = swipes,
                    content = swipes[swipeIndex],
                )
            }
            "extra" -> {
                val parsed = runCatching { Json.parseToJsonElement(value) as? JsonObject }.getOrNull()
                original.copy(metadata = parsed ?: original.metadata)
            }
            else -> original.copy(
                metadata = buildJsonObject {
                    original.metadata.forEach { (key, element) -> put(key, element) }
                    put(field, value)
                },
            )
        }

        messages[index] = updated
        // A script selecting another greeting gets the same expansion as a manual swipe.
        val updatedSession = if (index == 0 && field.lowercase() == "swipe_id" && updated != original) {
            withScriptRebuiltGreeting(session, session.copy(messages = messages), state, "setChatMessage swipe_id")
        } else session.copy(messages = messages)
        sessionRuntime.persistSessionMutation(session, updatedSession, onSessionUpdated)
        return true
    }
}

/** Whether [updates] rebuilds floor 0 through its swipe arrays, the path that reverts a greeting. */
internal fun rebuildsGreetingSwipes(updates: JsonArray, messageCount: Int): Boolean = updates.any { element ->
    val update = element as? JsonObject ?: return@any false
    val requested = update["message_id"]?.jsonPrimitive?.intOrNull ?: return@any false
    val index = if (requested < 0) messageCount + requested else requested
    // With `message`/`data` present the upstream takes its text branch instead.
    index == 0 && "message" !in update && "data" !in update &&
        listOf("swipe_id", "swipes", "swipes_data", "swipes_info").any { it in update }
}

internal fun ChatMessage.withContent(value: String): ChatMessage {
    val updatedSwipes = swipes.ifEmpty { listOf(content) }.toMutableList()
    val targetIndex = swipeIndex.coerceIn(0, updatedSwipes.lastIndex)
    updatedSwipes[targetIndex] = value
    return copy(
        content = value,
        swipes = updatedSwipes,
        swipeIndex = targetIndex,
    )
}

internal fun canRegenerateResponse(messages: List<ChatMessage>, messageIndex: Int): Boolean {
    if (messageIndex !in messages.indices || messageIndex != messages.lastIndex) return false
    val message = messages[messageIndex]
    if (message.role != MessageRole.Character && message.role != MessageRole.Assistant) return false
    return messages.take(messageIndex).any { it.role == MessageRole.User }
}

internal fun editedChatMessage(message: ChatMessage, content: String): ChatMessage {
    val swipes = message.swipes.toMutableList()
    // Legacy/imported chats may carry an invalid swipe_id. Appending without
    // selecting the appended slot used to crash on negative ids or allocate
    // metadata up to an arbitrarily large id on the first edit.
    val index = if (message.swipeIndex in swipes.indices) message.swipeIndex else swipes.size
    if (index == swipes.size) swipes.add(content) else swipes[index] = content
    return CharacterRegexApplier.markNormalProcessed(message.copy(
        content = content, swipes = swipes, swipeIndex = index,
    ))
}

internal fun visibleRegexDepth(messages: List<ChatMessage>, messageIndex: Int): Int =
    messages.drop(messageIndex + 1).count {
        !it.isHidden && it.role != MessageRole.System && it.role != MessageRole.Tool
    }

internal fun visibleRegexDepths(messages: List<ChatMessage>): IntArray {
    val depths = IntArray(messages.size)
    var depth = 0
    for (index in messages.indices.reversed()) {
        depths[index] = depth
        val message = messages[index]
        if (!message.isHidden && message.role != MessageRole.System && message.role != MessageRole.Tool) depth++
    }
    return depths
}

internal fun ChatMessage.withRegeneratedSwipe(newContent: String): ChatMessage {
    val previousSwipes = swipes.ifEmpty { listOf(content) }
    return preserveReasoningSwipe().copy(
        content = newContent,
        swipes = previousSwipes + newContent,
        swipeIndex = previousSwipes.size,
    )
}
