package app.tellev.core.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class WechatMoodOpsTest {

    private val now = 1_700_000_000_000L

    @Test fun `mood block is stripped from the reply and parsed per line`() {
        val reply = "[12:00] 林雨: 你来啦\n" +
            "<moods>\n林雨|愉悦|被你夸了一句\n陈阳|乱写|坏值\n</moods>\n" +
            "<CurrentDateTime>2026-12-24 20:30</CurrentDateTime>"
        val stripped = WechatMoodOps.stripMoodBlocks(reply)
        assertFalse(stripped.contains("<moods>"))
        val entries = WechatMoodOps.parseMoodEntries(reply)
        assertEquals(1, entries.size)
        assertEquals("林雨", entries[0].name)
        assertEquals("愉悦", entries[0].mood)
        assertEquals("被你夸了一句", entries[0].reason)
    }

    @Test fun `apply writes a single chat contact mood`() {
        val data = WechatData(
            nowMillis = now,
            contacts = listOf(WxContact(id = "c1", nickname = "林雨")),
            chats = listOf(WxChat(id = "w1", type = WX_CHAT_SINGLE, contactId = "c1")),
        )
        val out = WechatMoodOps.apply(data, "w1", listOf(WechatMoodOps.MoodEntry("林雨", "愉悦", "被夸")))
        assertEquals("愉悦", out.contact("c1")!!.mood!!.mood)
        assertEquals("被夸", out.contact("c1")!!.mood!!.reason)
    }

    @Test fun `apply matches the nickname shown in the persona even when a remark exists`() {
        val data = WechatData(
            nowMillis = now,
            contacts = listOf(WxContact(id = "c1", nickname = "林雨", remark = "小林")),
            chats = listOf(WxChat(id = "w1", type = WX_CHAT_SINGLE, contactId = "c1")),
        )
        // persona 行按 contactPromptName（昵称优先）显示「林雨」，模型照它写名字也要能对上。
        val out = WechatMoodOps.apply(data, "w1", listOf(WechatMoodOps.MoodEntry("林雨", "愉悦", "被夸")))
        assertEquals("愉悦", out.contact("c1")!!.mood!!.mood)
    }

    @Test fun `apply updates every group member and ignores strangers`() {
        val data = WechatData(
            nowMillis = now,
            contacts = listOf(WxContact(id = "c1", nickname = "林雨"), WxContact(id = "c2", nickname = "陈阳")),
            chats = listOf(WxChat(id = "g1", type = WX_CHAT_GROUP, memberIds = listOf("c1", "c2"))),
        )
        val out = WechatMoodOps.apply(
            data, "g1",
            listOf(
                WechatMoodOps.MoodEntry("林雨", "烦躁", "被催稿"),
                WechatMoodOps.MoodEntry("陈阳", "愉悦", "下班了"),
                WechatMoodOps.MoodEntry("路人", "低落", "不认识"),
            ),
        )
        assertEquals("烦躁", out.contact("c1")!!.mood!!.mood)
        assertEquals("被催稿", out.contact("c1")!!.mood!!.reason)
        assertEquals("愉悦", out.contact("c2")!!.mood!!.mood)
    }

    @Test fun `apply writes the linked nearby person and the contact together`() {
        val person = WxNearbyPerson(
            id = "n1", name = "林雨", promotedContactId = "c1",
            mood = WxMoodState("平静", "还没发生什么"),
        )
        val data = WechatData(
            nowMillis = now,
            contacts = listOf(WxContact(id = "c1", nickname = "林雨")),
            nearbyPeople = listOf(person),
            chats = listOf(WxChat(id = "w1", type = WX_CHAT_SINGLE, contactId = "c1")),
        )
        val out = WechatMoodOps.apply(data, "w1", listOf(WechatMoodOps.MoodEntry("林雨", "愉悦", "聊得开心")))
        assertEquals("愉悦", out.contact("c1")!!.mood!!.mood)
        assertEquals("愉悦", out.nearbyPeople.first { it.id == "n1" }.mood!!.mood)
        // 变了才留旧值箭头标记。
        assertEquals("平静", out.nearbyPeople.first { it.id == "n1" }.changeMark?.fromMood)
    }
}