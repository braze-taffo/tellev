package app.tellev.feature.extensions

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.tellev.core.extension.EjsTemplateSettings
import app.tellev.core.extension.ExtensionHost
import app.tellev.core.extension.ExtensionManifest
import app.tellev.core.extension.ExtensionPermission
import app.tellev.core.extension.ExtensionPermissionManager
import app.tellev.core.extension.ExtensionSettingsStore
import app.tellev.core.extension.TavernHelperSettings
import app.tellev.core.extension.withCompatDefaultPermissions
import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.model.PresetCategory
import app.tellev.core.prompt.DefaultPromptEngine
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path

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
    val pendingPermissionRequests: List<PendingExtensionPermission> = emptyList(),
    // Which settings sheet is currently open (null = none)
    val settingsSheetTarget: String? = null,
    val debugSheetTarget: String? = null,
)

class ExtensionsViewModel(
    private val dataStore: StDataStore,
    private val extensionHost: ExtensionHost,
    private val permissionManager: ExtensionPermissionManager,
    private val settingsStore: ExtensionSettingsStore,
    private val secretStore: SecretStore,
    private val promptEngine: app.tellev.core.prompt.PromptEngine? = null,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ExtensionsUiState())
    val uiState: StateFlow<ExtensionsUiState> = _uiState.asStateFlow()
    private val regexWrites = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Permissions that are safe to auto-grant on extension install without
     * explicit runtime approval.  `Secrets`, `ProviderRequest`, and `Network`
     * are excluded — they gate API keys, paid API calls, and arbitrary
     * outbound traffic respectively, so they must go through the
     * `permission_requested` → UI prompt → `deliverPermissionResult` flow.
     */
    private val safeInstallPermissions: Set<ExtensionPermission> = setOf(
        ExtensionPermission.Storage,
        ExtensionPermission.UiPanel,
        ExtensionPermission.Clipboard,
    )

    /** Manifests for extensions discovered on disk, keyed by id. */
    private val installedManifests = mutableMapOf<String, ExtensionManifest>()

    /** Script source for installed extensions, keyed by id. */
    private val installedScripts = mutableMapOf<String, String>()

    init {
        observeExtensionEvents()
        extensionHost.snapshotHostEvents().forEach(::handleExtensionEvent)
        loadExtensions()
        loadCompatModuleSettings()
    }

    private fun loadCompatModuleSettings() {
        viewModelScope.launch {
            val ejs = settingsStore.readEjsTemplateSettings()
            val th = settingsStore.readTavernHelperSettings()
            _uiState.update { it.copy(ejsTemplateSettings = ejs, tavernHelperSettings = th) }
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
                val globalScripts = dataStore.readGlobalRegexScripts()
                val presetRegex = readPresetRegex()
                val runtimeSnapshot = _uiState.value.runtime
                val installed = withContext(Dispatchers.IO) { scanInstalledExtensions(runtimeSnapshot) }
                _uiState.update { state ->
                    val currentInstalled = installed.map { extension ->
                        extension.copy(
                            loaded = resolveExtensionLoaded(
                                extensionId = extension.id,
                                runtime = state.runtime,
                                hostHasCapability = extensionHost.capabilityToken(extension.id) != null,
                            ),
                        )
                    }
                    state.copy(
                        extensions = builtInExtensions() + currentInstalled,
                        globalRegexScripts = globalScripts,
                        presetRegex = presetRegex,
                        characterAssets = assets,
                        disabledRegexScripts = disabledRegex,
                        isLoading = false,
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        extensions = builtInExtensions(),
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
            runCatching {
                if (ext.loaded) {
                    extensionHost.unload(id)
                    updateRuntimeLoadedState(id, loaded = false)
                    updateExtension(id) { it.copy(loaded = false) }
                } else {
                    val manifest = installedManifests[id]
                    val script = installedScripts[id] ?: ""
                    if (manifest == null) {
                        _uiState.update { s -> s.copy(error = UiStrings.get(S.extvm_manifest_not_found, id)) }
                        return@runCatching
                    }
                    // Only pre-grant low-risk permissions (Storage, UiPanel,
                    // Clipboard).  High-risk permissions (Secrets,
                    // ProviderRequest, Network) require explicit runtime
                    // approval via requestPermissionAsync → permission_requested
                    // event → UI prompt → deliverPermissionResult.
                    val safePermissions = manifest.permissions.filter {
                        it in safeInstallPermissions
                    }
                    val minClient = manifest.minimumClientVersion
                    if (minClient.isNotBlank() && !meetsMinimumClientVersion(minClient)) {
                        _uiState.update { s ->
                            s.copy(error = UiStrings.get(S.extvm_client_version_too_low, id, minClient))
                        }
                        return@runCatching
                    }
                    permissionManager.grantAll(id, safePermissions)
                    extensionHost.load(manifest, script)
                    updateRuntimeLoadedState(id, loaded = true)
                    updateExtension(id) { it.copy(loaded = true) }
                }
            }.onFailure { e ->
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
        val result = RegexImport.importInto(dataStore, incoming, characterId)
        _uiState.update { it.copy(regexImportPreview = null) }
        refreshRegexAssets()
        _uiState.update { it.copy(notice = UiStrings.get(S.ri_success, result.added, result.replaced,
            card?.name ?: UiStrings.get(S.ri_global))) }
    }

    private suspend fun refreshRegexAssets() {
        val globals = dataStore.readGlobalRegexScripts()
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
        fun patch(scripts: JsonArray): JsonArray = if (delete) RegexImport.delete(scripts, scriptId) else RegexImport.toggle(scripts, scriptId)
        when (scope) {
            is RegexScope.Preset -> {
                val category = scope.category
                val named = dataStore.readPreset(category, scope.presetId)
                    ?: error(UiStrings.get(S.prrepo_error_not_found, category.name.lowercase(), scope.presetId))
                val updated = RegexImport.withScripts(named, patch(RegexImport.scripts(named)))
                // Chat renders from the working copy, so it is updated first;
                // the saved file follows so the switch survives re-selecting
                // the preset. Each keeps its own unrelated content, so unsaved
                // working tweaks are not clobbered by a whole-file copy.
                if (dataStore.readSelectedPresetName(category) == scope.presetId) {
                    dataStore.readPreset(category, "in_use")?.let { working ->
                        dataStore.saveWorkingPreset(category, RegexImport.withScripts(working, RegexImport.scripts(updated)))
                    }
                }
                dataStore.savePreset(updated)
            }
            is RegexScope.Character -> {
                val card = dataStore.readCharacter(scope.characterId)
                    ?: error(UiStrings.get(S.extvm_regex_script_not_found, scriptId))
                dataStore.saveCharacter(RegexImport.withScripts(card, patch(RegexImport.scripts(card))))
            }
            RegexScope.Global -> dataStore.saveGlobalRegexScripts(patch(dataStore.readGlobalRegexScripts()))
        }
        refreshRegexAssets()
    }

    fun clearNotice() { _uiState.update { it.copy(notice = null) } }

    fun clearError() {
        _uiState.update { it.copy(error = null) }
    }

    // ── runtime events and permission requests ─────────────────────────

    /**
     * Consume the host event stream once so load state, logs, prompt
     * diagnostics and permission requests cannot drift apart. Refresh uses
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

        if (event.name == "permission_resolved") {
            val requestId = event.payload["requestId"]?.jsonPrimitive?.contentOrNull ?: return
            _uiState.update { state ->
                state.copy(
                    pendingPermissionRequests = state.pendingPermissionRequests.filterNot {
                        it.requestId == requestId
                    },
                )
            }
            return
        }

        if (event.name != "permission_requested") return
        val extensionId = event.extensionId ?: return
        val requestId = event.payload["requestId"]?.jsonPrimitive?.contentOrNull ?: return
        val permName = event.payload["permission"]?.jsonPrimitive?.contentOrNull ?: return
        val permission = runCatching { ExtensionPermission.valueOf(permName) }.getOrNull()
        if (permission == null) {
            extensionHost.deliverPermissionResult(requestId, false)
            return
        }
        val request = PendingExtensionPermission(requestId, extensionId, permission)
        _uiState.update { state ->
            if (state.pendingPermissionRequests.any { it.requestId == requestId }) state
            else state.copy(pendingPermissionRequests = state.pendingPermissionRequests + request)
        }
    }

    /** Resolve a host-validated request only after an explicit user choice. */
    fun respondToPermissionRequest(requestId: String, granted: Boolean) {
        val request = _uiState.value.pendingPermissionRequests
            .firstOrNull { it.requestId == requestId } ?: return
        _uiState.update { state ->
            state.copy(
                pendingPermissionRequests = state.pendingPermissionRequests.filterNot {
                    it.requestId == requestId
                },
            )
        }
        viewModelScope.launch {
            runCatching {
                if (granted) {
                    permissionManager.grantPermission(request.extensionId, request.permission)
                }
                extensionHost.deliverPermissionResult(request.requestId, granted)
            }.onFailure { error ->
                extensionHost.deliverPermissionResult(request.requestId, false)
                recordLocalFailure(
                    request.extensionId,
                    UiStrings.get(S.extvm_permission_request_failed, error.message ?: error::class.simpleName),
                )
            }
        }
    }

    fun openDebug(extensionId: String) {
        _uiState.update { it.copy(debugSheetTarget = extensionId, settingsSheetTarget = null) }
    }

    fun closeDebug() {
        _uiState.update { it.copy(debugSheetTarget = null) }
    }

    fun clearRuntimeLogs(extensionId: String?) {
        extensionHost.clearHostRuntimeLogs(extensionId)
        _uiState.update { state ->
            val logs = if (extensionId == null) emptyList()
            else state.runtime.logs.filterNot { it.extensionId == extensionId }
            state.copy(runtime = state.runtime.copy(logs = logs))
        }
    }

    fun clearPromptDebugSnapshot() {
        extensionHost.clearHostPromptDiagnostics()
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
        _uiState.update { it.copy(ejsTemplateSettings = settings) }
        viewModelScope.launch {
            settingsStore.saveEjsTemplateSettings(settings)
            (promptEngine as? DefaultPromptEngine)?.updateEjsSettings(settings)
            extensionHost.updateCompatModuleSettings(
                ejsSettings = settings,
                tavernHelperSettings = _uiState.value.tavernHelperSettings,
            )
        }
    }

    fun updateTavernHelperSettings(settings: TavernHelperSettings) {
        _uiState.update { it.copy(tavernHelperSettings = settings) }
        viewModelScope.launch {
            settingsStore.saveTavernHelperSettings(settings)
            extensionHost.updateCompatModuleSettings(
                ejsSettings = _uiState.value.ejsTemplateSettings,
                tavernHelperSettings = settings,
            )
        }
    }

    fun resetEjsTemplateSettings() {
        updateEjsTemplateSettings(EjsTemplateSettings.DEFAULT)
    }

    fun resetTavernHelperSettings() {
        updateTavernHelperSettings(TavernHelperSettings.DEFAULT)
    }

    // ── built-in compatibility modules ─────────────────────────────────

    private fun builtInExtensions(): List<ExtensionInfo> = listOf(
        ExtensionInfo(
            id = "tavern-helper-compat",
            name = UiStrings.get(S.extvm_builtin_th_name),
            description = UiStrings.get(S.extvm_builtin_th_desc),
            loaded = true,
            permissions = listOf(
                UiStrings.get(S.extvm_perm_webview),
                UiStrings.get(S.extvm_perm_character_assets),
                UiStrings.get(S.extvm_perm_virtual_api),
            ),
            locked = true,
        ),
        ExtensionInfo(
            id = "character-regex",
            name = UiStrings.get(S.extvm_builtin_regex_name),
            description = UiStrings.get(S.extvm_builtin_regex_desc),
            loaded = true,
            permissions = listOf(
                UiStrings.get(S.extvm_perm_chat_display),
                UiStrings.get(S.extvm_perm_character_assets),
            ),
            locked = true,
        ),
        ExtensionInfo(
            id = "embedded-world-book",
            name = UiStrings.get(S.extvm_builtin_worldbook_name),
            description = UiStrings.get(S.extvm_builtin_worldbook_desc),
            loaded = true,
            permissions = listOf(
                UiStrings.get(S.extvm_perm_prompt),
                UiStrings.get(S.extvm_perm_worldbook),
            ),
            locked = true,
        ),
        ExtensionInfo(
            id = "ejs-template-compat",
            name = UiStrings.get(S.extvm_builtin_ejs_name),
            description = UiStrings.get(S.extvm_builtin_ejs_desc),
            loaded = true,
            permissions = listOf(
                UiStrings.get(S.extvm_perm_prompt),
                UiStrings.get(S.extvm_perm_worldbook),
                UiStrings.get(S.extvm_perm_variables),
            ),
            locked = true,
        ),
    )

    // ── installed extension discovery ──────────────────────────────────

    /**
     * Scan the SillyTavern-compatible `extensions/` directory for
     * subdirectories containing a `manifest.json`.  Each manifest is
     * decoded into an [ExtensionManifest] and its entry script
     * (`script.js` or the `main` field) is read into memory so the host
     * can load it on demand.  Directories starting with `_` are reserved
     * (e.g. `_permissions`) and skipped.
     */
    private fun scanInstalledExtensions(runtime: ExtensionRuntimeOverview): List<ExtensionInfo> {
        val root = dataStore.layout.extensions
        if (!Files.isDirectory(root)) return emptyList()
        val results = mutableListOf<ExtensionInfo>()
        Files.list(root).use { stream ->
            stream.iterator().asSequence()
                .filter { Files.isDirectory(it) }
                .filter { !it.fileName.toString().startsWith("_") }
                .forEach { dir ->
                    val manifestPath = dir.resolve("manifest.json")
                    if (!Files.isRegularFile(manifestPath)) return@forEach
                    val raw = runCatching {
                        Files.readAllBytes(manifestPath).toString(Charsets.UTF_8)
                    }.getOrNull() ?: return@forEach
                    val parsed = runCatching {
                        json.decodeFromString(ExtensionManifest.serializer(), raw)
                    }.getOrNull() ?: return@forEach

                    // Standard SillyTavern manifests have no `permissions`
                    // field, so tellev would refuse every gated bridge API.
                    // Distinguish "key absent" (apply the low-risk ST compat
                    // defaults) from an explicit list — including an explicit
                    // empty array, which stays empty — by inspecting the raw
                    // JSON before decoding defaults away.
                    val declaresPermissions = runCatching {
                        json.parseToJsonElement(raw).jsonObject.containsKey("permissions")
                    }.getOrDefault(false)
                    val normalized = parsed.withCompatDefaultPermissions(declaresPermissions)

                    // For installed extensions, the id is the directory name
                    // (ST manifests don't have an "id" field).
                    val dirName = dir.fileName.toString()
                    val manifest = normalized.copy(id = normalized.id.ifBlank { dirName })

                    // Resolve the entry script: prefer the manifest's "js"
                    // field (e.g. "dist/index.js"), then fall back to common
                    // filenames in the extension root.
                    val scriptFile = manifest.js
                        .takeIf { it.isNotBlank() }
                        ?.let { dir.resolve(it) }
                        ?.takeIf { Files.isRegularFile(it) }
                        ?: manifest.metadata["main"]?.jsonPrimitive?.contentOrNull
                            ?.let { dir.resolve(it) }
                            ?.takeIf { Files.isRegularFile(it) }
                        ?: dir.resolve("dist/index.js").takeIf { Files.isRegularFile(it) }
                        ?: dir.resolve("script.js").takeIf { Files.isRegularFile(it) }
                        ?: dir.resolve("index.js").takeIf { Files.isRegularFile(it) }

                    val script = scriptFile?.let {
                        runCatching { Files.readAllBytes(it).toString(Charsets.UTF_8) }.getOrNull()
                    } ?: ""

                    installedManifests[manifest.id] = manifest
                    installedScripts[manifest.id] = script

                    results.add(
                        ExtensionInfo(
                            id = manifest.id,
                            name = manifest.effectiveName,
                            description = manifest.description,
                            loaded = resolveExtensionLoaded(
                                extensionId = manifest.id,
                                runtime = runtime,
                                hostHasCapability = extensionHost.capabilityToken(manifest.id) != null,
                            ),
                            permissions = manifest.permissions.map { it.name },
                            locked = false,
                            installed = true,
                        ),
                    )
                }
        }
        return results.sortedBy { it.name }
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

    /**
     * Compare the extension's `minimum_client_version` against tellev's
     * SillyTavern-compatible client version (`1.18.0`).  Only numeric
     * `major.minor.patch` components are compared; pre-release suffixes
     * are ignored.  Returns `true` when tellev meets or exceeds [required].
     */
    private fun meetsMinimumClientVersion(required: String): Boolean {
        val tellevParts = intArrayOf(1, 18, 0)
        val reqParts = required.split('.')
            .mapNotNull { it.takeWhile(Char::isDigit).toIntOrNull() }
            .padToSize(3, 0)
        for (i in 0 until minOf(3, reqParts.size)) {
            if (tellevParts[i] < reqParts[i]) return false
            if (tellevParts[i] > reqParts[i]) return true
        }
        return true
    }

    private fun List<Int>.padToSize(size: Int, filler: Int): List<Int> =
        if (this.size >= size) this else this + List(size - this.size) { filler }
}

class ExtensionsViewModelFactory(
    private val dataStore: StDataStore,
    private val extensionHost: ExtensionHost,
    private val permissionManager: ExtensionPermissionManager,
    private val settingsStore: ExtensionSettingsStore,
    private val secretStore: SecretStore,
    private val promptEngine: app.tellev.core.prompt.PromptEngine? = null,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(ExtensionsViewModel::class.java)) {
            return ExtensionsViewModel(dataStore, extensionHost, permissionManager, settingsStore, secretStore, promptEngine) as T
        }
        throw IllegalArgumentException("未知 ViewModel 类型：${modelClass.name}")
    }
}
