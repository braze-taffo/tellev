package app.tellev.core.plugin.capabilities

import app.tellev.core.plugin.*
import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.*
import java.util.Base64

/** A window belongs to a visible page, a profile and the complete authorization chain. */
internal class PluginHostRequests(private val hub: PluginHub) {
    private val pages = mutableMapOf<Any, String>()
    private val current = MutableStateFlow<Request?>(null)
    val pending = current.asStateFlow()

    inner class Request(
        val ctx: PluginCallContext,
        val params: JsonObject,
        val page: Any,
    ) {
        val id = ctx.callerPluginId
        val participants = (ctx.callerChain + id).distinct()
        private val profile = hub.profileStore.activeProfile()
        private val grants = participants.associateWith { hub.permissionStore.state.value[it]?.granted }
        val result = CompletableDeferred<JsonObject>()
        val isPanel = ctx.serviceName == Services.HOST_PANEL

        fun valid(): Boolean = synchronized(pages) {
            current.value === this && pages.keys.lastOrNull() === page &&
                hub.profileStore.activeProfile() == profile && participants.all {
                    hub.isPluginEnabled(it) && grants[it] == hub.permissionStore.state.value[it]?.granted
                }
        }
        fun allows(permission: PluginPermission) =
            valid() && participants.all { hub.permissionStore.isGranted(it, permission) }

        fun finish(value: JsonObject? = null, code: String = "CANCELLED") {
            if (!current.compareAndSet(this, null)) return
            if (value == null) result.completeExceptionally(PluginException(code, ctx.serviceName))
            else result.complete(value)
        }
    }

    fun show(token: Any, pluginId: String) = synchronized(pages) {
        pages[token] = pluginId
        current.value?.takeIf { it.page !== token }?.finish()
    }
    fun hide(token: Any) = synchronized(pages) {
        pages.remove(token)
        current.value?.takeIf { it.page === token }?.finish()
        Unit
    }

    internal fun foreground(ctx: PluginCallContext): Boolean = synchronized(pages) {
        val page = pages.entries.lastOrNull()
        page != null && page.value in (ctx.callerChain + ctx.callerPluginId)
    }

    internal var speech: ServiceRpcHandler? = null

    private suspend fun request(ctx: PluginCallContext, p: JsonObject): JsonObject {
        val item = synchronized(pages) {
            val page = pages.entries.lastOrNull()
            if (page == null || page.value !in (ctx.callerChain + ctx.callerPluginId)) {
                throw PluginException("FOREGROUND_REQUIRED", ctx.serviceName)
            }
            Request(ctx, p, page.key).also {
                if (!current.compareAndSet(null, it)) throw PluginException("BUSY", ctx.serviceName)
            }
        }
        if (item.isPanel) return buildJsonObject { put("opened", true) }
        return try { item.result.await() } finally { item.finish() }
    }

    init {
        hub.registerHostCapability(Services.HOST_PANEL, { p ->
            if ("chatId" in p) p.identifier("chatId")
            setOf(UI_REGISTER, STORAGE) + when (p.string("route")) {
                "settings" -> emptySet()
                "settings/logs" -> setOf(SETTINGS_MANAGE)
                "settings/providers" -> setOf(PROVIDER_MANAGE, SECRETS_MANAGE)
                "settings/tts" -> setOf(SETTINGS_MANAGE, PROVIDER_MANAGE, SECRETS_MANAGE, MEDIA, NETWORK)
                "settings/imagegen" -> setOf(MEDIA_MANAGE, MEDIA, SECRETS_MANAGE, NETWORK)
                "creation/home" -> setOf(CREATION_READ)
                "wechat" -> phonePanelPermissions
                "wechat/wallet" -> phonePanelPermissions + phoneActionPermissions
                "wechat/media" -> phonePanelPermissions + setOf(MEDIA, CHAT_WRITE)
                "wechat/video" -> phonePanelPermissions + phoneActionPermissions
                else -> invalid("route")
            }
        }, ::request)
        hub.registerHostCapability(Services.HOST_FILES, { p ->
            when (p.string("action")) {
                "open" -> Unit
                "save" -> {
                    val name = p.string("name")
                    if (name.length !in 1..128 || name.any { it.isISOControl() || it in "/\\:" } || name in setOf(".", "..")) invalid("name")
                    p.fileBytes()
                }
                else -> invalid("action")
            }
            setOf(FILES, UI_REGISTER)
        }, ::request)
        hub.registerHostCapability(Services.HOST_CLIPBOARD, { p ->
            when (p.string("action")) {
                "read" -> Unit
                "write" -> if (p.string("text").length > 65536) invalid("text")
                else -> invalid("action")
            }
            setOf(CLIPBOARD, UI_REGISTER)
        }, ::request)
        hub.registerHostCapability(Services.HOST_AUDIO, ::audioPermissions) { ctx, p ->
            if (p.string("action") == "recognize") request(ctx, p)
            else speech?.invoke(ctx, p) ?: throw PluginServiceNotFoundException(Services.HOST_AUDIO, ctx.callerPluginId)
        }
    }
}

internal const val TRANSFER_LIMIT = 8 * 1024 * 1024
internal fun JsonObject.fileBytes(): ByteArray {
    if (("text" in this) == ("base64" in this)) invalid("text/base64")
    val bytes = if ("text" in this) string("text").toByteArray() else {
        val raw = string("base64")
        if (raw.length > 4 * ((TRANSFER_LIMIT + 2) / 3)) invalid("base64")
        try { Base64.getDecoder().decode(raw) } catch (_: IllegalArgumentException) { invalid("base64") }
    }
    if (bytes.size > TRANSFER_LIMIT) invalid("size")
    return bytes
}

internal fun java.io.InputStream.readBounded(): ByteArray {
    val buffer = ByteArray(16384)
    val out = java.io.ByteArrayOutputStream()
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        if (out.size() + count > TRANSFER_LIMIT) throw PluginException("TOO_LARGE", "size")
        out.write(buffer, 0, count)
    }
    return out.toByteArray()
}
