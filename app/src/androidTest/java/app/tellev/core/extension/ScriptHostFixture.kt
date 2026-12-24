package app.tellev.core.extension

import androidx.test.platform.app.InstrumentationRegistry
import app.tellev.TellevGraph
import app.tellev.core.plugin.builtin.StCompatPlugins
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout

internal suspend fun TellevGraph.awaitValidationProfile() = withTimeout(10_000) {
    // A clean validation APK has no profile yet. Submit a choice through the real
    // review API only for this isolated test package. Never change an existing denial.
    if (InstrumentationRegistry.getInstrumentation().targetContext.packageName.endsWith(".mvuvalidation")) {
        val review = pluginManager.permissionReview
        val proposals = combine(review.pending, review.ready) { pending, ready -> pending to ready }
            .first { (pending, ready) -> pending.isNotEmpty() || ready }.first
        if (proposals.isNotEmpty()) review.submit(proposals.associate { it.manifest.id to it.permissions })
    }
    pluginManager.permissionReview.ready.first { it }
    Unit
}

/** Graph bootstrap is asynchronous. Exercise the same router as the app after registration. */
internal suspend fun TellevGraph.awaitScriptHost(): ExtensionHost = withTimeout(10_000) {
    awaitValidationProfile()
    pluginHub.servicesSnapshot.first {
        StCompatPlugins.shouldUseNativeSt(pluginHub) && StCompatPlugins.shouldUseNativeHelper(pluginHub)
    }
    extensionHost
}
