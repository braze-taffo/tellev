package app.tellev.feature.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.conflate
import app.tellev.core.model.CharacterCard
import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.MessageReasoning
import app.tellev.core.model.MessageRole
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.coroutineContext

/**
 * All inputs of the display regex pipeline for one message bubble. Used as a
 * cache key, so it must change whenever the rendered result can change
 * (message content via [parts], card, preset, user name, depth, phase).
 */
@kotlinx.serialization.Serializable
internal data class RenderInputs(
    val parts: MessageReasoning.Parts,
    val role: MessageRole,
    val character: CharacterCard?,
    val preset: GenerationPreset?,
    val userName: String,
    val depth: Int,
    val includeNormal: Boolean,
    val macroContext: app.tellev.core.prompt.MacroContext? = null,
)

internal enum class MessageRenderPhase { Pending, Ready, Degraded }

internal data class MessageRenderState(
    val inputs: RenderInputs,
    val phase: MessageRenderPhase,
    val segments: List<TavernRenderSegment> = emptyList(),
) {
    // A pending update can keep the last committed display of this same bubble.
    val hasDisplay: Boolean get() = phase != MessageRenderPhase.Pending || segments.isNotEmpty()
}

/**
 * Off-main-thread cache for message display rendering (the preset/card regex
 * pipeline in [renderMessageParts]).
 *
 * Preset- and card-embedded regex scripts are untrusted third-party code
 * running on ICU, a backtracking engine with no complexity guarantee. Real
 * cards ship catastrophic rules — e.g. 玄浑纪's
 * `/(<update…>)(?!.*<\/update…>)([\s\S]*)/gsi`, which pinned the compose
 * thread at 100% CPU with quadratic case-folded scans until the system
 * killed the app. No static precheck can cover every such shape, so this
 * cache makes the guarantee structurally instead:
 *
 * - rendering runs on background workers, never on the compose thread;
 * - the hard budget measures execution only: the deadline is armed when the
 *   worker actually starts the compute, never during queue wait — a finalized
 *   message no longer degrades just because scroll/stream renders occupy the
 *   workers (Izumi preset: the newest floor rendered regex-free whenever the
 *   user scrolled while a long generation finished). A separate admission
 *   ceiling bounds how long a fully busy pool may delay the start;
 * - past the execution budget the message degrades to regex-free parsing
 *   (still fully readable, tags shown as text) instead of freezing the app;
 * - isolation in the killable `:message_render` process is a finalized-message
 *   guarantee: [rememberRenderedSegments] may dispatch it, while the 80 ms
 *   streaming frames of [rememberStreamingRenderedSegments] always stay on the
 *   local workers — a frame must never pay JSON encode + binder + process
 *   round trip per snapshot. Both paths run the same
 *   [renderMessagePartsLocal] computation, so the final message matches the
 *   streamed frames;
 * - card/preset/global `regex_scripts` arrays whose rules are all disabled
 *   (or empty) do not force isolation: they are display-equivalent to having
 *   no third-party rules at all;
 * - the degraded result is cached for a short retry window only (a
 *   catastrophic rule is not re-run on every scroll), then dropped: the next
 *   lookup recomputes, so a transient timeout gets a second chance;
 * - results are LRU-cached across recomposition, scrolling, and re-entering
 *   the chat, keyed by every input the pipeline depends on.
 */
internal object ChatMessageRenderCache {
    /** Hard budget for one message's full regex pipeline on a worker. */
    private const val BUDGET_MS = 1_000L

    /** Upper bound on waiting for a free worker before degrading outright. */
    private const val ADMISSION_CEILING_MS = 15_000L

    /** How long a degraded render is served before the next lookup recomputes. */
    private const val DEGRADED_RETRY_MS = 10_000L

    private const val MAX_ENTRIES = 400

    /** Dedicated workers: catastrophic regexes can pin these, never the UI. */
    private val workers = ThreadPoolExecutor(
        2, 2, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(64),
    ) { r ->
        Thread(r, "msg-regex-render").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val cache = Object() // monitor for lru
    private val lru = LinkedHashMap<RenderInputs, MessageRenderState>(64, 0.75f, true)

    /** Degraded entries: when they were stored, so lookups can expire them. */
    private val degradedAtMillis = HashMap<RenderInputs, Long>()

    /** Latest in-flight job per group (message id, or "streaming"). */
    private val groupJobs = ConcurrentHashMap<String, Deferred<MessageRenderState>>()

    /** One computation per inputs: concurrent bubbles await the same run. */
    private val inFlight = ConcurrentHashMap<RenderInputs, Deferred<MessageRenderState>>()

    internal fun cachedState(inputs: RenderInputs): MessageRenderState? =
        synchronized(cache) {
            val state = lru[inputs]
            if (state != null && state.phase == MessageRenderPhase.Degraded &&
                System.currentTimeMillis() - (degradedAtMillis[inputs] ?: 0L) >= degradedRetryMs
            ) {
                // A degraded render sticks only for the retry window; drop it
                // so the next caller recomputes. The bubble keeps showing the
                // degraded segments it already committed until then.
                lru.remove(inputs)
                degradedAtMillis.remove(inputs)
                null
            } else {
                state
            }
        }

    /** Test hook: retry window for degraded entries (production: [DEGRADED_RETRY_MS]). */
    @Volatile
    internal var degradedRetryMs: Long = DEGRADED_RETRY_MS

    internal fun cached(inputs: RenderInputs): List<TavernRenderSegment>? =
        cachedState(inputs)?.segments

    internal fun cancelGroup(group: String) { groupJobs.remove(group)?.cancel() }

    private fun store(inputs: RenderInputs, result: MessageRenderState) {
        synchronized(cache) {
            lru[inputs] = result
            if (result.phase == MessageRenderPhase.Degraded) {
                degradedAtMillis[inputs] = System.currentTimeMillis()
            } else {
                degradedAtMillis.remove(inputs)
            }
            while (lru.size > MAX_ENTRIES) {
                val eldest = lru.keys.firstOrNull() ?: break
                lru.remove(eldest)
                degradedAtMillis.remove(eldest)
            }
        }
    }

    /**
     * Queues [compute] for [inputs], coalescing concurrent callers awaiting
     * the same inputs into one run. Cancels the previous job of [group]
     * (its result is dropped) so streaming bubbles always render the newest
     * text. The suspended caller waits until a cached result exists.
     *
     * [allowIsolation] is passed through to [computeStateAndAwait]; callers
     * that render a finalized message keep the default, streaming frames pass
     * `false`.
     */
    internal suspend fun computeAndAwait(
        inputs: RenderInputs,
        group: String,
        allowIsolation: Boolean = true,
        compute: () -> List<TavernRenderSegment>,
    ): List<TavernRenderSegment> = computeStateAndAwait(inputs, group, allowIsolation, compute).segments

    /**
     * Runs [compute] on the shared render workers under the execution budget.
     *
     * [allowIsolation] only gates the killable renderer process: when it is
     * `true` and [needsRenderIsolation] holds for [inputs], the compute runs
     * inside [MessageRenderProcess.withCancellation] so a catastrophic
     * third-party regex can be killed. Streaming frames pass `false` and render
     * on the local workers instead, avoiding a JSON encode, a binder round trip
     * and possible process teardown/rebind on every 80 ms snapshot. The budget,
     * admission ceiling, cancellation and degraded fallback are identical in
     * both modes.
     */
    internal suspend fun computeStateAndAwait(
        inputs: RenderInputs,
        group: String,
        allowIsolation: Boolean = true,
        compute: () -> List<TavernRenderSegment>,
    ): MessageRenderState {
        cachedState(inputs)?.let { return it }
        val job = synchronized(cache) {
            cachedState(inputs)?.let { return it }
            inFlight[inputs]?.let { return@synchronized it }
            val previous = groupJobs[group]
            val created = scope.async(start = CoroutineStart.LAZY) {
                // Let cancellation release the previous renderer connection
                // before the replacement binds or submits its own request.
                previous?.join()
                // The budget measures execution, not queue wait: the deadline is
                // only armed once the worker actually starts the compute. Before
                // that, the admission ceiling bounds how long a busy pool may
                // delay the start (timing from submission degraded a healthy
                // message without its pipeline ever running).
                val submittedAt = System.nanoTime()
                val startedAt = java.util.concurrent.atomic.AtomicLong()
                val doneSignal = CompletableFuture<Void>()
                val cancellation = RenderCancellation()
                val future = object : FutureTask<List<TavernRenderSegment>>({
                    // Isolation is a finalized-message guarantee only: a streaming
                    // frame passes allowIsolation = false and renders locally.
                    if (allowIsolation && needsRenderIsolation(inputs)) {
                        MessageRenderProcess.withCancellation(cancellation) {
                            MessageRenderProcess.prepare(inputs)
                            startedAt.set(System.nanoTime().coerceAtLeast(1L))
                            compute()
                        }
                    } else {
                        // Ordinary messages and streaming frames keep the local worker path.
                        startedAt.set(System.nanoTime().coerceAtLeast(1L))
                        compute()
                    }
                }) {
                    override fun done() { doneSignal.complete(null) }
                }
                // One completion signal; the loop below may wait on it several
                // times (admission phase, then execution phase).
                fun cancelWork() {
                    cancellation.cancel()
                    future.cancel(true)
                    workers.remove(future)
                }
                var outcome: List<TavernRenderSegment>? = null
                var degrade = false
                var started = false
                var deadlineNanos = submittedAt + ADMISSION_CEILING_MS * 1_000_000
                try {
                    // A full queue suspends admission; cancelled/superseded tasks
                    // are removed immediately rather than accumulating runnables.
                    var admitted = false
                    while (!admitted && System.nanoTime() < deadlineNanos) {
                        try { workers.execute(future); admitted = true }
                        catch (_: RejectedExecutionException) { delay(10) }
                    }
                    while (true) {
                        if (!started && startedAt.get() != 0L) {
                            // The worker just picked the compute up: re-arm the
                            // deadline from execution start — queue wait no
                            // longer counts against the budget. Checked every
                            // quantum, because the wait below cannot be
                            // interrupted by the start alone.
                            started = true
                            deadlineNanos = startedAt.get() + BUDGET_MS * 1_000_000
                        }
                        val remainingMs = (deadlineNanos - System.nanoTime() + 999_999) / 1_000_000
                        if (remainingMs <= 0) {
                            cancelWork()
                            degrade = true
                            break
                        }
                        // Before the compute starts, wait in short quanta so the
                        // execution deadline is armed promptly once it starts.
                        // No invokeOnCancellation here: a quantum timeout must
                        // NOT retract a queued task (it would then never run);
                        // the deadline check above is what gives up.
                        val quantumMs = if (started) remainingMs else minOf(remainingMs, 100L)
                        val fired = withTimeoutOrNull(quantumMs) {
                            suspendCancellableCoroutine<Unit> { cont ->
                                doneSignal.whenComplete { _, _ -> cont.resume(Unit) }
                            }
                        }
                        if (fired != null && future.isDone) {
                            outcome = try {
                                future.get()
                            } catch (_: Exception) {
                                null
                            }
                            break
                        }
                    }
                } catch (e: CancellationException) {
                    // Caller went away (superseded streaming render, closed
                    // chat): still free the worker queue like the original
                    // single-wait version did.
                    cancelWork()
                    throw e
                }
                // Timeout or crash: degrade to regex-free parsing. The degraded
                // result is cached only for the retry window, so a transient
                // timeout is recomputed on a later lookup instead of sticking
                // for the entry's lifetime.
                coroutineContext.ensureActive()
                val result = MessageRenderState(inputs,
                    if (degrade || outcome == null) MessageRenderPhase.Degraded else MessageRenderPhase.Ready,
                    outcome ?: renderMessagePartsUnregulated(inputs.parts, inputs.role))
                coroutineContext.ensureActive()
                store(inputs, result)
                result
            }
            inFlight[inputs] = created
            groupJobs[group] = created
            previous?.cancel()
            created.invokeOnCompletion {
                inFlight.remove(inputs, created)
                groupJobs.remove(group, created)
            }
            created.start()
            created
        }
        return job.await()
    }
}

/**
 * The message bubble's rendered segments. Synchronous on cache hit (the
 * common case: scrolling, re-entering the chat). A cache miss has no body
 * segments until the worker commits a ready or final degraded result.
 *
 * This is the finalized-message path: [ChatMessageRenderCache.computeStateAndAwait]
 * keeps its default `allowIsolation = true`, so enabled third-party regexes
 * may run in the killable renderer process. Streaming must use
 * [rememberStreamingRenderedSegments] instead (local workers only).
 */
@Composable
internal fun rememberRenderedSegments(
    inputs: RenderInputs,
    group: String,
    sizes: ChatPanelSizes? = null,
    compute: () -> List<TavernRenderSegment>,
): State<MessageRenderState> {
    val committed = remember(group) { mutableStateOf(MessageRenderState(inputs, MessageRenderPhase.Pending)) }
    val synchronous = remember(inputs) { ChatMessageRenderCache.cachedState(inputs) }
    val display = synchronous ?: if (committed.value.inputs == inputs) committed.value
        else MessageRenderState(inputs, MessageRenderPhase.Pending, committed.value.segments)
    val binding = remember(inputs, group) { Any() }
    DisposableEffect(binding, sizes) { onDispose { sizes?.remove(binding) } }
    LaunchedEffect(inputs, group) {
        committed.value = display
        // Finalized message: keep the default allowIsolation = true.
        val result = ChatMessageRenderCache.computeStateAndAwait(inputs, group, compute = compute)
        coroutineContext.ensureActive()
        if (sizes == null) committed.value = result
        else sizes.deliver(binding) { committed.value = result }
    }
    return rememberUpdatedState(display)
}

/**
 * Compute one streaming frame without risking local worker-pool exhaustion.
 *
 * When enabled third-party regexes are present ([needsRenderIsolation]), streaming
 * frames skip unkillable local regex execution and degrade to the linear,
 * regex-free parser ([renderMessagePartsUnregulated]) without polluting the
 * finalized-message cache. Once generation completes, [rememberRenderedSegments]
 * runs the full third-party regex pipeline inside the killable `:message_render`
 * process. Cards/presets without enabled third-party regexes keep running
 * [renderMessagePartsLocal] on the shared local workers.
 */
internal suspend fun computeStreamingRenderState(
    inputs: RenderInputs,
    group: String,
): MessageRenderState = if (needsRenderIsolation(inputs)) {
    withContext(Dispatchers.Default) {
        MessageRenderState(
            inputs = inputs,
            phase = MessageRenderPhase.Ready,
            segments = renderMessagePartsUnregulated(inputs.parts, inputs.role),
        )
    }
} else {
    ChatMessageRenderCache.computeStateAndAwait(inputs, group, allowIsolation = false) {
        renderMessagePartsLocal(inputs)
    }
}

/**
 * Finish one streaming frame, then render the newest pending snapshot only.
 *
 * Streaming frames never enter `:message_render` (an unfinished bubble pushes a
 * snapshot every ~80 ms) and never execute unkillable third-party regexes on the
 * shared 2-thread local worker pool (see [computeStreamingRenderState]). Only
 * finalized messages ([rememberRenderedSegments]) run third-party regexes inside
 * the killable renderer process.
 */
@Composable
internal fun rememberStreamingRenderedSegments(
    inputs: RenderInputs,
    group: String,
    sizes: ChatPanelSizes?,
): State<MessageRenderState> {
    val latest = rememberUpdatedState(inputs)
    val committed = remember(group) { mutableStateOf(MessageRenderState(inputs, MessageRenderPhase.Pending)) }
    val binding = remember(group) { Any() }
    DisposableEffect(group, sizes) {
        onDispose { ChatMessageRenderCache.cancelGroup(group); sizes?.remove(binding) }
    }
    LaunchedEffect(group, sizes) {
        snapshotFlow { latest.value }.conflate().collect { next ->
            val result = computeStreamingRenderState(next, group)
            coroutineContext.ensureActive()
            if (sizes == null) committed.value = result
            else sizes.deliver(binding) { committed.value = result }
        }
    }
    return committed
}
