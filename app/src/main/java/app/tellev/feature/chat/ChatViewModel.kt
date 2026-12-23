package app.tellev.feature.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.tellev.core.extension.ExtensionHost
import app.tellev.core.extension.ExtensionPermissionManager
import app.tellev.core.extension.MutableExternalChatWritePort
import app.tellev.core.extension.RuntimeToken
import app.tellev.core.extension.StEventCatalog
import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.media.MediaGenSettingsStore
import app.tellev.core.media.MediaGenerationStore
import app.tellev.core.memory.MemoryMode
import app.tellev.core.memory.MemoryService
import app.tellev.core.model.Attachment
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.ChatSession
import app.tellev.core.model.MessageRole
import app.tellev.core.model.WorldBook
import app.tellev.core.prompt.PromptEngine
import app.tellev.core.provider.GenerationRuntimeResolver
import app.tellev.core.provider.ProviderRegistry
import app.tellev.core.security.SecretStore
import app.tellev.core.storage.GeneratedImageStore
import app.tellev.core.storage.StDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class ChatViewModel(
    private val dataStore: StDataStore,
    private val providerRegistry: ProviderRegistry,
    private val promptEngine: PromptEngine,
    private val secretStore: SecretStore,
    private val extensionHost: ExtensionHost,
    private val permissionManager: ExtensionPermissionManager,
    private val externalChatWritePort: MutableExternalChatWritePort? = null,
    /**
     * World books added to every request on top of the user's (the WeChat phone's story rules);
     * it receives the request's enabled books (see GenerationRuntimeResolver).
     */
    private val extraActiveWorldBooks: (suspend (String, List<WorldBook>) -> List<WorldBook>)? = null,
    /** Settings-screen media settings saves; a gate flip rescans the latest floor. */
    private val mediaSettingsChanges: Flow<app.tellev.core.media.MediaGenSettings>? = null,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    /**
     * Called once a chat session has been deleted, for data another module keeps per session
     * (the WeChat phone). Set by the root; it must not throw.
     */
    var onSessionDeleted: (suspend (String) -> Unit)? = null

    /**
     * 微信侧时间写回：把 [messageId] 楼层的正文原样替换成 [newContent]，同步写进当前
     * swipe，返回更新后的会话。走 [ChatSessionRuntime.persistSessionMutation] 的存储纪律，
     * 但不做 [ChatMessageActions.editMessage] 那套正则/宏重跑——那会对整层正文二次处理。
     * 返回 null 的情况：会话不是当前打开的这个（微信绑定的就是当前会话，正常不会
     * 发生）、楼层已不在或已被编辑、或正文正在生成（流式落盘和这个写回会抢同一层）。
     */
    suspend fun rewriteFloorText(
        sessionId: String,
        messageId: String,
        previousContent: String,
        newContent: String,
    ): ChatSession? {
        val state = _uiState.value
        if (state.isGenerating) return null
        val base = state.currentSession?.takeIf { it.id == sessionId } ?: return null
        val index = base.messages.indexOfFirst { it.id == messageId }
        if (index < 0) return null
        val original = base.messages[index]
        // Do not overwrite edits or a swipe selected while time inference was running.
        if (original.content != previousContent) return null
        // The tag rides the selected swipe: the floor's visible text is what carries the
        // time; other swipes keep theirs (a swipe without the tag just dates nothing).
        val swipes = original.swipes.ifEmpty { listOf(original.content) }.toMutableList()
        val swipeIndex = original.swipeIndex.coerceIn(0, swipes.lastIndex)
        swipes[swipeIndex] = newContent
        val updated = base.copy(
            messages = base.messages.toMutableList().also {
                it[index] = original.copy(content = newContent, swipes = swipes.toList(), swipeIndex = swipeIndex)
            },
        )
        return try {
            sessionRuntime.persistSessionMutation(base, updated) { upd ->
                _uiState.update {
                    if (it.currentSession?.id == upd.id) it.copy(currentSession = upd, messages = upd.messages) else it
                }
            }
            _uiState.value.currentSession?.takeIf { it.id == sessionId }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private val sessionRuntime = ChatSessionRuntime(
        dataStore = dataStore,
        onSessionError = { sessionId, error ->
            _uiState.update { state ->
                // Empty id marks a report from a transition without a live token; show it
                // only when there is no current session to anchor it to.
                val relevant = state.currentSession?.id == sessionId ||
                    (sessionId.isEmpty() && state.currentSession == null)
                if (relevant) state.copy(error = error) else state
            }
        },
        onSessionRecovered = { sessionId, truth ->
            _uiState.update { state ->
                if (state.currentSession?.id != sessionId) {
                    state
                } else {
                    // A failed write never persisted; roll the optimistic view back to
                    // what is actually stored so the next action builds on disk truth.
                    state.copy(
                        currentSession = truth,
                        messages = truth.messages,
                        error = state.error ?: UiStrings.get(S.chatvm_recover_unsaved),
                    )
                }
            }
        },
    )
    private val messageActions = ChatMessageActions(sessionRuntime, promptEngine, { _uiState.value },
        // Pinpoints the script whose write reverted the greeting (MVU init, preset scripts).
        onGreetingRebuilt = { android.util.Log.i("tellev-greeting", it) })
    private val runtimeResolver = GenerationRuntimeResolver(dataStore, providerRegistry, secretStore, extraActiveWorldBooks)
    private val memoryService = MemoryService(dataStore, providerRegistry, secretStore)
    private val generatedImageStore = GeneratedImageStore(dataStore.layout)
    // Manual button and media auto-generation share one settings store instance.
    private val mediaSettingsStore = MediaGenSettingsStore(
        app.tellev.core.extension.ExtensionSettingsStore(dataStore.layout.extensions), secretStore,
    )
    private val imageGenCoordinator = ChatImageGenerationCoordinator(
        dataStore, providerRegistry, secretStore, generatedImageStore, mediaSettingsStore,
    )
    private val mediaCoordinator = MediaGenerationCoordinator(
        dataStore = dataStore,
        providerRegistry = providerRegistry,
        secretStore = secretStore,
        mediaStore = MediaGenerationStore(dataStore.layout),
        settingsStore = mediaSettingsStore,
        scope = viewModelScope,
    )

    /** Media auto-generation records of the current session, for the bubble renderer. */
    val mediaRecords: StateFlow<List<app.tellev.core.media.MediaRecord>> = mediaCoordinator.mediaRecords

    /** Unpersisted slots of streaming-triggered generations (messageId="streaming"). */
    val streamingMediaRecords: StateFlow<List<app.tellev.core.media.MediaRecord>> = mediaCoordinator.streamingRecords

    /** Active media tag regexes (image + video); the display split must match the scan. */
    val mediaTagRegexes: StateFlow<List<String>> = mediaCoordinator.tagRegexes

    /** Configured declare tag names; the display split strips them from the正文. */
    val mediaDeclareTagNames: StateFlow<List<String>> = mediaCoordinator.declareTagNames

    /** Records re-generating in place; their cards keep the old image under a spinner. */
    val mediaRegeneratingIds: StateFlow<Set<String>> = mediaCoordinator.regeneratingIds

    /** One-shot outcomes of in-place regenerations, surfaced as a snackbar. */
    internal val mediaRegenEvents: Flow<MediaGenerationCoordinator.RegenEvent> = mediaCoordinator.regenEvents

    /** Video playback default sound for the media slots / gallery lightbox. */
    val mediaVideoDefaultSound: StateFlow<Boolean> = mediaCoordinator.videoDefaultSound

    fun regenerateMedia(recordId: String) = mediaCoordinator.regenerate(recordId)

    /** Floors with a batch regeneration running (preview floor regen button spinner). */
    val mediaFloorRegenBusy: StateFlow<Set<String>> = mediaCoordinator.floorRegenBusy

    /** Summary outcomes (成功 X 张 / 失败 Y 张) of floor batch regenerations. */
    internal val mediaFloorRegenEvents: Flow<MediaGenerationCoordinator.FloorRegenEvent> =
        mediaCoordinator.floorRegenEvents

    /** Build the fullscreen preview model; floor numbering matches the given message list. */
    fun buildMediaPreview(
        messages: List<ChatMessage>,
        streamActive: Boolean,
        onReady: (MediaPreviewModel) -> Unit,
    ) = mediaCoordinator.buildPreviewModel(messages, streamActive, onReady)

    /**
     * Retry a preview「未生成/失败」entry. Refuses the streaming target floor (its half-written
     * tags are unstable and any write would be flushed); returns false so the caller hints.
     */
    fun retryMediaPending(
        messages: List<ChatMessage>,
        isGenerating: Boolean,
        item: MediaPreviewItem.Pending,
    ): Boolean {
        if (isGenerating && messages.lastOrNull()?.id == item.messageId) return false
        mediaCoordinator.retryUnfulfilled(item)
        return true
    }

    fun regenerateMediaFloor(floorIndex: Int, messageId: String) =
        mediaCoordinator.regenerateFloor(floorIndex, messageId)

    /** Whole-floor declare + tag originals for the preview copy button (async callback). */
    fun mediaFloorTagsText(session: ChatSession, messageId: String, onReady: (String) -> Unit) =
        mediaCoordinator.floorTagsText(session, messageId, onReady)

    internal fun deleteMediaRecords(
        records: List<app.tellev.core.media.MediaRecord>,
        pruneMedia: suspend (Set<String>) -> Unit,
    ) {
        val owner = uiState.value.currentSession?.id ?: return
        if (records.isEmpty() || records.any { it.sessionId != owner }) return
        viewModelScope.launch {
            try {
                mediaCoordinator.deleteMedia(records, pruneMedia)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _uiState.update { state ->
                    if (state.currentSession?.id == owner) state.copy(error = UiStrings.get(S.wx_media_delete_failure)) else state
                }
            }
        }
    }

    internal suspend fun detachLibraryRecords(records: List<app.tellev.core.media.MediaRecord>) =
        mediaCoordinator.detachLibraryRecords(records)

    private val generationCoordinator = ChatGenerationCoordinator(
        dataStore, providerRegistry, promptEngine, extensionHost, sessionRuntime, runtimeResolver, memoryService,
        awaitMessagePreparations = { messageActions.awaitPreparations() },
        onMessageFinalized = { session, messageId, stream -> mediaCoordinator.onMessageFinalized(session, messageId, stream) },
        onStreamingText = { session, text, isRegeneration, stream ->
            mediaCoordinator.onStreamingText(session.id, text, isRegeneration, stream)
        },
        onStreamEnded = mediaCoordinator::endStream,
    )

    private val tavern = ChatTavernBindings(
        viewModelScope, _uiState, dataStore, sessionRuntime, extensionHost, permissionManager,
        externalChatWritePort, messageActions, generationCoordinator, promptEngine,
    )
    private val images = ChatImageActions(viewModelScope, _uiState, dataStore, sessionRuntime, imageGenCoordinator)
    private val memory = ChatMemoryActions(viewModelScope, _uiState, sessionRuntime, memoryService)
    private val sessions = ChatSessionController(
        viewModelScope, _uiState, dataStore, sessionRuntime, promptEngine, extensionHost, tavern, memory, images,
        deleteRelatedData = { id ->
            mediaCoordinator.deleteSessionMedia(id)
            onSessionDeleted?.invoke(id)
        },
    )

    init {
        // Media auto-generation records follow the live session: load on switch, clear on close.
        viewModelScope.launch {
            _uiState.map { it.currentSession?.id }.distinctUntilChanged().collect { sessionId ->
                if (sessionId == null) mediaCoordinator.clearSession() else mediaCoordinator.loadSession(sessionId)
            }
        }
        // 设置页保存媒体设置即补扫最新楼层：错误模式（总开关关着、video 模式收到图片标签）
        // 下 finalized 的楼层在这里自愈；已有槽位靠 hash/槽位/冷却去重，不会重复生成。
        if (mediaSettingsChanges != null) {
            viewModelScope.launch {
                mediaSettingsChanges.collect {
                    val session = _uiState.value.currentSession ?: return@collect
                    val latest = session.messages.lastOrNull { message ->
                        message.role == MessageRole.Assistant || message.role == MessageRole.Character
                    } ?: return@collect
                    mediaCoordinator.onMessageFinalized(session, latest.id)
                }
            }
        }

        tavern.bind()
        ChatDataObserver(
            viewModelScope, _uiState, dataStore, secretStore, sessionRuntime, runtimeResolver, tavern, images,
        ).start()
    }

    fun selectCharacter(characterId: String) = sessions.selectCharacter(characterId)
    fun deselectCharacter() = sessions.deselectCharacter()
    fun createNewSession() = sessions.createNewSession()
    fun switchSession(sessionId: String) = sessions.switchSession(sessionId)
    fun refreshSessions() = sessions.refreshSessions()
    fun renameSession(sessionId: String, title: String) = sessions.renameSession(sessionId, title)
    fun deleteSessions(sessionIds: Collection<String>) = sessions.deleteSessions(sessionIds)
    fun selectPreset(presetId: String) = sessions.selectPreset(presetId)

    fun selectMemoryMode(mode: MemoryMode) = memory.selectMemoryMode(mode)
    fun refreshMemory(sessionId: String? = null) = memory.refreshMemory(sessionId)
    fun rebuildMemory() = memory.rebuildMemory()
    fun retryMemory() = memory.retryMemory()
    fun correctMemory(recordId: String, newText: String?) = memory.correctMemory(recordId, newText)
    fun rebuildMemoryVectors() = memory.rebuildMemoryVectors()

    fun messageGlobalVariables(): kotlinx.serialization.json.JsonObject = promptEngine.snapshotPromptTemplateVariables().global

    fun messageMacroContext(state: ChatUiState): app.tellev.core.prompt.MacroContext? {
        val character = state.selectedCharacter ?: return null
        val session = state.currentSession ?: return null
        return app.tellev.core.prompt.ChatTextProcessing.context(character, session,
            state.selectedPersona?.name ?: "User", state.selectedPersona, state.globalRegexScripts).copy(
            globalVariables = promptEngine.snapshotPromptTemplateVariables().global,
            modelName = state.providerConfig?.model.orEmpty(),
            maxContextTokens = state.selectedPreset?.maxContextTokens ?: 0,
            maxResponseTokens = state.selectedPreset?.maxCompletionTokens ?: state.selectedPreset?.maxTokens ?: 0,
        )
    }

    fun sendMessage(text: String, attachments: List<Attachment> = emptyList()): Boolean {
        // 与消息编辑/滑动删除一致的门禁：会话切换/删除进行中不接受发送。
        if (_uiState.value.isLoading) return false
        return sendMessageWithRole(text, attachments, MessageRole.User)
    }

    private fun sendMessageWithRole(
        text: String,
        attachments: List<Attachment>,
        messageRole: MessageRole,
        regenerationMessageId: String? = null,
        regexIsEdit: Boolean = false,
    ): Boolean {
        return generationCoordinator.sendMessageWithRole(
            text = text,
            attachments = attachments,
            messageRole = messageRole,
            regenerationMessageId = regenerationMessageId,
            regexIsEdit = regexIsEdit,
            uiState = _uiState,
            scope = viewModelScope,
            characterScriptJob = tavern.characterScriptJob,
        )
    }

    fun regenerateResponse(messageId: String): Boolean {
        return generationCoordinator.regenerateResponse(
            messageId = messageId,
            uiState = _uiState,
            scope = viewModelScope,
            characterScriptJob = tavern.characterScriptJob,
        )
    }

    /** 长按发送键：重新生成最近一次回复（AI 楼层走 swipe 重生成；user 楼层直接补一条回复）。 */
    fun regenerateLatestReply(): Boolean =
        generationCoordinator.regenerateLatestReply(_uiState, viewModelScope, tavern.characterScriptJob)

    fun stopGeneration() {
        generationCoordinator.stopGeneration(_uiState, viewModelScope)
    }

    fun swipeMessage(messageIndex: Int, direction: Int) {
        messageActions.swipeMessage(
            messageIndex = messageIndex,
            direction = direction,
            state = _uiState.value,
            scope = viewModelScope,
            onSessionUpdated = _uiState::applySessionUpdate,
            onError = { err -> _uiState.update { it.copy(error = err) } },
            onSwipeCommitted = { updated ->
                ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.MESSAGE_SWIPED, messageIndex)
                ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.MESSAGE_UPDATED, messageIndex)
                ChatTavernAdapter.emitRenderedEventForMessage(extensionHost, messageIndex, updated, "swipe")
            },
        )
    }

    fun editMessage(messageIndex: Int, newContent: String) {
        val editSession = _uiState.value.currentSession
        messageActions.editMessage(
            messageIndex = messageIndex,
            newContent = newContent,
            state = _uiState.value,
            scope = viewModelScope,
            onSessionUpdated = _uiState::applySessionUpdate,
            onError = { err -> _uiState.update { it.copy(error = err) } },
            onEditCommitted = { updated ->
                ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.MESSAGE_EDITED, messageIndex)
                ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.MESSAGE_UPDATED, messageIndex)
                ChatTavernAdapter.emitRenderedEventForMessage(extensionHost, messageIndex, updated, "edit")
                // Edited floors rescan for media tags: newly pasted [image] blocks enqueue,
                // existing records re-key by promptHash instead of regenerating.
                if (editSession != null) {
                    val hookSession = editSession.copy(
                        messages = editSession.messages.map { if (it.id == updated.id) updated else it },
                    )
                    mediaCoordinator.onMessageFinalized(hookSession, updated.id)
                }
            },
            onUserMessageEdit = { baseSession, trimmedSession, trimmedMessages, rawContent, attachments, updatedMessage ->
                val reportError: (String) -> Unit = { error -> _uiState.update { it.copy(error = error) } }
                val commit = sessionRuntime.scheduleUiMutation(
                    baseSession, trimmedSession,
                    onSessionUpdated = _uiState::applySessionUpdate,
                    onError = reportError,
                )
                if (commit != null) sessionRuntime.launchAfterCommit(viewModelScope, commit, reportError) {
                    if (_uiState.value.currentSession?.id != baseSession.id) return@launchAfterCommit
                    ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.MESSAGE_EDITED, messageIndex)
                    ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.MESSAGE_UPDATED, messageIndex)
                    ChatTavernAdapter.emitRenderedEventForMessage(extensionHost, messageIndex, updatedMessage, "edit")
                    sendMessageWithRole(rawContent, attachments, MessageRole.User, regexIsEdit = true)
                }
            },
        )
    }

    fun deleteMessage(messageIndex: Int) {
        val target = _uiState.value.messages.getOrNull(messageIndex) ?: return
        val session = _uiState.value.currentSession
        // 消息删除后的图片级联：删掉消息引用的 user/images 文件与对应画廊记录。
        val imageRelatives = target.attachments
            .mapNotNull { it.relativePath.takeIf { rel -> rel.startsWith("user/images/") } }
        messageActions.deleteMessage(
            messageIndex = messageIndex,
            state = _uiState.value,
            scope = viewModelScope,
            onSessionUpdated = _uiState::applySessionUpdate,
            onError = { err -> _uiState.update { it.copy(error = err) } },
            onDeleteCommitted = {
                ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.MESSAGE_DELETED, messageIndex)
                if (session != null) {
                    mediaCoordinator.removeForMessages(session.id, setOf(target.id))
                }
                if (imageRelatives.isNotEmpty() && session != null) {
                    runCatching { images.deleteImageFilesAndGalleryRecords(session.id, imageRelatives) }
                        .onFailure { err -> _uiState.update { it.copy(error = UiStrings.get(S.chatvm_cleanup_images_failed, err.message)) } }
                    images.refreshGeneratedImages(session.id)
                }
            },
        )
    }

    fun deleteGeneratedImage(imageId: String) = images.deleteGeneratedImage(imageId)
    fun setChatBackground(imageBytes: ByteArray) = images.setChatBackground(imageBytes)
    fun clearChatBackground() = images.clearChatBackground()

    fun generateImage(prompt: String, negativePrompt: String, summarizeScene: Boolean, selectedEngine: String? = null) =
        images.generateImage(prompt, negativePrompt, summarizeScene, selectedEngine, generationCoordinator.isGenerating)

    fun stopImageGeneration() = images.stopImageGeneration()

    fun clearImageError() {
        _uiState.update { it.copy(imageGenError = null) }
    }

    fun selectPersona(personaId: String) {
        val persona = _uiState.value.personas.firstOrNull { it.id == personaId } ?: return
        _uiState.update { it.copy(selectedPersona = persona) }
        viewModelScope.launch {
            ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.PERSONA_CHANGED, persona.name)
        }
    }

    fun clearError() {
        _uiState.update { it.copy(error = null) }
    }

    fun currentRuntimeToken(sessionId: String?): RuntimeToken? =
        sessionRuntime.currentRuntimeToken(sessionId)

    fun tavernMessageContextJson(token: RuntimeToken?, fields: Set<String>? = null): String =
        ChatTavernAdapter.tavernMessageContextJson(token, _uiState.value, promptEngine, sessionRuntime, extensionHost, fields)

    fun tavernMessageVariablesJson(token: RuntimeToken?): String = tavern.tavernMessageVariablesJson(token)

    fun tavernMessageScopedVariablesJson(token: RuntimeToken?, messageId: String, payload: String): String =
        tavern.tavernMessageScopedVariablesJson(token, messageId, payload)

    fun handleTavernMessageRequest(
        operation: String,
        payloadJson: String,
        onSetInput: (String) -> Unit,
        callback: (Boolean, String) -> Unit,
        token: RuntimeToken?,
    ) {
        ChatTavernAdapter.handleTavernMessageRequest(
            operation = operation,
            payloadJson = payloadJson,
            onSetInput = onSetInput,
            callback = callback,
            token = token,
            uiState = _uiState,
            scope = viewModelScope,
            sessionRuntime = sessionRuntime,
            extensionHost = extensionHost,
            promptEngine = promptEngine,
            dataStore = dataStore,
            characterScriptJob = tavern.characterScriptJob,
            loadedCharacterScriptExtensionId = { tavern.loadedCharacterScriptExtensionId },
            messageActions = messageActions,
            onDeleteMessage = ::deleteMessage,
            onSendMessage = ::sendMessage,
            onSendMessageWithRole = { text, attachments, role ->
                sendMessageWithRole(text, attachments, role)
            },
        )
    }

    override fun onCleared() {
        tavern.unbind()
        super.onCleared()
    }
}

class ChatViewModelFactory(
    private val dataStore: StDataStore,
    private val providerRegistry: ProviderRegistry,
    private val promptEngine: PromptEngine,
    private val secretStore: SecretStore,
    private val extensionHost: ExtensionHost,
    private val permissionManager: ExtensionPermissionManager,
    private val externalChatWritePort: MutableExternalChatWritePort? = null,
    private val extraActiveWorldBooks: (suspend (String, List<WorldBook>) -> List<WorldBook>)? = null,
    private val mediaSettingsChanges: Flow<app.tellev.core.media.MediaGenSettings>? = null,
) : androidx.lifecycle.ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(ChatViewModel::class.java)) {
            return ChatViewModel(
                dataStore = dataStore,
                providerRegistry = providerRegistry,
                promptEngine = promptEngine,
                secretStore = secretStore,
                extensionHost = extensionHost,
                permissionManager = permissionManager,
                externalChatWritePort = externalChatWritePort,
                extraActiveWorldBooks = extraActiveWorldBooks,
                mediaSettingsChanges = mediaSettingsChanges,
            ) as T
        }
        throw IllegalArgumentException("未知 ViewModel 类型：${modelClass.name}")
    }
}
