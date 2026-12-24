package app.tellev.core.tts

import app.tellev.core.plugin.PluginCallContext
import app.tellev.core.plugin.PluginHub

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File

sealed interface TtsConnectResult {
    data class Success(val voices: List<String>) : TtsConnectResult
    data class Failure(val error: TtsException) : TtsConnectResult
}

/**
 * App-wide TTS state: persisted [TtsSettings] mirrored into a StateFlow, the server connection
 * action, and cached-or-synthesized audio files. Each provider keeps its own connection state
 * ([TtsProviderConn]); settings edits debounce-save (250 ms), [connect] saves immediately.
 */
class TtsRuntime(
    store: TtsSettingsStore,
    private val client: IndexTtsClient,
    private val cache: TtsCache,
    scope: CoroutineScope,
    private val hub: PluginHub? = null,
) {
    private val configuration = TtsConfiguration(store, scope)
    private fun snapshot(context: PluginCallContext?): TtsConfiguration.Snapshot {
        val route = hub?.let { SpeechRoute.select(it, context) }
        return configuration.snapshot().copy(route = route)
    }

    private fun TtsConfiguration.Snapshot.ready(): Boolean =
        value.isReady() && value.conn().voiceProvider == route?.cacheId.orEmpty() && configuration.current(this)

    val settings = configuration.settings
    val persistence = configuration.status
    fun retrySettings() = configuration.retry()

    /** 串行合成队列：后台预生成与手动点播共用，手动点播排在当前正在生成的那条之后优先。 */
    private val queue = TtsSynthesisQueue(scope)

    /** 界面转圈状态：当前调接口的语音 + 用户点了还在排队的语音（后台排队的不转圈）。 */
    val synthesisState: StateFlow<TtsSynthesisState> = queue.state

    /** 缓存写入版本号：每次合成写入缓存 +1，界面据此重新判断某条语音是否已可播放。 */
    private val _cacheRevision = MutableStateFlow(0L)
    val cacheRevision: StateFlow<Long> = _cacheRevision.asStateFlow()

    fun update(transform: (TtsSettings) -> TtsSettings) = configuration.update(transform)
    internal suspend fun edit(transform: (TtsSettings) -> TtsSettings) = configuration.edit(transform)

    fun toggleFavoriteVoice(voice: String) {
        val target = voice.trim().replace('\\', '/')
        if (target.isEmpty()) return
        update {
            val favorites = it.favoriteVoices
            it.copy(
                favoriteVoices =
                    if (target in favorites.map { f -> f.trim().replace('\\', '/') }) {
                        favorites.filterNot { f -> f.trim().replace('\\', '/') == target }
                    } else {
                        favorites + target
                    },
            )
        }
    }

    internal suspend fun listVoices(context: PluginCallContext): List<String> {
        val source = snapshot(context)
        val conn = source.value.conn()
        val voices = source.route?.takeUnless { it.native }?.voices()
            ?: client.fetchVoices(conn.baseUrl, conn.apiKey.trim())
        if (!configuration.current(source)) throw TtsException(TtsErrorKind.NOT_CONNECTED)
        return voices
    }

    /** Fetch voices only for the credentials still displayed in the settings screen. */
    suspend fun connect(context: PluginCallContext? = null): TtsConnectResult {
        val source = try { snapshot(context) } catch (error: TtsException) { return TtsConnectResult.Failure(error) }
        val conn = source.value.conn()
        val voices = try {
            source.route?.takeUnless { it.native }?.voices() ?: client.fetchVoices(conn.baseUrl, conn.apiKey.trim())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            configuration.reportConnection(source, null)
            return TtsConnectResult.Failure(error as? TtsException ?: TtsException(TtsErrorKind.UNKNOWN))
        }
        return if (configuration.reportConnection(source, voices)) {
            TtsConnectResult.Success(voices)
        } else {
            val kind = if (configuration.current(source)) TtsErrorKind.SETTINGS else TtsErrorKind.NOT_CONNECTED
            TtsConnectResult.Failure(TtsException(kind))
        }
    }

    /**
     * Synthesize [rawText] with [voice] and the current emotion, or return the cached clip.
     * VoxCPM2 consumes the leading `(指令)` tone directives, so only its path skips the
     * bracket stripping; [contactId] non-null scopes the cache to one contact (voice-settings
     * preview); otherwise the global cache is used (chat voice bubbles, call lines).
     * [cfgValue] / [inferenceTimesteps] are per-contact overrides for VoxCPM2 (null = fall back
     * to the global settings); the cache key uses the effective values either way.
     * [emotionOverride] is the same kind of override for the IndexTTS emotion knob (a contact's
     * saved [app.tellev.core.wechat.WxContact.ttsEmotion]); null = use the global slider.
     *
     * Throws [TtsException]. On 404 the voice list is refreshed quietly so the next picker
     * open shows the server's current files.
     */
    suspend fun synthesize(
        voice: String,
        rawText: String,
        contactId: String? = null,
        cfgValue: Double? = null,
        inferenceTimesteps: Int? = null,
        emotionOverride: Double? = null,
        context: PluginCallContext? = null,
    ): File = synthesizeFor(
        snapshot(context), voice, rawText, contactId, cfgValue, inferenceTimesteps, emotionOverride,
    )

    private suspend fun synthesizeFor(
        source: TtsConfiguration.Snapshot,
        voice: String,
        rawText: String,
        contactId: String?,
        cfgValue: Double?,
        inferenceTimesteps: Int?,
        emotionOverride: Double?,
    ): File {
        val current = source.value
        if (!source.ready()) throw TtsException(TtsErrorKind.NOT_CONNECTED)
        val provider = cacheProvider(current)
        val cleaned = TtsTextCleaner.clean(rawText, stripParentheses = current.stripsToneDirectives())
        if (cleaned.isBlank()) throw TtsException(TtsErrorKind.EMPTY_TEXT)
        // Emotion is an IndexTTS-only knob; VoxCPM2 gets no emotion field at all (never null).
        // Its own knobs (cfg_value / inference_timesteps) are likewise VoxCPM2-only, and a
        // contact-level override (voice settings saved on the contact) wins over the global.
        val emotion = if (current.supportsEmotion()) (emotionOverride ?: current.emotion) else null
        val vox = current.supportsVoxCpm2Params()
        val cfg = if (vox) cfgValue ?: current.cfgValue else null
        val timesteps = if (vox) inferenceTimesteps ?: current.inferenceTimesteps else null
        val conn = current.conn()
        val resolvedVoice = resolveTtsVoice(voice, conn.voices)
        if (resolvedVoice == null) {
            refreshVoicesQuietly(source)
            throw TtsException(TtsErrorKind.NOT_FOUND, voice)
        }
        return withContext(Dispatchers.IO) {
            val cached = if (contactId != null) {
                cache.lookupContact(contactId, provider, resolvedVoice, emotion ?: 0.0, cleaned, cfg, timesteps)
            } else {
                cache.lookup(provider, resolvedVoice, emotion ?: 0.0, cleaned, cfg, timesteps)
            }
            if (cached != null) return@withContext cached
            val chunks = TtsTextCleaner.splitForTts(cleaned, TTS_MAX_INPUT_CHARS)
            suspend fun request(chunk: String): ByteArray {
                if (!configuration.current(source)) throw TtsException(TtsErrorKind.NOT_CONNECTED)
                source.route?.takeUnless { it.native }?.let {
                    return it.synthesize(resolvedVoice, chunk, emotion, cfg, timesteps)
                }
                return client.synthesize(conn.baseUrl, conn.apiKey, resolvedVoice, emotion, chunk, cfg, timesteps)
            }
            val bytes = try {
                if (chunks.size == 1) request(chunks.single()) else WavConcat.concat(chunks.map { request(it) })
            } catch (e: TtsException) {
                if (e.kind == TtsErrorKind.NOT_FOUND) refreshVoicesQuietly(source)
                throw e
            }
            if (!configuration.current(source)) throw TtsException(TtsErrorKind.NOT_CONNECTED)
            val stored = if (contactId != null) {
                cache.storeContact(contactId, provider, resolvedVoice, emotion ?: 0.0, cleaned, bytes, cfg, timesteps)
            } else {
                cache.store(provider, resolvedVoice, emotion ?: 0.0, cleaned, bytes, cfg, timesteps)
            }
            _cacheRevision.update { it + 1 }
            stored
        }
    }

    /**
     * 后台预生成一条语音（联系人「回复后自动生成语音」开关）：入队后按顺序一条接一条
     * 合成进缓存，不等结果、失败静默忽略。同 key 已有在途任务时去重；用户手动点同一
     * key 会复用它，不会重复请求。合成成功后调用 [onReady]（联系人「生成完自动播放」用）。
     */
    fun prefetch(
        key: String,
        voice: String,
        rawText: String,
        contactId: String? = null,
        cfgValue: Double? = null,
        inferenceTimesteps: Int? = null,
        emotionOverride: Double? = null,
        context: PluginCallContext? = null,
        isWanted: () -> Boolean = { true },
        onReady: ((File) -> Unit)? = null,
    ) {
        val source = try { snapshot(context) } catch (_: TtsException) { return }
        if (!source.ready() || !isWanted()) return
        val qkey = queueKey(source, key, voice, rawText, contactId, cfgValue, inferenceTimesteps, emotionOverride)
        queue.prefetch(qkey, displayKey = key) {
            if (!isWanted()) throw CancellationException("Phone changed")
            val file = synthesizeFor(
                source, voice, rawText, contactId = contactId,
                cfgValue = cfgValue, inferenceTimesteps = inferenceTimesteps, emotionOverride = emotionOverride,
            )
            if (source.ready() && isWanted()) onReady?.invoke(file)
            file
        }
    }

    /**
     * 手动点的语音走这里：命中缓存立即返回（不碰队列）；否则排到高优队——不打断正在生成
     * 的那条，排在它后面、其他等待中的后台预生成之前，等待期间界面按 [synthesisState]
     * 转圈。与 [synthesize] 参数口径一致。
     */
    suspend fun synthesizeInteractive(
        key: String,
        voice: String,
        rawText: String,
        contactId: String? = null,
        cfgValue: Double? = null,
        inferenceTimesteps: Int? = null,
        emotionOverride: Double? = null,
        context: PluginCallContext? = null,
    ): File {
        val source = snapshot(context)
        if (!source.ready()) throw TtsException(TtsErrorKind.NOT_CONNECTED)
        val cached = withContext(Dispatchers.IO) {
            lookupCached(source.value, voice, rawText, contactId, cfgValue, inferenceTimesteps, emotionOverride)
        }
        if (!configuration.current(source)) throw TtsException(TtsErrorKind.NOT_CONNECTED)
        if (cached != null) return cached
        val qkey = queueKey(source, key, voice, rawText, contactId, cfgValue, inferenceTimesteps, emotionOverride)
        return queue.runInteractive(qkey, displayKey = key) {
            synthesizeFor(
                source, voice, rawText, contactId = contactId,
                cfgValue = cfgValue, inferenceTimesteps = inferenceTimesteps, emotionOverride = emotionOverride,
            )
        }
    }

    /** 该条语音是否已在缓存里（界面区分「可播放」与「待生成」图标用，只读）。 */
    fun isCached(
        voice: String,
        rawText: String,
        contactId: String? = null,
        cfgValue: Double? = null,
        inferenceTimesteps: Int? = null,
        emotionOverride: Double? = null,
        context: PluginCallContext? = null,
    ): Boolean {
        val source = try { snapshot(context) } catch (_: TtsException) { return false }
        return source.ready() && lookupCached(source.value, voice, rawText, contactId, cfgValue, inferenceTimesteps, emotionOverride) != null
    }

    /**
     * 队列去重用 key：界面项 key + 合成参数（音色 / 文本 / 参数）一起算，消息编辑后文本变了
     * 不会和旧任务撞 key；同参数的后台预生成与手动点播仍能互相复用。
     */
    private fun queueKey(
        source: TtsConfiguration.Snapshot,
        key: String,
        voice: String,
        rawText: String,
        contactId: String?,
        cfgValue: Double?,
        inferenceTimesteps: Int?,
        emotionOverride: Double?,
    ): String = listOf(
        source.revision.toString(),
        source.route?.cacheId.orEmpty(),
        source.value.emotion.toString(),
        source.value.cfgValue.toString(),
        source.value.inferenceTimesteps.toString(),
        key,
        contactId.orEmpty(),
        voice,
        rawText,
        cfgValue?.toString().orEmpty(),
        inferenceTimesteps?.toString().orEmpty(),
        emotionOverride?.toString().orEmpty(),
    ).joinToString("\u0000")

    /** 只读缓存检查：与 [synthesize] 同一套清洁 / 音色解析 / 缓存 key；前置条件不满足返回 null。 */
    private fun lookupCached(
        current: TtsSettings,
        voice: String,
        rawText: String,
        contactId: String?,
        cfgValue: Double?,
        inferenceTimesteps: Int?,
        emotionOverride: Double?,
    ): File? {
        if (!current.isReady()) return null
        val provider = cacheProvider(current)
        val cleaned = TtsTextCleaner.clean(rawText, stripParentheses = current.stripsToneDirectives())
        if (cleaned.isBlank()) return null
        val emotion = if (current.supportsEmotion()) (emotionOverride ?: current.emotion) else null
        val vox = current.supportsVoxCpm2Params()
        val cfg = if (vox) cfgValue ?: current.cfgValue else null
        val timesteps = if (vox) inferenceTimesteps ?: current.inferenceTimesteps else null
        val resolvedVoice = resolveTtsVoice(voice, current.conn().voices) ?: return null
        return if (contactId != null) {
            cache.lookupContact(contactId, provider, resolvedVoice, emotion ?: 0.0, cleaned, cfg, timesteps)
        } else {
            cache.lookup(provider, resolvedVoice, emotion ?: 0.0, cleaned, cfg, timesteps)
        }
    }

    private fun cacheProvider(current: TtsSettings): String =
        current.conn().voiceProvider.ifBlank {
            normalizeTtsProvider(current.provider) + "\n" + normalizeTtsBaseUrl(current.conn().baseUrl)
        }

    private suspend fun refreshVoicesQuietly(source: TtsConfiguration.Snapshot) {
        if (!configuration.current(source)) return
        val conn = source.value.conn()
        try {
            val voices = source.route?.takeUnless { it.native }?.voices() ?: client.fetchVoices(conn.baseUrl, conn.apiKey)
            configuration.reportConnection(source, voices)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: TtsException) {
            // Keep the original synthesis failure, including the missing voice.
        }
    }
}
