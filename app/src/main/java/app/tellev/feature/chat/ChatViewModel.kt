package app.tellev.feature.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.tellev.core.extension.ExtensionHost
import app.tellev.core.extension.ExtensionPermissionManager
import app.tellev.core.extension.MutableExternalChatWritePort
import app.tellev.core.extension.RuntimeToken
import app.tellev.core.extension.StEventCatalog
import app.tellev.core.i18n.S
import app.tellev.core.media.MediaGenSettingsStore
import app.tellev.core.media.MediaGenerationStore
import app.tellev.core.i18n.UiStrings
import app.tellev.core.memory.MemoryMode
import app.tellev.core.memory.MemoryService
import app.tellev.core.model.Attachment
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.ChatSession
import app.tellev.core.model.MessageRole
import app.tellev.core.model.WorldBook
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.postSessionsDeleted
import app.tellev.core.plugin.postChatCommit
import app.tellev.core.plugin.builtin.ChatEngineCommand
import app.tellev.core.plugin.builtin.ChatEditor
import app.tellev.core.plugin.builtin.LiveChatStateBridge
import app.tellev.core.prompt.PromptEngine
import app.tellev.core.provider.GenerationRuntimeResolver
import app.tellev.core.provider.ProviderRegistry
import app.tellev.core.security.SecretStore
import app.tellev.core.storage.GeneratedImageStore
import app.tellev.core.storage.StDataStore
import app.tellev.core.wechat.dismissWechatBranchBanner
import app.tellev.core.wechat.wechatBranchStatus
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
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
    private val pluginHub: PluginHub? = null,
    sharedMemoryService: MemoryService? = null,
    liveChatState: LiveChatStateBridge? = null,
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
     * 返回 null 的三种情况：会话不是当前打开的这个（微信绑定的就是当前会话，正常不会
     * 发生）、楼层已不在、或正文正在生成（流式落盘和这个写回会抢同一层）。
     */
    suspend fun rewriteFloorText(
        sessionId: String,
        messageId: String,
        newContent: String,
    ): ChatSession? {
        val state = _uiState.value
        if (state.isGenerating) return null
        val base = state.currentSession?.takeIf { it.id == sessionId } ?: return null
        val index = base.messages.indexOfFirst { it.id == messageId }
        if (index < 0) return null
        val original = base.messages[index]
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
        return runCatching {
            sessionRuntime.persistSessionMutation(base, updated) { upd ->
                _uiState.update {
                    if (it.currentSession?.id == upd.id) it.copy(currentSession = upd, messages = upd.messages) else it
                }
            }
            updated
        }.getOrNull()
    }

    /**
     * 向指定主线会话末尾追加一条楼层（微信剧情分支融入旁白楼用）：会话正打开时走
     * [ChatSessionRuntime.persistSessionMutation] 同步刷新 state（防旧 state 覆盖），未打开
     * 时读盘 + 三方合并提交。主线正在生成且正是该会话时拒绝（返回 null）。
     */
    suspend fun appendFloorToSession(sessionId: String, message: ChatMessage): ChatSession? {
        val state = _uiState.value
        if (state.isGenerating && state.currentSession?.id == sessionId) return null
        return runCatching {
            val current = state.currentSession?.takeIf { it.id == sessionId }
            if (current != null) {
                if (current.messages.any { it.id == message.id }) return@runCatching current
                val updated = current.copy(messages = current.messages + message)
                sessionRuntime.persistSessionMutation(current, updated) { upd ->
                    _uiState.update {
                        if (it.currentSession?.id == upd.id) it.copy(currentSession = upd, messages = upd.messages) else it
                    }
                }
                _uiState.value.currentSession ?: updated
            } else {
                val base = dataStore.readChatSession(sessionId)
                if (base.messages.any { it.id == message.id }) return@runCatching base
                dataStore.commitChatMutation(base, base.copy(messages = base.messages + message))
            }
        }.getOrNull()
    }

    /**
     * 从指定主线会话删除一条楼层（撤销分支合并用）。楼层已不在时视作成功（返回当前会话）；
     * 主线正在生成且正是该会话时拒绝（返回 null）。
     */
    suspend fun removeFloorFromSession(sessionId: String, messageId: String): ChatSession? {
        val state = _uiState.value
        if (state.isGenerating && state.currentSession?.id == sessionId) return null
        return runCatching {
            val current = state.currentSession?.takeIf { it.id == sessionId }
            if (current != null) {
                if (current.messages.none { it.id == messageId }) return@runCatching current
                val updated = current.copy(messages = current.messages.filterNot { it.id == messageId })
                sessionRuntime.persistSessionMutation(current, updated) { upd ->
                    _uiState.update {
                        if (it.currentSession?.id == upd.id) it.copy(currentSession = upd, messages = upd.messages) else it
                    }
                }
                _uiState.value.currentSession ?: updated
            } else {
                val base = dataStore.readChatSession(sessionId)
                if (base.messages.none { it.id == messageId }) return@runCatching base
                dataStore.commitChatMutation(base, base.copy(messages = base.messages.filterNot { it.id == messageId }))
            }
        }.getOrNull()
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
    private val messageActions = ChatMessageActions(sessionRuntime, promptEngine, { _uiState.value }, pluginHub = pluginHub,
        // Pinpoints the script whose write reverted the greeting (MVU init, preset scripts).
        onGreetingRebuilt = { android.util.Log.i("tellev-greeting", it) })
    private val runtimeResolver = GenerationRuntimeResolver(dataStore, providerRegistry, secretStore, extraActiveWorldBooks)
    private val memoryService = sharedMemoryService ?: MemoryService(dataStore, providerRegistry, secretStore)
    private val generatedImageStore = GeneratedImageStore(dataStore.layout)
    // Manual button and media auto-generation share one settings store instance.
    private val mediaSettingsStore = MediaGenSettingsStore(
        app.tellev.core.extension.ExtensionSettingsStore(dataStore.layout.extensions), secretStore,
    )
    private val imageGenCoordinator = ChatImageGenerationCoordinator(
        dataStore, providerRegistry, secretStore, generatedImageStore, mediaSettingsStore, pluginHub = pluginHub,
    )
    private val mediaCoordinator = MediaGenerationCoordinator(
        dataStore = dataStore,
        providerRegistry = providerRegistry,
        secretStore = secretStore,
        mediaStore = MediaGenerationStore(dataStore.layout),
        settingsStore = mediaSettingsStore,
        scope = viewModelScope,
        pluginHub = pluginHub,
        excludedRangesProvider = { text ->
            val hub = pluginHub
            if (hub != null) {
                // 当 PluginHub 活跃时完全信任通用 ContentRegionRegistry：
                // 微信插件启用时自动声明占有 <wechat>/<moments>，禁用后自动撤销归属，无需硬编码微信解析器。
                hub.findContentRegions(text, exclusiveOnly = true, excludingPluginId = "tellev.media")
                    .map { it.range }
            } else {
                app.tellev.core.wechat.WechatReplyParser.phoneBlockRanges(text)
            }
        },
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

    internal suspend fun detachLibraryRecords(records: List<app.tellev.core.media.MediaRecord>) =
        mediaCoordinator.detachLibraryRecords(records)

    fun deleteMediaRecords(records: List<app.tellev.core.media.MediaRecord>) =
        mediaCoordinator.deleteMedia(records)

    // ── 微信剧情分支状态（正文注入静音提示，2026-12-27）：当前会话的分支清单 ──
    private val _wechatBranches = MutableStateFlow<List<app.tellev.core.wechat.WxBranchStatus>>(emptyList())

    /** 当前会话的剧情分支状态；未合并分支会让对应主角的微信聊天在正文注入里静音。 */
    val wechatBranches: StateFlow<List<app.tellev.core.wechat.WxBranchStatus>> = _wechatBranches

    /** 重读当前会话的剧情分支状态（进正文页 / 退出微信层 / 切会话时调用）。 */
    fun refreshWechatBranches() {
        val sessionId = _uiState.value.currentSession?.id
        if (sessionId == null) {
            _wechatBranches.value = emptyList()
            return
        }
        viewModelScope.launch {
            val branches = runCatching { dataStore.listWechatBranchSessions(sessionId) }.getOrDefault(emptyList())
            if (_uiState.value.currentSession?.id != sessionId) return@launch
            _wechatBranches.value = branches.mapNotNull { it.wechatBranchStatus() }
        }
    }

    /**
     * 「分支进行中」横幅点 × 关闭（2026-12-28，记住关闭）：落进该分支元数据
     * （[dismissWechatBranchBanner]），正文横幅与微信窗口共用一份；调用方负责推进
     * `wechatBranchRevision` 让两处重查。分支清单（状态弹窗 / 列表页）不受影响。
     */
    fun dismissBranchBanner(branchId: String) {
        viewModelScope.launch {
            runCatching { dismissWechatBranchBanner(dataStore, branchId) }
        }
    }

    private val generationCoordinator = ChatGenerationCoordinator(
        dataStore, providerRegistry, promptEngine, extensionHost, sessionRuntime, runtimeResolver, memoryService,
        awaitMessagePreparations = { messageActions.awaitPreparations() },
        onMessageFinalized = { session, messageId, stream -> mediaCoordinator.onMessageFinalized(session, messageId, stream) },
        onStreamingText = { session, text, isRegeneration, stream ->
            mediaCoordinator.onStreamingText(session.id, text, isRegeneration, stream)
        },
        onStreamEnded = mediaCoordinator::endStream,
        pluginHub = pluginHub,
    )

    private val engine = ChatEngineDispatch(pluginHub, _uiState, viewModelScope, ::executeOfficialCommand)
    internal val pendingEngineSessions get() = engine.pendingSessions
    internal val enginePreviews get() = engine.previews

    private val tavern = ChatTavernBindings(
        viewModelScope, _uiState, dataStore, sessionRuntime, extensionHost, permissionManager,
        externalChatWritePort, messageActions, generationCoordinator, promptEngine,
        pendingEngineRequest = { it in pendingEngineSessions.value },
        stopMain = ::stopGeneration,
    )
    private val images = ChatImageActions(viewModelScope, _uiState, dataStore, sessionRuntime, imageGenCoordinator)
    private val memory = ChatMemoryActions(viewModelScope, _uiState, sessionRuntime, memoryService, pluginHub)
    private val sessions = ChatSessionController(
        viewModelScope, _uiState, dataStore, sessionRuntime, promptEngine, extensionHost, tavern, memory, images,
        deleteRelatedData = { id ->
            pluginHub?.postSessionsDeleted(listOf(id))
            mediaCoordinator.deleteSessionMedia(id)
            onSessionDeleted?.invoke(id)
        },
    )

    init {
        // Keep native endpoints alive across navigation, chat UI replacement and activity recreation.
        if (liveChatState != null) {
            viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) { engine.publish(liveChatState) }
        }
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

        if (pluginHub != null) {
            sessionRuntime.onMessagesCommitted = pluginHub::postChatCommit
            memory.observeConnections()
            viewModelScope.launch { pluginHub.observeActiveChat(uiState) }
            viewModelScope.launch {
                combine(pluginHub.profileStore.state, pluginHub.permissionStore.state, pluginHub.servicesSnapshot) { _, _, _ ->
                    imageGenCoordinator.mediaSelection()
                }.distinctUntilChanged().collectLatest { images.refreshImageGenAvailability() }
            }
        }
        tavern.bind()
        ChatDataObserver(
            viewModelScope, _uiState, dataStore, secretStore, sessionRuntime, runtimeResolver, tavern, images,
        ).start()
    }

    fun selectCharacter(characterId: String) = engine.submit(ChatEngineCommand.SelectCharacter(characterId))
    fun deselectCharacter() = engine.submit(ChatEngineCommand.DeselectCharacter)
    fun createNewSession() = engine.submit(ChatEngineCommand.CreateSession)
    fun switchSession(sessionId: String) = engine.submit(ChatEngineCommand.SwitchSession(sessionId))
    fun refreshSessions() = sessions.refreshSessions()
    fun renameSession(sessionId: String, title: String) {
        if (title.isNotBlank()) engine.submit(ChatEngineCommand.RenameSession(sessionId, title.trim()))
    }
    fun deleteSessions(sessionIds: Collection<String>) {
        if (sessionIds.isNotEmpty()) engine.submit(ChatEngineCommand.DeleteSessions(sessionIds.distinct()))
    }
    fun selectPreset(presetId: String) = engine.submit(ChatEngineCommand.SelectPreset(presetId))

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

    suspend fun sendMessage(text: String, attachments: List<Attachment> = emptyList()): Boolean =
        engine.dispatch(ChatEngineCommand.Send(text, attachments))

    suspend fun regenerateResponse(messageId: String): Boolean =
        engine.dispatch(ChatEngineCommand.Regenerate(messageId))

    // Keep the target ID across dispatch so a delayed command cannot answer a different floor.
    fun regenerateLatestReply() {
        val target = _uiState.value.messages.lastOrNull()
        if (target == null) {
            _uiState.update { it.copy(error = UiStrings.get(S.chatgenco_regen_last_only)) }
            return
        }
        engine.submit(ChatEngineCommand.Regenerate(target.id))
    }

    fun stopGeneration() = engine.submit(ChatEngineCommand.Stop)

    // This is the endpoint of Tellev's official engine. Never route back to the public UI methods.
    private suspend fun executeOfficialCommand(command: ChatEngineCommand): Boolean {
        val editor = kotlinx.coroutines.currentCoroutineContext()[ChatEditor]
        val current = _uiState.value
        fun index(id: String) = current.messages.indexOfFirst { it.id == id }.takeIf { it >= 0 && !current.isLoading }
        fun listed(id: String) = current.currentSession?.id == id || current.sessions.any { it.id == id }
        when (command) {
            is ChatEngineCommand.Send -> {
                if (_uiState.value.isLoading) return false
                if (command.editMessageId != null) return editAndRegenerate(command)
                return sendNative(command)
            }
            is ChatEngineCommand.Regenerate -> {
                val last = _uiState.value.messages.lastOrNull()
                return if (last?.id == command.messageId && last.role == MessageRole.User) {
                    generationCoordinator.regenerateLatestReply(_uiState, viewModelScope, tavern.characterScriptJob)
                } else {
                    generationCoordinator.regenerateResponse(command.messageId, _uiState, viewModelScope, tavern.characterScriptJob)
                }
            }
            ChatEngineCommand.Stop -> generationCoordinator.stopGeneration(_uiState, viewModelScope)
            is ChatEngineCommand.SelectCharacter -> sessions.selectCharacter(command.characterId, editor)
            is ChatEngineCommand.SwitchSession -> sessions.switchSession(command.sessionId, editor)
            ChatEngineCommand.CreateSession -> sessions.createNewSession(editor)
            ChatEngineCommand.DeselectCharacter -> sessions.deselectCharacter()
            is ChatEngineCommand.RenameSession -> {
                if (!listed(command.sessionId)) return false
                sessions.renameSession(command.sessionId, command.title)
            }
            is ChatEngineCommand.DeleteSessions -> {
                if (!command.sessionIds.all(::listed)) return false
                sessions.deleteSessions(command.sessionIds, editor)
            }
            is ChatEngineCommand.SwipeMessage -> {
                val position = index(command.messageId) ?: return false
                if (current.messages[position].swipes.isEmpty()) return false
                swipeNative(position, command.direction, editor)
            }
            is ChatEngineCommand.EditMessage -> {
                val position = index(command.messageId) ?: return false
                if (current.messages[position].role == MessageRole.User) return false // use send with editMessageId
                editNative(position, command.content, editor)
            }
            is ChatEngineCommand.ReplaceText -> {
                if (current.isLoading || current.isGenerating) return false
                val base = current.currentSession ?: return false
                val updated = command.applyTo(base) ?: return false
                return try {
                    sessionRuntime.persistSessionMutation(base, updated) { committed ->
                        _uiState.update { state ->
                            if (state.currentSession?.id == base.id && state.runtimeGeneration == current.runtimeGeneration) {
                                state.copy(currentSession = committed, messages = committed.messages)
                            } else state
                        }
                    }
                    true
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
            }
            is ChatEngineCommand.DeleteMessage -> deleteNative(index(command.messageId) ?: return false)
            is ChatEngineCommand.SelectPreset -> {
                if (current.presets.none { it.id == command.presetId }) return false
                sessions.selectPreset(command.presetId)
            }
            is ChatEngineCommand.SelectPersona -> {
                if (current.personas.none { it.id == command.personaId }) return false
                selectPersonaNative(command.personaId)
            }
        }
        return true
    }

    private fun sendNative(command: ChatEngineCommand.Send): Boolean =
        generationCoordinator.sendMessageWithRole(
            text = command.text,
            attachments = command.attachments,
            messageRole = command.role,
            regexIsEdit = command.editMessageId != null,
            editedMessageId = command.editMessageId,
            uiState = _uiState,
            scope = viewModelScope,
            characterScriptJob = tavern.characterScriptJob,
        )

    private fun editAndRegenerate(command: ChatEngineCommand.Send): Boolean {
        val base = _uiState.value.currentSession ?: return false
        val index = base.messages.indexOfFirst { it.id == command.editMessageId && it.role == MessageRole.User }
        if (index < 0 || _uiState.value.isGenerating) return false
        val updated = editedChatMessage(base.messages[index], command.text)
        val reportError: (String) -> Unit = { error -> _uiState.update { it.copy(error = error) } }
        val commit = sessionRuntime.scheduleUiMutation(
            base, base.copy(messages = base.messages.take(index)),
            onSessionUpdated = _uiState::applySessionUpdate,
            onError = reportError,
        ) ?: return false
        sessionRuntime.launchAfterCommit(viewModelScope, commit, reportError) {
            if (_uiState.value.currentSession?.id != base.id) return@launchAfterCommit
            ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.MESSAGE_EDITED, index)
            ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.MESSAGE_UPDATED, index)
            ChatTavernAdapter.emitRenderedEventForMessage(extensionHost, index, updated, "edit")
            sendNative(command)
        }
        return true
    }

    fun swipeMessage(messageIndex: Int, direction: Int) {
        val target = _uiState.value.messages.getOrNull(messageIndex) ?: return
        if (direction == 1 || direction == -1) engine.submit(ChatEngineCommand.SwipeMessage(target.id, direction))
    }

    private fun swipeNative(messageIndex: Int, direction: Int, editor: ChatEditor?) {
        messageActions.swipeMessage(
            editor = editor,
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
        val state = _uiState.value
        if (state.isLoading) return
        val target = state.messages.getOrNull(messageIndex) ?: return
        if (target.role == MessageRole.User) {
            engine.submit(ChatEngineCommand.Send(newContent, target.attachments, editMessageId = target.id))
        } else engine.submit(ChatEngineCommand.EditMessage(target.id, newContent))
    }

    private fun editNative(messageIndex: Int, newContent: String, editor: ChatEditor?) {
        val editSession = _uiState.value.currentSession
        messageActions.editMessage(
            editor = editor,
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
            onUserMessageEdit = { _, _, _, rawContent, attachments, message ->
                engine.submit(ChatEngineCommand.Send(rawContent, attachments, editMessageId = message.id))
            },
        )
    }

    fun deleteMessage(messageIndex: Int) {
        val target = _uiState.value.messages.getOrNull(messageIndex) ?: return
        engine.submit(ChatEngineCommand.DeleteMessage(target.id))
    }

    private fun deleteNative(messageIndex: Int) {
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

    fun selectPersona(personaId: String) = engine.submit(ChatEngineCommand.SelectPersona(personaId))

    private fun selectPersonaNative(personaId: String) {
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
            pluginHub = pluginHub,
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
            onSendMessage = { sendMessage(it) },
            onSendMessageWithRole = { text, attachments, role ->
                engine.dispatch(ChatEngineCommand.Send(text, attachments, role))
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
    private val pluginHub: PluginHub? = null,
    private val sharedMemoryService: MemoryService? = null,
    private val liveChatState: LiveChatStateBridge? = null,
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
                pluginHub = pluginHub,
                sharedMemoryService = sharedMemoryService,
                liveChatState = liveChatState,
            ) as T
        }
        throw IllegalArgumentException("未知 ViewModel 类型：${modelClass.name}")
    }
}
