package app.tellev.feature.chat

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.tellev.R
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal data class MessageCompatPolicy(
    val st: Boolean = true,
    val helper: Boolean = true,
    val nativeMvu: Boolean = true,
    val mvuEnabled: Boolean = true,
)

internal data class TavernMessageRuntime(
    val token: app.tellev.core.extension.RuntimeToken?,
    val messageIndex: Int,
    val variablesJson: () -> String,
    val contextJson: () -> String,
    val request: (String, String, (Boolean, String) -> Unit) -> Unit,
    val currentInput: () -> String = { "" },
    val onScrollStart: () -> Unit = {},
    val onBoundaryFling: (Float) -> Unit = {},
    val allowContentUpdates: Boolean = true,
    val messageId: String = "message-$messageIndex",
    val segmentIndex: Int = 0,
    val readVariables: ((String) -> String)? = null,
    val sizes: ChatPanelSizes? = null,
    val onScrollEnd: () -> Unit = {},
    val contextFieldsJson: ((Set<String>) -> String)? = null,
    val compat: MessageCompatPolicy = MessageCompatPolicy(),
    /** 轻量 Markdown 文档里双击非交互文本：宿主用来切换沉浸三栏。 */
    val onDoubleTap: () -> Unit = {},
)

/** How long the message WebView's JS thread waits for a main-thread draft read. */
private const val INPUT_READ_TIMEOUT_MILLIS = 500L

internal class TavernMessageBridge(
    private val onHeightChanged: (Int) -> Unit,
    private val onBoundaryDrag: (Float) -> Unit,
    runtime: TavernMessageRuntime,
    val documentId: String = "",
    private val onDocumentReady: () -> Unit = {},
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var webView = java.lang.ref.WeakReference<WebView>(null)

    @Volatile
    private var runtime: TavernMessageRuntime = runtime

    private val loadTracker = TavernMessageLoadTracker()

    @Volatile
    private var nestedScrollGesture: Boolean = false

    /**
     * 已下发过的高度。ResizeObserver 是像素级触发的，卡片内图片渐进加载、
     * 字体就绪都会产生 1px 级抖动；没有这道门限，每次抖动都会经过
     * mainHandler.post → Compose 重组 → WebView 视口变化 → 再次触发
     * ResizeObserver 的完整循环，主线程被排版脉冲淹没（ANR）。
     */
    @Volatile
    private var lastDeliveredHeight: Int = 0

    fun attach(view: WebView) {
        webView = java.lang.ref.WeakReference(view)
    }

    @Volatile private var closed = false
    fun close() {
        if (closed) return
        closed = true
        endNativeTouchGesture()
        mainHandler.removeCallbacksAndMessages(null)
        webView.clear()
    }

    fun isClosed(): Boolean = closed

    @JavascriptInterface
    fun documentReady() {
        if (closed) return
        mainHandler.post { if (!closed) onDocumentReady() }
    }

    /**
     * Markdown 文档里的双击转发：WebView 会消费落在其上的触摸，宿主列表的
     * 双击判定（Final pass isConsumed 检查）永远不通过，沉浸三栏因此无法在
     * 长文气泡上双击唤出。文档侧把非交互双击转到这里，交互元素（链接/按钮）
     * 的点击不上报。
     */
    @JavascriptInterface
    fun onMarkdownDoubleTap() {
        if (closed) return
        mainHandler.post { if (!closed) runtime.onDoubleTap() }
    }

    private var lastVariablesJson: String? = null
    fun updateRuntime(value: TavernMessageRuntime) {
        if (closed) return
        check(runtime.token == value.token && runtime.messageId == value.messageId && runtime.segmentIndex == value.segmentIndex) {
            "Frontend runtime ownership changed without replacing document"
        }
        runtime = value
        if (!value.compat.helper) return
        val variables = runCatching { value.variablesJson() }.getOrNull() ?: return
        if (variables != lastVariablesJson) {
            lastVariablesJson = variables
            webView.get()?.evaluateJavascript("window.__tellevStateChanged?.()", null)
        }
    }

    fun shouldLoad(html: String): Boolean = loadTracker.shouldLoad(html, runtime.allowContentUpdates)

    fun beginNativeTouchGesture() {
        if (closed) return
        nestedScrollGesture = false
        nativeTouchActive = true
        runtime.onScrollStart()
    }

    private var nativeTouchActive = false
    fun endNativeTouchGesture() {
        if (!nativeTouchActive) return
        nativeTouchActive = false
        runtime.onScrollEnd()
    }

    fun hasNestedScrollGesture(): Boolean = nestedScrollGesture

    @JavascriptInterface
    fun setNestedScrollGesture(active: Boolean) {
        if (!closed) nestedScrollGesture = active
    }

    @JavascriptInterface
    fun forwardBoundaryDrag(chatScrollDelta: Double) {
        if (closed || !chatScrollDelta.isFinite() || chatScrollDelta == 0.0) return
        mainHandler.post { if (!closed) onBoundaryDrag(chatScrollDelta.toFloat()) }
    }

    fun dispatchDocumentBoundaryDrag(chatScrollDelta: Float) {
        if (!closed && chatScrollDelta != 0f) onBoundaryDrag(chatScrollDelta)
    }

    @JavascriptInterface
    fun forwardBoundaryFling(velocity: Double) {
        if (closed || !velocity.isFinite()) return
        mainHandler.post { if (!closed) runtime.onBoundaryFling(velocity.toFloat()) }
    }

    fun dispatchBoundaryFling(velocity: Float) {
        if (!closed) runtime.onBoundaryFling(velocity)
    }

    @JavascriptInterface
    fun resize(height: Int) {
        if (closed || height <= 0) return
        // JS filters physical-pixel jitter; here only suppress exact duplicates.
        if (height == lastDeliveredHeight) return
        lastDeliveredHeight = height
        mainHandler.post { if (!closed) onHeightChanged(height) }
    }

    @JavascriptInterface
    fun getAllVariables(): String =
        if (closed || !runtime.compat.helper) "{}" else runtime.variablesJson()

    @JavascriptInterface
    fun readVariables(payload: String): String = if (closed || !runtime.compat.helper) "{\"ok\":false,\"error\":\"Page retired\"}"
        else runtime.readVariables?.invoke(payload) ?: "null"

    @JavascriptInterface
    fun getCurrentMessageId(): Int = if (closed) -1 else runtime.messageIndex

    /**
     * Composer draft, read synchronously by the message document's
     * `#send_textarea` shim: frontends that fill the input read `value` back to
     * append to it (思客大调查 answers pile up in one draft).
     *
     * The draft is Compose state owned by the chat screen, so the read has to
     * happen on the main thread. The WebView's JS thread waits for that hop —
     * nothing on the main thread ever waits for JS on this WebView, so the two
     * cannot deadlock — and falls back to an empty draft if the main thread is
     * wedged past the timeout (the shim then keeps appending its own shadow).
     */
    @JavascriptInterface
    fun getInput(): String {
        if (closed || !runtime.compat.helper) return ""
        if (Looper.myLooper() == Looper.getMainLooper()) return runtime.currentInput()
        var draft = ""
        val latch = java.util.concurrent.CountDownLatch(1)
        val posted = mainHandler.post {
            if (!closed) draft = runtime.currentInput()
            latch.countDown()
        }
        if (posted) {
            runCatching { latch.await(INPUT_READ_TIMEOUT_MILLIS, java.util.concurrent.TimeUnit.MILLISECONDS) }
        }
        return draft
    }

    @JavascriptInterface
    fun getContext(): String = if (closed || !runtime.compat.st && !runtime.compat.helper) "{}" else runtime.contextJson()

    @JavascriptInterface
    fun getContextFields(payload: String): String {
        if (closed || !runtime.compat.st && !runtime.compat.helper) return "{}"
        val fields = kotlinx.serialization.json.Json.parseToJsonElement(payload).jsonArray
            .map { it.jsonPrimitive.content }.toSet()
        return runtime.contextFieldsJson?.invoke(fields) ?: kotlinx.serialization.json.JsonObject(
            kotlinx.serialization.json.Json.parseToJsonElement(runtime.contextJson()).jsonObject.filterKeys { it in fields },
        ).toString()
    }

    @JavascriptInterface
    fun request(requestId: String, operation: String, payloadJson: String) {
        if (closed) return
        val origin = runtime
        if (!origin.compat.helper) return
        mainHandler.post {
            if (closed) return@post
            origin.request(operation, payloadJson) { ok, responseJson ->
                mainHandler.post {
                    if (closed) return@post
                    val view = webView.get() ?: return@post
                    val idLiteral = org.json.JSONObject.quote(requestId)
                    val payloadLiteral = org.json.JSONObject.quote(responseJson)
                    view.evaluateJavascript(
                        "if(window.__tellevDocumentId===${org.json.JSONObject.quote(documentId)} && window.__tellevMessageResolve){" +
                            "window.__tellevMessageResolve($idLiteral,${if (ok) "true" else "false"},$payloadLiteral);}",
                        null,
                    )
                }
            }
        }
    }
}

internal object TavernPanelStats {
    @Volatile var enabled = false
    val creates = java.util.concurrent.atomic.AtomicInteger()
    val loads = java.util.concurrent.atomic.AtomicInteger()
    val releases = java.util.concurrent.atomic.AtomicInteger()
}

/** A reusable shell; every navigation gets a new, permanently revocable bridge. */
internal class TavernPanelController(private val view: WebView) {
    var bridge: TavernMessageBridge? = null
        private set
    private var runtime: TavernMessageRuntime? = null
    private var loadedHtml: String? = null
    private var markdownStyleSignature: String? = null
    private var pendingMarkdownHtml: String? = null
    private var documentReady = false
    private var interfaceName: String? = null
    private var url: String? = null
    private var heightChanged: (Int) -> Unit = {}
    private var boundaryDrag: (Float) -> Unit = {}
    private var viewportHeight = 0

    fun bind(value: TavernMessageRuntime, html: String, maxHeight: Int,
             onHeight: (Int) -> Unit, onDrag: (Float) -> Unit) {
        val ownerChanged = runtime?.let {
            it.token != value.token || it.messageId != value.messageId || it.segmentIndex != value.segmentIndex || it.messageIndex != value.messageIndex
        } ?: true
        val contentChanged = loadedHtml != html && value.allowContentUpdates
        val markdown = if (ownerChanged || contentChanged) parseLightweightMarkdownDocument(html) else null
        if (ownerChanged || (contentChanged &&
                !canUpdateMarkdownInPlace(ownerChanged, value.allowContentUpdates, markdownStyleSignature, markdown))) {
            retire()
            runtime = value
            heightChanged = onHeight
            boundaryDrag = onDrag
            viewportHeight = maxHeight
            val id = nextDocument.incrementAndGet().toString()
            val name = "__tellevNative_$id"
            val next = TavernMessageBridge({ heightChanged(it) }, { boundaryDrag(it) }, value, id) {
                if (bridge?.documentId == id) onDocumentReady()
            }
            bridge = next
            interfaceName = name
            loadedHtml = html
            markdownStyleSignature = markdown?.styleSignature
            url = "https://message.tellev.local/?document=$id"
            next.attach(view)
            view.addJavascriptInterface(next, name)
            val markdownFlag = if (markdown != null) "window.__tellevMarkdown=true;" else ""
            val aliases = "<script>window.__tellevDocumentId='$id';window.TellevMessage=window.$name;window.TellevBridge=window.$name;" +
                markdownFlag + "document.addEventListener('DOMContentLoaded',function(){window.$name.documentReady();},{once:true});</script>"
            val head = Regex("""<head(?:\s[^>]*)?>""", RegexOption.IGNORE_CASE).find(html)
            val document = if (head != null) html.replaceRange(head.range, head.value + aliases) else aliases + html
            if (TavernPanelStats.enabled) TavernPanelStats.loads.incrementAndGet()
            view.loadDataWithBaseURL(url, document, "text/html", "UTF-8", null)
        } else {
            runtime = value
            heightChanged = onHeight
            boundaryDrag = onDrag
            if (viewportHeight != maxHeight) {
                viewportHeight = maxHeight
                installLayout()
            }
            if (contentChanged && markdown != null) {
                loadedHtml = html
                if (documentReady) updateMarkdown(markdown.innerHtml)
                else pendingMarkdownHtml = markdown.innerHtml
            }
        }
        bridge?.updateRuntime(value)
    }

    fun pageFinished() {
        val page = bridge ?: return
        view.post {
            if (page !== bridge || page.isClosed()) return@post
            if (documentReady || markdownStyleSignature == null) {
                installLayout()
            } else {
                // A late about:blank callback must not consume the pending Markdown frame.
                view.evaluateJavascript(
                    "window.__tellevDocumentId === '${page.documentId}' && document.readyState !== 'loading'",
                ) { ready ->
                    if (ready == "true" && page === bridge && !documentReady) onDocumentReady()
                }
            }
        }
    }

    private fun onDocumentReady() {
        documentReady = true
        installLayout()
        pendingMarkdownHtml?.let(::updateMarkdown)
        pendingMarkdownHtml = null
    }

    private fun updateMarkdown(innerHtml: String) {
        val page = bridge ?: return
        val quotedHtml = org.json.JSONObject.quote(innerHtml)
        view.evaluateJavascript(
            """
                if (window.__tellevDocumentId === '${page.documentId}') {
                    var root = document.getElementById('tellev-md-root');
                    if (root) {
                        root.innerHTML = $quotedHtml;
                        window.__tellevPostHeightNow && window.__tellevPostHeightNow();
                    }
                }
            """.trimIndent(),
            null,
        )
    }

    private fun installLayout() {
        val page = bridge ?: return
        val script = tavernMessageLayoutScript(viewportHeight) + ";" + tavernResizeScript() + ";" + tavernTapScript()
        // loadDataWithBaseURL callbacks need not preserve the base URL. The document
        // itself supplies the identity; late blank/old callbacks cannot reset it.
        view.evaluateJavascript(tavernPanelInstallScript(page.documentId, viewportHeight, script), null)
    }

    fun retire() {
        val old = bridge
        old?.close()
        if (old != null) runtime?.sizes?.remove(old)
        bridge = null
        runtime = null
        heightChanged = {}
        boundaryDrag = {}
        loadedHtml = null
        markdownStyleSignature = null
        pendingMarkdownHtml = null
        documentReady = false
        url = null
        view.stopLoading()
        interfaceName?.let(view::removeJavascriptInterface)
        interfaceName = null
        view.scrollTo(0, 0)
        view.loadUrl("about:blank")
        view.parent?.requestDisallowInterceptTouchEvent(false)
    }

    companion object { private val nextDocument = java.util.concurrent.atomic.AtomicLong() }
}

@Composable
internal fun PendingMessagePanel(maxHeight: Dp, runtime: TavernMessageRuntime) {
    val density = LocalDensity.current
    val key = PanelSizeKey("bubble:${runtime.messageId}", "estimate", 0, density.density, density.fontScale, "")
    val cached = runtime.sizes?.get(key)
    Box(Modifier.fillMaxWidth().height(if (cached == null) maxHeight else with(density) { cached.toDp() })) {
        Text(stringResource(R.string.chat_render_pending), Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun TavernHtmlPanel(
    html: String,
    availableMaxHeight: Dp,
    dialogueQuoteColor: String? = null,
    baseFontSizePx: Int? = null,
    tavernRuntime: TavernMessageRuntime,
    onBoundaryDrag: (Float) -> Unit,
) {
    if (tavernRuntime.token == null) return
    androidx.compose.runtime.key(tavernRuntime.token, tavernRuntime.compat) {
        val themeOnSurface = MaterialTheme.colorScheme.onSurface.toCssHex()
        val themeColors = mapOf(
            "SmartThemeBlurTintColor" to MaterialTheme.colorScheme.surface.toCssHex(),
            "SmartThemeChatTintColor" to MaterialTheme.colorScheme.surface.toCssHex(),
            "SmartThemeBorderColor" to MaterialTheme.colorScheme.outlineVariant.toCssHex(),
            "SmartThemeEmColor" to MaterialTheme.colorScheme.primary.toCssHex(),
            "SmartThemeQuoteColor" to (dialogueQuoteColor ?: MaterialTheme.colorScheme.primary.toCssHex()),
            "SmartThemeShadowColor" to "rgba(0, 0, 0, 0.2)",
        )
        val latestHtml = remember(html, themeOnSurface, dialogueQuoteColor, baseFontSizePx, themeColors) {
            wrapTavernHtml(html, themeOnSurface, dialogueQuoteColor, baseFontSizePx, themeColors, tavernRuntime.compat)
        }
        var lastDisplayedHtml by remember(tavernRuntime.messageId, tavernRuntime.segmentIndex) { mutableStateOf(latestHtml) }
        val wrappedHtml = if (tavernRuntime.allowContentUpdates) latestHtml else lastDisplayedHtml
        SideEffect { lastDisplayedHtml = wrappedHtml }
        val density = LocalDensity.current
        val configuration = LocalConfiguration.current
        val availablePanelHeight = remember(configuration.screenHeightDp, availableMaxHeight) {
            val screenBound = (configuration.screenHeightDp.dp * 0.92f)
                .coerceAtLeast(420.dp)
                .coerceAtMost(1120.dp)
            val viewportBound = if (availableMaxHeight > 0.dp) availableMaxHeight else screenBound
            minOf(screenBound, viewportBound).coerceAtLeast(180.dp)
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
        val contentVersion = remember(wrappedHtml) {
            java.security.MessageDigest.getInstance("SHA-256").digest(wrappedHtml.toByteArray()).joinToString("") { "%02x".format(it) }
        }
        val layout = rememberCardLayout(
            remember(wrappedHtml) { isViewportDependentHtml(wrappedHtml) },
            availablePanelHeight.value.toInt(), maxWidth.value.toInt(),
        )
        val maxPanelHeight = layout.maxHeightDp.dp
        val capPx = with(density) { maxPanelHeight.roundToPx() }
        // 界面型卡片（视口单位 / position:fixed）需要确定的视口高度才能排版，
        // 面板高度保持封顶，超出的内容在面板内滚动。纯内容卡片（美化块、选项框、
        // Markdown 长文）没有视口依赖，封顶只会把内容关进固定窗口里内滚——高度
        // 随内容展开，由外层聊天列表整体滚动。
        val viewportDependent = layout.viewport
        val heightCeiling = if (viewportDependent) capPx else Int.MAX_VALUE
        // A 100vh page measured with the keyboard open cannot grow again if
        // the smaller measurement becomes its initial viewport after dismissal.
        val sizeKey = PanelSizeKey("${tavernRuntime.messageId}:${tavernRuntime.segmentIndex}", contentVersion,
            constraints.maxWidth, density.density, density.fontScale, themeOnSurface,
            viewportHeightPx = if (viewportDependent) capPx else null)
        val heightKey = remember(wrappedHtml, sizeKey) {
            parseLightweightMarkdownDocument(wrappedHtml)?.let { sizeKey.copy(contentVersion = it.styleSignature) }
                ?: sizeKey
        }
        var displayedHeightPx by remember(heightKey, tavernRuntime.messageIndex) {
            mutableIntStateOf((tavernRuntime.sizes?.get(sizeKey) ?: capPx).coerceIn(1, heightCeiling))
        }
        val panelHeight = with(density) { displayedHeightPx.toDp() }

        AndroidView(
            modifier = Modifier
                .fillMaxWidth()
                .height(panelHeight),
            factory = { context ->
                WebView(context).apply {
                    // WebView treats WRAP_CONTENT as a zero-height CSS viewport even
                    // under exact Compose constraints. Use the panel's measured size
                    // from the first layout, before the page reports its own height.
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    if (TavernPanelStats.enabled) TavernPanelStats.creates.incrementAndGet()
                    val controller = TavernPanelController(this)
                    tag = controller
                    setBackgroundColor(Color.TRANSPARENT)
                    isVerticalScrollBarEnabled = true
                    isHorizontalScrollBarEnabled = true
                    overScrollMode = WebView.OVER_SCROLL_IF_CONTENT_SCROLLS
                    var lastTouchY = 0f
                    var velocityTracker: VelocityTracker? = null
                    var forwardedLastMove = false
                    val touchConfig = ViewConfiguration.get(context)
                    setOnTouchListener { view, event ->
                        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                            velocityTracker?.recycle()
                            velocityTracker = VelocityTracker.obtain()
                            forwardedLastMove = false
                        }
                        // Velocity must use the same screen coordinates as boundary deltas.
                        val sample = MotionEvent.obtain(event)
                        sample.offsetLocation(event.rawX - event.x, event.rawY - event.y)
                        velocityTracker?.addMovement(sample)
                        sample.recycle()
                        when (event.actionMasked) {
                            MotionEvent.ACTION_DOWN -> {
                                lastTouchY = event.rawY
                                (view.tag as? TavernPanelController)?.bridge?.beginNativeTouchGesture()
                                // 先假定由 WebView 接管手势；MOVE 时若 WebView 在该方向上
                                // 没有可滚动内容，再把拦截权交还给外层聊天列表。
                                view.parent?.requestDisallowInterceptTouchEvent(true)
                            }
                            MotionEvent.ACTION_MOVE -> {
                                forwardedLastMove = false
                                // The list moves this WebView during a boundary drag.
                                // Local y would count that movement again on the next event.
                                val dy = event.rawY - lastTouchY
                                lastTouchY = event.rawY
                                val bridge = (view.tag as? TavernPanelController)?.bridge
                                // Element-level scrollers (for example a card's
                                // `.screen.active`) are invisible to
                                // WebView.canScrollVertically(). JavaScript owns
                                // those gestures and forwards only edge deltas.
                                if (bridge?.hasNestedScrollGesture() == true) {
                                    return@setOnTouchListener false
                                }
                                val canScrollInDirection = when {
                                    dy > 0 -> view.canScrollVertically(-1)
                                    dy < 0 -> view.canScrollVertically(1)
                                    else -> true
                                }
                                if (shouldForwardWebViewDragToChat(
                                        canScrollInDirection = canScrollInDirection,
                                    )
                                ) {
                                    // Compose LazyColumn cannot reliably take over a
                                    // gesture after an Android WebView has started it.
                                    // Keep receiving MOVE events and forward every
                                    // boundary delta explicitly; release on UP/CANCEL.
                                    view.parent?.requestDisallowInterceptTouchEvent(true)
                                    val chatScrollDelta = chatScrollDeltaAtWebViewEdge(
                                        canScrollInDirection = canScrollInDirection,
                                        fingerDeltaY = dy,
                                    )
                                    bridge?.dispatchDocumentBoundaryDrag(chatScrollDelta)
                                    forwardedLastMove = chatScrollDelta != 0f
                                }
                            }
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                val bridge = (view.tag as? TavernPanelController)?.bridge
                                if (event.actionMasked == MotionEvent.ACTION_UP && forwardedLastMove &&
                                    bridge?.hasNestedScrollGesture() != true) {
                                    velocityTracker?.computeCurrentVelocity(1000, touchConfig.scaledMaximumFlingVelocity.toFloat())
                                    val velocity = -(velocityTracker?.yVelocity ?: 0f)
                                    if (kotlin.math.abs(velocity) >= touchConfig.scaledMinimumFlingVelocity) {
                                        bridge?.dispatchBoundaryFling(velocity)
                                    }
                                }
                                velocityTracker?.recycle()
                                velocityTracker = null
                                bridge?.endNativeTouchGesture()
                                view.parent?.requestDisallowInterceptTouchEvent(false)
                            }
                        }
                        false
                    }
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.allowFileAccessFromFileURLs = false
                    settings.allowUniversalAccessFromFileURLs = false
                    settings.loadWithOverviewMode = false
                    settings.useWideViewPort = false
                    settings.textZoom = 100
                    webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(view: WebView, request: android.webkit.WebResourceRequest): android.webkit.WebResourceResponse? =
                            app.tellev.core.extension.CompatAssets.intercept(context, request.url.toString(), tavernRuntime.compat.nativeMvu)
                        override fun onPageFinished(view: WebView, url: String?) {
                            (view.tag as? TavernPanelController)?.pageFinished()
                        }
                    }
                }
            },
            onReset = { webView -> (webView.tag as? TavernPanelController)?.retire() },
            onRelease = { webView ->
                (webView.tag as? TavernPanelController)?.retire()
                if (TavernPanelStats.enabled) TavernPanelStats.releases.incrementAndGet()
                webView.destroy()
            },
            update = { webView ->
                val controller = webView.tag as TavernPanelController
                controller.bind(tavernRuntime, wrappedHtml, with(density) { maxPanelHeight.toPx() / density.density }.toInt(),
                    onHeight = { height ->
                        val rawHeight = (height * density.density).toInt().coerceAtLeast(1)
                        tavernRuntime.sizes?.record(sizeKey, rawHeight)
                        val effective = rawHeight.coerceAtMost(heightCeiling)
                        val apply = { if (kotlin.math.abs(effective - displayedHeightPx) >= 2) displayedHeightPx = effective }
                        val binding = controller.bridge
                        if (binding != null && tavernRuntime.sizes != null) tavernRuntime.sizes.deliver(binding, apply) else apply()
                    }, onDrag = onBoundaryDrag)
            },
        )
        }
    }
}

internal fun tavernPanelInstallScript(documentId: String, viewportHeight: Int, script: String): String {
    val quotedId = org.json.JSONObject.quote(documentId)
    return """
        if (window.__tellevDocumentId === $quotedId && document.readyState !== 'loading' &&
            window.__tellevLayoutInstalledHeight !== $viewportHeight) {
            window.__tellevLayoutInstalledHeight = $viewportHeight;
            $script
        }
    """.trimIndent()
}

private val viewportUnitRegex = Regex("""\d(?:[\d.]*\s*)(?:vmin|vmax|dvh|svh|lvh|dvw|svw|lvw|vh|vw)\b""")
private val fixedPositionRegex = Regex("""position\s*:\s*fixed""", RegexOption.IGNORE_CASE)

/**
 * 「界面型」卡片判定：CSS 用到视口单位（vh/vw/dvh…）或 position:fixed 的卡片
 * 依赖确定的视口高度排版（手机壳、整屏界面），面板必须保持封顶的视口；其余
 * 视为「内容型」卡片，高度随内容展开。JS 把 root 高度设成 innerHeight 的卡片
 * 两种模式表现一致（内容高 ≈ 视口高，永远碰不到封顶），无需特判。
 */
internal fun isViewportDependentHtml(html: String): Boolean =
    fixedPositionRegex.containsMatchIn(html) || viewportUnitRegex.containsMatchIn(html)

internal fun androidx.compose.ui.graphics.Color.toCssHex(): String =
    "#%06X".format(0xFFFFFF and toArgb())

private val markdownCompatMarkers = listOf("<html", "<head", "<body", "<script", "<iframe", "javascript:", "send_textarea")
private val inlineMarkdownEvent = Regex("""\bon[a-z]+\s*=""", RegexOption.IGNORE_CASE)
private const val MARKDOWN_HEAD = "<!doctype html>\n<html>\n<head>\n"
private const val MARKDOWN_START = "\n</head>\n<div id=\"tellev-md-root\"><!--TELLEV_MD_START-->"
private const val MARKDOWN_END = "<!--TELLEV_MD_END--></div>\n</html>"

internal fun isLightweightMarkdownHtml(html: String, baseFontSizePx: Int?): Boolean =
    baseFontSizePx != null && markdownCompatMarkers.none { html.contains(it, ignoreCase = true) } &&
        !inlineMarkdownEvent.containsMatchIn(html)

internal data class LightweightMarkdownDocument(val styleSignature: String, val innerHtml: String)

internal fun parseLightweightMarkdownDocument(html: String): LightweightMarkdownDocument? {
    if (!html.startsWith(MARKDOWN_HEAD) || !html.endsWith(MARKDOWN_END)) return null
    val bodyMarker = html.indexOf(MARKDOWN_START, MARKDOWN_HEAD.length)
    if (bodyMarker == -1) return null
    val styleSignature = html.substring(MARKDOWN_HEAD.length, bodyMarker)
    if (styleSignature.contains("<script", ignoreCase = true)) return null
    val bodyStart = bodyMarker + MARKDOWN_START.length
    val bodyEnd = html.length - MARKDOWN_END.length
    if (bodyStart > bodyEnd) return null
    return LightweightMarkdownDocument(styleSignature, html.substring(bodyStart, bodyEnd))
}

internal fun canUpdateMarkdownInPlace(
    ownerChanged: Boolean,
    allowContentUpdates: Boolean,
    loadedStyleSignature: String?,
    incoming: LightweightMarkdownDocument?,
): Boolean = !ownerChanged && allowContentUpdates && incoming != null &&
    incoming.styleSignature == loadedStyleSignature

internal fun wrapTavernHtml(
    html: String,
    themeOnSurface: String,
    dialogueQuoteColor: String? = null,
    baseFontSizePx: Int? = null,
    themeColors: Map<String, String> = emptyMap(),
    compat: MessageCompatPolicy = MessageCompatPolicy(),
): String {
    // Tavern fragments inherit these from the host page. Keep authored styles
    // after our defaults so explicit card themes can still override them.
    val themeVariables = (mapOf("SmartThemeBodyColor" to themeOnSurface) + themeColors)
        .entries.joinToString("\n") { (name, value) -> "--$name: $value;" }
    val dialogueQuoteCss = dialogueQuoteColor?.let { color ->
        "q { color: $color; } q::before, q::after { content: none; }"
    }.orEmpty()
    // Only Markdown message bodies pass a size. Authored frontend cards keep their own CSS.
    val fontSizeCss = baseFontSizePx?.let { "body { font-size: ${it.coerceIn(14, 20)}px; }" }.orEmpty()
    val scripts = if (compat.helper) {
        """
        <script src="https://extensions.tellev.local/compat/globals.js"></script>
        <script src="https://extensions.tellev.local/compat/message-host.js"></script>
        <script src="https://extensions.tellev.local/compat/chat.js"></script>
        <script src="https://extensions.tellev.local/compat/message.js"></script>
        ${if (compat.st) "" else "<script>delete window.SillyTavern;</script>"}
        ${if (compat.mvuEnabled) "" else "<script>delete window.Mvu;</script>"}
        """
    } else if (compat.st) {
        "<script>window.SillyTavern={getContext:()=>JSON.parse(window.TellevMessage.getContext())};</script>"
    } else ""
    val hostHead = """
        <meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no">
        <link rel="stylesheet" href="https://extensions.tellev.local/fontawesome/icons.css">
        $scripts
        <style id="tellev-host-style">
            :root {
                $themeVariables
            }
            html, body {
                width: 100%;
                min-width: 0;
                margin: 0;
                padding: 0;
                background: transparent;
                color: $themeOnSurface;
                overflow-x: hidden;
            }
            * {
                box-sizing: border-box;
            }
            img, video, canvas, iframe, table { max-width: 100%; }
            /* Android WebView can paint stale or missing tiles behind filtered
               controls when the document scrolls. Keep ordinary filters intact. */
            html[data-tellev-scrollable] body * {
                -webkit-backdrop-filter: none !important;
                backdrop-filter: none !important;
            }
            body {
                overflow-y: auto !important;
                overflow-x: hidden !important;
                /* 正文里单个超长未断词（URL、base64）也只在这一层折行，
                   否则它会撑破气泡后被根级 overflow-x:hidden 整段裁掉。 */
                overflow-wrap: break-word;
            }
            /* 代码块按原样保留缩进与不换行，长行改成块内横向滚动。根级的
               overflow-x:hidden 会裁掉逃出视口的内容，只有把 pre 自身做成
               滚动容器，右侧那截字才划得回来。刻意不用 pre-wrap：
               card 输出的对齐排版（状态栏、群聊记录这类）一换行就散架，
               那类兼容问题比这次的裁切更难收场。 */
            pre {
                max-width: 100%;
                overflow-x: auto;
                overflow-wrap: normal;
                white-space: pre;
            }
            $dialogueQuoteCss
            $fontSizeCss
        </style>
    """.trimIndent()

    if (isLightweightMarkdownHtml(html, baseFontSizePx)) {
        val styleStart = hostHead.lastIndexOf('\n', hostHead.indexOf("<style id=\"tellev-host-style\">"))
        val lightweightHead = hostHead.substringBefore('\n') + hostHead.substring(styleStart)
        return MARKDOWN_HEAD + lightweightHead + MARKDOWN_START + html + MARKDOWN_END
    }

    if (html.contains("<html", ignoreCase = true)) {
        val head = Regex("""<head(?:\s[^>]*)?>""", RegexOption.IGNORE_CASE).find(html)
        if (head != null) {
            return html.replaceRange(head.range, "${head.value}\n$hostHead")
        }
        val match = Regex("""<html([^>]*)>""", RegexOption.IGNORE_CASE).find(html)
        return if (match == null) {
            "<html><head>$hostHead</head>$html</html>"
        } else {
            val replacement = "<html${match.groupValues[1]}>\n<head>\n$hostHead\n</head>"
            html.replaceRange(match.range, replacement)
        }
    }

    return """
        <!doctype html>
        <html>
        <head>
            $hostHead
        </head>
        $html
        </html>
    """.trimIndent()
}

internal fun tavernResizeScript(): String = """
    (function() {
        var lastPostedHeight = 0;
        var scheduled = false;
        var debounceTimer = 0;
        var markdownRoot = window.__tellevMarkdown && document.getElementById('tellev-md-root');
        function pageHeight() {
            var body = document.body;
            if (!body) return 1;
            if (markdownRoot) {
                var root = markdownRoot.getBoundingClientRect();
                return Math.max(1, Math.ceil(root.top - body.getBoundingClientRect().top +
                    Math.max(root.height, markdownRoot.scrollHeight)));
            }
            // Root scrollHeight is at least the viewport height, even after collapse.
            // Measure rendered content boxes instead, so a panel can shrink again.
            var bounds = body.getBoundingClientRect();
            var height = body.offsetHeight || bounds.height || 0;
            Array.prototype.forEach.call(body.children, function(child) {
                var style = window.getComputedStyle(child);
                if (style.display === 'none' || style.position === 'fixed') return;
                var rect = child.getBoundingClientRect();
                height = Math.max(height, rect.bottom - bounds.top + (parseFloat(style.marginBottom) || 0));
            });
            return Math.max(1, Math.ceil(height));
        }
        function updateScrollEffects() {
            // Update before paint, independently of the debounced native resize.
            var root = document.scrollingElement;
            if (!markdownRoot && root) {
                document.documentElement.toggleAttribute('data-tellev-scrollable',
                    root.scrollHeight > window.innerHeight + 1);
            }
        }
        function postHeightNow() {
            scheduled = false;
            var h = pageHeight();
            updateScrollEffects();
            if (lastPostedHeight !== 0 && Math.abs(h - lastPostedHeight) * (window.devicePixelRatio || 1) < 2) return;
            lastPostedHeight = h;
            if (window.TellevBridge && window.TellevBridge.resize) {
                window.TellevBridge.resize(h);
            }
        }
        window.__tellevPostHeightNow = postHeightNow;
        function postHeight() {
            if (scheduled) return;
            scheduled = true;
            var flush = function() {
                clearTimeout(debounceTimer);
                debounceTimer = setTimeout(postHeightNow, 150);
            };
            if (window.requestAnimationFrame) {
                window.requestAnimationFrame(flush);
            } else {
                flush();
            }
        }
        if (!window.__tellevResizeInstalled) {
            window.__tellevResizeInstalled = true;
            window.addEventListener('load', postHeight);
            window.addEventListener('resize', function() {
                updateScrollEffects();
                postHeight();
            });
            document.addEventListener('toggle', function() {
                requestAnimationFrame(postHeight);
                setTimeout(postHeight, 80);
            }, true);
            if (window.ResizeObserver) {
                var observer = new ResizeObserver(function() {
                    updateScrollEffects();
                    postHeight();
                });
                observer.observe(document.documentElement);
                if (document.body) observer.observe(document.body);
                if (markdownRoot) observer.observe(markdownRoot);
            }
            setTimeout(postHeight, 50);
            setTimeout(postHeight, 250);
            setTimeout(postHeight, 1000);
        }
        postHeightNow();
    })();
""".trimIndent()

/**
 * 只在轻量 Markdown 文档（window.__tellevMarkdown）安装：捕获阶段的 click
 * 监听把非交互区域的双击经桥回传宿主。双击判定在文档侧做——桥回传的每一次
 * 调用宿主都会当双击处理，单击转发会把沉浸切换退化成单击切换。交互元素
 * （链接、按钮、表单控件）的点击不参与计时，不劫持文档自身的交互。
 */
internal fun tavernTapScript(): String = """
    (function() {
        if (!window.__tellevMarkdown || window.__tellevTapInstalled) return;
        window.__tellevTapInstalled = true;
        var lastTapTime = 0;
        document.addEventListener('click', function(event) {
            var target = event.target;
            if (target && target.closest && target.closest(
                'a,button,input,textarea,select,option,label,summary,[role="button"],[onclick]')) {
                lastTapTime = 0;
                return;
            }
            var now = Date.now();
            if (now - lastTapTime <= 300) {
                lastTapTime = 0;
                if (window.TellevBridge && window.TellevBridge.onMarkdownDoubleTap) {
                    window.TellevBridge.onMarkdownDoubleTap();
                }
            } else {
                lastTapTime = now;
            }
        }, true);
    })();
""".trimIndent()

@Composable
internal fun HtmlSwipeControls(
    currentIndex: Int,
    totalSwipes: Int,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp, start = 8.dp, end = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onPrevious, modifier = Modifier.size(36.dp)) {
            Icon(
                Icons.Default.KeyboardArrowLeft,
                contentDescription = stringResource(R.string.chat_previous_page),
            )
        }
        Text(
            text = "${currentIndex + 1}/$totalSwipes",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        IconButton(onClick = onNext, modifier = Modifier.size(36.dp)) {
            Icon(
                Icons.Default.KeyboardArrowRight,
                contentDescription = stringResource(R.string.chat_next_page),
            )
        }
    }
}
