package app.tellev.core.plugin.builtin

import app.tellev.core.plugin.PluginCallContext
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginPlatformConstants.Services.MEMORY_RECORD
import java.util.concurrent.ConcurrentHashMap
import java.util.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A delayed write retains the initiating plugin's authority, not a permanent system identity. */
internal class MemoryFlush {
    private val pending = ConcurrentHashMap<String, Job>()

    fun schedule(scope: CoroutineScope, hub: PluginHub, provider: String, ctx: PluginCallContext, sessionId: String) {
        val caller = ctx.callerPluginId
        val parents = ctx.callerChain
        val profile = hub.profileStore.activeProfile().id
        val job = scope.launch(start = CoroutineStart.LAZY) {
            delay(60_000L)
            if (hub.profileStore.activeProfile().id != profile ||
                hub.resolveProviderId(MEMORY_RECORD, caller) != provider
            ) return@launch
            try {
                hub.call(
                    caller, MEMORY_RECORD, buildJsonObject { put("sessionId", sessionId); put("flushIdle", true) },
                    sessionId = sessionId, callerChain = parents, explicitProviderPluginId = provider,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // Generation is already complete. Do not expose conversation data or restart under another caller.
                Logger.getLogger("Tellev.Memory").warning("Deferred recording failed: " + failure.javaClass.simpleName)
            }
        }
        pending.put(sessionId, job)?.cancel()
        job.invokeOnCompletion { pending.remove(sessionId, job) }
        job.start()
    }

    fun cancel(sessionId: String) {
        pending.remove(sessionId)?.cancel()
    }

    fun close() {
        pending.values.forEach { it.cancel() }
        pending.clear()
    }
}
