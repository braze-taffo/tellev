package app.tellev.feature.chat

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StreamingTextPublisherTest {
    @Test fun `tiny transport chunks coalesce without losing the last body or reasoning chunk`() = runTest {
        val values = mutableListOf<Pair<String, String>>()
        val publisher = StreamingTextPublisher(this) { text, reasoning -> values += text to reasoning }
        publisher.append("", "thought")
        assertEquals("" to "thought", values.last())
        publisher.append("first", "")
        assertEquals("first" to "thought", values.last())
        repeat(1000) { publisher.append("x", "y") }
        assertEquals(2, values.size)
        advanceTimeBy(80)
        runCurrent()
        assertEquals("first" + "x".repeat(1000), values.last().first)
        assertEquals("thought" + "y".repeat(1000), values.last().second)
        publisher.append("tail", "")
        publisher.flush() // stopGeneration must persist even this not-yet-displayed tail.
        assertTrue(values.last().first.endsWith("tail"))
        publisher.close()
        val size = values.size
        publisher.append("late", "late")
        advanceUntilIdle()
        assertEquals(size, values.size)
    }

    @Test fun `completion cancels pending UI publication`() = runTest {
        var calls = 0
        val publisher = StreamingTextPublisher(this) { _, _ -> calls++ }
        publisher.append("a", "")
        publisher.append("b", "")
        publisher.close()
        advanceUntilIdle()
        assertEquals(1, calls)
    }
}
