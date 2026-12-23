package app.tellev.core.tts

import android.media.AudioAttributes
import android.media.MediaPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

enum class TtsPlayPhase { IDLE, SYNTHESIZING, PLAYING }

/**
 * Which playback slot owns the player: [key] identifies the UI item (a settings preview, one
 * chat voice bubble, one call line) and [phase] lets that item render a spinner / wave animation
 * while every other item shows its idle icon.
 */
data class TtsPlaybackState(
    val key: String? = null,
    val phase: TtsPlayPhase = TtsPlayPhase.IDLE,
)

/**
 * Single shared playback controller: [play] cancels the previous synthesis/playback, runs the
 * suspend [synthesize] lambda (usually a cache hit), then plays the returned WAV file with
 * MediaPlayer. Clicking the same item again while it is playing restarts it; clicking while it
 * is still synthesizing is ignored. [onError] is invoked on the main thread.
 */
class TtsAudioPlayer {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(TtsPlaybackState())
    val state: StateFlow<TtsPlaybackState> = _state.asStateFlow()

    private var job: Job? = null
    private var player: MediaPlayer? = null

    fun play(key: String, synthesize: suspend () -> File, onError: (Throwable) -> Unit) {
        val current = _state.value
        if (current.key == key && current.phase == TtsPlayPhase.SYNTHESIZING) return
        job?.cancel()
        releasePlayer()
        _state.value = TtsPlaybackState(key, TtsPlayPhase.SYNTHESIZING)
        job = scope.launch {
            val file = try {
                synthesize()
            } catch (e: CancellationException) {
                // Queue cancellation can also originate inside synthesis. A replaced
                // job must not reset another preview, even when both use the same key.
                if (isActive) _state.value = TtsPlaybackState()
                throw e
            } catch (e: Exception) {
                if (isActive && _state.value.key == key && _state.value.phase == TtsPlayPhase.SYNTHESIZING) {
                    _state.value = TtsPlaybackState()
                    onError(e)
                }
                return@launch
            }
            if (!isActive || _state.value.key != key || _state.value.phase != TtsPlayPhase.SYNTHESIZING) return@launch
            startPlayback(key, file, onError)
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        releasePlayer()
        _state.value = TtsPlaybackState()
    }

    private fun startPlayback(key: String, file: File, onError: (Throwable) -> Unit) {
        releasePlayer()
        val mp = MediaPlayer()
        player = mp
        try {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .build(),
            )
            mp.setDataSource(file.absolutePath)
            mp.setOnPreparedListener { prepared ->
                if (player !== prepared) return@setOnPreparedListener
                _state.value = TtsPlaybackState(key, TtsPlayPhase.PLAYING)
                runCatching { prepared.start() }.onFailure { failPlayback(prepared, it, onError) }
            }
            mp.setOnCompletionListener { finished ->
                if (player === finished) {
                    releasePlayer()
                    _state.value = TtsPlaybackState()
                }
            }
            mp.setOnErrorListener { failed, what, extra ->
                if (player === failed) {
                    releasePlayer()
                    _state.value = TtsPlaybackState()
                    onError(IllegalStateException("MediaPlayer error $what/$extra"))
                }
                true
            }
            mp.prepareAsync()
        } catch (e: Throwable) {
            if (player === mp) releasePlayer()
            _state.value = TtsPlaybackState()
            onError(e)
        }
    }

    private fun failPlayback(mp: MediaPlayer, error: Throwable, onError: (Throwable) -> Unit) {
        if (player === mp) {
            releasePlayer()
            _state.value = TtsPlaybackState()
        }
        onError(error)
    }

    private fun releasePlayer() {
        val mp = player ?: return
        player = null
        runCatching {
            mp.setOnPreparedListener(null)
            mp.setOnCompletionListener(null)
            mp.setOnErrorListener(null)
            mp.reset()
            mp.release()
        }
    }
}