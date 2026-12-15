package app.tellev.feature.chat

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.memory.MemoryMode
import app.tellev.core.memory.MemoryService
import app.tellev.core.memory.withMemoryMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

/** Memory mode, maintenance and progress for the selected conversation. */
internal class ChatMemoryActions(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<ChatUiState>,
    private val sessionRuntime: ChatSessionRuntime,
    private val memoryService: MemoryService,
) {
    /** First explicit choice wins; existing and new chats use the same path. */
    fun selectMemoryMode(mode: MemoryMode) {
        scope.launch {
            sessionRuntime.sessionTransitions.withLock {
                val session = uiState.value.currentSession ?: return@withLock
                if (MemoryMode.of(session) != null) return@withLock
                try {
                    val selected = session.withMemoryMode(mode)
                    sessionRuntime.persistSessionMutation(session, selected) { updated ->
                        uiState.update { state ->
                            if (state.currentSession?.id == updated.id) state.copy(currentSession = updated) else state
                        }
                    }
                    if (mode != MemoryMode.NONE) memoryService.initialize(uiState.value.currentSession ?: selected, mode)
                    refreshMemory(session.id)
                    resumePendingMemory(session.id)
                } catch (e: Exception) {
                    uiState.update { it.copy(error = UiStrings.get(S.chatvm_save_memory_mode_failed, e.message)) }
                }
            }
        }
    }

    fun refreshMemory(sessionId: String? = null) {
        val id = sessionId ?: uiState.value.currentSession?.id ?: return
        scope.launch {
            val document = runCatching { memoryService.store.read(id) }.getOrNull()
            val settings = runCatching { memoryService.settings.read() }.getOrNull()
            uiState.update { state ->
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
        val id = uiState.value.currentSession?.id ?: return
        scope.launch {
            try {
                memoryService.processPending(id, flushIdle = true, rebuild = true) { stage ->
                    uiState.update { if (it.currentSession?.id == id) it.copy(memoryStatus = stage) else it }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                uiState.update { if (it.currentSession?.id == id) it.copy(memoryStatus = UiStrings.get(S.chatvm_memory_rebuild_failed, e.message)) else it }
            } finally {
                refreshMemory(id)
            }
        }
    }

    fun retryMemory() {
        val id = uiState.value.currentSession?.id ?: return
        scope.launch {
            try {
                memoryService.processPending(id, force = true) { stage ->
                    uiState.update { if (it.currentSession?.id == id) it.copy(memoryStatus = stage) else it }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                uiState.update { if (it.currentSession?.id == id) it.copy(memoryStatus = UiStrings.get(S.chatvm_memory_retry_failed, e.message)) else it }
            }
            refreshMemory(id)
        }
    }

    fun correctMemory(recordId: String, newText: String?) {
        val id = uiState.value.currentSession?.id ?: return
        scope.launch {
            try {
                memoryService.correct(id, recordId, newText)
                refreshMemory(id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                uiState.update { it.copy(error = UiStrings.get(S.chatvm_memory_correct_failed, e.message)) }
            }
        }
    }

    fun rebuildMemoryVectors() {
        val id = uiState.value.currentSession?.id ?: return
        scope.launch {
            try {
                memoryService.rebuildVectors(id) { stage ->
                    uiState.update { if (it.currentSession?.id == id) it.copy(memoryStatus = stage) else it }
                }
                refreshMemory(id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                uiState.update { if (it.currentSession?.id == id) it.copy(memoryStatus = UiStrings.get(S.chatvm_memory_vectors_failed, e.message)) else it }
            }
        }
    }

    fun resumePendingMemory(sessionId: String) {
        scope.launch {
            try {
                memoryService.processPending(sessionId, flushIdle = true) { stage ->
                    uiState.update { if (it.currentSession?.id == sessionId) it.copy(memoryStatus = stage) else it }
                }
                refreshMemory(sessionId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                uiState.update { if (it.currentSession?.id == sessionId) it.copy(memoryStatus = UiStrings.get(S.chatvm_memory_resume_failed, e.message)) else it }
            }
        }
    }
}
