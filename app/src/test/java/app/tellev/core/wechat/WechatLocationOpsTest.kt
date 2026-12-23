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
        assertEquals("p-cafe", out.contact("c1")?.placeId)
        assertEquals("p-home", out.contact("c2")?.placeId)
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
        assertEquals("p-cafe", out.contact("c1")?.placeId)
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
        assertEquals(added.id, out.contact("c1")?.placeId)
    }

    @Test fun `exact name match trims spaces and never fuzzy-matches`() {
        val floor = floor("f1", "<location>林雨=  猫咖啡  \n小周=猫咖</location>")
        val out = WechatLocationOps.applyStoryLocations(data(), listOf(floor))
        assertEquals("p-cafe", out.contact("c1")?.placeId)
        // 「猫咖」≠「猫咖啡」：不是词典更新，而是增量追加一个新地点。
        assertEquals(4, out.map?.places?.size)
        assertEquals("猫咖", out.contact("c2")?.let { out.map?.places?.firstOrNull { p -> p.id == it.placeId }?.name })
    }

    @Test fun `malformed lines are dropped silently`() {
        val floor = floor(
            "f1",
            "<location>\n=猫咖啡\n林雨=\n林雨= \n没人=猫咖啡\n林雨 猫咖啡\n===\n林雨=猫咖啡\n</location>",
        )
        val out = WechatLocationOps.applyStoryLocations(data(), listOf(floor))
        assertEquals("p-cafe", out.contact("c1")?.placeId)
        assertEquals(3, out.map?.places?.size)
    }

    @Test fun `unknown name names nobody and is dropped`() {
        val floor = floor("f1", "<location>路人甲=猫咖啡</location>")
        val out = WechatLocationOps.applyStoryLocations(data(), listOf(floor))
        assertEquals(data(), out)
    }

    @Test fun `me updates myPlaceId by name and by user nickname`() {
        val byMe = WechatLocationOps.applyStoryLocations(data(), listOf(floor("f1", "<location>我=猫咖啡</location>")))
        assertEquals("p-cafe", byMe.map?.myPlaceId)
        assertEquals("", byMe.map?.myFogRegion)
        val byNickname = WechatLocationOps.applyStoryLocations(data(), listOf(floor("f2", "<location>阿测=猫咖啡</location>")))
        assertEquals("p-cafe", byNickname.map?.myPlaceId)
    }

    @Test fun `region suffix puts a contact into the fog region`() {
        val floor = floor("f1", "<location>林雨=老宅@江城</location>")
        val out = WechatLocationOps.applyStoryLocations(data(), listOf(floor))
        // 远方联系人：placeId 置空、只挂区域。
        assertNull(out.contact("c1")?.placeId)
        assertEquals("江城", out.contact("c1")?.placeRegion)
        assertEquals("story", out.contact("c1")?.placeSource)
        // 词典里已有同名地点：不重复追加。
        assertEquals(3, out.map?.places?.size)
    }

    @Test fun `region suffix on an unknown place appends it into the region`() {
        val floor = floor("f1", "<location>林雨=青云观@青云宗</location>")
        val out = WechatLocationOps.applyStoryLocations(data(), listOf(floor))
        val added = place(out, "青云观") ?: return assertTrue(false)
        assertEquals("青云宗", added.region)
        assertNull(out.contact("c1")?.placeId)
        assertEquals("青云宗", out.contact("c1")?.placeRegion)
    }

    @Test fun `me with a region goes into the fog region instead of a place`() {
        val floor = floor("f1", "<location>我=老宅@江城</location>")
        val out = WechatLocationOps.applyStoryLocations(data(), listOf(floor))
        assertEquals("", out.map?.myPlaceId)
        assertEquals("江城", out.map?.myFogRegion)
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

    // ----------------------------------------------------------------------
    // applyReplyLocations
    // ----------------------------------------------------------------------

    @Test fun `location reply line attaches and appends the place`() {
        val lines = listOf(
            WechatReplyParser.ParsedLine("林雨", "[image]cat[/image]", WX_MSG_IMAGE),
            WechatReplyParser.ParsedLine("林雨", "", WX_MSG_LOCATION, targetName = "猫咖啡", note = "滨江路 12 号"),
        )
        val out = WechatLocationOps.applyReplyLocations(data(chatId = "ch1"), "ch1", lines)
        assertEquals("p-cafe", out.contact("c1")?.placeId)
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
        assertEquals(added.id, out.contact("c1")?.placeId)
        assertEquals(4, out.map?.places?.size)
    }

    @Test fun `other line kinds do not touch places`() {
        val lines = listOf(WechatReplyParser.ParsedLine("林雨", "在吗", WX_MSG_TEXT))
        val out = WechatLocationOps.applyReplyLocations(data(chatId = "ch1"), "ch1", lines)
        assertEquals(data(chatId = "ch1"), out)
    }

    @Test fun `group chat and missing map are no-ops`() {
        val lines = listOf(WechatReplyParser.ParsedLine("林雨", "", WX_MSG_LOCATION, targetName = "猫咖啡", note = ""))
        val group = WechatData(
            contacts = listOf(contact("c1", "林雨")),
            chats = listOf(WxChat(id = "g1", type = WX_CHAT_GROUP, groupName = "爬山群", memberIds = listOf("c1"))),
            map = map(pCafe),
        )
        assertEquals(group, WechatLocationOps.applyReplyLocations(group, "g1", lines))
        val noMap = data(mapData = null, chatId = "ch1")
        assertEquals(noMap, WechatLocationOps.applyReplyLocations(noMap, "ch1", lines))
    }
}
