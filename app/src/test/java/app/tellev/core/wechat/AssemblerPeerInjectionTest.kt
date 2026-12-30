package app.tellev.core.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 微信会话统一 §3.4 硬约束 2：单聊对端是附近人时，只注入名字（[peerName]）就能让
 * 发送人 / 引用 / 动作归属解析正确；正式联系人传 null 时行为与原来完全一致。
 */
class AssemblerPeerInjectionTest {

    private val clock = 10_000L

    private fun data() = WechatData(userInfo = WxUserInfo(nickname = "阿测"))

    /** 附近人会话：id 不在 contacts 里，只有 nearbyPersonId 标记临时。 */
    private fun peerChat(messages: List<WxMessage> = emptyList()) = WxChat(
        id = "wxn-1",
        type = WX_CHAT_SINGLE,
        contactId = "wxn-1",
        nearbyPersonId = "wxn-1",
        messages = messages,
    )

    private fun lines(reply: String) = WechatReplyParser.parseLines(reply)

    @Test fun `a line without a sender takes the injected peer name`() {
        val out = WechatReplyAssembler.messagesFromLines(
            peerChat(), data(), lines("[21:05] 在吗"), clock = clock, peerName = "林芝夏",
        )
        assertEquals(1, out.size)
        assertEquals("wxn-1", out[0].senderId)
        assertEquals("林芝夏", out[0].senderName)
    }

    @Test fun `a line carrying the peer name resolves to the peer id`() {
        val out = WechatReplyAssembler.messagesFromLines(
            peerChat(), data(), lines("[21:05] [文本]林芝夏: 你好"), clock = clock, peerName = "林芝夏",
        )
        assertEquals("wxn-1", out[0].senderId)
        assertEquals("林芝夏", out[0].senderName)
    }

    @Test fun `an inverted user line re-attributes to the peer with its name`() {
        val out = WechatReplyAssembler.messagesFromLines(
            peerChat(), data(),
            lines("[21:05] [文本]阿测: 我在"), clock = clock, aiReply = true, peerName = "林芝夏",
        )
        assertEquals("wxn-1", out[0].senderId)
        assertEquals("林芝夏", out[0].senderName)
    }

    @Test fun `a quote of the peer resolves the peer name`() {
        val history = WxMessage(id = "m0", senderId = "wxn-1", text = "在吗", createdAtMillis = 1L)
        val out = WechatReplyAssembler.messagesFromLines(
            peerChat(listOf(history)), data(),
            lines("[21:05] [引用]林芝夏: 在吗|在的"), clock = clock, peerName = "林芝夏",
        )
        assertEquals(WX_MSG_QUOTE, out[0].type)
        assertEquals("wxn-1", out[0].quoteSenderId)
        assertEquals("林芝夏", out[0].quoteSenderName)
    }

    @Test fun `claiming a packet in a single chat attributes it to the peer`() {
        val packet = WxMessage(
            id = "m1", senderId = WX_ME, type = WX_MSG_REDPACKET,
            amount = "66.66", createdAtMillis = 1L,
        )
        val actions = WechatReplyAssembler.actionsFromLines(
            peerChat(listOf(packet)), data(), lines("[领取红包]"), peerName = "林芝夏",
        )
        assertEquals(1, actions.size)
        assertEquals(WX_ACTION_CLAIMED, actions[0].kind)
        assertEquals("wxn-1", actions[0].contactId)
        assertEquals("林芝夏", actions[0].contactName)
    }

    @Test fun `without a peer name a contact line keeps the old blank name`() {
        val out = WechatReplyAssembler.messagesFromLines(
            peerChat(), data(), lines("[21:05] 在吗"), clock = clock,
        )
        assertEquals("wxn-1", out[0].senderId)
        assertEquals("", out[0].senderName)
    }

    @Test fun `the injected name does not leak into group chats`() {
        val group = WxChat(
            id = "g1", type = WX_CHAT_GROUP, groupName = "夜谈",
            memberIds = listOf("p1"),
        )
        val d = WechatData(
            userInfo = WxUserInfo(nickname = "阿测"),
            contacts = listOf(WxContact(id = "p1", nickname = "江棠")),
        )
        val out = WechatReplyAssembler.messagesFromLines(
            group, d, lines("[21:05] [文本]路人甲: 你们聊"), clock = clock, peerName = "林芝夏",
        )
        assertEquals("", out[0].senderId)
        assertEquals("路人甲", out[0].senderName)
    }

    @Test fun `the injected peer name is not mistaken for me`() {
        val out = WechatReplyAssembler.messagesFromLines(
            peerChat(), data(), lines("[21:05] [文本]林芝夏: 在吗"), clock = clock, peerName = "林芝夏",
        )
        assertTrue(out[0].senderId != WX_ME)
    }
}