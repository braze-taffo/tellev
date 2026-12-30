package app.tellev.feature.chat

import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.capabilities.RoutedMediaGenerator
import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.media.MediaGenSettings
import app.tellev.core.media.MediaGenSettingsStore
import app.tellev.core.media.MediaGenStatus
import app.tellev.core.media.MediaGenerationQueue
import app.tellev.core.media.MediaGenerationRunner
import app.tellev.core.media.MediaGenerationStore
import app.tellev.core.media.MediaRecord
import app.tellev.core.media.MediaTagScanner
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.ChatSession
import app.tellev.core.model.MessageRole
import app.tellev.core.provider.ProviderRegistry
import app.tellev.core.security.SecretStore
import app.tellev.core.storage.StDataStore
import app.tellev.core.wechat.WechatReplyParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** Scans chat tags and hands provisional media to the matching finalized message. */
internal class MediaGenerationCoordinator(
    private val dataStore: StDataStore,
    providerRegistry: ProviderRegistry,
    secretStore: SecretStore,
    mediaStore: MediaGenerationStore,
    private val settingsStore: MediaGenSettingsStore,
    private val scope: CoroutineScope,
    pluginHub: PluginHub? = null,
    private val excludedRangesProvider: (String) -> List<IntRange> = WechatReplyParser::phoneBlockRanges,
) {
    private val queue = MediaGenerationQueue(scope)

    /** Shared one-shot generation engine (also backs the settings「测试生成」tab). */
    private val nativeRunner = MediaGenerationRunner(
        dataStore = dataStore,
        providerRegistry = providerRegistry,
        secretStore = secretStore,
        settingsStore = settingsStore,
        posterExtractor = AndroidMediaPosterExtractor,
    )

    private val runner = RoutedMediaGenerator(
        pluginHub, RoutedMediaGenerator.CHAT_CALLER, dataStore.layout, nativeRunner,
        poster = AndroidMediaPosterExtractor,
    )

    private val sessions = MediaSessionRecords(dataStore, mediaStore, settingsStore, scope)
    private val jobs = MediaGenerationJobs(sessions, settingsStore, scope, queue, runner)
    private val scans = Mutex()
    private val loadedSessionId get() = sessions.loadedSessionId

    val mediaRecords = sessions.mediaRecords
    val tagRegexes = sessions.tagRegexes
    val videoDefaultSound = sessions.videoDefaultSound
    val declareTagNames = sessions.declareTagNames

    val regeneratingIds = jobs.regeneratingIds
    val regenEvents = jobs.regenEvents
    val floorRegenBusy = jobs.floorRegenBusy
    val floorRegenEvents = jobs.floorRegenEvents

    /** One-shot outcome of an in-place regeneration; the chat screen turns it into a snackbar. */
    data class RegenEvent(val recordId: String, val success: Boolean, val errorMessage: String?)

    /** Summary of a finished floor regeneration: 成功 ok 张 / 失败 fail 张. */
    data class FloorRegenEvent(val floorIndex: Int, val ok: Int, val fail: Int)

    /**
     * Provisional records of streaming-triggered generations (not persisted; messageId is
     * [STREAMING_MESSAGE_ID]). The streaming bubble resolves them like floor slots so a finished
     * image swaps in immediately, then [landStreamingJob] hands over to the persisted record.
     */
    private val _streamingRecords = MutableStateFlow<List<MediaRecord>>(emptyList())
    val streamingRecords: StateFlow<List<MediaRecord>> = _streamingRecords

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
            job.result.await().getOrNull()?.let { sessions.removeOutput(it) }
        }
    }

    fun endStream(token: Any) {
        val stream = activeStream?.takeIf { it.token == token } ?: return
        activeStream = null
        _streamingRecords.value = emptyList()
        stream.jobs.values.forEach(::discard)
    }

    fun loadSession(sessionId: String) {
        if (loadedSessionId != sessionId) clearSession()
        sessions.loadSession(sessionId)
    }

    fun clearSession() {
        activeStream?.let { endStream(it.token) }
        sessions.clearSession()
        _streamingRecords.value = emptyList()
    }

    suspend fun deleteSessionMedia(sessionId: String) {
        sessions.deleteSessionMedia(sessionId) {
            if (loadedSessionId == sessionId) clearSession()
            jobs.forgetSession(sessionId)
        }
    }

    fun removeForMessages(sessionId: String, messageIds: Set<String>) = sessions.removeForMessages(sessionId, messageIds)

    suspend fun deleteMedia(records: List<MediaRecord>, pruneMedia: suspend (Set<String>) -> Unit) =
        sessions.deleteMedia(records, pruneMedia)

    /** Fork API: drop the records and any generated files no longer referenced by gallery/story. */
    fun deleteMedia(records: List<MediaRecord>) {
        scope.launch {
            sessions.deleteMedia(records) { unused ->
                withContext(Dispatchers.IO) {
                    for (relative in unused) {
                        val name = relative.removePrefix("user/images/")
                        if (!name.startsWith("mag-") || '/' in name || '\\' in name) continue
                        runCatching { java.nio.file.Files.deleteIfExists(dataStore.layout.userImages.resolve(name)) }
                    }
                }
            }
        }
    }

    suspend fun detachLibraryRecords(records: List<MediaRecord>) = sessions.detach(records)

    fun onStreamingText(sessionId: String, text: String, isRegeneration: Boolean, token: Any = sessionId) {
        if (isRegeneration || loadedSessionId != sessionId) return
        val stream = activeStream?.takeIf { it.token == token && it.sessionId == sessionId } ?: run {
            activeStream?.let { endStream(it.token) }
            Stream(sessionId, token).also { activeStream = it }
        }
        scope.launch {
            val settings = settingsStore.load()
            if (activeStream !== stream || !settings.enabled || !runner.ready(settings.mediaType, settings.comfyGenerationReady())) return@launch
            val state = jobs.triggersFor(sessionId)
            val excludedRanges = excludedRangesProvider(text)
            val tags = MediaTagScanner.scanMediaTagsMulti(
                text,
                settings.displayRegexes(),
                settings.characterTags,
                allowUnclosedBranch = false,
                declarePattern = MediaTagScanner.declareRegexOf(settings.effectiveDeclareTags()),
            ).filter { tag -> excludedRanges.none { tag.matchIndex in it } }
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
        if (loadedSessionId == session.id) sessions.updateDisplaySettings(settings)
        if (!settings.enabled || !runner.ready(settings.mediaType, settings.comfyGenerationReady()) || sessions.isRetired(session.id)) return
        val state = jobs.triggersFor(session.id)
        val message = session.messages.firstOrNull { it.id == messageId } ?: return
        if (message.role != MessageRole.Assistant && message.role != MessageRole.Character) return
        if (message.metadata["interrupted"]?.let { (it as? JsonPrimitive)?.booleanOrNull } == true) return
        if (message.content.isBlank()) return

        // Skip content ranges exclusively claimed by other plugins (e.g. <wechat>/<moments>/<inventory>).
        val excludedRanges = excludedRangesProvider(message.content)
        val tags = MediaTagScanner.scanMediaTagsMulti(
            message.content,
            settings.displayRegexes(),
            settings.characterTags,
            declarePattern = MediaTagScanner.declareRegexOf(settings.effectiveDeclareTags()),
        ).filter { tag -> excludedRanges.none { tag.matchIndex in it } }
        if (tags.isEmpty()) return

        val existing = sessions.rekey(session.id, messageId, tags)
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
                sessions.upsert(record.copy(status = MediaGenStatus.ERROR, error = lastFailure), create = true)
                continue
            }

            val lastTrigger = state.history[tag.promptHash]
            if (previous == null && lastTrigger != null && now - lastTrigger < settings.cooldownMs) continue

            state.history[tag.promptHash] = now
            if (!sessions.upsert(record.copy(status = MediaGenStatus.QUEUED), create = true)) continue
            state.processing.add(tag.promptHash)
            jobs.enqueue(record, tag.modifiedPrompt)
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
        jobs.regenerate(recordId)
    }

    fun regenerateFloor(floorIndex: Int, messageId: String) = jobs.regenerateFloor(floorIndex, messageId)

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
        jobs.retryDormant(item)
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
            val state = sessionId?.let(jobs::triggersFor) ?: MediaGenerationJobs.Triggers()
            val model = withContext(Dispatchers.Default) {
                MediaPreviewModelBuilder.build(
                    messages = messages,
                    records = mediaRecords.value,
                    streamingRecords = _streamingRecords.value,
                    regexSources = settings.displayRegexes(),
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

    /** Media type per display-regex source (image/video); indices match [MediaGenSettings.displayRegexes]. */
    private fun displaySourceTypes(settings: MediaGenSettings): List<String> =
        settings.displayRegexes().mapIndexed { i, _ -> settings.tagMediaType(i) }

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
                    settings.displayRegexes(),
                    settings.effectiveDeclareTags(),
                    WechatReplyParser.phoneBlockRanges(message.content),
                )
            }
            onReady(text)
        }
    }

    private fun startStreamingJob(stream: Stream, record: MediaRecord, modifiedPrompt: String) {
        val route = runner.selection(record.mediaType)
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
                runner.generate(record.sessionId, modifiedPrompt, record.mediaType, route = route)
            }
            job.result.complete(result)
            publish(result.fold({ jobs.done(record, it) }, {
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
        if (!sessions.upsert(record, create = true)) {
            discard(job)
            return
        }
        val state = jobs.triggersFor(record.sessionId)
        state.history[record.promptHash] = System.currentTimeMillis()
        state.processing.add(record.promptHash)
        scope.launch {
            try {
                job.result.await().fold({ output ->
                    if (!sessions.upsert(jobs.done(record, output))) sessions.removeOutput(output)
                }, { jobs.fail(record, it.message ?: it.javaClass.simpleName) })
            } finally {
                state.processing.remove(record.promptHash)
            }
        }
    }

    private companion object {
        /** messageId the streaming bubble resolves against (ChatScreen's tavernRuntime.messageId). */
        const val STREAMING_MESSAGE_ID = "streaming"
    }

    private fun streamingRecordId(promptHash: String) = "stream:$promptHash"
}
