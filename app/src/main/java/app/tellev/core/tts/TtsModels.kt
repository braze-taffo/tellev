package app.tellev.core.tts

import app.tellev.core.extension.ExtensionSettingsStore
import app.tellev.core.security.SecretStore
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement

/** TTS provider ids: the local IndexTTS-2.5 service and the VoxCPM2 service (tone directives). */
const val TTS_PROVIDER_LOCAL = "local"
const val TTS_PROVIDER_VOXCPM2 = "voxcpm2"

const val TTS_DEFAULT_BASE_URL = "http://127.0.0.1:8092"
const val TTS_DEFAULT_VOXCPM2_BASE_URL = "http://127.0.0.1:8093"

/** Emotion slider stops, low → high; index 2 (0.6) is the server's recommended default. */
val TTS_EMOTION_LEVELS: List<Double> = listOf(0.0, 0.3, 0.6, 0.8, 1.0)
const val TTS_DEFAULT_EMOTION = 0.6

/** VoxCPM2 guidance scale (server default 2.0; server clamps [0, 5], >3 risks artifacts). */
const val TTS_DEFAULT_CFG = 2.0
const val TTS_MIN_CFG = 0.0
const val TTS_MAX_CFG = 5.0
const val TTS_STEP_CFG = 0.1

/** VoxCPM2 flow-matching integration steps (server default 10; server clamps [1, 20]). */
const val TTS_DEFAULT_TIMESTEPS = 10
const val TTS_MIN_TIMESTEPS = 1
const val TTS_MAX_TIMESTEPS = 20

/** Server-side limit (after cleaning); longer text is split at sentence boundaries. */
const val TTS_MAX_INPUT_CHARS = 2000

/** One provider's server binding: address, fetched voices, connection state, picked preview voice. */
@Serializable
data class TtsProviderConn(
    val baseUrl: String = TTS_DEFAULT_BASE_URL,
    /** Optional API key; kept in memory and in [SecretStore], never written to the settings JSON. */
    @Transient val apiKey: String = "",
    /** Voices fetched from the server (relative POSIX paths: `软糯萝莉.wav`, `01_冷冽低起伏/xxx.wav`). */
    val voices: List<String> = emptyList(),
    /** True once a connect call returned; readiness also requires a non-empty voice list. */
    val connected: Boolean = false,
    /** The base URL the voices list was fetched from; editing baseUrl invalidates readiness. */
    val connectedBaseUrl: String = "",
    val voiceProvider: String = "",
    /** Settings-page preview: last picked voice. */
    val previewVoice: String = "",
)

internal fun TtsProviderConn.disconnected() =
    copy(voices = emptyList(), connected = false, connectedBaseUrl = "", voiceProvider = "", previewVoice = "")

internal fun validTtsEndpoint(value: String): Boolean {
    val url = normalizeTtsBaseUrl(value).toHttpUrlOrNull() ?: return false
    return url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null &&
        value.none { it.isISOControl() }
}

@Serializable
data class TtsSettings(
    val enabled: Boolean = false,
    val provider: String = TTS_PROVIDER_LOCAL,
    /** Emotion slider value; only sent to (and only shown for) the IndexTTS provider. */
    val emotion: Double = TTS_DEFAULT_EMOTION,
    /** VoxCPM2 guidance scale (style-directive adherence); only sent to VoxCPM2. */
    val cfgValue: Double = TTS_DEFAULT_CFG,
    /** VoxCPM2 flow-matching integration steps; only sent to VoxCPM2. */
    val inferenceTimesteps: Int = TTS_DEFAULT_TIMESTEPS,
    /** Settings-page preview text (shared across providers; blank falls back to the default). */
    val previewText: String = "",
    /**
     * Favorited voices (full server-relative paths) for the settings-page preview; global.
     * Contact voice pickers use their own per-contact list (WxContact.ttsFavoriteVoices).
     * Entries that no longer exist on the server are just not shown — the stored list is kept
     * so a voice re-added server-side becomes favorited again without re-marking.
     */
    val favoriteVoices: List<String> = emptyList(),
    val local: TtsProviderConn = TtsProviderConn(),
    val voxcpm2: TtsProviderConn = TtsProviderConn(baseUrl = TTS_DEFAULT_VOXCPM2_BASE_URL),
) {
    /** The connection state of the selected provider. */
    fun conn(): TtsProviderConn =
        if (provider == TTS_PROVIDER_VOXCPM2) voxcpm2 else local

    /** Update the selected provider's connection state in place. */
    fun withConn(transform: (TtsProviderConn) -> TtsProviderConn): TtsSettings =
        if (provider == TTS_PROVIDER_VOXCPM2) copy(voxcpm2 = transform(voxcpm2))
        else copy(local = transform(local))

    /** IndexTTS reads tone from a cloned reference voice; VoxCPM2 takes `(指令)` directives instead. */
    fun supportsEmotion(): Boolean = provider == TTS_PROVIDER_LOCAL

    /** VoxCPM2-only knobs: guidance scale (cfg_value) and integration steps (inference_timesteps). */
    fun supportsVoxCpm2Params(): Boolean = provider == TTS_PROVIDER_VOXCPM2

    /** VoxCPM2 consumes the leading `(指令)` control text, so it is not stripped from the input. */
    fun stripsToneDirectives(): Boolean = provider != TTS_PROVIDER_VOXCPM2

    /** Connected to the server that the selected provider's voices came from, with at least one. */
    fun isConnected(): Boolean =
        conn().connected && conn().voices.isNotEmpty() &&
            normalizeTtsBaseUrl(conn().baseUrl) == normalizeTtsBaseUrl(conn().connectedBaseUrl)

    /** The voice feature is usable: enabled and successfully connected with a voice list. */
    fun isReady(): Boolean = enabled && isConnected()
}

/** Unknown or legacy provider ids read as IndexTTS. */
fun normalizeTtsProvider(provider: String?): String =
    if (provider == TTS_PROVIDER_VOXCPM2) TTS_PROVIDER_VOXCPM2 else TTS_PROVIDER_LOCAL

/**
 * Normalize a user-entered server address to the scheme://host:port form the client appends
 * `/v1/...` paths to. Trailing slashes and a trailing `/v1` are stripped so both
 * `http://host:8092` and `http://host:8092/v1` work.
 */
fun normalizeTtsBaseUrl(raw: String): String {
    var value = raw.trim().trimEnd('/')
    while (value.endsWith("/v1", ignoreCase = true)) {
        value = value.dropLast(3).trimEnd('/')
    }
    return value
}

/** Emotion level index nearest to [value] (clamped into range). */
fun emotionLevelIndex(value: Double): Int {
    var best = 0
    var bestDiff = Double.MAX_VALUE
    TTS_EMOTION_LEVELS.forEachIndexed { index, level ->
        val diff = kotlin.math.abs(level - value)
        if (diff < bestDiff) {
            best = index
            bestDiff = diff
        }
    }
    return best
}

/**
 * Complete [voice] against the fetched voice list before POST /v1/audio/speech.
 *
 * The server matches case-insensitively and tolerates a dropped `.wav`, but it never maps a bare
 * file name onto a subdirectory entry. So: an exact (case-insensitive) path match returns the
 * list's canonical spelling; a bare name that is unique among the basenames is completed to its
 * full relative path; missing or ambiguous names return null so callers can ask the user to
 * re-select instead of sending a guaranteed 404.
 */
fun resolveTtsVoice(voice: String, voices: List<String>): String? {
    val raw = voice.trim().replace('\\', '/')
    if (raw.isEmpty()) return null
    fun stem(s: String): String {
        val p = s.trim().replace('\\', '/')
        return if (p.endsWith(".wav", ignoreCase = true)) p.dropLast(4) else p
    }
    val query = stem(raw).lowercase()
    voices.firstOrNull { stem(it).lowercase() == query }?.let { return it }
    val base = query.substringAfterLast('/')
    return voices.mapNotNull { entry ->
        val entryStem = stem(entry)
        if (entryStem.substringAfterLast('/').lowercase() == base) entry else null
    }.singleOrNull()
}

/** Error categories mapped from HTTP statuses / IO failures. */
enum class TtsErrorKind {
    NETWORK,
    TIMEOUT,
    AUTH,
    NOT_FOUND,
    LOADING,
    BAD_REQUEST,
    SERVER,
    EMPTY_AUDIO,
    EMPTY_TEXT,
    NOT_CONNECTED,
    SETTINGS,
    UNKNOWN,
}

class TtsException(
    val kind: TtsErrorKind,
    /** Server-provided message (error.message / detail) or technical detail; blank when none. */
    val detail: String = "",
    val httpCode: Int = 0,
) : Exception(detail.ifBlank { kind.name })

/**
 * Typed accessor over [ExtensionSettingsStore] for [TtsSettings] (WechatSettingsStore pattern).
 * Each provider's API key lives in [SecretStore] under its own id; the settings JSON keeps the
 * rest. Pre-VoxCPM2 stored settings (flat baseUrl/voices/… fields) are migrated into `local`.
 */
class TtsSettingsStore(
    private val settingsStore: ExtensionSettingsStore,
    private val secretStore: SecretStore,
) {
    private val mutex = Mutex()

    // Never turn a failed disk/keystore read into editable empty settings.
    suspend fun load(): TtsSettings = mutex.withLock {
        val root = settingsStore.getSettings(EXTENSION_ID)
        val element = root[SETTINGS_KEY] ?: return@withLock TtsSettings()
        val stored = json.decodeFromJsonElement(TtsSettings.serializer(), migrateLegacyTtsSettings(element))
        stored.copy(
            local = restoreKey(API_KEY_SECRET_ID_LOCAL, stored.local),
            voxcpm2 = restoreKey(API_KEY_SECRET_ID_VOXCPM2, stored.voxcpm2),
        )
    }

    suspend fun save(settings: TtsSettings) = mutex.withLock {
        val root = settingsStore.getSettings(EXTENSION_ID)
        // Credentials are only accepted in the separate key field. Query strings
        // and userinfo must not end up in a portable backup.
        for (conn in listOf(settings.local, settings.voxcpm2)) {
            require(conn.baseUrl.isBlank() || validTtsEndpoint(conn.baseUrl))
            require(conn.connectedBaseUrl.isBlank() || validTtsEndpoint(conn.connectedBaseUrl))
        }
        val next = json.encodeToJsonElement(TtsSettings.serializer(), settings) as JsonObject
        val old = (root[SETTINGS_KEY] as? JsonObject).orEmpty()
        val flat = setOf("apiKey", "baseUrl", "connected", "connectedBaseUrl", "previewVoice", "voices")
        val encoded = JsonObject(old.filterKeys { it !in flat } + next.mapValues { (key, value) ->
            if (value is JsonObject) JsonObject(((old[key] as? JsonObject).orEmpty() - "apiKey") + value) else value
        })
        val before = listOf(API_KEY_SECRET_ID_LOCAL, API_KEY_SECRET_ID_VOXCPM2).associateWith { secretStore.readSecret(it) }
        withContext(NonCancellable) {
            try {
                saveKey(API_KEY_SECRET_ID_LOCAL, settings.local)
                saveKey(API_KEY_SECRET_ID_VOXCPM2, settings.voxcpm2)
                settingsStore.saveSettings(EXTENSION_ID, JsonObject(root + (SETTINGS_KEY to encoded)))
            } catch (failure: Throwable) {
                for ((id, key) in before) runCatching {
                    if (secretStore.readSecret(id) != key) {
                        if (key == null) secretStore.deleteSecret(id) else secretStore.putSecret(id, key)
                    }
                }.onFailure(failure::addSuppressed)
                throw failure
            }
        }
    }

    private suspend fun restoreKey(id: String, conn: TtsProviderConn): TtsProviderConn {
        val saved = secretStore.readSecret(id) ?: return conn
        val base = normalizeTtsBaseUrl(conn.baseUrl)
        val key = when {
            saved.startsWith(KEY_PREFIX) -> {
                val value = saved.removePrefix(KEY_PREFIX)
                if (value.substringBefore('\n') != base) return conn.disconnected()
                value.substringAfter('\n', "")
            }
            // Older local builds stored the key alone. A verified, unchanged
            // connection is required before it can be used again.
            conn.connected && base == normalizeTtsBaseUrl(conn.connectedBaseUrl) -> saved
            else -> return conn.disconnected()
        }
        return conn.copy(apiKey = key)
    }

    private suspend fun saveKey(id: String, conn: TtsProviderConn) {
        val key = conn.apiKey.trim()
        val encoded = if (key.isEmpty()) null else KEY_PREFIX + normalizeTtsBaseUrl(conn.baseUrl) + "\n" + key
        if (secretStore.readSecret(id) == encoded) return
        if (encoded == null) secretStore.deleteSecret(id) else secretStore.putSecret(id, encoded)
    }

    companion object {
        private const val KEY_PREFIX = "tts-endpoint-v1\n"
        const val EXTENSION_ID = "tts"
        const val SETTINGS_KEY = "settings"
        const val API_KEY_SECRET_ID_LOCAL = "tts-local-api-key"
        const val API_KEY_SECRET_ID_VOXCPM2 = "tts-voxcpm2-api-key"
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    }
}

/**
 * Pre-VoxCPM2 builds stored the IndexTTS connection flat on the settings object; lift those
 * fields into the `local` conn so old data keeps its server binding. No-op when the JSON was
 * written by a build that already knows `local` / `voxcpm2`.
 */
internal fun migrateLegacyTtsSettings(element: JsonElement): JsonElement {
    val obj = element as? JsonObject ?: return element
    if (obj.containsKey("local")) return obj
    val legacy = buildJsonObject {
        obj["baseUrl"]?.let { put("baseUrl", it) }
        obj["voices"]?.let { put("voices", it) }
        obj["connected"]?.let { put("connected", it) }
        obj["connectedBaseUrl"]?.let { put("connectedBaseUrl", it) }
        obj["previewVoice"]?.let { put("previewVoice", it) }
    }
    if (legacy.isEmpty()) return obj
    return JsonObject(obj.toMutableMap().apply { put("local", legacy) })
}