package app.tellev.core.tts

import app.tellev.core.plugin.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.capabilities.*
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

/** Capture the binding before queueing. A delayed job must never be sent to a newly selected model. */
internal class SpeechRoute private constructor(
    private val hub: PluginHub,
    private val caller: PluginCallContext,
    val id: String,
    private val profile: String,
    val native: Boolean,
) {
    val cacheId get() = if (native) "" else "$profile/$id"

    fun current(): Boolean {
        if (hub.profileStore.activeProfile().id != profile ||
            hub.resolveProviderId(Services.AUDIO_TTS, caller.callerPluginId) != id
        ) return false
        return (caller.callerChain + caller.callerPluginId).all {
            hub.isPluginEnabled(it) && hub.permissionStore.isGranted(it, PluginPermission.SERVICE_CALL) &&
                hub.permissionStore.isGranted(it, PluginPermission.MEDIA) &&
                (!native || hub.permissionStore.isGranted(it, PluginPermission.NETWORK))
        }
    }

    suspend fun voices(): List<String> {
        val result = request(buildJsonObject { put("action", "voices") })
        val voices = result["voices"] as? JsonArray ?: invalidSpeech()
        if (voices.size > 4096) invalidSpeech()
        return voices.map {
            (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content?.trim()
                ?.takeIf { name -> name.length in 1..256 && name.none(Char::isISOControl) } ?: invalidSpeech()
        }.distinct()
    }

    suspend fun synthesize(voice: String, text: String, emotion: Double?, cfg: Double?, steps: Int?): ByteArray {
        val result = request(buildJsonObject {
            put("action", "synthesize"); put("voice", voice); put("text", text)
            emotion?.let { put("emotion", it) }
            cfg?.let { put("cfgValue", it) }
            steps?.let { put("inferenceTimesteps", it) }
        })
        return try {
            val bytes = if ("handle" in result) {
                // Returning an owned handle authorizes the host to consume this WAV, not any other resource.
                val (desc, path) = hub.resourceRegistry.resolveForRead(id, result.string("handle"))
                if (desc.ownerPluginId != id || desc.sizeBytes !in 1..TRANSFER_LIMIT.toLong() ||
                    desc.mimeType !in setOf("audio/wav", "audio/x-wav")
                ) invalidSpeech()
                Files.newInputStream(path).use { it.readBounded() }
            } else {
                if ("base64" !in result) invalidSpeech()
                result.fileBytes()
            }
            if (!current()) throw TtsException(TtsErrorKind.NOT_CONNECTED)
            WavConcat.checkChunk(bytes)
            bytes
        } catch (e: TtsException) {
            throw e
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            invalidSpeech()
        }
    }

    private suspend fun request(p: JsonObject): JsonObject {
        if (!current()) throw TtsException(TtsErrorKind.NOT_CONNECTED)
        try {
            val value = hub.call(
                caller.callerPluginId, Services.AUDIO_TTS, p, caller.sessionId,
                caller.callChain, caller.callerChain, timeoutMs = 150_000, explicitProviderPluginId = id,
            )
            if (!current()) throw TtsException(TtsErrorKind.NOT_CONNECTED)
            return value as? JsonObject ?: invalidSpeech()
        } catch (_: PluginException) {
            throw TtsException(TtsErrorKind.SERVER)
        }
    }

    private fun invalidSpeech(): Nothing = throw TtsException(TtsErrorKind.BAD_REQUEST)

    companion object {
        fun select(hub: PluginHub, caller: PluginCallContext?): SpeechRoute {
            val ctx = caller ?: throw TtsException(TtsErrorKind.NOT_CONNECTED)
            val provider = hub.resolveProviderId(Services.AUDIO_TTS, ctx.callerPluginId)
                ?: throw TtsException(TtsErrorKind.NOT_CONNECTED)
            val native = try {
                hub.useNative(ctx.callerPluginId, Services.AUDIO_TTS, buildJsonObject { put("action", "synthesize") }, ctx.callerChain)
            } catch (_: PluginException) {
                throw TtsException(TtsErrorKind.NOT_CONNECTED)
            }
            return SpeechRoute(hub, ctx, provider, hub.profileStore.activeProfile().id, native)
                .takeIf { it.current() } ?: throw TtsException(TtsErrorKind.NOT_CONNECTED)
        }
    }
}
