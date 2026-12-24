package app.tellev.feature.extensions

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.tellev.core.extension.EjsTemplateSettings
import app.tellev.core.extension.ExtensionHost
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.moduleId
import kotlinx.serialization.json.*
import app.tellev.core.extension.ExtensionSettingsStore
import app.tellev.core.extension.TavernHelperSettings
import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.model.PresetCategory
import app.tellev.core.provider.resolveActivePreset
import app.tellev.core.regex.RegexImport
import app.tellev.core.security.SecretStore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CancellationException
import app.tellev.core.regex.CharacterRegexApplier
import app.tellev.core.storage.StDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path

@kotlinx.serialization.Serializable
data class ExtensionInfo(
    val id: String,
    val name: String,
    val description: String,
    val loaded: Boolean,
    val permissions: List<String>,
    val locked: Boolean = false,
    val installed: Boolean = false,
)

data class CharacterAssetInfo(
    val characterId: String,
    val characterName: String,
    val worldBookId: String?,
    val regexScripts: Int,
    val regexScriptSummaries: List<CharacterRegexApplier.RegexScriptSummary>,
    val tavernHelperScripts: Int,
    val tavernHelperData: Int,
)

/** Regex scripts embedded in the active preset (`extensions.regex_scripts`). */
data class PresetRegexInfo(
    val category: PresetCategory,
    /** File stem of the saved preset, so mutations can write back to it. */
    val presetId: String,
    val presetName: String,
    val scripts: List<CharacterRegexApplier.RegexScriptSummary>,
)

data class ExtensionsUiState(
    val globalRegexScripts: JsonArray = JsonArray(emptyList()),
    val presetRegex: PresetRegexInfo? = null,
    val regexImportPreview: JsonArray? = null,
    val regexImportCharacters: List<app.tellev.core.model.CharacterSummary> = emptyList(),
    val regexBusy: Boolean = false,
    val notice: String? = null,
    val extensions: List<ExtensionInfo> = emptyList(),
    val characterAssets: List<CharacterAssetInfo> = emptyList(),
    val disabledRegexScripts: Map<String, Set<String>> = emptyMap(),
    val isLoading: Boolean = false,
    val error: String? = null,
    // Built-in compat-module settings
    val ejsTemplateSettings: EjsTemplateSettings = EjsTemplateSettings.DEFAULT,
    val tavernHelperSettings: TavernHelperSettings = TavernHelperSettings.DEFAULT,
    val runtime: ExtensionRuntimeOverview = ExtensionRuntimeOverview(),
    // Which settings sheet is currently open (null = none)
    val settingsSheetTarget: String? = null,
    val debugSheetTarget: String? = null,
)

class ExtensionsViewModel(
    private val dataStore: StDataStore,
    private val extensionHost: ExtensionHost,
    private val hub: PluginHub,
    private val settingsStore: ExtensionSettingsStore,
    private val secretStore: SecretStore,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ExtensionsUiState())
    val uiState: StateFlow<ExtensionsUiState> = _uiState.asStateFlow()
    private val regexWrites = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    private suspend fun manage(params: JsonObject) =
        hub.call(moduleId(Services.EXTENSIONS_UI), Services.EXTENSIONS_MANAGE, params).jsonObject

    private suspend fun manage(action: String, fill: JsonObjectBuilder.() -> Unit = {}) =
        manage(buildJsonObject { put("action", action); fill() })

    private suspend fun regexList(scope: RegexScope) = manage(scope.params("regex.list"))

    private suspend fun saveSettings(key: String, data: JsonElement) {
        val current = manage("settings.read")
        manage("settings.update") {
            put("revision", current.getValue("revision"))
            put("patch", buildJsonObject { put(key, data) })
        }
    }

    init {
        observeExtensionEvents()
        extensionHost.snapshotHostEvents().forEach(::handleExtensionEvent)
        loadExtensions()
        loadCompatModuleSettings()
    }

    private fun loadCompatModuleSettings() {
        viewModelScope.launch {
            settingsStore.compat.state.collect { settings ->
                if (settings != null) _uiState.update {
                    it.copy(ejsTemplateSettings = settings.ejs, tavernHelperSettings = settings.helper)
                }
            }
        }
        launchSettingsChange {
            val data = manage("settings.read")["data"]?.jsonObject ?: return@launchSettingsChange
            _uiState.update { current -> current.copy(
                ejsTemplateSettings = json.decodeFromJsonElement(EjsTemplateSettings.serializer(), data.getValue("EjsTemplate")),
                tavernHelperSettings = json.decodeFromJsonElement(TavernHelperSettings.serializer(), data.getValue("tavern_helper")),
            ) }
        }
    }

    private fun launchSettingsChange(action: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(error = UiStrings.get(S.chatgenco_error_generic, e.message.orEmpty())) }
            }
        }
    }

    private fun loadExtensions() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            try {
                val assets = withContext(Dispatchers.IO) {
                    dataStore.bootstrap()
                    readCharacterAssets()
                }
                val disabledRegex = withContext(Dispatchers.IO) {
                    dataStore.readDisabledRegexScriptIds()
                }
                val globalScripts = regexList(RegexScope.Global).getValue("scripts").jsonArray
                val presetRegex = readPresetRegex()
                val items = manage("list").getValue("items").jsonArray.map {
                    json.decodeFromJsonElement(ExtensionInfo.serializer(), it)
                }
                _uiState.update { state ->
                    state.copy(
                        extensions = items,
                        globalRegexScripts = globalScripts,
                        presetRegex = presetRegex,
                        characterAssets = assets,
                        disabledRegexScripts = disabledRegex,
                        isLoading = false,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        error = UiStrings.get(S.extvm_load_failed, e.message),
                    )
                }
            }
        }
    }

    /**
     * Toggle a non-locked extension.  Built-in locked modules cannot be
     * toggled.  Installed extensions are actually loaded into / unloaded
     * from the [ExtensionHost] WebView instead of just flipping a boolean.
     */
    fun toggleExtension(id: String) {
        val ext = _uiState.value.extensions.find { it.id == id } ?: return
        if (ext.locked) return

        viewModelScope.launch {
            try {
                val response = manage(if (ext.loaded) "unload" else "load") { put("id", id) }
                val loaded = response.getValue("loaded").jsonPrimitive.boolean
                updateRuntimeLoadedState(id, loaded)
                updateExtension(id) { it.copy(loaded = loaded) }
                if (!ext.loaded && !loaded) {
                    _uiState.update { it.copy(error = UiStrings.get(S.extvm_toggle_failed, "compat.st")) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                recordLocalFailure(id, UiStrings.get(S.extvm_toggle_failed, e.message ?: e::class.simpleName))
                _uiState.update { it.copy(error = UiStrings.get(S.extvm_toggle_failed, e.message)) }
            }
        }
    }

    fun refreshExtensions() {
        loadExtensions()
    }

    /** All import, switch and deletion mutations share one queue and re-read authoritative storage. */
    private fun regexOperation(operation: suspend () -> Unit) {
        if (_uiState.value.regexBusy) return
        _uiState.update { it.copy(regexBusy = true, error = null) }
        viewModelScope.launch {
            try {
                regexWrites.withLock { withContext(Dispatchers.IO) { operation() } }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                _uiState.update { it.copy(error = UiStrings.get(S.ri_failed, e.message.orEmpty())) }
            } finally {
                _uiState.update { it.copy(regexBusy = false) }
            }
        }
    }

    fun prepareRegexImport(context: android.content.Context, uri: android.net.Uri) = regexOperation {
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                require(total <= 12_000_000) { UiStrings.get(S.ri_too_large) }
                output.write(buffer, 0, read)
            }
            output.toByteArray()
        } ?: error(UiStrings.get(S.ri_read_failed))
        val scripts = RegexImport.parse(bytes.decodeToString(throwOnInvalidSequence = true))
        val characters = dataStore.listCharacters()
        _uiState.update { it.copy(regexImportPreview = scripts, regexImportCharacters = characters) }
    }

    fun dismissRegexImport() {
        if (!_uiState.value.regexBusy) _uiState.update { it.copy(regexImportPreview = null) }
    }

    fun confirmRegexImport(characterId: String?) = regexOperation {
        val incoming = _uiState.value.regexImportPreview ?: return@regexOperation
        val card = characterId?.let { dataStore.readCharacter(it) }
        val scope = if (characterId == null) RegexScope.Global else RegexScope.Character(characterId)
        val revision = regexList(scope).getValue("revision")
        val result = manage(scope.params("regex.import") {
            put("revision", revision)
            put("scripts", incoming)
        })
        _uiState.update { it.copy(regexImportPreview = null) }
        refreshRegexAssets()
        _uiState.update { it.copy(notice = UiStrings.get(S.ri_success, result.getValue("added").jsonPrimitive.int, result.getValue("replaced").jsonPrimitive.int,
            card?.name ?: UiStrings.get(S.ri_global))) }
    }

    private suspend fun refreshRegexAssets() {
        val globals = regexList(RegexScope.Global).getValue("scripts").jsonArray
        val presetRegex = readPresetRegex()
        val assets = readCharacterAssets()
        _uiState.update { it.copy(globalRegexScripts = globals, presetRegex = presetRegex, characterAssets = assets, disabledRegexScripts = emptyMap()) }
    }

    /** Scripts of the preset chat currently runs (its working copy when selected). */
    private suspend fun readPresetRegex(): PresetRegexInfo? {
        val preset = resolveActivePreset(dataStore, secretStore) ?: return null
        return PresetRegexInfo(
            category = preset.category,
            presetId = preset.id,
            presetName = preset.name,
            scripts = CharacterRegexApplier.summarizeScripts(RegexImport.scripts(preset)),
        )
    }

    fun toggleRegexScript(scope: RegexScope, scriptId: String) = mutateRegex(scope, scriptId, delete = false)
    fun deleteRegexScript(scope: RegexScope, scriptId: String) = mutateRegex(scope, scriptId, delete = true)

    private fun mutateRegex(scope: RegexScope, scriptId: String, delete: Boolean) = regexOperation {
        val revision = regexList(scope).getValue("revision")
        manage(scope.params(if (delete) "regex.delete" else "regex.toggle") {
            put("scriptId", scriptId)
            put("revision", revision)
            if (delete) put("confirmed", true)
        })
        refreshRegexAssets()
    }

    fun clearNotice() { _uiState.update { it.copy(notice = null) } }

    fun clearError() {
        _uiState.update { it.copy(error = null) }
    }

    // ── runtime events and permission requests ─────────────────────────

    /**
     * Consume the host event stream once so load state, logs, prompt
     * diagnostics cannot drift apart. Permissions live in ExtensionConsentHost. Refresh uses
     * the runtime loaded-id table instead of recreating every discovered
     * extension as unloaded.
     */
    private fun observeExtensionEvents() {
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            extensionHost.events.collect(::handleExtensionEvent)
        }
    }

    private fun handleExtensionEvent(event: app.tellev.core.extension.ExtensionEvent) {
        val nowMillis = System.currentTimeMillis()
        _uiState.update { state ->
            val runtime = reduceExtensionRuntimeEvent(state.runtime, event, nowMillis)
            val loaded = when (event.name) {
                "extension_loaded" -> true
                "extension_unloaded", "extension_load_failed" -> false
                else -> null
            }
            state.copy(
                runtime = runtime,
                extensions = if (loaded == null || event.extensionId == null) {
                    state.extensions
                } else {
                    state.extensions.map { extension ->
                        if (extension.id == event.extensionId) extension.copy(loaded = loaded)
                        else extension
                    }
                },
            )
        }
    }

    fun openDebug(extensionId: String) {
        _uiState.update { it.copy(debugSheetTarget = extensionId, settingsSheetTarget = null) }
    }

    fun closeDebug() {
        _uiState.update { it.copy(debugSheetTarget = null) }
    }

    fun clearRuntimeLogs(extensionId: String?) {
        launchSettingsChange {
            manage("logs.clear") { put("confirmed", true); if (extensionId != null) put("id", extensionId) }
        }
        _uiState.update { state ->
            val logs = if (extensionId == null) emptyList()
            else state.runtime.logs.filterNot { it.extensionId == extensionId }
            state.copy(runtime = state.runtime.copy(logs = logs))
        }
    }

    fun clearPromptDebugSnapshot() {
        launchSettingsChange { manage("diagnostics.clear") { put("confirmed", true) } }
        _uiState.update { state ->
            state.copy(runtime = state.runtime.copy(promptDebugSnapshot = null))
        }
    }

    // ── compat-module settings ────────────────────────────────────────

    fun openSettings(extensionId: String) {
        _uiState.update { it.copy(settingsSheetTarget = extensionId, debugSheetTarget = null) }
    }

    fun closeSettings() {
        _uiState.update { it.copy(settingsSheetTarget = null) }
    }

    fun updateEjsTemplateSettings(settings: EjsTemplateSettings) {
        launchSettingsChange {
            saveSettings("EjsTemplate", extensionJson.encodeToJsonElement(EjsTemplateSettings.serializer(), settings))
        }
    }

    fun updateTavernHelperSettings(settings: TavernHelperSettings) {
        launchSettingsChange {
            saveSettings("tavern_helper", extensionJson.encodeToJsonElement(TavernHelperSettings.serializer(), settings))
        }
    }

    fun resetEjsTemplateSettings() {
        updateEjsTemplateSettings(EjsTemplateSettings.DEFAULT)
    }

    fun resetTavernHelperSettings() {
        updateTavernHelperSettings(TavernHelperSettings.DEFAULT)
    }

    // ── character asset discovery ──────────────────────────────────────

    private fun readCharacterAssets(): List<CharacterAssetInfo> {
        val root = dataStore.layout.extensions.resolve("character-assets")
        if (!Files.isDirectory(root)) return emptyList()
        return Files.list(root).use { stream ->
            stream.iterator().asSequence()
                .filter { Files.isDirectory(it) }
                .mapNotNull { dir ->
                    val manifest = dir.resolve("manifest.json")
                    if (!Files.isRegularFile(manifest)) return@mapNotNull null
                    val obj = json.parseToJsonElement(manifest.toFile().readText()).jsonObject
                    val regexSummaries = readRegexScriptSummaries(dir.resolve("regex_scripts.json"))
                    CharacterAssetInfo(
                        characterId = obj.stringValue("character_id") ?: dir.fileName.toString(),
                        characterName = obj.stringValue("character_name") ?: dir.fileName.toString(),
                        worldBookId = obj.stringValue("world_book_id"),
                        regexScripts = obj.intValue("regex_scripts"),
                        regexScriptSummaries = regexSummaries,
                        tavernHelperScripts = obj.intValue("TavernHelper_scripts"),
                        tavernHelperData = obj.intValue("tavern_helper"),
                    )
                }
                .sortedBy { it.characterName }
                .toList()
        }
    }

    private fun readRegexScriptSummaries(path: Path): List<CharacterRegexApplier.RegexScriptSummary> {
        if (!Files.isRegularFile(path)) return emptyList()
        val array = runCatching { json.parseToJsonElement(path.toFile().readText()) as? JsonArray }
            .getOrNull() ?: return emptyList()
        return CharacterRegexApplier.summarizeScripts(array)
    }

    private fun updateExtension(id: String, transform: (ExtensionInfo) -> ExtensionInfo) {
        _uiState.update { state ->
            state.copy(extensions = state.extensions.map { if (it.id == id) transform(it) else it })
        }
    }

    private fun updateRuntimeLoadedState(id: String, loaded: Boolean) {
        _uiState.update { state ->
            state.copy(
                runtime = state.runtime.withLoadedState(id, loaded, System.currentTimeMillis()),
            )
        }
    }

    private fun recordLocalFailure(id: String, message: String) {
        _uiState.update { state ->
            state.copy(
                runtime = state.runtime.withLocalFailure(id, message, System.currentTimeMillis()),
            )
        }
    }

    private fun JsonObject.stringValue(key: String): String? =
        this[key]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun JsonObject.intValue(key: String): Int =
        this[key]?.jsonPrimitive?.intOrNull ?: 0
}

class ExtensionsViewModelFactory(
    private val dataStore: StDataStore,
    private val extensionHost: ExtensionHost,
    private val hub: PluginHub,
    private val settingsStore: ExtensionSettingsStore,
    private val secretStore: SecretStore,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(ExtensionsViewModel::class.java)) {
            return ExtensionsViewModel(dataStore, extensionHost, hub, settingsStore, secretStore) as T
        }
        throw IllegalArgumentException("未知 ViewModel 类型：${modelClass.name}")
    }
}
