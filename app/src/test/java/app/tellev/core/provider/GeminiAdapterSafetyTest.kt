package app.tellev.core.provider

import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.MessageRole
import app.tellev.core.prompt.PromptBuildResult
import app.tellev.core.prompt.PromptDiagnostics
import app.tellev.core.prompt.PromptMessage
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards Gemini against SillyTavern's request shaping: the five GEMINI_SAFETY
 * categories with threshold OFF are sent on every request unless explicitly
 * overridden (src/constants.js:141-162, chat-completions.js:569), stops are
 * clamped to 5 entries of 1-16 characters (openai.js:2906-2908) and OpenAI
 * tools are converted to Gemini function declarations (chat-completions.js:571-594).
 */
class GeminiAdapterSafetyTest {

    @Test
    fun `default request carries the five ST safety categories with threshold OFF`() {
        val payload = GeminiAdapter().buildPayload(config(), request())
        val safety = payload["safetySettings"]!!.jsonArray

        assertEquals(5, safety.size)
        assertEquals(
            listOf(
                "HARM_CATEGORY_HARASSMENT",
                "HARM_CATEGORY_HATE_SPEECH",
                "HARM_CATEGORY_SEXUALLY_EXPLICIT",
                "HARM_CATEGORY_DANGEROUS_CONTENT",
                "HARM_CATEGORY_CIVIC_INTEGRITY",
            ),
            safety.map { it.jsonObject["category"]?.jsonPrimitive?.content },
        )
        assertTrue(safety.all { it.jsonObject["threshold"]?.jsonPrimitive?.content == "OFF" })
    }

    @Test
    fun `explicit preset safety settings are not overridden by the ST defaults`() {
        val custom = JsonArray(listOf(buildJsonObject {
            put("category", "HARM_CATEGORY_HARASSMENT")
            put("threshold", "BLOCK_NONE")
        }))
        val preset = GenerationPreset(
            id = "gemini",
            name = "gemini",
            providerType = ProviderCatalog.GEMINI,
            raw = buildJsonObject { put("safetySettings", custom) },
        )

        val payload = GeminiAdapter().buildPayload(config(), request(preset = preset))
        val safety = payload["safetySettings"]!!.jsonArray

        assertEquals(1, safety.size)
        assertEquals("HARM_CATEGORY_HARASSMENT", safety[0].jsonObject["category"]?.jsonPrimitive?.content)
        assertEquals("BLOCK_NONE", safety[0].jsonObject["threshold"]?.jsonPrimitive?.content)
    }

    @Test
    fun `stop sequences are clamped to five entries of at most sixteen characters`() {
        val preset = GenerationPreset(
            id = "gemini",
            name = "gemini",
            providerType = ProviderCatalog.GEMINI,
            stop = listOf("a".repeat(24), "", "b", "c", "d", "e", "f"),
        )

        val payload = GeminiAdapter().buildPayload(config(), request(preset = preset))
        val stops = payload["generationConfig"]!!.jsonObject["stopSequences"]!!.jsonArray
            .map { it.jsonPrimitive.content }

        assertEquals(5, stops.size)
        assertEquals("a".repeat(16), stops.first())
        assertEquals(listOf("a".repeat(16), "b", "c", "d", "e"), stops)
        assertTrue(stops.all { it.isNotEmpty() && it.length <= 16 })
        assertFalse(stops.contains(""))
        // The sixth valid stop has no slot left.
        assertFalse(stops.contains("f"))
    }

    @Test
    fun `OpenAI tools become Gemini function declarations`() {
        val openAiTools = JsonArray(listOf(buildJsonObject {
            put("type", "function")
            put("function", buildJsonObject {
                put("name", "creation_tool")
                put("description", "Reads the current card")
                put("parameters", buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject {
                        put("name", buildJsonObject { put("type", "string") })
                    })
                })
            })
        }))

        val payload = GeminiAdapter().buildPayload(
            config(),
            request(metadata = buildJsonObject { put("tools", openAiTools) }),
        )
        val declaration = payload["tools"]!!.jsonArray.single().jsonObject["functionDeclarations"]!!
            .jsonArray.single().jsonObject

        assertEquals("creation_tool", declaration["name"]?.jsonPrimitive?.content)
        assertEquals("Reads the current card", declaration["description"]?.jsonPrimitive?.content)
        assertEquals(
            "string",
            declaration["parameters"]?.jsonObject?.get("properties")?.jsonObject
                ?.get("name")?.jsonObject?.get("type")?.jsonPrimitive?.content,
        )
    }

    @Test
    fun `mismatched tool shapes keep the previous pass through`() {
        val customTools = JsonArray(listOf(buildJsonObject {
            put("google_search", buildJsonObject { })
        }))

        val payload = GeminiAdapter().buildPayload(
            config(),
            request(metadata = buildJsonObject { put("tools", customTools) }),
        )

        assertEquals(customTools, payload["tools"])
    }

    private fun config() = ProviderConfig(
        providerType = ProviderCatalog.GEMINI,
        baseUrl = "https://generativelanguage.googleapis.test",
        apiKey = "test-key",
        model = "gemini-test",
    )

    private fun request(
        preset: GenerationPreset = GenerationPreset("p", "p", ProviderCatalog.GEMINI),
        metadata: JsonObject = buildJsonObject { },
    ) = GenerateRequest(
        prompt = PromptBuildResult(
            messages = listOf(
                PromptMessage(MessageRole.System, content = "system"),
                PromptMessage(MessageRole.User, content = "hello"),
            ),
            stop = emptyList(),
            maxTokens = 128,
            providerType = ProviderCatalog.GEMINI,
            diagnostics = PromptDiagnostics(emptyList()),
        ),
        preset = preset,
        stream = true,
        metadata = metadata,
    )
}
