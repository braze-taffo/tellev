package app.tellev.core.plugin.builtin

import app.tellev.core.extension.ExtensionEvent
import app.tellev.core.extension.ExtensionHandle
import app.tellev.core.extension.ExtensionHost
import app.tellev.core.extension.ExtensionManifest
import app.tellev.core.extension.ScriptGlobals
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.extension.ScriptLoadFailed
import app.tellev.core.extension.SlashCommandInput
import app.tellev.core.extension.SlashCommandResult
import app.tellev.core.extension.StEventCatalog
import app.tellev.core.extension.WebViewJsExtensionHost
import app.tellev.core.plugin.BuiltinNativePlugin
import app.tellev.core.plugin.PluginException
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginManager
import app.tellev.core.plugin.PluginManifest
import app.tellev.core.plugin.PluginPermission
import app.tellev.core.plugin.PluginPermissionStore.Companion.HOST_SYSTEM_CALLER
import app.tellev.core.plugin.PluginPlatformConstants.Services.COMPAT_ST
import app.tellev.core.plugin.PluginPlatformConstants.Services.COMPAT_TAVERN_HELPER
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap

/** A loaded ST extension and a card/preset script have independent owners. Only host code
 * can pass source to a runtime. Neither capability tokens nor permission prompts cross RPC. */
class StCompatPlugins(
    internal val raw: ExtensionHost,
    private val hub: PluginHub,
    scope: CoroutineScope,
) : ExtensionHost by raw {
    // A broken user script must not trip the provider's circuit breaker. Preserve the
    // original exception type for the chat adapter without exposing it to JS providers.
    private class RejectedScript(val failure: ScriptLoadFailed) :
        PluginException("SCRIPT_LOAD_FAILED", failure.message.orEmpty(), failure)

    private data class Script(val manifest: ExtensionManifest, val source: String) {
        val owner = java.util.UUID.randomUUID().toString()
        val service get() = if (manifest.characterScript) COMPAT_TAVERN_HELPER else COMPAT_ST
    }

    private data class Route(val service: String, val provider: String, val mvu: Boolean, val ejs: Boolean) {
        val native get() = provider == "tellev.$service"
    }

    private val scripts = ConcurrentHashMap<String, Script>()
    private val running = ConcurrentHashMap<String, Route>()
    private val lifecycle = Mutex()
    @Volatile private var opening: Pair<Route, Job>? = null
    private val webHost = raw as? WebViewJsExtensionHost
    private val services = listOf(COMPAT_ST, COMPAT_TAVERN_HELPER)

    init {
        webHost?.apply {
            allowRuntime = { id -> running[id]?.let { it.native && it == route(it.service) } == true }
            allowNativeMvu = { TemplateCompatPlugins.shouldUseNativeMvu(hub) }
            allowNativeEjs = { TemplateCompatPlugins.shouldUseNativeEjs(hub) }
            routeScript = this@StCompatPlugins::executeStScript
        }
        scope.launch {
            combine(hub.servicesSnapshot, hub.profileStore.state, hub.permissionStore.state) { _, _, _ ->
                services.map(::route)
            }.distinctUntilChanged().collectLatest { targets ->
                // Revoke an in-flight 90s card bootstrap promptly, before waiting for its lifecycle lock.
                opening?.let { (target, job) -> if (target !in targets) job.cancel() }
                lifecycle.withLock {
                    // Reload only affected scripts. Re-read the target after waiting for a concurrent load.
                    for ((id, script) in scripts.entries.toList()) {
                        if (running[id] == route(script.service)) continue
                        try {
                            retire(id, explicit = false)
                            start(script, restoring = true)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            raw.reportHostEvent(ExtensionEvent("extension_load_failed", id, buildJsonObject {
                                put("message", error.message ?: script.service)
                            }))
                        }
                    }
                }
            }
        }
    }

    private fun route(service: String): Route? {
        val provider = hub.resolveProviderId(service) ?: return null
        val native = provider == "tellev.$service"
        return Route(service, provider,
            native && TemplateCompatPlugins.shouldUseNativeMvu(hub),
            native && TemplateCompatPlugins.shouldUseNativeEjs(hub))
    }

    fun register(manager: PluginManager) {
        for (service in services) {
            manager.registerBuiltinNative(object : BuiltinNativePlugin {
                override val manifest = PluginManifest(
                    id = "tellev.$service",
                    name = if (service == COMPAT_ST) "SillyTavern" else "TavernHelper",
                    version = "1.0.0",
                    official = true,
                    category = "compat",
                    provides = listOf(service),
                    optional = if (service == COMPAT_ST) listOf(Services.VARIABLES_GET, Services.VARIABLES_SET) else emptyList(),
                    permissions = listOf(PluginPermission.CHAT_READ, PluginPermission.CHAT_WRITE,
                        PluginPermission.PROMPT_MODIFY, PluginPermission.CHARACTER_READ, PluginPermission.STORAGE,
                        PluginPermission.SERVICE_CALL),
                )

                override suspend fun activate(hub: PluginHub) {
                    hub.provideService(manifest.id, service, manifest.name) { ctx, params ->
                        check(ctx.callerPluginId == HOST_SYSTEM_CALLER ||
                            (service == COMPAT_ST && params["action"]?.jsonPrimitive?.content == "script"))
                        when (params["action"]?.jsonPrimitive?.content) {
                            "load" -> {
                                val id = params.getValue("extensionId").jsonPrimitive.content
                                val script = scripts[id]?.takeIf { it.service == service }
                                    ?: throw PluginException("NO_SCRIPT", service)
                                val handle = try {
                                    raw.load(script.manifest, script.source)
                                } catch (failure: ScriptLoadFailed) {
                                    throw RejectedScript(failure)
                                }
                                Json.encodeToJsonElement(handle.copy(capabilityToken = ""))
                            }
                            "script" -> {
                                check(service == COMPAT_ST)
                                withContext(ScriptGlobals(hub, manifest.id, ctx)) {
                                    Json.encodeToJsonElement(raw.executeStScript(params.getValue("script").jsonPrimitive.content))
                                }
                            }
                            "slash" -> {
                                check(service == COMPAT_ST)
                                Json.encodeToJsonElement(raw.executeSlashCommand(Json.decodeFromJsonElement(params.getValue("input"))))
                            }
                            else -> throw PluginException("INVALID_PARAMS", service)
                        }
                    }
                }
            })
        }
    }

    private suspend fun call(target: Route, params: JsonObject): JsonElement {
        check(route(target.service) == target)
        return hub.call(HOST_SYSTEM_CALLER, target.service, params,
            timeoutMs = if (params["action"]?.jsonPrimitive?.content == "load") 100_000 else 30_000,
            explicitProviderPluginId = target.provider)
    }

    override suspend fun load(manifest: ExtensionManifest, scriptSource: String) = lifecycle.withLock {
        val script = Script(manifest, scriptSource)
        val id = manifest.id
        if (scripts.containsKey(id)) retire(id, explicit = false)
        scripts[id] = script
        try {
            start(script, restoring = false)
        } catch (failure: Throwable) {
            scripts.remove(id, script)
            throw failure
        }
    }

    private suspend fun start(script: Script, restoring: Boolean): ExtensionHandle {
        val manifest = script.manifest
        val id = manifest.id
        val inactive = ExtensionHandle(id, manifest.effectiveName, false, manifest.version)
        val target = route(script.service) ?: return inactive
        running[id] = target
        var accepted = false
        try {
            val params = buildJsonObject {
                put("action", "load")
                put("extensionId", id)
                if (!target.native) {
                    put("manifest", Json.encodeToJsonElement(manifest))
                    put("source", script.source)
                }
            }
            val result = supervisorScope {
                val job = async(start = CoroutineStart.LAZY) { call(target, params).jsonObject }
                opening = target to job
                try {
                    if (target != route(script.service)) job.cancel()
                    job.await()
                } catch (rejected: RejectedScript) {
                    throw rejected.failure
                } catch (cancelled: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    null
                } finally {
                    opening = null
                }
            }
            if (result == null || target != route(script.service)) return inactive
            val handle = if (target.native) {
                Json.decodeFromJsonElement<ExtensionHandle>(result).copy(capabilityToken = raw.capabilityToken(id).orEmpty())
            } else {
                if (result["loaded"]?.jsonPrimitive?.booleanOrNull != true) throw PluginException("LOAD_FAILED", target.service)
                raw.reportHostEvent(ExtensionEvent("extension_loaded", id))
                inactive.copy(loaded = true)
            }
            if (restoring && manifest.characterScript && handle.loaded) {
                for (name in listOf(StEventCatalog.APP_INITIALIZED, StEventCatalog.APP_READY)) {
                    val event = ExtensionEvent(name, payload = buildJsonObject { put("args", JsonArray(emptyList())) })
                    when {
                        !target.native -> forward(target, event, mutable = false)
                        webHost != null -> webHost.emitToRuntime(id, event)
                        else -> raw.emit(event)
                    }
                }
            }
            accepted = handle.loaded
            return handle
        } finally {
            if (!accepted) withContext(NonCancellable) { retire(id, explicit = false) }
        }
    }

    // The desired script outlives its WebView token during deactivation. A delayed VM cleanup
    // must release that exact registration and never remove the next session's script.
    internal fun owner(id: String): String? = scripts[id]?.owner

    internal suspend fun release(id: String, owner: String) = lifecycle.withLock {
        if (scripts[id]?.owner == owner) {
            scripts.remove(id)
            retire(id, explicit = true)
        }
    }

    override suspend fun unload(extensionId: String) = lifecycle.withLock {
        scripts.remove(extensionId)
        retire(extensionId, explicit = true)
    }

    private suspend fun retire(id: String, explicit: Boolean) {
        val old = running.remove(id)
        if (old != null && !old.native) {
            // A rebind may notify the still-authorized old provider to drop the script, never
            // transfer the source to it again. A disabled or revoked provider receives no call.
            if (hub.listProviders(old.service).any { it.pluginId == old.provider && it.eligible }) {
                try {
                    hub.call(HOST_SYSTEM_CALLER, old.service,
                        buildJsonObject { put("action", "unload"); put("extensionId", id) },
                        timeoutMs = 3_000L, explicitProviderPluginId = old.provider)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    raw.reportHostEvent(ExtensionEvent("extension_load_failed", id,
                        buildJsonObject { put("message", failure.message ?: old.service) }))
                }
            }
            if (!explicit) raw.reportHostEvent(ExtensionEvent("extension_unloaded", id))
        }
        if (old?.native == true || explicit) {
            if (webHost != null) webHost.retireRuntime(id, clearGrants = explicit) else raw.unload(id)
        }
    }

    override fun capabilityToken(extensionId: String): String? {
        val target = running[extensionId] ?: return null
        return if (target.native && target == route(target.service)) raw.capabilityToken(extensionId) else null
    }

    private suspend fun forward(target: Route, event: ExtensionEvent, mutable: Boolean): JsonObject {
        val result = call(target, buildJsonObject {
            put("action", if (mutable) "mutableEvent" else "event")
            put("event", Json.encodeToJsonElement(event))
        })
        if (!mutable) return event.payload
        val payload = (result as? JsonObject)?.get("payload") as? JsonObject ?: return event.payload
        if (event.payload["args"] is JsonArray && payload["args"] !is JsonArray) return event.payload
        return payload
    }

    private suspend fun dispatch(event: ExtensionEvent, mutable: Boolean): JsonObject {
        // The WebView host fans out to all authorized native runtimes; dispatch to it only once.
        val active = running.values.toSet().filter { it == route(it.service) }
        var payload = when {
            active.none { it.native } -> { raw.reportHostEvent(event); event.payload }
            mutable -> raw.emitMutable(event)
            else -> { raw.emit(event); event.payload }
        }
        for (target in active) {
            if (target.native || target != route(target.service)) continue
            try {
                payload = forward(target, event.copy(payload = payload), mutable)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                raw.reportHostEvent(ExtensionEvent("extension_event_failed", payload = buildJsonObject {
                    put("message", failure.message ?: target.service)
                }))
            }
        }
        return payload
    }

    override suspend fun emit(event: ExtensionEvent) { dispatch(event, mutable = false) }

    override suspend fun emitMutable(event: ExtensionEvent): JsonObject = dispatch(event, mutable = true)

    override suspend fun executeStScript(script: String): SlashCommandResult {
        val target = route(COMPAT_ST) ?: return SlashCommandResult(false)
        return Json.decodeFromJsonElement(call(target, buildJsonObject {
            put("action", "script")
            put("script", script)
        }))
    }

    override suspend fun executeSlashCommand(input: SlashCommandInput): SlashCommandResult {
        val target = route(COMPAT_ST) ?: return SlashCommandResult(false)
        return Json.decodeFromJsonElement(call(target, buildJsonObject {
            put("action", "slash")
            put("input", Json.encodeToJsonElement(input))
        }))
    }

    companion object {
        fun shouldUseNativeSt(hub: PluginHub) = hub.resolveProviderId(COMPAT_ST) == "tellev.compat.st"
        fun shouldUseNativeHelper(hub: PluginHub) =
            hub.resolveProviderId(COMPAT_TAVERN_HELPER) == "tellev.compat.tavern-helper"
    }
}
