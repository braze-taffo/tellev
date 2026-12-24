package app.tellev.feature.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import app.tellev.core.model.ChatMessage
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginPlatformConstants.PipelineStages
import app.tellev.core.plugin.builtin.PluginAwarePromptEngine
import app.tellev.core.plugin.processMessageText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun TextFieldValue.insertPluginText(text: String): TextFieldValue = TextFieldValue(
    this.text.replaceRange(selection.min, selection.max, text),
    TextRange(selection.min + text.length),
)

internal fun String.asChatDraft() = TextFieldValue(this, TextRange(length))

/** Applies only to the finalized text fragments, after splitting scripts, reasoning and media. */
internal class ChatPluginDisplay(
    private val hub: PluginHub,
    private val sessionId: String,
) {
    @Composable
    fun text(message: ChatMessage, source: String): String = key(this, message.id, message.role, source) {
        produceState(source) {
            value = withContext(Dispatchers.Default) {
                hub.processMessageText(
                    PipelineStages.MESSAGE_RENDER, source, sessionId, message.id,
                    PluginAwarePromptEngine.roleToWire(message.role),
                )
            }
        }.value
    }
}

@Composable
internal fun rememberChatPluginDisplay(hub: PluginHub, sessionId: String?): ChatPluginDisplay? {
    val revision by hub.renderRevision.collectAsState()
    return remember(hub, revision, sessionId) {
        if (sessionId != null && hub.hasPipelineHandlers(PipelineStages.MESSAGE_RENDER)) ChatPluginDisplay(hub, sessionId)
        else null
    }
}
