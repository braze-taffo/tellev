package app.tellev.feature.wechat.map

import androidx.compose.ui.graphics.Color
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WxMapData
import app.tellev.core.wechat.map.WxMapLayout
import app.tellev.core.wechat.map.WxMapRules
import app.tellev.core.wechat.map.WxMapPlaceSizes
import app.tellev.core.wechat.map.WxMapPlaceTypes
import app.tellev.core.wechat.map.WxMapScale
import app.tellev.core.wechat.map.WxMapTheme
import app.tellev.core.wechat.map.WxPoint
import app.tellev.core.wechat.map.WxMapCity
import app.tellev.core.wechat.map.WxMapWorld
import app.tellev.core.wechat.map.wxMapOutskirtsCells
import app.tellev.feature.wechat.WxMapSemantic
import app.tellev.feature.wechat.wxMapBaseColors
import app.tellev.feature.wechat.wxMapCityColors
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 地图完整数据导出（2026-12-26）：地图 ⋮ 菜单「复制地图与人物信息」→ 剪贴板 JSON，
 * 用户贴给别的 AI 照着把地图重画出来。四块：`map` = 存档原始数据（AI 生成的内容），
 * `layout` = 屏幕上实际画出来的全部几何（[layout] 传引擎产物，已含兜底修正后的坐标），
 * `me` / `people` = 此刻谁在哪，`style` = App 自己的画法参数（仅供参考，对方可换画风）。
 * 纯函数、JVM 可测；名字即 ID，各块之间一律用名字互相引用。
 */
internal fun wxMapExportJson(
    data: WechatData,
    map: WxMapData,
    layout: WxMapLayout?,
    people: List<WxMapPerson>,
    mePlaceName: String,
    meName: String,
    /** 微信当前明暗：底图色板按它取，导出的 palette 才和屏幕上看到的一致。 */
    isDark: Boolean,
): String = wxMapExportRender(
    buildJsonObject {
        put("format", JsonPrimitive("tellev-wechat-map"))
        put("formatVersion", JsonPrimitive(1))
        put("readme", EXPORT_README)
        put("fields", EXPORT_FIELDS)
        put("exportedAt", JsonPrimitive(exportTime(System.currentTimeMillis())))
        put("wechatNow", JsonPrimitive(exportTime(data.nowMillis)))
        put("coords", coordsJson(map))
        put("map", mapJson(map, data, layout))
        put("layout", layout?.let(::layoutJson) ?: JsonObject(emptyMap()))
        put("city", layout?.city?.let(::cityJson) ?: JsonNull)
        put("me", meJson(map, layout, mePlaceName, meName))
        put("people", peopleJson(data, layout, people))
        put("unlocatedPeople", unlocatedPeopleJson(data, people))
        put("style", styleJson(map, isDark))
    },
)

/** 词汇表：光看字段名猜不准的那些，逐条说明。 */
private val EXPORT_FIELDS: JsonObject = buildJsonObject {
    put("coords.metersPerUnit", JsonPrimitive("一个归一化单位折算多少米（按 map.scale 查表）。"))
    put("map.theme", JsonPrimitive("画风主题：modern_warm / modern_dark / ancient_ink / xianxia_scroll / fantasy_parchment；空值已按 modern_warm 归一。"))
    put("map.scale", JsonPrimitive("地图尺度：neighborhood / district / city / region。"))
    put("map.places[].x / y", JsonPrimitive("AI 给的原始坐标，null = 没给；画图请用 layout.places[].xy（已含修正与推开）。"))
    put("map.places[].type", JsonPrimitive("建筑形态（已归一）：park square market school restaurant shop temple apartment house work cafe bar hospital cinema gym station hotel courtyard inn teahouse yamen clinic stage sect cave alchemy arena pavilion spring；未知为 other。"))
    put("map.places[].size", JsonPrimitive("占地规模 S / M / L（已按类型默认表补齐）。"))
    put("map.places[].region", JsonPrimitive("非空 = 远方区域的地点，不画在主图上，归进对应雾团。"))
    put("map.places[].planned", JsonPrimitive("false = 待规划：只有名字，不画、不占名额。"))
    put("map.places[].onMap", JsonPrimitive("true = 画在主图上（layout.places 里有它）。"))
    put("map.contactDefaults[]", JsonPrimitive("联系人的默认地点表（家 / 工作 / 常去），保底作息用。"))
    put("layout.places[].xy", JsonPrimitive("地点图钉的最终位置 = 该地点街区的中心（city.parcels[].center 换成归一化）。AI 坐标只决定地点在城里的相对方位。"))
    put("city", JsonPrimitive("九期城市几何：陆地按片区 → 街区递归切分，切缝就是路；楼 2.5D 立在街区里。这一段里所有坐标 / 尺寸都是**世界像素**（city.worldPx = [1560, 3432]），换成归一化 = x / 1560、y / 3432。"))
    put("city.parcels[]", JsonPrimitive("一个地点一块街区：polygon = 街区多边形（已 warp）；theta = 街区朝向（弧度）；box = 街区里最大的安全对齐矩形（局部坐标 uC / vC / w / d，世界像素）；center = 图钉落点。"))
    put("city 局部坐标 → 世界像素", JsonPrimitive("先转正：x = u·cosθ − v·sinθ，y = u·sinθ + v·cosθ；再手绘微弯 warp：x' = x + sin(y·0.0027 + 0.35)·40 + cos(x·0.0014)·12，y' = y + cos(x·0.0024 − 0.25)·30 + sin(y·0.0015)·10。楼体 boxes 与 decals 的 u / v / w / d / theta 都走这一套。"))
    put("city.roads[]", JsonPrimitive("路段：a / b 两端点，major = 片区之间的主干道（宽），alpha = 离地点远近的渐隐（郊区路淡）；name = 有名字的路（两侧街区共用路名），level = 0 巷 / 1 路·街 / 2 大道·大街（按 level 画宽度）。"))
    put("city.props", JsonPrimitive("键 = 地点名。boxes = 2.5D 楼（u / v / w / d / h 世界像素，style = normal / glass / villa，roof = hospital_cross / skylight / awning，accent = 三面色覆盖 #AARRGGBB）；trees = 街区里的树；decals = 贴地装饰（open_plaza 铺装 / park_pond 池塘 / track 跑道 / parking 停车位 / station_rails 铁轨 / cafe_tables 咖啡座）。"))
    put("city.sea / hills / trees / roadLabels", JsonPrimitive("sea = 海岸线采样 coast（side 方位）；hills = 径向渐变绿坡；trees = 行道树 + 山丘树 + 街心绿地树（渲染时与楼一起按 y 排序）；roadLabels = 沿路走向的路名。"))
    put("layout.terrain[].points", JsonPrimitive("含义随 type 变：sea = 海岸带多边形；river = 中心线；mountain = 山脊折线；forest = 树点阵。"))
    put("layout.terrain[].width", JsonPrimitive("sea = 带宽 / river = 河宽 / forest = 树点半径（归一化）；mountain 不用。"))
    put("terrain[].name", JsonPrimitive("海名 / 江名（如「东海」「碧落江」），画在海面上；空 = 不画。mountains / forest 一般不画名字。"))
    put("layout.footprints[]", JsonPrimitive("地名避让用的粗略占地矩形（center + halfW / halfH，归一化），画图可忽略——真正的街区在 city.parcels。"))
    put("layout.districts[].polygon", JsonPrimitive("AI 命名的片区实际分到的地（归一化多边形），只用来放区名。"))
    put("layout.fogAnchors[].xy", JsonPrimitive("远方区域雾团在画布边上的锚点（region 对应 map.fogRegions[].name）。"))
    put("layout.outskirts[]", JsonPrimitive("郊区装饰格子：kind = tree 单树 / grove 三棵树 / field 田块；r = 半径，t = 离内容区远近（0 贴边，1 世界边缘），透明度 = 1 - 0.6t。与地图内容无关的固定装饰，可自由替换。"))
    put("layout.corrected / wholeFallback", JsonPrimitive("有坐标被局部修正 / AI 坐标全部放弃改自动布局。"))
    put("me.placeSource", JsonPrimitive("myPlace = 存档里我所在的地点；myHome = 回落到 myHomes 之一；homeFallback = 回落到某个住宅类地点；none = 不上图。myPlaceRaw 是存档原值。"))
    put("me.xy", JsonPrimitive("我在画布上的位置：本地取图钉坐标，人在远方时取雾团锚点；null = 不上图。"))
    put("people[].kind", JsonPrimitive("contact = 正式联系人；nearby = 附近的人；promoted = 附近的陌生人已转正但联系人已不在档。"))
    put("people[].xy", JsonPrimitive("此刻在画布上的位置（本地取图钉，远方取雾团锚点）；null = 不上图。"))
    put("people[].place / region", JsonPrimitive("二者只会有一个非空：本地地点名，或远方区域名。"))
    put("people[].mood", JsonPrimitive("心情五档：愉悦 / 平静 / 低落 / 烦躁 / 戒备；null = 没有数据。"))
    put("people[].friend", JsonPrimitive("true = 正式好友（实线描边）；false = 未互动的附近的人。"))
    put("people[].routine", JsonPrimitive("附近的人三档作息（家 / 工作 / 常去 + 对应状态文案），只有附近的人有。"))
    put("unlocatedPeople[]", JsonPrimitive("此刻解析不到位置、没上图的人。"))
    put("style", JsonPrimitive("App 自己的画法（色值 #AARRGGBB）。只是参考，不必照搬。"))
}

private val EXPORT_README: JsonArray = JsonArray(
    listOf(
        "这是微信模拟地图的完整数据：map = 存档原始数据（AI 生成的内容），layout = 屏幕上实际画出来的全部几何（已含坐标修正），me / people = 此刻谁在哪，style = App 自己的画法（仅供参考，可以换画风）。",
        "坐标全部是归一化坐标：内容区 x、y 都在 [0,1] 内，x 从左到右、y 从上到下；换成像素即 px = x × 画布宽，py = y × 画布高。长度 / 宽度同理（按画布宽换算）。",
        "内容区之外到 worldRect（每侧外扩 0.35）是郊区：只画稀树 / 树丛 / 田块（layout.outskirts），越靠外越空，最外压一层雾。",
        "名字即 ID：地点、道路、片区、远方区域、人之间全部用名字互相引用（如 people[].place 是地点名，city.roadLabels[].name 是道路名，places[].district 是片区名）。",
        "复刻画法：按 style.drawOrder 的顺序逐层画，几何全部取 layout 对应字段。地名文字避让、动画、未读气泡等界面状态不在导出范围内，自行处理。",
        "people / me 的位置是「此刻」（见 wechatNow）经作息回落后的结果；routine 与 map.contactDefaults 是作息表，可据此推算其他时间的位置。",
        "人物头像图片不随导出，请用占位头像。",
    ).map(::JsonPrimitive),
)

private fun exportTime(millis: Long): String =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault())
        .format(Instant.ofEpochMilli(millis))

/** 坐标保留 4 位小数（画布归一化单位，再多是浮点噪声）。 */
private fun r(v: Float): Float = (v * 10000f).roundToInt() / 10000f

private fun xy(x: Float, y: Float): JsonArray = buildJsonArray {
    add(r(x))
    add(r(y))
}

private fun points(points: List<WxPoint>): JsonArray =
    JsonArray(points.map { xy(it.x, it.y) })

private fun strings(values: List<String>): JsonArray = JsonArray(values.map(::JsonPrimitive))

private fun coordOrNull(v: Float): JsonElement = if (v >= 0f) JsonPrimitive(r(v)) else JsonNull

private fun coordsJson(map: WxMapData): JsonObject = buildJsonObject {
    put("space", JsonPrimitive("normalized"))
    put("yAxis", JsonPrimitive("down"))
    put("contentRange", buildJsonArray {
        add(0f)
        add(1f)
    })
    val m = WxMapRules.WORLD_MARGIN
    put("worldMargin", JsonPrimitive(m))
    put("worldRect", buildJsonArray {
        add(-m)
        add(-m)
        add(1f + m)
        add(1f + m)
    })
    put("metersPerUnit", JsonPrimitive(WxMapScale.metersPerUnit(map.scale)))
    // 古代 / 修仙 / 西幻主题：距离与时间的说法走「里 / 刻钟」。
    put("ancient", JsonPrimitive(WxMapTheme.isAncient(map.theme)))
}

private fun mapJson(map: WxMapData, data: WechatData, layout: WxMapLayout?): JsonObject = buildJsonObject {
    put("id", JsonPrimitive(map.id))
    put("worldName", JsonPrimitive(map.worldName))
    put("style", JsonPrimitive(map.style))
    put("theme", JsonPrimitive(WxMapTheme.normalize(map.theme)))
    put("scale", JsonPrimitive(WxMapScale.normalize(map.scale)))
    put("terrain", JsonArray(map.terrain.map { t ->
        buildJsonObject {
            put("type", JsonPrimitive(t.type))
            put("side", JsonPrimitive(t.side))
            put("name", JsonPrimitive(t.name))
        }
    }))
    val districtOf = HashMap<String, String>()
    for (d in map.districts) for (name in d.places) districtOf.putIfAbsent(name, d.name)
    val painted = layout?.places?.mapTo(HashSet()) { it.placeName }.orEmpty()
    put("places", JsonArray(map.places.map { p ->
        buildJsonObject {
            put("name", JsonPrimitive(p.name))
            put("type", JsonPrimitive(WxMapPlaceTypes.normalize(p.type)))
            put("typeLabel", JsonPrimitive(WxMapPlaceTypes.labelOf(p.type)))
            // 生效规模：存档值合法就用，否则按类型默认表补（老档 size 为空）。
            put("size", JsonPrimitive(WxMapPlaceSizes.of(p.size, p.type)))
            put("x", coordOrNull(p.x))
            put("y", coordOrNull(p.y))
            put("road", JsonPrimitive(p.road))
            put("region", JsonPrimitive(p.region))
            put("district", JsonPrimitive(districtOf[p.name].orEmpty()))
            put("description", JsonPrimitive(p.description))
            put("planned", JsonPrimitive(p.planned))
            // onMap = 画在主图上（已规划且是本地地点）；false 的只出现在待规划列表或雾团里。
            put("onMap", JsonPrimitive(p.name in painted))
            put("source", JsonPrimitive(p.source))
            put("fixed", JsonPrimitive(p.fixed))
        }
    }))
    put("districts", JsonArray(map.districts.map { d ->
        buildJsonObject {
            put("name", JsonPrimitive(d.name))
            put("side", JsonPrimitive(d.side))
            put("direction", JsonPrimitive(d.direction))
            put("places", strings(d.places))
        }
    }))
    put("fogRegions", JsonArray(map.fogRegions.map { f ->
        buildJsonObject {
            put("name", JsonPrimitive(f.name))
            put("description", JsonPrimitive(f.description))
            put("direction", JsonPrimitive(f.direction))
        }
    }))
    put("myPlace", JsonPrimitive(map.myPlace))
    put("myHomes", strings(map.myHomes))
    put("myFogRegion", JsonPrimitive(map.myFogRegion))
    put("contactDefaults", JsonArray(map.contactDefaults.map { (contactId, places) ->
        buildJsonObject {
            put("contact", JsonPrimitive(data.contact(contactId)?.displayName() ?: contactId))
            put("home", JsonPrimitive(places.home))
            put("work", JsonPrimitive(places.work))
            put("hangouts", strings(places.hangouts))
        }
    }))
    map.lastValidation?.let { v ->
        put("validation", buildJsonObject {
            put("severe", JsonPrimitive(v.severe))
            put("errors", JsonArray(v.errors.map { e ->
                buildJsonObject {
                    put("place", JsonPrimitive(e.placeName))
                    put("code", JsonPrimitive(e.code))
                    put("message", JsonPrimitive(e.message))
                }
            }))
        })
    }
}

/** 世界像素坐标：[x, y] 取整（像素再多是噪声）。 */
private fun px(x: Float, y: Float): JsonArray = buildJsonArray {
    add(x.roundToInt())
    add(y.roundToInt())
}

private fun pxPoints(pts: List<WxPoint>): JsonArray = JsonArray(pts.map { px(it.x, it.y) })

private fun pxPolygons(polys: List<List<WxPoint>>): JsonArray = JsonArray(polys.map(::pxPoints))

private fun argbHex(v: Long): String = "#" + v.toString(16).uppercase(Locale.US)

/** 九期城市几何（全部世界像素，见词汇表 layout.city）。 */
private fun cityJson(c: WxMapCity): JsonObject = buildJsonObject {
    put("worldPx", buildJsonArray {
        add(WxMapWorld.W)
        add(WxMapWorld.H)
    })
    put("landPolygon", pxPoints(c.landPoly))
    put("sea", c.sea?.let { sea ->
        buildJsonObject {
            put("side", JsonPrimitive(sea.side))
            put("coast", pxPoints(sea.coast))
        }
    } ?: JsonNull)
    put("coastRoad", c.coastRoad?.let(::pxPoints) ?: JsonNull)
    put("hills", JsonArray(c.hills.map { b ->
        buildJsonObject {
            put("c", px(b.x, b.y))
            put("rx", JsonPrimitive(b.rx.roundToInt()))
            put("ry", JsonPrimitive(b.ry.roundToInt()))
            put("main", JsonPrimitive(b.main))
        }
    }))
    put("pocketParks", pxPolygons(c.pocketParks))
    put("parcels", JsonArray(c.parcels.map { blk ->
        buildJsonObject {
            put("place", JsonPrimitive(blk.placeName))
            put("type", JsonPrimitive(blk.type))
            put("polygon", pxPoints(blk.polygon))
            put("center", px(blk.cx, blk.cy))
            put("theta", JsonPrimitive(blk.theta))
            put("box", buildJsonObject {
                put("uC", JsonPrimitive(blk.box.uC))
                put("vC", JsonPrimitive(blk.box.vC))
                put("w", JsonPrimitive(blk.box.w))
                put("d", JsonPrimitive(blk.box.d))
            })
        }
    }))
    put("roads", JsonArray(c.roadSegs.map { r ->
        buildJsonObject {
            put("a", px(r.a.x, r.a.y))
            put("b", px(r.b.x, r.b.y))
            put("major", JsonPrimitive(r.major))
            put("alpha", JsonPrimitive(r.alpha))
            put("far", JsonPrimitive(r.far))
            put("name", JsonPrimitive(r.name))
            put("level", JsonPrimitive(r.level))
        }
    }))
    put("trees", JsonArray(c.trees.map { t ->
        buildJsonObject {
            put("c", px(t.x, t.y))
            put("r", JsonPrimitive(t.r))
            put("variant", JsonPrimitive(t.variant))
        }
    }))
    put("roadLabels", JsonArray(c.roadLabels.map { rl ->
        buildJsonObject {
            put("name", JsonPrimitive(rl.name))
            put("c", px(rl.x, rl.y))
            put("angle", JsonPrimitive(rl.angle))
        }
    }))
    put("props", JsonArray(c.props.map { (place, props) ->
        buildJsonObject {
            put("place", JsonPrimitive(place))
            put("boxes", JsonArray(props.boxes.map { b ->
                    buildJsonObject {
                        put("u", JsonPrimitive(b.u))
                        put("v", JsonPrimitive(b.v))
                        put("w", JsonPrimitive(b.w))
                        put("d", JsonPrimitive(b.d))
                        put("h", JsonPrimitive(b.h))
                        put("theta", JsonPrimitive(b.theta))
                        put("style", JsonPrimitive(b.style))
                        put("roof", b.roof?.let(::JsonPrimitive) ?: JsonNull)
                        put("accent", b.accent?.let { a ->
                            buildJsonObject {
                                put("top", JsonPrimitive(argbHex(a.top)))
                                put("left", JsonPrimitive(argbHex(a.left)))
                                put("right", JsonPrimitive(argbHex(a.right)))
                            }
                        } ?: JsonNull)
                    }
                }))
            put("trees", JsonArray(props.trees.map { t ->
                buildJsonObject {
                    put("c", px(t.x, t.y))
                    put("r", JsonPrimitive(t.r))
                    put("variant", JsonPrimitive(t.variant))
                }
            }))
            put("decals", JsonArray(props.decals.map { d ->
                buildJsonObject {
                    put("type", JsonPrimitive(d.type))
                    put("u", JsonPrimitive(d.u))
                    put("v", JsonPrimitive(d.v))
                    put("w", JsonPrimitive(d.w))
                    put("d", JsonPrimitive(d.d))
                    put("theta", JsonPrimitive(d.theta))
                    put("ru", JsonPrimitive(d.ru))
                    put("rv", JsonPrimitive(d.rv))
                    put("len", JsonPrimitive(d.len))
                }
            }))
        }
    }))
}

private fun layoutJson(l: WxMapLayout): JsonObject = buildJsonObject {
    put("corrected", JsonPrimitive(l.corrected))
    put("wholeFallback", JsonPrimitive(l.wholeFallback))
    put("places", JsonArray(l.places.map { pin ->
        buildJsonObject {
            put("name", JsonPrimitive(pin.placeName))
            put("xy", xy(pin.x, pin.y))
            put("road", JsonPrimitive(pin.road))
        }
    }))
    put("city", l.city?.let(::cityJson) ?: JsonNull)
    put("river", l.river?.let { river ->
        buildJsonObject {
            put("width", JsonPrimitive(r(river.width)))
            put("points", points(river.points))
        }
    } ?: JsonNull)
    // points 的含义随 type 变：sea = 海岸带多边形；river = 中心线；mountain = 山脊折线；forest = 树点阵。
    // width：sea = 带宽 / river = 河宽 / forest = 树点半径；mountain 不用。
    put("terrain", JsonArray(l.terrain.map { t ->
        buildJsonObject {
            put("type", JsonPrimitive(t.type))
            put("side", JsonPrimitive(t.side))
            put("name", JsonPrimitive(t.name))
            put("width", JsonPrimitive(r(t.width)))
            put("points", points(t.points))
        }
    }))
    put("districts", JsonArray(l.districts.map { d ->
        buildJsonObject {
            put("name", JsonPrimitive(d.name))
            put("polygon", points(d.polygon))
        }
    }))
    // 地名避让用的粗略占地矩形（归一化）；真正的街区在 city.parcels。
    put("footprints", JsonArray(l.footprints.map { fp ->
        buildJsonObject {
            put("place", JsonPrimitive(fp.placeName))
            put("center", xy(fp.center.x, fp.center.y))
            put("halfW", JsonPrimitive(r(fp.halfW)))
            put("halfH", JsonPrimitive(r(fp.halfH)))
            put("shape", JsonPrimitive(fp.shape))
        }
    }))
    put("fogAnchors", JsonArray(l.fogAnchors.map { a ->
        buildJsonObject {
            put("region", JsonPrimitive(a.region))
            put("xy", xy(a.cx, a.cy))
        }
    }))
    // 郊区肌理格子（与地图无关的固定装饰）：kind = tree 单树 / grove 三棵树 / field 田块。
    put("outskirts", JsonArray(wxMapOutskirtsCells().map { c ->
        buildJsonObject {
            put("kind", JsonPrimitive(c.kind.name.lowercase(Locale.US)))
            put("cx", JsonPrimitive(r(c.cx)))
            put("cy", JsonPrimitive(r(c.cy)))
            put("r", JsonPrimitive(r(c.r)))
            put("t", JsonPrimitive(r(c.t)))
        }
    }))
}

/**
 * 「我」的位置。[mePlaceName] 是画布上实际用的那个地点（已含回落）；placeSource 说明它是怎么来的：
 * myPlace = 存档里我所在的地点；myHome = 回落到 myHomes 之一；homeFallback = 回落到某个住宅类地点；
 * none = 不上图。
 */
private fun meJson(map: WxMapData, layout: WxMapLayout?, mePlaceName: String, meName: String): JsonObject {
    val pinOf = layout?.places?.associateBy { it.placeName }.orEmpty()
    val fogOf = layout?.fogAnchors?.associateBy { it.region }.orEmpty()
    return buildJsonObject {
        put("name", JsonPrimitive(meName))
        put("place", JsonPrimitive(mePlaceName))
        put(
            "placeSource",
            JsonPrimitive(
                when {
                    mePlaceName.isBlank() -> "none"
                    mePlaceName == map.myPlace -> "myPlace"
                    mePlaceName in map.myHomes -> "myHome"
                    else -> "homeFallback"
                },
            ),
        )
        put("myPlaceRaw", JsonPrimitive(map.myPlace))
        put("homes", strings(map.myHomes))
        put("fogRegion", JsonPrimitive(map.myFogRegion))
        // 我在画布上的位置：本地取图钉坐标，人在远方时取雾团锚点。
        val pos = mePlaceName.takeIf { it.isNotBlank() }?.let { pinOf[it] }?.let { xy(it.x, it.y) }
            ?: map.myFogRegion.takeIf { it.isNotBlank() }?.let { fogOf[it] }?.let { xy(it.cx, it.cy) }
        put("xy", pos ?: JsonNull)
    }
}

/**
 * 人物分类（2026-12-26 修正：原来按 contactId 非空判「联系人」，转正后联系人被删的附近的人会被误标）：
 * contact = 正式联系人（按联系人档画）；nearby = 附近的人；promoted = 附近的陌生人已转正、
 * 但联系人已不在档，仍按附近档案画。
 */
private fun personKind(person: WxMapPerson): String = when {
    person.nearbyId == null -> "contact"
    person.contactId != null -> "promoted"
    else -> "nearby"
}

private fun peopleJson(data: WechatData, layout: WxMapLayout?, people: List<WxMapPerson>): JsonArray {
    val pinOf = layout?.places?.associateBy { it.placeName }.orEmpty()
    val fogOf = layout?.fogAnchors?.associateBy { it.region }.orEmpty()
    return JsonArray(
        people.map { person ->
            buildJsonObject {
                put("key", JsonPrimitive(person.key))
                put("name", JsonPrimitive(person.name))
                put("kind", JsonPrimitive(personKind(person)))
                put("gender", JsonPrimitive(person.gender))
                put("mood", JsonPrimitive(person.mood))
                put("status", JsonPrimitive(person.statusText))
                put("place", JsonPrimitive(person.placeName))
                put("region", JsonPrimitive(person.region))
                // 此刻在画布上的位置：本地地点取图钉坐标，远方区域取雾团锚点；都没有 = null（不上图）。
                val pos = person.placeName.takeIf { it.isNotBlank() }?.let { pinOf[it] }?.let { xy(it.x, it.y) }
                    ?: person.region.takeIf { it.isNotBlank() }?.let { fogOf[it] }?.let { xy(it.cx, it.cy) }
                put("xy", pos ?: JsonNull)
                put("friend", JsonPrimitive(person.friend))
                put("shade", JsonPrimitive(person.shade))
                put("relationToMe", JsonPrimitive(person.relationToMe))
                put("identity", JsonPrimitive(person.identity))
                put("bio", JsonPrimitive(person.bio))
                put("appearance", JsonPrimitive(person.appearance))
                put("figure", JsonPrimitive(person.figure))
                put("personality", JsonPrimitive(person.personality))
                put("speechStyle", JsonPrimitive(person.speechStyle))
                put("relations", JsonPrimitive(person.relations))
                put("recentNotes", strings(person.recentNotes))
                val routine = data.nearbyPeople.firstOrNull { it.id == person.nearbyId }?.routine
                put(
                    "routine",
                    routine?.let {
                        buildJsonObject {
                            put("home", JsonPrimitive(it.home))
                            put("work", JsonPrimitive(it.work))
                            put("hangouts", strings(it.hangouts))
                            put("homeStatus", JsonPrimitive(it.homeStatus))
                            put("workStatus", JsonPrimitive(it.workStatus))
                            put("hangoutStatus", JsonPrimitive(it.hangoutStatus))
                        }
                    } ?: JsonNull,
                )
            }
        },
    )
}

/** 解析不到位置、没画在地图上的人：光看 people 会不知道还有谁没上图。 */
private fun unlocatedPeopleJson(data: WechatData, people: List<WxMapPerson>): JsonArray {
    val locatedContacts = people.mapTo(HashSet()) { it.contactId }
    val locatedNearby = people.mapTo(HashSet()) { it.nearbyId }
    return JsonArray(
        data.contacts.filter { it.id !in locatedContacts }.map { c ->
            buildJsonObject {
                put("name", JsonPrimitive(c.displayName()))
                put("kind", JsonPrimitive("contact"))
            }
        } + data.nearbyPeople
            // 已转正且联系人还在档的，统一画在联系人那条，不算「没上图」。
            .filter { p -> !(p.promotedContactId != null && data.contact(p.promotedContactId) != null) }
            .filter { it.id !in locatedNearby }
            .map { p ->
                buildJsonObject {
                    put("name", JsonPrimitive(p.name))
                    put("kind", JsonPrimitive("nearby"))
                }
            },
    )
}

/** #AARRGGBB：走公开的 RGBA 分量换算，不碰 android.graphics，JVM 单测可跑。 */
private fun Color.hex(): String {
    fun channel(v: Float) = (v.coerceIn(0f, 1f) * 255f).roundToInt()
    return String.format(
        Locale.US,
        "#%02X%02X%02X%02X",
        channel(alpha),
        channel(red),
        channel(green),
        channel(blue),
    )
}

private fun styleJson(map: WxMapData, isDark: Boolean): JsonObject {
    val base = wxMapBaseColors(map.theme, isDark)
    val mc = WxMapSemantic
    val families = listOf(
        "home" to mc.pinHome,
        "work" to mc.pinWork,
        "cafe" to mc.pinCafe,
        "school" to mc.pinSchool,
        "park" to mc.pinPark,
        "hospital" to mc.pinHospital,
        "shop" to mc.pinShop,
        "life" to mc.pinLife,
        "other" to mc.pinOther,
    )
    return buildJsonObject {
        put("theme", JsonPrimitive(WxMapTheme.normalize(map.theme)))
        put("isDark", JsonPrimitive(isDark))
        put("palette", buildJsonObject {
            listOf(
                "paper" to base.paper,
                "block" to base.block,
                "blockLine" to base.blockLine,
                "roadCase" to base.roadCase,
                "roadFill" to base.roadFill,
                "water" to base.water,
                "waterEdge" to base.waterEdge,
                "park" to base.park,
                "parkTree" to base.parkTree,
                "fog" to base.fog,
                "pinBg" to base.pinBg,
                "labelBg" to base.labelBg,
                "labelFg" to base.labelFg,
                "parcelFill" to base.parcelFill,
                "parcelLine" to base.parcelLine,
                "roof" to base.roof,
                "wall" to base.wall,
                "shadow" to base.shadow,
            ).forEach { (name, color) -> put(name, JsonPrimitive(color.hex())) }
        })
        put("semantic", buildJsonObject {
            put("me", JsonPrimitive(mc.meDot.hex()))
            put("mood", buildJsonObject {
                put("愉悦", JsonPrimitive(mc.moodJoy.hex()))
                put("平静", JsonPrimitive(mc.moodCalm.hex()))
                put("低落", JsonPrimitive(mc.moodLow.hex()))
                put("烦躁", JsonPrimitive(mc.moodAnnoy.hex()))
                put("戒备", JsonPrimitive(mc.moodGuard.hex()))
            })
            put("pinFamily", buildJsonObject {
                families.forEach { (name, color) -> put(name, JsonPrimitive(color.hex())) }
            })
            put("homeMark", JsonPrimitive(mc.pinHomeMark.hex()))
        })
        put("pinFamilyByType", buildJsonObject {
            for (type in WxMapPlaceTypes.ALL + WxMapPlaceTypes.OTHER) {
                val tint = wxMapPinColor(type, mc)
                put(type, JsonPrimitive(families.first { it.second == tint }.first))
            }
        })
        put("city", buildJsonObject {
            val cc = wxMapCityColors(map.theme, isDark)
            listOf(
                "parcelApartment" to cc.parcelApartment,
                "parcelHouse" to cc.parcelHouse,
                "parcelPark" to cc.parcelPark,
                "parcelSchool" to cc.parcelSchool,
                "parcelHospital" to cc.parcelHospital,
                "parcelBorder" to cc.parcelBorder,
                "pocketGreen" to cc.pocketGreen,
                "paving" to cc.paving,
                "roadCase" to cc.roadCase,
                "roadFill" to cc.roadFill,
                "roadDash" to cc.roadDash,
                "seaDeep" to cc.seaDeep,
                "seaShallow" to cc.seaShallow,
                "beach" to cc.beach,
                "coastGreen" to cc.coastGreen,
                "hill" to cc.hill,
                "hillLight" to cc.hillLight,
                "treeTrunk" to cc.treeTrunk,
                "shadow" to cc.shadow,
                "bldgTop" to cc.bldgTop,
                "bldgLeft" to cc.bldgLeft,
                "bldgRight" to cc.bldgRight,
                "glassTop" to cc.glassTop,
                "glassLeft" to cc.glassLeft,
                "glassRight" to cc.glassRight,
                "windowLine" to cc.windowLine,
                "glassLine" to cc.glassLine,
                "roadLabel" to cc.roadLabel,
                "labelHalo" to cc.labelHalo,
                "vignette" to cc.vignette,
            ).forEach { (name, color) -> put(name, JsonPrimitive(color.hex())) }
            put("treeFill", JsonArray(cc.treeFill.map { JsonPrimitive(it.hex()) }))
        })
        // 路宽是**世界像素**（随缩放），不是 dp。
        put("roadWidthPx", buildJsonObject {
            put("minorCase", JsonPrimitive(11.5f))
            put("minor", JsonPrimitive(8.8f))
            put("majorCase", JsonPrimitive(19.5f))
            put("major", JsonPrimitive(15.8f))
            put("coastCase", JsonPrimitive(21.5f))
            put("coast", JsonPrimitive(17.5f))
            put("dash", JsonArray(listOf(8f, 8f).map(::JsonPrimitive)))
        })
        put("pinDp", buildJsonObject {
            put("radius", JsonPrimitive(WX_MAP_PIN_RADIUS_DP))
            put("border", JsonPrimitive(1.5f))
            put("meHereBorder", JsonPrimitive(2.5f))
            put("icon", JsonPrimitive(12f))
            put("homeBadge", JsonPrimitive(14f))
        })
        put("avatarDp", buildJsonObject {
            put("size", JsonPrimitive(WX_MAP_AVATAR_SIZE_DP))
            put("moreBubble", JsonPrimitive(WX_MAP_AVATAR_MORE_SIZE_DP))
            put("ringRadius", JsonPrimitive(WX_MAP_AVATAR_RING_RADIUS_DP))
            put("meSize", JsonPrimitive(WX_MAP_ME_AVATAR_DP))
            // 头像环三个槽位的角度（度，y 轴向下）：左上 150° / 正上 90° / 右上 30°；「+N」气泡占右下 30°。
            put("ringDegrees", JsonArray(listOf(-150f, -90f, -30f, 30f).map(::JsonPrimitive)))
            put("ringMax", JsonPrimitive(WX_MAP_AVATAR_RING_MAX))
        })
        put("zoom", buildJsonObject {
            put("min", JsonPrimitive(WX_MAP_MIN_SCALE))
            put("max", JsonPrimitive(WX_MAP_MAX_SCALE))
            put("default", JsonPrimitive(WX_MAP_DEFAULT_SCALE))
        })
        put("worldFogBand", JsonPrimitive(0.22f))
        put("drawOrder", strings(EXPORT_DRAW_ORDER))
    }
}

/** App 自己的绘制次序（drawCityBaseMap + 图钉层），给对方当参考；线宽都是世界像素。 */
private val EXPORT_DRAW_ORDER: List<String> = listOf(
    "① 纸面：palette.paper 铺满视口。",
    "② 郊区肌理 layout.outskirts（归一化坐标）：tree 一棵树 / grove 三棵错开的小树 / field 圆角田块，越靠外越透明；再画 layout.terrain 的 mountain 山脊细线与 forest 树点。",
    "③ 山丘 city.hills：以 c 为心的径向渐变椭圆（rx / ry），主坡 hill、次坡 hillLight，渐到透明。",
    "④ 街心绿地 city.pocketParks：多边形圆角（18px）填 pocketGreen。",
    "⑤ 围合园区底：city.parcels 里 type 属于公寓 / 宅邸 / 公园 / 学校 / 医院的，polygon 圆角（16px）填 city.parcel* 对应色 + parcelBorder 1.25px 描边。",
    "⑥ 河 layout.river：沿 points 画粗线，先 waterEdge（宽 + 2）再 water（宽 width，归一化按画布宽换算）。",
    "⑦ 海 city.sea：从海岸线 coast 往海的方向叠四条带（每条从自己的边线铺到画布外缘）：陆地侧 -24 绿化带 coastGreen → -2 沙滩 beach → +22 浅海 seaShallow → +64 深海 seaDeep；海岸绿化带上每 72px 一棵树，三个码头 + 小船，六道浪花线。",
    "⑧ 路网 city.roads + coastRoad，三遍画：全部路缘描边 roadCase（支路 11.5 / 主干道 19.5 / 滨海大道 21.5）→ 全部路面 roadFill（8.8 / 15.8 / 17.5）→ 主干道与滨海大道中心虚线 roadDash（1.15，8 上 8 下）。每段的 far（0 城里白路 → 1 远景细灰线）把路宽连续收细（路缘到 2.2~3.6、白芯到 0）、路缘色向远路线色过渡；alpha 只控制端点收笔 / 最远端颜色淡回纸面。",
    "⑨ 贴地装饰 city.props[].decals：按 type 画铺装 / 池塘 / 跑道 / 停车位 / 铁轨 / 咖啡座（局部坐标 → 世界像素）。",
    "⑩ 路名 city.roadLabels：10.5px 字沿 angle 旋转，白色描边光晕 3px + roadLabel 色。",
    "⑪ 楼与树：city.trees ∪ 每个 parcels 的 props.boxes / props.trees，按脚底 y 从小到大画；每栋楼先画投影（右下偏 h·0.44 / h·0.26），再画朝向观者的两个立面（左 bldgLeft / 右 bldgRight，玻璃楼用 glass*，accent 可覆盖）+ 窗格线，再画屋顶（上移 h）+ 白描边 + 0.82 倍内嵌淡影；坡顶 / 红十字 / 天窗 / 遮阳棚按 style / roof。树 = 投影椭圆 + 树干 + 树冠 + 高光。",
    "⑫ 世界边缘雾：worldRect 之外实心 fog，从边缘向内 0.22 宽度渐变到透明；再在视口四边压 vignette 渐晕。",
    "⑬ 地点图钉：类别色实心圆章（直径 24dp）+ 白色类型图标 + 名字浮字，钉在 parcels[].center；我在此地的圆章换红边，我的家在左上角叠黄色小房子角标。",
    "⑭ 人物头像：所在地点的图钉周围按 avatarDp.ringDegrees 排 1~3 个头像，多出的人折成「+N」；心情画成小色点。",
    "⑮ 远方雾团 layout.fogAnchors：贴边雾团药丸，写区域名，该区域的人物头像排在旁边。",
    "⑯ 我：所在地点图钉的左下角（圆心偏 -14dp / +14dp）放自己的头像，红色描边。",
)

// ----------------------------------------------------------------------
// 输出排版：顶层展开、叶子压缩
// ----------------------------------------------------------------------

private const val EXPORT_OBJECT_EXPAND_MAX_DEPTH = 1
private const val EXPORT_ARRAY_EXPAND_MAX_DEPTH = 2
private val EXPORT_COMPACT_JSON = Json { prettyPrint = false }

/** 每条路 / 每个地点 / 每个人各占一行，数字坐标不折行：人能扫读，体积也只有纯 pretty 的一半不到。 */
private fun wxMapExportRender(root: JsonObject): String {
    val out = StringBuilder(32 * 1024)
    emitJson(out, root, null, 0)
    return out.toString()
}

private fun emitJson(out: StringBuilder, element: JsonElement, key: String?, indent: Int) {
    out.append("  ".repeat(indent))
    if (key != null) {
        out.append(EXPORT_COMPACT_JSON.encodeToString(JsonElement.serializer(), JsonPrimitive(key))).append(": ")
    }
    val expand = when (element) {
        is JsonObject -> indent <= EXPORT_OBJECT_EXPAND_MAX_DEPTH
        is JsonArray -> indent <= EXPORT_ARRAY_EXPAND_MAX_DEPTH
        else -> false
    }
    if (expand) {
        val items: List<Pair<String?, JsonElement>> = when (element) {
            is JsonObject -> element.map { (k, v) -> k to v }
            is JsonArray -> element.map { null to it }
            else -> emptyList()
        }
        out.append(if (element is JsonObject) "{\n" else "[\n")
        items.forEachIndexed { i, (k, v) ->
            emitJson(out, v, k, indent + 1)
            if (i != items.size - 1) out.append(',')
            out.append('\n')
        }
        out.append("  ".repeat(indent)).append(if (element is JsonObject) '}' else ']')
        return
    }
    out.append(EXPORT_COMPACT_JSON.encodeToString(JsonElement.serializer(), element))
}
