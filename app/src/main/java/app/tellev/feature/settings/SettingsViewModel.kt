package app.tellev.feature.settings

import app.tellev.core.plugin.PluginCallContext
import app.tellev.core.plugin.capabilities.RoutedMediaGenerator
import app.tellev.core.plugin.PluginException
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginPlatformConstants.Events
import app.tellev.core.media.MEDIA_TYPE_IMAGE
import app.tellev.core.plugin.PluginPlatformConstants.Services
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.extension.ExtensionSettingsStore
import app.tellev.core.media.MediaGenSettingsStore
import app.tellev.core.media.MediaGenStatus
import app.tellev.core.media.MediaGenerationRunner
import app.tellev.core.media.MediaGenerationStore
import app.tellev.core.media.MediaPromptPipeline
import app.tellev.core.media.MediaRecord
import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.Persona
import app.tellev.core.model.PresetCategory
import app.tellev.core.provider.CustomProviderConfig
import app.tellev.core.provider.NovelAiImageSettings
import app.tellev.core.provider.OpenAiCompatibilitySettings
import app.tellev.core.provider.ProviderAdapter
import app.tellev.core.provider.ProviderCatalog
import app.tellev.core.provider.ProviderConfigPersistence
import app.tellev.core.provider.ProviderDefaults
import app.tellev.core.provider.ProviderRegistry
import app.tellev.core.provider.ProviderStatus
import app.tellev.core.provider.supportsChatGeneration
import app.tellev.core.security.SecretStore
import app.tellev.core.storage.AppPreferences
import app.tellev.core.storage.StDataStore
import app.tellev.feature.chat.AndroidMediaPosterExtractor
import app.tellev.feature.settings.controller.AppearanceSettingsController
import app.tellev.feature.settings.controller.BackupSettingsController
import app.tellev.feature.settings.controller.ImageGenSettingsController
import app.tellev.feature.settings.controller.PersonaSecretSettingsController
import app.tellev.feature.settings.controller.PresetSettingsController
import app.tellev.feature.settings.controller.ProviderSettingsController
import app.tellev.ui.theme.ThemeAccent
import app.tellev.ui.theme.ThemeMode
import app.tellev.ui.theme.InterfaceStyle
import app.tellev.ui.theme.parseInterfaceStyle
import app.tellev.ui.theme.parseThemeAccent
import app.tellev.ui.theme.parseThemeMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** messageId shared by all test-tab records (kept out of real chat sessions by sessionId=preset name). */
private const val TEST_MESSAGE_ID = "media-test"

data class SettingsUiState(
    val providers: List<ProviderAdapter> = emptyList(),
    val selectedProviderId: String = "openai-compatible",
    val customConfigs: List<CustomProviderConfig> = emptyList(),
    val customConfigName: String = "",
    val baseUrl: String = "",
    val apiKey: String = "",
    val model: String = "",
    val compatibility: OpenAiCompatibilitySettings = OpenAiCompatibilitySettings(),
    val extraHeadersJson: String = "{}",
    val extraBodyJson: String = "{}",
    val providerStatus: ProviderStatus? = null,
    val isTesting: Boolean = false,
    val presets: List<GenerationPreset> = emptyList(),
    val selectedPresetNames: Map<PresetCategory, String> = emptyMap(),
    val personas: List<Persona> = emptyList(),
    val secretIds: List<String> = emptyList(),
    val interfaceStyle: InterfaceStyle = InterfaceStyle.Classic,
    val themeMode: ThemeMode = ThemeMode.System,
    val themeAccent: ThemeAccent = ThemeAccent.Classic,
    val chatBubbleAlpha: Float = 0.6f,
    val chatFontSizeSp: Int = 16,
    val chatImmersive: Boolean = false,
    val languageTag: String = "",
    val isLoading: Boolean = false,
    val error: String? = null,
    val info: String? = null,
    val availableModels: List<String> = emptyList(),
    // True when the media-backed ComfyUI preset system has a usable active preset.
    val mediaConfigured: Boolean = false,
    // ── 生图引擎选择与 NovelAI 生图（远程）──
    val imageEngine: String = ProviderCatalog.COMFYUI,
    val novelAiToken: String = "",
    val novelAiRelayToken: String = "",
    val novelAiSettings: NovelAiImageSettings = NovelAiImageSettings(),
    val novelAiStatus: ProviderStatus? = null,
    val isTestingNovelAi: Boolean = false,
)

class SettingsViewModel(
    private val dataStore: StDataStore,
    private val providerRegistry: ProviderRegistry,
    private val secretStore: SecretStore,
    private val appPreferences: AppPreferences,
    private val themeModeFlow: MutableStateFlow<ThemeMode>,
    private val themeAccentFlow: MutableStateFlow<ThemeAccent>,
    private val chatBubbleAlphaFlow: MutableStateFlow<Float>,
    private val chatFontSizeSpFlow: MutableStateFlow<Int>,
    private val chatImmersiveFlow: MutableStateFlow<Boolean>,
    private val interfaceStyleFlow: MutableStateFlow<InterfaceStyle> = MutableStateFlow(parseInterfaceStyle(appPreferences.interfaceStyleName)),
    private val pluginHub: PluginHub? = null,
    private val actingPluginId: String = SettingsPlugin.ID,
    private val actingChain: List<String> = emptyList(),
) : ViewModel() {

    internal val mediaDirectory = MediaDirectory(pluginHub, actingPluginId, actingChain)
    internal val access = SettingsAccess(pluginHub, actingPluginId, actingChain)
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    // Media-backed ComfyUI preset store (shared storage layout with the chat coordinators).
    private val mediaSettingsStore = MediaGenSettingsStore(ExtensionSettingsStore(dataStore.layout.extensions), secretStore)

    private val _uiState = MutableStateFlow(SettingsUiState(themeAccent = themeAccentFlow.value))
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    // Domain Controllers
    private val providerController = ProviderSettingsController(
        secretStore = secretStore,
        providerRegistry = providerRegistry,
        json = json,
        scope = viewModelScope,
        stateFlow = _uiState,
        directory = { app.tellev.core.plugin.builtin.ModelDirectory(pluginHub, actingPluginId, actingChain) },
    )

    private val imageGenController = ImageGenSettingsController(
        directory = mediaDirectory,
        secretStore = secretStore,
        providerRegistry = providerRegistry,
        scope = viewModelScope,
        stateFlow = _uiState,
    )

    private val presetController = PresetSettingsController(
        dataStore = dataStore,
        json = json,
        scope = viewModelScope,
        stateFlow = _uiState,
    )

    private val personaSecretController = PersonaSecretSettingsController(
        dataStore = dataStore,
        secretStore = secretStore,
        scope = viewModelScope,
        stateFlow = _uiState,
    )

    private val appearanceController = AppearanceSettingsController(
        appPreferences = appPreferences,
        themeModeFlow = themeModeFlow,
        themeAccentFlow = themeAccentFlow,
        chatBubbleAlphaFlow = chatBubbleAlphaFlow,
        chatFontSizeSpFlow = chatFontSizeSpFlow,
        chatImmersiveFlow = chatImmersiveFlow,
        interfaceStyleFlow = interfaceStyleFlow,
        stateFlow = _uiState,
    )

    private val backupController = BackupSettingsController(
        dataStore = dataStore,
        scope = viewModelScope,
        stateFlow = _uiState,
    )

    init {
        if (access.presets) observePresetChanges()
        loadInitialData()
        observeChatImmersive()
    }

    /**
     * 沉浸模式开关也会被聊天页双击改（写穿到 appPreferences + chatImmersiveFlow，见
     * ChatScreen）：uiState 只在启动时播种一次，不补收 flow 的话设置页开关会停在旧值。
     */
    private fun observeChatImmersive() {
        viewModelScope.launch {
            chatImmersiveFlow.collect { enabled ->
                _uiState.update { it.copy(chatImmersive = enabled) }
            }
        }
    }

    private fun observePresetChanges() {
        viewModelScope.launch {
            dataStore.presetChanges.collect {
                if (!access.presets) return@collect
                runCatching {
                    val presets = if (access.presets) dataStore.listPresets() else emptyList()
                    val selected = PresetCategory.entries.mapNotNull { category ->
                        dataStore.readSelectedPresetName(category)?.let { category to it }
                    }.toMap()
                    presets to selected
                }.onSuccess { (presets, selected) ->
                    _uiState.update { it.copy(presets = presets, selectedPresetNames = selected) }
                }
            }
        }
    }

    private fun loadInitialData() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            try {
                if (access.providers) ProviderConfigPersistence.migrateLegacyOpenAiCompatible(secretStore)
                val customConfigs = if (access.providers) ProviderConfigPersistence.listCustomConfigs(secretStore) else emptyList()

                val providers = providerRegistry.chatAdapters()
                val presets = if (access.presets) dataStore.listPresets() else emptyList()
                val selectedPresetNames = if (!access.presets) emptyMap() else PresetCategory.entries.mapNotNull { category ->
                    dataStore.readSelectedPresetName(category)?.let { category to it }
                }.toMap()
                val personas = if (access.personas) dataStore.listPersonas() else emptyList()
                val secretIds = if (access.secrets) secretStore.listSecretIds() else emptyList()
                val storedSelectedId = if (!access.providers) _uiState.value.selectedProviderId else secretStore.readSecret(ProviderDefaults.SELECTED_PROVIDER_SECRET_ID)
                    ?: _uiState.value.selectedProviderId
                val selectedId = if (
                    providerRegistry.find(ProviderConfigPersistence.adapterIdFor(storedSelectedId))
                        ?.supportsChatGeneration == true
                ) {
                    storedSelectedId
                } else {
                    ProviderCatalog.OPENAI_COMPATIBLE.also {
                        if (access.providers) secretStore.putSecret(ProviderDefaults.SELECTED_PROVIDER_SECRET_ID, it)
                    }
                }

                val fields = if (access.providers) providerController.loadConfigFields(selectedId, customConfigs)
                    else app.tellev.feature.settings.controller.ConfigFields("", "", "", "", OpenAiCompatibilitySettings())

                val mediaConfigured = access.media && mediaTestReady(MEDIA_TYPE_IMAGE, mediaSettingsStore.load().comfyGenerationReady())
                val imageEngine = if (access.media) ProviderConfigPersistence.loadImageEngine(secretStore) else ProviderCatalog.COMFYUI
                val novelAiSettings = if (access.media) ProviderConfigPersistence.loadNovelAiImageSettings(secretStore) else NovelAiImageSettings()
                val novelAiToken = if (!access.media) "" else
                    secretStore.readSecret("provider-${ProviderCatalog.NOVELAI_IMAGE}-apikey") ?: ""
                val novelAiRelayToken = if (!access.media) "" else secretStore.readSecret(NovelAiImageSettings.RELAY_TOKEN_SECRET_ID).orEmpty()

                _uiState.update {
                    it.copy(
                        providers = providers,
                        selectedProviderId = selectedId,
                        customConfigs = customConfigs,
                        customConfigName = fields.customConfigName,
                        presets = presets,
                        selectedPresetNames = selectedPresetNames,
                        personas = personas,
                        secretIds = secretIds,
                        interfaceStyle = parseInterfaceStyle(appPreferences.interfaceStyleName),
                        themeMode = parseThemeMode(appPreferences.themeModeName),
                        themeAccent = parseThemeAccent(appPreferences.themeAccentName),
                        chatBubbleAlpha = appPreferences.chatBubbleAlpha,
                        chatFontSizeSp = appPreferences.chatFontSizeSp,
                        chatImmersive = appPreferences.chatImmersive,
                        languageTag = appPreferences.languageTag,
                        baseUrl = fields.baseUrl,
                        apiKey = fields.apiKey,
                        model = fields.model,
                        compatibility = fields.compatibility,
                        extraHeadersJson = json.encodeToString(fields.compatibility.headers),
                        extraBodyJson = json.encodeToString(JsonObject.serializer(), fields.compatibility.extraBody),
                        isLoading = false,
                        mediaConfigured = mediaConfigured,
                        imageEngine = imageEngine,
                        novelAiToken = novelAiToken,
                        novelAiRelayToken = novelAiRelayToken,
                        novelAiSettings = novelAiSettings,
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        error = UiStrings.get(S.setvm_load_failed, e.message),
                    )
                }
            }
        }
    }

    // ── Provider Actions ──

    fun selectProvider(id: String) { if (access.providers) providerController.selectProvider(id) }
    fun activateProvider(id: String) { if (access.providers) providerController.activateProvider(id) }
    fun updateBaseUrl(url: String) { if (access.providers) providerController.updateBaseUrl(url) }
    fun updateApiKey(key: String) { if (access.providers) providerController.updateApiKey(key) }
    fun updateModel(model: String) { if (access.providers) providerController.updateModel(model) }
    fun updateModelsPath(value: String) { if (access.providers) providerController.updateModelsPath(value) }
    fun updateChatCompletionsPath(value: String) { if (access.providers) providerController.updateChatCompletionsPath(value) }
    fun updateAuthHeader(value: String) { if (access.providers) providerController.updateAuthHeader(value) }
    fun updateAuthScheme(value: String) { if (access.providers) providerController.updateAuthScheme(value) }
    fun updateIncludeUsage(value: Boolean) { if (access.providers) providerController.updateIncludeUsage(value) }
    fun updateSupportsModelListing(value: Boolean) { if (access.providers) providerController.updateSupportsModelListing(value) }
    fun updateSupportsTopK(value: Boolean) { if (access.providers) providerController.updateSupportsTopK(value) }
    fun updateSupportsTools(value: Boolean) { if (access.providers) providerController.updateSupportsTools(value) }
    fun updateSupportsReasoning(value: Boolean) { if (access.providers) providerController.updateSupportsReasoning(value) }
    fun updateSupportsVision(value: Boolean) { if (access.providers) providerController.updateSupportsVision(value) }
    fun updateMaxTokensField(value: String) { if (access.providers) providerController.updateMaxTokensField(value) }
    fun updateExtraHeadersJson(value: String) { if (access.providers) providerController.updateExtraHeadersJson(value) }
    fun updateExtraBodyJson(value: String) { if (access.providers) providerController.updateExtraBodyJson(value) }
    fun updateCustomConfigName(name: String) { if (access.providers) providerController.updateCustomConfigName(name) }
    fun createCustomConfig() { if (access.providers) providerController.createCustomConfig() }
    fun deleteCustomConfig(rawId: String) { if (access.providers) providerController.deleteCustomConfig(rawId) }
    fun testConnection() { if (access.providers) providerController.testConnection() }
    fun saveProviderConfig() { if (access.providers && access.network) providerController.saveProviderConfig() }

    // ── Image Generation Actions ──

    /** Re-read the media preset store into [SettingsUiState.mediaConfigured] for the entry summary. */
    fun refreshMediaConfigured() {
        if (!access.media) return
        viewModelScope.launch {
            val configured = runCatching { mediaSettingsStore.load().comfyGenerationReady() }.getOrDefault(false)
            _uiState.update { it.copy(mediaConfigured = mediaTestReady(MEDIA_TYPE_IMAGE, configured)) }
        }
    }

    fun selectImageEngine(engine: String) { if (access.media) imageGenController.selectImageEngine(engine) }
    fun updateNovelAiToken(value: String) { if (access.media) imageGenController.updateNovelAiToken(value) }
    fun updateNovelAiRelayToken(value: String) { if (access.media) imageGenController.updateNovelAiRelayToken(value) }
    fun updateNovelAiSettings(transform: (NovelAiImageSettings) -> NovelAiImageSettings) { if (access.media) imageGenController.updateNovelAiSettings(transform) }
    fun testNovelAiImage() { if (access.media) imageGenController.testNovelAiImage() }
    fun saveNovelAiImageConfig() { if (access.media) imageGenController.saveNovelAiImageConfig() }

    // ── Media test generation (plugin「测试生成」tab) ──

    /** Shared one-shot engine; poster extraction uses the Android first-frame decoder. */
    private val mediaRunner by lazy {
        val native =
            MediaGenerationRunner(
                dataStore = dataStore,
                providerRegistry = providerRegistry,
                secretStore = secretStore,
                settingsStore = mediaSettingsStore,
                posterExtractor = AndroidMediaPosterExtractor,
            )
        RoutedMediaGenerator(
            pluginHub, actingPluginId, dataStore.layout, native,
            upstream = PluginCallContext(actingPluginId, Services.SETTINGS_UI, callerChain = actingChain, timeoutMs = 300_000L),
            poster = AndroidMediaPosterExtractor,
        )
    }
    private val mediaStore by lazy { MediaGenerationStore(dataStore.layout) }

    /** Data root for resolving generated-media relative paths in the test tab UI. */
    val mediaDataRoot: java.io.File get() = dataStore.layout.root.toFile()

    data class MediaTestRun(
        val mediaType: String,
        val running: Boolean,
        /** Elapsed seconds while [running] (UI countdown base). */
        val startedAtMillis: Long,
        /** Terminal record on completion: DONE carries the file, ERROR the message. */
        val record: MediaRecord?,
    )

    private val _mediaTestRun = MutableStateFlow<MediaTestRun?>(null)
    val mediaTestRun: StateFlow<MediaTestRun?> = _mediaTestRun.asStateFlow()

    /**
     * One-shot generation from the test tab: full style/beauty/upscale pipeline, no character
     * tags and no cooldown bookkeeping (plugin runTestGenerate). The record lands in a
     * per-preset media store so the chat gallery picks it up via readAll.
     */
    internal fun mediaTestReady(mediaType: String, configured: Boolean) =
        access.media && mediaRunner.ready(mediaType, configured)

    fun runMediaTest(prompt: String, mediaType: String) {
        if (!access.media) return
        val trimmed = prompt.trim()
        if (trimmed.isBlank() || _mediaTestRun.value?.running == true) return
        val route = mediaRunner.selection(mediaType)
        _mediaTestRun.value = MediaTestRun(mediaType, running = true, startedAtMillis = System.currentTimeMillis(), record = null)
        viewModelScope.launch {
            val settings = runCatching { mediaSettingsStore.load() }.getOrNull()
            val storeId = settings?.activePreset()?.name?.trim().takeUnless { it.isNullOrEmpty() } ?: "test"
            val occurrence = withContext(Dispatchers.IO) {
                (mediaStore.read(storeId).maxOfOrNull { it.occurrence } ?: -1) + 1
            }
            val record = MediaRecord(
                id = MediaRecord.slotKey(storeId, TEST_MESSAGE_ID, occurrence),
                sessionId = storeId,
                messageId = TEST_MESSAGE_ID,
                occurrence = occurrence,
                // Unique hash: test runs share no cooldown/lock state with chat floors.
                promptHash = MediaPromptPipeline.promptHash(
                    MediaPromptPipeline.normalizePrompt(trimmed) + "#" + System.currentTimeMillis(),
                ),
                rawPrompt = trimmed,
                status = MediaGenStatus.GENERATING,
                mediaType = mediaType,
                createdAtMillis = System.currentTimeMillis(),
            )
            try {
                val output = mediaRunner.generate("media-test", trimmed, mediaType, route = route)
                val done = record.copy(
                    status = MediaGenStatus.DONE,
                    finalPrompt = output.finalPrompt,
                    prefixName = output.prefixName,
                    relativePath = output.relativePath,
                    mediaType = output.mediaType,
                    format = output.format,
                    posterPath = output.posterPath,
                )
                withContext(Dispatchers.IO) { mediaStore.upsert(done) }
                pluginHub?.postHostEvent(Events.MEDIA_LIBRARY_CHANGED, buildJsonObject { put("source", "media-test") })
                _mediaTestRun.value = MediaTestRun(mediaType, false, 0L, done)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val failed = record.copy(status = MediaGenStatus.ERROR, error = e.message ?: "generation failed")
                withContext(Dispatchers.IO) { mediaStore.upsert(failed) }
                _mediaTestRun.value = MediaTestRun(mediaType, false, 0L, failed)
            }
        }
    }

    // ── Preset Actions ──

    fun loadPresets() { if (access.presets) presetController.loadPresets() }
    fun savePreset(preset: GenerationPreset) { if (access.presets) presetController.savePreset(preset) }
    fun selectPreset(preset: GenerationPreset) { if (access.presets) presetController.selectPreset(preset) }
    fun copyPreset(preset: GenerationPreset, requestedName: String) { if (access.presets) presetController.copyPreset(preset, requestedName) }
    fun renamePreset(preset: GenerationPreset, requestedName: String) { if (access.presets) presetController.renamePreset(preset, requestedName) }
    fun exportPreset(context: Context, uri: Uri, preset: GenerationPreset) { if (access.presets && access.files) presetController.exportPreset(context, uri, preset) }
    fun deletePreset(id: String, providerType: String? = null) { if (access.presets) presetController.deletePreset(id, providerType) }
    fun importPreset(context: Context, uri: Uri, providerCategory: String) { if (access.presets && access.files) presetController.importPreset(context, uri, providerCategory) }

    // ── Persona & Secret Actions ──

    fun addPersona(name: String, description: String) { if (access.personas) personaSecretController.addPersona(name, description) }
    fun updatePersona(id: String, name: String, description: String) { if (access.personas) personaSecretController.updatePersona(id, name, description) }
    fun deletePersona(id: String) { if (access.personas) personaSecretController.deletePersona(id) }
    fun addSecret(key: String, value: String) { if (access.secrets) personaSecretController.addSecret(key, value) }
    fun deleteSecret(key: String) { if (access.secrets) personaSecretController.deleteSecret(key) }

    // ── Appearance Actions ──

    private fun change(key: String, value: JsonPrimitive, standalone: () -> Unit) {
        val hub = pluginHub ?: return standalone()
        viewModelScope.launch {
            try {
                val direct = actingPluginId != SettingsPlugin.ID && hub.resolveProviderId(Services.SETTINGS_WRITE, actingPluginId) == null
                hub.call(actingPluginId, if (direct) SettingsActions.SERVICE else Services.SETTINGS_WRITE, buildJsonObject {
                    if (direct) put("action", "appearance.write")
                    put("key", key)
                    put("value", value)
                }, callerChain = actingChain)
            } catch (failure: PluginException) {
                _uiState.update { it.copy(error = failure.message) }
            }
        }
    }

    fun setInterfaceStyle(style: InterfaceStyle) = change("interfaceStyle", JsonPrimitive(style.name)) { appearanceController.setInterfaceStyle(style) }
    fun setThemeMode(mode: ThemeMode) = change("themeMode", JsonPrimitive(mode.name)) { appearanceController.setThemeMode(mode) }
    fun setThemeAccent(accent: ThemeAccent) = change("themeAccent", JsonPrimitive(accent.name)) { appearanceController.setThemeAccent(accent) }
    fun setChatBubbleAlpha(alpha: Float) = change("chatBubbleAlpha", JsonPrimitive(alpha)) { appearanceController.setChatBubbleAlpha(alpha) }
    fun setChatFontSizeSp(size: Int) = change("chatFontSizeSp", JsonPrimitive(size)) { appearanceController.setChatFontSizeSp(size) }
    fun setChatImmersive(enabled: Boolean) = change("chatImmersive", JsonPrimitive(enabled)) { appearanceController.setChatImmersive(enabled) }
    fun setLanguage(tag: String) { if (access.preferences) appearanceController.setLanguage(tag) }

    // ── Backup Actions ──

    fun exportBackup(context: Context, targetUri: Uri) { if (access.backup) backupController.exportBackup(context, targetUri) }
    fun importBackup(context: Context, uri: Uri) { if (access.backup) backupController.importBackup(context, uri) }

    // ── Notice Actions ──

    fun clearError() {
        _uiState.update { it.copy(error = null) }
    }

    fun clearInfo() {
        _uiState.update { it.copy(info = null) }
    }
}

class SettingsViewModelFactory(
    private val dataStore: StDataStore,
    private val providerRegistry: ProviderRegistry,
    private val secretStore: SecretStore,
    private val appPreferences: AppPreferences,
    private val themeModeFlow: MutableStateFlow<ThemeMode>,
    private val themeAccentFlow: MutableStateFlow<ThemeAccent>,
    private val chatBubbleAlphaFlow: MutableStateFlow<Float>,
    private val chatFontSizeSpFlow: MutableStateFlow<Int>,
    private val chatImmersiveFlow: MutableStateFlow<Boolean>,
    private val interfaceStyleFlow: MutableStateFlow<InterfaceStyle> = MutableStateFlow(parseInterfaceStyle(appPreferences.interfaceStyleName)),
    private val pluginHub: PluginHub? = null,
    private val actingPluginId: String = SettingsPlugin.ID,
    private val actingChain: List<String> = emptyList(),
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(SettingsViewModel::class.java)) {
            return SettingsViewModel(
                dataStore = dataStore,
                providerRegistry = providerRegistry,
                secretStore = secretStore,
                appPreferences = appPreferences,
                themeModeFlow = themeModeFlow,
                themeAccentFlow = themeAccentFlow,
                chatBubbleAlphaFlow = chatBubbleAlphaFlow,
                chatFontSizeSpFlow = chatFontSizeSpFlow,
                chatImmersiveFlow = chatImmersiveFlow,
                interfaceStyleFlow = interfaceStyleFlow,
                pluginHub = pluginHub,
                actingPluginId = actingPluginId,
                actingChain = actingChain,
            ) as T
        }
        throw IllegalArgumentException("未知 ViewModel 类型：${modelClass.name}")
    }
}
