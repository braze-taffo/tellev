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

    @Test fun `preset background insert keeps the history-start marker ahead of history`() {
        fun floor(id: String) = ChatMessage(id = id, role = MessageRole.System, name = "", content = id, createdAtMillis = 0L)
        // 有共同群聊背景块：插在背景块之后。
        assertEquals(2, WechatPromptKit.presetBackgroundInsertAt(listOf(floor("wxp-world"), floor("wxp-bg"), floor("wxp-head"))))
        // 没有背景块：插在「历史从这开始」之前（不是之后）。
        assertEquals(1, WechatPromptKit.presetBackgroundInsertAt(listOf(floor("wxp-world"), floor("wxp-head"))))
        assertEquals(0, WechatPromptKit.presetBackgroundInsertAt(listOf(floor("wxp-head"))))
        assertEquals(0, WechatPromptKit.presetBackgroundInsertAt(emptyList()))
    }

    @Test fun `interaction block sits between world settings and the persona`() {
        val contact = contact("p1", "林雨")
        val block = "【你和 TA 在微信里的互动】\n（只列真实互动）\n- 同城动态｜林雨：咖啡新豆到了｜用户赞过这条"
        val withBlock = WechatPromptKit.buildChatSystemPrompt(
            settings = WechatSettings(),
            data = data(contacts = listOf(contact)),
            chat = singleChat("p1"),
            worldText = "世界书条目",
            storyContext = "",
            characterContext = "",
            nowMillis = 1L,
            interactionBlock = block,
        )
        assertTrue(withBlock.contains(block))
        assertTrue(withBlock.indexOf("【世界设定】") < withBlock.indexOf("【你和 TA 在微信里的互动】"))
        // 槽位默认文本里也会提到「【你扮演的对象】」，比较时取真正的人设块（最后一次出现）。
        assertTrue(withBlock.indexOf("【你和 TA 在微信里的互动】") < withBlock.lastIndexOf("【你扮演的对象】"))

        val without = WechatPromptKit.buildChatSystemPrompt(
            settings = WechatSettings(),
            data = data(contacts = listOf(contact)),
            chat = singleChat("p1"),
            worldText = "世界书条目",
            storyContext = "",
            characterContext = "",
            nowMillis = 1L,
        )
        assertFalse(without.contains("【你和 TA 在微信里的互动】"))
    }

    @Test fun `private chat prompt ends with the per-turn location declaration`() {
        val contact = contact("p1", "林雨")
        val mapped = data(contacts = listOf(contact)).copy(
            map = WxMapData(id = "m", worldName = "滨江市", places = listOf(WxPlace(id = "p", name = "猫咖啡", type = "cafe"))),
        )
        val prompt = WechatPromptKit.buildChatSystemPrompt(
            settings = WechatSettings(),
            data = mapped,
            chat = singleChat("p1"),
            worldText = "", storyContext = "", characterContext = "",
            nowMillis = 1L,
        )
        // 贴在系统提示词最末尾，教每轮必带；地点词典给出可照抄的名字。
        assertTrue(prompt.trimEnd().endsWith("本地：猫咖啡"))
        assertTrue(prompt.contains("【位置声明】这次回复的最后必须带一个 <location>…</location> 块：块内每行一个「林雨=地点」"))
        // 群聊也拼位置声明段（2026-12-25 M3）：块内多行、此刻已知名单带成员。
        val group = WechatPromptKit.buildChatSystemPrompt(
            settings = WechatSettings(),
            data = mapped,
            chat = WxChat(id = "g1", type = WX_CHAT_GROUP, groupName = "测试群", memberIds = listOf("p1")),
            worldText = "", storyContext = "", characterContext = "",
            nowMillis = 1L,
        )
        assertTrue(group.contains("【位置声明】这次回复的最后必须带一个 <location>…</location> 块，写在所有 <wechat> 块的后面"))
        assertTrue(group.contains("此刻已知：我 的位置未知；「林雨」的位置未知。"))
        // 没有地图（没有地点词典）不教。
        val noMap = WechatPromptKit.buildChatSystemPrompt(
            settings = WechatSettings(),
            data = data(contacts = listOf(contact)),
            chat = singleChat("p1"),
            worldText = "", storyContext = "", characterContext = "",
            nowMillis = 1L,
        )
        assertFalse(noMap.contains("位置声明"))
    }

    @Test fun `group location section lists known member places and skips blocked`() {
        val mapped = WxMapData(
            id = "m", worldName = "滨江市",
            places = listOf(WxPlace(id = "p", name = "猫咖啡", type = "cafe")),
            myPlace = "公司",
        )
        val members = listOf(
            contact("p1", "林雨").copy(placeName = "猫咖啡"),
            contact("p2", "陈阳").copy(placeRegion = "江城"),
            contact("p3", "老王"), // 未知
            contact("p4", "小黑").copy(blocked = true),
        )
        val nearby = WxNearbyPerson(id = "n1", name = "林夏", placeName = "江畔公园")
        val d = data(contacts = members).copy(
            map = mapped,
            nearbyPeople = listOf(nearby),
        )
        val chat = WxChat(
            id = "g1", type = WX_CHAT_GROUP, groupName = "测试群",
            memberIds = listOf("p1", "p2", "p3", "p4", "n1"),
        )
        val section = WechatLocationPrompt.groupChatTailSection(d, chat, mapped)!!
        assertTrue(section.contains("此刻已知：我 在「公司」；「林雨」在「猫咖啡」；「陈阳」在「江城」；「老王」的位置未知；「林夏」在「江畔公园」。"))
        assertFalse(section.contains("小黑"))
        assertTrue(section.contains("块内一行一个「名字=地点」"))
        assertTrue(section.contains("没挪地方就照抄上面的地点"))
        assertTrue(section.contains("【地点词典】") && section.contains("本地：猫咖啡"))
        // 没地图 / 没词典 / 非群聊 → null。
        assertNull(WechatLocationPrompt.groupChatTailSection(d.copy(map = null), chat, null))
        assertNull(WechatLocationPrompt.groupChatTailSection(d.copy(map = WxMapData(id = "m")), chat, WxMapData(id = "m")))
        assertNull(WechatLocationPrompt.groupChatTailSection(d, singleChat("p1"), mapped))
    }

    @Test fun `group prompt without a map does not teach location`() {
        val d = data(contacts = listOf(contact("p1", "林雨")))
        val prompt = WechatPromptKit.buildChatSystemPrompt(
            settings = WechatSettings(),
            data = d,
            chat = WxChat(id = "g1", type = WX_CHAT_GROUP, groupName = "测试群", memberIds = listOf("p1")),
            worldText = "", storyContext = "", characterContext = "",
            nowMillis = 1L,
        )
        assertFalse(prompt.contains("位置声明"))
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
        assertTrue(prompt.contains("全程以角色本人身份交流"))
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
        // mediaFullCount 显式给 2（旧的默认值）：覆盖「最旧的截短、最新的整条」这条规则本身。
        val lines = WechatPromptKit.formatHistory(
            data(contacts = listOf(contact("p1", "林雨"))),
            singleChat("p1", messages), 40,
            mediaFullCount = 2,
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
                // 红包 / 转账带上领取状态段（发给 AI，页面不显示）；
                // 联系人自己发的整额红包标「{{user}} 还没点开」，联系人转给联系人的转账不标状态
                "[红包]林雨: 66.66元|辛苦啦|阿测还没点开",
                "[转账]林雨: 500元|房租|待收款",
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

    @Test fun `media full count default keeps three whole and zero sends everything`() {
        val longPrompt = "b".repeat(300)
        val head = "b".repeat(80) + "…"
        // 四条图片：默认（3）最新的三条全文，最旧的截短；0 = 全部全文（正文同口径）。
        val messages = (0 until 4).map { i ->
            WxMessage(id = "p$i", senderId = "p1", type = WX_MSG_IMAGE, text = "[image]$longPrompt[/image]")
        }
        val d = data(contacts = listOf(contact("p1", "林雨")))
        fun prompts(count: Int?) = WechatPromptKit.formatHistory(
            d, singleChat("p1", messages), 40,
            mediaFullCount = count ?: 3,
        ).lines()
        val full = "[图片]林雨: [image]$longPrompt[/image]"
        val cut = "[图片]林雨: [image]$head[/image]"
        // 默认 3：最旧的截短，其余三条全文。
        assertEquals(listOf(cut, full, full, full), prompts(null))
        // 0 = 不处理，四条全部全文。
        assertEquals(listOf(full, full, full, full), prompts(0))
        // 显式 1：只有最新一条全文。
        assertEquals(listOf(cut, cut, cut, full), prompts(1))
    }

    @Test fun `lucky packet history tails show shares claims and my miss`() {
        val contacts = data(contacts = listOf(contact("p1", "林雨"), contact("p2", "陈阳")))
        fun packet(
            senderId: String,
            claims: List<WxPacketClaim> = emptyList(),
            actionState: String = "",
        ) = WxMessage(
            id = "p-$senderId-${claims.size}-$actionState", senderId = senderId, type = WX_MSG_REDPACKET,
            amount = "10", note = "沾沾喜气", createdAtMillis = 0L,
            shares = listOf(400L, 300L), claims = claims, actionState = actionState,
        )
        val chat = singleChat(
            "p1",
            listOf(
                packet("p1"),
                packet("p1", listOf(WxPacketClaim("p2", "陈阳", 400L))),
                packet("p1", listOf(WxPacketClaim("p2", "陈阳", 400L), WxPacketClaim(WX_ME, "阿测", 300L)), WX_ACTION_CLAIMED),
                packet("p2", listOf(WxPacketClaim("p2", "陈阳", 400L), WxPacketClaim("p1", "林雨", 300L)), WX_ACTION_CLAIMED),
            ),
        )
        assertEquals(
            listOf(
                // 没人抢
                "[红包]林雨: 10元|沾沾喜气|拼手气红包，份额已随机拆好（按抢的先后依次对应）：4、3；还没人抢",
                // 抢了一部分
                "[红包]林雨: 10元|沾沾喜气|拼手气红包，份额已随机拆好（按抢的先后依次对应）：4、3；已抢：陈阳 4元；还剩 1 份",
                // 领完，名单里有我
                "[红包]林雨: 10元|沾沾喜气|拼手气红包，份额已随机拆好（按抢的先后依次对应）：4、3；已抢：陈阳 4元、阿测 3元，已抢完",
                // 领完，名单里没有我
                "[红包]陈阳: 10元|沾沾喜气|拼手气红包，份额已随机拆好（按抢的先后依次对应）：4、3；已抢：陈阳 4元、林雨 3元，已抢完，阿测没抢到",
            ),
            WechatPromptKit.formatHistory(contacts, chat, 40).lines(),
        )
    }

    @Test fun `group packet reminder rides along only while a share packet is unfinished`() {
        val contact = contact("p1", "林雨")
        fun sharePacket(claims: Int, claimed: Boolean = false) = WxMessage(
            id = "p$claims", senderId = "p1", type = WX_MSG_REDPACKET, amount = "10", createdAtMillis = 1L,
            shares = listOf(400L, 400L),
            claims = List(claims) { WxPacketClaim("p1", "林雨", 400L) },
            actionState = if (claimed) WX_ACTION_CLAIMED else "",
        )
        fun group(messages: List<WxMessage>) = WxChat(
            id = "g1", type = WX_CHAT_GROUP, groupName = "觅食群", memberIds = listOf("p1"), messages = messages,
        )
        val d = data(contacts = listOf(contact))
        // 没抢完：提醒出现，{{user}} 宏被展开
        val withOpen = WechatPromptKit.chatUserTurn(d, group(listOf(sharePacket(1))))
        assertTrue(withOpen.contains("[抢红包]名字…"))
        assertFalse(withOpen.contains("{{"))
        // 抢完 / 私聊窗口 / 普通消息：没有提醒
        assertFalse(WechatPromptKit.chatUserTurn(d, group(listOf(sharePacket(2, claimed = true)))).contains("抢红包]"))
        assertFalse(WechatPromptKit.chatUserTurn(d, singleChat("p1", listOf(sharePacket(1)))).contains("抢红包]"))
        assertFalse(WechatPromptKit.chatUserTurn(d, group(emptyList())).contains("抢红包]"))
    }

    @Test fun `built-in prompts unify lucky packet rules and demo no contradictory claims`() {
        val group = WechatPromptKit.initialGroupChatPrompt(WX_TIER_TEXT)
        val single = WechatPromptKit.initialSingleChatPrompt(WX_TIER_TEXT)
        val story = WechatPromptKit.initialStoryWechatPrompt(WX_TIER_TEXT)
        val proxy = WechatPromptKit.initialProxySendPrompt()
        // 群聊 / 正文 / 代发的份数写法
        assertTrue(group.contains("金额元|份数|留言"))
        assertTrue(story.contains("金额元|份数|留言"))
        assertTrue(proxy.contains("金额元|份数|留言"))
        // 规则里讲清「（系统提示）」的「你」就是 {{user}}、自己发的不写动作行
        assertTrue(group.contains("里面的「你」就是 {{user}}"))
        assertTrue(single.contains("你自己发的红包 / 转账不要写动作行"))
        assertTrue(story.contains("自己发的红包 / 转账不要写动作行"))
        // 三处示例不再「联系人红包 + 动作行」相邻：示例里动作行的前一行不是红包行
        listOf(single, group, story).forEach { prompt ->
            val example = prompt.substringAfterLast("<wechat ").substringBefore("</wechat>")
            val lines = example.lines().map { it.trim() }.filter { it.isNotEmpty() }
            lines.forEachIndexed { index, line ->
                if (Regex("""^\[(?:领取红包|收红包|抢红包|收转账|接受转账|退转账|退还转账)]""").containsMatchIn(line)) {
                    val prev = lines.getOrNull(index - 1).orEmpty()
                    assertFalse("action line right after a packet line: $prev", prev.contains("[红包]"))
                }
            }
        }
        // 群聊示例演示带份数的红包、单聊示例没有 [领取红包] 残留
        assertTrue(group.contains("8.88元|3份|沾沾喜气"))
        assertFalse(single.substringAfterLast("<wechat ").contains("[领取红包]"))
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

    @Test fun `story lines for time inference keep each floor's own tag past the filter`() {
        fun msg(id: String, role: MessageRole, name: String, content: String) =
            ChatMessage(id = id, role = role, name = name, content = content, createdAtMillis = 0L)
        val tag = "<CurrentDateTime>2026-12-04 21:00</CurrentDateTime>"
        val messages = listOf(
            msg("m1", MessageRole.Character, "江棠", "早<content>今晚来喝酒</content>$tag"),
            msg("m2", MessageRole.User, "", "好呀$tag"),
            // 只留标签包住的内容：时间标签被过滤吃掉，组装端必须把它按原时间补回。
            msg("m3", MessageRole.Character, "陈阳", "<content>只有标签</content>$tag"),
            // 没有标签的楼层不带任何时间，原样通过。
            msg("m4", MessageRole.Character, "无标签", "这一层没有时间标签"),
        )
        // INSIDE 只留 content 包住的部分：开场白豁免于过滤器（与 storyLines 同口径），
        // 整层照旧；非开场白带标签的层被吃掉标签后，组装端按原时间补回。
        assertEquals(
            listOf(
                "江棠: 早<content>今晚来喝酒</content>$tag",
                "陈阳: 只有标签\n$tag",
            ),
            WechatPromptKit.storyLinesForTime(messages, 10, WX_STORY_FILTER_INSIDE, listOf("content")),
        )
        // 全量模式：不做过滤，标签本来就在，不重复补。
        assertEquals(
            listOf(
                "江棠: 早<content>今晚来喝酒</content>$tag",
                "User: 好呀$tag",
                "陈阳: <content>只有标签</content>$tag",
                "无标签: 这一层没有时间标签",
            ),
            WechatPromptKit.storyLinesForTime(messages, 10, WX_STORY_FILTER_ALL, emptyList()),
        )
        // OUTSIDE 排除选中的标签：时间标签不是用户标签，本身不会被排掉，也不补；
        // 一层被排得只剩时间标签时，剩的就是这枚时间（仍是有效证据）。
        assertEquals(
            listOf(
                "江棠: 早<content>今晚来喝酒</content>$tag",
                "User: 好呀$tag",
                "陈阳: $tag",
                "无标签: 这一层没有时间标签",
            ),
            WechatPromptKit.storyLinesForTime(messages, 10, WX_STORY_FILTER_OUTSIDE, listOf("content")),
        )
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

    @Test fun `checked world entries ride on every request and respect the character budget`() {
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
        // The phone's check is the only switch: enabled entries ride on every request whether
        // constant, keyed or keyless; keys play no part in the decision.
        assertEquals(
            listOf("无关键词", "未命中条目", "命中条目", "常驻A", "常驻B"),
            WechatPromptKit.activeWorldEntries(entries).map { it.content },
        )
        assertEquals(19, WechatPromptKit.pickedWorldChars(entries))
        // Entries the user unchecked for the phone never ride along; book-disabled ones do once
        // picked (extra), and drop out again when unpicked.
        assertEquals(
            listOf("无关键词", "未命中条目", "常驻A", "常驻B"),
            WechatPromptKit.activeWorldEntries(entries, excluded = setOf("keyedHit")).map { it.content },
        )
        assertEquals(16, WechatPromptKit.pickedWorldChars(entries, excluded = setOf("constB")))
        assertEquals(
            listOf("无关键词", "未命中条目", "命中条目", "停用", "常驻A", "常驻B"),
            WechatPromptKit.activeWorldEntries(entries, extra = setOf("off")).map { it.content },
        )
        assertEquals(21, WechatPromptKit.pickedWorldChars(entries, extra = setOf("off")))

        // Budget keeps entries whole in priority order; the first one is cut when it alone is too big.
        assertEquals(listOf("命中条目", "常驻A"), WechatPromptKit.fitCharBudget(listOf("命中条目", "常驻A", "常驻B"), 8))
        assertEquals(listOf("命中"), WechatPromptKit.fitCharBudget(listOf("命中条目", "常驻A"), 2))
        // An entry too big for what is left is skipped; smaller ones behind it still fit.
        assertEquals(listOf("123456", "123"), WechatPromptKit.fitCharBudget(listOf("123456", "123456789", "123"), 9))
        assertEquals(listOf("命中条目", "常驻A"), WechatPromptKit.fitCharBudget(listOf("命中条目", "常驻A"), 0))
        // Over-limit dialog rule: 0 = unlimited; keyword scan not ready yet = never over.
        assertEquals(false, WechatPromptKit.worldBookOverLimit(total = 100, charLimit = 0))
        assertEquals(true, WechatPromptKit.worldBookOverLimit(total = 100, charLimit = 50))
        assertEquals(false, WechatPromptKit.worldBookOverLimit(total = 100, charLimit = 200))
        assertEquals(false, WechatPromptKit.worldBookOverLimit(total = 100, charLimit = 50, scanReady = false))
    }

    @Test fun `keyed scan injects constants and key hits from the story floors`() {
        fun entry(
            id: String, order: Int, content: String, constant: Boolean = false,
            keys: List<String> = emptyList(), scanDepth: Int? = null,
        ) = app.tellev.core.model.WorldBookEntry(
            id = id, keys = keys, content = content, constant = constant,
            insertionOrder = order, scanDepth = scanDepth,
        )
        val entries = listOf(
            entry("offKeyed", 300, "停用命中", keys = listOf("雨")).copy(enabled = false),
            entry("const", 100, "常驻", constant = true),
            entry("keyedHit", 200, "命中", keys = listOf("雨")),
            entry("keyedMiss", 400, "未命中", keys = listOf("雪")),
            entry("noKeys", 500, "无关键词"),
            entry("deepMiss", 600, "深处未命中", keys = listOf("打雷"), scanDepth = 1),
            entry("deepHit", 700, "深处命中", keys = listOf("下雨"), scanDepth = 1),
        )
        fun floor(id: String, content: String) =
            ChatMessage(id = id, role = MessageRole.Character, name = "林雨", content = content, createdAtMillis = 0L)
        // depthScanText takes the last N floors; entry scanDepth=1 only sees the newest one.
        val floors = listOf(floor("f1", "早上打雷了"), floor("f2", "下午下雨了"))
        val scanOf = WechatPromptKit.depthScanText(floors, 12)
        // Constants ride; keyed entries need a key hit; keyless never; the depth-1 entries are
        // judged on the newest floor alone. Order: higher insertionOrder first.
        assertEquals(
            listOf("深处命中", "命中", "常驻"),
            WechatPromptKit.keyedWorldEntries(entries, entrySearchText = scanOf).map { it.content },
        )
        // The phone's check still gates: unchecked never rides, a picked book-disabled entry is
        // judged on its keys like any other.
        assertEquals(
            listOf("深处命中", "停用命中", "常驻"),
            WechatPromptKit.keyedWorldEntries(
                entries, excluded = setOf("keyedHit"), extra = setOf("offKeyed"),
                entrySearchText = scanOf,
            ).map { it.content },
        )
        // No floors at all (the phone works without a story): only constants remain.
        assertEquals(
            listOf("常驻"),
            WechatPromptKit.keyedWorldEntries(entries, entrySearchText = WechatPromptKit.depthScanText(emptyList(), 12))
                .map { it.content },
        )
    }

    @Test fun `keyed scan follows the entry's selective logic`() {
        fun entry(keys: List<String>, secondary: List<String>, logic: Int) = app.tellev.core.model.WorldBookEntry(
            id = "e", keys = keys, secondaryKeys = secondary, content = "条目",
            selectiveLogic = logic, insertionOrder = 100,
        )
        fun floors(text: String) = listOf(
            ChatMessage(id = "f", role = MessageRole.Character, name = "林雨", content = text, createdAtMillis = 0L),
        )
        val scanOf = WechatPromptKit.depthScanText(floors("雨过天晴"), 12)
        // AND_ANY: a primary hit alone is not enough without a secondary hit.
        assertEquals(
            emptyList<String>(),
            WechatPromptKit.keyedWorldEntries(
                listOf(entry(keys = listOf("雨"), secondary = listOf("冰雹"), logic = 0)),
                entrySearchText = scanOf,
            ).map { it.content },
        )
        // NOT_ANY: the primary hit is suppressed while the forbidden key is present.
        assertEquals(
            emptyList<String>(),
            WechatPromptKit.keyedWorldEntries(
                listOf(entry(keys = listOf("雨"), secondary = listOf("晴"), logic = 2)),
                entrySearchText = scanOf,
            ).map { it.content },
        )
        assertEquals(
            listOf("条目"),
            WechatPromptKit.keyedWorldEntries(
                listOf(entry(keys = listOf("雨"), secondary = listOf("晴"), logic = 2)),
                entrySearchText = WechatPromptKit.depthScanText(floors("一直在下雨"), 12),
            ).map { it.content },
        )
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
                // Action lines ([领取红包] / [抢红包]…) are the one other legal line kind: no
                // time, no sender — exactly what the action-line rule teaches.
                val actionShape = Regex("""^\[(?:领取红包|收红包|抢红包|收转账|接受转账|退转账|退还转账|视频来电)\].*""")
                // Rule 3 also names the opening tag; take the first dated example block.
                val example = Regex("""<wechat date="2026-12-05"[^>]*>([\s\S]*?)</wechat>""")
                    .find(prompt)?.groupValues?.get(1).orEmpty()
                val lines = example.lines().filter { it.isNotBlank() }
                assertTrue("expected all types in the example, got ${lines.size} lines", lines.size >= types.size)
                lines.forEach { line ->
                    val trimmed = line.trim()
                    if (actionShape.matches(trimmed)) return@forEach
                    assertTrue("not a well-formed example line: $line", lineShape.matches(trimmed))
                    val tag = Regex("""^\[\d{2}:\d{2}] \[([^\]]+)]""").find(trimmed)?.groupValues?.get(1)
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
        // The examples show the universal placeholder notation; filled in, the real parser stores
        // the declare and the prompt as written.
        val placeholderImage = "[img_Declare]${'$'}{IMG_DECLARE}[/img_Declare][image]${'$'}{GLOBAL_PROMPT}[/image]"
        val placeholderVideo = "[video_Declare]${'$'}{VIDEO_DECLARE}[/video_Declare][video]${'$'}{GLOBAL_PROMPT}[/video]"
        val imageExample = Regex("""<wechat date="2026-12-05"[^>]*>([\s\S]*?)</wechat>""")
            .find(WechatPromptKit.initialSingleChatPrompt(WX_TIER_IMAGE))?.groupValues?.get(1).orEmpty()
        assertTrue(imageExample.contains("[23:17] [图片]{{chatName}}: $placeholderImage"))
        val parsed = WechatReplyParser.parseLines(
            "<wechat>" + imageExample
                .replace("${'$'}{IMG_DECLARE}", "栗色长发的{{chatName}}站在镜子前自拍")
                .replace("${'$'}{GLOBAL_PROMPT}", "a young woman taking a mirror selfie") + "</wechat>",
        )
        val examplePicture = parsed.first { it.type == WX_MSG_IMAGE }
        assertEquals("[image]a young woman taking a mirror selfie[/image]", examplePicture.text)
        assertEquals("栗色长发的{{chatName}}站在镜子前自拍", examplePicture.declare)

        val videoExample = Regex("""<wechat date="2026-12-05"[^>]*>([\s\S]*?)</wechat>""")
            .find(WechatPromptKit.initialSingleChatPrompt(WX_TIER_VIDEO))?.groupValues?.get(1).orEmpty()
        assertTrue(videoExample.contains("[23:17] [视频]{{chatName}}: $placeholderVideo"))
        val parsedVideo = WechatReplyParser.parseLines(
            "<wechat>" + videoExample
                .replace("${'$'}{VIDEO_DECLARE}", "窗外的雨夜")
                .replace("${'$'}{GLOBAL_PROMPT}", "rain streaming down a window at night") + "</wechat>",
        )
        assertEquals("窗外的雨夜", parsedVideo.first { it.type == WX_MSG_VIDEO }.declare)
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

    @Test fun `private pending excludes call messages both as input and as AI resets`() {
        val messages = listOf(
            WxMessage(id = "a1", senderId = "p1", type = WX_MSG_TEXT, text = "早呀", fromAi = true),
            WxMessage(id = "m1", senderId = WX_ME, type = WX_MSG_TEXT, text = "吃了吗"),
            // 未回复的通话用户消息：raw 口径会把它算成待回复。
            WxMessage(id = "ucall", senderId = WX_ME, type = WX_MSG_TEXT, text = "（凑近镜头）", callId = "call-1"),
            // 通话里的 AI 回复：raw 口径会把它当成一轮回复、冲掉普通待回复。
            WxMessage(id = "acall", senderId = "p1", type = WX_MSG_TEXT, text = "看得到", fromAi = true, callId = "call-1"),
        )
        val chat = singleChat("p1", messages)
        assertEquals(listOf("m1"), WechatPromptKit.latestPrivateUserMessages(chat).map { it.id })
        // chatUserTurn 的普通轮次也只带普通待回复消息。
        val turn = WechatPromptKit.chatUserTurn(data(contacts = listOf(contact("p1", "林雨"))), chat)
        assertTrue(turn.contains("吃了吗"))
        assertFalse(turn.contains("凑近镜头"))
        assertFalse(turn.contains("看得到"))
        val withUnansweredCall = singleChat("p1", messages.take(3))
        assertEquals(2, WechatPromptKit.latestUserMessages(withUnansweredCall).size)
        assertEquals(listOf("m1"), WechatPromptKit.latestPrivateUserMessages(withUnansweredCall).map { it.id })
    }

    @Test fun `last reply ids ignore call messages`() {
        val messages = listOf(
            WxMessage(id = "a1", senderId = "p1", type = WX_MSG_TEXT, text = "早呀", fromAi = true),
            WxMessage(id = "u1", senderId = WX_ME, type = WX_MSG_TEXT, text = "吃了吗"),
            WxMessage(id = "a2", senderId = "p1", type = WX_MSG_TEXT, text = "吃了", fromAi = true),
            WxMessage(id = "ucall", senderId = WX_ME, type = WX_MSG_TEXT, text = "喂", callId = "call-1"),
            WxMessage(id = "acall", senderId = "p1", type = WX_MSG_TEXT, text = "在", fromAi = true, callId = "call-1"),
        )
        assertEquals(listOf("a2"), WechatPromptKit.lastReplyIds(singleChat("p1", messages)))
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
        // 输出协议收口成 JSON：name（角色名 = 通讯录昵称 = id）必填，remark 不再由 AI 生成。
        assertTrue(prompt.contains("{\"contacts\":["))
        assertTrue(prompt.contains("name 角色在设定里的名字"))
        assertFalse(prompt.contains("remark 备注"))
        // 2026-12-28 档案属性对齐：联系人协议补 secret / weakness（与附近的人同一语义），示例带字段。
        assertTrue(prompt.contains("secret 秘密（不愿让人知道的事——藏着不说的某件事）"))
        assertTrue(prompt.contains("weakness 弱点（能被拿捏的心理 / 情感软肋，一句）"))
        assertTrue(prompt.contains("\"secret\":\"……\",\"weakness\":\"……\""))
        assertTrue(prompt.contains("阿测"))
        assertFalse(prompt.contains("{{user}}"))
        assertTrue(prompt.contains("【世界设定】\n世界书条目"))
        assertTrue(prompt.contains("【最近剧情】\n剧情"))
        assertTrue(prompt.contains("【剧情背景】\n角色卡描述"))
        assertFalse(prompt.contains("【要求】"))
        assertFalse(prompt.contains("【已有联系人"))
    }

    @Test fun `contact prompt carries the existing contacts and asks to keep them`() {
        val prompt = WechatPromptKit.buildContactSystemPrompt(
            settings = WechatSettings(),
            userName = "阿测",
            worldText = "世界书条目",
            storyContext = "剧情",
            characterContext = "",
            nowMillis = 1L,
            existingContacts = listOf(" 江棠 ", "", "林芝夏", "江棠"),
        )
        assertTrue(prompt.contains("【现有联系人】"))
        assertTrue(prompt.contains("江棠、林芝夏"))
        assertTrue(prompt.contains("继续包含他们"))
    }

    @Test fun `contact prompt without existing contacts has no keep-block`() {
        val prompt = WechatPromptKit.buildContactSystemPrompt(
            settings = WechatSettings(),
            userName = "阿测",
            worldText = "世界书条目",
            storyContext = "",
            characterContext = "",
            nowMillis = 1L,
        )
        assertFalse(prompt.contains("【现有联系人】"))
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

    @Test fun `story chats drop records outside the time window`() {
        val d = storyPhone()
        val old = d.copy(nowMillis = d.nowMillis + 3 * 86_400_000L)
        // 超过 1 天窗口的消息不带，窗口空时给出该说明；未回复标记也不落在被过滤掉的旧消息上。
        val windowed = WechatPromptKit.storyChats(old, 200, days = 1, hours = 0)
        assertTrue(windowed.contains("与「江棠」的私聊（时间范围内没有聊天记录）"))
        assertFalse(windowed.contains("借我点钱"))
        assertFalse(windowed.contains("尚未回复"))
        // 不限时间（默认 -1）保持旧行为。
        assertTrue(WechatPromptKit.storyChats(old, 200).contains("借我点钱"))
        // 经 storyEntryContent 传入也生效。
        val entry = WechatPromptKit.storyEntryContent("{{wxChats}}", old, 200, days = 1, hours = 0)!!
        assertFalse(entry.contains("借我点钱"))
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
        // 私聊、群聊各一块；视频版没有来电演示块。
        assertEquals(
            2,
            Regex("""<wechat date="[^"]*" chatType="(?:私聊|群聊)" chatName="[^"]*">""").findAll(prompt).count(),
        )
        val lines = prompt.substringAfter("<wechat ").substringBeforeLast("</wechat>").lines()
            .map { it.trim() }.filter { it.startsWith("[") }
        assertTrue("example has no message lines", lines.isNotEmpty())
        val lineShape = Regex("""^\[\d{2}:\d{2}] \[[^\]]+][^:：]+[:：] .*""")
        // Action lines ([领取红包] / [抢红包]…) are the one other legal line kind: no time,
        // no sender — the story slot teaches them too, with its own demo lines.
        val actionShape = Regex("""^\[(?:领取红包|收红包|抢红包|收转账|接受转账|退转账|退还转账|视频来电)\].*""")
        lines.forEach {
            assertTrue(
                "not a well-formed example line: $it",
                lineShape.matches(it) || actionShape.matches(it),
            )
        }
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

    @Test fun `user description and contact persona go through the name expansion`() {
        // 用户描述 / 联系人关系、人设是用户可写的字段，里面同样会出现 {{user}}；
        // 拼进请求前必须按故事名展开，否则花括号原样发给模型。
        val expand: (String) -> String = { WechatPromptKit.expandStoryNames(it, "阿测", "林芝夏") }
        val described = WechatData(
            userInfo = WxUserInfo(nickname = "阿测", description = "{{user}}有20cm巨根"),
            contacts = listOf(contact("p1", "林雨").copy(relation = "{{user}}的发小", persona = "对{{user}}带着本能的保护欲")),
        )
        listOf(
            WechatPromptKit.buildChatSystemPrompt(
                settings = WechatSettings(), data = described, chat = singleChat("p1"),
                worldText = "", storyContext = "", characterContext = "", nowMillis = 1L, expandNames = expand,
            ),
            WechatPromptKit.buildProxySendSystemPrompt(
                settings = WechatSettings(), data = described, chat = singleChat("p1"),
                worldText = "", storyContext = "", characterContext = "", nowMillis = 1L, expandNames = expand,
            ),
            WechatPromptKit.buildMomentsSystemPrompt(
                settings = WechatSettings(), data = described,
                worldText = "", storyContext = "", characterContext = "", nowMillis = 1L,
                lastRefreshMillis = 0L, expandNames = expand,
            ),
            WechatRelationshipOps.buildSystemPrompt(
                contact = described.contacts.first(),
                userInfo = described.userInfo,
                chatText = "", momentsText = "", storyText = "",
                expandNames = expand,
            ),
            WechatRelationshipOps.buildBatchSystemPrompt(
                contacts = listOf(WechatRelationshipOps.BatchContactMaterial(described.contacts.first(), "", "", "")),
                userInfo = described.userInfo,
                storyText = "", worldText = "", milestoneIncremental = false,
                expandNames = expand,
            ),
        ).forEach { prompt ->
            assertTrue("macros left in prompt: $prompt", prompt.contains("阿测有20cm巨根"))
            assertTrue(prompt.contains("关系：阿测的发小"))
            assertTrue(prompt.contains("人设：对阿测带着本能的保护欲"))
            assertFalse("macros left in prompt", prompt.contains("{{user}}"))
        }
    }

    // ----------------------------------------------------------------------
    // 内心描写
    // ----------------------------------------------------------------------

    @Test fun `history feeds an inner thought back in the taught notation`() {
        val messages = listOf(
            WxMessage(id = "m1", senderId = "p1", type = WX_MSG_TEXT, text = "没事，你忙你的吧", inner = "其实特别希望你别走"),
            WxMessage(id = "m2", senderId = "p1", type = WX_MSG_TEXT, text = "没有内心的"),
            WxMessage(id = "m3", senderId = "p1", type = WX_MSG_VOICE, text = "语音也能带内心", inner = "嘴上说不要"),
        )
        val lines = WechatPromptKit.formatHistory(
            data(contacts = listOf(contact("p1", "林雨"))),
            singleChat("p1", messages), 40,
        ).lines()
        assertEquals("[文本]林雨: 没事，你忙你的吧[内心]其实特别希望你别走", lines[0])
        assertEquals("[文本]林雨: 没有内心的", lines[1])
        // 语音同样把内心按教学写法回灌（引用等其他类型不携带内心）。
        assertEquals("[语音]林雨: 语音也能带内心[内心]嘴上说不要", lines[2])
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
        assertTrue(prompt.contains("拆成几条连发"))
        assertTrue(prompt.contains("打字习惯跟人设走"))
    }

    @Test fun `built-in story prompt asks the model to judge the occasion before writing`() {
        WX_TIERS.forEach { tier ->
            val prompt = WechatPromptKit.initialStoryWechatPrompt(tier)
            // 场合核对排在「尚未回复必须回」之后、「由剧情决定」之前，后者明确引用它。
            assertTrue("tier $tier", prompt.contains("3. 写之前先看场合"))
            assertTrue("tier $tier", prompt.contains("和 {{user}} 当面在一起的，有话当面说"))
            assertTrue("tier $tier", prompt.contains("在群里也不发言"))
            assertTrue("tier $tier", prompt.contains("手机不在手边的，发不了"))
            assertTrue("tier $tier", prompt.contains("没人合适，就一个块都不写"))
            assertTrue("tier $tier", prompt.contains("会晚回、回得短，或者散了才回"))
            val occasion = prompt.indexOf("写之前先看场合")
            val pending = prompt.indexOf("这次回复尽量替对应的联系人或群聊把回应写出来")
            val plotDecides = prompt.indexOf("过了上一条的场合之后")
            assertTrue("tier $tier order", pending < occasion && occasion < plotDecides)
            // 自查项也查在场 / 发不了的人。
            assertTrue("tier $tier", prompt.contains("有就把 TA 那几行删掉"))
            // 后面的条目顺延编号，仍然连续；文字版 / 生图版多出 [视频来电] 一条（§4.2），视频版没有。
            val numbered = if (tier != WX_TIER_VIDEO) {
                assertTrue("tier $tier missing call line", prompt.contains("[视频来电]"))
                assertTrue("tier $tier", prompt.contains("正文里不要写通话中的对话内容"))
                listOf("5. 剧情合适时可以让对方打来视频通话", "6. 一次回复可以输出多个", "7. 联系人在微信里聊天时", "8. 联系人在微信里的称呼")
            } else {
                assertTrue("tier $tier must not declare calls", !prompt.contains("[视频来电]"))
                listOf("5. 一次回复可以输出多个", "6. 联系人在微信里聊天时", "7. 联系人在微信里的称呼")
            }
            numbered.forEach {
                assertTrue("tier $tier missing $it", prompt.contains(it))
            }
        }
    }

    @Test fun `built-in chat prompts ask for livelier typing habits and capped media`() {
        val textSingle = WechatPromptKit.initialSingleChatPrompt(WX_TIER_TEXT)
        assertTrue(textSingle.contains("emoji 夹在字里"))
        assertTrue(textSingle.contains("拆成几条连发"))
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
            // 生图档示例的语音里有一句「快累散架了～」：那是用户指定的新文案，不再拿「累」字做判定。
            if (tier != WX_TIER_IMAGE) assertFalse("tier $tier tired", single.contains("累"))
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

    // ----------------------------------------------------------------------
    // Picture wording: the built-in one, or the world book's image rules
    // ----------------------------------------------------------------------

    /** A world book's text as a request carries it: its own format, its own name for the prompt. */
    private val imageRuleBook = "【文生图世界书】统一采用 [img_Declare][/img_Declare][image][%style%]…[/image] 格式输出，" +
        "${'$'}{GLOBAL_PROMPT} 即代表 [image] 标签内部的完整中文提示词。"
    private val placeholderImage = "[img_Declare]${'$'}{IMG_DECLARE}[/img_Declare][image]${'$'}{GLOBAL_PROMPT}[/image]"
    private val placeholderVideo = "[video_Declare]${'$'}{VIDEO_DECLARE}[/video_Declare][video]${'$'}{GLOBAL_PROMPT}[/video]"

    @Test fun `a world book is read as having image rules by the tags it names`() {
        assertTrue(WechatPromptKit.worldBookHasImageRules(imageRuleBook))
        assertTrue(WechatPromptKit.worldBookHasImageRules("先写 <img_Declare>画面描述</img_Declare>"))
        assertTrue(WechatPromptKit.worldBookHasImageRules("PUT IT IN [IMAGE] TAGS"))
        assertTrue(WechatPromptKit.worldBookHasImageRules("[img]a cat[/img]"))
        assertTrue(WechatPromptKit.worldBookHasImageRules("[video_Declare]夜景[/video_Declare][video]night city[/video]"))
        // A book about the story, and no book at all, have not.
        assertFalse(WechatPromptKit.worldBookHasImageRules("林雨是江城大学的图书馆管理员。"))
        assertFalse(WechatPromptKit.worldBookHasImageRules(""))
    }

    @Test fun `every built-in picture line uses the universal placeholder format`() {
        // The call slot is tiered too, but its picture line is a frame of the call, not a chat [图片] line.
        WechatPromptSlot.entries.filter { it.tiered && it != WechatPromptSlot.CALL }.forEach { slot ->
            val image = slot.defaultText(WX_TIER_IMAGE)
            assertTrue("$slot image", image.contains(placeholderImage))
            assertTrue("$slot image rule", image.contains("用中文、英文或标签写都可以"))
            assertTrue("$slot image placeholder note", image.contains("是占位符"))
            val video = slot.defaultText(WX_TIER_VIDEO)
            assertTrue("$slot video", video.contains(placeholderVideo))
            assertTrue("$slot video rule", video.contains("用中文、英文或标签写都可以"))
            assertFalse("$slot still hardcodes a language", image.contains("英文生图") || image.contains("英文视频"))
            assertFalse("$slot video still hardcodes a language", video.contains("英文生图") || video.contains("英文视频"))
        }
        // The call and proxy-send slots use the same notation.
        assertTrue(WechatPromptKit.initialCallPrompt().contains("[image]${'$'}{GLOBAL_PROMPT}[/image]"))
        assertTrue(WechatPromptKit.initialCallPrompt().contains("用中文、英文或标签写都可以"))
        assertTrue(WechatPromptKit.initialProxySendPrompt().contains(placeholderImage))
        assertFalse(WechatPromptKit.initialProxySendPrompt().contains("英文生图"))
    }

    @Test fun `a world book with rules adds the stronger sentence on both media tiers`() {
        val builtin = WechatPromptSlot.SINGLE.defaultText(WX_TIER_IMAGE)
        val byBook = WechatPromptSlot.SINGLE.defaultText(WX_TIER_IMAGE, worldBookImageRules = true)
        // The universal format is in both; the book only adds the stronger word.
        assertTrue(builtin.contains(placeholderImage))
        assertTrue(byBook.contains(placeholderImage))
        assertTrue(byBook.contains("【世界设定】里有生图规则：这两个标签里写什么——提示词用中文、英文还是标签"))
        assertTrue(byBook.contains("一律按它，不要按别的习惯写"))
        // The selfie line leaves the declare's language to the book when it has rules.
        assertTrue(builtin.contains("状态自拍（中文描述里写清"))
        assertTrue(byBook.contains("状态自拍（描述里写清"))
        // The example's picture is two placeholders, said to be ones.
        assertTrue(byBook.contains("[23:17] [图片]{{chatName}}: $placeholderImage"))
        assertTrue(byBook.contains("示例里的 ${'$'}{…} 是占位符，代表要写的画面描述和提示词，实际输出里不要出现"))
        // The placeholders are no macros: a request carries them as written.
        assertTrue(
            WechatPromptKit.expandMacros(byBook, mapOf("user" to "阿测", "chatName" to "林雨"))
                .contains("[23:17] [图片]林雨: $placeholderImage"),
        )
        // The video tier gets the same handover with the video tags.
        val videoBuiltin = WechatPromptSlot.SINGLE.defaultText(WX_TIER_VIDEO)
        val videoByBook = WechatPromptSlot.SINGLE.defaultText(WX_TIER_VIDEO, worldBookImageRules = true)
        assertTrue(videoBuiltin.contains(placeholderVideo))
        assertTrue(videoByBook.contains("【世界设定】里有生图 / 视频规则"))
        assertTrue(videoByBook.contains("[video] 里的内容会原样交给视频端"))
    }

    @Test fun `every tiered slot teaches the placeholders and its example says so`() {
        val tiered = WechatPromptSlot.entries.filter { it.tiered && it != WechatPromptSlot.CALL }
        val imageSettings = WechatSettings(promptTiers = tiered.associate { it.id to WX_TIER_IMAGE })
        tiered.forEach { slot ->
            val byBook = slot.defaultText(WX_TIER_IMAGE, worldBookImageRules = true)
            val builtin = slot.defaultText(WX_TIER_IMAGE)
            assertTrue("$slot lacks the placeholder picture", builtin.contains(placeholderImage))
            assertTrue("$slot lacks the handover", byBook.contains("一律按"))
            assertTrue("$slot does not say the placeholders are ones", builtin.contains("是占位符"))
            assertTrue("$slot does not say the placeholders are ones (book)", byBook.contains("是占位符"))
            assertEquals(builtin, imageSettings.promptText(slot))
            assertEquals(byBook, imageSettings.promptText(slot, worldBookImageRules = true))
        }
        // The story's rules name the world book, not the 【世界设定】 block of a phone request.
        assertTrue(WechatPromptSlot.STORY.defaultText(WX_TIER_IMAGE, worldBookImageRules = true).contains("世界书里有生图规则"))
    }

    @Test fun `the book's rules change nothing on the text tier`() {
        WechatPromptSlot.entries.forEach { slot ->
            assertEquals("$slot/text", slot.defaultText(WX_TIER_TEXT), slot.defaultText(WX_TIER_TEXT, worldBookImageRules = true))
        }
        // On the media tiers the built-in format is the same; only the stronger sentence is added.
        WechatPromptSlot.entries.filter { it.tiered && it != WechatPromptSlot.CALL }.forEach { slot ->
            listOf(WX_TIER_IMAGE, WX_TIER_VIDEO).forEach { tier ->
                val builtin = slot.defaultText(tier)
                val byBook = slot.defaultText(tier, worldBookImageRules = true)
                assertTrue("$slot/$tier format", builtin.contains(placeholderImage) || builtin.contains(placeholderVideo))
                assertTrue("$slot/$tier book", byBook.contains("一律按"))
            }
        }
        // A picked preset is sent as written, whichever wording the book would ask for.
        val picked = using(WechatPromptSlot.SINGLE, "图片按我写的来。")
            .copy(promptTiers = mapOf(WechatPromptSlot.SINGLE.id to WX_TIER_IMAGE))
        assertEquals("图片按我写的来。", picked.promptText(WechatPromptSlot.SINGLE, worldBookImageRules = true))
    }

    @Test fun `chat and moments requests carry the universal wording and the book's stronger word`() {
        val contact = contact("p1", "林雨")
        val settings = WechatSettings(promptTiers = mapOf(WechatPromptSlot.SINGLE.id to WX_TIER_IMAGE))
        val plain = WechatPromptKit.buildChatSystemPrompt(
            settings, data(contacts = listOf(contact)), singleChat("p1"), "江城是一座江边的城市。", "", "", 1L,
        )
        val withBook = WechatPromptKit.buildChatSystemPrompt(
            settings, data(contacts = listOf(contact)), singleChat("p1"), imageRuleBook, "", "", 1L,
        )
        assertTrue(plain.contains(placeholderImage))
        assertFalse(plain.contains("一律按它，不要按别的习惯写"))
        assertTrue(withBook.contains(placeholderImage))
        assertTrue(withBook.contains("【世界设定】里有生图规则"))
        assertTrue(withBook.contains("【世界设定】\n$imageRuleBook"))

        val moments = WechatSettings(promptTiers = mapOf(WechatPromptSlot.MOMENTS.id to WX_TIER_IMAGE))
        val momentsPlain = WechatPromptKit.buildMomentsSystemPrompt(moments, data(contacts = listOf(contact)), "江城的设定", "", "", 1L, 0L)
        val momentsByBook = WechatPromptKit.buildMomentsSystemPrompt(moments, data(contacts = listOf(contact)), imageRuleBook, "", "", 1L, 0L)
        assertTrue(momentsPlain.contains(placeholderImage))
        assertFalse(momentsPlain.contains("一律按它，不要按别的习惯写"))
        assertTrue(momentsByBook.contains("【世界设定】里有生图规则"))
    }

    // ----------------------------------------------------------------------
    // 生图档的历史通话行说明（[WechatPromptKit.callHistoryGuard]）
    // ----------------------------------------------------------------------

    private fun callMessage(id: String = "m1") = WxMessage(
        id = id, senderId = "p1", type = WX_MSG_TEXT, text = "通话里说的话",
        createdAtMillis = 1L, fromAi = true, callId = "call-1",
    )

    @Test fun `text and image tier chat prompts explain call history lines and forbid imitating them`() {
        // 文字版也有视频通话了（无画面），历史里的通话行同样要提醒别照抄；视频版没有通话能力。
        listOf(WX_TIER_IMAGE, WX_TIER_TEXT).forEach { tier ->
            listOf(
                WechatPromptKit.initialSingleChatPrompt(tier),
                WechatPromptKit.initialGroupChatPrompt(tier),
            ).forEach { prompt ->
                assertTrue("$tier", prompt.contains("[视频通话·语音]"))
                assertTrue("$tier", prompt.contains("[视频通话·画面]"))
                assertTrue("$tier", prompt.contains("只当背景"))
            }
            val story = WechatPromptKit.initialStoryWechatPrompt(tier)
            assertTrue("$tier", story.contains("不要在 <wechat> 块里写这两种行"))
        }
        assertFalse(WechatPromptKit.initialSingleChatPrompt(WX_TIER_VIDEO).contains("[视频通话·语音]"))
        assertFalse(WechatPromptKit.initialGroupChatPrompt(WX_TIER_VIDEO).contains("[视频通话·语音]"))
        assertFalse(WechatPromptKit.initialStoryWechatPrompt(WX_TIER_VIDEO).contains("[视频通话·语音]"))
    }

    @Test fun `the user turn carries the call history guard for text and image windows that show calls`() {
        val called = data(contacts = listOf(contact("p1", "林雨")))
            .copy(chats = listOf(singleChat("p1", listOf(callMessage()))))
        val chat = called.chats.single()
        assertTrue(WechatPromptKit.chatUserTurn(called, chat, mediaTier = WX_TIER_IMAGE).contains("这次不是通话，不要模仿"))
        assertTrue(WechatPromptKit.chatUserTurn(called, chat, mediaTier = WX_TIER_TEXT).contains("这次不是通话，不要模仿"))
        assertFalse(WechatPromptKit.chatUserTurn(called, chat, mediaTier = WX_TIER_VIDEO).contains("这次不是通话，不要模仿"))
        val plain = data(contacts = listOf(contact("p1", "林雨"))).copy(chats = listOf(singleChat("p1")))
        assertFalse(WechatPromptKit.chatUserTurn(plain, plain.chats.single(), mediaTier = WX_TIER_IMAGE).contains("这次不是通话"))
        // 通话轮次不加：通话规则要求写 [视频通话]。
        assertFalse(
            WechatPromptKit.chatCallUserTurn(
                called, chat, mediaTier = WX_TIER_IMAGE,
                opening = false, outgoing = true, elapsedMillis = 1_000L, lastFramePrompt = null,
            ).contains("这次不是通话"),
        )
    }

    @Test fun `a group window carries the guard when a member's private chat shows a call`() {
        val group = WxChat(id = "g1", type = WX_CHAT_GROUP, groupName = "群", memberIds = listOf("p1"))
        val d = data(contacts = listOf(contact("p1", "林雨")))
            .copy(chats = listOf(singleChat("p1", listOf(callMessage())), group))
        assertTrue(WechatPromptKit.chatUserTurn(d, group, mediaTier = WX_TIER_IMAGE).contains("这次不是通话，不要模仿"))
        assertTrue(WechatPromptKit.chatUserTurn(d, group, mediaTier = WX_TIER_TEXT).contains("这次不是通话，不要模仿"))
        assertFalse(WechatPromptKit.chatUserTurn(d, group, mediaTier = WX_TIER_VIDEO).contains("这次不是通话"))
    }

    @Test fun `preset mode tail carries the guard before the priority declaration`() {
        val d = data(contacts = listOf(contact("p1", "林雨")))
            .copy(chats = listOf(singleChat("p1", listOf(callMessage()))))
        val chat = d.chats.single()
        val vars = WechatPromptKit.buildChatMacros(d, chat, 1L)
        val settings = WechatSettings(promptTiers = mapOf(WechatPromptSlot.SINGLE.id to WX_TIER_IMAGE))
        val tail = WechatPromptKit.presetModeTail(
            settings, chat, vars,
            callHistoryNote = WechatPromptKit.callHistoryGuard(d, chat, WX_TIER_IMAGE),
        )
        assertTrue(tail.contains("这次不是通话，不要模仿"))
        assertTrue(tail.trimEnd().endsWith("一律忽略。"))
        val callTail = WechatPromptKit.presetModeCallTail(settings, chat, vars)
        assertFalse(callTail.contains("这次不是通话"))
    }

    @Test fun `story chats header marks call lines as background on text and image tiers`() {
        val d = data(contacts = listOf(contact("p1", "林雨")))
            .copy(chats = listOf(singleChat("p1", listOf(callMessage()))))
        assertTrue(WechatPromptKit.storyChats(d, 10, WX_TIER_IMAGE).contains("不要在 <wechat> 块里模仿"))
        assertTrue(WechatPromptKit.storyChats(d, 10, WX_TIER_TEXT).contains("不要在 <wechat> 块里模仿"))
        assertFalse(WechatPromptKit.storyChats(d, 10, WX_TIER_VIDEO).contains("不要在 <wechat> 块里模仿"))
        val plain = data(contacts = listOf(contact("p1", "林雨"))).copy(chats = listOf(singleChat("p1")))
        assertFalse(WechatPromptKit.storyChats(plain, 10, WX_TIER_IMAGE).contains("不要在 <wechat> 块里模仿"))
    }

    @Test fun `built-in prompts warn against inverted quote senders on every tier`() {
        for (tier in WX_TIERS) {
            val single = WechatPromptKit.initialSingleChatPrompt(tier)
            assertTrue("$tier single", single.contains("整行最前面的发送人永远是 {{chatName}}"))
            assertTrue("$tier single", single.contains("会被当成 {{user}} 发的消息"))
            val group = WechatPromptKit.initialGroupChatPrompt(tier)
            assertTrue("$tier group", group.contains("整行最前面的发送人写发这条消息的成员"))
            val story = WechatPromptKit.initialStoryWechatPrompt(tier)
            assertTrue("$tier story", story.contains("整行最前面的发送人写发这条回复的人"))
            assertTrue("$tier story rule4", story.contains("不要把被引用的人写到最前面"))
        }
        val proxy = WechatPromptKit.initialProxySendPrompt()
        assertTrue(proxy.contains("整行最前面的发送人一律写「我」"))
    }

    @Test fun `voice prompts ask for spoken text with punctuation and no emoji or stage directions`() {
        for (tier in WX_TIERS) {
            val single = WechatPromptKit.initialSingleChatPrompt(tier)
            val group = WechatPromptKit.initialGroupChatPrompt(tier)
            val story = WechatPromptKit.initialStoryWechatPrompt(tier)
            listOf("single" to single, "group" to group, "story" to story).forEach { (kind, prompt) ->
                assertTrue("$kind/$tier voice rule lacks no-emoji", prompt.contains("不要写 emoji"))
                assertTrue("$kind/$tier voice rule lacks comma mapping", prompt.contains("顿号、冒号、分号一律写成「，」"))
                assertTrue("$kind/$tier voice rule lacks ellipsis", prompt.contains("迟疑、欲言又止用「……」"))
                assertTrue("$kind/$tier voice rule lacks quote ban", prompt.contains("引号（“”「」《》【】）"))
                // VoxCPM2 可控克隆格式的朗读指令写法。
                assertTrue("$kind/$tier voice rule lacks punctuation", prompt.contains("标点统一用全角并按说话节奏写全"))
                assertTrue("$kind/$tier voice rule lacks half-width directive", prompt.contains("朗读指令（VoxCPM2 可控克隆格式）：写在每段正文最前面的半角圆括号 ( ) 内"))
                assertTrue("$kind/$tier voice rule lacks one-per-segment", prompt.contains("每一段正文都必须带 1 个括号"))
                assertTrue("$kind/$tier voice rule lacks audible-only", prompt.contains("括号内只填「情绪，语速/音量，质感/尾音」2~3 个短词"))
                assertTrue("$kind/$tier voice rule lacks visual-action filter", prompt.contains("禁用「带着/又/的/来/一声」等连接修饰词、剧情心理词、纯视觉动作和否定句"))
                assertTrue("$kind/$tier voice rule lacks positive phrasing", prompt.contains("只做正向描述"))
                assertTrue("$kind/$tier voice rule lacks segment split", prompt.contains("情绪明显转折或单段偏长时，不要换行，直接在同一行内紧接下一段"))
                assertTrue("$kind/$tier voice rule lacks persona-bound dialect", prompt.contains("可以说方言"))
                // 旧的全角语气括号写法不再出现。
                assertTrue("$kind/$tier still has full-width tone bracket", !prompt.contains("（压低声音）"))
            }
            if (tier == WX_TIER_IMAGE) {
                assertTrue(single.contains("[语音]{{chatName}}: (疲惫，放慢，气声轻)唉，在外面跑了一整天，快累散架了～"))
            }
            assertTrue(single.contains("[语音]{{chatName}}: (恼怒，压低声，语速快)啧，我跟你说……今天那个客户真气人！(无奈，低沉，语速慢)算了——不提了，越说越烦。[内心]其实就想让你哄两句"))
            assertTrue(group.contains("[语音]林雨: (轻快，语速快，含笑)哎呀，刚路过拍的，看着还不错吧～"))
            assertTrue(group.contains("[语音]陈阳: (恼怒，语速快，音量高)啧，我跟你们说……今天这事儿离谱得很！(无奈，低沉，放慢)算了——真是服了，不提了。[内心]早知道就不接这活了"))
            assertTrue(story.contains("[语音]林雨: (恼怒，压低声，语速快)啧，我跟你说……今天那个客户真气人！(无奈，低沉，语速慢)算了——不提了，越说越烦。[内心]其实就想让你哄两句"))
        }
        val proxy = WechatPromptKit.initialProxySendPrompt()
        assertTrue(proxy.contains("标点统一用全角并按说话节奏写全"))
        assertTrue(proxy.contains("朗读指令（VoxCPM2 可控克隆格式）：写在每段正文最前面的半角圆括号 ( ) 内"))
        assertTrue(proxy.contains("[语音]我: (疲惫，语速慢，声音发虚)今天真的好累啊……先不聊了。"))
    }

    @Test fun `the chat user turn reminder names the sender rule for single and group windows`() {
        val d = data(contacts = listOf(contact("p1", "林雨")))
        val singleTurn = WechatPromptKit.chatUserTurn(d, singleChat("p1"))
        assertTrue(singleTurn.contains("发送人一律写「林雨」，不能写成 阿测"))
        assertTrue(singleTurn.contains("[引用] 行最前面同样写「林雨」"))
        val group = WxChat(id = "g1", type = WX_CHAT_GROUP, groupName = "群", memberIds = listOf("p1"))
        val groupTurn = WechatPromptKit.chatUserTurn(d, group)
        assertTrue(groupTurn.contains("发送人写发言的群成员"))
        assertTrue(groupTurn.contains("不能写成 阿测"))
        assertFalse(groupTurn.contains("{{"))
    }

    @Test fun `a voice message from the user nudges the contact to answer by voice`() {
        val d = data(contacts = listOf(contact("p1", "林雨")))
        fun me(id: String, type: String, text: String) = WxMessage(id = id, senderId = WX_ME, type = type, text = text)
        fun ai(id: String, text: String) = WxMessage(id = id, senderId = "p1", type = WX_MSG_TEXT, text = text, fromAi = true)
        fun group(messages: List<WxMessage>) = WxChat(
            id = "g1", type = WX_CHAT_GROUP, groupName = "觅食群", memberIds = listOf("p1"), messages = messages,
        )
        // 待回复里有「我」的语音：强提醒（这一轮可以多回几条 [语音]），宏展开。
        val pending = WechatPromptKit.chatUserTurn(d, singleChat("p1", listOf(me("m1", WX_MSG_VOICE, "今天好累"))))
        assertTrue(pending.contains("阿测 刚发来的是语音消息"))
        assertTrue(pending.contains("多发几条 [语音]"))
        assertFalse(pending.contains("{{"))
        // 对方已经回过那条语音、后来只是最近发过：轻提醒。
        val answered = WechatPromptKit.chatUserTurn(
            d, singleChat("p1", listOf(me("m1", WX_MSG_VOICE, "今天好累"), ai("m2", "怎么啦"), me("m3", WX_MSG_TEXT, "没事"))),
        )
        assertTrue(answered.contains("最近也在发语音"))
        assertFalse(answered.contains("刚发来的是语音消息"))
        // 没发过语音：没有提醒；群聊是另一种措辞；通话轮次不加（通话里没有 [语音]）。
        assertFalse(WechatPromptKit.chatUserTurn(d, singleChat("p1", listOf(me("m1", WX_MSG_TEXT, "早")))).contains("语音"))
        assertTrue(WechatPromptKit.chatUserTurn(d, group(listOf(me("m1", WX_MSG_VOICE, "都来")))).contains("刚在群里发的是语音消息"))
        assertFalse(
            WechatPromptKit.chatUserTurn(d, singleChat("p1", listOf(me("m1", WX_MSG_VOICE, "今天好累"))), call = true)
                .contains("语音消息"),
        )
    }

    // ------------------------------------------------------------------
    // 世界书剥脚本 / 引擎副本 / 世界设定楼层（世界书/模块提示词设计 §4–§7）
    // ------------------------------------------------------------------

    private fun entry(id: String, content: String, keys: List<String> = listOf("关键词"), enabled: Boolean = true, order: Int = 100) =
        app.tellev.core.model.WorldBookEntry(id = id, keys = keys, content = content, enabled = enabled, insertionOrder = order)

    @Test fun `engine copy marks picked entries constant and disables the rest`() {
        val book = app.tellev.core.model.WorldBook(
            id = "b1", name = "书",
            entries = listOf(
                entry("e1", "选中的常驻条目"),
                entry("e2", "没选中的条目"),
                entry("e3", "选中的关键词条目", keys = listOf("猫咖啡")),
            ),
        )
        val out = WechatPromptKit.worldBookForEngine(book, listOf(book.entries[0], book.entries[2]), charLimit = 0)
        assertEquals(3, out.entries.size)
        val e1 = out.entries.first { it.id == "e1" }
        val e2 = out.entries.first { it.id == "e2" }
        val e3 = out.entries.first { it.id == "e3" }
        // 选中 = 常驻 + 无关键词 + 启用（引擎不再按本轮内容筛关键词）。
        assertTrue(e1.constant && e1.enabled && e1.keys.isEmpty())
        assertTrue(e3.constant && e3.enabled && e3.keys.isEmpty())
        // 未选中 = 禁用，条目不删除（引擎的 getwi 目录要整本书）。
        assertFalse(e2.enabled)
        assertFalse(e2.constant)
    }

    @Test fun `engine copy budget skips over-limit entries and truncates only the first`() {
        val book = app.tellev.core.model.WorldBook(
            id = "b1", name = "书",
            entries = listOf(
                entry("e1", "一很长很长很长很长的条目"),                    // 11 字
                entry("e2", "短条目"),
                entry("e3", "另一条没装下的"),
            ),
        )
        // 预算 12：e1（11 字）装下，e2/e3 装不下整条跳过。
        val out1 = WechatPromptKit.worldBookForEngine(book, book.entries, charLimit = 12)
        assertTrue(out1.entries.first { it.id == "e1" }.constant)
        assertFalse(out1.entries.first { it.id == "e2" }.enabled)   // 11 + 3 = 14 > 12：跳过（留预算名额的语义）
        assertFalse(out1.entries.first { it.id == "e3" }.enabled)
        // 第一条独超：内容截断、条目保留。
        val out2 = WechatPromptKit.worldBookForEngine(book, book.entries, charLimit = 5)
        assertEquals(5, out2.entries.first { it.id == "e1" }.content.length)
        assertFalse(out2.entries.first { it.id == "e2" }.enabled)
    }

    @Test fun `keyed scan honors extra scan text appended after story floors`() {
        // 关键词只出现在聊天记录（extraScanText）里：追加后命中，不追加不命中——
        // 与 worldBookView 的包装同构（每个深度的扫描文本后面拼 extraScanText）。
        val entries = listOf(entry("e1", "林雨是猫咖啡的店主", keys = listOf("猫咖啡")))
        val miss = WechatPromptKit.keyedWorldEntries(entries, entrySearchText = { "" })
        assertTrue(miss.isEmpty())
        val hit = WechatPromptKit.keyedWorldEntries(entries, entrySearchText = { "正文\n和林雨约在猫咖啡见面" })
        assertEquals(listOf("e1"), hit.map { it.id })
    }

    @Test fun `preset mode head goes first and world floor rides before the background block`() {
        // 首条落位：index 0。
        val msgs = listOf(
            app.tellev.core.prompt.PromptMessage(MessageRole.System, content = "预设条目"),
            app.tellev.core.prompt.PromptMessage(MessageRole.User, content = "输入"),
        )
        val withHead = WechatPromptKit.withPresetModeHead(msgs, "【本轮说明】…")
        assertEquals(3, withHead.size)
        assertEquals("【本轮说明】…", withHead[0].content)
        assertEquals(MessageRole.System, withHead[0].role)
        // 世界设定楼层排在背景块之前（presetModeHeaderFloors 的 worldText）。
        val d = data(contacts = listOf(contact("p1", "林雨")))
        val floors = WechatPromptKit.presetModeHeaderFloors(
            d, singleChat("p1"), "【TA 参加的群聊记录】群内容", worldText = "世界书文字",
        )
        assertEquals("wxp-world", floors[0].id)
        assertTrue(floors[0].content.startsWith("【世界设定】\n"))
        assertTrue(floors[0].content.contains("世界书文字"))
        assertEquals("wxp-bg", floors[1].id)
        // 关（worldText 空）不出世界书楼层；独立的楼层壳照常构造。
        val noWorld = WechatPromptKit.presetModeHeaderFloors(d, singleChat("p1"), "")
        assertTrue(noWorld.none { it.id == "wxp-world" })
        assertEquals("wxp-world", WechatPromptKit.presetModeWorldFloor("文字").id)
    }
}
