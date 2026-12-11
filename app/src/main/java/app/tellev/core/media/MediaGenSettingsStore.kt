package app.tellev.core.media

import app.tellev.core.extension.ExtensionSettingsStore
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
        val settings = settingsJson.decodeFromJsonElement(MediaGenSettings.serializer(), element.jsonObject)
        // 「关闭」没有独立档位（总开关 enabled 承担停用）：历史 disabled 值收敛为图片模式。
        if (settings.mediaType == MEDIA_TYPE_DISABLED) settings.copy(mediaType = MEDIA_TYPE_IMAGE) else settings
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

        private val settingsJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}
