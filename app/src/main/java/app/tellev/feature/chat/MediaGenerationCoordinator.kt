package app.tellev.feature.chat

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.media.MediaGenSettings
import app.tellev.core.media.MediaGenSettingsStore
import app.tellev.core.media.MediaGenStatus
import app.tellev.core.media.MediaGenerationQueue
import app.tellev.core.media.MediaGenerationRunner
import app.tellev.core.media.MediaGenerationStore
import app.tellev.core.media.MediaPromptPipeline
import app.tellev.core.media.MediaRecord
import app.tellev.core.media.MediaRecordRescan
import app.tellev.core.media.MediaTagScanner
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.ChatSession
import app.tellev.core.model.MessageRole
import app.tellev.core.provider.ProviderRegistry
import app.tellev.core.security.SecretStore
import app.tellev.core.wechat.WechatReplyParser
import app.tellev.core.storage.StDataStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Native port of the media-auto-generation trigger/queue pipeline (image-only, phase 1).
 *
 * Message content is never modified: finalized AI messages are scanned for `[image]...[/image]`
 * tags, each match becomes a persisted [MediaRecord] and a serially queued ComfyUI job. The
 * bubble renderer resolves records into media slots at display time.
 */
internal class MediaGenerationCoordinator(
    private val dataStore: StDataStore,
    private val providerRegistry: ProviderRegistry,
    private val secretStore: SecretStore,
    private val mediaStore: MediaGenerationStore,
    private val settingsStore: MediaGenSettingsStore,
    scope: CoroutineScope,
) {
    private val queue = MediaGenerationQueue(scope)
    private val scope = scope

    /** Shared one-shot generation engine (also backs the settings「测试生成」tab). */
    private val runner = MediaGenerationRunner(
        dataStore = dataStore,
        providerRegistry = providerRegistry,
        secretStore = secretStore,
        settingsStore = settingsStore,
        posterExtractor = AndroidMediaPosterExtractor,
    )

    private val _mediaRecords = MutableStateFlow<List<MediaRecord>>(emptyList())
    /** Records of the currently loaded session, ordered by creation. */
    val mediaRecords: StateFlow<List<MediaRecord>> = _mediaRecords

    /**
     * Provisional records of streaming-triggered generations (not persisted; messageId is
     * [STREAMING_MESSAGE_ID]). The streaming bubble resolves them like floor slots so a finished
     * image swaps in immediately, then [landStreamingJob] hands over to the persisted record.
     */
    private val _streamingRecords = MutableStateFlow<List<MediaRecord>>(emptyList())
    val streamingRecords: StateFlow<List<MediaRecord>> = _streamingRecords

    /**
     * Regex sources for the renderer's display splitting: image + video patterns, both always
     * active (plugin display-scan parity — floors keep their media slots after mode switches).
     */
    private val _tagRegexes = MutableStateFlow(listOf(app.tellev.core.media.DEFAULT_MEDIA_TAG_REGEX))
    val tagRegexes: StateFlow<List<String>> = _tagRegexes

    /** Video playback default sound (plugin videoDefaultSound) for bubble/gallery viewers. */
    private val _videoDefaultSound = MutableStateFlow(false)
    val videoDefaultSound: StateFlow<Boolean> = _videoDefaultSound

    /**
     * Configured declare tag names (settings declareTags): the display split strips the
     * description block from the正文 when the card shows it, so it needs the same set.
     */
    private val _declareTagNames = MutableStateFlow(emptyList<String>())
    val declareTagNames: StateFlow<List<String>> = _declareTagNames

    /** Records currently re-generating in place (old image kept under a spinner overlay). */
    private val _regeneratingIds = MutableStateFlow(emptySet<String>())
    val regeneratingIds: StateFlow<Set<String>> = _regeneratingIds

    /** One-shot outcome of an in-place regeneration; the chat screen turns it into a snackbar. */
    data class RegenEvent(val recordId: String, val success: Boolean, val errorMessage: String?)

    private val _regenEvents = Channel<RegenEvent>(Channel.BUFFERED)
    val regenEvents: Flow<RegenEvent> = _regenEvents.receiveAsFlow()

    /** Floors with a batch regeneration running (preview floor regen button → spinner). */
    private val _floorRegenBusy = MutableStateFlow(emptySet<String>())
    val floorRegenBusy: StateFlow<Set<String>> = _floorRegenBusy

    /** Summary of a finished floor regeneration: 成功 ok 张 / 失败 fail 张. */
    data class FloorRegenEvent(val floorIndex: Int, val ok: Int, val fail: Int)

    private val _floorRegenEvents = Channel<FloorRegenEvent>(Channel.BUFFERED)
    val floorRegenEvents: Flow<FloorRegenEvent> = _floorRegenEvents.receiveAsFlow()

    private class Triggers {
        val history = ConcurrentHashMap<String, Long>()
        val processing = ConcurrentHashMap.newKeySet<String>()
        val failures = java.util.Collections.synchronizedMap(object : LinkedHashMap<String, String>(0, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > FAILED_PROMPTS_CAP
        })
    }

    private val triggers = ConcurrentHashMap<String, Triggers>()
    private fun triggersFor(sessionId: String) = triggers.computeIfAbsent(sessionId) { Triggers() }
    private val scans = Mutex()
    private val persistence = Mutex()
    private val retiredSessions = ConcurrentHashMap.newKeySet<String>()
    private val removedMessages = ConcurrentHashMap.newKeySet<Pair<String, String>>()

    // A provisional result has exactly one consumer: its own final message or cleanup.
    private class Stream(val sessionId: String, val token: Any) {
        val jobs = mutableMapOf<String, StreamingJob>()
    }

    private class StreamingJob(val record: MediaRecord, val modifiedPrompt: String) {
        val result = CompletableDeferred<Result<MediaGenerationRunner.Output>>()
        @Volatile var discarded = false
    }

    private var activeStream: Stream? = null

    private fun discard(job: StreamingJob) {
        job.discarded = true
        scope.launch {
            job.result.await().getOrNull()?.let { removeOutput(it) }
        }
    }

    fun endStream(token: Any) {
        val stream = activeStream?.takeIf { it.token == token } ?: return
        activeStream = null
        _streamingRecords.value = emptyList()
        stream.jobs.values.forEach(::discard)
    }

    @Volatile
    private var loadedSessionId: String? = null

    // ------------------------------------------------------------------
    // Session state
    // ------------------------------------------------------------------

    fun loadSession(sessionId: String) {
        if (loadedSessionId != sessionId) clearSession()
        loadedSessionId = sessionId
        scope.launch {
            val settings = settingsStore.load()
            persistence.withLock {
                val records = withContext(Dispatchers.IO) { mediaStore.read(sessionId) }
                if (loadedSessionId == sessionId) {
                    _mediaRecords.value = records.sortedBy { it.createdAtMillis }
                    _tagRegexes.value = displayRegexes(settings)
                    _videoDefaultSound.value = settings.videoDefaultSound
                    _declareTagNames.value = settings.effectiveDeclareTags()
                }
            }
        }
    }

    fun clearSession() {
        activeStream?.let { endStream(it.token) }
        loadedSessionId = null
        _mediaRecords.value = emptyList()
        _streamingRecords.value = emptyList()
    }

    private fun applyRecord(record: MediaRecord) {
        _mediaRecords.update { list -> list.filterNot { it.id == record.id } + record }
    }

    // ------------------------------------------------------------------
    // Trigger
    // ------------------------------------------------------------------

    fun onStreamingText(sessionId: String, text: String, isRegeneration: Boolean, token: Any = sessionId) {
        if (isRegeneration || loadedSessionId != sessionId) return
        val stream = activeStream?.takeIf { it.token == token && it.sessionId == sessionId } ?: run {
            activeStream?.let { endStream(it.token) }
            Stream(sessionId, token).also { activeStream = it }
        }
        scope.launch {
            val settings = settingsStore.load()
            if (activeStream !== stream || !settings.enabled || !settings.comfyGenerationReady()) return@launch
            val state = triggersFor(sessionId)
            val phoneRanges = WechatReplyParser.phoneBlockRanges(text)
            val tags = MediaTagScanner.scanMediaTagsMulti(
                text,
                displayRegexes(settings),
                settings.characterTags,
                allowUnclosedBranch = false,
                declarePattern = MediaTagScanner.declareRegexOf(settings.effectiveDeclareTags()),
            ).filter { tag -> phoneRanges.none { tag.matchIndex in it } }
            val now = System.currentTimeMillis()
            for (tag in tags) {
                val tagType = settings.tagMediaType(tag.sourceIndex)
                if (tagType != settings.mediaType) continue
                if (tag.promptHash in stream.jobs || tag.promptHash in state.processing) continue
                val last = state.history[tag.promptHash]
                if (last != null && now - last < settings.cooldownMs) continue
                if (state.failures.containsKey(tag.promptHash)) continue
                val record = MediaRecord(
                    id = streamingRecordId(tag.promptHash),
                    sessionId = sessionId,
                    messageId = STREAMING_MESSAGE_ID,
                    occurrence = tag.occurrence,
                    promptHash = tag.promptHash,
                    rawPrompt = tag.rawPrompt,
                    declare = tag.declare,
                    status = MediaGenStatus.QUEUED,
                    mediaType = tagType,
                    createdAtMillis = now,
                )
                startStreamingJob(stream, record, tag.modifiedPrompt)
            }
        }
    }

    fun onMessageFinalized(session: ChatSession, messageId: String, token: Any = session.id): kotlinx.coroutines.Job {
        val stream = activeStream?.takeIf { it.sessionId == session.id && it.token == token }
        if (stream != null) {
            activeStream = null
            _streamingRecords.value = emptyList()
        }
        return scope.launch {
            try {
                scans.withLock { scanFinalized(session, messageId, stream) }
            } finally {
                stream?.jobs?.values?.forEach(::discard)
            }
        }
    }

    private suspend fun scanFinalized(session: ChatSession, messageId: String, stream: Stream?) {
        val settings = settingsStore.load()
        if (loadedSessionId == session.id) {
            _tagRegexes.value = displayRegexes(settings)
            _declareTagNames.value = settings.effectiveDeclareTags()
            _videoDefaultSound.value = settings.videoDefaultSound
        }
        if (!settings.enabled || !settings.comfyGenerationReady() || session.id in retiredSessions) return
        val state = triggersFor(session.id)
        val message = session.messages.firstOrNull { it.id == messageId } ?: return
        if (message.role != MessageRole.Assistant && message.role != MessageRole.Character) return
        if (message.metadata["interrupted"]?.let { (it as? JsonPrimitive)?.booleanOrNull } == true) return
        if (message.content.isBlank()) return

        // Tags inside <wechat>/<moments> blocks belong to the phone (it imports the block
        // and generates there): the story side skips them, without renumbering the rest.
        val phoneRanges = WechatReplyParser.phoneBlockRanges(message.content)
        val tags = MediaTagScanner.scanMediaTagsMulti(
            message.content,
            displayRegexes(settings),
            settings.characterTags,
            declarePattern = MediaTagScanner.declareRegexOf(settings.effectiveDeclareTags()),
        ).filter { tag -> phoneRanges.none { tag.matchIndex in it } }
        if (tags.isEmpty()) return

        val existing = persistence.withLock {
            val records = withContext(Dispatchers.IO) {
                mediaStore.withSessionLock(session.id) {
                    val before = mediaStore.read(session.id)
                    val next = MediaRecordRescan.rekey(before, tags, session.id, messageId)
                    if (next !== before) {
                        mediaStore.mutateSession(session.id) { next }
                        val retained = next.mapTo(mutableSetOf()) { it.relativePath }
                        deleteMediaFiles(before.filter { it.relativePath !in retained })
                    }
                    next
                }
            }
            if (loadedSessionId == session.id) _mediaRecords.value = records
            records
        }
        val now = System.currentTimeMillis()
        for (tag in tags) {
            // Mode gating by the matched pattern: a video-regex hit only generates in
            // video mode and vice versa, regardless of the tag's literal text.
            val tagType = settings.tagMediaType(tag.sourceIndex)
            if (tagType != settings.mediaType) continue
            val slotId = MediaRecord.slotKey(session.id, messageId, tag.occurrence)
            val previous = existing.firstOrNull { it.id == slotId }
            if (previous?.promptHash == tag.promptHash && previous.mediaType == tagType) continue
            val streaming = stream?.jobs?.get(tag.promptHash)?.takeIf { it.record.mediaType == tagType }
            if (streaming != null) {
                stream.jobs.remove(tag.promptHash)
                landStreamingJob(messageId, tag.occurrence, streaming)
                continue
            }
            if (tag.promptHash in state.processing) continue

            val record = MediaRecord(
                id = slotId,
                sessionId = session.id,
                messageId = messageId,
                occurrence = tag.occurrence,
                promptHash = tag.promptHash,
                rawPrompt = tag.rawPrompt,
                declare = tag.declare,
                status = MediaGenStatus.IDLE,
                mediaType = tagType,
                createdAtMillis = now,
            )

            val lastFailure = state.failures[tag.promptHash]
            if (lastFailure != null) {
                // Surface as a retryable error card without re-attempting (plugin logic A-1).
                upsert(record.copy(status = MediaGenStatus.ERROR, error = lastFailure), create = true)
                continue
            }

            val lastTrigger = state.history[tag.promptHash]
            if (previous == null && lastTrigger != null && now - lastTrigger < settings.cooldownMs) continue

            state.history[tag.promptHash] = now
            if (!upsert(record.copy(status = MediaGenStatus.QUEUED), create = true)) continue
            state.processing.add(tag.promptHash)
            enqueue(record, tag.modifiedPrompt)
        }
    }

    /** Explicit user retry; bypasses cooldown and the failure table (plugin semantics). */
    fun regenerate(recordId: String) {
        // Streaming-provisional cards retry in place (still unpersisted; lands at finalize).
        val streaming = _streamingRecords.value.firstOrNull { it.id == recordId }
        if (streaming != null) {
            val stream = activeStream ?: return
            val old = stream.jobs[streaming.promptHash] ?: return
            if (!old.result.isCompleted || streaming.status != MediaGenStatus.ERROR) return
            startStreamingJob(stream, streaming.copy(status = MediaGenStatus.QUEUED, error = null), old.modifiedPrompt)
            return
        }
        val record = _mediaRecords.value.firstOrNull { it.id == recordId } ?: return
        if (triggersFor(record.sessionId).processing.contains(record.promptHash)) return // double-click guard
        // A batch floor regeneration owns this floor's queue slot; ignore single clicks meanwhile.
        if (_floorRegenBusy.value.contains(record.messageId)) return
        triggersFor(record.sessionId).processing.add(record.promptHash)
        triggers[record.sessionId]?.failures?.remove(record.promptHash)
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
                queue.submit { executeRegenJob(record, tagModified) }
            } else {
                upsert(record.copy(status = MediaGenStatus.QUEUED, error = null))
                enqueue(record, tagModified)
            }
        }
    }

    fun removeForMessages(sessionId: String, messageIds: Set<String>) {
        messageIds.forEach { removedMessages.add(sessionId to it) }
        scope.launch {
            persistence.withLock {
                withContext(Dispatchers.IO) {
                    val removed = mediaStore.read(sessionId).filter { it.messageId in messageIds }
                    mediaStore.removeForMessages(sessionId, messageIds)
                    deleteMediaFiles(removed)
                }
                if (loadedSessionId == sessionId) {
                    _mediaRecords.update { records -> records.filterNot { it.messageId in messageIds } }
                }
            }
        }
    }

    /** Retire before waiting for disk. An in-flight provider may complete after deletion. */
    suspend fun deleteSessionMedia(sessionId: String) {
        retiredSessions.add(sessionId)
        if (loadedSessionId == sessionId) clearSession()
        triggers.remove(sessionId)
        persistence.withLock {
            withContext(Dispatchers.IO) {
                val removed = mediaStore.read(sessionId)
                mediaStore.delete(sessionId)
                deleteMediaFiles(removed)
            }
        }
    }

    private fun deleteGeneratedFile(relative: String?) {
        // Only the runner's own direct children are ours to remove, even after backup restore.
        val name = relative?.removePrefix("user/images/") ?: return
        if (!name.startsWith("mag-") || '/' in name || '\\' in name) return
        runCatching { java.nio.file.Files.deleteIfExists(dataStore.layout.userImages.resolve(name)) }
    }

    private fun deleteMediaFiles(records: List<MediaRecord>) {
        for (record in records) {
            deleteGeneratedFile(record.relativePath)
            deleteGeneratedFile(record.posterPath)
        }
    }

    private suspend fun removeOutput(output: MediaGenerationRunner.Output) = withContext(Dispatchers.IO) {
        deleteGeneratedFile(output.relativePath)
        deleteGeneratedFile(output.posterPath)
    }

    fun deleteMedia(records: List<MediaRecord>) {
        scope.launch {
            persistence.withLock {
                withContext(Dispatchers.IO) {
                    deleteMediaFiles(records.mapNotNull { mediaStore.remove(it.sessionId, it.id) })
                }
                val ids = records.mapTo(mutableSetOf()) { it.id }
                _mediaRecords.update { list -> list.filterNot { it.id in ids } }
            }
        }
    }

    /** Only a fresh scan or explicit new slot may create records. Worker results must still
     * belong to the same prompt and creation, even if an edit moved the slot meanwhile. */
    private suspend fun upsert(record: MediaRecord, create: Boolean = false): Boolean = persistence.withLock {
        val id = record.sessionId
        if (id in retiredSessions || (id to record.messageId) in removedMessages) return@withLock false
        val committed = withContext(Dispatchers.IO) {
            mediaStore.withSessionLock(id) {
                val existing = mediaStore.read(id)
                val target = if (create) record else {
                    val owner = existing.firstOrNull {
                        it.messageId == record.messageId && it.promptHash == record.promptHash &&
                            it.createdAtMillis == record.createdAtMillis && it.mediaType == record.mediaType
                    } ?: return@withSessionLock null
                    record.copy(id = owner.id, occurrence = owner.occurrence)
                }
                val old = existing.firstOrNull { it.id == target.id }
                mediaStore.upsert(target)
                if (old != null && old.relativePath != target.relativePath) deleteMediaFiles(listOf(old))
                target
            }
        } ?: return@withLock false
        if (loadedSessionId == id) applyRecord(committed)
        true
    }

    // ------------------------------------------------------------------
    // Job execution
    // ------------------------------------------------------------------

    private fun enqueue(record: MediaRecord, modifiedPrompt: String) {
        queue.submit {
            executeJob(record, modifiedPrompt)
        }
    }

    private suspend fun executeJob(record: MediaRecord, modifiedPrompt: String) {
        var working = record.copy(status = MediaGenStatus.GENERATING)
        try {
            if (!upsert(working)) return
            check(settingsStore.load().enabled) { UiStrings.get(S.wx_avatar_media_off) }
            // Re-read settings at job time: config edits made while queued apply immediately
            // (plugin `generateViaComfy` reads the active preset inside the task) — the runner
            // owns that whole pipeline: style pick → prompt assembly → upscale → adapter call.
            val output = runner.generate(modifiedPrompt, record.mediaType)
            working = working.copy(finalPrompt = output.finalPrompt, prefixName = output.prefixName)

            triggers[record.sessionId]?.failures?.remove(record.promptHash)
            if (!upsert(done(working, output))) removeOutput(output)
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
    private suspend fun executeRegenJob(record: MediaRecord, modifiedPrompt: String) {
        regenerateOne(record, modifiedPrompt, forceRandomSeed = false, emitEvent = true)
        _regeneratingIds.value = _regeneratingIds.value - record.id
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
    ): Boolean {
        try {
            if (record.sessionId in retiredSessions || (record.sessionId to record.messageId) in removedMessages) return false
            val output = runner.generate(modifiedPrompt, record.mediaType, forceRandomSeed)
            val finished = done(record.copy(finalPrompt = output.finalPrompt, prefixName = output.prefixName), output)
            if (!upsert(finished)) {
                removeOutput(output)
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
        val records = _mediaRecords.value.filter {
            it.messageId == messageId && it.status == MediaGenStatus.DONE && !it.relativePath.isNullOrBlank()
        }
        if (records.isEmpty()) return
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
                    if (regenerateOne(record, modified, forceRandomSeed = true, emitEvent = false)) ok++ else fail++
                }
            } finally {
                _floorRegenBusy.value = _floorRegenBusy.value - messageId
                _floorRegenEvents.send(FloorRegenEvent(floorIndex, ok, fail))
            }
        }
    }

    /**
     * Media preview「未生成/失败」retry: existing records go through [regenerate]; bare dormant
     * tags (no record yet — imported chats, mode flips, cooldown collisions) first get their
     * slot record created, then enqueue like a normal trigger. Both bypass the cooldown.
     */
    fun retryUnfulfilled(item: MediaPreviewItem.Pending) {
        if (item.recordId != null) {
            regenerate(item.recordId)
            return
        }
        val sessionId = loadedSessionId ?: return
        // Already retried (slot record exists): the model just hasn't rebuilt yet.
        if (_mediaRecords.value.any { it.id == MediaRecord.slotKey(sessionId, item.messageId, item.occurrence) }) return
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
        scope.launch {
            if (upsert(record, create = true)) enqueue(record, item.modifiedPrompt)
            else state.processing.remove(item.promptHash)
        }
    }

    /**
     * Build the fullscreen preview model off the main thread (scan can be heavy on long
     * chats). Messages come from the caller so floor numbering matches what the UI renders.
     */
    fun buildPreviewModel(
        messages: List<ChatMessage>,
        streamActive: Boolean,
        onReady: (MediaPreviewModel) -> Unit,
    ) {
        scope.launch {
            val settings = settingsStore.load()
            val sessionId = loadedSessionId
            val state = sessionId?.let(::triggersFor) ?: Triggers()
            val model = withContext(Dispatchers.Default) {
                MediaPreviewModelBuilder.build(
                    messages = messages,
                    records = _mediaRecords.value,
                    streamingRecords = _streamingRecords.value,
                    regexSources = displayRegexes(settings),
                    sourceMediaTypes = displaySourceTypes(settings),
                    characterTags = settings.characterTags,
                    declareTagNames = settings.effectiveDeclareTags(),
                    generatingHashes = state.processing,
                    failedPrompts = synchronized(state.failures) { state.failures.toMap() },
                    streamActive = streamActive,
                )
            }
            if (loadedSessionId == sessionId) onReady(model)
        }
    }

    /** Media type per display-regex source (image/video); indices match [displayRegexes]. */
    private fun displaySourceTypes(settings: MediaGenSettings): List<String> =
        displayRegexes(settings).mapIndexed { i, _ -> settings.tagMediaType(i) }

    /**
     * Whole-floor「declare blocks + media tag originals」text (preview floor copy). Scanned off
     * the current message content on the caller's session; phone blocks are excluded like the
     * preview itself. Empty result = nothing copyable in that floor.
     */
    fun floorTagsText(session: ChatSession, messageId: String, onReady: (String) -> Unit) {
        scope.launch {
            val settings = settingsStore.load()
            val message = session.messages.firstOrNull { it.id == messageId }
            val text = if (message == null) "" else withContext(Dispatchers.Default) {
                MediaTagScanner.floorTagsText(
                    message.content,
                    displayRegexes(settings),
                    settings.effectiveDeclareTags(),
                    WechatReplyParser.phoneBlockRanges(message.content),
                )
            }
            onReady(text)
        }
    }

    private fun startStreamingJob(stream: Stream, record: MediaRecord, modifiedPrompt: String) {
        val job = StreamingJob(record, modifiedPrompt)
        stream.jobs[record.promptHash] = job
        _streamingRecords.update { records -> records.filterNot { it.id == record.id } + record }
        fun publish(next: MediaRecord) {
            if (activeStream === stream && stream.jobs[record.promptHash] === job) {
                _streamingRecords.update { records -> records.map { if (it.id == record.id) next else it } }
            }
        }
        queue.submit {
            if (job.discarded) {
                job.result.cancel()
                return@submit
            }
            publish(record.copy(status = MediaGenStatus.GENERATING))
            val result = runCatching {
                check(settingsStore.load().enabled) { UiStrings.get(S.wx_avatar_media_off) }
                runner.generate(modifiedPrompt, record.mediaType)
            }
            job.result.complete(result)
            publish(result.fold({ done(record, it) }, {
                record.copy(status = MediaGenStatus.ERROR, error = it.message)
            }))
        }
    }

    private suspend fun landStreamingJob(messageId: String, occurrence: Int, job: StreamingJob) {
        val record = job.record.copy(
            id = MediaRecord.slotKey(job.record.sessionId, messageId, occurrence),
            messageId = messageId,
            occurrence = occurrence,
            status = MediaGenStatus.GENERATING,
        )
        if (!upsert(record, create = true)) {
            discard(job)
            return
        }
        val state = triggersFor(record.sessionId)
        state.history[record.promptHash] = System.currentTimeMillis()
        state.processing.add(record.promptHash)
        scope.launch {
            try {
                job.result.await().fold({ output ->
                    if (!upsert(done(record, output))) removeOutput(output)
                }, { fail(record, it.message ?: it.javaClass.simpleName) })
            } finally {
                state.processing.remove(record.promptHash)
            }
        }
    }

    private fun done(record: MediaRecord, output: MediaGenerationRunner.Output): MediaRecord = record.copy(
        status = MediaGenStatus.DONE,
        relativePath = output.relativePath,
        mediaType = output.mediaType,
        format = output.format,
        posterPath = output.posterPath,
        finalPrompt = output.finalPrompt,
        prefixName = output.prefixName,
        error = null,
    )

    private suspend fun fail(record: MediaRecord, message: String) {
        if (upsert(record.copy(status = MediaGenStatus.ERROR, error = message))) {
            triggers[record.sessionId]?.failures?.put(record.promptHash, message)
        }
    }

    /** Image + video patterns for display splitting; blank user patterns drop out. */
    private fun displayRegexes(settings: MediaGenSettings): List<String> =
        listOf(settings.tagRegex, settings.videoRegex)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf(app.tellev.core.media.DEFAULT_MEDIA_TAG_REGEX) }

    private companion object {
        const val FAILED_PROMPTS_CAP = 200

        /** messageId the streaming bubble resolves against (ChatScreen's tavernRuntime.messageId). */
        const val STREAMING_MESSAGE_ID = "streaming"
    }

    private fun streamingRecordId(promptHash: String) = "stream:$promptHash"
}
