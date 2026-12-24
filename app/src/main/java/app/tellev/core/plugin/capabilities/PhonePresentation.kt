package app.tellev.core.plugin.capabilities

import app.tellev.core.plugin.PluginCallContext
import app.tellev.core.plugin.ServiceRpcHandler
import app.tellev.core.wechat.WechatComms
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.*
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Page-local callbacks stay off the wire. A downstream call cannot reuse its parent's callbacks. */
internal class PhonePresentation(
    private val caller: String,
    private val session: String,
    private val request: JsonObject,
    val mediaScope: CoroutineScope,
    val visible: (String) -> Boolean,
    val refresh: suspend () -> Unit,
    val live: ServiceRpcHandler,
) : AbstractCoroutineContextElement(Key) {
    var failure: String? = null

    companion object Key : CoroutineContext.Key<PhonePresentation> {
        suspend fun forRequest(ctx: PluginCallContext, p: JsonObject): PhonePresentation? =
            currentCoroutineContext()[Key]?.takeIf {
                it.caller == ctx.callerPluginId && it.session == ctx.sessionId && it.request === p
            }
    }
}

internal fun WechatComms.MomentsResult.receipt() = buildJsonObject {
    put("ok", ok)
    put("addedLikes", addedLikes)
    put("addedPosts", addedPosts)
    put("addedComments", addedComments)
    put("unrouted", unrouted)
    putJsonArray("skipped") {
        skipped.forEach { item ->
            addJsonObject {
                put("kind", item.kind.name)
                put("name", item.name)
                put("post", item.post)
            }
        }
    }
}
