package app.tellev.core.media

import app.tellev.core.extension.ExtensionSettingsStore
import app.tellev.core.security.SecretStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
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
        MediaGenSettings(presets = listOf(MediaGenPreset(name = "", enabled = false)))
    }

    // Editors and migrations must never write a fallback over unreadable settings.
    internal suspend fun loadForEdit(): MediaGenSettings = mutex.withLock { readForEdit() }

    private suspend fun readForEdit(): MediaGenSettings {
        val root = settingsStore.getSettings(EXTENSION_ID)
        val element = root[SETTINGS_KEY]?.jsonObject ?: return MediaGenSettings()
        val settings = decodeSettings(element)
        val raw = element["presets"] as? JsonArray
        val saved = secrets?.readSecret(AUTH_KEY)?.let { settingsJson.decodeFromString<Map<String, String>>(it) }.orEmpty()
        val loaded = settings.copy(presets = settings.presets.mapIndexed { index, preset ->
            val legacy = (raw?.getOrNull(index) as? JsonObject)?.get("comfyAuth") as? JsonPrimitive
            val auth = saved[keyFor(preset)] ?: legacy?.contentOrNull.orEmpty()
            preset.copy(comfyAuth = auth)
        })
        if (secrets != null && raw?.any { it is JsonObject && "comfyAuth" in it } == true) {
            // Persist credentials before removing the legacy fields. Keep unknown settings intact.
            saveCredentials(loaded)
            settingsStore.saveSettings(EXTENSION_ID, withoutLegacyAuth(root))
            settingsStore.redactOriginal(EXTENSION_ID, ::withoutLegacyAuth)
        }
        return loaded
    }

    suspend fun save(settings: MediaGenSettings) = mutex.withLock {
        val root = settingsStore.getSettings(EXTENSION_ID)
        saveCredentials(settings)
        writeSettings(root, settings)
    }

    /** UI edits and plugin edits share the lock, conflict check, credential bindings and schema. */
    internal suspend fun editProfiles(
        renamedFrom: Pair<String, String>? = null,
        edit: (MediaGenSettings) -> MediaGenSettings,
    ): MediaGenSettings = mutex.withLock {
        val before = readForEdit()
        val after = edit(before)
        if (before == after) return@withLock before
        val root = settingsStore.getSettings(EXTENSION_ID)
        val old = root[SETTINGS_KEY]?.jsonObject ?: JsonObject(emptyMap())
        val raw = old["presets"] as? JsonArray
        val previous = before.presets.mapIndexed { index, p -> p.name to raw?.getOrNull(index) }.toMap()
        val rows = after.presets.map { preset ->
            val source = renamedFrom?.takeIf { it.second == preset.name }?.first ?: preset.name
            val original = (previous[source] as? JsonObject).orEmpty() - "comfyAuth"
            val encoded = settingsJson.encodeToJsonElement(MediaGenPreset.serializer(), preset).jsonObject
            JsonObject(original + encoded)
        }
        val next = JsonObject((old - LEGACY_GLOBAL_KEYS) + mapOf(
            "activePresetName" to JsonPrimitive(after.activePresetName), "presets" to JsonArray(rows),
        ))
        currentCoroutineContext().ensureActive()
        // Keep credentials for the old name until the renamed document is durable. Never attach
        // another profile's auth when creating, duplicating or changing an endpoint.
        val merged = (before.presets + after.presets).associateBy(::keyFor).values.toList()
        saveCredentials(after.copy(presets = merged))
        settingsStore.saveSettings(EXTENSION_ID, JsonObject(root + (SETTINGS_KEY to next)))
        saveCredentials(after)
        after
    }

    // A plugin only edits the selected non-secret options. Read and write under
    // the same lock as native edits and keep both the original workflow and
    // unrecognized options intact. Never rebind or re-save endpoint credentials.
    internal suspend fun updateOptions(edit: (MediaGenSettings) -> MediaGenSettings): MediaGenSettings = mutex.withLock {
        val root = settingsStore.getSettings(EXTENSION_ID)
        val old = root[SETTINGS_KEY]?.jsonObject ?: JsonObject(emptyMap())
        val loaded = decodeSettings(old)
        // Keep media.update usable before the native editor has created the first preset.
        val before = if (loaded.presets.isEmpty()) loaded.withNewPreset() else loaded
        val after = edit(before)
        check(after.presets.size == before.presets.size)
        check(after.activePresetName == before.activePresetName || after.presets.any { it.name == after.activePresetName })
        val rawPresets = old["presets"] as? JsonArray
        val migrate = old.keys.any { it in LEGACY_GLOBAL_KEYS }
        val active = before.activePreset()
        val presets = before.presets.mapIndexed { index, preset ->
            val next = after.presets[index]
            val raw = rawPresets?.getOrNull(index)?.jsonObject
            if (preset == next && !migrate && raw != null) return@mapIndexed raw
            val previous = settingsJson.encodeToJsonElement(MediaGenPreset.serializer(), preset).jsonObject
            val updated = settingsJson.encodeToJsonElement(MediaGenPreset.serializer(), next).jsonObject
            val changes = updated.filter { (key, value) -> previous[key] != value }
            check(changes.isEmpty() || (preset === active && changes.keys.all { it in PORTABLE_OPTIONS }))
            // Only replace legacy global options. Keep workflows, vendor fields and device
            // credential bindings untouched, including those of other presets.
            when {
                raw == null -> updated
                migrate -> JsonObject(raw + updated.filterKeys { it in LEGACY_GLOBAL_KEYS })
                else -> JsonObject(raw + changes)
            }
        }
        val updated = JsonObject((old - LEGACY_GLOBAL_KEYS) + mapOf(
            "activePresetName" to JsonPrimitive(after.activePresetName), "presets" to JsonArray(presets),
        ))
        if (updated != old) settingsStore.saveSettings(EXTENSION_ID, JsonObject(root + (SETTINGS_KEY to updated)))
        after
    }

    // Background jobs only own the cursor. Never replay stale credentials or other UI edits.
    suspend fun advanceStyle(previous: MediaGenPreset, updated: MediaGenPreset) = mutex.withLock {
        val root = settingsStore.getSettings(EXTENSION_ID)
        val element = root[SETTINGS_KEY] as? JsonObject ?: return@withLock
        val current = decodeSettings(element)
        val active = current.activePreset() ?: return@withLock
        if (active != previous.copy(comfyAuth = "")) return@withLock
        writeSettings(root, current.copy(presets = current.presets.map { if (it == active) updated else it }))
    }

    private suspend fun writeSettings(root: JsonObject, settings: MediaGenSettings) {
        val encoded = settingsJson.encodeToJsonElement(MediaGenSettings.serializer(), settings)
        settingsStore.saveSettings(EXTENSION_ID, JsonObject(root + (SETTINGS_KEY to encoded)))
    }

    private fun keyFor(preset: MediaGenPreset) = preset.comfyUrl.trim().trimEnd('/') + "\n" + preset.name

    private suspend fun saveCredentials(settings: MediaGenSettings) {
        val credentials = settings.presets.filter { it.comfyAuth.isNotBlank() }
            .associate { keyFor(it) to it.comfyAuth }
        val store = secrets ?: return check(credentials.isEmpty()) { "ComfyUI credentials require SecretStore" }
        val encoded = credentials.takeIf { it.isNotEmpty() }?.let { settingsJson.encodeToString(it) }
        if (store.readSecret(AUTH_KEY) == encoded) return
        if (encoded == null) store.deleteSecret(AUTH_KEY) else store.putSecret(AUTH_KEY, encoded)
    }

    companion object {
        const val EXTENSION_ID = "media-auto-generation"
        const val SETTINGS_KEY = "settings"
        private const val AUTH_KEY = "media-comfyui-credentials"
        /** Pre-配置档 settings.json 里全局字段的键名集合（命中任意一个即触发迁移）。 */
        private val LEGACY_GLOBAL_KEYS = setOf(
            "enabled", "tagRegex", "declareTags", "cooldownMs", "fetchTimeoutSec",
            "imageGenTimeoutSec", "comfyUrl", "comfyListCache", "characterTags", "beautyPack",
            "mediaType", "videoRegex", "videoGenTimeoutSec", "videoDefaultSound",
            "beautyPacks", "activeBeautyPack",
        )

        private fun decodeSettings(obj: JsonObject): MediaGenSettings {
            val settings = if (obj.keys.any { it in LEGACY_GLOBAL_KEYS }) {
                settingsJson.decodeFromJsonElement(MediaGenSettingsV1.serializer(), obj).toSettings()
            } else {
                settingsJson.decodeFromJsonElement(MediaGenSettings.serializer(), obj)
            }
            return settings.copy(presets = settings.presets.map { preset ->
                if (preset.mediaType == MEDIA_TYPE_DISABLED) preset.copy(mediaType = MEDIA_TYPE_IMAGE) else preset
            })
        }

        private val mutex = Mutex()
        private val PORTABLE_OPTIONS = setOf(
            "enabled", "mediaType", "activeBeautyPack", "videoDefaultSound",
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

/**
 * Pre-配置档 storage shape: every field was global (app-wide) instead of per preset. Kept only
 * for the one-time load migration in [MediaGenSettingsStore.load]; [presets] / [activePresetName]
 * decode as today, the rest are the old global values.
 */
@Serializable
private data class MediaGenSettingsV1(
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
private fun MediaGenSettingsV1.toSettings(): MediaGenSettings {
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
        presets = presets.ifEmpty { listOf(MediaGenPreset(name = "ComfyUI")) }.map(::seed),
        activePresetName = activePresetName,
    )
}
