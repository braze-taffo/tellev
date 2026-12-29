package app.tellev.core.wechat.map

import app.tellev.core.wechat.WxMapData
import app.tellev.core.wechat.WxTerrain
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * 九期城市几何算法（2026-12-26 移植自用户认可的 HTML 原型 gemini-code-1798283294215.html，
 * 原型用的就是本 app「复制地图与人物信息」导出的数据）。
 *
 * 思路与七/八期的「点对点连线」完全不同：先把陆地按片区递归斜切成大块，片区内再按地点
 * 权重切成街区——**切缝就是路**，所以路永远只沿街区边走，不会从地块中间穿过去。
 * 楼 2.5D 立在街区多边形的最大内切框里，按类型查楼型模板；切剩的尖角小块变街心绿地，
 * 主干道两侧补行道树，山丘撒树。全部纯函数，随机只来自确定性 LCG，同图两次布局完全一致。
 *
 * 坐标全部是**世界像素**（[WxMapWorld]），渲染层按画布等比映射。
 */
internal object WxMapCityMath {

    // ------------------------------------------------------------------
    // 确定性随机
    // ------------------------------------------------------------------

    /** FNV-1a 32 位哈希（取正数）：地点名 → 稳定的种子 / 朝向 / 变体。 */
    fun hash(text: String): Int {
        var h = -2128831035
        for (c in text) {
            h = h xor c.code
            h *= 16777619
        }
        return h and 0x7fffffff
    }

    /** 线性同余发生器：同种子同序列，用于撒树 / 外围路间距。 */
    private class Lcg(seed: Int) {
        private var s = seed
        fun next(): Float {
            s = 1664525 * s + 1013904223
            return (s.toLong() and 0xffffffffL) / 4294967296f
        }
    }

    // ------------------------------------------------------------------
    // 多边形工具（全部对凸 / 凸化后的多边形工作）
    // ------------------------------------------------------------------

    /** 用半平面 `(p - m)·n ≤ 0` 裁多边形。 */
    fun clipHalfPlane(poly: List<WxPoint>, mx: Float, my: Float, nx: Float, ny: Float): List<WxPoint> {
        if (poly.size < 3) return emptyList()
        val out = ArrayList<WxPoint>(poly.size + 1)
        for (i in poly.indices) {
            val a = poly[i]
            val b = poly[(i + 1) % poly.size]
            val da = (a.x - mx) * nx + (a.y - my) * ny
            val db = (b.x - mx) * nx + (b.y - my) * ny
            if (da <= 0f) {
                out += a
                if (db > 0f) {
                    val t = da / (da - db)
                    out += WxPoint(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
                }
            } else if (db <= 0f) {
                val t = da / (da - db)
                out += WxPoint(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
            }
        }
        return out
    }

    /** 用过点 m、法向 n 的直线把多边形切成两半；[cut] 是切缝（两个交点），退化时为空。 */
    private class Split(val left: List<WxPoint>, val right: List<WxPoint>, val cut: List<WxPoint>)

    private fun splitByLine(poly: List<WxPoint>, mx: Float, my: Float, nx: Float, ny: Float): Split {
        val left = clipHalfPlane(poly, mx, my, nx, ny)
        val right = clipHalfPlane(poly, mx, my, -nx, -ny)
        val hits = ArrayList<WxPoint>(2)
        for (i in poly.indices) {
            val a = poly[i]
            val b = poly[(i + 1) % poly.size]
            val da = (a.x - mx) * nx + (a.y - my) * ny
            val db = (b.x - mx) * nx + (b.y - my) * ny
            if ((da <= 0f && db > 0f) || (da > 0f && db <= 0f)) {
                val t = da / (da - db)
                hits += WxPoint(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
            }
        }
        return Split(left, right, if (hits.size >= 2) listOf(hits[0], hits[1]) else emptyList())
    }

    /** 有向面积（取绝对值）与质心。 */
    private class Centroid(val area: Float, val cx: Float, val cy: Float)

    private fun areaCentroid(poly: List<WxPoint>): Centroid {
        if (poly.size < 3) return Centroid(0f, 0f, 0f)
        var a = 0f
        var cx = 0f
        var cy = 0f
        for (i in poly.indices) {
            val p1 = poly[i]
            val p2 = poly[(i + 1) % poly.size]
            val f = p1.x * p2.y - p2.x * p1.y
            a += f
            cx += (p1.x + p2.x) * f
            cy += (p1.y + p2.y) * f
        }
        a *= 0.5f
        if (abs(a) < 1e-4f) return Centroid(0f, poly[0].x, poly[0].y)
        return Centroid(abs(a), cx / (6f * a), cy / (6f * a))
    }

    /** 多边形最小内角（度）：判断是不是尖角碎块。 */
    private fun minAngleDeg(poly: List<WxPoint>): Float {
        if (poly.size < 3) return 0f
        var minDeg = 180f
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
            val cosA = ((v1x * v2x + v1y * v2y) / (l1 * l2)).coerceIn(-1f, 1f)
            val deg = acos(cosA) * (180f / Math.PI.toFloat())
            if (deg < minDeg) minDeg = deg
        }
        return minDeg
    }

    /** 点在多边形内（射线法）。 */
    fun pointInPoly(px: Float, py: Float, poly: List<WxPoint>): Boolean {
        var inside = false
        var j = poly.size - 1
        for (i in poly.indices) {
            val xi = poly[i].x
            val yi = poly[i].y
            val xj = poly[j].x
            val yj = poly[j].y
            if ((yi > py) != (yj > py) && px < (xj - xi) * (py - yi) / (yj - yi + 1e-9f) + xi) inside = !inside
            j = i
        }
        return inside
    }

    /** 多边形整体内缩 [dist]（逐边半平面裁剪）；缩没了就按质心等比缩 0.72 保底。 */
    private fun insetPoly(poly: List<WxPoint>, dist: Float): List<WxPoint> {
        if (poly.size < 3) return emptyList()
        var signedArea = 0f
        for (i in poly.indices) {
            val p1 = poly[i]
            val p2 = poly[(i + 1) % poly.size]
            signedArea += p1.x * p2.y - p2.x * p1.y
        }
        val sign = if (signedArea >= 0f) 1f else -1f
        var res = poly
        for (i in poly.indices) {
            val a = poly[i]
            val b = poly[(i + 1) % poly.size]
            val dx = b.x - a.x
            val dy = b.y - a.y
            val len = hypot(dx, dy)
            if (len < 1f) continue
            val outNx = sign * (dy / len)
            val outNy = sign * (-dx / len)
            res = clipHalfPlane(res, a.x - outNx * dist, a.y - outNy * dist, outNx, outNy)
            if (res.size < 3) break
        }
        if (res.size < 3) {
            val c = areaCentroid(poly)
            return poly.map { WxPoint(c.cx + (it.x - c.cx) * 0.72f, c.cy + (it.y - c.cy) * 0.72f) }
        }
        return res
    }

    /** 世界 → 街区局部坐标（转正）。 */
    fun toLocal(p: WxPoint, theta: Float): WxPoint {
        val c = cos(theta)
        val s = sin(theta)
        return WxPoint(p.x * c + p.y * s, -p.x * s + p.y * c)
    }

    /** 街区局部坐标 → 世界。 */
    fun fromLocal(p: WxPoint, theta: Float): WxPoint {
        val c = cos(theta)
        val s = sin(theta)
        return WxPoint(p.x * c - p.y * s, p.x * s + p.y * c)
    }

    /**
     * 肌理波强度 0..1：城芯 0，陆缘 / 郊外 1，smoothstep 过渡。
     * 基准框 = 陆地多边形（与 [landPolygon] 同一套常量）：向内缩 27% 的矩形里为 0，超出陆地外扩 24% 到满。
     *
     * 2026-12-27 二次重做后**只调制 [warp] 里几像素的肌理波**（振幅 6px），不再缩放主弧——
     * 当初把它乘到 70px 长波上时，强度随位置变化的梯度本身在过渡带制造了 ≈11° 的额外坡度，
     * 正是「楼跟着路歪」最狠的地方。大弧现在全域幅度一致，局部斜率只由波长和振幅决定。
     */
    internal fun warpAmt(x: Float, y: Float): Float {
        val w = WxMapWorld.W
        val h = WxMapWorld.H
        val l = 60f
        val r = w - 60f
        val t = (h - h * LAND_HEIGHT) / 2f
        val b = h - t
        val insetX = (r - l) * 0.27f
        val insetY = (b - t) * 0.27f
        val bandX = (r - l) * 0.24f
        val bandY = (b - t) * 0.24f
        val dx = max(0f, max(l + insetX - x, x - (r - insetX)))
        val dy = max(0f, max(t + insetY - y, y - (b - insetY)))
        val d = hypot(dx / bandX, dy / bandY).coerceIn(0f, 1f)
        return d * d * (3f - 2f * d)
    }

    /**
     * 全局手绘微弯（两个频率叠加）：长波给整条路一个弧度，短波保证每 500px 左右都有一段可见的弯，
     * 所有直线都微微弯，不再是尺子画的。路 / 地块 / 楼位置全走这一个函数，几何保持自洽。
     * 偏导都 < 0.4，是近恒等的光滑映射（不翻折、不撕裂）。
     * 十期：振幅乘 [warpAmt]——城芯只剩小波的 30%（±7px 的抖动，读起来是直路），郊外全幅弯。
     *
     * 2026-12-27 二次重做（对照用户参考图）：弯曲只保留**大半径低斜率弧**——
     * 长弧波长 ~5200px（比世界还宽，整条路读成一段弧），全域同一条弧、不按位置缩放；
     * 原来 14px / 500px 的高频短波删掉（那是「小蛇形」+ 楼被剪斜的元凶）。
     * 注意：[warpAmt] **不能**再乘到大弧上——强度随位置快速变化时，k 的梯度本身会制造
     * 额外局部斜率（实测过渡带 ∂x/∂y 到 0.2 ≈ 11°，比波本身还陡），那正是楼歪最狠的地带。
     * 现在 warpAmt 只调制几像素的肌理波（振幅 6px，梯度贡献 < 0.5°）。
     * 结果：任意一栋楼宽度（几十像素）上的路接近直线，整张图又能看出缓缓弯。
     */
    fun warp(p: WxPoint): WxPoint {
        val k = warpAmt(p.x, p.y)
        // 肌理波：幅度几像素，负责「手绘」而不是「蛇形」；外圈略强。
        val texture = 0.35f + 0.65f * k
        return WxPoint(
            p.x + sin(p.y * 0.0012f + 1.1f) * 56f + sin(p.y * 0.0026f + p.x * 0.0012f) * 6f * texture,
            p.y + cos(p.x * 0.0010f - 0.4f) * 50f + cos(p.x * 0.0023f - p.y * 0.0018f) * 6f * texture,
        )
    }

    /**
     * 多边形先按边细分（每段 ≤ [step] px）再逐点 warp：地块的边才会跟着路一起弯，
     * 否则路是 48px 一段弯的、地块边却还是两点连的直线，两者对不上。
     */
    fun warpPoly(poly: List<WxPoint>, step: Float = 40f): List<WxPoint> {
        val out = ArrayList<WxPoint>(poly.size * 3)
        for (i in poly.indices) {
            val a = poly[i]
            val b = poly[(i + 1) % poly.size]
            val len = hypot(b.x - a.x, b.y - a.y)
            val n = max(1, ceil(len / step).toInt())
            for (k in 0 until n) {
                val t = k.toFloat() / n
                out += warp(WxPoint(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t))
            }
        }
        return out
    }

    /** 在任意凸多边形内求最大的安全对齐矩形（二分缩放，极端地块有保底尺寸）。 */
    private fun inscribedBox(poly: List<WxPoint>, theta: Float): WxInscribedBox {
        val localPoly = poly.map { toLocal(it, theta) }
        val c = areaCentroid(localPoly)
        var minU = Float.MAX_VALUE
        var maxU = -Float.MAX_VALUE
        var minV = Float.MAX_VALUE
        var maxV = -Float.MAX_VALUE
        for (p in localPoly) {
            minU = min(minU, p.x)
            maxU = max(maxU, p.x)
            minV = min(minV, p.y)
            maxV = max(maxV, p.y)
        }
        val baseW = max(58f, (maxU - minU) * 0.90f)
        val baseD = max(52f, (maxV - minV) * 0.90f)
        var lo = 0.32f
        var hi = 1f
        repeat(12) {
            val mid = (lo + hi) * 0.5f
            val hw = baseW * mid * 0.5f
            val hd = baseD * mid * 0.5f
            val ok = pointInPoly(c.cx - hw, c.cy - hd, localPoly) &&
                pointInPoly(c.cx + hw, c.cy - hd, localPoly) &&
                pointInPoly(c.cx + hw, c.cy + hd, localPoly) &&
                pointInPoly(c.cx - hw, c.cy + hd, localPoly)
            if (ok) lo = mid else hi = mid
        }
        // 保底尺寸（62 / 56）不能反过来压出地块：窄地块上 max() 会给出比地块本身还大的框，
        // 楼必然压到路上（2026-12-27 江棠宅实证）。放不下就把保底继续缩——宁可小楼，不许出界。
        var w = max(62f, baseW * lo)
        var d = max(56f, baseD * lo)
        repeat(10) {
            val hw = w * 0.5f
            val hd = d * 0.5f
            val fits = pointInPoly(c.cx - hw, c.cy - hd, localPoly) &&
                pointInPoly(c.cx + hw, c.cy - hd, localPoly) &&
                pointInPoly(c.cx + hw, c.cy + hd, localPoly) &&
                pointInPoly(c.cx - hw, c.cy + hd, localPoly)
            if (fits) return WxInscribedBox(c.cx, c.cy, w, d)
            w *= 0.84f
            d *= 0.84f
        }
        return WxInscribedBox(c.cx, c.cy, max(18f, w), max(18f, d))
    }

    /**
     * 刚体楼四角（世界像素，2026-12-27 二次重做口径）：中心点过 [warp]，四角按朝向绕中心刚性摆放
     * ——楼永远方正，只有位置随路网走。渲染（WxMapCityCanvas）与出界收敛（placeProps）共用这份数学。
     */
    fun boxCorners(u: Float, v: Float, w: Float, d: Float, theta: Float): List<WxPoint> {
        val c = warp(fromLocal(WxPoint(u, v), theta))
        val ct = cos(theta)
        val st = sin(theta)
        val hw = w * 0.5f
        val hd = d * 0.5f
        fun corner(lx: Float, ly: Float) = WxPoint(c.x + lx * ct - ly * st, c.y + lx * st + ly * ct)
        return listOf(corner(-hw, -hd), corner(hw, -hd), corner(hw, hd), corner(-hw, hd))
    }

    /** 多边形边上的最近点（出界收敛用）。 */
    private fun nearestOnPoly(p: WxPoint, poly: List<WxPoint>): WxPoint {
        var bx = p.x
        var by = p.y
        var best = Float.MAX_VALUE
        for (i in poly.indices) {
            val a = poly[i]
            val b = poly[(i + 1) % poly.size]
            val dx = b.x - a.x
            val dy = b.y - a.y
            val len2 = (dx * dx + dy * dy).coerceAtLeast(1e-6f)
            val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / len2).coerceIn(0f, 1f)
            val qx = a.x + dx * t
            val qy = a.y + dy * t
            val dd = hypot(p.x - qx, p.y - qy)
            if (dd < best) {
                best = dd
                bx = qx
                by = qy
            }
        }
        return WxPoint(bx, by)
    }

    // ------------------------------------------------------------------
    // 地形：参数化海岸线 + 山丘绿坡
    // ------------------------------------------------------------------

    /** 地形评估器：海（按方位）与山丘（按方位锚点）。 */
    private class Terrain(val seaSide: String?, val hillBlobs: List<WxHillBlob>, val seaName: String = "") {
        /** 海岸线坐标：E / W 返回 x（[t] = y），S / N 返回 y（[t] = x）。 */
        fun coastCoord(t: Float): Float {
            val w = WxMapWorld.W
            val h = WxMapWorld.H
            return when (seaSide) {
                "E" -> {
                    val k = t / h
                    val bay = sin(k * Math.PI.toFloat() * 1.12f + 0.12f) * 108f
                    val southPort = if (k > 0.72f) ((k - 0.72f) / 0.28f).pow(1.45f) * 165f else 0f
                    w * 0.805f - bay + southPort + 16f * cos(k * Math.PI.toFloat() * 2.8f)
                }
                "W" -> {
                    val k = t / h
                    w * 0.195f + sin(k * Math.PI.toFloat() * 1.15f) * 95f
                }
                "S" -> {
                    val k = t / w
                    h * 0.81f - sin(k * Math.PI.toFloat() * 1.1f) * 90f
                }
                "N" -> {
                    val k = t / w
                    h * 0.19f + sin(k * Math.PI.toFloat() * 1.1f) * 90f
                }
                else -> Float.MAX_VALUE
            }
        }

        /** 点到滨海大道的带符号距离：≤ 0 在陆地侧，> 0 在海侧。 */
        fun seaSignedDist(x: Float, y: Float): Float = when (seaSide) {
            "E" -> x - (coastCoord(y) - 34f)
            "W" -> (coastCoord(y) + 34f) - x
            "S" -> y - (coastCoord(x) - 34f)
            "N" -> (coastCoord(x) + 34f) - y
            else -> -999f
        }

        /** 线段裁到海岸线以内；整段在海里返回 null。 */
        fun clipSegToCoast(a: WxPoint, b: WxPoint): Pair<WxPoint, WxPoint>? {
            if (seaSide == null) return a to b
            val da = seaSignedDist(a.x, a.y)
            val db = seaSignedDist(b.x, b.y)
            if (da > 0f && db > 0f) return null
            if (da <= 0f && db <= 0f) return a to b
            var lo = 0f
            var hi = 1f
            repeat(10) {
                val mid = (lo + hi) * 0.5f
                val dm = seaSignedDist(a.x + (b.x - a.x) * mid, a.y + (b.y - a.y) * mid)
                if ((da <= 0f && dm <= 0f) || (da > 0f && dm > 0f)) lo = mid else hi = mid
            }
            val t = (lo + hi) * 0.5f
            val pt = WxPoint(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
            return if (da <= 0f) a to pt else pt to b
        }

        /** 山丘强度 0..1（离坡心越近越强）。 */
        fun hillStrength(wx: Float, wy: Float): Float {
            var maxS = 0f
            for (b in hillBlobs) {
                val d = hypot((wx - b.x) / b.rx, (wy - b.y) / b.ry)
                val s = max(0f, 1f - d)
                if (s > maxS) maxS = s
            }
            return maxS
        }
    }

    private fun Float.pow(p: Float): Float = Math.pow(this.toDouble(), p.toDouble()).toFloat()

    /** 山丘锚点：方位 → 坡心（画布比例）+ 半径（世界像素）+ 主 / 次。 */
    private class HillAnchor(val xf: Float, val yf: Float, val rx: Float, val ry: Float, val main: Boolean)

    private val HILL_ANCHORS: Map<String, List<HillAnchor>> = mapOf(
        "NW" to listOf(HillAnchor(0.138f, 0.128f, 270f, 170f, true), HillAnchor(0.349f, 0.092f, 280f, 145f, true), HillAnchor(0.090f, 0.241f, 175f, 150f, false)),
        "N" to listOf(HillAnchor(0.333f, 0.089f, 320f, 150f, true), HillAnchor(0.551f, 0.095f, 240f, 130f, false)),
        "NE" to listOf(HillAnchor(0.654f, 0.119f, 260f, 165f, true), HillAnchor(0.487f, 0.089f, 220f, 135f, false)),
        "W" to listOf(HillAnchor(0.099f, 0.387f, 190f, 280f, true), HillAnchor(0.112f, 0.625f, 180f, 220f, false)),
        "SW" to listOf(HillAnchor(0.135f, 0.857f, 265f, 175f, true), HillAnchor(0.308f, 0.905f, 230f, 140f, false)),
        "S" to listOf(HillAnchor(0.410f, 0.911f, 340f, 150f, true)),
        "SE" to listOf(HillAnchor(0.679f, 0.863f, 260f, 170f, true)),
        "E" to listOf(HillAnchor(0.782f, 0.464f, 190f, 280f, true)),
    )

    /** 从 AI 给的地貌（sea 一条、mountain / forest 若干）建地形评估器。 */
    private fun buildTerrain(terrain: List<WxTerrain>): Terrain {
        val sea = terrain.firstOrNull { it.type == "sea" }
        val seaSide = sea?.side?.uppercase()?.takeIf { it in setOf("E", "W", "S", "N") }
        val blobs = ArrayList<WxHillBlob>()
        for (t in terrain) {
            if (t.type != "mountain" && t.type != "forest") continue
            val anchors = HILL_ANCHORS[t.side.uppercase()] ?: HILL_ANCHORS.values.first()
            for (a in anchors) {
                blobs += WxHillBlob(a.xf * WxMapWorld.W, a.yf * WxMapWorld.H, a.rx, a.ry, a.main)
            }
        }
        return Terrain(seaSide, blobs, sea?.name.orEmpty())
    }

    /**
     * 陆地多边形：内容区居中的一大块（高 [LAND_HEIGHT] × 世界高，两侧留 60px），
     * 陆地外到世界边缘全是郊区肌理；有海时靠海那侧退到海岸线以内。
     * 陆地不占满内容区是刻意的：画布是竖长条（2.2:1），AI 坐标又常集中在下半，
     * 整块当陆地会把城摊得又稀又偏——缩成居中一块，城市密度才接近原型。
     */
    private fun landPolygon(terrain: Terrain): List<WxPoint> {
        val w = WxMapWorld.W
        val h = WxMapWorld.H
        val l = 60f
        val r = w - 60f
        val t = (h - h * LAND_HEIGHT) / 2f
        val b = h - t
        // 靠海那侧的边 = 海岸线向陆地退 SEA_RETREAT（给滨海大道 + 绿化带留位），沿海岸每 250px 采一个点。
        fun coastEdge(vertical: Boolean, seawardSign: Float): List<WxPoint> {
            val out = ArrayList<WxPoint>()
            var c = t
            while (c <= b + 1f) {
                val cc = c.coerceAtMost(b)
                val coast = terrain.coastCoord(cc)
                val edge = coast - SEA_RETREAT * seawardSign
                out += if (vertical) WxPoint(edge, cc) else WxPoint(cc, edge)
                c += 250f
            }
            return out
        }
        val seaSide = terrain.seaSide
        return when (seaSide) {
            "E" -> listOf(WxPoint(l, t)) + coastEdge(true, 1f) + listOf(WxPoint(l, b))
            "W" -> coastEdge(true, -1f).reversed() + listOf(WxPoint(r, b), WxPoint(r, t))
            "S" -> listOf(WxPoint(l, t), WxPoint(r, t)) + coastEdge(false, 1f).reversed() + listOf(WxPoint(l, b))
            "N" -> coastEdge(false, -1f) + listOf(WxPoint(r, b), WxPoint(l, b))
            else -> listOf(WxPoint(l, t), WxPoint(r, t), WxPoint(r, b), WxPoint(l, b))
        }
    }

    /** 陆地靠海侧离海岸线的距离（世界像素）：滨海大道（宽 21.5）+ 海岸绿化带 + 余量。 */
    private const val SEA_RETREAT = 110f

    /** 陆地高度占世界高的比例。 */
    private const val LAND_HEIGHT = 0.60f

    /** 切线倾角上限（弧度）：片区主干道 / 街区支路 / 郊区格子。
     *  十期：街区支路收窄到 ±2°（城芯路网要方正，抖动只留手绘感）。
     *  2026-12-27 二次重做：片区切缝法线先吸附正交轴，倾角收到 ±3°——主干道横平竖直；
     *  郊区格子从 ±10° 收到 ±5.7°（小路也以直线居多，弯曲幅度不大）。 */
    private const val TILT_DISTRICT = 0.05f
    private const val TILT_BLOCK = 0.035f
    private const val TILT_GRID = 0.10f

    /** 海岸线采样（每 22px 一个点，世界像素），渲染画海面 / 滨海大道用。 */
    fun coastSamples(side: String): List<WxPoint> {
        val terrain = Terrain(side, emptyList())
        val vertical = side == "E" || side == "W"
        val out = ArrayList<WxPoint>()
        val len = if (vertical) WxMapWorld.H else WxMapWorld.W
        var t = -120f
        while (t <= len + 120f) {
            val c = terrain.coastCoord(t)
            out += if (vertical) WxPoint(c, t) else WxPoint(t, c)
            t += 22f
        }
        return out
    }

    // ------------------------------------------------------------------
    // 布局输入
    // ------------------------------------------------------------------

    /** 一个进入城市布局的地点：AI 坐标已映射到世界像素。 */
    private class Item(
        val name: String,
        val type: String,
        val size: String,
        val road: String,
        val district: String,
        val tx: Float,
        val ty: Float,
        val w: Float,
        val hash: Int,
    )

    private class Group(val name: String, val idx: Int, val places: MutableList<Item>) {
        var cx = 0f
        var cy = 0f
        var totalW = 0f
        var hash = 0
        fun recalc() {
            cx = places.map { it.tx }.average().toFloat()
            cy = places.map { it.ty }.average().toFloat()
            totalW = places.map { it.w }.sum()
            hash = hash(name)
        }
    }

    private class Region(val group: Group, val poly: List<WxPoint>) {
        var theta = 0f
    }

    private class RawSeg(val a: WxPoint, val b: WxPoint, val outer: Boolean, val name: String = "")

    private class Block(
        val item: Item,
        val theta: Float,
        val box: WxInscribedBox,
        val poly: List<WxPoint>,
        val cx: Float,
        val cy: Float,
    )

    /**
     * 建城。[pins] = 校验 / 推开后的图钉（归一化），只用来决定地点的相对方位与排序——
     * 最终位置由切分决定（街区中心），AI 坐标不直接落图。
     */
    fun build(map: WxMapData, pins: List<WxPlacedPin>, seed: Int): WxMapCity {
        val terrain = buildTerrain(map.terrain)
        val landPoly = landPolygon(terrain)
        val sizeWeight = mapOf(WxMapPlaceSizes.L to 2.2f, WxMapPlaceSizes.M to 1.45f, WxMapPlaceSizes.S to 1f)
        val districtOf = HashMap<String, String>()
        for (d in map.districts) for (name in d.places) districtOf.putIfAbsent(name, d.name)

        // 图钉（归一化）→ 陆地内缩 125px 的框里（保序，不变形）。
        val boxLeft = (landPoly.minOf { it.x } + 125f)
        val boxRight = (landPoly.maxOf { it.x } - 125f)
        val boxTop = (landPoly.minOf { it.y } + 125f)
        val boxBottom = (landPoly.maxOf { it.y } - 125f)
        val items = pins.mapNotNull { pin ->
            val place = map.places.firstOrNull { it.name == pin.placeName } ?: return@mapNotNull null
            val size = WxMapPlaceSizes.of(place.size, place.type)
            Item(
                name = place.name,
                type = WxMapPlaceTypes.normalize(place.type),
                size = size,
                road = place.road,
                district = districtOf[place.name].orEmpty(),
                tx = boxLeft + pin.x.coerceIn(0f, 1f) * (boxRight - boxLeft),
                ty = boxTop + pin.y.coerceIn(0f, 1f) * (boxBottom - boxTop),
                w = sizeWeight[size] ?: 1.4f,
                hash = hash(place.name),
            )
        }

        // 片区分组：AI 给了名字的按名字；没分片的归匿名组（不出标签）。
        val groups = ArrayList<Group>()
        val unnamed = Group("", Int.MAX_VALUE, mutableListOf())
        for (d in map.districts) {
            val members = items.filter { it.district == d.name && d.name.isNotBlank() }
            if (members.isEmpty()) continue
            groups += Group(d.name, groups.size, members.toMutableList())
        }
        unnamed.places += items.filter { it.district.isBlank() || groups.none { g -> g.name == it.district } }
        if (unnamed.places.isNotEmpty()) groups += unnamed
        groups.forEach { it.recalc() }
        // 片区过多（> 5）时合并最近的两个，防止切得太碎。
        while (groups.size > 5) {
            var bestI = 0
            var bestJ = 1
            var bestD = Float.MAX_VALUE
            for (i in groups.indices) for (j in i + 1 until groups.size) {
                val d = hypot(groups[i].cx - groups[j].cx, groups[i].cy - groups[j].cy)
                if (d < bestD) {
                    bestD = d
                    bestI = i
                    bestJ = j
                }
            }
            groups[bestI].places += groups[bestJ].places
            groups[bestI].recalc()
            groups.removeAt(bestJ)
        }

        val regions = ArrayList<Region>()
        val districtShapes = ArrayList<WxDistrictShape>()
        val arterialSegs = ArrayList<RawSeg>()
        // 片区之间的主干道每条带一点随机倾角（± 8°），路不再横平竖直；递归顺序确定，同图两次一致。
        val rngDistrict = Lcg(seed xor 0x9e3779b9.toInt())
        val localSegs = ArrayList<RawSeg>()
        val blocks = ArrayList<Block>()
        val pocketCandidates = ArrayList<List<WxPoint>>()

        // ① 片区：沿两组质心连线法向斜切陆地，递归分完。
        fun splitDistricts(poly: List<WxPoint>, list: List<Group>) {
            if (list.isEmpty()) return
            if (list.size == 1) {
                regions += Region(list[0], poly)
                if (list[0].name.isNotBlank()) districtShapes += WxDistrictShape(list[0].name, toNorm(poly))
                return
            }
            var a = list[0]
            var b = list[1]
            var maxD = -1f
            for (i in list.indices) for (j in i + 1 until list.size) {
                val d = hypot(list[i].cx - list[j].cx, list[i].cy - list[j].cy)
                if (d > maxD) {
                    maxD = d
                    a = list[i]
                    b = list[j]
                }
            }
            var nx = b.cx - a.cx
            var ny = b.cy - a.cy
            val len = hypot(nx, ny).coerceAtLeast(1f)
            nx /= len
            ny /= len
            val sorted = list.sortedBy { it.cx * nx + it.cy * ny }
            val midIdx = maxOf(1, sorted.size / 2)
            val leftList = sorted.subList(0, midIdx)
            val rightList = sorted.subList(midIdx, sorted.size)
            fun avgOf(arr: List<Group>): WxPoint {
                val tw = arr.sumOf { it.totalW.toDouble() }.toFloat()
                return WxPoint(
                    arr.sumOf { (it.cx * it.totalW).toDouble() }.toFloat() / tw,
                    arr.sumOf { (it.cy * it.totalW).toDouble() }.toFloat() / tw,
                )
            }
            val cL = avgOf(leftList)
            val cR = avgOf(rightList)
            val leftW = leftList.sumOf { it.totalW.toDouble() }.toFloat()
            val rightW = rightList.sumOf { it.totalW.toDouble() }.toFloat()
            val ratio = (leftW / (leftW + rightW).coerceAtLeast(1e-6f)).coerceIn(0.38f, 0.62f)
            val mx = cL.x + (cR.x - cL.x) * ratio
            val my = cL.y + (cR.y - cL.y) * ratio
            var fnx = cR.x - cL.x
            var fny = cR.y - cL.y
            val flen = hypot(fnx, fny).coerceAtLeast(1f)
            fnx /= flen
            fny /= flen
            // 2026-12-27 二次重做：切缝方向（法线）吸附到最近的正交轴——长干道不再天然斜走，
            // 全城读起来是方格路网；弯的观感只来自 warp 的大弧线（参考图效果）。
            if (abs(fnx) >= abs(fny)) {
                fnx = if (fnx >= 0f) 1f else -1f
                fny = 0f
            } else {
                fnx = 0f
                fny = if (fny >= 0f) 1f else -1f
            }
            val phi = (rngDistrict.next() - 0.5f) * 2f * TILT_DISTRICT
            val tnX = fnx * cos(phi) - fny * sin(phi)
            val tnY = fnx * sin(phi) + fny * cos(phi)
            val sp = splitByLine(poly, mx, my, tnX, tnY)
            if (sp.cut.isEmpty() || sp.left.size < 3 || sp.right.size < 3) {
                // 切不动（地块太扁）：两边的片区共用这块地，至少保证每个地点都有街区。
                for (g in list) {
                    regions += Region(g, poly)
                    if (g.name.isNotBlank()) districtShapes += WxDistrictShape(g.name, toNorm(poly))
                }
                return
            }
            arterialSegs += RawSeg(sp.cut[0], sp.cut[1], false)
            splitDistricts(sp.left, leftList)
            splitDistricts(sp.right, rightList)
        }
        splitDistricts(landPoly, groups)

        // ② 每个片区一个温和的朝向，街区在局部坐标里切。
        // 十期：朝向对齐 0°/90° 两条正交轴（只留 ±4° 的手绘抖动）——配合城芯 warp 衰减，
        // 街区切缝都是横平竖直的直线，城芯读起来是方格路网；原来 5 个全是斜角，城怎么放大都不像城。
        val anglePalette = floatArrayOf(0f, 1.5708f, 0.055f, 1.516f, -0.05f)
        regions.sortWith(compareBy({ hash(it.group.name) }, { it.group.idx }))
        regions.forEachIndexed { i, r -> r.theta = anglePalette[i % anglePalette.size] }

        // 路名用：每个街区内缩多边形的**原始顶点**（未细分），按地点名索引。
        val labelPolys = ArrayList<Pair<Item, List<WxPoint>>>()

        fun registerParcel(localPoly: List<WxPoint>, item: Item, theta: Float) {
            val worldPoly = localPoly.map { fromLocal(it, theta) }
            val inset = insetPoly(worldPoly, 12f)
            val box = inscribedBox(inset, theta)
            val warped = warpPoly(inset)
            val center = warp(fromLocal(WxPoint(box.uC, box.vC), theta))
            blocks += Block(item, theta, box, warped, center.x, center.y)
            labelPolys += item to inset
        }

        // ③ 片区内：先按地点外围留白切出核心区，核心区按权重递归切成街区；外围稀疏切格子。
        for (r in regions) {
            val theta = r.theta
            // 街区之间的切线每条带一点随机倾角（± 14°）：切线仍是贯穿多边形的直线，两半照旧严丝合缝。
            val rngCore = Lcg(r.group.hash xor 0x5bd1e995.toInt())
            val localPlaces = r.group.places.map { it to toLocal(WxPoint(it.tx, it.ty), theta) }
            var minU = Float.MAX_VALUE
            var maxU = -Float.MAX_VALUE
            var minV = Float.MAX_VALUE
            var maxV = -Float.MAX_VALUE
            for ((p, lp) in localPlaces) {
                val pad = if (p.size == WxMapPlaceSizes.L) 132f else 102f
                minU = min(minU, lp.x - pad)
                maxU = max(maxU, lp.x + pad)
                minV = min(minV, lp.y - pad)
                maxV = max(maxV, lp.y + pad)
            }
            var core = r.poly.map { toLocal(it, theta) }
            val suburbs = ArrayList<List<WxPoint>>()

            // 沿 u（或 v）方向把核心区外的一侧切出去当郊区。
            fun sliceMargin(coord: Float, isU: Boolean, keepLess: Boolean) {
                val nx = if (isU) (if (keepLess) 1f else -1f) else 0f
                val ny = if (isU) 0f else (if (keepLess) 1f else -1f)
                val sp = splitByLine(core, if (isU) coord else 0f, if (isU) 0f else coord, nx, ny)
                if (sp.left.size >= 3 && sp.right.size >= 3 && sp.cut.isNotEmpty()) {
                    core = sp.left
                    suburbs += sp.right
                    localSegs += RawSeg(fromLocal(sp.cut[0], theta), fromLocal(sp.cut[1], theta), false)
                }
            }
            sliceMargin(minU, true, false)
            sliceMargin(maxU, true, true)
            sliceMargin(minV, false, false)
            sliceMargin(maxV, false, true)

            fun splitCore(lPoly: List<WxPoint>, list: List<Pair<Item, WxPoint>>) {
                if (list.isEmpty()) return
                if (list.size == 1) {
                    val p = list[0].first
                    val worldPoly = lPoly.map { fromLocal(it, theta) }
                    val area = areaCentroid(worldPoly).area
                    if (p.size == WxMapPlaceSizes.S && area > 25000f) {
                        // 小店分到大地块：切一半给自己，另一半留给街心绿地。
                        var u0 = Float.MAX_VALUE
                        var u1 = -Float.MAX_VALUE
                        var v0 = Float.MAX_VALUE
                        var v1 = -Float.MAX_VALUE
                        for (pt in lPoly) {
                            u0 = min(u0, pt.x)
                            u1 = max(u1, pt.x)
                            v0 = min(v0, pt.y)
                            v1 = max(v1, pt.y)
                        }
                        val splitU = (u1 - u0) >= (v1 - v0)
                        val cutVal = if (splitU) u0 + (u1 - u0) * 0.48f else v0 + (v1 - v0) * 0.48f
                        val res = splitByLine(
                            lPoly,
                            if (splitU) cutVal else 0f,
                            if (splitU) 0f else cutVal,
                            if (splitU) 1f else 0f,
                            if (splitU) 0f else 1f,
                        )
                        if (res.cut.isNotEmpty() && res.left.size >= 3 && res.right.size >= 3) {
                            localSegs += RawSeg(fromLocal(res.cut[0], theta), fromLocal(res.cut[1], theta), false)
                            val pickLeft = p.hash % 2 == 0
                            registerParcel(if (pickLeft) res.left else res.right, p, theta)
                            pocketCandidates += (if (pickLeft) res.right else res.left).map { fromLocal(it, theta) }
                            return
                        }
                    }
                    registerParcel(lPoly, p, theta)
                    return
                }
                var u0 = Float.MAX_VALUE
                var u1 = -Float.MAX_VALUE
                var v0 = Float.MAX_VALUE
                var v1 = -Float.MAX_VALUE
                for (pt in lPoly) {
                    u0 = min(u0, pt.x)
                    u1 = max(u1, pt.x)
                    v0 = min(v0, pt.y)
                    v1 = max(v1, pt.y)
                }
                val spreadU = list.maxOf { it.second.x } - list.minOf { it.second.x }
                val spreadV = list.maxOf { it.second.y } - list.minOf { it.second.y }
                val splitU = ((u1 - u0) * 1.05f + spreadU * 0.4f) >= ((v1 - v0) + spreadV * 0.4f)
                val phi = (rngCore.next() - 0.5f) * 2f * TILT_BLOCK
                val nX = if (splitU) cos(phi) else -sin(phi)
                val nY = if (splitU) sin(phi) else cos(phi)
                val sorted = list.sortedBy { it.second.x * nX + it.second.y * nY }
                val totalW = sorted.sumOf { it.first.w.toDouble() }.toFloat()
                var acc = 0f
                var splitIdx = 1
                for (i in 0 until sorted.size - 1) {
                    acc += sorted[i].first.w
                    splitIdx = i + 1
                    if (acc >= totalW * 0.44f) break
                }
                val leftItems = sorted.subList(0, splitIdx)
                val rightItems = sorted.subList(splitIdx, sorted.size)
                val leftW = leftItems.sumOf { it.first.w.toDouble() }.toFloat()
                val ratio = (leftW / totalW).coerceIn(0.35f, 0.65f)
                val cutVal = if (splitU) u0 + (u1 - u0) * ratio else v0 + (v1 - v0) * ratio
                // 切线过原轴对齐位置上的点、绕多边形质心那一条转 phi。
                val cp = areaCentroid(lPoly)
                val res = splitByLine(
                    lPoly,
                    if (splitU) cutVal else cp.cx,
                    if (splitU) cp.cy else cutVal,
                    nX,
                    nY,
                )
                if (res.cut.isNotEmpty() && res.left.size >= 3 && res.right.size >= 3) {
                    // 两侧街区共用同一个路名 → 这条切缝就是有名字的路（大道 / 街 / 巷），
                    // 供路级宽度与路名落位用（2026-12-26「镜花大道画成小路」修复）。
                    val leftRoads = leftItems.map { it.first.road }.filter { it.isNotBlank() }.toSet()
                    val rightRoads = rightItems.map { it.first.road }.filter { it.isNotBlank() }.toSet()
                    val sharedRoad = (leftRoads intersect rightRoads).singleOrNull().orEmpty()
                    localSegs += RawSeg(fromLocal(res.cut[0], theta), fromLocal(res.cut[1], theta), false, sharedRoad)
                    splitCore(res.left, leftItems)
                    splitCore(res.right, rightItems)
                } else {
                    for (it in list) registerParcel(lPoly, it.first, theta)
                }
            }
            splitCore(core, localPlaces)

            // ④ 外围：尖角小块 → 街心绿地候选；大块 → 稀疏格子路（越远越淡）。
            val rngS = Lcg(r.group.hash)
            for (sp in suburbs) {
                val wSp = sp.map { fromLocal(it, theta) }
                val info = areaCentroid(wSp)
                if (info.area in 3500f..24000f && minAngleDeg(wSp) < 62f) {
                    pocketCandidates += wSp
                }
                var u0 = Float.MAX_VALUE
                var u1 = -Float.MAX_VALUE
                var v0 = Float.MAX_VALUE
                var v1 = -Float.MAX_VALUE
                for (pt in sp) {
                    u0 = min(u0, pt.x)
                    u1 = max(u1, pt.x)
                    v0 = min(v0, pt.y)
                    v1 = max(v1, pt.y)
                }
                val cSp = areaCentroid(sp)
                val phiG = (rngS.next() - 0.5f) * 2f * TILT_GRID
                val gNX = cos(phiG)
                val gNY = sin(phiG)
                if (u1 - u0 > 200f) {
                    var u = u0 + 175f
                    while (u < u1 - 95f) {
                        val res = splitByLine(sp, u, cSp.cy, gNX, gNY)
                        if (res.cut.isNotEmpty()) localSegs += RawSeg(fromLocal(res.cut[0], theta), fromLocal(res.cut[1], theta), true)
                        u += 185f + rngS.next() * 55f
                    }
                }
                if (v1 - v0 > 200f) {
                    var v = v0 + 175f
                    while (v < v1 - 95f) {
                        val res = splitByLine(sp, cSp.cx, v, -gNY, gNX)
                        if (res.cut.isNotEmpty()) localSegs += RawSeg(fromLocal(res.cut[0], theta), fromLocal(res.cut[1], theta), true)
                        v += 185f + rngS.next() * 55f
                    }
                }
            }
        }

        // ⑤ 兜底：没分到街区的地点（片区切退化等）在原地给一块小街区。
        val placed = blocks.map { it.item.name }.toSet()
        for (item in items) {
            if (item.name in placed) continue
            val half = 90f
            val poly = listOf(
                WxPoint(item.tx - half, item.ty - half),
                WxPoint(item.tx + half, item.ty - half),
                WxPoint(item.tx + half, item.ty + half),
                WxPoint(item.tx - half, item.ty + half),
            )
            val center = warp(WxPoint(item.tx, item.ty))
            blocks += Block(
                item, 0f,
                WxInscribedBox(item.tx, item.ty, half * 1.4f, half * 1.3f),
                poly.map(::warp), center.x, center.y,
            )
        }

        fun distToNearestPlace(wx: Float, wy: Float): Float {
            var minD = Float.MAX_VALUE
            for (b in blocks) {
                val d = hypot(wx - b.cx, wy - b.cy)
                if (d < minD) minD = d
            }
            return minD
        }

        /** 点到线段距离（端点判定「旁边有没有别的路」用）。 */
        fun pointSegDist(px: Float, py: Float, a: WxPoint, b: WxPoint): Float {
            val dx = b.x - a.x
            val dy = b.y - a.y
            val l2 = dx * dx + dy * dy
            val t = if (l2 <= 1e-6f) 0f else (((px - a.x) * dx + (py - a.y) * dy) / l2).coerceIn(0f, 1f)
            return hypot(px - (a.x + dx * t), py - (a.y + dy * t))
        }

        /** 点到多边形边界距离（端点判定「贴不贴楼/街区」用）。 */
        fun pointPolyDist(px: Float, py: Float, poly: List<WxPoint>): Float {
            var minD = Float.MAX_VALUE
            for (i in poly.indices) {
                val d = pointSegDist(px, py, poly[i], poly[(i + 1) % poly.size])
                if (d < minD) minD = d
            }
            return minD
        }

        // ⑥ 街心绿地：离地点够近、不在海里、面积够大的尖角块。
        val pocketParks = ArrayList<List<WxPoint>>()
        val trees = ArrayList<WxTree>()
        for (cp in pocketCandidates) {
            val inset = insetPoly(cp, 13f)
            if (inset.size < 3) continue
            val wPoly = warpPoly(inset)
            val info = areaCentroid(wPoly)
            if (terrain.seaSignedDist(info.cx, info.cy) > -18f) continue
            if (distToNearestPlace(info.cx, info.cy) > 250f) continue
            if (info.area < 1800f) continue
            pocketParks += wPoly
            val rngP = Lcg(hash(cp.joinToString(",") { "${it.x},${it.y}" }))
            val tCount = if (info.area > 9000f) 3 else 2
            for (i in 0 until tCount) {
                val vtx = wPoly[i % wPoly.size]
                val tx = info.cx + (vtx.x - info.cx) * (0.28f + rngP.next() * 0.25f)
                val ty = info.cy + (vtx.y - info.cy) * (0.28f + rngP.next() * 0.25f)
                trees += WxTree(tx, ty, 6.5f + rngP.next() * 2.5f, (rngP.next() * 3f).toInt())
            }
        }

        // ⑦ 路段：切成 ≤48px 小段，warp 后裁到海岸线内，按离地点远近过渡画法。
        // 2026-12-29 两件跟距（用户实报）：远端「突然就没了」+ 右边路接不到滨海大道。
        //   · 接街：端点朝外方向再走 ≤240px 能碰到滨海大道线（seaSignedDist = 0）的，沿直线把
        //     路延长到线上——郊区格子路 / 主干道自然汇进沿海公路，中间不再留一道空档；
        //     接上的端点不收笔。延长段按位置取画法（近城是白路、深处是细灰线）。
        //   · 收笔：接不上海路的「野外端点」在 200px 内先把画法推成细灰线、再淡进纸面——白路
        //     不再 5px 满白硬截断（上一版只给 far>0.15 的段收笔，这些断头正好是"还是白路"的段，
        //     全漏了）。「野外」用通用判据：端点旁边 18px 内没有别的路经过、也不贴着楼/街区
        //     （26px 内）才算——交汇端点不收，免得城里断出豁口。不看世界观、不看离城远近来猜。
        //   · 近处白线加长（用户：建筑周围白线不长）：过渡起点 460（小街）/ 560（主干道），
        //     过渡长度 320px；细灰线保持清晰到 1280 / 1360（离中心），再 160px 淡回纸色。
        fun renderSegments(raw: List<RawSeg>, major: Boolean, allSegs: List<RawSeg>): List<WxRoadSeg> {
            val out = ArrayList<WxRoadSeg>()
            val styleStart = if (major) 560f else 460f
            val styleSpan = 320f
            val greyUntil = if (major) 1360f else 1280f
            val fadeSpan = 160f
            fun farAt(nearD: Float): Float = ((nearD - styleStart) / styleSpan).coerceIn(0f, 1f)
            fun alphaAt(nearD: Float): Float = ((greyUntil + fadeSpan - nearD) / fadeSpan).coerceIn(0f, 1f)
            /** 沿 [outX,outY] 走到滨海大道线上（陆侧 2px）；走不到、或途中会穿楼，返回 null。 */
            fun coastJoinEnd(from: WxPoint, outX: Float, outY: Float): WxPoint? {
                if (terrain.seaSide == null) return null
                var px = from.x
                var py = from.y
                var pd = terrain.seaSignedDist(px, py)
                if (pd >= -2f) return null
                var walked = 0f
                while (walked < 240f) {
                    walked += 14f
                    val x = from.x + outX * walked
                    val y = from.y + outY * walked
                    // 不允许延长线穿过任何街区/楼体（城里端点朝海延伸时最常见）。
                    if (blocks.any { pointInPoly(x, y, it.poly) }) return null
                    val d = terrain.seaSignedDist(x, y)
                    if (d >= -2f) {
                        val f = ((-2f - pd) / (d - pd)).coerceIn(0f, 1f)
                        return WxPoint(px + (x - px) * f, py + (y - py) * f)
                    }
                    px = x
                    py = y
                    pd = d
                }
                return null
            }
            /** 接街延长段切成 ≤48px 小段补进路网（按位置取画法）。 */
            fun addJoin(from: WxPoint, to: WxPoint) {
                val d = hypot(to.x - from.x, to.y - from.y)
                if (d < 6f) return
                val pieces = max(1, kotlin.math.ceil(d / 48f).toInt())
                for (k in 0 until pieces) {
                    val u0 = k.toFloat() / pieces
                    val u1 = (k + 1).toFloat() / pieces
                    val p0 = WxPoint(from.x + (to.x - from.x) * u0, from.y + (to.y - from.y) * u0)
                    val p1 = WxPoint(from.x + (to.x - from.x) * u1, from.y + (to.y - from.y) * u1)
                    val nd = distToNearestPlace((p0.x + p1.x) * 0.5f, (p0.y + p1.y) * 0.5f)
                    val a = alphaAt(nd)
                    if (a < 0.04f) continue
                    out += WxRoadSeg(p0, p1, false, a, far = farAt(nd))
                }
            }
            for (seg in raw) {
                val len = hypot(seg.b.x - seg.a.x, seg.b.y - seg.a.y)
                val steps = max(3, kotlin.math.ceil(len / 48f).toInt())
                // 两端点（warp 后）一次算好：朝外方向给接街用，交汇/野外判定给收笔用。
                val wA = warp(seg.a)
                val wB = warp(seg.b)
                val segLen = hypot(wB.x - wA.x, wB.y - wA.y).coerceAtLeast(1f)
                /** 野外断头判据（通用）：旁边没有别的路经过、也不贴着楼/街区。 */
                fun openEnd(p: WxPoint, wp: WxPoint): Boolean {
                    for (o in allSegs) {
                        if (o === seg) continue
                        if (pointSegDist(p.x, p.y, o.a, o.b) < 18f) return false
                    }
                    for (b in blocks) if (pointPolyDist(wp.x, wp.y, b.poly) < 26f) return false
                    return true
                }
                val openA = openEnd(seg.a, wA)
                val openB = openEnd(seg.b, wB)
                // 接街不看离城远近（近海端的城区路也要接），安全性由「途中不穿楼」保证。
                val joinA = coastJoinEnd(wA, (wA.x - wB.x) / segLen, (wA.y - wB.y) / segLen)
                val joinB = coastJoinEnd(wB, (wB.x - wA.x) / segLen, (wB.y - wA.y) / segLen)
                val taper = minOf(200f, len * 0.35f)
                for (i in 0 until steps) {
                    val t0 = i.toFloat() / steps
                    val t1 = (i + 1).toFloat() / steps
                    val p0 = warp(WxPoint(seg.a.x + (seg.b.x - seg.a.x) * t0, seg.a.y + (seg.b.y - seg.a.y) * t0))
                    val p1 = warp(WxPoint(seg.a.x + (seg.b.x - seg.a.x) * t1, seg.a.y + (seg.b.y - seg.a.y) * t1))
                    val clipped = terrain.clipSegToCoast(p0, p1) ?: continue
                    val mx = (clipped.first.x + clipped.second.x) * 0.5f
                    val my = (clipped.first.y + clipped.second.y) * 0.5f
                    val nearD = distToNearestPlace(mx, my)
                    var far = farAt(nearD)
                    var alpha = alphaAt(nearD)
                    if (taper > 1f) {
                        val along = (t0 + t1) * 0.5f * len
                        var fade = 1f
                        if (joinA == null && openA) fade = minOf(fade, along / taper)
                        if (joinB == null && openB) fade = minOf(fade, (len - along) / taper)
                        fade = fade.coerceIn(0f, 1f)
                        alpha *= fade
                        far = maxOf(far, 1f - fade)
                    }
                    if (alpha < 0.04f) continue
                    out += WxRoadSeg(
                        clipped.first,
                        clipped.second,
                        major,
                        alpha,
                        name = seg.name,
                        level = WxMapRoadLevels.of(seg.name),
                        far = far,
                    )
                }
                joinA?.let { addJoin(wA, it) }
                joinB?.let { addJoin(wB, it) }
            }
            return out
        }
        val allRoadSegs = localSegs + arterialSegs
        val minorRoads = renderSegments(localSegs, false, allRoadSegs)
        val majorRoads = renderSegments(arterialSegs, true, allRoadSegs)

        // ⑧ 主干道两侧补行道树（不盖楼、不扎堆）。
        val rngStreet = Lcg(202611)
        var i = 0
        while (i < majorRoads.size) {
            val r = majorRoads[i]
            i += 2
            // 行道树只沿城里白路种；远景细灰线不补（细线上挂树看着像栅栏）。
            if (r.alpha < 0.68f || r.far > 0.2f) continue
            val dx = r.b.x - r.a.x
            val dy = r.b.y - r.a.y
            val len = hypot(dx, dy).coerceAtLeast(1f)
            val nx = -dy / len
            val ny = dx / len
            val side = if (i % 4 == 0) 1f else -1f
            val tx = (r.a.x + r.b.x) * 0.5f + nx * 16.5f * side
            val ty = (r.a.y + r.b.y) * 0.5f + ny * 16.5f * side
            if (terrain.seaSignedDist(tx, ty) > -18f) continue
            if (blocks.any { pointInPoly(tx, ty, it.poly) }) continue
            if (trees.any { hypot(it.x - tx, it.y - ty) < 34f }) continue
            trees += WxTree(tx, ty, 5.5f + rngStreet.next() * 2.2f, (rngStreet.next() * 3f).toInt())
        }

        // ⑨ 路名：优先贴在「有名字的切缝」上（两侧街区共用同一个 road 名），
        // 这样「镜花大道」会标在真正叫这个名字的路上；没有同名切缝的退回街区边缘。
        val roadLabels = ArrayList<WxRoadLabel>()
        val seenRoads = HashSet<String>()
        val namedSegs = HashMap<String, WxRoadSeg>()
        for (seg in minorRoads + majorRoads) {
            if (seg.name.isBlank() || seg.alpha < 0.35f || seg.far > 0.5f) continue
            val len = hypot(seg.b.x - seg.a.x, seg.b.y - seg.a.y)
            val old = namedSegs[seg.name]
            val oldLen = old?.let { hypot(it.b.x - it.a.x, it.b.y - it.a.y) } ?: -1f
            if (old == null || len > oldLen) namedSegs[seg.name] = seg
        }
        for ((rn, seg) in namedSegs) {
            seenRoads += rn
            var ang = atan2(seg.b.y - seg.a.y, seg.b.x - seg.a.x)
            if (ang > Math.PI.toFloat() / 2f) ang -= Math.PI.toFloat()
            if (ang < -Math.PI.toFloat() / 2f) ang += Math.PI.toFloat()
            val m = WxPoint((seg.a.x + seg.b.x) * 0.5f, (seg.a.y + seg.b.y) * 0.5f - 9f)
            if (terrain.seaSignedDist(m.x, m.y) < -26f) roadLabels += WxRoadLabel(rn, m.x, m.y, ang)
        }
        // 兜底：只在一个街区出现的路名，贴在该街区**未细分**多边形最靠上的长边上。
        for ((item, poly) in labelPolys) {
            val rn = item.road
            if (rn.isBlank() || !seenRoads.add(rn)) continue
            var bestEdge: Pair<WxPoint, WxPoint>? = null
            var bestY = Float.MAX_VALUE
            for (k in poly.indices) {
                val a = poly[k]
                val b = poly[(k + 1) % poly.size]
                if (hypot(a.x - b.x, a.y - b.y) < 55f) continue
                val my = (a.y + b.y) * 0.5f
                if (my < bestY) {
                    bestY = my
                    bestEdge = a to b
                }
            }
            bestEdge?.let { (a, b) ->
                val raw = WxPoint((a.x + b.x) * 0.5f, (a.y + b.y) * 0.5f - 9f)
                val m = warp(raw)
                var ang = atan2(b.y - a.y, b.x - a.x)
                if (ang > Math.PI.toFloat() / 2f) ang -= Math.PI.toFloat()
                if (ang < -Math.PI.toFloat() / 2f) ang += Math.PI.toFloat()
                if (terrain.seaSignedDist(m.x, m.y) < -26f) roadLabels += WxRoadLabel(rn, m.x, m.y, ang)
            }
        }

        // ⑩ 山丘稀疏点缀树。
        val rngHill = Lcg(889911)
        for (b in terrain.hillBlobs) {
            val count = if (b.main) 11 else 6
            repeat(count) {
                val ang = rngHill.next() * Math.PI.toFloat() * 2f
                val rad = sqrt(rngHill.next()) * min(b.rx, b.ry) * 0.85f
                val tx = b.x + cos(ang) * rad
                val ty = b.y + sin(ang) * rad
                if (terrain.seaSignedDist(tx, ty) < -45f && distToNearestPlace(tx, ty) > 105f) {
                    trees += WxTree(tx, ty, 7f + rngHill.next() * 4.5f, (rngHill.next() * 3f).toInt())
                }
            }
        }

        // ⑪ 每个街区的楼体 / 树 / 贴地装饰（古代 / 修仙 / 西幻一族走古代模板，十期）。
        val ancient = WxMapTheme.isAncient(map.theme)
        val props = LinkedHashMap<String, WxPlaceProps>()
        for (blk in blocks) props[blk.item.name] = placeProps(blk, ancient)

        val parcels = blocks.map { WxParcelBlock(it.item.name, it.item.type, it.poly, it.theta, it.box, it.cx, it.cy) }
        return WxMapCity(
            landPoly = landPoly,
            sea = terrain.seaSide?.let { WxSeaShape(it, coastSamples(it), terrain.seaName) },
            hills = terrain.hillBlobs,
            parcels = parcels,
            roadSegs = minorRoads + majorRoads,
            coastRoad = terrain.seaSide?.let { side ->
                // 滨海大道 = 海岸线向陆地侧平行 34px。
                val off = when (side) {
                    "E" -> -34f
                    "W" -> 34f
                    "S" -> -34f
                    else -> 34f
                }
                coastSamples(side).map { p ->
                    if (side == "E" || side == "W") WxPoint(p.x + off, p.y) else WxPoint(p.x, p.y + off)
                }
            },
            pocketParks = pocketParks,
            trees = trees,
            props = props,
            roadLabels = roadLabels,
            districts = districtShapes,
        )
    }

    /** 世界像素多边形 → 归一化多边形。 */
    private fun toNorm(poly: List<WxPoint>): List<WxPoint> =
        poly.map { WxPoint(it.x / WxMapWorld.W, it.y / WxMapWorld.H) }

    // ------------------------------------------------------------------
    // 楼型模板：类型 → 楼体 / 树 / 贴地装饰（局部坐标，按内切框尺寸铺）
    // ------------------------------------------------------------------

    private val VILLA_ACCENT = WxBoxAccent(0xFFF2E2CC, 0xFFDEC4A2, 0xFFC5A57E)
    private val HOSPITAL_ACCENT = WxBoxAccent(0xFFFAFBFD, 0xFFE4EBF2, 0xFFCAD5E2)
    private val BAR_ACCENT = WxBoxAccent(0xFFDFC8BC, 0xFFBE9E90, 0xFF9F7E72)
    private val CINEMA_ACCENT = WxBoxAccent(0xFFDDD7EC, 0xFFBDB4D4, 0xFF9E94B8)
    /** 十期扩组：写字楼冷玻璃 / 砖楼暖褐，玻璃楼不再全是同一个蓝。 */
    private val OFFICE_ACCENT = WxBoxAccent(0xFFD9E4EE, 0xFFAEC3D6, 0xFF8FA9C0)
    private val BRICK_ACCENT = WxBoxAccent(0xFFEADCC8, 0xFFD4BA9C, 0xFFB89B78)

    /** 古代主殿 / 讲堂的等级瓦色：朱红 vs 民居青灰（十期，屋顶不再全城一个颜色）。 */
    private const val ROOF_HALL_RED = 0xFF8A4A3CL
    private const val ROOF_SECT_GLAZE = 0xFF4F6E84L

    /**
     * 楼型模板（九期二期：同类 2~3 个变体，按地点名哈希选，同图两次一致）。
     * 全部在内切框的归一化坐标里摆：du / dv ∈ [-0.5, 0.5] 是中心偏移，wFrac / dFrac 是占内切框宽 / 深的比例。
     * 变体设计的参考是用户给的手绘风设计图：医院有 H 形 / T 形 / 双塔，商务有双塔 + 裙房 / L 形塔，
     * 公寓有平行板楼 / 围合 / L 形，宅邸有主副栋 / 回字 / 主楼 + 双翼。
     *
     * 十期：[ancient] = 古代 / 修仙 / 西幻一族——现代类型归到对应古代形态（COMMON 组不再画
     * 操场 / 停车场 / 遮阳棚），楼朝向 / 高度带小抖动，主殿给重檐 / 台基 / 等级瓦色。
     */
    private fun placeProps(blk: Block, ancient: Boolean): WxPlaceProps {
        val p = blk.item
        val rng = Lcg(p.hash)
        val variant = p.hash % 3
        val theta = blk.theta
        val box = blk.box
        val uC = box.uC
        val vC = box.vC
        val uAvail = box.w
        val vAvail = box.d
        val wideU = uAvail >= vAvail
        val boxes = ArrayList<WxBoxProp>()
        val trees = ArrayList<WxTree>()
        val decals = ArrayList<WxGroundDecal>()

        /** 在内切框里按归一化偏移摆一栋楼（宽 / 深按框的比例，有上下限）。
         *  roofAxis / roofTier / plinth / roofColor 十期新增，语义见 [WxBoxProp]；-1 = 自动（近方形古代楼随机翻屋脊）。 */
        fun addBox(
            du: Float,
            dv: Float,
            wFrac: Float,
            dFrac: Float,
            h: Float,
            style: String = WxBoxProp.STYLE_NORMAL,
            roof: String? = null,
            accent: WxBoxAccent? = null,
            roofAxis: Int = -1,
            roofTier: Boolean = false,
            plinth: Boolean = false,
            roofColor: Long? = null,
        ) {
            // 上限按原型放宽一档：我们的街区比原型大，楼要撑得住地块（否则满地空园区）。
            // 2026-12-27：另按「中心偏移吃掉的余量」收口——du 越贴边，两侧只剩 (0.5-|du|) 的框宽；
            // 比例摆位旧实现不看这条，贴边副楼会先越过内切框、再被 warp 差放大成压路。
            val roomU = (1f - 2f * abs(du)).coerceIn(0.1f, 1f) * uAvail
            val roomV = (1f - 2f * abs(dv)).coerceIn(0.1f, 1f) * vAvail
            val w = max(6f, min(min(wFrac * uAvail, 160f), roomU))
            val d = max(6f, min(min(dFrac * vAvail, 100f), roomV))
            val u = uC + du * uAvail
            val v = vC + dv * vAvail
            // 高度 ±8% 抖动 + 朝向 ±2° 抖动：同一街区里楼不再像尺子排出来的（重檐主殿保持精确定高）。
            val hh = if (roofTier) h else h * (0.92f + rng.next() * 0.16f)
            val thetaJ = if (ancient) 0f else (rng.next() - 0.5f) * 0.07f
            val axis = if (roofAxis >= 0) roofAxis
            else if (
                ancient && style != WxBoxProp.STYLE_GLASS && !roofTier &&
                max(w, d) / min(w, d).coerceAtLeast(1f) < 1.45f && rng.next() < 0.5f
            ) {
                1
            } else {
                0
            }
            val pt = warp(fromLocal(WxPoint(u, v), theta))
            boxes += WxBoxProp(
                u, v, w, d, hh, theta + thetaJ,
                baseY = pt.y + d * 0.35f,
                style = style, roof = roof, accent = accent,
                roofAxis = axis, roofTier = roofTier, plinth = plinth, roofColor = roofColor,
            )
        }

        // 古代 / 修仙 / 西幻：现代类型归到对应古代形态（贴模板不穿帮）。
        val effectiveType = if (ancient) {
            when (p.type) {
                "restaurant", "bar", "cafe", "shop" -> "teahouse"
                "cinema" -> "stage"
                "gym" -> "arena"
                "hotel", "apartment", "station" -> "inn"
                "hospital" -> "clinic"
                else -> p.type
            }
        } else {
            p.type
        }

        fun addTree(du: Float, dv: Float, r: Float) {
            val pt = warp(fromLocal(WxPoint(uC + du * uAvail, vC + dv * vAvail), theta))
            trees += WxTree(pt.x, pt.y, r, (rng.next() * 3f).toInt())
        }

        fun addTrees(vararg spots: Triple<Float, Float, Float>) {
            for ((su, sv, sr) in spots) addTree(su, sv, sr)
        }

        fun plaza(wFrac: Float, dFrac: Float) {
            decals += WxGroundDecal(WxGroundDecal.OPEN_PLAZA, uC, vC, uAvail * wFrac, vAvail * dFrac, theta)
        }

        when (effectiveType) {
            "apartment", "hotel" -> {
                val big = p.size == WxMapPlaceSizes.L || min(uAvail, vAvail) > 132f
                when {
                    // v1 围合式：上下两条长板 + 左右两条短板，中间一棵树（大地块才摆得开）。
                    variant == 1 && big -> {
                        addBox(0f, -0.30f, 0.70f, 0.16f, 30f)
                        addBox(0f, 0.30f, 0.70f, 0.16f, 26f)
                        addBox(-0.38f, 0f, 0.14f, 0.42f, 28f)
                        addBox(0.38f, 0f, 0.14f, 0.42f, 28f)
                        addTrees(Triple(-0.12f, 0.02f, 8.5f), Triple(0.14f, -0.06f, 7.5f))
                    }
                    // v2 L 形：一条横板 + 一条竖板成 L，再一栋独立的。
                    variant == 2 && big -> {
                        addBox(-0.20f, -0.28f, 0.48f, 0.16f, 30f)
                        addBox(-0.36f, 0.06f, 0.14f, 0.52f, 28f)
                        addBox(0.22f, 0.22f, 0.42f, 0.16f, 26f)
                        addTrees(Triple(0.26f, -0.22f, 8f), Triple(-0.02f, 0.30f, 7.5f))
                    }
                    // v0 平行板楼（小地块走紧凑摆法）。
                    big && wideU -> {
                        addBox(-0.24f, -0.25f, 0.38f, 0.22f, 30f)
                        addBox(0.22f, -0.25f, 0.40f, 0.22f, 34f)
                        addBox(-0.24f, 0.24f, 0.38f, 0.22f, 28f)
                        addBox(0.22f, 0.24f, 0.36f, 0.22f, 26f)
                        addTrees(Triple(0f, 0f, 8.5f), Triple(-0.42f, 0f, 7.5f), Triple(0.42f, 0f, 7.5f))
                    }
                    big -> {
                        addBox(-0.24f, -0.26f, 0.28f, 0.36f, 30f)
                        addBox(0.24f, -0.24f, 0.28f, 0.38f, 34f)
                        addBox(-0.24f, 0.25f, 0.28f, 0.34f, 28f)
                        addBox(0.24f, 0.24f, 0.28f, 0.34f, 26f)
                        addTrees(Triple(0f, 0f, 8.5f), Triple(0f, -0.40f, 7.5f), Triple(0f, 0.40f, 7.5f))
                    }
                    variant == 0 || wideU -> {
                        addBox(-0.20f, -0.24f, 0.42f, 0.24f, 26f)
                        addBox(0.24f, -0.24f, 0.32f, 0.24f, 28f)
                        addBox(-0.08f, 0.22f, 0.56f, 0.24f, 24f)
                        addTrees(Triple(0.34f, 0.22f, 7f), Triple(-0.38f, 0f, 7f))
                    }
                    else -> {
                        addBox(-0.24f, -0.18f, 0.28f, 0.46f, 26f)
                        addBox(0.22f, -0.24f, 0.38f, 0.24f, 28f)
                        addBox(0.22f, 0.22f, 0.38f, 0.24f, 24f)
                        addTrees(Triple(0f, 0.04f, 7.5f), Triple(-0.24f, 0.34f, 7f))
                    }
                }
            }
            "house", "courtyard" -> when (variant) {
                // v1 回字：四栋小坡顶房围一个院子。
                1 -> {
                    addBox(-0.26f, -0.28f, 0.30f, 0.22f, 18f, WxBoxProp.STYLE_VILLA)
                    addBox(0.28f, -0.28f, 0.28f, 0.22f, 18f, WxBoxProp.STYLE_VILLA)
                    addBox(-0.26f, 0.30f, 0.28f, 0.20f, 16f, WxBoxProp.STYLE_VILLA)
                    addBox(0.28f, 0.30f, 0.28f, 0.20f, 16f, WxBoxProp.STYLE_VILLA)
                    addTrees(Triple(0f, 0f, 9f), Triple(-0.04f, -0.10f, 7f))
                }
                // v2 主楼 + 两翼。
                2 -> {
                    addBox(-0.06f, -0.10f, 0.50f, 0.34f, 22f, WxBoxProp.STYLE_VILLA)
                    addBox(-0.40f, 0.20f, 0.14f, 0.40f, 14f, WxBoxProp.STYLE_VILLA)
                    addBox(0.30f, 0.28f, 0.30f, 0.16f, 14f, WxBoxProp.STYLE_VILLA)
                    addTrees(Triple(0.30f, -0.30f, 8f), Triple(-0.36f, -0.30f, 8f), Triple(0.02f, 0.36f, 7f))
                }
                // v0 主栋 + 一角小栋。
                else -> {
                    addBox(-0.06f, -0.10f, 0.46f, 0.30f, 20f, WxBoxProp.STYLE_VILLA)
                    addBox(0.26f, 0.22f, 0.26f, 0.22f, 14f, WxBoxProp.STYLE_VILLA)
                    addTrees(Triple(-0.38f, -0.34f, 8f), Triple(0.36f, -0.32f, 8f), Triple(-0.36f, 0.30f, 8.5f), Triple(0.04f, 0.34f, 7f))
                }
            }
            "park", "square" -> when (variant) {
                // v1 没水：两座亭子 + 一片林子。
                1 -> {
                    plaza(0.7f, 0.66f)
                    addBox(-0.22f, -0.14f, 0.16f, 0.16f, 11f, WxBoxProp.STYLE_VILLA)
                    addBox(0.26f, 0.20f, 0.14f, 0.14f, 11f, WxBoxProp.STYLE_VILLA)
                    addTrees(
                        Triple(-0.36f, -0.34f, 10f), Triple(-0.06f, -0.40f, 9.5f), Triple(0.30f, -0.36f, 10.5f), Triple(0.42f, -0.02f, 9f),
                        Triple(-0.40f, 0.16f, 10f), Triple(-0.14f, 0.36f, 9f), Triple(0.12f, 0.10f, 8.5f), Triple(0.40f, 0.34f, 8.5f),
                        Triple(0.02f, 0.36f, 9.5f), Triple(-0.10f, 0.12f, 8f),
                    )
                }
                // v0 池塘 + 一座亭子 + 一圈树。
                else -> {
                    decals += WxGroundDecal(WxGroundDecal.PARK_POND, uC, vC, theta = theta, ru = uAvail * 0.42f, rv = vAvail * 0.40f)
                    addBox(0.18f, -0.16f, 0.14f, 0.14f, 11f, WxBoxProp.STYLE_VILLA)
                    addTrees(
                        Triple(-0.36f, -0.32f, 10f), Triple(-0.10f, -0.38f, 9f), Triple(0.32f, -0.34f, 10.5f), Triple(0.40f, 0f, 9f),
                        Triple(-0.38f, 0.18f, 10f), Triple(-0.14f, 0.34f, 9f), Triple(0.26f, 0.32f, 10f), Triple(0.38f, 0.22f, 8.5f),
                    )
                }
            }
            "school" -> if (ancient) {
                // 书院 / 太学（十期）：围墙 + 门楼 + 大成殿（重檐朱瓦 + 台基）+ 两侧厢房 + 古树，没有操场。
                plaza(0.9f, 0.84f)
                decals += WxGroundDecal(WxGroundDecal.WALL_RING, uC, vC, uAvail * 0.94f, vAvail * 0.88f, theta)
                addBox(0f, -0.34f, 0.32f, 0.12f, 13f)
                addBox(0f, 0.02f, 0.5f, 0.26f, 24f, roofTier = true, plinth = true, roofColor = ROOF_HALL_RED)
                addBox(-0.32f, 0.06f, 0.2f, 0.26f, 15f)
                addBox(0.32f, 0.06f, 0.2f, 0.26f, 15f)
                addTrees(Triple(-0.4f, -0.26f, 9f), Triple(0.4f, -0.24f, 8.5f), Triple(0f, 0.36f, 7.5f))
            } else when (variant) {
                // v1 工字：上板 + 两条竖板，操场在一侧。
                1 -> {
                    decals += WxGroundDecal(WxGroundDecal.TRACK, uC + uAvail * 0.26f, vC + vAvail * 0.22f, uAvail * 0.40f, vAvail * 0.52f, theta)
                    addBox(-0.10f, -0.30f, 0.60f, 0.16f, 26f)
                    addBox(-0.34f, 0.02f, 0.14f, 0.46f, 24f)
                    addBox(0.10f, 0.02f, 0.14f, 0.46f, 24f)
                    addTrees(Triple(-0.12f, 0.04f, 7.5f), Triple(-0.40f, -0.30f, 7.5f))
                }
                else -> if (wideU) {
                    decals += WxGroundDecal(WxGroundDecal.TRACK, uC - uAvail * 0.22f, vC + vAvail * 0.04f, uAvail * 0.44f, vAvail * 0.62f, theta)
                    addBox(0.24f, -0.24f, 0.42f, 0.22f, 26f)
                    addBox(0.34f, 0.18f, 0.20f, 0.42f, 22f)
                    addTrees(Triple(0.04f, 0.32f, 7.5f), Triple(-0.42f, -0.34f, 7.5f))
                } else {
                    decals += WxGroundDecal(WxGroundDecal.TRACK, uC, vC + vAvail * 0.22f, uAvail * 0.68f, vAvail * 0.42f, theta)
                    addBox(-0.04f, -0.28f, 0.56f, 0.20f, 26f)
                    addBox(0.28f, -0.04f, 0.22f, 0.36f, 22f)
                    addTrees(Triple(-0.34f, -0.02f, 7.5f), Triple(0.34f, 0.34f, 7.5f))
                }
            }
            "hospital" -> when (variant) {
                // v1 T 形：横主楼 + 中间一竖翼。
                1 -> {
                    addBox(0f, -0.20f, 0.72f, 0.20f, 36f, roof = WxBoxProp.ROOF_HOSPITAL, accent = HOSPITAL_ACCENT)
                    addBox(0f, 0.14f, 0.24f, 0.50f, 28f, accent = HOSPITAL_ACCENT)
                    addTrees(Triple(-0.38f, 0.26f, 7.5f), Triple(0.38f, 0.26f, 7.5f))
                }
                // v2 双塔 + 裙房。
                2 -> {
                    addBox(0f, 0.14f, 0.68f, 0.26f, 18f, accent = HOSPITAL_ACCENT)
                    addBox(-0.20f, -0.16f, 0.26f, 0.34f, 44f, roof = WxBoxProp.ROOF_HOSPITAL, accent = HOSPITAL_ACCENT)
                    addBox(0.22f, -0.10f, 0.24f, 0.30f, 36f, accent = HOSPITAL_ACCENT)
                    addTrees(Triple(-0.42f, -0.32f, 7.5f), Triple(0.42f, -0.34f, 7.5f), Triple(0f, 0.40f, 7f))
                }
                // v0 H 形：横主楼 + 两竖翼。
                else -> {
                    addBox(0f, -0.14f, 0.64f, 0.24f, 34f, roof = WxBoxProp.ROOF_HOSPITAL, accent = HOSPITAL_ACCENT)
                    addBox(-0.26f, 0.18f, 0.22f, 0.36f, 25f, accent = HOSPITAL_ACCENT)
                    addBox(0.26f, 0.18f, 0.22f, 0.36f, 25f, accent = HOSPITAL_ACCENT)
                    addTrees(Triple(-0.42f, -0.32f, 7.5f), Triple(0.42f, -0.32f, 7.5f), Triple(0f, 0.36f, 7f))
                }
            }
            "work" -> when (variant) {
                // v1 L 形玻璃塔 + 裙房。
                1 -> {
                    plaza(0.9f, 0.86f)
                    addBox(0.06f, 0.16f, 0.64f, 0.30f, 20f)
                    addBox(-0.24f, -0.10f, 0.24f, 0.56f, 60f, WxBoxProp.STYLE_GLASS, accent = OFFICE_ACCENT)
                    addBox(0.12f, -0.30f, 0.44f, 0.18f, 48f, WxBoxProp.STYLE_GLASS)
                    addTrees(Triple(0.40f, 0.28f, 7.5f), Triple(-0.42f, 0.32f, 7.5f))
                }
                // v2 单塔 + 裙房。
                2 -> {
                    plaza(0.92f, 0.88f)
                    addBox(0f, 0.14f, 0.72f, 0.34f, 22f)
                    addBox(0.02f, -0.14f, 0.40f, 0.38f, 64f, WxBoxProp.STYLE_GLASS, roof = WxBoxProp.ROOF_SKYLIGHT, accent = OFFICE_ACCENT)
                    addTrees(Triple(-0.40f, -0.26f, 7.5f), Triple(0.40f, -0.30f, 7.5f))
                }
                // v0 双玻璃塔。
                else -> {
                    plaza(0.88f, 0.84f)
                    addBox(-0.16f, -0.10f, 0.32f, 0.28f, 56f, WxBoxProp.STYLE_GLASS, accent = OFFICE_ACCENT)
                    addBox(0.20f, 0.12f, 0.28f, 0.26f, 42f, WxBoxProp.STYLE_GLASS)
                    addTrees(Triple(-0.38f, 0.28f, 7.5f), Triple(0.38f, -0.28f, 7.5f))
                }
            }
            "market" -> if (ancient) {
                // 市集（十期）：硬质广场 + 两排对向摊棚 + 市门牌楼，没有停车场和车位线。
                plaza(0.94f, 0.9f)
                decals += WxGroundDecal(WxGroundDecal.STALL_ROW, uC, vC - vAvail * 0.16f, theta = theta, len = uAvail * 0.68f)
                decals += WxGroundDecal(WxGroundDecal.STALL_ROW, uC, vC + vAvail * 0.2f, theta = theta, len = uAvail * 0.68f)
                addBox(0f, -0.4f, 0.3f, 0.12f, 13f)
                addTrees(Triple(-0.42f, 0.38f, 7f), Triple(0.42f, 0.4f, 7f))
            } else when (variant) {
                // v1 U 形：两竖一横，中间是停车场。
                1 -> {
                    plaza(0.92f, 0.88f)
                    decals += WxGroundDecal(WxGroundDecal.PARKING, uC, vC + vAvail * 0.10f, uAvail * 0.36f, vAvail * 0.40f, theta)
                    addBox(-0.30f, 0.04f, 0.18f, 0.56f, 24f, roof = WxBoxProp.ROOF_SKYLIGHT)
                    addBox(0.30f, 0.04f, 0.18f, 0.56f, 24f)
                    addBox(0f, 0.30f, 0.60f, 0.16f, 22f)
                    addTrees(Triple(-0.42f, -0.36f, 8f), Triple(0.42f, 0.42f, 7.5f))
                }
                // v2 大块 + 天窗 + 一角副楼。
                2 -> {
                    plaza(0.92f, 0.88f)
                    decals += WxGroundDecal(WxGroundDecal.PARKING, uC - uAvail * 0.20f, vC + vAvail * 0.26f, uAvail * 0.40f, vAvail * 0.30f, theta)
                    addBox(-0.08f, -0.12f, 0.62f, 0.40f, 28f, roof = WxBoxProp.ROOF_SKYLIGHT)
                    addBox(0.32f, 0.26f, 0.22f, 0.22f, 18f)
                    addTrees(Triple(-0.40f, 0.36f, 8f), Triple(0.42f, -0.36f, 7.5f))
                }
                // v0 主楼 + 副楼 + 停车位。
                else -> {
                    plaza(0.92f, 0.88f)
                    if (wideU) {
                        decals += WxGroundDecal(WxGroundDecal.PARKING, uC - uAvail * 0.25f, vC + vAvail * 0.18f, uAvail * 0.36f, vAvail * 0.38f, theta)
                        addBox(0.10f, -0.22f, 0.56f, 0.26f, 26f, roof = WxBoxProp.ROOF_SKYLIGHT)
                        addBox(0.30f, 0.18f, 0.24f, 0.40f, 22f)
                    } else {
                        decals += WxGroundDecal(WxGroundDecal.PARKING, uC - uAvail * 0.18f, vC + vAvail * 0.24f, uAvail * 0.44f, vAvail * 0.32f, theta)
                        addBox(0.04f, -0.24f, 0.56f, 0.24f, 26f, roof = WxBoxProp.ROOF_SKYLIGHT)
                        addBox(0.24f, 0.16f, 0.24f, 0.42f, 22f)
                    }
                    addTrees(Triple(-0.42f, -0.28f, 8f), Triple(0.42f, 0.34f, 7.5f))
                }
            }
            "station" -> {
                decals += WxGroundDecal(WxGroundDecal.STATION_RAILS, uC, vC + 16f, theta = theta, len = uAvail * 0.96f)
                addBox(0f, -0.12f, 0.56f, 0.24f, 22f, WxBoxProp.STYLE_GLASS, roof = WxBoxProp.ROOF_SKYLIGHT)
                addTrees(Triple(-0.38f, 0.32f, 7f), Triple(0.38f, 0.32f, 7f))
            }
            "cafe", "restaurant" -> when (variant) {
                // v1 主楼 + 遮阳棚 + 一间玻璃小房。
                1 -> {
                    decals += WxGroundDecal(WxGroundDecal.OPEN_PLAZA, uC, vC, min(110f, uAvail * 0.9f), min(90f, vAvail * 0.86f), theta)
                    decals += WxGroundDecal(WxGroundDecal.CAFE_TABLES, uC - uAvail * 0.14f, vC + 22f, theta = theta)
                    addBox(-0.12f, -0.10f, 0.44f, 0.28f, 18f, roof = WxBoxProp.ROOF_AWNING, accent = BRICK_ACCENT)
                    addBox(0.30f, 0.16f, 0.20f, 0.24f, 14f, WxBoxProp.STYLE_GLASS)
                    addTrees(Triple(-0.36f, 0.20f, 7f))
                }
                else -> {
                    decals += WxGroundDecal(WxGroundDecal.OPEN_PLAZA, uC, vC, min(82f, uAvail * 0.85f), min(72f, vAvail * 0.82f), theta)
                    decals += WxGroundDecal(WxGroundDecal.CAFE_TABLES, uC, vC + 20f, theta = theta)
                    addBox(0f, -0.08f, 0.46f, 0.30f, 18f, roof = WxBoxProp.ROOF_AWNING, accent = VILLA_ACCENT)
                    addTrees(Triple(-0.32f, 0.16f, 7f))
                }
            }
            "shop" -> when (variant) {
                // v1 两栋并排的小铺。
                1 -> {
                    decals += WxGroundDecal(WxGroundDecal.OPEN_PLAZA, uC, vC, min(110f, uAvail * 0.9f), min(90f, vAvail * 0.86f), theta)
                    addBox(-0.18f, -0.06f, 0.36f, 0.30f, 18f, roof = WxBoxProp.ROOF_AWNING)
                    addBox(0.24f, 0.10f, 0.30f, 0.26f, 16f, roof = WxBoxProp.ROOF_AWNING)
                    addTrees(Triple(0.26f, -0.30f, 7f), Triple(-0.38f, 0.28f, 7f))
                }
                else -> {
                    decals += WxGroundDecal(WxGroundDecal.OPEN_PLAZA, uC, vC, min(84f, uAvail * 0.85f), min(72f, vAvail * 0.82f), theta)
                    addBox(0f, -0.06f, 0.48f, 0.32f, 18f, roof = WxBoxProp.ROOF_AWNING)
                    addTrees(Triple(0.32f, 0.18f, 7f))
                }
            }
            "bar" -> when (variant) {
                // v1 主楼 + 一间玻璃小房。
                1 -> {
                    decals += WxGroundDecal(WxGroundDecal.OPEN_PLAZA, uC, vC, min(104f, uAvail * 0.88f), min(88f, vAvail * 0.84f), theta)
                    addBox(-0.08f, -0.06f, 0.44f, 0.30f, 20f, accent = BAR_ACCENT)
                    addBox(0.30f, 0.18f, 0.18f, 0.20f, 24f, WxBoxProp.STYLE_GLASS)
                    addTrees(Triple(-0.32f, 0.20f, 6.5f), Triple(0.30f, -0.28f, 6.5f))
                }
                else -> {
                    decals += WxGroundDecal(WxGroundDecal.OPEN_PLAZA, uC, vC, min(78f, uAvail * 0.85f), min(68f, vAvail * 0.82f), theta)
                    addBox(0f, -0.06f, 0.46f, 0.30f, 20f, accent = BAR_ACCENT)
                    addTrees(Triple(-0.32f, 0.18f, 6.5f), Triple(0.32f, -0.18f, 6.5f))
                }
            }
            "cinema", "gym" -> when (variant) {
                // v1 宽厅 + 玻璃门厅。
                1 -> {
                    plaza(0.88f, 0.84f)
                    addBox(-0.06f, -0.10f, 0.60f, 0.36f, 28f, roof = WxBoxProp.ROOF_SKYLIGHT, accent = CINEMA_ACCENT)
                    addBox(0.28f, 0.24f, 0.24f, 0.22f, 16f, WxBoxProp.STYLE_GLASS)
                    addTrees(Triple(-0.38f, 0.30f, 7f), Triple(0.40f, -0.34f, 7f))
                }
                else -> {
                    plaza(0.86f, 0.82f)
                    addBox(-0.10f, -0.10f, 0.46f, 0.32f, 28f, accent = CINEMA_ACCENT)
                    addBox(0.24f, 0.14f, 0.24f, 0.26f, 18f, WxBoxProp.STYLE_GLASS)
                    addTrees(Triple(-0.36f, 0.28f, 7f))
                }
            }
            // ----- 古代 / 修仙 / 西幻专属形态（2026-12-26）：每类有自己的院落与体量，不再借用现代模板 -----
            "inn" -> when (variant) {
                // v1 L 形：前堂 + 后院一排厢房 + 外摆茶座。
                1 -> {
                    plaza(0.86f, 0.80f)
                    addBox(-0.16f, -0.18f, 0.42f, 0.26f, 20f)
                    addBox(-0.34f, 0.16f, 0.16f, 0.48f, 15f)
                    addBox(0.22f, 0.20f, 0.34f, 0.18f, 13f)
                    decals += WxGroundDecal(WxGroundDecal.CAFE_TABLES, uC + uAvail * 0.18f, vC - vAvail * 0.34f, theta = theta)
                    addTrees(Triple(0.38f, -0.32f, 7f), Triple(-0.30f, 0.36f, 6.5f))
                }
                // v0 回字院：门楼 + 两厢 + 后院，一圈围墙。
                else -> {
                    decals += WxGroundDecal(WxGroundDecal.WALL_RING, uC, vC, uAvail * 0.92f, vAvail * 0.86f, theta)
                    addBox(0f, -0.34f, 0.34f, 0.12f, 14f)
                    addBox(-0.30f, 0.04f, 0.18f, 0.40f, 15f)
                    addBox(0.30f, 0.04f, 0.18f, 0.40f, 15f)
                    addBox(0f, 0.30f, 0.40f, 0.16f, 14f)
                    addTrees(Triple(0f, 0.02f, 7.5f))
                }
            }
            "sect" -> when (variant) {
                // v1 中轴大殿 + 双塔（十期：大殿重檐 + 青琉璃瓦 + 台基）。
                1 -> {
                    plaza(0.96f, 0.90f)
                    addBox(0f, -0.10f, 0.46f, 0.30f, 34f, roofTier = true, plinth = true, roofColor = ROOF_SECT_GLAZE)
                    addBox(-0.34f, 0.18f, 0.16f, 0.16f, 30f, roofTier = true)
                    addBox(0.34f, 0.18f, 0.16f, 0.16f, 30f, roofTier = true)
                    addBox(0f, -0.40f, 0.30f, 0.10f, 13f)
                    addTrees(Triple(-0.42f, -0.36f, 8f), Triple(0.42f, -0.36f, 8f))
                }
                // v0 主殿（抬高台基）+ 左右配殿 + 山门。
                else -> {
                    plaza(0.96f, 0.90f)
                    decals += WxGroundDecal(WxGroundDecal.RAISED_STAGE, uC, vC - vAvail * 0.16f, uAvail * 0.56f, vAvail * 0.34f, theta)
                    addBox(0f, -0.18f, 0.44f, 0.26f, 32f, roofTier = true, roofColor = ROOF_SECT_GLAZE)
                    addBox(-0.34f, 0.10f, 0.20f, 0.26f, 18f)
                    addBox(0.34f, 0.10f, 0.20f, 0.26f, 18f)
                    addBox(0f, -0.42f, 0.28f, 0.10f, 12f)
                    addTrees(Triple(-0.44f, -0.34f, 8f), Triple(0.44f, -0.34f, 8f), Triple(0f, 0.40f, 7f))
                }
            }
            "cave" -> {
                // 洞府：贴山壁的岩壁 + 洞口小屋 + 两间附属。
                decals += WxGroundDecal(WxGroundDecal.ROCK_FACE, uC, vC - vAvail * 0.30f, uAvail * 0.92f, vAvail * 0.34f, theta)
                addBox(0f, 0.10f, 0.30f, 0.24f, 15f)
                addBox(0.30f, 0.30f, 0.18f, 0.16f, 11f)
                addTrees(Triple(-0.36f, 0.30f, 8f), Triple(0.40f, -0.06f, 7f), Triple(-0.30f, -0.10f, 6.5f))
            }
            "yamen" -> when (variant) {
                // v1 门楼 + 中堂（十期：重檐朱瓦 + 台基）+ 后堂 + 围墙。
                1 -> {
                    decals += WxGroundDecal(WxGroundDecal.WALL_RING, uC, vC, uAvail * 0.94f, vAvail * 0.88f, theta)
                    addBox(0f, -0.34f, 0.36f, 0.14f, 15f)
                    addBox(0f, -0.04f, 0.52f, 0.24f, 22f, roofTier = true, plinth = true, roofColor = ROOF_HALL_RED)
                    addBox(0f, 0.30f, 0.40f, 0.18f, 19f)
                    addTrees(Triple(-0.30f, 0.12f, 7.5f), Triple(0.30f, 0.12f, 7.5f))
                }
                // v0 两进院。
                else -> {
                    decals += WxGroundDecal(WxGroundDecal.OPEN_PLAZA, uC, vC, uAvail * 0.9f, vAvail * 0.82f, theta)
                    decals += WxGroundDecal(WxGroundDecal.WALL_RING, uC, vC, uAvail * 0.86f, vAvail * 0.80f, theta)
                    addBox(0f, -0.28f, 0.30f, 0.14f, 14f)
                    addBox(-0.22f, 0.06f, 0.26f, 0.22f, 20f)
                    addBox(0.24f, 0.18f, 0.22f, 0.20f, 17f)
                    addTrees(Triple(0.34f, -0.32f, 7f))
                }
            }
            "stage" -> when (variant) {
                // v1 大戏台 + 看台矮棚。
                1 -> {
                    plaza(0.9f, 0.84f)
                    decals += WxGroundDecal(WxGroundDecal.RAISED_STAGE, uC, vC - vAvail * 0.14f, uAvail * 0.58f, vAvail * 0.40f, theta)
                    addBox(0f, -0.14f, 0.40f, 0.26f, 18f)
                    addBox(0f, 0.34f, 0.46f, 0.14f, 8f)
                    addTrees(Triple(-0.38f, 0.20f, 7f), Triple(0.38f, 0.20f, 7f))
                }
                // v0 小戏台。
                else -> {
                    decals += WxGroundDecal(WxGroundDecal.RAISED_STAGE, uC, vC, uAvail * 0.50f, vAvail * 0.42f, theta)
                    addBox(0f, -0.04f, 0.34f, 0.24f, 16f)
                    addTrees(Triple(0.34f, 0.30f, 6.5f), Triple(-0.36f, -0.28f, 7f))
                }
            }
            "teahouse" -> when (variant) {
                // v1 两层主楼 + 外摆茶座 + 小厨房。
                1 -> {
                    plaza(0.84f, 0.80f)
                    addBox(0f, -0.14f, 0.46f, 0.28f, 26f)
                    addBox(0.30f, 0.22f, 0.20f, 0.16f, 12f)
                    decals += WxGroundDecal(WxGroundDecal.CAFE_TABLES, uC - uAvail * 0.16f, vC + vAvail * 0.24f, theta = theta)
                    addTrees(Triple(-0.34f, 0.24f, 7f))
                }
                // v0 紧凑茶楼 + 门前茶座。
                else -> {
                    plaza(0.8f, 0.76f)
                    addBox(0f, -0.10f, 0.42f, 0.26f, 24f)
                    decals += WxGroundDecal(WxGroundDecal.CAFE_TABLES, uC, vC + 24f, theta = theta)
                    addTrees(Triple(0.32f, 0.20f, 6.5f), Triple(-0.32f, 0.22f, 7f))
                }
            }
            "spring" -> when (variant) {
                // v1 双泉眼 + 石亭。
                1 -> {
                    decals += WxGroundDecal(WxGroundDecal.PARK_POND, uC - uAvail * 0.10f, vC, theta = theta, ru = uAvail * 0.34f, rv = vAvail * 0.30f)
                    addBox(0.24f, -0.18f, 0.16f, 0.14f, 11f, WxBoxProp.STYLE_VILLA)
                    addTrees(Triple(-0.38f, 0.28f, 8f), Triple(0.36f, 0.30f, 7.5f))
                }
                // v0 灵泉池 + 小石亭。
                else -> {
                    decals += WxGroundDecal(WxGroundDecal.PARK_POND, uC, vC, theta = theta, ru = uAvail * 0.40f, rv = vAvail * 0.34f)
                    addBox(0.26f, -0.26f, 0.14f, 0.12f, 10f, WxBoxProp.STYLE_VILLA)
                    addTrees(Triple(-0.36f, -0.28f, 7f), Triple(0.30f, 0.28f, 8f), Triple(-0.34f, 0.30f, 7.5f))
                }
            }
            "pavilion" -> {
                // 单独一座亭：小台子 + 亭子 + 两棵树，不铺大片广场。
                plaza(0.62f, 0.58f)
                addBox(0f, 0f, 0.22f, 0.20f, 13f, WxBoxProp.STYLE_VILLA)
                addTrees(Triple(-0.34f, 0.26f, 7f), Triple(0.34f, 0.24f, 7f))
            }
            "arena" -> when (variant) {
                // v1 演武场 + 观礼台 + 两侧兵器架。
                1 -> {
                    plaza(0.94f, 0.88f)
                    decals += WxGroundDecal(WxGroundDecal.RAISED_STAGE, uC, vC, uAvail * 0.56f, vAvail * 0.46f, theta)
                    addBox(0f, -0.36f, 0.30f, 0.12f, 12f)
                    addBox(-0.34f, 0.24f, 0.10f, 0.20f, 8f)
                    addBox(0.34f, 0.24f, 0.10f, 0.20f, 8f)
                    addTrees(Triple(-0.42f, -0.34f, 7f), Triple(0.42f, -0.34f, 7f))
                }
                // v0 擂台 + 兵器架。
                else -> {
                    plaza(0.92f, 0.86f)
                    decals += WxGroundDecal(WxGroundDecal.RAISED_STAGE, uC, vC + vAvail * 0.06f, uAvail * 0.50f, vAvail * 0.40f, theta)
                    addBox(-0.34f, -0.28f, 0.12f, 0.22f, 8f)
                    addBox(0.34f, -0.28f, 0.12f, 0.22f, 8f)
                    addTrees(Triple(0f, -0.38f, 7f))
                }
            }
            "alchemy" -> when (variant) {
                // v1 丹房 + 丹炉 + 库房。
                1 -> {
                    plaza(0.84f, 0.80f)
                    addBox(0f, -0.24f, 0.42f, 0.24f, 18f)
                    decals += WxGroundDecal(WxGroundDecal.FURNACE, uC + uAvail * 0.06f, vC + vAvail * 0.20f, uAvail * 0.22f, vAvail * 0.22f, theta)
                    addBox(0.30f, 0.16f, 0.20f, 0.18f, 12f)
                    addTrees(Triple(-0.36f, 0.22f, 7f))
                }
                // v0 两间小院 + 丹炉。
                else -> {
                    plaza(0.8f, 0.76f)
                    addBox(-0.18f, -0.20f, 0.34f, 0.22f, 17f)
                    addBox(0.26f, -0.10f, 0.24f, 0.20f, 14f)
                    decals += WxGroundDecal(WxGroundDecal.FURNACE, uC - uAvail * 0.10f, vC + vAvail * 0.24f, uAvail * 0.18f, vAvail * 0.18f, theta)
                    addTrees(Triple(0.34f, 0.28f, 6.5f))
                }
            }
            "clinic" -> when (variant) {
                // v1 前堂 + 左右药库。
                1 -> {
                    plaza(0.82f, 0.78f)
                    addBox(0f, -0.18f, 0.42f, 0.26f, 18f)
                    addBox(-0.28f, 0.24f, 0.26f, 0.20f, 13f)
                    addBox(0.28f, 0.24f, 0.22f, 0.18f, 12f)
                    addTrees(Triple(0.36f, -0.28f, 7f))
                }
                // v0 前堂 + 药库小院。
                else -> {
                    plaza(0.78f, 0.74f)
                    addBox(-0.10f, -0.14f, 0.40f, 0.24f, 17f)
                    addBox(0.28f, 0.18f, 0.24f, 0.18f, 12f)
                    addTrees(Triple(-0.34f, 0.20f, 7f), Triple(-0.36f, -0.26f, 6.5f))
                }
            }
            "temple" -> when (variant) {
                // v1 山门 + 主殿（十期：重檐朱瓦 + 台基）+ 双塔。
                1 -> {
                    plaza(0.92f, 0.86f)
                    addBox(0f, -0.38f, 0.32f, 0.12f, 13f)
                    addBox(0f, -0.02f, 0.46f, 0.26f, 26f, roofTier = true, plinth = true, roofColor = ROOF_HALL_RED)
                    addBox(-0.32f, 0.26f, 0.14f, 0.14f, 24f, roofTier = true)
                    addBox(0.32f, 0.26f, 0.14f, 0.14f, 24f, roofTier = true)
                    addTrees(Triple(-0.40f, -0.30f, 8f), Triple(0.40f, -0.30f, 8f))
                }
                // v0 山门 + 主殿 + 钟楼。
                else -> {
                    plaza(0.9f, 0.84f)
                    addBox(0f, -0.30f, 0.30f, 0.12f, 13f)
                    addBox(0f, 0.02f, 0.42f, 0.24f, 24f, roofTier = true, roofColor = ROOF_HALL_RED)
                    addBox(0.30f, 0.30f, 0.16f, 0.14f, 18f)
                    addTrees(Triple(-0.36f, -0.26f, 7.5f), Triple(-0.36f, 0.28f, 7f))
                }
            }
            // 其它：一栋紧凑主楼 + 两棵树。
            else -> {
                addBox(0f, -0.06f, 0.48f, 0.32f, 20f)
                addTrees(Triple(-0.36f, 0.22f, 7f), Triple(0.36f, 0.22f, 7f))
            }
        }
        // ⑫ 刚体楼压出园区修正（2026-12-27，江棠宅小楼压路）：园区轮廓跟着 warp 弯、楼体是刚体
        //    （十期「楼永远方正」口径），贴边模板预留的 ~10px 余量会被 warp 差（局部可达 30px）吃掉。
        //    在 warp 后的真实园区多边形里收敛：谁出界就把楼朝最近的园内点平移回来——只动位置，不破方正。
        val yard = blk.poly
        if (yard.size >= 3) {
            for (i in boxes.indices) {
                var b = boxes[i]
                repeat(6) {
                    var worst = 0f
                    var mx = 0f
                    var my = 0f
                    for (c in boxCorners(b.u, b.v, b.w, b.d, b.theta)) {
                        if (pointInPoly(c.x, c.y, yard)) continue
                        val q = nearestOnPoly(c, yard)
                        val dOut = hypot(q.x - c.x, q.y - c.y)
                        if (dOut > worst) {
                            worst = dOut
                            mx = q.x - c.x
                            my = q.y - c.y
                        }
                    }
                    if (worst <= 0f) return@repeat
                    // 补 1.2px 内缩：角点停在轮廓线上时 pointInPoly 既可能算内也可能算外。
                    val len = hypot(mx, my).coerceAtLeast(0.01f)
                    val local = toLocal(WxPoint(mx + mx / len * 1.2f, my + my / len * 1.2f), theta)
                    b = b.copy(u = b.u + local.x, v = b.v + local.y)
                }
                if (b.u != boxes[i].u || b.v != boxes[i].v) {
                    // baseY（脚底排序）跟着世界 y 平移量走。
                    val c = warp(fromLocal(WxPoint(b.u, b.v), theta))
                    b = b.copy(baseY = c.y + b.d * 0.35f)
                }
                boxes[i] = b
            }
        }
        return WxPlaceProps(boxes, trees, decals)
    }
}
