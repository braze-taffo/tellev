package app.tellev.core.wechat

import app.tellev.core.model.MessageRole
import app.tellev.core.extension.ExtensionSettingsStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 预设模式（[WechatSettings.presetMode]）的合成与解析，见 docs/WECHAT_PRESET_MODE_DESIGN.md：
 * 历史楼层化、合成卡 / persona、格式尾注落位、导入预设的解析。
 */
class WechatPresetModeTest {

    private fun data(nickname: String = "阿测") = WechatData(
        userInfo = WxUserInfo(nickname = nickname),
        contacts = listOf(WxContact(id = "p1", nickname = "林雨")),
    )

    // 协议用本地墙钟时间：把示例锚定到运行区时的 16:53，再换算成 epoch。这样在任何时区
    // （含 CI 的 UTC）往返格式化都还原成 16:xx，断言与时区无关。硬编码绝对 epoch 只在 UTC+8 成立。
    private val firstMessageAt = LocalDateTime.of(2025, 10, 9, 16, 53, 20)
        .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    /** 我一条 → 对方两条 → 我一条：两轮。 */
    private fun chat() = WxChat(
        id = "c1", type = WX_CHAT_SINGLE, contactId = "p1",
        messages = listOf(
            WxMessage(id = "m1", senderId = WX_ME, type = WX_MSG_TEXT, text = "早", createdAtMillis = firstMessageAt),
            WxMessage(id = "m2", senderId = "p1", type = WX_MSG_TEXT, text = "早呀", createdAtMillis = firstMessageAt + 60_000L, fromAi = true),
            WxMessage(id = "m3", senderId = "p1", type = WX_MSG_TEXT, text = "怎么了", createdAtMillis = firstMessageAt + 120_000L, fromAi = true),
            WxMessage(id = "m4", senderId = WX_ME, type = WX_MSG_TEXT, text = "没事", createdAtMillis = firstMessageAt + 180_000L),
        ),
    )

    @Test
    fun `floors group consecutive sides and assistant floor reads like a real reply`() {
        // 待回复的 m4 由调用方剔除：历史只剩第一轮。
        val chat = chat().copy(messages = chat().messages.dropLast(1))
        val floors = WechatPromptKit.presetModeFloors(data(), chat, 200)
        assertEquals(2, floors.size)
        assertEquals(MessageRole.User, floors[0].role)
        assertTrue(floors[0].content.contains("[文本]阿测: 早"))
        assertEquals(MessageRole.Assistant, floors[1].role)
        val block = floors[1].content
        assertTrue(block.startsWith("<CurrentDateTime>"))
        assertTrue(block.contains("""<wechat date="2025-10-09" chatType="私聊" chatName="林雨">"""))
        assertTrue(block.contains("[文本]林雨: 早呀"))
        assertTrue(block.contains("[文本]林雨: 怎么了"))
        // 块内行用短时间戳（与回复格式一致），不带日期。
        assertTrue(block.contains("[16:"))
        assertFalse(block.contains("[2025-10-09 16:"))
        assertTrue(block.trimEnd().endsWith("</wechat>"))
    }

    @Test
    fun `empty history makes no floors`() {
        assertTrue(WechatPromptKit.presetModeFloors(data(), WxChat(id = "c1", type = WX_CHAT_SINGLE, contactId = "p1"), 200).isEmpty())
    }

    @Test
    fun `synthetic card and persona carry the wechat sides`() {
        val card = WechatPromptKit.presetModeCharacter("林雨", "- 林雨，人设：文静", "剧情背景")
        assertEquals("林雨", card.name)
        assertEquals("- 林雨，人设：文静", card.description)
        assertEquals("剧情背景", card.scenario)
        assertEquals("Assistant", WechatPromptKit.presetModeCharacter("", "", "").name)
        val persona = WechatPromptKit.presetModePersona("阿测", "描述")
        assertEquals("阿测", persona.name)
        assertEquals("User", WechatPromptKit.presetModePersona("", "").name)
    }

    @Test
    fun `tail carries rules slot and priority line`() {
        val settings = WechatSettings().copy(
            promptPresets = mapOf(WechatPromptSlot.SINGLE.id to listOf(WechatPromptPreset("s1", "我的单聊", "按我写的来 {{chatName}}"))),
            promptSelection = mapOf(WechatPromptSlot.SINGLE.id to "s1"),
        )
        val vars = mapOf("user" to "阿测", "chatName" to "林雨")
        val tail = WechatPromptKit.presetModeTail(settings, chat(), vars)
        // 2026-12-25：尾注以「世界里的微信」一句开头，之后才是槽位文本。
        assertEquals(WechatPromptKit.WECHAT_WORLD_LINE, tail.substringBefore("\n\n"))
        assertEquals("按我写的来 林雨", tail.substringAfter("\n\n").substringBefore("\n\n"))
        assertTrue(tail.contains("输出格式以上面的微信格式规范为准"))
        // 位置声明段垫在优先级声明之后（整条尾注的最末）；没地图 / 群聊传空就不出现。
        val withLocation = WechatPromptKit.presetModeTail(settings, chat(), vars, locationSection = "【位置声明】测试段")
        assertTrue(withLocation.endsWith("【位置声明】测试段"))
        assertTrue(withLocation.indexOf("输出格式以上面的微信格式规范为准") < withLocation.indexOf("【位置声明】测试段"))
        // 群聊用群聊槽（内置默认）。
        val groupTail = WechatPromptKit.presetModeTail(WechatSettings(), chat().copy(type = WX_CHAT_GROUP), vars)
        assertTrue(groupTail.contains("微信群聊"))
        // 活动群【活动信息】段（2026-12-26）：垫在优先级声明之后、位置声明之前。
        val withActivity = WechatPromptKit.presetModeTail(
            WechatSettings(), chat().copy(type = WX_CHAT_GROUP), vars,
            locationSection = "【位置声明】测试段",
            activitySection = "【活动信息】\n活动：夜市",
        )
        assertTrue(withActivity.contains("【活动信息】\n活动：夜市"))
        assertTrue(withActivity.indexOf("【活动信息】") > withActivity.indexOf("输出格式以上面的微信格式规范为准"))
        assertTrue(withActivity.indexOf("【活动信息】") < withActivity.indexOf("【位置声明】测试段"))
    }

    @Test
    fun `tail goes last but stays before a trailing assistant prefill`() {
        val tail = "尾注"
        val sys = app.tellev.core.prompt.PromptMessage(MessageRole.System, content = "系统")
        val usr = app.tellev.core.prompt.PromptMessage(MessageRole.User, content = "输入")
        val prefill = app.tellev.core.prompt.PromptMessage(MessageRole.Assistant, content = "<think_nya>喵</think_nya>")
        val plain = WechatPromptKit.withPresetModeTail(listOf(sys, usr), tail)
        assertEquals(3, plain.size)
        assertEquals(tail, plain.last().content)
        val withPrefill = WechatPromptKit.withPresetModeTail(listOf(sys, usr, prefill), tail)
        assertEquals(4, withPrefill.size)
        assertEquals(tail, withPrefill[2].content)
        assertEquals(MessageRole.Assistant, withPrefill.last().role)
    }

    @Test
    fun `imported preset parses prompts and samplers`() {
        val json = """
            {"temperature": 1.05, "top_p": 0.97,
             "prompts": [{"identifier": "main", "name": "Main", "role": "system", "content": "你好 {{char}}"}],
             "prompt_order": [{"character_id": 100001, "order": [{"identifier": "main", "enabled": true}]}]}
        """.trimIndent()
        val preset = WechatPromptKit.parseImportedPreset("我的预设", json, "openai-compatible")
        assertTrue(preset != null)
        assertEquals(1.05, preset!!.temperature!!, 1e-9)
        assertEquals(0.97, preset.topP!!, 1e-9)
        assertEquals(1, preset.prompts.size)
        assertEquals("你好 {{char}}", preset.prompts.first().content)
        // 名字即文件名去后缀。
        assertEquals("我的预设", preset.name)
        assertNull(WechatPromptKit.parseImportedPreset("坏", "{not json", "openai-compatible"))
        assertNull(WechatPromptKit.parseImportedPreset("空", "  ", "openai-compatible"))
    }

    @Test
    fun `preset prompt entries list prompt order and toggle rewrites only the copy`() {
        val json = """
            {"name":"p","custom":"keep",
             "prompts":[
               {"identifier":"main","name":"Main","role":"system","content":"a","enabled":true,"foo":1},
               {"identifier":"jailbreak","name":"JB","role":"system","content":"b","enabled":true}
             ],
             "prompt_order":[{"character_id":100001,"order":[
               {"identifier":"main","enabled":true},
               {"identifier":"jailbreak","enabled":true}
             ]}],
             "prompts_unused":[{"identifier":"unused","name":"Unused","content":"u","enabled":true}]}
        """.trimIndent()
        val entries = WechatPromptKit.presetPromptEntries(json)
        assertEquals(listOf("main", "jailbreak"), entries.map { it.identifier })
        assertEquals(listOf(true, true), entries.map { it.enabled })

        val toggled = WechatPromptKit.togglePresetPrompt(json, "jailbreak", false)!!
        val after = WechatPromptKit.presetPromptEntries(toggled)
        assertEquals(listOf(true, false), after.map { it.enabled })
        val root = kotlinx.serialization.json.Json.parseToJsonElement(toggled)
            .let { it as kotlinx.serialization.json.JsonObject }
        assertEquals("keep", (root["custom"] as kotlinx.serialization.json.JsonPrimitive).content)
        // prompts[].enabled 与 prompt_order 里的 enabled 一起改，未知字段原样保留。
        val rawPrompts = root["prompts"] as kotlinx.serialization.json.JsonArray
        val rawPrompt = rawPrompts[1] as kotlinx.serialization.json.JsonObject
        assertEquals("false", (rawPrompt["enabled"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertTrue((rawPrompts[0] as kotlinx.serialization.json.JsonObject).containsKey("foo"))
        val orderEntry = (((root["prompt_order"] as kotlinx.serialization.json.JsonArray)[0] as kotlinx.serialization.json.JsonObject)["order"]
            as kotlinx.serialization.json.JsonArray)[1] as kotlinx.serialization.json.JsonObject
        assertEquals("false", (orderEntry["enabled"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertNull(WechatPromptKit.togglePresetPrompt(json, "nope", false))
        assertNull(WechatPromptKit.togglePresetPrompt("{bad", "main", false))
    }

    @Test
    fun `carry over keeps wechat toggles for the same preset identifiers`() {
        val before = """
            {"prompts":[{"identifier":"main","name":"Main","content":"x","enabled":true},
                        {"identifier":"jail","name":"J","content":"y","enabled":true}],
             "prompt_order":[{"character_id":100001,"order":[{"identifier":"main","enabled":false},
                                                            {"identifier":"jail","enabled":true}]}]}
        """.trimIndent()
        val fresh = """
            {"prompts":[{"identifier":"main","name":"Main2","content":"x2","enabled":true},
                        {"identifier":"jail","name":"J2","content":"y2","enabled":true},
                        {"identifier":"new","name":"N","content":"z","enabled":false}],
             "prompt_order":[{"character_id":100001,"order":[{"identifier":"main","enabled":true},
                                                            {"identifier":"jail","enabled":true},
                                                            {"identifier":"new","enabled":false}]}]}
        """.trimIndent()
        val merged = WechatPromptKit.carryOverPresetToggles(fresh, before)
        val states = WechatPromptKit.presetPromptEntries(merged).associate { it.identifier to it.enabled }
        assertEquals(false, states["main"])
        assertEquals(true, states["jail"])
        assertEquals(false, states["new"])
        assertTrue(merged.contains("Main2"))
        // 坏旧副本不拖累新副本。
        assertEquals(fresh, WechatPromptKit.carryOverPresetToggles(fresh, "{bad"))
    }

    @Test
    fun `preset mode defaults to off and roundtrips`() = runBlocking {
        assertFalse(WechatSettings().presetMode)
        assertFalse(WechatSettings().presetModeLibraryMigrated)
        assertEquals("", WechatSettings().presetModePresetJson)
        val root = Files.createTempDirectory("wx-preset-rt-")
        val store = WechatSettingsStore(ExtensionSettingsStore(root))
        store.save(WechatSettings(presetMode = true, presetModePresetName = "我的预设", presetModePresetJson = "{}"))
        val loaded = store.load()
        assertTrue(loaded.presetMode)
        assertEquals("我的预设", loaded.presetModePresetName)
        root.toFile().deleteRecursively()
        Unit
    }

    @Test
    fun `history header floors split background blocks from the history label`() {
        // 私聊：背景块楼层（「TA 参加的群聊记录」，有内容才有）+ 说明行楼层，说明行紧贴历史。
        val d = data().copy(
            chats = listOf(
                WxChat(
                    id = "c1", type = WX_CHAT_SINGLE, contactId = "p1",
                    messages = listOf(WxMessage(id = "pm1", senderId = "p1", type = WX_MSG_TEXT, text = "私聊一句", createdAtMillis = 1L)),
                ),
                WxChat(
                    id = "g1", type = WX_CHAT_GROUP, groupName = "老友群", memberIds = listOf("p1"),
                    messages = listOf(WxMessage(id = "gm1", senderId = "p1", type = WX_MSG_TEXT, text = "群里问好", createdAtMillis = 1L)),
                ),
            ),
        )
        val peerGroup = WechatPromptKit.peerGroupHistoryText(d, d.chats.first(), 100, 10, 0)
        val floors = WechatPromptKit.presetModeHeaderFloors(d, d.chats.first(), peerGroup)
        assertEquals(2, floors.size)
        assertTrue(floors[0].content.contains("【TA 参加的群聊记录】"))
        assertFalse(floors[0].content.contains("【聊天记录】以下是"))
        assertTrue(floors[1].content.contains("【聊天记录】以下是「林雨」与阿测的微信私聊记录"))
        assertTrue(floors[1].content.contains("按时间从旧到新"))
        assertTrue(floors[1].content.contains("<wechat> 块是你当时回复的原样"))
        // 没有背景块时只剩说明行楼层。
        val bare = WechatPromptKit.presetModeHeaderFloors(data(), chat(), "")
        assertEquals(1, bare.size)
        assertTrue(bare[0].content.contains("【聊天记录】"))
        // 群聊窗口：说明写的是群聊；成员私聊记录块是背景楼层，说明行楼层在它后面。
        val groupChat = chat().copy(type = WX_CHAT_GROUP, groupName = "一家亲", memberIds = listOf("p1"))
        val memberBlock = WechatPromptKit.groupMemberPrivateHistoryText(d, groupChat, 100)
        assertTrue(memberBlock.contains("林雨"))
        val groupFloors = WechatPromptKit.presetModeHeaderFloors(d, groupChat, "", memberBlock)
        assertEquals(2, groupFloors.size)
        assertTrue(groupFloors[0].content.contains("【群成员与用户的私聊记录】"))
        assertFalse(groupFloors[0].content.contains("【聊天记录】以下是"))
        assertTrue(groupFloors[1].content.contains("【聊天记录】以下是微信群聊「一家亲」的聊天记录"))
        assertFalse(groupFloors[1].content.contains("微信私聊记录"))
    }

    @Test
    fun `header floors order story before world before background and skip the head line`() {
        // 材料 fix 2026-12-27：剧情楼层垫在最前（世界书之前）、世界书楼层垫在背景块之前。
        val d = data()
        val floors = WechatPromptKit.presetModeHeaderFloors(
            d, chat(), "【TA 参加的群聊记录】\n群里聊过",
            memberPrivateText = "【群成员与用户的私聊记录】\n私聊过",
            worldText = "世界书正文",
            storyText = "主角走进书店",
        )
        assertEquals(listOf("wxp-story", "wxp-world", "wxp-bg", "wxp-head"), floors.map { it.id })
        assertTrue(floors[0].content.startsWith("【最近剧情】\n主角走进书店"))
        assertTrue(floors[1].content.startsWith("【世界设定】\n世界书正文"))
        assertTrue(floors[2].content.contains("【TA 参加的群聊记录】"))
        assertTrue(floors[3].content.contains("【聊天记录】以下是"))
        // 历史为空：说明行不插，但正文 / 世界书 / 背景块仍要垫（背景取决于别的会话）。
        val noHistory = WechatPromptKit.presetModeHeaderFloors(
            d, chat(), "群聊背景", worldText = "世界书正文", storyText = "剧情", withHistoryHead = false,
        )
        assertEquals(listOf("wxp-story", "wxp-world", "wxp-bg"), noHistory.map { it.id })
        // 全空返回空表。
        assertTrue(WechatPromptKit.presetModeHeaderFloors(d, chat(), "", withHistoryHead = false).isEmpty())
        // 只有剧情也照垫。
        val storyOnly = WechatPromptKit.presetModeHeaderFloors(d, chat(), "", storyText = "剧情", withHistoryHead = false)
        assertEquals(listOf("wxp-story"), storyOnly.map { it.id })
    }

    @Test
    fun `proxy tail carries the slot rules, the priority line and the balance`() {
        // 代发尾注 = 代发规则槽（用户自定义照用、宏照展开）+ 代发优先级声明 + 零钱。
        val settings = WechatSettings().copy(
            promptPresets = mapOf(WechatPromptSlot.PROXY_SEND.id to listOf(WechatPromptPreset("p1", "我的代发", "按我写的来 {{chatName}}"))),
            promptSelection = mapOf(WechatPromptSlot.PROXY_SEND.id to "p1"),
        )
        val vars = mapOf("user" to "阿测", "chatName" to "林雨")
        val tail = WechatPromptKit.presetModeProxyTail(settings, chat(), vars, "66.66 元")
        assertEquals("按我写的来 林雨", tail.substringBefore("\n\n"))
        assertTrue(tail.contains("只输出「[消息类型]我: 内容」"))
        assertTrue(tail.contains("不写 <CurrentDateTime>"))
        assertTrue(tail.contains("一律忽略"))
        assertTrue(tail.contains("当前零钱：66.66 元"))
        // 没有自定义预设时用内置代发规则。
        val defaultTail = WechatPromptKit.presetModeProxyTail(WechatSettings(), chat(), vars, "0 元")
        assertTrue(defaultTail.contains("代写"))
        assertTrue(defaultTail.contains("当前零钱：0 元"))
    }

    @Test
    fun `legacy peer-group archive migrates 100 to 200 and gains the time window`() = runBlocking {
        // 旧存档：每群条数是旧默认 100、没有时间窗字段（encodeDefaults 会把默认值落盘，
        // 所以「没有时间窗字段」= 出自本版之前的存档）——一次性抬到新默认 200。
        val root = Files.createTempDirectory("wx-peer-mig-")
        val ext = ExtensionSettingsStore(root)
        ext.saveSettings(
            WechatSettingsStore.EXTENSION_ID,
            kotlinx.serialization.json.buildJsonObject {
                put(
                    "settings",
                    kotlinx.serialization.json.buildJsonObject {
                        put("peerGroupHistoryLimit", kotlinx.serialization.json.JsonPrimitive(100))
                    },
                )
            },
        )
        val loaded = WechatSettingsStore(ext).load()
        assertEquals(200, loaded.peerGroupHistoryLimit)
        assertEquals(2, loaded.peerGroupHistoryDays)
        // 新存档：用户自己存的 100 不动。
        val root2 = Files.createTempDirectory("wx-peer-keep-")
        val ext2 = ExtensionSettingsStore(root2)
        val store2 = WechatSettingsStore(ext2)
        store2.save(WechatSettings(peerGroupHistoryLimit = 100))
        assertEquals(100, store2.load().peerGroupHistoryLimit)
        root.toFile().deleteRecursively()
        root2.toFile().deleteRecursively()
        Unit
    }
}
