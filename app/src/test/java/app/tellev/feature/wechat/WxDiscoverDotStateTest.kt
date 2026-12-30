package app.tellev.feature.wechat

import app.tellev.core.wechat.WxMapData
import app.tellev.core.wechat.WxNearbyPerson
import app.tellev.core.wechat.WxPlace
import app.tellev.core.wechat.WechatData
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 发现页红点单源化（2026-12-28 方案 A）：底部「发现」灯 = 任一入口行有灯，
 * 全部由内容现算（附近提醒 / 待规划地名 / 分支活动），不再有「刷新响应点灯、切 tab 清零」
 * 的事件灯。这里钉住行灯与底部灯的推导关系及各源的真实口径。
 */
class WxDiscoverDotStateTest {

    private fun person(id: String, isNew: Boolean = false) =
        WxNearbyPerson(id = id, name = "人$id", gender = "女", isNew = isNew)

    private fun place(name: String, planned: Boolean, region: String = "") = WxPlace(
        name = name,
        planned = planned,
        region = region,
        x = if (planned) 0.5f else -1f,
        y = if (planned) 0.5f else -1f,
    )

    @Test
    fun `quiet archive lights nothing`() {
        val data = WechatData(
            nearbyPeople = listOf(person("a")),
            map = WxMapData(id = "map", worldName = "滨江市", places = listOf(place("猫咖啡", planned = true))),
        )
        val dots = wxDiscoverDotState(data, branchActivity = false)
        assertFalse(dots.nearby)
        assertFalse(dots.map)
        assertFalse(dots.branch)
        assertFalse(dots.any)
    }

    @Test
    fun `a new nearby person lights the nearby row and the bottom dot`() {
        // 新人（没看过档案）→ 附近行亮；地图行吃同一份附近提醒，也亮；底部跟着亮。
        val data = WechatData(nearbyPeople = listOf(person("a", isNew = true)))
        val dots = wxDiscoverDotState(data, branchActivity = false)
        assertTrue(dots.nearby)
        assertTrue(dots.map)
        assertTrue(dots.any)
    }

    @Test
    fun `an unplanned place lights the map row only`() {
        // 正文 / 微信 <location> 新增的生地名（planned=false）→ 只有地图行亮，提醒去「规划新地点」。
        val data = WechatData(
            nearbyPeople = listOf(person("a")),
            map = WxMapData(id = "map", worldName = "滨江市", places = listOf(place("江畔公园", planned = false))),
        )
        val dots = wxDiscoverDotState(data, branchActivity = false)
        assertFalse(dots.nearby)
        assertTrue(dots.map)
        assertTrue(dots.any)
        // 远方区域地名暂不要求规划 → 不算待规划。
        val remote = data.copy(
            map = data.map!!.copy(places = listOf(place("青云宗", planned = false, region = "青云山"))),
        )
        assertFalse(wxDiscoverDotState(remote, branchActivity = false).map)
    }

    @Test
    fun `planning the place clears the light`() {
        // 规划完地名（planned=true）→ 地图行与底部灯自然灭，不需要任何清除动作。
        val data = WechatData(
            map = WxMapData(id = "map", worldName = "滨江市", places = listOf(place("江畔公园", planned = true))),
        )
        assertFalse(wxDiscoverDotState(data, branchActivity = false).any)
    }

    @Test
    fun `branch activity lights its row and the bottom dot`() {
        val dots = wxDiscoverDotState(WechatData(), branchActivity = true)
        assertTrue(dots.branch)
        assertTrue(dots.any)
    }
}