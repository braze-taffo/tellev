package app.tellev.core.provider

import app.tellev.core.model.Attachment
import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.MessageRole
import app.tellev.core.prompt.PromptBuildResult
import app.tellev.core.prompt.PromptDiagnostics
import app.tellev.core.prompt.PromptMessage
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenRouterAdapterTest {
    @Test
    fun `streaming accumulates native and compatible reasoning separately from answer`() = runBlocking {
        val wire = """
            data: {"choices":[{"delta":{"reasoning":"native","reasoning_content":"ignored"}}]}
            data: {"choices":[{"delta":{"reasoning_content":" fallback","content":"answer"}}]}
            data: [DONE]
        """.trimIndent()
        val chunks = adapter(wire, stream = true).streamGenerate(config, request()).toList()

        assertEquals(
            listOf(
                GenerateChunk.Delta("", reasoning = "native"),
                GenerateChunk.Delta("", reasoning = " fallback"),
                GenerateChunk.Delta("answer"),
                GenerateChunk.Completed("answer", reasoning = "native fallback"),
            ),
            chunks,
        )
    }

    @Test
    fun `non streaming accepts both reasoning fields without requiring answer text`() = runBlocking {
        for (field in listOf("reasoning", "reasoning_content")) {
            val wire = """{"choices":[{"message":{"content":null,"$field":"thought"}}]}"""
            val chunks = adapter(wire, stream = false)
                .streamGenerate(config, request().copy(stream = false)).toList()
            assertEquals(listOf(GenerateChunk.Completed("", reasoning = "thought")), chunks)
        }
    }

    @Test
    fun `HTTP 200 error and detail error frames stop the stream`() = runBlocking {
        for (frame in listOf("""{"error":{"message":"busy"}}""", """{"detail":{"error":"busy"}}""")) {
            val wire = """
                data: {"choices":[{"delta":{"content":"partial"}}]}
                data: $frame
                data: {"choices":[{"delta":{"content":"discard"}}]}
                data: [DONE]
            """.trimIndent()
            val chunks = adapter(wire, stream = true).streamGenerate(config, request()).toList()
            assertEquals(listOf(GenerateChunk.Delta("partial")), chunks.filterIsInstance<GenerateChunk.Delta>())
            val failure = chunks.filterIsInstance<GenerateChunk.Failed>().single()
            assertEquals("openrouter_stream_error", failure.error.code)
            assertEquals("busy", failure.error.message)
            assertTrue(chunks.none { it is GenerateChunk.Completed })
        }
    }

    @Test
    fun `supported preset fields retain their raw JSON values`() {
        val raw = Json.parseToJsonElement("""
            {
              "reasoning":{"effort":"low","exclude":false},
              "provider":{"order":["SomeProvider"],"allow_fallbacks":false},
              "transforms":["middle-out"],"quantizations":["fp8","int8"],
              "route":"fallback","min_p":0.05,"top_a":0.2,"repetition_penalty":1.1,
              "unused_field":"omit"
            }
        """.trimIndent()).jsonObject
        val adapter = OpenRouterAdapter()
        val base = request()
        val payload = adapter.completionPayload(config, base.copy(preset = base.preset.copy(raw = raw)))
        val defaults = adapter.completionPayload(config, base)

        assertEquals(raw - "unused_field", payload.filterKeys { it in raw })
        assertFalse(defaults.keys.any { it in raw })
    }

    @Test
    fun `images are encoded on their own user floors and wire fields stay intact`() {
        val first = inlineImage("first", "AQ==").let {
            it.copy(metadata = buildJsonObject {
                put("base64", it.metadata.getValue("base64"))
                put("detail", JsonPrimitive("high"))
            })
        }
        val second = Attachment("second", "second.jpg", "image/jpeg", "second.jpg")
        val missing = Attachment("missing", "missing.jpg", "image/jpeg", "missing.jpg")
        val wire = Json.parseToJsonElement("""{"content":[{"type":"text","text":"wire content"}]}""").jsonObject
        val adapter = OpenRouterAdapter(resolveAttachmentBytes = { if (it == second) byteArrayOf(2) else null })
        val request = request(
            PromptMessage(MessageRole.User, content = "first", attachments = listOf(first)),
            PromptMessage(MessageRole.Assistant, content = "reply", attachments = listOf(first)),
            PromptMessage(MessageRole.User, content = "", attachments = listOf(second)),
            PromptMessage(MessageRole.User, content = "override", wireFields = wire, attachments = listOf(first)),
            PromptMessage(MessageRole.User, content = "last", attachments = listOf(missing)),
        ).copy(attachments = listOf(inlineImage("legacy", "Aw==")))

        val contents = adapter.completionPayload(config, request)["messages"]!!.jsonArray
            .map { it.jsonObject["content"] }
        assertEquals(Json.parseToJsonElement("""
            [{"type":"text","text":"first"},{"type":"image_url","image_url":{"url":"data:image/png;base64,AQ==","detail":"high"}}]
        """.trimIndent()), contents[0])
        assertEquals(JsonPrimitive("reply"), contents[1])
        assertEquals(Json.parseToJsonElement("""
            [{"type":"text","text":""},{"type":"image_url","image_url":{"url":"data:image/jpeg;base64,Ag=="}}]
        """.trimIndent()), contents[2])
        assertEquals(wire["content"], contents[3])
        assertEquals(JsonPrimitive("last"), contents[4])
    }

    @Test
    fun `legacy request images are used only for the last user message`() {
        val request = request(
            PromptMessage(MessageRole.User, content = "old"),
            PromptMessage(MessageRole.User, content = "new"),
            PromptMessage(MessageRole.Assistant, content = "later reply"),
        ).copy(attachments = listOf(inlineImage("legacy", "AQ==")))
        val contents = OpenRouterAdapter().completionPayload(config, request)["messages"]!!.jsonArray
            .map { it.jsonObject.getValue("content") }

        assertEquals(JsonPrimitive("old"), contents[0])
        assertEquals(
            "data:image/png;base64,AQ==",
            contents[1].jsonArray[1].jsonObject["image_url"]!!.jsonObject["url"]!!.jsonPrimitive.content,
        )
        assertEquals(JsonPrimitive("later reply"), contents[2])
    }

    private val config = ProviderConfig(ProviderCatalog.OPENROUTER, "https://openrouter.test", model = "test")

    private fun request(vararg messages: PromptMessage) = GenerateRequest(
        prompt = PromptBuildResult(messages.toList(), emptyList(), 512, ProviderCatalog.OPENROUTER, PromptDiagnostics(emptyList())),
        preset = GenerationPreset("p", "p", ProviderCatalog.OPENROUTER),
    )

    private fun inlineImage(id: String, data: String) = Attachment(
        id, "$id.png", "image/png", "", metadata = buildJsonObject { put("base64", JsonPrimitive(data)) },
    )

    private fun adapter(body: String, stream: Boolean) = OpenRouterAdapter(
        client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body.toResponseBody((if (stream) "text/event-stream" else "application/json").toMediaType()))
                .build()
        }.build(),
    )
}
