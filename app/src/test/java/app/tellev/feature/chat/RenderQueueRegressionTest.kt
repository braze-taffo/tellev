package app.tellev.feature.chat

import app.tellev.core.model.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.atomic.AtomicBoolean

class RenderQueueRegressionTest {
    @Test fun `cancelled streaming renders leave at most the newest queued runnable`() = runBlocking {
        val workers = ChatMessageRenderCache.javaClass.getDeclaredField("workers").apply { isAccessible = true }
            .get(ChatMessageRenderCache) as ThreadPoolExecutor
        val release = AtomicBoolean(false)
        val started = java.util.concurrent.CountDownLatch(2)
        fun input(id: String) = RenderInputs(MessageReasoning.Parts(id), MessageRole.Character, null, null, "U", 0, true)
        try {
            val blockers = (1..2).map { async {
                val id = "blocked-${UUID.randomUUID()}"
                ChatMessageRenderCache.computeStateAndAwait(input(id), id) {
                    started.countDown()
                    while (!release.get()) try { Thread.sleep(10) } catch (_: InterruptedException) { }
                    listOf(TavernRenderSegment.Text(id))
                }
            } }
            withTimeout(30_000) { while (started.count > 0) delay(10) }
            blockers.forEach { assertEquals(MessageRenderPhase.Degraded, it.await().phase) }
            val group = "stream-${UUID.randomUUID()}"
            val pending = (1..40).map { n ->
                async {
                    try { ChatMessageRenderCache.computeStateAndAwait(input("$group-$n"), group) {
                        listOf(TavernRenderSegment.Text("$n"))
                    } } catch (_: CancellationException) { null }
                }.also { delay(10) }
            }
            assertTrue("Queue retained superseded work: ${workers.queue.size}", workers.queue.size <= 1)
            release.set(true)
            pending.forEach { it.await() }
        } finally { release.set(true) }
    }
}
