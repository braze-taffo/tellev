package app.tellev.core.wechat.map

import app.tellev.core.wechat.WxDistrict
import app.tellev.core.wechat.WxFogRegion
import app.tellev.core.wechat.WxMapData
import app.tellev.core.wechat.WxPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 地图引擎（M1）：确定性 / 兜底修正 / MST 连通性 / 河避让（设计纪要 §14）。
 */
class WxMapEngineTest {
    private val engine = WxMapEngineReal()

    private fun map(
        id: String = "session-1",
        places: List<WxPlace> = emptyList(),
        districts: List<WxDistrict> = emptyList(),
        fogRegions: List<WxFogRegion> = emptyList(),
        myPlaceId: String = "",
    ) = WxMapData(id = id, worldName = "滨江市", places = places, districts = districts, fogRegions = fogRegions, myPlaceId = myPlaceId)

    private fun place(id: String, name: String, x: Float, y: Float, road: String = "", region: String = "") =
        WxPlace(id = id, name = name, type = "other", x = x, y = y, road = road, region = region)

    // ------------------------------------------------------------------
    // 确定性
    // ------------------------------------------------------------------

    @Test fun `layout is deterministic for the same map`() {
        val world = map(
            places = listOf(
                place("p1", "家", 0.2f, 0.3f, road = "人民路"),
                place("p2", "公司", 0.6f, 0.36f, road = "人民路"),
                place("p3", "咖啡店", 0.4f, 0.7f, road = "梧桐街"),
                place("p4", "书店", 0.8f, 0.62f, road = "梧桐街"),
                place("p5", "便利店", 0.5f, 0.5f),
            ),
            districts = listOf(WxDistrict(name = "老城区", placeIds = listOf("p1", "p3"))),
            fogRegions = listOf(WxFogRegion(name = "青云宗"), WxFogRegion(name = "樱岛")),
            myPlaceId = "p1",
        )
        val a = engine.layout(world)
        val b = WxMapEngineReal().layout(world)
        assertEquals(a, b)
        assertEquals(5, a.places.size)
    }

    // ------------------------------------------------------------------
    // 兜底修正
    // ------------------------------------------------------------------

    @Test fun `overlapping pins are pushed apart to at least the overlap threshold`() {
        val world = map(
            places = listOf(
                place("p1", "家", 0.3f, 0.3f),
                place("p2", "公司", 0.318f, 0.3f),
                place("p3", "咖啡店", 0.7f, 0.7f),
            ),
        )
        val validation = engine.validate(world)
        assertTrue(validation.errors.any { it.code == WxMapEngineReal.CODE_OVERLAP && it.placeId == "p2" })
        val layout = engine.layout(world)
        assertTrue(layout.corrected)
        assertFalse(layout.wholeFallback)
        val byId = layout.places.associateBy { it.placeId }
        val d = WxMapLayoutMath.dist(byId.getValue("p1").x, byId.getValue("p1").y, byId.getValue("p2").x, byId.getValue("p2").y)
        assertTrue("actual distance $d", d >= WxMapRules.OVERLAP - 1e-3f)
        // 未涉事的地点不动。
        assertEquals(0.7f, byId.getValue("p3").x, 1e-5f)
    }

    @Test fun `out of bounds pins are clamped into the canvas margins`() {
        val world = map(places = listOf(place("p1", "家", 1.4f, 0.5f)))
        assertTrue(engine.validate(world).errors.any { it.code == WxMapEngineReal.CODE_OUT_OF_BOUNDS })
        val layout = engine.layout(world)
        assertTrue(layout.corrected)
        val pin = layout.places.single()
        assertTrue(pin.x >= WxMapRules.MARGIN && pin.x <= 1f - WxMapRules.MARGIN)
        assertTrue(pin.y >= WxMapRules.MARGIN && pin.y <= 1f - WxMapRules.MARGIN)
    }

    @Test fun `missing coordinates are filled with a free spot`() {
        val world = map(
            places = listOf(
                place("p1", "家", 0.25f, 0.25f),
                place("p2", "公司", 0.75f, 0.25f),
                place("p3", "咖啡店", -1f, -1f),
            ),
        )
        val validation = engine.validate(world)
        assertTrue(validation.errors.any { it.code == WxMapEngineReal.CODE_MISSING_COORD && it.placeId == "p3" })
        assertFalse(validation.severe)
        val layout = engine.layout(world)
        assertTrue(layout.corrected)
        assertFalse(layout.wholeFallback)
        assertEquals(3, layout.places.size)
        val filled = layout.places.first { it.placeId == "p3" }
        assertTrue(filled.x >= 0f && filled.x <= 1f && filled.y >= 0f && filled.y <= 1f)
        // 补位点不与已有图钉重叠。
        val others = layout.places.filter { it.placeId != "p3" }
        assertTrue(
            others.all { WxMapLayoutMath.dist(filled.x, filled.y, it.x, it.y) >= WxMapRules.OVERLAP - 1e-3f },
        )
    }

    @Test fun `severely illegal coordinates trigger the whole canvas fallback`() {
        val places = (1..8).map { i ->
            if (i % 2 == 0) WxPlace(id = "p$i", name = "缺坐标$i", x = -1f, y = -1f)
            else place("p$i", "地点$i", 0.2f + i * 0.06f, 0.5f)
        }
        val world = map(places = places)
        val validation = engine.validate(world)
        assertTrue(validation.severe)
        val layout = engine.layout(world)
        assertTrue(layout.wholeFallback)
        assertTrue(layout.corrected)
        assertEquals(places.size, layout.places.size)
        // 自动布局的图钉互不重叠。
        for (a in layout.places.indices) {
            for (b in a + 1 until layout.places.size) {
                val d = WxMapLayoutMath.dist(
                    layout.places[a].x, layout.places[a].y, layout.places[b].x, layout.places[b].y,
                )
                assertTrue("pins $a/$b too close: $d", d >= WxMapRules.OVERLAP - 1e-3f)
            }
        }
    }

    @Test fun `too many local places is severe`() {
        val places = (1..(WxMapRules.MAX_LOCAL_PLACES + 1)).map { i -> place("p$i", "地点$i", 0.1f + i * 0.02f, 0.5f) }
        val validation = engine.validate(map(places = places))
        assertTrue(validation.severe)
        assertTrue(validation.errors.any { it.code == WxMapEngineReal.CODE_TOO_MANY })
        assertTrue(engine.layout(map(places = places)).wholeFallback)
    }

    @Test fun `remote places never enter the main canvas layout`() {
        val world = map(
            places = listOf(
                place("p1", "家", 0.3f, 0.3f),
                place("p2", "远方酒店", 0.5f, 0.5f, region = "樱岛"),
            ),
            fogRegions = listOf(WxFogRegion(name = "樱岛")),
        )
        val layout = engine.layout(world)
        assertEquals(listOf("p1"), layout.places.map { it.placeId })
        assertEquals(1, layout.fogAnchors.size)
        assertEquals("樱岛", layout.fogAnchors.first().region)
    }

    // ------------------------------------------------------------------
    // 路网连通性
    // ------------------------------------------------------------------

    @Test fun `every pin reaches the road network through main and link roads`() {
        val world = map(
            places = listOf(
                place("p1", "家", 0.15f, 0.2f, road = "人民路"),
                place("p2", "公司", 0.45f, 0.25f, road = "人民路"),
                place("p3", "咖啡店", 0.8f, 0.7f, road = "梧桐街"),
                place("p4", "书店", 0.35f, 0.75f, road = "梧桐街"),
                place("p5", "仓库", 0.6f, 0.5f),
                place("p6", "码头", 0.9f, 0.15f),
            ),
        )
        val layout = engine.layout(world)
        val mains = layout.roads.filter { it.kind == WxMapEngineReal.KIND_MAIN }
        assertTrue(mains.any { it.name == "人民路" && it.kind == WxMapEngineReal.KIND_MAIN })
        // 主路是平滑曲线，两端外延。
        val mainRoad = mains.first { it.name == "人民路" }
        assertTrue(mainRoad.points.size >= 2)

        // 连通性：把每个图钉视为节点，每条路把落在其上的图钉两两连通。
        val parent = IntArray(layout.places.size) { it }
        fun find(x: Int): Int {
            var root = x
            while (parent[root] != root) root = parent[root]
            return root
        }
        fun union(a: Int, b: Int) {
            parent[find(a)] = find(b)
        }
        val pinIndex = { x: Float, y: Float ->
            layout.places.withIndex()
                .minByOrNull { (_, p) -> WxMapLayoutMath.dist(p.x, p.y, x, y) }
                ?.let { (index, p) -> if (WxMapLayoutMath.dist(p.x, p.y, x, y) < 1e-3f) index else null }
        }
        for (road in layout.roads) {
            val nodes = road.points.mapNotNull { pinIndex(it.x, it.y) }.distinct()
            for (i in 1 until nodes.size) union(nodes[i - 1], nodes[i])
        }
        val roots = layout.places.indices.map { find(it) }.toSet()
        assertEquals("pins not all reachable: ${layout.places}", 1, roots.size)
        // 孤立地点确实需要连接路（不是全都靠同名路自然连通）。
        assertTrue(layout.roads.any { it.kind == WxMapEngineReal.KIND_LINK })
    }

    @Test fun `single place road gets a short segment through the pin`() {
        val world = map(places = listOf(place("p1", "亭子", 0.5f, 0.5f, road = "无名巷")))
        val layout = engine.layout(world)
        val road = layout.roads.single()
        assertEquals(WxMapEngineReal.KIND_MAIN, road.kind)
        assertEquals(2, road.points.size)
        val mid = WxPoint(
            (road.points[0].x + road.points[1].x) / 2f,
            (road.points[0].y + road.points[1].y) / 2f,
        )
        assertEquals(0.5f, mid.x, 1e-4f)
        assertEquals(0.5f, mid.y, 1e-4f)
    }

    @Test fun `delaunay alleys are picked deterministically and stay short`() {
        val world = map(
            places = listOf(
                place("p1", "家", 0.2f, 0.2f),
                place("p2", "公司", 0.5f, 0.2f),
                place("p3", "咖啡店", 0.8f, 0.25f),
                place("p4", "学校", 0.3f, 0.6f),
                place("p5", "医院", 0.6f, 0.55f),
                place("p6", "公园", 0.85f, 0.65f),
            ),
        )
        val a = engine.layout(world)
        val b = engine.layout(world)
        assertEquals(a.roads, b.roads)
        val alleys = a.roads.filter { it.kind == WxMapEngineReal.KIND_ALLEY }
        assertTrue(alleys.all { road ->
            WxMapLayoutMath.dist(road.points[0].x, road.points[0].y, road.points[1].x, road.points[1].y) < WxMapRules.ALLEY_MAX_EDGE
        })
        assertTrue(alleys.size <= (a.roads.size))
    }

    // ------------------------------------------------------------------
    // 环境：河 / 公园 / 片区 / 雾团
    // ------------------------------------------------------------------

    @Test fun `river either avoids all pins or is not drawn`() {
        val world = map(
            places = listOf(
                place("p1", "家", 0.3f, 0.3f),
                place("p2", "公司", 0.7f, 0.35f),
                place("p3", "咖啡店", 0.5f, 0.75f),
            ),
        )
        val layout = engine.layout(world)
        val river = layout.river
        if (river != null) {
            assertTrue(river.width >= WxMapRules.RIVER_WIDTH_MIN && river.width <= WxMapRules.RIVER_WIDTH_MAX)
            for (pin in layout.places) {
                val d = WxMapLayoutMath.polylineDist(pin.x, pin.y, river.points)
                assertTrue("river too close to ${pin.placeId}: $d", d >= WxMapRules.RIVER_PLACE_BUFFER - 1e-3f)
            }
        }
    }

    @Test fun `parks keep a distance from the pins`() {
        val world = map(places = listOf(place("p1", "家", 0.2f, 0.2f), place("p2", "公司", 0.8f, 0.8f)))
        val layout = engine.layout(world)
        assertTrue(layout.parks.size <= WxMapRules.PARK_MAX_COUNT)
        for (park in layout.parks) {
            assertTrue(park.radius >= WxMapRules.PARK_RADIUS_MIN - 1e-4f)
            for (pin in layout.places) {
                val d = WxMapLayoutMath.dist(park.center.x, park.center.y, pin.x, pin.y)
                assertTrue(d >= park.radius - 0.02f)
            }
        }
    }

    @Test fun `districts only render for ai named districts and cover their places`() {
        val world = map(
            places = listOf(place("p1", "家", 0.3f, 0.3f), place("p2", "公司", 0.4f, 0.4f)),
            districts = listOf(
                WxDistrict(name = "老城区", placeIds = listOf("p1", "p2"), side = "城市中心"),
                WxDistrict(name = "", placeIds = listOf("p1")),
            ),
        )
        val layout = engine.layout(world)
        assertEquals(listOf("老城区"), layout.districts.map { it.name })
        val shape = layout.districts.single()
        // 质心在覆盖地点之间。
        assertTrue(shape.polygon.minOf { it.x } <= 0.3f + 1e-4f)
        assertTrue(shape.polygon.maxOf { it.x } >= 0.4f - 1e-4f)
    }

    @Test fun `fog anchors spread around my position and clamp to the canvas`() {
        val world = map(
            places = listOf(place("p1", "家", 0.3f, 0.3f)),
            fogRegions = listOf(WxFogRegion(name = "青云宗"), WxFogRegion(name = "魔都"), WxFogRegion(name = "樱岛"), WxFogRegion(name = "海外")),
            myPlaceId = "p1",
        )
        val layout = engine.layout(world)
        assertEquals(4, layout.fogAnchors.size)
        for (anchor in layout.fogAnchors) {
            assertTrue(anchor.cx >= WxMapRules.FOG_EDGE_MARGIN - 1e-4f)
            assertTrue(anchor.cx <= 1f - WxMapRules.FOG_EDGE_MARGIN + 1e-4f)
            assertTrue(anchor.cy >= WxMapRules.FOG_EDGE_MARGIN - 1e-4f)
            assertTrue(isOnFogEdge(anchor))
        }
        // 四个角度均分：不重合。
        assertEquals(4, layout.fogAnchors.map { it.cx to it.cy }.toSet().size)
        // 没有「我」的地点时围绕画布中心。
        val centered = engine.layout(map(fogRegions = listOf(WxFogRegion(name = "远方"))))
        assertNotNull(centered.fogAnchors.single())
        assertTrue(isOnFogEdge(centered.fogAnchors.single()))
    }

    @Test fun `fog anchors hug the canvas edge band even when my place is central`() {
        val world = map(
            places = listOf(place("p1", "家", 0.5f, 0.5f)),
            fogRegions = listOf(WxFogRegion(name = "青云宗"), WxFogRegion(name = "魔都"), WxFogRegion(name = "樱岛"), WxFogRegion(name = "海外")),
            myPlaceId = "p1",
        )
        val layout = engine.layout(world)
        // 旧实现半径 0.42 会让锚点落在 (0.08..0.92) 的中部；现在每个锚点都必须贴边。
        for (anchor in layout.fogAnchors) {
            assertTrue("${anchor.region} landed mid-canvas at (${anchor.cx}, ${anchor.cy})", isOnFogEdge(anchor))
        }
    }

    @Test fun `fog anchors stay distinct when my place sits in the outer margin band`() {
        val world = map(
            places = listOf(place("p1", "家", 0.02f, 0.5f)),
            fogRegions = listOf(WxFogRegion(name = "甲"), WxFogRegion(name = "乙"), WxFogRegion(name = "丙"), WxFogRegion(name = "丁")),
            myPlaceId = "p1",
        )
        val layout = engine.layout(world)
        assertEquals(4, layout.fogAnchors.size)
        for (anchor in layout.fogAnchors) assertTrue(isOnFogEdge(anchor))
        // 射线原点被钳进 FOG_ORIGIN_MARGIN 以内，不会四个雾团叠在一条边上。
        assertEquals(4, layout.fogAnchors.map { it.cx to it.cy }.toSet().size)
    }

    private fun isOnFogEdge(anchor: WxFogAnchor): Boolean {
        val m = WxMapRules.FOG_EDGE_MARGIN
        val eps = 1e-3f
        return kotlin.math.abs(anchor.cx - m) < eps || kotlin.math.abs(anchor.cx - (1f - m)) < eps ||
            kotlin.math.abs(anchor.cy - m) < eps || kotlin.math.abs(anchor.cy - (1f - m)) < eps
    }

    @Test fun `empty map lays out to a blank canvas without crashing`() {
        val layout = engine.layout(map())
        assertTrue(layout.places.isEmpty())
        assertTrue(layout.roads.isEmpty())
        assertTrue(layout.districts.isEmpty())
        assertTrue(engine.validate(map()).ok)
    }
}
