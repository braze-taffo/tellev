package app.tellev.core.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 通话动作 / 道具（§8.5 + 2026-12-21 修正轮）的纯逻辑：内置清单、道具解析（带次数）与
 * 道具连发合并目标。界面语言在 JVM 测试里走 fallback 中文（UiStrings 无 Resources）。
 */
class WechatCallActionsTest {

    private fun chat(vararg messages: WxMessage) = WxChat(
        id = "p1", type = WX_CHAT_SINGLE, contactId = "p1", messages = messages.toList(),
    )

    private fun act(id: String, text: String, createdAtMillis: Long) = WxMessage(
        id = id, senderId = WX_ME, type = WX_MSG_TEXT, text = text,
        createdAtMillis = createdAtMillis, callId = "c1", act = id,
    )

    private val poke = WxCallProps.byId(WX_CALL_PROP_POKE)!!
    private val heart = WxCallProps.byId(WX_CALL_PROP_HEART)!!

    @Test fun `builtin list has the two prompt-only actions`() {
        val builtin = WechatCallActions.builtin()
        assertEquals(2, builtin.size)
        assertEquals(
            listOf(WX_CALL_ACT_CLOSEUP, WX_CALL_ACT_SILENT),
            builtin.map { it.id },
        )
        // 互动型的戳一戳 / 爱心已归入道具（2026-12-21 修正轮），不再是动作。
        assertTrue(builtin.none { it.id == WX_CALL_PROP_POKE || it.id == WX_CALL_PROP_HEART })
        // 内置的句子与标签都不为空（界面语言现算）。
        assertTrue(builtin.all { it.label.isNotBlank() && it.text.isNotBlank() })
    }

    @Test fun `effective falls back to builtin for null or empty custom lists`() {
        assertEquals(WechatCallActions.builtin(), WechatCallActions.effective(null))
        assertEquals(WechatCallActions.builtin(), WechatCallActions.effective(emptyList()))
        val custom = listOf(WxCallAction("x", "X", "（X）"))
        assertEquals(custom, WechatCallActions.effective(custom))
    }

    @Test fun `props resolve by id and chinese name with lenient matching`() {
        assertEquals(5, WxCallProps.all.size)
        assertEquals(poke, WxCallProps.resolve("戳一戳"))
        assertEquals(heart, WxCallProps.resolve("爱心"))
        assertEquals(WxCallProps.byId(WX_CALL_PROP_HAMMER), WxCallProps.resolve("hammer"))
        assertEquals(WxCallProps.byId(WX_CALL_PROP_LIPS), WxCallProps.resolve("口红印"))
        assertNull(WxCallProps.resolve("不存在的道具"))
    }

    @Test fun `parseAct reads name and optional count`() {
        val (prop, count) = WxCallProps.parseAct("prop:戳一戳:3")
        assertEquals(poke, prop)
        assertEquals(3, count)
        assertEquals(poke, WxCallProps.parseAct("prop:戳一戳").first)
        assertEquals(1, WxCallProps.parseAct("prop:戳一戳").second)
        // 次数不是数字 / 小于 1 时不炸。
        assertEquals(1, WxCallProps.parseAct("prop:戳一戳:x").second)
        assertEquals(1, WxCallProps.parseAct("prop:戳一戳:0").second)
        // 全角冒号与 actOf 往返。
        assertEquals(poke to 2, WxCallProps.parseAct(WxCallProps.actOf(poke, 2)))
        assertNull(WxCallProps.parseAct("act").first)
        assertNull(WxCallProps.parseAct(null).first)
    }

    @Test fun `prop message text carries the count when above one`() {
        assertEquals("[prop:戳一戳]", WxCallProps.textOf(poke))
        assertEquals("[prop:戳一戳]", WxCallProps.textOf(poke, 1))
        assertEquals("[prop:戳一戳:12]", WxCallProps.textOf(poke, 12))
        // 与 actOf 的计数口径一致，可经解析往返。
        assertEquals(12, WxCallProps.parseAct(WX_CALL_ACT_PROP_PREFIX + WxCallProps.textOf(poke, 12).removeSurrounding("[prop:", "]")).second)
    }

    @Test fun `poke and heart prop messages are mergeable, others are not`() {
        assertTrue(WechatCallActions.mergeableProp(WxCallProps.actOf(poke)) != null)
        assertTrue(WechatCallActions.mergeableProp(WxCallProps.actOf(heart)) != null)
        assertNull(WechatCallActions.mergeableProp(WxCallProps.actOf(WxCallProps.byId(WX_CALL_PROP_HAMMER)!!)))
        assertNull(WechatCallActions.mergeableProp(WX_CALL_ACT_CLOSEUP))
        assertNull(WechatCallActions.mergeableProp(null))
    }

    @Test fun `merge target needs a pending un-replied prop inside the sliding window`() {
        val reply = WxMessage(
            id = "r1", senderId = "p1", type = WX_MSG_TEXT, text = "怎么了",
            createdAtMillis = 4L, fromAi = true,
        )
        // 窗口内：最后一条未被回复的同类道具 → 命中（次数写在 act 里，旧次数不影响命中）。
        val fresh = chat(act(WxCallProps.actOf(poke, 2), "[prop:戳一戳:2]", 1L))
        assertEquals(
            fresh.messages.first().id,
            WechatCallActions.mergeTarget(
                fresh, "c1", poke,
                lastActionAtMillis = 1000L, wallNowMillis = 2000L,
            )?.id,
        )
        // 超过 1.5s 窗口（最后一次触发起算）：不合并（新开一条）。
        assertNull(
            WechatCallActions.mergeTarget(
                fresh, "c1", poke,
                lastActionAtMillis = 0L, wallNowMillis = 2000L,
            ),
        )
        assertNull(
            WechatCallActions.mergeTarget(
                fresh, "c1", poke,
                lastActionAtMillis = 400L, wallNowMillis = 2000L,
            ),
        )
        // 已被回复（道具在最后一条 AI 消息之前）：不再是待回复，不合并。
        val answered = chat(act(WxCallProps.actOf(poke), "[prop:戳一戳]", 1L), reply)
        assertNull(
            WechatCallActions.mergeTarget(
                answered, "c1", poke,
                lastActionAtMillis = 1000L, wallNowMillis = 1500L,
            ),
        )
        // 同类才合并：戳不会并进爱心那条。
        val heartMsg = chat(act(WxCallProps.actOf(heart), "[prop:爱心]", 1L))
        assertNull(
            WechatCallActions.mergeTarget(
                heartMsg, "c1", poke,
                lastActionAtMillis = 1000L, wallNowMillis = 1500L,
            ),
        )
        assertEquals(
            heartMsg.messages.first().id,
            WechatCallActions.mergeTarget(
                heartMsg, "c1", heart,
                lastActionAtMillis = 1000L, wallNowMillis = 1500L,
            )?.id,
        )
        // 别场通话的道具不算。
        val otherCall = chat(act(WxCallProps.actOf(poke), "[prop:戳一戳]", 1L).copy(callId = "c2"))
        assertNull(
            WechatCallActions.mergeTarget(
                otherCall, "c1", poke,
                lastActionAtMillis = 1000L, wallNowMillis = 1500L,
            ),
        )
        // 不是道具的普通消息不算。
        val plain = chat(WxMessage(id = "t1", senderId = WX_ME, text = "在吗", createdAtMillis = 1L))
        assertNull(
            WechatCallActions.mergeTarget(
                plain, "c1", poke,
                lastActionAtMillis = 1000L, wallNowMillis = 1500L,
            ),
        )
    }

    @Test fun `stripBrackets removes one outer pair and keeps bare text intact`() {
        // 内置句的样子：全角括号剥成纯文字（编辑器展示口径）。
        assertEquals("把脸凑近镜头", WechatCallActions.stripBrackets("（把脸凑近镜头）"))
        assertEquals("leans closer", WechatCallActions.stripBrackets("(leans closer)"))
        // 其它成对括号也认。
        assertEquals("挥挥手", WechatCallActions.stripBrackets("【挥挥手】"))
        // 纯文字原样返回；空串 / 单字符不动。
        assertEquals("笑一下", WechatCallActions.stripBrackets("笑一下"))
        assertEquals("", WechatCallActions.stripBrackets(""))
        assertEquals("（", WechatCallActions.stripBrackets("（"))
        // 括号里是空的就不剥（原样返回，别把空串当结果）。
        assertEquals("（）", WechatCallActions.stripBrackets("（）"))
    }

    @Test fun `ensureBrackets wraps by script and keeps already-bracketed text`() {
        // 中文 / 日文句补全角括号（与内置句一致）。
        assertEquals("（凑近）", WechatCallActions.ensureBrackets("凑近"))
        assertEquals("（微笑する）", WechatCallActions.ensureBrackets("微笑する"))
        // 英文 / 韩文句补 ASCII 括号（与内置英文口径一致）。
        assertEquals("(wave)", WechatCallActions.ensureBrackets("wave"))
        assertEquals("(손을 흔든다)", WechatCallActions.ensureBrackets("손을 흔든다"))
        // 用户自己带了括号的原样保留，不二次包裹。
        assertEquals("（已带括号）", WechatCallActions.ensureBrackets("（已带括号）"))
        assertEquals("(already)", WechatCallActions.ensureBrackets("(already)"))
        // 空串不动。
        assertEquals("", WechatCallActions.ensureBrackets(""))
    }

    @Test fun `bracket helpers round-trip the editor display`() {
        // 存库值 → 展示 → 存库，应稳定还原（剥一层 / 包一层互逆）。
        val stored = "（把脸凑近镜头）"
        val shown = WechatCallActions.stripBrackets(stored)
        assertEquals(stored, WechatCallActions.ensureBrackets(shown))
        // 用户随手输入的纯文字经一遍剥（无变化）再包，得到标准形式。
        assertEquals("（挥手）", WechatCallActions.ensureBrackets(WechatCallActions.stripBrackets("挥手")))
    }
}
