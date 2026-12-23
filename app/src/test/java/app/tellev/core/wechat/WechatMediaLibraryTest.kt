package app.tellev.core.wechat

import app.tellev.core.media.MEDIA_TYPE_IMAGE
import app.tellev.core.media.MEDIA_TYPE_VIDEO
import app.tellev.core.media.MediaGenStatus
import app.tellev.core.media.MediaRecord
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.MessageRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 媒体库汇总与删除变换的单测：覆盖聊天 / 通话帧（消息与兜底帧）/ 朋友圈 / 头像四类来源，
 * 去重、只收完成态、跨来源引用判断，以及删除后引用方标成 deleted 的规则。
 */
class WechatMediaLibraryTest {

    @Test
    fun regenerationRetainsTheOldCropAndOriginalUntilEachIsExplicitlyDeleted() {
        val old = WxContact("c", "Alice", avatarPath = "user/avatars/av-old.png",
            avatarOriginalPath = "user/avatars/avai-old.png", avatarPrompt = "old prompt")
        val before = WechatData(contacts = listOf(old))
        fun replace(input: WechatData) = WechatMediaLibrary.withGeneratedAvatar(
            input, old.id, "user/avatars/av-new.png", "user/avatars/avai-new.png", "new prompt",
        )
        val changed = replace(before)
        assertEquals(changed, replace(changed))
        val entries = WechatMediaLibrary.collectAvatars(changed)
        assertEquals(4, entries.size)
        assertEquals("user/avatars/av-new.png", entries.single { it.inUse }.path)
        val crop = entries.single { it.path == old.avatarPath }
        assertEquals(old.avatarOriginalPath, crop.originalPath)
        assertEquals(old.avatarPrompt, crop.prompt)
        val first = WechatMediaLibrary.detached(changed, listOf(crop))
        assertFalse(WechatMediaLibrary.references(first, old.avatarPath))
        assertTrue(WechatMediaLibrary.references(first, old.avatarOriginalPath))
        val last = WechatMediaLibrary.detached(first, entries.filter { it.path == old.avatarOriginalPath })
        assertTrue(last.savedAvatars.isEmpty())
        assertEquals(changed.contacts, last.contacts)
    }

    private fun chatMessage(
        id: String,
        type: String,
        path: String,
        status: String = WX_MEDIA_DONE,
        callId: String? = null,
        poster: String = "",
        at: Long = 1_000L,
    ) = WxMessage(
        id = id,
        senderId = "alice",
        type = type,
        mediaStatus = status,
        mediaPath = path,
        mediaFormat = if (type == WX_MSG_VIDEO) "mp4" else "png",
        posterPath = poster,
        createdAtMillis = at,
        callId = callId,
    )

    private fun sample(): WechatData {
        val chat = WxChat(
            id = "chat-alice",
            type = WX_CHAT_SINGLE,
            contactId = "alice",
            messages = listOf(
                chatMessage("m1", WX_MSG_IMAGE, "user/images/a.png", callId = "call-1"),
                chatMessage("m2", WX_MSG_VIDEO, "user/images/b.mp4", poster = "user/images/bp.jpg", at = 2_000L),
                chatMessage("m3", WX_MSG_IMAGE, "user/images/pending.png", status = WX_MEDIA_PENDING),
                chatMessage("m4", WX_MSG_IMAGE, "user/images/error.png", status = WX_MEDIA_ERROR),
            ),
        )
        val group = WxChat(
            id = "chat-group",
            type = WX_CHAT_GROUP,
            groupName = "群",
            memberIds = listOf("alice"),
            messages = listOf(chatMessage("m5", WX_MSG_IMAGE, "user/images/g.png")),
        )
        val call = WxVideoCall(
            id = "call-1",
            contactId = "alice",
            direction = WX_CALL_DIRECTION_OUT,
            startedAtMillis = 900L,
            endedAtMillis = 1_500L,
            durationSec = 6,
            lastFramePath = "user/images/e.png",
            framePaths = listOf("user/images/a.png", "user/images/e.png"),
        )
        val post = WxMomentPost(
            id = "post-1",
            no = 1,
            contactId = "alice",
            text = "晚霞",
            createdAtMillis = 3_000L,
            images = listOf(
                WxMomentImage(id = "img-1", prompt = "sunset", path = "user/images/m1.png", status = WX_MEDIA_DONE),
                WxMomentImage(
                    id = "img-2", prompt = "clip", path = "user/images/m2.mp4",
                    status = WX_MEDIA_DONE, type = WX_MSG_VIDEO, posterPath = "user/images/m2p.jpg",
                ),
                WxMomentImage(id = "img-3", prompt = "later", path = "user/images/m3.png", status = WX_MEDIA_PENDING),
            ),
        )
        return WechatData(
            userInfo = WxUserInfo(nickname = "我", avatarPath = "user/avatars/av-me-1.png"),
            contacts = listOf(
                WxContact(
                    id = "alice",
                    nickname = "林晚",
                    avatarPath = "user/avatars/av-alice.png",
                    avatarOriginalPath = "user/avatars/avai-alice.png",
                    avatarPrompt = "银发",
                ),
                WxContact(id = "bob", nickname = "周野"),
            ),
            chats = listOf(chat, group),
            moments = listOf(post),
            videoCalls = listOf(call),
        )
    }

    @Test
    fun collectSessionMergesFourSourcesAndDropsUnfinished() {
        val entries = WechatMediaLibrary.collectSession(sample(), "sess-1", "会话 A")
        val paths = entries.map { it.path }.toSet()
        assertEquals(
            "待生成/失败/空路径不进库；通话帧与聊天消息按路径去重",
            setOf(
                "user/images/a.png",
                "user/images/b.mp4",
                "user/images/g.png",
                "user/images/e.png",
                "user/images/m1.png",
                "user/images/m2.mp4",
            ),
            paths,
        )

        val a = entries.first { it.path == "user/images/a.png" }
        assertEquals("带 callId 的图片消息算通话帧", WechatMediaLibrary.SRC_CALL, a.source)
        assertEquals("m1", a.messageId)
        assertEquals("call-1", a.callId)

        val fallback = entries.first { it.path == "user/images/e.png" }
        assertEquals(WechatMediaLibrary.SRC_CALL, fallback.source)
        assertEquals("兜底续帧没有对应消息", "", fallback.messageId)
        assertEquals("call-1", fallback.callId)
        assertEquals("兜底帧用通话结束时间排序", 1_500L, fallback.createdAtMillis)

        val video = entries.first { it.path == "user/images/b.mp4" }
        assertTrue(video.isVideo)
        assertEquals("user/images/bp.jpg", video.posterPath)

        val group = entries.first { it.path == "user/images/g.png" }
        assertEquals("chat-group", group.chatId)
        assertEquals("群聊条目没有单聊对方", "", group.contactId)

        val moment = entries.first { it.path == "user/images/m1.png" }
        assertEquals(WechatMediaLibrary.SRC_MOMENT, moment.source)
        assertEquals("post-1", moment.postId)
        assertEquals("img-1", moment.imageId)
        assertEquals(3_000L, moment.createdAtMillis)
    }

    @Test
    fun collectSessionKeepsVideoPosterAndPrompt() {
        val entries = WechatMediaLibrary.collectSession(sample())
        val momentVideo = entries.first { it.path == "user/images/m2.mp4" }
        assertEquals("user/images/m2p.jpg", momentVideo.posterPath)
        assertEquals("clip", momentVideo.prompt)
    }

    @Test
    fun collectAvatarsIncludesContactsAndMeButNotBuiltin() {
        val data = sample().copy(
            contacts = sample().contacts + WxContact(
                id = "carol",
                nickname = "内置",
                avatarPath = "builtin:mono_01",
            ),
        )
        val entries = WechatMediaLibrary.collectAvatars(data, "sess-1", "会话 A")
        assertEquals("内置头像不是文件，跳过", 3, entries.size)

        val avatar = entries.first { it.path == "user/avatars/av-alice.png" }
        assertEquals(WechatMediaLibrary.SRC_AVATAR, avatar.source)
        assertTrue(avatar.inUse)
        assertEquals("林晚", avatar.ownerName)
        assertEquals("alice", avatar.contactId)
        assertEquals("银发", avatar.prompt)
        assertEquals(
            "当前头像条目带上主人原图，换头像时可一并复制以便重裁",
            "user/avatars/avai-alice.png",
            avatar.originalPath,
        )

        val original = entries.first { it.path == "user/avatars/avai-alice.png" }
        assertEquals(WechatMediaLibrary.SRC_AVATAR_ORIGINAL, original.source)
        assertFalse(original.inUse)

        val me = entries.first { it.path == "user/avatars/av-me-1.png" }
        assertEquals(WechatMediaLibrary.SRC_ME_AVATAR, me.source)
        assertTrue(me.ownerIsMe)
        assertTrue(me.inUse)
    }

    @Test
    fun detachedMarksEveryReferencingSource() {
        val data = sample()
        val entries = WechatMediaLibrary.collectSession(data, "sess-1") +
            WechatMediaLibrary.collectAvatars(data, "sess-1")
        val a = entries.first { it.path == "user/images/a.png" }
        val momentImage = entries.first { it.path == "user/images/m1.png" }
        val avatar = entries.first { it.path == "user/avatars/av-alice.png" }
        val me = entries.first { it.path == "user/avatars/av-me-1.png" }

        val next = WechatMediaLibrary.detached(data, listOf(a, momentImage, avatar, me))

        val message = next.chat("chat-alice")!!.messages.first { it.id == "m1" }
        assertEquals(WX_MEDIA_DELETED, message.mediaStatus)
        assertEquals("", message.mediaPath)
        assertEquals("", message.posterPath)

        val call = next.videoCalls.first { it.id == "call-1" }
        assertFalse("被删的帧从通话帧列表移除", "user/images/a.png" in call.framePaths)
        assertEquals("lastFramePath 落回剩余的最后一张", "user/images/e.png", call.lastFramePath)

        val image = next.momentPost("post-1")!!.images.first { it.id == "img-1" }
        assertEquals(WX_MEDIA_DELETED, image.status)
        assertEquals("", image.path)

        val alice = next.contact("alice")!!
        assertEquals("头像删除只清当前头像，原图指针保留", "", alice.avatarPath)
        assertEquals("user/avatars/avai-alice.png", alice.avatarOriginalPath)

        assertEquals("「我」的头像清空后回退到角色卡/内置", "", next.userInfo.avatarPath)
    }

    @Test
    fun detachedKeepsLastFrameWhenAnotherFrameWasDeleted() {
        val data = sample().copy(
            videoCalls = listOf(
                WxVideoCall(
                    id = "call-1",
                    contactId = "alice",
                    direction = WX_CALL_DIRECTION_IN,
                    startedAtMillis = 1_000L,
                    endedAtMillis = 2_000L,
                    durationSec = 10,
                    lastFramePath = "user/images/e.png",
                    framePaths = listOf("user/images/e.png"),
                ),
            ),
        )
        val entry = WechatMediaLibrary.collectSession(data).first { it.path == "user/images/e.png" }
        val next = WechatMediaLibrary.detached(data, listOf(entry))
        val call = next.videoCalls.first()
        assertEquals(emptyList<String>(), call.framePaths)
        assertEquals("没有剩余画面时清空", "", call.lastFramePath)
    }

    @Test
    fun detachedClearsOriginalWhenItWasTheDeletedFile() {
        val data = sample()
        val original = WechatMediaLibrary.collectAvatars(data)
            .first { it.path == "user/avatars/avai-alice.png" }
        val next = WechatMediaLibrary.detached(data, listOf(original))
        val alice = next.contact("alice")!!
        assertEquals("", alice.avatarOriginalPath)
        assertEquals("当前头像不受原图删除影响", "user/avatars/av-alice.png", alice.avatarPath)
    }

    @Test
    fun referencesSeesEveryPointerKind() {
        val data = sample()
        assertTrue("消息 mediaPath", WechatMediaLibrary.references(data, "user/images/a.png"))
        assertTrue("视频封面", WechatMediaLibrary.references(data, "user/images/bp.jpg"))
        assertTrue("通话帧", WechatMediaLibrary.references(data, "user/images/e.png"))
        assertTrue("朋友圈视频封面", WechatMediaLibrary.references(data, "user/images/m2p.jpg"))
        assertTrue("联系人头像", WechatMediaLibrary.references(data, "user/avatars/av-alice.png"))
        assertTrue("我的头像", WechatMediaLibrary.references(data, "user/avatars/av-me-1.png"))
        assertFalse(WechatMediaLibrary.references(data, "user/images/none.png"))
        assertFalse(WechatMediaLibrary.references(data, ""))

        val next = WechatMediaLibrary.detached(
            data,
            WechatMediaLibrary.collectSession(data).filter { it.path == "user/images/a.png" },
        )
        assertFalse("删除后不再被引用", WechatMediaLibrary.references(next, "user/images/a.png"))
    }

    private fun chatMsg(id: String) = ChatMessage(
        id = id,
        role = MessageRole.Assistant,
        name = "角色",
        content = "",
        createdAtMillis = 100L,
    )

    private fun storyRecord(
        id: String,
        messageId: String,
        status: MediaGenStatus = MediaGenStatus.DONE,
        path: String = "user/images/$id.png",
        at: Long = 1_000L,
        mediaType: String = MEDIA_TYPE_IMAGE,
        prompt: String = "prompt-$id",
    ) = MediaRecord(
        id = id,
        sessionId = "sess-1",
        messageId = messageId,
        occurrence = 0,
        promptHash = "",
        rawPrompt = prompt,
        status = status,
        relativePath = path,
        mediaType = mediaType,
        posterPath = if (mediaType == MEDIA_TYPE_VIDEO) "user/images/$id-poster.jpg" else null,
        createdAtMillis = at,
    )

    @Test
    fun collectStoryFloorsGroupsNewestFloorFirstAndInFloorAscending() {
        val messages = listOf(chatMsg("m0"), chatMsg("m1"), chatMsg("m2"))
        val records = listOf(
            storyRecord("r-m1-late", "m1", at = 300L),
            storyRecord("r-m1-early", "m1", at = 200L),
            storyRecord("r-m2-video", "m2", at = 400L, mediaType = MEDIA_TYPE_VIDEO),
            storyRecord("r-m2-pending", "m2", status = MediaGenStatus.GENERATING, path = ""),
            storyRecord("r-orphan", "gone", at = 500L),
            storyRecord("r-m0", "m0", at = 100L),
        )
        val floors = WechatMediaLibrary.collectStoryFloors(records, messages, "sess-1", "会话")
        assertEquals("楼层从新到旧且丢弃孤儿/空楼层", listOf("m2", "m1", "m0"), floors.map { it.messageId })
        assertEquals(listOf(2, 1, 0), floors.map { it.index })
        assertEquals("层内按时间正序（旧→新）", listOf("r-m1-early", "r-m1-late"), floors[1].entries.map { it.recordId })
        val video = floors[0].entries.single()
        assertEquals(WechatMediaLibrary.SRC_STORY, video.source)
        assertEquals(WX_MSG_VIDEO, video.kind)
        assertEquals("user/images/r-m2-video.png", video.path)
        assertEquals("user/images/r-m2-video-poster.jpg", video.posterPath)
        assertEquals("r-m2-video", video.recordId)
        assertEquals("prompt-r-m2-video", video.prompt)
        assertEquals("m2", video.messageId)
        assertEquals("sess-1", video.sessionId)
        assertEquals("会话", video.sessionTitle)
    }

    private fun mediaEntry(path: String, callId: String = "", at: Long = 1_000L) = WechatMediaLibrary.WxMediaEntry(
        path = path,
        createdAtMillis = at,
        callId = callId,
    )

    @Test
    fun privateChatSegmentsInterleaveCallsInReverseTimelineAndSkipEmptyCalls() {
        val entries = listOf(
            mediaEntry("plain1-old", at = 100L),
            mediaEntry("plain1-new", at = 200L),
            mediaEntry("call1-a", callId = "c1", at = 1_100L),
            mediaEntry("call1-b", callId = "c1", at = 1_200L),
            mediaEntry("plain2-old", at = 2_100L),
            mediaEntry("plain2-new", at = 2_300L),
            mediaEntry("call2-a", callId = "c2", at = 3_100L),
        )
        val calls = listOf(
            WxVideoCall("c1", "alice", WX_CALL_DIRECTION_OUT, 1_000L, 1_500L, 5),
            WxVideoCall("c2", "alice", WX_CALL_DIRECTION_OUT, 3_000L, 3_500L, 5),
            WxVideoCall("c3", "alice", WX_CALL_DIRECTION_OUT, 4_000L, 4_500L, 5),
        )
        val segments = WechatMediaLibrary.privateChatSegments(entries, calls)
        assertEquals(
            "整体时间倒序：通话2 → 普通段2 → 通话1 → 普通段1，没有媒体的通话3不显示",
            listOf("c2", null, "c1", null),
            segments.map { it.callId },
        )
        assertEquals("c2", segments[0].callId)
        assertEquals(3_000L, segments[0].startMillis)
        assertEquals("普通段用段内最新一张的时间排序", 2_300L, segments[1].startMillis)
        assertEquals("段内时间倒序", listOf("plain2-new", "plain2-old"), segments[1].entries.map { it.path })
        assertEquals(listOf("call1-b", "call1-a"), segments[2].entries.map { it.path })
        assertEquals(listOf("plain1-new", "plain1-old"), segments[3].entries.map { it.path })
    }

    @Test
    fun privateChatSegmentsSplitPlainMessagesAfterEmptyCallAndFallBackWithoutCallRecord() {
        val entries = listOf(
            mediaEntry("before", at = 100L),
            mediaEntry("call1", callId = "c1", at = 1_100L),
            mediaEntry("after", at = 2_100L),
            mediaEntry("orphan-call", callId = "c-missing", at = 5_000L),
        )
        val calls = listOf(
            WxVideoCall("c1", "alice", WX_CALL_DIRECTION_IN, 900L, 1_500L, 6),
        )
        val segments = WechatMediaLibrary.privateChatSegments(entries, calls)
        assertEquals(
            listOf("c-missing", null, "c1", null),
            segments.map { it.callId },
        )
        assertEquals("缺失通话记录时用帧的最新时间兜底", 5_000L, segments[0].startMillis)
        assertEquals(listOf("after"), segments[1].entries.map { it.path })
        assertEquals(listOf("before"), segments[3].entries.map { it.path })
    }
}