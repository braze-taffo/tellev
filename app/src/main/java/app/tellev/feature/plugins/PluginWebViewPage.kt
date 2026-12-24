package app.tellev.feature.plugins

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Build
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.tellev.R
import app.tellev.core.plugin.PluginManager
import app.tellev.core.plugin.PluginNotification
import app.tellev.core.plugin.PluginPermission
import app.tellev.core.plugin.PluginDisposable
import app.tellev.core.plugin.filterPluginPageContext
import app.tellev.core.plugin.PluginStreamChunk
import app.tellev.core.plugin.RegisteredServiceInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.ByteArrayInputStream
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 复杂插件独立按需 WebView 页面容器（混合 UI 方案 C 核心组件）。
 *
 * 隔离与性能契约：
 * 1. 每个插件独享虚拟 HTTPS 源 `https://p-<sha256(pluginId)>.plugins.tellev.local/`，
 *    仅允许从该插件安装目录内加载静态资产，阻断任意本地路径读取与外部页面跳转。
 * 2. 通过 `window.tellev` 统一前端 Bridge 与宿主 `PluginHub` 通信，强制携带当前 `pluginId` 并受权限系统约束。
 * 3. 页面离开时在 `DisposableEffect.onDispose` 中立即取消在途流、销毁 WebView 释放内存；
 *    插件的 QuickJS 后台逻辑（`main.js`）继续独立运行不受影响。
 * 4. 当作为可替换主界面（`isHomeShell = true`）加载时，顶部保留极简原生安全条，确保用户永远可一键退回恢复模式。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PluginWebViewPage(
    pluginId: String,
    pagePath: String,
    pluginManager: PluginManager,
    onClose: () -> Unit,
    onOpenHostRoute: (String) -> Unit,
    onOpenPluginPage: (targetPluginId: String, targetPage: String) -> Unit,
    modifier: Modifier = Modifier,
    params: JsonObject = JsonObject(emptyMap()),
    isHomeShell: Boolean = false,
    isChatUiShell: Boolean = false,
) {
    val statuses by pluginManager.plugins.collectAsState()
    val grants by pluginManager.hub.permissionStore.state.collectAsState()
    val profile by pluginManager.hub.profileStore.state.collectAsState()
    val entry = statuses.firstOrNull { it.id == pluginId }
    val permissions = grants[pluginId]?.granted.orEmpty()
    if (entry?.enabled != true || entry.degraded || !pluginManager.hub.isPluginEnabled(pluginId) ||
        PluginPermission.UI_REGISTER !in permissions || pluginManager.getPluginInstallDir(pluginId) == null
    ) {
        LaunchedEffect(pluginId) { onClose() }
        return
    }
    key(pluginId, pagePath, params, profile.activeProfileId, permissions, entry.manifest.version) {
        VisiblePluginPage(pluginId, pagePath, pluginManager, onClose, onOpenHostRoute, onOpenPluginPage,
            modifier, params.filterPluginPageContext(permissions), isHomeShell, isChatUiShell)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VisiblePluginPage(
    pluginId: String,
    pagePath: String,
    pluginManager: PluginManager,
    onClose: () -> Unit,
    onOpenHostRoute: (String) -> Unit,
    onOpenPluginPage: (String, String) -> Unit,
    modifier: Modifier,
    params: JsonObject,
    isHomeShell: Boolean,
    isChatUiShell: Boolean,
) {
    val manifest = remember(pluginId) { pluginManager.getPluginManifest(pluginId) }
    val installDir = remember(pluginId) { pluginManager.getPluginInstallDir(pluginId) }
    val scope = rememberCoroutineScope()
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    val baseUrl = remember(pluginId) { pluginVirtualBaseUrl(pluginId) }
    val normalizedPage = remember(pagePath, manifest) {
        pagePath.ifBlank { manifest?.ui.orEmpty() }.trimStart('/')
    }

    val bridge = remember(pluginId, normalizedPage) {
        PluginWebViewBridge(
            pluginId = pluginId,
            pluginName = manifest?.name ?: pluginId,
            pluginVersion = manifest?.version ?: "0.0.0",
            params = params,
            pluginManager = pluginManager,
            scope = scope,
            onClose = onClose,
            onOpenHostRoute = onOpenHostRoute,
            onOpenPluginPage = onOpenPluginPage,
            dispatchJs = { js ->
                scope.launch(Dispatchers.Main.immediate) {
                    webViewRef?.evaluateJavascript(js, null)
                }
            },
        )
    }

    BackHandler(enabled = !isChatUiShell) {
        val wv = webViewRef
        if (wv != null && wv.canGoBack()) {
            wv.goBack()
        } else if (!isHomeShell) {
            onClose()
        }
    }

    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(pluginId) {
        if (!isChatUiShell && !isHomeShell) keyboard?.hide()
        pluginManager.ensureActivated(pluginId)
    }

    DisposableEffect(pluginId) {
        pluginManager.markUiVisible(pluginId, true)
        pluginManager.hub.windows.show(bridge, pluginId)
        bridge.subscribe()
        onDispose {
            pluginManager.hub.windows.hide(bridge)
            pluginManager.markUiVisible(pluginId, false)
            bridge.dispose()
            webViewRef?.let { wv ->
                wv.stopLoading()
                wv.removeJavascriptInterface("tellevPluginUi")
                wv.loadUrl("about:blank")
                wv.destroy()
            }
            webViewRef = null
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        if (isHomeShell || isChatUiShell) {
            // 可替换主界面 / 聊天界面模式下保留极简原生安全栏（不遮挡内容，且永不锁死插件管理与故障恢复入口）
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = 1.dp,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (isHomeShell) {
                            stringResource(R.string.plugins_webview_home_bar, manifest?.name ?: pluginId)
                        } else {
                            stringResource(R.string.plugins_webview_chat_bar, manifest?.name ?: pluginId)
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { onOpenHostRoute("plugins") }) {
                        Icon(Icons.Default.Build, contentDescription = stringResource(R.string.plugins_webview_manage_cd))
                    }
                }
            }
        } else {
            TopAppBar(
                title = {
                    Column {
                        Text(manifest?.name ?: pluginId, style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = pluginId,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.plugins_back))
                    }
                },
            )
        }

        if (installDir == null || normalizedPage.isBlank()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = stringResource(R.string.plugins_webview_no_entry, pluginId),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        } else {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    createIsolatedPluginWebView(
                        context = ctx,
                        baseUrl = baseUrl,
                        entryPage = normalizedPage,
                        installDir = installDir,
                        bridge = bridge,
                    ).also { webViewRef = it }
                },
            )
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun createIsolatedPluginWebView(
    context: android.content.Context,
    baseUrl: String,
    entryPage: String,
    installDir: Path,
    bridge: PluginWebViewBridge,
): WebView {
    val allowedHost = URI(baseUrl).host
    val rootNorm = installDir.toAbsolutePath().normalize()

    return WebView(context).apply {
        layoutParams = android.view.ViewGroup.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
        )
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = false // Use permission-checked tellev.storage instead of persistent Web Storage.
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setSupportMultipleWindows(false)
        }
        addJavascriptInterface(bridge, "tellevPluginUi")
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url ?: return true
                // 仅允许停留在当前插件的虚拟隔离源内
                return !(url.scheme.equals("https", true) && url.host.equals(allowedHost, true))
            }

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val uri: Uri = request?.url ?: return null
                if (!uri.scheme.equals("https", true) || !uri.host.equals(allowedHost, true)) {
                    return WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                }
                val relPath = (uri.path ?: "/").trimStart('/').ifBlank { entryPage }
                if (relPath.contains("..")) {
                    return WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                }
                val target = rootNorm.resolve(relPath).normalize()
                if (!target.startsWith(rootNorm) || !Files.isRegularFile(target)) {
                    return WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                }
                val bytes = Files.readAllBytes(target)
                val mime = guessMimeType(relPath)
                if (mime == "text/html") {
                    val html = injectBridgeIntoHtml(String(bytes, Charsets.UTF_8), bridge.buildClientShimScript())
                    return WebResourceResponse("text/html", "utf-8", 200, "OK", mapOf(
                        "Cache-Control" to "no-store",
                        "Content-Security-Policy" to "default-src 'none'; script-src 'self' 'unsafe-inline'; " +
                            "style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; media-src 'self' data: blob:; " +
                            "font-src 'self' data:; connect-src 'none'; frame-src 'none'; form-action 'none'; base-uri 'none'",
                    ), ByteArrayInputStream(html.toByteArray(Charsets.UTF_8)))
                }
                return WebResourceResponse(mime, "utf-8", ByteArrayInputStream(bytes))
            }
        }
        loadUrl(baseUrl + entryPage)
    }
}

private fun injectBridgeIntoHtml(html: String, shimScript: String): String {
    val scriptTag = "<script>$shimScript</script>"
    val headIdx = html.indexOf("<head>", ignoreCase = true)
    return if (headIdx >= 0) {
        html.substring(0, headIdx + 6) + scriptTag + html.substring(headIdx + 6)
    } else {
        scriptTag + html
    }
}

private fun pluginVirtualBaseUrl(pluginId: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
        .digest(pluginId.toByteArray(Charsets.UTF_8))
        .take(16)
        .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    return "https://p-$digest.plugins.tellev.local/"
}

private fun guessMimeType(path: String): String = when (path.substringAfterLast('.', "").lowercase()) {
    "html", "htm" -> "text/html"
    "js", "mjs" -> "application/javascript"
    "css" -> "text/css"
    "json" -> "application/json"
    "svg" -> "image/svg+xml"
    "png" -> "image/png"
    "jpg", "jpeg" -> "image/jpeg"
    "webp" -> "image/webp"
    "woff2" -> "font/woff2"
    else -> "application/octet-stream"
}

private val VALID_REQUEST_ID = Regex("[A-Za-z0-9._:-]{1,128}")

private class PluginWebViewBridge(
    private val pluginId: String,
    private val pluginName: String,
    private val pluginVersion: String,
    private val params: JsonObject,
    private val pluginManager: PluginManager,
    private val scope: CoroutineScope,
    private val onClose: () -> Unit,
    private val onOpenHostRoute: (String) -> Unit,
    private val onOpenPluginPage: (String, String) -> Unit,
    private val dispatchJs: (String) -> Unit,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val streamJobs = ConcurrentHashMap<String, Job>()
    private var subscription: PluginDisposable? = null
    @Volatile private var disposed = false
    private fun accessible() = !disposed && pluginManager.hub.isPluginEnabled(pluginId) &&
        pluginManager.hub.permissionStore.isGranted(pluginId, PluginPermission.UI_REGISTER)

    fun subscribe() {
        val hub = pluginManager.hub
        if (!hub.permissionStore.isGranted(pluginId, PluginPermission.EVENTS)) return
        // Use the same publication-time and delivery-time checks as QuickJS. Only the
        // final evaluateJavascript runs on Main, after checking that the page still exists.
        subscription = hub.on(pluginId, "*") { event ->
            if (!accessible()) return@on
            val payload = json.encodeToString(app.tellev.core.plugin.PluginEvent.serializer(), event)
            val escaped = json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(payload))
            withContext(Dispatchers.Main.immediate) {
                if (accessible() && hub.canReceiveEvent(pluginId, event.name)) {
                    dispatchJs("window.__tellevUiDispatchEvent && window.__tellevUiDispatchEvent($escaped);")
                }
            }
        }
    }

    fun dispose() {
        disposed = true
        subscription?.dispose()
        subscription = null
        streamJobs.values.forEach { it.cancel() }
        streamJobs.clear()
    }

    @JavascriptInterface
    fun request(callId: String, method: String, payloadJson: String) {
        if (!accessible() || !VALID_REQUEST_ID.matches(callId)) return
        scope.launch(Dispatchers.Default) {
            if (!accessible()) return@launch
            try {
                val payload = runCatching { json.parseToJsonElement(payloadJson).jsonObject }
                    .getOrElse { JsonObject(emptyMap()) }
                val result: JsonElement = when (method) {
                    "call" -> {
                        val svc = payload["serviceName"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val paramsObj = (payload["params"] as? JsonObject) ?: JsonObject(emptyMap())
                        val requestedSession = payload["sessionId"]?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank)
                        val timeout = payload["timeoutMs"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0 }
                        val progress: ((String) -> Unit)? = if (payload["progress"] != JsonPrimitive(true)) null else { stage ->
                            if (accessible()) {
                                val text = JsonPrimitive(stage.take(256))
                                dispatchJs("window.__tellevUiProgress && window.__tellevUiProgress('$callId', $text);")
                            }
                        }
                        pluginManager.hub.call(pluginId, svc, paramsObj, requestedSession, timeoutMs = timeout, onProgress = progress)
                    }

                    "emit" -> {
                        val ev = payload["eventName"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val data = (payload["payload"] as? JsonObject) ?: JsonObject(emptyMap())
                        pluginManager.hub.emit(pluginId, ev, data)
                        buildJsonObject { put("ok", true) }
                    }

                    "storage.get" -> {
                        val key = payload["key"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        pluginManager.hub.storageManager.get(pluginId, key) ?: JsonPrimitive(null as String?)
                    }

                    "storage.set" -> {
                        val key = payload["key"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val value = payload["value"] ?: JsonPrimitive("")
                        pluginManager.hub.storageManager.set(pluginId, key, value)
                        buildJsonObject { put("ok", true) }
                    }

                    "storage.remove" -> {
                        val key = payload["key"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        JsonPrimitive(pluginManager.hub.storageManager.remove(pluginId, key))
                    }

                    "storage.session.get" -> {
                        val sid = payload["sessionId"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val key = payload["key"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        pluginManager.hub.storageManager.getSessionValue(pluginId, sid, key) ?: JsonPrimitive(null as String?)
                    }

                    "storage.session.set" -> {
                        val sid = payload["sessionId"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val key = payload["key"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val value = payload["value"] ?: JsonPrimitive("")
                        pluginManager.hub.storageManager.setSessionValue(pluginId, sid, key, value)
                        buildJsonObject { put("ok", true) }
                    }

                    "ui.invokeAction" -> {
                        val actionId = payload["actionId"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val data = (payload["payload"] as? JsonObject) ?: JsonObject(emptyMap())
                        val res = pluginManager.hub.invokeUiContribution(pluginId, actionId, data)
                        json.parseToJsonElement(json.encodeToString(app.tellev.core.plugin.PluginUiActionResult.serializer(), res))
                    }

                    "permissions.list" -> buildJsonArray {
                        pluginManager.hub.permissionStore.getRecord(pluginId).granted.forEach { add(JsonPrimitive(it.wireName)) }
                    }

                    "services.list" -> buildJsonArray {
                        for (s in pluginManager.hub.listAllServices()) {
                            add(json.parseToJsonElement(json.encodeToString(RegisteredServiceInfo.serializer(), s)))
                        }
                    }

                    "plugins.list" -> buildJsonArray {
                        for (p in pluginManager.plugins.value) {
                            add(
                                buildJsonObject {
                                    put("id", p.id)
                                    put("name", p.manifest.name)
                                    put("version", p.manifest.version)
                                    put("enabled", p.enabled)
                                    put("state", p.state.name)
                                    p.manifest.ui?.let { put("ui", it) }
                                },
                            )
                        }
                    }

                    else -> throw IllegalArgumentException("不支持的 Bridge 方法: $method")
                }
                val resultStr = json.encodeToString(JsonElement.serializer(), result)
                val escaped = json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(resultStr))
                dispatchJs("window.__tellevUiResolve && window.__tellevUiResolve('$callId', true, $escaped);")
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                val errEscaped = json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(e.message ?: "请求失败"))
                val code = JsonPrimitive((e as? app.tellev.core.plugin.PluginException)?.code ?: "HOST_ERROR")
                dispatchJs("window.__tellevUiResolve && window.__tellevUiResolve('$callId', false, $errEscaped, $code);")
            }
        }
    }

    @JavascriptInterface
    fun startStream(streamId: String, serviceName: String, paramsJson: String) =
        startSessionStream(streamId, serviceName, paramsJson, "")

    @JavascriptInterface
    fun startSessionStream(streamId: String, serviceName: String, paramsJson: String, sessionId: String) {
        if (!accessible() || !VALID_REQUEST_ID.matches(streamId)) return
        val paramsObj = runCatching { json.parseToJsonElement(paramsJson).jsonObject }
            .getOrElse { JsonObject(emptyMap()) }
        val job = scope.launch(Dispatchers.Default) {
            try {
                pluginManager.hub.stream(pluginId, serviceName, paramsObj, sessionId.takeIf(String::isNotBlank)).collect { chunk ->
                    val chunkStr = json.encodeToString(PluginStreamChunk.serializer(), chunk)
                    val escaped = json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(chunkStr))
                    dispatchJs("window.__tellevUiStreamChunk && window.__tellevUiStreamChunk('$streamId', $escaped);")
                }
                dispatchJs("window.__tellevUiStreamDone && window.__tellevUiStreamDone('$streamId');")
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                val errEscaped = json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(e.message ?: "流式调用失败"))
                dispatchJs("window.__tellevUiStreamError && window.__tellevUiStreamError('$streamId', $errEscaped);")
            } finally {
                streamJobs.remove(streamId)
            }
        }
        streamJobs[streamId] = job
    }

    @JavascriptInterface
    fun cancelStream(streamId: String) {
        streamJobs.remove(streamId)?.cancel()
    }

    @JavascriptInterface
    fun notify(title: String, body: String, actionPage: String, sessionId: String) {
        if (!accessible()) return
        pluginManager.hub.postNotification(
            PluginNotification(
                id = UUID.randomUUID().toString(),
                pluginId = pluginId,
                title = title,
                body = body,
                actionPage = actionPage.takeIf { it.isNotBlank() },
                sessionId = sessionId.takeIf { it.isNotBlank() },
            ),
        )
    }

    @JavascriptInterface
    fun closePage() {
        scope.launch { withContext(Dispatchers.Main) { if (accessible()) onClose() } }
    }

    @JavascriptInterface
    fun openHostRoute(route: String) {
        if (!allowedHostRoute(route)) return
        scope.launch { withContext(Dispatchers.Main) { if (accessible()) onOpenHostRoute(route) } }
    }

    @JavascriptInterface
    fun openPlugin(targetPluginId: String, targetPage: String) {
        scope.launch { withContext(Dispatchers.Main) { if (accessible()) onOpenPluginPage(targetPluginId, targetPage) } }
    }

    fun buildClientShimScript(): String {
        val metaJson = json.encodeToString(
            JsonObject.serializer(),
            buildJsonObject {
                put("id", pluginId)
                put("name", pluginName)
                put("version", pluginVersion)
                put("params", params)
            },
        ).replace("<", "\\u003c")
        return """
            (function() {
              const pending = Object.create(null);
              const streams = Object.create(null);
              const listeners = Object.create(null);
              let seq = 0;

              function invoke(method, payload, onProgress) {
                return new Promise((resolve, reject) => {
                  const id = 'r-' + (++seq);
                  pending[id] = { resolve, reject, onProgress };
                  tellevPluginUi.request(id, method, JSON.stringify(payload || {}));
                });
              }

              window.__tellevUiProgress = function(id, stage) {
                const p = pending[id];
                if (p && typeof p.onProgress === 'function') {
                  try { p.onProgress(stage); } catch (_) {}
                }
              };

              window.__tellevUiResolve = function(id, ok, raw, code) {
                const p = pending[id];
                if (!p) return;
                delete pending[id];
                if (ok) {
                  try { p.resolve(raw ? JSON.parse(raw) : null); } catch (_) { p.resolve(raw); }
                } else {
                  p.reject(Object.assign(new Error(raw || 'Plugin error'), {code: code || 'HOST_ERROR'}));
                }
              };

              window.__tellevUiStreamChunk = function(sid, raw) {
                const s = streams[sid];
                if (s && s.onChunk) s.onChunk(JSON.parse(raw));
              };
              window.__tellevUiStreamDone = function(sid) {
                const s = streams[sid];
                delete streams[sid];
                if (s && s.onDone) s.onDone();
              };
              window.__tellevUiStreamError = function(sid, err) {
                const s = streams[sid];
                delete streams[sid];
                if (s && s.onError) s.onError(new Error(err));
              };
              let dispatchingNotification = false;
              window.__tellevUiDispatchEvent = function(raw) {
                const ev = JSON.parse(raw);
                dispatchingNotification = ev.name === 'ui.notification';
                try {
                  (listeners[ev.name] || []).forEach((fn) => { try { fn(ev); } catch (_) {} });
                  (listeners['*'] || []).forEach((fn) => { try { fn(ev); } catch (_) {} });
                } finally {
                  dispatchingNotification = false;
                }
              };

              window.tellev = {
                plugin: $metaJson,
                call: (serviceName, params, options) => {
                  const onProgress = options && options.onProgress;
                  return invoke('call', { serviceName, params, sessionId: options && options.sessionId,
                timeoutMs: options && options.timeoutMs, progress: typeof onProgress === 'function' }, onProgress);
                },
                stream: (serviceName, params, callbacks, options) => {
                  const sid = 's-' + (++seq);
                  streams[sid] = callbacks || {};
                  tellevPluginUi.startSessionStream(sid, serviceName, JSON.stringify(params || {}), String((options && options.sessionId) || ""));
                  return { cancel: () => { delete streams[sid]; tellevPluginUi.cancelStream(sid); } };
                },
                emit: (eventName, payload) => invoke('emit', { eventName, payload }),
                on: (eventName, fn) => {
                  listeners[eventName] = listeners[eventName] || [];
                  listeners[eventName].push(fn);
                  return () => {
                    listeners[eventName] = (listeners[eventName] || []).filter((x) => x !== fn);
                  };
                },
                storage: {
                  get: (key) => invoke('storage.get', { key }),
                  set: (key, value) => invoke('storage.set', { key, value }),
                  remove: (key) => invoke('storage.remove', { key }),
                  session: (sessionId) => ({
                    get: (key) => invoke('storage.session.get', { sessionId, key }),
                    set: (key, value) => invoke('storage.session.set', { sessionId, key, value }),
                  })
                },
                ui: {
                  invokeAction: (actionId, payload) => invoke('ui.invokeAction', { actionId, payload }),
                  notify: (title, body, opts) => !dispatchingNotification && tellevPluginUi.notify(String(title||''), String(body||''), String((opts&&opts.actionPage)||''), String((opts&&opts.sessionId)||'')),
                  close: () => tellevPluginUi.closePage(),
                  openHostRoute: (route) => tellevPluginUi.openHostRoute(String(route||'')),
                  openPlugin: (pid, page) => tellevPluginUi.openPlugin(String(pid||''), String(page||''))
                },
                permissions: { list: () => invoke('permissions.list', {}) },
                services: { list: () => invoke('services.list', {}) },
                plugins: { list: () => invoke('plugins.list', {}) }
              };
            })();
        """.trimIndent()
    }

}
