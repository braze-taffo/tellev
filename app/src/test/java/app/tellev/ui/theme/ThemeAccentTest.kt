package app.tellev.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class ThemeAccentTest {
    @Test
    fun `classic navigation labels remain legible in both modes`() {
        listOf(ThemeAccent.Classic.lightColors(), ThemeAccent.Classic.darkColors()).forEach { scheme ->
            val selected = scheme.primary.copy(alpha = .12f).compositeOver(scheme.surface)
            assertTrue(contrastRatio(scheme.primary, selected) >= 4.5)
            assertTrue(contrastRatio(scheme.onSurfaceVariant, scheme.surface) >= 4.5)
        }
    }

    @Test
    fun `parses persisted enum names`() {
        assertEquals(ThemeAccent.Warm, parseThemeAccent("Warm"))
        assertEquals(ThemeAccent.Classic, parseThemeAccent("Classic"))
        assertEquals(ThemeAccent.Mono, parseThemeAccent("Mono"))
        assertEquals(ThemeAccent.Sakura, parseThemeAccent("Sakura"))
        assertEquals(ThemeAccent.Forest, parseThemeAccent("Forest"))
        assertEquals(ThemeAccent.Ocean, parseThemeAccent("Ocean"))
        assertEquals(ThemeAccent.Lavender, parseThemeAccent("Lavender"))
        assertEquals(ThemeAccent.Amber, parseThemeAccent("Amber"))
        assertEquals(ThemeAccent.Midnight, parseThemeAccent("Midnight"))
    }

    @Test
    fun `unknown or missing values fall back to Warm`() {
        assertEquals(ThemeAccent.Warm, parseThemeAccent("Solarized"))
        assertEquals(ThemeAccent.Warm, parseThemeAccent(""))
        assertEquals(ThemeAccent.Warm, parseThemeAccent(null))
    }

    @Test
    fun `enum names are a snapshot - persistence depends on them`() {
        assertEquals(
            listOf(
                "Warm", "Classic", "Mono", "Sakura", "Forest",
                "Ocean", "Lavender", "Amber", "Midnight",
            ),
            ThemeAccent.entries.map { it.name },
        )
    }

    @Test
    fun `light backgrounds are light and dark backgrounds are dark`() {
        ThemeAccent.entries.forEach { accent ->
            assertTrue(
                "$accent light background luminance",
                relativeLuminance(accent.lightColors().background) > 0.7,
            )
            assertTrue(
                "$accent dark background luminance",
                relativeLuminance(accent.darkColors().background) < 0.06,
            )
        }
    }

    @Test
    fun `foreground and background pairs meet WCAG AA contrast`() {
        ThemeAccent.entries.forEach { accent ->
            val light = accent.lightColors()
            val dark = accent.darkColors()
            listOf(
                Triple("$accent light onPrimary/primary", light.onPrimary, light.primary),
                Triple("$accent light container", light.onPrimaryContainer, light.primaryContainer),
                Triple("$accent light background", light.onBackground, light.background),
                Triple("$accent light surface", light.onSurface, light.surface),
                Triple("$accent light surfaceVariant", light.onSurfaceVariant, light.surfaceVariant),
                Triple("$accent dark onPrimary/primary", dark.onPrimary, dark.primary),
                Triple("$accent dark container", dark.onPrimaryContainer, dark.primaryContainer),
                Triple("$accent dark background", dark.onBackground, dark.background),
                Triple("$accent dark surface", dark.onSurface, dark.surface),
                Triple("$accent dark surfaceVariant", dark.onSurfaceVariant, dark.surfaceVariant),
            ).forEach { (name, fg, bg) ->
                assertTrue(
                    "$name contrast ${contrastRatio(fg, bg)}",
                    contrastRatio(fg, bg) >= 4.5,
                )
            }
        }
    }

    @Test
    fun `no two palettes look alike`() {
        val pairs = ThemeAccent.entries.flatMap { a -> ThemeAccent.entries.filter { it != a }.map { a to it } }
            .filter { (a, b) -> a.ordinal < b.ordinal }
        pairs.forEach { (a, b) ->
            val distance =
                colorDistance(a.lightColors().primary, b.lightColors().primary) +
                    colorDistance(a.lightColors().background, b.lightColors().background) +
                    colorDistance(a.lightColors().surfaceVariant, b.lightColors().surfaceVariant)
            assertTrue("$a vs $b combined RGB distance $distance", distance > 50.0)
        }
    }

    @Test
    fun `legacy palettes keep their exact colors`() {
        assertEquals(Color(0xFF9E5843), ThemeAccent.Warm.lightColors().primary)
        assertEquals(Color(0xFF2364AA), ThemeAccent.Classic.lightColors().primary)
    }

    private fun colorDistance(a: Color, b: Color): Double {
        fun channel(x: Float, y: Float) = ((x - y) * 255.0).pow(2)
        return kotlin.math.sqrt(
            channel(a.red, b.red) + channel(a.green, b.green) + channel(a.blue, b.blue),
        )
    }

    private fun relativeLuminance(color: Color): Double {
        fun channel(c: Float): Double {
            val v = c.toDouble()
            return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)
    }

    private fun contrastRatio(fg: Color, bg: Color): Double {
        val l1 = relativeLuminance(fg)
        val l2 = relativeLuminance(bg)
        val lighter = maxOf(l1, l2)
        val darker = minOf(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }
}
