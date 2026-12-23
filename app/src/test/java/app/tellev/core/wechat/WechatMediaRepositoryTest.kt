package app.tellev.core.wechat

import app.tellev.core.extension.ExtensionSettingsStore
import app.tellev.core.media.MediaGenSettingsStore
import app.tellev.core.media.MediaGenStatus
import app.tellev.core.media.MediaGenerationStore
import app.tellev.core.media.MediaRecord
import app.tellev.core.storage.FileStDataStore
import app.tellev.core.storage.StDirectoryLayout
import app.tellev.core.wechat.WechatMediaLibrary.WxMediaEntry
import app.tellev.feature.chat.MediaSessionRecords
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class WechatMediaRepositoryTest {
    private val root = Files.createTempDirectory("wx-library")
    private val layout = StDirectoryLayout.fromRoot(root)
    private val phones = WechatStore(layout)
    private val stories = MediaGenerationStore(layout)
    private val library = WechatMediaRepository(FileStDataStore(layout), phones)
    private val avatar = "user/avatars/av-me-demo.png"
    private val image = "user/images/mag-123-example.png"
    private val phone = WechatData(userInfo = WxUserInfo(nickname = "test", avatarPath = avatar))
    private val record = MediaRecord(
        "r", "s1", "m", 0, "hash", "test", relativePath = image, status = MediaGenStatus.DONE,
    )

    @After fun clean() { root.toFile().deleteRecursively() }

    private fun create(path: String) = root.resolve(path).toFile().apply {
        requireNotNull(parentFile).mkdirs()
        writeText("sample")
    }

    @Test fun deletedPhoneStillOwnsItsAvatarAndCanBeRestored() = runBlocking {
        val file = create(avatar)
        phones.write("s1", phone)
        phones.write("s2", phone)
        phones.delete("s2")
        library.delete("s1", "card", WechatMediaLibrary.collectAvatars(phone, "s1"), null)
        assertTrue(file.isFile)
        assertEquals("", phones.read("s1").userInfo.avatarPath)
        assertTrue(phones.restoreFromTrash("s2"))
        library.delete("s2", "card", WechatMediaLibrary.collectAvatars(phone, "s2"), null)
        assertFalse(file.exists())
    }

    @Test fun filesOutsideManagedDirectoriesAreNeverCopiedOrDeleted() = runBlocking {
        val files = listOf("user/config.json", "user/images/upload.png", "user/avatars/info.png")
        val protected = files.map(::create)
        val paths = files + listOf("user/avatars/../config.json", "user/avatars/av-x/../../config.json")
        paths.forEach { assertNull(WechatMediaFiles.resolve(root.toFile(), it)) }
        phones.pruneMedia(paths.toSet())
        assertTrue(protected.all { it.isFile })
    }

    @Test fun unreadableSiblingPreventsDestructiveCleanup() = runBlocking {
        val file = create(avatar)
        phones.write("s1", phone)
        root.resolve("wechat/s1.json").toFile().writeText("bad document")
        assertTrue(runCatching { phones.pruneMedia(setOf(avatar)) }.isFailure)
        assertTrue(file.exists())
    }

    @Test fun selectionMustStillBelongToTheBoundSession() = runBlocking {
        val file = create(avatar)
        phones.write("s1", phone)
        val entries = WechatMediaLibrary.collectAvatars(phone, "s1")
        assertTrue(runCatching { library.delete("s2", null, entries, null) }.isFailure)
        assertEquals(avatar, phones.read("s1").userInfo.avatarPath)
        assertTrue(file.exists())
    }

    @Test fun storyWriterRunsOnceAndSharedOutputSurvives() = runBlocking {
        val file = create(image)
        stories.upsert(record)
        stories.upsert(record.copy(sessionId = "s2"))
        val entry = WxMediaEntry(image, source = WechatMediaLibrary.SRC_STORY, recordId = "r", sessionId = "s1")
        var writes = 0
        library.delete("s1", "card", listOf(entry)) { selected ->
            writes++
            assertEquals(listOf(record), selected)
            selected.mapNotNull { stories.remove(it.sessionId, it.id) }
        }
        assertEquals(1, writes)
        assertTrue(stories.read("s1").isEmpty())
        assertEquals(1, stories.read("s2").size)
        assertTrue(file.isFile)
    }

    @Test fun storyGalleryWithWechatDisabledStillHonorsSessionAndPhoneReferences() = runBlocking {
        val file = create(image)
        val records = MediaSessionRecords(
            FileStDataStore(layout), stories, MediaGenSettingsStore(ExtensionSettingsStore(layout.extensions)), this,
        )
        val sibling = record.copy(sessionId = "s2")
        stories.upsert(record)
        stories.upsert(sibling)
        records.deleteMedia(listOf(record), phones::pruneMedia)
        assertTrue(stories.read("s1").isEmpty())
        assertEquals(listOf(sibling), stories.read("s2"))
        assertTrue(file.isFile)

        phones.write("s1", phone.copy(userInfo = phone.userInfo.copy(avatarPath = image)))
        phones.delete("s1")
        records.deleteMedia(listOf(sibling), phones::pruneMedia)
        assertTrue(stories.read("s2").isEmpty())
        assertTrue(file.isFile)
        phones.restoreFromTrash("s1")
        assertEquals(image, phones.read("s1").userInfo.avatarPath)

        phones.write("s1", phone)
        stories.upsert(record)
        records.deleteMedia(listOf(record.copy(rawPrompt = "stale")), phones::pruneMedia)
        assertEquals(listOf(record), stories.read("s1"))
        assertTrue(file.isFile)
        records.deleteMedia(listOf(record), phones::pruneMedia)
        assertTrue(stories.read("s1").isEmpty())
        assertFalse(file.exists())
    }

    @Test fun deletingOneFramePreservesUnselectedCompanionsAndOrder() {
        val call = WxVideoCall(
            id = "call", contactId = "demo", direction = WX_CALL_DIRECTION_IN, startedAtMillis = 1, endedAtMillis = 2_001, durationSec = 2,
            framePaths = listOf("a", "b", "c"), xrayFramePaths = listOf("x", "y", "z"),
            lastFramePath = "c",
        )
        val original = WechatData(videoCalls = listOf(call))
        val entries = WechatMediaLibrary.collectSession(original)
        val after = WechatMediaLibrary.detached(original, entries.filter { it.path in setOf("x", "c") })
        assertEquals(listOf("a", "b", ""), after.videoCalls.single().framePaths)
        assertEquals(listOf("", "y", "z"), after.videoCalls.single().xrayFramePaths)
        assertEquals("b", after.videoCalls.single().lastFramePath)
        assertTrue(WechatMediaLibrary.references(after, "z"))
        assertFalse(WechatMediaLibrary.references(after, "x"))
    }
}
