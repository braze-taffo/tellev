package app.tellev.core.storage

import app.tellev.core.storage.repository.SessionSummaryParts
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.time.Instant
import java.time.ZoneId

class SessionSummaryPartsTest {
    @Test fun `countMessageLines handles empty stream missing trailing newline crlf and blank lines`() {
        assertEquals(0, SessionSummaryParts.countMessageLines(ByteArrayInputStream(ByteArray(0))))
        assertEquals(
            2,
            SessionSummaryParts.countMessageLines(ByteArrayInputStream("{\"a\":1}\n{\"b\":2}".toByteArray())),
        )
        assertEquals(
            2,
            SessionSummaryParts.countMessageLines(ByteArrayInputStream("{\"a\":1}\r\n{\"b\":2}\r\n".toByteArray())),
        )
        // 含空行：只有出现过非空白字节的行才计数
        assertEquals(
            2,
            SessionSummaryParts.countMessageLines(ByteArrayInputStream("{\"a\":1}\n\n\n{\"b\":2}\n".toByteArray())),
        )
        assertEquals(
            1,
            SessionSummaryParts.countMessageLines(ByteArrayInputStream("{\"a\":1}".toByteArray())),
        )
        // UTF-8 多字节字符里不会出现 0x0A：中文内容不干扰计数
        assertEquals(
            3,
            SessionSummaryParts.countMessageLines(
                ByteArrayInputStream("{\"mes\":\"中文内容\"}\n{\"mes\":\"日本語テキスト\"}\n{\"mes\":\"한국어\"}\n".toByteArray()),
            ),
        )
    }

    @Test fun `parseStDate accepts ISO millis strings both humanized layouts and rejects junk`() {
        assertEquals(1767312000000L, SessionSummaryParts.parseStDate("2026-01-02T00:00:00Z"))
        assertEquals(1767312000000L, SessionSummaryParts.parseStDate("1767312000000"))
        val withSpaces = SessionSummaryParts.parseStDate("2026-1-15 @10h 30m 30s 500ms")
        val zoned = Instant.ofEpochMilli(withSpaces).atZone(ZoneId.systemDefault())
        assertEquals(2026, zoned.year)
        assertEquals(1, zoned.monthValue)
        assertEquals(15, zoned.dayOfMonth)
        assertEquals(10, zoned.hour)
        assertEquals(500, zoned.nano / 1_000_000)
        val compact = SessionSummaryParts.parseStDate("2026-12-6@16h 30m 30s 500ms")
        val compactZoned = Instant.ofEpochMilli(compact).atZone(ZoneId.systemDefault())
        assertEquals(12, compactZoned.monthValue)
        assertEquals(6, compactZoned.dayOfMonth)
        assertEquals(16, compactZoned.hour)
        assertEquals(0L, SessionSummaryParts.parseStDate("not a date"))
        assertEquals(0L, SessionSummaryParts.parseStDate(null))
        assertEquals(0L, SessionSummaryParts.parseStDate(""))
    }

    @Test fun `createdAtMillis falls back in priority order`() {
        val headerIso = "2026-01-02T00:00:00Z"          // 1767312000000
        val meta = JsonPrimitive("2026-2-3 @9h 0m 0s 0ms")
        val firstMessage = 1767312000000L

        // 1. 首行顶层 create_date 优先于 metadata
        assertEquals(
            1767312000000L,
            SessionSummaryParts.createdAtMillis(headerIso, meta, "名字 - 2026-3-4@5h 0m 0s 0ms", firstMessage),
        )
        // 2. metadata 次之
        val metaMillis = SessionSummaryParts.createdAtMillis(null, meta, "名字 - 2026-3-4@5h 0m 0s 0ms", firstMessage)
        val metaZoned = Instant.ofEpochMilli(metaMillis).atZone(ZoneId.systemDefault())
        assertEquals(2, metaZoned.monthValue)
        assertEquals(3, metaZoned.dayOfMonth)
        // 3. 文件名时间戳再次
        val nameMillis = SessionSummaryParts.createdAtMillis(null, null, "角色 - 2026-12-6@16h 30m 30s 500ms", firstMessage)
        val nameZoned = Instant.ofEpochMilli(nameMillis).atZone(ZoneId.systemDefault())
        assertEquals(12, nameZoned.monthValue)
        assertEquals(16, nameZoned.hour)
        // 4. 第一条消息兜底
        assertEquals(firstMessage, SessionSummaryParts.createdAtMillis(null, null, "plain-name", firstMessage))
        // 全都没有 → 0
        assertEquals(0L, SessionSummaryParts.createdAtMillis(null, null, "plain-name", 0L))
        assertTrue(nameMillis > 0)
    }
}
