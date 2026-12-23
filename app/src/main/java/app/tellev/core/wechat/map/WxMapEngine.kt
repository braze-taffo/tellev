package app.tellev.core.wechat.map

import app.tellev.core.wechat.WxMapData
import app.tellev.core.wechat.WxMapIssue
import app.tellev.core.wechat.WxMapValidation
import app.tellev.core.wechat.WxPlace
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * 地图引擎（设计纪要 §14 / §18.4）：纯函数，数据进几何出。
 * [validate] 只挑错不改数据；[layout] 输出校验 + 兜底修正后的最终画布几何。
 * M3（UI）只依赖此接口；算法本体在 [WxMapLayoutMath]。
 * 只计本地地点（region 为空的）；远方地点进雾团，不参与坐标布局。
 */
interface WxMapEngine {
    fun validate(map: WxMapData): WxMapValidation
    fun layout(map: WxMapData): WxMapLayout
}

/** [WxMapEngine.layout] 的产物；不入存档，仅供绘制。 */
data class WxMapLayout(
    /** 修正后的最终图钉坐标（本地地点全部在内）。 */
    val places: List<WxPlacedPin>,
    val roads: List<WxRoadPath>,
    /** 河带；null = 没有合法候选，不画河。 */
    val river: WxRiverPath?,
    val parks: List<WxParkShape>,
    /** 片区色块（只画 AI 给了名字的）。 */
    val districts: List<WxDistrictShape>,
    /** 雾团锚点：围绕「我」的位置分布在画布边缘，一远方区域一个。 */
    val fogAnchors: List<WxFogAnchor>,
    /** 有坐标被局部兜底修正过。 */
    val corrected: Boolean,
    /** 整图兜底（AI 坐标全部放弃）。 */
    val wholeFallback: Boolean,
)

/** 一个图钉的最终位置（归一化 0..1）。 */
data class WxPlacedPin(
    val placeId: String,
    val x: Float,
    val y: Float,
    val road: String,
)

/** 一条道路。[kind] ∈ main（同名成路）| link（连通补路）| alley（支路加密）。 */
data class WxRoadPath(
    val name: String,
    val points: List<WxPoint>,
    val kind: String,
)

/** 河带：中心线 + 归一化宽度。 */
data class WxRiverPath(
    val points: List<WxPoint>,
    val width: Float,
)

/** 一块绿地。 */
data class WxParkShape(
    val center: WxPoint,
    val radius: Float,
    val outline: List<WxPoint>,
)

/** 一个片区的展示多边形。 */
data class WxDistrictShape(
    val name: String,
    val polygon: List<WxPoint>,
)

/** 一个雾团的画布锚点（区域名对应 [app.tellev.core.wechat.WxFogRegion.name]）。 */
data class WxFogAnchor(
    val region: String,
    val cx: Float,
    val cy: Float,
)

/** 归一化画布坐标点。 */
data class WxPoint(val x: Float, val y: Float)

/** §14 的可调常量（画布归一化空间的比例）。 */
object WxMapRules {
    /** 重叠阈值：两点距 < 5% 画布即视为重叠。 */
    const val OVERLAP = 0.05f
    /** 本地地点上限（超过整图兜底）。 */
    const val MAX_LOCAL_PLACES = 16
    /** 非法坐标比例超过 1/3 → 整图兜底。 */
    const val ILLEGAL_RATIO = 1f / 3f
    /** 地点禁区半径。 */
    const val PLACE_BUFFER = 0.06f
    /** 道路禁区半径。 */
    const val ROAD_BUFFER = 0.03f
    /** 河离任意地点的最小距。 */
    const val RIVER_PLACE_BUFFER = 0.08f
    /** 支路加密：Delaunay 边长上限（画布比例）。 */
    const val ALLEY_MAX_EDGE = 0.20f
    /** 支路加密：短边抽取比例（约 1/5）。 */
    const val ALLEY_PICK_RATIO = 0.2f
    /** 避让网格边数。 */
    const val GRID = 12
    /** 画布边距。 */
    const val MARGIN = 0.02f
    /** 同名主路两端外延比例。 */
    const val ROAD_EXTEND = 0.08f
    /** 公园半径下限 / 上限（画布比例，§14.4）。 */
    const val PARK_RADIUS_MIN = 0.04f
    const val PARK_RADIUS_MAX = 0.08f
    /** 单地点路名的小段半长。 */
    const val SINGLE_ROAD_HALF = 0.06f
    /** 河带宽度范围（§14：宽 0.05~0.08）。 */
    const val RIVER_WIDTH_MIN = 0.05f
    const val RIVER_WIDTH_MAX = 0.08f
    /** 公园块数上限（§14.4：1~3 块）。 */
    const val PARK_MAX_COUNT = 3
    /** 雾团锚点贴边的画布内框边距：锚点落在 [FOG_EDGE_MARGIN, 1-FOG_EDGE_MARGIN]² 的边框上。 */
    const val FOG_EDGE_MARGIN = 0.06f
    /** 雾团射线的「我」原点距画布外缘的最小距（防止靠边时多个雾团挤在同一角，留出展开弧长）。 */
    const val FOG_ORIGIN_MARGIN = 0.20f
}

/** 地图 id → 随机种子（同图稳定；要素序号再加成）。 */
internal fun wxMapSeed(mapId: String, feature: Int): Int = mapId.hashCode() * 31 + feature

/** 要素序号：每个随机源一条，保证各要素互不串扰、同图两次一致。 */
private const val FEATURE_WHOLE_FALLBACK = 0
private const val FEATURE_OVERLAP_PUSH = 1
private const val FEATURE_FILL_SPOT = 2
private const val FEATURE_SINGLE_ROAD = 3
private const val FEATURE_ALLEY = 4
private const val FEATURE_RIVER = 5
private const val FEATURE_PARK = 6
private const val FEATURE_DISTRICT = 7
private const val FEATURE_FOG = 8

/**
 * 桩实现（契约阶段）：validate 永远无错；layout 原样输出有坐标的地点、无道路无环境。
 * 只为让 UI 先跑起来；正式实现在 [WxMapEngineReal]。
 */
class WxMapEngineStub : WxMapEngine {
    override fun validate(map: WxMapData): WxMapValidation = WxMapValidation()

    override fun layout(map: WxMapData): WxMapLayout = WxMapLayout(
        places = map.places.filter { it.region.isEmpty() && it.x >= 0f && it.y >= 0f }
            .map { WxPlacedPin(it.id, it.x, it.y, it.road) },
        roads = emptyList(),
        river = null,
        parks = emptyList(),
        districts = emptyList(),
        fogAnchors = map.fogRegions.mapIndexed { i, fog ->
            // 桩：雾团沿上边缘排开。
            WxFogAnchor(fog.name, cx = 0.12f + 0.2f * i, cy = 0.06f)
        },
        corrected = false,
        wholeFallback = false,
    )
}

/**
 * 真实现：同名成路 / Kruskal MST 连通 / Delaunay 抽边加密 / 避让环境 / 确定性种子。
 * 所有随机从 `Random(wxMapSeed(map.id, 要素序号))` 取——同 map.id 两次 layout 完全一致。
 */
class WxMapEngineReal : WxMapEngine {

    // ------------------------------------------------------------------
    // 校验（§14.2）：只看本地地点；road / region 不做深校验
    // ------------------------------------------------------------------

    override fun validate(map: WxMapData): WxMapValidation {
        val local = map.places.filter { it.region.isEmpty() }
        val issues = mutableListOf<WxMapIssue>()
        if (local.size > WxMapRules.MAX_LOCAL_PLACES) {
            issues += WxMapIssue(
                code = CODE_TOO_MANY,
                message = "本地地点 ${local.size} 个，超过上限 ${WxMapRules.MAX_LOCAL_PLACES}",
            )
        }
        var illegal = 0
        for (place in local) {
            val missing = place.x < 0f || place.y < 0f
            val outOfBounds = !missing && (place.x < 0f || place.x > 1f || place.y < 0f || place.y > 1f)
            when {
                missing -> {
                    illegal++
                    issues += WxMapIssue(placeId = place.id, code = CODE_MISSING_COORD, message = "缺少坐标")
                }
                outOfBounds -> {
                    illegal++
                    issues += WxMapIssue(placeId = place.id, code = CODE_OUT_OF_BOUNDS, message = "坐标越出画布")
                }
            }
        }
        val placed = local.withIndex().filter { (_, p) -> p.x >= 0f && p.y >= 0f && p.x <= 1f && p.y <= 1f }
        for (a in placed.indices) {
            for (b in a + 1 until placed.size) {
                val pa = placed[a].value
                val pb = placed[b].value
                if (WxMapLayoutMath.dist(pa.x, pa.y, pb.x, pb.y) < WxMapRules.OVERLAP) {
                    // 报其中一侧（后者），避免同一个问题刷两条。
                    issues += WxMapIssue(placeId = pb.id, code = CODE_OVERLAP, message = "与「${pa.displayName}」距离过近")
                }
            }
        }
        val severe = local.size > WxMapRules.MAX_LOCAL_PLACES ||
            (local.isNotEmpty() && illegal.toFloat() / local.size > WxMapRules.ILLEGAL_RATIO)
        return WxMapValidation(errors = issues, severe = severe)
    }

    // ------------------------------------------------------------------
    // 布局（§14.3 / §14.4）
    // ------------------------------------------------------------------

    override fun layout(map: WxMapData): WxMapLayout {
        val local = map.places.filter { it.region.isEmpty() }
        val validation = validate(map)
        var corrected = false
        var wholeFallback = false
        val pins = ArrayList<WxPoint>(local.size)
        val fixed = BooleanArray(local.size)

        if (validation.severe && local.isNotEmpty()) {
            // 整图兜底：放弃 AI 坐标，确定性网格排开。
            wholeFallback = true
            corrected = true
            pins += WxMapLayoutMath.autoLayout(local.size, wxMapSeed(map.id, FEATURE_WHOLE_FALLBACK))
        } else {
            for (place in local) pins += WxPoint(place.x, place.y)
            // ① 越界夹回边距。
            for (i in local.indices) {
                val p = pins[i]
                val hasCoord = local[i].x >= 0f && local[i].y >= 0f
                if (hasCoord && (p.x < WxMapRules.MARGIN || p.x > 1f - WxMapRules.MARGIN || p.y < WxMapRules.MARGIN || p.y > 1f - WxMapRules.MARGIN)) {
                    pins[i] = WxPoint(WxMapLayoutMath.clampMargin(p.x), WxMapLayoutMath.clampMargin(p.y))
                    fixed[i] = true
                }
            }
            // ② 缺坐标：在空白处补位。
            val fillRnd = Random(wxMapSeed(map.id, FEATURE_FILL_SPOT))
            for (i in local.indices) {
                if (local[i].x < 0f || local[i].y < 0f) {
                    pins[i] = WxMapLayoutMath.findFreeSpot(pins.filterIndexed { idx, _ -> idx != i && local[idx].x >= 0f && local[idx].y >= 0f }, fillRnd, WxMapRules.OVERLAP * 1.6f)
                    fixed[i] = true
                }
            }
            // ③ 重叠：沿连线方向推开到 ≥ OVERLAP（多点迭代几轮）。
            val pushRnd = Random(wxMapSeed(map.id, FEATURE_OVERLAP_PUSH))
            var rounds = 0
            while (rounds < 12) {
                var moved = false
                for (i in local.indices) {
                    for (j in i + 1 until local.size) {
                        val a = pins[i]
                        val b = pins[j]
                        val d = WxMapLayoutMath.dist(a.x, a.y, b.x, b.y)
                        if (d >= WxMapRules.OVERLAP) continue
                        val need = (WxMapRules.OVERLAP - d) / 2f + 0.004f
                        val dirX: Float
                        val dirY: Float
                        if (d < 1e-5f) {
                            // 完全重合：用种子角度对称推开。
                            val angle = pushRnd.nextFloat() * (2f * Math.PI).toFloat()
                            dirX = kotlin.math.cos(angle)
                            dirY = kotlin.math.sin(angle)
                        } else {
                            dirX = (b.x - a.x) / d
                            dirY = (b.y - a.y) / d
                        }
                        pins[i] = WxPoint(
                            WxMapLayoutMath.clampMargin(a.x - dirX * need),
                            WxMapLayoutMath.clampMargin(a.y - dirY * need),
                        )
                        pins[j] = WxPoint(
                            WxMapLayoutMath.clampMargin(b.x + dirX * need),
                            WxMapLayoutMath.clampMargin(b.y + dirY * need),
                        )
                        fixed[i] = true
                        fixed[j] = true
                        moved = true
                    }
                }
                if (!moved) break
                rounds++
            }
            corrected = fixed.any { it }
        }

        val placedPins = local.mapIndexed { i, p -> WxPlacedPin(p.id, pins[i].x, pins[i].y, p.road) }

        // ② 同名成路（主路）：road 字段分组，≥2 个地点按主方向排序后 Catmull-Rom 过点。
        val roads = mutableListOf<WxRoadPath>()
        val groups = LinkedHashMap<String, MutableList<Int>>()
        local.forEachIndexed { i, p ->
            val road = p.road.trim()
            if (road.isNotEmpty()) groups.getOrPut(road) { mutableListOf() }.add(i)
        }
        for ((roadName, indexes) in groups) {
            if (indexes.size >= 2) {
                val knots = WxMapLayoutMath.sortByPrincipalAxis(indexes) { pins[it] }
                    .map { i -> WxPoint(pins[i].x, pins[i].y) }
                roads += WxRoadPath(roadName, WxMapLayoutMath.catmullRom(knots, WxMapRules.ROAD_EXTEND), KIND_MAIN)
            } else {
                // 只有 1 个地点的路名：一小段过点的路，方向取最近其它路平行或种子。
                val i = indexes.first()
                val p = pins[i]
                val dir = nearestRoadDirection(p, roads)
                    ?: seededDirection(wxMapSeed(map.id, FEATURE_SINGLE_ROAD + i))
                roads += WxRoadPath(
                    roadName,
                    listOf(
                        WxPoint(p.x - dir.first * WxMapRules.SINGLE_ROAD_HALF, p.y - dir.second * WxMapRules.SINGLE_ROAD_HALF),
                        WxPoint(p.x + dir.first * WxMapRules.SINGLE_ROAD_HALF, p.y + dir.second * WxMapRules.SINGLE_ROAD_HALF),
                    ),
                    KIND_MAIN,
                )
            }
        }

        // ③ 连通补路：同名路各为一个连通块，Kruskal 最小生成树按最近点距连成一片。
        val parent = IntArray(local.size) { it }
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
        for ((_, indexes) in groups) {
            for (k in 1 until indexes.size) {
                parent[find(indexes[k])] = find(indexes[0])
            }
        }
        for ((i, j) in WxMapLayoutMath.kruskalLinks(
            n = local.size,
            distance = { a, b -> WxMapLayoutMath.dist(pins[a].x, pins[a].y, pins[b].x, pins[b].y) },
            alreadyLinked = { a, b -> find(a) == find(b) },
        )) {
            parent[find(i)] = find(j)
            roads += WxRoadPath("", listOf(pins[i], pins[j]), KIND_LINK)
        }

        // ④ 支路加密：Delaunay 短边按种子抽约 ALLEY_PICK_RATIO。
        val linkedPairs = HashSet<Pair<Int, Int>>()
        for ((_, indexes) in groups) {
            for (a in indexes) for (b in indexes) if (a < b) linkedPairs += a to b
        }
        for (road in roads) {
            if (road.kind != KIND_LINK) continue
            // 连通补路的两端就是图钉，记录已连对，抽边时跳过重复线段。
            val a = pins.indexOfFirst { it == road.points.first() }
            val b = pins.indexOfFirst { it == road.points.last() }
            if (a >= 0 && b >= 0) linkedPairs += (if (a < b) a to b else b to a)
        }
        if (pins.size >= 3) {
            val alleyRnd = Random(wxMapSeed(map.id, FEATURE_ALLEY))
            val shortEdges = WxMapLayoutMath.delaunayEdges(pins)
                .filter { (a, b) ->
                    val d = WxMapLayoutMath.dist(pins[a].x, pins[a].y, pins[b].x, pins[b].y)
                    d < WxMapRules.ALLEY_MAX_EDGE && (a to b) !in linkedPairs
                }
                .map { edge -> edge to alleyRnd.nextFloat() }
                .sortedBy { it.second }
            val picks = (shortEdges.size * WxMapRules.ALLEY_PICK_RATIO).roundToInt()
            for ((edge, _) in shortEdges.take(picks)) {
                roads += WxRoadPath("", listOf(pins[edge.first], pins[edge.second]), KIND_ALLEY)
            }
        }

        // ⑤ 环境要素：禁区网格 → 河 / 公园 / 片区。
        val roadPolylines = roads.map { it.points }
        val grid = WxMapLayoutMath.forbiddenGrid(pins, roadPolylines)

        // 河：整条离所有图钉 ≥ RIVER_PLACE_BUFFER 的候选用种子挑一条。
        val riverRnd = Random(wxMapSeed(map.id, FEATURE_RIVER))
        val river = if (pins.isEmpty()) {
            null
        } else {
            val valid = WxMapLayoutMath.riverCandidates(wxMapSeed(map.id, FEATURE_RIVER)).filter { candidate ->
                pins.all { WxMapLayoutMath.polylineDist(it.x, it.y, candidate) >= WxMapRules.RIVER_PLACE_BUFFER }
            }
            if (valid.isEmpty()) {
                null
            } else {
                val width = WxMapRules.RIVER_WIDTH_MIN + (WxMapRules.RIVER_WIDTH_MAX - WxMapRules.RIVER_WIDTH_MIN) * riverRnd.nextFloat()
                WxRiverPath(valid[riverRnd.nextInt(valid.size)], width)
            }
        }

        // 公园：干净格连续 ≥2 格的簇，1~3 块；挤不下就少放。
        val parks = mutableListOf<WxParkShape>()
        run {
            val parkRnd = Random(wxMapSeed(map.id, FEATURE_PARK))
            val clusters = WxMapLayoutMath.cleanCellClusters(grid)
                .map { it to parkRnd.nextFloat() }
                .sortedBy { it.second }
                .take(WxMapRules.PARK_MAX_COUNT)
            for ((cluster, _) in clusters) {
                val cx = cluster.map { (c, _) -> (c + 0.5f) / WxMapRules.GRID }.average().toFloat()
                val cy = cluster.map { (r, _) -> (r + 0.5f) / WxMapRules.GRID }.average().toFloat()
                val nearest = pins.minOfOrNull { WxMapLayoutMath.dist(cx, cy, it.x, it.y) } ?: 1f
                val radius = (WxMapRules.PARK_RADIUS_MIN +
                    (WxMapRules.PARK_RADIUS_MAX - WxMapRules.PARK_RADIUS_MIN) * parkRnd.nextFloat())
                    .coerceAtMost(nearest - 0.01f)
                if (radius < WxMapRules.PARK_RADIUS_MIN) continue
                parks += WxParkShape(
                    center = WxPoint(cx, cy),
                    radius = radius,
                    outline = WxMapLayoutMath.roundedBlob(cx, cy, radius, wxMapSeed(map.id, FEATURE_PARK + parks.size)),
                )
            }
        }

        // 片区：只画 AI 给了名字的，多边形以覆盖地点质心（或空地）为中心的粗略圆角矩形。
        val districts = mutableListOf<WxDistrictShape>()
        run {
            val districtRnd = Random(wxMapSeed(map.id, FEATURE_DISTRICT))
            for (district in map.districts) {
                if (district.name.isBlank()) continue
                val idxs = district.placeIds.mapNotNull { id -> local.indexOfFirst { it.id == id }.takeIf { it >= 0 } }
                val center = if (idxs.isEmpty()) {
                    WxMapLayoutMath.findFreeSpot(pins, districtRnd, WxMapRules.PLACE_BUFFER)
                } else {
                    WxPoint(idxs.map { pins[it].x }.average().toFloat(), idxs.map { pins[it].y }.average().toFloat())
                }
                val spreadX = idxs.maxOfOrNull { kotlin.math.abs(pins[it].x - center.x) } ?: 0f
                val spreadY = idxs.maxOfOrNull { kotlin.math.abs(pins[it].y - center.y) } ?: 0f
                val halfW = (spreadX + 0.08f).coerceAtLeast(0.12f)
                val halfH = (spreadY + 0.08f).coerceAtLeast(0.09f)
                districts += WxDistrictShape(
                    name = district.name,
                    polygon = WxMapLayoutMath.roundedRect(center.x, center.y, halfW, halfH, 0.05f),
                )
            }
        }

        // ⑥ 雾团锚点：围绕「我」的位置按索引均分角度分布在外围。
        val fogAnchors = fogAnchors(map, pins, local)

        return WxMapLayout(
            places = placedPins,
            roads = roads,
            river = river,
            parks = parks,
            districts = districts,
            fogAnchors = fogAnchors,
            corrected = corrected,
            wholeFallback = wholeFallback,
        )
    }

    /** 最近主路的走向（单地点路名的小段取平行方向用）；没有主路返回 null。 */
    private fun nearestRoadDirection(point: WxPoint, roads: List<WxRoadPath>): Pair<Float, Float>? {
        var best: Pair<Float, Float>? = null
        var bestD = Float.MAX_VALUE
        for (road in roads) {
            val pts = road.points
            if (pts.size < 2) continue
            val d = WxMapLayoutMath.polylineDist(point.x, point.y, pts)
            if (d < bestD) {
                bestD = d
                val dx = pts.last().x - pts.first().x
                val dy = pts.last().y - pts.first().y
                val len = kotlin.math.sqrt(dx * dx + dy * dy)
                if (len > 1e-6f) best = dx / len to dy / len
            }
        }
        return best
    }

    private fun seededDirection(seed: Int): Pair<Float, Float> {
        val angle = Random(seed).nextFloat() * (2f * Math.PI).toFloat()
        return kotlin.math.cos(angle) to kotlin.math.sin(angle)
    }

    /**
     * 雾团锚点：从「我」（myPlaceId 图钉，无则画布中心）按索引均分角度向外打射线，
     * 命中画布边缘带内框（§13：雾团分散在「我」周围、贴着地图边缘）。
     * 原点先钳到 [FOG_ORIGIN_MARGIN, 1-...]，避免「我」贴边时射线落点挤成一点。
     */
    private fun fogAnchors(map: WxMapData, pins: List<WxPoint>, local: List<WxPlace>): List<WxFogAnchor> {
        if (map.fogRegions.isEmpty()) return emptyList()
        val meIdx = local.indexOfFirst { it.id == map.myPlaceId }
        val raw = if (meIdx >= 0) pins[meIdx] else WxPoint(0.5f, 0.5f)
        val me = WxPoint(
            raw.x.coerceIn(WxMapRules.FOG_ORIGIN_MARGIN, 1f - WxMapRules.FOG_ORIGIN_MARGIN),
            raw.y.coerceIn(WxMapRules.FOG_ORIGIN_MARGIN, 1f - WxMapRules.FOG_ORIGIN_MARGIN),
        )
        val base = Random(wxMapSeed(map.id, FEATURE_FOG)).nextFloat() * (2f * Math.PI).toFloat()
        val n = map.fogRegions.size
        return map.fogRegions.mapIndexed { i, fog ->
            val angle = base + (2.0 * Math.PI * i / n).toFloat()
            val p = WxMapLayoutMath.rayToCanvasBorder(me, angle, WxMapRules.FOG_EDGE_MARGIN)
            WxFogAnchor(region = fog.name, cx = p.x, cy = p.y)
        }
    }

    companion object {
        /** 校验问题码（与 WxMapIssue 注释一致；badRoad / badRegion 不做深校验，不产生）。 */
        const val CODE_OVERLAP = "overlap"
        const val CODE_OUT_OF_BOUNDS = "outOfBounds"
        const val CODE_MISSING_COORD = "missingCoord"
        const val CODE_TOO_MANY = "tooMany"

        const val KIND_MAIN = "main"
        const val KIND_LINK = "link"
        const val KIND_ALLEY = "alley"
    }
}
