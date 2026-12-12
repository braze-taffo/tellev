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
        assertEquals(WechatSettings(), WechatSettingsStore(ExtensionSettingsStore(root)).load())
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
}
