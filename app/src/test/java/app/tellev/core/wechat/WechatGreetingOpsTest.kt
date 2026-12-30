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
        placeName = "猫咖啡",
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
        chats = chats.map(::nearbyChat),
        contacts = contacts,
        nowMillis = nowMillis,
    )

    /** 空临时会话（解析一轮回复用：时间戳从这里起算）。 */
    private fun chat() = WxChat(
        id = person.id,
        type = WX_CHAT_SINGLE,
        contactId = person.id,
        nearbyPersonId = person.id,
    )

    private fun parse(reply: String, mediaTier: String? = null): List<WxMessage> =
        WechatGreetingOps.parseGreetingReply(reply, chat(), dataWith(), person.id, now, mediaTier)

    /** 打招呼视图 → 临时会话行（阶段 1 后的真实存储形态：chats + nearbyMeta）。 */
    private fun nearbyChat(chat: WxGreetingChat) = WxChat(
        id = chat.personId,
        type = WX_CHAT_SINGLE,
        contactId = chat.personId,
        nearbyPersonId = chat.personId,
        nearbyMeta = WxNearbyChatMeta(
            ended = chat.ended,
            lastActiveSegment = chat.lastActiveSegment,
            knockReason = chat.knockReason,
            knockSeen = chat.knockSeen,
            pendingFriendRequest = chat.pendingFriendRequest,
            friendRequestSettled = chat.friendRequestSettled,
            readMessageCount = chat.readMessageCount,
        ),
        messages = chat.messages,
    )

    // ----------------------------------------------------------------------
    // 行解析（文本 / 语音 / 图片）
    // ----------------------------------------------------------------------

    @Test fun `person projection carries the original avatar for large preview`() {
        val withAvatar = person.copy(
            avatarPath = "user/avatars/av-n1.png",
            avatarOriginalPath = "user/avatars/avai-n1.png",
        )
        val contact = WechatGreetingOps.personAsContact(withAvatar)
        assertEquals("user/avatars/av-n1.png", contact.avatarPath)
        assertEquals("user/avatars/avai-n1.png", contact.avatarOriginalPath)
    }

    @Test fun `greeting reply parses text voice and image lines`() {
        val reply = """
            [19:20] [文本]林夏: 在吗？刚看你也在附近
            [19:21] [语音]林夏: 嗯，刚补完货
            [19:22] [图片]林夏: [img_Declare]新到的豆子[/img_Declare][image]coffee beans on the counter[/image]
        """.trimIndent()
        val messages = parse(reply)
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
        val messages = parse(reply)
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
        val messages = parse(reply)
        assertEquals(2, messages.size)
        assertTrue(messages[1].createdAtMillis >= messages[0].createdAtMillis)
    }

    @Test fun `json shell turn unwraps into messages verdict and impressions`() {
        // 模型把整轮打包成对象（2026-12-25 实测）：正文进气泡，裁决与印象各归各位。
        val shell = """
            {"reply": "[21:31] [文本]林夏: 动作还挺快的嘛，这就加过来了？",
             "decision": "[好友申请]同意：聊得来。",
             "impression": "[印象]嘴硬心软"}
        """.trimIndent()
        val turn = WechatGreetingOps.parseGreetingTurn(shell, chat(), dataWith(), person.id, now)
        assertEquals(1, turn.messages.size)
        assertEquals("动作还挺快的嘛，这就加过来了？", turn.messages[0].text)
        assertEquals(listOf("嘴硬心软"), turn.impressions)
        assertTrue(turn.verdict is WechatGreetingOps.FriendVerdict.Agree)
    }

    @Test fun `json shell with response key unwraps into a single message`() {
        // 2026-12-30 实报：模型输出 {"response", "decision", "impression"}，聊天里变成
        // `{` / 正文 / `}` 三条气泡。正文键 response 也要认。
        val shell = """
            {
              "response": "[16:13] [文本]林夏: 动作还挺快的嘛。",
              "decision": "[好友申请]同意：聊得来。",
              "impression": "[印象]爽快学生"
            }
        """.trimIndent()
        val turn = WechatGreetingOps.parseGreetingTurn(shell, chat(), dataWith(), person.id, now)
        assertEquals(1, turn.messages.size)
        assertEquals("动作还挺快的嘛。", turn.messages[0].text)
        assertEquals(listOf("爽快学生"), turn.impressions)
        assertTrue(turn.verdict is WechatGreetingOps.FriendVerdict.Agree)
    }

    @Test fun `strict marker strip keeps prose that merely mentions the marker`() {
        // 私聊路径：只有括号包着的标记行才剥，「我看到你的好友申请了」是正文。
        val reply = """
            [21:31] [文本]林夏: 我看到你的好友申请了
            [好友申请]同意：聊得来
            [印象]嘴硬心软
        """.trimIndent()
        assertEquals("[21:31] [文本]林夏: 我看到你的好友申请了", WechatGreetingOps.stripStructuralMarkerLines(reply))
    }

    @Test fun `red packet location and action lines parse like a formal chat`() {
        // 2026-12-25 对齐：临时会话与私聊同一套白名单——红包 / 定位落消息，动作行单独交给调用方。
        val reply = """
            [12:00] [红包]林夏: 66.66元|交个朋友
            [12:01] [定位]林夏: 猫咖啡|滨江路 1 号
            [12:02] [文本]林夏: 那没事了
            [领取红包]5.20
            [视频来电]
        """.trimIndent()
        val turn = WechatGreetingOps.parseGreetingTurn(reply, chat(), dataWith(), person.id, now)
        assertEquals(listOf(WX_MSG_REDPACKET, WX_MSG_LOCATION, WX_MSG_TEXT), turn.messages.map { it.type })
        assertEquals(2, turn.actionLines.size)
        assertEquals(listOf(WX_ACTION_CLAIMED, WX_ACTION_VIDEO_CALL), turn.actionLines.map { it.action })
    }

    @Test fun `location blocks never leak into bubbles`() {
        val reply = """
            [12:00] [文本]林夏: 我在店里呢
            <location>
            林夏=猫咖啡
            </location>
        """.trimIndent()
        val messages = parse(reply)
        assertEquals(1, messages.size)
        assertEquals("我在店里呢", messages[0].text)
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

    @Test fun `friend ask line parses and never becomes a bubble`() {
        val reply = """
            [21:00] [文本]林夏: 今天聊得开心
            [加好友]想继续聊
        """.trimIndent()
        val turn = WechatGreetingOps.parseGreetingTurn(reply, chat(), dataWith(), person.id, now)
        assertEquals(1, turn.messages.size)
        assertTrue(turn.friendRequest)
        assertEquals("想继续聊", turn.friendRequestReason)
        // 没有理由也算提了；普通句子里提到「加好友」不被当成结构行。
        assertEquals("", WechatGreetingOps.parseFriendAsk("[加好友]"))
        assertNull(WechatGreetingOps.parseFriendAsk("[文本]林夏: 我们能加好友吗"))
        assertEquals(1, parse("[文本]林夏: 我们能加好友吗").size)
    }

    @Test fun `greeting user turn demands the wechat block and time tag`() {
        val turn = WechatGreetingOps.greetingUserTurn("你好", "我", "林夏")
        assertTrue(turn.contains("<CurrentDateTime>"))
        assertTrue(turn.contains("<wechat"))
        assertTrue(turn.contains("</wechat>"))
        assertTrue(turn.contains("[HH:mm]"))
    }

    @Test fun `greeting prompt carries topic cards when enabled`() {
        val prompt = WechatGreetingOps.buildGreetingPrompt(
            settingsSingleText = "槽位文本",
            settingsNearbyText = "",
            person = person,
            profileText = WechatGreetingOps.profileText(person),
            placeName = "猫咖啡",
            data = dataWith(),
            nowMillis = now,
            topicCards = true,
        )
        assertTrue(prompt.contains("<topics>"))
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

    @Test fun `friend request prompt tells the verdict history after rejects`() {
        // 没被拒过：提示词里没有申请历史段。
        val first = WechatGreetingOps.buildFriendRequestPrompt(
            person = person, profileText = "", verifyText = "在吗", placeName = "",
            data = dataWith(), nowMillis = now,
        ).joined()
        assertFalse(first.contains("申请历史"))
        // 被拒过：这次申请明确带出被拒次数，AI 自己权衡松不松口。
        val rejected = WechatGreetingOps.buildFriendRequestPrompt(
            person = person.copy(rejectedCount = 2), profileText = "", verifyText = "再给我一次机会",
            placeName = "", data = dataWith(), nowMillis = now,
        ).joined()
        assertTrue(rejected.contains("已向你申请过 2 次好友"))
        assertTrue(rejected.contains("都被你拒绝了"))
    }

    // ----------------------------------------------------------------------
    // 敲门资格
    // ----------------------------------------------------------------------

    @Test fun `knock eligibility follows rejects and ended sessions`() {
        val segment = "20261222#evening"
        assertTrue(WechatGreetingOps.knockEligible(person, segment))
        // V2 §8.2：心情不再挡资格（戒备 −5 / 烦躁 −3 在打分表里自己沉底，低于 3 分不敲）。
        assertTrue(WechatGreetingOps.knockEligible(person.copy(mood = WxMoodState(mood = "戒备")), segment))
        assertTrue(WechatGreetingOps.knockEligible(person.copy(mood = WxMoodState(mood = "烦躁")), segment))
        assertFalse(WechatGreetingOps.knockEligible(person.copy(rejectedCount = WechatGreetingOps.MAX_REJECTS), segment))
        assertFalse(WechatGreetingOps.knockEligible(person.copy(promotedContactId = "林夏"), segment))
        // ended 的会话不再敲门。
        assertFalse(WechatGreetingOps.knockEligible(person, segment, WxGreetingChat(personId = person.id, ended = true)))
        // 本段敲过（greetedMe 且会话停留在该段）不再敲。
        val chat = WxGreetingChat(personId = person.id, lastActiveSegment = segment)
        assertFalse(WechatGreetingOps.knockEligible(person.copy(greetedMe = true), segment, chat))
        assertTrue(WechatGreetingOps.knockEligible(person.copy(greetedMe = true), segment, chat.copy(lastActiveSegment = "20261222#morning")))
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

    @Test fun `applyKnockEvents lands all events and skips the same segment again`() {
        val p1 = person.copy(id = "n1", name = "林夏")
        val p2 = person.copy(id = "n2", name = "阿澈")
        val data = dataWith(people = listOf(p1, p2))
        val events = listOf(
            WechatNearbyKnock.KnockEvent("n1", "你好", "林夏"),
            WechatNearbyKnock.KnockEvent("n2", "在吗", "阿澈"),
        )
        val seg = "20261222#evening"
        // 「至少 N 人」下不限人数：同一批事件全部落。
        val landed = WechatGreetingOps.applyKnockEvents(data, events, seg, now)
        assertEquals(setOf("n1", "n2"), NearbyChatStore.views(landed).map { it.personId }.toSet())
        // 本段已经敲过的 n1 不重复追加；n2 照常落。
        val already = NearbyChatStore.replace(
            data.copy(nearbyPeople = data.nearbyPeople.map { if (it.id == "n1") it.copy(greetedMe = true) else it }),
            listOf(WxGreetingChat(personId = "n1", lastActiveSegment = seg)),
        )
        val more = WechatGreetingOps.applyKnockEvents(already, events, seg, now)
        assertEquals(listOf("n1", "n2"), NearbyChatStore.views(more).map { it.personId }.sorted())
        assertTrue(NearbyChatStore.view(more, "n1")!!.messages.isEmpty())
        assertEquals(1, NearbyChatStore.view(more, "n2")!!.messages.size)
        // 设置值钳位。
        assertEquals(0, WechatGreetingOps.clampKnocksPerSegment(-2))
        assertEquals(3, WechatGreetingOps.clampKnocksPerSegment(9))
        assertEquals(2, WechatGreetingOps.clampKnocksPerSegment(2))
    }

    @Test fun `ensure minimum knocks backfills from profiles`() {
        val seg = "20261222#evening"
        val second = person.copy(
            id = "n2",
            name = "阿澈",
            profile = person.profile.copy(catchphrase = "哥"),
        )
        val data = dataWith(people = listOf(person, second))
        val ensured = WechatGreetingOps.ensureMinimumKnocks(data, seg, 2, now)
        assertEquals(2, NearbyChatStore.views(ensured).size)
        assertTrue(NearbyChatStore.views(ensured).all { it.messages.single().text.isNotBlank() })
        assertTrue(NearbyChatStore.view(ensured, "n2")!!.messages.single().text.startsWith("哥，"))
        // 本地兜底要标出来（2026-12-25），不冒充 AI 文案；AI 敲门的事件 fallback=false 落 false。
        assertTrue(NearbyChatStore.views(ensured).all { it.knockFallback })
        // 已经够数：原样返回。
        assertEquals(ensured, WechatGreetingOps.ensureMinimumKnocks(ensured, seg, 2, now))
        // 0 = 不保证。
        assertEquals(data, WechatGreetingOps.ensureMinimumKnocks(data, seg, 0, now))
    }

    @Test fun `knock events land in greeting chats and count the badge`() {
        val segment = "20261222#evening"
        val applied = WechatGreetingOps.applyKnockEvents(
            dataWith(),
            listOf(WechatNearbyKnock.KnockEvent(person.id, "你的猫是不是又溜出来了", person.name)),
            segment,
            now,
        )
        val chat = NearbyChatStore.views(applied).single()
        assertEquals(person.id, chat.personId)
        assertEquals(segment, chat.lastActiveSegment)
        assertEquals("你的猫是不是又溜出来了", chat.messages.single().text)
        assertEquals(person.id, chat.messages.single().senderId)
        assertTrue(applied.nearbyPeople.single().greetedMe)
        assertTrue(applied.nearbyPeople.single().interacted)
        // 匹配不到人（worldbook 人物变动等）整条丢弃。
        val untouched = WechatGreetingOps.applyKnockEvents(
            dataWith(),
            listOf(WechatNearbyKnock.KnockEvent("ghost", "你好", "路人")),
            segment,
            now,
        )
        assertTrue(NearbyChatStore.views(untouched).isEmpty())
    }

    @Test fun `knocks never land on promoted people`() {
        // 2026-12-27 修复「头像跳、发消息进去是空的」：AI 按名字写的敲门宽松匹配到已转正的
        // 人时，整条丢弃——打招呼临时会话里的未读对转正者不可见，正式私聊才是唯一入口。
        val promoted = person.copy(id = "n1", name = "林夏", promotedContactId = "林夏")
        val seg = "20261222#evening"
        val landed = WechatGreetingOps.applyKnockEvents(
            dataWith(people = listOf(promoted)),
            listOf(WechatNearbyKnock.KnockEvent("n1", "你好", "林夏")),
            seg,
            now,
        )
        assertTrue(NearbyChatStore.views(landed).isEmpty())
        assertFalse(landed.nearbyPeople.single().greetedMe)
        // 名字解析侧同样不让转正者接：与陌生人重名/包含时优先对到陌生人。
        val stranger = person.copy(id = "n2", name = "林夏儿")
        val resolved = WechatNearbyKnock.parseKnockEvents(
            """{"knocks":[{"name":"林夏","text":"在吗"}]}""",
            dataWith(people = listOf(promoted, stranger)),
        )
        assertEquals(listOf("n2"), resolved.map { it.personId })
        // 只有转正者可对：整条丢弃（不解析出 personId）。
        val onlyPromoted = WechatNearbyKnock.parseKnockEvents(
            """{"knocks":[{"name":"林夏","text":"在吗"}]}""",
            dataWith(people = listOf(promoted)),
        )
        assertTrue(onlyPromoted.isEmpty())
    }

    @Test fun `knock banner counts unread knocks and clears after being read`() {
        val theirs = WechatGreetingOps.greetingMessage(person.id, senderIsMe = false, "在吗", nowMillis = now)
        val unread = dataWith(
            chats = listOf(
                WxGreetingChat(personId = person.id, messages = listOf(theirs), knockSeen = false),
            ),
        )
        assertEquals(1, WechatGreetingOps.unreadKnockCount(unread))
        // 点过顶栏 / 打开会话 = 已读 → 顶栏与头像红点一起消失。
        val dismissed = WechatGreetingOps.dismissKnockBanner(unread)
        assertEquals(0, WechatGreetingOps.unreadKnockCount(dismissed))
        assertTrue(NearbyChatStore.views(dismissed).single().knockSeen)
        // 已读会话里的后续聊天不再算未读（只有新的敲门事件会重新置 false）。
        // 已删除的人留下的敲门记录不计数。
        val orphan = unread.copy(nearbyPeople = emptyList())
        assertEquals(0, WechatGreetingOps.unreadKnockCount(orphan))
    }

    @Test fun `banner only counts people the user never replied to`() {
        val theirs = WechatGreetingOps.greetingMessage(person.id, senderIsMe = false, "在吗", nowMillis = now)
        val mine = WechatGreetingOps.greetingMessage(person.id, senderIsMe = true, "在", nowMillis = now)
        // 回过的人再敲门：横幅不计数（对方再发来的是「新回复」，不再算新招呼）。
        val replied = dataWith(
            chats = listOf(
                WxGreetingChat(personId = person.id, messages = listOf(mine, theirs), knockSeen = false, readMessageCount = 1),
            ),
        )
        assertTrue(WechatGreetingOps.hasRepliedGreeting(replied, person))
        assertEquals(0, WechatGreetingOps.unreadKnockCount(replied))
        // 没回过的人：照常计数。
        val fresh = dataWith(
            chats = listOf(
                WxGreetingChat(personId = person.id, messages = listOf(theirs), knockSeen = false),
            ),
        )
        assertFalse(WechatGreetingOps.hasRepliedGreeting(fresh, person))
        assertEquals(1, WechatGreetingOps.unreadKnockCount(fresh))
    }

    @Test fun `hasRepliedGreeting reads the formal chat after promotion`() {
        val promoted = person.copy(promotedContactId = "c1")
        val replied = WechatData(
            nearbyPeople = listOf(promoted),
            chats = listOf(
                WxChat(
                    id = "c1",
                    type = WX_CHAT_SINGLE,
                    contactId = "c1",
                    messages = listOf(WxMessage(id = "f1", senderId = WX_ME, text = "嗨", createdAtMillis = now)),
                ),
            ),
            nowMillis = now,
        )
        assertTrue(WechatGreetingOps.hasRepliedGreeting(replied, promoted))
        val notReplied = replied.copy(
            chats = listOf(replied.chats.single().copy(messages = listOf(WxMessage(id = "f2", senderId = "c1", text = "你好")))),
        )
        assertFalse(WechatGreetingOps.hasRepliedGreeting(notReplied, promoted))
        // 普通陌生人：临时会话里没有我的消息就是没回过。
        assertFalse(WechatGreetingOps.hasRepliedGreeting(dataWith(), person))
    }

    @Test fun `unread greeting count follows the read cursor`() {
        val segment = "20261222#evening"
        val theirs = WechatGreetingOps.greetingMessage(person.id, senderIsMe = false, "在吗", nowMillis = now)
        val mine = WechatGreetingOps.greetingMessage(person.id, senderIsMe = true, "在", nowMillis = now)
        // 已读游标在 2：最后一条对方的球还没读 → 1。
        val partial = dataWith(
            chats = listOf(
                WxGreetingChat(
                    personId = person.id,
                    messages = listOf(theirs, mine, theirs.copy(id = "g-2")),
                    knockSeen = true,
                    readMessageCount = 2,
                ),
            ),
        )
        assertEquals(1, WechatGreetingOps.unreadGreetingCount(partial, person.id))
        // 旧档没游标（-1）：视为全部已读，不追溯亮角标。
        val legacy = NearbyChatStore.replace(
            partial,
            NearbyChatStore.views(partial).map { it.copy(readMessageCount = -1) },
        )
        assertEquals(0, WechatGreetingOps.unreadGreetingCount(legacy, person.id))
        // 新敲门：旧消息先定格已读，只有这条敲门计 1 条未读。
        val knocked = WechatGreetingOps.applyKnockEvents(
            dataWith(
                chats = listOf(
                    WxGreetingChat(
                        personId = person.id,
                        messages = listOf(theirs, mine),
                        knockSeen = true,
                        readMessageCount = -1,
                    ),
                ),
            ),
            listOf(WechatNearbyKnock.KnockEvent(person.id, "还没睡呀", person.name)),
            segment,
            now,
        )
        assertEquals(1, WechatGreetingOps.unreadGreetingCount(knocked, person.id))
        // 自己回一句 → 全部已读。
        val replied = WechatGreetingOps.withUserGreetingMessage(
            knocked, person.id, WechatGreetingOps.greetingMessage(person.id, senderIsMe = true, "回你了", nowMillis = now), segment,
        )
        assertEquals(0, WechatGreetingOps.unreadGreetingCount(replied, person.id))
    }

    // ----------------------------------------------------------------------
    // 转正（加好友同意）
    // ----------------------------------------------------------------------

    @Test fun `promotion carries the shade to the contact`() {
        val gray = person.copy(shade = WX_SHADE_GRAY)
        val after = WechatGreetingOps.promoteToContact(dataWith(people = listOf(gray)), gray.id, now)
        assertEquals(WX_SHADE_GRAY, after.contacts.single().shade)
    }

    @Test fun `promotion builds the contact in place and keeps the chat`() {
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
        // 转正保 id：联系人 id 直接用 person.id（§4.4）。
        assertEquals(person.id, contact.id)
        assertEquals("林夏", contact.nickname)
        assertEquals("ai", contact.source)
        assertEquals("nearby-generated", contact.nearbySource)
        assertTrue(contact.persona.contains("猫咖啡的店员"))
        assertEquals("和老板熟", contact.relation)
        assertEquals("猫咖啡", contact.placeName)

        val chat = after.chats.single()
        assertEquals(WX_CHAT_SINGLE, chat.type)
        // 同一条会话原地转正：id / contactId 不变，只清临时标记。
        assertEquals(person.id, chat.id)
        assertEquals(person.id, chat.contactId)
        assertEquals("", chat.nearbyPersonId)
        assertNull(chat.nearbyMeta)
        assertEquals(2, chat.messages.size)
        // 消息不搬、不改写：发送人 id 一直是 person.id，转正后由联系人记录解析名字。
        assertEquals(person.id, chat.messages[0].senderId)
        assertEquals("", chat.messages[0].senderName)
        assertEquals(WX_ME, chat.messages[1].senderId)
        assertEquals("", chat.messages[1].senderName)

        // 临时会话标记清掉、person 保留并记转正指针（指向自己）。
        assertTrue(NearbyChatStore.views(after).isEmpty())
        val personAfter = after.nearbyPeople.single()
        assertEquals(person.id, personAfter.promotedContactId)
        assertTrue(personAfter.interacted)
        assertTrue(personAfter.persisted)
    }

    @Test fun `promotion merges into a same-name contact instead of creating a second one`() {
        // V5 §4.2（2026-12-25 拍板，取代旧的「同名另建一条」）：归一化名字撞上既有联系人
        // → 不新建，档案挂到既有联系人（保留其 id / 备注 / 聊天记录）。
        val existing = WxContact(id = "林夏", nickname = "林夏", source = "ai").copy(remark = "旧备注")
        val after = WechatGreetingOps.promoteToContact(dataWith(contacts = listOf(existing)), person.id, now)
        assertEquals(1, after.contacts.size)
        assertEquals("林夏", after.contacts.single().id)
        assertEquals("旧备注", after.contacts.single().remark)
        assertEquals("林夏", after.nearbyPeople.single().promotedContactId)
        // 没有会话的转正不凭空建窗口。
        assertTrue(after.chats.isEmpty())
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
        val turn = WechatGreetingOps.parseGreetingTurn(reply, chat(), dataWith(), person.id, now)
        val after = WechatGreetingOps.applyGreetingTurn(
            dataWith(chats = listOf(WxGreetingChat(personId = person.id))),
            person.id,
            turn,
            "20261222#evening",
        )
        val chat = NearbyChatStore.views(after).single()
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
            WechatGreetingOps.parseGreetingTurn("[22:00] [文本]林夏: 嗯\n[印象]有点急、礼貌", chat(), dataWith(), person.id, now),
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
        assertEquals("刚下班有点累", NearbyChatStore.views(withReason).single().messages.single().text)
        // 空理由不落消息。
        assertEquals(0, NearbyChatStore.views(WechatGreetingOps.withRejectMessage(after, person.id, "", now)).size)
    }

    @Test fun `user message appends or opens the chat`() {
        val message = WechatGreetingOps.greetingMessage(person.id, true, "你好", nowMillis = now)
        val opened = WechatGreetingOps.withUserGreetingMessage(dataWith(), person.id, message, "20261222#afternoon")
        assertEquals(1, NearbyChatStore.views(opened).size)
        assertTrue(opened.nearbyPeople.single().greetedByMe)
        val again = WechatGreetingOps.withUserGreetingMessage(opened, person.id, message, "20261222#afternoon")
        assertEquals(2, NearbyChatStore.view(again, person.id)!!.messages.size)
        // 已结束的会话兜底不收。
        val ended = NearbyChatStore.replace(again, NearbyChatStore.views(again).map { it.copy(ended = true) })
        assertEquals(
            2,
            NearbyChatStore.view(
                WechatGreetingOps.withUserGreetingMessage(ended, person.id, message, "20261222#afternoon"),
                person.id,
            )!!.messages.size,
        )
    }

    // ----------------------------------------------------------------------
    // 提示词
    // ----------------------------------------------------------------------

    @Test fun `greeting prompt carries slot text stranger frame profile and protocol`() {
        val chatData = dataWith(chats = listOf(WxGreetingChat(personId = person.id, messages = listOf(
            WechatGreetingOps.greetingMessage(person.id, true, "你好", nowMillis = now),
        ))))
        val prompt = WechatGreetingOps.buildGreetingPrompt(
            settingsSingleText = "你是{{user}}的手机私聊窗口，对方是{{chatName}}。",
            settingsNearbyText = "",
            person = person,
            profileText = WechatGreetingOps.profileText(person),
            placeName = "猫咖啡",
            data = chatData,
            nowMillis = now,
            historyText = WechatGreetingOps.nearbyHistoryText(
                chatData, NearbyChatStore.chat(chatData, person.id), person.name, 30, null, 2,
            ),
        )
        assertTrue(prompt.contains("你是江棠的手机私聊窗口"))
        assertTrue(prompt.contains("陌生人"))
        assertTrue(prompt.contains("猫咖啡的店员"))
        assertTrue(prompt.contains("平静"))
        assertTrue(prompt.contains("在擦吧台"))
        assertTrue(prompt.contains("猫咖啡"))
        // 行协议来自槽位内置默认（未传档位 = 文字版）。
        assertTrue(prompt.contains("[HH:mm] [文本|语音]林夏: 内容"))
        assertTrue(prompt.contains("[印象]有礼貌、聊得来"))
        assertTrue(prompt.contains("[加好友]聊得很开心，交个朋友吧"))
        // 隐藏层人称统一对 AI（你 = 陌生人本人）。
        val hiddenPerson = person.copy(profile = person.profile.copy(
            hidden = person.profile.hidden.copy(jobReal = "兼职学生"),
        ))
        val hiddenPrompt = WechatGreetingOps.buildGreetingPrompt(
            settingsSingleText = "",
            settingsNearbyText = "",
            person = hiddenPerson,
            profileText = "",
            placeName = "",
            data = chatData,
            nowMillis = now,
        )
        assertTrue(hiddenPrompt.contains("【你的隐藏档案 · 仅你自己知道】"))
        assertTrue(hiddenPrompt.contains("你按真实动机行事"))
        // 历史行的协议与输出一致。
        assertTrue(prompt.contains("[文本]江棠: 你好"))
    }

    @Test fun `stranger call frame carries the guard line over the slot text`() {
        val frame = WechatGreetingOps.greetingFrameText(
            settingsNearbyText = "",
            person = person,
            profileText = WechatGreetingOps.profileText(person),
            placeName = "猫咖啡",
            data = dataWith(),
            nowMillis = now,
            callScene = true,
        )
        // 场景行是通话措辞，并压住槽位里的文字聊天标记（[结束] / [加好友] / [挂断] 指引）。
        assertTrue(frame.contains("的视频通话"))
        assertTrue(frame.contains("通话中不要输出"))
        assertTrue(frame.contains("单独输出一行 [挂断]"))
        // 槽位全文（含行协议）照进，CALL 规则压轴覆盖；数据块照带。
        assertTrue(frame.contains("【输出要求】"))
        assertTrue(frame.contains("猫咖啡的店员"))
        assertTrue(frame.contains("【此刻心情】"))
    }

    @Test fun `settled friend request gets a suppression line`() {
        val chatData = dataWith(chats = listOf(
            WxGreetingChat(personId = person.id, friendRequestSettled = true),
        ))
        val frame = WechatGreetingOps.greetingFrameText(
            settingsNearbyText = "",
            person = person,
            profileText = "",
            placeName = "",
            data = chatData,
            nowMillis = now,
        )
        assertTrue(frame.contains("你已经提过申请且有了结果"))
        // 没处理过：不带抑制行（教学句常驻在槽位里）。
        val fresh = WechatGreetingOps.greetingFrameText(
            settingsNearbyText = "",
            person = person,
            profileText = "",
            placeName = "",
            data = dataWith(),
            nowMillis = now,
        )
        assertFalse(fresh.contains("你已经提过申请"))
    }

    @Test fun `pending friend request also gets a suppression line`() {
        // 材料 fix 2026-12-27 决策 7：提了还没处理（pending）同样禁止再提 [加好友]。
        val chatData = dataWith(chats = listOf(
            WxGreetingChat(personId = person.id, pendingFriendRequest = true),
        ))
        val frame = WechatGreetingOps.greetingFrameText(
            settingsNearbyText = "",
            person = person,
            profileText = "",
            placeName = "",
            data = chatData,
            nowMillis = now,
        )
        assertTrue(frame.contains("你已经提过申请、对方还没处理，不要再提。"))
        // 转正（已是好友）不误写成「还没处理」。
        val promoted = WechatGreetingOps.greetingFrameText(
            settingsNearbyText = "",
            person = person.copy(promotedContactId = "p1"),
            profileText = "",
            placeName = "",
            data = dataWith(),
            nowMillis = now,
        )
        assertTrue(promoted.contains("你已经提过申请且对方已是你的好友"))
    }

    @Test fun `nearby slot text replaces the built-in frame and carries macros`() {
        val frame = WechatGreetingOps.greetingFrameText(
            settingsNearbyText = "【你的态度】{{chatName}} 对 {{user}} 爱答不理。",
            person = person,
            profileText = "",
            placeName = "",
            data = dataWith(),
            nowMillis = now,
        )
        assertTrue(frame.contains("林夏 对 江棠 爱答不理"))
        assertFalse(frame.contains("【本次会话】这是微信「附近的人」里的陌生人临时会话（{{chatName}}"))
    }

    @Test fun `friend request prompt carries verdict protocol and impressions`() {
        val prompt = WechatGreetingOps.buildFriendRequestPrompt(
            person = person.copy(impressions = listOf("诚恳")),
            profileText = WechatGreetingOps.profileText(person),
            verifyText = "我是刚才聊猫的那位",
            placeName = "猫咖啡",
            data = dataWith(),
            nowMillis = now,
            historyText = "",
        ).joined()
        assertTrue(prompt.contains("我是刚才聊猫的那位"))
        assertTrue(prompt.contains("[好友申请]同意"))
        assertTrue(prompt.contains("[好友申请]婉拒"))
        assertTrue(prompt.contains("[好友申请]拒绝"))
        assertTrue(prompt.contains("诚恳"))
        assertTrue(prompt.contains("心情差时同意的概率明显更低"))
    }

    @Test fun `nearby history renders peer name tags payload and short stamps`() {
        val chats = listOf(
            WxGreetingChat(personId = person.id, messages = listOf(
                WechatGreetingOps.greetingMessage(person.id, true, "在吗", nowMillis = now),
                WechatGreetingOps.greetingMessage(person.id, false, "刚下班", nowMillis = now + 60_000),
                WechatGreetingOps.greetingMessage(person.id, false, "晚班片段", type = WX_MSG_VIDEO, nowMillis = now + 120_000),
            )),
        )
        val data = dataWith(chats = chats)
        val history = WechatGreetingOps.nearbyHistoryText(
            data, NearbyChatStore.chat(data, person.id), person.name, 30, null, 2,
        )
        // 对端名来自调用方（陌生人不在联系人名册）；短时间戳与正式聊天行协议一致。
        assertTrue(history.contains("[文本]江棠: 在吗"))
        assertTrue(history.contains("[文本]林夏: 刚下班"))
        assertTrue(history.contains("[视频]林夏:"))
        assertTrue(Regex("""\[\d{2}:\d{2}] """).containsMatchIn(history))
        assertFalse(history.contains("yyyy-MM-dd"))
        // 没聊过 = 空串，请求里不带记录块。
        assertEquals("", WechatGreetingOps.nearbyHistoryText(data, null, person.name, 30, null, 2))
    }

    @Test fun `nearby history carries red packet claim state and inner voice`() {
        val theirs = WechatGreetingOps.greetingMessage(person.id, false, "恭喜发财", type = WX_MSG_REDPACKET, nowMillis = now)
        val inner = WechatGreetingOps.greetingMessage(person.id, true, "嘴上答应", nowMillis = now).copy(inner = "心里不想去")
        val data = dataWith(chats = listOf(WxGreetingChat(personId = person.id, messages = listOf(theirs, inner))))
        val history = WechatGreetingOps.nearbyHistoryText(
            data, NearbyChatStore.chat(data, person.id), person.name, 30, null, 2,
        )
        // 红包带领取状态（与正式聊天 formatHistory 同源）、文本带 [内心]。
        assertTrue(history.contains("[红包]"))
        assertTrue(history.contains("还没点开"))
        assertTrue(history.contains("嘴上答应[内心]心里不想去"))
    }

    @Test fun `profile text flattens the structured profile`() {
        val text = WechatGreetingOps.profileText(person)
        assertTrue(text.contains("身份：猫咖啡的店员"))
        assertTrue(text.contains("说话方式：话少"))
        assertEquals("", WechatGreetingOps.profileText(person.copy(profile = WxNearbyProfile())))
    }

    @Test fun `profile text includes the relation to me`() {
        val text = WechatGreetingOps.profileText(
            person.copy(profile = person.profile.copy(relationToMe = "zyy 的邻居")),
        )
        assertTrue(text.contains("与我的关系：zyy 的邻居"))
    }

    @Test fun `linked contact reads its details from the nearby archive`() {
        val linked = person.copy(
            promotedContactId = "c1",
            profile = person.profile.copy(relationToMe = "zyy 的邻居", hidden = WxNearbyHidden(secret = "怕黑")),
        )
        val contact = WxContact(id = "c1", nickname = "林夏", relation = "旧关系", persona = "旧人设")
        val data = WechatData(contacts = listOf(contact), nearbyPeople = listOf(linked))
        assertEquals("zyy 的邻居", WechatGreetingOps.contactRelationText(data, contact))
        val persona = WechatGreetingOps.contactPersonaText(data, contact)
        assertTrue(persona.contains("身份：猫咖啡的店员"))
        assertTrue(persona.contains("秘密：怕黑"))
        val resolved = WechatGreetingOps.resolvedContact(data, contact)
        assertEquals("zyy 的邻居", resolved.relation)
        assertEquals(persona, resolved.persona)
        // 没有链接档案的联系人仍用自身字段。
        assertEquals("旧关系", WechatGreetingOps.contactRelationText(WechatData(), contact))
        assertEquals("旧人设", WechatGreetingOps.contactPersonaText(WechatData(), contact))
    }

    @Test fun `ai generated contact reads its own embedded profile`() {
        val contact = WxContact(
            id = "c2",
            nickname = "苏青",
            gender = WX_GENDER_FEMALE,
            relation = "旧关系",
            persona = "旧人设",
            profile = WxNearbyProfile(
                identity = "咖啡店店员",
                relationToMe = "常客与店员",
                bio = "记性好",
                hidden = WxNearbyHidden(secret = "怕黑"),
            ),
        )
        val data = WechatData(contacts = listOf(contact))
        // 关系与人设直接读自带档案。
        assertEquals("常客与店员", WechatGreetingOps.contactRelationText(data, contact))
        val persona = WechatGreetingOps.contactPersonaText(data, contact)
        assertTrue(persona.contains("身份：咖啡店店员"))
        assertTrue(persona.contains("秘密：怕黑"))
        // 联系人渲染不带「仅你知道」标注。
        assertFalse(persona.contains("仅你知道"))
        // resolvedContact 的 relation / persona 被档案渲染替换。
        val resolved = WechatGreetingOps.resolvedContact(data, contact)
        assertEquals("常客与店员", resolved.relation)
        assertEquals(persona, resolved.persona)
    }

    @Test fun `empty profile falls back to legacy fields without unknown gender`() {
        val contact = WxContact(
            id = "c3", nickname = "老周", gender = WX_GENDER_UNKNOWN,
            relation = "旧关系", persona = "旧人设",
        )
        assertEquals("旧关系", WechatGreetingOps.contactRelationText(WechatData(), contact))
        assertEquals("旧人设", WechatGreetingOps.contactPersonaText(WechatData(), contact))
        // unknown 性别不进档案文本。
        assertFalse(WechatGreetingOps.contactPersonaText(WechatData(), contact).contains("unknown"))
        // relation / persona / 档案全空 = 空串，不渲染「性别：unknown」。
        assertEquals("", WechatGreetingOps.contactPersonaText(WechatData(), WxContact(id = "c4", nickname = "空档案")))
    }

    @Test fun `resolved contact returns the contact untouched without a profile`() {
        val contact = WxContact(
            id = "c5", nickname = "路人", gender = WX_GENDER_UNKNOWN,
            relation = "旧关系", persona = "旧人设",
        )
        assertEquals(contact, WechatGreetingOps.resolvedContact(WechatData(), contact))
    }

    @Test fun `contact prompt line slim keeps position fields and drops story fields`() {
        val contact = WxContact(
            id = "c6", nickname = "林夏", gender = WX_GENDER_FEMALE, relation = "常客",
            profile = WxNearbyProfile(
                age = 26, identity = "咖啡店店员", appearance = "短发", figure = "高挑",
                speechStyle = "话少", catchphrase = "嗯", personality = "外冷内热", bio = "喜欢晚班",
                hidden = WxNearbyHidden(
                    jobReal = "驻唱", schedule = "夜猫子", secret = "欠着债",
                    intent = "sales", intentDetail = "推销会员卡",
                ),
            ),
        )
        val full = WechatGreetingOps.contactPromptLine(WechatData(), contact)!!
        val slim = WechatGreetingOps.contactPromptLine(WechatData(), contact, slim = true)!!
        // 全量：正文塑造字段都在。
        listOf("短发", "高挑", "话少", "外冷内热", "欠着债", "喜欢晚班").forEach { assertTrue(it, full.contains(it)) }
        // 瘦身：位置相关字段保留，塑造字段全砍。
        listOf("26岁", "咖啡店店员", "驻唱", "作息：夜猫子", "来意", "推销会员卡", "常客").forEach { assertTrue(it, slim.contains(it)) }
        listOf("短发", "高挑", "话少", "外冷内热", "欠着债", "喜欢晚班").forEach { assertFalse(it, slim.contains(it)) }
    }

    @Test fun `slim profile text for mood refresh keeps mood fields drops appearance and speech`() {
        val rich = person.copy(profile = person.profile.copy(
            signature = "晚班最好", appearance = "短发", figure = "高挑",
            speechStyle = "话少", catchphrase = "嗯", addressing = "你呀", replyRhythm = "秒回", textHabit = "爱省略号",
            hidden = person.profile.hidden.copy(economy = "普通", hobbies = "钓鱼", schedule = "夜猫子"),
        ))
        val text = WechatGreetingOps.profileTextSlim(rich)
        // 名字不在档案文本里（刷新名单行单独拼「* id=…｜名字」）。
        listOf("猫咖啡的店员", "作息：夜猫子", "外冷内热", "和老板熟").forEach { assertTrue(it, text.contains(it)) }
        listOf("晚班最好", "短发", "高挑", "话少", "嗯", "你呀", "秒回", "爱省略号", "普通", "钓鱼").forEach {
            assertFalse(it, text.contains(it))
        }
    }

    // ----------------------------------------------------------------------
    // branchHintEligible（2026-12-29 口径：临时会话不提醒，转正后恢复）
    // ----------------------------------------------------------------------

    @Test fun `branch hint shows for activity group only`() {
        val activity = WxActivity(id = "a1", title = "爬山", groupId = "g1")
        val d = dataWith().copy(activities = listOf(activity))
        assertTrue(WechatGreetingOps.branchHintEligible(d, WxChat(id = "g1", type = WX_CHAT_GROUP)))
        assertFalse(WechatGreetingOps.branchHintEligible(d, WxChat(id = "g2", type = WX_CHAT_GROUP)))
    }

    @Test fun `branch hint hides for temp session and plain contact shows after promotion`() {
        // 临时会话：contactId 指向附近人，contacts 里查不到 → 不提醒。
        val temp = chat()
        assertFalse(WechatGreetingOps.branchHintEligible(dataWith(), temp))
        // 转正：联系人链接附近档案（非 worldbook）→ 提醒。
        val promotedPerson = person.copy(promotedContactId = "c1")
        val promoted = WxContact(id = "c1", nickname = "林夏")
        val promotedData = dataWith(people = listOf(promotedPerson), contacts = listOf(promoted))
        assertTrue(
            WechatGreetingOps.branchHintEligible(
                promotedData,
                WxChat(id = "ch1", type = WX_CHAT_SINGLE, contactId = "c1"),
            ),
        )
        // 世界书来源的联系人 → 不提醒。
        val wbData = dataWith(
            people = listOf(promotedPerson.copy(source = "worldbook")),
            contacts = listOf(promoted),
        )
        assertFalse(
            WechatGreetingOps.branchHintEligible(
                wbData,
                WxChat(id = "ch1", type = WX_CHAT_SINGLE, contactId = "c1"),
            ),
        )
        // 普通联系人（无附近档案）→ 不提醒。
        assertFalse(
            WechatGreetingOps.branchHintEligible(
                dataWith(contacts = listOf(WxContact(id = "c9", nickname = "路人"))),
                WxChat(id = "ch9", type = WX_CHAT_SINGLE, contactId = "c9"),
            ),
        )
    }
}
