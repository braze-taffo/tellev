package app.tellev.feature.wechat

import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WxContact
import app.tellev.core.wechat.WxMapData
import app.tellev.core.wechat.WxMoodState
import app.tellev.core.wechat.WxNearbyPerson
import app.tellev.core.wechat.WxNearbyProfile
import app.tellev.core.wechat.WxPlace
import app.tellev.feature.wechat.map.WX_MAP_LABEL_DEFAULT_CENTER
import app.tellev.feature.wechat.map.WX_MAP_LABEL_HEIGHT_DP
import app.tellev.feature.wechat.map.WX_MAP_PIN_RADIUS_DP
import app.tellev.feature.wechat.map.WxMapHitTarget
import app.tellev.feature.wechat.map.WxMapLabelRect
import app.tellev.feature.wechat.map.WxMapViewState
import app.tellev.feature.wechat.map.buildEncounterSystemPrompt
import app.tellev.feature.wechat.map.buildEncounterUserTurn
import app.tellev.feature.wechat.map.localTemplateOpening
import app.tellev.feature.wechat.map.parseEncounterOpening
import app.tellev.feature.wechat.map.wxMapApplyGesture
import app.tellev.feature.wechat.map.wxMapAvatarFile
import app.tellev.feature.wechat.map.wxMapClampScale
import app.tellev.feature.wechat.map.wxMapDayWord
import app.tellev.feature.wechat.map.wxMapFogPillCenterPx
import app.tellev.feature.wechat.map.wxMapLabelWidthDp
import app.tellev.feature.wechat.map.wxMapMoodColor
import app.tellev.feature.wechat.map.wxMapPeopleAtPlace
import app.tellev.feature.wechat.map.wxMapPeopleInRegion
import app.tellev.feature.wechat.map.wxMapPickTarget
import app.tellev.feature.wechat.map.wxMapPinColor
import app.tellev.feature.wechat.map.wxMapPlaceLabelOffsets
import app.tellev.feature.wechat.map.wxMapPxToNorm
import app.tellev.feature.wechat.map.wxMapResolvePeople
import app.tellev.feature.wechat.map.wxMapRoadWidthDp
import androidx.compose.ui.geometry.Offset
import app.tellev.core.wechat.map.WxDistrictShape
import app.tellev.core.wechat.map.WxPlacedPin
import app.tellev.core.wechat.map.WxPoint
import app.tellev.feature.wechat.map.wxMapDistrictLabelCenters
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * M3 地图 UI 的可测逻辑（设计纪要 §17.1：纯算法 JVM 测）：
 * 视口缩放 clamp / 手势锚定 / 命中检测几何、人形解析、偶遇模板与提示词。
 */
class WxMapUiTest {

    // ----------------------------------------------------------------------
    // 视口：缩放 clamp / 手势锚定 / 归一化 ↔ 像素互逆
    // ----------------------------------------------------------------------

    @Test
    fun `scale is clamped between 0_6 and 3_0`() {
        assertEquals(0.6f, wxMapClampScale(0.1f))
        assertEquals(3.0f, wxMapClampScale(9f))
        assertEquals(1.5f, wxMapClampScale(1.5f))
    }

    @Test
    fun `gesture zoom keeps the content point under the centroid`() {
        val start = WxMapViewState(scale = 1f, offsetX = -20f, offsetY = -40f)
        val centroidX = 300f
        val centroidY = 200f
        val next = wxMapApplyGesture(start, centroidX, centroidY, 2f, 0f, 0f)
        assertEquals(2f, next.scale)
        // 质心下的内容点在缩放前后应该没动。
        val before = wxMapPxToNorm(centroidX, centroidY, 1000f, 1000f, start)
        val after = wxMapPxToNorm(centroidX, centroidY, 1000f, 1000f, next)
        assertEquals(before.x, after.x, 1e-4f)
        assertEquals(before.y, after.y, 1e-4f)
    }

    @Test
    fun `gesture clamps over-zoom while keeping anchor`() {
        val start = WxMapViewState(scale = 2.8f, offsetX = 0f, offsetY = 0f)
        val next = wxMapApplyGesture(start, 500f, 500f, 2f, 0f, 0f)
        assertEquals(3.0f, next.scale)
        val start2 = WxMapViewState(scale = 0.7f, offsetX = 0f, offsetY = 0f)
        val next2 = wxMapApplyGesture(start2, 500f, 500f, 0.5f, 0f, 0f)
        assertEquals(0.6f, next2.scale)
    }

    @Test
    fun `pan moves the viewport without changing scale`() {
        val start = WxMapViewState(scale = 1.2f, offsetX = 0f, offsetY = 0f)
        val next = wxMapApplyGesture(start, 400f, 400f, 1f, 30f, -50f)
        assertEquals(1.2f, next.scale)
        assertEquals(30f, next.offsetX)
        assertEquals(-50f, next.offsetY)
    }

    @Test
    fun `norm to px and px to norm are inverses`() {
        val view = WxMapViewState(scale = 1.7f, offsetX = 40f, offsetY = -60f)
        val px = app.tellev.feature.wechat.map.wxMapNormToPx(0.25f, 0.8f, 800f, 600f, view)
        val norm = wxMapPxToNorm(px.x, px.y, 800f, 600f, view)
        assertEquals(0.25f, norm.x, 1e-4f)
        assertEquals(0.8f, norm.y, 1e-4f)
    }

    // ----------------------------------------------------------------------
    // 命中检测
    // ----------------------------------------------------------------------

    @Test
    fun `pick returns the nearest target inside its radius`() {
        val view = WxMapViewState() // scale 1, offset 0 → 内容坐标即视口坐标
        val place = WxMapHitTarget("place:p1", contentX = 200f, contentY = 300f, radiusPx = 26f)
        val person = WxMapHitTarget("person:nearby:a", contentX = 230f, contentY = 285f, radiusPx = 18f)
        val targets = listOf(place, person)
        // 离 person 更近 → person 赢。
        assertEquals("person:nearby:a", wxMapPickTarget(228f, 284f, 1000f, 1000f, view, targets)?.key)
        // 在 place 半径内但离 person 远 → place。
        assertEquals("place:p1", wxMapPickTarget(180f, 300f, 1000f, 1000f, view, targets)?.key)
        // 两者都够不着 → null（空白，关卡片）。
        assertNull(wxMapPickTarget(500f, 500f, 1000f, 1000f, view, targets))
    }

    @Test
    fun `pick accounts for viewport transform`() {
        val view = WxMapViewState(scale = 2f, offsetX = -100f, offsetY = -100f)
        val place = WxMapHitTarget("place:p1", contentX = 200f, contentY = 200f, radiusPx = 26f)
        // 内容 (200,200) 在视口上是 (200*2-100, 200*2-100) = (300,300)。
        assertEquals("place:p1", wxMapPickTarget(300f, 300f, 1000f, 1000f, view, listOf(place))?.key)
        assertNull(wxMapPickTarget(200f, 200f, 1000f, 1000f, view, listOf(place)))
    }

    @Test
    fun `hit radius is defined in screen pixels not content pixels`() {
        // scale 0.6：内容点 (100,100) 显示在屏幕 (60,60)。屏幕距 25px < 26px 半径 → 命中。
        val view = WxMapViewState(scale = 0.6f)
        val place = WxMapHitTarget("place:p1", contentX = 100f, contentY = 100f, radiusPx = 26f)
        assertEquals("place:p1", wxMapPickTarget(85f, 60f, 1000f, 1000f, view, listOf(place))?.key)
        // 屏幕距 40px > 26px 半径 → 不命中（半径不随缩放变化）。
        assertNull(wxMapPickTarget(20f, 60f, 1000f, 1000f, view, listOf(place)))
    }

    @Test
    fun `fog pill center is clamped so the pill stays inside the canvas`() {
        // 中部：中心不动。
        assertEquals(400f, wxMapFogPillCenterPx(400f, 1000f, 200f), 1e-4f)
        // 贴左锚点（锚点在 x=60px）：药丸宽 200、半宽 100 → 中心挪到 100，左缘正好贴 0。
        assertEquals(100f, wxMapFogPillCenterPx(60f, 1000f, 200f), 1e-4f)
        // 贴右锚点：中心挪到 1000 - 100 = 900。
        assertEquals(900f, wxMapFogPillCenterPx(960f, 1000f, 200f), 1e-4f)
        // 药丸比画布还宽：居中放下，不来回抖。
        assertEquals(500f, wxMapFogPillCenterPx(60f, 1000f, 1200f), 1e-4f)
    }

    // ----------------------------------------------------------------------
    // 地点标签避让
    // ----------------------------------------------------------------------

    private fun labelRect(
        pin: WxPlacedPin,
        center: Offset,
        label: String,
        canvasW: Float = 400f,
        canvasH: Float = 800f,
    ): WxMapLabelRect {
        val ax = pin.x * canvasW
        val ay = pin.y * canvasH
        val w = wxMapLabelWidthDp(label)
        val h = WX_MAP_LABEL_HEIGHT_DP
        return WxMapLabelRect(ax + center.x - w / 2f, ay + center.y - h / 2f, ax + center.x + w / 2f, ay + center.y + h / 2f)
    }

    @Test
    fun `label offsets keep default below-pin position when pins are far apart`() {
        val pins = listOf(
            WxPlacedPin("p1", 0.2f, 0.2f, ""),
            WxPlacedPin("p2", 0.8f, 0.8f, ""),
        )
        val labels = mapOf("p1" to "家", "p2" to "公司")
        val offsets = wxMapPlaceLabelOffsets(pins, { labels.getValue(it) }, 400f, 800f, pxPerDp = 1f)
        assertEquals(WX_MAP_LABEL_DEFAULT_CENTER, offsets.getValue("p1"))
        assertEquals(WX_MAP_LABEL_DEFAULT_CENTER, offsets.getValue("p2"))
        assertTrue(wxMapLabelWidthDp("家") < wxMapLabelWidthDp("公司"))
    }

    @Test
    fun `adjacent pin labels are nudged apart instead of overlapping`() {
        val pins = listOf(
            WxPlacedPin("p1", 0.2f, 0.5f, ""),
            WxPlacedPin("p2", 0.3f, 0.5f, ""),
        )
        val labels = mapOf("p1" to "林芝夏家", "p2" to "江棠家")
        val offsets = wxMapPlaceLabelOffsets(pins, { labels.getValue(it) }, 400f, 800f, pxPerDp = 1f)
        // p1 默认位；p2 与 p1 挤在一起必须换位。
        assertEquals(WX_MAP_LABEL_DEFAULT_CENTER, offsets.getValue("p1"))
        assertTrue(offsets.getValue("p2") != WX_MAP_LABEL_DEFAULT_CENTER)
        val r1 = labelRect(pins[0], offsets.getValue("p1"), labels.getValue("p1"))
        val r2 = labelRect(pins[1], offsets.getValue("p2"), labels.getValue("p2"))
        assertEquals(0f, r1.overlapArea(r2), 1e-4f)
    }

    @Test
    fun `dense cluster yields pairwise non-overlapping label rects`() {
        val pins = listOf(
            WxPlacedPin("p1", 0.20f, 0.30f, ""),
            WxPlacedPin("p2", 0.30f, 0.32f, ""),
            WxPlacedPin("p3", 0.25f, 0.42f, ""),
            WxPlacedPin("p4", 0.50f, 0.30f, ""),
            WxPlacedPin("p5", 0.65f, 0.35f, ""),
        )
        val labels = mapOf(
            "p1" to "林芝夏家", "p2" to "江棠家", "p3" to "公共楼道", "p4" to "星河街角公园", "p5" to "星河便利店",
        )
        val offsets = wxMapPlaceLabelOffsets(pins, { labels.getValue(it) }, 1080f, 2140f, pxPerDp = 2.75f)
        val rects = pins.map { labelRect(it, offsets.getValue(it.placeId), labels.getValue(it.placeId), 1080f / 2.75f, 2140f / 2.75f) }
        for (i in rects.indices) {
            for (j in i + 1 until rects.size) {
                assertEquals("labels $i/$j overlap", 0f, rects[i].overlapArea(rects[j]), 1e-3f)
            }
        }
        // 标签不盖任何图钉圆章。
        for ((i, rect) in rects.withIndex()) {
            for ((j, pin) in pins.withIndex()) {
                val ax = pin.x * 1080f / 2.75f
                val ay = pin.y * 2140f / 2.75f
                val pinRect = WxMapLabelRect(ax - WX_MAP_PIN_RADIUS_DP, ay - WX_MAP_PIN_RADIUS_DP, ax + WX_MAP_PIN_RADIUS_DP, ay + WX_MAP_PIN_RADIUS_DP)
                assertEquals("label $i covers pin $j", 0f, rect.overlapArea(pinRect), 1e-3f)
            }
        }
    }

    @Test
    fun `district label moves off a place label sitting on the centroid`() {
        val pins = listOf(WxPlacedPin("p1", 0.5f, 0.5f, ""))
        val labels = mapOf("p1" to "江棠家")
        val placeOffsets = mapOf("p1" to WX_MAP_LABEL_DEFAULT_CENTER)
        // 正方形片区质心在 (0.5, 0.5)；图钉 + 地点标签正压在那里。
        val polygon = listOf(WxPoint(0.4f, 0.4f), WxPoint(0.6f, 0.4f), WxPoint(0.6f, 0.6f), WxPoint(0.4f, 0.6f))
        val centers = wxMapDistrictLabelCenters(
            districts = listOf(WxDistrictShape(name = "星河住宅片区", polygon = polygon)),
            places = pins,
            placeLabelOf = { labels.getValue(it) },
            placeOffsets = placeOffsets,
            widthPx = 400f,
            heightPx = 800f,
            pxPerDp = 1f,
        )
        val c = centers.getValue("星河住宅片区")
        val halfW = wxMapLabelWidthDp("星河住宅片区") / 2f
        val halfH = WX_MAP_LABEL_HEIGHT_DP / 2f
        val rect = WxMapLabelRect(c.x - halfW, c.y - halfH, c.x + halfW, c.y + halfH)
        val pinRect = WxMapLabelRect(200f - WX_MAP_PIN_RADIUS_DP, 400f - WX_MAP_PIN_RADIUS_DP, 200f + WX_MAP_PIN_RADIUS_DP, 400f + WX_MAP_PIN_RADIUS_DP)
        assertEquals(0f, rect.overlapArea(pinRect), 1e-3f)
        assertTrue(c != Offset(200f, 400f))
        val placeRect = labelRect(pins[0], WX_MAP_LABEL_DEFAULT_CENTER, "江棠家")
        assertEquals(0f, rect.overlapArea(placeRect), 1e-3f)
    }

    @Test
    fun `district label stays at the centroid when the spot is free`() {
        val polygon = listOf(WxPoint(0.7f, 0.7f), WxPoint(0.9f, 0.7f), WxPoint(0.8f, 0.9f))
        val centers = wxMapDistrictLabelCenters(
            districts = listOf(WxDistrictShape(name = "空片区", polygon = polygon)),
            places = emptyList(),
            placeLabelOf = { "" },
            placeOffsets = emptyMap(),
            widthPx = 400f,
            heightPx = 800f,
            pxPerDp = 1f,
        )
        val c = centers.getValue("空片区")
        assertEquals(0.8f * 400f, c.x, 1e-3f)
        assertEquals((0.7f + 0.7f + 0.9f) / 3f * 800f, c.y, 1e-3f)
    }

    // ----------------------------------------------------------------------
    // 人形解析
    // ----------------------------------------------------------------------

    @Rule
    @JvmField
    val tmp = TemporaryFolder()

    private fun place(id: String, name: String = id) = WxPlace(id = id, name = name, x = 0.5f, y = 0.5f)

    @Test
    fun `resolve people reads placeId first then placeRegion`() {
        val root = tmp.newFolder()
        val mapData = WxMapData(id = "m", places = listOf(WxPlace(id = "p1", name = "家", x = 0.5f, y = 0.5f)))
        val data = WechatData(
            map = mapData,
            nowMillis = 1_000L,
            contacts = listOf(
                WxContact(id = "c1", nickname = "林夏", placeId = "p1"),
                WxContact(id = "c2", nickname = "陈默", placeId = null, placeRegion = "青云宗"),
                // 都没有 → 不上图。
                WxContact(id = "c3", nickname = "路人"),
            ),
            nearbyPeople = listOf(
                WxNearbyPerson(id = "n1", name = "苏清", placeId = "p1", mood = WxMoodState(mood = "愉悦"), statusText = "巡视宗门"),
                WxNearbyPerson(id = "n2", name = "阿远", region = "樱岛"),
                WxNearbyPerson(id = "n3", name = "漂着"),
            ),
        )
        val people = wxMapResolvePeople(data, root)
        assertEquals(4, people.size)
        // 联系人：placeId 非空用 placeId，否则 placeRegion；永远是好友（实线）。
        assertEquals("contact:c1", people[0].key)
        assertEquals("p1", people[0].placeId)
        assertTrue(people[0].friend)
        assertEquals("青云宗", people[1].region)
        assertEquals("", people[1].placeId)
        // 附近的人：未互动虚线，心情与近况直读。
        assertEquals("p1", people[2].placeId)
        assertFalse(people[2].friend)
        assertEquals("愉悦", people[2].mood)
        assertEquals("巡视宗门", people[2].statusText)
        assertEquals("樱岛", people[3].region)
    }

    @Test
    fun `people group by place and by region`() {
        val root = tmp.newFolder()
        val data = WechatData(
            map = WxMapData(id = "m", places = listOf(WxPlace(id = "p1", name = "家", x = 0.5f, y = 0.5f))),
            nowMillis = 1_000L,
            nearbyPeople = listOf(
                WxNearbyPerson(id = "n1", name = "a", placeId = "p1"),
                WxNearbyPerson(id = "n2", name = "b", placeId = "p1"),
                WxNearbyPerson(id = "n3", name = "c", region = "雾都"),
            ),
        )
        val people = wxMapResolvePeople(data, root)
        assertEquals(2, wxMapPeopleAtPlace(people, "p1").size)
        assertEquals(1, wxMapPeopleInRegion(people, "雾都").size)
        assertTrue(wxMapPeopleAtPlace(people, "p404").isEmpty())
    }

    @Test
    fun `avatar file resolves uploaded file then falls back`() {
        val root = tmp.newFolder()
        File(root, "avatars").mkdirs()
        val uploaded = File(root, "avatars/av1.png").apply { writeText("x") }
        assertEquals(uploaded, wxMapAvatarFile("avatars/av1.png", "char1", root))
        // 头像缺失时不抛错，回落 null（角色卡文件路径只是常规猜测，不存在就 null）。
        assertNull(wxMapAvatarFile("", "", root))
        assertNull(wxMapAvatarFile("avatars/missing.png", "", root))
    }

    // ----------------------------------------------------------------------
    // 配色 / 线宽映射
    // ----------------------------------------------------------------------

    @Test
    fun `pin and mood colors map by type and mood`() {
        val c = fakeMapColors()
        assertEquals(c.pinHome, wxMapPinColor("home", c))
        assertEquals(c.pinCafe, wxMapPinColor("cafe", c))
        assertEquals(c.pinOther, wxMapPinColor("shop", c))
        assertEquals(c.pinOther, wxMapPinColor("", c))
        assertEquals(c.moodJoy, wxMapMoodColor("愉悦", c))
        assertEquals(c.moodGuard, wxMapMoodColor("戒备", c))
        assertEquals(c.moodCalm, wxMapMoodColor(null, c))
        assertEquals(c.moodCalm, wxMapMoodColor("未知", c))
    }

    @Test
    fun `road width tiers follow the design`() {
        assertEquals(6.5f, wxMapRoadWidthDp("main"))
        assertEquals(3.5f, wxMapRoadWidthDp("link"))
        assertEquals(1.5f, wxMapRoadWidthDp("alley"))
        assertEquals(1.5f, wxMapRoadWidthDp("unknown"))
    }

    // ----------------------------------------------------------------------
    // 偶遇：本地模板 / 提示词 / 解析
    // ----------------------------------------------------------------------

    @Test
    fun `local template fills day word place name and person`() {
        // 2026-12-22 15:00 之类的时间戳；用固定毫秒算时段。
        val cal = java.util.Calendar.getInstance().apply {
            set(2026, 11, 22, 15, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val opening = localTemplateOpening(WxPlace(id = "p", name = "猫咖啡", type = "cafe"), "林夏", cal.timeInMillis)
        assertTrue(opening.contains("猫咖啡"))
        assertTrue(opening.contains("林夏"))
        assertTrue(opening.contains("午后"))
        assertFalse(opening.contains("%s"))
    }

    @Test
    fun `day word covers four segments`() {
        assertEquals("凌晨", wxMapDayWord(2))
        assertEquals("上午", wxMapDayWord(9))
        assertEquals("午后", wxMapDayWord(15))
        assertEquals("夜里", wxMapDayWord(23))
    }

    @Test
    fun `encounter prompt carries world place people and hint`() {
        val map = WxMapData(worldName = "云梦泽", style = "水乡修仙")
        val place = WxPlace(id = "p", name = "猫咖啡", type = "cafe", description = "滨江路拐角的小店")
        val system = buildEncounterSystemPrompt()
        val user = buildEncounterUserTurn(
            map = map,
            place = place,
            personName = "林夏",
            personProfile = "店主，爱猫",
            personMood = "愉悦",
            personStatus = "在等人",
            presentNames = listOf("林夏", "陈默"),
            userHint = "假装巧合地撞见",
        )
        // 系统侧：只写用户动作、不替对方说话的硬性要求。
        assertTrue(system.contains("只写「我」"))
        assertTrue(system.contains("不要替对方说话"))
        // 用户侧：世界观 / 地点 / 在场 / 档案 / 心情 / 点题全部带上。
        assertTrue(user.contains("云梦泽"))
        assertTrue(user.contains("水乡修仙"))
        assertTrue(user.contains("猫咖啡"))
        assertTrue(user.contains("滨江路拐角的小店"))
        assertTrue(user.contains("林夏、陈默"))
        assertTrue(user.contains("心情：愉悦"))
        assertTrue(user.contains("在等人"))
        assertTrue(user.contains("店主，爱猫"))
        assertTrue(user.contains("假装巧合地撞见"))
        // 没有点题时不出点题行。
        val noHint = buildEncounterUserTurn(map, place, "林夏", "", null, "", emptyList(), "")
        assertFalse(noHint.contains("用户点题"))
    }

    @Test
    fun `parse strips fences prefixes and quotes`() {
        assertEquals("我在店里坐下", parseEncounterOpening("```text\n我在店里坐下\n```"))
        assertEquals("我在店里坐下", parseEncounterOpening("开场白：我在店里坐下"))
        assertEquals("我在店里坐下", parseEncounterOpening("【开场白】我在店里坐下"))
        assertEquals("我在店里坐下", parseEncounterOpening("「我在店里坐下」"))
        assertEquals("我在店里坐下", parseEncounterOpening("  我在店里坐下  \n"))
        assertEquals("", parseEncounterOpening("   "))
    }
}

/** 测试用色板：颜色本身无所谓，只验映射关系（不写 Color(0x…) 字面量）。 */
private fun fakeColor(i: Int): androidx.compose.ui.graphics.Color =
    androidx.compose.ui.graphics.Color(i / 255f, (i % 7) / 28f, 0f)

private fun fakeMapColors(): app.tellev.feature.wechat.WxMapColors = app.tellev.feature.wechat.WxMapColors(
    paper = fakeColor(1),
    block = fakeColor(2),
    blockLine = fakeColor(3),
    roadCase = fakeColor(4),
    roadFill = fakeColor(5),
    water = fakeColor(6),
    waterEdge = fakeColor(7),
    park = fakeColor(8),
    parkTree = fakeColor(9),
    fog = fakeColor(10),
    pinBg = fakeColor(11),
    labelBg = fakeColor(12),
    labelFg = fakeColor(13),
    meDot = fakeColor(14),
    moodJoy = fakeColor(15),
    moodCalm = fakeColor(16),
    moodLow = fakeColor(17),
    moodAnnoy = fakeColor(18),
    moodGuard = fakeColor(19),
    pinHome = fakeColor(20),
    pinWork = fakeColor(21),
    pinCafe = fakeColor(22),
    pinSchool = fakeColor(23),
    pinPark = fakeColor(24),
    pinHospital = fakeColor(25),
    pinOther = fakeColor(26),
)
