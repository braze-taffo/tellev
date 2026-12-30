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
        // 2026-12-24 改版：位置规则不再进条目（改贴请求尾部注入），条目内容就是用户规则原文。
        assertTrue(content.endsWith("后缀"))
        assertFalse(content.contains("<location>"))
        assertFalse(content.contains("位置声明"))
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
        assertTrue(reminder.contains("一次都不能漏"))
        // How stale WeChat content is weighted (new = follow up, old = background only).
        assertTrue(reminder.contains("【怎么用微信内容】"))
        assertTrue(reminder.contains("参考价值越低"))
        // Timeline floor.
        assertTrue(reminder.contains("不能早于微信聊天记录里最晚一条消息的时间"))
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
        assertEquals(
            WechatStoryBridge.ANCIENT_TIME_NOTE + "\n\n" + WechatStoryBridge.TIME_TAG_REMINDER,
            bridge.storyWorldBook()!!.tailPrompt,
        )
        // 选了自己的预设：注入用户文本（纪年说明仍是代码侧常量，拼在它前面）。
        settingsStore.save(settingsStore.load().using(WechatPromptSlot.TIME_TAG, "每条回复结尾写时间标签。"))
        assertEquals(
            WechatStoryBridge.ANCIENT_TIME_NOTE + "\n\n" + "每条回复结尾写时间标签。",
            bridge.storyWorldBook()!!.tailPrompt,
        )
    }

    @Test fun `the location rule rides the tail ahead of the time tag with the place dictionary`() = runBlocking {
        store.write(
            "s1", phone().copy(
                map = WxMapData(
                    id = "m1", worldName = "滨江市",
                    places = listOf(
                        WxPlace(id = "p1", name = "猫咖啡", type = "cafe"),
                        // 待规划的生地名也进词典（保持 AI 的写法一致）。
                        WxPlace(id = "p2", name = "江畔公园", planned = false),
                        WxPlace(id = "p3", name = "老宅", region = "江城", planned = false),
                    ),
                    fogRegions = listOf(WxFogRegion(name = "江城")),
                ),
            ),
        )
        bridge.sessionId = "s1"
        val book = bridge.storyWorldBook()!!
        val entry = book.entries.single { it.id == WechatStoryBridge.STORY_ENTRY_ID }
        // 条目不再带位置规则（离生成点太远正文常忽略），照常启用。
        assertTrue(entry.enabled)
        assertFalse(entry.content.contains("位置声明"))
        // 尾部消息 = 位置声明（含词典）在前、时间标签文本在后。
        val tail = book.tailPrompt!!
        assertTrue(tail.startsWith("【位置声明】"))
        assertTrue(tail.contains("【地点词典】"))
        assertTrue(tail.contains("本地：猫咖啡、江畔公园"))
        assertTrue(tail.contains("远方区域「江城」：老宅"))
        assertTrue(tail.contains("一字不差照抄"))
        assertTrue(tail.contains("新地名"))
        assertTrue(tail.indexOf("【地点词典】") < tail.indexOf("【时间标签"))
        // M4（2026-12-25）：出场即写，没换地点也写。
        assertTrue(tail.contains("每次回复都要带一个 <location>…</location> 块"))
        // 2026-12-28 二期：出场过就写（含中途离场）、写正文结束时位置 + 「此刻已知」名单。
        assertTrue(tail.contains("出场过"))
        assertTrue(tail.contains("结束时所在的地方"))
        assertTrue(tail.contains("此刻已知："))
        assertTrue(tail.contains("没换地点也要写"))
        assertTrue(tail.trimEnd().endsWith("时间。"))
        assertNull(book.tailContextPrompt)
        // 没有地图：不教位置，尾部只有时间标签。
        assertNull(WechatLocationPrompt.storyTailSection(WechatData(userInfo = WxUserInfo(nickname = "zyy"))))
    }

    @Test fun `the tail inject switch moves the records next to the reply`() = runBlocking {
        store.write("s1", phone())
        settingsStore.save(settingsStore.load().copy(storyTailInject = true))
        bridge.sessionId = "s1"
        val book = bridge.storyWorldBook()!!
        // 规则条目停用（不再渲染进世界书），内容原样搬到尾部上下文。
        val entry = book.entries.single { it.id == WechatStoryBridge.STORY_ENTRY_ID }
        assertFalse(entry.enabled)
        // phone() 没有地图：尾部上下文就是微信内容块本身，无位置段。
        val context = book.tailContextPrompt!!
        assertEquals(entry.content, context)
        assertFalse(context.contains("位置声明"))
        // 时间标签仍在 tailPrompt，全请求最后一句。
        assertEquals(
            WechatStoryBridge.ANCIENT_TIME_NOTE + "\n\n" + WechatStoryBridge.TIME_TAG_REMINDER,
            book.tailPrompt,
        )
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
        suspend fun rules(books: List<WorldBook>) = bridge.storyWorldBook(worldBookImageRules = WechatStoryBridge.booksHaveImageRules(books))!!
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
