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

    private val places = setOf("p1", "p2")
    private val regions = setOf("青云宗")

    private fun batchReply(vararg people: String) =
        """{"people":[${people.joinToString(",")}]}"""

    // ------------------------------------------------------------------
    // 批量生成
    // ------------------------------------------------------------------

    @Test fun `batch prompt carries count, names, places, directive and day part`() {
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
            directive = "来几个书店的常客",
        )
        assertTrue(prompt.contains("生成 6 个人"))
        assertTrue(prompt.contains("林夏"))
        assertTrue(prompt.contains("p1"))
        assertTrue(prompt.contains("书店的常客"))
        assertTrue(prompt.contains("晚上"))
        assertTrue(prompt.contains("猫咖啡"))
        assertTrue(prompt.contains("【世界书设定】"))
        assertTrue(prompt.contains("世界书里的人物设定"))
        assertTrue(prompt.contains("女多男少"))
        assertTrue(prompt.contains("gender"))
        assertTrue(prompt.contains("figure"))
        assertTrue(prompt.contains("身材"))
    }

    @Test fun `parse people keeps nested profile and valid places`() {
        val parsed = WechatNearbyGenerator.parsePeople(
            reply = batchReply(
                """{"name":"林夏","gender":"女","placeId":"p1","avatarPrompt":"a young woman, cafe",
                    "profile":{"identity":"咖啡店主理人","appearance":"短发","figure":"身高 168，纤细匀称","personality":"温和","speechStyle":"慢条斯理","relations":"认识阿澈","bio":"经营猫咖啡"},
                    "mood":"愉悦","moodReason":"新豆子到了","statusText":"在店里等人","recentNotes":["  进了一批新豆子 ","   "]}
                """,
            ),
            validPlaceIds = places,
        )
        assertEquals(1, parsed.people.size)
        val person = parsed.people.first()
        assertEquals("林夏", person.name)
        assertEquals("女", person.gender)
        assertEquals("p1", person.placeId)
        assertEquals("咖啡店主理人", person.profile.identity)
        assertEquals("身高 168，纤细匀称", person.profile.figure)
        assertEquals("经营猫咖啡", person.profile.bio)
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
                """{"name":"林芝夏/深度","gender":"female","placeId":"p1","figure":"高挑"}""",
                """{"name":"陈默","gender":"未知","placeId":"p1"}""",
            ),
            validPlaceIds = places,
        )
        assertEquals("林芝夏", parsed.people[0].name)
        assertEquals("女", parsed.people[0].gender)
        assertEquals("高挑", parsed.people[0].profile.figure)
        assertEquals("", parsed.people[1].gender)
    }

    @Test fun `parse people falls back to flat profile fields`() {
        val parsed = WechatNearbyGenerator.parsePeople(
            reply = batchReply("""{"name":"陈默","placeId":"p1","identity":"赶稿的画师","mood":"平静","statusText":"赶稿"}"""),
            validPlaceIds = places,
        )
        assertEquals("赶稿的画师", parsed.people.first().profile.identity)
        assertEquals("平静", parsed.people.first().mood?.mood)
    }

    @Test fun `parse people drops duplicates against existing names and inside the batch`() {
        val parsed = WechatNearbyGenerator.parsePeople(
            reply = batchReply(
                """{"name":"林夏","placeId":"p1"}""",
                """{"name":"陈默","placeId":"p1"}""",
                """{"name":" 陈默 ","placeId":"p1"}""",
                """{"name":"","placeId":"p1"}""",
            ),
            existingNames = setOf("林夏"),
            validPlaceIds = places,
        )
        assertEquals(listOf("陈默"), parsed.people.map { it.name })
        assertEquals(listOf("林夏", "陈默"), parsed.droppedNames)
    }

    @Test fun `parse people blanks unknown places and ignores regions unless allowed`() {
        val parsed = WechatNearbyGenerator.parsePeople(
            reply = batchReply(
                """{"name":"苏清","placeId":"nope","region":"青云宗"}""",
            ),
            validPlaceIds = places,
        )
        assertEquals("", parsed.people.first().placeId)
        assertEquals("", parsed.people.first().region)

        val allowed = WechatNearbyGenerator.parsePeople(
            reply = batchReply("""{"name":"苏清","placeId":"p1","region":"青云宗"}"""),
            validPlaceIds = places,
            validRegions = regions,
            allowRegion = true,
        )
        assertEquals("青云宗", allowed.people.first().region)
        val unknownRegion = WechatNearbyGenerator.parsePeople(
            reply = batchReply("""{"name":"苏清","placeId":"p1","region":"魔都"}"""),
            validPlaceIds = places,
            validRegions = regions,
            allowRegion = true,
        )
        assertEquals("", unknownRegion.people.first().region)
    }

    @Test fun `parse people drops unknown mood grades and survives fences`() {
        val parsed = WechatNearbyGenerator.parsePeople(
            reply = "```json\n" + batchReply("""{"name":"阿岚","placeId":"p1","mood":"暴怒","moodReason":"被吵醒"}""") + "\n```",
            validPlaceIds = places,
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
    // 懒刷新
    // ------------------------------------------------------------------

    @Test fun `stale people are local and expired only`() {
        val segment = "20261222#evening"
        val people = listOf(
            WxNearbyPerson(id = "n1", name = "林夏", moodSegment = "20261222#afternoon", mood = WxMoodState("平静", "")),
            WxNearbyPerson(id = "n2", name = "陈默", moodSegment = segment, mood = WxMoodState("平静", "")),
            WxNearbyPerson(id = "n3", name = "苏清", moodSegment = segment, mood = null),
            WxNearbyPerson(id = "n4", name = "雾团人", region = "青云宗", moodSegment = "20261222#afternoon"),
        )
        assertEquals(listOf("n1", "n3"), WechatNearbyGenerator.stalePeople(people, segment).map { it.id })
    }

    @Test fun `parse mood refresh filters ids, moods and events`() {
        val reply = """
            {"people":[{"id":"n1","mood":"烦躁","moodReason":"被吵醒","statusText":"补觉","recentNotes":["关掉了手机"]},
                       {"id":"ghost","mood":"愉悦","moodReason":"x","statusText":"y"},
                       {"id":"n2","mood":"狂喜","moodReason":"","statusText":""}],
             "localEvents":[{"text":"今晚广场有夜市","placeId":"p1"},{"text":"地铁停运","placeId":"gone"},{}]}
        """.trimIndent()
        val parsed = WechatNearbyGenerator.parseMoodRefresh(reply, setOf("n1", "n2"), setOf("p1"), "20261222#evening")
        assertEquals(setOf("n1", "n2"), parsed.updates.keys)
        assertEquals("烦躁", parsed.updates["n1"]?.mood)
        assertEquals(listOf("关掉了手机"), parsed.updates["n1"]?.recentNotes)
        assertEquals("", parsed.updates["n2"]?.mood)
        assertEquals(2, parsed.events.size)
        assertEquals("今晚广场有夜市", parsed.events.first().text)
        assertEquals("p1", parsed.events.first().placeId)
        assertEquals("20261222#evening", parsed.events.first().segment)
        // 地点不在词典：事件保留、placeId 置空（页面显示「未知地点」）。
        assertEquals("地铁停运", parsed.events[1].text)
        assertEquals("", parsed.events[1].placeId)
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
                    moodSegment = "20261222#afternoon",
                    statusText = "擦杯子",
                    recentNotes = listOf("盘点库存"),
                ),
            ),
            localEvents = listOf(WxLocalEvent(text = "昨天的夜市", placeId = "p1", segment = "20261222#afternoon")),
        )
        val updated = WechatNearbyGenerator.applyMoodRefresh(
            data = data,
            updates = mapOf("n1" to WechatNearbyGenerator.MoodUpdate(mood = "低落", reason = "下雨没客人", statusText = "看雨")),
            events = listOf(WxLocalEvent(text = "今晚广场有夜市", placeId = "p1", segment = segment)),
            segment = segment,
        )
        val person = updated.nearbyPeople.single()
        // 心情层刷新了……
        assertEquals("低落", person.mood?.mood)
        assertEquals("下雨没客人", person.mood?.reason)
        assertEquals(segment, person.moodSegment)
        assertEquals("看雨", person.statusText)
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
    // 主动敲门
    // ------------------------------------------------------------------

    @Test fun `knock events mark greetedMe, append greeting message and bump unread`() {
        val segment = "20261222#evening"
        val data = WechatData(
            nowMillis = 5_000L,
            nearbyUnread = 1,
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
        val chat = updated.greetingChats.single()
        assertEquals("n1", chat.personId)
        assertEquals(segment, chat.lastActiveSegment)
        val message = chat.messages.single()
        assertEquals("n1", message.senderId)
        assertEquals("林夏", message.senderName)
        assertEquals(WX_MSG_TEXT, message.type)
        assertEquals("同学，你的伞落在咖啡店了", message.text)
        assertTrue(message.fromAi)
        assertEquals(5_000L, message.createdAtMillis)
        assertEquals(2, updated.nearbyUnread)
    }

    @Test fun `knock events append to an existing greeting chat`() {
        val data = WechatData(
            nowMillis = 1L,
            greetingChats = listOf(WxGreetingChat(personId = "n1", messages = listOf(WxMessage(id = "m0", senderId = "me", text = "你好")))),
            nearbyPeople = listOf(WxNearbyPerson(id = "n1", name = "林夏")),
        )
        val updated = WechatGreetingOps.applyKnockEvents(
            data,
            listOf(WechatNearbyKnock.KnockEvent("n1", "冒昧打扰", "林夏")),
            "20261222#dawn",
            1L,
        )
        assertEquals(2, updated.greetingChats.single().messages.size)
        assertEquals("me", updated.greetingChats.single().messages.first().senderId)
    }

    @Test fun `empty knock events leave the archive alone`() {
        val data = WechatData(nearbyPeople = listOf(WxNearbyPerson(id = "n1")))
        assertEquals(data, WechatGreetingOps.applyKnockEvents(data, emptyList(), "seg", 1L))
    }

    // ------------------------------------------------------------------
    // 档案合成与时段
    // ------------------------------------------------------------------

    @Test fun `archive entry content composes profile and mood layer`() {
        val person = WxNearbyPerson(
            id = "n1",
            name = "林夏",
            gender = "女",
            profile = WxNearbyProfile(identity = "咖啡店主理人", appearance = "短发", figure = "身材高挑", personality = "温和", speechStyle = "慢条斯理"),
            mood = WxMoodState("愉悦", "新豆子到了"),
            statusText = "在店里等人",
            recentNotes = listOf("进了新豆子", "换了菜单"),
        )
        val content = WechatNearbyGenerator.archiveEntryContent(person)
        assertTrue(content.contains("性别：女"))
        assertTrue(content.contains("外貌：短发"))
        assertTrue(content.contains("身材：身材高挑"))
        assertTrue(content.contains("身份：咖啡店主理人"))
        assertTrue(content.contains("性格：温和"))
        assertTrue(content.contains("说话方式：慢条斯理"))
        assertTrue(content.contains("心情：愉悦（新豆子到了）"))
        assertTrue(content.contains("最近：在店里等人"))
        assertTrue(content.contains("近况：换了菜单"))
    }

    @Test fun `archive entry content is empty without any profile`() {
        assertEquals("", WechatNearbyGenerator.archiveEntryContent(WxNearbyPerson(id = "n1", name = "林夏")))
    }

    @Test fun `persona text prefers the world book entry`() {
        val person = WxNearbyPerson(id = "n1", name = "林夏", profile = WxNearbyProfile(identity = "店长"))
        assertEquals("条目正文", WechatNearbyGenerator.personaText(person, "条目正文"))
        assertEquals("身份：店长", WechatNearbyGenerator.personaText(person, "  "))
        assertEquals("身份：店长", WechatNearbyGenerator.personaText(person, null))
    }

    @Test fun `day part labels map the four segments`() {
        assertEquals("凌晨", WechatNearbyGenerator.dayPartLabel("20261222#dawn"))
        assertEquals("上午", WechatNearbyGenerator.dayPartLabel("20261222#morning"))
        assertEquals("下午", WechatNearbyGenerator.dayPartLabel("20261222#afternoon"))
        assertEquals("晚上", WechatNearbyGenerator.dayPartLabel("20261222#evening"))
        assertEquals("", WechatNearbyGenerator.dayPartLabel(""))
    }
}
