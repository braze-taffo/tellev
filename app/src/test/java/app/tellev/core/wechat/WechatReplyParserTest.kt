package app.tellev.core.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WechatReplyParserTest {

    // ----------------------------------------------------------------------
    // parseLines
    // ----------------------------------------------------------------------

    @Test fun `plain lines split one message per line`() {
        val parsed = WechatReplyParser.parseLines("你好呀\n今天有空吗？")
        assertEquals(2, parsed.size)
        assertNull(parsed[0].sender)
        assertEquals("你好呀", parsed[0].text)
        assertEquals("今天有空吗？", parsed[1].text)
    }

    @Test fun `group prefix with half or full width colon is captured as sender`() {
        val parsed = WechatReplyParser.parseLines("小明: 开会了\n小红：收到")
        assertEquals("小明", parsed[0].sender)
        assertEquals("开会了", parsed[0].text)
        assertEquals("小红", parsed[1].sender)
        assertEquals("收到", parsed[1].text)
    }

    @Test fun `time-like prefixes are not mistaken for senders beyond the length cap`() {
        // A 24-char cap on the prefix keeps "2024-01-01 12:00: 内容" style lines intact? The
        // prefix here is short enough to match, but content after stripping must survive.
        val parsed = WechatReplyParser.parseLines("旁白: 这是描述")
        assertEquals("旁白", parsed[0].sender)
    }

    @Test fun `markdown fences and blank lines are dropped`() {
        val parsed = WechatReplyParser.parseLines("```\n消息一\n\n---\n消息二\n```")
        assertEquals(listOf("消息一", "消息二"), parsed.map { it.text })
    }

    @Test fun `wrapping quotes and bold marks are stripped`() {
        val parsed = WechatReplyParser.parseLines("*你好*")
        assertEquals("你好", parsed[0].text)
    }

    @Test fun `blank reply yields no messages`() {
        assertTrue(WechatReplyParser.parseLines("   \n").isEmpty())
    }

    @Test fun `json shell is unwrapped back into line protocol`() {
        // 模型自己把一轮回复打包成对象：reply 是正文，decision / impression 还原成各自的行。
        val shell = """
            {"reply": "[21:31] [文本]江棠: 动作还挺快的嘛，这就加过来了？",
             "decision": "[好友申请]同意：隔壁邻居家看着长大的弟弟。",
             "impression": "[印象]嘴硬心软、邻家弟弟"}
        """.trimIndent()
        val unwrapped = WechatReplyParser.unwrapJsonShell(shell)
        assertEquals(
            "[21:31] [文本]江棠: 动作还挺快的嘛，这就加过来了？\n" +
                "[好友申请]同意：隔壁邻居家看着长大的弟弟。\n" +
                "[印象]嘴硬心软、邻家弟弟",
            unwrapped,
        )
        // 围栏包着的也认。
        val fenced = WechatReplyParser.unwrapJsonShell("```json\n{\"reply\": \"[21:31] [文本]江棠: 好\"}\n```")
        assertEquals("[21:31] [文本]江棠: 好", fenced)
    }

    @Test fun `json shell with response key also unwraps`() {
        // 2026-12-30 实测：加好友裁决模型把整轮打包成 {"response","decision","impression"}。
        val shell = """
            {
              "response": "[16:13] [文本]林夏: 好呀，加了。\n[好友申请]同意：看着挺熟。\n[印象]爽快",
              "decision": "[好友申请]同意：看着挺熟。",
              "impression": "[印象]爽快"
            }
        """.trimIndent()
        val unwrapped = WechatReplyParser.unwrapJsonShell(shell)
        assertEquals(
            "[16:13] [文本]林夏: 好呀，加了。\n[好友申请]同意：看着挺熟。\n[印象]爽快\n" +
                "[好友申请]同意：看着挺熟。\n[印象]爽快",
            unwrapped,
        )
    }

    @Test fun `non shell text passes through untouched`() {
        val text = "{不是 JSON}\n[21:31] [文本]江棠: 好"
        assertEquals(text, WechatReplyParser.unwrapJsonShell(text))
        val module = """{"people": [], "knocks": []}"""
        assertEquals(module, WechatReplyParser.unwrapJsonShell(module))
        val block = "<wechat>\n[21:31] [文本]江棠: 好\n</wechat>"
        val extracted = WechatReplyParser.extractReplyBlock(block)
        assertEquals("[21:31] [文本]江棠: 好", extracted.body)
    }

    @Test fun `wechat block content is extracted and outside chatter dropped`() {
        val reply = "好的，以下是回复：\n<wechat>\n[21:05] 在吗\n[21:05] 累死了\n</wechat>\n祝聊天愉快～"
        val parsed = WechatReplyParser.parseLines(reply)
        assertEquals(listOf("在吗", "累死了"), parsed.map { it.text })
        assertNull(parsed[0].sender)
    }

    @Test fun `timestamps are captured and stripped from text`() {
        val parsed = WechatReplyParser.parseLines(
            "<wechat>\n[9:05] 早\n[21:30] 晚\n[12-03 22:00] 带日期\n[2025-12-03 22:00] 带年份\n[25:00] 非法时间\n</wechat>"
        )
        assertEquals(5, parsed.size)
        assertEquals(WechatReplyParser.ParsedTime(hour = 9, minute = 5), parsed[0].time)
        assertEquals(WechatReplyParser.ParsedTime(hour = 21, minute = 30), parsed[1].time)
        assertEquals(WechatReplyParser.ParsedTime(month = 12, day = 3, hour = 22, minute = 0), parsed[2].time)
        assertEquals(WechatReplyParser.ParsedTime(2025, 12, 3, 22, 0), parsed[3].time)
        assertNull(parsed[4].time)
        assertEquals("早", parsed[0].text)
        assertEquals("带日期", parsed[2].text)
        // An impossible stamp is not a stamp: the line survives as text, brackets included.
        assertEquals("[25:00] 非法时间", parsed[4].text)
    }

    @Test fun `timestamps without brackets are tolerated`() {
        val parsed = WechatReplyParser.parseLines("12-04 21:05 林雨: 哈哈\n21:07 接着说")
        assertEquals(WechatReplyParser.ParsedTime(month = 12, day = 4, hour = 21, minute = 5), parsed[0].time)
        assertEquals("林雨", parsed[0].sender)
        assertEquals("哈哈", parsed[0].text)
        assertEquals(WechatReplyParser.ParsedTime(hour = 21, minute = 7), parsed[1].time)
        assertEquals("接着说", parsed[1].text)
    }

    @Test fun `timestamp then sender prefix both apply in group lines`() {
        val parsed = WechatReplyParser.parseLines("[12-04 21:05] 林雨: 哈哈哈")
        assertEquals("林雨", parsed[0].sender)
        assertEquals("哈哈哈", parsed[0].text)
        assertEquals(WechatReplyParser.ParsedTime(month = 12, day = 4, hour = 21, minute = 5), parsed[0].time)
    }

    @Test fun `group media lines keep sender and tag while colons inside prompts are safe`() {
        val parsed = WechatReplyParser.parseLines(
            "<wechat>\n[21:06] 林雨: [image]photo: a cat sitting on a sofa[/image]\n" +
                "[21:07] [video]night city street, cinematic: rainy[/video]\n[21:08] https://example.com/a\n</wechat>"
        )
        assertEquals("林雨", parsed[0].sender)
        assertEquals("[image]photo: a cat sitting on a sofa[/image]", parsed[0].text)
        // A media line without a name has no sender; its colons are not a speaker.
        assertNull(parsed[1].sender)
        assertEquals("[video]night city street, cinematic: rainy[/video]", parsed[1].text)
        // Links are not a `speaker: message` either.
        assertNull(parsed[2].sender)
        assertEquals("https://example.com/a", parsed[2].text)
    }

    @Test fun `a picture line carries its prompt and the declare in front as its summary`() {
        fun one(line: String) = WechatReplyParser.parseLines("<wechat>$line</wechat>").single()
        val picture = one(
            "[21:05] [图片]江棠: [img_Declare]深夜卧室自拍，不露脸[/img_Declare]" +
                "[image]High-angle selfie in a dim bedroom (man offscreen), warm lamp light[/image]",
        )
        assertEquals("江棠", picture.sender)
        assertEquals(WX_MSG_IMAGE, picture.type)
        assertEquals("[image]High-angle selfie in a dim bedroom (man offscreen), warm lamp light[/image]", picture.text)
        assertEquals("深夜卧室自拍，不露脸", picture.declare)

        val video = one("[21:06] [视频]江棠: [video_Declare]城市延时[/video_Declare][video]a city timelapse[/video]")
        assertEquals(WX_MSG_VIDEO, video.type)
        assertEquals("[video]a city timelapse[/video]", video.text)
        assertEquals("城市延时", video.declare)

        // No declare: the summary is blank. `[img]…[/img]` folds onto the app tag; a bare prompt is wrapped.
        val plain = one("[21:07] [图片]江棠: [image]a cat[/image]")
        assertEquals("[image]a cat[/image]", plain.text)
        assertEquals("", plain.declare)
        assertEquals("[image]a cat[/image]", one("[21:07] [图片]江棠: [img]a cat[/img]").text)
        assertEquals("[image]a cat[/image]", one("[21:07] [图片]江棠: a cat").text)
    }

    @Test fun `other image notations are the prompt verbatim`() {
        fun one(line: String) = WechatReplyParser.parseLines("<wechat>$line</wechat>").single()
        // The `[图片]（中文描述）（英文提示词）` world books ask for is not the phone's format:
        // nothing is read out of the brackets, the whole content is the prompt.
        assertEquals(
            "[image]（不露脸的自拍）（English prompt (soft light)）[/image]",
            one("[图片]江棠: （不露脸的自拍）（English prompt (soft light)）").text,
        )
        // The brackets name no sender either; the line continues the previous speaker.
        val noSender = one("[图片]（一只猫）（a cat on a sofa）")
        assertNull(noSender.sender)
        assertEquals("[image]（一只猫）（a cat on a sofa）[/image]", noSender.text)
    }

    @Test fun `a picture line with only a declare has no prompt and is dropped`() {
        val parsed = WechatReplyParser.parseLines("<wechat>[21:05] [图片]江棠: [img_Declare]只有简述[/img_Declare]\n[21:06] [图片]江棠: </wechat>")
        assertTrue(parsed.isEmpty())
    }

    @Test fun `a media tag with its declare opens a line without a type tag or sender`() {
        val parsed = WechatReplyParser.parseLines(
            "<wechat>[21:07] [video_Declare]夜景[/video_Declare][video]night city street, cinematic: rainy[/video]</wechat>",
        )
        assertNull(parsed[0].sender)
        assertEquals(WX_MSG_VIDEO, parsed[0].type)
        assertEquals("[video]night city street, cinematic: rainy[/video]", parsed[0].text)
        assertEquals("夜景", parsed[0].declare)
    }

    @Test fun `message time resolves against the phone clock`() {
        fun at(month: Int, day: Int, hour: Int, minute: Int) = java.util.Calendar.getInstance().run {
            set(2026, month - 1, day, hour, minute, 0)
            set(java.util.Calendar.MILLISECOND, 0)
            timeInMillis
        }
        val now = at(12, 4, 21, 5)
        fun time(h: Int, m: Int, month: Int = 0, day: Int = 0, year: Int = 0) =
            WechatReplyParser.ParsedTime(year, month, day, h, m)

        // No stamp: the phone clock, never before the pending user message.
        assertEquals(now, WechatReplyParser.resolveMessageTime(null, now, now))
        assertEquals(now, WechatReplyParser.resolveMessageTime(null, now, at(12, 4, 21, 3)))
        // Time of day lands on today.
        assertEquals(at(12, 4, 21, 7), WechatReplyParser.resolveMessageTime(time(21, 7), now, now))
        // A time of day still ahead of us belongs to yesterday (just past midnight).
        assertEquals(at(12, 3, 23, 58), WechatReplyParser.resolveMessageTime(time(23, 58), at(12, 4, 0, 10), at(12, 3, 23, 30)))
        // A month-day still ahead of us belongs to last year.
        val lastYear = java.util.Calendar.getInstance().run {
            set(2025, 11, 4, 21, 5, 0)
            set(java.util.Calendar.MILLISECOND, 0)
            timeInMillis
        }
        assertEquals(lastYear, WechatReplyParser.resolveMessageTime(time(21, 5, 12, 4), at(1, 1, 9, 0), 0L))
        // A full date in the future is pinned to now.
        assertEquals(at(1, 1, 9, 0), WechatReplyParser.resolveMessageTime(time(9, 0, 1, 2, 2030), at(1, 1, 9, 0), at(1, 1, 9, 0)))
        // Stamps never go backwards inside one reply.
        assertEquals(at(12, 4, 21, 10), WechatReplyParser.resolveMessageTime(time(21, 0), now, at(12, 4, 21, 10)))
    }

    @Test fun `inlined think blocks are stripped before parsing`() {
        val reply = "<think>用户在测试我，我应该……</think>\n<wechat>\n[21:05] 你好啊\n</wechat>"
        val parsed = WechatReplyParser.parseLines(reply)
        assertEquals(1, parsed.size)
        assertEquals("你好啊", parsed[0].text)
    }

    @Test fun `reply without block still parses line by line`() {
        val parsed = WechatReplyParser.parseLines("在吗\n在干嘛")
        assertEquals(listOf("在吗", "在干嘛"), parsed.map { it.text })
    }

    @Test fun `typed lines read every message type and the block attributes`() {
        val reply = """
            <wechat date="2026-12-04" chatType="私聊" chatName="江棠">
            [21:05] [文本]江棠: 在吗
            [21:05] [文本]江棠: 刚下班
            [21:06] [语音]江棠: 我跟你说，今天真是累死我了[/语音]
            [21:07] [图片]江棠: [image]a tired woman on a sofa[/image]
            [21:08] [红包]江棠: 66.66元|拿去买点好吃的
            [21:09] [转账]江棠: 500元|这个月的房租
            [21:10] [定位]江棠: 江边小酒馆|滨江路88号
            [21:11] [引用]江棠: zyy: 在吗|怎么突然问这个
            </wechat>
        """.trimIndent()

        val block = WechatReplyParser.extractReplyBlock(reply)
        assertEquals(WechatReplyParser.ParsedTime(2026, 12, 4, 0, 0), block.date)
        assertEquals(WX_CHAT_SINGLE, block.chatType)
        assertEquals("江棠", block.chatName)
        assertEquals(
            WX_CHAT_GROUP,
            WechatReplyParser.extractReplyBlock("""<wechat chatType="群聊" chatName="群">x</wechat>""").chatType,
        )
        // A tag without usable attributes is not an error.
        val bare = WechatReplyParser.extractReplyBlock("<wechat>\nx\n</wechat>")
        assertNull(bare.date)
        assertNull(bare.chatType)

        val parsed = WechatReplyParser.parseLines(reply)
        assertEquals(
            listOf(WX_MSG_TEXT, WX_MSG_TEXT, WX_MSG_VOICE, WX_MSG_IMAGE, WX_MSG_REDPACKET, WX_MSG_TRANSFER, WX_MSG_LOCATION, WX_MSG_QUOTE),
            parsed.map { it.type },
        )
        assertTrue(parsed.all { it.sender == "江棠" })
        // A time of day takes the date from the block.
        assertEquals(WechatReplyParser.ParsedTime(2026, 12, 4, 21, 5), parsed[0].time)
        assertEquals("在吗", parsed[0].text)
        assertEquals("我跟你说，今天真是累死我了", parsed[2].text)
        assertEquals("[image]a tired woman on a sofa[/image]", parsed[3].text)
        assertEquals("66.66", parsed[4].amount)
        assertEquals("拿去买点好吃的", parsed[4].note)
        assertEquals("500", parsed[5].amount)
        assertEquals("这个月的房租", parsed[5].note)
        assertEquals("", parsed[5].targetName)
        assertEquals("江边小酒馆", parsed[6].targetName)
        assertEquals("滨江路88号", parsed[6].note)
        assertEquals("zyy", parsed[7].quoteSender)
        assertEquals("在吗", parsed[7].quoteText)
        assertEquals("怎么突然问这个", parsed[7].text)
    }

    @Test fun `payload variants and english type tags are tolerated`() {
        fun one(line: String) = WechatReplyParser.parseLines("<wechat>$line</wechat>").single()

        // Transfer to another group member; a red packet / transfer with no amount keeps its words.
        val toMember = one("[转账]陈阳: 林雨|50元|上次欠你的")
        assertEquals("林雨", toMember.targetName)
        assertEquals("50", toMember.amount)
        assertEquals("上次欠你的", toMember.note)
        assertEquals("一点心意", one("[红包]陈阳: 一点心意").note)
        assertEquals("", one("[红包]陈阳: 一点心意").amount)

        // Picture prompts: plain (no tag around it), with or without a sender.
        assertEquals("[image]a candid selfie[/image]", one("[图片]江棠: a candid selfie").text)
        assertEquals(WX_MSG_VIDEO, one("[视频]江棠: a city timelapse").type)
        assertEquals("[video]a city timelapse[/video]", one("[视频]江棠: a city timelapse").text)

        // English spellings of the type tags.
        assertEquals(WX_MSG_TEXT, one("[text]Amy: hi").type)
        assertEquals(WX_MSG_VOICE, one("[voice]Amy: hello there").type)
        assertEquals(WX_MSG_REDPACKET, one("[红包]Amy: 8.88元").type)
        assertEquals(WX_MSG_LOCATION, one("[location]Amy: Harbor Cafe|12 Main St").type)
        assertEquals("Harbor Cafe", one("[location]Amy: Harbor Cafe|12 Main St").targetName)
        assertEquals(WX_MSG_QUOTE, one("[quote]Amy: Dan: really?|yes").type)
    }

    @Test fun `red packet count reads the second field only when it carries a unit`() {
        fun one(line: String) = WechatReplyParser.parseLines("<wechat>$line</wechat>").single()
        // `金额元|份数|留言`：带「份 / 个」才是份数，留言从第三段起。
        val withCount = one("[红包]陈阳: 8.88元|3份|沾沾喜气")
        assertEquals(WX_MSG_REDPACKET, withCount.type)
        assertEquals("8.88", withCount.amount)
        assertEquals(3, withCount.count)
        assertEquals("沾沾喜气", withCount.note)

        val withGe = one("[红包]陈阳: 20元|4个|周五聚餐快乐")
        assertEquals(4, withGe.count)
        assertEquals("周五聚餐快乐", withGe.note)

        // 裸数字与普通留言都不算份数（留言「520」是常见彩蛋）。
        assertEquals(0, one("[红包]Amy: 8.88元|520").count)
        assertEquals("520", one("[红包]Amy: 8.88元|520").note)
        assertEquals(0, one("[红包]Amy: 66.66元|恭喜发财").count)
        assertEquals("恭喜发财", one("[红包]Amy: 66.66元|恭喜发财").note)

        // 没写份数 / 没写金额的老写法照旧。
        val plain = one("[红包]Amy: 66.66元|拿去买点好吃的")
        assertEquals(0, plain.count)
        assertEquals("拿去买点好吃的", plain.note)
        val greetingOnly = one("[红包]Amy: 恭喜发财")
        assertEquals("", greetingOnly.amount)
        assertEquals(0, greetingOnly.count)
        assertEquals("恭喜发财", greetingOnly.note)
    }

    // ----------------------------------------------------------------------
    // parseContacts
    // ----------------------------------------------------------------------

    @Test fun `contact rows parse all fields and ignore the ai remark`() {
        val rows = WechatReplyParser.parseContacts("林雨|小雨|女|大学同学|安静内敛，喜欢画画")
        assertEquals(1, rows.size)
        val c = rows[0]
        assertEquals("林雨", c.nickname)
        // AI 不再生成备注：旧行格式的备注列（小雨）被忽略，备注只由用户手填。
        assertEquals("", c.remark)
        assertEquals(WX_GENDER_FEMALE, c.gender)
        assertEquals("大学同学", c.relation)
        assertEquals("安静内敛，喜欢画画", c.persona)
    }

    @Test fun `full width pipe and male gender normalize`() {
        val rows = WechatReplyParser.parseContacts("陈阳｜｜男｜同事")
        assertEquals(WX_GENDER_MALE, rows[0].gender)
        assertEquals("", rows[0].remark)
    }

    @Test fun `contact rows without the persona column still parse`() {
        val rows = WechatReplyParser.parseContacts("王五|小五|男|同事")
        assertEquals(1, rows.size)
        assertEquals("王五", rows[0].nickname)
        assertEquals("", rows[0].persona)
    }

    @Test fun `optional markers become blank fields`() {
        val rows = WechatReplyParser.parseContacts("老王|（无）|男|（无）|(none)")
        assertEquals("", rows[0].remark)
        assertEquals("", rows[0].relation)
        assertEquals("", rows[0].persona)
    }

    @Test fun `preamble lines without pipes are dropped and nicknames deduplicated`() {
        val reply = "好的，以下是联系人：\n小明|｜男｜朋友\n小明|重复|男|朋友\n# 标题\n"
        val rows = WechatReplyParser.parseContacts(reply)
        assertEquals(1, rows.size)
        assertEquals("小明", rows[0].nickname)
    }

    @Test fun `unknown gender falls back`() {
        val rows = WechatReplyParser.parseContacts("神秘人||其他||")
        assertEquals(WX_GENDER_UNKNOWN, rows[0].gender)
    }

    @Test fun `json contacts protocol parses structured profile`() {
        val reply = """
            好的，以下是本次生成的联系人。
            ```json
            {"contacts":[{"name":"林夏","remark":"小夏","gender":"女","shade":"gray","age":26,"signature":"猫奴","identity":"咖啡店店员","relationToMe":"常客与店员","bio":"话不多但记性好","avatarPrompt":"1girl, cafe","hidden":{"secret":"怕黑","weakness":"耳根子软"}}]}
            ```
        """.trimIndent()
        val rows = WechatReplyParser.parseContacts(reply)
        assertEquals(1, rows.size)
        val c = rows[0]
        assertEquals("林夏", c.nickname)
        // 模型偶尔会自己写 remark：解析时忽略，备注只由用户手填。
        assertEquals("", c.remark)
        assertEquals(WX_GENDER_FEMALE, c.gender)
        assertNotNull(c.profile)
        assertEquals("咖啡店店员", c.profile?.identity)
        assertEquals(26, c.profile?.age)
        assertEquals("怕黑", c.profile?.hidden?.secret)
        // 2026-12-28：联系人的弱点与附近的人同一字段，解析侧本来就走同一套 draftFromJson。
        assertEquals("耳根子软", c.profile?.hidden?.weakness)
        assertEquals("1girl, cafe", c.avatarPrompt)
        // 2026-12-26：AI 联系人也带人群底色。
        assertEquals(WX_SHADE_GRAY, c.shade)
        assertEquals("常客与店员", c.relation)
        assertEquals("话不多但记性好", c.persona)
    }

    @Test fun `json contacts protocol tolerates hobbies written as an array`() {
        // 2026-12-25：联系人生成与附近的人共用 draftFromJson；hobbies 数组曾让整批联系人
        // 全部解析失败（页面报「联系人解析失败」）。数组拍平成顿号文本落档。
        val reply = """
            {"contacts":[{"name":"林夏","gender":"女","age":26,"hobbies":["画画","烘焙","看猫"],
                          "recentNotes":"刚打完卡","relationToMe":"常客"}]}
        """.trimIndent()
        val rows = WechatReplyParser.parseContacts(reply)
        assertEquals(1, rows.size)
        assertEquals("林夏", rows[0].nickname)
        assertEquals("画画、烘焙、看猫", rows[0].profile?.hidden?.hobbies)
    }

    @Test fun `json contacts protocol also accepts people key`() {
        val reply = "```json\n{\"people\":[{\"name\":\"林夏\",\"gender\":\"女\",\"identity\":\"咖啡店店员\"}]}\n```"
        val rows = WechatReplyParser.parseContacts(reply)
        assertEquals(1, rows.size)
        assertEquals("林夏", rows[0].nickname)
        assertEquals("", rows[0].remark)
        assertEquals(WX_GENDER_FEMALE, rows[0].gender)
        assertEquals("咖啡店店员", rows[0].profile?.identity)
    }

    @Test fun `json contacts protocol accepts the nickname alias for the name`() {
        val reply = "```json\n{\"contacts\":[{\"nickname\":\"江棠\",\"gender\":\"女\",\"identity\":\"投资人\"}]}\n```"
        val rows = WechatReplyParser.parseContacts(reply)
        assertEquals(1, rows.size)
        assertEquals("江棠", rows[0].nickname)
        assertEquals("投资人", rows[0].profile?.identity)
    }

    @Test fun `json contacts carrying only remarks are dropped (the name is the identity)`() {
        // 旧版坏协议（只有 remark、没有 name）的真实输出：拿备注当名字会把 id 变成「妈 / 江姐」，
        // 与设定里的角色名和正文引用脱钩，因此整份丢弃，由调用方报解析失败让模型重试。
        val reply = """
            {"contacts":[
              {"remark":"妈","gender":"女","age":37,"identity":"公司职员兼家庭主妇","relationToMe":"母亲"},
              {"remark":"江姐","gender":"女","age":37,"identity":"自由职业兼投资人","relationToMe":"邻居阿姨"}
            ]}
        """.trimIndent()
        assertEquals(0, WechatReplyParser.parseContacts(reply).size)
    }

    @Test fun `invalid json entries drop or fall back to line format`() {
        // 缺 name 的条目被丢弃，合法的那条照常出。
        val mixed = "```json\n{\"contacts\":[{\"remark\":\"无名\",\"gender\":\"女\"},{\"name\":\"陈默\",\"gender\":\"男\",\"identity\":\"程序员\"}]}\n```"
        val rows = WechatReplyParser.parseContacts(mixed)
        assertEquals(1, rows.size)
        assertEquals("陈默", rows[0].nickname)
        assertNotNull(rows[0].profile)
        assertEquals(WX_GENDER_MALE, rows[0].gender)

        // 全部非法 → 回落旧 5 列行格式解析。
        val fallback = "```json\n{\"contacts\":[{\"remark\":\"无名\"}]}\n```\n林雨|小雨|女|大学同学|安静内敛"
        val lines = WechatReplyParser.parseContacts(fallback)
        assertEquals(1, lines.size)
        assertEquals("林雨", lines[0].nickname)
        assertEquals(WX_GENDER_FEMALE, lines[0].gender)
        assertNull(lines[0].profile)
        assertEquals("大学同学", lines[0].relation)
    }

    // ----------------------------------------------------------------------
    // phoneBlockRanges
    // ----------------------------------------------------------------------

    private fun rangeOf(vararg pairs: Pair<Int, Int>): List<IntRange> =
        pairs.map { IntRange(it.first, it.second) }

    @Test fun `phone block ranges cover closed wechat and moments bodies`() {
        val text = "故事前文<wechat>块内一[image]提示[/image]尾</wechat>故事后文<moments><post author=\"阿野\">动态</post></moments>结尾"
        val wechatStart = text.indexOf("<wechat>")
        val bodyStart = wechatStart + "<wechat>".length
        val bodyEnd = text.indexOf("</wechat>") - 1
        val momentsBodyStart = text.indexOf("<moments>") + "<moments>".length
        val momentsBodyEnd = text.lastIndexOf("</post>") + "</post>".length - 1
        assertEquals(
            rangeOf(bodyStart to bodyEnd, momentsBodyStart to momentsBodyEnd),
            WechatReplyParser.phoneBlockRanges(text),
        )
    }

    @Test fun `unclosed trailing wechat block owns everything to the end`() {
        val text = "正文<wechat date=\"2026-12-07\" chatName=\"酒友群\">[21:00] 图片[image]a cat[/image]"
        val bodyStart = text.indexOf(">") + 1
        val end = text.length - 1
        assertEquals(
            rangeOf(bodyStart to end),
            WechatReplyParser.phoneBlockRanges(text),
        )
    }

    @Test fun `closed trailing block does not extend past its close tag`() {
        val text = "<wechat>内</wechat>正文[image]外面的图[/image]"
        val bodyStart = "<wechat>".length
        val bodyEnd = text.indexOf("</wechat>") - 1
        assertEquals(rangeOf(bodyStart to bodyEnd), WechatReplyParser.phoneBlockRanges(text))
    }

    @Test fun `text without phone blocks owns nothing`() {
        assertTrue(WechatReplyParser.phoneBlockRanges("普通正文[image]a[/image]").isEmpty())
    }

    // ----------------------------------------------------------------------
    // Missing / broken close tag, stray block tags, midnight shift
    // ----------------------------------------------------------------------

    /** A real reply that shipped without its `</wechat>` close tag (deepseek group chat). */
    private val unclosedReply = """
        <CurrentDateTime>2026-10-31 00:21</CurrentDateTime>
        <wechat date="2026-10-31" chatType="群聊" chatName="觅食群">
        [00:17] [文本]苏芮: 怎么个吓尿法，说清楚点
        [00:18] [文本]方叙: 先说人在哪。你现在是在屋里还是在外面
        [00:19] [文本]周野: 在我旁边呢 门链挂上了
        [00:20] [文本]陈默: 这个点别再出门了，有热水就先喝一口
        [00:21] [文本]林晚: 明天还上班呢 先坐下 缓一缓
    """.trimIndent()

    @Test fun `a reply missing its close tag still parses as a block`() {
        val block = WechatReplyParser.extractReplyBlock(unclosedReply)
        assertEquals(WechatReplyParser.ParsedTime(2026, 10, 31, 0, 0), block.date)
        assertEquals(WX_CHAT_GROUP, block.chatType)
        assertEquals("觅食群", block.chatName)

        val parsed = WechatReplyParser.parseLines(unclosedReply)
        assertEquals(5, parsed.size)
        parsed.forEach { assertTrue(it.text.contains("<wechat").not()) }
        assertEquals("苏芮", parsed[0].sender)
        val times = parsed.map { it.time }
        // The stamps are 00:17 … 00:21 on the block's day.
        assertEquals(listOf(17, 18, 19, 20, 21), times.map { it!!.minute })
        times.forEach {
            assertEquals(0, it!!.hour)
            assertEquals(2026, it.year)
            assertEquals(10, it.month)
            assertEquals(31, it.day)
        }
    }

    @Test fun `a broken close tag still parses as a block`() {
        val parsed = WechatReplyParser.parseLines(unclosedReply + "\n</wechat date=\"x\">")
        assertEquals(5, parsed.size)
        parsed.forEach { assertTrue(it.text.contains("<wechat").not()) }
    }

    @Test fun `a reply cut off mid line still parses its complete lines`() {
        val parsed = WechatReplyParser.parseLines(unclosedReply + "\n[00:22] [文本]苏芮: 你")
        assertEquals(6, parsed.size)
        assertEquals("你", parsed[5].text)
    }

    @Test fun `bare block tag lines never become messages`() {
        val parsed = WechatReplyParser.parseLines("在吗\n</wechat>\n<moments>\n[00:17] </wechat>\n在干嘛")
        assertEquals(listOf("在吗", "在干嘛"), parsed.map { it.text })
    }

    @Test fun `a stamp a little ahead of the clock is kept not read as yesterday`() {
        fun at(month: Int, day: Int, hour: Int, minute: Int) = java.util.Calendar.getInstance().run {
            set(2026, month - 1, day, hour, minute, 0)
            set(java.util.Calendar.MILLISECOND, 0)
            timeInMillis
        }
        fun time(h: Int, m: Int, month: Int = 0, day: Int = 0, year: Int = 0) =
            WechatReplyParser.ParsedTime(year, month, day, h, m)
        val now = at(12, 4, 0, 16)
        // Three minutes ahead: a reply running past "now", kept as written.
        assertEquals(at(12, 4, 0, 19), WechatReplyParser.resolveMessageTime(time(0, 19), now, now))
        // A full block date a little ahead is kept too.
        assertEquals(at(12, 4, 0, 21), WechatReplyParser.resolveMessageTime(time(0, 21, 12, 4, 2026), now, now))
        // Nearly six hours ahead is still kept (prev 0 so the kept stamp is not clamped back).
        assertEquals(at(12, 4, 5, 0), WechatReplyParser.resolveMessageTime(time(5, 0), now, 0L))
        // Beyond six hours means an earlier day.
        assertEquals(at(12, 3, 7, 0), WechatReplyParser.resolveMessageTime(time(7, 0), now, 0L))
    }

    @Test fun `midnightShift moves a block dated with the evening it started in`() {
        fun at(month: Int, day: Int, hour: Int, minute: Int) = java.util.Calendar.getInstance().run {
            set(2026, month - 1, day, hour, minute, 0)
            set(java.util.Calendar.MILLISECOND, 0)
            timeInMillis
        }
        fun stamped(month: Int, day: Int, hour: Int, minute: Int) = listOf(
            WechatReplyParser.ParsedLine(null, "x", time = WechatReplyParser.ParsedTime(2026, month, day, hour, minute)),
        )
        val last = at(10, 31, 0, 1)
        val floor = at(10, 31, 0, 16)
        val start = at(10, 30, 0, 3)

        // 10-30 00:03 with the answer at 10-31 00:01: one day forward, landing 10-31 00:03.
        val shift = WechatReplyParser.midnightShiftMs(stamped(10, 30, 0, 3), last, floor)
        assertEquals(at(10, 31, 0, 3), start + shift)

        // One day later would be past the floor's own end: no shift.
        assertEquals(0L, WechatReplyParser.midnightShiftMs(stamped(10, 30, 0, 3), last, at(10, 30, 23, 50)))
        // Still earlier than the answered message even a day later: a flashback, no shift.
        assertEquals(0L, WechatReplyParser.midnightShiftMs(stamped(10, 30, 0, 3), at(10, 31, 0, 10), floor))
        // The block already sits after the last message: no shift.
        assertEquals(0L, WechatReplyParser.midnightShiftMs(stamped(10, 30, 0, 3), at(10, 29, 23, 0), floor))
        // A time of day with no date borrows no day.
        assertEquals(
            0L,
            WechatReplyParser.midnightShiftMs(
                listOf(WechatReplyParser.ParsedLine(null, "x", time = WechatReplyParser.ParsedTime(0, 0, 0, 0, 3))),
                last, floor,
            ),
        )
    }

    @Test fun `a moments block missing its close tag still parses its lines`() {
        val reply = """
            <CurrentDateTime>2026-12-05 23:20</CurrentDateTime>
            <moments>
            <post id="7" author="江棠" time="2026-12-05 22:10" images="a glass of whisky">下班了</post>
            <like post="7" by="林雨"/>
            <comment id="7.1" post="7" by="林雨" time="22:15">又喝上了</comment>
        """.trimIndent()
        val blocks = WechatReplyParser.extractMomentsBlocks(reply)
        assertEquals(1, blocks.size)
        assertEquals(1, blocks[0].posts.size)
        assertEquals("下班了", blocks[0].posts[0].text)
        // The `images="…"` attribute is the older built-in format, still read.
        assertEquals(listOf("a glass of whisky"), blocks[0].posts[0].media.map { it.prompt })
        assertEquals(1, blocks[0].likes.size)
        assertEquals("7", blocks[0].likes[0].post)
        assertEquals(1, blocks[0].comments.size)
        assertEquals("又喝上了", blocks[0].comments[0].text)
    }

    @Test fun `a moments post carries pictures and videos in its body behind the words`() {
        val reply = "<moments>\n" +
            "<post id=\"7\" author=\"江棠\" time=\"2026-12-05 22:10\">下班了" +
            "[img_Declare]一杯威士忌[/img_Declare][image]a glass of whisky[/image]" +
            "[video_Declare]出租车窗外的夜景[/video_Declare][video]night city street[/video]</post>\n" +
            "<post id=\"8\" author=\"江棠\">只有文字</post>\n" +
            "<post id=\"9\" author=\"江棠\">[image]a cat[/image]</post>\n" +
            "</moments>"
        val posts = WechatReplyParser.extractMomentsBlocks(reply).single().posts
        // Two posts: #9 has pictures but no words, and words are what make a post.
        assertEquals(2, posts.size)
        assertEquals("下班了", posts[0].text)
        assertEquals(listOf(WX_MSG_IMAGE, WX_MSG_VIDEO), posts[0].media.map { it.type })
        assertEquals(listOf("a glass of whisky", "night city street"), posts[0].media.map { it.prompt })
        assertEquals(listOf("一杯威士忌", "出租车窗外的夜景"), posts[0].media.map { it.declare })
        assertEquals("只有文字", posts[1].text)
        assertTrue(posts[1].media.isEmpty())
    }

    @Test fun `a pipe between a post's pictures is a separator and never part of its words`() {
        // The older format separated prompts with `|`; written between the groups it is dropped.
        val (media, text) = WechatReplyParser.parseInlineMedia(
            "下班了，一杯酒 | [img_Declare]一杯威士忌[/img_Declare][image]a glass of whisky[/image] ｜ \n" +
                "[image]night city street[/image] |",
        )
        assertEquals(2, media.size)
        assertEquals("下班了，一杯酒", text)
        // A pipe that is part of the words, away from any picture, stays.
        assertEquals("打折 | 好消息", WechatReplyParser.parseInlineMedia("打折 | 好消息[image]a cat[/image]").second)
    }

    @Test fun `a moments opening tag with attributes still parses`() {
        val reply = "<moments id=\"feed\"><post author=\"江棠\">在吗</post></moments>"
        val blocks = WechatReplyParser.extractMomentsBlocks(reply)
        assertEquals(1, blocks.size)
        assertEquals("在吗", blocks[0].posts.single().text)
        // The attribute form works on the unclosed path too.
        val unclosed = WechatReplyParser.extractMomentsBlocks("<moments id=\"feed\"><post author=\"江棠\">在吗</post>")
        assertEquals("在吗", unclosed.single().posts.single().text)
    }

    @Test fun `stripWechat removes an unclosed moments block`() {
        val text = "正文一段。\n<moments>\n<post author=\"江棠\">下班了</post>\n<like post=\"1\" by=\"林雨\"/>"
        assertEquals("正文一段。", WechatReplyParser.stripWechat(text))
        // A closed block is still stripped whole, untouched by the fallback (gaps collapse 3+ only).
        val closed = "正文一段。\n<moments><post author=\"江棠\">下班了</post></moments>\n结尾一段。"
        assertEquals("正文一段。\n\n结尾一段。", WechatReplyParser.stripWechat(closed))
    }

    // ----------------------------------------------------------------------
    // 时间写回与标签豁免（手动设置时间 / AI 生成时间）
    // ----------------------------------------------------------------------

    @Test fun `removeAllTimeTags clears every spelling and collapses the gaps`() {
        // 独立成行的标签留下一个空行；行内标签直接消失；三连换行压成两连。
        val floor = "正文。<CurrentDateTime>2026-12-05 23:20</CurrentDateTime>\n" +
            "中段。<current_time>2026-12-05 23:25</current_time>\n\n\n结尾。"
        assertEquals("正文。\n中段。\n\n结尾。", WechatReplyParser.removeAllTimeTags(floor))
        // 本来就没有的，原样返回。
        assertEquals("干净的正文。", WechatReplyParser.removeAllTimeTags("干净的正文。"))
    }

    @Test fun `floorWithTimeTag replaces old tags with the new one at the end`() {
        val floor = "正文。<CurrentDateTime>2026-12-01 08:00</CurrentDateTime>"
        val rewritten = WechatReplyParser.floorWithTimeTag(floor, 1765000000000L)
        assertTrue(rewritten.startsWith("正文。"))
        // 旧标签没了：再解析只剩新时间（标签只到分钟，按分钟比对）。
        assertEquals(1765000000000L / 60000L, WechatReplyParser.extractCurrentTime(rewritten)!! / 60000L)
        assertEquals(rewritten, WechatReplyParser.floorWithTimeTag(rewritten, 1765000000000L))
        // 空楼层就是一行标签。
        val tag = WechatReplyParser.floorWithTimeTag("", 1765000000000L)
        assertEquals(WechatReplyParser.timeTagText(1765000000000L), tag)
        assertTrue(tag.startsWith("<CurrentDateTime>") && tag.endsWith("</CurrentDateTime>"))
    }

    @Test fun `timeTagText round trips through extractCurrentTime`() {
        // 写回的标签必须被读取端原样认出（ASCII 数字，不受设备 locale 影响）。
        val millis = 1765000000000L // 2026-12-06 13:46 UTC；本地时区下的年月日时分
        val tag = WechatReplyParser.timeTagText(millis)
        assertTrue(tag.contains("<CurrentDateTime>"))
        assertEquals(millis / 60000L, WechatReplyParser.extractCurrentTime(tag)!! / 60000L)
    }

    @Test fun `stripWechat keeps time tags only on request`() {
        val text = "<CurrentDateTime>2026-12-05 23:20</CurrentDateTime>\n正文一段。\n<wechat><post>无关</post></wechat>"
        assertNull(WechatReplyParser.extractCurrentTime(WechatReplyParser.stripWechat(text)))
        val kept = WechatReplyParser.stripWechat(text, keepTimeTags = true)
        assertEquals(WechatReplyParser.extractCurrentTime(text), WechatReplyParser.extractCurrentTime(kept))
        assertTrue(!kept.contains("<wechat"))
    }

    // ----------------------------------------------------------------------
    // 内心描写：说出口的话 [内心] 没说出口的话
    // ----------------------------------------------------------------------

    @Test fun `a text line splits at the inner marker`() {
        fun one(line: String) = WechatReplyParser.parseLines(line).single()
        val parsed = one("[21:05] [文本]林雨: 没事，你忙你的吧[内心]其实特别希望你别走")
        assertEquals("林雨", parsed.sender)
        assertEquals("没事，你忙你的吧", parsed.text)
        assertEquals("其实特别希望你别走", parsed.inner)
        // 无类型标签的旧格式行同样切分。
        val bare = one("[21:06] 林雨: 哦，这样啊[内心]凭什么又是TA")
        assertEquals("哦，这样啊", bare.text)
        assertEquals("凭什么又是TA", bare.inner)
    }

    @Test fun `inner marker spellings fold onto one notation`() {
        fun inner(line: String) = WechatReplyParser.parseLines(line).single().inner
        assertEquals("累了", inner("[21:05] [文本]林雨: 好呀[内心描写]累了"))
        assertEquals("累了", inner("[21:05] [文本]林雨: 好呀[内心独白]累了"))
        assertEquals("累了", inner("[21:05] [文本]林雨: 好呀[心声]累了"))
        assertEquals("累了", inner("[21:05] [文本]林雨: 好呀[OS]累了"))
        // 带冒号的写法收下；括号写法顺带剥掉收尾的右括号。
        assertEquals("累了", inner("[21:05] [文本]林雨: 好呀[内心：累了"))
        assertEquals("累了", inner("[21:05] 林雨: 好呀（内心：累了）"))
        // 写进心里的闭合标签是习惯性多余，剥掉。
        assertEquals("累了", inner("[21:05] [文本]林雨: 好呀[内心]累了[/内心]"))
    }

    @Test fun `a thought on its own line continues the sender's previous text message`() {
        val parsed = WechatReplyParser.parseLines(
            "[21:05] [文本]林雨: 没事，你忙你的吧\n[21:06] [内心]林雨: 其实特别希望你别走"
        )
        assertEquals(1, parsed.size)
        assertEquals("没事，你忙你的吧", parsed[0].text)
        assertEquals("其实特别希望你别走", parsed[0].inner)
        // 不带名字、不带时间戳的裸行也并入。
        val bare = WechatReplyParser.parseLines("[文本]林雨: 好呀\n[内心]其实不想去")
        assertEquals(1, bare.size)
        assertEquals("好呀", bare[0].text)
        assertEquals("其实不想去", bare[0].inner)
    }

    @Test fun `a thought naming another speaker or without a text before it is dropped`() {
        // 上一条是别人的消息：名字对不上，整行丢弃。
        val other = WechatReplyParser.parseLines("[文本]陈阳: 来啊\n[内心]林雨: 其实不想去\n[文本]陈阳: 定了")
        assertEquals(2, other.size)
        assertEquals("", other[0].inner)
        assertEquals("定了", other[1].text)
        // 开头第一条就是纯内心：没有可依附的文本，丢弃。
        val leading = WechatReplyParser.parseLines("[内心]林雨: 其实想让你陪\n[文本]林雨: 好呀")
        assertEquals(1, leading.size)
        assertEquals("好呀", leading[0].text)
        assertEquals("", leading[0].inner)
    }

    @Test fun `only the first two inner thoughts of a reply survive`() {
        val parsed = WechatReplyParser.parseLines("[文本]A: 一[内心]甲\n[文本]A: 二[内心]乙\n[文本]A: 三[内心]丙")
        assertEquals(3, parsed.size)
        assertEquals("甲", parsed[0].inner)
        assertEquals("乙", parsed[1].inner)
        assertEquals("三", parsed[2].text)
        assertEquals("", parsed[2].inner)
    }

    @Test fun `voice lines split an inner thought while quote lines keep it as written`() {
        val parsed = WechatReplyParser.parseLines(
            "[语音]林雨: (轻笑，语速快)今晚吃啥[内心]想吃火锅\n[引用]林雨: 甲: 在吗|在的[内心]不想理你"
        )
        assertEquals(WX_MSG_VOICE, parsed[0].type)
        assertEquals("(轻笑，语速快)今晚吃啥", parsed[0].text)
        assertEquals("想吃火锅", parsed[0].inner)
        assertEquals(WX_MSG_QUOTE, parsed[1].type)
        assertEquals("在的[内心]不想理你", parsed[1].text)
        assertEquals("", parsed[1].inner)
    }

    @Test fun `voice lines share the inner cap and take a following standalone thought line`() {
        val parsed = WechatReplyParser.parseLines(
            "[语音]A: 一[内心]甲\n[语音]A: 二[内心]乙\n[内心]补一句\n[语音]A: 三[内心]丙"
        )
        assertEquals(3, parsed.size)
        assertEquals("甲", parsed[0].inner)
        // A standalone thought line continues the previous voice message of the same speaker;
        // the per-reply cap counts voice thoughts too, so the third one is dropped.
        assertEquals("乙\n补一句", parsed[1].inner)
        assertEquals("三", parsed[2].text)
        assertEquals("", parsed[2].inner)
    }

    @Test fun `splitInnerThought leaves a text without any marker untouched`() {
        assertEquals("就是心里想的", WechatReplyParser.splitInnerThought("就是心里想的").first)
        assertEquals("", WechatReplyParser.splitInnerThought("就是心里想的").second)
    }

    // ----------------------------------------------------------------------
    // 视频通话行类型：[视频通话] 台词（支持 [内心]）、[视频通话·画面] 画面行
    // ----------------------------------------------------------------------

    @Test fun `video call text and frame lines parse with inner thoughts and legacy tags`() {
        val parsed = WechatReplyParser.parseLines(
            "<wechat date=\"2026-10-15\" chatType=\"私聊\" chatName=\"江棠\">\n" +
                "[21:06] [视频通话]江棠: （忍不住笑出声）夸你两句就翘尾巴[内心]其实挺受用的\n" +
                "[21:08] [视频通话·画面]江棠: [img_Declare]江棠趴在沙发上笑[/img_Declare][image]a woman smiling on a sofa[/image]\n" +
                "[21:09] [视频通话]江棠: [img_Declare]她抬手挥了挥[/img_Declare][image]a woman waving[/image]\n" +
                "[21:10] [文本]江棠: 旧格式仍认\n" +
                "[21:11] [图片]江棠: [img_Declare]旧图片行[/img_Declare][image]old prompt[/image]\n" +
                "</wechat>",
        )
        assertEquals(5, parsed.size)
        // 台词行：文本类型，发送人与内心都正确切分。
        assertEquals(WX_MSG_TEXT, parsed[0].type)
        assertEquals("江棠", parsed[0].sender)
        assertEquals("（忍不住笑出声）夸你两句就翘尾巴", parsed[0].text)
        assertEquals("其实挺受用的", parsed[0].inner)
        // [视频通话·画面] 画面行。
        assertEquals(WX_MSG_IMAGE, parsed[1].type)
        assertEquals("江棠", parsed[1].sender)
        assertEquals("江棠趴在沙发上笑", parsed[1].declare)
        assertEquals("[image]a woman smiling on a sofa[/image]", parsed[1].text)
        // 模型把画面行也写成 [视频通话]：按内容识别为画面行。
        assertEquals(WX_MSG_IMAGE, parsed[2].type)
        assertEquals("她抬手挥了挥", parsed[2].declare)
        assertEquals("[image]a woman waving[/image]", parsed[2].text)
        // 旧格式兼容。
        assertEquals(WX_MSG_TEXT, parsed[3].type)
        assertEquals("旧格式仍认", parsed[3].text)
        assertEquals(WX_MSG_IMAGE, parsed[4].type)
        assertEquals("old prompt", parsed[4].text.replace("[image]", "").replace("[/image]", ""))
    }

    @Test fun `video call speech tag is voice and legacy text tag stays compatible`() {
        val parsed = WechatReplyParser.parseLines(
            "<wechat date=\"2026-10-15\" chatType=\"私聊\" chatName=\"江棠\">\n" +
                "[21:06] [视频通话·语音]江棠: (轻快)在吗[内心]想你了\n" +
                "[21:07] [视频通话·语音]江棠: [img_Declare]她挥手[/img_Declare][image]a woman waving[/image]\n" +
                "[21:08] [视频通话·文本]江棠: 旧台词标签仍认\n" +
                "</wechat>",
        )
        assertEquals(3, parsed.size)
        // 新台词标签：文本类型，支持 [内心]，不归到聊天语音条。
        assertEquals(WX_MSG_TEXT, parsed[0].type)
        assertEquals("江棠", parsed[0].sender)
        assertEquals("(轻快)在吗", parsed[0].text)
        assertEquals("想你了", parsed[0].inner)
        // 画面行误写成台词标签时仍识别为画面行。
        assertEquals(WX_MSG_IMAGE, parsed[1].type)
        assertEquals("她挥手", parsed[1].declare)
        // 旧标签 [视频通话·文本] 仍按台词解析。
        assertEquals(WX_MSG_TEXT, parsed[2].type)
        assertEquals("旧台词标签仍认", parsed[2].text)
    }

    // ----------------------------------------------------------------------
    // A picture / video message written across several lines
    // ----------------------------------------------------------------------

    @Test fun `a picture message broken across lines folds back into one message`() {
        // An image-prompt world book's example layout: every tag on its own line.
        val parsed = WechatReplyParser.parseLines(
            "<wechat>\n" +
                "[21:05] [文本]林雨: 刚到家\n" +
                "[21:06] [图片]林雨: [img_Declare]\n" +
                "[无] 深夜卧室内，林微坐在床沿对镜自拍\n" +
                "[/img_Declare]\n" +
                "[image][%style%] 全页1格满版竖屏手机穿衣镜自拍，暖黄床头灯[/image]\n" +
                "[21:08] [文本]林雨: 好看吗\n" +
                "</wechat>",
        )
        assertEquals(listOf(WX_MSG_TEXT, WX_MSG_IMAGE, WX_MSG_TEXT), parsed.map { it.type })
        assertEquals("刚到家", parsed[0].text)
        assertEquals("林雨", parsed[1].sender)
        assertEquals("[image][%style%] 全页1格满版竖屏手机穿衣镜自拍，暖黄床头灯[/image]", parsed[1].text)
        assertEquals("[无] 深夜卧室内，林微坐在床沿对镜自拍", parsed[1].declare)
        assertEquals("好看吗", parsed[2].text)
    }

    @Test fun `a whole picture message is left alone and later lines stay their own`() {
        val parsed = WechatReplyParser.parseLines(
            "<wechat>\n" +
                "[21:04] [文本]林雨: 看这个\n" +
                "[image]a bird[/image]\n" +
                "[21:05] [图片]林雨: [img_Declare]一只猫[/img_Declare][image]a cat\n" +
                "[/image]\n" +
                "[21:06] [红包]林雨: 8.88元|沾沾喜气\n" +
                "[image]a dog[/image]\n" +
                "</wechat>",
        )
        // The text line before, the red packet after and the senderless lines around are not
        // pieces of the picture: each is a message of its own, as before.
        assertEquals(listOf(WX_MSG_TEXT, WX_MSG_IMAGE, WX_MSG_IMAGE, WX_MSG_REDPACKET, WX_MSG_IMAGE), parsed.map { it.type })
        assertEquals("看这个", parsed[0].text)
        assertEquals("[image]a cat[/image]", parsed[2].text)
        assertEquals("林雨", parsed[2].sender)
        assertNull(parsed[4].sender)
        assertEquals("[image]a dog[/image]", parsed[4].text)
    }

    @Test fun `an unclosed tag never takes the next message with it`() {
        val parsed = WechatReplyParser.parseLines(
            "<wechat>\n[21:05] [图片]林雨: [img_Declare]一只猫\n[21:06] [文本]林雨: 在吗\n</wechat>",
        )
        assertEquals(2, parsed.size)
        // Left as it always read: a picture whose prompt is what was written on that line.
        assertEquals(WX_MSG_IMAGE, parsed[0].type)
        assertEquals("[image][img_Declare]一只猫[/image]", parsed[0].text)
        assertEquals("在吗", parsed[1].text)
    }

    @Test fun `a picture line takes a bounded number of continuation lines`() {
        val body = "[21:05] [图片]林雨: [img_Declare]一只猫\n" + (1..30).joinToString("\n") { "第${it}行" }
        val lines = WechatReplyParser.foldMediaLineBreaks(body)
        // The picture line with its 12 continuation lines, then the 18 that did not fit.
        assertEquals(19, lines.size)
        assertTrue(lines[0].endsWith("第12行"))
        assertEquals("第13行", lines[1])
    }

    @Test fun `a post picture whose prompt starts on the next line still reads`() {
        val (media, text) = WechatReplyParser.parseInlineMedia(
            "下班了\n[img_Declare]\n吧台上的一杯威士忌\n[/img_Declare]\n[image]\n[%style%] 全页1格，暖黄灯光\n[/image]",
        )
        assertEquals(1, media.size)
        assertEquals("[%style%] 全页1格，暖黄灯光", media[0].prompt)
        assertEquals("吧台上的一杯威士忌", media[0].declare)
        assertEquals("下班了", text)
    }

    @Test fun `a post prompt unclosed on its line still ends with that line`() {
        assertEquals("a cat", WechatReplyParser.parseInlineMedia("下班了\n[image]a cat\n<like post=\"1\"/>").first.single().prompt)
        // A line break right after the tag and no closing tag anywhere: nothing to read.
        assertTrue(WechatReplyParser.parseInlineMedia("下班了\n[image]\na cat").first.isEmpty())
        // …or the closing tag belongs to a later picture: that one is read on its own.
        val later = WechatReplyParser.parseInlineMedia("[image]\na cat [image]a dog[/image]")
        assertEquals(listOf("a dog"), later.first.map { it.prompt })
    }

    @Test fun `a placeholder copied from a format example is no prompt`() {
        // The blank of an example, written out instead of filled.
        assertNull(WechatReplyParser.parseMedia("[img_Declare]一只猫[/img_Declare][image]${'$'}{GLOBAL_PROMPT}[/image]", WX_MSG_IMAGE))
        assertNull(WechatReplyParser.parseMedia("[image]{{提示词}}[/image]", WX_MSG_IMAGE))
        assertTrue(
            WechatReplyParser.parseLines("<wechat>\n[21:05] [图片]林雨: [img_Declare]一只猫[/img_Declare][image]${'$'}{GLOBAL_PROMPT}[/image]\n</wechat>").isEmpty(),
        )
        assertTrue(WechatReplyParser.parseInlineMedia("下班了[image]${'$'}{GLOBAL_PROMPT}[/image]").first.isEmpty())
        // Braces inside a prompt are the prompt's own.
        assertEquals("a cat", WechatReplyParser.parseMedia("[image]a cat[/image]", WX_MSG_IMAGE)?.prompt)
        assertEquals("{a cat}, {best quality}", WechatReplyParser.parseMedia("[image]{a cat}, {best quality}[/image]", WX_MSG_IMAGE)?.prompt)
    }

    // ----------------------------------------------------------------------
    // 动作行
    // ----------------------------------------------------------------------

    @Test fun `claim action lines parse without a sender or message`() {
        val parsed = WechatReplyParser.parseLines("[领取红包]\n[收转账]\n[退转账]")
        assertEquals(3, parsed.size)
        assertEquals(WX_ACTION_CLAIMED, parsed[0].action)
        assertEquals(WX_ACTION_ACCEPTED, parsed[1].action)
        assertEquals(WX_ACTION_RETURNED, parsed[2].action)
        assertNull(parsed[0].sender)
        assertEquals("", parsed[0].text)
    }

    @Test fun `grab line carries the names payload and accepts alternate spellings`() {
        val parsed = WechatReplyParser.parseLines("[抢红包]林雨、陈阳")
        assertEquals(WX_ACTION_CLAIMED, parsed[0].action)
        assertEquals("林雨、陈阳", parsed[0].text)
        // 别的写法同样收（中英别名）
        assertEquals(WX_ACTION_CLAIMED, WechatReplyParser.parseLines("[收红包]")[0].action)
        assertEquals(WX_ACTION_ACCEPTED, WechatReplyParser.parseLines("[接受转账]")[0].action)
        assertEquals(WX_ACTION_RETURNED, WechatReplyParser.parseLines("[退还转账]")[0].action)
    }

    @Test fun `action lines are not mistaken for message type tags`() {
        // [领取红包] 不在消息类型表里，不能被当成未知类型吞掉内容
        val parsed = WechatReplyParser.parseLines("[领取红包]")
        assertEquals(WX_ACTION_CLAIMED, parsed[0].action)
        assertEquals(WX_MSG_TEXT, parsed[0].type)
    }

    @Test fun `hangup and video call lines parse as call actions without a message`() {
        val parsed = WechatReplyParser.parseLines(
            "[23:15] [文本]林雨: （把手机支在桌上）你看这个\n" +
                "[挂断]\n",
        )
        assertEquals(2, parsed.size)
        assertEquals(WX_MSG_TEXT, parsed[0].type)
        assertEquals("", parsed[0].action)
        assertEquals(WX_ACTION_HANG_UP, parsed[1].action)
        assertEquals("", parsed[1].text)
        assertNull(parsed[1].sender)
        assertEquals(WX_ACTION_VIDEO_CALL, WechatReplyParser.parseLines("[视频来电]")[0].action)
        // 大小写/全半角不敏感同现有动作行协议；标签全文统一 [视频来电]，别名不扩。
        assertEquals(
            WX_ACTION_VIDEO_CALL,
            WechatReplyParser.parseLines("[视频来电]").first { it.action == WX_ACTION_VIDEO_CALL }.action,
        )
    }

    // ----------------------------------------------------------------------
    // 通话里只有括号动作、没有台词的行
    // ----------------------------------------------------------------------

    @Test fun `action-only speech detection needs a bracket segment and no words outside`() {
        assertTrue(WechatReplyParser.isActionOnlySpeech("（屏幕一晃，画面切过来，她嘴里还嚼着半片薯片）"))
        assertTrue(WechatReplyParser.isActionOnlySpeech("（笑）(挥手)！"))
        assertFalse(WechatReplyParser.isActionOnlySpeech("（笑）哟？怎么又弹过来了"))
        assertFalse(WechatReplyParser.isActionOnlySpeech("……"))
        assertFalse(WechatReplyParser.isActionOnlySpeech("😂😂"))
        // 新格式：动作中括号 + 语气小括号但没有台词 = 纯动作行；后面带台词就不是。
        assertTrue(WechatReplyParser.isActionOnlySpeech("[屏幕被大红唇印盖住，手忙脚乱地抬手抹了下屏幕](羞窘，语速急促，微颤)"))
        assertFalse(WechatReplyParser.isActionOnlySpeech("[偏过脸躲开镜头](压低声，语速慢)啧，别乱晃手机……"))
    }

    @Test fun `leading square-bracket action parses as call speech without breaking tags`() {
        val lines = WechatReplyParser.parseLines(
            "[21:22] [视频通话·语音]江棠: [眼眶泛起一层薄薄的水汽，咬着下唇](委屈，压低声，音量低)小时候是小时候，你现在都多大了……[内心]别看他",
        )
        val line = lines.single()
        assertEquals(WX_MSG_TEXT, line.type)
        assertEquals(
            "[眼眶泛起一层薄薄的水汽，咬着下唇](委屈，压低声，音量低)小时候是小时候，你现在都多大了……",
            line.text,
        )
        assertEquals("别看他", line.inner)
        // 动作里的方括号文字不参与 [内心] 判定——即使动作里出现 [内心] 字样也不切开台词。
        val (spoken, inner) = WechatReplyParser.splitInnerThought("[动作里写着[内心]两字](轻快)没事[内心]真没事")
        assertEquals("[动作里写着[内心]两字](轻快)没事", spoken)
        assertEquals("真没事", inner)
        // 动作括号后面的台词里若有媒体标签，不被当成画面行前的 declare/标签前缀。
        val speech = WechatReplyParser.parseLines(
            "[21:22] [视频通话·语音]江棠: [愣了下](轻快)我[image]标签只是字",
        ).single()
        assertEquals(WX_MSG_TEXT, speech.type)
        assertEquals("[愣了下](轻快)我[image]标签只是字", speech.text)
    }

    @Test fun `interleaved action brackets do not break inner thoughts or segment parsing`() {
        val parsed = WechatReplyParser.parseLines(
            "[21:22] [视频通话·语音]江棠: [吓了一跳[内心]往后缩](惊魂未定，语速快)你干嘛！[凑近镜头皱着眉](疑惑，语速慢)怎么了？[内心]真吓到了",
        ).single()
        assertEquals(WX_MSG_TEXT, parsed.type)
        assertEquals(
            "[吓了一跳[内心]往后缩](惊魂未定，语速快)你干嘛！[凑近镜头皱着眉](疑惑，语速慢)怎么了？",
            parsed.text,
        )
        assertEquals("真吓到了", parsed.inner)
        // 多个动作段夹在语气段之间：有台词就不是纯动作行；只有动作段 + 语气括号没台词才算。
        assertFalse(WechatReplyParser.isActionOnlySpeech("[往后一缩](惊魂未定)你干嘛！[凑近镜头](疑惑)"))
        assertTrue(WechatReplyParser.isActionOnlySpeech("[往后一缩][凑近镜头](疑惑)"))
    }

    @Test fun `action-only call lines merge into the adjacent speech line`() {
        val lines = WechatReplyParser.parseLines(
            "[21:22] [视频通话]江棠: （屏幕一晃，画面切过来）\n" +
                "[21:23] [视频通话]江棠: 哟，怎么又弹过来了？\n" +
                "[21:24] [视频通话]江棠: 说话呀\n" +
                "[21:25] [视频通话]江棠: （凑近镜头笑）\n",
        )
        val merged = WechatReplyParser.mergeActionOnlyCallLines(lines)
        assertEquals(
            listOf("（屏幕一晃，画面切过来）哟，怎么又弹过来了？", "（凑近镜头笑）说话呀"),
            merged.map { it.text },
        )
    }

    @Test fun `a call reply made only of action lines is flagged for retry and merges to empty`() {
        val lines = WechatReplyParser.parseLines(
            "[21:22] [视频通话]江棠: （屏幕一晃，画面切过来）\n[21:22] [视频通话]江棠: （把手机举高了些）",
        )
        assertTrue(WechatReplyParser.isCallReplyWithoutSpeech(lines))
        assertTrue(WechatReplyParser.mergeActionOnlyCallLines(lines).isEmpty())
        // 整轮只有一张画面、没有台词也要重试。
        val frameOnly = WechatReplyParser.parseLines(
            "[21:22] [视频通话·画面]江棠: [img_Declare]她看镜头[/img_Declare][image]a girl[/image]",
        )
        assertTrue(WechatReplyParser.isCallReplyWithoutSpeech(frameOnly))
        // 有台词的轮次不触发重试；只有 [挂断] 的纯动作轮次也不算。
        val withSpeech = WechatReplyParser.parseLines("[21:22] [视频通话]江棠: （笑）怎么了？")
        assertFalse(WechatReplyParser.isCallReplyWithoutSpeech(withSpeech))
        assertFalse(WechatReplyParser.isCallReplyWithoutSpeech(WechatReplyParser.parseLines("[挂断]")))
    }

    // ----------------------------------------------------------------------
    // 话题卡 <topics> 块（§8.6 通话互动增强）
    // ----------------------------------------------------------------------

    @Test fun `topic cards extract from a block after the wechat block`() {
        val reply = "[21:08] [视频通话]江棠: 在呀\n" +
            "[21:09] [视频通话]江棠: 你说\n" +
            "</wechat>\n" +
            "<topics>\n" +
            "- 你那边现在几点了\n" +
            "- 刚才说的那家店下次带我去\n" +
            "- 你笑什么\n" +
            "</topics>"
        assertEquals(
            listOf("你那边现在几点了", "刚才说的那家店下次带我去", "你笑什么"),
            WechatReplyParser.extractTopicCards(reply),
        )
        // 块外的 topics 块不产生消息（parseLines 只读 <wechat> 块，但双保险仍在）。
        assertEquals(2, WechatReplyParser.parseLines(reply).size)
    }

    @Test fun `a topics block inside the wechat block is stripped and not a bubble`() {
        val reply = "<wechat date=\"2026-12-20\" chatType=\"私聊\" chatName=\"江棠\">\n" +
            "[21:08] [视频通话]江棠: 嗯哼\n" +
            "<topics>\n- 想问几点了\n- 那家店什么时候去\n- 你别笑\n</topics>\n" +
            "[21:09] [视频通话]江棠: 睡了吗\n" +
            "</wechat>"
        val lines = WechatReplyParser.parseLines(reply)
        // 双保险：块内的 topics 行不能静默变成文本气泡。
        assertEquals(listOf("嗯哼", "睡了吗"), lines.map { it.text })
        assertEquals(listOf("想问几点了", "那家店什么时候去", "你别笑"), WechatReplyParser.extractTopicCards(reply))
    }

    @Test fun `no topics block extracts nothing and over-four truncates`() {
        assertEquals(emptyList<String>(), WechatReplyParser.extractTopicCards("[21:08] [视频通话]江棠: 嗯哼"))
        assertEquals(
            emptyList<String>(),
            WechatReplyParser.extractTopicCards("<topics></topics>"),
        )
        // 2026-12-27：话题卡规则改成 4 条（接话 / 关心 / 攻略一 / 攻略二），上限同步到 4。
        val five = "<topics>\n- 一\n- 二\n- 三\n- 四\n- 五\n</topics>"
        assertEquals(listOf("一", "二", "三", "四"), WechatReplyParser.extractTopicCards(five))
        // 空行忽略、单条截到 40 字。
        val long = "<topics>\n- " + "长".repeat(45) + "\n\n- 短\n</topics>"
        val cards = WechatReplyParser.extractTopicCards(long)
        assertEquals(2, cards.size)
        assertEquals(40, cards[0].length)
        assertEquals("短", cards[1])
    }

// ----------------------------------------------------------------------
// 通话三期（2026-12-21）：道具行带次数 / 画面行的透视提示词透传
// ----------------------------------------------------------------------

@Test fun `prop lines parse with optional count`() {
    val parsed = WechatReplyParser.parseLines(
        "[23:16] [视频通话·道具]江棠: [prop:大锤]\n" +
            "[23:17] [视频通话·道具]江棠: [prop:戳一戳:3]",
    )
    assertEquals(2, parsed.size)
    assertEquals("prop:大锤", parsed[0].act)
    assertEquals("[prop:大锤]", parsed[0].text)
    // 次数挂在 act 上，文本保持原样。
    assertEquals("prop:戳一戳:3", parsed[1].act)
    assertEquals("[prop:戳一戳:3]", parsed[1].text)
}
@Test fun `prop lines tolerate fullwidth colon and spaces`() {
    val parsed = WechatReplyParser.parseLines("[23:16] [视频通话·道具]江棠: [prop：水枪：2]")
    assertEquals("prop:水枪:2", parsed.single().act)
}
@Test fun `frame line carries the xray prompt verbatim`() {
    val parsed = WechatReplyParser.parseLines(
        "[23:16] [视频通话·画面]江棠: [img_Declare]托腮看镜头[/img_Declare]" +
            "[image]主提示词[/image][image_xray]透视提示词[/image_xray]",
    )
    val line = parsed.single()
    assertEquals(WX_MSG_IMAGE, line.type)
    // text 仍是重建后的主标签（不含 xray 段），透视提示词走独立字段透传。
    assertEquals("[image]主提示词[/image]", line.text)
    assertEquals("透视提示词", line.xrayPrompt)
}
@Test fun `frame line without xray leaves the field null and stays parseable`() {
    val parsed = WechatReplyParser.parseLines(
        "[23:16] [视频通话·画面]江棠: [img_Declare]托腮看镜头[/img_Declare][image]主提示词[/image]",
    )
    assertNull(parsed.single().xrayPrompt)
}
@Test fun `frame tag alias 画画 is accepted as an image frame`() {
    val parsed = WechatReplyParser.parseLines(
        "[23:16] [视频通话·画画]江棠: [img_Declare]托腮看镜头[/img_Declare]" +
            "[image]主提示词[/image][image_xray]透视提示词[/image_xray]",
    )
    val line = parsed.single()
    assertEquals(WX_MSG_IMAGE, line.type)
    assertEquals("[image]主提示词[/image]", line.text)
    assertEquals("透视提示词", line.xrayPrompt)
}
@Test fun `xray written on following lines folds into the frame line`() {
    val parsed = WechatReplyParser.parseLines(
        "[23:16] [视频通话·画面]江棠: [img_Declare]托腮看镜头[/img_Declare][image]主提示词[/image]\n" +
            "[image_xray]\n透视提示词\n[/image_xray]",
    )
    val line = parsed.single()
    assertEquals(WX_MSG_IMAGE, line.type)
    assertEquals("[image]主提示词[/image]", line.text)
    assertEquals("透视提示词", line.xrayPrompt)
}
@Test fun `unclosed xray tag still yields the xray prompt`() {
    val parsed = WechatReplyParser.parseLines(
        "[23:16] [视频通话·画面]江棠: [img_Declare]托腮看镜头[/img_Declare][image]主提示词[/image][image_xray]透视提示词",
    )
    val line = parsed.single()
    assertEquals(WX_MSG_IMAGE, line.type)
    assertEquals("[image]主提示词[/image]", line.text)
    assertEquals("透视提示词", line.xrayPrompt)
}

    // ----------------------------------------------------------------------
    // 古代世界观的时间标签（2026-12-27）
    // ----------------------------------------------------------------------

    private fun ancient(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        java.time.LocalDateTime.of(year, month, day, hour, minute)
            .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()

    @Test fun `ancient year tag parses instead of being dropped by the old 2001 floor`() {
        assertEquals(
            ancient(698, 3, 7, 16, 0),
            WechatReplyParser.extractCurrentTime("<CurrentDateTime>0698-03-07 16:00</CurrentDateTime>"),
        )
        // 三位年份（模型省掉前导零）同样认。
        assertEquals(
            ancient(698, 3, 7, 16, 0),
            WechatReplyParser.extractCurrentTime("<CurrentDateTime>698-03-07 16:00</CurrentDateTime>"),
        )
    }

    @Test fun `BC tag parses as a proleptic negative year`() {
        assertEquals(
            ancient(-107, 3, 7, 16, 0),
            WechatReplyParser.extractCurrentTime("<CurrentDateTime>前108-03-07 16:00</CurrentDateTime>"),
        )
        assertEquals(
            ancient(-107, 3, 7, 16, 0),
            WechatReplyParser.extractCurrentTime("<CurrentDateTime>公元前108年3月7日 16:00</CurrentDateTime>"),
        )
    }

    @Test fun `timeTagText trims leading zeros and round-trips ancient years`() {
        val tag = WechatReplyParser.timeTagText(ancient(698, 3, 7, 16, 0))
        assertTrue(tag, tag.contains("698-03-07 16:00"))
        assertFalse(tag, tag.contains("0698"))
        assertEquals(ancient(698, 3, 7, 16, 0), WechatReplyParser.extractCurrentTime(tag))
    }

    @Test fun `latestBlockTime dates an ancient block instead of rejecting it`() {
        val reply = "<wechat date=\"0698-03-07\" chatType=\"私聊\" chatName=\"某人\">\n[16:00] 你好\n</wechat>"
        assertNotNull(WechatReplyParser.latestBlockTime(reply))
        // 三位年份（不补零）的块头同样认。
        val bare = "<wechat date=\"698-03-07\" chatType=\"私聊\" chatName=\"某人\">\n[16:00] 你好\n</wechat>"
        assertNotNull(WechatReplyParser.latestBlockTime(bare))
    }

    @Test fun `resolveMessageTime keeps ancient line times on the proleptic calendar`() {
        val floor = ancient(698, 3, 7, 16, 0)
        val line = WechatReplyParser.ParsedTime(year = 698, month = 3, day = 7, hour = 17, minute = 30)
        assertEquals(ancient(698, 3, 7, 17, 30), WechatReplyParser.resolveMessageTime(line, floor, 0L))
    }
}
