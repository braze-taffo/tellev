package app.tellev.feature.chat

import app.tellev.core.media.MediaGenSettings
import app.tellev.core.media.MediaGenSettingsStore
import app.tellev.core.media.MediaGenerationRunner
import app.tellev.core.media.MediaGenerationStore
import app.tellev.core.media.MediaRecord
import app.tellev.core.media.MediaRecordRescan
import app.tellev.core.media.MediaTagScanner
import app.tellev.core.storage.StDataStore
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Serializes record changes with file cleanup and publishes only the loaded session. */
internal class MediaSessionRecords(
    private val dataStore: StDataStore,
    private val mediaStore: MediaGenerationStore,
    private val settingsStore: MediaGenSettingsStore,
    private val scope: CoroutineScope,
) {
    @Volatile
    var loadedSessionId: String? = null
        private set

    private val persistence = Mutex()
    private val retiredSessions = ConcurrentHashMap.newKeySet<String>()
    private val removedMessages = ConcurrentHashMap.newKeySet<Pair<String, String>>()

    private val _mediaRecords = MutableStateFlow<List<MediaRecord>>(emptyList())
    /** Records of the currently loaded session, ordered by creation. */
    val mediaRecords: StateFlow<List<MediaRecord>> = _mediaRecords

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

    fun isRetired(sessionId: String) = sessionId in retiredSessions

    fun isRemoved(record: MediaRecord) =
        isRetired(record.sessionId) || (record.sessionId to record.messageId) in removedMessages

    fun updateDisplaySettings(settings: MediaGenSettings) {
        _tagRegexes.value = settings.displayRegexes()
        _videoDefaultSound.value = settings.videoDefaultSound
        _declareTagNames.value = settings.effectiveDeclareTags()
    }

    fun loadSession(sessionId: String) {
        loadedSessionId = sessionId
        scope.launch {
            val settings = settingsStore.load()
            persistence.withLock {
                val records = withContext(Dispatchers.IO) { mediaStore.read(sessionId) }
                if (loadedSessionId == sessionId) {
                    _mediaRecords.value = records.sortedBy { it.createdAtMillis }
                    updateDisplaySettings(settings)
                }
            }
        }
    }

    fun clearSession() {
        loadedSessionId = null
        _mediaRecords.value = emptyList()
    }

    private fun applyRecord(record: MediaRecord) {
        _mediaRecords.update { list -> list.filterNot { it.id == record.id } + record }
    }

    suspend fun rekey(
        sessionId: String,
        messageId: String,
        tags: List<MediaTagScanner.ScannedMediaTag>,
    ): List<MediaRecord> = persistence.withLock {
        val records = withContext(Dispatchers.IO) {
            mediaStore.withSessionLock(sessionId) {
                val before = mediaStore.read(sessionId)
                val next = MediaRecordRescan.rekey(before, tags, sessionId, messageId)
                if (next !== before) {
                    mediaStore.mutateSession(sessionId) { next }
                    val retained = next.mapTo(mutableSetOf()) { it.relativePath }
                    deleteMediaFiles(before.filter { it.relativePath !in retained })
                }
                next
            }
        }
        if (loadedSessionId == sessionId) _mediaRecords.value = records
        records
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
    suspend fun deleteSessionMedia(sessionId: String, onRetired: () -> Unit) {
        retiredSessions.add(sessionId)
        onRetired()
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

    suspend fun removeOutput(output: MediaGenerationRunner.Output) = withContext(Dispatchers.IO) {
        deleteGeneratedFile(output.relativePath)
        deleteGeneratedFile(output.posterPath)
    }

    /** Turning off WeChat hides its library, but does not release its file references. */
    suspend fun deleteMedia(records: List<MediaRecord>, pruneMedia: suspend (Set<String>) -> Unit) {
        val removed = detach(records)
        val candidates = removed.flatMap { listOfNotNull(it.relativePath, it.posterPath) }.toSet()
        if (candidates.isNotEmpty()) {
            val unused = withContext(Dispatchers.IO) { mediaStore.unreferenced(candidates) }
            pruneMedia(unused)
        }
    }

    /** Both galleries use this writer. Regeneration can reuse the selected thumbnail's id. */
    suspend fun detach(records: List<MediaRecord>): List<MediaRecord> = persistence.withLock {
        val detached = mutableListOf<MediaRecord>()
        for ((sessionId, selected) in records.groupBy { it.sessionId }) {
            val targets = selected.toSet()
            val removed = withContext(Dispatchers.IO) {
                val found = mutableListOf<MediaRecord>()
                mediaStore.mutateSession(sessionId) { current ->
                    found += current.filter { it in targets }
                    current.filterNot { it in targets }
                }
                found
            }
            if (loadedSessionId == sessionId) {
                val ids = removed.mapTo(mutableSetOf()) { it.id }
                _mediaRecords.update { list -> list.filterNot { it.sessionId == sessionId && it.id in ids } }
            }
            detached += removed
        }
        detached
    }

    /** Commit only to the owner that is still present after a rescan or deletion. */
    suspend fun upsert(record: MediaRecord, create: Boolean = false): Boolean = persistence.withLock {
        val id = record.sessionId
        if (isRemoved(record)) return@withLock false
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
}

/** Image + video patterns for display splitting; blank user patterns drop out. */
internal fun MediaGenSettings.displayRegexes(): List<String> =
    listOf(tagRegex, videoRegex)
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .ifEmpty { listOf(app.tellev.core.media.DEFAULT_MEDIA_TAG_REGEX) }
