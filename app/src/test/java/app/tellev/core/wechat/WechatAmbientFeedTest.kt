package app.tellev.core.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 活动群整墙：互动段列出的帖子先剔除，再按 feedLimit 截断；剔除项不占墙的名额。 */
class WechatAmbientFeedTest {

    private fun data(vararg posts: WxFeedPost) = WechatData(
        userInfo = WxUserInfo(nickname = "江棠"),
        nearbyPeople = listOf(WxNearbyPerson(id = "n1", name = "林夏")),
        localFeed = WxLocalFeed(posts = posts.toList()),
    )

    private fun post(id: String, text: String) =
        WxFeedPost(id = id, authorId = "n1", authorKind = WechatLocalFeedOps.KIND_NEARBY, text = text)

    @Test fun `exclude runs before the feed limit`() {
        val text = wechatAmbientFeedText(
            data(post("a", "A"), post("b", "B"), post("c", "C")),
            WxModuleContextSettings(feedLimit = 2),
            excludePostIds = setOf("b"),
        )
        assertTrue(text.contains("A"))
        assertTrue(text.contains("C"))
        assertFalse(text.contains("B"))
        assertEquals(2, text.lines().size)
    }

    @Test fun `all posts excluded yields an empty wall`() {
        val text = wechatAmbientFeedText(
            data(post("a", "A"), post("b", "B")),
            WxModuleContextSettings(feedLimit = 30),
            excludePostIds = setOf("a", "b"),
        )
        assertEquals("", text)
    }

    @Test fun `no exclusion keeps the newest feedLimit posts`() {
        val text = wechatAmbientFeedText(
            data(post("a", "A"), post("b", "B"), post("c", "C")),
            WxModuleContextSettings(feedLimit = 2),
        )
        assertTrue(text.contains("A"))
        assertTrue(text.contains("B"))
        assertFalse(text.contains("C"))
    }
}