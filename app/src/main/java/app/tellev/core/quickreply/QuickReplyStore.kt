package app.tellev.core.quickreply

import app.tellev.core.extension.ExtensionSettingsStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement

/**
 * Typed persistence for [QuickReplyConfig] on top of [ExtensionSettingsStore], stored under
 * `extensions/quick-reply/settings.json` (same journaled writer and wrapper pattern as
 * MediaGenSettingsStore).
 */
class QuickReplyStore(private val settingsStore: ExtensionSettingsStore) {

    suspend fun load(): QuickReplyConfig = runCatching {
        val root = settingsStore.getSettings(EXTENSION_ID)
        val element = root[SETTINGS_KEY] ?: return@runCatching QuickReplyConfig()
        json.decodeFromJsonElement(QuickReplyConfig.serializer(), element)
    }.getOrDefault(QuickReplyConfig())

    suspend fun save(config: QuickReplyConfig) {
        val root = settingsStore.getSettings(EXTENSION_ID)
        val merged = kotlinx.serialization.json.JsonObject(
            root.toMutableMap().apply {
                put(SETTINGS_KEY, json.encodeToJsonElement(QuickReplyConfig.serializer(), config))
            },
        )
        settingsStore.saveSettings(EXTENSION_ID, merged)
    }

    companion object {
        const val EXTENSION_ID = "quick-reply"
        const val SETTINGS_KEY = "settings"

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}
