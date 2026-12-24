package app.tellev.core.memory

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.plugin.*
import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.provider.executeCancellable
import app.tellev.core.security.SecretStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal const val MEMORY_ACTOR = "tellev.memory"
private const val MAX_DIMENSION = 65_536

internal fun registerEmbeddingService(manager: PluginManager, memory: MemoryService) {
    manager.registerModule(
        Services.MEMORY_EMBED, UiStrings.get(S.plugins_service_memory_embed),
        setOf(CHAT_READ, LLM_INVOKE, NETWORK),
    ) { _, params ->
        val text = (params["input"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content
            ?: throw PluginException("INVALID_PARAMS", "input")
        val vector = memory.embedding.native(text) ?: throw PluginException("UNAVAILABLE", Services.MEMORY_EMBED)
        buildJsonObject { put("vector", JsonArray(vector.map(::JsonPrimitive))) }
    }
}

/** A vector is only comparable with one made by the same provider. Legacy vectors used the built-in index. */
internal class MemoryEmbedding(
    private val hub: PluginHub?,
    private val settings: MemorySettingsStore,
    private val secrets: SecretStore,
) {
    private val http by lazy { OkHttpClient() }
    private val service = Services.MEMORY_EMBED

    suspend fun target(config: MemorySettings): String? {
        if (!config.enabled || !config.vectorEnabled) return null
        val id = if (hub == null) moduleId(service) else hub.resolveProviderId(service, MEMORY_ACTOR) ?: return null
        if (id == moduleId(service) && config.vectorConfig(secrets) == null) return null
        return id
    }

    fun index(provider: String) = if (provider == moduleId(service)) "" else provider

    suspend fun vector(provider: String, sessionId: String, input: String): List<Float>? {
        if (input.isBlank()) return null
        return try {
            if (hub == null) return native(input)
            if (hub.resolveProviderId(service, MEMORY_ACTOR) != provider) return null
            val response = hub.call(
                MEMORY_ACTOR, service, buildJsonObject { put("input", input) }, sessionId,
                explicitProviderPluginId = provider,
            ) as? JsonObject
            decode(response?.get("vector"))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: PluginException) {
            // Vector ranking is optional. Never retry a different model behind the user's back.
            null
        }
    }

    private fun decode(raw: JsonElement?): List<Float>? {
        val values = raw as? JsonArray ?: return null
        if (values.size !in 1..MAX_DIMENSION) return null
        return values.map { item ->
            (item as? JsonPrimitive)?.takeUnless { it.isString }?.floatOrNull?.takeIf { it.isFinite() }
                ?: return null
        }
    }

    suspend fun native(input: String): List<Float>? = withContext(Dispatchers.IO) {
        val state = settings.read()
        if (!state.enabled || !state.vectorEnabled) return@withContext null
        val config = state.vectorConfig(secrets) ?: return@withContext null
        try {
            val base = config.baseUrl.trimEnd('/')
            val suffix = state.vectorPath.trim().ifBlank { "/v1/embeddings" }.let { if (it.startsWith('/')) it else "/$it" }
            val path = if (base.endsWith("/v1") && suffix.startsWith("/v1/")) base + suffix.removePrefix("/v1") else base + suffix
            val payload = buildJsonObject { put("model", config.model.orEmpty()); put("input", input) }
            val request = Request.Builder().url(path)
                .apply {
                    config.headers.forEach { (name, value) -> header(name, value) }
                    val name = config.options["authHeader"]?.jsonPrimitive?.contentOrNull ?: "Authorization"
                    val scheme = config.options["authScheme"]?.jsonPrimitive?.contentOrNull ?: "Bearer"
                    config.apiKey?.takeIf { it.isNotBlank() }?.let { header(name, "$scheme $it".trim()) }
                }
                .post(payload.toString().toRequestBody("application/json".toMediaType())).build()
            http.newCall(request).executeCancellable { response ->
                if (!response.isSuccessful) return@executeCancellable null
                val data = Json.parseToJsonElement(response.body?.string().orEmpty()).jsonObject["data"] as? JsonArray
                decode((data?.firstOrNull() as? JsonObject)?.get("embedding"))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }
}
