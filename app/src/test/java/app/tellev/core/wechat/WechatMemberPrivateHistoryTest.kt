package app.tellev.core.wechat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 群聊请求的「群成员与用户的私聊记录」块（[WechatPromptKit.groupMemberPrivateHistoryText]）：
 * 与私聊窗口的「TA 参加的群聊记录」互为镜像——群窗口取群内成员与用户的私聊，只挑成员在
 * 群里的私聊、按窗口截时间、每个私聊取最新；私聊内容只有当事双方知道，块头写死这条约束。
 */
class WechatMemberPrivateHistoryTest {

    private fun contact(id: String, nickname: String) = WxContact(id = id, nickname = nickname)

    private fun msg(id: String, senderId: String, text: String, at: Long = 0L) =
        WxMessage(id = id, senderId = senderId, text = text, createdAtMillis = at)

    private fun single(id: String, contactId: String, messages: List<WxMessage>) =
        WxChat(id = id, type = WX_CHAT_SINGLE, contactId = contactId, messages = messages)

    private fun data(chats: List<WxChat>, now: Long = 0L) = WechatData(
        userInfo = WxUserInfo(nickname = "阿测"),
        contacts = listOf(contact("p1", "林雨"), contact("p2", "陈阳"), contact("p3", "苏梅")),
        chats = chats + WxChat(id = "g1", type = WX_CHAT_GROUP, groupName = "一家亲", memberIds = listOf("p1", "p2", "p3")),
    ).copy(nowMillis = now)

    private val group = WxChat(id = "g1", type = WX_CHAT_GROUP, groupName = "一家亲", memberIds = listOf("p1", "p2", "p3"))

    private fun text(d: WechatData, chat: WxChat = group, perChat: Int = 150, days: Int = -1, hours: Int = 0) =
        WechatPromptKit.groupMemberPrivateHistoryText(d, chat, perChat, days = days, hours = hours)

    @Test fun `only private chats with members of this group ride along`() {
        val d = data(
            listOf(
                single("c1", "p1", listOf(msg("m1", "p1", "林雨的私聊"))),
                single("c2", "p2", listOf(msg("m2", "p2", "陈阳的私聊"))),
                // 群外联系人的私聊不进这个群的请求。
                single("c3", "p9", listOf(msg("m3", "p9", "群外人不该出现"))),
                // 空私聊窗口跳过。
                single("c4", "p3", emptyList()),
            ),
        )
        val out = text(d)
        assertTrue(out.contains("【群成员与用户的私聊记录】"))
        assertTrue(out.contains("◆ 私聊「林雨」"))
        assertTrue(out.contains("林雨的私聊"))
        assertTrue(out.contains("◆ 私聊「陈阳」"))
        assertFalse(out.contains("群外人不该出现"))
        assertFalse(out.contains("苏梅"))
        // 块头把「私聊只有当事双方知道」说死。
        assertTrue(out.contains("群里其他成员并不知道内容"))
    }

    @Test fun `private window and a zero per-chat limit give nothing`() {
        val d = data(listOf(single("c1", "p1", listOf(msg("m1", "p1", "话")))))
        // 私聊窗口不带这块（它是群窗口的背景材料）。
        assertTrue(text(d, chat = d.chats.first { it.type == WX_CHAT_SINGLE }).isEmpty())
        assertTrue(text(d, perChat = 0).isEmpty())
    }

    @Test fun `each private chat keeps only its newest lines`() {
        val d = data(
            listOf(
                single(
                    "c1", "p1",
                    listOf(
                        msg("m1", "p1", "最旧", at = 1_000L),
                        msg("m2", "p1", "中间", at = 2_000L),
                        msg("m3", "p1", "最新", at = 3_000L),
                    ),
                ),
            ),
        )
        val out = text(d, perChat = 2)
        assertFalse(out.contains("最旧"))
        assertTrue(out.contains("中间"))
        assertTrue(out.contains("最新"))
    }

    @Test fun `the time window keeps only in-span messages and drops emptied chats`() {
        val now = 100_000_000L
        val d = data(
            listOf(
                single(
                    "c1", "p1",
                    listOf(
                        msg("m1", "p1", "窗口外的旧话", at = now - 3 * 86_400_000L),
                        msg("m2", "p1", "窗口内的新话", at = now - 1 * 3_600_000L),
                    ),
                ),
                single("c2", "p2", listOf(msg("m3", "p2", "整窗过期", at = now - 10 * 86_400_000L))),
            ),
            now = now,
        )
        val windowed = text(d, days = 2)
        assertTrue(windowed.contains("窗口内的新话"))
        assertFalse(windowed.contains("窗口外的旧话"))
        assertFalse(windowed.contains("整窗过期"))
        assertFalse(windowed.contains("陈阳"))
        // 不限时间：全都回来。
        val all = text(d, days = -1)
        assertTrue(all.contains("窗口外的旧话"))
        assertTrue(all.contains("整窗过期"))
    }

    @Test fun `the legacy group reply prompt renders the block`() {
        val d = data(listOf(single("c1", "p1", listOf(msg("m1", "p1", "私聊里的话")))))
        val block = WechatPromptKit.groupMemberPrivateHistoryText(d, group, 150)
        val prompt = WechatPromptKit.buildChatSystemPrompt(
            settings = WechatSettings(),
            data = d,
            chat = group,
            worldText = "",
            storyContext = "",
            characterContext = "",
            nowMillis = 1L,
            historyText = "[文本]林雨: 群里的话",
            memberPrivateText = block,
        )
        assertTrue(prompt.contains(block))
        // 默认不传就不出整段——旧请求一个字不多。
        val plain = WechatPromptKit.buildChatSystemPrompt(
            WechatSettings(), d, group, "", "", "", 1L, historyText = "历史",
        )
        assertFalse(plain.contains("【群成员与用户的私聊记录】"))
    }
}
