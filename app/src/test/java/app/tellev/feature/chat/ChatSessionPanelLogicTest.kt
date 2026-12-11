package app.tellev.feature.chat

import app.tellev.core.model.ChatSessionSummary
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatSessionPanelLogicTest {
    private fun summary(id: String, title: String, last: Long, created: Long = 0L) =
        ChatSessionSummary(id, title, last, createdAtMillis = created, messageCount = 1, fileSizeBytes = 1)

    private val sessions = listOf(
        summary("a", "和小樱的聊天", last = 3_000, created = 1_000),
        summary("b", "修仙之旅", last = 1_000, created = 3_000),
        summary("c", "测试", last = 2_000, created = 2_000),
    )

    @Test fun `recent sort orders by last activity descending`() {
        assertEquals(listOf("a", "c", "b"), sessions.arrange("", SessionSort.RECENT).map { it.id })
    }

    @Test fun `created sort orders by creation descending`() {
        assertEquals(listOf("b", "c", "a"), sessions.arrange("", SessionSort.CREATED).map { it.id })
    }

    @Test fun `title sort orders by name ascending`() {
        // 修(0x4FEE) < 和(0x548C) < 测(0x6D4B) → 字符串序：修仙之旅、和小樱的聊天、测试
        assertEquals(listOf("b", "a", "c"), sessions.arrange("", SessionSort.TITLE).map { it.id })
    }

    @Test fun `empty and blank queries return everything`() {
        assertEquals(3, sessions.arrange("", SessionSort.RECENT).size)
        assertEquals(3, sessions.arrange("   ", SessionSort.RECENT).size)
    }

    @Test fun `query filters by title case-insensitively`() {
        assertEquals(listOf("c"), sessions.arrange("测试", SessionSort.RECENT).map { it.id })
        val english = listOf(summary("x", "My Chat", 1L))
        assertEquals(listOf("x"), english.arrange("my chat", SessionSort.TITLE).map { it.id })
        assertEquals(emptyList<String>(), sessions.arrange("不存在", SessionSort.RECENT).map { it.id })
    }

    @Test fun `filter and sort compose`() {
        val mixed = sessions + summary("d", "和小樱的旅行", last = 4_000, created = 4_000)
        assertEquals(listOf("d", "a"), mixed.arrange("小樱", SessionSort.RECENT).map { it.id })
    }

    @Test fun `display title prefers the character name and drives filter and title sort`() {
        val withCharacter = summary("x", "session-A和 某角色 的聊天", 5_000)
            .copy(characterName = "某角色")
        assertEquals("某角色", withCharacter.displayTitle)
        assertEquals("x", listOf(withCharacter).arrange("某角色", SessionSort.TITLE).single().id)
        assertEquals(emptyList<String>(), listOf(withCharacter).arrange("session-A", SessionSort.TITLE).map { it.id })
        val nameless = summary("y", "旧标题", 6_000)
        assertEquals("旧标题", nameless.displayTitle)
    }
}
