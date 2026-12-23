package app.tellev.core.media

import app.tellev.core.extension.ExtensionSettingsStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * Typed persistence for [MediaGenSettings] on top of [ExtensionSettingsStore], stored under
 * `extensions/media-auto-generation/settings.json` (same journaled writer as extensions).
 */
class MediaGenSettingsStore(private val settingsStore: ExtensionSettingsStore) {

    suspend fun load(): MediaGenSettings = runCatching {
        val root = settingsStore.getSettings(EXTENSION_ID)
        val element = root[SETTINGS_KEY] ?: return@runCatching MediaGenSettings()
        val obj = element.jsonObject
        if (obj.keys.any { it in LEGACY_GLOBAL_KEYS }) {
            // 配置档升级前所有字段都是全局的：检测到旧全局键时一次性压进每个档
            //（配置档 = 基础/连接/风格完整一套）；返回迁移结果，下一次 save 自然固化。
            settingsJson.decodeFromJsonElement(MediaGenSettingsV1.serializer(), obj).toSettings()
        } else {
            settingsJson.decodeFromJsonElement(MediaGenSettings.serializer(), obj)
        }
    }.getOrDefault(MediaGenSettings())

    suspend fun save(settings: MediaGenSettings) {
        val root = settingsStore.getSettings(EXTENSION_ID)
        val merged = JsonObject(root.toMutableMap().apply {
            put(SETTINGS_KEY, settingsJson.encodeToJsonElement(MediaGenSettings.serializer(), settings))
        })
        settingsStore.saveSettings(EXTENSION_ID, merged)
    }

    companion object {
        const val EXTENSION_ID = "media-auto-generation"
        const val SETTINGS_KEY = "settings"

        /** Pre-配置档 settings.json 里全局字段的键名集合（命中任意一个即触发迁移）。 */
        val LEGACY_GLOBAL_KEYS = setOf(
            "enabled", "tagRegex", "declareTags", "cooldownMs", "fetchTimeoutSec",
            "imageGenTimeoutSec", "comfyUrl", "comfyListCache", "characterTags", "beautyPack",
            "mediaType", "videoRegex", "videoGenTimeoutSec", "videoDefaultSound",
            "beautyPacks", "activeBeautyPack",
        )

        private val settingsJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}

/**
 * Pre-配置档 storage shape: every field was global (app-wide) instead of per preset. Kept only
 * for the one-time load migration in [MediaGenSettingsStore.load]; [presets] / [activePresetName]
 * decode as today, the rest are the old global values.
 */
@Serializable
data class MediaGenSettingsV1(
    val enabled: Boolean = true,
    val tagRegex: String = DEFAULT_MEDIA_TAG_REGEX,
    val declareTags: String = DEFAULT_MEDIA_DECLARE_TAGS,
    val cooldownMs: Long = DEFAULT_MEDIA_COOLDOWN_MS,
    val fetchTimeoutSec: Int = DEFAULT_MEDIA_FETCH_TIMEOUT_SEC,
    val imageGenTimeoutSec: Int = DEFAULT_MEDIA_IMAGE_TIMEOUT_SEC,
    val comfyUrl: String = "",
    val comfyListCache: ComfyListCache? = null,
    val presets: List<MediaGenPreset> = emptyList(),
    val activePresetName: String = "",
    val characterTags: Map<String, String> = emptyMap(),
    val beautyPack: Map<String, String> = emptyMap(),
    val mediaType: String = MEDIA_TYPE_IMAGE,
    val videoRegex: String = DEFAULT_MEDIA_VIDEO_TAG_REGEX,
    val videoGenTimeoutSec: Int = DEFAULT_MEDIA_VIDEO_TIMEOUT_SEC,
    val videoDefaultSound: Boolean = false,
    val beautyPacks: List<MediaBeautyPack> = emptyList(),
    val activeBeautyPack: String = "",
)

/**
 * One-time migration: seed every preset with the legacy global values so each 配置档 becomes a
 * complete independent set. Old files never carried these fields per preset, so a preset field
 * still at its default receives the global value; anything already customized stays.
 * 「关闭」媒体类型没有独立档位（总开关承担停用），旧 disabled 值收敛为图片模式。
 */
fun MediaGenSettingsV1.toSettings(): MediaGenSettings {
    val mediaType = if (mediaType == MEDIA_TYPE_DISABLED) MEDIA_TYPE_IMAGE else mediaType
    val defaults = MediaGenPreset(name = "")
    fun seed(p: MediaGenPreset) = p.copy(
        comfyUrl = p.comfyUrl.ifBlank { comfyUrl },
        comfyListCache = p.comfyListCache ?: comfyListCache,
        enabled = if (!enabled) false else p.enabled,
        mediaType = mediaType,
        tagRegex = if (p.tagRegex == defaults.tagRegex) tagRegex else p.tagRegex,
        videoRegex = if (p.videoRegex == defaults.videoRegex) videoRegex else p.videoRegex,
        declareTags = if (p.declareTags == defaults.declareTags) declareTags else p.declareTags,
        cooldownMs = if (p.cooldownMs == defaults.cooldownMs) cooldownMs else p.cooldownMs,
        fetchTimeoutSec = if (p.fetchTimeoutSec == defaults.fetchTimeoutSec) fetchTimeoutSec else p.fetchTimeoutSec,
        imageGenTimeoutSec = if (p.imageGenTimeoutSec == defaults.imageGenTimeoutSec) imageGenTimeoutSec else p.imageGenTimeoutSec,
        videoGenTimeoutSec = if (p.videoGenTimeoutSec == defaults.videoGenTimeoutSec) videoGenTimeoutSec else p.videoGenTimeoutSec,
        videoDefaultSound = if (videoDefaultSound) true else p.videoDefaultSound,
        characterTags = if (p.characterTags.isEmpty()) characterTags else p.characterTags,
        beautyPack = if (p.beautyPack.isEmpty()) beautyPack else p.beautyPack,
        beautyPacks = if (p.beautyPacks.isEmpty()) beautyPacks else p.beautyPacks,
        activeBeautyPack = if (p.activeBeautyPack.isEmpty()) activeBeautyPack else p.activeBeautyPack,
    )
    return MediaGenSettings(
        presets = presets.map(::seed),
        activePresetName = activePresetName,
    )
}
