package app.tellev.core.wechat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 私聊请求的「TA 参加的群聊记录」块（[WechatPromptKit.peerGroupHistoryText]）：只挑对方在
 * 成员名单里的群、按活跃度截群、每群取最新、超预算先丢最久没动静的整群。
 */
class WechatPeerGroupHistoryTest {

    private fun contact(id: String, nickname: String) = WxContact(id = id, nickname = nickname)

    private fun msg(id: String, senderId: String, text: String, at: Long = 0L) =
        WxMessage(id = id, senderId = senderId, text = text, createdAtMillis = at)

    private fun group(id: String, name: String, members: List<String>, messages: List<WxMessage>) =
        WxChat(id = id, type = WX_CHAT_GROUP, groupName = name, memberIds = members, messages = messages)

    private fun data(chats: List<WxChat>) = WechatData(
        userInfo = WxUserInfo(nickname = "阿测"),
        contacts = listOf(contact("p1", "林雨"), contact("p2", "陈阳")),
        chats = chats + WxChat(id = "c1", type = WX_CHAT_SINGLE, contactId = "p1"),
    )

    private val single = WxChat(id = "c1", type = WX_CHAT_SINGLE, contactId = "p1")

    /** 文字档位下出块：不传档位（null）即全文字。 */
    private fun text(d: WechatData, chat: WxChat = single, perGroup: Int = 100, maxChats: Int = 10, budget: Int = 0) =
        WechatPromptKit.peerGroupHistoryText(d, chat, perGroup, maxChats, budget)

    @Test fun `only groups the peer belongs to with messages ride along`() {
        val d = data(
            listOf(
                group("g1", "TA在的群", listOf("p1", "p2"), listOf(msg("m1", "p2", "群里说的话"))),
                group("g2", "TA不在的群", listOf("p2"), listOf(msg("m2", "p2", "不该出现"))),
                group("g3", "TA在但空群", listOf("p1"), emptyList()),
            ),
        )
        val out = text(d)
        assertTrue(out.contains("【TA 参加的群聊记录】"))
        assertTrue(out.contains("◆ 群聊「TA在的群」"))
        assertTrue(out.contains("[文本]陈阳: 群里说的话"))
        assertFalse(out.contains("TA不在的群"))
        assertFalse(out.contains("不该出现"))
        assertFalse(out.contains("TA在但空群"))
    }

    @Test fun `no qualifying group and the group window itself give nothing`() {
        val d = data(listOf(group("g2", "TA不在的群", listOf("p2"), listOf(msg("m2", "p2", "话")))))
        assertTrue(text(d).isEmpty())
        val dEmpty = data(emptyList())
        assertTrue(text(dEmpty).isEmpty())
        // 群窗口永远不带别的群的记录（其他成员不在场）。
        val groupWindow = group("g1", "活跃群", listOf("p1", "p2"), listOf(msg("m1", "p2", "话")))
        val dGroup = data(listOf(groupWindow))
        assertTrue(text(dGroup, chat = groupWindow).isEmpty())
    }

    @Test fun `a zero per-group limit turns the block off`() {
        val d = data(listOf(group("g1", "群", listOf("p1"), listOf(msg("m1", "p2", "话")))))
        assertTrue(text(d, perGroup = 0).isEmpty())
    }

    @Test fun `each group keeps only its newest lines`() {
        val d = data(
            listOf(
                group(
                    "g1", "活跃群", listOf("p1"),
                    listOf(
                        msg("m1", "p2", "最旧", at = 1_000L),
                        msg("m2", "p2", "中间", at = 2_000L),
                        msg("m3", "p2", "最新", at = 3_000L),
                    ),
                ),
            ),
        )
        val out = text(d, perGroup = 2)
        assertFalse(out.contains("最旧"))
        assertTrue(out.contains("中间"))
        assertTrue(out.contains("最新"))
    }

    @Test fun `the group cap picks the most recently active groups`() {
        val d = data(
            listOf(
                group("gOld", "沉寂群", listOf("p1"), listOf(msg("m1", "p2", "很早之前的话", at = 1_000L))),
                group("gNew", "活跃群", listOf("p1"), listOf(msg("m2", "p2", "刚刚说的话", at = 9_000L))),
            ),
        )
        val out = text(d, maxChats = 1)
        assertTrue(out.contains("活跃群"))
        assertTrue(out.contains("刚刚说的话"))
        assertFalse(out.contains("沉寂群"))
        // 不设上限时两个都在。
        val all = text(d, maxChats = 10)
        assertTrue(all.contains("活跃群"))
        assertTrue(all.contains("沉寂群"))
    }

    @Test fun `the char budget drops the least recent group first`() {
        val long = "很长的消息内容".repeat(16) // ~112 字符
        val d = data(
            listOf(
                group("gNew", "活跃群", listOf("p1"), listOf(msg("m1", "p2", long, at = 9_000L))),
                group("gOld", "沉寂群", listOf("p1"), listOf(msg("m2", "p2", long, at = 1_000L))),
            ),
        )
        val out = text(d, budget = 350)
        assertTrue(out.contains("活跃群"))
        assertFalse(out.contains("沉寂群"))
    }

    @Test fun `one group alone over the budget keeps only its newest lines`() {
        val long = "很长的消息内容".repeat(16)
        val d = data(
            listOf(
                group(
                    "g1", "活跃群", listOf("p1"),
                    listOf(
                        msg("m1", "p2", "最旧$long", at = 1_000L),
                        msg("m2", "p2", "中间$long", at = 2_000L),
                        msg("m3", "p2", "最新$long", at = 3_000L),
                    ),
                ),
            ),
        )
        val out = text(d, budget = 320)
        assertTrue(out.contains("活跃群"))
        assertTrue(out.contains("最新"))
        assertFalse(out.contains("最旧"))
    }

    @Test fun `the block renders between the window history and the story background`() {
        val d = data(listOf(group("g1", "活跃群", listOf("p1"), listOf(msg("m1", "p2", "群里的话")))))
        val block = text(d)
        val prompt = WechatPromptKit.buildChatSystemPrompt(
            settings = WechatSettings(),
            data = d,
            chat = single,
            worldText = "",
            storyContext = "剧情",
            characterContext = "角色卡",
            nowMillis = 1L,
            historyText = "[文本]林雨: 私聊里的话",
            peerGroupText = block,
        )
        assertTrue(prompt.contains(block))
        assertTrue(prompt.indexOf("【聊天记录】") < prompt.indexOf("【TA 参加的群聊记录】"))
        assertTrue(prompt.indexOf("【TA 参加的群聊记录】") < prompt.indexOf("【剧情背景】"))
        // 不传（默认）就不出整段——群窗口的老请求一个字不多。
        val plain = WechatPromptKit.buildChatSystemPrompt(
            WechatSettings(), d, single, "", "", "", 1L, historyText = "历史",
        )
        assertFalse(plain.contains("【TA 参加的群聊记录】"))
    }

    @Test fun `the proxy send prompt carries the block too`() {
        val d = data(listOf(group("g1", "活跃群", listOf("p1"), listOf(msg("m1", "p2", "群里的话")))))
        val block = text(d)
        val prompt = WechatPromptKit.buildProxySendSystemPrompt(
            settings = WechatSettings(),
            data = d,
            chat = single,
            worldText = "",
            storyContext = "",
            characterContext = "",
            nowMillis = 1L,
            historyText = "历史",
            peerGroupText = block,
        )
        assertTrue(prompt.contains(block))
        val plain = WechatPromptKit.buildProxySendSystemPrompt(
            WechatSettings(), d, single, "", "", "", 1L, historyText = "历史",
        )
        assertFalse(plain.contains("【TA 参加的群聊记录】"))
    }

    @Test fun `the user turn reminder guards against speaking for others only when the block rides`() {
        val d = data(listOf(group("g1", "活跃群", listOf("p1"), listOf(msg("m1", "p2", "群里的话")))))
        val block = text(d)
        val guarded = WechatPromptKit.chatUserTurn(d, single, nowMillis = 1L, peerGroupText = block)
        assertTrue(guarded.contains("只以 林雨 一人的身份"))
        // 块头与提醒都把「不写群聊内容」说死。
        assertTrue(guarded.contains("不写任何群聊内容"))
        assertTrue(block.contains("绝不要在私聊里生成任何群聊内容"))
        assertTrue(block.contains("TA 本来就看得到"))
        assertFalse(guarded.contains("{{"))
        // 群窗口不带块、也不带提醒；私聊没块时同样不提醒。
        val groupWindow = group("g1", "活跃群", listOf("p1"), emptyList())
        assertFalse(WechatPromptKit.chatUserTurn(d, groupWindow, nowMillis = 1L, peerGroupText = block).contains("一人的身份"))
        assertFalse(WechatPromptKit.chatUserTurn(d, single, nowMillis = 1L).contains("一人的身份"))
    }

    @Test fun `the time window keeps only in-span messages and drops emptied groups`() {
        val now = 100_000_000L
        val d = data(
            listOf(
                group(
                    "gNew", "新群", listOf("p1"),
                    listOf(
                        msg("m1", "p2", "窗口外的旧话", at = now - 3 * 86_400_000L),
                        msg("m2", "p2", "窗口内的新话", at = now - 1 * 3_600_000L),
                    ),
                ),
                group("gOld", "沉寂群", listOf("p1"), listOf(msg("m3", "p2", "整群过期", at = now - 10 * 86_400_000L))),
            ),
        ).copy(nowMillis = now)
        // 最近 2 天：窗口内的新话留下，3 天前的旧话和整群过期的沉寂群都不出。
        val windowed = WechatPromptKit.peerGroupHistoryText(d, single, 100, 10, 0, days = 2)
        assertTrue(windowed.contains("新群"))
        assertTrue(windowed.contains("窗口内的新话"))
        assertFalse(windowed.contains("窗口外的旧话"))
        assertFalse(windowed.contains("沉寂群"))
        // 不限时间：全都回来。
        val all = WechatPromptKit.peerGroupHistoryText(d, single, 100, 10, 0, days = -1)
        assertTrue(all.contains("窗口外的旧话"))
        assertTrue(all.contains("沉寂群"))
        // 天 + 小时合成窗口：2 天 0 小时把刚好 48 小时前的消息挡在外面（边界取 >= 截点）。
        val edge = WechatPromptKit.peerGroupHistoryText(
            d.copy(chats = listOf(group("gEdge", "边界群", listOf("p1"), listOf(
                msg("m4", "p2", "刚好卡线", at = now - 2 * 86_400_000L),
                msg("m5", "p2", "再老一点", at = now - 2 * 86_400_000L - 1),
            )))),
            single, 100, 10, 0, days = 2, hours = 0,
        )
        assertTrue(edge.contains("刚好卡线"))
        assertFalse(edge.contains("再老一点"))
    }
}
