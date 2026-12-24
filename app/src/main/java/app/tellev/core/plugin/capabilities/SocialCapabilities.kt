package app.tellev.core.plugin.capabilities

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.TellevGraph
import app.tellev.core.plugin.*
import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.wechat.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*

internal val phoneActionPermissions = setOf(
    WECHAT_READ, WECHAT_WRITE, CHAT_READ, CHARACTER_READ, WORLDBOOK_READ, PRESET_READ, PROMPT_MODIFY, NETWORK, LLM_INVOKE, MEDIA,
)
internal const val WECHAT_ID = "tellev.wechat"
internal val phonePanelPermissions = setOf(WECHAT_READ, WECHAT_WRITE, CHAT_READ, CHARACTER_READ, STORAGE, UI_REGISTER, SERVICE_CALL)
internal fun selectedPhone(hub: PluginHub): String? =
    hub.resolveProviderId(Services.WECHAT_UI)?.takeIf { id ->
        hub.isPluginEnabled(id) && phonePanelPermissions.all { hub.permissionStore.isGranted(id, it) }
    }

/** Story injection follows the selected phone, including a JS page with the same user grants. */
internal fun canShareWechatStory(hub: PluginHub): Boolean {
    val provider = hub.resolveProviderId(Services.WECHAT_UI) ?: return false
    return hub.isPluginEnabled(provider) &&
        listOf(WECHAT_READ, CHAT_READ, PROMPT_MODIFY, SERVICE_CALL).all { hub.permissionStore.isGranted(provider, it) }
}

internal fun TellevGraph.phoneFor(ctx: PluginCallContext): WechatComms {
    val ids = (ctx.callerChain + ctx.callerPluginId).distinct()
    return WechatComms(
        dataStore, providerRegistry, secretStore, wechatSettingsStore, wechatStore, sharedMediaRunner,
        sharedMediaSettingsStore, promptEngine = promptEngine, pluginHub = pluginHub, actor = ctx.callerPluginId, upstream = ctx,
        enabled = {
            wechatEnabledFlow.value && ids.all { id ->
                pluginHub.isPluginEnabled(id) && listOf(WECHAT_READ, WECHAT_WRITE, SERVICE_CALL).all {
                    pluginHub.permissionStore.isGranted(id, it)
                }
            }
        },
    )
}

/** The conversation owns the phone. Replacements can edit it without activating the native UI. */
internal class PhoneDocuments(
    private val store: WechatStore,
    private val checkActive: (String) -> Unit = {},
) {
    // Stored data may be newer than the current runtime. RPC patches remain strict.
    private fun isPath(key: String) = key.endsWith("Path", true) || key.endsWith("Paths", true)
    private fun safe(value: JsonElement): JsonElement = when (value) {
        is JsonObject -> JsonObject(value.filterKeys { !isPath(it) }.mapValues { safe(it.value) })
        is JsonArray -> JsonArray(value.map(::safe))
        else -> value
    }

    // Media paths remain host-owned. Preserve them by entity id, never by array position.
    private fun edit(old: JsonElement?, patch: JsonElement): JsonElement = when (patch) {
        is JsonObject -> {
            val fields = (old as? JsonObject).orEmpty().toMutableMap()
            for ((key, value) in patch) {
                if (isPath(key)) invalid(key)
                if (key == "id" || key.endsWith("Id")) {
                    if (value is JsonPrimitive && value.isString && value.content.isNotBlank()) patch.identifier(key)
                }
                fields[key] = edit(fields[key], value)
            }
            JsonObject(fields)
        }
        is JsonArray -> {
            val byId = (old as? JsonArray).orEmpty().filterIsInstance<JsonObject>().mapNotNull { item ->
                item["id"]?.let { it to item }
            }.toMap()
            val ids = mutableSetOf<JsonElement>()
            JsonArray(patch.map { item ->
                val id = (item as? JsonObject)?.get("id")
                if (id != null && !ids.add(id)) invalid("id")
                edit(id?.let(byId::get), item)
            })
        }
        else -> patch
    }

    suspend fun read(id: String): JsonObject {
        val raw = store.readRaw(id)
        if (raw == null && store.exists(id)) throw PluginException("UNREADABLE", "phone")
        // The revision must describe the same normalized legacy data that patch() will see.
        return response(id, raw?.let(store::decodeDocument) ?: WechatData())
    }

    private fun response(id: String, data: WechatData) = buildJsonObject {
        val record = data.asRecord()
        put("callFrames", buildJsonObject {
            data.videoCalls.forEach { call -> put(call.id, call.framePaths.size.coerceAtLeast(if (call.lastFramePath.isBlank()) 0 else 1)) }
        })
        put("sessionId", id); put("revision", versionOf(record)); put("data", portable(safe(record)))
    }

    suspend fun update(id: String, p: JsonObject): JsonObject {
        val patch = p.obj("patch").checkedInput().only("contacts", "chats", "moments", "userInfo", "nowMillis",
            "momentsUnread", "momentsRefreshedAt", "sessionSettings", "wallet", "relationships", "relLogs",
            "videoCalls", "pendingVideoCall", "storyImports", "personaSourceId")
        val task = currentCoroutineContext()
        var applied = false
        val saved = store.patch(id) { current ->
            val base = current.asRecord()
            p.checkRevision(versionOf(base))
            val merged = edit(base, patch).jsonObject
            // Relationship maps support explicit removals without rewriting unrelated contacts.
            val result = if ("relationships" in patch) JsonObject(merged + ("relationships" to
                JsonObject(merged.obj("relationships").filterValues { it != JsonNull }))) else merged
            val next = result.readAs<WechatData>()
            validatePhoneEdit(current, next)
            task.ensureActive()
            checkActive(id)
            applied = true
            next
        }
        if (!applied) notFound()
        return response(id, saved)
    }
}

internal fun phonePermissions(p: JsonObject) = buildSet {
    add(WECHAT_READ)
    when (p.string("action")) {
        // call.apply rechecks the permissions and immutable payload of the original active request.
        "read", "call.apply" -> Unit
        "archive", "reconcile" -> { add(WECHAT_WRITE); add(CHAT_READ); add(STORAGE) }
        "update" -> add(WECHAT_WRITE)
        "contacts.previous" -> add(CHAT_READ)
        "contacts.inherit" -> addAll(listOf(CHAT_READ, WECHAT_WRITE, MEDIA))
        "contacts.merge" -> {
            add(WECHAT_WRITE)
            if (p.string("mode") == "REPLACE_ALL") add(MEDIA)
        }
        "api.test", "api.models" -> addAll(listOf(SETTINGS_MANAGE, PROVIDER_MANAGE))
        "api.list", "api.upsert", "api.remove", "api.select" -> {
            addAll(listOf(SETTINGS_MANAGE, PROVIDER_MANAGE))
            if (p.string("action") != "api.list") addAll(listOf(WECHAT_WRITE, NETWORK, SECRETS_MANAGE))
        }
        "preset.read", "preset.select", "preset.toggle" -> {
            addAll(listOf(SETTINGS_MANAGE, PRESET_READ))
            if (p.string("action") != "preset.read") add(WECHAT_WRITE)
        }
        "settings.read" -> add(SETTINGS_MANAGE)
        "settings.update" -> {
            add(WECHAT_WRITE); add(SETTINGS_MANAGE)
            if ("presetMode" in p.obj("patch")) add(PRESET_READ)
        }
        "sync" -> { add(WECHAT_WRITE); add(CHAT_READ) }
        "reply", "moments.refresh", "contacts.generate" -> {
            addAll(listOf(WECHAT_WRITE, CHAT_READ, CHARACTER_READ, WORLDBOOK_READ, LLM_INVOKE))
        }
        "media.read" -> add(MEDIA)
        "avatar.set", "avatar.save", "background.set", "background.clear", "call.frame", "media.attach", "message.media", "moment.media" -> { add(WECHAT_WRITE); add(MEDIA) }
        else -> invalid("action")
    }
}

internal fun registerSocialCapabilities(graph: TellevGraph) {
    fun current(id: String) = graph.wechatEnabledFlow.value && graph.liveChatState.current().session?.id == id
    fun checkActive(id: String) {
        if (!current(id)) throw PluginException("STALE_SESSION", "sessionId")
    }
    val phones = PhoneDocuments(graph.wechatStore, ::checkActive)
    val contacts = PhoneContacts(graph.dataStore, graph.wechatStore, ::current)
    val media = PhoneMedia(graph.wechatStore, graph.dataStore.layout.root, graph.pluginHub, ::checkActive)
    graph.wechatStore.onCommit = graph.pluginHub::postPhoneCommit
    registerPhoneClock(graph)
    registerPhoneAvatar(graph)
    graph.pluginManager.registerModule(
        Services.WECHAT_STORY, UiStrings.get(S.plugins_phone_story), setOf(WECHAT_READ, CHAT_READ, PROMPT_MODIFY),
    ) { ctx, p ->
        val id = ctx.sessionId ?: throw PluginException("NO_SESSION", "sessionId")
        if (graph.liveChatState.current().session?.id != id) throw PluginException("STALE_SESSION", "sessionId")
        val book = graph.wechatStoryBridge.storyWorldBook(id, p["imageRules"] == JsonPrimitive(true))
        buildJsonObject { if (book != null) put("book", portable(book.asRecord())) }
    }
    val preferences = PhonePreferences(graph.wechatSettingsStore, graph.dataStore, WechatApiCredentials(graph.secretStore))
    graph.pluginHub.registerHostCapability(Services.HOST_WECHAT, ::phonePermissions) { ctx, p ->
        val action = p.string("action")
        if (action == "api.test" || action == "api.models") {
            return@registerHostCapability preferences.queryApi(p, graph.phoneFor(ctx))
        }
        if (action.substringBefore('.') in setOf("settings", "api", "preset")) {
            return@registerHostCapability preferences.call(p)
        }
        if (action == "reconcile") return@registerHostCapability reconcilePhones(graph.dataStore, graph.wechatStore)
        if (action == "archive") {
            return@registerHostCapability archivePhone(graph.dataStore, graph.wechatStore, p.identifier("sessionId"))
        }
        val selected = graph.liveChatState.current().session?.id?.takeIf { it.isNotBlank() }
            ?: throw PluginException("NO_SESSION", "sessionId")
        val id = p.optionalString("sessionId") ?: ctx.sessionId ?: selected
        if (id != selected || ctx.sessionId != null && ctx.sessionId != id) {
            throw PluginException("STALE_SESSION", "sessionId")
        }
        if (action == "read") return@registerHostCapability phones.read(id)
        if (action == "media.read") return@registerHostCapability media.open(ctx.callerPluginId, id, p)
        if (!graph.wechatEnabledFlow.value) throw PluginException("DISABLED", "wechat")
        if (action == "call.apply") {
            return@registerHostCapability graph.pluginHub.liveModules.applyCall(
                ctx, id, p.identifier("callToken"), "autoReply" in p && p.flag("autoReply"),
            )
        }
        if (action in setOf("contacts.previous", "contacts.inherit", "contacts.merge")) {
            return@registerHostCapability contacts.call(id, p)
        }
        if (action == "update") return@registerHostCapability phones.update(id, p)
        if (action in setOf("avatar.set", "avatar.save", "background.set", "background.clear", "call.frame", "media.attach")) {
            media.attach(ctx.callerPluginId, id, p)
            return@registerHostCapability phones.read(id)
        }
        if (action == "sync") {
            val session = graph.dataStore.readChatSession(id)
            if (graph.phoneFor(ctx).syncWithStory(id, session.messages) == null) throw PluginException("SYNC_FAILED", id)
        } else {
            val result = graph.pluginHub.call(
                ctx.callerPluginId, Services.WECHAT_CHAT, p, id, ctx.callChain, ctx.callerChain,
                timeoutMs = ctx.timeoutMs,
            ) as? JsonObject ?: throw PluginException("INVALID_RESPONSE", action)
            if (action == "contacts.generate" && result["contacts"] is JsonArray) return@registerHostCapability result
            if (result["ok"] != JsonPrimitive(true) && result["accepted"] != JsonPrimitive(true)) {
                throw PluginException("GENERATION_FAILED", action)
            }
        }
        phones.read(id)
    }
}
