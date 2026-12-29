package app.tellev.core.wechat

import app.tellev.core.model.ChatMessage
import app.tellev.core.model.MessageRole
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WechatMomentsTest {

    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        java.util.Calendar.getInstance().run {
            clear()
            set(year, month - 1, day, hour, minute, 0)
            timeInMillis
        }

    private fun contact(id: String, nickname: String, remark: String = "") =
        WxContact(id = id, nickname = nickname, remark = remark)

    private fun data(
        contacts: List<WxContact> = emptyList(),
        moments: List<WxMomentPost> = emptyList(),
        nickname: String = "阿测",
        nowMillis: Long = WX_TIME_UNSYNCED,
        storyImports: List<WxStoryImport> = emptyList(),
    ) = WechatData(
        userInfo = WxUserInfo(nickname = nickname),
        contacts = contacts,
        moments = moments,
        nowMillis = nowMillis,
        storyImports = storyImports,
    )

    private fun post(
        no: Int,
        contactId: String,
        text: String = "动态",
        createdAtMillis: Long = 1L,
        awaitingInteractions: Boolean = false,
        likes: List<String> = emptyList(),
        comments: List<WxMomentComment> = emptyList(),
    ) = WxMomentPost(
        id = "p$no",
        no = no,
        contactId = contactId,
        text = text,
        createdAtMillis = createdAtMillis,
        awaitingInteractions = awaitingInteractions,
        likes = likes,
        comments = comments,
    )

    private fun comment(id: String, authorId: String, text: String, awaitingReply: Boolean = false, no: Int = 1) =
        WxMomentComment(id = id, authorId = authorId, text = text, awaitingReply = awaitingReply, no = no)

    private fun floor(id: String, content: String, role: MessageRole = MessageRole.Character) =
        ChatMessage(id = id, role = role, name = "Char", content = content, createdAtMillis = 1L)

    private fun moments(vararg lines: String) =
        "<moments>\n" + lines.joinToString("\n") + "\n</moments>"

    // ----------------------------------------------------------------------
    // Parsing
    // ----------------------------------------------------------------------

    @Test fun `moments block parses posts likes and comments`() {
        val reply = "<think>inner</think>\n<CurrentDateTime>2026-12-05 23:50:00</CurrentDateTime>\n" +
            moments(
                """<post id="7" author="林雨" time="2026-12-05 23:40" images="a rainy street|warm coffee">加班到深夜</post>""",
                """<like post="7" by="陈阳"/>""",
                """<comment id="7.1" post="7" by="陈阳" time="23:45" replyTo="7.2">辛苦了</comment>""",
            ) + "\n正文照常。"
        val blocks = WechatReplyParser.extractMomentsBlocks(reply)
        assertEquals(1, blocks.size)
        val block = blocks.single()
        assertEquals(1, block.posts.size)
        assertEquals("7", block.posts[0].id)
        assertEquals("林雨", block.posts[0].author)
        assertEquals("加班到深夜", block.posts[0].text)
        assertEquals(listOf("a rainy street", "warm coffee"), block.posts[0].media.map { it.prompt })
        assertEquals(2026, block.posts[0].time?.year)
        assertEquals(23, block.posts[0].time?.hour)
        assertEquals(40, block.posts[0].time?.minute)
        assertEquals(listOf(WechatReplyParser.ParsedMomentLike("7", "陈阳")), block.likes)
        assertEquals(1, block.comments.size)
        assertEquals("7.1", block.comments[0].id)
        assertEquals("7", block.comments[0].post)
        assertEquals("7.2", block.comments[0].replyTo)
        assertEquals("陈阳", block.comments[0].by)
    }

    @Test fun `stripWechat removes wechat and moments blocks`() {
        val text = "前文\n<moments><post author=\"林雨\">x</post></moments>\n中文" +
            "<wechat chatType=\"私聊\" chatName=\"林雨\">[21:00] [文本]嗨</wechat>\n后文"
        val out = WechatReplyParser.stripWechat(text)
        assertFalse(out.contains("<moments>"))
        assertFalse(out.contains("<wechat"))
        assertFalse(out.contains("嗨"))
        assertTrue(out.contains("前文"))
        assertTrue(out.contains("后文"))
    }

    // ----------------------------------------------------------------------
    // applyMomentsBlocks
    // ----------------------------------------------------------------------

    @Test fun `a post's location attribute round-trips into the feed`() {
        val d = data(contacts = listOf(contact("p1", "林雨")))
        val clock = at(2026, 12, 5, 23, 50)
        val out = WechatMomentsOps.applyMomentsBlocks(
            d,
            WechatReplyParser.extractMomentsBlocks(
                moments(
                    """<post author="林雨" time="23:40" location="公司楼下">下班</post>""",
                    """<post author="林雨" time="23:45">不带定位的动态</post>""",
                )
            ),
            clock = clock,
            fromAi = true,
        )
        assertEquals(2, out.addedPosts)
        assertEquals("公司楼下", out.createdPosts[0].location)
        assertNull(out.createdPosts[1].location)
    }

    @Test fun `posts are numbered dated and slotted for media`() {
        val d = data(contacts = listOf(contact("p1", "林雨")))
        val clock = at(2026, 12, 5, 23, 50)
        val out = WechatMomentsOps.applyMomentsBlocks(
            d,
            WechatReplyParser.extractMomentsBlocks(
                moments("""<post author="林雨" time="23:40" images="a rainy night">加班</post>""")
            ),
            clock = clock,
            fromAi = true,
        )
        assertEquals(1, out.addedPosts)
        assertEquals(0, out.unrouted)
        val created = out.createdPosts.single()
        assertEquals(1, created.no)
        assertEquals("p1", created.contactId)
        assertEquals(at(2026, 12, 5, 23, 40), created.createdAtMillis)
        assertEquals(1, created.images.size)
        assertEquals(listOf(created.id to created.images.single().id), out.media)
    }

    @Test fun `a post's media keeps its kind and summary and the feed tells the newest ones whole`() {
        val d = data(contacts = listOf(contact("p1", "林雨")))
        val long = "b".repeat(120)
        val out = WechatMomentsOps.applyMomentsBlocks(
            d,
            WechatReplyParser.extractMomentsBlocks(
                moments(
                    """<post author="林雨" time="23:40">下班[img_Declare]夜景[/img_Declare][image]$long[/image][video_Declare]车流[/video_Declare][video]a traffic timelapse[/video]</post>""",
                    """<post author="林雨" time="23:45">周末[img_Declare]海边[/img_Declare][image]a seaside town $long[/image]</post>""",
                ),
            ),
            clock = at(2026, 12, 5, 23, 50),
            fromAi = true,
        )
        val posts = out.data.moments
        assertEquals("下班", posts[0].text)
        // A video slot next to a picture one, each with the summary written in front of it.
        assertEquals(listOf(WX_MSG_IMAGE, WX_MSG_VIDEO), posts[0].images.map { it.type })
        assertEquals(listOf("夜景", "车流"), posts[0].images.map { it.declare })
        assertEquals(3, out.media.size)
        val text = WechatMomentsOps.injectText(out.data, 10, mediaFullCount = 2)
        // The same notation as the chat history; the newest two media whole, the older one a
        // head of 80 characters, prefix included.（mediaFullCount 显式给 2，与聊天历史测试同口径。）
        val head = ("a seaside town $long").take(80)
        assertTrue(text.contains("：周末 [img_Declare]海边[/img_Declare][image]$head…[/image]"))
        assertTrue(
            text.contains(
                "：下班 [img_Declare]夜景[/img_Declare][image]$long[/image] [video_Declare]车流[/video_Declare][video]a traffic timelapse[/video]",
            ),
        )
    }

    @Test fun `a reply can like comment on and answer under its own new posts`() {
        // 旧动态占住 #1、#2，新动态从 #3 起——和提示词约定的编号一致。
        val d = data(
            contacts = listOf(contact("p1", "林雨"), contact("p2", "陈阳")),
            moments = listOf(post(1, "p2", "旧一"), post(2, "p2", "旧二")),
        )
        val clock = at(2026, 12, 5, 23, 50)
        val out = WechatMomentsOps.applyMomentsBlocks(
            d,
            WechatReplyParser.extractMomentsBlocks(
                moments(
                    """<post id="3" author="林雨" time="23:40">新动态</post>""",
                    """<post id="4" author="陈阳" time="23:41">第二条</post>""",
                    """<like post="3" by="陈阳"/>""",
                    """<comment id="3.1" post="3" by="陈阳" time="23:42">不错</comment>""",
                    """<comment id="3.2" post="3" by="林雨" time="23:43" replyTo="3.1">谢谢</comment>""",
                    """<like post="4" by="林雨"/>""",
                )
            ),
            clock = clock,
            fromAi = true,
        )
        assertEquals(2, out.addedPosts)
        assertEquals(2, out.addedLikes)
        assertEquals(2, out.addedComments)
        assertEquals(0, out.unrouted)
        val post3 = out.data.moments.first { it.no == 3 }
        val post4 = out.data.moments.first { it.no == 4 }
        assertEquals(listOf("p2"), post3.likes)
        assertEquals(2, post3.comments.size)
        val reply = post3.comments[1]
        assertEquals(2, reply.no)
        assertEquals(post3.comments[0].id, reply.replyToId)
        assertTrue(reply.createdAtMillis >= post3.comments[0].createdAtMillis)
        assertTrue(reply.createdAtMillis >= post3.createdAtMillis)
        // The second post's like reached it even though it was written earlier in the block.
        assertEquals(listOf("p1"), post4.likes)
        // Comment numbers continue per post: post #4 starts at 1 (no comments yet), post #3 got 1, 2.
        assertEquals(listOf(1, 2), post3.comments.map { it.no })
    }

    @Test fun `new posts without declared ids resolve by their position numbers`() {
        val d = data(contacts = listOf(contact("p1", "林雨"), contact("p2", "陈阳")))
        val out = WechatMomentsOps.applyMomentsBlocks(
            d,
            WechatReplyParser.extractMomentsBlocks(
                moments(
                    """<post author="林雨" time="23:40">没有 id 的新动态</post>""",
                    """<like post="1" by="陈阳"/>""",
                    """<comment id="1.1" post="1" by="陈阳" time="23:42">不错</comment>""",
                )
            ),
            clock = at(2026, 12, 5, 23, 50),
            fromAi = true,
        )
        assertEquals(0, out.unrouted)
        val created = out.data.moments.single()
        assertEquals(1, created.no)
        assertEquals(listOf("p2"), created.likes)
        assertEquals(1, created.comments.single().no)
    }

    @Test fun `a declared number wins over an existing post with the same number`() {
        // The feed already has #4; the model declared id="4" for its new post, so "4" means
        // the new one — the declaration is the intent.
        val d = data(
            contacts = listOf(contact("p1", "林雨"), contact("p2", "陈阳")),
            moments = listOf(post(4, "p2", "旧动态")),
        )
        val out = WechatMomentsOps.applyMomentsBlocks(
            d,
            WechatReplyParser.extractMomentsBlocks(
                moments(
                    """<post id="4" author="林雨" time="23:40">新动态</post>""",
                    """<like post="4" by="陈阳"/>""",
                )
            ),
            clock = at(2026, 12, 5, 23, 50),
            fromAi = true,
        )
        assertEquals(1, out.addedPosts)
        assertEquals(1, out.addedLikes)
        assertEquals(0, out.unrouted)
        // The like landed on the new post (by its declared id), not on the existing #4.
        val created = out.createdPosts.single()
        assertEquals(listOf("p2"), out.data.moments.first { it.id == created.id }.likes)
        assertEquals(0, out.data.moments.first { it.no == 4 && it.id == "p4" }.likes.size)
    }

    @Test fun `a miscounted comment id still routes the reply to it`() {
        // The model numbers its own comment "2.1" while #2 already has 2.1: the declaration
        // wins, and the stored number is the real next one (2.2).
        val d = data(
            contacts = listOf(contact("p1", "林雨")),
            moments = listOf(post(2, "p1", comments = listOf(comment("c1", WX_ME, "带上我", no = 1)))),
        )
        val out = WechatMomentsOps.applyMomentsBlocks(
            d,
            WechatReplyParser.extractMomentsBlocks(
                moments(
                    """<comment id="2.1" post="2" by="林雨" time="23:10">必须的</comment>""",
                    """<comment id="2.2" post="2" by="林雨" time="23:11" replyTo="2.1">再加一条</comment>""",
                )
            ),
            clock = at(2026, 12, 5, 23, 50),
            fromAi = true,
        )
        assertEquals(0, out.unrouted)
        val comments = out.data.moments.single().comments
        assertEquals(listOf(1, 2, 3), comments.map { it.no })
        // "2.1" meant the model's own first comment; its stored number is the real 2.
        assertEquals(comments[1].id, comments[2].replyToId)
    }

    @Test fun `reply times are pinned and never run backwards`() {
        val d = data(
            contacts = listOf(contact("p1", "林雨")),
            moments = listOf(post(2, "p1", createdAtMillis = at(2026, 12, 5, 22, 0), comments = listOf(
                comment("c1", WX_ME, "带上我", no = 1),
            ))),
        )
        val clock = at(2026, 12, 5, 23, 50)
        val out = WechatMomentsOps.applyMomentsBlocks(
            d,
            WechatReplyParser.extractMomentsBlocks(
                moments(
                    // 21:00 predates the post, 22:30 predates the answered comment.
                    """<comment post="2" by="林雨" time="21:00">早于动态</comment>""",
                    """<comment post="2" by="林雨" time="22:30" replyTo="2.1">早于被回复评论</comment>""",
                    // Same post: whatever the model writes, the batch's order holds.
                    """<comment post="2" by="林雨" time="22:10">倒退的第三条</comment>""",
                )
            ),
            clock = clock,
            fromAi = true,
        )
        assertEquals(0, out.unrouted)
        val times = out.data.moments.single().comments.drop(1).map { it.createdAtMillis }
        assertTrue(times[0] >= at(2026, 12, 5, 22, 0))
        assertTrue(times[1] >= times[0])
        assertTrue(times[2] >= times[1])
        assertTrue(times.all { it <= clock })
    }

    @Test fun `a contact does not like their own post`() {
        val d = data(contacts = listOf(contact("p1", "林雨")))
        val out = WechatMomentsOps.applyMomentsBlocks(
            d,
            WechatReplyParser.extractMomentsBlocks(moments("""<like post="1" by="林雨"/>""")),
            clock = at(2026, 12, 5, 23, 50),
            fromAi = true,
        )
        assertEquals(1, out.unrouted)
        assertEquals(0, out.addedLikes)
    }

    @Test fun `interactions settle the user's obligations`() {
        // #1: the user's own post, nobody has touched it yet. #2: a contact's post with the
        // user's unanswered comment.
        val d = data(
            contacts = listOf(contact("p1", "林雨")),
            moments = listOf(
                post(1, WX_ME, "今天生日", awaitingInteractions = true),
                post(2, "p1", "出去玩吗", createdAtMillis = at(2026, 12, 5, 22, 0), comments = listOf(
                    comment("c1", WX_ME, "带上我", awaitingReply = true),
                )),
            ),
        )
        val clock = at(2026, 12, 5, 23, 50)
        val out = WechatMomentsOps.applyMomentsBlocks(
            d,
            WechatReplyParser.extractMomentsBlocks(
                moments(
                    """<like post="1" by="林雨"/>""",
                    """<comment post="1" by="林雨">生日快乐</comment>""",
                    """<comment post="2" by="林雨" replyTo="2.1">当然带上</comment>""",
                )
            ),
            clock = clock,
            fromAi = true,
        )
        assertEquals(0, out.addedPosts)
        assertEquals(1, out.addedLikes)
        assertEquals(2, out.addedComments)
        assertEquals(0, out.unrouted)
        val after = out.data
        // The user's post no longer owes an interaction.
        assertFalse(after.moments.first { it.no == 1 }.awaitingInteractions)
        assertEquals(listOf("p1"), after.moments.first { it.no == 1 }.likes)
        // The author answered the user's comment, so its 待回复 marker is gone.
        assertFalse(after.moments.first { it.no == 2 }.comments.first { it.id == "c1" }.awaitingReply)
        assertEquals(0, WechatMomentsOps.awaitingCount(after))
        // A comment on a post may not be dated before the post itself.
        val fresh = after.moments.first { it.no == 2 }.comments.last { it.id != "c1" }
        assertTrue(fresh.createdAtMillis >= at(2026, 12, 5, 22, 0))
    }

    @Test fun `author direct comment without replyTo settles the pending one`() {
        // 模型经常省略 replyTo：作者在自己动态下评论、用户有待回复评论时按回复处理。
        val d = data(contacts = listOf(contact("p1", "林雨")), moments = listOf(
            post(1, "p1", comments = listOf(comment("c1", WX_ME, "带上我", awaitingReply = true))),
        ))
        val out = WechatMomentsOps.applyMomentsBlocks(
            d,
            WechatReplyParser.extractMomentsBlocks(moments("""<comment post="1" by="林雨">必须的</comment>""")),
            clock = at(2026, 12, 5, 23, 50),
            fromAi = true,
        )
        val after = out.data.moments.single()
        assertEquals(0, WechatMomentsOps.awaitingCount(out.data))
        assertFalse(after.comments.first { it.id == "c1" }.awaitingReply)
        // The reply is threaded to the pending comment so the UI shows 回复 阿测.
        assertEquals("c1", after.comments.last { it.id != "c1" }.replyToId)
    }

    @Test fun `author direct comment stays plain when nothing is pending`() {
        val d = data(contacts = listOf(contact("p1", "林雨")), moments = listOf(post(1, "p1")))
        val out = WechatMomentsOps.applyMomentsBlocks(
            d,
            WechatReplyParser.extractMomentsBlocks(moments("""<comment post="1" by="林雨">自己顶一下</comment>""")),
            clock = at(2026, 12, 5, 23, 50),
            fromAi = true,
        )
        val fresh = out.data.moments.single().comments.single()
        assertEquals("", fresh.replyToId)
        assertEquals(0, WechatMomentsOps.awaitingCount(out.data))
    }

    @Test fun `replyTo a comment number answers the user even without a nickname`() {
        // 昵称留空的手机：按编号回复用户的评论，义务照样清掉。
        val d = data(nickname = "", contacts = listOf(contact("p1", "林雨")), moments = listOf(
            post(1, "p1", comments = listOf(comment("c1", WX_ME, "带上我", awaitingReply = true))),
        ))
        val out = WechatMomentsOps.applyMomentsBlocks(
            d,
            WechatReplyParser.extractMomentsBlocks(
                moments("""<comment id="1.2" post="1" by="林雨" replyTo="1.1">好呀</comment>""")
            ),
            clock = at(2026, 12, 5, 23, 50),
            fromAi = true,
        )
        assertEquals(0, WechatMomentsOps.awaitingCount(out.data))
        assertFalse(out.data.moments.single().comments.first { it.id == "c1" }.awaitingReply)
        assertEquals("c1", out.data.moments.single().comments.last().replyToId)
        // The reply's stored number continues after the answered one.
        assertEquals(2, out.data.moments.single().comments.last().no)
    }

    @Test fun `unrouted lines are counted and duplicates ignored`() {
        val d = data(
            contacts = listOf(contact("p1", "林雨"), contact("p2", "陈阳")),
            moments = listOf(post(1, "p1", likes = listOf("p2"))),
        )
        val out = WechatMomentsOps.applyMomentsBlocks(
            d,
            WechatReplyParser.extractMomentsBlocks(
                moments(
                    """<post author="路人甲">不认识</post>""",
                    """<like post="9" by="林雨"/>""",
                    """<like post="1" by="路人甲"/>""",
                    // 林雨 是 #1 的作者：给自己点赞无效。
                    """<like post="1" by="林雨"/>""",
                    // 同一个赞写两遍只算一次，不算错误。
                    """<like post="1" by="陈阳"/>""",
                    """<like post="1" by="陈阳"/>""",
                    """<comment post="1" by="陌生人">嗯</comment>""",
                )
            ),
            clock = at(2026, 12, 5, 23, 50),
            fromAi = true,
        )
        assertEquals(0, out.addedPosts)
        // 陈阳's like is already on the fixture: writing it twice adds nothing.
        assertEquals(0, out.addedLikes)
        assertEquals(0, out.addedComments)
        assertEquals(5, out.unrouted)
        assertEquals(listOf("p2"), out.data.moments.single().likes)
    }

    @Test fun `skipped lines are named for the notice in the order they were handled`() {
        val d = data(
            contacts = listOf(contact("p1", "林雨")),
            nickname = "阿测",
            moments = listOf(post(1, "p1")),
        )
        val out = WechatMomentsOps.applyMomentsBlocks(
            d,
            WechatReplyParser.extractMomentsBlocks(
                moments(
                    """<post author="路人甲">不认识</post>""",
                    // #9 does not exist; 阿测 is the user (the story must not act as them);
                    // 林雨 is the author of #1.
                    """<like post="9" by="林雨"/>""",
                    """<like post="1" by="阿测"/>""",
                    """<like post="1" by="林雨"/>""",
                    """<comment post="1" by="阿测">嗯</comment>""",
                    """<comment post="1" by="陈阳">在</comment>""",
                )
            ),
            clock = at(2026, 12, 5, 23, 50),
            fromAi = true,
        )
        assertEquals(6, out.unrouted)
        assertEquals(
            listOf(
                WechatMomentsOps.SkippedLine(WechatMomentsOps.SkippedLine.Kind.POST, "路人甲"),
                WechatMomentsOps.SkippedLine(WechatMomentsOps.SkippedLine.Kind.LIKE, "林雨", "9"),
                WechatMomentsOps.SkippedLine(WechatMomentsOps.SkippedLine.Kind.LIKE, "阿测", "1"),
                WechatMomentsOps.SkippedLine(WechatMomentsOps.SkippedLine.Kind.LIKE, "林雨", "1"),
                WechatMomentsOps.SkippedLine(WechatMomentsOps.SkippedLine.Kind.COMMENT, "阿测", "1"),
                WechatMomentsOps.SkippedLine(WechatMomentsOps.SkippedLine.Kind.COMMENT, "陈阳", "1"),
            ),
            out.skipped,
        )
    }

    @Test fun `five posts is the ceiling for one batch`() {
        val d = data(contacts = listOf(contact("p1", "林雨")))
        val lines = (1..7).map { """<post author="林雨">第$it 条</post>""" }
        val out = WechatMomentsOps.applyMomentsBlocks(
            d, WechatReplyParser.extractMomentsBlocks(moments(*lines.toTypedArray())),
            clock = at(2026, 12, 5, 23, 50), fromAi = true,
        )
        assertEquals(WechatMomentsOps.MAX_NEW_POSTS_PER_REPLY, out.addedPosts)
    }

    // ----------------------------------------------------------------------
    // The user's own writes
    // ----------------------------------------------------------------------

    @Test fun `user post awaits interactions comment under own post does not`() {
        val clock = at(2026, 12, 5, 23, 50)
        val d = WechatMomentsOps.userPost(data(), id = "mine", text = "开门", clock = clock)
        val mine = d.moments.single()
        assertEquals(1, mine.no)
        assertEquals(WX_ME, mine.contactId)
        assertTrue(mine.awaitingInteractions)
        assertEquals(1, WechatMomentsOps.awaitingCount(d))
        val d2 = WechatMomentsOps.userComment(d, "mine", "c0", "补充一句", clock)
        assertFalse(d2.momentPost("mine")!!.comments.single().awaitingReply)
        assertEquals(1, WechatMomentsOps.awaitingCount(d2))
    }

    @Test fun `user comment under a contact's post awaits the author`() {
        val d = data(contacts = listOf(contact("p1", "林雨")), moments = listOf(post(1, "p1")))
        val d2 = WechatMomentsOps.userComment(d, "p1", "c1", "带上我", at(2026, 12, 5, 23, 50))
        val c = d2.momentPost("p1")!!.comments.single()
        assertEquals(WX_ME, c.authorId)
        assertTrue(c.awaitingReply)
        assertEquals(1, WechatMomentsOps.awaitingCount(d2))
    }

    @Test fun `my like toggles both ways`() {
        val d = data(contacts = listOf(contact("p1", "林雨")), moments = listOf(post(1, "p1")))
        val liked = WechatMomentsOps.toggleMyLike(d, "p1")
        assertEquals(listOf(WX_ME), liked.momentPost("p1")!!.likes)
        assertEquals(emptyList<String>(), WechatMomentsOps.toggleMyLike(liked, "p1").momentPost("p1")!!.likes)
    }

    @Test fun `deleting a post or comment scrubs the floor records`() {
        val gone = WxMomentPost(
            id = "gone", no = 1, contactId = "p1", text = "要删的", createdAtMillis = 1L,
            comments = listOf(comment("gc", "p1", "会被删")),
        )
        val d = data(
            contacts = listOf(contact("p1", "林雨")),
            moments = listOf(gone),
            storyImports = listOf(WxStoryImport(
                storyMessageId = "f1",
                floorTime = 1L,
                messageIds = listOf("m1"),
                momentPostIds = listOf("gone", "keep"),
                momentCommentIds = listOf("keep:kc", "gone:gc"),
                momentLikes = listOf("keep:p1", "gone:me"),
            )),
        )
        val afterPost = WechatMomentsOps.deletedPost(d, "gone")
        assertTrue(afterPost.moments.isEmpty())
        assertEquals(listOf("keep"), afterPost.storyImports.single().momentPostIds)

        val d2 = data(
            contacts = listOf(contact("p1", "林雨")),
            moments = listOf(post(1, "p1", comments = listOf(
                comment("gc", "p1", "被删"),
                comment("rc", WX_ME, "回复它").copy(replyToId = "gc"),
                comment("kc", "p1", "留下"),
            ))),
            storyImports = listOf(WxStoryImport("f1", 1, emptyList(), emptyList(), listOf("p1:gc", "p1:rc", "p1:kc"), emptyList())),
        )
        val afterComment = WechatMomentsOps.deletedComment(d2, "p1", "gc")
        // The reply to the deleted comment goes too; imports forget both.
        assertEquals(listOf("kc"), afterComment.momentPost("p1")!!.comments.map { it.id })
        assertEquals(listOf("p1:kc"), afterComment.storyImports.single().momentCommentIds)
    }

    // ----------------------------------------------------------------------
    // Contacts leaving
    // ----------------------------------------------------------------------

    @Test fun `removed contacts take their feed footprint along`() {
        val d = data(
            contacts = listOf(contact("p1", "林雨"), contact("p2", "陈阳")),
            moments = listOf(
                post(1, "p1", "他要走的"),
                post(2, "p2", likes = listOf("p1"), comments = listOf(
                    comment("c1", "p1", "我评论的"),
                    comment("c2", WX_ME, "回复p1").copy(replyToId = "c1"),
                    comment("c3", "p2", "没事"),
                )),
            ),
            storyImports = listOf(WxStoryImport(
                "f1", 1, emptyList(),
                momentPostIds = listOf("p1"),
                momentCommentIds = listOf("p2:c1", "p2:c2"),
                momentLikes = listOf("p2:p1"),
            )),
        )
        val out = WechatMomentsOps.cleanupRemovedContacts(d, setOf("p1"))
        assertEquals(listOf(2), out.moments.map { it.no })
        val kept = out.moments.single()
        assertEquals(emptyList<String>(), kept.likes)
        assertEquals(listOf("c3"), kept.comments.map { it.id })
        // The floor record no longer remembers anything the removed contact produced.
        val record = out.storyImports.single()
        assertEquals(emptyList<String>(), record.momentPostIds)
        assertEquals(emptyList<String>(), record.momentCommentIds)
        assertEquals(emptyList<String>(), record.momentLikes)
    }

    // ----------------------------------------------------------------------
    // What the story sees ({{wxMoments}}) and the interactions ask
    // ----------------------------------------------------------------------

    @Test fun `inject text numbers likes comments and markers`() {
        val d = data(
            contacts = listOf(contact("p1", "林雨")),
            moments = listOf(
                post(1, WX_ME, "今天生日", awaitingInteractions = true),
                post(2, "p1", "出去玩吗", likes = listOf("p1"), comments = listOf(
                    comment("c1", WX_ME, "带上我", awaitingReply = true),
                    comment("c2", "p1", "必须的", no = 2).copy(replyToId = "c1"),
                )),
            ),
        )
        val text = WechatMomentsOps.injectText(d, 10)
        assertTrue(text.contains("本次新发的动态编号从 #3 起"))
        assertTrue(text.contains("#1 阿测"))
        assertTrue(text.contains("（阿测 刚发的动态，还没有人评论点赞）"))
        assertTrue(text.contains("赞：林雨"))
        assertTrue(text.contains("评论："))
        assertTrue(text.contains("2.1 阿测"))
        assertTrue(text.contains("回复 阿测"))
        assertTrue(text.contains("（林雨 尚未回复）"))
    }

    @Test fun `inject text respects the cap but always carries owing posts`() {
        val moments = (1..12).map { no -> post(no, "p1", "第$no 条", createdAtMillis = no * 1000L) }
        // #2 owes an interaction and is older than the newest 10 (12…3).
        val withOwing = moments.map { if (it.no == 2) it.copy(awaitingInteractions = true) else it }
        val d = data(contacts = listOf(contact("p1", "林雨")), moments = withOwing)
        val text = WechatMomentsOps.injectText(d, 10)
        assertTrue(text.contains("最近 11 条"))
        assertTrue(text.contains("#3"))
        assertTrue(text.contains("#12"))
        assertFalse(text.contains("#1 "))
    }

    @Test fun `inject text drops posts outside the time window`() {
        val now = at(2026, 12, 5, 23, 50)
        val d = data(
            contacts = listOf(contact("p1", "林雨")),
            moments = listOf(
                post(1, "p1", "旧动态", createdAtMillis = at(2026, 12, 1, 10, 0)),
                post(2, "p1", "新动态", createdAtMillis = at(2026, 12, 5, 20, 0)),
                post(3, "p1", "待互动", createdAtMillis = at(2026, 12, 1, 12, 0), awaitingInteractions = true),
            ),
            nowMillis = now,
        )
        val windowed = WechatMomentsOps.injectText(d, 10, days = 1, hours = 0)
        assertTrue(windowed.contains("新动态"))
        assertFalse(windowed.contains("旧动态"))
        assertFalse(windowed.contains("待互动"))
        assertTrue(WechatMomentsOps.injectText(d, 10).contains("旧动态"))
        val empty = WechatMomentsOps.injectText(
            d.copy(moments = d.moments.filter { it.no == 1 }), 10, days = 1,
        )
        assertTrue(empty.contains("时间范围内还没有动态"))
        assertTrue(empty.contains("本次新发的动态编号从 #2 起"))
    }

    @Test fun `awaiting summary lists what the phone owes`() {
        val d = data(
            contacts = listOf(contact("p1", "林雨")),
            moments = listOf(
                post(1, WX_ME, "没人理我", awaitingInteractions = true),
                post(2, "p1", comments = listOf(comment("c1", WX_ME, "回我", awaitingReply = true))),
            ),
        )
        val summary = WechatMomentsOps.awaitingSummary(d)
        assertTrue(summary.contains("#1「没人理我」"))
        assertTrue(summary.contains("林雨 的动态"))
        assertTrue(summary.contains("「回我」"))
    }

    // ----------------------------------------------------------------------
    // Story floors ⇄ feed
    // ----------------------------------------------------------------------

    @Test fun `mergeStory imports a floor's moments and withdraws them on edit`() {
        val contact = contact("p1", "林雨")
        val content = "<CurrentDateTime>2026-12-05 23:20:30</CurrentDateTime>\n" +
            moments("""<post author="林雨" time="23:10" images="a tired desk">今天真累</post>""")
        val floor1 = floor("f1", content)
        val d = data(contacts = listOf(contact), nowMillis = at(2026, 12, 1, 12, 0))

        val first = WechatReplyAssembler.mergeStory(d, listOf(floor1))
        assertTrue(first.changed)
        assertEquals(1, first.data.moments.size)
        assertEquals("p1", first.data.moments.single().contactId)
        assertEquals(1, first.data.momentsUnread)
        assertEquals(1, first.data.storyImports.size)
        assertEquals(listOf("f1"), first.data.storyImports.map { it.storyMessageId })
        assertEquals(1, first.momentMedia.size)
        // The clock migrated to the story's time on the first sync ever.
        assertTrue(first.data.clockMigrated)

        // Re-reading the same floors changes nothing.
        assertFalse(WechatReplyAssembler.mergeStory(first.data, listOf(floor1)).changed)

        // A text-only edit with the time untouched changes nothing (方案 a：只看时间).
        val touched = floor("f1", content.replace("今天真累", "今天累但开心"))
        assertFalse(WechatReplyAssembler.mergeStory(first.data, listOf(touched)).changed)

        // Editing the floor AND its time withdraws what it had produced, then re-reads it.
        val edited = floor(
            "f1",
            content.replace("今天真累", "今天累但开心").replace("2026-12-05 23:20:30", "2026-12-05 23:50:30"),
        )
        val second = WechatReplyAssembler.mergeStory(first.data, listOf(edited))
        assertTrue(second.changed)
        assertEquals(1, second.data.moments.size)
        assertEquals("今天累但开心", second.data.moments.single().text)
        // The unread count counts the re-imported post once more: the user has not seen it.
        assertEquals(2, second.data.momentsUnread)
    }

    @Test fun `a later floor can interact with an earlier floor's post`() {
        val contact = contact("p1", "林雨")
        val floor1 = floor(
            "f1",
            "<CurrentDateTime>2026-12-05 23:20:30</CurrentDateTime>\n" +
                moments("""<post author="林雨" time="23:10">新发型好看吗</post>"""),
        )
        val floor2 = floor(
            "f2",
            "<CurrentDateTime>2026-12-05 23:40:00</CurrentDateTime>\n" +
                moments("""<like post="1" by="陈阳"/>""", """<comment post="1" by="陈阳">好看</comment>"""),
        )
        val d = data(contacts = listOf(contact, contact("p2", "陈阳")))
        val out = WechatReplyAssembler.mergeStory(d, listOf(floor1, floor2))
        assertEquals(1, out.data.moments.size)
        val post1 = out.data.moments.single()
        assertEquals(listOf("p2"), post1.likes)
        assertEquals(1, post1.comments.size)
        assertEquals("p2", post1.comments.single().authorId)
        assertEquals(0, out.unroutedMoments)
    }

    @Test fun `an undated floor contributes nothing to the feed`() {
        val contact = contact("p1", "林雨")
        val out = WechatReplyAssembler.mergeStory(
            data(contacts = listOf(contact)),
            listOf(floor("f1", moments("""<post author="林雨">没有时间标签</post>"""))),
        )
        assertTrue(out.data.moments.isEmpty())
        assertTrue(out.data.storyImports.isEmpty())
        assertEquals(0, out.data.momentsUnread)
    }

    // ----------------------------------------------------------------------
    // Built-in prompts
    // ----------------------------------------------------------------------

    @Test fun `initial moments prompt names the output format`() {
        val prompt = WechatPromptKit.initialMomentsPrompt(WX_TIER_VIDEO)
        assertTrue(prompt.contains("<moments>"))
        assertTrue(prompt.contains("<post id=\""))
        assertTrue(prompt.contains("<like post=\""))
        assertTrue(prompt.contains("<comment id=\""))
        assertTrue(prompt.contains("{{user}}"))
        assertTrue(prompt.contains("{{now}}"))
        // The close tag is demanded as its own line, with a self-check to catch it.
        assertTrue(prompt.contains("单独一行 </moments> 结束"))
        assertTrue(prompt.contains("输出前自查一遍"))
        // The old example's shape (a bare post plus a magic "4") must not come back.
        assertFalse(prompt.contains("<post author=\""))
        assertFalse(prompt.contains("<comment post=\"4\""))
        // The story-side default tells the model about the same block.
        val story = WechatPromptKit.initialStoryWechatPrompt(WX_TIER_VIDEO)
        assertTrue(story.contains("{{wxMoments}}"))
        assertTrue(story.contains("<moments>"))
        assertFalse(story.contains("<post author=\""))
        // The text tier asks for words only, the image tier for pictures only.
        val text = WechatPromptKit.initialMomentsPrompt(WX_TIER_TEXT)
        assertTrue(text.contains("不配图也不配视频"))
        assertTrue(text.contains(">动态文字</post>"))
        assertFalse(exampleBlock(text).contains("[image]"))
        val image = WechatPromptKit.initialMomentsPrompt(WX_TIER_IMAGE)
        assertTrue(image.contains("配 1~3 张"))
        assertFalse(image.contains("配 1~3 个"))
        assertFalse(exampleBlock(image).contains("[video]"))
    }

    /** The `<moments>` example block of a built-in prompt, verbatim (the rule text says `<moments>…</moments>` inline; the real block starts on its own line). */
    private fun exampleBlock(prompt: String): String =
        Regex("""<moments>\n[\s\S]*?</moments>""").find(prompt)!!.value

    /**
     * 示例即测试：内置提示词里的示例必须能被真实解析器按「示例假设」正确路由。示例和
     * 解析器任何一边改动导致对不上，这里直接红。
     */
    @Test fun `the moments prompt example routes through the real parser`() {
        // The example's stated assumptions: the feed ends at #6 (so new posts start at #7),
        // and #3 (江棠阿姨's) already carries comments 3.1 and 3.2.
        val d = data(
            contacts = listOf(contact("p1", "江棠阿姨"), contact("p2", "林芝夏"), contact("p3", "陈阳")),
            moments = listOf(
                post(3, "p1", "旧动态", comments = listOf(
                    comment("c31", WX_ME, "第一条", no = 1),
                    comment("c32", "p3", "第二条", no = 2),
                )),
                post(6, "p2", "最新一条", createdAtMillis = at(2026, 12, 5, 22, 0)),
            ),
        )
        // The prompt teaches the universal placeholder format; fill the blanks in so the real
        // parser sees what a model would write.
        val prompt = WechatPromptKit.initialMomentsPrompt(WX_TIER_IMAGE)
            .replace("${'$'}{IMG_DECLARE}", "示例画面")
            .replace("${'$'}{GLOBAL_PROMPT}", "a sample prompt")
            .replace("${'$'}{VIDEO_DECLARE}", "示例画面")
        val out = WechatMomentsOps.applyMomentsBlocks(
            d,
            WechatReplyParser.extractMomentsBlocks(exampleBlock(prompt)),
            clock = at(2026, 12, 5, 23, 20),
            fromAi = true,
        )
        assertEquals(0, out.unrouted)
        assertEquals(2, out.addedPosts)
        val post7 = out.data.moments.first { it.id == out.createdPosts.first { p -> p.no == 7 }.id }
        val post8 = out.data.moments.first { it.id == out.createdPosts.first { p -> p.no == 8 }.id }
        // post id="7" + 三行：新动态被林芝夏点赞、评论（7.1），江棠阿姨回复（7.2 → 7.1）。
        assertEquals(listOf("p2"), post7.likes)
        assertEquals(2, post7.comments.size)
        assertEquals("p2", post7.comments[0].authorId)
        assertEquals(1, post7.comments[0].no)
        assertEquals("p1", post7.comments[1].authorId)
        assertEquals(2, post7.comments[1].no)
        assertEquals(post7.comments[0].id, post7.comments[1].replyToId)
        // post id="8"：没人互动。
        assertEquals(0, post8.likes.size)
        assertEquals(0, post8.comments.size)
        // 示例即测试：配图数量「1~3 个不等」在示例里要有体现——#7 三张、#8 一张，都不带分隔符。
        assertEquals(3, post7.images.size)
        assertEquals(listOf("示例画面", "示例画面", "示例画面"), post7.images.map { it.declare })
        assertEquals("下班了，一杯酒🥃", post7.text)
        assertEquals(1, post8.images.size)
        assertEquals("今天他回来吃饭了😄", post8.text)
        // post="3" 两行：赞落到已有动态 #3，评论编号接着 3.2 是 3.3，回复指向现状里的 3.2。
        val feed3 = out.data.moments.first { it.no == 3 }
        assertEquals(listOf("p2"), feed3.likes)
        val fresh = feed3.comments.last()
        assertEquals(3, fresh.no)
        assertEquals("c32", fresh.replyToId)
    }

    @Test fun `the text tier's moments example has no media and still routes`() {
        val d = data(
            contacts = listOf(contact("p1", "江棠阿姨"), contact("p2", "林芝夏"), contact("p3", "陈阳")),
            moments = listOf(
                post(3, "p1", "旧动态", comments = listOf(
                    comment("c31", WX_ME, "第一条", no = 1),
                    comment("c32", "p3", "第二条", no = 2),
                )),
                post(6, "p2", "最新一条", createdAtMillis = at(2026, 12, 5, 22, 0)),
            ),
        )
        val out = WechatMomentsOps.applyMomentsBlocks(
            d,
            WechatReplyParser.extractMomentsBlocks(exampleBlock(WechatPromptKit.initialMomentsPrompt(WX_TIER_TEXT))),
            clock = at(2026, 12, 5, 23, 20),
            fromAi = true,
            mediaTier = WX_TIER_TEXT,
        )
        assertEquals(0, out.unrouted)
        assertEquals(2, out.addedPosts)
        val post7 = out.data.moments.first { it.id == out.createdPosts.first { p -> p.no == 7 }.id }
        assertEquals("下班了，一杯酒🥃", post7.text)
        assertEquals(0, post7.images.size)
        val post8 = out.data.moments.first { it.id == out.createdPosts.first { p -> p.no == 8 }.id }
        assertEquals("今天他回来吃饭了😄", post8.text)
        assertEquals(0, post8.images.size)
    }

    @Test fun `moment media of a kind the feed's content tier lacks is dropped`() {
        val d = data(contacts = listOf(contact("p1", "林雨")))
        val blocks = WechatReplyParser.extractMomentsBlocks(
            "<moments>" +
                "<post author=\"林雨\" time=\"23:10\">看这个[img_Declare]一只猫[/img_Declare][image]a cat[/image][video_Declare]一段视频[/video_Declare][video]a clip[/video]</post>" +
                "</moments>",
        )
        val out = WechatMomentsOps.applyMomentsBlocks(
            d, blocks, clock = at(2026, 12, 5, 23, 20), fromAi = true, mediaTier = WX_TIER_TEXT,
        )
        assertEquals(1, out.addedPosts)
        assertEquals(0, out.media.size)
        assertEquals("看这个", out.data.moments.single().text)
        assertEquals(0, out.data.moments.single().images.size)
        // 视频版只留视频，生图版只留图。
        val videoOnly = WechatMomentsOps.applyMomentsBlocks(
            d, blocks, clock = at(2026, 12, 5, 23, 20), fromAi = true, mediaTier = WX_TIER_VIDEO,
        ).data.moments.single()
        assertEquals(1, videoOnly.images.size)
        assertEquals(WX_MSG_VIDEO, videoOnly.images[0].type)
        val imageOnly = WechatMomentsOps.applyMomentsBlocks(
            d, blocks, clock = at(2026, 12, 5, 23, 20), fromAi = true, mediaTier = WX_TIER_IMAGE,
        ).data.moments.single()
        assertEquals(1, imageOnly.images.size)
        assertEquals(WX_MSG_IMAGE, imageOnly.images[0].type)
    }

    @Test fun `the story prompt example routes through the real parser`() {
        // The example's stated assumptions: the feed ends at #4 (new posts start at #5), and
        // #2 already carries comment 2.1.
        val d = data(
            contacts = listOf(contact("p1", "林雨"), contact("p2", "陈阳")),
            moments = listOf(
                post(2, "p2", "旧动态", comments = listOf(comment("c21", WX_ME, "2.1 的内容", no = 1))),
                post(4, "p2", "最新一条", createdAtMillis = at(2026, 12, 5, 23, 0)),
            ),
        )
        val out = WechatMomentsOps.applyMomentsBlocks(
            d,
            WechatReplyParser.extractMomentsBlocks(exampleBlock(WechatPromptKit.initialStoryWechatPrompt(WX_TIER_IMAGE))),
            clock = at(2026, 12, 5, 23, 20),
            fromAi = true,
        )
        assertEquals(0, out.unrouted)
        assertEquals(2, out.addedPosts)
        val post5 = out.data.moments.first { it.id == out.createdPosts.first { p -> p.no == 5 }.id }
        assertEquals(listOf("p2"), post5.likes)
        assertEquals(2, post5.comments.size)
        assertEquals(post5.comments[0].id, post5.comments[1].replyToId)
        val post6 = out.data.moments.first { it.id == out.createdPosts.first { p -> p.no == 6 }.id }
        assertEquals(0, post6.likes.size + post6.comments.size)
        val feed2 = out.data.moments.first { it.no == 2 }
        assertEquals(listOf("p1"), feed2.likes)
        val fresh = feed2.comments.last()
        assertEquals(2, fresh.no)
        assertEquals("c21", fresh.replyToId)
    }

    @Test fun `empty feed tells the model the starting number`() {
        assertTrue(WechatMomentsOps.injectText(data(), 10).contains("本次新发的动态编号从 #1 起"))
    }

    @Test fun `comment numbers are backfilled by position and consistent gaps survive`() {
        val legacy = data(moments = listOf(
            post(1, "p1", comments = listOf(
                comment("a", "p1", "一", no = 0),
                comment("b", "p1", "二", no = 0),
            )),
            post(2, "p1", comments = listOf(
                comment("c", "p1", "一", no = 1),
                comment("d", "p1", "二", no = 3), // 2 was deleted: the gap is intentional
            )),
            post(3, "p1", comments = listOf(
                comment("e", "p1", "一", no = 1),
                comment("f", "p1", "二", no = 1), // duplicate: inconsistent, renumber
            )),
        ))
        val fixed = WechatMomentsOps.withCommentNos(legacy)
        assertEquals(listOf(1, 2), fixed.moments[0].comments.map { it.no })
        assertEquals(listOf(1, 3), fixed.moments[1].comments.map { it.no })
        assertEquals(listOf(1, 2), fixed.moments[2].comments.map { it.no })
        // A consistent document is returned as is (the same instance, no rewrite).
        assertTrue(WechatMomentsOps.withCommentNos(fixed) === fixed)
    }

    @Test fun `deleting a comment keeps the other numbers stable`() {
        val d = data(contacts = listOf(contact("p1", "林雨")), moments = listOf(
            post(1, "p1", comments = listOf(
                comment("c1", WX_ME, "一", no = 1),
                comment("c2", "p1", "二", no = 2),
                comment("c3", "p1", "三", no = 3),
            )),
        ))
        val after = WechatMomentsOps.deletedComment(d, "p1", "c2")
        assertEquals(listOf(1, 3), after.moments.single().comments.map { it.no })
    }

    // ----------------------------------------------------------------------
    // 【聊天记录】块（朋友圈请求注入：先时间过滤，再每窗口截断）
    // ----------------------------------------------------------------------

    private fun msg(text: String, at: Long, senderId: String = "c1") =
        WxMessage(id = "m$at$text", senderId = senderId, type = WX_MSG_TEXT, text = text, createdAtMillis = at)

    private fun chatsData(
        chats: List<WxChat> = emptyList(),
        nowMillis: Long = 0L,
        contacts: List<WxContact> = emptyList(),
    ) = WechatData(
        userInfo = WxUserInfo(nickname = "阿测"),
        contacts = contacts,
        chats = chats,
        nowMillis = nowMillis,
    )

    @Test fun `chat history filters by time window then caps per chat keeping the newest`() {
        val hour = 3600_000L
        val now = at(2026, 12, 25, 15, 0)
        // 窗口 = now − 1天5小时 .. now；两天前、未来时间都在窗口外。
        val d = chatsData(
            chats = listOf(
                WxChat(
                    id = "c1", type = WX_CHAT_SINGLE, contactId = "c1",
                    messages = listOf(
                        msg("很久以前", now - 2 * 24 * hour),
                        msg("还没有发生", now + hour),
                        msg("第一条", now - 2 * hour),
                        msg("第二条", now - hour),
                    ),
                ),
                WxChat(
                    id = "g1", type = WX_CHAT_GROUP, groupName = "摸鱼群", memberIds = listOf("c1", "c2"),
                    messages = listOf(msg("群里的", now - 3 * hour, senderId = "c2")),
                ),
            ),
            nowMillis = now,
            contacts = listOf(contact("c1", "林雨"), contact("c2", "陈阳")),
        )
        val text = WechatPromptKit.momentsChatHistoryText(d, now, days = 1, hours = 5, maxPerChat = 1)
        assertTrue(text.contains("与「林雨」的私聊"))
        assertTrue(text.contains("群聊「摸鱼群」"))
        assertTrue(text.contains("第二条"))
        assertFalse(text.contains("第一条"))
        assertFalse(text.contains("很久以前"))
        assertFalse(text.contains("还没有发生"))
        assertTrue(text.contains("群里的"))
    }

    @Test fun `chat history unlimited ignores the window entirely`() {
        val hour = 3600_000L
        val now = at(2026, 12, 25, 15, 0)
        val d = chatsData(
            chats = listOf(WxChat(
                id = "c1", type = WX_CHAT_SINGLE, contactId = "c1",
                messages = listOf(msg("四十天前", now - 40 * 24 * hour)),
            )),
            nowMillis = now,
            contacts = listOf(contact("c1", "林雨")),
        )
        val text = WechatPromptKit.momentsChatHistoryText(d, now, days = -1, hours = 0, maxPerChat = 10)
        assertTrue(text.contains("四十天前"))
    }

    @Test fun `chat history is blank when no window has messages in range`() {
        val hour = 3600_000L
        val now = at(2026, 12, 25, 15, 0)
        val d = chatsData(
            chats = listOf(WxChat(
                id = "c1", type = WX_CHAT_SINGLE, contactId = "c1",
                messages = listOf(msg("太旧了", now - 10 * 24 * hour)),
            )),
            nowMillis = now,
            contacts = listOf(contact("c1", "林雨")),
        )
        assertEquals("", WechatPromptKit.momentsChatHistoryText(d, now, days = 1, hours = 0, maxPerChat = 10))
        // 没有任何窗口的空手机同样为空。
        assertEquals("", WechatPromptKit.momentsChatHistoryText(chatsData(emptyList(), now, emptyList()), now, days = 1, hours = 0, maxPerChat = 10))
    }

    @Test fun `moments system prompt carries the chat history block only when it is not blank`() {
        val now = at(2026, 12, 25, 15, 0)
        val d = chatsData(
            chats = listOf(WxChat(
                id = "c1", type = WX_CHAT_SINGLE, contactId = "c1",
                messages = listOf(msg("你好", now - 3600_000L)),
            )),
            nowMillis = now,
            contacts = listOf(contact("c1", "林雨")),
        )
        val block = WechatPromptKit.momentsChatHistoryText(d, now, days = 1, hours = 0, maxPerChat = 10)
        val with = WechatPromptKit.buildMomentsSystemPrompt(
            WechatSettings(), d, worldText = "", storyContext = "", characterContext = "",
            nowMillis = now, lastRefreshMillis = 0L, chatHistoryText = block,
        )
        assertTrue(with.contains("【聊天记录】"))
        val without = WechatPromptKit.buildMomentsSystemPrompt(
            WechatSettings(), d, worldText = "", storyContext = "", characterContext = "",
            nowMillis = now, lastRefreshMillis = 0L, chatHistoryText = "",
        )
        assertFalse(without.contains("【聊天记录】"))
    }

    // ----------------------------------------------------------------------
    // 互动之后的私聊（待互动入口的 <wechat> 块，2026-12-28）
    // ----------------------------------------------------------------------

    private fun chatBlock(chatType: String, name: String, vararg lines: String) =
        """<wechat chatType="$chatType" chatName="$name">""" + "\n" + lines.joinToString("\n") + "\n</wechat>"

    @Test fun `only the interactions prompt allows the follow-up chat block`() {
        val now = at(2026, 12, 25, 23, 0)
        val d = data(contacts = listOf(contact("c1", "林雨")), nowMillis = now)
        val with = WechatPromptKit.buildMomentsSystemPrompt(
            WechatSettings(), d, worldText = "", storyContext = "", characterContext = "",
            nowMillis = now, lastRefreshMillis = 0L, allowChatBlocks = true,
        )
        assertTrue(with.contains("【互动之后的私聊】"))
        assertTrue(with.contains("<wechat chatType=\"single\""))
        // The rules name the user the way the rest of the prompt does.
        assertFalse(with.contains("{{user}}"))
        val without = WechatPromptKit.buildMomentsSystemPrompt(
            WechatSettings(), d, worldText = "", storyContext = "", characterContext = "",
            nowMillis = now, lastRefreshMillis = 0L,
        )
        assertFalse(without.contains("【互动之后的私聊】"))
        assertFalse(without.contains("chatType=\"single\""))
        // Only the interactions ask points at the rule; the refresh ask does not.
        assertTrue(WechatPromptKit.momentsInteractionsUserTurn("#1 晚风").contains("【互动之后的私聊】"))
        assertFalse(WechatPromptKit.momentsRefreshUserTurn().contains("私聊"))
    }

    @Test fun `a follow-up chat lands in the interacting contact's window`() {
        val now = at(2026, 12, 25, 23, 0)
        val d = data(contacts = listOf(contact("c1", "林雨")), nowMillis = now)
        val blocks = WechatReplyParser.extractReplyBlocks(
            chatBlock(
                WX_CHAT_SINGLE, "林雨",
                "[22:50] [文本]林雨: 你刚才那条动态的图哪儿拍的？",
                "[22:51] [文本]林雨: 我也想去看看",
            ),
        )
        val apply = WechatMomentsOps.applyMomentsChatBlocks(d, blocks, setOf("c1"), now)
        assertEquals("c1", apply.chatId)
        assertEquals(2, apply.added.size)
        val chat = apply.data.chats.single()
        assertEquals("c1", chat.id)
        assertEquals("c1", chat.contactId)
        assertEquals(2, chat.messages.size)
        assertEquals(2, chat.unread)
        assertTrue(chat.messages.all { it.senderId == "c1" && it.fromAi && it.type == WX_MSG_TEXT })
        assertTrue(chat.messages[0].text.contains("图哪儿拍的"))
        // The follow-up is stamped by the phone clock; the caller's clock is not moved here.
        assertEquals(now, apply.data.nowMillis)
    }

    @Test fun `a follow-up chat needs a real interaction this round`() {
        val now = at(2026, 12, 25, 23, 0)
        val d = data(contacts = listOf(contact("c1", "林雨"), contact("c2", "陈阳")), nowMillis = now)
        val blocks = WechatReplyParser.extractReplyBlocks(
            chatBlock(WX_CHAT_SINGLE, "林雨", "[22:50] [文本]林雨: 在吗"),
        )
        // Nobody interacted: no cause, no chat.
        val none = WechatMomentsOps.applyMomentsChatBlocks(d, blocks, emptySet(), now)
        assertTrue(none.added.isEmpty())
        assertTrue(none.data.chats.isEmpty())
        // The named contact did not interact this round: dropped, nothing lands.
        val other = WechatMomentsOps.applyMomentsChatBlocks(d, blocks, setOf("c2"), now)
        assertTrue(other.added.isEmpty())
        assertTrue(other.data.chats.isEmpty())
        assertEquals(1, other.unrouted)
    }

    @Test fun `a follow-up chat is one private window with at most four lines`() {
        val now = at(2026, 12, 25, 23, 0)
        val d = data(
            contacts = listOf(contact("c1", "林雨"), contact("c2", "陈阳")),
            nowMillis = now,
        )
        // A group block is not this feature.
        val group = WechatReplyParser.extractReplyBlocks(
            chatBlock(WX_CHAT_GROUP, "林雨", "[22:50] [文本]林雨: 群里的"),
        )
        assertTrue(WechatMomentsOps.applyMomentsChatBlocks(d, group, setOf("c1"), now).added.isEmpty())
        // Two private blocks: only the first lands (one window per round).
        val two = WechatReplyParser.extractReplyBlocks(
            chatBlock(WX_CHAT_SINGLE, "林雨", "[22:50] [文本]林雨: 第一条") + "\n" +
                chatBlock(WX_CHAT_SINGLE, "陈阳", "[22:51] [文本]陈阳: 第二条"),
        )
        val first = WechatMomentsOps.applyMomentsChatBlocks(d, two, setOf("c1", "c2"), now)
        assertEquals("c1", first.chatId)
        assertEquals(1, first.added.size)
        assertEquals(1, first.data.chats.size)
        // The prompt asks for 1–3 lines; six written lose the rest.
        val long = WechatReplyParser.extractReplyBlocks(
            chatBlock(WX_CHAT_SINGLE, "林雨", *Array(6) { "[22:5$it] [文本]林雨: 第${it}条" }),
        )
        assertEquals(
            WechatMomentsOps.MAX_CHAT_LINES_PER_REPLY,
            WechatMomentsOps.applyMomentsChatBlocks(d, long, setOf("c1"), now).added.size,
        )
    }

    @Test fun `a follow-up chat appends to the existing window after its last message`() {
        val now = at(2026, 12, 25, 23, 0)
        val last = at(2026, 12, 25, 22, 40)
        val d = chatsData(
            chats = listOf(WxChat(
                id = "c1", type = WX_CHAT_SINGLE, contactId = "c1",
                messages = listOf(msg("睡前聊聊", last)),
            )),
            nowMillis = now,
            contacts = listOf(contact("c1", "林雨")),
        ).copy(moments = emptyList())
        val blocks = WechatReplyParser.extractReplyBlocks(
            // Stamped earlier than the window's last message: pinned after it.
            chatBlock(WX_CHAT_SINGLE, "林雨", "[21:00] [文本]林雨: 刚看完你朋友圈"),
        )
        val apply = WechatMomentsOps.applyMomentsChatBlocks(d, blocks, setOf("c1"), now)
        val chat = apply.data.chats.single()
        assertEquals(2, chat.messages.size)
        // 只数这一轮新来的那条；窗口原来的消息不重复计未读。
        assertEquals(1, chat.unread)
        // 早于窗口最后一条的时间戳被钉到最后一条之后（同一分钟等于它），不会插到历史里。
        assertTrue(chat.messages.last().createdAtMillis >= last)
        assertTrue(chat.messages.last().createdAtMillis <= now)
    }
}
