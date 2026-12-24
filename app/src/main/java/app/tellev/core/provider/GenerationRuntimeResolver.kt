package app.tellev.core.provider

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.Persona
import app.tellev.core.model.PresetCategory
import app.tellev.core.model.WorldBook
import app.tellev.core.security.SecretStore
import app.tellev.core.storage.StDataStore

data class GenerationRuntimeSnapshot(
    val selectedProviderId: String,
    val providerConfig: ProviderConfig,
    val presetCategory: PresetCategory,
    val presets: List<GenerationPreset>,
    val preset: GenerationPreset,
    val personas: List<Persona>,
    val persona: Persona?,
    val worldBooks: List<WorldBook>,
    val disabledWorldIds: Set<String>,
    val activeWorldBooks: List<WorldBook>,
)

class GenerationRuntimeResolver(
    private val dataStore: StDataStore,
    private val providerRegistry: ProviderRegistry,
    private val secretStore: SecretStore,
    /**
     * World books that ride along with every request without being in the user's list — the
     * WeChat phone's story rules (see WechatStoryBridge). Evaluated per resolve, since their
     * content depends on the current conversation; it receives the conversation's enabled
     * books, since what it writes may depend on what they hold.
     */
    private val extraActiveWorldBooks: (suspend (sessionId: String, enabledWorldBooks: List<WorldBook>) -> List<WorldBook>)? = null,
) {
    suspend fun resolve(selectedPersonaId: String? = null, sessionId: String? = null): GenerationRuntimeSnapshot {
        val storedProviderId = secretStore.readSecret(ProviderDefaults.SELECTED_PROVIDER_SECRET_ID)
            ?: ProviderCatalog.OPENAI_COMPATIBLE
        val adapterId = ProviderConfigPersistence.adapterIdFor(storedProviderId)
        val selectedProviderId = if (providerRegistry.find(adapterId)?.supportsChatGeneration == true) {
            storedProviderId
        } else {
            ProviderCatalog.OPENAI_COMPATIBLE.also {
                secretStore.putSecret(ProviderDefaults.SELECTED_PROVIDER_SECRET_ID, it)
            }
        }
        val providerConfig = ProviderConfigPersistence.loadProviderConfig(secretStore, selectedProviderId)
        val presetCategory = presetCategoryForProvider(providerConfig.providerType)
        val presets = dataStore.listPresets().filter { it.category == presetCategory }
        val selectedPresetName = dataStore.readSelectedPresetName(presetCategory)
        val selectedNamedPreset = presets.firstOrNull { it.id == selectedPresetName }
            ?: presets.firstOrNull()
            ?: error(UiStrings.get(S.grt_error_no_preset, presetCategory.name))
        val workingPreset = if (selectedNamedPreset.id == selectedPresetName) {
            dataStore.readPreset(presetCategory, "in_use")
        } else {
            null
        }
        val preset = workingPreset?.copy(
            id = selectedNamedPreset.id,
            name = selectedNamedPreset.name,
            providerType = selectedNamedPreset.providerType,
            category = selectedNamedPreset.category,
        ) ?: selectedNamedPreset
        val personas = dataStore.listPersonas()
        val persona = personas.firstOrNull { it.id == selectedPersonaId } ?: personas.firstOrNull()
        val worldBooks = dataStore.listWorldBooks()
        val disabledWorldIds = dataStore.readDisabledWorldIds()
        val enabledBooks = worldBooks.filterNot { it.id in disabledWorldIds }

        return GenerationRuntimeSnapshot(
            selectedProviderId = selectedProviderId,
            providerConfig = providerConfig,
            presetCategory = presetCategory,
            presets = presets,
            preset = preset,
            personas = personas,
            persona = persona,
            worldBooks = worldBooks,
            disabledWorldIds = disabledWorldIds,
            activeWorldBooks = (enabledBooks +
                sessionId?.let { extraActiveWorldBooks?.invoke(it, enabledBooks) }.orEmpty()).distinctBy { it.id },
        )
    }
}

fun presetCategoryForProvider(providerType: String): PresetCategory = when (providerType) {
    ProviderCatalog.TEXTGEN_WEBUI, ProviderCatalog.OLLAMA, ProviderCatalog.LLAMA_CPP ->
        PresetCategory.TextGen
    ProviderCatalog.KOBOLD, ProviderCatalog.KOBOLDCPP, ProviderCatalog.HORDE ->
        PresetCategory.Kobold
    ProviderCatalog.NOVELAI -> PresetCategory.NovelAi
    else -> PresetCategory.OpenAi
}

/**
 * The preset chat currently runs, resolved like [GenerationRuntimeResolver.resolve]:
 * the selected named preset of the active provider's category, preferring its
 * working copy (`in_use.json`) because that is what generation and rendering
 * read. The result carries the named preset's id/name so callers can write
 * back to the saved file. Null when the category has no preset at all.
 */
suspend fun resolveActivePreset(dataStore: StDataStore, secretStore: SecretStore): GenerationPreset? {
    val providerId = secretStore.readSecret(ProviderDefaults.SELECTED_PROVIDER_SECRET_ID)
        ?: ProviderCatalog.OPENAI_COMPATIBLE
    val category = presetCategoryForProvider(ProviderConfigPersistence.loadProviderConfig(secretStore, providerId).providerType)
    val selectedName = dataStore.readSelectedPresetName(category)
    val named = selectedName?.let { dataStore.readPreset(category, it) }
        ?: dataStore.listPresets().firstOrNull { it.category == category }
        ?: return null
    val working = if (named.id == selectedName) dataStore.readPreset(category, "in_use") else null
    return working?.copy(id = named.id, name = named.name, providerType = named.providerType, category = named.category)
        ?: named
}
