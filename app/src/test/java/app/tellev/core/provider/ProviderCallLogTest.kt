package app.tellev.core.provider

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Protocol
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderCallLogTest {

    private fun cannedResponse(code: Int, body: String, type: MediaType? = null): (okhttp3.Interceptor.Chain) -> Response = { chain ->
        Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code == 404) "Not Found" else "OK")
            .body(body.toResponseBody(type))
            .build()
    }

    private fun clientWith(canned: (okhttp3.Interceptor.Chain) -> Response): OkHttpClient =
        OkHttpClient.Builder()
            // 日志拦截器必须在 canned 之前：应用拦截器不调 chain.proceed 就返回时，
            // 链会停在它那里，排在后面的日志拦截器永远不会执行。
            .addInterceptor(ProviderCallLog.interceptor)
            .addInterceptor(canned)
            .build()

    @Test
    fun `readableBody strips html down to plain text and keeps json as is`() {
        assertEquals(
            "Page not found",
            ProviderCallLog.readableBody("<html><head><title>404</title></head><body><h1>Page not found</h1></body></html>"),
        )
        assertEquals("""{"error":{"message":"bad key"}}""", ProviderCallLog.readableBody("""{"error":{"message":"bad key"}}"""))
        assertEquals("", ProviderCallLog.readableBody("   "))
    }

    @Test
    fun `formatFailure carries status code method path and readable body`() {
        val message = ProviderCallLog.formatFailure(
            code = 404,
            method = "POST",
            url = "https://relay.example.com/v1/chat/completions",
            body = "<html>Page not found</html>",
            fallback = "Not Found",
        )
        assertTrue(message, message.startsWith("HTTP 404 (POST /v1/chat/completions):"))
        assertTrue(message, message.contains("Page not found"))
        // 没有 body 时回退到 fallback 短语
        assertEquals(
            "HTTP 502 (GET /v1/models): Bad Gateway",
            ProviderCallLog.formatFailure(502, "GET", "https://x.test/v1/models", body = "", fallback = "Bad Gateway"),
        )
    }

    @Test
    fun `interceptor records failed calls with no response or URL secrets`() = runBlocking {
        ProviderCallLog.clear()
        val client = clientWith(cannedResponse(404, "<html><h1>Page not found</h1></html>"))
        client.newCall(
            Request.Builder()
                .url("https://relay.example.com/v1/chat/completions?key=SECRET")
                .post("{}".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { assertEquals(404, it.code) }

        val entry = ProviderCallLog.lastFailure()
        assertTrue("expected a recorded failure", entry != null)
        entry!!
        assertEquals(404, entry.code)
        assertEquals("POST", entry.method)
        assertTrue("SECRET" !in entry.url)
        assertTrue("Page not found" !in ProviderCallLog.exportText())
        assertTrue(entry.durationMs >= 0)
    }

    @Test
    fun `interceptor records successful calls without body and clear empties the buffer`() = runBlocking {
        ProviderCallLog.clear()
        val client = clientWith(cannedResponse(200, "{}"))
        client.newCall(Request.Builder().url("https://api.test/v1/models").get().build())
            .execute().use { assertEquals(200, it.code) }

        val entry = ProviderCallLog.lastFailure()
        assertNull("2xx must not count as failure", entry)
        assertTrue(ProviderCallLog.recent().isNotEmpty())
        assertNull(ProviderCallLog.recent().last().detail)

        ProviderCallLog.clear()
        assertTrue(ProviderCallLog.recent().isEmpty())
    }

    @Test
    fun `detail capture keeps pretty request json and tees the streamed response when enabled`() = runBlocking {
        ProviderCallLog.install(null)
        ProviderCallLog.clear()
        ProviderCallLog.setDetailEnabled(true)
        try {
            val sse = listOf(
                """data: {"choices":[{"delta":{"role":"assistant","content":""}}]}""",
                """data: {"choices":[{"delta":{"content":"你好"}}]}""",
                """data: {"choices":[{"delta":{"content":"，世界"}}]}""",
                "data: [DONE]",
                "",
            ).joinToString("\n\n")
            val client = clientWith(cannedResponse(200, sse, "text/event-stream".toMediaType()))
            client.newCall(
                Request.Builder()
                    .url("https://api.test/v1/chat/completions")
                    .post("""{"model":"m","messages":[{"role":"user","content":"hi"}]}""".toRequestBody("application/json".toMediaType()))
                    .build(),
            ).execute().use { response ->
                // 像流式适配器那样逐行读完再关闭；tee 必须在关闭时把全文落下。
                val source = response.body!!.source()
                while (source.readUtf8Line() != null) { /* drain */ }
            }

            val detail = ProviderCallLog.recent().last().detail!!
            assertTrue("tee must finish with the body", detail.complete)
            assertTrue("request should be pretty-printed: ${detail.request}", detail.request!!.contains("\n    \"model\": \"m\""))
            assertEquals(sse, detail.response)
            assertEquals("你好，世界", detail.responseText)
        } finally {
            ProviderCallLog.setDetailEnabled(false)
            ProviderCallLog.install(null)
        }
    }

    @Test
    fun `detail stays off unless the switch is on`() = runBlocking {
        ProviderCallLog.install(null)
        ProviderCallLog.clear()
        val client = clientWith(cannedResponse(200, "{}"))
        client.newCall(
            Request.Builder()
                .url("https://api.test/v1/models")
                .post("""{"a":1}""".toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute().use { it.body!!.string() }
        assertNull("no detail must be kept while disabled", ProviderCallLog.recent().last().detail)
    }

    @Test fun `failure content stays out of persistent and exported logs even with detail enabled`() {
        val file = java.nio.file.Files.createTempFile("tellev-log", ".txt").toFile()
        ProviderCallLog.install(file)
        try {
            for (enabled in listOf(false, true)) {
                ProviderCallLog.clear()
                ProviderCallLog.setDetailEnabled(enabled)
                val client = clientWith(cannedResponse(400, "test-private-body"))
                val request = Request.Builder().url("https://user:test-private-password@relay.invalid/test-private-path?custom=test-private-key").build()
                client.newCall(request).execute().use { assertEquals("test-private-body", it.body!!.string()) }
                assertTrue("test-private" !in file.readText())
                assertTrue("test-private" !in ProviderCallLog.exportText())
                assertEquals(if (enabled) "test-private-body" else null, ProviderCallLog.lastFailure()?.detail?.response)
            }
        } finally {
            ProviderCallLog.clear()
            ProviderCallLog.install(null)
        }
    }

    @Test
    fun `extractText joins sse deltas and unwraps json responses`() {
        // Anthropic: text_delta carries the reply under `text`; thinking_delta is a
        // reasoning field and must not leak into the merged reply text.
        val anthropic = listOf(
            """data: {"type":"content_block_delta","delta":{"type":"thinking_delta","thinking":"let me"}}""",
            """data: {"type":"content_block_delta","delta":{"type":"text_delta","text":"Hi"}}""",
        ).joinToString("\n\n")
        assertEquals("Hi", ProviderCallLog.extractText(anthropic))
        // OpenAI-compatible stream with a separate chain-of-thought field
        val glm = listOf(
            """data: {"choices":[{"delta":{"content":null,"reasoning_content":"有一梦"}}]}""",
            """data: {"choices":[{"delta":{"content":"你好"}}]}""",
        ).joinToString("\n\n")
        assertEquals("你好", ProviderCallLog.extractText(glm))
        // Gemini streaming without alt=sse: a JSON array of chunks
        assertEquals(
            "Hello",
            ProviderCallLog.extractText("""[{"candidates":[{"content":{"parts":[{"text":"Hel"}]}}]},{"candidates":[{"content":{"parts":[{"text":"lo"}]}}]}]"""),
        )
        // OpenAI non-stream
        assertEquals("ok", ProviderCallLog.extractText("""{"choices":[{"message":{"role":"assistant","content":"ok"}}]}"""))
        // Plain-text completion is returned as is
        assertEquals("raw text", ProviderCallLog.extractText("raw text"))
        assertEquals("", ProviderCallLog.extractText("   "))
    }
}
