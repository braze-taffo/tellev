package app.tellev.core.wechat

import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 动态状态单源（2026-12-28）：[WechatRoutine.effectivePlace] 对「有附近档案的人」的委托、
 * [WechatRoutine.effectiveNearby] 的 placeFresh 分支（剧情 / 私聊刚写的位置不被作息冲掉）。
 */
class WechatRoutineResolverTest {

    private val places = arrayOf(
        WxPlace(id = "p-home", name = "林雨的家"),
        WxPlace(id = "p-work", name = "工作室"),
        WxPlace(id = "p-cafe", name = "猫咖啡"),
        WxPlace(id = "p-remote", name = "老宅", region = "江城"),
    )

    private fun at(year: Int, month: Int, day: Int, hour: Int): Long =
        Calendar.getInstance().run {
            clear()
            set(year, month - 1, day, hour, 0, 0)
            timeInMillis
        }

    private val morning = at(2026, 12, 22, 9)
    private val afternoon = at(2026, 12, 22, 15)

    private fun data(vararg people: WxNearbyPerson, contacts: List<WxContact> = emptyList()) = WechatData(
        contacts = contacts,
        nearbyPeople = people.toList(),
        map = WxMapData(
            id = "map-1",
            places = places.toList(),
            contactDefaults = mapOf("c1" to WxContactPlaces(home = "林雨的家", work = "工作室")),
        ),
        nowMillis = afternoon,
    )

    private val routine = WxNearbyRoutine(home = "林雨的家", work = "工作室")

    private fun promoted(
        placeName: String = "",
        region: String = "",
        moodSegment: String = "",
        placeSetAt: Long = 0L,
        routine: WxNearbyRoutine? = this.routine,
    ) = WxNearbyPerson(
        id = "n1", name = "林雨", promotedContactId = "c1",
        placeName = placeName, region = region, moodSegment = moodSegment,
        placeSetAtMillis = placeSetAt, routine = routine,
    )

    private fun contact() = WxContact(id = "c1", nickname = "林雨")

    @Test fun `fresh archive place wins over the routine`() {
        val d = data(promoted(placeName = "猫咖啡", moodSegment = "20261222#afternoon"), contacts = listOf(contact()))
        assertEquals("猫咖啡" to "", WechatRoutine.effectivePlace(d, contact(), afternoon))
    }

    @Test fun `fresh place keeps the archive even when the mood is a segment behind`() {
        // 剧情 / 私聊刚写了位置、心情还没刷到这一段：不能拿作息把剧情刚定的位置冲掉。
        val p = promoted(placeName = "猫咖啡", moodSegment = "20261222#morning", placeSetAt = afternoon)
        assertNull(WechatRoutine.effectiveNearby(data(p), p, afternoon))
        val d = data(p, contacts = listOf(contact()))
        assertEquals("猫咖啡" to "", WechatRoutine.effectivePlace(d, contact(), afternoon))
    }

    @Test fun `expired archive falls back to the routine`() {
        val p = promoted(placeName = "猫咖啡", moodSegment = "20261222#morning", placeSetAt = morning)
        val d = data(p, contacts = listOf(contact()))
        assertEquals("工作室", WechatRoutine.effectiveNearby(d, p, afternoon)?.first)
        assertEquals("工作室" to "", WechatRoutine.effectivePlace(d, contact(), afternoon))
    }

    @Test fun `legacy zero place time falls back to the mood segment`() {
        // 老档（placeSetAtMillis=0）：新鲜度回落 moodSegment，保持 2026-12-28 之前的行为。
        val fresh = promoted(placeName = "猫咖啡", moodSegment = "20261222#afternoon")
        assertNull(WechatRoutine.effectiveNearby(data(fresh), fresh, afternoon))
        val stale = promoted(placeName = "猫咖啡", moodSegment = "20261222#morning")
        assertEquals("工作室", WechatRoutine.effectiveNearby(data(stale), stale, afternoon)?.first)
    }

    @Test fun `archive region surfaces when there is no local place`() {
        val p = promoted(placeName = "", region = "江城", routine = null)
        val d = data(p, contacts = listOf(contact()))
        assertEquals("" to "江城", WechatRoutine.effectivePlace(d, contact(), afternoon))
    }

    @Test fun `archive without any place falls through to the contact legacy chain`() {
        // 档案什么都没有（老档 / 关联失败）：回落联系人的剧情标签链，不再编位置。
        val p = promoted(placeName = "", region = "", routine = null)
        val labeled = contact().copy(
            placeName = "猫咖啡",
            placeSource = WechatLocationOps.SOURCE_STORY,
            placeSetAtMillis = afternoon,
        )
        val d = data(p, contacts = listOf(labeled))
        assertEquals("猫咖啡" to "", WechatRoutine.effectivePlace(d, labeled, afternoon))
        // 联系人也没有标签：旧链回落到保底作息（c1 下午 = 工作）。
        assertEquals("工作室" to "", WechatRoutine.effectivePlace(data(p, contacts = listOf(contact())), contact(), afternoon))
    }

    // ------------------------------------------------------------------
    // displayNearbyPlaceName（2026-12-28）：扫描档案没地点时的显示兜底
    // ------------------------------------------------------------------

    @Test fun `display place falls back to the linked contact routine`() {
        // 世界书扫描档案没有地点、但已关联联系人：列表显示联系人保底作息（下午 = 工作）。
        val p = promoted(placeName = "", routine = null)
        val d = data(p, contacts = listOf(contact()))
        assertEquals("工作室", WechatRoutine.displayNearbyPlaceName(d, p, afternoon))
    }

    @Test fun `display place prefers the archive routine over the contact defaults`() {
        // 档案自己在档但过段：作息回落优先，不能被联系人的 contactDefaults 抢走。
        val p = promoted(
            placeName = "",
            moodSegment = "20261222#morning",
            placeSetAt = morning,
            routine = WxNearbyRoutine(work = "猫咖啡"),
        )
        val d = data(p, contacts = listOf(contact()))
        assertEquals("猫咖啡", WechatRoutine.displayNearbyPlaceName(d, p, afternoon))
    }

    @Test fun `display place keeps the archived place and blanks when there is nothing`() {
        val archived = promoted(placeName = "猫咖啡", moodSegment = "20261222#afternoon")
        assertEquals(
            "猫咖啡",
            WechatRoutine.displayNearbyPlaceName(data(archived, contacts = listOf(contact())), archived, afternoon),
        )
        // 没有关联联系人的陌生档案：没有位置就是空串（页面兜底「未知地点」）。
        val stranger = WxNearbyPerson(id = "n2", name = "路人")
        assertEquals("", WechatRoutine.displayNearbyPlaceName(data(stranger), stranger, afternoon))
    }
}