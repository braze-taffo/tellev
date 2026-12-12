package app.tellev.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaPromptPipelineHashTest {

    /** Vectors generated with the plugin's actual JS `simpleHash(normalizePrompt(x))` (node). */
    @Test
    fun `hash matches javascript reference vectors`() {
        val cases = mapOf(
            "1girl, smile" to "12b42d36",
            "Masterpiece, best quality, 1girl" to "2f4b90af",
            "丽莎在海边微笑" to "8efd2faf",
            "a  b\t\tc  d" to "9a1f1901",
            "" to "1505",
        )
        for ((input, expected) in cases) {
            assertEquals(
                "hash($input)",
                expected,
                MediaPromptPipeline.promptHash(MediaPromptPipeline.normalizePrompt(input)),
            )
        }
    }

    @Test
    fun `normalize collapses whitespace and lowercases`() {
        assertEquals("a b c", MediaPromptPipeline.normalizePrompt("  A\n b\tC  "))
    }

    @Test
    fun `character tag injection appends tags preserving casing`() {
        val result = MediaPromptPipeline.injectCharacterTags(
            "Lisa smiles at the sea",
            mapOf("Lisa" to "1girl, chestnut hair"),
        )
        assertTrue(result.injected)
        assertEquals("Lisa, 1girl, chestnut hair smiles at the sea", result.modifiedPrompt)
    }

    @Test
    fun `character tag injection is case insensitive and literal`() {
        val result = MediaPromptPipeline.injectCharacterTags(
            "lisa, $& portrait",
            mapOf("Lisa" to "1girl"),
        )
        assertTrue(result.injected)
        assertEquals("lisa, 1girl, \$& portrait", result.modifiedPrompt)
    }

    @Test
    fun `blank entries and unmatched names are ignored`() {
        val result = MediaPromptPipeline.injectCharacterTags(
            "a girl",
            mapOf("Lisa" to "1girl", "  " to "x", "Rin" to "   "),
        )
        assertFalse(result.injected)
        assertEquals("a girl", result.modifiedPrompt)
    }
}
