package app.tellev.feature.plugins

import android.content.Context
import androidx.compose.runtime.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.tellev.LocalTellevGraph
import app.tellev.R
import app.tellev.TellevGraph
import app.tellev.core.plugin.*
import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

internal fun registerBusinessPages(graph: TellevGraph, context: Context) {
    val manager = graph.pluginManager
    registerLaunchModules(graph, context)
    app.tellev.feature.chat.registerChatPresentation(manager, context)
    fun page(service: String, title: Int, grants: Set<PluginPermission>, vararg optional: String) {
        manager.registerModule(service, context.getString(title), grants, optional.toList())
    }
    page(Services.CHARACTER_UI, R.string.nav_tab_characters, setOf(CHARACTER_READ, CHARACTER_WRITE, WORLDBOOK_READ),
        Services.CREATION_UI, Services.CHARACTER_LIST, Services.WORLDBOOK_LIST)
    page(Services.WORLDBOOK_UI, R.string.nav_tab_world, setOf(WORLDBOOK_READ, WORLDBOOK_WRITE),
        Services.CREATION_UI, Services.WORLDBOOK_LIST)
    page(Services.EXTENSIONS_UI, R.string.nav_tab_extensions, extensionGrants, Services.EXTENSIONS_MANAGE)
    page(Services.CHAT_PICKER_UI, R.string.chat_picker_layout_title,
        setOf(CHARACTER_READ, SETTINGS_READ, SETTINGS_WRITE, CHAT_WRITE), Services.CHAT_ENGINE, Services.CHARACTER_LIST)
    page(Services.WECHAT_BANNER_UI, R.string.plugins_phone_banner, setOf(WECHAT_READ, MEDIA))
    page(Services.WECHAT_INCOMING_UI, R.string.plugins_phone_incoming,
        app.tellev.core.plugin.capabilities.phoneActionPermissions, Services.WECHAT_CALL)
    page(Services.LOG_UI, R.string.setabout_run_log, setOf(SETTINGS_MANAGE))
    page(Services.MEDIA_LIBRARY_UI, R.string.wx_media_library_title,
        setOf(MEDIA, CHAT_READ, CHAT_WRITE, WECHAT_READ, WECHAT_WRITE, EVENTS), Services.MEDIA_LIBRARY)
    manager.registerModule(Services.APP_TABS, context.getString(R.string.plugins_slot_app_navigation), setOf(UI_REGISTER)) { _, p ->
        buildJsonObject { put("tabs", p["available"] as? JsonArray ?: JsonArray(emptyList())) }
    }
}

internal class ModuleNavigation(
    val stores: ModuleStores,
    val host: (String) -> Unit,
    val plugin: (String, String) -> Unit,
)

internal val LocalModuleNavigation = staticCompositionLocalOf<ModuleNavigation?> { null }

/** Reusable for pages inside another provider (chat picker, log viewer and both galleries). */
@Composable
internal fun EmbeddedModule(
    service: String,
    route: String,
    close: () -> Unit,
    dialog: Boolean = false,
    native: @Composable (actor: String) -> Unit,
) {
    val navigation = LocalModuleNavigation.current
    val hub = LocalTellevGraph.current.pluginHub
    val services by hub.servicesSnapshot.collectAsState()
    val profile by hub.profileStore.state.collectAsState()
    val grants by hub.permissionStore.state.collectAsState()
    val actor = remember(service, services, profile, grants) { hub.resolveProviderId(service) }
    val content = @Composable {
        ModulePage(
            service, route, navigation?.stores ?: rememberModuleStores(), close, navigation?.host ?: { close() },
            navigation?.plugin ?: { _, _ -> close() },
        ) { if (actor != null) native(actor) }
    }
    if (dialog && (actor == null || !hub.nativeCheck(actor))) {
        Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) { content() }
    } else content()
}

internal data class AppTab(val route: String, val label: String? = null, val provider: String? = null)

/** Standard destinations and optional pages owned by the provider. Preserve a path to recovery. */
internal fun parseTabs(value: JsonObject, available: List<String>, provider: String, hasUi: Boolean): List<AppTab> {
    val tabs = value["tabs"] as? JsonArray ?: return emptyList()
    val rows = tabs.mapNotNull { item ->
        val row = item as? JsonObject
        val route = ((row?.get("route") ?: item) as? JsonPrimitive)?.contentOrNull
        val label = (row?.get("label") as? JsonPrimitive)?.contentOrNull?.trim()?.take(24)?.takeIf { it.isNotEmpty() }
        val page = (row?.get("page") as? JsonPrimitive)?.contentOrNull
        when {
            route != null && route in available -> AppTab(route, label)
            hasUi && label != null && page != null && page.matches(Regex("[A-Za-z0-9_-]{1,40}(/[A-Za-z0-9_-]{1,40}){0,5}([.]html)?")) ->
                AppTab(page, label, provider)
            else -> null
        }
    }.distinctBy { it.provider to it.route }.take(7)
    if (rows.isEmpty()) return emptyList()
    return if (rows.any { it.provider == null && it.route == "extensions" }) rows
    else rows.take(6) + AppTab("plugins")
}

@Composable
internal fun rememberAppTabs(available: List<String>): List<AppTab> {
    val graph = LocalTellevGraph.current
    val hub = graph.pluginHub
    val services by hub.servicesSnapshot.collectAsState()
    val profile by hub.profileStore.state.collectAsState()
    val grants by hub.permissionStore.state.collectAsState()
    val fallback = available.map { AppTab(it) }
    val selected = remember(hub, services, profile, grants) { hub.resolveProviderId(Services.APP_TABS) }
    val tabs = remember(selected, profile, grants, available) { mutableStateOf(fallback) }
    LaunchedEffect(tabs) {
        val provider = selected ?: return@LaunchedEffect
        try {
            val result = hub.call(PluginPermissionStore.HOST_SYSTEM_CALLER, Services.APP_TABS, buildJsonObject {
                put("available", JsonArray(available.map(::JsonPrimitive)))
            }) as? JsonObject ?: return@LaunchedEffect
            val manifest = graph.pluginManager.getPluginManifest(provider)
            val selected = parseTabs(result, available, provider, !manifest?.ui.isNullOrBlank())
            if (selected.isNotEmpty()) tabs.value = selected
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: PluginException) {
            // A broken navigation service must not trap users outside plugin management.
        }
    }
    return tabs.value
}

/** Both JS and native navigation pass through the same destinations. No external URI, query or deep link. */
private val fixedHostRoutes = setOf(
    "chat", "characters", "world", "extensions", "plugins", "settings", "wechat", "recovery",
    "characters/create", "characters/list", "world/list", "creation/home", "creation/editor",
    "settings/providers", "settings/imagegen", "settings/tts", "guide/onboarding", "guide/update",
    "wechat/wallet", "wechat/media", "chat/picker/layout",
)
internal fun allowedHostRoute(value: String): Boolean {
    if (value in fixedHostRoutes) return true
    if (value.length !in 1..540) return false
    val fields = value.split('/')
    fun id(s: String) = s.length in 1..240 && s.isNotBlank() && s != "." && s != ".." &&
        s.none { it.isISOControl() || it in "\\?#%:" }
    return when (fields.size) {
        3 -> fields.take(2).joinToString("/") in setOf("characters/detail", "world/book") && id(fields[2])
        4 -> fields.take(3).joinToString("/") in setOf(
            "creation/edit/character", "creation/edit/world", "creation/from-character/world",
        ) && id(fields[3])
        5 -> fields[0] == "world" && fields[1] == "book" && fields[3] == "entry" && id(fields[2]) && id(fields[4])
        else -> false
    }
}
