package app.tellev.feature.plugins

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.tellev.LocalTellevGraph
import app.tellev.core.model.ChatMessage
import app.tellev.core.plugin.PluginPlatformConstants.Slots
import app.tellev.core.plugin.RegisteredUiContribution
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** Open only after a user gesture. Each widget has its own origin, source label and close affordance. */
@Composable
internal fun PluginSlots.SlotWidget(
    entry: RegisteredUiContribution,
    message: ChatMessage?,
    modifier: Modifier,
    close: () -> Unit,
) {
    val graph = LocalTellevGraph.current
    val nav = LocalModuleNavigation.current
    val contribution = entry.contribution
    val overlay = contribution.slot == Slots.APP_OVERLAY
    val height = (contribution.metadata["heightDp"] as? JsonPrimitive)?.intOrNull ?: if (overlay) 320 else 210
    val frame = if (overlay) modifier.width(328.dp) else modifier
    Surface(
        modifier = frame.height(height.coerceIn(152, if (overlay) 520 else 360).dp),
        shape = MaterialTheme.shapes.medium,
        shadowElevation = if (overlay) 6.dp else 0.dp,
    ) {
        PluginWebViewPage(
            entry.pluginId, contribution.target, graph.pluginManager,
            onClose = close,
            onOpenHostRoute = { route -> close(); nav?.host?.invoke(route) },
            onOpenPluginPage = { id, page -> close(); nav?.plugin?.invoke(id, page) },
            params = source.payload(graph.pluginHub, entry, message),
        )
    }
}
