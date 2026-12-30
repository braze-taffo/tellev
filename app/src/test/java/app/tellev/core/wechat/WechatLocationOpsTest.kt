package app.tellev.core.wechat

import app.tellev.core.model.ChatMessage
import app.tellev.core.model.MessageRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 位置标签协议（M2）：正文 `<location>` 解析（多行 / 嵌套包裹 / 烂格式丢弃 / 生地名增量 /
 * 精确匹配 / 「我」/ @区域远方）与微信 `[定位]` 回复更新。
 */
class WechatLocationOpsTest {

    private val pHome = WxPlace(id = "p-home", name = "林雨的家", type = "home", x = 0.2f, y = 0.3f)
    private val pCafe = WxPlace(id = "p-cafe", name = "猫咖啡", type = "cafe", x = 0.5f, y = 0.5f)
    private val pRemote = WxPlace(id = "p-remote", name = "老宅", type = "other", region = "江城")

    private fun map(vararg places: WxPlace) = WxMapData(
        id = "map-1",
        worldName = "滨江市",
        places = places.toList(),
    )

    private fun contact(id: String, nickname: String, remark: String = "") =
        WxContact(id = id, nickname = nickname, remark = remark)

    private fun data(
        mapData: WxMapData? = map(pHome, pCafe, pRemote),
        contacts: List<WxContact> = listOf(contact("c1", "林雨"), contact("c2", "小周", remark = "周姐")),
        nowMillis: Long = 1000L,
        chatId: String = "",
        chats: List<WxChat> = if (chatId.isEmpty()) emptyList() else listOf(
            WxChat(id = chatId, type = WX_CHAT_SINGLE, contactId = "c1"),
        ),
    ) = WechatData(
        userInfo = WxUserInfo(nickname = "阿测"),
        contacts = contacts,
        chats = chats,
        map = mapData,
        nowMillis = nowMillis,
    )

    private fun floor(id: String, content: String) =
        ChatMessage(id = id, role = MessageRole.Character, name = "Char", content = content, createdAtMillis = 1L)

    private fun place(data: WechatData, name: String): WxPlace? =
        data.map?.places?.firstOrNull { it.name == name }

    // ----------------------------------------------------------------------
    // applyStoryLocations
    // ----------------------------------------------------------------------

    @Test fun `story block parses multiline and nested wrapper`() {
        val floor = floor(
            "f1",
            "<game>正文写……<location>\n林雨=猫咖啡\n周姐=林雨的家\n</location>正文继续……</game>",
        )
        val out = WechatLocationOps.applyStoryLocations(data(), listOf(floor))
        assertEquals("猫咖啡", out.contact("c1")?.placeName)
        assertEquals("林雨的家", out.contact("c2")?.placeName)
        assertEquals("story", out.contact("c1")?.placeSource)
        assertEquals(1000L, out.contact("c1")?.placeSetAtMillis)
        assertEquals("", out.contact("c1")?.placeRegion)
    }

    @Test fun `story block ignores reasoning and bare lines outside the block`() {
        val floor = floor(
            "f1",
            "<think>林雨=猫咖啡</think>林雨=猫咖啡\n<location>林雨 = 猫咖啡</location>",
        )
        val out = WechatLocationOps.applyStoryLocations(data(), listOf(floor))
        assertEquals("猫咖啡", out.contact("c1")?.placeName)
        assertEquals(3, out.map?.places?.size)
    }

    @Test fun `unknown place is appended once and matched by exact name`() {
        val floor = floor("f1", "<location>林雨=江畔公园\n林雨=江畔公园</location>")
        val out = WechatLocationOps.applyStoryLocations(data(), listOf(floor))
        val added = place(out, "江畔公园") ?: return assertTrue(false)
        assertEquals("other", added.type)
        assertEquals("", added.region)
        assertTrue(added.x < 0 && added.y < 0)
        assertEquals("ai", added.source)
        assertEquals(4, out.map?.places?.size)
        assertEquals("江畔公园", out.contact("c1")?.placeName)
    }

    @Test fun `exact name match trims spaces and never fuzzy-matches`() {
        val floor = floor("f1", "<location>林雨=  猫咖啡  \n小周=猫咖</location>")
        val out = WechatLocationOps.applyStoryLocations(data(), listOf(floor))
        assertEquals("猫咖啡", out.contact("c1")?.placeName)
        // 「猫咖」≠「猫咖啡」：不是词典更新，而是增量追加一个新地点。
        assertEquals(4, out.map?.places?.size)
        assertEquals("猫咖", out.contact("c2")?.placeName)
    }

    @Test fun `malformed lines are dropped silently`() {
        val floor = floor(
            "f1",
            "<location>\n=猫咖啡\n林雨=\n林雨= \n没人=猫咖啡\n林雨 猫咖啡\n===\n林雨=猫咖啡\n</location>",
        )
        val out = WechatLocationOps.applyStoryLocations(data(), listOf(floor))
        assertEquals("猫咖啡", out.contact("c1")?.placeName)
        assertEquals(3, out.map?.places?.size)
    }

    @Test fun `unknown name names nobody and is dropped`() {
        val floor = floor("f1", "<location>路人甲=猫咖啡</location>")
        val out = WechatLocationOps.applyStoryLocations(data(), listOf(floor))
        assertEquals(data(), out)
    }

    @Test fun `tracked result reports new places and unresolved names`() {
        val floors = listOf(
            floor("f1", "<location>林雨=猫咖啡\n路人甲=猫咖啡</location>"),
            floor("f2", "<location>林雨=江畔公园\n小周=新开的书店</location>"),
        )
        val result = WechatLocationOps.applyStoryLocationsTracked(data(), floors)
        // 已有地点（猫咖啡）不算新增；两个新地名各记一次（同值不重复）。
        assertEquals(listOf("江畔公园", "新开的书店"), result.addedPlaces)
        assertEquals(listOf("路人甲"), result.unresolvedNames)
        assertEquals("江畔公园", result.data.contact("c1")?.placeName)
        // 生地名落成待规划地点：发现页地图行红灯由它现算（事件灯 discoverDot 已删）。
        assertFalse(place(result.data, "江畔公园")!!.planned)
    }

    @Test fun `tracked result keeps existing place updates free of notices`() {
        val result = WechatLocationOps.applyStoryLocationsTracked(
            data(),
            listOf(floor("f1", "<location>林雨=林雨的家\n周姐=猫咖啡</location>")),
        )
        assertEquals("林雨的家", result.data.contact("c1")?.placeName)
        assertEquals("猫咖啡", result.data.contact("c2")?.placeName)
        assertTrue(result.addedPlaces.isEmpty())
        assertTrue(result.unresolvedNames.isEmpty())
    }

    @Test fun `names wrapped in quotes or carrying a parenthetical still resolve`() {
        val quoted = WechatLocationOps.applyStoryLocations(
            data(),
            listOf(floor("f1", "<location>「林雨」=猫咖啡\n『周姐』=林雨的家</location>")),
        )
        assertEquals("猫咖啡", quoted.contact("c1")?.placeName)
        assertEquals("林雨的家", quoted.contact("c2")?.placeName)
        val annotated = WechatLocationOps.applyStoryLocations(
            data(),
            listOf(floor("f2", "<location>林雨（阿雨）=猫咖啡\n小周 (小周姐)=猫咖啡</location>")),
        )
        assertEquals("猫咖啡", annotated.contact("c1")?.placeName)
        assertEquals("猫咖啡", annotated.contact("c2")?.placeName)
    }

    @Test fun `me updates myPlace by name and by user nickname`() {
        val byMe = WechatLocationOps.applyStoryLocations(data(), listOf(floor("f1", "<location>我=猫咖啡</location>")))
        assertEquals("猫咖啡", byMe.map?.myPlace)
        assertEquals("", byMe.map?.myFogRegion)
        val byNickname = WechatLocationOps.applyStoryLocations(data(), listOf(floor("f2", "<location>阿测=猫咖啡</location>")))
        assertEquals("猫咖啡", byNickname.map?.myPlace)
    }

    @Test fun `region suffix puts a contact into the fog region`() {
        val floor = floor("f1", "<location>林雨=老宅@江城</location>")
        val out = WechatLocationOps.applyStoryLocations(data(), listOf(floor))
        // 远方联系人：placeName 置空、只挂区域。
        assertNull(out.contact("c1")?.placeName)
        assertEquals("江城", out.contact("c1")?.placeRegion)
        assertEquals("story", out.contact("c1")?.placeSource)
        // 词典里已有同名地点：不重复追加。
        assertEquals(3, out.map?.places?.size)
    }

    @Test fun `region suffix on an unknown place appends it into the region`() {
        val floor = floor("f1", "<location>林雨=青云观@青云宗</location>")
        val tracked = WechatLocationOps.applyStoryLocationsTracked(data(), listOf(floor))
        val out = tracked.data
        val added = place(out, "青云观") ?: return assertTrue(false)
        assertEquals("青云宗", added.region)
        // 远方声明区域已确定 → 直接已规划；区域不在 fogRegions → 补雾团（缺雾团没有锚点）。
        assertTrue(added.planned)
        assertEquals(listOf("青云宗"), out.map?.fogRegions?.map { it.name })
        assertNull(out.contact("c1")?.placeName)
        assertEquals("青云宗", out.contact("c1")?.placeRegion)
        // 远方区域已上图，不进「去地图规划新地点」的提醒名单。
        assertTrue(tracked.addedPlaces.isEmpty())
    }

    @Test fun `me with a region goes into the fog region instead of a place`() {
        val floor = floor("f1", "<location>我=老宅@江城</location>")
        val out = WechatLocationOps.applyStoryLocations(data(), listOf(floor))
        assertEquals("", out.map?.myPlace)
        assertEquals("江城", out.map?.myFogRegion)
        // 「我」的远方区域也要有雾团锚点。
        assertEquals(listOf("江城"), out.map?.fogRegions?.map { it.name })
    }

    @Test fun `empty map returns data unchanged`() {
        val raw = data(mapData = null)
        val out = WechatLocationOps.applyStoryLocations(raw, listOf(floor("f1", "<location>林雨=猫咖啡</location>")))
        assertEquals(raw, out)
    }

    @Test fun `no block means no write`() {
        val raw = data()
        assertEquals(raw, WechatLocationOps.applyStoryLocations(raw, listOf(floor("f1", "只有正文，没有声明。"))))
    }

    @Test fun `one line with several people splits on comma semicolon and dunhao`() {
        val comma = WechatLocationOps.applyStoryLocations(data(), listOf(floor("f1", "<location>林雨=猫咖啡，小周=林雨的家</location>")))
        assertEquals("猫咖啡", comma.contact("c1")?.placeName)
        assertEquals("林雨的家", comma.contact("c2")?.placeName)
        val semicolon = WechatLocationOps.applyStoryLocations(data(), listOf(floor("f1", "<location>林雨=猫咖啡;小周=林雨的家</location>")))
        assertEquals("猫咖啡", semicolon.contact("c1")?.placeName)
        assertEquals("林雨的家", semicolon.contact("c2")?.placeName)
        val dunhao = WechatLocationOps.applyStoryLocations(data(), listOf(floor("f1", "<location>林雨=猫咖啡、小周=林雨的家</location>")))
        assertEquals("猫咖啡", dunhao.contact("c1")?.placeName)
        assertEquals("林雨的家", dunhao.contact("c2")?.placeName)
        // 混合写法：一段没有 `=` 的文字被丢掉，其余照常解析。
        val mixed = WechatLocationOps.applyStoryLocations(data(), listOf(floor("f1", "<location>林雨=猫咖啡，顺路去了，小周=林雨的家</location>")))
        assertEquals("猫咖啡", mixed.contact("c1")?.placeName)
        assertEquals("林雨的家", mixed.contact("c2")?.placeName)
    }

    @Test fun `a place name carrying a comma keeps only the part before it`() {
        val out = WechatLocationOps.applyStoryLocations(data(), listOf(floor("f1", "<location>林雨=巴黎，法国</location>")))
        assertEquals("巴黎", out.contact("c1")?.placeName)
        assertEquals(4, out.map?.places?.size)
        assertEquals("巴黎", place(out, "巴黎")?.name)
    }

    // ----------------------------------------------------------------------
    // applyReplyLocations
    // ----------------------------------------------------------------------

    @Test fun `location reply line attaches and appends the place`() {
        val lines = listOf(
            WechatReplyParser.ParsedLine("林雨", "[image]cat[/image]", WX_MSG_IMAGE),
            WechatReplyParser.ParsedLine("林雨", "", WX_MSG_LOCATION, targetName = "猫咖啡", note = "滨江路 12 号"),
        )
        val out = WechatLocationOps.applyReplyLocations(data(chatId = "ch1"), "ch1", lines)
        assertEquals("猫咖啡", out.contact("c1")?.placeName)
        assertEquals("wechat", out.contact("c1")?.placeSource)
        assertEquals(1000L, out.contact("c1")?.placeSetAtMillis)
        assertEquals(3, out.map?.places?.size)
    }

    @Test fun `location reply line with a new place appends it`() {
        val lines = listOf(
            WechatReplyParser.ParsedLine("林雨", "", WX_MSG_LOCATION, targetName = "江畔公园", note = ""),
        )
        val out = WechatLocationOps.applyReplyLocations(data(chatId = "ch1"), "ch1", lines)
        val added = place(out, "江畔公园") ?: return assertTrue(false)
        assertEquals("江畔公园", out.contact("c1")?.placeName)
        assertEquals(4, out.map?.places?.size)
    }

    @Test fun `other line kinds do not touch places`() {
        val lines = listOf(WechatReplyParser.ParsedLine("林雨", "在吗", WX_MSG_TEXT))
        val out = WechatLocationOps.applyReplyLocations(data(chatId = "ch1"), "ch1", lines)
        assertEquals(data(chatId = "ch1"), out)
    }

    @Test fun `tracked reply locations report newly appended place names`() {
        // 新地名报新增；词典里已有的不报；已知地点复用不报。
        val newLines = listOf(
            WechatReplyParser.ParsedLine("林雨", "", WX_MSG_LOCATION, targetName = "江畔公园"),
        )
        val newOut = WechatLocationOps.applyReplyLocationsTracked(data(chatId = "ch1"), "ch1", newLines)
        assertEquals(listOf("江畔公园"), newOut.addedPlaces)
        assertEquals(4, newOut.data.map?.places?.size)

        val knownLines = listOf(
            WechatReplyParser.ParsedLine("林雨", "", WX_MSG_LOCATION, targetName = "猫咖啡"),
        )
        val knownOut = WechatLocationOps.applyReplyLocationsTracked(data(chatId = "ch1"), "ch1", knownLines)
        assertTrue(knownOut.addedPlaces.isEmpty())

        // 群聊路径同样记账。
        val group = WechatData(
            contacts = listOf(contact("c1", "林雨")),
            chats = listOf(WxChat(id = "g1", type = WX_CHAT_GROUP, groupName = "爬山群", memberIds = listOf("c1"))),
            map = map(pCafe),
            nowMillis = 1000L,
        )
        val groupOut = WechatLocationOps.applyReplyLocationsTracked(
            group, "g1",
            listOf(WechatReplyParser.ParsedLine("林雨", "", WX_MSG_LOCATION, targetName = "雾顶栈道")),
        )
        assertEquals(listOf("雾顶栈道"), groupOut.addedPlaces)
    }

    @Test fun `tracked chat reply locations report newly appended place names`() {
        val out = WechatLocationOps.applyChatReplyLocationsTracked(
            data(chatId = "ch1"), "<location>林雨=江畔公园</location>",
        )
        assertEquals(listOf("江畔公园"), out.addedPlaces)
        assertEquals(4, out.data.map?.places?.size)
        // 词典已有：不报新增。
        val known = WechatLocationOps.applyChatReplyLocationsTracked(
            data(chatId = "ch1"), "<location>林雨=猫咖啡</location>",
        )
        assertTrue(known.addedPlaces.isEmpty())
    }

    @Test fun `group chat location lines land on the named member`() {
        val lines = listOf(
            WechatReplyParser.ParsedLine("林雨", "", WX_MSG_LOCATION, targetName = "猫咖啡", note = ""),
            WechatReplyParser.ParsedLine("路人甲", "", WX_MSG_LOCATION, targetName = "林雨的家", note = ""),
        )
        val group = WechatData(
            contacts = listOf(contact("c1", "林雨"), contact("c2", "小周", remark = "周姐")),
            chats = listOf(WxChat(id = "g1", type = WX_CHAT_GROUP, groupName = "爬山群", memberIds = listOf("c1", "c2"))),
            map = map(pCafe, pHome),
            nowMillis = 1000L,
        )
        val out = WechatLocationOps.applyReplyLocations(group, "g1", lines)
        assertEquals("猫咖啡", out.contact("c1")?.placeName)
        assertEquals("wechat", out.contact("c1")?.placeSource)
        assertEquals(1000L, out.contact("c1")?.placeSetAtMillis)
        // 对不上的发送者跳过（不误归群主 / 任意成员）。
        assertNull(out.contact("c2")?.placeName)
        // 缺地图仍是 no-op。
        val noMap = data(mapData = null, chatId = "ch1")
        assertEquals(noMap, WechatLocationOps.applyReplyLocations(noMap, "ch1", lines))
    }

    @Test fun `group chat lands promoted contacts and nearby members on their archives`() {
        val lines = listOf(
            WechatReplyParser.ParsedLine("林雨", "", WX_MSG_LOCATION, targetName = "猫咖啡", note = ""),
            WechatReplyParser.ParsedLine("阿远", "", WX_MSG_LOCATION, targetName = "林雨的家", note = ""),
        )
        val d = WechatData(
            userInfo = WxUserInfo(nickname = "阿测"),
            contacts = listOf(contact("c1", "林雨")),
            nearbyPeople = listOf(
                WxNearbyPerson(id = "n1", name = "林雨", promotedContactId = "c1"),
                WxNearbyPerson(id = "n2", name = "阿远"),
                // 不在群里的隔壁陌生人：即使重名也不落。
                WxNearbyPerson(id = "n3", name = "阿远"),
            ),
            chats = listOf(WxChat(id = "g1", type = WX_CHAT_GROUP, groupName = "爬山群", memberIds = listOf("c1", "n2"))),
            map = map(pCafe, pHome),
            nowMillis = 1000L,
        )
        val out = WechatLocationOps.applyReplyLocations(d, "g1", lines)
        val promoted = out.nearbyPeople.first { it.id == "n1" }
        assertEquals("猫咖啡", promoted.placeName)
        assertEquals(1000L, promoted.placeSetAtMillis)
        assertNull(out.contact("c1")?.placeName)
        val member = out.nearbyPeople.first { it.id == "n2" }
        assertEquals("林雨的家", member.placeName)
        assertEquals(1000L, member.placeSetAtMillis)
        // 不在群里的重名陌生人不动。
        assertEquals("", out.nearbyPeople.first { it.id == "n3" }.placeName)
    }

    @Test fun `temporary chat locations land on the nearby person`() {
        // 2026-12-25：临时会话（附近陌生人）的 [定位] 行与 <location> 块都挂到档案的 placeName 上。
        val stranger = WxNearbyPerson(id = "n1", name = "林夏")
        val nearbyData = WechatData(
            userInfo = WxUserInfo(nickname = "阿测"),
            nearbyPeople = listOf(stranger),
            chats = listOf(WxChat(id = "n1", type = WX_CHAT_SINGLE, contactId = "n1", nearbyPersonId = "n1")),
            map = map(pHome, pCafe, pRemote),
            nowMillis = 1000L,
        )
        val lines = listOf(WechatReplyParser.ParsedLine("林夏", "", WX_MSG_LOCATION, targetName = "猫咖啡", note = ""))
        val out = WechatLocationOps.applyReplyLocations(nearbyData, "n1", lines)
        assertEquals("猫咖啡", out.nearbyPeople.single().placeName)
        // <location> 块：按陌生人昵称对回档案。
        val blocked = WechatLocationOps.applyChatReplyLocations(nearbyData, "<location>\n林夏=猫咖啡\n</location>")
        assertEquals("猫咖啡", blocked.nearbyPeople.single().placeName)
        // 对不上任何人的行不动档。
        assertEquals(nearbyData, WechatLocationOps.applyChatReplyLocations(nearbyData, "<location>\n路人=猫咖啡\n</location>"))
    }

    // ----------------------------------------------------------------------
    // applyChatReplyLocations / stripLocationBlocks（2026-12-24 私聊每轮 <location>）
    // ----------------------------------------------------------------------

    @Test fun `chat reply tag updates the contact and the text strips cleanly`() {
        val reply = "[22:00] [文本]林雨: 我到猫咖啡了\n<location>林雨=猫咖啡</location>"
        val out = WechatLocationOps.applyChatReplyLocations(data(chatId = "ch1"), reply)
        assertEquals("猫咖啡", out.contact("c1")?.placeName)
        assertEquals("story", out.contact("c1")?.placeSource)
        // 剥块后的回复体：消息行解析端不再见到标签。
        val body = WechatLocationOps.stripLocationBlocks(reply)
        assertFalse(body.contains("<location>"))
        assertTrue(body.contains("我到猫咖啡了"))
    }

    @Test fun `a newly declared place lands unplanned, a known one stays planned`() {
        val added = WechatLocationOps.applyChatReplyLocations(data(chatId = "ch1"), "<location>林雨=江畔公园</location>")
        assertEquals("江畔公园", added.contact("c1")?.placeName)
        // 新地名待规划（发现页地图行红灯由它现算）；已知地点保持已规划、不触发任何提醒。
        assertFalse(place(added, "江畔公园")!!.planned)
        val known = WechatLocationOps.applyChatReplyLocations(data(chatId = "ch1"), "<location>林雨=猫咖啡</location>")
        assertTrue(place(known, "猫咖啡")!!.planned)
        // 正文入口同口径。
        val story = WechatLocationOps.applyStoryLocations(data(), listOf(floor("f1", "<location>林雨=江畔公园</location>")))
        assertFalse(place(story, "江畔公园")!!.planned)
    }

    @Test fun `chat reply without a map is a no-op`() {
        val raw = data(mapData = null, chatId = "ch1")
        assertEquals(raw, WechatLocationOps.applyChatReplyLocations(raw, "<location>林雨=猫咖啡</location>"))
    }

    // ----------------------------------------------------------------------
    // M1 位置回写（2026-12-25）：floorLocationChanges / mergeFloorLocationBlock
    // ----------------------------------------------------------------------

    private fun change(contactId: String, line: String) = WechatLocationOps.FloorLocationChange(contactId, line)

    @Test fun `floor location changes lists contacts and me but skips blocked and nearby`() {
        val before = data(
            contacts = listOf(
                contact("c1", "林雨").copy(placeName = "猫咖啡"),
                contact("c2", "小周", remark = "周姐").copy(placeName = "猫咖啡"),
                contact("c3", "老王").copy(placeName = "猫咖啡", blocked = true),
            ),
        )
        val after = before.copy(
            contacts = before.contacts.map {
                when (it.id) {
                    "c1" -> it.copy(placeName = "林雨的家")
                    "c2" -> it.copy(placeName = "猫咖啡") // 没变：不出
                    else -> it.copy(placeName = "林雨的家") // blocked：跳过
                }
            },
            map = before.map?.copy(myPlace = "公司"),
            nearbyPeople = listOf(WxNearbyPerson(id = "n1", name = "林夏", placeName = "江畔公园")),
        )
        val changes = WechatLocationOps.floorLocationChanges(before, after)
        assertEquals(2, changes.size)
        assertEquals("c1", changes[0].contactId)
        assertEquals("林雨=林雨的家", changes[0].line)
        assertEquals("", changes[1].contactId)
        assertEquals("我=公司", changes[1].line)
        // 附近的人一律不进变更集。
        assertTrue(changes.none { it.contactId == "n1" })
    }

    @Test fun `floor location changes writes remote places as place at region`() {
        val before = data(contacts = listOf(contact("c1", "林雨").copy(placeName = "猫咖啡")))
            .copy(map = map(pHome, pCafe, pRemote).copy(myPlace = "公司"))
        val after = before.copy(
            contacts = listOf(before.contacts.single().copy(placeName = null, placeRegion = "江城")),
            map = map(pHome, pCafe, pRemote).copy(myFogRegion = "江城"),
        )
        val changes = WechatLocationOps.floorLocationChanges(before, after)
        assertEquals(2, changes.size)
        assertEquals("林雨=老宅@江城", changes[0].line)
        assertEquals("我=老宅@江城", changes[1].line)
    }

    @Test fun `mergeFloorLocationBlock replaces the hit line and keeps the others`() {
        val content = "<game>正文……<location>\n林雨=猫咖啡\n小周=猫咖啡\n路人=猫咖啡\n</location>正文继续</game>"
        val out = WechatLocationOps.mergeFloorLocationBlock(content, data(), listOf(change("c1", "林雨=林雨的家")))
        assertEquals(content.replace("林雨=猫咖啡", "林雨=林雨的家"), out)
    }

    @Test fun `mergeFloorLocationBlock replaces the me line`() {
        val content = "正文\n<location>\n我=猫咖啡\n林雨=猫咖啡\n</location>"
        val out = WechatLocationOps.mergeFloorLocationBlock(content, data(), listOf(change("", "我=公司")))
        assertEquals("正文\n<location>\n我=公司\n林雨=猫咖啡\n</location>", out)
    }

    @Test fun `mergeFloorLocationBlock appends a new block at the end`() {
        val content = "只有正文。"
        val out = WechatLocationOps.mergeFloorLocationBlock(
            content, data(), listOf(change("c1", "林雨=猫咖啡"), change("", "我=公司")),
        )
        assertEquals("只有正文。\n\n<location>\n林雨=猫咖啡\n我=公司\n</location>", out)
    }

    @Test fun `mergeFloorLocationBlock inserts before a trailing time tag`() {
        val content = "正文。\n\n<CurrentDateTime>2026-12-25 21:10</CurrentDateTime>"
        val out = WechatLocationOps.mergeFloorLocationBlock(content, data(), listOf(change("c1", "林雨=猫咖啡")))
        assertEquals(
            "正文。\n\n<location>\n林雨=猫咖啡\n</location>\n\n<CurrentDateTime>2026-12-25 21:10</CurrentDateTime>",
            out,
        )
    }

    @Test fun `mergeFloorLocationBlock returns the content unchanged when nothing is pending`() {
        val content = "正文 <location>林雨=猫咖啡</location>"
        assertEquals(content, WechatLocationOps.mergeFloorLocationBlock(content, data(), emptyList()))
    }

    @Test fun `mergeFloorLocationBlock writes a remote line`() {
        val out = WechatLocationOps.mergeFloorLocationBlock("正文。", data(), listOf(change("c1", "林雨=老宅@江城")))
        assertTrue(out.endsWith("<location>\n林雨=老宅@江城\n</location>"))
    }

    // ----------------------------------------------------------------------
    // 动态状态单源（2026-12-28）：写口落到档案 / 档案回写变更集
    // ----------------------------------------------------------------------

    private fun promotedData(): WechatData = WechatData(
        userInfo = WxUserInfo(nickname = "阿测"),
        contacts = listOf(contact("c1", "林雨")),
        nearbyPeople = listOf(WxNearbyPerson(id = "n1", name = "林雨", promotedContactId = "c1")),
        chats = listOf(WxChat(id = "ch1", type = WX_CHAT_SINGLE, contactId = "c1")),
        map = map(pHome, pCafe, pRemote),
        nowMillis = 1000L,
    )

    @Test fun `story declarations on a promoted contact land on the archive`() {
        val out = WechatLocationOps.applyStoryLocations(
            promotedData(), listOf(floor("f1", "<location>林雨=猫咖啡</location>")),
        )
        assertEquals("猫咖啡", out.nearbyPeople.single().placeName)
        assertEquals(1000L, out.nearbyPeople.single().placeSetAtMillis)
        // 联系人 place 字段不再写（读侧已忽略，避免出现第三份值）。
        assertNull(out.contact("c1")?.placeName)
        // 幂等：同值再同步不刷新时间戳、不产生新对象。
        val again = WechatLocationOps.applyStoryLocations(
            out.copy(nowMillis = 2000L), listOf(floor("f2", "<location>林雨=猫咖啡</location>")),
        )
        assertEquals(out, again.copy(nowMillis = 1000L))
    }

    @Test fun `nearby story declarations carry a timestamp`() {
        val d = WechatData(
            userInfo = WxUserInfo(nickname = "阿测"),
            nearbyPeople = listOf(WxNearbyPerson(id = "n1", name = "林夏")),
            map = map(pHome, pCafe, pRemote),
            nowMillis = 1000L,
        )
        val out = WechatLocationOps.applyStoryLocations(d, listOf(floor("f1", "<location>林夏=猫咖啡</location>")))
        assertEquals("猫咖啡", out.nearbyPeople.single().placeName)
        assertEquals(1000L, out.nearbyPeople.single().placeSetAtMillis)
    }

    @Test fun `location reply line on a promoted contact lands on the archive`() {
        val lines = listOf(WechatReplyParser.ParsedLine("林雨", "", WX_MSG_LOCATION, targetName = "猫咖啡", note = ""))
        val out = WechatLocationOps.applyReplyLocations(promotedData(), "ch1", lines)
        assertEquals("猫咖啡", out.nearbyPeople.single().placeName)
        assertEquals("", out.nearbyPeople.single().region)
        assertEquals(1000L, out.nearbyPeople.single().placeSetAtMillis)
        assertNull(out.contact("c1")?.placeName)
    }

    @Test fun `floor changes include archive moves from the mood refresh`() {
        // 心情刷新改的是档案地点：展示值统一走 effectivePlace，因此同样产生回写条目。
        val before = WechatData(
            userInfo = WxUserInfo(nickname = "阿测"),
            contacts = listOf(contact("c1", "林雨")),
            nearbyPeople = listOf(
                WxNearbyPerson(id = "n1", name = "林雨", promotedContactId = "c1", placeName = "猫咖啡"),
            ),
            map = map(pHome, pCafe, pRemote),
            nowMillis = 1000L,
        )
        val after = before.copy(
            nearbyPeople = listOf(before.nearbyPeople.single().copy(placeName = "林雨的家", placeSetAtMillis = 1000L)),
        )
        val changes = WechatLocationOps.floorLocationChanges(before, after)
        assertEquals(1, changes.size)
        assertEquals("c1", changes[0].contactId)
        assertEquals("林雨=林雨的家", changes[0].line)
        // 档案没变 → 不出条目。
        assertTrue(WechatLocationOps.floorLocationChanges(before, before).isEmpty())
    }

    // ----------------------------------------------------------------------
    // 分支白名单落图（2026-12-28 二期）：只认主角 / 群成员 + 我，名单外不落不提示
    // ----------------------------------------------------------------------

    @Test fun `branch whitelist keeps protagonist and me and drops others silently`() {
        val floors = listOf(floor("f1", "<location>\n林雨=猫咖啡\n周姐=林雨的家\n我=猫咖啡\n</location>"))
        val out = WechatLocationOps.applyBranchLocationsTracked(
            data(), floors, allowedContactIds = setOf("c1"), allowedNearbyIds = emptySet(),
        )
        assertEquals("猫咖啡", out.data.contact("c1")?.placeName)
        assertEquals("猫咖啡", out.data.map?.myPlace)
        // 名单外的联系人：不落档、不建词典、不记 unresolved。
        assertNull(out.data.contact("c2")?.placeName)
        assertTrue(out.unresolvedNames.isEmpty())
        assertTrue(out.addedPlaces.isEmpty())
        assertEquals(3, out.data.map?.places?.size)
    }

    @Test fun `branch reports a mistyped protagonist name as unresolved`() {
        val out = WechatLocationOps.applyBranchLocationsTracked(
            data(),
            listOf(floor("f1", "<location>林雨笔误=猫咖啡</location>")),
            allowedContactIds = setOf("c1"),
            allowedNearbyIds = emptySet(),
        )
        assertEquals(listOf("林雨笔误"), out.unresolvedNames)
    }

    @Test fun `group branch keeps members and drops a non member contact`() {
        val d = WechatData(
            userInfo = WxUserInfo(nickname = "阿测"),
            contacts = listOf(contact("c1", "林雨"), contact("c2", "小周")),
            nearbyPeople = listOf(WxNearbyPerson(id = "n1", name = "阿远")),
            map = map(pHome, pCafe, pRemote),
            nowMillis = 1000L,
        )
        val floors = listOf(floor("f1", "<location>\n林雨=猫咖啡\n阿远=林雨的家\n小周=猫咖啡\n</location>"))
        val out = WechatLocationOps.applyBranchLocationsTracked(
            d, floors, allowedContactIds = setOf("c1"), allowedNearbyIds = setOf("n1"),
        )
        assertEquals("猫咖啡", out.data.contact("c1")?.placeName)
        assertEquals("林雨的家", out.data.nearbyPeople.single().placeName)
        // 非群成员：能对上人但不在名单——丢弃且不进 unresolved。
        assertNull(out.data.contact("c2")?.placeName)
        assertTrue(out.unresolvedNames.isEmpty())
        assertEquals(3, out.data.map?.places?.size)
    }

    @Test fun `branch with no self floors leaves the map untouched`() {
        val raw = data()
        // 调用方只传 branchFloorsAfterAnchor()：刚建的分支没有自生楼层 → 原样返回（不再被
        // 前缀快照里的旧声明拽回锚点那一刻）。
        assertEquals(raw, WechatLocationOps.applyBranchLocationsTracked(raw, emptyList(), setOf("c1"), emptySet()).data)
    }

    @Test fun `branch lands a promoted nearby protagonist on its archive`() {
        // 已转正的附近主角：白名单同时放行联系人 id；落档端对有关联档案的联系人写档案。
        val out = WechatLocationOps.applyBranchLocationsTracked(
            promotedData(),
            listOf(floor("f1", "<location>林雨=猫咖啡</location>")),
            allowedContactIds = setOf("c1"),
            allowedNearbyIds = setOf("n1"),
        )
        assertEquals("猫咖啡", out.data.nearbyPeople.single().placeName)
        assertEquals(1000L, out.data.nearbyPeople.single().placeSetAtMillis)
        assertNull(out.data.contact("c1")?.placeName)
    }
}
