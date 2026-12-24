package app.tellev.core.media

import app.tellev.core.storage.JournaledFileWriter
import app.tellev.core.storage.StDirectoryLayout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.exists
import kotlin.io.path.readText

/**
 * Persisted media records per chat session, mirroring [app.tellev.core.storage.GeneratedImageStore].
 * Files live under `user/images/media-gen/<sha256(sessionId)>.json` so gallery cleanup and
 * deletion cascades can find them beside the generated-image indexes.
 */
class MediaGenerationStore(private val layout: StDirectoryLayout) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val writer = JournaledFileWriter(layout.root)

    fun <T> withSessionLock(sessionId: String, block: () -> T): T =
        synchronized(locks.computeIfAbsent(path(sessionId).toString()) { Any() }, block)

    fun read(sessionId: String): List<MediaRecord> = withSessionLock(sessionId) {
        val file = path(sessionId)
        if (file.exists()) json.decodeFromString<List<MediaRecord>>(file.readText()) else emptyList()
    }

    /** Cross-session view for the gallery; reads every index file directly. */
    fun readAll(): List<MediaRecord> {
        val dir = directory()
        if (!dir.exists()) return emptyList()
        val files = dir.toFile().listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return emptyList()
        return files.flatMap { file ->
            runCatching { json.decodeFromString<List<MediaRecord>>(file.readText()) }.getOrDefault(emptyList())
        }
    }

    /** The gallery's best-effort readAll is unsuitable for deletion. An unreadable
     * sibling could still own a file being detached from the phone. */
    internal fun unreferenced(candidates: Set<String>): Set<String> {
        val unused = candidates.toMutableSet()
        val dir = directory()
        if (dir.exists()) java.nio.file.Files.newDirectoryStream(dir, "*.json").use { files ->
            for (file in files) {
                if (unused.isEmpty()) break
                synchronized(locks.computeIfAbsent(file.toAbsolutePath().normalize().toString()) { Any() }) {
                    if (file.exists()) {
                        json.decodeFromString<List<MediaRecord>>(file.readText()).forEach {
                            it.relativePath?.let(unused::remove)
                            it.posterPath?.let(unused::remove)
                        }
                    }
                }
            }
        }
        return unused
    }

    /** Insert or replace one record (matched by [MediaRecord.id]); persists immediately. */
    fun upsert(record: MediaRecord) = withSessionLock(record.sessionId) {
        val previous = read(record.sessionId)
        val next = previous.filterNot { it.id == record.id } + record
        writer.write(path(record.sessionId), json.encodeToString(next).toByteArray(Charsets.UTF_8))
        Unit
    }

    /**
     * Locked read-modify-write over one session's index: [block] maps the current records to
     * the next list inside the session lock, so a bulk rewrite cannot clobber a concurrent
     * single-record [upsert] (or vice versa). Empty result deletes the index file.
     */
    fun mutateSession(sessionId: String, block: (List<MediaRecord>) -> List<MediaRecord>) = withSessionLock(sessionId) {
        val next = block(read(sessionId))
        val file = path(sessionId)
        if (next.isEmpty()) {
            if (file.exists()) writer.delete(file)
        } else {
            writer.write(file, json.encodeToString(next).toByteArray(Charsets.UTF_8))
        }
        Unit
    }

    fun remove(sessionId: String, recordId: String): MediaRecord? = withSessionLock(sessionId) {
        val previous = read(sessionId)
        val target = previous.firstOrNull { it.id == recordId } ?: return@withSessionLock null
        val next = previous.filterNot { it.id == recordId }
        val file = path(sessionId)
        if (next.isEmpty()) {
            if (file.exists()) writer.delete(file)
        } else {
            writer.write(file, json.encodeToString(next).toByteArray(Charsets.UTF_8))
        }
        target
    }

    /** Remove every record of a session that references any of the given message ids. */
    fun removeForMessages(sessionId: String, messageIds: Set<String>) = withSessionLock(sessionId) {
        if (messageIds.isEmpty()) return@withSessionLock
        val next = read(sessionId).filterNot { it.messageId in messageIds }
        val file = path(sessionId)
        if (next.isEmpty()) {
            if (file.exists()) writer.delete(file)
        } else {
            writer.write(file, json.encodeToString(next).toByteArray(Charsets.UTF_8))
        }
    }

    /** Drop the whole session index (chat deletion cascade). */
    fun delete(sessionId: String) = withSessionLock(sessionId) {
        val file = path(sessionId)
        if (file.exists()) writer.delete(file)
        Unit
    }

    private fun directory(): Path = layout.userImages.resolve("media-gen")

    private fun path(sessionId: String): Path {
        val key = MessageDigest.getInstance("SHA-256").digest(sessionId.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return directory().resolve("$key.json").toAbsolutePath().normalize()
    }

    private companion object {
        val locks = ConcurrentHashMap<String, Any>()
    }
}
