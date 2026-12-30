package app.tellev.core.wechat.map

import app.tellev.core.wechat.WX_MAP_SCHEMA_CURRENT
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WxContactPlaces
import app.tellev.core.wechat.WxDistrict
import app.tellev.core.wechat.WxFogRegion
import app.tellev.core.wechat.WxLocalEvent
import app.tellev.core.wechat.WxLocalFeed
import app.tellev.core.wechat.WxActivity
import app.tellev.core.wechat.WxFeedPost
import app.tellev.core.wechat.WxMapData
import app.tellev.core.wechat.WxMapIssue
import app.tellev.core.wechat.WxMapValidation
import app.tellev.core.wechat.WxNearbyPerson
import app.tellev.core.wechat.WxPlace
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「名称即 ID」迁移器（V2 docs/WECHAT_NEARBY_V2_DESIGN.md §3.2 / §12.1）：旧档 id → 地点名、
 * manualName 并入 name 并标 renamedByUser、待规划标记、幂等；以及级联改名（§3.3）。
 */
class WechatMapMigratorTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** 一份 v1 旧档：地点带 id、用户改过名的地点带 manualName、各处引用按 id 存。 */
    private fun legacyData(): WechatData {
        val raw = """
        {
          "map": {
            "id": "s1",
            "worldName": "滨江市",
            "places": [
              {"id":"p1","name":"家","type":"home","x":0.2,"y":0.3},
              {"id":"p2","name":"猫咖啡","type":"cafe","x":0.5,"y":0.5},
              {"id":"p3","name":"远方酒店","type":"other","region":"樱岛","x":-1,"y":-1}
            ],
            "districts": [{"name":"江畔区","side":"南侧","placeIds":["p1","p2"]}],
            "fogRegions": [{"name":"樱岛","description":"海上的岛"}],
            "contactDefaults": {"c1":{"home":"p1","work":"p2","hangouts":["p2"]}},
            "myPlaceId": "p1",
            "lastValidation": {"errors":[{"placeId":"p2","code":"overlap","message":"x"}],"severe":false}
          },
          "contacts": [{"id":"c1","nickname":"林夏","placeId":"p2"}],
          "nearbyPeople": [{"id":"n1","name":"苏清","source":"generated","placeId":"p1"}],
          "localFeed": {"posts":[{"id":"f1","authorId":"n1","text":"hi","placeId":"p2"}]},
          "activities": [{"id":"a1","title":"夜跑","placeId":"p2"}],
          "localEvents": [{"text":"夜市","placeId":"p2","segment":"seg"}]
        }
        """.trimIndent()
        return json.decodeFromString(WechatData.serializer(), raw)
    }

    @Test fun `legacy ids are rewritten to place names everywhere`() {
        val out = WechatMapMigrator.migrate(legacyData())
        val map = out.map!!
        assertEquals(listOf("家", "猫咖啡", "远方酒店"), map.places.map { it.name })
        // 引用全部换成名字。
        assertEquals("猫咖啡", out.contacts.single().placeName)
        assertEquals("家", out.nearbyPeople.single().placeName)
        assertEquals("猫咖啡", out.localFeed!!.posts.single().placeName)
        assertEquals("猫咖啡", out.activities.single().placeName)
        assertEquals("猫咖啡", out.localEvents.single().placeName)
        assertEquals(listOf("家", "猫咖啡"), map.districts.single().places)
        assertEquals("家", map.myPlace)
        assertEquals("家", map.contactDefaults.getValue("c1").home)
        assertEquals("猫咖啡", map.contactDefaults.getValue("c1").work)
        // 迁移后 schema 标记到位、旧字段清空、校验结果清掉。
        assertEquals(WX_MAP_SCHEMA_CURRENT, map.mapSchema)
        // 类型体系 v3：旧 home → house（建筑形态），road / 未知 → other。
        assertEquals("house", map.places[0].type)
        assertNull(map.places.first().let { it.manualName })
        assertNull(map.lastValidation)
    }

    @Test fun `manualName merges into name and marks renamedByUser`() {
        val data = legacyData().let {
            it.copy(map = it.map!!.copy(places = it.map!!.places.map { p ->
                if (p.id == "p1") p.copy(manualName = "小窝") else p
            }))
        }
        val out = WechatMapMigrator.migrate(data)
        val home = out.map!!.places.first()
        assertEquals("小窝", home.name)
        assertTrue(home.renamedByUser)
        // 引用换的是改名后的名字。
        assertEquals("小窝", out.nearbyPeople.single().placeName)
        assertEquals("小窝", out.map!!.myPlace)
        assertEquals("小窝", out.map!!.contactDefaults.getValue("c1").home)
    }

    @Test fun `places without coordinates are marked unplanned`() {
        val out = WechatMapMigrator.migrate(legacyData())
        // 有坐标的本地地点已规划；缺坐标的本地地点待规划；远方地点视作已规划。
        assertTrue(out.map!!.places[0].planned)
        assertTrue(out.map!!.places[2].planned)
        val unplanned = out.map!!.places.first { it.name == "猫咖啡" }.copy(x = -1f, y = -1f)
        val data = legacyData().copy(map = legacyData().map!!.copy(places = legacyData().map!!.places + unplanned))
        val out2 = WechatMapMigrator.migrate(data)
        assertFalse(out2.map!!.places.last { it.name == "猫咖啡" }.planned)
    }

    @Test fun `read repair heals district-as-region orphans and promotes remote pending`() {
        val map = WxMapData(
            id = "s1",
            mapSchema = WX_MAP_SCHEMA_CURRENT,
            places = listOf(
                // 旧合并造的孤儿：planned=true + region 填了片区名 + 坐标有效 → 还原本地地点。
                WxPlace(name = "诚信文印旧书店", type = "shop", x = 0.25f, y = 0.68f, region = "栖霞山西麓后山", planned = true),
                // 同样错填但没有坐标 → 退回待规划（本地）。
                WxPlace(name = "无名小铺", type = "other", x = -1f, y = -1f, region = "栖霞山西麓后山", planned = true),
                // 远方待规划（`地点@区域` 旧档）→ 置已规划并补雾团。
                WxPlace(name = "青云观", type = "other", region = "青云宗", x = -1f, y = -1f, planned = false),
            ),
            districts = listOf(WxDistrict(name = "栖霞山西麓后山")),
        )
        val out = WechatMapMigrator.migrate(WechatData(map = map))
        val places = out.map!!.places
        val healed = places.first { it.name == "诚信文印旧书店" }
        assertEquals("", healed.region)
        assertTrue(healed.planned)
        assertEquals(0.25f, healed.x, 1e-6f)
        val pending = places.first { it.name == "无名小铺" }
        assertEquals("", pending.region)
        assertFalse(pending.planned)
        val remote = places.first { it.name == "青云观" }
        assertEquals("青云宗", remote.region)
        assertTrue(remote.planned)
        assertEquals(listOf("青云宗"), out.map!!.fogRegions.map { it.name })
        // 幂等：修过一次后原样。
        assertEquals(out, WechatMapMigrator.migrate(out))
    }

    @Test fun `migration is idempotent`() {
        val once = WechatMapMigrator.migrate(legacyData())
        val twice = WechatMapMigrator.migrate(once)
        assertEquals(once, twice)
    }

    @Test fun `data without a map is untouched`() {
        val raw = WechatData(contacts = listOf(app.tellev.core.wechat.WxContact(id = "c1", nickname = "x")))
        assertEquals(raw, WechatMapMigrator.migrate(raw))
    }

    // ----------------------------------------------------------------------
    // 级联改名（V2 §3.3）
    // ----------------------------------------------------------------------

    private fun migrated(): WechatData = WechatMapMigrator.migrate(legacyData())

    @Test fun `renaming cascades to every reference in the same write`() {
        val out = WechatMapOps.renamePlaceCascade(migrated(), "猫咖啡", "梧桐街咖啡店")!!
        val map = out.map!!
        assertEquals("梧桐街咖啡店", map.places.first { it.name == "梧桐街咖啡店" }.name)
        assertTrue(map.places.first { it.name == "梧桐街咖啡店" }.renamedByUser)
        assertEquals("梧桐街咖啡店", out.contacts.single().placeName)
        assertEquals("梧桐街咖啡店", out.localFeed!!.posts.single().placeName)
        assertEquals("梧桐街咖啡店", out.activities.single().placeName)
        assertEquals("梧桐街咖啡店", out.localEvents.single().placeName)
        assertEquals(listOf("家", "梧桐街咖啡店"), map.districts.single().places)
        assertEquals("梧桐街咖啡店", map.contactDefaults.getValue("c1").work)
        assertEquals(listOf("梧桐街咖啡店"), map.contactDefaults.getValue("c1").hangouts)
        // 「家」没动。
        assertEquals("家", map.myPlace)
    }

    @Test fun `renaming an unknown or same name is a no-op`() {
        assertNull(WechatMapOps.renamePlaceCascade(migrated(), "不存在的店", "新名字"))
        // 同名不改：无操作返回 null。
        assertNull(WechatMapOps.renamePlaceCascade(migrated(), "家", "家"))
        assertNull(WechatMapOps.renamePlaceCascade(migrated().copy(map = null), "家", "新家"))
    }
}
