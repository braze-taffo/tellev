package app.tellev.core.wechat

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings

/**
 * 通话动作条的动作语义（docs/WECHAT_VIDEO_CALL_DESIGN.md §8.5）。数据只有一个动作消息
 * （[WxMessage.act] 标 id、[WxMessage.text] 是进上下文的句子）；这里放三样东西：
 * 内置动作的默认清单（label / text 界面语言现算，进上下文的语言 = 界面语言）、可连发的
 * 动作判定（戳一戳 / ❤️ 长按自动加），以及连发合并的判定与计数句——1.5s 内重复点按
 * （含长按脉冲）改写最后一条未回复的动作消息，计数递增、没有上限。
 */
object WechatCallActions {

    /**
     * 连发合并的窗口：最后一条未被回复的动作消息落库后这么久内再触发（点按或长按脉冲），
     * 都并进同一条累加计数。窗口从「最近一次触发」起算——每触发一次就滑动一次，所以
     * 长按多久都合在一条里，不会像旧版那样从第一次点按起算、1.5s 后就断开。
     */
    const val MERGE_WINDOW_MILLIS = 1500L

    /**
     * 内置默认动作（[WechatSettings.callActions] 为 null 时生效）：凑近 / 沉默——纯提示词
     * 仿真类。戳一戳与 ❤️ 是互动型，已归入道具（[WxCallProps]，2026-12-21 修正轮）。
     * label 与句子按当前界面语言取（与「通话时长」记录同一惯例）。
     */
    fun builtin(): List<WxCallAction> = listOf(
        WxCallAction(
            id = WX_CALL_ACT_CLOSEUP,
            label = UiStrings.get(S.wx_call_act_closeup_label),
            text = UiStrings.get(S.wx_call_act_closeup_text),
        ),
        WxCallAction(
            id = WX_CALL_ACT_SILENT,
            label = UiStrings.get(S.wx_call_act_silent_label),
            text = UiStrings.get(S.wx_call_act_silent_text),
        ),
    )

    /**
     * [WechatSettings.callActions] 的生效清单：null 用内置；空列表也回内置（用户删光自定义
     * 又没恢复默认时动作条不至于空着）。
     */
    fun effective(custom: List<WxCallAction>?): List<WxCallAction> =
        custom.orEmpty().ifEmpty { builtin() }

    /**
     * 可连发合并的道具：戳一戳 / 爱心（[WxCallProps.parseAct] 认不出的按 null）。合并 =
     * 1.5s 窗口内重复触发不改写新消息，把已那条的次数 +1（act 与 `[prop:]` 文本同步带计数）。
     */
    fun mergeableProp(act: String?): WxCallProp? =
        WxCallProps.parseAct(act).first?.takeIf { it.id == WX_CALL_PROP_POKE || it.id == WX_CALL_PROP_HEART }

    /**
     * 连发合并的目标消息：该聊天里带 [callId] 的最后一条「我」的、尚未被回复的同类道具
     * （[WxMessage.act] 与 [prop] 同类），且距上次触发（[lastActionAtMillis]，真实时钟，
     * **每次触发都刷新**）不超过 [MERGE_WINDOW_MILLIS]。命中返回那条消息（调用方改写它），
     * 否则 null（新开一条）。「尚未被回复」用 [WechatPromptKit.latestUserMessages] 的口径。
     */
    fun mergeTarget(
        chat: WxChat,
        callId: String,
        prop: WxCallProp,
        lastActionAtMillis: Long,
        wallNowMillis: Long,
    ): WxMessage? {
        if (lastActionAtMillis <= 0L || wallNowMillis - lastActionAtMillis > MERGE_WINDOW_MILLIS) return null
        return WechatPromptKit.latestUserMessages(chat).lastOrNull {
            it.callId == callId && WxCallProps.parseAct(it.act).first?.id == prop.id
        }
    }

    /**
     * 编辑器的括号口径（2026-12-21）：动作句存库 / 进上下文统一是「（……）」的样子，但用户
     * 只写纯文字，括号由程序管——弹窗展示前 [stripBrackets] 剥掉最外层一对，保存时
     * [ensureBrackets] 再包上。用户自己写了括号的原样保留，不做二次处理。
     */
    fun stripBrackets(text: String): String {
        val t = text.trim()
        if (t.length < 2) return t
        val first = t.first()
        val last = t.last()
        val paired = listOf('（' to '）', '(' to ')', '【' to '】', '[' to ']', '「' to '」')
            .any { it.first == first && it.second == last }
        if (paired) {
            val inner = t.substring(1, t.length - 1).trim()
            if (inner.isNotEmpty()) return inner
        }
        return t
    }

    /** 纯文字包上括号：中文 / 日文句用全角（与内置句一致），其余（英 / 韩等）用 ASCII。 */
    fun ensureBrackets(text: String): String {
        val t = text.trim()
        if (t.isEmpty()) return t
        if (t.first() in "（(【[「") return t
        val cjk = t.any { it.code in 0x3000..0x9FFF }
        return if (cjk) "（$t）" else "($t)"
    }
}

/** 道具 id（[WxCallProp.id]）：大锤（砸屏+裂纹+震屏）、水枪（滋水）、口红印（唇印）。 */
const val WX_CALL_PROP_HAMMER = "hammer"
const val WX_CALL_PROP_SPLASH = "splash"
const val WX_CALL_PROP_LIPS = "lips"

/**
 * 互动型道具（2026-12-21 修正轮从「动作」重分类而来）：它们有真实屏幕反馈，与纯提示词
 * 仿真的设备动作不是一类。戳一戳 = 对方屏幕轻晃一下（带次数）；爱心 = 大爱心升起。
 */
const val WX_CALL_PROP_POKE = "poke"
const val WX_CALL_PROP_HEART = "heart"

/**
 * 通话道具（2026-12-21 通话三期）：双方共用的屏幕动画特效。AI 与用户都通过
 * `[prop:道具名]` 触发（提示词教的是中文名，硬编码中文不进 i18n）；[id] 是内部标识
 * （用户道具按钮发送用），[asset] 是 assets 下的 Lottie 文件（空 = 用代码动效：戳一戳震屏、
 * 爱心飘过）。固定五个，不可自定义。
 */
data class WxCallProp(
    val id: String,
    /** 提示词与 `[prop:]` 行里的名字（中文，与「视频通话提示词」槽位默认文案一致）。 */
    val promptName: String,
    /** assets 下的 Lottie 动画路径；空 = 走代码动效（[WX_CALL_PROP_POKE] / [WX_CALL_PROP_HEART]）。 */
    val asset: String,
    /** 特效层 / 选择浮层上的短标签（[S] 键，四语言，UI 侧用 [UiStrings.get] 现算）。 */
    val labelKey: String,
)

object WxCallProps {

    /** 全部道具（戳一戳 / 爱心 / 大锤 / 水枪 / 口红印），道具浮层按此顺序展示。 */
    val all: List<WxCallProp> = listOf(
        WxCallProp(WX_CALL_PROP_POKE, "戳一戳", "", S.wx_call_act_poke_label),
        WxCallProp(WX_CALL_PROP_HEART, "爱心", "", S.wx_call_act_heart_label),
        WxCallProp(WX_CALL_PROP_HAMMER, "大锤", "guide/wechat/call/hammer.json", S.wx_call_prop_hammer),
        WxCallProp(WX_CALL_PROP_SPLASH, "水枪", "guide/wechat/call/splash.json", S.wx_call_prop_splash),
        WxCallProp(WX_CALL_PROP_LIPS, "口红印", "guide/wechat/call/lips.json", S.wx_call_prop_lips),
    )

    fun byId(id: String): WxCallProp? = all.firstOrNull { it.id == id }

    /**
     * 宽松解析：`[prop:]` 行里来的名字可能是中文名、内部 id 或大小写变体——AI 没按教的
     * 写时尽量兜住，实在不认识的返回 null（消息照落，只是不播动画）。
     */
    fun resolve(nameOrId: String): WxCallProp? {
        val key = nameOrId.trim()
        if (key.isEmpty()) return null
        return all.firstOrNull { it.id.equals(key, ignoreCase = true) || it.promptName == key }
            ?: all.firstOrNull { it.promptName.contains(key) || key.contains(it.promptName) }
    }

    /**
     * 解析一条道具消息的 act（`prop:名字` 或 `prop:名字:次数`）→（道具，次数）。
     * 次数只对戳一戳有意义（连戳 N 下震 N 下）；解析不出按（null, 1）。
     */
    fun parseAct(act: String?): Pair<WxCallProp?, Int> {
        if (act == null || !act.startsWith(WX_CALL_ACT_PROP_PREFIX)) return null to 1
        val body = act.removePrefix(WX_CALL_ACT_PROP_PREFIX)
        val parts = body.split(':', '：')
        val count = parts.getOrNull(1)?.trim()?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        return resolve(parts.getOrNull(0).orEmpty()) to count
    }

    /** 拼一条道具消息的 act：`prop:名字`（次数 >1 带 `:N`）。 */
    fun actOf(prop: WxCallProp, count: Int = 1): String =
        WX_CALL_ACT_PROP_PREFIX + prop.promptName + if (count > 1) ":$count" else ""

    /** 道具消息进上下文的文本：`[prop:名字]`（戳一戳连发时带次数 `[prop:戳一戳:3]`）。 */
    fun textOf(prop: WxCallProp, count: Int = 1): String =
        "[prop:" + prop.promptName + (if (count > 1) ":$count" else "") + "]"
}
