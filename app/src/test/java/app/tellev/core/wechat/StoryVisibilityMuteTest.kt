package app.tellev.core.wechat

import app.tellev.core.model.ChatMessage
import app.tellev.core.model.ChatSession
import app.tellev.core.model.MessageRole
import app.tellev.core.model.TELLEV_BRANCH_META_KEY
import app.tellev.core.model.TELLEV_ORIGIN_KEY
import app.tellev.core.model.TELLEV_ORIGIN_WECHAT_BRANCH
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 正文注入的两条新口径（2026-12-27）：
 *  1. 可见性：未转正的陌生人临时私聊不进正文（转正后整段历史一起进）；群聊只有成员里
 *     至少一个正式联系人（含转正者、含拉黑联系人）才进正文，全陌生人活动群整群不露面。
 *  2. 分支静音：未合并分支的主角，从分支创建时刻起的新聊天不进正文；合并后恢复。
 */
class StoryVisibilityMuteTest {

    private val base = 1_700_000_000_000L

    private fun contact(id: String, name: String, blocked: Boolean = false) =
        WxContact(id = id, nickname = name, blocked = blocked)

    private fun line(id: String, senderId: String, text: String, at: Long) =
        WxMessage(id = id, senderId = senderId, text = text, createdAtMillis = at)

    private fun single(
        id: String,
        contactId: String,
        messages: List<WxMessage> = emptyList(),
        nearbyPersonId: String = "",
    ) = WxChat(
        id = id,
        type = WX_CHAT_SINGLE,
        contactId = contactId,
        nearbyPersonId = nearbyPersonId,
        messages = messages,
    )

    private fun group(
        id: String,
        name: String,
        members: List<String>,
        messages: List<WxMessage> = emptyList(),
    ) = WxChat(id = id, type = WX_CHAT_GROUP, groupName = name, memberIds = members, messages = messages)

    private fun phone(
        contacts: List<WxContact> = emptyList(),
        nearbyPeople: List<WxNearbyPerson> = emptyList(),
        chats: List<WxChat> = emptyList(),
    ) = WechatData(
        userInfo = WxUserInfo(nickname = "我"),
        contacts = contacts,
        nearbyPeople = nearbyPeople,
        chats = chats,
        nowMillis = base + 10_000_000L,
    )

    // ------------------------------------------------------------------
    // 1) 可见性
    // ------------------------------------------------------------------

    @Test fun `unpromoted stranger temp chat is not injected into the story`() {
        val d = phone(
            contacts = listOf(contact("c1", "林夏")),
            nearbyPeople = listOf(WxNearbyPerson(id = "n1", name = "苏清")),
            chats = listOf(
                single("c1", "c1", listOf(line("m1", "c1", "林夏的消息", base))),
                single("n1", "n1", listOf(line("m2", "n1", "陌生人的秘密", base)), nearbyPersonId = "n1"),
            ),
        )
        val chats = WechatPromptKit.storyChats(d, 200)
        assertTrue(chats.contains("林夏的消息"))
        assertFalse(chats.contains("陌生人的秘密"))
        assertFalse(chats.contains("苏清"))
        // 状态块（wxStatus）同口径。
        val status = WechatPromptKit.storyStatusBlock(d, 200)
        assertFalse(status.contains("陌生人的秘密"))
    }

    @Test fun `promoted stranger chat enters the story with its whole history`() {
        // 转正（promoteToContact）：id 沿用 person.id，清 nearbyPersonId，会话变正式私聊。
        val promoted = phone(
            contacts = listOf(contact("n1", "苏清")),
            nearbyPeople = listOf(WxNearbyPerson(id = "n1", name = "苏清", promotedContactId = "n1")),
            chats = listOf(
                single("n1", "n1", listOf(line("m1", "n1", "转正前的旧消息", base))),
            ),
        )
        val out = WechatPromptKit.storyChats(promoted, 200)
        // 转正前那截临时聊天也一起进正文（2026-12-27 拍板）。
        assertTrue(out.contains("苏清"))
        assertTrue(out.contains("转正前的旧消息"))
    }

    @Test fun `all-stranger activity group is hidden from the story entirely`() {
        val d = phone(
            contacts = listOf(contact("c1", "林夏")),
            nearbyPeople = listOf(WxNearbyPerson(id = "n1", name = "苏清")),
            chats = listOf(
                single("c1", "c1", listOf(line("m1", "c1", "林夏的消息", base))),
                group("g-strangers", "夜谈会", listOf("n1"), listOf(line("m2", "n1", "全陌生人群聊内容", base))),
            ),
        )
        val chats = WechatPromptKit.storyChats(d, 200)
        assertFalse(chats.contains("全陌生人群聊内容"))
        assertFalse(chats.contains("夜谈会"))
        // 群名单也不该把群名和陌生人名字露给正文。
        val groups = WechatPromptKit.storyGroups(d)
        assertFalse(groups.contains("夜谈会"))
        assertFalse(groups.contains("苏清"))
    }

    @Test fun `group with one formal contact is injected whole`() {
        val d = phone(
            contacts = listOf(contact("c1", "林夏")),
            nearbyPeople = listOf(WxNearbyPerson(id = "n2", name = "陌生人甲")),
            chats = listOf(
                group(
                    "g1", "夜谈会", listOf("c1", "n2"),
                    listOf(
                        line("m1", "n2", "陌生人甲在群里说话", base),
                        line("m2", "c1", "林夏在群里说话", base + 1),
                    ),
                ),
            ),
        )
        val chats = WechatPromptKit.storyChats(d, 200)
        assertTrue(chats.contains("夜谈会"))
        assertTrue(chats.contains("陌生人甲在群里说话"))
        assertTrue(chats.contains("林夏在群里说话"))
        val groups = WechatPromptKit.storyGroups(d)
        assertTrue(groups.contains("夜谈会"))
        assertTrue(groups.contains("林夏"))
    }

    @Test fun `blocked contact still counts as a formal member`() {
        // 2026-12-27 用户拍板：拉黑也算正式联系人（不进正文怎么知道这人被拉黑了）。
        val d = phone(
            contacts = listOf(contact("c1", "被拉黑的", blocked = true)),
            chats = listOf(
                group("g1", "夜谈会", listOf("c1"), listOf(line("m1", "c1", "拉黑的人在群里说话", base))),
            ),
        )
        val chats = WechatPromptKit.storyChats(d, 200)
        assertTrue(chats.contains("夜谈会"))
        assertTrue(chats.contains("拉黑的人在群里说话"))
    }

    @Test fun `same-name promoted member with a different contact id counts too`() {
        // 同名合并转正：群 memberIds 里是 personId，联系人 id 不同 —— 靠 promotedContactId 认。
        val d = phone(
            contacts = listOf(contact("c-existing", "苏清")),
            nearbyPeople = listOf(WxNearbyPerson(id = "n1", name = "苏清", promotedContactId = "c-existing")),
            chats = listOf(
                group("g1", "夜谈会", listOf("n1"), listOf(line("m1", "n1", "群里说话", base))),
            ),
        )
        val chats = WechatPromptKit.storyChats(d, 200)
        assertTrue(chats.contains("夜谈会"))
        assertTrue(chats.contains("群里说话"))
    }

    @Test fun `a phone holding only an all-stranger group tells the story nothing`() {
        // 守卫同口径：只有全陌生人活动群的手机对正文来说等于「没人」→ 不注入状态块。
        val d = phone(
            nearbyPeople = listOf(WxNearbyPerson(id = "n1", name = "苏清")),
            chats = listOf(group("g1", "夜谈会", listOf("n1"), listOf(line("m1", "n1", "说话", base)))),
        )
        assertTrue(WechatPromptKit.storyGroups(d).isEmpty())
        assertNull(WechatPromptKit.storyEntryContent("规则", d, 200))
    }

    // ------------------------------------------------------------------
    // 2) 分支静音（只静音分支创建时刻之后的消息）
    // ------------------------------------------------------------------

    private fun muteOf(kind: String, id: String, cutoff: Long) = WxStoryBranchMute(kind, id, cutoff)

    @Test fun `unmerged branch mutes only messages created at or after the branch start`() {
        val d = phone(
            contacts = listOf(contact("c1", "林夏")),
            chats = listOf(
                single(
                    "c1", "c1",
                    listOf(
                        line("m1", "c1", "起点前的旧消息", base - 1),
                        line("m2", "c1", "起点时刻的消息", base),
                        line("m3", "c1", "起点后的新消息", base + 1),
                    ),
                ),
            ),
        )
        val mutes = listOf(muteOf(WX_BRANCH_PROTAGONIST_CONTACT, "c1", base))
        val out = WechatPromptKit.storyChats(d, 200, branchMutes = mutes)
        assertTrue(out.contains("起点前的旧消息"))
        assertFalse(out.contains("起点时刻的消息"))
        assertFalse(out.contains("起点后的新消息"))
        // 不带静音（=合并完）时整段恢复。
        val restored = WechatPromptKit.storyChats(d, 200)
        assertTrue(restored.contains("起点后的新消息"))
    }

    @Test fun `mute only hits the protagonist window`() {
        val d = phone(
            contacts = listOf(contact("c1", "林夏"), contact("c2", "江棠")),
            chats = listOf(
                single("c1", "c1", listOf(line("m1", "c1", "林夏起点后", base + 1))),
                single("c2", "c2", listOf(line("m2", "c2", "江棠起点后", base + 1))),
            ),
        )
        val out = WechatPromptKit.storyChats(d, 200, branchMutes = listOf(muteOf(WX_BRANCH_PROTAGONIST_CONTACT, "c1", base)))
        assertFalse(out.contains("林夏起点后"))
        assertTrue(out.contains("江棠起点后"))
    }

    @Test fun `group branch mutes the group window by chat id`() {
        val d = phone(
            contacts = listOf(contact("c1", "林夏")),
            chats = listOf(
                group(
                    "g1", "夜谈会", listOf("c1"),
                    listOf(
                        line("m1", "c1", "群起点前", base - 1),
                        line("m2", "c1", "群起点后", base + 5),
                    ),
                ),
            ),
        )
        val out = WechatPromptKit.storyChats(
            d, 200, branchMutes = listOf(muteOf(WX_BRANCH_PROTAGONIST_GROUP, "g1", base)),
        )
        assertTrue(out.contains("群起点前"))
        assertFalse(out.contains("群起点后"))
    }

    @Test fun `several mutes on one window keep the earliest cutoff`() {
        val d = phone(
            contacts = listOf(contact("c1", "林夏")),
            chats = listOf(
                single(
                    "c1", "c1",
                    listOf(
                        line("m1", "c1", "很早的消息", base - 10),
                        line("m2", "c1", "第一次分支之后", base + 1),
                    ),
                ),
            ),
        )
        val out = WechatPromptKit.storyChats(
            d, 200,
            branchMutes = listOf(
                muteOf(WX_BRANCH_PROTAGONIST_CONTACT, "c1", base + 100),
                muteOf(WX_BRANCH_PROTAGONIST_CONTACT, "c1", base),
            ),
        )
        assertTrue(out.contains("很早的消息"))
        assertFalse(out.contains("第一次分支之后"))
    }

    @Test fun `a nearby branch mutes the temp chat and its promoted main chat`() {
        // 临时会话窗口（nearbyPersonId 命中）+ 转正后的正式私聊窗口（contactId 命中）都认。
        val temp = phone(
            nearbyPeople = listOf(WxNearbyPerson(id = "n1", name = "苏清")),
            chats = listOf(
                single("n1", "n1", listOf(line("m1", "n1", "临时会话新消息", base + 1)), nearbyPersonId = "n1"),
            ),
        )
        val mutes = listOf(muteOf(WX_BRANCH_PROTAGONIST_NEARBY, "n1", base))
        // 默认可见性已把未转正临时会话挡掉；但即便传入同一个窗口（规则层）也按静音裁掉。
        assertTrue(WechatPromptKit.isStoryVisibleChat(temp, temp.chats.first()).not())
        val promoted = phone(
            contacts = listOf(contact("n1", "苏清")),
            nearbyPeople = listOf(WxNearbyPerson(id = "n1", name = "苏清", promotedContactId = "n1")),
            chats = listOf(
                single("n1", "n1", listOf(line("m1", "n1", "转入正式私聊后的消息", base + 1))),
            ),
        )
        val out = WechatPromptKit.storyChats(promoted, 200, branchMutes = mutes)
        assertFalse(out.contains("转入正式私聊后的消息"))
    }

    @Test fun `a nearby branch still mutes the chat after a same-name contact link`() {
        // 同名合并转正：会话改挂既有联系人 id（≠ personId），静音匹配靠 promotedContactId 认人。
        val d = phone(
            contacts = listOf(contact("c-existing", "苏清")),
            nearbyPeople = listOf(WxNearbyPerson(id = "n1", name = "苏清", promotedContactId = "c-existing")),
            chats = listOf(
                single("c-existing", "c-existing", listOf(line("m1", "c-existing", "关联后的新消息", base + 1))),
            ),
        )
        val out = WechatPromptKit.storyChats(
            d, 200, branchMutes = listOf(muteOf(WX_BRANCH_PROTAGONIST_NEARBY, "n1", base)),
        )
        assertFalse(out.contains("关联后的新消息"))
    }

    @Test fun `a zero cutoff is ignored`() {
        val d = phone(
            contacts = listOf(contact("c1", "林夏")),
            chats = listOf(single("c1", "c1", listOf(line("m1", "c1", "照常注入", base)))),
        )
        val out = WechatPromptKit.storyChats(
            d, 200, branchMutes = listOf(muteOf(WX_BRANCH_PROTAGONIST_CONTACT, "c1", 0L)),
        )
        assertTrue(out.contains("照常注入"))
    }

    // ------------------------------------------------------------------
    // 3) 分支状态投影（横幅 / 微信菜单状态用）
    // ------------------------------------------------------------------

    private fun branchSession(meta: WxBranchMeta, messageCount: Int): ChatSession = ChatSession(
        id = "branch-1",
        title = "剧情分支 · 林夏",
        characterId = "char-1",
        groupId = null,
        messages = (0 until messageCount).map { i ->
            ChatMessage(
                id = "m$i", role = MessageRole.Character, name = "林", content = "楼$i", createdAtMillis = base + i,
            )
        },
        metadata = buildJsonObject {
            put(TELLEV_ORIGIN_KEY, JsonPrimitive(TELLEV_ORIGIN_WECHAT_BRANCH))
            put(TELLEV_BRANCH_META_KEY, encodeBranchMeta(meta))
        },
    )

    @Test fun `fresh branch with no self floors counts as unmerged`() {
        // 锚点 1 → 前缀 2 楼；刚建、还没生成楼层：同样算未合并（聊天从创建起静音）。
        val session = branchSession(WxBranchMeta(anchorIndex = 1, protagonistName = "林夏"), messageCount = 2)
        val status = session.wechatBranchStatus()!!
        assertEquals(0, status.unmergedFloors)
        assertTrue(status.unmerged)
        assertEquals("林夏", status.name)
    }

    @Test fun `fully merged branch stops being unmerged`() {
        val meta = WxBranchMeta(
            anchorIndex = 1,
            mergedUpToFloor = 3,
            mergeHistory = listOf(WxBranchMergeRecord(fromFloor = 2, toFloor = 3)),
        )
        val session = branchSession(meta, messageCount = 4)
        val status = session.wechatBranchStatus()!!
        assertEquals(0, status.unmergedFloors)
        assertFalse(status.unmerged)
    }

    @Test fun `new floors after a merge make it unmerged again`() {
        val meta = WxBranchMeta(
            anchorIndex = 1,
            mergedUpToFloor = 3,
            mergeHistory = listOf(WxBranchMergeRecord(fromFloor = 2, toFloor = 3)),
        )
        val session = branchSession(meta, messageCount = 5)
        val status = session.wechatBranchStatus()!!
        assertEquals(1, status.unmergedFloors)
        assertTrue(status.unmerged)
    }
}