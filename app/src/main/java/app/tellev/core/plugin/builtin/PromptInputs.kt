package app.tellev.core.plugin.builtin

import app.tellev.core.model.CharacterCard
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.WorldBook
import app.tellev.core.plugin.PluginPermission
import app.tellev.core.plugin.capabilities.asRecord
import app.tellev.core.plugin.capabilities.checkedInput
import app.tellev.core.plugin.capabilities.invalid
import app.tellev.core.plugin.capabilities.portable
import app.tellev.core.prompt.PromptBuildRequest
import kotlinx.serialization.json.*

/** Portable request snapshots. They never select a file, model endpoint or persistent library entry. */
internal object PromptInputs {
    private val json = Json { ignoreUnknownKeys = true }
    private val publicOptions = setOf(
        "userInputNormalProcessed", "tavernRawGeneration", "tavernWithDepthEntries",
        "worldInfoRecursive", "worldInfoMaxRecursionSteps", "worldInfoScanDepth", "preferCharacterPrompt",
        "preferCharacterJailbreak", "maxContextTokens", "maxResponseTokens", "modelName", "continuousChatHistory",
    )
    private val chatOptions = setOf(
        "groupMembers", "injectedPrompts", "promptTemplateLocalVariables", "tavernPromptOverrides",
    )

    fun card(value: CharacterCard, books: Boolean): JsonElement = portable(
        value.copy(
            avatarRelativePath = null,
            characterBook = value.characterBook.takeIf { books },
            // ST raw data can contain another copy of the embedded world book and an avatar.
            raw = JsonObject(emptyMap()),
        ).asRecord(),
    )

    private fun floor(value: ChatMessage) = buildJsonObject {
        put("id", value.id)
        put("role", PluginAwarePromptEngine.roleToWire(value.role))
        put("name", value.name)
        put("content", value.content)
        put("createdAtMillis", value.createdAtMillis)
        put("isHidden", value.isHidden)
        put("swipeIndex", value.swipeIndex)
    }

    fun extras(request: PromptBuildRequest, allowed: (PluginPermission) -> Boolean): JsonObject = buildJsonObject {
        val chat = allowed(PluginPermission.CHAT_READ)
        val cards = allowed(PluginPermission.CHARACTER_READ)
        val books = allowed(PluginPermission.WORLDBOOK_READ)
        val preset = allowed(PluginPermission.PRESET_READ)
        if (cards) {
            put("characterData", card(request.character, books))
            put("supportingCharacters", JsonArray(request.supportingCharacters.map { card(it, books) }))
        }
        if (chat) request.macroMessages?.let { put("macroMessages", JsonArray(it.map(::floor))) }
        put("inputAlreadyInHistory", request.inputAlreadyInHistory)
        if (books) put("worldBooks", JsonArray(request.worldBooks.map { portable(it.asRecord()) }))
        if (preset) put("presetData", portable(request.preset.asRecord()))
        if (allowed(PluginPermission.SETTINGS_READ) && request.globalRegexScripts.isNotEmpty()) {
            put("globalRegexScripts", portable(request.globalRegexScripts))
        }
        put("metadata", portable(JsonObject(request.metadata.filterKeys {
            it in publicOptions || (chat && it in chatOptions) || (preset && it in setOf("instructPreset", "contextPreset")) ||
                (chat && allowed(PluginPermission.SETTINGS_READ) &&
                    it in setOf("promptTemplateVariables", "promptTemplateGlobalVariables"))
        })))
    }

    private inline fun <reified T : Any> decode(name: String, value: JsonElement): T = try {
        json.decodeFromJsonElement(value.checkedInput())
    } catch (_: IllegalArgumentException) {
        invalid(name)
    }

    fun books(params: JsonObject): List<WorldBook>? = params["worldBooks"]?.let { decode<List<WorldBook>>("worldBooks", it) }
    fun preset(params: JsonObject): GenerationPreset? = params["presetData"]?.let { decode<GenerationPreset>("presetData", it) }
    fun character(params: JsonObject, books: Boolean): CharacterCard? = params["characterData"]?.let {
        val value = decode<CharacterCard>("characterData", it)
        value.copy(avatarRelativePath = null, characterBook = value.characterBook.takeIf { books }, raw = JsonObject(emptyMap()))
    }

    fun supporting(params: JsonObject, books: Boolean): List<CharacterCard> {
        val cast = params["supportingCharacters"] ?: return emptyList()
        return decode<List<CharacterCard>>("supportingCharacters", cast).map {
            it.copy(avatarRelativePath = null, characterBook = it.characterBook.takeIf { books }, raw = JsonObject(emptyMap()))
        }
    }
}
