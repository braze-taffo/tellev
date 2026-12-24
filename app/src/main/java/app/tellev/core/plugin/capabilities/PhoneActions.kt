package app.tellev.core.plugin.capabilities

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.TellevGraph
import app.tellev.core.plugin.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.builtin.LiveChatStateBridge
import app.tellev.core.wechat.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*

internal fun registerPhoneActions(
    manager: PluginManager,
    store: WechatStore,
    chat: LiveChatStateBridge,
    enabled: () -> Boolean,
    clientFor: (PluginCallContext) -> WechatComms,
) {
    manager.registerModule(
        Services.WECHAT_CALL, UiStrings.get(S.plugins_phone_calls), phoneActionPermissions,
        listOf(Services.LLM_GENERATE, Services.AUDIO_TTS, Services.MEDIA_GENERATE, Services.PROMPT_BUILD),
    )
    for ((service, name) in mapOf(
        Services.WECHAT_WALLET to UiStrings.get(S.plugins_phone_wallet),
        Services.WECHAT_RELATIONSHIP to UiStrings.get(S.plugins_phone_analysis),
        Services.WECHAT_PROXY to UiStrings.get(S.plugins_phone_proxy),
        Services.WECHAT_CHAT to UiStrings.get(S.plugins_phone_chat),
    )) {
        manager.registerModule(
            service, name, phoneActionPermissions,
            listOf(Services.LLM_GENERATE, Services.PROMPT_BUILD, Services.IMAGE_GENERATE, Services.MEDIA_GENERATE),
        ) { ctx, params ->
            val id = checkedSession(enabled(), chat.current().session?.id, ctx, params)
            val client = clientFor(ctx)
            val action = params.string("action")
            val page = PhonePresentation.forRequest(ctx, params)
            val refresh: suspend () -> Unit = page?.refresh ?: {}
            suspend fun finished(ok: Boolean, error: String? = null): JsonObject {
                if (!ok) {
                    page?.failure = error
                    throw PluginException("GENERATION_FAILED", action)
                }
                currentCoroutineContext().ensureActive()
                return buildJsonObject { put("ok", true); put("sessionId", id) }
            }
            suspend fun reply(chatId: String): JsonObject {
                val result = client.replyToChat(
                    id, chatId, windowOpen = { page?.visible?.invoke(chatId) ?: true },
                    mediaScope = page?.mediaScope, onMediaSettled = refresh,
                )
                finished(result.ok, result.error)
                return buildJsonObject { put("ok", true); put("sessionId", id); put("incomingCall", result.incomingCall) }
            }
            when (service) {
                Services.WECHAT_WALLET -> when (action) {
                    "initialize" -> client.initializeWallet(id).let { finished(it.ok, it.error) }
                    else -> walletCommand(store, id, params)
                }
                Services.WECHAT_RELATIONSHIP -> when (action) {
                    "read" -> {
                        val data = store.read(id)
                        buildJsonObject {
                            put("relationships", portable(data.asRecord().getValue("relationships")))
                            put("relLogs", portable(data.asRecord().getValue("relLogs")))
                        }
                    }
                    "preview" -> {
                        val preview = client.relationshipPreview(id, params.identifier("contactId"))
                        buildJsonObject {
                            if (preview != null) {
                                put("story", preview.story)
                                put("world", preview.world)
                                put("wechat", preview.wechat)
                            }
                        }
                    }
                    "clear" -> {
                        val target = params.identifier("contactId")
                        store.patch(id) { it.copy(relationships = it.relationships - target) }
                        finished(true)
                    }
                    "analyze" -> {
                        val target = params.identifier("contactId")
                        val trigger = params.optionalString("trigger") ?: WX_REL_TRIGGER_MANUAL
                        if (trigger !in setOf(WX_REL_TRIGGER_MANUAL, WX_REL_TRIGGER_AUTO)) invalid("trigger")
                        client.analyzeRelationship(id, target, trigger).let { finished(it.ok, it.error) }
                    }
                    "batch" -> {
                        val result = client.analyzeRelationshipsBatch(id, params.identifiers("contactIds"))
                        finished(result.ok, result.error)
                        buildJsonObject {
                            put("ok", true); put("succeeded", result.succeeded); put("failed", result.failed)
                        }
                    }
                    else -> invalid("action")
                }
                Services.WECHAT_PROXY -> {
                    if (action != "send") invalid("action")
                    val result = client.composeForMe(
                        id, params.identifier("chatId"), params.string("instruction"), page?.mediaScope, refresh,
                    )
                    finished(result.ok, result.error)
                    buildJsonObject {
                        put("ok", true)
                        put("sent", result.sent)
                        put("dropped", result.dropped.size)
                        put("reasons", JsonArray(result.dropped.map { JsonPrimitive(it.reason.name) }))
                    }
                }
                else -> when (action) {
                    "reply" -> reply(params.identifier("chatId"))
                    "moments.refresh", "interactions" -> {
                        val result = if (action == "moments.refresh") {
                            client.refreshMoments(id, false, page?.mediaScope, refresh)
                        } else client.generateMomentInteractions(id, page?.mediaScope, refresh)
                        finished(result.ok, result.error)
                        result.receipt()
                    }
                    "regenerate" -> {
                        val chatId = params.identifier("chatId")
                        val stale = params.identifiers("staleIds")
                        store.patch(id) { data ->
                            val messages = data.chat(chatId)?.messages ?: notFound()
                            if (!stale.all { key -> messages.any { it.id == key } }) conflict()
                            stale.fold(data) { next, key -> WechatReplyAssembler.deletedMessage(next, chatId, key) }
                        }
                        reply(chatId)
                    }
                    "stop" -> manager.hub.liveModules.perform(ctx, params)
                    "contacts.generate" -> {
                        val generated = client.generateContacts(id)
                        finished(generated.error == null)
                        buildJsonObject {
                            put("ok", true)
                            put("contacts", JsonArray(generated.contacts.map {
                                portable(JsonObject(it.asRecord().filterKeys { key -> !key.endsWith("Path", true) }))
                            }))
                        }
                    }
                    "message.media" -> finished(client.generateMedia(id, params.identifier("chatId"), params.identifier("messageId"), refresh) != null)
                    "moment.media" -> {
                        val postId = params.identifier("postId")
                        val imageId = params.identifier("imageId")
                        client.generateMomentMedia(id, postId, imageId, refresh)
                        finished(store.read(id).momentPost(postId)?.images?.any { it.id == imageId && it.status == WX_MEDIA_DONE } == true)
                    }
                    else -> invalid("action")
                }
            }
        }
    }
}

internal fun TellevGraph.checkedPhoneSession(ctx: PluginCallContext, p: JsonObject): String =
    checkedSession(wechatEnabledFlow.value, liveChatState.current().session?.id, ctx, p)

private fun checkedSession(enabled: Boolean, current: String?, ctx: PluginCallContext, p: JsonObject): String {
    if (!enabled) throw PluginException("DISABLED", "wechat")
    val id = current ?: throw PluginException("NO_SESSION", "sessionId")
    if (listOfNotNull(p.optionalString("sessionId"), ctx.sessionId).any { it != id }) {
        throw PluginException("STALE_SESSION", "sessionId")
    }
    return id
}

internal fun JsonObject.identifiers(key: String): List<String> {
    val values = this[key] as? JsonArray ?: invalid(key)
    return values.map { JsonObject(mapOf("id" to it)).identifier() }.distinct().ifEmpty { invalid(key) }
}

internal suspend fun walletCommand(store: WechatStore, id: String, p: JsonObject): JsonObject {
    val action = p.string("action")
    val transaction = when (action) {
        "read" -> null
        "redpacket", "transfer" -> WalletTransaction.Pay(
            p.identifier("chatId"), WechatWalletOps.centsOf(p.string("amount")) ?: invalid("amount"),
            p.optionalString("note").orEmpty(), if (action == "redpacket") WX_MSG_REDPACKET else WX_MSG_TRANSFER,
            p.optionalString("target").orEmpty(), p.number("count", 1).takeIf { it > 0 } ?: invalid("count"),
        )
        "edit" -> WalletTransaction.Edit(
            p.string("field").takeIf { it in setOf("balance", "debt", "assets") } ?: invalid("field"),
            WalletTransaction.parseBalance(p.string("amount")) ?: invalid("amount"),
        )
        "claim", "answer" -> WalletTransaction.Answer(
            p.identifier("chatId"), p.identifier("messageId"), if (action == "claim") WX_ACTION_CLAIMED
            else if (p.flag("accept")) WX_ACTION_ACCEPTED else WX_ACTION_RETURNED,
        )
        else -> invalid("action")
    }
    var applied = false
    val job = currentCoroutineContext()
    val data = if (transaction == null) store.read(id) else store.patch(id) { current ->
        if ("revision" in p) p.checkRevision(versionOf(current.asRecord()))
        val next = transaction.apply(current) { throw PluginException("PAYMENT_REJECTED", it) }
        if (next == current && transaction !is WalletTransaction.Edit) conflict()
        if (next.wallet == null && transaction is WalletTransaction.Edit) notFound()
        job.ensureActive()
        applied = true
        next
    }
    if (transaction != null && !applied) notFound()
    return buildJsonObject {
        put("ok", true)
        put("revision", versionOf(data.asRecord()))
        put("balanceCents", WechatWalletOps.balanceCents(data))
        put("wallet", portable(data.asRecord().getValue("wallet")))
    }
}
