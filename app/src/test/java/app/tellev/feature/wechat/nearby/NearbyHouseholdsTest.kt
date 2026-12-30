package app.tellev.feature.wechat.nearby

import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WechatNearbyGenerator
import app.tellev.core.wechat.WxContact
import app.tellev.core.wechat.WxMapData
import app.tellev.core.wechat.WxNearbyPerson
import app.tellev.core.wechat.WxNearbyProfile
import app.tellev.core.wechat.WxNearbyRoutine
import app.tellev.core.wechat.WxPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 【各处住着谁】的住户聚合与独栋封顶（V6 docs/WECHAT_NEARBY_V6_DESIGN.md §1.3 / §1.5）。
 */
class NearbyHouseholdsTest {

    private fun map() = WxMapData(
        id = "m",
        places = listOf(
            WxPlace(name = "翠微府邸", type = "house"),
            WxPlace(name = "星河雅苑", type = "apartment"),
            WxPlace(name = "云水洞府", type = "cave"),
        ),
        myHomes = listOf("星河雅苑"),
        contactDefaults = mapOf("c1" to app.tellev.core.wechat.WxContactPlaces(home = "翠微府邸")),
    )

    private fun person(id: String, home: String?, identity: String = "") = WxNearbyPerson(
        id = id,
        name = "人$id",
        gender = "女",
        profile = WxNearbyProfile(identity = identity),
        routine = home?.let { WxNearbyRoutine(home = it) },
    )

    @Test fun `households group by home with me and contacts`() {
        val data = WechatData(
            map = map(),
            contacts = listOf(WxContact(id = "c1", nickname = "阿澄", relation = "女朋友")),
            nearbyPeople = listOf(
                person("p1", home = "翠微府邸", identity = "自由投资者"),
                person("p2", home = "翠微府邸", identity = "自由投资者"), // 同名成员去重。
                person("p3", home = "星河雅苑"),
            ),
        )
        val (households, placeTypes) = householdsOf(data)
        // 成员顺序：附近的人 → 联系人 → 我。
        assertEquals(
            listOf("人p1（自由投资者）", "人p2（自由投资者）", "阿澄（女朋友）"),
            households["翠微府邸"],
        )
        assertEquals(listOf("人p3", "我（用户）"), households["星河雅苑"])
        assertEquals("house", placeTypes["翠微府邸"])
        // 没地图 = 空。
        assertTrue(householdsOf(WechatData()).first.isEmpty())
    }

    @Test fun `full detached houses cap at four residents`() {
        // 三个住户（含联系人 + 我）的独栋没满；四个满。
        val three = WechatData(
            map = map(),
            contacts = listOf(WxContact(id = "c1", nickname = "阿澄")),
            nearbyPeople = listOf(person("p1", home = "翠微府邸"), person("p2", home = "翠微府邸")),
        )
        assertEquals(emptySet<String>(), WechatNearbyGenerator.fullDetachedHouses(three, map().places.associate { it.name to it.type }))
        val four = three.copy(nearbyPeople = three.nearbyPeople + person("p3", home = "翠微府邸"))
        assertEquals(
            setOf("翠微府邸"),
            WechatNearbyGenerator.fullDetachedHouses(four, map().places.associate { it.name to it.type }),
        )
        // 公寓不算独栋：住户再多也不封。
        val apartment = four.copy(nearbyPeople = four.nearbyPeople.map { if (it.id == "p1") person("p1", home = "星河雅苑") else it })
        assertEquals(emptySet<String>(), WechatNearbyGenerator.fullDetachedHouses(apartment, map().places.associate { it.name to it.type }))
        // 洞府也算独栋。
        val cave = WechatData(
            map = map(),
            nearbyPeople = (1..4).map { person("c$it", home = "云水洞府") },
        )
        assertEquals(
            setOf("云水洞府"),
            WechatNearbyGenerator.fullDetachedHouses(cave, map().places.associate { it.name to it.type }),
        )
    }

    @Test fun `closed home nulls the routine of new people`() {
        val parsed = WechatNearbyGenerator.parsePeople(
            reply = """{"people":[
                {"name":"林夏","gender":"女","home":"翠微府邸","homeStatus":"在府里"},
                {"name":"白露","gender":"女","home":"星河雅苑","homeStatus":"在家"}
            ]}""",
            validPlaceNames = setOf("翠微府邸", "星河雅苑"),
            closedHomes = setOf("翠微府邸"),
        )
        assertEquals(2, parsed.people.size)
        assertEquals(null, parsed.people[0].routine) // 命中已住满的独栋 → 整档置空。
        assertEquals("星河雅苑", parsed.people[1].routine?.home)
    }

    @Test fun `closed home keeps the old routine on mood refresh`() {
        val parsed = WechatNearbyGenerator.parseMoodRefresh(
            reply = """{"people":[
                {"id":"p1","mood":"平静","home":"翠微府邸","homeStatus":"在府里"},
                {"id":"p2","mood":"愉悦","home":"星河雅苑","homeStatus":"在家"}
            ]}""",
            personIds = setOf("p1", "p2"),
            validPlaceNames = setOf("翠微府邸", "星河雅苑"),
            closedHomes = setOf("翠微府邸"),
        )
        assertEquals(null, parsed.updates["p1"]?.routine) // 置 null = applyMoodRefresh 保留旧作息。
        assertEquals("星河雅苑", parsed.updates["p2"]?.routine?.home)
        assertFalse(parsed.updates.isEmpty())
    }
}
