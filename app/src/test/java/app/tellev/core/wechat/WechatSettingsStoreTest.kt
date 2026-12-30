package app.tellev.core.wechat

import app.tellev.core.extension.ExtensionSettingsStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class WechatSettingsStoreTest {
    private val root = Files.createTempDirectory("tellev-wechat-settings-")
    @After fun clean() { root.toFile().deleteRecursively() }

    @Test fun `a story filter that carries nothing goes back to whole floors`() {
        fun pair(filter: String, tags: String) = WechatSessionSettings(storyContextFilter = filter, storyContextFilterTags = tags)
        // 旧版本种下的示例对（整层 + content），以及早先迁移写成的「只保留标签内 + 空标签」。
        assertEquals(pair(WX_STORY_FILTER_ALL, ""), pair(WX_STORY_FILTER_ALL, "content").withoutEmptyStoryFilter())
        assertEquals(pair(WX_STORY_FILTER_ALL, ""), pair(WX_STORY_FILTER_INSIDE, "").withoutEmptyStoryFilter())
        assertEquals(pair(WX_STORY_FILTER_ALL, ""), pair(WX_STORY_FILTER_INSIDE, "  ").withoutEmptyStoryFilter())
        // 用户自己选的组合原样保留。
        assertEquals(pair(WX_STORY_FILTER_INSIDE, "<content>"), pair(WX_STORY_FILTER_INSIDE, "<content>").withoutEmptyStoryFilter())
        assertEquals(pair(WX_STORY_FILTER_OUTSIDE, ""), pair(WX_STORY_FILTER_OUTSIDE, "").withoutEmptyStoryFilter())
        assertEquals(pair(WX_STORY_FILTER_ALL, "<content>"), pair(WX_STORY_FILTER_ALL, "<content>").withoutEmptyStoryFilter())
    }

    @Test fun `missing settings load as the defaults`() = runBlocking {
        val loaded = WechatSettingsStore(ExtensionSettingsStore(root)).load()
        assertEquals(WechatSettings(), loaded)
        // 拆分默认（2026-12-25）：刷新心情聊天记录开 / 世界书关；生成新人聊天记录关 / 动态开。
        assertEquals(true, loaded.refreshContext.chats)
        assertEquals(false, loaded.refreshContext.worldBook)
        // 刷新心情每会话默认取最近 100 条（2026-12-28 上调，旧默认 20）。
        assertEquals(100, loaded.refreshContext.chatLimit)
        assertEquals(false, loaded.nearbyContext.chats)
        assertEquals(true, loaded.nearbyContext.feed)
        // 刷新串行默认开（2026-12-25）：先创建人再刷心情。
        assertEquals(true, loaded.nearbySerialRefresh)
    }

    @Test fun `save then load roundtrips all fields`() = runBlocking {
        val store = WechatSettingsStore(ExtensionSettingsStore(root))
        val settings = WechatSettings(
            apiMode = WX_API_CUSTOM,
            customProviderId = "custom:abc",
            promptPresets = mapOf(
                WechatPromptSlot.SINGLE.id to listOf(WechatPromptPreset("p-1", "我的单聊", "单聊")),
            ),
            promptSelection = mapOf(WechatPromptSlot.SINGLE.id to "p-1"),
            worldBookIds = listOf("w1", "w2"),
            worldBookCharLimit = 8000,
            worldBookExcludedEntries = mapOf("w1" to listOf("0", "3")),
            includeStoryContext = false,
            storyContextFloors = 5,
            storyContextFilter = WX_STORY_FILTER_INSIDE,
            storyContextFilterTags = "content, dream_body",
            historyMessageLimit = 20,
            temperature = 0.9,
            topP = 0.95,
            maxTokens = 512,
        )
        store.save(settings)
        assertEquals(settings, store.load())
    }

    @Test fun `prompt texts stored by builds before presets are ignored, not migrated`() = runBlocking {
        val base = ExtensionSettingsStore(root)
        base.saveSettings("wechat", buildJsonObject {
            put("settings", buildJsonObject {
                put("jailbreakPrompt", JsonPrimitive("旧破限"))
                put("storyWechatPrompt", JsonPrimitive("旧的正文提示词"))
                put("promptsInitialized", JsonPrimitive(true))
                put("promptSeedVersion", JsonPrimitive(3))
            })
        })
        // The module had not shipped: the slots simply start on their built-in texts.
        assertEquals(WechatSettings(), WechatSettingsStore(base).load())
    }

    @Test fun `unrelated extension settings are not clobbered`() = runBlocking {
        val base = ExtensionSettingsStore(root)
        base.saveSettings("other_ext", buildJsonObject {
            put("keep", JsonPrimitive(7))
        })
        WechatSettingsStore(base).save(WechatSettings(customBaseUrl = "https://example.com"))
        assertEquals(
            7,
            base.getSettings("other_ext")["keep"]!!.toString().toInt(),
        )
        assertTrue(base.getSettings("wechat")["settings"].toString().contains("example.com"))
    }

    @Test fun `legacy stored default of 40 chat history messages migrates to 200 once`() = runBlocking {
        val base = ExtensionSettingsStore(root)
        // 旧版存档：聊天窗口注入条数只有旧默认 40 可存（没有 UI），且没有朋友圈时间范围字段。
        base.saveSettings("wechat", buildJsonObject {
            put("settings", buildJsonObject {
                put("historyMessageLimit", JsonPrimitive(40))
            })
        })
        assertEquals(200, WechatSettingsStore(base).load().historyMessageLimit)
        // 用户在本版里自己存的 40（朋友圈时间范围字段已在盘上）不再被动。
        WechatSettingsStore(base).save(WechatSettings(historyMessageLimit = 40, momentsHistoryDays = 1))
        assertEquals(40, WechatSettingsStore(base).load().historyMessageLimit)
    }

    @Test fun `legacy zero media prompt count migrates to the switch being off`() = runBlocking {
        val base = ExtensionSettingsStore(root)
        base.saveSettings("wechat", buildJsonObject {
            put("settings", buildJsonObject {
                put("mediaPromptFullCount", JsonPrimitive(0))
            })
        })
        val migrated = WechatSettingsStore(base).load()
        assertEquals(false, migrated.mediaPromptFullEnabled)
        assertEquals(3, migrated.mediaPromptFullCount)
        assertEquals(0, migrated.effectiveMediaPromptFullCount)
    }

    @Test fun `legacy media prompt count in range stays on`() = runBlocking {
        val base = ExtensionSettingsStore(root)
        base.saveSettings("wechat", buildJsonObject {
            put("settings", buildJsonObject {
                put("mediaPromptFullCount", JsonPrimitive(5))
            })
        })
        val loaded = WechatSettingsStore(base).load()
        assertEquals(true, loaded.mediaPromptFullEnabled)
        assertEquals(5, loaded.mediaPromptFullCount)
        assertEquals(5, loaded.effectiveMediaPromptFullCount)
        // 开关关掉后请求组装拿到的有效条数是 0（不截断）。
        assertEquals(0, loaded.copy(mediaPromptFullEnabled = false).effectiveMediaPromptFullCount)
    }

    @Test fun `legacy single custom api fields migrate into the first profile`() = runBlocking {
        val base = ExtensionSettingsStore(root)
        base.saveSettings("wechat", buildJsonObject {
            put("settings", buildJsonObject {
                put("apiMode", JsonPrimitive(WX_API_CUSTOM))
                put("customBaseUrl", JsonPrimitive("https://relay.example.com/v1"))
                put("customModel", JsonPrimitive("gpt-x"))
                put("customModelsPath", JsonPrimitive("/v1/models"))
                put("customChatPath", JsonPrimitive("/v1/chat/completions"))
            })
        })
        val settings = WechatSettingsStore(base).load()
        assertEquals(1, settings.customApiProfiles.size)
        val profile = settings.customApiProfiles.single()
        assertEquals(WX_API_LEGACY_PROFILE_ID, profile.id)
        assertEquals("https://relay.example.com/v1", profile.baseUrl)
        assertEquals("gpt-x", profile.model)
        assertEquals(WX_API_LEGACY_PROFILE_ID, settings.customActiveProfileId)
        // 旧字段原样保留：降级回旧版仍能读到同一份配置。
        assertEquals("gpt-x", settings.customModel)
    }

    @Test fun `legacy call prompt tier follows the single chat tier`() = runBlocking {
        val imageStore = ExtensionSettingsStore(root)
        imageStore.saveSettings("wechat", buildJsonObject {
            put("settings", buildJsonObject {
                put("promptTiers", buildJsonObject {
                    put(WechatPromptSlot.SINGLE.id, JsonPrimitive(WX_TIER_IMAGE))
                    put(WechatPromptSlot.GROUP.id, JsonPrimitive(WX_TIER_IMAGE))
                })
            })
        })
        // 生图版老用户：call 槽分档位前没有记录，升级后按单聊档位补成生图版（通话照旧有画面）。
        val imageLoaded = WechatSettingsStore(imageStore).load()
        assertEquals(WX_TIER_IMAGE, imageLoaded.slotTier(WechatPromptSlot.CALL))
        assertTrue(imageLoaded.promptText(WechatPromptSlot.CALL).contains("[img_Declare]"))

        val textStore = ExtensionSettingsStore(root)
        textStore.saveSettings("wechat", buildJsonObject {
            put("settings", buildJsonObject {
                put("promptTiers", buildJsonObject {
                    put(WechatPromptSlot.SINGLE.id, JsonPrimitive(WX_TIER_TEXT))
                })
            })
        })
        assertEquals(WX_TIER_TEXT, WechatSettingsStore(textStore).load().slotTier(WechatPromptSlot.CALL))

        val pickedStore = ExtensionSettingsStore(root)
        pickedStore.saveSettings("wechat", buildJsonObject {
            put("settings", buildJsonObject {
                put("promptTiers", buildJsonObject {
                    put(WechatPromptSlot.SINGLE.id, JsonPrimitive(WX_TIER_IMAGE))
                    put(WechatPromptSlot.CALL.id, JsonPrimitive(WX_TIER_TEXT))
                })
            })
        })
        // 已经自己选过 call 档位的存档不动。
        assertEquals(WX_TIER_TEXT, WechatSettingsStore(pickedStore).load().slotTier(WechatPromptSlot.CALL))
    }

    @Test fun `existing custom api profiles are never re-migrated`() = runBlocking {
        val base = ExtensionSettingsStore(root)
        val store = WechatSettingsStore(base)
        val profile = WxCustomApiProfile(id = "abc", name = "配置 2", baseUrl = "https://a/v1", model = "m")
        store.save(WechatSettings(
            apiMode = WX_API_CUSTOM,
            customApiProfiles = listOf(profile),
            customActiveProfileId = "abc",
        ))
        val loaded = store.load()
        assertEquals(listOf(profile), loaded.customApiProfiles)
        assertEquals("abc", loaded.customActiveProfileId)
    }

    @Test fun `custom api key secret ids isolate profiles but reuse the legacy id`() {
        assertEquals("wechat-custom-api-key", customApiSecretId(WX_API_LEGACY_PROFILE_ID))
        assertEquals("wechat-custom-api-key-abc", customApiSecretId("abc"))
    }

    @Test fun `extra body json roundtrips per profile and old archives default to blank`() = runBlocking {
        val base = ExtensionSettingsStore(root)
        val store = WechatSettingsStore(base)
        store.save(WechatSettings(
            apiMode = WX_API_CUSTOM,
            customApiProfiles = listOf(
                WxCustomApiProfile(id = "a", name = "A", extraBodyJson = "{\"reasoning_effort\":\"low\"}"),
                WxCustomApiProfile(id = "b", name = "B"),
            ),
            customActiveProfileId = "a",
        ))
        val loaded = store.load()
        assertEquals("{\"reasoning_effort\":\"low\"}", loaded.customApiProfiles[0].extraBodyJson)
        // 旧存档（写入该字段之前）不带 extraBodyJson，反序列化落默认空串。
        assertEquals("", loaded.customApiProfiles[1].extraBodyJson)
    }

    @Test fun `nearby context chats true from the all-on era migrates to false once`() = runBlocking {
        val base = ExtensionSettingsStore(root)
        // 首版存档：附近通道材料全开落盘（含 chats=true），没有迁移标记键。
        base.saveSettings("wechat", buildJsonObject {
            put("settings", buildJsonObject {
                put("nearbyContext", buildJsonObject {
                    put("chats", JsonPrimitive(true))
                    put("character", JsonPrimitive(true))
                })
            })
        })
        val migrated = WechatSettingsStore(base).load()
        assertEquals(false, migrated.nearbyContext.chats)
        assertEquals(true, migrated.nearbyCtxDefaultsMigrated)
        // 新存档（encodeDefaults 把标记键落盘）不再被动：用户自己开的 true 原样保留。
        WechatSettingsStore(base).save(migrated.copy(nearbyContext = migrated.nearbyContext.copy(chats = true)))
        assertEquals(true, WechatSettingsStore(base).load().nearbyContext.chats)
    }

    @Test fun `nearby context defaults migration leaves fresh archives and map context alone`() = runBlocking {
        val base = ExtensionSettingsStore(root)
        val store = WechatSettingsStore(base)
        // 默认设置 save→load 往返不变（标记键已在盘上，迁移不触发）。
        store.save(WechatSettings())
        assertEquals(WechatSettings(), store.load())
        // 地图通道的 chats=false 从来不是迁移对象；没写 nearbyContext 的旧档也不动。
        base.saveSettings("wechat", buildJsonObject {
            put("settings", buildJsonObject {
                put("mapContext", buildJsonObject { put("chats", JsonPrimitive(false)) })
            })
        })
        val loaded = WechatSettingsStore(base).load()
        assertEquals(false, loaded.mapContext.chats)
        assertEquals(false, loaded.nearbyContext.chats)
        // 标记没打（本次没东西可纠），下次存档后照样走正常路径。
        assertEquals(false, loaded.nearbyCtxDefaultsMigrated)
    }

    @Test fun `legacy refresh chat limit of 20 migrates to 100 once`() = runBlocking {
        val base = ExtensionSettingsStore(root)
        // 旧版存档：refreshContext.chatLimit 停在旧默认 20，没有迁移标记键。
        base.saveSettings("wechat", buildJsonObject {
            put("settings", buildJsonObject {
                put("refreshContext", buildJsonObject {
                    put("chats", JsonPrimitive(true))
                    put("chatLimit", JsonPrimitive(20))
                })
            })
        })
        val migrated = WechatSettingsStore(base).load()
        assertEquals(100, migrated.refreshContext.chatLimit)
        assertTrue(migrated.refreshChatLimitMigrated)
        // 新存档（encodeDefaults 把标记键落盘）不再被动：用户自己改回 20 原样保留。
        WechatSettingsStore(base).save(migrated.copy(refreshContext = migrated.refreshContext.copy(chatLimit = 20)))
        assertEquals(20, WechatSettingsStore(base).load().refreshContext.chatLimit)
    }

    @Test fun `world book strip scripts switch roundtrips and old archives default to off`() = runBlocking {
        val base = ExtensionSettingsStore(root)
        val store = WechatSettingsStore(base)
        // 往返：开关打开再读回来还是开。
        store.save(WechatSettings(worldBookStripScripts = true))
        assertEquals(true, store.load().worldBookStripScripts)
        // 旧存档没有这个字段：走数据类默认值（2026-12-30 起默认关）。
        base.saveSettings("wechat", buildJsonObject {
            put("settings", buildJsonObject {
                put("worldBookCharLimit", JsonPrimitive(50000))
            })
        })
        assertEquals(false, WechatSettingsStore(base).load().worldBookStripScripts)
    }

    @Test fun `world book switches default to off and the character linked book is checked once`() {
        assertEquals(false, WechatSettings().worldBookStripScripts)
        assertEquals(false, WechatSettings().worldBookAlwaysInject)
        assertEquals(false, WechatSessionSettings().worldBookAlwaysInject)
        // 未迁移会话：角色卡关联世界书补进勾选并置位。
        val fresh = WechatSessionSettings().withLinkedWorldBookDefaulted("book-linked")
        assertEquals(listOf("book-linked"), fresh.worldBookIds)
        assertTrue(fresh.linkedWorldBookDefaulted)
        // 原有勾选保留；已勾的不重复加。
        assertEquals(
            listOf("a", "book-linked"),
            WechatSessionSettings(worldBookIds = listOf("a")).withLinkedWorldBookDefaulted("book-linked").worldBookIds,
        )
        assertEquals(
            listOf("a", "book-linked"),
            WechatSessionSettings(worldBookIds = listOf("a", "book-linked"))
                .withLinkedWorldBookDefaulted("book-linked").worldBookIds,
        )
        // 没有关联书时只置位，不动勾选。
        val none = WechatSessionSettings(worldBookIds = listOf("a")).withLinkedWorldBookDefaulted(null)
        assertEquals(listOf("a"), none.worldBookIds)
        assertTrue(none.linkedWorldBookDefaulted)
        // 已迁移过：用户取消勾选后不再自动加回。
        assertEquals(emptyList<String>(), fresh.copy(worldBookIds = emptyList()).withLinkedWorldBookDefaulted("book-linked").worldBookIds)
    }
}
