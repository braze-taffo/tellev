package app.tellev.core.tts

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

/**
 * 界面上「正在合成」的可视状态（键是界面项 key，如 `wx-voice-<id>` / `wx-call-<id>`）：
 * - [activeKey]：当前真正在调接口的那一条（转圈）；
 * - [pendingInteractiveKeys]：用户手动点了、还在排队等轮到的那几条（从点击起也转圈）。
 * 后台预生成在队列里等待时不转圈，轮到它成为 [activeKey] 才转圈。
 */
data class TtsSynthesisState(
    val activeKey: String? = null,
    val pendingInteractiveKeys: Set<String> = emptySet(),
) {
    fun isSpinning(key: String): Boolean = key == activeKey || key in pendingInteractiveKeys
}

/**
 * 串行 TTS 合成队列（全 App 共用一份）：同一时刻只发一个合成请求，避免多个请求把 TTS
 * 服务压成一团、互相抢缓存写入。
 *
 * - [prefetch]：后台预生成（回复后自动生成开着的联系人），先进先出逐个跑；同 key 在途
 *   任务去重，不重复调接口。等待中的后台任务不转圈。
 * - [runInteractive]：用户手动点的语音。命中已缓存时由调用方直接返回、不经过队列；
 *   需要合成时排队到高优队：不打断正在生成的那条，排在它后面、所有仍在等待的后台任务
 *   之前（多条手动点播按点击先后排）。等待期间该 key 也在 [TtsSynthesisState] 里，界面
 *   持续转圈。同 key 已有在途任务时直接复用（排队中的后台任务被提前到高优队并开始转圈，
 *   正在跑的保持原样）。
 */
class TtsSynthesisQueue(private val scope: CoroutineScope) {

    private class Task(
        val key: String,
        /** 界面项 key（不含合成参数）：转圈状态按它上报。 */
        val displayKey: String,
        val block: suspend () -> File,
        /** 由 runInteractive 新建：调用方取消时撤掉；后台任务被手动点中提升后仍归后台。 */
        val interactive: Boolean,
    ) {
        val result = CompletableDeferred<Result<File>>()
        /** 用户点过（含排队中被点中的后台任务）：转圈 + 高优队列（受 [lock] 保护）。 */
        var requested = interactive
        /** 调用方取消（仅 interactive 任务）：取消后不再排队（受 [lock] 保护）。 */
        var callerCancelled = false
    }

    private val lock = Any()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val highQueue = ArrayDeque<Task>()
    private val lowQueue = ArrayDeque<Task>()

    private val _state = MutableStateFlow(TtsSynthesisState())
    val state: StateFlow<TtsSynthesisState> = _state.asStateFlow()

    /** 在途（排队或正在跑）任务：去重与手动复用结果用。 */
    private val inFlight = HashMap<String, Task>()
    private var current: Task? = null
    private var currentJob: Job? = null

    init {
        scope.launch { workerLoop() }
    }

    /** 后台预生成：入队即返回；同 key 已有任务（不管优先级）时不再排。 */
    fun prefetch(key: String, displayKey: String = key, block: suspend () -> File) {
        val added = synchronized(lock) {
            if (inFlight.containsKey(key)) return
            val task = Task(key, displayKey, block, interactive = false)
            inFlight[key] = task
            lowQueue.addLast(task)
            publishLocked()
            true
        }
        if (added) wake.trySend(Unit)
    }

    /** 手动点播的合成：排在正在生成的那条后面优先处理，返回合成结果；调用方取消时撤掉自己提交的任务。 */
    suspend fun runInteractive(key: String, displayKey: String = key, block: suspend () -> File): File {
        val task = submitInteractive(key, displayKey, block)
        return try {
            task.result.await().getOrThrow()
        } catch (e: CancellationException) {
            if (task.interactive) cancelTask(task)
            throw e
        }
    }

    private fun submitInteractive(key: String, displayKey: String, block: suspend () -> File): Task {
        var changed = false
        val task = synchronized(lock) {
            val found = inFlight[key]
            if (found != null) {
                // 同 key 已在途：正在跑的保持原样（已经在转圈）；排队中的提到高优队尾并开始转圈。
                if (current !== found && !found.callerCancelled) {
                    lowQueue.remove(found)
                    highQueue.remove(found)
                    found.requested = true
                    highQueue.addLast(found)
                    changed = true
                }
                found
            } else {
                val created = Task(key, displayKey, block, interactive = true)
                inFlight[key] = created
                highQueue.addLast(created)
                changed = true
                created
            }
        }
        if (changed) {
            synchronized(lock) { publishLocked() }
            wake.trySend(Unit)
        }
        return task
    }

    private fun cancelTask(task: Task) {
        var cancelJob = false
        synchronized(lock) {
            if (task.callerCancelled) return
            task.callerCancelled = true
            highQueue.remove(task)
            lowQueue.remove(task)
            if (inFlight[task.key] === task) inFlight.remove(task.key)
            if (current === task) cancelJob = true
            publishLocked()
        }
        if (cancelJob) currentJob?.cancel()
        task.result.completeExceptionally(CancellationException("TTS synthesis cancelled"))
    }

    private suspend fun workerLoop() {
        while (true) {
            val picked = synchronized(lock) { pickLocked() }
            if (picked == null) {
                wake.receive()
                continue
            }
            val (task, job) = picked
            job.start()
            job.join()
            finish(task)
        }
    }

    private fun pickLocked(): Pair<Task, Job>? {
        while (true) {
            val task = highQueue.removeFirstOrNull() ?: lowQueue.removeFirstOrNull()
            if (task == null) {
                publishLocked()
                return null
            }
            if (task.callerCancelled) continue
            current = task
            val job = scope.launch(start = CoroutineStart.LAZY) { execute(task) }
            currentJob = job
            publishLocked()
            return task to job
        }
    }

    private suspend fun execute(task: Task) {
        try {
            val file = task.block()
            task.result.complete(Result.success(file))
        } catch (e: CancellationException) {
            // 被打断（调用方取消）：结果在 finish 里统一以取消作废。
            throw e
        } catch (e: Throwable) {
            task.result.complete(Result.failure(e))
        }
    }

    private fun finish(task: Task) {
        var cancelled = false
        synchronized(lock) {
            if (current === task) {
                current = null
                currentJob = null
            }
            if (inFlight[task.key] === task) inFlight.remove(task.key)
            if (!task.result.isCompleted) cancelled = true
            publishLocked()
        }
        if (cancelled) {
            task.result.complete(Result.failure(CancellationException("TTS synthesis cancelled")))
        }
    }

    private fun publishLocked() {
        _state.value = TtsSynthesisState(
            activeKey = current?.takeIf { !it.callerCancelled }?.displayKey,
            pendingInteractiveKeys = highQueue
                .asSequence()
                .filter { (it.requested || it.interactive) && !it.callerCancelled }
                .map { it.displayKey }
                .toSet(),
        )
    }
}