package app.tellev.core.provider

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.model.Attachment
import app.tellev.core.model.MessageRole
import app.tellev.core.model.TellevError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlin.coroutines.coroutineContext

internal class ModelListHttpFailure(val status: Int) : java.io.IOException("HTTP $status")

class OpenAiCompatibleAdapter(
    private val client: OkHttpClient = OkHttpClient(),
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val providerId: String = ProviderCatalog.OPENAI_COMPATIBLE,
    private val providerDisplayName: String = "OpenAI-compatible",
    private val defaultModel: String? = null,
    private val modelsPath: String = "/v1/models",
    private val chatCompletionsPath: String = "/v1/chat/completions",
    private val supportsModelListing: Boolean = true,
    private val includeUsageByDefault: Boolean = false,
    private val supportsTopKByDefault: Boolean = false,
    private val maxTokensField: String = "max_tokens",
    /** Resolves file-backed attachments (relativePath) to raw bytes for vision requests. */
    private val resolveAttachmentBytes: ((Attachment) -> ByteArray?)? = null,
) : CompletionSettingsAdapter {
    override val id: String = providerId
    override val displayName: String = providerDisplayName
    override val capabilities: Set<ProviderCapability> = setOf(
        ProviderCapability.Chat,
        ProviderCapability.Streaming,
        ProviderCapability.Vision,
    )

    override suspend fun checkStatus(config: ProviderConfig): ProviderStatus {
        if (config.baseUrl.isBlank()) {
            return ProviderStatus(available = false, message = UiStrings.get(S.oai_status_base_url_required))
        }

        if (supportsModelListing(config)) {
            val modelProbe = probeModelsEndpoint(config)
            if (modelProbe != null) {
                if (modelProbe.status.available || modelProbe.httpCode in setOf(401, 403)) {
                    // A successful model list does not prove that generation
                    // works. DeepSeek's connection test must exercise the same
                    // authenticated chat endpoint used by real conversations.
                    return if (providerId == ProviderCatalog.DEEPSEEK && modelProbe.status.available) {
                        probeChatCompletionsEndpoint(config)
                    } else {
                        modelProbe.status
                    }
                }
            }
        }

        return probeChatCompletionsEndpoint(config)
    }

    private fun probeModelsEndpoint(config: ProviderConfig): StatusProbe? {
        val request = Request.Builder()
            .url(config.endpoint(effectiveModelsPath(config)))
            .applyHeaders(config)
            .get()
            .build()

        return runCatching {
            client.newCall(request).execute().use { response ->
                StatusProbe(
                    status = ProviderStatus(
                        available = response.isSuccessful,
                        message = if (response.isSuccessful) {
                            UiStrings.get(S.oai_status_connected)
                        } else {
                            ProviderCallLog.formatFailure(
                                response.code,
                                request.method,
                                request.url.toString(),
                                body = "",
                                fallback = "HTTP ${response.code}",
                            )
                        },
                    ),
                    httpCode = response.code,
                )
            }
        }.getOrElse {
            StatusProbe(
                status = ProviderStatus(available = false, message = it.message ?: UiStrings.get(S.oai_status_connection_failed)),
                httpCode = null,
            )
        }
    }

    private fun probeChatCompletionsEndpoint(config: ProviderConfig): ProviderStatus {
        val model = config.model?.takeIf { it.isNotBlank() }
            ?: defaultModel?.takeIf { it.isNotBlank() }
            ?: return ProviderStatus(
                available = false,
                message = UiStrings.get(S.oai_status_model_required),
            )

        val request = Request.Builder()
            .url(config.endpoint(effectiveChatCompletionsPath(config)))
            .applyHeaders(config)
            .post(buildStatusPayload(config, model).toString().toRequestBody(JSON))
            .build()

        return runCatching {
            client.newCall(request).execute().use { response ->
                ProviderStatus(
                    available = response.isSuccessful,
                    message = if (response.isSuccessful) {
                        UiStrings.get(S.oai_status_connected)
                    } else {
                        ProviderCallLog.formatFailure(
                            response.code,
                            request.method,
                            request.url.toString(),
                            response.body?.string().orEmpty(),
                            fallback = "HTTP ${response.code}",
                        )
                    },
                )
            }
        }.getOrElse {
            ProviderStatus(available = false, message = it.message ?: UiStrings.get(S.oai_status_connection_failed))
        }
    }

    override suspend fun listModels(config: ProviderConfig): List<ProviderModel> {
        // An explicit list button needs the server's actual list. A connection probe and the
        // traditional settings picker still support servers with no model-list endpoint.
        val exact = config.optionBoolean("requireModelsResponse") == true
        val fallback = if (exact) emptyList() else fallbackModels(config)
        if (!exact && !supportsModelListing(config)) return fallback
        return try {
            val request = Request.Builder()
                .url(config.endpoint(effectiveModelsPath(config)))
                .applyHeaders(config)
                .get()
                .build()
            client.newCall(request).executeCancellable { response ->
                if (!response.isSuccessful) {
                    if (exact) throw ModelListHttpFailure(response.code)
                    return@executeCancellable fallback
                }
                val body = response.body?.string().orEmpty()
                val data = json.parseToJsonElement(body).jsonObject["data"] as? JsonArray ?: return@executeCancellable fallback
                data.mapNotNull { item ->
                    val id = ((item as? JsonObject)?.get("id") as? JsonPrimitive)?.contentOrNull
                        ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    ProviderModel(id = id, capabilities = capabilities)
                }.ifEmpty { fallback }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (exact) throw failure
            fallback
        }
    }

    override fun streamGenerate(config: ProviderConfig, request: GenerateRequest): Flow<GenerateChunk> = flow {
        val payload = buildPayload(config, request)
        val httpRequest = Request.Builder()
            .url(config.endpoint(effectiveChatCompletionsPath(config)))
            .applyHeaders(config)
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
                    // 错误消息带上状态码与请求路径：中转站返回的裸响应体（如
                    // HTML "Page not found"）不标明是哪个端点 404 就没法排查。
                    val body = response.body?.string().orEmpty()
                    emit(
                        GenerateChunk.Failed(
                            TellevError(
                                code = "provider_http_${response.code}",
                                message = ProviderCallLog.formatFailure(
                                    response.code,
                                    httpRequest.method,
                                    httpRequest.url.toString(),
                                    body,
                                    fallback = response.message,
                                ),
                                retryable = response.code in 429..599,
                            ),
                        ),
                    )
                    return@use
                }

                if (request.stream) {
                    val source = response.body?.source()
                    val captureDiagnostics = request.metadata["capture_response_diagnostics"]?.jsonPrimitive?.contentOrNull == "true"
                    val responseSample = StringBuilder()
                    var dataFrames = 0
                    var sawDone = false
                    val fullText = StringBuilder()
                    val reasoningText = StringBuilder()
                    var finishReason: String? = null
                    var lastUsage: JsonObject? = null
                    val toolCallAccumulator = mutableMapOf<Int, ToolCallAccumulator>()

                    while (source != null && !source.exhausted()) {
                        coroutineContext.ensureActive()

                        val line = source.readUtf8Line().orEmpty()
                        if (!line.startsWith("data:")) continue
                        val data = line.removePrefix("data:").trim()
                        if (data == "[DONE]") { sawDone = true; break }
                        responseError(data)?.let { error ->
                            emit(GenerateChunk.Failed(error))
                            return@use
                        }
                        dataFrames++
                        if (captureDiagnostics && responseSample.length < 12000) {
                            responseSample.appendLine(data.take(12000 - responseSample.length))
                        }

                        val parsed = parseStreamChunk(data)

                        // Parse reasoning content (DeepSeek, OpenAI o1/o3)
                        val reasoningDelta = parsed.reasoningContent
                        if (reasoningDelta.isNotEmpty()) {
                            reasoningText.append(reasoningDelta)
                            emit(GenerateChunk.Delta("", reasoning = reasoningDelta))
                        }

                        // Parse regular content delta
                        val delta = parsed.content
                        if (delta.isNotEmpty()) {
                            fullText.append(delta)
                            emit(GenerateChunk.Delta(delta))
                        }

                        // Parse tool calls
                        parsed.toolCalls.forEach { tc ->
                            val existing = toolCallAccumulator.getOrPut(tc.index) {
                                ToolCallAccumulator(id = tc.id.orEmpty(), name = tc.name.orEmpty())
                            }
                            if (tc.id != null) existing.id = tc.id
                            if (!tc.name.isNullOrBlank()) existing.name = tc.name
                            existing.arguments.append(tc.arguments.orEmpty())
                        }

                        // Parse finish reason
                        if (parsed.finishReason != null) {
                            finishReason = parsed.finishReason
                        }

                        // Capture usage from the final usage-only chunk
                        // (stream_options.include_usage sends it with empty choices).
                        parsed.usage?.let { lastUsage = it }
                    }

                    if (dataFrames == 0) {
                        emit(GenerateChunk.Failed(TellevError(
                            code = "provider_invalid_stream",
                            message = UiStrings.get(S.oai_error_stream_invalid),
                        )))
                        return@use
                    }
                    if (request.metadata["require_stream_terminator"]?.jsonPrimitive?.contentOrNull == "true" &&
                        !sawDone && finishReason == null
                    ) {
                        emit(GenerateChunk.Failed(TellevError(
                            code = "provider_incomplete_stream",
                            message = UiStrings.get(S.oai_error_stream_incomplete, dataFrames),
                        )))
                        return@use
                    }
                    emit(
                        GenerateChunk.Completed(
                            fullText.toString(),
                            finishReason,
                            usage = lastUsage,
                            toolCalls = serializeToolCalls(toolCallAccumulator),
                            reasoning = reasoningText.toString(),
                            providerDiagnostics = if (captureDiagnostics) buildJsonObject {
                                put("contentType", JsonPrimitive(response.header("Content-Type").orEmpty()))
                                put("dataFrames", JsonPrimitive(dataFrames))
                                put("responseSample", JsonPrimitive(responseSample.toString()))
                            } else null,
                        ),
                    )
                } else {
                    val body = response.body?.string().orEmpty()
                    responseError(body)?.let { error ->
                        emit(GenerateChunk.Failed(error))
                        return@use
                    }
                    val parsed = parseNonStreamResponse(body)
                    emit(
                        GenerateChunk.Completed(
                            parsed.text,
                            parsed.finishReason,
                            usage = parsed.usage,
                            toolCalls = parsed.toolCalls,
                            reasoning = parsed.reasoning,
                        ),
                    )
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            call.cancel()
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
        callGuard.complete()
    }.flowOn(Dispatchers.IO)

    // -- Payload construction --

    override fun completionPayload(config: ProviderConfig, request: GenerateRequest): JsonObject = buildPayload(config, request)

    protected fun buildPayload(config: ProviderConfig, request: GenerateRequest): JsonObject =
        request.completionSettings ?: if (providerId == ProviderCatalog.DEEPSEEK) {
            buildDeepSeekPayload(config, request)
        } else buildJsonObject {
            put("model", JsonPrimitive(config.model ?: defaultModel ?: error(UiStrings.get(S.oai_error_model_not_configured))))
            put("stream", JsonPrimitive(request.stream))
            val includeUsage = config.optionBoolean("includeUsage") ?: includeUsageByDefault
            if (request.stream && includeUsage) {
                put("stream_options", buildJsonObject {
                    put("include_usage", JsonPrimitive(true))
                })
            }
            request.preset.temperature?.let { put("temperature", JsonPrimitive(it)) }
            request.preset.topP?.let { put("top_p", JsonPrimitive(it)) }
            if (config.optionBoolean("supportsTopK") ?: supportsTopKByDefault) {
                request.preset.topK?.let { put("top_k", JsonPrimitive(it)) }
            }
            request.preset.presencePenalty?.let { put("presence_penalty", JsonPrimitive(it)) }
            request.preset.frequencyPenalty?.let { put("frequency_penalty", JsonPrimitive(it)) }
            // SillyTavern presets use -1 as the sentinel for a random seed.
            // OpenAI-compatible APIs generally accept only unsigned/non-negative
            // integers, so the sentinel means that the field must be omitted.
            request.preset.seed?.takeIf { it >= 0 }?.let { put("seed", JsonPrimitive(it)) }
            val maxTokens = request.prompt.maxTokens
                ?: request.preset.maxCompletionTokens
                ?: request.preset.maxTokens
            val outputLengthField = config.optionString("maxTokensField") ?: maxTokensField
            maxTokens?.let { put(outputLengthField, JsonPrimitive(it)) }
            val stopSeqs = request.preset.stop + request.prompt.stop
            if (stopSeqs.isNotEmpty()) {
                put("stop", buildJsonArray { stopSeqs.distinct().forEach { add(JsonPrimitive(it)) } })
            }

            put("messages", buildMessagesArray(config, request))

            if (config.optionBoolean("supportsTools") != false) {
                val tools = request.metadata["tools"]
                if (tools is JsonArray && tools.isNotEmpty()) {
                    put("tools", tools)
                    request.metadata["tool_choice"]?.let { put("tool_choice", it) }
                }
            }

            if (providerId == ProviderCatalog.DEEPSEEK || config.optionBoolean("supportsReasoning") == true) {
                request.preset.raw["thinking"]?.let { put("thinking", it) }
                request.preset.raw["reasoning_effort"]?.let { put("reasoning_effort", it) }
            }
            request.preset.raw["response_format"]?.let { put("response_format", it) }

            val wantLogprobs = request.metadata["logprobs"]
            if (wantLogprobs is JsonPrimitive && wantLogprobs.content.toBooleanStrictOrNull() == true) {
                put("logprobs", JsonPrimitive(true))
                request.metadata["top_logprobs"]?.let { put("top_logprobs", it) }
            }

            val creationAgent = request.metadata["creation_agent"]?.jsonPrimitive?.contentOrNull == "true"
            val reserved = setOf("messages", "model", "stream", "stream_options") +
                if (creationAgent) setOf(
                    "tools", "tool_choice", "stop", "temperature", "top_p",
                    "max_tokens", "max_completion_tokens", outputLengthField, "response_format",
                ) else emptySet()
            (config.options["extraBody"] as? JsonObject)?.forEach { (key, value) ->
                if (key !in reserved) put(key, value)
            }
        }

    /**
     * DeepSeek deliberately has a small, fixed request contract. Arbitrary
     * OpenAI-compatible options must never leak into this payload.
     */
    private fun buildDeepSeekPayload(config: ProviderConfig, request: GenerateRequest): JsonObject =
        buildJsonObject {
            put("model", JsonPrimitive(config.model ?: defaultModel ?: "deepseek-v4-flash"))
            put("stream", JsonPrimitive(request.stream))
            request.preset.temperature?.let { put("temperature", JsonPrimitive(it)) }
            request.preset.topP?.let { put("top_p", JsonPrimitive(it)) }
            val maxTokens = request.prompt.maxTokens
                ?: request.preset.maxCompletionTokens
                ?: request.preset.maxTokens
            maxTokens?.let { put("max_tokens", JsonPrimitive(it)) }
            val stopSeqs = request.preset.stop + request.prompt.stop
            if (stopSeqs.isNotEmpty()) {
                put("stop", buildJsonArray { stopSeqs.distinct().forEach { add(JsonPrimitive(it)) } })
            }
            put("messages", buildMessagesArray(config.copy(headers = emptyMap(), options = JsonObject(emptyMap())), request))

            val tools = request.metadata["tools"]
            if (tools is JsonArray && tools.isNotEmpty()) {
                put("tools", tools)
                request.metadata["tool_choice"]?.let { put("tool_choice", it) }
            }
            request.preset.raw["thinking"]?.let { put("thinking", it) }
            request.preset.raw["reasoning_effort"]?.let { put("reasoning_effort", it) }
            request.preset.raw["response_format"]?.let { put("response_format", it) }
        }

    protected fun buildMessagesArray(config: ProviderConfig, request: GenerateRequest): JsonArray {
        val supportsVision = config.optionBoolean("supportsVision") == true
        val legacyAttachmentIndex = if (supportsVision) request.legacyUserAttachmentIndex() else -1

        return buildJsonArray {
            request.prompt.messages.forEachIndexed { index, promptMessage ->
                add(
                    buildJsonObject {
                        put("role", JsonPrimitive(mapRole(promptMessage.role)))
                        promptMessage.name?.let { put("name", JsonPrimitive(it)) }

                        if (promptMessage.wireFields != null) {
                            promptMessage.wireFields.forEach { (key, value) -> put(key, value) }
                        } else if (supportsVision && promptMessage.role == MessageRole.User) {
                            val attachments = if (index == legacyAttachmentIndex) request.attachments else promptMessage.attachments
                            put("content", openAiVisionContent(promptMessage.content, attachments, resolveAttachmentBytes))
                        } else {
                            put("content", JsonPrimitive(promptMessage.content))
                        }
                    },
                )
            }
        }
    }

    // -- Response parsing --

    private fun responseError(data: String): TellevError? {
        val obj = runCatching { json.parseToJsonElement(data) as? JsonObject }.getOrNull()
            ?: return null
        val error = obj["error"]?.takeUnless { it is JsonNull }
            ?: (obj["detail"] as? JsonObject)?.get("error")?.takeUnless { it is JsonNull }
        val message = when (error) {
            null -> {
                if (obj["choices"] != null || obj["usage"] != null) return null
                val code = (obj["code"] as? JsonPrimitive)
                    ?.takeIf { it.isString || it.doubleOrNull != null }?.contentOrNull?.trim()
                if (code.isNullOrEmpty() || code == "0" || code == "200") return null
                (obj["message"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content
                    ?: (obj["msg"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content
                    ?: return null
            }
            is JsonObject -> (error["message"] as? JsonPrimitive)?.contentOrNull ?: error.toString()
            is JsonPrimitive -> error.contentOrNull
            else -> error.toString()
        }
        return TellevError(
            code = "provider_response_error",
            message = message?.take(2000)?.takeIf { it.isNotBlank() } ?: UiStrings.get(S.oai_error_response_error),
        )
    }

    private fun parseStreamChunk(data: String): StreamChunkParsed {
        return runCatching {
            val obj = json.parseToJsonElement(data).jsonObject

            // Usage arrives in a final chunk with empty choices (when
            // stream_options.include_usage is set). Capture it before the
            // choice null-check so it isn't discarded.
            val usage = obj["usage"] as? JsonObject

            val choice = obj["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                ?: return@runCatching StreamChunkParsed(usage = usage)
            // Read the terminal marker before requiring a delta: a relay that
            // sends {"finish_reason":"stop"} with no delta object would otherwise
            // lose the marker and look like a stream cut off before completion.
            val finishReason = choice["finish_reason"]?.jsonPrimitive?.contentOrNull
            val delta = choice["delta"]?.jsonObject
                ?: return@runCatching StreamChunkParsed(finishReason = finishReason, usage = usage)

            val content = delta["content"]?.jsonPrimitive?.contentOrNull.orEmpty()

            // Reasoning content (DeepSeek R1, OpenAI o-series)
            val reasoningContent = (delta["reasoning_content"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                .ifEmpty { (delta["reasoning"] as? JsonPrimitive)?.contentOrNull.orEmpty() }

            // Tool calls
            val toolCalls = parseToolCallDeltas(delta["tool_calls"])

            StreamChunkParsed(
                content = content,
                reasoningContent = reasoningContent,
                finishReason = finishReason,
                toolCalls = toolCalls,
                usage = usage,
            )
        }.getOrDefault(StreamChunkParsed())
    }

    private fun parseToolCallDeltas(element: JsonElement?): List<ToolCallDelta> {
        if (element !is JsonArray) return emptyList()
        return element.mapNotNull { item ->
            runCatching {
                val obj = item.jsonObject
                val index = obj["index"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
                val id = obj["id"]?.jsonPrimitive?.contentOrNull
                val func = obj["function"]?.jsonObject
                val name = func?.get("name")?.jsonPrimitive?.contentOrNull
                val arguments = when (val value = func?.get("arguments")) {
                    is JsonPrimitive -> value.contentOrNull
                    is JsonObject -> value.toString()
                    else -> null
                }
                ToolCallDelta(index = index, id = id, name = name, arguments = arguments)
            }.getOrNull()
        }
    }

    private fun parseNonStreamResponse(data: String): NonStreamParsed {
        return runCatching {
            val obj = json.parseToJsonElement(data).jsonObject
            val choice = obj["choices"]?.jsonArray?.firstOrNull()?.jsonObject
            val message = choice?.get("message")?.jsonObject
            val text = message?.get("content")?.jsonPrimitive?.contentOrNull.orEmpty()
            val finishReason = choice?.get("finish_reason")?.jsonPrimitive?.contentOrNull

            // Include reasoning if present
            val reasoning = (message?.get("reasoning_content") as? JsonPrimitive)?.contentOrNull.orEmpty()
                .ifEmpty { (message?.get("reasoning") as? JsonPrimitive)?.contentOrNull.orEmpty() }
            NonStreamParsed(
                text = text,
                reasoning = reasoning,
                finishReason = finishReason,
                usage = obj["usage"] as? JsonObject,
                toolCalls = message?.get("tool_calls") as? JsonArray,
            )
        }.getOrDefault(NonStreamParsed(text = "", finishReason = null))
    }

    private fun serializeToolCalls(accumulator: Map<Int, ToolCallAccumulator>): JsonArray? {
        if (accumulator.isEmpty()) return null
        return buildJsonArray {
            accumulator.toSortedMap().values.forEach { call ->
                add(buildJsonObject {
                    if (call.id.isNotBlank()) put("id", JsonPrimitive(call.id))
                    put("type", JsonPrimitive("function"))
                    put("function", buildJsonObject {
                        put("name", JsonPrimitive(call.name))
                        put("arguments", JsonPrimitive(call.arguments.toString()))
                    })
                })
            }
        }
    }

    // -- Utilities --

    protected fun mapRole(role: MessageRole): String = when (role) {
        MessageRole.System -> "system"
        MessageRole.User -> "user"
        MessageRole.Assistant, MessageRole.Character -> "assistant"
        MessageRole.Tool -> "tool"
    }

    protected fun ProviderConfig.endpoint(path: String): String {
        if (path.startsWith("http://") || path.startsWith("https://")) return path
        val base = baseUrl.trimEnd('/')
        var suffix = if (path.startsWith('/')) path else "/$path"
        if (base.endsWith("/v1", ignoreCase = true) && suffix.startsWith("/v1/", ignoreCase = true)) {
            suffix = suffix.removePrefix("/v1")
        }
        return base + suffix
    }

    private fun ProviderConfig.optionString(key: String): String? =
        (options[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun ProviderConfig.optionBoolean(key: String): Boolean? =
        (options[key] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull()

    /**
     * ping 探测也并入 extraBody（保留 model/stream/max_tokens/messages 四个探测必需字段）：
     * 让「测试连接」真实校验这段 JSON 的合法性与服务端接受度，与正式请求同路径。
     */
    private fun buildStatusPayload(config: ProviderConfig, model: String): JsonObject =
        buildJsonObject {
            put("model", JsonPrimitive(model))
            put("stream", JsonPrimitive(false))
            put("max_tokens", JsonPrimitive(1))
            put("messages", buildJsonArray {
                add(
                    buildJsonObject {
                        put("role", JsonPrimitive("user"))
                        put("content", JsonPrimitive("ping"))
                    },
                )
            })
            (config.options["extraBody"] as? JsonObject)?.forEach { (key, value) ->
                if (key !in setOf("model", "stream", "max_tokens", "messages")) put(key, value)
            }
        }

    private fun fallbackModels(config: ProviderConfig): List<ProviderModel> {
        val model = config.model?.takeIf { it.isNotBlank() }
            ?: defaultModel?.takeIf { it.isNotBlank() }
            ?: return emptyList()
        return listOf(ProviderModel(id = model, capabilities = capabilities))
    }

    protected fun Request.Builder.applyHeaders(config: ProviderConfig): Request.Builder = apply {
        if (providerId == ProviderCatalog.DEEPSEEK) {
            // DeepSeek always uses the official bearer contract. Ignore any
            // stale custom headers or auth settings saved by older builds.
            config.apiKey?.takeIf { it.isNotBlank() }
                ?.let { apiKey -> header("Authorization", "Bearer $apiKey") }
            header("Content-Type", "application/json")
        } else {
            config.apiKey?.takeIf { it.isNotBlank() }?.let { apiKey ->
                val headerName = config.optionString("authHeader") ?: "Authorization"
                // An explicitly empty scheme means a raw-key custom auth header.
                val scheme = (config.options["authScheme"] as? JsonPrimitive)?.contentOrNull ?: "Bearer"
                header(headerName, if (scheme.isBlank()) apiKey else "$scheme $apiKey")
            }
            header("Content-Type", "application/json")
            config.headers.forEach { (name, value) -> header(name, value) }
        }
    }

    private fun supportsModelListing(config: ProviderConfig): Boolean =
        if (providerId == ProviderCatalog.DEEPSEEK) supportsModelListing
        else config.optionBoolean("supportsModelListing") ?: supportsModelListing

    private fun effectiveModelsPath(config: ProviderConfig): String =
        if (providerId == ProviderCatalog.DEEPSEEK) modelsPath
        else config.optionString("modelsPath") ?: modelsPath

    private fun effectiveChatCompletionsPath(config: ProviderConfig): String =
        if (providerId == ProviderCatalog.DEEPSEEK) chatCompletionsPath
        else config.optionString("chatCompletionsPath") ?: chatCompletionsPath

    // -- Data classes for internal parsing --

    private data class StreamChunkParsed(
        val content: String = "",
        val reasoningContent: String = "",
        val finishReason: String? = null,
        val toolCalls: List<ToolCallDelta> = emptyList(),
        val usage: JsonObject? = null,
    )

    private data class ToolCallDelta(
        val index: Int = 0,
        val id: String? = null,
        val name: String? = null,
        val arguments: String? = null,
    )

    private class ToolCallAccumulator(
        var id: String = "",
        var name: String = "",
        val arguments: StringBuilder = StringBuilder(),
    )

    private data class NonStreamParsed(
        val reasoning: String = "",
        val text: String,
        val finishReason: String?,
        val usage: JsonObject? = null,
        val toolCalls: JsonArray? = null,
    )

    private data class StatusProbe(
        val status: ProviderStatus,
        val httpCode: Int?,
    )

    companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
