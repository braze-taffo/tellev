package app.tellev.core.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 阶段 1 存取适配（设计文档 §3.4 硬约束 1）：视图 ↔ `chats` + `nearbyMeta`。 */
class NearbyChatStoreTest {

    private fun view(personId: String = "n1", text: String = "你好") = WxGreetingChat(
        personId = personId,
        messages = listOf(WxMessage(id = "g-1", senderId = personId, text = text)),
        lastActiveSegment = "20261222#evening",
        ended = true,
        knockReason = "想认识一下",
        knockSeen = false,
        readMessageCount = 0,
    )

    private val formal = WxChat(id = "c1", type = WX_CHAT_SINGLE, contactId = "c1", unread = 2)

    @Test fun `put creates a nearby chat with the person id as the chat id`() {
        val data = NearbyChatStore.put(WechatData(chats = listOf(formal)), view())
        val chat = NearbyChatStore.chat(data, "n1")!!
        assertEquals("n1", chat.id)
        assertEquals("n1", chat.contactId)
        assertEquals("n1", chat.nearbyPersonId)
        assertEquals("想认识一下", chat.nearbyMeta?.knockReason)
        assertEquals(false, chat.nearbyMeta?.knockSeen)
        assertEquals(0, chat.nearbyMeta?.readMessageCount)
        assertTrue(chat.nearbyMeta?.ended == true)
        // 正式会话不受影响。
        assertEquals(formal, data.chats.first { it.id == "c1" })
    }

    @Test fun `put updates the existing chat in place`() {
        val created = NearbyChatStore.put(WechatData(), view())
        val updated = NearbyChatStore.put(created, view().copy(ended = false, knockSeen = true))
        val chat = NearbyChatStore.chat(updated, "n1")!!
        assertEquals("n1", chat.id)
        assertEquals(false, chat.nearbyMeta?.ended)
        assertEquals(true, chat.nearbyMeta?.knockSeen)
        assertEquals(1, NearbyChatStore.views(updated).size)
    }

    @Test fun `replace rebuilds the temporary chats and keeps the formal ones`() {
        val base = NearbyChatStore.put(WechatData(chats = listOf(formal)), view())
        val replaced = NearbyChatStore.replace(
            base,
            NearbyChatStore.views(base).map { it.copy(knockSeen = true) },
        )
        assertEquals(formal, replaced.chats.first { it.id == "c1" })
        assertEquals(true, NearbyChatStore.view(replaced, "n1")!!.knockSeen)
        assertEquals(2, replaced.chats.size)
    }

    @Test fun `remove drops the temporary chat only`() {
        val base = NearbyChatStore.put(WechatData(chats = listOf(formal)), view())
        val removed = NearbyChatStore.remove(base, "n1")
        assertNull(NearbyChatStore.chat(removed, "n1"))
        assertEquals(listOf("c1"), removed.chats.map { it.id })
    }

    @Test fun `removeAll drops several temporary chats`() {
        val base = NearbyChatStore.put(
            NearbyChatStore.put(WechatData(chats = listOf(formal)), view("n1")),
            view("n2"),
        )
        val removed = NearbyChatStore.removeAll(base, setOf("n1", "n2"))
        assertEquals(listOf("c1"), removed.chats.map { it.id })
    }

    @Test fun `meta defaults keep old archives quiet`() {
        val meta = WxNearbyChatMeta()
        assertEquals(true, meta.knockSeen)
        assertEquals(-1, meta.readMessageCount)
        assertEquals(false, meta.ended)
        assertEquals("", meta.lastActiveSegment)
        assertEquals("", meta.knockReason)
        assertEquals(false, meta.pendingFriendRequest)
        assertEquals("", meta.friendRequestReason)
        assertEquals(false, meta.friendRequestSettled)
        assertTrue(NearbyChatStore.views(WechatData()).isEmpty())
    }
}