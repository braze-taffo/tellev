package app.tellev.core.media

import app.tellev.core.extension.ExtensionSettingsStore
import app.tellev.core.security.SecretStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

/** Settings are portable. Authentication is device-local and bound to the configured endpoint. */
class MediaGenSettingsStore(
    private val settingsStore: ExtensionSettingsStore,
    private val secrets: SecretStore? = null,
) {
    // Readers can safely skip a generation when the key or the settings file is unavailable.
    suspend fun load(): MediaGenSettings = try {
        loadForEdit()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        MediaGenSettings(enabled = false)
    }

    // Editors and migrations must never write a fallback over unreadable settings.
    internal suspend fun loadForEdit(): MediaGenSettings = mutex.withLock {
        val root = settingsStore.getSettings(EXTENSION_ID)
        val element = root[SETTINGS_KEY]?.jsonObject ?: return@withLock MediaGenSettings()
        val decoded = settingsJson.decodeFromJsonElement(MediaGenSettings.serializer(), element)
        val settings = if (decoded.mediaType == MEDIA_TYPE_DISABLED) decoded.copy(mediaType = MEDIA_TYPE_IMAGE) else decoded
        val raw = element["presets"] as? JsonArray
        val saved = secrets?.readSecret(AUTH_KEY)?.let { settingsJson.decodeFromString<Map<String, String>>(it) }.orEmpty()
        val loaded = settings.copy(presets = settings.presets.mapIndexed { index, preset ->
            val legacy = (raw?.getOrNull(index) as? JsonObject)?.get("comfyAuth") as? JsonPrimitive
            val auth = saved[settings.keyFor(preset)] ?: legacy?.contentOrNull.orEmpty()
            preset.copy(comfyAuth = auth)
        })
        if (secrets != null && raw?.any { it is JsonObject && "comfyAuth" in it } == true) {
            // Persist credentials before removing the legacy fields. Keep unknown settings intact.
            saveCredentials(loaded)
            settingsStore.saveSettings(EXTENSION_ID, withoutLegacyAuth(root))
            settingsStore.redactOriginal(EXTENSION_ID, ::withoutLegacyAuth)
        }
        loaded
    }

    suspend fun save(settings: MediaGenSettings) = mutex.withLock {
        val root = settingsStore.getSettings(EXTENSION_ID)
        saveCredentials(settings)
        writeSettings(root, settings)
    }

    // A plugin only edits the selected non-secret options. Read and write under
    // the same lock as native edits and keep both the original workflow and
    // unrecognized options intact. Never rebind or re-save endpoint credentials.
    internal suspend fun updateOptions(edit: (MediaGenSettings) -> MediaGenSettings): MediaGenSettings = mutex.withLock {
        val root = settingsStore.getSettings(EXTENSION_ID)
        val old = root[SETTINGS_KEY]?.jsonObject ?: JsonObject(emptyMap())
        val before = settingsJson.decodeFromJsonElement(MediaGenSettings.serializer(), old)
        val after = edit(before)
        val previous = settingsJson.encodeToJsonElement(MediaGenSettings.serializer(), before).jsonObject
        val next = settingsJson.encodeToJsonElement(MediaGenSettings.serializer(), after).jsonObject
        val changes = next.filter { (field, value) -> previous[field] != value }
        check(changes.keys.all { it in PORTABLE_OPTIONS })
        if (changes.isNotEmpty()) {
            settingsStore.saveSettings(EXTENSION_ID, JsonObject(root + (SETTINGS_KEY to JsonObject(old + changes))))
        }
        after
    }

    // Background jobs only own the cursor. Never replay stale credentials or other UI edits.
    suspend fun advanceStyle(previous: MediaGenPreset, updated: MediaGenPreset) = mutex.withLock {
        val root = settingsStore.getSettings(EXTENSION_ID)
        val element = root[SETTINGS_KEY] as? JsonObject ?: return@withLock
        val current = settingsJson.decodeFromJsonElement(MediaGenSettings.serializer(), element)
        val active = current.activePreset() ?: return@withLock
        if (active != previous.copy(comfyAuth = "")) return@withLock
        writeSettings(root, current.copy(presets = current.presets.map { if (it == active) updated else it }))
    }

    private suspend fun writeSettings(root: JsonObject, settings: MediaGenSettings) {
        val encoded = settingsJson.encodeToJsonElement(MediaGenSettings.serializer(), settings)
        settingsStore.saveSettings(EXTENSION_ID, JsonObject(root + (SETTINGS_KEY to encoded)))
    }

    private fun MediaGenSettings.keyFor(preset: MediaGenPreset) = comfyUrl.trim().trimEnd('/') + "\n" + preset.name

    private suspend fun saveCredentials(settings: MediaGenSettings) {
        val credentials = settings.presets.filter { it.comfyAuth.isNotBlank() }
            .associate { settings.keyFor(it) to it.comfyAuth }
        val store = secrets ?: return check(credentials.isEmpty()) { "ComfyUI credentials require SecretStore" }
        val encoded = credentials.takeIf { it.isNotEmpty() }?.let { settingsJson.encodeToString(it) }
        if (store.readSecret(AUTH_KEY) == encoded) return
        if (encoded == null) store.deleteSecret(AUTH_KEY) else store.putSecret(AUTH_KEY, encoded)
    }

    companion object {
        const val EXTENSION_ID = "media-auto-generation"
        const val SETTINGS_KEY = "settings"
        private const val AUTH_KEY = "media-comfyui-credentials"
        private val mutex = Mutex()
        private val PORTABLE_OPTIONS = setOf(
            "enabled", "activePresetName", "mediaType", "activeBeautyPack", "videoDefaultSound",
            "cooldownMs", "fetchTimeoutSec", "imageGenTimeoutSec", "videoGenTimeoutSec",
        )
        private val settingsJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        internal fun withoutLegacyAuth(root: JsonObject): JsonObject {
            val settings = root[SETTINGS_KEY] as? JsonObject ?: return root
            val presets = settings["presets"] as? JsonArray ?: return root
            val clean = JsonArray(presets.map { if (it is JsonObject) JsonObject(it - "comfyAuth") else it })
            return JsonObject(root + (SETTINGS_KEY to JsonObject(settings + ("presets" to clean))))
        }
    }
}
