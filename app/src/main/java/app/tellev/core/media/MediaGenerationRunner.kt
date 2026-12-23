package app.tellev.core.media

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.MessageRole
import app.tellev.core.model.TellevError
import app.tellev.core.prompt.PromptBuildResult
import app.tellev.core.prompt.PromptDiagnostics
import app.tellev.core.prompt.PromptMessage
import app.tellev.core.provider.GenerateChunk
import app.tellev.core.provider.GenerateRequest
import app.tellev.core.provider.ProviderCatalog
import app.tellev.core.provider.ProviderConfig
import app.tellev.core.provider.ProviderConfigPersistence
import app.tellev.core.provider.ProviderRegistry
import app.tellev.core.security.SecretStore
import app.tellev.core.storage.DurableFileOps
import app.tellev.core.storage.StDataStore
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Base64
import java.util.UUID

/**
 * One-shot ComfyUI generation engine shared by every media entry point: chat auto-generation,
 * the chat manual button pipeline and the settings「测试生成」tab. Mirrors the plugin's
 * `generateViaComfyInner`: pickPromptStyle (cursor persisted, 发出即消耗) → style prefix/suffix →
 * beauty-pack expansion → upscale injection → adapter call → file written under `user/images/`.
 * Character-tag injection stays with the callers (the test tab deliberately skips it, and the
 * queue applies it at scan time).
 *
 * @param posterExtractor first-frame poster hook for video outputs; injectable so JVM unit
 *   tests can run the engine without android.graphics.
 */
class MediaGenerationRunner(
    private val dataStore: StDataStore,
    private val providerRegistry: ProviderRegistry,
    private val secretStore: SecretStore,
    private val settingsStore: MediaGenSettingsStore,
    private val posterExtractor: PosterExtractor = PosterExtractor.NONE,
) {
    /** Extracts a poster JPEG next to [videoFile]; returns the bare file name, or null. */
    fun interface PosterExtractor {
        fun extract(videoFile: java.io.File, targetDir: java.io.File): String?

        companion object {
            val NONE = PosterExtractor { _, _ -> null }
        }
    }

    data class Output(
        val finalPrompt: String,
        val prefixName: String?,
        val mediaType: String,
        /** Actual container extension persisted ("mp4" for videos, "png" otherwise). */
        val format: String,
        /** Path relative to the data root, e.g. `user/images/mag-....png`. */
        val relativePath: String,
        val posterPath: String?,
    )

    /**
     * Run one generation against the active preset. Throws [IllegalStateException] with a
     * localized message on configuration/generation failure and [TimeoutCancellationException]-
     * derived failures are translated into the same; callers only handle success vs message.
     *
     * [forceRandomSeed] overrides a preset's fixed seed for this one generation (floor
     * regeneration: a fixed seed would reproduce nearly the same image, plugin semantics).
     *
     * [consumeStyle] = false applies the style the cursor currently stands on without advancing
     * it (the contact-avatar batch: a wall of avatars must not eat the chat images' style cycle).
     */
    suspend fun generate(
        modifiedPrompt: String,
        mediaType: String,
        forceRandomSeed: Boolean = false,
        consumeStyle: Boolean = true,
    ): Output {
        val settings = settingsStore.load()
        val preset = settings.activePreset()
            ?: error(UiStrings.get(S.mediagen_error_no_preset))

        val stylePick = MediaPromptPipeline.pickPromptStyle(preset)
        if (consumeStyle && stylePick.updatedPreset != preset) {
            settingsStore.save(replacePreset(settings, stylePick.updatedPreset))
        }
        val finalPrompt = MediaPromptPipeline.buildFinalPrompt(
            modifiedPrompt,
            stylePick.style,
            settings.effectiveBeautyPack(),
        )
        // Style-level negative is the sole negative source; blank keeps the workflow's own value.
        val negative = stylePick.style.negative

        val workflowJson = if (preset.upscaleModel.isNotBlank()) {
            ComfyWorkflowSurgery.injectUpscale(preset.workflowJson, preset.upscaleModel)
        } else {
            preset.workflowJson
        }
        val comfySettings = if (forceRandomSeed && !preset.forceRandomSeed) {
            preset.copy(forceRandomSeed = true).toComfyUiSettings(negative, workflowJson)
        } else {
            preset.toComfyUiSettings(negative, workflowJson)
        }
        var config: ProviderConfig = ProviderConfigPersistence.loadProviderConfig(secretStore, ProviderCatalog.COMFYUI)
        val baseUrl = settings.comfyUrl.trim().ifBlank { config.baseUrl }
        if (baseUrl.isBlank()) error(UiStrings.get(S.mediagen_error_no_comfy_url))
        config = config.copy(
            baseUrl = baseUrl,
            model = preset.model.ifBlank { config.model },
            headers = config.headers + comfyAuthHeaders(preset.comfyAuth),
        )

        val request = GenerateRequest(
            prompt = PromptBuildResult(
                messages = listOf(PromptMessage(role = MessageRole.User, content = finalPrompt)),
                stop = emptyList(),
                maxTokens = null,
                providerType = ProviderCatalog.COMFYUI,
                diagnostics = PromptDiagnostics(activatedWorldEntryIds = emptyList()),
            ),
            preset = GenerationPreset(id = "media", name = "Media generation", providerType = ProviderCatalog.COMFYUI),
            stream = false,
            metadata = buildJsonObject {
                put("negative_prompt", negative)
                put("comfy_settings", Json.encodeToJsonElement(app.tellev.core.provider.ComfyUiSettings.serializer(), comfySettings))
            },
        )

        val adapter = providerRegistry.require(ProviderCatalog.COMFYUI)
        val timeoutSec = settings.genTimeoutSec(mediaType)
        var base64: String? = null
        var finishReason: String? = null
        var failure: TellevError? = null
        try {
            withTimeout(timeoutSec * 1000L) {
                adapter.streamGenerate(config, request).collect { chunk ->
                    when (chunk) {
                        is GenerateChunk.Delta -> Unit
                        is GenerateChunk.Completed -> {
                            base64 = chunk.text
                            finishReason = chunk.finishReason
                        }
                        is GenerateChunk.Failed -> failure = chunk.error
                    }
                }
            }
        } catch (e: TimeoutCancellationException) {
            error(UiStrings.get(S.mediagen_error_timeout, timeoutSec))
        }

        failure?.let { error(it.message ?: "generation failed") }
        val encoded = base64
        if (encoded.isNullOrBlank()) error(UiStrings.get(S.mediagen_error_no_data))

        val isVideo = finishReason == "video_generated"
        val format = if (isVideo) "mp4" else "png"
        val fileName = "mag-${System.currentTimeMillis()}-${UUID.randomUUID().toString().substring(0, 6)}.$format"
        val bytes = withContext(kotlinx.coroutines.Dispatchers.IO) { Base64.getDecoder().decode(encoded) }
        currentCoroutineContext().ensureActive()
        val writtenName = withContext(kotlinx.coroutines.Dispatchers.IO) {
            val dir = dataStore.layout.userImages.toFile().apply { mkdirs() }
            DurableFileOps.write(java.io.File(dir, fileName).toPath(), bytes)
            if (isVideo) {
                posterExtractor.extract(java.io.File(dir, fileName), dir)
            } else {
                null
            }
        }

        return Output(
            finalPrompt = finalPrompt,
            prefixName = stylePick.style.name.ifBlank { null },
            mediaType = mediaType,
            format = format,
            relativePath = "user/images/$fileName",
            posterPath = writtenName?.let { "user/images/$it" },
        )
    }

    /** `user:password` → HTTP basic auth header (ST `getBasicAuthHeader` semantics). */
    private fun comfyAuthHeaders(auth: String): Map<String, String> {
        val trimmed = auth.trim()
        if (trimmed.isEmpty()) return emptyMap()
        return if (trimmed.contains(':')) {
            val encoded = Base64.getEncoder().encodeToString(trimmed.toByteArray(Charsets.UTF_8))
            mapOf("Authorization" to "Basic $encoded")
        } else {
            mapOf("Authorization" to "Bearer $trimmed")
        }
    }

    private fun replacePreset(settings: MediaGenSettings, updated: MediaGenPreset): MediaGenSettings =
        settings.copy(presets = settings.presets.map { if (it.name == updated.name) updated else it })
}
