package app.tellev.core.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 阶段 1 可见性（设计文档 §5）：临时会话进 `chats`，但主列表 / 未读 / 正文路由 /
 * 模块上下文都只认 `mainChats` / `storyChats`；媒体库默认收全部。
 */
class ChatVisibilityTest {

    private fun data() = WechatData(
        userInfo = WxUserInfo(nickname = "我"),
        contacts = listOf(WxContact(id = "c1", nickname = "林夏", remark = "夏夏")),
        nearbyPeople = listOf(WxNearbyPerson(id = "n1", name = "苏清")),
        chats = listOf(
            WxChat(id = "c1", type = WX_CHAT_SINGLE, contactId = "c1", unread = 3),
            WxChat(id = "g1", type = WX_CHAT_GROUP, groupName = "夜谈", memberIds = listOf("c1"), unread = 1),
            WxChat(
                id = "n1", type = WX_CHAT_SINGLE, contactId = "n1",
                nearbyPersonId = "n1", nearbyMeta = WxNearbyChatMeta(), unread = 5,
            ),
        ),
    )

    @Test fun `main and story chats exclude the temporary chat`() {
        val d = data()
        assertEquals(listOf("c1", "g1"), d.mainChats.map { it.id })
        assertEquals(listOf("c1", "g1"), d.storyChats.map { it.id })
        // 未读只算主列表。
        assertEquals(4, d.mainChats.sumOf { it.unread })
    }

    @Test fun `media library sees every chat by default`() {
        assertEquals(setOf("c1", "g1", "n1"), data().mediaChats.map { it.id }.toSet())
    }

    @Test fun `chat lookup is by id and does not care about visibility`() {
        assertEquals("n1", data().chat("n1")?.id)
    }

    @Test fun `the temporary chat names itself from the nearby person`() {
        assertEquals("苏清", data().chatDisplayName(data().chat("n1")!!))
        assertEquals("夏夏", data().chatDisplayName(data().chat("c1")!!))
    }

    @Test fun `the peer carries the temporary status`() {
        val d = data()
        assertTrue(d.peerOf(d.chat("c1")!!)!!.isContact)
        assertFalse(d.peerOf(d.chat("n1")!!)!!.isContact)
    }
}