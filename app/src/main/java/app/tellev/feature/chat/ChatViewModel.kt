package app.tellev.feature.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.tellev.core.extension.ExternalChatWritePort
import app.tellev.core.extension.ExtensionHost
import app.tellev.core.extension.CharacterTavernHelperScripts
import app.tellev.core.extension.ExtensionPermissionManager
import app.tellev.core.extension.MutableExternalChatWritePort
import app.tellev.core.extension.RuntimeToken
import app.tellev.core.extension.StEventCatalog
import app.tellev.core.i18n.S
import app.tellev.core.media.MediaGenSettingsStore
import app.tellev.core.media.MediaGenerationStore
import app.tellev.core.i18n.UiStrings
import app.tellev.core.model.Attachment
import app.tellev.core.model.CharacterCard
import app.tellev.core.model.CharacterSummary
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.ChatSessionSummary
import app.tellev.core.model.toSummary
import app.tellev.core.model.ChatSession
import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.MessageRole
import app.tellev.core.model.Persona
import app.tellev.core.model.WorldBook
import app.tellev.core.memory.MemoryMode
import app.tellev.core.memory.MemoryRecord
import app.tellev.core.memory.MemoryService
import app.tellev.core.memory.withMemoryMode
import app.tellev.core.prompt.PromptEngine
import app.tellev.core.provider.GenerationRuntimeResolver
import app.tellev.core.provider.ProviderConfig
import app.tellev.core.provider.ProviderConfigPersistence
import app.tellev.core.provider.ProviderRegistry
import app.tellev.core.provider.presetCategoryForProvider
import app.tellev.core.security.SecretStore
import app.tellev.core.storage.GeneratedImage
import app.tellev.core.storage.GeneratedImageStore
import app.tellev.core.storage.StDataStore
import app.tellev.feature.chat.ChatSessionInit.withCharacterGreetingSwipes
import app.tellev.feature.chat.ChatSessionInit.withProcessedGreeting
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

data class ChatUiState(
    val globalRegexScripts: kotlinx.serialization.json.JsonArray = kotlinx.serialization.json.JsonArray(emptyList()),
    val runtimeGeneration: Long = -1,
    val characters: List<CharacterSummary> = emptyList(),
    // Card file per character id for the character picker list (card = avatar).
    val characterAvatarFiles: Map<String, File?> = emptyMap(),
    val selectedCharacter: CharacterCard? = null,
    /** Available after the selected card's TavernHelper runtime has loaded. */
    val characterUiExtensionId: String? = null,
    // The selected character's card file (PNG/WebP/JSON): the card image is
    // the avatar. Null when no character is selected or the card file is gone;
    // JSON cards fall back to the initials badge on decode failure.
    val characterAvatarFile: File? = null,
    val currentSession: ChatSession? = null,
    // Per-session chat background: chat_metadata["background"] resolved to a
    // file under st-data/backgrounds. Null = plain surface color.
    val chatBackgroundFile: File? = null,
    val messages: List<ChatMessage> = emptyList(),
    val isGenerating: Boolean = false,
    val streamingText: String = "",
    val streamingReasoning: String = "",
    val selectedProvider: String = "openai-compatible",
    val providerConfig: ProviderConfig? = null,
    val personas: List<Persona> = emptyList(),
    val selectedPersona: Persona? = null,
    val worldBooks: List<WorldBook> = emptyList(),
    val disabledWorldIds: Set<String> = emptySet(),
    val presets: List<GenerationPreset> = emptyList(),
    val selectedPreset: GenerationPreset? = null,
    val sessions: List<ChatSessionSummary> = emptyList(),
    val error: String? = null,
    val memoryStatus: String? = null,
    val memoryRecords: List<MemoryRecord> = emptyList(),
    val memoryNeedsRebuild: Boolean = false,
    val memoryPluginEnabled: Boolean = false,
    val memoryVectorEnabled: Boolean = false,
    val isLoading: Boolean = false,
    // ── 生图：仅在至少一个引擎已配置时对 UI 可见 ──
    val imageGenAvailable: Boolean = false,
    val configuredImageEngines: Set<String> = emptySet(),
    val imageEngine: String? = null,
    val isGeneratingImage: Boolean = false,
    val imageGenStatus: String? = null,
    val imageGenError: String? = null,
    val generatedImages: List<GeneratedImage> = emptyList(),
    /** Last failed scene summary, kept in memory for user inspection; never written to logcat. */
    val imageGenDiagnostic: String? = null,
)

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
    private val extraActiveWorldBooks: (suspend (List<WorldBook>) -> List<WorldBook>)? = null,
    /** Settings-screen media settings saves; a gate flip rescans the latest floor. */
    private val mediaSettingsChanges: Flow<app.tellev.core.media.MediaGenSettings>? = null,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    /**
     * Called once a chat session has been deleted, for data another module keeps per session
     * (the WeChat phone). Set by the root; it must not throw.
     */
    var onSessionDeleted: ((String) -> Unit)? = null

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
    private val mediaSettingsStore = app.tellev.core.media.MediaGenSettingsStore(
        app.tellev.core.extension.ExtensionSettingsStore(dataStore.layout.extensions),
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

    fun deleteMediaRecords(records: List<app.tellev.core.media.MediaRecord>) =
        mediaCoordinator.deleteMedia(records)

    private val generationCoordinator = ChatGenerationCoordinator(
        dataStore, providerRegistry, promptEngine, extensionHost, sessionRuntime, runtimeResolver, memoryService,
        awaitMessagePreparations = { messageActions.awaitPreparations() },
        onMessageFinalized = { session, messageId -> mediaCoordinator.onMessageFinalized(session, messageId) },
        onStreamingText = { session, text, isRegeneration -> mediaCoordinator.onStreamingText(session.id, text, isRegeneration) },
    )

    private var characterScriptJob: Job? = null
    @Volatile
    private var loadedCharacterScriptExtensionId: String? = null
    @Volatile
    private var loadedCharacterScriptSource: String? = null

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
        // The extension virtual API saves/appends chats straight to storage; these hooks
        // keep those writes out of the coordinator's in-flight tail and re-adopt the
        // disk revision afterwards, so a script write can no longer poison the session.
        externalChatWritePort?.register(object : ExternalChatWritePort {
            override suspend fun quiesce(sessionId: String) {
                val token = sessionRuntime.runtimeToken?.takeIf { it.sessionId == sessionId } ?: return
                // A poisoned chain must not block the script write either; recovery on the
                // next coordinated action re-arms from whatever this write leaves on disk.
                runCatching { sessionRuntime.sessionWrites.flushWrites(token) }
            }

            override suspend fun notifyWritten(sessionId: String) {
                if (sessionRuntime.runtimeToken?.sessionId != sessionId) return
                runCatching {
                    val adopted = sessionRuntime.observePersisted(sessionId, dataStore.readChatSession(sessionId))
                    if (!_uiState.value.isGenerating) {
                        _uiState.update {
                            if (it.currentSession?.id == sessionId) it.copy(currentSession = adopted, messages = adopted.messages) else it
                        }
                    }
                }
            }
        })

        extensionHost.setContextProvider(
            ChatTavernAdapter.createExtensionContextProvider(
                getCurrentState = { _uiState.value },
                extensionHost = extensionHost,
                sessionRuntime = sessionRuntime,
                onSessionUpdated = { updated ->
                    _uiState.update {
                        if (it.currentSession?.id == updated.id) it.copy(currentSession = updated, messages = updated.messages)
                        else it
                    }
                },
                onSetChatMessage = { index, field, value ->
                    messageActions.setChatMessageFromExtension(index, field, value, _uiState.value) { updated ->
                        _uiState.update {
                            if (it.currentSession?.id == updated.id) it.copy(currentSession = updated, messages = updated.messages)
                            else it
                        }
                    }
                },
                onScriptChatMessages = { before, updated ->
                    messageActions.withScriptRebuiltGreeting(before, updated, _uiState.value, null)
                },
                onGenerateText = { options ->
                    generationCoordinator.generateTextFromExtension(options, _uiState)
                },
                onStopGeneration = { generationId ->
                    if (generationId == null) generationCoordinator.stopAllGeneration(_uiState, viewModelScope)
                    else generationCoordinator.stopGenerationById(generationId)
                },
                onCompatibilityStorage = { operation, payload ->
                    ChatTavernStorage.call(operation, payload, dataStore, _uiState, sessionRuntime)
                },
            ),
        )

        extensionHost.setLocalVariableBackend(
            ChatTavernAdapter.createLocalVariableBackend(
                getCurrentSession = { _uiState.value.currentSession },
                sessionRuntime = sessionRuntime,
                onSessionUpdated = { updated ->
                    _uiState.update {
                        if (it.currentSession?.id == updated.id) it.copy(currentSession = updated, messages = updated.messages)
                        else it
                    }
                },
            ),
        )

        extensionHost.setMessageVariableBackend(
            ChatTavernAdapter.createMessageVariableBackend(
                getCurrentSession = { _uiState.value.currentSession },
                sessionRuntime = sessionRuntime,
                onSessionUpdated = { updated ->
                    _uiState.update {
                        if (it.currentSession?.id == updated.id) it.copy(currentSession = updated, messages = updated.messages)
                        else it
                    }
                },
            ),
        )

        viewModelScope.launch {
            dataStore.globalRegexChanges.collect {
                runCatching { dataStore.readGlobalRegexScripts() }
                    .onSuccess { scripts -> _uiState.update { it.copy(globalRegexScripts = scripts) } }
                    .onFailure { e -> _uiState.update { it.copy(error = e.message) } }
            }
        }
        observeCharacterChanges()
        observePresetChanges()
        observeWorldBookChanges()
        observePersonaChanges()
        observeProviderChanges()
        observeChatChanges()
        loadInitialData()
    }

    private fun observeCharacterChanges() {
        viewModelScope.launch {
            dataStore.characterChanges.collect { characterId ->
                runCatching { dataStore.listCharacters() }
                    .onSuccess { characters ->
                        _uiState.update {
                            it.copy(
                                characters = characters,
                                characterAvatarFiles = ChatSessionAssets.avatarFilesFor(characters, dataStore.layout),
                            )
                        }
                    }
                // A refresh can suspend on disk or script loading. Serialize it with
                // selection so the old card cannot replace the destination's state.
                sessionRuntime.sessionTransitions.withLock {
                    if (_uiState.value.selectedCharacter?.id != characterId) return@withLock
                    runCatching { dataStore.readCharacter(characterId) }
                        .onSuccess { refreshed ->
                            _uiState.update {
                                it.copy(
                                    selectedCharacter = refreshed,
                                    characterAvatarFile = ChatSessionAssets.characterCardFile(refreshed.id, dataStore.layout),
                                )
                            }
                            reloadCharacterTavernHelperScripts(refreshed)
                        }
                        .onFailure { error ->
                            if (error is CancellationException) throw error
                            _uiState.update { it.copy(error = UiStrings.get(S.chatvm_reread_character_failed, error.message)) }
                        }
                }
            }
        }
    }

    private fun observePresetChanges() {
        viewModelScope.launch {
            dataStore.presetChanges.collect { category ->
                val state = _uiState.value
                if (presetCategoryForProvider(state.selectedProvider) != category) return@collect
                runCatching {
                    val presets = dataStore.listPresets().filter { it.category == category }
                    val selectedName = dataStore.readSelectedPresetName(category)
                    val selectedNamed = presets.firstOrNull { it.id == selectedName } ?: presets.firstOrNull()
                    val working = selectedNamed?.let { dataStore.readPreset(category, "in_use") }
                    presets to (working?.copy(id = selectedNamed!!.id, name = selectedNamed.name) ?: selectedNamed)
                }.onSuccess { (presets, selected) ->
                    _uiState.update { it.copy(presets = presets, selectedPreset = selected) }
                }.onFailure { error ->
                    _uiState.update { it.copy(error = UiStrings.get(S.chatvm_reread_preset_failed, error.message)) }
                }
            }
        }
    }

    private fun observeWorldBookChanges() {
        viewModelScope.launch {
            dataStore.worldBookChanges.collect {
                refreshRuntimeState(S.chatvm_reread_worldbook_failed)
            }
        }
    }

    private fun observePersonaChanges() {
        viewModelScope.launch {
            dataStore.personaChanges.collect {
                refreshRuntimeState(S.chatvm_reread_persona_failed)
            }
        }
    }

    private fun observeProviderChanges() {
        viewModelScope.launch {
            secretStore.changes.collect {
                refreshRuntimeState(S.chatvm_reread_provider_failed)
                refreshImageGenAvailability()
            }
        }
    }

    private fun observeChatChanges() {
        viewModelScope.launch {
            dataStore.chatChanges.collect { sessionId ->
                val state = _uiState.value
                if (state.currentSession?.id != sessionId || state.isGenerating) return@collect
                runCatching {
                    val refreshed = dataStore.readChatSession(sessionId)
                    val visible = sessionRuntime.observePersisted(sessionId, refreshed)
                    _uiState.update {
                        if (it.currentSession?.id != sessionId || it.isGenerating) it
                        else it.copy(
                            currentSession = visible,
                            messages = visible.messages,
                            chatBackgroundFile = ChatSessionAssets.chatBackgroundFileFor(visible, dataStore.layout),
                        )
                    }
                }.onFailure { error ->
                    // 已删除的会话（删除级联会发出 change 事件）不算读取失败。
                    if (!error.message.orEmpty().contains("Chat session not found")) {
                        _uiState.update { it.copy(error = UiStrings.get(S.chatvm_read_session_state_failed, error.message)) }
                    }
                }
            }
        }
    }

    private suspend fun refreshRuntimeState(errorKey: String) {
        val selectedPersonaId = _uiState.value.selectedPersona?.id
        runCatching { runtimeResolver.resolve(selectedPersonaId) }
            .onSuccess { runtime ->
                _uiState.update {
                    it.copy(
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
            }
            .onFailure { error -> _uiState.update { it.copy(error = UiStrings.get(errorKey, error.message)) } }
    }

    private fun loadInitialData() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            try {
                dataStore.bootstrap()

                val globalRegexScripts = dataStore.readGlobalRegexScripts()
                val characters = dataStore.listCharacters()
                val runtime = runtimeResolver.resolve()
                refreshImageGenAvailability()

                _uiState.update {
                    it.copy(
                        globalRegexScripts = globalRegexScripts,
                        characters = characters,
                        characterAvatarFiles = ChatSessionAssets.avatarFilesFor(characters, dataStore.layout),
                        personas = runtime.personas,
                        worldBooks = runtime.worldBooks,
                        disabledWorldIds = runtime.disabledWorldIds,
                        presets = runtime.presets,
                        selectedPreset = runtime.preset,
                        selectedPersona = runtime.persona,
                        selectedProvider = runtime.selectedProviderId,
                        providerConfig = runtime.providerConfig,
                        isLoading = false,
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        error = UiStrings.get(S.chatvm_load_data_failed, e.message),
                    )
                }
            }
        }
    }

    fun selectCharacter(characterId: String) {
        viewModelScope.launch {
            sessionRuntime.sessionTransitions.withLock {
                _uiState.update { it.copy(isLoading = true, error = null) }
                try {
                    retireSessionRuntime()
                    data class Selection(
                        val character: CharacterCard,
                        val session: ChatSession,
                        val allSessions: List<ChatSessionSummary>,
                        val disabledWorldIds: Set<String>,
                    )
                    val selection = withContext(Dispatchers.Default) {
                        val character = dataStore.readCharacter(characterId)
                        val sessions = dataStore.listChatSessionSummaries(characterId = characterId)

                        val session = if (sessions.isNotEmpty()) {
                            val loaded = dataStore.readChatSession(sessions.first().id)
                            loaded.withCharacterGreetingSwipes(character).withProcessedGreeting(
                                character, _uiState.value.selectedPersona?.name ?: "User", promptEngine, _uiState.value.selectedPreset, dataStore.readGlobalRegexScripts(),
                            ).let { upgraded ->
                                if (upgraded != loaded) dataStore.commitChatMutation(loaded, upgraded) else upgraded
                            }
                        } else {
                            ChatSessionInit.createSessionForCharacter(
                                character,
                                _uiState.value.selectedPersona?.name ?: "User",
                                dataStore,
                                promptEngine, _uiState.value.selectedPreset, dataStore.readGlobalRegexScripts(),
                            )
                        }
                        val allSessions = (listOf(session.toSummary()) + sessions.filterNot { it.id == session.id })
                            .sortedByDescending { it.lastMessageAtMillis }

                        val allWorldBooks = dataStore.listWorldBooks()
                        val embeddedId = StDataStore.embeddedCharacterBookId(characterId)
                        val ownWorldBookIds = buildSet {
                            add(embeddedId)
                            app.tellev.core.model.CharacterWorldBinding.linkedWorldBookNames(character).forEach { name ->
                                allWorldBooks
                                    .firstOrNull { it.name.equals(name, ignoreCase = true) || it.id == name }
                                    ?.let { add(it.id) }
                            }
                        }
                        val otherEmbeddedIds = allWorldBooks
                            .map { it.id }
                            .filter {
                                it.endsWith(StDataStore.EMBEDDED_CHARACTER_BOOK_SUFFIX) &&
                                    it !in ownWorldBookIds
                            }
                        val disabledWorldIds =
                            (dataStore.readDisabledWorldIds() + otherEmbeddedIds) - ownWorldBookIds
                        dataStore.saveDisabledWorldIds(disabledWorldIds)
                        Selection(character, session, allSessions, disabledWorldIds)
                    }
                    val character = selection.character
                    val session = selection.session
                    val token = sessionRuntime.activateSessionWrites(session)

                    _uiState.update {
                        it.copy(
                            runtimeGeneration = token.generation,
                            selectedCharacter = character,
                            characterAvatarFile = ChatSessionAssets.characterCardFile(character.id, dataStore.layout),
                            currentSession = session,
                            messages = session.messages,
                            chatBackgroundFile = ChatSessionAssets.chatBackgroundFileFor(session, dataStore.layout),
                            sessions = selection.allSessions,
                            disabledWorldIds = selection.disabledWorldIds,
                            isLoading = false,
                            memoryStatus = null,
                            memoryRecords = emptyList(),
                        )
                    }
                    refreshMemory(session.id)
                    resumePendingMemory(session.id)

                    val scriptJob = viewModelScope.launch(Dispatchers.Default) {
                        reloadCharacterTavernHelperScripts(character)
                    }
                    characterScriptJob = scriptJob
                    ChatTavernAdapter.emitCharacterSelected(extensionHost, character)
                    imageGenCoordinator.refreshGeneratedImages(session.id) { targetSessionId, images ->
                        _uiState.update { if (it.currentSession?.id == targetSessionId) it.copy(generatedImages = images) else it }
                    }
                    ChatTavernAdapter.emitChatChanged(extensionHost, session)
                    ChatTavernAdapter.emitRenderedEventsForMessages(extensionHost, session.messages)
                    runCatching { scriptJob.join() }
                } catch (e: Exception) {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            error = UiStrings.get(S.chatvm_load_character_failed, e.message),
                        )
                    }
                }
            }
        }
    }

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

    fun deselectCharacter() {
        viewModelScope.launch {
            sessionRuntime.sessionTransitions.withLock {
                try {
                    retireSessionRuntime()
                    _uiState.update {
                        it.copy(
                            selectedCharacter = null,
                            characterAvatarFile = null,
                            currentSession = null,
                            chatBackgroundFile = null,
                            messages = emptyList(),
                            generatedImages = emptyList(),
                            sessions = emptyList(),
                        )
                    }
                    ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.CHAT_CHANGED, "")
                } catch (error: Exception) {
                    _uiState.update { it.copy(error = UiStrings.get(S.chatvm_close_session_failed, error.message)) }
                }
            }
        }
    }

    fun createNewSession() {
        viewModelScope.launch {
            sessionRuntime.sessionTransitions.withLock {
                val character = _uiState.value.selectedCharacter ?: return@withLock
                _uiState.update { it.copy(isLoading = true) }
                try {
                    retireSessionRuntime()
                    val newSession = ChatSessionInit.createSessionForCharacter(
                        character,
                        _uiState.value.selectedPersona?.name ?: "User",
                        dataStore,
                        promptEngine, _uiState.value.selectedPreset, dataStore.readGlobalRegexScripts(),
                    )
                    val token = sessionRuntime.activateSessionWrites(newSession)
                    val sessions = dataStore.listChatSessionSummaries(characterId = character.id)

                    _uiState.update {
                        it.copy(
                            runtimeGeneration = token.generation,
                            currentSession = newSession,
                            messages = newSession.messages,
                            generatedImages = emptyList(),
                            chatBackgroundFile = null,
                            sessions = sessions,
                            memoryStatus = null,
                            memoryRecords = emptyList(),
                        )
                    }
                    refreshMemory(newSession.id)
                    reloadCharacterTavernHelperScripts(character)
                    ChatTavernAdapter.emitChatChanged(extensionHost, newSession)
                    ChatTavernAdapter.emitRenderedEventsForMessages(extensionHost, newSession.messages)
                } catch (e: Exception) {
                    _uiState.update {
                        it.copy(error = UiStrings.get(S.chatvm_create_session_failed, e.message))
                    }
                } finally {
                    _uiState.update { it.copy(isLoading = false) }
                }
            }
        }
    }

    /** First explicit choice wins; existing and new chats use the same path. */
    fun selectMemoryMode(mode: MemoryMode) {
        viewModelScope.launch {
            sessionRuntime.sessionTransitions.withLock {
                val session = _uiState.value.currentSession ?: return@withLock
                if (MemoryMode.of(session) != null) return@withLock
                try {
                    val selected = session.withMemoryMode(mode)
                    sessionRuntime.persistSessionMutation(session, selected) { updated ->
                        _uiState.update { state ->
                            if (state.currentSession?.id == updated.id) state.copy(currentSession = updated) else state
                        }
                    }
                    if (mode != MemoryMode.NONE) memoryService.initialize(_uiState.value.currentSession ?: selected, mode)
                    refreshMemory(session.id)
                    resumePendingMemory(session.id)
                } catch (e: Exception) {
                    _uiState.update { it.copy(error = UiStrings.get(S.chatvm_save_memory_mode_failed, e.message)) }
                }
            }
        }
    }

    fun refreshMemory(sessionId: String? = null) {
        val id = sessionId ?: _uiState.value.currentSession?.id ?: return
        viewModelScope.launch {
            val document = runCatching { memoryService.store.read(id) }.getOrNull()
            val settings = runCatching { memoryService.settings.read() }.getOrNull()
            _uiState.update { state ->
                if (state.currentSession?.id != id) state else state.copy(
                    memoryRecords = document?.records.orEmpty(),
                    memoryNeedsRebuild = document?.needsRebuild == true,
                    memoryStatus = document?.error ?: document?.stage,
                    memoryPluginEnabled = settings?.enabled == true,
                    memoryVectorEnabled = settings?.vectorEnabled == true,
                )
            }
        }
    }

    fun rebuildMemory() {
        val id = _uiState.value.currentSession?.id ?: return
        viewModelScope.launch {
            try {
                memoryService.processPending(id, flushIdle = true, rebuild = true) { stage ->
                    _uiState.update { if (it.currentSession?.id == id) it.copy(memoryStatus = stage) else it }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                _uiState.update { if (it.currentSession?.id == id) it.copy(memoryStatus = UiStrings.get(S.chatvm_memory_rebuild_failed, e.message)) else it }
            } finally {
                refreshMemory(id)
            }
        }
    }

    fun retryMemory() {
        val id = _uiState.value.currentSession?.id ?: return
        viewModelScope.launch {
            try {
                memoryService.processPending(id, force = true) { stage ->
                    _uiState.update { if (it.currentSession?.id == id) it.copy(memoryStatus = stage) else it }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                _uiState.update { if (it.currentSession?.id == id) it.copy(memoryStatus = UiStrings.get(S.chatvm_memory_retry_failed, e.message)) else it }
            }
            refreshMemory(id)
        }
    }

    fun correctMemory(recordId: String, newText: String?) {
        val id = _uiState.value.currentSession?.id ?: return
        viewModelScope.launch {
            try {
                memoryService.correct(id, recordId, newText)
                refreshMemory(id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                _uiState.update { it.copy(error = UiStrings.get(S.chatvm_memory_correct_failed, e.message)) }
            }
        }
    }

    fun rebuildMemoryVectors() {
        val id = _uiState.value.currentSession?.id ?: return
        viewModelScope.launch {
            try {
                memoryService.rebuildVectors(id) { stage ->
                    _uiState.update { if (it.currentSession?.id == id) it.copy(memoryStatus = stage) else it }
                }
                refreshMemory(id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                _uiState.update { if (it.currentSession?.id == id) it.copy(memoryStatus = UiStrings.get(S.chatvm_memory_vectors_failed, e.message)) else it }
            }
        }
    }

    private fun resumePendingMemory(sessionId: String) {
        viewModelScope.launch {
            try {
                memoryService.processPending(sessionId, flushIdle = true) { stage ->
                    _uiState.update { if (it.currentSession?.id == sessionId) it.copy(memoryStatus = stage) else it }
                }
                refreshMemory(sessionId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                _uiState.update { if (it.currentSession?.id == sessionId) it.copy(memoryStatus = UiStrings.get(S.chatvm_memory_resume_failed, e.message)) else it }
            }
        }
    }

    fun switchSession(sessionId: String) {
        viewModelScope.launch {
            sessionRuntime.sessionTransitions.withLock {
                _uiState.update { it.copy(isLoading = true) }
                try {
                    retireSessionRuntime()
                    val loaded = dataStore.readChatSession(sessionId)
                    val upgraded = withContext(Dispatchers.Default) { _uiState.value.selectedCharacter?.let { character ->
                        loaded.withCharacterGreetingSwipes(character).withProcessedGreeting(
                            character, _uiState.value.selectedPersona?.name ?: "User", promptEngine, _uiState.value.selectedPreset, dataStore.readGlobalRegexScripts(),
                        )
                    } ?: loaded }
                    val session = if (upgraded != loaded) dataStore.commitChatMutation(loaded, upgraded) else loaded
                    val token = sessionRuntime.activateSessionWrites(session)
                    _uiState.update {
                        it.copy(
                            runtimeGeneration = token.generation,
                            currentSession = session,
                            messages = session.messages,
                            chatBackgroundFile = ChatSessionAssets.chatBackgroundFileFor(session, dataStore.layout),
                            memoryStatus = null,
                            memoryRecords = emptyList(),
                        )
                    }
                    refreshMemory(session.id)
                    _uiState.value.selectedCharacter?.let { reloadCharacterTavernHelperScripts(it) }
                    imageGenCoordinator.refreshGeneratedImages(session.id) { targetSessionId, images ->
                        _uiState.update { if (it.currentSession?.id == targetSessionId) it.copy(generatedImages = images) else it }
                    }
                    ChatTavernAdapter.emitChatChanged(extensionHost, session)
                    ChatTavernAdapter.emitRenderedEventsForMessages(extensionHost, session.messages)
                } catch (e: Exception) {
                    _uiState.update {
                        it.copy(error = UiStrings.get(S.chatvm_switch_session_failed, e.message))
                    }
                } finally {
                    _uiState.update { it.copy(isLoading = false) }
                }
            }
        }
    }

    private suspend fun retireSessionRuntime() {
        messageActions.awaitPreparations()
        val previousGeneration = generationCoordinator.generationJob
        if (previousGeneration?.isActive == true) generationCoordinator.stopGeneration(_uiState, viewModelScope)
        previousGeneration?.join()
        generationCoordinator.interruptionJob?.join()
        generationCoordinator.clearInterruptionJob()
        characterScriptJob?.cancelAndJoin()
        characterScriptJob = null
        ChatTavernAdapter.unloadCharacterTavernHelperScripts(
            extensionHost,
            loadedCharacterScriptExtensionId,
        ) {
            loadedCharacterScriptExtensionId = it
            loadedCharacterScriptSource = null
            _uiState.update { state -> state.copy(characterUiExtensionId = it) }
        }
        _uiState.value.selectedCharacter?.let {
            extensionHost.unload(ChatTavernAdapter.characterScriptExtensionId(it.id))
        }
        sessionRuntime.retireSessionRuntime(extensionHost)
        synchronized(this) {
            messageVariableToken = null
            messageVariableCache = MessageFrontendVariables()
        }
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
            characterScriptJob = characterScriptJob,
        )
    }

    fun regenerateResponse(messageId: String): Boolean {
        return generationCoordinator.regenerateResponse(
            messageId = messageId,
            uiState = _uiState,
            scope = viewModelScope,
            characterScriptJob = characterScriptJob,
        )
    }

    fun regenerateLastMessage(): Boolean {
        val lastResponse = _uiState.value.messages.lastOrNull() ?: return false
        return regenerateResponse(lastResponse.id)
    }

    /** 长按发送键：重新生成最近一次回复（AI 楼层走 swipe 重生成；user 楼层直接补一条回复）。 */
    fun regenerateLatestReply(): Boolean =
        generationCoordinator.regenerateLatestReply(_uiState, viewModelScope, characterScriptJob)

    fun stopGeneration() {
        generationCoordinator.stopGeneration(_uiState, viewModelScope)
    }

    fun swipeMessage(messageIndex: Int, direction: Int) {
        messageActions.swipeMessage(
            messageIndex = messageIndex,
            direction = direction,
            state = _uiState.value,
            scope = viewModelScope,
            onSessionUpdated = { updated ->
                _uiState.update {
                    if (it.currentSession?.id == updated.id) it.copy(currentSession = updated, messages = updated.messages)
                    else it
                }
            },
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
            onSessionUpdated = { updated ->
                _uiState.update {
                    if (it.currentSession?.id == updated.id) it.copy(currentSession = updated, messages = updated.messages)
                    else it
                }
            },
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
                    onSessionUpdated = { updated ->
                        _uiState.update {
                            if (it.currentSession?.id == updated.id) it.copy(currentSession = updated, messages = updated.messages)
                            else it
                        }
                    },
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
            onSessionUpdated = { updated ->
                _uiState.update {
                    if (it.currentSession?.id == updated.id) it.copy(currentSession = updated, messages = updated.messages)
                    else it
                }
            },
            onError = { err -> _uiState.update { it.copy(error = err) } },
            onDeleteCommitted = {
                ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.MESSAGE_DELETED, messageIndex)
                if (session != null) {
                    mediaCoordinator.removeForMessages(session.id, setOf(target.id))
                }
                if (imageRelatives.isNotEmpty() && session != null) {
                    runCatching { deleteImageFilesAndGalleryRecords(session.id, imageRelatives) }
                        .onFailure { err -> _uiState.update { it.copy(error = UiStrings.get(S.chatvm_cleanup_images_failed, err.message)) } }
                    imageGenCoordinator.refreshGeneratedImages(session.id) { targetSessionId, images ->
                        _uiState.update { if (it.currentSession?.id == targetSessionId) it.copy(generatedImages = images) else it }
                    }
                }
            },
        )
    }

    /** Permanently delete image files under user/images and the gallery records referencing them. */
    private suspend fun deleteImageFilesAndGalleryRecords(sessionId: String, relativePaths: List<String>) {
        withContext(Dispatchers.IO) {
            val store = GeneratedImageStore(dataStore.layout)
            relativePaths.forEach { relative ->
                val file = dataStore.layout.root.resolve(relative).normalize()
                if (file.startsWith(dataStore.layout.userImages)) {
                    runCatching { java.nio.file.Files.deleteIfExists(file) }
                }
            }
            store.read(sessionId)
                .filter { record -> record.attachments.any { it.relativePath in relativePaths } }
                .forEach { store.remove(sessionId, it.id) }
        }
    }

    /** 会话面板打开时刷新列表；持锁防止一次先于重命名启动的刷新把旧标题写回。 */
    fun refreshSessions() {
        viewModelScope.launch {
            sessionRuntime.sessionTransitions.withLock {
                val character = _uiState.value.selectedCharacter ?: return@withLock
                val refreshed = runCatching { dataStore.listChatSessionSummaries(characterId = character.id) }
                    .getOrNull() ?: return@withLock
                if (_uiState.value.selectedCharacter?.id == character.id) {
                    _uiState.update { it.copy(sessions = refreshed) }
                }
            }
        }
    }

    /** 重命名会话：当前会话走写入协调器，后台会话直接提交；标题空串忽略。 */
    fun renameSession(sessionId: String, title: String) {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            sessionRuntime.sessionTransitions.withLock {
                try {
                    val current = _uiState.value.currentSession
                    if (current?.id == sessionId) {
                        sessionRuntime.persistSessionMutation(current, current.copy(title = trimmed)) { updated ->
                            _uiState.update { if (it.currentSession?.id == updated.id) it.copy(currentSession = updated) else it }
                        }
                    } else {
                        val loaded = dataStore.readChatSession(sessionId)
                        dataStore.commitChatMutation(loaded, loaded.copy(title = trimmed))
                    }
                    _uiState.update { state ->
                        state.copy(sessions = state.sessions.map {
                            if (it.id == sessionId) it.copy(title = trimmed) else it
                        })
                    }
                } catch (e: Exception) {
                    _uiState.update { it.copy(error = UiStrings.get(S.chatvm_rename_session_failed, e.message)) }
                }
            }
        }
    }

    fun deleteSession(sessionId: String) = deleteSessions(listOf(sessionId))

    fun deleteSessions(sessionIds: Collection<String>) {
        val ids = sessionIds.distinct()
        viewModelScope.launch {
            sessionRuntime.sessionTransitions.withLock {
                _uiState.update { it.copy(isLoading = true) }
                val character = _uiState.value.selectedCharacter
                val currentId = _uiState.value.currentSession?.id
                val deletingCurrent = currentId != null && currentId in ids
                // 只停「归属于被删会话」的在途生图：当前会话删除时归属即当前；
                // 无条件停会误杀属于其他会话（切换前启动）的生成。
                try {
                    if (ids.any { imageGenCoordinator.activeImageSessionId() == it }) {
                        // 停掉归属于被删会话的在途生图：否则完成后会给已删除的
                        // 会话重建画廊与图片文件，撤销级联清理。
                        stopImageGeneration()
                    }
                    if (deletingCurrent) {
                        retireSessionRuntime()
                    }
                    // 分三个桶记账：gone = 删除与级联都完成；failed = 文件还在、什么都没动；
                    // cleanupFailed = jsonl 已不在但删除半提交或级联抛错。
                    val gone = mutableListOf<String>()
                    val failed = mutableListOf<String>()
                    val cleanupFailed = mutableListOf<String>()
                    var lastError: Throwable? = null
                    for (id in ids) {
                        val deleteError = runCatching { dataStore.deleteChatSession(id) }.exceptionOrNull()
                        // journal 半提交可能抛错但文件已消失：以文件存在性为准。
                        val stillExists = if (deleteError == null) false
                        else runCatching { dataStore.chatSessionExists(id) }.getOrDefault(true)
                        if (stillExists) {
                            failed += id
                            lastError = deleteError
                            continue
                        }
                        // Media auto-generation records and files cascade with the chat;
                        // per-session data of other modules (the WeChat phone) cascades too.
                        val cascadeError = runCatching {
                            mediaCoordinator.deleteSessionMedia(id)
                            onSessionDeleted?.invoke(id)
                        }.exceptionOrNull()
                        if (deleteError == null && cascadeError == null) gone += id
                        else {
                            cleanupFailed += id
                            lastError = cascadeError ?: deleteError
                        }
                    }
                    // 恢复当前会话的写入口——只看「当前会话还在不在」，与 gone 是否为空无关。
                    // 当前会话没删掉但写入环境在 retire 时被退役：不重新拉起的话之后每次写入都会抛
                    // 「会话写入环境尚未初始化」（ChatSessionRuntime 的 requireNotNull）。
                    if (deletingCurrent && currentId in failed) {
                        runCatching {
                            val current = _uiState.value.currentSession
                            if (current != null && sessionRuntime.currentRuntimeToken(currentId) == null) {
                                val token = sessionRuntime.activateSessionWrites(current)
                                _uiState.update { it.copy(runtimeGeneration = token.generation) }
                            }
                            // retire 时角色脚本已被卸载，恢复现场需要重新加载。
                            character?.let { reloadCharacterTavernHelperScripts(it) }
                        }
                    }
                    // 刷新列表 + 切换。失败时：当前会话已经删掉 → clearToNoSession + 专用文案；
                    // 否则只报文案、当前会话视图不动。
                    val listError = runCatching {
                        val remaining = character?.let { dataStore.listChatSessionSummaries(characterId = it.id) } ?: emptyList()
                        when {
                            !deletingCurrent || currentId in failed -> {
                                // 当前会话没删（或删的全是后台会话）：只刷新列表。
                                _uiState.update { it.copy(sessions = remaining) }
                            }
                            remaining.isEmpty() -> {
                                clearToNoSession()
                                ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.CHAT_CHANGED, "")
                            }
                            else -> {
                                val loadedNext = dataStore.readChatSession(remaining.first().id)
                                val upgradedNext = withContext(Dispatchers.Default) { character?.let {
                                    loadedNext.withCharacterGreetingSwipes(it).withProcessedGreeting(it,
                                        _uiState.value.selectedPersona?.name ?: "User", promptEngine, _uiState.value.selectedPreset, dataStore.readGlobalRegexScripts())
                                } ?: loadedNext }
                                val next = if (upgradedNext != loadedNext) dataStore.commitChatMutation(loadedNext, upgradedNext) else loadedNext
                                val token = sessionRuntime.activateSessionWrites(next)
                                _uiState.update {
                                    it.copy(
                                        runtimeGeneration = token.generation,
                                        currentSession = next,
                                        messages = next.messages,
                                        chatBackgroundFile = ChatSessionAssets.chatBackgroundFileFor(next, dataStore.layout),
                                        sessions = remaining,
                                        generatedImages = emptyList(),
                                    )
                                }
                                character?.let { reloadCharacterTavernHelperScripts(it) }
                                runCatching {
                                    imageGenCoordinator.refreshGeneratedImages(next.id) { targetSessionId, images ->
                                        _uiState.update { if (it.currentSession?.id == targetSessionId) it.copy(generatedImages = images) else it }
                                    }
                                }
                                ChatTavernAdapter.emitChatChanged(extensionHost, next)
                                ChatTavernAdapter.emitRenderedEventsForMessages(extensionHost, next.messages)
                            }
                        }
                    }.exceptionOrNull()
                    // 提示。ChatUiState 只有 error 一个提示通道（后到的会顶掉先到的），
                    // 所以只发一条，按严重程度取第一个命中的。
                    when {
                        failed.isNotEmpty() ->
                            _uiState.update { it.copy(error = UiStrings.get(S.chatvm_delete_sessions_failed, failed.size, lastError?.message)) }
                        cleanupFailed.isNotEmpty() ->
                            _uiState.update { it.copy(error = UiStrings.get(S.chatvm_deleted_cleanup_failed, lastError?.message)) }
                        listError != null && (deletingCurrent && currentId !in failed) -> {
                            // 当前会话已删掉但刷新/切换失败：回角色选择页。
                            if (currentId in gone || currentId in cleanupFailed) clearToNoSession()
                            _uiState.update { it.copy(error = UiStrings.get(S.chatvm_deleted_refresh_failed, listError.message)) }
                            ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.CHAT_CHANGED, "")
                        }
                        listError != null ->
                            _uiState.update { it.copy(error = UiStrings.get(S.chatvm_deleted_refresh_failed, listError.message)) }
                        gone.isNotEmpty() ->
                            _uiState.update { it.copy(error = UiStrings.get(S.chat_sessions_deleted, gone.size)) }
                    }
                } finally {
                    _uiState.update { it.copy(isLoading = false) }
                }
            }
        }
    }

    private fun clearToNoSession() {
        _uiState.update {
            it.copy(
                selectedCharacter = null,
                characterAvatarFile = null,
                currentSession = null,
                chatBackgroundFile = null,
                messages = emptyList(),
                generatedImages = emptyList(),
                sessions = emptyList(),
            )
        }
    }

    fun deleteGeneratedImage(imageId: String) {
        val session = _uiState.value.currentSession ?: return
        viewModelScope.launch {
            try {
                val removed = withContext(Dispatchers.IO) {
                    val store = GeneratedImageStore(dataStore.layout)
                    val record = store.remove(session.id, imageId)
                    record?.attachments
                        ?.mapNotNull { it.relativePath.takeIf { rel -> rel.startsWith("user/images/") } }
                        ?.forEach { relative ->
                            val file = dataStore.layout.root.resolve(relative).normalize()
                            if (file.startsWith(dataStore.layout.userImages)) {
                                runCatching { java.nio.file.Files.deleteIfExists(file) }
                            }
                        }
                    record
                }
                if (removed != null) {
                    imageGenCoordinator.refreshGeneratedImages(session.id) { targetSessionId, images ->
                        _uiState.update { if (it.currentSession?.id == targetSessionId) it.copy(generatedImages = images) else it }
                    }
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(error = UiStrings.get(S.chatvm_delete_image_failed, e.message)) }
            }
        }
    }

    fun setChatBackground(imageBytes: ByteArray) {
        val session = _uiState.value.currentSession ?: return
        viewModelScope.launch {
            ChatSessionAssets.setChatBackground(
                imageBytes = imageBytes,
                session = session,
                layout = dataStore.layout,
                sessionRuntime = sessionRuntime,
                onSessionUpdated = { updated ->
                    _uiState.update {
                        if (it.currentSession?.id == updated.id) it.copy(currentSession = updated, messages = updated.messages)
                        else it
                    }
                },
                onBackgroundFileResolved = { file ->
                    _uiState.update { it.copy(chatBackgroundFile = file) }
                },
                onError = { err -> _uiState.update { it.copy(error = err) } },
            )
        }
    }

    fun clearChatBackground() {
        val session = _uiState.value.currentSession ?: return
        viewModelScope.launch {
            ChatSessionAssets.clearChatBackground(
                session = session,
                layout = dataStore.layout,
                sessionRuntime = sessionRuntime,
                onSessionUpdated = { updated ->
                    _uiState.update {
                        if (it.currentSession?.id == updated.id) it.copy(currentSession = updated, messages = updated.messages)
                        else it
                    }
                },
                onBackgroundCleared = {
                    _uiState.update { it.copy(chatBackgroundFile = null) }
                },
                onError = { err -> _uiState.update { it.copy(error = err) } },
            )
        }
    }

    fun generateImage(prompt: String, negativePrompt: String, summarizeScene: Boolean, selectedEngine: String? = null) {
        imageGenCoordinator.generateImage(
            prompt = prompt,
            negativePrompt = negativePrompt,
            summarizeScene = summarizeScene,
            selectedEngine = selectedEngine,
            state = _uiState.value,
            scope = viewModelScope,
            isTextGenerating = generationCoordinator.isGenerating,
            onStatusUpdated = { isGenerating, status, diagnostic, error ->
                _uiState.update {
                    it.copy(
                        isGeneratingImage = isGenerating,
                        imageGenStatus = status,
                        imageGenDiagnostic = diagnostic ?: it.imageGenDiagnostic,
                        imageGenError = error,
                    )
                }
            },
            onEngineUpdated = { engine, configured ->
                _uiState.update { it.copy(imageEngine = engine, configuredImageEngines = configured) }
            },
            onImagesLoaded = { targetSessionId, images ->
                _uiState.update { if (it.currentSession?.id == targetSessionId) it.copy(generatedImages = images) else it }
            },
            onDiagnosticRecorded = { diagnostic ->
                _uiState.update { it.copy(imageGenDiagnostic = diagnostic) }
            },
        )
    }

    fun stopImageGeneration() {
        imageGenCoordinator.stopImageGeneration {
            _uiState.update { it.copy(isGeneratingImage = false, imageGenStatus = null) }
        }
    }

    fun clearImageError() {
        _uiState.update { it.copy(imageGenError = null) }
    }

    fun updateProviderConfig(config: ProviderConfig) {
        _uiState.update {
            it.copy(
                providerConfig = config,
                selectedProvider = config.providerType,
            )
        }
    }

    fun selectPreset(presetId: String) {
        val preset = _uiState.value.presets.firstOrNull { it.id == presetId } ?: return
        viewModelScope.launch {
            sessionRuntime.sessionTransitions.withLock {
                runCatching {
                    val sessionId = _uiState.value.currentSession?.id
                    retireSessionRuntime()
                    dataStore.selectPreset(preset.category, preset.id)
                    val session = sessionId?.let { dataStore.readChatSession(it) }
                    session?.let { sessionRuntime.activateSessionWrites(it) }
                    _uiState.update {
                        it.copy(
                            selectedPreset = preset,
                            currentSession = session,
                            messages = session?.messages ?: emptyList(),
                            runtimeGeneration = sessionRuntime.runtimeToken?.generation ?: -1,
                        )
                    }
                    _uiState.value.selectedCharacter?.let { reloadCharacterTavernHelperScripts(it) }
                    ChatTavernAdapter.emitStEvent(extensionHost, StEventCatalog.SETTINGS_UPDATED, "preset")
                }.onFailure { error ->
                    _uiState.update { it.copy(error = UiStrings.get(S.chatvm_load_preset_failed, error.message)) }
                }
            }
        }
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

    private suspend fun refreshImageGenAvailability() {
        imageGenCoordinator.refreshImageGenAvailability { available, configured, engine ->
            _uiState.update {
                it.copy(
                    imageGenAvailable = available,
                    configuredImageEngines = configured,
                    imageEngine = engine,
                )
            }
        }
    }

    private suspend fun reloadCharacterTavernHelperScripts(character: CharacterCard) {
        val scriptSource = CharacterTavernHelperScripts.buildIsolatedScriptSource(character, _uiState.value.selectedPreset)
        if (loadedCharacterScriptExtensionId == ChatTavernAdapter.characterScriptExtensionId(character.id) &&
            loadedCharacterScriptSource == scriptSource) return

        ChatTavernAdapter.reloadCharacterTavernHelperScripts(
            character = character,
            preset = _uiState.value.selectedPreset,
            extensionHost = extensionHost,
            permissionManager = permissionManager,
            currentLoadedId = loadedCharacterScriptExtensionId,
            onLoadedIdChanged = { id ->
                loadedCharacterScriptExtensionId = id
                loadedCharacterScriptSource = scriptSource.takeIf { id != null }
                _uiState.update { it.copy(characterUiExtensionId = id) }
            },
            onError = { err -> _uiState.update { it.copy(error = err) } },
        )
    }

    fun currentRuntimeToken(sessionId: String?): RuntimeToken? =
        sessionRuntime.currentRuntimeToken(sessionId)

    fun tavernMessageContextJson(token: RuntimeToken?, fields: Set<String>? = null): String =
        ChatTavernAdapter.tavernMessageContextJson(token, _uiState.value, promptEngine, sessionRuntime, extensionHost, fields)

    private var messageVariableToken: RuntimeToken? = null
    private var messageVariableCache = MessageFrontendVariables()

    @Synchronized
    private fun messageVariables(token: RuntimeToken?): MessageFrontendVariables {
        sessionRuntime.requireMessageRuntime(token, _uiState.value.currentSession?.id)
        if (messageVariableToken != token) {
            messageVariableToken = token
            messageVariableCache = MessageFrontendVariables()
        }
        return messageVariableCache
    }

    fun tavernMessageVariablesJson(token: RuntimeToken?): String =
        messageVariables(token).legacy(_uiState.value, promptEngine.snapshotPromptTemplateVariables())

    fun tavernMessageScopedVariablesJson(token: RuntimeToken?, messageId: String, payload: String): String {
        val cache = messageVariables(token)
        val state = _uiState.value
        sessionRuntime.requireMessageRuntime(token, state.currentSession?.id)
        return cache.read(state, promptEngine.snapshotPromptTemplateVariables(), messageId, payload)
    }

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
            characterScriptJob = characterScriptJob,
            loadedCharacterScriptExtensionId = loadedCharacterScriptExtensionId,
            messageActions = messageActions,
            onDeleteMessage = ::deleteMessage,
            onSendMessage = ::sendMessage,
            onSendMessageWithRole = { text, attachments, role ->
                sendMessageWithRole(text, attachments, role)
            },
        )
    }

    override fun onCleared() {
        val pendingInterruption = generationCoordinator.interruptionJob
        val scriptOwner = loadedCharacterScriptExtensionId
        val scriptCapability = scriptOwner?.let { extensionHost.capabilityToken(it) }
        generationCoordinator.clearInterruptionJob()
        externalChatWritePort?.register(null)
        extensionHost.setContextProvider(null)
        extensionHost.setLocalVariableBackend(null)
        extensionHost.setMessageVariableBackend(null)
        sessionRuntime.sessionWriteScope.launch {
            messageActions.awaitPreparations()
            pendingInterruption?.join()
            sessionRuntime.onCleared(
                extensionHost = extensionHost,
                loadedCharacterScriptExtensionId = scriptOwner,
                expectedScriptCapability = scriptCapability,
                onError = { err -> _uiState.update { it.copy(error = err) } },
            )
        }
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
    private val extraActiveWorldBooks: (suspend (List<WorldBook>) -> List<WorldBook>)? = null,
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
