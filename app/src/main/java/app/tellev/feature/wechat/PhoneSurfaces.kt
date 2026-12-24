package app.tellev.feature.wechat

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.tellev.LocalTellevGraph
import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.plugin.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.feature.plugins.LocalModuleNavigation
import app.tellev.feature.plugins.PluginWebViewPage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*

/** Observe independently of the foreground phone. The selected page owns its own grant set. */
@Composable
private fun PhoneSurface(
    service: String,
    params: JsonObject,
    modifier: Modifier,
    dismiss: () -> Unit,
    open: () -> Unit,
    native: @Composable (String) -> Unit,
) {
    val graph = LocalTellevGraph.current
    val hub = graph.pluginHub
    val services by hub.servicesSnapshot.collectAsState()
    val profile by hub.profileStore.state.collectAsState()
    val grants by hub.permissionStore.state.collectAsState()
    val provider = remember(services, profile, grants, service) { hub.resolveProviderId(service) } ?: return
    val navigation = LocalModuleNavigation.current ?: return
    if (hub.nativeCheck(provider)) {
        native(provider)
    } else {
        val page = graph.pluginManager.getPluginManifest(provider)?.ui ?: return
        Surface(modifier) {
            PluginWebViewPage(
                provider, page, graph.pluginManager,
                onClose = dismiss,
                onOpenHostRoute = { route ->
                    dismiss()
                    if (route == "wechat") open() else navigation.host(route)
                },
                onOpenPluginPage = { id, path -> dismiss(); navigation.plugin(id, path) },
                params = params,
            )
        }
    }
}

@Composable
internal fun PhoneBanner(phone: WechatViewModel, open: () -> Unit) {
    val notices by phone.globalNotices.collectAsState()
    val notice = notices.firstOrNull() ?: return
    val dismiss = { phone.dismissGlobalNotice(notice.seq) }
    LaunchedEffect(notice.seq) { delay(5_000); dismiss() }
    PhoneSurface(
        Services.WECHAT_BANNER_UI,
        buildJsonObject {
            put("route", "wechat/banner")
            put("title", notice.title); put("preview", notice.preview); put("count", notice.count)
            notice.chatId?.let { put("chatId", it) }
        },
        Modifier.fillMaxWidth().statusBarsPadding().height(168.dp),
        dismiss,
        open = {
            notice.chatId?.let(phone::requestOpenChat) ?: phone.requestOpenMoments()
            open()
        },
    ) {
        WxGlobalBannerHost(phone, phone.data.collectAsState().value, open)
    }
}

@Composable
internal fun PhoneIncomingCall(phone: WechatViewModel, open: () -> Unit) {
    val scope = rememberCoroutineScope()
    val data by phone.data.collectAsState()
    val dialing by phone.dialingChatId.collectAsState()
    // Accept may remove the pending document (and its WebView) before the JS promise settles.
    // Follow the public call state once per incoming call, independent of that page's lifetime.
    val connected by phone.videoCall.collectAsState()
    val call = connected?.takeUnless { it.outgoing || it.endedNotice }
    LaunchedEffect(phone, call?.callId) {
        if (call != null && !call.minimized) open()
    }
    val pending = data.pendingVideoCall ?: return
    if (dialing != null) return
    var hidden by remember(pending.id) { mutableStateOf(false) }
    if (hidden) return
    val hub = LocalTellevGraph.current.pluginHub
    PhoneSurface(
        Services.WECHAT_INCOMING_UI,
        buildJsonObject {
            put("route", "wechat/incoming")
            put("pendingId", pending.id)
            put("contactId", pending.contactId)
        },
        Modifier.fillMaxSize(),
        dismiss = { hidden = true },
        open = open,
    ) { actor ->
        WechatIncomingCallHost(phone) { accept ->
            // The operation can remove this overlay. Keep this scope above the pending-call branch.
            val session = phone.sessionId.value ?: return@WechatIncomingCallHost
            scope.launch {
                try {
                    val response = hub.call(actor, Services.WECHAT_CALL, buildJsonObject {
                        put("action", if (accept) "accept" else "decline")
                        put("sessionId", session); put("pendingId", pending.id)
                    }, session) as? JsonObject
                    if (response?.get("accepted") != JsonPrimitive(true) && response?.get("ok") != JsonPrimitive(true)) {
                        throw PluginException("INVALID_RESPONSE", Services.WECHAT_CALL)
                    }
                    if (accept && phone.sessionId.value == session) open()
                } catch (error: PluginException) {
                    phone.reportError(UiStrings.get(S.plugins_recovery_action_failed, error.code))
                }
            }
        }
    }
}
