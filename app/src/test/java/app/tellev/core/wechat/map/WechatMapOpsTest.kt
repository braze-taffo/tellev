package app.tellev.core.wechat.map

import app.tellev.core.wechat.NearbyChatStore
import app.tellev.core.wechat.WX_CHAT_SINGLE
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WxChat
import app.tellev.core.wechat.WxContact
import app.tellev.core.wechat.WxContactPlaces
import app.tellev.core.wechat.WxDistrict
import app.tellev.core.wechat.WxMapData
import app.tellev.core.wechat.WxNearbyChatMeta
import app.tellev.core.wechat.WxNearbyPerson
import app.tellev.core.wechat.WxPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 地图全量 / 增量合并（V2 docs/WECHAT_NEARBY_V2_DESIGN.md §4.3 / §4.4 / §12.1）：
 * 全量 = ★ 名保留、未互动的人先生成成功后才删（函数只在成功后调用）、地点对不上置空；
 * 增量 = add 满 16 不加、update 名字对不上丢弃、○ 补齐转已规划、remove 被引用时拦、
 * 重叠推开 / 越界夹回、newName 级联改名。
 */
class WechatMapOpsTest {

    // ------------------------------------------------------------------
    // 全量替换（§4.3）
    // ------------------------------------------------------------------

    /** 旧图：用户改过名的「小窝」「老书店」+ 普通地点「公司」；新图：重出「小窝」+「新店」。 */
    private fun currentMap() = WxMapData(
        id = "s1",
        worldName = "滨江市",
        places = listOf(
            WxPlace(name = "小窝", type = "home", x = 0.2f, y = 0.3f, renamedByUser = true),
            WxPlace(name = "公司", type = "work", x = 0.7f, y = 0.3f),
            WxPlace(name = "老书店", type = "shop", x = 0.4f, y = 0.8f, renamedByUser = true),
        ),
        contactDefaults = mapOf("c1" to WxContactPlaces(home = "公司", hangouts = listOf("公司", "小窝"))),
        myPlace = "小窝",
    )

    private fun parsedMap() = WxMapData(
        id = "s1",
        worldName = "滨江新区",
        places = listOf(
            WxPlace(name = "小窝", type = "home", x = 0.25f, y = 0.35f),
            WxPlace(name = "新店", type = "cafe", x = 0.6f, y = 0.6f),
        ),
        contactDefaults = mapOf("c1" to WxContactPlaces(home = "公司", work = "新店", hangouts = listOf("公司"))),
        myPlace = "小窝",
    )

    private fun dataWithPeople(map: WxMapData) = WechatData(
        map = map,
        contacts = listOf(WxContact(id = "c1", nickname = "林夏")),
        nearbyPeople = listOf(
            // 世界书角色：保留；地点新图没有 → 置空。
            WxNearbyPerson(id = "n1", name = "苏清", source = "worldbook", placeName = "公司", interacted = false),
            // 未互动生成的：全量替换删掉（连打招呼记录）。
            WxNearbyPerson(id = "n2", name = "陈默", source = "generated", placeName = "新店"),
            // 互动过的：保留；地点对得上 → 保留名字。
            WxNearbyPerson(id = "n3", name = "阿远", source = "generated", placeName = "小窝", interacted = true),
            // 用户创建的：保留。
            WxNearbyPerson(id = "n4", name = "老周", source = "user", placeName = "公司"),
        ),
        chats = listOf(
            WxChat(
                id = "n2", type = WX_CHAT_SINGLE, contactId = "n2",
                nearbyPersonId = "n2", nearbyMeta = WxNearbyChatMeta(),
            ),
            WxChat(
                id = "n3", type = WX_CHAT_SINGLE, contactId = "n3",
                nearbyPersonId = "n3", nearbyMeta = WxNearbyChatMeta(),
            ),
        ),
    )

    @Test fun `full replace keeps star names marks them and appends missing renamed places`() {
        val merged = WechatMapOps.applyFullMapReplace(currentMap(), parsedMap(), WechatData())
        val map = merged.map!!
        assertEquals("s1", map.id)
        // 新图 + 追加旧地点（保名，只有 renamedByUser 的）；普通地点「公司」随整图替换消失。
        assertEquals(listOf("小窝", "新店", "老书店"), map.places.map { it.name })
        // 新图同名的 ★ 地点标回 renamedByUser。
        assertTrue(map.places.first { it.name == "小窝" }.renamedByUser)
        assertFalse(map.places.first { it.name == "新店" }.renamedByUser)
        assertTrue(map.places.first { it.name == "老书店" }.renamedByUser)
        assertEquals("滨江新区", map.worldName)
        assertEquals("小窝", map.myPlace)
    }

    @Test fun `full replace prunes uninteracted people with their greeting chats and blanks unmatched places`() {
        val merged = WechatMapOps.applyFullMapReplace(currentMap(), parsedMap(), dataWithPeople(parsedMap()))
        // n2（未互动生成）删掉；n1 / n3 / n4 保留。
        assertEquals(listOf("n1", "n3", "n4"), merged.nearbyPeople.map { it.id })
        // 删的人的打招呼记录一并删；保留的人的记录还在。
        assertEquals(listOf("n3"), NearbyChatStore.views(merged).map { it.personId })
        // 保留的人的地点按名字对：对不上置空，对得上保留。
        assertEquals("", merged.nearbyPeople.first { it.id == "n1" }.placeName)
        assertEquals("小窝", merged.nearbyPeople.first { it.id == "n3" }.placeName)
        assertEquals("", merged.nearbyPeople.first { it.id == "n4" }.placeName)
    }

    @Test fun `full replace blanks contactDefaults referencing names the new map lacks`() {
        val merged = WechatMapOps.applyFullMapReplace(currentMap(), parsedMap(), dataWithPeople(parsedMap()))
        val defaults = merged.map!!.contactDefaults.getValue("c1")
        // 新图没有「公司」→ home / hangouts 里的它置空；「新店」保留。
        assertNull(defaults.home)
        assertEquals(emptyList<String>(), defaults.hangouts)
        assertEquals("新店", defaults.work)
    }

    // ------------------------------------------------------------------
    // 增量合并（§4.4 规则 1–7）
    // ------------------------------------------------------------------

    private fun incMap() = WxMapData(
        id = "s1",
        places = listOf(
            WxPlace(name = "小窝", type = "home", x = 0.2f, y = 0.3f, road = "人民路", renamedByUser = true),
            WxPlace(name = "咖啡店", type = "cafe", x = 0.5f, y = 0.5f),
            // ○ 待规划：只有名字。
            WxPlace(name = "新地名", type = "other", x = -1f, y = -1f, planned = false),
        ),
        districts = listOf(WxDistrict(name = "江畔区", places = listOf("小窝", "咖啡店"))),
        contactDefaults = mapOf("c1" to WxContactPlaces(home = "小窝")),
        myPlace = "小窝",
    )

    private fun incData(map: WxMapData = incMap()) = WechatData(
        map = map,
        contacts = listOf(WxContact(id = "c1", nickname = "林夏", placeName = "咖啡店")),
        nearbyPeople = listOf(WxNearbyPerson(id = "n1", name = "苏清", placeName = "小窝")),
        localFeed = app.tellev.core.wechat.WxLocalFeed(
            posts = listOf(app.tellev.core.wechat.WxFeedPost(id = "f1", text = "hi", placeName = "咖啡店")),
        ),
    )

    @Test fun `add with an existing name is treated as update`() {
        val result = WxMapGenerator.WxMapIncResult(
            add = listOf(WxPlace(name = "咖啡店", type = "cafe", x = 0.5f, y = 0.5f, description = "重新装修过")),
        )
        val merged = WechatMapOps.applyIncrementalChanges(incMap(), incData(), result)!!
        val map = merged.data!!.map!!
        // 不重复建点，按 update 改字段。
        assertEquals(3, map.places.size)
        assertEquals("重新装修过", map.places.first { it.name == "咖啡店" }.description)
    }

    @Test fun `add is refused when local places are full but far places still land`() {
        val full = WxMapData(
            places = (1..16).map { i -> WxPlace(name = "地点$i", x = (i % 4) * 0.2f + 0.05f, y = (i / 4) * 0.2f + 0.05f) },
        )
        val result = WxMapGenerator.WxMapIncResult(
            add = listOf(
                WxPlace(name = "第17个", type = "other", x = 0.9f, y = 0.9f),
                WxPlace(name = "远方酒店", type = "other", region = "樱岛", x = -1f, y = -1f),
            ),
        )
        val merged = WechatMapOps.applyIncrementalChanges(full, WechatData(map = full), result)!!
        val names = merged.data!!.map!!.places.map { it.name }
        assertFalse(names.contains("第17个"))
        assertTrue(names.contains("远方酒店"))
    }

    @Test fun `update with an unknown name is dropped and known names only change given fields`() {
        val result = WxMapGenerator.WxMapIncResult(
            update = listOf(
                WxMapGenerator.WxMapIncUpdate(name = "不存在的店", description = "幻觉"),
                WxMapGenerator.WxMapIncUpdate(name = "咖啡店", description = "换了招牌"),
            ),
        )
        val merged = WechatMapOps.applyIncrementalChanges(incMap(), incData(), result)!!
        val cafe = merged.data!!.map!!.places.first { it.name == "咖啡店" }
        assertEquals("换了招牌", cafe.description)
        assertEquals(0.5f, cafe.x, 1e-6f)
        assertEquals("cafe", cafe.type)
    }

    @Test fun `unplanned place becomes planned after coordinates arrive`() {
        val result = WxMapGenerator.WxMapIncResult(
            update = listOf(
                WxMapGenerator.WxMapIncUpdate(name = "新地名", type = "cafe", x = 0.8f, y = 0.8f, road = "梧桐街", description = "街角咖啡"),
            ),
        )
        val merged = WechatMapOps.applyIncrementalChanges(incMap(), incData(), result)!!
        val place = merged.data!!.map!!.places.first { it.name == "新地名" }
        assertTrue(place.planned)
        assertEquals(0.8f, place.x, 1e-6f)
        assertEquals("梧桐街", place.road)
        // 待规划地点不占名额：补齐后照常计入，但不阻塞本次合并。
        assertEquals(3, merged.data.map!!.places.count { it.planned && it.region.isBlank() })
    }

    @Test fun `planning a local pending place ignores a region copied from the district column`() {
        // 2026-12-30 实报：模型把【现有地点】表的「片区」列抄进 update.region，旧实现先置
        // planned=true 再写 region，造出「已规划但不在任何雾团」的孤儿条目。
        val result = WxMapGenerator.WxMapIncResult(
            update = listOf(
                WxMapGenerator.WxMapIncUpdate(
                    name = "新地名", type = "shop", x = 0.8f, y = 0.8f,
                    region = "江畔区", description = "片区名被错填进 region",
                ),
            ),
        )
        val merged = WechatMapOps.applyIncrementalChanges(incMap(), incData(), result)!!
        val place = merged.data!!.map!!.places.first { it.name == "新地名" }
        assertTrue(place.planned)
        assertEquals("", place.region)
        assertEquals(0.8f, place.x, 1e-6f)
        assertTrue(merged.data!!.map!!.fogRegions.isEmpty())
    }

    @Test fun `local pending place without coordinates stays pending even when a region is given`() {
        val result = WxMapGenerator.WxMapIncResult(
            update = listOf(WxMapGenerator.WxMapIncUpdate(name = "新地名", region = "江畔区", description = "只给了描述")),
        )
        val merged = WechatMapOps.applyIncrementalChanges(incMap(), incData(), result)!!
        val place = merged.data!!.map!!.places.first { it.name == "新地名" }
        assertFalse(place.planned)
        // region 不写，仍留在待规划列表（列表 / 红点口径要求 region 为空）。
        assertEquals("", place.region)
    }

    @Test fun `planning a remote pending place marks it planned and registers its fog region`() {
        val map = incMap().copy(
            places = incMap().places + WxPlace(
                name = "青云观", type = "other", region = "青云宗", x = -1f, y = -1f, planned = false,
            ),
        )
        val result = WxMapGenerator.WxMapIncResult(
            update = listOf(WxMapGenerator.WxMapIncUpdate(name = "青云观", type = "temple", description = "山上的道观")),
        )
        val merged = WechatMapOps.applyIncrementalChanges(map, incData(map), result)!!
        val next = merged.data!!.map!!
        val place = next.places.first { it.name == "青云观" }
        assertTrue(place.planned)
        assertEquals("青云宗", place.region)
        // 区域不在 fogRegions → 补雾团，跳转 / 药丸才有锚点。
        assertEquals(listOf("青云宗"), next.fogRegions.map { it.name })
    }

    @Test fun `remove blocks on confirmation when people live there and clears refs after confirmation`() {
        val result = WxMapGenerator.WxMapIncResult(remove = listOf("咖啡店"))
        // 有人（联系人 placeName）指向 → 拦下来给确认层。
        val blocked = WechatMapOps.applyIncrementalChanges(incMap(), incData(), result, allowRemove = false)
        assertEquals(listOf("咖啡店"), blocked.blockedRemovals)
        assertNull(blocked.data)
        // 确认后：地点删掉，相关引用置空（联系人 / 附近的人 / 动态 / 保底作息 / 片区 / 我的位置）。
        val merged = WechatMapOps.applyIncrementalChanges(incMap(), incData(), result, allowRemove = true)!!
        val data = merged.data!!
        val map = data.map!!
        assertFalse(map.places.any { it.name == "咖啡店" })
        assertNull(data.contacts.single().placeName)
        assertEquals("小窝", data.nearbyPeople.single().placeName)
        assertEquals("", data.localFeed!!.posts.single().placeName)
        assertEquals(listOf("小窝"), map.districts.single().places)
        // 保底作息引用的是「小窝」，不受删「咖啡店」影响。
        assertEquals("小窝", map.contactDefaults.getValue("c1").home)
    }

    @Test fun `remove of an unreferenced place needs no confirmation`() {
        val result = WxMapGenerator.WxMapIncResult(remove = listOf("新地名"))
        val merged = WechatMapOps.applyIncrementalChanges(incMap(), incData(), result, allowRemove = false)!!
        assertNotNull(merged.data)
        assertEquals(0, merged.blockedRemovals.size)
        assertFalse(merged.data!!.map!!.places.any { it.name == "新地名" })
    }

    @Test fun `newName cascades only when the user actually said something`() {
        val update = WxMapGenerator.WxMapIncUpdate(name = "咖啡店", newName = "梧桐街咖啡店")
        // 反馈为空（规划/校验按钮）→ 忽略 newName。
        val ignored = WechatMapOps.applyIncrementalChanges(incMap(), incData(), WxMapGenerator.WxMapIncResult(update = listOf(update)), allowRename = false)!!
        assertEquals("咖啡店", ignored.data!!.map!!.places.first { it.type == "cafe" }.name)
        // 反馈非空（用户明确说了话）→ 接受并级联改名。
        val accepted = WechatMapOps.applyIncrementalChanges(incMap(), incData(), WxMapGenerator.WxMapIncResult(update = listOf(update)), allowRename = true)!!
        val map = accepted.data!!.map!!
        assertEquals("梧桐街咖啡店", map.places.first { it.type == "cafe" }.name)
        assertTrue(map.places.first { it.name == "梧桐街咖啡店" }.renamedByUser)
        assertEquals("梧桐街咖啡店", accepted.data.contacts.single().placeName)
    }

    @Test fun `changed coords are clamped and pushed away from existing places`() {
        val result = WxMapGenerator.WxMapIncResult(
            update = listOf(
                // 越界 → 夹回边距。
                WxMapGenerator.WxMapIncUpdate(name = "小窝", x = 1.5f, y = 0.9f),
                // 与咖啡店重叠 → 沿连线推开。
                WxMapGenerator.WxMapIncUpdate(name = "新地名", x = 0.51f, y = 0.5f),
            ),
        )
        val merged = WechatMapOps.applyIncrementalChanges(incMap(), incData(), result)!!
        val map = merged.data!!.map!!
        val home = map.places.first { it.name == "小窝" }
        assertTrue("clamped x=${home.x}", home.x <= 1f - WxMapRules.MARGIN + 1e-4f)
        assertTrue(home.y >= 0f)
        assertTrue(home.fixed)
        val cafe = map.places.first { it.name == "咖啡店" }
        val planned = map.places.first { it.name == "新地名" }
        val d = WxMapLayoutMath.dist(cafe.x, cafe.y, planned.x, planned.y)
        assertTrue("pushed apart, d=$d", d >= WxMapRules.OVERLAP - 1e-3f)
        // 没被点名的地点坐标不动。
        assertEquals(0.5f, cafe.x, 1e-6f)
    }

    @Test fun `districts are upserted by name and filtered to existing places`() {
        val result = WxMapGenerator.WxMapIncResult(
            districts = listOf(
                WxDistrict(name = "江畔区", places = listOf("小窝", "咖啡店", "幻觉地点")),
                WxDistrict(name = "新区", side = "北侧", places = listOf("咖啡店")),
            ),
        )
        val merged = WechatMapOps.applyIncrementalChanges(incMap(), incData(), result)!!
        val districts = merged.data!!.map!!.districts
        assertEquals(2, districts.size)
        assertEquals(listOf("小窝", "咖啡店"), districts.first { it.name == "江畔区" }.places)
        assertEquals("北侧", districts.first { it.name == "新区" }.side)
    }

    @Test fun `note is passed through untouched`() {
        val result = WxMapGenerator.WxMapIncResult(update = listOf(WxMapGenerator.WxMapIncUpdate(name = "咖啡店", description = "改了")), note = "只改了描述")
        val merged = WechatMapOps.applyIncrementalChanges(incMap(), incData(), result)!!
        assertEquals("只改了描述", merged.note)
    }

    // ------------------------------------------------------------------
    // 删地点 / 级联改名（回归）
    // ------------------------------------------------------------------

    @Test fun `removePlaceCascade deletes and clears references`() {
        val out = WechatMapOps.removePlaceCascade(incData(), "咖啡店")!!
        assertNull(out.contacts.single().placeName)
        assertFalse(out.map!!.places.any { it.name == "咖啡店" })
        assertNull(WechatMapOps.removePlaceCascade(incData(), "不存在"))
    }

    @Test fun `rename cascade still works after the merge functions landed`() {
        val out = WechatMapOps.renamePlaceCascade(incData(), "咖啡店", "梧桐街咖啡店")!!
        assertEquals("梧桐街咖啡店", out.contacts.single().placeName)
        assertTrue(out.map!!.places.first { it.name == "梧桐街咖啡店" }.renamedByUser)
    }

    // ------------------------------------------------------------------
    // 「家」是属性（myHomes），跟着地点改名 / 删除 / 全量替换走
    // ------------------------------------------------------------------

    private fun homesData() = WechatData(
        map = WxMapData(
            id = "m",
            places = listOf(
                WxPlace(name = "小窝", type = "house", x = 0.2f, y = 0.2f),
                WxPlace(name = "老家", type = "house", x = 0.8f, y = 0.8f),
            ),
            myHomes = listOf("小窝", "老家"),
        ),
    )

    @Test fun `my homes follow rename delete and full replace`() {
        val data = homesData()
        // 住客属性：算「有人住」，删地点要先确认。
        assertTrue(WechatMapOps.hasInhabitants(data, "老家"))
        // 改名级联。
        val renamed = WechatMapOps.renamePlaceCascade(data, "小窝", "新窝")!!
        assertEquals(listOf("新窝", "老家"), renamed.map!!.myHomes)
        // 删除级联。
        val removed = WechatMapOps.removePlaceCascade(data, "老家")!!
        assertEquals(listOf("小窝"), removed.map!!.myHomes)
        // 全量替换：新图没有的家剔除。
        val parsed = data.map!!.copy(
            places = listOf(WxPlace(name = "小窝", type = "house", x = 0.25f, y = 0.25f)),
            myHomes = listOf("小窝", "老家"),
        )
        val full = WechatMapOps.applyFullMapReplace(data.map!!, parsed, data)
        assertEquals(listOf("小窝"), full.map!!.myHomes)
    }

    // ----------------------------------------------------------------------
    // V4：陌生人三档作息的引用同步（改名 / 删除 / 全量替换 / 住客确认）
    // ----------------------------------------------------------------------

    private fun routineData() = WechatData(
        map = WxMapData(
            id = "m",
            places = listOf(
                WxPlace(name = "小窝", type = "house", x = 0.2f, y = 0.2f),
                WxPlace(name = "老宅", type = "courtyard", x = 0.8f, y = 0.8f),
            ),
        ),
        nearbyPeople = listOf(
            app.tellev.core.wechat.WxNearbyPerson(
                id = "n1",
                name = "林夏",
                placeName = "老宅",
                interacted = true,
                routine = app.tellev.core.wechat.WxNearbyRoutine(
                    home = "小窝", work = "老宅", hangouts = listOf("小窝", "老宅"),
                ),
            ),
        ),
    )

    @Test fun `stranger routine refs follow rename delete and full replace`() {
        val data = routineData()
        // 作息引用：算「有人住」，删地点要先确认。
        assertTrue(WechatMapOps.hasInhabitants(data, "小窝"))
        assertTrue(WechatMapOps.hasInhabitants(data, "老宅"))
        // 改名级联：三档槽位一起换名。
        val renamed = WechatMapOps.renamePlaceCascade(data, "小窝", "新窝")!!
        val renamedRoutine = renamed.nearbyPeople.single().routine!!
        assertEquals("新窝", renamedRoutine.home)
        assertEquals("老宅", renamedRoutine.work)
        assertEquals(listOf("新窝", "老宅"), renamedRoutine.hangouts)
        assertEquals("老宅", renamed.nearbyPeople.single().placeName)
        // 删除级联：被删地点的槽位置空，其余保留。
        val removed = WechatMapOps.removePlaceCascade(data, "老宅")!!
        val removedRoutine = removed.nearbyPeople.single().routine!!
        assertEquals("小窝", removedRoutine.home)
        assertEquals("", removedRoutine.work)
        assertEquals(listOf("小窝"), removedRoutine.hangouts)
        assertEquals("", removed.nearbyPeople.single().placeName)
        // 全量替换：新图没有的名字逐槽置空。
        val parsed = data.map!!.copy(places = listOf(WxPlace(name = "小窝", type = "house", x = 0.25f, y = 0.25f)))
        val full = WechatMapOps.applyFullMapReplace(data.map!!, parsed, data)
        val fullRoutine = full.nearbyPeople.single().routine!!
        assertEquals("小窝", fullRoutine.home)
        assertEquals("", fullRoutine.work)
        assertEquals(listOf("小窝"), fullRoutine.hangouts)
    }

    @Test fun `stranger routine untouched when refs unaffected`() {
        val data = routineData()
        // 改名无关地点：routine 的其它槽位原样保留。
        val renamed = WechatMapOps.renamePlaceCascade(data, "老宅", "祖宅")!!
        val person = renamed.nearbyPeople.single()
        assertEquals("祖宅", person.placeName)
        assertEquals("小窝", person.routine!!.home)
        assertEquals("祖宅", person.routine!!.work)
    }

    // ------------------------------------------------------------------
    // 七期增量协议（V7 §2.3）
    // ------------------------------------------------------------------

    @Test fun `incremental add and update carry size and district direction is preserved`() {
        val base = incMap().copy(
            districts = listOf(WxDistrict(name = "江畔区", places = listOf("小窝", "咖啡店"), direction = "SE")),
        )
        val result = WxMapGenerator.WxMapIncResult(
            add = listOf(WxPlace(name = "新小铺", type = "shop", size = "S", x = 0.7f, y = 0.7f)),
            update = listOf(WxMapGenerator.WxMapIncUpdate(name = "咖啡店", size = "L")),
            // 增量片区回复没给 direction → 沿用既有片区的方位，不擦掉。
            districts = listOf(WxDistrict(name = "江畔区", places = listOf("小窝"))),
        )
        val merged = WechatMapOps.applyIncrementalChanges(base, incData(base), result)!!
        val map = merged.data!!.map!!
        assertEquals("S", map.places.first { it.name == "新小铺" }.size)
        assertEquals("L", map.places.first { it.name == "咖啡店" }.size)
        assertEquals("SE", map.districts.single().direction)
    }
}
