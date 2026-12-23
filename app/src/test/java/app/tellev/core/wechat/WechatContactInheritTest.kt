package app.tellev.core.wechat

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class WechatContactInheritTest {
    private val root = Files.createTempDirectory("tellev-wechat-inherit-")
    @After fun clean() { root.toFile().deleteRecursively() }

    @Test fun `merge keeps current contacts not present in the inherited list`() {
        val manual = WxContact(id = "p1", nickname = "甲", source = "manual")
        val current = listOf(manual, WxContact(id = "p2", nickname = "乙", source = "ai"))
        val inherited = listOf(WxContact(id = "p2", nickname = "乙改", source = "ai"), WxContact(id = "p3", nickname = "丙", source = "ai"))
        val merged = WechatContactInherit.mergeInto(current, inherited)
        // 同 id 被上一会话版本覆盖，其余保留，顺序为「现有在前、继承在后」。
        assertEquals(listOf(manual, inherited[0], inherited[1]), merged)
    }

    @Test fun `copying duplicates avatar files under new names`() = runBlocking {
        val dir = File(root.toFile(), "user/avatars").apply { mkdirs() }
        File(dir, "av-old.png").writeBytes(byteArrayOf(1, 2, 3))
        File(dir, "avai-old.png").writeBytes(byteArrayOf(4, 5))
        val contact = WxContact(id = "p1", nickname = "林雨", avatarPath = "user/avatars/av-old.png", avatarOriginalPath = "user/avatars/avai-old.png")
        val copied = WechatContactInherit.copyAvatarFiles(root.toFile(), listOf(contact)).single()
        // 新路径与旧路径不同，文件真实存在，旧文件原样保留（上一会话继续用它）。
        assertNotEquals(contact.avatarPath, copied.avatarPath)
        assertNotEquals(contact.avatarOriginalPath, copied.avatarOriginalPath)
        assertTrue(copied.avatarPath.startsWith("user/avatars/av-"))
        assertTrue(copied.avatarOriginalPath.startsWith("user/avatars/avai-"))
        assertTrue(File(root.toFile(), copied.avatarPath).isFile)
        assertTrue(File(root.toFile(), copied.avatarOriginalPath).isFile)
        assertTrue(File(dir, "av-old.png").isFile)
        assertTrue(File(dir, "avai-old.png").isFile)
    }

    @Test fun `missing or failed sources blank out instead of pointing at another conversation's file`() = runBlocking {
        val contact = WxContact(id = "p1", nickname = "林雨", avatarPath = "user/avatars/av-gone.png", avatarOriginalPath = "user/avatars/avai-gone.png")
        val copied = WechatContactInherit.copyAvatarFiles(root.toFile(), listOf(contact)).single()
        assertEquals("", copied.avatarPath)
        assertEquals("", copied.avatarOriginalPath)
        // 没有头像的联系人原样通过，不产生文件操作。
        val plain = WxContact(id = "p2", nickname = "阿测")
        assertEquals(plain, WechatContactInherit.copyAvatarFiles(root.toFile(), listOf(plain)).single())
    }

    @Test fun `copy never shares one file between contacts`() = runBlocking {
        val dir = File(root.toFile(), "user/avatars").apply { mkdirs() }
        File(dir, "av-shared.png").writeBytes(byteArrayOf(9))
        val a = WxContact(id = "pa", nickname = "甲", avatarPath = "user/avatars/av-shared.png")
        val b = WxContact(id = "pb", nickname = "乙", avatarPath = "user/avatars/av-shared.png")
        val (ca, cb) = WechatContactInherit.copyAvatarFiles(root.toFile(), listOf(a, b))
        assertNotEquals(ca.avatarPath, cb.avatarPath)
        assertFalse(File(root.toFile(), ca.avatarPath).canonicalPath == File(root.toFile(), cb.avatarPath).canonicalPath)
    }
}
