package app.tellev.core.plugin

import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.capabilities.requestImages
import app.tellev.core.plugin.capabilities.PhonePresentation
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

internal val textPermissions = setOf(CHAT_READ, CHAT_WRITE, CHARACTER_READ, PROMPT_MODIFY)

internal val extensionGrants = setOf(
    SETTINGS_MANAGE, STORAGE, SETTINGS_READ, SETTINGS_WRITE, COMPAT_INVOKE, CHAT_READ, CHAT_WRITE,
    CHARACTER_READ, CHARACTER_WRITE, PRESET_READ, PRESET_WRITE, PROMPT_MODIFY, WORLDBOOK_READ,
)

internal fun extensionPermissions(p: JsonObject): Set<PluginPermission> = buildSet {
    add(SETTINGS_MANAGE)
    add(STORAGE)
    val action = (p["action"] as? JsonPrimitive)?.contentOrNull
    when (action) {
        "list" -> Unit
        "settings.read" -> add(SETTINGS_READ)
        "settings.update" -> addAll(setOf(SETTINGS_READ, SETTINGS_WRITE, COMPAT_INVOKE, PROMPT_MODIFY))
        "load", "unload" -> addAll(setOf(COMPAT_INVOKE, CHAT_READ, CHAT_WRITE, CHARACTER_READ, PROMPT_MODIFY))
        "diagnostics.read", "logs.clear", "diagnostics.clear" ->
            addAll(setOf(COMPAT_INVOKE, CHAT_READ, CHARACTER_READ, PRESET_READ, WORLDBOOK_READ, PROMPT_MODIFY))
        "regex.list", "regex.toggle", "regex.import", "regex.delete" -> {
            val write = action != "regex.list"
            if (write) add(PROMPT_MODIFY)
            when ((p["scope"] as? JsonPrimitive)?.contentOrNull ?: "global") {
                "global" -> { add(SETTINGS_READ); if (write) add(SETTINGS_WRITE) }
                "character" -> { add(CHARACTER_READ); if (write) add(CHARACTER_WRITE) }
                "preset" -> { add(PRESET_READ); if (write) add(PRESET_WRITE) }
                else -> throw PluginException("INVALID_PARAMS", "scope")
            }
        }
        else -> throw PluginException("INVALID_PARAMS", "action")
    }
}

/** Sensitive operations have the same contract at both ends and at each delegated hop. */
internal fun domainPermissions(service: String, params: JsonObject): Set<PluginPermission> {
    val action = (params["action"] as? JsonPrimitive)?.contentOrNull
    return when (service) {
        Services.APP_STARTUP -> setOf(SETTINGS_READ)
        Services.APP_UPDATE_CHECK -> setOf(NETWORK)
        Services.PROMPT_BUILD, Services.LLM_GENERATE -> buildSet {
            if (params.requestImages().any { "handle" in it }) add(MEDIA)
            if (service == Services.PROMPT_BUILD) {
                if ("worldBooks" in params || "worldBookIds" in params) add(WORLDBOOK_READ)
                if ("presetData" in params || "presetId" in params) add(PRESET_READ)
                if ("characterData" in params || "supportingCharacters" in params) add(CHARACTER_READ)
                if ("macroMessages" in params) add(CHAT_READ)
                if ("globalRegexScripts" in params) add(SETTINGS_READ)
            }
        }
        Services.CHAT_TEXT -> buildSet {
            // A caller can request processing without itself being a prompt modifier.
            addAll(setOf(CHAT_READ, CHAT_WRITE, CHARACTER_READ))
            if ("worldEntries" in params) add(WORLDBOOK_READ)
            if ("presetData" in params) add(PRESET_READ)
            if ("globalRegexScripts" in params) add(SETTINGS_READ)
        }
        Services.VARIABLES_SET -> if (action == "add") setOf(CHAT_READ) else emptySet()
        Services.MEDIA_CONNECT -> setOf(MEDIA_MANAGE, PROVIDER_MANAGE)
        Services.MEMORY_EMBED -> setOf(CHAT_READ, LLM_INVOKE)
        Services.EXTENSIONS_MANAGE -> extensionPermissions(params)
        Services.APP_TABS, Services.CARD_LAYOUT -> setOf(UI_REGISTER)
        Services.CHAT_GESTURE -> setOf(UI_REGISTER, CHAT_READ)
        Services.CHAT_ENGINE -> when (action?.trim()?.lowercase()) {
            "selectpreset" -> setOf(PRESET_READ, PRESET_WRITE)
            "selectpersona" -> setOf(PERSONA_MANAGE)
            "replacetext" -> setOf(CHAT_READ, CHAT_WRITE)
            "send" -> buildSet {
                if (params["editMessageId"] != null) add(CHAT_READ)
                if ((params["attachments"] as? JsonArray)?.any { it is JsonObject && "handle" in it } == true) add(MEDIA)
            }
            else -> emptySet()
        }
        Services.SOCIAL_WECHAT_STATUS -> if (action == "reconcile") {
            setOf(WECHAT_READ, WECHAT_WRITE, CHAT_READ, STORAGE)
        } else emptySet()
        Services.AUDIO_TTS -> setOf(MEDIA)
        Services.WECHAT_STORY -> setOf(WECHAT_READ, CHAT_READ, PROMPT_MODIFY)
        Services.MEDIA_LIBRARY -> buildSet {
            add(MEDIA)
            add(CHAT_READ)
            if (params["source"] != JsonPrimitive("story")) add(WECHAT_READ)
            if (action == "delete") {
                add(CHAT_WRITE)
                if (WECHAT_READ in this) add(WECHAT_WRITE)
            }
        }
        Services.WECHAT_CLOCK -> buildSet {
            add(WECHAT_READ)
            add(CHAT_READ)
            if (action == "set") {
                add(WECHAT_WRITE)
                if (params["writeStory"] == JsonPrimitive(true)) add(CHAT_WRITE)
            }
            if (action == "infer") addAll(listOf(WECHAT_WRITE, CHARACTER_READ, WORLDBOOK_READ, LLM_INVOKE, NETWORK))
        }
        Services.WECHAT_AVATAR -> buildSet {
            add(WECHAT_READ)
            add(MEDIA)
            if (action != "ready") add(WECHAT_WRITE)
            if (action == "prompts") addAll(listOf(CHAT_READ, CHARACTER_READ, WORLDBOOK_READ, LLM_INVOKE, NETWORK))
        }
        Services.WECHAT_CALL, Services.WECHAT_WALLET, Services.WECHAT_PROXY,
        Services.WECHAT_RELATIONSHIP, Services.WECHAT_CHAT -> buildSet {
            add(WECHAT_READ)
            if (action == "preview" && service == Services.WECHAT_RELATIONSHIP) {
                addAll(listOf(CHAT_READ, CHARACTER_READ, WORLDBOOK_READ))
            } else if (action != "read") add(WECHAT_WRITE)
            if (service == Services.WECHAT_PROXY || action in setOf(
                    "initialize", "analyze", "batch", "reply", "regenerate", "contacts.generate", "moments.refresh",
                    "start", "accept", "generate", "interactions",
                )
            ) addAll(listOf(CHAT_READ, CHARACTER_READ, WORLDBOOK_READ, LLM_INVOKE, NETWORK))
            if (action in setOf("frame", "message.media", "moment.media")) add(MEDIA)
        }
        else -> emptySet()
    }
}

/** A live operation needs a current controller, e.g. accepting an incoming phone call. */
internal class LiveModules(private val hub: PluginHub) {
    private val ports = ConcurrentHashMap<String, ServiceRpcHandler>()

    private class PendingCall(
        val provider: String,
        val ctx: PluginCallContext,
        val command: JsonObject,
        val recheck: () -> Unit,
    )

    private val calls = ConcurrentHashMap<String, PendingCall>()

    /** Route an original, immutable request to a provider. A receipt cannot outlive the invocation. */
    suspend fun dispatch(
        provider: String, ctx: PluginCallContext, p: JsonObject, recheck: () -> Unit, handler: ServiceRpcHandler,
    ): JsonElement {
        if (ctx.serviceName == Services.CHAT_SEND) {
            val reply = handler(ctx, p)
            if (reply !is JsonObject || "forward" !in reply) return reply
            if (reply.keys != setOf("forward") || (reply["forward"] as? JsonPrimitive)?.isString != true ||
                (p["text"] as? JsonPrimitive)?.isString != true) throw PluginException("INVALID_RESPONSE", Services.CHAT_SEND)
            val pinned = ctx.sessionId ?: throw PluginException("NO_SESSION", Services.CHAT_SEND)
            recheck()
            return app.tellev.core.plugin.builtin.ChatEngineCommand.relaySend(
                hub, ctx, buildJsonObject { put("text", reply.getValue("forward")) }, pinned, provider,
            )
        }
        if (ctx.serviceName != Services.WECHAT_CALL) return handler(ctx, p)
        val requested = (p["sessionId"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
        if (requested != null && ctx.sessionId != null && requested != ctx.sessionId) {
            throw PluginException("STALE_SESSION", "sessionId")
        }
        val id = ctx.sessionId ?: requested ?: return handler(ctx, p)
        val token = java.util.UUID.randomUUID().toString()
        val live = ctx.copy(sessionId = id, callToken = token)
        val pending = PendingCall(provider, live, p, recheck)
        calls[token] = pending
        return try {
            handler(live, p)
        } finally {
            calls.remove(token, pending)
        }
    }

    /** The host executes the command already authorized by the user. The delegate cannot retarget it. */
    suspend fun applyCall(
        source: PluginCallContext, sessionId: String, token: String, autoReply: Boolean,
    ): JsonElement = withContext(Dispatchers.Main.immediate) {
        fun denied(): Nothing = throw PluginException("PERMISSION_DENIED", Services.WECHAT_CALL)
        val pending = calls[token] ?: denied()
        val ctx = pending.ctx
        if (source.callerPluginId != pending.provider || ctx.sessionId != sessionId ||
            source.sessionId?.let { it != sessionId } == true ||
            !source.callChain.contains(ctx.callChain.lastOrNull() ?: denied()) ||
            !source.callerChain.containsAll(ctx.callerChain)
        ) denied()
        pending.recheck()
        if (!calls.remove(token, pending)) denied()
        val command = if (autoReply) pending.command else JsonObject(pending.command + ("autoReply" to JsonPrimitive(false)))
        perform(ctx, command)
    }

    fun bind(service: String, handler: ServiceRpcHandler): PluginDisposable {
        ports[service] = handler
        return PluginDisposable { ports.remove(service, handler) }
    }

    suspend fun perform(ctx: PluginCallContext, params: JsonObject): JsonElement = withContext(Dispatchers.Main.immediate) {
        val handler = PhonePresentation.forRequest(ctx, params)?.live ?: ports[ctx.serviceName]
            ?: throw PluginException("UNAVAILABLE", ctx.serviceName)
        handler(ctx, params)
    }
}

// These native commands combine persisted phone state with delegated services. Retain
// the original page for routing, and the command provider for every later grant check.
internal val phoneCommandServices = setOf(
    Services.WECHAT_WALLET, Services.WECHAT_CHAT, Services.WECHAT_RELATIONSHIP,
    Services.WECHAT_PROXY, Services.WECHAT_CALL, Services.WECHAT_AVATAR, Services.WECHAT_CLOCK,
)

/** Separate native implementations are ordinary providers. Disabling a page never turns off its data services. */
internal fun PluginManager.registerModule(
    service: String,
    name: String,
    permissions: Set<PluginPermission>,
    optional: List<String> = emptyList(),
    listeners: Map<String, PluginEventHandler> = emptyMap(),
    handler: ServiceRpcHandler? = null,
) {
    val id = moduleId(service)
    val page = service in PluginHub.PAGE_SERVICES
    registerBuiltinNative(object : BuiltinNativePlugin {
        override val manifest = PluginManifest(
            id, name, "1.0.0", author = "Tellev Team", description = service, official = true,
            category = if (page) "ui" else "feature",
            provides = listOf(service), optional = optional,
            listens = listeners.keys.toList(),
            permissions = (permissions + SERVICE_CALL + STORAGE).toList(),
            lifecycle = PluginLifecyclePolicy.EAGER,
        )

        override suspend fun activate(hub: PluginHub) {
            for ((event, callback) in listeners) {
                hub.on(id, event) { value ->
                    if (hub.resolveProviderId(service) == id) callback(value)
                }
            }
            hub.provideService(id, service, name) { ctx, params ->
                when {
                    handler != null && service in phoneCommandServices ->
                        handler(ctx.copy(callerChain = (ctx.callerChain + id).distinct()), params)
                    handler != null -> handler(ctx, params)
                    page -> buildJsonObject { put("pluginId", id); put("mode", "compose") }
                    else -> hub.liveModules.perform(ctx, params)
                }
            }
        }
    })
}

internal const val MODULE_PREFIX = "tellev.module."
internal fun moduleId(service: String) = MODULE_PREFIX + service
