package app.tellev.core.provider

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.model.MessageRole
import app.tellev.core.model.TellevError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Base64
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlin.random.Random

/** ComfyUI-specific image generation settings, stored encrypted alongside the provider URL/model. */
@Serializable
data class ComfyUiSettings(
    /**
     * API-format workflow JSON containing quoted placeholder literals such as
     * "%prompt%" / "%negative_prompt%" (SillyTavern convention). Blank until
     * the user pastes a workflow in Settings.
     */
    val workflowJson: String = "",
    /** Default negative prompt substituted into "%negative_prompt%"; a per-request value overrides it. */
    val negativePrompt: String = "",
    val steps: Int = 20,
    val cfgScale: Double = 7.0,
    val width: Int = 512,
    val height: Int = 768,
    /** Blank keeps the workflow's own sampler/scheduler values. */
    val sampler: String = "",
    val scheduler: String = "",
    /** -1 rolls a fresh seed on every generation. */
    val seed: Long = -1L,
    val denoise: Double = 1.0,
    val clipSkip: Int = 2,
)

/**
 * Renders an API-format ComfyUI workflow by replacing quoted placeholder
 * literals: the workflow carries "%prompt%" etc. as bare JSON string values
 * and each placeholder is swapped for a properly JSON-encoded value, so the
 * document stays valid for strings and numbers alike. Placeholders whose
 * parameter is blank are left untouched, keeping the workflow's own value.
 */
object ComfyWorkflowTemplate {
    fun parse(workflowJson: String): JsonObject? = runCatching {
        Json.parseToJsonElement(workflowJson).jsonObject
    }.getOrNull()

    fun render(
        workflowJson: String,
        prompt: String,
        negativePrompt: String,
        settings: ComfyUiSettings,
        model: String?,
        seed: Long,
    ): String {
        var workflow = workflowJson
            .replace("\"%prompt%\"", JsonPrimitive(prompt).toString())
            .replace("\"%negative_prompt%\"", JsonPrimitive(negativePrompt).toString())
            .replace("\"%seed%\"", JsonPrimitive(seed).toString())
            .replace("\"%steps%\"", JsonPrimitive(settings.steps).toString())
            .replace("\"%scale%\"", JsonPrimitive(settings.cfgScale).toString())
            .replace("\"%width%\"", JsonPrimitive(settings.width).toString())
            .replace("\"%height%\"", JsonPrimitive(settings.height).toString())
            .replace("\"%denoise%\"", JsonPrimitive(settings.denoise).toString())
        if (settings.clipSkip > 0) {
            // CLIPSetLastLayer stops at a negative layer index (SillyTavern convention).
            workflow = workflow.replace("\"%clip_skip%\"", JsonPrimitive(-settings.clipSkip).toString())
        }
        if (!model.isNullOrBlank()) {
            workflow = workflow.replace("\"%model%\"", JsonPrimitive(model).toString())
        }
        if (settings.sampler.isNotBlank()) {
            workflow = workflow.replace("\"%sampler%\"", JsonPrimitive(settings.sampler).toString())
        }
        if (settings.scheduler.isNotBlank()) {
            workflow = workflow.replace("\"%scheduler%\"", JsonPrimitive(settings.scheduler).toString())
        }
        return workflow
    }

    /** All placeholders the renderer substitutes, in display order (help popover). */
    val SUPPORTED_PLACEHOLDERS: List<String> = listOf(
        "model", "sampler", "scheduler", "width", "height", "steps",
        "scale", "denoise", "seed", "prompt", "negative_prompt", "clip_skip",
    )

    private val PLACEHOLDER_REGEX = Regex("%([a-zA-Z_][a-zA-Z0-9_]*)%")

    /** Which supported placeholders the workflow uses / misses, plus unknown ones (settings help). */
    fun placeholderReport(workflowJson: String): WorkflowPlaceholderReport {
        val found = PLACEHOLDER_REGEX.findAll(workflowJson).map { it.groupValues[1] }.toSet()
        return WorkflowPlaceholderReport(
            used = SUPPORTED_PLACEHOLDERS.filter { it in found },
            unused = SUPPORTED_PLACEHOLDERS.filter { it !in found },
            unsupported = found.filterNot { it in SUPPORTED_PLACEHOLDERS }.toList(),
        )
    }
}

data class WorkflowPlaceholderReport(
    val used: List<String>,
    val unused: List<String>,
    val unsupported: List<String>,
)

/**
 * Result of the settings connect flow: the five option lists pulled from the server, plus the
 * per-list failure reasons (empty map = everything succeeded; all lists failing = connect failed).
 */
data class ComfyConnectionLists(
    /** Raw filenames for `%model%`; `checkpointLabels` marks entries from other loader nodes. */
    val checkpoints: List<String>,
    /** value → display label for diffusion-model entries ("UNet: x" / "GGUF: x", ST backend parity). */
    val checkpointLabels: Map<String, String>,
    val samplers: List<String>,
    val schedulers: List<String>,
    val loras: List<String>,
    val upscaleModels: List<String>,
    val failures: Map<String, String>,
)

/** An image produced by a finished ComfyUI job, addressable via GET /view. */
internal data class ComfyOutputImage(
    val filename: String,
    val subfolder: String,
    val type: String,
)

/**
 * Adapter for a self-hosted ComfyUI server. Generation substitutes the
 * placeholders in the configured workflow, submits it to POST /prompt,
 * polls GET /history/{prompt_id} until the job completes and downloads the
 * first output image via GET /view, emitting it as base64 in a single
 * Completed chunk (same contract as StableDiffusionAdapter).
 */
class ComfyUiAdapter(
    private val client: OkHttpClient = OkHttpClient(),
    private val json: Json = Json { ignoreUnknownKeys = true },
) : ProviderAdapter {
    override val id: String = ProviderCatalog.COMFYUI
    override val displayName: String = "ComfyUI"
    override val capabilities: Set<ProviderCapability> = setOf(
        ProviderCapability.Images,
    )

    override suspend fun checkStatus(config: ProviderConfig): ProviderStatus {
        // The request is built inside runCatching: a malformed base URL must surface
        // as an unavailable status instead of crashing the caller.
        return runCatching {
            val request = config.requestBuilder()
                .url(config.endpoint("/system_stats"))
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    ProviderStatus(available = true, message = UiStrings.get(S.comfy_status_connected))
                } else {
                    ProviderStatus(available = false, message = "HTTP ${response.code}")
                }
            }
        }.getOrElse {
            ProviderStatus(available = false, message = it.message ?: UiStrings.get(S.comfy_status_connection_failed))
        }
    }

    override suspend fun listModels(config: ProviderConfig): List<ProviderModel> {
        return runCatching {
            val request = config.requestBuilder()
                .url(config.endpoint("/object_info"))
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use emptyList()
                val body = response.body?.string().orEmpty()
                val root = json.parseToJsonElement(body).jsonObject
                // CheckpointLoaderSimple.input.required.ckpt_name[0] lists the installed checkpoints.
                val names = root["CheckpointLoaderSimple"]
                    ?.jsonObject?.get("input")
                    ?.jsonObject?.get("required")
                    ?.jsonObject?.get("ckpt_name")
                    ?.jsonArray?.firstOrNull()
                    ?.jsonArray ?: return@use emptyList()
                names.mapNotNull { entry ->
                    val name = entry.jsonPrimitive.contentOrNull ?: return@mapNotNull null
                    ProviderModel(id = name, displayName = name, capabilities = capabilities)
                }
            }
        }.getOrElse { emptyList() }
    }

    override fun streamGenerate(config: ProviderConfig, request: GenerateRequest): Flow<GenerateChunk> = flow {
        val settings = request.metadata["comfy_settings"]
            ?.let { element -> runCatching { json.decodeFromJsonElement(ComfyUiSettings.serializer(), element) }.getOrNull() }
            ?: ComfyUiSettings()

        if (settings.workflowJson.isBlank()) {
            emit(
                GenerateChunk.Failed(
                    TellevError(
                        code = "comfy_workflow_missing",
                        message = UiStrings.get(S.comfy_error_workflow_missing),
                        retryable = false,
                    ),
                ),
            )
            return@flow
        }
        if (ComfyWorkflowTemplate.parse(settings.workflowJson) == null) {
            emit(
                GenerateChunk.Failed(
                    TellevError(
                        code = "comfy_workflow_invalid",
                        message = UiStrings.get(S.comfy_error_workflow_invalid),
                        retryable = false,
                    ),
                ),
            )
            return@flow
        }

        val promptText = request.prompt.messages
            .filter { it.role != MessageRole.System }
            .joinToString(" ") { it.content }
        if (!settings.workflowJson.contains("\"%prompt%\"")) {
            emit(GenerateChunk.Failed(TellevError(
                code = "comfy_prompt_unbound",
                message = UiStrings.get(S.comfy_error_prompt_unbound, "%prompt%"),
                retryable = false,
            )))
            return@flow
        }
        if (promptText.none { it.isLetter() }) {
            emit(GenerateChunk.Failed(TellevError(
                code = "comfy_prompt_empty",
                message = UiStrings.get(S.comfy_error_prompt_empty),
                retryable = false,
            )))
            return@flow
        }
        val negativeOverride = request.metadata["negative_prompt"]?.jsonPrimitive?.contentOrNull
        val negativePrompt = negativeOverride?.takeIf { it.isNotBlank() } ?: settings.negativePrompt
        val seed = if (settings.seed >= 0) settings.seed else Random.nextLong(0, Long.MAX_VALUE)

        val rendered = ComfyWorkflowTemplate.render(
            workflowJson = settings.workflowJson,
            prompt = promptText,
            negativePrompt = negativePrompt,
            settings = settings,
            model = config.model,
            seed = seed,
        )

        val submitBody = buildJsonObject {
            put("prompt", json.parseToJsonElement(rendered))
            put("client_id", JsonPrimitive(UUID.randomUUID().toString()))
        }

        try {
            coroutineContext.ensureActive()

            val promptId = submitWorkflow(config, submitBody.toString())
                ?: run {
                    emit(
                        GenerateChunk.Failed(
                            TellevError(
                                code = "comfy_submit_failed",
                                message = UiStrings.get(S.comfy_error_no_prompt_id),
                                retryable = true,
                            ),
                        ),
                    )
                    return@flow
                }

            val image = pollHistory(config, promptId)
            when {
                image == null -> {
                    emit(
                        GenerateChunk.Failed(
                            TellevError(
                                code = "comfy_timeout",
                                message = UiStrings.get(S.comfy_error_timeout),
                                retryable = true,
                            ),
                        ),
                    )
                    return@flow
                }
                image.error != null -> {
                    emit(
                        GenerateChunk.Failed(
                            TellevError(
                                code = "comfy_execution_error",
                                message = image.error,
                                retryable = false,
                            ),
                        ),
                    )
                    return@flow
                }
                image.output == null -> {
                    emit(
                        GenerateChunk.Failed(
                            TellevError(
                                code = "comfy_no_images",
                                message = UiStrings.get(S.comfy_error_no_images),
                                retryable = false,
                            ),
                        ),
                    )
                    return@flow
                }
            }

            val bytes = downloadImage(config, image.output)
            // The finish reason carries the media kind: video-container extensions surface
            // as "video_generated" so media consumers can persist the right file/format.
            val finishReason = if (image.format in app.tellev.core.media.MEDIA_VIDEO_FORMATS) {
                "video_generated"
            } else {
                "image_generated"
            }
            emit(GenerateChunk.Completed(Base64.getEncoder().encodeToString(bytes), finishReason))
        } catch (e: ComfyHttpException) {
            emit(
                GenerateChunk.Failed(
                    TellevError(
                        code = e.code,
                        message = e.message ?: UiStrings.get(S.comfy_error_request_failed),
                        retryable = e.retryable,
                    ),
                ),
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            emit(
                GenerateChunk.Failed(
                    TellevError(
                        code = "provider_network",
                        message = e.message ?: "Network error",
                        retryable = true,
                        causeType = e::class.simpleName,
                    ),
                ),
            )
        }
    }.flowOn(Dispatchers.IO)

    /** Submits the rendered workflow; returns the prompt id, or null when the server did not provide one. */
    private suspend fun submitWorkflow(config: ProviderConfig, body: String): String? {
        val request = config.requestBuilder()
            .url(config.endpoint("/prompt"))
            .post(body.toRequestBody(JSON))
            .header("Content-Type", "application/json")
            .build()

        return client.newCall(request).executeCancellable { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw ComfyHttpException(
                    code = "comfy_http_${response.code}",
                    message = extractError(text).ifBlank { "HTTP ${response.code}" },
                    retryable = response.code in 429..599,
                )
            }
            val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
                ?: throw ComfyHttpException("comfy_bad_response", UiStrings.get(S.comfy_error_bad_response, text), retryable = true)
            val nodeErrors = root["node_errors"]?.jsonObject
            if (!nodeErrors.isNullOrEmpty()) {
                throw ComfyHttpException(
                    code = "comfy_node_errors",
                    message = UiStrings.get(S.comfy_error_node_errors, nodeErrors),
                    retryable = false,
                )
            }
            root["prompt_id"]?.jsonPrimitive?.contentOrNull
        }
    }

    /** Outcome of polling /history: an output file, an execution error message, or neither (still running). */
    private data class HistoryResult(
        val output: ComfyOutputImage?,
        /** Lowercase output-file extension ("png"/"mp4"/…); "png" when absent. */
        val format: String,
        val error: String?,
        val completed: Boolean,
    )

    private suspend fun pollHistory(config: ProviderConfig, promptId: String): HistoryResult {
        val deadline = System.nanoTime() + POLL_TIMEOUT_NANOS
        while (true) {
            coroutineContext.ensureActive()
            if (System.nanoTime() > deadline) {
                return HistoryResult(output = null, format = "png", error = null, completed = false)
            }
            delay(POLL_INTERVAL_MS)

            val request = config.requestBuilder()
                .url(config.endpoint("/history/$promptId"))
                .get()
                .build()
            val entry = client.newCall(request).executeCancellable { response ->
                if (!response.isSuccessful) {
                    throw ComfyHttpException(
                        code = "comfy_http_${response.code}",
                        message = UiStrings.get(S.comfy_error_history_http, response.code),
                        retryable = response.code in 429..599,
                    )
                }
                val body = response.body?.string().orEmpty()
                val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
                    ?: throw ComfyHttpException("comfy_bad_response", UiStrings.get(S.comfy_error_history_unparseable), retryable = true)
                // /history/{id} omits the entry until the job finishes.
                root[promptId]?.jsonObject
            } ?: continue

            val status = entry["status"]?.jsonObject
            if (status?.get("status_str")?.jsonPrimitive?.contentOrNull == "error") {
                return HistoryResult(output = null, format = "png", error = extractExecutionError(status), completed = true)
            }

            // ST backend /api/sd/comfy/generate parity: prefer `images` outputs, fall back to
            // `gifs` (VHS_VideoCombine video workflows); format = the filename extension.
            val outputs = entry["outputs"]?.jsonObject
            for (key in listOf("images", "gifs")) {
                for (node in outputs?.values.orEmpty()) {
                    val files = runCatching { node.jsonObject[key]?.jsonArray }.getOrNull() ?: continue
                    for (file in files) {
                        val obj = runCatching { file.jsonObject }.getOrNull() ?: continue
                        val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: continue
                        if (type != "output") continue
                        val filename = obj["filename"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        return HistoryResult(
                            output = ComfyOutputImage(
                                filename = filename,
                                subfolder = obj["subfolder"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                                type = type,
                            ),
                            format = filename.substringAfterLast('.', "").lowercase().ifBlank { "png" },
                            error = null,
                            completed = true,
                        )
                    }
                }
            }
            // Finished without an output image (e.g. only previews produced).
            if (status?.get("completed")?.jsonPrimitive?.contentOrNull == "true") {
                return HistoryResult(output = null, format = "png", error = null, completed = true)
            }
        }
    }

    private suspend fun downloadImage(config: ProviderConfig, image: ComfyOutputImage): ByteArray {
        val url = config.endpoint("").toHttpUrl().newBuilder()
            .addPathSegment("view")
            .addQueryParameter("filename", image.filename)
            .addQueryParameter("subfolder", image.subfolder)
            .addQueryParameter("type", image.type)
            .build()
        val request = config.requestBuilder()
            .url(url)
            .get()
            .build()

        return client.newCall(request).executeCancellable { response ->
            if (!response.isSuccessful) {
                throw ComfyHttpException(
                    code = "comfy_http_${response.code}",
                    message = UiStrings.get(S.comfy_error_download_http, response.code),
                    retryable = response.code in 429..599,
                )
            }
            response.body?.bytes()
                ?: throw ComfyHttpException("comfy_no_image_data", UiStrings.get(S.comfy_error_empty_image_response), retryable = true)
        }
    }

    private fun extractError(body: String): String = runCatching {
        json.parseToJsonElement(body).jsonObject["error"]?.jsonPrimitive?.contentOrNull.orEmpty()
    }.getOrDefault("")

    private fun extractExecutionError(status: JsonObject): String = runCatching {
        val messages = status["messages"]?.jsonArray ?: return UiStrings.get(S.comfy_error_execution)
        for (message in messages) {
            val pair = message.jsonArray
            if (pair.firstOrNull()?.jsonPrimitive?.contentOrNull == "execution_error") {
                val detail = pair.getOrNull(1)?.jsonObject ?: continue
                val exception = detail["exception_message"]?.jsonPrimitive?.contentOrNull
                val nodeType = detail["node_type"]?.jsonPrimitive?.contentOrNull
                return listOfNotNull(nodeType, exception).joinToString(": ").ifBlank { UiStrings.get(S.comfy_error_execution) }
            }
        }
        UiStrings.get(S.comfy_error_execution)
    }.getOrDefault(UiStrings.get(S.comfy_error_execution))

    private fun ProviderConfig.requestBuilder() = Request.Builder().apply {
        this@requestBuilder.headers.forEach { (name, value) -> header(name, value) }
    }

    private fun ProviderConfig.endpoint(path: String): String =
        baseUrl.trimEnd('/') + path


    /**
     * Fetch installed checkpoint model names via GET /object_info (plugin fetchComfyComboOptions).
     */
    suspend fun fetchCheckpoints(config: ProviderConfig): List<String> =
        fetchComboOptions(config, "CheckpointLoaderSimple", "ckpt_name")

    /** diffusion_models / unet folder via UNETLoader (ST backend merges it into /models). */
    suspend fun fetchUnetModels(config: ProviderConfig): List<String> =
        fetchComboOptions(config, "UNETLoader", "unet_name")

    /** GGUF unets via UnetLoaderGGUF; the node only exists on servers with the GGUF extension. */
    suspend fun fetchGgufUnetModels(config: ProviderConfig): List<String> =
        fetchComboOptions(config, "UnetLoaderGGUF", "unet_name")

    /** Fetch sampler names via GET /object_info/KSampler (plugin comfyProxy samplers). */
    suspend fun fetchSamplers(config: ProviderConfig): List<String> =
        fetchComboOptions(config, "KSampler", "sampler_name")

    /** Fetch scheduler names via GET /object_info/KSampler (plugin comfyProxy schedulers). */
    suspend fun fetchSchedulers(config: ProviderConfig): List<String> =
        fetchComboOptions(config, "KSampler", "scheduler")

    /**
     * Fetch installed LoRA file names via GET /object_info/{node}; falls back to
     * LoraLoaderModelOnly when the graph has no LoraLoader node (plugin fetchLorasDirect).
     */
    suspend fun fetchLoras(config: ProviderConfig): List<String> =
        fetchComboOptions(config, "LoraLoader", "lora_name")
            .ifEmpty { fetchComboOptions(config, "LoraLoaderModelOnly", "lora_name") }

    /** Fetch upscale model names via GET /object_info/UpscaleModelLoader (plugin fetchUpscaleModelsDirect). */
    suspend fun fetchUpscaleModels(config: ProviderConfig): List<String> =
        fetchComboOptions(config, "UpscaleModelLoader", "model_name")

    /**
     * All lists the settings connect button needs, with per-list failures so the UI can report
     * success / partial failure / total failure with the server's reason (plugin refreshComfyOptions).
     */
    suspend fun fetchConnectionLists(config: ProviderConfig): ComfyConnectionLists {
        // ST backend /api/sd/comfy/models parity: merge checkpoints with UNETLoader (diffusion
        // models) and UnetLoaderGGUF, prefixing the latter two in the display label only. The
        // extra loaders are optional — a server without the node simply contributes nothing.
        val checkpoints = runCatching { fetchCheckpoints(config) }
        val unets = runCatching { fetchUnetModels(config) }
        val ggufs = runCatching { fetchGgufUnetModels(config) }
        val entries: List<Pair<String, Result<List<String>>>> = listOf(
            "checkpoints" to checkpoints,
            "samplers" to runCatching { fetchSamplers(config) },
            "schedulers" to runCatching { fetchSchedulers(config) },
            "loras" to runCatching { fetchLoras(config) },
            "upscaleModels" to runCatching { fetchUpscaleModels(config) },
        )
        val failures = entries.mapNotNull { (name, result) ->
            result.exceptionOrNull()?.let { name to (it.message ?: it::class.simpleName ?: "error") }
        }.toMap()
        val ckptList = checkpoints.getOrDefault(emptyList()) +
            unets.getOrDefault(emptyList()) +
            ggufs.getOrDefault(emptyList())
        val labels = buildMap {
            unets.getOrDefault(emptyList()).forEach { put(it, "UNet: $it") }
            ggufs.getOrDefault(emptyList()).forEach { put(it, "GGUF: $it") }
        }
        return ComfyConnectionLists(
            checkpoints = ckptList,
            checkpointLabels = labels,
            samplers = entries.first { it.first == "samplers" }.second.getOrDefault(emptyList()),
            schedulers = entries.first { it.first == "schedulers" }.second.getOrDefault(emptyList()),
            loras = entries.first { it.first == "loras" }.second.getOrDefault(emptyList()),
            upscaleModels = entries.first { it.first == "upscaleModels" }.second.getOrDefault(emptyList()),
            failures = failures,
        )
    }

    /**
     * Generic `/object_info/{node}` COMBO reader. Handles both the current
     * `["COMBO", {options: [...]}]` shape and the legacy bare `[...]` array.
     * Throws on unreachable servers, malformed URLs, HTTP errors and non-JSON bodies so the
     * connect flow can surface the reason (an empty node graph stays an empty list).
     */
    private suspend fun fetchComboOptions(config: ProviderConfig, nodeClass: String, inputName: String): List<String> {
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val request = config.requestBuilder()
                .url(config.endpoint("/object_info/$nodeClass"))
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw ComfyHttpException(
                        code = "comfy_http_${response.code}",
                        message = "HTTP ${response.code}",
                        retryable = response.code in 429..599,
                    )
                }
                val root = runCatching { json.parseToJsonElement(response.body?.string().orEmpty()).jsonObject }
                    .getOrNull() ?: throw ComfyHttpException(
                    code = "comfy_bad_response",
                    message = UiStrings.get(S.comfy_error_bad_response, nodeClass),
                    retryable = true,
                )
                val input = root[nodeClass]?.jsonObject?.get("input")?.jsonObject ?: return@use emptyList()
                val required = input["required"]?.jsonObject
                val optional = input["optional"]?.jsonObject
                val field = (required?.get(inputName) ?: optional?.get(inputName))?.jsonArray
                    ?: return@use emptyList()
                // Plugin fetchComfyComboOptions parity: the legacy object_info shape is
                // [["a","b"], {tooltip?}] (field[0] IS the list), the new shape is
                // ["COMBO", {options: [...]}]. Probe with safe casts — jsonPrimitive
                // throws on a JsonArray, it does not return null.
                val first = field.firstOrNull()
                val options = when {
                    first is JsonArray -> first
                    (first as? JsonPrimitive)?.contentOrNull == "COMBO" ->
                        field.getOrNull(1)?.jsonObject?.get("options")?.jsonArray
                    else -> field
                } ?: return@use emptyList()
                options.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            }
        }
    }

    private class ComfyHttpException(
        val code: String,
        message: String,
        val retryable: Boolean,
    ) : Exception(message)

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
        const val POLL_INTERVAL_MS = 500L
        const val POLL_TIMEOUT_NANOS = 10L * 60 * 1_000_000_000
    }
}
