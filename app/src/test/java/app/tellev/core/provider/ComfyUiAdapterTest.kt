package app.tellev.core.provider

import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.MessageRole
import app.tellev.core.prompt.PromptBuildResult
import app.tellev.core.prompt.PromptDiagnostics
import app.tellev.core.prompt.PromptMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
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
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ComfyUiAdapterTest {

    @Test fun `cancelling blocked history read ends generation promptly`() =
        assertBlockedStageCancelsPromptly("history")

    @Test fun `cancelling blocked image download ends generation promptly`() =
        assertBlockedStageCancelsPromptly("view")

    private fun assertBlockedStageCancelsPromptly(blockedStage: String) = runBlocking {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        BlockingProviderHttpServer { exchange ->
            when (exchange.requestPath) {
                "/prompt" -> exchange.respondJson("""{"prompt_id":"job-1","node_errors":{}}""")
                "/history/job-1" -> if (blockedStage == "history") {
                    exchange.stallBody(started, release)
                } else {
                    exchange.respondJson("""{"job-1":{"status":{"completed":true},"outputs":{"9":{"images":[{"filename":"image.png","type":"output"}]}}}}""")
                }
                "/view" -> exchange.stallBody(started, release)
                else -> exchange.respondJson("{}")
            }
        }.use { server ->
            val adapter = ComfyUiAdapter(client = OkHttpClient.Builder()
                .readTimeout(30, TimeUnit.SECONDS).build())
            val localConfig = config().copy(baseUrl = server.baseUrl)
            val job = launch(Dispatchers.Default) {
                adapter.streamGenerate(localConfig, request(ComfyUiSettings(workflowJson = workflow))).toList()
            }
            try {
                assertTrue("$blockedStage request was not reached", started.await(5, TimeUnit.SECONDS))
                withTimeout(3_000) { job.cancelAndJoin() }
            } finally {
                release.countDown()
                withTimeout(3_000) { job.cancelAndJoin() }
            }
        }
    }

    private val workflow = """
        {
          "4": {"class_type": "CLIPTextEncode", "inputs": {"text": "%prompt%"}},
          "5": {"class_type": "CLIPTextEncode", "inputs": {"text": "%negative_prompt%"}},
          "3": {"class_type": "KSampler", "inputs": {"steps": "%steps%"}}
        }
    """.trimIndent()

    @Test
    fun `rejects unbound workflows and punctuation before any HTTP request`() = runBlocking {
        val adapter = ComfyUiAdapter(client = client(Interceptor { error("Invalid prompt must not reach HTTP") }))
        val unbound = adapter.streamGenerate(config(), request(ComfyUiSettings(
            workflowJson = workflow.replace("%prompt%", "a fixed unrelated picture"),
        ))).toList().single() as GenerateChunk.Failed
        assertEquals("comfy_prompt_unbound", unbound.error.code)
        val base = request(ComfyUiSettings(workflowJson = workflow))
        val punctuation = base.copy(prompt = base.prompt.copy(messages = listOf(PromptMessage(MessageRole.User, content = "."))))
        val failed = adapter.streamGenerate(config(), punctuation).toList().single() as GenerateChunk.Failed
        assertEquals("comfy_prompt_empty", failed.error.code)
    }

    @Test
    fun `generates image through prompt history and view`() = runBlocking {
        var submittedBody: String? = null
        var viewQuery: String? = null
        var historyCalls = 0
        val interceptor = Interceptor { chain ->
            val path = chain.request().url.encodedPath
            assertEquals(path, "Bearer test-only", chain.request().header("Authorization"))
            when {
                path.endsWith("/prompt") -> {
                    val buffer = Buffer()
                    chain.request().body!!.writeTo(buffer)
                    submittedBody = buffer.readUtf8()
                    response(chain, 200, """{"prompt_id": "job-1", "number": 1, "node_errors": {}}""")
                }
                path.startsWith("/history/") -> {
                    historyCalls++
                    if (historyCalls == 1) {
                        // Job still queued/running: history omits the entry.
                        response(chain, 200, "{}")
                    } else {
                        response(
                            chain,
                            200,
                            """{"job-1": {
                                "status": {"status_str": "success", "completed": true, "messages": []},
                                "outputs": {"9": {"images": [
                                    {"filename": "img_0001.png", "subfolder": "", "type": "output"},
                                    {"filename": "tmp.png", "subfolder": "x", "type": "temp"}
                                ]}}
                            }}""",
                        )
                    }
                }
                path.endsWith("/view") -> {
                    viewQuery = chain.request().url.query
                    response(chain, 200, "PNGDATA", "image/png")
                }
                else -> response(chain, 404, "{}")
            }
        }
        val adapter = ComfyUiAdapter(client = client(interceptor))
        val settings = ComfyUiSettings(workflowJson = workflow, steps = 28)
        val authenticated = config().copy(headers = mapOf("Authorization" to "Bearer test-only"))
        val chunks = adapter.streamGenerate(authenticated, request(settings, negative = "lowres")).toList()

        assertEquals(1, chunks.size)
        val completed = chunks.single() as GenerateChunk.Completed
        assertEquals("image_generated", completed.finishReason)
        assertEquals(java.util.Base64.getEncoder().encodeToString("PNGDATA".toByteArray()), completed.text)

        // The submitted workflow is rendered: prompt/negative/steps substituted.
        val submitted = Json.parseToJsonElement(submittedBody!!).jsonObject
        assertTrue(submitted["client_id"]!!.jsonPrimitive.content.isNotBlank())
        val nodes = submitted["prompt"]!!.jsonObject
        assertEquals(
            "masterpiece, 1girl",
            nodes["4"]!!.jsonObject["inputs"]!!.jsonObject["text"]!!.jsonPrimitive.content,
        )
        assertEquals(
            "lowres",
            nodes["5"]!!.jsonObject["inputs"]!!.jsonObject["text"]!!.jsonPrimitive.content,
        )
        assertEquals(
            28,
            nodes["3"]!!.jsonObject["inputs"]!!.jsonObject["steps"]!!.jsonPrimitive.content.toInt(),
        )
        // The output image (not the temp preview) is downloaded from /view.
        assertEquals("filename=img_0001.png&subfolder=&type=output", viewQuery)
        assertTrue(historyCalls >= 2)
    }

    @Test
    fun `video nodes report through gifs array and finish as video_generated`() = runBlocking {
        var viewQuery: String? = null
        var historyCalls = 0
        val interceptor = Interceptor { chain ->
            val path = chain.request().url.encodedPath
            when {
                path.endsWith("/prompt") ->
                    response(chain, 200, """{"prompt_id": "job-1", "number": 1, "node_errors": {}}""")
                path.startsWith("/history/") -> {
                    historyCalls++
                    if (historyCalls == 1) {
                        response(chain, 200, "{}")
                    } else {
                        // VHS_VideoCombine emits its results under `gifs`, not `images`.
                        response(
                            chain,
                            200,
                            """{"job-1": {
                                "status": {"status_str": "success", "completed": true, "messages": []},
                                "outputs": {"23": {"gifs": [
                                    {"filename": "VHS_00001.mp4", "subfolder": "video", "type": "output"}
                                ]}}
                            }}""",
                        )
                    }
                }
                path.endsWith("/view") -> {
                    viewQuery = chain.request().url.query
                    response(chain, 200, "MP4DATA", "video/mp4")
                }
                else -> response(chain, 404, "{}")
            }
        }
        val adapter = ComfyUiAdapter(client = client(interceptor))
        val chunks = adapter.streamGenerate(config(), request(ComfyUiSettings(workflowJson = workflow))).toList()

        assertEquals(1, chunks.size)
        val completed = chunks.single() as GenerateChunk.Completed
        assertEquals("video_generated", completed.finishReason)
        assertEquals(java.util.Base64.getEncoder().encodeToString("MP4DATA".toByteArray()), completed.text)
        assertEquals("filename=VHS_00001.mp4&subfolder=video&type=output", viewQuery)
    }

    @Test
    fun `fails with comfy_workflow_missing when no workflow configured`() = runBlocking {
        val adapter = ComfyUiAdapter(client = client(Interceptor { response(it, 500, "{}") }))
        val chunks = adapter.streamGenerate(config(), request(ComfyUiSettings())).toList()
        val failed = chunks.single() as GenerateChunk.Failed
        assertEquals("comfy_workflow_missing", failed.error.code)
    }

    @Test
    fun `fails with comfy_workflow_invalid for non-json workflow`() = runBlocking {
        val adapter = ComfyUiAdapter(client = client(Interceptor { response(it, 500, "{}") }))
        val chunks = adapter.streamGenerate(
            config(),
            request(ComfyUiSettings(workflowJson = "{\"broken\": ")),
        ).toList()
        val failed = chunks.single() as GenerateChunk.Failed
        assertEquals("comfy_workflow_invalid", failed.error.code)
    }

    @Test
    fun `prompt endpoint http error surfaces comfy_http code`() = runBlocking {
        val interceptor = Interceptor { chain ->
            if (chain.request().url.encodedPath.endsWith("/prompt")) {
                response(chain, 400, """{"error": "prompt outputs failed validation"}""")
            } else {
                response(chain, 404, "{}")
            }
        }
        val adapter = ComfyUiAdapter(client = client(interceptor))
        val chunks = adapter.streamGenerate(config(), request(ComfyUiSettings(workflowJson = workflow))).toList()
        val failed = chunks.single() as GenerateChunk.Failed
        assertEquals("comfy_http_400", failed.error.code)
        assertTrue(failed.error.message.contains("prompt outputs failed validation"))
    }

    @Test
    fun `node validation errors are reported`() = runBlocking {
        val interceptor = Interceptor { chain ->
            if (chain.request().url.encodedPath.endsWith("/prompt")) {
                response(chain, 200, """{"prompt_id": "job-1", "node_errors": {"4": ["bad node"]}}""")
            } else {
                response(chain, 404, "{}")
            }
        }
        val adapter = ComfyUiAdapter(client = client(interceptor))
        val chunks = adapter.streamGenerate(config(), request(ComfyUiSettings(workflowJson = workflow))).toList()
        val failed = chunks.single() as GenerateChunk.Failed
        assertEquals("comfy_node_errors", failed.error.code)
        assertTrue(failed.error.message.contains("bad node"))
    }

    @Test
    fun `execution error in history surfaces comfy_execution_error`() = runBlocking {
        val interceptor = Interceptor { chain ->
            val path = chain.request().url.encodedPath
            when {
                path.endsWith("/prompt") ->
                    response(chain, 200, """{"prompt_id": "job-1", "number": 1, "node_errors": {}}""")
                path.startsWith("/history/") -> response(
                    chain,
                    200,
                    """{"job-1": {
                        "status": {"status_str": "error", "completed": true,
                            "messages": [["execution_error",
                                {"node_type": "KSampler", "exception_message": "boom"}]]},
                        "outputs": {}
                    }}""",
                )
                else -> response(chain, 404, "{}")
            }
        }
        val adapter = ComfyUiAdapter(client = client(interceptor))
        val chunks = adapter.streamGenerate(config(), request(ComfyUiSettings(workflowJson = workflow))).toList()
        val failed = chunks.single() as GenerateChunk.Failed
        assertEquals("comfy_execution_error", failed.error.code)
        assertTrue(failed.error.message.contains("KSampler"))
        assertTrue(failed.error.message.contains("boom"))
    }

    @Test
    fun `finished job without output images surfaces comfy_no_images`() = runBlocking {
        val interceptor = Interceptor { chain ->
            val path = chain.request().url.encodedPath
            when {
                path.endsWith("/prompt") ->
                    response(chain, 200, """{"prompt_id": "job-1", "number": 1, "node_errors": {}}""")
                path.startsWith("/history/") -> response(
                    chain,
                    200,
                    """{"job-1": {
                        "status": {"status_str": "success", "completed": true, "messages": []},
                        "outputs": {}
                    }}""",
                )
                else -> response(chain, 404, "{}")
            }
        }
        val adapter = ComfyUiAdapter(client = client(interceptor))
        val chunks = adapter.streamGenerate(config(), request(ComfyUiSettings(workflowJson = workflow))).toList()
        val failed = chunks.single() as GenerateChunk.Failed
        assertEquals("comfy_no_images", failed.error.code)
    }

    @Test
    fun `malformed base url is captured as failures instead of crashing`() = runBlocking {
        val adapter = ComfyUiAdapter()
        val bad = config().copy(baseUrl = "httpwe-no-scheme")
        assertEquals(emptyList<ProviderModel>(), adapter.listModels(bad))
        assertFalse(adapter.checkStatus(bad).available)
        val lists = adapter.fetchConnectionLists(bad)
        assertEquals(5, lists.failures.size)
        assertTrue(lists.failures.values.first().contains("scheme"))
    }

    @Test
    fun `fetchConnectionLists collects samplers schedulers and reports per-list failures`() = runBlocking {
        val interceptor = Interceptor { chain ->
            val path = chain.request().url.encodedPath
            when {
                // Real ComfyUI payload: legacy combos nest the list under field[0] and may
                // carry a trailing tooltip object; the new ["COMBO", {...}] shape coexists.
                path.endsWith("/object_info/KSampler") ->
                    response(
                        chain,
                        200,
                        """{"KSampler": {"input": {"required": {
                            "sampler_name": [["euler", "dpm++2m"]],
                            "scheduler": [["karras", "normal"], {"tooltip": "how noise is scheduled"}]
                        }}}}""",
                    )
                path.endsWith("/object_info/CheckpointLoaderSimple") ->
                    response(chain, 200, """{"CheckpointLoaderSimple": {"input": {"required": {"ckpt_name": [["a.safetensors", "b.safetensors"]]}}}}""")
                // diffusion_models folder: ST backend merges UNETLoader entries into /models.
                path.endsWith("/object_info/UNETLoader") ->
                    response(chain, 200, """{"UNETLoader": {"input": {"required": {"unet_name": [["flux1-dev.safetensors"]]}}}}""")
                // GGUF extension absent on this server: contributes nothing, never fails the merge.
                path.endsWith("/object_info/UnetLoaderGGUF") ->
                    response(chain, 404, "{}")
                path.endsWith("/object_info/LoraLoader") ->
                    response(chain, 404, "{}")
                // LoraLoaderModelOnly + UpscaleModelLoader: network-level failure.
                else -> throw java.io.IOException("boom")
            }
        }
        val adapter = ComfyUiAdapter(client = client(interceptor))
        val lists = adapter.fetchConnectionLists(config())
        assertEquals(listOf("a.safetensors", "b.safetensors", "flux1-dev.safetensors"), lists.checkpoints)
        assertEquals(mapOf("flux1-dev.safetensors" to "UNet: flux1-dev.safetensors"), lists.checkpointLabels)
        assertEquals(listOf("euler", "dpm++2m"), lists.samplers)
        assertEquals(listOf("karras", "normal"), lists.schedulers)
        assertTrue(lists.loras.isEmpty())
        assertTrue("loras" in lists.failures || "upscaleModels" in lists.failures)
        assertFalse("checkpoints" in lists.failures)
        assertEquals(listOf("euler", "dpm++2m"), adapter.fetchSamplers(config()))
        assertEquals(listOf("karras", "normal"), adapter.fetchSchedulers(config()))
    }

    @Test
    fun `fetchCheckpoints stays checkpoint-only and GGUF entries carry their own label`() = runBlocking {
        val interceptor = Interceptor { chain ->
            val path = chain.request().url.encodedPath
            when {
                path.endsWith("/object_info/CheckpointLoaderSimple") ->
                    response(chain, 200, """{"CheckpointLoaderSimple": {"input": {"required": {"ckpt_name": [["sd15.safetensors"]]}}}}""")
                path.endsWith("/object_info/UNETLoader") ->
                    response(chain, 200, """{"UNETLoader": {"input": {"required": {"unet_name": [["flux1-dev.safetensors"]]}}}}""")
                path.endsWith("/object_info/UnetLoaderGGUF") ->
                    response(chain, 200, """{"UnetLoaderGGUF": {"input": {"required": {"unet_name": [["qwen.gguf"]]}}}}""")
                else -> response(chain, 404, "{}")
            }
        }
        val adapter = ComfyUiAdapter(client = client(interceptor))
        assertEquals(listOf("sd15.safetensors"), adapter.fetchCheckpoints(config()))
        val lists = adapter.fetchConnectionLists(config())
        assertEquals(listOf("sd15.safetensors", "flux1-dev.safetensors", "qwen.gguf"), lists.checkpoints)
        assertEquals(
            mapOf(
                "flux1-dev.safetensors" to "UNet: flux1-dev.safetensors",
                "qwen.gguf" to "GGUF: qwen.gguf",
            ),
            lists.checkpointLabels,
        )
    }

    @Test
    fun `combo reader handles flat legacy arrays and the new COMBO shape`() = runBlocking {
        val interceptor = Interceptor { chain ->
            val path = chain.request().url.encodedPath
            when {
                // Older servers expose the bare flat string array; UpscaleModelLoader on
                // current servers ships the tagged ["COMBO", {options}] schema.
                path.endsWith("/object_info/KSampler") ->
                    response(chain, 200, """{"KSampler": {"input": {"required": {"sampler_name": ["euler", "heun"]}}}}""")
                path.endsWith("/object_info/UpscaleModelLoader") ->
                    response(chain, 200, """{"UpscaleModelLoader": {"input": {"required": {"model_name": ["COMBO", {"options": ["1x.pth", "2x.pth"]}]}}}}""")
                else -> response(chain, 404, "{}")
            }
        }
        val adapter = ComfyUiAdapter(client = client(interceptor))
        assertEquals(listOf("euler", "heun"), adapter.fetchSamplers(config()))
        assertEquals(listOf("1x.pth", "2x.pth"), adapter.fetchUpscaleModels(config()))
    }

    // ── helpers ─────────────────────────────────────────────────────────

    private fun config() = ProviderConfig(
        providerType = ProviderCatalog.COMFYUI,
        baseUrl = "http://127.0.0.1:8188",
        model = "sd15.safetensors",
    )

    private fun request(settings: ComfyUiSettings, negative: String = "defaults") = GenerateRequest(
        prompt = PromptBuildResult(
            messages = listOf(
                PromptMessage(role = MessageRole.System, content = "system preamble"),
                PromptMessage(role = MessageRole.User, content = "masterpiece, 1girl"),
            ),
            stop = emptyList(),
            maxTokens = null,
            providerType = ProviderCatalog.COMFYUI,
            diagnostics = PromptDiagnostics(activatedWorldEntryIds = emptyList()),
        ),
        preset = GenerationPreset(id = "p", name = "p", providerType = ProviderCatalog.COMFYUI),
        stream = false,
        metadata = buildJsonObject {
            put("negative_prompt", negative)
            put("comfy_settings", Json.encodeToJsonElement(ComfyUiSettings.serializer(), settings))
        },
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
