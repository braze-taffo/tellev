package app.tellev.feature.wechat

import app.tellev.core.i18n.S
import androidx.lifecycle.viewModelScope
import app.tellev.core.i18n.UiStrings
import app.tellev.core.plugin.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.capabilities.*
import app.tellev.core.wechat.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import kotlinx.serialization.json.*

/** Compose and plugin windows are consumers. An invalid selection must never run a second provider. */
internal class PhoneModuleClient(private val comms: WechatComms, private val owner: WechatViewModel) {
    private suspend fun request(
        id: String,
        service: String,
        action: String,
        extra: JsonObjectBuilder.() -> Unit = {},
    ): JsonObject = request(id, service, buildJsonObject {
        put("action", action); put("sessionId", id); extra()
    })

    private suspend fun request(id: String, service: String, args: JsonObject): JsonObject {        val hub = comms.pluginHub ?: throw PluginException("UNAVAILABLE", service)
        fun checkSession() {
            if (owner.sessionId.value != id || !owner.enabled.value) throw PluginException("STALE_SESSION", id)
        }
        checkSession()
        val response = hub.call(
            comms.actor, service, args, id, comms.upstream?.callChain.orEmpty(), comms.upstream?.callerChain.orEmpty(),
            timeoutMs = PluginRpcTimeout.deadline(service, args),
        ) as? JsonObject ?: throw PluginException("INVALID_RESPONSE", service)
        checkSession()
        return response
    }

    suspend fun generateContacts(id: String, mode: WechatViewModel.ContactGenMode): Int {
        val revision = request(id, Services.HOST_WECHAT, "read").string("revision")
        val proposal = request(id, Services.WECHAT_CHAT, "contacts.generate") { put("mode", mode.name) }
        val contacts = proposal["contacts"] as? JsonArray
        if (proposal["ok"] == JsonPrimitive(false) || contacts.isNullOrEmpty()) {
            throw PluginException("GENERATION_FAILED", "contacts")
        }
        return request(id, Services.HOST_WECHAT, "contacts.merge") {
            put("revision", revision)
            put("contacts", contacts)
            put("mode", mode.name)
            if (mode == WechatViewModel.ContactGenMode.REPLACE_ALL) put("confirmed", true)
        }.number("count", 0)
    }

    suspend fun previousContacts(id: String): WechatViewModel.ContactOffer? {
        val info = request(id, Services.HOST_WECHAT, "contacts.previous")
        val count = info.number("count", 0)
        return if (count == 0) null else WechatViewModel.ContactOffer(count, info.string("token"))
    }

    suspend fun inheritContacts(id: String, offer: WechatViewModel.ContactOffer): Int =
        request(id, Services.HOST_WECHAT, "contacts.inherit") {
            put("token", offer.token)
            put("confirmed", true)
        }.number("applied", 0)

    suspend fun inferClock(id: String): WechatComms.TimeInference {
        val result = request(id, Services.WECHAT_CLOCK, "infer")
        val millis = (result["millis"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
        return WechatComms.TimeInference(millis, result.optionalString("reason"))
    }

    suspend fun setClock(id: String, millis: Long, writeStory: Boolean, version: String): Boolean {
        val result = request(id, Services.WECHAT_CLOCK, "set") {
            put("millis", millis)
            put("targetVersion", version)
            put("writeStory", writeStory)
        }
        if (result["ok"] != JsonPrimitive(true)) throw PluginException("INVALID_RESPONSE", Services.WECHAT_CLOCK)
        return result["writeRequested"] != JsonPrimitive(true) || result["written"] == JsonPrimitive(true)
    }

    suspend fun preview(id: String, contact: String): WechatComms.RelationshipPreview? {
        val p = request(id, Services.WECHAT_RELATIONSHIP, "preview") { put("contactId", contact) }
        if (p.isEmpty()) return null
        return WechatComms.RelationshipPreview(p.string("story"), p.string("world"), p.string("wechat"))
    }

    suspend fun avatarReady(id: String): Boolean =
        request(id, Services.WECHAT_AVATAR, "ready").flag("ready")

    suspend fun avatarPrompts(
        id: String, contacts: List<WxContact>, poses: Map<String, String> = emptyMap(),
    ): WechatComms.AvatarPromptsResult = try {
        val ids = contacts.mapTo(linkedSetOf()) { it.id }
        val response = request(id, Services.WECHAT_AVATAR, "prompts") {
            put("contactIds", JsonArray(ids.map(::JsonPrimitive)))
            if (poses.isNotEmpty()) put("poses", JsonObject(poses.mapValues { JsonPrimitive(it.value) }))
        }
        // 两个包里有同名 obj() 扩展（capabilities 抛异常版 / wechat 容错可空版），此处
        // 必须显式指名容错版：模块响应缺字段按参数错误处理，不吞成空结果。
        val prompts: Map<String, String> = response.tolerantObj("prompts").mapValues { (key, value) ->
            if (key !in ids) invalid("contactId")
            (value as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content ?: invalid("prompt")
        }
        WechatComms.AvatarPromptsResult(prompts)
    } catch (_: PluginException) {
        WechatComms.AvatarPromptsResult(emptyMap(), UiStrings.get(S.wx_error_generation_failed))
    }

    suspend fun setBackground(id: String, contact: String, bytes: ByteArray?, extension: String) = withContext(Dispatchers.IO) {
        val hub = comms.pluginHub ?: throw PluginException("UNAVAILABLE", Services.HOST_WECHAT)
        val revision = request(id, Services.HOST_WECHAT, "read").string("revision")
        hub.permissionStore.requirePermission(comms.actor, PluginPermission.MEDIA)
        val mime = when (extension.lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "gif", "webp", "heic", "heif", "avif" -> "image/${extension.lowercase()}"
            else -> "image/png"
        }
        val handle = bytes?.let { hub.resourceRegistry.registerBytes(comms.actor, mime, it).handle }
        try {
            val action = if (handle == null) "background.clear" else "background.set"
            request(id, Services.HOST_WECHAT, action) {
                put("contactId", contact)
                put("revision", revision)
                if (handle != null) put("handle", handle)
            }
            Unit
        } finally {
            if (handle != null) hub.resourceRegistry.revokeHandle(handle)
        }
    }

    suspend fun generateAvatar(id: String, contact: String, prompt: String) {
        val result = request(id, Services.WECHAT_AVATAR, "generate") {
            put("contactId", contact)
            put("prompt", prompt)
        }
        if (result["ok"] != JsonPrimitive(true)) throw PluginException("INVALID_RESPONSE", Services.WECHAT_AVATAR)
        owner.refreshPhone(id)
    }

    /** Common command path for Compose and JS. The chosen provider owns the operation. */
    suspend fun action(
        id: String, service: String, action: String, body: JsonObjectBuilder.() -> Unit = {},
    ): PhoneReceipt? {
        val actor = comms.actor
        val p = buildJsonObject {
            put("sessionId", id)
            put("action", action)
            if (service == Services.WECHAT_CALL) {
                owner.videoCall.value?.let { put("callId", it.callId) }
                owner.data.value.pendingVideoCall?.let { put("pendingId", it.id) }
            }
            body()
        }
        val page = PhonePresentation(
            actor, id, p, owner.viewModelScope,
            visible = { owner.sessionId.value == id && owner.openChatId.value == it },
            refresh = { owner.refreshPhone(id) },
            live = { ctx, command -> owner.liveCommand(ctx, command) },
        )
        return try {
            val result = withContext(page) { request(id, service, p) }
            if (result["accepted"] != JsonPrimitive(true) && result["ok"] != JsonPrimitive(true)) {
                throw PluginException("INVALID_RESPONSE", service)
            }
            PhoneReceipt(result)
        } catch (e: PluginException) {
            if (owner.sessionId.value == id && owner.enabled.value) {
                owner.reportError(page.failure ?: e.message?.takeIf { e.code == "PAYMENT_REJECTED" }
                    ?: UiStrings.get(S.plugins_module_unavailable, service))
            }
            null
        }
    }
}

internal fun WechatViewModel.callSnapshot(): JsonObject = buildJsonObject {
    val active = videoCall.value
    put("sessionId", sessionId.value)
    put("dialingChatId", dialingChatId.value)
    put("pendingId", data.value.pendingVideoCall?.id)
    put("active", active != null)
    if (active != null) {
        put("callId", active.callId)
        put("chatId", active.chatId)
        put("contactId", active.contactId)
        put("startedAtMillis", active.startedAtMillis)
        put("outgoing", active.outgoing)
        put("minimized", active.minimized)
        put("muted", active.muted)
        put("rear", active.camRear)
        put("covered", active.covered)
        put("ended", active.endedNotice)
    }
}

/** Commands acknowledge admission, never claim that an asynchronous model or a call has completed. */
internal fun WechatViewModel.callCommand(ctx: PluginCallContext, p: JsonObject): JsonObject {
    val id = sessionId.value ?: throw PluginException("NO_SESSION", "sessionId")
    if (!enabled.value) throw PluginException("DISABLED", "wechat")
    if (listOfNotNull(p.optionalString("sessionId"), ctx.sessionId).any { it != id }) {
        throw PluginException("STALE_SESSION", "sessionId")
    }
    val action = p.string("action")
    val call = videoCall.value
    val record = data.value
    when (action) {
        "read" -> return callSnapshot()
        "start" -> {
            val chat = record.chats.singleOrNull { it.id == p.identifier("chatId") } ?: notFound()
            if (call != null || dialingChatId.value != null || !record.timeSynced || !videoCallAvailable(chat)) {
                throw PluginException("UNAVAILABLE", "start")
            }
            nativeStartVideoCall(chat.id, p.optionalString("openingText").orEmpty(), p["autoReply"] != JsonPrimitive(false))
        }
        "cancelDial" -> {
            if (dialingChatId.value == null) notFound()
            nativeCancelDial()
        }
        "accept", "decline" -> {
            val pending = record.pendingVideoCall ?: notFound()
            if (p.identifier("pendingId") != pending.id) conflict()
            if (action == "accept") {
                if (!record.timeSynced || dialingChatId.value != null) throw PluginException("UNAVAILABLE", "accept")
                nativeAcceptIncomingCall(p["autoReply"] != JsonPrimitive(false))
            } else nativeDeclineIncomingCall()
        }
        else -> {
            if (call == null || call.callId != p.identifier("callId")) throw PluginException("STALE_CALL", "callId")
            if (call.endedNotice && action != "hangup") throw PluginException("STALE_CALL", "ended")
            when (action) {
                "hangup" -> nativeHangUpVideoCall()
                "minimize" -> nativeMinimizeVideoCall()
                "expand" -> nativeExpandVideoCall()
                "message" -> nativeSendCallMessage(p.string("text").takeIf { it.isNotBlank() && !call.muted } ?: invalid("text"))
                "act" -> nativeSendCallAct(p.identifier("actId"), p.string("text"))
                "mute" -> nativeSetCallMuted(p.flag("muted"))
                "camera" -> nativeSetCallCameraRear(p.flag("rear"), p.optionalString("target").orEmpty())
                "screenshot" -> nativeSendCallScreenshot()
                "cover" -> nativeSetCallCovered(p.flag("covered"))
                "prop" -> nativeSendCallProp(
                    p.identifier("propId").takeIf { WxCallProps.byId(it) != null } ?: invalid("propId"),
                    p.number("count", 1).takeIf { it in 1..100 } ?: invalid("count"),
                )
                "alternate" -> nativeToggleCallXray()
                "generate" -> {
                    val chat = record.chats.firstOrNull { it.id == call.chatId } ?: notFound()
                    if (!record.timeSynced || videoCallBusyChatId.value != null ||
                        WechatPromptKit.latestUserMessages(chat).none { it.callId == call.callId }
                    ) throw PluginException("UNAVAILABLE", action)
                    nativeGenerateCallReply()
                }
                "stop" -> nativeCancelCallRound()
                else -> invalid("action")
            }
        }
    }
    return buildJsonObject { put("accepted", true); put("state", callSnapshot()) }
}

/** 容错版取对象字段（与 core/wechat 的 obj 同实现，别名避开与 capabilities 包的同名冲突）。 */
private fun JsonObject.tolerantObj(key: String): JsonObject = this[key] as? JsonObject ?: invalid(key)

private suspend fun WechatViewModel.liveCommand(ctx: PluginCallContext, p: JsonObject): JsonObject {
    if (ctx.serviceName == Services.WECHAT_CALL) return callCommand(ctx, p)
    if (ctx.serviceName != Services.WECHAT_CHAT || p.string("action") != "stop") invalid("action")
    if ((p.optionalString("sessionId") ?: ctx.sessionId) != sessionId.value) {
        throw PluginException("STALE_SESSION", "sessionId")
    }
    nativeCancelReply(p.identifier("chatId"))
    return buildJsonObject { put("accepted", true) }
}

@Composable
internal fun PhoneRuntimeEffects(phone: WechatViewModel, hub: PluginHub) {
    DisposableEffect(phone, hub) {
        val port = hub.liveModules.bind(Services.WECHAT_CALL) { ctx, p -> phone.liveCommand(ctx, p) }
        val chat = hub.liveModules.bind(Services.WECHAT_CHAT) { ctx, p -> phone.liveCommand(ctx, p) }
        onDispose { port.dispose(); chat.dispose() }
    }
    LaunchedEffect(phone, hub) {
        combine(phone.sessionId, phone.dialingChatId, phone.videoCall) { _, _, _ -> phone.callSnapshot() }
            .distinctUntilChanged().collect { state ->
                val id = phone.sessionId.value ?: return@collect
                if (phone.enabled.value) hub.postHostEvent(PluginPlatformConstants.Events.WECHAT_CALL_CHANGED, state, id)
            }
    }
}
