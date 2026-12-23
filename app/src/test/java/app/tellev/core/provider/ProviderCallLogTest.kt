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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files as NioFiles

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
    fun `formatLine shows duration in seconds`() {
        val entry = ProviderCallLog.Entry(
            timeMs = 0L,
            method = "POST",
            url = "https://api.test/v1/chat/completions",
            code = 200,
            durationMs = 12345L,
        )
        val line = ProviderCallLog.formatLine(entry)
        assertTrue("duration should be in seconds: $line", line.contains("(12.3s)"))
        assertTrue("no raw ms suffix allowed: $line", !line.contains("ms)"))
        // 错误记录（code=null）同样以秒显示
        val err = entry.copy(code = null)
        assertTrue(
            "error line should show seconds: ${ProviderCallLog.formatLine(err)}",
            ProviderCallLog.formatLine(err).startsWith("[API] ERR POST https://api.test/v1/chat/completions (12.3s)"),
        )
        // 类型标签跟随记录类型且可在查看页正文中隐藏
        val comfy = entry.copy(kind = ProviderCallLog.Kind.COMFYUI)
        assertTrue(ProviderCallLog.formatLine(comfy).startsWith("[ComfyUI] HTTP 200 POST"))
        assertFalse(ProviderCallLog.formatLine(comfy, includeKind = false).startsWith("[ComfyUI]"))
        val tts = entry.copy(kind = ProviderCallLog.Kind.TTS)
        assertTrue(ProviderCallLog.formatLine(tts).startsWith("[TTS] HTTP 200 POST"))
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

    @Test
    fun `extractUsage reads openai deepseek anthropic and gemini usage shapes`() {
        // OpenAI 流式：usage 在最后一个 data 事件里，cached_tokens 嵌在 prompt_tokens_details。
        val openai = listOf(
            """data: {"choices":[{"delta":{"content":"hi"}}]}""",
            """data: {"choices":[],"usage":{"prompt_tokens":2000,"completion_tokens":500,"prompt_tokens_details":{"cached_tokens":1240}}}""",
            "data: [DONE]",
        ).joinToString("\n\n")
        val oa = ProviderCallLog.extractUsage(openai)!!
        assertEquals(2000L, oa.inputTokens)
        assertEquals(500L, oa.outputTokens)
        assertEquals(1240L, oa.cachedTokens)
        assertEquals(62.0, oa.hitRatePercent!!, 0.001)

        // DeepSeek 官方字段：hit + miss 合计为输入，hit 为缓存命中。
        val deepseek = """{"usage":{"prompt_tokens":1000,"completion_tokens":100,"prompt_cache_hit_tokens":800,"prompt_cache_miss_tokens":200}}"""
        val ds = ProviderCallLog.extractUsage(deepseek)!!
        assertEquals(1000L, ds.inputTokens)
        assertEquals(100L, ds.outputTokens)
        assertEquals(800L, ds.cachedTokens)
        assertEquals(80.0, ds.hitRatePercent!!, 0.001)

        // Anthropic：input_tokens 不含缓存读写，总输入 = 三者之和。
        val anthropic = listOf(
            """data: {"type":"message_start","message":{"usage":{"input_tokens":10,"cache_read_input_tokens":80,"cache_creation_input_tokens":10,"output_tokens":1}}}""",
            """data: {"type":"message_delta","usage":{"output_tokens":20}}""",
        ).joinToString("\n\n")
        val ant = ProviderCallLog.extractUsage(anthropic)!!
        assertEquals(100L, ant.inputTokens)
        assertEquals(20L, ant.outputTokens)
        assertEquals(80L, ant.cachedTokens)
        assertEquals(80.0, ant.hitRatePercent!!, 0.001)

        // Gemini usageMetadata。
        val gemini = """{"candidates":[],"usageMetadata":{"promptTokenCount":500,"candidatesTokenCount":120,"cachedContentTokenCount":300}}"""
        val gm = ProviderCallLog.extractUsage(gemini)!!
        assertEquals(500L, gm.inputTokens)
        assertEquals(120L, gm.outputTokens)
        assertEquals(300L, gm.cachedTokens)
        assertEquals(60.0, gm.hitRatePercent!!, 0.001)

        assertNull("no usage object means unknown", ProviderCallLog.extractUsage("""{"choices":[{"message":{"content":"hi"}}]}"""))
    }

    @Test
    fun `api usage is captured even with detail off and skipped for non-api kinds`() = runBlocking {
        ProviderCallLog.install(null, null, null)
        ProviderCallLog.clear()
        try {
            val sse = listOf(
                """data: {"choices":[{"delta":{"content":"你好"}}]}""",
                """data: {"choices":[],"usage":{"prompt_tokens":100,"completion_tokens":20,"prompt_tokens_details":{"cached_tokens":50}}}""",
                "data: [DONE]",
                "",
            ).joinToString("\n\n")
            val apiClient = typedClient(ProviderCallLog.Kind.API) { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(sse.toResponseBody("text/event-stream".toMediaType()))
                    .build()
            }
            apiClient.newCall(
                Request.Builder().url("https://api.test/v1/chat/completions")
                    .post("{}".toRequestBody("application/json".toMediaType())).build(),
            ).execute().use { it.body!!.string() }

            val apiEntry = ProviderCallLog.recent().last()
            assertNull("detail stays off", apiEntry.detail)
            val usage = apiEntry.usage!!
            assertEquals(100L, usage.inputTokens)
            assertEquals(20L, usage.outputTokens)
            assertEquals(50L, usage.cachedTokens)
            assertEquals(50.0, usage.hitRatePercent!!, 0.001)

            // 非 API 类型即使响应体里有 usage 也不统计。
            val ttsJson = """{"usage":{"prompt_tokens":10,"completion_tokens":5}}"""
            val ttsClient = typedClient(ProviderCallLog.Kind.TTS) { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(ttsJson.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            ttsClient.newCall(Request.Builder().url("http://127.0.0.1:8092/v1/audio/voices").get().build())
                .execute().use { it.body!!.string() }
            assertNull(ProviderCallLog.recent().last().usage)
        } finally {
            ProviderCallLog.install(null, null, null)
        }
    }

    @Test
    fun `api entry appears with request body immediately before the response arrives`() {
        ProviderCallLog.install(null, null, null)
        ProviderCallLog.clear()
        ProviderCallLog.setDetailEnabled(true)
        val proceedReached = java.util.concurrent.CountDownLatch(1)
        val releaseResponse = java.util.concurrent.CountDownLatch(1)
        val done = java.util.concurrent.CountDownLatch(1)
        try {
            val client = typedClient(ProviderCallLog.Kind.API) { chain ->
                proceedReached.countDown()
                releaseResponse.await(5, java.util.concurrent.TimeUnit.SECONDS)
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"choices":[{"message":{"content":"ok"}}]}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            val worker = Thread {
                try {
                    client.newCall(
                        Request.Builder().url("https://api.test/v1/chat/completions")
                            .post("""{"model":"m","messages":[]}""".toRequestBody("application/json".toMediaType()))
                            .build(),
                    ).execute().use { it.body!!.string() }
                } finally {
                    done.countDown()
                }
            }
            worker.start()
            assertTrue("request should reach the network layer", proceedReached.await(5, java.util.concurrent.TimeUnit.SECONDS))

            val pending = ProviderCallLog.recent().last()
            assertTrue("entry must exist before the response arrives", pending.pending)
            assertNull(pending.code)
            assertTrue(ProviderCallLog.formatLine(pending).contains("请求中…"))
            assertTrue(
                "request body must be visible immediately: ${pending.detail?.request}",
                pending.detail?.request!!.contains("\"model\": \"m\""),
            )
            assertFalse(pending.detail!!.complete)

            releaseResponse.countDown()
            assertTrue(done.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val finished = ProviderCallLog.recent().last()
            assertFalse(finished.pending)
            assertEquals(200, finished.code)
            assertTrue(finished.detail!!.complete)
            assertTrue(finished.detail!!.response!!.contains("ok"))
        } finally {
            releaseResponse.countDown()
            ProviderCallLog.setDetailEnabled(false)
            ProviderCallLog.install(null, null, null)
        }
    }

    private fun typedClient(
        kind: ProviderCallLog.Kind,
        canned: (okhttp3.Interceptor.Chain) -> Response,
    ): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(ProviderCallLog.interceptorFor(kind))
        .addInterceptor(canned)
        .build()

    private fun tempStore(): File {
        val dir = NioFiles.createTempDirectory("provider-log-test").toFile()
        return File(dir, "run-log.json")
    }

    @Test
    fun `binary responses are summarized instead of captured as text`() = runBlocking {
        ProviderCallLog.install(null, null, null)
        ProviderCallLog.clear()
        ProviderCallLog.setDetailEnabled(true)
        try {
            val payload = ByteArray(1024) { 0x7f.toByte() }
            val client = typedClient(ProviderCallLog.Kind.TTS) { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(payload.toResponseBody("audio/wav".toMediaType()))
                    .build()
            }
            client.newCall(
                Request.Builder()
                    .url("http://127.0.0.1:8092/v1/audio/speech")
                    .post("""{"input":"你好","voice":"default"}""".toRequestBody("application/json".toMediaType()))
                    .build(),
            ).execute().use { response -> assertEquals(1024, response.body!!.bytes().size) }

            val entry = ProviderCallLog.recent().last()
            assertEquals(ProviderCallLog.Kind.TTS, entry.kind)
            val detail = entry.detail!!
            assertTrue(detail.complete)
            assertTrue(detail.binary)
            assertTrue("binary summary expected: ${detail.response}", detail.response!!.contains("binary audio/wav"))
            assertTrue(detail.response!!.contains("1024 bytes"))
            assertEquals("", detail.responseText)
            assertTrue("request JSON must still be captured", detail.request!!.contains("\"input\""))
        } finally {
            ProviderCallLog.setDetailEnabled(false)
            ProviderCallLog.install(null, null, null)
        }
    }

    @Test
    fun `comfyui history polling is coalesced until the job finishes`() = runBlocking {
        ProviderCallLog.install(null, null, null)
        ProviderCallLog.clear()
        try {
            var historyCalls = 0
            val client = typedClient(ProviderCallLog.Kind.COMFYUI) { chain ->
                val request = chain.request()
                val body = when {
                    request.url.encodedPath.endsWith("/history/pid-1") -> {
                        historyCalls++
                        if (historyCalls < 3) "{}"
                        else """{"pid-1":{"status":{"status_str":"success","completed":true},"outputs":{"9":{"images":[{"filename":"a.png","subfolder":"","type":"output"}]}}}}"""
                    }
                    else -> """{"prompt_id":"pid-1"}"""
                }
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            client.newCall(
                Request.Builder().url("http://comfy.test/prompt").post("{}".toRequestBody("application/json".toMediaType())).build(),
            ).execute().use { it.body!!.string() }
            repeat(3) {
                client.newCall(Request.Builder().url("http://comfy.test/history/pid-1").get().build())
                    .execute().use { it.body!!.string() }
            }

            val entries = ProviderCallLog.recent()
            assertEquals("only submit + final history should be logged", 2, entries.size)
            assertTrue(entries.all { it.kind == ProviderCallLog.Kind.COMFYUI })
            assertEquals("http://comfy.test/...", entries.last().url)
        } finally {
            ProviderCallLog.install(null, null, null)
        }
    }

    @Test
    fun `persisted log reloads only the last 50 summaries and never writes details`() = runBlocking {
        val store = tempStore()
        ProviderCallLog.install(null, null, store)
        ProviderCallLog.clear()
        ProviderCallLog.setDetailEnabled(true)
        try {
            val client = typedClient(ProviderCallLog.Kind.API) { chain ->
                val body = """{"choices":[{"message":{"content":"reply-${chain.request().url.queryParameter("i")}"}}],"usage":{"prompt_tokens":1000,"completion_tokens":200,"prompt_tokens_details":{"cached_tokens":600}}}"""
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            repeat(55) { i ->
                client.newCall(
                    Request.Builder()
                        .url("https://api.test/v1/chat/completions?i=$i")
                        .post("""{"i":$i}""".toRequestBody("application/json".toMediaType()))
                        .build(),
                ).execute().use { it.body!!.string() }
            }
            ProviderCallLog.flushPersistForTest()
            assertTrue("store file should exist", store.exists())
            assertEquals(55, ProviderCallLog.recent().size)
            assertEquals(30, ProviderCallLog.recent().count { it.detail != null })
            val detail = ProviderCallLog.recent().last().detail!!
            assertTrue(detail.complete)
            assertTrue(detail.request!!.contains("\"i\": 54"))
            assertTrue(detail.response!!.contains("reply-54"))
            val onDisk = store.readText()
            assertFalse(onDisk.contains("reply-"))
            assertFalse(onDisk.contains("i="))
            assertFalse(onDisk.contains("request"))
            assertFalse(onDisk.contains("response"))

            // 模拟重启：清掉内存后从同一文件重新安装加载
            ProviderCallLog.install(null, null, store)
            val loaded = ProviderCallLog.recent()
            assertEquals(50, loaded.size)
            assertTrue(loaded.all { it.url == "https://api.test/..." })
            assertTrue(loaded.all { it.kind == ProviderCallLog.Kind.API })
            assertTrue(loaded.all { it.detail == null })
            val usage = loaded.last().usage!!
            assertEquals(1000L, usage.inputTokens)
            assertEquals(200L, usage.outputTokens)
            assertEquals(600L, usage.cachedTokens)
            assertEquals(60.0, usage.hitRatePercent!!, 0.001)

            ProviderCallLog.clear()
            assertFalse("clear must remove the local store", store.exists())
            assertTrue(ProviderCallLog.recent().isEmpty())
        } finally {
            ProviderCallLog.setDetailEnabled(false)
            ProviderCallLog.install(null, null, null)
            store.delete()
        }
    }
}
