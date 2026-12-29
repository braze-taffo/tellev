package app.tellev.core.wechat

import app.tellev.core.prompt.WorldInfoPosition
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 注入钩子（M4 填的契约桩）：微信请求侧强制注入的世界书条目、正文侧的档案合成条目。
 * 都是 WechatComms / WechatStoryBridge 只读调用的纯逻辑，档案数据全在存档里。
 */
class WechatModuleHooksTest {

    private fun contact(
        id: String,
        name: String,
        bookId: String? = null,
        entryId: String? = null,
        nearbySource: String? = null,
    ) = WxContact(
        id = id,
        nickname = name,
        worldBookRef = bookId?.let { WxWorldBookRef(it, entryId.orEmpty()) },
        nearbySource = nearbySource,
    )

    private fun person(
        id: String,
        name: String,
        promotedContactId: String? = null,
        worldBookRef: WxWorldBookRef? = null,
        profile: WxNearbyProfile = WxNearbyProfile(),
        emptyLayers: Boolean = false,
    ) = WxNearbyPerson(
        id = id,
        name = name,
        worldBookRef = worldBookRef,
        profile = profile,
        promotedContactId = promotedContactId,
        interacted = promotedContactId != null,
        persisted = promotedContactId != null,
        mood = if (emptyLayers) null else WxMoodState("平静", "闲着"),
        statusText = if (emptyLayers) "" else "看江",
        recentNotes = if (emptyLayers) emptyList() else listOf("散步"),
    )

    // ------------------------------------------------------------------
    // 微信请求侧：forcedWorldEntries
    // ------------------------------------------------------------------

    @Test fun `forced world entries collect promoted worldbook contacts of that book`() {
        val data = WechatData(
            contacts = listOf(
                contact("c1", "林夏", bookId = "b1", entryId = "e1", nearbySource = "nearby-worldbook"),
                contact("c2", "陈默", bookId = "b2", entryId = "e9", nearbySource = "nearby-worldbook"),
                contact("c3", "苏清", bookId = "b1", entryId = "e2"),
                contact("c4", "阿岚", bookId = "b1", entryId = "e3", nearbySource = "nearby-generated"),
            ),
        )
        // c3 没转正（无 nearbySource）→ 不强制注入；c4 是第 1/3 类转正 → 它挂的条目也算。
        assertEquals(setOf("e1", "e3"), WechatModuleHooks.forcedWorldEntries("s1", "b1", data))
        assertEquals(setOf("e9"), WechatModuleHooks.forcedWorldEntries("s1", "b2", data))
        assertTrue(WechatModuleHooks.forcedWorldEntries("s1", "b3", data).isEmpty())
    }

    @Test fun `forced world entries skips contacts without a reference`() {
        val data = WechatData(contacts = listOf(contact("c1", "路人", nearbySource = "nearby-generated")))
        assertTrue(WechatModuleHooks.forcedWorldEntries("s1", "b1", data).isEmpty())
    }

    // ------------------------------------------------------------------
    // 正文侧：storyArchiveEntries
    // ------------------------------------------------------------------

    @Test fun `story archive injects promoted worldbook entries read live`() = runBlocking {
        val data = WechatData(
            contacts = listOf(
                contact("c1", "林夏", bookId = "b1", entryId = "e1", nearbySource = "nearby-worldbook"),
                contact("c2", "陈默", bookId = "b1", entryId = "e2", nearbySource = "nearby-worldbook"),
            ),
        )
        val entries = WechatModuleHooks.storyArchiveEntries(data) { ref ->
            if (ref.entryId == "e1") "林夏的条目正文" else null
        }
        assertEquals(1, entries.size)
        val entry = entries.single()
        assertEquals("wx-nearby-wb-b1-e1", entry.id)
        assertEquals(listOf("林夏"), entry.keys)
        assertEquals("林夏的条目正文", entry.content)
        assertTrue(entry.constant)
        assertEquals(WorldInfoPosition.AFTER.value, entry.position)
        assertEquals(100_000, entry.insertionOrder)
        assertTrue(entry.ignoreBudget)
        assertTrue(entry.comment.contains("林夏"))
    }

    @Test fun `story archive skips worldbook contacts whose entry is missing or blank`() = runBlocking {
        val data = WechatData(
            contacts = listOf(
                contact("c1", "林夏", bookId = "b1", entryId = "e1", nearbySource = "nearby-worldbook"),
                contact("c2", "陈默", bookId = "b1", entryId = "e2", nearbySource = "nearby-worldbook"),
            ),
        )
        val entries = WechatModuleHooks.storyArchiveEntries(data) { ref ->
            if (ref.entryId == "e1") "  " else null
        }
        assertTrue(entries.isEmpty())
    }

    @Test fun `story archive synthesizes entries for promoted first and third source people`() = runBlocking {
        val data = WechatData(
            contacts = listOf(contact("c1", "林夏", bookId = "b1", entryId = "e1", nearbySource = "nearby-worldbook")),
            nearbyPeople = listOf(
                // 第 2 类世界书角色：走上面的实时读条目通道，不在这里合成。
                person("n1", "苏清", worldBookRef = WxWorldBookRef("b1", "e1")),
                // 第 1/3 类转正：档案在存档里，app 合成。
                person(
                    "n2", "陈默", promotedContactId = "c2",
                    profile = WxNearbyProfile(identity = "赶稿画师", bio = "住在江边"),
                ),
                // 没转正：不进正文。
                person("n3", "阿岚"),
                // 转正但档案与心情层全空：没有可注入的内容，跳过。
                person("n4", "小何", promotedContactId = "c4", emptyLayers = true),
            ),
        )
        val entries = WechatModuleHooks.storyArchiveEntries(data) { null }
        assertEquals(1, entries.size)
        val entry = entries.single()
        assertEquals("wx-nearby-archive-n2", entry.id)
        assertEquals(listOf("陈默"), entry.keys)
        assertTrue(entry.content.contains("身份：赶稿画师"))
        // V2 §5.3：正文档案条目只写明面与性格——背景（隐藏层）与来意 / 秘密不进正文。
        assertFalse(entry.content.contains("背景"))
        assertFalse(entry.content.contains("来意"))
        assertTrue(entry.content.contains("心情：平静（闲着）"))
        assertTrue(entry.content.contains("最近：看江"))
        assertTrue(entry.constant)
        assertTrue(entry.ignoreBudget)
        assertEquals(WorldInfoPosition.AFTER.value, entry.position)
    }

    @Test fun `story archive is empty without nearby people`() = runBlocking {
        assertTrue(WechatModuleHooks.storyArchiveEntries(WechatData()).isEmpty())
    }
}
