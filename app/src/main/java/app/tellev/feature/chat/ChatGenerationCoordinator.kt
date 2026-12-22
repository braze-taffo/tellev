package app.tellev.feature.chat

import app.tellev.core.extension.ExtensionHost
import app.tellev.core.extension.StEventCatalog
import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.model.Attachment
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.ChatSession
import app.tellev.core.model.MessageReasoning
import app.tellev.core.model.MessageRole
import app.tellev.core.model.reasoningParts
import app.tellev.core.model.withGenerationReasoning
import app.tellev.core.memory.MemoryService
import app.tellev.core.prompt.PromptBuildRequest
import app.tellev.core.prompt.PromptEngine
import app.tellev.core.prompt.TokenBudget
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginPermissionStore
import app.tellev.core.plugin.PluginPlatformConstants
import app.tellev.core.plugin.builtin.PluginAwareLlmBridge
import app.tellev.core.prompt.DEFAULT_MAX_CONTEXT_TOKENS
import app.tellev.core.provider.GenerateChunk
import app.tellev.core.provider.GenerateRequest
import app.tellev.core.provider.GenerationRuntimeResolver
import app.tellev.core.provider.resolveCharacterCast
import app.tellev.core.provider.ProviderRegistry
import app.tellev.core.regex.CharacterRegexApplier
import app.tellev.core.prompt.ChatTextProcessing
import app.tellev.core.storage.StDataStore
import app.tellev.feature.chat.ChatSessionInit.generateMessageId
import app.tellev.feature.chat.ChatSessionInit.withTavernInitVariables
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal data class ActiveRegeneration(
    val messageId: String,
)

/**
 * Coordinates LLM text generation: user messaging, regeneration,
 * streaming response handling, graceful cancellation/interruption, and
 * extension generation calls.
 */
internal class ChatGenerationCoordinator(
    private val dataStore: StDataStore,
    private val providerRegistry: ProviderRegistry,
    private val promptEngine: PromptEngine,
    private val extensionHost: ExtensionHost,
    private val sessionRuntime: ChatSessionRuntime,
    private val runtimeResolver: GenerationRuntimeResolver,
    private val memoryService: MemoryService,
    private val awaitMessagePreparations: suspend () -> Unit = {},
    /** Invoked after a generated message is committed; null where the media pipeline is unused. */
    private val onMessageFinalized: ((session: ChatSession, messageId: String, stream: Any) -> Unit)? = null,
    /** Periodic streaming hook (accumulated body, throttled); null where the media pipeline is unused. */
    private val onStreamingText: ((session: ChatSession, text: String, isRegeneration: Boolean, stream: Any) -> Unit)? = null,
    private val onStreamEnded: ((Any) -> Unit)? = null,
    private val pluginHub: PluginHub? = null,
) {
    @Volatile
    var generationJob: Job? = null
        private set

    var interruptionJob: Job? = null
        private set

    var activeRegeneration: ActiveRegeneration? = null
        private set

    private var streamingPublisher: StreamingTextPublisher? = null
    private val activeExtensionGenerations = ConcurrentHashMap<String, Job>()

    companion object {
        /** 流式媒体触发的节流间隔（原版插件的 500ms 轮询）。 */
        private const val STREAM_TRIGGER_INTERVAL_MILLIS = 500L
    }


    val isGenerating: Boolean
        get() = generationJob?.isActive == true

    fun clearInterruptionJob() {
        interruptionJob = null
    }

    fun sendMessageWithRole(
        text: String,
        attachments: List<Attachment>,
        messageRole: MessageRole,
        regenerationMessageId: String? = null,
        regexIsEdit: Boolean = false,
        uiState: MutableStateFlow<ChatUiState>,
        scope: CoroutineScope,
        characterScriptJob: Job?,
    ): Boolean {
        val messageText = text.trim()
        if (regenerationMessageId == null && messageText.isBlank() && attachments.isEmpty()) return false

        val state = uiState.value
        if (state.isGenerating || isGenerating) return false
        val character = state.selectedCharacter
        if (character == null) {
            uiState.update { it.copy(error = UiStrings.get(S.chatgenco_select_character_first)) }
            return false
        }
        val session = state.currentSession
        if (session == null) {
            uiState.update { it.copy(error = UiStrings.get(S.chatgenco_no_session)) }
            return false
        }
        val regenerationIndex = regenerationMessageId?.let { messageId ->
            state.messages.indexOfFirst { it.id == messageId }
        }
        if (regenerationMessageId != null &&
            (regenerationIndex == null || !canRegenerateResponse(state.messages, regenerationIndex))
        ) {
            uiState.update { it.copy(error = UiStrings.get(S.chatgenco_regen_last_only)) }
            return false
        }

        val regenerationInputIndex = regenerationIndex?.let { targetIndex ->
            state.messages.take(targetIndex).indexOfLast { it.role == MessageRole.User }
        }
        val regenerationInput = regenerationInputIndex
            ?.takeIf { it >= 0 }
            ?.let(state.messages::get)
        if (regenerationMessageId != null && regenerationInput == null) {
            uiState.update { it.copy(error = UiStrings.get(S.chatgenco_regen_input_missing)) }
            return false
        }

        scope.launch(start = CoroutineStart.LAZY) {
            val streamToken = Any()
            try {
                awaitMessagePreparations()
                characterScriptJob?.join()
                sessionRuntime.flushSessionWrites(session.id, extensionHost)
                check(uiState.value.currentSession?.id == session.id) { "生成所属会话已经切换" }
                val runtime = runtimeResolver.resolve(state.selectedPersona?.id, state.currentSession?.id)
                val config = runtime.providerConfig
                val preset = runtime.preset
                val runtimeState = state.copy(
                    globalRegexScripts = dataStore.readGlobalRegexScripts(),
                    selectedProvider = runtime.selectedProviderId,
                    providerConfig = config,
                    presets = runtime.presets,
                    selectedPreset = preset,
                    personas = runtime.personas,
                    selectedPersona = runtime.persona,
                    worldBooks = runtime.worldBooks,
                    disabledWorldIds = runtime.disabledWorldIds,
                )
                uiState.update {
                    it.copy(
                        selectedProvider = runtime.selectedProviderId,
                        providerConfig = config,
                        presets = runtime.presets,
                        selectedPreset = preset,
                        personas = runtime.personas,
                        selectedPersona = runtime.persona,
                        worldBooks = runtime.worldBooks,
                        disabledWorldIds = runtime.disabledWorldIds,
                    )
                }

                val readySession = requireNotNull(uiState.value.currentSession?.takeIf { it.id == session.id })
                val initializedSession = readySession.withTavernInitVariables(
                    hub = pluginHub,
                    character = character,
                    worldBooks = ChatTavernStorage.activeWorldBooks(runtime.activeWorldBooks, runtime.worldBooks, character, state.currentSession),
                )
                if (initializedSession != readySession) {
                    sessionRuntime.persistSessionMutation(readySession, initializedSession) { updated ->
                        uiState.update { if (it.currentSession?.id == updated.id) it.copy(currentSession = updated, messages = updated.messages) else it }
                    }
                }

                val processedInput = if (regenerationInput == null) withContext(Dispatchers.Default) { promptEngine.processChatText(
                    messageText, messageRole, character, preset,
                    ChatTextProcessing.context(character, initializedSession, runtime.persona?.name ?: "User", runtime.persona, runtimeState.globalRegexScripts,
                        worldBooks = ChatTavernStorage.activeWorldBooks(runtime.activeWorldBooks, runtime.worldBooks, character, state.currentSession)),
                    isEdit = regexIsEdit,
                ) } else null
                val inputMessage = regenerationInput ?: CharacterRegexApplier.markNormalProcessed(ChatMessage(
                    id = generateMessageId(),
                    role = messageRole,
                    name = if (messageRole == MessageRole.System) "System" else runtime.persona?.name ?: "你",
                    content = requireNotNull(processedInput).text,
                    createdAtMillis = System.currentTimeMillis(),
                    attachments = attachments,
                ))

                val isRegeneration = regenerationMessageId != null
                val baseSessionMessages = initializedSession.messages
                val updatedMessages = if (isRegeneration) baseSessionMessages else baseSessionMessages + inputMessage
                val updatedSession = initializedSession.copy(messages = updatedMessages,
                    metadata = processedInput?.let { JsonObject(initializedSession.metadata + ("variables" to it.localVariables)) } ?: initializedSession.metadata)

                if (!isRegeneration) {
                    sessionRuntime.persistSessionMutation(initializedSession, updatedSession) { updated ->
                        uiState.update { if (it.currentSession?.id == updated.id) it.copy(currentSession = updated, messages = updated.messages) else it }
                    }
                }
                activeRegeneration = regenerationMessageId?.let(::ActiveRegeneration)

                uiState.update {
                    it.copy(
                        isGenerating = true,
                        streamingText = "",
                        streamingReasoning = "",
                        error = null,
                    )
                }
                if (!isRegeneration) {
                    val inputMessageIndex = updatedMessages.lastIndex
                    ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.MESSAGE_SENT, inputMessageIndex)
                    if (messageRole == MessageRole.User) {
                        ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.USER_MESSAGE_RENDERED, inputMessageIndex)
                    }
                    pluginHub?.let { hub ->
                        scope.launch {
                            runCatching {
                                hub.emit(
                                    sourcePluginId = PluginPermissionStore.HOST_SYSTEM_CALLER,
                                    eventName = PluginPlatformConstants.Events.CHAT_MESSAGE_SAVED,
                                    payload = buildJsonObject {
                                        put("sessionId", updatedSession.id)
                                        put("messageId", inputMessage.id)
                                        put("role", app.tellev.core.plugin.builtin.PluginAwarePromptEngine.roleToWire(inputMessage.role))
                                        put("name", inputMessage.name)
                                        put("content", inputMessage.content)
                                        put("isRegeneration", false)
                                    },
                                    sessionId = updatedSession.id,
                                )
                            }
                        }
                    }
                }
                pluginHub?.let { hub ->
                    scope.launch {
                        runCatching {
                            hub.emit(
                                sourcePluginId = PluginPermissionStore.HOST_SYSTEM_CALLER,
                                eventName = PluginPlatformConstants.Events.GENERATION_STARTED,
                                payload = buildJsonObject {
                                    put("sessionId", updatedSession.id)
                                    put("characterId", character.id)
                                    put("isRegeneration", isRegeneration)
                                },
                                sessionId = updatedSession.id,
                            )
                        }
                    }
                }
                ChatTavernAdapter.emitStEvent(
                    extensionHost,
                    StEventCatalog.GENERATION_STARTED,
                    if (isRegeneration) "swipe" else "normal",
                    buildJsonObject {
                        put("chatId", updatedSession.id)
                        put("characterId", character.id)
                        put("providerType", config.providerType)
                    },
                    false,
                )

                ChatTavernAdapter.emitStEvent(
                    extensionHost,
                    StEventCatalog.GENERATION_AFTER_COMMANDS,
                    "normal",
                    buildJsonObject {
                        put("chatId", updatedSession.id)
                        put("characterId", character.id)
                    },
                    false,
                )

                sessionRuntime.flushSessionWrites(updatedSession.id, extensionHost)
                val promptSession = requireNotNull(uiState.value.currentSession?.takeIf { it.id == updatedSession.id })
                val promptMessages = promptSession.messages
                // Hooks may edit or insert floors. Resolve the accepted input by
                // stable identity after flushing, never by its pre-hook index/text.
                val promptInputIndex = promptMessages.indexOfFirst { it.id == inputMessage.id }
                check(promptInputIndex >= 0) { "生成前输入消息已被删除，请重新发送" }
                check(promptMessages.count { it.id == inputMessage.id } == 1) {
                    "输入消息标识重复，无法确定生成上下文，请重新发送"
                }
                val promptInput = promptMessages[promptInputIndex]
                val promptInputText = promptInput.reasoningParts().body
                if (isRegeneration || messageRole == MessageRole.User) {
                    check(promptInput.role == MessageRole.User && !promptInput.isHidden) {
                        "生成前输入消息已被隐藏或改变角色，请重新发送"
                    }
                }
                val possibleRawIds = mutableSetOf<String>()
                val rawBudget = ((preset.maxContextTokens ?: DEFAULT_MAX_CONTEXT_TOKENS) -
                    (preset.maxCompletionTokens ?: preset.maxTokens ?: 0)).coerceAtLeast(0)
                var rawTokens = 0
                for (message in promptMessages.asReversed()) {
                    possibleRawIds.add(message.id)
                    rawTokens += TokenBudget.estimateTokens(message.content) + 4
                    if (rawTokens > rawBudget) break
                }
                val memoryContext = if (pluginHub != null) {
                    if (!pluginHub.hasService(PluginPlatformConstants.Services.MEMORY_RETRIEVE)) {
                        ""
                    } else {
                        try {
                            val resp = pluginHub.call(
                                callerPluginId = app.tellev.core.plugin.builtin.PluginAwarePromptEngine.OFFICIAL_CHAT_ENGINE_ID,
                                serviceName = PluginPlatformConstants.Services.MEMORY_RETRIEVE,
                                params = buildJsonObject {
                                    put("sessionId", promptSession.id)
                                    put("query", promptInputText)
                                    put(
                                        "recentMessageIds",
                                        buildJsonArray { possibleRawIds.forEach { add(JsonPrimitive(it)) } },
                                    )
                                },
                                sessionId = promptSession.id,
                            ).jsonObject
                            resp["context"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            "" // Memory retrieval cannot prevent a normal chat reply.
                        }
                    }
                } else {
                    try {
                        memoryService.context(
                            promptSession, promptInputText,
                            possibleRawIds,
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        "" // Memory retrieval cannot prevent a normal chat reply.
                    }
                }
                val supportingCast = resolveCharacterCast(character, dataStore)
                val supportingBooks = supportingCast.flatMap { member ->
                    ChatTavernStorage.activeWorldBooks(emptyList(), runtime.worldBooks, member, null)
                }
                val promptRequest = PromptBuildRequest(
                    character = character,
                    globalRegexScripts = runtimeState.globalRegexScripts,
                    supportingCharacters = supportingCast,
                    persona = runtime.persona,
                    messages = if (isRegeneration) {
                        promptMessages.take(promptInputIndex)
                    } else if (messageRole == MessageRole.User) {
                        promptHistoryBeforeCurrentMessage(promptMessages, promptInput.id)
                    } else {
                        promptMessages
                    },
                    worldBooks = (ChatTavernStorage.activeWorldBooks(runtime.activeWorldBooks, runtime.worldBooks, character, state.currentSession) + supportingBooks).distinctBy { it.id },
                    preset = preset,
                    userInput = when {
                        isRegeneration -> promptInputText
                        messageRole == MessageRole.User -> promptInputText
                        else -> ""
                    },
                    // ST macros see the saved current input even though wire history
                    // excludes it. A swipe must not see the reply it is replacing.
                    macroMessages = if (isRegeneration) {
                        promptMessages.take(promptInputIndex + 1)
                    } else {
                        promptMessages
                    },
                    // ST keeps valid hook-added floors in their saved order.
                    // The history helper retains a non-tail input; do not append it again.
                    inputAlreadyInHistory = !isRegeneration && messageRole == MessageRole.User &&
                        promptInputIndex != promptMessages.lastIndex,
                    attachments = if (isRegeneration || messageRole == MessageRole.User) promptInput.attachments else emptyList(),
                    providerType = config.providerType,
                    metadata = JsonObject(
                        ChatPromptBuilder.buildPromptMetadata(
                            state = runtimeState,
                            config = config,
                            preset = preset,
                            session = promptSession,
                            extensionHost = extensionHost,
                            dataStore = dataStore,
                            promptEngine = promptEngine,
                        ) + ("userInputNormalProcessed" to JsonPrimitive(
                            CharacterRegexApplier.isNormalProcessed(promptInput),
                        )) + ("tellevMemoryContext" to JsonPrimitive(memoryContext)),
                    ),
                )

                // The phone's time-tag reminder is for the story reply only, never for a
                // script's background request (summaries and the like).
                val promptResult = ChatPromptBuilder.buildPromptWithSessionScope(promptRequest, promptSession, promptEngine)
                    .let { result ->
                        runtime.activeWorldBooks.firstNotNullOfOrNull { it.tailPrompt }
                            ?.let { result.copy(tailPrompt = it) } ?: result
                    }
                ChatPromptBuilder.persistPromptTemplateVariableUpdates(
                    updates = promptResult.promptTemplateVariableUpdates,
                    targetSessionId = updatedSession.id,
                    getCurrentSession = { uiState.value.currentSession },
                    sessionRuntime = sessionRuntime,
                    onSessionUpdated = { updated ->
                        uiState.update { if (it.currentSession?.id == updated.id) it.copy(currentSession = updated, messages = updated.messages) else it }
                    },
                    promptEngine = promptEngine,
                )
                ChatPromptBuilder.emitPromptDiagnostics(promptResult, extensionHost)

                val route = PluginAwareLlmBridge.route(pluginHub, config)
                val adapter = if (route.usesHub) null else providerRegistry.require(config.providerType)
                val prepared = ChatCompletionEvents.prepare(extensionHost, config, GenerateRequest(
                    prompt = promptResult,
                    preset = preset,
                    attachments = promptInput.attachments,
                    stream = true,
                ), adapter)
                // The post-script EJS pass may have written variables as well.
                ChatPromptBuilder.persistPromptTemplateVariableUpdates(
                    updates = prepared.request.prompt.promptTemplateVariableUpdates,
                    targetSessionId = updatedSession.id,
                    getCurrentSession = { uiState.value.currentSession },
                    sessionRuntime = sessionRuntime,
                    onSessionUpdated = { updated ->
                        uiState.update { if (it.currentSession?.id == updated.id) it.copy(currentSession = updated, messages = updated.messages) else it }
                    },
                    promptEngine = promptEngine,
                )
                val flow = PluginAwareLlmBridge.dispatch(
                    route = route,
                    hub = pluginHub,
                    config = prepared.config,
                    request = prepared.request,
                    sessionId = session.id,
                ) ?: requireNotNull(adapter).streamGenerate(prepared.config, prepared.request)

                val publisher = StreamingTextPublisher(CoroutineScope(coroutineContext)) { body, reasoning ->
                    uiState.update { if (it.currentSession?.id == session.id && it.isGenerating)
                        it.copy(streamingText = body, streamingReasoning = reasoning) else it }
                }
                streamingPublisher = publisher

                // 流式媒体触发(原版 GENERATION_STARTED 的 500ms 轮询)：节流地把累积正文交给钩子扫描
                var lastStreamTriggerAt = 0L
                var lastDeltaEmitAt = 0L
                val streamScanText = StringBuilder()
                val streamReasoningText = StringBuilder()
                flow.collect { chunk ->
                    when (chunk) {
                        is GenerateChunk.Delta -> {
                            publisher.append(chunk.text, chunk.reasoning)
                            streamScanText.append(chunk.text)
                            streamReasoningText.append(chunk.reasoning)
                            val now = System.currentTimeMillis()
                            if (pluginHub != null && now - lastDeltaEmitAt >= 120L) {
                                lastDeltaEmitAt = now
                                val textSnap = streamScanText.toString()
                                val reasoningSnap = streamReasoningText.toString()
                                scope.launch {
                                    runCatching {
                                        pluginHub.emit(
                                            sourcePluginId = PluginPermissionStore.HOST_SYSTEM_CALLER,
                                            eventName = PluginPlatformConstants.Events.GENERATION_DELTA,
                                            payload = buildJsonObject {
                                                put("sessionId", session.id)
                                                put("text", textSnap)
                                                put("reasoning", reasoningSnap)
                                            },
                                            sessionId = session.id,
                                        )
                                    }
                                }
                            }
                            val streamHook = onStreamingText
                            if (streamHook != null) {
                                if (now - lastStreamTriggerAt >= STREAM_TRIGGER_INTERVAL_MILLIS) {
                                    lastStreamTriggerAt = now
                                    val snapshot = streamScanText.toString()
                                    streamHook(session, snapshot, isRegeneration, streamToken)
                                }
                            }
                        }
                        is GenerateChunk.Completed -> {
                            publisher.flush()
                            publisher.close()
                            // 服务商 HTTP 200 但响应体为空（网关/中转站错误帧被适配器吞掉、
                            // 内容拦截等）：显式报错，不再把空气泡持久化进会话。
                            val rawFinalText = chunk.text
                            val parts = MessageReasoning.fromResponse(rawFinalText, chunk.reasoning)
                            val finalBase = uiState.value.currentSession?.takeIf { it.id == updatedSession.id } ?: updatedSession
                            val processedFinal = withContext(Dispatchers.Default) { promptEngine.processChatText(parts.body, MessageRole.Character, character, preset,
                                ChatTextProcessing.context(character, finalBase, runtime.persona?.name ?: "User", runtime.persona, runtimeState.globalRegexScripts,
                                    worldBooks = ChatTavernStorage.activeWorldBooks(runtime.activeWorldBooks, runtime.worldBooks, character, finalBase)),
                                expandMacros = false) }
                            val finalText = processedFinal.text
                            if (finalText.isBlank()) {
                                activeRegeneration = null
                                uiState.update {
                                    it.copy(
                                        isGenerating = false,
                                        streamingText = "",
                                        streamingReasoning = "",
                                        error = UiStrings.get(S.chatgenco_empty_reply),
                                    )
                                }
                                ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.GENERATION_STOPPED)
                                return@collect
                            }
                            val latestState = uiState.value
                            val latestSession = latestState.currentSession
                            val baseMessages = if (latestSession?.id == updatedSession.id) {
                                latestState.messages
                            } else {
                                updatedMessages
                            }
                            val regeneration = activeRegeneration
                            val regeneratedIndex = regeneration?.let { active ->
                                baseMessages.indexOfFirst { it.id == active.messageId }
                            } ?: -1
                            val generatedMessageId = if (regeneration != null && regeneratedIndex >= 0) {
                                regeneration.messageId
                            } else {
                                generateMessageId()
                            }
                            val finalMessages = if (regeneration != null && regeneratedIndex >= 0) {
                                baseMessages.toMutableList().also { messages ->
                                    messages[regeneratedIndex] = CharacterRegexApplier.markNormalProcessed(
                                        messages[regeneratedIndex].withRegeneratedSwipe(finalText).withGenerationReasoning(
                                            parts, rawFinalText, chunk.reasoning, chunk.finishReason, true,
                                        ),
                                    )
                                }
                            } else {
                                baseMessages + CharacterRegexApplier.markNormalProcessed(ChatMessage(
                                    id = generatedMessageId,
                                    role = MessageRole.Character,
                                    name = character.name,
                                    content = finalText,
                                    createdAtMillis = System.currentTimeMillis(),
                                    swipes = listOf(finalText),
                                    swipeIndex = 0,
                                    // ST clones the generated floor's variables from the
                                    // previous message; message-scope writes performed by
                                    // the generate-phase templates land on the new floor.
                                    variables = listOfNotNull(ChatPromptBuilder.templateMessageVariables(promptResult, prepared.request.prompt)),
                                ).withGenerationReasoning(parts, rawFinalText, chunk.reasoning, chunk.finishReason, false))
                            }
                            val replyMessages = try {
                                app.tellev.core.plugin.builtin.TemplateCompatPlugins.updateReply(
                                    pluginHub, updatedSession.id, finalMessages, generatedMessageId,
                                )
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                // A failed optional variable processor must not discard a paid reply.
                                uiState.update { state ->
                                    if (state.currentSession?.id != updatedSession.id) state
                                    else state.copy(error = UiStrings.get(S.plugins_recovery_action_failed, failure.message.orEmpty()))
                                }
                                finalMessages
                            }
                            val finalSession = (latestSession?.takeIf { it.id == updatedSession.id } ?: updatedSession)
                                .copy(messages = replyMessages,
                                    metadata = JsonObject(finalBase.metadata + ("variables" to processedFinal.localVariables)))

                            var committedSession = finalSession
                            sessionRuntime.persistSessionMutation(
                                latestSession?.takeIf { it.id == updatedSession.id } ?: updatedSession,
                                finalSession,
                            ) { updated ->
                                committedSession = updated
                                uiState.update { if (it.currentSession?.id == updated.id) it.copy(currentSession = updated, messages = updated.messages) else it }
                            }
                            activeRegeneration = null

                            uiState.update {
                                it.copy(
                                    isGenerating = true,
                                    streamingText = "",
                                    streamingReasoning = "",
                                )
                            }
                            // Resolve the emitted index from the post-merge session: an extension may
                            // have inserted or deleted floors concurrently while generating.
                            val assistantMessageIndex = committedSession.messages.indexOfFirst { it.id == generatedMessageId }
                            val eventType = if (regeneratedIndex >= 0) "swipe" else "normal"
                            if (assistantMessageIndex >= 0) {
                                ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.MESSAGE_RECEIVED, assistantMessageIndex, eventType)
                                if (regeneratedIndex >= 0) {
                                    ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.MESSAGE_SWIPED, assistantMessageIndex)
                                }
                                ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.CHARACTER_MESSAGE_RENDERED, assistantMessageIndex, eventType)
                            }
                            sessionRuntime.flushSessionWrites(finalSession.id, extensionHost)
                            onMessageFinalized?.let { hook ->
                                hook(committedSession, generatedMessageId, streamToken)
                            }
                            pluginHub?.let { hub ->
                                scope.launch {
                                    runCatching {
                                        hub.emit(
                                            sourcePluginId = PluginPermissionStore.HOST_SYSTEM_CALLER,
                                            eventName = PluginPlatformConstants.Events.CHAT_MESSAGE_SAVED,
                                            payload = buildJsonObject {
                                                put("sessionId", committedSession.id)
                                                put("messageId", generatedMessageId)
                                                put("role", "assistant")
                                                put("name", character.name)
                                                put("content", finalText)
                                                put("isRegeneration", regeneratedIndex >= 0)
                                            },
                                            sessionId = committedSession.id,
                                        )
                                    }
                                }
                            }
                            if (pluginHub != null) {
                                if (pluginHub.hasService(PluginPlatformConstants.Services.MEMORY_RECORD)) {
                                    scope.launch {
                                        try {
                                            val recResp = pluginHub.call(
                                                callerPluginId = app.tellev.core.plugin.builtin.PluginAwarePromptEngine.OFFICIAL_CHAT_ENGINE_ID,
                                                serviceName = PluginPlatformConstants.Services.MEMORY_RECORD,
                                                params = buildJsonObject {
                                                    put("sessionId", committedSession.id)
                                                    put("messageId", generatedMessageId)
                                                    put("role", "assistant")
                                                    put("name", character.name)
                                                    put("content", finalText)
                                                    put("scheduleIdleFlush", true)
                                                },
                                                sessionId = committedSession.id,
                                                onProgress = { stage ->
                                                    uiState.update { state ->
                                                        if (state.currentSession?.id == committedSession.id) state.copy(memoryStatus = stage)
                                                        else state
                                                    }
                                                },
                                            ).jsonObject
                                            val parsedRecords = parseMemoryRecordsFromJson(recResp["records"] as? JsonArray)
                                            val statusText = recResp["status"]?.jsonPrimitive?.contentOrNull
                                            val needsRebuild = recResp["needsRebuild"]?.jsonPrimitive?.booleanOrNull == true
                                            uiState.update { st ->
                                                if (st.currentSession?.id == committedSession.id) {
                                                    st.copy(
                                                        memoryStatus = statusText ?: st.memoryStatus,
                                                        memoryRecords = parsedRecords ?: st.memoryRecords,
                                                        memoryNeedsRebuild = needsRebuild,
                                                    )
                                                } else {
                                                    st
                                                }
                                            }
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (error: Exception) {
                                            uiState.update { if (it.currentSession?.id == committedSession.id) it.copy(memoryStatus = UiStrings.get(S.chatgenco_memory_process_failed, error.message)) else it }
                                        }
                                    }
                                }
                            } else {
                                scope.launch {
                                    try {
                                        memoryService.processPending(finalSession.id) { stage ->
                                            uiState.update { if (it.currentSession?.id == finalSession.id) it.copy(memoryStatus = stage) else it }
                                        }
                                        val document = memoryService.store.read(finalSession.id)
                                        uiState.update { state -> if (state.currentSession?.id == finalSession.id) state.copy(
                                            memoryRecords = document?.records.orEmpty(),
                                            memoryNeedsRebuild = document?.needsRebuild == true,
                                        ) else state }
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (error: Exception) {
                                        uiState.update { if (it.currentSession?.id == finalSession.id) it.copy(memoryStatus = UiStrings.get(S.chatgenco_memory_process_failed, error.message)) else it }
                                    }
                                }
                                scope.launch {
                                    delay(60_000)
                                    try {
                                        memoryService.processPending(finalSession.id, flushIdle = true) { stage ->
                                            uiState.update { if (it.currentSession?.id == finalSession.id) it.copy(memoryStatus = stage) else it }
                                        }
                                        val document = memoryService.store.read(finalSession.id)
                                        uiState.update { state -> if (state.currentSession?.id == finalSession.id) state.copy(
                                            memoryRecords = document?.records.orEmpty(),
                                            memoryNeedsRebuild = document?.needsRebuild == true,
                                        ) else state }
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (error: Exception) {
                                        uiState.update { if (it.currentSession?.id == finalSession.id) it.copy(memoryStatus = UiStrings.get(S.chatgenco_memory_process_failed, error.message)) else it }
                                    }
                                }
                            }
                            uiState.update { it.copy(isGenerating = false) }
                            ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.GENERATION_ENDED, committedSession.messages.size)
                            pluginHub?.let { hub ->
                                scope.launch {
                                    runCatching {
                                        hub.emit(
                                            sourcePluginId = PluginPermissionStore.HOST_SYSTEM_CALLER,
                                            eventName = PluginPlatformConstants.Events.GENERATION_ENDED,
                                            payload = buildJsonObject {
                                                put("sessionId", committedSession.id)
                                                put("messageId", generatedMessageId)
                                                put("messageCount", committedSession.messages.size)
                                            },
                                            sessionId = committedSession.id,
                                        )
                                    }
                                }
                            }
                        }
                        is GenerateChunk.Failed -> {
                            publisher.close()
                            activeRegeneration = null
                            uiState.update {
                                it.copy(
                                    isGenerating = false,
                                    streamingText = "",
                                    streamingReasoning = "",
                                    error = UiStrings.get(S.chatgenco_generate_failed, chunk.error.message),
                                )
                            }
                            ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.GENERATION_STOPPED)
                            pluginHub?.let { hub ->
                                scope.launch {
                                    runCatching {
                                        hub.emit(
                                            sourcePluginId = PluginPermissionStore.HOST_SYSTEM_CALLER,
                                            eventName = PluginPlatformConstants.Events.GENERATION_ENDED,
                                            payload = buildJsonObject {
                                                put("sessionId", session.id)
                                                put("error", chunk.error.message)
                                            },
                                            sessionId = session.id,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (_: CancellationException) {
                // stopGeneration owns the interrupted-message state update.
            } catch (e: Exception) {
                activeRegeneration = null
                uiState.update {
                    it.copy(
                        isGenerating = false,
                        streamingText = "",
                        streamingReasoning = "",
                        error = UiStrings.get(S.chatgenco_error_generic, e.message),
                    )
                }
                ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.GENERATION_STOPPED)
                pluginHub?.let { hub ->
                    scope.launch {
                        runCatching {
                            hub.emit(
                                sourcePluginId = PluginPermissionStore.HOST_SYSTEM_CALLER,
                                eventName = PluginPlatformConstants.Events.GENERATION_ENDED,
                                payload = buildJsonObject {
                                    put("sessionId", session.id)
                                    put("error", e.message.orEmpty())
                                },
                                sessionId = session.id,
                            )
                        }
                    }
                }
            } finally {
                onStreamEnded?.invoke(streamToken)
                // A cancelled request may finish after a new request has started.
                // Only the job that still owns generation may clear its state.
                if (generationJob === coroutineContext[Job]) {
                    streamingPublisher?.close()
                    streamingPublisher = null
                    generationJob = null
                    activeRegeneration = null
                    uiState.update {
                        it.copy(isGenerating = false, streamingText = "", streamingReasoning = "")
                    }
                }
            }
        }.also { generationJob = it; it.start() }
        return true
    }

    fun regenerateResponse(
        messageId: String,
        uiState: MutableStateFlow<ChatUiState>,
        scope: CoroutineScope,
        characterScriptJob: Job?,
    ): Boolean {
        val state = uiState.value
        val targetIndex = state.messages.indexOfFirst { it.id == messageId }
        if (!canRegenerateResponse(state.messages, targetIndex)) {
            uiState.update { it.copy(error = UiStrings.get(S.chatgenco_regen_last_only)) }
            return false
        }
        return sendMessageWithRole(
            text = "",
            attachments = emptyList(),
            messageRole = MessageRole.User,
            regenerationMessageId = messageId,
            uiState = uiState,
            scope = scope,
            characterScriptJob = characterScriptJob,
        )
    }

    fun stopGeneration(
        uiState: MutableStateFlow<ChatUiState>,
        scope: CoroutineScope,
    ) {
        if (generationJob == null && interruptionJob?.isActive == true) return
        streamingPublisher?.flush()
        streamingPublisher?.close()
        streamingPublisher = null
        generationJob?.cancel()
        generationJob = null

        val state = uiState.value
        val regeneration = activeRegeneration
        activeRegeneration = null
        val token = sessionRuntime.currentRuntimeToken(state.currentSession?.id)
        interruptionJob = sessionRuntime.sessionWriteScope.launch {
            try {
                finishInterruptedGeneration(state, regeneration, uiState, scope) {
                    sessionRuntime.requireMessageRuntime(token, state.currentSession?.id)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                uiState.update { if (it.currentSession?.id == state.currentSession?.id)
                    it.copy(isGenerating = false, error = error.message) else it }
            }
        }
    }

    fun stopGenerationById(generationId: String): Boolean {
        val job = activeExtensionGenerations[generationId]?.takeIf { it.isActive } ?: return false
        job.cancel()
        return true
    }

    fun stopAllGeneration(
        uiState: MutableStateFlow<ChatUiState>,
        scope: CoroutineScope,
        pendingEngineRequest: (String) -> Boolean = { false },
        stopMain: () -> Unit = { stopGeneration(uiState, scope) },
    ): Boolean {
        val mainJob = generationJob?.takeIf { it.isActive }
        val current = uiState.value
        val sessionId = current.currentSession?.id
        val pending = sessionId != null && pendingEngineRequest(sessionId)
        if (mainJob != null || pending) {
            // JavaScriptInterface calls block the WebView UI thread until they return.
            scope.launch(Dispatchers.Main.immediate) {
                val latest = uiState.value
                if (latest.currentSession?.id != sessionId || latest.runtimeGeneration != current.runtimeGeneration) return@launch
                if (mainJob != null) {
                    if (generationJob === mainJob) stopMain()
                } else if (sessionId != null && pendingEngineRequest(sessionId)) {
                    stopMain()
                }
            }
        }
        var stopped = mainJob != null || pending
        for (job in activeExtensionGenerations.values) {
            if (job.isActive) {
                job.cancel()
                stopped = true
            }
        }
        return stopped
    }

    private suspend fun finishInterruptedGeneration(
        state: ChatUiState,
        regeneration: ActiveRegeneration?,
        uiState: MutableStateFlow<ChatUiState>,
        scope: CoroutineScope,
        requireOwner: () -> Unit,
    ) {
        if (state.streamingText.isNotEmpty() || state.streamingReasoning.isNotEmpty()) {
            val parts = MessageReasoning.fromResponse(state.streamingText, state.streamingReasoning)
            val processedPartial = withContext(Dispatchers.Default) { CharacterRegexApplier.applyNormal(
                globalScripts = state.globalRegexScripts,
                text = parts.body,
                role = MessageRole.Character,
                character = state.selectedCharacter,
                preset = state.selectedPreset,
                userName = state.selectedPersona?.name ?: "User",
                depth = 0,
            ) }
            requireOwner()
            if (regeneration != null) {
                val targetIndex = state.messages.indexOfFirst { it.id == regeneration.messageId }
                if (targetIndex >= 0) {
                    val updatedMessages = state.messages.toMutableList().also { messages ->
                        messages[targetIndex] = CharacterRegexApplier.markNormalProcessed(
                            messages[targetIndex].withRegeneratedSwipe(processedPartial).withGenerationReasoning(
                                parts, state.streamingText, state.streamingReasoning, "interrupted", true,
                            ),
                        )
                    }
                    val session = state.currentSession
                    if (session != null) {
                        val updatedSession = session.copy(messages = updatedMessages)
                        var committedSession = updatedSession
                        val commit = sessionRuntime.scheduleUiMutation(
                            base = session,
                            desired = updatedSession,
                            onSessionUpdated = { updated ->
                                committedSession = updated
                                uiState.update { if (it.currentSession?.id == updated.id) it.copy(
                                    currentSession = updated, messages = updated.messages, isGenerating = false,
                                    streamingText = "", streamingReasoning = "",
                                ) else it }
                            },
                            onError = { err -> uiState.update { it.copy(error = err, isGenerating = false) } },
                        ) ?: return
                        sessionRuntime.launchAfterCommit(
                            scope = scope,
                            commit = commit,
                            onError = { err -> uiState.update { it.copy(error = err, isGenerating = false) } },
                        ) {
                            val resolvedIndex = committedSession.messages.indexOfFirst { it.id == regeneration.messageId }
                            if (resolvedIndex >= 0) {
                                ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.MESSAGE_RECEIVED, resolvedIndex, "interrupted")
                                ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.MESSAGE_SWIPED, resolvedIndex)
                                ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.CHARACTER_MESSAGE_RENDERED, resolvedIndex, "interrupted")
                            }
                            ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.GENERATION_STOPPED)
                        }.join()
                        return
                    }
                }
            }
            val character = state.selectedCharacter
            val partialMessage = CharacterRegexApplier.markNormalProcessed(ChatMessage(
                id = generateMessageId(),
                role = MessageRole.Character,
                name = character?.name ?: "助手",
                content = processedPartial,
                createdAtMillis = System.currentTimeMillis(),
                swipes = listOf(processedPartial),
                swipeIndex = 0,
                metadata = buildJsonObject { put("interrupted", true) },
            ).withGenerationReasoning(parts, state.streamingText, state.streamingReasoning, "interrupted", false))
            val updatedMessages = state.messages + partialMessage
            val session = state.currentSession

            if (session != null) {
                val updatedSession = session.copy(messages = updatedMessages)
                var committedSession = updatedSession
                val commit = sessionRuntime.scheduleUiMutation(
                    base = session,
                    desired = updatedSession,
                    onSessionUpdated = { updated ->
                        committedSession = updated
                        uiState.update { if (it.currentSession?.id == updated.id) it.copy(
                            currentSession = updated, messages = updated.messages, isGenerating = false,
                            streamingText = "", streamingReasoning = "",
                        ) else it }
                    },
                    onError = { err -> uiState.update { it.copy(error = err, isGenerating = false) } },
                ) ?: return
                sessionRuntime.launchAfterCommit(
                    scope = scope,
                    commit = commit,
                    onError = { err -> uiState.update { it.copy(error = err, isGenerating = false) } },
                ) {
                    val resolvedIndex = committedSession.messages.indexOfFirst { it.id == partialMessage.id }
                    if (resolvedIndex >= 0) {
                        ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.MESSAGE_RECEIVED, resolvedIndex, "interrupted")
                        ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.CHARACTER_MESSAGE_RENDERED, resolvedIndex, "interrupted")
                    }
                    ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.GENERATION_STOPPED)
                }.join()
            } else {
                uiState.update {
                    it.copy(
                        isGenerating = false,
                        streamingText = "",
                        streamingReasoning = "",
                    )
                }
                scope.launch {
                    ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.GENERATION_STOPPED)
                }
            }
        } else {
            uiState.update {
                it.copy(
                    isGenerating = false,
                    streamingText = "",
                    streamingReasoning = "",
                )
            }
            scope.launch {
                ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.GENERATION_STOPPED)
            }
        }
    }

    suspend fun generateTextFromExtension(
        options: JsonObject,
        uiState: MutableStateFlow<ChatUiState>,
    ): JsonObject = coroutineScope {
        val generationId = stringOption(options, "generation_id", "generationId")
            ?: UUID.randomUUID().toString()
        val job = coroutineContext.job
        activeExtensionGenerations.put(generationId, job)?.cancel()
        try {
            runExtensionGeneration(options, uiState, generationId)
        } finally {
            activeExtensionGenerations.remove(generationId, job)
        }
    }

    private suspend fun runExtensionGeneration(
        options: JsonObject,
        uiState: MutableStateFlow<ChatUiState>,
        generationId: String,
    ): JsonObject {
        awaitMessagePreparations()
        val state = uiState.value
        val character = state.selectedCharacter
            ?: throw IllegalStateException("No character is selected")
        val runtime = runtimeResolver.resolve(state.selectedPersona?.id, state.currentSession?.id)
        val preset = ExtensionGenerationOptions.preset(options, runtime.preset, dataStore)
        val config = ExtensionGenerationOptions.config(options, runtime.providerConfig)
        val runtimeState = state.copy(
            globalRegexScripts = dataStore.readGlobalRegexScripts(),
            selectedProvider = runtime.selectedProviderId,
            providerConfig = runtime.providerConfig,
            presets = runtime.presets,
            selectedPreset = runtime.preset,
            personas = runtime.personas,
            selectedPersona = runtime.persona,
            worldBooks = runtime.worldBooks,
            disabledWorldIds = runtime.disabledWorldIds,
        )
        uiState.update { current ->
            current.copy(
                selectedProvider = runtime.selectedProviderId,
                providerConfig = runtime.providerConfig,
                presets = runtime.presets,
                selectedPreset = runtime.preset,
                personas = runtime.personas,
                selectedPersona = runtime.persona,
                worldBooks = runtime.worldBooks,
                disabledWorldIds = runtime.disabledWorldIds,
            )
        }
        val userInput = stringOption(options, "user_input", "userInput", "prompt").orEmpty()
        val shouldStream = booleanOption(options, "should_stream", "shouldStream", "stream") ?: false
        return try {
            ChatTavernAdapter.emitStEvent(extensionHost, "js_generation_started", generationId)

            val supportingCast = resolveCharacterCast(character, dataStore)
            val supportingBooks = supportingCast.flatMap { member -> ChatTavernStorage.activeWorldBooks(emptyList(), runtime.worldBooks, member, null) }
            val promptRequest = ExtensionGenerationOptions.promptRequest(options, PromptBuildRequest(
                character = character,
                globalRegexScripts = runtimeState.globalRegexScripts,
                supportingCharacters = supportingCast,
                persona = runtime.persona,
                messages = state.messages,
                worldBooks = (ChatTavernStorage.activeWorldBooks(runtime.activeWorldBooks, runtime.worldBooks, character, state.currentSession) + supportingBooks).distinctBy { it.id },
                preset = preset,
                userInput = userInput,
                providerType = config.providerType,
                metadata = ChatPromptBuilder.buildPromptMetadata(
                    state = runtimeState,
                    config = config,
                    preset = preset,
                    session = state.currentSession,
                    extensionHost = extensionHost,
                    dataStore = dataStore,
                    promptEngine = promptEngine,
                ),
            ))
            val promptResult = ChatPromptBuilder.buildPromptWithSessionScope(promptRequest, state.currentSession, promptEngine)
            ChatPromptBuilder.persistPromptTemplateVariableUpdates(
                updates = promptResult.promptTemplateVariableUpdates,
                targetSessionId = state.currentSession?.id,
                getCurrentSession = { uiState.value.currentSession },
                sessionRuntime = sessionRuntime,
                onSessionUpdated = { updated ->
                    uiState.update { if (it.currentSession?.id == updated.id) it.copy(currentSession = updated, messages = updated.messages) else it }
                },
                promptEngine = promptEngine,
            )
            ChatPromptBuilder.emitPromptDiagnostics(promptResult, extensionHost)
            val route = PluginAwareLlmBridge.route(pluginHub, config)
            val adapter = if (route.usesHub) null else providerRegistry.require(config.providerType)
            if (adapter !is app.tellev.core.provider.CompletionSettingsAdapter) {
                require(options["tools"] == null && options["json_schema"] == null) {
                    "Provider ${route.binding ?: adapter?.id} does not support helper tools or JSON schema requests"
                }
            }

            val accumulatedText = StringBuilder()
            var finalText = ""
            var toolCalls: kotlinx.serialization.json.JsonArray? = null
            val generationRequest = ExtensionGenerationOptions.request(options, promptResult, preset, shouldStream)
            if (adapter != null) ExtensionGenerationOptions.validateCapabilities(options, config, generationRequest, adapter)
            val prepared = ChatCompletionEvents.prepare(extensionHost, config, generationRequest, adapter)
            ChatPromptBuilder.persistPromptTemplateVariableUpdates(
                updates = prepared.request.prompt.promptTemplateVariableUpdates,
                targetSessionId = state.currentSession?.id,
                getCurrentSession = { uiState.value.currentSession },
                sessionRuntime = sessionRuntime,
                onSessionUpdated = { updated ->
                    uiState.update { if (it.currentSession?.id == updated.id) it.copy(currentSession = updated, messages = updated.messages) else it }
                },
                promptEngine = promptEngine,
            )
            val chunks = PluginAwareLlmBridge.dispatch(
                pluginHub, prepared.config, prepared.request, state.currentSession?.id, route,
            ) ?: requireNotNull(adapter).streamGenerate(prepared.config, prepared.request)
            chunks.collect { chunk ->
                when (chunk) {
                    is GenerateChunk.Delta -> {
                        accumulatedText.append(chunk.text)
                        if (shouldStream && chunk.text.isNotEmpty()) {
                            ChatTavernAdapter.emitStEvent(extensionHost, "js_stream_token_received_fully", accumulatedText.toString(), generationId)
                            ChatTavernAdapter.emitStEvent(extensionHost, "js_stream_token_received_incrementally", chunk.text, generationId)
                        }
                    }
                    is GenerateChunk.Completed -> {
                        finalText = chunk.text.ifBlank { accumulatedText.toString() }
                        toolCalls = chunk.toolCalls
                    }
                    is GenerateChunk.Failed -> {
                        throw IllegalStateException(chunk.error.message)
                    }
                }
            }

            val resultText = finalText.ifBlank { accumulatedText.toString() }
            ChatTavernAdapter.emitStEvent(
                extensionHost,
                "js_generation_before_end",
                buildJsonObject { put("message", resultText) },
                generationId,
            )
            ChatTavernAdapter.emitStEvent(extensionHost, "js_generation_ended", resultText, generationId)

            buildJsonObject {
                put("text", resultText)
                put("message", resultText)
                put("content", resultText)
                put("generation_id", generationId)
                toolCalls?.let { put("tool_calls", it) }
            }
        } catch (e: Exception) {
            ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.GENERATION_STOPPED, generationId)
            throw e
        }
    }

    private fun stringOption(obj: JsonObject, vararg keys: String): String? {
        for (key in keys) {
            val value = obj[key]
                ?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
                ?.takeIf { it.isNotBlank() }
            if (value != null) return value
        }
        return null
    }

    private fun booleanOption(obj: JsonObject, vararg keys: String): Boolean? {
        for (key in keys) {
            val value = obj[key]
                ?.let { runCatching { it.jsonPrimitive.content.toBooleanStrictOrNull() }.getOrNull() }
            if (value != null) return value
        }
        return null
    }
}
