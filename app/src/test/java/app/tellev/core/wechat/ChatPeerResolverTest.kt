package app.tellev.core.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 微信会话统一 §3.1/§3.2：单聊对端身份视图的解析（正式联系人 / 附近人 / 群聊）。 */
class ChatPeerResolverTest {

    private fun contact(
        id: String,
        nickname: String,
        remark: String = "",
        voice: String = "",
        cfg: Double? = null,
        timesteps: Int? = null,
        emotion: Double? = null,
    ) = WxContact(
        id = id,
        nickname = nickname,
        remark = remark,
        ttsVoice = voice,
        ttsCfg = cfg,
        ttsTimesteps = timesteps,
        ttsEmotion = emotion,
    )

    private fun data(
        contacts: List<WxContact> = emptyList(),
        nearby: List<WxNearbyPerson> = emptyList(),
    ) = WechatData(
        userInfo = WxUserInfo(nickname = "阿测"),
        contacts = contacts,
        nearbyPeople = nearby,
    )

    private fun single(contactId: String, nearbyPersonId: String = "") = WxChat(
        id = contactId,
        type = WX_CHAT_SINGLE,
        contactId = contactId,
        nearbyPersonId = nearbyPersonId,
    )

    @Test fun `formal peer resolves display name prompt name and voice`() {
        val d = data(
            contacts = listOf(
                contact("p1", "江棠", remark = "棠棠", voice = "soft.wav", cfg = 1.5, timesteps = 8, emotion = 0.7),
            ),
        )
        val peer = d.peerOf(single("p1"))
        assertNotNull(peer)
        assertEquals("p1", peer!!.id)
        assertEquals("棠棠", peer.name)
        assertEquals("江棠", peer.promptName)
        assertEquals(WX_GENDER_UNKNOWN, peer.gender)
        assertEquals(ChatPeerStatus.FORMAL, peer.status)
        assertTrue(peer.isContact)
        assertEquals("soft.wav", peer.voice?.voice)
        assertEquals(1.5, peer.voice?.cfg)
        assertEquals(8, peer.voice?.timesteps)
        assertEquals(0.7, peer.voice?.emotion)
    }

    @Test fun `a contact without a bound voice has no playback settings`() {
        val d = data(contacts = listOf(contact("p1", "江棠")))
        assertNull(d.peerOf(single("p1"))!!.voice)
    }

    @Test fun `temporary peer uses the nearby person and has no voice`() {
        val person = WxNearbyPerson(id = "wxn-1", name = "林芝夏", gender = WX_GENDER_FEMALE)
        val d = data(nearby = listOf(person))
        val chat = single("wxn-1", nearbyPersonId = "wxn-1")
        val peer = d.peerOf(chat)
        assertNotNull(peer)
        assertEquals("wxn-1", peer!!.id)
        assertEquals("林芝夏", peer.name)
        assertEquals("林芝夏", peer.promptName)
        assertEquals(WX_GENDER_FEMALE, peer.gender)
        assertEquals(ChatPeerStatus.TEMPORARY, peer.status)
        assertFalse(peer.isContact)
        assertNull(peer.voice)
        // UI 头像 / 档案资源按附近人解析。
        assertEquals("wxn-1", d.nearbyPersonOfChat(chat)?.id)
    }

    @Test fun `formal chats have no nearby person resource`() {
        val d = data(contacts = listOf(contact("p1", "江棠")))
        assertNull(d.nearbyPersonOfChat(single("p1")))
    }

    @Test fun `group chats have no single peer`() {
        val d = data(contacts = listOf(contact("p1", "江棠"), contact("p2", "林雨")))
        val group = WxChat(id = "g1", type = WX_CHAT_GROUP, groupName = "夜谈", memberIds = listOf("p1", "p2"))
        assertNull(d.peerOf(group))
        assertEquals("夜谈", d.chatDisplayName(group))
    }

    @Test fun `a missing contact resolves to null and a blank display name`() {
        val d = data()
        assertNull(d.peerOf(single("ghost")))
        assertEquals("", d.chatDisplayName(single("ghost")))
    }

    @Test fun `chat display name follows the peer identity`() {
        val d = data(
            contacts = listOf(contact("p1", "江棠", remark = "棠棠")),
            nearby = listOf(WxNearbyPerson(id = "wxn-1", name = "林芝夏")),
        )
        assertEquals("棠棠", d.chatDisplayName(single("p1")))
        assertEquals("林芝夏", d.chatDisplayName(single("wxn-1", nearbyPersonId = "wxn-1")))
    }
}