package app.tellev.core.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 附近的人的生成 / 懒刷新协议（M4，纯函数）：批量生成的提示词与 JSON 解析（去重 / 坏字段）、
 * 心情懒刷新的分段判断与「已互动者档案不重写」、主动敲门落档、档案合成。
 */
class WechatNearbyGeneratorTest {

    private val places = setOf("猫咖啡", "梧桐街书店")

    private fun batchReply(vararg people: String) =
        """{"people":[${people.joinToString(",")}]}"""

    // ------------------------------------------------------------------
    // 批量生成
    // ------------------------------------------------------------------

    @Test fun `batch prompt carries count, names, places and day part`() {
        val prompt = WechatNearbyGenerator.buildBatchPrompt(
            inputs = WechatNearbyGenerator.Inputs(
                worldBackground = "滨江市，现代都市",
                worldBookText = "世界书里的人物设定",
                storySummary = "阿澄: 我走到江边",
                placeDigest = "- p1：猫咖啡（cafe）",
                myIdentity = "阿澈",
                myPlaceName = "猫咖啡",
                segmentKey = "20261222#evening",
            ),
            count = 6,
            existingNames = setOf("林夏"),
            placeNames = mapOf("p1" to "猫咖啡"),
        ).joined()
        // V2 §10.5 新稿的关键句。
        assertTrue(prompt.contains("共 6 人"))
        assertTrue(prompt.contains("林夏"))
        assertTrue(prompt.contains("晚上"))
        assertTrue(prompt.contains("猫咖啡"))
        assertTrue(prompt.contains("【世界书设定】"))
        assertTrue(prompt.contains("世界书里的人物设定"))
        assertTrue(prompt.contains("名字不能与这些人重名"))
        assertTrue(prompt.contains("公众人物"))
        assertTrue(prompt.contains("intent"))
        assertTrue(prompt.contains("hoursAgo"))
        assertTrue(prompt.contains("moments 这个人的朋友圈 4~6 条"))
        assertTrue(prompt.contains("replyRhythm"))
        assertTrue(prompt.contains("textHabit"))
        assertTrue(prompt.contains("catchphrase"))
        assertTrue(prompt.contains("secret"))
        // V6 §3.2：默认档已对齐设置为仅女性；来意分布按晚上 1/3 向上取整（6 → B=2、A=4）。
        assertTrue(prompt.contains("性别：全部女性。"))
        assertTrue(prompt.contains("普通人（chat / dating / curiosity）约 4 人"))
        assertTrue(prompt.contains("约 2 人"))
        // 人群构成：白版文本（营生合法、明面能说），协议不再教 shade。
        assertTrue(prompt.contains("【人群构成】"))
        assertTrue(prompt.contains("营生合法、明面能说"))
        assertTrue(prompt.contains("合法不等于无趣"))
        assertFalse(prompt.contains("shade"))
        assertFalse(prompt.contains("【用户点题】"))
        // 地点词典只给名字（V2 §3），带类型注记时写「名字（标签）」。
        assertFalse(prompt.contains("p1="))
    }

    @Test fun `place digest annotates the type label and batch prompt prints it`() {
        // labelOf：住宅类 / 未知类型的注记。
        assertEquals("公寓楼", app.tellev.core.wechat.map.WxMapPlaceTypes.labelOf("apartment"))
        assertEquals("宗门", app.tellev.core.wechat.map.WxMapPlaceTypes.labelOf("sect"))
        assertEquals("", app.tellev.core.wechat.map.WxMapPlaceTypes.labelOf("other"))
        assertEquals("猫咖啡（咖啡店）", app.tellev.core.wechat.map.WxMapPlaceTypes.annotate("猫咖啡", "cafe"))
        assertEquals("无名地点", app.tellev.core.wechat.map.WxMapPlaceTypes.annotate("无名地点", "other"))
        val prompt = WechatNearbyGenerator.buildBatchPrompt(
            inputs = WechatNearbyGenerator.Inputs(segmentKey = "20261222#evening"),
            count = 4,
            existingNames = emptySet(),
            placeNames = mapOf("梧桐公寓" to "公寓楼", "无名地点" to ""),
        ).joined()
        assertTrue(prompt.contains("梧桐公寓（公寓楼）"))
        assertTrue(prompt.contains("无名地点、") || prompt.contains("、无名地点"))
        assertTrue(prompt.contains("住宅类才能当 home"))
    }

    @Test fun `batch prompt gender line follows the settings`() {
        val inputs = WechatNearbyGenerator.Inputs(segmentKey = "20261222#evening")
        val only = WechatNearbyGenerator.buildBatchPrompt(inputs, 5, emptySet(), genderMode = "femaleOnly").joined()
        assertTrue(only.contains("性别：全部女性。"))
        val any = WechatNearbyGenerator.buildBatchPrompt(inputs, 5, emptySet(), genderMode = "any").joined()
        assertTrue(any.contains("性别：不限。"))
        // V6 §3.2：男多女少档。
        val maleLean = WechatNearbyGenerator.buildBatchPrompt(inputs, 5, emptySet(), genderMode = "maleLean").joined()
        assertTrue(maleLean.contains("性别：男性约占三分之二，女性 1~2 人。"))
        // 干净版：任何模式都不教 shade、没有配额与颜色自查。
        listOf(only, any, maleLean).forEach { p ->
            assertFalse(p.contains("shade"))
            assertFalse(p.contains("【颜色自查】"))
            assertTrue(p.contains("【人群构成】"))
        }
        // 凌晨敲门提示已去掉「白档」说法。
        assertTrue(only.contains("凌晨不要挑房产 / 保险 / 课程中介来敲门"))
    }

    @Test fun `batch prompt age range sentence follows the settings`() {
        // V6 §3.3：三种形态 + 两端 0 不出现。
        val inputs = WechatNearbyGenerator.Inputs(segmentKey = "20261222#evening")
        val both = WechatNearbyGenerator.buildBatchPrompt(inputs, 5, emptySet(), ageMin = 18, ageMax = 45).joined()
        assertTrue(both.contains("年龄：18~45 岁（都要落在这个区间里）。"))
        val onlyMin = WechatNearbyGenerator.buildBatchPrompt(inputs, 5, emptySet(), ageMin = 30).joined()
        assertTrue(onlyMin.contains("年龄：30 岁以上。"))
        val onlyMax = WechatNearbyGenerator.buildBatchPrompt(inputs, 5, emptySet(), ageMax = 25).joined()
        assertTrue(onlyMax.contains("年龄：25 岁以下。"))
        val none = WechatNearbyGenerator.buildBatchPrompt(inputs, 5, emptySet()).joined()
        assertFalse(none.contains("年龄："))
        assertNull(WechatNearbyGenerator.ageLine(0, 0))
        assertNull(WechatNearbyGenerator.ageLine(-3, -1))
        assertEquals("年龄：18~45 岁（都要落在这个区间里）。", WechatNearbyGenerator.ageLine(18, 45))
    }

    @Test fun `batch composition follows the time of day ratios`() {
        // 来意比例（确定性）：晚上 18–24 约 1/3（6 人 → B=2、A=4）；凌晨约 1/2（B=3、A=3）。
        val evening = WechatNearbyGenerator.batchComposition(6, "any", "20261222#evening")
        assertEquals(2, evening.soliciting)
        assertEquals(4, evening.normal)
        val dawn = WechatNearbyGenerator.batchComposition(6, "any", "20261222#dawn")
        assertEquals(3, dawn.soliciting)
        assertEquals(3, dawn.normal)
        assertEquals(1, WechatNearbyGenerator.batchComposition(6, "any", "20261222#morning").soliciting)
        assertEquals(0, WechatNearbyGenerator.batchComposition(1, "any", "20261222#morning").soliciting)
    }

    @Test fun `batch prompt lists households per home with detached and full notes`() {
        // V6 §1.3：【各处住着谁】——独栋 / 公寓分行、「我（用户）」在列、已住满注记。
        val prompt = WechatNearbyGenerator.buildBatchPrompt(
            inputs = WechatNearbyGenerator.Inputs(segmentKey = "20261222#evening"),
            count = 5,
            existingNames = emptySet(),
            households = mapOf(
                "翠微府邸" to listOf("陆芸（自由投资者）", "宋知微（金融分析师）"),
                "星河雅苑" to listOf("林芝夏（公司合伙人）", "我（用户）"),
            ),
            placeTypes = mapOf("翠微府邸" to "house", "星河雅苑" to "apartment"),
        ).joined()
        assertTrue(prompt.contains("【各处住着谁】"))
        assertTrue(prompt.contains("- 翠微府邸（独栋）：陆芸（自由投资者）、宋知微（金融分析师）"))
        assertTrue(prompt.contains("- 星河雅苑（公寓楼）：林芝夏（公司合伙人）、我（用户）"))
        assertTrue(prompt.contains("独栋的新住户必须是现住户的家人"))
        assertFalse(prompt.contains("已住满"))
        // 构成要求的新句（V6 §1.3）。
        assertTrue(prompt.contains("独栋（别墅 / 府邸 / 宅院 / 洞府）只住一户人家"))
        assertTrue(prompt.contains("不能是几个互不相识的陌生人各占一间"))
        assertTrue(prompt.contains("relationToMe 里不要写「路过"))
    }

    @Test fun `full detached home gets the no-more-residents note`() {
        val prompt = WechatNearbyGenerator.buildBatchPrompt(
            inputs = WechatNearbyGenerator.Inputs(segmentKey = "20261222#evening"),
            count = 5,
            existingNames = emptySet(),
            households = mapOf("翠微府邸" to (1..WechatNearbyGenerator.HOUSE_HOLDS_CAP).map { "住户$it" }),
            placeTypes = mapOf("翠微府邸" to "house"),
        ).joined()
        assertTrue(prompt.contains("（已住满，不要再安排人住进来）"))
    }

    @Test fun `parse people keeps nested profile and valid places`() {
        val parsed = WechatNearbyGenerator.parsePeople(
            reply = batchReply(
                """{"name":"林夏","gender":"女","placeName":"猫咖啡","avatarPrompt":"a young woman, cafe",
                    "profile":{"identity":"咖啡店主理人","appearance":"短发","figure":"身高 168，纤细匀称","personality":"温和","speechStyle":"慢条斯理","relations":"认识阿澈","relationToMe":"咖啡馆的常客","bio":"经营猫咖啡"},
                    "mood":"愉悦","moodReason":"新豆子到了","statusText":"在店里等人","recentNotes":["  进了一批新豆子 ","   "]}
                """,
            ),
            validPlaceNames = places,
        )
        assertEquals(1, parsed.people.size)
        val person = parsed.people.first()
        assertEquals("林夏", person.name)
        assertEquals("女", person.gender)
        assertEquals("猫咖啡", person.placeName)
        assertEquals("咖啡店主理人", person.profile.identity)
        assertEquals("身高 168，纤细匀称", person.profile.figure)
        assertEquals("经营猫咖啡", person.profile.bio)
        assertEquals("咖啡馆的常客", person.profile.relationToMe)
        assertEquals("a young woman, cafe", person.avatarPrompt)
        assertEquals("愉悦", person.mood?.mood)
        assertEquals("新豆子到了", person.mood?.reason)
        assertEquals("在店里等人", person.statusText)
        assertEquals(listOf("进了一批新豆子"), person.recentNotes)
        assertTrue(parsed.droppedNames.isEmpty())
    }

    @Test fun `parse people cleans entry-style names and normalizes gender`() {
        val parsed = WechatNearbyGenerator.parsePeople(
            reply = batchReply(
                """{"name":"林芝夏/深度","gender":"female","placeName":"猫咖啡","figure":"高挑"}""",
                """{"name":"陈默","gender":"未知","placeName":"猫咖啡"}""",
            ),
            validPlaceNames = places,
        )
        assertEquals("林芝夏", parsed.people[0].name)
        assertEquals("女", parsed.people[0].gender)
        assertEquals("高挑", parsed.people[0].profile.figure)
        assertEquals("", parsed.people[1].gender)
    }

    @Test fun `parse people falls back to flat profile fields`() {
        val parsed = WechatNearbyGenerator.parsePeople(
            reply = batchReply("""{"name":"陈默","placeName":"猫咖啡","identity":"赶稿的画师","mood":"平静","statusText":"赶稿"}"""),
            validPlaceNames = places,
        )
        assertEquals("赶稿的画师", parsed.people.first().profile.identity)
        assertEquals("平静", parsed.people.first().mood?.mood)
    }

    @Test fun `parse people drops duplicates against existing names and inside the batch`() {
        val parsed = WechatNearbyGenerator.parsePeople(
            reply = batchReply(
                """{"name":"林夏","placeName":"猫咖啡"}""",
                """{"name":"陈默","placeName":"猫咖啡"}""",
                """{"name":" 陈默 ","placeName":"猫咖啡"}""",
                """{"name":"","placeName":"猫咖啡"}""",
            ),
            existingNames = setOf("林夏"),
            validPlaceNames = places,
        )
        assertEquals(listOf("陈默"), parsed.people.map { it.name })
        assertEquals(listOf("林夏", "陈默"), parsed.droppedNames)
    }

    @Test fun `parse people keeps unknown place text and clears region`() {
        // V2 §10.5 末段：location 非词典名保留原文（人保留，页面兜底「未知地点」）。
        val parsed = WechatNearbyGenerator.parsePeople(
            reply = batchReply(
                """{"name":"苏清","placeName":"不存在","region":"青云宗"}""",
            ),
            validPlaceNames = places,
        )
        assertEquals("不存在", parsed.people.first().placeName)
        assertEquals("", parsed.people.first().region)
    }

    @Test fun `parse people normalizes shade and intent and carries the v2 fields`() {
        val parsed = WechatNearbyGenerator.parsePeople(
            reply = batchReply(
                """{"name":"苏曼","gender":"女","signature":"夜里才有灵感","age":24,"ageBand":"20 代","identity":"美容顾问","jobReal":"会所技师",
                    "economy":"月光","hobbies":"购物","loveStatus":"未婚","schedule":"夜猫子","socialClass":"底层",
                    "intent":"sales","intentDetail":"拉客去临江会所","secret":"欠着网贷","weakness":"吃软不吃硬，怕被看不起","catchphrase":"哥","addressing":"叫哥",
                    "replyRhythm":"秒回","textHabit":"爱发语音","shade":"gray","location":"滨江会所",
                    "moments":[{"text":"今晚班","hoursAgo":2},{"text":"发圈","hoursAgo":5},{"text":"三","hoursAgo":8},
                               {"text":"四","hoursAgo":11},{"text":"五","hoursAgo":14},{"text":"六","hoursAgo":17},{"text":"七","hoursAgo":20}]}
                """,
                """{"name":"陈默","gender":"女","shade":"离谱","intent":"不认识","profile":{"age":"31"},"hidden":{"intent":"recruit","secret":"盘主","weakness":"耳根子软"}}""",
            ),
        )
        assertEquals(2, parsed.people.size)
        val first = parsed.people[0]
        assertEquals("gray", first.shade)
        assertEquals("sales", first.profile.hidden.intent)
        assertEquals("拉客去临江会所", first.profile.hidden.intentDetail)
        assertEquals("会所技师", first.profile.hidden.jobReal)
        assertEquals("吃软不吃硬，怕被看不起", first.profile.hidden.weakness)
        assertEquals("夜里才有灵感", first.profile.signature)
        assertEquals(24, first.profile.age)
        assertEquals("20 代", first.profile.ageBand)
        assertEquals("秒回", first.profile.replyRhythm)
        assertEquals("滨江会所", first.placeName)
        // moments 截 6 条（V2 §10.5）。
        assertEquals(6, first.moments.size)
        assertEquals(2.0, first.moments.first().hoursAgo, 0.001)
        // shade / intent 归一：非法值落 none / chat；嵌套 hidden 对象也读。
        val second = parsed.people[1]
        assertEquals("none", second.shade)
        assertEquals("recruit", second.profile.hidden.intent)
        assertEquals("盘主", second.profile.hidden.secret)
        assertEquals("耳根子软", second.profile.hidden.weakness)
        // profile 里写成字符串的具体年龄也能读。
        assertEquals(31, second.profile.age)
        // intent 不在清单 → chat。
        val plain = WechatNearbyGenerator.parsePeople(batchReply("""{"name":"阿岚","intent":"买买买"}"""))
        assertEquals("chat", plain.people.first().profile.hidden.intent)
    }

    @Test fun `parse people drops males in female only mode without backfilling`() {
        val reply = batchReply(
            """{"name":"林夏","gender":"女"}""",
            """{"name":"阿澈","gender":"男"}""",
            """{"name":"小宇","gender":"male"}""",
        )
        val parsed = WechatNearbyGenerator.parsePeople(reply, genderMode = "femaleOnly")
        assertEquals(listOf("林夏"), parsed.people.map { it.name })
        assertEquals(listOf("阿澈", "小宇"), parsed.droppedNames)
        // 其他档不丢。
        assertEquals(3, WechatNearbyGenerator.parsePeople(reply, genderMode = "femaleLean").people.size)
    }

    @Test fun `parse people drops blocklist names`() {
        val parsed = WechatNearbyGenerator.parsePeople(
            batchReply("""{"name":"苏曼","gender":"女"}""", """{"name":"林夏","gender":"女"}"""),
            blockedNames = setOf("苏曼"),
        )
        assertEquals(listOf("林夏"), parsed.people.map { it.name })
        assertEquals(listOf("苏曼"), parsed.droppedNames)
    }

    @Test fun `parse people drops unknown mood grades and survives fences`() {
        val parsed = WechatNearbyGenerator.parsePeople(
            reply = "```json\n" + batchReply("""{"name":"阿岚","placeName":"猫咖啡","mood":"暴怒","moodReason":"被吵醒"}""") + "\n```",
            validPlaceNames = places,
        )
        assertEquals("阿岚", parsed.people.first().name)
        assertNull(parsed.people.first().mood)
    }

    @Test fun `parse people tolerates garbage replies`() {
        assertTrue(WechatNearbyGenerator.parsePeople("好的，我来生成。").people.isEmpty())
        assertTrue(WechatNearbyGenerator.parsePeople("""{"people":"not an array"}""").people.isEmpty())
        assertTrue(WechatNearbyGenerator.parsePeople("").people.isEmpty())
    }

    // ------------------------------------------------------------------
    // 懒刷新（2026-12-28 AI 全权化：名单恒全量，段 key 降级记账；名单口径测试在 NearbyCategoryFilterTest）
    // ------------------------------------------------------------------

    @Test fun `parse mood refresh filters ids, moods and events`() {
        val reply = """
            {"people":[{"id":"n1","mood":"烦躁","moodReason":"被吵醒","statusText":"补觉","recentNotes":["关掉了手机"]},
                       {"id":"ghost","mood":"愉悦","moodReason":"x","statusText":"y"},
                       {"id":"n2","mood":"狂喜","moodReason":"","statusText":""}],
             "localEvents":[{"text":"今晚广场有夜市","placeName":"猫咖啡"},{"text":"地铁停运","placeName":"不存在"},{}]}
        """.trimIndent()
        val parsed = WechatNearbyGenerator.parseMoodRefresh(reply, setOf("n1", "n2"), setOf("猫咖啡"), "20261222#evening")
        assertEquals(setOf("n1", "n2"), parsed.updates.keys)
        assertEquals("烦躁", parsed.updates["n1"]?.mood)
        assertEquals(listOf("关掉了手机"), parsed.updates["n1"]?.recentNotes)
        assertEquals("", parsed.updates["n2"]?.mood)
        assertEquals(2, parsed.events.size)
        assertEquals("今晚广场有夜市", parsed.events.first().text)
        assertEquals("猫咖啡", parsed.events.first().placeName)
        assertEquals("20261222#evening", parsed.events.first().segment)
        // 地点不在词典：事件保留、placeName 置空（页面显示「未知地点」）。
        assertEquals("地铁停运", parsed.events[1].text)
        assertEquals("", parsed.events[1].placeName)
    }

    @Test fun `apply mood refresh updates the mood layer only`() {
        val segment = "20261222#evening"
        val data = WechatData(
            nowMillis = 1_000L,
            nearbyRefreshedSegment = "20261222#afternoon",
            nearbyPeople = listOf(
                WxNearbyPerson(
                    id = "n1",
                    name = "林夏",
                    interacted = true,
                    impressions = listOf("诚恳"),
                    profile = WxNearbyProfile(identity = "店长", appearance = "短发", bio = "经营猫咖啡"),
                    mood = WxMoodState("平静", "闲着"),
                    moodSeen = "平静",
                    moodSegment = "20261222#afternoon",
                    statusText = "擦杯子",
                    recentNotes = listOf("盘点库存"),
                ),
            ),
            localEvents = listOf(WxLocalEvent(text = "昨天的夜市", placeName = "猫咖啡", segment = "20261222#afternoon")),
        )
        val updated = WechatNearbyGenerator.applyMoodRefresh(
            data = data,
            updates = mapOf("n1" to WechatNearbyGenerator.MoodUpdate(mood = "低落", reason = "下雨没客人", statusText = "看雨")),
            events = listOf(WxLocalEvent(text = "今晚广场有夜市", placeName = "猫咖啡", segment = segment)),
            segment = segment,
        )
        val person = updated.nearbyPeople.single()
        // 心情层刷新了……
        assertEquals("低落", person.mood?.mood)
        assertEquals("下雨没客人", person.mood?.reason)
        assertEquals(segment, person.moodSegment)
        assertEquals("看雨", person.statusText)
        // 地图快照（moodSeen）保持用户上次看到的值，地图页才能对比出「心情变了」。
        assertEquals("平静", person.moodSeen)
        // ……档案与互动史原样。
        assertEquals("店长", person.profile.identity)
        assertEquals("经营猫咖啡", person.profile.bio)
        assertEquals(listOf("诚恳"), person.impressions)
        assertEquals("林夏", person.name)
        // 空近况不覆盖旧值。
        assertEquals(listOf("盘点库存"), person.recentNotes)
        // 氛围事件整体替换 + 段写入。
        assertEquals(listOf("今晚广场有夜市"), updated.localEvents.map { it.text })
        assertEquals(segment, updated.nearbyRefreshedSegment)
        assertEquals(1_000L, updated.nowMillis)
    }

    @Test fun `apply mood refresh keeps unrelated people and writes segment even without updates`() {
        val segment = "20261222#evening"
        val data = WechatData(nearbyPeople = listOf(WxNearbyPerson(id = "n1", name = "林夏")))
        val updated = WechatNearbyGenerator.applyMoodRefresh(data, emptyMap(), emptyList(), segment)
        assertEquals("", updated.nearbyPeople.single().statusText)
        assertEquals(segment, updated.nearbyRefreshedSegment)
        assertTrue(updated.localEvents.isEmpty())
    }

    // ------------------------------------------------------------------
    // 媒体档位（2026-12-25 拍板 #1：内容版本总开关管附近模块的媒体字段）
    // ------------------------------------------------------------------

    @Test fun `text tier prompt omits media fields and video tier asks for videoPrompt`() {
        val inputs = WechatNearbyGenerator.Inputs(segmentKey = "20261222#evening")
        // 文字版：批量协议里不出现任何媒体字段名。
        val text = WechatNearbyGenerator.buildBatchPrompt(inputs, 5, emptySet(), mediaTier = WX_TIER_TEXT).joined()
        assertFalse(text.contains("avatarPrompt"))
        assertFalse(text.contains("imagePrompt"))
        assertFalse(text.contains("videoPrompt"))
        // 生图版：avatarPrompt / imagePrompt 出现且可空。
        val image = WechatNearbyGenerator.buildBatchPrompt(inputs, 5, emptySet(), mediaTier = WX_TIER_IMAGE).joined()
        assertTrue(image.contains("avatarPrompt"))
        assertTrue(image.contains("imagePrompt"))
        // 视频版：avatarPrompt 可空 + 朋友圈 videoPrompt 可空，不再提 imagePrompt。
        val video = WechatNearbyGenerator.buildBatchPrompt(inputs, 5, emptySet(), mediaTier = WX_TIER_VIDEO).joined()
        assertTrue(video.contains("avatarPrompt"))
        assertTrue(video.contains("videoPrompt"))
        assertFalse(video.contains("imagePrompt"))
        // 心情刷新的 post 行同样分档。
        val moodText = WechatNearbyGenerator.buildMoodRefreshPrompt(inputs, stale = emptyList(), mediaTier = WX_TIER_TEXT).joined()
        assertFalse(moodText.contains("imagePrompt"))
        val moodVideo = WechatNearbyGenerator.buildMoodRefreshPrompt(inputs, stale = emptyList(), mediaTier = WX_TIER_VIDEO).joined()
        assertTrue(moodVideo.contains("videoPrompt"))
        val moodImage = WechatNearbyGenerator.buildMoodRefreshPrompt(inputs, stale = emptyList(), mediaTier = WX_TIER_IMAGE).joined()
        assertTrue(moodImage.contains("imagePrompt"))
    }

    @Test fun `parsing blanks media fields on the text tier and reads the tier field only`() {
        val reply = batchReply(
            """{"name":"林夏","avatarPrompt":"1girl","moments":[
                {"text":"新豆子到了","hoursAgo":"2","imagePrompt":"coffee","declare":"豆子"},
                {"text":"下班了","hoursAgo":"5","videoPrompt":"night street"}]}""",
        )
        // 文字版：协议没要媒体字段，模型多给的一律丢。
        val textParsed = WechatNearbyGenerator.parsePeople(reply, mediaTier = WX_TIER_TEXT)
        assertEquals("", textParsed.people.single().avatarPrompt)
        assertTrue(textParsed.people.single().moments.all { it.imagePrompt.isEmpty() })
        // 生图版：只认 imagePrompt。
        val imageParsed = WechatNearbyGenerator.parsePeople(reply, mediaTier = WX_TIER_IMAGE)
        assertEquals("1girl", imageParsed.people.single().avatarPrompt)
        assertEquals("coffee", imageParsed.people.single().moments[0].imagePrompt)
        assertEquals("", imageParsed.people.single().moments[1].imagePrompt)
        // 视频版：只认 videoPrompt。
        val videoParsed = WechatNearbyGenerator.parsePeople(reply, mediaTier = WX_TIER_VIDEO)
        assertEquals("1girl", videoParsed.people.single().avatarPrompt)
        assertEquals("", videoParsed.people.single().moments[0].imagePrompt)
        assertEquals("night street", videoParsed.people.single().moments[1].imagePrompt)
    }

    @Test fun `mood refresh post media follows the tier`() {
        val reply = """
            {"people":[{"id":"n1","post":{"text":"夜市走起","hoursAgo":"1","imagePrompt":"night market","videoPrompt":"stall"}}]}
        """.trimIndent()
        assertEquals("", WechatNearbyGenerator.parseMoodRefresh(reply, setOf("n1"), mediaTier = WX_TIER_TEXT).updates["n1"]?.post?.imagePrompt)
        assertEquals("night market", WechatNearbyGenerator.parseMoodRefresh(reply, setOf("n1"), mediaTier = WX_TIER_IMAGE).updates["n1"]?.post?.imagePrompt)
        assertEquals("stall", WechatNearbyGenerator.parseMoodRefresh(reply, setOf("n1"), mediaTier = WX_TIER_VIDEO).updates["n1"]?.post?.imagePrompt)
    }

    @Test fun `mood refresh post slot is video on the video tier`() {
        val data = WechatData(nowMillis = 10_000L, nearbyPeople = listOf(WxNearbyPerson(id = "n1", name = "林夏")))
        val updates = mapOf(
            "n1" to WechatNearbyGenerator.MoodUpdate(
                post = WechatNearbyGenerator.MomentDraft(text = "夜市", hoursAgo = 1.0, imagePrompt = "stall"),
            ),
        )
        val videoUpdated = WechatNearbyGenerator.applyMoodRefresh(data, updates, emptyList(), "s", nowMillis = 10_000L, mediaTier = WX_TIER_VIDEO)
        assertEquals(WX_MSG_VIDEO, videoUpdated.nearbyPeople.single().moments.single().images.single().type)
        val imageUpdated = WechatNearbyGenerator.applyMoodRefresh(data, updates, emptyList(), "s", nowMillis = 10_000L, mediaTier = WX_TIER_IMAGE)
        assertEquals(WX_MSG_IMAGE, imageUpdated.nearbyPeople.single().moments.single().images.single().type)
    }

    // ------------------------------------------------------------------
    // 主动敲门
    // ------------------------------------------------------------------

    @Test fun `knock events mark greetedMe, append greeting message and bump unread`() {
        val segment = "20261222#evening"
        val data = WechatData(
            nowMillis = 5_000L,
            nearbyPeople = listOf(
                WxNearbyPerson(id = "n1", name = "林夏"),
                WxNearbyPerson(id = "n2", name = "陈默"),
            ),
        )
        // 落档统一走 WechatGreetingOps.applyKnockEvents（未知人丢弃、同批同人去重、正文为空丢弃）。
        val updated = WechatGreetingOps.applyKnockEvents(
            data = data,
            events = listOf(
                WechatNearbyKnock.KnockEvent("n1", "同学，你的伞落在咖啡店了"),
                WechatNearbyKnock.KnockEvent("ghost", "不存在的人"),
                WechatNearbyKnock.KnockEvent("n2", "   "),
                WechatNearbyKnock.KnockEvent("n1", "重复事件"),
            ),
            segmentKey = segment,
            nowMillis = 5_000L,
        )
        assertTrue(updated.nearbyPeople.first { it.id == "n1" }.greetedMe)
        assertTrue(updated.nearbyPeople.first { it.id == "n1" }.interacted)
        assertFalse(updated.nearbyPeople.first { it.id == "n2" }.greetedMe)
        val chat = NearbyChatStore.views(updated).single()
        assertEquals("n1", chat.personId)
        assertEquals(segment, chat.lastActiveSegment)
        val message = chat.messages.single()
        assertEquals("n1", message.senderId)
        assertEquals("林夏", message.senderName)
        assertEquals(WX_MSG_TEXT, message.type)
        assertEquals("同学，你的伞落在咖啡店了", message.text)
        assertTrue(message.fromAi)
        assertEquals(5_000L, message.createdAtMillis)
    }

    @Test fun `knock events append to an existing greeting chat`() {
        val data = WechatData(
            nowMillis = 1L,
            chats = listOf(
                WxChat(
                    id = "n1",
                    type = WX_CHAT_SINGLE,
                    contactId = "n1",
                    nearbyPersonId = "n1",
                    nearbyMeta = WxNearbyChatMeta(readMessageCount = -1),
                    messages = listOf(WxMessage(id = "m0", senderId = "me", text = "你好")),
                ),
            ),
            nearbyPeople = listOf(WxNearbyPerson(id = "n1", name = "林夏")),
        )
        val updated = WechatGreetingOps.applyKnockEvents(
            data,
            listOf(WechatNearbyKnock.KnockEvent("n1", "冒昧打扰", "林夏")),
            "20261222#dawn",
            1L,
        )
        assertEquals(2, NearbyChatStore.views(updated).single().messages.size)
        assertEquals("me", NearbyChatStore.views(updated).single().messages.first().senderId)
    }

    @Test fun `empty knock events leave the archive alone`() {
        val data = WechatData(nearbyPeople = listOf(WxNearbyPerson(id = "n1")))
        assertEquals(data, WechatGreetingOps.applyKnockEvents(data, emptyList(), "seg", 1L))
    }

    // ------------------------------------------------------------------
    // 档案合成与时段
    // ------------------------------------------------------------------

    @Test fun `archive entry content composes the surface and mood layer only`() {
        val person = WxNearbyPerson(
            id = "n1",
            name = "林夏",
            gender = "女",
            profile = WxNearbyProfile(
                signature = "豆子与猫",
                identity = "咖啡店主理人",
                appearance = "短发",
                figure = "身材高挑",
                personality = "温和",
                speechStyle = "慢条斯理",
                hidden = WxNearbyHidden(intent = "dating", secret = "其实不喜欢咖啡"),
            ),
            mood = WxMoodState("愉悦", "新豆子到了"),
            statusText = "在店里等人",
            recentNotes = listOf("进了新豆子", "换了菜单"),
        )
        val content = WechatNearbyGenerator.archiveEntryContent(person)
        assertTrue(content.contains("性别：女"))
        assertTrue(content.contains("签名：豆子与猫"))
        assertTrue(content.contains("外貌：短发"))
        assertTrue(content.contains("身材：身材高挑"))
        assertTrue(content.contains("身份：咖啡店主理人"))
        assertTrue(content.contains("性格：温和"))
        assertTrue(content.contains("心情：愉悦（新豆子到了）"))
        assertTrue(content.contains("最近：在店里等人"))
        assertTrue(content.contains("近况：换了菜单"))
        // V2 §5.3：来意和秘密不进正文条目；说话风格与隐藏字段也不写。
        assertFalse(content.contains("秘密"))
        assertFalse(content.contains("来意"))
        assertFalse(content.contains("说话方式"))
        assertFalse(content.contains("真实职业"))
    }

    @Test fun `profile text carries the hidden layer annotated for me only`() {
        val person = WxNearbyPerson(
            id = "n1",
            name = "苏曼",
            gender = "女",
            profile = WxNearbyProfile(
                identity = "美容顾问",
                speechStyle = "热络",
                catchphrase = "哥",
                replyRhythm = "秒回",
                hidden = WxNearbyHidden(
                    jobReal = "会所技师", economy = "月光", intent = "sales", intentDetail = "拉客去临江会所", secret = "欠网贷",
                ),
            ),
        )
        val text = WechatGreetingOps.profileText(person)
        assertTrue(text.contains("身份：美容顾问"))
        assertTrue(text.contains("口头禅：哥"))
        assertTrue(text.contains("回复节奏：秒回"))
        assertTrue(text.contains("（以下仅你知道）"))
        assertTrue(text.contains("真实职业：会所技师"))
        assertTrue(text.contains("来意：推销、揽客（拉客去临江会所）"))
        assertTrue(text.contains("秘密：欠网贷"))
        // 转正 persona：完整档案但没有「仅你知道」标注（V2 §5.3）。
        val persona = WechatGreetingOps.contactPersonaText(person)
        assertTrue(persona.contains("秘密：欠网贷"))
        assertFalse(persona.contains("仅你知道"))
    }

    @Test fun `archive entry content is empty without any profile`() {
        assertEquals("", WechatNearbyGenerator.archiveEntryContent(WxNearbyPerson(id = "n1", name = "林夏")))
    }

    
    @Test fun `day part labels map the four segments`() {
        assertEquals("凌晨", WechatNearbyGenerator.dayPartLabel("20261222#dawn"))
        assertEquals("上午", WechatNearbyGenerator.dayPartLabel("20261222#morning"))
        assertEquals("下午", WechatNearbyGenerator.dayPartLabel("20261222#afternoon"))
        assertEquals("晚上", WechatNearbyGenerator.dayPartLabel("20261222#evening"))
        assertEquals("", WechatNearbyGenerator.dayPartLabel(""))
    }

    @Test fun `batch prompt carries knocks declare and the occupants section`() {
        val prompt = WechatNearbyGenerator.buildBatchPrompt(
            inputs = WechatNearbyGenerator.Inputs(userName = "阿澈"),
            count = 5,
            existingNames = emptySet(),
            occupants = mapOf("猫咖啡" to listOf("林夏", "小美")),
        ).joined()
        // V3 §2.2① knocks 顶层协议。
        assertTrue(prompt.contains("\"knocks\":[{\"name\",\"reason\",\"text\"}]"))
        assertTrue(prompt.contains("会主动向用户（阿澈）打招呼"))
        assertTrue(prompt.contains("最多 2 人"))
        // V3 §2.2② declare 可选字段。
        assertTrue(prompt.contains("\"declare\"（这张配图的中文一句话图注"))
        // V3 §2.2③ 同一地点已有谁（无人地点不列）。
        assertTrue(prompt.contains("【同一地点已有谁】"))
        assertTrue(prompt.contains("- 猫咖啡：林夏、小美"))
        assertTrue(prompt.contains("- （无人的地点不列）"))
    }

    @Test fun `parse people carries the moments declare`() {
        val parsed = WechatNearbyGenerator.parsePeople(
            """{"people":[{"name":"林夏","moments":[{"text":"开业","imagePrompt":"p","declare":"今日小店"}]}]}""",
        )
        assertEquals("今日小店", parsed.people.single().moments.single().declare)
    }

    @Test fun `batch knocks bind to the new people and cap at two`() {
        val people = listOf(
            WxNearbyPerson(id = "n1", name = "林夏"),
            WxNearbyPerson(id = "n2", name = "小美"),
            WxNearbyPerson(id = "n3", name = "陈默"),
        )
        val reply = """
            {"people":[],"knocks":[
              {"name":"林夏","reason":"推销","text":"嗨"},
              {"name":"小美","reason":"无聊","text":"你好呀"},
              {"name":"陈默","reason":"看看","text":"在吗"},
              {"name":"不存在的人","reason":"x","text":"在吗"}]}
        """.trimIndent()
        val bound = WechatNearbyKnock.bindBatchKnocks(WechatNearbyKnock.parseKnockEvents(reply), people)
        assertEquals(listOf("n1", "n2"), bound.map { it.personId })
        assertEquals("推销", bound.first().reason)
    }

    @Test fun `mood refresh post carries the declare`() {
        val reply = """
            {"people":[{"id":"n1","mood":"平静","post":{"text":"江边散步","hoursAgo":1,"imagePrompt":"river","declare":"江风"}}]}
        """.trimIndent()
        val parsed = WechatNearbyGenerator.parseMoodRefresh(reply, setOf("n1"), segment = "20261222#evening")
        val now = 1_700_000_000_000L
        val data = WechatData(nowMillis = now, nearbyPeople = listOf(WxNearbyPerson(id = "n1", name = "林夏")))
        val applied = WechatNearbyGenerator.applyMoodRefresh(
            data, parsed.updates, emptyList(), "20261222#evening", nowMillis = now,
        )
        assertEquals("江风", applied.nearbyPeople.first().moments.single().images.single().declare)
    }

    @Test fun `parse people keeps everyone when hoursAgo is written as text`() {
        // 2026-12-25 实测：AI 把 hoursAgo 写成「2小时前」，Double 字段解码失败曾让整批人全丢。
        val parsed = WechatNearbyGenerator.parsePeople(
            batchReply(
                """{"name":"温曼","gender":"女","moments":[{"text":"打烊了","hoursAgo":"2小时前"},{"text":"挑了一整箱","hoursAgo":"28小时前"}]}""",
                """{"name":"苏佩","gender":"女","moments":[{"text":"打卡","hoursAgo":"18小时前"},{"text":"晨跑","hoursAgo":36}]}""",
                """{"name":"夏绮","gender":"女","moments":[{"text":"改了第四版","hoursAgo":"4小时前"},{"text":"有些人的示好","hoursAgo":""}]}""",
            ),
        )
        assertEquals(listOf("温曼", "苏佩", "夏绮"), parsed.people.map { it.name })
        assertEquals(listOf(2.0, 28.0), parsed.people[0].moments.map { it.hoursAgo })
        assertEquals(listOf(18.0, 36.0), parsed.people[1].moments.map { it.hoursAgo })
        // 空串解不出 → 0（当最新一条），朋友圈本身保留。
        assertEquals(listOf(4.0, 0.0), parsed.people[2].moments.map { it.hoursAgo })
    }

    @Test fun `parse people tolerates fields written with drifting types`() {
        // 2026-12-25 实测：AI 把 hobbies 写成数组（其余字段都正常），整块 DTO 解码失败曾让
        // 整批 6 人全丢、页面报「这一批没有生成出来」。数组拍平成顿号文本；单个字符串当一项；
        // 年龄写成「24岁」、moments 少包一层 [] 也照收——逐字段宽容，绝不丢人。
        val reply = """
            {"people":[
              {"name":"苏佩","gender":"女","age":28,"hobbies":["手冲咖啡","水培绿植","烘焙舒芙蕾"],"loveStatus":"单身两年",
               "recentNotes":["今晚的肉桂卷烤得格外漂亮","秋风吹得落叶满街"],
               "hangouts":["星河社区公园","星河生鲜超市"],
               "moments":[{"text":"打烊前的最后一炉肉桂卷","hoursAgo":1,"imagePrompt":"cinnamon rolls","declare":"香气扑鼻"}]},
              {"name":"周芸菲","gender":"女","age":"24岁","hobbies":"夜店调酒、电音节","recentNotes":"今晚卡座爆满",
               "hangouts":"镜花影城","moments":{"text":"神秘特调","hoursAgo":"2小时前"}}
            ],"knocks":[{"name":"周芸菲","reason":"拉客","text":"弟弟来玩呀"}],"currentDatetime":"2024-10-15 19:30"}
        """.trimIndent()
        val parsed = WechatNearbyGenerator.parsePeople(
            reply,
            validPlaceNames = setOf("星河社区公园", "星河生鲜超市", "镜花影城"),
        )
        assertEquals(listOf("苏佩", "周芸菲"), parsed.people.map { it.name })
        assertEquals("手冲咖啡、水培绿植、烘焙舒芙蕾", parsed.people[0].profile.hidden.hobbies)
        assertEquals(listOf("今晚的肉桂卷烤得格外漂亮", "秋风吹得落叶满街"), parsed.people[0].recentNotes)
        assertEquals(listOf("星河社区公园", "星河生鲜超市"), parsed.people[0].routine?.hangouts)
        assertEquals("香气扑鼻", parsed.people[0].moments.single().declare)
        // 「24岁」按数字收；单个字符串的列表当一项；moments 少包一层 [] 也照收。
        assertEquals(24, parsed.people[1].profile.age)
        assertEquals("夜店调酒、电音节", parsed.people[1].profile.hidden.hobbies)
        assertEquals(listOf("今晚卡座爆满"), parsed.people[1].recentNotes)
        assertEquals(listOf("镜花影城"), parsed.people[1].routine?.hangouts)
        assertEquals(2.0, parsed.people[1].moments.single().hoursAgo, 0.001)
        assertTrue(parsed.currentDatetimeMillis > 0L)
    }

    @Test fun `batch prompt carries a full person example`() {
        val inputs = WechatNearbyGenerator.Inputs(segmentKey = "20261222#evening")
        val prompt = WechatNearbyGenerator.buildBatchPrompt(inputs, count = 6, existingNames = emptySet()).joined()
        // 2026-12-25：协议不再只有 `{…}` 占位——示例把字段形状钉住（hobbies 一行文字、hoursAgo 数字）。
        assertTrue(prompt.contains("【字段示例】"))
        assertTrue(prompt.contains("\"hobbies\":\"手冲咖啡、水培绿植、烘焙\""))
        assertTrue(prompt.contains("\"hoursAgo\":2"))
        assertTrue(prompt.contains("hobbies 爱好（一行文字，用顿号分隔，不要写成数组）"))
    }

    @Test fun `mood refresh tolerates list written as text and a single post object`() {
        val reply = """
            {"people":[
               {"id":"n1","mood":"平静","moodReason":"刚下班","recentNotes":"路过买了杯豆浆",
                "place":"梧桐街书店","post":{"text":"夜跑完成","hoursAgo":"3小时前"}},
               {"id":"n2","mood":"奇怪值","recentNotes":["一条"]}],
             "localEvents":[{"text":"夜市开了","placeName":"梧桐街书店"}],"currentDatetime":"2026-12-15 20:00"}
        """.trimIndent()
        val parsed = WechatNearbyGenerator.parseMoodRefresh(
            reply, setOf("n1", "n2"), validPlaceNames = setOf("梧桐街书店"), segment = "s",
        )
        val first = parsed.updates.getValue("n1")
        assertEquals(listOf("路过买了杯豆浆"), first.recentNotes)
        assertEquals("梧桐街书店", first.placeName)
        assertEquals(3.0, first.post?.hoursAgo ?: -1.0, 0.001)
        // 非法心情落空（保留旧值），但这条更新本身不丢。
        assertEquals("", parsed.updates.getValue("n2").mood)
        assertEquals(listOf("一条"), parsed.updates.getValue("n2").recentNotes)
        assertEquals(1, parsed.events.size)
    }

    @Test fun `hours ago accepts numbers minutes days and garbage`() {
        assertEquals(2.0, WechatNearbyGenerator.parseHoursAgo("2"), 0.001)
        assertEquals(2.5, WechatNearbyGenerator.parseHoursAgo(" 2.5 "), 0.001)
        assertEquals(2.0, WechatNearbyGenerator.parseHoursAgo("2小时前"), 0.001)
        assertEquals(0.5, WechatNearbyGenerator.parseHoursAgo("30分钟前"), 0.001)
        assertEquals(24.0, WechatNearbyGenerator.parseHoursAgo("1天前"), 0.001)
        assertEquals(3.0, WechatNearbyGenerator.parseHoursAgo("3h"), 0.001)
        assertEquals(0.0, WechatNearbyGenerator.parseHoursAgo("昨天"), 0.001)
        assertEquals(0.0, WechatNearbyGenerator.parseHoursAgo("-5"), 0.001)
        assertEquals(0.0, WechatNearbyGenerator.parseHoursAgo(""), 0.001)
    }

    @Test fun `mood refresh post tolerates textual hoursAgo`() {
        val reply = """
            {"people":[{"id":"n1","mood":"平静","post":{"text":"夜跑","hoursAgo":"3小时前"}}]}
        """.trimIndent()
        val parsed = WechatNearbyGenerator.parseMoodRefresh(reply, setOf("n1"), segment = "20261222#evening")
        assertEquals(3.0, parsed.updates.getValue("n1").post?.hoursAgo ?: -1.0, 0.001)
    }

    @Test fun `prompts spell hoursAgo out as a plain number of hours`() {
        val inputs = WechatNearbyGenerator.Inputs(segmentKey = "20261222#evening")
        val prompt = WechatNearbyGenerator.buildBatchPrompt(inputs, count = 6, existingNames = emptySet()).joined()
        assertTrue(prompt.contains("hoursAgo\"（几小时前发的：纯数字，单位小时"))
        val refresh = WechatNearbyGenerator.buildMoodRefreshPrompt(inputs, stale = emptyList()).joined()
        assertTrue(refresh.contains("hoursAgo\"（几小时前：纯数字，单位小时"))
    }

    @Test fun `mood refresh prompt carries chat feed and me materials plus digest annotation note`() {
        // 2026-12-25：聊天记录 / 同城动态 / 我的身份此前采集了却没人拼进提示词（空转）。
        val inputs = WechatNearbyGenerator.Inputs(
            segmentKey = "20261222#evening",
            myIdentity = "阿澈，40 岁的理发店老板",
            placeDigest = "梧桐公寓（公寓楼）",
        )
        val prompt = WechatNearbyGenerator.buildMoodRefreshPrompt(
            inputs = inputs,
            stale = emptyList(),
            materials = "\n【微信聊天记录】\n与「林夏」的聊天记录：\n……\n\n【同城动态】\n- 陈默：夜市好吵",
        ).joined()
        assertTrue(prompt.contains("【微信聊天记录】"))
        assertTrue(prompt.contains("【同城动态】"))
        assertTrue(prompt.contains("【我是谁】阿澈，40 岁的理发店老板"))
        // 地点词典注记的防回抄说明。
        assertTrue(prompt.contains("不要带括号"))
    }

    @Test fun `place name matching tolerates the type annotation echo`() {
        val valid = setOf("梧桐公寓", "猫咖啡")
        // 原文命中原样返回；注记回抄剥掉括号后命中；两者都不中返回原文（交调用方丢弃）。
        assertEquals("梧桐公寓", WechatNearbyGenerator.normalizePlaceName("梧桐公寓", valid))
        assertEquals("梧桐公寓", WechatNearbyGenerator.normalizePlaceName("梧桐公寓（公寓楼）", valid))
        assertEquals("不存在的地方", WechatNearbyGenerator.normalizePlaceName("不存在的地方", valid))
        // routine 整档校验：注记版命中后以剥后的名字落档（sanitize 是 object 内的成员扩展，作用域内调用）。
        val routine = WxNearbyRoutine(home = "梧桐公寓（公寓楼）", work = "", hangouts = listOf("猫咖啡（咖啡店）"))
        val sanitized = with(WechatNearbyGenerator) { routine.sanitize(valid) }
        assertEquals("梧桐公寓", sanitized?.home)
        assertEquals(listOf("猫咖啡"), sanitized?.hangouts)
        // 全不中 → 整档置 null。
        val bad = WxNearbyRoutine(home = "不存在的地方", work = "", hangouts = emptyList())
        assertEquals(null, with(WechatNearbyGenerator) { bad.sanitize(valid) })
    }

    // ------------------------------------------------------------------
    // 2026-12-28：世界书扫描建档的地点/作息
    // ------------------------------------------------------------------

    @Test fun `scanned placement keeps the dictionary place and sanitizes the routine`() {
        val placement = WechatNearbyGenerator.resolveScannedPlacement(
            draftPlaceName = "梧桐公寓（公寓楼）",
            draftRoutine = WxNearbyRoutine(home = "梧桐公寓", hangouts = listOf("猫咖啡")),
            validPlaceNames = setOf("梧桐公寓", "猫咖啡"),
        )
        // 注记回抄剥掉后落档；例行为白名单内的地名。
        assertEquals("梧桐公寓", placement.placeName)
        assertEquals(WxNearbyRoutine(home = "梧桐公寓", hangouts = listOf("猫咖啡")), placement.routine)
    }

    @Test fun `scanned placement falls back to contact defaults and the current routine place`() {
        // 先有联系人、地图已发 contactDefaults，再扫世界书：AI 没给地点时沿用联系人的保底作息。
        val placement = WechatNearbyGenerator.resolveScannedPlacement(
            draftPlaceName = "",
            draftRoutine = null,
            validPlaceNames = setOf("林雨的家", "工作室"),
            contactDefaults = WxContactPlaces(home = "林雨的家", work = "工作室"),
            contactPlaceAtNow = "工作室",
        )
        assertEquals("工作室", placement.placeName)
        assertEquals("林雨的家", placement.routine?.home)
        assertEquals("工作室", placement.routine?.work)
    }

    @Test fun `scanned placement drops illegal routines but keeps the raw location`() {
        // routine 任一档不在词典 → 整档置空；location 词典外保留原文（与批量生成同口径）。
        val placement = WechatNearbyGenerator.resolveScannedPlacement(
            draftPlaceName = "星河咖啡店",
            draftRoutine = WxNearbyRoutine(home = "不存在的地方"),
            validPlaceNames = setOf("星河咖啡店"),
        )
        assertNull(placement.routine)
        assertEquals("星河咖啡店", placement.placeName)
    }

    // ------------------------------------------------------------------
    // V4：时间快进与三档作息
    // ------------------------------------------------------------------

    private fun atMillis(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        java.util.Calendar.getInstance().run {
            clear()
            set(year, month - 1, day, hour, minute, 0)
            timeInMillis
        }

    @Test fun `now anchor formats full date clock and part`() {
        val now = atMillis(2026, 12, 24, 20, 30)
        assertEquals("12月24日 20:30（晚上）", WechatNearbyGenerator.nowAnchor(now))
        // 未同步：空串（调用方退化旧行）。
        assertEquals("", WechatNearbyGenerator.nowAnchor(WX_TIME_UNSYNCED))
    }

    @Test fun `elapsed anchor formats span and last refresh time`() {
        val now = atMillis(2026, 12, 24, 20, 30)
        val last = atMillis(2026, 12, 24, 19, 10)
        assertEquals("距上次刷新过去了 1 小时 20 分（上次：19:10）", WechatNearbyGenerator.elapsedAnchor(now, last))
        val halfHourAgo = atMillis(2026, 12, 24, 20, 0)
        assertEquals("距上次刷新过去了 30 分钟（上次：20:00）", WechatNearbyGenerator.elapsedAnchor(now, halfHourAgo))
        assertEquals("距上次刷新过去了 2 小时（上次：18:30）", WechatNearbyGenerator.elapsedAnchor(now, atMillis(2026, 12, 24, 18, 30)))
        // 从没刷过 / 锚点在未来：空串。
        assertEquals("", WechatNearbyGenerator.elapsedAnchor(now, 0L))
        assertEquals("", WechatNearbyGenerator.elapsedAnchor(now, now + 1))
    }

    @Test fun `batch prompt carries full time anchor routine fields and current datetime`() {
        val prompt = WechatNearbyGenerator.buildBatchPrompt(
            inputs = WechatNearbyGenerator.Inputs(
                segmentKey = "20261222#evening",
                nowMillis = atMillis(2026, 12, 24, 20, 30),
            ),
            count = 5,
            existingNames = emptySet(),
        ).joined()
        // V4 §1.4：完整时刻替换旧的时段词单行。
        assertTrue(prompt.contains("【现在是】12月24日 20:30（晚上）"))
        // V4 §2.2：routine 字段进【每人字段】与分配规则。
        assertTrue(prompt.contains("home 家（必填"))
        assertTrue(prompt.contains("homeStatus"))
        assertTrue(prompt.contains("hangouts"))
        assertTrue(prompt.contains("同一处住多人是常态"))
        assertTrue(prompt.contains("词典里没有更高档的就选最接近的"))
        // V4 §1.3：顶层 currentDatetime 进输出协议。
        assertTrue(prompt.contains("\"currentDatetime\":\"yyyy-MM-dd HH:mm\""))
        // 没带 nowMillis：退化成旧的时段词行。
        val fallback = WechatNearbyGenerator.buildBatchPrompt(
            inputs = WechatNearbyGenerator.Inputs(segmentKey = "20261222#evening"),
            count = 5,
            existingNames = emptySet(),
        ).joined()
        assertTrue(fallback.contains("【现在是】晚上"))
    }

    @Test fun `mood refresh prompt carries dual anchors routine line and place overwrite rules`() {
        val now = atMillis(2026, 12, 24, 20, 30)
        val last = atMillis(2026, 12, 24, 19, 10)
        val prompt = WechatNearbyGenerator.buildMoodRefreshPrompt(
            inputs = WechatNearbyGenerator.Inputs(
                segmentKey = "20261222#evening",
                nowMillis = now,
                refreshedAtMillis = last,
            ),
            stale = listOf(
                WechatNearbyGenerator.StalePerson(
                    id = "n1", name = "林夏",
                    routine = WxNearbyRoutine(home = "猫咖啡公寓", work = "工作室", hangouts = listOf("酒吧"), homeStatus = "在家休息"),
                    mood = "平静", moodReason = "刚送走客人", statusText = "擦杯子",
                    recentNotes = listOf("盘点库存", "新进了豆子"),
                ),
            ),
        ).joined()
        assertTrue(prompt.contains("【现在是】12月24日 20:30（晚上）"))
        assertTrue(prompt.contains("【时间推进】距上次刷新过去了 1 小时 20 分（上次：19:10）"))
        // 2026-12-28 AI 全权化：时间尺度规则（没由头原样写回 + 由头清单）。
        assertTrue(prompt.contains("距上次刷新越短，世界越该「安静」"))
        assertTrue(prompt.contains("心情一律原样写回"))
        assertTrue(prompt.contains("心情变化要有由头"))
        // 待刷新人带当前心情层（没由头原样写回的前提）。
        assertTrue(prompt.contains("心情：平静（刚送走客人）"))
        assertTrue(prompt.contains("近况：擦杯子"))
        assertTrue(prompt.contains("最近动态：盘点库存；新进了豆子"))
        // 档案行追加家 / 工作 / 常去。
        assertTrue(prompt.contains("家：猫咖啡公寓 / 工作：工作室 / 常去：酒吧"))
        // V4 §3：place 全员覆写 + 作息补齐规则。
        assertTrue(prompt.contains("place 每个人都要给"))
        assertTrue(prompt.contains("作息补齐"))
        // 2026-12-28：位置一致性硬规则（材料里有最新位置就以它为准，不硬编）。
        assertTrue(prompt.contains("placeName **必须**与该最新位置一致"))
        assertTrue(prompt.contains("不要为每人都硬编一个地点"))
        assertTrue(prompt.contains("\"currentDatetime\":\"yyyy-MM-dd HH:mm\""))
        // 从没刷过：省去【时间推进】段。
        val firstRun = WechatNearbyGenerator.buildMoodRefreshPrompt(
            inputs = WechatNearbyGenerator.Inputs(segmentKey = "20261222#evening", nowMillis = now),
            stale = emptyList(),
        ).joined()
        assertFalse(firstRun.contains("【时间推进】"))
    }

    @Test fun `mood refresh post and local events follow the time scale`() {
        val inputs = WechatNearbyGenerator.Inputs(segmentKey = "20261222#evening")
        val prompt = WechatNearbyGenerator.buildMoodRefreshPrompt(inputs, stale = emptyList()).joined()
        // post / localEvents 不再是看时间的恒比例产出，改成按时间跨度裁量。
        assertTrue(prompt.contains("post：可选，按时间跨度给"))
        assertTrue(prompt.contains("距上次刷新不足 12 小时原则上一条不发"))
        // 2026-12-28：整体三成 → 约两成，且按互动与否分档（互动标记 = 「用户已认识」）。
        assertTrue(prompt.contains("「用户已认识」的人约四成"))
        assertTrue(prompt.contains("完全没互动过的人约一成五"))
        assertTrue(prompt.contains("整体约两成"))
        assertTrue(prompt.contains("localEvents 按时间跨度给"))
        assertTrue(prompt.contains("给空数组，不硬凑"))
    }

    @Test fun `parse people carries routine and blanks invalid place refs`() {
        val reply = batchReply(
            """{"name":"林夏","home":"猫咖啡","work":"梧桐街书店","hangouts":["梧桐街书店"],"homeStatus":"在家撸猫","workStatus":"看店"}""",
            """{"name":"陈默","home":"不存在","homeStatus":"在家"}""",
            """{"name":"阿岚","home":"猫咖啡","hangouts":["不存在"]}""",
            """{"name":"苏清"}""",
        )
        val parsed = WechatNearbyGenerator.parsePeople(reply, validPlaceNames = places)
        // 合法档保留。
        val ok = parsed.people.first { it.name == "林夏" }.routine!!
        assertEquals("猫咖啡", ok.home)
        assertEquals("梧桐街书店", ok.work)
        assertEquals(listOf("梧桐街书店"), ok.hangouts)
        assertEquals("在家撸猫", ok.homeStatus)
        // 非法整档置空：home 或 hangouts 有词典外的名字 → 整档 null（V4 §2.1）。
        assertNull(parsed.people.first { it.name == "陈默" }.routine)
        assertNull(parsed.people.first { it.name == "阿岚" }.routine)
        // 没给作息的人落 null。
        assertNull(parsed.people.first { it.name == "苏清" }.routine)
        // currentDatetime 解析。
        val withTime = WechatNearbyGenerator.parsePeople(
            """{"people":[{"name":"林夏"}],"currentDatetime":"2026-12-24 20:30"}""",
        )
        assertEquals(atMillis(2026, 12, 24, 20, 30), withTime.currentDatetimeMillis)
        assertEquals(WX_TIME_UNSYNCED, WechatNearbyGenerator.parsePeople("""{"people":[{"name":"林夏"}]}""").currentDatetimeMillis)
        assertEquals(WX_TIME_UNSYNCED, WechatNearbyGenerator.parsePeople(
            """{"people":[{"name":"林夏"}],"currentDatetime":"不是时间"}""",
        ).currentDatetimeMillis)
    }

    @Test fun `apply mood refresh stamps the place and mirrors the routine`() {
        val work = WxPlace(id = "p-work", name = "工作室", type = "work", x = 0.5f, y = 0.5f)
        val home = WxPlace(id = "p-home", name = "新家", type = "home", x = 0.4f, y = 0.4f)
        val map = WxMapData(id = "m", places = listOf(work, home))
        val person = WxNearbyPerson(
            id = "n1", name = "林夏", promotedContactId = "c1",
            placeName = "猫咖啡", routine = WxNearbyRoutine(home = "旧家"),
        )
        val data = WechatData(
            contacts = listOf(WxContact(id = "c1", nickname = "林夏")),
            nearbyPeople = listOf(person),
            map = map,
        )
        val updates = mapOf(
            "n1" to WechatNearbyGenerator.MoodUpdate(
                mood = "平静",
                placeName = "工作室",
                routine = WxNearbyRoutine(home = "新家", work = "工作室"),
            ),
        )
        val out = WechatNearbyGenerator.applyMoodRefresh(
            data, updates, emptyList(), "20261222#morning", nowMillis = 5_000L,
        )
        assertEquals("工作室", out.nearbyPeople.single().placeName)
        assertEquals(5_000L, out.nearbyPeople.single().placeSetAtMillis)
        assertEquals("新家", out.nearbyPeople.single().routine?.home)
        // 转正者作息镜像进 contactDefaults（覆盖旧值）。
        assertEquals("新家", out.map!!.contactDefaults["c1"]?.home)
        assertEquals("工作室", out.map!!.contactDefaults["c1"]?.work)
        assertEquals(listOf<String>(), out.map!!.contactDefaults["c1"]?.hangouts)
    }

    @Test fun `same place does not refresh the timestamp`() {
        val map = WxMapData(id = "m", places = listOf(WxPlace(id = "p-work", name = "工作室", type = "work")))
        val person = WxNearbyPerson(id = "n1", name = "林夏", placeName = "工作室", placeSetAtMillis = 1_000L)
        val data = WechatData(nearbyPeople = listOf(person), map = map)
        val out = WechatNearbyGenerator.applyMoodRefresh(
            data,
            mapOf("n1" to WechatNearbyGenerator.MoodUpdate(mood = "平静", placeName = "工作室")),
            emptyList(), "20261222#morning", nowMillis = 5_000L,
        )
        assertEquals(1_000L, out.nearbyPeople.single().placeSetAtMillis)
    }

    @Test fun `parse mood refresh carries routine and current datetime`() {
        val reply = """
            {"people":[{"id":"n1","mood":"平静","place":"猫咖啡","home":"猫咖啡","hangouts":["不存在"],"homeStatus":"在家"},
                       {"id":"n2","mood":"愉悦","place":"不存在","home":"猫咖啡","work":"梧桐街书店"}],
             "currentDatetime":"2026-12-24 22:00"}
        """.trimIndent()
        val parsed = WechatNearbyGenerator.parseMoodRefresh(reply, setOf("n1", "n2"), setOf("猫咖啡", "梧桐街书店"), "20261224#evening")
        assertEquals(atMillis(2026, 12, 24, 22, 0), parsed.currentDatetimeMillis)
        // n1 的 hangouts 有词典外地名 → 整档置 null（保留旧值）。
        assertNull(parsed.updates["n1"]?.routine)
        // n2 的 place 非法置空，routine 合法保留。
        assertEquals("", parsed.updates["n2"]?.placeName)
        assertEquals("猫咖啡", parsed.updates["n2"]?.routine?.home)
        assertEquals("梧桐街书店", parsed.updates["n2"]?.routine?.work)
    }

    @Test fun `apply mood refresh overwrites valid place and fills routine`() {
        val segment = "20261224#evening"
        val data = WechatData(
            nearbyPeople = listOf(
                WxNearbyPerson(id = "n1", name = "林夏", placeName = "梧桐街书店"),
                WxNearbyPerson(id = "n2", name = "陈默"),
            ),
        )
        val updated = WechatNearbyGenerator.applyMoodRefresh(
            data = data,
            updates = mapOf(
                // V4 §3：合法即覆写（原来是只填空）。
                "n1" to WechatNearbyGenerator.MoodUpdate(placeName = "猫咖啡"),
                "n2" to WechatNearbyGenerator.MoodUpdate(routine = WxNearbyRoutine(home = "猫咖啡")),
            ),
            events = emptyList(),
            segment = segment,
        )
        assertEquals("猫咖啡", updated.nearbyPeople.first { it.id == "n1" }.placeName)
        assertEquals("猫咖啡", updated.nearbyPeople.first { it.id == "n2" }.routine?.home)
        // 没给合法 routine 的人保留旧值。
        assertNull(updated.nearbyPeople.first { it.id == "n1" }.routine)
    }

    @Test fun `batch prompt avatar wording follows the avatar format setting`() {
        // V5 §5.1/§5.2：avatarPrompt 不再写死英文；协议尾部带「生成结果写法」与 ${'$'}{GLOBAL_PROMPT} 引导。
        val inputs = WechatNearbyGenerator.Inputs(segmentKey = "20261222#evening")
        val zh = WechatNearbyGenerator.buildBatchPrompt(inputs, 5, emptySet(), avatarFormat = WX_AVATAR_FORMAT_ZH).joined()
        assertTrue(zh.contains("avatarPrompt 人物头像的生图提示词"))
        assertFalse(zh.contains("avatarPrompt 英文生图提示词"))
        assertTrue(zh.contains("中文自然语言描述"))
        assertTrue(zh.contains("\${GLOBAL_PROMPT} 是交给生图端的提示词"))
        val tags = WechatNearbyGenerator.buildBatchPrompt(inputs, 5, emptySet()).joined()
        assertTrue(tags.contains("danbooru 风格标签"))
    }
}