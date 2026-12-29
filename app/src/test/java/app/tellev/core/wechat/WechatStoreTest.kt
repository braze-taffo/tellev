package app.tellev.core.wechat

import app.tellev.core.storage.StDirectoryLayout
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class WechatStoreTest {
    private val root = Files.createTempDirectory("tellev-wechat-store-")
    @After fun clean() { root.toFile().deleteRecursively() }

    private fun newStore() = WechatStore(StDirectoryLayout.fromRoot(root))

    @Test fun `missing session reads as empty data`() = runBlocking {
        assertEquals(WechatData(), newStore().read("s1"))
        assertNull(newStore().readRaw("s1"))
    }

    @Test fun `write then read roundtrips contacts chats and moments`() = runBlocking {
        val store = newStore()
        val contact = WxContact(id = "p1", nickname = "林雨", remark = "小雨", gender = WX_GENDER_FEMALE, relation = "同学", persona = "文静")
        val chat = WxChat(
            id = "c1", type = WX_CHAT_SINGLE, contactId = "p1", unread = 2,
            messages = listOf(
                WxMessage(id = "m1", senderId = "me", type = WX_MSG_TEXT, text = "你好", createdAtMillis = 5L),
                WxMessage(id = "m2", senderId = "p1", type = WX_MSG_IMAGE, text = "[image]a girl[/image]", mediaStatus = WX_MEDIA_PENDING, fromAi = true),
            ),
        )
        val data = WechatData(userInfo = WxUserInfo(nickname = "阿测"), contacts = listOf(contact), chats = listOf(chat))
        store.write("s1", data)
        assertEquals(data, store.read("s1"))
    }

    @Test fun `unknown fields are tolerated on load and dropped by update`() = runBlocking {
        val store = newStore()
        store.update("s2") { it.copy(userInfo = WxUserInfo(nickname = "甲")) }
        // Simulate a future version adding a field: patch the file JSON directly.
        val file = root.resolve("wechat").resolve("s2.json")
        val patched = store.readRaw("s2")!!.toMutableMap().apply {
            put("future_field", kotlinx.serialization.json.JsonPrimitive(1))
        }
        Files.write(file, kotlinx.serialization.json.JsonObject(patched).toString().toByteArray())
        // Loading tolerates the unknown field instead of crashing…
        assertEquals("甲", store.read("s2").userInfo.nickname)
        // …but the next typed update rewrites the document without it.
        store.update("s2") { it.copy(userInfo = WxUserInfo(nickname = "乙")) }
        assertEquals("乙", store.read("s2").userInfo.nickname)
        assertNull(store.readRaw("s2")!!["future_field"])
    }

    @Test fun `hostile session ids sanitize to a single file`() = runBlocking {
        val store = newStore()
        store.update("a/b\\c:d") { it.copy(userInfo = WxUserInfo(nickname = "甲")) }
        assertTrue(root.resolve("wechat").toFile().list()!!.size == 1)
        assertEquals("甲", store.read("a/b\\c:d").userInfo.nickname)
    }

    @Test fun `delete removes the document`() = runBlocking {
        val store = newStore()
        store.write("s3", WechatData(userInfo = WxUserInfo(nickname = "甲")))
        store.delete("s3")
        assertEquals(WechatData(), store.read("s3"))
    }

    @Test fun `deleted phones rest in the trash and can be restored`() = runBlocking {
        val store = newStore()
        store.write("s3", WechatData(userInfo = WxUserInfo(nickname = "甲")))
        store.write("s5", WechatData(userInfo = WxUserInfo(nickname = "乙")))
        store.delete("s3")
        // Gone from the live folder, present in the trash.
        assertEquals(WechatData(), store.read("s3"))
        assertTrue(store.listIds().contains("s5"))
        assertTrue(store.listIds().contains("s3") == false)
        assertEquals(listOf("s3"), store.listIds(inTrash = true))
        assertTrue(store.exists("s3") == false)
        // Restoring brings the whole phone back, byte for byte.
        assertTrue(store.restoreFromTrash("s3"))
        assertEquals("甲", store.read("s3").userInfo.nickname)
        assertTrue(store.listIds(inTrash = true).isEmpty())
        // A second restore has nothing to do; a live document is never overwritten by trash.
        assertTrue(store.restoreFromTrash("s3") == false)
        store.write("s3", WechatData(userInfo = WxUserInfo(nickname = "丙")))
        assertTrue(store.restoreFromTrash("s3") == false)
        assertEquals("丙", store.read("s3").userInfo.nickname)
    }

    @Test fun `the unbound phone document is handed to the bound session once`() = runBlocking {
        val store = newStore()
        store.write("default", WechatData(userInfo = WxUserInfo(nickname = "甲")))
        store.adoptLegacyDefault("session-1")
        assertEquals("甲", store.read("session-1").userInfo.nickname)
        assertNull(store.readRaw("default"))
        // A session that already has its own phone keeps it, and the pseudo document stays.
        store.write("default", WechatData(userInfo = WxUserInfo(nickname = "甲")))
        store.write("session-2", WechatData(userInfo = WxUserInfo(nickname = "乙")))
        store.adoptLegacyDefault("session-2")
        assertEquals("乙", store.read("session-2").userInfo.nickname)
        assertEquals("甲", store.read("default").userInfo.nickname)
    }

    @Test fun `an unreadable document aborts the update instead of being rebuilt from empty`() = runBlocking {
        val store = newStore()
        store.write(
            "s4",
            WechatData(userInfo = WxUserInfo(nickname = "甲"), contacts = listOf(WxContact(id = "p1", nickname = "林雨"))),
        )
        val file = root.resolve("wechat").resolve("s4.json")
        val damaged = store.readRaw("s4")!!.toMutableMap().apply {
            put("contacts", kotlinx.serialization.json.JsonPrimitive("not a list"))
        }
        Files.write(file, kotlinx.serialization.json.JsonObject(damaged).toString().toByteArray())
        // Reading for display falls back to empty…
        assertEquals(WechatData(), store.read("s4"))
        // …but a write must refuse to transform that stand-in.
        val error = runCatching { store.update("s4") { it.copy(userInfo = WxUserInfo(nickname = "乙")) } }.exceptionOrNull()
        assertTrue(error is WechatDocumentUnreadable)
        // The damaged file is left exactly as it was found.
        assertEquals("not a list", store.readRaw("s4")!!["contacts"].toString().trim('"'))
    }

    @Test fun `an undecodable document reads empty with the incompatible flag`() = runBlocking {
        val store = newStore()
        store.write("s6", WechatData(userInfo = WxUserInfo(nickname = "甲")))
        Files.write(root.resolve("wechat").resolve("s6.json"), "{ not json".toByteArray())
        val (data, incompatible) = store.readChecked("s6")
        // 旧/坏数据不崩、不被当空档覆盖：读回空档并带上不兼容标记，界面据此提示新建对话。
        assertEquals(WechatData(), data)
        assertTrue(incompatible)
        assertEquals(WechatData(), store.read("s6"))
        // 不存在的档没有标记；正常档也没有。
        assertTrue(store.readChecked("missing").second == false)
        store.write("s7", WechatData(userInfo = WxUserInfo(nickname = "乙")))
        assertTrue(store.readChecked("s7").second == false)
    }

    @Test fun `reset rewrites a readable document and returns what it replaced`() = runBlocking {
        val store = newStore()
        val old = WechatData(
            userInfo = WxUserInfo(nickname = "甲"),
            contacts = listOf(WxContact(id = "p1", nickname = "林雨")),
        )
        store.write("s8", old)
        val (before, incompatible) = store.reset("s8") { WechatData(userInfo = it.userInfo) }
        // 返回重置前的完整文档（删媒体文件需要它），并说明文档本身没坏。
        assertEquals(old, before)
        assertTrue(incompatible == false)
        assertEquals(old.userInfo, store.read("s8").userInfo)
        assertTrue(store.read("s8").contacts.isEmpty())
    }

    @Test fun `reset overwrites an unreadable document instead of aborting`() = runBlocking {
        val store = newStore()
        store.write("s9", WechatData(userInfo = WxUserInfo(nickname = "旧")))
        Files.write(root.resolve("wechat").resolve("s9.json"), "{ not json".toByteArray())
        // 与 update 相反：坏档正是清除的对象，按空手机传给变换并带上不兼容标记。
        val (before, incompatible) = store.reset("s9") { WechatData(userInfo = WxUserInfo(nickname = "新")) }
        assertEquals(WechatData(), before)
        assertTrue(incompatible)
        assertEquals("新", store.read("s9").userInfo.nickname)
        assertTrue(store.readChecked("s9").second == false)
    }

    @Test fun `legacy inverted AI quotes are repaired on read and update`() = runBlocking {
        val store = newStore()
        val bad = WechatData(
            userInfo = WxUserInfo(nickname = "赵阳"),
            contacts = listOf(WxContact(id = "p1", nickname = "江棠")),
            chats = listOf(WxChat(
                id = "c1", type = WX_CHAT_SINGLE, contactId = "p1",
                messages = listOf(
                    WxMessage(id = "u1", senderId = WX_ME, type = WX_MSG_TEXT, text = "原话", createdAtMillis = 1L),
                    WxMessage(
                        id = "q1", senderId = WX_ME, senderName = "赵阳", type = WX_MSG_QUOTE,
                        text = "回复", quoteText = "原话", fromAi = true, createdAtMillis = 2L,
                    ),
                ),
            )),
        )
        store.write("legacy", bad)
        val read = store.read("legacy").chats.single().messages[1]
        assertEquals("p1", read.senderId)
        assertEquals(WX_ME, read.quoteSenderId)
        assertEquals("赵阳", read.quoteSenderName)
        // update also decodes through the same repair and persists the fixed document.
        store.update("legacy") { it.copy(nowMillis = 9L) }
        val raw = root.resolve("wechat").resolve("legacy.json").toFile().readText()
        assertTrue(raw.contains("\"senderId\": \"p1\""))
    }
}
