package app.tellev.feature.plugins

import android.widget.Toast
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import app.tellev.LocalTellevGraph
import app.tellev.R
import app.tellev.core.plugin.PluginPlatformConstants.Events
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.capabilities.Gallery
import app.tellev.core.wechat.WechatMediaLibrary.WxMediaEntry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

@Composable
internal fun GalleryModule(
    route: String,
    sessionId: String?,
    source: String,
    close: () -> Unit,
    content: @Composable (Gallery.Album, (List<WxMediaEntry>) -> Unit) -> Unit,
) {
    EmbeddedModule(Services.MEDIA_LIBRARY_UI, route, close) { actor ->
        val graph = LocalTellevGraph.current
        val hub = graph.pluginHub
        val profile by hub.profileStore.state.collectAsState()
        val services by hub.servicesSnapshot.collectAsState()
        val grants by hub.permissionStore.state.collectAsState()
        val provider = hub.resolveProviderId(Services.MEDIA_LIBRARY, actor)
        val context = LocalContext.current
        key(actor, provider, sessionId, profile, services, grants) {
            val scope = rememberCoroutineScope()
            var album by remember { mutableStateOf(Gallery.Album(loading = sessionId != null)) }
            var revision by remember { mutableIntStateOf(0) }
            if (sessionId != null) LaunchedEffect(revision, source) {
                hub.events.filter { it.name == Events.MEDIA_LIBRARY_CHANGED }
                    .map { Unit }.onStart { emit(Unit) }.collectLatest {
                        try {
                            album = graph.gallery.album(actor, sessionId, source)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            album = Gallery.Album()
                            Toast.makeText(context, R.string.wx_error_data_unreadable, Toast.LENGTH_SHORT).show()
                        }
                    }
            }
            content(album) { entries ->
                if (sessionId != null && entries.isNotEmpty()) scope.launch {
                    try {
                        graph.gallery.delete(actor, sessionId, source, entries)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        Toast.makeText(context, R.string.wx_media_delete_failure, Toast.LENGTH_SHORT).show()
                    } finally {
                        revision++
                    }
                }
            }
        }
    }
}
