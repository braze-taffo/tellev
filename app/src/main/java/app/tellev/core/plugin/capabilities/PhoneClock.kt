package app.tellev.core.plugin.capabilities

import app.tellev.TellevGraph
import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.model.ChatMessage
import app.tellev.core.plugin.*
import app.tellev.core.plugin.PluginPlatformConstants.Services
import app.tellev.core.plugin.builtin.ChatEngineCommand
import app.tellev.core.wechat.WechatReplyAssembler
import app.tellev.core.wechat.WechatReplyParser
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*

/** A different swipe of the same message is a different target, even with identical content. */
internal fun clockTargetVersion(target: ChatMessage?): String = versionOf(buildJsonObject {
    if (target != null) {
        put("id", target.id)
        put("index", target.swipeIndex)
        put("text", target.content)
    }
})

internal fun registerPhoneClock(graph: TellevGraph) {
    graph.pluginManager.registerModule(
        Services.WECHAT_CLOCK, UiStrings.get(S.plugins_phone_clock),
        setOf(PluginPermission.WECHAT_READ, PluginPermission.WECHAT_WRITE, PluginPermission.CHAT_READ,
            PluginPermission.CHAT_WRITE, PluginPermission.CHARACTER_READ, PluginPermission.WORLDBOOK_READ,
            PluginPermission.NETWORK, PluginPermission.LLM_INVOKE),
        listOf(Services.LLM_GENERATE, Services.CHAT_ENGINE),
    ) { ctx, p ->
        val id = graph.checkedPhoneSession(ctx, p)
        fun target(): ChatMessage? {
            val session = graph.liveChatState.current().session?.takeIf { it.id == id }
                ?: throw PluginException("STALE_SESSION", "sessionId")
            return WechatReplyAssembler.timeTargetFloor(session.messages)
        }
        val floor = target()
        val version = clockTargetVersion(floor)
        val clock = graph.wechatStore
        when (p.string("action")) {
            "read" -> buildJsonObject {
                val data = clock.read(id)
                put("millis", data.nowMillis)
                put("synced", data.timeSynced)
                put("targetVersion", version)
                put("canWriteStory", floor != null && !graph.liveChatState.current().isGenerating)
            }
            "infer" -> {
                val insight = graph.phoneFor(ctx).inferStoryTime(id, clock.read(id))
                graph.checkedPhoneSession(ctx, p)
                if (floor != target()) conflict()
                buildJsonObject {
                    put("targetVersion", version)
                    insight.millis?.let { put("millis", it) }
                    insight.reason?.let { put("reason", it) }
                }
            }
            "set" -> {
                val millis = (p["millis"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
                    ?.takeIf { it in 1L..253402300799999L } ?: invalid("millis")
                val writeStory = "writeStory" in p && p.flag("writeStory")
                if ("targetVersion" in p && p.string("targetVersion") != version) conflict()
                currentCoroutineContext().ensureActive()
                clock.patch(id) { phone ->
                    graph.checkedPhoneSession(ctx, p)
                    if (floor != target()) conflict()
                    phone.copy(nowMillis = millis)
                }
                val requested = writeStory && floor != null
                val written = if (writeStory && floor != null && target() == floor) {
                    try {
                        ChatEngineCommand.ReplaceText(
                            floor.id, floor.content, floor.swipeIndex,
                            WechatReplyParser.floorWithTimeTag(floor.content, millis),
                        ).dispatch(graph.pluginHub, id, ctx)
                    } catch (_: PluginException) {
                        false
                    }
                } else false
                buildJsonObject {
                    put("ok", true)
                    put("millis", millis)
                    put("writeRequested", requested)
                    put("written", written)
                }
            }
            else -> invalid("action")
        }
    }
}
