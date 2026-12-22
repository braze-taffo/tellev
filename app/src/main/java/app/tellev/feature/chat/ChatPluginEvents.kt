package app.tellev.feature.chat

import app.tellev.core.model.ChatSession
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginPlatformConstants.Events
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Follow the active chat even if a plugin has replaced the visible home or chat screen. */
internal suspend fun PluginHub.observeActiveChat(state: StateFlow<ChatUiState>) {
    var previousId: String? = null
    var previousCard: app.tellev.core.model.CharacterCard? = null
    state.map { it.currentSession?.id to it.selectedCharacter }.distinctUntilChanged().collect { (id, card) ->
        if (card != previousCard) {
            postHostEvent(Events.CHARACTER_CHANGED, buildJsonObject {
                put("characterId", card?.id.orEmpty())
                put("previousCharacterId", previousCard?.id.orEmpty())
            })
        }
        if (id != previousId || card?.id != previousCard?.id) {
            postHostEvent(Events.CHAT_SESSION_CHANGED, buildJsonObject {
                put("sessionId", id.orEmpty())
                put("characterId", card?.id.orEmpty())
            }, id)
        }
        previousId = id
        previousCard = card
    }
}

/** One terminal event for every started generation, including cancellation and empty replies. */
internal class ChatGenerationEvents(private val hub: PluginHub?, private val sessionId: String) {
    private var active = false

    fun start(characterId: String, isRegeneration: Boolean) {
        active = true
        hub?.postHostEvent(Events.GENERATION_STARTED, buildJsonObject {
            put("sessionId", sessionId)
            put("characterId", characterId)
            put("isRegeneration", isRegeneration)
        }, sessionId)
    }

    fun delta(text: String, reasoning: String) {
        if (!active) return
        hub?.postHostEvent(Events.GENERATION_DELTA, buildJsonObject {
            put("sessionId", sessionId)
            put("text", text)
            put("reasoning", reasoning)
        }, sessionId)
    }

    fun end(status: String, session: ChatSession? = null, messageId: String? = null, error: String? = null) {
        if (!active) return
        active = false
        hub?.postHostEvent(Events.GENERATION_ENDED, buildJsonObject {
            put("sessionId", sessionId)
            put("status", status)
            if (session != null) put("messageCount", session.messages.size)
            if (messageId != null) put("messageId", messageId)
            if (error != null) put("error", error)
        }, sessionId)
    }
}
