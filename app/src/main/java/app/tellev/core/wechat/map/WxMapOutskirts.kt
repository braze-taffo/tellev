package app.tellev.core.wechat.map

import kotlin.math.sin

/**
 * 郊区肌理（V8 §4B.5）：世界矩形 [-m, 1+m] 内、内容区 [0,1] 外的装饰格子——
 * 路网外的稀树 / 树丛 / 田块，越靠外越空，最后化进雾里（drawCityBaseMap 的最底层）。
 * 九期起有城市时内容区里陆地外的格子也要（陆地只占居中一块），由 [includeContent] 放出来。
 * 2026-12-27 山林带：另叠一层程序化地形（[wxMapMeadowPeaks] / [wxMapRidgePeaks]）——
 * 少量成簇的绿斑 + 少数几座峰体，不依赖 AI 给地貌。首版按格子分档铺绿（阈值 0.52 覆盖
 * 46% 的郊区、整圈绿色包围 + 一排排同款三角）被用户否决，改为「只挑局部峰、绝不铺满」。
 */
internal enum class WxOutskirtsKind { NONE, TREE, GROVE, FIELD }

/** 草地锚点：地面噪声局部峰 ≥ 此值入选（封顶 [WX_MAP_MEADOW_MAX] 个；一个都没有时保底取最高峰）。 */
internal const val WX_MAP_MEADOW_MIN = 0.56f

/** 山峰锚点：山峰噪声局部峰 ≥ 此值入选（封顶 [WX_MAP_RIDGE_MAX] 个；保底同上）。 */
internal const val WX_MAP_RIDGE_MIN = 0.55f

/** 每张图的草地 / 山峰上限：郊区是背景肌理，宁少勿多。 */
internal const val WX_MAP_MEADOW_MAX = 4
internal const val WX_MAP_RIDGE_MAX = 3

/** 山峰噪声（与草地噪声错相的低频场）：山峰落点不跟草地重合，各自成簇。 */
internal fun wxMapRidgeNoise(x: Float, y: Float, seed: Int): Float =
    wxMapTerrainNoise(x + 5.3f, y - 2.9f, seed + 13)

/** 一个地形锚点（归一化世界坐标中心 + 噪声值）。 */
internal data class WxTerrainPeak(val cx: Float, val cy: Float, val value: Float)

/** 网格（步长 0.1）上的 3×3 严格局部峰，按值降序。 */
private fun wxMapTerrainPeaks(seed: Int, sample: (Float, Float) -> Float): List<WxTerrainPeak> {
    val m = WxMapRules.WORLD_MARGIN
    val step = 0.1f
    val n = ((1f + 2f * m) / step).toInt()
    val grid = FloatArray(n * n)
    for (row in 0 until n) {
        for (col in 0 until n) {
            grid[row * n + col] = sample(-m + (col + 0.5f) * step, -m + (row + 0.5f) * step)
        }
    }
    val out = ArrayList<WxTerrainPeak>()
    for (row in 0 until n) {
        for (col in 0 until n) {
            val v = grid[row * n + col]
            var isMax = true
            for (dr in -1..1) {
                for (dc in -1..1) {
                    if (dr == 0 && dc == 0) continue
                    val rr = row + dr
                    val cc = col + dc
                    if (rr in 0 until n && cc in 0 until n && grid[rr * n + cc] >= v) isMax = false
                }
            }
            if (isMax) out += WxTerrainPeak(-m + (col + 0.5f) * step, -m + (row + 0.5f) * step, v)
        }
    }
    out.sortByDescending { it.value }
    return out
}

/** 草地锚点（top N、≥ 阈值；至少 1 个）。 */
internal fun wxMapMeadowPeaks(seed: Int): List<WxTerrainPeak> {
    val peaks = wxMapTerrainPeaks(seed) { x, y -> wxMapTerrainNoise(x, y, seed) }
    return peaks.filter { it.value >= WX_MAP_MEADOW_MIN }.take(WX_MAP_MEADOW_MAX).ifEmpty { peaks.take(1) }
}

/** 山峰锚点（top N、≥ 阈值；至少 1 个）。 */
internal fun wxMapRidgePeaks(seed: Int): List<WxTerrainPeak> {
    val peaks = wxMapTerrainPeaks(seed) { x, y -> wxMapRidgeNoise(x, y, seed) }
    return peaks.filter { it.value >= WX_MAP_RIDGE_MIN }.take(WX_MAP_RIDGE_MAX).ifEmpty { peaks.take(1) }
}

/** 锚点离世界边线的安全内缩（归一化）：峰体不至于一半画到雾外。 */
internal const val WX_MAP_PEAK_EDGE_INSET = 0.10f

/**
 * 郊区地形噪声（0..1，2026-12-27 山林带）：三层不同频的正弦互相扰动，出有机的连片地形；
 * 相位由 [seed] 挪动——同图（同 seed）完全一致，换张图地形分布就不同。
 * [x] / [y] 用归一化世界坐标（郊区格子中心 -0.35..1.35 即可），不必在 [0,1] 内。
 */
internal fun wxMapTerrainNoise(x: Float, y: Float, seed: Int): Float {
    val p1 = (seed and 0xffff) % 628 / 100f
    val p2 = (seed ushr 16 and 0xffff) % 628 / 100f
    val p3 = (seed * 31 + 17 and 0xffff) % 628 / 100f
    val a = sin(x * 4.3f + sin(y * 2.9f + p2) * 1.2f + p1)
    val b = sin(y * 3.4f - sin(x * 2.3f + p1) * 1.1f + p2)
    val c = sin((x + y) * 2.1f + p3)
    return (((a + b) / 2f) * 0.7f + c * 0.3f + 1f) / 2f
}

internal data class WxOutskirtsCell(
    /** 归一化世界坐标中心。 */
    val cx: Float,
    val cy: Float,
    val kind: WxOutskirtsKind,
    /** 归一化半径（按画布宽换算；FIELD 再 ×3）。 */
    val r: Float,
    /** 离内容区的距离 / m（0 = 贴着内容区，1 = 世界边缘）。 */
    val t: Float,
)

/**
 * 郊区格子（V8 §4B.5）：步长 0.1 扫世界矩形，落在内容区里的跳过。
 * 确定性：格子种类只由 (col, row) 的整数哈希决定，不含 Random、不依赖 map.id。
 * 密度：`density = max(0, 0.6 - 0.9t)`（设计稿的 0.55-0.45t 衰减太缓，外圈面积大、
 * 格子反而更多，「越靠外越空」不成立——实装调陡并已写进 §9 纪事）；
 * u < density×0.22 → 树丛，< density×0.40 → 单树，< density → 田块，否则空。
 * t 按「到内容区的归一化距离」取两轴的最大值（角格 t = 1）。
 */
internal fun wxMapOutskirtsCells(includeContent: Boolean = false): List<WxOutskirtsCell> {
    val m = WxMapRules.WORLD_MARGIN
    val step = 0.1f
    val n = ((1f + 2f * m) / step).toInt()
    val out = mutableListOf<WxOutskirtsCell>()
    for (row in 0 until n) {
        for (col in 0 until n) {
            val cx = -m + (col + 0.5f) * step
            val cy = -m + (row + 0.5f) * step
            // 内容区 [0,1] 内的格子默认不画（城区有自己的底图）；九期起陆地只占居中一块，
            // 传 includeContent = true 把内容区里陆地外的格子也出来（画的时候再按陆地 / 海过滤）。
            val inContent = cx > -1e-4f && cx < 1f + 1e-4f && cy > -1e-4f && cy < 1f + 1e-4f
            if (inContent && !includeContent) continue
            val h = (col * 73856093) xor (row * 19349663)
            val u = ((h ushr 1) % 1000) / 1000f
            val tx = when {
                cx < 0f -> -cx / m
                cx > 1f -> (cx - 1f) / m
                else -> 0f
            }
            val ty = when {
                cy < 0f -> -cy / m
                cy > 1f -> (cy - 1f) / m
                else -> 0f
            }
            val t = maxOf(tx, ty).coerceIn(0f, 1f)
            val density = (0.6f - 0.9f * t).coerceAtLeast(0f)
            val kind = when {
                u < density * 0.22f -> WxOutskirtsKind.GROVE
                u < density * 0.40f -> WxOutskirtsKind.TREE
                u < density -> WxOutskirtsKind.FIELD
                else -> WxOutskirtsKind.NONE
            }
            if (kind == WxOutskirtsKind.NONE) continue
            val r = 0.012f + 0.018f * (((h ushr 10) % 1000) / 1000f)
            // 内容区里的树是近景，半径砍半，和城里的树一个量级。
            out += WxOutskirtsCell(cx, cy, kind, if (inContent) r * 0.5f else r, t)
        }
    }
    return out
}
