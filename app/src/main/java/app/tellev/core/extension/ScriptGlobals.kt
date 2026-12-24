package app.tellev.core.extension

import app.tellev.core.plugin.PluginCallContext
import app.tellev.core.plugin.PluginException
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginPlatformConstants.Services.VARIABLES_GET
import app.tellev.core.plugin.PluginPlatformConstants.Services.VARIABLES_SET
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.*
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Keep the caller chain on nested scripts, conditions and loop bodies. */
internal class ScriptGlobals(
    private val hub: PluginHub, private val actor: String, private val call: PluginCallContext,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ScriptGlobals>

    suspend fun request(service: String, params: JsonObject): JsonObject =
        hub.call(actor, service, params, call.sessionId, call.callChain, call.callerChain, call.timeoutMs)
            as? JsonObject ?: invalidVariables(service)
}

private fun invalidVariables(service: String): Nothing = throw PluginException("INVALID_RESULT", service)

/** Standalone script engines have a VariableStore and no app runtime. */
internal class CommandGlobals(private val store: VariableStore?) {
    private suspend fun request(
        service: String, action: String, key: String = "", value: String? = null,
    ): JsonObject {
        val params = buildJsonObject {
            put("action", action)
            if (action != "list") put("key", key)
            if (value != null) put("value", value)
        }
        val route = currentCoroutineContext()[ScriptGlobals]
        val result = if (route != null) route.request(service, params) else variableResult(store, service, params)
        if (service == VARIABLES_SET && result["ok"] != JsonPrimitive(true)) invalidVariables(service)
        return result
    }

    suspend fun get(key: String): String? {
        if (key.isBlank()) return null
        val reply = request(VARIABLES_GET, "get", key)
        if (reply["exists"] == JsonPrimitive(false) || reply["value"] == JsonNull) return null
        return (reply["value"] as? JsonPrimitive)?.contentOrNull ?: invalidVariables(VARIABLES_GET)
    }

    suspend fun keys(): List<String> {
        val result = request(VARIABLES_GET, "list")
        val keys = result["keys"] as? JsonArray ?: invalidVariables(VARIABLES_GET)
        return keys.map { (it as? JsonPrimitive)?.takeIf { v -> v.isString }?.content ?: invalidVariables(VARIABLES_GET) }
    }

    suspend fun set(key: String, value: String) { request(VARIABLES_SET, "set", key, value) }
    suspend fun delete(key: String) { request(VARIABLES_SET, "delete", key) }
    suspend fun add(key: String, amount: String): String =
        (request(VARIABLES_SET, "add", key, amount)["value"] as? JsonPrimitive)?.contentOrNull
            ?: invalidVariables(VARIABLES_SET)
}

/** Preserve the original key/value-only requests. An increment is one atomic store operation. */
internal fun variableResult(store: VariableStore?, service: String, p: JsonObject): JsonObject {
    fun invalid(): Nothing = throw PluginException("INVALID_PARAMS", service)
    val write = service == VARIABLES_SET
    fun field(name: String): String? {
        val field = p[name] ?: return null
        return (field as? JsonPrimitive)?.takeIf { it.isString }?.content ?: invalid()
    }
    val action = field("action") ?: if (write) "set" else "get"
    val key = field("key").orEmpty()
    if (write && key.isBlank()) invalid()
    val value = if (write && action != "delete") field("value") ?: invalid() else ""
    return buildJsonObject {
        if (write) {
            when (action) {
                "set" -> store?.setGlobal(key, value)
                "delete" -> store?.deleteGlobal(key)
                "add" -> put("value", store?.addGlobal(key, value) ?: "0")
                else -> invalid()
            }
            put("ok", true)
        } else when (action) {
            "list" -> put("keys", JsonArray(store?.listGlobal().orEmpty().map(::JsonPrimitive)))
            "get" -> {
                val current = store?.getGlobal(key)
                put("key", key); put("exists", current != null); put("value", current.orEmpty())
            }
            else -> invalid()
        }
    }
}
