package app.tellev.core.plugin

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.ConcurrentHashMap

/**
 * Non-replaceable host operations. A service binding never substitutes a plugin for a
 * file picker, permission check or credential dialog. Native and JS callers use the
 * same action policy, including all ancestors of a delegated call.
 */
internal class HostCapabilities(private val hub: PluginHub) {
    private data class Operation(
        val permissions: (JsonObject) -> Set<PluginPermission>,
        val handler: ServiceRpcHandler,
        val stream: ServiceStreamHandler?,
    )

    private val operations = ConcurrentHashMap<String, Operation>()
    fun has(name: String) = name in operations.keys

    fun register(name: String, permissions: (JsonObject) -> Set<PluginPermission>, handler: ServiceRpcHandler, stream: ServiceStreamHandler? = null) {
        require(name.startsWith("host.") && name.length > 5)
        check(operations.putIfAbsent(name, Operation(permissions, handler, stream)) == null) { "Duplicate capability: $name" }
    }

    suspend fun call(
        caller: String, service: String, params: JsonObject, sessionId: String?,
        callChain: List<String>, callerChain: List<String>, timeoutMs: Long,
    ): JsonElement = invoke(caller, service, params, sessionId, callChain, callerChain, timeoutMs) { op, ctx, _ ->
        op.handler(ctx, params)
    }

    fun stream(
        caller: String, service: String, params: JsonObject, sessionId: String?,
        callChain: List<String>, callerChain: List<String>, timeoutMs: Long,
    ): Flow<PluginStreamChunk> = channelFlow {
        invoke(caller, service, params, sessionId, callChain, callerChain, timeoutMs) { op, ctx, verify ->
            val start = op.stream ?: throw PluginServiceNotFoundException(service, caller)
            start(ctx, params).collect {
                verify()
                send(it)
            }
        }
    }

    private suspend fun <T : Any> invoke(
        caller: String, service: String, params: JsonObject, sessionId: String?,
        callChain: List<String>, callerChain: List<String>, timeoutMs: Long,
        block: suspend (Operation, PluginCallContext, () -> Unit) -> T,
    ): T {
        val operation = operations[service] ?: throw PluginServiceNotFoundException(service, caller)
        // A sync/response service legitimately calls back into host.wechat to read or patch
        // the same session. Distinguish its validated operation, while keeping true cycles bounded.
        val action = if (service == PluginPlatformConstants.Services.HOST_WECHAT) {
            (params["action"] as? JsonPrimitive)?.content?.takeIf { it.matches(Regex("[a-zA-Z.]{1,40}")) }
        } else null
        val hop = "${PluginPermissionStore.HOST_SYSTEM_CALLER}:$service" + action?.let { "#$it" }.orEmpty()
        if (hop in callChain || callChain.size >= 32) throw PluginCircularDependencyException(callChain + hop)
        val participants = (callerChain + caller).distinct().filterNot { it == PluginPermissionStore.HOST_SYSTEM_CALLER }
        val required = try {
            operation.permissions(params) + PluginPermission.SERVICE_CALL
        } catch (invalid: IllegalArgumentException) {
            throw PluginException("INVALID_PARAMS", service, invalid)
        }
        val context = PluginCallContext(caller, service, sessionId, callChain + hop, participants, timeoutMs)
        fun checkAccess() {
            for (id in participants) {
                if (!hub.isPluginEnabled(id)) throw PluginException("PLUGIN_DISABLED", id)
                for (permission in required) hub.permissionStore.requirePermission(id, permission)
            }
        }
        return withTimeoutOrNull(timeoutMs) {
            hub.calls.protect(participants, ::checkAccess) {
                withContext(Dispatchers.IO) {
                    checkAccess()
                    try {
                        block(operation, context, ::checkAccess)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (rejected: PluginException) {
                        throw rejected
                    } catch (invalid: IllegalArgumentException) {
                        throw PluginException("INVALID_PARAMS", service, invalid)
                    } catch (failure: Exception) {
                        // Never echo local paths, raw provider responses or secrets across the bridge.
                        throw PluginException("HOST_ERROR", service, failure)
                    }
                }
            }
        } ?: throw PluginTimeoutException(service, timeoutMs)
    }
}

/** Re-check the operation on revocation. Disabling a plugin cancels both sides of an RPC. */
internal class ActivePluginCalls {
    private class Revoked(val id: String) : CancellationException("Plugin access changed: $id")
    private class Invocation(val ids: Collection<String>, val job: Job, val check: () -> Unit)
    private val active = ConcurrentHashMap.newKeySet<Invocation>()

    fun profileChanged(switched: Boolean, disabled: Set<String>) {
        for (call in active) {
            if (switched || call.ids.any { it in disabled } || runCatching { call.check() }.isFailure) {
                call.job.cancel(Revoked("profile"))
            }
        }
    }

    fun invalidate(id: String, disabled: Boolean) {
        for (invocation in active) {
            if (id !in invocation.ids) continue
            if (disabled || runCatching { invocation.check() }.isFailure) {
                invocation.job.cancel(Revoked(id))
            }
        }
    }

    suspend fun <T> protect(ids: Collection<String>, check: () -> Unit, block: suspend () -> T): T = try {
        coroutineScope {
            val invocation = Invocation(ids, currentCoroutineContext().job, check)
            active.add(invocation)
            try {
                check()
                currentCoroutineContext().ensureActive()
                val result = block()
                currentCoroutineContext().ensureActive()
                check()
                result
            } finally {
                active.remove(invocation)
            }
        }
    } catch (e: Revoked) {
        // Reject the JS promise on revocation. Ordinary caller cancellation still propagates.
        throw PluginException("ACCESS_CHANGED", "Access changed: ${e.id}", e)
    }
}
