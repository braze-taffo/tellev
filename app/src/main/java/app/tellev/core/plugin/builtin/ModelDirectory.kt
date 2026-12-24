package app.tellev.core.plugin.builtin

import app.tellev.core.plugin.*
import app.tellev.core.plugin.PluginPlatformConstants.Services.LLM_MODELS
import app.tellev.core.provider.ProviderAdapter
import app.tellev.core.provider.ProviderConfig
import app.tellev.core.provider.ProviderModel
import app.tellev.core.provider.ProviderRegistry
import app.tellev.core.provider.ProviderStatus
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Keep credentials and provider-specific diagnostics off the wire, including for unsaved settings. */
private class LocalLookup(
    val actor: String,
    val provider: String,
    val config: ProviderConfig,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<LocalLookup>
    var status: ProviderStatus? = null
    var models: List<ProviderModel>? = null
}

internal class ModelDirectory(
    private val hub: PluginHub?,
    private val actor: String,
    private val chain: List<String> = emptyList(),
    private val upstream: PluginCallContext? = null,
) {
    private val binding = hub?.binding(LLM_MODELS, actor)
    private suspend fun query(config: ProviderConfig, action: String): Pair<LocalLookup?, JsonObject> {
        val active = checkNotNull(hub)
        if (binding != active.binding(LLM_MODELS, actor)) throw PluginServiceNotFoundException(LLM_MODELS, actor)
        val native = "tellev.provider.${config.providerType}"
        val id = binding ?: native
        val local = if (id == native && active.nativeCheck(id)) LocalLookup(actor, id, config) else null
        suspend fun request() = active.call(
            callerPluginId = actor,
            serviceName = LLM_MODELS,
            params = buildJsonObject { put("action", action); put("providerType", config.providerType) },
            callerChain = chain, callChain = upstream?.callChain.orEmpty(), sessionId = upstream?.sessionId,
            explicitProviderPluginId = id, timeoutMs = 60_000L,
        ) as? JsonObject ?: invalid()
        val response = if (local != null) withContext(local) { request() } else request()
        return local to response
    }

    suspend fun status(registry: ProviderRegistry, config: ProviderConfig): ProviderStatus {
        if (hub == null) return registry.require(config.providerType).checkStatus(config)
        val (local, reply) = query(config, "test")
        local?.status?.let { return it }
        val available = (reply["available"] as? JsonPrimitive)?.booleanOrNull
            ?: if (reply["models"] is JsonArray) true else invalid()
        val message = (reply["message"] as? JsonPrimitive)?.contentOrNull.orEmpty().take(512)
        return ProviderStatus(available, message.ifBlank { binding.orEmpty() })
    }

    suspend fun models(registry: ProviderRegistry, config: ProviderConfig): List<ProviderModel> {
        if (hub == null) return registry.require(config.providerType).listModels(config)
        val (local, reply) = query(config, "list")
        local?.models?.let { return it }
        val rows = reply["models"] as? JsonArray ?: invalid()
        return rows.take(1024).map { row ->
            val value = (row as? JsonObject)?.get("id") ?: row
            val id = (value as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() && it.content.length <= 512 }
                ?.content ?: invalid()
            val label = ((row as? JsonObject)?.get("displayName") as? JsonPrimitive)?.contentOrNull
            ProviderModel(id, label?.take(512) ?: id)
        }
    }

    private fun invalid(): Nothing = throw PluginException("INVALID_RESULT", LLM_MODELS)
}

internal suspend fun modelDirectoryResult(
    adapter: ProviderAdapter,
    hub: PluginHub,
    ctx: PluginCallContext,
    p: JsonObject,
    stored: suspend () -> ProviderConfig?,
): JsonObject {
    hub.permissionStore.requireCallChainPermission(ctx.callerPluginId, ctx.callerChain, PluginPermission.NETWORK)
    val id = "tellev.provider.${adapter.id}"
    val local = currentCoroutineContext()[LocalLookup]?.takeIf {
        it.provider == id && it.actor == ctx.callerPluginId
    }
    val action = (p["action"] as? JsonPrimitive)?.content ?: "list"
    val config = local?.config ?: stored()
    if (action == "test") {
        val status = config?.let { adapter.checkStatus(it) }
        local?.status = status
        return buildJsonObject { put("available", status?.available == true) }
    }
    if (action != "list") throw PluginException("INVALID_PARAMS", LLM_MODELS)
    val models = if (config == null) emptyList() else adapter.listModels(config)
    local?.models = models
    val protected = (config?.headers.orEmpty().values + listOfNotNull(config?.apiKey)).filter { it.isNotBlank() }
    return buildJsonObject {
        put("models", buildJsonArray {
            for (m in models.take(1024)) {
                if (m.id.length !in 1..512 || protected.any { m.id.contains(it) || m.displayName.contains(it) }) continue
                add(buildJsonObject { put("id", m.id); put("displayName", m.displayName.take(512)) })
            }
        })
    }
}
