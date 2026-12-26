package app.tellev.core.plugin

import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

@Serializable
internal data class MarketPlugin(
    val id: String,
    val name: String,
    val version: String,
    val owner: String,
    val description: String,
    val permissions: List<String>,
    val minHostVersion: String,
    val sha256: String,
    val size: Int,
    val coverSha256: String? = null,
) {
    val coverUrl: String?
        get() {
            val digest = coverSha256?.takeIf(DIGEST::matches) ?: return null
            if (!validMarketId(id)) return null
            return PluginMarket.WEB + "api/cover/$id/$digest"
        }

    internal fun matchesCover(bytes: ByteArray): Boolean =
        coverUrl != null && bytes.size in 1..MAX_COVER_BYTES && bytes.sha256Hex() == coverSha256

    // The host compares core versions only. Market updates must also order prereleases.
    fun isNewerThan(installed: String): Boolean {
        val core = PluginManifestValidator.compareSemver(version, installed)
        if (core != 0) return core > 0
        val old = installed.substringAfter('-', "")
        val next = version.substringAfter('-', "")
        if (old.isEmpty() || next.isEmpty()) return old.isNotEmpty()
        val left = next.split('.')
        val right = old.split('.')
        for ((a, b) in left.zip(right)) {
            val x = a.takeIf { it.all(Char::isDigit) }?.toBigIntegerOrNull()
            val y = b.takeIf { it.all(Char::isDigit) }?.toBigIntegerOrNull()
            val cmp = when {
                x != null && y != null -> x.compareTo(y)
                x != null -> -1
                y != null -> 1
                else -> a.compareTo(b)
            }
            if (cmp != 0) return cmp > 0
        }
        return left.size > right.size
    }

    internal fun matches(manifest: PluginManifest) =
        !manifest.official && id == manifest.id && name == manifest.name && version == manifest.version &&
            minHostVersion == manifest.minHostVersion && description == manifest.description.trim() &&
            permissions == manifest.permissions.map { it.wireName }

    internal fun verify(bytes: ByteArray) {
        require(size in 1..MAX_PACKAGE_BYTES && bytes.size == size)
        require(bytes.sha256Hex() == sha256)
    }
}

@Serializable
internal data class MarketPage(val items: List<MarketPlugin>, val more: Boolean)

private const val MAX_PACKAGE_BYTES = 8 * 1024 * 1024
private const val MAX_COVER_BYTES = 384 * 1024
private val DIGEST = Regex("[a-f0-9]{64}")
private val MARKET_ID = Regex("[a-z0-9][a-z0-9._-]{1,63}")
private fun validMarketId(id: String) = MARKET_ID.matches(id) && !id.startsWith("tellev.")
private fun ByteArray.sha256Hex() =
    MessageDigest.getInstance("SHA-256").digest(this).joinToString("") { "%02x".format(it) }

internal object PluginMarket {
    const val WEB = "https://tellev.tellev.click/plugins/"
    private val json = Json { ignoreUnknownKeys = true }
    private val http by lazy {
        OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .connectTimeout(16, TimeUnit.SECONDS).readTimeout(22, TimeUnit.SECONDS)
            .callTimeout(45, TimeUnit.SECONDS).build()
    }

    suspend fun list(query: String, page: Int): MarketPage = withContext(Dispatchers.IO) {
        val url = (WEB + "api/plugins").toHttpUrl().newBuilder()
            .addQueryParameter("q", query).addQueryParameter("page", page.toString()).build()
        val request = Request.Builder().url(url).build()
        val raw = try {
            get(request, 512 * 1024)
        } catch (e: IOException) {
            if (e is InvalidResponse || e is javax.net.ssl.SSLException) throw e
            delay(650)
            get(request, 512 * 1024)
        }
        json.decodeFromString<MarketPage>(raw.decodeToString()).also { result ->
            require(result.items.size <= 24)
            result.items.forEach {
                require(it.size in 1..MAX_PACKAGE_BYTES && it.sha256.matches(DIGEST))
                require(validMarketId(it.id))
                require(it.owner.matches(Regex("[a-z][a-z0-9_-]{2,23}")))
            }
        }
    }

    suspend fun download(item: MarketPlugin): ByteArray {
        require(item.sha256.matches(DIGEST) && item.size in 1..MAX_PACKAGE_BYTES)
        return get(Request.Builder().url(WEB + "api/download/" + item.sha256).build(), item.size)
    }

    suspend fun cover(item: MarketPlugin): ByteArray? = withContext(Dispatchers.IO) {
        val url = item.coverUrl ?: return@withContext null
        val bytes = get(Request.Builder().url(url).build(), MAX_COVER_BYTES)
        bytes.takeIf(item::matchesCover)
    }

    private class InvalidResponse(reason: String) : IOException(reason)

    private suspend fun get(request: Request, limit: Int): ByteArray = suspendCancellableCoroutine { cont ->
        val call = http.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
            override fun onResponse(call: Call, response: Response) {
                try {
                    val bytes = response.use {
                        if (it.code != 200) throw InvalidResponse("HTTP " + it.code)
                        val body = it.body ?: throw InvalidResponse("Empty response")
                        val source = body.source()
                        if (body.contentLength() > limit || source.request(limit.toLong() + 1)) {
                            throw InvalidResponse("Response too large")
                        }
                        source.readByteArray()
                    }
                    cont.resume(bytes)
                } catch (e: IOException) {
                    cont.resumeWithException(e)
                }
            }
        })
    }
}
