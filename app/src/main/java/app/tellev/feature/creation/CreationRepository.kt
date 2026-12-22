package app.tellev.feature.creation

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** Drafts and source manuscripts live in app-private storage, outside ST card directories. */
class CreationRepository private constructor(
    private val root: File,
    private val checkAccess: ((writing: Boolean) -> Unit)?,
) {
    constructor(root: File) : this(root, null)

    // Use a separate edit session for each native editor. A stale delayed save cannot
    // overwrite a plugin edit (or recreate a draft that has since been deleted).
    internal fun forEditor(check: (Boolean) -> Unit): CreationRepository = CreationRepository(root, check)
    private val editRevisions = mutableMapOf<String, String>()
    internal data class Snapshot(val session: CreationSession, val revision: String)
    internal class RevisionConflict : IllegalStateException(UiStrings.get(S.crvm_draft_conflict))
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
    // Windows readers can prevent an atomic replacement; also serialize the shared temp path.
    private val sessionLock = sessionLocks.computeIfAbsent(root.absoluteFile.normalize().path) { Any() }

    /** Streaming decode target: turns/lore elements count only, bodies are skipped. */
    @Serializable
    private data class SessionSummaryDto(
        val id: String = "",
        val kind: CreationKind = CreationKind.Character,
        val card: CardNameDto = CardNameDto(),
        val worldName: String = "",
        val lore: List<CountOnlyDto> = emptyList(),
        val turns: List<CountOnlyDto> = emptyList(),
        val sourceCursor: Int = 0,
        val sourceLength: Int = 0,
        val updatedAt: Long = 0,
    )

    @Serializable
    private data class CardNameDto(val name: String = "")

    @Serializable
    private class CountOnlyDto

    suspend fun list(): List<CreationSessionSummary> = withContext(Dispatchers.IO) {
        synchronized(sessionLock) {
            checkAccess?.invoke(false)
            root.listFiles { file -> file.isFile && file.name.endsWith(".json") }
                ?.mapNotNull { file ->
                    // ignoreUnknownKeys makes unknown fields (including whole lore
                    // bodies and merge bases) stream past without being retained.
                    runCatching {
                        val dto = json.decodeFromString<SessionSummaryDto>(file.readText())
                        CreationSessionSummary(
                            id = dto.id.ifBlank { file.nameWithoutExtension },
                            kind = dto.kind,
                            cardName = dto.card.name,
                            worldName = dto.worldName,
                            turnsCount = dto.turns.size,
                            loreCount = dto.lore.size,
                            sourceCursor = dto.sourceCursor,
                            sourceLength = dto.sourceLength,
                            updatedAt = dto.updatedAt,
                        )
                    }.getOrNull()
                }
                ?.sortedByDescending(CreationSessionSummary::updatedAt).orEmpty()
        }
    }

    suspend fun load(id: String): CreationSession = withContext(Dispatchers.IO) {
        synchronized(sessionLock) {
            checkAccess?.invoke(false)
            val bytes = sessionFile(id).readBytes()
            val draft = json.decodeFromString<CreationSession>(bytes.decodeToString())
            check(draft.id == id)
            if (checkAccess != null) editRevisions[id] = sha256(bytes)
            draft
        }
    }

    internal suspend fun snapshot(id: String): Snapshot = withContext(Dispatchers.IO) {
        synchronized(sessionLock) {
            checkAccess?.invoke(false)
            val bytes = sessionFile(id).readBytes()
            val session = json.decodeFromString<CreationSession>(bytes.decodeToString())
            check(session.id == id)
            Snapshot(session, sha256(bytes))
        }
    }

    suspend fun save(session: CreationSession) = withContext(Dispatchers.IO) {
        synchronized(sessionLock) {
            val revision = saveLocked(session, editRevisions[session.id], checkVersion = checkAccess != null)
            if (checkAccess != null) editRevisions[session.id] = revision
            Unit
        }
    }

    /** A null expected revision is a create-only operation. */
    internal suspend fun saveCurrent(session: CreationSession, expectedRevision: String?): String =
        withContext(Dispatchers.IO) {
            synchronized(sessionLock) { saveLocked(session, expectedRevision, checkVersion = true) }
        }

    private fun checkVersion(id: String, expectedRevision: String?) {
        val file = sessionFile(id)
        val current = if (file.exists()) sha256(file.readBytes()) else null
        if (current != expectedRevision) throw RevisionConflict()
    }

    private fun saveLocked(session: CreationSession, expected: String?, checkVersion: Boolean): String {
        checkAccess?.invoke(true)
        if (checkVersion) this.checkVersion(session.id, expected)
        root.mkdirs()
        val destination = sessionFile(session.id)
        val temporary = File(root, "${safeId(session.id)}.json.tmp")
        val bytes = json.encodeToString(session).toByteArray()
        temporary.writeBytes(bytes)
        try {
            checkAccess?.invoke(true)
            try {
                Files.move(
                    temporary.toPath(), destination.toPath(),
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            temporary.delete()
        }
        return if (checkVersion) sha256(bytes) else ""
    }

    suspend fun saveSource(id: String, text: String): Pair<String, Int> =
        withContext(Dispatchers.IO) {
            checkAccess?.invoke(true)
            root.mkdirs()
            val bytes = text.toByteArray(Charsets.UTF_8)
            val hash = sha256(bytes)
            synchronized(sessionLock) {
                checkAccess?.invoke(true)
                sourceFile(id, hash).writeBytes(bytes)
            }
            hash to text.length
        }

    suspend fun saveCover(id: String, pngBytes: ByteArray): String = withContext(Dispatchers.IO) {
        require(pngBytes.size in 1..10_000_000 && pngBytes.take(8).toByteArray().contentEquals(
            byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A),
        )) { UiStrings.get(S.crrepo_error_invalid_cover) }
        synchronized(sessionLock) {
            checkAccess?.invoke(true)
            root.mkdirs()
            val hash = sha256(pngBytes)
            val destination = coverFile(id, hash)
            if (!destination.isFile) {
                val temporary = File(root, "${safeId(id)}.$hash.cover.png.tmp")
                temporary.writeBytes(pngBytes)
                try {
                    Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
                } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                    Files.move(temporary.toPath(), destination.toPath())
                }
            }
            hash
        }
    }

    suspend fun readCover(id: String, expectedSha256: String): ByteArray = withContext(Dispatchers.IO) {
        checkAccess?.invoke(false)
        val bytes = coverFile(id, expectedSha256).readBytes()
        require(sha256(bytes) == expectedSha256) { UiStrings.get(S.crrepo_error_cover_checksum) }
        bytes
    }

    suspend fun pruneCovers(id: String, keepSha256: String) = withContext(Dispatchers.IO) {
        synchronized(sessionLock) {
            checkAccess?.invoke(true)
            // A later successful edit may already own a new cover.
            editRevisions[id]?.let { checkVersion(id, it) }
            pruneCoversLocked(id, keepSha256)
        }
    }

    private fun pruneCoversLocked(id: String, keepSha256: String) {
        val prefix = "${safeId(id)}."
        root.listFiles { file -> file.name.startsWith(prefix) && file.name.endsWith(".cover.png") &&
            file.name != "$id.$keepSha256.cover.png" }?.forEach(File::delete)
    }

    suspend fun readSource(id: String, expectedSha256: String): String = withContext(Dispatchers.IO) {
        checkAccess?.invoke(false)
        val bytes = sourceFile(id, expectedSha256).readBytes()
        require(sha256(bytes) == expectedSha256) { UiStrings.get(S.crrepo_error_source_checksum) }
        bytes.decodeToString()
    }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        synchronized(sessionLock) { deleteLocked(id, editRevisions[id]) }
    }

    internal suspend fun deleteCurrent(id: String, expectedRevision: String) = withContext(Dispatchers.IO) {
        synchronized(sessionLock) { deleteLocked(id, expectedRevision) }
    }

    private fun deleteLocked(id: String, expectedRevision: String?) {
        checkAccess?.invoke(true)
        if (expectedRevision != null) checkVersion(id, expectedRevision)
        Files.deleteIfExists(sessionFile(id).toPath())
        editRevisions.remove(id)
        root.listFiles { file -> file.name.startsWith("${safeId(id)}.") && file.name.endsWith(".source.txt") }
            ?.forEach(File::delete)
        pruneCoversLocked(id, "")
    }

    private fun sessionFile(id: String): File = File(root, "${safeId(id)}.json")
    private fun coverFile(id: String, sha256: String): File {
        require(Regex("[a-f0-9]{64}").matches(sha256)) { "Invalid cover digest" }
        return File(root, "${safeId(id)}.$sha256.cover.png")
    }
    private fun sourceFile(id: String, sha256: String): File {
        require(Regex("[a-f0-9]{64}").matches(sha256)) { "Invalid source digest" }
        return File(root, "${safeId(id)}.$sha256.source.txt")
    }
    private fun safeId(id: String): String {
        require(Regex("[A-Za-z0-9_-]+").matches(id)) { "Invalid creation session id" }
        return id
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        val sessionLocks = ConcurrentHashMap<String, Any>()
    }
}
