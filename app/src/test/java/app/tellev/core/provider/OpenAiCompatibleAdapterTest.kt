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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAiCompatibleAdapterTest {
    @Test
    fun `vision payload keeps images on individual user floors and falls back only for legacy requests`() {
        val first = Attachment("first", "first.png", "image/png", "first.png")
        val second = Attachment("second", "second.png", "image/png", "second.png")
        val adapter = OpenAiCompatibleAdapter(resolveAttachmentBytes = {
            when (it) {
                first -> byteArrayOf(1)
                second -> byteArrayOf(2)
                else -> null
            }
        })
        val config = config("vision").copy(options = buildJsonObject { put("supportsVision", true) })
        val base = generateRequest(true, GenerationPreset("p", "p", "openai-compatible"))
        val messages = listOf(
            PromptMessage(MessageRole.User, content = "first", attachments = listOf(first)),
            PromptMessage(MessageRole.Assistant, content = "reply"),
            PromptMessage(MessageRole.User, content = "", attachments = listOf(second)),
            PromptMessage(MessageRole.Assistant, content = "later reply"),
        )
        val request = base.copy(prompt = base.prompt.copy(messages = messages), attachments = listOf(first))
        val contents = adapter.completionPayload(config, request)["messages"]!!.jsonArray
            .map { it.jsonObject.getValue("content") }
        assertEquals(Json.parseToJsonElement("""
            [
              [{"type":"text","text":"first"},{"type":"image_url","image_url":{"url":"data:image/png;base64,AQ=="}}],
              "reply",
              [{"type":"text","text":""},{"type":"image_url","image_url":{"url":"data:image/png;base64,Ag=="}}],
              "later reply"
            ]
        """.trimIndent()).jsonArray.toList(), contents)

        val legacy = request.copy(prompt = base.prompt.copy(messages = messages.map { it.copy(attachments = emptyList()) }))
        val legacyContents = adapter.completionPayload(config, legacy)["messages"]!!.jsonArray
            .map { it.jsonObject.getValue("content") }
        assertEquals(listOf(JsonPrimitive("first"), JsonPrimitive("reply")), legacyContents.take(2))
        assertEquals("data:image/png;base64,AQ==", legacyContents[2].jsonArray[1].jsonObject["image_url"]!!
            .jsonObject["url"]!!.jsonPrimitive.content)
        assertEquals(JsonPrimitive("later reply"), legacyContents[3])
    }

    @Test
    fun `reasoning field supplies missing reasoning content in delta and message`() = runBlocking {
        val preset = GenerationPreset("p", "p", "openai-compatible")
        for (stream in listOf(true, false)) {
            val fields = """{"reasoning_content":"","reasoning":"thought","content":"answer"}"""
            val body = if (stream) {
                "data: {\"choices\":[{\"delta\":$fields}]}\ndata: [DONE]\n"
            } else """{"choices":[{"message":$fields}]}"""
            val adapter = OpenAiCompatibleAdapter(client = client {
                response(it, 200, body, if (stream) "text/event-stream" else "application/json")
            })
            val chunks = adapter.streamGenerate(config("test"), generateRequest(stream, preset)).toList()
            assertEquals(GenerateChunk.Completed("answer", reasoning = "thought"), chunks.last())
            if (stream) assertEquals(GenerateChunk.Delta("", reasoning = "thought"), chunks.first())
        }
    }

    @Test
    fun `gateway code and nested detail errors in HTTP 200 SSE frames fail generation`() = runBlocking {
        val preset = GenerationPreset("p", "p", "openai-compatible")
        for (frame in listOf(
            """{"code":429,"message":"rate limited"}""",
            """{"detail":{"error":{"message":"rate limited"}}}""",
        )) {
            val wire = "data: $frame\ndata: [DONE]\n"
            val adapter = OpenAiCompatibleAdapter(client = client { response(it, 200, wire, "text/event-stream") })
            val chunks = adapter.streamGenerate(config("test"), generateRequest(true, preset)).toList()
            assertEquals("rate limited", (chunks.single() as GenerateChunk.Failed).error.message)
        }
    }

    @Test fun `blank names in later tool deltas preserve the original function name`() = runBlocking {
        val wire = """
            data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call1","function":{"name":"creation_tool","arguments":""}}]}}]}
            data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"name":"","arguments":"{\"name\":\"read_card\",\"arguments\":{}}"}}]},"finish_reason":"tool_calls"}]}
            data: [DONE]
        """.trimIndent()
        val adapter = OpenAiCompatibleAdapter(client = client { response(it, 200, wire, "text/event-stream") })
        val result = adapter.streamGenerate(config("test"),
            generateRequest(true, GenerationPreset("p", "p", "openai-compatible"))).toList()
            .filterIsInstance<GenerateChunk.Completed>().single()
        assertEquals("creation_tool", result.toolCalls!!.single().jsonObject["function"]!!.jsonObject["name"]!!.jsonPrimitive.content)
    }
    @Test
    fun `creation stream reports EOF during reasoning instead of completing partial reply`() = runBlocking {
        val wire = "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"还在思考\"}}]}\n"
        val adapter = OpenAiCompatibleAdapter(client = client {
            response(it, 200, wire, "text/event-stream")
        })
        val request = generateRequest(true, GenerationPreset("p", "p", "openai-compatible"))
            .copy(metadata = buildJsonObject { put("require_stream_terminator", JsonPrimitive(true)) })
        val chunks = adapter.streamGenerate(config("test"), request).toList()
        assertTrue(chunks.any { it is GenerateChunk.Delta && it.reasoning == "还在思考" })
        assertEquals("provider_incomplete_stream", chunks.filterIsInstance<GenerateChunk.Failed>().single().error.code)
        assertTrue(chunks.none { it is GenerateChunk.Completed })
    }

    @Test
    fun `relay error terminates response and a later request can succeed`() = runBlocking {
        for (stream in listOf(false, true)) for (partial in listOf(false, true)) {
            var requests = 0
            val adapter = OpenAiCompatibleAdapter(client = client { chain ->
                requests++
                val payload = if (requests == 1) {
                    if (stream) {
                        (if (partial) "data: {\"choices\":[{\"delta\":{\"content\":\"partial\"}}]}\n" else "") +
                            "data: {\"error\":{\"message\":\"upstream unavailable\"}}\n" +
                            "data: {\"choices\":[{\"delta\":{\"content\":\"must not save\"}}]}\n"
                    } else """{"error":{"message":"upstream unavailable"}}"""
                } else if (stream) {
                    "data: {\"choices\":[{\"delta\":{\"content\":\"recovered\"}}]}\ndata: [DONE]\n"
                } else """{"choices":[{"message":{"content":"recovered"}}]}"""
                response(chain, 200, payload, if (stream) "text/event-stream" else "application/json")
            })
            val request = generateRequest(stream, GenerationPreset("p", "p", "openai-compatible"))
            val failed = adapter.streamGenerate(config("test"), request).toList()
            assertEquals("upstream unavailable", failed.filterIsInstance<GenerateChunk.Failed>().single().error.message)
            assertTrue(failed.none { it is GenerateChunk.Completed })
            assertTrue(failed.filterIsInstance<GenerateChunk.Delta>().none { it.text == "must not save" })
            val recovered = adapter.streamGenerate(config("other-model"), request).toList()
            assertEquals("recovered", recovered.filterIsInstance<GenerateChunk.Completed>().single().text)
        }
    }

    @Test
    fun `non SSE relay failure cannot become an empty saved reply`() = runBlocking {
        for (payload in listOf("", "<html>gateway error</html>", """{"error":"overloaded"}""")) {
            val adapter = OpenAiCompatibleAdapter(client = client { response(it, 200, payload) })
            val chunks = adapter.streamGenerate(config("test"),
                generateRequest(true, GenerationPreset("p", "p", "openai-compatible"))).toList()
            assertEquals(1, chunks.filterIsInstance<GenerateChunk.Failed>().size)
            assertTrue(chunks.none { it is GenerateChunk.Completed })
        }
    }

    @Test
    fun `response diagnostics are opt in and contain response frames rather than credentials`() = runBlocking {
        val wire = "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n"
        val adapter = OpenAiCompatibleAdapter(client = client { response(it, 200, wire, "text/event-stream") })
        val base = generateRequest(true, GenerationPreset("p", "p", "openai-compatible"))
        val normal = adapter.streamGenerate(config(model = "custom-model"), base).toList().filterIsInstance<GenerateChunk.Completed>().single()
        assertNull(normal.providerDiagnostics)
        val diagnostic = adapter.streamGenerate(config(model = "custom-model"), base.copy(metadata = buildJsonObject {
            put("capture_response_diagnostics", JsonPrimitive(true))
        })).toList().filterIsInstance<GenerateChunk.Completed>().single().providerDiagnostics!!
        assertEquals("1", diagnostic["dataFrames"]!!.jsonPrimitive.content)
        assertTrue(diagnostic["responseSample"]!!.jsonPrimitive.content.contains("finish_reason"))
        assertFalse(diagnostic.toString().contains("Bearer"))
    }


    @Test
    fun `stream and nonstream preserve independent response channels including no body`() = runBlocking {
        for (stream in listOf(false, true)) for (body in listOf("answer", "")) {
            val fields = "\"content\":\"$body\",\"reasoning_content\":\"thought </reasoning> literal\""
            val payload = if (stream) {
                "data: {\"choices\":[{\"delta\":{$fields},\"finish_reason\":\"length\"}]}\n\ndata: [DONE]\n"
            } else "{\"choices\":[{\"message\":{$fields},\"finish_reason\":\"length\"}]}"
            val adapter = OpenAiCompatibleAdapter(client = client { chain -> response(chain, 200, payload, if (stream) "text/event-stream" else "application/json") })
            val chunks = adapter.streamGenerate(
                ProviderConfig("openai-compatible", "https://example.test", model = "test"),
                generateRequest(stream, GenerationPreset("test", "Test", "openai-compatible")),
            ).toList()
            val done = chunks.filterIsInstance<GenerateChunk.Completed>().single()
            assertEquals(body, done.text)
            assertEquals("thought </reasoning> literal", done.reasoning)
            assertEquals("length", done.finishReason)
            if (stream) {
                assertEquals(body, chunks.filterIsInstance<GenerateChunk.Delta>().joinToString("") { it.text })
                assertEquals(done.reasoning, chunks.filterIsInstance<GenerateChunk.Delta>().joinToString("") { it.reasoning })
            }
        }
    }

    @Test
    fun `deepseek status checks chat endpoint after models endpoint`() = runBlocking {
        val paths = mutableListOf<String>()
        val client = client { chain ->
            val request = chain.request()
            paths += "${request.method} ${request.url.encodedPath}"
            when (request.url.encodedPath) {
                "/models" -> response(chain, 200, """{"data":[{"id":"deepseek-v4-flash"}]}""")
                "/chat/completions" -> response(chain, 400, "chat payload rejected")
                else -> response(chain, 500, "unexpected")
            }
        }
        val adapter = OpenAiCompatibleAdapter(
            client = client,
            providerId = ProviderCatalog.DEEPSEEK,
            defaultModel = "deepseek-v4-flash",
            modelsPath = "/models",
            chatCompletionsPath = "/chat/completions",
        )

        val status = adapter.checkStatus(
            ProviderConfig(
                providerType = ProviderCatalog.DEEPSEEK,
                baseUrl = "https://api.deepseek.test",
                apiKey = "secret",
                model = "deepseek-v4-flash",
            ),
        )

        assertFalse(status.available)
        // 失败消息现在带状态码与请求路径（见 ProviderCallLog.formatFailure），
        // 便于直接看出是哪个端点 404/400；断言覆盖路径与响应体两部分。
        assertEquals("HTTP 400 (POST /chat/completions): chat payload rejected", status.message)
        assertEquals(listOf("GET /models", "POST /chat/completions"), paths)
    }

    @Test
    fun `checkStatus falls back to chat completions when model listing is unavailable`() = runBlocking {
        val paths = mutableListOf<String>()
        val client = client { chain ->
            val request = chain.request()
            paths += "${request.method} ${request.url.encodedPath}"
            when (request.url.encodedPath) {
                "/models" -> response(chain, 404, "{}")
                "/chat/completions" -> response(chain, 200, """{"choices":[{"message":{"content":"ok"}}]}""")
                else -> response(chain, 500, "{}")
            }
        }
        val adapter = OpenAiCompatibleAdapter(
            client = client,
            defaultModel = "fallback-model",
            modelsPath = "/models",
            chatCompletionsPath = "/chat/completions",
        )

        val status = adapter.checkStatus(config(model = null))

        assertTrue(status.available)
        assertEquals(listOf("GET /models", "POST /chat/completions"), paths)
    }

    @Test
    fun `listModels returns configured fallback model when model listing fails`() = runBlocking {
        val client = client { chain -> response(chain, 404, "{}") }
        val adapter = OpenAiCompatibleAdapter(
            client = client,
            defaultModel = "default-model",
            modelsPath = "/models",
        )

        val models = adapter.listModels(config(model = "configured-model"))

        assertEquals(listOf("configured-model"), models.map { it.id })
    }

    @Test
    fun `checkStatus requires model when model listing is disabled`() = runBlocking {
        val adapter = OpenAiCompatibleAdapter(
            client = client { chain -> response(chain, 500, "{}") },
            modelsPath = "/models",
            chatCompletionsPath = "/chat/completions",
            supportsModelListing = false,
        )

        val status = adapter.checkStatus(config(model = null))

        assertFalse(status.available)
        assertTrue(status.message.contains("model", ignoreCase = true))
    }

    @Test
    fun `checkStatus posts chat request when model listing is disabled`() = runBlocking {
        val paths = mutableListOf<String>()
        val client = client { chain ->
            val request = chain.request()
            paths += "${request.method} ${request.url.encodedPath}"
            response(chain, 200, """{"choices":[{"message":{"content":"ok"}}]}""")
        }
        val adapter = OpenAiCompatibleAdapter(
            client = client,
            modelsPath = "/models",
            chatCompletionsPath = "/chat/completions",
            supportsModelListing = false,
        )

        val status = adapter.checkStatus(config(model = "endpoint-id"))

        assertTrue(status.available)
        assertEquals(listOf("POST /chat/completions"), paths)
    }

    @Test
    fun `custom profile normalizes v1 and sends only enabled compatibility fields`() = runBlocking {
        var capturedPath = ""
        var capturedAuthorization: String? = null
        var capturedProxyHeader: String? = null
        var capturedBody = ""
        val client = client { chain ->
            val request = chain.request()
            capturedPath = request.url.encodedPath
            capturedAuthorization = request.header("X-API-Key")
            capturedProxyHeader = request.header("X-Proxy")
            capturedBody = Buffer().also { request.body?.writeTo(it) }.readUtf8()
            response(chain, 200, """{"choices":[{"message":{"content":"ok"},"finish_reason":"stop"}]}""")
        }
        val adapter = OpenAiCompatibleAdapter(client = client)
        val config = ProviderConfig(
            providerType = ProviderCatalog.OPENAI_COMPATIBLE,
            baseUrl = "https://example.test/v1/",
            apiKey = "secret",
            model = "custom-model",
            headers = mapOf("X-Proxy" to "edge"),
            options = buildJsonObject {
                put("modelsPath", JsonPrimitive("/v1/models"))
                put("chatCompletionsPath", JsonPrimitive("/v1/chat/completions"))
                put("authHeader", JsonPrimitive("X-API-Key"))
                put("authScheme", JsonPrimitive(""))
                put("includeUsage", JsonPrimitive(false))
                put("supportsTopK", JsonPrimitive(false))
                put("maxTokensField", JsonPrimitive("max_completion_tokens"))
                put("extraBody", buildJsonObject {
                    put("vendor_flag", JsonPrimitive(true))
                    put("model", JsonPrimitive("must-not-override"))
                })
            },
        )

        adapter.streamGenerate(
            config,
            generateRequest(
                stream = false,
                preset = GenerationPreset(
                    id = "preset",
                    name = "preset",
                    providerType = ProviderCatalog.OPENAI_COMPATIBLE,
                    topK = 40,
                ),
            ),
        ).toList()

        val payload = Json.parseToJsonElement(capturedBody).jsonObject
        assertEquals("/v1/chat/completions", capturedPath)
        assertEquals("secret", capturedAuthorization)
        assertEquals("edge", capturedProxyHeader)
        assertEquals("custom-model", payload["model"]?.jsonPrimitive?.content)
        assertEquals("77", payload["max_completion_tokens"]?.jsonPrimitive?.content)
        assertEquals("true", payload["vendor_flag"]?.jsonPrimitive?.content)
        assertNull(payload["top_k"])
        assertNull(payload["stream_options"])
    }

    @Test
    fun `deepseek stream keeps reasoning separate and accepts usage-only chunks`() = runBlocking {
        var capturedBody = ""
        var capturedPath = ""
        var capturedAuthorization: String? = null
        var capturedInjectedHeader: String? = null
        val client = client { chain ->
            val request = chain.request()
            capturedBody = Buffer().also { request.body?.writeTo(it) }.readUtf8()
            capturedPath = request.url.encodedPath
            capturedAuthorization = request.header("Authorization")
            capturedInjectedHeader = request.header("X-Injected")
            response(
                chain,
                200,
                "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"think\"}}]}\r\n" +
                    "data: {\"choices\":[{\"delta\":{\"content\":\"answer\"},\"finish_reason\":\"stop\"}]}\r\n" +
                    "data: {\"choices\":[],\"usage\":{\"total_tokens\":9}}\r\n" +
                    "data: [DONE]\r\n",
                "text/event-stream",
            )
        }
        val adapter = OpenAiCompatibleAdapter(
            client = client,
            providerId = ProviderCatalog.DEEPSEEK,
            defaultModel = "deepseek-v4-flash",
            modelsPath = "/models",
            chatCompletionsPath = "/chat/completions",
        )
        val preset = GenerationPreset(
            id = "deepseek",
            name = "deepseek",
            providerType = ProviderCatalog.DEEPSEEK,
            topK = 50,
            presencePenalty = 0.5,
            frequencyPenalty = 0.5,
            seed = 42,
            raw = buildJsonObject {
                put("thinking", buildJsonObject { put("type", JsonPrimitive("enabled")) })
            },
        )

        val chunks = adapter.streamGenerate(
            ProviderConfig(
                providerType = ProviderCatalog.DEEPSEEK,
                baseUrl = "https://api.deepseek.test",
                apiKey = "secret",
                model = "deepseek-v4-flash",
                headers = mapOf(
                    "Authorization" to "Bearer wrong-key",
                    "X-Injected" to "must-not-be-sent",
                ),
                options = buildJsonObject {
                    put("chatCompletionsPath", JsonPrimitive("/wrong/path"))
                    put("authHeader", JsonPrimitive("X-Wrong-Auth"))
                    put("authScheme", JsonPrimitive("Raw"))
                    put("extraBody", buildJsonObject { put("injected", JsonPrimitive(true)) })
                },
            ),
            generateRequest(stream = true, preset = preset),
        ).toList()
        val completed = chunks.filterIsInstance<GenerateChunk.Completed>().single()
        val payload = Json.parseToJsonElement(capturedBody).jsonObject

        assertEquals("answer", completed.text)
        assertEquals("think", completed.reasoning)
        assertEquals("9", completed.usage?.get("total_tokens")?.jsonPrimitive?.content)
        assertTrue(payload["thinking"] is JsonObject)
        assertNull(payload["top_k"])
        assertNull(payload["stream_options"])
        assertNull(payload["presence_penalty"])
        assertNull(payload["frequency_penalty"])
        assertNull(payload["seed"])
        assertNull(payload["injected"])
        assertEquals("/chat/completions", capturedPath)
        assertEquals("Bearer secret", capturedAuthorization)
        assertNull(capturedInjectedHeader)
    }

    @Test
    fun `negative SillyTavern seed sentinel is omitted`() = runBlocking {
        var capturedBody = ""
        val client = client { chain ->
            capturedBody = Buffer().also { chain.request().body?.writeTo(it) }.readUtf8()
            response(
                chain,
                200,
                "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}\n" +
                    "data: [DONE]\n",
                "text/event-stream",
            )
        }

        OpenAiCompatibleAdapter(client = client).streamGenerate(
            config(model = "custom-model"),
            generateRequest(
                stream = true,
                preset = GenerationPreset("p", "p", "openai-compatible", seed = -1),
            ),
        ).toList()

        val payload = Json.parseToJsonElement(capturedBody).jsonObject
        assertNull(payload["seed"])
    }

    @Test
    fun `effective preset sampling is sent while preset routing model is ignored`() = runBlocking {
        var capturedBody = ""
        val client = client { chain ->
            capturedBody = Buffer().also { chain.request().body?.writeTo(it) }.readUtf8()
            response(chain, 200, """{"choices":[{"message":{"content":"ok"},"finish_reason":"stop"}]}""")
        }
        val preset = GenerationPreset(
            id = "preset-file-not-a-model",
            name = "capture",
            providerType = ProviderCatalog.OPENAI_COMPATIBLE,
            temperature = 0.65,
            topP = 0.5,
            presencePenalty = 0.2,
            frequencyPenalty = 0.3,
            seed = 7,
            stop = listOf("STOP"),
            raw = buildJsonObject {
                put("openai_model", JsonPrimitive("must-not-apply"))
                put("custom_url", JsonPrimitive("https://must-not-apply.test"))
            },
        )

        OpenAiCompatibleAdapter(client = client).streamGenerate(
            config(model = "configured-model"),
            generateRequest(stream = false, preset = preset),
        ).toList()

        val payload = Json.parseToJsonElement(capturedBody).jsonObject
        assertEquals("configured-model", payload["model"]?.jsonPrimitive?.content)
        assertEquals("0.65", payload["temperature"]?.jsonPrimitive?.content)
        assertEquals("0.5", payload["top_p"]?.jsonPrimitive?.content)
        assertEquals("0.2", payload["presence_penalty"]?.jsonPrimitive?.content)
        assertEquals("0.3", payload["frequency_penalty"]?.jsonPrimitive?.content)
        assertEquals("7", payload["seed"]?.jsonPrimitive?.content)
        assertEquals("STOP", payload["stop"]?.jsonArray?.single()?.jsonPrimitive?.content)
        assertEquals("77", payload["max_tokens"]?.jsonPrimitive?.content)
    }

    @Test
    fun `stream reassembles tool call deltas`() = runBlocking {
        val client = client { chain ->
            response(
                chain,
                200,
                "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_1\",\"function\":{\"name\":\"lookup\",\"arguments\":\"\"}}]}}]}\n" +
                    "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"{\\\"q\\\":\\\"道渊\\\"}\"}}]},\"finish_reason\":\"tool_calls\"}]}\n" +
                    "data: [DONE]\n",
                "text/event-stream",
            )
        }
        val completed = OpenAiCompatibleAdapter(client = client).streamGenerate(
            config(model = "custom-model"),
            generateRequest(stream = true, preset = GenerationPreset("p", "p", "openai-compatible")),
        ).toList().filterIsInstance<GenerateChunk.Completed>().single()

        val toolCalls = completed.toolCalls ?: JsonArray(emptyList())
        assertEquals("call_1", toolCalls[0].jsonObject["id"]?.jsonPrimitive?.content)
        assertEquals(
            "{\"q\":\"道渊\"}",
            toolCalls[0].jsonObject["function"]?.jsonObject?.get("arguments")?.jsonPrimitive?.content,
        )
    }

    @Test
    fun `terminal chunk without delta still reports its finish reason`() = runBlocking {
        val client = client { chain ->
            response(
                chain,
                200,
                "data: {\"choices\":[{\"delta\":{\"content\":\"<tool_call>{\\\"name\\\":\\\"read_card\\\"}\"}}]}\n" +
                    "data: {\"choices\":[{\"finish_reason\":\"stop\"}]}\n",
                "text/event-stream",
            )
        }
        val completed = OpenAiCompatibleAdapter(client = client).streamGenerate(
            config(model = "custom-model"),
            generateRequest(stream = true, preset = GenerationPreset("p", "p", "openai-compatible")),
        ).toList().filterIsInstance<GenerateChunk.Completed>().single()

        assertEquals("stop", completed.finishReason)
        assertEquals("<tool_call>{\"name\":\"read_card\"}", completed.text)
    }

    @Test
    fun `creation native tool contract cannot be replaced by chat extra body`() = runBlocking {
        var captured = ""
        val adapter = OpenAiCompatibleAdapter(client = client { chain ->
            captured = chain.request().body?.let { body -> Buffer().apply { body.writeTo(this) }.readUtf8() }.orEmpty()
            response(chain, 200, """{"choices":[{"message":{"content":"ok"}}]}""")
        })
        val config = config("model").copy(options = buildJsonObject {
            put("extraBody", buildJsonObject {
                put("tools", JsonArray(emptyList()))
                put("tool_choice", "none")
                put("max_tokens", 1)
                put("stop", JsonArray(listOf(JsonPrimitive("<tool_call>"))))
            })
        })
        val tool = buildJsonObject {
            put("type", "function")
            put("function", buildJsonObject { put("name", "creation_tool") })
        }
        val request = generateRequest(false, GenerationPreset("p", "p", "openai-compatible"))
            .copy(metadata = buildJsonObject {
                put("creation_agent", true)
                put("tools", JsonArray(listOf(tool)))
                put("tool_choice", "auto")
            })
        adapter.streamGenerate(config, request).toList()
        val payload = Json.parseToJsonElement(captured).jsonObject
        assertEquals("creation_tool", payload["tools"]!!.jsonArray.single()
            .jsonObject["function"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        assertEquals("auto", payload["tool_choice"]!!.jsonPrimitive.content)
        assertEquals("77", payload["max_tokens"]!!.jsonPrimitive.content)
        assertFalse("stop" in payload)
    }


    private fun generateRequest(stream: Boolean, preset: GenerationPreset) = GenerateRequest(
        prompt = PromptBuildResult(
            messages = listOf(
                PromptMessage(MessageRole.System, content = "system"),
                PromptMessage(MessageRole.User, content = "hello"),
            ),
            stop = emptyList(),
            maxTokens = 77,
            providerType = preset.providerType,
            diagnostics = PromptDiagnostics(activatedWorldEntryIds = emptyList()),
        ),
        preset = preset,
        stream = stream,
    )


    private fun config(model: String?) = ProviderConfig(
        providerType = ProviderCatalog.OPENAI_COMPATIBLE,
        baseUrl = "https://example.test",
        apiKey = "test-key",
        model = model,
    )

    private fun client(interceptor: Interceptor): OkHttpClient =
        OkHttpClient.Builder().addInterceptor(interceptor).build()

    private fun response(
        chain: Interceptor.Chain,
        code: Int,
        body: String,
        mediaType: String = "application/json",
    ): Response =
        Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "Error")
            .body(body.toResponseBody(mediaType.toMediaType()))
            .build()
}
