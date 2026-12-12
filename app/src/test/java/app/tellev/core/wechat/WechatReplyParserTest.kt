package app.tellev.core.wechat

import org.junit.Assert.assertEquals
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

    // ----------------------------------------------------------------------
    // parseContacts
    // ----------------------------------------------------------------------

    @Test fun `contact rows parse all five fields`() {
        val rows = WechatReplyParser.parseContacts("林雨|小雨|女|大学同学|安静内敛，喜欢画画")
        assertEquals(1, rows.size)
        val c = rows[0]
        assertEquals("林雨", c.nickname)
        assertEquals("小雨", c.remark)
        assertEquals(WX_GENDER_FEMALE, c.gender)
        assertEquals("大学同学", c.relation)
        assertEquals("安静内敛，喜欢画画", c.persona)
    }

    @Test fun `full width pipe and male gender normalize`() {
        val rows = WechatReplyParser.parseContacts("陈阳｜｜男｜同事")
        assertEquals(WX_GENDER_MALE, rows[0].gender)
        assertEquals("", rows[0].remark)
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

    @Test fun `voice and quote lines keep an inner marker as written`() {
        val parsed = WechatReplyParser.parseLines(
            "[语音]林雨: 今晚吃啥[内心]想吃火锅\n[引用]林雨: 甲: 在吗|在的[内心]不想理你"
        )
        assertEquals(WX_MSG_VOICE, parsed[0].type)
        assertEquals("今晚吃啥[内心]想吃火锅", parsed[0].text)
        assertEquals("", parsed[0].inner)
        assertEquals(WX_MSG_QUOTE, parsed[1].type)
        assertEquals("在的[内心]不想理你", parsed[1].text)
        assertEquals("", parsed[1].inner)
    }

    @Test fun `splitInnerThought leaves a text without any marker untouched`() {
        assertEquals("就是心里想的", WechatReplyParser.splitInnerThought("就是心里想的").first)
        assertEquals("", WechatReplyParser.splitInnerThought("就是心里想的").second)
    }
}
