package app.tellev.core.wechat.map

import app.tellev.core.wechat.WxTerrain
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 底图辅助几何（设计纪要 §14）：全部纯函数、归一化 0..1 画布空间、无第三方依赖——
 * 图钉兜底（铺开 / 补位 / 推开）、河候选、地貌形状、占地。街区 / 路网 / 楼体九期起在 [WxMapCityMath]。
 * 随机一律由调用方传入 `Random(wxMapSeed(mapId, 要素序号))`，保证同图两次布局完全一致。
 */
internal object WxMapLayoutMath {

    // ------------------------------------------------------------------
    // 基础度量
    // ------------------------------------------------------------------

    fun dist(ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = ax - bx
        val dy = ay - by
        return sqrt(dx * dx + dy * dy)
    }

    fun dist(a: WxPoint, b: WxPoint): Float = dist(a.x, a.y, b.x, b.y)

    /** 画布边距内的合法坐标（§14.2：越界夹回 MARGIN..1-MARGIN）。 */
    fun clampMargin(v: Float): Float = v.coerceIn(WxMapRules.MARGIN, 1f - WxMapRules.MARGIN)

    /**
     * 从 [from] 沿 [angle] 方向（标准化空间弧度）的射线，与边距 [margin] 的内框
     * `[margin, 1-margin]²` 的交点——雾团锚点贴边用，保证落点必在内框边框上。
     * [from] 先钳进内框（留极小余量），从框外 / 边线上出发也有唯一交点。
     */
    fun rayToCanvasBorder(from: WxPoint, angle: Float, margin: Float): WxPoint {
        val lo = margin
        val hi = 1f - margin
        val eps = 1e-4f
        val ox = from.x.coerceIn(lo + eps, hi - eps)
        val oy = from.y.coerceIn(lo + eps, hi - eps)
        val dx = cos(angle)
        val dy = sin(angle)
        var t = Float.MAX_VALUE
        if (dx > 1e-6f) t = minOf(t, (hi - ox) / dx) else if (dx < -1e-6f) t = minOf(t, (lo - ox) / dx)
        if (dy > 1e-6f) t = minOf(t, (hi - oy) / dy) else if (dy < -1e-6f) t = minOf(t, (lo - oy) / dy)
        if (t == Float.MAX_VALUE) return WxPoint(ox, oy)
        return WxPoint(
            (ox + dx * t).coerceIn(lo, hi),
            (oy + dy * t).coerceIn(lo, hi),
        )
    }

    /** 点到线段的最小距。 */
    fun segDist(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        if (len2 <= 1e-12f) return dist(px, py, ax, ay)
        var t = ((px - ax) * dx + (py - ay) * dy) / len2
        t = t.coerceIn(0f, 1f)
        return dist(px, py, ax + dx * t, ay + dy * t)
    }

    /** 点到折线的最小距。 */
    fun polylineDist(px: Float, py: Float, points: List<WxPoint>): Float {
        if (points.isEmpty()) return Float.MAX_VALUE
        if (points.size == 1) return dist(px, py, points[0].x, points[0].y)
        var best = Float.MAX_VALUE
        for (i in 0 until points.size - 1) {
            val d = segDist(px, py, points[i].x, points[i].y, points[i + 1].x, points[i + 1].y)
            if (d < best) best = d
        }
        return best
    }

    // ------------------------------------------------------------------
    // 兜底布局：种子网格 + 抖动 / 空白补位
    // ------------------------------------------------------------------

    /** 确定性自动布局（整图兜底，§14.2）：网格排开 + 种子抖动，互不重叠。 */
    fun autoLayout(count: Int, seed: Int): List<WxPoint> {
        if (count <= 0) return emptyList()
        val rnd = Random(seed)
        val cols = ceil(sqrt(count.toDouble())).toInt().coerceAtLeast(1)
        val rows = ((count + cols - 1) / cols).coerceAtLeast(1)
        val out = mutableListOf<WxPoint>()
        for (i in 0 until count) {
            val col = i % cols
            val row = i / cols
            val x = if (cols == 1) 0.5f else lerp(0.16f, 0.84f, col.toFloat() / (cols - 1))
            val y = if (rows == 1) 0.5f else lerp(0.16f, 0.84f, row.toFloat() / (rows - 1))
            out += WxPoint(
                (x + (rnd.nextFloat() - 0.5f) * 0.06f).coerceIn(0.05f, 0.95f),
                (y + (rnd.nextFloat() - 0.5f) * 0.06f).coerceIn(0.05f, 0.95f),
            )
        }
        return out
    }

    /**
     * 在 [occupied] 的空白处找一个补位点（缺坐标局部兜底）：按固定扫描次序取第一个
     * 距所有已有点 ≥ [minDist] 的候选格；都不够远就取最优点再按 [rnd] 微抖。
     */
    fun findFreeSpot(occupied: List<WxPoint>, rnd: Random, minDist: Float): WxPoint {
        var best = WxPoint(0.5f, 0.5f)
        var bestD = -1f
        for (r in 0 until 9) {
            for (c in 0 until 9) {
                val x = lerp(0.08f, 0.92f, c / 8f)
                val y = lerp(0.08f, 0.92f, r / 8f)
                val d = occupied.minOfOrNull { dist(x, y, it.x, it.y) } ?: Float.MAX_VALUE
                if (d >= minDist) return WxPoint(x, y)
                if (d > bestD) {
                    bestD = d
                    best = WxPoint(x, y)
                }
            }
        }
        return WxPoint(
            (best.x + (rnd.nextFloat() - 0.5f) * 0.1f).coerceIn(0.05f, 0.95f),
            (best.y + (rnd.nextFloat() - 0.5f) * 0.1f).coerceIn(0.05f, 0.95f),
        )
    }

    // ------------------------------------------------------------------
    // 环境：河 / 片区外形
    // ------------------------------------------------------------------

    /** 河候选（§14.4）：横向 / 纵向 / 斜向的贝塞尔带中心线，形状由 [seed] 决定；合法性由调用方按图钉避让过滤。 */
    fun riverCandidates(seed: Int): List<List<WxPoint>> {
        val rnd = Random(seed)
        val out = mutableListOf<List<WxPoint>>()
        for (v in floatArrayOf(0.16f, 0.3f, 0.44f, 0.58f, 0.72f, 0.86f)) {
            val bend1 = (rnd.nextFloat() - 0.5f) * 0.22f
            val bend2 = (rnd.nextFloat() - 0.5f) * 0.22f
            val drift = (rnd.nextFloat() - 0.5f) * 0.12f
            // 横向：自左向右的浅弯带。
            out += cubicBezier(
                WxPoint(-0.06f, v),
                WxPoint(0.33f, v + bend1),
                WxPoint(0.66f, v + bend2),
                WxPoint(1.06f, v + drift),
            )
            // 纵向：自上向下的浅弯带。
            out += cubicBezier(
                WxPoint(v, -0.06f),
                WxPoint(v + bend1, 0.33f),
                WxPoint(v + bend2, 0.66f),
                WxPoint(v + drift, 1.06f),
            )
        }
        // 斜向：两个对角方向各三条。
        for (k in 0 until 3) {
            val off = (rnd.nextFloat() - 0.5f) * 0.3f
            val bend = (rnd.nextFloat() - 0.5f) * 0.18f
            out += cubicBezier(
                WxPoint(-0.06f, 0.15f + off),
                WxPoint(0.35f, 0.4f + off + bend),
                WxPoint(0.65f, 0.6f + off + bend),
                WxPoint(1.06f, 0.85f + off),
            )
            out += cubicBezier(
                WxPoint(-0.06f, 0.85f + off),
                WxPoint(0.35f, 0.6f + off + bend),
                WxPoint(0.65f, 0.4f + off + bend),
                WxPoint(1.06f, 0.15f + off),
            )
        }
        return out
    }

    private fun cubicBezier(p0: WxPoint, p1: WxPoint, p2: WxPoint, p3: WxPoint, samples: Int = 32): List<WxPoint> {
        val out = mutableListOf<WxPoint>()
        for (i in 0..samples) {
            val t = i.toFloat() / samples
            val mt = 1f - t
            val w0 = mt * mt * mt
            val w1 = 3f * mt * mt * t
            val w2 = 3f * mt * t * t
            val w3 = t * t * t
            out += WxPoint(p0.x * w0 + p1.x * w1 + p2.x * w2 + p3.x * w3, p0.y * w0 + p1.y * w1 + p2.y * w2 + p3.y * w3)
        }
        return out
    }

    // ------------------------------------------------------------------
    // 等比铺开（V7 §4.1）
    // ------------------------------------------------------------------

    /**
     * 等比铺开：把点集包围盒**按同一个比例**缩放后居中塞进 `[lo, hi]`（V7 §4.1，不变形）。
     * 空集返回空；单点 / 零跨度 → 落到区间中心。长轴决定倍率，短轴跟随同一个倍率。
     */
    fun uniformSpread(
        points: List<WxPoint>,
        lo: Float = WxMapRules.SPREAD_MIN,
        hi: Float = WxMapRules.SPREAD_MAX,
    ): List<WxPoint> {
        if (points.isEmpty()) return emptyList()
        val minX = points.minOf { it.x }
        val maxX = points.maxOf { it.x }
        val minY = points.minOf { it.y }
        val maxY = points.maxOf { it.y }
        val span = maxOf(maxX - minX, maxY - minY)
        val middle = (lo + hi) / 2f
        if (span < 1e-5f) return points.map { WxPoint(middle, middle) }
        val scale = (hi - lo) / span
        val midX = (minX + maxX) / 2f
        val midY = (minY + maxY) / 2f
        return points.map { p ->
            WxPoint(middle + (p.x - midX) * scale, middle + (p.y - midY) * scale)
        }
    }

    /** 多边形质心（点列平均）：片区落位 / 主干道端点共用。 */
    fun polygonCentroid(points: List<WxPoint>): WxPoint {
        if (points.isEmpty()) return WxPoint(0.5f, 0.5f)
        return WxPoint(points.map { it.x }.average().toFloat(), points.map { it.y }.average().toFloat())
    }

    // ------------------------------------------------------------------
    // 地理要素：地貌（V7 §4.4）/ 占地（V7 §4.5）/ 距离（V7 §4.6）
    // ------------------------------------------------------------------

    /** 地貌靠的主轴：斜方向归到上下边（NE/NW → N，SE/SW → S）。 */
    fun terrainAxis(side: String): String = when (WxMapDirection.normalize(side, allowCenter = false)) {
        WxMapDirection.N, WxMapDirection.NE, WxMapDirection.NW -> WxMapDirection.N
        WxMapDirection.S, WxMapDirection.SE, WxMapDirection.SW -> WxMapDirection.S
        WxMapDirection.W -> WxMapDirection.W
        else -> WxMapDirection.E
    }

    /**
     * 地貌几何（V7 §4.4）：按 type + side 生成可直接绘制的形状；会碰到图钉包围盒（0.04 缓冲）
     * 就返回 null（跳过这条地貌，不报错）。
     * - sea：沿海岸带多边形（外缘贴边、内缘随种子起伏），深度目标 0.10~0.18，放不下时取可用的最浅（≥ 0.06）；
     * - river：横穿画布的贝塞尔带中心线，宽 0.03~0.05；
     * - mountain：靠边 3~5 个三角山脊的折线（只画线）；
     * - forest：靠边的一小片树点阵。
     * [width] 语义按类型：sea = 带宽，river = 河宽，forest = 树点半径，mountain = 0。
     */
    fun terrainShape(terrain: WxTerrain, pins: List<WxPoint>, seed: Int): WxTerrainShape? {
        val side = terrain.side.ifBlank { defaultTerrainSide(terrain.type) }
        val rnd = Random(seed)
        return when (terrain.type) {
            "sea" -> seaShape(side, pins, rnd)
            "river" -> riverShape(side, pins, rnd)
            "mountain" -> mountainShape(side, pins, rnd)
            "forest" -> forestShape(side, pins, rnd)
            else -> null
        }
    }

    private fun defaultTerrainSide(type: String): String = when (type) {
        "river", "mountain" -> WxMapDirection.N
        "forest" -> WxMapDirection.W
        else -> WxMapDirection.E
    }

    /** 该侧从画布边缘到图钉包围盒之间可用多深（已扣 0.04 缓冲）；无图钉按整条画布算。 */
    private fun bandAvailable(axis: String, pins: List<WxPoint>): Float {
        if (pins.isEmpty()) return 1f
        val buffer = WxMapRules.TERRAIN_PLACE_BUFFER
        return when (axis) {
            WxMapDirection.N -> pins.minOf { it.y } - buffer
            WxMapDirection.S -> 1f - pins.maxOf { it.y } - buffer
            WxMapDirection.W -> pins.minOf { it.x } - buffer
            else -> 1f - pins.maxOf { it.x } - buffer
        }
    }

    private fun seaShape(side: String, pins: List<WxPoint>, rnd: Random): WxTerrainShape? {
        val axis = terrainAxis(side)
        val depth = minOf(0.10f + rnd.nextFloat() * 0.08f, bandAvailable(axis, pins))
        if (depth < 0.06f) return null
        val samples = 9
        val inner = ArrayList<WxPoint>(samples + 1)
        for (i in 0..samples) {
            val t = lerp(-0.02f, 1.02f, i.toFloat() / samples)
            val wobble = (rnd.nextFloat() - 0.5f) * 0.02f
            inner += when (axis) {
                WxMapDirection.N -> WxPoint(t, depth + wobble)
                WxMapDirection.S -> WxPoint(t, 1f - depth - wobble)
                WxMapDirection.W -> WxPoint(depth + wobble, t)
                else -> WxPoint(1f - depth - wobble, t)
            }
        }
        val corners = when (axis) {
            WxMapDirection.N -> listOf(WxPoint(1.02f, -0.02f), WxPoint(-0.02f, -0.02f))
            WxMapDirection.S -> listOf(WxPoint(-0.02f, 1.02f), WxPoint(1.02f, 1.02f))
            WxMapDirection.W -> listOf(WxPoint(-0.02f, -0.02f), WxPoint(-0.02f, 1.02f))
            else -> listOf(WxPoint(1.02f, 1.02f), WxPoint(1.02f, -0.02f))
        }
        return WxTerrainShape("sea", axis, inner + corners, width = depth)
    }

    private fun riverShape(side: String, pins: List<WxPoint>, rnd: Random): WxTerrainShape? {
        val axis = terrainAxis(side)
        val width = 0.03f + rnd.nextFloat() * 0.02f
        val vertical = axis == WxMapDirection.N || axis == WxMapDirection.S
        // 河道默认靠中带（0.35~0.65），被图钉挡住时再左右挪两档。
        val lane = 0.35f + rnd.nextFloat() * 0.30f
        val bend1 = (rnd.nextFloat() - 0.5f) * 0.22f
        val bend2 = (rnd.nextFloat() - 0.5f) * 0.22f
        val jitter = rnd.nextFloat() * (2f * Math.PI).toFloat()
        for (attempt in 0 until 3) {
            val off = if (attempt == 0) 0f else kotlin.math.cos(jitter + attempt * 2.1f) * 0.10f
            val points = if (vertical) {
                cubicBezier(
                    WxPoint(lane + off, -0.06f),
                    WxPoint(lane + off + bend1, 0.33f),
                    WxPoint(lane + off + bend2, 0.66f),
                    WxPoint(lane + off + (bend1 - bend2) * 0.5f, 1.06f),
                )
            } else {
                cubicBezier(
                    WxPoint(-0.06f, lane + off),
                    WxPoint(0.33f, lane + off + bend1),
                    WxPoint(0.66f, lane + off + bend2),
                    WxPoint(1.06f, lane + off + (bend1 - bend2) * 0.5f),
                )
            }
            val clear = pins.all {
                polylineDist(it.x, it.y, points) >= WxMapRules.TERRAIN_PLACE_BUFFER + width / 2f
            }
            if (clear) return WxTerrainShape("river", axis, points, width)
        }
        return null
    }

    private fun mountainShape(side: String, pins: List<WxPoint>, rnd: Random): WxTerrainShape? {
        val axis = terrainAxis(side)
        val peaks = 3 + rnd.nextInt(3)
        val depth = 0.02f + rnd.nextFloat() * 0.03f
        val points = ArrayList<WxPoint>(peaks * 2 + 1)
        for (k in 0..peaks * 2) {
            val t = lerp(-0.02f, 1.02f, k.toFloat() / (peaks * 2))
            val rise = if (k % 2 == 0) 0f else depth * (0.7f + rnd.nextFloat() * 0.7f)
            val base = 0.02f
            points += when (axis) {
                WxMapDirection.N -> WxPoint(t, base + rise)
                WxMapDirection.S -> WxPoint(t, 1f - base - rise)
                WxMapDirection.W -> WxPoint(base + rise, t)
                else -> WxPoint(1f - base - rise, t)
            }
        }
        if (pins.any { polylineDist(it.x, it.y, points) < WxMapRules.TERRAIN_PLACE_BUFFER }) return null
        return WxTerrainShape("mountain", axis, points, width = 0f)
    }

    private fun forestShape(side: String, pins: List<WxPoint>, rnd: Random): WxTerrainShape? {
        val axis = terrainAxis(side)
        val dots = ArrayList<WxPoint>(10)
        for (k in 0 until 10) {
            val t = lerp(0.05f, 0.95f, k / 9f)
            val inset = 0.03f + rnd.nextFloat() * 0.10f
            val dot = when (axis) {
                WxMapDirection.N -> WxPoint(t, inset)
                WxMapDirection.S -> WxPoint(t, 1f - inset)
                WxMapDirection.W -> WxPoint(inset, t)
                else -> WxPoint(1f - inset, t)
            }
            if (pins.all { dist(it, dot) >= WxMapRules.TERRAIN_PLACE_BUFFER + 0.01f }) dots += dot
        }
        if (dots.size < 3) return null
        return WxTerrainShape("forest", axis, dots, width = 0.008f)
    }

    private val YARD_TYPES = setOf("apartment", "house", "courtyard", "inn", "hotel", "school", "temple")
    private val BLOCK_TYPES = setOf("market", "hospital", "station", "sect", "arena", "work", "cinema", "gym", "yamen")

    /** 占地几何（V7 §4.5）：size + type → 半宽半高；上限 = 最近邻图钉距离 × 0.42。 */
    fun footprint(placeName: String, type: String, size: String, center: WxPoint, nearest: Float): WxFootprint {
        val base = when (WxMapPlaceSizes.of(size, type)) {
            WxMapPlaceSizes.S -> WxMapRules.FOOTPRINT_S
            WxMapPlaceSizes.L -> WxMapRules.FOOTPRINT_L
            else -> WxMapRules.FOOTPRINT_M
        }
        val cap = nearest * WxMapRules.FOOTPRINT_NEIGHBOR_CAP
        val half = minOf(base, cap).coerceAtLeast(0.008f)
        val normType = WxMapPlaceTypes.normalize(type)
        val (rawW, rawH, shape) = when {
            normType == "park" -> Triple(half, half, WxFootprint.SHAPE_BLOB)
            normType in YARD_TYPES -> Triple(half, half * 0.82f, WxFootprint.SHAPE_YARD)
            normType in BLOCK_TYPES -> Triple(half * 1.15f, half * 0.9f, WxFootprint.SHAPE_BLOCK)
            else -> Triple(half * 0.72f, half * 0.72f, WxFootprint.SHAPE_DOT)
        }
        // 形状的横纵比例算完后统一再按上限收一次：任何一边都不许超过「最近邻 × 0.42」。
        val maxDim = maxOf(rawW, rawH)
        val k = if (maxDim > cap) cap / maxDim else 1f
        return WxFootprint(placeName, center, rawW * k, rawH * k, shape)
    }

    /** 两地点的真实距离（米）：归一化欧氏距离 × scale 的米/单位（V7 §4.6，示意图）。 */
    fun normDistanceMeters(a: WxPoint, b: WxPoint, scale: String): Float =
        dist(a, b) * WxMapScale.metersPerUnit(scale)

    /** 步行分钟（4.5 km/h = 75 米/分钟，向上取整；至少 1 分钟）。 */
    fun walkingMinutes(meters: Float): Int = ceil(meters / 75f).toInt().coerceAtLeast(1)

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}
