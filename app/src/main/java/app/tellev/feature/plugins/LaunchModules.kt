package app.tellev.feature.plugins

import android.content.Context
import app.tellev.R
import app.tellev.TellevGraph
import app.tellev.core.i18n.AppLocale
import app.tellev.core.guide.*
import app.tellev.core.plugin.*
import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.capabilities.*
import app.tellev.core.update.UpdateChecker
import app.tellev.core.update.UpdateInfo
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

internal const val PRESET_NOTICE = "notice/preset"
internal const val COMMUNITY_NOTICE = "notice/community"
internal const val WELCOME = "welcome"
internal val guideRoutes = GuideKind.entries.map { it.assetDir } + listOf(PRESET_NOTICE, COMMUNITY_NOTICE, WELCOME)

internal fun launchRoutes(result: JsonObject): List<String> {
    val items = result["items"] as? JsonArray ?: invalid("items")
    if (items.size > guideRoutes.size) invalid("items")
    return items.map { item ->
        (item as? JsonPrimitive)?.takeIf { it.isString && it.content in guideRoutes }?.content ?: invalid("items")
    }.distinct()
}

/** Only release objects fetched by this APK's own channel can reach the system installer. */
internal class ReleaseOffers {
    private val offers = linkedMapOf<String, UpdateInfo>()
    data class Request(val id: String, val info: UpdateInfo)
    val requested = MutableStateFlow<Request?>(null)

    @Synchronized
    fun record(latest: UpdateInfo?): JsonObject = buildJsonObject {
        put("available", latest != null)
        if (latest != null) {
            val key = UUID.randomUUID().toString()
            while (offers.size >= 12) offers.remove(offers.keys.first())
            offers[key] = latest
            put("offerId", key)
            put("version", latest.version)
            put("tagName", latest.tagName)
            put("releaseNotes", latest.releaseNotes.take(64 * 1024))
            put("publishedAt", latest.publishedAt)
            put("apkSize", latest.apkSize)
        }
    }

    @Synchronized
    fun resolve(id: String): UpdateInfo = offers[id] ?: throw PluginException("UNKNOWN_RELEASE", "offerId")

    fun accepted(result: JsonObject): UpdateInfo? =
        if (result.flag("available")) resolve(result.string("offerId")) else null

    fun present(id: String) {
        val request = Request(UUID.randomUUID().toString(), resolve(id))
        if (!requested.compareAndSet(null, request)) throw PluginException("BUSY", "update")
    }
}

internal fun appPermissions(p: JsonObject) = when (p.string("action")) {
    "startup" -> setOf(STORAGE, SETTINGS_READ)
    "guide.read" -> setOf(SETTINGS_READ)
    "update.check" -> setOf(NETWORK)
    "update.present" -> setOf(NETWORK, UI_REGISTER, SETTINGS_MANAGE)
    else -> invalid("action")
}

internal fun registerLaunchModules(graph: TellevGraph, context: Context) {
    val hub = graph.pluginHub
    val manager = graph.pluginManager
    fun service(name: String, label: Int, permissions: Set<PluginPermission>, action: String) {
        manager.registerModule(name, context.getString(label), permissions, listOf(Services.HOST_APP)) { ctx, _ ->
            hub.call(moduleId(name), Services.HOST_APP, buildJsonObject { put("action", action) },
                ctx.sessionId, ctx.callChain, ctx.callerChain, timeoutMs = ctx.timeoutMs)
        }
    }
    service(Services.APP_STARTUP, R.string.guide_title_onboarding, setOf(SETTINGS_READ), "startup")
    service(Services.APP_UPDATE_CHECK, R.string.setabout_auto_check, setOf(NETWORK), "update.check")
    manager.registerModule(
        Services.APP_GUIDE_UI, context.getString(R.string.setabout_guide_update),
        setOf(SETTINGS_READ, SETTINGS_WRITE, CLIPBOARD), listOf(Services.HOST_APP),
    )
    hub.registerHostCapability(Services.HOST_APP, ::appPermissions) { ctx, p ->
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val version = info.versionName ?: "0.0.0"
        when (p.string("action")) {
            "startup" -> withContext(Dispatchers.IO) {
                val prefs = graph.appPreferences
                val guide = decideStartupGuide(
                    version, prefs.updateGuideShownVersion, prefs.onboardingShown, info.firstInstallTime,
                    info.lastUpdateTime, hasUserData = { hasAnyUserData(graph.dataStore.layout) },
                )
                buildJsonObject {
                    put("currentVersion", version)
                    putJsonArray("items") {
                        when (guide) {
                            StartupGuide.Onboarding -> add(GuideKind.Onboarding.assetDir)
                            StartupGuide.UpdateGuide -> add(GuideKind.Update.assetDir)
                            null -> Unit
                        }
                        if (prefs.shouldShowPresetLimitUpgradeNotice(info.firstInstallTime, info.lastUpdateTime)) add(PRESET_NOTICE)
                        if (prefs.shouldShowQqGroupNotice()) add(COMMUNITY_NOTICE)
                    }
                }
            }
            "guide.read" -> withContext(Dispatchers.IO) {
                // The graph outlives activities. Resolve the app's current language on every read.
                val localized = AppLocale.wrap(context.applicationContext)
                val language = localized.resources.configuration.locales[0].toLanguageTag()
                val route = p.string("route")
                if (route == PRESET_NOTICE || route == COMMUNITY_NOTICE) {
                    val preset = route == PRESET_NOTICE
                    return@withContext buildJsonObject {
                        put("version", version)
                        put("route", route)
                        put("languageTag", language)
                        putJsonArray("pages") {
                            addJsonObject {
                                put("title", localized.getString(if (preset) R.string.nav_preset_limit_title else R.string.nav_qq_group_title))
                                put("summary", localized.getString(if (preset) R.string.nav_preset_limit_message else R.string.nav_qq_group_hint))
                                putJsonArray("where") {
                                    if (preset) add(localized.getString(R.string.nav_tab_settings))
                                    else add(localized.getString(R.string.nav_qq_group_name))
                                }
                                putJsonArray("steps") {
                                    if (!preset) add(localized.getString(R.string.nav_qq_group_number))
                                }
                            }
                        }
                    }
                }
                val kind = if (route == WELCOME) GuideKind.Onboarding
                    else GuideKind.entries.singleOrNull { it.assetDir == route } ?: invalid("route")
                val guide = loadGuide(localized.assets, kind, language) ?: notFound()
                buildJsonObject {
                    put("version", version)
                    put("route", route)
                    put("languageTag", language)
                    putJsonArray("pages") {
                        for (page in guide.pages) addJsonObject {
                            put("title", page.title); put("summary", page.summary)
                            put("where", JsonArray(page.where.map(::JsonPrimitive)))
                            put("steps", JsonArray(page.steps.map(::JsonPrimitive)))
                        }
                    }
                }
            }
            "update.check" -> {
                p.only("action")
                val latest = graph.updateChecker.fetchLatest(UpdateChecker.DEFAULT_MIRRORS)
                graph.appPreferences.lastUpdateCheckEpochMs = System.currentTimeMillis()
                graph.releases.record(latest?.takeIf { graph.updateChecker.isUpdateAvailable(version, it) })
            }
            "update.present" -> {
                p.only("action", "offerId")
                if (!hub.windows.foreground(ctx)) throw PluginException("FOREGROUND_REQUIRED", "update")
                graph.releases.present(p.string("offerId"))
                buildJsonObject { put("requested", true) }
            }
            else -> invalid("action")
        }
    }
}

internal suspend fun TellevGraph.checkForRelease(currentVersion: String, automatic: Boolean): UpdateInfo? {
    val service = Services.APP_UPDATE_CHECK
    val caller = PluginPermissionStore.HOST_SYSTEM_CALLER
    val provider = pluginHub.resolveProviderId(service, caller) ?: throw PluginServiceNotFoundException(service, caller)
    val result = pluginHub.call(
        caller, service, buildJsonObject {
            put("currentVersion", currentVersion)
            put("automatic", automatic)
        }, explicitProviderPluginId = provider, timeoutMs = 90_000L,
    ) as? JsonObject ?: invalid("result")
    if (provider != pluginHub.resolveProviderId(service, caller)) throw PluginServiceNotFoundException(service, caller)
    return releases.accepted(result)
}
