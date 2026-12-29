package app.tellev.core.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 刷新段序号与「被拒后冷 1 段」（2026-12-28）：[WechatTimeFormat.segmentIndex] /
 * [WechatTimeFormat.segmentIndexAfter] 的单调性（同日、跨日、古代负年份）与解析失败口径，
 * 以及 [WechatGreetingOps.knockEligible] 的冷却判定（同段 / 下一段不敲，再下一段恢复）。
 */
class WechatSegmentIndexTest {

    // ----------------------------------------------------------------------
    // segmentIndex / segmentIndexAfter
    // ----------------------------------------------------------------------

    @Test fun `parts are ordered within one day`() {
        val dawn = WechatTimeFormat.segmentIndex("20261222#dawn")
        val morning = WechatTimeFormat.segmentIndex("20261222#morning")
        val afternoon = WechatTimeFormat.segmentIndex("20261222#afternoon")
        val evening = WechatTimeFormat.segmentIndex("20261222#evening")
        assertTrue(dawn != null && morning != null && afternoon != null && evening != null)
        assertEquals(1, morning!! - dawn!!)
        assertEquals(1, afternoon!! - morning)
        assertEquals(1, evening!! - afternoon)
    }

    @Test fun `evening connects to the next day dawn`() {
        assertEquals(
            WechatTimeFormat.segmentIndex("20261223#dawn"),
            WechatTimeFormat.segmentIndexAfter("20261222#evening"),
        )
        val evening = WechatTimeFormat.segmentIndex("20261222#evening")!!
        assertTrue(WechatTimeFormat.segmentIndex("20261223#dawn")!! > evening)
        // 跨月 / 跨年同样单调。
        assertTrue(WechatTimeFormat.segmentIndex("20270101#dawn")!! > WechatTimeFormat.segmentIndex("20261231#evening")!!)
    }

    @Test fun `ancient negative years stay monotonic`() {
        // 古代世界观年份为负（nearbySegmentKey 用 %04d 拼出 `-6981222#evening` 这类 key）。
        val d1 = WechatTimeFormat.segmentIndex("-6981222#evening")
        val d2 = WechatTimeFormat.segmentIndex("-6981223#dawn")
        assertTrue(d1 != null && d2 != null)
        assertEquals(d1!! + 1, d2!!)
        // 同一段的任意两个时点相等。
        assertEquals(
            WechatTimeFormat.segmentIndex("-6981222#morning"),
            WechatTimeFormat.segmentIndex("-6981222#morning"),
        )
    }

    @Test fun `malformed keys parse to null`() {
        assertNull(WechatTimeFormat.segmentIndex(""))
        assertNull(WechatTimeFormat.segmentIndex("#evening"))
        assertNull(WechatTimeFormat.segmentIndex("20261222"))
        assertNull(WechatTimeFormat.segmentIndex("20261222#"))
        assertNull(WechatTimeFormat.segmentIndex("20261222#night"))
        assertNull(WechatTimeFormat.segmentIndex("2026#evening"))
        assertNull(WechatTimeFormat.segmentIndex("abcdefgh#evening"))
        assertNull(WechatTimeFormat.segmentIndexAfter("nonsense"))
    }

    // ----------------------------------------------------------------------
    // 被拒冷却：同段 / 下一段不敲，再下一段恢复
    // ----------------------------------------------------------------------

    private fun person(): WxNearbyPerson = WxNearbyPerson(
        id = "n1",
        name = "林夏",
        gender = "女",
        profile = WxNearbyProfile(hidden = WxNearbyHidden(intent = WX_INTENT_CHAT)),
    )

    @Test fun `rejected person cools down for the rejected segment and the next one`() {
        val rejectedAt = "20261222#evening"
        val p = person().copy(rejectedCount = 1, rejectedSegment = rejectedAt)
        // 刚被拒的同一段：不敲。
        assertFalse(WechatGreetingOps.knockEligible(p, rejectedAt))
        // 紧接的下一段（跨日 evening → 次日 dawn）：仍不敲。
        assertFalse(WechatGreetingOps.knockEligible(p, "20261223#dawn"))
        // 再下一段恢复。
        assertTrue(WechatGreetingOps.knockEligible(p, "20261223#morning"))
        // 没被拒过的人不受影响。
        assertTrue(WechatGreetingOps.knockEligible(person(), rejectedAt))
    }

    @Test fun `unreadable rejected segment means no cooldown`() {
        assertTrue(WechatGreetingOps.knockEligible(person().copy(rejectedSegment = "garbage"), "20261222#evening"))
        assertTrue(WechatGreetingOps.knockEligible(person(), "garbage"))
    }
}