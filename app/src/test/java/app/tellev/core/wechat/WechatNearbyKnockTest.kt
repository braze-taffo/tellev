package app.tellev.core.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 主动敲门 v2（V2 §8 / §10.6）：候选打分与硬过滤、敲门一节（§10.6 新稿）、
 * 心情刷新 JSON 里的 knocks 解析（V2 §8.1，旧的「[敲门] 行」机制已移除）。
 */
class WechatNearbyKnockTest {

    private val now = 1_763_600_000_000L
    private val segment = "20261222#evening"

    private fun person(
        id: String = "n1",
        name: String = "林夏",
        gender: String = "女",
        mood: String = "平静",
        region: String = "",
        promotedContactId: String? = null,
        intent: String = WX_INTENT_CHAT,
        socialClass: String = "",
        placeName: String = "",
        shade: String = WX_SHADE_NONE,
    ): WxNearbyPerson = WxNearbyPerson(
        id = id, name = name, gender = gender, mood = WxMoodState(mood = mood),
        statusText = "在店里", region = region, promotedContactId = promotedContactId,
        placeName = placeName, shade = shade,
        profile = WxNearbyProfile(hidden = WxNearbyHidden(intent = intent, socialClass = socialClass)),
    )

    private fun data(
        people: List<WxNearbyPerson>,
        chats: List<WxGreetingChat> = emptyList(),
        blocklist: List<String> = emptyList(),
        genderMode: String = WX_NEARBY_GENDER_ANY,
    ): WechatData = WechatData(
        userInfo = WxUserInfo(nickname = "江棠"),
        nearbyPeople = people,
        chats = chats.map(::nearbyChat),
        nearbyBlocklist = blocklist,
        nowMillis = now,
    )

    /** 打招呼视图 → 临时会话行（阶段 1 后的存储形态）。 */
    private fun nearbyChat(chat: WxGreetingChat) = WxChat(
        id = chat.personId,
        type = WX_CHAT_SINGLE,
        contactId = chat.personId,
        nearbyPersonId = chat.personId,
        nearbyMeta = WxNearbyChatMeta(
            ended = chat.ended,
            lastActiveSegment = chat.lastActiveSegment,
            knockReason = chat.knockReason,
            knockSeen = chat.knockSeen,
            readMessageCount = chat.readMessageCount,
        ),
        messages = chat.messages,
    )

    // ----------------------------------------------------------------------
    // 候选打分（V2 §8.2）
    // ----------------------------------------------------------------------

    @Test fun `scores follow the intent mood trigger table`() {
        val base = person()
        val empty = WechatData(nowMillis = now)
        // 直接对照基准：chat + 心情平静 = 2 + 0 = 2。
        assertEquals(2, WechatGreetingOps.knockScore(base, "", empty))
        // 来意：sales/recruit +5、seekHelp +4、dating +3、其余 +2。
        assertEquals(5, WechatGreetingOps.knockScore(person(intent = WX_INTENT_SALES), "", empty))
        assertEquals(5, WechatGreetingOps.knockScore(person(intent = WX_INTENT_RECRUIT), "", empty))
        assertEquals(4, WechatGreetingOps.knockScore(person(intent = WX_INTENT_SEEK_HELP), "", empty))
        assertEquals(3, WechatGreetingOps.knockScore(person(intent = WX_INTENT_DATING), "", empty))
        assertEquals(2, WechatGreetingOps.knockScore(person(intent = WX_INTENT_NETWORK), "", empty))
        // 公众人物 −4。
        assertEquals(-2, WechatGreetingOps.knockScore(person(socialClass = "公众人物"), "", empty))
        // 心情：愉悦 +2 / 低落 −1 / 烦躁 −3 / 戒备 −5。
        assertEquals(4, WechatGreetingOps.knockScore(person(mood = "愉悦"), "", empty))
        assertEquals(1, WechatGreetingOps.knockScore(person(mood = "低落"), "", empty))
        assertEquals(-1, WechatGreetingOps.knockScore(person(mood = "烦躁"), "", empty))
        assertEquals(-3, WechatGreetingOps.knockScore(person(mood = "戒备"), "", empty))
    }

    @Test fun `solicitors are kept out of dawn knocks`() {
        val sales = person(id = "n1", intent = WX_INTENT_SALES)
        val chatty = person(id = "n2")
        assertTrue(WechatGreetingOps.whiteSolicitorAtDawn(sales, "20261222#dawn"))
        // 晚上 / 白天不受限；普通交友也不受限。
        assertFalse(WechatGreetingOps.whiteSolicitorAtDawn(sales, "20261222#evening"))
        assertFalse(WechatGreetingOps.whiteSolicitorAtDawn(sales, "20261222#morning"))
        assertFalse(WechatGreetingOps.whiteSolicitorAtDawn(chatty, "20261222#dawn"))
        // 候选列表与落档都挡：凌晨只留下白档普通交友。
        val candidates = WechatGreetingOps.knockCandidates(
            data(listOf(sales, chatty)), "20261222#dawn", minPerSegment = 1,
        )
        assertEquals(listOf("n2"), candidates.map { it.id })
        val applied = WechatGreetingOps.applyKnockEvents(
            data(listOf(sales)), listOf(WechatNearbyKnock.KnockEvent(personId = "n1", text = "在吗？")),
            "20261222#dawn", now,
        )
        assertTrue(NearbyChatStore.views(applied).isEmpty())
    }

    @Test fun `excluded people stay out of knock candidates and section`() {
        // 并发刷新时本轮要换掉的未保留名单（dropIds）：候选 / 敲门一节都不应再带上他们。
        val keep = person(id = "n1", name = "林夏")
        val drop = person(id = "n2", name = "阿澈", mood = "愉悦", intent = WX_INTENT_SALES)
        val d = data(listOf(keep, drop))
        val candidates = WechatGreetingOps.knockCandidates(
            d, segment, minPerSegment = 2, excludePersonIds = setOf("n2"),
        )
        assertEquals(listOf("n1"), candidates.map { it.id })
        val section = WechatNearbyKnock.promptSection(
            d, segment, now, minPerSegment = 2, excludePersonIds = setOf("n2"),
        )
        assertTrue(section.contains("林夏"))
        assertFalse(section.contains("阿澈"))
        assertEquals(
            "",
            WechatNearbyKnock.promptSection(
                d, segment, now, minPerSegment = 2, excludePersonIds = setOf("n1", "n2"),
            ),
        )
    }

    @Test fun `fallback opening and reason follow the intent`() {
        val sales = person(intent = WX_INTENT_SALES)
        assertTrue(WechatNearbyKnock.fallbackOpening(sales).contains("我们店最近有活动"))
        assertTrue(WechatNearbyKnock.fallbackReason(sales).contains("消费能力"))
        val recruit = person(intent = WX_INTENT_RECRUIT)
        assertTrue(WechatNearbyKnock.fallbackOpening(recruit).contains("不错的机会"))
        assertTrue(WechatNearbyKnock.fallbackReason(recruit).contains("招人"))
    }

    @Test fun `score bonuses for my like feed contact and same place`() {
        val empty = WechatData(nowMillis = now)
        // 我给 TA 朋友圈点过赞 +4。
        val liked = person().copy(moments = listOf(WxMomentPost(id = "m1", no = 1, contactId = "", text = "晚安", likes = listOf(WX_MOMENT_ME))))
        assertEquals(6, WechatGreetingOps.knockScore(liked, "", empty))
        // 我在同城动态和 TA 互动过 +2。
        val feed = WechatData(
            nowMillis = now,
            localFeed = WxLocalFeed(posts = listOf(
                WxFeedPost(id = "f1", authorId = "n1", authorKind = "nearby", text = "夜宵", likes = listOf(WX_ME)),
            )),
        )
        assertEquals(4, WechatGreetingOps.knockScore(person(), "", feed))
        // TA 此刻和我同在一个地点 +1。
        assertEquals(3, WechatGreetingOps.knockScore(person(placeName = "猫咖啡"), "猫咖啡", empty))
    }

    @Test fun `minimum guarantee falls back to lower score people`() {
        // 心情低落 = 2 − 1 = 1，低于门槛；但「每段至少 1 人」时仍然要凑一个。
        val low = WechatNearbyKnock.promptSection(data(listOf(person(mood = "低落"))), segment, now)
        assertTrue(low.contains("林夏"))
        // 有合格的人时优先用合格的（need=1 时不拉低分的凑数）。
        val mixed = data(listOf(person(name = "阿澈", mood = "愉悦"), person(mood = "低落")))
        val section = WechatNearbyKnock.promptSection(mixed, segment, now)
        assertTrue(section.contains("阿澈"))
        assertFalse(section.contains("林夏"))
    }

    @Test fun `hard filters drop fog promoted blocked and male candidates`() {
        assertEquals("", WechatNearbyKnock.promptSection(data(listOf(person(region = "青云宗"))), segment, now))
        assertEquals("", WechatNearbyKnock.promptSection(data(listOf(person(promotedContactId = "林夏"))), segment, now))
        assertEquals("", WechatNearbyKnock.promptSection(data(listOf(person()), blocklist = listOf("林夏")), segment, now))
        assertEquals("", WechatNearbyKnock.promptSection(data(listOf(person(mood = "戒备"), person(name = "阿澈", mood = "愉悦", intent = WX_INTENT_SALES))), segment, now, minPerSegment = 0))
        // 仅女性模式下的男性不进候选（世界书男性角色同理）。
        val mixed = data(listOf(person(name = "阿澈", gender = "男", intent = WX_INTENT_SALES, mood = "愉悦")))
        assertEquals("", WechatNearbyKnock.promptSection(mixed, segment, now, genderMode = WX_NEARBY_GENDER_FEMALE_ONLY))
        assertTrue(WechatNearbyKnock.promptSection(mixed, segment, now, genderMode = WX_NEARBY_GENDER_ANY).contains("阿澈"))
    }

    @Test fun `rejected max and ended sessions and same segment knocks are filtered`() {
        val rejected = person().copy(rejectedCount = 3, mood = WxMoodState("愉悦", ""))
        assertEquals("", WechatNearbyKnock.promptSection(data(listOf(rejected)), segment, now))
        val knocked = person(mood = "愉悦").copy(greetedMe = true)
        assertEquals(
            "",
            WechatNearbyKnock.promptSection(
                data(listOf(knocked), listOf(WxGreetingChat(personId = "n1", lastActiveSegment = segment))),
                segment, now,
            ),
        )
        // ended 的会话不再敲门。
        val ended = person(mood = "愉悦").copy(greetedByMe = true)
        assertEquals(
            "",
            WechatNearbyKnock.promptSection(
                data(listOf(ended), listOf(WxGreetingChat(personId = "n1", ended = true))),
                segment, now,
            ),
        )
    }

    @Test fun `candidates are ranked by score to fill the minimum`() {
        val people = listOf(
            person(id = "n1", name = "林夏", mood = "愉悦", intent = WX_INTENT_SALES), // 5+2=7
            person(id = "n2", name = "阿岚", mood = "平静", intent = WX_INTENT_DATING), // 3
            person(id = "n3", name = "陈默", mood = "愉悦", intent = WX_INTENT_CHAT), // 4
            person(id = "n4", name = "苏清", mood = "愉悦", intent = WX_INTENT_SEEK_HELP), // 6
        )
        val section = WechatNearbyKnock.promptSection(data(people), segment, now, minPerSegment = 2)
        assertTrue(section.contains("林夏"))
        assertTrue(section.contains("苏清"))
        assertFalse(section.contains("陈默"))
        assertFalse(section.contains("阿岚"))
    }

    // ----------------------------------------------------------------------
    // 敲门一节（§10.6 新稿）与 knocks JSON 协议（§8.1）
    // ----------------------------------------------------------------------

    @Test fun `prompt section teaches the new protocol`() {
        val section = WechatNearbyKnock.promptSection(data(listOf(person(mood = "愉悦"))), segment, now)
        assertTrue(section.contains("【主动敲门】"))
        assertTrue(section.contains("带招揽来意（sales / recruit）的人"))
        assertTrue(section.contains("公众人物：几乎不会主动找陌生人"))
        assertTrue(section.contains("普通人（chat / dating / curiosity / seekHelp / network）"))
        assertFalse(section.contains("灰档的人"))
        assertFalse(section.contains("黑档的人"))
        assertTrue(section.contains("【输出】每人在 knocks 里给一个对象"))
        assertTrue(section.contains("reason = 她为什么主动找用户"))
        assertTrue(section.contains("text = 她发出的第一条消息"))
        assertTrue(section.contains("江棠"))
        assertTrue(section.contains("在店里"))
        // 旧的「[敲门] 行」协议不再出现。
        assertFalse(section.contains("[敲门]"))
    }

    @Test fun `prompt section carries my recent actions and the trigger`() {
        val data = WechatData(
            userInfo = WxUserInfo(nickname = "江棠"),
            nowMillis = now,
            nearbyPeople = listOf(
                person(mood = "愉悦").copy(moments = listOf(WxMomentPost(id = "m1", no = 1, contactId = "", text = "晚安", likes = listOf(WX_MOMENT_ME)))),
            ),
            moments = listOf(
                WxMomentPost(id = "p1", no = 1, contactId = WX_ME, text = "加班到深夜", createdAtMillis = now - 3 * 3_600_000L),
            ),
        )
        val section = WechatNearbyKnock.promptSection(data, segment, now)
        assertTrue(section.contains("【我最近的动作】"))
        assertTrue(section.contains("加班到深夜"))
        assertTrue(section.contains("【触发点】用户给她的朋友圈点过赞"))
    }

    @Test fun `knock objects parse to matched persons with reason`() {
        val reply = """
            {"people":[],"localEvents":[],
             "knocks":[{"name":"林夏","reason":"看到了用户点的赞想道谢","text":"谢谢你的赞呀"},
                       {"name":"路人甲","reason":"x","text":"你好"}]}
        """.trimIndent()
        val events = WechatNearbyKnock.parseKnockEvents(
            reply,
            data(listOf(person(), person(id = "n9", name = "阿澈"))),
        )
        assertEquals(1, events.size)
        assertEquals("n1", events[0].personId)
        assertEquals("谢谢你的赞呀", events[0].text)
        assertEquals("看到了用户点的赞想道谢", events[0].reason)
        // 没给存档：只解析出事件，id 留空由调用方对。
        val bare = WechatNearbyKnock.parseKnockEvents(reply, null)
        assertEquals(2, bare.size)
        assertEquals("", bare[0].personId)
        // 坏 JSON / 缺 knocks 返回空。
        assertTrue(WechatNearbyKnock.parseKnockEvents("好的，我来生成。", null).isEmpty())
        assertTrue(WechatNearbyKnock.parseKnockEvents("""{"people":[]}""", null).isEmpty())
    }

    @Test fun `knock names with stray punctuation still match`() {
        // 2026-12-25：模型把名字写成「林夏（邻居）」/ `林 夏` 以前直接丢弃 → 走本地兜底。
        val reply = """{"knocks":[{"name":"林 夏","reason":"r","text":"hi"},{"name":"阿澈（咖啡店）","reason":"r","text":"yo"}]}"""
        val events = WechatNearbyKnock.parseKnockEvents(reply, data(listOf(person(), person(id = "n9", name = "阿澈"))))
        assertEquals(listOf("n1", "n9"), events.map { it.personId })
        assertTrue(events.none { it.fallback })
    }

    @Test fun `prompt section splits first-time greetings and follow-up messages`() {
        val fresh = person(id = "n1", name = "林夏", mood = "愉悦")
        val replied = person(id = "n2", name = "阿岚", mood = "愉悦", intent = WX_INTENT_DATING)
        val history = listOf(
            WxGreetingChat(
                personId = "n2",
                messages = listOf(
                    WxMessage(id = "g1", senderId = "n2", text = "在吗，刚看到你在附近", createdAtMillis = 1L),
                    WxMessage(id = "g2", senderId = WX_ME, text = "在的，怎么了", createdAtMillis = 2L),
                ),
            ),
        )
        val section = WechatNearbyKnock.promptSection(data(listOf(fresh, replied), history), segment, now, minPerSegment = 2)
        // 两组都在，各带自己的写法；名单总数 = 2。
        assertTrue(section.contains("【主动打招呼】（还没回过你消息的人，按第一次搭话写）"))
        assertTrue(section.contains("【主动发新消息】（已经回过你消息的人，接着之前的对话往下说）"))
        assertTrue(section.contains("text = 她发出的第一条消息"))
        assertTrue(section.contains("接着这段对话往下说，不要重新自我介绍、不要从头寒暄"))
        // B 组带聊天记录（单行 昵称: 内容），A 组的人不混进 B 记录。
        assertTrue(section.contains("【你们的聊天记录】"))
        assertTrue(section.contains("阿岚: 在吗，刚看到你在附近"))
        assertTrue(section.contains("江棠: 在的，怎么了"))
        // 不分组的旧写法不再单独存在。
        assertFalse(section.contains("发第一条打招呼"))
    }

    @Test fun `only replied people means a follow-up-only section`() {
        val replied = person(mood = "愉悦")
        val history = listOf(
            WxGreetingChat(
                personId = "n1",
                messages = listOf(
                    WxMessage(id = "g1", senderId = "n1", text = "晚安", createdAtMillis = 1L),
                    WxMessage(id = "g2", senderId = WX_ME, text = "晚安", createdAtMillis = 2L),
                ),
            ),
        )
        val section = WechatNearbyKnock.promptSection(data(listOf(replied), history), segment, now)
        assertTrue(section.contains("【主动发新消息】"))
        assertFalse(section.contains("【主动打招呼】"))
    }

    @Test fun `minimum guarantee never backfills replied people`() {
        // 回过的人分数再高也不进本地兜底：兜底是第一句搭话口吻，老会话会穿帮。
        val replied = person(name = "阿岚", mood = "愉悦", intent = WX_INTENT_SALES)
        val history = listOf(
            WxGreetingChat(
                personId = "n1",
                messages = listOf(WxMessage(id = "g1", senderId = WX_ME, text = "你好", createdAtMillis = 1L)),
            ),
        )
        val ensured = WechatGreetingOps.ensureMinimumKnocks(data(listOf(replied), history), segment, 1, now)
        // 兜底不落新消息：老会话原样（还是那一条我发的消息）。
        assertEquals(1, NearbyChatStore.view(ensured, "n1")!!.messages.size)
        // 有没回过的人时，兜底只挑他。
        val fresh = person(id = "n2", name = "林夏", mood = "平静")
        val mixed = WechatGreetingOps.ensureMinimumKnocks(
            data(listOf(replied, fresh), history), segment, 1, now,
        )
        assertEquals(1, NearbyChatStore.view(mixed, "n1")!!.messages.size)
        assertEquals(1, NearbyChatStore.view(mixed, "n2")!!.messages.size)
    }

    @Test fun `knock reason lands on the greeting chat`() {
        val data = WechatData(nowMillis = 5_000L, nearbyPeople = listOf(WxNearbyPerson(id = "n1", name = "林夏")))
        val updated = WechatGreetingOps.applyKnockEvents(
            data = data,
            events = listOf(WechatNearbyKnock.KnockEvent("n1", "谢谢你的赞呀", "林夏", "看到了用户点的赞想道谢")),
            segmentKey = segment,
            nowMillis = 5_000L,
        )
        assertEquals("看到了用户点的赞想道谢", NearbyChatStore.views(updated).single().knockReason)
        assertTrue(updated.nearbyPeople.first { it.id == "n1" }.greetedMe)
        // 新敲门在地图上还没被看到 → 徽章亮着（knockSeen=false）。
        assertFalse(NearbyChatStore.views(updated).single().knockSeen)
    }
}
