package app.tellev.core.wechat

import app.tellev.core.media.DEFAULT_MEDIA_TAG_REGEX
import app.tellev.core.media.DEFAULT_MEDIA_VIDEO_TAG_REGEX
import app.tellev.core.media.MediaTagScanner
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.MessageRole
import java.util.UUID

/**
 * The phone's pure reply assembly, free of storage and providers (so the rules are unit-tested
 * directly): parsed lines → stored messages, the window a story block belongs to, and how the
 * story's floors merge into the phone. [WechatComms] persists what these compute.
 */
object WechatReplyAssembler {

    /**
     * Parsed lines as stored messages of [chat]. Stamped times resolve against [clock] and never
     * precede the window's last message; an unstamped line takes the clock. In a window that has
     * no message yet they start from [earliest] instead (a story block is dated before the story's
     * end, so an empty window must not push its messages forward to the clock). [shiftMs] moves
     * the stamped lines of a block as a whole ([WechatReplyParser.midnightShiftMs]).
     */
    fun messagesFromLines(
        chat: WxChat,
        data: WechatData,
        lines: List<WechatReplyParser.ParsedLine>,
        clock: Long,
        earliest: Long = clock,
        clampToWindow: Boolean = true,
        shiftMs: Long = 0L,
        /** The content tier of the window's slot; a kind it does not ask for degrades to text. */
        mediaTier: String? = null,
    ): List<WxMessage> {
        val members = WechatPromptKit.chatMembers(chat).mapNotNull { data.contact(it) }
        val myName = data.userInfo.nickname.ifBlank { "User" }
        val now = clock
        val newMessages = mutableListOf<WxMessage>()
        // Stamped `[date time]` values resolve against the phone clock and never precede the
        // message before them. Phone replies start from the last message already in the window;
        // story blocks dated by their own floor (clampToWindow = false) only stay monotonic
        // within the block — the floor's time is the truth, even when the window ran later.
        var prevTime = if (clampToWindow) {
            chat.messages.lastOrNull()?.createdAtMillis?.takeIf { it > 0L } ?: earliest
        } else {
            0L
        }
        // resolve() clamps against the unshifted previous stamp; the shift moves the whole
        // block afterwards, so one shifted line never double-shifts the next one.
        var prevResolved = prevTime
        // A line without a sender (the older prompt-only media lines) continues the previous speaker.
        var lastSenderName: String? = null

        // A name on a line → who sent it: the user, a contact of this window, or — in a single
        // chat — the peer. An unknown name in a group stays a raw label.
        fun senderOf(name: String?): Pair<String, String> {
            if (name != null && name == myName) return WX_ME to myName
            val member = members.firstOrNull { name != null && (it.displayName() == name || it.nickname == name) }
            if (member != null) return member.id to member.displayName()
            if (chat.type != WX_CHAT_GROUP) return chat.contactId to ""
            return "" to name.orEmpty()
        }

        for (line in lines) {
            val (senderId, senderName) = senderOf(line.sender ?: lastSenderName)
            lastSenderName = line.sender ?: lastSenderName
            // Only stamped lines move with the block; an unstamped one takes the clock as before.
            val resolved = WechatReplyParser.resolveMessageTime(line.time, now, prevResolved)
            var createdAt = resolved + if (line.time != null) shiftMs else 0L
            prevResolved = resolved
            if (createdAt < prevTime) createdAt = prevTime
            prevTime = createdAt
            fun message(type: String, text: String) = WxMessage(
                id = newId(), senderId = senderId, senderName = senderName,
                type = type, text = text, createdAtMillis = createdAt, fromAi = true,
            )
            when (line.type) {
                // Text lines may embed media tags (app media format parity).
                WX_MSG_TEXT -> {
                    val segments = splitMediaSegments(line.text)
                    // The thought rides the line's last text segment (a line that only shows
                    // something has no words to hide a thought behind — it is dropped).
                    val lastText = segments.indexOfLast { it is MediaSegment.Text }
                    segments.forEachIndexed { i, segment ->
                        when (segment) {
                            is MediaSegment.Text -> newMessages += message(WX_MSG_TEXT, segment.value)
                                .let { if (i == lastText && line.inner.isNotBlank()) it.copy(inner = line.inner) else it }
                            is MediaSegment.Tag -> {
                                val kind = if (segment.isVideo) WX_MSG_VIDEO else WX_MSG_IMAGE
                                // A kind the window's content tier does not ask for degrades to a text
                                // message saying what it showed: the model wrote past its rules, and a
                                // media bubble here would only run into generation (or the wrong kind).
                                if (tierShows(mediaTier, kind)) {
                                    newMessages += message(kind, segment.originalTag)
                                        .copy(mediaStatus = WX_MEDIA_PENDING, declare = segment.declare)
                                } else if (segment.declare.isNotBlank()) {
                                    newMessages += message(WX_MSG_TEXT, segment.declare.trim())
                                }
                            }
                        }
                    }
                }
                WX_MSG_IMAGE, WX_MSG_VIDEO ->
                    if (tierShows(mediaTier, line.type)) {
                        newMessages += message(line.type, line.text)
                            .copy(mediaStatus = WX_MEDIA_PENDING, declare = line.declare)
                    } else if (line.declare.isNotBlank()) {
                        newMessages += message(WX_MSG_TEXT, line.declare.trim())
                    }
                // There is no speech synthesis: the bubble shows a length derived from the words.
                WX_MSG_VOICE -> newMessages += message(WX_MSG_VOICE, line.text)
                    .copy(durationSec = (line.text.length / 4).coerceIn(1, 60))
                WX_MSG_REDPACKET -> newMessages += message(WX_MSG_REDPACKET, "")
                    .copy(amount = line.amount, note = line.note)
                WX_MSG_TRANSFER -> newMessages += message(WX_MSG_TRANSFER, "")
                    .copy(amount = line.amount, note = line.note, targetName = line.targetName)
                WX_MSG_LOCATION -> newMessages += message(WX_MSG_LOCATION, "")
                    .copy(targetName = line.targetName, note = line.note)
                WX_MSG_QUOTE -> {
                    val (quoteId, quoteName) = if (line.quoteSender == null) "" to "" else senderOf(line.quoteSender)
                    newMessages += message(WX_MSG_QUOTE, line.text).copy(
                        quoteSenderId = quoteId,
                        quoteSenderName = quoteName.ifBlank { line.quoteSender.orEmpty() },
                        quoteText = line.quoteText,
                    )
                }
            }
        }
        return newMessages
    }

    // ----------------------------------------------------------------------
    // Story ⇄ phone
    // ----------------------------------------------------------------------

    /** What reading the story's floors changed; see [mergeStory]. */
    data class StoryMerge(
        /** The phone as it is after the merge. */
        val data: WechatData,
        /** False when reading the floors changed nothing at all (no write is needed then). */
        val changed: Boolean,
        /** Messages added, per window id. */
        val addedPerChat: Map<String, Int> = emptyMap(),
        /** Blocks whose `chatName` matched no contact or group, or held no usable line. */
        val unrouted: Int = 0,
        /** (window id, message id) of the pictures / videos added, for media generation. */
        val media: List<Pair<String, String>> = emptyList(),
        /** (postId, imageId) of the moments pictures added, for media generation. */
        val momentMedia: List<Pair<String, String>> = emptyList(),
        /** Moments lines whose author or referenced post matched nothing on the phone. */
        val unroutedMoments: Int = 0,
        /** What each skipped moments line was, for the notice ([WechatMomentsOps.SkippedLine]). */
        val skippedMoments: List<WechatMomentsOps.SkippedLine> = emptyList(),
    )

    /**
     * [syncWithStory] without the storage: what reading the story's floors [messages] changes
     * in the phone [data]. Pure, so the rules are unit-tested directly.
     *
     * Every floor is read once — tracked by its id and the hash of its text — so a floor that is
     * regenerated or edited loses the messages it had produced and is read again, and a floor
     * that disappears takes its messages along. A re-read floor that writes the same picture
     * gets the picture it had back ([reusePicture], [reusePostPictures]): an edit that only moved
     * the time tag costs no ComfyUI run and does not change what the window shows. An AI floor
     * that holds no time at all (no valid tag, no complete time in its blocks — see
     * [scanStoryTime]) is not
     * story the phone can date: its blocks are skipped and it is left unread, so a later edit
     * that adds the tag brings its content in. The clock follows [scanStoryTime]: while the
     * story's time stays put the phone keeps whatever time it reached on its own; the moment it
     * moves — forward or back — the clock moves with it. The first sync ever also realigns once
     * unconditionally, retiring the real-clock seed older builds wrote into `nowMillis`.
     */
    fun mergeStory(data: WechatData, messages: List<ChatMessage>, mediaTier: String? = null): StoryMerge {
        val scan = scanStoryTime(messages)
        val storyTime = scan.latestTag ?: 0L
        val byId = messages.associateBy { it.id }
        // 1. Floors read earlier whose TIME changed, or that are gone, lose what they had
        // produced. Content-only edits leave both the phone's data and the record alone
        // (方案 a：只有时间变才动); the user's WeChat-side edits on that floor survive them.
        val valid = data.storyImports.filter { imp ->
            if (!byId.containsKey(imp.storyMessageId)) return@filter false
            val current = scan.floorTimes[imp.storyMessageId]
            when {
                // 楼层还在但已无时间（标签被删）：时间变了 → 撤回；重读循环里无时间
                // 楼层整层跳过，所以只撤不重导。
                current == null -> imp.storyMessageId !in scan.untagged
                // 扫描窗口内可比对：只有时间相同才算未变（内容改了不算）。
                else -> current == imp.floorTime
            }
        }
        val stale = data.storyImports.filterNot { it in valid }
        var chats = data.chats
        var moments = data.moments
        if (stale.isNotEmpty()) {
            val gone = stale.flatMap { it.messageIds }.toSet()
            chats = chats.map { window -> window.copy(messages = window.messages.filterNot { it.id in gone }) }
            // Their moments contribution goes too: posts whole (comments with them), comments
            // and likes per the record, and replies to withdrawn comments as well.
            val gonePosts = stale.flatMap { it.momentPostIds }.toSet()
            val goneComments = stale.flatMap { it.momentCommentIds }.map { it.substringAfterLast(':') }.toSet()
            val goneLikes = stale.flatMap { it.momentLikes }.toSet()
            if (gonePosts.isNotEmpty() || goneComments.isNotEmpty() || goneLikes.isNotEmpty()) {
                moments = moments.mapNotNull { post ->
                    if (post.id in gonePosts) return@mapNotNull null
                    var updated = post.copy(
                        likes = post.likes.filterNot { (post.id + ":" + it) in goneLikes },
                        comments = post.comments.filterNot { it.id in goneComments },
                    )
                    var changed = true
                    while (changed) {
                        changed = false
                        val ids = updated.comments.map { it.id }.toSet()
                        val dropped = updated.comments.filter { it.replyToId.isNotBlank() && it.replyToId !in ids }
                        if (dropped.isNotEmpty()) {
                            updated = updated.copy(comments = updated.comments - dropped.toSet())
                            changed = true
                        }
                    }
                    updated
                }
            }
        }
        // What the stale floors had stored, floor by floor: a re-read floor's pictures are
        // looked up in what its previous read left (see reusePicture / reusePostPictures).
        val removedMessages = data.chats.flatMap { it.messages }.associateBy { it.id }
        val removedPosts = data.moments.associateBy { it.id }
        val earlierPictures = stale.associate { imp ->
            imp.storyMessageId to imp.messageIds.mapNotNull { removedMessages[it] }.toMutableList()
        }
        val earlierPosts = stale.associate { imp ->
            imp.storyMessageId to imp.momentPostIds.mapNotNull { removedPosts[it] }.toMutableList()
        }
        // 2. Floors not read yet (new, or changed in step 1) have their blocks added.
        val base = data.copy(chats = chats, moments = moments)
        val imports = valid.toMutableList()
        val addedPerChat = mutableMapOf<String, Int>()
        val media = mutableListOf<Pair<String, String>>()
        val momentMedia = mutableListOf<Pair<String, String>>()
        var unrouted = 0
        var unroutedMoments = 0
        val skippedMoments = mutableListOf<WechatMomentsOps.SkippedLine>()
        var addedMomentPosts = 0
        // The feed as the floors so far have built it: each floor's interactions reach the
        // posts the floors before it created, never the ones it writes itself.
        var feedMoments = moments
        for (floor in messages) {
            if (floor.role != MessageRole.Character || imports.any { it.storyMessageId == floor.id }) continue
            // A floor without any time is skipped whole: no blocks, no import record — until
            // the user edits a tag in, this read never happened.
            val floorTime = scan.floorTimes[floor.id] ?: continue
            val created = mutableListOf<String>()
            var momentApply: WechatMomentsOps.MomentApply? = null
            for (block in WechatReplyParser.extractReplyBlocks(floor.content)) {
                val routed = routeBlock(data, chats, block)
                if (routed == null) {
                    unrouted++
                    continue
                }
                val (window, isNew) = routed
                // Times resolve against this floor's own tag, not the window's last message.
                val lines = WechatReplyParser.parseBlock(block)
                var fresh = messagesFromLines(
                    window, data, lines, floorTime, clampToWindow = false,
                    // A block dated with the evening it started in but written after midnight
                    // must not land before the message it answers.
                    shiftMs = WechatReplyParser.midnightShiftMs(
                        lines, window.messages.lastOrNull()?.createdAtMillis ?: 0L, floorTime,
                    ),
                    mediaTier = mediaTier,
                )
                if (fresh.isEmpty()) {
                    unrouted++
                    continue
                }
                earlierPictures[floor.id]?.let { spare -> fresh = fresh.map { reusePicture(it, spare) } }
                if (isNew) chats = chats + window
                chats = chats.map {
                    if (it.id != window.id) it else it.copy(messages = it.messages + fresh, unread = it.unread + fresh.size)
                }
                created += fresh.map { it.id }
                addedPerChat[window.id] = (addedPerChat[window.id] ?: 0) + fresh.size
                // A picture taken back from the earlier read is finished already: only the
                // rest is generated.
                media += fresh.filter {
                    (it.type == WX_MSG_IMAGE || it.type == WX_MSG_VIDEO) && it.mediaStatus == WX_MEDIA_PENDING
                }.map { window.id to it.id }
            }
            // The same floor's moments: posts by contacts, likes and comments on the feed as
            // it stands. A floor never interacts with what it itself wrote.
            val momentBlocks = WechatReplyParser.extractMomentsBlocks(floor.content)
            if (momentBlocks.isNotEmpty()) {
                var apply = WechatMomentsOps.applyMomentsBlocks(
                    base.copy(chats = chats, moments = feedMoments),
                    momentBlocks,
                    clock = floorTime,
                    fromAi = true,
                    storyMessageId = floor.id,
                    mediaTier = mediaTier,
                )
                apply = reusePostPictures(apply, earlierPosts[floor.id])
                momentApply = apply
                feedMoments = apply.data.moments
                addedMomentPosts += apply.addedPosts
                unroutedMoments += apply.unrouted
                skippedMoments += apply.skipped
                momentMedia += apply.media
            }
            imports += WxStoryImport(
                storyMessageId = floor.id,
                floorTime = floorTime,
                messageIds = created,
                momentPostIds = momentApply?.createdPosts?.map { it.id } ?: emptyList(),
                momentCommentIds = momentApply?.createdComments?.map { "${it.first}:${it.second.id}" } ?: emptyList(),
                momentLikes = momentApply?.createdLikes?.map { "${it.first}:${it.second}" } ?: emptyList(),
            )
        }
        // The clock rules: migrate once, then follow the story's time whenever it moves —
        // including backwards and including to "none" — and keep the phone's own time otherwise.
        var nowMillis = data.nowMillis
        var clockMigrated = data.clockMigrated
        if (!clockMigrated) {
            nowMillis = storyTime
            clockMigrated = true
        } else if (storyTime != data.storyTimeMillis) {
            nowMillis = storyTime
        }
        // Whatever the floors built up to stands; the intermediate states fed the next floor only.
        val finalMoments = feedMoments
        val momentsUnread = data.momentsUnread + addedMomentPosts
        val changed = stale.isNotEmpty() || addedPerChat.isNotEmpty() || imports.size != data.storyImports.size ||
            nowMillis != data.nowMillis || clockMigrated != data.clockMigrated || storyTime != data.storyTimeMillis ||
            finalMoments != data.moments || momentsUnread != data.momentsUnread
        val merged = data.copy(
            chats = chats,
            moments = finalMoments,
            momentsUnread = momentsUnread,
            storyImports = imports,
            nowMillis = nowMillis,
            storyTimeMillis = storyTime,
            clockMigrated = clockMigrated,
        )
        return StoryMerge(
            merged, changed, addedPerChat, unrouted, media, momentMedia, unroutedMoments, skippedMoments,
        )
    }

    /**
     * A line of a re-read floor as stored, with the picture this floor's previous read made
     * for the same line (type, prompt and sender) when that one had finished. The earlier
     * pictures are taken in order, so two equal lines keep two pictures. A line whose earlier
     * picture had not finished — or that has none — stays pending and is generated again.
     */
    private fun reusePicture(message: WxMessage, earlier: MutableList<WxMessage>): WxMessage {
        if (message.type != WX_MSG_IMAGE && message.type != WX_MSG_VIDEO) return message
        val index = earlier.indexOfFirst {
            it.type == message.type && it.text == message.text && it.senderId == message.senderId &&
                it.mediaStatus == WX_MEDIA_DONE && it.mediaPath.isNotBlank()
        }
        if (index < 0) return message
        val picture = earlier.removeAt(index)
        return message.copy(
            mediaStatus = WX_MEDIA_DONE,
            mediaPath = picture.mediaPath,
            mediaFormat = picture.mediaFormat,
            posterPath = picture.posterPath,
        )
    }

    /**
     * The batch as applied, with the pictures of this floor's previous read in place of the
     * ones it just created: a new post takes the pictures of the same author's post of that
     * read when both ask for the same prompts in the same order, slot by slot (a slot whose
     * earlier picture had not finished is still generated). A post with no counterpart is left
     * as written. [earlier] is consumed; null when the floor had no previous read.
     */
    private fun reusePostPictures(
        apply: WechatMomentsOps.MomentApply,
        earlier: MutableList<WxMomentPost>?,
    ): WechatMomentsOps.MomentApply {
        if (earlier == null || apply.createdPosts.isEmpty() || apply.media.isEmpty()) return apply
        var moments = apply.data.moments
        val pending = apply.media.toMutableList()
        for (created in apply.createdPosts) {
            val index = earlier.indexOfFirst { it.contactId == created.contactId }
            if (index < 0) continue
            val old = earlier.removeAt(index)
            if (created.images.size != old.images.size) continue
            // Kind and prompt decide the slot; a reworded summary alone keeps the picture.
            if (created.images.indices.any {
                    created.images[it].type != old.images[it].type || created.images[it].prompt != old.images[it].prompt
                }
            ) continue
            // The feed's own copy of the post is edited in place: it also carries the likes
            // and comments this same batch gave it.
            moments = moments.map { stored ->
                if (stored.id != created.id) stored else stored.copy(
                    images = stored.images.mapIndexed { i, image ->
                        val picture = old.images[i]
                        if (picture.status == WX_MEDIA_DONE && picture.path.isNotBlank()) {
                            pending.removeAll { (postId, imageId) -> postId == created.id && imageId == image.id }
                            image.copy(status = WX_MEDIA_DONE, path = picture.path, error = "", format = picture.format, posterPath = picture.posterPath)
                        } else {
                            image
                        }
                    },
                )
            }
        }
        return apply.copy(data = apply.data.copy(moments = moments), media = pending)
    }

    /**
     * The window a block belongs to, by its `chatName`: a contact's display name or nickname
     * (私聊 — a contact without a window yet gets one), or a group's name (群聊). When the block
     * does not say which kind, a contact is tried first. A name that matches nothing is not a
     * window: the block is skipped rather than misfiled — with one exception, a block the story
     * named after the user themself ([userNamedWindow]). Second value: the window is new.
     */
    fun routeBlock(
        data: WechatData,
        chats: List<WxChat>,
        block: WechatReplyParser.ReplyBlock,
    ): Pair<WxChat, Boolean>? {
        val name = block.chatName?.trim().orEmpty()
        if (name.isEmpty()) return null
        fun group() = chats.firstOrNull { it.type == WX_CHAT_GROUP && it.groupName == name }?.let { it to false }
        fun single(contact: WxContact): Pair<WxChat, Boolean> {
            val existing = chats.firstOrNull { it.type == WX_CHAT_SINGLE && it.contactId == contact.id }
            return (existing ?: WxChat(id = contact.id, type = WX_CHAT_SINGLE, contactId = contact.id)) to (existing == null)
        }
        fun byName(): Pair<WxChat, Boolean>? =
            data.contacts.firstOrNull { it.displayName() == name || it.nickname == name }?.let(::single)
        val routed = when (block.chatType) {
            WX_CHAT_GROUP -> group()
            WX_CHAT_SINGLE -> byName()
            else -> byName() ?: group()
        }
        if (routed != null) return routed
        // The story named a private window after the user instead of the contact (it plays the
        // contact, to whom the user is the other party). The words are still the contact's:
        // they go to the one contact who speaks in the block, instead of being dropped whole.
        if (block.chatType == WX_CHAT_GROUP || name != data.userInfo.nickname.trim() || name.isEmpty()) return null
        val speakers = WechatReplyParser.parseBlock(block)
            .mapNotNull { line -> line.sender?.let { s -> data.contacts.firstOrNull { !it.blocked && (it.displayName() == s || it.nickname == s) } } }
            .distinctBy { it.id }
        return speakers.singleOrNull()?.let(::single)
    }

    /** How the story's floors date themselves; see [scanStoryTime]. */
    data class StoryTimeScan(
        /** The story's time: that of the newest AI floor that has one; null = none. */
        val latestTag: Long?,
        /** Whether the newest AI floor itself carries a time tag (true when there is no AI floor). */
        val latestFloorHasTag: Boolean,
        /** Time of each dated AI floor, by floor id (the newest 200 floors only). */
        val floorTimes: Map<String, Long>,
        /** Ids of the AI floors that hold no time at all — the phone skips them whole. */
        val untagged: Set<String>,
        /** Ids of the AI floors dated by their blocks, they being without a valid time tag. */
        val inferred: Set<String>,
        /** Whether the newest AI floor is one of [inferred] (false when there is no AI floor). */
        val latestFloorInferred: Boolean,
    )

    /**
     * Where the story's timeline stands. A floor's time is the newest of what it says itself:
     * its `<CurrentDateTime>` tags (the newest valid one) and the complete times its
     * `<wechat>` / `<moments>` blocks carry ([WechatReplyParser.latestBlockTime]) — the tag
     * names the time when the floor is over, but a floor whose tag is missing, or older than
     * its own last message, is still dated by what its messages say. A floor with neither is
     * not story the phone can date.
     *
     * Scanning backwards from the newest AI floor, the first floor with a time sets the
     * story's time (a floor without one does not stop the scan — the floor before it still
     * dates the phone). Only AI floors count; a tag in a user message is the user's quoting,
     * not the story's clock. Only the newest 200 floors are read: only floors at the end ever
     * get imported, and a long session must not rescan everything.
     */
    fun scanStoryTime(messages: List<ChatMessage>): StoryTimeScan {
        val aiFloors = messages.filter { it.role == MessageRole.Character }.takeLast(200)
        val floorTimes = mutableMapOf<String, Long>()
        val tagged = mutableSetOf<String>()
        val inferred = mutableSetOf<String>()
        val untagged = mutableSetOf<String>()
        for (floor in aiFloors) {
            val tag = WechatReplyParser.extractCurrentTime(floor.content)
            val fromBlocks = WechatReplyParser.latestBlockTime(floor.content)
            val time = when {
                tag == null -> fromBlocks
                fromBlocks == null -> tag
                else -> maxOf(tag, fromBlocks)
            }
            when {
                time == null -> untagged += floor.id
                tag == null -> {
                    floorTimes[floor.id] = time
                    inferred += floor.id
                }
                else -> {
                    floorTimes[floor.id] = time
                    tagged += floor.id
                }
            }
        }
        val latestTag = aiFloors.lastOrNull { it.id in floorTimes }?.let { floorTimes[it.id] }
        val latestFloorHasTag = aiFloors.isEmpty() || aiFloors.last().id in tagged
        val latestFloorInferred = aiFloors.isNotEmpty() && aiFloors.last().id in inferred
        return StoryTimeScan(latestTag, latestFloorHasTag, floorTimes, untagged, inferred, latestFloorInferred)
    }

    // ----------------------------------------------------------------------
    // The user's own edits to a window
    // ----------------------------------------------------------------------

    /** A message the user sends, as [WechatViewModel.sendMessage] stores it. */
    fun userMessage(
        data: WechatData,
        id: String,
        text: String,
        createdAtMillis: Long,
        quote: WxMessage? = null,
        quoteText: String = quote?.text.orEmpty(),
    ): WxMessage {
        // The quoted line names its sender the way the window shows them.
        val quotedName = quote?.let { q ->
            when {
                q.senderId == WX_ME -> data.userInfo.nickname
                q.senderId.isBlank() -> q.senderName
                else -> data.contact(q.senderId)?.displayName() ?: q.senderName
            }
        }.orEmpty()
        return WxMessage(
            id = id,
            senderId = WX_ME,
            // Answering an earlier message makes it a quote, like the AI's own replies.
            type = if (quote != null) WX_MSG_QUOTE else WX_MSG_TEXT,
            text = text,
            createdAtMillis = createdAtMillis,
            quoteSenderId = quote?.senderId.orEmpty(),
            quoteSenderName = quotedName,
            quoteText = quoteText.trim(),
        )
    }

    /**
     * The phone with the message [messageId] of the window [chatId] saying [text] instead.
     * [inner] rewrites the withheld thought too; null leaves it alone, blank clears it.
     */
    fun editedMessage(
        data: WechatData,
        chatId: String,
        messageId: String,
        text: String,
        inner: String? = null,
    ): WechatData = data.copy(
        chats = data.chats.map { chat ->
            if (chat.id != chatId) chat else chat.copy(messages = chat.messages.map {
                if (it.id != messageId) it else it.copy(text = text, inner = inner ?: it.inner)
            })
        },
    )

    /**
     * The phone without the message [messageId] of the window [chatId]. A story floor that had
     * produced it no longer lists it, so the floor counts as read and does not bring it back.
     */
    fun deletedMessage(data: WechatData, chatId: String, messageId: String): WechatData = data.copy(
        chats = data.chats.map { chat ->
            if (chat.id != chatId) chat else chat.copy(messages = chat.messages.filterNot { it.id == messageId })
        },
        storyImports = data.storyImports.map { it.copy(messageIds = it.messageIds - messageId) },
    )

    private fun newId(): String = "wx-${System.currentTimeMillis()}-${UUID.randomUUID().toString().substring(0, 6)}"

    /** Text/media segmentation of one reply line. */
    private sealed class MediaSegment {
        data class Text(val value: String) : MediaSegment()
        /** [declare] is the Chinese summary written right in front of the tag, when there is one. */
        data class Tag(val originalTag: String, val isVideo: Boolean, val declare: String) : MediaSegment()
    }

    private fun splitMediaSegments(text: String): List<MediaSegment> {
        val tags = MediaTagScanner.scanMediaTagsMulti(
            text,
            listOf(DEFAULT_MEDIA_TAG_REGEX, DEFAULT_MEDIA_VIDEO_TAG_REGEX),
        ).sortedBy { it.matchIndex }
        if (tags.isEmpty()) {
            return if (text.isBlank()) emptyList() else listOf(MediaSegment.Text(text.trim()))
        }
        val out = mutableListOf<MediaSegment>()
        var cursor = 0
        for (tag in tags) {
            // The declare block belongs to the picture, not to the words before it.
            val from = MediaTagScanner.declareSpanBefore(text, tag.matchIndex)?.range?.first ?: tag.matchIndex
            val before = text.substring(cursor, from).trim()
            if (before.isNotEmpty()) out += MediaSegment.Text(before)
            val isVideo = tag.originalTag.startsWith("[video]", ignoreCase = true)
            out += MediaSegment.Tag(tag.originalTag, isVideo, tag.declare.orEmpty())
            cursor = tag.matchIndex + tag.originalTag.length
        }
        val tail = text.substring(cursor).trim()
        if (tail.isNotEmpty()) out += MediaSegment.Text(tail)
        return out
    }
}
