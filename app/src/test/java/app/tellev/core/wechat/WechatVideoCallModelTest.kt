package app.tellev.core.wechat

import app.tellev.core.storage.StDirectoryLayout
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class WechatVideoCallModelTest {
    private val root = Files.createTempDirectory("tellev-wechat-call-")
    @After fun clean() { root.toFile().deleteRecursively() }

    private fun newStore() = WechatStore(StDirectoryLayout.fromRoot(root))

    @Test fun `a document written before video calls existed reads without the new fields`() = runBlocking {
        // 旧版文档：没有 callId / videoCalls / pendingVideoCall 字段。新代码必须照常读入。
        val legacy = """
        {
          "userInfo": { "nickname": "阿测" },
          "contacts": [ { "id": "p1", "nickname": "林雨" } ],
          "chats": [ {
            "id": "c1", "type": "single", "contactId": "p1",
            "messages": [ { "id": "m1", "senderId": "p1", "type": "text", "text": "在吗", "createdAtMillis": 5 } ]
          } ]
        }
        """.trimIndent()
        Files.createDirectories(root.resolve("wechat"))
        Files.write(root.resolve("wechat").resolve("s1.json"), legacy.toByteArray())
        val data = newStore().read("s1")
        assertEquals("阿测", data.userInfo.nickname)
        assertEquals("在吗", data.chat("c1")?.messages?.first()?.text)
        assertNull(data.chat("c1")?.messages?.first()?.callId)
        assertTrue(data.videoCalls.isEmpty())
        assertNull(data.pendingVideoCall)
    }

    @Test fun `video call fields roundtrip through the store`() = runBlocking {
        val store = newStore()
        val call = WxVideoCall(
            id = "call-1", contactId = "p1", direction = WX_CALL_DIRECTION_OUT,
            startedAtMillis = 1000L, endedAtMillis = 106_000L, durationSec = 105,
            lastFramePath = "user/images/call-1-frame3.png",
            framePaths = listOf("user/images/call-1-frame1.png", "user/images/call-1-frame2.png", "user/images/call-1-frame3.png"),
        )
        val message = WxMessage(
            id = "m2", senderId = "p1", type = WX_MSG_TEXT, text = "喂，看得到我吗",
            createdAtMillis = 1100L, fromAi = true, callId = "call-1",
        )
        val record = WxMessage(
            id = "m3", senderId = "", type = WX_MSG_SYSTEM, text = "通话时长 01:45",
            createdAtMillis = 107_000L, callId = "call-1",
        )
        store.update("s1") {
            it.copy(
                userInfo = WxUserInfo(nickname = "阿测"),
                contacts = listOf(WxContact(id = "p1", nickname = "林雨")),
                chats = listOf(WxChat(id = "c1", type = WX_CHAT_SINGLE, contactId = "p1", messages = listOf(message, record))),
                videoCalls = listOf(call),
                pendingVideoCall = WxPendingCall(id = "pending-1", contactId = "p2", createdAtMillis = 2000L),
            )
        }
        val read = newStore().read("s1")
        assertEquals(listOf(call), read.videoCalls)
        assertNotNull(read.pendingVideoCall)
        assertEquals("p2", read.pendingVideoCall?.contactId)
        val messages = read.chat("c1")!!.messages
        assertEquals("call-1", messages[0].callId)
        assertEquals("call-1", messages[1].callId)
    }

    @Test fun `call json decodes with json defaults`() {
        // 新类自身容错：字段缺省走默认值，未知字段忽略。
        val json = Json { ignoreUnknownKeys = true }
        val call = json.decodeFromString(
            WxVideoCall.serializer(),
            """{"id":"c","contactId":"p1","direction":"in","startedAtMillis":1,"endedAtMillis":2,"durationSec":1,"future":true}""",
        )
        assertEquals("", call.lastFramePath)
        assertEquals(emptyList<String>(), call.framePaths)
        val pending = json.decodeFromString(
            WxPendingCall.serializer(),
            """{"id":"p","contactId":"p2","createdAtMillis":3}""",
        )
        assertEquals("p2", pending.contactId)
    }

    @Test fun `act message field defaults to null on legacy json`() {
        val json = Json { ignoreUnknownKeys = true }
        val message = json.decodeFromString(
            WxMessage.serializer(),
            """{"id":"m1","senderId":"me","text":"在吗","createdAtMillis":1}""",
        )
        assertNull(message.act)
        assertNull(message.callId)
        // 带动作的消息照常 roundtrip（act 标 id，text 是动作句）。
        val acted = json.decodeFromString(
            WxMessage.serializer(),
            """{"id":"m2","senderId":"me","text":"（连戳了你 3 下）","createdAtMillis":2,"callId":"c1","act":"poke"}""",
        )
        assertEquals("poke", acted.act)
        assertEquals("c1", acted.callId)
    }

    @Test fun `call interaction settings default and roundtrip`() {
        val defaults = WechatSettings()
        assertEquals(null, defaults.callActions)
        assertEquals(true, defaults.callTopicCards)
        assertEquals(false, defaults.callDarkUi)
        assertEquals(WX_CALL_DAYNIGHT_AUTO, defaults.callDayNight)
        // 非法值读回 auto。
        assertEquals(WX_CALL_DAYNIGHT_AUTO, normalizeCallDayNight("weird"))
        assertEquals(WX_CALL_DAYNIGHT_NIGHT, normalizeCallDayNight(WX_CALL_DAYNIGHT_NIGHT))
        // 自定义动作列表 roundtrip（JSON 编解码）。
        val actions = listOf(
            WxCallAction(id = "poke-chip", label = "戳一戳", text = "（戳了戳你）"),
            WxCallAction(id = "custom-1", label = "摸头", text = "（摸了摸你的头）", emoji = "🐾"),
        )
        val settings = WechatSettings(
            callActions = actions, callTopicCards = false,
            callDayNight = WX_CALL_DAYNIGHT_NIGHT, callDarkUi = true,
        )
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val round = json.decodeFromString(
            WechatSettings.serializer(),
            json.encodeToString(WechatSettings.serializer(), settings),
        )
        assertEquals(actions, round.callActions)
        assertEquals(false, round.callTopicCards)
        assertEquals(WX_CALL_DAYNIGHT_NIGHT, round.callDayNight)
        assertEquals(true, round.callDarkUi)
    }
    private fun recordText(sec: Int) = "通话时长 " + WechatPromptKit.callClock(sec * 1000L)

    @Test fun `a call killed mid-process gets its duration record on next load`() = runBlocking {
        // 通话进行中进程被杀：endedAtMillis 还是 0、挂断回执没写过；通话消息带 callId
        // 在私聊列表被过滤——重启绑定时 closeStaleCalls 兜底收尾，快照入口由此恢复。
        val store = newStore()
        val data = WechatData(
            userInfo = WxUserInfo(nickname = "阿测"),
            contacts = listOf(WxContact(id = "p1", nickname = "林雨")),
            chats = listOf(WxChat(id = "c1", type = WX_CHAT_SINGLE, contactId = "p1", messages = listOf(
                WxMessage(id = "m1", senderId = WX_ME, type = WX_MSG_TEXT, text = "喂", createdAtMillis = 1000L, callId = "call-1"),
                WxMessage(id = "m2", senderId = "p1", type = WX_MSG_TEXT, text = "看得到我吗", createdAtMillis = 32_000L, fromAi = true, callId = "call-1"),
            ))),
            videoCalls = listOf(WxVideoCall(
                id = "call-1", contactId = "p1", direction = WX_CALL_DIRECTION_OUT,
                startedAtMillis = 1000L, endedAtMillis = 0L, durationSec = 0,
            )),
        )
        val recovered = WechatReplyAssembler.closeStaleCalls(data, ::recordText)
        val call = recovered.videoCalls.single()
        assertEquals(32_000L, call.endedAtMillis)
        assertEquals(31, call.durationSec)
        val record = recovered.chat("c1")!!.messages.last()
        assertEquals(WX_MSG_SYSTEM, record.type)
        assertEquals("通话时长 00:31", record.text)
        assertEquals("call-1", record.callId) // 可点击 → 快照页
        // 已结束的通话原样不动；重复跑不再重复落记录。
        assertEquals(recovered, WechatReplyAssembler.closeStaleCalls(recovered, ::recordText))
    }

    @Test fun `a killed call with no messages lands a zero-length record`() {
        val data = WechatData(
            contacts = listOf(WxContact(id = "p1", nickname = "林雨")),
            chats = listOf(WxChat(id = "c1", type = WX_CHAT_SINGLE, contactId = "p1")),
            videoCalls = listOf(WxVideoCall(
                id = "call-1", contactId = "p1", direction = WX_CALL_DIRECTION_IN,
                startedAtMillis = 5000L, endedAtMillis = 0L, durationSec = 0,
            )),
        )
        val recovered = WechatReplyAssembler.closeStaleCalls(data, ::recordText)
        assertEquals(5000L, recovered.videoCalls.single().endedAtMillis)
        assertEquals(0, recovered.videoCalls.single().durationSec)
        assertEquals("通话时长 00:00", recovered.chat("c1")!!.messages.single().text)
    }
}
