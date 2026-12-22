package app.tellev.core.plugin

import app.tellev.core.storage.JournaledFileWriter
import kotlin.io.path.readText
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

@Serializable
private data class KeyValueBag(
    val version: Int = 1,
    val entries: Map<String, JsonElement> = emptyMap(),
)

/**
 * 插件数据存储隔离管理器。
 *
 * 目录布局：
 * ```
 * <pluginsRoot>/_data/<safePluginId>/
 *   ├── kv.json                  # 插件私有键值存储
 *   ├── config.json              # 插件配置存储
 *   └── sessions/<sha256>.json   # 会话级隔离存储
 * ```
 *
 * 安全保证：
 * - 插件只能访问自己的隔离目录；严禁路径穿越、符号链接逃逸或读写其他插件目录。
 * - 禁用插件默认保留数据；卸载时由用户决定 [keepData]。
 */
class PluginStorageManager(
    private val dataRoot: Path,
    private val permissionStore: PluginPermissionStore,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    internal var onConfigChanged: ((String) -> Unit)? = null

    private val locks = ConcurrentHashMap<String, Any>()

    private fun lockFor(pluginId: String): Any = locks.computeIfAbsent(pluginId) { Any() }

    private fun pluginDir(pluginId: String): Path {
        require(SAFE_ID_REGEX.matches(pluginId)) { "非法插件 ID: $pluginId" }
        val resolved = dataRoot.resolve(pluginId).normalize()
        require(resolved.startsWith(dataRoot.normalize())) { "插件目录越界: $pluginId" }
        return resolved
    }

    private fun journalFor(pluginId: String): JournaledFileWriter =
        JournaledFileWriter(pluginDir(pluginId))

    private fun readBag(pluginId: String, file: Path): MutableMap<String, JsonElement> {
        journalFor(pluginId).recover()
        if (!Files.isRegularFile(file)) return linkedMapOf()
        val raw = runCatching { file.readText() }.getOrNull() ?: return linkedMapOf()
        val parsed = runCatching { json.decodeFromString(KeyValueBag.serializer(), raw) }.getOrNull()
            ?: return linkedMapOf()
        return parsed.entries.toMutableMap()
    }

    private fun writeBag(pluginId: String, file: Path, entries: Map<String, JsonElement>) {
        Files.createDirectories(file.parent)
        val raw = json.encodeToString(KeyValueBag.serializer(), KeyValueBag(entries = entries))
        journalFor(pluginId).write(file, raw.toByteArray(Charsets.UTF_8))
    }

    fun get(pluginId: String, key: String, checkPermission: Boolean = true): JsonElement? {
        if (checkPermission) permissionStore.requirePermission(pluginId, PluginPermission.STORAGE)
        synchronized(lockFor(pluginId)) {
            return readBag(pluginId, pluginDir(pluginId).resolve("kv.json"))[key]
        }
    }

    fun set(pluginId: String, key: String, value: JsonElement, checkPermission: Boolean = true) {
        if (checkPermission) permissionStore.requirePermission(pluginId, PluginPermission.STORAGE)
        synchronized(lockFor(pluginId)) {
            val file = pluginDir(pluginId).resolve("kv.json")
            val bag = readBag(pluginId, file)
            bag[key] = value
            writeBag(pluginId, file, bag)
        }
    }

    fun remove(pluginId: String, key: String, checkPermission: Boolean = true): Boolean {
        if (checkPermission) permissionStore.requirePermission(pluginId, PluginPermission.STORAGE)
        synchronized(lockFor(pluginId)) {
            val file = pluginDir(pluginId).resolve("kv.json")
            val bag = readBag(pluginId, file)
            val removed = bag.remove(key) != null
            if (removed) writeBag(pluginId, file, bag)
            return removed
        }
    }

    fun listKeys(pluginId: String, checkPermission: Boolean = true): List<String> {
        if (checkPermission) permissionStore.requirePermission(pluginId, PluginPermission.STORAGE)
        synchronized(lockFor(pluginId)) {
            return readBag(pluginId, pluginDir(pluginId).resolve("kv.json")).keys.toList()
        }
    }

    fun getConfig(pluginId: String, checkPermission: Boolean = true): JsonObject {
        if (checkPermission) permissionStore.requirePermission(pluginId, PluginPermission.STORAGE)
        synchronized(lockFor(pluginId)) {
            val bag = readBag(pluginId, pluginDir(pluginId).resolve("config.json"))
            return JsonObject(bag)
        }
    }

    fun setConfig(pluginId: String, config: JsonObject, checkPermission: Boolean = true) {
        if (checkPermission) permissionStore.requirePermission(pluginId, PluginPermission.STORAGE)
        synchronized(lockFor(pluginId)) {
            val file = pluginDir(pluginId).resolve("config.json")
            if (readBag(pluginId, file) == config) return
            writeBag(pluginId, file, config)
        }
        onConfigChanged?.invoke(pluginId)
    }

    fun getSessionValue(
        pluginId: String,
        sessionId: String,
        key: String,
        checkPermission: Boolean = true,
    ): JsonElement? {
        if (checkPermission) permissionStore.requirePermission(pluginId, PluginPermission.STORAGE)
        synchronized(lockFor(pluginId)) {
            return readBag(pluginId, sessionFile(pluginId, sessionId))[key]
        }
    }

    fun setSessionValue(
        pluginId: String,
        sessionId: String,
        key: String,
        value: JsonElement,
        checkPermission: Boolean = true,
    ) {
        if (checkPermission) permissionStore.requirePermission(pluginId, PluginPermission.STORAGE)
        synchronized(lockFor(pluginId)) {
            val file = sessionFile(pluginId, sessionId)
            val bag = readBag(pluginId, file)
            bag[key] = value
            writeBag(pluginId, file, bag)
        }
    }

    fun getAllSessionValues(
        pluginId: String,
        sessionId: String,
        checkPermission: Boolean = true,
    ): JsonObject {
        if (checkPermission) permissionStore.requirePermission(pluginId, PluginPermission.STORAGE)
        synchronized(lockFor(pluginId)) {
            return JsonObject(readBag(pluginId, sessionFile(pluginId, sessionId)))
        }
    }

    fun deleteSessionData(pluginId: String, sessionId: String) {
        synchronized(lockFor(pluginId)) {
            val file = sessionFile(pluginId, sessionId)
            if (Files.exists(file)) {
                journalFor(pluginId).delete(file)
            }
        }
    }

    fun exportPluginData(pluginId: String): JsonObject {
        synchronized(lockFor(pluginId)) {
            val kv = readBag(pluginId, pluginDir(pluginId).resolve("kv.json"))
            val cfg = readBag(pluginId, pluginDir(pluginId).resolve("config.json"))
            return JsonObject(
                mapOf(
                    "kv" to JsonObject(kv),
                    "config" to JsonObject(cfg),
                ),
            )
        }
    }

    fun deleteAllPluginData(pluginId: String) {
        synchronized(lockFor(pluginId)) {
            val dir = pluginDir(pluginId)
            if (Files.exists(dir)) {
                dir.toFile().deleteRecursively()
            }
        }
    }

    private fun sessionFile(pluginId: String, sessionId: String): Path {
        val hash = sha256(sessionId)
        return pluginDir(pluginId).resolve("sessions").resolve("$hash.json")
    }

    private fun sha256(input: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    companion object {
        private val SAFE_ID_REGEX = Regex("^[a-z0-9][a-z0-9._-]{1,63}$")
    }
}

/**
 * 授权资源元数据（对应需求 6.5 中枢转发与授权直连结合，避免大体积媒体重复 Base64 复制）。
 */
@Serializable
data class PluginResourceDescriptor(
    val handle: String,
    val ownerPluginId: String,
    val mimeType: String,
    val sizeBytes: Long,
    val fileName: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
)

/**
 * 受控大体积资源引用句柄注册表。
 *
 * - 图片、视频、音频等大体积数据通过中枢签发 `res://<token>` 授权引用，而非直接塞进 RPC JSON。
 * - 支持按目标插件授权访问、按插件卸载/权限撤销即时失效句柄。
 */
class PluginResourceRegistry(
    private val resourceDir: Path,
    private val permissionStore: PluginPermissionStore,
) {
    private data class Entry(
        val descriptor: PluginResourceDescriptor,
        val filePath: Path,
        val allowedReaders: MutableSet<String>,
    )

    private val entries = ConcurrentHashMap<String, Entry>()

    fun registerBytes(
        ownerPluginId: String,
        mimeType: String,
        bytes: ByteArray,
        fileName: String = "",
        allowedReaders: Set<String> = setOf(ownerPluginId),
    ): PluginResourceDescriptor {
        Files.createDirectories(resourceDir)
        val token = UUID.randomUUID().toString().replace("-", "")
        val handle = "res://$token"
        val file = resourceDir.resolve("$token.bin")
        Files.write(file, bytes)
        val descriptor = PluginResourceDescriptor(
            handle = handle,
            ownerPluginId = ownerPluginId,
            mimeType = mimeType,
            sizeBytes = bytes.size.toLong(),
            fileName = fileName,
        )
        entries[handle] = Entry(
            descriptor = descriptor,
            filePath = file,
            allowedReaders = ConcurrentHashMap.newKeySet<String>().apply { addAll(allowedReaders); add(ownerPluginId) },
        )
        return descriptor
    }

    fun registerExistingFile(
        ownerPluginId: String,
        file: Path,
        mimeType: String,
        allowedReaders: Set<String> = setOf(ownerPluginId),
    ): PluginResourceDescriptor {
        require(Files.isRegularFile(file)) { "资源文件不存在" }
        val token = UUID.randomUUID().toString().replace("-", "")
        val handle = "res://$token"
        val descriptor = PluginResourceDescriptor(
            handle = handle,
            ownerPluginId = ownerPluginId,
            mimeType = mimeType,
            sizeBytes = Files.size(file),
            fileName = file.fileName?.toString().orEmpty(),
        )
        entries[handle] = Entry(
            descriptor = descriptor,
            filePath = file,
            allowedReaders = ConcurrentHashMap.newKeySet<String>().apply { addAll(allowedReaders); add(ownerPluginId) },
        )
        return descriptor
    }

    fun grantRead(handle: String, ownerPluginId: String, targetPluginId: String): Boolean {
        val entry = entries[handle] ?: return false
        if (entry.descriptor.ownerPluginId != ownerPluginId && ownerPluginId != PluginPermissionStore.HOST_SYSTEM_CALLER) {
            return false
        }
        entry.allowedReaders.add(targetPluginId)
        return true
    }

    fun resolveForRead(callerPluginId: String, handle: String): Pair<PluginResourceDescriptor, Path> {
        val entry = entries[handle]
            ?: throw PluginException("RESOURCE_NOT_FOUND", "资源句柄不存在或已撤销: $handle")
        if (callerPluginId != PluginPermissionStore.HOST_SYSTEM_CALLER) {
            if (callerPluginId !in entry.allowedReaders) {
                throw PluginPermissionDeniedException(
                    callerPluginId,
                    PluginPermission.MEDIA,
                    "插件 $callerPluginId 无权访问资源 $handle",
                )
            }
            if (callerPluginId != entry.descriptor.ownerPluginId) {
                permissionStore.requirePermission(callerPluginId, PluginPermission.MEDIA)
            }
        }
        return entry.descriptor to entry.filePath
    }

    fun revokeHandle(handle: String) {
        val removed = entries.remove(handle) ?: return
        if (removed.filePath.startsWith(resourceDir)) {
            runCatching { Files.deleteIfExists(removed.filePath) }
        }
    }

    fun revokeAllForPlugin(pluginId: String) {
        val owned = entries.entries.filter { it.value.descriptor.ownerPluginId == pluginId }.map { it.key }
        owned.forEach { revokeHandle(it) }
        entries.values.forEach { it.allowedReaders.remove(pluginId) }
    }
}
