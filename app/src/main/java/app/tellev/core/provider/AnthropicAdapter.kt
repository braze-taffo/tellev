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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull

class AnthropicAdapter(
    private val client: OkHttpClient = OkHttpClient(),
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val resolveAttachmentBytes: ((Attachment) -> ByteArray?)? = null,
) : ProviderAdapter {
    override val id: String = ProviderCatalog.ANTHROPIC
    override val displayName: String = "Anthropic"
    override val capabilities: Set<ProviderCapability> = setOf(
        ProviderCapability.Chat,
        ProviderCapability.Streaming,
        ProviderCapability.Vision,
    )

    override suspend fun checkStatus(config: ProviderConfig): ProviderStatus {
        val request = Request.Builder()
            .url(config.baseUrl.trimEnd('/') + "/v1/messages")
            .header("x-api-key", config.apiKey.orEmpty())
            .header("anthropic-version", "2023-06-01")
            .header("Content-Type", "application/json")
            .post("{}".toRequestBody(JSON))
            .build()
        return runCatching {
            client.newCall(request).execute().use { response ->
                ProviderStatus(
                    available = response.code != 401 && response.code != 403,
                    message = if (response.isSuccessful) "Connected" else "HTTP ${response.code}",
                )
            }
        }.getOrElse {
            ProviderStatus(available = false, message = it.message ?: "Connection failed")
        }
    }

    override suspend fun listModels(config: ProviderConfig): List<ProviderModel> {
        return listOf(
            ProviderModel(id = "claude-sonnet-4-20250514", displayName = "Claude Sonnet 4", capabilities = capabilities),
            ProviderModel(id = "claude-3-5-sonnet-20241022", displayName = "Claude 3.5 Sonnet", capabilities = capabilities),
            ProviderModel(id = "claude-3-opus-20240229", displayName = "Claude 3 Opus", capabilities = capabilities),
            ProviderModel(id = "claude-3-haiku-20240307", displayName = "Claude 3 Haiku", capabilities = capabilities),
        )
    }

    /**
     * Mirrors SillyTavern's `convertClaudeMessages`
     * (src/prompt-converters.js:197-376, called by chat-completions.js):
     *
     *  - every *leading* system message is collected into the single `system`
     *    string, in order, separated by a blank line; blank ones are skipped;
     *  - a system message that appears after the conversation started is sent
     *    as a `user` turn (the Messages API has no mid-conversation system role);
     *  - names are folded into the text (`Name: content`) because the Messages
     *    API does not accept a name field;
     *  - consecutive turns with the same role are merged, as ST does before
     *    sending the request (prompt-converters.js:344-353).
     *
     * `internal` so unit tests can assert the wire body without a network peer.
     */
    internal fun buildPayload(config: ProviderConfig, request: GenerateRequest): JsonObject {
        val messages = request.prompt.messages
        val leadingSystemCount = messages.indexOfFirst { it.role != MessageRole.System }
            .takeIf { it >= 0 } ?: messages.size
        val systemMessage = messages.take(leadingSystemCount)
            .asSequence()
            .map { it.content }
            .filter { it.isNotBlank() }
            .joinToString("\n\n")
        val rawConversation = mergeConversationTurns(request, leadingSystemCount)
        // Anthropic Messages API requires a non-empty `messages` array starting with
        // a `user` turn (ST prompt-converters.js:222-230 injects PROMPT_PLACEHOLDER).
        val conversationMessages = when {
            rawConversation.firstOrNull()?.role != "user" ->
                listOf(AnthropicTurn("user", mutableListOf(PROMPT_PLACEHOLDER))) + rawConversation
            else -> rawConversation
        }

        return buildJsonObject {
            put("model", JsonPrimitive(config.model ?: "claude-sonnet-4-20250514"))
            put("max_tokens", JsonPrimitive(request.preset.maxTokens ?: 8192))
            put("stream", JsonPrimitive(request.stream))
            request.preset.temperature?.let { put("temperature", JsonPrimitive(it)) }
            request.preset.topP?.let { put("top_p", JsonPrimitive(it)) }
            if (systemMessage.isNotBlank()) {
                put("system", JsonPrimitive(systemMessage))
            }
            if (request.preset.stop.isNotEmpty()) {
                put("stop_sequences", buildJsonArray { request.preset.stop.forEach { add(JsonPrimitive(it)) } })
            }
            put("messages", buildJsonArray {
                conversationMessages.forEach { msg ->
                    add(buildJsonObject {
                        put("role", JsonPrimitive(msg.role))
                        if (msg.images.isEmpty()) {
                            put("content", JsonPrimitive(msg.texts.joinToString("\n")))
                        } else {
                            val text = msg.texts.filter { it.isNotEmpty() }.joinToString("\n")
                            put("content", buildJsonArray {
                                msg.images.forEach { add(it) }
                                if (text.isNotEmpty()) add(buildJsonObject {
                                    put("type", JsonPrimitive("text"))
                                    put("text", JsonPrimitive(text))
                                })
                            })
                        }
                    })
                }
            })
        }
    }

    /**
     * ST convertClaudeMessages: mid-chat system turns become user turns
     * (prompt-converters.js:253-268), names are moved into the text and then
     * removed (:270-313), and adjacent same-role turns are merged (:344-353).
     */
    private fun mergeConversationTurns(request: GenerateRequest, firstIndex: Int): List<AnthropicTurn> {
        val messages = request.prompt.messages
        val legacyAttachmentIndex = request.legacyUserAttachmentIndex()
        val merged = mutableListOf<AnthropicTurn>()
        for (index in firstIndex until messages.size) {
            val message = messages[index]
            val role = when (message.role) {
                MessageRole.System, MessageRole.User -> "user"
                else -> "assistant"
            }
            // ST deletes the name after turning a system message into a user
            // message (prompt-converters.js:266-267); the generic "User" label
            // is not a speaker name and must not leak into the prompt.
            val name = message.name?.takeIf {
                message.role != MessageRole.System && it.isNotBlank() && it != "User"
            }
            val attachments = if (index == legacyAttachmentIndex) request.attachments else message.attachments
            val images = attachments.mapNotNull { attachment ->
                val data = attachment.visionBase64(resolveAttachmentBytes) ?: return@mapNotNull null
                buildJsonObject {
                    put("type", JsonPrimitive("image"))
                    put("source", buildJsonObject {
                        put("type", JsonPrimitive("base64"))
                        put("media_type", JsonPrimitive(attachment.mimeType))
                        put("data", JsonPrimitive(data))
                    })
                }
            }
            val content = if (name != null && (message.content.isNotEmpty() || images.isEmpty())) {
                "$name: ${message.content}"
            } else message.content
            val turn = merged.lastOrNull()?.takeIf { it.role == role }
                ?: AnthropicTurn(role).also { merged += it }
            turn.texts += content
            turn.images += images
        }
        return merged
    }

    override fun streamGenerate(config: ProviderConfig, request: GenerateRequest): Flow<GenerateChunk> = flow {
        val payload = buildPayload(config, request)

        val httpRequest = Request.Builder()
            .url(config.baseUrl.trimEnd('/') + "/v1/messages")
            .header("x-api-key", config.apiKey.orEmpty())
            .header("anthropic-version", "2023-06-01")
            .header("Content-Type", "application/json")
            .apply { config.headers.forEach { (k, v) -> header(k, v) } }
            .post(payload.toString().toRequestBody(JSON))
            .build()

        val call = client.newCall(httpRequest)
        // guard 子 Job 无协程体可等：取消级联到达的瞬间即终结并断开连接，
        // 让阻塞中的 body 读立即抛错，而不是等到读超时（生产配置 5 分钟）。
        val callGuard = Job(coroutineContext[Job])
        callGuard.invokeOnCompletion { if (!call.isCanceled()) call.cancel() }
        call.execute().use { response ->
            if (!response.isSuccessful) {
                // 带上状态码与请求路径，避免裸响应体（如网关 404 页面）无法定位问题端点。
                emit(GenerateChunk.Failed(TellevError(
                    code = "anthropic_http_${response.code}",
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
                while (source != null && !source.exhausted()) {
                    val line = source.readUtf8Line().orEmpty()
                    if (!line.startsWith("data:")) continue
                    val data = line.removePrefix("data:").trim()
                    if (data == "[DONE]") break
                    val parsed = runCatching {
                        val obj = json.parseToJsonElement(data).jsonObject
                        val type = obj["type"]?.jsonPrimitive?.contentOrNull
                        when (type) {
                            "content_block_delta" -> {
                                obj["delta"]?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull.orEmpty()
                            }
                            else -> ""
                        }
                    }.getOrDefault("")
                    if (parsed.isNotEmpty()) {
                        fullText.append(parsed)
                        emit(GenerateChunk.Delta(parsed))
                    }
                }
                emit(GenerateChunk.Completed(fullText.toString()))
            } else {
                val body = response.body?.string().orEmpty()
                val text = runCatching {
                    val obj = json.parseToJsonElement(body).jsonObject
                    obj["content"]?.jsonArray?.firstOrNull()?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull.orEmpty()
                }.getOrDefault("")
                emit(GenerateChunk.Completed(text))
            }
        }
        callGuard.complete()
    }.flowOn(Dispatchers.IO)

    private class AnthropicTurn(
        val role: String,
        val texts: MutableList<String> = mutableListOf(),
        val images: MutableList<JsonObject> = mutableListOf(),
    )

    private companion object {
        const val PROMPT_PLACEHOLDER = "Let's get started."
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
