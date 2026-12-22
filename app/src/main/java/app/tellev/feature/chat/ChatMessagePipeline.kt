package app.tellev.feature.chat

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.model.ChatSession
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginPlatformConstants.PipelineStages
import app.tellev.core.plugin.processMessageText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * Only touch the selected response after its original has been committed. A failed hook,
 * a swipe or a concurrent edit must never replace a newer version of the message.
 */
internal suspend fun ChatSessionRuntime.processCommittedReply(
    hub: PluginHub?,
    committed: ChatSession,
    messageId: String,
    isRegeneration: Boolean,
    state: MutableStateFlow<ChatUiState>,
): ChatSession {
    if (hub == null || !hub.hasPipelineHandlers(PipelineStages.MESSAGE_AFTER_RECEIVE)) return committed
    val token = currentRuntimeToken(committed.id) ?: return committed
    val original = committed.messages.firstOrNull { it.id == messageId } ?: return committed
    val text = hub.processMessageText(
        PipelineStages.MESSAGE_AFTER_RECEIVE, original.content, committed.id, messageId, "assistant", isRegeneration,
    )
    val current = state.value.currentSession?.takeIf { it.id == committed.id } ?: return committed
    requireMessageRuntime(token, current.id)
    val index = current.messages.indexOfFirst { it.id == messageId }
    if (index < 0 || current.messages[index] != original || text == original.content) return current
    val messages = current.messages.toMutableList().also { it[index] = original.withContent(text) }
    var result = committed
    try {
        persistGeneration(current, current.copy(messages = messages)) { updated ->
            result = updated
            state.update { if (it.currentSession?.id != updated.id) it else it.copy(currentSession = updated, messages = updated.messages) }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        recoverPoisonedWrites()
        state.update {
            if (it.currentSession?.id != committed.id) it
            else it.copy(error = UiStrings.get(S.plugins_recovery_action_failed, failure.message.orEmpty()))
        }
        return committed
    }
    return result
}
