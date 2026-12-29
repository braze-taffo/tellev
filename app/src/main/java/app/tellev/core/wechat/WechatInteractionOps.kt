package app.tellev.core.wechat

import java.util.Locale

/**
 * 「用户和对端在动态 / 朋友圈里互动过」的只读汇总（2026-12-26）。
 *
 * 聊天回复的上下文此前完全看不到动态与朋友圈：临时会话只有「给第 N 条点过赞」这种编号，
 * 正式私聊 / 群聊什么都没有。这里把**真实发生过的互动**（用户赞 / 评论过对方的帖子，或对方
 * 赞 / 评论过用户的帖子）整理成一小段提示词材料，供私聊 / 临时聊天 / 群聊复用；没互动过的
 * 帖子一律不出现（用户拍板：没互动的不注入）。
 *
 * 点赞不触发任何 AI 请求，但被点赞的人要在自己的生成里「知道」——本函数把这层事实写进
 * 上下文，动态批量回复 / 朋友圈生成互动 / 聊天回复都能读到。
 *
 * 数据源三份：`localFeed`（同城动态）、`moments`（联系人朋友圈 + 我的）、未转正附近人的
 * `person.moments`（转正 / 同名关联后会迁进 `moments`，这里按 id 去重兜底）。
 * 同名关联（[WechatContactMerge.linkPersonToContact]）后联系人 id ≠ 附近档案 id，查询前
 * 先把两边 id 展开成别名集合；已拉黑 / 已注销的人不进材料。
 */
internal object WechatInteractionOps {

    /** 一次注入最多列几条（私聊 / 群聊共用；群聊人多也不无限膨胀）。 */
    const val MAX_ITEMS = 10

    private const val POST_MAX_CHARS = 80
    private const val COMMENT_MAX_CHARS = 60
    private const val MAX_FACTS = 6
    private const val MAX_LISTED_COMMENTS = 2

    /**
     * 互动汇总。空串 = 没有任何互动（调用方不插段）。[header] 是段标题（私聊 / 群聊 / 临时
     * 会话可以各用一句），输出整段（含标题与「只列真实互动」的说明）。
     */
    fun interactedText(
        data: WechatData,
        peerIds: Collection<String>,
        header: String = "用户和 TA 在微信里的互动",
        maxItems: Int = MAX_ITEMS,
    ): String {
        val kept = selectItems(data, peerIds, maxItems)
        if (kept.isEmpty()) return ""
        return buildString {
            append("【").append(header).append("】\n")
            append("（只列用户和上述联系人真实发生过的点赞 / 评论；本段没列出的人和动态就是没互动过，不要编造。可以自然带到聊天里，不必逐条复述。）\n")
            kept.forEach { item ->
                append("- ").append(item.kind).append("｜").append(item.authorName).append("：")
                    .append(clip(item.text, POST_MAX_CHARS))
                if (item.place.isNotBlank()) append("（").append(item.place).append("）")
                append("｜").append(factsText(item.facts))
                val at = time(item.atMillis)
                if (at.isNotBlank()) append("（").append(at).append("）")
                append('\n')
            }
        }.trimEnd()
    }

    /**
     * 互动段实际会列出的同城动态 id：活动群整墙【同城动态】据此剔除，避免同一帖
     * 在「整墙」和「互动段」里各出现一次（用户拍板：保留整墙，重复的不要）。
     */
    fun interactedFeedPostIds(
        data: WechatData,
        peerIds: Collection<String>,
        maxItems: Int = MAX_ITEMS,
    ): Set<String> = selectItems(data, peerIds, maxItems)
        .asSequence()
        .map { it.key }
        .filter { it.startsWith("feed:") }
        .map { it.removePrefix("feed:") }
        .toSet()

    private fun selectItems(
        data: WechatData,
        peerIds: Collection<String>,
        maxItems: Int = MAX_ITEMS,
    ): List<Item> {
        val peers = expandPeerIds(data, peerIds)
        if (peers.isEmpty()) return emptyList()
        val items = mutableListOf<Item>()
        collectFeed(data, peers, items)
        collectMoments(data, data.moments, peers, items)
        collectPersonMoments(data, peers, items)
        return items
            .sortedByDescending { it.atMillis }
            .distinctBy { it.key }
            .take(maxItems.coerceAtLeast(1))
    }

    /**
     * 群成员 / 私聊对端 id 展开：转正 & 同名关联后联系人 id 与附近档案 id 是两个空间，
     * 动态帖子的 authorId、朋友圈的 contactId、评论 authorId 可能各挂一边。
     */
    private fun expandPeerIds(data: WechatData, ids: Collection<String>): Set<String> {
        val raw = ids.filter { it.isNotBlank() && it != WX_ME && it != WX_MOMENT_ME }.toSet()
        if (raw.isEmpty()) return emptySet()
        val out = raw.toMutableSet()
        data.nearbyPeople.forEach { person ->
            val contactId = person.promotedContactId?.takeIf { it.isNotBlank() } ?: return@forEach
            if (person.id in raw || contactId in raw) {
                out += person.id
                out += contactId
            }
        }
        return out.filter { id ->
            val contact = data.contact(id)
            val person = data.nearbyPeople.firstOrNull { it.id == id }
            val exists = contact != null || person != null
            val linkedBlocked = person?.promotedContactId
                ?.takeIf { it.isNotBlank() }
                ?.let { data.contact(it)?.blocked == true } == true
            exists && contact?.blocked != true && !linkedBlocked
        }.toSet()
    }

    /** 一个作者的 id 别名（自己 + 转正关联的对端 id），识别作者回复/点赞时用。 */
    private fun aliasIds(data: WechatData, id: String): Set<String> {
        if (id.isBlank()) return emptySet()
        val out = mutableSetOf(id)
        data.nearbyPeople.firstOrNull { it.id == id }
            ?.promotedContactId
            ?.takeIf { it.isNotBlank() }
            ?.let { out += it }
        data.nearbyPeople.filter { it.promotedContactId == id }.forEach { out += it.id }
        return out
    }

    private fun collectFeed(data: WechatData, peers: Set<String>, out: MutableList<Item>) {
        data.localFeed?.posts.orEmpty().forEach { post ->
            val isMine = post.authorId == WX_ME || post.authorKind == WechatLocalFeedOps.KIND_ME
            val authorName = feedAuthorName(data, post, isMine) ?: return@forEach
            val authorIsPeer = !isMine && aliasIds(data, post.authorId).any { it in peers }
            val userComments = post.comments.filter { it.authorId == WX_ME }
            val peerComments = post.comments.filter { it.authorId in peers }
            val userLiked = WX_ME in post.likes
            val peerLikes = post.likes.filter { it in peers }
            val facts = when {
                authorIsPeer && (userLiked || userComments.isNotEmpty()) -> buildList {
                    if (userLiked) add("用户赞过这条")
                    userComments.takeLast(MAX_LISTED_COMMENTS)
                        .forEach { add("用户评论「${clip(it.text, COMMENT_MAX_CHARS)}」") }
                    val firstUserCommentAt = userComments.minOfOrNull { it.createdAtMillis } ?: Long.MAX_VALUE
                    val authorIds = aliasIds(data, post.authorId)
                    post.comments
                        .filter {
                            it.authorId in authorIds && it.fromAi &&
                                it.createdAtMillis >= firstUserCommentAt
                        }
                        .takeLast(MAX_LISTED_COMMENTS)
                        .forEach { add("${authorName}回复「${clip(it.text, COMMENT_MAX_CHARS)}」") }
                }
                isMine && (peerLikes.isNotEmpty() || peerComments.isNotEmpty()) -> buildList {
                    if (peerLikes.isNotEmpty()) {
                        add(peerLikes.takeLast(5).joinToString("、") { nameOf(data, it) } + "赞过这条")
                    }
                    peerComments.takeLast(MAX_LISTED_COMMENTS)
                        .forEach { add("${nameOf(data, it.authorId)}评论「${clip(it.text, COMMENT_MAX_CHARS)}」") }
                }
                else -> emptyList()
            }
            if (facts.isEmpty()) return@forEach
            out += Item(
                key = "feed:" + post.id,
                kind = "同城动态",
                authorName = authorName,
                text = post.text,
                place = placeName(data, post.placeName),
                facts = facts.take(MAX_FACTS),
                atMillis = (post.comments.maxOfOrNull { it.createdAtMillis } ?: 0L)
                    .coerceAtLeast(post.createdAtMillis),
            )
        }
    }

    private fun collectMoments(
        data: WechatData,
        posts: List<WxMomentPost>,
        peers: Set<String>,
        out: MutableList<Item>,
    ) {
        posts.forEach { post ->
            val isMine = post.contactId.isBlank() || post.contactId == WX_ME || post.contactId == WX_MOMENT_ME
            val authorIsPeer = !isMine && aliasIds(data, post.contactId).any { it in peers }
            val authorName = if (isMine) data.momentPromptName(WX_ME) else nameOf(data, post.contactId)
            val userComments = post.comments.filter { it.authorId == WX_ME || it.authorId == WX_MOMENT_ME }
            val peerComments = post.comments.filter { it.authorId in peers }
            val userLiked = WX_ME in post.likes || WX_MOMENT_ME in post.likes
            val peerLikes = post.likes.filter { it in peers }
            val facts = when {
                authorIsPeer && (userLiked || userComments.isNotEmpty()) -> buildList {
                    if (userLiked) add("用户赞过这条")
                    userComments.takeLast(MAX_LISTED_COMMENTS)
                        .forEach { add("用户评论「${clip(it.text, COMMENT_MAX_CHARS)}」") }
                    val userCommentIds = userComments.mapTo(HashSet()) { it.id }
                    val firstUserCommentAt = userComments.minOfOrNull { it.createdAtMillis } ?: Long.MAX_VALUE
                    val authorIds = aliasIds(data, post.contactId)
                    post.comments
                        .filter {
                            it.authorId in authorIds && it.fromAi && (
                                // 有 replyTo 时按引用精确认「回的是不是用户那条评论」；
                                // 老数据没有里引用才回落到时间口径。
                                (it.replyToId.isNotBlank() && it.replyToId in userCommentIds) ||
                                    (it.replyToId.isBlank() && it.createdAtMillis >= firstUserCommentAt)
                                )
                        }
                        .takeLast(MAX_LISTED_COMMENTS)
                        .forEach { add("$authorName 回复「${clip(it.text, COMMENT_MAX_CHARS)}」") }
                }
                isMine && (peerLikes.isNotEmpty() || peerComments.isNotEmpty()) -> buildList {
                    if (peerLikes.isNotEmpty()) {
                        add(peerLikes.takeLast(5).joinToString("、") { nameOf(data, it) } + "赞过这条")
                    }
                    peerComments.takeLast(MAX_LISTED_COMMENTS)
                        .forEach { add("${nameOf(data, it.authorId)}评论「${clip(it.text, COMMENT_MAX_CHARS)}」") }
                }
                else -> emptyList()
            }
            if (facts.isEmpty()) return@forEach
            out += Item(
                key = "moment:" + post.id,
                kind = "朋友圈",
                authorName = authorName,
                text = post.text,
                place = post.location.orEmpty(),
                facts = facts.take(MAX_FACTS),
                atMillis = (post.comments.maxOfOrNull { it.createdAtMillis } ?: 0L)
                    .coerceAtLeast(post.createdAtMillis),
            )
        }
    }

    /** 未转正附近人的朋友圈还在 `person.moments` 里（转正 / 同名关联后才迁进主流）。 */
    private fun collectPersonMoments(data: WechatData, peers: Set<String>, out: MutableList<Item>) {
        data.nearbyPeople.filter { it.id in peers }.forEach { person ->
            person.moments.forEach { post ->
                val userComments = post.comments.filter { it.authorId == WX_ME || it.authorId == WX_MOMENT_ME }
                val userLiked = WX_ME in post.likes || WX_MOMENT_ME in post.likes
                if (!userLiked && userComments.isEmpty()) return@forEach
                val facts = buildList {
                    if (userLiked) add("用户赞过这条")
                    userComments.takeLast(MAX_LISTED_COMMENTS)
                        .forEach { add("用户评论「${clip(it.text, COMMENT_MAX_CHARS)}」") }
                    val userCommentIds = userComments.mapTo(HashSet()) { it.id }
                    val firstUserCommentAt = userComments.minOfOrNull { it.createdAtMillis } ?: Long.MAX_VALUE
                    val authorIds = aliasIds(data, person.id)
                    post.comments
                        .filter {
                            it.authorId in authorIds && it.fromAi && (
                                (it.replyToId.isNotBlank() && it.replyToId in userCommentIds) ||
                                    (it.replyToId.isBlank() && it.createdAtMillis >= firstUserCommentAt)
                                )
                        }
                        .takeLast(MAX_LISTED_COMMENTS)
                        .forEach { add("${person.name}回复「${clip(it.text, COMMENT_MAX_CHARS)}」") }
                }
                out += Item(
                    key = "moment:" + post.id,
                    kind = "朋友圈",
                    authorName = person.name,
                    text = post.text,
                    place = post.location.orEmpty(),
                    facts = facts.take(MAX_FACTS),
                    atMillis = (post.comments.maxOfOrNull { it.createdAtMillis } ?: 0L)
                        .coerceAtLeast(post.createdAtMillis),
                )
            }
        }
    }

    /** 动态作者名：提示词口径（联系人用昵称，不用用户私有备注）。 */
    private fun feedAuthorName(data: WechatData, post: WxFeedPost, isMine: Boolean): String? = when {
        isMine -> data.userInfo.nickname.ifBlank { "User" }
        else -> data.contact(post.authorId)?.let(::contactPromptName)
            ?: data.nearbyPeople.firstOrNull { it.id == post.authorId }?.name
            ?: data.nearbyPeople.firstOrNull { it.promotedContactId == post.authorId }?.name
    }

    private fun nameOf(data: WechatData, id: String): String = when {
        id == WX_ME || id == WX_MOMENT_ME || id.isBlank() -> data.momentPromptName(WX_ME)
        else -> data.contact(id)?.let(::contactPromptName)
            ?: data.nearbyPeople.firstOrNull { it.id == id }?.name
            ?: data.nearbyPeople.firstOrNull { it.promotedContactId == id }?.name
            ?: data.momentPromptName(id)
    }

    private fun placeName(data: WechatData, raw: String): String =
        raw.takeIf { it.isNotBlank() }
            ?.let { name -> data.map?.places?.firstOrNull { it.name == name }?.displayName ?: name }
            ?: ""

    private fun factsText(facts: List<String>): String =
        if (facts.size <= MAX_FACTS) facts.joinToString("；")
        else facts.take(MAX_FACTS).joinToString("；") + "；等 ${facts.size} 项互动"

    private fun time(millis: Long): String =
        WechatTimeFormat.fullDateTime(millis, Locale.CHINA)

    /** 按 code point 截断，避免把 emoji 的代理对切成半个字符；换行折成空格保持一行。 */
    private fun clip(text: String, max: Int): String {
        val oneLine = text.trim().replace('\r', ' ').replace('\n', ' ')
        if (oneLine.codePointCount(0, oneLine.length) <= max) return oneLine
        return oneLine.substring(0, oneLine.offsetByCodePoints(0, max)) + "…"
    }

    private data class Item(
        val key: String,
        val kind: String,
        val authorName: String,
        val text: String,
        val place: String,
        val facts: List<String>,
        val atMillis: Long,
    )
}