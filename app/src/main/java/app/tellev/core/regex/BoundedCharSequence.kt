package app.tellev.core.regex

import java.util.concurrent.ExecutionException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

internal class RegexBudgetExceeded : RuntimeException("Regex execution budget exceeded")

internal class BoundedCharSequence(
    private val delegate: CharSequence,
    private val deadlineNanos: Long,
    private val steps: StepCounter = StepCounter(),
) : CharSequence {
    class StepCounter(var count: Int = 0)

    override val length: Int get() = delegate.length

    override fun get(index: Int): Char {
        if ((steps.count++ and 255) == 0) checkBudget()
        return delegate[index]
    }

    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence =
        BoundedCharSequence(delegate.subSequence(startIndex, endIndex), deadlineNanos, steps)

    override fun toString(): String = delegate.toString()

    fun checkBudget() {
        if (Thread.currentThread().isInterrupted || deadlineNanos - System.nanoTime() <= 0) {
            throw RegexBudgetExceeded()
        }
    }
}

internal object RegexExecutionBudget {
    private val usesNativeMatcher = System.getProperty("java.vm.name") == "Dalvik"
    // Android's ICU matcher copies the input to a String. Bound the caller's
    // wait and keep timed-out native calls in a fixed pool with no backlog.
    private val nativeWorkers by lazy {
        ThreadPoolExecutor(0, 2, 30L, TimeUnit.SECONDS, SynchronousQueue()) { task ->
            Thread(task, "Tellev regex").apply { isDaemon = true }
        }
    }

    fun <T> match(input: String, budgetMs: Long, block: (BoundedCharSequence) -> T): T {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budgetMs)
        val bounded = BoundedCharSequence(input, deadline)
        fun evaluate(): T {
            bounded.checkBudget()
            return block(bounded).also { bounded.checkBudget() }
        }
        if (!usesNativeMatcher) return evaluate()

        bounded.checkBudget()
        val task = try {
            nativeWorkers.submit<T> { evaluate() }
        } catch (_: RejectedExecutionException) {
            throw RegexBudgetExceeded()
        }
        return try {
            task.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)
        } catch (_: TimeoutException) {
            task.cancel(true)
            throw RegexBudgetExceeded()
        } catch (_: InterruptedException) {
            task.cancel(true)
            Thread.currentThread().interrupt()
            throw RegexBudgetExceeded()
        } catch (error: ExecutionException) {
            throw error.cause ?: error
        }
    }
}
