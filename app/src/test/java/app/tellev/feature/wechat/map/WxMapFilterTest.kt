package app.tellev.feature.wechat.map

import app.tellev.core.wechat.NearbyChatStore
import app.tellev.core.wechat.WX_CHAT_SINGLE
import app.tellev.core.wechat.WX_ME
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WxChat
import app.tellev.core.wechat.WxMessage
import app.tellev.core.wechat.WxNearbyChatMeta
import app.tellev.core.wechat.WxNearbyPerson
import app.tellev.feature.wechat.nearby.NEARBY_CAT_ALL
import app.tellev.feature.wechat.nearby.NEARBY_CAT_AWAITING
import app.tellev.feature.wechat.nearby.NEARBY_CAT_CHATTED
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 地图「筛选」过滤（2026-12-28）：只筛有附近档案的人（分类 + 用户标签），
 * 没档案的普通联系人恒显示；聚焦目标被筛掉也强制留在结果里。
 */
class WxMapFilterTest {

    private fun person(
        id: String,
        greetedMe: Boolean = true,
        tags: List<String> = emptyList(),
    ): WxNearbyPerson = WxNearbyPerson(
        id = id,
        name = "人$id",
        greetedMe = greetedMe,
        tags = tags,
    )

    private fun mapPerson(key: String, archiveId: String?): WxMapPerson = WxMapPerson(
        key = key,
        contactId = if (archiveId == null) "contact-$key" else null,
        nearbyId = archiveId,
        archivePersonId = archiveId,
        name = "人$key",
        avatarFile = null,
        mood = null,
        statusText = "",
        placeName = "某地",
        region = "",
        friend = archiveId == null,
        profile = "",
        recentNotes = emptyList(),
    )

    /** 看过没回的临时会话 → 待回复。 */
    private fun seenChat(id: String): WxChat = WxChat(
        id = "wxc-$id",
        type = WX_CHAT_SINGLE,
        contactId = id,
        nearbyPersonId = id,
        nearbyMeta = WxNearbyChatMeta(knockSeen = true, readMessageCount = 1),
        messages = listOf(WxMessage(id = "m1", senderId = id, text = "在吗", createdAtMillis = 1L)),
        unread = 0,
    )

    /** 我回过的临时会话 → 聊过。 */
    private fun repliedChat(id: String): WxChat = seenChat(id).copy(
        messages = listOf(
            WxMessage(id = "m1", senderId = id, text = "在吗", createdAtMillis = 1L),
            WxMessage(id = "m2", senderId = WX_ME, text = "在", createdAtMillis = 2L),
        ),
        nearbyMeta = WxNearbyChatMeta(knockSeen = true, readMessageCount = 2),
    )

    @Test
    fun `plain contacts stay visible under any filter`() {
        val data = WechatData(nearbyPeople = listOf(person("a")))
        val people = listOf(mapPerson("nearby:a", "a"), mapPerson("contact:plain", null))
        val filtered = wxMapFilterPeople(data, people, NEARBY_CAT_AWAITING, "保留")
        // 普通人照常；附近的 a 既不是待回复也没标签 → 被筛掉。
        assertEquals(listOf("contact:plain"), filtered.map { it.key })
    }

    @Test
    fun `category and tag filters apply to archive people only`() {
        val data = WechatData(
            nearbyPeople = listOf(
                person("a", tags = listOf("保留")),
                person("b"),
            ),
            chats = listOf(seenChat("a"), repliedChat("b")),
        )
        val people = listOf(mapPerson("nearby:a", "a"), mapPerson("nearby:b", "b"))
        assertEquals(
            listOf("nearby:a"),
            wxMapFilterPeople(data, people, NEARBY_CAT_AWAITING, "").map { it.key },
        )
        assertEquals(
            listOf("nearby:b"),
            wxMapFilterPeople(data, people, NEARBY_CAT_CHATTED, "").map { it.key },
        )
        assertEquals(
            listOf("nearby:a"),
            wxMapFilterPeople(data, people, NEARBY_CAT_ALL, "保留").map { it.key },
        )
        assertEquals(2, wxMapFilterPeople(data, people, NEARBY_CAT_ALL, "").size)
    }

    @Test
    fun `focus target survives the filter`() {
        val data = WechatData(
            nearbyPeople = listOf(person("a")),
            chats = listOf(repliedChat("a")),
        )
        val people = listOf(mapPerson("nearby:a", "a"), mapPerson("contact:plain", null))
        // a 是「聊过」，被「待回复」筛掉；但它是聚焦目标 → 强制留下。
        val filtered = wxMapFilterPeople(data, people, NEARBY_CAT_AWAITING, "", "nearby:a")
        assertEquals(listOf("contact:plain", "nearby:a"), filtered.map { it.key })
    }
}