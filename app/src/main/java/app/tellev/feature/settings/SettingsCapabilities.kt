package app.tellev.feature.settings

import android.content.Context
import app.tellev.TellevGraph
import app.tellev.core.i18n.AppLocale
import app.tellev.core.plugin.PluginException
import app.tellev.core.plugin.PluginPermission
import app.tellev.core.plugin.PluginPermission.*
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Authorize actions, never a payload-supplied role, plugin ID, file path or provider selector. */
internal object SettingsActions {
    const val SERVICE = "host.settings"

    fun permissions(p: JsonObject): Set<PluginPermission> = buildSet {
        add(STORAGE)
        when (p.action()) {
            "appearance.read" -> add(SETTINGS_READ)
            "appearance.write" -> add(SETTINGS_WRITE)
            "app.read", "app.update" -> {
                add(SETTINGS_MANAGE)
                if (p["key"] == JsonPrimitive("autoUpdateCheckEnabled")) add(NETWORK)
            }
            "provider.list", "provider.select", "provider.delete" -> add(PROVIDER_MANAGE)
            "provider.create", "provider.update" -> {
                add(PROVIDER_MANAGE)
                if ("baseUrl" in p) add(NETWORK)
            }
            // The selected native directory or host.network checks the full network grant chain.
            "provider.test", "provider.models" -> add(PROVIDER_MANAGE)
            "picker.read" -> { add(SETTINGS_READ); add(CHARACTER_READ) }
            "picker.update" -> { add(SETTINGS_WRITE); add(CHARACTER_READ) }
            "logs.read", "logs.clear" -> add(SETTINGS_MANAGE)
            "media.profile.read" -> {
                add(MEDIA_MANAGE)
                if (p["includeEndpoint"] == JsonPrimitive(true)) add(PROVIDER_MANAGE)
            }
            "media.profile.create", "media.profile.update", "media.profile.duplicate", "media.profile.rename",
            "media.profile.select", "media.profile.delete", "media.profile.connect" -> {
                add(MEDIA_MANAGE); add(MEDIA); add(NETWORK)
                if ("endpoint" in p || p.action() == "media.profile.connect") add(PROVIDER_MANAGE)
            }
            "media.read" -> add(MEDIA_MANAGE)
            "media.update" -> {
                // Saving can resume generation on the most recent message.
                add(MEDIA_MANAGE)
                add(MEDIA)
                add(NETWORK)
            }
            "preset.list" -> add(PRESET_READ)
            "preset.select", "preset.update" -> { add(PRESET_READ); add(PRESET_WRITE) }
            "persona.list", "persona.create", "persona.update", "persona.delete" -> add(PERSONA_MANAGE)
            else -> invalidSettings()
        }
    }
}

internal fun invalidSettings(): Nothing = throw PluginException("INVALID_PARAMS", SettingsActions.SERVICE)
internal fun settingsNotFound(): Nothing = throw PluginException("NOT_FOUND", SettingsActions.SERVICE)

internal fun JsonObject.action() = textField("action", 48)

internal fun JsonObject.only(vararg fields: String) {
    if (keys.any { it != "action" && it !in fields }) invalidSettings()
}

internal fun JsonObject.field(name: String): JsonPrimitive = this[name] as? JsonPrimitive ?: invalidSettings()

internal fun JsonObject.textField(name: String, limit: Int = 256, allowEmpty: Boolean = false): String {
    val value = field(name)
    if (!value.isString || value.content.length > limit || (!allowEmpty && value.content.isBlank())) invalidSettings()
    return value.content
}

internal fun JsonObject.boolField(name: String = "value"): Boolean =
    field(name).takeUnless { it.isString }?.booleanOrNull ?: invalidSettings()

internal fun JsonObject.intField(range: IntRange): Int =
    field("value").takeUnless { it.isString }?.intOrNull?.takeIf { it in range } ?: invalidSettings()

internal fun settingsOk() = buildJsonObject { put("ok", true) }

/** Adapter exceptions may contain URLs, request headers, file paths or quoted credential data. */
internal suspend fun safeSettingsOperation(block: suspend () -> JsonObject): JsonObject = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: PluginException) {
    throw PluginException(failure.code, SettingsActions.SERVICE)
} catch (_: Exception) {
    throw PluginException("SETTINGS_FAILED", SettingsActions.SERVICE)
}

internal fun registerSettingsCapabilities(graph: TellevGraph, context: Context) {
    registerMediaDirectory(graph.pluginManager, graph.providerRegistry, graph.sharedMediaSettingsStore, graph.secretStore)
    val appearance = settingsPlugin(graph)
    val providers = ProviderCapabilities(graph.providerRegistry, graph.secretStore, graph.pluginHub)
    val data = SettingsDataCapabilities(graph.dataStore, graph.secretStore, graph.sharedMediaSettingsStore) {
        graph.mediaSettingsChanges.emit(it)
        graph.pluginHub.postConfigChange(SettingsPlugin.ID, "media")
    }
    graph.pluginHub.registerHostCapability(
        SettingsActions.SERVICE,
        permissions = SettingsActions::permissions,
    ) { call, p ->
        safeSettingsOperation {
            // Recheck in the critical section after waiting for another editor.
            val checkAccess = {
                for (permission in SettingsActions.permissions(p) + SERVICE_CALL) {
                    graph.pluginHub.permissionStore.requireCallChainPermission(
                        call.callerPluginId, call.callerChain, permission,
                    )
                }
            }
            when (val action = p.action()) {
                "appearance.read" -> {
                    p.only()
                    appearance.readAppearance()
                }
                "appearance.write" -> {
                    p.only("key", "value")
                    appearance.writeAppearance(p)
                }
                "picker.read", "picker.update" -> {
                    checkAccess()
                    graph.pickerPreferences(p)
                }
                "logs.read", "logs.clear" -> {
                    checkAccess()
                    logStatistics(p)
                }
                "app.read" -> {
                    p.only()
                    buildJsonObject {
                        put("languageTag", graph.appPreferences.languageTag)
                        put("wechatEnabled", graph.appPreferences.wechatEnabled)
                        put("autoUpdateCheckEnabled", graph.appPreferences.autoUpdateCheckEnabled)
                        put("versionName", context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty())
                    }
                }
                "app.update" -> {
                    p.only("key", "value")
                    checkAccess()
                    when (p.textField("key")) {
                        "languageTag" -> {
                            val value = p.textField("value", 20, allowEmpty = true)
                            if (value != AppLocale.SYSTEM && AppLocale.SUPPORTED.none { it.first == value }) invalidSettings()
                            graph.appPreferences.languageTag = value
                        }
                        "wechatEnabled" -> graph.setWechatEnabled(p.boolField())
                        "autoUpdateCheckEnabled" -> graph.appPreferences.autoUpdateCheckEnabled = p.boolField()
                        else -> invalidSettings()
                    }
                    graph.pluginHub.postConfigChange(SettingsPlugin.ID, p.textField("key"))
                    buildJsonObject {
                        put("ok", true)
                        put("restartRequired", p["key"] == JsonPrimitive("languageTag"))
                    }
                }
                else -> if (action.startsWith("provider.")) {
                    providers.call(p, call, checkAccess)
                } else {
                    data.call(p, MediaDirectory(graph.pluginHub, call.callerPluginId, call.callerChain, call), checkAccess)
                }
            }
        }
    }
}
