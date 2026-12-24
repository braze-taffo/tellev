package app.tellev.core.plugin.capabilities

import app.tellev.core.media.MEDIA_TYPE_IMAGE
import app.tellev.core.model.Attachment
import app.tellev.core.plugin.*
import app.tellev.core.plugin.PluginPermission.MEDIA
import app.tellev.core.storage.DurableFileOps
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

/** Transient reads for a selected engine. New files always originate in a revocable resource grant. */
internal class ChatImages(private val hub: PluginHub, private val root: Path) {
    private fun imagePath(file: Attachment): Path? {
        if (!file.mimeType.startsWith("image/")) return null
        val base = root.toRealPath()
        val path = base.resolve(file.relativePath).normalize()
        return path.takeIf {
            it.parent == base.resolve("user/images") && Files.isRegularFile(it) && it.toRealPath() == it
        }
    }

    suspend fun open(actor: String, file: Attachment): JsonObject = withContext(Dispatchers.IO) {
        val path = imagePath(file) ?: notFound()
        hub.permissionStore.requirePermission(actor, MEDIA)
        val resource = hub.resourceRegistry.registerExistingFile(actor, path, file.mimeType)
        buildJsonObject {
            put("handle", resource.handle); put("mime", resource.mimeType); put("size", resource.sizeBytes)
        }
    }

    suspend fun offer(caller: String, target: String, files: List<Attachment>, handles: MutableMap<String, String>) {
        if (hub.nativeCheck(target) || !hub.permissionStore.isGranted(target, MEDIA) ||
            !hub.permissionStore.isGranted(caller, MEDIA)) return
        withContext(Dispatchers.IO) {
            for (file in files) {
                if (file.id in handles) continue
                val path = imagePath(file) ?: continue
                ensureActive()
                handles[file.id] = hub.resourceRegistry.registerExistingFile(
                    caller, path, file.mimeType, setOf(target),
                ).handle
            }
        }
    }

    suspend fun receive(actor: String, files: JsonArray, created: MutableList<Path>): List<Attachment> =
        withContext(Dispatchers.IO) {
            if (files.size > 12) invalid("attachments")
            var total = 0L
            files.map { row ->
                val item = row as? JsonObject ?: invalid("attachments")
                if (item.keys.any { it !in setOf("handle", "name", "mimeType", "id") }) invalid("attachments")
                val (descriptor, source) = hub.resourceRegistry.resolveForRead(actor, item.string("handle"))
                total += descriptor.sizeBytes
                if (total !in 1..32L * 1024 * 1024) invalid("size")
                val bytes = Files.newInputStream(source).use { it.readBounded() }
                val format = RoutedMediaGenerator.checkedFormat(bytes, descriptor.mimeType, MEDIA_TYPE_IMAGE)
                val id = "att-${UUID.randomUUID()}"
                val path = "user/images/$id.$format"
                val destination = root.resolve(path)
                ensureActive()
                Files.createDirectories(destination.parent)
                if (destination.parent.toRealPath() != root.toRealPath().resolve("user/images")) invalid("attachments")
                DurableFileOps.write(destination, bytes)
                created.add(destination)
                val name = item.optionalString("name")?.takeIf { it.length <= 255 && it.isNotBlank() }
                    ?.substringAfterLast('/')?.substringAfterLast('\\') ?: "image.$format"
                Attachment(id, name, descriptor.mimeType, path, metadata = buildJsonObject { put("detail", "auto") })
            }
        }
}

/** Grant access only for this invocation. A stream holds it through its last chunk or cancellation. */
internal suspend fun <T> PluginHub.withOfferedImages(
    caller: String, target: String, chain: List<String>, files: List<Attachment>,
    invoke: suspend (Map<String, String>) -> T,
): T {
    val handles = mutableMapOf<String, String>()
    try {
        if (files.isNotEmpty() && chain.all { permissionStore.isGranted(it, MEDIA) }) {
            chatImages?.offer(caller, target, files, handles)
        }
        return invoke(handles)
    } finally {
        handles.values.forEach(resourceRegistry::revokeHandle)
    }
}

internal fun JsonObject.requestImages(): List<JsonObject> = buildList {
    fun collect(obj: JsonObject) {
        val files = obj["attachments"] ?: return
        if (files == JsonNull) return
        if (files !is JsonArray) invalid("attachments")
        for (file in files) add(file as? JsonObject ?: invalid("attachments"))
    }
    collect(this@requestImages)
    for (message in (this@requestImages["messages"] as? JsonArray).orEmpty()) {
        if (message is JsonObject) collect(message)
    }
}

/**
 * RPC consumers supply their own res:// handles. Never interpret a JS object as a local file.
 * Prompts only need descriptors. Provider adapters use temporary copies for their file APIs.
 */
internal suspend fun <T> PluginHub.withIncomingImages(
    actor: String, params: JsonObject, materialize: Boolean = false,
    invoke: suspend (Map<String, Attachment>) -> T,
): T {
    val rows = params.requestImages()
    if (rows.isEmpty()) return invoke(emptyMap())
    permissionStore.requirePermission(actor, MEDIA)
    val unique = linkedMapOf<String, JsonObject>()
    for (row in rows) {
        if (row.keys.any { it !in setOf("id", "handle", "name", "mimeType") }) invalid("attachments")
        val handle = row.string("handle")
        unique.putIfAbsent(handle, row)
        if (unique.size > 12) invalid("attachments")
    }
    val created = mutableListOf<Path>()
    try {
        val files = if (materialize) {
            chatImages?.receive(actor, JsonArray(unique.values.toList()), created) ?: invalid("attachments")
        } else withContext(Dispatchers.IO) {
            unique.map { (handle, row) ->
                val (descriptor, _) = resourceRegistry.resolveForRead(actor, handle)
                if (!descriptor.mimeType.startsWith("image/")) invalid("mimeType")
                val name = row.optionalString("name")?.take(255)?.substringAfterLast('/')?.substringAfterLast('\\')
                Attachment("att-${UUID.randomUUID()}", name.orEmpty().ifBlank { "image" }, descriptor.mimeType, "")
            }
        }
        return invoke(unique.keys.zip(files).toMap())
    } finally {
        if (created.isNotEmpty()) withContext(NonCancellable + Dispatchers.IO) {
            for (path in created) runCatching { Files.deleteIfExists(path) }
        }
    }
}
