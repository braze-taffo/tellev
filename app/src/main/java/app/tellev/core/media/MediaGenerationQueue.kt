package app.tellev.core.media

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext

/**
 * Serial generation queue (plugin `enqueueComfyJob`): jobs run strictly one at a time and a
 * failed job never blocks the next one. Submissions are non-suspending (unbounded channel).
 */
class MediaGenerationQueue(scope: CoroutineScope) {

    private val tasks = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    private val worker: Job = scope.launch {
        for (task in tasks) {
            try {
                task()
            } catch (e: CancellationException) {
                // A cancelled inner task (e.g. per-job timeout) must not kill the loop;
                // only rethrow when the worker itself is being cancelled.
                kotlin.coroutines.coroutineContext.ensureActive()
            } catch (_: Exception) {
                // Job isolation: a failed generation must not kill the worker loop.
            }
        }
    }

    fun submit(task: suspend () -> Unit) {
        tasks.trySend(task)
    }

    val isRunning: Boolean get() = worker.isActive
}
