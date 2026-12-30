package app.tellev.core.wechat

import app.tellev.core.model.ChatMessage
import app.tellev.core.model.MessageRole
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class WechatRelationshipTest {

    private fun contact(
        id: String = "p1",
        nickname: String = "林芝夏",
        remark: String = "",
    ) = WxContact(id = id, nickname = nickname, remark = remark)

    private fun floor(no: Int, name: String, content: String, role: MessageRole = MessageRole.Character) =
        ChatMessage(id = "f$no", role = role, name = name, content = content, createdAtMillis = no.toLong())

    // ----------------------------------------------------------------------
    // 派生值：心 60% + 身 40%；完成 = 身心各自 ≥ 90
    // ----------------------------------------------------------------------

    @Test fun `overall weights heart 60 and body 40`() {
        val rel = WxRelationship(trust = 90, affection = 90, intimacy = 95, devotion = 95)
        assertEquals(90, rel.heart)
        assertEquals(95, rel.body)
        assertEquals(92, rel.overall)
        assertTrue(rel.complete)
    }

    @Test fun `sleeping together alone never completes the capture`() {
        // 身满心不满：肉体先行、心不在，总进度被心拖住，不亮「已攻略」。
        val rel = WxRelationship(trust = 80, affection = 60, intimacy = 95, devotion = 95)
        assertEquals(70, rel.heart)
        assertEquals(95, rel.body)
        assertEquals(80, rel.overall)
        assertFalse(rel.complete)
    }

    @Test fun `stale tracks message and floor counts`() {
        val rel = WxRelationship(messageCount = 10, storyFloorCount = 20)
        assertFalse(WechatRelationshipOps.isStale(rel, 10, 20))
        assertTrue(WechatRelationshipOps.isStale(rel, 11, 20))
        assertTrue(WechatRelationshipOps.isStale(rel, 10, 21))
    }

    @Test fun `cascade drops only the removed contacts analyses`() {
        val data = WechatData(
            relationships = mapOf(
                "p1" to WxRelationship(contactId = "p1", summary = "a"),
                "p2" to WxRelationship(contactId = "p2", summary = "b"),
            ),
        )
        val pruned = WechatRelationshipOps.run { data.withoutRelationshipsOf(setOf("p1")) }
        assertNull(pruned.relationships["p1"])
        assertEquals("b", pruned.relationships["p2"]?.summary)
        // 空集与空档都是原样返回。
        assertEquals(data, WechatRelationshipOps.run { data.withoutRelationshipsOf(emptySet()) })
        assertEquals(WechatData(), WechatRelationshipOps.run { WechatData().withoutRelationshipsOf(setOf("p1")) })
    }

    // ----------------------------------------------------------------------
    // 输出解析
    // ----------------------------------------------------------------------

    private fun goodJson() = """
        想了一下，结论如下。
        <think>internal reasoning {"trust": 1}</think>
        ```json
        {
          "stage": "暧昧期",
          "summary": "嘴上不承认，但每天等我的消息",
          "scores": { "trust": 180, "affection": 62, "intimacy": -5, "devotion": 55 },
          "notes": { "trust": "把和前任的事只告诉了我", "affection": "会吃醋", "intimacy": "牵过手", "devotion": "拒绝过别人的约" },
          "hints": ["模型多余的输出会被忽略"],
          "milestones": [
            { "kind": "kiss", "title": "初吻", "time": "2025-11-02 21:00", "detail": "天台", "quote": "闭眼", "source": "story" },
            { "kind": "meet", "title": "第一次见面", "time": "2025-10-12 20:15", "detail": "自习室借笔", "quote": "同学，借支笔", "source": "story" },
            { "kind": "unknown-kind", "title": "留下的发绳", "source": "weird" }
          ]
        }
        ```
    """

    @Test fun `parse survives fences preamble think and clamps fields`() {
        val rel = WechatRelationshipOps.parse(goodJson(), "p1")!!
        assertEquals("p1", rel.contactId)
        assertEquals("暧昧期", rel.stage)
        assertEquals("嘴上不承认，但每天等我的消息", rel.summary)
        assertEquals(100, rel.trust)
        assertEquals(62, rel.affection)
        assertEquals(0, rel.intimacy)
        assertEquals(55, rel.devotion)
        assertEquals("把和前任的事只告诉了我", rel.trustNote)
        // 里程碑按时间升序；时间不详的排最后；未知 kind / source 归位。
        assertEquals(listOf("第一次见面", "初吻", "留下的发绳"), rel.milestones.map { it.title })
        assertEquals(WX_MS_OTHER, rel.milestones[2].kind)
        assertEquals("", rel.milestones[2].source)
        assertEquals(0L, rel.milestones[2].timeMillis)
        assertTrue(rel.milestones[0].timeMillis > 0L)
    }

    @Test fun `parse tolerates missing fields and caps milestones`() {
        val rel = WechatRelationshipOps.parse("""{"summary": "还好"}""", "p1")!!
        assertEquals("还好", rel.summary)
        assertEquals(0, rel.trust)
        assertTrue(rel.milestones.isEmpty())
        val many = (1..60).joinToString(",") {
            """{"kind":"date","title":"t$it","time":"2025-01-${"%02d".format((it % 28) + 1)} 08:30"}"""
        }
        val capped = WechatRelationshipOps.parse("""{"summary":"s","milestones":[$many]}""", "p1")!!
        assertEquals(50, capped.milestones.size)
        // 完全空的 JSON（什么都没写）不算一次分析。
        assertNull(WechatRelationshipOps.parse("{}", "p1"))
        assertNull(WechatRelationshipOps.parse("没有任何 JSON", "p1"))
    }

    @Test fun `parse tolerates scores written as text or decimals and bad milestone elements`() {
        // 2026-12-25：scores 是 Int，此前整块 DTO 解码——模型写成 "75" / 62.5 / "高"
        // 会让整次分析失败。逐字段宽容：文本数字照收、小数四舍五入、解不出的落 0。
        val rel = WechatRelationshipOps.parse(
            """{"stage":"朋友","summary":"还行",
               "scores":{"trust":"75","affection":62.5,"intimacy":"高","devotion":0},
               "notes":{"trust":"说了实话"},
               "milestones":["不是对象","",{"kind":"date","title":"初见","time":"2025-05-01"}]}""",
            "p1",
        )!!
        assertEquals(75, rel.trust)
        assertEquals(63, rel.affection)
        assertEquals(0, rel.intimacy)
        assertEquals("说了实话", rel.trustNote)
        assertEquals(listOf("初见"), rel.milestones.map { it.title })
    }

    @Test fun `milestone time accepts seconds date-only and rejects garbage`() {
        assertTrue(WechatRelationshipOps.parseMilestoneTime("2025-10-12 20:15") > 0L)
        assertTrue(WechatRelationshipOps.parseMilestoneTime("2025-10-12 20:15:30") > 0L)
        assertTrue(WechatRelationshipOps.parseMilestoneTime("2025-10-12") > 0L)
        assertEquals(0L, WechatRelationshipOps.parseMilestoneTime("2025/10/12"))
        assertEquals(0L, WechatRelationshipOps.parseMilestoneTime("10-12"))
        assertEquals(0L, WechatRelationshipOps.parseMilestoneTime(""))
    }

    // ----------------------------------------------------------------------
    // 材料拼装
    // ----------------------------------------------------------------------

    @Test fun `aliases use nickname remark and display name but not single chars`() {
        assertEquals(listOf("林芝夏"), WechatRelationshipOps.contactAliases(contact(nickname = "林芝夏")))
        assertEquals(listOf("林芝夏"), WechatRelationshipOps.contactAliases(contact(nickname = "夏", remark = "林芝夏")))
        assertTrue(WechatRelationshipOps.contactAliases(contact(nickname = "夏")).isEmpty())
    }

    @Test fun `story excerpts carry matched floors the recent tail and floor times`() {
        val tagged = "<CurrentDateTime>2025-10-12 20:15</CurrentDateTime>\n林芝夏在图书馆坐下"
        val messages = listOf(
            floor(1, "Char", tagged),
            floor(2, "Char", "没有提到人的楼层"),
            floor(3, "User", "我跟林芝夏打了招呼", role = MessageRole.User),
            floor(4, "Char", "<wechat date=\"2025-10-12\" chatType=\"私聊\" chatName=\"林芝夏\">[20:20] [文本]林芝夏: 在吗</wechat>之后两人一起回家"),
        )
        val excerpt = WechatRelationshipOps.storyExcerpts(messages, listOf("林芝夏"), 10, WX_STORY_FILTER_ALL, emptyList())
        assertTrue(excerpt.text.contains("[第 1 层 · 2025-10-12 20:15] Char: 林芝夏在图书馆坐下"))
        assertTrue(excerpt.text.contains("林芝夏"))
        // 微信块剥掉，不重复进材料；块外的正文保留。
        assertFalse(excerpt.text.contains("[20:20] [文本]"))
        assertTrue(excerpt.text.contains("之后两人一起回家"))
        assertEquals(2, excerpt.matchedFloors)
        assertEquals(4, excerpt.carriedFloors) // 窗口盖住全部楼层，预算也没超
    }

    @Test fun `story excerpts follow the configured floor window`() {
        val messages = (1..10).map { floor(it, "Char", "林芝夏第$it 层") }
        val excerpt = WechatRelationshipOps.storyExcerpts(messages, listOf("林芝夏"), 3, WX_STORY_FILTER_ALL, emptyList())
        assertEquals(3, excerpt.carriedFloors)
        // 只带最近 3 层（8、9、10）：第 7 层在窗口外。
        assertTrue(excerpt.text.contains("[第 10 层"))
        assertTrue(excerpt.text.contains("[第 8 层"))
        assertFalse(excerpt.text.contains("[第 7 层"))
        assertEquals(3, excerpt.matchedFloors)
    }

    @Test fun `story excerpts honor the inside filter and greet the opening floor`() {
        val messages = listOf(
            floor(1, "Char", "开场白：林芝夏是图书馆的管理员，欢迎主角入学"), // 开场白
            floor(2, "Char", "铺垫<content>林芝夏递过一支笔</content>收尾"),
            floor(3, "Char", "没有标签的楼层，inside 模式下整层丢弃"),
        )
        // 开场白在窗口内：豁免过滤，整层带上。
        val withGreeting = WechatRelationshipOps.storyExcerpts(messages, listOf("林芝夏"), 3, WX_STORY_FILTER_INSIDE, listOf("<content>"))
        assertTrue(withGreeting.text.contains("开场白"))
        assertTrue(withGreeting.text.contains("林芝夏递过一支笔"))
        assertFalse(withGreeting.text.contains("铺垫"))
        assertFalse(withGreeting.text.contains("没有标签的楼层"))
        assertEquals(2, withGreeting.carriedFloors)
        assertEquals(2, withGreeting.matchedFloors)
        // 开场白在窗口外：不补回（与 storyLines 一致）。
        val outside = WechatRelationshipOps.storyExcerpts(messages, listOf("林芝夏"), 2, WX_STORY_FILTER_INSIDE, listOf("<content>"))
        assertFalse(outside.text.contains("开场白"))
        assertEquals(1, outside.carriedFloors)
    }

    @Test fun `story excerpts respect the budget packing from the newest floor backwards`() {
        val filler = "林芝夏" + "剧情".repeat(500) // > 800 字，每层截断后仍有 800 字
        val messages = (1..60).map { floor(it, "Char", filler) }
        val excerpt = WechatRelationshipOps.storyExcerpts(messages, listOf("林芝夏"), 60, WX_STORY_FILTER_ALL, emptyList())
        assertEquals(60, excerpt.matchedFloors)
        assertTrue(excerpt.carriedFloors < 60)
        // 从最新往回装：最新的一定在，最旧的被预算挤掉。
        assertTrue(excerpt.text.contains("[第 60 层"))
        assertFalse(excerpt.text.contains("[第 1 层"))
        // 输出保持楼层顺序。
        val numbers = Regex("""\[第 (\d+) 层""").findAll(excerpt.text).map { it.groupValues[1].toInt() }.toList()
        assertEquals(numbers.sorted(), numbers)
    }

    @Test fun `moments text keeps only this contact's footprints`() {
        val data = WechatData(
            userInfo = WxUserInfo(nickname = "zyy"),
            contacts = listOf(contact(), contact(id = "p2", nickname = "江棠阿姨")),
            moments = listOf(
                WxMomentPost(id = "1", no = 1, contactId = "p1", text = "下班了", createdAtMillis = 1760000000000L),
                WxMomentPost(id = "2", no = 2, contactId = "p2", text = "一杯酒", createdAtMillis = 1760000000000L, likes = listOf("p1")),
                WxMomentPost(id = "3", no = 3, contactId = WX_ME, text = "今天生日", createdAtMillis = 1760000000000L, comments = listOf(
                    WxMomentComment(id = "3.1", authorId = "p1", text = "生日快乐"),
                    WxMomentComment(id = "3.2", authorId = "p2", text = "又老一岁"),
                )),
            ),
        )
        val text = WechatRelationshipOps.momentsText(data, "p1")
        assertTrue(text.contains("下班了"))
        // 别人的动态只以「赞过」的身份出现一次，不混进 TA 发的动态里。
        val beforeLikes = text.substringBefore("TA 赞过的动态")
        val afterLikes = text.substringAfter("TA 赞过的动态")
        assertFalse(beforeLikes.contains("一杯酒"))
        assertTrue(afterLikes.contains("一杯酒"))
        assertTrue(text.contains("生日快乐"))
        assertFalse(text.contains("又老一岁"))
        assertEquals("", WechatRelationshipOps.momentsText(data, "nobody"))
    }

    @Test fun `system prompt carries the rules contact profile me and materials`() {
        val prompt = WechatRelationshipOps.buildSystemPrompt(
            contact = contact(remark = "小夏").copy(relation = "同学", persona = "文静"),
            userInfo = WxUserInfo(nickname = "zyy", description = "大学生"),
            chatText = "聊天行",
            momentsText = "动态行",
            storyText = "正文行",
            groupText = "群聊行",
            worldText = "世界书行",
        )
        assertTrue(prompt.contains("攻略观察员"))
        assertTrue(prompt.contains("【TA 的资料】"))
        // 提示词里只有一个身份名（昵称）；备注是用户私有展示项，不进请求。
        assertTrue(prompt.contains("名字：林芝夏"))
        assertFalse(prompt.contains("备注：小夏"))
        assertTrue(prompt.contains("关系：同学"))
        assertTrue(prompt.contains("【我】"))
        assertTrue(prompt.contains("大学生"))
        assertTrue(prompt.contains("【聊天记录】\n聊天行"))
        assertTrue(prompt.contains("【群聊】\n群聊行"))
        assertTrue(prompt.contains("【正文剧情】\n正文行"))
        assertTrue(prompt.contains("【世界设定】\n世界书行"))
        assertTrue(prompt.contains("身心都完全属于我"))
        // 全量模式：输出全部并整体替换；无已知列表段。
        assertTrue(prompt.contains("整体替换"))
        assertFalse(prompt.contains("【已知纪念日】"))
        val bare = WechatRelationshipOps.buildSystemPrompt(contact(), WxUserInfo(), "", "", "")
        assertFalse(bare.contains("【聊天记录】"))
        assertFalse(bare.contains("【群聊】"))
        assertFalse(bare.contains("【正文剧情】"))
        assertFalse(bare.contains("【世界设定】"))
    }

    @Test fun `incremental mode injects known milestones and switches the output semantics`() {
        val known = listOf(
            WxRelationshipMilestone(kind = WX_MS_MEET, title = "第一次见面", timeMillis = 1760000000000L, detail = "自习室借笔"),
            WxRelationshipMilestone(kind = WX_MS_OTHER, title = "留下的发绳"),
        )
        val text = WechatRelationshipOps.knownMilestonesText(known)
        assertTrue(text.contains("1. 「第一次见面」"))
        assertTrue(text.contains("自习室借笔"))
        assertTrue(text.contains("2. 「留下的发绳」 时间不详"))
        assertEquals("", WechatRelationshipOps.knownMilestonesText(emptyList()))
        val prompt = WechatRelationshipOps.buildSystemPrompt(
            contact(), WxUserInfo(), "", "", "",
            knownMilestonesText = text,
            milestoneIncremental = true,
        )
        assertTrue(prompt.contains("【已知纪念日】"))
        assertTrue(prompt.contains("不要再输出它们"))
        assertTrue(prompt.contains("空数组"))
        assertFalse(prompt.contains("整体替换"))
        // detail 只摘 60 字。
        val long = WechatRelationshipOps.knownMilestonesText(
            listOf(WxRelationshipMilestone(title = "t", detail = "长".repeat(100))),
        )
        assertEquals(60, Regex("""｜(长+)""").find(long)!!.groupValues[1].length)
    }

    @Test fun `group chats carry the whole window of groups the contact is in`() {
        val member = WxMessage(id = "m1", senderId = "p1", type = WX_MSG_TEXT, text = "群里说一句", createdAtMillis = 5L)
        val other = WxMessage(id = "m2", senderId = "p2", type = WX_MSG_TEXT, text = "别人也在说", createdAtMillis = 6L)
        val mine = WxMessage(id = "m3", senderId = WX_ME, type = WX_MSG_TEXT, text = "我也说", createdAtMillis = 7L)
        val data = WechatData(
            userInfo = WxUserInfo(nickname = "zyy"),
            contacts = listOf(contact(), contact(id = "p2", nickname = "江棠阿姨")),
            chats = listOf(
                WxChat(id = "g1", type = WX_CHAT_GROUP, groupName = "夜恋群", memberIds = listOf("p1", "p2"), messages = listOf(member, other, mine)),
                WxChat(id = "g2", type = WX_CHAT_GROUP, groupName = "无关群", memberIds = listOf("p2"), messages = listOf(other)),
                WxChat(id = "s1", type = WX_CHAT_SINGLE, contactId = "p1", messages = listOf(member)),
            ),
        )
        val text = WechatRelationshipOps.groupChatsText(data, "p1", 200, null)
        // TA 在的群整窗带（含别人发言），不在的群不出，单聊也不混进来。
        assertTrue(text.contains("【群聊：夜恋群】"))
        assertTrue(text.contains("群里说一句"))
        assertTrue(text.contains("别人也在说"))
        assertFalse(text.contains("无关群"))
        // limit 生效：只带每个群的最近 N 条。
        val limited = WechatRelationshipOps.groupChatsText(data, "p1", 1, null)
        assertFalse(limited.contains("群里说一句"))
        assertTrue(limited.contains("我也说"))
        assertEquals("", WechatRelationshipOps.groupChatsText(data, "nobody", 200, null))
    }

    @Test fun `merge milestones replaces fully and merges incrementally`() {
        val meet = WxRelationshipMilestone(kind = WX_MS_MEET, title = "第一次见面", timeMillis = 1000L, detail = "旧记录")
        val kiss = WxRelationshipMilestone(kind = WX_MS_KISS, title = "初吻", timeMillis = 2000L)
        val night = WxRelationshipMilestone(kind = WX_MS_NIGHT, title = "第一次发生关系", timeMillis = 3000L)
        // 全量：直接换成新结果。
        assertEquals(listOf(kiss), WechatRelationshipOps.mergeMilestones(listOf(meet), listOf(kiss), fullReplace = true))
        // 增量：旧 + 新共存（措辞不同不算同一条），按时间升序。
        val merged = WechatRelationshipOps.mergeMilestones(listOf(meet), listOf(kiss, night), fullReplace = false)
        assertEquals(listOf("第一次见面", "初吻", "第一次发生关系"), merged.map { it.title })
        // 去重：同标题同时间只留一条；同标题不同时间是两条（新旧措辞不同的事件共存）。
        val rewritten = WxRelationshipMilestone(kind = WX_MS_MEET, title = "第一次见面", timeMillis = 1000L, detail = "重写后的经过")
        val dedup = WechatRelationshipOps.mergeMilestones(listOf(meet), listOf(rewritten), fullReplace = false)
        assertEquals(1, dedup.size)
        val sameTitleDifferentTime = WxRelationshipMilestone(kind = WX_MS_MEET, title = "第一次见面", timeMillis = 500L)
        assertEquals(2, WechatRelationshipOps.mergeMilestones(listOf(meet), listOf(sameTitleDifferentTime), fullReplace = false).size)
        // 时间不详的排最后。
        val unknown = WxRelationshipMilestone(title = "留下的发绳")
        val withUnknown = WechatRelationshipOps.mergeMilestones(listOf(unknown), listOf(kiss), fullReplace = false)
        assertEquals(listOf("初吻", "留下的发绳"), withUnknown.map { it.title })
    }

    @Test fun `merge milestones past the cap drops no-time first then the oldest`() {
        val dated = (1..40).map { WxRelationshipMilestone(title = "d$it", timeMillis = it.toLong() * 1000) }
        val noTime = (1..20).map { WxRelationshipMilestone(title = "n$it") }
        val fresh = listOf(WxRelationshipMilestone(title = "new", timeMillis = 100_000L))
        val merged = WechatRelationshipOps.mergeMilestones(dated + noTime, fresh, fullReplace = false)
        // 时间不详的全部先丢：61 → 41，日期条目全都留下。
        assertEquals(41, merged.size)
        assertFalse(merged.any { it.timeMillis == 0L })
        assertTrue(merged.any { it.title == "d1" })
        assertTrue(merged.last().title == "new")
        // 时间不详的丢光了还超，才丢最旧的日期条目。
        val allDated = (1..60).map { WxRelationshipMilestone(title = "d$it", timeMillis = it.toLong() * 1000) }
        val trimmed = WechatRelationshipOps.mergeMilestones(allDated, fresh, fullReplace = false)
        assertEquals(50, trimmed.size)
        assertEquals("d12", trimmed.first().title)
        assertEquals("new", trimmed.last().title)
    }

    @Test fun `rel log prepends and caps at one hundred`() {
        val data = WechatData(relLogs = (1..100).map { WxRelLog(contactId = "p1", atMillis = it.toLong()) })
        val next = WechatRelationshipOps.run { data.withRelLog(WxRelLog(contactId = "p1", atMillis = 999L)) }
        assertEquals(100, next.relLogs.size)
        assertEquals(999L, next.relLogs.first().atMillis)
        val empty = WechatRelationshipOps.run { WechatData().withRelLog(WxRelLog(contactId = "p1")) }
        assertEquals(1, empty.relLogs.size)
    }

    // ----------------------------------------------------------------------
    // 批量分析：共享材料一次、逐人解析按 name 匹配
    // ----------------------------------------------------------------------

    @Test fun `batch prompt shares story and world once with per contact sections`() {
        val prompt = WechatRelationshipOps.buildBatchSystemPrompt(
            contacts = listOf(
                WechatRelationshipOps.BatchContactMaterial(
                    contact = contact(id = "p1", nickname = "林芝夏", remark = "小夏").copy(relation = "同学"),
                    chatText = "聊天一",
                    groupText = "",
                    momentsText = "动态一",
                ),
                WechatRelationshipOps.BatchContactMaterial(
                    contact = contact(id = "p2", nickname = "江棠"),
                    chatText = "",
                    groupText = "群聊二",
                    momentsText = "",
                    knownMilestonesText = "1. 「第一次见面」 2025-10-12",
                ),
            ),
            userInfo = WxUserInfo(nickname = "zyy", description = "大学生"),
            storyText = "正文共享",
            worldText = "世界书共享",
            milestoneIncremental = false,
        )
        // 共享材料只出现一次；私有材料各归各人。
        assertEquals(1, Regex("""【共享材料 · 正文剧情】""").findAll(prompt).count())
        assertEquals(1, Regex("""【共享材料 · 世界设定】""").findAll(prompt).count())
        assertTrue(prompt.contains("【联系人：林芝夏】"))
        assertFalse(prompt.contains("备注：小夏"))
        assertTrue(prompt.contains("【联系人：江棠】"))
        assertTrue(prompt.contains("【已知纪念日】\n1. 「第一次见面」"))
        assertFalse(prompt.contains("【群聊】\n\n"))
        // 批量输出是带 name 的数组；全量模式语义不变。
        assertTrue(prompt.contains("JSON 数组"))
        assertTrue(prompt.contains("name 抄材料里标注的名字"))
        assertTrue(prompt.contains("整体替换"))
        // 全量模式不附已知列表——上面那份属于 p2 的增量材料传入即出，这里换成全量再验证。
        val full = WechatRelationshipOps.buildBatchSystemPrompt(
            contacts = listOf(WechatRelationshipOps.BatchContactMaterial(contact(), "聊天", "", "", knownMilestonesText = "旧记录")),
            WxUserInfo(), "", "", milestoneIncremental = false,
        )
        assertFalse(full.contains("不要再输出它们"))
        val incremental = WechatRelationshipOps.buildBatchSystemPrompt(
            contacts = listOf(WechatRelationshipOps.BatchContactMaterial(contact(), "聊天", "", "", knownMilestonesText = "旧记录")),
            WxUserInfo(), "", "", milestoneIncremental = true,
        )
        assertTrue(incremental.contains("不要再输出它们"))
    }

    @Test fun `batch parse matches entries by name and drops unknown or empty ones`() {
        val contacts = listOf(contact(), contact(id = "p2", nickname = "江棠"))
        val reply = """
            <think>hidden</think>
            ```json
            [
              { "name": "林芝夏", "stage": "暧昧期", "summary": "每天等我", "scores": { "trust": 70, "affection": 60, "intimacy": 50, "devotion": 40 } },
              { "name": "不认识的人", "stage": "初识", "summary": "x", "scores": { "trust": 1, "affection": 1, "intimacy": 1, "devotion": 1 } },
              { "name": "江棠", "summary": "阿姨", "scores": { "trust": 90, "affection": 90, "intimacy": 95, "devotion": 95 } },
              { "name": "空的人" }
            ]
            ```
        """
        val parsed = WechatRelationshipOps.parseBatch(reply, contacts)
        // 匹配不上的（改了名 / 没这个人）不进结果；空条目（材料不足）也不算。
        assertEquals(setOf("p1", "p2"), parsed.keys)
        assertEquals("每天等我", parsed["p1"]?.summary)
        assertEquals(70, parsed["p1"]?.trust)
        assertEquals("阿姨", parsed["p2"]?.summary)
        assertTrue(parsed["p2"]!!.complete)
    }

    @Test fun `batch parse tolerates remark match duplicate names and single object fallback`() {
        val byRemark = listOf(contact(id = "p1", nickname = "夏夏", remark = "林芝夏"))
        val parsed = WechatRelationshipOps.parseBatch(
            """[{"name":"林芝夏","summary":"备注也认"}]""",
            byRemark,
        )
        assertEquals("备注也认", parsed["p1"]?.summary)
        // 同名两个人：先给还没匹配到的人。
        val twins = listOf(contact(id = "a", nickname = "双双"), contact(id = "b", nickname = "双双"))
        val both = WechatRelationshipOps.parseBatch(
            """[{"name":"双双","summary":"第一个"},{"name":"双双","summary":"第二个"}]""",
            twins,
        )
        assertEquals(setOf("a", "b"), both.keys)
        assertEquals("第一个", both["a"]?.summary)
        assertEquals("第二个", both["b"]?.summary)
        // 只回了一个对象（不是数组）也能解析。
        val single = WechatRelationshipOps.parseBatch(
            """{"name":"林芝夏","summary":"单对象"}""",
            listOf(contact()),
        )
        assertEquals("单对象", single["p1"]?.summary)
        // 没有 JSON：空 map，全员失败。
        assertTrue(WechatRelationshipOps.parseBatch("没有任何 JSON", listOf(contact())).isEmpty())
    }

    @Test fun `batch limits and story helpers stay aligned with single contact excerpts`() {
        assertEquals(6, WechatRelationshipOps.BATCH_MAX_CONTACTS)
        assertEquals(150, WechatRelationshipOps.BATCH_CHAT_LIMIT)
        assertEquals(150, WechatRelationshipOps.BATCH_GROUP_LIMIT)
        // 共享正文行与单人 storyExcerpts 同口径：文本一致、命中层数一致。
        val messages = listOf(
            floor(1, "Char", "林芝夏在图书馆坐下"),
            floor(2, "Char", "没有提到人的楼层"),
            floor(3, "User", "我跟林芝夏打了招呼", role = MessageRole.User),
        )
        val lines = WechatRelationshipOps.run { storyFloorLines(messages, 10, WX_STORY_FILTER_ALL, emptyList()) }
        val excerpt = WechatRelationshipOps.storyExcerpts(messages, listOf("林芝夏"), 10, WX_STORY_FILTER_ALL, emptyList())
        assertEquals(excerpt.text, lines.joinToString("\n"))
        assertEquals(2, WechatRelationshipOps.matchedFloorCount(lines, listOf("林芝夏")))
        // 预算收紧：fitStoryLines 从最新往回装，装不下的旧行丢弃。
        val filler = "字".repeat(800)
        val many = (1..60).map { no -> "[第 $no 层] Char: $filler" }
        val fitted = WechatRelationshipOps.run { fitStoryLines(many) }
        assertTrue(fitted.size < 60)
        assertTrue(fitted.first().contains("[第 ${fitted.size} 层") || fitted.last().contains("[第 60 层"))
    }

    // ----------------------------------------------------------------------
    // 不注入：分析结果永远不进提示词管道
    // ----------------------------------------------------------------------

    @Test fun `relationship data only reaches the chat prompt for topic cards`() {
        // 2026-12-27：聊天窗口要把「关系阶段」喂给话题卡的攻略话术；其他提示词（正文注入 /
        // 朋友圈 / 历史格式化）仍不得泄漏分析数据。
        val marker = "REL_MARK_xyz"
        val chat = WxChat(id = "c1", type = WX_CHAT_SINGLE, contactId = "p1", messages = listOf(
            WxMessage(id = "m1", senderId = WX_ME, type = WX_MSG_TEXT, text = "hi", createdAtMillis = 5L),
        ))
        val data = WechatData(
            userInfo = WxUserInfo(nickname = "zyy"),
            contacts = listOf(contact()),
            chats = listOf(chat),
            relationships = mapOf("p1" to WxRelationship(contactId = "p1", summary = marker)),
            relLogs = listOf(WxRelLog(contactId = "p1", message = marker)),
        )
        val settings = WechatSettings()
        // 聊天窗口（话题卡攻略）是唯一的注入点。
        assertTrue(
            WechatPromptKit.buildChatSystemPrompt(settings, data, chat, "", "", "", 0L).contains(marker),
        )
        val promptOnly = listOf(
            WechatPromptKit.storyStatusBlock(data, 10),
            WechatPromptKit.storyStatusBlock(data, 10, 10),
            WechatPromptKit.buildMomentsSystemPrompt(settings, data, "", "", "", 0L, 0L),
            WechatPromptKit.formatHistory(data, chat, 10),
        )
        promptOnly.forEach { output -> assertFalse(marker, output.contains(marker)) }
    }

    // ----------------------------------------------------------------------
    // 老存档兼容
    // ----------------------------------------------------------------------

    @Test fun `documents written before relationships load with an empty map`() = runBlocking {
        val root = Files.createTempDirectory("tellev-rel-")
        try {
            val store = WechatStore(app.tellev.core.storage.StDirectoryLayout.fromRoot(root))
            val dir = root.resolve("wechat").toFile()
            dir.mkdirs()
            java.io.File(dir, "old.json").writeText("""{"userInfo":{"nickname":"甲"}}""")
            val data = store.read("old")
            assertEquals("甲", data.userInfo.nickname)
            assertTrue(data.relationships.isEmpty())
        } finally {
            root.toFile().deleteRecursively()
        }
    }
}
