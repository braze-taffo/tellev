package app.tellev.core.plugin.capabilities

import app.tellev.core.model.PresetCategory
import app.tellev.core.storage.StDataStore
import app.tellev.core.wechat.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*

/** All writers use the store lock. Never return the secret, opaque provider body or imported preset JSON. */
internal class PhonePreferences(
    private val store: WechatSettingsStore,
    private val files: StDataStore,
    private val credentials: WechatApiCredentials,
) {
    private val keys = setOf(
        "contentTier", "worldBookCharLimit", "includeStoryContext", "storyContextFloors",
        "storyContextFilter", "storyContextFilterTags", "historyMessageLimit", "temperature", "maxTokens",
        "storyInjectMaxMessages", "storyInjectMaxMoments", "wxTheme", "avatarPromptFormat", "promptPresets",
        "promptSelection", "promptTiers", "presetMode", "topP", "mediaPromptFullCount", "mediaPromptFullEnabled",
        "groupHistoryMessageLimit", "momentsHistoryDays", "momentsHistoryHours", "momentsHistoryMaxPerChat",
        "peerGroupHistoryLimit", "peerGroupHistoryMaxChats", "peerGroupHistoryCharBudget", "peerGroupHistoryDays",
        "peerGroupHistoryHours", "groupMemberPrivateLimit", "groupMemberPrivateDays", "groupMemberPrivateHours",
        "storyInjectMaxGroupMessages", "storyInjectDays", "storyInjectHours", "relAutoMode", "relAutoFloors",
        "relChatLimit", "relGroupLimit", "relMomentsLimit", "relTemperature", "relMilestoneFullReplace",
        "relFilterMale", "autoHideReplyTimer", "callActions", "callTopicCards", "callDayNight", "callXray", "callDarkUi",
    )

    /** Probe by saved ID only. The chosen directory receives no key, endpoint or profile body. */
    suspend fun queryApi(p: JsonObject, client: WechatComms): JsonObject {
        p.checkedInput().only("action", "id", "revision")
        val settings = store.loadForEdit()
        if ("revision" in p) p.checkRevision(versionOf(settings.asRecord()))
        val id = p.identifier()
        val profile = settings.customApiProfiles.singleOrNull { it.id == id } ?: notFound()
        if (!WechatApiCredentials.validEndpoint(profile.baseUrl, profile.modelsPath, profile.chatPath)) invalid("endpoint")
        val config = client.customApiConfig(
            profile.baseUrl, credentials.load(id, profile.baseUrl), profile.model,
            profile.modelsPath, profile.chatPath, profile.extraBodyJson,
        )
        return buildJsonObject {
            when (p.string("action")) {
                "api.test" -> put("available", client.testCustomApi(config).available)
                "api.models" -> {
                    val models = client.fetchCustomModels(config).getOrNull()
                        ?: throw app.tellev.core.plugin.PluginException("UNAVAILABLE", "api.models")
                    put("models", portable(JsonArray(models.map(::JsonPrimitive))))
                }
                else -> invalid("action")
            }
        }
    }

    suspend fun call(p: JsonObject): JsonObject {
        val action = p.string("action")
        val settings = if (action in setOf("settings.read", "api.list", "preset.read")) store.loadForEdit() else store.edit(credentials) { old ->
            p.checkRevision(versionOf(old.asRecord()))
            val next = when (action) {
                "settings.update" -> update(old, p.obj("patch"))
                "preset.select" -> {
                    val id = p.identifier()
                    val raw = files.readPreset(PresetCategory.OpenAi, id)?.raw?.toString() ?: notFound()
                    if (WechatPromptKit.parseImportedPreset(id, raw, "openai-compatible") == null) invalid("preset")
                    val copy = if (old.presetModePresetName == id && old.presetModePresetJson.isNotBlank())
                        WechatPromptKit.carryOverPresetToggles(raw, old.presetModePresetJson) else raw
                    old.copy(presetModePresetName = id, presetModePresetJson = copy, presetModeLibraryMigrated = true)
                }
                "preset.toggle" -> old.copy(presetModePresetJson = WechatPromptKit.togglePresetPrompt(
                    old.presetModePresetJson, p.string("identifier"), p.flag("enabled"),
                ) ?: notFound())
                "api.select", "api.upsert", "api.remove" -> editApi(old, p)
                else -> invalid("action")
            }
            currentCoroutineContext().ensureActive()
            next
        }
        val raw = settings.asRecord()
        return buildJsonObject {
            put("revision", versionOf(raw))
            when (action.substringBefore('.')) {
                "api" -> {
                    put("mode", settings.apiMode)
                    put("activeId", settings.customActiveProfileId)
                    putJsonArray("profiles") {
                        for (profile in settings.customApiProfiles) addJsonObject {
                            put("id", profile.id); put("name", profile.name); put("model", profile.model)
                            if (WechatApiCredentials.validEndpoint(profile.baseUrl)) put("endpoint", profile.baseUrl)
                            if (WechatApiCredentials.validEndpoint(profile.baseUrl, profile.modelsPath, profile.chatPath)) {
                                put("modelsPath", profile.modelsPath.substringBefore('?').substringBefore('#'))
                                put("chatPath", profile.chatPath.substringBefore('?').substringBefore('#'))
                            }
                            if (profile.extraBodyJson.isNotBlank()) {
                                val extra = body(profile)
                                if (extra != null && portable(extra) == extra) put("extraBody", extra)
                                else put("protectedBody", true)
                            }
                        }
                    }
                }
                "preset" -> {
                    put("name", settings.presetModePresetName)
                    put("enabled", settings.presetMode)
                    putJsonArray("entries") {
                        WechatPromptKit.presetPromptEntries(settings.presetModePresetJson).forEach {
                            addJsonObject { put("identifier", it.identifier); put("name", it.name); put("enabled", it.enabled) }
                        }
                    }
                }
                else -> put("data", portable(JsonObject(raw.filterKeys { it in keys })))
            }
        }
    }

    private fun update(old: WechatSettings, patch: JsonObject): WechatSettings {
        patch.checkedInput().only(*keys.toTypedArray())
        val next = old.asRecord().overlay(patch).readAs<WechatSettings>()
        if (next.maxTokens !in 1..1_000_000 || next.temperature !in 0.0..2.0 ||
            next.topP?.let { it !in 0.0..1.0 } == true || next.relTemperature !in 0.0..2.0 ||
            next.relAutoMode !in setOf(WX_REL_AUTO_MANUAL, WX_REL_AUTO_FLOORS) || next.relAutoFloors < 1 ||
            next.callDayNight !in WX_CALL_DAYNIGHTS || next.callActions.orEmpty().map { it.id }.distinct().size != next.callActions.orEmpty().size ||
            (next.presetMode && next.presetModePresetJson.isBlank()) ||
            patch.values.filterIsInstance<JsonPrimitive>().any { !it.isString && (it.intOrNull ?: 0) < 0 }
        ) invalid("settings")
        return next
    }

    private fun body(profile: WxCustomApiProfile) =
        runCatching { Json.parseToJsonElement(profile.extraBodyJson) as? JsonObject }.getOrNull()

    private fun editApi(old: WechatSettings, p: JsonObject): WechatSettings {
        val items = old.customApiProfiles
        if (p.string("action") == "api.select" && p["mode"] == JsonPrimitive(WX_API_MAIN)) return old.copy(apiMode = WX_API_MAIN)
        val id = p.identifier()
        val existing = items.singleOrNull { it.id == id }
        val result = when (p.string("action")) {
            "api.select" -> if (existing == null) notFound() else old.copy(apiMode = WX_API_CUSTOM, customActiveProfileId = id)
            "api.remove" -> {
                if (existing == null) notFound()
                val retained = items.filterNot { it.id == id }
                old.copy(customApiProfiles = retained, customActiveProfileId = old.customActiveProfileId.takeUnless { it == id }.orEmpty())
            }
            else -> {
                p.only("action", "id", "revision", "name", "endpoint", "model", "modelsPath", "chatPath", "extraBody").checkedInput()
                val profile = existing ?: WxCustomApiProfile(id, p.string("name"))
                val endpoint = p.optionalString("endpoint")?.trim() ?: profile.baseUrl
                for (key in listOf("modelsPath", "chatPath")) {
                    if (p.optionalString(key)?.any { it == '?' || it == '#' } == true) invalid(key)
                }
                val bodyProtected = profile.extraBodyJson.isNotBlank() &&
                    body(profile)?.let { portable(it) != it } != false
                if (bodyProtected && ("extraBody" in p || endpoint != profile.baseUrl)) invalid("extraBody")
                if (endpoint != profile.baseUrl && listOf(profile.modelsPath, profile.chatPath).any { '?' in it }) invalid("endpoint")
                val edited = profile.copy(
                    name = p.optionalString("name") ?: profile.name,
                    baseUrl = endpoint,
                    extraBodyJson = when {
                        "extraBody" !in p -> profile.extraBodyJson
                        p["extraBody"] == JsonNull -> ""
                        else -> p.obj("extraBody").toString()
                    },
                    model = p.optionalString("model") ?: profile.model,
                    modelsPath = p.optionalString("modelsPath") ?: profile.modelsPath,
                    chatPath = p.optionalString("chatPath") ?: profile.chatPath,
                )
                if (edited.name.isBlank() || !WechatApiCredentials.validEndpoint(edited.baseUrl, edited.modelsPath, edited.chatPath)) invalid("endpoint")
                old.copy(customApiProfiles = if (existing == null) items + edited else items.map { if (it.id == id) edited else it })
            }
        }
        // Hang on to the downgrade mirror but never resurrect a deleted profile through legacy migration.
        val active = result.customApiProfiles.firstOrNull { it.id == result.customActiveProfileId }
            ?: result.customApiProfiles.firstOrNull()
        return result.copy(
            customActiveProfileId = active?.id.orEmpty(),
            customBaseUrl = active?.baseUrl.orEmpty(), customModel = active?.model.orEmpty(),
            customModelsPath = active?.modelsPath ?: "/v1/models",
            customChatPath = active?.chatPath ?: "/v1/chat/completions",
        )
    }
}
