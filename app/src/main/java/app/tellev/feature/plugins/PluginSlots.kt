package app.tellev.feature.plugins

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.tellev.LocalTellevGraph
import app.tellev.R
import app.tellev.core.model.ChatMessage
import app.tellev.core.plugin.PluginPlatformConstants.Slots
import app.tellev.core.plugin.PluginSlotContext
import app.tellev.core.plugin.RegisteredUiContribution
import app.tellev.core.plugin.performSlotAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive

/** One subscription and one action scope per screen, including all its lazy message rows. */
internal class PluginSlots(
    private val bySlot: Map<String, List<RegisteredUiContribution>>,
    val source: PluginSlotContext,
    val invoke: (RegisteredUiContribution, ChatMessage?) -> Unit,
) {
    fun items(slot: String) = bySlot[slot].orEmpty()
}

@Composable
internal fun rememberPluginSlots(
    sessionId: String? = null,
    characterId: String? = null,
    insertDraft: (String) -> Unit = {},
): PluginSlots = key(sessionId, characterId) {
    val graph = LocalTellevGraph.current
    val hub = graph.pluginHub
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val insert by rememberUpdatedState(insertDraft)
    val all by hub.uiContributionsSnapshot.collectAsState()
    remember(graph, all, scope, context) {
        val source = PluginSlotContext(sessionId, characterId)
        val entries = all.groupBy { it.contribution.slot }
        PluginSlots(entries, source) { entry, message ->
            // The menu may close before the JS promise resolves. Changing sessions cancels this scope.
            scope.launch {
                try {
                    hub.performSlotAction(entry, source, message, open = { id, page, params ->
                        graph.pluginPageRequests.tryEmit(Triple(id, page, params))
                    }) { result ->
                        result.insertText?.takeIf { it.isNotEmpty() }?.let { insert(it) }
                        result.toast?.takeIf { it.isNotBlank() }?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Toast.makeText(context, context.getString(R.string.plugins_recovery_action_failed, failure.message.orEmpty()),
                        Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}

@Composable
internal fun PluginSlots.Menu(
    slot: String, message: ChatMessage? = null,
    showWidget: ((RegisteredUiContribution) -> Unit)? = null,
    dismiss: () -> Unit,
) {
    for (entry in items(slot)) {
        DropdownMenuItem(
            text = { Text(entry.contribution.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { Icon(Icons.Default.Extension, contentDescription = entry.pluginName) },
            onClick = {
                dismiss()
                if (showWidget != null && entry.contribution.type == "widget") showWidget(entry) else invoke(entry, message)
            },
        )
    }
}

@Composable
internal fun PluginSlots.Overlay(modifier: Modifier) {
    val entries = items(Slots.APP_OVERLAY)
    if (entries.isEmpty()) return
    var widget by remember(entries) { mutableStateOf<RegisteredUiContribution?>(null) }
    val shown = widget
    if (shown != null) {
        SlotWidget(shown, null, modifier) { widget = null }
        return
    }
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        Surface(
            onClick = { expanded = true },
            shape = RoundedCornerShape(topStart = 16.dp, bottomStart = 16.dp),
            color = MaterialTheme.colorScheme.secondaryContainer,
            shadowElevation = 3.dp,
        ) {
            Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Extension, contentDescription = entries.joinToString { it.contribution.label })
            }
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            Menu(Slots.APP_OVERLAY, showWidget = { widget = it }) { expanded = false }
        }
    }
}

@Composable
internal fun PluginSlots.Background() {
    // The first entry in user-visible slot order paints a light tint behind the message list.
    // No WebViews or input targets are placed behind messages. Actions live in the background menu.
    val entry = items(Slots.CHAT_BACKGROUND).firstOrNull() ?: return
    fun color(key: String, fallback: Color): Color {
        val hex = (entry.contribution.metadata[key] as? JsonPrimitive)?.content?.removePrefix("#")
        val rgb = hex?.takeIf { it.length == 6 && it.all { c -> c.digitToIntOrNull(16) != null } }?.toIntOrNull(16)
        return (rgb?.let { Color(it or 0xff000000.toInt()) } ?: fallback).copy(alpha = 0.16f)
    }
    val colors = MaterialTheme.colorScheme
    val brush = Brush.verticalGradient(listOf(color("color", colors.primary), color("endColor", colors.tertiary)))
    Box(Modifier.fillMaxSize().background(brush))
}
