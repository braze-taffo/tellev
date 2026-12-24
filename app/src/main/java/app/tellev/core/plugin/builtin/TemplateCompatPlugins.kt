package app.tellev.core.plugin.builtin

import android.os.Looper
import app.tellev.core.model.ChatMessage
import app.tellev.core.plugin.BuiltinNativePlugin
import app.tellev.core.plugin.PluginException
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginManager
import app.tellev.core.plugin.PluginManifest
import app.tellev.core.plugin.PluginPermission
import app.tellev.core.plugin.PluginPermissionStore
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.PluginServiceNotFoundException
import app.tellev.core.prompt.PromptTemplateJsBridge
import app.tellev.core.prompt.TavernInitVariables
import app.tellev.core.prompt.WebViewTemplateEvaluator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Template rendering and card-owned MVU calls have separate lifetimes and service routes. */
class TemplateCompatPlugins(
    private val nativeEvaluator: PromptTemplateJsBridge,
    private val hubProvider: () -> PluginHub?,
) : PromptTemplateJsBridge {
    fun register(manager: PluginManager) {
        manager.registerBuiltinNative(object : BuiltinNativePlugin {
            override val manifest = manifestFor(Services.COMPAT_EJS, "EJS", "Evaluate prompt templates and resolve injected outlets")
            override suspend fun activate(hub: PluginHub) {
                hub.provideService(manifest.id, Services.COMPAT_EJS, manifest.description) { ctx, params ->
                    // The evaluator holds a shared injection registry. Only the prompt pipeline owns it.
                    if (ctx.callerPluginId != HOST) throw PluginException("INVALID_CONTEXT", Services.COMPAT_EJS)
                    withContext(Dispatchers.IO) {
                        when (params.text("action")) {
                            "evaluate" -> nativeEvaluator.evaluate(params.getValue("request").jsonObject)
                            "deactivate" -> {
                                nativeEvaluator.deactivateInjectedPrompts()
                                buildJsonObject { put("ok", true) }
                            }
                            "outlet" -> {
                                val content = nativeEvaluator.replaceOutletPlaceholders(params.text("content"))
                                buildJsonObject { put("content", content) }
                            }
                            else -> throw PluginException("INVALID_PARAMS", "action")
                        }
                    }
                }
            }

            override suspend fun deactivate(hub: PluginHub) {
                (nativeEvaluator as? WebViewTemplateEvaluator)?.release()
            }
        })
        manager.registerBuiltinNative(object : BuiltinNativePlugin {
            override val manifest = manifestFor(Services.COMPAT_MVU, "MVU", "Parse card message variables in the owning runtime")
            override suspend fun activate(hub: PluginHub) {
                hub.provideService(manifest.id, Services.COMPAT_MVU, manifest.description) { ctx, params ->
                    if (params.text("action") == "initialize") return@provideService withContext(Dispatchers.Default) {
                        buildJsonObject { put("variables", TavernInitVariables.fromSource(params.text("source")) ?: JsonNull) }
                    }
                    val invocation = currentCoroutineContext()[MvuInvocation]
                    if (ctx.callerPluginId != HOST || invocation == null) throw PluginException("INVALID_CONTEXT", Services.COMPAT_MVU)
                    invocation.evaluate()
                }
            }
        })
    }

    fun ejsEnabled(): Boolean = hubProvider()?.let { selected(it, Services.COMPAT_EJS) != null } == true

    // The prompt processor is synchronous and runs on its worker dispatcher. Never wait for a
    // JS result on Android's main thread (WebView and QuickJS both need that looper).
    private fun render(params: JsonObject): JsonObject {
        if (nativeEvaluator is WebViewTemplateEvaluator) check(Looper.myLooper() != Looper.getMainLooper())
        val hub = requireNotNull(hubProvider())
        return runBlocking { invoke(hub, Services.COMPAT_EJS, params, null).jsonObject }
    }

    override fun evaluate(request: JsonObject): JsonObject {
        val result = render(buildJsonObject {
            put("action", "evaluate")
            put("request", request)
        })
        result.text("content")
        return result
    }

    override fun deactivateInjectedPrompts() {
        render(buildJsonObject { put("action", "deactivate") })
    }

    override fun replaceOutletPlaceholders(content: String): String =
        render(buildJsonObject {
            put("action", "outlet")
            put("content", content)
        }).text("content")

    companion object {
        private const val HOST = PluginPermissionStore.HOST_SYSTEM_CALLER
        private val permissions = listOf(
            PluginPermission.CHAT_READ, PluginPermission.CHAT_WRITE,
            PluginPermission.CHARACTER_READ, PluginPermission.PROMPT_MODIFY,
        )

        private fun manifestFor(service: String, name: String, description: String) = PluginManifest(
            id = "tellev.$service", name = name, version = "1.0.0", author = "Tellev Team",
            category = "compat", official = true, description = description,
            provides = listOf(service), permissions = permissions,
        )

        private fun selected(hub: PluginHub, service: String): String? {
            val id = hub.resolveProviderId(service, HOST) ?: return null
            return id.takeIf { permissions.all { p -> hub.permissionStore.isGranted(id, p) } }
        }

        fun mvuEnabled(hub: PluginHub) = selected(hub, Services.COMPAT_MVU) != null
        fun shouldUseNativeMvu(hub: PluginHub) = selected(hub, Services.COMPAT_MVU) == "tellev.compat.mvu"
        fun shouldUseNativeEjs(hub: PluginHub) = selected(hub, Services.COMPAT_EJS) == "tellev.compat.ejs"

        private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            ?: throw PluginException("INVALID_PARAMS", key)

        private suspend fun invoke(
            hub: PluginHub,
            service: String,
            params: JsonObject,
            sessionId: String?,
            target: String = selected(hub, service) ?: throw PluginServiceNotFoundException(service, HOST),
        ): JsonElement {
            val result = hub.call(HOST, service, params, sessionId, explicitProviderPluginId = target)
            if (selected(hub, service) != target) throw PluginServiceNotFoundException(service, HOST)
            return result
        }

        // Native WebView capabilities are scoped to one validated request. No runtime identifiers
        // or executable source cross the JS plugin bridge, and a plugin cannot forge this context.
        private class MvuInvocation(val evaluate: suspend () -> JsonElement) : AbstractCoroutineContextElement(Key) {
            companion object Key : CoroutineContext.Key<MvuInvocation>
        }

        internal suspend fun initializeVariables(hub: PluginHub?, sessionId: String, source: String): JsonObject? {
            if (hub == null) return TavernInitVariables.fromSource(source)
            val params = buildJsonObject {
                put("action", "initialize")
                put("source", source)
            }
            return invoke(hub, Services.COMPAT_MVU, params, sessionId).jsonObject["variables"] as? JsonObject
        }

        internal suspend fun mvuRequest(
            hub: PluginHub?, sessionId: String?, operation: String, payload: JsonObject,
            native: suspend () -> JsonElement,
        ): JsonElement {
            val method = if (operation == "mvuReady") "ready" else payload.text("method")
            if (method !in setOf("ready", "parseMessage", "parseMessages")) throw PluginException("INVALID_PARAMS", "method")
            if (hub == null) return native()
            val params = buildJsonObject {
                put("action", method)
                put("args", payload["args"] as? JsonArray ?: JsonArray(emptyList()))
            }
            return withContext(MvuInvocation(native)) { invoke(hub, Services.COMPAT_MVU, params, sessionId) }
        }

        /** A replacement may update only the current reply's variable snapshot, never other swipes. */
        internal suspend fun updateReply(hub: PluginHub?, sessionId: String, messages: List<ChatMessage>, id: String): List<ChatMessage> {
            if (hub == null) return messages
            val target = selected(hub, Services.COMPAT_MVU) ?: return messages
            // Pinned MVU handles native changes through its normal MESSAGE_RECEIVED event.
            if (target == "tellev.compat.mvu") return messages
            val index = messages.indexOfFirst { it.id == id }
            if (index < 0) return messages
            val message = messages[index]
            if (message.swipeIndex !in 0 until message.swipes.size.coerceAtLeast(1)) return messages
            val previous = messages.subList(0, index).asReversed().firstNotNullOfOrNull {
                it.variables.getOrNull(it.swipeIndex) as? JsonObject
            }
            val params = buildJsonObject {
                put("action", "updateReply")
                put("messageId", id)
                put("swipeIndex", message.swipeIndex)
                put("content", message.content)
                put("variables", message.variables.getOrNull(message.swipeIndex) ?: previous ?: JsonObject(emptyMap()))
            }
            val result = invoke(hub, Services.COMPAT_MVU, params, sessionId, target).jsonObject
            val updated = result["variables"] as? JsonObject ?: return messages
            val values = message.variables.toMutableList()
            while (values.size <= message.swipeIndex) values.add(JsonNull)
            values[message.swipeIndex] = updated
            return messages.toMutableList().apply { set(index, message.copy(variables = values)) }
        }
    }
}
