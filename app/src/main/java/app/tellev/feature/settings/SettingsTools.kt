package app.tellev.feature.settings

import app.tellev.TellevGraph
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import app.tellev.LocalTellevGraph
import app.tellev.R
import app.tellev.core.plugin.PluginException
import app.tellev.core.plugin.PluginPlatformConstants.Services
import kotlinx.coroutines.launch
import app.tellev.core.plugin.capabilities.identifier
import app.tellev.core.plugin.capabilities.page
import app.tellev.core.provider.ProviderCallLog
import app.tellev.feature.chat.ChatPickerSort
import kotlinx.serialization.json.*

/** Apply the same persisted picker preferences to both the grid and the layout sheet. */
internal fun TellevGraph.pickerPreferences(p: JsonObject): JsonObject = synchronized(chatPickerColumnsFlow) {
    if (p.action() == "picker.update") {
        p.only("columns", "sort", "pinned", "toggle")
        val columns = if ("columns" in p) p.field("columns").takeUnless { it.isString }?.intOrNull
            ?.takeIf { it in 1..5 } ?: invalidSettings() else chatPickerColumnsFlow.value
        val sort = if ("sort" in p) ChatPickerSort.entries.singleOrNull { it.name == p.textField("sort") }
            ?: invalidSettings() else chatPickerSortFlow.value
        val current = chatPickerPinnedFlow.value
        val pinned = when {
            "toggle" in p && "pinned" in p -> invalidSettings()
            "toggle" in p -> p.identifier("toggle").let { if (it in current) current - it else current + it }
            "pinned" in p -> (p["pinned"] as? JsonArray ?: invalidSettings()).also {
                if (it.size > 10_000) invalidSettings()
            }.mapTo(linkedSetOf()) { JsonObject(mapOf("id" to it)).identifier() }
            else -> current
        }
        if (columns != chatPickerColumnsFlow.value || sort != chatPickerSortFlow.value) setChatPickerLayout(columns, sort)
        if (pinned != current) setChatPickerPinned(pinned)
        pluginHub.postConfigChange(SettingsPlugin.ID, "picker")
    } else p.only()
    buildJsonObject {
        put("columns", chatPickerColumnsFlow.value)
        put("sort", chatPickerSortFlow.value.name)
        put("pinned", JsonArray(chatPickerPinnedFlow.value.sorted().map(::JsonPrimitive)))
    }
}

/** The host's foreground detail viewer owns the request/response buffers. Only counters cross RPC. */
internal fun logStatistics(p: JsonObject): JsonObject {
    if (p.action() == "logs.clear") {
        p.only("confirmed")
        if (!p.boolField("confirmed")) invalidSettings()
        ProviderCallLog.clear()
        return settingsOk()
    }
    p.only("offset", "limit")
    val entries = ProviderCallLog.recent().asReversed().map { entry ->
        buildJsonObject {
            put("id", entry.seq)
            put("timeMs", entry.timeMs)
            put("kind", entry.kind.name)
            put("method", entry.method)
            put("pending", entry.pending)
            put("cancelled", entry.cancelled)
            put("durationMs", entry.durationMs)
            entry.code?.let { put("code", it) }
            entry.usage?.let { usage ->
                usage.inputTokens?.let { put("inputTokens", it) }
                usage.outputTokens?.let { put("outputTokens", it) }
                usage.cachedTokens?.let { put("cachedTokens", it) }
                usage.hitRatePercent?.let { put("hitRatePercent", it) }
            }
        }
    }
    return JsonObject(p.page(entries) + ("revision" to JsonPrimitive(ProviderCallLog.changes.value)))
}

@Composable
internal fun rememberPickerUpdate(actor: String): (String, JsonPrimitive) -> Unit {
    val graph = LocalTellevGraph.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return remember(graph, scope, actor, context) {
        { key, value ->
            scope.launch {
                try {
                    graph.pluginHub.call(actor, Services.HOST_SETTINGS, buildJsonObject {
                        put("action", "picker.update"); put(key, value)
                    })
                } catch (error: PluginException) {
                    android.widget.Toast.makeText(context,
                        context.getString(R.string.plugins_recovery_action_failed, error.code),
                        android.widget.Toast.LENGTH_SHORT).show()
                }
            }
            Unit
        }
    }
}
