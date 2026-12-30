package app.tellev.feature.wechat.nearby

import app.tellev.core.wechat.NearbyChatStore
import app.tellev.core.wechat.WX_CHAT_SINGLE
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WxChat
import app.tellev.core.wechat.WxMessage
import app.tellev.core.wechat.WX_ME
import app.tellev.core.wechat.WxNearbyChatMeta
import app.tellev.core.wechat.WxNearbyPerson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 附近页分类过滤（V5 §3.1 → 2026-12-27 改版、2026-12-28 加「待回复」分类）：计数与归属都是
 * 现算的纯函数——新生成 / 聊过（user 回过）/ 新招呼（对方打过、user 没回过且**还没看过**）/
 * 待回复（看过没回）/ 已转正；「聊过」chip 的红点口径 = 聊过的人有新消息（未读口径，转正读正式私聊）。
 */
class NearbyCategoryFilterTest {

    private fun person(
        id: String,
        isNew: Boolean = false,
        greetedByMe: Boolean = false,
        greetedMe: Boolean = false,
        promotedContactId: String? = null,
        moodSegment: String = "",
        region: String = "",
    ): WxNearbyPerson = WxNearbyPerson(
        id = id,
        name = "人$id",
        gender = "女",
        isNew = isNew,
        greetedByMe = greetedByMe,
        greetedMe = greetedMe,
        promotedContactId = promotedContactId,
        moodSegment = moodSegment,
        region = region,
    )

    /** 一条对方发来的临时会话消息（readMessageCount=0 → 未读 1）。 */
    private fun chat(personId: String, knockSeen: Boolean): WxChat = WxChat(
        id = "wxc-$personId",
        type = WX_CHAT_SINGLE,
        contactId = personId,
        nearbyPersonId = personId,
        nearbyMeta = WxNearbyChatMeta(knockSeen = knockSeen, readMessageCount = 0),
        messages = listOf(WxMessage(id = "m1", senderId = personId, text = "在吗", createdAtMillis = 1L)),
        unread = 1,
    )

    /** 进过临时会话看过（markKnockSeen 效果）：敲门已看、消息全部算已读。 */
    private fun viewed(base: WxChat): WxChat = base.copy(
        nearbyMeta = base.nearbyMeta?.copy(knockSeen = true, readMessageCount = base.messages.size),
        unread = 0,
    )

    /** 给打招呼会话追加一条我发的消息（回复落库的形状）。 */
    private fun withReply(base: WxChat): WxChat = base.copy(
        messages = base.messages + WxMessage(id = "m2", senderId = WX_ME, text = "你好", createdAtMillis = 2L),
        nearbyMeta = base.nearbyMeta?.copy(readMessageCount = base.messages.size),
    )

    @Test
    fun `counts follow the whole list`() {
        val data = WechatData(
            nearbyPeople = listOf(
                person("a", isNew = true),
                person("b", greetedByMe = true),
                person("c", greetedMe = true),
                person("d", promotedContactId = "c1"),
                person("e", greetedMe = true),
            ),
            // c：敲过门没看过 → 新招呼（真实档里 greetedMe 必带敲门会话）；
            // e：看过没回 → 待回复（2026-12-28 起是独立分类）。
            chats = listOf(
                withReply(chat("b", knockSeen = true)),
                chat("c", knockSeen = false),
                viewed(chat("e", knockSeen = true)),
            ),
        )
        val counts = nearbyCategoryCounts(data, data.nearbyPeople)
        assertEquals(1, counts[NEARBY_CAT_NEW])
        // b：对方来过一条、我回过 → 聊过；c：打过招呼但没回 → 新招呼；e：看过没回 → 待回复。
        assertEquals(1, counts[NEARBY_CAT_CHATTED])
        assertEquals(1, counts[NEARBY_CAT_NEW_GREETING])
        assertEquals(1, counts[NEARBY_CAT_AWAITING])
        assertEquals(1, counts[NEARBY_CAT_PROMOTED])
    }

    @Test
    fun `awaiting reply is its own filter category`() {
        // 看过没回 → 待回复分类，且不再算新招呼；回过之后两个都不算。
        val viewedChat = viewed(chat("a", knockSeen = true))
        val p = person("a", greetedMe = true)
        val seen = WechatData(nearbyPeople = listOf(p), chats = listOf(viewedChat))
        assertTrue(nearbyInCategory(seen, p, NEARBY_CAT_AWAITING))
        assertFalse(nearbyInCategory(seen, p, NEARBY_CAT_NEW_GREETING))
        val replied = seen.copy(chats = listOf(withReply(viewedChat)))
        assertFalse(nearbyInCategory(replied, p, NEARBY_CAT_AWAITING))
        // 没看过的新招呼只在「新招呼」，不重复算进待回复。
        val unseen = WechatData(nearbyPeople = listOf(p), chats = listOf(chat("a", knockSeen = false)))
        assertFalse(nearbyInCategory(unseen, p, NEARBY_CAT_AWAITING))
    }

    @Test
    fun `unread covers greeting messages and unseen knocks`() {
        val data = WechatData(
            nearbyPeople = listOf(person("a"), person("b"), person("c")),
            chats = listOf(chat("a", knockSeen = true), chat("b", knockSeen = false)),
        )
        assertTrue(nearbyHasUnread(data, person("a")))
        assertTrue(nearbyHasUnread(data, person("b")))
        assertFalse(nearbyHasUnread(data, person("c")))
    }

    @Test
    fun `promoted people never show greeting unread`() {
        // 2026-12-27 修复「头像跳、发消息进去是空的」：敲门误落到已转正的人时，
        // 打招呼通道的未读对转正者一律不显示（读侧兜底，写侧 applyKnockEvents 同口径拦截）。
        val data = WechatData(
            nearbyPeople = listOf(person("a", promotedContactId = "c1")),
            chats = listOf(chat("a", knockSeen = false)),
        )
        assertFalse(nearbyHasUnread(data, person("a", promotedContactId = "c1")))
        assertEquals(0, app.tellev.core.wechat.WechatGreetingOps.unreadGreetingCount(data, "a"))
        assertFalse(nearbyIsNewGreeting(data, person("a", promotedContactId = "c1")))
    }

    @Test
    fun `viewing a greeting clears new greeting and shows awaiting reply`() {
        // 2026-12-27 用户口径：点进临时会话看过即不再算「新招呼」（与未读角标同一口径），
        // 看过后没回的挂灰色「待回复」标签；不是独立过滤分类。
        val unseen = WechatData(
            nearbyPeople = listOf(person("a", greetedMe = true)),
            chats = listOf(chat("a", knockSeen = false)),
        )
        assertTrue(nearbyIsNewGreeting(unseen, person("a", greetedMe = true)))
        assertFalse(nearbyAwaitingReply(unseen, person("a", greetedMe = true)))

        val seen = unseen.copy(chats = listOf(viewed(chat("a", knockSeen = true))))
        assertFalse(nearbyIsNewGreeting(seen, person("a", greetedMe = true)))
        assertTrue(nearbyAwaitingReply(seen, person("a", greetedMe = true)))
    }

    @Test
    fun `a fresh greeting after viewing counts as new again`() {
        // 看过之后对方又发一条（knockSeen 重新置 false、readMessageCount 停在旧条数）→ 又算新招呼。
        val seen = WechatData(
            nearbyPeople = listOf(person("a", greetedMe = true)),
            chats = listOf(viewed(chat("a", knockSeen = true))),
        )
        val again = seen.copy(
            chats = listOf(
                viewed(chat("a", knockSeen = true)).copy(
                    messages = seen.chats.single().messages +
                        WxMessage(id = "m2", senderId = "a", text = "还在吗", createdAtMillis = 3L),
                    nearbyMeta = seen.chats.single().nearbyMeta?.copy(knockSeen = false),
                ),
            ),
        )
        assertTrue(nearbyIsNewGreeting(again, person("a", greetedMe = true)))
        assertFalse(nearbyAwaitingReply(again, person("a", greetedMe = true)))
    }

    @Test
    fun `ended greeting is neither new nor awaiting reply`() {
        // 会话已结束（婉拒/拒加好友）：不再提醒回复。
        val ended = WechatData(
            nearbyPeople = listOf(person("a", greetedMe = true)),
            chats = listOf(
                viewed(chat("a", knockSeen = true)).copy(
                    nearbyMeta = viewed(chat("a", knockSeen = true)).nearbyMeta?.copy(ended = true),
                ),
            ),
        )
        assertFalse(nearbyIsNewGreeting(ended, person("a", greetedMe = true)))
        assertFalse(nearbyAwaitingReply(ended, person("a", greetedMe = true)))
    }

    @Test
    fun `chatted requires a reply from me`() {
        // 只有对方的开场白、没回过 → 新招呼，不是聊过；我回了一条 → 聊过。
        val base = WechatData(
            nearbyPeople = listOf(person("a", greetedMe = true)),
            chats = listOf(chat("a", knockSeen = true)),
        )
        assertTrue(nearbyIsNewGreeting(base, person("a", greetedMe = true)))
        assertFalse(nearbyHasReplied(base, person("a")))
        val replied = base.copy(chats = listOf(withReply(chat("a", knockSeen = true))))
        assertTrue(nearbyHasReplied(replied, person("a")))
        assertFalse(nearbyIsNewGreeting(replied, person("a", greetedMe = true)))
    }

    @Test
    fun `promoted counts as chatted once the formal chat has my message`() {
        // 转正后打招呼会话已并进正式私聊（nearbyPersonId 清空）：私聊里有我发的消息就算聊过。
        val formal = WxChat(
            id = "c1",
            type = WX_CHAT_SINGLE,
            contactId = "c1",
            messages = listOf(WxMessage(id = "f1", senderId = WX_ME, text = "嗨", createdAtMillis = 3L)),
        )
        val data = WechatData(
            nearbyPeople = listOf(person("a", promotedContactId = "c1")),
            chats = listOf(formal),
        )
        assertTrue(nearbyHasReplied(data, person("a", promotedContactId = "c1")))
        assertFalse(nearbyIsNewGreeting(data, person("a", promotedContactId = "c1")))
    }

    @Test
    fun `in category matches the chip definitions`() {
        val data = WechatData(
            nearbyPeople = listOf(person("a", isNew = true, greetedMe = true)),
            chats = listOf(chat("a", knockSeen = false)),
        )
        val p = person("a", isNew = true, greetedMe = true)
        assertTrue(nearbyInCategory(data, p, NEARBY_CAT_ALL))
        assertTrue(nearbyInCategory(data, p, NEARBY_CAT_NEW))
        assertTrue(nearbyInCategory(data, p, NEARBY_CAT_NEW_GREETING))
        assertFalse(nearbyInCategory(data, p, NEARBY_CAT_CHATTED))
        assertFalse(nearbyInCategory(data, p, NEARBY_CAT_AWAITING))
        assertFalse(nearbyInCategory(data, p, NEARBY_CAT_PROMOTED))
    }

    @Test
    fun `chatted chip dot counts only new replies from people I replied to`() {
        // 修正前用全局未读：「新招呼」的人有未读也会顶亮「聊过」红点，点进去却没人待回。
        val newGreeting = WechatData(
            nearbyPeople = listOf(person("a", greetedMe = true)),
            chats = listOf(chat("a", knockSeen = false)),
        )
        assertEquals(0, nearbyChattedNewReplyCount(newGreeting, newGreeting.nearbyPeople))

        // 聊过的人又有未读 → 计 1（新回复）。
        val newReplyChat = chat("a", knockSeen = false).copy(
            messages = listOf(
                WxMessage(id = "m1", senderId = "a", text = "在吗", createdAtMillis = 1L),
                WxMessage(id = "m2", senderId = WX_ME, text = "在", createdAtMillis = 2L),
                WxMessage(id = "m3", senderId = "a", text = "还在吗", createdAtMillis = 3L),
            ),
            nearbyMeta = WxNearbyChatMeta(knockSeen = false, readMessageCount = 2),
            unread = 1,
        )
        val replied = WechatData(
            nearbyPeople = listOf(person("a", greetedMe = true)),
            chats = listOf(newReplyChat),
        )
        assertEquals(1, nearbyChattedNewReplyCount(replied, replied.nearbyPeople))
        // 看过之后灭。
        val read = replied.copy(chats = listOf(newReplyChat.copy(
            nearbyMeta = newReplyChat.nearbyMeta?.copy(knockSeen = true, readMessageCount = 3),
            unread = 0,
        )))
        assertEquals(0, nearbyChattedNewReplyCount(read, read.nearbyPeople))

        // 已转正好友的正式私聊有未读 → 同样点亮（与卡片「N 条新回复」同源）。
        val formal = WxChat(
            id = "c1",
            type = WX_CHAT_SINGLE,
            contactId = "c1",
            unread = 1,
            messages = listOf(WxMessage(id = "f1", senderId = WX_ME, text = "嗨", createdAtMillis = 3L)),
        )
        val promoted = person("b", promotedContactId = "c1")
        val promotedData = WechatData(nearbyPeople = listOf(promoted), chats = listOf(formal))
        assertEquals(1, nearbyChattedNewReplyCount(promotedData, promotedData.nearbyPeople))
        val formalRead = promotedData.copy(chats = listOf(formal.copy(unread = 0)))
        assertEquals(0, nearbyChattedNewReplyCount(formalRead, formalRead.nearbyPeople))
    }

    @Test
    fun `tag state marks new replies for replied and promoted people`() {
        // 未转正、回过、又有未读 → 新回复 1（蓝），不是新招呼。
        val repliedChat = chat("a", knockSeen = false).copy(
            messages = listOf(
                WxMessage(id = "m1", senderId = "a", text = "在吗", createdAtMillis = 1L),
                WxMessage(id = "m2", senderId = WX_ME, text = "在", createdAtMillis = 2L),
                WxMessage(id = "m3", senderId = "a", text = "还在吗", createdAtMillis = 3L),
            ),
            nearbyMeta = WxNearbyChatMeta(knockSeen = false, readMessageCount = 2),
            unread = 1,
        )
        val repliedData = WechatData(
            nearbyPeople = listOf(person("a", greetedMe = true)),
            chats = listOf(repliedChat),
        )
        val repliedTags = wxNearbyTagState(repliedData, person("a", greetedMe = true))
        assertEquals(1, repliedTags.newReplyCount)
        assertEquals(0, repliedTags.newGreetingCount)
        assertTrue(repliedTags.hasReplied)
        assertFalse(repliedTags.awaitingReply)

        // 未回过、未看敲门 → 新招呼（红），没有新回复。
        val freshData = WechatData(
            nearbyPeople = listOf(person("b", greetedMe = true)),
            chats = listOf(chat("b", knockSeen = false)),
        )
        val freshTags = wxNearbyTagState(freshData, person("b", greetedMe = true))
        assertEquals(1, freshTags.newGreetingCount)
        assertEquals(0, freshTags.newReplyCount)
        assertFalse(freshTags.hasReplied)
    }

    @Test
    fun `tag state new reply for promoted reads the formal chat unread`() {
        // 转正后不管我在正式私聊里发没发过消息，对方再发来都不该算「招呼」。
        val formal = WxChat(id = "c1", type = WX_CHAT_SINGLE, contactId = "c1", unread = 2)
        val promoted = person("a", promotedContactId = "c1")
        val data = WechatData(nearbyPeople = listOf(promoted), chats = listOf(formal))
        val tags = wxNearbyTagState(data, promoted)
        assertTrue(tags.promoted)
        assertEquals(2, tags.newReplyCount)
        assertEquals(0, tags.newGreetingCount)
        // 已读（unread=0）不挂新回复。
        val read = data.copy(chats = listOf(formal.copy(unread = 0)))
        assertEquals(0, wxNearbyTagState(read, promoted).newReplyCount)
    }

    @Test
    fun `tag state carries awaiting reply world book and new posts`() {
        val p = person("a", greetedMe = true)
        val seen = WechatData(nearbyPeople = listOf(p), chats = listOf(viewed(chat("a", knockSeen = true))))
        val awaiting = wxNearbyTagState(seen, p)
        assertTrue(awaiting.awaitingReply)
        assertFalse(awaiting.hasReplied)

        val tagged = p.copy(
            worldBookRef = app.tellev.core.wechat.WxWorldBookRef(bookId = "b", entryId = "e"),
            changeMark = app.tellev.core.wechat.WxPersonChangeMark(newPosts = 3),
        )
        val tags = wxNearbyTagState(WechatData(nearbyPeople = listOf(tagged)), tagged)
        assertTrue(tags.worldBook)
        assertEquals(3, tags.newPosts)
    }

    @Test
    fun `keep tag suppression stops the automatic keep tag`() {
        // 手动删过「保留」（keepSuppressed）的人，换一批不会再自动补回「保留」。
        val kept = setOf("a")
        assertEquals(emptySet<String>(), nearbyRefreshAutoKeepTags(listOf(person("a").copy(keepSuppressed = true)), kept))
        assertEquals(setOf("a"), nearbyRefreshAutoKeepTags(listOf(person("a")), kept))
        // 已经聊过的人本就不自动打标签。
        assertEquals(emptySet<String>(), nearbyRefreshAutoKeepTags(listOf(person("a").copy(interacted = true)), kept))
    }

    @Test
    fun `tag state carries the keep tag for the status row`() {
        val kept = person("a").copy(tags = listOf(WX_NEARBY_KEEP_TAG, "同事"))
        val tags = wxNearbyTagState(WechatData(nearbyPeople = listOf(kept)), kept)
        assertTrue(tags.keep)
        val plain = person("b").copy(tags = listOf("同事"))
        assertFalse(wxNearbyTagState(WechatData(nearbyPeople = listOf(plain)), plain).keep)
    }

    @Test
    fun `mood refresh targets are always full local minus exclusions`() {
        val old = person("old", promotedContactId = "c1")
        val fresh = person("fresh", isNew = true)
        // 旧段人也照进名单（AI 全权化：不再按 moodSegment 过滤，变不变交给 AI）。
        val stale = person("stale", moodSegment = "20261222#afternoon")
        val fog = person("fog", region = "青云宗")
        val data = WechatData(nearbyPeople = listOf(old, fresh, stale, fog))
        // 排除名单直接不进请求；转正者 / 旧段人都在，雾团人不在。
        val excluded = nearbyMoodRefreshTargets(data, excludePersonIds = setOf("fresh"))
        assertEquals(listOf("old", "stale"), excluded.map { it.id })
        // 不带排除名单：全量本地人都在。
        val all = nearbyMoodRefreshTargets(data)
        assertEquals(listOf("old", "fresh", "stale"), all.map { it.id })
    }
}
