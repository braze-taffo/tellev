package app.tellev.core.extension

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject

/**
 * Provides a synchronous snapshot of the current app state so the extension
 * host can answer `SillyTavern.getContext()` calls from JS without crossing
 * back into the UI thread.  Implementations should return a cheaply-built
 * JsonObject; the host caches the last snapshot.
 */
interface ExtensionContextProvider {
    fun snapshot(): JsonObject

    /** Internal projection; explicit getContext() continues to return the full snapshot. */
    fun snapshot(fields: Set<String>): JsonObject = JsonObject(snapshot().filterKeys { it in fields })

    suspend fun setChatMessage(index: Int, field: String, value: String): Boolean = false

    suspend fun setChatMessages(messages: kotlinx.serialization.json.JsonArray, options: JsonObject): Boolean = false

    suspend fun generateText(options: JsonObject): JsonObject? = null

    /** Called on the JavaScript bridge thread; implementations must not wait for the UI thread. */
    fun stopGeneration(generationId: String? = null): Boolean = false

    /** Canonical card/preset variables and current character/chat worldbook bindings. */
    suspend fun compatibilityStorage(operation: String, payload: JsonObject): JsonObject? = null
}

interface ExtensionHost {
    val events: SharedFlow<ExtensionEvent>

    fun setContextProvider(provider: ExtensionContextProvider?) {}

    /**
     * Plug in the live LOCAL-scope variable backend (the current chat's
     * `chat_metadata.variables`).  The host is process-wide while local
     * variables are per-chat, so the UI layer swaps this in/out as the
     * active chat changes — same pattern as [setContextProvider].
     */
    fun setLocalVariableBackend(backend: LocalVariableBackend?) {}

    /**
     * Plug in the live per-message variable backend (`chat[i].variables[swipe_id]`)
     * backing the TavernHelper `message` variable scope. Swapped in/out by the
     * UI layer as the active chat changes — same pattern as
     * [setLocalVariableBackend].
     */
    fun setMessageVariableBackend(backend: MessageVariableBackend?) {}

    suspend fun load(manifest: ExtensionManifest, scriptSource: String): ExtensionHandle
    suspend fun unload(extensionId: String)
    suspend fun emit(event: ExtensionEvent)
    /** Dispatch an event whose arguments can be edited before the request is sent. */
    suspend fun emitMutable(event: ExtensionEvent): JsonObject {
        emit(event)
        return event.payload
    }
    /** Internal durability boundary for host-owned state, separate from public JS contracts. */
    suspend fun flushWrites() {}

    /**
     * Publish a host/UI diagnostic without forwarding its potentially
     * sensitive payload into extension JavaScript runtimes.
     */
    suspend fun reportHostEvent(event: ExtensionEvent) {
        emit(event)
    }

    /** Recent host-only runtime state used when the module screen opens later. */
    fun snapshotHostEvents(): List<ExtensionEvent> = emptyList()

    fun clearHostRuntimeLogs(extensionId: String?) {}

    fun clearHostPromptDiagnostics() {}

    fun registerSlashCommand(extensionId: String, command: SlashCommand)
    suspend fun executeSlashCommand(input: SlashCommandInput): SlashCommandResult

    /**
     * Run raw STScript through the built-in command engine — the same path
     * `TavernHelper.triggerSlash` takes from an extension WebView. Exposed so
     * message-embedded scripts (the front-end cards that drive everything
     * through `triggerSlash`) reach the real engine instead of a
     * special-cased handful of commands.
     */
    suspend fun executeStScript(script: String): SlashCommandResult =
        SlashCommandResult(handled = false)

    fun registerVirtualRoute(extensionId: String, route: VirtualApiRoute)
    suspend fun handleVirtualApi(request: VirtualApiRequest): VirtualApiResponse

    /**
     * Return every registered slash command together with its autocomplete
     * metadata so the UI can render type-ahead suggestions.
     */
    fun listSlashCommandAutocompletions(): List<SlashCommandAutocomplete>

    /**
     * Return the unique capability token that was assigned to [extensionId]
     * when it was loaded.  Returns `null` if the extension is not loaded.
     */
    fun capabilityToken(extensionId: String): String?

    /**
     * Deliver the result of an asynchronous permission request that was
     * initiated by an extension through the bridge.  The UI layer calls
     * this after the user has approved or denied the permission in a
     * permission prompt.  The host forwards the result back into the
     * extension's WebView so the pending Promise can resolve.
     */
    fun deliverPermissionResult(requestId: String, granted: Boolean)

    /**
     * Return a snapshot of every loaded extension's settings, keyed by
     * extension id, so the host can populate `getContext().extension_settings`
     * for ST-compatible extension code that reads `extension_settings[extId]`.
     */
    fun snapshotExtensionSettings(): JsonObject = buildJsonObject { }

    /**
     * Collect every extension-injected prompt currently registered through
     * the ST-compatible `injectPrompts` API. The returned object is keyed by
     * a composite `"<extensionId>/<promptId>"` so that prompts from different
     * extensions never collide. Each entry carries `value`, `position`,
     * `depth`, `role`, `extensionId`, and `promptId` fields. The result is
     * meant to be placed under `metadata["injectedPrompts"]` so the prompt
     * engine can splice the entries into the outgoing prompt.
     */
    fun collectInjectedPrompts(): JsonObject = buildJsonObject { }

    /**
     * Push updated compat-module settings (EJS template + TavernHelper) to
     * every loaded extension WebView so the change takes effect without
     * requiring an extension reload.  The caller is responsible for
     * persisting the settings through [ExtensionSettingsStore] first.
     */
    fun updateCompatModuleSettings(
        ejsSettings: EjsTemplateSettings,
        tavernHelperSettings: TavernHelperSettings,
    ) {}
}

// ── Manifest & permissions ─────────────────────────────────────────────

@Serializable
data class ExtensionManifest(
    // ── SillyTavern-compatible manifest fields ──────────────────────────
    @SerialName("display_name")
    val displayName: String = "",
    @SerialName("loading_order")
    val loadingOrder: Int = 0,
    val requires: List<String> = emptyList(),
    val optional: List<String> = emptyList(),
    /** Relative path to the entry JS file (e.g. "dist/index.js"). */
    val js: String = "",
    /** Relative path to the CSS file (e.g. "dist/index.css"). */
    val css: String = "",
    val author: String? = null,
    val version: String = "",
    @SerialName("homePage")
    val homePage: String = "",
    @SerialName("auto_update")
    val autoUpdate: Boolean = true,
    @SerialName("minimum_client_version")
    val minimumClientVersion: String = "",
    val i18n: Map<String, String> = emptyMap(),

    // ── tellev-specific fields (not in standard ST manifests) ───────────
    /** Unique identifier; for installed extensions, derived from the directory name. */
    val id: String = "",
    /** Human-readable name; falls back to [displayName] then [id] via [effectiveName]. */
    val name: String = "",
    val description: String = "",
    val permissions: Set<ExtensionPermission> = emptySet(),
    val metadata: JsonObject = buildJsonObject { },
    @kotlinx.serialization.Transient
    val allowsRuntimePermissionPrompt: Boolean = false,
    /** Set by the card loader only. Installed manifests cannot opt into another runtime. */
    @kotlinx.serialization.Transient
    val characterScript: Boolean = false,
) {
    /** Resolve the display name: explicit name → ST display_name → id. */
    val effectiveName: String
        get() = name.ifBlank { displayName }.ifBlank { id }
}

@Serializable
enum class ExtensionPermission {
    Network,
    Storage,
    Secrets,
    UiPanel,
    ProviderRequest,
    Clipboard,
}

/**
 * Low-risk permissions granted to SillyTavern-compatible extensions whose
 * manifest does not declare a tellev `permissions` field.
 *
 * Standard ST extension manifests never contain `permissions`; without this
 * fallback every Storage / UiPanel / Clipboard-gated bridge API would be
 * permanently unavailable for them — most visibly
 * `SillyTavern.getContext()` (which returns `{}` without Storage) and the
 * `/api` bridge (which answers 403) — and the missing declaration could not
 * even be corrected through `requestPermissionAsync`.
 *
 * Only these three low-risk permissions are implied.  `Secrets`,
 * `ProviderRequest` and `Network` are deliberately excluded: they gate API
 * keys, paid provider calls and arbitrary outbound traffic, so they remain
 * available to ST manifests only through the explicit
 * `permission_requested` → UI prompt → `deliverPermissionResult` flow.
 */
val ST_COMPAT_DEFAULT_PERMISSIONS: Set<ExtensionPermission> = setOf(
    ExtensionPermission.Storage,
    ExtensionPermission.UiPanel,
    ExtensionPermission.Clipboard,
)

/**
 * Apply [ST_COMPAT_DEFAULT_PERMISSIONS] to a manifest that did not explicitly
 * declare a `permissions` key.
 *
 * [declaresPermissions] must reflect whether the *raw* manifest JSON contained
 * the `permissions` key: an explicit empty array is an opt-out and stays
 * empty, and an explicit list is always preserved as-is.
 */
fun ExtensionManifest.withCompatDefaultPermissions(declaresPermissions: Boolean): ExtensionManifest =
    if (declaresPermissions) this else copy(
        permissions = ST_COMPAT_DEFAULT_PERMISSIONS,
        allowsRuntimePermissionPrompt = true,
    )

// ── Handle & capabilities ──────────────────────────────────────────────

@Serializable
data class ExtensionHandle(
    val id: String,
    val name: String,
    val loaded: Boolean,
    val version: String = "",
    val capabilities: Set<ExtensionCapability> = emptySet(),
    val capabilityToken: String = "",
    val scriptFailures: List<String> = emptyList(),
)

/**
 * Fine-grained capability flags that can be granted on top of the coarse
 * [ExtensionPermission] set.  Tokens are checked by the
 * [VirtualApiRouter] and the settings bridge before servicing a request.
 */
@Serializable
enum class ExtensionCapability {
    /** Can read character / chat / world data through the virtual API. */
    ReadData,
    /** Can write characters / chats / worlds through the virtual API. */
    WriteData,
    /** Can invoke provider status / model listing endpoints. */
    QueryProviders,
    /** Can read or mutate secrets after explicit user approval. */
    ManageSecrets,
    /** Can read and write its own settings blob. */
    OwnSettings,
    /** Can register slash commands that appear in the command palette. */
    SlashCommands,
    /** Can subscribe to and emit events on the shared bus. */
    EventBus,
}

// ── Events ─────────────────────────────────────────────────────────────

@Serializable
data class ExtensionEvent(
    val name: String,
    val extensionId: String? = null,
    val payload: JsonObject = buildJsonObject { },
)

internal open class ScriptLoadFailed(message: String) : IllegalStateException(message)

internal class ScriptModulesFailed(message: String) : ScriptLoadFailed(message)

// ── Slash commands ─────────────────────────────────────────────────────

@Serializable
data class SlashCommand(
    val name: String,
    val description: String,
    val argumentSchema: JsonObject = buildJsonObject { },
    val extensionId: String = "",
)

@Serializable
data class SlashCommandInput(
    val commandName: String,
    val rawInput: String,
    val args: JsonObject = buildJsonObject { },
)

@Serializable
data class SlashCommandResult(
    val handled: Boolean,
    val output: String = "",
    val metadata: JsonObject = buildJsonObject { },
)

/**
 * Autocomplete metadata for a registered slash command, surfaced to the
 * UI so it can render type-ahead suggestions without inspecting the raw
 * argument schema.
 */
@Serializable
data class SlashCommandAutocomplete(
    val commandName: String,
    val description: String,
    val extensionId: String,
    val argHints: List<ArgHint> = emptyList(),
) {
    @Serializable
    data class ArgHint(
        val name: String,
        val description: String = "",
        val required: Boolean = false,
        val suggestions: List<String> = emptyList(),
    )
}

// ── Virtual API ────────────────────────────────────────────────────────

@Serializable
data class VirtualApiRoute(
    val method: String,
    val path: String,
)

@Serializable
data class VirtualApiRequest(
    val method: String,
    val path: String,
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
)

@Serializable
data class VirtualApiResponse(
    val status: Int,
    val headers: Map<String, String> = emptyMap(),
    val body: String = "",
)
