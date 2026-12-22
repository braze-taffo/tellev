package app.tellev.feature.chat

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.plugin.PluginException
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.builtin.ChatEngineCommand
import app.tellev.core.plugin.builtin.LiveChatStateBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Bridge between the native UI, the selected engine, and the official engine's local implementation. */
internal class ChatEngineDispatch(
    private val hub: PluginHub?,
    private val state: MutableStateFlow<ChatUiState>,
    private val scope: CoroutineScope,
    private val official: (ChatEngineCommand) -> Boolean,
) {
    private val pending = MutableStateFlow(emptySet<String>())
    val pendingSessions = pending.asStateFlow()

    private fun claim(sessionId: String): Boolean {
        while (true) {
            val current = pending.value
            if (sessionId in current) return false
            if (pending.compareAndSet(current, current + sessionId)) return true
        }
    }

    fun submit(command: ChatEngineCommand) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) { dispatch(command) }
    }

    suspend fun dispatch(command: ChatEngineCommand): Boolean {
        val current = state.value
        val sessionId = current.currentSession?.id
        val generating = command is ChatEngineCommand.Send || command is ChatEngineCommand.Regenerate
        if (generating && (current.isLoading || current.isGenerating)) return false
        // The non-plugin host is still used by isolated chat clients. A failed RPC never reaches it.
        if (hub == null) return official(command)
        val claimed = sessionId?.takeIf { generating }
        if (claimed != null && !claim(claimed)) return false
        fun stillCurrent(next: ChatUiState) =
            next.currentSession?.id == sessionId && next.runtimeGeneration == current.runtimeGeneration
        try {
            val accepted = command.dispatch(hub, sessionId)
            return accepted && (!generating || stillCurrent(state.value))
        } catch (error: PluginException) {
            state.update {
                if (!stillCurrent(it)) it
                else it.copy(error = UiStrings.get(S.plugins_recovery_action_failed, error.message))
            }
            return false
        } finally {
            if (claimed != null) pending.update { it - claimed }
        }
    }

    /** Follow the VM even while a WebView owns chat.ui. Keep UI-only draft handlers intact. */
    suspend fun publish(bridge: LiveChatStateBridge) {
        val owner = currentCoroutineContext()
        try {
            state.collect { current ->
                val sessionId = current.currentSession?.id
                bridge.update { prev ->
                    prev.copy(
                        character = current.selectedCharacter,
                        session = current.currentSession,
                        isGenerating = current.isGenerating,
                        streamingText = current.streamingText,
                        streamingReasoning = current.streamingReasoning,
                        engineHandler = { command ->
                            withContext(Dispatchers.Main.immediate) {
                                val latest = state.value
                                owner.isActive && latest.currentSession?.id == sessionId &&
                                    latest.runtimeGeneration == current.runtimeGeneration && official(command)
                            }
                        },
                    )
                }
            }
        } finally {
            bridge.update { LiveChatStateBridge.Snapshot() }
        }
    }
}
