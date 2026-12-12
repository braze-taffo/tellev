package app.tellev.core.storage

import app.tellev.core.model.*
import app.tellev.core.storage.repository.ChatSessionSummaryReader
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import kotlin.io.path.createDirectories
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.system.measureNanoTime

class ChatSessionSummaryTest {
    @Test fun `summary preserves titles and ordering without retaining message histories`() = runBlocking {
        val root = Files.createTempDirectory("chat-summary-")
        try {
            val store = FileStDataStore(StDirectoryLayout.fromRoot(root))
            store.bootstrap()
            val books = (0 until 12).map { n ->
                ChatSession("s$n", "会话 $n", "card", null,
                    listOf(ChatMessage("m$n", MessageRole.Character, "角色", "正文", n * 1000L)))
            }
            books.forEach { store.saveChatSession(it) }
            assertSummariesMatch(store.listChatSessions("card").map { it.toSummary() }, store.listChatSessionSummaries("card"))
            val updated = books[0].copy(title = "重命名", messages = listOf(
                ChatMessage("new", MessageRole.User, "用户", "新消息", 50000L)))
            store.saveChatSession(updated)
            assertSummariesMatch(listOf(updated.toSummary()), store.listChatSessionSummaries("card").take(1))
            store.deleteChatSession(updated.id)
            assertFalse(store.listChatSessionSummaries("card").any { it.id == updated.id })
            store.saveChatSession(ChatSession("group", "群聊", null, "party", emptyList()))
            assertEquals("group", store.listChatSessionSummaries(groupId = "party").single().id)
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun `unfiltered listing reaches character sessions one directory down`() = runBlocking {
        val root = Files.createTempDirectory("chat-summary-nested-")
        try {
            val store = FileStDataStore(StDirectoryLayout.fromRoot(root))
            store.bootstrap()
            // Character sessions are stored as chats/<characterId>/<session>.jsonl: a listing of
            // chats/ without a filter only finds them inside that subdirectory.
            store.saveChatSession(ChatSession("s1", "一", "card", null,
                listOf(ChatMessage("m1", MessageRole.Character, "角色", "正文", 1000L))))
            store.saveChatSession(ChatSession("s2", "二", "card", null,
                listOf(ChatMessage("m2", MessageRole.Character, "角色", "正文", 2000L))))
            assertEquals(listOf("s2", "s1"), store.listChatSessionSummaries().map { it.id })
            assertEquals(listOf("s2", "s1"), store.listChatSessions(null, null).map { it.id })
            // The filtered listing is unchanged.
            assertEquals(2, store.listChatSessionSummaries("card").size)
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun `tail reads handle utf8 block boundaries blank lines and legacy headerless files`() {
        val root = Files.createTempDirectory("chat-summary-lines-")
        try {
            val reader = ChatSessionSummaryReader(Json)
            val file = root.resolve("legacy.jsonl")
            val line = """{"name":"角色","mes":"${"中文内容".repeat(6000)}","send_date":"2026-01-02T00:00:00Z"}"""
            file.writeText("\r\n" + line + "\r\n\r\n")
            assertEquals(1767312000000L, reader.read(file).lastMessageAtMillis)
            assertEquals("legacy", reader.read(file).title)
            file.writeText("""{"user_name":"User","chat_metadata":{"title":"空会话"}}""")
            assertEquals(0L, reader.read(file).lastMessageAtMillis)
            assertEquals("空会话", reader.read(file).title)
            // 角色卡名称来自头部 character_name；没有就为空，展示层回退到 title
            file.writeText(
                """{"user_name":"User","character_name":"热女双人的夜恋","chat_metadata":{"title":"和 热女双人的夜恋 的聊天"}}""",
            )
            assertEquals("热女双人的夜恋", reader.read(file).characterName)
            file.writeText("""{"user_name":"User","chat_metadata":{"title":"旧会话"}}""")
            assertEquals("", reader.read(file).characterName)
            file.writeText("")
            assertEquals(0L, reader.read(file).lastMessageAtMillis)
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun `listing neither parses middle history nor migrates old generated images`() = runBlocking {
        val root = Files.createTempDirectory("chat-summary-legacy-")
        try {
            val layout = StDirectoryLayout.fromRoot(root)
            val store = FileStDataStore(layout)
            store.bootstrap()
            val parent = layout.chats.resolve("card").createDirectories()
            val file = parent.resolve("old.jsonl")
            file.writeText(listOf(
                """{"user_name":"User","chat_metadata":{"title":"旧会话"}}""",
                // Deliberately ill-typed middle message: a full parser would fail.
                """{"name":{},"mes":"inactive history"}""",
                """{"name":"角色","mes":"最后一条","send_date":"2026-01-02T00:00:00Z"}""",
                """{"name":"角色","mes":"image","send_date":"2026-02-02T00:00:00Z","extra":{"image_prompt":"p","image_engine":"e"},"attachments":[{"id":"img","name":"image","mimeType":"image/png","relativePath":"user/images/a.png"}]}"""
            ).joinToString("\n"))
            val before = file.readBytes()
            val summary = store.listChatSessionSummaries("card").single()
            assertEquals("旧会话", summary.title)
            assertEquals(1767312000000L, summary.lastMessageAtMillis)
            assertArrayEquals(before, file.readBytes())
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun `large history comparison exceeds the full session cache capacity`() = runBlocking {
        val root = Files.createTempDirectory("chat-summary-scale-")
        try {
            val layout = StDirectoryLayout.fromRoot(root)
            val store = FileStDataStore(layout)
            store.bootstrap()
            val parent = layout.chats.resolve("card").createDirectories()
            val message = """{"name":"角色","mes":"${"正文".repeat(800)}","send_date":"2026-01-02T00:00:00Z"}"""
            repeat(16) { n ->
                parent.resolve("s$n.jsonl").toFile().bufferedWriter().use { out ->
                    out.appendLine("""{"user_name":"User","chat_metadata":{"title":"会话$n"}}""")
                    repeat(400) { out.appendLine(message) }
                }
            }
            lateinit var summaries: List<ChatSessionSummary>
            val summaryTime = measureNanoTime { summaries = store.listChatSessionSummaries("card") }
            lateinit var full: List<ChatSession>
            val fullTime = measureNanoTime { full = store.listChatSessions("card") }
            assertSummariesMatch(full.map { it.toSummary() }, summaries)
            println("CHAT_ENTRY_SCALE sessions=16 messages=6400 summary_ms=${summaryTime / 1_000_000} full_ms=${fullTime / 1_000_000}")
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun `message count comes from the cache and rescan after an external append`() = runBlocking {
        val root = Files.createTempDirectory("chat-summary-count-")
        try {
            val layout = StDirectoryLayout.fromRoot(root)
            val store = FileStDataStore(layout)
            store.bootstrap()
            store.saveChatSession(ChatSession("s1", "计数", "card", null, listOf(
                ChatMessage("m1", MessageRole.Character, "角色", "一", 1000L),
                ChatMessage("m2", MessageRole.User, "用户", "二", 2000L),
                ChatMessage("m3", MessageRole.User, "用户", "三", 3000L),
            )))
            assertEquals(3, store.listChatSessionSummaries("card").single().messageCount)
            assertEquals(3, store.listChatSessionSummaries("card").single().messageCount)
            // 手工追加一行合法消息：缓存的 size/mtime 失效，重扫后条数变为 4
            val file = layout.chats.resolve("card").resolve("s1.jsonl")
            file.writeText(file.readText() + System.lineSeparator() +
                """{"name":"角色","mes":"追加","send_date":"2026-01-02T00:00:00Z"}""")
            assertEquals(4, store.listChatSessionSummaries("card").single().messageCount)
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun `created time resolves from every ST source`() = runBlocking {
        val root = Files.createTempDirectory("chat-summary-created-")
        try {
            val layout = StDirectoryLayout.fromRoot(root)
            val store = FileStDataStore(layout)
            store.bootstrap()
            val parent = layout.chats.resolve("card").createDirectories()
            val message = """{"name":"角色","mes":"正文","send_date":"1767312000000"}"""

            // ① 首行顶层 create_date（ISO）
            parent.resolve("iso.jsonl").writeText(listOf(
                """{"user_name":"User","character_name":"角色","create_date":"2026-01-02T03:04:05Z","chat_metadata":{"title":"t"}}""",
                message,
            ).joinToString("\n"))
            assertEquals(1767323045000L, store.listChatSessionSummaries("card").first { it.id == "iso" }.createdAtMillis)

            // ② chat_metadata.create_date（ST humanized 带空格）
            parent.resolve("meta.jsonl").writeText(listOf(
                """{"user_name":"User","character_name":"角色","chat_metadata":{"title":"t","create_date":"2026-1-15 @10h 30m 30s 500ms"}}""",
                message,
            ).joinToString("\n"))
            val meta = store.listChatSessionSummaries("card").first { it.id == "meta" }.createdAtMillis
            assertEquals(2026, java.time.Instant.ofEpochMilli(meta).atZone(java.time.ZoneId.systemDefault()).year)

            // ③ 文件名里的 ST 时间戳（不带空格）
            parent.resolve("角色 - 2026-12-6@16h 30m 30s 500ms.jsonl").writeText(listOf(
                """{"user_name":"User","character_name":"角色","chat_metadata":{"title":"t"}}""",
                message,
            ).joinToString("\n"))
            val byName = store.listChatSessionSummaries("card").first { it.id.startsWith("角色 - ") }.createdAtMillis
            assertEquals(16, java.time.Instant.ofEpochMilli(byName).atZone(java.time.ZoneId.systemDefault()).hour)

            // ④ 只有第一条消息的 send_date（tellev 新建会话的回退）
            parent.resolve("msgonly.jsonl").writeText(listOf(
                """{"user_name":"User","character_name":"角色","chat_metadata":{"title":"t"}}""",
                message,
            ).joinToString("\n"))
            assertEquals(1767312000000L, store.listChatSessionSummaries("card").first { it.id == "msgonly" }.createdAtMillis)
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun `headerless legacy files do not over-subtract the header line`() = runBlocking {
        val root = Files.createTempDirectory("chat-summary-headerless-")
        try {
            val layout = StDirectoryLayout.fromRoot(root)
            val store = FileStDataStore(layout)
            store.bootstrap()
            val parent = layout.chats.resolve("card").createDirectories()
            parent.resolve("old.jsonl").writeText(listOf(
                """{"name":"角色","mes":"第一条","send_date":"2026-01-02T00:00:00Z"}""",
                """{"name":"角色","mes":"第二条","send_date":"2026-01-03T00:00:00Z"}""",
            ).joinToString("\n"))
            val summary = store.listChatSessionSummaries("card").single()
            assertEquals(2, summary.messageCount)
            assertEquals(1767312000000L, summary.createdAtMillis)
        } finally { root.toFile().deleteRecursively() }
    }
}

/** 摘要与全量解析按六个字段对比；fileSizeBytes/modifiedAtMillis 只有 reader 知道（toSummary 恒为 0/末条时间）。 */
private fun assertSummariesMatch(expected: List<ChatSessionSummary>, actual: List<ChatSessionSummary>) {
    assertEquals(expected.size, actual.size)
    expected.zip(actual).forEach { (full, summary) ->
        assertEquals(full.id, summary.id)
        assertEquals(full.title, summary.title)
        assertEquals(full.lastMessageAtMillis, summary.lastMessageAtMillis)
        assertEquals(full.createdAtMillis, summary.createdAtMillis)
        assertEquals(full.messageCount, summary.messageCount)
        assertTrue("${summary.id} fileSizeBytes", summary.fileSizeBytes > 0)
    }
}
