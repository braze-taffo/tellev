package app.tellev.core.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 打招呼闭环（M5）的纯逻辑：行解析、加好友裁决、被拒冷却、敲门资格、转正建档。
 * 时间一律走测试给的固定毫秒（共享时钟口径，不读系统时间）。
 */
class WechatGreetingOpsTest {

    private val now = 1_763_600_000_000L
    private val person = WxNearbyPerson(
        id = "n1",
        name = "林夏",
        source = "generated",
        placeId = "p1",
        profile = WxNearbyProfile(
            identity = "猫咖啡的店员", appearance = "短发", personality = "外冷内热",
            speechStyle = "话少", relations = "和老板熟", bio = "喜欢晚班的安静",
        ),
        mood = WxMoodState(mood = "平静", reason = "刚补完货"),
        statusText = "在擦吧台",
        recentNotes = listOf("进了一批新豆子"),
    )

    private fun dataWith(
        people: List<WxNearbyPerson> = listOf(person),
        chats: List<WxGreetingChat> = emptyList(),
        contacts: List<WxContact> = emptyList(),
        nowMillis: Long = now,
    ): WechatData = WechatData(
        userInfo = WxUserInfo(nickname = "江棠"),
        nearbyPeople = people,
        greetingChats = chats,
        contacts = contacts,
        nowMillis = nowMillis,
    )

    // ----------------------------------------------------------------------
    // 行解析（文本 / 语音 / 图片）
    // ----------------------------------------------------------------------

    @Test fun `greeting reply parses text voice and image lines`() {
        val reply = """
            [19:20] [文本]林夏: 在吗？刚看你也在附近
            [19:21] [语音]林夏: 嗯，刚补完货
            [19:22] [图片]林夏: [img_Declare]新到的豆子[/img_Declare][image]coffee beans on the counter[/image]
        """.trimIndent()
        val messages = WechatGreetingOps.parseGreetingReply(reply, person.id, now)
        assertEquals(3, messages.size)
        assertTrue(messages.all { it.senderId == person.id && it.fromAi })

        val text = messages[0]
        assertEquals(WX_MSG_TEXT, text.type)
        assertEquals("在吗？刚看你也在附近", text.text)
        assertEquals(0, text.durationSec)

        val voice = messages[1]
        assertEquals(WX_MSG_VOICE, voice.type)
        assertEquals("嗯，刚补完货", voice.text)
        assertEquals(WechatReplyAssembler.voiceDurationSec("嗯，刚补完货"), voice.durationSec)

        val image = messages[2]
        assertEquals(WX_MSG_IMAGE, image.type)
        assertEquals(WechatReplyParser.mediaTag(WX_MSG_IMAGE, "coffee beans on the counter"), image.text)
        assertEquals("新到的豆子", image.declare)
    }

    @Test fun `structural lines never become bubbles`() {
        val reply = """
            [10:00] [文本]林夏: 好
            [好友申请]同意：聊得来
            [印象]诚恳、有点冒昧
            [结束]
            [敲门]林夏: 你好
        """.trimIndent()
        val messages = WechatGreetingOps.parseGreetingReply(reply, person.id, now)
        assertEquals(1, messages.size)
        assertEquals("好", messages[0].text)
        assertEquals(listOf("诚恳", "有点冒昧"), WechatGreetingOps.parseImpressions(reply))
        assertTrue(WechatGreetingOps.hasEndSignal(reply))
    }

    @Test fun `reply times stay monotonic against the phone clock`() {
        val reply = """
            [08:00] [文本]林夏: 早
            [07:30] [文本]林夏: （笔误）
        """.trimIndent()
        val messages = WechatGreetingOps.parseGreetingReply(reply, person.id, now)
        assertEquals(2, messages.size)
        assertTrue(messages[1].createdAtMillis >= messages[0].createdAtMillis)
    }

    @Test fun `unusable message kinds are dropped whole`() {
        val reply = """
            [12:00] [红包]林夏: 66.66元|交个朋友
            [12:01] [定位]林夏: 猫咖啡|滨江路 1 号
            [12:02] [文本]林夏: 那没事了
        """.trimIndent()
        val messages = WechatGreetingOps.parseGreetingReply(reply, person.id, now)
        assertEquals(1, messages.size)
        assertEquals("那没事了", messages[0].text)
    }

    @Test fun `greeting message stores ids and senders`() {
        val mine = WechatGreetingOps.greetingMessage(person.id, senderIsMe = true, text = "你好", nowMillis = now)
        val theirs = WechatGreetingOps.greetingMessage(person.id, senderIsMe = false, text = "你好", nowMillis = now)
        assertTrue(mine.id.startsWith("g-"))
        assertEquals(WX_ME, mine.senderId)
        assertEquals(person.id, theirs.senderId)
        assertEquals(now, mine.createdAtMillis)
        val voice = WechatGreetingOps.greetingMessage(person.id, true, "嗯", WX_MSG_VOICE, now)
        assertEquals(WX_MSG_VOICE, voice.type)
        assertEquals(1, voice.durationSec)
        val image = WechatGreetingOps.greetingMessage(person.id, true, "a cat", WX_MSG_IMAGE, now)
        assertEquals(WechatReplyParser.mediaTag(WX_MSG_IMAGE, "a cat"), image.text)
    }

    // ----------------------------------------------------------------------
    // 加好友裁决
    // ----------------------------------------------------------------------

    @Test fun `verdict lines parse into agree polite reject and reject`() {
        assertEquals(
            WechatGreetingOps.FriendVerdict.Agree("聊得来"),
            WechatGreetingOps.parseFriendVerdict("[好友申请]同意：聊得来"),
        )
        assertEquals(
            WechatGreetingOps.FriendVerdict.Agree("好的"),
            WechatGreetingOps.parseFriendVerdict("【好友申请】答应：好的"),
        )
        assertEquals(
            WechatGreetingOps.FriendVerdict.PoliteReject("再聊聊吧"),
            WechatGreetingOps.parseFriendVerdict("[好友申请]婉拒：再聊聊吧"),
        )
        assertEquals(
            WechatGreetingOps.FriendVerdict.Reject("不认识你"),
            WechatGreetingOps.parseFriendVerdict("[好友申请]拒绝：不认识你"),
        )
        assertEquals(
            WechatGreetingOps.FriendVerdict.Reject(""),
            WechatGreetingOps.parseFriendVerdict("[好友申请]不同意"),
        )
    }

    @Test fun `verdict without the structural line returns null`() {
        assertNull(WechatGreetingOps.parseFriendVerdict("好的，我们加个好友吧。"))
        assertNull(WechatGreetingOps.parseFriendVerdict(""))
        assertNull(WechatGreetingOps.parseFriendVerdict("[印象]一般"))
    }

    @Test fun `verdict retry falls back to polite reject after the second miss`() = kotlinx.coroutines.runBlocking {
        // 第一次请求就解析出同意：只请求一次。
        var calls = 0
        val agreed = WechatGreetingOps.friendVerdictWithRetry { attempt ->
            calls = attempt
            WechatGreetingOps.VerdictAttempt("[好友申请]同意：聊得来")
        }
        assertEquals(1, calls)
        assertEquals(WechatGreetingOps.FriendVerdict.Agree("聊得来"), agreed.verdict)
        // 第一次坏、第二次好：重试一次后成功。
        val answers = listOf("模型写了一堆前言，没有裁决行", "[好友申请]婉拒：再熟悉一下")
        var second = 0
        val retried = WechatGreetingOps.friendVerdictWithRetry { attempt ->
            second = attempt
            WechatGreetingOps.VerdictAttempt(answers[attempt - 1])
        }
        assertEquals(2, second)
        assertEquals(WechatGreetingOps.FriendVerdict.PoliteReject("再熟悉一下"), retried.verdict)
        // 两次都坏：按婉拒兜底（纪要 §16），调用方据此报错提示。
        val both = WechatGreetingOps.friendVerdictWithRetry { WechatGreetingOps.VerdictAttempt("还是解析不出") }
        assertNull(both.verdict)
        assertEquals(2, both.attempts)
        // 请求本身失败（无文本）：不解析、按婉拒兜底。
        val failed = WechatGreetingOps.friendVerdictWithRetry { WechatGreetingOps.VerdictAttempt(null, error = "网络错误") }
        assertNull(failed.verdict)
        assertEquals("网络错误", failed.lastError)
    }

    @Test fun `cooling period gates friend requests`() {
        val segment = "20261222#afternoon"
        assertTrue(WechatGreetingOps.canRequestAgain(person, segment))
        val cooled = person.copy(rejectedCount = 1, rejectedSegment = segment)
        assertFalse(WechatGreetingOps.canRequestAgain(cooled, segment))
        assertTrue(WechatGreetingOps.canRequestAgain(cooled, "20261222#evening"))
        val exhausted = person.copy(rejectedCount = WechatGreetingOps.MAX_REJECTS, rejectedSegment = "20261222#morning")
        assertFalse(WechatGreetingOps.canRequestAgain(exhausted, segment))
    }

    // ----------------------------------------------------------------------
    // 敲门资格
    // ----------------------------------------------------------------------

    @Test fun `knock eligibility follows mood rejects and per segment cap`() {
        val segment = "20261222#evening"
        assertTrue(WechatGreetingOps.knockEligible(person, segment))
        assertFalse(WechatGreetingOps.knockEligible(person.copy(mood = WxMoodState(mood = "戒备")), segment))
        assertFalse(WechatGreetingOps.knockEligible(person.copy(mood = WxMoodState(mood = "烦躁")), segment))
        assertFalse(WechatGreetingOps.knockEligible(person.copy(rejectedCount = WechatGreetingOps.MAX_REJECTS), segment))
        assertFalse(WechatGreetingOps.knockEligible(person.copy(promotedContactId = "林夏"), segment))
        // 本段敲过（greetedMe 且会话停留在该段）不再敲。
        val chat = WxGreetingChat(personId = person.id, lastActiveSegment = segment)
        assertFalse(WechatGreetingOps.knockEligible(person.copy(greetedMe = true), segment, chat))
        assertTrue(WechatGreetingOps.knockEligible(person.copy(greetedMe = true), segment, chat.copy(lastActiveSegment = "20261222#morning")))
        // 本段名额用完（每段最多 1 人）整段不再敲。
        assertFalse(WechatGreetingOps.knockEligible(person, segment, knocksThisSegment = 1))
        assertTrue(WechatGreetingOps.knockEligible(person, segment, knocksThisSegment = 0, maxPerSegment = 2))
    }

    @Test fun `knock candidates prefer better mood and stay local`() {
        val segment = "20261222#evening"
        val calm = person.copy(id = "n1", mood = WxMoodState(mood = "平静"))
        val joyful = person.copy(id = "n2", name = "阿澈", mood = WxMoodState(mood = "愉悦"))
        val fog = person.copy(id = "n3", name = "雾中人", region = "青云宗", mood = WxMoodState(mood = "愉悦"))
        val promoted = person.copy(id = "n4", name = "已转正", mood = WxMoodState(mood = "愉悦"), promotedContactId = "已转正")
        val candidates = WechatGreetingOps.knockCandidates(
            dataWith(people = listOf(calm, joyful, fog, promoted)),
            segment,
        )
        assertEquals(listOf("n2"), candidates.map { it.id })
    }

    @Test fun `applyKnockEvents respects the per segment cap and existing knocks`() {
        val p1 = person.copy(id = "n1", name = "林夏")
        val p2 = person.copy(id = "n2", name = "阿澈")
        val data = dataWith(people = listOf(p1, p2))
        val events = listOf(
            WechatNearbyKnock.KnockEvent("n1", "你好", "林夏"),
            WechatNearbyKnock.KnockEvent("n2", "在吗", "阿澈"),
        )
        val seg = "20261222#evening"
        // 默认上限 1：只落第一个。
        val capOne = WechatGreetingOps.applyKnockEvents(data, events, seg, now)
        assertEquals(listOf("n1"), capOne.greetingChats.map { it.personId })
        // 设成 2：两人都落。
        val capTwo = WechatGreetingOps.applyKnockEvents(data, events, seg, now, maxPerSegment = 2)
        assertEquals(setOf("n1", "n2"), capTwo.greetingChats.map { it.personId }.toSet())
        // 设成 0：一个都不落。
        assertEquals(data, WechatGreetingOps.applyKnockEvents(data, events, seg, now, maxPerSegment = 0))
        // 本段已经敲过 1 人：上限 2 时只剩 1 个名额，已敲过的人不再占名额。
        val already = data.copy(
            nearbyPeople = data.nearbyPeople.map { if (it.id == "n1") it.copy(greetedMe = true) else it },
            greetingChats = listOf(WxGreetingChat(personId = "n1", lastActiveSegment = seg)),
        )
        val more = WechatGreetingOps.applyKnockEvents(already, events, seg, now, maxPerSegment = 2)
        assertEquals(listOf("n1", "n2"), more.greetingChats.map { it.personId }.sorted())
        // 本段已敲过的 n1 不再被追加新的敲门消息；n2 占剩余名额落了一条。
        assertTrue(more.greetingChats.first { it.personId == "n1" }.messages.isEmpty())
        assertEquals(1, more.greetingChats.first { it.personId == "n2" }.messages.size)
        // 设置值钳位。
        assertEquals(0, WechatGreetingOps.clampKnocksPerSegment(-2))
        assertEquals(3, WechatGreetingOps.clampKnocksPerSegment(9))
        assertEquals(2, WechatGreetingOps.clampKnocksPerSegment(2))
    }

    @Test fun `knock events land in greeting chats and count the badge`() {
        val segment = "20261222#evening"
        val applied = WechatGreetingOps.applyKnockEvents(
            dataWith(),
            listOf(WechatNearbyKnock.KnockEvent(person.id, "你的猫是不是又溜出来了", person.name)),
            segment,
            now,
        )
        val chat = applied.greetingChats.single()
        assertEquals(person.id, chat.personId)
        assertEquals(segment, chat.lastActiveSegment)
        assertEquals("你的猫是不是又溜出来了", chat.messages.single().text)
        assertEquals(person.id, chat.messages.single().senderId)
        assertTrue(applied.nearbyPeople.single().greetedMe)
        assertTrue(applied.nearbyPeople.single().interacted)
        assertEquals(1, applied.nearbyUnread)
        // 匹配不到人（worldbook 人物变动等）整条丢弃。
        val untouched = WechatGreetingOps.applyKnockEvents(
            dataWith(),
            listOf(WechatNearbyKnock.KnockEvent("ghost", "你好", "路人")),
            segment,
            now,
        )
        assertTrue(untouched.greetingChats.isEmpty())
        assertEquals(0, untouched.nearbyUnread)
    }

    // ----------------------------------------------------------------------
    // 转正（加好友同意）
    // ----------------------------------------------------------------------

    @Test fun `promotion builds the contact and moves the chat`() {
        val promoted = dataWith(
            chats = listOf(
                WxGreetingChat(
                    personId = person.id,
                    messages = listOf(
                        WechatGreetingOps.greetingMessage(person.id, false, "你的猫真乖", nowMillis = now),
                        WechatGreetingOps.greetingMessage(person.id, true, "谢谢", nowMillis = now),
                    ),
                    lastActiveSegment = "20261222#afternoon",
                ),
            ),
        )
        val after = WechatGreetingOps.promoteToContact(promoted, person.id, now)

        val contact = after.contacts.single()
        assertEquals("林夏", contact.id)
        assertEquals("林夏", contact.nickname)
        assertEquals("ai", contact.source)
        assertEquals("nearby-generated", contact.nearbySource)
        assertTrue(contact.persona.contains("猫咖啡的店员"))
        assertEquals("和老板熟", contact.relation)
        assertEquals("p1", contact.placeId)

        val chat = after.chats.single()
        assertEquals(WX_CHAT_SINGLE, chat.type)
        assertEquals("林夏", chat.id)
        assertEquals("林夏", chat.contactId)
        assertEquals(2, chat.messages.size)
        // 对方的行带上发送人名，「我」的照旧。
        assertEquals("林夏", chat.messages[0].senderName)
        assertEquals(WX_ME, chat.messages[1].senderId)
        assertEquals("", chat.messages[1].senderName)

        // 打招呼会话清掉、person 保留并记转正指针。
        assertTrue(after.greetingChats.isEmpty())
        val personAfter = after.nearbyPeople.single()
        assertEquals("林夏", personAfter.promotedContactId)
        assertTrue(personAfter.interacted)
        assertTrue(personAfter.persisted)
    }

    @Test fun `promotion of a duplicate name gets a fresh suffixed id`() {
        val existing = WxContact(id = "林夏", nickname = "林夏", source = "ai")
        val after = WechatGreetingOps.promoteToContact(dataWith(contacts = listOf(existing)), person.id, now)
        val added = after.contacts.last()
        assertEquals("林夏-2", added.id)
        assertEquals("林夏-2", after.nearbyPeople.single().promotedContactId)
        assertEquals("林夏-2", after.chats.single().contactId)
    }

    @Test fun `promotion is idempotent and worldbook refs travel along`() {
        val bookPerson = person.copy(
            source = "worldbook",
            worldBookRef = WxWorldBookRef(bookId = "b1", entryId = "e1"),
            profile = WxNearbyProfile(),
            avatarPath = "user/avatars/av.png",
            avatarPrompt = "short hair",
        )
        val once = WechatGreetingOps.promoteToContact(dataWith(people = listOf(bookPerson)), bookPerson.id, now)
        val contact = once.contacts.single()
        assertEquals(WxWorldBookRef("b1", "e1"), contact.worldBookRef)
        assertEquals("nearby-worldbook", contact.nearbySource)
        assertEquals("user/avatars/av.png", contact.avatarPath)
        assertEquals("short hair", contact.avatarPrompt)
        assertTrue(contact.persona.contains("世界书条目"))
        val twice = WechatGreetingOps.promoteToContact(once, bookPerson.id, now)
        assertEquals(once, twice)
    }

    // ----------------------------------------------------------------------
    // 一轮落库
    // ----------------------------------------------------------------------

    @Test fun `greeting turn appends messages impressions and end flag`() {
        val reply = """
            [21:00] [文本]林夏: 那下次聊
            [印象]聊得来、有点急
            [结束]
        """.trimIndent()
        val turn = WechatGreetingOps.parseGreetingTurn(reply, person.id, now)
        val after = WechatGreetingOps.applyGreetingTurn(
            dataWith(chats = listOf(WxGreetingChat(personId = person.id))),
            person.id,
            turn,
            "20261222#evening",
        )
        val chat = after.greetingChats.single()
        assertEquals(1, chat.messages.size)
        assertTrue(chat.ended)
        assertEquals("20261222#evening", chat.lastActiveSegment)
        val personAfter = after.nearbyPeople.single()
        assertTrue(personAfter.greetedByMe)
        assertTrue(personAfter.interacted)
        assertEquals(listOf("聊得来", "有点急"), personAfter.impressions)
        // 老印象保留、新印象并入去重。
        val merged = WechatGreetingOps.applyGreetingTurn(
            after, person.id,
            WechatGreetingOps.parseGreetingTurn("[22:00] [文本]林夏: 嗯\n[印象]有点急、礼貌", person.id, now),
            "20261222#evening",
        )
        assertEquals(listOf("聊得来", "有点急", "礼貌"), merged.nearbyPeople.single().impressions)
    }

    @Test fun `reject lands the reason and the cooling marker`() {
        val segment = "20261222#evening"
        val after = WechatGreetingOps.withFriendReject(dataWith(), person.id, segment)
        val personAfter = after.nearbyPeople.single()
        assertEquals(1, personAfter.rejectedCount)
        assertEquals(segment, personAfter.rejectedSegment)
        assertEquals(1, personAfter.friendRequestCount)
        assertTrue(personAfter.interacted)
        // 理由落进打招呼会话（对方的行）。
        val withReason = WechatGreetingOps.withRejectMessage(after, person.id, "刚下班有点累", now)
        assertEquals("刚下班有点累", withReason.greetingChats.single().messages.single().text)
        // 空理由不落消息。
        assertEquals(0, WechatGreetingOps.withRejectMessage(after, person.id, "", now).greetingChats.size)
    }

    @Test fun `user message appends or opens the chat`() {
        val message = WechatGreetingOps.greetingMessage(person.id, true, "你好", nowMillis = now)
        val opened = WechatGreetingOps.withUserGreetingMessage(dataWith(), person.id, message, "20261222#afternoon")
        assertEquals(1, opened.greetingChats.size)
        assertTrue(opened.nearbyPeople.single().greetedByMe)
        val again = WechatGreetingOps.withUserGreetingMessage(opened, person.id, message, "20261222#afternoon")
        assertEquals(2, again.greetingChats.single().messages.size)
        // 已结束的会话兜底不收。
        val ended = again.copy(greetingChats = again.greetingChats.map { it.copy(ended = true) })
        assertEquals(2, WechatGreetingOps.withUserGreetingMessage(ended, person.id, message, "20261222#afternoon").greetingChats.single().messages.size)
    }

    // ----------------------------------------------------------------------
    // 提示词
    // ----------------------------------------------------------------------

    @Test fun `greeting prompt carries slot text stranger frame profile and protocol`() {
        val prompt = WechatGreetingOps.buildGreetingPrompt(
            settingsSingleText = "你是{{user}}的手机私聊窗口，对方是{{chatName}}。",
            person = person,
            profileText = WechatGreetingOps.profileText(person),
            placeName = "猫咖啡",
            data = dataWith(),
            nowMillis = now,
            chat = WxGreetingChat(personId = person.id, messages = listOf(
                WechatGreetingOps.greetingMessage(person.id, true, "你好", nowMillis = now),
            )),
        )
        assertTrue(prompt.contains("你是江棠的手机私聊窗口"))
        assertTrue(prompt.contains("陌生人"))
        assertTrue(prompt.contains("猫咖啡的店员"))
        assertTrue(prompt.contains("平静"))
        assertTrue(prompt.contains("在擦吧台"))
        assertTrue(prompt.contains("猫咖啡"))
        assertTrue(prompt.contains("[HH:mm] [文本|语音|图片]林夏: 内容"))
        assertTrue(prompt.contains("[印象]"))
        assertTrue(prompt.contains("[结束]"))
        // 历史行的协议与输出一致。
        assertTrue(prompt.contains("[文本]江棠: 你好"))
    }

    @Test fun `friend request prompt carries verdict protocol and impressions`() {
        val prompt = WechatGreetingOps.buildFriendRequestPrompt(
            person = person.copy(impressions = listOf("诚恳")),
            profileText = WechatGreetingOps.profileText(person),
            verifyText = "我是刚才聊猫的那位",
            placeName = "猫咖啡",
            data = dataWith(),
            nowMillis = now,
            chat = WxGreetingChat(personId = person.id),
        )
        assertTrue(prompt.contains("我是刚才聊猫的那位"))
        assertTrue(prompt.contains("[好友申请]同意"))
        assertTrue(prompt.contains("[好友申请]婉拒"))
        assertTrue(prompt.contains("[好友申请]拒绝"))
        assertTrue(prompt.contains("诚恳"))
        assertTrue(prompt.contains("心情差时同意的概率明显更低"))
    }

    @Test fun `opener prompt and parsing give three plain lines`() {
        val prompt = WechatGreetingOps.buildOpenerPrompt(person, WechatGreetingOps.profileText(person), "猫咖啡", dataWith(), now)
        assertTrue(prompt.contains("林夏"))
        assertTrue(prompt.contains("3 条不同风格"))
        val parsed = WechatGreetingOps.parseOpeners(
            """
            前言
            1. 你家的猫是不是又溜出来了
            - 「老板今天也在吗？」
            * 晚班的咖啡好香，是你冲的吗
        """.trimIndent(),
        )
        assertEquals(3, parsed.size)
        assertEquals("你家的猫是不是又溜出来了", parsed[0])
        assertEquals("老板今天也在吗？", parsed[1])
    }

    @Test fun `profile text flattens the structured profile`() {
        val text = WechatGreetingOps.profileText(person)
        assertTrue(text.contains("身份：猫咖啡的店员"))
        assertTrue(text.contains("说话方式：话少"))
        assertEquals("", WechatGreetingOps.profileText(person.copy(profile = WxNearbyProfile())))
    }
}
