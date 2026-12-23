package app.tellev.core.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 主动敲门（M5 填的缝）：懒刷新请求里的敲门一节、回复解析、落地。
 */
class WechatNearbyKnockTest {

    private val now = 1_763_600_000_000L
    private val segment = "20261222#evening"

    private fun person(
        id: String = "n1",
        name: String = "林夏",
        mood: String = "平静",
        region: String = "",
        promotedContactId: String? = null,
    ): WxNearbyPerson = WxNearbyPerson(
        id = id, name = name, mood = WxMoodState(mood = mood),
        statusText = "在店里", region = region, promotedContactId = promotedContactId,
    )

    private fun data(people: List<WxNearbyPerson>, chats: List<WxGreetingChat> = emptyList()) = WechatData(
        userInfo = WxUserInfo(nickname = "江棠"),
        nearbyPeople = people,
        greetingChats = chats,
        nowMillis = now,
    )

    // ----------------------------------------------------------------------
    // 敲门一节
    // ----------------------------------------------------------------------

    @Test fun `prompt section teaches the one eligible person`() {
        val section = WechatNearbyKnock.promptSection(data(listOf(person())), segment, now)
        assertTrue(section.contains("[敲门]林夏"))
        assertTrue(section.contains("江棠"))
        assertTrue(section.contains("在店里"))
        assertTrue(section.contains(segment))
    }

    @Test fun `prompt section teaches multiple people up to the configured cap`() {
        val three = data(
            listOf(
                person(id = "n1", name = "林夏"),
                person(id = "n2", name = "阿澈", mood = "愉悦"),
                person(id = "n3", name = "陈默", mood = "低落"),
            ),
        )
        val section = WechatNearbyKnock.promptSection(three, segment, now, maxPerSegment = 2)
        // 愉悦优先再平静，取前 2 人；第三人不在名单里。
        assertTrue(section.contains("[敲门]阿澈"))
        assertTrue(section.contains("[敲门]林夏"))
        assertFalse(section.contains("陈默"))
        // 0 = 关闭主动敲门。
        assertEquals("", WechatNearbyKnock.promptSection(three, segment, now, maxPerSegment = 0))
    }

    @Test fun `prompt section is empty when nobody qualifies`() {
        assertEquals("", WechatNearbyKnock.promptSection(data(listOf(person(mood = "戒备"))), segment, now))
        assertEquals("", WechatNearbyKnock.promptSection(data(emptyList()), segment, now))
        assertEquals("", WechatNearbyKnock.promptSection(data(listOf(person(region = "青云宗"))), segment, now))
        assertEquals(
            "",
            WechatNearbyKnock.promptSection(
                data(listOf(person(promotedContactId = "林夏"))), segment, now,
            ),
        )
    }

    @Test fun `prompt section skips people who knocked this segment`() {
        val knocked = person().copy(greetedMe = true)
        assertEquals(
            "",
            WechatNearbyKnock.promptSection(
                data(listOf(knocked), listOf(WxGreetingChat(personId = "n1", lastActiveSegment = segment))),
                segment, now,
            ),
        )
    }

    // ----------------------------------------------------------------------
    // 敲门行解析
    // ----------------------------------------------------------------------

    @Test fun `knock lines parse to matched persons and drop unknown names`() {
        val reply = """
            [敲门]林夏: 你家猫是不是又溜出来了
            前言一句
            [敲门]路人甲: 你好呀
        """.trimIndent()
        val events = WechatNearbyKnock.parseEvents(
            reply,
            data(listOf(person(), person(id = "n9", name = "阿澈"))),
        )
        assertEquals(1, events.size)
        assertEquals("n1", events[0].personId)
        assertEquals("你家猫是不是又溜出来了", events[0].text)
        assertEquals("林夏", events[0].name)
        // 没给存档：只解析出行，id 留空由调用方对。
        val bare = WechatNearbyKnock.parseEvents("[敲门]林夏: 你好", null)
        assertEquals(1, bare.size)
        assertEquals("", bare[0].personId)
        assertEquals("林夏", bare[0].name)
        // 全角括号 / 全角冒号也认。
        val wide = WechatNearbyKnock.parseEvents("【敲门】林夏：晚班的咖啡好香", data(listOf(person())))
        assertEquals(1, wide.size)
        assertEquals("晚班的咖啡好香", wide[0].text)
    }

    @Test fun `malformed knock lines are dropped`() {
        val events = WechatNearbyKnock.parseEvents(
            "[敲门]林夏（没写内容）\n[敲门]: 空名字\n普通一行\n",
            data(listOf(person())),
        )
        assertTrue(events.isEmpty())
    }
}
