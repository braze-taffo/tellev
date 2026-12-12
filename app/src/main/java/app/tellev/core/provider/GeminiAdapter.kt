package app.tellev.core.provider

import app.tellev.core.model.Attachment
import app.tellev.core.model.MessageRole
import app.tellev.core.model.TellevError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlin.coroutines.coroutineContext

class GeminiAdapter(
    private val client: OkHttpClient = OkHttpClient(),
    private val json: Json = Json { ignoreUnknownKeys = true },
    /** Resolves file-backed attachments (relativePath) to raw bytes for vision requests. */
    private val resolveAttachmentBytes: ((Attachment) -> ByteArray?)? = null,
) : ProviderAdapter {
    override val id: String = ProviderCatalog.GEMINI
    override val displayName: String = "Google Gemini"
    override val capabilities: Set<ProviderCapability> = setOf(
        ProviderCapability.Chat,
        ProviderCapability.Streaming,
        ProviderCapability.Vision,
    )

    override suspend fun checkStatus(config: ProviderConfig): ProviderStatus {
        val model = config.model ?: "gemini-2.0-flash"
        val url = "${config.baseUrl.trimEnd('/')}/v1beta/models/$model"
        val request = Request.Builder().url(url).applyGeminiHeaders(config).get().build()
        return runCatching {
            client.newCall(request).execute().use { response ->
                ProviderStatus(
                    available = response.isSuccessful,
                    message = if (response.isSuccessful) "Connected" else "HTTP ${response.code}",
                )
            }
        }.getOrElse {
            ProviderStatus(available = false, message = it.message ?: "Connection failed")
        }
    }

    override suspend fun listModels(config: ProviderConfig): List<ProviderModel> {
        val url = "${config.baseUrl.trimEnd('/')}/v1beta/models"
        val request = Request.Builder().url(url).applyGeminiHeaders(config).get().build()
        return runCatching {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use emptyList<ProviderModel>()
                val body = response.body?.string().orEmpty()
                val models = json.parseToJsonElement(body).jsonObject["models"]?.jsonArray ?: return@use emptyList()
                models.mapNotNull { item ->
                    val name = item.jsonObject["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val shortName = name.removePrefix("models/")
                    ProviderModel(id = shortName, displayName = shortName, capabilities = capabilities)
                }
            }
        }.getOrDefault(emptyList())
    }

    override fun streamGenerate(config: ProviderConfig, request: GenerateRequest): Flow<GenerateChunk> = flow {
        val model = config.model ?: "gemini-2.0-flash"
        val endpoint = if (request.stream) "streamGenerateContent" else "generateContent"
        val query = if (request.stream) "?alt=sse" else ""
        val url = "${config.baseUrl.trimEnd('/')}/v1beta/models/$model:$endpoint$query"

        val payload = buildPayload(config, request)

        val httpRequest = Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
            .apply { config.headers.forEach { (k, v) -> header(k, v) } }
            .applyGeminiHeaders(config)
            .post(payload.toString().toRequestBody(JSON))
            .build()

        val call = client.newCall(httpRequest)
        // guard 子 Job 无协程体可等：取消级联到达的瞬间即终结并断开连接，
        // 让阻塞中的 body 读立即抛错，而不是等到读超时（生产配置 5 分钟）。
        val callGuard = Job(coroutineContext[Job])
        callGuard.invokeOnCompletion { if (!call.isCanceled()) call.cancel() }
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    // 带上状态码与请求路径，避免裸响应体（如网关 404 页面）无法定位问题端点。
                    emit(GenerateChunk.Failed(TellevError(
                        code = "gemini_http_${response.code}",
                        message = ProviderCallLog.formatFailure(
                            response.code,
                            httpRequest.method,
                            httpRequest.url.toString(),
                            response.body?.string().orEmpty(),
                            fallback = response.message,
                        ),
                        retryable = response.code in 429..599,
                    )))
                    return@use
                }

                if (request.stream) {
                    val source = response.body?.source()
                    val fullText = StringBuilder()
                    val reasoningText = StringBuilder()
                    var finishReason: String? = null
                    var usage: JsonObject? = null
                    var safetyBlock: String? = null
                    val toolCalls = mutableListOf<JsonObject>()
                    while (source != null && !source.exhausted()) {
                        coroutineContext.ensureActive()
                        val line = source.readUtf8Line().orEmpty()
                        if (!line.startsWith("data:")) continue
                        val data = line.removePrefix("data:").trim()
                        if (data.isEmpty()) continue
                        val parsed = parseGeminiResponse(data)
                        if (parsed.text.isNotEmpty()) {
                            fullText.append(parsed.text)
                            emit(GenerateChunk.Delta(parsed.text))
                        }
                        reasoningText.append(parsed.reasoning)
                        if (parsed.reasoning.isNotEmpty()) emit(GenerateChunk.Delta("", reasoning = parsed.reasoning))
                        parsed.finishReason?.let { finishReason = it }
                        parsed.usage?.let { usage = it }
                        parsed.safetyBlock?.let { safetyBlock = it }
                        toolCalls += parsed.toolCalls
                    }
                    if (fullText.isEmpty() && reasoningText.isEmpty() && safetyBlock != null) {
                        emit(GenerateChunk.Failed(TellevError("gemini_safety", safetyBlock!!, retryable = false)))
                    } else {
                        emit(
                            GenerateChunk.Completed(
                                fullText.toString(),
                                finishReason ?: safetyBlock,
                                usage,
                                toolCalls.takeIf { it.isNotEmpty() }?.let(::JsonArray),
                                reasoning = reasoningText.toString(),
                            ),
                        )
                    }
                } else {
                    val parsed = parseGeminiResponse(response.body?.string().orEmpty())
                    if ((parsed.text.isEmpty() && parsed.reasoning.isEmpty()) && parsed.safetyBlock != null) {
                        emit(GenerateChunk.Failed(TellevError("gemini_safety", parsed.safetyBlock, retryable = false)))
                    } else {
                        emit(
                            GenerateChunk.Completed(
                                parsed.text,
                                parsed.finishReason,
                                parsed.usage,
                                parsed.toolCalls.takeIf { it.isNotEmpty() }?.let(::JsonArray),
                                reasoning = parsed.reasoning,
                            ),
                        )
                    }
                }
            }
        } catch (e: CancellationException) {
            call.cancel()
            throw e
        } catch (e: Exception) {
            emit(
                GenerateChunk.Failed(
                    TellevError(
                        code = "gemini_network",
                        message = e.message ?: "Network error",
                        retryable = true,
                        causeType = e::class.simpleName,
                    ),
                ),
            )
        }
        callGuard.complete()
    }.flowOn(Dispatchers.IO)

    /**
     * Builds the Gemini `generateContent`/`streamGenerateContent` body.
     *
     * Mirrors SillyTavern's `getGeminiBody` (chat-completions.js:514-660):
     *  - every request carries the five `GEMINI_SAFETY` categories with
     *    threshold OFF unless the preset/metadata explicitly overrides them
     *    (chat-completions.js:569, constants.js:141-162);
     *  - stop sequences are clamped to 5 entries of 1-16 characters
     *    (openai.js:2906-2908);
     *  - OpenAI-shaped `metadata["tools"]` are converted to Gemini
     *    `functionDeclarations`; mismatched shapes keep the previous
     *    pass-through before they are mapped here.
     *
     * `internal` so unit tests can assert the wire body without a network peer.
     */
    internal fun buildPayload(config: ProviderConfig, request: GenerateRequest): JsonObject {
        val contents = buildContents(request)
        val systemText = request.prompt.messages
            .filter { it.role == MessageRole.System }
            .joinToString("\n\n") { it.content }
            .takeIf { it.isNotBlank() }
        val systemInstruction = systemText?.let {
            buildJsonObject {
                put("parts", buildJsonArray {
                    add(buildJsonObject { put("text", JsonPrimitive(it)) })
                })
            }
        }
        val stopSequences = geminiStopSequences(request.preset.stop)
        val explicitSafetySettings = request.metadata["safetySettings"]
            ?: request.preset.raw["safetySettings"]
        return buildJsonObject {
            put("contents", contents)
            systemInstruction?.let { put("systemInstruction", it) }
            put("generationConfig", buildJsonObject {
                request.preset.temperature?.let { put("temperature", JsonPrimitive(it)) }
                request.preset.topP?.let { put("topP", JsonPrimitive(it)) }
                request.preset.topK?.let { put("topK", JsonPrimitive(it)) }
                (request.prompt.maxTokens ?: request.preset.maxCompletionTokens ?: request.preset.maxTokens)
                    ?.let { put("maxOutputTokens", JsonPrimitive(it)) }
                // SillyTavern's -1 means "choose a random seed". Gemini expects
                // a non-negative integer, which is equivalent to omitting it.
                request.preset.seed?.takeIf { it >= 0 }?.let { put("seed", JsonPrimitive(it)) }
                request.preset.presencePenalty?.let { put("presencePenalty", JsonPrimitive(it)) }
                request.preset.frequencyPenalty?.let { put("frequencyPenalty", JsonPrimitive(it)) }
                if (stopSequences.isNotEmpty()) {
                    put("stopSequences", buildJsonArray { stopSequences.forEach { add(JsonPrimitive(it)) } })
                }
                request.preset.raw["responseMimeType"]?.let { put("responseMimeType", it) }
                request.preset.raw["responseSchema"]?.let { put("responseSchema", it) }
                request.preset.raw["thinkingConfig"]?.let { put("thinkingConfig", it) }
                (request.preset.raw["generationConfigExtra"] as? JsonObject)?.forEach { (key, value) -> put(key, value) }
            })
            put("safetySettings", explicitSafetySettings ?: defaultGeminiSafetySettings())
            request.preset.raw["tools"]?.let { put("tools", it) }
            request.metadata["tools"]?.let { tools ->
                // TODO: non-function/custom tools (e.g. google_search) still need a
                // dedicated mapping; until then a mismatched shape falls back to the
                // previous raw pass-through (which Gemini rejects with 400).
                put("tools", convertOpenAiToolsToGemini(tools) ?: tools)
            }
            (request.metadata["toolConfig"] ?: request.preset.raw["toolConfig"])?.let { put("toolConfig", it) }
        }
    }

    private fun buildContents(request: GenerateRequest): JsonArray {
        val hasMessageAttachments = request.prompt.messages.any { it.attachments.isNotEmpty() }
        val grouped = mutableListOf<GeminiContentBuilder>()
        request.prompt.messages.filter { it.role != MessageRole.System }.forEach { message ->
            val role = if (message.role == MessageRole.User || message.role == MessageRole.Tool) "user" else "model"
            val images = imageParts(message.attachments)
            val current = grouped.lastOrNull()?.takeIf { it.role == role }
                ?: GeminiContentBuilder(role, mutableListOf()).also { grouped += it }
            if (message.content.isNotEmpty() || images.isEmpty()) {
                current.parts += buildJsonObject { put("text", JsonPrimitive(message.content)) }
            }
            current.parts += images
        }

        val legacyImages = if (hasMessageAttachments) emptyList() else imageParts(request.attachments)
        if (legacyImages.isNotEmpty()) {
            val target = grouped.indexOfLast { it.role == "user" }
            if (target >= 0) grouped[target].parts += legacyImages
            else grouped += GeminiContentBuilder("user", legacyImages.toMutableList())
        }

        return JsonArray(grouped.map { content ->
            buildJsonObject {
                put("role", JsonPrimitive(content.role))
                put("parts", JsonArray(content.parts))
            }
        })
    }

    private fun imageParts(attachments: List<Attachment>): List<JsonObject> =
        attachments.mapNotNull { attachment ->
            val data = attachment.visionBase64(resolveAttachmentBytes) ?: return@mapNotNull null
            buildJsonObject {
                put("inlineData", buildJsonObject {
                    put("mimeType", JsonPrimitive(attachment.mimeType))
                    put("data", JsonPrimitive(data))
                })
            }
        }

    /** ST src/constants.js:141-162 GEMINI_SAFETY — five categories, threshold OFF. */
    private fun defaultGeminiSafetySettings(): JsonArray = buildJsonArray {
        GEMINI_SAFETY_CATEGORIES.forEach { category ->
            add(buildJsonObject {
                put("category", JsonPrimitive(category))
                put("threshold", JsonPrimitive("OFF"))
            })
        }
    }

    /**
     * ST clamps Gemini stops to 5 entries of 1-16 characters
     * (openai.js:2906-2908). ST drops over-long stops; truncating instead
     * keeps the configured stop while never exceeding Gemini's limits.
     */
    private fun geminiStopSequences(stops: List<String>): List<String> =
        stops.map { it.take(16) }.filter { it.isNotEmpty() }.take(5)

    /**
     * chat-completions.js:571-594: OpenAI `{type:"function", function:{...}}`
     * tools become one `{functionDeclarations:[...]}` entry. Returns null when
     * the array does not match that shape so the caller can keep the previous
     * pass-through behavior.
     */
    private fun convertOpenAiToolsToGemini(tools: JsonElement): JsonArray? {
        if (tools !is JsonArray || tools.isEmpty()) return null
        val declarations = mutableListOf<JsonObject>()
        for (element in tools) {
            val tool = element as? JsonObject ?: return null
            if (tool["type"]?.jsonPrimitive?.contentOrNull != "function") return null
            val function = tool["function"] as? JsonObject ?: return null
            val name = function["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return null
            declarations += buildJsonObject {
                put("name", JsonPrimitive(name))
                function["description"]?.let { put("description", it) }
                (function["parameters"] as? JsonObject)?.let { parameters ->
                    // ST drops the JSON-schema $schema marker (chat-completions.js:576-578).
                    val cleaned = JsonObject(parameters.filterKeys { it != "\$schema" })
                    val properties = cleaned["properties"] as? JsonObject
                    // ST removes an empty parameters object (chat-completions.js:579-581).
                    if (properties == null || properties.isNotEmpty()) put("parameters", cleaned)
                }
            }
        }
        if (declarations.isEmpty()) return null
        return buildJsonArray {
            add(buildJsonObject {
                put("functionDeclarations", JsonArray(declarations))
            })
        }
    }

    private fun parseGeminiResponse(data: String): GeminiParsed = runCatching {
        val obj = json.parseToJsonElement(data).jsonObject
        val candidates = obj["candidates"] as? JsonArray ?: JsonArray(emptyList())
        val textParts = mutableListOf<String>()
        val reasoningParts = mutableListOf<String>()
        val functionCalls = mutableListOf<JsonObject>()
        val finishReasons = mutableListOf<String>()
        candidates.forEach { candidateElement ->
            val candidate = candidateElement as? JsonObject ?: return@forEach
            candidate["finishReason"]?.jsonPrimitive?.contentOrNull?.let(finishReasons::add)
            val parts = (candidate["content"] as? JsonObject)?.get("parts") as? JsonArray
                ?: return@forEach
            parts.forEach { partElement ->
                val part = partElement as? JsonObject ?: return@forEach
                (part["functionCall"] as? JsonObject)?.let(functionCalls::add)
                val text = part["text"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                val isThought = part["thought"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() == true
                if (isThought) reasoningParts += text else textParts += text
            }
        }
        val safetyBlock = (obj["promptFeedback"] as? JsonObject)
            ?.get("blockReason")?.jsonPrimitive?.contentOrNull
            ?: finishReasons.firstOrNull { it in blockingFinishReasons }
        GeminiParsed(
            text = textParts.joinToString(""),
            reasoning = reasoningParts.joinToString(""),
            finishReason = finishReasons.distinct().joinToString(",").takeIf { it.isNotBlank() },
            usage = obj["usageMetadata"] as? JsonObject,
            safetyBlock = safetyBlock,
            toolCalls = functionCalls,
        )
    }.getOrDefault(GeminiParsed())

    private fun Request.Builder.applyGeminiHeaders(config: ProviderConfig): Request.Builder = apply {
        config.apiKey?.takeIf { it.isNotBlank() }?.let { header("x-goog-api-key", it) }
        config.headers.forEach { (name, value) -> header(name, value) }
    }

    private data class GeminiContentBuilder(
        val role: String,
        val parts: MutableList<JsonObject>,
    )

    private data class GeminiParsed(
        val text: String = "",
        val reasoning: String = "",
        val finishReason: String? = null,
        val usage: JsonObject? = null,
        val safetyBlock: String? = null,
        val toolCalls: List<JsonObject> = emptyList(),
    )

    private companion object {
        /** ST GEMINI_SAFETY order (src/constants.js:141-162). */
        val GEMINI_SAFETY_CATEGORIES = listOf(
            "HARM_CATEGORY_HARASSMENT",
            "HARM_CATEGORY_HATE_SPEECH",
            "HARM_CATEGORY_SEXUALLY_EXPLICIT",
            "HARM_CATEGORY_DANGEROUS_CONTENT",
            "HARM_CATEGORY_CIVIC_INTEGRITY",
        )
        val blockingFinishReasons = setOf("SAFETY", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII", "RECITATION")
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
