package app.tellev.core.media

import app.tellev.core.media.MediaPromptPipeline.applyBeautyPack
import app.tellev.core.media.MediaPromptPipeline.applyStylePrefix
import app.tellev.core.media.MediaPromptPipeline.applyStyleSuffix
import app.tellev.core.media.MediaPromptPipeline.buildFinalPrompt
import app.tellev.core.media.MediaPromptPipeline.pickPromptStyle
import org.junit.Assert.assertEquals
import org.junit.Test

class MediaPromptPipelineTest {

    // ------------------------------------------------------------------
    // Style prefix — expectations verified against the plugin JS originals
    // ------------------------------------------------------------------

    @Test
    fun `placeholder prefix is replaced in place`() {
        assertEquals(
            " masterpiece scene, 1girl",
            applyStylePrefix(" [%style%] scene, 1girl", "masterpiece"),
        )
    }

    @Test
    fun `prefix is inserted after first Shot tag with period normalization`() {
        assertEquals("a [Shot 1] cowboy shot. b", applyStylePrefix("a [Shot 1] , b", "cowboy shot"))
        assertEquals("a [Shot 1] close-up. b", applyStylePrefix("a [Shot 1] b", "close-up,"))
        assertEquals("a [Shot 1] low angle. b", applyStylePrefix("a [Shot 1] b", "low angle."))
    }

    @Test
    fun `prefix is prepended with comma separation otherwise`() {
        assertEquals("masterpiece,1girl", applyStylePrefix("1girl", "masterpiece"))
        assertEquals("masterpiece,1girl", applyStylePrefix("1girl", "masterpiece,"))
    }

    @Test
    fun `empty prefix leaves prompt untouched`() {
        assertEquals("1girl", applyStylePrefix("1girl", ""))
    }

    @Test
    fun `suffix joins with comma or space`() {
        assertEquals("a, suffix", applyStyleSuffix("a", "suffix"))
        assertEquals("a, suffix", applyStyleSuffix("a,", "suffix"))
        assertEquals("suffix", applyStyleSuffix("  ", "suffix"))
        assertEquals("a", applyStyleSuffix("a", ""))
    }

    @Test
    fun `beauty tokens expand with trimmed names and keep unknown`() {
        val pack = mapOf("清冷御姐" to "COLD")
        assertEquals("COLDgirl [%beauty:unknown%] end", applyBeautyPack("[%beauty: 清冷御姐 %]girl [%beauty:unknown%] end", pack))
        assertEquals("no tokens", applyBeautyPack("no tokens", pack))
    }

    @Test
    fun `final prompt assembles prefix suffix then beauty`() {
        val style = MediaPromptPipeline.PickedStyle(prefix = "masterpiece", suffix = "detailed", negative = "", name = "S")
        val prompt = buildFinalPrompt("[%beauty:冷 %][%style%] 1girl", style, mapOf("冷" to "cold-skin"))
        assertEquals("cold-skinmasterpiece 1girl, detailed", prompt)
    }

    // ------------------------------------------------------------------
    // Style cycle — cursor semantics verified against the plugin JS originals
    // ------------------------------------------------------------------

    private val cycleStyles = listOf(
        PromptStyleEntry(name = "A", count = 1),
        PromptStyleEntry(name = "B", count = 2),
        PromptStyleEntry(name = "C", count = 2),
    )

    private fun cycleSequence(count: Int, preset: MediaGenPreset): Pair<List<String>, MediaGenPreset> {
        var current = preset
        val names = mutableListOf<String>()
        repeat(count) {
            val pick = pickPromptStyle(current)
            names += pick.style.name
            current = pick.updatedPreset
        }
        return names to current
    }

    @Test
    fun `cycle order follows consumed cursor`() {
        val preset = MediaGenPreset(name = "p", styleCycle = true, styles = cycleStyles)
        val (names, _) = cycleSequence(8, preset)
        assertEquals(listOf("A", "B", "B", "C", "C", "A", "B", "B"), names)
    }

    @Test
    fun `cycle resumes from persisted cursor`() {
        val preset = MediaGenPreset(name = "p", styleCycle = true, styles = cycleStyles, styleCursorRow = 1, styleCursorUsed = 1)
        val (names, _) = cycleSequence(3, preset)
        assertEquals(listOf("B", "C", "C"), names)
    }

    @Test
    fun `zero-count entries are skipped while cycling`() {
        val preset = MediaGenPreset(
            name = "p",
            styleCycle = true,
            styles = listOf(PromptStyleEntry(name = "A", count = 0), PromptStyleEntry(name = "B", count = 1)),
        )
        val (names, _) = cycleSequence(3, preset)
        assertEquals(listOf("B", "B", "B"), names)
    }

    @Test
    fun `all zero counts yield no style`() {
        val preset = MediaGenPreset(
            name = "p",
            styleCycle = true,
            styles = listOf(PromptStyleEntry(name = "A", count = 0)),
        )
        val pick = pickPromptStyle(preset)
        assertEquals("", pick.style.name)
        assertEquals("", pick.style.prefix)
    }

    @Test
    fun `manual mode uses active index ignoring counts`() {
        val preset = MediaGenPreset(name = "p", styleCycle = false, activeStyleIndex = 2, styles = cycleStyles)
        assertEquals("C", pickPromptStyle(preset).style.name)
        // Out-of-range index clamps.
        val clamped = pickPromptStyle(preset.copy(activeStyleIndex = 9))
        assertEquals("C", clamped.style.name)
    }

    @Test
    fun `empty style list yields empty pick`() {
        val pick = pickPromptStyle(MediaGenPreset(name = "p"))
        assertEquals("", pick.style.prefix)
    }

    @Test
    fun `hash helpers keep exact int32 semantics`() {
        assertEquals("12b42d36", MediaPromptPipeline.promptHash(MediaPromptPipeline.normalizePrompt("1girl, smile")))
        assertEquals("1505", MediaPromptPipeline.promptHash(MediaPromptPipeline.normalizePrompt("")))
    }
}
