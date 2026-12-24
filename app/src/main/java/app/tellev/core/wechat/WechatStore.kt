package app.tellev.core.wechat

import app.tellev.core.storage.JournaledFileWriter
import app.tellev.core.storage.StDirectoryLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.nameWithoutExtension

/**
 * Per-session WeChat phone persistence: one pretty-printed JSON per chat session under
 * `<root>/wechat/<sessionId>.json`, written through [JournaledFileWriter] like the extension
 * settings store. Missing files decode to an empty [WechatData]; a session id with path-hostile
 * characters is sanitized the same way ExtensionSettingsStore sanitizes extension ids.
 */
class WechatStore(private val layout: StDirectoryLayout) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }
    private val writer = JournaledFileWriter(layout.root)
    private val mutex = Mutex()
    internal var onCommit: ((String, WechatData, WechatData) -> Unit)? = null

    internal fun documentKey(sessionId: String): String = sessionId.map { c ->
        if (c.isLetterOrDigit() || c == '-' || c == '_' || c == '.') c else '_'
    }.joinToString("")

    private fun fileFor(sessionId: String): Path {
        val safe = documentKey(sessionId)
        val dir = layout.root.resolve(DIR_NAME)
        dir.toFile().mkdirs()
        return dir.resolve("$safe.json")
    }

    internal fun sameDocument(a: String, b: String): Boolean = documentKey(a) == documentKey(b)

    suspend fun read(sessionId: String): WechatData = withContext(Dispatchers.IO) {
        val file = fileFor(sessionId)
        if (!file.toFile().isFile) return@withContext WechatData()
        runCatching {
            decodeDocument(json.decodeFromString(JsonObject.serializer(), file.toFile().readText()))
        }.getOrDefault(WechatData())
    }

    // Unknown fields may belong to a newer version or another phone UI. Merge only
    // retained entities, by stable id. Never resurrect removed contacts or map keys.
    private fun preserve(raw: JsonElement?, next: JsonElement): JsonElement = when {
        raw is JsonObject && next is JsonObject -> JsonObject(raw + next.mapValues { (key, field) ->
            when (key) {
                "worldBookExcludedEntries", "worldBookExtraEntries" -> field
                "relationships" -> {
                    // A contact removed by the new address book must not regain a deleted entry.
                    val old = raw[key] as? JsonObject
                    if (field !is JsonObject || old == null) field else
                        JsonObject(field.mapValues { (id, record) -> preserve(old[id], record) })
                }
                else -> preserve(raw[key], field)
            }
        })
        raw is JsonArray && next is JsonArray -> {
            val old = raw.filterIsInstance<JsonObject>().mapNotNull { obj -> obj["id"]?.let { it to obj } }.toMap()
            JsonArray(next.map { field ->
                val id = (field as? JsonObject)?.get("id")
                if (id == null) field else preserve(old[id], field)
            })
        }
        else -> next
    }

    private fun save(file: Path, raw: JsonObject?, data: WechatData) {
        val next = json.encodeToJsonElement(data)
        writer.write(file, json.encodeToString(preserve(raw, next)).toByteArray(Charsets.UTF_8))
    }

    /** Decode one stored phone and apply the idempotent legacy repairs (bad AI replies). */
    internal fun decodeDocument(source: JsonObject): WechatData =
        WechatReplyAssembler.normalizeLegacy(
            WechatMomentsOps.withCommentNos(json.decodeFromJsonElement<WechatData>(source)),
        )

    suspend fun write(sessionId: String, data: WechatData) {
        mutex.withLock {
            withContext(Dispatchers.IO) {
                val before = if (onCommit != null) read(sessionId) else null
                ensureActive()
                save(fileFor(sessionId), null, data)
                if (before != null && before != data) onCommit?.invoke(sessionId, before, data)
            }
        }
    }

    /**
     * Read-modify-write helper so concurrent senders can't clobber each other's messages.
     * A document that exists but cannot be read aborts the write ([WechatDocumentUnreadable]):
     * transforming an empty stand-in instead would overwrite the user's whole phone.
     */
    suspend fun update(sessionId: String, transform: (WechatData) -> WechatData): WechatData =
        modify(sessionId, keepUnknown = false) { transform(it) }

    /** Partial edits from either UI must leave unrelated fields intact. */
    internal suspend fun patch(sessionId: String, transform: (WechatData) -> WechatData): WechatData =
        modify(sessionId, keepUnknown = true) { transform(it) }

    /** Recheck both address books under the same lock before committing an inheritance. */
    internal suspend fun patchFrom(
        sessionId: String, sourceId: String, transform: (WechatData, WechatData) -> WechatData,
    ): WechatData = modify(sessionId, keepUnknown = true) { current ->
        transform(current, read(sourceId))
    }

    private suspend fun modify(
        sessionId: String, keepUnknown: Boolean, transform: suspend (WechatData) -> WechatData,
    ): WechatData {
        mutex.withLock {
            return withContext(Dispatchers.IO) {
                val file = fileFor(sessionId)
                // A delayed reply or image may finish after deletion. Only an explicit restore
                // can make a trashed phone writable again.
                if (!file.toFile().exists() && trashFileFor(sessionId).toFile().isFile) return@withContext WechatData()
                var raw: JsonObject? = null
                val current = if (file.toFile().isFile) {
                    runCatching {
                        val source = json.decodeFromString(JsonObject.serializer(), file.toFile().readText())
                        raw = source
                        decodeDocument(source)
                    }.getOrElse { cause ->
                        throw WechatDocumentUnreadable(file.toString(), cause)
                    }
                } else {
                    WechatData()
                }
                val next = transform(current)
                ensureActive()
                save(file, raw.takeIf { keepUnknown }, next)
                if (next != current) onCommit?.invoke(sessionId, current, next)
                next
            }
        }
    }

    /**
     * Hand the document of the unbound pseudo session ([legacyId], `default`) to [sessionId].
     * Builds before session binding worked kept every phone under `default`; the moment binding
     * does work, that phone must not look lost. Only when [sessionId] has no document yet.
     */
    suspend fun adoptLegacyDefault(sessionId: String, legacyId: String = "default") {
        mutex.withLock {
            withContext(Dispatchers.IO) {
                val target = fileFor(sessionId)
                val legacy = fileFor(legacyId)
                if (sessionId != legacyId && legacy.toFile().isFile && !target.toFile().exists()) {
                    Files.move(legacy, target)
                }
            }
        }
    }

    /**
     * "Delete" a phone: it moves to the trash folder instead of vanishing, so a conversation
     * that comes back (undo, or a listing that was wrong) gets its phone back — see
     * [restoreFromTrash]. Trash files are small and are never purged automatically.
     */
    suspend fun delete(sessionId: String) {
        mutex.withLock {
            withContext(Dispatchers.IO) {
                val file = fileFor(sessionId)
                if (file.toFile().isFile) {
                    val trash = trashFileFor(sessionId)
                    Files.createDirectories(trash.parent)
                    Files.move(file, trash, StandardCopyOption.REPLACE_EXISTING)
                }
            }
        }
    }

    /** Put a trashed phone back when its conversation has no phone of its own; true if it did. */
    suspend fun restoreFromTrash(sessionId: String): Boolean = mutex.withLock {
        withContext(Dispatchers.IO) {
            val file = fileFor(sessionId)
            val trash = trashFileFor(sessionId)
            if (file.toFile().exists() || !trash.toFile().isFile) {
                false
            } else {
                Files.move(trash, file)
                true
            }
        }
    }

    /** Whether a phone document exists for [sessionId] (the empty default does not count). */
    suspend fun exists(sessionId: String): Boolean = withContext(Dispatchers.IO) { fileFor(sessionId).toFile().isFile }

    /** Session ids that have a phone document, outside the trash or only inside it. */
    suspend fun listIds(inTrash: Boolean = false): List<String> = withContext(Dispatchers.IO) {
        val dir = if (inTrash) phoneDir().resolve(TRASH_DIR_NAME) else phoneDir()
        if (!dir.isDirectory()) return@withContext emptyList()
        dir.listDirectoryEntries("*.json").map { it.nameWithoutExtension.toString() }.sorted()
    }

    /** Scan live and recoverable phones under the update lock. A corrupt
     * document aborts cleanup so we never guess which files it still needs. */
    internal suspend fun pruneMedia(candidates: Set<String>) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val unused = candidates.filterTo(mutableSetOf(), WechatMediaFiles::owned)
            for (directory in listOf(phoneDir(), phoneDir().resolve(TRASH_DIR_NAME))) {
                if (!directory.isDirectory()) continue
                for (file in directory.listDirectoryEntries("*.json")) {
                    if (unused.isEmpty()) return@withContext
                    val phone = json.decodeFromString(WechatData.serializer(), file.toFile().readText())
                    unused.removeAll { WechatMediaLibrary.references(phone, it) }
                }
            }
            for (path in unused) {
                val file = WechatMediaFiles.resolve(layout.root.toFile(), path) ?: continue
                if (file.isFile) Files.deleteIfExists(file.toPath())
            }
        }
    }

    private fun phoneDir(): Path = layout.root.resolve(DIR_NAME).also { it.toFile().mkdirs() }

    private fun trashFileFor(sessionId: String): Path =
        phoneDir().resolve(TRASH_DIR_NAME).resolve(fileFor(sessionId).fileName)

    /** Exposed for diagnostics/tests: the raw JSON of a session document. */
    suspend fun readRaw(sessionId: String): JsonObject? = withContext(Dispatchers.IO) {
        val file = fileFor(sessionId)
        if (!file.toFile().isFile) return@withContext null
        runCatching { json.decodeFromString(JsonObject.serializer(), file.toFile().readText()) }.getOrNull()
    }

    private companion object {
        const val DIR_NAME = "wechat"

        /** Inside [DIR_NAME]: phones of conversations that were deleted, kept restorable. */
        const val TRASH_DIR_NAME = ".deleted"
    }
}

/** A phone document that exists on disk but failed to decode; the calling write was aborted. */
class WechatDocumentUnreadable(path: String, cause: Throwable) :
    IllegalStateException("WeChat phone document could not be read, write aborted: $path", cause)
