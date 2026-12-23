package app.tellev.core.wechat

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 地图 / 附近的人数据模型的存档兼容（契约 §18.3）：旧档缺字段自动补默认、新档 round-trip
 * 不丢字段。WechatStore 用 `ignoreUnknownKeys`，这里直接走 Json 等价配置验证。
 */
class WechatMapModelsTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }

    @Test fun `new wechat fields round-trip through json`() {
        val data = WechatData(
            map = WxMapData(
                id = "map-1",
                worldName = "滨江市",
                places = listOf(WxPlace(id = "p1", name = "猫咖啡", type = "cafe", x = 0.3f, y = 0.5f, road = "滨江路")),
                districts = listOf(WxDistrict(name = "江畔区", placeIds = listOf("p1"))),
                fogRegions = listOf(WxFogRegion(name = "青云宗", description = "千里之外的仙门")),
                contactDefaults = mapOf("c1" to WxContactPlaces(home = "p1")),
                myPlaceId = "p1",
            ),
            nearbyPeople = listOf(
                WxNearbyPerson(
                    id = "n1", name = "林夏", source = "generated", placeId = "p1",
                    mood = WxMoodState(mood = "愉悦", reason = "刚喝了新到的豆子"),
                    worldBookRef = null, interacted = true, persisted = true,
                ),
                WxNearbyPerson(
                    id = "n2", name = "苏清", source = "worldbook",
                    worldBookRef = WxWorldBookRef(bookId = "b1", entryId = "e1"), region = "青云宗",
                ),
            ),
            greetingChats = listOf(WxGreetingChat(personId = "n1")),
            nearbyUnread = 2,
            nearbyRefreshedSegment = "20261222#afternoon",
            localEvents = listOf(WxLocalEvent(text = "今晚广场有夜市", placeId = "p1", segment = "20261222#evening")),
            localFeed = WxLocalFeed(posts = listOf(WxFeedPost(id = "f1", authorId = "n1", text = "今天天气不错"))),
            activities = listOf(WxActivity(id = "a1", title = "周末桌游", maxPeople = 6, participantIds = listOf("n1"))),
            worldBookScans = mapOf("b1" to WxWorldBookScan(bookId = "b1", entryCount = 12)),
        )
        val restored = json.decodeFromString(WechatData.serializer(), json.encodeToString(WechatData.serializer(), data))
        assertEquals(data, restored)
        assertEquals("猫咖啡", restored.map!!.places.first().displayName)
        assertEquals("青云宗", restored.nearbyPeople[1].region)
        assertEquals(6, restored.activities.first().maxPeople)
    }

    @Test fun `old document without map fields decodes with defaults`() {
        // 模拟旧存档：没有 map / nearbyPeople 等任何新字段。
        val legacy = """{"userInfo":{"nickname":"我"},"contacts":[],"chats":[] }"""
        val restored = json.decodeFromString(WechatData.serializer(), legacy)
        assertNull(restored.map)
        assertTrue(restored.nearbyPeople.isEmpty())
        assertTrue(restored.greetingChats.isEmpty())
        assertEquals(0, restored.nearbyUnread)
        assertEquals("", restored.nearbyRefreshedSegment)
        assertTrue(restored.localEvents.isEmpty())
        assertNull(restored.localFeed)
        assertTrue(restored.activities.isEmpty())
        assertTrue(restored.worldBookScans.isEmpty())
        assertNull(restored.contacts.firstOrNull()?.placeId)
    }

    @Test fun `contact and moment location fields default empty`() {
        val contact = WxContact(id = "c1", nickname = "林夏")
        assertNull(contact.placeId)
        assertEquals("", contact.placeRegion)
        assertEquals("", contact.placeSource)
        assertEquals(0L, contact.placeSetAtMillis)
        assertNull(contact.worldBookRef)
        assertNull(contact.nearbySource)
        val post = WxMomentPost(id = "m1", no = 1, contactId = "")
        assertNull(post.location)
    }

    @Test fun `map engine lays out local places and fog anchors deterministically`() {
        val map = WxMapData(
            id = "seed",
            places = listOf(
                WxPlace(id = "p1", name = "家", x = 0.2f, y = 0.3f),
                WxPlace(id = "p2", name = "远方酒店", region = "樱岛", x = 0.5f, y = 0.5f),
                WxPlace(id = "p3", name = "缺坐标的店"),
            ),
            fogRegions = listOf(WxFogRegion(name = "樱岛")),
        )
        val engine = mapEngineForTest()
        val layout1 = engine.layout(map)
        val layout2 = engine.layout(map)
        // Real 引擎：远方地点不进主图；缺坐标地点由引擎补位；同图两次一致。
        assertEquals(layout1, layout2)
        assertEquals(listOf("p1", "p3"), layout1.places.map { it.placeId })
        val filled = layout1.places.first { it.placeId == "p3" }
        assertTrue(filled.x >= 0f && filled.y >= 0f)
        assertEquals(1, layout1.fogAnchors.size)
        assertEquals("樱岛", layout1.fogAnchors.first().region)
        // 校验只挑错：缺坐标的地点被报出来；只有 1 个本地地点且它缺坐标时非法比例 = 1 → 整图兜底。
        val validation = engine.validate(map)
        assertTrue(validation.errors.any { it.code == "missingCoord" && it.placeId == "p3" })
        assertTrue(validation.severe)
    }
}

/** 测试用的引擎工厂（与 UI 侧解耦：M1 已落 [WxMapEngineReal]）。 */
internal fun mapEngineForTest() = app.tellev.core.wechat.map.WxMapEngineReal()
