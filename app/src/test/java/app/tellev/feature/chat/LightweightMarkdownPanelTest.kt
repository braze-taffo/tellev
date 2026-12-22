package app.tellev.feature.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LightweightMarkdownPanelTest {
    @Test
    fun viewportDependentDetection() {
        // 内容型卡片：高度随内容展开。
        assertFalse(isViewportDependentHtml("<div class=\"dream-big-discuss-ui\"><details open>3 问</details></div>"))
        assertFalse(isViewportDependentHtml("<style>.a { margin: 12px; color: #ffcc00; }</style>"))
        // 界面型卡片：保持视口封顶。
        assertTrue(isViewportDependentHtml("<div style=\"height: 100vh\">手机壳</div>"))
        assertTrue(isViewportDependentHtml("<style>.screen { width: 50vw; }</style>"))
        assertTrue(isViewportDependentHtml("<style>.hud { position:fixed; top:0; }</style>"))
        assertTrue(isViewportDependentHtml("<div style=\"POSITION : FIXED\"></div>"))
    }

    @Test
    fun lightweightPathRequiresMarkdownWithoutCompatMarkers() {
        assertTrue(isLightweightMarkdownHtml("<pre>&lt;script&gt;</pre><q>对话</q>", 16))
        assertFalse(isLightweightMarkdownHtml("<p>frontend fragment</p>", null))
        for (html in listOf(
            "<HTML>", "<head>", "<body>", "<SCRIPT>", "<iframe>",
            "<a href='JavaScript:foo()'>link</a>", "<div id='send_textarea'>",
            "<img oNeRrOr \n = 'foo()'>",
        )) {
            assertFalse(html, isLightweightMarkdownHtml(html, 16))
        }
    }

    @Test
    fun lightweightShellPreservesHostStylesAndOmitsCompatScripts() {
        val body = "<p><q>你好</q></p>\n<pre>keep  spaces</pre>"
        val colors = mapOf("SmartThemeBlurTintColor" to "#222222")
        val markdown = wrapTavernHtml(body, "#eeeeee", "#abcdef", 18, colors)
        val frontend = wrapTavernHtml("<script>start()</script>$body", "#eeeeee", "#abcdef", 18, colors)
        fun hostStyle(document: String) = document.substringAfter("<style id=\"tellev-host-style\">")
            .substringBefore("</style>")

        assertTrue(markdown.contains("<div id=\"tellev-md-root\"><!--TELLEV_MD_START-->$body<!--TELLEV_MD_END--></div>"))
        assertTrue(markdown.contains("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no\">"))
        assertEquals(hostStyle(frontend), hostStyle(markdown))
        assertTrue(frontend.contains("/fontawesome/icons.css"))
        assertFalse(markdown.contains("/fontawesome/icons.css"))
        for (name in listOf("globals.js", "message-host.js", "chat.js", "message.js")) {
            assertTrue(frontend.contains("/compat/$name"))
            assertFalse(markdown.contains("/compat/$name"))
        }
        val document = parseLightweightMarkdownDocument(markdown)
        assertNotNull(document)
        assertEquals(body, document!!.innerHtml)
        assertNull(parseLightweightMarkdownDocument(frontend))
        assertNull(parseLightweightMarkdownDocument(wrapTavernHtml(body, "#eeeeee")))
    }

    @Test
    fun sameOwnerAndStyleCanUpdateWhileSwitchesRequireANewDocument() {
        fun document(body: String, color: String = "#111111", size: Int = 16) =
            parseLightweightMarkdownDocument(wrapTavernHtml(body, color, baseFontSizePx = size))

        val loaded = document("<p>initial</p>")!!.styleSignature
        val next = document("<p>new frame</p>")
        assertTrue(canUpdateMarkdownInPlace(false, true, loaded, next))
        assertTrue(canUpdateMarkdownInPlace(false, true, loaded, document("")))
        assertFalse(canUpdateMarkdownInPlace(true, true, loaded, next))
        assertFalse(canUpdateMarkdownInPlace(false, false, loaded, next))
        assertFalse(canUpdateMarkdownInPlace(false, true, loaded, document("<p>new theme</p>", "#222222")))
        assertFalse(canUpdateMarkdownInPlace(false, true, loaded, document("<p>new size</p>", size = 20)))
        assertFalse(canUpdateMarkdownInPlace(false, true, loaded, document("<iframe src='about:blank'>")))
        assertFalse(canUpdateMarkdownInPlace(false, true, null, next))
    }
}
