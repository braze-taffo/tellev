package app.tellev.core.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/**
 * 保底作息表（M2）：时段划分、确定性随机、地点校验，与 [WechatRoutine.effectivePlace]
 * 的覆盖顺序（标签未过期 → 标签过期回落作息 → manual 不回落）。
 */
class WechatRoutineTest {

    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int = 0): Long =
        Calendar.getInstance().run {
            clear()
            set(year, month - 1, day, hour, minute, 0)
            timeInMillis
        }

    private fun place(id: String, name: String, region: String = "") = WxPlace(id = id, name = name, region = region)

    private fun map(
        defaults: Map<String, WxContactPlaces> = emptyMap(),
        vararg places: WxPlace,
    ) = WxMapData(id = "map-1", places = places.toList(), contactDefaults = defaults)

    private fun contact(
        id: String,
        placeId: String? = null,
        region: String = "",
        source: String = "",
        setAt: Long = 0L,
    ) = WxContact(id = id, nickname = id, placeId = placeId, placeRegion = region, placeSource = source, placeSetAtMillis = setAt)

    private val places = arrayOf(
        place("p-home", "林雨的家"),
        place("p-work", "工作室"),
        place("p-cafe", "猫咖啡"),
        place("p-bar", "酒吧"),
        place("p-remote", "老宅", region = "江城"),
    )

    private val defaults = mapOf(
        "c1" to WxContactPlaces(home = "p-home", work = "p-work", hangouts = listOf("p-cafe", "p-bar")),
        "c2" to WxContactPlaces(home = "p-home", hangouts = listOf("p-cafe", "p-bar")),
        // 作息表给了词典里不存在的 id：不可用。
        "c3" to WxContactPlaces(home = "p-gone"),
        // 作息表给了远方地点：不可用（远方归雾团、由标签协议管）。
        "c4" to WxContactPlaces(home = "p-remote"),
    )

    private fun data(mapData: WxMapData = map(defaults, *places), nowMillis: Long = 0L) =
        WechatData(contacts = defaults.keys.map { contact(it) }, map = mapData, nowMillis = nowMillis)

    // ----------------------------------------------------------------------
    // routinePlace
    // ----------------------------------------------------------------------

    @Test fun `dawn is home and work hours prefer work`() {
        val d = data()
        val dawn = at(2026, 12, 22, 3)
        assertEquals("p-home", WechatRoutine.routinePlace(d, "c1", dawn))
        val morning = at(2026, 12, 22, 9)
        val afternoon = at(2026, 12, 22, 15)
        assertEquals("p-work", WechatRoutine.routinePlace(d, "c1", morning))
        assertEquals("p-work", WechatRoutine.routinePlace(d, "c1", afternoon))
        // 没有 work 的联系人：上午下午落在常去地点里。
        val noWork = WechatRoutine.routinePlace(d, "c2", morning)
        assertTrue(noWork == "p-cafe" || noWork == "p-bar")
    }

    @Test fun `evening picks from hangouts or home`() {
        val d = data()
        val evening = at(2026, 12, 22, 21)
        val picked = WechatRoutine.routinePlace(d, "c1", evening)
        assertTrue(picked == "p-cafe" || picked == "p-bar" || picked == "p-home")
    }

    @Test fun `same slot is deterministic and another contact may differ`() {
        val d = data()
        val morning = at(2026, 12, 22, 9)
        val first = WechatRoutine.routinePlace(d, "c2", morning)
        repeat(10) { assertEquals(first, WechatRoutine.routinePlace(d, "c2", morning)) }
        // 同一联系人在同一时段的任意时刻（分钟不同）也稳定。
        assertEquals(first, WechatRoutine.routinePlace(d, "c2", at(2026, 12, 22, 11, 37)))
        // 确定性种子随联系人变化：候选多于一个时，两个联系人不必然同选（这里只验证各自稳定）。
        val other = WechatRoutine.routinePlace(d, "c1", morning)
        assertTrue(other == "p-work")
    }

    @Test fun `missing defaults missing place or remote place return null`() {
        val d = data()
        val morning = at(2026, 12, 22, 9)
        assertNull(WechatRoutine.routinePlace(d, "nobody", morning))
        assertNull(WechatRoutine.routinePlace(d, "c3", morning))
        assertNull(WechatRoutine.routinePlace(d, "c4", morning))
        assertNull(WechatRoutine.routinePlace(data(mapData = map(emptyMap(), *places)), "c1", morning))
        // 时间未同步：无作息可算。
        assertNull(WechatRoutine.routinePlace(d, "c1", 0L))
    }

    // ----------------------------------------------------------------------
    // effectivePlace
    // ----------------------------------------------------------------------

    private val morning = at(2026, 12, 22, 9)
    private val afternoon = at(2026, 12, 22, 15)

    @Test fun `fresh story label wins over the routine`() {
        val d = data()
        val c = contact("c1", placeId = "p-cafe", source = "story", setAt = morning)
        assertEquals("p-cafe" to "", WechatRoutine.effectivePlace(d, c, at(2026, 12, 22, 11)))
    }

    @Test fun `stale story label falls back to the routine`() {
        val d = data()
        // 标签落在上午、现在是下午：跨了刷新段 → 回落作息（c1 的 work）。
        val c = contact("c1", placeId = "p-cafe", source = "story", setAt = morning)
        assertEquals("p-work" to "", WechatRoutine.effectivePlace(d, c, afternoon))
        // 落库时刻从没写过（0）：同样算过期。
        assertEquals("p-work" to "", WechatRoutine.effectivePlace(d, c.copy(placeSetAtMillis = 0L), afternoon))
    }

    @Test fun `wechat label obeys the same segment rule`() {
        val d = data()
        val c = contact("c1", placeId = "p-cafe", source = "wechat", setAt = afternoon)
        assertEquals("p-cafe" to "", WechatRoutine.effectivePlace(d, c, at(2026, 12, 22, 16)))
        // 次日凌晨已跨段：回落作息（凌晨 = 家）。
        assertEquals("p-home" to "", WechatRoutine.effectivePlace(d, c, at(2026, 12, 23, 1)))
    }

    @Test fun `manual never falls back`() {
        val d = data()
        val c = contact("c1", placeId = "p-cafe", source = "manual", setAt = morning)
        assertEquals("p-cafe" to "", WechatRoutine.effectivePlace(d, c, at(2026, 12, 25, 3)))
        // 手动挂的地点被删了：不回落、也不编一个。
        assertNull(WechatRoutine.effectivePlace(d, c.copy(placeId = "p-gone"), afternoon))
    }

    @Test fun `remote region comes back as the region side of the pair`() {
        val d = data()
        val c = contact("c1", region = "江城", source = "story", setAt = afternoon)
        assertEquals("" to "江城", WechatRoutine.effectivePlace(d, c, at(2026, 12, 22, 16)))
        // 过期的远方标签同样回落作息（次日凌晨 = 家）。
        assertEquals("p-home" to "", WechatRoutine.effectivePlace(d, c, at(2026, 12, 23, 1)))
    }

    @Test fun `no label at all means the routine`() {
        val d = data()
        assertEquals("p-work" to "", WechatRoutine.effectivePlace(d, contact("c1"), afternoon))
        // 没有作息表的联系人：什么都没有。
        assertNull(WechatRoutine.effectivePlace(d, contact("cx"), afternoon))
    }

    @Test fun `uninitialized map returns null`() {
        val raw = WechatData(contacts = listOf(contact("c1")))
        assertNull(WechatRoutine.effectivePlace(raw, contact("c1"), afternoon))
    }
}
