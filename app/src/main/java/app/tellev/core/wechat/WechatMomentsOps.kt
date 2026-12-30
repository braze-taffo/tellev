package app.tellev.core.wechat

import java.util.Calendar
import java.util.UUID

/**
 * The moments feed's pure logic, free of storage and providers (so the rules are unit-tested
 * directly): model output (`<moments>` blocks) merged into the feed, the user's own writes
 * (publish / like / comment / edit / delete), the cleanup when contacts leave, and the text
 * the story is given about the feed (`{{wxMoments}}`). [WechatComms] and [WechatViewModel]
 * persist what these compute.
 */
object WechatMomentsOps {

    /** The feed keeps only the most recent posts; older ones drop with their comments. */
    const val MAX_POSTS = 200

    /** Media items accepted per post (pictures and videos alike); anything beyond is dropped at parse time. */
    const val MAX_IMAGES_PER_POST = 4

    /** New posts accepted from one reply (the prompts ask for 1–3). */
    const val MAX_NEW_POSTS_PER_REPLY = 5

    private fun newId(prefix: String): String =
        "$prefix-${System.currentTimeMillis()}-${UUID.randomUUID().toString().substring(0, 6)}"

    /** The number the next post gets; existing numbers never change. */
    fun nextNo(data: WechatData): Int = (data.moments.maxOfOrNull { it.no } ?: 0) + 1

    /** The comment number the next comment under [post] gets; gaps after deletions stay. */
    fun nextCommentNo(post: WxMomentPost): Int = (post.comments.maxOfOrNull { it.no } ?: 0) + 1

    /**
     * Backfill comment numbers for data written before [WxMomentComment.no] existed: any post
     * holding a zero (or duplicate) number gets its whole comment list renumbered by position —
     * which is exactly what the injected text used to display, so old story floors' references
     * stay valid. Posts with consistent numbers (gaps after deletions included) are untouched.
     */
    fun withCommentNos(data: WechatData): WechatData {
        var changed = false
        val moments = data.moments.map { post ->
            val seen = mutableSetOf<Int>()
            var dirty = post.comments.any { it.no <= 0 }
            for (comment in post.comments) {
                if (comment.no > 0 && !seen.add(comment.no)) dirty = true
            }
            if (!dirty) return@map post
            changed = true
            post.copy(comments = post.comments.mapIndexed { index, comment -> comment.copy(no = index + 1) })
        }
        return if (changed) data.copy(moments = moments) else data
    }

    /** Posts (or comments) on the feed that still owe an interaction, for the orange bar. */
    fun awaitingCount(data: WechatData): Int =
        data.moments.count { it.awaitingInteractions } +
            data.moments.sumOf { post -> post.comments.count { it.awaitingReply } }

    // ----------------------------------------------------------------------
    // Model output → feed
    // ----------------------------------------------------------------------

    /** What merging `<moments>` blocks changed; see [applyMomentsBlocks]. */
    data class MomentApply(
        val data: WechatData,
        val addedPosts: Int = 0,
        val addedComments: Int = 0,
        val addedLikes: Int = 0,
        /** Lines whose author named nobody on the phone, or that referenced an unknown post. */
        val unrouted: Int = 0,
        /** What each skipped line was, in written order (the notice names them). */
        val skipped: List<SkippedLine> = emptyList(),
        /** (postId, imageId) of the picture slots that need generation. */
        val media: List<Pair<String, String>> = emptyList(),
        /** The posts this batch created, for the story-floor bookkeeping. */
        val createdPosts: List<WxMomentPost> = emptyList(),
        /** (postId, comment) this batch created, for the story-floor bookkeeping. */
        val createdComments: List<Pair<String, WxMomentComment>> = emptyList(),
        /** (postId, likerId) this batch created, for the story-floor bookkeeping. */
        val createdLikes: List<Pair<String, String>> = emptyList(),
    )

    /**
     * A moments line the phone could not place: who wrote it ([name] as the model spelled it,
     * the user's own name included — the story must not act as the user), and for a like or a
     * comment the post it named ([post] without its `#`, "?" when it named none).
     */
    data class SkippedLine(val kind: Kind, val name: String, val post: String = "") {
        enum class Kind { POST, LIKE, COMMENT }
    }

    /** `#4` / `4` / `` → what [SkippedLine.post] holds. */
    private fun postRef(raw: String?): String = raw.orEmpty().trim().removePrefix("#").ifEmpty { "?" }

    /**
     * Merge parsed `<moments>` blocks into [data]. Posts are numbered from [nextNo]; a reply
     * contributes at most [MAX_NEW_POSTS_PER_REPLY] of them, dated within `[earliest, clock]`
     * (a post stamped later than "now" is pinned to it, one older than the feed has reached is
     * pinned to `earliest`).
     *
     * Interactions reach **any** post the reply names: the feed's existing ones by number, and
     * the ones this same reply writes — by the `id` the model declared or by the real number it
     * got. A number the model declared counts before the feed's, so a mis-declared id still
     * resolves to what the model meant. Posts are processed first, then likes, then comments in
     * their written order, so a comment can answer an earlier one of the same batch.
     *
     * Every comment carries a stable per-post number ([WxMomentComment.no], continuing after
     * the post's existing ones); a declared id that differs is kept as an alias so the model's
     * own `replyTo` still hits it. A `replyTo` that resolves to nothing leaves the comment as
     * a plain comment (the text survives, only the link is lost).
     *
     * Times are pinned, never dropped: a comment is not older than its post, its answered
     * comment, or the previous comment of this batch on the same post; nothing is newer than
     * the clock. Authors and likers must name a contact of the phone (the model never writes
     * as the user), and a contact does not like their own post; unmatched lines are dropped and
     * counted in [MomentApply.unrouted]. An interaction with the user's own post clears its
     * 待互动 marker; a reply by a post's author to the user's comment clears that comment's
     * 待回复 marker.
     */
    fun applyMomentsBlocks(
        data: WechatData,
        blocks: List<WechatReplyParser.MomentsBlock>,
        clock: Long,
        fromAi: Boolean,
        storyMessageId: String = "",
        earliest: Long = 0L,
        /** The content tier of the moments slot; a kind it does not ask for is dropped to text. */
        mediaTier: String? = null,
    ): MomentApply {
        val byName = data.contacts.filter { !it.blocked }.associateBy { it.displayName() }
        val byNickname = data.contacts.filter { !it.blocked }.associateBy { it.nickname }

        fun contactOf(name: String?): WxContact? {
            val n = name?.trim().orEmpty()
            if (n.isEmpty()) return null
            return byName[n] ?: byNickname[n]
        }

        // The feed as it was, plus the posts this batch creates; `idByNo` backs the story-floor
        // bookkeeping, which needs the post's id for both kinds.
        val existing = data.moments.associateBy { it.no }
        val idByNo = existing.values.associate { it.no to it.id }.toMutableMap()
        var no = nextNo(data)
        val posts = mutableListOf<WxMomentPost>()
        val likes = mutableListOf<Pair<Int, String>>() // postNo → liker id
        val comments = mutableListOf<Triple<Int, WxMomentComment, WxMomentComment?>>() // postNo, comment, cleared target
        var unrouted = 0
        val skipped = mutableListOf<SkippedLine>()

        // What the model's written references mean. Declared ids count before the feed's own
        // numbers: if the model numbered a new post "4" while an old #4 exists, "4" means the
        // new one — the declaration is the intent.
        val postByRef = mutableMapOf<String, WxMomentPost>()
        val commentByRef = mutableMapOf<String, WxMomentComment>()

        /** `12` → `3.12`: a bare sequence is read against the post it appears with. */
        fun labelFor(postNo: Int, raw: String): String {
            val ref = raw.trim().removePrefix("#")
            return if (ref.contains('.')) ref else "$postNo.$ref"
        }

        fun resolvePost(refRaw: String): WxMomentPost? {
            val ref = refRaw.trim().removePrefix("#")
            if (ref.isEmpty()) return null
            postByRef[ref]?.let { return it }
            val numeric = ref.toIntOrNull() ?: return null
            return existing[numeric] ?: posts.firstOrNull { it.no == numeric }
        }

        fun resolveComment(postNo: Int, refRaw: String): WxMomentComment? {
            val label = labelFor(postNo, refRaw)
            commentByRef[label]?.let { return it }
            val seq = label.substringAfter('.', "").toIntOrNull() ?: return null
            if (label.substringBefore('.') != postNo.toString()) return null
            return existing[postNo]?.comments?.firstOrNull { it.no == seq }
        }

        // ① Posts first: interactions later in the same reply must be able to reach them.
        for (block in blocks) {
            for (parsed in block.posts) {
                if (posts.size >= MAX_NEW_POSTS_PER_REPLY) break
                // The user is not a poster the model may write as.
                val author = contactOf(parsed.author)
                if (author == null) {
                    unrouted++
                    skipped += SkippedLine(SkippedLine.Kind.POST, parsed.author.trim())
                    continue
                }
                val createdAt = resolveMomentTime(parsed.time, clock, earliest, clock)
                // A kind the feed's content tier does not ask for is dropped (the model wrote
                // past its rules); what the post showed beyond its text is lost with it.
                val images = parsed.media.filter { tierShows(mediaTier, it.type) }.take(MAX_IMAGES_PER_POST).map {
                    WxMomentImage(id = newId("wxi"), type = it.type, prompt = it.prompt, declare = it.declare)
                }
                val post = WxMomentPost(
                    id = newId("wxp"),
                    no = no++,
                    contactId = author.id,
                    text = parsed.text,
                    images = images,
                    createdAtMillis = createdAt,
                    fromAi = fromAi,
                    storyMessageId = storyMessageId,
                    location = parsed.location,
                )
                posts += post
                idByNo[post.no] = post.id
                // A post the model did not number still resolves by its real number; one it
                // did number resolves by that too (first declaration wins on a clash).
                postByRef.putIfAbsent(post.no.toString(), post)
                if (parsed.id.isNotEmpty()) postByRef.putIfAbsent(parsed.id, post)
            }
        }

        // Comments created so far per post: numbering and the "not before the previous one"
        // floor both read this.
        val batchComments = mutableMapOf<Int, MutableList<WxMomentComment>>()

        // ② Likes (no time, no ids to keep).
        for (block in blocks) {
            for (parsed in block.likes) {
                val post = resolvePost(parsed.post)
                val liker = contactOf(parsed.by)
                if (post == null || liker == null) {
                    unrouted++
                    skipped += SkippedLine(SkippedLine.Kind.LIKE, parsed.by.trim(), postRef(parsed.post))
                    continue
                }
                // A contact does not like their own post (WeChat has no such display).
                if (liker.id == post.contactId) {
                    unrouted++
                    skipped += SkippedLine(SkippedLine.Kind.LIKE, parsed.by.trim(), post.no.toString())
                    continue
                }
                // A like given twice is the same like, not an error.
                if (liker.id !in post.likes) likes += post.no to liker.id
            }
        }

        // ③ Comments in written order, so a reply can answer an earlier one of this batch.
        for (block in blocks) {
            for (parsed in block.comments) {
                val post = resolvePost(parsed.post)
                val author = contactOf(parsed.by)
                if (post == null || author == null) {
                    unrouted++
                    skipped += SkippedLine(SkippedLine.Kind.COMMENT, parsed.by.trim(), postRef(parsed.post))
                    continue
                }
                val replied = if (parsed.replyTo.isEmpty()) null else resolveComment(post.no, parsed.replyTo)
                // 模型经常把「作者回复用户」写成不带 replyTo 的直接评论。作者在自己动态下
                // 评论、而用户正好有一条待回复的评论时，按回复处理（微信里这就是回复），
                // 义务才能真的被清掉；没有待回复评论时仍是普通评论。
                val implicitReply = replied == null && parsed.replyTo.isEmpty() &&
                    author.id == post.contactId && post.contactId.isNotBlank()
                val answered = replied
                    ?: if (implicitReply) post.comments.lastOrNull { it.awaitingReply } else null
                // Real number: continuing the post's existing ones and this batch's so far.
                val seq = maxOf(
                    post.comments.maxOfOrNull { it.no } ?: 0,
                    batchComments[post.no]?.maxOfOrNull { it.no } ?: 0,
                ) + 1
                // Not older than the post, the answered comment, or the previous comment of
                // this batch on the same post; pinned into [floor, clock].
                val floor = maxOf(
                    post.createdAtMillis,
                    answered?.createdAtMillis ?: 0L,
                    batchComments[post.no]?.lastOrNull()?.createdAtMillis ?: 0L,
                )
                val createdAt = resolveMomentTime(parsed.time, clock, floor, clock)
                val comment = WxMomentComment(
                    id = newId("wxc"),
                    authorId = author.id,
                    text = parsed.text,
                    replyToId = answered?.id.orEmpty(),
                    createdAtMillis = createdAt,
                    fromAi = fromAi,
                    storyMessageId = storyMessageId,
                    no = seq,
                )
                // The post author answering the user's comment settles the 待回复 obligation.
                val cleared = answered?.takeIf {
                    it.awaitingReply && author.id == post.contactId && post.contactId.isNotBlank()
                }
                batchComments.getOrPut(post.no) { mutableListOf() } += comment
                comments += Triple(post.no, comment, cleared)
                // The real label always resolves; a declared id that differs becomes an alias.
                commentByRef["${post.no}.$seq"] = comment
                if (parsed.id.isNotEmpty()) {
                    commentByRef.putIfAbsent(labelFor(post.no, parsed.id), comment)
                }
            }
        }

        var moments = data.moments
        if (posts.isNotEmpty()) moments = moments + posts
        if (likes.isNotEmpty()) {
            val added = likes.groupBy({ it.first }, { it.second })
            moments = moments.map { post ->
                val fresh = added[post.no].orEmpty().filter { it !in post.likes }
                if (fresh.isEmpty()) post else post.copy(likes = post.likes + fresh)
            }
        }
        if (comments.isNotEmpty()) {
            val byPost = comments.groupBy({ it.first }, { it.second to it.third })
            moments = moments.map { post ->
                val fresh = byPost[post.no].orEmpty()
                if (fresh.isEmpty()) return@map post
                var updated = post.copy(comments = post.comments + fresh.map { it.first })
                if (post.contactId == WX_ME) {
                    // An interaction with the user's own post has arrived: it owes nothing more.
                    updated = updated.copy(awaitingInteractions = false)
                }
                val clearedIds = fresh.mapNotNull { it.second?.id }.toSet()
                if (clearedIds.isNotEmpty()) {
                    updated = updated.copy(comments = updated.comments.map {
                        if (it.id in clearedIds) it.copy(awaitingReply = false) else it
                    })
                }
                updated
            }
        }
        moments = trimmed(moments)
        return MomentApply(
            data = data.copy(moments = moments),
            addedPosts = posts.size,
            addedComments = comments.size,
            addedLikes = likes.size,
            unrouted = unrouted,
            skipped = skipped,
            media = posts.flatMap { post -> post.images.map { post.id to it.id } },
            createdPosts = posts,
            createdComments = comments.mapNotNull { (postNo, comment, _) ->
                idByNo[postNo]?.let { it to comment }
            },
            createdLikes = likes.mapNotNull { (postNo, liker) ->
                idByNo[postNo]?.let { it to liker }
            },
        )
    }

    /** The feed capped to its newest [MAX_POSTS] (by post number); the rest drop with their comments. */
    private fun trimmed(moments: List<WxMomentPost>): List<WxMomentPost> =
        if (moments.size <= MAX_POSTS) moments else moments.sortedByDescending { it.no }.take(MAX_POSTS)

    /**
     * A stamped moments time in epoch millis: missing fields come from [upper] (the phone's
     * "now"), then the result is pinned into `[lower, upper]`. Unlike chat lines there is no
     * "ahead means yesterday" reading — the prompts date posts into the reached past, and a
     * sloppy future stamp simply means "now".
     */
    fun resolveMomentTime(time: WechatReplyParser.ParsedTime?, upper: Long, lower: Long, clock: Long): Long {
        if (time == null) return upper
        // java.time 前推格里历（2026-12-27），与聊天消息时间同一套历法。
        val zone = java.time.ZoneId.systemDefault()
        val base = java.time.Instant.ofEpochMilli(clock).atZone(zone)
        val year = if (time.year > 0) time.year else base.year
        val month = if (time.month > 0) time.month else base.monthValue
        val day = if (time.month > 0) {
            time.day.coerceIn(1, java.time.YearMonth.of(year, month).lengthOfMonth())
        } else {
            base.dayOfMonth
        }
        val millis = java.time.LocalDateTime.of(year, month, day, time.hour, time.minute)
            .atZone(zone).toInstant().toEpochMilli()
        return millis.coerceIn(minOf(lower, upper), upper)
    }

    // ----------------------------------------------------------------------
    // The interactions round's follow-up chats (2026-12-28)
    // ----------------------------------------------------------------------

    /** Chat lines one moments reply may carry in its `<wechat>` block (the prompt asks for 1–3). */
    const val MAX_CHAT_LINES_PER_REPLY = 4

    /** What merging a moments reply's `<wechat>` block changed; see [applyMomentsChatBlocks]. */
    data class ChatApply(
        val data: WechatData,
        /** The messages appended to the window, in order (its pictures still need generating). */
        val added: List<WxMessage> = emptyList(),
        /** The window they landed in; blank when none did. */
        val chatId: String = "",
        /** Blocks that named nobody eligible, or held no usable message line. */
        val unrouted: Int = 0,
    )

    /**
     * Land the follow-up private chat of a 待互动 reply (the `<wechat>` block the
     * [WechatPromptKit.buildMomentsSystemPrompt] rules allow): the model may let **one**
     * contact who really interacted this round — liking / commenting the user's post, or
     * answering the user's comment ([WechatComms] builds the id set from what the same
     * reply's moments block actually added) — send 1–3 lines, straight into that contact's
     * private window with the unread count bumped. Only the first usable block lands.
     *
     * Interactions are the cause and the chat the effect: a blank [interactedContactIds]
     * takes nothing (no interaction this round, no follow-up), and a block naming a contact
     * outside it is dropped. Temporary (nearby) windows never take these — the follow-up is
     * a friend messaging the user, not a stranger's knock.
     */
    fun applyMomentsChatBlocks(
        data: WechatData,
        blocks: List<WechatReplyParser.ReplyBlock>,
        interactedContactIds: Set<String>,
        clock: Long,
        /** The content tier of the SINGLE slot; a kind it does not ask for degrades to text. */
        mediaTier: String? = null,
    ): ChatApply {
        if (blocks.isEmpty() || interactedContactIds.isEmpty()) return ChatApply(data)
        var unrouted = 0
        for (block in blocks) {
            // A private follow-up only: a group block or an unnamed one is not this feature.
            if (block.chatType == WX_CHAT_GROUP) {
                unrouted++
                continue
            }
            val name = block.chatName?.trim().orEmpty()
            val contact = if (name.isEmpty()) null else data.contacts.firstOrNull {
                !it.blocked && (it.displayName() == name || it.nickname == name)
            }
            if (contact == null || contact.id !in interactedContactIds) {
                unrouted++
                continue
            }
            val window = data.chats.firstOrNull {
                it.type == WX_CHAT_SINGLE && it.contactId == contact.id && it.nearbyPersonId.isBlank()
            } ?: WxChat(id = contact.id, type = WX_CHAT_SINGLE, contactId = contact.id)
            val lines = WechatReplyParser.parseBlock(block)
                .filter { it.action.isEmpty() }
                .take(MAX_CHAT_LINES_PER_REPLY)
            val fresh = WechatReplyAssembler.messagesFromLines(
                window, data, lines, clock, mediaTier = mediaTier, aiReply = true,
            )
            if (fresh.isEmpty()) {
                unrouted++
                continue
            }
            val chats = if (data.chats.any { it.id == window.id }) {
                data.chats.map {
                    if (it.id != window.id) it
                    else it.copy(messages = it.messages + fresh, unread = it.unread + fresh.size)
                }
            } else {
                data.chats + window.copy(messages = window.messages + fresh, unread = window.unread + fresh.size)
            }
            return ChatApply(data.copy(chats = chats), added = fresh, chatId = window.id)
        }
        return ChatApply(data, unrouted = unrouted)
    }

    // ----------------------------------------------------------------------
    // The user's own writes
    // ----------------------------------------------------------------------

    /** The user's own post (v1: text only), stamped with the phone clock, awaiting interactions. */
    fun userPost(data: WechatData, id: String, text: String, clock: Long): WechatData = data.copy(
        moments = trimmed(data.moments + WxMomentPost(
            id = id,
            no = nextNo(data),
            contactId = WX_ME,
            text = text,
            createdAtMillis = clock,
            awaitingInteractions = true,
        )),
    )

    /** The phone with the user's like on [postId] toggled (likes carry no time). */
    fun toggleMyLike(data: WechatData, postId: String): WechatData = data.copy(
        moments = data.moments.map { post ->
            if (post.id != postId) post else post.copy(
                likes = if (WX_ME in post.likes) post.likes - WX_ME else post.likes + WX_ME,
            )
        },
    )

    /**
     * The user's like on a **stranger's** moments post (V2 §7: posts live in
     * [WxNearbyPerson.moments], not the main feed) toggled. The like feeds back into the
     * archive — a liked stranger scores +4 on the next knock round.
     */
    fun toggleMyStrangerLike(data: WechatData, postId: String): WechatData = data.copy(
        nearbyPeople = data.nearbyPeople.map { person ->
            if (person.moments.none { it.id == postId }) person
            else person.copy(moments = person.moments.map { post ->
                if (post.id != postId) post
                else post.copy(likes = if (WX_ME in post.likes) post.likes - WX_ME else post.likes + WX_ME)
            })
        },
    )

    /**
     * The user comments (or replies to [replyToId]) under [postId]. Under a contact's post the
     * comment starts a 待回复 obligation; under the user's own post none arises.
     */
    fun userComment(data: WechatData, postId: String, commentId: String, text: String, clock: Long, replyToId: String = ""): WechatData =
        data.copy(
            moments = data.moments.map { post ->
                if (post.id != postId) post else post.copy(comments = post.comments + WxMomentComment(
                    id = commentId,
                    authorId = WX_ME,
                    text = text,
                    replyToId = replyToId,
                    createdAtMillis = clock,
                    // Under a contact's post the comment starts a 待回复 obligation; under the
                    // user's own post (contactId = WX_ME) none arises.
                    awaitingReply = post.contactId != WX_ME,
                    no = nextCommentNo(post),
                ))
            },
        )

    /** The post [postId] saying [text] instead (long-press → 编辑). */
    fun editedPost(data: WechatData, postId: String, text: String): WechatData = data.copy(
        moments = data.moments.map { if (it.id == postId) it.copy(text = text) else it },
    )

    /** The feed without the post [postId]; its comments go with it. */
    fun deletedPost(data: WechatData, postId: String): WechatData = scrubImports(data.copy(
        moments = data.moments.filterNot { it.id == postId },
    ), setOf(postId), emptySet(), emptySet())

    /** The comment [commentId] saying [text] instead; replies to it keep pointing at it. */
    fun editedComment(data: WechatData, postId: String, commentId: String, text: String): WechatData = data.copy(
        moments = data.moments.map {
            if (it.id != postId) it else it.copy(comments = it.comments.map {
                if (it.id == commentId) it.copy(text = text) else it
            })
        },
    )

    /**
     * The comment [commentId] deleted, together with the replies to it — which also ends any
     * 待回复 obligation it carried.
     */
    fun deletedComment(data: WechatData, postId: String, commentId: String): WechatData {
        val post = data.momentPost(postId) ?: return data
        val gone = mutableSetOf(commentId)
        var changed = true
        while (changed) {
            changed = false
            for (comment in post.comments) {
                if (comment.replyToId in gone && comment.id !in gone) {
                    gone += comment.id
                    changed = true
                }
            }
        }
        return scrubImports(data.copy(
            moments = data.moments.map {
                if (it.id != postId) it else it.copy(comments = it.comments.filterNot { c -> c.id in gone })
            },
        ), emptySet(), gone, emptySet())
    }

    // ----------------------------------------------------------------------
    // Contacts leaving the phone
    // ----------------------------------------------------------------------

    /**
     * The feed after contacts [removedIds] have left: their posts go (comments with them),
     * their likes and comments on the remaining posts too, and replies to their removed
     * comments go as well. A contact the user blocked stays on the feed but is filtered out of
     * every request, so it produces nothing new ([applyMomentsBlocks] drops their names).
     */
    fun cleanupRemovedContacts(data: WechatData, removedIds: Set<String>): WechatData {
        if (removedIds.isEmpty()) return data
        val goneComments = mutableSetOf<Pair<String, String>>() // postId to commentId
        val moments = data.moments.mapNotNull { post ->
            if (post.contactId in removedIds) {
                post.comments.forEach { goneComments += post.id to it.id }
                return@mapNotNull null
            }
            var updated = post.copy(
                likes = post.likes.filterNot { it in removedIds },
                comments = post.comments.filterNot { it.authorId in removedIds },
            )
            post.comments.forEach { if (it.authorId in removedIds) goneComments += post.id to it.id }
            // Replies to comments that just left go too, recursively.
            var changed = true
            while (changed) {
                changed = false
                val gone = goneComments.map { it.second }.toSet()
                val dropped = updated.comments.filter { it.replyToId.isNotBlank() && it.replyToId in gone }
                if (dropped.isNotEmpty()) {
                    dropped.forEach { goneComments += post.id to it.id }
                    updated = updated.copy(comments = updated.comments - dropped.toSet())
                    changed = true
                }
            }
            updated
        }
        return scrubImports(
            data.copy(moments = trimmed(moments)),
            removedIds,
            goneComments.map { it.second }.toSet(),
            removedIds,
        )
    }

    /**
     * Drop the deleted / gone items from every floor's import record, so the floor counts as
     * read and does not bring them back (the same rule as [WechatReplyAssembler.deletedMessage]).
     * Likes of a removed liker are withdrawn by matching their id.
     */
    private fun scrubImports(
        data: WechatData,
        removedPostIds: Set<String>,
        removedCommentIds: Set<String>,
        removedLikers: Set<String>,
    ): WechatData {
        if (removedPostIds.isEmpty() && removedCommentIds.isEmpty() && removedLikers.isEmpty()) return data
        return data.copy(
            storyImports = data.storyImports.map { import -> import.copy(
                momentPostIds = import.momentPostIds - removedPostIds,
                momentCommentIds = import.momentCommentIds.filterNot { entry ->
                    entry.substringAfterLast(':') in removedCommentIds
                },
                momentLikes = import.momentLikes.filterNot { entry ->
                    entry.substringAfterLast(':') in removedLikers
                },
            ) },
        )
    }

    // ----------------------------------------------------------------------
    // What the story is told about the feed ({{wxMoments}})
    // ----------------------------------------------------------------------

    /**
     * The feed for the story's request, newest post first, at most [maxMoments] of them —
     * except posts that owe an interaction (or whose comment does), which ride along however
     * many newer posts there are: the story must see what it is asked to respond to. Lines
     * carry the stable `#no` the model's `<like post="…">` / `<comment post="…">` reference.
     */
    fun injectText(
        data: WechatData,
        maxMoments: Int,
        mediaTier: String? = null,
        /** 最近多少条图片 / 视频带全文提示词（[WechatSettings.mediaPromptFullCount]）；0 = 全部全文。 */
        mediaFullCount: Int = WechatPromptKit.HISTORY_FULL_MEDIA_COUNT,
        /** 距微信当前时间往回看的天数；-1 = 不限时间。 */
        days: Int = -1,
        /** 时间窗口的小时部分（0–23），配合 [days]。 */
        hours: Int = 0,
    ): String {
        val next = nextNo(data)
        if (data.moments.isEmpty()) return "朋友圈（还没有任何动态；本次新发的动态编号从 #$next 起）"
        val cutoff = if (days < 0 || !wxTimeKnown(data.nowMillis)) Long.MIN_VALUE else data.nowMillis -
            (days.toLong() * 86_400_000L + hours.coerceIn(0, 23).toLong() * 3_600_000L)
        val inWindow = data.moments.filter { it.createdAtMillis >= cutoff }
        if (inWindow.isEmpty()) return "朋友圈（时间范围内还没有动态；本次新发的动态编号从 #$next 起）"
        val owing = inWindow.filter { it.awaitingInteractions || it.comments.any { c -> c.awaitingReply } }.toSet()
        val selected = (inWindow.sortedByDescending { it.no }.take(maxMoments.coerceAtLeast(1)) + owing).distinct()
            .sortedByDescending { it.no }
        val sb = StringBuilder("朋友圈（最近 ").append(selected.size)
            .append(" 条，# 后的编号供你引用；本次新发的动态编号从 #$next 起）：\n")
        // The newest pictures / videos keep their whole prompt, the older ones a head of it —
        // the same rule as the chat history ([WechatPromptKit.mediaHistoryText]).
        val full = selected.flatMap { post -> post.images.map { post.id to it.id } }
            .takeLast(if (mediaFullCount <= 0) Int.MAX_VALUE else mediaFullCount).toSet()
        selected.forEachIndexed { index, post ->
            if (index > 0) sb.append('\n')
            sb.append("#").append(post.no).append(' ').append(data.momentPromptName(post.contactId)).append(' ')
                .append(formatFull(post.createdAtMillis)).append("：").append(post.text)
            // 定位（V2 §7.4）：发帖时带的地点名，故事与模块都读得到。
            post.location?.takeIf { it.isNotBlank() }?.let { sb.append("（定位：").append(it).append("）") }
            post.images.forEach { image ->
                sb.append(' ').append(
                    WechatPromptKit.mediaHistoryText(image.type, image.prompt, image.declare, (post.id to image.id) in full, mediaTier),
                )
            }
            if (post.awaitingInteractions) {
                sb.append('\n').append("（").append(data.momentPromptName(post.contactId))
                    .append(" 刚发的动态，还没有人评论点赞）")
            }
            if (post.likes.isNotEmpty()) {
                sb.append('\n').append("赞：").append(post.likes.joinToString("、") { data.momentPromptName(it) })
            }
            if (post.comments.isNotEmpty()) {
                sb.append('\n').append("评论：")
                post.comments.forEachIndexed { ci, comment ->
                    sb.append('\n').append(post.no).append('.').append(comment.no.takeIf { it > 0 } ?: (ci + 1)).append(' ')
                        .append(data.momentPromptName(comment.authorId)).append(' ').append(formatClock(comment.createdAtMillis))
                    if (comment.replyToId.isNotBlank()) {
                        val target = post.comments.firstOrNull { it.id == comment.replyToId }
                        if (target != null) sb.append(" 回复 ").append(data.momentPromptName(target.authorId))
                    }
                    sb.append(": ").append(comment.text)
                    if (comment.awaitingReply) {
                        sb.append("（").append(data.momentPromptName(post.contactId)).append(" 尚未回复）")
                    }
                }
            }
        }
        return sb.toString()
    }

    /**
     * What still owes an interaction, for the 生成互动 request's user turn: the user's posts
     * nobody has touched and the user's comments the post authors have not answered.
     */
    fun awaitingSummary(data: WechatData): String {
        val lines = mutableListOf<String>()
        for (post in data.moments.sortedByDescending { it.no }) {
            if (post.awaitingInteractions) {
                lines += "- 你刚发的动态 #${post.no}「${post.text}」还没有任何互动"
            }
            for ((ci, comment) in post.comments.withIndex()) {
                if (comment.awaitingReply) {
                    lines += "- 你在 #${post.no}（${data.momentPromptName(post.contactId)} 的动态）下的评论 " +
                        "${post.no}.${comment.no.takeIf { it > 0 } ?: (ci + 1)}「${comment.text}」，作者还没有回复"
                }
            }
        }
        return lines.joinToString("\n")
    }

    private fun formatFull(millis: Long): String = WechatTimeFormat.fmt(millis, "u-MM-dd HH:mm")

    private fun formatClock(millis: Long): String = WechatTimeFormat.fmt(millis, "HH:mm")
}
