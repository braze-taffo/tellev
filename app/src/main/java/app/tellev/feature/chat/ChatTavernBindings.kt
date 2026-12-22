package app.tellev.feature.chat

import app.tellev.core.extension.CharacterTavernHelperScripts
import app.tellev.core.extension.ExtensionHost
import app.tellev.core.extension.ExtensionPermissionManager
import app.tellev.core.extension.ExternalChatWritePort
import app.tellev.core.extension.MutableExternalChatWritePort
import app.tellev.core.extension.RuntimeToken
import app.tellev.core.model.CharacterCard
import app.tellev.core.plugin.builtin.StCompatPlugins
import app.tellev.core.prompt.PromptEngine
import app.tellev.core.storage.StDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Binds the extension host and keeps character scripts and variable caches scoped to the live runtime. */
internal class ChatTavernBindings(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<ChatUiState>,
    private val dataStore: StDataStore,
    private val sessionRuntime: ChatSessionRuntime,
    private val extensionHost: ExtensionHost,
    private val permissionManager: ExtensionPermissionManager,
    private val externalChatWritePort: MutableExternalChatWritePort?,
    private val messageActions: ChatMessageActions,
    private val generationCoordinator: ChatGenerationCoordinator,
    private val promptEngine: PromptEngine,
    private val pendingEngineRequest: (String) -> Boolean,
    private val stopMain: () -> Unit,
) {
    var characterScriptJob: Job? = null
        private set

    @Volatile
    var loadedCharacterScriptExtensionId: String? = null
        private set

    @Volatile
    private var loadedCharacterScriptSource: String? = null

    fun bind() {
        if (extensionHost is StCompatPlugins) scope.launch {
            extensionHost.events.collect { event ->
                val id = event.extensionId ?: return@collect
                if (id == loadedCharacterScriptExtensionId &&
                    event.name in setOf("extension_loaded", "extension_unloaded", "extension_load_failed")
                ) {
                    val visible = id.takeIf { extensionHost.capabilityToken(id) != null }
                    uiState.update { it.copy(characterUiExtensionId = visible) }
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
                    if (!uiState.value.isGenerating) {
                        uiState.update {
                            if (it.currentSession?.id == sessionId) it.copy(currentSession = adopted, messages = adopted.messages) else it
                        }
                    }
                }
            }
        })

        extensionHost.setContextProvider(
            ChatTavernAdapter.createExtensionContextProvider(
                getCurrentState = { uiState.value },
                extensionHost = extensionHost,
                sessionRuntime = sessionRuntime,
                onSessionUpdated = uiState::applySessionUpdate,
                onSetChatMessage = { index, field, value ->
                    messageActions.setChatMessageFromExtension(index, field, value, uiState.value, uiState::applySessionUpdate)
                },
                onScriptChatMessages = { before, updated ->
                    messageActions.withScriptRebuiltGreeting(before, updated, uiState.value, null)
                },
                onGenerateText = { options ->
                    generationCoordinator.generateTextFromExtension(options, uiState)
                },
                onStopGeneration = { generationId ->
                    if (generationId == null) generationCoordinator.stopAllGeneration(uiState, scope, pendingEngineRequest, stopMain)
                    else generationCoordinator.stopGenerationById(generationId)
                },
                onCompatibilityStorage = { operation, payload ->
                    ChatTavernStorage.call(operation, payload, dataStore, uiState, sessionRuntime)
                },
            ),
        )

        extensionHost.setLocalVariableBackend(
            ChatTavernAdapter.createLocalVariableBackend(
                getCurrentSession = { uiState.value.currentSession },
                sessionRuntime = sessionRuntime,
                onSessionUpdated = uiState::applySessionUpdate,
            ),
        )

        extensionHost.setMessageVariableBackend(
            ChatTavernAdapter.createMessageVariableBackend(
                getCurrentSession = { uiState.value.currentSession },
                sessionRuntime = sessionRuntime,
                onSessionUpdated = uiState::applySessionUpdate,
            ),
        )
    }

    fun loadCharacterScripts(character: CharacterCard): Job {
        val job = scope.launch(Dispatchers.Default) {
            reloadCharacterTavernHelperScripts(character)
        }
        characterScriptJob = job
        return job
    }

    suspend fun reloadCharacterTavernHelperScripts(character: CharacterCard) {
        val scriptSource = CharacterTavernHelperScripts.buildIsolatedScriptSource(character, uiState.value.selectedPreset)
        if (loadedCharacterScriptExtensionId == ChatTavernAdapter.characterScriptExtensionId(character.id) &&
            loadedCharacterScriptSource == scriptSource) return

        ChatTavernAdapter.reloadCharacterTavernHelperScripts(
            character = character,
            preset = uiState.value.selectedPreset,
            extensionHost = extensionHost,
            permissionManager = permissionManager,
            currentLoadedId = loadedCharacterScriptExtensionId,
            onLoadedIdChanged = { id ->
                loadedCharacterScriptExtensionId = id
                loadedCharacterScriptSource = scriptSource.takeIf { id != null }
                val visible = id?.takeIf { extensionHost !is StCompatPlugins || extensionHost.capabilityToken(it) != null }
                uiState.update { it.copy(characterUiExtensionId = visible) }
            },
            onError = { err -> uiState.update { it.copy(error = err) } },
        )
    }

    suspend fun retireSessionRuntime() {
        messageActions.awaitPreparations()
        val previousGeneration = generationCoordinator.generationJob
        if (previousGeneration?.isActive == true) generationCoordinator.stopGeneration(uiState, scope)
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
            uiState.update { state -> state.copy(characterUiExtensionId = it) }
        }
        uiState.value.selectedCharacter?.let {
            extensionHost.unload(ChatTavernAdapter.characterScriptExtensionId(it.id))
        }
        sessionRuntime.retireSessionRuntime(extensionHost)
        synchronized(this) {
            messageVariableToken = null
            messageVariableCache = MessageFrontendVariables()
        }
    }

    private var messageVariableToken: RuntimeToken? = null
    private var messageVariableCache = MessageFrontendVariables()

    @Synchronized
    private fun messageVariables(token: RuntimeToken?): MessageFrontendVariables {
        sessionRuntime.requireMessageRuntime(token, uiState.value.currentSession?.id)
        if (messageVariableToken != token) {
            messageVariableToken = token
            messageVariableCache = MessageFrontendVariables()
        }
        return messageVariableCache
    }

    fun tavernMessageVariablesJson(token: RuntimeToken?): String =
        messageVariables(token).legacy(uiState.value, promptEngine.snapshotPromptTemplateVariables())

    fun tavernMessageScopedVariablesJson(token: RuntimeToken?, messageId: String, payload: String): String {
        val cache = messageVariables(token)
        val state = uiState.value
        sessionRuntime.requireMessageRuntime(token, state.currentSession?.id)
        return cache.read(state, promptEngine.snapshotPromptTemplateVariables(), messageId, payload)
    }

    fun unbind() {
        val pendingInterruption = generationCoordinator.interruptionJob
        val scriptOwner = loadedCharacterScriptExtensionId
        val scriptCapability = scriptOwner?.let {
            if (extensionHost is StCompatPlugins) extensionHost.owner(it) else extensionHost.capabilityToken(it)
        }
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
                onError = { err -> uiState.update { it.copy(error = err) } },
            )
        }
    }
}
