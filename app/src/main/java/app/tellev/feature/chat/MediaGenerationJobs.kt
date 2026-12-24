package app.tellev.feature.chat

import app.tellev.core.plugin.capabilities.RoutedMediaGenerator
import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.media.MediaGenSettingsStore
import app.tellev.core.media.MediaGenStatus
import app.tellev.core.media.MediaGenerationQueue
import app.tellev.core.media.MediaGenerationRunner
import app.tellev.core.media.MediaPromptPipeline
import app.tellev.core.media.MediaRecord
import app.tellev.feature.chat.MediaGenerationCoordinator.FloorRegenEvent
import app.tellev.feature.chat.MediaGenerationCoordinator.RegenEvent
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/** Queued generation, in-place retries and cooldown bookkeeping per session. */
internal class MediaGenerationJobs(
    private val sessions: MediaSessionRecords,
    private val settingsStore: MediaGenSettingsStore,
    private val scope: CoroutineScope,
    private val queue: MediaGenerationQueue,
    private val runner: RoutedMediaGenerator,
) {
    private companion object {
        const val FAILED_PROMPTS_CAP = 200
    }

    /** Records currently re-generating in place (old image kept under a spinner overlay). */
    private val _regeneratingIds = MutableStateFlow(emptySet<String>())
    val regeneratingIds: StateFlow<Set<String>> = _regeneratingIds

    private val _regenEvents = Channel<RegenEvent>(Channel.BUFFERED)
    val regenEvents: Flow<RegenEvent> = _regenEvents.receiveAsFlow()

    /** Floors with a batch regeneration running (preview floor regen button → spinner). */
    private val _floorRegenBusy = MutableStateFlow(emptySet<String>())
    val floorRegenBusy: StateFlow<Set<String>> = _floorRegenBusy

    private val _floorRegenEvents = Channel<FloorRegenEvent>(Channel.BUFFERED)
    val floorRegenEvents: Flow<FloorRegenEvent> = _floorRegenEvents.receiveAsFlow()

    class Triggers {
        val history = ConcurrentHashMap<String, Long>()
        val processing = ConcurrentHashMap.newKeySet<String>()
        val failures = java.util.Collections.synchronizedMap(object : LinkedHashMap<String, String>(0, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > FAILED_PROMPTS_CAP
        })
    }

    private val triggers = ConcurrentHashMap<String, Triggers>()
    fun triggersFor(sessionId: String) = triggers.computeIfAbsent(sessionId) { Triggers() }

    fun forgetSession(sessionId: String) {
        triggers.remove(sessionId)
    }

    /** Explicit user retry; bypasses cooldown and the failure table (plugin semantics). */
    fun regenerate(recordId: String) {
        val record = sessions.mediaRecords.value.firstOrNull { it.id == recordId } ?: return
        if (triggersFor(record.sessionId).processing.contains(record.promptHash)) return // double-click guard
        // A batch floor regeneration owns this floor's queue slot; ignore single clicks meanwhile.
        if (_floorRegenBusy.value.contains(record.messageId)) return
        triggersFor(record.sessionId).processing.add(record.promptHash)
        triggers[record.sessionId]?.failures?.remove(record.promptHash)
        val route = runner.selection(record.mediaType)
        scope.launch {
            val settings = settingsStore.load()
            val tagModified = record.rawPrompt.let {
                MediaPromptPipeline.injectCharacterTags(it, settings.characterTags).modifiedPrompt
            }
            if (record.status == MediaGenStatus.DONE && !record.relativePath.isNullOrBlank()) {
                // In-place regeneration: the old image stays on the card under a spinner
                // overlay ([regeneratingIds]); the record only moves when the new one exists,
                // so a failure loses nothing. Stays out of the queued/error-card flow.
                _regeneratingIds.value = _regeneratingIds.value + record.id
                queue.submit { executeRegenJob(record, tagModified, route) }
            } else {
                sessions.upsert(record.copy(status = MediaGenStatus.QUEUED, error = null))
                enqueue(record, tagModified, route)
            }
        }
    }

    fun enqueue(
        record: MediaRecord, modifiedPrompt: String, route: RoutedMediaGenerator.Route? = runner.selection(record.mediaType),
    ) {
        queue.submit {
            executeJob(record, modifiedPrompt, route)
        }
    }

    private suspend fun executeJob(record: MediaRecord, modifiedPrompt: String, route: RoutedMediaGenerator.Route?) {
        var working = record.copy(status = MediaGenStatus.GENERATING)
        try {
            if (!sessions.upsert(working)) return
            check(settingsStore.load().enabled) { UiStrings.get(S.wx_avatar_media_off) }
            // Re-read settings at job time: config edits made while queued apply immediately
            // (plugin `generateViaComfy` reads the active preset inside the task) — the runner
            // owns that whole pipeline: style pick → prompt assembly → upscale → adapter call.
            val output = runner.generate(record.sessionId, modifiedPrompt, record.mediaType, route = route)
            working = working.copy(finalPrompt = output.finalPrompt, prefixName = output.prefixName)

            triggers[record.sessionId]?.failures?.remove(record.promptHash)
            if (!sessions.upsert(done(working, output))) sessions.removeOutput(output)
        } catch (e: kotlinx.coroutines.CancellationException) {
            triggers[record.sessionId]?.processing?.remove(record.promptHash)
            throw e
        } catch (e: Exception) {
            fail(working, e.message ?: e.javaClass.simpleName)
        } finally {
            triggers[record.sessionId]?.processing?.remove(record.promptHash)
        }
    }

    /**
     * In-place regeneration of a DONE record (see [regenerate]): same pipeline as [executeJob],
     * but the record keeps its old image on failure and the old file is deleted once the new
     * one is in place. The outcome goes out through [regenEvents] for the chat snackbar.
     */
    private suspend fun executeRegenJob(record: MediaRecord, modifiedPrompt: String, route: RoutedMediaGenerator.Route?) {
        try {
            regenerateOne(record, modifiedPrompt, forceRandomSeed = false, emitEvent = true, route = route)
        } finally {
            _regeneratingIds.value = _regeneratingIds.value - record.id
        }
    }

    /**
     * Regenerate one DONE record in place. [forceRandomSeed] overrides a fixed preset seed
     * (floor regeneration parity: same seed would reproduce nearly the same image). When
     * [emitEvent] the outcome also goes out through [regenEvents]; the floor batch path
     * aggregates its own summary instead. Returns success.
     */
    private suspend fun regenerateOne(
        record: MediaRecord,
        modifiedPrompt: String,
        forceRandomSeed: Boolean,
        emitEvent: Boolean,
        route: RoutedMediaGenerator.Route?,
    ): Boolean {
        try {
            if (sessions.isRemoved(record)) return false
            val output = runner.generate(record.sessionId, modifiedPrompt, record.mediaType, forceRandomSeed, route = route)
            val finished = done(record, output)
            if (!sessions.upsert(finished)) {
                sessions.removeOutput(output)
                return false
            }
            triggers[record.sessionId]?.failures?.remove(record.promptHash)
            if (emitEvent) _regenEvents.send(RegenEvent(record.id, success = true, errorMessage = null))
            return true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            triggers[record.sessionId]?.failures?.put(record.promptHash, e.message ?: e.javaClass.simpleName)
            // The record stays DONE with its old image; the error only surfaces in the snackbar.
            if (emitEvent) _regenEvents.send(RegenEvent(record.id, success = false, errorMessage = e.message ?: e.javaClass.simpleName))
            return false
        } finally {
            triggers[record.sessionId]?.processing?.remove(record.promptHash)
        }
    }

    /**
     * Batch regeneration of one floor's generated media (media preview floor button, plugin
     * regenerateFloorMedia): records run sequentially through the serial queue, each with a
     * forced random seed and no cooldown (explicit user action). Records already generating
     * elsewhere are skipped; one failure keeps the old image and never stops the batch.
     */
    fun regenerateFloor(floorIndex: Int, messageId: String) {
        if (_floorRegenBusy.value.contains(messageId)) return
        val records = sessions.mediaRecords.value.filter {
            it.messageId == messageId && it.status == MediaGenStatus.DONE && !it.relativePath.isNullOrBlank()
        }
        if (records.isEmpty()) return
        val routes = records.associate { it.id to runner.selection(it.mediaType) }
        _floorRegenBusy.value = _floorRegenBusy.value + messageId
        queue.submit {
            var ok = 0
            var fail = 0
            try {
                val settings = settingsStore.load()
                for (record in records) {
                    if (triggersFor(record.sessionId).processing.contains(record.promptHash)) { fail++; continue }
                    triggersFor(record.sessionId).processing.add(record.promptHash)
                    val modified = MediaPromptPipeline
                        .injectCharacterTags(record.rawPrompt, settings.characterTags)
                        .modifiedPrompt
                    if (regenerateOne(record, modified, forceRandomSeed = true, emitEvent = false, route = routes[record.id])) ok++ else fail++
                }
            } finally {
                _floorRegenBusy.value = _floorRegenBusy.value - messageId
                _floorRegenEvents.send(FloorRegenEvent(floorIndex, ok, fail))
            }
        }
    }

    /** Create a slot for a dormant tag that has no persisted record yet. */
    fun retryDormant(item: MediaPreviewItem.Pending) {
        val sessionId = sessions.loadedSessionId ?: return
        // Already retried (slot record exists): the model just hasn't rebuilt yet.
        if (sessions.mediaRecords.value.any { it.id == MediaRecord.slotKey(sessionId, item.messageId, item.occurrence) }) return
        val state = triggersFor(sessionId)
        if (!state.processing.add(item.promptHash)) return
        state.failures.remove(item.promptHash)
        val record = MediaRecord(
            id = MediaRecord.slotKey(sessionId, item.messageId, item.occurrence),
            sessionId = sessionId,
            messageId = item.messageId,
            occurrence = item.occurrence,
            promptHash = item.promptHash,
            rawPrompt = item.rawPrompt,
            declare = item.declare,
            status = MediaGenStatus.QUEUED,
            mediaType = item.mediaType,
            createdAtMillis = System.currentTimeMillis(),
        )
        val route = runner.selection(record.mediaType)
        scope.launch {
            if (sessions.upsert(record, create = true)) enqueue(record, item.modifiedPrompt, route)
            else state.processing.remove(item.promptHash)
        }
    }

    fun done(record: MediaRecord, output: MediaGenerationRunner.Output): MediaRecord = record.copy(
        status = MediaGenStatus.DONE,
        relativePath = output.relativePath,
        mediaType = output.mediaType,
        format = output.format,
        posterPath = output.posterPath,
        finalPrompt = output.finalPrompt,
        prefixName = output.prefixName,
        error = null,
    )

    suspend fun fail(record: MediaRecord, message: String) {
        if (sessions.upsert(record.copy(status = MediaGenStatus.ERROR, error = message))) {
            triggers[record.sessionId]?.failures?.put(record.promptHash, message)
        }
    }
}
