package app.tellev.feature.chat

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Confined to the generation/UI coroutine; transport deltas are never dropped. */
internal class StreamingTextPublisher(
    private val scope: CoroutineScope,
    private val intervalMs: Long = 80,
    private val publish: (String, String) -> Unit,
) {
    private val text = StringBuilder()
    private val reasoning = StringBuilder()
    private var pending: Job? = null
    private var closed = false

    fun append(body: String, thoughts: String) {
        if (closed || (body.isEmpty() && thoughts.isEmpty())) return
        val firstChannel = (body.isNotEmpty() && text.isEmpty()) || (thoughts.isNotEmpty() && reasoning.isEmpty())
        text.append(body)
        reasoning.append(thoughts)
        if (firstChannel) flush()
        if (pending == null) pending = scope.launch {
            delay(intervalMs)
            pending = null
            if (!closed) publish(text.toString(), reasoning.toString())
        }
    }

    fun flush() {
        if (closed) return
        pending?.cancel()
        pending = null
        publish(text.toString(), reasoning.toString())
    }

    fun close() {
        closed = true
        pending?.cancel()
        pending = null
    }
}
