package app.tellev.core.provider

import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.MessageRole
import app.tellev.core.prompt.PromptBuildResult
import app.tellev.core.prompt.PromptDiagnostics
import app.tellev.core.prompt.PromptMessage
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ST novelai.js:267-268: streaming requests use `/ai/generate-stream`, other
 * requests `/ai/generate`; stream frames are `data: {"token":"..."}`
 * (nai-settings.js:758-772).
 */
class NovelAiAdapterStreamTest {

    @Test
    fun `streaming and non streaming requests pick the matching generation endpoint`() {
        assertEquals(
            "https://api.novelai.net/ai/generate-stream",
            novelAiGenerateUrl("https://api.novelai.net/", stream = true),
        )
        assertEquals(
            "https://api.novelai.net/ai/generate",
            novelAiGenerateUrl("https://api.novelai.net", stream = false),
        )
    }

    @Test
    fun `data frames expose token and keep the output relay fallback`() {
        assertEquals("a", parseNovelAiStreamFrame("data: {\"token\":\"a\"}"))
        assertEquals("relayed", parseNovelAiStreamFrame("data: {\"output\":\"relayed\"}"))
        assertEquals("", parseNovelAiStreamFrame("data: [DONE]"))
        assertEquals("", parseNovelAiStreamFrame(""))
        assertEquals("", parseNovelAiStreamFrame("data: not-json"))
    }

    @Test
    fun `streaming request hits the stream endpoint and body omits stream`() = runBlocking {
        var requestUrl = ""
        var requestBody = ""
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requestUrl = request.url.toString()
            requestBody = Buffer().also { request.body?.writeTo(it) }.readUtf8()
            response(chain, "data: {\"token\":\"a\"}\ndata: {\"token\":\"b\"}\n")
        }.build()

        val chunks = NovelAiAdapter(client = client).streamGenerate(
            ProviderConfig(
                providerType = ProviderCatalog.NOVELAI,
                baseUrl = "https://api.novelai.test/",
                apiKey = "test-key",
                model = "kayra-v1",
            ),
            request(stream = true),
        ).toList()

        val payload = Json.parseToJsonElement(requestBody).jsonObject
        val parameters = payload["parameters"]!!.jsonObject
        val completed = chunks.filterIsInstance<GenerateChunk.Completed>().single()

        assertEquals("https://api.novelai.test/ai/generate-stream", requestUrl)
        assertFalse("NovelAI request bodies have no stream field", "stream" in payload)
        assertEquals("true", parameters["use_string"]?.jsonPrimitive?.content)
        assertEquals("a", chunks.filterIsInstance<GenerateChunk.Delta>()[0].text)
        assertEquals("ab", completed.text)
    }

    @Test
    fun `non streaming request keeps the generate endpoint and reads output`() = runBlocking {
        var requestUrl = ""
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requestUrl = chain.request().url.toString()
            response(chain, """{"output":"full reply"}""")
        }.build()

        val chunks = NovelAiAdapter(client = client).streamGenerate(
            ProviderConfig(ProviderCatalog.NOVELAI, "https://api.novelai.test", "test-key", "kayra-v1"),
            request(stream = false),
        ).toList()

        assertEquals("https://api.novelai.test/ai/generate", requestUrl)
        assertEquals("full reply", chunks.filterIsInstance<GenerateChunk.Completed>().single().text)
        assertTrue(chunks.none { it is GenerateChunk.Delta })
    }

    private fun request(stream: Boolean) = GenerateRequest(
        prompt = PromptBuildResult(
            messages = listOf(PromptMessage(MessageRole.User, content = "hello")),
            stop = emptyList(),
            maxTokens = 64,
            providerType = ProviderCatalog.NOVELAI,
            diagnostics = PromptDiagnostics(emptyList()),
        ),
        preset = GenerationPreset("p", "p", ProviderCatalog.NOVELAI),
        stream = stream,
    )

    private fun response(chain: Interceptor.Chain, body: String): Response =
        Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(body.toResponseBody("text/event-stream".toMediaType()))
            .build()
}
