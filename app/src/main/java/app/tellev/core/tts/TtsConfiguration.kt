package app.tellev.core.tts

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class TtsPersistence { LOADING, READY, READ_ERROR, SAVE_ERROR }

/** Serializes settings writes, without holding the UI lock during storage or network I/O. */
internal class TtsConfiguration(
    private val store: TtsSettingsStore,
    private val scope: CoroutineScope,
) {
    private val lock = Any()
    private val writes = Mutex()
    private val _settings = MutableStateFlow(TtsSettings())
    val settings = _settings.asStateFlow()
    private val _status = MutableStateFlow(TtsPersistence.LOADING)
    val status = _status.asStateFlow()
    private var debounce: Job? = null
    private var revision = 0L

    // A request for A must not commit after switching to B, even if A has been reselected.
    data class Snapshot(val value: TtsSettings, val revision: Long, val route: SpeechRoute? = null)
    fun snapshot() = synchronized(lock) { Snapshot(_settings.value, revision) }
    fun current(snapshot: Snapshot) = synchronized(lock) { revision == snapshot.revision } && snapshot.route?.current() != false

    init {
        load()
    }

    private fun load() {
        scope.launch {
            try {
                val loaded = store.load()
                synchronized(lock) {
                    _settings.value = loaded
                    revision++
                    _status.value = TtsPersistence.READY
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _status.value = TtsPersistence.READ_ERROR
            }
        }
    }

    fun retry() {
        when {
            _status.compareAndSet(TtsPersistence.READ_ERROR, TtsPersistence.LOADING) -> load()
            _status.value == TtsPersistence.SAVE_ERROR -> scope.launch { persist() }
        }
    }

    fun update(transform: (TtsSettings) -> TtsSettings) {
        synchronized(lock) {
            if (!editable()) return
            val previous = _settings.value
            val next = transform(previous)
            if (previous == next) return
            applyLocked(previous, next)
            debounce = scope.launch {
                delay(250)
                // A later keystroke can cancel the debounce, never a write already in progress.
                scope.launch { persist() }
            }
        }
    }

    private fun applyLocked(previous: TtsSettings, value: TtsSettings): TtsSettings {
        val next = value.copy(
            local = checkedConnection(previous.local, value.local),
            voxcpm2 = checkedConnection(previous.voxcpm2, value.voxcpm2),
        )
        if (previous.provider != next.provider || previous.enabled != next.enabled ||
            previous.conn().baseUrl != next.conn().baseUrl || previous.conn().apiKey != next.conn().apiKey
        ) revision++
        _settings.value = next
        debounce?.cancel()
        return next
    }

    /** RPC writes share the UI writer. Acknowledgement means the snapshot reached storage. */
    suspend fun edit(transform: (TtsSettings) -> TtsSettings): TtsSettings = writes.withLock {
        val (previous, next) = synchronized(lock) {
            if (!editable()) throw TtsException(TtsErrorKind.SETTINGS)
            val old = _settings.value
            old to applyLocked(old, transform(old))
        }
        withContext(NonCancellable) {
            try {
                store.save(next)
                _status.value = TtsPersistence.READY
                next
            } catch (_: Exception) {
                synchronized(lock) {
                    if (_settings.value === next) {
                        revision++
                        _settings.value = previous
                    }
                    _status.value = TtsPersistence.SAVE_ERROR
                }
                throw TtsException(TtsErrorKind.SETTINGS)
            }
        }
    }

    private fun checkedConnection(old: TtsProviderConn, next: TtsProviderConn): TtsProviderConn = when {
        normalizeTtsBaseUrl(old.baseUrl) != normalizeTtsBaseUrl(next.baseUrl) ->
            next.disconnected().copy(apiKey = "")
        old.apiKey != next.apiKey -> next.disconnected()
        else -> next
    }

    suspend fun reportConnection(snapshot: Snapshot, voices: List<String>?): Boolean {
        synchronized(lock) {
            if (!editable() || !current(snapshot)) return false
            debounce?.cancel()
            _settings.value = _settings.value.withConn { conn ->
                if (voices == null) conn.disconnected() else conn.copy(
                    voices = voices,
                    voiceProvider = snapshot.route?.cacheId.orEmpty(),
                    connected = true,
                    connectedBaseUrl = normalizeTtsBaseUrl(conn.baseUrl),
                    previewVoice = resolveTtsVoice(conn.previewVoice, voices) ?: voices.firstOrNull().orEmpty(),
                )
            }
        }
        return persist() && current(snapshot)
    }

    private fun editable() = _status.value == TtsPersistence.READY || _status.value == TtsPersistence.SAVE_ERROR

    private suspend fun persist(): Boolean = writes.withLock {
        try {
            store.save(_settings.value)
            _status.value = TtsPersistence.READY
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            _status.value = TtsPersistence.SAVE_ERROR
            false
        }
    }
}
