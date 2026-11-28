package app.tellev.feature.chat

import app.tellev.core.model.*
import app.tellev.core.prompt.MacroContext
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class RenderEnvironmentProjectionTest {
    @Test fun `worker projection keeps regex and full macro scopes without transporting unused card and preset bodies`() {
        fun script(pattern: String, replacement: String) = buildJsonObject {
            put("findRegex", pattern); put("replaceString", replacement)
            put("placement", buildJsonArray { add(JsonPrimitive(2)) }); put("markdownOnly", true)
        }
        val ignored = JsonPrimitive("unused-large-body".repeat(10_000))
        val card = CharacterCard("c", "Card", description = "Description", raw = buildJsonObject {
            put("unused", ignored)
            put("data", buildJsonObject {
                put("extensions", buildJsonObject { put("regex_scripts", buildJsonArray { add(script("/foo/g", "{{char}}:{{getvar::n}}")) }) })
            })
        })
        val preset = GenerationPreset("p", "Preset", "fake", raw = buildJsonObject { put("unused", ignored) },
            extensions = buildJsonObject { put("regex_scripts", buildJsonArray { add(script("/bar/g", "B")) }) })
        val context = MacroContext(characterName = "MacroCard", localVariables = buildJsonObject { put("n", 7) },
            characterDescription = "Full macro description", globalVariables = buildJsonObject { put("unknown", ignored) })
        val original = RenderInputs(MessageReasoning.Parts("foo bar"), MessageRole.Character, card, preset, "U", 0, true, context)
        assertTrue(needsRenderIsolation(original))
        assertFalse(needsRenderIsolation(original.copy(character = null, preset = null)))
        assertTrue(needsRenderIsolation(original.copy(character = null, preset = null,
            macroContext = context.copy(globalRegexScripts = buildJsonArray { add(script("/foo/g", "x")) }))))
        val environment = renderEnvironment(original)
        assertSame(context, environment.macroContext)
        assertFalse(environment.character!!.raw.containsKey("unused"))
        assertTrue(environment.preset!!.raw.isEmpty())
        assertEquals(renderMessagePartsLocal(original), renderMessagePartsLocal(environment.copy(parts = original.parts)))
        assertEquals(listOf(TavernRenderSegment.Text("MacroCard:7 B")), renderMessagePartsLocal(original))
    }
}
