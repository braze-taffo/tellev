package app.tellev

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import app.tellev.core.extension.CompatAssets
import app.tellev.core.extension.RuntimeToken
import app.tellev.core.model.MessageReasoning
import app.tellev.core.model.MessageRole
import app.tellev.core.storage.CharacterImporter
import app.tellev.feature.chat.*
import app.tellev.ui.theme.TellevTheme
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.Before
import org.junit.After
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

class TavernScrollRegressionTest {
    @Before fun enableMetrics() { TavernPanelStats.enabled = true }
    @After fun disableMetrics() { TavernPanelStats.enabled = false }
    private fun activity(): MainActivity {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        check(instrumentation.targetContext.packageName.endsWith(".mvuvalidation"))
        return instrumentation.startActivitySync(Intent(instrumentation.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
    }
    private fun runtime(id: String, effects: AtomicInteger = AtomicInteger()) = TavernMessageRuntime(
        RuntimeToken("scroll-test", 1, "test"), 0, { "{}" }, { "{}" },
        { _, _, callback -> effects.incrementAndGet(); callback(true, "{}") }, messageId = id,
    )

    private fun largeFrontendInputs(): RenderInputs {
        // Larger than the renderer's 4 MiB UTF-16 environment cache.
        val padding = "x".repeat(2 * 1024 * 1024)
        val card = CharacterImporter().importFromJson("""{"name":"fixture","extensions":{"regex_scripts":[
            {"findRegex":"<start/>","placement":[2],"markdownOnly":true,
             "replaceString":"~~~\n<head></head><body><main></main><script>/*$padding*/const root = document.querySelector('main'); if (root &amp;&amp; (3 &amp; 1)) root.appendChild(document.createElement('input'));</script></body>\n~~~"}
        ]}}""")
        return RenderInputs(MessageReasoning.Parts("<start/>"), MessageRole.Character, card, null, "U", 0, false)
    }

    @Test fun cancelledLargeFrontendReleasesPreparedEnvironment() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".mvuvalidation"))
        MessageRenderProcess.configure(context)
        val input = largeFrontendInputs()
        val token = RenderCancellation()
        val directory = context.cacheDir.resolve("message-render")
        fun largeFiles() = directory.listFiles().orEmpty().filter { it.extension == "env" && it.length() > 4L * 1024 * 1024 }
        assertThrows(InterruptedException::class.java) {
            MessageRenderProcess.withPrepared(input, token) {
                assertEquals(1, largeFiles().size)
                token.cancel()
                MessageRenderProcess.render(input)
            }
        }
        assertTrue(largeFiles().isEmpty())
    }

    @Test fun largeFencedRegexFrontendMountsInteractiveControls() = runBlocking {
        val activity = activity()
        val id = UUID.randomUUID().toString()
        val inputs = largeFrontendInputs()
        try {
            val state = ChatMessageRenderCache.computeStateAndAwait(inputs, id) {
                renderMessageParts(inputs.parts, inputs.role, inputs.character, null, "U", 0, false)
            }
            assertEquals(MessageRenderPhase.Ready, state.phase)
            withContext(Dispatchers.Main) { activity.setContent { TellevTheme {
                TavernMessageContent(state.segments, 400.dp, false, false, .6f, 16,
                    tavernRuntime = runtime(id), onHtmlBoundaryDrag = {})
            } } }
            val view = frame(activity)
            waitUntil { evaluate(view, "!!window.__tellevResizeInstalled") == "true" }
            assertEquals("true", evaluate(view, "!!document.querySelector('main input')"))
        } finally { withContext(Dispatchers.Main) { activity.finish() } }
    }

    @Test fun pendingHtmlIsNotLoadedAndFinalRegexFrontendRunsExactlyOnce() = runBlocking {
        val activity = activity()
        val release = CountDownLatch(1)
        val started = CountDownLatch(1)
        val effects = AtomicInteger()
        val id = UUID.randomUUID().toString()
        val source = """<html><body><div id="raw">raw</div><script>TellevMessage.request('effect','effect','{}')</script></body></html>"""
        val parts = MessageReasoning.Parts(body = source)
        val card = CharacterImporter().importFromJson("""{"name":"fixture","extensions":{"regex_scripts":[
            {"findRegex":"/raw/g","replaceString":"final","placement":[2],"markdownOnly":true}]}}""")
        val inputs = RenderInputs(parts, MessageRole.Character, card, null, "U", 0, false)
        val before = TavernPanelStats.loads.get()
        val created = TavernPanelStats.creates.get()
        try {
            withContext(Dispatchers.Main) {
                activity.setContent { TellevTheme {
                    val state by rememberRenderedSegments(inputs, id) {
                        started.countDown()
                        release.await()
                        renderMessageParts(parts, MessageRole.Character, card, null, "U", 0, false)
                    }
                    if (!state.hasDisplay) PendingMessagePanel(400.dp, runtime(id, effects))
                    else TavernMessageContent(state.segments, 400.dp, false, false, .6f, 16,
                        tavernRuntime = runtime(id, effects), onHtmlBoundaryDrag = {})
                } }
            }
            waitUntil { started.count == 0L }
            delay(80)
            assertEquals(created, TavernPanelStats.creates.get())
            assertEquals(before, TavernPanelStats.loads.get())
            assertEquals(0, effects.get())
            release.countDown()
            val view = frame(activity)
            waitUntil { evaluate(view, "!!document.getElementById('final')") == "true" }
            waitUntil { effects.get() == 1 }
            delay(200)
            assertEquals(before + 1, TavernPanelStats.loads.get())
            assertEquals(1, effects.get())
        } finally { release.countDown(); withContext(Dispatchers.Main) { activity.finish() } }
    }

    @Test fun viewportUnitsUseTheMeasuredChatPanelHeight() = runBlocking {
        val activity = activity()
        val available = mutableStateOf(360.dp)
        val page = runtime("viewport").copy(sizes = ChatPanelSizes())
        val html = """
            <style>
              body { min-height: 100vh; display: flex; align-items: center; }
              main { width: 100%; height: 90vh; display: flex; flex-direction: column; overflow: hidden; }
              section { flex: 1; overflow-y: auto; }
              button { height: 40px; flex: none; }
            </style>
            <main><section><div style="height: 800px"></div></section><button>Next</button></main>
        """.trimIndent()
        try {
            withContext(Dispatchers.Main) { activity.setContent { TellevTheme {
                TavernHtmlPanel(html, available.value, tavernRuntime = page, onBoundaryDrag = {})
            } } }
            val view = frame(activity)
            waitUntil { evaluate(view, "!!window.__tellevResizeInstalled") == "true" }
            // A correctly measured native view alone doesn't guarantee nonzero CSS vh units.
            val mainHeight = evaluate(view, "document.querySelector('main').getBoundingClientRect().height")
            assertEquals(324.0, mainHeight.toDouble(), 2.0)
            // Let the keyboard-sized viewport report its own height, then
            // restore the chat area without reloading the form.
            evaluate(view, "window.formState = 1")
            withContext(Dispatchers.Main) { available.value = 180.dp }
            waitUntil { evaluate(view, "innerHeight") == "180" }
            evaluate(view, "window.__tellevPostHeightNow()")
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            withContext(Dispatchers.Main) { available.value = 360.dp }
            waitUntil { evaluate(view, "innerHeight") == "360" }
            assertEquals("1", evaluate(view, "window.formState"))
            assertEquals("true", evaluate(view, """
                (() => {
                    const list = document.querySelector('section');
                    const button = document.querySelector('button');
                    const box = button.getBoundingClientRect();
                    return list.clientHeight > 0 && list.scrollHeight > list.clientHeight &&
                        document.elementFromPoint(box.left + box.width / 2, box.top + box.height / 2) === button;
                })()
            """.trimIndent()))
        } finally { withContext(Dispatchers.Main) { activity.finish() } }
    }

    @Test fun scrollingDocumentDropsBackdropBlurAndRestoresItAfterCollapse() = runBlocking {
        val activity = activity()
        val html = """
            <style>
              #page { height: 900px; backdrop-filter: blur(4px); }
              button { backdrop-filter: blur(2px); filter: brightness(0.9); }
              footer { position: fixed; bottom: 0; }
            </style>
            <div id="page"><button><i class="fa-solid fa-star"></i>Save</button></div>
            <footer>Footer</footer>
        """.trimIndent()
        try {
            withContext(Dispatchers.Main) { activity.setContent { TellevTheme {
                TavernHtmlPanel(html, 400.dp, tavernRuntime = runtime("scroll-blur"), onBoundaryDrag = {})
            } } }
            val view = frame(activity)
            val button = "getComputedStyle(document.querySelector('button'))"
            waitUntil { evaluate(view, "document.documentElement.hasAttribute('data-tellev-scrollable')") == "true" }
            assertEquals("\"none\"", evaluate(view, "$button.backdropFilter"))
            assertEquals("\"brightness(0.9)\"", evaluate(view, "$button.filter"))
            waitUntil { evaluate(view, """
                Array.from(document.fonts).some(f => f.family.includes('Font Awesome') && f.status === 'loaded')
                    && document.querySelector('i').offsetWidth > 0
            """.trimIndent()) == "true" }
            evaluate(view, "document.getElementById('page').style.height = '160px'")
            waitUntil { evaluate(view, "$button.backdropFilter") == "\"blur(2px)\"" }
        } finally { withContext(Dispatchers.Main) { activity.finish() } }
    }

    @Test fun bundledIconsStayAvailableWithoutEnablingMvu() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val base = "https://extensions.tellev.local/fontawesome/"
        for (name in listOf("fa-solid-900.woff2", "fa-regular-400.woff2", "fa-brands-400.woff2")) {
            val font = requireNotNull(CompatAssets.intercept(context, base + name, allowNativeMvu = false))
            assertEquals("font/woff2", font.mimeType)
            font.data.use { assertEquals("wOF2", String(it.readBytes(), 0, 4, Charsets.US_ASCII)) }
        }
        assertNull(CompatAssets.intercept(context, base + "other.woff2", allowNativeMvu = false))
        val script = "https://cdn.jsdelivr.net/gh/MagicalAstrogy/MagVarUpdate/artifact/bundle.js?v=1"
        val blocked = requireNotNull(CompatAssets.intercept(context, script, allowNativeMvu = false))
        assertEquals(403, blocked.statusCode)
        blocked.data.use { assertEquals(-1, it.read()) }
    }

    @Test fun rebindingClosesAllOldReadsAndRejectsOldCallbacks() = runBlocking {
        val activity = activity()
        val id = mutableStateOf("a")
        val effects = AtomicInteger()
        try {
            withContext(Dispatchers.Main) { activity.setContent { TellevTheme {
                TavernHtmlPanel("<html><body><div id='${id.value}'>${id.value}</div></body></html>", 400.dp,
                    tavernRuntime = runtime(id.value, effects), onBoundaryDrag = {})
            } } }
            val view = frame(activity)
            waitUntil { evaluate(view, "!!document.getElementById('a')") == "true" }
            val old = withContext(Dispatchers.Main) { (view.tag as TavernPanelController).bridge!! }
            withContext(Dispatchers.Main) { id.value = "b" }
            waitUntil { evaluate(view, "!!document.getElementById('b')") == "true" }
            assertTrue(old.isClosed())
            assertEquals("{}", old.getContext())
            assertEquals("{}", old.getAllVariables())
            assertEquals(-1, old.getCurrentMessageId())
            assertEquals("", old.getInput())
            old.request("late", "write", "{}")
            old.resize(9999)
            old.forwardBoundaryDrag(999.0)
            delay(150)
            assertEquals(0, effects.get())
            assertEquals("true", evaluate(view, "!!document.getElementById('b')"))
        } finally { withContext(Dispatchers.Main) { activity.finish() } }
    }

    @Test fun mixedLongHistoriesReuseShellsAndReleasePages() = runBlocking {
        for (count in listOf(50, 200, 1000)) {
            val activity = activity()
            var list: LazyListState? = null
            val creates = TavernPanelStats.creates.get()
            val releases = TavernPanelStats.releases.get()
            val sizes = ChatPanelSizes()
            try {
                withContext(Dispatchers.Main) { activity.setContent { TellevTheme {
                    list = rememberLazyListState()
                    LazyColumn(state = requireNotNull(list)) {
                        items((0 until count).toList(), key = { it }, contentType = { "message" }) { index ->
                            val segments = if (index % 3 == 0) listOf(TavernRenderSegment.Text("plain $index"))
                                else if (index % 3 == 1) listOf(TavernRenderSegment.Text("**markdown $index**"))
                                else listOf(TavernRenderSegment.Frontend("<html><body><div style='height:240px'>$index</div></body></html>"))
                            TavernMessageContent(segments, 300.dp, false, false, .6f, 16,
                                tavernRuntime = runtime("$count-$index").copy(messageIndex = index, sizes = sizes), onHtmlBoundaryDrag = {})
                        }
                    }
                } } }
                waitUntil { list != null }
                for (index in listOf(count - 1, count / 2, 0, count - 1, 0)) {
                    withContext(Dispatchers.Main) { requireNotNull(list).scrollToItem(index) }
                    delay(250)
                    assertTrue(withContext(Dispatchers.Main) { frames(activity.window.decorView).size } < 16)
                }
                assertTrue("native shells should be reused", TavernPanelStats.creates.get() - creates < 24)
            } finally {
                withContext(Dispatchers.Main) { activity.setContent { } }
                try {
                    waitUntil { TavernPanelStats.creates.get() - creates == TavernPanelStats.releases.get() - releases }
                } finally { withContext(Dispatchers.Main) { activity.finish() }; sizes.clear() }
            }
        }
    }

    private suspend fun frame(activity: MainActivity): WebView {
        var view: WebView? = null
        waitUntil { view = withContext(Dispatchers.Main) { frames(activity.window.decorView).singleOrNull() }; view != null }
        return requireNotNull(view)
    }
    private fun frames(view: View): List<WebView> = when (view) {
        is WebView -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { frames(view.getChildAt(it)) }
        else -> emptyList()
    }
    private suspend fun evaluate(view: WebView, script: String): String {
        val result = CompletableDeferred<String>()
        withContext(Dispatchers.Main) { view.evaluateJavascript(script) { result.complete(it) } }
        return withTimeout(5000) { result.await() }
    }
    private suspend fun waitUntil(predicate: suspend () -> Boolean) = withTimeout(15_000) {
        while (!predicate()) delay(10)
    }
}
