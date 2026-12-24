package app.tellev.core.extension

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import app.tellev.core.extension.host.ExtensionDiagnostics
import app.tellev.core.extension.host.ExtensionPromptStore
import app.tellev.core.extension.host.ExtensionRequestManager
import app.tellev.core.extension.host.ExtensionScriptTemplate
import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.prompt.DefaultMacroEngine
import app.tellev.core.prompt.MacroContext
import app.tellev.core.prompt.MacroEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Semaphore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Full-featured [ExtensionHost] backed by an Android [WebView] per
 * extension.  Each extension runs inside its own sandboxed WebView with
 * JavaScript enabled and a `tellevNative` bridge object that exposes the
 * platform capabilities.
 *
 * In addition to the tellev-native `window.Tellev` API, the WebView is
 * seeded with a SillyTavern / 酒馆助手 compatibility shim that exposes
 * the globals real SillyTavern frontend extensions and JS-Slash-Runner
 * scripts depend on: `SillyTavern`, `getContext`, `eventSource`,
 * `event_types`, `TavernHelper`, `executeSlashCommandsWithOptions`,
 * `executeSlashCommands`, and a `fetch` override that routes same-origin
 * `/api/` requests through the native virtual API.
 */
@SuppressLint("SetJavaScriptEnabled")
class WebViewJsExtensionHost(
    private val context: Context,
    private val scope: CoroutineScope,
    private val apiRouter: VirtualApiRouter,
    private val settingsStore: ExtensionSettingsStore,
    private val permissionManager: ExtensionPermissionManager,
    private val macroEngine: MacroEngine? = null,
    private val variableStore: VariableStore? = null,
    contextProvider: ExtensionContextProvider? = null,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
    private val commandTimeoutMs: Long = 10_000L,
    private val apiCallTimeoutMs: Long = 30_000L,
    private val scriptReadyTimeoutMs: Long = ExtensionScriptTemplate.DEFAULT_SCRIPT_READY_TIMEOUT_MS,
) : ExtensionHost {

    // ── state ──────────────────────────────────────────────────────────

    private val mutableEvents = MutableSharedFlow<ExtensionEvent>(extraBufferCapacity = 128)
    override val events: SharedFlow<ExtensionEvent> = mutableEvents

    private val webViews = ConcurrentHashMap<String, WebView>()
    // The graph installs the plugin policy before the first load. Standalone hosts keep their original behavior.
    internal var allowRuntime: (String) -> Boolean = { true }
    internal var allowNativeMvu: () -> Boolean = { true }
    internal var allowNativeEjs: () -> Boolean = { true }
    internal var routeScript: suspend (String) -> SlashCommandResult = ::executeStScript
    private fun effectiveEjs(settings: EjsTemplateSettings) =
        if (allowNativeEjs()) settings else settings.copy(enabled = false)

    @Volatile private var latestCompatUpdate: String? = null

    /** The loaded runtime is also the character card's interactive surface. Call on the UI thread. */
    fun webViewForUi(extensionId: String): WebView? = webViews[extensionId]?.takeIf { allowRuntime(extensionId) }

    private fun destroyRuntimeWebView(view: WebView) {
        (view.parent as? ViewGroup)?.removeView(view)
        view.stopLoading()
        view.destroy()
    }
    private val capabilityTokens = ConcurrentHashMap<String, String>()
    private val declaredPermissions = ConcurrentHashMap<String, Set<ExtensionPermission>>()
    private val promptablePermissions = ConcurrentHashMap<String, Set<ExtensionPermission>>()
    private val slashCommands = ConcurrentHashMap<String, RegisteredCommand>()
    private val virtualRoutes = ConcurrentHashMap<String, RegisteredRoute>()

    private val requests = ExtensionRequestManager()
    private val diagnostics = ExtensionDiagnostics()
    private val promptStore = ExtensionPromptStore()

    private val settingsCache = ConcurrentHashMap<String, String>()
    private val settingsWriteLock = Any()
    private val settingsWrites = mutableMapOf<String, CompletableDeferred<Unit>>()
    private val settingsFailures = mutableMapOf<String, Throwable>()

    init {
        // Wire the variable store into the macro engine so {{getvar::}} and
        // friends resolve through the same per-scope store as slash commands.
        (macroEngine as? DefaultMacroEngine)?.variableStore = variableStore
    }

    /** Built-in STScript command engine; handles /echo, /setvar, /getvar, etc. */
    private val slashCommandEngine = SlashCommandEngine(
        variableStore = variableStore,
        dispatchExtension = ::dispatchScriptCommand,
        eventEmitter = { name, args ->
            scope.launch {
                mutableEvents.emit(
                    ExtensionEvent(
                        name = name,
                        payload = buildJsonObject {
                            putJsonArray("args") {
                                args.forEach { add(JsonPrimitive(it)) }
                            }
                        },
                    ),
                )
            }
        },
        // ST substitutes macros into every slash-command argument right before
        // execution (SlashCommandClosure.js:544,582). The variable store is
        // already wired into macroEngine above, so {{getvar::}}, {{char}},
        // {{user}} and friends resolve through the same state the prompt
        // builder sees.
        macroExpander = macroEngine?.let { engine ->
            { text: String ->
                runCatching { engine.expand(text, slashMacroContext()) }.getOrDefault(text)
            }
        },
        onUnimplementedCommand = { name ->
            scope.launch {
                mutableEvents.emit(
                    ExtensionEvent(
                        name = "extension_log",
                        payload = buildJsonObject {
                            put("level", "warn")
                            put(
                                "message",
                                "/$name 在 tellev 中没有实际实现：命令返回空结果，脚本会继续执行。",
                            )
                        },
                    ),
                )
            }
        },
    )

    /**
     * Macro context for slash-command arguments, built from the live
     * `getContext()` snapshot. Kept deliberately small — the prompt builder
     * owns the full context; this only needs the identity/chat macros that
     * scripts actually use in command arguments.
     */
    private fun slashMacroContext(): MacroContext {
        val snapshot = runCatching { _contextProvider?.snapshot(setOf(
            "chat", "name1", "name2", "character", "lastMessageId", "maxContext",
        )) }.getOrNull()
            ?: return MacroContext()
        fun str(key: String): String =
            (snapshot[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val chat = snapshot["chat"] as? JsonArray
        fun messageText(predicate: (JsonObject) -> Boolean): String =
            chat?.asReversed()
                ?.filterIsInstance<JsonObject>()
                ?.firstOrNull(predicate)
                ?.get("mes")
                ?.let { (it as? JsonPrimitive)?.contentOrNull }
                .orEmpty()
        val character = snapshot["character"] as? JsonObject
        fun charField(key: String): String =
            (character?.get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
        return MacroContext(
            characterName = str("name2"),
            userName = str("name1"),
            characterDescription = charField("description"),
            characterPersonality = charField("personality"),
            characterScenario = charField("scenario"),
            lastMessage = messageText { true },
            lastUserMessage = messageText { (it["is_user"] as? JsonPrimitive)?.content == "true" },
            lastCharMessage = messageText { (it["is_user"] as? JsonPrimitive)?.content != "true" },
            lastMessageId = (snapshot["lastMessageId"] as? JsonPrimitive)?.content.orEmpty(),
            maxContextTokens = (snapshot["maxContext"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0,
        )
    }

    /** Mutable so the UI layer can plug in a live context snapshot. */
    @Volatile
    private var _contextProvider: ExtensionContextProvider? = contextProvider

    /** Update the context provider used to answer getContext() from JS. */
    override fun setContextProvider(provider: ExtensionContextProvider?) {
        _contextProvider = provider
    }

    /** Update the LOCAL-scope variable backend (current chat's variables). */
    override fun setLocalVariableBackend(backend: LocalVariableBackend?) {
        variableStore?.setLocalBackend(backend)
    }

    /** Per-message variable backend (chat[i].variables[swipe_id]) for the
     * TavernHelper `message` scope; plugged in by the chat UI layer. */
    @Volatile
    private var messageVariableBackend: MessageVariableBackend? = null

    /** Update the per-message variable backend (active chat's messages). */
    override fun setMessageVariableBackend(backend: MessageVariableBackend?) {
        messageVariableBackend = backend
    }

    // ── ExtensionHost implementation ───────────────────────────────────

    override suspend fun load(
        manifest: ExtensionManifest,
        scriptSource: String,
    ): ExtensionHandle {
        val readySignal = CompletableDeferred<Unit>()
        val scriptFailures = java.util.concurrent.ConcurrentLinkedQueue<String>()
        var initialUpdate: String? = null
        val token = UUID.randomUUID().toString()
        var loaded = false
        try {
            val handle =
                withContext(Dispatchers.Main) {
                    webViews.remove(manifest.id)?.let(::destroyRuntimeWebView)
                    capabilityTokens.remove(manifest.id)
                    slashCommands.entries.removeIf { it.value.extensionId == manifest.id }
                    requests.cancelPendingForExtension(manifest.id)

                    capabilityTokens[manifest.id] = token
                    declaredPermissions[manifest.id] = manifest.permissions
                    promptablePermissions[manifest.id] =
                        if (manifest.allowsRuntimePermissionPrompt) ExtensionPermission.entries.toSet() else emptySet()
                    requests.pendingLoads[manifest.id] = readySignal

                    val settingsJson = settingsStore.getSettings(manifest.id)
                    settingsCache[manifest.id] = json.encodeToString(JsonObject.serializer(), settingsJson)

                    initialUpdate = latestCompatUpdate
                    val initial = settingsStore.compat.snapshot()
                    val ejsSettingsStr = json.encodeToString(EjsTemplateSettings.serializer(), effectiveEjs(initial.ejs))
                    val tavernHelperSettingsStr = json.encodeToString(TavernHelperSettings.serializer(), initial.helper)

                    val webView = WebView(context.applicationContext).apply {
                        setBackgroundColor(Color.TRANSPARENT)
                        settings.javaScriptEnabled = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.allowFileAccessFromFileURLs = false
                        settings.allowUniversalAccessFromFileURLs = false
                        // Character modules use localStorage at module evaluation time.
                        // Each extension has a distinct HTTPS origin (see extensionBaseUrl).
                        settings.domStorageEnabled = true
                        settings.databaseEnabled = false
                        settings.javaScriptCanOpenWindowsAutomatically = false
                        settings.setSupportMultipleWindows(false)

                        webViewClient = object : WebViewClient() {
                            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                                CompatAssets.intercept(context, request.url.toString(), allowNativeMvu())

                            override fun shouldOverrideUrlLoading(
                                view: WebView,
                                request: WebResourceRequest,
                            ): Boolean {
                                val blocked = if (request.isForMainFrame) {
                                    !isAllowedExtensionNavigation(manifest.id, request.url.toString())
                                } else {
                                    !isAllowedExtensionFrameNavigation(manifest.id, request.url.toString())
                                }
                                if (blocked) reportExtensionLog(
                                    manifest.id,
                                    "warning",
                                    "Blocked module navigation to ${request.url}",
                                )
                                return blocked
                            }

                            @Suppress("DEPRECATION")
                            override fun shouldOverrideUrlLoading(view: WebView, url: String?): Boolean {
                                val target = url ?: return true
                                val blocked = !isAllowedExtensionNavigation(manifest.id, target)
                                if (blocked) reportExtensionLog(
                                    manifest.id,
                                    "warning",
                                    "Blocked module navigation to $target",
                                )
                                return blocked
                            }
                        }
                        webChromeClient = object : WebChromeClient() {
                            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                                val level = if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) "error" else "debug"
                                reportExtensionLog(manifest.id, level, "${message.message()} (${message.sourceId()}:${message.lineNumber()})")
                                return true
                            }
                        }

                        addJavascriptInterface(Bridge(manifest.id, token, scriptFailures), "tellevNative")

                        loadDataWithBaseURL(
                            extensionBaseUrl(manifest.id),
                            ExtensionScriptTemplate.buildExtensionHtml(
                                context = context,
                                extensionId = manifest.id,
                                token = token,
                                scriptSource = scriptSource,
                                ejsSettingsJson = ejsSettingsStr,
                                tavernHelperSettingsJson = tavernHelperSettingsStr,
                            ),
                            "text/html",
                            "UTF-8",
                            null,
                        )
                    }

                    webViews[manifest.id] = webView

                    ExtensionHandle(
                        id = manifest.id,
                        name = manifest.effectiveName,
                        loaded = true,
                        version = manifest.version,
                        capabilities = ExtensionScriptTemplate.defaultCapabilities(manifest),
                        capabilityToken = token,
                    )
                }

            // Character cards may load several CDN modules in order. Keep the
            // ordinary extension deadline while allowing that larger bootstrap.
            val loadTimeoutMs = if (manifest.version == "character-card") {
                maxOf(scriptReadyTimeoutMs, CHARACTER_SCRIPT_READY_TIMEOUT_MS)
            } else scriptReadyTimeoutMs
            val becameReady = withTimeoutOrNull(loadTimeoutMs) {
                readySignal.await()
                true
            } ?: false
            requests.pendingLoads.remove(manifest.id, readySignal)
            val scriptFailure = requests.pendingLoadFailures.remove(manifest.id)
            if (!becameReady || scriptFailure != null) {
                val message = scriptFailure ?: UiStrings.get(S.webviewhost_error_module_not_ready, loadTimeoutMs)
                publishLocalEvent(
                    ExtensionEvent(
                        name = "extension_load_failed",
                        extensionId = manifest.id,
                        payload = buildJsonObject { put("message", message) },
                    ),
                )
                if (scriptFailure != null && scriptFailures.isNotEmpty()) {
                    throw ScriptModulesFailed(scriptFailures.joinToString("\n", limit = 3))
                }
                throw ScriptLoadFailed(message)
            }
            // A save can race page bootstrap, before the JS closure has been installed.
            withContext(Dispatchers.Main) {
                val latest = latestCompatUpdate
                if (latest != null && latest !== initialUpdate && capabilityTokens[manifest.id] == token) {
                    webViews[manifest.id]?.let { applyCompatUpdate(it, latest) }
                }
            }
            emit(ExtensionEvent(name = "extension_loaded", extensionId = manifest.id))
            loaded = true
            return handle.copy(scriptFailures = scriptFailures.toList())
        } finally {
            if (!loaded) withContext(NonCancellable + Dispatchers.Main) {
                // Cancellation while awaiting ready must retire the old WebView too.
                // A superseded load must never destroy a newer runtime with the same id.
                if (capabilityTokens.remove(manifest.id, token)) {
                    webViews.remove(manifest.id)?.let(::destroyRuntimeWebView)
                    declaredPermissions.remove(manifest.id)
                    promptablePermissions.remove(manifest.id)
                    settingsCache.remove(manifest.id)
                    slashCommands.entries.removeIf { it.value.extensionId == manifest.id }
                    virtualRoutes.entries.removeIf { it.value.extensionId == manifest.id }
                    requests.cancelPendingForExtension(manifest.id)
                    promptStore.clearExtension(manifest.id)
                }
            }
        }
    }

    override suspend fun unload(extensionId: String) = retireRuntime(extensionId, clearGrants = true)

    /** A compatibility plugin switch must not reset an extension's separate permission decisions. */
    internal suspend fun retireRuntime(extensionId: String, clearGrants: Boolean) {
        withContext(Dispatchers.Main) {
            // Revoke and clear on the same dispatcher that installs runtimes;
            // resuming off-main here used to let an old unload clear a new load.
            capabilityTokens.remove(extensionId)
            declaredPermissions.remove(extensionId)
            promptablePermissions.remove(extensionId)
            settingsCache.remove(extensionId)
            slashCommands.entries.removeIf { it.value.extensionId == extensionId }
            virtualRoutes.entries.removeIf { it.value.extensionId == extensionId }
            requests.cancelPendingForExtension(extensionId)
            promptStore.clearExtension(extensionId)
            if (clearGrants) permissionManager.clearExtension(extensionId)
            webViews.remove(extensionId)?.let(::destroyRuntimeWebView)
        }
        emit(ExtensionEvent(name = "extension_unloaded", extensionId = extensionId))
    }

    override suspend fun emit(event: ExtensionEvent) {
        publishExtensionEvent(event, excludeExtensionId = null)
    }

    override suspend fun flushWrites() {
        variableStore?.flushWrites()
        val accepted = synchronized(settingsWriteLock) { settingsWrites.values.toList() }
        accepted.forEach { it.await() }
    }

    /** Replay bootstrap events only to the resumed card, never to unaffected extensions. */
    internal suspend fun emitToRuntime(id: String, event: ExtensionEvent) {
        val payload = json.encodeToString(JsonObject.serializer(), event.payload)
        evaluateRuntime(id, "window.__tellevDispatch(" + JsonPrimitive(event.name) + "," + JsonPrimitive(payload) + ")")
    }

    private suspend fun publishExtensionEvent(
        event: ExtensionEvent,
        excludeExtensionId: String?,
    ) {
        publishLocalEvent(event)
        val payload = json.encodeToString(JsonObject.serializer(), event.payload)
        dispatchExtensionEventToRuntimes(
            extensionIds = webViews.keys.filter(allowRuntime),
            excludeExtensionId = excludeExtensionId,
            dispatch = { id ->
                evaluateRuntime(id, "window.__tellevDispatch(" + JsonPrimitive(event.name) + "," + JsonPrimitive(payload) + ")")
            },
            onFailure = { id, failure ->
                android.util.Log.w("tellev-ext", "Event dispatch to $id failed: ${failure.message}")
            },
        )
    }

    override suspend fun emitMutable(event: ExtensionEvent): JsonObject {
        publishLocalEvent(event)
        var payload = event.payload
        dispatchExtensionEventToRuntimes(
            extensionIds = webViews.keys.filter(allowRuntime),
            excludeExtensionId = null,
            dispatch = { id ->
                val result = evaluateRuntime(id, "window.__tellevDispatch(" + JsonPrimitive(event.name) +
                    "," + JsonPrimitive(payload.toString()) + ")")
                val updated = json.parseToJsonElement(result) as? JsonObject
                    ?: error("Mutable event returned no payload: ${event.name}")
                require(updated["args"] is JsonArray) { "Mutable event lost its arguments: ${event.name}" }
                payload = updated
            },
            onFailure = { id, failure ->
                android.util.Log.w("tellev-ext", "Mutable event dispatch to $id failed: ${failure.message}")
            },
        )
        return payload
    }

    suspend fun evaluateRuntime(extensionId: String, expression: String): String {
        val id = UUID.randomUUID().toString()
        val result = CompletableDeferred<String>()
        requests.pendingEvaluations[id] = result
        requests.pendingEvaluationOwners[id] = extensionId
        try {
            withContext(Dispatchers.Main) {
                val view = webViewForUi(extensionId) ?: error("Runtime unloaded: $extensionId")
                view.evaluateJavascript("Promise.resolve().then(()=>($expression)).then(" +
                    "v=>tellevNative.evaluationDone('$id',true,JSON.stringify(v??null))," +
                    "e=>tellevNative.evaluationDone('$id',false,String(e.stack||e)))", null)
            }
            return withTimeoutOrNull(apiCallTimeoutMs) { result.await() }
                ?: error("Runtime operation timed out: $extensionId")
        } finally {
            requests.pendingEvaluations.remove(id)
            requests.pendingEvaluationOwners.remove(id)
        }
    }

    override suspend fun reportHostEvent(event: ExtensionEvent) {
        publishLocalEvent(event)
    }

    override fun snapshotHostEvents(): List<ExtensionEvent> =
        diagnostics.snapshotHostEvents(requests.pendingPermissionEvents.values)

    override fun clearHostRuntimeLogs(extensionId: String?) {
        diagnostics.clearHostRuntimeLogs(extensionId)
    }

    override fun clearHostPromptDiagnostics() {
        diagnostics.clearHostPromptDiagnostics()
    }

    private suspend fun publishLocalEvent(event: ExtensionEvent) {
        diagnostics.rememberHostEvent(event)
        mutableEvents.emit(event)
    }

    override fun registerSlashCommand(extensionId: String, command: SlashCommand) {
        slashCommands[command.name] = RegisteredCommand(
            extensionId = extensionId,
            command = command.copy(extensionId = extensionId),
        )
    }

    private suspend fun dispatchScriptCommand(
        cmd: SlashCommandEngine.Command,
        pipe: String,
    ): SlashCommandEngine.Result? {
        val registered = slashCommands[cmd.name] ?: return null
        if (cmd.closureArgs().isNotEmpty()) {
            return SlashCommandEngine.Result.error("Passing an executable closure to /${cmd.name} is unsupported")
        }
        val args = buildJsonObject {
            put("named", buildJsonObject { cmd.namedArgs.forEach { (key, value) -> put(key, value) } })
            putJsonArray("unnamed") { cmd.textArgs().forEach { add(JsonPrimitive(it)) } }
            put("pipe", pipe)
        }
        val result = invokeCommand(registered, SlashCommandInput(cmd.name, cmd.rawInput, args))
        val detail = result.metadata["error"]?.jsonPrimitive?.contentOrNull
            ?: result.metadata["errorMessage"]?.jsonPrimitive?.contentOrNull
        return when {
            result.metadata["timeout"]?.jsonPrimitive?.content == "true" ->
                SlashCommandEngine.Result.error("/${cmd.name} timed out")
            !result.handled || detail != null || result.metadata["isError"]?.jsonPrimitive?.content == "true" ->
                SlashCommandEngine.Result.error(detail ?: result.output.ifBlank { "/${cmd.name} failed" })
            result.metadata["isAborted"]?.jsonPrimitive?.content == "true" -> SlashCommandEngine.Result.abort()
            else -> SlashCommandEngine.Result.ok(result.output)
        }
    }

    override suspend fun executeStScript(script: String): SlashCommandResult {
        val result = try {
            slashCommandEngine.executeAsync(script)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            SlashCommandEngine.Result.error(error.message ?: "execution error")
        }
        return SlashCommandResult(
            handled = result.handled && !result.isError,
            output = result.output,
            metadata = buildJsonObject {
                put("isError", result.isError)
                put("isAborted", result.isAborted)
                if (result.errorMessage.isNotEmpty()) put("errorMessage", result.errorMessage)
            },
        )
    }

    override suspend fun executeSlashCommand(input: SlashCommandInput): SlashCommandResult {
        val registered = slashCommands[input.commandName]
            ?: return SlashCommandResult(handled = false, output = "Unknown command: " + input.commandName)

        return invokeCommand(registered, input)
    }

    private suspend fun invokeCommand(registered: RegisteredCommand, input: SlashCommandInput): SlashCommandResult {
        val requestId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<SlashCommandResult>()
        try {
            withContext(Dispatchers.Main) {
                val webView = webViewForUi(registered.extensionId)
                if (webView == null || slashCommands[input.commandName] !== registered) {
                    deferred.complete(SlashCommandResult(false, "Command owner no longer active"))
                    return@withContext
                }
                requests.pendingCommands[requestId] = deferred
                requests.pendingCommandOwners[requestId] = registered.extensionId
                val args = listOf(requestId, input.commandName, input.rawInput, input.args.toString())
                    .joinToString(",") { "'${ExtensionScriptTemplate.jsEscape(it)}'" }
                webView.evaluateJavascript("window.Tellev.onCommandExecute($args);", null)
            }
            // A ready handler can await its own command. Event dispatch in turn
            // waits for ready, so never hold up the command result on this event.
            scope.launch {
                if (slashCommands[input.commandName] !== registered) return@launch
                emit(ExtensionEvent(
                    name = "slash_command",
                    extensionId = registered.extensionId,
                    payload = buildJsonObject {
                        put("command", input.commandName)
                        put("rawInput", input.rawInput)
                    },
                ))
            }
            return withTimeoutOrNull(commandTimeoutMs) { deferred.await() }
                ?: SlashCommandResult(false, "", buildJsonObject { put("timeout", true) })
        } catch (cancelled: CancellationException) {
            currentCoroutineContext().ensureActive()
            return SlashCommandResult(false, "Command owner unloaded")
        } finally {
            requests.pendingCommands.remove(requestId)
            requests.pendingCommandOwners.remove(requestId)
            deferred.cancel()
        }
    }

    override fun registerVirtualRoute(extensionId: String, route: VirtualApiRoute) {
        val key = route.method.uppercase() + " " + route.path
        virtualRoutes[key] = RegisteredRoute(extensionId, route)
    }

    override suspend fun handleVirtualApi(request: VirtualApiRequest): VirtualApiResponse {
        val routeKey = request.method.uppercase() + " " + request.path
        val registered = virtualRoutes[routeKey]
        if (registered != null) {
            val requestId = UUID.randomUUID().toString()
            val deferred = CompletableDeferred<VirtualApiResponse>()
            requests.pendingVirtualApi[requestId] = deferred
            requests.pendingVirtualApiOwners[requestId] = registered.extensionId

            withContext(Dispatchers.Main) {
                val webView = webViewForUi(registered.extensionId)
                if (webView != null) {
                    val body = request.body ?: ""
                    val js = "if(window.Tellev&&window.Tellev.onVirtualApiRequest){" +
                        "window.Tellev.onVirtualApiRequest(" +
                        "'" + ExtensionScriptTemplate.jsEscape(requestId) + "'," +
                        "'" + ExtensionScriptTemplate.jsEscape(request.method) + "'," +
                        "'" + ExtensionScriptTemplate.jsEscape(request.path) + "'," +
                        "'" + ExtensionScriptTemplate.jsEscape(body) + "'" +
                        ");}"
                    webView.evaluateJavascript(js, null)
                } else {
                    deferred.complete(VirtualApiResponse(status = 503, body = "{\"error\":\"Extension not loaded\"}"))
                }
            }

            val result = try {
                withTimeoutOrNull(apiCallTimeoutMs) { deferred.await() }
            } finally {
                requests.pendingVirtualApi.remove(requestId)
                requests.pendingVirtualApiOwners.remove(requestId)
                deferred.cancel()
            }
            return result ?: VirtualApiResponse(
                status = 504,
                body = "{\"error\":\"Extension route timed out\"}",
            )
        }

        return apiRouter.route(request)
    }

    override fun listSlashCommandAutocompletions(): List<SlashCommandAutocomplete> =
        slashCommands.values.filter { allowRuntime(it.extensionId) }.map { registered ->
            SlashCommandAutocomplete(
                commandName = registered.command.name,
                description = registered.command.description,
                extensionId = registered.extensionId,
                argHints = ExtensionScriptTemplate.parseArgHints(registered.command.argumentSchema),
            )
        }

    override fun capabilityToken(extensionId: String): String? = capabilityTokens[extensionId]?.takeIf { allowRuntime(extensionId) }

    override fun deliverPermissionResult(requestId: String, granted: Boolean) {
        requests.pendingPermissions.remove(requestId)
        requests.pendingPermissionEvents.remove(requestId)
        val owner = requests.pendingPermissionOwners.remove(requestId)
        scope.launch(Dispatchers.Main) {
            val webView = owner?.let(::webViewForUi)
            if (webView != null) {
                val js = "if(window.Tellev&&window.Tellev.onPermissionResult){" +
                    "window.Tellev.onPermissionResult('" + ExtensionScriptTemplate.jsEscape(requestId) + "'," + granted + ");}"
                runCatching { webView.evaluateJavascript(js, null) }
            }
        }
        scope.launch {
            mutableEvents.emit(
                ExtensionEvent(
                    name = "permission_resolved",
                    extensionId = owner,
                    payload = buildJsonObject {
                        put("requestId", requestId)
                        put("granted", granted)
                    },
                ),
            )
        }
    }

    override fun snapshotExtensionSettings(): JsonObject = buildJsonObject {
        for ((id, raw) in settingsCache) {
            if (!allowRuntime(id)) continue
            val parsed = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: buildJsonObject { }
            put(id, parsed)
        }
    }

    override fun collectInjectedPrompts(): JsonObject = JsonObject(
        promptStore.collectInjectedPrompts().filterKeys { allowRuntime(it.substringBefore('/')) },
    )

    override fun updateCompatModuleSettings(
        ejsSettings: EjsTemplateSettings,
        tavernHelperSettings: TavernHelperSettings,
    ) {
        val ejsJson = json.encodeToString(EjsTemplateSettings.serializer(), effectiveEjs(ejsSettings))
        val thJson = json.encodeToString(TavernHelperSettings.serializer(), tavernHelperSettings)
        val js = "window.__tellevApplyCompatSettings?.($ejsJson,$thJson)"
        latestCompatUpdate = js
        scope.launch(Dispatchers.Main) {
            if (latestCompatUpdate !== js) return@launch
            for ((id, view) in webViews) {
                if (allowRuntime(id) && id !in requests.pendingLoads.keys) applyCompatUpdate(view, js)
            }
        }
    }

    private fun applyCompatUpdate(view: WebView, js: String) {
        try {
            view.evaluateJavascript(js) { result ->
                if (result != "true") android.util.Log.w("tellev-ext", "Compat settings not acknowledged")
            }
        } catch (e: RuntimeException) {
            android.util.Log.w("tellev-ext", "Compat settings dispatch failed", e)
        }
    }

    // ── Bridge (called from JS via @JavascriptInterface) ───────────────

    inner class Bridge(
        private val extensionId: String,
        private val token: String,
        private val scriptFailures: java.util.Queue<String> = java.util.concurrent.ConcurrentLinkedQueue(),
    ) {
        private val storageReadSlots = Semaphore(2)
        private fun hasRuntime() = capabilityToken(extensionId) == token
        private val runtimeGeneration = _contextProvider?.snapshot(setOf("__runtimeGeneration"))?.get("__runtimeGeneration")

        private fun requireCurrentRuntime() {
            check(capabilityToken(extensionId) == token &&
                _contextProvider?.snapshot(setOf("__runtimeGeneration"))?.get("__runtimeGeneration") == runtimeGeneration) {
                "Expired runtime call from $extensionId"
            }
        }
        @JavascriptInterface
        fun emit(name: String, payloadJson: String) {
            if (!hasRuntime()) return
            val payload = runCatching { json.parseToJsonElement(payloadJson).jsonObject }
                .getOrElse { buildJsonObject { } }
            scope.launch { publishExtensionEvent(
                ExtensionEvent(name = name, extensionId = extensionId, payload = payload),
                excludeExtensionId = null,
            ) }
        }

        /** eventSource.emit already fired handlers synchronously in its source WebView. */
        @JavascriptInterface
        fun emitFromEventSource(name: String, payloadJson: String) {
            if (!hasRuntime()) return
            val payload = runCatching { json.parseToJsonElement(payloadJson).jsonObject }
                .getOrElse { buildJsonObject { } }
            scope.launch { publishExtensionEvent(
                ExtensionEvent(name = name, extensionId = extensionId, payload = payload),
                excludeExtensionId = extensionId,
            ) }
        }

        @JavascriptInterface
        fun log(level: String, message: String) {
            scope.launch {
                publishLocalEvent(
                    ExtensionEvent(
                        name = "extension_log",
                        extensionId = extensionId,
                        payload = buildJsonObject {
                            put("level", level)
                            put("message", message)
                        },
                    ),
                )
            }
        }

        @JavascriptInterface
        fun registerCommand(name: String, description: String, argsJson: String): Boolean {
            if (capabilityToken(extensionId) != token || name.isBlank() ||
                name in SlashCommandEngine.BUILTIN_COMMANDS || name.any { it.isWhitespace() || it == '|' }
            ) return false
            val schema = runCatching { json.parseToJsonElement(argsJson).jsonObject }
                .getOrElse { buildJsonObject { } }
            val command = SlashCommand(name = name, description = description, argumentSchema = schema, extensionId = extensionId)
            val registration = RegisteredCommand(extensionId, command)
            val accepted = slashCommands.compute(name) { _, current ->
                if (capabilityToken(extensionId) == token && (current == null || current.extensionId == extensionId))
                    registration else current
            }
            if (accepted !== registration) return false
            if (capabilityToken(extensionId) != token) {
                slashCommands.computeIfPresent(name) { _, current -> current.takeUnless { it === registration } }
                return false
            }
            scope.launch {
                mutableEvents.emit(
                    ExtensionEvent(
                        name = "command_registered",
                        extensionId = extensionId,
                        payload = buildJsonObject {
                            put("command", name)
                            put("description", description)
                        },
                    ),
                )
            }
            return true
        }

        @JavascriptInterface
        fun unregisterCommand(name: String) {
            slashCommands.computeIfPresent(name) { _, current ->
                if (current.extensionId == extensionId && capabilityToken(extensionId) == token) null else current
            }
        }

        @JavascriptInterface
        fun commandResult(requestId: String, resultJson: String) {
            if (capabilityToken(extensionId) != token ||
                !requests.pendingCommandOwners.remove(requestId, extensionId)) return
            val deferred = requests.pendingCommands.remove(requestId) ?: return
            val result = runCatching {
                val obj = json.parseToJsonElement(resultJson).jsonObject
                SlashCommandResult(
                    handled = obj["handled"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() ?: true,
                    output = obj["output"]?.jsonPrimitive?.content ?: "",
                    metadata = obj["metadata"]?.let { runCatching { it.jsonObject }.getOrDefault(buildJsonObject { }) }
                        ?: buildJsonObject { },
                )
            }.getOrElse { SlashCommandResult(handled = true, output = resultJson) }
            deferred.complete(result)
        }

        @JavascriptInterface
        fun virtualApiResult(requestId: String, status: String, bodyJson: String) {
            if (!hasRuntime()) return
            requests.pendingVirtualApiOwners.remove(requestId)
            val deferred = requests.pendingVirtualApi.remove(requestId) ?: return
            deferred.complete(VirtualApiResponse(status = status.toIntOrNull() ?: 200, body = bodyJson))
        }

        @JavascriptInterface
        fun apiCall(requestId: String, method: String, path: String, bodyJson: String) {
            scope.launch {
                val boundedRead = isLargeStorageRead(method, path)
                if (boundedRead) storageReadSlots.acquire()
                try {
                    if (capabilityToken(extensionId) != token) return@launch
                    val request = VirtualApiRequest(
                        method = method,
                        path = path,
                        body = bodyJson.ifBlank { null },
                        headers = mapOf("X-Extension-Id" to extensionId, "X-Capability-Token" to token),
                    )
                    if (!checkApiPermissions(path, requestId)) return@launch
                    val response = runCatching {
                        routeApiRequestForExtension(request)
                    }.getOrElse { error ->
                        if (error is CancellationException) throw error
                        VirtualApiResponse(
                            status = 500,
                            headers = mapOf("Content-Type" to "application/json"),
                            body = json.encodeToString(
                                JsonObject.serializer(),
                                buildJsonObject {
                                    put("error", error.message ?: "Extension API call failed")
                                    put("status", 500)
                                },
                            ),
                        )
                    }
                    deliverApiResponseToJs(requestId, response)
                } finally {
                    if (boundedRead) storageReadSlots.release()
                }
            }
        }

        private suspend fun routeApiRequestForExtension(request: VirtualApiRequest): VirtualApiResponse {
            if (
                request.method.equals("POST", ignoreCase = true) &&
                request.path.substringBefore("?") == "/api/backends/chat-completions/generate"
            ) {
                val options = request.body
                    ?.takeIf { it.isNotBlank() }
                    ?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() }
                    ?: buildJsonObject { }
                return try {
                    dispatchExtensionGeneration(_contextProvider, options, json)
                } catch (cancelled: CancellationException) {
                    // The generation has its own Job. The API call can still answer JS.
                    currentCoroutineContext().ensureActive()
                    extensionGenerationError(json, 499, "generation_cancelled", "Generation cancelled")
                }
            }

            return apiRouter.route(request)
        }

        private fun canRequestPermission(permission: ExtensionPermission): Boolean =
            capabilityToken(extensionId) == token &&
                (permission in declaredPermissions[extensionId].orEmpty() ||
                    permission in promptablePermissions[extensionId].orEmpty())

        private suspend fun checkApiPermissions(path: String, requestId: String): Boolean {
            val required = requiredExtensionPermissionForPath(path) ?: return true
            if (!canRequestPermission(required)) {
                deliverApiResponseToJs(
                    requestId,
                    VirtualApiResponse(403, body = "{\"error\":\"${required.name} permission is not declared by this module\"}"),
                )
                reportExtensionLog(extensionId, "warning", "Denied $path: ${required.name} is not declared")
                return false
            }
            if (permissionManager.hasPermission(extensionId, required)) return true
            deliverApiResponseToJs(
                requestId,
                VirtualApiResponse(403, body = "{\"error\":\"${required.name} permission not granted\"}"),
            )
            reportExtensionLog(extensionId, "warning", "Denied $path: ${required.name} permission not granted")
            return false
        }

        @JavascriptInterface
        fun getSettings(): String = if (hasRuntime()) settingsCache[extensionId] ?: "{}" else "{}"

        @JavascriptInterface
        fun saveSettings(settingsJson: String) {
            if (!hasRuntime()) return
            requireCurrentRuntime()
            val obj = json.parseToJsonElement(settingsJson).jsonObject
            synchronized(settingsWriteLock) {
                settingsFailures[extensionId]?.let { throw IllegalStateException("扩展设置需要恢复：$extensionId", it) }
                val previous = settingsWrites[extensionId]
                val completion = CompletableDeferred<Unit>()
                settingsWrites[extensionId] = completion
                settingsCache[extensionId] = settingsJson
                val job = scope.launch {
                    try {
                        previous?.await()
                        settingsStore.saveSettings(extensionId, obj)
                        completion.complete(Unit)
                    } catch (error: Throwable) {
                        synchronized(settingsWriteLock) { settingsFailures[extensionId] = error }
                        completion.completeExceptionally(error)
                    }
                }
                job.invokeOnCompletion { error ->
                    if (error != null) {
                        synchronized(settingsWriteLock) { settingsFailures[extensionId] = error }
                        completion.completeExceptionally(error)
                    }
                }
            }
        }

        /**
         * Check whether a permission is currently granted.  Does NOT trigger
         * a UI prompt.  Use [requestPermissionAsync] for the interactive flow.
         */
        @JavascriptInterface
        fun hasPermission(permission: String): Boolean {
            val perm = runCatching { ExtensionPermission.valueOf(permission) }.getOrNull() ?: return false
            if (!canRequestPermission(perm)) return false
            return runBlocking { permissionManager.hasPermission(extensionId, perm) }
        }

        /**
         * Synchronous permission check — alias for [hasPermission] kept for
         * backward compatibility with older extension scripts that call
         * `Tellev.requestPermission(name)` expecting a boolean.
         */
        @JavascriptInterface
        fun requestPermission(permission: String): Boolean = hasPermission(permission)

        @JavascriptInterface
        fun requestPermissionAsync(requestId: String, permission: String) {
            val perm = runCatching { ExtensionPermission.valueOf(permission) }.getOrNull()
            if (perm == null) {
                scope.launch(Dispatchers.Main) { deliverPermissionResultJs(requestId, false) }
                return
            }
            if (!canRequestPermission(perm)) {
                reportExtensionLog(
                    extensionId,
                    "warning",
                    "Denied undeclared permission request: ${perm.name}",
                )
                scope.launch(Dispatchers.Main) { deliverPermissionResultJs(requestId, false) }
                return
            }
            requests.pendingPermissions[requestId] = extensionId
            requests.pendingPermissionOwners[requestId] = extensionId
            scope.launch {
                val granted = permissionManager.hasPermission(extensionId, perm)
                if (granted) {
                    requests.pendingPermissions.remove(requestId)
                    requests.pendingPermissionOwners.remove(requestId)
                    withContext(Dispatchers.Main) { deliverPermissionResultJs(requestId, true) }
                } else {
                    val event =
                        ExtensionEvent(
                            name = "permission_requested",
                            extensionId = extensionId,
                            payload = buildJsonObject {
                                put("permission", perm.name)
                                put("requestId", requestId)
                            },
                        )
                    requests.pendingPermissionEvents[requestId] = event
                    mutableEvents.emit(event)
                }
            }
        }

        @JavascriptInterface
        fun getCapabilityToken(): String = if (hasRuntime()) token else ""

        @JavascriptInterface
        fun scriptLoadFailed(origin: String, source: String, name: String, detail: String) {
            if (capabilityToken(extensionId) != token || !requests.pendingLoads.containsKey(extensionId)) return
            val key = if (origin == "preset") S.chtav_preset_module_failed else S.chtav_card_module_failed
            val reason = detail.lineSequence().first().removePrefix("Error: $name: ").take(180)
            val summary = UiStrings.get(key, source.take(80), name.take(80), reason)
            scriptFailures.add(summary)
            reportExtensionLog(extensionId, "error", "[$origin] $source / $name: $detail")
        }

        @JavascriptInterface
        fun extensionReady() {
            if (capabilityToken(extensionId) != token) return
            requests.pendingLoads.remove(extensionId)?.complete(Unit)
        }

        @JavascriptInterface
        fun extensionFailed(message: String) {
            if (capabilityToken(extensionId) != token) return
            val detail = message.trim().ifBlank { "Unknown JavaScript error" }
            if (requests.pendingLoads.containsKey(extensionId)) {
                requests.pendingLoadFailures.putIfAbsent(extensionId, detail)
                requests.pendingLoads[extensionId]?.complete(Unit)
            }
            reportExtensionLog(extensionId, "error", detail)
        }

        // ── SillyTavern / 酒馆助手 shim bridge methods ──────────────────

        @JavascriptInterface
        fun stStopGeneration(generationId: String): Boolean {
            if (capabilityToken(extensionId) != token) return false
            return _contextProvider?.stopGeneration(generationId.ifEmpty { null }) ?: false
        }

        private fun hasStorageBridgeAccess(operation: String): Boolean {
            requireCurrentRuntime()
            val allowed = hasPermission(ExtensionPermission.Storage.name)
            if (!allowed) {
                reportExtensionLog(extensionId, "warning", "Denied $operation: Storage permission not declared or granted")
            }
            return allowed
        }

        @JavascriptInterface
        fun stCompatStorage(operation: String, body: String): String {
            check(hasStorageBridgeAccess("stCompatStorage")) { "Storage permission denied" }
            val provider = requireNotNull(_contextProvider) { "No active compatibility context" }
            val payload = json.parseToJsonElement(body).jsonObject
            return runBlocking(Dispatchers.IO) {
                requireCurrentRuntime()
                provider.compatibilityStorage(operation, payload)
                    ?: error("Compatibility storage is unavailable")
            }.toString()
        }

        @JavascriptInterface
        fun stPresetCall(method: String, path: String, body: String): String {
            check(hasStorageBridgeAccess("stPresetCall")) { "Storage permission denied" }
            require(path == "/api/presets" || path.startsWith("/api/presets/")) { "Not a preset API" }
            val result = runBlocking(Dispatchers.IO) {
                requireCurrentRuntime()
                apiRouter.route(VirtualApiRequest(method = method, path = path, body = body))
            }
            return buildJsonObject {
                put("status", result.status)
                put("body", json.parseToJsonElement(result.body))
            }.toString()
        }

        @JavascriptInterface
        fun stGetContext(): String {
            if (!hasStorageBridgeAccess("stGetContext")) return "{}"
            val snapshot = _contextProvider?.snapshot() ?: buildJsonObject { }
            return json.encodeToString(JsonObject.serializer(), snapshot)
        }

        @JavascriptInterface
        fun stGetContextFields(payload: String): String {
            if (!hasStorageBridgeAccess("stGetContextFields")) return "{}"
            val fields = json.parseToJsonElement(payload).jsonArray.map { it.jsonPrimitive.content }.toSet()
            val snapshot = _contextProvider?.snapshot(fields) ?: buildJsonObject { }
            return json.encodeToString(JsonObject.serializer(), snapshot)
        }

        @JavascriptInterface
        fun stReplaceVariables(input: String): String {
            if (!hasStorageBridgeAccess("stReplaceVariables")) return input
            val engine = macroEngine ?: return input
            return runCatching {
                val snap = _contextProvider?.snapshot(setOf("name1", "name2"))
                val ctx = if (snap != null) {
                    MacroContext(
                        characterName = snap["name2"]?.jsonPrimitive?.content ?: "",
                        userName = snap["name1"]?.jsonPrimitive?.content ?: "",
                    )
                } else {
                    MacroContext()
                }
                engine.expand(input, ctx)
            }.getOrDefault(input)
        }

        @JavascriptInterface
        fun stGetVariables(): String {
            if (!hasStorageBridgeAccess("stGetVariables")) return "{}"
            val vars = variableStore?.globalObject() ?: buildJsonObject { }
            return json.encodeToString(JsonObject.serializer(), vars)
        }

        @JavascriptInterface
        fun stSetVariables(varsJson: String) {
            if (!hasStorageBridgeAccess("stSetVariables")) return
            val obj = runCatching { json.parseToJsonElement(varsJson).jsonObject }
                .getOrElse { buildJsonObject { } }
            variableStore?.replaceGlobal(obj)
        }

        @JavascriptInterface
        fun stGetVariablesForScope(scopeName: String): String {
            if (!hasStorageBridgeAccess("stGetVariablesForScope")) return "{}"
            val vars = when (scopeName.trim().lowercase()) {
                "chat", "local" -> variableStore?.localObject()
                "global" -> variableStore?.globalObject()
                else -> throw IllegalArgumentException("Unsupported variable scope: $scopeName")
            } ?: buildJsonObject { }
            return json.encodeToString(JsonObject.serializer(), vars)
        }

        @JavascriptInterface
        fun stSetVariablesForScope(scopeName: String, varsJson: String) {
            if (!hasStorageBridgeAccess("stSetVariablesForScope")) return
            val obj = runCatching { json.parseToJsonElement(varsJson).jsonObject }
                .getOrElse { throw IllegalArgumentException("Variables must be a JSON object") }
            when (scopeName.trim().lowercase()) {
                "chat", "local" -> variableStore?.replaceLocal(obj)
                "global" -> variableStore?.replaceGlobal(obj)
                else -> throw IllegalArgumentException("Unsupported variable scope: $scopeName")
            }
        }

        /**
         * Resolve a TavernHelper message_id to a chat message index.
         * Negative numeric IDs count from the complete chat end. The JavaScript
         * adapter resolves the distinct default/latest read semantics.
         */
        private fun resolveMessageIndex(messageId: Int): Int? {
            val backend = messageVariableBackend ?: return null
            val count = backend.messageCount()
            if (count <= 0) return null
            return when {
                messageId < 0 -> (count + messageId).takeIf { it >= 0 }
                messageId < count -> messageId
                else -> null
            }
        }

        @JavascriptInterface
        fun stGetMessageVariables(messageId: Int): String {
            if (!hasStorageBridgeAccess("stGetMessageVariables")) return "{}"
            val index = resolveMessageIndex(messageId)
                ?: throw IllegalArgumentException("Invalid message_id: $messageId")
            val vars = messageVariableBackend?.messageVariables(index) ?: buildJsonObject { }
            return json.encodeToString(JsonObject.serializer(), vars)
        }

        @JavascriptInterface
        fun stSetMessageVariables(messageId: Int, varsJson: String) {
            if (!hasStorageBridgeAccess("stSetMessageVariables")) return
            val obj = runCatching { json.parseToJsonElement(varsJson).jsonObject }
                .getOrElse { throw IllegalArgumentException("Variables must be a JSON object") }
            val index = resolveMessageIndex(messageId)
                ?: throw IllegalArgumentException("Invalid message_id: $messageId")
            messageVariableBackend?.replaceMessageVariables(index, obj)
        }

        @JavascriptInterface
        fun stGetAllVariables(): String {
            if (!hasStorageBridgeAccess("stGetAllVariables")) return "{}"
            // js-slash-runner's aggregate view includes the most recent
            // message-scope variables. MVU cards keep stat_data there; leaving
            // it out made front-end scripts see an empty state even though the
            // prompt macro could read the message snapshot.
            val latestMessageVariables = messageVariableBackend
                ?.lastIndexWithVariables()
                ?.takeIf { it >= 0 }
                ?.let { messageVariableBackend?.messageVariables(it) }
            val vars = buildJsonObject {
                variableStore?.mergedObject()?.forEach { (key, value) -> put(key, value) }
                latestMessageVariables?.forEach { (key, value) -> put(key, value) }
            }
            return json.encodeToString(JsonObject.serializer(), vars)
        }

        @JavascriptInterface
        fun stGetLocalVariables(): String {
            if (!hasStorageBridgeAccess("stGetLocalVariables")) return "{}"
            val vars = variableStore?.localObject() ?: buildJsonObject { }
            return json.encodeToString(JsonObject.serializer(), vars)
        }

        @JavascriptInterface
        fun stSetLocalVariables(varsJson: String) {
            if (!hasStorageBridgeAccess("stSetLocalVariables")) return
            val obj = runCatching { json.parseToJsonElement(varsJson).jsonObject }
                .getOrElse { buildJsonObject { } }
            variableStore?.replaceLocal(obj)
        }

        @JavascriptInterface
        fun stInjectPrompt(
            id: String,
            content: String,
            position: Int,
            depth: Int,
            role: String,
        ) {
            if (!hasRuntime()) return
            promptStore.storeInjectedPrompt(
                extensionId = extensionId,
                id = id,
                content = content,
                position = position,
                depth = depth,
                role = role,
                shouldScan = false,
            )
        }

        @JavascriptInterface
        fun stInjectPromptWithOptions(
            id: String,
            content: String,
            position: Int,
            depth: Int,
            role: String,
            shouldScan: Boolean,
        ) {
            if (!hasRuntime()) return
            promptStore.storeInjectedPrompt(
                extensionId = extensionId,
                id = id,
                content = content,
                position = position,
                depth = depth,
                role = role,
                shouldScan = shouldScan,
            )
        }

        @JavascriptInterface
        fun stUninjectPrompt(id: String) {
            if (!hasRuntime()) return
            promptStore.uninjectPrompt(extensionId, id)
        }

        @JavascriptInterface
        fun stGetInjectedPrompts(): String = if (hasRuntime()) promptStore.getInjectedPromptsJson(extensionId, json) else "{}"

        @JavascriptInterface
        fun evaluationDone(id: String, ok: Boolean, value: String) {
            if (!hasRuntime()) return
            if (requests.pendingEvaluationOwners[id] != extensionId) return
            val result = requests.pendingEvaluations[id] ?: return
            if (ok) result.complete(value) else result.completeExceptionally(IllegalStateException(value))
        }

        @JavascriptInterface
        fun stSetChatMessages(requestId: String, messagesJson: String, optionsJson: String) {
            if (!hasStorageBridgeAccess("stSetChatMessages")) return
            val provider = _contextProvider
            val chatId = provider?.snapshot(setOf("chatId"))?.get("chatId")
            scope.launch {
                val failure = runCatching {
                    requireCurrentRuntime()
                    check(provider === _contextProvider && provider?.snapshot(setOf("chatId"))?.get("chatId") == chatId) { "Chat changed during write" }
                    val messages = json.parseToJsonElement(messagesJson).jsonArray
                    val options = json.parseToJsonElement(optionsJson).jsonObject
                    check(provider?.setChatMessages(messages, options) == true) { "Message update failed" }
                }.exceptionOrNull()
                withContext(Dispatchers.Main) {
                    webViews[extensionId]?.evaluateJavascript(
                        "window.__tellevWriteDone(" + JsonPrimitive(requestId) + "," +
                            (failure?.message?.let { JsonPrimitive(it).toString() } ?: "null") + ")", null)
                }
            }
        }

        @JavascriptInterface
        fun stSetChatMessage(index: String, field: String, value: String) {
            if (!hasStorageBridgeAccess("stSetChatMessage")) return
            val provider = _contextProvider
            scope.launch {
                requireCurrentRuntime()
                val messageIndex = index.toIntOrNull()
                if (messageIndex != null && provider?.setChatMessage(messageIndex, field, value) == true) {
                    return@launch
                }
                val body = buildJsonObject {
                    put("index", index)
                    put("field", field)
                    put("value", value)
                }
                apiRouter.route(
                    VirtualApiRequest(
                        method = "POST",
                        path = "/api/chats/current/message-field",
                        body = json.encodeToString(JsonObject.serializer(), body),
                        headers = mapOf("X-Extension-Id" to extensionId, "X-Capability-Token" to token),
                    ),
                )
            }
        }

        @JavascriptInterface
        fun executeSlashCommands(requestId: String, scriptText: String) {
            if (capabilityToken(extensionId) != token) return
            val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                if (capabilityToken(extensionId) != token) return@launch
                val result = try {
                    routeScript(scriptText)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    SlashCommandResult(false, metadata = buildJsonObject {
                        put("isError", true)
                        put("errorMessage", error.message ?: "STScript")
                    })
                }
                withContext(Dispatchers.Main) {
                    if (capabilityToken(extensionId) != token) return@withContext
                    val payload = buildJsonObject {
                        put("pipe", result.output)
                        put("handled", result.handled)
                        result.metadata.forEach { (key, value) -> put(key, value) }
                        putJsonArray("results") {
                            add(buildJsonObject {
                                put("handled", result.handled)
                                put("output", result.output)
                                if (result.metadata.isNotEmpty()) put("metadata", result.metadata)
                            })
                        }
                    }
                    val escaped = ExtensionScriptTemplate.jsEscape(json.encodeToString(JsonObject.serializer(), payload))
                    val webView = webViews[extensionId]
                    webView?.evaluateJavascript(
                        "if(window.Tellev&&window.Tellev.onSlashCommandsResult){" +
                            "window.Tellev.onSlashCommandsResult('" + ExtensionScriptTemplate.jsEscape(requestId) + "','" + escaped + "');}",
                        null,
                    )
                }
            }
            requests.runningScripts[job] = extensionId
            job.invokeOnCompletion { requests.runningScripts.remove(job) }
            job.start()
        }

        private suspend fun deliverApiResponseToJs(requestId: String, response: VirtualApiResponse) {
            val js = withContext(Dispatchers.Default) {
                ExtensionScriptTemplate.apiResponseScript(requestId, response.status, response.body)
            }
            withContext(Dispatchers.Main) {
                if (capabilityToken(extensionId) != token) return@withContext
                val webView = webViews[extensionId] ?: return@withContext
                webView.evaluateJavascript(js, null)
            }
        }

        private suspend fun deliverPermissionResultJs(requestId: String, granted: Boolean) {
            withContext(Dispatchers.Main) {
                val webView = webViews[extensionId] ?: return@withContext
                val js = "if(window.Tellev&&window.Tellev.onPermissionResult){" +
                    "window.Tellev.onPermissionResult('" + ExtensionScriptTemplate.jsEscape(requestId) + "'," + granted + ");}"
                webView.evaluateJavascript(js, null)
            }
        }
    }

    private fun reportExtensionLog(extensionId: String, level: String, message: String) {
        scope.launch {
            publishLocalEvent(
                ExtensionEvent(
                    name = "extension_log",
                    extensionId = extensionId,
                    payload = buildJsonObject {
                        put("level", level)
                        put("message", message)
                    },
                ),
            )
        }
    }

    private data class RegisteredCommand(val extensionId: String, val command: SlashCommand)
    private data class RegisteredRoute(val extensionId: String, val route: VirtualApiRoute)

    companion object {
        const val TAVERN_HELPER_VARS_KEY = "_tavern_helper_global_variables"

        @JvmField
        internal val HTML_TEMPLATE: String = ExtensionScriptTemplate.HTML_TEMPLATE

        internal val TAVERN_HELPER_CONTRACT_OVERRIDES: String =
            ExtensionScriptTemplate.TAVERN_HELPER_CONTRACT_OVERRIDES

        internal val EXTENSION_LOAD_GUARDS: String =
            ExtensionScriptTemplate.EXTENSION_LOAD_GUARDS

        internal const val DEFAULT_SCRIPT_READY_TIMEOUT_MS: Long = 30_000L
        internal const val CHARACTER_SCRIPT_READY_TIMEOUT_MS: Long = 90_000L

        internal val TAVERN_CONTEXT_TICK_CACHE_JS: String =
            ExtensionScriptTemplate.TAVERN_CONTEXT_TICK_CACHE_JS
    }
}
