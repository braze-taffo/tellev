package app.tellev.feature.wechat

import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WX_ME
import app.tellev.core.wechat.WxContact
import app.tellev.core.wechat.WxGreetingChat
import app.tellev.core.wechat.WxMapData
import app.tellev.core.wechat.WxMoodState
import app.tellev.core.wechat.WxNearbyPerson
import app.tellev.core.wechat.WxNearbyProfile
import app.tellev.core.wechat.WxMessage
import app.tellev.core.wechat.WxPlace
import app.tellev.feature.wechat.map.WX_MAP_AVATAR_SIZE_DP
import app.tellev.feature.wechat.map.WX_MAP_BUBBLE_HEIGHT_DP
import app.tellev.feature.wechat.map.WX_MAP_BUBBLE_ROW_GAP_DP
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
import app.tellev.feature.wechat.map.WX_MAP_DEFAULT_SCALE
import app.tellev.feature.wechat.map.WX_MAP_FLING_DECAY
import app.tellev.feature.wechat.map.wxMapApplyGesture
import app.tellev.feature.wechat.map.wxMapFlingStep
import app.tellev.feature.wechat.map.wxMapQuantizeScale
import app.tellev.feature.wechat.map.wxMapRingScale
import app.tellev.feature.wechat.map.wxMapClampToPanBounds
import app.tellev.core.wechat.map.wxMapOutskirtsCells
import app.tellev.feature.wechat.map.wxMapPanBounds
import app.tellev.feature.wechat.map.wxMapResist
import app.tellev.feature.wechat.map.wxMapAvatarFile
import app.tellev.feature.wechat.map.wxMapAvatarMoreCount
import app.tellev.feature.wechat.map.wxMapAvatarRingCenterDp
import app.tellev.feature.wechat.map.wxMapAvatarRingMax
import app.tellev.feature.wechat.map.wxMapAvatarRingRadiusDp
import app.tellev.feature.wechat.map.wxMapAvatarSlotCount
import app.tellev.feature.wechat.map.wxMapClampScale
import app.tellev.feature.wechat.map.wxMapDayWord
import app.tellev.feature.wechat.map.wxMapDistanceBetween
import app.tellev.feature.wechat.map.wxMapEdgeArrows
import app.tellev.feature.wechat.map.wxMapFogPillCenterPx
import app.tellev.feature.wechat.map.wxMapLodLevel
import app.tellev.feature.wechat.map.wxMapLodShowsLabel
import app.tellev.feature.wechat.map.wxMapSafeAreaObstacles
import app.tellev.feature.wechat.map.wxMapScaleBar
import app.tellev.feature.wechat.map.WX_MAP_AVATAR_RING_RADIUS_DP
import app.tellev.feature.wechat.map.WX_MAP_BOTTOM_SAFE_DP
import app.tellev.feature.wechat.map.WX_MAP_TOP_BAR_DP
import app.tellev.feature.wechat.map.wxMapLabelWidthDp
import app.tellev.feature.wechat.map.wxMapMoodColor
import app.tellev.feature.wechat.map.wxMapPeopleAtPlace
import app.tellev.feature.wechat.map.wxMapPeopleInRegion
import app.tellev.feature.wechat.map.wxMapPickTarget
import app.tellev.feature.wechat.map.wxMapPinColor
import app.tellev.feature.wechat.map.wxMapPlaceLabelOffsets
import app.tellev.feature.wechat.map.wxMapNearbyPersonKey
import app.tellev.feature.wechat.map.wxMapPxToNorm
import app.tellev.feature.wechat.map.wxMapReplyBubbleCentersDp
import app.tellev.feature.wechat.map.wxMapReplyPreviews
import app.tellev.feature.wechat.map.wxMapReplyPreview
import app.tellev.feature.wechat.map.wxMapBubbleWidthDp
import app.tellev.feature.wechat.map.wxMapResolvePeople
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.luminance
import app.tellev.core.wechat.map.WxDistrictShape
import app.tellev.feature.wechat.map.wxMapClipPolylineToPolygon
import app.tellev.feature.wechat.map.wxMapReplyTailGeometry
import app.tellev.core.wechat.map.WxMapLayout
import app.tellev.core.wechat.map.WxMapTheme
import app.tellev.core.wechat.map.WxMapRoadMode
import app.tellev.core.wechat.map.WxMapRoofStyle
import app.tellev.core.wechat.map.wxMapRoadMode
import app.tellev.core.wechat.map.wxMapRoofStyle
import app.tellev.core.wechat.map.WxPlacedPin
import app.tellev.core.wechat.map.WxPoint
import app.tellev.feature.wechat.map.wxMapDistrictLabelCenters
import app.tellev.feature.wechat.map.wxMapMePlaceName
import app.tellev.feature.wechat.map.wxMapViewCenteredOn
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

    // ----------------------------------------------------------------------
    // 惯性滑动（2026-12-27）：松手速度 → 指数衰减滑行，撞边界停轴 + 收滑夹位
    // ----------------------------------------------------------------------

    @Test
    fun `fling step advances the viewport and decays velocity`() {
        val start = WxMapViewState(scale = 1.3f, offsetX = 0f, offsetY = 0f)
        val (next, v) = wxMapFlingStep(start, 1000f, -500f, 0.033f, 1000f, 2000f, 240f)
        // 前进方向与速度一致（位置积分用衰减前的速度）。
        assertTrue(next.offsetX > 0f)
        assertTrue(next.offsetY < 0f)
        assertEquals(1000f * 0.033f, next.offsetX - start.offsetX, 1f)
        // 速度按 exp(-dt × DECAY) 衰减。
        val decayed = kotlin.math.exp(-0.033f * WX_MAP_FLING_DECAY)
        assertEquals(1000f * decayed, v.first, 1f)
        assertEquals(-500f * decayed, v.second, 1f)
    }

    @Test
    fun `fling stops at the world edge instead of running away`() {
        // 贴着世界右缘往界外滑：位置只许越出 maxOver 余量，撞墙后该轴速度清零。
        val b0 = wxMapPanBounds(1000f, 2000f, 1.3f)
        val start = wxMapClampToPanBounds(WxMapViewState(scale = 1.3f, offsetX = b0.maxX, offsetY = 0f), 1000f, 2000f)
        val maxOver = 240f
        var v = start
        var vel = 3000f to 0f
        repeat(200) {
            val (next, nv) = wxMapFlingStep(v, vel.first, vel.second, 0.016f, 1000f, 2000f, maxOver)
            v = next
            vel = nv
        }
        val b = wxMapPanBounds(1000f, 2000f, v.scale)
        assertTrue(v.offsetX <= b.maxX + maxOver + 1f)
        assertEquals(0f, vel.first, 1e-3f)
        // 收滑硬夹位后回到界内。
        val clamped = wxMapClampToPanBounds(v, 1000f, 2000f)
        assertTrue(clamped.offsetX <= b.maxX + 1e-3f)
    }

    @Test
    fun `fling step ignores non positive dt`() {
        val start = WxMapViewState(scale = 1.3f, offsetX = 12f, offsetY = -8f)
        val (next, v) = wxMapFlingStep(start, 800f, 800f, 0f, 1000f, 2000f, 240f)
        assertEquals(start, next)
        assertEquals(800f, v.first, 1e-4f)
    }

    @Test
    fun `quantized scale changes only on eighth steps`() {
        assertEquals(1.25f, wxMapQuantizeScale(1.26f))
        assertEquals(1.25f, wxMapQuantizeScale(1.29f))
        assertEquals(1.375f, wxMapQuantizeScale(1.36f))
        assertEquals(0.625f, wxMapQuantizeScale(0.6f))
    }

    @Test
    fun `ring scale snaps to the avatar tier thresholds`() {
        assertEquals(1f, wxMapRingScale(1.49f))
        assertEquals(1.5f, wxMapRingScale(1.5f))
        assertEquals(1.5f, wxMapRingScale(2.19f))
        assertEquals(2.2f, wxMapRingScale(2.5f))
    }

    @Test
    fun `centered view puts the given point at the viewport center`() {
        val view = wxMapViewCenteredOn(0.5f, 0.5f, 1000f, 2000f, 1.2f)
        assertEquals(1.2f, view.scale, 1e-6f)
        val px = app.tellev.feature.wechat.map.wxMapNormToPx(0.5f, 0.5f, 1000f, 2000f, view)
        assertEquals(500f, px.x, 1e-3f)
        assertEquals(1000f, px.y, 1e-3f)
    }

    @Test
    fun `centered view clamps to the world rect instead of drifting out of bounds`() {
        // V8 §4B.1：程序化落位的夹位范围从「内容盖满视口」改成「世界矩形盖满视口」。
        val view = wxMapViewCenteredOn(0.02f, 0.98f, 1000f, 2000f, 1.2f)
        val b = wxMapPanBounds(1000f, 2000f, view.scale)
        assertTrue(view.offsetX >= b.minX - 1e-3f && view.offsetX <= b.maxX + 1e-3f)
        assertTrue(view.offsetY >= b.minY - 1e-3f && view.offsetY <= b.maxY + 1e-3f)
    }

    @Test
    fun `centered view centers a map smaller than the viewport`() {
        val view = wxMapViewCenteredOn(0.5f, 0.5f, 1000f, 2000f, 0.6f)
        assertEquals(0.6f, view.scale, 1e-6f)
        // 内容宽 600 / 高 1200 → 左右各留 200、上下各留 400。
        assertEquals(200f, view.offsetX, 1e-3f)
        assertEquals(400f, view.offsetY, 1e-3f)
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
    fun `avatar ring sits on the upper half around the pin`() {
        // V7 §5.5：1~3 人围图钉上半圈（半径 17dp），不压下面的地名。
        val left = wxMapAvatarRingCenterDp(0)
        val top = wxMapAvatarRingCenterDp(1)
        val right = wxMapAvatarRingCenterDp(2)
        assertEquals(0f, top.x, 1e-3f)
        assertEquals(-WX_MAP_AVATAR_RING_RADIUS_DP, top.y, 1e-3f)
        assertTrue(left.x < 0f && left.y < 0f)
        assertTrue(right.x > 0f && right.y < 0f)
        for (c in listOf(left, top, right)) {
            assertEquals(WX_MAP_AVATAR_RING_RADIUS_DP, kotlin.math.hypot(c.x, c.y), 1e-2f)
        }
        // 三槽互不重合。
        assertEquals(3, setOf(left, top, right).size)
    }

    @Test
    fun `four or more people fold into a more bubble on the fourth slot`() {
        val more = wxMapAvatarRingCenterDp(3)
        // 「+N」气泡在右下半圈（与上半圈的三个头像错开）。
        assertTrue(more.y > 0f)
        assertEquals(4, wxMapAvatarSlotCount(5))
        assertEquals(3, wxMapAvatarSlotCount(3))
        assertEquals(2, wxMapAvatarMoreCount(5))
        assertEquals(0, wxMapAvatarMoreCount(3))
    }

    @Test
    fun `avatar ring expands with zoom instead of a permanent more bubble`() {
        // 十期：默认比例 3 槽；放大后槽位变多、环跟着放大，「+N」只在人真的超了才出现。
        assertEquals(3, wxMapAvatarRingMax(1.3f))
        assertEquals(5, wxMapAvatarRingMax(1.5f))
        assertEquals(7, wxMapAvatarRingMax(2.2f))
        assertEquals(7, wxMapAvatarRingMax(3.0f))
        assertEquals(WX_MAP_AVATAR_RING_RADIUS_DP, wxMapAvatarRingRadiusDp(1.3f), 1e-3f)
        assertEquals(30f, wxMapAvatarRingRadiusDp(1.6f), 1e-3f)
        assertEquals(38f, wxMapAvatarRingRadiusDp(2.5f), 1e-3f)
        // 5 槽 / 7 槽都在上半圈铺开（y ≤ 0），互不重合，且比默认环大。
        for (scale in listOf(1.6f, 2.5f)) {
            val slots = wxMapAvatarRingMax(scale)
            val centers = (0 until slots).map { wxMapAvatarRingCenterDp(it, scale) }
            assertEquals(slots, centers.toSet().size)
            assertTrue(centers.all { it.y <= 0.01f })
            for (c in centers) {
                assertEquals(wxMapAvatarRingRadiusDp(scale), kotlin.math.hypot(c.x, c.y), 1e-2f)
            }
        }
        // 槽位不够才有「+N」：9 人 / 7 槽 → +2；9 人 / 3 槽 → +6；槽位 + 1 个「+N」位。
        assertEquals(2, wxMapAvatarMoreCount(9, 2.5f))
        assertEquals(6, wxMapAvatarMoreCount(9, 1.3f))
        assertEquals(8, wxMapAvatarSlotCount(9, 2.5f))
    }

    @Test
    fun `lod thresholds hide labels and avatars at small scales`() {
        assertEquals(0, wxMapLodLevel(0.6f))
        assertEquals(0, wxMapLodLevel(0.74f))
        assertEquals(1, wxMapLodLevel(0.75f))
        assertEquals(1, wxMapLodLevel(0.99f))
        assertEquals(2, wxMapLodLevel(1.0f))
        assertFalse(wxMapLodShowsLabel(0, "park", "L"))
        // 中档只留 L 级与公园/车站/商场。
        assertTrue(wxMapLodShowsLabel(1, "park", ""))
        assertTrue(wxMapLodShowsLabel(1, "hospital", "L"))
        assertFalse(wxMapLodShowsLabel(1, "cafe", ""))
        assertTrue(wxMapLodShowsLabel(2, "cafe", ""))
    }

    @Test
    fun `edge arrows only appear for off-screen fog regions`() {
        val safe = WxMapLabelRect(40f, 60f, 960f, 1600f)
        val arrows = wxMapEdgeArrows(
            fogs = listOf("里面" to Offset(500f, 800f), "右边" to Offset(1400f, 800f)),
            width = 1000f,
            height = 1700f,
            safe = safe,
            minSpacingPx = 100f,
        )
        assertEquals(1, arrows.size)
        assertEquals("右边", arrows.single().region)
        // 落在安全区右边框上，方向朝外。
        assertEquals(960f, arrows.single().x, 1e-3f)
        assertTrue(arrows.single().dirX > 0.9f)
    }

    @Test
    fun `same-side edge arrows are spread apart without overlap`() {
        val safe = WxMapLabelRect(40f, 60f, 960f, 1600f)
        val arrows = wxMapEdgeArrows(
            fogs = listOf("甲" to Offset(1200f, 700f), "乙" to Offset(1200f, 720f), "丙" to Offset(1200f, 740f)),
            width = 1000f,
            height = 1700f,
            safe = safe,
            minSpacingPx = 100f,
        )
        assertEquals(3, arrows.size)
        val ys = arrows.map { it.y }.sorted()
        assertTrue(ys[1] - ys[0] >= 100f - 1e-3f)
        assertTrue(ys[2] - ys[1] >= 100f - 1e-3f)
    }

    @Test
    fun `safe area reserves the top filter bar and the bottom legend`() {
        val obstacles = wxMapSafeAreaObstacles(1080f, 2000f, 2f)
        assertEquals(2, obstacles.size)
        assertEquals(WX_MAP_TOP_BAR_DP, obstacles[0].bottom, 1e-3f)
        assertEquals(1000f - WX_MAP_BOTTOM_SAFE_DP, obstacles[1].top, 1e-3f)
    }

    @Test
    fun `distance between me and a place uses scale and walking minutes`() {
        val layout = layoutOf(WxPlacedPin("家", 0.2f, 0.5f, ""), WxPlacedPin("医院", 0.7f, 0.5f, ""))
        val info = wxMapDistanceBetween(layout, "家", "医院", "district")!!
        assertEquals(1250f, info.meters, 1e-2f)
        assertEquals(17, info.minutes)
        assertNull(wxMapDistanceBetween(layout, "家", "家", "district"))
        assertNull(wxMapDistanceBetween(layout, "", "医院", "district"))
        assertNull(wxMapDistanceBetween(layout, "家", "不存在", "district"))
    }

    @Test
    fun `scale bar picks a tick between 60 and 120 dp`() {
        val bar = wxMapScaleBar(2500f, 1080f, 1f, 2.75f, ancient = false)
        assertEquals(500, bar.meters)
        assertTrue(bar.lengthDp in 60f..120f)
        val ancient = wxMapScaleBar(2500f, 1080f, 1f, 2.75f, ancient = true)
        assertEquals(500, ancient.meters)
        assertTrue(ancient.lengthDp in 60f..120f)
    }

    @Test
    fun `overlapping targets pick the one drawn on top`() {
        val view = WxMapViewState()
        val place = WxMapHitTarget("place:p1", contentX = 200f, contentY = 300f, radiusPx = 26f)
        val person = WxMapHitTarget("person:nearby:a", contentX = 210f, contentY = 300f, radiusPx = 18f)
        // 2026-12-27：命中改按绘制顺序 z 序判定——targets 末尾 = 画在最上层。
        // 点 (202,300) 同时在圆章和头像里：头像画在圆章上层（视觉上这个像素是头像的）→ 人物。
        assertEquals("person:nearby:a", wxMapPickTarget(202f, 300f, 1000f, 1000f, view, listOf(place, person))?.key)
        // 点 (185,300) 只落在圆章里 → 建筑。
        assertEquals("place:p1", wxMapPickTarget(185f, 300f, 1000f, 1000f, view, listOf(place, person))?.key)
    }

    @Test
    fun `avatar edge still picks the person instead of the place pin below it`() {
        val view = WxMapViewState() // scale 1 → 内容坐标即视口坐标
        // 真实几何：头像中心在图钉上方 22dp（WX_MAP_AVATAR_RING_RADIUS_DP），头像画出来半径 12dp。
        val place = WxMapHitTarget("place:p1", contentX = 200f, contentY = 300f, radiusPx = 36f)
        val person = WxMapHitTarget("person:nearby:a", contentX = 200f, contentY = 278f, radiusPx = 18f)
        // 点头像下沿（离头像中心 10dp，仍画在图里）：头像画在图钉上层 → 必须是人物。
        assertEquals(
            "person:nearby:a",
            wxMapPickTarget(200f, 288f, 1000f, 1000f, view, listOf(place, person))?.key,
        )
        // 点头像画出来的边缘（离头像中心 16dp，还在 r18 里）：图案上仍属于头像 → 人物。
        assertEquals(
            "person:nearby:a",
            wxMapPickTarget(200f, 294f, 1000f, 1000f, view, listOf(place, person))?.key,
        )
        // 再往下（离头像中心 20dp，已在头像图外）：回落到图钉。
        assertEquals(
            "place:p1",
            wxMapPickTarget(200f, 298f, 1000f, 1000f, view, listOf(place, person))?.key,
        )
    }

    @Test
    fun `reply bubble is a rectangle and never steals the avatar ring`() {
        val view = WxMapViewState()
        // 图钉 (200,300)；头像环顶部的头像中心 (200,278)；气泡框圆心在图钉上方 50dp、宽 80 半宽 40、
        // 高 26 + 2dp 余量（半高 15）。
        val person = WxMapHitTarget("person:nearby:a", contentX = 200f, contentY = 278f, radiusPx = 18f)
        val reply = WxMapHitTarget(
            "reply:nearby:a", contentX = 200f, contentY = 250f, radiusPx = 0f,
            halfWidthPx = 42f, halfHeightPx = 15f,
        )
        val place = WxMapHitTarget("place:p1", contentX = 200f, contentY = 300f, radiusPx = 30f)
        // 插入顺序 = 绘制顺序：气泡画在头像下面，所以排在头像前面（z 序判定）。
        val targets = listOf(place, reply, person)
        // 气泡框内（中心、框内离头像更远的点）→ 进对话。
        assertEquals("reply:nearby:a", wxMapPickTarget(200f, 250f, 1000f, 1000f, view, targets)?.key)
        assertEquals("reply:nearby:a", wxMapPickTarget(200f, 258f, 1000f, 1000f, view, targets)?.key)
        // 气泡下沿和头像图形重叠的那一小片：头像画在上层，视觉上这个像素是头像的 → 人物。
        assertEquals("person:nearby:a", wxMapPickTarget(200f, 262f, 1000f, 1000f, view, targets)?.key)
        // 气泡框外（框下缘 3dp，仍靠近头像）→ 不再是 reply；这里落在头像 / 图钉里，必须是人物。
        assertEquals("person:nearby:a", wxMapPickTarget(200f, 270f, 1000f, 1000f, view, targets)?.key)
        // 头像上沿（离头像中心 10dp）也不许被气泡抢走。
        assertEquals("person:nearby:a", wxMapPickTarget(200f, 268f, 1000f, 1000f, view, targets)?.key)
    }

    @Test
    fun `me drawn above the pin wins where they overlap`() {
        val view = WxMapViewState()
        val place = WxMapHitTarget("place:家", contentX = 200f, contentY = 300f, radiusPx = 26f)
        val me = WxMapHitTarget("me:me", contentX = 206f, contentY = 300f, radiusPx = 26f)
        // 点 (203,300)：两颗圆里都有，「我」画在图钉上层（列表末尾）→ 判「我」，否则点头像会落到地点卡。
        assertEquals("me:me", wxMapPickTarget(203f, 300f, 1000f, 1000f, view, listOf(place, me))?.key)
    }

    @Test
    fun `fog pill rect only yields to a place icon the finger actually touches`() {
        val view = WxMapViewState()
        // 雾团 = 画出来的药丸矩形（2026-12-27 命中重做）：中心 (200,400)、半宽 60、半高 13。
        val fog = WxMapHitTarget(
            "fog:南郊", contentX = 200f, contentY = 400f,
            halfWidthPx = 60f, halfHeightPx = 13f,
        )
        val place = WxMapHitTarget("place:p1", contentX = 200f, contentY = 340f, radiusPx = 12f)
        // 指点在圆章边缘 4dp 外、探针 8dp 碰到圆章 → 地点（雾团上缘 387，差 31dp 够不着）。
        assertEquals(
            "place:p1",
            wxMapPickTarget(200f, 356f, 1000f, 1000f, view, listOf(fog, place), probePx = 8f)?.key,
        )
        // 指点在药丸上缘 3dp 外、探针碰到药丸 → 雾团（地点圆章在 44dp 外）。
        assertEquals(
            "fog:南郊",
            wxMapPickTarget(200f, 384f, 1000f, 1000f, view, listOf(fog, place), probePx = 8f)?.key,
        )
        // 两边都够不着 → 空白。
        assertNull(wxMapPickTarget(200f, 370f, 1000f, 1000f, view, listOf(fog, place), probePx = 8f))
    }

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
    fun `hit radius stays constant in screen pixels at any zoom`() {
        // V7 §5.3：图钉反向缩放后视觉大小恒定，命中半径也不再随缩放变。
        val place = WxMapHitTarget("place:p1", contentX = 100f, contentY = 100f, radiusPx = 26f)
        // 缩小 0.6：内容点 (100,100) 在屏幕 (60,60)。屏幕距 25px < 26px → 命中。
        val shrink = WxMapViewState(scale = 0.6f)
        assertEquals("place:p1", wxMapPickTarget(85f, 60f, 1000f, 1000f, shrink, listOf(place))?.key)
        assertNull(wxMapPickTarget(20f, 60f, 1000f, 1000f, shrink, listOf(place)))
        // 放大 2.0：内容点 (100,100) 在屏幕 (200,200)。屏幕距 20px → 命中；40px → 不命中
        // （旧口径 reach×max(1,s) 会把 40px 也判成命中）。
        val zoom = WxMapViewState(scale = 2f)
        assertEquals("place:p1", wxMapPickTarget(220f, 200f, 1000f, 1000f, zoom, listOf(place))?.key)
        assertNull(wxMapPickTarget(240f, 200f, 1000f, 1000f, zoom, listOf(place)))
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
        // 顶部筛选条 inset（V7 §5.6）：中心至少让到「inset + 半个药丸」之下。
        assertEquals(120f, wxMapFogPillCenterPx(60f, 1000f, 40f, topInsetPx = 100f), 1e-4f)
        // 无 inset 时维持原样。
        assertEquals(60f, wxMapFogPillCenterPx(60f, 1000f, 40f), 1e-4f)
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
        // 两个图钉靠得够近（0.2 / 0.25 × 400px = 20px），新字号下两个名字仍会压在一起。
        val pins = listOf(
            WxPlacedPin("p1", 0.2f, 0.5f, ""),
            WxPlacedPin("p2", 0.25f, 0.5f, ""),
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
            WxPlacedPin("林芝夏家", 0.20f, 0.30f, ""),
            WxPlacedPin("江棠家", 0.30f, 0.32f, ""),
            WxPlacedPin("公共楼道", 0.25f, 0.42f, ""),
            WxPlacedPin("星河街角公园", 0.50f, 0.30f, ""),
            WxPlacedPin("星河便利店", 0.65f, 0.35f, ""),
        )
        val labels = mapOf(
            "林芝夏家" to "林芝夏家", "江棠家" to "江棠家", "公共楼道" to "公共楼道",
            "星河街角公园" to "星河街角公园", "星河便利店" to "星河便利店",
        )
        val offsets = wxMapPlaceLabelOffsets(pins, { labels.getValue(it) }, 1080f, 2140f, pxPerDp = 2.75f)
        val rects = pins.map { labelRect(it, offsets.getValue(it.placeName), labels.getValue(it.placeName), 1080f / 2.75f, 2140f / 2.75f) }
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
        val pins = listOf(WxPlacedPin("江棠家", 0.5f, 0.5f, ""))
        val labels = mapOf("江棠家" to "江棠家")
        val placeOffsets = mapOf("江棠家" to WX_MAP_LABEL_DEFAULT_CENTER)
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

    @Test
    fun `footprint rects of other places block labels but own footprint does not`() {
        // V8 §3.3：地块变大后，别家的占地是地名障碍、自家的不是——
        // 否则自己的名字被自己的地块推得到处飞。
        val pins = listOf(
            WxPlacedPin("甲", 0.5f, 0.5f, ""),
            WxPlacedPin("乙", 0.5f, 0.2f, ""),
        )
        val labels = mapOf("甲" to "甲", "乙" to "乙")
        fun parcelFor(name: String, owner: String) =
            if (name == owner) WxMapLabelRect(195f, 413f, 205f, 431f) else null
        // 障碍矩形正好罩住「甲」默认位（图钉正下方）的标签：占地属于「乙」时「甲」要让位。
        val blocked = wxMapPlaceLabelOffsets(
            pins, { labels.getValue(it) }, 400f, 800f, pxPerDp = 1f,
            parcelOf = { name -> parcelFor(name, "乙") },
        )
        assertTrue(blocked.getValue("甲") != WX_MAP_LABEL_DEFAULT_CENTER)
        // 同样的矩形属于「甲」自己：默认位不动。
        val own = wxMapPlaceLabelOffsets(
            pins, { labels.getValue(it) }, 400f, 800f, pxPerDp = 1f,
            parcelOf = { name -> parcelFor(name, "甲") },
        )
        assertEquals(WX_MAP_LABEL_DEFAULT_CENTER, own.getValue("甲"))
    }

    // ----------------------------------------------------------------------
    // 「我」的位置
    // ----------------------------------------------------------------------

    private fun layoutOf(vararg pins: WxPlacedPin): WxMapLayout = WxMapLayout(
        places = pins.toList(),
        city = null,
        river = null,
        districts = emptyList(),
        fogAnchors = emptyList(),
        corrected = false,
        wholeFallback = false,
    )

    @Test
    fun `me place follows myPlace then homes then a home-like place`() {
        // 远方地点不进主图：layout 里只有两个本地地点。
        val layout = layoutOf(
            WxPlacedPin("小窝", 0.1f, 0.1f, ""),
            WxPlacedPin("公司", 0.5f, 0.5f, ""),
        )
        val map = WxMapData(
            places = listOf(
                WxPlace(name = "小窝", type = "house"),
                WxPlace(name = "公司", type = "work"),
                WxPlace(name = "远方酒店", type = "other", region = "樱岛"),
            ),
            myPlace = "公司",
            myHomes = listOf("小窝"),
        )
        assertEquals("公司", wxMapMePlaceName(map, layout))
        // myPlace 指向远方 / 改名后不存在 → 回落到第一个住处。
        assertEquals("小窝", wxMapMePlaceName(map.copy(myPlace = "远方酒店"), layout))
        // 两者都没有 → 第一处住宅类地点（house）。
        assertEquals("小窝", wxMapMePlaceName(map.copy(myPlace = "", myHomes = emptyList()), layout))
        // 连住宅都没有 → 空串（不画「我」）。
        val noHomeLayout = layoutOf(WxPlacedPin("公司", 0.5f, 0.5f, ""))
        val noHomeMap = WxMapData(places = listOf(WxPlace(name = "公司", type = "work")))
        assertEquals("", wxMapMePlaceName(noHomeMap, noHomeLayout))
    }

    // ----------------------------------------------------------------------
    // 人形解析
    // ----------------------------------------------------------------------

    @Rule
    @JvmField
    val tmp = TemporaryFolder()

    private fun place(id: String, name: String = id) = WxPlace(id = id, name = name, x = 0.5f, y = 0.5f)

    @Test
    fun `resolve people reads placeName first then placeRegion`() {
        val root = tmp.newFolder()
        val mapData = WxMapData(id = "m", places = listOf(WxPlace(id = "p1", name = "家", x = 0.5f, y = 0.5f)))
        val data = WechatData(
            map = mapData,
            nowMillis = 1_000L,
            contacts = listOf(
                WxContact(id = "c1", nickname = "林夏", placeName = "家"),
                WxContact(id = "c2", nickname = "陈默", placeName = null, placeRegion = "青云宗"),
                // 都没有 → 不上图。
                WxContact(id = "c3", nickname = "路人"),
            ),
            nearbyPeople = listOf(
                WxNearbyPerson(id = "n1", name = "苏清", placeName = "家", mood = WxMoodState(mood = "愉悦"), statusText = "巡视宗门"),
                WxNearbyPerson(id = "n2", name = "阿远", region = "樱岛"),
                WxNearbyPerson(id = "n3", name = "漂着"),
            ),
        )
        val people = wxMapResolvePeople(data, root)
        assertEquals(4, people.size)
        // 联系人：placeName 非空用 placeName，否则 placeRegion；永远是好友（实线）。
        assertEquals("contact:c1", people[0].key)
        assertEquals("家", people[0].placeName)
        assertTrue(people[0].friend)
        assertEquals("青云宗", people[1].region)
        assertEquals("", people[1].placeName)
        // 附近的人：未互动虚线，心情与近况直读。
        assertEquals("家", people[2].placeName)
        assertFalse(people[2].friend)
        assertEquals("愉悦", people[2].mood)
        assertEquals("巡视宗门", people[2].statusText)
        assertEquals("樱岛", people[3].region)
    }

    @Test
    fun `promoted nearby people are drawn once through their contact`() {
        val root = tmp.newFolder()
        val data = WechatData(
            map = WxMapData(id = "m", places = listOf(WxPlace(id = "p1", name = "家", x = 0.5f, y = 0.5f))),
            contacts = listOf(WxContact(id = "陈默", nickname = "陈默", placeName = "家")),
            nearbyPeople = listOf(
                WxNearbyPerson(id = "n1", name = "陈默", placeName = "家", promotedContactId = "陈默", mood = WxMoodState(mood = "低落")),
                WxNearbyPerson(id = "n2", name = "周野", placeName = "家"),
            ),
            nowMillis = 1_000L,
        )
        val people = wxMapResolvePeople(data, root)
        assertEquals(listOf("contact:陈默", "nearby:n2"), people.map { it.key })
        // 转正联系人的心情与心情动画 key 跟关联的附近档案对齐。
        assertEquals("低落", people[0].mood)
        assertEquals("nearby:n1", people[0].moodAnimKey)
    }

    @Test
    fun `archive person id resolves for promoted and stranger but not plain contacts`() {
        // 2026-12-28：点头像有档案直接开档案面板。联系人经关联的附近档案找回 id；
        // 普通联系人没有档案 → null（仍开地图小卡）；陌生人就是自己的档案 id。
        val root = tmp.newFolder()
        val data = WechatData(
            map = WxMapData(id = "m", places = listOf(WxPlace(id = "p1", name = "家", x = 0.5f, y = 0.5f))),
            nowMillis = 1_000L,
            contacts = listOf(
                WxContact(id = "c1", nickname = "林夏", placeName = "家"),
                WxContact(id = "c2", nickname = "陈默", placeName = "家"),
            ),
            nearbyPeople = listOf(
                WxNearbyPerson(id = "n1", name = "林夏", placeName = "家", promotedContactId = "c1"),
                WxNearbyPerson(id = "n2", name = "阿远", placeName = "家"),
            ),
        )
        val people = wxMapResolvePeople(data, root).associateBy { it.key }
        assertEquals("n1", people["contact:c1"]!!.archivePersonId)
        assertNull(people["contact:c2"]!!.archivePersonId)
        assertEquals("n2", people["nearby:n2"]!!.archivePersonId)
        // 已转正者仍只画联系人那一条（nearbyId 语义不动）。
        assertFalse(people.containsKey("nearby:n1"))
        assertNull(people["contact:c1"]!!.nearbyId)
    }

    @Test
    fun `people group by place and by region`() {
        val root = tmp.newFolder()
        val data = WechatData(
            map = WxMapData(id = "m", places = listOf(WxPlace(id = "p1", name = "家", x = 0.5f, y = 0.5f))),
            nowMillis = 1_000L,
            nearbyPeople = listOf(
                WxNearbyPerson(id = "n1", name = "a", placeName = "家"),
                WxNearbyPerson(id = "n2", name = "b", placeName = "家"),
                WxNearbyPerson(id = "n3", name = "c", region = "雾都"),
            ),
        )
        val people = wxMapResolvePeople(data, root)
        assertEquals(2, wxMapPeopleAtPlace(people, "家").size)
        assertEquals(1, wxMapPeopleInRegion(people, "雾都").size)
        assertTrue(wxMapPeopleAtPlace(people, "不存在").isEmpty())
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
    fun `label tint lightens category colours on dark paper and stays on light paper`() {
        // V8 §3.2：类别色按白底调的，暗纸面向白提亮 45%；浅纸面原样返回。
        val tint = androidx.compose.ui.graphics.Color(0xFF3F7DD5)
        val lightened = wxMapLabelTint(tint, androidx.compose.ui.graphics.Color(0xFF1D1B18))
        assertTrue(lightened.red > tint.red)
        assertTrue(lightened.green > tint.green)
        assertTrue(lightened.blue > tint.blue)
        assertEquals(tint, wxMapLabelTint(tint, androidx.compose.ui.graphics.Color(0xFFF8F4EC)))
    }

    @Test
    fun `base palette follows wechat mode for every theme`() {
        // V8 §3.1：主题只管色相，明暗一律跟微信当前模式（modern_dark 不再强制黑底、
        // fantasy_parchment 不再强制浅色）；modern_dark 与 modern_warm 是两套不同的色相。
        val themes = WxMapTheme.ALL
        for (theme in themes) {
            assertTrue("$theme light", wxMapBaseColors(theme, false).paper.luminance() > 0.5f)
            assertTrue("$theme dark", wxMapBaseColors(theme, true).paper.luminance() < 0.2f)
        }
        assertTrue(
            wxMapBaseColors(WxMapTheme.MODERN_DARK, false) != wxMapBaseColors(WxMapTheme.MODERN_WARM, false),
        )
    }

    @Test
    fun `reply tail protrudes outside the bubble toward the avatar`() {
        // 气泡 120×26，头像在正下方 (60, 41)：尾巴必须凸出气泡下沿、又不越过头像圆心。
        val tail = wxMapReplyTailGeometry(
            width = 120f, height = 26f, targetX = 60f, targetY = 41f,
            inset = 1f, reach = 10f, baseHalf = 5f, baseInset = 1.8f,
        )!!
        assertTrue("tip ${tail.tip}", tail.tip.y > 26f)
        assertTrue("tip ${tail.tip}", tail.tip.y <= 41f)
        assertEquals(60f, tail.tip.x, 1e-3f)
        // 根部贴在下沿（26 - inset 1 ≈ 25，再向气泡内缩 1.8）。
        assertTrue(tail.baseA.y in 22f..25f)
        // 头像在右下方：尾巴朝右下斜，尖端 x 偏右。
        val diag = wxMapReplyTailGeometry(
            width = 120f, height = 26f, targetX = 100f, targetY = 38f,
            inset = 1f, reach = 10f, baseHalf = 5f, baseInset = 1.8f,
        )!!
        assertTrue(diag.tip.x > 60f && diag.tip.y > 26f)
    }

    @Test
    fun `river polyline is clipped to the land polygon`() {
        // 正方形陆地 (0,0)-(10,10)：横穿它的一条河 → 只保留陆地内的那一段。
        val land = listOf(WxPoint(0f, 0f), WxPoint(10f, 0f), WxPoint(10f, 10f), WxPoint(0f, 10f))
        val straight = listOf(WxPoint(-5f, 5f), WxPoint(5f, 5f), WxPoint(15f, 5f))
        val runs = wxMapClipPolylineToPolygon(straight, land)
        assertEquals(1, runs.size)
        assertEquals(0f, runs[0].first().x, 1e-3f)
        assertEquals(10f, runs[0].last().x, 1e-3f)
        // 全在陆地外 → 什么都不画。
        assertTrue(wxMapClipPolylineToPolygon(listOf(WxPoint(-9f, 5f), WxPoint(-1f, 5f)), land).isEmpty())
        // 穿进穿出两次（V 形跨出再回来）：分成两段。
        val vShape = listOf(WxPoint(1f, 5f), WxPoint(12f, 5f), WxPoint(12f, 7f), WxPoint(1f, 7f))
        val two = wxMapClipPolylineToPolygon(vShape, land)
        assertTrue("runs ${two.size}", two.size == 2)
    }

    @Test
    fun `every theme gets its own light and dark city palette`() {
        // 2026-12-26：5 主题 × 明暗 = 10 套，两两不同（此前古代/修仙/西幻回落暖调、暗色共用一套）。
        val themes = WxMapTheme.ALL.toList()
        val lights = themes.map { wxMapCityColors(it, false) }
        val darks = themes.map { wxMapCityColors(it, true) }
        assertEquals(themes.size, lights.toSet().size)
        assertEquals(themes.size, darks.toSet().size)
        for (i in themes.indices) {
            assertTrue("${themes[i]} dark == light", lights[i] != darks[i])
            assertTrue("${themes[i]} light paper", lights[i].vignette.luminance() > 0.5f)
            assertTrue("${themes[i]} dark paper", darks[i].vignette.luminance() < 0.25f)
        }
        // 五套底图色板同样两两不同。
        assertEquals(themes.size, themes.map { wxMapBaseColors(it, false) }.toSet().size)
        assertEquals(themes.size, themes.map { wxMapBaseColors(it, true) }.toSet().size)
    }

    @Test
    fun `ancient family themes use pitched roofs and xianxia uses trails`() {
        assertEquals(WxMapRoofStyle.MODERN, wxMapRoofStyle(WxMapTheme.MODERN_WARM))
        assertEquals(WxMapRoofStyle.MODERN, wxMapRoofStyle(WxMapTheme.MODERN_DARK))
        assertEquals(WxMapRoofStyle.PITCHED_INK, wxMapRoofStyle(WxMapTheme.ANCIENT_INK))
        assertEquals(WxMapRoofStyle.PITCHED_INK, wxMapRoofStyle(WxMapTheme.XIANXIA_SCROLL))
        assertEquals(WxMapRoofStyle.PITCHED_WARM, wxMapRoofStyle(WxMapTheme.FANTASY_PARCHMENT))
        assertEquals(WxMapRoadMode.TRAILS, wxMapRoadMode(WxMapTheme.XIANXIA_SCROLL))
        assertEquals(WxMapRoadMode.URBAN, wxMapRoadMode(WxMapTheme.ANCIENT_INK))
        assertEquals(WxMapRoadMode.URBAN, wxMapRoadMode(WxMapTheme.FANTASY_PARCHMENT))
        assertEquals(WxMapRoadMode.URBAN, wxMapRoadMode("未知主题"))
    }

    @Test
    fun `pin and mood colors map by type and mood`() {
        val c = fakeMapColors()
        assertEquals(c.pinHome, wxMapPinColor("house", c))
        assertEquals(c.pinHome, wxMapPinColor("cave", c))
        assertEquals(c.pinCafe, wxMapPinColor("cafe", c))
        assertEquals(c.pinCafe, wxMapPinColor("inn", c))
        assertEquals(c.pinShop, wxMapPinColor("shop", c))
        assertEquals(c.pinLife, wxMapPinColor("sect", c))
        assertEquals(c.pinOther, wxMapPinColor("", c))
        assertEquals(c.moodJoy, wxMapMoodColor("愉悦", c))
        assertEquals(c.moodGuard, wxMapMoodColor("戒备", c))
        assertEquals(c.moodCalm, wxMapMoodColor(null, c))
        assertEquals(c.moodCalm, wxMapMoodColor("未知", c))
    }

    // ----------------------------------------------------------------------
    // 九期：楼体任何缩放都画（远景只省窗格细节），不再有 1.5× 阈值；路宽是世界像素，不再是 dp 档。
    // ----------------------------------------------------------------------

    // ----------------------------------------------------------------------
    // V8 §4B：世界外扩 / 阻尼边界 / 郊区
    // ----------------------------------------------------------------------

    @Test
    fun `pan bounds let the viewport roam the whole world`() {
        val b = wxMapPanBounds(360f, 780f, 1.8f)
        assertEquals(360f - 1.7f * 360f * 1.8f, b.minX, 1e-2f)
        assertEquals(0.35f * 360f * 1.8f, b.maxX, 1e-2f)
        // 世界比视口还小（缩很小）：取居中值。
        val small = wxMapPanBounds(360f, 780f, 0.5f)
        assertEquals(small.minX, small.maxX, 1e-3f)
        assertEquals(small.minY, small.maxY, 1e-3f)
    }

    @Test
    fun `drag past the edge is damped and capped`() {
        // 越界 90px → 只越 30px（1/3 阻尼）；越界 900px → 300px 被 maxOver=100 封顶。
        assertEquals(-30f, wxMapResist(-90f, 0f, 0f, 1000f))
        assertEquals(-100f, wxMapResist(-900f, 0f, 0f, 100f))
        assertEquals(30f, wxMapResist(90f, 0f, 0f, 1000f))
        // 界内原样返回。
        assertEquals(5f, wxMapResist(5f, 0f, 100f, 1000f))
    }

    @Test
    fun `clamp returns an overshot view to the bounds`() {
        val b = wxMapPanBounds(360f, 780f, 1.8f)
        val view = wxMapClampToPanBounds(
            WxMapViewState(scale = 1.8f, offsetX = b.maxX + 50f, offsetY = b.minY - 50f),
            360f,
            780f,
        )
        assertEquals(b.maxX, view.offsetX, 1e-3f)
        assertEquals(b.minY, view.offsetY, 1e-3f)
        assertEquals(1.8f, view.scale, 1e-6f)
    }

    @Test
    fun `centered on a place never shows outside the world`() {
        val w = 360f
        val h = 780f
        for (scale in floatArrayOf(0.6f, 1.0f, 1.8f, 3.0f)) {
            for (nx in floatArrayOf(0f, 0.02f, 0.5f, 0.98f, 1f)) {
                for (ny in floatArrayOf(0f, 0.5f, 1f)) {
                    val v = wxMapViewCenteredOn(nx, ny, w, h, scale)
                    val b = wxMapPanBounds(w, h, v.scale)
                    assertTrue("x out at nx=$nx scale=$scale", v.offsetX >= b.minX - 1e-3f && v.offsetX <= b.maxX + 1e-3f)
                    assertTrue("y out at ny=$ny scale=$scale", v.offsetY >= b.minY - 1e-3f && v.offsetY <= b.maxY + 1e-3f)
                }
            }
        }
    }

    @Test
    fun `apply gesture with a viewport damps the overshoot`() {
        val w = 360f
        val h = 780f
        val start = wxMapViewCenteredOn(0.5f, 0.5f, w, h, 1.8f)
        // 向右拖 2000px：传视口后越界按 1/3 阻尼并封顶 maxOver。
        val damped = wxMapApplyGesture(start, w / 2f, h / 2f, 1f, 2000f, 0f, width = w, height = h, maxOver = 160f)
        val b = wxMapPanBounds(w, h, 1.8f)
        assertEquals(b.maxX + 160f, damped.offsetX, 1e-2f)
        // 不传视口：老行为不变（越界不阻尼）。
        val free = wxMapApplyGesture(start, w / 2f, h / 2f, 1f, 2000f, 0f)
        assertEquals(start.offsetX + 2000f, free.offsetX, 1e-2f)
    }

    @Test
    fun `outskirts cells are deterministic, outside the content area and sparser far away`() {
        val a = wxMapOutskirtsCells()
        val b = wxMapOutskirtsCells()
        assertEquals(a, b)
        assertTrue(a.isNotEmpty())
        for (cell in a) {
            val inside = cell.cx > 0f && cell.cx < 1f && cell.cy > 0f && cell.cy < 1f
            assertFalse("cell (${cell.cx}, ${cell.cy}) inside content area", inside)
            assertTrue(cell.r >= 0.012f && cell.r <= 0.03f)
            assertTrue(cell.t >= 0f && cell.t <= 1f)
        }
        // 内半带（t < 0.5）的非空格子比外半带多（越靠外越空）。
        val inner = a.count { it.t < 0.5f }
        val outer = a.count { it.t >= 0.5f }
        assertTrue("inner $inner outer $outer", inner > outer)
    }

    @Test
    fun `place hit is the drawn pin and its name label, not a 30dp halo`() {
        // 2026-12-27 命中重做：图钉命中 = 圆章圆（r12）+ 名字条矩形（圆章下方 23dp、半宽 20、半高 8），
        // 旧口径「30~41dp 隐形触达圈点空白也触发」被用户否决。
        val view = WxMapViewState() // scale 1 → 内容坐标即视口坐标
        val place = WxMapHitTarget(
            "place:p1", contentX = 200f, contentY = 300f, radiusPx = 12f,
            halfWidthPx = 20f, halfHeightPx = 8f, rectOffsetX = 0f, rectOffsetY = 23f,
        )
        // 圆章里 / 名字条里 → 命中。
        assertEquals("place:p1", wxMapPickTarget(206f, 300f, 1000f, 1000f, view, listOf(place))?.key)
        assertEquals("place:p1", wxMapPickTarget(206f, 323f, 1000f, 1000f, view, listOf(place))?.key)
        // 旧触达圈内的空白 → 不再命中（圆章上 20dp / 右 25dp / 名字条右侧外）。
        assertNull(wxMapPickTarget(200f, 280f, 1000f, 1000f, view, listOf(place)))
        assertNull(wxMapPickTarget(225f, 300f, 1000f, 1000f, view, listOf(place)))
        assertNull(wxMapPickTarget(230f, 323f, 1000f, 1000f, view, listOf(place)))
    }

    @Test
    fun `tap inside an avatar wins and the probe only catches the edge`() {
        // 放大后头像环相邻槽位中心只有 13~15dp < 头像直径 24dp（画面上叠罗汉）。
        // 触点落在画出来的头像圆里 → 判这个头像；只有探针 8dp 碰到边缘才算「够得着」。
        val view = WxMapViewState()
        val a = WxMapHitTarget("person:nearby:a", contentX = 200f, contentY = 278f, radiusPx = 12f)
        val b = WxMapHitTarget("person:nearby:b", contentX = 212f, contentY = 278f, radiusPx = 12f)
        // 点在 a 的左侧边缘：触点在 a 圆里。
        assertEquals(
            "person:nearby:a",
            wxMapPickTarget(198f, 278f, 1000f, 1000f, view, listOf(a, b), probePx = 8f)?.key,
        )
        // 点在 b 的右侧边缘：触点在 b 圆里。
        assertEquals(
            "person:nearby:b",
            wxMapPickTarget(214f, 278f, 1000f, 1000f, view, listOf(a, b), probePx = 8f)?.key,
        )
        // 手指碰到头像边缘（中心外 19dp < 12+8，没落进圆里）算命中；离开 21dp 就不算。
        assertEquals(
            "person:nearby:a",
            wxMapPickTarget(200f, 297f, 1000f, 1000f, view, listOf(a), probePx = 8f)?.key,
        )
        assertNull(wxMapPickTarget(200f, 299f, 1000f, 1000f, view, listOf(a), probePx = 8f))
    }

    @Test
    fun `overlapping ring avatars resolve to the one drawn on top`() {
        // 回归（2026-12-27 用户实测）：7 槽头像环相邻槽中心只隔 ~13dp（38dp 半径、20° 步进），
        // 头像直径 24dp，画在上层的头像被下层邻居压住近一半。星河雅苑公寓点头像环最上面的
        // 男性头像（槽 4，画在最上）却打开了左下女性（槽 3）的卡——旧口径按探针覆盖面积判，
        // 点在男性头像左侧时离女性圆心更近，面积反而更大。现在按绘制顺序 z 序判：谁在上面判谁。
        val view = WxMapViewState()
        val lower = WxMapHitTarget("person:nearby:lower", contentX = 187f, contentY = 264.3f, radiusPx = 12f)
        val upper = WxMapHitTarget("person:nearby:upper", contentX = 200f, contentY = 262f, radiusPx = 12f)
        val targets = listOf(lower, upper) // 绘制顺序：槽 3 在下，槽 4（男性）后画、在最上
        // 点在男性头像左侧那半边（两颗圆都盖住）：视觉上是男性的脸 → 男性。
        assertEquals(
            "person:nearby:upper",
            wxMapPickTarget(194f, 262f, 1000f, 1000f, view, targets, probePx = 8f)?.key,
        )
        // 点在女性露出来的左缘弯月（只有她的圆盖住）→ 女性。
        assertEquals(
            "person:nearby:lower",
            wxMapPickTarget(178f, 266f, 1000f, 1000f, view, targets, probePx = 8f)?.key,
        )
        // 两颗圆都够不着、只有探针碰到上层头像 → 探针兜底判上层。
        assertEquals(
            "person:nearby:upper",
            wxMapPickTarget(200f, 244f, 1000f, 1000f, view, targets, probePx = 8f)?.key,
        )
    }

    // ----------------------------------------------------------------------
    // V8 §4A：未读回复气泡的预览与几何
    // ----------------------------------------------------------------------

    @Test
    fun `reply preview collapses whitespace and truncates to 10 characters`() {
        assertEquals("你好 世界", wxMapReplyPreview("你好\n  世界"))
        val long = "一二三四五六七八九十甲乙丙丁戊己庚辛壬癸子丑"
        assertEquals("一二三四五六七八九十" + "…", wxMapReplyPreview(long))
        assertEquals(11, wxMapReplyPreview(long).length)
        assertEquals(long.take(10), wxMapReplyPreview(long.take(10)))
        assertEquals("", wxMapReplyPreview("  \n "))
    }

    @Test
    fun `reply previews pick the last text from them, else the unseen knock reason`() {
        val msg = WxMessage(id = "m", senderId = WX_ME, text = "在吗")
        val chats = listOf(
            // 只有我发的 → 不出现。
            WxGreetingChat(personId = "a", messages = listOf(msg), readMessageCount = 0),
            // 对方有未读文字 → 那条。
            WxGreetingChat(
                personId = "b",
                messages = listOf(WxMessage(id = "2", senderId = WX_ME, text = "你好"), WxMessage(id = "3", senderId = "b", text = "刚看到")),
                readMessageCount = 1,
            ),
            // 没文字但未看敲门 → knockReason。
            WxGreetingChat(personId = "c", messages = listOf(msg), readMessageCount = 1, knockSeen = false, knockReason = "想认识你"),
            // 已看敲门且无未读 → 不出现。
            WxGreetingChat(
                personId = "d",
                messages = listOf(WxMessage(id = "5", senderId = "d", text = "早")),
                readMessageCount = 1,
            ),
        )
        val unread = mapOf("b" to 1)
        val previews = wxMapReplyPreviews(chats) { unread[it] ?: 0 }
        assertEquals(
            mapOf(wxMapNearbyPersonKey("b") to "刚看到", wxMapNearbyPersonKey("c") to "想认识你"),
            previews,
        )
    }

    @Test
    fun `reply bubbles stack upwards and stay inside the canvas`() {
        val texts = listOf("你好呀", "在忙什么")
        val centers = wxMapReplyBubbleCentersDp(texts, 180f, 400f, 360f)
        assertEquals(2, centers.size)
        // 上下叠成一摞：行距 ≥ 气泡高 + 行距。
        assertTrue(centers[0].y - centers[1].y >= WX_MAP_BUBBLE_HEIGHT_DP + WX_MAP_BUBBLE_ROW_GAP_DP - 1e-3f)
        // 都在头像环上方。
        val ringTop = -(WX_MAP_AVATAR_RING_RADIUS_DP + WX_MAP_AVATAR_SIZE_DP / 2f)
        for (c in centers) assertTrue(c.y <= ringTop + 1e-3f)
        // 画布中部：整摞对图钉中线（相对 x = 0）。
        assertEquals(0f, centers[0].x, 1e-3f)
        // 图钉贴左 / 右边时，气泡矩形（图钉 + 相对偏移）不越出 [4, wDp - 4]。
        for (pinX in floatArrayOf(2f, 358f)) {
            for ((k, c) in wxMapReplyBubbleCentersDp(texts, pinX, 400f, 360f).withIndex()) {
                val halfW = wxMapBubbleWidthDp(texts[k]) / 2f
                val absX = pinX + c.x
                assertTrue("pinX=$pinX k=$k left", absX - halfW >= 4f - 1e-3f)
                assertTrue("pinX=$pinX k=$k right", absX + halfW <= 360f - 4f + 1e-3f)
            }
        }
    }

    @Test
    fun `reply bubbles flip below the pin when the stack would hit the top bar`() {
        // pinY = 90dp、两条：不翻转时整摞顶端（90 - 86 - 13 = -9）低于顶部安全区 → 翻到图钉下方。
        val centers = wxMapReplyBubbleCentersDp(listOf("甲", "乙"), 180f, 90f, 360f)
        assertEquals(2, centers.size)
        for (c in centers) assertTrue(c.y > 0f)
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
    // V7 §5.1 拆分后这里只剩语义色（底图色板走 WxMapBaseColors）。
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
    pinShop = fakeColor(27),
    pinLife = fakeColor(28),
    pinOther = fakeColor(26),
    pinHomeMark = fakeColor(29),
)
