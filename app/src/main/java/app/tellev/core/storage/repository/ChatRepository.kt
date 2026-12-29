package app.tellev.core.storage.repository

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.ChatSession
import app.tellev.core.model.GroupChat
import app.tellev.core.model.TELLEV_BRANCH_META_KEY
import app.tellev.core.model.TELLEV_ORIGIN_KEY
import app.tellev.core.model.TELLEV_ORIGIN_WECHAT_BRANCH
import app.tellev.core.memory.MemoryStore
import app.tellev.core.memory.MemoryMode
import app.tellev.core.storage.GeneratedImage
import app.tellev.core.storage.GeneratedImageStore
import app.tellev.core.storage.JournaledFileWriter
import app.tellev.core.storage.StDirectoryLayout
import app.tellev.core.storage.safeStorageChild
import app.tellev.core.storage.applyChatSessionMutation
import app.tellev.core.storage.migrateLegacyNormalProcessing
import app.tellev.core.storage.codec.ChatJsonlCodec
import app.tellev.core.storage.codec.WorldBookCodec
import app.tellev.core.storage.isGeneratedImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readText

internal class ChatRepository(
    private val layout: StDirectoryLayout,
    private val json: Json,
    private val durableFiles: JournaledFileWriter,
    private val chatWrites: Mutex,
    private val chatChanges: MutableSharedFlow<String>,
    private val statsCache: SessionStatsCache,
) {
    private data class EncodedMessage(val message: ChatMessage, val line: String, val persisted: ChatMessage?)
    private var encodedSessionId: String? = null
    private var encodedMessages: Map<String, EncodedMessage> = emptyMap()

    suspend fun listChatSessionSummaries(characterId: String?, groupId: String?) = withContext(Dispatchers.IO) {
        val roots = buildList {
            if (characterId != null) add(safeStorageChild(layout.chats, characterId))
            if (groupId != null) add(safeStorageChild(layout.groupChats, groupId))
            if (characterId == null && groupId == null) {
                add(layout.chats)
                add(layout.groupChats)
            }
        }
        val reader = ChatSessionSummaryReader(json, statsCache)
        // 微信剧情分支会话（tellev_origin=wechat_branch）不进正文会话列表，另走
        // listWechatBranchSessions 专用查询。
        val summaries = roots.flatMap { root -> sessionFiles(root).mapNotNull { path ->
            runCatching { reader.read(path) }.getOrElse { if (!path.exists()) null else throw it }
        } }.filter { it.tellevOrigin != TELLEV_ORIGIN_WECHAT_BRANCH }
            .sortedByDescending { it.lastMessageAtMillis }
        if (characterId == null && groupId == null) statsCache.retainOnly(summaries.map { it.id }.toSet())
        statsCache.flushIfDirty()
        summaries
    }

    suspend fun listChatSessions(characterId: String?, groupId: String?): List<ChatSession> = withContext(Dispatchers.IO) {
        val roots = buildList {
            if (characterId != null) add(safeStorageChild(layout.chats, characterId))
            if (groupId != null) add(safeStorageChild(layout.groupChats, groupId))
            if (characterId == null && groupId == null) {
                add(layout.chats)
                add(layout.groupChats)
            }
        }
        roots.flatMap { root -> sessionFiles(root).mapNotNull { path ->
            // 并发删除的会话直接跳过；仍然存在但损坏的会话照旧如实失败。
            if (!path.exists()) null
            else runCatching { readJsonlChat(path) }.getOrElse { if (!path.exists()) null else throw it }
        } }.filter { !isWechatBranchSession(it) }
            .sortedByDescending { session -> session.messages.lastOrNull()?.createdAtMillis ?: 0L }
    }

    /** 微信剧情分支专用查询：扫全部会话文件只收 tellev_origin=wechat_branch 的分支。 */
    suspend fun listWechatBranchSessions(baseSessionId: String?): List<ChatSession> = withContext(Dispatchers.IO) {
        val roots = listOf(layout.chats, layout.groupChats)
        roots.flatMap { root -> sessionFiles(root).mapNotNull { path ->
            if (!path.exists()) null
            else runCatching { readJsonlChat(path) }.getOrElse { if (!path.exists()) null else throw it }
        } }.filter { session ->
            if (!isWechatBranchSession(session)) return@filter false
            if (baseSessionId == null) return@filter true
            val meta = session.metadata[TELLEV_BRANCH_META_KEY] as? JsonObject
            (meta?.get("baseSessionId") as? JsonPrimitive)?.contentOrNull == baseSessionId
        }.sortedByDescending { session ->
            val meta = session.metadata[TELLEV_BRANCH_META_KEY] as? JsonObject
            (meta?.get("createdAtMillis") as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L
        }
    }

    private fun isWechatBranchSession(session: ChatSession): Boolean =
        (session.metadata[TELLEV_ORIGIN_KEY] as? JsonPrimitive)?.contentOrNull == TELLEV_ORIGIN_WECHAT_BRANCH
    /**
     * Session files under [root]: its own `*.jsonl` and those in its direct subdirectories.
     * Character sessions live in `chats/<characterId>/`, so listing `chats/` without a filter
     * only finds them one level down.
     */
    private fun sessionFiles(root: Path): List<Path> {
        if (!root.exists()) return emptyList()
        val nested = root.listDirectoryEntries().filter { it.isDirectory() }.flatMap { dir ->
            runCatching { dir.listDirectoryEntries("*.jsonl") }.getOrDefault(emptyList())
        }
        return root.listDirectoryEntries("*.jsonl") + nested
    }

    suspend fun readChatSession(id: String): ChatSession = withContext(Dispatchers.IO) {
        val path = StorageFileOps.findByFileName(listOf(layout.chats, layout.groupChats), "$id.jsonl")
            ?: error(UiStrings.get(S.chatrepo_error_session_not_found, id))
        readJsonlChat(path)
    }

    suspend fun saveChatSession(session: ChatSession): Unit = withContext(Dispatchers.IO) {
        chatWrites.withLock { writeChatSession(session); Unit }
    }

    suspend fun commitChatMutation(
        base: ChatSession,
        desired: ChatSession,
        expectedRevision: Long?,
        operationId: String?,
    ): ChatSession = withContext(Dispatchers.IO) {
        chatWrites.withLock {
            val path = StorageFileOps.findByFileName(listOf(layout.chats, layout.groupChats), "${base.id}.jsonl")
                ?: error(UiStrings.get(S.chatrepo_error_session_not_found, base.id))
            var merged = applyChatSessionMutation(base, desired, readJsonlChat(path))
            // Read the revision after parsing: a read-time migration may have just bumped it.
            var receipt = try {
                writeChatSession(merged, expectedRevision ?: durableFiles.revision(path), operationId ?: UUID.randomUUID().toString())
            } catch (error: IllegalStateException) {
                // A half-committed journal record blocks new writes until recover() replays it.
                // Mirror the read-time migration retry instead of surfacing "Unrecovered write"
                // up to the coordinator, where it would poison the whole session owner.
                if (error.message?.contains("Unrecovered write") != true) throw error
                durableFiles.recover()
                // The replay may have changed both the bytes and the revision just read,
                // so redo the three-way merge against what is now on disk.
                merged = applyChatSessionMutation(base, desired, readJsonlChat(path))
                writeChatSession(merged, expectedRevision ?: durableFiles.revision(path), operationId ?: UUID.randomUUID().toString())
            }
            merged.copy(storageRevision = receipt.revision)
        }
    }

    fun writeChatSession(
        session: ChatSession,
        expectedRevision: Long? = null,
        operationId: String = UUID.randomUUID().toString(),
    ): JournaledFileWriter.Receipt {
        val parent = session.groupId?.let { safeStorageChild(layout.groupChats, it) }
            ?: session.characterId?.let { safeStorageChild(layout.chats, it) }
            ?: layout.chats.resolve("_orphan")
        val path = safeStorageChild(parent, session.id, ".jsonl")
        parent.createDirectories()
        val lockedMode = if (Files.isRegularFile(path)) runCatching {
            Files.newBufferedReader(path).use { reader ->
                val header = json.parseToJsonElement(reader.readLine()).jsonObject
                val metadata = header["chat_metadata"] as? JsonObject
                metadata?.get(MemoryMode.METADATA_KEY)?.jsonPrimitive?.content
                    ?.let { value -> MemoryMode.entries.firstOrNull { it.name == value } }
            }
        }.getOrNull() else null
        val incomingMode = MemoryMode.of(session)
        require(lockedMode == null || incomingMode == null || lockedMode == incomingMode) { UiStrings.get(S.chatrepo_error_memory_mode_locked) }
        val effective = if (lockedMode != null && incomingMode == null) session.copy(
            metadata = JsonObject(session.metadata + (MemoryMode.METADATA_KEY to JsonPrimitive(lockedMode.name))),
        ) else session
        // The ST file remains an atomic checkpoint. Only changed rows need JSON
        // encoding; the cache is bounded by bytes and contains one session only.
        val previousLines = if (encodedSessionId == session.id) encodedMessages else emptyMap()
        val encodedObjects = ArrayList<JsonObject?>(effective.messages.size)
        val lines = ChatJsonlCodec.serializeChatSessionJsonl(effective, json,
            cachedLine = { message -> previousLines[message.id]?.takeIf { it.message === message || it.message == message }?.line },
            onLineObject = { encodedObjects.add(it) },
        )
        val output = java.io.ByteArrayOutputStream()
        lines.forEachIndexed { index, line ->
            if (index > 0) output.write('\n'.code)
            output.write(line.toByteArray(Charsets.UTF_8))
        }
        val receipt = durableFiles.write(path, output.toByteArray(), operationId, expectedRevision)
        // 写入路径顺手记条数缓存：effective.messages.size 就是要写进文件的行数。
        // 重新采样 size/mtime（journal 的临时文件+改名会让 mtime 变化）。
        runCatching {
            statsCache.record(
                session.id,
                Files.size(path),
                Files.getLastModifiedTime(path).toMillis(),
                effective.messages.size,
            )
            statsCache.flushIfDirty()
        }
        val nextLines = HashMap<String, EncodedMessage>()
        var cachedChars = 0L
        var canCacheSession = effective.messages.none { it.isGeneratedImage() }
        val settledSession = if (canCacheSession) synchronized(sessionCache) { sessionCache[path]?.session } else null
        val settledMessages = settledSession?.messages?.associateBy { it.id }.orEmpty()
        val persistedMessages = ArrayList<ChatMessage>(effective.messages.size)
        val sessionId = path.nameWithoutExtension
        effective.messages.forEachIndexed { index, message ->
            val line = lines[index + 1]
            val persisted = if (canCacheSession) {
                val encoded = encodedObjects[index]
                val previous = if (encoded == null) previousLines[message.id]?.persisted?.takeIf { it.id == message.id } else null
                // The on-disk object also lets rows outside the line-cache budget reuse a settled message.
                settledMessages[message.id]?.takeIf { it.raw == (encoded ?: previous?.raw) }
                    ?: previous ?: runCatching {
                        ChatJsonlCodec.parseStChatMessage(line.toByteArray(Charsets.UTF_8).toString(Charsets.UTF_8), sessionId, index, json)
                    }.getOrNull()
            } else null
            if (persisted == null || needsImageMigration(persisted)) canCacheSession = false
            else persistedMessages.add(persisted)

            if (cachedChars + line.length <= 4L * 1024 * 1024) {
                nextLines[message.id] = EncodedMessage(message, line, persisted)
                cachedChars += line.length
            }
        }
        if (canCacheSession) {
            val cachedSession = runCatching {
                val header = json.parseToJsonElement(lines.first().toByteArray(Charsets.UTF_8).toString(Charsets.UTF_8)).jsonObject
                val metadata = header.getValue("chat_metadata").jsonObject
                migrateLegacyNormalProcessing(parsedChatSession(path, header, metadata, persistedMessages, receipt.revision))
            }.getOrNull()
            if (cachedSession != null) synchronized(sessionCache) {
                val stats = sampleStats(path)
                if (stats != null && stats.revision == receipt.revision) {
                    sessionCache[path] = SessionCacheEntry(stats.revision, stats.mtimeMillis, stats.size, cachedSession)
                }
            }
        }
        encodedSessionId = session.id
        encodedMessages = nextLines
        chatChanges.tryEmit(session.id)
        return receipt
    }

    suspend fun appendMessage(sessionId: String, message: ChatMessage): Unit = withContext(Dispatchers.IO) {
        chatWrites.withLock {
            val path = StorageFileOps.findByFileName(listOf(layout.chats, layout.groupChats), "$sessionId.jsonl")
                ?: error(UiStrings.get(S.chatrepo_error_session_not_found, sessionId))
            val session = readJsonlChat(path)
            // Read the revision after parsing: a read-time migration may have just bumped it.
            val revision = durableFiles.revision(path)
            writeChatSession(session.copy(messages = session.messages + message), revision)
            Unit
        }
    }

    /**
     * Permanently remove a session: JSONL, its gallery index, referenced chat image
     * files, and the per-session background. Only files under user/images are touched;
     * attachments pointing at shared assets stay untouched.
     *
     * The JSONL is removed first and its failure is the only one reported: past that
     * point the session is gone and the cascade is best-effort (a mid-way failure can
     * only leave invisible orphan files, never a half-deleted chat nor destroyed images).
     */
    suspend fun deleteChatSession(id: String): Unit = withContext(Dispatchers.IO) {
        chatWrites.withLock {
            val path = StorageFileOps.findByFileName(listOf(layout.chats, layout.groupChats), "$id.jsonl")
                ?: return@withLock
            val galleryStore = GeneratedImageStore(layout)
            val chatText = runCatching { path.readText() }.getOrDefault("")
            val galleryText = runCatching { galleryStore.galleryFile(id).readText() }.getOrDefault("")
            durableFiles.delete(path)
            statsCache.forget(id)
            synchronized(sessionCache) { sessionCache.remove(path) }
            if (encodedSessionId == id) {
                encodedSessionId = null
                encodedMessages = emptyMap()
            }
            runCatching { MemoryStore(layout).delete(id) }
            runCatching {
                (imagePathsReferencedBy(chatText) + imagePathsReferencedBy(galleryText)).forEach { relative ->
                    val file = layout.root.resolve(relative).normalize()
                    if (file.startsWith(layout.userImages)) Files.deleteIfExists(file)
                }
                galleryStore.delete(id)
                Files.deleteIfExists(safeStorageChild(layout.backgrounds, id, ".png"))
                val dir = path.parent
                if (dir != null && dir != layout.chats && dir != layout.groupChats &&
                    Files.isDirectory(dir) && Files.list(dir).use { !it.findAny().isPresent }
                ) {
                    Files.deleteIfExists(dir)
                }
            }
            chatChanges.tryEmit(id)
        }
        Unit
    }

    /** Cheap existence probe used by UI failure paths to decide whether to restore state. */
    suspend fun chatSessionExists(id: String): Boolean = withContext(Dispatchers.IO) {
        StorageFileOps.findByFileName(listOf(layout.chats, layout.groupChats), "$id.jsonl") != null
    }

    private fun imagePathsReferencedBy(text: String): Set<String> =
        CHAT_IMAGE_PATH_REGEX.findAll(text).map { it.groupValues[1] }.toSet()

    suspend fun listGroups(): List<GroupChat> = withContext(Dispatchers.IO) {
        StorageFileOps.readJsonObjects(layout.groups, json).map { raw ->
            val members = WorldBookCodec.extractMembers(raw)
            GroupChat(
                id = raw["id"]?.jsonPrimitive?.content ?: raw["name"]?.jsonPrimitive?.content ?: "group",
                name = raw["name"]?.jsonPrimitive?.content ?: "Group",
                memberCharacterIds = members,
                metadata = raw,
            )
        }
    }

    suspend fun saveGroup(group: GroupChat): Unit = withContext(Dispatchers.IO) {
        layout.groups.createDirectories()
        val path = safeStorageChild(layout.groups, group.id, ".json")
        StorageFileOps.durableWriteText(durableFiles, path, json.encodeToString(group))
    }

    private fun readJsonlChat(path: Path): ChatSession = GeneratedImageStore(layout).withSessionLock(path.nameWithoutExtension) {
        readJsonlChatCached(path)
    }

    private data class SessionCacheEntry(
        val revision: Long,
        val mtimeMillis: Long,
        val size: Long,
        val session: ChatSession,
    )

    private data class StatsSnapshot(val revision: Long, val mtimeMillis: Long, val size: Long)

    // Opening a character lists (and the UI often re-lists) every session; re-parsing
    // all JSONL each time is O(history). Entries self-invalidate via revision/mtime/size.
    private val sessionCache = object : LinkedHashMap<Path, SessionCacheEntry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Path, SessionCacheEntry>): Boolean = size > 8
    }

    private fun sampleStats(path: Path): StatsSnapshot? = runCatching {
        StatsSnapshot(durableFiles.revision(path), Files.getLastModifiedTime(path).toMillis(), Files.size(path))
    }.getOrNull()

    private fun readJsonlChatCached(path: Path): ChatSession = synchronized(sessionCache) {
        val before = sampleStats(path)
        val cached = if (before != null) sessionCache[path] else null
        if (cached != null && before != null &&
            cached.revision == before.revision && cached.mtimeMillis == before.mtimeMillis && cached.size == before.size
        ) {
            return@synchronized cached.session
        }
        val outcome = readChatWithoutGeneratedImages(path)
        // ST 导入的 JSONL 和旧版 tellev 聊天在接收时已经跑过 Normal 相位，却没有
        // `tellev_regex_normal_versions` 标记。在缓存/返回之前补齐，UI 显示、提示词
        // 构建和 commitChatMutation 的 current 才能一致地跳过重复的 Normal 正则。
        // 标记只向 message.metadata 追加私有键且**仅存在于内存**：ChatJsonlCodec 写
        // ST JSONL 时会剥离该键，每次读取（含重启后）都由这里重新回填，磁盘格式不变。
        val session = migrateLegacyNormalProcessing(outcome.session)
        // 未落定的读取结果（迁移写失败）不缓存：下一次读取必须重试迁移，
        // 否则缓存会把「内存已剥离、磁盘未迁移」的视图固化。
        //
        // 解析期间可能发生并发写：必须前后采样完全一致才允许入缓存，否则会把
        // 「解析到的旧内容」配上「写入后的新 revision/stat」缓存，后续
        // commitChatMutation 以它为 current 就可能静默抹掉刚写入的消息。
        if (outcome.settled) {
            val after = sampleStats(path)
            if (after != null && before != null && after == before) {
                sessionCache[path] = SessionCacheEntry(after.revision, after.mtimeMillis, after.size, session)
                // 自愈：任何绕过 writeChatSession 的文件改动（如读路径把生成图搬进画廊
                // 后重写文件），在全量读取且「解析期间无并发写」时纠正条数缓存。
                // 不 flush：批量读取后再统一落盘。
                runCatching {
                    statsCache.record(session.id, before.size, before.mtimeMillis, session.messages.size)
                }
            }
        }
        session
    }

    /** [settled] 为 false 表示磁盘上还有待迁移内容，内存视图与磁盘不完全一致。 */
    private class ChatReadOutcome(val session: ChatSession, val settled: Boolean)

    private fun readChatWithoutGeneratedImages(path: Path): ChatReadOutcome {
        val initialRevision = durableFiles.revision(path)
        val lines = path.readText()
            .lineSequence()
            .filter { it.isNotBlank() }
            .toList()

        if (lines.isEmpty()) {
            return ChatReadOutcome(
                ChatSession(
                    id = path.nameWithoutExtension,
                    title = path.nameWithoutExtension,
                    characterId = inferCharacterId(path, isGroupChat = false),
                    groupId = inferCharacterId(path, isGroupChat = true),
                    messages = emptyList(),
                ),
                settled = true,
            )
        }

        var chatMetadata = buildJsonObject { }
        var headerParsed = false
        val messageStartIndex: Int

        val firstLine = lines[0]
        val firstObj = runCatching { json.parseToJsonElement(firstLine).jsonObject }.getOrNull()
        if (firstObj != null && firstObj.containsKey("user_name")) {
            chatMetadata = firstObj["chat_metadata"]?.jsonObject ?: buildJsonObject { }
            headerParsed = true
            messageStartIndex = 1
        } else {
            messageStartIndex = 0
        }

        val sessionId = path.nameWithoutExtension

        val messages = lines.drop(messageStartIndex).mapIndexed { index, line ->
            ChatJsonlCodec.parseStChatMessage(line, sessionId, index, json)
        }

        val images = messages.filter { it.isGeneratedImage() }
        // 画廊与 JSONL 的剥离必须同生共死：append 失败就不动磁盘，也不从消息中剥离。
        val gallerySettled = if (images.isEmpty()) {
            true
        } else {
            runCatching {
                fun ChatMessage.field(key: String) = (metadata[key] as? JsonPrimitive)?.content.orEmpty()
                GeneratedImageStore(layout).append(sessionId, images.map {
                    GeneratedImage(it.id, it.createdAtMillis, it.attachments, it.field("image_prompt"),
                        it.field("image_negative_prompt"), it.field("image_engine"), stripLegacyMessage(it))
                })
            }.isSuccess
        }
        var extractionChanged = false
        val kept = lines.take(messageStartIndex) + messages.mapIndexedNotNull { index, message ->
            val line = lines[messageStartIndex + index]
            when {
                message.isGeneratedImage() && gallerySettled -> null
                else -> {
                    val withId = if (message.raw.isNotEmpty() && "_tellev_message_id" !in message.raw) {
                        JsonObject(message.raw + ("_tellev_message_id" to JsonPrimitive(message.id))).toString()
                    } else line
                    // Substring prefilter: parsing every line twice would double read cost.
                    val migratedLine = if ("base64" !in withId) null else extractInlineImageAttachments(withId)
                    migratedLine?.also { extractionChanged = true } ?: withId
                }
            }
        }
        val needsRewrite = (images.isNotEmpty() && gallerySettled) || extractionChanged
        if (needsRewrite) {
            // 读取路径不允许因为迁移写而失败：写失败时返回与目标状态一致的内存视图，
            // 磁盘保持旧格式等待下次读取重试（base64 附件保留，请求构建仍兼容）。
            var rewritten = runCatching {
                durableFiles.write(path, kept.joinToString("\n").toByteArray(Charsets.UTF_8), expectedRevision = initialRevision)
            }.isSuccess
            if (!rewritten) {
                // 半提交残留的 .pending 会挡住该目标的所有后续写入（直到重启 recover）：
                // 就地重放一次；只有确实重放了挂起写入（非空回执）才算完成了迁移，
                // 空恢复说明失败发生在 pending 之前，递归会变成无限重试。
                val recovered = runCatching { durableFiles.recover() }.getOrNull()
                rewritten = recovered != null && recovered.isNotEmpty()
            }
            if (rewritten) return readChatWithoutGeneratedImages(path)
        }

        // 内存视图与画廊对齐：已入画廊的生成图从消息中剥离，避免气泡与画廊
        // 双份显示、以及它们作为对话回合进入提示词；画廊未收录时保留原消息。
        val effectiveMessages = if (gallerySettled) messages.filterNot { it.isGeneratedImage() } else messages
        return ChatReadOutcome(
            parsedChatSession(
                path,
                if (headerParsed) firstObj ?: buildJsonObject { } else buildJsonObject { },
                chatMetadata,
                effectiveMessages,
                durableFiles.revision(path),
            ),
            // 画廊未收录（需要重试 append）或重写失败（磁盘未迁移）都视为未落定。
            settled = !needsRewrite && (images.isEmpty() || gallerySettled),
        )
    }

    private fun parsedChatSession(
        path: Path,
        header: JsonObject,
        metadata: JsonObject,
        messages: List<ChatMessage>,
        revision: Long,
    ): ChatSession {
        val id = path.nameWithoutExtension
        return ChatSession(
            id = id,
            title = metadata["title"]?.jsonPrimitive?.content ?: id,
            characterId = inferCharacterId(path, isGroupChat = false),
            groupId = inferCharacterId(path, isGroupChat = true),
            messages = messages,
            metadata = metadata,
            rawHeader = header,
            storageRevision = revision,
        )
    }

    private fun needsImageMigration(message: ChatMessage): Boolean = message.isGeneratedImage() ||
        (message.raw["attachments"] as? JsonArray)?.any { attachment ->
            val metadata = (attachment as? JsonObject)?.get("metadata") as? JsonObject
            (metadata?.get("base64") as? JsonPrimitive)?.isString == true
        } == true

    private fun inferCharacterId(path: Path, isGroupChat: Boolean): String? {
        val parent = path.parent ?: return null
        val parentName = parent.fileName?.toString() ?: return null
        val root = if (isGroupChat) layout.groupChats else layout.chats

        return when {
            parent == root -> null
            parent.parent == root -> parentName
            else -> null
        }
    }

    /**
     * Move a legacy inline-base64 image attachment out of the JSONL into a file under
     * user/images and rewrite the attachment object; null when nothing is migratable.
     * The downsampled bytes are always JPEG by construction, so the stored extension is fixed.
     */
    private fun migrateAttachment(attachment: JsonObject): JsonObject? {
        val metadata = attachment["metadata"] as? JsonObject ?: return null
        val base64 = (metadata["base64"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return null
        val bytes = runCatching { java.util.Base64.getDecoder().decode(base64) }.getOrNull() ?: return null
        val attId = (attachment["id"] as? JsonPrimitive)?.contentOrNull
            ?.replace(Regex("[^a-zA-Z0-9._-]"), "")
            ?.takeIf { it.isNotBlank() }
            ?: "att-${UUID.randomUUID().toString().substring(0, 8)}"
        val relative = writeMigratedImage(attId, bytes) ?: return null
        return JsonObject(
            attachment +
                ("relativePath" to JsonPrimitive(relative)) +
                ("mimeType" to JsonPrimitive("image/jpeg")) +
                ("metadata" to JsonObject(metadata.filterKeys { it != "base64" })),
        )
    }

    /**
     * Persist migrated image bytes under user/images with the same durability discipline
     * as the journal (temp + fsync + atomic rename + directory fsync): the JSONL commit
     * that drops the inline base64 is fsynced by the journal, so the image must be fully
     * on disk first. A same-named file with identical content is a replay and gets reused;
     * different content means an id conflict and gets a unique name instead of an overwrite.
     * Returns the data-root-relative path, or null when the write failed.
     */
    private fun writeMigratedImage(attId: String, bytes: ByteArray): String? {
        var fileName = "att-mig-$attId.jpg"
        var target = layout.userImages.resolve(fileName)
        if (Files.exists(target)) {
            val identical = runCatching { Files.readAllBytes(target).contentEquals(bytes) }.getOrDefault(false)
            if (!identical) {
                fileName = "att-mig-$attId-${UUID.randomUUID().toString().substring(0, 8)}.jpg"
                target = layout.userImages.resolve(fileName)
            }
        }
        return runCatching {
            layout.userImages.createDirectories()
            app.tellev.core.storage.DurableFileOps.write(target, bytes)
            "user/images/$fileName"
        }.getOrNull()
    }

    /** Rewrite a message line whose attachments still carry inline base64; null when unchanged. */
    private fun extractInlineImageAttachments(line: String): String? {
        val obj = runCatching { json.parseToJsonElement(line).jsonObject }.getOrNull() ?: return null
        val attachments = obj["attachments"] as? JsonArray ?: return null
        if (attachments.none { it is JsonObject && (it["metadata"] as? JsonObject)?.get("base64") is JsonPrimitive }) return null
        var changed = false
        val rewritten = attachments.map { element ->
            (element as? JsonObject)?.let { migrateAttachment(it) }?.also { changed = true } ?: element
        }
        if (!changed) return null
        return JsonObject(obj + ("attachments" to JsonArray(rewritten))).toString()
    }

    /** Gallery legacy records must not keep base64 payloads; the bytes live in files. */
    private fun stripLegacyMessage(message: ChatMessage): ChatMessage {
        if (message.attachments.none { it.metadata.containsKey("base64") }) return message
        val rawAttachments = message.raw["attachments"] as? JsonArray
        var rawChanged = false
        val cleanRaw = if (rawAttachments != null) {
            val mapped = rawAttachments.map { element ->
                (element as? JsonObject)?.let { migrateAttachment(it) }?.also { rawChanged = true } ?: element
            }
            if (rawChanged) JsonObject(message.raw + ("attachments" to JsonArray(mapped))) else message.raw
        } else {
            message.raw
        }
        val cleanAttachments = message.attachments.map { attachment ->
            val base64 = (attachment.metadata["base64"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                ?: return@map attachment
            val bytes = runCatching { java.util.Base64.getDecoder().decode(base64) }.getOrNull() ?: return@map attachment
            val attId = attachment.id.replace(Regex("[^a-zA-Z0-9._-]"), "")
                .ifBlank { "att-${UUID.randomUUID().toString().substring(0, 8)}" }
            // 与 JSONL 迁移同一条冲突安全的写路径，两条路径不得一高一低；
            // 迁移成功即统一覆盖 relativePath，与 migrateAttachment 语义一致。
            val relative = writeMigratedImage(attId, bytes) ?: return@map attachment
            attachment.copy(
                relativePath = relative,
                mimeType = "image/jpeg",
                metadata = JsonObject(attachment.metadata.filterKeys { it != "base64" }),
            )
        }
        return message.copy(attachments = cleanAttachments, raw = cleanRaw)
    }

    private companion object {
        /** Chat-created images live only under user/images; other attachment paths are shared assets. */
        private val CHAT_IMAGE_PATH_REGEX = Regex("\"relativePath\"\\s*:\\s*\"(user/images/[^\"]+)\"")
    }
}
