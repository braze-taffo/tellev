package app.tellev.core.plugin

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * One FIFO per plugin. A storage transaction occupies one place even when it removes
 * hundreds of messages. A slow listener only needs the latest cumulative stream text.
 * Live notifications are bounded and never back-pressure a commit or the UI thread.
 */
internal class PluginEventQueue(scope: CoroutineScope) {
    private class Item(val deltaSession: String?, val deliver: suspend () -> Unit)
    private val pending = ArrayDeque<Item>()
    private val signal = Channel<Unit>(Channel.CONFLATED)

    init {
        scope.launch {
            for (tick in signal) {
                while (true) {
                    val next = synchronized(pending) { pending.removeFirstOrNull() } ?: break
                    next.deliver()
                }
            }
        }
    }

    fun enqueue(deltaSession: String?, deliver: suspend () -> Unit) {
        synchronized(pending) {
            if (deltaSession != null && pending.lastOrNull()?.deltaSession == deltaSession) pending.removeLast()
            if (pending.size >= 128) {
                if (deltaSession != null) return
                val delta = pending.indexOfFirst { it.deltaSession != null }
                pending.removeAt(if (delta >= 0) delta else 0)
            }
            pending.addLast(Item(deltaSession, deliver))
        }
        signal.trySend(Unit)
    }
}
