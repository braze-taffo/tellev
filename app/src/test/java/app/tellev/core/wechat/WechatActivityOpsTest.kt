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

    private val roster = listOf(
        WechatLocalFeedOps.RosterEntry(id = "n1", name = "林夏", kind = WechatLocalFeedOps.KIND_NEARBY),
        WechatLocalFeedOps.RosterEntry(id = "阿澄", name = "阿澄", kind = WechatLocalFeedOps.KIND_CONTACT),
    )
    private val candidates = listOf(
        WechatActivityOps.Candidate(id = "n1", name = "林夏", persona = "店员", mood = "愉悦"),
        WechatActivityOps.Candidate(id = "n2", name = "周叶", persona = "学生"),
        WechatActivityOps.Candidate(id = "阿澄", name = "阿澄", persona = "青梅竹马"),
    )

    private fun userActivity(maxPeople: Int = 6, startMillis: Long = now + hour) = WxActivity(
        id = "a1", title = "夜市逛吃", description = "集合后一起吃", placeName = "滨江夜市",
        startMillis = startMillis, organizerId = WX_ME, organizerKind = WechatActivityOps.ORGANIZER_ME,
        maxPeople = maxPeople, status = WechatActivityOps.STATUS_OPEN,
    )

    private fun aiActivity(maxPeople: Int = 6, organizerId: String = "n1", startMillis: Long = now + hour) = WxActivity(
        id = "a2", title = "江边夜跑", placeName = "滨江路",
        startMillis = startMillis, organizerId = organizerId, organizerKind = WechatLocalFeedOps.KIND_NEARBY,
        maxPeople = maxPeople, status = WechatActivityOps.STATUS_OPEN,
    )

    // ----------------------------------------------------------------------
    // 发布与时间档位
    // ----------------------------------------------------------------------

    @Test fun `activity info section only lands in its own group chat`() {
        val activity = userActivity().copy(groupId = "g1")
        val data = dataWith(activities = listOf(activity))
        val group = WxChat(id = "g1", type = WX_CHAT_GROUP, groupName = "夜市群", memberIds = listOf("n1"))
        val section = WechatActivityOps.activityInfoSection(data, group, now)
        assertTrue(section.startsWith("【活动信息】"))
        assertTrue(section.contains("活动：夜市逛吃"))
        // 单聊 id 恰好撞上 groupId 也不算活动群（预设模式不再误命中）。
        assertEquals("", WechatActivityOps.activityInfoSection(data, WxChat(id = "g1", type = WX_CHAT_SINGLE, contactId = "n1"), now))
        assertEquals("", WechatActivityOps.activityInfoSection(data, group.copy(id = "g2"), now))
    }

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
            placeName = "滨江夜市", startMillis = now + hour, maxPeople = 99, nowMillis = now,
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
                  {"author":"林夏","title":"江边夜跑","description":"带上水","placeName":"滨江路","inHours":3,"maxPeople":20},
                  {"author":"路人","title":"不该出现","inHours":1},
                  {"author":"阿澄","title":"坏时间","inHours":99},
                  {"author":"林夏","title":"  ","inHours":1}
                ]}
            """.trimIndent(),
            roster = roster,
            validPlaceNames = setOf("滨江路"),
            nowMillis = now,
        )
        assertEquals(1, drafts.size)
        with(drafts.single()) {
            assertEquals("n1", organizerId)
            assertEquals(WechatLocalFeedOps.KIND_NEARBY, organizerKind)
            assertEquals("滨江路", placeName)
            assertEquals(now + 3 * hour, startMillis)
            assertEquals(WechatActivityOps.MAX_PEOPLE, maxPeople)
        }
    }

    @Test fun `ai activity drafts accept textual hours and people counts`() {
        // 2026-12-25：inHours 是 Double、maxPeople 是 Int，此前整块 DTO 解码——
        // 模型写成「2小时后」「5人」会丢掉整条活动。逐字段宽容后按数字收。
        val drafts = WechatActivityOps.parseActivityDrafts(
            reply = """{"activities":[{"author":"林夏","title":"夜市凑局","placeName":"滨江路","inHours":"2小时后","maxPeople":"5人"}]}""",
            roster = roster,
            validPlaceNames = setOf("滨江路"),
            nowMillis = now,
        )
        assertEquals(1, drafts.size)
        assertEquals(now + 2 * hour, drafts.single().startMillis)
        assertEquals(5, drafts.single().maxPeople)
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

    @Test fun `recruit reply resolves names, tolerates ids and bare arrays, deduped and capped`() {
        // §4 修订：新协议 name 照抄；兼容 id 与纯字符串数组；对不回的丢、去重、截断。
        val picked = WechatActivityOps.parseRecruitReply(
            """{"participants":[{"name":"林夏","reason":"想去"},{"name":"ghost"},{"name":"周叶"},{"name":"林夏"}]}""",
            candidates = candidates,
            maxCount = 2,
            roster = roster,
        )
        assertEquals(listOf("n1", "n2"), picked)
        // 旧协议 id 形态。
        val byId = WechatActivityOps.parseRecruitReply(
            """{"participants":[{"id":"n1"},{"id":"阿澄"}]}""",
            candidates = candidates,
            maxCount = 5,
            roster = roster,
        )
        assertEquals(listOf("n1", "阿澄"), byId)
        // 纯字符串数组（名字）。
        val bare = WechatActivityOps.parseRecruitReply(
            """{"participants":["阿澄","路人"]}""",
            candidates = candidates,
            maxCount = 5,
            roster = roster,
        )
        assertEquals(listOf("阿澄"), bare)
        assertTrue(WechatActivityOps.parseRecruitReply("""{"participants":[]}""", candidates, 2, roster).isEmpty())
        assertTrue(WechatActivityOps.parseRecruitReply("没写协议", candidates, 2, roster).isEmpty())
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

    @Test fun `picked participants replace the whole list so unchecking removes people`() {
        // 2026-12-28 修复：手动选人原来走 withRecruits 的并集，弹窗里取消勾选保存后减不掉。
        val data = dataWith(activities = listOf(aiActivity(maxPeople = 6)))
        val picked = WechatActivityOps.withPickedParticipants(data, "a2", listOf("n1", "n2"))
        assertEquals(listOf("n1", "n2"), picked.activities.single().participantIds)
        // 再勾掉一个：整表替换后真的少了。
        val reduced = WechatActivityOps.withPickedParticipants(picked, "a2", listOf("n1"))
        assertEquals(listOf("n1"), reduced.activities.single().participantIds)
        // 全部取消 = 清空；超上限截断；别的活动与已结束的活动不动。
        assertEquals(0, WechatActivityOps.withPickedParticipants(reduced, "a2", emptyList()).activities.single().participantIds.size)
        val capped = WechatActivityOps.withPickedParticipants(data, "a2", listOf("n1", "n2", "n3", "n4"))
        assertEquals(listOf("n1", "n2", "n3", "n4"), capped.activities.single().participantIds)
        assertEquals(data, WechatActivityOps.withPickedParticipants(data, "missing", listOf("n1")))
        val ended = data.copy(activities = listOf(aiActivity(maxPeople = 6).copy(status = WechatActivityOps.STATUS_ENDED)))
        assertEquals(ended, WechatActivityOps.withPickedParticipants(ended, "a2", listOf("n1")))
        // 已建群的活动名单锁死（2026-12-28）：群已落地，改名单就和群成员对不上了。
        val grouped = data.copy(activities = listOf(aiActivity(maxPeople = 6).copy(groupId = "g1", participantIds = listOf("n1"))))
        assertEquals(grouped, WechatActivityOps.withPickedParticipants(grouped, "a2", listOf("n2")))
        assertEquals(grouped, WechatActivityOps.withRecruits(grouped, "a2", listOf("n2")))
    }

    // ----------------------------------------------------------------------
    // 落地微信群
    // ----------------------------------------------------------------------

    @Test fun `activity info text carries title place time organizer participants and status`() {
        // 拍板 #10：活动群上下文的恒注节。
        val activity = aiActivity(maxPeople = 6, startMillis = now + 2 * hour)
            .copy(description = "带上水", participantIds = listOf("n1", "阿澄"))
        val data = dataWith(activities = listOf(activity))
        val text = WechatActivityOps.activityInfoText(data, "群不存在", now)
        assertEquals("", text)
        // groupId 对不上返回空；下面用 withActivityGroup 建出真群再取。
        val grouped = WechatActivityOps.withActivityGroup(
            data, "a2", listOf(WechatActivityOps.OpeningLine("林夏", "嗨", senderId = "n1")), now,
        )
        val groupId = grouped.activities.single().groupId
        val block = WechatActivityOps.activityInfoText(grouped, groupId, now)
        assertTrue(block.contains("活动：江边夜跑"))
        assertTrue(block.contains("带上水"))
        assertTrue(block.contains("滨江路"))
        assertTrue(block.contains("发起人：林夏"))
        assertTrue(block.contains("报名者：林夏、阿澄"))
        assertTrue(block.contains("状态：报名中"))
        assertTrue(block.contains("小时后开始"))
        // 已开始的活动带「已开始 X 分钟」。
        val live = WechatActivityOps.activityInfoText(grouped, groupId, activity.startMillis + 5 * 60_000L)
        assertTrue(live.contains("已开始"))
        assertEquals("报名中", WechatActivityOps.statusLabel(WechatActivityOps.STATUS_OPEN))
        assertEquals("进行中", WechatActivityOps.statusLabel(WechatActivityOps.STATUS_LIVE))
        assertEquals("已结束", WechatActivityOps.statusLabel(WechatActivityOps.STATUS_ENDED))
    }

    @Test fun `group messages append ai lines for resolvable senders only`() {
        val recruited = WechatActivityOps.withRecruits(
            dataWith(activities = listOf(aiActivity())), "a2", listOf("n1", "n2"),
        )
        val grouped = WechatActivityOps.withActivityGroup(
            recruited, "a2", emptyList(), now,
        )
        val groupId = grouped.activities.single().groupId
        val updated = WechatActivityOps.withGroupMessages(
            grouped, groupId,
            listOf(
                WechatActivityOps.OpeningLine("林夏", "到啦", senderId = "n1"),
                WechatActivityOps.OpeningLine("陌生人", "我不是成员", senderId = ""),
            ),
            now + 1,
        )
        val chat = updated.chats.single()
        assertEquals(1, chat.messages.size)
        assertEquals("n1", chat.messages.single().senderId)
        assertEquals("到啦", chat.messages.single().text)
        assertTrue(chat.messages.single().fromAi)
        // 群不在档：原样返回。
        assertEquals(updated, WechatActivityOps.withGroupMessages(updated, "missing", listOf(WechatActivityOps.OpeningLine("a", "b", senderId = "n1")), now))
    }

    @Test fun `group creation keeps participants as is and records groupId`() {
        // 拍板 #9：建群不再转正，附近的人以原 id 直接进群。
        val recruited = WechatActivityOps.withRecruits(
            dataWith(activities = listOf(aiActivity())), "a2", listOf("n1", "n2"),
        )
        val lines = listOf(
            WechatActivityOps.OpeningLine("林夏", "群里好啊，几点集合？", senderId = "n1"),
            WechatActivityOps.OpeningLine("周叶", "带上水就行吧", senderId = "n2"),
        )
        val updated = WechatActivityOps.withActivityGroup(recruited, "a2", lines, now)
        // 没有任何人被转正。
        assertTrue(updated.nearbyPeople.all { it.promotedContactId == null })
        assertEquals(updated.contacts, recruited.contacts)
        // 群建好了：成员是参与者原 id，群名 = 活动标题，开场消息落在群里且归属正确。
        val chat = updated.chats.single()
        assertEquals(WX_CHAT_GROUP, chat.type)
        assertEquals("江边夜跑", chat.groupName)
        assertEquals(listOf("n1", "n2"), chat.memberIds)
        assertEquals(2, chat.messages.size)
        assertEquals("林夏", chat.messages[0].senderName)
        assertEquals("n1", chat.messages[0].senderId)
        assertEquals("n2", chat.messages[1].senderId)
        assertTrue(chat.messages.all { it.fromAi })
        // activity 记下群 id。
        assertEquals(chat.id, updated.activities.single().groupId)
        // 重复建群原样返回。
        assertEquals(updated, WechatActivityOps.withActivityGroup(updated, "a2", lines, now))
        // 没带 senderId 的行退回第一个成员（旧调用方兼容）。
        val fallback = WechatActivityOps.withActivityGroup(
            recruited.copy(chats = emptyList(), activities = listOf(aiActivity().copy(participantIds = listOf("n1", "n2")))), "a2",
            listOf(WechatActivityOps.OpeningLine("周叶", "谁都没说")),
            now,
        )
        assertEquals(fallback.chats.single().memberIds.first(), fallback.chats.single().messages.single().senderId)
    }

    @Test fun `group creation keeps existing contact participants untouched`() {
        val activity = aiActivity().copy(participantIds = listOf("阿澄"))
        val updated = WechatActivityOps.withActivityGroup(
            dataWith(activities = listOf(activity)), "a2",
            listOf(WechatActivityOps.OpeningLine("阿澄", "来来来", senderId = "阿澄")), now,
        )
        // 2026-12-26：发起人（n1 林夏）不是用户时要进群；原参与者照旧保留。
        assertEquals(listOf("n1", "阿澄"), updated.chats.single().memberIds)
        assertTrue(updated.nearbyPeople.all { it.promotedContactId == null })
    }

    @Test fun `group creation without usable members is a no-op`() {
        val activity = aiActivity().copy(participantIds = emptyList())
        val data = dataWith(activities = listOf(activity))
        assertEquals(data, WechatActivityOps.withActivityGroup(data, "a2", listOf(WechatActivityOps.OpeningLine("x", "y")), now))
        // 参与者两边都不在档（已被删）：不建群。
        val ghost = aiActivity().copy(participantIds = listOf("ghost"))
        assertEquals(dataWith(activities = listOf(ghost)), WechatActivityOps.withActivityGroup(dataWith(activities = listOf(ghost)), "a2", listOf(WechatActivityOps.OpeningLine("x", "y")), now))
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
            ctx = WxModuleContext(character = "滨江市"),
        ).joined()
        assertTrue(prompt.contains("林夏"))
        assertTrue(prompt.contains("周叶"))
        assertTrue(prompt.contains("滨江步道"))
        assertTrue(prompt.contains("江棠"))
        assertTrue(prompt.contains("晚上"))
        assertTrue(prompt.contains("不替任何人写台词"))
        // 背景材料走 ctx（拍板 #10：activityGroupContext）。
        assertTrue(prompt.contains("【世界观（角色卡）】"))
        assertTrue(prompt.contains("滨江市"))
    }

    @Test fun `encounter opening parses to lines and flattens back to text`() {
        val people = listOf(
            WechatActivityOps.Candidate(id = "n1", name = "林夏"),
            WechatActivityOps.Candidate(id = "n2", name = "周叶"),
        )
        val reply = """
            （我推开夜市的人流，看见林夏正举着糖画朝我招手）
            林夏: 江棠！这边！
            周叶：你来得正好
            旁白: 对不回人的行不要
        """.trimIndent()
        val lines = WechatActivityOps.parseOpeningLines(reply, people)
        // 首段（无冒号开头？有「（我推开…」没有冒号）不收；旁白对不回人整行丢弃。
        assertEquals(2, lines.size)
        assertEquals("n1", lines[0].senderId)
        assertEquals("林夏", lines[0].name)
        assertEquals("江棠！这边！", lines[0].text)
        assertEquals("n2", lines[1].senderId)
        // 回填正文输入框的合成文本。
        val text = WechatActivityOps.openingText(lines)
        assertTrue(text.contains("林夏：江棠！这边！"))
        assertTrue(text.contains("周叶：你来得正好"))
    }

    @Test fun `recruit prompt lists candidates by name with start time and organizer name`() {
        val prompt = WechatActivityOps.buildRecruitPrompt(
            activity = aiActivity(maxPeople = 6),
            placeName = "滨江步道",
            startLine = "12月25日 20:30（晚上）",
            organizerName = "林夏",
            candidates = listOf(WechatActivityOps.Candidate(id = "n2", name = "周叶", persona = "学生", mood = "愉悦")),
            needed = 4,
            dayPart = "晚上",
            ctx = WxModuleContext(character = "滨江市"),
        ).joined()
        assertTrue(prompt.contains("挑 4 个"))
        // §4 修订：候选 / 发起人都写名字，不再打内部 id；带开始时间。
        assertTrue(prompt.contains("周叶"))
        assertFalse(prompt.contains("n2｜"))
        assertTrue(prompt.contains("愉悦"))
        assertTrue(prompt.contains("【开始时间】12月25日 20:30（晚上）"))
        assertTrue(prompt.contains("【发起人】林夏"))
        assertTrue(prompt.contains("participants"))
        // 背景材料走 ctx（拍板 #5：RECRUIT 读 feedContext）。
        assertTrue(prompt.contains("【世界观（角色卡）】"))
    }

    @Test fun `group opening prompt is three part and parsing resolves senders`() {
        val people = listOf(
            WechatActivityOps.Candidate(id = "n1", name = "林夏", persona = "店员"),
            WechatActivityOps.Candidate(id = "n2", name = "周叶", persona = "学生"),
        )
        val prompt = WechatActivityOps.buildGroupOpeningPrompt(
            activity = aiActivity(),
            placeName = "滨江步道",
            participants = people,
            myName = "江棠",
            dayPart = "晚上",
            ctx = WxModuleContext(character = "滨江市"),
        )
        val joined = prompt.joined()
        assertTrue(joined.startsWith(wxModulePromptHead(WxModuleTaskKinds.ACTIVITY_GROUP_OPENING)))
        assertTrue(joined.contains("名字: 内容"))
        assertTrue(joined.contains("林夏"))
        assertTrue(joined.contains("【世界观（角色卡）】"))
        // validate：至少一行能解析。
        assertTrue(WechatActivityOps.hasOpeningPayload("林夏: 好啊"))
        assertFalse(WechatActivityOps.hasOpeningPayload("没有格式"))
        val lines = WechatActivityOps.parseOpeningLines("林夏: 集合啦\n陌生人: 我不是成员", people)
        assertEquals(1, lines.size)
        assertEquals("n1", lines.single().senderId)
    }

    // ----------------------------------------------------------------------
    // 性别筛选（2026-12-26）：只进提示词，app 不按结果过滤
    // ----------------------------------------------------------------------

    @Test fun `user activity stores gender requirement and clamps ratio`() {
        val updated = WechatActivityOps.withUserActivity(
            dataWith(), title = "姐妹局", description = "", placeName = "",
            startMillis = now + hour, maxPeople = 6, nowMillis = now,
            genderFilter = WechatActivityOps.GENDER_RATIO, maleRatio = 0, femaleRatio = 99,
        )
        with(updated.activities.single()) {
            assertEquals(WechatActivityOps.GENDER_RATIO, genderFilter)
            assertEquals(WechatActivityOps.RATIO_MIN, maleRatio)
            assertEquals(WechatActivityOps.RATIO_MAX, femaleRatio)
        }
        // 默认不限；旧档 / 坏值归一成不限。
        assertEquals(WechatActivityOps.GENDER_ANY, WechatActivityOps.normalizeGenderFilter(null))
        assertEquals(WechatActivityOps.GENDER_ANY, WechatActivityOps.normalizeGenderFilter("weird"))
        assertEquals(
            WechatActivityOps.GENDER_ANY,
            WechatActivityOps.withUserActivity(dataWith(), "小局", "", "", now + hour, 6, now)
                .activities.single().genderFilter,
        )
    }

    @Test fun `recruit prompt carries gender requirement and candidate genders`() {
        val activity = userActivity().copy(genderFilter = WechatActivityOps.GENDER_FEMALE_ONLY)
        val prompt = WechatActivityOps.buildRecruitPrompt(
            activity = activity,
            placeName = "滨江步道",
            startLine = "12月25日 20:30（晚上）",
            organizerName = "江棠",
            candidates = listOf(
                WechatActivityOps.Candidate(id = "n1", name = "林夏", gender = "女"),
                WechatActivityOps.Candidate(id = "n2", name = "周叶", gender = "男"),
            ),
            needed = 3,
            dayPart = "晚上",
        ).joined()
        assertTrue(prompt.contains("【性别要求】只收女性报名"))
        assertTrue(prompt.contains("按候选行标注的性别挑"))
        // 候选行带性别，AI 才能自己判。
        assertTrue(prompt.contains("林夏，女"))
        assertTrue(prompt.contains("周叶，男"))
        // 比例档给出数字比例。
        val ratio = WechatActivityOps.buildRecruitPrompt(
            activity = activity.copy(genderFilter = WechatActivityOps.GENDER_RATIO, maleRatio = 2, femaleRatio = 1),
            placeName = "",
            startLine = "",
            organizerName = "江棠",
            candidates = emptyList(),
            needed = 1,
            dayPart = "",
        ).joined()
        assertTrue(ratio.contains("男女比例约 2 : 1"))
        // 不限：不出现性别要求节，也不给挑人加限制。
        val any = WechatActivityOps.buildRecruitPrompt(
            activity = activity.copy(genderFilter = WechatActivityOps.GENDER_ANY),
            placeName = "",
            startLine = "",
            organizerName = "江棠",
            candidates = emptyList(),
            needed = 1,
            dayPart = "",
        ).joined()
        assertFalse(any.contains("【性别要求】"))
        assertFalse(any.contains("本活动的性别要求"))
    }

    @Test fun `activity info carries gender requirement`() {
        val activity = aiActivity().copy(
            genderFilter = WechatActivityOps.GENDER_RATIO, maleRatio = 1, femaleRatio = 3,
        )
        val grouped = WechatActivityOps.withActivityGroup(
            dataWith(activities = listOf(activity.copy(participantIds = listOf("n1", "n2")))),
            "a2",
            listOf(WechatActivityOps.OpeningLine("林夏", "嗨", senderId = "n1")),
            now,
        )
        val gid = grouped.activities.single().groupId
        val block = WechatActivityOps.activityInfoText(grouped, gid, now)
        assertTrue(block.contains("性别要求：男女比例约 1 : 3"))
    }

    @Test fun `deleting activity group ends the activity and clears group id`() {
        val recruited = WechatActivityOps.withRecruits(
            dataWith(activities = listOf(aiActivity())), "a2", listOf("n1", "n2"),
        )
        val grouped = WechatActivityOps.withActivityGroup(
            recruited, "a2",
            listOf(WechatActivityOps.OpeningLine("林夏", "嗨", senderId = "n1")), now,
        )
        val gid = grouped.activities.single().groupId
        val afterDelete = WechatActivityOps.withChatsRemoved(grouped, setOf(gid))
        assertTrue(afterDelete.chats.isEmpty())
        with(afterDelete.activities.single()) {
            assertEquals(WechatActivityOps.STATUS_ENDED, status)
            assertEquals("", groupId)
        }
        // 删普通会话：只过滤会话，活动不动。
        val normalChat = WxChat(id = "wx-normal", type = WX_CHAT_SINGLE, contactId = "阿澄")
        val withNormal = grouped.copy(chats = grouped.chats + normalChat)
        val afterNormal = WechatActivityOps.withChatsRemoved(withNormal, setOf("wx-normal"))
        assertEquals(withNormal.activities, afterNormal.activities)
        assertEquals(grouped.chats, afterNormal.chats)
        // 空集合 / 未命中：原样返回。
        assertEquals(grouped, WechatActivityOps.withChatsRemoved(grouped, emptySet()))
        assertEquals(grouped, WechatActivityOps.withChatsRemoved(grouped, setOf("missing")))
    }
}
