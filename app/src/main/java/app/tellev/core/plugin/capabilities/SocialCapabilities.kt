package app.tellev.core.plugin.capabilities

import app.tellev.TellevGraph
import app.tellev.core.plugin.*
import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.wechat.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

internal const val WECHAT_ID = "tellev.wechat"
internal val phonePanelPermissions = setOf(WECHAT_READ, WECHAT_WRITE, CHAT_READ, CHARACTER_READ, STORAGE, UI_REGISTER, SERVICE_CALL)
internal fun nativeWechatAccessible(hub: PluginHub): Boolean =
    hub.resolveProviderId(Services.WECHAT_UI) == WECHAT_ID && hub.isPluginEnabled(WECHAT_ID) &&
        phonePanelPermissions.all { hub.permissionStore.isGranted(WECHAT_ID, it) }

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
        sharedMediaSettingsStore, pluginHub = pluginHub, actor = ctx.callerPluginId, upstream = ctx,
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
internal class PhoneDocuments(private val store: WechatStore) {
    // Stored data may be newer than the current runtime. RPC patches remain strict.
    private val persistedJson = Json(libraryJson) { ignoreUnknownKeys = true }
    private fun safe(value: JsonElement): JsonElement = when (value) {
        is JsonObject -> JsonObject(value.filterKeys { !it.endsWith("Path", true) }.mapValues { safe(it.value) })
        is JsonArray -> JsonArray(value.map(::safe))
        else -> value
    }

    // Media paths remain host-owned. Preserve them by entity id, never by array position.
    private fun edit(old: JsonElement?, patch: JsonElement): JsonElement = when (patch) {
        is JsonObject -> {
            val fields = (old as? JsonObject).orEmpty().toMutableMap()
            for ((key, value) in patch) {
                if (key.endsWith("Path", true) || key == "originalPath") invalid(key)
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
        val data = raw?.let { persistedJson.decodeFromJsonElement<WechatData>(it) } ?: WechatData()
        return response(id, WechatMomentsOps.withCommentNos(data))
    }

    private fun response(id: String, data: WechatData) = buildJsonObject {
        val record = data.asRecord()
        put("sessionId", id); put("revision", versionOf(record)); put("data", portable(safe(record)))
    }

    suspend fun update(id: String, p: JsonObject): JsonObject {
        val patch = p.obj("patch").checkedInput().only("contacts", "chats", "moments", "userInfo", "nowMillis",
            "momentsUnread", "momentsRefreshedAt", "sessionSettings")
        val task = currentCoroutineContext()
        var applied = false
        val saved = store.patch(id) { current ->
            val base = current.asRecord()
            p.checkRevision(versionOf(base))
            val next = edit(base, patch).jsonObject.readAs<WechatData>()
            if (next.nowMillis < 0 || next.momentsUnread < 0) invalid("phone")
            task.ensureActive()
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
        "read" -> Unit
        "update" -> add(WECHAT_WRITE)
        "settings.read" -> add(SETTINGS_MANAGE)
        "settings.update" -> { add(WECHAT_WRITE); add(SETTINGS_MANAGE) }
        "sync" -> { add(WECHAT_WRITE); add(CHAT_READ) }
        "reply", "moments.refresh", "contacts.generate" -> {
            addAll(listOf(WECHAT_WRITE, CHAT_READ, CHARACTER_READ, WORLDBOOK_READ, LLM_INVOKE, NETWORK))
        }
        "media.read" -> add(MEDIA)
        "avatar.set", "message.media", "moment.media" -> { add(WECHAT_WRITE); add(MEDIA) }
        else -> invalid("action")
    }
}

internal fun registerSocialCapabilities(graph: TellevGraph) {
    val phones = PhoneDocuments(graph.wechatStore)
    val media = PhoneMedia(graph.wechatStore, graph.dataStore.layout.root, graph.pluginHub)
    val edits = Mutex()
    val keys = setOf("contentTier", "worldBookCharLimit", "includeStoryContext", "storyContextFloors",
        "storyContextFilter", "storyContextFilterTags", "historyMessageLimit", "temperature", "maxTokens",
        "storyInjectMaxMessages", "storyInjectMaxMoments", "wxTheme", "avatarPromptFormat", "promptPresets",
        "promptSelection", "promptTiers")
    graph.pluginHub.registerHostCapability(Services.HOST_WECHAT, ::phonePermissions) { ctx, p ->
        val action = p.string("action")
        if (action.startsWith("settings.")) return@registerHostCapability edits.withLock {
            val settings = graph.wechatSettingsStore.loadStrict()
            val before = settings.asRecord()
            val result = if (action == "settings.update") {
                val patch = p.obj("patch").checkedInput().only(*keys.toTypedArray())
                p.checkRevision(versionOf(before))
                val updated = before.overlay(patch).readAs<WechatSettings>()
                if (updated.maxTokens !in 1..1_000_000 || updated.temperature !in 0.0..2.0 ||
                    updated.historyMessageLimit < 0 || updated.storyContextFloors < 0) invalid("settings")
                currentCoroutineContext().ensureActive()
                graph.wechatSettingsStore.save(updated)
                updated.asRecord()
            } else before
            buildJsonObject {
                put("revision", versionOf(result)); put("data", portable(JsonObject(result.filterKeys { it in keys })))
            }
        }
        val selected = graph.liveChatState.current().session?.id?.takeIf { it.isNotBlank() }
            ?: throw PluginException("NO_SESSION", "sessionId")
        val id = p.optionalString("sessionId") ?: ctx.sessionId ?: selected
        if (id != selected) throw PluginException("STALE_SESSION", "sessionId")
        if (action == "read") return@registerHostCapability phones.read(id)
        if (action == "media.read") return@registerHostCapability media.open(ctx.callerPluginId, id, p)
        if (!graph.wechatEnabledFlow.value) throw PluginException("DISABLED", "wechat")
        if (action == "update") return@registerHostCapability phones.update(id, p)
        if (action == "avatar.set") {
            media.setAvatar(ctx.callerPluginId, id, p)
            return@registerHostCapability phones.read(id)
        }
        val client = graph.phoneFor(ctx)
        val success = when (action) {
            "sync" -> client.syncWithStory(id, graph.dataStore.readChatSession(id).messages) != null
            "reply" -> client.replyToChat(id, p.identifier("chatId")).ok
            "moments.refresh" -> client.refreshMoments(id, countUnread = false).ok
            "contacts.generate" -> {
                val generated = client.generateContacts(id)
                if (generated.error != null) throw PluginException("GENERATION_FAILED", action)
                return@registerHostCapability buildJsonObject {
                    put("contacts", JsonArray(generated.contacts.map { portable(JsonObject(it.asRecord() - "avatarPath")) }))
                }
            }
            "message.media" -> {
                client.generateMedia(id, p.identifier("chatId"), p.identifier("messageId"))
                return@registerHostCapability phones.read(id)
            }
            "moment.media" -> {
                client.generateMomentMedia(id, p.identifier("postId"), p.identifier("imageId"))
                return@registerHostCapability phones.read(id)
            }
            else -> invalid("action")
        }
        if (!success) throw PluginException("GENERATION_FAILED", action)
        phones.read(id)
    }
}
