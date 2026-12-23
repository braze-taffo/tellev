package app.tellev.feature.wechat

import app.tellev.core.wechat.WX_CALL_DIRECTION_OUT
import app.tellev.core.wechat.WX_CHAT_SINGLE
import app.tellev.core.wechat.WX_MEDIA_DONE
import app.tellev.core.wechat.WX_MEDIA_ERROR
import app.tellev.core.wechat.WX_MSG_IMAGE
import app.tellev.core.wechat.WX_MSG_QUOTE
import app.tellev.core.wechat.WX_MSG_SYSTEM
import app.tellev.core.wechat.WX_MSG_TEXT
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WxChat
import app.tellev.core.wechat.WxContact
import app.tellev.core.wechat.WxMessage
import app.tellev.core.wechat.WxVideoCall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 视频通话页的纯逻辑（docs/WECHAT_VIDEO_CALL_DESIGN.md §1.3/§1.6/§5）：
 * 背景帧取图优先级与通话气泡消息的过滤口径。
 */
class WechatVideoCallPageTest {

    private fun msg(
        id: String,
        type: String = WX_MSG_TEXT,
        callId: String? = null,
        status: String = "",
        path: String = "",
        sender: String = "p1",
        fromAi: Boolean = false,
    ) = WxMessage(
        id = id, senderId = sender, type = type, callId = callId,
        mediaStatus = status, mediaPath = path, fromAi = fromAi,
    )

    private fun data(vararg messages: WxMessage, calls: List<WxVideoCall> = emptyList()) = WechatData(
        contacts = listOf(WxContact(id = "p1", nickname = "林雨")),
        chats = listOf(
            WxChat(id = "p1", type = WX_CHAT_SINGLE, contactId = "p1", messages = messages.toList()),
        ),
        videoCalls = calls,
    )

    private fun call(id: String, lastFrame: String = "", frames: List<String> = emptyList()) = WxVideoCall(
        id = id,
        contactId = "p1",
        direction = WX_CALL_DIRECTION_OUT,
        startedAtMillis = 0L,
        endedAtMillis = 0L,
        durationSec = 0,
        lastFramePath = lastFrame,
        framePaths = frames,
    )

    @Test fun `background prefers lastFramePath over frame messages`() {
        val d = data(
            msg("f1", WX_MSG_IMAGE, callId = "c1", status = WX_MEDIA_DONE, path = "user/images/a.png"),
            calls = listOf(call("c1", "user/images/b.png")),
        )
        assertEquals("user/images/b.png", callBackgroundPath(d, d.chat("p1"), "c1"))
    }

    @Test fun `background falls back to the last done frame message`() {
        val d = data(
            msg("f1", WX_MSG_IMAGE, callId = "c1", status = WX_MEDIA_DONE, path = "user/images/a.png"),
            msg("f2", WX_MSG_IMAGE, callId = "c1", status = WX_MEDIA_DONE, path = "user/images/b.png"),
            // 失败帧不显示（§3.3），不参与取图。
            msg("f3", WX_MSG_IMAGE, callId = "c1", status = WX_MEDIA_ERROR, path = "user/images/c.png"),
            // 别场通话的帧不算。
            msg("f4", WX_MSG_IMAGE, callId = "c2", status = WX_MEDIA_DONE, path = "user/images/d.png"),
            // 空路径不算。
            msg("f5", WX_MSG_IMAGE, callId = "c1", status = WX_MEDIA_DONE, path = ""),
            calls = listOf(call("c1")),
        )
        assertEquals("user/images/b.png", callBackgroundPath(d, d.chat("p1"), "c1"))
    }

    @Test fun `background is null before any frame exists`() {
        val d = data(msg("m1", callId = "c1"), calls = listOf(call("c1")))
        assertNull(callBackgroundPath(d, d.chat("p1"), "c1"))
    }

    @Test fun `frame list keeps generation order including silent fallback frames`() {
        val d = data(
            msg("f1", WX_MSG_IMAGE, callId = "c1", status = WX_MEDIA_DONE, path = "user/images/a.png"),
            calls = listOf(
                call(
                    "c1",
                    lastFrame = "user/images/c.png",
                    frames = listOf("user/images/a.png", "user/images/b.png", "user/images/c.png"),
                ),
            ),
        )
        assertEquals(
            listOf("user/images/a.png", "user/images/b.png", "user/images/c.png"),
            callFramePaths(d, d.chat("p1"), "c1"),
        )
    }

    @Test fun `legacy call without recorded frames falls back to frame messages and lastFrame`() {
        val d = data(
            msg("f1", WX_MSG_IMAGE, callId = "c1", status = WX_MEDIA_DONE, path = "user/images/a.png"),
            msg("f2", WX_MSG_IMAGE, callId = "c1", status = WX_MEDIA_DONE, path = "user/images/b.png"),
            msg("fallback", WX_MSG_IMAGE, callId = "c1", status = WX_MEDIA_ERROR, path = "user/images/broken.png"),
            calls = listOf(call("c1", lastFrame = "user/images/c.png")),
        )
        assertEquals(
            listOf("user/images/a.png", "user/images/b.png", "user/images/c.png"),
            callFramePaths(d, d.chat("p1"), "c1"),
        )
    }

    @Test fun `dialogue messages keep only this call's text and quote lines`() {
        val d = data(
            msg("t1", WX_MSG_TEXT, callId = "c1"),
            msg("q1", WX_MSG_QUOTE, callId = "c1", sender = app.tellev.core.wechat.WX_ME),
            // 帧图走背景、系统记录行走私聊列表，都不进通话气泡。
            msg("img", WX_MSG_IMAGE, callId = "c1", status = WX_MEDIA_DONE, path = "x.png"),
            msg("sys", WX_MSG_SYSTEM, callId = "c1"),
            // 别场通话与普通聊天消息不算。
            msg("other", WX_MSG_TEXT, callId = "c2"),
            msg("plain", WX_MSG_TEXT),
        )
        assertEquals(
            listOf("t1", "q1"),
            callDialogueMessages(d.chat("p1"), "c1").map { it.id },
        )
    }

    @Test fun `pending count counts my messages after the last AI reply in this call only`() {
        val me = app.tellev.core.wechat.WX_ME
        val d = data(
            msg("a1", callId = "c1", sender = "p1", fromAi = true),
            msg("u1", callId = "c1", sender = me),
            msg("u2", callId = "c1", sender = me),
            // 普通私聊消息、别场通话、对方消息都不算待回复。
            msg("plain", sender = me),
            msg("u3", callId = "c2", sender = me),
            msg("otherPeer", callId = "c1", sender = "p1"),
        )
        assertEquals(2, callPendingCount(d.chat("p1"), "c1"))
        assertEquals(1, callPendingCount(d.chat("p1"), "c2"))
        assertEquals(0, callPendingCount(d.chat("p1"), "c3"))
        assertEquals(0, callPendingCount(null, "c1"))
    }

    @Test fun `reply count counts this call's AI messages only`() {
        val me = app.tellev.core.wechat.WX_ME
        val d = data(
            msg("a1", callId = "c1", sender = "p1", fromAi = true),
            msg("f1", WX_MSG_IMAGE, callId = "c1", sender = "p1", fromAi = true),
            msg("u1", callId = "c1", sender = me),
            // 普通私聊的 AI 回复、别场通话的 AI 消息、对方不带 fromAi 的消息都不算。
            msg("plain", sender = "p1", fromAi = true),
            msg("a2", callId = "c2", sender = "p1", fromAi = true),
            msg("other", callId = "c1", sender = "p1"),
        )
        assertEquals(2, callReplyCount(d.chat("p1"), "c1"))
        assertEquals(1, callReplyCount(d.chat("p1"), "c2"))
        assertEquals(0, callReplyCount(d.chat("p1"), "c3"))
        assertEquals(0, callReplyCount(null, "c1"))
    }
}
