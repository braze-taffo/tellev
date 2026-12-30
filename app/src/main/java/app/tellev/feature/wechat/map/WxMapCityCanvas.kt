package app.tellev.feature.wechat.map

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.tellev.core.wechat.map.WxBoxAccent
import app.tellev.core.wechat.map.WxBoxProp
import app.tellev.core.wechat.map.WxGroundDecal
import app.tellev.core.wechat.map.WxMapCity
import app.tellev.core.wechat.map.WxMapCityMath
import app.tellev.core.wechat.map.WxMapLayout
import app.tellev.core.wechat.map.WxMapWorld
import app.tellev.core.wechat.map.WxOutskirtsKind
import app.tellev.core.wechat.map.WxPoint
import app.tellev.core.wechat.map.WxRoadSeg
import app.tellev.core.wechat.map.WxSeaShape
import app.tellev.core.wechat.map.WxTree
import app.tellev.core.wechat.map.wxMapMeadowPeaks
import app.tellev.core.wechat.map.wxMapOutskirtsCells
import app.tellev.core.wechat.map.wxMapRidgeNoise
import app.tellev.core.wechat.map.wxMapRidgePeaks
import app.tellev.core.wechat.map.wxMapTerrainNoise
import app.tellev.core.wechat.map.WX_MAP_PEAK_EDGE_INSET
import app.tellev.core.wechat.map.WX_MAP_RIDGE_MIN
import app.tellev.core.wechat.map.WxMapRoadLevels
import app.tellev.core.wechat.map.WxMapRules
import app.tellev.core.wechat.map.WxMapRoadMode
import app.tellev.core.wechat.map.WxMapRoofStyle
import app.tellev.core.wechat.map.WxMapTheme
import app.tellev.core.wechat.map.wxMapRoadDash
import app.tellev.core.wechat.map.wxMapRoadMode
import app.tellev.core.wechat.map.wxMapRoofStyle
import app.tellev.feature.wechat.WxMapBaseColors
import app.tellev.feature.wechat.WxMapCityColors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 九期底图（移植自 HTML 原型的 render()）：纸面 → 郊区肌理 + 山脊 / 林点（归一化层）→
 * 山丘绿坡 → 街心绿地 → 围合园区底 → 河（归一化层）→ 海 → 路网三遍 → 贴地装饰 → 路名 →
 * 楼 / 树按脚底 y 排序 → 世界边缘雾 → 画布四边渐晕。
 *
 * 城市几何全部在**世界像素**空间（[WxMapWorld]），套一层「视口变换 × 画布 / 世界」的非均匀缩放
 * ——与图钉的归一化换算严格一致，线宽用世界像素（随捏合缩放），所以默认比例下观感与原型一致。
 * [dimmed] = 顶部筛选没命中的地点名：街区 / 楼 / 装饰整体压到 30% 透明度（不隐藏，保留城市整体感）。
 */
internal fun DrawScope.drawCityBaseMap(
    layout: WxMapLayout,
    base: WxMapBaseColors,
    cc: WxMapCityColors,
    view: WxMapViewState,
    dimmed: Set<String>,
    textMeasurer: TextMeasurer,
    /** 地图主题：决定屋顶画法（平顶 / 青瓦双坡 / 砖红双坡）与道路画法（都市 / 仙侠土路）。 */
    theme: String = WxMapTheme.MODERN_WARM,
) {
    val roofStyle = wxMapRoofStyle(theme)
    val roadMode = wxMapRoadMode(theme)
    val roadDash = wxMapRoadDash(theme)
    drawRect(base.paper)
    // 归一化层（与图钉 / 雾团同一套数学）：郊区肌理 + 山脊线 / 林点，压在城下面。
    withTransform({
        translate(view.offsetX, view.offsetY)
        scale(view.scale, view.scale, Offset.Zero)
    }) {
        drawOutskirts(base, layout.city, cc, layout.seed)
        drawTerrainLines(layout, base)
    }
    val city = layout.city
    if (city != null) {
        withTransform({
            translate(view.offsetX, view.offsetY)
            scale(view.scale * size.width / WxMapWorld.W, view.scale * size.height / WxMapWorld.H, Offset.Zero)
        }) {
            drawHills(city, cc)
            for (pk in city.pocketParks) drawPath(roundedPolyPath(pk, 18f), cc.pocketGreen)
            // 围合园区底（公寓 / 宅邸 / 公园 / 学校 / 医院）：淡色梯形 + 细描边。
            for (blk in city.parcels) {
                val fill = cc.parcelFill(blk.type) ?: continue
                val a = dimAlpha(blk.placeName, dimmed)
                val path = roundedPolyPath(blk.polygon, 16f)
                drawPath(path, fill.a(a))
                drawPath(path, cc.parcelBorder.a(a), style = Stroke(1.25f))
            }
        }
        // 河：岸线宽一档再压水色；道路后画自然成桥。
        // 2026-12-26：河是归一化层的旧几何，会越过海岸线画到海边——先裁到陆地多边形内，
        // 再用陆地裁剪兜住线宽，河到不了海里。
        layout.river?.let { river ->
            withTransform({
                translate(view.offsetX, view.offsetY)
                scale(view.scale, view.scale, Offset.Zero)
            }) {
                val width = (river.width * size.width).coerceAtLeast(2f)
                val landNorm = layout.city?.landPoly?.map { WxPoint(it.x / WxMapWorld.W, it.y / WxMapWorld.H) }
                val runs = if (landNorm.isNullOrEmpty()) {
                    listOf(river.points)
                } else {
                    wxMapClipPolylineToPolygon(river.points, landNorm)
                }
                val landPath = landNorm?.takeIf { it.size >= 3 }?.let { poly ->
                    Path().apply {
                        moveTo(poly[0].x * size.width, poly[0].y * size.height)
                        for (i in 1 until poly.size) lineTo(poly[i].x * size.width, poly[i].y * size.height)
                        close()
                    }
                }
                val drawRiver = {
                    for (run in runs) {
                        if (run.size < 2) continue
                        val path = Path().apply {
                            moveTo(run[0].x * size.width, run[0].y * size.height)
                            for (i in 1 until run.size) lineTo(run[i].x * size.width, run[i].y * size.height)
                        }
                        drawPath(path, base.waterEdge, style = Stroke(width + 2f, cap = StrokeCap.Round))
                        drawPath(path, base.water, style = Stroke(width, cap = StrokeCap.Round))
                    }
                }
                if (landPath != null) clipPath(landPath) { drawRiver() } else drawRiver()
            }
        }
        withTransform({
            translate(view.offsetX, view.offsetY)
            scale(view.scale * size.width / WxMapWorld.W, view.scale * size.height / WxMapWorld.H, Offset.Zero)
        }) {
            drawSea(city, cc, textMeasurer, ancient = WxMapTheme.isAncient(theme))
            drawRoads(city, cc, roadMode, roadDash, base.paper)
            // 路压过河的地方补桥面（十期）：甲板加宽 + 两侧栏杆线，不再是「路直接踩水」。
            layout.river?.let { drawBridges(city, it.points, it.width, cc) }
            for (blk in city.parcels) {
                val props = city.props[blk.placeName] ?: continue
                val a = dimAlpha(blk.placeName, dimmed)
                for (d in props.decals) drawDecal(d, cc, a)
            }
            drawPropsQueue(city, cc, dimmed, view.scale, roofStyle)
        }
        // 路名移到世界变换之外画（2026-12-26）：屏幕字号恒定，放大不再跟着变成大粗字。
        if (view.scale >= 0.72f) drawRoadLabels(city, cc, textMeasurer, view)
    }
    drawWorldFog(base, view)
    drawEdgeFade(cc)
}

private fun dimAlpha(placeName: String, dimmed: Set<String>): Float = if (placeName in dimmed) 0.3f else 1f

private fun Color.a(alpha: Float): Color = if (alpha >= 1f) this else copy(alpha = this.alpha * alpha)

private class AccentColors(val top: Color, val left: Color, val right: Color)

private fun WxBoxAccent?.colors(cc: WxMapCityColors, glass: Boolean): AccentColors = AccentColors(
    top = this?.let { Color(it.top) } ?: if (glass) cc.glassTop else cc.bldgTop,
    left = this?.let { Color(it.left) } ?: if (glass) cc.glassLeft else cc.bldgLeft,
    right = this?.let { Color(it.right) } ?: if (glass) cc.glassRight else cc.bldgRight,
)

// ----------------------------------------------------------------------
// 归一化层：郊区肌理 / 山脊线 / 林点 / 世界边缘雾
// ----------------------------------------------------------------------

/**
 * 郊区肌理（V8 §4B.5）：格子出在 [wxMapOutskirtsCells]，这里只画——树 / 树丛 / 田块，越靠外越空。
 * 2026-12-27 山林带重做（首版按格子铺绿被否决：「全都绿色包围了、一排排绿三角」）：
 * 地形只长在噪声**局部峰**上——每张图 1~4 块柔光绿斑（草地）+ 1~3 座「主峰+两侧矮峰」的
 * 重叠山体（带亮色脊线），只出现在陆地 / 海之外的郊区，压在树点 / 田块下面。
 */
internal fun DrawScope.drawOutskirts(base: WxMapBaseColors, city: WxMapCity? = null, cc: WxMapCityColors, seed: Int) {
    // 有城市时陆地只占居中一块：内容区里落在陆地 / 海上的格子跳过，其余照画。
    val cells = wxMapOutskirtsCells(includeContent = city != null).filter { cell ->
        city == null || run {
            val px = cell.cx * WxMapWorld.W
            val py = cell.cy * WxMapWorld.H
            !WxMapCityMath.pointInPoly(px, py, city.landPoly) && coastClear(city, px, py)
        }
    }
    drawOutskirtsTerrain(city, cc, seed)
    for (cell in cells) {
        val alpha = (1f - 0.6f * cell.t)
        val center = Offset(cell.cx * size.width, cell.cy * size.height)
        when (cell.kind) {
            WxOutskirtsKind.TREE -> drawCircle(base.parkTree, cell.r * size.width, center, alpha = alpha)
            WxOutskirtsKind.GROVE -> {
                val r = cell.r * size.width
                drawCircle(base.parkTree, r, center, alpha = alpha)
                drawCircle(base.parkTree, r * 0.8f, center + Offset(r * 1.8f, r * 0.6f), alpha = alpha)
                drawCircle(base.parkTree, r * 0.8f, center + Offset(-r * 1.4f, r * 1.2f), alpha = alpha)
            }
            WxOutskirtsKind.FIELD -> {
                val r = cell.r * 3f * size.width
                drawRoundRect(
                    base.block.copy(alpha = 0.6f * alpha),
                    topLeft = Offset(center.x - r, center.y - r * 0.7f),
                    size = Size(r * 2f, r * 1.4f),
                    cornerRadius = CornerRadius(2f),
                )
            }
            WxOutskirtsKind.NONE -> Unit
        }
    }
}

/**
 * 山林带地形层（2026-12-27 重做）：只在噪声局部峰上长东西。
 * 草地 = 1~4 块多层径向渐变绿斑（半径 0.13~0.22 画布宽，成簇但不连成毯）；
 * 山体 = 1~3 座「主峰 + 两侧矮峰」的重叠三角剪影 + 亮色脊线，朝向 ±0.25rad 微抖；
 * 两者都只落在郊区（陆地 / 海之外），按离内容区距离向雾淡出，锚点离世界边线内缩
 * [WX_MAP_PEAK_EDGE_INSET]，峰体不会被画布裁掉一半。
 */
private fun DrawScope.drawOutskirtsTerrain(city: WxMapCity?, cc: WxMapCityColors, seed: Int) {
    val m = WxMapRules.WORLD_MARGIN
    fun fadeOf(cx: Float, cy: Float): Float {
        val tx = if (cx < 0f) -cx / m else if (cx > 1f) (cx - 1f) / m else 0f
        val ty = if (cy < 0f) -cy / m else if (cy > 1f) (cy - 1f) / m else 0f
        return maxOf(tx, ty).coerceIn(0f, 1f)
    }
    fun clear(px: Float, py: Float): Boolean =
        city == null || (!WxMapCityMath.pointInPoly(px, py, city.landPoly) && coastClear(city, px, py))
    fun inset(v: Float): Float = v.coerceIn(-m + WX_MAP_PEAK_EDGE_INSET, 1f + m - WX_MAP_PEAK_EDGE_INSET)

    for (peak in wxMapMeadowPeaks(seed)) {
        val cx = inset(peak.cx)
        val cy = inset(peak.cy)
        if (!clear(cx * WxMapWorld.W, cy * WxMapWorld.H)) continue
        val alpha = 1f - 0.6f * fadeOf(cx, cy)
        val jitter = wxMapTerrainNoise(cx + 3.7f, cy - 1.9f, seed + 91)
        val r = (0.13f + 0.09f * jitter) * size.width
        val center = Offset(cx * size.width, cy * size.height)
        drawOval(
            Brush.radialGradient(
                colorStops = arrayOf(
                    0f to cc.hillLight.copy(alpha = 0.50f * alpha),
                    0.7f to cc.hillLight.copy(alpha = 0.26f * alpha),
                    1f to Color.Transparent,
                ),
                center = center,
                radius = r,
            ),
            topLeft = Offset(center.x - r, center.y - r * 0.78f),
            size = Size(r * 2f, r * 1.56f),
        )
    }

    for (peak in wxMapRidgePeaks(seed)) {
        val cx = inset(peak.cx)
        val cy = inset(peak.cy)
        if (!clear(cx * WxMapWorld.W, cy * WxMapWorld.H)) continue
        val alpha = 1f - 0.6f * fadeOf(cx, cy)
        val center = Offset(cx * size.width, cy * size.height)
        val span = (peak.value - WX_MAP_RIDGE_MIN).coerceIn(0f, 1f - WX_MAP_RIDGE_MIN) / (1f - WX_MAP_RIDGE_MIN)
        val base = (0.055f + 0.105f * span) * size.width
        val ang = (wxMapRidgeNoise(cx + 2.2f, cy + 4.4f, seed + 99) - 0.5f) * 0.5f
        val ca = cos(ang)
        val sa = sin(ang)

        fun massif(dx: Float, scale: Float, widthScale: Float, fillAlpha: Float) {
            val peakH = base * scale
            val half = peakH * 1.18f * widthScale
            val ox = dx * base * ca
            val oy = dx * base * sa
            drawPath(
                Path().apply {
                    moveTo(center.x + ox - half * ca + peakH * 0.12f * sa, center.y + oy - half * sa - peakH * 0.12f * ca)
                    lineTo(center.x + ox, center.y + oy - peakH)
                    lineTo(center.x + ox + half * ca + peakH * 0.12f * sa, center.y + oy + half * sa - peakH * 0.12f * ca)
                    close()
                },
                cc.hill.copy(alpha = fillAlpha * alpha),
            )
        }
        // 后侧小峰（矮、宽、半透明）先画，主峰盖上。
        massif(-0.52f, 0.55f, 1.45f, 0.34f)
        massif(0.54f, 0.62f, 1.50f, 0.34f)
        massif(0f, 1f, 1f, 0.55f)
        // 主峰左坡压暗 + 脊线提亮（手绘山的受光 / 背光）。
        val peakH = base
        val half = peakH * 1.18f
        drawPath(
            Path().apply {
                moveTo(center.x - half * ca + peakH * 0.12f * sa, center.y - half * sa - peakH * 0.12f * ca)
                lineTo(center.x, center.y - peakH)
                lineTo(center.x, center.y + peakH * 0.12f * sa)
                close()
            },
            Color.Black.copy(alpha = 0.07f * alpha),
        )
        drawLine(
            Color.White.copy(alpha = 0.32f * alpha),
            Offset(center.x - half * ca + peakH * 0.12f * sa, center.y - half * sa - peakH * 0.12f * ca),
            Offset(center.x, center.y - peakH),
            1.6f,
        )
    }
}

/** 地貌里仍是归一化几何的两样：山脊细线 / 林点（海走城市层，这里不画）。 */
private fun DrawScope.drawTerrainLines(layout: WxMapLayout, base: WxMapBaseColors) {
    for (terrain in layout.terrain) {
        when (terrain.type) {
            "mountain" -> drawPath(
                wxMapPolylinePath(terrain.points, size.width, size.height),
                base.labelFg.copy(alpha = 0.30f),
                style = Stroke(1.2f, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
            "forest" -> {
                val r = (terrain.width * size.width).coerceAtLeast(1.5f)
                for (p in terrain.points) drawCircle(base.parkTree, r, Offset(p.x * size.width, p.y * size.height))
            }
        }
    }
}

/**
 * 世界边缘的雾（V8 §4B.7，屏幕空间）：世界矩形四条边以外的部分实心雾，
 * 边以内一段线性渐变羽化。缩到世界比视口还小时四条边一起出现——一座雾里的岛。
 */
internal fun DrawScope.drawWorldFog(base: WxMapBaseColors, view: WxMapViewState) {
    val m = WxMapRules.WORLD_MARGIN
    val s = view.scale
    val fog = base.fog
    val left = view.offsetX - m * size.width * s
    val right = view.offsetX + (1f + m) * size.width * s
    val top = view.offsetY - m * size.height * s
    val bottom = view.offsetY + (1f + m) * size.height * s
    val bandX = 0.22f * size.width * s
    val bandY = 0.22f * size.height * s
    if (top + bandY > 0f && top < size.height) {
        if (top > 0f) drawRect(fog, Offset.Zero, Size(size.width, top.coerceAtMost(size.height)))
        val gStart = top.coerceAtLeast(0f)
        val gEnd = (top + bandY).coerceAtMost(size.height)
        if (gEnd > gStart) {
            drawRect(
                Brush.verticalGradient(0f to fog, 1f to Color.Transparent, startY = top, endY = top + bandY),
                topLeft = Offset(0f, gStart),
                size = Size(size.width, gEnd - gStart),
            )
        }
    }
    if (bottom - bandY < size.height && bottom > 0f) {
        if (bottom < size.height) drawRect(fog, Offset(0f, bottom), Size(size.width, size.height - bottom))
        val gStart = (bottom - bandY).coerceAtLeast(0f)
        val gEnd = bottom.coerceAtMost(size.height)
        if (gEnd > gStart) {
            drawRect(
                Brush.verticalGradient(0f to Color.Transparent, 1f to fog, startY = bottom - bandY, endY = bottom),
                topLeft = Offset(0f, gStart),
                size = Size(size.width, gEnd - gStart),
            )
        }
    }
    if (left + bandX > 0f && left < size.width) {
        if (left > 0f) drawRect(fog, Offset.Zero, Size(left.coerceAtMost(size.width), size.height))
        val gStart = left.coerceAtLeast(0f)
        val gEnd = (left + bandX).coerceAtMost(size.width)
        if (gEnd > gStart) {
            drawRect(
                Brush.horizontalGradient(0f to fog, 1f to Color.Transparent, startX = left, endX = left + bandX),
                topLeft = Offset(gStart, 0f),
                size = Size(gEnd - gStart, size.height),
            )
        }
    }
    if (right - bandX < size.width && right > 0f) {
        if (right < size.width) drawRect(fog, Offset(right, 0f), Size(size.width - right, size.height))
        val gStart = (right - bandX).coerceAtLeast(0f)
        val gEnd = right.coerceAtMost(size.width)
        if (gEnd > gStart) {
            drawRect(
                Brush.horizontalGradient(0f to Color.Transparent, 1f to fog, startX = right - bandX, endX = right),
                topLeft = Offset(gStart, 0f),
                size = Size(gEnd - gStart, size.height),
            )
        }
    }
}

/** 点是否在海岸线的陆地侧（没海恒真）：郊区格子不长在海里。 */
private fun coastClear(city: WxMapCity, px: Float, py: Float): Boolean {
    val sea = city.sea ?: return true
    val c = coastXAt(sea, py)
    if (c == Float.MAX_VALUE) return true
    return if (sea.side == "E") px < c - 24f else px > c + 24f
}

/** 画布四边渐晕（屏幕空间）：纸面色向内渐隐，视线收进画面。 */
private fun DrawScope.drawEdgeFade(cc: WxMapCityColors) {
    val f = min(58f, size.width * 0.08f)
    drawRect(Brush.verticalGradient(0f to cc.vignette, 1f to Color.Transparent, startY = 0f, endY = f * 1.5f), size = Size(size.width, f * 1.5f))
    drawRect(
        Brush.verticalGradient(0f to Color.Transparent, 1f to cc.vignette, startY = size.height - f * 1.4f, endY = size.height),
        topLeft = Offset(0f, size.height - f * 1.4f),
        size = Size(size.width, f * 1.4f),
    )
    drawRect(Brush.horizontalGradient(0f to cc.vignette, 1f to Color.Transparent, startX = 0f, endX = f), size = Size(f, size.height))
    drawRect(
        Brush.horizontalGradient(0f to Color.Transparent, 1f to cc.vignette, startX = size.width - f, endX = size.width),
        topLeft = Offset(size.width - f, 0f),
        size = Size(f, size.height),
    )
}

/** 折线 / 多边形路径：归一化点列 → 像素 Path。 */
internal fun wxMapPolylinePath(points: List<WxPoint>, w: Float, h: Float): Path = Path().apply {
    points.forEachIndexed { i, p ->
        val x = p.x * w
        val y = p.y * h
        if (i == 0) moveTo(x, y) else lineTo(x, y)
    }
}

// ----------------------------------------------------------------------
// 世界像素层：路径工具
// ----------------------------------------------------------------------

/** 圆角多边形路径（世界像素）：每个顶点用二次贝塞尔倒角，半径受相邻边长限制。 */
private fun roundedPolyPath(poly: List<WxPoint>, radius: Float): Path {
    val path = Path()
    if (poly.size < 3) return path
    val n = poly.size
    for (i in 0 until n) {
        val prev = poly[(i - 1 + n) % n]
        val curr = poly[i]
        val next = poly[(i + 1) % n]
        val v1x = prev.x - curr.x
        val v1y = prev.y - curr.y
        val v2x = next.x - curr.x
        val v2y = next.y - curr.y
        val l1 = hypot(v1x, v1y).coerceAtLeast(1f)
        val l2 = hypot(v2x, v2y).coerceAtLeast(1f)
        val r = min(radius, min(l1 * 0.36f, l2 * 0.36f))
        val p1 = Offset(curr.x + (v1x / l1) * r, curr.y + (v1y / l1) * r)
        val p2 = Offset(curr.x + (v2x / l2) * r, curr.y + (v2y / l2) * r)
        if (i == 0) path.moveTo(p1.x, p1.y) else path.lineTo(p1.x, p1.y)
        path.quadraticBezierTo(curr.x, curr.y, p2.x, p2.y)
    }
    path.close()
    return path
}

private fun polyPath(pts: List<Offset>): Path = Path().apply {
    moveTo(pts[0].x, pts[0].y)
    for (i in 1 until pts.size) lineTo(pts[i].x, pts[i].y)
    close()
}

private fun DrawScope.fillPoly(pts: List<Offset>, color: Color) = drawPath(polyPath(pts), color)

private fun DrawScope.strokePoly(pts: List<Offset>, color: Color, width: Float) =
    drawPath(polyPath(pts), color, style = Stroke(width, join = StrokeJoin.Round))

private fun polyPathWx(pts: List<WxPoint>): Path = Path().apply {
    moveTo(pts[0].x, pts[0].y)
    for (i in 1 until pts.size) lineTo(pts[i].x, pts[i].y)
}

// ----------------------------------------------------------------------
// 山丘 / 海
// ----------------------------------------------------------------------

private fun DrawScope.drawHills(city: WxMapCity, cc: WxMapCityColors) {
    for (b in city.hills) {
        val brush = Brush.radialGradient(
            colorStops = arrayOf(0f to (if (b.main) cc.hill else cc.hillLight), 1f to Color.Transparent),
            center = Offset(b.x, b.y),
            radius = b.rx,
        )
        drawOval(brush, topLeft = Offset(b.x - b.rx, b.y - b.ry), size = Size(b.rx * 2f, b.ry * 2f))
    }
}

/** 海岸线朝海方向的符号：E / S 海在正方向，W / N 海在负方向。 */
private fun seaward(side: String): Float = if (side == "E" || side == "S") 1f else -1f

private fun DrawScope.drawSea(city: WxMapCity, cc: WxMapCityColors, textMeasurer: TextMeasurer, ancient: Boolean = false) {
    val sea = city.sea ?: return
    val side = sea.side
    val vertical = side == "E" || side == "W"
    val sw = seaward(side)
    val w = WxMapWorld.W
    val h = WxMapWorld.H

    /** 从海岸线偏移 [dx]（负 = 陆地侧）起到画布外缘止的一条带；后画的压先画的，所以从外往里叠。 */
    fun strip(dx: Float, color: Color) {
        val path = Path()
        if (vertical) {
            val outer = if (sw > 0f) w + 300f else -300f
            path.moveTo(outer, -200f)
            for (p in sea.coast) path.lineTo(p.x + dx * sw, p.y)
            path.lineTo(outer, h + 200f)
        } else {
            val outer = if (sw > 0f) h + 300f else -300f
            path.moveTo(-200f, outer)
            for (p in sea.coast) path.lineTo(p.x, p.y + dx * sw)
            path.lineTo(w + 200f, outer)
        }
        path.close()
        drawPath(path, color)
    }
    // 海岸绿化带 → 沙滩 → 浅海 → 深海（每条从自己的边线铺到外缘，层层往海压）。
    strip(-24f, cc.coastGreen)
    strip(-2f, cc.beach)
    strip(22f, cc.seaShallow)
    strip(64f, cc.seaDeep)

    // 海边细节（2026-12-26：E / W / S / N 四个方向都画）。t = 沿海岸的坐标轴（竖海边取 y、横海边取 x）。
    val axisLen = if (vertical) h else w
    // 海岸绿化带上的树。
    var k = 0
    var t = 170f
    while (t <= axisLen - 170f) {
        val c = coastCoordAt(sea, t)
        if (c < (if (vertical) w else h) + 100f) {
            val x = if (vertical) c - 12f * sw else t
            val y = if (vertical) t else c - 12f * sw
            drawTree(WxTree(x, y, 7.5f, k % 3), cc, 1f)
        }
        k++
        t += 72f
    }
    // 码头 + 小船（沿岸三个泊位，位置按泊位序号确定性抖动，十期：每张图的码头不再一模一样）。
    for ((idx, pair) in listOf(0.28f to 82f, 0.47f to 68f, 0.65f to 60f).withIndex()) {
        val (frac, dockLen) = pair
        val mid = axisLen * frac + (idx - 1) * 46f
        val c = coastCoordAt(sea, mid) + 8f * sw
        if (vertical) {
            val x0 = if (sw > 0f) c else c - dockLen
            drawRect(cc.shadow, Offset(x0 + 4f, mid + 4f), Size(dockLen, 13f))
            drawRect(Color(0xFFE6DCCB), Offset(x0, mid), Size(dockLen, 13f))
            val endX = if (sw > 0f) x0 + dockLen - 11f else x0
            drawRect(Color(0xFFE6DCCB), Offset(endX, mid - 18f), Size(11f, 49f))
            drawBoat(Offset(x0 + dockLen * 0.52f, mid), alongX = true, ancient = ancient, cc = cc, alpha = 1f)
        } else {
            val y0 = if (sw > 0f) c else c - dockLen
            drawRect(cc.shadow, Offset(mid + 4f, y0 + 4f), Size(13f, dockLen))
            drawRect(Color(0xFFE6DCCB), Offset(mid, y0), Size(13f, dockLen))
            val endY = if (sw > 0f) y0 + dockLen - 11f else y0
            drawRect(Color(0xFFE6DCCB), Offset(mid - 18f, endY), Size(49f, 11f))
            drawBoat(Offset(mid, y0 + dockLen * 0.52f), alongX = false, ancient = ancient, cc = cc, alpha = 1f)
        }
    }
    // 浪花：6 道弧线，沿海岸排（横海边把整组转 90°）。
    drawPath(
        Path().apply {
            for (i in 0 until 6) {
                val along = 260f + i * (axisLen / 6f)
                val c = coastCoordAt(sea, along) + (105f + (i % 2) * 35f) * sw
                if (vertical) {
                    moveTo(c, along)
                    quadraticBezierTo(c + 24f * sw, along - 6f, c + 48f * sw, along)
                    quadraticBezierTo(c + 72f * sw, along + 6f, c + 96f * sw, along)
                } else {
                    moveTo(along, c)
                    quadraticBezierTo(along - 6f, c + 24f * sw, along, c + 48f * sw)
                    quadraticBezierTo(along + 6f, c + 72f * sw, along, c + 96f * sw)
                }
            }
        },
        Color.White.copy(alpha = 0.34f),
        style = Stroke(1.6f, cap = StrokeCap.Round),
    )
    // 海名（AI 给了才画）：海岸中点往海里推 130px；竖海边把字转 90° 沿岸排。
    if (sea.name.isNotBlank()) {
        val style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium)
        val layout = textMeasurer.measure(AnnotatedString(sea.name), style)
        val coast = sea.coast.getOrNull(sea.coast.size / 2) ?: return
        val cx = if (vertical) coast.x + 130f * sw else coast.x
        val cy = if (vertical) coast.y else coast.y + 130f * sw
        withTransform({
            translate(cx, cy)
            rotate(if (vertical) -90f else 0f)
        }) {
            val topLeft = Offset(-layout.size.width / 2f, -layout.size.height / 2f)
            drawText(layout, color = cc.labelHalo, topLeft = topLeft, drawStyle = Stroke(2.5f))
            drawText(layout, color = cc.roadLabel, topLeft = topLeft)
        }
    }
}

/** 海岸线在某个纵向位置的横坐标（E / W）；横向海（S / N）返回极大值让调用方跳过。 */
private fun coastXAt(sea: WxSeaShape, y: Float): Float {
    if (sea.side != "E" && sea.side != "W") return Float.MAX_VALUE
    // 采样从 -120 起每 22px 一个点。
    val i = ((y + 120f) / 22f).roundToInt().coerceIn(0, sea.coast.size - 1)
    return sea.coast[i].x
}

/** 泊在码头边的小船（十期）：船体换主题木色椭圆；古代画乌篷（中间一道篷），现代画小白帆。 */
private fun DrawScope.drawBoat(center: Offset, alongX: Boolean, ancient: Boolean, cc: WxMapCityColors, alpha: Float) {
    val hull = cc.treeTrunk.a(alpha)
    if (alongX) {
        drawOval(hull, topLeft = Offset(center.x - 15f, center.y - 4.5f), size = Size(30f, 9f))
        if (ancient) {
            drawOval(cc.bldgTop.a(alpha), topLeft = Offset(center.x - 7f, center.y - 3.5f), size = Size(14f, 7f))
        } else {
            drawOval(Color.White.copy(alpha = 0.9f * alpha), topLeft = Offset(center.x - 8f, center.y - 7f), size = Size(16f, 5.5f))
        }
    } else {
        drawOval(hull, topLeft = Offset(center.x - 4.5f, center.y - 15f), size = Size(9f, 30f))
        if (ancient) {
            drawOval(cc.bldgTop.a(alpha), topLeft = Offset(center.x - 3.5f, center.y - 7f), size = Size(7f, 14f))
        } else {
            drawOval(Color.White.copy(alpha = 0.9f * alpha), topLeft = Offset(center.x - 7f, center.y - 8f), size = Size(5.5f, 16f))
        }
    }
}

/**
 * 路与河的交点补桥面（十期）：沿路方向铺一条比路面更宽的甲板（两端压出河岸）+ 两侧栏杆细线，
 * 路过河不再像直接踩在水上。交点用归一化河线折算回世界像素后逐段求交，一段路最多补一座桥。
 */
private fun DrawScope.drawBridges(city: WxMapCity, riverNorm: List<WxPoint>, riverWidthNorm: Float, cc: WxMapCityColors) {
    if (riverNorm.size < 2) return
    val river = riverNorm.map { WxPoint(it.x * WxMapWorld.W, it.y * WxMapWorld.H) }
    val halfW = (riverWidthNorm * WxMapWorld.W).coerceIn(8f, 46f) / 2f + 8f
    for (r in city.roadSegs) {
        // 只有城里白路才补桥面；远景细灰线跳过（桥面是白路宽度的构件，画在细线上会很突兀）。
        if (r.alpha < 0.4f || r.far > 0.2f) continue
        val len = hypot(r.b.x - r.a.x, r.b.y - r.a.y).coerceAtLeast(1f)
        val dx = (r.b.x - r.a.x) / len
        val dy = (r.b.y - r.a.y) / len
        for (i in 0 until river.size - 1) {
            val t = segCrossT(r.a, r.b, river[i], river[i + 1]) ?: continue
            val px = r.a.x + (r.b.x - r.a.x) * t
            val py = r.a.y + (r.b.y - r.a.y) * t
            val a = Offset(px - dx * halfW, py - dy * halfW)
            val b = Offset(px + dx * halfW, py + dy * halfW)
            drawLine(cc.roadCase, a, b, 21.5f, cap = StrokeCap.Butt)
            drawLine(cc.roadFill, a, b, 17f, cap = StrokeCap.Butt)
            val nx = -dy
            val ny = dx
            val railColor = Color.Black.copy(alpha = 0.20f)
            drawLine(railColor, Offset(a.x + nx * 9.5f, a.y + ny * 9.5f), Offset(b.x + nx * 9.5f, b.y + ny * 9.5f), 1.2f)
            drawLine(railColor, Offset(a.x - nx * 9.5f, a.y - ny * 9.5f), Offset(b.x - nx * 9.5f, b.y - ny * 9.5f), 1.2f)
            break
        }
    }
}

/** 线段 [a,b] 与 [c,d] 的交点参数 t（沿 a→b），不相交返回 null。 */
private fun segCrossT(a: WxPoint, b: WxPoint, c: WxPoint, d: WxPoint): Float? {
    val rx = b.x - a.x
    val ry = b.y - a.y
    val sx = d.x - c.x
    val sy = d.y - c.y
    val den = rx * sy - ry * sx
    if (kotlin.math.abs(den) < 1e-9f) return null
    val t = ((c.x - a.x) * sy - (c.y - a.y) * sx) / den
    val u = ((c.x - a.x) * ry - (c.y - a.y) * rx) / den
    return if (t in 0f..1f && u in 0f..1f) t else null
}

/** 横向海（S / N）：海岸线在某个横向位置的纵坐标。 */
private fun coastYAt(sea: WxSeaShape, x: Float): Float {
    if (sea.side != "S" && sea.side != "N") return Float.MAX_VALUE
    val i = ((x + 120f) / 22f).roundToInt().coerceIn(0, sea.coast.size - 1)
    return sea.coast[i].y
}

/** 沿海岸的采样坐标：E / W 取横坐标，S / N 取纵坐标（树 / 码头 / 浪花四处共用）。 */
private fun coastCoordAt(sea: WxSeaShape, t: Float): Float =
    if (sea.side == "E" || sea.side == "W") coastXAt(sea, t) else coastYAt(sea, t)

/**
 * 把归一化折线裁到多边形内（2026-12-26）：逐段求与多边形边的交点，保留中点落在多边形内的子段，
 * 相邻子段首尾相接时并成一条连续折线。给「河不画进海里」用，JVM 可测。
 */
internal fun wxMapClipPolylineToPolygon(points: List<WxPoint>, poly: List<WxPoint>): List<List<WxPoint>> {
    if (points.size < 2 || poly.size < 3) return emptyList()
    val out = ArrayList<List<WxPoint>>()
    var run = ArrayList<WxPoint>()
    fun flush() {
        if (run.size >= 2) out += ArrayList(run)
        run = ArrayList()
    }
    fun same(a: WxPoint, b: WxPoint): Boolean =
        kotlin.math.abs(a.x - b.x) < 1e-4f && kotlin.math.abs(a.y - b.y) < 1e-4f
    for (i in 0 until points.size - 1) {
        val a = points[i]
        val b = points[i + 1]
        val ts = ArrayList<Float>()
        ts += 0f
        ts += 1f
        for (j in poly.indices) {
            val p = poly[j]
            val q = poly[(j + 1) % poly.size]
            val rx = b.x - a.x
            val ry = b.y - a.y
            val sx = q.x - p.x
            val sy = q.y - p.y
            val den = rx * sy - ry * sx
            if (kotlin.math.abs(den) < 1e-9f) continue
            val qpx = p.x - a.x
            val qpy = p.y - a.y
            val t = (qpx * sy - qpy * sx) / den
            val u = (qpx * ry - qpy * rx) / den
            if (t > 1e-5f && t < 1f - 1e-5f && u in 0f..1f) ts += t
        }
        ts.sort()
        for (k in 0 until ts.size - 1) {
            val t0 = ts[k]
            val t1 = ts[k + 1]
            if (t1 - t0 < 1e-5f) continue
            val m = 0.5f * (t0 + t1)
            val mid = WxPoint(a.x + (b.x - a.x) * m, a.y + (b.y - a.y) * m)
            if (!WxMapCityMath.pointInPoly(mid.x, mid.y, poly)) continue
            val p0 = WxPoint(a.x + (b.x - a.x) * t0, a.y + (b.y - a.y) * t0)
            val p1 = WxPoint(a.x + (b.x - a.x) * t1, a.y + (b.y - a.y) * t1)
            if (run.isNotEmpty() && !same(run.last(), p0)) flush()
            if (run.isEmpty()) run.add(p0)
            run.add(p1)
        }
    }
    flush()
    return out
}

// ----------------------------------------------------------------------
// 路网
// ----------------------------------------------------------------------

private fun DrawScope.drawRoads(
    city: WxMapCity,
    cc: WxMapCityColors,
    roadMode: String = WxMapRoadMode.URBAN,
    /** 是否画主干道中心虚线：现代都市的路才有路面标线（十期，古代 / 西幻不画）。 */
    dash: Boolean = true,
    /** 纸面底色：远端路淡出时颜色收到它，不用透明度（透明度会让白芯先没、只剩灰框）。 */
    paper: Color = Color.White,
) {
    fun roadPath(r: WxRoadSeg) = Path().apply { moveTo(r.a.x, r.a.y); lineTo(r.b.x, r.b.y) }
    val coastPath = city.coastRoad?.let { polyPathWx(it) }
    // 路级 → 宽度（2026-12-26）：大道/大街最宽（带中心虚线）、路/街次之、巷/无名最窄。
    // 原先「镜花大道」这类路名贴的切缝按支路宽度画，名字和宽度对不上。
    fun caseW(r: WxRoadSeg): Float = when {
        r.major || r.level >= WxMapRoadLevels.AVENUE -> 19.5f
        r.level == WxMapRoadLevels.STREET -> 11.5f
        else -> 9f
    }
    fun fillW(r: WxRoadSeg): Float = when {
        r.major || r.level >= WxMapRoadLevels.AVENUE -> 15.8f
        r.level == WxMapRoadLevels.STREET -> 8.8f
        else -> 6.4f
    }
    // A 口径（2026-12-28，用户拍板）：里程越远越是对「换画法」而不是「调淡白路」——
    // far 0→1 时路宽连续收细到远景细线、白芯收没、路缘色过渡到比纸深一档的远路线色；
    // far=0 的城里段宽度 / 颜色与旧版完全一致。
    //   · 远路线色：路缘色向中心虚线色（同为"路"的暗/亮一档）过渡 60%，浅色纸上是深一档的灰、
    //     深色纸上是亮一档的米灰，两边都有对比；
    //   · alpha 只表示整体可见度（端点收笔 / 最远端），这里把颜色收到纸面，避免半透明叠画。
    val farTone = lerp(cc.roadCase, cc.roadDash.copy(alpha = 1f), 0.6f)
    fun farCaseW(r: WxRoadSeg): Float = when {
        r.major || r.level >= WxMapRoadLevels.AVENUE -> 3.6f
        r.level == WxMapRoadLevels.STREET -> 2.5f
        else -> 2.2f
    }
    fun visibility(c: Color, r: WxRoadSeg): Color = if (r.alpha >= 1f) c else lerp(c, paper, 1f - r.alpha)
    fun mix(a: Float, b: Float, t: Float): Float = a + (b - a) * t
    if (roadMode == WxMapRoadMode.TRAILS) {
        // 仙侠山道（2026-12-26）：土路窄一档、路缘更淡、不画中心虚线，和城市铺装路一眼能分开。
        fun caseT(r: WxRoadSeg): Float = when {
            r.major || r.level >= WxMapRoadLevels.AVENUE -> 10f
            r.level == WxMapRoadLevels.STREET -> 7f
            else -> 5.4f
        }
        fun fillT(r: WxRoadSeg): Float = when {
            r.major || r.level >= WxMapRoadLevels.AVENUE -> 7f
            r.level == WxMapRoadLevels.STREET -> 4.6f
            else -> 3.4f
        }
        // alpha 现在近处恒 1，仙侠土路的「出城渐淡」改由 far 折算，保持原来的淡路观感。
        fun trailA(r: WxRoadSeg): Float = r.alpha * (1f - 0.85f * r.far)
        for (r in city.roadSegs) drawPath(roadPath(r), cc.roadCase.a(trailA(r) * 0.9f), style = Stroke(caseT(r), cap = StrokeCap.Round))
        coastPath?.let { drawPath(it, cc.roadCase, style = Stroke(11f, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
        for (r in city.roadSegs) drawPath(roadPath(r), cc.roadFill.a(trailA(r)), style = Stroke(fillT(r), cap = StrokeCap.Round))
        coastPath?.let { drawPath(it, cc.roadFill, style = Stroke(8f, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
        return
    }
    // Pass 1：全部路缘描边（支路 / 主干道 / 滨海大道），交叉口融在一起。
    for (r in city.roadSegs) {
        val w = mix(caseW(r), farCaseW(r), r.far)
        val c = visibility(lerp(cc.roadCase, farTone, r.far), r)
        drawPath(roadPath(r), c, style = Stroke(w, cap = StrokeCap.Round))
    }
    coastPath?.let { drawPath(it, cc.roadCase, style = Stroke(21.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
    // Pass 2：全部路面（白芯随 far 收细，收没了就不画——远景只剩一条灰线）。
    for (r in city.roadSegs) {
        val w = mix(fillW(r), 0f, r.far)
        if (w < 0.6f) continue
        drawPath(roadPath(r), visibility(cc.roadFill, r), style = Stroke(w, cap = StrokeCap.Round))
    }
    coastPath?.let { drawPath(it, cc.roadFill, style = Stroke(17.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
    // Pass 3：主干道与滨海大道中心虚线（现代都市限定，古代 / 修仙 / 西幻的路没有标线）。
    if (dash) {
        val dashStroke = Stroke(1.15f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)))
        for (r in city.roadSegs) {
            if (r.alpha < 0.35f) continue
            // 远景细灰线上不画中心虚线（宽度都收细了，虚线会糊成一条）
            if (r.far > 0.25f) continue
            if (!r.major && r.level < WxMapRoadLevels.AVENUE) continue
            drawPath(roadPath(r), cc.roadDash.a(r.alpha), style = dashStroke)
        }
        coastPath?.let { drawPath(it, cc.roadDash, style = dashStroke) }
    }
}

// ----------------------------------------------------------------------
// 路名
// ----------------------------------------------------------------------

/**
 * 路名（2026-12-26 三改）：在世界像素层给坐标，但**画在屏幕空间**——字号固定 9sp，
 * 放大缩小时不再跟着变成大粗字；描边 1.1px + Light 字重，避免字形被描边撑胖。
 */
private fun DrawScope.drawRoadLabels(
    city: WxMapCity,
    cc: WxMapCityColors,
    textMeasurer: TextMeasurer,
    view: WxMapViewState,
) {
    val style = TextStyle(fontSize = 9.sp, fontWeight = FontWeight.Light)
    val halo = Stroke(1.1f, join = StrokeJoin.Round)
    for (rl in city.roadLabels) {
        val sx = view.offsetX + rl.x / WxMapWorld.W * size.width * view.scale
        val sy = view.offsetY + rl.y / WxMapWorld.H * size.height * view.scale
        if (sx < -60f || sy < -40f || sx > size.width + 60f || sy > size.height + 40f) continue
        val layout: TextLayoutResult = textMeasurer.measure(AnnotatedString(rl.name), style)
        withTransform({
            translate(sx, sy)
            rotate(rl.angle * 180f / PI.toFloat(), pivot = Offset.Zero)
        }) {
            val topLeft = Offset(-layout.size.width / 2f, -layout.size.height / 2f)
            drawText(layout, color = cc.labelHalo, topLeft = topLeft, drawStyle = halo)
            drawText(layout, color = cc.roadLabel, topLeft = topLeft)
        }
    }
}

// ----------------------------------------------------------------------
// 贴地装饰
// ----------------------------------------------------------------------

private fun DrawScope.drawDecal(d: WxGroundDecal, cc: WxMapCityColors, alpha: Float) {
    when (d.type) {
        WxGroundDecal.OPEN_PLAZA -> {
            val poly = WxMapCityMath.boxCorners(d.u, d.v, d.w, d.d, d.theta)
            drawPath(roundedPolyPath(poly, 14f), cc.paving.a(alpha))
        }
        WxGroundDecal.PARK_POND -> {
            val c = WxMapCityMath.warp(WxMapCityMath.fromLocal(WxPoint(d.u, d.v), d.theta))
            withTransform({ translate(c.x, c.y); rotate(d.theta * 180f / PI.toFloat(), pivot = Offset.Zero) }) {
                drawOval(
                    cc.seaShallow.a(alpha),
                    topLeft = Offset(-8f - d.ru * 0.72f, 6f - d.rv * 0.50f),
                    size = Size(d.ru * 1.44f, d.rv),
                )
                drawOval(
                    Color.White.copy(alpha = 0.65f * alpha),
                    topLeft = Offset(-8f - d.ru * 0.72f, 6f - d.rv * 0.50f),
                    size = Size(d.ru * 1.44f, d.rv),
                    style = Stroke(1.6f),
                )
                drawPath(
                    Path().apply {
                        moveTo(-d.ru * 1.1f, -d.rv * 0.45f)
                        quadraticBezierTo(0f, -d.rv * 0.12f, d.ru * 1.05f, d.rv * 0.55f)
                    },
                    Color(0xFFFFFCF4).copy(alpha = 0.88f * alpha),
                    style = Stroke(4.5f, cap = StrokeCap.Round),
                )
            }
        }
        WxGroundDecal.TRACK -> {
            val c = WxMapCityMath.warp(WxMapCityMath.fromLocal(WxPoint(d.u, d.v), d.theta))
            withTransform({ translate(c.x, c.y); rotate(d.theta * 180f / PI.toFloat(), pivot = Offset.Zero) }) {
                val r = min(d.w, d.d)
                drawRoundRect(Color(0xFFD68B78).a(alpha), Offset(-d.w / 2f, -d.d / 2f), Size(d.w, d.d), CornerRadius(r * 0.45f))
                drawRoundRect(Color(0xFF9CC687).a(alpha), Offset(-d.w * 0.36f, -d.d * 0.32f), Size(d.w * 0.72f, d.d * 0.64f), CornerRadius(r * 0.28f))
                drawRoundRect(
                    Color.White.copy(alpha = 0.6f * alpha),
                    Offset(-d.w * 0.43f, -d.d * 0.41f),
                    Size(d.w * 0.86f, d.d * 0.82f),
                    CornerRadius(r * 0.36f),
                    style = Stroke(1f),
                )
            }
        }
        WxGroundDecal.PARKING -> {
            val c = WxMapCityMath.warp(WxMapCityMath.fromLocal(WxPoint(d.u, d.v), d.theta))
            withTransform({ translate(c.x, c.y); rotate(d.theta * 180f / PI.toFloat(), pivot = Offset.Zero) }) {
                drawRect(Color(0xC6D2CCBE).a(alpha), Offset(-d.w / 2f, -d.d / 2f), Size(d.w, d.d))
                var px = -d.w * 0.42f
                while (px <= d.w * 0.42f) {
                    drawLine(Color.White.copy(alpha = 0.75f * alpha), Offset(px, -d.d * 0.45f), Offset(px, d.d * 0.45f), 1.1f)
                    px += 9f
                }
            }
        }
        WxGroundDecal.STATION_RAILS -> {
            val c = WxMapCityMath.warp(WxMapCityMath.fromLocal(WxPoint(d.u, d.v), d.theta))
            withTransform({ translate(c.x, c.y); rotate(d.theta * 180f / PI.toFloat(), pivot = Offset.Zero) }) {
                for (oy in floatArrayOf(-3f, 3f)) {
                    drawLine(Color(0xFF969086).a(alpha), Offset(-d.len / 2f, oy), Offset(d.len / 2f, oy), 1.8f)
                }
                var rx = -d.len * 0.48f
                while (rx <= d.len * 0.48f) {
                    drawLine(Color(0x8C9B9691).a(alpha), Offset(rx, -5f), Offset(rx, 5f), 1.1f)
                    rx += 6.5f
                }
            }
        }
        WxGroundDecal.CAFE_TABLES -> {
            val c = WxMapCityMath.warp(WxMapCityMath.fromLocal(WxPoint(d.u, d.v), d.theta))
            withTransform({ translate(c.x, c.y); rotate(d.theta * 180f / PI.toFloat(), pivot = Offset.Zero) }) {
                for (ox in floatArrayOf(-14f, 0f, 14f)) {
                    drawCircle(Color.White.a(alpha), 4f, Offset(ox, 0f))
                    drawCircle(Color(0xFFC9A882).a(alpha), 4f, Offset(ox, 0f), style = Stroke(1f))
                }
            }
        }
        // ---- 古代 / 修仙专属装饰（2026-12-26；十期加市集摊棚） ----
        WxGroundDecal.STALL_ROW -> {
            val c = WxMapCityMath.warp(WxMapCityMath.fromLocal(WxPoint(d.u, d.v), d.theta))
            withTransform({ translate(c.x, c.y); rotate(d.theta * 180f / PI.toFloat(), pivot = Offset.Zero) }) {
                // 一排小摊棚：棚布相间两色 + 白条纹 + 前沿摊台，读起来是赶集的摊子。
                var x = -d.len / 2f
                var i = 0
                while (x + 14f <= d.len / 2f) {
                    val canopy = if (i % 2 == 0) cc.bldgLeft else cc.bldgRight
                    drawRoundRect(canopy.a(alpha * 0.92f), Offset(x, -6f), Size(13f, 11f), CornerRadius(2f))
                    drawRect(Color.White.copy(alpha = 0.4f * alpha), Offset(x + 2.5f, -6f), Size(2.5f, 11f))
                    drawRect(cc.paving.a(alpha * 0.9f), Offset(x + 1f, 5f), Size(11f, 4f))
                    x += 17f
                    i++
                }
            }
        }
        WxGroundDecal.WALL_RING -> {
            val c = WxMapCityMath.warp(WxMapCityMath.fromLocal(WxPoint(d.u, d.v), d.theta))
            withTransform({ translate(c.x, c.y); rotate(d.theta * 180f / PI.toFloat(), pivot = Offset.Zero) }) {
                val r = min(6f, min(d.w, d.d) * 0.1f)
                // 墙基阴影在右下，墙体偏亮，读起来像一圈围合的院墙。
                drawRoundRect(
                    Color.Black.copy(alpha = 0.10f * alpha),
                    Offset(-d.w / 2f + 2.5f, -d.d / 2f + 2.5f),
                    Size(d.w, d.d),
                    CornerRadius(r),
                    style = Stroke(2.2f),
                )
                drawRoundRect(
                    cc.bldgLeft.a(alpha * 0.95f),
                    Offset(-d.w / 2f, -d.d / 2f),
                    Size(d.w, d.d),
                    CornerRadius(r),
                    style = Stroke(2.2f),
                )
            }
        }
        WxGroundDecal.ROCK_FACE -> {
            val c = WxMapCityMath.warp(WxMapCityMath.fromLocal(WxPoint(d.u, d.v), d.theta))
            withTransform({ translate(c.x, c.y); rotate(d.theta * 180f / PI.toFloat(), pivot = Offset.Zero) }) {
                // 三块叠起来的石壁：深→浅，顶上一块亮面。
                drawOval(cc.bldgRight.a(alpha), Offset(-d.w / 2f, -d.d * 0.20f), Size(d.w, d.d * 1.10f))
                drawOval(cc.bldgLeft.a(alpha * 0.90f), Offset(-d.w * 0.38f, -d.d * 0.05f), Size(d.w * 0.62f, d.d * 0.80f))
                drawOval(cc.bldgTop.a(alpha * 0.50f), Offset(-d.w * 0.10f, -d.d * 0.25f), Size(d.w * 0.45f, d.d * 0.50f))
            }
        }
        WxGroundDecal.RAISED_STAGE -> {
            val c = WxMapCityMath.warp(WxMapCityMath.fromLocal(WxPoint(d.u, d.v), d.theta))
            withTransform({ translate(c.x, c.y); rotate(d.theta * 180f / PI.toFloat(), pivot = Offset.Zero) }) {
                drawRect(Color.Black.copy(alpha = 0.12f * alpha), Offset(-d.w / 2f + 3f, -d.d / 2f + 3f), Size(d.w, d.d))
                drawRect(cc.paving.a(alpha), Offset(-d.w / 2f, -d.d / 2f), Size(d.w, d.d))
                drawRect(
                    cc.bldgRight.a(alpha * 0.35f),
                    Offset(-d.w / 2f, -d.d / 2f),
                    Size(d.w, d.d),
                    style = Stroke(1.8f),
                )
                // 前沿台阶。
                drawLine(
                    Color.White.copy(alpha = 0.50f * alpha),
                    Offset(-d.w * 0.18f, d.d * 0.5f),
                    Offset(d.w * 0.18f, d.d * 0.5f),
                    2f,
                )
            }
        }
        WxGroundDecal.FURNACE -> {
            val c = WxMapCityMath.warp(WxMapCityMath.fromLocal(WxPoint(d.u, d.v), d.theta))
            withTransform({ translate(c.x, c.y); rotate(d.theta * 180f / PI.toFloat(), pivot = Offset.Zero) }) {
                val r = min(d.w, d.d) / 2f
                drawCircle(Color(0xFFFFB84D).copy(alpha = 0.22f * alpha), r * 1.6f, Offset.Zero)
                drawCircle(Color(0xFF8A6A4A).a(alpha), r, Offset.Zero)
                drawCircle(Color(0xFFFFD98A).a(alpha), r * 0.55f, Offset.Zero)
                drawCircle(cc.bldgTop.a(alpha), r * 0.30f, Offset(0f, -r * 0.45f))
            }
        }
    }
}

// ----------------------------------------------------------------------
// 树 / 2.5D 楼体
// ----------------------------------------------------------------------

private fun DrawScope.drawTree(t: WxTree, cc: WxMapCityColors, alpha: Float) {
    val r = t.r
    val x = t.x
    val y = t.y
    drawOval(cc.shadow.a(alpha), Offset(x + r * 0.35f - r * 0.95f, y + r * 0.25f - r * 0.62f), Size(r * 1.9f, r * 1.24f))
    drawRect(cc.treeTrunk.a(alpha), Offset(x - 1.5f, y - r * 0.55f), Size(3f, r * 0.78f))
    drawCircle(cc.treeFill[t.variant.mod(cc.treeFill.size)].a(alpha), r, Offset(x, y - r * 0.88f))
    drawCircle(Color.White.copy(alpha = 0.18f * alpha), r * 0.48f, Offset(x - r * 0.28f, y - r * 1.15f))
}

// 刚体楼四角 → 世界像素的数学在 core（WxMapCityMath.boxCorners）：渲染与园区内收敛共用一份，
// 见那里 2026-12-27 的口径注释（中心过 warp、四角刚性摆放，楼永远方正）。

private fun DrawScope.drawBox25D(
    b: WxBoxProp,
    cc: WxMapCityColors,
    alpha: Float,
    detail: Boolean,
    /** 主题屋顶画法：现代平顶 / 青瓦双坡 / 砖红双坡。玻璃楼与非普通楼体不受影响。 */
    roofStyle: String = WxMapRoofStyle.MODERN,
) {
    val pts = WxMapCityMath.boxCorners(b.u, b.v, b.w, b.d, b.theta).map { Offset(it.x, it.y) }
    val h = b.h
    // 台基（十期）：脚下先铺一圈露出地面的基座，大殿 / 讲堂有体量感；楼体投影随后压上来。
    if (b.plinth) {
        val pBase = WxMapCityMath.boxCorners(b.u, b.v, b.w + 9f, b.d + 9f, b.theta).map { Offset(it.x, it.y) }
        val pTop = pBase.map { Offset(it.x, it.y - 4.5f) }
        fillPoly(pBase, cc.shadow.a(alpha))
        fillPoly(pTop, cc.paving.a(alpha * 0.95f))
        strokePoly(pTop, Color.Black.copy(alpha = 0.14f * alpha), 1f)
        fillPoly(pTop.map { Offset(it.x + 3f, it.y + 2.5f) }, cc.paving.a(alpha * 0.85f))
    }
    val shX = h * 0.44f
    val shY = h * 0.26f
    fillPoly(pts.map { Offset(it.x + shX, it.y + shY) }, cc.shadow.a(alpha))

    val top = pts.map { Offset(it.x, it.y - h) }
    val glass = b.style == WxBoxProp.STYLE_GLASS
    val col = b.accent.colors(cc, glass)

    // 只画朝向观者的两个立面（屏幕下半面的边）。
    for (i in 0 until 4) {
        val p1 = pts[i]
        val p2 = pts[(i + 1) % 4]
        val t1 = top[i]
        val t2 = top[(i + 1) % 4]
        val outNy = -(p2.x - p1.x)
        if (outNy > 0.5f) {
            val outNx = p2.y - p1.y
            fillPoly(listOf(p1, p2, t2, t1), (if (outNx < 0f) col.left else col.right).a(alpha))
            if (detail && h >= 12f) {
                val edgeLen = hypot(p2.x - p1.x, p2.y - p1.y)
                val floors = (h / 7.5f).toInt().coerceIn(1, 7)
                val cols = max(1, (edgeLen / 9.5f).toInt())
                val lineColor = (if (glass) cc.glassLine else cc.windowLine).a(alpha)
                val strokeWidth = if (glass) 1.25f else 1.05f
                if (glass) {
                    // 玻璃楼改竖条幕墙（十期）：竖向玻璃肋沿楼高拉通，比一层一条横梁更像幕墙。
                    val mullions = max(2, (edgeLen / 14f).toInt())
                    for (c in 0 until mullions) {
                        val u0 = (c + 0.5f) / mullions
                        drawLine(
                            lineColor,
                            Offset(p1.x + (p2.x - p1.x) * u0, p1.y + (p2.y - p1.y) * u0),
                            Offset(p1.x + (p2.x - p1.x) * u0, p1.y - h + (p2.y - p1.y) * u0),
                            strokeWidth,
                        )
                    }
                } else {
                    for (f in 1..floors) {
                        val fy = (f / (floors + 0.6f)) * h
                        for (c in 0 until cols) {
                            val u0 = (c + 0.22f) / cols
                            val u1 = (c + 0.78f) / cols
                            drawLine(
                                lineColor,
                                Offset(p1.x + (p2.x - p1.x) * u0, p1.y - fy + (p2.y - p1.y) * u0),
                                Offset(p1.x + (p2.x - p1.x) * u1, p1.y - fy + (p2.y - p1.y) * u1),
                                strokeWidth,
                            )
                        }
                    }
                }
            }
        }
    }

    val centerTop = WxMapCityMath.warp(WxMapCityMath.fromLocal(WxPoint(b.u, b.v), b.theta))
    val center = Offset(centerTop.x, centerTop.y - h)

    val pitched = b.style == WxBoxProp.STYLE_VILLA ||
        (roofStyle != WxMapRoofStyle.MODERN && b.style == WxBoxProp.STYLE_NORMAL)
    if (pitched) {
        // 坡屋顶：屋脊默认沿 u 方向（roofAxis = 1 转 90°，十期破千楼一面），两坡一明一暗。
        // 现代主题的宅院沿用暖褐瓦；古代 / 修仙 / 西幻按 roofColor（大殿朱红 / 琉璃）或色板楼顶色画。
        val base = when {
            b.roofColor != null -> Color(b.roofColor)
            roofStyle == WxMapRoofStyle.MODERN -> Color(0xFFB88B6A)
            else -> col.top
        }
        fun pitchedRoof(topPts: List<Offset>, axis: Int, scaleBack: Float, baseColor: Color) {
            val rh = min(15f * scaleBack, min(b.w, b.d) * scaleBack * 0.38f)
            val mA: Offset
            val mB: Offset
            if (axis == 1) {
                mA = Offset((topPts[0].x + topPts[1].x) * 0.5f, (topPts[0].y + topPts[1].y) * 0.5f - rh)
                mB = Offset((topPts[3].x + topPts[2].x) * 0.5f, (topPts[3].y + topPts[2].y) * 0.5f - rh)
            } else {
                mA = Offset((topPts[0].x + topPts[3].x) * 0.5f, (topPts[0].y + topPts[3].y) * 0.5f - rh)
                mB = Offset((topPts[1].x + topPts[2].x) * 0.5f, (topPts[1].y + topPts[2].y) * 0.5f - rh)
            }
            // 先铺屋顶底色，再压两坡明暗（一明一暗）、檐口描边、屋脊亮线。
            fillPoly(topPts, baseColor.a(alpha))
            if (axis == 1) {
                fillPoly(listOf(topPts[0], topPts[3], mB, mA), Color.White.copy(alpha = 0.14f * alpha))
                fillPoly(listOf(topPts[1], topPts[2], mB, mA), Color.Black.copy(alpha = 0.14f * alpha))
            } else {
                fillPoly(listOf(topPts[0], topPts[1], mB, mA), Color.White.copy(alpha = 0.14f * alpha))
                fillPoly(listOf(topPts[3], topPts[2], mB, mA), Color.Black.copy(alpha = 0.14f * alpha))
            }
            strokePoly(topPts, Color.Black.copy(alpha = 0.16f * alpha), 1.1f)
            drawLine(Color.White.copy(alpha = 0.5f * alpha), mA, mB, 1.5f * scaleBack)
        }
        pitchedRoof(top, b.roofAxis, 1f, base)
        // 重檐（十期）：屋顶上方再叠一层缩小版坡顶——大殿 / 楼阁的体量感。
        if (b.roofTier) {
            val tierTop = WxMapCityMath.boxCorners(b.u, b.v, b.w * 0.62f, b.d * 0.62f, b.theta).map { Offset(it.x, it.y - h - 6f) }
            pitchedRoof(tierTop, b.roofAxis, 0.72f, base)
        }
    } else {
        fillPoly(top, col.top.a(alpha))
        strokePoly(top, Color.White.copy(alpha = 0.72f * alpha), 1.15f)
        val inner = top.map { Offset(center.x + (it.x - center.x) * 0.82f, center.y + (it.y - center.y) * 0.82f) }
        fillPoly(inner, Color.Black.copy(alpha = 0.055f * alpha))
    }

    when (b.roof) {
        WxBoxProp.ROOF_HOSPITAL -> {
            drawCircle(Color(0xFFDC5C5C).a(alpha), 11.5f, center)
            drawRect(Color.White.a(alpha), Offset(center.x - 6.5f, center.y - 2.1f), Size(13f, 4.2f))
            drawRect(Color.White.a(alpha), Offset(center.x - 2.1f, center.y - 6.5f), Size(4.2f, 13f))
        }
        WxBoxProp.ROOF_SKYLIGHT -> {
            val sk = WxMapCityMath.boxCorners(b.u, b.v, b.w * 0.52f, b.d * 0.44f, b.theta).map { Offset(it.x, it.y - h) }
            fillPoly(sk, Color(0xD99BD0EA).a(alpha))
            strokePoly(sk, Color.White.copy(alpha = 0.8f * alpha), 1f)
        }
        WxBoxProp.ROOF_AWNING -> {
            val aw = WxMapCityMath.boxCorners(b.u, b.v + b.d * 0.5f + 3.5f, b.w * 0.88f, 7f, b.theta).map { Offset(it.x, it.y - h * 0.35f) }
            fillPoly(aw, Color(0xFFE07A5F).a(alpha))
        }
    }
}

/** 一个绘制项：按脚底 y 从北到南排序，近处盖远处。 */
private class QueueItem(val baseY: Float, val box: WxBoxProp?, val tree: WxTree?, val alpha: Float)

private fun DrawScope.drawPropsQueue(
    city: WxMapCity,
    cc: WxMapCityColors,
    dimmed: Set<String>,
    zoom: Float,
    roofStyle: String = WxMapRoofStyle.MODERN,
) {
    val queue = ArrayList<QueueItem>()
    for (t in city.trees) queue += QueueItem(t.y, null, t, 0.94f)
    for (blk in city.parcels) {
        val props = city.props[blk.placeName] ?: continue
        val a = dimAlpha(blk.placeName, dimmed)
        for (t in props.trees) queue += QueueItem(t.y, null, t, a)
        for (b in props.boxes) queue += QueueItem(b.baseY, b, null, a)
    }
    queue.sortBy { it.baseY }
    // 远景（缩放 < 1.0×）不画窗格细节：楼还是楼，只是省掉看不清的线。
    val detail = zoom >= 1f
    for (it in queue) {
        val b = it.box
        if (b != null) drawBox25D(b, cc, it.alpha, detail, roofStyle) else it.tree?.let { t -> drawTree(t, cc, it.alpha) }
    }
}
