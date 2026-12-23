package app.tellev.core.wechat

/**
 * AI 代发（聊天窗口「+」→ AI 代发）的纯函数：模型的回复行 → 以「我」的身份落库的消息。
 * 只收「我」说的话（发送人为空 / 我的昵称 / 「我」）；红包 / 转账的金额与零钱在这里校验。
 * 图片不看内容档位（[mediaTier] 传 null），照常生成。请求编排见 [WechatComms.composeForMe]。
 */
object WechatProxySendOps {

    /** 一行被丢弃的原因。 */
    enum class DropReason {
        /** 模型替对方写了消息。 */
        NOT_ME,
        /** 红包 / 转账没有金额或金额无效。 */
        BAD_AMOUNT,
        /** 钱包还没初始化，无从记账也无处扣钱。 */
        NO_WALLET,
        /** 超过当前零钱。 */
        OVER_BALANCE,
    }

    data class Dropped(val reason: DropReason, val preview: String)

    data class Outcome(val messages: List<WxMessage>, val dropped: List<Dropped>)

    /** 这行算不算「我」说的话：空发送人、我的昵称（忽略大小写）、「我」、{{user}} 都算。 */
    fun isMine(sender: String?, myName: String): Boolean {
        if (sender.isNullOrBlank()) return true
        val name = sender.trim()
        if (name.equals(myName.trim(), ignoreCase = true)) return true
        return name == "我" ||
            name.equals("{{user}}", ignoreCase = true) ||
            name.equals("user", ignoreCase = true)
    }

    /**
     * 代发回复行 → 我的消息。时间没有写戳取 [clock]（全部同一时刻，与手发一致），写了就
     * 解析、且不早于窗口最后一条。图片 / 视频保留原标签以 pending 入库。钱包已初始化时
     * 按批次顺序校验红包 / 转账金额，超出零钱的那一条去掉、其余照发。
     */
    fun fromLines(
        chat: WxChat,
        data: WechatData,
        lines: List<WechatReplyParser.ParsedLine>,
        clock: Long,
    ): Outcome {
        val myName = data.userInfo.nickname.ifBlank { "User" }
        val dropped = mutableListOf<Dropped>()
        // 动作行（[领取红包] 等）是对方的动作，不是「我」的发言，代发直接忽略。
        val mine = lines.filter { line ->
            when {
                line.action.isNotEmpty() -> false
                isMine(line.sender, myName) -> true
                else -> {
                    dropped += Dropped(DropReason.NOT_ME, line.text.ifBlank { line.sender.orEmpty() }.take(24))
                    false
                }
            }
        }
        // 复用回复装配的整条链路：媒体段拆分、红包 / 转账 / 引用的字段、时间推进。
        // mediaTier = null：代发不看窗口的内容版本，模型写了图就发图。
        val assembled = WechatReplyAssembler.messagesFromLines(chat, data, mine, clock)
        var running = data.wallet?.let { WechatWalletOps.balanceCents(data) }
        val kept = mutableListOf<WxMessage>()
        for (msg in assembled) {
            if (msg.type == WX_MSG_REDPACKET || msg.type == WX_MSG_TRANSFER) {
                val cents = WechatWalletOps.centsOf(msg.amount)
                if (cents == null) {
                    dropped += Dropped(DropReason.BAD_AMOUNT, msg.note.ifBlank { msg.amount }.take(24))
                    continue
                }
                if (running == null) {
                    dropped += Dropped(DropReason.NO_WALLET, msg.note.ifBlank { msg.amount }.take(24))
                    continue
                }
                if (running - cents < 0L) {
                    dropped += Dropped(DropReason.OVER_BALANCE, msg.note.ifBlank { msg.amount }.take(24))
                    continue
                }
                running -= cents
            }
            kept += msg
        }
        // 一律是我的消息：发送人展示名清空（按 WX_ME 显示），fromAi 标记模型代写。
        val messages = kept.map { it.copy(senderId = WX_ME, senderName = "", fromAi = true) }
        return Outcome(messages, dropped)
    }
}
