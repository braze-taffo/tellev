package app.tellev.core.wechat

import java.math.BigDecimal
import java.text.SimpleDateFormat
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.util.Date
import java.util.Locale

/**
 * 钱包（[WechatData.wallet]）的纯函数全集：金额换算、零钱与收支明细的推导、初始化请求的
 * 材料与输出解析。推导结果只给用户看；手发的红包 / 转账用它校验零钱。请求编排见
 * [WechatComms.initializeWallet]。
 */
object WechatWalletOps {

    /** 单笔金额与三项总额的上限（分）：100 亿。 */
    const val CENTS_LIMIT = 1_000_000_000_000L

    /** 初始化补出的历史明细上限。 */
    const val HISTORY_LIMIT = 20

    /** 【微信里的收付款】材料最多带多少行（太旧的丢弃，最新的在前优先保留）。 */
    const val MONEY_LINE_LIMIT = 100

    private val AMOUNT = Regex("""(?:\d{1,20}|\d{1,3}(?:,\d{3}){1,6})(?:\.\d{1,2})?""")

    private val json = kotlinx.serialization.json.Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    // ----------------------------------------------------------------------
    // 金额换算
    // ----------------------------------------------------------------------

    /**
     * 「66.66」「¥500」「66.66元」→ 分。解不出、≤ 0、超过两位小数或超过 [CENTS_LIMIT]
     * 都返回 null：调用方按「金额无效」处理，不做近似。
     */
    fun centsOf(raw: String): Long? {
        val text = raw.trim().removePrefix("¥").removePrefix("￥").trim().removeSuffix("元").trim()
        if (text.isEmpty()) return null
        val value = text.toBigDecimalOrNull()
            ?: AMOUNT.find(text)?.value?.replace(",", "")?.toBigDecimalOrNull()
            ?: return null
        if (value <= BigDecimal.ZERO || value.scale() > 2) return null
        return runCatching { value.movePointRight(2).toBigInteger().longValueExact() }
            .getOrNull()
            ?.takeIf { it in 1..CENTS_LIMIT }
    }

    /** 分 → 消息 `amount` 字段的写法（「66.66」「500」），与解析红包 / 转账行的习惯一致。 */
    fun amountText(cents: Long): String {
        val yuan = BigDecimal.valueOf(cents, 2).stripTrailingZeros()
        return if (yuan.scale() <= 0) yuan.toBigInteger().toString() else yuan.toPlainString()
    }

    /** 分 → 展示金额（「¥1,234.56」）。 */
    fun format(cents: Long): String = String.format(Locale.US, "¥%,.2f", cents / 100.0)

    /**
     * 微信拼手气红包的随机拆分：[totalCents] 拆成 [count] 份（每份 ≥ 1 分），经典算法——
     * 剩余金额越大波动越大（每次在 [0.01, 剩余均值×2] 里抽），最后一份兜底收尾。count ≤ 1
     * 或总额拆不出 count 份时整份返回。发送瞬间调用一次并把结果存在消息上，之后一切
     * （AI 抢红包、领取详情）都只读这份序列，不再重摇。
     */
    fun luckyShares(totalCents: Long, count: Int, random: kotlin.random.Random = kotlin.random.Random): List<Long> {
        if (count <= 1) return if (totalCents > 0) listOf(totalCents) else emptyList()
        if (totalCents < count) return emptyList()
        val shares = mutableListOf<Long>()
        var remaining = totalCents
        var left = count
        while (left > 1) {
            val mean = remaining / left
            val share = random.nextLong(1L, 2L * mean + 1L).coerceAtMost(remaining - (left - 1L))
            shares += share
            remaining -= share
            left -= 1
        }
        shares += remaining
        return shares
    }

    /**
     * 总资产（含零钱的动态推导）＝ 初始总资产 − 初始时零钱锚点 + 当前零钱：非现金部分
     * 固定，现金部分实时跟每笔已入账收付联动（[balanceCents]），钱包页与材料口径一致。
     * 未初始化返回 null。手改总资产会重锚定（[WxWallet.cashAtInitCents] = 改时的零钱）。
     */
    fun totalAssetsCents(data: WechatData): Long? {
        val wallet = data.wallet ?: return null
        val balance = balanceCents(data) ?: return null
        return wallet.totalAssetsCents - wallet.cashAtInitCents + balance
    }

    /** 提示词与页面用的「零钱」一行；钱包未初始化返回「未初始化」。 */
    fun balanceLabel(data: WechatData): String {
        data.wallet ?: return "未初始化"
        return format(balanceCents(data) ?: 0L)
    }

    // ----------------------------------------------------------------------
    // 收支明细与零钱的推导
    // ----------------------------------------------------------------------

    /** 一条红包 / 转账消息的记账视图（[WechatWalletOps.entries] 的行）。 */
    data class Entry(
        val chatId: String,
        val messageId: String,
        val timeMillis: Long,
        /** [WX_MSG_REDPACKET] / [WX_MSG_TRANSFER]。 */
        val type: String,
        val cents: Long,
        /** true 收入 / false 支出。 */
        val incoming: Boolean,
        /** true 已计账；false 只展示不计（待领取 / 已退还）。 */
        val booked: Boolean,
        /** 「pending」待领取 / 「returned」已退还 / "" 无。 */
        val state: String,
        val counterparty: String,
    )

    /** 全部窗口的红包 / 转账，时间倒序（无时间的排最后）。 */
    fun entries(data: WechatData): List<Entry> =
        data.chats.flatMap { chat -> chat.messages.mapNotNull { entryOf(data, chat, it) } }
            .sortedWith(compareByDescending<Entry> { it.timeMillis })

    /**
     * 一条消息的记账视图；null = 与「我」的钱无关（金额解不出，群里别人转给别人，
     * 或拼手气红包被抢完而我没抢到）。规则：对方红包领取了才算收入——拼手气（不限
     * 发送人）只记我抢到的那一份；我的红包 / 转账发出即支出；对方转账我收了才算收入、
     * 退回与未处理只展示；群里转给第三人的与我的钱包无关。
     */
    fun entryOf(data: WechatData, chat: WxChat, msg: WxMessage): Entry? {
        val cents = centsOf(msg.amount) ?: return null
        val mine = msg.senderId == WX_ME
        val party = counterparty(data, chat, msg)
        fun entry(incoming: Boolean, booked: Boolean, state: String) = Entry(
            chatId = chat.id, messageId = msg.id, timeMillis = msg.createdAtMillis,
            type = msg.type, cents = cents, incoming = incoming, booked = booked,
            state = state, counterparty = party,
        )
        return when (msg.type) {
            WX_MSG_REDPACKET -> when {
                mine -> entry(incoming = false, booked = true, state = "")
                msg.shares.isNotEmpty() -> when {
                    // 拼手气（不管谁发）：只记我抢到的那一份；没份就不记账不列明细。
                    myClaimCents(msg) != null -> entry(incoming = true, booked = true, state = "")
                        .copy(cents = myClaimCents(msg) ?: 0L)
                    msg.actionState == WX_ACTION_CLAIMED -> null
                    else -> entry(incoming = true, booked = false, state = "pending")
                }
                msg.actionState == WX_ACTION_CLAIMED -> entry(incoming = true, booked = true, state = "")
                else -> entry(incoming = true, booked = false, state = "pending")
            }
            WX_MSG_TRANSFER -> when {
                // 我的转账发出即支出；对方退回了就退钱（不再记账），显示照旧标注。
                mine -> entry(incoming = false, booked = msg.actionState != WX_ACTION_RETURNED, state = "")
                    .copy(counterparty = msg.targetName.ifBlank { party })
                msg.targetName.isNotBlank() -> null
                msg.actionState == WX_ACTION_ACCEPTED -> entry(incoming = true, booked = true, state = "")
                msg.actionState == WX_ACTION_RETURNED -> entry(incoming = true, booked = false, state = "returned")
                else -> entry(incoming = true, booked = false, state = "pending")
            }
            else -> null
        }
    }

    /** 我在一条拼手气红包里抢到的金额（分）；没抢到为 null。 */
    private fun myClaimCents(msg: WxMessage): Long? =
        msg.claims.firstOrNull { it.contactId == WX_ME }?.cents

    /** 明细行的对方称呼：单聊 = 窗口对方；群聊 = 群名·发送人。 */
    private fun counterparty(data: WechatData, chat: WxChat, msg: WxMessage): String = when {
        chat.type != WX_CHAT_GROUP -> data.chatDisplayName(chat).ifBlank { "?" }
        else -> data.chatDisplayName(chat).ifBlank { "群聊" } + "·" + when {
            msg.senderId == WX_ME -> data.userInfo.nickname.ifBlank { "我" }
            else -> data.contact(msg.senderId)?.displayName() ?: msg.senderName.ifBlank { "?" }
        }
    }

/** 手机时间在同一轮内不一定前进。记录建账时已经纳入期初余额的同一时刻的消息。 */
    fun openingMessageIds(data: WechatData, clock: Long): Set<String> =
        data.chats.asSequence().flatMap { it.messages.asSequence() }
            .filter { it.createdAtMillis == clock && (it.type == WX_MSG_REDPACKET || it.type == WX_MSG_TRANSFER) }
            .mapTo(mutableSetOf()) { it.id }

    private fun balanceDelta(data: WechatData, wallet: WxWallet): Long =
        entries(data).sumOf { entry ->
            val afterOpening = entry.timeMillis > wallet.sinceMillis ||
                (entry.timeMillis == wallet.sinceMillis && wallet.openingMessageIds?.contains(entry.messageId) == false)
            if (!entry.booked || !afterOpening) 0L else if (entry.incoming) entry.cents else -entry.cents
        }

    /**
     * 零钱：初始基数 + 记账起点（[WxWallet.sinceMillis]）之后已计账的收付。之前的消息
     * 已含在基数里，不再重复扣加；删除消息、楼层改时间都会自然反映在这里。
     * null = 钱包未初始化。
     */
    fun balanceCents(data: WechatData): Long? {
        val wallet = data.wallet ?: return null
        return wallet.openingCents + balanceDelta(data, wallet)
    }

    /** 用户手改零钱后的新钱包：基数调整为「新值 − 起点之后的增减」，展示值立即等于输入。 */
    fun withEditedBalance(wallet: WxWallet, data: WechatData, newBalanceCents: Long): WxWallet {
        val delta = balanceDelta(data, wallet)
        return wallet.copy(openingCents = (newBalanceCents - delta).coerceIn(-CENTS_LIMIT, CENTS_LIMIT))
    }

    // ----------------------------------------------------------------------
    // 初始化请求的材料
    // ----------------------------------------------------------------------

    /** 【微信里的收付款】：全部窗口的红包 / 转账行（已领 / 已收 / 已退的状态标在后头），时间正序，最多 [MONEY_LINE_LIMIT] 行。 */
    fun moneyLines(data: WechatData): String {
        val stamp = { millis: Long -> WechatTimeFormat.fmt(millis, "u-MM-dd HH:mm", Locale.US) }
        val lines = mutableListOf<String>()
        for (chat in data.chats) {
            val head = if (chat.type == WX_CHAT_GROUP) "【群聊：${chat.groupName}】" else ""
            for (msg in chat.messages) {
                if (msg.type != WX_MSG_REDPACKET && msg.type != WX_MSG_TRANSFER) continue
                val tag = if (msg.type == WX_MSG_REDPACKET) "[红包]" else "[转账]"
                val name = when {
                    msg.senderId == WX_ME -> data.userInfo.nickname.ifBlank { "我" }
                    else -> data.contact(msg.senderId)?.displayName() ?: msg.senderName.ifBlank { msg.senderId }
                }
                val amount = msg.amount.takeIf { it.isNotBlank() }?.let { "${it}元" } ?: "金额不详"
                val note = listOf(
                    msg.targetName.takeIf { it.isNotBlank() }?.let { "转给$it" },
                    msg.note.takeIf { it.isNotBlank() },
                ).filterNotNull().joinToString("|")
                val state = when {
                    // 拼手气红包（不限发送人）：以「我」的视角标抢没抢到。
                    msg.type == WX_MSG_REDPACKET && msg.shares.isNotEmpty() -> when {
                        msg.actionState == WX_ACTION_CLAIMED -> myClaimCents(msg)?.let {
                            "（拼手气${msg.shares.size}份，我抢到${amountText(it)}元）"
                        } ?: "（拼手气${msg.shares.size}份，已抢完，我没抢到）"
                        else -> "（拼手气${msg.shares.size}份，已领${msg.claims.size}份）"
                    }
                    msg.actionState == WX_ACTION_CLAIMED -> "（已领取）"
                    msg.actionState == WX_ACTION_ACCEPTED -> "（已收款）"
                    msg.actionState == WX_ACTION_RETURNED -> "（已退还）"
                    else -> ""
                }
                val time = if (msg.createdAtMillis != 0L) "[${stamp(msg.createdAtMillis)}] " else ""
                lines += "$head$time$tag$name: $amount${if (note.isBlank()) "" else "|$note"}$state"
            }
        }
        return lines.takeLast(MONEY_LINE_LIMIT).joinToString("\n")
    }

/** 联系人名单段：昵称 + 关系，让历史明细里出现真实的人（备注是展示项，不进请求）。 */
    fun contactsText(data: WechatData): String = data.contacts
        .filter { !it.blocked }
        .joinToString("\n") { contact ->
            buildString {
                append("- ").append(contactPromptName(contact))
                val relation = WechatGreetingOps.contactRelationText(data, contact)
                if (relation.isNotBlank()) append("（${relation}）")
            }
        }

    // ----------------------------------------------------------------------
    // 初始化请求的输出解析
    // ----------------------------------------------------------------------

    /** 解析后的初始化结果（金额已是分）；[WechatComms.initializeWallet] 据此落盘。 */
    data class ParsedWallet(
        val balanceCents: Long,
        val totalAssetsCents: Long,
        val debtCents: Long,
        val summary: String,
        val history: List<WxWalletHistory>,
    )

/**
     * 解析模型的 JSON 输出：剥 think 块后取第一个 `{` 到最后一个 `}` 宽松解析。
     * **逐字段宽容读取**（[WechatJson]）：金额是数字 / "1286.5" / "¥1286.5" 都收；
     * 坏的历史条目只丢那一条（2026-12-25；此前整块 DTO 解码，一个坏条目会连累整个钱包）。
     * balance 解不出返回 null（没有零钱就没法建账）；totalAssets 解不出按 balance 兜底；
     * debt 解不出按 0。历史截 [HISTORY_LIMIT] 条。totalAssets 低于 balance 时抬到 balance。
     */
    fun parse(reply: String): ParsedWallet? {
        val cleaned = WechatReplyParser.THINK_BLOCK.replace(reply, " ")
        val start = cleaned.indexOf('{')
        if (start < 0) return null
        val end = cleaned.lastIndexOf('}')
        if (end <= start) return null
        val obj = runCatching { json.parseToJsonElement(cleaned.substring(start, end + 1)).jsonObject }
            .getOrNull() ?: return null
        val balance = centsOf(obj.text("balance")) ?: return null
        val total = (centsOf(obj.text("totalAssets")) ?: balance).coerceAtLeast(balance).coerceAtMost(CENTS_LIMIT)
        val debt = (centsOf(obj.text("debt")) ?: 0L).coerceAtMost(CENTS_LIMIT)
        val history = obj.elements("history").mapNotNull { element ->
            val entry = element as? JsonObject ?: return@mapNotNull null
            val cents = centsOf(entry.text("amount")) ?: return@mapNotNull null
            val title = entry.text("title").trim().take(24)
            if (title.isEmpty()) return@mapNotNull null
            WxWalletHistory(
                title = title,
                counterparty = entry.text("counterparty").trim().take(24),
                direction = if (entry.text("direction").trim().equals("out", ignoreCase = true)) {
                    WX_WALLET_OUT
                } else {
                    WX_WALLET_IN
                },
                cents = cents,
                timeMillis = WechatRelationshipOps.parseMilestoneTime(entry.text("time")),
            )
        }.take(HISTORY_LIMIT)
        return ParsedWallet(
            balanceCents = balance,
            totalAssetsCents = total,
            debtCents = debt,
            summary = obj.text("summary").trim().take(80),
            history = history,
        )
    }

    // ----------------------------------------------------------------------
    // 初始化请求的内置提示词（同攻略分析：中文常量，不走 i18n、不进提示词槽）
    // ----------------------------------------------------------------------

    private const val RULES = """你是「{{me}}」的账房。根据下面的材料，为「{{me}}」建立微信钱包的资产档案（给用户看的资产面板，不进入角色扮演）。

【原则】
1. 数额以「{{me}}」的身份为准：【用户描述】写明的职业、家境、生活状态是权威；没写的，按剧情和聊天记录里能看出的生活状态给一个普通合理的值，不夸张、不炫富。
2. balance 是 TA 此刻微信零钱里的余额。【微信里的收付款】列出的每一笔都发生在此之前，要已经体现在这个数里；列表为空就按身份合理给。
3. totalAssets ≥ balance：存款、理财、房、车折算后的全部家当。debt 是欠的钱（房贷、车贷、花呗、借款），没有就填 0。
4. history 写 5~15 条此前的日常收支（工资、生活费、房租、请客、红包、网购……），金额与身份匹配、方向正确；counterparty 优先用【联系人】里的名字，没有就用「公司」「房东」这类通称；time 用 yyyy-MM-dd，都要早于【当前时间】。
5. summary ≤ 40 字，一句话概括 TA 现在的经济状况。

【输出】只输出一个 JSON 对象，放在 ```json 代码块里，不要任何解释：
{
  "balance": 1286.5,
  "totalAssets": 52000,
  "debt": 3800,
  "summary": "工资月光，靠花呗周转",
  "history": [
    { "title": "12 月工资", "counterparty": "公司", "direction": "in", "amount": 8500, "time": "2026-12-10" }
  ]
}
amount 的单位是元；direction 只有 "in"（收入）和 "out"（支出）。"""

    /** 初始化请求的 system 提示词：规则 + 我 + 联系人 + 各段材料（空段整段不出）。 */
    fun buildSystemPrompt(
        me: WxUserInfo,
        contactsText: String,
        moneyText: String,
        characterContext: String,
        storyText: String,
        worldText: String,
        nowMillis: Long,
    ): String {
        val nick = me.nickname.ifBlank { "我" }
        val sb = StringBuilder(RULES.replace("{{me}}", nick))
        sb.append("\n\n【当前时间】\n")
            .append(WechatTimeFormat.fmt(nowMillis, "u-MM-dd HH:mm", Locale.US))
        sb.append("\n\n【用户描述】\n").append(nick)
        if (me.description.isNotBlank()) sb.append("\n").append(me.description.take(600))
        if (contactsText.isNotBlank()) sb.append("\n\n【联系人】\n").append(contactsText)
        if (moneyText.isNotBlank()) sb.append("\n\n【微信里的收付款】\n").append(moneyText)
        if (characterContext.isNotBlank()) sb.append("\n\n【剧情背景】\n").append(characterContext)
        if (storyText.isNotBlank()) sb.append("\n\n【最近剧情】\n").append(storyText)
        if (worldText.isNotBlank()) sb.append("\n\n【世界设定】\n").append(worldText)
        return sb.toString()
    }
}
