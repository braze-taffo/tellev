package app.tellev.core.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 同城动态墙（M6）的纯逻辑：生成协议的解析（作者校验 / 去重 / 30 条上限）、用户发帖、
 * 点赞、评论与作者回复、互动建档提示、作者显示名与打招呼资格。
 */
class WechatLocalFeedOpsTest {

    private val now = 1_763_600_000_000L

    private val person = WxNearbyPerson(id = "n1", name = "林夏", source = "generated", placeId = "p1")
    private val contact = WxContact(id = "阿澄", nickname = "阿澄", persona = "青梅竹马，话多")

    private fun dataWith(
        posts: List<WxFeedPost> = emptyList(),
        people: List<WxNearbyPerson> = listOf(person),
        contacts: List<WxContact> = listOf(contact),
    ): WechatData = WechatData(
        userInfo = WxUserInfo(nickname = "江棠"),
        nearbyPeople = people,
        contacts = contacts,
        localFeed = WxLocalFeed(posts = posts),
        nowMillis = now,
    )

    private val authors = mapOf(
        "n1" to WechatLocalFeedOps.FeedAuthor(id = "n1", name = "林夏", kind = WechatLocalFeedOps.KIND_NEARBY),
        "阿澄" to WechatLocalFeedOps.FeedAuthor(id = "阿澄", name = "阿澄", kind = WechatLocalFeedOps.KIND_CONTACT),
    )

    private fun reply(vararg posts: String) = """{"posts":[${posts.joinToString(",")}]}"""

    // ----------------------------------------------------------------------
    // 生成协议
    // ----------------------------------------------------------------------

    @Test fun `feed prompt carries authors, places, events and day part`() {
        val prompt = WechatLocalFeedOps.buildFeedPrompt(
            inputs = WechatLocalFeedOps.FeedInputs(
                worldBackground = "滨江市，现代都市",
                authorsDigest = "* n1｜林夏｜猫咖啡的店员",
                localEvents = "- 今晚广场有夜市",
                placeDigest = "- p1：猫咖啡（cafe）",
                myIdentity = "江棠",
                dayPart = "晚上",
            ),
            count = 5,
        )
        assertTrue(prompt.contains("生成 5 条动态"))
        assertTrue(prompt.contains("n1｜林夏"))
        assertTrue(prompt.contains("今晚广场有夜市"))
        assertTrue(prompt.contains("晚上"))
        assertTrue(prompt.contains("imagePrompt"))
    }

    @Test fun `parse keeps only known authors with valid places`() {
        val drafts = WechatLocalFeedOps.parseFeedDrafts(
            reply = reply(
                """{"authorId":"n1","text":"新豆子到了","imagePrompt":"coffee beans","placeId":"p1"}""",
                """{"authorId":"路人","text":"不认识的人"}""",
                """{"authorId":"n1","text":"   "}""",
                """{"authorId":"阿澄","text":"来猫咖啡？","placeId":"不存在"}""",
            ),
            authors = authors,
            validPlaceIds = setOf("p1"),
        )
        assertEquals(2, drafts.size)
        assertEquals(WechatLocalFeedOps.KIND_NEARBY, drafts[0].authorKind)
        assertEquals("p1", drafts[0].placeId)
        assertEquals(WechatLocalFeedOps.KIND_CONTACT, drafts[1].authorKind)
        assertEquals("", drafts[1].placeId)
    }

    @Test fun `parse drops duplicate author with same text`() {
        val drafts = WechatLocalFeedOps.parseFeedDrafts(
            reply = reply(
                """{"authorId":"n1","text":"今天好累"}""",
                """{"authorId":"n1","text":"今天好累"}""",
                """{"authorId":"阿澄","text":"今天好累"}""",
            ),
            authors = authors,
        )
        assertEquals(2, drafts.size)
        assertTrue(drafts.all { it.text == "今天好累" })
    }

    @Test fun `bad json yields no drafts`() {
        assertTrue(WechatLocalFeedOps.parseFeedDrafts("抱歉我不会", authors).isEmpty())
        assertTrue(WechatLocalFeedOps.parseFeedDrafts("""{"posts":[]}""", authors).isEmpty())
    }

    @Test fun `refresh puts new posts first and caps at 30`() {
        val old = (1..35).map { WxFeedPost(id = "old-$it", authorId = "n1", text = "旧帖$it", createdAtMillis = now - it) }
        val drafts = listOf(
            WechatLocalFeedOps.FeedDraft(authorId = "n1", authorKind = WechatLocalFeedOps.KIND_NEARBY, text = "新帖A"),
            WechatLocalFeedOps.FeedDraft(authorId = "阿澄", authorKind = WechatLocalFeedOps.KIND_CONTACT, text = "新帖B"),
        )
        val updated = WechatLocalFeedOps.applyFeedRefresh(dataWith(posts = old), drafts, now)
        val posts = updated.localFeed!!.posts
        assertEquals(30, posts.size)
        assertEquals("新帖A", posts[0].text)
        assertEquals("新帖B", posts[1].text)
        assertTrue(posts[0].fromAi)
        assertEquals("旧帖1", posts[2].text)
        assertNull(posts.lastOrNull { it.id == "old-29" })
    }

    // ----------------------------------------------------------------------
    // 配图落档
    // ----------------------------------------------------------------------

    @Test fun `chatContactIdFor resolves contact and promoted nearby authors`() {
        val promoted = WxNearbyPerson(id = "n2", name = "苏清", source = "generated", promotedContactId = "c-n2")
        val data = dataWith(people = listOf(person, promoted))
        val contactPost = WxFeedPost(id = "a", authorId = "阿澄", authorKind = WechatLocalFeedOps.KIND_CONTACT, text = "x")
        val promotedPost = WxFeedPost(id = "b", authorId = "n2", authorKind = WechatLocalFeedOps.KIND_NEARBY, text = "y")
        val unpromotedPost = WxFeedPost(id = "c", authorId = "n1", authorKind = WechatLocalFeedOps.KIND_NEARBY, text = "z")
        val mePost = WxFeedPost(id = "d", authorId = WX_ME, authorKind = WechatLocalFeedOps.KIND_ME, text = "w")
        val deletedContactPost = WxFeedPost(id = "e", authorId = "阿澄", authorKind = WechatLocalFeedOps.KIND_CONTACT, text = "v")
        assertEquals("阿澄", WechatLocalFeedOps.chatContactIdFor(data, contactPost))
        assertEquals("c-n2", WechatLocalFeedOps.chatContactIdFor(data, promotedPost))
        assertNull(WechatLocalFeedOps.chatContactIdFor(data, unpromotedPost))
        assertNull(WechatLocalFeedOps.chatContactIdFor(data, mePost))
        // 联系人已被删：返回 null，调用方可回退提示。
        assertNull(WechatLocalFeedOps.chatContactIdFor(dataWith(contacts = emptyList()), deletedContactPost))
    }

    @Test fun `postsAwaitingImage selects prompted posts without a path and skips attempted`() {
        val posts = listOf(
            WxFeedPost(id = "a", authorId = "n1", text = "有提示词", imagePrompt = "coffee shop"),
            WxFeedPost(id = "b", authorId = "n1", text = "已落图", imagePrompt = "coffee shop", imagePath = "user/avatars/avai-1.png"),
            WxFeedPost(id = "c", authorId = "n1", text = "没提示词"),
            WxFeedPost(id = "d", authorId = "n1", text = "失败过", imagePrompt = "night market"),
        )
        val pending = WechatLocalFeedOps.postsAwaitingImage(dataWith(posts = posts), attempted = setOf("d"))
        assertEquals(listOf("a"), pending.map { it.id })
    }

    @Test fun `withPostImage fills the path once and ignores missing posts`() {
        val posts = listOf(
            WxFeedPost(id = "a", authorId = "n1", text = "有提示词", imagePrompt = "coffee"),
            WxFeedPost(id = "b", authorId = "n1", text = "其它"),
        )
        val base = dataWith(posts = posts)
        val updated = WechatLocalFeedOps.withPostImage(base, "a", "user/avatars/avai-a.png")
        assertEquals("user/avatars/avai-a.png", updated.localFeed!!.posts.first { it.id == "a" }.imagePath)
        assertNull(updated.localFeed!!.posts.first { it.id == "b" }.imagePath)
        // 已落图的不再覆盖；不存在的帖是 no-op。
        val again = WechatLocalFeedOps.withPostImage(updated, "a", "user/avatars/avai-other.png")
        assertEquals("user/avatars/avai-a.png", again.localFeed!!.posts.first { it.id == "a" }.imagePath)
        assertEquals(updated, WechatLocalFeedOps.withPostImage(updated, "missing", "x.png"))
        assertEquals(updated, WechatLocalFeedOps.withPostImage(updated, "b", "  "))
    }

    // ----------------------------------------------------------------------
    // 用户动作
    // ----------------------------------------------------------------------

    @Test fun `user post lands at front as me`() {
        val updated = WechatLocalFeedOps.withUserPost(
            dataWith(posts = listOf(WxFeedPost(id = "p0", authorId = "n1", text = "AI帖"))),
            text = "  谁知道今晚夜市几点开  ",
            placeId = "p1",
            nowMillis = now,
        )
        val posts = updated.localFeed!!.posts
        assertEquals(2, posts.size)
        val mine = posts.first()
        assertEquals(WX_ME, mine.authorId)
        assertEquals(WechatLocalFeedOps.KIND_ME, mine.authorKind)
        assertEquals("谁知道今晚夜市几点开", mine.text)
        assertEquals("p1", mine.placeId)
        assertFalse(mine.fromAi)
    }

    @Test fun `blank user post is a no-op`() {
        val before = dataWith()
        assertEquals(before, WechatLocalFeedOps.withUserPost(before, "   ", "", now))
    }

    @Test fun `like toggles me in and out`() {
        val post = WxFeedPost(id = "p1", authorId = "n1", text = "hi")
        val liked = WechatLocalFeedOps.withToggledLike(dataWith(posts = listOf(post)), "p1")
        assertEquals(listOf(WX_ME), liked.localFeed!!.posts.single().likes)
        val unliked = WechatLocalFeedOps.withToggledLike(liked, "p1")
        assertTrue(unliked.localFeed!!.posts.single().likes.isEmpty())
        // 帖子不在档：原样返回。
        assertEquals(liked, WechatLocalFeedOps.withToggledLike(liked, "missing"))
    }

    @Test fun `user comment lands and author replies follow with fromAi`() {
        val post = WxFeedPost(id = "p1", authorId = "n1", authorKind = WechatLocalFeedOps.KIND_NEARBY, text = "新豆子到了")
        val commented = WechatLocalFeedOps.withUserComment(dataWith(posts = listOf(post)), "p1", "求带一杯", now)
        with(commented.localFeed!!.posts.single()) {
            assertEquals(1, comments.size)
            assertEquals(WX_ME, comments[0].authorId)
            assertEquals(WechatLocalFeedOps.KIND_ME, comments[0].authorKind)
            assertFalse(comments[0].fromAi)
        }
        val replied = WechatLocalFeedOps.withAuthorReplies(
            commented, "p1", listOf("在店里等你", "顺便给你留块蛋糕"), now,
        )
        with(replied.localFeed!!.posts.single()) {
            assertEquals(3, comments.size)
            assertEquals("在店里等你", comments[1].text)
            assertEquals("n1", comments[1].authorId)
            assertEquals(WechatLocalFeedOps.KIND_NEARBY, comments[1].authorKind)
            assertTrue(comments[1].fromAi)
        }
        // 帖子不在档：原样返回。
        assertEquals(replied, WechatLocalFeedOps.withAuthorReplies(replied, "missing", listOf("x"), now))
    }

    @Test fun `comment replies parse at most two non-blank texts`() {
        val parsed = WechatLocalFeedOps.parseCommentReplies(
            """{"comments":[{"text":"在店里等你"},{"text":"  "},{"text":"给你留块蛋糕"},{"text":"多的不要"}]}""",
        )
        assertEquals(2, parsed.size)
        assertEquals("在店里等你", parsed[0])
        assertEquals("给你留块蛋糕", parsed[1])
        assertTrue(WechatLocalFeedOps.parseCommentReplies("好的呀").isEmpty())
    }

    @Test fun `feed chat note lands on nearby person only and is capped`() {
        val data = dataWith(people = listOf(person.copy(recentNotes = listOf("a", "b", "c", "d"))))
        val updated = WechatLocalFeedOps.withFeedChatNote(data, "n1")
        with(updated.nearbyPeople.single()) {
            assertTrue(interacted)
            assertEquals(WechatLocalFeedOps.MAX_RECENT_NOTES, recentNotes.size)
            assertEquals("和用户在动态下聊了几句", recentNotes.first())
        }
        // 联系人 / 未知 id：原样返回。
        assertEquals(updated, WechatLocalFeedOps.withFeedChatNote(updated, "阿澄"))
    }

    // ----------------------------------------------------------------------
    // 展示辅助
    // ----------------------------------------------------------------------

    @Test fun `author name resolves me, contact and nearby, null when gone`() {
        val data = dataWith()
        assertEquals("江棠", WechatLocalFeedOps.authorName(data, WX_ME, WechatLocalFeedOps.KIND_ME))
        assertEquals("阿澄", WechatLocalFeedOps.authorName(data, "阿澄", WechatLocalFeedOps.KIND_CONTACT))
        assertEquals("林夏", WechatLocalFeedOps.authorName(data, "n1", WechatLocalFeedOps.KIND_NEARBY))
        assertNull(WechatLocalFeedOps.authorName(data, "ghost", WechatLocalFeedOps.KIND_NEARBY))
    }

    @Test fun `greet only for unpromoted nearby authors`() {
        val promoted = person.copy(promotedContactId = "阿澄")
        val post = WxFeedPost(id = "p1", authorId = "n1", authorKind = WechatLocalFeedOps.KIND_NEARBY, text = "hi")
        assertTrue(WechatLocalFeedOps.canGreetAuthor(dataWith(), post))
        assertFalse(WechatLocalFeedOps.canGreetAuthor(dataWith(people = listOf(promoted)), post))
        assertFalse(
            WechatLocalFeedOps.canGreetAuthor(
                dataWith(),
                post.copy(authorId = "阿澄", authorKind = WechatLocalFeedOps.KIND_CONTACT),
            ),
        )
        assertFalse(
            WechatLocalFeedOps.canGreetAuthor(
                dataWith(),
                post.copy(authorId = WX_ME, authorKind = WechatLocalFeedOps.KIND_ME),
            ),
        )
    }
}
