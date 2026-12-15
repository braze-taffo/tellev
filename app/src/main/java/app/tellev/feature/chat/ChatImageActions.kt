package app.tellev.feature.chat

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.storage.GeneratedImage
import app.tellev.core.storage.GeneratedImageStore
import app.tellev.core.storage.StDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Chat background, gallery and UI callbacks for manual image generation. */
internal class ChatImageActions(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<ChatUiState>,
    private val dataStore: StDataStore,
    private val sessionRuntime: ChatSessionRuntime,
    private val imageGenCoordinator: ChatImageGenerationCoordinator,
) {
    suspend fun refreshGeneratedImages(sessionId: String) {
        imageGenCoordinator.refreshGeneratedImages(sessionId, ::onImagesLoaded)
    }

    private fun onImagesLoaded(targetSessionId: String, images: List<GeneratedImage>) {
        uiState.update { if (it.currentSession?.id == targetSessionId) it.copy(generatedImages = images) else it }
    }

    fun stopForDeletedSessions(ids: Collection<String>) {
        if (ids.any { imageGenCoordinator.activeImageSessionId() == it }) {
            stopImageGeneration()
        }
    }

    /** Permanently delete image files under user/images and the gallery records referencing them. */
    suspend fun deleteImageFilesAndGalleryRecords(sessionId: String, relativePaths: List<String>) {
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

    fun deleteGeneratedImage(imageId: String) {
        val session = uiState.value.currentSession ?: return
        scope.launch {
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
                    refreshGeneratedImages(session.id)
                }
            } catch (e: Exception) {
                uiState.update { it.copy(error = UiStrings.get(S.chatvm_delete_image_failed, e.message)) }
            }
        }
    }

    fun setChatBackground(imageBytes: ByteArray) {
        val session = uiState.value.currentSession ?: return
        scope.launch {
            ChatSessionAssets.setChatBackground(
                imageBytes = imageBytes,
                session = session,
                layout = dataStore.layout,
                sessionRuntime = sessionRuntime,
                onSessionUpdated = uiState::applySessionUpdate,
                onBackgroundFileResolved = { file ->
                    uiState.update { it.copy(chatBackgroundFile = file) }
                },
                onError = { err -> uiState.update { it.copy(error = err) } },
            )
        }
    }

    fun clearChatBackground() {
        val session = uiState.value.currentSession ?: return
        scope.launch {
            ChatSessionAssets.clearChatBackground(
                session = session,
                layout = dataStore.layout,
                sessionRuntime = sessionRuntime,
                onSessionUpdated = uiState::applySessionUpdate,
                onBackgroundCleared = {
                    uiState.update { it.copy(chatBackgroundFile = null) }
                },
                onError = { err -> uiState.update { it.copy(error = err) } },
            )
        }
    }

    fun generateImage(prompt: String, negativePrompt: String, summarizeScene: Boolean, selectedEngine: String?, isTextGenerating: Boolean) {
        imageGenCoordinator.generateImage(
            prompt = prompt,
            negativePrompt = negativePrompt,
            summarizeScene = summarizeScene,
            selectedEngine = selectedEngine,
            state = uiState.value,
            scope = scope,
            isTextGenerating = isTextGenerating,
            onStatusUpdated = { isGenerating, status, diagnostic, error ->
                uiState.update {
                    it.copy(
                        isGeneratingImage = isGenerating,
                        imageGenStatus = status,
                        imageGenDiagnostic = diagnostic ?: it.imageGenDiagnostic,
                        imageGenError = error,
                    )
                }
            },
            onEngineUpdated = { engine, configured ->
                uiState.update { it.copy(imageEngine = engine, configuredImageEngines = configured) }
            },
            onImagesLoaded = ::onImagesLoaded,
            onDiagnosticRecorded = { diagnostic ->
                uiState.update { it.copy(imageGenDiagnostic = diagnostic) }
            },
        )
    }

    fun stopImageGeneration() {
        imageGenCoordinator.stopImageGeneration {
            uiState.update { it.copy(isGeneratingImage = false, imageGenStatus = null) }
        }
    }

    suspend fun refreshImageGenAvailability() {
        imageGenCoordinator.refreshImageGenAvailability { available, configured, engine ->
            uiState.update {
                it.copy(
                    imageGenAvailable = available,
                    configuredImageEngines = configured,
                    imageEngine = engine,
                )
            }
        }
    }
}
