package app.tellev.core.extension

import app.tellev.core.plugin.builtin.StCompatPlugins

/** Native UI and MVU evaluation share the same gated runtime. */
internal fun ExtensionHost.webViewRuntime(): WebViewJsExtensionHost? =
    when (this) {
        is WebViewJsExtensionHost -> this
        is StCompatPlugins -> raw as? WebViewJsExtensionHost
        else -> null
    }
