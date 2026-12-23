package app.tellev.core.wechat

import app.tellev.core.model.WorldBook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 世界书全量扫描（找第 2 类角色）：重建判断、提示词与解析。 */
class WechatNearbyScanTest {

    private fun book(entryCount: Int, name: String = "云梦泽设定集"): WorldBook = WorldBook(
        id = "b1",
        name = name,
        entries = (1..entryCount).map { index ->
            app.tellev.core.model.WorldBookEntry(
                id = "e$index",
                keys = listOf("条目$index"),
                content = "第 $index 条的正文内容",
                comment = if (index == 1) "林夏" else "",
            )
        },
    )

    private fun scan(entryCount: Int, refs: Int = 1) = WxWorldBookScan(
        bookId = "b1",
        entryCount = entryCount,
        characterRefs = (1..refs).map { WxWorldBookRef("b1", "e$it") },
        scannedAtMillis = 1L,
    )

    @Test fun `rescan needed when missing or entry count changed`() {
        val book = book(3)
        assertTrue(WechatNearbyScan.needsRescan(null, book))
        assertTrue(WechatNearbyScan.needsRescan(scan(4), book))
        assertFalse(WechatNearbyScan.needsRescan(scan(3), book))
        // 扫过但一个角色都没找到：条目没变就不必再扫。
        assertFalse(WechatNearbyScan.needsRescan(scan(3, refs = 0), book))
    }

    @Test fun `prompt lists entries with ids, names and truncated content`() {
        val book = book(2)
        val prompt = WechatNearbyScan.buildPrompt(
            bookName = book.name,
            entries = book.entries.map { entry ->
                WechatNearbyScan.ScanEntry(entry.id, entry.comment.ifBlank { entry.keys.firstOrNull().orEmpty() }, entry.content)
            },
        )
        assertTrue(prompt.contains("云梦泽设定集"))
        assertTrue(prompt.contains("e1 ｜ 林夏 ｜"))
        assertTrue(prompt.contains("e2 ｜ 条目2 ｜"))
        assertTrue(prompt.contains("第 2 条的正文内容"))
    }

    @Test fun `prompt truncates long entries and caps the entry count`() {
        val entries = (1..(WechatNearbyScan.MAX_ENTRIES + 5)).map {
            WechatNearbyScan.ScanEntry("e$it", "", "正文".repeat(500))
        }
        val prompt = WechatNearbyScan.buildPrompt("书", entries)
        assertFalse(prompt.contains("e${WechatNearbyScan.MAX_ENTRIES + 1}"))
        // 正文截到 ENTRY_CONTENT_CHARS 个字符（= 200 个「正文」）。
        val chunk = "正文".repeat(WechatNearbyScan.ENTRY_CONTENT_CHARS / 2)
        assertTrue(prompt.contains(chunk))
        assertFalse(prompt.contains(chunk + "正文"))
    }

    @Test fun `parse reply keeps valid unique entry ids only`() {
        val reply = """
            {"characters":[{"entryId":"e1","name":"林夏"},
                          {"entryId":"e2","name":"陈默"},
                          {"entryId":"e2","name":"重复条目"},
                          {"entryId":"gone","name":"不在书里"},
                          {"entryId":"e3","name":""},
                          {"name":"缺 entryId"}]}
        """.trimIndent()
        val parsed = WechatNearbyScan.parseReply(reply, setOf("e1", "e2", "e3"))
        assertEquals(listOf("e1" to "林夏", "e2" to "陈默"), parsed.map { it.entryId to it.name })
    }

    @Test fun `parse reply survives fences and accepts a bare array`() {
        val parsed = WechatNearbyScan.parseReply(
            "```json\n[{\"entryId\":\"e1\",\"name\":\"林夏\"}]\n```",
            setOf("e1"),
        )
        assertEquals("林夏", parsed.single().name)
        assertTrue(WechatNearbyScan.parseReply("我找不到角色。", setOf("e1")).isEmpty())
        assertTrue(WechatNearbyScan.parseReply("", setOf("e1")).isEmpty())
    }

    @Test fun `macro placeholder entries are not characters`() {
        val reply = """
            {"characters":[{"entryId":"e1","name":"{{user}}"},
                          {"entryId":"e2","name":"{{char}}"},
                          {"entryId":"e3","name":"林夏"},
                          {"entryId":"e4","name":"自述{ {user} }的我"}]}
        """.trimIndent()
        val parsed = WechatNearbyScan.parseReply(reply, setOf("e1", "e2", "e3", "e4"))
        // e1/e2 是宏占位整条丢弃；e4 的花括号被空格隔开、不是宏，照常保留。
        assertEquals(listOf("e3" to "林夏", "e4" to "自述{ {user} }的我"), parsed.map { it.entryId to it.name })
    }

    @Test fun `entry title tags are stripped from character names`() {
        assertEquals("林芝夏", WechatNearbyScan.cleanCharacterName("林芝夏/深度"))
        assertEquals("林芝夏", WechatNearbyScan.cleanCharacterName("林芝夏/深度4"))
        assertEquals("林芝夏", WechatNearbyScan.cleanCharacterName("林芝夏｜关键词"))
        assertEquals("林芝夏", WechatNearbyScan.cleanCharacterName("【林芝夏】（附注）"))
        assertEquals("艾米莉·王", WechatNearbyScan.cleanCharacterName("艾米莉·王"))
        val parsed = WechatNearbyScan.parseReply(
            """{"characters":[{"entryId":"e1","name":"林芝夏/深度"}]}""",
            setOf("e1"),
        )
        assertEquals("林芝夏", parsed.single().name)
    }
}
