package app.tellev.feature.plugins

import android.widget.Toast
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import app.tellev.LocalPluginHub
import app.tellev.R
import app.tellev.core.plugin.PluginException
import app.tellev.core.plugin.builtin.LibraryChoices
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Discard old results as soon as a route or a grant changes. Native pickers can use the
 * original typed snapshot synchronously after the same checks, avoiding another disk scan. */
@Composable
internal fun <T> LibraryChoices<T>.visibleTo(
    actor: String, source: List<T>, chain: List<String> = emptyList(),
): List<T> {
    if (source.isEmpty()) return source
    val hub = LocalPluginHub.current ?: return source
    val profile by hub.profileStore.state.collectAsState()
    val grants by hub.permissionStore.state.collectAsState()
    val providers by hub.servicesSnapshot.collectAsState()
    val route = remember(hub, actor, chain, service, profile, grants, providers) {
        try {
            if (native(hub, actor, chain)) return@remember true to null
            false to hub.resolveProviderId(service, actor)
        } catch (_: PluginException) {
            false to null
        }
    }
    if (route.first) return source
    val context = LocalContext.current
    var rows by remember(hub, actor, source, chain, service, profile, grants, route) {
        mutableStateOf(emptyList<T>())
    }
    LaunchedEffect(hub, actor, source, chain, service, profile, grants, route) {
        try {
            rows = withContext(Dispatchers.Default) {
                select(hub, actor, source, chain = chain, selected = route.second)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            val name = serviceTitles[service]?.let { context.getString(it) } ?: service
            val message = if (route.second == null) R.string.plugins_provider_unavailable else R.string.plugins_runtime_error
            Toast.makeText(context, context.getString(message, name), Toast.LENGTH_SHORT).show()
        }
    }
    return rows
}
