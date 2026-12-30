package app.tellev.feature.plugins

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.viewmodel.compose.viewModel
import app.tellev.LocalTellevGraph
import app.tellev.R
import app.tellev.core.guide.GuideKind
import app.tellev.core.plugin.PluginException
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.capabilities.*
import app.tellev.feature.chat.ChatViewModel
import app.tellev.feature.creation.NativeCreationPage
import app.tellev.feature.settings.NativeSettingsPage
import app.tellev.feature.update.UpdateViewModel
import app.tellev.feature.wechat.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.util.Base64

/** Keep the system-owned controls out of the plugin WebView, including all secret fields. */
@Composable
internal fun PluginWindowHost(
    updates: UpdateViewModel,
    chatViewModel: ChatViewModel,
    recovery: Boolean,
    onNavigate: (String) -> Unit,
    onOpenGuide: (GuideKind) -> Unit,
    onSaved: (Boolean) -> Unit,
    activePhone: WechatViewModel? = null,
) {
    val graph = LocalTellevGraph.current
    val hub = graph.pluginHub
    val pending by hub.windows.pending.collectAsState()
    val item = pending ?: return
    val profile by hub.profileStore.state.collectAsState()
    val grants by hub.permissionStore.state.collectAsState()
    val statuses by graph.pluginManager.plugins.collectAsState()
    val valid = remember(item, profile, grants, statuses, recovery) { !recovery && item.valid() }
    if (!valid) {
        LaunchedEffect(item) { item.finish() }
        return
    }
    key(item) {
        if (item.isPanel) {
            val initial = item.params.string("route")
            var path by remember { mutableStateOf(initial) }
            val stores = remember { ModuleStores() }
            val owner = stores.owner(item.id)
            DisposableEffect(item) { onDispose { stores.retain(emptySet()) } }
            val close = { item.finish() }
            val back = {
                if (path == initial) close() else path = initial
            }
            val ctx = item.ctx
            Dialog(onDismissRequest = back, properties = DialogProperties(
                usePlatformDefaultWidth = false, dismissOnClickOutside = false,
            )) {
                Surface(Modifier.fillMaxSize()) {
                    Column {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(item.participants.joinToString(" → "), Modifier.weight(1f),
                                style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            TextButton(onClick = close) { Text(stringResource(R.string.runlog_close)) }
                        }
                        Box(Modifier.fillMaxWidth().weight(1f)) {
                            when {
                                path == "settings/logs" -> app.tellev.feature.settings.RunLogDialog(onDismiss = back)
                                path.startsWith("settings") -> NativeSettingsPage(
                                    owner, path, updates, 0, onOpenGuide = { close(); onOpenGuide(it) },
                                    onNavigate = {
                                        if (it == "plugins") { close(); onNavigate(it) } else path = it
                                    }, onBack = back, actingPluginId = item.id, actingChain = ctx.callerChain,
                                )
                                path.startsWith("creation/") -> NativeCreationPage(
                                    owner, path, null, back, onOpenEditor = { path = "creation/editor" },
                                    onSaved = onSaved, actingPluginId = item.id, actingChain = ctx.callerChain,
                                )
                                (path == "wechat" || path.startsWith("wechat/")) && activePhone != null &&
                                    item.participants == listOf(selectedPhone(hub)) -> {
                                    val accent = app.tellev.ui.theme.LocalThemeAccent.current
                                    val call by activePhone.videoCall.collectAsState()
                                    LaunchedEffect(call?.callId) {
                                        if (path == "wechat/video" && call?.minimized == true) activePhone.expandVideoCall()
                                    }
                                    WechatScreen(activePhone, accent, onExit = close, initialRoute = path,
                                        initialChatId = item.params.optionalString("chatId")
                                            ?: call?.chatId?.takeIf { path == "wechat/video" },
                                        onOpenAppSettings = { close(); onNavigate("settings") })
                                }
                                path == "wechat" || path.startsWith("wechat/") -> {
                                    val phone = viewModel<WechatViewModel>(viewModelStoreOwner = owner,
                                        factory = WechatViewModelFactory(
                                            graph.dataStore, graph.phoneFor(ctx), graph.wechatSettingsStore,
                                            graph.wechatStore, graph.secretStore, graph.wechatStoryBridge,
                                            enabled = graph.wechatEnabledFlow,
                                            ttsRuntime = graph.ttsRuntime, ttsPlayer = graph.ttsPlayer,
                                            may = item::allows,
                                        ))
                                    val chat by chatViewModel.uiState.collectAsState()
                                    val accent = app.tellev.ui.theme.LocalThemeAccent.current
                                    // A panel opened by another actor keeps its own grants. It must not start
                                    // a second automatic sync or close the main controller's live call as stale.
                                    val mirror = activePhone != null
                                    LaunchedEffect(chat.currentSession?.id, chat.selectedPersona, mirror) {
                                        phone.bindTo(chat.currentSession, chat.selectedPersona, mirror = mirror)
                                    }
                                    if (mirror) LaunchedEffect(phone, chat.currentSession?.id) {
                                        hub.events.collect { event ->
                                            if (event.name == app.tellev.core.plugin.PluginPlatformConstants.Events.WECHAT_CHANGED &&
                                                event.sessionId == chat.currentSession?.id
                                            ) event.sessionId?.let { phone.refreshPhone(it) }
                                        }
                                    } else LaunchedEffect(chat.currentSession) { phone.onStoryChanged(chat.currentSession) }
                                    DisposableEffect(phone) {
                                        phone.setTabActive(true)
                                        onDispose { phone.setTabActive(false) }
                                    }
                                    WechatScreen(viewModel = phone, themeAccent = accent, onExit = close,
                                        initialRoute = path, initialChatId = item.params.optionalString("chatId"),
                                        onOpenAppSettings = { close(); onNavigate("settings") })
                                }
                            }
                        }
                    }
                }
            }
        } else DeviceRequest(item)
    }
}

@Composable
private fun DeviceRequest(item: PluginHostRequests.Request) {
    val app = LocalContext.current
    val scope = rememberCoroutineScope()
    val p = item.params
    val service = item.ctx.serviceName
    val action = p.string("action")
    var launched by rememberSaveable { mutableStateOf(false) }
    fun fail() = item.finish(code = "DEVICE_UNAVAILABLE")
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK || !item.valid()) {
            item.finish()
            return@rememberLauncherForActivityResult
        }
        val data = result.data
        if (service == Services.HOST_AUDIO) {
            val spoken = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (spoken == null) item.finish() else item.finish(buildJsonObject { put("text", spoken) })
            return@rememberLauncherForActivityResult
        }
        val uri = data?.data
        if (uri == null || uri.scheme != "content") {
            item.finish()
            return@rememberLauncherForActivityResult
        }
        scope.launch(Dispatchers.IO) {
            try {
                if (!item.valid()) return@launch
                val resolver = app.contentResolver
                val value = if (action == "open") {
                    val bytes = requireNotNull(resolver.openInputStream(uri)).use { it.readBounded() }
                    buildJsonObject {
                        put("base64", Base64.getEncoder().encodeToString(bytes))
                        put("size", bytes.size)
                        put("mime", resolver.getType(uri) ?: "application/octet-stream")
                    }
                } else {
                    val bytes = p.fileBytes()
                    if (!item.valid()) return@launch
                    requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                    buildJsonObject { put("saved", true) }
                }
                if (item.valid()) item.finish(value)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: PluginException) {
                item.finish(code = error.code)
            } catch (_: Exception) { fail() }
        }
    }
    if (launched) return
    val explanation = when (service) {
        Services.HOST_CLIPBOARD -> if (action == "read") R.string.plugins_clip_read else R.string.plugins_clip_write
        Services.HOST_AUDIO -> R.string.plugins_voice
        else -> if (action == "open") R.string.plugins_file_open else R.string.plugins_file_save
    }
    AlertDialog(
        onDismissRequest = { item.finish() },
        title = { Text(stringResource(explanation)) },
        text = {
            Column {
                Text(item.participants.joinToString(" → "))
                if (action == "write" || action == "save") {
                    Text(p.string(if (action == "write") "text" else "name"), maxLines = 5, overflow = TextOverflow.Ellipsis)
                }
            }
        },
        dismissButton = { TextButton(onClick = { item.finish() }) { Text(stringResource(R.string.plugins_cancel)) } },
        confirmButton = {
            TextButton(onClick = {
                if (!item.valid() || launched) return@TextButton
                launched = true
                try {
                    if (service == Services.HOST_CLIPBOARD) {
                        val clipboard = requireNotNull(app.getSystemService(ClipboardManager::class.java))
                        if (action == "read") {
                            val value = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString().orEmpty()
                            item.finish(buildJsonObject { put("text", value.take(65536).toString()) })
                        } else {
                            clipboard.setPrimaryClip(ClipData.newPlainText(item.id, p.string("text")))
                            item.finish(buildJsonObject { put("written", true) })
                        }
                    } else {
                        val intent = when (action) {
                            "recognize" -> Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                            }
                            "open" -> Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                                addCategory(Intent.CATEGORY_OPENABLE)
                                type = "*/*"
                            }
                            else -> Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                                addCategory(Intent.CATEGORY_OPENABLE)
                                type = "application/octet-stream"
                                putExtra(Intent.EXTRA_TITLE, p.string("name"))
                            }
                        }
                        picker.launch(intent)
                    }
                } catch (_: Exception) { fail() }
            }) { Text(stringResource(R.string.plugins_allow_once)) }
        },
    )
}
