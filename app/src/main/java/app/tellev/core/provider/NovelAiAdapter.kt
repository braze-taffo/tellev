package app.tellev.core.provider

import app.tellev.core.model.MessageRole
import app.tellev.core.model.TellevError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlin.coroutines.coroutineContext
import kotlinx.serialization.json.Json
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
 * NovelAI adapter - uses the NovelAI text generation API.
 * Supports both their curated models and user fine-tuned models.
 */
class NovelAiAdapter(
    private val client: OkHttpClient = OkHttpClient(),
    private val json: Json = Json { ignoreUnknownKeys = true },
) : ProviderAdapter {
    override val id: String = ProviderCatalog.NOVELAI
    override val displayName: String = "NovelAI"
    override val capabilities: Set<ProviderCapability> = setOf(
        ProviderCapability.Text,
        ProviderCapability.Streaming,
    )

    override suspend fun checkStatus(config: ProviderConfig): ProviderStatus {
        val request = Request.Builder()
            .url(config.baseUrl.trimEnd('/') + "/user/subscription")
            .header("Authorization", "Bearer ${config.apiKey.orEmpty()}")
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
        return listOf(
            ProviderModel(id = "clio-v1", displayName = "Clio", capabilities = capabilities),
            ProviderModel(id = "kayra-v1", displayName = "Kayra", capabilities = capabilities),
            ProviderModel(id = "llama-3-erato-v1", displayName = "Erato (LLaMA 3)", capabilities = capabilities),
        )
    }

    override fun streamGenerate(config: ProviderConfig, request: GenerateRequest): Flow<GenerateChunk> = flow {
        val promptText = request.prompt.messages.joinToString("\n") { it.content }
        val model = config.model ?: "kayra-v1"

        val payload = buildJsonObject {
            put("model", JsonPrimitive(model))
            put("input", JsonPrimitive(promptText))
            // NovelAI has no `stream` request field; streaming is selected by the
            // `/ai/generate-stream` endpoint, and `use_string` tells the server the
            // input is already text (nai-settings.js:573-606, novelai.js:210-246).
            put("parameters", buildJsonObject {
                put("use_string", JsonPrimitive(true))
                request.preset.temperature?.let { put("temperature", JsonPrimitive(it)) }
                request.preset.topP?.let { put("top_p", JsonPrimitive(it)) }
                request.preset.topK?.let { put("top_k", JsonPrimitive(it)) }
                request.preset.maxTokens?.let { put("max_length", JsonPrimitive(it)) }
                if (request.preset.stop.isNotEmpty()) {
                    put("stop_sequences", buildJsonArray { request.preset.stop.forEach { add(JsonPrimitive(it)) } })
                }
            })
        }

        val httpRequest = Request.Builder()
            .url(novelAiGenerateUrl(config.baseUrl, request.stream))
            .header("Authorization", "Bearer ${config.apiKey.orEmpty()}")
            .header("Content-Type", "application/json")
            .apply { config.headers.forEach { (k, v) -> header(k, v) } }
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
                    code = "novelai_http_${response.code}",
                    message = response.body?.string().orEmpty().ifBlank { response.message },
                    retryable = response.code in 429..599,
                )))
                return@use
            }

            if (request.stream) {
                val source = response.body?.source()
                val fullText = StringBuilder()
                while (source != null && !source.exhausted()) {
                    val line = source.readUtf8Line().orEmpty()
                    val parsed = parseNovelAiStreamFrame(line, json)
                    if (parsed.isNotEmpty()) {
                        fullText.append(parsed)
                        emit(GenerateChunk.Delta(parsed))
                    }
                }
                emit(GenerateChunk.Completed(fullText.toString()))
            } else {
                val body = response.body?.string().orEmpty()
                val text = runCatching {
                    json.parseToJsonElement(body).jsonObject["output"]?.jsonPrimitive?.contentOrNull.orEmpty()
                }.getOrDefault("")
                emit(GenerateChunk.Completed(text))
            }
        }
        callGuard.complete()
    }.flowOn(Dispatchers.IO)

    private companion object {
        val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

/**
 * ST novelai.js:267-268 — streaming requests use the dedicated stream endpoint;
 * non-streaming requests keep `/ai/generate`.
 */
internal fun novelAiGenerateUrl(baseUrl: String, stream: Boolean): String =
    baseUrl.trimEnd('/') + if (stream) "/ai/generate-stream" else "/ai/generate"

/**
 * Parses one SSE line of the NovelAI stream. The API emits one
 * `data: {"token":"..."}` frame per generated token (nai-settings.js:758-772);
 * relays that buffer the whole reply may emit `output` instead.
 */
internal fun parseNovelAiStreamFrame(line: String, json: Json = Json { ignoreUnknownKeys = true }): String {
    val trimmed = line.trim()
    if (trimmed.isEmpty()) return ""
    val data = if (trimmed.startsWith("data:")) trimmed.removePrefix("data:").trim() else trimmed
    if (data.isEmpty() || data == "[DONE]") return ""
    return runCatching {
        val obj = json.parseToJsonElement(data).jsonObject
        obj["token"]?.jsonPrimitive?.contentOrNull
            ?: obj["output"]?.jsonPrimitive?.contentOrNull
            ?: ""
    }.getOrDefault("")
}
