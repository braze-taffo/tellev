package app.tellev.feature.chat

import app.tellev.core.model.CharacterCard
import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.MessageReasoning
import app.tellev.core.model.MessageRole
import app.tellev.core.prompt.MacroContext
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The isolated `:message_render` process is only worth its per-frame cost when
 * at least one enabled card/preset/global regex rule can actually run; an
 * all-disabled list is display-equivalent to no rules at all.
 */
class RenderIsolationDecisionTest {

    private fun script(disabled: Boolean? = null): JsonElement = buildJsonObject {
        put("findRegex", "/foo/g")
        put("replaceString", "bar")
        if (disabled != null) put("disabled", disabled)
    }

    private fun scripts(vararg entries: JsonElement): JsonArray = buildJsonArray {
        entries.forEach { element -> add(element) }
    }

    private fun card(scripts: JsonArray?): CharacterCard = CharacterCard(
        id = "card",
        name = "Card",
        raw = buildJsonObject {
            put("data", buildJsonObject {
                put("extensions", buildJsonObject {
                    scripts?.let { put("regex_scripts", it) }
                })
            })
        },
    )

    private fun preset(scripts: JsonArray?): GenerationPreset = GenerationPreset(
        id = "preset",
        name = "Preset",
        providerType = "fake",
        extensions = buildJsonObject {
            scripts?.let { put("regex_scripts", it) }
        },
    )

    private fun inputs(
        character: CharacterCard? = null,
        preset: GenerationPreset? = null,
        globals: JsonArray = JsonArray(emptyList()),
    ) = RenderInputs(
        parts = MessageReasoning.Parts(body = "hello"),
        role = MessageRole.Character,
        character = character,
        preset = preset,
        userName = "User",
        depth = 0,
        includeNormal = true,
        macroContext = MacroContext(globalRegexScripts = globals),
    )

    @Test
    fun `hasEnabledRegexScripts is false for null, empty and all-disabled arrays`() {
        assertFalse(hasEnabledRegexScripts(null))
        assertFalse(hasEnabledRegexScripts(scripts()))
        assertFalse(hasEnabledRegexScripts(scripts(script(disabled = true), script(disabled = true))))
    }

    @Test
    fun `hasEnabledRegexScripts is true when one entry is enabled`() {
        assertTrue(hasEnabledRegexScripts(scripts(script(disabled = true), script(disabled = false))))
        // Missing `disabled` means enabled, as in the card format.
        assertTrue(hasEnabledRegexScripts(scripts(script())))
    }

    @Test
    fun `hasEnabledRegexScripts conservatively treats non-object entries as enabled`() {
        assertTrue(hasEnabledRegexScripts(scripts(JsonPrimitive("not-a-script"), script(disabled = true))))
        assertTrue(hasEnabledRegexScripts(scripts(JsonPrimitive(true))))
    }

    @Test
    fun `all-disabled card scripts with empty preset and globals do not need isolation`() {
        val input = inputs(
            character = card(scripts(script(disabled = true), script(disabled = true))),
            preset = preset(scripts()),
        )
        assertFalse(needsRenderIsolation(input))
        // No card, no preset and no global rules is the same local-worker case.
        assertFalse(needsRenderIsolation(inputs()))
    }

    @Test
    fun `one enabled script in any source needs isolation`() {
        val disabled = scripts(script(disabled = true))
        val enabled = scripts(script(disabled = true), script(disabled = false))

        assertTrue(needsRenderIsolation(inputs(character = card(enabled), preset = preset(scripts()))))
        assertTrue(needsRenderIsolation(inputs(character = card(disabled), preset = preset(enabled))))
        assertTrue(
            needsRenderIsolation(
                inputs(character = card(disabled), preset = preset(scripts()), globals = enabled),
            ),
        )
    }

    private fun rule(vararg placements: Int, markdown: Boolean = false, prompt: Boolean = false) =
        buildJsonObject {
            put("findRegex", "/foo/g")
            put("replaceString", "bar")
            put("placement", JsonArray(placements.map(::JsonPrimitive)))
            put("markdownOnly", markdown)
            put("promptOnly", prompt)
        }

    @Test
    fun `prompt only rules do not run in the display pipeline`() {
        assertFalse(needsRenderIsolation(inputs(globals = scripts(rule(2, prompt = true)))))
        assertTrue(needsRenderIsolation(inputs(globals = scripts(rule(2, markdown = true, prompt = true)))))
    }

    @Test
    fun `world book and mismatched role placements do not need isolation`() {
        assertFalse(needsRenderIsolation(inputs(character = card(scripts(rule(5, markdown = true))))))
        assertFalse(needsRenderIsolation(inputs(preset = preset(scripts(rule(1))))))
        assertTrue(needsRenderIsolation(inputs(globals = scripts(rule(3))).copy(role = MessageRole.System)))
    }

    @Test
    fun `normal rules on migrated messages only run on reasoning placement`() {
        val bodyRule = inputs(globals = scripts(rule(2))).copy(includeNormal = false)
        val reasoning = MessageReasoning.Parts(body = "hello", reasoning = "thought")
        assertFalse(needsRenderIsolation(bodyRule))
        assertFalse(needsRenderIsolation(bodyRule.copy(parts = reasoning)))
        assertTrue(needsRenderIsolation(inputs(globals = scripts(rule(6))).copy(
            includeNormal = false, parts = reasoning,
        )))
        assertTrue(needsRenderIsolation(inputs(globals = scripts(rule(2, markdown = true))).copy(
            includeNormal = false,
        )))
    }

    @Test
    fun `depth bounds exclude body rules outside the active range`() {
        val ranged = buildJsonObject {
            rule(2, markdown = true).forEach { (key, value) -> put(key, value) }
            put("minDepth", 2)
            put("maxDepth", 4)
        }
        val input = inputs(globals = scripts(ranged))
        assertFalse(needsRenderIsolation(input.copy(depth = 1)))
        assertTrue(needsRenderIsolation(input.copy(depth = 2)))
        assertTrue(needsRenderIsolation(input.copy(depth = 4)))
        assertFalse(needsRenderIsolation(input.copy(depth = 5)))
    }

    @Test
    fun `streaming frames with enabled third-party regexes use unregulated rendering without polluting finalized cache`() = runBlocking {
        val catastrophic = buildJsonObject {
            put("findRegex", "/(a+)+$/g")
            put("replaceString", "NEVER")
            put("placement", buildJsonArray { add(JsonPrimitive(2)) })
            put("markdownOnly", true)
            put("disabled", false)
        }
        val input = RenderInputs(
            parts = MessageReasoning.Parts(body = "a".repeat(35) + "!"),
            role = MessageRole.Character,
            character = card(scripts(catastrophic)),
            preset = null,
            userName = "User",
            depth = 0,
            includeNormal = true,
            macroContext = MacroContext(),
        )

        val state = computeStreamingRenderState(input, "streaming-catastrophic-test")

        assertEquals(MessageRenderPhase.Ready, state.phase)
        assertEquals(listOf(TavernRenderSegment.Text("a".repeat(35) + "!")), state.segments)
        assertNull(
            "streaming unregulated fallback must not poison the finalized render cache",
            ChatMessageRenderCache.cachedState(input),
        )
    }
}
