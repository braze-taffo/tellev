package app.tellev.feature.chat

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.provider.GenerationRuntimeResolver
import app.tellev.core.provider.presetCategoryForProvider
import app.tellev.core.security.SecretStore
import app.tellev.core.storage.StDataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

/** Initial load and storage change subscriptions owned by the chat screen. */
internal class ChatDataObserver(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<ChatUiState>,
    private val dataStore: StDataStore,
    private val secretStore: SecretStore,
    private val sessionRuntime: ChatSessionRuntime,
    private val runtimeResolver: GenerationRuntimeResolver,
    private val tavern: ChatTavernBindings,
    private val images: ChatImageActions,
) {
    fun start() {
        scope.launch {
            dataStore.globalRegexChanges.collect {
                runCatching { dataStore.readGlobalRegexScripts() }
                    .onSuccess { scripts -> uiState.update { it.copy(globalRegexScripts = scripts) } }
                    .onFailure { e -> uiState.update { it.copy(error = e.message) } }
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
        scope.launch {
            dataStore.characterChanges.collect { characterId ->
                runCatching { dataStore.listCharacters() }
                    .onSuccess { characters ->
                        uiState.update {
                            it.copy(
                                characters = characters,
                                characterAvatarFiles = ChatSessionAssets.avatarFilesFor(characters, dataStore.layout),
                            )
                        }
                    }
                // A refresh can suspend on disk or script loading. Serialize it with
                // selection so the old card cannot replace the destination's state.
                sessionRuntime.sessionTransitions.withLock {
                    if (uiState.value.selectedCharacter?.id != characterId) return@withLock
                    runCatching { dataStore.readCharacter(characterId) }
                        .onSuccess { refreshed ->
                            uiState.update {
                                it.copy(
                                    selectedCharacter = refreshed,
                                    characterAvatarFile = ChatSessionAssets.characterCardFile(refreshed.id, dataStore.layout),
                                )
                            }
                            tavern.reloadCharacterTavernHelperScripts(refreshed)
                        }
                        .onFailure { error ->
                            if (error is CancellationException) throw error
                            uiState.update { it.copy(error = UiStrings.get(S.chatvm_reread_character_failed, error.message)) }
                        }
                }
            }
        }
    }

    private fun observePresetChanges() {
        scope.launch {
            dataStore.presetChanges.collect { category ->
                val state = uiState.value
                if (presetCategoryForProvider(state.selectedProvider) != category) return@collect
                runCatching {
                    val presets = dataStore.listPresets().filter { it.category == category }
                    val selectedName = dataStore.readSelectedPresetName(category)
                    val selectedNamed = presets.firstOrNull { it.id == selectedName } ?: presets.firstOrNull()
                    val working = selectedNamed?.let { dataStore.readPreset(category, "in_use") }
                    presets to (working?.copy(id = selectedNamed!!.id, name = selectedNamed.name) ?: selectedNamed)
                }.onSuccess { (presets, selected) ->
                    uiState.update { it.copy(presets = presets, selectedPreset = selected) }
                }.onFailure { error ->
                    uiState.update { it.copy(error = UiStrings.get(S.chatvm_reread_preset_failed, error.message)) }
                }
            }
        }
    }

    private fun observeWorldBookChanges() {
        scope.launch {
            dataStore.worldBookChanges.collect {
                refreshRuntimeState(S.chatvm_reread_worldbook_failed)
            }
        }
    }

    private fun observePersonaChanges() {
        scope.launch {
            dataStore.personaChanges.collect {
                refreshRuntimeState(S.chatvm_reread_persona_failed)
            }
        }
    }

    private fun observeProviderChanges() {
        scope.launch {
            secretStore.changes.collect {
                refreshRuntimeState(S.chatvm_reread_provider_failed)
                images.refreshImageGenAvailability()
            }
        }
    }

    private fun observeChatChanges() {
        scope.launch {
            dataStore.chatChanges.collect { sessionId ->
                val state = uiState.value
                if (state.currentSession?.id != sessionId || state.isGenerating) return@collect
                runCatching {
                    val refreshed = dataStore.readChatSession(sessionId)
                    val visible = sessionRuntime.observePersisted(sessionId, refreshed)
                    uiState.update {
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
                        uiState.update { it.copy(error = UiStrings.get(S.chatvm_read_session_state_failed, error.message)) }
                    }
                }
            }
        }
    }

    private suspend fun refreshRuntimeState(errorKey: String) {
        val selectedPersonaId = uiState.value.selectedPersona?.id
        runCatching { runtimeResolver.resolve(selectedPersonaId) }
            .onSuccess { runtime ->
                uiState.update {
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
            .onFailure { error -> uiState.update { it.copy(error = UiStrings.get(errorKey, error.message)) } }
    }

    private fun loadInitialData() {
        scope.launch {
            uiState.update { it.copy(isLoading = true) }
            try {
                dataStore.bootstrap()

                val globalRegexScripts = dataStore.readGlobalRegexScripts()
                val characters = dataStore.listCharacters()
                val runtime = runtimeResolver.resolve()
                images.refreshImageGenAvailability()

                uiState.update {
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
                uiState.update {
                    it.copy(
                        isLoading = false,
                        error = UiStrings.get(S.chatvm_load_data_failed, e.message),
                    )
                }
            }
        }
    }
}
