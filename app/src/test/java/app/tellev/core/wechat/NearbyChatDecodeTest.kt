package app.tellev.core.wechat

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 阶段 1 旧档兼容（设计文档 §4.2/§4.3）：带 `greetingChats` 的旧 JSON 解码不报错，
 * 其它字段完好；旧打招呼记录**不再被读取**（数据损失已拍板），字段保留到阶段 4。
 */
class NearbyChatDecodeTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }

    @Test fun `an old document with greeting chats decodes and keeps every other field`() {
        val legacy = """
            {
              "userInfo": {"nickname": "我"},
              "contacts": [{"id": "c1", "nickname": "林夏"}],
              "chats": [{"id": "c1", "type": "single", "contactId": "c1",
                         "messages": [{"id": "m1", "senderId": "c1", "text": "hi"}]}],
              "nearbyPeople": [{"id": "n1", "name": "苏清"}],
              "greetingChats": [{"personId": "n1",
                                 "messages": [{"id": "g-1", "senderId": "n1", "text": "你好"}]}]
            }
        """.trimIndent()
        val restored = json.decodeFromString(WechatData.serializer(), legacy)

        assertEquals("林夏", restored.contacts.single().nickname)
        assertEquals(1, restored.chats.single().messages.size)
        assertEquals("n1", restored.nearbyPeople.single().id)
        // 旧打招呼记录不再参与读取（§4.2：旧档丢弃，已拍板）。
        assertTrue(NearbyChatStore.views(restored).isEmpty())
        // 老会话没有临时标记 → 视为正式会话。
        assertEquals("", restored.chats.single().nearbyPersonId)
        assertEquals(listOf("c1"), restored.mainChats.map { it.id })
    }

    @Test fun `re-encoding drops the legacy greeting chats key`() {
        val restored = json.decodeFromString(
            WechatData.serializer(),
            """{"userInfo":{"nickname":"我"},"greetingChats":[{"personId":"n1"}]}""",
        )
        val encoded = json.encodeToString(WechatData.serializer(), restored)
        // 阶段 4：字段已删，旧 key 解码时静默忽略，写回时不再出现。
        assertTrue(!encoded.contains("greetingChats"))
    }

    @Test fun `an old document without nearby fields decodes with empty defaults`() {
        val restored = json.decodeFromString(
            WechatData.serializer(),
            """{"userInfo":{"nickname":"我"},"chats":[{"id":"c1","type":"single","contactId":"c1"}]}""",
        )
        assertEquals("", restored.chats.single().nearbyPersonId)
        assertEquals(null, restored.chats.single().nearbyMeta)
        assertTrue(NearbyChatStore.views(restored).isEmpty())
    }
}