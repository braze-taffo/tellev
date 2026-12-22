package app.tellev.core.plugin

import app.tellev.core.plugin.PluginPlatformConstants.Services
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal object PluginRpcTimeout {
    const val DEFAULT_MS = 30_000L
    // One summary or vector request may itself take longer than a normal RPC.
    const val MEMORY_IDLE_MS = 5 * 60_000L

    fun isMemoryBatch(service: String, params: JsonObject) = when (service) {
        Services.MEMORY_RECORD -> true
        Services.MEMORY_MANAGE -> when ((params["action"] as? JsonPrimitive)?.content?.lowercase()) {
            "rebuild", "retry", "resume", "rebuild_vectors" -> true
            else -> false
        }
        else -> false
    }

    /** Only a stalled batch times out. The worker remains a child of the original call. */
    suspend fun <T : Any> watchProgress(
        timeoutMs: Long,
        onProgress: ((String) -> Unit)?,
        onTimeout: () -> Nothing,
        work: suspend ((String) -> Unit) -> T,
    ): T = coroutineScope {
        val stages = Channel<String>(Channel.CONFLATED)
        try {
            val worker = async { work { stage -> if (stage.isNotBlank()) stages.trySend(stage) } }
            do {
                val done = withTimeoutOrNull<Boolean>(timeoutMs) {
                    select<Boolean> {
                        stages.onReceive { stage ->
                            onProgress?.invoke(stage)
                            false
                        }
                        worker.onJoin { true }
                    }
                } ?: onTimeout()
            } while (!done)
            worker.await()
        } finally {
            stages.cancel()
        }
    }
}
