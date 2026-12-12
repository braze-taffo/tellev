package app.tellev.core.media

import app.tellev.core.provider.ProviderCatalog
import app.tellev.core.provider.ProviderConfigPersistence
import app.tellev.core.security.SecretStore

/**
 * One-time migration for the merged ComfyUI settings surface: the legacy single-workflow image
 * config (`provider-comfyui-settings` secret + `provider-comfyui-baseurl/model`) becomes the
 * default media preset, so users who configured the old 生图模型（ComfyUI）block keep their
 * workflow and parameters after the settings pages are unified.
 *
 * Idempotent: skips silently when the legacy workflow is blank or media presets already exist.
 */
suspend fun migrateLegacyComfyImageConfig(secretStore: SecretStore, settingsStore: MediaGenSettingsStore) {
    val legacy = ProviderConfigPersistence.loadComfySettings(secretStore)
    if (legacy.workflowJson.isBlank()) return
    val media = settingsStore.loadForEdit()
    if (media.presets.isNotEmpty()) return
    val preset = MediaGenPreset(
        name = "ComfyUI",
        workflowJson = legacy.workflowJson,
        // Style-level negative is the only negative source; keep the legacy value as one entry.
        styles = listOf(PromptStyleEntry(negative = legacy.negativePrompt)),
        model = secretStore.readSecret("provider-${ProviderCatalog.COMFYUI}-model").orEmpty(),
        sampler = legacy.sampler,
        scheduler = legacy.scheduler,
        width = legacy.width,
        height = legacy.height,
        steps = legacy.steps,
        scale = legacy.cfgScale,
        seed = legacy.seed,
        denoise = legacy.denoise,
    )
    settingsStore.save(
        media.copy(
            comfyUrl = secretStore.readSecret("provider-${ProviderCatalog.COMFYUI}-baseurl").orEmpty(),
            presets = listOf(preset),
            activePresetName = preset.name,
        ),
    )
}
