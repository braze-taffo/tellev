package app.tellev.feature.chat

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

private const val DESCRIPTOR = "app.tellev.message-render"
private const val HELLO = IBinder.FIRST_CALL_TRANSACTION
private const val RENDER = HELLO + 1
private const val PREPARE = RENDER + 1
private const val ENVIRONMENT_CACHE_BYTES = 4L * 1024 * 1024
private val renderJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }
private val segmentSerializer = ListSerializer(TavernRenderSegment.serializer())
private val renderId = Regex("[a-f0-9-]{36}")

@kotlinx.serialization.Serializable
private data class RenderEnvelope(val environment: String, val parts: app.tellev.core.model.MessageReasoning.Parts)

/** Preserve UTF-16 code units, including a surrogate split between provider deltas. */
internal object RenderPacket {
    private const val SEGMENTS_JSON = 0
    private const val FRONTEND_HTML = 1

    // A standalone frontend may be several MiB of JS and CSS. Send the
    // segment type in the Binder reply and its UTF-16 source verbatim, so
    // JSON escaping and parsing do not consume the regex execution budget.
    fun writeResult(file: File, segments: List<TavernRenderSegment>): Int {
        val frontend = segments.singleOrNull() as? TavernRenderSegment.Frontend
        if (frontend != null) {
            write(file, frontend.html)
            return FRONTEND_HTML
        }
        write(file, renderJson.encodeToString(segmentSerializer, segments))
        return SEGMENTS_JSON
    }

    fun readResult(file: File, format: Int): List<TavernRenderSegment> = when (format) {
        FRONTEND_HTML -> listOf(TavernRenderSegment.Frontend(read(file)))
        SEGMENTS_JSON -> renderJson.decodeFromString(segmentSerializer, read(file))
        else -> error("Unknown render result format: $format")
    }

    fun write(file: File, value: String) {
        file.outputStream().use { output ->
            val buffer = ByteArray(16 * 1024)
            var cursor = 0
            while (cursor < value.length) {
                val count = minOf(buffer.size / 2, value.length - cursor)
                for (index in 0 until count) {
                    val code = value[cursor + index].code
                    buffer[index * 2] = (code ushr 8).toByte()
                    buffer[index * 2 + 1] = code.toByte()
                }
                output.write(buffer, 0, count * 2)
                cursor += count
            }
        }
    }
    fun read(file: File): String {
        val bytes = file.readBytes()
        require(bytes.size % 2 == 0) { "Incomplete render packet" }
        return String(CharArray(bytes.size / 2) { index ->
            (((bytes[index * 2].toInt() and 255) shl 8) or (bytes[index * 2 + 1].toInt() and 255)).toChar()
        })
    }
}

internal class RenderCancellation {
    @Volatile private var cancelled = false
    fun cancel() { cancelled = true }
    fun checkActive() {
        if (cancelled || Thread.currentThread().isInterrupted) {
            throw InterruptedException("Display work cancelled")
        }
    }
}

/** Same regex engine, isolated address space: a stuck native matcher can be stopped. */
class MessageRenderService : Service() {
    private val environments = LinkedHashMap<String, Pair<Long, RenderInputs>>(4, .75f, true)
    // The client serializes preparation and execution with executionLock.
    // An oversized environment is for this render only, never an LRU entry.
    @Volatile private var prepared: Pair<String, RenderInputs>? = null

    private fun loadEnvironment(directory: File, id: String): RenderInputs = synchronized(environments) {
        environments[id]?.let { return it.second }
        val file = File(directory, "$id.env")
        val model = renderJson.decodeFromString(RenderInputs.serializer(), RenderPacket.read(file))
        val size = file.length()
        if (size > ENVIRONMENT_CACHE_BYTES) return model
        environments[id] = size to model
        while (environments.size > 4 || environments.values.sumOf { it.first } > ENVIRONMENT_CACHE_BYTES) {
            environments.remove(environments.keys.first())
        }
        model
    }

    private val binder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != HELLO && code != RENDER && code != PREPARE) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(DESCRIPTOR)
            if (code == HELLO) {
                reply?.writeNoException()
                reply?.writeInt(Process.myPid())
                return true
            }
            val id = requireNotNull(data.readString())
            require(renderId.matches(id))
            val directory = File(cacheDir, "message-render")
            if (code == PREPARE) {
                prepared = id to loadEnvironment(directory, id)
                reply?.writeNoException()
                return true
            }
            val request = File(directory, "$id.in")
            val result = File(directory, "$id.out")
            val envelope = renderJson.decodeFromString(RenderEnvelope.serializer(), RenderPacket.read(request))
            require(renderId.matches(envelope.environment))
            val environment = prepared?.takeIf { it.first == envelope.environment }?.second
                ?: loadEnvironment(directory, envelope.environment)
            prepared = null
            val input = environment.copy(parts = envelope.parts)
            val segments = renderMessagePartsLocal(input)
            val format = RenderPacket.writeResult(result, segments)
            reply?.writeNoException()
            reply?.writeInt(format)
            return true
        }
    }
    override fun onBind(intent: Intent?): IBinder = binder
    override fun onUnbind(intent: Intent?): Boolean {
        // A client crash must not leave an orphaned native matcher running.
        if (android.app.Application.getProcessName().endsWith(":message_render")) Process.killProcess(Process.myPid())
        return false
    }
}

internal object MessageRenderProcess {
    @Volatile private var client: Client? = null
    private val workCancellation = ThreadLocal<RenderCancellation>()

    fun <T> withPrepared(input: RenderInputs, token: RenderCancellation, block: () -> T): T {
        val renderer = client
        // Keep admission and the synchronous Binder call on the same owning worker.
        renderer?.executionLock?.lockInterruptibly()
        workCancellation.set(token)
        return try {
            token.checkActive()
            if (renderer == null) block() else renderer.withEnvironment(input, block)
        } finally {
            workCancellation.remove()
            renderer?.executionLock?.unlock()
        }
    }

    fun configure(context: Context) {
        if (client == null) synchronized(this) {
            if (client == null) client = Client(context.applicationContext as android.app.Application)
        }
    }

    fun render(input: RenderInputs): List<TavernRenderSegment>? = client?.render(input)

    private class Endpoint(val binder: IBinder, val pid: Int, val connection: Connection)

    private class Connection(val owner: Client) : ServiceConnection {
        val ready = CompletableFuture<Endpoint>()
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            try {
                val pid = transact(service, HELLO) { _, reply -> reply.readInt() }
                ready.complete(Endpoint(service, pid, this))
            } catch (error: Exception) { owner.retire(this, error) }
        }
        override fun onServiceDisconnected(name: ComponentName) = owner.retire(this, IllegalStateException("Renderer disconnected"))
        override fun onBindingDied(name: ComponentName) = owner.retire(this, IllegalStateException("Renderer binding died"))
        override fun onNullBinding(name: ComponentName) = owner.retire(this, IllegalStateException("Renderer has no binding"))
    }

    private class Client(private val context: android.app.Application) {
        val executionLock = ReentrantLock(true)
        private val lock = Any()
        private var connection: Connection? = null
        private var idleUnbindFuture: ScheduledFuture<*>? = null
        private class Environment(val id: String, val file: File, val size: Long, var readers: Int = 1)
        private val environments = LinkedHashMap<RenderInputs, Environment>(4, .75f, true)
        private val directory by lazy {
            File(context.cacheDir, "message-render").apply {
                mkdirs()
                // The previous client process may have died before its finally block.
                listFiles()?.filter { file -> file.name.substringBeforeLast('.').matches(renderId) &&
                    file.extension in setOf("in", "out", "env") }?.forEach { it.delete() }
            }
        }
        private val watchdog = ScheduledThreadPoolExecutor(1) { task ->
            Thread(task, "message-render-watchdog").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }

        fun <T> withEnvironment(input: RenderInputs, block: () -> T): T {
            try {
                workCancellation.get()?.checkActive()
                val target = endpoint()
                // Keep a reader through the render. Otherwise an environment
                // larger than the cache cap is evicted on prepare and written
                // again inside the one-second execution budget.
                val environment = acquire(input)
                val oversized = environment.size > ENVIRONMENT_CACHE_BYTES
                try {
                    workCancellation.get()?.checkActive()
                    // Decode large templates during admission. The execution
                    // timer still covers every third-party regex invocation.
                    if (oversized) {
                        transact(target.binder, PREPARE, { it.writeString(environment.id) }) { _, _ -> Unit }
                        workCancellation.get()?.checkActive()
                    }
                    return block()
                } catch (error: Exception) {
                    // Cancellation between PREPARE and RENDER must not leave
                    // an uncached template pinned in the service.
                    if (oversized) retire(target.connection, error)
                    throw error
                } finally {
                    release(environment)
                }
            } finally {
                resetIdleUnbind()
            }
        }

        private fun acquire(input: RenderInputs): Environment = synchronized(environments) {
            val key = renderEnvironment(input)
            environments[key]?.let { it.readers++; return@synchronized it }
            val id = UUID.randomUUID().toString()
            val file = File(directory, "$id.env")
            RenderPacket.write(file, renderJson.encodeToString(RenderInputs.serializer(), key))
            Environment(id, file, file.length()).also { environments[key] = it; pruneEnvironments() }
        }

        private fun release(environment: Environment) = synchronized(environments) {
            environment.readers--
            pruneEnvironments()
        }

        private fun pruneEnvironments() {
            val iterator = environments.entries.iterator()
            var bytes = environments.values.sumOf { it.size }
            while (iterator.hasNext() && (environments.size > 4 || bytes > ENVIRONMENT_CACHE_BYTES)) {
                val environment = iterator.next().value
                if (environment.readers != 0) continue
                iterator.remove()
                bytes -= environment.size
                environment.file.delete()
            }
        }

        fun endpoint(): Endpoint {
            check(Looper.myLooper() != Looper.getMainLooper()) { "Display regex must run on a worker" }
            val selected = synchronized(lock) {
                connection ?: Connection(this).also { next ->
                    connection = next
                    if (!context.bindService(Intent(context, MessageRenderService::class.java), next, Context.BIND_AUTO_CREATE)) {
                        connection = null
                        next.ready.completeExceptionally(IllegalStateException("Cannot bind display renderer"))
                    }
                }
            }
            try { return selected.ready.get(10, TimeUnit.SECONDS) }
            catch (error: java.util.concurrent.TimeoutException) { retire(selected, error); throw error }
        }

        fun retire(selected: Connection, error: Throwable) {
            val removed = synchronized(lock) {
                if (connection !== selected) return@synchronized false
                connection = null
                idleUnbindFuture?.cancel(false)
                idleUnbindFuture = null
                true
            }
            selected.ready.completeExceptionally(error)
            if (removed) runCatching { context.unbindService(selected) }
        }

        private fun resetIdleUnbind() = synchronized(lock) {
            val selected = connection ?: return@synchronized
            idleUnbindFuture?.cancel(false)
            lateinit var timer: ScheduledFuture<*>
            timer = watchdog.schedule({
                if (!executionLock.tryLock()) return@schedule
                try {
                    val stillIdle = synchronized(lock) { idleUnbindFuture === timer }
                    val noReaders = synchronized(environments) { environments.values.all { it.readers == 0 } }
                    if (stillIdle && noReaders) retire(selected, IllegalStateException("Renderer idle"))
                } finally {
                    executionLock.unlock()
                }
            }, 60, TimeUnit.SECONDS)
            idleUnbindFuture = timer
        }

        fun render(input: RenderInputs): List<TavernRenderSegment> = executionLock.withLock {
            try {
                renderLocked(input)
            } finally {
                resetIdleUnbind()
            }
        }

        private fun renderLocked(input: RenderInputs): List<TavernRenderSegment> {
            val cancellation = workCancellation.get()
            cancellation?.checkActive()
            val target = endpoint()
            val environment = acquire(input)
            val id = UUID.randomUUID().toString()
            val request = File(directory, "$id.in")
            val result = File(directory, "$id.out")
            try {
                RenderPacket.write(request, renderJson.encodeToString(RenderEnvelope.serializer(), RenderEnvelope(environment.id, input.parts)))
                cancellation?.checkActive()
                val completion = Any()
                var finished = false
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1)
                val timer = watchdog.schedule({
                    synchronized(completion) {
                        if (!finished && System.nanoTime() >= deadline) {
                            if (target.pid != Process.myPid() && target.binder.isBinderAlive) Process.killProcess(target.pid)
                            retire(target.connection, IllegalStateException("Display regex budget exceeded"))
                        }
                    }
                }, 1, TimeUnit.SECONDS)
                val format = try {
                    transact(target.binder, RENDER, { it.writeString(id) }) { _, reply -> reply.readInt() }
                } finally {
                    synchronized(completion) { finished = true }
                    timer.cancel(false)
                }
                cancellation?.checkActive()
                return RenderPacket.readResult(result, format)
            } catch (error: Exception) {
                if (!target.binder.isBinderAlive) retire(target.connection, error)
                throw error
            } finally {
                request.delete()
                result.delete()
                release(environment)
            }
        }
    }
}

private fun <T> transact(
    binder: IBinder,
    code: Int,
    write: (Parcel) -> Unit = {},
    read: (Parcel, Parcel) -> T,
): T {
    val data = Parcel.obtain()
    val reply = Parcel.obtain()
    try {
        data.writeInterfaceToken(DESCRIPTOR)
        write(data)
        check(binder.transact(code, data, reply, 0)) { "Renderer transaction rejected" }
        reply.readException()
        return read(data, reply)
    } finally { data.recycle(); reply.recycle() }
}
