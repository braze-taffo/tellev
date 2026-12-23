package app.tellev.core.wechat

import app.tellev.core.extension.ExtensionSettingsStore
import app.tellev.core.model.Persona
import app.tellev.core.model.WorldBook
import app.tellev.core.model.WorldBookEntry
import app.tellev.core.prompt.worldInfoBudgetFor
import app.tellev.core.storage.StDirectoryLayout
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class WechatStoryBridgeTest {
    private val root = Files.createTempDirectory("tellev-wechat-bridge-")
    @After fun clean() { root.toFile().deleteRecursively() }

    private val store = WechatStore(StDirectoryLayout.fromRoot(root))
    private val settingsStore = WechatSettingsStore(ExtensionSettingsStore(root))
    private val bridge = WechatStoryBridge(store, settingsStore)

    private fun phone() = WechatData(
        userInfo = WxUserInfo(nickname = "zyy"),
        contacts = listOf(WxContact(id = "p1", nickname = "江棠", remark = "江棠阿姨", relation = "邻居")),
        chats = listOf(
            WxChat(
                id = "p1", type = WX_CHAT_SINGLE, contactId = "p1",
                messages = listOf(WxMessage(id = "m1", senderId = WX_ME, text = "在吗", createdAtMillis = 60_000L)),
            ),
        ),
    )

    @Test fun `the story is told who is on the phone and what is unanswered`() = runBlocking {
        store.write("s1", phone())
        bridge.sessionId = "s1"
        val entry = bridge.storyWorldBook()!!.entries.single { it.id == WechatStoryBridge.STORY_ENTRY_ID }
        // Always sent, and counted in the world-book budget.
        assertTrue(entry.constant)
        assertTrue(entry.enabled)
        assertTrue(entry.ignoreBudget)
        assertTrue(entry.content.contains("江棠"))
        // The remark (江棠阿姨) is the user's private label: UI only, never injected.
        assertFalse(entry.content.contains("江棠阿姨"))
        assertTrue(entry.content.contains("尚未回复"))
        assertTrue(entry.content.contains("[文本]zyy: 在吗"))
    }

    @Test fun `nothing is injected without a phone, a session or anybody on it`() = runBlocking {
        bridge.sessionId = "nobody"
        assertNull(bridge.storyWorldBook())
        store.write("empty", WechatData(userInfo = WxUserInfo(nickname = "zyy")))
        bridge.sessionId = "empty"
        assertNull(bridge.storyWorldBook())
        bridge.sessionId = null
        assertNull(bridge.storyWorldBook())
    }

    @Test fun `the app-level switch off keeps every wechat content out of the story`() = runBlocking {
        store.write("s1", phone())
        val off = WechatStoryBridge(store, settingsStore, enabled = { false })
        off.sessionId = "s1"
        assertNull(off.storyWorldBook())
        // 开着时同一部手机照常注入。
        val on = WechatStoryBridge(store, settingsStore, enabled = { true })
        on.sessionId = "s1"
        assertTrue(on.storyWorldBook() != null)
    }

    /** The story slot's rules become [text]: the user's own preset, picked. */
    private suspend fun useStoryRules(text: String) {
        settingsStore.save(settingsStore.load().using(WechatPromptSlot.STORY, text))
    }

    private fun WechatSettings.using(slot: WechatPromptSlot, text: String) = copy(
        promptPresets = promptPresets + (slot.id to listOf(WechatPromptPreset("id", "我的规则", text))),
        promptSelection = promptSelection + (slot.id to "id"),
    )

    @Test fun `the user's rules decide where the phone's facts go`() = runBlocking {
        store.write("s1", phone())
        bridge.sessionId = "s1"
        useStoryRules("前缀 {{wxContacts}} 后缀")
        val content = bridge.storyWorldBook()!!.entries.single { it.id == WechatStoryBridge.STORY_ENTRY_ID }.content
        assertTrue("got: " + content, content.startsWith("前缀 联系人（只能使用这些名字）：\n- 江棠，关系：邻居"))
        // M2 位置协议（设计纪要 §18.6）：条目内容末尾追加了 <location> 规则段
        // （WechatLocationPrompt.withStoryRule），用户规则不再是最末尾——断言改「包含」，
        // 末尾由位置规则段收尾。
        assertTrue(content.contains("后缀"))
        assertTrue(content.endsWith(WechatLocationPrompt.STORY_RULE.trim()))
        // Rules that use a variable are not handed the whole block as well.
        assertFalse(content.contains("【微信当前状态】"))
        // Rules with no variable get it after them (no clock line: the story dates itself).
        useStoryRules("只管写正文。")
        assertTrue(bridge.storyWorldBook()!!.entries.single { it.id == WechatStoryBridge.STORY_ENTRY_ID }.content.startsWith("只管写正文。\n\n【微信当前状态】\nzyy 在微信里的昵称：zyy"))
    }

    @Test fun `the time tag is said once more as the last line of the request`() = runBlocking {
        store.write("s1", phone())
        bridge.sessionId = "s1"
        val book = bridge.storyWorldBook()!!
        val reminder = book.tailPrompt!!
        // Not an entry: a depth line gets folded into the chat by presets that squash it.
        assertEquals(listOf(WechatStoryBridge.STORY_ENTRY_ID), book.entries.map { it.id })
        assertTrue(reminder.contains("<CurrentDateTime>yyyy-MM-dd HH:mm</CurrentDateTime>"))
        // A reply with no WeChat in it still has to carry the tag.
        assertTrue(reminder.contains("没有任何微信内容时也必须写"))
        // Says what a block is, and shows the order with and without one.
        assertTrue(reminder.contains("微信块指 <wechat>…</wechat>（聊天记录块）和 <moments>…</moments>（朋友圈块）"))
        assertTrue(reminder.contains("正文 → <wechat>…</wechat>、<moments>…</moments> → <CurrentDateTime>2026-12-05 23:20</CurrentDateTime>"))
        assertTrue(reminder.contains("只写正文：正文 → <CurrentDateTime>2026-12-05 23:20</CurrentDateTime>"))
        assertTrue(reminder.contains("示例里的时间只是示意"))
        // It rides whatever rules the story slot uses: the user's own preset included.
        useStoryRules("只管写正文。")
        val entries = bridge.storyWorldBook()!!.entries
        assertEquals(listOf(WechatStoryBridge.STORY_ENTRY_ID), entries.map { it.id })
        assertTrue(entries.first().content.startsWith("只管写正文。"))
        assertEquals(reminder, bridge.storyWorldBook()!!.tailPrompt)
        // And it is part of the same switch: off means nothing of the phone reaches the story.
        val off = WechatStoryBridge(store, settingsStore, enabled = { false })
        off.sessionId = "s1"
        assertNull(off.storyWorldBook())
    }

    @Test fun `the tail reminder is the user-editable timeTag slot`() = runBlocking {
        store.write("s1", phone())
        bridge.sessionId = "s1"
        // 没选预设：用内置文案。
        assertEquals(WechatStoryBridge.TIME_TAG_REMINDER, bridge.storyWorldBook()!!.tailPrompt)
        // 选了自己的预设：注入用户文本。
        settingsStore.save(settingsStore.load().using(WechatPromptSlot.TIME_TAG, "每条回复结尾写时间标签。"))
        assertEquals("每条回复结尾写时间标签。", bridge.storyWorldBook()!!.tailPrompt)
    }

    @Test fun `world book budget is a quarter of the context`() {
        assertEquals(2000, worldInfoBudgetFor(8000))
        assertEquals(250_000, worldInfoBudgetFor(null))
        assertEquals(1, worldInfoBudgetFor(3))
    }

    @Test fun `the me line comes from the phone's own stored user info`() = runBlocking {
        // 微信不再实时继承 App 身份：存档空昵称兜底 "User"，存了什么注入什么。
        store.write("s1", phone().copy(userInfo = WxUserInfo(nickname = "")))
        bridge.sessionId = "s1"
        useStoryRules("只管写正文。")
        assertTrue(bridge.storyWorldBook()!!.entries.single { it.id == WechatStoryBridge.STORY_ENTRY_ID }.content.contains("User 在微信里的昵称：User"))
        // 「跟随正文身份」拷贝一次之后，存档里的昵称就是注入值（无 persona 参数可传）。
        store.write("s1", phone().copy(userInfo = WxUserInfo(nickname = "")).withPersonaCopied(Persona(id = "p", name = "小陆", description = "骑手")))
        assertTrue(bridge.storyWorldBook()!!.entries.single { it.id == WechatStoryBridge.STORY_ENTRY_ID }.content.contains("小陆 在微信里的昵称：小陆"))
    }

    @Test fun `the picture wording follows what the story's own world books hold`() = runBlocking {
        store.write("s1", phone())
        bridge.sessionId = "s1"
        settingsStore.save(settingsStore.load().copy(promptTiers = mapOf(WechatPromptSlot.STORY.id to WX_TIER_IMAGE)))
        suspend fun rules(books: List<WorldBook>) = bridge.storyWorldBook(WechatStoryBridge.booksHaveImageRules(books))!!
            .entries.single { it.id == WechatStoryBridge.STORY_ENTRY_ID }.content
        // No book with image rules: the universal placeholder wording.
        assertFalse(rules(emptyList()).contains("英文生图提示词"))
        assertTrue(rules(emptyList()).contains("GLOBAL_PROMPT"))
        assertTrue(rules(emptyList()).contains("用中文、英文或标签写都可以"))
        // A story book with image rules: the rules entry leaves the two tags' wording to it.
        val book = WorldBook(
            id = "wb", name = "文生图世界书",
            entries = listOf(
                WorldBookEntry(id = "e1", keys = emptyList(), content = "江城的设定。"),
                WorldBookEntry(id = "e2", keys = listOf("自拍"), content = "[img_Declare][/img_Declare][image][%style%]…[/image]"),
            ),
        )
        val byBook = rules(listOf(book))
        assertFalse(byBook.contains("英文生图提示词") || byBook.contains("英文提示词"))
        assertTrue(byBook.contains("世界书里有生图规则"))
        assertTrue(byBook.contains("一律按它"))
        assertTrue(byBook.contains("[image]" + "${'$'}{GLOBAL_PROMPT}" + "[/image]"))
        // Read over every enabled entry, keyed ones too: the wording must not flip turn to turn.
        assertTrue(WechatStoryBridge.booksHaveImageRules(listOf(book)))
        assertFalse(WechatStoryBridge.booksHaveImageRules(listOf(book.copy(entries = book.entries.map { it.copy(content = "江城的设定。") }))))
        val switchedOff = book.copy(entries = book.entries.map { if (it.id == "e2") it.copy(enabled = false) else it })
        assertFalse(WechatStoryBridge.booksHaveImageRules(listOf(switchedOff)))
    }
}
