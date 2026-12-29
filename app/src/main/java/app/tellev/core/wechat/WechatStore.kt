package app.tellev.core.wechat

import app.tellev.core.storage.JournaledFileWriter
import app.tellev.core.storage.StDirectoryLayout
import app.tellev.core.wechat.map.WechatMapMigrator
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

    suspend fun read(sessionId: String): WechatData = readChecked(sessionId).first

    /**
     * [read] with the decode outcome kept: a document that exists but cannot be decoded comes
     * back as an empty phone with the flag set, so the caller can tell the user the data is
     * incompatible instead of silently presenting an empty phone. The file is left untouched.
     */
    suspend fun readChecked(sessionId: String): Pair<WechatData, Boolean> = withContext(Dispatchers.IO) {
        val file = fileFor(sessionId)
        if (!file.toFile().isFile) return@withContext WechatData() to false
        runCatching {
            decodeDocument(json.decodeFromString(JsonObject.serializer(), file.toFile().readText()))
        }.fold(onSuccess = { it to false }, onFailure = { WechatData() to true })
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

    /** Decode one stored phone and apply the idempotent legacy repairs (bad AI replies) + map schema migration. */
    private fun decodeDocument(text: String): WechatData =
        decodeDocument(json.decodeFromString(JsonObject.serializer(), text))

    internal fun decodeDocument(source: JsonObject): WechatData =
        WechatReplyAssembler.normalizeLegacy(
            WechatMapMigrator.migrate(
                WechatMomentsOps.withCommentNos(json.decodeFromJsonElement<WechatData>(source)),
            )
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
     * 重置一份手机文档（「清除本对话微信数据」）：同一个锁里读旧文档再写 [transform] 的结果。
     * 与 [update] 的区别是坏档不中止——清除坏档正是这个方法的用途：解码失败的旧文档按空
     * 手机 [WechatData] 传给变换，并把 `flag = true` 一并返回，让调用方不敢按旧文档删媒体。
     *
     * @return （重置前的文档, 是否因解码失败按空文档处理）
     */
    suspend fun reset(sessionId: String, transform: (WechatData) -> WechatData): Pair<WechatData, Boolean> {
        mutex.withLock {
            return withContext(Dispatchers.IO) {
                val file = fileFor(sessionId)
                var before = WechatData()
                var incompatible = false
                if (file.toFile().isFile) {
                    runCatching { decodeDocument(file.toFile().readText()) }.fold(
                        onSuccess = { before = it },
                        onFailure = { incompatible = true },
                    )
                }
                val next = transform(before)
                save(file, null, next)
                before to incompatible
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
                    trashFileFor(sessionId).parent.toFile().mkdirs()
                    Files.move(file, trashFileFor(sessionId), StandardCopyOption.REPLACE_EXISTING)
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

    /** 回收站里的目标文件路径；目录惰性创建（真要移入/恢复时才 mkdirs），探测/查询不产生副作用。 */
    private fun trashFileFor(sessionId: String): Path =
        phoneDir().resolve(TRASH_DIR_NAME).resolve(fileFor(sessionId).fileName)

    /** Exposed for diagnostics/tests: the raw JSON of a session document. */
    suspend fun readRaw(sessionId: String): JsonObject? = withContext(Dispatchers.IO) {
        val file = fileFor(sessionId)
        if (!file.toFile().isFile) return@withContext null
        runCatching { json.decodeFromString(JsonObject.serializer(), file.toFile().readText()) }.getOrNull()
    }

/**
     * 文档原文（不解析）：清除本对话数据后做跨会话媒体引用检查用——坏档解析不出
     * [JsonObject] 时也能从文本里看到它引用的路径，避免误删别的会话还在用的文件。
     */
    suspend fun readRawText(sessionId: String): String? = withContext(Dispatchers.IO) {
        val file = fileFor(sessionId)
        if (!file.toFile().isFile) return@withContext null
        runCatching { file.toFile().readText() }.getOrNull()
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
