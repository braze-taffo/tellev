package app.tellev.core.plugin.capabilities

import app.tellev.TellevGraph
import app.tellev.core.plugin.*
import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.plugin.PluginPlatformConstants.Events
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.tts.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

internal fun audioPermissions(p: JsonObject) = when (p.string("action")) {
    "recognize" -> setOf(MICROPHONE, UI_REGISTER)
    "voices", "synthesize", "prefetch" -> setOf(MEDIA)
    "connect" -> setOf(MEDIA, SETTINGS_MANAGE)
    "settings.read" -> setOf(MEDIA, SETTINGS_MANAGE, SETTINGS_READ, PROVIDER_MANAGE)
    "settings.update" -> buildSet {
        addAll(listOf(MEDIA, SETTINGS_MANAGE, SETTINGS_READ, SETTINGS_WRITE, PROVIDER_MANAGE))
        val fields = p.obj("patch")
        if ("endpoint" in fields) addAll(listOf(NETWORK, SECRETS_MANAGE))
    }
    "cache.clear" -> setOf(MEDIA, MEDIA_MANAGE)
    "state", "cached" -> setOf(MEDIA)
    "play", "stop" -> setOf(MEDIA, UI_REGISTER)
    else -> invalid("action")
}

internal fun registerAudioCapabilities(graph: TellevGraph, scope: CoroutineScope) {
    val hub = graph.pluginHub
    graph.pluginManager.registerModule(Services.AUDIO_TTS, "IndexTTS · VoxCPM2", setOf(NETWORK, MEDIA)) { ctx, p ->
        if (p.string("action") !in setOf("voices", "synthesize")) invalid("action")
        graph.speech(ctx, p)
    }
    hub.windows.speech = { ctx, p -> graph.speech(ctx, p) }
    scope.launch {
        graph.ttsPlayer.state.collect { state ->
            hub.postHostEvent(Events.AUDIO_TTS_CHANGED, buildJsonObject { put("phase", state.phase.name.lowercase()) })
        }
    }
}

private suspend fun TellevGraph.speech(ctx: PluginCallContext, p: JsonObject): JsonObject {
    val action = p.string("action")
    val actor = ctx.callerPluginId
    val runtime = ttsRuntime
    val player = ttsPlayer
    val hub = pluginHub
    fun foreground() {
        if (!hub.windows.foreground(ctx)) throw PluginException("FOREGROUND_REQUIRED", action)
    }
    if (action in setOf("play", "stop")) foreground()
    if (action in setOf("synthesize", "voices", "connect", "prefetch", "play")) {
        val choice = hub.resolveProviderId(Services.AUDIO_TTS, actor) ?: throw PluginServiceNotFoundException(Services.AUDIO_TTS, actor)
        if (hub.nativeCheck(choice)) hub.permissionStore.requireCallChainPermission(actor, ctx.callerChain, NETWORK)
    }
    if (runtime.persistence.value == TtsPersistence.LOADING) throw PluginException("NOT_READY", "audio")
    try {
        if (action == "settings.read" || action == "settings.update") return runtime.preferences(p)
        return buildJsonObject {
            when (action) {
                "state" -> {
                    put("enabled", runtime.settings.value.enabled)
                    put("phase", player.state.value.phase.name.lowercase())
                    put("provider", hub.resolveProviderId(Services.AUDIO_TTS, actor))
                }
                "connect", "voices" -> {
                    val voices = if (action == "voices") runtime.listVoices(ctx) else when (val result = runtime.connect(ctx)) {
                        is TtsConnectResult.Success -> result.voices
                        is TtsConnectResult.Failure -> throw result.error
                    }
                    put("voices", JsonArray(voices.map(::JsonPrimitive)))
                }
                "cache.clear" -> {
                    withContext(Dispatchers.IO) { ttsCache.clearAll() }
                    put("ok", true)
                }
                "stop" -> {
                    withContext(Dispatchers.Main.immediate) {
                        foreground()
                        if (player.state.value.key?.startsWith("plugin/$actor/") != true) throw PluginException("NOT_OWNER", "audio")
                        player.stop()
                    }
                    put("ok", true)
                }
                "synthesize", "cached", "prefetch", "play" -> {
                    val voice = p.string("voice").takeIf { it.length in 1..256 } ?: invalid("voice")
                    val text = p.string("text").takeIf { it.length in 1..16_000 } ?: invalid("text")
                    val cfg = p.optionalDecimal("cfgValue", TTS_MIN_CFG..TTS_MAX_CFG)
                    val steps = if ("inferenceTimesteps" in p) p.number("inferenceTimesteps", 0)
                        .takeIf { it in TTS_MIN_TIMESTEPS..TTS_MAX_TIMESTEPS } ?: invalid("inferenceTimesteps") else null
                    val emotion = p.optionalDecimal("emotion", 0.0..1.0)
                    val key = "plugin/$actor/${versionOf(p)}"
                    if (action == "cached") {
                        put("cached", runtime.isCached(voice, text, null, cfg, steps, emotion, ctx))
                        return@buildJsonObject
                    }
                    val file = runtime.synthesizeInteractive(key, voice, text, null, cfg, steps, emotion, ctx)
                    currentCoroutineContext().ensureActive()
                    when (action) {
                        "play" -> withContext(Dispatchers.Main.immediate) {
                            foreground()
                            player.play(key, { file }) {
                                hub.postHostEvent(Events.AUDIO_TTS_CHANGED, buildJsonObject { put("phase", "failed") })
                            }
                            put("accepted", true)
                        }
                        "prefetch" -> put("cached", true)
                        else -> {
                            val desc = hub.resourceRegistry.registerExistingFile(actor, file.toPath(), "audio/wav")
                            put("handle", desc.handle)
                            put("mime", desc.mimeType)
                            put("size", desc.sizeBytes)
                        }
                    }
                }
                else -> invalid("action")
            }
        }
    } catch (e: TtsException) {
        throw PluginException("TTS_${e.kind.name}", action)
    }
}

private fun JsonObject.optionalDecimal(key: String, range: ClosedFloatingPointRange<Double>): Double? {
    if (key !in this) return null
    return (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull
        ?.takeIf { it in range } ?: invalid(key)
}

/** No API key, key hash, or mutable "connected" flag crosses the settings boundary. */
internal suspend fun TtsRuntime.preferences(p: JsonObject): JsonObject {
    if (persistence.value in setOf(TtsPersistence.LOADING, TtsPersistence.READ_ERROR)) {
        throw PluginException("NOT_READY", "audio")
    }
    fun visible(value: TtsSettings) = buildJsonObject {
        put("enabled", value.enabled)
        put("provider", value.provider)
        put("emotion", value.emotion)
        put("cfgValue", value.cfgValue)
        put("inferenceTimesteps", value.inferenceTimesteps)
        put("previewText", value.previewText)
        put("favoriteVoices", JsonArray(value.favoriteVoices.map(::JsonPrimitive)))
        val conn = value.conn()
        if (validTtsEndpoint(conn.baseUrl)) put("endpoint", conn.baseUrl)
        put("previewVoice", conn.previewVoice)
        put("connected", value.isConnected())
        put("voices", JsonArray(conn.voices.map(::JsonPrimitive)))
    }
    val value = if (p.string("action") == "settings.read") settings.value else edit { current ->
        p.checkRevision(versionOf(visible(current)))
        val fields = p.obj("patch").checkedInput().only(
            "enabled", "provider", "emotion", "cfgValue", "inferenceTimesteps", "previewText",
            "favoriteVoices", "previewVoice", "endpoint",
        )
        val favorites = if ("favoriteVoices" in fields) {
            val rows = fields["favoriteVoices"] as? JsonArray ?: invalid("favoriteVoices")
            if (rows.size > 4096) invalid("favoriteVoices")
            rows.map { row ->
                (row as? JsonPrimitive)?.takeIf { it.isString && it.content.length in 1..256 && it.content.none(Char::isISOControl) }
                    ?.content ?: invalid("favoriteVoices")
            }.distinct()
        } else current.favoriteVoices
        val provider = fields.optionalString("provider") ?: current.provider
        if (provider != normalizeTtsProvider(provider)) invalid("provider")
        val endpoint = fields.optionalString("endpoint")?.trim()
        if (endpoint != null && !validTtsEndpoint(endpoint)) invalid("endpoint")
        val text = fields.optionalString("previewText") ?: current.previewText
        if (text.length > 16_000) invalid("previewText")
        val voice = fields.optionalString("previewVoice")
        if (voice != null && (voice.length > 256 || voice.any(Char::isISOControl))) invalid("previewVoice")
        current.copy(
            enabled = if ("enabled" in fields) fields.flag("enabled") else current.enabled,
            provider = provider,
            emotion = fields.optionalDecimal("emotion", 0.0..1.0) ?: current.emotion,
            cfgValue = fields.optionalDecimal("cfgValue", TTS_MIN_CFG..TTS_MAX_CFG) ?: current.cfgValue,
            inferenceTimesteps = fields.number("inferenceTimesteps", current.inferenceTimesteps)
                .takeIf { it in TTS_MIN_TIMESTEPS..TTS_MAX_TIMESTEPS } ?: invalid("inferenceTimesteps"),
            favoriteVoices = favorites, previewText = text,
        ).withConn { it.copy(baseUrl = endpoint ?: it.baseUrl, previewVoice = voice ?: it.previewVoice) }
    }
    val data = visible(value)
    return buildJsonObject { put("data", data); put("revision", versionOf(data)) }
}
