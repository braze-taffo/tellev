package app.tellev.core.wechat

import app.tellev.core.provider.ProviderConfig

/**
 * 一轮微信回复的策略（docs/WECHAT_CONVERSATION_UNIFY_DESIGN.md §17.3）：正式聊天 / 视频通话
 * 与陌生人临时会话的差异收在实现里，`WechatComms.runRound` 保留共享骨架（provider 门禁、
 * 待回复判定、生成、落库校验、话题卡、结果拼装）。策略实现都是 WechatComms 的私有内部类，
 * 能直接访问生成与落库管线；接口只描述骨架要向策略要什么。
 */
internal interface ChatRoundStrategy {

    /** 本轮回复落在哪个会话。 */
    val chatId: String

    /** 本轮读写历史的会话；null = 会话不存在（骨架报「会话不存在」）。 */
    fun resolveChat(data: WechatData): WxChat? = data.chat(chatId)

    /** 本轮的待回复用户消息（触发语境与「没有新消息」判定都看它）。 */
    fun latestMessages(chat: WxChat): List<WxMessage>

    /** 没有待回复消息也允许成轮（通话接通首轮由触发语境驱动）。 */
    val allowEmptyLatest: Boolean get() = false

    /** 话题卡开关（2026-12-27 窗口级）：会话自己的 [WxChat.topicCards] 优先，null 跟随全局默认；通话另有全局开关。 */
    fun topicCardsOn(settings: WechatSettings, chat: WxChat): Boolean

    /** 组装请求并生成回复全文；失败返回 [RoundGeneration.Failed]（整轮失败，文案给 UI）。 */
    suspend fun generate(
        data: WechatData,
        settings: WechatSettings,
        chat: WxChat,
        clock: Long,
        config: ProviderConfig,
        topicCardsOn: Boolean,
    ): RoundGeneration

    /**
     * 回复落库与副作用（媒体 / 帧 / 来电等），返回结果要透出的字段。[windowOpen] 读的是
     * 回复**落地**时刻（生成要几秒，用户可能已经离开窗口）。
     */
    suspend fun apply(
        data: WechatData,
        settings: WechatSettings,
        chat: WxChat,
        clock: Long,
        reply: String,
        parsed: List<WechatReplyParser.ParsedLine>,
        windowOpen: () -> Boolean,
    ): RoundApply

    /** 回复落地后是否推进共享时钟（正式聊天 true；临时会话保持现状 false）。 */
    val advanceClock: Boolean get() = true
}

/** 一次生成的结果：全文，或带给 UI 的失败文案。 */
internal sealed interface RoundGeneration {
    data class Reply(val text: String) : RoundGeneration
    data class Failed(val error: String) : RoundGeneration
}

/** 落库副作用的结果（[WechatComms.CallRoundResult] 的附加字段；临时会话只用到 added / actedOnly）。 */
internal data class RoundApply(
    val added: List<WxMessage>,
    /** 纯动作回复（只写 [领取红包] / [挂断] 等）：没有消息行也算成功的一轮。 */
    val actedOnly: Boolean,
    val hangup: Boolean = false,
    val incomingCall: Boolean = false,
    val framePrompt: String? = null,
    val frameXrayPrompt: String? = null,
    val frameDeclare: String = "",
    val frameFallback: Boolean = false,
)
