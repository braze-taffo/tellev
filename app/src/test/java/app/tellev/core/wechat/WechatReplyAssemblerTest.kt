package app.tellev.core.wechat

import app.tellev.core.model.ChatMessage
import app.tellev.core.model.MessageRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WechatReplyAssemblerTest {

    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        java.util.Calendar.getInstance().run {
            clear()
            set(year, month - 1, day, hour, minute, 0)
            timeInMillis
        }

    private fun contact(id: String, nickname: String, remark: String = "") =
        WxContact(id = id, nickname = nickname, remark = remark)

    private fun singleChat(id: String, contactId: String, messages: List<WxMessage> = emptyList()) =
        WxChat(id = id, type = WX_CHAT_SINGLE, contactId = contactId, messages = messages)

    private fun data(
        contacts: List<WxContact> = emptyList(),
        chats: List<WxChat> = emptyList(),
        nickname: String = "阿测",
        nowMillis: Long = 0L,
        storyImports: List<WxStoryImport> = emptyList(),
    ) = WechatData(
        userInfo = WxUserInfo(nickname = nickname),
        contacts = contacts,
        chats = chats,
        nowMillis = nowMillis,
        storyImports = storyImports,
    )

    private fun floor(id: String, content: String, role: MessageRole = MessageRole.Character) =
        ChatMessage(id = id, role = role, name = "Char", content = content, createdAtMillis = 1L)

    private fun block(chatName: String, chatType: String = "私聊", vararg lines: String) =
        "<wechat date=\"2026-12-04\" chatType=\"$chatType\" chatName=\"$chatName\">\n" +
            lines.joinToString("\n") + "\n</wechat>"

    // ----------------------------------------------------------------------
    // messagesFromLines
    // ----------------------------------------------------------------------

    @Test fun `senders resolve to me contact or raw group label`() {
        val d = data(contacts = listOf(contact("p1", "林雨", remark = "小雨")))
        val group = WxChat(id = "g1", type = WX_CHAT_GROUP, groupName = "群", memberIds = listOf("p1"))
        val lines = WechatReplyParser.parseBlock(
            WechatReplyParser.extractReplyBlock(
                block("群", "群聊", "[21:05] [文本]阿测: 我来了", "[21:06] [文本]小雨: 好", "[21:07] [文本]路人甲: 你们聊")
            )
        )
        val out = WechatReplyAssembler.messagesFromLines(group, d, lines, clock = at(2026, 12, 4, 21, 10))
        assertEquals(WX_ME, out[0].senderId)
        assertEquals("阿测", out[0].senderName)
        // Remark wins as the display name; the id is the contact's.
        assertEquals("p1", out[1].senderId)
        assertEquals("小雨", out[1].senderName)
        // Unknown group name keeps the raw label.
        assertEquals("", out[2].senderId)
        assertEquals("路人甲", out[2].senderName)
    }

    @Test fun `single chat lines without sender come from the peer`() {
        val d = data(contacts = listOf(contact("p1", "江棠")))
        val lines = WechatReplyParser.parseBlock(WechatReplyParser.extractReplyBlock(block("江棠", "私聊", "[21:05] 在吗")))
        val out = WechatReplyAssembler.messagesFromLines(singleChat("c1", "p1"), d, lines, clock = at(2026, 12, 4, 21, 6))
        assertEquals(1, out.size)
        assertEquals("p1", out[0].senderId)
        assertEquals(true, out[0].fromAi)
    }

    @Test fun `a media line of a kind the window's content tier lacks degrades to text`() {
        val d = data(contacts = listOf(contact("p1", "江棠")))
        val chat = singleChat("c1", "p1")
        val lines = WechatReplyParser.parseBlock(
            WechatReplyParser.extractReplyBlock(
                block(
                    "江棠", "私聊",
                    "[21:05] [图片]江棠: [img_Declare]一只猫[/img_Declare][image]a cat[/image]",
                    "[21:06] [视频]江棠: [video_Declare]城市夜景[/video_Declare][video]a city at night[/video]",
                ),
            ),
        )
        // 默认（视频版）：两张都成媒体消息。
        val videoTier = WechatReplyAssembler.messagesFromLines(chat, d, lines, clock = at(2026, 12, 4, 21, 10))
        assertEquals(listOf(WX_MSG_IMAGE, WX_MSG_VIDEO), videoTier.map { it.type })
        assertEquals(WX_MEDIA_PENDING, videoTier[0].mediaStatus)
        // 生图版：图片保留，视频降成文字（用中文简述）。
        val imageTier = WechatReplyAssembler.messagesFromLines(
            chat, d, lines, clock = at(2026, 12, 4, 21, 10), mediaTier = WX_TIER_IMAGE,
        )
        assertEquals(listOf(WX_MSG_IMAGE, WX_MSG_TEXT), imageTier.map { it.type })
        assertEquals("城市夜景", imageTier[1].text)
        // 文字版：两张都降成文字。
        val textTier = WechatReplyAssembler.messagesFromLines(
            chat, d, lines, clock = at(2026, 12, 4, 21, 10), mediaTier = WX_TIER_TEXT,
        )
        assertEquals(listOf(WX_MSG_TEXT, WX_MSG_TEXT), textTier.map { it.type })
        assertEquals(listOf("一只猫", "城市夜景"), textTier.map { it.text })
    }

    @Test fun `a media line without a summary is dropped whole when the tier lacks it`() {
        val d = data(contacts = listOf(contact("p1", "江棠")))
        val lines = WechatReplyParser.parseBlock(
            WechatReplyParser.extractReplyBlock(block("江棠", "私聊", "[21:05] [图片]江棠: [image]a cat[/image]")),
        )
        val out = WechatReplyAssembler.messagesFromLines(
            singleChat("c1", "p1"), d, lines, clock = at(2026, 12, 4, 21, 10), mediaTier = WX_TIER_TEXT,
        )
        assertTrue(out.isEmpty())
    }

    @Test fun `unstamped lines take the clock and never precede the window's last message`() {
        val d = data(contacts = listOf(contact("p1", "江棠")))
        val lines = WechatReplyParser.parseBlock(WechatReplyParser.extractReplyBlock(block("江棠", "私聊", "好", "嗯")))
        val last = WxMessage(id = "old", senderId = "p1", createdAtMillis = at(2026, 12, 4, 22, 0))
        val out = WechatReplyAssembler.messagesFromLines(
            singleChat("c1", "p1", listOf(last)), d, lines, clock = at(2026, 12, 4, 21, 0),
        )
        // The clock is behind the window; the messages must not go back in time.
        assertTrue(out[0].createdAtMillis >= last.createdAtMillis)
        assertTrue(out[1].createdAtMillis >= out[0].createdAtMillis)
    }

    @Test fun `an empty window starts from earliest instead of the clock`() {
        val d = data(contacts = listOf(contact("p1", "江棠")))
        val lines = WechatReplyParser.parseBlock(
            WechatReplyParser.extractReplyBlock(block("江棠", "私聊", "[21:05] 早"))
        )
        val clock = at(2026, 12, 4, 23, 0)
        val earliest = at(2026, 12, 4, 12, 0)
        val out = WechatReplyAssembler.messagesFromLines(
            singleChat("c1", "p1"), d, lines, clock = clock, earliest = earliest,
        )
        // The stamp 21:05 resolves to today — before the clock, which is fine for a story block.
        assertEquals(at(2026, 12, 4, 21, 5), out[0].createdAtMillis)
    }

    @Test fun `stamped lines move as a whole with shiftMs and unstamped ones keep the clock`() {
        val d = data(contacts = listOf(contact("p1", "江棠")))
        val day = 24L * 60 * 60 * 1000
        val stamped = WechatReplyParser.parseBlock(
            WechatReplyParser.extractReplyBlock(block("江棠", "私聊", "[21:05] 早", "[21:06] 中", "[21:07] 晚"))
        )
        val moved = WechatReplyAssembler.messagesFromLines(
            singleChat("c1", "p1"), d, stamped, clock = at(2026, 12, 4, 21, 10),
            // The story path is the only shiftMs caller: the floor's time is the truth.
            clampToWindow = false, shiftMs = day,
        )
        assertEquals(
            listOf(at(2026, 12, 5, 21, 5), at(2026, 12, 5, 21, 6), at(2026, 12, 5, 21, 7)),
            moved.map { it.createdAtMillis },
        )
        // An unstamped line is not part of the shift: it takes the clock.
        val unstamped = WechatReplyParser.parseBlock(
            WechatReplyParser.extractReplyBlock(block("江棠", "私聊", "没戳的一句"))
        )
        val kept = WechatReplyAssembler.messagesFromLines(
            singleChat("c1", "p1"), d, unstamped, clock = at(2026, 12, 4, 21, 10), shiftMs = day,
        )
        assertEquals(at(2026, 12, 4, 21, 10), kept[0].createdAtMillis)
    }

    @Test fun `a block dated before midnight but written after it lands after the message it answers`() {
        val mine = WxMessage(id = "u1", senderId = WX_ME, createdAtMillis = at(2026, 10, 31, 0, 1))
        val d = data(contacts = listOf(contact("p1", "江棠")), chats = listOf(singleChat("c1", "p1", listOf(mine))))
        val body = "<wechat date=\"2026-10-30\" chatType=\"私聊\" chatName=\"江棠\">\n" +
            "[00:03] [文本]江棠: 哪条小路，我今晚就在围岭那片拍的\n" +
            "[00:15] [文本]江棠: 没看见，我在楼上\n</wechat>"
        val merge = WechatReplyAssembler.mergeStory(
            d, listOf(taggedFloor("f1", body, time = "2026-10-31 00:16:00")),
        )
        val imported = merge.data.chat("c1")!!.messages.filterNot { it.id == "u1" }
        assertEquals(listOf(at(2026, 10, 31, 0, 3), at(2026, 10, 31, 0, 15)), imported.map { it.createdAtMillis })
    }

    @Test fun `typed payload lines map onto the stored message fields`() {
        val d = data(contacts = listOf(contact("p1", "江棠")))
        val lines = WechatReplyParser.parseBlock(
            WechatReplyParser.extractReplyBlock(
                block(
                    "江棠",
                    "私聊",
                    "[21:00] [语音]江棠: 八个字左右的一句话哦",
                    "[21:01] [红包]江棠: 66.66元|拿去喝奶茶",
                    "[21:02] [转账]江棠: 500元|房租",
                    "[21:03] [定位]江棠: 江边小酒馆|滨江路88号",
                    "[21:04] [引用]江棠: 阿测: 在吗|在的怎么了",
                    "[21:05] [图片]江棠: a tired woman",
                )
            )
        )
        val out = WechatReplyAssembler.messagesFromLines(singleChat("c1", "p1"), d, lines, clock = at(2026, 12, 4, 21, 6))
        assertEquals(listOf(WX_MSG_VOICE, WX_MSG_REDPACKET, WX_MSG_TRANSFER, WX_MSG_LOCATION, WX_MSG_QUOTE, WX_MSG_IMAGE), out.map { it.type })
        // Voice length derives from the transcript length.
        assertEquals((("八个字左右的一句话哦").length / 4).coerceIn(1, 60), out[0].durationSec)
        assertEquals("66.66", out[1].amount)
        assertEquals("拿去喝奶茶", out[1].note)
        assertEquals("500", out[2].amount)
        assertEquals("房租", out[2].note)
        assertEquals("江边小酒馆", out[3].targetName)
        assertEquals("滨江路88号", out[3].note)
        assertEquals(WX_ME, out[4].quoteSenderId)
        assertEquals("阿测", out[4].quoteSenderName)
        assertEquals("在吗", out[4].quoteText)
        assertEquals("在的怎么了", out[4].text)
        // Images enter the media pipeline as pending.
        assertEquals(WX_MEDIA_PENDING, out[5].mediaStatus)
    }

    @Test fun `text lines embedding media tags split into separate messages`() {
        val d = data(contacts = listOf(contact("p1", "江棠")))
        val lines = WechatReplyParser.parseBlock(
            WechatReplyParser.extractReplyBlock(block("江棠", "私聊", "[21:00] 看这个 [image]a cat[/image] 好玩吧"))
        )
        val out = WechatReplyAssembler.messagesFromLines(singleChat("c1", "p1"), d, lines, clock = at(2026, 12, 4, 21, 1))
        assertEquals(listOf(WX_MSG_TEXT, WX_MSG_IMAGE, WX_MSG_TEXT), out.map { it.type })
        assertEquals(WX_MEDIA_PENDING, out[1].mediaStatus)
    }

    @Test fun `a declare in front of a picture stays out of the words around it`() {
        val d = data(contacts = listOf(contact("p1", "江棠")))
        val lines = WechatReplyParser.parseBlock(
            WechatReplyParser.extractReplyBlock(
                block(
                    "江棠", "私聊",
                    "[21:00] [文本]江棠: 看这个 [img_Declare]一只猫[/img_Declare][image]a cat[/image] 好玩吧",
                    "[21:01] [图片]江棠: [img_Declare]一只狗[/img_Declare][image]a dog[/image]",
                ),
            ),
        )
        val out = WechatReplyAssembler.messagesFromLines(singleChat("c1", "p1"), d, lines, clock = at(2026, 12, 4, 21, 1))
        assertEquals(listOf(WX_MSG_TEXT, WX_MSG_IMAGE, WX_MSG_TEXT, WX_MSG_IMAGE), out.map { it.type })
        // The declare never shows up as bubble text; it belongs to the picture.
        assertEquals(listOf("看这个", "好玩吧"), out.filter { it.type == WX_MSG_TEXT }.map { it.text })
        assertEquals(listOf("一只猫", "一只狗"), out.filter { it.type == WX_MSG_IMAGE }.map { it.declare })
        assertEquals("[image]a cat[/image]", out[1].text)
    }

    @Test fun `a reworded summary alone keeps the finished picture`() {
        val d = data(contacts = listOf(contact("p1", "江棠")), chats = listOf(singleChat("c1", "p1")))
        val body = block("江棠", "私聊", "[21:05] [图片]江棠: [img_Declare]一只猫[/img_Declare][image]a cat[/image]")
        val first = WechatReplyAssembler.mergeStory(d, listOf(taggedFloor("f1", body)))
        assertEquals(1, first.media.size)
        val generated = first.data.withPictures(WX_MEDIA_DONE) { "user/generated/$it.webp" }
        val second = WechatReplyAssembler.mergeStory(
            generated, listOf(taggedFloor("f1", body.replace("一只猫", "一只橘猫"), time = "2026-12-04 22:30:00")),
        )
        // Kind and prompt are the same: nothing is generated again, and the new summary is kept.
        assertEquals(emptyList<Pair<String, String>>(), second.media)
        val kept = second.data.chat("c1")!!.messages.single()
        assertEquals("一只橘猫", kept.declare)
        assertEquals(WX_MEDIA_DONE, kept.mediaStatus)
        assertEquals("user/generated/0.webp", kept.mediaPath)
    }

    // ----------------------------------------------------------------------
    // routeBlock
    // ----------------------------------------------------------------------

    @Test fun `blocks route by remark nickname or group name`() {
        val d = data(contacts = listOf(contact("p1", "林雨", remark = "小雨"), contact("p2", "陈阳")))
        val chats = listOf(singleChat("c1", "p1"), WxChat(id = "g1", type = WX_CHAT_GROUP, groupName = "周末爬山群"))

        fun name(n: String, type: String = "私聊") = WechatReplyParser.extractReplyBlock(block(n, type, "[21:00] x"))

        assertEquals("c1", WechatReplyAssembler.routeBlock(d, chats, name("小雨"))!!.first.id)
        assertEquals("c1", WechatReplyAssembler.routeBlock(d, chats, name("林雨"))!!.first.id)
        assertEquals("g1", WechatReplyAssembler.routeBlock(d, chats, name("周末爬山群", "群聊"))!!.first.id)
        // A contact without a window yet gets one (id = the contact's id), marked new.
        val (chat, isNew) = WechatReplyAssembler.routeBlock(d, chats, name("陈阳"))!!
        assertEquals("p2", chat.id)
        assertTrue(isNew)
        // A name matching nothing is not a window.
        assertNull(WechatReplyAssembler.routeBlock(d, chats, name("陌生人")))
        // Untyped blocks try contacts first, then groups.
        val untyped = WechatReplyParser.extractReplyBlock(
            "<wechat date=\"2026-12-04\" chatName=\"周末爬山群\">\n[21:00] x\n</wechat>"
        )
        assertNull(untyped.chatType)
        assertEquals("g1", WechatReplyAssembler.routeBlock(d, chats, untyped)!!.first.id)
    }

    @Test fun `a private block named after the user goes to the one contact who speaks in it`() {
        val d = data(contacts = listOf(contact("p1", "林雨", remark = "小雨"), contact("p2", "陈阳")))
        val chats = listOf(WxChat(id = "g1", type = WX_CHAT_GROUP, groupName = "周末爬山群"))
        // 正文把私聊块命名成了机主自己的昵称（这个联系人还没有聊天记录时会发生）。
        val misnamed = WechatReplyParser.extractReplyBlock(block("阿测", "私聊", "[21:05] [文本]小雨: 在吗", "[21:06] [文本]林雨: 睡了吗"))
        val (chat, isNew) = WechatReplyAssembler.routeBlock(d, chats, misnamed)!!
        assertEquals("p1", chat.id)
        assertTrue(isNew)
        // 块里只有机主自己的话、或几个人说话：不知道归谁，仍然不路由。
        assertNull(WechatReplyAssembler.routeBlock(d, chats, WechatReplyParser.extractReplyBlock(block("阿测", "私聊", "[21:05] [文本]阿测: 在吗"))))
        assertNull(
            WechatReplyAssembler.routeBlock(
                d, chats, WechatReplyParser.extractReplyBlock(block("阿测", "私聊", "[21:05] [文本]小雨: 在吗", "[21:06] [文本]陈阳: 谁叫我")),
            ),
        )
        // 群聊块不适用；名字不是机主昵称的陌生块照旧不路由。
        assertNull(WechatReplyAssembler.routeBlock(d, chats, WechatReplyParser.extractReplyBlock(block("阿测", "群聊", "[21:05] [文本]小雨: 在吗"))))
        assertNull(WechatReplyAssembler.routeBlock(d, chats, WechatReplyParser.extractReplyBlock(block("陌生人", "私聊", "[21:05] [文本]小雨: 在吗"))))
        // 已有窗口时归到那个窗口，不算新窗口。
        val existing = chats + singleChat("c1", "p1")
        assertEquals(false, WechatReplyAssembler.routeBlock(d, existing, misnamed)!!.second)
    }

    // ----------------------------------------------------------------------
    // mergeStory
    // ----------------------------------------------------------------------

    private fun taggedFloor(id: String, body: String, time: String = "2026-12-04 21:10:00") =
        floor(id, "$body\n<CurrentDateTime>$time</CurrentDateTime>")

    @Test fun `a new floor adds its blocks to the routed windows`() {
        val d = data(contacts = listOf(contact("p1", "江棠")), chats = listOf(singleChat("c1", "p1")))
        val floor = taggedFloor(
            "f1",
            "她掏出手机。\n" + block("江棠", "私聊", "[21:05] [文本]江棠: 在吗", "[21:06] [文本]江棠: 想你了"),
        )
        val merge = WechatReplyAssembler.mergeStory(d, listOf(floor))
        assertTrue(merge.changed)
        val chat = merge.data.chat("c1")!!
        assertEquals(2, chat.messages.size)
        assertEquals(2, chat.unread)
        assertEquals(2, merge.addedPerChat["c1"])
        assertTrue(merge.media.isEmpty())
        assertEquals(listOf(WxStoryImport("f1", at(2026, 12, 4, 21, 10), chat.messages.map { it.id })), merge.data.storyImports)
        // The clock takes the story's latest time (the first sync also migrates it).
        assertEquals(at(2026, 12, 4, 21, 10), merge.data.nowMillis)
        assertEquals(at(2026, 12, 4, 21, 10), merge.data.storyTimeMillis)
        assertEquals(true, merge.data.clockMigrated)
    }

    @Test fun `a regenerated floor whose time moved is withdrawn and read again`() {
        val d = data(contacts = listOf(contact("p1", "江棠")), chats = listOf(singleChat("c1", "p1")))
        val original = taggedFloor("f1", block("江棠", "私聊", "[21:05] 旧内容"))
        val first = WechatReplyAssembler.mergeStory(d, listOf(original))
        val oldIds = first.data.chat("c1")!!.messages.map { it.id }

        // Same floor id, new text and a moved time tag: a regeneration the phone must follow.
        val regenerated = taggedFloor(
            "f1",
            block("江棠", "私聊", "[21:05] 新内容", "[21:06] 再说一句"),
            time = "2026-12-04 22:00:00",
        )
        val second = WechatReplyAssembler.mergeStory(first.data, listOf(regenerated))
        assertTrue(second.changed)
        val chat = second.data.chat("c1")!!
        // The old messages are gone; the fresh read is in their place.
        assertTrue(oldIds.none { id -> chat.messages.any { it.id == id } })
        assertEquals(2, chat.messages.size)
        assertEquals("新内容", chat.messages[0].text)
    }

    @Test fun `a regenerated floor that keeps its time does not touch the phone`() {
        val d = data(contacts = listOf(contact("p1", "江棠")), chats = listOf(singleChat("c1", "p1")))
        val original = taggedFloor("f1", block("江棠", "私聊", "[21:05] 旧内容"))
        val first = WechatReplyAssembler.mergeStory(d, listOf(original))
        val messages = first.data.chat("c1")!!.messages

        // Same floor id, rewritten text, same time: 方案 a — the phone keeps what it has,
        // even though the story's text is different now.
        val regenerated = taggedFloor("f1", block("江棠", "私聊", "[21:05] 新内容"))
        val second = WechatReplyAssembler.mergeStory(first.data, listOf(regenerated))
        assertEquals(false, second.changed)
        assertEquals(first.data, second.data)
        assertEquals(messages, second.data.chat("c1")!!.messages)
    }

    @Test fun `an edited floor that keeps its time keeps the wechat side edits too`() {
        val d = data(contacts = listOf(contact("p1", "江棠")), chats = listOf(singleChat("c1", "p1")))
        val floor = taggedFloor("f1", block("江棠", "私聊", "[21:05] 你好"))
        val first = WechatReplyAssembler.mergeStory(d, listOf(floor))
        // The user edited the imported message by hand (deleted it) in WeChat.
        val edited = WechatReplyAssembler.deletedMessage(first.data, "c1", first.data.chat("c1")!!.messages[0].id)
        // A pure story-text edit with the time untouched must not bring the message back.
        val rewritten = taggedFloor("f1", "她想了想。\n" + block("江棠", "私聊", "[21:05] 你好"))
        val second = WechatReplyAssembler.mergeStory(edited, listOf(rewritten))
        assertEquals(false, second.changed)
        assertTrue(second.data.chat("c1")!!.messages.isEmpty())
    }

    @Test fun `a floor whose time is removed is withdrawn`() {
        val d = data(contacts = listOf(contact("p1", "江棠")), chats = listOf(singleChat("c1", "p1")))
        val first = WechatReplyAssembler.mergeStory(d, listOf(taggedFloor("f1", block("江棠", "私聊", "[21:05] 你好"))))
        assertTrue(first.data.chat("c1")!!.messages.isNotEmpty())
        // The user deleted the time tag, and the block's lines carry no stamps either:
        // the floor is undated now, so its contribution is withdrawn and not re-read.
        val untaggedFloor = floor("f1", "<wechat date=\"2026-12-04\" chatType=\"私聊\" chatName=\"江棠\">\n你好\n</wechat>")
        val second = WechatReplyAssembler.mergeStory(first.data, listOf(untaggedFloor))
        assertTrue(second.changed)
        assertTrue(second.data.chat("c1")!!.messages.isEmpty())
        assertTrue(second.data.storyImports.isEmpty())
    }

    @Test fun `a deleted floor takes its messages away`() {
        val d = data(contacts = listOf(contact("p1", "江棠")), chats = listOf(singleChat("c1", "p1")))
        val first = WechatReplyAssembler.mergeStory(d, listOf(taggedFloor("f1", block("江棠", "私聊", "[21:05] 你好"))))
        assertTrue(first.data.chat("c1")!!.messages.isNotEmpty())
        // The floor disappears from the story.
        val second = WechatReplyAssembler.mergeStory(first.data, emptyList())
        assertTrue(second.changed)
        assertTrue(second.data.chat("c1")!!.messages.isEmpty())
        assertTrue(second.data.storyImports.isEmpty())
        // With the dated floor gone the story has no time either: the clock returns to S0.
        assertEquals(0L, second.data.nowMillis)
        assertEquals(0L, second.data.storyTimeMillis)
    }

    @Test fun `an unchanged floor is a no-op`() {
        val d = data(contacts = listOf(contact("p1", "江棠")), chats = listOf(singleChat("c1", "p1")))
        val floor = taggedFloor("f1", block("江棠", "私聊", "[21:05] 你好"))
        val first = WechatReplyAssembler.mergeStory(d, listOf(floor))
        val second = WechatReplyAssembler.mergeStory(first.data, listOf(floor))
        assertEquals(false, second.changed)
        assertEquals(first.data, second.data)
    }

    // ----------------------------------------------------------------------
    // mergeStory: pictures of a re-read floor
    // ----------------------------------------------------------------------

    private val pictureLine = "[21:05] [图片]江棠: [image]a cat[/image]"

    /** The phone with every picture message in chat `c1` stored as generated. */
    private fun WechatData.withPictures(status: String, path: (Int) -> String) = copy(
        chats = chats.map { chat ->
            if (chat.id != "c1") chat else chat.copy(messages = chat.messages.mapIndexed { index, message ->
                if (message.type != WX_MSG_IMAGE) message
                else message.copy(mediaStatus = status, mediaPath = path(index), mediaFormat = "webp")
            })
        },
    )

    @Test fun `a like the story writes as the user is skipped and named`() {
        val d = data(contacts = listOf(contact("p1", "江棠"), contact("p2", "老王")), nickname = "阿测")
        val merge = WechatReplyAssembler.mergeStory(
            d,
            listOf(
                taggedFloor(
                    "f1",
                    "<moments>\n<post author=\"江棠\" time=\"21:00\">到家了</post>\n" +
                        "<like post=\"1\" by=\"老王\"/>\n<like post=\"1\" by=\"阿测\"/>\n</moments>",
                ),
            ),
        )
        assertEquals(1, merge.data.moments.single().likes.size)
        assertEquals(1, merge.unroutedMoments)
        assertEquals(
            listOf(WechatMomentsOps.SkippedLine(WechatMomentsOps.SkippedLine.Kind.LIKE, "阿测", "1")),
            merge.skippedMoments,
        )
    }

    @Test fun `editing only the time tag keeps the picture the floor had`() {
        val d = data(contacts = listOf(contact("p1", "江棠")), chats = listOf(singleChat("c1", "p1")))
        val body = block("江棠", "私聊", pictureLine, "[21:06] [文本]江棠: 到了")
        val first = WechatReplyAssembler.mergeStory(d, listOf(taggedFloor("f1", body)))
        assertEquals(1, first.media.size)
        val generated = first.data.withPictures(WX_MEDIA_DONE) { "user/generated/$it.webp" }
        val oldPicture = generated.chat("c1")!!.messages.first()

        // The same floor with its time tag moved: a re-read, but the picture line is the same.
        val second = WechatReplyAssembler.mergeStory(
            generated, listOf(taggedFloor("f1", body, time = "2026-12-04 22:30:00")),
        )
        assertTrue(second.changed)
        assertEquals(at(2026, 12, 4, 22, 30), second.data.nowMillis)
        assertEquals(emptyList<Pair<String, String>>(), second.media)
        val messages = second.data.chat("c1")!!.messages
        assertEquals(2, messages.size)
        // Re-read: a new message carrying the finished picture, not a pending one.
        assertTrue(messages.none { it.id == oldPicture.id })
        assertEquals(WX_MEDIA_DONE, messages[0].mediaStatus)
        assertEquals(oldPicture.mediaPath, messages[0].mediaPath)
        assertEquals("webp", messages[0].mediaFormat)
        // The line keeps its own stamp, read on the floor's (new) day.
        assertEquals(at(2026, 12, 4, 21, 5), messages[0].createdAtMillis)
    }

    @Test fun `a picture whose prompt changed is generated again`() {
        val d = data(contacts = listOf(contact("p1", "江棠")), chats = listOf(singleChat("c1", "p1")))
        val body = block("江棠", "私聊", pictureLine)
        val first = WechatReplyAssembler.mergeStory(d, listOf(taggedFloor("f1", body)))
        val generated = first.data.withPictures(WX_MEDIA_DONE) { "user/generated/$it.webp" }
        // The prompt change rides in with a moved time tag: only a time change re-reads a floor.
        val second = WechatReplyAssembler.mergeStory(
            generated, listOf(taggedFloor("f1", body.replace("a cat", "a dog"), time = "2026-12-04 22:30:00")),
        )
        assertEquals(1, second.media.size)
        assertEquals(WX_MEDIA_PENDING, second.data.chat("c1")!!.messages.single().mediaStatus)
    }

    @Test fun `a picture that had not finished is not taken back`() {
        val d = data(contacts = listOf(contact("p1", "江棠")), chats = listOf(singleChat("c1", "p1")))
        val first = WechatReplyAssembler.mergeStory(d, listOf(taggedFloor("f1", block("江棠", "私聊", pictureLine))))
        val unfinished = first.data.withPictures(WX_MEDIA_GENERATING) { "" }
        val second = WechatReplyAssembler.mergeStory(
            unfinished, listOf(taggedFloor("f1", block("江棠", "私聊", pictureLine), time = "2026-12-04 22:30:00")),
        )
        assertEquals(1, second.media.size)
        assertEquals(WX_MEDIA_PENDING, second.data.chat("c1")!!.messages.single().mediaStatus)
    }

    @Test fun `two equal picture lines keep their two pictures`() {
        val d = data(contacts = listOf(contact("p1", "江棠")), chats = listOf(singleChat("c1", "p1")))
        val body = block("江棠", "私聊", pictureLine, "[21:06] [图片]江棠: [image]a cat[/image]")
        val first = WechatReplyAssembler.mergeStory(d, listOf(taggedFloor("f1", body)))
        assertEquals(2, first.media.size)
        val generated = first.data.withPictures(WX_MEDIA_DONE) { "user/generated/$it.webp" }
        val second = WechatReplyAssembler.mergeStory(
            generated, listOf(taggedFloor("f1", body, time = "2026-12-04 22:30:00")),
        )
        assertEquals(emptyList<Pair<String, String>>(), second.media)
        assertEquals(
            listOf("user/generated/0.webp", "user/generated/1.webp"),
            second.data.chat("c1")!!.messages.map { it.mediaPath },
        )
    }

    @Test fun `a re-read post takes back its pictures and keeps this batch's interactions`() {
        val d = data(contacts = listOf(contact("p1", "江棠"), contact("p2", "老王")))
        val body = "<moments>\n<post author=\"江棠\" time=\"21:00\" images=\"a cat|a dog\">到家了</post>\n" +
            "<like post=\"1\" by=\"老王\"/>\n</moments>"
        val first = WechatReplyAssembler.mergeStory(d, listOf(taggedFloor("f1", body)))
        assertEquals(1, first.data.moments.size)
        assertEquals(2, first.momentMedia.size)
        val oldPost = first.data.moments.single()
        val generated = first.data.copy(
            moments = first.data.moments.map { post ->
                post.copy(images = post.images.mapIndexed { index, image ->
                    image.copy(status = WX_MEDIA_DONE, path = "user/generated/m$index.webp")
                })
            },
        )

        val second = WechatReplyAssembler.mergeStory(
            generated, listOf(taggedFloor("f1", body, time = "2026-12-04 22:30:00")),
        )
        assertTrue(second.changed)
        assertEquals(emptyList<Pair<String, String>>(), second.momentMedia)
        val post = second.data.moments.single()
        assertTrue(post.id != oldPost.id)
        assertEquals(listOf(WX_MEDIA_DONE, WX_MEDIA_DONE), post.images.map { it.status })
        assertEquals(listOf("user/generated/m0.webp", "user/generated/m1.webp"), post.images.map { it.path })
        // The like of the same batch survives the pictures being put back.
        assertEquals(listOf("p2"), post.likes)

        // A changed prompt (two slots, one of them new) with a moved tag generates both again.
        val third = WechatReplyAssembler.mergeStory(
            second.data, listOf(taggedFloor("f1", body.replace("a dog", "a bird"), time = "2026-12-04 23:30:00")),
        )
        assertEquals(2, third.momentMedia.size)
        assertEquals(listOf(WX_MEDIA_PENDING, WX_MEDIA_PENDING), third.data.moments.single().images.map { it.status })
    }

    @Test fun `blocks that match no window are counted as unrouted`() {
        val d = data(contacts = listOf(contact("p1", "江棠")))
        val merge = WechatReplyAssembler.mergeStory(
            d, listOf(taggedFloor("f1", block("陌生人", "私聊", "[21:05] 嗨"))),
        )
        assertTrue(merge.changed)
        assertEquals(1, merge.unrouted)
        assertTrue(merge.addedPerChat.isEmpty())
        // The floor was read (nothing to re-read next time) even though nothing was filed.
        assertEquals(1, merge.data.storyImports.size)
    }

    @Test fun `the clock follows the story even backwards`() {
        // A phone that has chatted ahead of the story (or was set by hand).
        val d = data(
            contacts = listOf(contact("p1", "江棠")),
            nowMillis = at(2027, 1, 1, 0, 0),
        ).copy(storyTimeMillis = at(2027, 1, 1, 0, 0), clockMigrated = true)
        val merge = WechatReplyAssembler.mergeStory(
            d, listOf(taggedFloor("f1", block("江棠", "私聊", "嗨"))),
        )
        // The story regenerated to an earlier time: the clock moves back with it.
        assertEquals(at(2026, 12, 4, 21, 10), merge.data.nowMillis)
        assertEquals(at(2026, 12, 4, 21, 10), merge.data.storyTimeMillis)
    }

    @Test fun `the phone keeps its own time while the story stands still`() {
        val body = block("江棠", "私聊", "嗨")
        val floor = taggedFloor("f1", body)
        val first = WechatReplyAssembler.mergeStory(data(contacts = listOf(contact("p1", "江棠"))), listOf(floor))
        // The user chats in the window for a while: the phone's clock moves past the story.
        val advanced = first.data.copy(nowMillis = at(2026, 12, 4, 22, 0))
        val second = WechatReplyAssembler.mergeStory(advanced, listOf(floor))
        assertEquals(false, second.changed)
        // Story time did not move, so the phone keeps the time it reached on its own.
        assertEquals(at(2026, 12, 4, 22, 0), second.data.nowMillis)
        assertEquals(at(2026, 12, 4, 21, 10), second.data.storyTimeMillis)
    }

    @Test fun `the first sync retires a real-clock seed even without a story time`() {
        // An old phone whose clock was seeded with the real time (2026-12), story undated.
        val d = data(contacts = listOf(contact("p1", "江棠")), nowMillis = at(2026, 12, 6, 0, 34))
        val merge = WechatReplyAssembler.mergeStory(d, listOf(floor("f1", "没有时间标签的一层")))
        assertTrue(merge.changed)
        // Not synced, not silently kept: the bogus clock goes, the phone enters S0.
        assertEquals(0L, merge.data.nowMillis)
        assertEquals(true, merge.data.clockMigrated)
    }

    @Test fun `a floor with neither a tag nor a complete block time is skipped until the tag is edited in`() {
        val d = data(contacts = listOf(contact("p1", "江棠")), chats = listOf(singleChat("c1", "p1")))
        // A block without `date`: its line's time of day alone dates nothing.
        val undated = "<wechat chatType=\"私聊\" chatName=\"江棠\">\n[21:05] 你好\n</wechat>"
        val untagged = WechatReplyAssembler.mergeStory(d, listOf(floor("f1", undated)))
        assertTrue(untagged.data.chat("c1")!!.messages.isEmpty())
        assertTrue(untagged.data.storyImports.isEmpty())
        assertTrue(untagged.data.nowMillis == 0L)

        // The user edits the tag in (same floor id, new text): now the floor is read.
        val tagged = WechatReplyAssembler.mergeStory(
            untagged.data, listOf(floor("f1", undated + "\n<CurrentDateTime>2026-12-04 21:10:00</CurrentDateTime>")),
        )
        assertTrue(tagged.changed)
        assertEquals(1, tagged.data.chat("c1")!!.messages.size)
        assertEquals(1, tagged.data.storyImports.size)
    }

    // ----------------------------------------------------------------------
    // mergeStory: a floor's time is the newest of its tag and its blocks
    // ----------------------------------------------------------------------

    @Test fun `a floor without a tag is dated by the last complete time its blocks carry`() {
        val d = data(contacts = listOf(contact("p1", "江棠")), chats = listOf(singleChat("c1", "p1")))
        // block() writes date="2026-12-04": date + the lines' times of day are complete.
        val merge = WechatReplyAssembler.mergeStory(
            d, listOf(floor("f1", block("江棠", "私聊", "[21:05] 早的", "[21:40] 晚的", "没戳的一句"))),
        )
        assertTrue(merge.changed)
        // The content is imported, the clock takes the last time of day, the unstamped line
        // takes it too — where the old rule skipped the floor whole.
        assertEquals(3, merge.data.chat("c1")!!.messages.size)
        assertEquals(at(2026, 12, 4, 21, 40), merge.data.chat("c1")!!.messages[2].createdAtMillis)
        assertEquals(at(2026, 12, 4, 21, 40), merge.data.nowMillis)
        assertEquals(at(2026, 12, 4, 21, 40), merge.data.storyTimeMillis)
        val scan = WechatReplyAssembler.scanStoryTime(mergeStoryFloors(block("江棠", "私聊", "[21:05] 早的", "[21:40] 晚的")))
        assertEquals(false, scan.latestFloorHasTag)
        assertEquals(true, scan.latestFloorInferred)
        assertEquals(setOf("f1"), scan.inferred)
        assertTrue(scan.untagged.isEmpty())
    }

    @Test fun `the floor time is the newest of its tag and its blocks`() {
        val d = data(contacts = listOf(contact("p1", "江棠")), chats = listOf(singleChat("c1", "p1")))
        // The tag says 21:10, the floor's own last message says 21:40: the message wins.
        val late = taggedFloor("f1", block("江棠", "私聊", "[21:05] 早的", "[21:40] 晚于标签的"), time = "2026-12-04 21:10:00")
        val merge = WechatReplyAssembler.mergeStory(d, listOf(late))
        assertEquals(at(2026, 12, 4, 21, 40), merge.data.nowMillis)
        // Read as today's 21:40 (the old rule read a stamp past the tag as yesterday's).
        assertEquals(listOf(at(2026, 12, 4, 21, 5), at(2026, 12, 4, 21, 40)), merge.data.chat("c1")!!.messages.map { it.createdAtMillis })
        val scan = WechatReplyAssembler.scanStoryTime(mergeStoryFloors(late.content))
        assertEquals(true, scan.latestFloorHasTag)
        assertEquals(false, scan.latestFloorInferred)
        assertTrue(scan.inferred.isEmpty())

        // A tag later than every block time is the floor's time, as before.
        val early = taggedFloor("f1", block("江棠", "私聊", "[21:05] 早的"), time = "2026-12-04 21:10:00")
        assertEquals(at(2026, 12, 4, 21, 10), WechatReplyAssembler.mergeStory(d, listOf(early)).data.nowMillis)
    }

    @Test fun `latestBlockTime reads what the blocks can date and nothing else`() {
        // Wechat: a line's own month-day (year from the block) counts like the block's date;
        // a block without date dates nothing.
        assertEquals(
            at(2026, 12, 5, 0, 10),
            WechatReplyParser.latestBlockTime(block("江棠", "私聊", "[21:05] 早的", "[12-05 00:10] 带日期的")),
        )
        assertNull(WechatReplyParser.latestBlockTime("<wechat chatType=\"私聊\" chatName=\"江棠\">\n[21:05] 你好\n</wechat>"))
        // Moments: a full time counts on its own; a time of day needs the floor's wechat date.
        assertEquals(
            at(2026, 12, 4, 22, 15),
            WechatReplyParser.latestBlockTime("<moments><post author=\"江棠\" time=\"2026-12-04 22:15\">到了</post></moments>"),
        )
        assertNull(WechatReplyParser.latestBlockTime("<moments><post author=\"江棠\" time=\"22:15\">到了</post></moments>"))
        assertEquals(
            at(2026, 12, 4, 22, 15),
            WechatReplyParser.latestBlockTime(
                block("江棠", "私聊", "[21:05] 你好") +
                    "<moments><post author=\"江棠\" time=\"22:15\">到了</post>" +
                    "<comment post=\"1\" by=\"江棠\" time=\"21:50\">自己评</comment></moments>",
            ),
        )
        // Nothing dated at all.
        assertNull(WechatReplyParser.latestBlockTime("普通正文，没有任何块。"))
    }

    private fun mergeStoryFloors(vararg contents: String): List<ChatMessage> =
        contents.mapIndexed { index, content -> floor("f${index + 1}", content) }

    @Test fun `imported messages take the floor's own time not the window's`() {
        val d = data(contacts = listOf(contact("p1", "江棠")))
        // The window already ran ahead of this floor (later messages in it).
        val later = WxMessage(id = "old", senderId = "p1", createdAtMillis = at(2026, 12, 4, 23, 0))
        val window = singleChat("c1", "p1", listOf(later))
        val d2 = d.copy(chats = listOf(window)).copy(nowMillis = at(2026, 12, 4, 23, 0), storyTimeMillis = at(2026, 12, 4, 23, 0)).copy(clockMigrated = true)
        val floor = taggedFloor(
            "f1",
            block("江棠", "私聊", "[21:05] 有戳", "没戳的一句", "[23:30] 晚于楼层的一句"),
            time = "2026-12-04 22:00:00",
        )
        val merge = WechatReplyAssembler.mergeStory(d2, listOf(floor))
        val out = merge.data.chat("c1")!!.messages.filterNot { it.id == "old" }
        assertEquals(3, out.size)
        // The stamp resolves against the floor's day, not the window's.
        assertEquals(at(2026, 12, 4, 21, 5), out[0].createdAtMillis)
        // The floor's own last line (23:30) is later than its tag (22:00): the floor's time
        // is 23:30, so the unstamped line takes 23:30 and the late line keeps its stamp.
        assertEquals(at(2026, 12, 4, 23, 30), merge.data.nowMillis)
        assertEquals(at(2026, 12, 4, 23, 30), out[1].createdAtMillis)
        assertEquals(at(2026, 12, 4, 23, 30), out[2].createdAtMillis)
    }

    @Test fun `scanStoryTime reads the newest dated AI floor and skips the rest`() {
        val messages = listOf(
            floor("u1", "用户的话 <CurrentDateTime>2026-12-04 23:00:00</CurrentDateTime>", MessageRole.User),
            floor("f1", "<CurrentDateTime>2026-12-04 21:00:00</CurrentDateTime>"),
            floor("f2", "没有时间标签的一层"),
            floor("f3", " alternate <current_time>2026-12-04 22:30</current_time> 拼写"),
        )
        val scan = WechatReplyAssembler.scanStoryTime(messages)
        assertEquals(at(2026, 12, 4, 22, 30), scan.latestTag)
        // The newest floor itself has a tag…
        assertEquals(true, scan.latestFloorHasTag)
        assertEquals(setOf("f2"), scan.untagged)
        assertEquals(at(2026, 12, 4, 21, 0), scan.floorTimes["f1"])

        // …the newest floor without one is the S1 case, even with a dated floor behind it.
        val stale = WechatReplyAssembler.scanStoryTime(listOf(floor("f1", "<CurrentDateTime>2026-12-04 21:00</CurrentDateTime>"), floor("f2", "没有时间标签的一层")))
        assertEquals(at(2026, 12, 4, 21, 0), stale.latestTag)
        assertEquals(false, stale.latestFloorHasTag)
        // No AI floors at all counts as dated (nothing is stale), no user tag counts.
        assertEquals(true, WechatReplyAssembler.scanStoryTime(emptyList()).latestFloorHasTag)
        assertNull(WechatReplyAssembler.scanStoryTime(listOf(floor("f2", "没有时间标签的一层"))).latestTag)
        assertNull(
            WechatReplyAssembler.scanStoryTime(
                listOf(floor("u1", "<CurrentDateTime>2026-12-04 23:00</CurrentDateTime>", MessageRole.User)),
            ).latestTag,
        )
    }

    // ----------------------------------------------------------------------
    // Parser additions: time tag / strip / multiple blocks
    // ----------------------------------------------------------------------

    @Test fun `extractCurrentTime accepts the documented spellings`() {
        fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int, sec: Int = 0) =
            java.util.Calendar.getInstance().run {
                clear()
                set(year, month - 1, day, hour, minute, sec)
                timeInMillis
            }
        assertEquals(
            at(2026, 12, 5, 23, 14, 30),
            WechatReplyParser.extractCurrentTime("<CurrentDateTime>2026-12-05 23:14:30</CurrentDateTime>"),
        )
        assertEquals(
            at(2026, 12, 5, 23, 14),
            WechatReplyParser.extractCurrentTime("<current_time>2026/12/05 23:14</current_time>"),
        )
        assertEquals(
            at(2026, 12, 5, 23, 14),
            WechatReplyParser.extractCurrentTime("正文<CURRENTTIME>2026-12-05 23:14</CURRENTTIME>尾随"),
        )
        // The Chinese wordings the prompts once bred: 年月日, with the year…
        assertEquals(
            at(2026, 10, 15, 20, 35),
            WechatReplyParser.extractCurrentTime("<CurrentDateTime>2026年10月15日 20:35</CurrentDateTime>"),
        )
        // …and without one — that reads as the phone's current year.
        val thisYear = java.time.LocalDate.now().year
        assertEquals(
            at(thisYear, 10, 15, 20, 35),
            WechatReplyParser.extractCurrentTime("<CurrentDateTime>10月15日 20:35</CurrentDateTime>"),
        )
        // Absurd years and dates that do not exist are refused, not crashed on.
        assertNull(WechatReplyParser.extractCurrentTime("<CurrentDateTime>1899-01-01 00:00</CurrentDateTime>"))
        assertNull(WechatReplyParser.extractCurrentTime("<CurrentDateTime>2026-13-40 25:61</CurrentDateTime>"))
        assertNull(WechatReplyParser.extractCurrentTime("<CurrentDateTime>1899年1月1日 00:00</CurrentDateTime>"))
        assertNull(WechatReplyParser.extractCurrentTime("没有任何时间标签"))
        // A Chinese-spelled tag is stripped from the story text like the numeric one.
        val chinese = "开头\n\n<CurrentDateTime>10月15日 20:35</CurrentDateTime>\n\n结尾"
        assertEquals("开头\n\n结尾", WechatReplyParser.stripWechat(chinese))
    }

    @Test fun `extractCurrentTime takes the newest valid tag and ignores bad ones`() {
        fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int) =
            java.util.Calendar.getInstance().run {
                clear()
                set(year, month - 1, day, hour, minute, 0)
                timeInMillis
            }
        // Several tags in one reply: the newest wins.
        assertEquals(
            at(2026, 12, 6, 8, 30),
            WechatReplyParser.extractCurrentTime(
                "<CurrentDateTime>2026-12-05 23:20</CurrentDateTime>\n" +
                    "<wechat>…</wechat>\n" +
                    "<CurrentDateTime>2026-12-06 08:30</CurrentDateTime>",
            ),
        )
        // A malformed or absurd tag never shadows a valid one after it.
        assertEquals(
            at(2026, 12, 6, 8, 30),
            WechatReplyParser.extractCurrentTime(
                "<CurrentDateTime>1899-01-01 00:00</CurrentDateTime>\n" +
                    "<CurrentDateTime>2026-12-06 08:30</CurrentDateTime>",
            ),
        )
        // Only invalid tags: still no time at all.
        assertNull(
            WechatReplyParser.extractCurrentTime(
                "<CurrentDateTime>1899-01-01 00:00</CurrentDateTime>\n" +
                    "<CurrentDateTime>2026-13-40 25:61</CurrentDateTime>",
            ),
        )
    }

    @Test fun `stripWechat removes blocks time tags and collapses the gaps`() {
        val text = "开头\n\n<CurrentDateTime>2026-12-05 23:14:30</CurrentDateTime>\n\n" +
            "<wechat chatType=\"私聊\" chatName=\"江棠\">[21:05] 嗨</wechat>\n\n结尾"
        assertEquals("开头\n\n结尾", WechatReplyParser.stripWechat(text))
        // Plain story text passes through untouched.
        assertEquals("叙述一段", WechatReplyParser.stripWechat("叙述一段"))
    }

    @Test fun `extractReplyBlocks reads every block in order`() {
        val reply = "前言\n" +
            block("江棠", "私聊", "[21:00] 一") + "\n中注\n" +
            block("群", "群聊", "[21:01] 二") + "\n后记"
        val blocks = WechatReplyParser.extractReplyBlocks(reply)
        assertEquals(2, blocks.size)
        assertEquals("江棠", blocks[0].chatName)
        assertEquals("群", blocks[1].chatName)
        assertEquals(WX_CHAT_GROUP, blocks[1].chatType)
        assertNotNull(WechatReplyParser.extractReplyBlocks("没有块"))
        assertTrue(WechatReplyParser.extractReplyBlocks("没有块").isEmpty())
    }
    // ----------------------------------------------------------------------
    // The user's own edits
    // ----------------------------------------------------------------------

    @Test fun `a user message cites the message it answers`() {
        val d = data(nickname = "zyy", contacts = listOf(contact("p1", "江棠", remark = "江棠阿姨")))
        val plain = WechatReplyAssembler.userMessage(d, "m1", "在的", 10L)
        assertEquals(WX_MSG_TEXT, plain.type)
        assertEquals(WX_ME, plain.senderId)
        assertEquals("", plain.quoteText)

        val quoted = WxMessage(id = "q1", senderId = "p1", text = "在吗", createdAtMillis = 5L)
        val reply = WechatReplyAssembler.userMessage(d, "m2", "在的怎么了", 10L, quote = quoted)
        assertEquals(WX_MSG_QUOTE, reply.type)
        assertEquals("p1", reply.quoteSenderId)
        // The quoted line names the sender as the window shows them.
        assertEquals("江棠阿姨", reply.quoteSenderName)
        assertEquals("在吗", reply.quoteText)
        assertEquals("在的怎么了", reply.text)

        val mine = WxMessage(id = "q2", senderId = WX_ME, text = "早")
        assertEquals("zyy", WechatReplyAssembler.userMessage(d, "m3", "嗯", 10L, quote = mine).quoteSenderName)
        // A message without text is cited by what the caller passes for it.
        val picture = WxMessage(id = "q3", senderId = "p1", type = WX_MSG_IMAGE)
        assertEquals("[图片]", WechatReplyAssembler.userMessage(d, "m4", "看这个", 10L, quote = picture, quoteText = "[图片]").quoteText)
    }

    @Test fun `editing changes what a message says and nothing else`() {
        val d = data(
            contacts = listOf(contact("p1", "江棠")),
            chats = listOf(singleChat("c1", "p1", listOf(WxMessage(id = "m1", senderId = WX_ME, text = "旧话", createdAtMillis = 7L)))),
        )
        val message = WechatReplyAssembler.editedMessage(d, "c1", "m1", "新话").chat("c1")!!.messages.single()
        assertEquals("新话", message.text)
        assertEquals(7L, message.createdAtMillis)
        // Another window is not touched.
        assertEquals(d, WechatReplyAssembler.editedMessage(d, "elsewhere", "m1", "新话"))
    }

    @Test fun `deleting drops the message and its trace in the story import`() {
        val d = data(
            contacts = listOf(contact("p1", "江棠")),
            chats = listOf(singleChat("c1", "p1", listOf(
                WxMessage(id = "m1", senderId = "p1", text = "留", fromAi = true),
                WxMessage(id = "m2", senderId = "p1", text = "删", fromAi = true),
            ))),
            storyImports = listOf(WxStoryImport("f1", 1L, listOf("m1", "m2"))),
        )
        val out = WechatReplyAssembler.deletedMessage(d, "c1", "m2")
        assertEquals(listOf("留"), out.chat("c1")!!.messages.map { it.text })
        assertEquals(listOf("m1"), out.storyImports.single().messageIds)
        // A floor that did not change does not bring the deleted message back.
        val floor = taggedFloor("f1", block("江棠", "私聊", "[21:05] 留", "[21:06] 删"))
        val read = out
            .copy(storyImports = listOf(WxStoryImport("f1", at(2026, 12, 4, 21, 10), listOf("m1"))))
            .copy(nowMillis = at(2026, 12, 4, 21, 10), storyTimeMillis = at(2026, 12, 4, 21, 10), clockMigrated = true)
        assertEquals(false, WechatReplyAssembler.mergeStory(read, listOf(floor)).changed)
    }

    // ----------------------------------------------------------------------
    // 内心描写
    // ----------------------------------------------------------------------

    @Test fun `the inner thought rides the text segment of its line`() {
        val d = data(contacts = listOf(contact("p1", "林雨")))
        val lines = WechatReplyParser.parseBlock(
            WechatReplyParser.extractReplyBlock(
                block(
                    "林雨", "私聊",
                    "[21:05] [文本]林雨: 看这张[img_Declare]一只猫[/img_Declare][image]a cat[/image][内心]其实怕你不喜欢猫",
                    "[21:06] [文本]林雨: 晚点聊[内心]舍不得下线",
                ),
            ),
        )
        val out = WechatReplyAssembler.messagesFromLines(singleChat("c1", "p1"), d, lines, clock = at(2026, 12, 4, 21, 10))
        assertEquals(listOf(WX_MSG_TEXT, WX_MSG_IMAGE, WX_MSG_TEXT), out.map { it.type })
        // 内心落在这行仅有的文本段（图前的「看这张」）上；图片消息自己不带内心。
        assertEquals("其实怕你不喜欢猫", out[0].inner)
        assertEquals("", out[1].inner)
        assertEquals("舍不得下线", out[2].inner)
    }

    @Test fun `edited message rewrites clears or keeps the inner thought`() {
        val d = data(contacts = listOf(contact("p1", "林雨")), chats = listOf(
            singleChat("c1", "p1", listOf(
                WxMessage(id = "m1", senderId = "p1", text = "没事", inner = "其实很在意", createdAtMillis = 1L),
            )),
        ))
        val rewritten = WechatReplyAssembler.editedMessage(d, "c1", "m1", "好的", inner = "更在意了")
        assertEquals("更在意了", rewritten.chat("c1")!!.messages[0].inner)
        // 传空串是清空；不传则不动。
        val cleared = WechatReplyAssembler.editedMessage(d, "c1", "m1", "好的", inner = "")
        assertEquals("", cleared.chat("c1")!!.messages[0].inner)
        val kept = WechatReplyAssembler.editedMessage(d, "c1", "m1", "好的")
        assertEquals("其实很在意", kept.chat("c1")!!.messages[0].inner)
        assertEquals("好的", kept.chat("c1")!!.messages[0].text)
    }
}
