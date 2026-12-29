package app.tellev.core.wechat

import app.tellev.feature.wechat.nearby.WX_NEARBY_KEEP_TAG
import app.tellev.feature.wechat.nearby.nearbyRefreshAutoKeepTags
import app.tellev.feature.wechat.nearby.nearbyRefreshCandidates
import app.tellev.feature.wechat.nearby.nearbyRefreshDefaultKept
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 陌生人朋友圈（V2 §7）与保留 / 标签 / 换一批的纯逻辑（V2 §9）：
 * 点赞落档（写回 WxNearbyPerson.moments）、转正迁入主流并重编号、追加上限 30、
 * 换一批确认层的可刷名单 / 默认勾选 / 自动打「保留」标签、拉黑落名单。
 */
class WechatStrangerMomentsTest {

    private val now = 1_763_600_000_000L

    private fun post(id: String, no: Int, text: String = "帖子", likes: List<String> = emptyList()) = WxMomentPost(
        id = id, no = no, contactId = "", text = text, likes = likes, createdAtMillis = now - no * 1_000L,
    )

    private fun person(
        id: String = "n1",
        name: String = "林夏",
        moments: List<WxMomentPost> = listOf(post("m1", 1), post("m2", 2)),
        tags: List<String> = emptyList(),
        interacted: Boolean = false,
        source: String = "generated",
        worldBookRef: WxWorldBookRef? = null,
        promotedContactId: String? = null,
        region: String = "",
    ) = WxNearbyPerson(
        id = id, name = name, moments = moments, tags = tags, interacted = interacted,
        source = source, worldBookRef = worldBookRef, promotedContactId = promotedContactId, region = region,
    )

    private fun data(people: List<WxNearbyPerson> = listOf(person())) = WechatData(nowMillis = now, nearbyPeople = people)

    // ----------------------------------------------------------------------
    // 陌生人朋友圈：点赞落档（V2 §7.1）
    // ----------------------------------------------------------------------

    @Test fun `stranger like lands in the person's moments`() {
        val liked = WechatMomentsOps.toggleMyStrangerLike(data(), "m1")
        assertEquals(listOf(WX_MOMENT_ME), liked.nearbyPeople.single().moments.first { it.id == "m1" }.likes)
        // 主流不收陌生人的帖子。
        assertTrue(liked.moments.isEmpty())
        // 再点一次取消。
        val unliked = WechatMomentsOps.toggleMyStrangerLike(liked, "m1")
        assertTrue(unliked.nearbyPeople.single().moments.first { it.id == "m1" }.likes.isEmpty())
        // 帖子不在档原样返回。
        assertEquals(data(), WechatMomentsOps.toggleMyStrangerLike(data(), "ghost"))
    }

    @Test fun `promotion migrates person moments into the main feed renumbered`() {
        val base = WechatData(
            nowMillis = now,
            contacts = listOf(WxContact(id = "c0", nickname = "阿澄")),
            moments = listOf(WxMomentPost(id = "p9", no = 41, contactId = "c0", text = "旧帖")),
            nearbyPeople = listOf(person(moments = listOf(post("m1", 1, "早安"), post("m2", 2, "晚安")))),
        )
        val promoted = WechatGreetingOps.promoteToContact(base, "n1", now)
        val contact = promoted.contacts.first { it.nickname == "林夏" }
        // 迁入主流：编号从 nextNo（42）起、contactId 换成新联系人；此后进信息流。
        val migrated = promoted.moments.filter { it.contactId == contact.id }
        assertEquals(2, migrated.size)
        assertEquals(listOf(41, 42, 43), promoted.moments.map { it.no }.sorted())
        assertTrue(migrated.all { it.contactId != "" })
        // person 那边清空（此后帖子的真相在主流）。
        assertTrue(promoted.nearbyPeople.single().moments.isEmpty())
        assertTrue(promoted.nearbyPeople.single().promotedContactId != null)
    }

    @Test fun `appending person moments keeps the 30 cap`() {
        var moments = (1..30).map { post("m$it", it) }
        assertTrue(moments.size == WechatNearbyGenerator.PERSON_MOMENTS_CAP)
        val fresh = WxMomentPost(id = "mNew", no = 99, contactId = "", text = "新帖", createdAtMillis = now)
        moments = WechatNearbyGenerator.appendPersonMoment(moments, fresh)
        assertEquals(WechatNearbyGenerator.PERSON_MOMENTS_CAP, moments.size)
        assertTrue(moments.any { it.id == "mNew" })
        // 最旧的（createdAt 最小）被丢。
        assertFalse(moments.any { it.id == "m30" })
        assertTrue(moments.any { it.id == "m1" })
    }

    @Test fun `mood refresh fills blank places appends posts and respects the place dictionary`() {
        val segment = "20261222#evening"
        val data = WechatData(
            nowMillis = now,
            nearbyPeople = listOf(
                person(id = "n1", moments = emptyList()).copy(placeName = ""),
                person(id = "n2", moments = emptyList()).copy(placeName = "猫咖啡"),
            ),
        )
        val updates = mapOf(
            "n1" to WechatNearbyGenerator.MoodUpdate(mood = "平静", placeName = "猫咖啡"),
            "n2" to WechatNearbyGenerator.MoodUpdate(mood = "愉悦", post = WechatNearbyGenerator.MomentDraft(text = "下班了", hoursAgo = 1.0)),
        )
        val updated = WechatNearbyGenerator.applyMoodRefresh(data, updates, emptyList(), segment, nowMillis = now)
        // place 只填地点为空的人。
        assertEquals("猫咖啡", updated.nearbyPeople.first { it.id == "n1" }.placeName)
        assertEquals("猫咖啡", updated.nearbyPeople.first { it.id == "n2" }.placeName)
        // post 追加进 person.moments（不进主流）。
        val n2 = updated.nearbyPeople.first { it.id == "n2" }
        assertEquals(1, n2.moments.size)
        assertEquals("下班了", n2.moments.single().text)
        assertTrue(updated.moments.isEmpty())
    }

    // ----------------------------------------------------------------------
    // 换一批确认层 / 拉黑（V2 §9.3 / §9.5）
    // ----------------------------------------------------------------------

    @Test fun `refresh candidates exclude worldbook user created and promoted people`() {
        val people = listOf(
            person(id = "n1"),                       // 普通陌生人：可刷
            person(id = "n2", source = "worldbook", worldBookRef = WxWorldBookRef("b", "e")), // 排除
            person(id = "n3", source = "user"),      // 用户创建：排除
            person(id = "n4", promotedContactId = "c1"), // 已转正：排除
            person(id = "n5", region = "青云宗"),    // 雾团：排除
            person(id = "n6", interacted = true),    // 聊过：列出但默认不勾
            person(id = "n7", tags = listOf("技师")), // 有标签：列出但默认不勾
        )
        val candidates = nearbyRefreshCandidates(WechatData(nowMillis = now, nearbyPeople = people))
        assertEquals(listOf("n1", "n6", "n7"), candidates.map { it.id })
        // 默认勾选 = 保留：聊过 / 有标签的人。
        assertEquals(setOf("n6", "n7"), nearbyRefreshDefaultKept(candidates))
    }

    @Test fun `auto keep tags go to kept untouched people only`() {
        val candidates = listOf(
            person(id = "n1"),                        // 默认不勾（没互动没标签）
            person(id = "n2"),                        // 默认不勾
            person(id = "n3", interacted = true),     // 默认保留组
            person(id = "n4", tags = listOf("技师")), // 默认保留组
        )
        // 用户额外勾了 n2 保留（n1 不勾要刷掉）：自动打标签的只有 n2。
        assertEquals(setOf("n2"), nearbyRefreshAutoKeepTags(candidates, kept = setOf("n2", "n3", "n4")))
        // 全部保留：两个空白候选都打标签。
        assertEquals(setOf("n1", "n2"), nearbyRefreshAutoKeepTags(candidates, kept = setOf("n1", "n2", "n3", "n4")))
        // 保留组的人不重复打（本来就不刷）。
        assertEquals(emptySet<String>(), nearbyRefreshAutoKeepTags(candidates, kept = setOf("n3", "n4")))
    }

    @Test fun `tags keep people off the refresh list and stay selected by default`() {
        // 有标签的人换一批不刷；确认层默认勾着（勾 = 保留）。
        val tagged = person(tags = listOf(WX_NEARBY_KEEP_TAG))
        val candidates = nearbyRefreshCandidates(WechatData(nowMillis = now, nearbyPeople = listOf(tagged)))
        assertEquals(setOf(tagged.id), nearbyRefreshDefaultKept(candidates))
    }
}
