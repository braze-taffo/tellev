package app.tellev.core.tts

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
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
    data class Snapshot(val value: TtsSettings, val revision: Long)
    fun snapshot() = synchronized(lock) { Snapshot(_settings.value, revision) }
    fun current(snapshot: Snapshot) = synchronized(lock) { revision == snapshot.revision }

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
            var next = transform(previous)
            if (previous == next) return
            next = next.copy(
                local = checkedConnection(previous.local, next.local),
                voxcpm2 = checkedConnection(previous.voxcpm2, next.voxcpm2),
            )
            if (previous.provider != next.provider || previous.enabled != next.enabled ||
                previous.conn().baseUrl != next.conn().baseUrl || previous.conn().apiKey != next.conn().apiKey
            ) revision++
            _settings.value = next
            debounce?.cancel()
            debounce = scope.launch {
                delay(250)
                // A later keystroke can cancel the debounce, never a write already in progress.
                scope.launch { persist() }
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
            if (!editable() || revision != snapshot.revision) return false
            debounce?.cancel()
            _settings.value = _settings.value.withConn { conn ->
                if (voices == null) conn.disconnected() else conn.copy(
                    voices = voices,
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
