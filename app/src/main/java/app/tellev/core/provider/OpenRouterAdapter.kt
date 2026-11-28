package app.tellev.core.provider

import app.tellev.core.model.Attachment
import app.tellev.core.model.MessageRole
import app.tellev.core.model.TellevError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlin.coroutines.coroutineContext
import kotlinx.serialization.json.Json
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

/**
 * OpenRouter is an OpenAI-compatible proxy that routes to multiple providers.
 * Uses the standard OpenAI chat completions endpoint with additional OpenRouter headers.
 */
class OpenRouterAdapter(
    private val client: OkHttpClient = OkHttpClient(),
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val resolveAttachmentBytes: ((Attachment) -> ByteArray?)? = null,
) : CompletionSettingsAdapter {
    override val id: String = ProviderCatalog.OPENROUTER
    override val displayName: String = "OpenRouter"
    override val capabilities: Set<ProviderCapability> = setOf(
        ProviderCapability.Chat,
        ProviderCapability.Streaming,
        ProviderCapability.Vision,
    )

    override suspend fun checkStatus(config: ProviderConfig): ProviderStatus {
        val request = Request.Builder()
            .url(config.baseUrl.trimEnd('/') + "/api/v1/models")
            .applyHeaders(config)
            .get()
            .build()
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
        val request = Request.Builder()
            .url(config.baseUrl.trimEnd('/') + "/api/v1/models")
            .applyHeaders(config)
            .get()
            .build()
        return runCatching {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use emptyList<ProviderModel>()
                val body = response.body?.string().orEmpty()
                val data = json.parseToJsonElement(body).jsonObject["data"]?.jsonArray ?: return@use emptyList()
                data.mapNotNull { item ->
                    val modelId = item.jsonObject["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    ProviderModel(id = modelId, capabilities = capabilities)
                }
            }
        }.getOrDefault(emptyList())
    }

    override fun completionPayload(config: ProviderConfig, request: GenerateRequest) = buildJsonObject {
            put("model", JsonPrimitive(config.model ?: "openai/gpt-4o-mini"))
            put("stream", JsonPrimitive(request.stream))
            request.preset.temperature?.let { put("temperature", JsonPrimitive(it)) }
            request.preset.topP?.let { put("top_p", JsonPrimitive(it)) }
            request.preset.maxTokens?.let { put("max_tokens", JsonPrimitive(it)) }
            if (request.preset.stop.isNotEmpty()) {
                put("stop", buildJsonArray { request.preset.stop.forEach { add(JsonPrimitive(it)) } })
            }
            val legacyAttachmentIndex = request.legacyUserAttachmentIndex()
            put("messages", buildJsonArray {
                request.prompt.messages.forEachIndexed { index, msg ->
                    add(buildJsonObject {
                        put("role", JsonPrimitive(when (msg.role) {
                            MessageRole.System -> "system"
                            MessageRole.User -> "user"
                            MessageRole.Assistant, MessageRole.Character -> "assistant"
                            MessageRole.Tool -> "tool"
                        }))
                        if (msg.wireFields == null && msg.role == MessageRole.User) {
                            val attachments = if (index == legacyAttachmentIndex) request.attachments else msg.attachments
                            put("content", openAiVisionContent(msg.content, attachments, resolveAttachmentBytes))
                        } else {
                            put("content", JsonPrimitive(msg.content))
                        }
                        msg.name?.let { put("name", JsonPrimitive(it)) }
                        msg.wireFields?.forEach { (key, value) -> put(key, value) }
                    })
                }
            })
            // SillyTavern OpenRouter requests carry these routing/reasoning
            // fields from the imported preset (chat-completions.js:2306-2350).
            // Forward them verbatim instead of inventing values, and omit the
            // field entirely when the preset does not define it.
            OPENROUTER_PASSTHROUGH_RAW_FIELDS.forEach { key ->
                request.preset.raw[key]?.let { put(key, it) }
            }
        }


    override fun streamGenerate(config: ProviderConfig, request: GenerateRequest): Flow<GenerateChunk> = flow {
        val payload = request.completionSettings ?: completionPayload(config, request)

        val httpRequest = Request.Builder()
            .url(config.baseUrl.trimEnd('/') + "/api/v1/chat/completions")
            .applyHeaders(config)
            .post(payload.toString().toRequestBody(JSON_TYPE))
            .build()

        val call = client.newCall(httpRequest)
        // guard 子 Job 无协程体可等：取消级联到达的瞬间即终结并断开连接，
        // 让阻塞中的 body 读立即抛错，而不是等到读超时（生产配置 5 分钟）。
        val callGuard = Job(coroutineContext[Job])
        callGuard.invokeOnCompletion { if (!call.isCanceled()) call.cancel() }
        call.execute().use { response ->
            if (!response.isSuccessful) {
                emit(GenerateChunk.Failed(TellevError(
                    code = "openrouter_http_${response.code}",
                    message = response.body?.string().orEmpty().ifBlank { response.message },
                    retryable = response.code in 429..599,
                )))
                return@use
            }

            if (request.stream) {
                val source = response.body?.source()
                val fullText = StringBuilder()
                val reasoningText = StringBuilder()
                while (source != null && !source.exhausted()) {
                    val line = source.readUtf8Line().orEmpty()
                    if (!line.startsWith("data:")) continue
                    val data = line.removePrefix("data:").trim()
                    if (data == "[DONE]") break
                    // OpenRouter can report provider failures as an HTTP 200
                    // stream frame (`{"error": ...}`); failing immediately keeps
                    // the user from saving/retrying an empty reply
                    // (openai.js:3173-3175,1648-1670).
                    responseError(data, "openrouter_stream_error")?.let { error ->
                        emit(GenerateChunk.Failed(error))
                        return@use
                    }
                    val parsed = parseStreamDelta(data)
                    // Reasoning can arrive through either OpenRouter's native
                    // `reasoning` field or the OpenAI-compatible
                    // `reasoning_content` fallback (openai.js:3259-3288).
                    if (parsed.reasoning.isNotEmpty()) {
                        reasoningText.append(parsed.reasoning)
                        emit(GenerateChunk.Delta("", reasoning = parsed.reasoning))
                    }
                    if (parsed.content.isNotEmpty()) {
                        fullText.append(parsed.content)
                        emit(GenerateChunk.Delta(parsed.content))
                    }
                }
                emit(GenerateChunk.Completed(fullText.toString(), reasoning = reasoningText.toString()))
            } else {
                val body = response.body?.string().orEmpty()
                responseError(body, "openrouter_response_error")?.let { error ->
                    emit(GenerateChunk.Failed(error))
                    return@use
                }
                val parsed = parseNonStreamMessage(body)
                emit(GenerateChunk.Completed(parsed.content, reasoning = parsed.reasoning))
            }
        }
        callGuard.complete()
    }.flowOn(Dispatchers.IO)

    /** Parses the `error` payload of a 200 response/stream frame (string or object). */
    private fun responseError(data: String, code: String): TellevError? {
        val obj = runCatching { json.parseToJsonElement(data) as? JsonObject }.getOrNull() ?: return null
        val error = obj["error"]?.takeUnless { it is kotlinx.serialization.json.JsonNull }
            ?: (obj["detail"] as? JsonObject)?.get("error")
                ?.takeUnless { it is kotlinx.serialization.json.JsonNull }
            ?: return null
        val message = when (error) {
            is JsonObject -> (error["message"] as? JsonPrimitive)?.contentOrNull
                ?: (error["code"] as? JsonPrimitive)?.contentOrNull
                ?: (error["type"] as? JsonPrimitive)?.contentOrNull
                ?: error.toString()
            is JsonPrimitive -> error.contentOrNull
            else -> error.toString()
        }
        return TellevError(
            code = code,
            message = message?.take(2000)?.takeIf { it.isNotBlank() } ?: "OpenRouter returned an error",
        )
    }

    /** Streaming delta: OpenRouter's native `reasoning` plus the OpenAI-compatible fallbacks. */
    private fun parseStreamDelta(data: String): OpenRouterDelta = runCatching {
        val choice = json.parseToJsonElement(data).jsonObject["choices"]
            ?.jsonArray?.firstOrNull()?.jsonObject
        val delta = choice?.get("delta")?.jsonObject
        val message = choice?.get("message")?.jsonObject
        OpenRouterDelta(
            content = delta?.get("content")?.jsonPrimitive?.contentOrNull
                ?: message?.get("content")?.jsonPrimitive?.contentOrNull
                ?: choice?.get("text")?.jsonPrimitive?.contentOrNull
                ?: "",
            reasoning = delta?.get("reasoning")?.jsonPrimitive?.contentOrNull
                ?: delta?.get("reasoning_content")?.jsonPrimitive?.contentOrNull
                ?: message?.get("reasoning")?.jsonPrimitive?.contentOrNull
                ?: message?.get("reasoning_content")?.jsonPrimitive?.contentOrNull
                ?: "",
        )
    }.getOrDefault(OpenRouterDelta())

    /** Non-streaming body: `choices[0].message.content` plus its reasoning variants. */
    private fun parseNonStreamMessage(body: String): OpenRouterDelta = runCatching {
        val message = json.parseToJsonElement(body).jsonObject["choices"]
            ?.jsonArray?.firstOrNull()?.jsonObject?.get("message")?.jsonObject
        OpenRouterDelta(
            content = message?.get("content")?.jsonPrimitive?.contentOrNull.orEmpty(),
            reasoning = message?.get("reasoning")?.jsonPrimitive?.contentOrNull
                ?: message?.get("reasoning_content")?.jsonPrimitive?.contentOrNull.orEmpty(),
        )
    }.getOrDefault(OpenRouterDelta())

    private fun Request.Builder.applyHeaders(config: ProviderConfig): Request.Builder = apply {
        config.apiKey?.takeIf { it.isNotBlank() }?.let { header("Authorization", "Bearer $it") }
        header("Content-Type", "application/json")
        header("HTTP-Referer", "https://tellev.app")
        header("X-Title", "Tellev")
        config.headers.forEach { (name, value) -> header(name, value) }
    }

    private data class OpenRouterDelta(val content: String = "", val reasoning: String = "")

    private companion object {
        /** Raw ST preset fields OpenRouter accepts verbatim (chat-completions.js:2306-2350). */
        val OPENROUTER_PASSTHROUGH_RAW_FIELDS = listOf(
            "reasoning",
            "provider",
            "transforms",
            "quantizations",
            "route",
            "min_p",
            "top_a",
            "repetition_penalty",
        )
        val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
