package app.tellev.core.plugin.capabilities

import android.content.Context
import app.tellev.core.plugin.*
import app.tellev.core.plugin.PluginPermission.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.prompt.TavernInitVariables
import app.tellev.core.prompt.WebViewTemplateEvaluator
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

/** Script lifecycle, injection state and live card handles are never passed to a caller. */
internal fun registerCompatCapability(hub: PluginHub, context: Context) {
    hub.registerHostCapability(Services.HOST_COMPAT, { p ->
        when (p.string("action")) {
            "mvu.initialize", "ejs.evaluate" -> setOf(COMPAT_INVOKE)
            "st.script" -> setOf(COMPAT_INVOKE, STORAGE, CHAT_READ, CHAT_WRITE, CHARACTER_READ, PROMPT_MODIFY)
            else -> invalid("action")
        }
    }) { ctx, p ->
        when (p.string("action")) {
            "mvu.initialize" -> buildJsonObject {
                put("variables", TavernInitVariables.fromSource(p.string("source")) ?: JsonNull)
            }
            "ejs.evaluate" -> {
                val request = p.obj("request")
                val evaluator = WebViewTemplateEvaluator(context)
                try {
                    evaluator.evaluateAsync(request)
                } finally {
                    withContext(NonCancellable) { evaluator.release() }
                }
            }
            "st.script" -> {
                val result = hub.call(
                    ctx.callerPluginId, Services.COMPAT_ST, buildJsonObject {
                        put("action", "script")
                        put("script", p.string("script"))
                    }, ctx.sessionId, ctx.callChain, ctx.callerChain, ctx.timeoutMs,
                ).jsonObject
                portable(result)
            }
            else -> invalid("action")
        }
    }
}
