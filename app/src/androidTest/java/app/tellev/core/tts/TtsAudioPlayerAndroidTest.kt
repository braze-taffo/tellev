package app.tellev.core.tts

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class TtsAudioPlayerAndroidTest {
    /** A short silent PCM clip exercises MediaPlayer without a microphone, network or user audio. */
    private fun clip(): File {
        val dataSize = 16_000
        val pcm = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + dataSize).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(8_000).putInt(16_000)
            .putShort(2).putShort(16).put("data".toByteArray()).putInt(dataSize)
        val root = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        return File.createTempFile("preview-", ".wav", root).also { it.writeBytes(pcm.array()) }
    }

    @Test fun stoppedSynthesisCannotReplaceANewerPreviewUsingTheSameKey(): Unit = runBlocking {
        val audio = clip()
        val player = TtsAudioPlayer()
        val old = CompletableDeferred<Unit>()
        val fresh = CompletableDeferred<Unit>()
        val settled = CompletableDeferred<Unit>()
        val failure = CompletableDeferred<Throwable>()
        try {
            withTimeout(15_000) {
                withContext(Dispatchers.Main) {
                    player.play("preview", {
                        try {
                            withContext(NonCancellable) { old.await() }
                            error("late synthesis failure")
                        } finally {
                            settled.complete(Unit)
                        }
                    }, { failure.complete(it) })
                    player.stop()
                    player.play("preview", { fresh.await(); audio }, { failure.complete(it) })
                    old.complete(Unit)
                }
                settled.await()
                withContext(Dispatchers.Main) {
                    assertFalse(failure.isCompleted)
                    assertEquals(TtsPlaybackState("preview", TtsPlayPhase.SYNTHESIZING), player.state.value)
                    fresh.complete(Unit)
                }
                player.state.first { it.phase == TtsPlayPhase.PLAYING }
                assertEquals("preview", player.state.value.key)
                player.state.first { it.phase == TtsPlayPhase.IDLE }
                assertNull(player.state.value.key)
                assertFalse(failure.isCompleted)
            }
        } finally {
            old.complete(Unit)
            fresh.complete(Unit)
            withContext(Dispatchers.Main) { player.stop() }
            audio.delete()
        }
    }

    @Test fun cancelledQueueReleasesThePreviewSlot() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val player = TtsAudioPlayer()
            player.play("cancel", { throw CancellationException("queue cleared") }, { fail(it.message) })
            assertEquals(TtsPlaybackState(), player.state.value)
        }
    }
}
