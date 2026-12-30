package app.tellev.core.wechat

import app.tellev.core.model.ChatMessage
import app.tellev.core.model.ChatSession
import app.tellev.core.model.MessageRole
import app.tellev.core.model.TELLEV_BRANCH_META_KEY
import app.tellev.core.model.TELLEV_ORIGIN_KEY
import app.tellev.core.model.TELLEV_ORIGIN_WECHAT_BRANCH
import app.tellev.core.storage.FileStDataStore
import app.tellev.core.storage.StDirectoryLayout
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class WechatStoryBranchTest {

    private lateinit var tempDir: Path
    private lateinit var layout: StDirectoryLayout
    private lateinit var store: FileStDataStore

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("tellev-branch-test-")
        layout = StDirectoryLayout.fromRoot(tempDir)
        store = FileStDataStore(layout)
        runBlocking { store.bootstrap() }
    }

    @After
    fun tearDown() {
        tempDir.toFile().deleteRecursively()
    }

    private fun msg(id: String, role: MessageRole, content: String, createdAt: Long = 100L) =
        ChatMessage(id = id, role = role, name = if (role == MessageRole.User) "我" else "林雨", content = content, createdAtMillis = createdAt)

    private fun baseSession(): ChatSession = ChatSession(
        id = "base-sess",
        title = "主线",
        characterId = "char-1",
        groupId = null,
        messages = listOf(
            msg("m0", MessageRole.Character, "开场白"),
            msg("m1", MessageRole.User, "<content>第一句</content><think>想法</think>"),
            msg("m2", MessageRole.Character, "第二楼正文"),
        ),
        metadata = kotlinx.serialization.json.buildJsonObject {
            put("world_info", kotlinx.serialization.json.JsonPrimitive("主世界书"))
        },
        rawHeader = kotlinx.serialization.json.buildJsonObject {
            put("user_name", kotlinx.serialization.json.JsonPrimitive("我"))
            put("character_name", kotlinx.serialization.json.JsonPrimitive("林雨"))
        },
    )

    private fun sampleData(now: Long): WechatData = WechatData(
        userInfo = WxUserInfo(nickname = "我"),
        contacts = listOf(
            WxContact(
                id = "c1",
                nickname = "林雨",
                profile = WxNearbyProfile(
                    identity = "咖啡店老板",
                    hidden = WxNearbyHidden(secret = "其实是作家"),
                ),
            ),
        ),
        chats = listOf(
            WxChat(
                id = "chat-c1",
                type = WX_CHAT_SINGLE,
                contactId = "c1",
                messages = listOf(
                    WxMessage(id = "w1", senderId = "c1", text = "很旧的记录", createdAtMillis = now - 10L * 86_400_000L),
                    WxMessage(id = "w2", senderId = WX_ME, text = "最近一句", createdAtMillis = now - 86_400_000L),
                    WxMessage(id = "w3", senderId = "c1", text = "刚才那句", createdAtMillis = now - 60_000L),
                ),
            ),
            WxChat(
                id = "nearby-chat",
                type = WX_CHAT_SINGLE,
                contactId = "wxn-1",
                nearbyPersonId = "wxn-1",
                messages = listOf(
                    WxMessage(id = "n1", senderId = "wxn-1", text = "陌生人最近的话", createdAtMillis = now - 3_600_000L),
                ),
            ),
        ),
        nearbyPeople = listOf(
            WxNearbyPerson(
                id = "wxn-1",
                name = "阿陌生",
                profile = WxNearbyProfile(identity = "神秘人", hidden = WxNearbyHidden(secret = "秘密身份")),
            ),
        ),
        nowMillis = now,
    )

    @Test
    fun `createBranch freezes prefix and hides it from main session list`() = runBlocking {
        val now = 1_700_000_000_000L
        val base = baseSession()
        store.saveChatSession(base)
        val data = sampleData(now)
        val settings = WechatSettings(branchContext = WxModuleContextSettings(chats = true))

        val branch = createWechatBranch(
            dataStore = store,
            data = data,
            settings = settings,
            base = base,
            anchorIndex = 1,
            protagonistKind = WX_BRANCH_PROTAGONIST_CONTACT,
            protagonistId = "c1",
            createdAtMillis = now,
        )

        // 正文列表隐藏分支；分支专用查询能找到。
        val mainList = store.listChatSessionSummaries(characterId = "char-1")
        assertTrue(mainList.none { it.id == branch.id })
        assertTrue(mainList.any { it.id == base.id })
        assertTrue(store.listChatSessions(characterId = "char-1").none { it.id == branch.id })
        val branches = store.listWechatBranchSessions(base.id)
        assertEquals(listOf(branch.id), branches.map { it.id })
        assertTrue(store.listWechatBranchSessions("another-base").isEmpty())

        // 元数据与前缀快照。
        val reloaded = store.readChatSession(branch.id)
        assertTrue(reloaded.isWechatBranch())
        val meta = reloaded.wechatBranchMeta()
        assertNotNull(meta)
        meta!!
        assertEquals(base.id, meta.baseSessionId)
        assertEquals(1, meta.anchorIndex)
        assertEquals("m1", meta.baseAnchorFloorId)
        assertEquals(WX_BRANCH_PROTAGONIST_CONTACT, meta.protagonistKind)
        assertEquals("c1", meta.protagonistId)
        assertEquals(now, meta.createdAtMillis)
        assertEquals(-1, meta.mergedUpToFloor)
        assertEquals(listOf("m0", "m1"), reloaded.messages.map { it.id })
        // 前缀楼层不打分支私有标记（读路径可能补 tellev_regex_normal_versions 内存键，不算）。
        assertTrue(reloaded.messages.all { m ->
            m.metadata.keys.none { it.startsWith("tellev_branch") }
        })
        assertTrue(reloaded.messages.all { m -> "extra" !in m.raw || (m.raw["extra"] as? kotlinx.serialization.json.JsonObject)?.isEmpty() != false })
        // header metadata 复制主线并保持无损。
        assertEquals("主世界书", reloaded.metadata["world_info"]?.toString()?.trim('"'))
        assertEquals(TELLEV_ORIGIN_WECHAT_BRANCH, reloaded.metadata[TELLEV_ORIGIN_KEY]?.toString()?.trim('"'))
        assertTrue(reloaded.metadata.containsKey(TELLEV_BRANCH_META_KEY))
    }

    @Test
    fun `branch snapshots freeze profile and filtered chat history`() = runBlocking {
        val now = 1_700_000_000_000L
        val base = baseSession()
        val data = sampleData(now)
        val settings = WechatSettings(branchContext = WxModuleContextSettings(chats = true))
        val branch = createWechatBranch(
            store, data, settings, base, anchorIndex = 2,
            protagonistKind = WX_BRANCH_PROTAGONIST_CONTACT, protagonistId = "c1", createdAtMillis = now,
        )
        val meta = branch.wechatBranchMeta()!!
        assertEquals("林雨", meta.protagonistName)
        assertTrue(meta.profileSnapshot.contains("咖啡店老板"))
        assertTrue(meta.profileSnapshot.contains("其实是作家"))
        assertFalse(meta.profileSnapshot.contains("仅你知道"))
        assertTrue(meta.chatsTitle.contains("最近 3 天"))
        assertTrue(meta.chatsSnapshot.contains("最近一句"))
        assertTrue(meta.chatsSnapshot.contains("刚才那句"))
        assertFalse(meta.chatsSnapshot.contains("很旧的记录"))
        // 单聊分支不带「群成员与用户的私聊记录」块（那是群聊分支专属）。
        assertFalse(meta.chatsSnapshot.contains("群成员与用户的私聊记录"))

        val entries = branchTempWorldEntries(branch.id, meta)
        assertEquals(3, entries.size)
        assertTrue(entries.all { it.constant && it.ignoreBudget })
        assertTrue(entries.first().content.contains("【剧情分支语境】"))
        assertTrue(entries.any { it.content.contains("咖啡店老板") })
        assertTrue(entries.any { it.content.contains("最近一句") })
    }

    @Test
    fun `protagonist chats resolve contact and nearby temporary chats`() = runBlocking {
        val now = 1_700_000_000_000L
        val data = sampleData(now)
        assertEquals("chat-c1", branchChatForProtagonist(data, WX_BRANCH_PROTAGONIST_CONTACT, "c1")?.id)
        assertEquals("nearby-chat", branchChatForProtagonist(data, WX_BRANCH_PROTAGONIST_NEARBY, "wxn-1")?.id)
        assertNull(branchChatForProtagonist(data, WX_BRANCH_PROTAGONIST_CONTACT, "unknown"))

        // 陌生人档：临时会话的聊天记录也要带上（不复用排除临时会话的 moduleChatsText）。
        val settings = WechatSettings(branchContext = WxModuleContextSettings(chats = true))
        val chat = branchChatForProtagonist(data, WX_BRANCH_PROTAGONIST_NEARBY, "wxn-1")
        val recent = branchRecentChatMessages(data, chat, settings.branchContext)
        assertEquals(listOf("n1"), recent.map { it.id })
        val (_, body) = branchChatsSnapshot(data, settings, chat, "阿陌生")
        assertTrue(body.contains("陌生人最近的话"))
    }

    @Test
    fun `chat snapshot respects chatLimit and disabled chats`() = runBlocking {
        val now = 1_700_000_000_000L
        val data = sampleData(now)
        val settings = WechatSettings(branchContext = WxModuleContextSettings(chats = true, chatLimit = 1, chatDays = -1))
        val chat = branchChatForProtagonist(data, WX_BRANCH_PROTAGONIST_CONTACT, "c1")
        val recent = branchRecentChatMessages(data, chat, settings.branchContext)
        assertEquals(listOf("w3"), recent.map { it.id })

        val off = WechatSettings(branchContext = WxModuleContextSettings(chats = false))
        assertTrue(branchRecentChatMessages(data, chat, off.branchContext).isEmpty())
        assertEquals("" to "", branchChatsSnapshot(data, off, chat, "林雨"))
    }

    @Test
    fun `prefix filter applies story context floors and tag mode`() {
        val messages = listOf(
            msg("a", MessageRole.Character, "<content>A</content>其余"),
            msg("b", MessageRole.User, "<content>B</content>"),
            msg("c", MessageRole.Character, "<content>C</content>"),
            msg("d", MessageRole.Character, "无标签"),
        )
        val full = selectBranchPrefix(messages, anchorIndex = 2)
        assertEquals(listOf("a", "b", "c"), full.map { it.id })

        val filtered = selectBranchPrefix(
            messages, anchorIndex = 3,
            options = BranchPrefixOptions(
                useStoryFilter = true,
                storyFloors = 2,
                storyFilter = WX_STORY_FILTER_INSIDE,
                storyFilterTags = "<content>",
            ),
        )
        // 最近 2 层（c / d）：只保留标签内内容，d 无标签被剔除。
        assertEquals(listOf("c"), filtered.map { it.id })
        assertEquals("C", filtered.single().content)
        assertEquals(emptyList<ChatMessage>(), selectBranchPrefix(messages, anchorIndex = -1))
    }

    @Test
    fun `summary prompt covers only floors after anchor and parses tolerant json`() {
        val meta = WxBranchMeta(
            baseSessionId = "base", anchorIndex = 1, protagonistKind = WX_BRANCH_PROTAGONIST_CONTACT,
            protagonistId = "c1", protagonistName = "林雨",
        )
        val session = ChatSession(
            id = "branch", title = "t", characterId = "char-1", groupId = null,
            messages = listOf(
                msg("p0", MessageRole.Character, "前缀不总结"),
                msg("p1", MessageRole.User, "前缀用户"),
                msg("b2", MessageRole.User, "分支用户发言<CurrentDateTime>2026-12-26 20:00</CurrentDateTime>"),
                msg("b3", MessageRole.Character, "分支角色回应"),
                msg("b4", MessageRole.Character, "最新一楼"),
            ),
            metadata = kotlinx.serialization.json.buildJsonObject {
                put(TELLEV_ORIGIN_KEY, kotlinx.serialization.json.JsonPrimitive(TELLEV_ORIGIN_WECHAT_BRANCH))
                put(TELLEV_BRANCH_META_KEY, encodeBranchMeta(meta))
            },
        )
        assertEquals(2, WechatStoryBranchSummary.nextMergeFrom(meta))
        assertTrue(WechatStoryBranchSummary.hasUnmergedFloors(session, meta))

        val prompt = WechatStoryBranchSummary.buildSummaryPrompt(session, meta, 2, 4, "槽位说明")
        assertFalse(prompt.materials.contains("前缀不总结"))
        assertTrue(prompt.materials.contains("分支用户发言"))
        assertTrue(prompt.materials.contains("最新一楼"))
        assertTrue(prompt.materials.contains("林雨"))
        assertTrue(prompt.task.contains("槽位说明"))
        assertTrue(prompt.task.contains("\"recap\""))

        // 预设路径的 validate：能抠出带 recap 的 JSON。
        assertTrue(WechatStoryBranchSummary.hasSummaryPayload("```json\n{\"points\":[\"一\"],\"recap\":\"回顾文本\"}\n```"))
        assertFalse(WechatStoryBranchSummary.hasSummaryPayload("{\"points\":[\"一\"]}"))
        val parsed = WechatStoryBranchSummary.parseBranchSummary("前缀 {\"points\":[\"要点A\"],\"recap\":\"回顾\"} 后缀")
        assertEquals(listOf("要点A"), parsed?.points)
        assertEquals("回顾", parsed?.recap)
    }

    @Test
    fun `merge record advances pointer and undo rolls back one step`() {
        val meta = WxBranchMeta(anchorIndex = 1, mergedUpToFloor = -1)
        val first = WechatStoryBranchSummary.afterMerge(meta, 2, 3, "main-1", "第一次", 10L)
        assertEquals(3, first.mergedUpToFloor)
        assertEquals(listOf("main-1"), first.mergeHistory.map { it.mainFloorId })
        assertEquals(4, WechatStoryBranchSummary.nextMergeFrom(first))

        val second = WechatStoryBranchSummary.afterMerge(first, 4, 5, "main-2", "第二次", 20L)
        assertEquals(5, second.mergedUpToFloor)
        val undone = WechatStoryBranchSummary.afterUndoLatestMerge(second)
        assertEquals(3, undone.mergedUpToFloor)
        assertEquals(listOf("main-1"), undone.mergeHistory.map { it.mainFloorId })
        val cleared = WechatStoryBranchSummary.afterUndoLatestMerge(undone)
        assertEquals(-1, cleared.mergedUpToFloor)
        assertTrue(cleared.mergeHistory.isEmpty())
        assertEquals(2, WechatStoryBranchSummary.nextMergeFrom(cleared))
    }

    @Test
    fun `narrator floor is system with branch metadata`() {
        val message = WechatStoryBranchSummary.buildNarratorMessage(
            branchId = "branch-1",
            protagonistName = "林雨",
            fromFloor = 2,
            toFloor = 4,
            recap = "  回顾正文  ",
            messageId = "msg-1",
            createdAtMillis = 888L,
        )
        assertEquals(MessageRole.System, message.role)
        assertEquals("System", message.name)
        assertTrue(message.content.startsWith("【分支剧情回顾 · 林雨】"))
        assertTrue(message.content.contains("回顾正文"))
        assertFalse(message.content.contains("<"))
        assertEquals("narrator", message.metadata["type"]?.toString()?.trim('"'))
        assertEquals("branch-1", message.metadata["tellev_branch_id"]?.toString()?.trim('"'))
        assertEquals("2", message.metadata["tellev_branch_from"]?.toString())
        assertEquals("4", message.metadata["tellev_branch_to"]?.toString())
        assertEquals(888L, message.createdAtMillis)
    }

    @Test
    fun `narrator floor wraps recap in preset summary tag`() {
        val message = WechatStoryBranchSummary.buildNarratorMessage(
            branchId = "branch-1",
            protagonistName = "林雨",
            fromFloor = 2,
            toFloor = 4,
            recap = "回顾正文",
            messageId = "msg-1",
            createdAtMillis = 888L,
            summaryTag = "剧情总结",
        )
        assertTrue(message.content.contains("<剧情总结>回顾正文</剧情总结>"))
        // 记账字段不受包裹影响（撤销合并仍靠它）。
        assertEquals("narrator", message.metadata["type"]?.toString()?.trim('"'))
    }

    @Test
    fun `detect summary tag prefers summary-like tag from enabled preset prompts`() {
        val preset = """
        {"prompts":[
            {"identifier":"a","name":"A","enabled":true,"role":"system",
             "content":"每次回复末尾输出 <剧情总结>小总结内容</剧情总结>，用于压缩记忆。"},
            {"identifier":"b","name":"B","enabled":false,"role":"system",
             "content":"停用条目 <旧标签>小总结</旧标签> 不参与识别。"},
            {"identifier":"c","name":"C","enabled":true,"role":"system",
             "content":"聊天 protocol <wechat>…</wechat> 与本条无关，但提到小总结。"}
        ]}
        """.trimIndent()
        assertEquals("剧情总结", WechatStoryBranchSummary.detectSummaryTag(preset))
    }

    @Test
    fun `detect summary tag falls back to most frequent and returns null when absent`() {
        val preset = """
        {"prompts":[
            {"identifier":"a","name":"A","enabled":true,"role":"system",
             "content":"输出 <mem>小总结</mem>；两条以上：<mem>x</mem> <mem>y</mem>；另有 <memo>剧情</memo>。"}
        ]}
        """.trimIndent()
        assertEquals("mem", WechatStoryBranchSummary.detectSummaryTag(preset))
        assertEquals(null, WechatStoryBranchSummary.detectSummaryTag("""{"prompts":[]}"""))
        assertEquals(null, WechatStoryBranchSummary.detectSummaryTag(""))
        // 没有「小总结」字样的条目不抓标签。
        assertEquals(
            null,
            WechatStoryBranchSummary.detectSummaryTag(
                """{"prompts":[{"identifier":"a","enabled":true,"content":"<game>正文块</game>"}]}""",
            ),
        )
    }

    @Test
    fun `ended branch stops muting and cutoff moves to last merged floor`() = runBlocking {
        val now = 1_700_000_000_000L
        val meta0 = WxBranchMeta(
            baseSessionId = "base", anchorIndex = 1, protagonistKind = WX_BRANCH_PROTAGONIST_CONTACT,
            protagonistId = "c1", createdAtMillis = now,
        )
        val merged = WechatStoryBranchSummary.afterMerge(meta0, 2, 3, "main-1", "第一次", 10L)
        val mergedAt = 5_432_000L
        val session = ChatSession(
            id = "branch", title = "t", characterId = "char-1", groupId = null,
            messages = listOf(
                msg("p0", MessageRole.Character, "前缀", createdAt = 1L),
                msg("p1", MessageRole.User, "前缀", createdAt = 2L),
                msg("b2", MessageRole.User, "分支", createdAt = 3L),
                msg("b3", MessageRole.Character, "分支", createdAt = mergedAt),
                msg("b4", MessageRole.Character, "新楼层", createdAt = 9_999L),
            ),
            metadata = kotlinx.serialization.json.buildJsonObject {
                put(TELLEV_ORIGIN_KEY, kotlinx.serialization.json.JsonPrimitive(TELLEV_ORIGIN_WECHAT_BRANCH))
                put(TELLEV_BRANCH_META_KEY, encodeBranchMeta(merged))
            },
        )
        // 进行中：静音，起点 = 最后并入楼层（b3）的时刻，不再钉在创建时刻。
        assertTrue(session.branchStoryMuted())
        assertEquals(mergedAt, session.branchMuteCutoffMillis(merged))
        // 从未并入过：回落创建时刻。
        assertEquals(now, session.branchMuteCutoffMillis(meta0))
        // 结束后：不再静音（主角聊天恢复对主线可见）。
        val endedSession = session.copy(
            metadata = kotlinx.serialization.json.buildJsonObject {
                put(TELLEV_ORIGIN_KEY, kotlinx.serialization.json.JsonPrimitive(TELLEV_ORIGIN_WECHAT_BRANCH))
                put(TELLEV_BRANCH_META_KEY, encodeBranchMeta(merged.copy(endedAtMillis = 12_345L)))
            },
        )
        assertFalse(endedSession.branchStoryMuted())
        assertTrue(endedSession.wechatBranchStatus()!!.ended)
    }

    @Test
    fun `summary task uses branch context and no generic materials`() {
        val settings = WechatSettings(branchContext = WxModuleContextSettings(chats = true, chatLimit = 7))
        assertEquals(settings.branchContext, moduleContextSettings(WxModuleTaskKinds.STORY_BRANCH_SUMMARY, settings))
        assertTrue(moduleTaskMaterials(WxModuleTaskKinds.STORY_BRANCH_SUMMARY).isEmpty())
        assertNotNull(WechatPromptSlot.STORY_BRANCH_SUMMARY.defaultText())
        assertTrue(WechatPromptSlot.STORY_BRANCH_SUMMARY.defaultText().isNotBlank())
        // 分支上下文默认聊天记录开（与模块默认 false 区分）。
        assertTrue(WechatSettings().branchContext.chats)
    }

    private fun groupData(now: Long): WechatData {
        val base = sampleData(now)
        return base.copy(
            chats = base.chats + WxChat(
                id = "wxc-1",
                type = WX_CHAT_GROUP,
                groupName = "周末爬山",
                memberIds = listOf("c1", "wxn-1"),
                messages = listOf(
                    WxMessage(id = "g1", senderId = "c1", senderName = "林雨", text = "周六七点集合", createdAtMillis = now - 3_600_000L),
                    WxMessage(id = "g2", senderId = "wxn-1", senderName = "阿陌生", text = "我带水", createdAtMillis = now - 1_800_000L),
                ),
            ),
            activities = listOf(
                WxActivity(
                    id = "act-1",
                    title = "周末爬山",
                    description = "一起去北山",
                    placeName = "北山",
                    startMillis = now - 60_000L,
                    organizerId = "c1",
                    organizerKind = "contact",
                    participantIds = listOf("wxn-1"),
                    status = "live",
                    groupId = "wxc-1",
                ),
            ),
        )
    }

    @Test
    fun `group branch freezes group profile activity info and group chats`() = runBlocking {
        val now = 1_700_000_000_000L
        val base = baseSession()
        store.saveChatSession(base)
        val data = groupData(now)
        val settings = WechatSettings(branchContext = WxModuleContextSettings(chats = true))

        assertEquals("wxc-1", branchChatForProtagonist(data, WX_BRANCH_PROTAGONIST_GROUP, "wxc-1")?.id)
        assertNull(branchChatForProtagonist(data, WX_BRANCH_PROTAGONIST_GROUP, "unknown"))
        assertEquals("周末爬山", branchProtagonistName(data, WX_BRANCH_PROTAGONIST_GROUP, "wxc-1"))

        val (name, profile) = renderBranchProfileSnapshot(data, WX_BRANCH_PROTAGONIST_GROUP, "wxc-1")
        assertEquals("周末爬山", name)
        assertTrue(profile.contains("活动：周末爬山"))
        assertTrue(profile.contains("说明：一起去北山"))
        assertTrue(profile.contains("林雨"))
        assertTrue(profile.contains("阿陌生"))
        assertTrue(profile.contains("咖啡店老板"))
        assertTrue(profile.contains("神秘人"))

        val branch = createWechatBranch(
            store, data, settings, base, anchorIndex = 1,
            protagonistKind = WX_BRANCH_PROTAGONIST_GROUP, protagonistId = "wxc-1", createdAtMillis = now,
        )
        val meta = branch.wechatBranchMeta()!!
        assertEquals(WX_BRANCH_PROTAGONIST_GROUP, meta.protagonistKind)
        assertEquals("wxc-1", meta.protagonistId)
        assertEquals("周末爬山", meta.protagonistName)
        assertTrue(meta.profileSnapshot.contains("一起去北山"))
        assertTrue(meta.chatsTitle.contains("群聊「周末爬山」"))
        assertTrue(meta.chatsSnapshot.contains("周六七点集合"))
        assertTrue(meta.chatsSnapshot.contains("我带水"))
        // 群聊分支额外带「群成员与用户的私聊记录」（2026-12-26）：成员 c1 / wxn-1 各自与用户的私聊。
        assertTrue(meta.chatsSnapshot.contains("【群成员与用户的私聊记录】"))
        assertTrue(meta.chatsSnapshot.contains("私聊「林雨」"))
        assertTrue(meta.chatsSnapshot.contains("私聊「阿陌生」"))
        // 条数上限 0 = 不带成员私聊（同正式群聊 groupMemberPrivateHistoryText 口径）。
        val noPrivate = WechatSettings(
            groupMemberPrivateLimit = 0,
            branchContext = WxModuleContextSettings(chats = true),
        )
        val groupChat = branchChatForProtagonist(data, WX_BRANCH_PROTAGONIST_GROUP, "wxc-1")!!
        assertFalse(branchChatsSnapshot(data, noPrivate, groupChat, "周末爬山").second.contains("群成员与用户的私聊记录"))
        val entries = branchTempWorldEntries(branch.id, meta)
        assertTrue(entries.any { it.content.contains("【群聊档案 · 周末爬山】") })
        assertTrue(entries.any { it.content.contains("群聊「周末爬山」的微信聊天记录") })
    }

    @Test fun `branch protagonist targets lists every created branch regardless of merge state`() = runBlocking {
        store.saveChatSession(baseSession())
        val data = sampleData(1_000_000L)
        val settings = WechatSettings(branchContext = WxModuleContextSettings(chats = false))
        // 没建过：空集。
        assertTrue(branchProtagonistTargets(store.listWechatBranchSessions("base-sess")).isEmpty())
        createWechatBranch(
            store, data, settings, store.readChatSession("base-sess"), anchorIndex = 1,
            protagonistKind = WX_BRANCH_PROTAGONIST_NEARBY, protagonistId = "wxn-1", createdAtMillis = 1_000_000L,
        )
        createWechatBranch(
            store, data, settings, store.readChatSession("base-sess"), anchorIndex = 1,
            protagonistKind = WX_BRANCH_PROTAGONIST_CONTACT, protagonistId = "c1", createdAtMillis = 1_000_000L,
        )
        val targets = branchProtagonistTargets(store.listWechatBranchSessions("base-sess"))
        // 不论合并状态：创建入口显隐只看「存在过」。
        assertEquals(
            setOf(WX_BRANCH_PROTAGONIST_NEARBY to "wxn-1", WX_BRANCH_PROTAGONIST_CONTACT to "c1"),
            targets,
        )
    }
}
