package app.tellev.core.wechat.map

/**
 * 地点类型体系（V3）：type 只描述**建筑形态**，「谁住这」走 contactDefaults.home /
 * [app.tellev.core.wechat.WxMapData.myHomes]。四组类型并存、由 AI 按世界观自选
 * （现代 / 古代 / 修仙 / 混搭），未知一律 `other`（地图上画成色点）。
 */
object WxMapPlaceTypes {

    /** 各世界观都常见的场所。 */
    val COMMON: Set<String> = setOf("park", "square", "market", "school", "restaurant", "shop", "temple")

    /** 现代都市专有。 */
    val MODERN: Set<String> = setOf(
        "apartment", "house", "work", "cafe", "bar", "hospital", "cinema", "gym", "station", "hotel",
    )

    /** 古代（含修仙世界的凡俗城镇）。 */
    val ANCIENT: Set<String> = setOf("courtyard", "inn", "teahouse", "yamen", "clinic", "stage")

    /** 修仙专有。 */
    val CULTIVATION: Set<String> = setOf("sect", "cave", "alchemy", "arena", "pavilion", "spring")

    /** 全部合法类型（不含 `other`）。 */
    val ALL: Set<String> = COMMON + MODERN + ANCIENT + CULTIVATION

    const val OTHER = "other"

    /**
     * 「住宅类」白名单（V4 docs/WECHAT_NEARBY_V4_DESIGN.md §4）：陌生人三档作息的家从这些
     * 形态里选；hotel 兜底（客栈/旅馆也算住处）。type 只描述形态，住客关系仍由引用表达。
     */
    val RESIDENTIAL: Set<String> = setOf("apartment", "house", "courtyard", "inn", "sect", "cave", "hotel")

    /**
     * 独栋形态（V6 docs/WECHAT_NEARBY_V6_DESIGN.md §1.2）：只住一户人家——同住的人彼此必须有
     * 关系。apartment / inn / sect / hotel 是多家混住，不在此列。
     */
    val DETACHED: Set<String> = setOf("house", "courtyard", "cave")

    /** 归一化：合法类型原样（小写）；home 兼容成 house（建筑形态）、road 归 other；其余未知一律 other。 */
    fun normalize(raw: String): String {
        val t = raw.trim().lowercase()
        return when {
            t in ALL -> t
            t == "home" -> "house"
            else -> OTHER
        }
    }

    /** 类型 → 中文短标签（地点词典注记用：生成 / 刷新提示词只给地名时 AI 猜不出哪处能住）；未知返回空串。 */
    fun labelOf(type: String): String = when (normalize(type)) {
        "park" -> "公园"
        "square" -> "广场"
        "market" -> "商场"
        "school" -> "学校"
        "restaurant" -> "餐厅"
        "shop" -> "商店"
        "temple" -> "寺庙"
        "apartment" -> "公寓楼"
        "house" -> "独栋住宅"
        "work" -> "写字楼"
        "cafe" -> "咖啡店"
        "bar" -> "酒吧"
        "hospital" -> "医院"
        "cinema" -> "影院"
        "gym" -> "健身房"
        "station" -> "车站"
        "hotel" -> "酒店旅馆"
        "courtyard" -> "宅院"
        "inn" -> "客栈"
        "teahouse" -> "茶楼"
        "yamen" -> "衙门"
        "clinic" -> "医馆"
        "stage" -> "戏台"
        "sect" -> "宗门"
        "cave" -> "洞府"
        "alchemy" -> "炼丹房"
        "arena" -> "演武场"
        "pavilion" -> "楼阁"
        "spring" -> "灵泉"
        else -> ""
    }

    /** 「名字（类型标签）」注记行：无名标签的原样返回名字（地点词典 / 作息协议的注记格式）。 */
    fun annotate(name: String, type: String): String =
        labelOf(type).takeIf { it.isNotBlank() }?.let { "$name（$it）" } ?: name
}

/**
 * 占地规模（V7 docs/WECHAT_MAP_V7_DESIGN.md §2.3）：S 小店 / M 普通建筑 / L 大型设施。
 * 解析只归一合法值；缺失 / 非法由引擎按 [defaultFor] 的类型默认表补齐（老档 size = "" 不迁移）。
 */
object WxMapPlaceSizes {
    const val S = "S"
    const val M = "M"
    const val L = "L"

    val ALL: Set<String> = setOf(S, M, L)

    /** 归一大写合法值；缺失 / 非法返回空串。 */
    fun normalize(raw: String): String = raw.trim().uppercase().takeIf { it in ALL }.orEmpty()

    /** 生效规模：合法值优先，否则按类型查默认表。 */
    fun of(size: String, type: String): String = normalize(size).ifEmpty { defaultFor(type) }

    /** type → 默认规模（V7 §2.3 的表；未知类型按 M）。 */
    fun defaultFor(type: String): String = when (WxMapPlaceTypes.normalize(type)) {
        "cafe", "bar", "teahouse", "shop", "clinic", "stage", "alchemy", "spring", "pavilion" -> S
        "apartment", "house", "work", "school", "restaurant", "courtyard", "inn", "temple", "hotel",
        "gym", "cinema", "yamen" -> M
        "park", "market", "hospital", "station", "sect", "arena", "square", "cave" -> L
        else -> M
    }
}

/**
 * 地图画风主题（V7 §2.1 / §5.1）：主题只管「色相 / 画风」，明暗一律跟微信当前模式
 * （V8 §3.1）；空 / 非法按 modern_warm（老图 theme = "" 同样对待）。
 */
object WxMapTheme {
    const val MODERN_WARM = "modern_warm"
    /** 冷调（V8 §3.1：冷灰蓝的都市感，明暗跟微信走，不再等于黑底）。 */
    const val MODERN_DARK = "modern_dark"
    const val ANCIENT_INK = "ancient_ink"
    const val XIANXIA_SCROLL = "xianxia_scroll"
    const val FANTASY_PARCHMENT = "fantasy_parchment"

    val ALL: Set<String> = setOf(MODERN_WARM, MODERN_DARK, ANCIENT_INK, XIANXIA_SCROLL, FANTASY_PARCHMENT)

    fun normalize(raw: String): String = raw.trim().lowercase().takeIf { it in ALL } ?: MODERN_WARM

    /** 古代 / 修仙 / 西幻一族：距离用「里 / 刻钟」，底图走水墨宣纸。 */
    fun isAncient(theme: String): Boolean = normalize(theme).let {
        it == ANCIENT_INK || it == XIANXIA_SCROLL || it == FANTASY_PARCHMENT
    }
}

/** 屋顶画法（2026-12-26）：现代平顶 / 青瓦双坡（古代·修仙）/ 砖红双坡（西幻）。 */
object WxMapRoofStyle {
    const val MODERN = "modern"
    const val PITCHED_INK = "pitched_ink"
    const val PITCHED_WARM = "pitched_warm"
}

/** 主题 → 屋顶画法（纯函数，渲染按它挑画法）。 */
fun wxMapRoofStyle(theme: String): String = when (WxMapTheme.normalize(theme)) {
    WxMapTheme.ANCIENT_INK, WxMapTheme.XIANXIA_SCROLL -> WxMapRoofStyle.PITCHED_INK
    WxMapTheme.FANTASY_PARCHMENT -> WxMapRoofStyle.PITCHED_WARM
    else -> WxMapRoofStyle.MODERN
}

/** 道路画法（2026-12-26）：都市铺装路 / 仙侠山道土路。 */
object WxMapRoadMode {
    const val URBAN = "urban"
    const val TRAILS = "trails"
}

/** 主题 → 道路画法。修仙卷轴走土路（照 HTML 原型 xianxia_scroll 的 roadMode）。 */
fun wxMapRoadMode(theme: String): String =
    if (WxMapTheme.normalize(theme) == WxMapTheme.XIANXIA_SCROLL) WxMapRoadMode.TRAILS else WxMapRoadMode.URBAN

/** 主题是否画道路中心虚线（十期）：路面标线是现代都市的东西，古代 / 修仙 / 西幻的路不画。 */
fun wxMapRoadDash(theme: String): Boolean = !WxMapTheme.isAncient(theme)

/**
 * 地图尺度（V7 §2.1 / §4.6）：把一个归一化画布单位折算成米（示意图，不求真实）。
 * 空 / 非法按 district。
 */
object WxMapScale {
    const val NEIGHBORHOOD = "neighborhood"
    const val DISTRICT = "district"
    const val CITY = "city"
    const val REGION = "region"

    val ALL: Set<String> = setOf(NEIGHBORHOOD, DISTRICT, CITY, REGION)

    fun normalize(raw: String): String = raw.trim().lowercase().takeIf { it in ALL } ?: DISTRICT

    /** 一个归一化单位多少米：街区 600 / 城区 2500 / 城市 10000 / 广域 40000。 */
    fun metersPerUnit(scale: String): Float = when (normalize(scale)) {
        NEIGHBORHOOD -> 600f
        CITY -> 10000f
        REGION -> 40000f
        else -> 2500f
    }
}

/**
 * 罗盘方位（V7 §2.1 / §4.3）：N/NE/E/SE/S/SW/W/NW（+ C = 居中）。
 * 中文写法（东 / 东南 / 正北…）一并归一；远方区域禁止 C。
 */
object WxMapDirection {
    const val N = "N"
    const val NE = "NE"
    const val E = "E"
    const val SE = "SE"
    const val S = "S"
    const val SW = "SW"
    const val W = "W"
    const val NW = "NW"
    const val CENTER = "C"

    val ALL: Set<String> = setOf(N, NE, E, SE, S, SW, W, NW, CENTER)

    /** 方位缺失时的空闲方位补齐次序（V7 §4.3：N/E/S/W/NE/SE/SW/NW）。 */
    val SPARE_ORDER: List<String> = listOf(N, E, S, W, NE, SE, SW, NW)

    /** 归一罗盘字符（英文缩写或中文写法）；非法 / 空返回空串。 */
    fun normalize(raw: String, allowCenter: Boolean = true): String {
        val t = raw.trim().uppercase()
        val hit = when (t) {
            N, "北", "正北" -> N
            NE, "东北", "北东" -> NE
            E, "东", "正东" -> E
            SE, "东南" -> SE
            S, "南", "正南" -> S
            SW, "西南" -> SW
            W, "西", "正西" -> W
            NW, "西北" -> NW
            CENTER, "中", "中心", "中央" -> CENTER
            else -> ""
        }
        return if (!allowCenter && hit == CENTER) "" else hit
    }

    /** 从文本里提取最先出现的方位词（长词优先：「东南」不会被拆成东 + 南）。 */
    fun extract(text: String): String {
        if (text.isBlank()) return ""
        var bestIndex = Int.MAX_VALUE
        var best = ""
        for ((word, dir) in EXTRACT_WORDS) {
            val i = text.indexOf(word)
            if (i in 0 until bestIndex) {
                bestIndex = i
                best = dir
            }
        }
        return best
    }

    private val EXTRACT_WORDS: List<Pair<String, String>> = listOf(
        "东北" to NE, "东南" to SE, "西南" to SW, "西北" to NW,
        "正北" to N, "正东" to E, "正南" to S, "正西" to W,
        "北" to N, "东" to E, "南" to S, "西" to W,
    )

    /** 方位 → 从中心打射线的角度（弧度；y 轴向下，N = -90°）。未知按 E。 */
    fun angle(direction: String): Float = when (normalize(direction, allowCenter = false)) {
        N -> (-Math.PI / 2).toFloat()
        NE -> (-Math.PI / 4).toFloat()
        SE -> (Math.PI / 4).toFloat()
        S -> (Math.PI / 2).toFloat()
        SW -> (Math.PI * 3 / 4).toFloat()
        W -> Math.PI.toFloat()
        NW -> (-Math.PI * 3 / 4).toFloat()
        else -> 0f
    }
}