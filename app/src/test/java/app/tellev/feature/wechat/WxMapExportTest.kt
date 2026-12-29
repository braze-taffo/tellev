package app.tellev.feature.wechat

import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WxContact
import app.tellev.core.wechat.WxContactPlaces
import app.tellev.core.wechat.WxDistrict
import app.tellev.core.wechat.WxFogRegion
import app.tellev.core.wechat.WxMapData
import app.tellev.core.wechat.WxMoodState
import app.tellev.core.wechat.WxNearbyPerson
import app.tellev.core.wechat.WxNearbyRoutine
import app.tellev.core.wechat.WxPlace
import app.tellev.core.wechat.map.WxMapEngineReal
import app.tellev.core.wechat.map.WxMapLayout
import app.tellev.core.wechat.map.WxFogAnchor
import app.tellev.core.wechat.map.WxPlacedPin
import app.tellev.feature.wechat.map.wxMapExportJson
import app.tellev.feature.wechat.map.wxMapMePlaceName
import app.tellev.feature.wechat.map.wxMapResolvePeople
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 地图完整数据导出（菜单「复制地图与人物信息」）：贴给别的 AI 照着重画，数据必须齐且自洽。 */
class WxMapExportTest {

    @Rule
    @JvmField
    val tmp = TemporaryFolder()

    private fun sampleMap() = WxMapData(
        id = "m1",
        worldName = "云梦泽",
        style = "水乡修仙",
        theme = "ancient_ink",
        scale = "city",
        places = listOf(
            WxPlace(name = "林家宅院", type = "courtyard", x = 0.2f, y = 0.3f, road = "青石街", description = "老宅"),
            WxPlace(name = "茶楼", type = "teahouse", x = 0.5f, y = 0.5f, road = "青石街"),
            WxPlace(name = "宗门", type = "sect", x = 0.8f, y = 0.7f),
            // 远方区域的地点：不进主图布局。
            WxPlace(name = "雾都客栈", type = "inn", region = "北荒"),
            // 待规划：只有名字。
            WxPlace(name = "新地名", planned = false),
        ),
        districts = listOf(WxDistrict(name = "旧城", places = listOf("林家宅院", "茶楼"), direction = "W")),
        fogRegions = listOf(WxFogRegion(name = "北荒", description = "极北之地", direction = "N")),
        contactDefaults = mapOf(
            "c1" to WxContactPlaces(home = "林家宅院", work = "茶楼", hangouts = listOf("茶楼")),
        ),
        // 存档里我在一个没画上图的地点 → 画布回落到 myHomes 的第一处。
        myPlace = "不存在的地点",
        myHomes = listOf("林家宅院"),
    )

    private fun sampleData(map: WxMapData) = WechatData(
        map = map,
        nowMillis = 1_700_000_000_000L,
        contacts = listOf(
            WxContact(id = "c1", nickname = "林夏", placeName = "林家宅院"),
            // 没位置 → 不上图，应进 unlocatedPeople。
            WxContact(id = "c2", nickname = "路人"),
        ),
        nearbyPeople = listOf(
            WxNearbyPerson(id = "n1", name = "苏清", placeName = "茶楼", mood = WxMoodState(mood = "愉悦")),
            WxNearbyPerson(
                id = "n2",
                name = "阿远",
                region = "北荒",
                routine = WxNearbyRoutine(home = "雾都客栈", work = "", hangouts = emptyList()),
            ),
            WxNearbyPerson(id = "n3", name = "漂着"),
            // 已转正但联系人已不在档：contactId 是悬空值，不能被标成「联系人」。
            WxNearbyPerson(id = "n4", name = "旧识", placeName = "林家宅院", promotedContactId = "c9"),
        ),
    )

    private fun export(map: WxMapData, layout: WxMapLayout, isDark: Boolean = false): Pair<String, JsonObject> {
        val data = sampleData(map)
        val people = wxMapResolvePeople(data, tmp.newFolder())
        val mePlace = wxMapMePlaceName(map, layout)
        val text = wxMapExportJson(data, map, layout, people, mePlace, "我", isDark)
        return text to Json.parseToJsonElement(text).jsonObject
    }

    private fun JsonObject.obj(key: String): JsonObject = getValue(key).jsonObject
    private fun JsonObject.arr(key: String) = getValue(key).jsonArray
    private fun JsonObject.str(key: String): String = getValue(key).jsonPrimitive.content
    private fun peopleNamed(root: JsonObject, name: String): JsonObject =
        root.arr("people").map { it.jsonObject }.first { it.str("name") == name }

    @Test
    fun `export carries every section of map, geometry, people and style`() {
        val map = sampleMap()
        val layout = WxMapEngineReal().layout(map)
        val (text, root) = export(map, layout)

        println("wxMapExportJson chars=${text.length} lines=${text.lineSequence().count()}")
        assertEquals("tellev-wechat-map", root.str("format"))
        for (key in listOf("readme", "fields", "coords", "map", "layout", "me", "people", "unlocatedPeople", "style")) {
            assertTrue("missing $key", root.containsKey(key))
        }

        val coords = root.obj("coords")
        assertEquals(10000.0, coords["metersPerUnit"]!!.jsonPrimitive.double, 1e-6)
        assertEquals(true, coords["ancient"]!!.jsonPrimitive.content.toBoolean())

        val mapJson = root.obj("map")
        assertEquals("ancient_ink", mapJson.str("theme"))
        assertEquals("city", mapJson.str("scale"))
        assertEquals("林夏", mapJson.arr("contactDefaults").first().jsonObject.str("contact"))
        val places = mapJson.arr("places").map { it.jsonObject }
        val courtyard = places.first { it.str("name") == "林家宅院" }
        assertEquals("旧城", courtyard.str("district"))
        assertEquals("M", courtyard.str("size"))
        assertEquals(true, courtyard.str("onMap").toBoolean())
        val far = places.first { it.str("name") == "雾都客栈" }
        assertEquals("北荒", far.str("region"))
        assertFalse(far.str("onMap").toBoolean())
        val planned = places.first { it.str("name") == "新地名" }
        assertFalse(planned.str("planned").toBoolean())

        // 底图几何：主图 3 个图钉（远方 + 待规划不进）、每地点一块街区 + 楼体、路段、雾团锚点一区域一个。
        val layoutJson = root.obj("layout")
        assertEquals(3, layoutJson.arr("places").size)
        val city = root.obj("city")
        assertEquals(listOf(1560.0, 3432.0), city.arr("worldPx").map { it.jsonPrimitive.double })
        assertEquals(3, city.arr("parcels").size)
        for (parcel in city.arr("parcels").map { it.jsonObject }) {
            assertTrue(parcel.arr("polygon").size >= 3)
            assertTrue(parcel.obj("box").keys.containsAll(listOf("uC", "vC", "w", "d")))
        }
        assertTrue(city.arr("roads").isNotEmpty())
        for (road in city.arr("roads").map { it.jsonObject }) {
            assertEquals(2, road.arr("a").size)
            assertEquals(2, road.arr("b").size)
            assertTrue(road.getValue("alpha").jsonPrimitive.double > 0.0)
        }
        // 楼体在世界像素里，带样式 / 屋顶 / 三面色；props 是数组，一地点一条。
        val props = city.arr("props").map { it.jsonObject }
        assertEquals(3, props.size)
        val courtyardBoxes = props.first { it.str("place") == "林家宅院" }.arr("boxes").map { it.jsonObject }
        assertTrue(courtyardBoxes.isNotEmpty())
        assertEquals("villa", courtyardBoxes.first().str("style"))
        assertEquals("北荒", layoutJson.arr("fogAnchors").first().jsonObject.str("region"))
        assertEquals(3, layoutJson.arr("footprints").size)
        assertTrue(layoutJson.arr("outskirts").isNotEmpty())
        for (key in listOf("river", "terrain", "districts")) assertTrue(layoutJson.containsKey(key))
        assertTrue(root.containsKey("city"))
        // 路宽是世界像素，不再是 dp。
        val roadWidth = root.obj("style").obj("roadWidthPx")
        assertEquals(15.8, roadWidth.getValue("major").jsonPrimitive.double, 1e-9)
        assertTrue(root.obj("style").obj("city").keys.contains("bldgTop"))
    }

    @Test
    fun `me reports where the drawn place came from`() {
        val map = sampleMap()
        val layout = WxMapEngineReal().layout(map)
        val (_, root) = export(map, layout)

        val me = root.obj("me")
        // 存档原值没画上图的地点，回落到了 myHomes：原值与来源都要说清。
        assertEquals("林家宅院", me.str("place"))
        assertEquals("不存在的地点", me.str("myPlaceRaw"))
        assertEquals("myHome", me.str("placeSource"))
        val pin = layout.places.first { it.placeName == "林家宅院" }
        val xy = me["xy"]!!.jsonArray
        assertEquals(pin.x.toDouble(), xy[0]!!.jsonPrimitive.double, 1e-4)
        assertEquals(pin.y.toDouble(), xy[1]!!.jsonPrimitive.double, 1e-4)
    }

    @Test
    fun `person kind and position are resolved against the layout`() {
        val map = sampleMap()
        val layout = WxMapEngineReal().layout(map)
        val (_, root) = export(map, layout)

        assertEquals("contact", peopleNamed(root, "林夏").str("kind"))
        assertEquals("nearby", peopleNamed(root, "苏清").str("kind"))
        // 悬空的 promotedContactId：是「已转正但联系人不在档」，不是联系人。
        assertEquals("promoted", peopleNamed(root, "旧识").str("kind"))

        val teahouse = layout.places.first { it.placeName == "茶楼" }
        val suQing = peopleNamed(root, "苏清")["xy"]!!.jsonArray
        assertEquals(teahouse.x.toDouble(), suQing[0]!!.jsonPrimitive.double, 1e-4)
        val anchor = layout.fogAnchors.first { it.region == "北荒" }
        val yuan = peopleNamed(root, "阿远")["xy"]!!.jsonArray
        assertEquals(anchor.cx.toDouble(), yuan[0]!!.jsonPrimitive.double, 1e-4)
        // 作息表只跟附近的人走。
        assertEquals("雾都客栈", peopleNamed(root, "阿远").obj("routine").str("home"))
        assertTrue(peopleNamed(root, "林夏")["routine"] is JsonNull)

        // 没上图的人单列，拿到数据的一方才知道还有谁没画。
        val unlocated = root.arr("unlocatedPeople").map { it.jsonObject.str("name") }
        assertEquals(listOf("路人", "漂着"), unlocated)
    }

    @Test
    fun `style palette follows theme and wechat dark mode`() {
        val map = sampleMap()
        val layout = WxMapEngineReal().layout(map)

        val (_, light) = export(map, layout, isDark = false)
        assertEquals(false, light.obj("style").str("isDark").toBoolean())
        // ancient_ink 的底图纸面 2026-12-26 对齐原型 ancient_ink（#EBE4D4）。
        assertEquals("#FFEBE4D4", light.obj("style").obj("palette").str("paper"))
        val (_, dark) = export(map, layout, isDark = true)
        assertEquals("#FF1A1917", dark.obj("style").obj("palette").str("paper"))

        val families = dark.obj("style").obj("pinFamilyByType")
        assertEquals("home", families.str("courtyard"))
        assertEquals("cafe", families.str("teahouse"))
        assertEquals("life", families.str("sect"))
        assertEquals("other", families.str("other"))
        assertEquals("#FF07C160", dark.obj("style").obj("semantic").obj("pinFamily").str("home"))
        assertTrue(dark.obj("style").arr("drawOrder").size >= 10)
    }

    @Test
    fun `output keeps one road, place or person per line`() {
        val map = sampleMap()
        val layout = WxMapEngineReal().layout(map)
        val (text, _) = export(map, layout)

        // 一段路 / 一个人一行（紧凑对象，冒号后无空格）：坐标数字不被 pretty print 拆成一行一个。
        assertTrue(Regex("(?m)^ +\\{\"a\":\\[\\d+,\\d+\\],\"b\":\\[\\d+,\\d+\\],\"major\":(true|false),\"alpha\":").containsMatchIn(text))
        assertTrue(Regex("(?m)^ +\\{\"key\":\"[^\"]+\",\"name\":\"林夏\",\"kind\":\"contact\"").containsMatchIn(text))
        // 顶层各节独占一行。
        for (key in listOf("\"map\": \\{", "\"layout\": \\{", "\"people\": \\[", "\"style\": \\{")) {
            assertTrue("no section line for $key", Regex("(?m)^  $key").containsMatchIn(text))
        }
    }

    @Test
    fun `layout-less export still parses and flags nobody on the map`() {
        val map = sampleMap()
        val data = sampleData(map)
        val text = wxMapExportJson(data, map, null, emptyList(), "", "我", isDark = false)
        val root = Json.parseToJsonElement(text).jsonObject
        assertTrue(root["layout"] is JsonObject)
        assertTrue(root.obj("me")["xy"] is JsonNull)
        assertTrue(root.arr("people").isEmpty())
        assertEquals(6, root.arr("unlocatedPeople").size)
    }

    @Test
    fun `hand-built layout geometry round-trips with rounded coordinates`() {
        val map = WxMapData(id = "m2", places = listOf(WxPlace(name = "渡口", type = "station", x = 0.123456f, y = 0.654321f)))
        val layout = WxMapLayout(
            places = listOf(WxPlacedPin("渡口", 0.123456f, 0.654321f, "沿江路")),
            city = null,
            river = null,
            districts = emptyList(),
            fogAnchors = listOf(WxFogAnchor("南疆", 1f, 0.5f)),
            corrected = false,
            wholeFallback = true,
        )
        val (_, root) = export(map, layout)

        val pin = root.obj("layout").arr("places").first().jsonObject["xy"]!!.jsonArray
        assertEquals(0.1235, pin[0]!!.jsonPrimitive.double, 1e-9)
        assertEquals(0.6543, pin[1]!!.jsonPrimitive.double, 1e-9)
        assertTrue(root.obj("layout").str("wholeFallback").toBoolean())
        assertTrue(root.obj("layout")["river"] is JsonNull)
        assertEquals(1.0, root.obj("layout").arr("fogAnchors").first().jsonObject["xy"]!!.jsonArray[0]!!.jsonPrimitive.double, 1e-9)
    }

}
