package app.tellev.core.plugin.capabilities

import app.tellev.core.plugin.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * The WebView stays offline. A plugin can make its own requests through the permissioned
 * bridge. This client never inherits provider headers, authentication, cookies or logs.
 */
internal class NetworkCapability(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS).build(),
) {
    fun register(hub: PluginHub) {
        hub.registerStreamingCapability(
            Services.HOST_NETWORK, { setOf(PluginPermission.NETWORK) },
            handler = { ctx, p -> exchange(ctx, p) { response ->
                val bytes = response.body?.byteStream()?.readBounded() ?: byteArrayOf()
                JsonObject(meta(response) + when (p.optionalString("format") ?: "text") {
                    "text" -> mapOf("text" to JsonPrimitive(bytes.decodeToString()))
                    "base64" -> mapOf("base64" to JsonPrimitive(Base64.getEncoder().encodeToString(bytes)))
                    else -> invalid("format")
                })
            } },
            stream = { ctx, p -> flow {
                exchange(ctx, p) { response ->
                    emit(PluginStreamChunk("meta", data = meta(response)))
                    val reader = response.body?.charStream()
                    if (reader != null) {
                        val block = CharArray(4096)
                        var units = 0
                        var carry = ""
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = reader.read(block)
                            if (read < 0) break
                            units += read
                            if (units > TRANSFER_LIMIT) throw PluginException("TOO_LARGE", "response")
                            val chunk = carry + String(block, 0, read)
                            carry = if (chunk.lastOrNull()?.isHighSurrogate() == true) chunk.takeLast(1) else ""
                            if (chunk.length > carry.length) emit(PluginStreamChunk("delta", text = chunk.dropLast(carry.length)))
                        }
                    }
                    emit(PluginStreamChunk("done", done = true))
                }
            } },
        )
    }

    private fun meta(response: Response) = buildJsonObject {
        put("status", response.code)
        put("ok", response.isSuccessful)
        put("mime", response.header("Content-Type").orEmpty())
    }

    internal fun buildRequest(p: JsonObject): Request {
        val url = p.string("url").toHttpUrlOrNull() ?: invalid("url")
        if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment != null) invalid("url")
        if (!url.isHttps && url.host !in setOf("localhost", "127.0.0.1", "::1", "10.0.2.2")) invalid("https")
        if (p.optionalString("format") !in setOf(null, "text", "base64")) invalid("format")
        val method = p.optionalString("method")?.uppercase() ?: "GET"
        if (method !in setOf("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE")) invalid("method")
        val builder = Request.Builder().url(url)
        if ("headers" in p) {
            val headers = p.obj("headers")
            if (headers.size > 64) invalid("headers")
            for (key in headers.keys) {
                val value = headers.string(key)
                if (key.lowercase() in blocked || key.length !in 1..128 || value.length > 16384) invalid("headers")
                builder.header(key, value)
            }
        }
        val mediaType = p.optionalString("mime")?.let { it.toMediaTypeOrNull() ?: invalid("mime") }
        val payload = when {
            "text" in p || "base64" in p -> p.fileBytes().toRequestBody(mediaType)
            method in setOf("POST", "PUT", "PATCH") -> byteArrayOf().toRequestBody(mediaType)
            else -> null
        }
        return builder.method(method, payload).build()
    }

    private suspend fun <T> exchange(ctx: PluginCallContext, p: JsonObject, consume: suspend (Response) -> T): T =
        coroutineScope {
            val call = client.newCall(buildRequest(p))
            call.timeout().timeout(ctx.timeoutMs.coerceIn(1, 300_000), TimeUnit.MILLISECONDS)
            // Cancellation must interrupt a blocking read as well as a connection attempt.
            val watch = launch(start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { call.cancel() }
            }
            try {
                ensureActive()
                call.execute().use { consume(it) }
            } catch (failure: java.io.IOException) {
                ensureActive()
                throw PluginException("NETWORK_ERROR", "host.network", failure)
            } finally { watch.cancel() }
        }

    private val blocked = setOf("connection", "host", "cookie", "content-length", "transfer-encoding",
        "proxy-authorization", "proxy-connection", "upgrade", "te", "trailer", "accept-encoding")
}
