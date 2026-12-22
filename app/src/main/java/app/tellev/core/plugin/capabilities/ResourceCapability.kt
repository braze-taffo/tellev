package app.tellev.core.plugin.capabilities

import app.tellev.core.plugin.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import kotlinx.serialization.json.*
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.Base64

/** Both JS runtimes can display and share media without exchanging filesystem paths. */
internal fun registerResourceCapability(hub: PluginHub) {
    val resources = hub.resourceRegistry
    hub.registerHostCapability(Services.HOST_RESOURCES, { setOf(PluginPermission.MEDIA) }) { ctx, p ->
        val actor = ctx.callerPluginId
        when (p.string("action")) {
            "create" -> {
                val mime = p.string("mime")
                if (!Regex("[A-Za-z0-9.+-]{1,64}/[A-Za-z0-9.+-]{1,64}").matches(mime)) invalid("mime")
                val descriptor = resources.registerBytes(actor, mime, p.fileBytes())
                descriptor.asRecord()
            }
            "read" -> {
                val (descriptor, file) = resources.resolveForRead(actor, p.string("handle"))
                val offset = p.number("offset", 0).takeIf { it >= 0 && it <= descriptor.sizeBytes } ?: invalid("offset")
                val limit = p.number("limit", 256 * 1024).takeIf { it in 1..(1024 * 1024) } ?: invalid("limit")
                val buffer = ByteBuffer.allocate(minOf(limit.toLong(), descriptor.sizeBytes - offset).toInt())
                Files.newByteChannel(file).use { source ->
                    source.position(offset.toLong())
                    while (buffer.hasRemaining()) if (source.read(buffer) <= 0) notFound()
                }
                buildJsonObject {
                    put("mime", descriptor.mimeType)
                    put("base64", Base64.getEncoder().encodeToString(buffer.array()))
                    put("size", descriptor.sizeBytes)
                    put("next", offset.toLong() + buffer.position())
                }
            }
            "grant" -> {
                val target = p.identifier("pluginId")
                if (!hub.isPluginEnabled(target)) notFound()
                if (!resources.grantRead(p.string("handle"), actor, target)) notFound()
                buildJsonObject { put("granted", true) }
            }
            "release" -> {
                val handle = p.string("handle")
                if (resources.resolveForRead(actor, handle).first.ownerPluginId != actor) notFound()
                resources.revokeHandle(handle)
                buildJsonObject { put("released", true) }
            }
            else -> invalid("action")
        }
    }
}
