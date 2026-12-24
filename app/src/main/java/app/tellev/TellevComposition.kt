package app.tellev

import androidx.compose.runtime.staticCompositionLocalOf
import app.tellev.core.plugin.PluginHub

// Standalone previews have only their supplied content. MainActivity supplies this
// for the entire app, including when a provider is disabled or a grant is revoked.
internal val LocalPluginHub = staticCompositionLocalOf<PluginHub?> { null }

val LocalTellevGraph = staticCompositionLocalOf<TellevGraph> {
    error("TellevGraph is not provided")
}

