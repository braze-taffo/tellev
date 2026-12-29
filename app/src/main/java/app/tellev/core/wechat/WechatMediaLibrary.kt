package app.tellev.core.wechat

import app.tellev.core.media.MEDIA_TYPE_VIDEO
import app.tellev.core.media.MediaGenStatus
import app.tellev.core.media.MediaRecord
import app.tellev.core.model.ChatMessage

/**
 * 微信「媒体库」的只读汇总与删除变换。
 *
 * 媒体库不是新的存储：它把一份手机文档里散落在四处的文件指针收成同一种条目——
 * [WxMediaEntry]（一个相对数据根的文件路径 + 来源定位信息）。五个来源：
 *  - 聊天消息 [WxMessage.mediaPath]（群聊/私聊，`callId` 非空的是视频通话帧）；
 *  - 视频通话兜底续帧（只在 [WxVideoCall.framePaths] / [WxVideoCall.lastFramePath]，
 *    没有对应消息）；
 *  - 朋友圈图槽 [WxMomentImage.path]；
 *  - 当前正文会话的媒体记录 [MediaRecord]（[SRC_STORY]，按楼层分组见 [collectStoryFloors]）；
 *  - 头像文件（联系人 [WxContact.avatarPath] / AI 原图 [WxContact.avatarOriginalPath] /
 *    「我」[WxUserInfo.avatarPath]）。
 *
 * 头像类目跨会话：同一角色卡的其他正文会话各自有一份手机 JSON，由调用方逐个读出来，
 * 再用 [collectAvatars] 汇总（头像文件按会话复制，互不共用，见 [WechatContactInherit]）。
 *
 * 删除必须是物理删除，但引用方要先标成 [WX_MEDIA_DELETED]：聊天/朋友圈里原来的位置
 * 显示「已删除」，而不是留下一个可点重试、一点又生成回来的破图。文件本身在引用全部
 * 清空之后由调用方落盘删除（[detached] 只改文档，不碰文件）。
 */
object WechatMediaLibrary {

    /** 条目来源：普通聊天消息里的图/视频。 */
    const val SRC_CHAT = "chat"

    /** 条目来源：视频通话帧（带 callId 的消息，或只有 framePaths 的兜底帧）。 */
    const val SRC_CALL = "call"

    /** 条目来源：朋友圈配图。 */
    const val SRC_MOMENT = "moment"

    /** 条目来源：当前正文会话生成/保存的图片与视频。 */
    const val SRC_STORY = "story"

    /** 条目来源：联系人当前头像。 */
    const val SRC_AVATAR = "avatar"

    /** 条目来源：AI 生成头像的原图（裁剪前）。 */
    const val SRC_AVATAR_ORIGINAL = "avatar_original"

    /** 条目来源：「我」的头像。 */
    const val SRC_ME_AVATAR = "me_avatar"

    /** 头像类目的三种来源。 */
    val AVATAR_SOURCES = setOf(SRC_AVATAR, SRC_AVATAR_ORIGINAL, SRC_ME_AVATAR)

    /**
     * 媒体库的一条记录。路径是唯一键（同一文件不会被两条记录重复展示）。
     * [messageId] / [callId] / [postId]+[imageId] 用来在删除时找回引用方；
     * 头像条目用 [sessionId] + [ownerName] 定位，删除时清对应文档里的头像字段。
     */
    data class WxMediaEntry(
        /** 相对数据根的文件路径（如 `user/images/mag-....png`），媒体库的主键。 */
        val path: String,
        /** [WX_MSG_IMAGE] 或 [WX_MSG_VIDEO]。 */
        val kind: String = WX_MSG_IMAGE,
        /** 视频首帧封面（相对数据根）；图片为空。 */
        val posterPath: String = "",
        /** 故事时间（聊天消息 / 朋友圈动态）；头像和兜底帧用文件/通话时间兜底。 */
        val createdAtMillis: Long = 0L,
        /** 见 SRC_* 常量。 */
        val source: String = SRC_CHAT,
        /** 所属手机文档的会话 id（头像跨会话时是其他会话的 id）。 */
        val sessionId: String = "",
        /** 所属会话的展示名（跨会话头像用）。 */
        val sessionTitle: String = "",
        /** 聊天分组键：[WxChat.id]。 */
        val chatId: String = "",
        /** [WX_CHAT_SINGLE] / [WX_CHAT_GROUP]；头像为空。 */
        val chatType: String = "",
        /** 单聊对方 / 群聊为空 / 朋友圈作者 / 头像主人。 */
        val contactId: String = "",
        /** 聊天消息 id（删除时把该消息标成已删除）。 */
        val messageId: String = "",
        /** 正文 [MediaRecord.id]（[SRC_STORY] 删除时定位记录）。 */
        val recordId: String = "",
        /** 视频通话 id（帧消息与兜底帧都有）。 */
        val callId: String = "",
        /** 朋友圈动态 id。 */
        val postId: String = "",
        /** 朋友圈图槽 id。 */
        val imageId: String = "",
        /** 模型写的简述（聊天/朋友圈）。 */
        val declare: String = "",
        /** 英文生图提示词（头像为提示词栏内容）。 */
        val prompt: String = "",
        /** 头像是否当前正在使用（联系人头像 / 我的头像）。 */
        val inUse: Boolean = false,
        /** 头像主人展示名（联系人昵称/备注）；「我」为空。 */
        val ownerName: String = "",
        /** 「我」的头像（没有联系人）。 */
        val ownerIsMe: Boolean = false,
        /**
         * 头像条目的 AI 原图路径（不裁剪的那份）：当前头像条目会带上主人的原图，
         * 换头像时一并复制过去，之后在联系人编辑里还能反复在原图上重裁。
         */
        val originalPath: String = "",
    ) {
        val isVideo: Boolean get() = kind == WX_MSG_VIDEO
        val isAvatar: Boolean get() = source in AVATAR_SOURCES
    }

    /**
     * 当前会话的聊天 / 通话 / 朋友圈条目，按文件路径去重（通话帧消息优先于同路径的
     * 兜底帧）。只收生成完成（[WX_MEDIA_DONE]）的文件——排队/生成中/失败的条目还没
     * 有稳定的文件可删，也不该出现在媒体库。
     */
    fun collectSession(data: WechatData, sessionId: String = "", sessionTitle: String = ""): List<WxMediaEntry> {
        val out = LinkedHashMap<String, WxMediaEntry>()
        fun add(entry: WxMediaEntry) {
            if (entry.path.isBlank()) return
            val existing = out[entry.path]
            // 聊天/朋友圈条目永远优先于兜底帧（兜底帧只是同一路径的另一层引用）。
            if (existing == null || (existing.source == SRC_CALL && entry.source != SRC_CALL &&
                    existing.messageId.isBlank() && entry.messageId.isNotBlank())
            ) {
                out[entry.path] = entry
            }
        }

// 媒体库默认收全部会话（含陌生人临时会话）；名字 / 头像由 UI 按 peer 解析（§5）。
        for (chat in data.mediaChats) {
            for (message in chat.messages) {
                if (message.type != WX_MSG_IMAGE && message.type != WX_MSG_VIDEO) continue
                if (message.mediaStatus != WX_MEDIA_DONE || message.mediaPath.isBlank()) continue
                add(
                    WxMediaEntry(
                        path = message.mediaPath,
                        kind = message.type,
                        posterPath = message.posterPath,
                        createdAtMillis = message.createdAtMillis,
                        source = if (!message.callId.isNullOrBlank()) SRC_CALL else SRC_CHAT,
                        sessionId = sessionId,
                        sessionTitle = sessionTitle,
                        chatId = chat.id,
                        chatType = chat.type,
                        contactId = if (chat.type == WX_CHAT_SINGLE) chat.contactId else "",
                        messageId = message.id,
                        callId = message.callId.orEmpty(),
                        declare = message.declare,
                        prompt = WechatPromptKit.mediaPrompt(message.text),
                    ),
                )
            }
        }

        // 兜底续帧：整场通话只更新 WxVideoCall，不落消息（见 WechatReplyAssembler.withCallLastFrame）。
        // 旧文档没有 framePaths 时只剩 lastFramePath，一并兜住。
        for (call in data.videoCalls) {
            val chat = data.chats.firstOrNull {
                it.type == WX_CHAT_SINGLE && it.contactId == call.contactId
            }
            // 透视图（2026-12-21 通话三期）与普通帧同列：媒体库照常收（用户拍板进库）。
            for (path in (call.framePaths + call.xrayFramePaths + call.lastFramePath).distinct()) {
                if (path.isBlank() || path in out) continue
                out[path] = WxMediaEntry(
                    path = path,
                    createdAtMillis = call.endedAtMillis,
                    source = SRC_CALL,
                    sessionId = sessionId,
                    sessionTitle = sessionTitle,
                    chatId = chat?.id.orEmpty(),
                    chatType = WX_CHAT_SINGLE,
                    contactId = call.contactId,
                    callId = call.id,
                )
            }
        }

        for (post in data.moments) {
            for (image in post.images) {
                if (image.status != WX_MEDIA_DONE || image.path.isBlank()) continue
                add(
                    WxMediaEntry(
                        path = image.path,
                        kind = image.type,
                        posterPath = image.posterPath,
                        createdAtMillis = post.createdAtMillis,
                        source = SRC_MOMENT,
                        sessionId = sessionId,
                        sessionTitle = sessionTitle,
                        contactId = post.contactId,
                        postId = post.id,
                        imageId = image.id,
                        declare = image.declare,
                        prompt = image.prompt,
                    ),
                )
            }
        }

        return out.values.toList()
    }

    /** 正文「正文」分类的一个楼层：楼层号 = 消息在会话 messages 里的 0-based 下标。 */
    data class WxStoryFloor(
        val messageId: String,
        val index: Int,
        /** 本楼层已生成的图片/视频，按生成时间正序（旧→新）。 */
        val entries: List<WxMediaEntry>,
    )

    /** 私聊媒体时间轴里的一段：callId 非空 = 一场视频通话；空 = 两次通话之间的普通聊天图片。 */
    data class WxMediaSegment(
        val callId: String?,
        /** 排序键：通话段用通话开始时间，普通聊天段用段内最新一张的时间。 */
        val startMillis: Long,
        /** 段内按时间倒序（新→旧）。 */
        val entries: List<WxMediaEntry>,
    )

    /**
     * 当前正文会话的媒体，按楼层分组：只收完成态且带文件路径的记录，按楼层从新到旧，
     * 楼层内按生成时间正序（旧→新）。已删除楼层的孤儿记录丢弃。
     */
    fun collectStoryFloors(
        records: List<MediaRecord>,
        messages: List<ChatMessage>,
        sessionId: String = "",
        sessionTitle: String = "",
    ): List<WxStoryFloor> {
        val byMessage = records
            .filter { it.status == MediaGenStatus.DONE && !it.relativePath.isNullOrBlank() }
            .groupBy { it.messageId }
        val floors = mutableListOf<WxStoryFloor>()
        for ((index, message) in messages.withIndex()) {
            val entries = byMessage[message.id].orEmpty()
                .sortedBy { it.createdAtMillis }
                .map { record ->
                    WxMediaEntry(
                        path = record.relativePath.orEmpty(),
                        kind = if (record.mediaType == MEDIA_TYPE_VIDEO) WX_MSG_VIDEO else WX_MSG_IMAGE,
                        posterPath = record.posterPath.orEmpty(),
                        createdAtMillis = record.createdAtMillis,
                        source = SRC_STORY,
                        sessionId = sessionId,
                        sessionTitle = sessionTitle,
                        messageId = message.id,
                        recordId = record.id,
                        declare = record.declare.orEmpty(),
                        prompt = record.rawPrompt,
                    )
                }
            if (entries.isNotEmpty()) floors += WxStoryFloor(message.id, index, entries)
        }
        return floors.asReversed()
    }

    /**
     * 私聊媒体时间轴（相册·私聊）：视频通话是切分点，通话前/后与两场通话之间的普通聊天图片
     * 各成一段；所有段整体按时间倒序排列，没有媒体的通话段只参与切分不显示。
     * 普通聊天图片按通话结束时间归入所在段；通话段用通话开始时间排序，普通段用段内最新
     * 一张的时间排序；段内统一按时间倒序。
     */
    fun privateChatSegments(
        entries: List<WxMediaEntry>,
        calls: List<WxVideoCall>,
    ): List<WxMediaSegment> {
        if (entries.isEmpty()) return emptyList()
        val plain = entries.filter { it.callId.isBlank() }
        val framesByCall = entries
            .filter { it.callId.isNotBlank() }
            .groupBy { it.callId }
            .mapValues { (_, list) -> list.sortedByDescending { it.createdAtMillis } }
        val starts = LinkedHashMap<String, Long>()
        val ends = HashMap<String, Long>()
        for (call in calls) {
            if (call.id.isBlank()) continue
            starts[call.id] = call.startedAtMillis
            ends[call.id] = if (call.endedAtMillis >= call.startedAtMillis) {
                call.endedAtMillis
            } else {
                call.startedAtMillis
            }
        }
        for ((callId, list) in framesByCall) {
            if (callId !in starts) {
                val fallback = list.maxOf { it.createdAtMillis }
                starts[callId] = fallback
                ends[callId] = fallback
            }
        }
        val orderedCalls = starts.entries
            .map { (id, start) -> Triple(id, start, ends[id] ?: start) }
            .sortedBy { it.second }
        val buckets = Array(orderedCalls.size + 1) { mutableListOf<WxMediaEntry>() }
        for (entry in plain) {
            val k = orderedCalls.count { it.third <= entry.createdAtMillis }
            buckets[k] += entry
        }
        val ascending = mutableListOf<WxMediaSegment>()
        fun addPlain(bucket: List<WxMediaEntry>) {
            if (bucket.isEmpty()) return
            val sorted = bucket.sortedByDescending { it.createdAtMillis }
            ascending += WxMediaSegment(null, sorted.first().createdAtMillis, sorted)
        }
        orderedCalls.forEachIndexed { index, (callId, start, _) ->
            addPlain(buckets[index])
            val frames = framesByCall[callId].orEmpty()
            if (frames.isNotEmpty()) ascending += WxMediaSegment(callId, start, frames)
        }
        addPlain(buckets[orderedCalls.size])
        return ascending.sortedByDescending { it.startMillis }
    }

/** Replacing a generated avatar keeps the old pair available until explicit library removal. */
    fun withGeneratedAvatar(
        data: WechatData,
        contactId: String,
        avatarPath: String,
        originalPath: String,
        prompt: String?,
    ): WechatData {
        val old = data.contact(contactId) ?: return data
        val updated = old.copy(avatarPath = avatarPath, avatarOriginalPath = originalPath,
            avatarPrompt = prompt ?: old.avatarPrompt)
        val previous = WxSavedAvatar(contactId, old.displayName(), old.avatarPath, old.avatarOriginalPath, old.avatarPrompt)
        val archive = if ((WechatMediaFiles.owned(previous.path) || WechatMediaFiles.owned(previous.originalPath)) &&
            (previous.path != avatarPath || previous.originalPath != originalPath) && previous !in data.savedAvatars
        ) data.savedAvatars + previous else data.savedAvatars
        return data.copy(contacts = data.contacts.map { if (it.id == contactId) updated else it }, savedAvatars = archive)
    }
    /**
     * 一份手机文档里的头像条目：联系人当前头像 + AI 原图 + 「我」的头像。
     * 内置头像（`builtin:...`）不是文件，跳过。同一路径如果既是头像又是原图，
     * 「在用」的当前头像记录优先。
     */
    fun collectAvatars(data: WechatData, sessionId: String = "", sessionTitle: String = ""): List<WxMediaEntry> {
        val out = LinkedHashMap<String, WxMediaEntry>()
        fun add(entry: WxMediaEntry) {
            if (entry.path.isBlank() || entry.path.startsWith("builtin:")) return
            val existing = out[entry.path]
            if (existing == null || (!existing.inUse && entry.inUse)) out[entry.path] = entry
        }
        for (contact in data.contacts) {
            if (contact.avatarPath.isNotBlank()) {
                add(
                    WxMediaEntry(
                        path = contact.avatarPath,
                        source = SRC_AVATAR,
                        sessionId = sessionId,
                        sessionTitle = sessionTitle,
                        contactId = contact.id,
                        prompt = contact.avatarPrompt,
                        inUse = true,
                        ownerName = contact.displayName(),
                        originalPath = contact.avatarOriginalPath
                            .takeIf { it.isNotBlank() && it != contact.avatarPath }
                            .orEmpty(),
                    ),
                )
            }
            if (contact.avatarOriginalPath.isNotBlank()) {
                add(
                    WxMediaEntry(
                        path = contact.avatarOriginalPath,
                        source = SRC_AVATAR_ORIGINAL,
                        sessionId = sessionId,
                        sessionTitle = sessionTitle,
                        contactId = contact.id,
                        prompt = contact.avatarPrompt,
                        inUse = contact.avatarPath == contact.avatarOriginalPath,
                        ownerName = contact.displayName(),
                    ),
                )
            }
        }
for (old in data.savedAvatars) {
            val entry = WxMediaEntry(
                path = old.path, source = SRC_AVATAR, sessionId = sessionId, sessionTitle = sessionTitle,
                contactId = old.contactId, prompt = old.prompt, ownerName = old.ownerName,
                originalPath = old.originalPath.takeUnless { it == old.path }.orEmpty(),
            )
            add(entry)
            add(entry.copy(path = old.originalPath, source = SRC_AVATAR_ORIGINAL, originalPath = ""))
        }
        val mePath = data.userInfo.avatarPath
        if (mePath.isNotBlank() && !mePath.startsWith("builtin:")) {
            add(
                WxMediaEntry(
                    path = mePath,
                    source = SRC_ME_AVATAR,
                    sessionId = sessionId,
                    sessionTitle = sessionTitle,
                    inUse = true,
                    ownerIsMe = true,
                ),
            )
        }
        return out.values.toList()
    }

    /**
     * 把 [entries] 对应的引用方标成已删除 / 清空指针，返回新文档。只改 JSON，不删文件；
     * 文件删除由调用方在确认没有任何文档再引用这些路径之后执行。
     *
     *  - 聊天消息：`mediaStatus = deleted`，清 mediaPath / posterPath（气泡显示已删除）；
     *  - 通话帧：从 framePaths 移除；lastFramePath 被删时回退到剩余最后一张；
     *  - 朋友圈：图槽 `status = deleted`，清 path / posterPath；
     *  - 头像：清掉匹配的 avatarPath / avatarOriginalPath / 「我」的头像路径。
     */
    fun detached(data: WechatData, entries: Collection<WxMediaEntry>): WechatData {
        if (entries.isEmpty()) return data
        val paths = entries.map { it.path }.filter { it.isNotBlank() }.toSet()
        val messageIds = entries.map { it.messageId }.filter { it.isNotBlank() }.toSet()
        val momentKeys = entries
            .filter { it.postId.isNotBlank() && it.imageId.isNotBlank() }
            .map { it.postId to it.imageId }
            .toSet()

        return data.copy(
            chats = data.chats.map { chat ->
                if (chat.messages.none { it.id in messageIds || it.mediaPath in paths }) return@map chat
                chat.copy(
                    messages = chat.messages.map { message ->
                        val hit = message.id in messageIds || message.mediaPath in paths
                        if (!hit) message else message.copy(
                            mediaStatus = WX_MEDIA_DELETED,
                            mediaPath = "",
                            posterPath = "",
                            mediaError = "",
                        )
                    },
                )
            },
            videoCalls = data.videoCalls.map { call ->
// Keep each unselected companion image addressable in the library.
                // Removing one side must not shift every subsequent pair by one.
                val remaining = mutableListOf<String>()
                val xray = mutableListOf<String>()
                for (index in 0 until maxOf(call.framePaths.size, call.xrayFramePaths.size)) {
                    val main = call.framePaths.getOrNull(index)?.takeUnless { it in paths }.orEmpty()
                    val secondary = call.xrayFramePaths.getOrNull(index)?.takeUnless { it in paths }.orEmpty()
                    if (main.isEmpty() && secondary.isEmpty()) continue
                    remaining += main
                    if (call.xrayFramePaths.isNotEmpty()) xray += secondary
                }
                val lastFrame = when {
                    call.lastFramePath.isBlank() -> ""
                    call.lastFramePath !in paths -> call.lastFramePath
                    else -> remaining.lastOrNull { it.isNotBlank() }.orEmpty()
                }
                if (remaining == call.framePaths && xray == call.xrayFramePaths && lastFrame == call.lastFramePath) call
                else call.copy(framePaths = remaining, xrayFramePaths = xray, lastFramePath = lastFrame)
            },
            moments = data.moments.map { post ->
                if (post.images.none { (post.id to it.id) in momentKeys || it.path in paths }) return@map post
                post.copy(
                    images = post.images.map { image ->
                        val hit = (post.id to image.id) in momentKeys || image.path in paths
                        if (!hit) image else image.copy(
                            status = WX_MEDIA_DELETED,
                            path = "",
                            posterPath = "",
                            error = "",
                        )
                    },
                )
            },
            contacts = data.contacts.map { contact ->
                val avatar = if (contact.avatarPath in paths) "" else contact.avatarPath
                val original = if (contact.avatarOriginalPath in paths) "" else contact.avatarOriginalPath
                if (avatar == contact.avatarPath && original == contact.avatarOriginalPath) contact
                else contact.copy(avatarPath = avatar, avatarOriginalPath = original)
            },
savedAvatars = data.savedAvatars.mapNotNull { old ->
                val path = old.path.takeUnless { it in paths }.orEmpty()
                val original = old.originalPath.takeUnless { it in paths }.orEmpty()
                if (path.isBlank() && original.isBlank()) null else old.copy(path = path, originalPath = original)
            },
            // 附近人可能和联系人共用同一份头像/原图（转正、同名关联、借用）：删文件时
            // 同步清掉它们的引用，否则会留下指向已删文件的路径。
            nearbyPeople = data.nearbyPeople.map { person ->
                val avatar = if (person.avatarPath in paths) null else person.avatarPath
                val original = if (person.avatarOriginalPath in paths) "" else person.avatarOriginalPath
                if (avatar == person.avatarPath && original == person.avatarOriginalPath) person
                else person.copy(avatarPath = avatar, avatarOriginalPath = original)
            },
            userInfo = if (data.userInfo.avatarPath in paths) {
                data.userInfo.copy(avatarPath = "")
            } else {
                data.userInfo
            },
        )
    }

    /** [path] 是否仍被这份文档的任何来源引用（消息、封面、通话帧、朋友圈、头像）。 */
    fun references(data: WechatData, path: String): Boolean {
        if (path.isBlank()) return false
        if (data.userInfo.avatarPath == path) return true
if (data.savedAvatars.any { it.path == path || it.originalPath == path }) return true
        if (data.contacts.any { it.avatarPath == path || it.avatarOriginalPath == path || it.callBackgroundPath == path }) return true
        if (data.nearbyPeople.any { it.avatarPath == path || it.avatarOriginalPath == path }) return true
        if (data.chats.any { chat -> chat.messages.any { it.mediaPath == path || it.posterPath == path } }) return true
        if (data.videoCalls.any { path in it.framePaths || path in it.xrayFramePaths || it.lastFramePath == path }) return true
        if (data.moments.any { post -> post.images.any { it.path == path || it.posterPath == path } }) return true
        return false
    }
}