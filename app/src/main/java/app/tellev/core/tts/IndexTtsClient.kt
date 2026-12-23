package app.tellev.core.tts

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Client for the local IndexTTS-2.5 service (OpenAI-compatible audio routes, default
 * http://127.0.0.1:8092):
 *
 *  - `GET /v1/audio/voices` is the primary voice-discovery route; any failure (or an empty
 *    result) falls back to `GET /v1/models`, whose body is parsed strictly first and then with
 *    the tolerant regex scanner in [TtsVoiceParser];
 *  - `POST /v1/audio/speech` returns raw WAV bytes. Error bodies follow
 *    `{"error":{"message":...},"detail":...}` and are mapped to [TtsErrorKind].
 *
 * Every request carries `Authorization: Bearer <key or local>` (the server accepts "local" when
 * its API_KEY is unset). Calls are cancellable: coroutine cancellation cancels the HTTP call.
 */
class IndexTtsClient(
    private val client: OkHttpClient,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    suspend fun fetchVoices(baseUrl: String, apiKey: String): List<String> {
        val base = normalizeTtsBaseUrl(baseUrl)
        var firstError: TtsException? = null
        val voicesBody: String? = try {
            getText(url(base, "/v1/audio/voices"), apiKey)
        } catch (e: TtsException) {
            firstError = e
            if (e.kind == TtsErrorKind.AUTH) throw e
            null
        }
        if (voicesBody != null) {
            val voices = TtsVoiceParser.parse(voicesBody)
            if (voices.isNotEmpty()) return voices
        }
        try {
            val modelsBody = getText(url(base, "/v1/models"), apiKey)
            return TtsVoiceParser.parse(modelsBody)
        } catch (e: TtsException) {
            if (e.kind == TtsErrorKind.AUTH) throw e
            // The voices route did answer 200 (just with no wav files): report the empty list,
            // not the fallback route's failure.
            if (voicesBody != null) return emptyList()
            throw firstError ?: e
        }
    }

    suspend fun synthesize(
        baseUrl: String,
        apiKey: String,
        voice: String,
        emotion: Double?,
        input: String,
        cfgValue: Double? = null,
        inferenceTimesteps: Int? = null,
    ): ByteArray {
        val base = normalizeTtsBaseUrl(baseUrl)
        val payload = speechPayload(input, voice, emotion, cfgValue, inferenceTimesteps)
        val request = Request.Builder()
            .url(url(base, "/v1/audio/speech"))
            .header("Authorization", bearer(apiKey))
            .header("Content-Type", "application/json; charset=utf-8")
            .post(payload.toString().toRequestBody(JSON))
            .build()
        val bytes = execute(request)
        if (bytes.isEmpty()) throw TtsException(TtsErrorKind.EMPTY_AUDIO)
        return bytes
    }

    private suspend fun getText(url: String, apiKey: String): String {
        val request = Request.Builder()
            .url(url)
            .header("Authorization", bearer(apiKey))
            .header("Accept", "application/json")
            .get()
            .build()
        return String(execute(request), Charsets.UTF_8)
    }

    // Keep cancellation attached until the entire response is consumed. A speech
    // server may send headers long before it has finished synthesizing the audio.
    private suspend fun execute(request: Request): ByteArray = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(mapIo(e))
            }

            override fun onResponse(call: Call, response: Response) {
                val result = try {
                    response.use { resp ->
                        if (!continuation.isActive) return
                        if (!resp.isSuccessful) throw mapHttpError(resp.code, resp.peekBody(8192).string())
                        val body = resp.body ?: return@use ByteArray(0)
                        val source = body.source()
                        // Bound both fixed-length and streaming responses.
                        val limit = if (request.method == "GET") 2L * 1024 * 1024 else 32L * 1024 * 1024
                        if (body.contentLength() > limit || source.request(limit + 1)) {
                            throw TtsException(TtsErrorKind.SERVER, "Response too large")
                        }
                        source.readByteArray()
                    }
                } catch (e: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(if (e is IOException) mapIo(e) else e)
                    return
                }
                if (continuation.isActive) continuation.resume(result)
            }
        })
    }

    private fun url(base: String, path: String): String {
        if (!validTtsEndpoint(base)) {
            throw TtsException(TtsErrorKind.NETWORK)
        }
        return (base + path).toHttpUrlOrNull()?.toString()
            ?: throw TtsException(TtsErrorKind.NETWORK, "服务器地址格式不正确")
    }

    private fun bearer(apiKey: String): String = "Bearer " + apiKey.trim().ifBlank { "local" }

    private fun mapHttpError(code: Int, body: String): TtsException {
        val detail = parseErrorDetail(body)
        val kind = when {
            code == 401 || code == 403 -> TtsErrorKind.AUTH
            code == 404 -> TtsErrorKind.NOT_FOUND
            code == 503 -> TtsErrorKind.LOADING
            code == 400 || code == 405 || code == 422 -> TtsErrorKind.BAD_REQUEST
            else -> TtsErrorKind.SERVER
        }
        return TtsException(kind, detail.ifBlank { "HTTP $code" }, code)
    }

    /** Pull `error.message` (fallback `detail` / `message` / raw text) from an error body. */
    internal fun parseErrorDetail(body: String): String {
        val text = body.trim()
        if (text.isEmpty()) return ""
        val element = runCatching { json.parseToJsonElement(text) }.getOrNull()
        if (element is JsonObject) {
            val error = element["error"]
            val errorMessage = when (error) {
                is JsonObject -> (error["message"] as? JsonPrimitive)?.contentOrNull
                is JsonPrimitive -> error.contentOrNull
                else -> null
            }
            val detail = when (val detailElement = element["detail"]) {
                is JsonPrimitive -> detailElement.contentOrNull
                null -> null
                else -> detailElement.toString()
            }
            val message = errorMessage
                ?: detail
                ?: (element["message"] as? JsonPrimitive)?.contentOrNull
            if (!message.isNullOrBlank()) return message.trim().take(500)
        }
        return text.take(500)
    }

    private fun mapIo(e: IOException): TtsException =
        if (e is SocketTimeoutException || e is InterruptedIOException) {
            TtsException(TtsErrorKind.TIMEOUT, e.message.orEmpty())
        } else {
            TtsException(TtsErrorKind.NETWORK, e.message.orEmpty())
        }

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}

/**
 * POST /v1/audio/speech body: the core three fields only — `input`, `voice`, and `emotion`
 * when (and only when) the engine supports emotion control ([emotion] null means omit, never
 * `null`-placeholder). VoxCPM2 instead gets its two engine knobs when set ([cfgValue] /
 * [inferenceTimesteps] null means omit and use the server defaults 2.0 / 10). Legacy hardcoded
 * fields (`model`, `response_format`, …) are gone: the server answers WAV regardless, and
 * VoxCPM2 knows no `model` id.
 */
internal fun speechPayload(
    input: String,
    voice: String,
    emotion: Double?,
    cfgValue: Double? = null,
    inferenceTimesteps: Int? = null,
): JsonObject = buildJsonObject {
    put("input", JsonPrimitive(input))
    put("voice", JsonPrimitive(voice))
    if (emotion != null) put("emotion", JsonPrimitive(emotion))
    if (cfgValue != null) put("cfg_value", JsonPrimitive(cfgValue))
    if (inferenceTimesteps != null) put("inference_timesteps", JsonPrimitive(inferenceTimesteps))
}