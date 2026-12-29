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
        placeName: String? = null,
        region: String = "",
        source: String = "",
        setAt: Long = 0L,
    ) = WxContact(id = id, nickname = id, placeName = placeName, placeRegion = region, placeSource = source, placeSetAtMillis = setAt)

    private val places = arrayOf(
        place("p-home", "林雨的家"),
        place("p-work", "工作室"),
        place("p-cafe", "猫咖啡"),
        place("p-bar", "酒吧"),
        place("p-remote", "老宅", region = "江城"),
    )

    private val defaults = mapOf(
        "c1" to WxContactPlaces(home = "林雨的家", work = "工作室", hangouts = listOf("猫咖啡", "酒吧")),
        "c2" to WxContactPlaces(home = "林雨的家", hangouts = listOf("猫咖啡", "酒吧")),
        // 作息表给了词典里不存在的地点名：不可用。
        "c3" to WxContactPlaces(home = "不存在的店"),
        // 作息表给了远方地点：不可用（远方归雾团、由标签协议管）。
        "c4" to WxContactPlaces(home = "老宅"),
    )

    private fun data(mapData: WxMapData = map(defaults, *places), nowMillis: Long = WX_TIME_UNSYNCED) =
        WechatData(contacts = defaults.keys.map { contact(it) }, map = mapData, nowMillis = nowMillis)

    // ----------------------------------------------------------------------
    // routinePlace
    // ----------------------------------------------------------------------

    @Test fun `dawn is home and work hours prefer work`() {
        val d = data()
        val dawn = at(2026, 12, 22, 3)
        assertEquals("林雨的家", WechatRoutine.routinePlace(d, "c1", dawn))
        val morning = at(2026, 12, 22, 9)
        val afternoon = at(2026, 12, 22, 15)
        assertEquals("工作室", WechatRoutine.routinePlace(d, "c1", morning))
        assertEquals("工作室", WechatRoutine.routinePlace(d, "c1", afternoon))
        // 没有 work 的联系人：上午下午落在常去地点里。
        val noWork = WechatRoutine.routinePlace(d, "c2", morning)
        assertTrue(noWork == "猫咖啡" || noWork == "酒吧")
    }

    @Test fun `evening picks from hangouts or home`() {
        val d = data()
        val evening = at(2026, 12, 22, 21)
        val picked = WechatRoutine.routinePlace(d, "c1", evening)
        assertTrue(picked == "猫咖啡" || picked == "酒吧" || picked == "林雨的家")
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
        assertTrue(other == "工作室")
    }

    @Test fun `missing defaults missing place or remote place return null`() {
        val d = data()
        val morning = at(2026, 12, 22, 9)
        assertNull(WechatRoutine.routinePlace(d, "nobody", morning))
        assertNull(WechatRoutine.routinePlace(d, "c3", morning))
        assertNull(WechatRoutine.routinePlace(d, "c4", morning))
        assertNull(WechatRoutine.routinePlace(data(mapData = map(emptyMap(), *places)), "c1", morning))
        // 时间未同步：无作息可算。
        assertNull(WechatRoutine.routinePlace(d, "c1", WX_TIME_UNSYNCED))
    }

    // ----------------------------------------------------------------------
    // effectivePlace
    // ----------------------------------------------------------------------

    private val morning = at(2026, 12, 22, 9)
    private val afternoon = at(2026, 12, 22, 15)

    @Test fun `fresh story label wins over the routine`() {
        val d = data()
        val c = contact("c1", placeName = "猫咖啡", source = "story", setAt = morning)
        assertEquals("猫咖啡" to "", WechatRoutine.effectivePlace(d, c, at(2026, 12, 22, 11)))
    }

    @Test fun `stale story label falls back to the routine`() {
        val d = data()
        // 标签落在上午、现在是下午：跨了刷新段 → 回落作息（c1 的 work）。
        val c = contact("c1", placeName = "猫咖啡", source = "story", setAt = morning)
        assertEquals("工作室" to "", WechatRoutine.effectivePlace(d, c, afternoon))
        // 落库时刻从没写过（0）：同样算过期。
        assertEquals("工作室" to "", WechatRoutine.effectivePlace(d, c.copy(placeSetAtMillis = 0L), afternoon))
    }

    @Test fun `wechat label obeys the same segment rule`() {
        val d = data()
        val c = contact("c1", placeName = "猫咖啡", source = "wechat", setAt = afternoon)
        assertEquals("猫咖啡" to "", WechatRoutine.effectivePlace(d, c, at(2026, 12, 22, 16)))
        // 次日凌晨已跨段：回落作息（凌晨 = 家）。
        assertEquals("林雨的家" to "", WechatRoutine.effectivePlace(d, c, at(2026, 12, 23, 1)))
    }

    @Test fun `manual never falls back`() {
        val d = data()
        val c = contact("c1", placeName = "猫咖啡", source = "manual", setAt = morning)
        assertEquals("猫咖啡" to "", WechatRoutine.effectivePlace(d, c, at(2026, 12, 25, 3)))
        // 手动挂的地点被删了：不回落、也不编一个。
        assertNull(WechatRoutine.effectivePlace(d, c.copy(placeName = "不存在的店"), afternoon))
    }

    @Test fun `remote region comes back as the region side of the pair`() {
        val d = data()
        val c = contact("c1", region = "江城", source = "story", setAt = afternoon)
        assertEquals("" to "江城", WechatRoutine.effectivePlace(d, c, at(2026, 12, 22, 16)))
        // 过期的远方标签同样回落作息（次日凌晨 = 家）。
        assertEquals("林雨的家" to "", WechatRoutine.effectivePlace(d, c, at(2026, 12, 23, 1)))
    }

    @Test fun `no label at all means the routine`() {
        val d = data()
        assertEquals("工作室" to "", WechatRoutine.effectivePlace(d, contact("c1"), afternoon))
        // 没有作息表的联系人：什么都没有。
        assertNull(WechatRoutine.effectivePlace(d, contact("cx"), afternoon))
    }

    @Test fun `uninitialized map returns null`() {
        val raw = WechatData(contacts = listOf(contact("c1")))
        assertNull(WechatRoutine.effectivePlace(raw, contact("c1"), afternoon))
    }

    // ----------------------------------------------------------------------
    // effectiveNearby（V4 §2.3：陌生人的作息回落）
    // ----------------------------------------------------------------------

    private fun person(
        id: String,
        routine: WxNearbyRoutine?,
        moodSegment: String = "",
    ) = WxNearbyPerson(id = id, name = id, moodSegment = moodSegment, routine = routine)

    private val dawn = at(2026, 12, 23, 3)

    @Test fun `nearby dawn falls home with home status`() {
        val d = data()
        val p = person("n1", WxNearbyRoutine(home = "林雨的家", work = "工作室", hangouts = listOf("猫咖啡"), homeStatus = "在家休息"))
        assertEquals("林雨的家" to "在家休息", WechatRoutine.effectiveNearby(d, p, dawn))
    }

    @Test fun `nearby day prefers work and evening prefers hangouts`() {
        val d = data()
        val p = person("n1", WxNearbyRoutine(home = "林雨的家", work = "工作室", hangouts = listOf("猫咖啡"), workStatus = "在当值", hangoutStatus = "出来喝一杯"))
        assertEquals("工作室" to "在当值", WechatRoutine.effectiveNearby(d, p, morning))
        assertEquals("工作室" to "在当值", WechatRoutine.effectiveNearby(d, p, afternoon))
        val eveningPick = WechatRoutine.effectiveNearby(d, p, at(2026, 12, 22, 21))!!.first
        assertTrue(eveningPick == "猫咖啡" || eveningPick == "林雨的家")
        // 晚上：没常去地点才落家。
        val homeOnly = person("n2", WxNearbyRoutine(home = "林雨的家"))
        assertEquals("林雨的家", WechatRoutine.effectiveNearby(d, homeOnly, at(2026, 12, 22, 21))!!.first)
    }

    @Test fun `nearby evening hangout pick is deterministic within a slot`() {
        val d = data()
        val p = person("n1", WxNearbyRoutine(home = "林雨的家", hangouts = listOf("猫咖啡", "酒吧")))
        val evening = at(2026, 12, 22, 21)
        val first = WechatRoutine.effectiveNearby(d, p, evening)
        repeat(5) { assertEquals(first, WechatRoutine.effectiveNearby(d, p, evening)) }
    }

    @Test fun `evening does not send everyone home or out`() {
        val d = data()
        val evening = at(2026, 12, 22, 21)
        // 同样作息的一群人：有人泡吧、有人宅家，各自稳定且都在候选里。
        val picks = (1..12).map { n ->
            val p = person("n$n", WxNearbyRoutine(home = "林雨的家", hangouts = listOf("猫咖啡")))
            val pick = WechatRoutine.effectiveNearby(d, p, evening)!!
            assertTrue(pick.first == "猫咖啡" || pick.first == "林雨的家")
            // 去常去时状态是 hangout 档文案，回家时是 home 档文案（位置与状态一起换）。
            if (pick.first == "猫咖啡") assertTrue(pick.second != "在家休息")
            assertEquals(pick, WechatRoutine.effectiveNearby(d, p, at(2026, 12, 22, 22, 30)))
            pick.first
        }.toSet()
        assertTrue("整群人晚上行为一刀切：$picks", picks.size >= 2)
    }

    @Test fun `nearby fresh mood segment keeps archived place`() {
        val d = data()
        val p = person("n1", WxNearbyRoutine(home = "林雨的家"), moodSegment = "20261222#evening")
        // moodSegment 与当前段相同（状态新鲜）→ 不回落。
        assertNull(WechatRoutine.effectiveNearby(d, p, at(2026, 12, 22, 20)))
        // 跨了段（次日凌晨）→ 回落家。
        assertEquals("林雨的家", WechatRoutine.effectiveNearby(d, p, dawn)!!.first)
    }

    @Test fun `nearby no routine returns null`() {
        val d = data()
        assertNull(WechatRoutine.effectiveNearby(d, person("n1", null), dawn))
        assertNull(WechatRoutine.effectiveNearby(d, person("n1", WxNearbyRoutine()), dawn))
    }

    @Test fun `nearby unknown or remote place degrades tier by tier`() {
        // 上午：work 指向不存在的店 → 降级到常去；常去也空 → 家。
        val d = data()
        val badWork = person("n1", WxNearbyRoutine(home = "林雨的家", work = "不存在的店", hangouts = listOf("猫咖啡")))
        assertEquals("猫咖啡", WechatRoutine.effectiveNearby(d, badWork, morning)!!.first)
        val badBoth = person("n2", WxNearbyRoutine(home = "林雨的家", work = "不存在的店"))
        assertEquals("林雨的家", WechatRoutine.effectiveNearby(d, badBoth, morning)!!.first)
        // 远方地点不可用：晚上 hangouts 是远方 → 逐档降级回家。
        val remoteHangout = person("n3", WxNearbyRoutine(home = "林雨的家", hangouts = listOf("老宅")))
        assertEquals("林雨的家", WechatRoutine.effectiveNearby(d, remoteHangout, at(2026, 12, 22, 21))!!.first)
        // 全空 / 全非法 → null（维持现状）。
        assertNull(WechatRoutine.effectiveNearby(d, person("n4", WxNearbyRoutine(home = "不存在的店")), dawn))
        // 地图都没画：无处可落。
        assertNull(WechatRoutine.effectiveNearby(WechatData(), person("n5", WxNearbyRoutine(home = "林雨的家")), dawn))
    }

    // ----------------------------------------------------------------------
    // 转正衔接（V4 §2.4）：routine → contactDefaults（已有表不覆盖）
    // ----------------------------------------------------------------------

    @Test fun `promotion mirrors routine into contact defaults as the authority`() {
        val withMap = data()
        // 2026-12-28 改覆盖语义：档案 routine 是权威，已有保底表也覆盖；n4 没 routine 不写。
        val people = listOf(
            person("n1", WxNearbyRoutine(home = "林雨的家", work = "工作室", hangouts = listOf("猫咖啡"))).copy(promotedContactId = "c1"),
            person("n2", WxNearbyRoutine(home = "猫咖啡")).copy(promotedContactId = "cx"),
            person("n3", WxNearbyRoutine(home = "酒吧")).copy(promotedContactId = "c2"),
            person("n4", null).copy(promotedContactId = "cy"),
        )
        val merged = WechatContactMerge.withNearbyRoutineDefaults(withMap.copy(nearbyPeople = people))
        // c1 已有表：被 n1 的 routine 覆盖（含 hangouts；旧表的「酒吧」被清掉）。
        assertEquals("林雨的家", merged.map!!.contactDefaults["c1"]!!.home)
        assertEquals("工作室", merged.map!!.contactDefaults["c1"]!!.work)
        assertEquals(listOf("猫咖啡"), merged.map!!.contactDefaults["c1"]!!.hangouts)
        // cx 新联系人：n2 的 routine 写入。
        assertEquals("猫咖啡", merged.map!!.contactDefaults["cx"]!!.home)
        // c2 已有表：被 n3 的「酒吧」覆盖。
        assertEquals("酒吧", merged.map!!.contactDefaults["c2"]!!.home)
        assertNull(merged.map!!.contactDefaults["c2"]!!.work)
        assertNull(merged.map!!.contactDefaults["cy"])
        // 幂等：再跑一次不变。
        assertEquals(merged, WechatContactMerge.withNearbyRoutineDefaults(merged))
    }
}
