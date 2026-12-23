package app.tellev.core.tts

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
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
    private val store: TtsSettingsStore,
    private val client: IndexTtsClient,
    private val cache: TtsCache,
    private val scope: CoroutineScope,
) {
    private val _settings = MutableStateFlow(TtsSettings())
    val settings: StateFlow<TtsSettings> = _settings.asStateFlow()

    /** 串行合成队列：后台预生成与手动点播共用，手动点播排在当前正在生成的那条之后优先。 */
    private val queue = TtsSynthesisQueue(scope)

    /** 界面转圈状态：当前调接口的语音 + 用户点了还在排队的语音（后台排队的不转圈）。 */
    val synthesisState: StateFlow<TtsSynthesisState> = queue.state

    /** 缓存写入版本号：每次合成写入缓存 +1，界面据此重新判断某条语音是否已可播放。 */
    private val _cacheRevision = MutableStateFlow(0L)
    val cacheRevision: StateFlow<Long> = _cacheRevision.asStateFlow()

    private var saveJob: Job? = null
    private var touched = false

    init {
        scope.launch {
            val stored = store.load()
            if (!touched) _settings.value = stored
        }
    }

    /** Update the in-memory settings mirror; persist shortly after (debounced). */
    fun update(transform: (TtsSettings) -> TtsSettings) {
        touched = true
        _settings.value = transform(_settings.value)
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(250)
            persistNow()
        }
    }

    /**
     * 收藏 / 取消收藏一个音色（设置页的全局收藏；联系人资料页的收藏是联系人级的，不存这里）。
     * 音色路径不存在于当前列表也允许收藏（服务端列表刷新前的窗口期），展示端会过滤。
     */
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

    private suspend fun persistNow() {
        runCatching { store.save(_settings.value) }
    }

    /**
     * Fetch voices from [baseUrlInput] for provider [providerInput] and mark it connected on
     * success. A successful response with an empty voice list is still [TtsConnectResult.Success]
     * with an empty list (the UI explains that `voices/` has no wav files).
     */
    suspend fun connect(providerInput: String, baseUrlInput: String, apiKey: String): TtsConnectResult {
        touched = true
        saveJob?.cancel()
        val provider = normalizeTtsProvider(providerInput)
        val input = baseUrlInput.trim()
        val base = normalizeTtsBaseUrl(input)
        val key = apiKey.trim()
        return try {
            val voices = client.fetchVoices(base, key)
            _settings.value = _settings.value.copy(provider = provider).withConn {
                it.copy(
                    baseUrl = input,
                    apiKey = key,
                    voices = voices,
                    connected = true,
                    connectedBaseUrl = base,
                    previewVoice = resolveTtsVoice(it.previewVoice, voices) ?: voices.firstOrNull().orEmpty(),
                )
            }
            persistNow()
            TtsConnectResult.Success(voices)
        } catch (e: CancellationException) {
            throw e
        } catch (e: TtsException) {
            markDisconnected(provider, input, key)
            TtsConnectResult.Failure(e)
        } catch (e: Throwable) {
            markDisconnected(provider, input, key)
            TtsConnectResult.Failure(
                TtsException(
                    TtsErrorKind.UNKNOWN,
                    e.message?.takeIf { it.isNotBlank() } ?: e::class.java.simpleName,
                ),
            )
        }
    }

    private suspend fun markDisconnected(provider: String, input: String, key: String) {
        _settings.value = _settings.value.copy(provider = provider).withConn {
            it.copy(
                baseUrl = input,
                apiKey = key,
                voices = emptyList(),
                connected = false,
                connectedBaseUrl = "",
                previewVoice = "",
            )
        }
        persistNow()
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
    ): File {
        val current = _settings.value
        if (!current.isReady()) throw TtsException(TtsErrorKind.NOT_CONNECTED)
        val provider = normalizeTtsProvider(current.provider)
        val cleaned = TtsTextCleaner.clean(rawText, stripParentheses = current.stripsToneDirectives())
        if (cleaned.isBlank()) throw TtsException(TtsErrorKind.EMPTY_TEXT)
        // Emotion is an IndexTTS-only knob; VoxCPM2 gets no emotion field at all (never null).
        // Its own knobs (cfg_value / inference_timesteps) are likewise VoxCPM2-only, and a
        // contact-level override (voice settings saved on the contact) wins over the global.
        val emotion = if (current.supportsEmotion()) (emotionOverride ?: current.emotion) else null
        val vox = current.supportsVoxCpm2Params()
        val cfg = cfgValue ?: if (vox) current.cfgValue else null
        val timesteps = inferenceTimesteps ?: if (vox) current.inferenceTimesteps else null
        val conn = current.conn()
        val resolvedVoice = resolveTtsVoice(voice, conn.voices)
        if (resolvedVoice == null) {
            refreshVoicesQuietly(provider)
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
            val bytes = try {
                if (chunks.size == 1) {
                    client.synthesize(conn.baseUrl, conn.apiKey, resolvedVoice, emotion, chunks[0], cfg, timesteps)
                } else {
                    val parts = chunks.map { chunk ->
                        client.synthesize(conn.baseUrl, conn.apiKey, resolvedVoice, emotion, chunk, cfg, timesteps)
                    }
                    WavConcat.concat(parts)
                }
            } catch (e: TtsException) {
                if (e.kind == TtsErrorKind.NOT_FOUND) refreshVoicesQuietly(provider)
                throw e
            }
            val stored = if (contactId != null) {
                cache.storeContact(contactId, provider, resolvedVoice, emotion ?: 0.0, cleaned, bytes, cfg, timesteps)
            } else {
                cache.store(provider, resolvedVoice, emotion ?: 0.0, cleaned, bytes, cfg, timesteps)
            }
            _cacheRevision.value = _cacheRevision.value + 1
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
        onReady: ((File) -> Unit)? = null,
    ) {
        if (!_settings.value.isReady()) return
        val qkey = queueKey(key, voice, rawText, contactId, cfgValue, inferenceTimesteps, emotionOverride)
        queue.prefetch(qkey, displayKey = key) {
            val file = synthesize(
                voice, rawText, contactId = contactId,
                cfgValue = cfgValue, inferenceTimesteps = inferenceTimesteps, emotionOverride = emotionOverride,
            )
            if (onReady != null) runCatching { onReady(file) }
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
    ): File {
        val cached = withContext(Dispatchers.IO) {
            lookupCached(voice, rawText, contactId, cfgValue, inferenceTimesteps, emotionOverride)
        }
        if (cached != null) return cached
        val qkey = queueKey(key, voice, rawText, contactId, cfgValue, inferenceTimesteps, emotionOverride)
        return queue.runInteractive(qkey, displayKey = key) {
            synthesize(
                voice, rawText, contactId = contactId,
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
    ): Boolean = lookupCached(voice, rawText, contactId, cfgValue, inferenceTimesteps, emotionOverride) != null

    /**
     * 队列去重用 key：界面项 key + 合成参数（音色 / 文本 / 参数）一起算，消息编辑后文本变了
     * 不会和旧任务撞 key；同参数的后台预生成与手动点播仍能互相复用。
     */
    private fun queueKey(
        key: String,
        voice: String,
        rawText: String,
        contactId: String?,
        cfgValue: Double?,
        inferenceTimesteps: Int?,
        emotionOverride: Double?,
    ): String = listOf(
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
        voice: String,
        rawText: String,
        contactId: String?,
        cfgValue: Double?,
        inferenceTimesteps: Int?,
        emotionOverride: Double?,
    ): File? {
        val current = _settings.value
        if (!current.isReady()) return null
        val provider = normalizeTtsProvider(current.provider)
        val cleaned = TtsTextCleaner.clean(rawText, stripParentheses = current.stripsToneDirectives())
        if (cleaned.isBlank()) return null
        val emotion = if (current.supportsEmotion()) (emotionOverride ?: current.emotion) else null
        val vox = current.supportsVoxCpm2Params()
        val cfg = cfgValue ?: if (vox) current.cfgValue else null
        val timesteps = inferenceTimesteps ?: if (vox) current.inferenceTimesteps else null
        val resolvedVoice = resolveTtsVoice(voice, current.conn().voices) ?: return null
        return if (contactId != null) {
            cache.lookupContact(contactId, provider, resolvedVoice, emotion ?: 0.0, cleaned, cfg, timesteps)
        } else {
            cache.lookup(provider, resolvedVoice, emotion ?: 0.0, cleaned, cfg, timesteps)
        }
    }

    /** Re-fetch the voice list for [provider]'s current server without surfacing failures. */
    private suspend fun refreshVoicesQuietly(providerInput: String) {
        val provider = normalizeTtsProvider(providerInput)
        val current = _settings.value
        val conn = current.conn()
        val base = normalizeTtsBaseUrl(conn.baseUrl)
        runCatching { client.fetchVoices(base, conn.apiKey) }.onSuccess { voices ->
            _settings.value = _settings.value.copy(provider = provider).withConn {
                it.copy(
                    voices = voices,
                    connected = true,
                    connectedBaseUrl = base,
                    previewVoice = resolveTtsVoice(it.previewVoice, voices) ?: voices.firstOrNull().orEmpty(),
                )
            }
            runCatching { persistNow() }
        }
    }
}
