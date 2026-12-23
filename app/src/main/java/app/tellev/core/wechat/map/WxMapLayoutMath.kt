package app.tellev.core.wechat.map

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 底图几何算法（设计纪要 §14）：全部纯函数、归一化 0..1 画布空间、无第三方依赖。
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
    // 同名成路：主方向排序 + Catmull-Rom 过点样条
    // ------------------------------------------------------------------

    /**
     * 主方向排序（§14.3 ①）：x 方差 ≥ y 方差按 x 排，否则按 y 排——主轴近似，
     * 让同一条路的地点沿走向依次过点。
     */
    fun <T> sortByPrincipalAxis(items: List<T>, coord: (T) -> WxPoint): List<T> {
        if (items.size < 2) return items
        var sx = 0f
        var sy = 0f
        for (item in items) {
            sx += coord(item).x
            sy += coord(item).y
        }
        val mx = sx / items.size
        val my = sy / items.size
        var vx = 0f
        var vy = 0f
        for (item in items) {
            val dx = coord(item).x - mx
            val dy = coord(item).y - my
            vx += dx * dx
            vy += dy * dy
        }
        return if (vx >= vy) items.sortedBy { coord(it).x } else items.sortedBy { coord(it).y }
    }

    /**
     * Catmull-Rom 平滑曲线过所有节点（§14.3 ①）：输出含全部原始节点（图钉精确落在路上），
     * 两端沿端段方向各外延 [extend]（ROAD_EXTEND）。单点 / 两点退化为直线段。
     */
    fun catmullRom(points: List<WxPoint>, extend: Float, samplesPerSegment: Int = 8): List<WxPoint> {
        if (points.size < 2) return points.toList()
        val first = points.first()
        val last = points.last()
        val headDx = points[1].x - first.x
        val headDy = points[1].y - first.y
        val headLen = sqrt(headDx * headDx + headDy * headDy).coerceAtLeast(1e-6f)
        val tailDx = last.x - points[points.size - 2].x
        val tailDy = last.y - points[points.size - 2].y
        val tailLen = sqrt(tailDx * tailDx + tailDy * tailDy).coerceAtLeast(1e-6f)
        val knots = listOf(
            WxPoint(first.x - headDx / headLen * extend, first.y - headDy / headLen * extend),
        ) + points + listOf(
            WxPoint(last.x + tailDx / tailLen * extend, last.y + tailDy / tailLen * extend),
        )
        val out = mutableListOf(points.first())
        for (i in 0 until knots.size - 1) {
            val a = knots[(i - 1).coerceAtLeast(0)]
            val b = knots[i]
            val c = knots[i + 1]
            val d = knots[(i + 2).coerceAtMost(knots.size - 1)]
            for (s in 1..samplesPerSegment) {
                out += catmullRomPoint(a, b, c, d, s.toFloat() / samplesPerSegment)
            }
        }
        return out
    }

    private fun catmullRomPoint(p0: WxPoint, p1: WxPoint, p2: WxPoint, p3: WxPoint, t: Float): WxPoint {
        val t2 = t * t
        val t3 = t2 * t
        val x = 0.5f * ((2f * p1.x) + (-p0.x + p2.x) * t + (2f * p0.x - 5f * p1.x + 4f * p2.x - p3.x) * t2 + (-p0.x + 3f * p1.x - 3f * p2.x + p3.x) * t3)
        val y = 0.5f * ((2f * p1.y) + (-p0.y + p2.y) * t + (2f * p0.y - 5f * p1.y + 4f * p2.y - p3.y) * t2 + (-p0.y + 3f * p1.y - 3f * p2.y + p3.y) * t3)
        return WxPoint(x, y)
    }

    // ------------------------------------------------------------------
    // 连通补路：Kruskal 最小生成树（同名路视为已连通块）
    // ------------------------------------------------------------------

    /**
     * Kruskal 最小生成树补边（§14.3 ②）：[alreadyLinked] 给出已在同一连通块（同名主路）
     * 的节点对，跳过它们；返回把所有块 / 孤立点连成一片的边（按最近点距）。
     */
    fun kruskalLinks(
        n: Int,
        distance: (Int, Int) -> Float,
        alreadyLinked: (Int, Int) -> Boolean,
    ): List<Pair<Int, Int>> {
        if (n < 2) return emptyList()
        data class Edge(val i: Int, val j: Int, val d: Float)
        val edges = ArrayList<Edge>(n * (n - 1) / 2)
        for (i in 0 until n) {
            for (j in i + 1 until n) {
                if (!alreadyLinked(i, j)) edges += Edge(i, j, distance(i, j))
            }
        }
        edges.sortWith(compareBy({ it.d }, { it.i }, { it.j }))
        val parent = IntArray(n) { it }
        fun find(x: Int): Int {
            var root = x
            while (parent[root] != root) root = parent[root]
            var cur = x
            while (parent[cur] != cur) {
                val next = parent[cur]
                parent[cur] = root
                cur = next
            }
            return root
        }
        val out = mutableListOf<Pair<Int, Int>>()
        for (edge in edges) {
            val ri = find(edge.i)
            val rj = find(edge.j)
            if (ri != rj) {
                parent[ri] = rj
                out += edge.i to edge.j
            }
        }
        return out
    }

    // ------------------------------------------------------------------
    // 支路加密：Bowyer-Watson Delaunay 三角剖分（≤16 点，不优化）
    // ------------------------------------------------------------------

    private class Tri(val a: Int, val b: Int, val c: Int) {
        var cx = 0f
        var cy = 0f
        var r2 = -1f
    }

    private fun circumcircle(pts: List<WxPoint>, t: Tri) {
        val ax = pts[t.a].x
        val ay = pts[t.a].y
        val bx = pts[t.b].x
        val by = pts[t.b].y
        val cx = pts[t.c].x
        val cy = pts[t.c].y
        val d = 2f * (ax * (by - cy) + bx * (cy - ay) + cx * (ay - by))
        if (abs(d) < 1e-10f) {
            t.r2 = -1f
            return
        }
        val a2 = ax * ax + ay * ay
        val b2 = bx * bx + by * by
        val c2 = cx * cx + cy * cy
        val ux = (a2 * (by - cy) + b2 * (cy - ay) + c2 * (ay - by)) / d
        val uy = (a2 * (cx - bx) + b2 * (ax - cx) + c2 * (bx - ax)) / d
        val dx = ax - ux
        val dy = ay - uy
        t.cx = ux
        t.cy = uy
        t.r2 = dx * dx + dy * dy
    }

    /** Delaunay 三角剖分的去重边集（点索引对）。少于 3 点退化处理。 */
    fun delaunayEdges(points: List<WxPoint>): List<Pair<Int, Int>> {
        if (points.size < 2) return emptyList()
        if (points.size == 2) return listOf(0 to 1)
        val n = points.size
        // 覆盖整个画布的超大三角形（点集都在 0..1 内）。
        val pts = points + listOf(WxPoint(-10f, -10f), WxPoint(30f, -10f), WxPoint(-10f, 30f))
        val superA = n
        val superB = n + 1
        val superC = n + 2
        val tris = mutableListOf(Tri(superA, superB, superC).also { circumcircle(pts, it) })
        for (i in 0 until n) {
            val p = pts[i]
            val bad = tris.filter { it.r2 >= 0f && dist(p.x, p.y, it.cx, it.cy) * dist(p.x, p.y, it.cx, it.cy) <= it.r2 + 1e-6f }
            if (bad.isEmpty()) continue
            // 边界 = 只被一个坏三角形用到的边。
            val count = HashMap<Pair<Int, Int>, Int>()
            for (t in bad) {
                for (edge in listOf(norm(t.a, t.b), norm(t.b, t.c), norm(t.c, t.a))) {
                    count[edge] = (count[edge] ?: 0) + 1
                }
            }
            tris.removeAll(bad.toSet())
            for ((edge, times) in count) {
                if (times == 1) {
                    tris += Tri(edge.first, edge.second, i).also { circumcircle(pts, it) }
                }
            }
        }
        val out = LinkedHashSet<Pair<Int, Int>>()
        for (t in tris) {
            if (t.a >= n || t.b >= n || t.c >= n) continue
            out += norm(t.a, t.b)
            out += norm(t.b, t.c)
            out += norm(t.c, t.a)
        }
        return out.toList()
    }

    private fun norm(a: Int, b: Int): Pair<Int, Int> = if (a < b) a to b else b to a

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
    // 环境：禁区网格 / 河 / 公园 / 片区外形
    // ------------------------------------------------------------------

    /** 禁区网格（§14.4）：cell = grid[row][col]，脏 = 距任意地点 < PLACE_BUFFER 或距任意道路 < ROAD_BUFFER。 */
    fun forbiddenGrid(pins: List<WxPoint>, roads: List<List<WxPoint>>): Array<BooleanArray> {
        val grid = Array(WxMapRules.GRID) { BooleanArray(WxMapRules.GRID) }
        for (row in 0 until WxMapRules.GRID) {
            for (col in 0 until WxMapRules.GRID) {
                val cx = (col + 0.5f) / WxMapRules.GRID
                val cy = (row + 0.5f) / WxMapRules.GRID
                val dirty = pins.any { dist(cx, cy, it.x, it.y) < WxMapRules.PLACE_BUFFER } ||
                    roads.any { polylineDist(cx, cy, it) < WxMapRules.ROAD_BUFFER }
                grid[row][col] = dirty
            }
        }
        return grid
    }

    /** 从干净格里找连续 ≥2 格的 4 邻域簇（公园候选），大簇在前。 */
    fun cleanCellClusters(grid: Array<BooleanArray>): List<List<Pair<Int, Int>>> {
        val n = WxMapRules.GRID
        val seen = Array(n) { BooleanArray(n) }
        val clusters = mutableListOf<List<Pair<Int, Int>>>()
        for (row in 0 until n) {
            for (col in 0 until n) {
                if (grid[row][col] || seen[row][col]) continue
                val cluster = mutableListOf<Pair<Int, Int>>()
                val queue = ArrayDeque<Pair<Int, Int>>()
                queue.addLast(row to col)
                seen[row][col] = true
                while (queue.isNotEmpty()) {
                    val (r, c) = queue.removeFirst()
                    cluster += r to c
                    for ((dr, dc) in listOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1)) {
                        val nr = r + dr
                        val nc = c + dc
                        if (nr < 0 || nr >= n || nc < 0 || nc >= n) continue
                        if (grid[nr][nc] || seen[nr][nc]) continue
                        seen[nr][nc] = true
                        queue.addLast(nr to nc)
                    }
                }
                if (cluster.size >= 2) clusters += cluster
            }
        }
        return clusters.sortedWith(
            compareByDescending<List<Pair<Int, Int>>> { it.size }
                .thenByDescending { it.first().first * n + it.first().second },
        )
    }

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

    /** 圆角矩形多边形（片区外形，§14.4：道路围出的空块）。 */
    fun roundedRect(cx: Float, cy: Float, halfW: Float, halfH: Float, corner: Float): List<WxPoint> {
        val r = corner.coerceAtMost(minOf(halfW, halfH)).coerceAtLeast(0.01f)
        return listOf(
            WxPoint(cx - halfW + r, cy - halfH),
            WxPoint(cx + halfW - r, cy - halfH),
            WxPoint(cx + halfW, cy - halfH + r),
            WxPoint(cx + halfW, cy + halfH - r),
            WxPoint(cx + halfW - r, cy + halfH),
            WxPoint(cx - halfW + r, cy + halfH),
            WxPoint(cx - halfW, cy + halfH - r),
            WxPoint(cx - halfW, cy - halfH + r),
        )
    }

    /** 圆角多边形（公园外形，§14.4：半径 4%~8%，带种子抖动的近圆）。 */
    fun roundedBlob(cx: Float, cy: Float, radius: Float, seed: Int, segments: Int = 12): List<WxPoint> {
        val rnd = Random(seed)
        val out = mutableListOf<WxPoint>()
        for (i in 0 until segments) {
            val angle = (2.0 * Math.PI * i / segments).toFloat()
            val r = radius * (0.85f + 0.3f * rnd.nextFloat())
            out += WxPoint(cx + cos(angle) * r, cy + sin(angle) * r)
        }
        return out
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}
