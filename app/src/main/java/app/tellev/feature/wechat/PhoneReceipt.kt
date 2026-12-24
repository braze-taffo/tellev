package app.tellev.feature.wechat

import app.tellev.core.wechat.WechatComms
import app.tellev.core.wechat.WechatMomentsOps
import app.tellev.core.wechat.WechatProxySendOps
import kotlinx.serialization.json.*

/** Optional presentation details. A provider may also just acknowledge a completed operation. */
internal class PhoneReceipt(private val result: JsonObject) {
    val incomingCall get() = result["incomingCall"] == JsonPrimitive(true)
    val hasInteractionCounts get() = "addedLikes" in result && "addedComments" in result

    fun count(field: String): Int = (result[field] as? JsonPrimitive)?.takeUnless { it.isString }
        ?.intOrNull?.coerceAtLeast(0) ?: 0

    fun dropReasons() = (result["reasons"] as? JsonArray).orEmpty().mapNotNull { value ->
        WechatProxySendOps.DropReason.entries.find { value == JsonPrimitive(it.name) }
    }

    fun moments() = WechatComms.MomentsResult(
        ok = true, addedPosts = count("addedPosts"), addedComments = count("addedComments"),
        addedLikes = count("addedLikes"), unrouted = count("unrouted"),
        skipped = (result["skipped"] as? JsonArray).orEmpty().mapNotNull { value ->
            val row = value as? JsonObject ?: return@mapNotNull null
            val kind = WechatMomentsOps.SkippedLine.Kind.entries.find { row["kind"] == JsonPrimitive(it.name) }
                ?: return@mapNotNull null
            val name = (row["name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val post = (row["post"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            WechatMomentsOps.SkippedLine(kind, name.take(96), post.take(96))
        },
    )
}
