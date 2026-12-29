package app.tellev.core.wechat.map

import app.tellev.core.wechat.WxMapData
import app.tellev.core.wechat.WxMapIssue
import app.tellev.core.wechat.WxMapValidation
import app.tellev.core.wechat.WxPlace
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
    /**
     * 最终图钉坐标（本地地点全部在内，归一化）。九期起 = 街区中心（[city] 的 parcels），
     * 不再是 AI 坐标——AI 坐标只决定地点在城里的相对方位。
     */
    val places: List<WxPlacedPin>,
    /**
     * 九期城市几何（世界像素）：街区 / 路段 / 楼体 / 树 / 海 / 山丘；null = 没有本地地点，
     * 画布只剩纸面与郊区。
     */
    val city: WxMapCity?,
    /** 河带；null = 没有合法候选，不画河。 */
    val river: WxRiverPath?,
    /** 片区（只画 AI 给了名字的，多边形 = 切分到的地）。 */
    val districts: List<WxDistrictShape>,
    /** 雾团锚点：围绕「我」的位置分布在画布边缘，一远方区域一个。 */
    val fogAnchors: List<WxFogAnchor>,
    /**
     * 地形（V7 §4.4）：0~2 个；空 = 不画地貌。sea 的多边形只给导出 / 校验用，
     * 画布上的海走 [city] 的参数化海岸线；mountain / forest 的山脊线 / 树点仍画。
     */
    val terrain: List<WxTerrainShape> = emptyList(),
    /** 占地（V7 §4.5）：每个本地地点一块（size + type → 半宽半高），地名避让的障碍用。 */
    val footprints: List<WxFootprint> = emptyList(),
    /** 有坐标被局部兜底修正过。 */
    val corrected: Boolean,
    /** 整图兜底（AI 坐标全部放弃）。 */
    val wholeFallback: Boolean,
    /**
     * 郊区山林带的随机种子（2026-12-27）：`wxMapSeed(map.id, FEATURE_BACKDROP)`，
     * 喂给 [wxMapTerrainNoise]——同图两次布局地形完全一致，换图地形分布不同。
     */
    val seed: Int = 0,
)

/** 一个图钉的最终位置（归一化 0..1）。 */
data class WxPlacedPin(
    /** 地点名（名称即 ID）。 */
    val placeName: String,
    val x: Float,
    val y: Float,
    val road: String,
)

/**
 * 一块地貌（V7 §4.4）。[points] 语义按 [type]：
 * sea = 海岸带多边形（外缘贴画布边）；river = 中心线；mountain = 山脊折线；forest = 树点阵。
 * [width]：sea = 带宽 / river = 河宽 / forest = 树点半径（归一化）；mountain 不用。
 */
data class WxTerrainShape(
    val type: String,
    val side: String,
    val points: List<WxPoint>,
    val width: Float = 0f,
    /** 海名 / 江名（2026-12-26，AI 给的，空 = 不画）。 */
    val name: String = "",
)

/** 一块占地（V7 §4.5）：公园圆斑 / 院块 / 大楼块 / 小店方点。 */
data class WxFootprint(
    /** 地点名（名称即 ID）。 */
    val placeName: String,
    val center: WxPoint,
    val halfW: Float,
    val halfH: Float,
    /** [SHAPE_BLOB] 圆斑 | [SHAPE_YARD] 院块 | [SHAPE_BLOCK] 楼块 | [SHAPE_DOT] 方点。 */
    val shape: String,
) {
    companion object {
        const val SHAPE_BLOB = "blob"
        const val SHAPE_YARD = "yard"
        const val SHAPE_BLOCK = "block"
        const val SHAPE_DOT = "dot"
    }
}

/** 河带：中心线 + 归一化宽度。 */
data class WxRiverPath(
    val points: List<WxPoint>,
    val width: Float,
)

/** 一个片区的展示多边形（归一化）。 */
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
    /** 重叠阈值：两点距 < 5% 画布即视为重叠（校验口径）。 */
    const val OVERLAP = 0.05f
    /**
     * 校验容差：提示词要求「点距 ≥ 0.05」，AI 恰好卡在 0.05（如 0.04/0.03 的 3-4-5 直角三角形）时
     * float 算出来是 0.04999999，不容差就会把达标坐标判成重叠（2026-12-25 实测）。
     */
    const val OVERLAP_EPS = 1e-4f
    /** 布局阶段的图钉最小间距（9%，V7 §4.1）：校验过关后仍挨太近的，画布上再推开一档。 */
    const val PLACE_GAP = 0.09f
    /** 等比铺开的目标区间（V7 §4.1：塞进 0.12..0.88，比例不变、不拉变形）。 */
    const val SPREAD_MIN = 0.12f
    const val SPREAD_MAX = 0.88f
    /** 地貌离图钉包围盒的最小缓冲（V7 §4.4）。 */
    const val TERRAIN_PLACE_BUFFER = 0.04f
    /** 占地基准半宽（V8 §3.3 调大：S / M / L）与最近邻封顶系数。 */
    const val FOOTPRINT_S = 0.030f
    const val FOOTPRINT_M = 0.044f
    const val FOOTPRINT_L = 0.060f
    const val FOOTPRINT_NEIGHBOR_CAP = 0.46f
    /** 本地地点上限（超过整图兜底）。 */
    const val MAX_LOCAL_PLACES = 16
    /** 非法坐标比例超过 1/3 → 整图兜底。 */
    const val ILLEGAL_RATIO = 1f / 3f
    /** 河离任意地点的最小距。 */
    const val RIVER_PLACE_BUFFER = 0.08f
    /** 避让网格边数。 */
    const val GRID = 12
    /** 画布边距（V7 §4.1：0.02 → 0.04）。 */
    const val MARGIN = 0.04f
    /** 河带宽度范围（§14：宽 0.05~0.08）。 */
    const val RIVER_WIDTH_MIN = 0.05f
    const val RIVER_WIDTH_MAX = 0.08f
    /** 雾团锚点贴边的画布内框边距：锚点落在 [FOG_EDGE_MARGIN, 1-FOG_EDGE_MARGIN]² 的边框上。 */
    const val FOG_EDGE_MARGIN = 0.06f
    /** 郊区带宽（V8 §4B.1）：内容区 [0,1] 外每侧的归一化宽度；世界矩形 = [-m, 1+m]。 */
    const val WORLD_MARGIN = 0.35f
}

/** 地图 id → 随机种子（同图稳定；要素序号再加成）。 */
internal fun wxMapSeed(mapId: String, feature: Int): Int = mapId.hashCode() * 31 + feature

/** 要素序号：每个随机源一条，保证各要素互不串扰、同图两次一致。 */
private const val FEATURE_WHOLE_FALLBACK = 0
private const val FEATURE_OVERLAP_PUSH = 1
private const val FEATURE_FILL_SPOT = 2
private const val FEATURE_TERRAIN = 4
private const val FEATURE_RIVER = 5
private const val FEATURE_CITY = 11
/** 郊区山林带（2026-12-27）：地形噪声的相位种子。 */
private const val FEATURE_BACKDROP = 12

/**
 * 桩实现（契约阶段）：validate 永远无错；layout 原样输出有坐标的地点、无城市无环境。
 * 只为让 UI 先跑起来；正式实现在 [WxMapEngineReal]。
 */
class WxMapEngineStub : WxMapEngine {
    override fun validate(map: WxMapData): WxMapValidation = WxMapValidation()

    override fun layout(map: WxMapData): WxMapLayout = WxMapLayout(
        places = map.places.filter { it.region.isEmpty() && it.planned && it.x >= 0f && it.y >= 0f }
            .map { WxPlacedPin(it.name, it.x, it.y, it.road) },
        city = null,
        river = null,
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
 * 真实现：校验 / 兜底修正后的图钉 → 九期城市切分布局（[WxMapCityMath]）/ 河 / 地貌 / 雾团。
 * 所有随机从 `Random(wxMapSeed(map.id, 要素序号))` 取——同 map.id 两次 layout 完全一致。
 */
class WxMapEngineReal : WxMapEngine {

    // ------------------------------------------------------------------
    // 校验（§14.2）：只看本地地点；road / region 不做深校验
    // ------------------------------------------------------------------

    override fun validate(map: WxMapData): WxMapValidation {
        // 待规划地点（V2 §4.2：只有名字）不参与校验与布局。
        val local = map.places.filter { it.region.isEmpty() && it.planned }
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
                    issues += WxMapIssue(placeName = place.name, code = CODE_MISSING_COORD, message = "缺少坐标")
                }
                outOfBounds -> {
                    illegal++
                    issues += WxMapIssue(placeName = place.name, code = CODE_OUT_OF_BOUNDS, message = "坐标越出画布")
                }
            }
        }
        val placed = local.withIndex().filter { (_, p) -> p.x >= 0f && p.y >= 0f && p.x <= 1f && p.y <= 1f }
        for (a in placed.indices) {
            for (b in a + 1 until placed.size) {
                val pa = placed[a].value
                val pb = placed[b].value
                if (WxMapLayoutMath.dist(pa.x, pa.y, pb.x, pb.y) < WxMapRules.OVERLAP - WxMapRules.OVERLAP_EPS) {
                    // 报其中一侧（后者），避免同一个问题刷两条。
                    issues += WxMapIssue(placeName = pb.name, code = CODE_OVERLAP, message = "与「${pa.displayName}」距离过近")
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
        val local = map.places.filter { it.region.isEmpty() && it.planned }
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
            // ③ 等比铺开（V7 §4.1）：包围盒按同一个比例缩放、居中塞进 0.12..0.88。
            // 不 x/y 各拉各的——会把「公寓楼下的便利店」这种邻近关系拉变形。
            val spread = WxMapLayoutMath.uniformSpread(pins, WxMapRules.SPREAD_MIN, WxMapRules.SPREAD_MAX)
            for (i in pins.indices) pins[i] = spread[i]
            // ④ 拥挤：沿连线方向推开到 ≥ PLACE_GAP（比校验阈值大一档，据点太近的地图整体更松；多点迭代几轮）。
            // 只有真的重叠（< OVERLAP，校验会报错）才算「坐标已修正」；PLACE_GAP 档的松排是正常布局
            // 调整——2026-12-25 之前任意两点略近就把 corrected 置真，画布上「部分坐标已修正」常驻不灭。
            val crowded = BooleanArray(local.size)
            val pushRnd = Random(wxMapSeed(map.id, FEATURE_OVERLAP_PUSH))
            var rounds = 0
            while (rounds < 12) {
                var moved = false
                for (i in local.indices) {
                    for (j in i + 1 until local.size) {
                        val a = pins[i]
                        val b = pins[j]
                        val d = WxMapLayoutMath.dist(a.x, a.y, b.x, b.y)
                        if (d >= WxMapRules.PLACE_GAP) continue
                        if (d < WxMapRules.OVERLAP) {
                            crowded[i] = true
                            crowded[j] = true
                        }
                        val need = (WxMapRules.PLACE_GAP - d) / 2f + 0.004f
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
                        moved = true
                    }
                }
                if (!moved) break
                rounds++
            }
            // ⑤ 推开之后统一再夹一次边距（V7 §4.1 的最后一步）。
            for (i in pins.indices) {
                pins[i] = WxPoint(WxMapLayoutMath.clampMargin(pins[i].x), WxMapLayoutMath.clampMargin(pins[i].y))
            }
            corrected = fixed.any { it } || crowded.any { it }
        }

        // ① 九期城市（WxMapCityMath）：上面的图钉只决定地点在城里的相对方位与排序，
        //    街区 / 路 / 楼由陆地切分决定，**最终图钉 = 街区中心**。
        val city = if (local.isEmpty()) {
            null
        } else {
            WxMapCityMath.build(map, local.mapIndexed { i, p -> WxPlacedPin(p.name, pins[i].x, pins[i].y, p.road) }, wxMapSeed(map.id, FEATURE_CITY))
        }
        val placedPins = if (city == null) {
            emptyList()
        } else {
            local.mapNotNull { p ->
                city.parcels.firstOrNull { it.placeName == p.name }?.let { blk ->
                    // 图钉钉在楼的脚下（原型：中心下移 32px，L 级 40px），不盖屋顶。
                    val drop = if (WxMapPlaceSizes.of(p.size, p.type) == WxMapPlaceSizes.L) 40f else 32f
                    WxPlacedPin(p.name, WxMapWorld.toNormX(blk.cx), WxMapWorld.toNormY(blk.cy + drop), p.road)
                }
            }
        }
        val placed = placedPins.map { WxPoint(it.x, it.y) }

        // ② 片区：AI 给了名字的，多边形 = 切分分到的地。
        val districts = city?.districts.orEmpty()

        // ③ 河：整条离所有图钉 ≥ RIVER_PLACE_BUFFER 的候选用种子挑一条。
        val riverRnd = Random(wxMapSeed(map.id, FEATURE_RIVER))
        val river = if (placed.isEmpty()) {
            null
        } else {
            val valid = WxMapLayoutMath.riverCandidates(wxMapSeed(map.id, FEATURE_RIVER)).filter { candidate ->
                placed.all { WxMapLayoutMath.polylineDist(it.x, it.y, candidate) >= WxMapRules.RIVER_PLACE_BUFFER }
            }
            if (valid.isEmpty()) {
                null
            } else {
                val width = WxMapRules.RIVER_WIDTH_MIN + (WxMapRules.RIVER_WIDTH_MAX - WxMapRules.RIVER_WIDTH_MIN) * riverRnd.nextFloat()
                WxRiverPath(valid[riverRnd.nextInt(valid.size)], width)
            }
        }

        // ④ 地貌（V7 §4.4）：sea / river / mountain / forest，避让图钉；放不下就跳过这条。
        //    海在画布上走 city 的参数化海岸线，这里的多边形只给导出 / 校验用。
        val terrainShapes = map.terrain.mapIndexedNotNull { i, terrain ->
            WxMapLayoutMath.terrainShape(terrain, placed, wxMapSeed(map.id, FEATURE_TERRAIN + i))
                ?.copy(name = terrain.name)
        }

        // ⑤ 占地（V7 §4.5）：size + type → 半宽半高，上限 = 最近邻图钉距离 × 0.46（地名避让的障碍）。
        val footprints = placedPins.mapIndexed { i, pin ->
            val nearest = placed.withIndex()
                .filter { it.index != i }
                .minOfOrNull { WxMapLayoutMath.dist(placed[i], it.value) }
                ?: 1f
            WxMapLayoutMath.footprint(pin.placeName, typeOf(local, pin.placeName), sizeOf(local, pin.placeName), placed[i], nearest)
        }

        // ⑥ 雾团锚点：按 AI 给的罗盘方位从「我」打射线到画布边缘（V7 §4.3）。
        val fogAnchors = fogAnchors(map, placed, local)

        return WxMapLayout(
            places = placedPins,
            city = city,
            river = river,
            districts = districts,
            fogAnchors = fogAnchors,
            terrain = terrainShapes,
            footprints = footprints,
            corrected = corrected,
            wholeFallback = wholeFallback,
            seed = wxMapSeed(map.id, FEATURE_BACKDROP),
        )
    }

    private fun typeOf(local: List<WxPlace>, name: String): String = local.firstOrNull { it.name == name }?.type.orEmpty()
    private fun sizeOf(local: List<WxPlace>, name: String): String = local.firstOrNull { it.name == name }?.size.orEmpty()

    /**
     * 雾团锚点（V7 §4.3）：按每个远方区域的罗盘 `direction`，从「我」（myPlace 图钉，无则画布中心）
     * 沿该方位打射线到画布边缘带内框。
     * direction 缺失链：`direction` → description 文字提取 → 空闲方位（N/E/S/W/NE/SE/SW/NW 顺序）。
     * 同方位撞车：在扇区内按 ±15° 错开，保证锚点不重合。顶部筛选条的避让由画布侧钳位（§5.6）。
     */
    private fun fogAnchors(map: WxMapData, pins: List<WxPoint>, local: List<WxPlace>): List<WxFogAnchor> {
        if (map.fogRegions.isEmpty()) return emptyList()
        val meIdx = local.indexOfFirst { it.name == map.myPlace }
        val origin = if (meIdx >= 0) pins[meIdx] else WxPoint(0.5f, 0.5f)

        // 1) 先定每个区域的基准方位；无方位标记的留到第二轮补空闲方位。
        val directions = MutableList<String?>(map.fogRegions.size) { null }
        val taken = LinkedHashSet<String>()
        val unresolved = mutableListOf<Int>()
        map.fogRegions.forEachIndexed { i, fog ->
            val declared = WxMapDirection.normalize(fog.direction, allowCenter = false)
                .ifEmpty { WxMapDirection.extract(fog.description) }
            if (declared.isEmpty()) {
                unresolved += i
            } else {
                directions[i] = declared
                taken += declared
            }
        }
        for (i in unresolved) {
            val spare = WxMapDirection.SPARE_ORDER.firstOrNull { it !in taken } ?: WxMapDirection.E
            directions[i] = spare
            taken += spare
        }

        // 2) 同方位错开 ±15°（15° = π/12）。
        val seen = HashMap<String, Int>()
        val step = (Math.PI / 12).toFloat()
        return map.fogRegions.mapIndexed { i, fog ->
            val dir = directions[i] ?: WxMapDirection.E
            val k = seen[dir] ?: 0
            seen[dir] = k + 1
            val shift = if (k == 0) {
                0f
            } else {
                ((k + 1) / 2) * step * (if (k % 2 == 1) 1f else -1f)
            }
            val p = WxMapLayoutMath.rayToCanvasBorder(origin, WxMapDirection.angle(dir) + shift, WxMapRules.FOG_EDGE_MARGIN)
            WxFogAnchor(region = fog.name, cx = p.x, cy = p.y)
        }
    }

    companion object {
        /** 校验问题码（与 WxMapIssue 注释一致；badRoad / badRegion 不做深校验，不产生）。 */
        const val CODE_OVERLAP = "overlap"
        const val CODE_OUT_OF_BOUNDS = "outOfBounds"
        const val CODE_MISSING_COORD = "missingCoord"
        const val CODE_TOO_MANY = "tooMany"
    }
}
