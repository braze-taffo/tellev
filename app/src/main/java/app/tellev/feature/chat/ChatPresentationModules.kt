package app.tellev.feature.chat

import android.content.Context
import androidx.compose.runtime.*
import app.tellev.LocalPluginHub
import app.tellev.R
import app.tellev.core.plugin.*
import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.capabilities.*
import kotlinx.serialization.json.*

internal fun registerChatPresentation(manager: PluginManager, context: Context) {
    manager.registerModule(Services.CHAT_GESTURE, context.getString(R.string.plugins_send_gesture),
        setOf(UI_REGISTER, CHAT_READ)) { _, p ->
        if (p.string("gesture") != "send.longPress") invalid("gesture")
        buildJsonObject { put("action", "confirmRegenerate") }
    }
    manager.registerModule(Services.CARD_LAYOUT, context.getString(R.string.plugins_card_layout),
        setOf(UI_REGISTER)) { _, p ->
        buildJsonObject {
            put("mode", if (p.flag("viewportDependent")) "viewport" else "content")
            put("maxHeightDp", p.number("availableHeightDp", 420))
        }
    }
}

internal suspend fun PluginHub.confirmLongPress(actor: String, session: String, target: String): Boolean {
    val request = buildJsonObject {
        put("gesture", "send.longPress")
        put("sessionId", session)
        put("messageId", target)
    }
    val response = call(actor, Services.CHAT_GESTURE, request, session) as? JsonObject
        ?: throw PluginException("INVALID_RESPONSE", Services.CHAT_GESTURE)
    return when (response["action"]) {
        JsonPrimitive("confirmRegenerate") -> true
        JsonPrimitive("handled"), JsonPrimitive("ignore") -> false
        else -> throw PluginException("INVALID_RESPONSE", Services.CHAT_GESTURE)
    }
}

internal data class CardLayout(val viewport: Boolean, val maxHeightDp: Int)

internal fun cardLayoutResponse(value: JsonObject, limit: Int): CardLayout {
    val viewport = when (value.string("mode")) {
        "viewport" -> true
        "content" -> false
        else -> invalid("mode")
    }
    return CardLayout(viewport, value.number("maxHeightDp", limit).coerceIn(96.coerceAtMost(limit), limit))
}

/** Pass metrics only. No raw HTML, scripts, message text, credentials or access to the card WebView. */
@Composable
internal fun rememberCardLayout(viewportDependent: Boolean, available: Int, width: Int): CardLayout {
    val hub = LocalPluginHub.current ?: return CardLayout(viewportDependent, available)
    val services by hub.servicesSnapshot.collectAsState()
    val profile by hub.profileStore.state.collectAsState()
    val grants by hub.permissionStore.state.collectAsState()
    val service = Services.CARD_LAYOUT
    val actor = hub.resolveProviderId(Services.CHAT_UI)
    val provider = actor?.let { hub.resolveProviderId(service, it) }
    val fallback = CardLayout(true, available)
    if (actor == null || provider == null) return fallback
    val params = remember(viewportDependent, available, width) {
        buildJsonObject {
            put("viewportDependent", viewportDependent)
            put("availableHeightDp", available)
            put("widthDp", width)
        }
    }
    val native = remember(actor, provider, services, profile, grants, params) {
        try { hub.useNative(actor, service, params) } catch (_: PluginException) { null }
    } ?: return fallback
    if (native) return CardLayout(viewportDependent, available)
    val choice = remember(actor, provider, profile, services, grants, params) { mutableStateOf(fallback) }
    LaunchedEffect(choice) {
        try {
            val response = hub.call(actor, service, params, timeoutMs = 2_000) as? JsonObject ?: return@LaunchedEffect
            choice.value = cardLayoutResponse(response, available)
        } catch (_: PluginException) {
            // A failed layout must leave a bounded scrollable panel.
        }
    }
    return choice.value
}
