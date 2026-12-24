package app.tellev.core.tts

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 串行 TTS 合成队列：后台逐条 FIFO 去重，手动点播排在当前生成之后优先，转圈状态准确。 */
@OptIn(ExperimentalCoroutinesApi::class)
class TtsSynthesisQueueTest {

    @Test
    fun backgroundTasksRunInOrderAndDedupeSameKey() = runTest {
        val queue = TtsSynthesisQueue(backgroundScope)
        val order = mutableListOf<String>()
        queue.prefetch("a") { order += "a"; File("a.wav") }
        queue.prefetch("a") { order += "a-dup"; File("a2.wav") }
        queue.prefetch("b") { order += "b"; File("b.wav") }
        runCurrent()
        assertEquals(listOf("a", "b"), order)
    }

    @Test
    fun interactiveWaitsBehindCurrentAndBeforeWaitingBackground() = runTest {
        val queue = TtsSynthesisQueue(backgroundScope)
        val gate = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        queue.prefetch("bg1", displayKey = "voice-1") {
            order += "bg1"
            gate.await()
            File("bg1.wav")
        }
        queue.prefetch("bg2", displayKey = "voice-2") { order += "bg2"; File("bg2.wav") }
        runCurrent()
        assertEquals(listOf("bg1"), order)
        // 正在生成的那条转圈；后台还在排队的不转圈。
        assertEquals("voice-1", queue.state.value.activeKey)
        assertTrue(queue.state.value.isSpinning("voice-1"))
        assertFalse(queue.state.value.isSpinning("voice-2"))

        val manual = async { queue.runInteractive("user", displayKey = "voice-user") { order += "user"; File("user.wav") } }
        runCurrent()
        // 不打断正在生成的 bg1；用户点播排在它后面、bg2 之前，等待期间就转圈。
        assertEquals(listOf("bg1"), order)
        assertTrue(queue.state.value.isSpinning("voice-user"))
        assertTrue("voice-user" in queue.state.value.pendingInteractiveKeys)
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf("bg1", "user", "bg2"), order)
        assertEquals("user.wav", manual.await().name)
        assertEquals(null, queue.state.value.activeKey)
        assertTrue(queue.state.value.pendingInteractiveKeys.isEmpty())
    }

    @Test
    fun interactiveSameKeyJoinsRunningBackgroundTask() = runTest {
        val queue = TtsSynthesisQueue(backgroundScope)
        val gate = CompletableDeferred<Unit>()
        var runs = 0
        queue.prefetch("k") { runs++; gate.await(); File("auto.wav") }
        runCurrent()

        val manual = async { queue.runInteractive("k") { runs++; File("manual.wav") } }
        runCurrent()
        // 同 key 在途：复用它，不重复跑 block，也不打断它。
        assertEquals(1, runs)
        assertFalse(manual.isCompleted)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, runs)
        assertEquals("auto.wav", manual.await().name)
    }

    @Test
    fun interactivePromotesPendingBackgroundTaskOfSameKey() = runTest {
        val queue = TtsSynthesisQueue(backgroundScope)
        val gate = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        queue.prefetch("bg1") {
            order += "bg1"
            gate.await()
            File("bg1.wav")
        }
        queue.prefetch("k") { order += "k-auto"; File("k.wav") }
        queue.prefetch("bg2") { order += "bg2"; File("bg2.wav") }
        runCurrent()
        assertEquals(listOf("bg1"), order)

        val manual = async { queue.runInteractive("k") { order += "k-manual"; File("k-manual.wav") } }
        runCurrent()
        // 排队中的后台任务 k 被手动点中：提到高优队、等待期间转圈，但仍等 bg1 跑完再轮到它。
        assertEquals(listOf("bg1"), order)
        assertTrue(queue.state.value.isSpinning("k"))
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf("bg1", "k-auto", "bg2"), order)
        assertEquals("k.wav", manual.await().name)
    }

    @Test
    fun cancelledInteractiveTaskIsDroppedWithoutRequeue() = runTest {
        val queue = TtsSynthesisQueue(backgroundScope)
        val never = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        val manual = async {
            queue.runInteractive("user") {
                order += "user-start"
                never.await()
                order += "user-done"
                File("user.wav")
            }
        }
        runCurrent()
        assertEquals(listOf("user-start"), order)

        manual.cancel()
        runCurrent()
        never.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("user-start"), order)
    }

    @Test
    fun cancelledQueuedInteractiveStopsSpinningAndNeverRuns() = runTest {
        val queue = TtsSynthesisQueue(backgroundScope)
        val gate = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        queue.prefetch("bg") {
            order += "bg"
            gate.await()
            File("bg.wav")
        }
        runCurrent()
        val manual = async { queue.runInteractive("user", displayKey = "voice-user") { order += "user"; File("user.wav") } }
        runCurrent()
        assertTrue(queue.state.value.isSpinning("voice-user"))

        manual.cancel()
        runCurrent()
        assertFalse(queue.state.value.isSpinning("voice-user"))
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("bg"), order)
    }
}