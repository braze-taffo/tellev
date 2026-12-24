package app.tellev.core.plugin.capabilities

import app.tellev.core.media.MEDIA_TYPE_IMAGE
import app.tellev.core.media.MEDIA_TYPE_VIDEO
import app.tellev.core.media.MediaGenerationRunner
import app.tellev.core.plugin.PluginCallContext
import app.tellev.core.plugin.PluginException
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginPermission
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.PluginServiceNotFoundException
import app.tellev.core.storage.DurableFileOps
import app.tellev.core.storage.StDirectoryLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.nio.file.Files
import java.util.UUID

/** Resolve the same media services for chat, phone, and their replacement plugins.
 * A queued prompt belongs to the provider selected when the job was enqueued.
 */
internal class RoutedMediaGenerator(
    private val hub: PluginHub?,
    private val caller: String,
    private val layout: StDirectoryLayout,
    private val native: MediaGenerationRunner? = null,
    private val upstream: PluginCallContext? = null,
    private val poster: MediaGenerationRunner.PosterExtractor = MediaGenerationRunner.PosterExtractor.NONE,
) {
    data class Route(val service: String, val provider: String, val profile: String) {
        val builtIn get() = provider == NATIVE_ID
    }

    fun selection(mediaType: String = MEDIA_TYPE_IMAGE): Route? {
        if (mediaType != MEDIA_TYPE_IMAGE && mediaType != MEDIA_TYPE_VIDEO) return null
        if (hub == null) return Route(Services.IMAGE_GENERATE, NATIVE_ID, "")
        val grants = hub.permissionStore
        if (!grants.isGranted(caller, PluginPermission.SERVICE_CALL) || !grants.isGranted(caller, PluginPermission.MEDIA)) return null
        val profile = hub.profileStore.activeProfile()
        if (caller !in profile.enabledPlugins) return null
        val consumer = profile.consumerConnections[caller].orEmpty()
        // An explicit route for this consumer wins over a global one. The general
        // media service handles video and can also replace the image fallback.
        fun select(routes: Map<String, String>): String? = when {
            mediaType == MEDIA_TYPE_IMAGE && Services.IMAGE_GENERATE in routes &&
                routes[Services.IMAGE_GENERATE] != NATIVE_ID -> Services.IMAGE_GENERATE
            Services.MEDIA_GENERATE in routes -> Services.MEDIA_GENERATE
            Services.IMAGE_GENERATE in routes -> Services.IMAGE_GENERATE
            else -> null
        }
        val service = select(consumer) ?: select(profile.globalConnections) ?: when {
            mediaType == MEDIA_TYPE_VIDEO && hub.hasService(Services.MEDIA_GENERATE) -> Services.MEDIA_GENERATE
            hub.hasService(Services.IMAGE_GENERATE) -> Services.IMAGE_GENERATE
            else -> Services.MEDIA_GENERATE
        }
        val provider = hub.resolveProviderId(service, caller) ?: return null
        if (!grants.isGranted(provider, PluginPermission.MEDIA)) return null
        if (provider == NATIVE_ID && (!grants.isGranted(provider, PluginPermission.NETWORK) ||
                !grants.isGranted(provider, PluginPermission.STORAGE))) return null
        return Route(service, provider, profile.id)
    }

    fun ready(mediaType: String, nativeReady: Boolean): Boolean =
        selection(mediaType)?.let { !it.builtIn || nativeReady } == true

    /** Also protects the native manual-image path, which has separate engine-specific inputs. */
    suspend fun <T> whileSelected(route: Route?, mediaType: String, block: suspend () -> T): T {
        fun unavailable(): Nothing = throw PluginServiceNotFoundException(route?.service ?: Services.MEDIA_GENERATE, caller)
        if (route == null || selection(mediaType) != route) unavailable()
        if (hub == null) return block()
        hub.permissionStore.requireCallChainPermission(caller, upstream?.callerChain.orEmpty(), PluginPermission.MEDIA)
        if (route.builtIn) hub.requireNativeRoute(caller, route.service, route.provider, upstream?.callerChain.orEmpty())
        return supervisorScope {
            val task = async(start = CoroutineStart.LAZY) { block() }
            val watch = launch(start = CoroutineStart.UNDISPATCHED) {
                combine(hub.servicesSnapshot, hub.profileStore.state, hub.permissionStore.state) { _, _, _ ->
                    selection(mediaType)
                }.first { it != route }
                task.cancel()
            }
            try {
                val result = task.await()
                if (selection(mediaType) != route) unavailable()
                result
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                if (selection(mediaType) != route) unavailable()
                throw e
            } finally {
                watch.cancel()
            }
        }
    }

    suspend fun generate(
        sessionId: String,
        modifiedPrompt: String,
        mediaType: String,
        forceRandomSeed: Boolean = false,
        consumeStyle: Boolean = true,
        negativePrompt: String = "",
        route: Route? = selection(mediaType),
    ): MediaGenerationRunner.Output {
        val selected = route ?: throw PluginServiceNotFoundException(Services.MEDIA_GENERATE, caller)
        return whileSelected(selected, mediaType) {
            if (selected.builtIn) {
                return@whileSelected checkNotNull(native).generate(modifiedPrompt, mediaType, forceRandomSeed, consumeStyle)
            }
            val service = checkNotNull(hub)
            val params = buildJsonObject {
                put("prompt", modifiedPrompt)
                put("mediaType", mediaType)
                put("forceRandomSeed", forceRandomSeed)
                put("consumeStyle", consumeStyle)
                if (negativePrompt.isNotBlank()) put("negativePrompt", negativePrompt)
            }
            val result = service.call(
                caller, selected.service, params, sessionId, upstream?.callChain.orEmpty(),
                upstream?.callerChain.orEmpty(), upstream?.timeoutMs ?: 300_000L, selected.provider,
            ) as? JsonObject ?: badOutput()
            val handle = (result["resourceHandle"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: badOutput()
            // Resource access is verified both for the reader and the provider. A path,
            // MIME label, or a handle to another plugin's private resource is insufficient.
            withContext(Dispatchers.IO) {
                val (descriptor, input) = service.resourceRegistry.resolveForRead(caller, handle)
                if (descriptor.ownerPluginId != selected.provider || descriptor.sizeBytes !in 1..MAX_BYTES ||
                    Files.size(input) != descriptor.sizeBytes) badOutput()
                val bytes = Files.readAllBytes(input)
                val format = checkedFormat(bytes, descriptor.mimeType, mediaType)
                currentCoroutineContext().ensureActive()
                if (selection(mediaType) != selected) throw PluginServiceNotFoundException(selected.service, caller)
                val name = "mag-${UUID.randomUUID()}.$format"
                val path = layout.userImages.resolve(name)
                DurableFileOps.write(path, bytes)
                val preview = if (mediaType == MEDIA_TYPE_VIDEO) poster.extract(path.toFile(), layout.userImages.toFile()) else null
                MediaGenerationRunner.Output(
                    modifiedPrompt, null, mediaType, format, "user/images/$name", preview?.let { "user/images/$it" },
                )
            }
        }
    }

    companion object {
        const val CHAT_CALLER = "tellev.chat-ui"
        private const val NATIVE_ID = "tellev.media"
        private const val MAX_BYTES = 32L * 1024 * 1024

        private fun badOutput(): Nothing = throw PluginException("INVALID_MEDIA", "resourceHandle")

        internal fun checkedFormat(bytes: ByteArray, mime: String, mediaType: String): String {
            fun has(offset: Int, text: String) =
                bytes.size >= offset + text.length && String(bytes, offset, text.length, Charsets.ISO_8859_1) == text
            if (mediaType == MEDIA_TYPE_VIDEO) {
                if (mime == "video/mp4" && has(4, "ftyp")) return "mp4"
                badOutput()
            }
            if (mediaType != MEDIA_TYPE_IMAGE) badOutput()
            return when {
                mime == "image/png" && has(0, "\u0089PNG\r\n\u001a\n") -> "png"
                mime == "image/jpeg" && has(0, "\u00ff\u00d8\u00ff") -> "jpg"
                mime == "image/webp" && has(0, "RIFF") && has(8, "WEBP") -> "webp"
                else -> badOutput()
            }
        }
    }
}
