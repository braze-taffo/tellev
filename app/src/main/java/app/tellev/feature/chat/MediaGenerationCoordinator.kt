package app.tellev.feature.chat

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
import kotlinx.coroutines.CoroutineScope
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

    /** Prompt hash → timestamp of last trigger (plugin `promptHistory` cooldown map). */
    private val promptHistory = ConcurrentHashMap<String, Long>()

    /** In-flight lock (plugin `processingHashes`). */
    private val processingHashes = ConcurrentHashMap.newKeySet<String>()

    /** Prompt hash → last error message, capped FIFO (plugin `failedPrompts`). */
    private val failedPrompts = object : LinkedHashMap<String, String>(0, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>): Boolean = size > FAILED_PROMPTS_CAP
    }

    /**
     * Streaming-triggered generation awaiting its floor (plugin `inFlightMedia`): the tag starts
     * generating mid-stream keyed by prompt hash, the record lands when the floor finalizes.
     */
    private class StreamingJob(
        val promptHash: String,
        val rawPrompt: String,
        val declare: String?,
        val mediaType: String,
        val modifiedPrompt: String,
    ) {
        /** Set once the finalized floor claims the job; the runner then writes straight into it. */
        @Volatile var record: MediaRecord? = null
        /** Completion results kept here when the runner finishes before the floor lands. */
        @Volatile var output: MediaGenerationRunner.Output? = null
        @Volatile var error: String? = null
    }

    private val streamingJobs = ConcurrentHashMap<String, StreamingJob>()

    /** Length of the last streaming scan snapshot; a shorter snapshot means a fresh stream. */
    @Volatile private var lastStreamScanLength = -1

    @Volatile
    private var loadedSessionId: String? = null

    // ------------------------------------------------------------------
    // Session state
    // ------------------------------------------------------------------

    fun loadSession(sessionId: String) {
        loadedSessionId = sessionId
        scope.launch {
            val records = withContext(kotlinx.coroutines.Dispatchers.IO) { mediaStore.read(sessionId) }
            val settings = settingsStore.load()
            if (loadedSessionId == sessionId) {
                _mediaRecords.value = records.sortedBy { it.createdAtMillis }
                _tagRegexes.value = displayRegexes(settings)
                _videoDefaultSound.value = settings.videoDefaultSound
                _declareTagNames.value = settings.effectiveDeclareTags()
            }
        }
    }

    fun clearSession() {
        loadedSessionId = null
        _mediaRecords.value = emptyList()
        _streamingRecords.value = emptyList()
    }

    private fun applyRecord(record: MediaRecord) {
        _mediaRecords.value = _mediaRecords.value.filterNot { it.id == record.id } + record
    }

    // ------------------------------------------------------------------
    // Trigger
    // ------------------------------------------------------------------

    /**
     * Scan a finalized AI message and queue a generation per media tag. Guards mirror the
     * plugin: in-flight hash lock, cooldown, previously-failed prompts, and already-recorded
     * slots (re-scans must not re-trigger). The scan merges both tag patterns (display parity),
     * but only tags matching the active [MediaGenSettings.mediaType] trigger generation —
     * inactive tags still consume an occurrence so display splitting stays aligned.
     */
    /**
     * Streaming trigger (plugin's GENERATION_STARTED 500ms poll → processMessageContent(false,
     * onlyTrigger=true)): completed paired tags start generating while the reply is still
     * streaming, so ComfyUI works in parallel with the remaining text. Unclosed tags are ignored
     * mid-stream — the half prompt grows every tick, so its hash changes and cooldown/locks would
     * break (the unclosed branch only activates in the finalized scan). No records are created
     * here; [onMessageFinalized] lands them onto the floor.
     */
    fun onStreamingText(sessionId: String, text: String, isRegeneration: Boolean) {
        if (isRegeneration) return
        scope.launch {
            val settings = settingsStore.load()
            if (!settings.enabled || settings.mediaType == app.tellev.core.media.MEDIA_TYPE_DISABLED) {
                return@launch
            }
            // Text shrank since the last tick → a new stream started; drop unlanded entries of
            // the abandoned attempt (plugin leak-prevention on swipe/rewrite).
            if (text.length < lastStreamScanLength) {
                streamingJobs.clear()
                _streamingRecords.value = emptyList()
            }
            lastStreamScanLength = text.length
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
                if (streamingJobs.containsKey(tag.promptHash) || processingHashes.contains(tag.promptHash)) continue
                val lastTrigger = promptHistory[tag.promptHash]
                if (lastTrigger != null && now - lastTrigger < settings.cooldownMs) continue
                // Failed prompts stay untouched mid-stream; the finalized scan renders the error card.
                if (failedPrompts.containsKey(tag.promptHash)) continue
                promptHistory[tag.promptHash] = now
                processingHashes.add(tag.promptHash)
                val job = StreamingJob(
                    promptHash = tag.promptHash,
                    rawPrompt = tag.rawPrompt,
                    declare = tag.declare,
                    mediaType = tagType,
                    modifiedPrompt = tag.modifiedPrompt,
                )
                streamingJobs[tag.promptHash] = job
                // Provisional slot for the streaming bubble (plugin streamInstantPreview parity):
                // same messageId the streaming bubble resolves against, occurrence from the same scan.
                _streamingRecords.value = _streamingRecords.value.filterNot {
                    it.promptHash == tag.promptHash
                } + MediaRecord(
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
                queue.submit { executeStreamingJob(job) }
            }
        }
    }

    fun onMessageFinalized(session: ChatSession, messageId: String) {
        scope.launch {
            val settings = settingsStore.load()
            if (!settings.enabled || settings.mediaType == app.tellev.core.media.MEDIA_TYPE_DISABLED) {
                return@launch
            }
            val message = session.messages.firstOrNull { it.id == messageId } ?: return@launch
            if (message.role != MessageRole.Assistant && message.role != MessageRole.Character) return@launch
            if (message.metadata["interrupted"]?.let { (it as? JsonPrimitive)?.booleanOrNull } == true) return@launch
            if (message.content.isBlank()) return@launch

            // Tags inside <wechat>/<moments> blocks belong to the phone (it imports the block
            // and generates there): the story side skips them, without renumbering the rest.
            val phoneRanges = WechatReplyParser.phoneBlockRanges(message.content)
            val tags = MediaTagScanner.scanMediaTagsMulti(
                message.content,
                displayRegexes(settings),
                settings.characterTags,
                declarePattern = MediaTagScanner.declareRegexOf(settings.effectiveDeclareTags()),
            ).filter { tag -> phoneRanges.none { tag.matchIndex in it } }
            if (tags.isEmpty()) return@launch

            var existing = withContext(kotlinx.coroutines.Dispatchers.IO) { mediaStore.read(session.id) }
            // Self-heal re-key: an edited floor (or one finalized under an older misnumbering
            // scan) can hold records whose occurrence no longer matches the text. Re-keying by
            // promptHash moves each existing generation to the slot its prompt now occupies —
            // nothing regenerates; only hashes without a record reach the loop below.
            val rekeyed = MediaRecordRescan.rekey(existing, tags, session.id, messageId)
            if (rekeyed !== existing) {
                withContext(kotlinx.coroutines.Dispatchers.IO) {
                    mediaStore.mutateSession(session.id) { current ->
                        MediaRecordRescan.rekey(current, tags, session.id, messageId)
                    }
                }
                existing = rekeyed
            }
            val now = System.currentTimeMillis()
            for (tag in tags) {
                // Mode gating by the matched pattern: a video-regex hit only generates in
                // video mode and vice versa, regardless of the tag's literal text.
                val tagType = settings.tagMediaType(tag.sourceIndex)
                if (tagType != settings.mediaType) continue
                val slotId = MediaRecord.slotKey(session.id, messageId, tag.occurrence)
                if (existing.any { it.id == slotId }) continue
                // A streaming trigger may already run (or have finished) for this prompt:
                // claim it and land the result on this floor instead of re-triggering.
                val streaming = streamingJobs.remove(tag.promptHash)
                if (streaming != null) {
                    landStreamingJob(session.id, messageId, tag.occurrence, streaming)
                    continue
                }
                if (processingHashes.contains(tag.promptHash)) continue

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

                val lastFailure = failedPrompts[tag.promptHash]
                if (lastFailure != null) {
                    // Surface as a retryable error card without re-attempting (plugin logic A-1).
                    upsert(record.copy(status = MediaGenStatus.ERROR, error = lastFailure))
                    continue
                }

                val lastTrigger = promptHistory[tag.promptHash]
                if (lastTrigger != null && now - lastTrigger < settings.cooldownMs) continue

                promptHistory[tag.promptHash] = now
                processingHashes.add(tag.promptHash)
                upsert(record.copy(status = MediaGenStatus.QUEUED))
                enqueue(record, tag.modifiedPrompt)
            }
        }
    }

    /** Explicit user retry; bypasses cooldown and the failure table (plugin semantics). */
    fun regenerate(recordId: String) {
        // Streaming-provisional cards retry in place (still unpersisted; lands at finalize).
        val streaming = _streamingRecords.value.firstOrNull { it.id == recordId }
        if (streaming != null) {
            scope.launch {
                val settings = settingsStore.load()
                val tagModified = streaming.rawPrompt.let {
                    MediaPromptPipeline.injectCharacterTags(it, settings.characterTags).modifiedPrompt
                }
                if (processingHashes.contains(streaming.promptHash)) return@launch
                processingHashes.add(streaming.promptHash)
                failedPrompts.remove(streaming.promptHash)
                updateStreamingRecord(streaming.promptHash) { it.copy(status = MediaGenStatus.QUEUED, error = null) }
                queue.submit {
                    executeStreamingJob(StreamingJob(
                        promptHash = streaming.promptHash,
                        rawPrompt = streaming.rawPrompt,
                        declare = streaming.declare,
                        mediaType = streaming.mediaType,
                        modifiedPrompt = tagModified,
                    ))
                }
            }
            return
        }
        val record = _mediaRecords.value.firstOrNull { it.id == recordId } ?: return
        if (processingHashes.contains(record.promptHash)) return // double-click guard
        // A batch floor regeneration owns this floor's queue slot; ignore single clicks meanwhile.
        if (_floorRegenBusy.value.contains(record.messageId)) return
        processingHashes.add(record.promptHash)
        failedPrompts.remove(record.promptHash)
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

    /** Drop records of deleted floors along with their generated media files. */
    fun removeForMessages(sessionId: String, messageIds: Set<String>) {
        scope.launch {
            val removed = withContext(kotlinx.coroutines.Dispatchers.IO) {
                val records = mediaStore.read(sessionId).filter { it.messageId in messageIds }
                mediaStore.removeForMessages(sessionId, messageIds)
                records
            }
            withContext(kotlinx.coroutines.Dispatchers.IO) { deleteMediaFiles(removed) }
            if (loadedSessionId == sessionId) {
                _mediaRecords.value = _mediaRecords.value.filterNot { it.messageId in messageIds }
            }
        }
    }

    /** Whole-session cascade (chat deletion). */
    fun deleteSessionMedia(sessionId: String) {
        scope.launch {
            val removed = withContext(kotlinx.coroutines.Dispatchers.IO) {
                val records = mediaStore.read(sessionId)
                mediaStore.delete(sessionId)
                records
            }
            withContext(kotlinx.coroutines.Dispatchers.IO) { deleteMediaFiles(removed) }
            if (loadedSessionId == sessionId) clearSession()
        }
    }

    private fun deleteMediaFiles(records: List<MediaRecord>) {
        records.forEach { record ->
            record.relativePath?.let { rel ->
                runCatching {
                    java.io.File(dataStore.layout.root.toFile(), rel).takeIf { it.isFile }?.delete()
                }
            }
        }
    }

    /** Batch library delete; drops the generated media files alongside the records. */
    fun deleteMedia(records: List<MediaRecord>) {
        scope.launch {
            withContext(kotlinx.coroutines.Dispatchers.IO) {
                records.forEach { record -> mediaStore.remove(record.sessionId, record.id) }
                deleteMediaFiles(records)
            }
            if (loadedSessionId != null) {
                _mediaRecords.value = _mediaRecords.value.filterNot { current ->
                    records.any { it.id == current.id }
                }
            }
        }
    }

    private suspend fun upsert(record: MediaRecord) {
        withContext(kotlinx.coroutines.Dispatchers.IO) { mediaStore.upsert(record) }
        if (loadedSessionId == record.sessionId) applyRecord(record)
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
            upsert(working) // publish GENERATING immediately so the slot shows a spinner
            // Re-read settings at job time: config edits made while queued apply immediately
            // (plugin `generateViaComfy` reads the active preset inside the task) — the runner
            // owns that whole pipeline: style pick → prompt assembly → upscale → adapter call.
            val output = runner.generate(modifiedPrompt, record.mediaType)
            working = working.copy(finalPrompt = output.finalPrompt, prefixName = output.prefixName)

            failedPrompts.remove(record.promptHash)
            upsert(done(working, output))
        } catch (e: kotlinx.coroutines.CancellationException) {
            processingHashes.remove(record.promptHash)
            throw e
        } catch (e: Exception) {
            fail(working, e.message ?: e.javaClass.simpleName)
        } finally {
            processingHashes.remove(record.promptHash)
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
            val output = runner.generate(modifiedPrompt, record.mediaType, forceRandomSeed)
            val finished = done(record.copy(finalPrompt = output.finalPrompt, prefixName = output.prefixName), output)
            upsert(finished)
            record.relativePath?.takeIf { it.isNotBlank() && it != finished.relativePath }?.let { oldRel ->
                runCatching {
                    java.io.File(dataStore.layout.root.toFile(), oldRel).takeIf { it.isFile }?.delete()
                }
            }
            failedPrompts.remove(record.promptHash)
            if (emitEvent) _regenEvents.send(RegenEvent(record.id, success = true, errorMessage = null))
            return true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            failedPrompts[record.promptHash] = e.message ?: e.javaClass.simpleName
            // The record stays DONE with its old image; the error only surfaces in the snackbar.
            if (emitEvent) _regenEvents.send(RegenEvent(record.id, success = false, errorMessage = e.message ?: e.javaClass.simpleName))
            return false
        } finally {
            processingHashes.remove(record.promptHash)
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
                    if (processingHashes.contains(record.promptHash)) { fail++; continue }
                    processingHashes.add(record.promptHash)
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
        if (processingHashes.contains(item.promptHash)) return // double-tap guard
        val sessionId = loadedSessionId ?: return
        // Already retried (slot record exists): the model just hasn't rebuilt yet.
        if (_mediaRecords.value.any { it.id == MediaRecord.slotKey(sessionId, item.messageId, item.occurrence) }) return
        processingHashes.add(item.promptHash)
        failedPrompts.remove(item.promptHash)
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
        scope.launch { upsert(record) }
        enqueue(record, item.modifiedPrompt)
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
            val model = withContext(Dispatchers.Default) {
                MediaPreviewModelBuilder.build(
                    messages = messages,
                    records = _mediaRecords.value,
                    streamingRecords = _streamingRecords.value,
                    regexSources = displayRegexes(settings),
                    sourceMediaTypes = displaySourceTypes(settings),
                    characterTags = settings.characterTags,
                    declareTagNames = settings.effectiveDeclareTags(),
                    generatingHashes = processingHashes,
                    failedPrompts = failedPrompts.toMap(),
                    streamActive = streamActive,
                )
            }
            onReady(model)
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

    /**
     * Streaming-triggered job: identical pipeline, but the record may not exist yet — results
     * park on the job until the finalized scan lands them ([landStreamingJob]). `output` is
     * published before reading `record` so the two completion paths can never drop a result.
     */
    private suspend fun executeStreamingJob(job: StreamingJob) {
        updateStreamingRecord(job.promptHash) { it.copy(status = MediaGenStatus.GENERATING) }
        try {
            val output = runner.generate(job.modifiedPrompt, job.mediaType)
            job.output = output
            updateStreamingRecord(job.promptHash) { done(it.copy(finalPrompt = output.finalPrompt, prefixName = output.prefixName), output) }
            job.record?.let { record ->
                failedPrompts.remove(job.promptHash)
                upsert(done(record, output))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            val message = e.message ?: e.javaClass.simpleName
            job.error = message
            failedPrompts[job.promptHash] = message
            updateStreamingRecord(job.promptHash) { it.copy(status = MediaGenStatus.ERROR, error = message) }
            job.record?.let { fail(it, message) }
        } finally {
            processingHashes.remove(job.promptHash)
        }
    }

    /** Patch the provisional record of a streaming job in place. */
    private fun updateStreamingRecord(promptHash: String, transform: (MediaRecord) -> MediaRecord) {
        _streamingRecords.value = _streamingRecords.value.map {
            if (it.promptHash == promptHash) transform(it) else it
        }
    }

    /** Claim a streaming job's result onto the finalized floor's slot (plugin `landInFlightMedia`). */
    private suspend fun landStreamingJob(sessionId: String, messageId: String, occurrence: Int, job: StreamingJob) {
        // The persisted record takes over; drop the provisional so the slot doesn't render twice.
        _streamingRecords.value = _streamingRecords.value.filterNot { it.promptHash == job.promptHash }
        val record = MediaRecord(
            id = MediaRecord.slotKey(sessionId, messageId, occurrence),
            sessionId = sessionId,
            messageId = messageId,
            occurrence = occurrence,
            promptHash = job.promptHash,
            rawPrompt = job.rawPrompt,
            declare = job.declare,
            status = MediaGenStatus.GENERATING,
            mediaType = job.mediaType,
            createdAtMillis = System.currentTimeMillis(),
        )
        job.record = record
        when {
            job.error != null -> upsert(record.copy(status = MediaGenStatus.ERROR, error = job.error))
            job.output != null -> {
                failedPrompts.remove(job.promptHash)
                upsert(done(record, job.output!!))
            }
            else -> upsert(record) // still running; executeStreamingJob finishes it into this record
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
        failedPrompts[record.promptHash] = message
        upsert(record.copy(status = MediaGenStatus.ERROR, error = message))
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
