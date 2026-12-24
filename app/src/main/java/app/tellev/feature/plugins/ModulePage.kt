package app.tellev.feature.plugins

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import app.tellev.LocalTellevGraph
import app.tellev.R
import app.tellev.core.plugin.PluginPermission
import app.tellev.core.plugin.PluginPlatformConstants.Services
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One owner per selected native provider, shared by the module's subpages across navigation. */
internal class ModuleStores : ViewModel() {
    private val owners = mutableMapOf<String, ViewModelStoreOwner>()

    fun owner(id: String) = owners.getOrPut(id) {
        object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }
    }

    fun retain(active: Set<String>) {
        (owners.keys - active).forEach { owners.remove(it)?.viewModelStore?.clear() }
    }

    override fun onCleared() = retain(emptySet())
}

/** Keep observing providers even if the user disables one from outside its own page. */
@Composable
internal fun rememberModuleStores(): ModuleStores {
    val stores = viewModel<ModuleStores>()
    val hub = LocalTellevGraph.current.pluginHub
    val services by hub.servicesSnapshot.collectAsState()
    val profile by hub.profileStore.state.collectAsState()
    val grants by hub.permissionStore.state.collectAsState()
    LaunchedEffect(services, profile, grants) {
        stores.retain(app.tellev.core.plugin.PluginHub.PAGE_SERVICES.mapNotNull {
            hub.resolveProviderId(it)
        }.map { id -> "$id:${profile.activeProfileId}:${grants[id]?.granted}" }.toSet())
    }
    return stores
}

@Composable
internal fun ModulePage(
    service: String,
    route: String,
    stores: ModuleStores,
    onClose: () -> Unit,
    onHost: (String) -> Unit,
    onPlugin: (String, String) -> Unit,
    sourceId: String? = null,
    arguments: Map<String, String> = emptyMap(),
    native: @Composable (ViewModelStoreOwner) -> Unit,
) {
    val graph = LocalTellevGraph.current
    val hub = graph.pluginHub
    val services by hub.servicesSnapshot.collectAsState()
    val profile by hub.profileStore.state.collectAsState()
    val grants by hub.permissionStore.state.collectAsState()
    val id = remember(services, profile, grants, service) { hub.resolveProviderId(service) }
    val manifest = id?.let(graph.pluginManager::getPluginManifest)
    val creation = service == Services.CREATION_UI
    val sourcePermission = if (route == "creation/edit/world") PluginPermission.WORLDBOOK_READ else PluginPermission.CHARACTER_READ
    val permissions = grants[id]?.granted.orEmpty()
    val canPassSource = (sourceId == null || sourcePermission in permissions) && arguments.keys.all {
        when (it) {
            "characterId" -> PluginPermission.CHARACTER_READ in permissions
            "bookId", "entryId" -> PluginPermission.WORLDBOOK_READ in permissions
            "chatId", "callId" -> PluginPermission.WECHAT_READ in permissions
            else -> false
        }
    }
    when {
        id == null || manifest == null || !canPassSource -> Box(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                val label = stringResource(when {
                    creation -> R.string.plugins_creation_name
                    service == Services.APP_GUIDE_UI -> if (route == "update") {
                        R.string.guide_title_update
                    } else R.string.guide_title_onboarding
                    service == Services.WECHAT_UI -> R.string.nav_tab_wechat
                    service == Services.CHAT_UI -> R.string.nav_tab_chat
                    service == Services.CHARACTER_UI -> R.string.nav_tab_characters
                    service == Services.WORLDBOOK_UI -> R.string.nav_tab_world
                    service == Services.EXTENSIONS_UI -> R.string.nav_tab_extensions
                    service == Services.CHAT_PICKER_UI -> R.string.chat_picker_layout_title
                    service == Services.MEDIA_LIBRARY_UI -> R.string.wx_media_library_title
                    service == Services.LOG_UI -> R.string.setabout_run_log
                    else -> R.string.nav_tab_settings
                })
                Text(stringResource(R.string.plugins_module_unavailable, label))
                if (service == Services.APP_GUIDE_UI) {
                    TextButton(onClick = onClose) { Text(stringResource(android.R.string.cancel)) }
                }
                TextButton(onClick = { onHost("plugins") }) { Text(stringResource(R.string.plugins_manage_modules)) }
            }
        }
        hub.nativeCheck(id) -> key(id, profile.activeProfileId, grants[id]?.granted) {
            native(stores.owner("$id:${profile.activeProfileId}:${grants[id]?.granted}"))
        }
        else -> key(id, route, sourceId, arguments) {
            PluginWebViewPage(
                pluginId = id, pagePath = manifest.ui.orEmpty(), pluginManager = graph.pluginManager,
                params = buildJsonObject {
                    put("route", route)
                    for ((name, value) in arguments) put(name, value)
                    if (sourceId != null) put(if (route == "creation/edit/world") "bookId" else "cardId", sourceId)
                },
                onClose = onClose, onOpenHostRoute = onHost, onOpenPluginPage = onPlugin,
            )
        }
    }
}
