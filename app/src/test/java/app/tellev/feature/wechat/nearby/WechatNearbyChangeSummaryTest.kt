package app.tellev.feature.wechat.nearby

import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WechatNearbyGenerator
import app.tellev.core.wechat.WxMomentPost
import app.tellev.core.wechat.WxMoodState
import app.tellev.core.wechat.WxNearbyPerson
import app.tellev.core.wechat.WxPersonChangeMark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 刷新变化提醒（V6 docs/WECHAT_NEARBY_V6_DESIGN.md §5.2–§5.4）：
 * 汇总计数 + 三个清除动作各自只清该清的。
 */
class WechatNearbyChangeSummaryTest {

    private fun person(
        id: String,
        mark: WxPersonChangeMark?,
        promotedContactId: String? = null,
    ) = WxNearbyPerson(
        id = id,
        name = "人$id",
        gender = "女",
        promotedContactId = promotedContactId,
        changeMark = mark,
    )

    private fun mark(mood: String = "", place: String = "", posts: Int = 0) =
        WxPersonChangeMark(fromMood = mood, fromPlace = place, newPosts = posts)

    // ------------------------------------------------------------------
    // 汇总计数（V6 §5.5）
    // ------------------------------------------------------------------

    @Test fun `summary counts mood moved and posts`() {
        val data = WechatData(
            nearbyPeople = listOf(
                person("a", mark(mood = "平静")),
                person("b", mark(mood = "愉悦", place = "猫咖啡")),
                person("c", mark(posts = 2)),
                person("d", null),
            ),
        )
        val summary = WechatNearbyGenerator.nearbyChangeSummary(data)
        assertEquals(2, summary.moodChanged)
        assertEquals(1, summary.moved)
        assertEquals(2, summary.newPosts)
        assertTrue(summary.any)
        // 全零 / 空档：any = false（汇总条不出现）。
        assertFalse(WechatNearbyGenerator.nearbyChangeSummary(WechatData()).any)
        assertFalse(WechatNearbyGenerator.nearbyChangeSummary(WechatData(nearbyPeople = listOf(person("a", mark())))).any)
    }

    // ------------------------------------------------------------------
    // 三个动作（V6 §5.4）
    // ------------------------------------------------------------------

    @Test fun `markChangeSeen clears only that person`() {
        val data = WechatData(nearbyPeople = listOf(person("a", mark(mood = "平静")), person("b", mark(posts = 1))))
        val next = WechatNearbyGenerator.markChangeSeen(data, "a")
        assertNull(next.nearbyPeople.first { it.id == "a" }.changeMark)
        assertEquals(1, next.nearbyPeople.first { it.id == "b" }.changeMark?.newPosts)
        // 没有标记的人：原样返回。
        assertEquals(WechatNearbyGenerator.markChangeSeen(next, "b").nearbyPeople.size, 2)
    }

    @Test fun `markMomentsSeen clears only newPosts`() {
        val data = WechatData(
            nearbyPeople = listOf(
                person("a", mark(mood = "平静", place = "猫咖啡", posts = 2)),
                person("b", mark(posts = 3), promotedContactId = "c1"),
            ),
        )
        // 按 personId 找。
        val byPerson = WechatNearbyGenerator.markMomentsSeen(data, personId = "a")
        val a = byPerson.nearbyPeople.first { it.id == "a" }
        assertEquals(0, a.changeMark?.newPosts)
        assertEquals("平静", a.changeMark?.fromMood)
        assertEquals("猫咖啡", a.changeMark?.fromPlace)
        // 按 contactId 找（转正者）：b 只有 newPosts，清完全空 → 整标记置 null。
        val byContact = WechatNearbyGenerator.markMomentsSeen(data, contactId = "c1")
        assertNull(byContact.nearbyPeople.first { it.id == "b" }.changeMark)
        // 没有新帖（只看心情 / 地点）：原样返回。
        val same = WechatNearbyGenerator.markMomentsSeen(byPerson, personId = "a")
        assertEquals(byPerson, same)
    }

    @Test fun `dismissChangeBar only hides the bar`() {
        val data = WechatData(nearbyPeople = listOf(person("a", mark(posts = 1))))
        val dismissed = WechatNearbyGenerator.dismissChangeBar(data)
        assertTrue(dismissed.nearbyChangeBarDismissed)
        // 卡片标记不动。
        assertEquals(1, dismissed.nearbyPeople.first { it.id == "a" }.changeMark?.newPosts)
        // 幂等。
        assertEquals(dismissed, WechatNearbyGenerator.dismissChangeBar(dismissed))
    }

    // ------------------------------------------------------------------
    // 横幅预览（V6 §5.7）
    // ------------------------------------------------------------------

    @Test fun `preview summary counts changes from updates`() {
        val before = listOf(
            WxNearbyPerson(id = "a", name = "a", gender = "女", mood = WxMoodState("平静", ""), placeName = "猫咖啡"),
            WxNearbyPerson(id = "b", name = "b", gender = "女", mood = WxMoodState("愉悦", "")),
        )
        val updates = mapOf(
            "a" to WechatNearbyGenerator.MoodUpdate(mood = "低落", placeName = "江边", post = WechatNearbyGenerator.MomentDraft(text = "hi")),
            "b" to WechatNearbyGenerator.MoodUpdate(mood = "愉悦"), // 心情没变。
        )
        val summary = WechatNearbyGenerator.previewChangeSummary(before, updates)
        assertEquals(1, summary.moodChanged)
        assertEquals(1, summary.moved)
        assertEquals(1, summary.newPosts)
        assertTrue(WechatNearbyGenerator.previewChangeSummary(before, emptyMap()).let { !it.any })
    }

    // ------------------------------------------------------------------
    // 落档时算变化 + 转正者主流帖（V6 §5.3 / §5.8）
    // ------------------------------------------------------------------

    private fun moodReply(id: String, mood: String, place: String = "", post: String = ""): String {
        val postJson = if (post.isBlank()) "" else ",\"post\":{\"text\":\"$post\",\"hoursAgo\":\"2\"}"
        return """{"people":[{"id":"$id","mood":"$mood","place":"$place"$postJson}]}"""
    }

    @Test fun `applyMoodRefresh accumulates marks across refreshes`() {
        val old = WxNearbyPerson(
            id = "a", name = "a", gender = "女",
            mood = WxMoodState("平静", ""),
            placeName = "猫咖啡",
            changeMark = WxPersonChangeMark(fromMood = "愉悦", newPosts = 1, atMillis = 100L),
        )
        val data = WechatData(nearbyPeople = listOf(old), nearbyChangeBarDismissed = true)
        // 连刷：心情又变（愉悦→低落），地点没动，又发一帖。fromMood 保留最早那个旧值（愉悦）。
        val next = WechatNearbyGenerator.applyMoodRefresh(
            data,
            updates = mapOf(
                "a" to WechatNearbyGenerator.MoodUpdate(
                    mood = "低落",
                    placeName = "猫咖啡",
                    post = WechatNearbyGenerator.MomentDraft(text = "第二条"),
                ),
            ),
            events = emptyList(),
            segment = "seg",
            nowMillis = 200L,
        )
        val mark = next.nearbyPeople.first().changeMark!!
        assertEquals("愉悦", mark.fromMood)
        assertEquals("", mark.fromPlace)
        assertEquals(2, mark.newPosts)
        assertEquals(200L, mark.atMillis)
        // 有新变化 → 汇总条重新弹出。
        assertFalse(next.nearbyChangeBarDismissed)
    }

    @Test fun `applyMoodRefresh keeps the mark when nothing changed and nulls it when empty`() {
        // 这轮三项都没变：沿用旧标记（不清，等用户看）。
        val old = WxNearbyPerson(
            id = "a", name = "a", gender = "女",
            mood = WxMoodState("平静", ""),
            placeName = "猫咖啡",
            changeMark = WxPersonChangeMark(fromMood = "愉悦"),
        )
        val next = WechatNearbyGenerator.applyMoodRefresh(
            WechatData(nearbyPeople = listOf(old)),
            updates = mapOf("a" to WechatNearbyGenerator.MoodUpdate(mood = "平静", placeName = "猫咖啡")),
            events = emptyList(),
            segment = "seg",
            nowMillis = 200L,
        )
        assertEquals("愉悦", next.nearbyPeople.first().changeMark?.fromMood)
        // 全空：置 null。
        val bare = WxNearbyPerson(id = "b", name = "b", gender = "女", mood = WxMoodState("平静", ""), placeName = "猫咖啡")
        val cleared = WechatNearbyGenerator.applyMoodRefresh(
            WechatData(nearbyPeople = listOf(bare)),
            updates = mapOf("b" to WechatNearbyGenerator.MoodUpdate(mood = "平静", placeName = "猫咖啡")),
            events = emptyList(),
            segment = "seg",
            nowMillis = 200L,
        )
        assertNull(cleared.nearbyPeople.first().changeMark)
    }

    @Test fun `promoted new posts land in the main moments feed`() {
        val promoted = WxNearbyPerson(id = "a", name = "a", gender = "女", promotedContactId = "c1")
        val stranger = WxNearbyPerson(id = "b", name = "b", gender = "女")
        val mainPost = WxMomentPost(id = "wxp-1", no = 5, contactId = "c1", text = "旧帖")
        val next = WechatNearbyGenerator.applyMoodRefresh(
            WechatData(moments = listOf(mainPost), nearbyPeople = listOf(promoted, stranger)),
            updates = mapOf(
                "a" to WechatNearbyGenerator.MoodUpdate(mood = "愉悦", post = WechatNearbyGenerator.MomentDraft(text = "转正者的新帖")),
                "b" to WechatNearbyGenerator.MoodUpdate(mood = "愉悦", post = WechatNearbyGenerator.MomentDraft(text = "陌生人的新帖")),
            ),
            events = emptyList(),
            segment = "seg",
            nowMillis = 1000L,
        )
        // 转正者：新帖落主流（contactId、no 接全局序号），person.moments 仍空，momentsUnread +1。
        assertEquals(2, next.moments.size)
        val landed = next.moments.last()
        assertEquals("c1", landed.contactId)
        assertEquals(6, landed.no)
        assertTrue(landed.id.startsWith("wxp-refresh-"))
        assertEquals("转正者的新帖", landed.text)
        assertTrue(next.nearbyPeople.first { it.id == "a" }.moments.isEmpty())
        assertEquals(1, next.momentsUnread)
        assertEquals(1, next.nearbyPeople.first { it.id == "a" }.changeMark?.newPosts)
        // 陌生人：仍落 person.moments。
        assertEquals("陌生人的新帖", next.nearbyPeople.first { it.id == "b" }.moments.last().text)
        assertEquals(1, next.nearbyPeople.first { it.id == "b" }.changeMark?.newPosts)
    }
}
