package app.tellev.core.storage

import app.tellev.core.storage.repository.SessionStatsCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import kotlin.io.path.exists
import kotlin.io.path.writeText

class SessionStatsCacheTest {
    @Test fun `record persists across instances and invalidates on size or mtime change`() {
        val root = Files.createTempDirectory("session-stats-")
        try {
            val file = root.resolve("session-stats.json")
            val cache = SessionStatsCache(file)
            cache.record("s1", size = 100, mtime = 1000, count = 3)
            cache.flushIfDirty()
            assertTrue(Files.exists(file))
            // 新实例读同一文件 → 命中
            val reloaded = SessionStatsCache(file)
            assertEquals(3, reloaded.count("s1", size = 100, mtime = 1000))
            // size 变了 → -1
            assertEquals(-1, reloaded.count("s1", size = 120, mtime = 1000))
            // mtime 变了 → -1
            assertEquals(-1, reloaded.count("s1", size = 100, mtime = 2000))
            assertEquals(-1, reloaded.count("unknown", size = 100, mtime = 1000))
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun `forget and retainOnly drop stale entries`() {
        val root = Files.createTempDirectory("session-stats-retain-")
        try {
            val file = root.resolve("session-stats.json")
            val cache = SessionStatsCache(file)
            cache.record("a", 1, 1, 10)
            cache.record("b", 2, 2, 20)
            cache.forget("a")
            assertEquals(-1, cache.count("a", 1, 1))
            cache.retainOnly(setOf("zzz"))
            assertEquals(-1, cache.count("b", 2, 2))
            cache.flushIfDirty()
            val reloaded = SessionStatsCache(file)
            assertEquals(-1, reloaded.count("a", 1, 1))
            assertEquals(-1, reloaded.count("b", 2, 2))
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun `corrupt files are treated as empty without throwing`() {
        val root = Files.createTempDirectory("session-stats-corrupt-")
        try {
            val file = root.resolve("session-stats.json")
            file.writeText("{ not valid json !!")
            val cache = SessionStatsCache(file)
            assertEquals(-1, cache.count("s1", 1, 1))
            cache.record("s1", 1, 1, 5)
            cache.flushIfDirty()
            val reloaded = SessionStatsCache(file)
            assertEquals(5, reloaded.count("s1", 1, 1))
            assertFalse(file.resolveSibling(file.fileName.toString() + ".tmp").exists())
        } finally { root.toFile().deleteRecursively() }
    }
}
