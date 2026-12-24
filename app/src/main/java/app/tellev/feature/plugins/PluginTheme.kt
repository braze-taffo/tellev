package app.tellev.feature.plugins

import androidx.compose.runtime.*
import app.tellev.TellevGraph
import app.tellev.core.plugin.PluginException
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginPermissionStore
import app.tellev.core.plugin.PluginPlatformConstants.Services.THEME_CURRENT
import app.tellev.ui.theme.ThemeAccent
import app.tellev.ui.theme.ThemeMode
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

internal data class DisplayTheme(val mode: ThemeMode, val accent: ThemeAccent)

/** A theme controls the display only. It cannot change the user's saved appearance by returning values. */
internal suspend fun resolveDisplayTheme(hub: PluginHub, selected: String, saved: DisplayTheme): DisplayTheme {
    if (hub.resolveProviderId(THEME_CURRENT) != selected) throw PluginException("SERVICE_NOT_FOUND", THEME_CURRENT)
    val response = hub.call(
        PluginPermissionStore.HOST_SYSTEM_CALLER, THEME_CURRENT,
        buildJsonObject { put("mode", saved.mode.name); put("accent", saved.accent.name) },
        timeoutMs = 5_000L, explicitProviderPluginId = selected,
    ) as? JsonObject ?: throw PluginException("INVALID_RESULT", THEME_CURRENT)
    fun value(key: String) = (response[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    val mode = ThemeMode.entries.firstOrNull { it.name == value("mode") } ?: saved.mode
    val accent = ThemeAccent.entries.firstOrNull { it.name == value("accent") } ?: saved.accent
    return DisplayTheme(mode, accent)
}

@Composable
internal fun rememberDisplayTheme(graph: TellevGraph): DisplayTheme {
    val mode by graph.themeModeFlow.collectAsState()
    val accent by graph.themeAccentFlow.collectAsState()
    val saved = DisplayTheme(mode, accent)
    val ready by graph.pluginManager.permissionReview.ready.collectAsState()
    val recovery by graph.pluginManager.recoveryRequired.collectAsState()
    if (!ready || recovery) return saved
    val hub = graph.pluginHub
    val grants by hub.permissionStore.state.collectAsState()
    val services by hub.servicesSnapshot.collectAsState()
    val profile by hub.profileStore.state.collectAsState()
    val selected = remember(hub, grants, services, profile) { hub.resolveProviderId(THEME_CURRENT) } ?: return saved
    if (hub.nativeCheck(selected)) return saved
    var display by remember(hub, selected, saved, profile) { mutableStateOf(saved) }
    LaunchedEffect(hub, selected, saved, profile) {
        display = try {
            resolveDisplayTheme(hub, selected, saved)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Keep the management and recovery screens readable if this optional service fails.
            saved
        }
    }
    return display
}
