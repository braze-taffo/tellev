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

    private val person = WxNearbyPerson(id = "n1", name = "林夏", source = "generated", placeName = "猫咖啡")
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

    private val roster = listOf(
        WechatLocalFeedOps.RosterEntry(id = "n1", name = "林夏", kind = WechatLocalFeedOps.KIND_NEARBY),
        WechatLocalFeedOps.RosterEntry(id = "阿澄", name = "阿澄", kind = WechatLocalFeedOps.KIND_CONTACT),
    )

    private fun reply(vararg posts: String) = """{"posts":[${posts.joinToString(",")}]}"""

    // ----------------------------------------------------------------------
    // 生成协议
    // ----------------------------------------------------------------------

    @Test fun `feed prompt carries authors, places, events and day part`() {
        val prompt = WechatLocalFeedOps.buildFeedPrompt(
            inputs = WechatLocalFeedOps.FeedInputs(
                authorsDigest = "* 林夏，身份 店员｜猫咖啡的店员",
                localEvents = "- 今晚广场有夜市",
                placeDigest = "- 猫咖啡（cafe）",
                dayPart = "晚上",
            ),
            count = 5,
            myName = "江棠",
            ctx = WxModuleContext(character = "滨江市，现代都市", me = "江棠"),
        ).joined()
        assertTrue(prompt.contains("生成 5 条动态"))
        assertTrue(prompt.contains("林夏"))
        assertTrue(prompt.contains("今晚广场有夜市"))
        assertTrue(prompt.contains("晚上"))
        assertTrue(prompt.contains("imagePrompt"))
        // 背景材料走 ctx（拍板 #5），标题用 WxModuleContext 的段名。
        assertTrue(prompt.contains("【世界观（角色卡）】"))
        assertTrue(prompt.contains("滨江市，现代都市"))
        // 不要替用户发帖一句用 myName。
        assertTrue(prompt.contains("不要替用户（江棠）发帖"))
    }

    @Test fun `feed prompt text tier omits media fields and asks for none`() {
        val prompt = WechatLocalFeedOps.buildFeedPrompt(
            inputs = WechatLocalFeedOps.FeedInputs(),
            count = 4,
            myName = "江棠",
            tier = WX_TIER_TEXT,
        ).joined()
        assertTrue(prompt.contains("不配图也不配视频"))
        assertFalse(prompt.contains("imagePrompt"))
        assertFalse(prompt.contains("videoPrompt"))
    }

    @Test fun `feed prompt video tier asks for videoPrompt only`() {
        val prompt = WechatLocalFeedOps.buildFeedPrompt(
            inputs = WechatLocalFeedOps.FeedInputs(),
            count = 4,
            myName = "江棠",
            tier = WX_TIER_VIDEO,
        ).joined()
        assertTrue(prompt.contains("videoPrompt"))
        assertFalse(prompt.contains("imagePrompt"))
    }

    @Test fun `parse by tier picks the matching media field`() {
        val raw = reply(
            """{"author":"林夏","text":"夜景","imagePrompt":"neon street","videoPrompt":"neon street loop"}""",
            """{"author":"阿澄","text":"只有图","imagePrompt":"coffee bean"}""",
        )
        val text = WechatLocalFeedOps.parseFeedDrafts(raw, roster, tier = WX_TIER_TEXT)
        assertTrue(text.all { it.imagePrompt.isBlank() && it.mediaType == WX_MSG_IMAGE })
        val image = WechatLocalFeedOps.parseFeedDrafts(raw, roster, tier = WX_TIER_IMAGE)
        assertEquals("neon street", image[0].imagePrompt)
        assertEquals(WX_MSG_IMAGE, image[0].mediaType)
        val video = WechatLocalFeedOps.parseFeedDrafts(raw, roster, tier = WX_TIER_VIDEO)
        assertEquals("neon street loop", video[0].imagePrompt)
        assertEquals(WX_MSG_VIDEO, video[0].mediaType)
        // 视频版不认 imagePrompt：第二条没有视频提示词，就不带媒体。
        assertEquals("", video[1].imagePrompt)
    }

    @Test fun `parse keeps only known authors with valid places`() {
        val drafts = WechatLocalFeedOps.parseFeedDrafts(
            reply = reply(
                """{"author":"林夏","text":"新豆子到了","imagePrompt":"coffee beans","placeName":"猫咖啡"}""",
                // 名字解析：唯一包含匹配也算；对不回名单的（含旧 authorId 形态）丢。
                """{"author":"夏","text":"包含匹配也算我"}""",
                """{"authorId":"n1","text":"旧协议 id 形态对不回名字"}""",
                """{"author":"路人","text":"不认识的人"}""",
                """{"author":"阿澄","text":"来猫咖啡？","placeName":"不存在"}""",
            ),
            roster = roster,
            validPlaceNames = setOf("猫咖啡"),
        )
        assertEquals(3, drafts.size)
        assertEquals(WechatLocalFeedOps.KIND_NEARBY, drafts[0].authorKind)
        assertEquals("猫咖啡", drafts[0].placeName)
        assertEquals("n1", drafts[1].authorId)
        assertEquals(WechatLocalFeedOps.KIND_CONTACT, drafts[2].authorKind)
        assertEquals("", drafts[2].placeName)
    }

    @Test fun `parse drops duplicate author with same text`() {
        val drafts = WechatLocalFeedOps.parseFeedDrafts(
            reply = reply(
                """{"author":"林夏","text":"今天好累"}""",
                """{"author":"林夏","text":"今天好累"}""",
                """{"author":"阿澄","text":"今天好累"}""",
            ),
            roster = roster,
        )
        assertEquals(2, drafts.size)
        assertTrue(drafts.all { it.text == "今天好累" })
    }

    @Test fun `bad json yields no drafts`() {
        assertTrue(WechatLocalFeedOps.parseFeedDrafts("抱歉我不会", roster).isEmpty())
        assertTrue(WechatLocalFeedOps.parseFeedDrafts("""{"posts":[]}""", roster).isEmpty())
        // validate 用：能抠出 posts 或 activities 数组就算协议内。
        assertTrue(WechatLocalFeedOps.hasFeedPayload("""{"posts":[],"activities":[]}"""))
        assertFalse(WechatLocalFeedOps.hasFeedPayload("抱歉我不会"))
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

    @Test fun `withPostImage stores video format and poster once`() {
        val posts = listOf(
            WxFeedPost(id = "a", authorId = "n1", text = "视频位", imagePrompt = "neon", mediaType = WX_MSG_VIDEO),
        )
        val base = dataWith(posts = posts)
        val updated = WechatLocalFeedOps.withPostImage(
            base,
            "a",
            imagePath = "user/images/mag-1.mp4",
            format = "mp4",
            posterPath = "user/images/mag-1.jpg",
        )
        with(updated.localFeed!!.posts.single()) {
            assertEquals("user/images/mag-1.mp4", imagePath)
            assertEquals("mp4", format)
            assertEquals("user/images/mag-1.jpg", posterPath)
        }
        // 已落媒体：不再覆盖。
        assertEquals(
            updated,
            WechatLocalFeedOps.withPostImage(updated, "a", "user/images/other.mp4", "mp4", ""),
        )
    }

    @Test fun `user post lands at front as me`() {
        val updated = WechatLocalFeedOps.withUserPost(
            dataWith(posts = listOf(WxFeedPost(id = "p0", authorId = "n1", text = "AI帖"))),
            text = "  谁知道今晚夜市几点开  ",
            placeName = "猫咖啡",
            nowMillis = now,
        )
        val posts = updated.localFeed!!.posts
        assertEquals(2, posts.size)
        val mine = posts.first()
        assertEquals(WX_ME, mine.authorId)
        assertEquals(WechatLocalFeedOps.KIND_ME, mine.authorKind)
        assertEquals("谁知道今晚夜市几点开", mine.text)
        assertEquals("猫咖啡", mine.placeName)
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

    @Test fun `user comment lands as me and waits for batch`() {
        val post = WxFeedPost(id = "p1", authorId = "n1", authorKind = WechatLocalFeedOps.KIND_NEARBY, text = "新豆子到了")
        val commented = WechatLocalFeedOps.withUserComment(dataWith(posts = listOf(post)), "p1", "求带一杯", now)
        with(commented.localFeed!!.posts.single()) {
            assertEquals(1, comments.size)
            assertEquals(WX_ME, comments[0].authorId)
            assertEquals(WechatLocalFeedOps.KIND_ME, comments[0].authorKind)
            assertFalse(comments[0].fromAi)
            assertTrue(comments[0].awaitingReply)
        }
    }

    @Test fun `comment waits for batch and batch replies clear the flag`() {
        val post = WxFeedPost(id = "p1", authorId = "n1", authorKind = WechatLocalFeedOps.KIND_NEARBY, text = "新豆子到了")
        val commented = WechatLocalFeedOps.withUserComment(dataWith(posts = listOf(post)), "p1", "求带一杯", now)
        assertTrue(commented.localFeed!!.posts.single().comments.single().awaitingReply)
        assertEquals(1, WechatLocalFeedOps.awaitingCount(commented))

        val pending = WechatLocalFeedOps.pendingInteractions(commented)
        assertEquals(1, pending.size)
        assertEquals(listOf("求带一杯"), pending.single().second.map { it.text })

        val items = listOf(
            WechatLocalFeedOps.PendingInteraction(
                postId = "p1",
                author = WechatLocalFeedOps.FeedAuthor("n1", "林夏", WechatLocalFeedOps.KIND_NEARBY, persona = "店员"),
                postText = "新豆子到了",
                placeName = "猫咖啡",
                comments = listOf("求带一杯"),
                commentIds = setOf(commented.localFeed!!.posts.single().comments.single().id),
            ),
        )
        val prompt = WechatLocalFeedOps.buildBatchReplyPrompt(items, myName = "江棠", dayPart = "晚上").joined()
        assertTrue(prompt.contains("第 1 帖"))
        assertTrue(prompt.contains("林夏"))
        assertTrue(prompt.contains("求带一杯"))
        assertTrue(prompt.contains("\"replies\""))

        val parsed = WechatLocalFeedOps.parseBatchReplies("""{"replies":[{"post":1,"text":"在店里等你"}]}""", 1)
        assertEquals(1, parsed.size)
        val (after, nearbyAuthors) = WechatLocalFeedOps.withBatchReplies(commented, items, parsed, now)
        assertEquals(0, WechatLocalFeedOps.awaitingCount(after))
        assertEquals(setOf("n1"), nearbyAuthors)
        assertEquals("在店里等你", after.localFeed!!.posts.single().comments.last().text)
        assertTrue(after.localFeed!!.posts.single().comments.last().fromAi)
    }

    @Test fun `comment added while batch is in flight stays awaiting`() {
        val post = WxFeedPost(id = "p1", authorId = "n1", authorKind = WechatLocalFeedOps.KIND_NEARBY, text = "新豆子到了")
        val first = WechatLocalFeedOps.withUserComment(dataWith(posts = listOf(post)), "p1", "第一条", now)
        val firstComment = first.localFeed!!.posts.single().comments.single()
        val items = listOf(
            WechatLocalFeedOps.PendingInteraction(
                postId = "p1",
                author = WechatLocalFeedOps.FeedAuthor("n1", "林夏", WechatLocalFeedOps.KIND_NEARBY),
                postText = post.text,
                placeName = "",
                comments = listOf("第一条"),
                commentIds = setOf(firstComment.id),
            ),
        )
        // 生成请求在途时用户又发了一条（模拟并发落档）。
        val second = WechatLocalFeedOps.withUserComment(first, "p1", "第二条", now + 1)
        val (after, _) = WechatLocalFeedOps.withBatchReplies(
            second, items,
            WechatLocalFeedOps.parseBatchReplies("""{"replies":[{"post":1,"text":"回第一条"}]}""", 1),
            now + 2,
        )
        val comments = after.localFeed!!.posts.single().comments
        assertFalse(comments.first { it.text == "第一条" }.awaitingReply)
        assertTrue(comments.first { it.text == "第二条" }.awaitingReply)
        assertEquals(1, WechatLocalFeedOps.awaitingCount(after))
    }

    @Test fun `comment cap keeps the newest comments`() {
        val full = (1..WechatLocalFeedOps.MAX_COMMENTS).map {
            WxFeedComment(id = "c$it", authorId = "n1", authorKind = WechatLocalFeedOps.KIND_NEARBY, text = "旧$it", createdAtMillis = now)
        }
        val post = WxFeedPost(id = "p1", authorId = "n1", authorKind = WechatLocalFeedOps.KIND_NEARBY, text = "新豆子到了", comments = full)
        val updated = WechatLocalFeedOps.withUserComment(dataWith(posts = listOf(post)), "p1", "最新一条", now + 1)
        val comments = updated.localFeed!!.posts.single().comments
        assertEquals(WechatLocalFeedOps.MAX_COMMENTS, comments.size)
        assertEquals("最新一条", comments.last().text)
        assertTrue(comments.last().awaitingReply)
        assertEquals(1, WechatLocalFeedOps.awaitingCount(updated))
    }

    @Test fun `authorless post comments are not counted as awaiting`() {
        val post = WxFeedPost(id = "p1", authorId = "gone", authorKind = WechatLocalFeedOps.KIND_NEARBY, text = "已注销")
        val commented = WechatLocalFeedOps.withUserComment(dataWith(posts = listOf(post)), "p1", "有人吗", now)
        assertFalse(commented.localFeed!!.posts.single().comments.single().awaitingReply)
        assertEquals(0, WechatLocalFeedOps.awaitingCount(commented))
        assertTrue(WechatLocalFeedOps.pendingInteractions(commented).isEmpty())
    }

    @Test fun `own post comments never wait for a reply`() {
        val mine = WxFeedPost(id = "p2", authorId = WX_ME, authorKind = WechatLocalFeedOps.KIND_ME, text = "我的帖")
        val commented = WechatLocalFeedOps.withUserComment(dataWith(posts = listOf(mine)), "p2", "自己顶一下", now)
        assertFalse(commented.localFeed!!.posts.single().comments.single().awaitingReply)
        assertEquals(0, WechatLocalFeedOps.awaitingCount(commented))
    }

    @Test fun `batch reply parser drops bad indexes and caps each post at two`() {
        val parsed = WechatLocalFeedOps.parseBatchReplies(
            """{"replies":[{"post":0,"text":"越界"},{"post":3,"text":"越界"},{"post":"1号","text":"一"},{"post":2.0,"text":"二"},{"post":1,"text":"三"},{"post":1,"text":"四"}]}""",
            2,
        )
        assertEquals(3, parsed.size)
        assertEquals(2, parsed.count { it.postIndex == 1 })
        assertEquals(1, parsed.count { it.postIndex == 2 })
        assertTrue(WechatLocalFeedOps.hasBatchReplyPayload("""{"replies":[]}"""))
        assertFalse(WechatLocalFeedOps.hasBatchReplyPayload("好的呀"))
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

    // ----------------------------------------------------------------------
    // 可发帖名单（2026-12-25 拍板 #7/#8）
    // ----------------------------------------------------------------------

    @Test fun `roster is local unpromoted nearby plus non fog contacts`() {
        val data = WechatData(
            nearbyPeople = listOf(
                WxNearbyPerson(id = "n1", name = "林夏"),
                // 已转正：联系人是同一人，只留联系人。
                WxNearbyPerson(id = "n2", name = "陈默", promotedContactId = "阿澄"),
                // 雾团里的人不算附近。
                WxNearbyPerson(id = "n3", name = "雾隐", region = "青云宗"),
                // 未转正但名字撞联系人（视为同一人）：留联系人。
                WxNearbyPerson(id = "n4", name = "阿澄"),
            ),
            contacts = listOf(
                WxContact(id = "阿澄", nickname = "阿澄", persona = "青梅竹马"),
                // 远方雾区联系人不发帖不召集。
                WxContact(id = "c2", nickname = "宗门师兄", persona = "外门执事", placeRegion = "青云宗"),
                // 同名联系人：只留档案更全的一个。
                WxContact(id = "c3", nickname = "苏清", persona = ""),
                WxContact(id = "c4", nickname = "苏清", remark = "小苏", persona = "同事，爱喝手冲"),
            ),
        )
        val roster = WechatLocalFeedOps.roster(data)
        // 附近在前、联系人在后；n2/n3/n4、雾区联系人、重复的苏清都不在名单。
        assertEquals(
            listOf(
                "n1" to WechatLocalFeedOps.KIND_NEARBY,
                "阿澄" to WechatLocalFeedOps.KIND_CONTACT,
                "c4" to WechatLocalFeedOps.KIND_CONTACT,
            ),
            roster.map { it.id to it.kind },
        )
        // 显示名 = displayName()（备注优先）。
        assertEquals("小苏", roster.last().name)
    }

    @Test fun `roster resolves names exactly then by unique containment`() {
        val data = WechatData(
            nearbyPeople = listOf(WxNearbyPerson(id = "n1", name = "林夏")),
            contacts = listOf(WxContact(id = "c1", nickname = "陈默", remark = "老陈")),
        )
        val roster = WechatLocalFeedOps.roster(data)
        // 精确命中（含备注形态）。
        assertEquals("n1", WechatLocalFeedOps.resolveRosterName(roster, " 林夏 ")?.id)
        assertEquals("c1", WechatLocalFeedOps.resolveRosterName(roster, "老陈")?.id)
        // 唯一包含匹配（AI 只写了名字的一部分，或带了括号注记）。
        assertEquals("n1", WechatLocalFeedOps.resolveRosterName(roster, "林")?.id)
        assertEquals("c1", WechatLocalFeedOps.resolveRosterName(roster, "老陈（咖啡店老板）")?.id)
        // 命中多个 / 都不中：null（调用方丢弃）。
        assertNull(WechatLocalFeedOps.resolveRosterName(roster, ""))
        assertNull(WechatLocalFeedOps.resolveRosterName(roster, "不存在的人"))
        val ambiguous = WechatLocalFeedOps.roster(
            WechatData(nearbyPeople = listOf(WxNearbyPerson(id = "a", name = "小林"), WxNearbyPerson(id = "b", name = "大林"))),
        )
        assertNull(WechatLocalFeedOps.resolveRosterName(ambiguous, "林"))
    }

    @Test fun `group member falls back to the nearby projection`() {
        val data = WechatData(
            nearbyPeople = listOf(
                WxNearbyPerson(
                    id = "n1", name = "林夏", placeName = "猫咖啡",
                    profile = WxNearbyProfile(identity = "咖啡店主理人", relationToMe = "常客与店主"),
                ),
            ),
            contacts = listOf(WxContact(id = "c1", nickname = "阿澄", persona = "青梅竹马")),
        )
        // 联系人优先。
        assertEquals("阿澄", data.groupMember("c1")?.nickname)
        // 附近成员走投影：id 沿用 person.id、档案字段与联系人同一套。
        val projected = data.groupMember("n1")!!
        assertEquals("n1", projected.id)
        assertEquals("林夏", projected.nickname)
        assertEquals("咖啡店主理人", projected.profile.identity)
        assertEquals("常客与店主", projected.relation)
        assertEquals("猫咖啡", projected.placeName)
        // 两边都不在档：null（与联系人被删同口径）。
        assertNull(data.groupMember("ghost"))
    }
}
