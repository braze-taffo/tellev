package app.tellev.core.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WechatContactMergeTest {

    private fun manual(id: String, nickname: String) = WxContact(id = id, nickname = nickname, source = "manual")

    private fun ai(id: String, nickname: String, persona: String = "") =
        WxContact(id = id, nickname = nickname, persona = persona, source = "ai")

    @Test fun `a manual contact and its chat survive a first generation`() {
        // The emulator scenario: one hand-made contact with a long chat, then the first
        // AI generation. Nothing that was there may disappear.
        val current = WechatData(
            userInfo = WxUserInfo(nickname = "zyy"),
            contacts = listOf(manual("wxc-1", "Lin")),
            chats = listOf(WxChat(id = "c1", type = WX_CHAT_SINGLE, contactId = "wxc-1", messages = listOf(
                WxMessage(id = "m1", senderId = WX_ME, type = WX_MSG_TEXT, text = "sorry"),
            ))),
        )
        val merged = WechatContactMerge.mergeAiContacts(current, listOf(ai("wxa-林芝夏", "林芝夏"), ai("wxa-江棠", "江棠")))

        assertEquals(listOf("wxc-1", "wxa-林芝夏", "wxa-江棠"), merged.contacts.map { it.id })
        assertEquals("zyy", merged.userInfo.nickname)
        assertEquals(current.chats, merged.chats)
    }

    @Test fun `regenerating refreshes the shade of the same ai contact`() {
        val old = ai("wxa-江棠", "江棠").copy(shade = WX_SHADE_DARK)
        val current = WechatData(contacts = listOf(old))
        val merged = WechatContactMerge.mergeAiContacts(
            current,
            listOf(ai("wxa-江棠", "江棠").copy(shade = WX_SHADE_NONE)),
        )
        assertEquals(WX_SHADE_NONE, merged.contacts.single().shade)
    }

    @Test fun `regenerating keeps the linked archive profile and shade on a worldbook linked contact`() {
        // 统一档案：关联了附近档案（世界书档案）的联系人重生成时，附近档案是权威——
        // profile 与底色保留关联写回的值，只刷新生成字段；否则关联会再分叉成两份不一致的档案。
        val archive = WxNearbyProfile(signature = "夜班护士", relationToMe = "旧识", bio = "医院走廊认识")
        val old = ai("wxa-陈默", "陈默", persona = "旧设定").copy(
            shade = WX_SHADE_DARK,
            profile = archive,
            worldBookRef = WxWorldBookRef(bookId = "book1", entryId = "e1"),
        )
        val current = WechatData(contacts = listOf(old))
        val merged = WechatContactMerge.mergeAiContacts(
            current,
            listOf(
                ai("wxa-陈默", "陈默", persona = "新设定")
                    .copy(shade = WX_SHADE_NONE, profile = WxNearbyProfile(signature = "AI 新档")),
            ),
        )
        assertEquals("新设定", merged.contacts.single().persona)
        assertEquals(archive, merged.contacts.single().profile)
        assertEquals(WX_SHADE_DARK, merged.contacts.single().shade)
    }

    @Test fun `regenerating keeps the promoted nearby profile without a worldbook ref`() {
        // 转正（promotedContactId）也是关联：无 worldBookRef 时同样以附近档案为准。
        val archive = WxNearbyProfile(signature = "画室老板", identity = "自由画家")
        val old = ai("wxa-江棠", "江棠").copy(shade = WX_SHADE_DARK, profile = archive)
        val person = WxNearbyPerson(
            id = "n1", name = "江棠", source = "generated",
            promotedContactId = "wxa-江棠", profile = archive,
        )
        val current = WechatData(contacts = listOf(old), nearbyPeople = listOf(person))
        val merged = WechatContactMerge.mergeAiContacts(
            current,
            listOf(
                ai("wxa-江棠", "江棠", persona = "新设定")
                    .copy(shade = WX_SHADE_NONE, profile = WxNearbyProfile(signature = "AI 新档")),
            ),
        )
        assertEquals("新设定", merged.contacts.single().persona)
        assertEquals(archive, merged.contacts.single().profile)
        assertEquals(WX_SHADE_DARK, merged.contacts.single().shade)
    }

    @Test fun `regenerating refreshes the same ai contact in place and keeps the rest`() {
        val old = ai("wxa-江棠", "江棠").copy(
            avatarPath = "user/avatars/jt.png",
            avatarPrompt = "1girl, painter",
            avatarOriginalPath = "user/avatars/avai-jt.png",
            blocked = true,
        )
        val current = WechatData(
            contacts = listOf(ai("wxa-林芝夏", "林芝夏"), old),
            chats = listOf(
                WxChat(id = "c1", type = WX_CHAT_SINGLE, contactId = "wxa-林芝夏"),
                WxChat(id = "c2", type = WX_CHAT_SINGLE, contactId = "wxa-江棠"),
                WxChat(id = "g1", type = WX_CHAT_GROUP, groupName = "群", memberIds = listOf("wxa-林芝夏", "wxa-江棠")),
            ),
        )
        val merged = WechatContactMerge.mergeAiContacts(current, listOf(ai("wxa-江棠", "江棠", persona = "邻居阿姨")))

        // Only 江棠 is generated again: same id and position, new persona, user edits kept.
        assertEquals(listOf("wxa-林芝夏", "wxa-江棠"), merged.contacts.map { it.id })
        assertEquals("邻居阿姨", merged.contacts[1].persona)
        assertEquals("user/avatars/jt.png", merged.contacts[1].avatarPath)
        // 用户改过的头像提示词和 AI 原图不属于重生成要刷新的字段，原样保留。
        assertEquals("1girl, painter", merged.contacts[1].avatarPrompt)
        assertEquals("user/avatars/avai-jt.png", merged.contacts[1].avatarOriginalPath)
        assertTrue(merged.contacts[1].blocked)
        assertEquals("ai", merged.contacts[1].source)
        // 林芝夏 这轮没被生成，但只增不删：联系人和它的单聊都原样保留。
        assertEquals(listOf("c1", "c2", "g1"), merged.chats.map { it.id })
    }

    @Test fun `a later generation adds the contacts it newly sees without dropping the old ones`() {
        // Keyword-triggered world books reveal the cast gradually: the phone starts with one
        // contact, the story moves on and the second generation only names the new character.
        val current = WechatData(
            contacts = listOf(ai("wxa-林芝夏", "林芝夏")),
            chats = listOf(WxChat(id = "c1", type = WX_CHAT_SINGLE, contactId = "wxa-林芝夏")),
        )
        val merged = WechatContactMerge.mergeAiContacts(current, listOf(ai("wxa-江棠", "江棠")))

        assertEquals(listOf("wxa-林芝夏", "wxa-江棠"), merged.contacts.map { it.id })
        assertEquals(listOf("c1"), merged.chats.map { it.id })
    }

    @Test fun `manual contacts win by name and blank names are dropped`() {
        val current = WechatData(contacts = listOf(manual("wxc-1", "林芝夏")))
        val merged = WechatContactMerge.mergeAiContacts(
            current,
            listOf(ai("wxa-林芝夏", "林芝夏"), ai("wxa- ", "  "), ai("wxa-江棠", "江棠")),
        )
        assertEquals(listOf("wxc-1", "wxa-江棠"), merged.contacts.map { it.id })
    }

    @Test fun `an empty generation changes nothing`() {
        val current = WechatData(contacts = listOf(manual("wxc-1", "Lin"), ai("wxa-江棠", "江棠")))
        val merged = WechatContactMerge.mergeAiContacts(current, emptyList())
        assertEquals(listOf("wxc-1", "wxa-江棠"), merged.contacts.map { it.id })
    }

    @Test fun `an ai contact is identified by its nickname unless that is the user's own id`() {
        assertEquals("林芝夏", WechatContactMerge.aiContactId(" 林芝夏 "))
        // `me` marks the user's own bubbles; a contact must never share it.
        assertEquals("wxa-me", WechatContactMerge.aiContactId("me"))

        val current = WechatData(
            contacts = listOf(ai("江棠", "江棠")),
            chats = listOf(WxChat(id = "c2", type = WX_CHAT_SINGLE, contactId = "江棠")),
        )
        val merged = WechatContactMerge.mergeAiContacts(
            current,
            listOf(ai(WechatContactMerge.aiContactId("江棠"), "江棠")),
        )
        assertEquals(listOf("江棠"), merged.contacts.map { it.id })
        assertEquals(listOf("c2"), merged.chats.map { it.id })
    }

    @Test fun `generated contacts link matching world book nearby archives`() {
        val ref = WxWorldBookRef(bookId = "book1", entryId = "e3")
        val worldBookPerson = WxNearbyPerson(
            id = "n1",
            name = "陈默",
            source = "worldbook",
            worldBookRef = ref,
            moments = listOf(WxMomentPost(id = "m1", no = 1, contactId = "", text = "最后一场雨")),
        )
        val randomPerson = WxNearbyPerson(id = "n2", name = "周野", source = "generated")
        val current = WechatData(nearbyPeople = listOf(worldBookPerson, randomPerson))
        val merged = WechatContactMerge.mergeAiContacts(
            current,
            listOf(ai("陈默", "陈默"), ai("周野", "周野")),
        )
        val linked = merged.nearbyPeople.first { it.id == "n1" }
        assertEquals("陈默", linked.promotedContactId)
        assertTrue(linked.interacted)
        assertTrue(linked.persisted)
        assertTrue(linked.moments.isEmpty())
        assertEquals(listOf("陈默"), merged.moments.map { it.contactId })
        assertEquals(ref, merged.contacts.first { it.id == "陈默" }.worldBookRef)
        // 非世界书来源的同名附近记录不自动关联。
        assertEquals(null, merged.nearbyPeople.first { it.id == "n2" }.promotedContactId)
    }

    @Test fun `append keeps every existing contact untouched and only adds unseen names`() {
        val old = ai("wxa-江棠", "江棠", persona = "旧人设").copy(avatarPath = "user/avatars/jt.png")
        val current = WechatData(contacts = listOf(old, manual("wxc-1", "林芝夏")))
        val appended = WechatContactMerge.appendNewContacts(
            current,
            listOf(
                ai("wxa-江棠", "江棠", persona = "新人设"),
                ai("wxa-林芝夏", "林芝夏", persona = "和手动联系人同名"),
                ai("wxa-陈阳", "陈阳", persona = "新来的"),
                ai("wxa-陈阳", "陈阳", persona = "生成结果内重复"),
                ai("wxa- ", " ", persona = "空名"),
            ),
        )
        assertEquals(listOf("wxa-江棠", "wxc-1", "wxa-陈阳"), appended.contacts.map { it.id })
        assertEquals("旧人设", appended.contacts[0].persona)
        assertEquals("user/avatars/jt.png", appended.contacts[0].avatarPath)
        assertEquals("新来的", appended.contacts[2].persona)
    }

    @Test fun `replace all clears every contact chat moment and relationship`() {
        val current = WechatData(
            contacts = listOf(manual("wxc-1", "Lin"), ai("wxa-江棠", "江棠")),
            chats = listOf(
                WxChat(id = "c1", type = WX_CHAT_SINGLE, contactId = "wxc-1"),
                WxChat(id = "c2", type = WX_CHAT_SINGLE, contactId = "wxa-江棠"),
                WxChat(id = "g1", type = WX_CHAT_GROUP, groupName = "群", memberIds = listOf("wxc-1", "wxa-江棠")),
            ),
            moments = listOf(WxMomentPost(id = "p1", no = 1, contactId = "wxa-江棠", text = "动态")),
            relationships = mapOf("wxa-江棠" to WxRelationship(contactId = "wxa-江棠")),
        )
        val replaced = WechatContactMerge.replaceAllContacts(
            current,
            listOf(ai("wxa-新人", "新人", persona = "新人设"), ai("wxa-新人", "新人")),
        )
        assertEquals(listOf("wxa-新人"), replaced.contacts.map { it.id })
        assertEquals(listOf("g1"), replaced.chats.map { it.id })
        assertTrue(replaced.moments.isEmpty())
        assertTrue(replaced.relationships.isEmpty())
    }

    @Test fun `linking a person copies its profile onto the contact`() {
        // 统一档案（§2.6）：手动关联时附近档案有内容就写回 contact.profile，
        // 头像生成 / 关系提示词等直接读 contact.profile 的入口不再拿旧档；档案为空保留原值。
        val nearbyProfile = WxNearbyProfile(signature = "夜班护士", relationToMe = "旧识", bio = "医院走廊认识")
        val oldProfile = WxNearbyProfile(signature = "老签名")
        val person = WxNearbyPerson(
            id = "n1", name = "陈默", source = "worldbook", profile = nearbyProfile,
            avatarPath = "user/avatars/av-n1.png", avatarOriginalPath = "user/avatars/avai-n1.png",
        )
        val base = WechatData(
            contacts = listOf(
                ai("wxa-陈默", "陈默").copy(
                    profile = oldProfile,
                    avatarOriginalPath = "user/avatars/avai-old.png",
                ),
            ),
            nearbyPeople = listOf(person),
        )
        val linked = WechatContactMerge.linkPersonToContact(base, "n1", "wxa-陈默")
        assertEquals(nearbyProfile, linked.contacts.single().profile)
        // 头像原图跟裁剪图一起沿用附近档案的（档案点开看大图用）。
        assertEquals("user/avatars/avai-n1.png", linked.contacts.single().avatarOriginalPath)
        // person 档案为空（第 2 类旧档等）：联系人原有 profile 原样保留。
        val blankPerson = person.copy(profile = WxNearbyProfile(), avatarPath = null, avatarOriginalPath = "")
        val kept = WechatContactMerge.linkPersonToContact(
            base.copy(nearbyPeople = listOf(blankPerson)), "n1", "wxa-陈默",
        )
        assertEquals(oldProfile, kept.contacts.single().profile)
        assertEquals("user/avatars/avai-old.png", kept.contacts.single().avatarOriginalPath)
        // 旧档 person 只有裁剪图、没有原图：不能把联系人上一张头像的原图配过来。
        val oldPerson = person.copy(avatarPath = "user/avatars/av-oldperson.png", avatarOriginalPath = "")
        val mismatched = WechatContactMerge.linkPersonToContact(
            base.copy(nearbyPeople = listOf(oldPerson)), "n1", "wxa-陈默",
        )
        assertEquals("user/avatars/av-oldperson.png", mismatched.contacts.single().avatarPath)
        assertEquals("", mismatched.contacts.single().avatarOriginalPath)
    }

    @Test fun `auto link copies the nearby profile onto the same-name contact`() {
        // 同名自动关联（linkWorldBookNearbyArchives）同样把附近档案写回联系人，且幂等。
        val nearbyProfile = WxNearbyProfile(signature = "画室老板", identity = "自由画家")
        val person = WxNearbyPerson(
            id = "n1",
            name = "陈默",
            source = "worldbook",
            worldBookRef = WxWorldBookRef(bookId = "book1", entryId = "e3"),
            profile = nearbyProfile,
            avatarPath = "user/avatars/av-n1.png",
            avatarOriginalPath = "user/avatars/avai-n1.png",
        )
        val base = WechatData(nearbyPeople = listOf(person))
        val merged = WechatContactMerge.appendNewContacts(base, listOf(ai("wxa-陈默", "陈默")))
        assertEquals(nearbyProfile, merged.contacts.single().profile)
        assertEquals("user/avatars/av-n1.png", merged.contacts.single().avatarPath)
        assertEquals("user/avatars/avai-n1.png", merged.contacts.single().avatarOriginalPath)
        // 幂等：重跑一遍不再变化。
        assertEquals(merged, WechatContactMerge.linkWorldBookNearbyArchives(merged))
    }

    // ------------------------------------------------------------------
    // 2026-12-28：删联系人 → 附近档案解绑、共用头像保留
    // ------------------------------------------------------------------

    @Test fun `deleting a contact unlinks the nearby archive and keeps a shared avatar`() {
        val avatar = "user/avatars/a.png"
        val original = "user/avatars/a-orig.png"
        val contact = ai("n1", "江棠").copy(avatarPath = avatar, avatarOriginalPath = original)
        val person = WxNearbyPerson(
            id = "n1", name = "江棠", source = "generated",
            avatarPath = avatar, avatarOriginalPath = original,
            promotedContactId = "n1", greetedMe = true, greetedByMe = true,
            interacted = true, persisted = true,
        )
        val data = WechatData(
            contacts = listOf(contact),
            chats = listOf(
                WxChat(
                    id = "c1", type = WX_CHAT_SINGLE, contactId = "n1",
                    messages = listOf(WxMessage(id = "m1", senderId = WX_ME, type = WX_MSG_TEXT, text = "在吗")),
                ),
            ),
            nearbyPeople = listOf(person),
            map = WxMapData(
                id = "map-1",
                places = listOf(WxPlace(id = "p-home", name = "家")),
                contactDefaults = mapOf("n1" to WxContactPlaces(home = "家")),
            ),
        )
        val removal = WechatContactMerge.removeContact(data, "n1")
        assertTrue(removal.data.contacts.isEmpty())
        assertTrue(removal.data.chats.isEmpty())
        val kept = removal.data.nearbyPeople.single()
        assertNull(kept.promotedContactId)
        assertFalse(kept.greetedMe)
        assertFalse(kept.greetedByMe)
        assertEquals(avatar, kept.avatarPath)
        assertEquals(original, kept.avatarOriginalPath)
        // 共用头像仍被附近档案引用 → 文件不删（否则附近页头像悬空）。
        assertTrue(removal.avatarPathsToDelete.isEmpty())
        // 已不存在联系人的 contactDefaults 孤儿条目一起清掉。
        assertTrue(removal.data.map?.contactDefaults?.isEmpty() == true)
    }

    @Test fun `deleting a contact deletes only avatars nothing else references`() {
        val contact = ai("c2", "林夏").copy(avatarPath = "user/avatars/c.png")
        val person = WxNearbyPerson(id = "n2", name = "路人", avatarPath = "user/avatars/p.png")
        val removal = WechatContactMerge.removeContact(
            WechatData(contacts = listOf(contact), nearbyPeople = listOf(person)),
            "c2",
        )
        assertEquals(listOf("user/avatars/c.png"), removal.avatarPathsToDelete)
        assertEquals("user/avatars/p.png", removal.data.nearbyPeople.single().avatarPath)
    }

    @Test fun `detach missing contacts heals dangling links only`() {
        val linked = WxNearbyPerson(id = "n1", name = "A", promotedContactId = "c1")
        val dangling = WxNearbyPerson(
            id = "n2", name = "B", promotedContactId = "gone",
            greetedMe = true, greetedByMe = true,
        )
        val data = WechatData(
            contacts = listOf(manual("c1", "A")),
            nearbyPeople = listOf(linked, dangling),
            map = WxMapData(
                id = "map-1",
                contactDefaults = mapOf("gone" to WxContactPlaces(home = "家")),
            ),
        )
        val healed = WechatContactMerge.detachMissingContacts(data)
        assertEquals("c1", healed.nearbyPeople.first().promotedContactId)
        assertNull(healed.nearbyPeople.last().promotedContactId)
        assertFalse(healed.nearbyPeople.last().greetedMe)
        assertFalse(healed.nearbyPeople.last().greetedByMe)
        assertTrue(healed.map?.contactDefaults?.isEmpty() == true)
        // 幂等：已治好再跑不再变化。
        assertEquals(healed, WechatContactMerge.detachMissingContacts(healed))
    }
}
