package app.tellev.core.wechat

import app.tellev.core.model.WorldBook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 世界书扫描（V3 §3）：视野指纹、提示词（更新已有 + 新增新增）与解析（去重 / 排除 / removed）。 */
class WechatNearbyScanTest {

    private fun book(entryCount: Int, name: String = "云梦泽设定集"): WorldBook = WorldBook(
        id = "b1",
        name = name,
        entries = (1..entryCount).map { index ->
            app.tellev.core.model.WorldBookEntry(
                id = "e$index",
                keys = listOf("条目$index"),
                content = "第 $index 条的正文内容",
                comment = if (index == 1) "林夏" else "",
            )
        },
    )

    @Test fun `fingerprint is stable ordered and changes with the view`() {
        assertEquals(WechatNearbyScan.fingerprint(listOf("a", "b")), WechatNearbyScan.fingerprint(listOf("b", "a")))
        assertNotEquals(WechatNearbyScan.fingerprint(listOf("a", "b")), WechatNearbyScan.fingerprint(listOf("a", "c")))
        assertEquals("", WechatNearbyScan.fingerprint(emptyList()))
    }

    @Test fun `prompt lists entries with ids, names and truncated content`() {
        val book = book(2)
        val prompt = WechatNearbyScan.buildPrompt(
            bookName = book.name,
            entries = book.entries.map { entry ->
                WechatNearbyScan.ScanEntry(entry.id, entry.comment.ifBlank { entry.keys.firstOrNull().orEmpty() }, entry.content)
            },
        ).joined()
        assertTrue(prompt.contains("云梦泽设定集"))
        assertTrue(prompt.contains("e1 ｜ 林夏 ｜"))
        assertTrue(prompt.contains("e2 ｜ 条目2 ｜"))
        assertTrue(prompt.contains("第 2 条的正文内容"))
        // V3 §3.3：排除句 + 完整 v2 输出协议。
        assertTrue(prompt.contains("用户/主角的设定条目不是附近的人，不要选"))
        assertTrue(prompt.contains("\"removed\""))
        assertTrue(prompt.contains("\"moments\""))
        assertTrue(prompt.contains("\"hidden\""))
        // 干净版：扫描协议不再教 shade、也不做人群筛。
        assertFalse(prompt.contains("\"shade\""))
        assertFalse(prompt.contains("人群底色"))
    }

    @Test fun `scan keeps all characters regardless of any shade value`() {
        val reply = """
            {"characters":[{"entryId":"e1","name":"林夏","shade":"gray"},
                           {"entryId":"e2","name":"陈默","shade":"dark"},
                           {"entryId":"e3","name":"周野","shade":"none"}],
             "removed":[]}
        """.trimIndent()
        // 世界书属于用户导入内容：解析不按 shade 丢弃，字段归一照旧。
        val parsed = WechatNearbyScan.parseReply(reply, validEntryIds = setOf("e1", "e2", "e3"))
        assertEquals(listOf("e1" to "林夏", "e2" to "陈默", "e3" to "周野"), parsed.characters.map { it.entryId to it.name })
        assertEquals("gray", parsed.characters[0].draft.shade)
        assertEquals("none", parsed.characters[2].draft.shade)
    }

    @Test fun `prompt lists initialized characters and contact lists to skip or link`() {
        val prompt = WechatNearbyScan.buildPrompt(
            bookName = "书",
            entries = listOf(WechatNearbyScan.ScanEntry("e1", "林夏", "正文")),
            initialized = listOf(WechatNearbyScan.KnownCharacter("e2", "陈默")),
            skipContactNames = listOf("林夏"),
            linkableContacts = listOf("周野"),
        ).joined()
        assertTrue(prompt.contains("【已在附近的人里、本次不要输出的角色】"))
        assertTrue(prompt.contains("- e2｜陈默"))
        assertTrue(prompt.contains("【已是联系人且已在附近档案中、本次不要输出的人物】"))
        assertTrue(prompt.contains("- 林夏"))
        assertTrue(prompt.contains("【现有联系人（尚无附近档案）】"))
        assertTrue(prompt.contains("- 周野"))
    }

    @Test fun `parse reply drops excluded entry ids`() {
        val reply = """
            {"characters":[{"entryId":"e1","name":"林夏"},{"entryId":"e2","name":"陈默"}],
             "removed":[]}
        """.trimIndent()
        val parsed = WechatNearbyScan.parseReply(
            reply,
            validEntryIds = setOf("e1", "e2"),
            excludedEntryIds = setOf("e1"),
        )
        assertEquals(listOf("e2" to "陈默"), parsed.characters.map { it.entryId to it.name })
    }

    @Test fun `entries load through the world book char budget like chat injection`() {
        // 2026-12-25：扫描不再有自己的截断 / 条数上限，条目行走 worldBookCharLimit 预算
        // （withinBudget：装不下的整条跳过，后面更小的条目继续装）。
        val entries = listOf(
            WechatNearbyScan.ScanEntry("e1", "林夏", "短条目"),
            WechatNearbyScan.ScanEntry("e2", "陈默", "大条目".repeat(300)),
            WechatNearbyScan.ScanEntry("e3", "周野", "更小的条目"),
        )
        val prompt = WechatNearbyScan.buildPrompt("书", entries, charBudget = 100).joined()
        assertTrue(prompt.contains("e1 ｜ 林夏 ｜ 短条目"))
        // 超预算的 e2 整条跳过（不截半截），预算剩余还能装下 e3。
        assertFalse(prompt.contains("e2"))
        assertTrue(prompt.contains("e3 ｜ 周野 ｜ 更小的条目"))
        // 预算不限时全部装载。
        val full = WechatNearbyScan.buildPrompt("书", entries, charBudget = 0).joined()
        assertTrue(full.contains("e1") && full.contains("e2") && full.contains("e3"))
    }

    @Test fun `oversized first entry is skipped whole not truncated`() {
        // fitCharBudget 的「首条独超截断」不适用扫描：半条角色转出来是残档。超大条目整条跳过，
        // 后面的条目照常装载。
        val entries = listOf(
            WechatNearbyScan.ScanEntry("big", "大家伙", "很长".repeat(200)),
            WechatNearbyScan.ScanEntry("small", "小条目", "内容"),
        )
        val loaded = WechatNearbyScan.withinBudget(entries, 50)
        assertEquals(listOf("small"), loaded.map { it.entryId })
        val prompt = WechatNearbyScan.buildPrompt("书", entries, charBudget = 50).joined()
        assertFalse(prompt.contains("大家伙"))
        assertTrue(prompt.contains("小条目"))
    }

    @Test fun `prompt leads with the character story and me context when given`() {
        val prompt = WechatNearbyScan.buildPrompt(
            "书",
            listOf(WechatNearbyScan.ScanEntry("e1", "林夏", "内容")),
            extraContext = "\n【世界观（角色卡）】\n都市背景\n\n【最近剧情（正文）】\n阿澄走进书店\n\n【我的身份】\n阿澈",
        ).joined()
        assertTrue(prompt.indexOf("【世界观（角色卡）】") < prompt.indexOf("【条目】"))
        assertTrue(prompt.contains("都市背景"))
        assertTrue(prompt.contains("阿澄走进书店"))
        assertTrue(prompt.contains("阿澈"))
        // 不给材料就不出这段（默认参数行为不变）。
        assertFalse(WechatNearbyScan.buildPrompt("书", emptyList()).joined().contains("【世界观（角色卡）】"))
    }

    @Test fun `parse reply keeps valid unique entry ids only`() {
        val reply = """
            {"characters":[{"entryId":"e1","name":"林夏"},
                          {"entryId":"e2","name":"陈默"},
                          {"entryId":"e2","name":"重复条目"},
                          {"entryId":"gone","name":"不在书里"},
                          {"entryId":"e3","name":""},
                          {"name":"缺 entryId"}],
             "removed":["e4","gone"]}
        """.trimIndent()
        val parsed = WechatNearbyScan.parseReply(reply, setOf("e1", "e2", "e3", "e4"))
        assertEquals(listOf("e1" to "林夏", "e2" to "陈默"), parsed.characters.map { it.entryId to it.name })
        assertEquals(listOf("e4"), parsed.removed)
    }

    @Test fun `parse reply carries the full v2 draft and moments`() {
        val reply = """
            {"characters":[{"entryId":"e1","name":"林夏","gender":"女","avatarPrompt":"a girl",
              "profile":{"signature":"晚安","identity":"咖啡师","hidden":{"jobReal":"老板","intent":"sales"}},
              "moments":[{"text":"开业啦","hoursAgo":3,"imagePrompt":"store","declare":"今日小店","location":"猫咖啡"}]}],
             "removed":[]}
        """.trimIndent()
        val draft = WechatNearbyScan.parseReply(reply, setOf("e1")).characters.single().draft
        assertEquals("女", draft.gender)
        assertEquals("咖啡师", draft.profile.identity)
        assertEquals("老板", draft.profile.hidden.jobReal)
        assertEquals("sales", draft.profile.hidden.intent)
        assertEquals("今日小店", draft.moments.single().declare)
    }

    @Test fun `parse reply dedupes same names and drops the excluded list`() {
        val reply = """
            {"characters":[{"entryId":"e1","name":"林夏"},
                          {"entryId":"e2","name":"林夏"},
                          {"entryId":"e3","name":"阿澈"},
                          {"entryId":"e4","name":"陈默"}],
             "removed":[]}
        """.trimIndent()
        val parsed = WechatNearbyScan.parseReply(reply, setOf("e1", "e2", "e3", "e4"), excludedNames = setOf("阿澈"))
        // 同名只留首个 entryId；用户 / 主角名整条丢弃。
        assertEquals(listOf("e1" to "林夏", "e4" to "陈默"), parsed.characters.map { it.entryId to it.name })
    }

    @Test fun `parse reply reports how many characters were dropped as already archived`() {
        // §2.5：因「已在档」丢弃的条数单独记（空结果文案据此区分「没角色」和「没新角色」）；
        // 三种丢弃各计一次：excludedEntryIds / excludedNames / 同名重复。entryId 非法不计。
        val reply = """
            {"characters":[{"entryId":"e1","name":"林夏"},
                          {"entryId":"e2","name":"陈默"},
                          {"entryId":"e3","name":"阿澈"},
                          {"entryId":"e4","name":"林夏"},
                          {"entryId":"gone","name":"不在书里"}],
             "removed":[]}
        """.trimIndent()
        val parsed = WechatNearbyScan.parseReply(
            reply,
            setOf("e1", "e2", "e3", "e4"),
            excludedNames = setOf("阿澈"),
            excludedEntryIds = setOf("e2"),
        )
        assertEquals(listOf("e1" to "林夏"), parsed.characters.map { it.entryId to it.name })
        assertEquals(3, parsed.duplicates)
    }

    @Test fun `parse reply survives fences and accepts a bare array`() {
        val parsed = WechatNearbyScan.parseReply(
            "```json\n[{\"entryId\":\"e1\",\"name\":\"林夏\"}]\n```",
            setOf("e1"),
        )
        assertEquals("林夏", parsed.characters.single().name)
        assertTrue(WechatNearbyScan.parseReply("我找不到角色。", setOf("e1")).characters.isEmpty())
        assertTrue(WechatNearbyScan.parseReply("", setOf("e1")).characters.isEmpty())
    }

    @Test fun `macro placeholder entries are not characters`() {
        val reply = """
            {"characters":[{"entryId":"e1","name":"{{user}}"},
                          {"entryId":"e2","name":"{{char}}"},
                          {"entryId":"e3","name":"林夏"},
                          {"entryId":"e4","name":"自述{ {user} }的我"}]}
        """.trimIndent()
        val parsed = WechatNearbyScan.parseReply(reply, setOf("e1", "e2", "e3", "e4"))
        // e1/e2 是宏占位整条丢弃；e4 的花括号被空格隔开、不是宏，照常保留。
        assertEquals(listOf("e3" to "林夏", "e4" to "自述{ {user} }的我"), parsed.characters.map { it.entryId to it.name })
    }

    @Test fun `entry title tags are stripped from character names`() {
        assertEquals("林芝夏", WechatNearbyScan.cleanCharacterName("林芝夏/深度"))
        assertEquals("林芝夏", WechatNearbyScan.cleanCharacterName("林芝夏/深度4"))
        assertEquals("林芝夏", WechatNearbyScan.cleanCharacterName("林芝夏｜关键词"))
        assertEquals("林芝夏", WechatNearbyScan.cleanCharacterName("【林芝夏】（附注）"))
        assertEquals("艾米莉·王", WechatNearbyScan.cleanCharacterName("艾米莉·王"))
        val parsed = WechatNearbyScan.parseReply(
            """{"characters":[{"entryId":"e1","name":"林芝夏/深度"}],"removed":[]}""",
            setOf("e1"),
        )
        assertEquals("林芝夏", parsed.characters.single().name)
    }

    @Test fun `scan prompt carries the avatar format rule and global image rule note`() {
        // V5 §5.1/§5.2：头像写法跟随「生成结果写法」设置；请求头部带 ${'$'}{GLOBAL_PROMPT} 生图规则引导。
        val zh = WechatNearbyScan.buildPrompt("书", entries1(), avatarFormat = WX_AVATAR_FORMAT_ZH).joined()
        assertTrue(zh.contains("中文自然语言描述"))
        assertTrue(zh.contains("\${GLOBAL_PROMPT} 是交给生图端的提示词"))
        assertTrue(zh.contains("书里的设定条目里有生图规则时"))
        val tags = WechatNearbyScan.buildPrompt("书", entries1()).joined()
        assertTrue(tags.contains("danbooru 风格标签"))
    }

    @Test fun `scan prompt and parsing follow the media tier`() {
        // 2026-12-25 拍板 #1：文字版协议不出现媒体字段，解析把多给的置空；视频版要 videoPrompt。
        val text = WechatNearbyScan.buildPrompt("书", entries1(), mediaTier = WX_TIER_TEXT).joined()
        assertFalse(text.contains("avatarPrompt"))
        assertFalse(text.contains("imagePrompt"))
        assertFalse(text.contains("videoPrompt"))
        val video = WechatNearbyScan.buildPrompt("书", entries1(), mediaTier = WX_TIER_VIDEO).joined()
        assertTrue(video.contains("avatarPrompt"))
        assertTrue(video.contains("videoPrompt"))
        assertFalse(video.contains("imagePrompt"))
        val reply = """
            {"characters":[{"entryId":"e1","name":"林夏","avatarPrompt":"1girl",
                "moments":[{"text":"下山","hoursAgo":"3","imagePrompt":"mountain","videoPrompt":"cliff"}]}],
             "removed":[]}
        """.trimIndent()
        val textParsed = WechatNearbyScan.parseReply(reply, setOf("e1"), mediaTier = WX_TIER_TEXT)
        assertEquals("", textParsed.characters.single().draft.avatarPrompt)
        assertTrue(textParsed.characters.single().draft.moments.all { it.imagePrompt.isEmpty() })
        val videoParsed = WechatNearbyScan.parseReply(reply, setOf("e1"), mediaTier = WX_TIER_VIDEO)
        assertEquals("1girl", videoParsed.characters.single().draft.avatarPrompt)
        assertEquals("cliff", videoParsed.characters.single().draft.moments.single().imagePrompt)
        val imageParsed = WechatNearbyScan.parseReply(reply, setOf("e1"), mediaTier = WX_TIER_IMAGE)
        assertEquals("mountain", imageParsed.characters.single().draft.moments.single().imagePrompt)
    }

    @Test fun `scan entries strip scripts expand macros and drop script-only entries`() {
        // 材料 fix 2026-12-27：先剥脚本再宏展开（与 buildWorldText 同序）；剥空的条目
        // （纯脚本）整条丢弃，不进请求、不占预算、不进指纹。
        val entries = listOf(
            app.tellev.core.model.WorldBookEntry(id = "e1", keys = listOf("林夏"), content = "咖啡师<% if (x) { %>的日常<% } %>"),
            app.tellev.core.model.WorldBookEntry(id = "e2", keys = listOf("纯脚本"), content = "<%= render_something() %>"),
            app.tellev.core.model.WorldBookEntry(id = "e3", keys = listOf("阿澈"), content = "你好{{user}}", comment = "主角朋友"),
        )
        // 去脚本开：e2 丢弃，其余剥脚本 + 宏展开。
        val stripped = WechatNearbyScan.scanEntriesOf(entries, stripScripts = true, expand = { it.replace("{{user}}", "阿澈") })
        assertEquals(listOf("e1", "e3"), stripped.map { it.entryId })
        assertEquals("咖啡师的日常", stripped[0].content)
        assertEquals("你好阿澈", stripped[1].content)
        assertEquals("主角朋友", stripped[1].name)
        // 去脚本关：脚本原文照发（不因开关关而丢条目），纯脚本条目也保留。
        val raw = WechatNearbyScan.scanEntriesOf(entries, stripScripts = false)
        assertEquals(listOf("e1", "e2", "e3"), raw.map { it.entryId })
        assertTrue(raw[1].content.contains("render_something"))
        // 不传 expand 时宏原样保留。
        assertEquals("你好{{user}}", WechatNearbyScan.scanEntriesOf(entries, stripScripts = true)[1].content)
    }

    @Test fun `view entry ids match the scan entry filter for the dirty check`() {
        // 脏检查与扫描落档的指纹必须对同一批条目算：剥空条目两边都不算。
        val entries = listOf(
            app.tellev.core.model.WorldBookEntry(id = "e1", keys = listOf("林夏"), content = "正文"),
            app.tellev.core.model.WorldBookEntry(id = "e2", keys = listOf("纯脚本"), content = "<%= x %>"),
        )
        assertEquals(listOf("e1"), WechatNearbyScan.viewEntryIds(entries, stripScripts = true))
        // 去脚本关时纯脚本条目算视野（原文照发）。
        assertEquals(listOf("e1", "e2"), WechatNearbyScan.viewEntryIds(entries, stripScripts = false))
        // 指纹一致：scanEntriesOf 的产出与 viewEntryIds 对得上。
        val scanned = WechatNearbyScan.scanEntriesOf(entries, stripScripts = true)
        assertEquals(
            WechatNearbyScan.fingerprint(WechatNearbyScan.viewEntryIds(entries, stripScripts = true)),
            WechatNearbyScan.fingerprint(scanned.map { it.entryId }),
        )
    }

    @Test fun `prompt offers the place dictionary and asks for location and routine`() {
        // 2026-12-28：扫描建档也要有此刻地点与三档作息（此前附近页恒显示「未知地点」）。
        val prompt = WechatNearbyScan.buildPrompt(
            bookName = "书",
            entries = entries1(),
            placeNames = mapOf("星河咖啡店" to "cafe", "林芝夏宅" to "house"),
        ).joined()
        assertTrue(prompt.contains("【地点词典】"))
        assertTrue(prompt.contains("星河咖啡店（cafe）"))
        assertTrue(prompt.contains("林芝夏宅（house）"))
        assertTrue(prompt.contains("home 必须选住宅类地点"))
        assertTrue(prompt.contains("\"location\",\"home\",\"work\",\"hangouts\""))
        // 没有词典（无地图）时不出现词典段，并明确要求留空。
        val noMap = WechatNearbyScan.buildPrompt("书", entries1()).joined()
        assertFalse(noMap.contains("【地点词典】"))
        assertTrue(noMap.contains("一律留空（本轮没有地点词典）"))
    }

    @Test fun `parse reply keeps location and routine fields`() {
        val reply = """
            {"characters":[{"entryId":"e1","name":"林夏","location":"星河咖啡店",
                            "home":"林芝夏宅","work":"","hangouts":["星河咖啡店","林芝夏宅"],
                            "homeStatus":"在收拾屋子"}],
             "removed":[]}
        """.trimIndent()
        val draft = WechatNearbyScan.parseReply(reply, validEntryIds = setOf("e1")).characters.single().draft
        assertEquals("星河咖啡店", draft.placeName)
        assertEquals("林芝夏宅", draft.routine?.home)
        assertEquals(listOf("星河咖啡店", "林芝夏宅"), draft.routine?.hangouts)
        assertEquals("在收拾屋子", draft.routine?.homeStatus)
    }

    private fun entries1() = listOf(WechatNearbyScan.ScanEntry("e1", "林夏", "正文"))
}