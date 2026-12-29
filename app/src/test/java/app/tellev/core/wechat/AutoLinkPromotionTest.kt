package app.tellev.core.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 第二条转正路径（设计文档 §4.4）：世界书附近档案按名字自动关联到**已有**联系人。
 * 联系人 id 与 person.id 不同，临时会话要改挂 contactId、清临时标记、旧消息补发送人名。
 */
class AutoLinkPromotionTest {

    private fun person() = WxNearbyPerson(
        id = "n1",
        name = "林夏",
        source = "worldbook",
        worldBookRef = WxWorldBookRef(bookId = "b1", entryId = "e1"),
        interacted = true,
        persisted = true,
    )

    private fun data(withChat: Boolean) = WechatData(
        userInfo = WxUserInfo(nickname = "我"),
        contacts = listOf(WxContact(id = "林夏", nickname = "林夏", source = "manual")),
        nearbyPeople = listOf(person()),
        chats = if (!withChat) emptyList() else listOf(
            WxChat(
                id = "n1",
                type = WX_CHAT_SINGLE,
                contactId = "n1",
                nearbyPersonId = "n1",
                nearbyMeta = WxNearbyChatMeta(knockReason = "想认识一下"),
                messages = listOf(
                    WxMessage(id = "g-1", senderId = "n1", text = "你好", fromAi = true),
                    WxMessage(id = "g-2", senderId = WX_ME, text = "嗨"),
                ),
            ),
        ),
    )

    @Test fun `auto link promotes the temporary chat onto the existing contact`() {
        val linked = WechatContactMerge.linkWorldBookNearbyArchives(data(withChat = true))
        val contact = linked.contacts.single()
        val chat = linked.chats.single()

        assertEquals("林夏", linked.nearbyPeople.single().promotedContactId)
        assertEquals(contact.id, chat.contactId)
        assertEquals("", chat.nearbyPersonId)
        assertNull(chat.nearbyMeta)
        assertEquals(2, chat.messages.size)
        // 对端的旧消息补上发送人名（id 保留 person.id，与修订前的转正口径一致）。
        assertEquals("n1", chat.messages[0].senderId)
        assertEquals("林夏", chat.messages[0].senderName)
        assertEquals(WX_ME, chat.messages[1].senderId)
        assertTrue(NearbyChatStore.views(linked).isEmpty())
        // 会话仍可被 openSingleChat 按 contactId 找到。
        assertEquals(chat.id, linked.chats.firstOrNull {
            it.type == WX_CHAT_SINGLE && it.contactId == contact.id
        }?.id)
    }

    @Test fun `auto link without a conversation does not invent a chat`() {
        val linked = WechatContactMerge.linkWorldBookNearbyArchives(data(withChat = false))
        assertTrue(linked.chats.isEmpty())
        assertEquals("林夏", linked.nearbyPeople.single().promotedContactId)
    }
}