package app.tellev.core.wechat.map

import app.tellev.core.wechat.WxDistrict
import app.tellev.core.wechat.WxFogRegion
import app.tellev.core.wechat.WxMapData
import app.tellev.core.wechat.WxPlace
import app.tellev.core.wechat.WxTerrain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 地图引擎：确定性 / 兜底修正 / 九期城市切分（街区 / 路段 / 楼型）/ 河与地貌避让 / 雾团方位。
 */
class WxMapEngineTest {
    private val engine = WxMapEngineReal()

    private fun map(
        id: String = "session-1",
        places: List<WxPlace> = emptyList(),
        districts: List<WxDistrict> = emptyList(),
        fogRegions: List<WxFogRegion> = emptyList(),
        myPlace: String = "",
        terrain: List<WxTerrain> = emptyList(),
    ) = WxMapData(
        id = id, worldName = "滨江市", places = places, districts = districts,
        fogRegions = fogRegions, myPlace = myPlace, terrain = terrain,
    )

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
            districts = listOf(WxDistrict(name = "老城区", places = listOf("家", "咖啡店"))),
            fogRegions = listOf(WxFogRegion(name = "青云宗"), WxFogRegion(name = "樱岛")),
            myPlace = "家",
        )
        val a = engine.layout(world)
        val b = WxMapEngineReal().layout(world)
        assertEquals(a, b)
        assertEquals(5, a.places.size)
    }

    // ------------------------------------------------------------------
    // 兜底修正
    // ------------------------------------------------------------------

    @Test fun `overlapping places get separate parcels and the map is flagged corrected`() {
        val world = map(
            places = listOf(
                place("p1", "家", 0.3f, 0.3f),
                place("p2", "公司", 0.318f, 0.3f),
                place("p3", "咖啡店", 0.7f, 0.7f),
            ),
        )
        val validation = engine.validate(world)
        assertTrue(validation.errors.any { it.code == WxMapEngineReal.CODE_OVERLAP && it.placeName == "公司" })
        val layout = engine.layout(world)
        assertTrue(layout.corrected)
        assertFalse(layout.wholeFallback)
        // 九期：图钉 = 街区中心；重叠的 AI 坐标经推开后各自切到一块地，街区互不重叠。
        assertTrue(parcelsDisjoint(layout.city!!))
        assertEquals(3, layout.places.size)
    }

    @Test fun `crowding push alone does not flag the map as corrected`() {
        // 2026-12-25：距离在 OVERLAP 与 PLACE_GAP 之间是合法坐标，布局松排不算「已修正」，
        // 否则画布上「部分坐标已修正」常驻不灭。
        val world = map(
            places = listOf(
                place("p1", "家", 0.3f, 0.3f),
                place("p2", "公司", 0.36f, 0.3f),
            ),
        )
        assertFalse(engine.validate(world).errors.any { it.code == WxMapEngineReal.CODE_OVERLAP })
        val layout = engine.layout(world)
        assertFalse(layout.corrected)
        assertFalse(layout.wholeFallback)
        assertTrue(parcelsDisjoint(layout.city!!))
    }

    /** 街区多边形两两不重叠（任一方顶点都不落在另一方里）。 */
    private fun parcelsDisjoint(city: WxMapCity): Boolean {
        for (i in city.parcels.indices) for (j in i + 1 until city.parcels.size) {
            val a = city.parcels[i].polygon
            val b = city.parcels[j].polygon
            if (a.any { WxMapCityMath.pointInPoly(it.x, it.y, b) } || b.any { WxMapCityMath.pointInPoly(it.x, it.y, a) }) return false
        }
        return true
    }

    @Test fun `pins exactly at the overlap threshold are not reported as overlapping`() {
        // 提示词要求点距 ≥ 0.05；0.04/0.03 的 3-4-5 直角三角形理论距离恰好 0.05，
        // float 算出来是 0.04999999——校验必须容差，否则达标坐标被判重叠（2026-12-25 实测）。
        val world = map(
            places = listOf(
                place("p1", "星河雅苑", 0.52f, 0.48f),
                place("p2", "星河社区便利店", 0.48f, 0.45f),
            ),
        )
        val validation = engine.validate(world)
        assertFalse(validation.errors.any { it.code == WxMapEngineReal.CODE_OVERLAP })
        assertFalse(validation.severe)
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
        assertTrue(validation.errors.any { it.code == WxMapEngineReal.CODE_MISSING_COORD && it.placeName == "咖啡店" })
        assertFalse(validation.severe)
        val layout = engine.layout(world)
        assertTrue(layout.corrected)
        assertFalse(layout.wholeFallback)
        assertEquals(3, layout.places.size)
        val filled = layout.places.first { it.placeName == "咖啡店" }
        assertTrue(filled.x >= 0f && filled.x <= 1f && filled.y >= 0f && filled.y <= 1f)
        // 补位点不与已有图钉重叠。
        val others = layout.places.filter { it.placeName != "咖啡店" }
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
        assertEquals(listOf("家"), layout.places.map { it.placeName })
        assertEquals(1, layout.fogAnchors.size)
        assertEquals("樱岛", layout.fogAnchors.first().region)
    }

    // ------------------------------------------------------------------
    // 路网连通性
    // ------------------------------------------------------------------

    // ------------------------------------------------------------------
    // 九期城市：街区 / 路段 / 楼型（WxMapCityMath）
    // ------------------------------------------------------------------

    @Test fun `every place gets a parcel and roads are the seams between them`() {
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
        val city = layout.city ?: error("city missing")
        assertEquals(layout.places.map { it.placeName }.toSet(), city.parcels.map { it.placeName }.toSet())
        // 没给片区 → 只有街区之间的支路，没有主干道。
        assertTrue(city.roadSegs.isNotEmpty())
        assertTrue(city.roadSegs.none { it.major })
        // 每段路都在陆地的包围盒里、渐隐系数在 (0, 1]。
        val land = city.landPoly
        for (seg in city.roadSegs) {
            for (p in listOf(seg.a, seg.b)) {
                // 手绘微弯 warp 最多把点挪 40px，路端点允许出陆地包围盒这么多。
                assertTrue("${p.x},${p.y} outside land", p.x >= land.minOf { it.x } - 60f && p.x <= land.maxOf { it.x } + 60f)
                assertTrue("${p.x},${p.y} outside land", p.y >= land.minOf { it.y } - 60f && p.y <= land.maxOf { it.y } + 60f)
            }
            assertTrue("alpha ${seg.alpha}", seg.alpha > 0.04f && seg.alpha <= 1f)
        }
        // 每个街区的中心都在陆地多边形里；路名各标一次。
        for (blk in city.parcels) assertTrue(blk.placeName, WxMapCityMath.pointInPoly(blk.cx, blk.cy, land))
        assertEquals(setOf("人民路", "梧桐街"), city.roadLabels.map { it.name }.toSet())
        // 图钉 = 街区中心正下方（楼脚下，L 级 40px / 其它 32px）。
        for (pin in layout.places) {
            val blk = city.parcels.first { it.placeName == pin.placeName }
            assertEquals(blk.cx / WxMapWorld.W, pin.x, 1e-4f)
            val drop = (pin.y - blk.cy / WxMapWorld.H) * WxMapWorld.H
            assertTrue("drop $drop", kotlin.math.abs(drop - 32f) < 0.01f || kotlin.math.abs(drop - 40f) < 0.01f)
        }
    }

    @Test fun `single place gets one parcel ringed by minor roads only`() {
        val world = map(places = listOf(place("p1", "亭子", 0.5f, 0.5f, road = "无名巷")))
        val layout = engine.layout(world)
        val city = layout.city ?: error("city missing")
        assertEquals(1, city.parcels.size)
        // 没有别的地点可切 → 没有主干道；核心区四周的切缝仍是支路。
        assertTrue(city.roadSegs.none { it.major })
        assertEquals(listOf("无名巷"), city.roadLabels.map { it.name })
        assertTrue(layout.districts.isEmpty())
        assertNull(layout.city!!.sea)
    }

    @Test fun `two districts split the land and meet along one major seam`() {
        val world = map(
            places = listOf(
                place("p1", "家", 0.2f, 0.2f),
                place("p2", "公司", 0.25f, 0.35f),
                place("p3", "咖啡店", 0.7f, 0.65f),
                place("p4", "书店", 0.75f, 0.8f),
            ),
            districts = listOf(
                WxDistrict(name = "老城区", places = listOf("家", "公司")),
                WxDistrict(name = "江畔区", places = listOf("咖啡店", "书店")),
            ),
        )
        val a = engine.layout(world)
        val b = WxMapEngineReal().layout(world)
        assertEquals(a.city, b.city)
        val city = a.city ?: error("city missing")
        assertTrue(city.roadSegs.any { it.major })
        assertEquals(listOf("老城区", "江畔区"), city.districts.map { it.name })
        // 每个片区的地盖住它自己地点的街区中心、不盖别家的。
        for (d in city.districts) {
            val members = world.districts.first { it.name == d.name }.places
            for (blk in city.parcels) {
                val inside = WxMapCityMath.pointInPoly(blk.cx / WxMapWorld.W, blk.cy / WxMapWorld.H, d.polygon)
                assertEquals("${d.name} / ${blk.placeName}", blk.placeName in members, inside)
            }
        }
    }

    @Test fun `sea and hills come from the terrain list`() {
        val world = map(
            places = listOf(place("p1", "家", 0.2f, 0.2f), place("p2", "公司", 0.3f, 0.5f)),
            terrain = listOf(WxTerrain("sea", "E"), WxTerrain("mountain", "NW")),
        )
        val city = engine.layout(world).city ?: error("city missing")
        assertEquals("E", city.sea?.side)
        assertTrue("coast samples ${city.sea!!.coast.size}", city.sea!!.coast.size > 100)
        assertNotNull(city.coastRoad)
        assertTrue(city.hills.isNotEmpty())
        // 有海时陆地靠海一侧退到海岸线以内：所有街区都在海岸线的陆地侧。
        for (blk in city.parcels) {
            val coastX = city.sea!!.coast.minByOrNull { kotlin.math.abs(it.y - blk.cy) }!!.x
            assertTrue("${blk.placeName} x ${blk.cx} beyond coast $coastX", blk.cx < coastX)
        }
        // 没地貌 → 没海没山，陆地是整块。
        val plain = engine.layout(map(places = listOf(place("p1", "家", 0.5f, 0.5f)))).city!!
        assertNull(plain.sea)
        assertNull(plain.coastRoad)
        assertTrue(plain.hills.isEmpty())
    }

    @Test fun `sixteen pins at the worst case gap end up PLACE_GAP apart inside the margins`() {
        // 16 点、两两距离卡在 0.06 附近的最坏输入（现状没有这个用例，V7 §4.1 先补）。
        val places = mutableListOf<WxPlace>()
        var idx = 0
        for (row in 0 until 4) {
            for (col in 0 until 4) {
                places += place("p${idx}", "地点${idx + 1}", 0.14f + col * 0.06f, 0.14f + row * 0.062f)
                idx++
            }
        }
        val layout = engine.layout(map(places = places))
        assertEquals(16, layout.places.size)
        for (a in layout.places.indices) {
            for (b in a + 1 until layout.places.size) {
                val d = WxMapLayoutMath.dist(
                    layout.places[a].x, layout.places[a].y, layout.places[b].x, layout.places[b].y,
                )
                assertTrue("pins $a/$b too close: $d", d >= WxMapRules.PLACE_GAP - 1e-3f)
            }
        }
        for (p in layout.places) {
            assertTrue(p.x >= WxMapRules.MARGIN - 1e-4f && p.x <= 1f - WxMapRules.MARGIN + 1e-4f)
            assertTrue(p.y >= WxMapRules.MARGIN - 1e-4f && p.y <= 1f - WxMapRules.MARGIN + 1e-4f)
        }
    }

    @Test fun `uniform spread preserves relative bearings and distance ratios`() {
        // 九期起铺开结果不再直接当图钉（只喂城市切分的排序），但铺开本身仍是纯函数：等比、居中、撑满长轴。
        val raw = listOf(WxPoint(0.20f, 0.20f), WxPoint(0.50f, 0.30f), WxPoint(0.50f, 0.70f))
        val spread = WxMapLayoutMath.uniformSpread(raw)
        val a = spread[0]
        val b = spread[1]
        val c = spread[2]
        // 方位不变（等比缩放）。
        assertEquals(kotlin.math.atan2(0.10f, 0.30f), kotlin.math.atan2(b.y - a.y, b.x - a.x), 1e-3f)
        // 距离比例不变（不 x/y 各拉各的）。
        val before = WxMapLayoutMath.dist(0.20f, 0.20f, 0.50f, 0.30f) / WxMapLayoutMath.dist(0.20f, 0.20f, 0.50f, 0.70f)
        val after = WxMapLayoutMath.dist(a, b) / WxMapLayoutMath.dist(a, c)
        assertEquals(before, after, 1e-3f)
        // 铺开后两端贴到 0.12 / 0.88（长轴撑满）。
        assertEquals(0.12f, spread.minOf { minOf(it.x, it.y) }, 1e-3f)
        assertEquals(0.88f, spread.maxOf { maxOf(it.x, it.y) }, 1e-3f)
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
                assertTrue("river too close to ${pin.placeName}: $d", d >= WxMapRules.RIVER_PLACE_BUFFER - 1e-3f)
            }
        }
    }

    @Test fun `districts only render for ai named districts and cover their places`() {
        val world = map(
            places = listOf(place("p1", "家", 0.3f, 0.3f), place("p2", "公司", 0.4f, 0.4f)),
            districts = listOf(
                WxDistrict(name = "老城区", places = listOf("家", "公司"), side = "城市中心"),
                WxDistrict(name = "", places = listOf("家")),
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
            myPlace = "家",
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
            myPlace = "家",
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
            myPlace = "家",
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

    @Test fun `fog anchors follow the declared compass directions`() {
        val world = map(
            places = listOf(place("p1", "家", 0.5f, 0.5f)),
            fogRegions = listOf(
                WxFogRegion(name = "樱花渡", direction = "E"),
                WxFogRegion(name = "北境", direction = "N"),
                WxFogRegion(name = "南疆", direction = "S"),
            ),
            myPlace = "家",
        )
        val anchors = engine.layout(world).fogAnchors.associateBy { it.region }
        val m = WxMapRules.FOG_EDGE_MARGIN
        // E 贴右边、N 贴上边、S 贴下边（复制 rayToCanvasBorder 内框）。
        assertEquals(1f - m, anchors.getValue("樱花渡").cx, 1e-3f)
        assertEquals(m, anchors.getValue("北境").cy, 1e-3f)
        assertEquals(1f - m, anchors.getValue("南疆").cy, 1e-3f)
        assertEquals(3, anchors.values.map { it.cx to it.cy }.toSet().size)
    }

    @Test fun `missing fog direction falls back to description then spare compass points`() {
        val world = map(
            places = listOf(place("p1", "家", 0.5f, 0.5f)),
            fogRegions = listOf(
                WxFogRegion(name = "东港", description = "往东出海的港口"),
                WxFogRegion(name = "甲"),
                WxFogRegion(name = "乙"),
            ),
            myPlace = "家",
        )
        val anchors = engine.layout(world).fogAnchors
        val m = WxMapRules.FOG_EDGE_MARGIN
        // description 提取「东」→ 贴右边。
        assertEquals(1f - m, anchors[0].cx, 1e-3f)
        // 剩余两个按空闲方位 N / E→已被占用→S 补，互不重合。
        assertEquals(3, anchors.size)
        assertEquals(3, anchors.map { it.cx to it.cy }.toSet().size)
        for (anchor in anchors) assertTrue(isOnFogEdge(anchor))
    }

    @Test fun `same direction fog regions are spread inside the band instead of overlapping`() {
        val world = map(
            places = listOf(place("p1", "家", 0.5f, 0.5f)),
            fogRegions = listOf(WxFogRegion(name = "甲", direction = "N"), WxFogRegion(name = "乙", direction = "N")),
            myPlace = "家",
        )
        val anchors = engine.layout(world).fogAnchors
        assertEquals(2, anchors.size)
        assertEquals(2, anchors.map { it.cx to it.cy }.toSet().size)
        // 两条射线都在上边带上（±15° 只是沿上边错开）。
        val m = WxMapRules.FOG_EDGE_MARGIN
        for (anchor in anchors) assertEquals(m, anchor.cy, 1e-3f)
        assertTrue(kotlin.math.abs(anchors[0].cx - anchors[1].cx) > 0.05f)
    }

    @Test fun `terrain shapes keep clear of the pins`() {
        val world = map(
            places = listOf(place("p1", "家", 0.5f, 0.5f)),
            terrain = listOf(WxTerrain("sea", "E"), WxTerrain("forest", "W")),
        )
        val layout = engine.layout(world)
        assertEquals(setOf("sea", "forest"), layout.terrain.map { it.type }.toSet())
        for (shape in layout.terrain) {
            for (pin in layout.places) {
                val d = if (shape.type == "sea") {
                    WxMapLayoutMath.polylineDist(pin.x, pin.y, shape.points)
                } else {
                    shape.points.minOf { WxMapLayoutMath.dist(pin.x, pin.y, it.x, it.y) } - shape.width
                }
                assertTrue("${shape.type} touches ${pin.placeName}: $d", d >= WxMapRules.TERRAIN_PLACE_BUFFER - 1e-3f)
            }
        }
        // 放不下（图钉贴该边，缓冲吃满）→ 跳过这条地貌而不是报错。
        val noRoom = WxMapLayoutMath.terrainShape(WxTerrain("sea", "E"), listOf(WxPoint(0.98f, 0.5f)), 7)
        assertNull(noRoom)
    }

    @Test fun `footprints are sized by the table and capped by the nearest neighbour`() {
        val world = map(
            places = listOf(
                WxPlace(name = "滨江广场", type = "park", size = "L", x = 0.30f, y = 0.30f),
                WxPlace(name = "滨江便利店", type = "shop", size = "S", x = 0.34f, y = 0.30f),
                WxPlace(name = "星河公寓", type = "apartment", size = "M", x = 0.80f, y = 0.80f),
            ),
        )
        val layout = engine.layout(world)
        assertEquals(3, layout.footprints.size)
        for (fp in layout.footprints) {
            val center = layout.places.first { it.placeName == fp.placeName }
            val nearest = layout.places.filter { it.placeName != fp.placeName }
                .minOf { WxMapLayoutMath.dist(center.x, center.y, it.x, it.y) }
            val cap = nearest * WxMapRules.FOOTPRINT_NEIGHBOR_CAP
            assertTrue("${fp.placeName} halfW ${fp.halfW} > cap $cap", fp.halfW <= cap + 1e-3f)
            assertTrue("${fp.placeName} halfH ${fp.halfH} > cap $cap", fp.halfH <= cap + 1e-3f)
            assertTrue(maxOf(fp.halfW, fp.halfH) >= 0.008f)
        }
        // 形状：公园圆斑 / 小店方点 / 公寓院块。
        assertEquals(WxFootprint.SHAPE_BLOB, layout.footprints.first { it.placeName == "滨江广场" }.shape)
        assertEquals(WxFootprint.SHAPE_DOT, layout.footprints.first { it.placeName == "滨江便利店" }.shape)
        assertEquals(WxFootprint.SHAPE_YARD, layout.footprints.first { it.placeName == "星河公寓" }.shape)
        // V8 §3.3：相距很远的地点吃满尺寸表（不受邻居 cap）：S/M/L × 形状系数。
        val far = map(
            places = listOf(
                WxPlace(name = "小店", type = "shop", size = "S", x = 0.2f, y = 0.2f),
                WxPlace(name = "公寓", type = "apartment", size = "M", x = 0.5f, y = 0.5f),
                WxPlace(name = "广场", type = "park", size = "L", x = 0.8f, y = 0.8f),
            ),
        )
        val farFootprints = engine.layout(far).footprints.associateBy { it.placeName }
        assertEquals(WxMapRules.FOOTPRINT_S * 0.72f, farFootprints.getValue("小店").halfW, 1e-4f)
        assertEquals(WxMapRules.FOOTPRINT_M, farFootprints.getValue("公寓").halfW, 1e-4f)
        assertEquals(WxMapRules.FOOTPRINT_L, farFootprints.getValue("广场").halfW, 1e-4f)
    }

    @Test fun `city is deterministic for the same map`() {
        val world = map(
            places = listOf(
                WxPlace(name = "公园", type = "park", size = "L", x = 0.2f, y = 0.3f),
                WxPlace(name = "便利店", type = "shop", size = "S", x = 0.5f, y = 0.5f),
                WxPlace(name = "公寓", type = "apartment", size = "M", x = 0.7f, y = 0.2f),
                WxPlace(name = "学校", type = "school", size = "L", x = 0.3f, y = 0.8f),
                WxPlace(name = "写字楼", type = "work", size = "M", x = 0.8f, y = 0.6f),
            ),
        )
        assertEquals(engine.layout(world).city, WxMapEngineReal().layout(world).city)
    }

    @Test fun `building boxes stay inside their parcel and follow the type templates`() {
        val world = map(
            places = listOf(
                WxPlace(name = "公寓", type = "apartment", size = "M", x = 0.2f, y = 0.3f),
                WxPlace(name = "宅院", type = "courtyard", size = "M", x = 0.5f, y = 0.2f),
                WxPlace(name = "写字楼", type = "work", size = "M", x = 0.8f, y = 0.4f),
                WxPlace(name = "学校", type = "school", size = "L", x = 0.3f, y = 0.8f),
                WxPlace(name = "便利店", type = "shop", size = "S", x = 0.6f, y = 0.6f),
                WxPlace(name = "公园", type = "park", size = "L", x = 0.15f, y = 0.65f),
                WxPlace(name = "商场", type = "market", size = "M", x = 0.7f, y = 0.85f),
                WxPlace(name = "医院", type = "hospital", size = "L", x = 0.45f, y = 0.45f),
            ),
        )
        val city = engine.layout(world).city ?: error("city missing")
        val props = city.props
        for (blk in city.parcels) {
            for (box in props.getValue(blk.placeName).boxes) {
                val hw = box.w / 2f
                val hd = box.d / 2f
                for ((du, dv) in listOf(-hw to -hd, hw to -hd, hw to hd, -hw to hd)) {
                    val p = WxMapCityMath.warp(WxMapCityMath.fromLocal(WxPoint(box.u + du, box.v + dv), box.theta))
                    assertTrue("${blk.placeName} box corner outside parcel", WxMapCityMath.pointInPoly(p.x, p.y, blk.polygon))
                }
                assertTrue(box.h > 0f && box.w >= 18f && box.d >= 16f)
            }
        }
        // 公园：池塘 + 一栋小亭 + 一圈树；小店：一栋带遮阳棚的楼；商场：主楼（天窗）+ 一栋副楼 + 停车位。
        assertTrue(props.getValue("公园").decals.any { it.type == WxGroundDecal.PARK_POND })
        assertTrue("park trees ${props.getValue("公园").trees.size}", props.getValue("公园").trees.size >= 6)
        // 小店两个变体：一栋（2 栋并排），都带遮阳棚。
        assertTrue("shop boxes ${props.getValue("便利店").boxes.size}", props.getValue("便利店").boxes.size in 1..2)
        assertTrue(props.getValue("便利店").boxes.all { it.roof == WxBoxProp.ROOF_AWNING })
        // 商场三个变体：主楼 + 副楼（2 栋）/ U 形（3 栋）/ 大块 + 副楼（2 栋），都有停车位。
        assertTrue("market boxes ${props.getValue("商场").boxes.size}", props.getValue("商场").boxes.size in 2..3)
        assertTrue(props.getValue("商场").decals.any { it.type == WxGroundDecal.PARKING })
        // 学校 L：跑道；写字楼：至少一栋玻璃塔（变体可能带普通材质的裙房）；医院：有红十字屋顶、全部白蓝专属色；公寓：3~4 栋板楼。
        assertTrue(props.getValue("学校").decals.any { it.type == WxGroundDecal.TRACK })
        assertTrue(props.getValue("写字楼").boxes.any { it.style == WxBoxProp.STYLE_GLASS })
        assertTrue(props.getValue("医院").boxes.any { it.roof == WxBoxProp.ROOF_HOSPITAL })
        assertTrue(props.getValue("医院").boxes.all { it.accent != null })
        assertTrue("apartment boxes ${props.getValue("公寓").boxes.size}", props.getValue("公寓").boxes.size in 3..4)
        // 宅院走坡顶模板。
        assertTrue(props.getValue("宅院").boxes.all { it.style == WxBoxProp.STYLE_VILLA })
    }

    @Test fun `ancient and cultivation types get their own footprints`() {
        val world = map(
            places = listOf(
                WxPlace(name = "宗门", type = "sect", size = "L", x = 0.25f, y = 0.25f),
                WxPlace(name = "洞府", type = "cave", size = "M", x = 0.7f, y = 0.2f),
                WxPlace(name = "客栈", type = "inn", size = "L", x = 0.2f, y = 0.6f),
                WxPlace(name = "衙门", type = "yamen", size = "L", x = 0.5f, y = 0.45f),
                WxPlace(name = "戏台", type = "stage", size = "M", x = 0.8f, y = 0.6f),
                WxPlace(name = "茶楼", type = "teahouse", size = "M", x = 0.3f, y = 0.85f),
                WxPlace(name = "灵泉", type = "spring", size = "M", x = 0.6f, y = 0.8f),
                WxPlace(name = "演武场", type = "arena", size = "L", x = 0.85f, y = 0.4f),
                WxPlace(name = "丹房", type = "alchemy", size = "M", x = 0.1f, y = 0.4f),
                WxPlace(name = "医馆", type = "clinic", size = "M", x = 0.45f, y = 0.9f),
                WxPlace(name = "寺庙", type = "temple", size = "L", x = 0.7f, y = 0.95f),
                WxPlace(name = "凉亭", type = "pavilion", size = "S", x = 0.1f, y = 0.9f),
            ),
        )
        val props = engine.layout(world).city?.props ?: error("city missing")
        // 2026-12-26：古代 / 修仙类型不再借现代模板——每类有自己的殿宇 / 院落 / 装饰。
        assertTrue("sect boxes ${props.getValue("宗门").boxes.size}", props.getValue("宗门").boxes.size >= 3)
        assertTrue(props.getValue("洞府").decals.any { it.type == WxGroundDecal.ROCK_FACE })
        assertTrue("inn boxes ${props.getValue("客栈").boxes.size}", props.getValue("客栈").boxes.size >= 3)
        assertTrue(props.getValue("衙门").decals.any { it.type == WxGroundDecal.WALL_RING })
        assertTrue(props.getValue("戏台").decals.any { it.type == WxGroundDecal.RAISED_STAGE })
        assertTrue(props.getValue("茶楼").decals.any { it.type == WxGroundDecal.CAFE_TABLES })
        assertTrue(props.getValue("灵泉").decals.any { it.type == WxGroundDecal.PARK_POND })
        assertTrue(props.getValue("演武场").decals.any { it.type == WxGroundDecal.RAISED_STAGE })
        assertTrue(props.getValue("丹房").decals.any { it.type == WxGroundDecal.FURNACE })
        assertTrue("clinic boxes ${props.getValue("医馆").boxes.size}", props.getValue("医馆").boxes.size in 2..3)
        assertTrue("temple boxes ${props.getValue("寺庙").boxes.size}", props.getValue("寺庙").boxes.size >= 3)
        // 凉亭只摆一座小亭，不是一大片广场。
        assertEquals(1, props.getValue("凉亭").boxes.size)
    }

    @Test fun `road names classify into avenue street and lane`() {
        assertEquals(WxMapRoadLevels.AVENUE, WxMapRoadLevels.of("镜花大道"))
        assertEquals(WxMapRoadLevels.AVENUE, WxMapRoadLevels.of("人民大街"))
        assertEquals(WxMapRoadLevels.STREET, WxMapRoadLevels.of("镜花北路"))
        assertEquals(WxMapRoadLevels.STREET, WxMapRoadLevels.of("梧桐路"))
        assertEquals(WxMapRoadLevels.LANE, WxMapRoadLevels.of("镜花南巷"))
        assertEquals(WxMapRoadLevels.LANE, WxMapRoadLevels.of(""))
    }

    @Test fun `blocks sharing a road name tag the cut as a named road`() {
        val world = map(
            places = listOf(
                WxPlace(name = "镜花公寓", type = "apartment", size = "M", x = 0.45f, y = 0.35f, road = "镜花大道"),
                WxPlace(name = "镜花商店", type = "shop", size = "S", x = 0.55f, y = 0.35f, road = "镜花大道"),
                WxPlace(name = "镜花咖啡", type = "cafe", size = "S", x = 0.45f, y = 0.5f, road = "镜花大道"),
                WxPlace(name = "梧桐公园", type = "park", size = "M", x = 0.6f, y = 0.5f, road = "梧桐路"),
            ),
        )
        val city = engine.layout(world).city ?: error("city missing")
        val named = city.roadSegs.filter { it.name.isNotBlank() }
        assertTrue("named segments ${named.map { it.name }}", named.any { it.name == "镜花大道" })
        // 路的 name 与 level 必须一致（渲染按 level 取宽度）。
        assertTrue(named.all { WxMapRoadLevels.of(it.name) == it.level })
        // 路名标签贴在具名切缝上，不再是随便挑一条街区边。
        assertTrue(city.roadLabels.any { it.name == "镜花大道" })
    }

    @Test fun `distance conversion follows the four scale tiers and walking speed`() {
        val a = WxPoint(0f, 0f)
        val b = WxPoint(0.5f, 0f)
        assertEquals(300f, WxMapLayoutMath.normDistanceMeters(a, b, "neighborhood"), 1e-3f)
        assertEquals(1250f, WxMapLayoutMath.normDistanceMeters(a, b, "district"), 1e-3f)
        assertEquals(5000f, WxMapLayoutMath.normDistanceMeters(a, b, "city"), 1e-3f)
        assertEquals(20000f, WxMapLayoutMath.normDistanceMeters(a, b, "region"), 1e-3f)
        // 4.5 km/h = 75 米/分钟，向上取整、至少 1 分钟。
        assertEquals(4, WxMapLayoutMath.walkingMinutes(300f))
        assertEquals(1, WxMapLayoutMath.walkingMinutes(10f))
        assertEquals(17, WxMapLayoutMath.walkingMinutes(1250f))
    }

    @Test fun `empty map lays out to a blank canvas without crashing`() {
        val layout = engine.layout(map())
        assertTrue(layout.places.isEmpty())
        assertNull(layout.city)
        assertTrue(layout.districts.isEmpty())
        assertTrue(engine.validate(map()).ok)
    }
}
