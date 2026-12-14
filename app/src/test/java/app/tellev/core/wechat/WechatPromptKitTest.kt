package app.tellev.core.wechat

import org.junit.Assert.assertEquals
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.Persona
import app.tellev.core.model.MessageRole
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WechatPromptKitTest {

    private fun contact(id: String, nickname: String) = WxContact(
        id = id, nickname = nickname, remark = "", gender = WX_GENDER_UNKNOWN,
        relation = "", persona = "", avatarPath = "", characterId = "",
    )

    private fun data(
        nickname: String = "阿测",
        description: String = "",
        contacts: List<WxContact> = emptyList(),
    ) = WechatData(
        userInfo = WxUserInfo(nickname = nickname, description = description),
        contacts = contacts,
    )

    private fun singleChat(contactId: String, messages: List<WxMessage> = emptyList()) = WxChat(
        id = "c1", type = WX_CHAT_SINGLE, contactId = contactId, messages = messages,
    )

    @Test fun `macros expand and unknown names become empty`() {
        val out = WechatPromptKit.expandMacros("{{user}} 与 {{chatName}} 于 {{unknown}}", mapOf("user" to "阿测", "chatName" to "林雨"))
        assertEquals("阿测 与 林雨 于 ", out)
    }

    @Test fun `chat system prompt carries sections and persona`() {
        val contact = contact("p1", "林雨").copy(relation = "同学", gender = WX_GENDER_FEMALE, persona = "文静")
        val settings = using(WechatPromptSlot.JAILBREAK, "破限内容 {{user}}")
        val prompt = WechatPromptKit.buildChatSystemPrompt(
            settings = settings,
            data = data(contacts = listOf(contact)),
            chat = singleChat("p1"),
            worldText = "世界书条目",
            storyContext = "第10楼剧情",
            characterContext = "角色卡描述",
            nowMillis = 1_760_000_000_000L,
        )
        assertTrue(prompt.contains("破限内容 阿测"))
        assertTrue(prompt.contains("【基本信息】"))
        assertTrue(prompt.contains("用户昵称：阿测"))
        assertTrue(prompt.contains("【世界设定】\n世界书条目"))
        assertTrue(prompt.contains("【最近剧情】\n第10楼剧情"))
        assertTrue(prompt.contains("【剧情背景】\n角色卡描述"))
        assertTrue(prompt.contains("【你扮演的对象】"))
        assertTrue(prompt.contains("林雨"))
        assertFalse(prompt.contains("群成员名单："))
    }

    @Test fun `group prompt lists members`() {
        val chat = WxChat(
            id = "g1", type = WX_CHAT_GROUP, groupName = "测试群",
            memberIds = listOf("p1", "p2"),
        )
        val prompt = WechatPromptKit.buildChatSystemPrompt(
            settings = WechatSettings(),
            data = data(contacts = listOf(contact("p1", "林雨"), contact("p2", "陈阳"))),
            chat = chat,
            worldText = "", storyContext = "", characterContext = "",
            nowMillis = 1L,
        )
        assertTrue(prompt.contains("群成员名单：林雨、陈阳"))
        assertTrue(prompt.contains("[消息类型]发送人: 消息内容"))
    }

    @Test fun `blank jailbreak falls back to built-in immersion preamble`() {
        val prompt = WechatPromptKit.buildChatSystemPrompt(
            settings = WechatSettings(),
            data = data(),
            chat = singleChat("p1"),
            worldText = "", storyContext = "", characterContext = "",
            nowMillis = 1L,
        )
        // The default carries {{user}} which expands here, so assert a stable prefix.
        assertTrue(prompt.contains("【微信沉浸模式 · 前置设定】"))
        assertTrue(prompt.contains("彻底放下 AI 助手身份"))
    }

    @Test fun `single and group windows each use their own slot's text`() {
        val both = using(
            WechatPromptSlot.GROUP, "群聊专属规则",
            using(WechatPromptSlot.SINGLE, "单聊专属规则"),
        )
        val single = singleChat("p1")
        val group = WxChat(id = "g", type = WX_CHAT_GROUP, groupName = "群", memberIds = listOf("p1"))

        val singlePrompt = WechatPromptKit.buildChatSystemPrompt(
            settings = both, data = data(), chat = single,
            worldText = "", storyContext = "", characterContext = "", nowMillis = 1L,
        )
        val groupPrompt = WechatPromptKit.buildChatSystemPrompt(
            settings = both, data = data(), chat = group,
            worldText = "", storyContext = "", characterContext = "", nowMillis = 1L,
        )
        assertTrue(singlePrompt.contains("单聊专属规则"))
        assertTrue(groupPrompt.contains("群聊专属规则"))
        assertFalse(singlePrompt.contains("群聊专属规则"))
        assertFalse(groupPrompt.contains("单聊专属规则"))
        // A slot on a preset sends that alone, never the built-in text beside it.
        assertFalse(singlePrompt.contains(WechatPromptKit.initialSingleChatPrompt(WX_TIER_VIDEO)))
    }

    /** [base] with one preset for [slot] and the slot picked on it. */
    private fun using(slot: WechatPromptSlot, text: String, base: WechatSettings = WechatSettings()) = base.copy(
        promptPresets = base.promptPresets + (slot.id to listOf(WechatPromptPreset("id", "我的版本", text))),
        promptSelection = base.promptSelection + (slot.id to "id"),
    )

    @Test fun `history section carries formatted messages and skips pending turn`() {
        val messages = listOf(
            WxMessage(id = "m1", senderId = WX_ME, type = WX_MSG_TEXT, text = "早"),
            WxMessage(id = "m2", senderId = "p1", type = WX_MSG_TEXT, text = "早呀", fromAi = true),
            WxMessage(id = "m3", senderId = WX_ME, type = WX_MSG_TEXT, text = "吃了吗"),
        )
        val chat = singleChat("p1", messages)
        val pending = WechatPromptKit.latestUserMessages(chat)
        val history = WechatPromptKit.formatHistory(
            data(contacts = listOf(contact("p1", "林雨"))),
            chat.copy(messages = chat.messages.dropLast(pending.size)),
            40,
        )
        val prompt = WechatPromptKit.buildChatSystemPrompt(
            settings = WechatSettings(),
            data = data(contacts = listOf(contact("p1", "林雨"))),
            chat = chat,
            worldText = "", storyContext = "", characterContext = "",
            nowMillis = 1L,
            historyText = history,
        )
        assertTrue(prompt.contains("【聊天记录】"))
        assertTrue(prompt.contains("早呀"))
        assertFalse(prompt.contains("吃了吗"))
    }

    @Test fun `history lines use the reply format for single and group chats alike`() {
        val messages = listOf(
            WxMessage(id = "m1", senderId = WX_ME, type = WX_MSG_TEXT, text = "我说的"),
            WxMessage(id = "m2", senderId = "p1", senderName = "", type = WX_MSG_TEXT, text = "对方说的"),
            WxMessage(id = "m3", senderId = "p1", type = WX_MSG_IMAGE, text = "", mediaStatus = WX_MEDIA_DONE),
        )
        val contacts = data(contacts = listOf(contact("p1", "林雨")))
        // `[类型]昵称: 内容` on both sides; undated messages carry no time stamp.
        val expected = listOf("[文本]阿测: 我说的", "[文本]林雨: 对方说的", "[图片]林雨: [image]（已发送）[/image]")
        assertEquals(expected, WechatPromptKit.formatHistory(contacts, singleChat("p1", messages), 40).lines())

        val group = WxChat(id = "g", type = WX_CHAT_GROUP, groupName = "群", memberIds = listOf("p1"), messages = messages)
        assertEquals(expected, WechatPromptKit.formatHistory(contacts, group, 40).lines())
    }

    @Test fun `history lines carry time stamps and every payload type`() {
        val cal = java.util.Calendar.getInstance().apply {
            set(2026, java.util.Calendar.DECEMBER, 3, 12, 30, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val at = cal.timeInMillis
        val longPrompt = "a".repeat(300)
        val messages = listOf(
            // An old picture: its summary whole, its prompt cut to a head.
            WxMessage(id = "m0", senderId = "p1", type = WX_MSG_IMAGE, text = "[image]$longPrompt[/image]", declare = "一张很长的图"),
            WxMessage(id = "m1", senderId = "p1", type = WX_MSG_TEXT, text = "带时间", createdAtMillis = at),
            WxMessage(id = "m2", senderId = "p1", type = WX_MSG_TEXT, text = "无时间"),
            WxMessage(id = "m3", senderId = WX_ME, type = WX_MSG_TEXT, text = "我说的", createdAtMillis = at),
            WxMessage(id = "m4", senderId = "", type = WX_MSG_SYSTEM, text = "你已添加对方", createdAtMillis = at),
            WxMessage(id = "m5", senderId = "p1", type = WX_MSG_VOICE, text = "今天累坏了", durationSec = 2),
            WxMessage(id = "m6", senderId = "p1", type = WX_MSG_REDPACKET, amount = "66.66", note = "辛苦啦"),
            WxMessage(id = "m7", senderId = "p1", type = WX_MSG_TRANSFER, amount = "500", note = "房租"),
            WxMessage(id = "m8", senderId = "p1", type = WX_MSG_TRANSFER, amount = "50", note = "欠你的", targetName = "陈阳"),
            WxMessage(id = "m9", senderId = "p1", type = WX_MSG_LOCATION, targetName = "江边小酒馆", note = "滨江路88号"),
            WxMessage(id = "m10", senderId = "p1", type = WX_MSG_QUOTE, text = "就来这家", quoteSenderId = WX_ME, quoteText = "晚上聚吗"),
            // The newest two media (a video and a picture) keep their whole prompt.
            WxMessage(id = "m10b", senderId = WX_ME, type = WX_MSG_VIDEO, text = "[video]$longPrompt[/video]", declare = "夜景"),
            WxMessage(id = "m11", senderId = "p1", type = WX_MSG_IMAGE, text = "[image]$longPrompt[/image]"),
        )
        val lines = WechatPromptKit.formatHistory(
            data(contacts = listOf(contact("p1", "林雨"))),
            singleChat("p1", messages), 40,
        ).lines()
        assertEquals(
            listOf(
                // The oldest picture: its summary whole, its prompt cut to a head.
                "[图片]林雨: [img_Declare]一张很长的图[/img_Declare][image]${"a".repeat(80)}…[/image]",
                "[2026-12-03 12:30] [文本]林雨: 带时间",
                "[文本]林雨: 无时间",
                "[2026-12-03 12:30] [文本]阿测: 我说的",
                "[2026-12-03 12:30] （系统提示）你已添加对方",
                "[语音]林雨: 今天累坏了",
                "[红包]林雨: 66.66元|辛苦啦",
                "[转账]林雨: 500元|房租",
                "[转账]林雨: 陈阳|50元|欠你的",
                "[定位]林雨: 江边小酒馆|滨江路88号",
                "[引用]林雨: 阿测: 晚上聚吗|就来这家",
                // The newest media: what the model wrote is what it reads back.
                "[视频]阿测: [video_Declare]夜景[/video_Declare][video]$longPrompt[/video]",
                "[图片]林雨: [image]$longPrompt[/image]",
            ),
            lines,
        )
    }

    @Test fun `story floors keep only the chosen side of the filter tags`() {
        val floor = "开场白\n<Analysis>思考</Analysis>\n<content class=\"x\">正文第一段</content>\n中间\n<CONTENT>正文第二段</CONTENT>\n<UpdateVariable>{\"a\":1}</UpdateVariable>"
        // Whole floor, nothing filtered.
        assertEquals(floor, WechatPromptKit.filterStoryFloor(floor, WX_STORY_FILTER_ALL, listOf("content")))
        // Inside: what the element wraps, several blocks in order, case-insensitive.
        assertEquals("正文第一段\n正文第二段", WechatPromptKit.filterStoryFloor(floor, WX_STORY_FILTER_INSIDE, listOf("content")))
        // Outside: the whole element, tags included, is cut out.
        assertEquals(
            "开场白\n<Analysis>思考</Analysis>\n中间\n<UpdateVariable>{\"a\":1}</UpdateVariable>",
            WechatPromptKit.filterStoryFloor(floor, WX_STORY_FILTER_OUTSIDE, listOf("content")),
        )
        // Several element names at once.
        assertEquals(
            "正文第一段\n正文第二段\n{\"a\":1}",
            WechatPromptKit.filterStoryFloor(floor, WX_STORY_FILTER_INSIDE, listOf("content", "UpdateVariable")),
        )
        assertEquals(
            "开场白\n<Analysis>思考</Analysis>\n中间",
            WechatPromptKit.filterStoryFloor(floor, WX_STORY_FILTER_OUTSIDE, listOf("content", "UpdateVariable")),
        )
        // "Keep only" leaves nothing of a floor without the element, the user's floors included;
        // an unclosed one runs to the end of the floor.
        assertEquals("", WechatPromptKit.filterStoryFloor("你今晚过来吗", WX_STORY_FILTER_INSIDE, listOf("content")))
        assertEquals("没写完的正文", WechatPromptKit.filterStoryFloor("<content>没写完的正文", WX_STORY_FILTER_INSIDE, listOf("content")))
        assertEquals("", WechatPromptKit.filterStoryFloor("<content>没写完的正文", WX_STORY_FILTER_OUTSIDE, listOf("content")))
        assertEquals("开场白", WechatPromptKit.filterStoryFloor("开场白\n<UpdateVariable>\n{\"a\":1}\n</UpdateVariable>", WX_STORY_FILTER_OUTSIDE, listOf("UpdateVariable")))
        // Tags are kept as typed, one per comma of either width; blanks dropped.
        assertEquals(listOf("<content>", "[content]", "content"), WechatPromptKit.parseStoryFilterTags("<content>, [content] ， content ,, "))
        assertEquals(emptyList<String>(), WechatPromptKit.parseStoryFilterTags(" ， "))

        // The bracket style is the user's: a tag matches the way it was typed, and is closed by
        // the same brackets around a slash.
        val mixed = "开头<content>正文B</content>[content]正文A[/content]"
        assertEquals("正文B", WechatPromptKit.filterStoryFloor(mixed, WX_STORY_FILTER_INSIDE, listOf("<content>")))
        assertEquals("正文A", WechatPromptKit.filterStoryFloor(mixed, WX_STORY_FILTER_INSIDE, listOf("[content]")))
        // A bare name matches the angle and the square style alike.
        assertEquals("正文B\n正文A", WechatPromptKit.filterStoryFloor(mixed, WX_STORY_FILTER_INSIDE, listOf("content")))
        assertEquals("正文B", WechatPromptKit.filterStoryFloor("【正文】正文B【/正文】", WX_STORY_FILTER_INSIDE, listOf("【正文】")))
        assertEquals("开头<content>正文B</content>[content]正文A[/content]", WechatPromptKit.filterStoryFloor("开头<content>正文B</content>[content]正文A[/content]", WX_STORY_FILTER_ALL, listOf("【正文】")))
        assertEquals("开场白", WechatPromptKit.filterStoryFloor("开场白\n[内容]正文A[/内容]", WX_STORY_FILTER_OUTSIDE, listOf("[内容]")))
        // Typed with attributes the tag is its first word; attributes in the floor are tolerated.
        val attributed = "<content class=\"x\">正文D</content>"
        assertEquals("正文D", WechatPromptKit.filterStoryFloor(attributed, WX_STORY_FILTER_INSIDE, listOf("<content class=\"x\">")))
        assertEquals("正文D", WechatPromptKit.filterStoryFloor(attributed, WX_STORY_FILTER_INSIDE, listOf("<content>")))
        // A longer name is another tag.
        assertEquals(
            "<content_note>x</content_note>",
            WechatPromptKit.filterStoryFloor("<content_note>x</content_note>", WX_STORY_FILTER_OUTSIDE, listOf("<content>")),
        )
        // The same span matched through a bare name and its bracketed form counts once.
        assertEquals(
            "正文A",
            WechatPromptKit.filterStoryFloor("[content]正文A[/content]", WX_STORY_FILTER_INSIDE, listOf("content", "[content]")),
        )
    }

    @Test fun `closed tag scan lists the written forms of a floor in order`() {
        val floor = "<Analysis>思考</Analysis>\n<content class=\"x\">正文</content>\n[img]https://x/y.png[/img]\n【正文】另一段【/正文】\n<CONTENT>大写</CONTENT>"
        assertEquals(
            listOf("<Analysis>", "<content>", "[img]", "【正文】"),
            WechatPromptKit.scanClosedStoryTags(floor),
        )
        // Unclosed tags have nothing to keep, so they are not offered.
        assertEquals(emptyList<String>(), WechatPromptKit.scanClosedStoryTags("<content>没写完"))
        assertEquals(listOf("[img]"), WechatPromptKit.scanClosedStoryTags("[img]图[/img]<content>没写完"))
        // A longer name is its own tag, and attributes collapse into the plain tag.
        assertEquals(
            listOf("<content>", "<content_note>"),
            WechatPromptKit.scanClosedStoryTags("<content>a</content><content_note>b</content_note>"),
        )
        // Angle tags dedup without case; the first written form wins.
        assertEquals(
            listOf("<Content>"),
            WechatPromptKit.scanClosedStoryTags("<Content>a</Content>...<CONTENT>b</CONTENT>...<content>c</content>"),
        )
        // Empty text carries nothing.
        assertEquals(emptyList<String>(), WechatPromptKit.scanClosedStoryTags("普通楼层没有标签"))
        // A floor wrapped in one outer tag: the outer tag lists, and so do the tags inside it —
        // nesting hides nothing (a whole real floor can sit inside <dream_plot>).
        val nested = "<dream_plot><a>1</a><q content=\"x\">2</q>中段<dream_summary>摘要</dream_summary></dream_plot>"
        assertEquals(
            listOf("<dream_plot>", "<a>", "<q>", "<dream_summary>"),
            WechatPromptKit.scanClosedStoryTags(nested),
        )
        // The same name nested in itself closes when its depth returns to zero.
        assertEquals(
            listOf("<r>"),
            WechatPromptKit.scanClosedStoryTags("<r>外<r>内</r></r>"),
        )
        // A closing tag with nothing open is ignored; the unclosed name is not listed.
        assertEquals(
            listOf("<a>"),
            WechatPromptKit.scanClosedStoryTags("</b><a>x</a><b>没闭合"),
        )
        // Angle tags pair without case: `<dream_summary>` closed by `</DREAM_SUMMARY>` counts.
        assertEquals(
            listOf("<dream_summary>"),
            WechatPromptKit.scanClosedStoryTags("<dream_summary>摘要</DREAM_SUMMARY>"),
        )
    }

    @Test fun `story lines filter by tags alone the greeting rides whole and an empty tag list keeps only it`() {
        fun msg(id: String, role: MessageRole, name: String, content: String) =
            ChatMessage(id = id, role = role, name = name, content = content, createdAtMillis = 0L)
        val tag = "<CurrentDateTime>2026-12-04 21:00</CurrentDateTime>"
        val messages = listOf(
            msg("m0", MessageRole.System, "", "<content>系统设定</content>"),
            // The greeting (first real floor) is exempt from the filter: carried whole.
            msg("m1", MessageRole.Character, "江棠", "早<content>今晚来喝酒</content>$tag"),
            msg("m2", MessageRole.User, "", "好呀"),
            msg("m3", MessageRole.Character, "陈阳", "<content>只有标签</content>$tag"),
            msg("m4", MessageRole.Character, "林雨", "  "),
            // A time tag decides nothing here: an AI floor without one is story like any other.
            msg("m5", MessageRole.Character, "无标签", "这一层没有时间标签"),
            // A user floor needs no tag of its own.
            msg("m6", MessageRole.User, "", "用户楼层不用带标签"),
        )
        // Outside drops the floor that is nothing but the element; the greeting keeps its prose
        // whole (stripWechat has already taken its time tag, the same as every floor).
        assertEquals(
            listOf(
                "江棠: 早<content>今晚来喝酒</content>",
                "User: 好呀",
                "无标签: 这一层没有时间标签",
                "User: 用户楼层不用带标签",
            ),
            WechatPromptKit.storyLines(messages, 10, WX_STORY_FILTER_OUTSIDE, listOf("content")),
        )
        // The last N floors that have text, oldest first, unfiltered when set to all — the
        // window no longer covers the greeting, and the untagged AI floor among them stays.
        assertEquals(
            listOf("无标签: 这一层没有时间标签", "User: 用户楼层不用带标签"),
            WechatPromptKit.storyLines(messages, 2, WX_STORY_FILTER_ALL, listOf("content")),
        )
        // "Keep only" leaves out every floor without the element, the user's "好呀" included;
        // the greeting is not filtered even though it is more than the element alone.
        assertEquals(
            listOf("江棠: 早<content>今晚来喝酒</content>", "陈阳: 只有标签"),
            WechatPromptKit.storyLines(messages, 10, WX_STORY_FILTER_INSIDE, listOf("content")),
        )
        // No tag selected at all: "keep only" carries nothing but the greeting.
        assertEquals(
            listOf("江棠: 早<content>今晚来喝酒</content>"),
            WechatPromptKit.storyLines(messages, 10, WX_STORY_FILTER_INSIDE, emptyList()),
        )
        // Before: the selected floors as they are (time tags included); after: the lines sent.
        assertEquals(170 to 37, WechatPromptKit.storySizes(messages, 10, WX_STORY_FILTER_INSIDE, listOf("content")))
    }

    @Test fun `an AI floor dated by its blocks alone still tells its story`() {
        // Dating no longer gates the story context: a floor whose wechat blocks carry no date,
        // or that has no blocks at all, is carried like any other — the blocks themselves
        // never enter, the phone's chat records hold what they said.
        val dated = "<wechat date=\"2026-12-05\" chatType=\"私聊\" chatName=\"林雨\">\n[23:15] [文本]林雨: 在吗\n</wechat>"
        val undated = "<wechat chatType=\"私聊\" chatName=\"林雨\">\n[23:15] [文本]林雨: 在吗\n</wechat>"
        fun msg(id: String, name: String, content: String) =
            ChatMessage(id = id, role = MessageRole.Character, name = name, content = content, createdAtMillis = 0L)
        val messages = listOf(
            // The greeting rides whole: its wechat block is stripped, the prose stays.
            msg("m1", "陈阳", "他回到家，累坏了\n$dated"),
            msg("m2", "林芝夏", "块里没有日期\n$undated"),
            msg("m3", "江棠", "连块都没有"),
        )
        assertEquals(
            listOf("陈阳: 他回到家，累坏了", "林芝夏: 块里没有日期", "江棠: 连块都没有"),
            WechatPromptKit.storyLines(messages, 10, WX_STORY_FILTER_ALL, listOf("content")),
        )
    }

    @Test fun `world entries activate like SillyTavern and respect the character budget`() {
        fun entry(id: String, order: Int, content: String, constant: Boolean = false, keys: List<String> = emptyList()) =
            app.tellev.core.model.WorldBookEntry(
                id = id, keys = keys, content = content, constant = constant, insertionOrder = order,
            )
        val entries = listOf(
            entry("off", 300, "停用", constant = true).copy(enabled = false),
            entry("constA", 200, "常驻A", constant = true),
            entry("constB", 100, "常驻B", constant = true),
            entry("keyedHit", 400, "命中条目", keys = listOf("雨")),
            entry("keyedMiss", 500, "未命中条目", keys = listOf("雪")),
            entry("noKeys", 600, "无关键词"),
        )
        val active = WechatPromptKit.activeWorldEntries(entries, "今天下雨了")
        // Constant entries always; keyed ones only on a hit; disabled and keyless ones never.
        assertEquals(listOf("命中条目", "常驻A", "常驻B"), active.map { it.content })
        assertEquals(listOf("常驻A", "常驻B"), WechatPromptKit.activeWorldEntries(entries, "你好").map { it.content })
        assertEquals(6, WechatPromptKit.alwaysOnChars(entries))
        // Entries the user unchecked for the phone never ride along, constant or keyword hit.
        assertEquals(
            listOf("常驻A", "常驻B"),
            WechatPromptKit.activeWorldEntries(entries, "今天下雨了", setOf("keyedHit")).map { it.content },
        )
        assertEquals(3, WechatPromptKit.alwaysOnChars(entries, setOf("constB")))

        // Budget keeps entries whole in priority order; the first one is cut when it alone is too big.
        assertEquals(listOf("命中条目", "常驻A"), WechatPromptKit.fitCharBudget(listOf("命中条目", "常驻A", "常驻B"), 8))
        assertEquals(listOf("命中"), WechatPromptKit.fitCharBudget(listOf("命中条目", "常驻A"), 2))
        // An entry too big for what is left is skipped; smaller ones behind it still fit.
        assertEquals(listOf("123456", "123"), WechatPromptKit.fitCharBudget(listOf("123456", "123456789", "123"), 9))
        assertEquals(listOf("命中条目", "常驻A"), WechatPromptKit.fitCharBudget(listOf("命中条目", "常驻A"), 0))
    }

    @Test fun `built-in chat prompts describe the typed line format with the tier's message types`() {
        val lineShape = Regex("""^\[\d{2}:\d{2}] \[[^\]]+][^:：]+[:：] .*""")
        // 每档的规则里只教自己能产出的类型；示例里也只出现这些（排除句里点到被排除的类型名不算）。
        val typesByTier = mapOf(
            WX_TIER_TEXT to listOf("[文本]", "[语音]", "[红包]", "[转账]", "[定位]", "[引用]"),
            WX_TIER_IMAGE to listOf("[文本]", "[语音]", "[图片]", "[红包]", "[转账]", "[定位]", "[引用]"),
            WX_TIER_VIDEO to listOf("[文本]", "[语音]", "[视频]", "[红包]", "[转账]", "[定位]", "[引用]"),
        )
        WX_TIERS.forEach { tier ->
            listOf(
                "私聊" to WechatPromptKit.initialSingleChatPrompt(tier),
                "群聊" to WechatPromptKit.initialGroupChatPrompt(tier),
            ).forEach { (kind, prompt) ->
                // The block names its conversation and day; the kind is fixed per prompt, the name
                // comes from a macro.
                assertTrue(prompt.contains("""<wechat date="{{date}}" chatType="$kind" chatName="{{chatName}}">"""))
                assertTrue(prompt.contains("[HH:mm] [消息类型]发送人: 消息内容"))
                // The tier's types are spelled out…
                val types = typesByTier.getValue(tier)
                types.forEach { tag -> assertTrue("$tier/$kind lacks $tag", prompt.contains(tag)) }
                // …and every example line follows the line shape, and carries a type the tier has.
                val example = prompt.substringAfterLast("<wechat ").substringBefore("</wechat>")
                val lines = example.lines().filter { it.isNotBlank() }.drop(1)
                assertTrue("expected all types in the example, got ${lines.size} lines", lines.size >= types.size)
                lines.forEach { line ->
                    assertTrue("not a well-formed example line: $line", lineShape.matches(line.trim()))
                    val tag = Regex("""^\[\d{2}:\d{2}] \[([^\]]+)]""").find(line.trim())?.groupValues?.get(1)
                    assertTrue("example line of a type the tier lacks: $line", "[$tag]" in types)
                }
            }
        }
        // Pictures and videos are asked for in one notation: a Chinese declare, then the prompt
        // tag. No other image format is mentioned, not even to rule it out.
        assertTrue(WechatPromptKit.initialSingleChatPrompt(WX_TIER_IMAGE).contains("[img_Declare]"))
        assertTrue(WechatPromptKit.initialSingleChatPrompt(WX_TIER_VIDEO).contains("[video_Declare]"))
        assertTrue(WechatPromptKit.initialGroupChatPrompt(WX_TIER_IMAGE).contains("[img_Declare]"))
        assertFalse(WechatPromptKit.initialSingleChatPrompt(WX_TIER_IMAGE).contains("（描述）（提示词）"))
        assertFalse(WechatPromptKit.initialGroupChatPrompt(WX_TIER_TEXT).contains("世界书"))
        // The examples show the notation; through the real parser they are stored with the summary.
        val parsed = WechatReplyParser.parseLines(
            WechatPromptKit.initialSingleChatPrompt(WX_TIER_IMAGE).substringAfterLast("<wechat ").substringBefore("</wechat>")
                .let { "<wechat>$it</wechat>" },
        )
        val examplePicture = parsed.first { it.type == WX_MSG_IMAGE }
        assertEquals(
            "[image]a young woman with long chestnut hair taking a mirror selfie in the hallway, still in the dress she wore out, " +
                "the hem lifted a little, looking back over her shoulder with a smile, warm indoor light, anime style[/image]",
            examplePicture.text,
        )
        assertEquals("栗色长发的{{chatName}}刚进门还没换下外面那条裙子，站在玄关的镜子前回头自拍，裙摆掀起一角，冲镜头笑", examplePicture.declare)
        val videoExample = WechatReplyParser.parseLines(
            WechatPromptKit.initialSingleChatPrompt(WX_TIER_VIDEO).substringAfterLast("<wechat ").substringBefore("</wechat>")
                .let { "<wechat>$it</wechat>" },
        )
        assertEquals("窗外的雨夜，雨水顺着玻璃往下淌，楼下霓虹映在湿漉漉的街面上", videoExample.first { it.type == WX_MSG_VIDEO }.declare)
    }

    @Test fun `built-in chat prompts demand the wechat close tag`() {
        listOf(
            "私聊" to WechatPromptKit.initialSingleChatPrompt(WX_TIER_TEXT),
            "群聊" to WechatPromptKit.initialGroupChatPrompt(WX_TIER_VIDEO),
        ).forEach { (_, prompt) ->
            assertTrue(prompt.contains("单独一行 </wechat> 结束"))
            assertTrue(prompt.contains("输出前自查一遍"))
        }
    }

    @Test fun `chat user turn carries the pending messages and the format reminder`() {
        val contact = contact("p1", "林雨")
        val chat = singleChat(
            "p1",
            listOf(
                WxMessage(id = "a1", senderId = "p1", text = "早", fromAi = true, createdAtMillis = 1L),
                WxMessage(id = "m1", senderId = WX_ME, type = WX_MSG_TEXT, text = "吃了吗", createdAtMillis = 2L),
            ),
        )
        val turn = WechatPromptKit.chatUserTurn(data(contacts = listOf(contact)), chat)
        // The pending message in the history line format, then the reminder as the last word.
        assertTrue(turn.contains("[文本]阿测: 吃了吗"))
        assertTrue(turn.substringAfterLast("\n\n").endsWith("）"))
        assertTrue(turn.contains("</wechat>"))
        assertTrue(turn.contains("chatType=\"私聊\""))
        assertTrue(turn.contains("chatName=\"林雨\""))
        assertFalse(turn.contains("{{"))

        val group = WxChat(id = "g1", type = WX_CHAT_GROUP, groupName = "觅食群", memberIds = listOf("p1"), messages = chat.messages)
        val groupTurn = WechatPromptKit.chatUserTurn(data(contacts = listOf(contact)), group)
        assertTrue(groupTurn.contains("chatType=\"群聊\""))
    }

    @Test fun `chat macros name the window, its type and the day`() {
        val chat = singleChat("p1")
        val vars = WechatPromptKit.buildChatMacros(
            data(contacts = listOf(contact("p1", "江棠"))), chat,
            java.util.Calendar.getInstance().apply {
                set(2026, java.util.Calendar.DECEMBER, 4, 21, 5, 0)
                set(java.util.Calendar.MILLISECOND, 0)
            }.timeInMillis,
        )
        assertEquals("阿测", vars["user"])
        assertEquals("江棠", vars["chatName"])
        assertEquals("私聊", vars["chatType"])
        assertEquals("江棠", vars["members"])
        assertTrue(vars.getValue("date").matches(Regex("""\d{4}-\d{2}-\d{2}""")))
        assertEquals(
            "群聊",
            WechatPromptKit.buildChatMacros(
                data(), WxChat(id = "g", type = WX_CHAT_GROUP, groupName = "群"), 1L,
            )["chatType"],
        )
    }

    @Test fun `latest user messages stop at the last AI reply`() {
        val messages = listOf(
            WxMessage(id = "m1", senderId = WX_ME, type = WX_MSG_TEXT, text = "早"),
            WxMessage(id = "m2", senderId = "p1", type = WX_MSG_TEXT, text = "早呀", fromAi = true),
            WxMessage(id = "m3", senderId = WX_ME, type = WX_MSG_TEXT, text = "吃了吗"),
            WxMessage(id = "m4", senderId = WX_ME, type = WX_MSG_TEXT, text = "在吗"),
        )
        val latest = WechatPromptKit.latestUserMessages(singleChat("p1", messages))
        assertEquals(listOf("吃了吗", "在吗"), latest.map { it.text })
    }

    @Test fun `contact prompt carries world text and story background with the user's name`() {
        val prompt = WechatPromptKit.buildContactSystemPrompt(
            settings = WechatSettings(),
            userName = "阿测",
            worldText = "世界书条目",
            storyContext = "剧情",
            characterContext = "角色卡描述",
            nowMillis = 1L,
        )
        // The built-in rules (seeded into the AI-contact slot) extract main characters from
        // the world books, with no fixed count and no extra requirements section.
        assertTrue(prompt.contains("【世界设定】"))
        assertTrue(prompt.contains("找出其中有名字、有戏份的主要角色"))
        assertTrue(prompt.contains("数量不限"))
        assertTrue(prompt.contains("昵称|备注|性别|关系|人设简介"))
        assertTrue(prompt.contains("阿测"))
        assertFalse(prompt.contains("{{user}}"))
        assertTrue(prompt.contains("【世界设定】\n世界书条目"))
        assertTrue(prompt.contains("【最近剧情】\n剧情"))
        assertTrue(prompt.contains("【剧情背景】\n角色卡描述"))
        assertFalse(prompt.contains("【要求】"))
        assertFalse(prompt.contains("【已有联系人"))
    }

    @Test fun `contact prompt uses the slot text when the user wrote one`() {
        val prompt = WechatPromptKit.buildContactSystemPrompt(
            settings = using(WechatPromptSlot.AI_CONTACTS, "只输出 {{user}} 的家人们"),
            userName = "阿测",
            worldText = "", storyContext = "", characterContext = "",
            nowMillis = 1L,
        )
        assertTrue(prompt.contains("只输出 阿测 的家人们"))
        assertFalse(prompt.contains("主要角色"))
    }

    // ----------------------------------------------------------------------
    // Story variables: what the story is told about the phone
    // ----------------------------------------------------------------------

    private fun storyPhone(answered: Boolean = false, persona: String = "成熟风韵"): WechatData {
        val base = java.util.Calendar.getInstance().run { clear(); set(2026, 11, 5, 23, 10); timeInMillis }
        val lines = mutableListOf(
            WxMessage(id = "a1", senderId = "p1", text = "在吗", createdAtMillis = base, fromAi = true),
            WxMessage(id = "a2", senderId = WX_ME, text = "借我点钱", createdAtMillis = base + 60_000L),
            WxMessage(id = "a3", senderId = WX_ME, text = "在吗在吗", createdAtMillis = base + 120_000L),
        )
        // Answered: the contact had the last word.
        if (answered) lines += WxMessage(id = "a4", senderId = "p1", text = "又想干嘛", createdAtMillis = base + 180_000L, fromAi = true)
        val contact = contact("p1", "江棠").copy(remark = "江棠阿姨", relation = "邻居", persona = persona)
        return data(nickname = "zyy", contacts = listOf(contact)).copy(
            chats = listOf(
                WxChat(id = "c1", type = WX_CHAT_SINGLE, contactId = "p1", messages = lines),
                WxChat(id = "g1", type = WX_CHAT_GROUP, groupName = "周末爬山群", memberIds = listOf("p1")),
            ),
            nowMillis = base + 240_000L,
        )
    }

    @Test fun `every story variable is replaced by the phone's facts`() {
        val d = storyPhone()
        val out = WechatPromptKit.expandStoryMacros(
            "昵称={{wxMe}}\n{{wxContacts}}\n{{wxGroups}}\n{{wxChats}}\n{{wxStatus}}", d, 200,
        )
        assertFalse("variables left: $out", out.contains("{{"))
        assertTrue(out.contains("昵称=zyy"))
        // The nickname is the one identity: the remark stays on the phone's UI, never in a prompt.
        assertTrue(out.contains("- 江棠，关系：邻居，人设：成熟风韵"))
        assertFalse(out.contains("江棠阿姨"))
        assertTrue(out.contains("- 周末爬山群：成员 江棠"))
        // The window owes the user an answer: the story is told so, in the rule's own words.
        assertTrue(out.contains("与「江棠」的私聊（最后 2 条是 zyy 发出、尚未回复的消息）"))
        assertTrue(out.contains("[文本]zyy: 借我点钱"))
        // The whole block carries its heading — and no clock line: the story dates itself.
        assertTrue(out.contains("【微信当前状态】\nzyy 在微信里的昵称：zyy"))
        assertFalse(out.contains("微信当前时间"))
    }

    @Test fun `an answered window carries no unanswered mark`() {
        val out = WechatPromptKit.storyChats(storyPhone(answered = true), 200)
        assertFalse(out.contains("尚未回复"))
        assertTrue(out.contains("[文本]江棠: 又想干嘛"))
    }

    @Test fun `rules without a variable keep the status block after them`() {
        val d = storyPhone()
        val out = WechatPromptKit.storyEntryContent("只管写正文。", d, 200)!!
        assertEquals("只管写正文。\n\n" + WechatPromptKit.storyStatusBlock(d, 200), out)
    }

    @Test fun `rules with variables get exactly what they ask for`() {
        val d = storyPhone()
        val out = WechatPromptKit.storyEntryContent("{{wxMe}} 是机主。", d, 200)!!
        assertTrue(out.startsWith("zyy 是机主。"))
        // No second copy tagged on behind the user's back.
        assertFalse(out.contains("【微信当前状态】"))
    }

    @Test fun `empty variables collapse and an empty phone gives nothing`() {
        val d = storyPhone()
        // No group with messages: dropped together with the blank lines it leaves.
        assertEquals("A\n\nB", WechatPromptKit.expandStoryMacros("A\n{{wxGroups}}\n{{wxChats}}\nB", d.copy(chats = emptyList(), contacts = emptyList()), 200))
        assertEquals("", WechatPromptKit.storyGroups(data()))
        assertNull(WechatPromptKit.storyEntryContent("规则", WechatData(), 200))
        assertNull(WechatPromptKit.storyEntryContent("规则", data(), 200))
    }

    @Test fun `a contact never chatted with is listed as an empty private window`() {
        // 还没聊过的联系人也列成窗口：正文读到的每个窗口都带着它该叫的名字（否则块会被命名为机主）。
        val d = storyPhone().copy(
            contacts = storyPhone().contacts + listOf(contact("p2", "陈阳"), contact("p3", "被拉黑的").copy(blocked = true)),
        )
        val out = WechatPromptKit.storyChats(d, 200)
        assertTrue(out.contains("与「陈阳」的私聊（还没有聊天记录）"))
        // 没有记录就不带消息行；已有的窗口照旧带记录和未回复标记；被拉黑的不列。
        assertFalse(out.contains("被拉黑的"))
        assertTrue(out.contains("与「江棠」的私聊（最后 2 条是 zyy 发出、尚未回复的消息）"))
        assertTrue(out.indexOf("[文本]zyy: 在吗在吗") < out.indexOf("与「陈阳」的私聊"))
        // 一个联系人对应一个窗口：有窗口的不会被再列一次。
        assertEquals(1, Regex("与「江棠」的私聊").findAll(out).count())
    }

    @Test fun `values with dollar signs go in verbatim`() {
        val out = WechatPromptKit.expandStoryMacros("{{wxContacts}}", storyPhone(persona = "欠我 $100 不还"), 200)
        assertTrue(out.contains("人设：欠我 $100 不还"))
    }

    @Test fun `the message limit keeps the newest lines of each window`() {
        val out = WechatPromptKit.storyChats(storyPhone(), 2)
        assertFalse(out.contains("江棠: 在吗"))
        assertTrue(out.contains("[文本]zyy: 借我点钱"))
        assertTrue(out.contains("[文本]zyy: 在吗在吗"))
    }

    @Test fun `built-in story prompt uses the variables and shows a whole block`() {
        val prompt = WechatPromptKit.initialStoryWechatPrompt(WX_TIER_VIDEO)
        listOf("wxMe", "wxContacts", "wxGroups", "wxChats").forEach {
            assertTrue("missing {{wx*}} variable $it", prompt.contains("{{$it}}"))
        }
        // No clock variable and no assumed "now": the story runs on its own timeline and must
        // date every reply by itself, never before the phone's latest message.
        assertFalse(prompt.contains("wxNow"))
        assertFalse(prompt.contains("微信里的当前时间"))
        assertTrue(prompt.contains("剧情自己的时间线"))
        assertTrue(prompt.contains("不能早于上面聊天记录里最晚一条消息的时间"))
        // The user's own name is the story's macro, not the phone's.
        assertTrue(prompt.contains("{{user}}"))
        // Unanswered windows are named by the words the status block marks them with.
        assertTrue(prompt.contains("尚未回复"))
        // The example is complete: a time tag, a private AND a group window (the multi-window
        // reply rule), every message type across the blocks, and the moments operations.
        assertTrue(prompt.contains("<CurrentDateTime>2026-12-05 23:20</CurrentDateTime>"))
        assertTrue(prompt.contains("""chatType="私聊""""))
        assertTrue(prompt.contains("""chatType="群聊""""))
        assertEquals(2, Regex("""<wechat date="[^"]*" chatType="(?:私聊|群聊)" chatName="[^"]*">""").findAll(prompt).count())
        val lines = prompt.substringAfter("<wechat ").substringBeforeLast("</wechat>").lines()
            .map { it.trim() }.filter { it.startsWith("[") }
        assertTrue("example has no message lines", lines.isNotEmpty())
        val lineShape = Regex("""^\[\d{2}:\d{2}] \[[^\]]+][^:：]+[:：] .*""")
        lines.forEach { assertTrue("not a well-formed example line: $it", lineShape.matches(it)) }
        listOf("[文本]", "[语音]", "[视频]", "[红包]", "[转账]", "[定位]", "[引用]").forEach { tag ->
            assertTrue("example lacks $tag", lines.any { it.contains(tag) })
        }
        // The story prompt comes in all three tiers: the example blocks only ever carry the
        // tier's own kinds, and the text tier says outright that neither kind exists.
        WechatPromptKit.initialStoryWechatPrompt(WX_TIER_TEXT).let { textPrompt ->
            assertTrue(textPrompt.contains("没有 [图片] 和 [视频]"))
            val textLines = textPrompt.substringAfter("<wechat ").substringBeforeLast("</wechat>").lines()
                .map { it.trim() }.filter { it.startsWith("[") }
            assertTrue(textLines.isNotEmpty())
            assertFalse("text tier example asks for media", textLines.any { it.contains("[图片]") || it.contains("[视频]") })
        }
        WechatPromptKit.initialStoryWechatPrompt(WX_TIER_IMAGE).let { imagePrompt ->
            assertTrue(imagePrompt.contains("[img_Declare]"))
            val imageLines = imagePrompt.substringAfter("<wechat ").substringBeforeLast("</wechat>").lines()
                .map { it.trim() }.filter { it.startsWith("[") }
            assertFalse("image tier example asks for video", imageLines.any { it.contains("[视频]") })
            assertTrue("image tier example shows a picture", imageLines.any { it.contains("[图片]") })
        }
        // The nickname is the word: the rules and the example never call a contact 名字.
        assertFalse(prompt.contains("联系人名字"))
        // chatName 是对方：规则明说它不是机主自己的昵称，并给了正误对照；自查项也查它。
        assertTrue(prompt.contains("私聊填对方联系人的昵称"))
        assertTrue(prompt.contains("chatName 永远不是 {{user}} 自己的昵称「{{wxMe}}」"))
        assertTrue(prompt.contains("""chatName="{{wxMe}}""""))
        assertTrue(prompt.contains("""chatName="林雨""""))
        assertTrue(prompt.contains("再看每个块的 chatName：是对方联系人的昵称或群名"))
        assertTrue(prompt.contains("多个 <wechat> 块"))
        // The time tag is not a WeChat rule: a reply with no WeChat in it still has one, its
        // place is fixed, and the example shows it after the last block.
        assertTrue(prompt.contains("只写了正文，也必须写"))
        assertTrue(prompt.contains("紧跟在正文叙述结束的地方"))
        assertTrue(prompt.contains("这一轮就一个块都不写"))
        assertTrue(prompt.lastIndexOf("<CurrentDateTime>2026-12-05 23:20</CurrentDateTime>") > prompt.lastIndexOf("</moments>"))
        // Expanded for a real phone nothing is left unreplaced; the story's own macros survive.
        val out = WechatPromptKit.expandStoryMacros(prompt, storyPhone(), 200)
        assertFalse(out.contains("{{wx"))
        assertTrue(out.contains("{{user}}"))
        assertTrue(out.contains("[23:19] [引用]林雨: zyy: 在吗|怎么突然问这个"))
    }

    @Test fun `withPersonaCopied copies the persona into the phone's own user info`() {
        val persona = Persona(id = "p", name = "小陆", description = "  25 岁外卖骑手  ")
        val copied = WechatData(userInfo = WxUserInfo(nickname = "阿测", description = "旧的描述"))
            .withPersonaCopied(persona)
        // 拷贝即覆盖：微信自有存档拿到身份的昵称与描述（trim 过），并记下来源身份。
        assertEquals("小陆", copied.userInfo.nickname)
        assertEquals("25 岁外卖骑手", copied.userInfo.description)
        assertEquals("p", copied.personaSourceId)
        // 没有可选身份时原样返回（不写入来源）。
        val untouched = WechatData(userInfo = WxUserInfo(nickname = "阿测")).withPersonaCopied(null)
        assertEquals("阿测", untouched.userInfo.nickname)
        assertEquals(null, untouched.personaSourceId)
    }

    @Test fun `the stored user description is what the prompts inject`() {
        // 存档写什么注入什么（trim 是写入点的事，拷贝与手填两处都已做）；不再有隐式继承。
        val described = data(nickname = "小陆", description = "沉默寡言的程序员")
        val chatPrompt = WechatPromptKit.buildChatSystemPrompt(
            settings = WechatSettings(),
            data = described,
            chat = singleChat("p1"),
            worldText = "",
            storyContext = "",
            characterContext = "",
            nowMillis = 1_760_000_000_000L,
        )
        assertTrue(chatPrompt.contains("用户描述：沉默寡言的程序员"))
        // 没写描述：整行不加，无兜底继承。
        val undescribed = WechatPromptKit.buildChatSystemPrompt(
            settings = WechatSettings(),
            data = data(),
            chat = singleChat("p1"),
            worldText = "",
            storyContext = "",
            characterContext = "",
            nowMillis = 1_760_000_000_000L,
        )
        assertFalse(undescribed.contains("用户描述"))
    }

    @Test fun `chat and moments prompts carry the stored user description`() {
        val described = data(nickname = "小陆", description = "25 岁外卖骑手，话不多")
        val chatPrompt = WechatPromptKit.buildChatSystemPrompt(
            settings = WechatSettings(),
            data = described,
            chat = singleChat("p1"),
            worldText = "",
            storyContext = "",
            characterContext = "",
            nowMillis = 1_760_000_000_000L,
        )
        assertTrue(chatPrompt.contains("用户描述：25 岁外卖骑手，话不多"))
        // The description line carries no content of its own beyond the stored text.
        assertFalse(chatPrompt.contains("用户描述：\n"))
        assertFalse(chatPrompt.contains("用户描述：\n用户昵称"))
        val momentsPrompt = WechatPromptKit.buildMomentsSystemPrompt(
            settings = WechatSettings(),
            data = described,
            worldText = "",
            storyContext = "",
            characterContext = "",
            nowMillis = 1_760_000_000_000L,
            lastRefreshMillis = 0L,
        )
        assertTrue(momentsPrompt.contains("用户描述：25 岁外卖骑手，话不多"))
    }

    @Test fun `story names resolve in carried story text and other macros stay`() {
        val entry = "{{user}} 是 {{ char }}的邻居，{{Char}} 认识 {{USER}}。时间 {{time}}，变量 {{getvar::好感度}}，{{random::a::b}}"
        val out = WechatPromptKit.expandStoryNames(entry, "阿测", "林芝夏")
        assertEquals("阿测 是 林芝夏的邻居，林芝夏 认识 阿测。时间 {{time}}，变量 {{getvar::好感度}}，{{random::a::b}}", out)
        // Both moments asks name the user; sent raw they reached the model as braces.
        for (turn in listOf(WechatPromptKit.momentsRefreshUserTurn(), WechatPromptKit.momentsInteractionsUserTurn("#3 晚风"))) {
            assertFalse(WechatPromptKit.expandStoryNames(turn, "阿测", "").contains("{{"))
        }
    }

    // ----------------------------------------------------------------------
    // 内心描写
    // ----------------------------------------------------------------------

    @Test fun `history feeds an inner thought back in the taught notation`() {
        val messages = listOf(
            WxMessage(id = "m1", senderId = "p1", type = WX_MSG_TEXT, text = "没事，你忙你的吧", inner = "其实特别希望你别走"),
            WxMessage(id = "m2", senderId = "p1", type = WX_MSG_TEXT, text = "没有内心的"),
            WxMessage(id = "m3", senderId = "p1", type = WX_MSG_VOICE, text = "语音不带内心", inner = "不应出现"),
        )
        val lines = WechatPromptKit.formatHistory(
            data(contacts = listOf(contact("p1", "林雨"))),
            singleChat("p1", messages), 40,
        ).lines()
        assertEquals("[文本]林雨: 没事，你忙你的吧[内心]其实特别希望你别走", lines[0])
        assertEquals("[文本]林雨: 没有内心的", lines[1])
        // 语音（及引用等类型）不携带内心，原样回灌。
        assertEquals("[语音]林雨: 语音不带内心", lines[2])
    }

    @Test fun `built-in chat prompts teach the inner notation and its limits`() {
        for (tier in WX_TIERS) {
            val single = WechatPromptKit.initialSingleChatPrompt(tier)
            assertTrue("tier $tier single", single.contains("[内心]心里话"))
            assertTrue("tier $tier single limits", single.contains("大多数轮一条都没有"))
            assertTrue("tier $tier single only after text", single.contains("不能单独成一条"))
            val group = WechatPromptKit.initialGroupChatPrompt(tier)
            assertTrue("tier $tier group", group.contains("[内心]心里话"))
            // 群成员看不见彼此的内心。
            assertTrue("tier $tier group privacy", group.contains("看不见彼此的内心"))
            assertTrue("tier $tier group forbids speaking for user", group.contains("行为和内心"))
        }
    }

    @Test fun `built-in story prompt keeps inner thoughts private to their speaker`() {
        val prompt = WechatPromptKit.initialStoryWechatPrompt(WX_TIER_TEXT)
        assertTrue(prompt.contains("[内心]心里话"))
        assertTrue(prompt.contains("都不能像是听见了它"))
        // 示例里演示了内心写法。
        assertTrue(prompt.contains("[文本]林雨: 在吗[内心]正想找你"))
        // 正文里写的微信块同样带活人感指引。
        assertTrue(prompt.contains("可以夹 emoji"))
        assertTrue(prompt.contains("拆成两三条连发"))
        assertTrue(prompt.contains("打字习惯跟人设走"))
    }

    @Test fun `built-in chat prompts ask for livelier typing habits and capped media`() {
        val textSingle = WechatPromptKit.initialSingleChatPrompt(WX_TIER_TEXT)
        assertTrue(textSingle.contains("emoji 夹在字里"))
        assertTrue(textSingle.contains("拆成两三条连发"))
        assertTrue(textSingle.contains("打字习惯也跟人设走"))
        assertTrue(textSingle.contains("时间戳不必均匀"))
        // 文字版不催发图。
        assertFalse(textSingle.contains("发图要比现实中勤"))
        val imageSingle = WechatPromptKit.initialSingleChatPrompt(WX_TIER_IMAGE)
        assertTrue(imageSingle.contains("发图要比现实中勤"))
        assertTrue(imageSingle.contains("一轮最多两张"))
        val videoSingle = WechatPromptKit.initialSingleChatPrompt(WX_TIER_VIDEO)
        assertTrue(videoSingle.contains("一轮最多一段"))
        val group = WechatPromptKit.initialGroupChatPrompt(WX_TIER_TEXT)
        assertTrue(group.contains("不必人人都说话"))
        val imageGroup = WechatPromptKit.initialGroupChatPrompt(WX_TIER_IMAGE)
        assertTrue(imageGroup.contains("群里要比现实中更热闹"))
        assertTrue(imageGroup.contains("一轮里合计最多三张"))
    }

    @Test fun `built-in moments prompt asks for emoji and mostly illustrated posts`() {
        val imagePrompt = WechatPromptKit.initialMomentsPrompt(WX_TIER_IMAGE)
        assertTrue(imagePrompt.contains("可以带 emoji"))
        assertTrue(imagePrompt.contains("联系人的动态大多配图"))
        assertTrue(WechatPromptKit.initialMomentsPrompt(WX_TIER_VIDEO).contains("联系人的动态大多配视频"))
        // 正文里的 <post> 规则同样要求大多配图；聊天图片比现实勤、带一轮上限。
        val story = WechatPromptKit.initialStoryWechatPrompt(WX_TIER_IMAGE)
        assertTrue(story.contains("联系人的动态大多配图"))
        assertTrue(story.contains("一轮最多两张"))
    }

    @Test fun `no contact sends the user to bed in any tier`() {
        for (tier in WX_TIERS) {
            val single = WechatPromptKit.initialSingleChatPrompt(tier)
            assertTrue("tier $tier single", single.contains("不要催 {{user}} 睡觉"))
            // 只有 TA 自己说要睡了才道晚安；留钩子不替对话收尾。
            assertTrue(single.contains("只有 {{user}} 自己说要睡了或明确结束话题时才道晚安"))
            assertTrue(single.contains("留个钩子"))
            val group = WechatPromptKit.initialGroupChatPrompt(tier)
            assertTrue("tier $tier group", group.contains("不要催 {{user}} 睡觉"))
            // 示例不再用客气话把人送走，示例里的人深夜也不是累垮的（不给「该睡了」留引子）。
            assertFalse("tier $tier example", single.contains("你先忙"))
            assertFalse("tier $tier dismissal", single.contains("你忙你的吧"))
            assertFalse("tier $tier tired", single.contains("累"))
            assertTrue(single.contains("留个钩子"))
            assertTrue(single.contains("自己也不要动不动就说困了"))
            assertTrue(single.contains("谁想你了[内心]刚才还在翻你的朋友圈"))
            // 正文里写的微信块不催，且和私聊/群聊是同一段全文（共用文本，不会各改各的）。
            val story = WechatPromptKit.initialStoryWechatPrompt(tier)
            assertTrue("tier $tier story", story.contains("不要催 {{user}} 睡觉"))
            for (valued in listOf(single, group, story)) {
                assertTrue(valued.contains("「早点睡」「早点休息」「不许熬夜」「去睡吧」"))
                assertTrue(valued.contains("自己也不要动不动就说困了"))
                assertTrue(valued.contains("夜里想表现在乎，按人设换成别的方式"))
                assertTrue(valued.contains("留个钩子"))
                // 活人感同样是共用的一段。
                assertTrue(valued.contains("中途去忙别的、隔十几分钟再回并交代一句"))
                assertTrue(valued.contains("不要每条消息都套同一种句式"))
                // 人设是底色，当前阶段以剧情为准。
                assertTrue(valued.contains("对不上时以剧情为准，不要退回到最初的关系阶段"))
            }
            // 朋友圈评论也不催。
            assertTrue("tier $tier moments", WechatPromptKit.initialMomentsPrompt(tier).contains("评论里不要催 {{user}} 睡觉"))
            // 类型清单不自相矛盾：视频版第 4 条不再拿「图片」举例；「大家」两侧没有多余的空格。
            assertFalse("tier $tier picture mention", group.contains("包括图片、红包在内"))
            assertFalse("tier $tier spaced 大家", group.contains(" 大家 "))
        }
    }

    @Test fun `the chat user turn ends with the no-nag line and no macros left`() {
        val d = data(contacts = listOf(contact("p1", "林雨")))
        val chat = singleChat("p1", listOf(WxMessage(id = "m1", senderId = WX_ME, text = "在吗")))
        val turn = WechatPromptKit.chatUserTurn(d, chat, nowMillis = 1L)
        // 末尾提醒是模型动笔前最后读到的：禁令的短版在这，且不在提示词槽里（自定义提示词也生效）。
        assertTrue(turn.contains("不要催 阿测 睡觉，也不要用晚安收尾——除非 TA 自己说了要睡。"))
        assertFalse(turn.contains("{{"))
    }

    @Test fun momentsLimitOnlyChangesContentThatUsesTheFeed() {
        val posts = (1..12).map { WxMomentPost("$it", it, "", "post".repeat(it * 10)) }
        val phone = storyPhone().copy(moments = posts)
        fun estimate(limit: Int, rules: String, data: WechatData = phone) =
            WechatPromptKit.storyEntryContent(rules, data, 200, limit)
                ?.let { app.tellev.core.prompt.TokenBudget.estimateTokens(it) } ?: 0
        val counts = listOf(1, 10, 1).map { estimate(it, "{{wxMoments}}") }
        assertTrue(counts[1] > counts[0])
        assertEquals(counts.first(), counts.last())
        assertEquals(estimate(1, "{{wxMe}}"), estimate(10, "{{wxMe}}"))
        assertEquals(0, estimate(10, "{{wxMoments}}", WechatData()))
    }
}
