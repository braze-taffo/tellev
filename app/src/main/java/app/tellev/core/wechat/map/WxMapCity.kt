package app.tellev.core.wechat.map

/**
 * 九期城市几何的数据模型（移植自 2026-12-26 用户认可的 HTML 原型）。
 * 坐标一律是**世界像素**（[WxMapWorld]），不是归一化：渲染时按画布等比映射
 * （px × 画布宽 / W，py × 画布高 / H），与图钉的归一化换算严格一致。
 * 这里所有几何都由 [WxMapCityMath] 纯函数算出，同图两次布局完全一致。
 */

/** 世界像素空间：宽固定 [W]，高 = W × [ASPECT]（竖屏手机地图画布的高宽比）。 */
object WxMapWorld {
    const val W = 1560f
    const val ASPECT = 2.2f
    val H: Float get() = W * ASPECT

    fun toNormX(px: Float): Float = px / W
    fun toNormY(py: Float): Float = py / H
}

/** 一座画出来的城：[WxMapLayout.city]。 */
data class WxMapCity(
    /** 陆地多边形（街区只在这块地里切）。 */
    val landPoly: List<WxPoint>,
    /** 海：方位 + 采样好的海岸线；null = 没海。 */
    val sea: WxSeaShape?,
    /** 山丘 / 林地绿坡（径向渐变椭圆）。 */
    val hills: List<WxHillBlob>,
    /** 每个本地地点一块街区。 */
    val parcels: List<WxParcelBlock>,
    /** 路段：major = 片区之间的主干道；far = 离地点远近的画法过渡（郊区路细灰线）。 */
    val roadSegs: List<WxRoadSeg>,
    /** 滨海大道折线；null = 没海。 */
    val coastRoad: List<WxPoint>?,
    /** 街心绿地（切分剩下的尖角小块圆角化）。 */
    val pocketParks: List<List<WxPoint>>,
    /** 树：行道树 / 山丘树 / 街区树混在一起，渲染按 y 排序。 */
    val trees: List<WxTree>,
    /** 每个地点的楼体 / 树 / 贴地装饰（键 = 地点名）。 */
    val props: Map<String, WxPlaceProps>,
    /** 路名标注。 */
    val roadLabels: List<WxRoadLabel>,
    /** AI 给了名字的片区各自分到的地（归一化多边形）：区名标签 / 导出用；匿名组不出。 */
    val districts: List<WxDistrictShape>,
)

data class WxSeaShape(
    /** E / W / S / N。 */
    val side: String,
    /** 海岸线采样（每 22px 一个点，世界像素）。 */
    val coast: List<WxPoint>,
    /** 海名（2026-12-26，AI 给的，空 = 不画）。 */
    val name: String = "",
)

data class WxHillBlob(
    val x: Float,
    val y: Float,
    val rx: Float,
    val ry: Float,
    /** 主坡（更实）；false = 次坡（更淡）。 */
    val main: Boolean,
)

/**
 * 一个地点的街区：多边形（已 warp）+ 局部朝向 [theta]（弧度）+ 内切框（局部坐标）+ 中心。
 * 内切框 / 楼体都用「局部坐标 u、v + theta」表达，渲染时 [WxMapCityMath.fromLocal] + [WxMapCityMath.warp] 回到世界像素。
 */
data class WxParcelBlock(
    val placeName: String,
    /** 已归一的建筑类型（决定围合园区底色）。 */
    val type: String,
    val polygon: List<WxPoint>,
    val theta: Float,
    val box: WxInscribedBox,
    /** 街区中心（图钉落点，已 warp）。 */
    val cx: Float,
    val cy: Float,
)

/** 街区多边形里最大的安全对齐矩形（局部坐标：中心 uC / vC + 宽 w / 深 d）。 */
data class WxInscribedBox(val uC: Float, val vC: Float, val w: Float, val d: Float)

/** 一段路（世界像素）：切缝被拆成 ≤48px 的小段，各自带画法过渡与可见度。 */
data class WxRoadSeg(
    val a: WxPoint,
    val b: WxPoint,
    val major: Boolean,
    /** 整体可见度（1 = 正常；只用于端点收笔 / 最远端淡回纸色）。 */
    val alpha: Float,
    /** 有名字的路（两侧街区共用同一个 `road` 名的切缝）；空 = 无名切缝（2026-12-26）。 */
    val name: String = "",
    /** 路级（[WxMapRoadLevels]）：0 巷/无名，1 路/街，2 大道/大街。 */
    val level: Int = 0,
    /** 离地点远近的画法过渡（2026-12-28 A 口径）：0 = 城里白路两遍画，1 = 远景细灰线。 */
    val far: Float = 0f,
)

/**
 * 路级（2026-12-26）：AI 给的路名带「大道 / 大街 / 路 / 街 / 巷 / 弄」，
 * 按名字后缀决定画多宽——「镜花大道」画成小路的问题靠这一档修正。
 * 只是渲染档位，不改数据里的 `road` 名。
 */
object WxMapRoadLevels {
    const val LANE = 0
    const val STREET = 1
    const val AVENUE = 2

    fun of(name: String): Int {
        val n = name.trim()
        if (n.isEmpty()) return LANE
        return when {
            n.contains("大道") || n.contains("大街") -> AVENUE
            n.contains("巷") || n.contains("弄") || n.contains("径") -> LANE
            else -> STREET
        }
    }
}

data class WxTree(val x: Float, val y: Float, val r: Float, val variant: Int)

/** 一栋 2.5D 楼：局部坐标 + 尺寸 + 高度 + 朝向 + 样式；[baseY] = 排序用的脚底 y。 */
data class WxBoxProp(
    val u: Float,
    val v: Float,
    val w: Float,
    val d: Float,
    val h: Float,
    val theta: Float,
    val baseY: Float,
    /** [WxBoxProp.STYLE_NORMAL] | [WxBoxProp.STYLE_GLASS] | [WxBoxProp.STYLE_VILLA]。 */
    val style: String = STYLE_NORMAL,
    /** 屋顶细节：hospital_cross / skylight / awning；null = 无。 */
    val roof: String? = null,
    val accent: WxBoxAccent? = null,
    // ---- 十期画法多样化（都不给 = 走默认画法，现代楼不受影响）----
    /** 屋脊方向：0 = 沿 u（默认），1 = 沿 v（转 90°，破千楼一面）。 */
    val roofAxis: Int = 0,
    /** 重檐：屋顶上方再叠一层缩小版坡顶（大殿 / 楼阁的体量感）。 */
    val roofTier: Boolean = false,
    /** 台基：脚下铺一圈露出地面的基座。 */
    val plinth: Boolean = false,
    /** 等级瓦色覆盖（ARGB）：大殿朱红 / 琉璃 vs 民居青灰；null = 用主题默认屋顶色。 */
    val roofColor: Long? = null,
) {
    companion object {
        const val STYLE_NORMAL = "normal"
        const val STYLE_GLASS = "glass"
        const val STYLE_VILLA = "villa"
        const val ROOF_HOSPITAL = "hospital_cross"
        const val ROOF_SKYLIGHT = "skylight"
        const val ROOF_AWNING = "awning"
    }
}

/** 楼体三面色覆盖（医院 / 咖啡馆 / 酒吧 / 影院各有专属材质）。 */
data class WxBoxAccent(val top: Long, val left: Long, val right: Long)

/** 贴地装饰：广场铺装 / 公园池塘 / 学校跑道 / 停车位 / 车站铁轨 / 咖啡座。 */
data class WxGroundDecal(
    val type: String,
    val u: Float,
    val v: Float,
    val w: Float = 0f,
    val d: Float = 0f,
    val theta: Float,
    val ru: Float = 0f,
    val rv: Float = 0f,
    val len: Float = 0f,
) {
    companion object {
        const val OPEN_PLAZA = "open_plaza"
        const val PARK_POND = "park_pond"
        const val TRACK = "track"
        const val PARKING = "parking"
        const val STATION_RAILS = "station_rails"
        const val CAFE_TABLES = "cafe_tables"
        /** 围墙（衙门 / 客栈 / 宗门院落）：w / d 是墙围成的矩形尺寸。 */
        const val WALL_RING = "wall_ring"
        /** 岩壁（洞府）：贴在地块后沿的一道石壁。 */
        const val ROCK_FACE = "rock_face"
        /** 抬高的台面（戏台 / 演武场）：w / d 是台面尺寸。 */
        const val RAISED_STAGE = "raised_stage"
        /** 丹炉（丹房）：圆心 + 直径。 */
        const val FURNACE = "furnace"
        /** 市集摊棚一排（古代市集）：len 是棚排长度，沿局部 u 轴铺。 */
        const val STALL_ROW = "stall_row"
    }
}

/** 一个地点的楼体 / 树 / 贴地装饰。 */
data class WxPlaceProps(
    val boxes: List<WxBoxProp>,
    val trees: List<WxTree>,
    val decals: List<WxGroundDecal>,
)

data class WxRoadLabel(val name: String, val x: Float, val y: Float, val angle: Float)
