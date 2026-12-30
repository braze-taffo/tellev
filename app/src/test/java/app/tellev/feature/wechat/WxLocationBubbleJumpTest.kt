package app.tellev.feature.wechat

import app.tellev.core.wechat.WX_ME
import app.tellev.core.wechat.WX_CHAT_GROUP
import app.tellev.core.wechat.WX_CHAT_SINGLE
import app.tellev.core.wechat.WX_MSG_LOCATION
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WxContact
import app.tellev.core.wechat.WxMapData
import app.tellev.core.wechat.WxMessage
import app.tellev.core.wechat.WxNearbyPerson
import app.tellev.core.wechat.WxPlace
import app.tellev.core.wechat.WxUserInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 位置气泡点击的跳转解析（2026-12-29）：地图未生成 / 待规划 / 可跳三态，
 * 发送者头像 key 与浮条文案的拼法。
 */
class WxLocationBubbleJumpTest {

    private val cafe = WxPlace(id = "p-cafe", name = "猫咖啡", type = "cafe", x = 0.5f, y = 0.5f)
    private val planned = WxPlace(id = "p-park", name = "江畔公园", type = "park", planned = false)
    private val remote = WxPlace(id = "p-remote", name = "老宅", type = "other", region = "江城")

    private val contact = WxContact(id = "c1", nickname = "林雨")
    private val nearby = WxNearbyPerson(id = "n1", name = "林夏", source = "generated")

    private fun data(withMap: Boolean = true) = WechatData(
        userInfo = WxUserInfo(nickname = "江棠"),
        contacts = listOf(contact),
        nearbyPeople = listOf(nearby),
        map = if (withMap) WxMapData(id = "m1", worldName = "滨江市", places = listOf(cafe, planned, remote)) else null,
        nowMillis = 1000L,
    )

    private fun chat(type: String = WX_CHAT_SINGLE, contactId: String = "c1", members: List<String> = emptyList()) =
        app.tellev.core.wechat.WxChat(
            id = if (type == WX_CHAT_GROUP) "g1" else "ch1",
            type = type,
            contactId = contactId,
            memberIds = members,
        )

    private fun locationMessage(senderId: String, targetName: String, senderName: String = "") =
        WxMessage(id = "m1", senderId = senderId, senderName = senderName, type = WX_MSG_LOCATION, targetName = targetName)

    @Test fun `map missing when no map`() {
        val jump = wxLocationBubbleJump(data(withMap = false), chat(), locationMessage("c1", "猫咖啡"))
        assertEquals(WxLocationBubbleJump.MapMissing, jump)
    }

    @Test fun `unplanned place and unknown name both refuse to jump`() {
        // 待规划（只有名字，没坐标）。
        assertEquals(
            WxLocationBubbleJump.Unplanned,
            wxLocationBubbleJump(data(), chat(), locationMessage("c1", "江畔公园")),
        )
        // 不在词典（老消息 / 手工构造）。
        assertEquals(
            WxLocationBubbleJump.Unplanned,
            wxLocationBubbleJump(data(), chat(), locationMessage("c1", "不存在的地点")),
        )
        assertEquals(
            WxLocationBubbleJump.Unplanned,
            wxLocationBubbleJump(data(), chat(), locationMessage("c1", "  ")),
        )
    }

    @Test fun `ready jump carries label and contact avatar key`() {
        val jump = wxLocationBubbleJump(data(), chat(), locationMessage("c1", "猫咖啡")) as WxLocationBubbleJump.Ready
        assertEquals("猫咖啡", jump.placeName)
        assertEquals("contact:c1", jump.personKey)
        assertEquals("林雨 · 猫咖啡", jump.label)
    }

    @Test fun `nearby sender maps to nearby key and my messages have no avatar ring`() {
        val fromNearby = wxLocationBubbleJump(
            data(), chat(contactId = "n1"), locationMessage("n1", "猫咖啡"),
        ) as WxLocationBubbleJump.Ready
        assertEquals("nearby:n1", fromNearby.personKey)
        assertEquals("林夏 · 猫咖啡", fromNearby.label)

        val fromMe = wxLocationBubbleJump(
            data(), chat(), locationMessage(WX_ME, "猫咖啡"),
        ) as WxLocationBubbleJump.Ready
        assertNull(fromMe.personKey)
        assertEquals("我 · 猫咖啡", fromMe.label)
    }

    @Test fun `group sender falls back to display-name match among members`() {
        val group = chat(
            type = WX_CHAT_GROUP, contactId = "", members = listOf("c1", "n1"),
        )
        // 未登记成员：senderId 空，靠 senderName 在群成员里对名字。
        val jump = wxLocationBubbleJump(
            data(), group, locationMessage(senderId = "", targetName = "猫咖啡", senderName = "林夏"),
        ) as WxLocationBubbleJump.Ready
        assertEquals("nearby:n1", jump.personKey)
        assertEquals("林夏 · 猫咖啡", jump.label)
        // 名字也对不上 → 只亮图章；浮条仍带消息上的兜底名（谁发的有用）。
        val stranger = wxLocationBubbleJump(
            data(), group, locationMessage(senderId = "", targetName = "猫咖啡", senderName = "路人甲"),
        ) as WxLocationBubbleJump.Ready
        assertNull(stranger.personKey)
        assertEquals("路人甲 · 猫咖啡", stranger.label)
    }

    @Test fun `trim-tolerant name match uses canonical place name`() {
        val jump = wxLocationBubbleJump(data(), chat(), locationMessage("c1", " 猫咖啡 ")) as WxLocationBubbleJump.Ready
        assertEquals("猫咖啡", jump.placeName)
        assertTrue(jump.label.endsWith("猫咖啡"))
    }
}
