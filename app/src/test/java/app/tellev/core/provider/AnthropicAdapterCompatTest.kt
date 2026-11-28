package app.tellev.core.provider

import app.tellev.core.model.Attachment
import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.MessageRole
import app.tellev.core.prompt.PromptBuildResult
import app.tellev.core.prompt.PromptDiagnostics
import app.tellev.core.prompt.PromptMessage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the Anthropic payload against SillyTavern's convertClaudeMessages:
 * leading systems merge into `system`, mid-chat systems become user turns,
 * names are folded into the text and adjacent same-role turns are merged
 * (src/prompt-converters.js:202-220,253-264,344-353).
 */
class AnthropicAdapterCompatTest {

    @Test
    fun `adjacent users merge their images and image only turns omit text blocks`() {
        val first = inlineImage("first", "AQ==")
        val second = Attachment("second", "second.jpg", "image/jpeg", "second.jpg")
        val third = inlineImage("third", "Aw==")
        val adapter = AnthropicAdapter(resolveAttachmentBytes = { if (it == second) byteArrayOf(2) else null })
        val payload = adapter.buildPayload(
            config(),
            request(
                PromptMessage(MessageRole.System, content = "system"),
                PromptMessage(MessageRole.User, content = "caption", attachments = listOf(first)),
                PromptMessage(MessageRole.User, content = "", attachments = listOf(second)),
                PromptMessage(MessageRole.Assistant, content = "reply"),
                PromptMessage(MessageRole.User, name = "Alice", content = "", attachments = listOf(third)),
            ).copy(attachments = listOf(inlineImage("legacy", "BA=="))),
        )
        val contents = payload["messages"]!!.jsonArray.map { it.jsonObject["content"] }
        assertEquals(Json.parseToJsonElement("""
            [
              {"type":"image","source":{"type":"base64","media_type":"image/png","data":"AQ=="}},
              {"type":"image","source":{"type":"base64","media_type":"image/jpeg","data":"Ag=="}},
              {"type":"text","text":"caption"}
            ]
        """.trimIndent()), contents[0])
        assertEquals(JsonPrimitive("reply"), contents[1])
        assertEquals(Json.parseToJsonElement("""
            [{"type":"image","source":{"type":"base64","media_type":"image/png","data":"Aw=="}}]
        """.trimIndent()), contents[2])
    }

    @Test
    fun `legacy images attach to last user even if system and assistant follow`() {
        val payload = AnthropicAdapter().buildPayload(
            config(),
            request(
                PromptMessage(MessageRole.User, content = "old"),
                PromptMessage(MessageRole.Assistant, content = "reply"),
                PromptMessage(MessageRole.User, content = ""),
                PromptMessage(MessageRole.Assistant, content = "later reply"),
                PromptMessage(MessageRole.System, content = "later system"),
            ).copy(attachments = listOf(inlineImage("legacy", "AQ=="))),
        )
        val contents = payload["messages"]!!.jsonArray.map { it.jsonObject["content"] }
        assertEquals(listOf(JsonPrimitive("old"), JsonPrimitive("reply")), contents.take(2))
        assertEquals("AQ==", contents[2]!!.jsonArray.single().jsonObject["source"]!!.jsonObject["data"]!!.jsonPrimitive.content)
        assertEquals(listOf(JsonPrimitive("later reply"), JsonPrimitive("later system")), contents.drop(3))
    }

    @Test
    fun `leading systems merge while a mid conversation system becomes user`() {
        val payload = AnthropicAdapter().buildPayload(
            config(),
            request(
                PromptMessage(MessageRole.System, content = "A"),
                PromptMessage(MessageRole.System, content = "B"),
                PromptMessage(MessageRole.User, content = "U"),
                PromptMessage(MessageRole.Assistant, content = "E"),
                PromptMessage(MessageRole.System, content = "C"),
                PromptMessage(MessageRole.Assistant, content = "D"),
            ),
        )

        assertEquals("A\n\nB", payload["system"]?.jsonPrimitive?.content)
        val messages = payload["messages"]!!.jsonArray
        assertEquals(4, messages.size)
        assertEquals("user", messages[0].jsonObject["role"]?.jsonPrimitive?.content)
        assertEquals("U", messages[0].jsonObject["content"]?.jsonPrimitive?.content)
        assertEquals("assistant", messages[1].jsonObject["role"]?.jsonPrimitive?.content)
        assertEquals("E", messages[1].jsonObject["content"]?.jsonPrimitive?.content)
        assertEquals("user", messages[2].jsonObject["role"]?.jsonPrimitive?.content)
        assertEquals("C", messages[2].jsonObject["content"]?.jsonPrimitive?.content)
        assertEquals("assistant", messages[3].jsonObject["role"]?.jsonPrimitive?.content)
        assertEquals("D", messages[3].jsonObject["content"]?.jsonPrimitive?.content)
    }

    @Test
    fun `system only prompt injects a user placeholder turn`() {
        val payload = AnthropicAdapter().buildPayload(
            config(),
            request(
                PromptMessage(MessageRole.System, content = "A"),
                PromptMessage(MessageRole.System, content = "B"),
            ),
        )

        assertEquals("A\n\nB", payload["system"]?.jsonPrimitive?.content)
        val messages = payload["messages"]!!.jsonArray
        assertEquals(1, messages.size)
        assertEquals("user", messages[0].jsonObject["role"]?.jsonPrimitive?.content)
        assertTrue(messages[0].jsonObject["content"]?.jsonPrimitive?.content?.isNotBlank() == true)
    }

    @Test
    fun `assistant first conversation prepends a user placeholder turn`() {
        val payload = AnthropicAdapter().buildPayload(
            config(),
            request(
                PromptMessage(MessageRole.System, content = "sys"),
                PromptMessage(MessageRole.Assistant, content = "greeting"),
            ),
        )

        assertEquals("sys", payload["system"]?.jsonPrimitive?.content)
        val messages = payload["messages"]!!.jsonArray
        assertEquals(2, messages.size)
        assertEquals("user", messages[0].jsonObject["role"]?.jsonPrimitive?.content)
        assertEquals("assistant", messages[1].jsonObject["role"]?.jsonPrimitive?.content)
        assertEquals("greeting", messages[1].jsonObject["content"]?.jsonPrimitive?.content)
    }

    @Test
    fun `blank leading systems are skipped and keep the remaining order`() {
        val payload = AnthropicAdapter().buildPayload(
            config(),
            request(
                PromptMessage(MessageRole.System, content = ""),
                PromptMessage(MessageRole.System, content = "A"),
                PromptMessage(MessageRole.System, content = " "),
                PromptMessage(MessageRole.System, content = "B"),
                PromptMessage(MessageRole.User, content = "hello"),
            ),
        )

        assertEquals("A\n\nB", payload["system"]?.jsonPrimitive?.content)
        val messages = payload["messages"]!!.jsonArray
        assertEquals(1, messages.size)
        assertEquals("hello", messages[0].jsonObject["content"]?.jsonPrimitive?.content)
    }

    @Test
    fun `names are folded into the text and adjacent user turns merge`() {
        val payload = AnthropicAdapter().buildPayload(
            config(),
            request(
                PromptMessage(MessageRole.System, content = "system"),
                PromptMessage(MessageRole.User, content = "hi"),
                PromptMessage(MessageRole.User, content = "again", name = "Alice"),
                PromptMessage(MessageRole.Assistant, content = "greetings", name = "Seraphina"),
            ),
        )

        val messages = payload["messages"]!!.jsonArray
        assertEquals(2, messages.size)
        assertEquals("user", messages[0].jsonObject["role"]?.jsonPrimitive?.content)
        // Same-role turns merge; the named user turn keeps the ST `Name: ` prefix.
        assertEquals("hi\nAlice: again", messages[0].jsonObject["content"]?.jsonPrimitive?.content)
        assertEquals("assistant", messages[1].jsonObject["role"]?.jsonPrimitive?.content)
        assertEquals("Seraphina: greetings", messages[1].jsonObject["content"]?.jsonPrimitive?.content)
        assertTrue("user name must not leak into the wire body", messages.none {
            it.jsonObject["content"]?.jsonPrimitive?.content == "User: hi"
        })
    }

    @Test
    fun `request fields other than the conversation are preserved`() {
        val payload = AnthropicAdapter().buildPayload(
            config(model = "claude-test"),
            request(
                PromptMessage(MessageRole.User, content = "hello"),
            ).copy(
                preset = GenerationPreset(
                    id = "p",
                    name = "p",
                    providerType = ProviderCatalog.ANTHROPIC,
                    temperature = 0.4,
                    topP = 0.9,
                    maxTokens = 321,
                    stop = listOf("STOP"),
                ),
                stream = true,
            ),
        )

        assertEquals("claude-test", payload["model"]?.jsonPrimitive?.content)
        assertEquals("321", payload["max_tokens"]?.jsonPrimitive?.content)
        assertEquals("true", payload["stream"]?.jsonPrimitive?.content)
        assertEquals("0.4", payload["temperature"]?.jsonPrimitive?.content)
        assertEquals("0.9", payload["top_p"]?.jsonPrimitive?.content)
        assertEquals("STOP", payload["stop_sequences"]?.jsonArray?.single()?.jsonPrimitive?.content)
    }

    private fun config(model: String = "claude-sonnet-4-20250514") = ProviderConfig(
        providerType = ProviderCatalog.ANTHROPIC,
        baseUrl = "https://api.anthropic.test",
        apiKey = "test-key",
        model = model,
    )

    private fun inlineImage(id: String, data: String) = Attachment(
        id, "$id.png", "image/png", "", metadata = buildJsonObject { put("base64", JsonPrimitive(data)) },
    )

    private fun request(vararg messages: PromptMessage) = GenerateRequest(
        prompt = PromptBuildResult(
            messages = messages.toList(),
            stop = emptyList(),
            maxTokens = 512,
            providerType = ProviderCatalog.ANTHROPIC,
            diagnostics = PromptDiagnostics(emptyList()),
        ),
        preset = GenerationPreset("p", "p", ProviderCatalog.ANTHROPIC),
        stream = false,
    )
}
