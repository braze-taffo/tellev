package app.tellev.core.storage.repository

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import kotlin.io.path.readText

/** 一个会话的条数缓存项：size/mtime 用来判断缓存是否还有效，count 是列表直接显示的值。 */
@Serializable
internal data class SessionStatEntry(val size: Long, val mtime: Long, val count: Int)

@Serializable
internal data class SessionStatsFile(val v: Int = 1, val sessions: Map<String, SessionStatEntry> = emptyMap())

/**
 * 消息条数的持久化缓存（session-stats.json，tellev 自有状态文件，不是 ST 格式）。
 * 列表只读缓存；只有从没统计过的会话（ST 导入的旧会话）才扫一次文件。
 * 它只是缓存：不 fsync、不进 journal、全程吞错，丢了重算即可。
 */
internal class SessionStatsCache(private val file: Path) {
    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true }
    private var entries: MutableMap<String, SessionStatEntry>? = null
    private var dirty = false

    /** 命中（size、mtime 都相等）→ count，否则 -1。 */
    fun count(id: String, size: Long, mtime: Long): Int = synchronized(lock) {
        entries()[id]?.takeIf { it.size == size && it.mtime == mtime }?.count ?: -1
    }

    fun record(id: String, size: Long, mtime: Long, count: Int) = synchronized(lock) {
        val current = entries()[id]
        if (current == null || current.size != size || current.mtime != mtime || current.count != count) {
            entries()[id] = SessionStatEntry(size, mtime, count)
            dirty = true
        }
        Unit
    }

    fun forget(id: String) = synchronized(lock) {
        if (entries().remove(id) != null) dirty = true
        Unit
    }

    /** 清掉已不存在的会话。 */
    fun retainOnly(ids: Set<String>) = synchronized(lock) {
        val map = entries()
        val stale = map.keys.filterNot { it in ids }
        if (stale.isNotEmpty()) {
            stale.forEach(map::remove)
            dirty = true
        }
        Unit
    }

    fun flushIfDirty() = synchronized(lock) {
        if (!dirty) return@synchronized
        val map = entries ?: return@synchronized
        dirty = false
        runCatching {
            file.parent?.let { Files.createDirectories(it) }
            val tmp = file.resolveSibling(file.fileName.toString() + ".tmp")
            Files.newByteChannel(
                tmp,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING,
            ).use { channel ->
                channel.write(java.nio.ByteBuffer.wrap(json.encodeToString(SessionStatsFile(sessions = map)).toByteArray(Charsets.UTF_8)))
            }
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }.onFailure {
            dirty = true
            runCatching { Files.deleteIfExists(file.resolveSibling(file.fileName.toString() + ".tmp")) }
        }
        Unit
    }

    private fun entries(): MutableMap<String, SessionStatEntry> {
        entries?.let { return it }
        val loaded = runCatching {
            json.decodeFromString(SessionStatsFile.serializer(), file.readText()).sessions
        }.getOrDefault(emptyMap())
        val map = loaded.toMutableMap()
        entries = map
        return map
    }
}
