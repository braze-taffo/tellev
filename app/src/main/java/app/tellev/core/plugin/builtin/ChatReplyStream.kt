package app.tellev.core.plugin.builtin

import app.tellev.core.plugin.PluginCallContext
import app.tellev.core.plugin.PluginException
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginPlatformConstants.Services.CHAT_ENGINE
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/** The UI owns only the preview. The engine owns the receipt and any explicit storage writes. */
internal class ChatReplyStream(
    val sessionId: String,
    val generation: Long,
    private val render: (String, String) -> Unit,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ChatReplyStream> {
        private const val MAX_CHARS = 2 * 1024 * 1024
    }

    class Stopped : CancellationException("Conversation preview closed")

    private val active = AtomicReference<Job?>()

    fun stop(): Boolean {
        val job = active.get() ?: return false
        job.cancel(Stopped())
        return true
    }

    /** No stream handler means the existing RPC stays in charge. Never retry a failed stream as an RPC. */
    suspend fun runIfSupported(
        hub: PluginHub, caller: String, request: JsonObject, upstream: PluginCallContext?,
    ): JsonObject? {
        val provider = hub.resolveProviderId(CHAT_ENGINE, caller) ?: return null
        if (hub.resolveProviderId(CHAT_ENGINE, caller, requireStreaming = true) != provider) return null
        return coroutineScope {
            val job = coroutineContext.job
            if (!active.compareAndSet(null, job)) throw PluginException("BUSY", CHAT_ENGINE)
            val body = StringBuilder()
            val reasoning = StringBuilder()
            var receipt: JsonObject? = null
            // Conflate screen refreshes only. The final burst must still appear if the provider then waits.
            val updates = Channel<Unit>(Channel.CONFLATED)
            val painter = launch {
                try {
                    for (pending in updates) {
                        val (text, thoughts) = synchronized(body) { body.toString() to reasoning.toString() }
                        render(text, thoughts)
                        delay(32L)
                    }
                } catch (stop: Stopped) {
                    job.cancel(stop)
                }
            }
            try {
                render("", "")
                hub.stream(
                    caller, CHAT_ENGINE, request, sessionId, upstream?.callChain.orEmpty(), upstream?.callerChain.orEmpty(),
                    explicitProviderPluginId = provider,
                ).collect { part ->
                    if (receipt != null) throw PluginException("INVALID_RESPONSE", CHAT_ENGINE)
                    if (part.type == "error" || part.error != null) throw PluginException(
                        "STREAM_ERROR", part.error?.take(512) ?: CHAT_ENGINE,
                    )
                    if (part.type == "delta" || part.type == "reasoning") {
                        if (part.text.length > MAX_CHARS - body.length - reasoning.length) {
                            throw PluginException("PAYLOAD_TOO_LARGE", CHAT_ENGINE)
                        }
                        synchronized(body) { (if (part.type == "delta") body else reasoning).append(part.text) }
                        updates.trySend(Unit)
                    }
                    if (part.done || part.type == "done") receipt = part.data
                }
                receipt ?: throw PluginException("INVALID_RESPONSE", CHAT_ENGINE)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: PluginException) {
                throw failure
            } catch (failure: Exception) {
                throw PluginException("STREAM_ERROR", CHAT_ENGINE, failure)
            } finally {
                painter.cancel()
                updates.close()
                active.compareAndSet(job, null)
            }
        }
    }
}
