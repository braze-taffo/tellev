package app.tellev.feature.extensions

import app.tellev.core.extension.*
import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.storage.StDataStore
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

internal class InstalledExtensions(
    private val dataStore: StDataStore,
    private val extensionHost: ExtensionHost,
    private val permissionManager: ExtensionPermissionManager,
) {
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

    // ── built-in compatibility modules ─────────────────────────────────

    fun builtInExtensions(): List<ExtensionInfo> = listOf(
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
     * (`script.js` or the `main` field) is located so the host
     * can load it on demand.  Directories starting with `_` are reserved
     * (e.g. `_permissions`) and skipped.
     */
    fun installed(runtime: ExtensionRuntimeOverview = ExtensionRuntimeOverview()): List<ExtensionInfo> =
        discover().map { (manifest, _) ->
            ExtensionInfo(
                id = manifest.id,
                name = manifest.effectiveName,
                description = manifest.description,
                loaded = resolveExtensionLoaded(
                    extensionId = manifest.id, runtime = runtime,
                    hostHasCapability = extensionHost.capabilityToken(manifest.id) != null,
                ),
                permissions = manifest.permissions.map { it.name },
                installed = true,
            )
        }.sortedBy { it.name }

    private data class Entry(val manifest: ExtensionManifest, val path: Path?)

    private fun discover(): List<Entry> {
        val root = dataStore.layout.extensions
        if (!Files.isDirectory(root)) return emptyList()
        val results = mutableListOf<Entry>()
        Files.list(root).use { stream ->
            stream.iterator().asSequence()
                .filter { Files.isDirectory(it) && !Files.isSymbolicLink(it) }
                .filter { !it.fileName.toString().startsWith("_") }
                .forEach { dir ->
                    val manifestPath = dir.resolve("manifest.json")
                    if (!Files.isRegularFile(manifestPath) || Files.isSymbolicLink(manifestPath)) return@forEach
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
                    if (manifest.id.isBlank() || manifest.id.any { it.isISOControl() }) return@forEach
                    val scriptFile = sequenceOf(
                        manifest.js, (manifest.metadata["main"] as? JsonPrimitive)?.contentOrNull,
                        "dist/index.js", "script.js", "index.js",
                    ).filterNotNull().filter(String::isNotBlank).mapNotNull { name ->
                        runCatching {
                            val file = dir.resolve(name).normalize()
                            file.takeIf {
                                it.startsWith(dir) && Files.isRegularFile(it) && it.toRealPath().startsWith(dir.toRealPath())
                            }
                        }.getOrNull()
                    }.firstOrNull()
                    results.add(Entry(manifest, scriptFile))
                }
        }
        val reserved = builtInExtensions().map { it.id }.toSet()
        val unique = results.groupingBy { it.manifest.id }.eachCount()
        return results.filter { it.manifest.id !in reserved && unique[it.manifest.id] == 1 }
    }

    // Reload the manifest on every toggle. Do not trust a cached UI listing or script provided by RPC.
    suspend fun setLoaded(id: String, enabled: Boolean): Boolean {
        val (manifest, file) = withContext(Dispatchers.IO) {
            discover().singleOrNull { it.manifest.id == id }
        } ?: error(UiStrings.get(S.extvm_manifest_not_found, id))
        if (!enabled) {
            extensionHost.unload(id)
            return false
        }
        if (extensionHost.capabilityToken(id) != null) return true
        val minClient = manifest.minimumClientVersion
        check(minClient.isBlank() || meetsMinimumClientVersion(minClient)) {
            UiStrings.get(S.extvm_client_version_too_low, id, minClient)
        }
        val script = withContext(Dispatchers.IO) {
            file?.let { Files.readAllBytes(it).toString(Charsets.UTF_8) }.orEmpty()
        }
        permissionManager.grantAll(id, manifest.permissions.filter { it in safeInstallPermissions })
        return extensionHost.load(manifest, script).loaded
    }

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
