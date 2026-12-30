package app.tellev.core.wechat

import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WechatDataCleanupTest {

    private val tempRoots = mutableListOf<java.io.File>()

    @After
    fun cleanTemp() {
        tempRoots.forEach { it.deleteRecursively() }
    }

    private fun tempRoot(): java.io.File =
        Files.createTempDirectory("tellev-wechat-cleanup-").toFile().also { tempRoots += it }

    private fun sample(): WechatData {
        val moment = WxMomentPost(
            id = "post-1",
            no = 1,
            contactId = "c1",
            images = listOf(
                WxMomentImage(
                    id = "img-1",
                    prompt = "p",
                    path = "user/images/mo-1.png",
                    status = WX_MEDIA_DONE,
                    posterPath = "user/images/mo-1-poster.png",
                ),
            ),
        )
        val nearbyMoment = WxMomentPost(
            id = "post-2",
            no = 2,
            contactId = "p1",
            images = listOf(
                WxMomentImage(id = "img-2", prompt = "p", path = "user/images/pm-1.png", status = WX_MEDIA_DONE),
            ),
        )
        return WechatData(
            userInfo = WxUserInfo(nickname = "我", avatarPath = "user/avatars/av-me-1.png", description = "档案"),
            personaSourceId = "persona-1",
            personaMismatchDismissal = WxPersonaMismatchDismissal(
                personaId = "persona-1",
                personaName = "我",
                personaDescription = "档案",
                nickname = "我",
                description = "档案",
            ),
            sessionSettings = WechatSessionSettings(),
            contacts = listOf(
                WxContact(
                    id = "c1",
                    nickname = "江棠",
                    avatarPath = "user/avatars/av-1.png",
                    avatarOriginalPath = "user/avatars/avai-1.png",
                    callBackgroundPath = "user/call-bg/bg-1.png",
                ),
            ),
            chats = listOf(
                WxChat(
                    id = "chat-1",
                    type = WX_CHAT_SINGLE,
                    contactId = "c1",
                    messages = listOf(
                        WxMessage(
                            id = "m1",
                            senderId = "c1",
                            type = WX_MSG_IMAGE,
                            mediaPath = "user/images/mag-1.png",
                            posterPath = "user/images/mag-1-poster.png",
                        ),
                        // 内置头像不是文件，不该进候选。
                        WxMessage(id = "m2", senderId = "c1", type = WX_MSG_IMAGE, mediaPath = "builtin:blue"),
                    ),
                ),
            ),
            moments = listOf(moment),
            nowMillis = 1_000L,
            storyTimeMillis = 900L,
            clockMigrated = true,
            storyImports = listOf(WxStoryImport(storyMessageId = "s1", floorTime = 900L)),
            map = WxMapData(),
            nearbyPeople = listOf(
                WxNearbyPerson(
                    id = "p1",
                    name = "苏佩",
                    avatarPath = "user/avatars/av-2.png",
                    avatarOriginalPath = "user/avatars/avai-2.png",
                    moments = listOf(nearbyMoment),
                ),
            ),
            wallet = WxWallet(openingCents = 100),
            localFeed = WxLocalFeed(
                posts = listOf(
                    WxFeedPost(
                        id = "f1",
                        authorId = "p1",
                        imagePath = "user/images/feed-1.png",
                        posterPath = "user/images/feed-1-poster.png",
                    ),
                ),
            ),
            videoCalls = listOf(
                WxVideoCall(
                    id = "call-1",
                    contactId = "c1",
                    direction = WX_CALL_DIRECTION_OUT,
                    startedAtMillis = 1L,
                    endedAtMillis = 2L,
                    durationSec = 1,
                    lastFramePath = "user/images/fr-last.png",
                    framePaths = listOf("user/images/fr-1.png"),
                    xrayFramePaths = listOf("user/images/xray-1.png"),
                ),
            ),
        )
    }

    @Test
    fun clearedKeepsIdentityAndSessionSettingsOnly() {
        val data = sample()
        val cleared = WechatDataCleanup.cleared(data)

        // 保留：身份「我」、身份来源、本对话设置。
        assertEquals(data.userInfo, cleared.userInfo)
        assertEquals("persona-1", cleared.personaSourceId)
        assertEquals(data.personaMismatchDismissal, cleared.personaMismatchDismissal)
        assertEquals(data.sessionSettings, cleared.sessionSettings)

        // 业务数据全部清空。
        assertTrue(cleared.contacts.isEmpty())
        assertTrue(cleared.chats.isEmpty())
        assertTrue(cleared.moments.isEmpty())
        assertTrue(cleared.videoCalls.isEmpty())
        assertNull(cleared.pendingVideoCall)
        assertNull(cleared.map)
        assertTrue(cleared.nearbyPeople.isEmpty())
        assertNull(cleared.localFeed)
        assertTrue(cleared.activities.isEmpty())
        assertTrue(cleared.worldBookScans.isEmpty())
        assertTrue(cleared.storyImports.isEmpty())
        assertNull(cleared.wallet)
        assertTrue(cleared.relationships.isEmpty())
        assertTrue(cleared.relLogs.isEmpty())

        // 时钟是手机状态不是内容：保留，清完立刻还能收发（不用等下一次正文同步）。
        assertEquals(1_000L, cleared.nowMillis)
        assertEquals(900L, cleared.storyTimeMillis)
        assertTrue(cleared.clockMigrated)
        assertTrue(cleared.timeSynced)
    }

    @Test
    fun sessionMediaPathsCollectEveryWechatSourceButNotStoryOrMe() {
        val data = sample()
        val paths = WechatDataCleanup.sessionMediaPaths(data)

        val expected = setOf(
            // 联系人：当前头像 / AI 原图 / 通话背景。
            "user/avatars/av-1.png",
            "user/avatars/avai-1.png",
            "user/call-bg/bg-1.png",
            // 聊天消息：媒体与视频封面。
            "user/images/mag-1.png",
            "user/images/mag-1-poster.png",
            // 视频通话：帧 / 透视帧 / 兜底帧。
            "user/images/fr-1.png",
            "user/images/xray-1.png",
            "user/images/fr-last.png",
            // 朋友圈：配图与封面。
            "user/images/mo-1.png",
            "user/images/mo-1-poster.png",
            // 附近的人：头像 / 原图与他的朋友圈配图。
            "user/avatars/av-2.png",
            "user/avatars/avai-2.png",
            "user/images/pm-1.png",
            // 同城动态：配图与封面。
            "user/images/feed-1.png",
            "user/images/feed-1-poster.png",
        )
        assertEquals(expected, paths)

        // 「我」的头像跟着身份保留，不在删除候选里；内置头像不是文件。
        assertFalse("user/avatars/av-me-1.png" in paths)
        assertFalse(paths.any { it.startsWith("builtin:") })
        // 跨会话引用检查用的全集才包含「我」的头像。
        assertTrue("user/avatars/av-me-1.png" in WechatDataCleanup.allMediaPaths(data))
    }

    @Test
    fun mediaPathsRejectEscapingLocations() {
        val data = WechatData(
            contacts = listOf(
                WxContact(
                    id = "c1",
                    nickname = "越界",
                    avatarPath = "../../outside.png",
                    avatarOriginalPath = "/absolute.png",
                    callBackgroundPath = "C:/windows/file.png",
                ),
            ),
            chats = listOf(
                WxChat(
                    id = "chat-1",
                    type = WX_CHAT_SINGLE,
                    contactId = "c1",
                    messages = listOf(
                        WxMessage(id = "m1", senderId = "c1", mediaPath = "user\\images\\ok.png"),
                    ),
                ),
            ),
        )
        // 反斜杠归一成正斜杠；越界路径（.. / 绝对路径 / 盘符）一律丢弃。
        assertEquals(setOf("user/images/ok.png"), WechatDataCleanup.sessionMediaPaths(data))
    }

    @Test
    fun deleteMediaFilesSkipsStorySharedAndMeFiles() {
        val root = tempRoot()
        fun file(path: String): java.io.File =
            java.io.File(root, path).apply { parentFile?.mkdirs(); writeText("x") }

        val chatFile = file("user/images/chat.png")
        val nearbyAvatar = file("user/avatars/av-nearby.png")
        val nearbyAvatarOriginal = file("user/avatars/avai-nearby.png")
        val storyFile = file("user/images/story.png")
        val sharedFile = file("user/images/shared.png")
        val meAvatar = file("user/avatars/av-me.png")

        val data = WechatData(
            userInfo = WxUserInfo(nickname = "我", avatarPath = "user/avatars/av-me.png"),
            chats = listOf(
                WxChat(
                    id = "chat-1",
                    type = WX_CHAT_SINGLE,
                    contactId = "p1",
                    messages = listOf(
                        // 正文媒体记录被引用在同一路径上时也保护（模拟极端撞路径）。
                        WxMessage(id = "m1", senderId = "p1", mediaPath = "user/images/chat.png"),
                        WxMessage(id = "m2", senderId = "p1", mediaPath = "user/images/story.png"),
                        WxMessage(id = "m3", senderId = "p1", mediaPath = "user/images/shared.png"),
                    ),
                ),
            ),
            nearbyPeople = listOf(
                WxNearbyPerson(
                    id = "p1", name = "苏佩",
                    avatarPath = "user/avatars/av-nearby.png",
                    avatarOriginalPath = "user/avatars/avai-nearby.png",
                ),
            ),
        )

        val deleted = WechatDataCleanup.deleteMediaFiles(
            root = root,
            data = data,
            protectedPaths = setOf("user/images/story.png"),
            otherDocumentTexts = listOf("""{"somewhere":"user/images/shared.png"}"""),
        )

        assertEquals(3, deleted)
        assertFalse(chatFile.exists())
        assertFalse(nearbyAvatar.exists())
        assertFalse(nearbyAvatarOriginal.exists())
        // 正文的图片、其他会话还在用的文件、「我」的头像都留着。
        assertTrue(storyFile.exists())
        assertTrue(sharedFile.exists())
        assertTrue(meAvatar.exists())
    }
}