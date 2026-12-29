package app.tellev.core.wechat

import org.junit.Assert.assertEquals
import org.junit.Test

class ScratchQuoteTest {
    @Test
    fun dump() {
        val data = WechatData(
            userInfo = WxUserInfo(nickname = "赵阳"),
            nearbyPeople = listOf(WxNearbyPerson(id = "p1", name = "夏薇")),
        )
        val chat = WxChat(id = "p1", type = WX_CHAT_SINGLE, contactId = "p1", nearbyPersonId = "p1")
        val reply = """
            <think_nya>（想起他刚才那句话，忍不住笑）</think_nya>
            <game>
            <wechat date="2026-12-28" chatType="私聊" chatName="夏薇">
            [23:15] [引用]夏薇: 赵阳: 活捉夜猫子一枚|哼哼，那小哥哥这么晚不睡，也是夜猫子同盟的一员咯？(・ω<)★
            [23:16] [引用]夏薇: 赵阳: 一言为定，可别挑花了眼到时候挂着俩黑眼圈，我可要笑话你|哼，就算真有黑眼圈也是天生丽质的仙女黑眼圈！绝绝子呀～(ﾉ´∀｀*)
            </wechat>
            </game>
        """.trimIndent()
        val turn = WechatGreetingOps.parseGreetingTurn(reply, chat, data, "p1", 1_800_000_000_000L)
        for (m in turn.messages) println("DBG type=${m.type} sender=${m.senderId} name=${m.senderName} text=${m.text} qs=${m.quoteSenderId}/${m.quoteSenderName} qt=${m.quoteText}")
        assertEquals(2, turn.messages.size)
        assertEquals(WX_MSG_QUOTE, turn.messages[0].type)
    }
}