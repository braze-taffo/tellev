package app.tellev.feature.chat

import app.tellev.core.memory.MemoryRecord
import app.tellev.core.model.CharacterCard
import app.tellev.core.model.CharacterSummary
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.ChatSession
import app.tellev.core.model.ChatSessionSummary
import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.Persona
import app.tellev.core.model.WorldBook
import app.tellev.core.provider.ProviderConfig
import app.tellev.core.storage.GeneratedImage
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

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

/** A write can finish after the user has switched sessions. */
internal fun MutableStateFlow<ChatUiState>.applySessionUpdate(updated: ChatSession) {
    update {
        if (it.currentSession?.id == updated.id) it.copy(currentSession = updated, messages = updated.messages)
        else it
    }
}
