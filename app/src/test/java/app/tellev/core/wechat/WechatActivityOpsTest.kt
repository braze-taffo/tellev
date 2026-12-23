package app.tellev.core.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/**
 * 活动 / 临时群聊（M6）的纯逻辑：发布（用户 / AI 草稿）、时间档位、报名（召集解析 / 上限）、
 * 落地微信群（附近参与者转正 + 群消息）、状态流转（open→live→ended）、「去现场」的开场协议。
 */
class WechatActivityOpsTest {

    private val now = 1_763_600_000_000L // 2025-11-20 前后的固定微信时刻
    private val hour = 60L * 60 * 1000

    private val personA = WxNearbyPerson(id = "n1", name = "林夏", source = "generated", profile = WxNearbyProfile(identity = "店员"))
    private val personB = WxNearbyPerson(id = "n2", name = "周叶", source = "generated", profile = WxNearbyProfile(identity = "学生"))
    private val contact = WxContact(id = "阿澄", nickname = "阿澄", persona = "青梅竹马")

    private fun dataWith(
        activities: List<WxActivity> = emptyList(),
        people: List<WxNearbyPerson> = listOf(personA, personB),
        contacts: List<WxContact> = listOf(contact),
        chats: List<WxChat> = emptyList(),
    ): WechatData = WechatData(
        userInfo = WxUserInfo(nickname = "江棠"),
        nearbyPeople = people,
        contacts = contacts,
        activities = activities,
        chats = chats,
        nowMillis = now,
    )

    private val authors = mapOf(
        "n1" to WechatLocalFeedOps.FeedAuthor(id = "n1", name = "林夏", kind = WechatLocalFeedOps.KIND_NEARBY),
        "阿澄" to WechatLocalFeedOps.FeedAuthor(id = "阿澄", name = "阿澄", kind = WechatLocalFeedOps.KIND_CONTACT),
    )

    private fun userActivity(maxPeople: Int = 6, startMillis: Long = now + hour) = WxActivity(
        id = "a1", title = "夜市逛吃", description = "集合后一起吃", placeId = "p1",
        startMillis = startMillis, organizerId = WX_ME, organizerKind = WechatActivityOps.ORGANIZER_ME,
        maxPeople = maxPeople, status = WechatActivityOps.STATUS_OPEN,
    )

    private fun aiActivity(maxPeople: Int = 6, organizerId: String = "n1", startMillis: Long = now + hour) = WxActivity(
        id = "a2", title = "江边夜跑", placeId = "p2",
        startMillis = startMillis, organizerId = organizerId, organizerKind = WechatLocalFeedOps.KIND_NEARBY,
        maxPeople = maxPeople, status = WechatActivityOps.STATUS_OPEN,
    )

    // ----------------------------------------------------------------------
    // 发布与时间档位
    // ----------------------------------------------------------------------

    @Test fun `time buckets resolve to soon tonight and tomorrow`() {
        assertEquals(now + hour, WechatActivityOps.resolveStartMillis(now, WechatActivityOps.BUCKET_SOON))
        // 今晚 = 当天 20:00（没过就是它，过了就是 2 小时后）。
        val tonight = WechatActivityOps.resolveStartMillis(now, WechatActivityOps.BUCKET_TONIGHT)
        val hourOfTonight = Instant.ofEpochMilli(tonight).atZone(ZoneId.systemDefault()).hour
        assertTrue(hourOfTonight == 20 || tonight == now + 2 * hour)
        // 明天 = 次日 10:00。
        val tomorrow = WechatActivityOps.resolveStartMillis(now, WechatActivityOps.BUCKET_TOMORROW)
        val zoned = Instant.ofEpochMilli(tomorrow).atZone(ZoneId.systemDefault())
        assertEquals(10, zoned.hour)
        assertTrue(tomorrow > now)
    }

    @Test fun `user activity lands with me as organizer and clamped quota`() {
        val updated = WechatActivityOps.withUserActivity(
            dataWith(), title = "  夜市逛吃  ", description = "集合后一起吃",
            placeId = "p1", startMillis = now + hour, maxPeople = 99, nowMillis = now,
        )
        with(updated.activities.single()) {
            assertEquals("夜市逛吃", title)
            assertEquals(WX_ME, organizerId)
            assertEquals(WechatActivityOps.ORGANIZER_ME, organizerKind)
            assertEquals(WechatActivityOps.STATUS_OPEN, status)
            assertEquals(WechatActivityOps.MAX_PEOPLE, maxPeople)
        }
        assertTrue(dataWith() == WechatActivityOps.withUserActivity(dataWith(), " ", "", "", now, 6, now))
        // 下限也要兜住。
        val tiny = WechatActivityOps.withUserActivity(dataWith(), "小局", "", "", now + hour, 1, now)
        assertEquals(WechatActivityOps.MIN_PEOPLE, tiny.activities.single().maxPeople)
    }

    @Test fun `ai activity drafts parse with clamped hours and quota`() {
        val drafts = WechatActivityOps.parseActivityDrafts(
            reply = """
                {"activities":[
                  {"authorId":"n1","title":"江边夜跑","description":"带上水","placeId":"p2","inHours":3,"maxPeople":20},
                  {"authorId":"路人","title":"不该出现","inHours":1},
                  {"authorId":"阿澄","title":"坏时间","inHours":99},
                  {"authorId":"n1","title":"  ","inHours":1}
                ]}
            """.trimIndent(),
            authors = authors,
            validPlaceIds = setOf("p2"),
            nowMillis = now,
        )
        assertEquals(1, drafts.size)
        with(drafts.single()) {
            assertEquals("n1", organizerId)
            assertEquals(WechatLocalFeedOps.KIND_NEARBY, organizerKind)
            assertEquals("p2", placeId)
            assertEquals(now + 3 * hour, startMillis)
            assertEquals(WechatActivityOps.MAX_PEOPLE, maxPeople)
        }
    }

    @Test fun `ai activity drafts dedupe by organizer and title`() {
        val draft = WechatActivityOps.ActivityDraft(
            organizerId = "n1", organizerKind = WechatLocalFeedOps.KIND_NEARBY,
            title = "江边夜跑", startMillis = now + hour,
        )
        val once = WechatActivityOps.withActivityDrafts(dataWith(), listOf(draft))
        assertEquals(1, once.activities.size)
        assertEquals(1, WechatActivityOps.withActivityDrafts(once, listOf(draft)).activities.size)
    }

    // ----------------------------------------------------------------------
    // 状态流转
    // ----------------------------------------------------------------------

    @Test fun `status flows open live ended`() {
        val activity = userActivity(startMillis = now + hour)
        assertEquals(WechatActivityOps.STATUS_OPEN, WechatActivityOps.statusOf(activity, now))
        assertEquals(WechatActivityOps.STATUS_LIVE, WechatActivityOps.statusOf(activity, activity.startMillis))
        assertEquals(
            WechatActivityOps.STATUS_ENDED,
            WechatActivityOps.statusOf(activity, activity.startMillis + WechatActivityOps.DURATION_MILLIS + 1),
        )
        // 手动结束过的保持 ended（哪怕还没到点）。
        val endedEarly = activity.copy(status = WechatActivityOps.STATUS_ENDED)
        assertEquals(WechatActivityOps.STATUS_ENDED, WechatActivityOps.statusOf(endedEarly, now))
    }

    @Test fun `applyStatusFlow writes back and short circuits`() {
        val activity = userActivity(startMillis = now - 1000)
        val flowed = WechatActivityOps.applyStatusFlow(dataWith(activities = listOf(activity)), now)
        assertEquals(WechatActivityOps.STATUS_LIVE, flowed.activities.single().status)
        // 没有可流转的（还在报名中）原样返回。
        val openData = dataWith(activities = listOf(userActivity(startMillis = now + hour)))
        assertEquals(openData, WechatActivityOps.applyStatusFlow(openData, now))
    }

    @Test fun `manual end works before start and keeps group`() {
        val ended = WechatActivityOps.withEnded(dataWith(activities = listOf(userActivity())), "a1")
        assertEquals(WechatActivityOps.STATUS_ENDED, ended.activities.single().status)
        assertEquals(ended, WechatActivityOps.withEnded(ended, "missing"))
    }

    // ----------------------------------------------------------------------
    // 报名
    // ----------------------------------------------------------------------

    @Test fun `participant quota reserves organizer and user`() {
        // 用户发起：发起人 = 用户，占 1 席，上限 6 → 可收 5 个参与者。
        assertEquals(5, WechatActivityOps.participantQuota(userActivity()))
        // AI 发起：发起人与用户占 2 席。
        assertEquals(4, WechatActivityOps.participantQuota(aiActivity()))
        assertEquals(2, WechatActivityOps.participantQuota(aiActivity(), already = 2))
        assertEquals(0, WechatActivityOps.participantQuota(aiActivity(maxPeople = 2)))
    }

    @Test fun `recruit reply keeps only candidate ids, deduped and capped`() {
        val picked = WechatActivityOps.parseRecruitReply(
            """{"participants":[{"id":"n1","reason":"想去"},{"id":"ghost"},{"id":"n2"},{"id":"n1"}]}""",
            candidateIds = setOf("n1", "n2"),
            maxCount = 2,
        )
        assertEquals(listOf("n1", "n2"), picked)
        assertTrue(WechatActivityOps.parseRecruitReply("""{"participants":[]}""", setOf("n1"), 2).isEmpty())
        assertTrue(WechatActivityOps.parseRecruitReply("没写协议", setOf("n1"), 2).isEmpty())
    }

    @Test fun `recruits append distinct participants up to quota`() {
        val data = dataWith(activities = listOf(aiActivity(maxPeople = 4)))
        val full = WechatActivityOps.withRecruits(data, "a2", listOf("n1", "n2", "阿澄"))
        // 上限 4 - 2 席 = 2 个参与者，多的截掉。
        assertEquals(listOf("n1", "n2"), full.activities.single().participantIds)
        assertEquals(data, WechatActivityOps.withRecruits(data, "missing", listOf("n1")))
        // 已结束的活动不再收人。
        val ended = data.copy(activities = listOf(aiActivity().copy(status = WechatActivityOps.STATUS_ENDED)))
        assertEquals(ended, WechatActivityOps.withRecruits(ended, "a2", listOf("n1")))
    }

    // ----------------------------------------------------------------------
    // 落地微信群
    // ----------------------------------------------------------------------

    @Test fun `group creation promotes nearby participants and records groupId`() {
        val recruited = WechatActivityOps.withRecruits(
            dataWith(activities = listOf(aiActivity())), "a2", listOf("n1", "n2"),
        )
        val lines = listOf(
            WechatActivityOps.OpeningLine("林夏", "群里好啊，几点集合？"),
            WechatActivityOps.OpeningLine("周叶", "带上水就行吧"),
        )
        val updated = WechatActivityOps.withActivityGroup(recruited, "a2", lines, now)
        // 两个附近参与者都转正了。
        val promoted = updated.nearbyPeople.filter { it.promotedContactId != null }
        assertEquals(2, promoted.size)
        // 群建好了：成员是联系人 id，群名 = 活动标题，开场消息落在群里。
        val chat = updated.chats.single()
        assertEquals(WX_CHAT_GROUP, chat.type)
        assertEquals("江边夜跑", chat.groupName)
        assertEquals(2, chat.memberIds.size)
        assertTrue(chat.memberIds.all { updated.contact(it) != null })
        assertEquals(2, chat.messages.size)
        assertEquals("林夏", chat.messages[0].senderName)
        assertEquals(chat.memberIds.first(), chat.messages[0].senderId)
        assertTrue(chat.messages.all { it.fromAi })
        // activity 记下群 id。
        assertEquals(chat.id, updated.activities.single().groupId)
        // 重复建群原样返回。
        assertEquals(updated, WechatActivityOps.withActivityGroup(updated, "a2", lines, now))
    }

    @Test fun `group creation keeps existing contact participants untouched`() {
        val activity = aiActivity().copy(participantIds = listOf("阿澄"))
        val updated = WechatActivityOps.withActivityGroup(
            dataWith(activities = listOf(activity)), "a2",
            listOf(WechatActivityOps.OpeningLine("阿澄", "来来来")), now,
        )
        assertEquals(listOf("阿澄"), updated.chats.single().memberIds)
        assertTrue(updated.nearbyPeople.all { it.promotedContactId == null })
    }

    @Test fun `group creation without usable members is a no-op`() {
        val activity = aiActivity().copy(participantIds = emptyList())
        val data = dataWith(activities = listOf(activity))
        assertEquals(data, WechatActivityOps.withActivityGroup(data, "a2", listOf(WechatActivityOps.OpeningLine("x", "y")), now))
        // 已结束的不建群。
        val endedData = data.copy(activities = listOf(activity.copy(status = WechatActivityOps.STATUS_ENDED)))
        assertEquals(endedData, WechatActivityOps.withActivityGroup(endedData, "a2", listOf(WechatActivityOps.OpeningLine("林夏", "hi")), now))
    }

    @Test fun `opening lines parse name colon text up to four`() {
        val lines = WechatActivityOps.parseOpeningLines(
            """
            * 林夏: 群里好啊，几点集合？
            周叶：带上水就行吧
            （这是旁白，不该收）
            无冒号的行也不收
            """.trimIndent(),
        )
        assertEquals(2, lines.size)
        assertEquals("林夏", lines[0].name)
        assertEquals("群里好啊，几点集合？", lines[0].text)
        assertEquals("周叶", lines[1].name)
        // 超过 4 行截断。
        val many = (1..6).joinToString("\n") { "角色$it: 第$it 句" }
        assertEquals(4, WechatActivityOps.parseOpeningLines(many).size)
    }

    // ----------------------------------------------------------------------
    // 「去现场」
    // ----------------------------------------------------------------------

    @Test fun `encounter prompt carries participants place and no dialogue rule`() {
        val prompt = WechatActivityOps.buildEncounterPrompt(
            activity = aiActivity(),
            placeName = "滨江步道",
            participants = listOf(
                WechatActivityOps.Candidate(id = "n1", name = "林夏", persona = "店员"),
                WechatActivityOps.Candidate(id = "n2", name = "周叶", persona = "学生"),
            ),
            myName = "江棠",
            myPlaceName = "猫咖啡",
            dayPart = "晚上",
        )
        assertTrue(prompt.contains("林夏"))
        assertTrue(prompt.contains("周叶"))
        assertTrue(prompt.contains("滨江步道"))
        assertTrue(prompt.contains("江棠"))
        assertTrue(prompt.contains("晚上"))
        assertTrue(prompt.contains("不替任何人写台词"))
    }

    @Test fun `encounter opening strips fences and quotes`() {
        val opening = WechatActivityOps.parseEncounterOpening(
            "```json\n\"（我推开夜市的人流，看见林夏正举着糖画朝我招手）\"\n```",
        )
        assertEquals("（我推开夜市的人流，看见林夏正举着糖画朝我招手）", opening)
        assertEquals("", WechatActivityOps.parseEncounterOpening("   \n  "))
    }

    @Test fun `recruit prompt lists candidates and quota`() {
        val prompt = WechatActivityOps.buildRecruitPrompt(
            activity = aiActivity(maxPeople = 6),
            placeName = "滨江步道",
            candidates = listOf(WechatActivityOps.Candidate(id = "n1", name = "林夏", persona = "店员", mood = "愉悦")),
            needed = 4,
            myName = "江棠",
            dayPart = "晚上",
        )
        assertTrue(prompt.contains("挑 4 个"))
        assertTrue(prompt.contains("n1｜林夏"))
        assertTrue(prompt.contains("愉悦"))
        assertTrue(prompt.contains("participants"))
    }
}
