package app.tellev.feature.wechat.map

import app.tellev.feature.wechat.WxIconData

/**
 * 地点类型图标（24×24 视口、线框风、单色 tint）：图钉圆章与图例共用。
 * 类型体系见 [app.tellev.core.wechat.map.WxMapPlaceTypes]；`other` / 未知返回 null，
 * 图钉退回画一个小色点。
 */
internal fun wxMapTypeIcon(type: String): WxIconData? = when (type) {
    "house" -> WxMapIc.house
    "apartment" -> WxMapIc.apartment
    "work" -> WxMapIc.work
    "school" -> WxMapIc.school
    "cafe" -> WxMapIc.cafe
    "restaurant" -> WxMapIc.restaurant
    "bar" -> WxMapIc.bar
    "shop" -> WxMapIc.shop
    "park" -> WxMapIc.park
    "hospital" -> WxMapIc.hospital
    "cinema" -> WxMapIc.cinema
    "gym" -> WxMapIc.gym
    "station" -> WxMapIc.station
    "hotel" -> WxMapIc.hotel
    "square" -> WxMapIc.square
    "market" -> WxMapIc.market
    "courtyard" -> WxMapIc.courtyard
    "inn" -> WxMapIc.inn
    "teahouse" -> WxMapIc.teahouse
    "yamen" -> WxMapIc.yamen
    "temple" -> WxMapIc.temple
    "clinic" -> WxMapIc.clinic
    "stage" -> WxMapIc.stage
    "sect" -> WxMapIc.sect
    "cave" -> WxMapIc.cave
    "alchemy" -> WxMapIc.alchemy
    "arena" -> WxMapIc.arena
    "pavilion" -> WxMapIc.pavilion
    "spring" -> WxMapIc.spring
    else -> null
}

/** 线框图标的统一描边宽度（24 视口单位）。 */
private const val STROKE = 1.7f

private fun line(source: String, vararg paths: String): WxIconData =
    WxIconData(source, paths.toList(), strokeWidth = STROKE)

/** 全部地点类型图标（lazy 构造，首次用才解析 path）。 */
private object WxMapIc {
    val house = line(
        "map-house",
        "M3.5 11L12 4l8.5 7",
        "M6 9.5V20h12V9.5",
        "M10 20v-5h4v5",
    )
    val apartment = line(
        "map-apartment",
        "M7 3h10v18H7z",
        "M7 8h10M7 12h10M7 16h10",
        "M10.5 21v-3h3v3",
    )
    val work = line(
        "map-work",
        "M4.5 21V4h15v17",
        "M8 8h8M8 12h8M8 16h8",
        "M2.5 21h19",
    )
    val school = line(
        "map-school",
        "M5 5.5C6.5 4.5 9.5 4.5 11 5.5V19c-1.5-1-4.5-1-6 0z",
        "M19 5.5C17.5 4.5 14.5 4.5 13 5.5V19c1.5-1 4.5-1 6 0z",
    )
    val cafe = line(
        "map-cafe",
        "M5 8h10v4.5a5 5 0 0 1-10 0z",
        "M15 9.2h2a2.2 2.2 0 0 1 0 4.4h-2",
        "M4 19.5h12",
        "M8 3.2c0 .8 1 .8 1 1.6M11 3.2c0 .8 1 .8 1 1.6",
    )
    val restaurant = line(
        "map-restaurant",
        "M7 3v7M4.8 3v3.2a2.2 2.2 0 0 0 4.4 0V3M7 10v11",
        "M16.5 3c-1.6 2.2-2.2 4.2-2.2 6 0 1.6.8 2.6 2.2 3.2V21",
    )
    val bar = line(
        "map-bar",
        "M4.5 4h15l-7.5 8z",
        "M12 12v7.5M8 20h8",
    )
    val shop = line(
        "map-shop",
        "M4 9h16l-1.4-4.6H5.4z",
        "M5.5 9V20h13V9",
        "M10 20v-6h4v6",
    )
    val park = line(
        "map-park",
        "M12 21v-6.5",
        "M12 4.2a4.6 4.6 0 0 1 0 9.2 4.6 4.6 0 0 1 0-9.2z",
        "M12 14.5l-3-3M12 14.5l3-3",
    )
    val hospital = line(
        "map-hospital",
        "M10 3.5h4v6.5h6.5v4H14v6.5h-4V14H3.5v-4H10z",
    )
    val cinema = line(
        "map-cinema",
        "M3.5 8.5h17v12h-17z",
        "M6 8.5l2-4.5M10 8.5l2-4.5M14 8.5l2-4.5M18 8.5l2-4.5",
        "M3.5 8.5h17",
    )
    val gym = line(
        "map-gym",
        "M8 12h8",
        "M6 8v8M18 8v8",
        "M3.2 10v4M20.8 10v4",
    )
    val station = line(
        "map-station",
        "M6 3.5h12v13H6z",
        "M9 7h6v4H9z",
        "M9 13.5h.01M15 13.5h.01",
        "M6.5 16.5L4 21M17.5 16.5L20 21M8 21h8",
    )
    val hotel = line(
        "map-hotel",
        "M3 17.5V11h11.5a4.5 4.5 0 0 1 4.5 4.5v2",
        "M3 17.5h18",
        "M3 11V7.5h4.5V11",
    )
    val square = line(
        "map-square",
        "M12 3v18",
        "M12 4.2h7v5h-7",
        "M7.5 21h9",
    )
    val market = line(
        "map-market",
        "M4 10l2-5h12l2 5",
        "M6 10v10M18 10v10",
        "M5 15h14",
    )
    val courtyard = line(
        "map-courtyard",
        "M3 10l9-6 9 6",
        "M6.5 10v10h11V10",
        "M10 20v-5.5h4V20",
    )
    val inn = line(
        "map-inn",
        "M6 3v18",
        "M6 4.5h12l-2.2 3 2.2 3H6",
        "M3.5 21h14",
    )
    val teahouse = line(
        "map-teahouse",
        "M6.5 11h11v4.5a4.5 4.5 0 0 1-4.5 4.5h-2a4.5 4.5 0 0 1-4.5-4.5z",
        "M17.5 12l3-2",
        "M6.5 12.5h-2a2 2 0 0 0 0 4h2",
        "M9.5 3.5c0 1 1 1 1 2M13 3.5c0 1 1 1 1 2",
    )
    val yamen = line(
        "map-yamen",
        "M4.5 8.5h15v7h-15z",
        "M4.5 8.5c0-1.5 3.3-2.5 7.5-2.5s7.5 1 7.5 2.5",
        "M7.5 15.5V21M16.5 15.5V21",
        "M4.5 21h15",
    )
    val temple = line(
        "map-temple",
        "M4 9l8-5.5L20 9",
        "M5.5 14l6.5-4 6.5 4",
        "M6.5 19h11M8 14v5M16 14v5",
    )
    val clinic = line(
        "map-clinic",
        "M7.5 8.5h9l-1 8a4 4 0 0 1-7 0z",
        "M14.5 3.5l-3 6.5",
    )
    val stage = line(
        "map-stage",
        "M3.5 20V9a8.5 8.5 0 0 1 17 0v11",
        "M7 20V10a5 5 0 0 1 10 0v10",
        "M3.5 20h17",
    )
    val sect = line(
        "map-sect",
        "M12 2.5v13",
        "M7.5 15.5h9",
        "M12 15.5V21",
        "M10 18.5h4",
    )
    val cave = line(
        "map-cave",
        "M2.5 21L9 9l4.2 7.5L15.5 13l6 8",
        "M13.5 21v-4.5a2.6 2.6 0 0 1 5.2 0V21",
    )
    val alchemy = line(
        "map-alchemy",
        "M6.5 10h11v3.5a5.5 5.5 0 0 1-11 0z",
        "M8.5 19.5l-1 2M15.5 19.5l1 2",
        "M6.5 11.5h-3M17.5 11.5h3",
        "M10 3.5c0 1 1 1 1 2M13 3.5c0 1 1 1 1 2",
    )
    val arena = line(
        "map-arena",
        "M6 16.5l2-4h8l2 4",
        "M4 20.5h16",
        "M8 16.5v4M16 16.5v4",
    )
    val pavilion = line(
        "map-pavilion",
        "M3 9.5L12 4l9 5.5",
        "M7 9.5V18M17 9.5V18",
        "M5 18h14M4 21h16",
    )
    val spring = line(
        "map-spring",
        "M12 3.2c3 3.8 5 6.3 5 8.8a5 5 0 0 1-10 0c0-2.5 2-5 5-8.8z",
        "M6 20.5c2-1 4-1 6 0s4 1 6 0",
    )
}