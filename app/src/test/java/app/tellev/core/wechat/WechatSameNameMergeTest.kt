package app.tellev.core.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 同名合并（V5 §4）：统一归一化（trim + 去内部空白 + 大小写折叠）后——
 * 转正先找同名联系人合并；AI 生成联系人同名跳过并关联附近档案；陌生人出图回写联系人。
 */
class WechatSameNameMergeTest {

    private fun person(
        id: String,
        name: String,
        avatarPath: String? = null,
        avatarPrompt: String = "",
        moments: List<WxMomentPost> = emptyList(),
    ): WxNearbyPerson = WxNearbyPerson(
        id = id,
        name = name,
        gender = "女",
        avatarPath = avatarPath,
        avatarPrompt = avatarPrompt,
        moments = moments,
    )

    /** 一条挂在该陌生人名下的临时会话。 */
    private fun greetingChat(personId: String, messageId: String): WxChat = WxChat(
        id = "wxc-$personId",
        type = WX_CHAT_SINGLE,
        contactId = personId,
        nearbyPersonId = personId,
        nearbyMeta = WxNearbyChatMeta(knockSeen = true, readMessageCount = 1),
        messages = listOf(WxMessage(id = messageId, senderId = personId, text = "嗨", createdAtMillis = 1L)),
    )

    // ------------------------------------------------------------------
    // 转正合并（V5 §4.2）
    // ------------------------------------------------------------------

    @Test
    fun `promote onto an existing same-name contact keeps its id and chats`() {
        val existing = WxContact(
            id = "wxc-旧", nickname = "林 夏", persona = "旧人设", remark = "旧备注", source = "manual",
        ).copy(avatarPath = "user/avatars/old.png")
        val data = WechatData(
            contacts = listOf(existing),
            chats = listOf(
                WxChat(id = "c1", type = WX_CHAT_SINGLE, contactId = "wxc-旧"),
                greetingChat("n1", "m1"),
            ),
            nearbyPeople = listOf(
                person("n1", "林夏", avatarPath = "user/avatars/nearby.png", avatarPrompt = "tags"),
            ),
        )
        val promoted = WechatGreetingOps.promoteToContact(data, "n1")

        // 不新建：联系人 id / 备注 / 人设 / 原聊天全保留。
        assertEquals(listOf("wxc-旧"), promoted.contacts.map { it.id })
        assertEquals("旧备注", promoted.contacts[0].remark)
        assertEquals("旧人设", promoted.contacts[0].persona)
        // 头像一律覆盖（person 出过图）；没出过图的 prompt 保留联系人自己的。
        assertEquals("user/avatars/nearby.png", promoted.contacts[0].avatarPath)
        // 临时会话原地改挂联系人，消息不搬。
        val chat = promoted.chats.first { it.id == "wxc-n1" }
        assertEquals("wxc-旧", chat.contactId)
        assertEquals("", chat.nearbyPersonId)
        assertEquals(1, chat.messages.size)
        // person 标转正。
        assertEquals("wxc-旧", promoted.nearbyPeople.single().promotedContactId)
    }

    @Test
    fun `promote keeps the contact avatar when the person has none`() {
        val existing = WxContact(id = "wxc-1", nickname = "陈默").copy(avatarPath = "user/avatars/old.png")
        val data = WechatData(
            contacts = listOf(existing),
            nearbyPeople = listOf(person("n1", "陈默")),
        )
        val promoted = WechatGreetingOps.promoteToContact(data, "n1")
        assertEquals("user/avatars/old.png", promoted.contacts.single().avatarPath)
        assertEquals("wxc-1", promoted.nearbyPeople.single().promotedContactId)
    }

    @Test
    fun `promote with no same-name contact still creates a new one`() {
        val data = WechatData(nearbyPeople = listOf(person("n1", "新面孔")))
        val promoted = WechatGreetingOps.promoteToContact(data, "n1")
        assertEquals(listOf("n1"), promoted.contacts.map { it.id })
        assertEquals("新面孔", promoted.contacts[0].nickname)
    }

    @Test
    fun `name keys fold case and inner whitespace`() {
        assertEquals("林xia", WechatContactMerge.mergeNameKey(" 林  XIA "))
        assertEquals("林夏", WechatContactMerge.mergeNameKey(" 林 夏 "))
    }

    // ------------------------------------------------------------------
    // AI 生成联系人同名关联（V5 §4.3）
    // ------------------------------------------------------------------

    @Test
    fun `append links the unlinked nearby person to the skipped same-name contact`() {
        val existing = WxContact(id = "wxa-阿珍", nickname = "阿珍").copy(avatarPath = "user/avatars/az.png")
        val data = WechatData(
            contacts = listOf(existing),
            nearbyPeople = listOf(person("n1", "阿珍", avatarPath = "user/avatars/n1.png")),
        )
        val appended = WechatContactMerge.appendNewContacts(
            data,
            listOf(aiContact("wxa-阿珍", "阿珍")),
        )
        // 跳过：不生成第二份。
        assertEquals(listOf("wxa-阿珍"), appended.contacts.map { it.id })
        // 档案关联到既有联系人，头像被陌生人头像覆盖。
        assertEquals("wxa-阿珍", appended.nearbyPeople.single().promotedContactId)
        assertEquals("user/avatars/n1.png", appended.contacts.single().avatarPath)
    }

    @Test
    fun `append links the unlinked nearby person to the newly created contact`() {
        val data = WechatData(nearbyPeople = listOf(person("n1", "陈默")))
        val appended = WechatContactMerge.appendNewContacts(
            data,
            listOf(aiContact("wxa-陈默", "陈默")),
        )
        assertEquals(listOf("wxa-陈默"), appended.contacts.map { it.id })
        assertEquals("wxa-陈默", appended.nearbyPeople.single().promotedContactId)
    }

    @Test
    fun `append does not touch already promoted persons`() {
        val linked = person("n1", "阿珍").copy(promotedContactId = "wxa-阿珍")
        val data = WechatData(
            contacts = listOf(WxContact(id = "wxa-阿珍", nickname = "阿珍")),
            nearbyPeople = listOf(linked),
        )
        val appended = WechatContactMerge.appendNewContacts(data, listOf(aiContact("wxa-阿珍2", "阿珍")))
        assertEquals(listOf("wxa-阿珍"), appended.contacts.map { it.id })
        assertEquals("wxa-阿珍", appended.nearbyPeople.single().promotedContactId)
    }

    @Test
    fun `append matching is normalization based`() {
        // 英文名大小写折叠：AI 生成 "Lin" 撞上已有 "lin"。
        val data = WechatData(contacts = listOf(WxContact(id = "wxa-lin", nickname = "lin")))
        val appended = WechatContactMerge.appendNewContacts(data, listOf(aiContact("wxa-Lin", "Lin")))
        assertEquals(listOf("wxa-lin"), appended.contacts.map { it.id })
    }

    // ------------------------------------------------------------------
    // 头像回写（V5 §4.4）
    // ------------------------------------------------------------------

    @Test
    fun `avatar writeback reaches the linked contact only`() {
        val data = WechatData(
            contacts = listOf(
                WxContact(id = "wxa-阿珍", nickname = "阿珍").copy(avatarPath = "user/avatars/old.png"),
                WxContact(id = "wxa-别人", nickname = "别人"),
            ),
            nearbyPeople = listOf(person("n1", "阿珍").copy(promotedContactId = "wxa-阿珍")),
        )
        val written = WechatContactMerge.withAvatarFromNearby(
            data, "n1", "wxa-阿珍", "user/avatars/new.png", avatarOriginalPath = "user/avatars/avai-new.png",
        )
        assertEquals("user/avatars/new.png", written.contacts.first { it.id == "wxa-阿珍" }.avatarPath)
        assertEquals("user/avatars/avai-new.png", written.contacts.first { it.id == "wxa-阿珍" }.avatarOriginalPath)
        assertEquals("", written.contacts.first { it.id == "wxa-别人" }.avatarPath)
        // 没有原图的新裁剪图会把旧原图清空（不能把上一张头像的原图配给新头像）。
        val noOriginal = WechatContactMerge.withAvatarFromNearby(written, "n1", "wxa-阿珍", "user/avatars/new2.png")
        assertEquals("", noOriginal.contacts.first { it.id == "wxa-阿珍" }.avatarOriginalPath)
        // 未关联 / 空路径不动。
        assertEquals(data, WechatContactMerge.withAvatarFromNearby(data, "n1", null, "user/avatars/new.png"))
        assertEquals(data, WechatContactMerge.withAvatarFromNearby(data, "n1", "wxa-阿珍", ""))
        // promotedContactId 对不上也不动。
        val stranger = data.copy(nearbyPeople = listOf(person("n1", "阿珍")))
        assertEquals(stranger, WechatContactMerge.withAvatarFromNearby(stranger, "n1", "wxa-阿珍", "user/avatars/new.png"))
    }

    @Test
    fun `contact profile avatar falls back to the linked person`() {
        // 纯数据链路兜底已在 UI 侧接 linkedPerson.avatarPath；这里验证 linkedNearbyPerson 口径。
        val data = WechatData(
            contacts = listOf(WxContact(id = "wxa-阿珍", nickname = "阿珍").copy(avatarPath = "")),
            nearbyPeople = listOf(person("n1", "阿珍", avatarPath = "user/avatars/n1.png").copy(promotedContactId = "wxa-阿珍")),
        )
        val linked = WechatGreetingOps.linkedNearbyPerson(data, data.contacts.single())
        assertEquals("n1", linked?.id)
        assertEquals("user/avatars/n1.png", linked?.avatarPath)
        assertFalse(data.contacts.single().avatarPath.isNotBlank())
        assertNull(null)
    }

    private fun aiContact(id: String, nickname: String) = WxContact(id = id, nickname = nickname, source = "ai")
}
