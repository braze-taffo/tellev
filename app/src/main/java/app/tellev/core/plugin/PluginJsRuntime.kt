package app.tellev.core.plugin

import com.whl.quickjs.wrapper.JSCallFunction
import com.whl.quickjs.wrapper.QuickJSContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.Executors
import kotlin.io.path.readText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * 独立 JS 插件逻辑运行时抽象，支持替换底层引擎。
 */
interface PluginJsInstance {
    val pluginId: String
    suspend fun activate()
    suspend fun invokeUiAction(actionId: String, payload: JsonObject): PluginUiActionResult
    suspend fun deactivate()
}

interface PluginJsRuntimeFactory {
    fun createInstance(
        manifest: PluginManifest,
        installDir: Path,
        hub: PluginHub,
        uiNavigator: PluginUiNavigator,
        logger: (level: String, pluginId: String, message: String) -> Unit,
    ): PluginJsInstance
}

/**
 * 宿主向插件暴露的受控页面导航回调（用于 `ctx.ui.open(...)`）。
 */
fun interface PluginUiNavigator {
    fun openPluginPage(pluginId: String, pagePath: String, params: JsonObject)
}

/**
 * 底层单线程 JS 引擎句柄抽象（解耦 Android 16KB 对齐 QuickJS 与 JVM 单测 QuickJS 绑定）。
 */
interface JsEngineHandle {
    fun bindFunction(name: String, fn: (Array<Any?>) -> Any?)
    fun evaluate(script: String)
    fun memoryUsedBytes(): Long = -1L
    fun destroy()
}

fun interface JsEngineProvider {
    fun create(pluginId: String, memoryLimitBytes: Long): JsEngineHandle
}

/** Android 端默认引擎提供者：基于 16KB 页对齐的 `wang.harlon.quickjs:wrapper-android`，启用真实 32MB 内存上限与 1MB 栈上限。 */
object AndroidQuickJsEngineProvider : JsEngineProvider {
    @Volatile
    private var loaded = false

    private fun ensureLoaded() {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            runCatching {
                Class.forName("com.whl.quickjs.android.QuickJSLoader").getMethod("init").invoke(null)
            }
            loaded = true
        }
    }

    override fun create(pluginId: String, memoryLimitBytes: Long): JsEngineHandle {
        ensureLoaded()
        val ctx = QuickJSContext.create()
        ctx.setMemoryLimit(memoryLimitBytes.coerceIn(1024L * 1024L, Int.MAX_VALUE.toLong()).toInt())
        ctx.setMaxStackSize(1024 * 1024)
        return object : JsEngineHandle {
            override fun bindFunction(name: String, fn: (Array<Any?>) -> Any?) {
                ctx.globalObject.setProperty(name, JSCallFunction { rawArgs ->
                    val arr: Array<Any?> = rawArgs ?: emptyArray()
                    val res = fn(arr)
                    if (res === Unit) null else res
                })
            }

            override fun evaluate(script: String) {
                ctx.evaluate(script)
            }

            override fun memoryUsedBytes(): Long = runCatching { ctx.memoryUsedSize }.getOrDefault(-1L)

            override fun destroy() {
                ctx.destroy()
            }
        }
    }
}

/**
 * 基于 QuickJS 的独立轻量 JS 插件运行环境。
 */
class QuickJsPluginRuntimeFactory(
    private val memoryLimitBytes: Long = 32L * 1024L * 1024L,
    private val engineProvider: JsEngineProvider = AndroidQuickJsEngineProvider,
) : PluginJsRuntimeFactory {
    override fun createInstance(
        manifest: PluginManifest,
        installDir: Path,
        hub: PluginHub,
        uiNavigator: PluginUiNavigator,
        logger: (level: String, pluginId: String, message: String) -> Unit,
    ): PluginJsInstance = QuickJsPluginInstance(
        manifest = manifest,
        installDir = installDir,
        hub = hub,
        uiNavigator = uiNavigator,
        logger = logger,
        memoryLimitBytes = memoryLimitBytes,
        engineProvider = engineProvider,
    )
}

private class QuickJsPluginInstance(
    private val manifest: PluginManifest,
    private val installDir: Path,
    private val hub: PluginHub,
    private val uiNavigator: PluginUiNavigator,
    private val logger: (level: String, pluginId: String, message: String) -> Unit,
    private val memoryLimitBytes: Long,
    private val engineProvider: JsEngineProvider,
) : PluginJsInstance {

    override val pluginId: String = manifest.id

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val jsExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "tellev-qjs-$pluginId").apply { isDaemon = true }
    }
    private val jsDispatcher = jsExecutor.asCoroutineDispatcher()
    private val subscriptions = ConcurrentHashMap<String, PluginDisposable>()
    private val pendingJsCallbacks = ConcurrentHashMap<String, CompletableDeferred<String>>()
    // QuickJS executes a turn (and drains its Promise jobs) on one serial dispatcher.
    // Carry its host-owned identity into each asynchronous bridge reply. Other pending
    // handlers on this same instance may have unrelated callers, grants and sessions.
    private inner class Invocation(val id: String, val ctx: PluginCallContext) {
        val children = SupervisorJob(pluginScope.coroutineContext[Job])
        init { delegations[id] = this }
        fun finish() {
            delegations.remove(id, this)
            children.cancel()
        }
    }
    private val executing = ThreadLocal<Invocation?>()
    private val delegations = ConcurrentHashMap<String, Invocation>()

    private fun currentInvocation(): Invocation? = executing.get()?.also {
        if (!it.children.isActive || delegations[it.id] !== it) throw PluginException("CALL_CLOSED", it.ctx.serviceName)
    }

    /** The bridge must return immediately to QuickJS. Cancel its work with the initiating handler. */
    private fun request(origin: Invocation?, id: String, block: suspend CoroutineScope.() -> Unit): Job {
        val owner = pluginScope
        val identity = executing.asContextElement(origin)
        val job = owner.launch(if (origin == null) identity else origin.children + identity, block = block)
        job.invokeOnCompletion { failure ->
            if (failure is CancellationException && !closed) {
                owner.launch(identity) {
                    invokeJsFireAndForget("__tellev_drop_request", JsonPrimitive(id).toString())
                }
            }
        }
        return job
    }

    private val activeProvidedStreams = ConcurrentHashMap<String, ProducerScope<PluginStreamChunk>>()
    private val activeConsumedStreams = ConcurrentHashMap<String, Job>()
    private val callSeq = AtomicInteger(0)

    @Volatile
    private var quickJs: JsEngineHandle? = null

    @Volatile
    private var closed = false

    private val pluginScope: CoroutineScope get() = hub.scopeFor(pluginId).coroutineScope

    private fun evalAndDrain(engine: JsEngineHandle, script: String) {
        engine.evaluate(script)
    }

    override suspend fun activate() {
        val entryRel = manifest.main ?: return
        val entryFile = installDir.resolve(entryRel).normalize()
        require(entryFile.startsWith(installDir.normalize()) && Files.isRegularFile(entryFile)) {
            "插件逻辑入口不存在或越界: $entryRel"
        }
        val pluginSource = entryFile.readText()
        val manifestJson = json.encodeToString(PluginManifest.serializer(), manifest)

        withContext(jsDispatcher) {
            val engine = engineProvider.create(pluginId, memoryLimitBytes)
            quickJs = engine

            bindHostFunctions(engine)
            evalAndDrain(engine, buildSdkBootstrapScript(manifestJson))
            // 将插件源码包装在隔离模块闭包内，同时兼容 module.exports / activate(ctx) / 顶层脚本三种风格
            val wrapped = """
                (function() {
                  const module = { exports: {} };
                  const exports = module.exports;
                  const ctx = globalThis.__tellevCtx;
                  $pluginSource
                  globalThis.__tellevExports = module.exports;
                  if (typeof activate === 'function' && typeof module.exports.activate !== 'function') {
                    globalThis.__tellevExports.activate = activate;
                  }
                  if (typeof deactivate === 'function' && typeof module.exports.deactivate !== 'function') {
                    globalThis.__tellevExports.deactivate = deactivate;
                  }
                })();
            """.trimIndent()
            evalAndDrain(engine, wrapped)
        }

        // 注册通用 UI 动作代理，将声明式按钮/菜单点击转发给 JS
        hub.registerUiActionHandler(pluginId) { actionId, payload ->
            invokeUiAction(actionId, payload)
        }

        // 触发插件的 activate(ctx)（支持同步或 async Promise）
        invokeJsAsync(
            callName = "__tellev_run_activate",
            argsJson = "{}",
            timeoutMs = 15_000L,
        )
    }

    override suspend fun invokeUiAction(actionId: String, payload: JsonObject): PluginUiActionResult {
        if (closed || quickJs == null) return PluginUiActionResult(handled = false)
        val req = buildJsonObject {
            put("actionId", actionId)
            put("payload", payload)
        }
        val raw = invokeJsAsync("__tellev_invoke_ui_action", json.encodeToString(JsonObject.serializer(), req), 15_000L)
        if (raw.isBlank() || raw == "null") return PluginUiActionResult(handled = false)
        return runCatching {
            json.decodeFromString(PluginUiActionResult.serializer(), raw)
        }.getOrElse {
            PluginUiActionResult(handled = true, data = runCatching { json.parseToJsonElement(raw) }.getOrNull())
        }
    }

    override suspend fun deactivate() {
        if (closed) return
        closed = true
        activeConsumedStreams.values.forEach { it.cancel() }
        activeConsumedStreams.clear()
        activeProvidedStreams.values.forEach { it.close() }
        activeProvidedStreams.clear()
        delegations.values.forEach { it.finish() }
        subscriptions.values.forEach { it.dispose() }
        subscriptions.clear()

        val engine = quickJs
        if (engine != null) {
            runCatching {
                withTimeout(2_000L) {
                    invokeJsAsync("__tellev_run_deactivate", "{}", 2_000L)
                }
            }
            pendingJsCallbacks.values.forEach {
                it.completeExceptionally(PluginException("PLUGIN_DISPOSED", "插件 $pluginId 已停用"))
            }
            pendingJsCallbacks.clear()
            withContext(jsDispatcher) {
                runCatching { engine.destroy() }
            }
            quickJs = null
        }
        runCatching { jsDispatcher.close() }
        runCatching { jsExecutor.shutdownNow() }
    }

    private fun JsEngineHandle.bindFn(name: String, fn: (Array<Any?>) -> Any?) {
        bindFunction(name, fn)
    }

    private fun bindHostFunctions(engine: JsEngineHandle) {
        // 1. JS 完成异步回调时将结果传回 Kotlin
        engine.bindFn("__host_resolve_callback") { args ->
            val callId = args.getOrNull(0)?.toString().orEmpty()
            val ok = args.getOrNull(1) as? Boolean ?: false
            val payload = args.getOrNull(2)?.toString().orEmpty()
            val deferred = pendingJsCallbacks.remove(callId)
            if (deferred != null) {
                if (ok) {
                    deferred.complete(payload)
                } else {
                    deferred.completeExceptionally(PluginException("JS_ERROR", payload.ifBlank { "JS 执行出错" }))
                }
            }
            Unit
        }

        engine.bindFn("__host_report_progress") { args ->
            val callId = args.getOrNull(0) as? String ?: return@bindFn Unit
            val stage = args.getOrNull(1) as? String ?: return@bindFn Unit
            if (callId in pendingJsCallbacks.keys) {
                delegations[callId]?.ctx?.reportProgress?.invoke(stage.take(256))
            }
            Unit
        }

        // 2. 注册 RPC 服务到 PluginHub
        engine.bindFn("__host_provide_service") { args ->
            val serviceName = args.getOrNull(0)?.toString().orEmpty()
            val description = args.getOrNull(1)?.toString().orEmpty()
            require(serviceName.isNotBlank()) { "服务名不能为空" }
            hub.provideService(pluginId, serviceName, description) { callCtx, params ->
                val envelope = buildJsonObject {
                    put("serviceName", serviceName)
                    put("params", params)
                    put("reportsProgress", callCtx.reportProgress != null)
                    put(
                        "callCtx",
                        buildJsonObject {
                            put("callerPluginId", callCtx.callerPluginId)
                            put("serviceName", callCtx.serviceName)
                            callCtx.callToken?.let { put("callToken", it) }
                            put("sessionId", callCtx.sessionId ?: "")
                            put("callChain", buildJsonArray { callCtx.callChain.forEach { add(JsonPrimitive(it)) } })
                            put("callerChain", buildJsonArray { callCtx.callerChain.forEach { add(JsonPrimitive(it)) } })
                        },
                    )
                }
                val resultJson = invokeJsAsync(
                    "__tellev_invoke_service",
                    json.encodeToString(JsonObject.serializer(), envelope),
                    callCtx.timeoutMs, callCtx,
                )
                if (resultJson.isBlank()) JsonNull else json.parseToJsonElement(resultJson)
            }
            Unit
        }

        // 3. 注册流式服务到 PluginHub
        engine.bindFn("__host_provide_stream") { args ->
            val serviceName = args.getOrNull(0)?.toString().orEmpty()
            val description = args.getOrNull(1)?.toString().orEmpty()
            require(serviceName.isNotBlank()) { "流式服务名不能为空" }
            hub.provideStreamService(pluginId, serviceName, description) { callCtx, params ->
                callbackFlow {
                    val streamId = "ps-${callSeq.incrementAndGet()}-${UUID.randomUUID().toString().take(8)}"
                    activeProvidedStreams[streamId] = this
                    val envelope = buildJsonObject {
                        put("streamId", streamId)
                        put("serviceName", serviceName)
                        put("params", params)
                        put(
                            "callCtx",
                            buildJsonObject {
                                put("callerPluginId", callCtx.callerPluginId)
                                put("sessionId", callCtx.sessionId ?: "")
                                put("callChain", buildJsonArray { callCtx.callChain.forEach { add(JsonPrimitive(it)) } })
                                put("callerChain", buildJsonArray { callCtx.callerChain.forEach { add(JsonPrimitive(it)) } })
                            },
                        )
                    }
                    val invocation = Invocation(streamId, callCtx)
                    val origin = executing.asContextElement(invocation)
                    val startJob = pluginScope.launch(origin) {
                        try {
                            invokeJsFireAndForget(
                                "__tellev_start_provided_stream",
                                json.encodeToString(JsonObject.serializer(), envelope),
                            )
                        } catch (e: Throwable) {
                            activeProvidedStreams.remove(streamId)
                            close(e)
                        }
                    }
                    awaitClose {
                        startJob.cancel()
                        invocation.finish()
                        activeProvidedStreams.remove(streamId)
                        if (!closed) {
                            pluginScope.launch(origin) {
                                runCatching {
                                    invokeJsFireAndForget(
                                        "__tellev_cancel_provided_stream",
                                        json.encodeToString(
                                            JsonObject.serializer(),
                                            buildJsonObject { put("streamId", streamId) },
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }.buffer(256)
            }
            Unit
        }

        engine.bindFn("__host_stream_emit") { args ->
            val streamId = args.getOrNull(0)?.toString().orEmpty()
            val chunkJson = args.getOrNull(1)?.toString().orEmpty()
            val producer = activeProvidedStreams[streamId] ?: return@bindFn Unit
            val obj = runCatching { json.parseToJsonElement(chunkJson).jsonObject }.getOrNull()
            val chunk = if (obj != null) {
                PluginStreamChunk(
                    type = obj["type"]?.jsonPrimitive?.contentOrNull ?: "delta",
                    text = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    progress = obj["progress"]?.jsonPrimitive?.floatOrNull,
                    data = (obj["data"] as? JsonObject) ?: JsonObject(emptyMap()),
                    error = obj["error"]?.jsonPrimitive?.contentOrNull,
                    done = obj["done"]?.jsonPrimitive?.booleanOrNull == true,
                )
            } else {
                PluginStreamChunk(type = "delta", text = chunkJson)
            }
            // A synchronous JS burst cannot suspend the interpreter. Never report a truncated stream as complete.
            if (producer.trySend(chunk).isFailure) {
                activeProvidedStreams.remove(streamId)
                producer.close(PluginException("STREAM_OVERFLOW", "Stream consumer is too slow"))
                return@bindFn Unit
            }
            if (chunk.done || chunk.type == "done") {
                activeProvidedStreams.remove(streamId)
                producer.close()
            }
            Unit
        }

        engine.bindFn("__host_stream_close") { args ->
            val streamId = args.getOrNull(0)?.toString().orEmpty()
            val errorMsg = args.getOrNull(1)?.toString().orEmpty()
            val producer = activeProvidedStreams.remove(streamId) ?: return@bindFn Unit
            if (errorMsg.isNotBlank()) {
                producer.trySend(PluginStreamChunk(type = "error", error = errorMsg, done = true))
                producer.close(PluginException("STREAM_ERROR", errorMsg))
            } else {
                producer.close()
            }
            Unit
        }

        // 4. 非阻塞 Event-Loop Turn 异步 RPC（绝不占住 QuickJS evaluate，彻底支持任意深度 A->B->A 重入与上游调用链权限传递！）
        engine.bindFn("__host_call_service_start") { args ->
            val reqId = args.getOrNull(0)?.toString().orEmpty()
            val serviceName = args.getOrNull(1)?.toString().orEmpty()
            val paramsJson = args.getOrNull(2)?.toString().orEmpty().ifBlank { "{}" }
            val timeoutMs = (args.getOrNull(3) as? Number)?.toLong()
            val wantsProgress = args.getOrNull(7) == true
            val sessionId = args.getOrNull(4)?.toString()?.takeIf { it.isNotBlank() }
            val callChainRaw = args.getOrNull(5)?.toString().orEmpty()
            val callerChainRaw = args.getOrNull(6)?.toString().orEmpty()
            val origin = currentInvocation()
            val (callChain, callerChain) = upstream(origin?.ctx, callChainRaw, callerChainRaw)
            // Delegation comes from the runtime's live invocation, never from a JS-supplied hop list.
            val engineCall = origin?.ctx?.takeIf { it.serviceName == PluginPlatformConstants.Services.CHAT_ENGINE }
            val params = runCatching { json.parseToJsonElement(paramsJson).jsonObject }
                .getOrElse { JsonObject(emptyMap()) }
            request(origin, reqId) {
                try {
                    // The JS executor is serial. Queue each update before resolving the same request.
                    val applying = serviceName == PluginPlatformConstants.Services.HOST_CONVERSATION &&
                        params["action"] == JsonPrimitive("apply")
                    if (applying && (engineCall == null || (sessionId != null && sessionId != engineCall.sessionId))) {
                        throw PluginException("PERMISSION_DENIED", "chat.engine")
                    }
                    val progress: ((String) -> Unit)? = if (!wantsProgress) null else { stage ->
                        launch(jsDispatcher) {
                            val update = buildJsonObject {
                                put("id", reqId)
                                put("stage", stage.take(256))
                            }
                            invokeJsFireAndForget("__tellev_host_progress", update.toString())
                        }
                    }
                    val result = hub.call(
                        callerPluginId = pluginId,
                        serviceName = serviceName,
                        params = params,
                        sessionId = if (applying) engineCall?.sessionId else inheritedSession(origin?.ctx, serviceName, sessionId),
                        callChain = callChain,
                        callerChain = callerChain,
                        timeoutMs = timeoutMs,
                        onProgress = progress,
                    )
                    val raw = json.encodeToString(JsonElement.serializer(), result)
                    resolveHostRequestInJs(reqId, true, raw)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Throwable) {
                    resolveHostRequestInJs(reqId, false, e.message ?: "服务调用失败", (e as? PluginException)?.code)
                }
            }
            Unit
        }

        // 5. 消费流式服务（支持取消与上游调用链权限传递）
        engine.bindFn("__host_consume_stream_start") { args ->
            val consumerStreamId = args.getOrNull(0)?.toString().orEmpty()
            val serviceName = args.getOrNull(1)?.toString().orEmpty()
            val paramsJson = args.getOrNull(2)?.toString().orEmpty().ifBlank { "{}" }
            val sessionId = args.getOrNull(3)?.toString()?.takeIf { it.isNotBlank() }
            val origin = currentInvocation()
            val (callChain, callerChain) = upstream(
                origin?.ctx, args.getOrNull(4)?.toString().orEmpty(), args.getOrNull(5)?.toString().orEmpty(),
            )
            val params = runCatching { json.parseToJsonElement(paramsJson).jsonObject }
                .getOrElse { JsonObject(emptyMap()) }

            val job = request(origin, consumerStreamId) {
                try {
                    hub.stream(
                        callerPluginId = pluginId,
                        serviceName = serviceName,
                        params = params,
                        sessionId = inheritedSession(origin?.ctx, serviceName, sessionId),
                        callChain = callChain,
                        callerChain = callerChain,
                    ).collect { chunk ->
                        val payload = buildJsonObject {
                            put("streamId", consumerStreamId)
                            put("chunk", json.parseToJsonElement(json.encodeToString(PluginStreamChunk.serializer(), chunk)))
                        }
                        invokeJsFireAndForget(
                            "__tellev_consumed_stream_chunk",
                            json.encodeToString(JsonObject.serializer(), payload),
                        )
                    }
                    invokeJsFireAndForget(
                        "__tellev_consumed_stream_done",
                        json.encodeToString(
                            JsonObject.serializer(),
                            buildJsonObject { put("streamId", consumerStreamId) },
                        ),
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Throwable) {
                    invokeJsFireAndForget(
                        "__tellev_consumed_stream_error",
                        json.encodeToString(
                            JsonObject.serializer(),
                            buildJsonObject {
                                put("streamId", consumerStreamId)
                                put("error", e.message ?: "流式调用失败")
                            },
                        ),
                    )
                }
            }
            activeConsumedStreams[consumerStreamId] = job
            job.invokeOnCompletion { activeConsumedStreams.remove(consumerStreamId, job) }
            Unit
        }

        engine.bindFn("__host_consume_stream_cancel") { args ->
            val consumerStreamId = args.getOrNull(0)?.toString().orEmpty()
            activeConsumedStreams.remove(consumerStreamId)?.cancel()
            Unit
        }

        // 6. 事件订阅与发布
        engine.bindFn("__host_on_event") { args ->
            val eventName = args.getOrNull(0)?.toString().orEmpty()
            val listenerId = args.getOrNull(1)?.toString().orEmpty()
            subscriptions[listenerId] = hub.on(pluginId, eventName, listenerId) { event ->
                val envelope = buildJsonObject {
                    put("listenerId", listenerId)
                    put("event", json.parseToJsonElement(json.encodeToString(PluginEvent.serializer(), event)))
                }
                invokeJsAsync(
                    "__tellev_dispatch_event",
                    json.encodeToString(JsonObject.serializer(), envelope),
                    10_000L,
                )
            }
            Unit
        }

        engine.bindFn("__host_off_event") { args ->
            subscriptions.remove(args.getOrNull(0)?.toString().orEmpty())?.dispose()
            Unit
        }
        engine.bindFn("__host_emit_event_start") { args ->
            val reqId = args.getOrNull(0)?.toString().orEmpty()
            val eventName = args.getOrNull(1)?.toString().orEmpty()
            val payloadJson = args.getOrNull(2)?.toString().orEmpty().ifBlank { "{}" }
            val sessionId = args.getOrNull(3)?.toString()?.takeIf { it.isNotBlank() }
            val payload = runCatching { json.parseToJsonElement(payloadJson).jsonObject }
                .getOrElse { JsonObject(emptyMap()) }
            val origin = currentInvocation()
            request(origin, reqId) {
                try {
                    hub.emit(pluginId, eventName, payload, sessionId)
                    resolveHostRequestInJs(reqId, true, "\"ok\"")
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Throwable) {
                    resolveHostRequestInJs(reqId, false, e.message ?: "事件发布失败", (e as? PluginException)?.code)
                }
            }
            Unit
        }

        // 7. 处理管线 Pipeline 注册
        engine.bindFn("__host_register_pipeline") { args ->
            val stage = args.getOrNull(0)?.toString().orEmpty()
            if (stage !in PluginPlatformConstants.PipelineStages.all) throw PluginException("UNKNOWN_STAGE", stage)
            val priority = (args.getOrNull(1) as? Number)?.toInt() ?: 100
            val handlerId = args.getOrNull(2)?.toString().orEmpty()
            hub.registerPipeline(pluginId, stage, priority, handlerId) { payload ->
                val envelope = buildJsonObject {
                    put("handlerId", handlerId)
                    put("payload", payload)
                }
                val resultJson = invokeJsAsync(
                    "__tellev_invoke_pipeline",
                    json.encodeToString(JsonObject.serializer(), envelope),
                    15_000L,
                )
                runCatching { json.parseToJsonElement(resultJson).jsonObject }.getOrElse { payload }
            }
            Unit
        }

        // 8. 私有隔离存储 / 会话存储 / 配置存储
        engine.bindFn("__host_storage_get") { args ->
            val key = args.getOrNull(0)?.toString().orEmpty()
            val value = hub.storageManager.get(pluginId, key)
            value?.let { json.encodeToString(JsonElement.serializer(), it) } ?: ""
        }
        engine.bindFn("__host_storage_set") { args ->
            val key = args.getOrNull(0)?.toString().orEmpty()
            val raw = args.getOrNull(1)?.toString().orEmpty()
            val elem = runCatching { json.parseToJsonElement(raw) }.getOrElse { JsonPrimitive(raw) }
            hub.storageManager.set(pluginId, key, elem)
            Unit
        }
        engine.bindFn("__host_storage_remove") { args ->
            val key = args.getOrNull(0)?.toString().orEmpty()
            hub.storageManager.remove(pluginId, key)
        }
        engine.bindFn("__host_storage_keys") { _ ->
            val keys = hub.storageManager.listKeys(pluginId)
            json.encodeToString(JsonArray.serializer(), buildJsonArray { keys.forEach { add(JsonPrimitive(it)) } })
        }
        engine.bindFn("__host_storage_session_get") { args ->
            val sessionId = args.getOrNull(0)?.toString().orEmpty()
            val key = args.getOrNull(1)?.toString().orEmpty()
            val value = hub.storageManager.getSessionValue(pluginId, sessionId, key)
            value?.let { json.encodeToString(JsonElement.serializer(), it) } ?: ""
        }
        engine.bindFn("__host_storage_session_set") { args ->
            val sessionId = args.getOrNull(0)?.toString().orEmpty()
            val key = args.getOrNull(1)?.toString().orEmpty()
            val raw = args.getOrNull(2)?.toString().orEmpty()
            val elem = runCatching { json.parseToJsonElement(raw) }.getOrElse { JsonPrimitive(raw) }
            hub.storageManager.setSessionValue(pluginId, sessionId, key, elem)
            Unit
        }
        engine.bindFn("__host_storage_config_get") { _ ->
            json.encodeToString(JsonObject.serializer(), hub.storageManager.getConfig(pluginId))
        }
        engine.bindFn("__host_storage_config_set") { args ->
            val raw = args.getOrNull(0)?.toString().orEmpty().ifBlank { "{}" }
            val obj = json.parseToJsonElement(raw).jsonObject
            hub.storageManager.setConfig(pluginId, obj)
            Unit
        }

        // 9. UI 插槽、打开独立页、通知横幅
        engine.bindFn("__host_ui_register") { args ->
            val raw = args.getOrNull(0)?.toString().orEmpty()
            val contribution = json.decodeFromString(UiSlotContribution.serializer(), raw)
            val issues = PluginManifestValidator.validateSlot(contribution, manifest, "/ui")
            if (issues.isNotEmpty() || contribution.id.isBlank()) {
                throw PluginException("INVALID_SLOT", issues.firstOrNull()?.message ?: "id")
            }
            if (contribution.action == "open_ui") {
                val rel = contribution.target.ifBlank { manifest.ui.orEmpty() }
                val target = installDir.resolve(rel).normalize()
                if (!target.startsWith(installDir.normalize()) || !Files.isRegularFile(target)) throw PluginException("MISSING_ENTRY", rel)
            }
            hub.registerUiContribution(pluginId, contribution)
            Unit
        }
        engine.bindFn("__host_ui_open") { args ->
            hub.permissionStore.requirePermission(pluginId, PluginPermission.UI_REGISTER)
            val pagePath = args.getOrNull(0)?.toString().orEmpty().ifBlank { manifest.ui.orEmpty() }
            val paramsRaw = args.getOrNull(1)?.toString().orEmpty().ifBlank { "{}" }
            val params = runCatching { json.parseToJsonElement(paramsRaw).jsonObject }.getOrElse { JsonObject(emptyMap()) }
            uiNavigator.openPluginPage(pluginId, pagePath, params)
            Unit
        }
        engine.bindFn("__host_ui_notify") { args ->
            hub.permissionStore.requirePermission(pluginId, PluginPermission.UI_REGISTER)
            val title = args.getOrNull(0)?.toString().orEmpty()
            val body = args.getOrNull(1)?.toString().orEmpty()
            val actionPage = args.getOrNull(2)?.toString()?.takeIf { it.isNotBlank() }
            val sessionId = args.getOrNull(3)?.toString()?.takeIf { it.isNotBlank() }
            hub.postNotification(
                PluginNotification(
                    id = UUID.randomUUID().toString(),
                    pluginId = pluginId,
                    title = title,
                    body = body,
                    actionPage = actionPage,
                    sessionId = sessionId,
                ),
            )
            Unit
        }

        // 10. 权限查询与内容归属注册
        engine.bindFn("__host_permission_check") { args ->
            val wire = args.getOrNull(0)?.toString().orEmpty()
            val perm = PluginPermission.fromWire(wire) ?: return@bindFn false
            hub.permissionStore.isGranted(pluginId, perm)
        }
        engine.bindFn("__host_permission_list") { _ ->
            val granted = hub.permissionStore.getRecord(pluginId).granted.map { it.wireName }
            json.encodeToString(JsonArray.serializer(), buildJsonArray { granted.forEach { add(JsonPrimitive(it)) } })
        }
        engine.bindFn("__host_region_claim") { args ->
            val raw = args.getOrNull(0)?.toString().orEmpty()
            val decl = json.decodeFromString(ContentRegionDeclaration.serializer(), raw)
            hub.claimContentRegion(pluginId, decl)
            Unit
        }

        // 11. 受控资源引用句柄
        engine.bindFn("__host_resource_create") { args ->
            hub.permissionStore.requireCallChainPermission(pluginId, currentInvocation()?.ctx?.callerChain.orEmpty(), PluginPermission.MEDIA)
            val mimeType = args.getOrNull(0)?.toString().orEmpty().ifBlank { "application/octet-stream" }
            val textOrBase64 = args.getOrNull(1)?.toString().orEmpty()
            val isBase64 = args.getOrNull(2) as? Boolean ?: false
            val fileName = args.getOrNull(3)?.toString().orEmpty()
            val bytes = if (isBase64) Base64.getDecoder().decode(textOrBase64) else textOrBase64.toByteArray(Charsets.UTF_8)
            require(bytes.size <= 32 * 1024 * 1024)
            val desc = hub.resourceRegistry.registerBytes(pluginId, mimeType, bytes, fileName)
            json.encodeToString(PluginResourceDescriptor.serializer(), desc)
        }
        engine.bindFn("__host_resource_grant") { args ->
            hub.permissionStore.requireCallChainPermission(pluginId, currentInvocation()?.ctx?.callerChain.orEmpty(), PluginPermission.MEDIA)
            val handle = args.getOrNull(0)?.toString().orEmpty()
            val targetPluginId = args.getOrNull(1)?.toString().orEmpty()
            hub.resourceRegistry.grantRead(handle, pluginId, targetPluginId)
        }
        engine.bindFn("__host_resource_read_text") { args ->
            hub.permissionStore.requireCallChainPermission(pluginId, currentInvocation()?.ctx?.callerChain.orEmpty(), PluginPermission.MEDIA)
            val handle = args.getOrNull(0)?.toString().orEmpty()
            val (_, path) = hub.resourceRegistry.resolveForRead(pluginId, handle)
            path.readText()
        }

        // 12. 服务发现与日志
        engine.bindFn("__host_services_list") { _ ->
            val list = hub.listAllServices()
            json.encodeToString(
                JsonArray.serializer(),
                buildJsonArray {
                    for (item in list) {
                        add(json.parseToJsonElement(json.encodeToString(RegisteredServiceInfo.serializer(), item)))
                    }
                },
            )
        }
        engine.bindFn("__host_services_has") { args ->
            val serviceName = args.getOrNull(0)?.toString().orEmpty()
            hub.hasService(serviceName)
        }
        engine.bindFn("__host_log") { args ->
            val level = args.getOrNull(0)?.toString().orEmpty().ifBlank { "info" }
            val msg = args.getOrNull(1)?.toString().orEmpty()
            logger(level, pluginId, msg)
            Unit
        }
    }

    private fun inheritedSession(parent: PluginCallContext?, service: String, explicit: String?): String? {
        val session = parent?.sessionId?.takeIf(String::isNotBlank)
        if (service.startsWith("social.wechat.") || service.startsWith("memory.") ||
            service == PluginPlatformConstants.Services.CHAT_SESSION_CURRENT ||
            service == PluginPlatformConstants.Services.CHAT_HISTORY ||
            service == PluginPlatformConstants.Services.CHARACTER_CURRENT ||
            service == PluginPlatformConstants.Services.HOST_WECHAT ||
            service == PluginPlatformConstants.Services.HOST_CONVERSATION ||
            service == PluginPlatformConstants.Services.CHAT_ENGINE || service == PluginPlatformConstants.Services.CHAT_SEND ||
            service == PluginPlatformConstants.Services.MEDIA_LIBRARY || service == PluginPlatformConstants.Services.HOST_GALLERY
        ) {
            if (session != null && explicit != null && session != explicit) {
                throw PluginException("STALE_SESSION", "sessionId")
            }
        }
        return explicit ?: session
    }

    // Options supplied by JS may add restrictions, never drop an upstream hop.
    private fun upstream(parent: PluginCallContext?, hops: String, callers: String): Pair<List<String>, List<String>> {
        return (parent?.callChain.orEmpty() + parseStringList(hops)).distinct() to
            (parent?.callerChain.orEmpty() + parseStringList(callers)).distinct()
    }

    private fun parseStringList(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = json.parseToJsonElement(raw) as? JsonArray ?: return emptyList()
            arr.mapNotNull { it.jsonPrimitive.contentOrNull }
        }.getOrDefault(emptyList())
    }

    private suspend fun resolveHostRequestInJs(reqId: String, ok: Boolean, payload: String, code: String? = null) {
        val engine = quickJs ?: return
        withContext(jsDispatcher) {
            if (closed) return@withContext
            val escaped = json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(payload))
            val escapedCode = JsonPrimitive(code)
            evalAndDrain(engine, "globalThis.__tellev_resolve_host_req(${JsonPrimitive(reqId)}, $ok, $escaped, $escapedCode);")
        }
    }

    private suspend fun invokeJsAsync(
        callName: String, argsJson: String, timeoutMs: Long, ctx: PluginCallContext? = null,
    ): String {
        val engine = quickJs ?: throw PluginException("NOT_LOADED", "插件 $pluginId 未加载")
        val callId = "cb-${callSeq.incrementAndGet()}"
        val deferred = CompletableDeferred<String>()
        pendingJsCallbacks[callId] = deferred
        val origin = ctx?.let { Invocation(callId, it) }
        try {
            withContext(jsDispatcher + executing.asContextElement(origin)) {
                if (closed && callName != "__tellev_run_deactivate") throw PluginException("PLUGIN_DISPOSED", "插件 $pluginId 已停用")
                val escapedArgs = json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(argsJson))
                evalAndDrain(engine, "globalThis.$callName('$callId', $escapedArgs);")
            }
            // A service invocation already runs inside the hub's deadline. A second timer
            // here would interrupt a progressing JS batch when the first interval ends.
            return if (ctx != null) deferred.await() else withTimeout(timeoutMs) { deferred.await() }
        } finally {
            pendingJsCallbacks.remove(callId)
            origin?.finish()
        }
    }

    private suspend fun invokeJsFireAndForget(callName: String, argsJson: String) {
        val engine = quickJs ?: return
        withContext(jsDispatcher) {
            if (closed) return@withContext
            val escapedArgs = json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(argsJson))
            evalAndDrain(engine, "globalThis.$callName($escapedArgs);")
        }
    }

    private fun buildSdkBootstrapScript(manifestJson: String): String = """
        (function() {
          const manifest = $manifestJson;
          const serviceHandlers = Object.create(null);
          const streamHandlers = Object.create(null);
          const providedStreamSignals = Object.create(null);
          const consumedStreams = Object.create(null);
          const eventHandlers = Object.create(null);
          const pipelineHandlers = Object.create(null);
          const uiActionHandlers = Object.create(null);
          const hostPending = Object.create(null);
          let seq = 0;

          function currentCallChainMeta(explicitCtx) {
            return {
              callChain: Array.isArray(explicitCtx?.callChain) ? explicitCtx.callChain : [],
              callerChain: Array.isArray(explicitCtx?.callerChain) ? explicitCtx.callerChain : []
            };
          }

          globalThis.__tellev_host_progress = function(raw) {
            const update = JSON.parse(raw);
            const pending = hostPending[update.id];
            if (pending && typeof pending.onProgress === 'function') {
              try { pending.onProgress(update.stage); } catch (_) {}
            }
          };

          globalThis.__tellev_drop_request = function(raw) {
            const id = JSON.parse(raw);
            delete hostPending[id];
            delete consumedStreams[id];
          };

          globalThis.__tellev_resolve_host_req = function(reqId, ok, raw, code) {
            const p = hostPending[reqId];
            if (!p) return;
            delete hostPending[reqId];
            if (ok) {
              try { p.resolve(raw ? JSON.parse(raw) : null); } catch (_) { p.resolve(raw); }
            } else {
              p.reject(Object.assign(new Error(raw || 'Host request failed'), {code: code || 'HOST_ERROR'}));
            }
          };

          function finish(callId, ok, value) {
            if (ok) {
              const serialized = value === undefined ? "null" : JSON.stringify(value);
              __host_resolve_callback(callId, true, serialized);
            } else {
              const msg = value && value.message ? String(value.message) : String(value);
              __host_resolve_callback(callId, false, msg);
            }
          }

          function wrapAsync(callId, fn) {
            try {
              const res = fn();
              if (res && typeof res.then === 'function') {
                res.then(
                  (v) => finish(callId, true, v),
                  (err) => finish(callId, false, err)
                );
              } else {
                finish(callId, true, res);
              }
            } catch (err) {
              finish(callId, false, err);
            }
          }

          globalThis.__tellev_run_activate = function(callId) {
            wrapAsync(callId, () => {
              const exp = globalThis.__tellevExports;
              if (exp && typeof exp.activate === 'function') {
                return exp.activate(globalThis.__tellevCtx);
              }
              return true;
            });
          };

          globalThis.__tellev_run_deactivate = function(callId) {
            wrapAsync(callId, () => {
              const exp = globalThis.__tellevExports;
              if (exp && typeof exp.deactivate === 'function') {
                return exp.deactivate();
              }
              return true;
            });
          };

          globalThis.__tellev_invoke_service = function(callId, raw) {
            const req = JSON.parse(raw);
            const cctx = req.callCtx || {};
            if (req.reportsProgress) {
              cctx.reportProgress = stage => __host_report_progress(callId, String(stage).slice(0, 256));
            }
            wrapAsync(callId, () => {
              const handler = serviceHandlers[req.serviceName];
              if (!handler) throw new Error('Service handler not found: ' + req.serviceName);
              return handler(req.params || {}, cctx);
            });
          };

          globalThis.__tellev_start_provided_stream = function(raw) {
            const req = JSON.parse(raw);
            const streamId = req.streamId;
            const handler = streamHandlers[req.serviceName];
            if (!handler) {
              __host_stream_close(streamId, 'Stream handler not found: ' + req.serviceName);
              return;
            }
            const abortListeners = [];
            const signal = {
              aborted: false,
              onAbort(cb) {
                if (typeof cb === 'function') {
                  if (signal.aborted) cb();
                  else abortListeners.push(cb);
                }
              }
            };
            providedStreamSignals[streamId] = {
              abort() {
                if (signal.aborted) return;
                signal.aborted = true;
                while (abortListeners.length) {
                  try { abortListeners.shift()(); } catch (_) {}
                }
              }
            };
            const emitChunk = (chunk) => {
              if (signal.aborted) return;
              const obj = typeof chunk === 'string' ? { type: 'delta', text: chunk } : (chunk || {});
              __host_stream_emit(streamId, JSON.stringify(obj));
            };
            try {
              const res = handler(req.params || {}, emitChunk, signal, req.callCtx || {});
              if (res && typeof res.then === 'function') {
                res.then(
                  () => {
                    delete providedStreamSignals[streamId];
                    __host_stream_close(streamId, '');
                  },
                  (err) => {
                    delete providedStreamSignals[streamId];
                    __host_stream_close(streamId, err && err.message ? err.message : String(err));
                  }
                );
              } else {
                delete providedStreamSignals[streamId];
                __host_stream_close(streamId, '');
              }
            } catch (err) {
              delete providedStreamSignals[streamId];
              __host_stream_close(streamId, err && err.message ? err.message : String(err));
            }
          };

          globalThis.__tellev_cancel_provided_stream = function(raw) {
            const req = JSON.parse(raw);
            const entry = providedStreamSignals[req.streamId];
            if (entry) {
              delete providedStreamSignals[req.streamId];
              entry.abort();
            }
          };

          globalThis.__tellev_consumed_stream_chunk = function(raw) {
            const req = JSON.parse(raw);
            const consumer = consumedStreams[req.streamId];
            if (consumer && typeof consumer.onChunk === 'function') {
              try { consumer.onChunk(req.chunk); } catch (_) {}
            }
          };
          globalThis.__tellev_consumed_stream_done = function(raw) {
            const req = JSON.parse(raw);
            const consumer = consumedStreams[req.streamId];
            delete consumedStreams[req.streamId];
            if (consumer && typeof consumer.onDone === 'function') {
              try { consumer.onDone(); } catch (_) {}
            }
          };
          globalThis.__tellev_consumed_stream_error = function(raw) {
            const req = JSON.parse(raw);
            const consumer = consumedStreams[req.streamId];
            delete consumedStreams[req.streamId];
            if (consumer && typeof consumer.onError === 'function') {
              try { consumer.onError(new Error(req.error || 'Stream error')); } catch (_) {}
            }
          };

          globalThis.__tellev_dispatch_event = function(callId, raw) {
            wrapAsync(callId, () => {
              const req = JSON.parse(raw);
              const handler = eventHandlers[req.listenerId];
              if (!handler) return null;
              return handler(req.event);
            });
          };

          globalThis.__tellev_invoke_pipeline = function(callId, raw) {
            wrapAsync(callId, () => {
              const req = JSON.parse(raw);
              const handler = pipelineHandlers[req.handlerId];
              if (!handler) return req.payload;
              return handler(req.payload || {});
            });
          };

          globalThis.__tellev_invoke_ui_action = function(callId, raw) {
            wrapAsync(callId, () => {
              const req = JSON.parse(raw);
              const handler = uiActionHandlers[req.actionId] || uiActionHandlers['*'];
              if (!handler) return null;
              return handler(req.payload || {}, req.actionId);
            });
          };

          globalThis.__tellevCtx = {
            plugin: {
              id: manifest.id,
              name: manifest.name,
              version: manifest.version,
              manifest: manifest
            },
            provide(serviceName, handler, description) {
              serviceHandlers[serviceName] = handler;
              __host_provide_service(serviceName, description || '');
            },
            provideStream(serviceName, handler, description) {
              streamHandlers[serviceName] = handler;
              __host_provide_stream(serviceName, description || '');
            },
            call(serviceName, params, options) {
              const opts = options || {};
              const timeoutMs = typeof opts.timeoutMs === 'number' ? opts.timeoutMs : null;
              const sessionId = opts.sessionId || '';
              const meta = currentCallChainMeta(opts.callCtx);
              return new Promise((resolve, reject) => {
                const reqId = 'hr-' + (++seq);
                hostPending[reqId] = { resolve, reject, onProgress: opts.onProgress };
                __host_call_service_start(
                  reqId,
                  serviceName,
                  JSON.stringify(params || {}),
                  timeoutMs,
                  sessionId,
                  JSON.stringify(meta.callChain || []),
                  JSON.stringify(meta.callerChain || []),
                  typeof opts.onProgress === 'function'
                );
              });
            },
            stream(serviceName, params, callbacks, options) {
              const opts = options || {};
              const sid = 'cs-' + (++seq);
              const meta = currentCallChainMeta(opts.callCtx);
              consumedStreams[sid] = callbacks || {};
              __host_consume_stream_start(
                sid,
                serviceName,
                JSON.stringify(params || {}),
                opts.sessionId || '',
                JSON.stringify(meta.callChain || []),
                JSON.stringify(meta.callerChain || [])
              );
              return {
                cancel() {
                  delete consumedStreams[sid];
                  __host_consume_stream_cancel(sid);
                }
              };
            },
            on(eventName, handler) {
              const lid = 'ev-' + (++seq);
              eventHandlers[lid] = handler;
              __host_on_event(eventName, lid);
              return () => {
                delete eventHandlers[lid];
                __host_off_event(lid);
              };
            },
            emit(eventName, payload, options) {
              const opts = options || {};
              return new Promise((resolve, reject) => {
                const reqId = 'he-' + (++seq);
                hostPending[reqId] = { resolve, reject };
                __host_emit_event_start(reqId, eventName, JSON.stringify(payload || {}), opts.sessionId || '');
              });
            },
            pipeline: {
              register(stage, priorityOrHandler, maybeHandler) {
                let priority = 100;
                let handler = maybeHandler;
                if (typeof priorityOrHandler === 'function') {
                  handler = priorityOrHandler;
                } else if (typeof priorityOrHandler === 'number') {
                  priority = priorityOrHandler;
                } else if (priorityOrHandler && typeof priorityOrHandler.priority === 'number') {
                  priority = priorityOrHandler.priority;
                }
                if (typeof handler !== 'function') throw new TypeError('Expected a pipeline handler');
                const hid = 'pl-' + (++seq);
                pipelineHandlers[hid] = handler;
                __host_register_pipeline(stage, priority, hid);
              }
            },
            storage: {
              get(key) {
                const raw = __host_storage_get(String(key));
                return raw ? JSON.parse(raw) : null;
              },
              set(key, value) {
                __host_storage_set(String(key), JSON.stringify(value));
              },
              remove(key) {
                return Boolean(__host_storage_remove(String(key)));
              },
              keys() {
                return JSON.parse(__host_storage_keys() || '[]');
              },
              config: {
                get() { return JSON.parse(__host_storage_config_get() || '{}'); },
                set(cfg) { __host_storage_config_set(JSON.stringify(cfg || {})); }
              },
              session(sessionId) {
                return {
                  get(key) {
                    const raw = __host_storage_session_get(String(sessionId), String(key));
                    return raw ? JSON.parse(raw) : null;
                  },
                  set(key, value) {
                    __host_storage_session_set(String(sessionId), String(key), JSON.stringify(value));
                  }
                };
              }
            },
            ui: {
              register(descriptor) {
                __host_ui_register(JSON.stringify(descriptor));
              },
              onAction(actionId, handler) {
                uiActionHandlers[actionId] = handler;
              },
              open(pagePath, params) {
                __host_ui_open(pagePath || '', JSON.stringify(params || {}));
              },
              notify(title, body, opts) {
                const o = opts || {};
                __host_ui_notify(String(title || ''), String(body || ''), o.actionPage || '', o.sessionId || '');
              }
            },
            permissions: {
              check(perm) { return Boolean(__host_permission_check(String(perm))); },
              list() { return JSON.parse(__host_permission_list() || '[]'); }
            },
            regions: {
              claim(spec) { __host_region_claim(JSON.stringify(spec)); }
            },
            resources: {
              create(mimeType, content, opts) {
                const o = opts || {};
                return JSON.parse(__host_resource_create(String(mimeType), String(content || ''), Boolean(o.base64), String(o.fileName || '')));
              },
              grant(handle, targetPluginId) {
                return Boolean(__host_resource_grant(String(handle), String(targetPluginId)));
              },
              readText(handle) {
                return String(__host_resource_read_text(String(handle)));
              }
            },
            services: {
              list() { return JSON.parse(__host_services_list() || '[]'); },
              has(name) { return Boolean(__host_services_has(String(name))); }
            },
            log: {
              info(msg) { __host_log('info', String(msg)); },
              warn(msg) { __host_log('warn', String(msg)); },
              error(msg) { __host_log('error', String(msg)); }
            }
          };
        })();
    """.trimIndent()
}
