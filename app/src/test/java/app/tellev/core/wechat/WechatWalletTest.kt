package app.tellev.core.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 钱包纯函数的规则测试：金额换算、零钱与明细推导、手改基数、初始化输出的解析。
 */
class WechatWalletTest {

    private fun data(
        vararg chats: WxChat,
        wallet: WxWallet? = null,
        contacts: List<WxContact> = emptyList(),
        nickname: String = "我",
    ): WechatData = WechatData(
        userInfo = WxUserInfo(nickname = nickname),
        contacts = contacts,
        chats = chats.toList(),
        wallet = wallet,
    )

    private fun singleChat(vararg messages: WxMessage, contactId: String = "c1") =
        WxChat(id = "chat1", type = WX_CHAT_SINGLE, contactId = contactId, messages = messages.toList())

    private fun contact(id: String = "c1", name: String = "她") =
        WxContact(id = id, nickname = name)

    private fun moneyMessage(
        senderId: String,
        type: String,
        amount: String,
        time: Long = 1000L,
        actionState: String = "",
        targetName: String = "",
    ) = WxMessage(
        id = "m-$senderId-$type-$time",
        senderId = senderId,
        type = type,
        amount = amount,
        createdAtMillis = time,
        actionState = actionState,
        targetName = targetName,
    )

    // ----------------------------------------------------------------------
    // 金额换算
    // ----------------------------------------------------------------------

    @Test
    fun centsOfParsesCommonWritings() {
        assertEquals(6666L, WechatWalletOps.centsOf("66.66"))
        assertEquals(50000L, WechatWalletOps.centsOf("500"))
        assertEquals(6666L, WechatWalletOps.centsOf("66.66元"))
        assertEquals(50000L, WechatWalletOps.centsOf("¥500"))
        assertEquals(50000L, WechatWalletOps.centsOf("￥500"))
        assertEquals(60L, WechatWalletOps.centsOf("0.6"))
        assertEquals(850000L, WechatWalletOps.centsOf("8500.0"))
    }

    @Test
    fun centsOfRejectsInvalid() {
        assertNull(WechatWalletOps.centsOf(""))
        assertNull(WechatWalletOps.centsOf("abc"))
        assertNull(WechatWalletOps.centsOf("0"))
        assertNull(WechatWalletOps.centsOf("-5"))
        assertNull(WechatWalletOps.centsOf("1.234"))
        assertNull(WechatWalletOps.centsOf("2.00 and 6.00"))
        assertNull(WechatWalletOps.centsOf("1e9"))
        assertNull(WechatWalletOps.centsOf("3,00"))
        assertEquals(123456L, WechatWalletOps.centsOf("¥1,234.56"))
        assertNull(WechatWalletOps.centsOf(WechatWalletOps.CENTS_LIMIT.toBigDecimal().toString()))
    }

    @Test
    fun amountTextRoundTrips() {
        assertEquals("66.66", WechatWalletOps.amountText(6666L))
        assertEquals("500", WechatWalletOps.amountText(50000L))
        assertEquals("6666", WechatWalletOps.amountText(666600L))
    }

    // ----------------------------------------------------------------------
    // 零钱推导
    // ----------------------------------------------------------------------

    @Test
    fun aPaymentInTheOpeningMinuteIsChargedExactlyOnce() {
        val old = moneyMessage(WX_ME, WX_MSG_REDPACKET, "5", time = 800L)
        val new = moneyMessage(WX_ME, WX_MSG_TRANSFER, "6", time = 800L)
        val initial = data(singleChat(old))
        val wallet = WxWallet(openingCents = 1000L, sinceMillis = 800L,
            openingMessageIds = WechatWalletOps.openingMessageIds(initial, 800L))
        val paid = data(singleChat(old, new), wallet = wallet)
        assertEquals(400L, WechatWalletOps.balanceCents(paid))
        val edited = WechatWalletOps.withEditedBalance(wallet, paid, 600L)
        assertEquals(600L, WechatWalletOps.balanceCents(paid.copy(wallet = edited)))
        assertEquals(1000L, WechatWalletOps.balanceCents(paid.copy(wallet = wallet.copy(openingMessageIds = null))))
    }

    @Test
    fun balanceIsNullWithoutWallet() {
        val d = data(singleChat(moneyMessage("c1", WX_MSG_REDPACKET, "66.66")), wallet = null)
        assertNull(WechatWalletOps.balanceCents(d))
    }

    @Test
    fun balanceCountsOnlyPostSinceBookedEntries() {
        val wallet = WxWallet(openingCents = 10_000L, sinceMillis = 500L)
        val d = data(
            singleChat(
                // 起点之前：对方红包已领（已含在基数里）、我的转账（同）
                moneyMessage("c1", WX_MSG_REDPACKET, "66.66", time = 100L, actionState = WX_ACTION_CLAIMED),
                moneyMessage(WX_ME, WX_MSG_TRANSFER, "500", time = 200L),
                // 起点之后：领了的红包 +，未领的 0，我发的红包 −，收了的转账 +
                moneyMessage("c1", WX_MSG_REDPACKET, "66.66", time = 600L, actionState = WX_ACTION_CLAIMED),
                moneyMessage("c1", WX_MSG_REDPACKET, "66.66", time = 610L),
                moneyMessage(WX_ME, WX_MSG_REDPACKET, "20", time = 620L),
                moneyMessage("c1", WX_MSG_TRANSFER, "88", time = 630L, actionState = WX_ACTION_ACCEPTED),
                // 起点之后：退还的转账不算
                moneyMessage("c1", WX_MSG_TRANSFER, "1000", time = 640L, actionState = WX_ACTION_RETURNED),
            ),
            wallet = wallet,
        )
        // ¥100 + 66.66 − 20 + 88 = ¥234.66
        assertEquals(23466L, WechatWalletOps.balanceCents(d))
    }

    @Test
    fun myTransferInGroupAndPeerToPeerTransferAreExcluded() {
        val wallet = WxWallet(openingCents = 0L, sinceMillis = 0L)
        val group = WxChat(
            id = "g1", type = WX_CHAT_GROUP, groupName = "群",
            memberIds = listOf(WX_ME, "c1", "c2"),
            messages = listOf(
                // 群里 c1 转给 c2：与我的钱包无关，不入明细
                moneyMessage("c1", WX_MSG_TRANSFER, "100", time = 100L, targetName = "c2"),
            ),
        )
        val d = data(group, wallet = wallet, contacts = listOf(contact("c1", "甲"), contact("c2", "乙")))
        assertEquals(0L, WechatWalletOps.balanceCents(d))
        assertEquals(0, WechatWalletOps.entries(d).size)
    }

    @Test
    fun luckyRedpacketsBookOnlyMyOwnShare() {
        val wallet = WxWallet(openingCents = 0L, sinceMillis = 0L)
        fun sharePacket(senderId: String, claims: List<WxPacketClaim>, actionState: String = "") =
            moneyMessage(senderId, WX_MSG_REDPACKET, "10", time = 1000L)
                .copy(shares = listOf(600L, 400L), claims = claims, actionState = actionState)
        // 我抢了一份：只记那一份（6 元）；别人抢的与我无关
        val iGrabbed = sharePacket("c1", listOf(WxPacketClaim(WX_ME, "我", 600L)))
        assertEquals(600L, WechatWalletOps.balanceCents(data(singleChat(iGrabbed), wallet = wallet)))
        // 别人抢了一份、红包还开着：不记账，明细里挂着「待领取」
        val open = sharePacket("c1", listOf(WxPacketClaim("c1", "她", 600L)))
        assertEquals(0L, WechatWalletOps.balanceCents(data(singleChat(open), wallet = wallet)))
        val openEntry = WechatWalletOps.entries(data(singleChat(open), wallet = wallet)).single()
        assertTrue(openEntry.booked.not())
        // 被抢完而我没份：不列明细、不记账
        val soldOut = sharePacket("c1", listOf(WxPacketClaim("c1", "她", 600L)), actionState = WX_ACTION_CLAIMED)
        assertEquals(0, WechatWalletOps.entries(data(singleChat(soldOut), wallet = wallet)).size)
        assertEquals(0L, WechatWalletOps.balanceCents(data(singleChat(soldOut), wallet = wallet)))
        // 我发的照旧全额支出
        val mine = sharePacket(WX_ME, emptyList())
        assertEquals(-1000L, WechatWalletOps.balanceCents(data(singleChat(mine), wallet = wallet)))
    }

    @Test
    fun moneyLinesDescribesLuckyPacketStates() {
        val group = WxChat(id = "g1", type = WX_CHAT_GROUP, groupName = "群", memberIds = listOf(WX_ME, "c1"))
        fun packet(senderId: String, claims: List<WxPacketClaim>, actionState: String = "") =
            moneyMessage(senderId, WX_MSG_REDPACKET, "10", time = 1000L)
                .copy(shares = listOf(600L, 400L), claims = claims, actionState = actionState)
        val d = data(group.copy(messages = listOf(
            packet("c1", emptyList()),
            packet("c1", listOf(WxPacketClaim("c1", "她", 600L))),
            packet("c1", listOf(WxPacketClaim("c1", "她", 600L)), actionState = WX_ACTION_CLAIMED),
            packet(WX_ME, listOf(WxPacketClaim(WX_ME, "我", 400L)), actionState = WX_ACTION_CLAIMED),
        )), wallet = WxWallet(openingCents = 0L, sinceMillis = 0L))
        val lines = WechatWalletOps.moneyLines(d).lines()
        assertTrue(lines[0].contains("（拼手气2份，已领0份）"))
        assertTrue(lines[1].contains("（拼手气2份，已领1份）"))
        assertTrue(lines[2].contains("（拼手气2份，已抢完，我没抢到）"))
        assertTrue(lines[3].contains("（拼手气2份，我抢到4元）"))
    }

    @Test
    fun deletingMessageUpdatesBalance() {
        val wallet = WxWallet(openingCents = 0L, sinceMillis = 0L)
        val claimed = moneyMessage("c1", WX_MSG_REDPACKET, "66.66", time = 600L, actionState = WX_ACTION_CLAIMED)
        val with = data(singleChat(claimed), wallet = wallet)
        assertEquals(6666L, WechatWalletOps.balanceCents(with))
        val without = with.copy(chats = with.chats.map { it.copy(messages = it.messages.filterNot { m -> m.id == claimed.id }) })
        assertEquals(0L, WechatWalletOps.balanceCents(without))
    }

    @Test
    fun editingBalanceRebasesOpening() {
        val wallet = WxWallet(openingCents = 10_000L, sinceMillis = 500L)
        val d = data(singleChat(moneyMessage("c1", WX_MSG_REDPACKET, "66.66", time = 600L, actionState = WX_ACTION_CLAIMED)), wallet = wallet)
        // 展示值 106.66，手改成 200：基数退到 133.34，重算后仍是 200。
        val edited = WechatWalletOps.withEditedBalance(wallet, d, 200_00L)
        assertEquals(133_34L, edited.openingCents)
        assertEquals(200_00L, WechatWalletOps.balanceCents(d.copy(wallet = edited)))
    }

    // ----------------------------------------------------------------------
    // 明细
    // ----------------------------------------------------------------------

    @Test
    fun entriesSortNewestFirstAndCarryStates() {
        val wallet = WxWallet(openingCents = 0L, sinceMillis = 0L)
        val d = data(
            singleChat(
                moneyMessage("c1", WX_MSG_REDPACKET, "66.66", time = 100L),
                moneyMessage(WX_ME, WX_MSG_REDPACKET, "20", time = 300L),
                moneyMessage("c1", WX_MSG_TRANSFER, "88", time = 200L, actionState = WX_ACTION_ACCEPTED),
            ),
            wallet = wallet,
            contacts = listOf(contact()),
        )
        val entries = WechatWalletOps.entries(d)
        assertEquals(listOf(300L, 200L, 100L), entries.map { it.timeMillis })
        // 我的红包：支出、已计账
        assertEquals(false to true, entries[0].incoming to entries[0].booked)
        // 收了的转账：收入
        assertEquals(true to true, entries[1].incoming to entries[1].booked)
        // 未领的红包：收入方向、只展示
        assertEquals(true to false, entries[2].incoming to entries[2].booked)
        assertEquals("pending", entries[2].state)
        assertEquals("她", entries[2].counterparty)
    }

    // ----------------------------------------------------------------------
    // 初始化输出解析
    // ----------------------------------------------------------------------

    @Test
    fun parseReadsJsonBlock() {
        val reply = """```json
            {
              "balance": 1286.5,
              "totalAssets": 52000,
              "debt": 3800,
              "summary": "工资月光，靠花呗周转",
              "history": [
                { "title": "12 月工资", "counterparty": "公司", "direction": "in", "amount": 8500, "time": "2026-12-10 10:00" },
                { "title": "房租", "counterparty": "房东", "direction": "out", "amount": 2000, "time": "2026-12-01" },
                { "title": "", "amount": 1, "direction": "in" },
                { "title": "坏条目", "amount": "abc", "direction": "in" }
              ]
            }
            ```"""
        val parsed = WechatWalletOps.parse(reply)
        assertNotNull(parsed)
        parsed!!
        assertEquals(128650L, parsed.balanceCents)
        assertEquals(5200000L, parsed.totalAssetsCents)
        assertEquals(380000L, parsed.debtCents)
        assertEquals("工资月光，靠花呗周转", parsed.summary)
        assertEquals(2, parsed.history.size)
        assertEquals(WX_WALLET_IN, parsed.history[0].direction)
        assertEquals(WX_WALLET_OUT, parsed.history[1].direction)
        assertEquals(0L, parsed.history[0].timeMillis % 60000L)
        assertTrue(parsed.history[0].timeMillis > 0L)
    }

    @Test
    fun parseToleratesNumbersAndMissingFields() {
        val parsed = WechatWalletOps.parse("""{"balance": 300, "history": []}""")
        assertNotNull(parsed)
        parsed!!
        assertEquals(30000L, parsed.balanceCents)
        // totalAssets 缺失按零钱兜底，debt 缺失按 0。
        assertEquals(30000L, parsed.totalAssetsCents)
        assertEquals(0L, parsed.debtCents)
    }

    @Test
    fun parseFailsWithoutBalanceOrJson() {
        assertNull(WechatWalletOps.parse("没有 JSON"))
        assertNull(WechatWalletOps.parse("""{"summary": "只有说明"}"""))
        assertNull(WechatWalletOps.parse("""{"balance": "abc"}"""))
    }

    // ----------------------------------------------------------------------
    // 材料拼装
    // ----------------------------------------------------------------------

    @Test
    fun systemPromptCarriesMaterialSections() {
        val d = data(
            singleChat(
                moneyMessage("c1", WX_MSG_REDPACKET, "66.66", time = 100L, actionState = WX_ACTION_CLAIMED),
            ),
            contacts = listOf(contact()),
            nickname = "阿泽",
        )
        val prompt = WechatWalletOps.buildSystemPrompt(
            me = d.userInfo,
            contactsText = WechatWalletOps.contactsText(d),
            moneyText = WechatWalletOps.moneyLines(d),
            characterContext = "主角设定角色：她",
            storyText = "[第 1 层] 她: 你好",
            worldText = "世界设定文本",
            nowMillis = 1_700_000_000_000L,
        )
        assertTrue(prompt.contains("「阿泽」"))
        assertTrue(prompt.contains("【用户描述】"))
        assertTrue(prompt.contains("【联系人】"))
        assertTrue(prompt.contains("【微信里的收付款】"))
        assertTrue(prompt.contains("[红包]她: 66.66元（已领取）"))
        assertTrue(prompt.contains("【剧情背景】"))
        assertTrue(prompt.contains("【最近剧情】"))
        assertTrue(prompt.contains("【世界设定】"))
    }

    @Test
    fun emptySectionsAreDropped() {
        val d = data(wallet = null)
        val prompt = WechatWalletOps.buildSystemPrompt(
            me = d.userInfo, contactsText = "", moneyText = "",
            characterContext = "", storyText = "", worldText = "", nowMillis = 1L,
        )
        // 规则正文里会提到【微信里的收付款】，空段判断用只出现在材料段里的标题。
        assertTrue(!prompt.contains("【最近剧情】"))
        assertTrue(!prompt.contains("【剧情背景】"))
    }

    // ----------------------------------------------------------------------
    // 拼手气拆分与总资产联动
    // ----------------------------------------------------------------------

    @Test
    fun luckySharesSplitsIntoCountPositiveParts() {
        val shares = WechatWalletOps.luckyShares(888L, 5, kotlin.random.Random(42))
        assertEquals(5, shares.size)
        assertTrue(shares.all { it >= 1L })
        assertEquals(888L, shares.sum())
        // 一份 = 整额；总额拆不满份数返回空
        assertEquals(listOf(888L), WechatWalletOps.luckyShares(888L, 1, kotlin.random.Random(42)))
        assertTrue(WechatWalletOps.luckyShares(3L, 5, kotlin.random.Random(42)).isEmpty())
    }

    @Test
    fun luckySharesIsDeterministicPerSeedAndVaryingAcrossSeeds() {
        val a = WechatWalletOps.luckyShares(10_000L, 10, kotlin.random.Random(1))
        assertEquals(a, WechatWalletOps.luckyShares(10_000L, 10, kotlin.random.Random(1)))
        assertTrue(a != WechatWalletOps.luckyShares(10_000L, 10, kotlin.random.Random(2)))
    }

    @Test
    fun totalAssetsTracksBalance() {
        val wallet = WxWallet(openingCents = 10_000L, cashAtInitCents = 10_000L, totalAssetsCents = 52_000L, sinceMillis = 0L)
        // 初始：52_000 − 10_000 + 10_000 = 52_000
        assertEquals(52_000L, WechatWalletOps.totalAssetsCents(data(singleChat(), wallet = wallet)))
        // 发 20 元红包后：零钱 8_000，总资产 50_000（现金部分联动）
        val spent = data(singleChat(moneyMessage(WX_ME, WX_MSG_REDPACKET, "20", time = 100L)), wallet = wallet)
        assertEquals(50_000L, WechatWalletOps.totalAssetsCents(spent))
        // 再收一个 66.66 的红包：50_000 + 66.66
        val got = data(
            singleChat(
                moneyMessage(WX_ME, WX_MSG_REDPACKET, "20", time = 100L),
                moneyMessage("c1", WX_MSG_REDPACKET, "66.66", time = 200L, actionState = WX_ACTION_CLAIMED),
            ),
            wallet = wallet,
        )
        assertEquals(56_666L, WechatWalletOps.totalAssetsCents(got))
        assertNull(WechatWalletOps.totalAssetsCents(data(singleChat(), wallet = null)))
    }

    @Test
    fun myReturnedTransferIsRefunded() {
        val wallet = WxWallet(openingCents = 10_000L, sinceMillis = 0L)
        val d = data(
            singleChat(
                moneyMessage(WX_ME, WX_MSG_TRANSFER, "5", time = 100L),
                moneyMessage(WX_ME, WX_MSG_TRANSFER, "2", time = 200L, actionState = WX_ACTION_RETURNED),
            ),
            wallet = wallet,
        )
        // 退回的不再扣钱：10_000 − 500 = 9_500
        assertEquals(9_500L, WechatWalletOps.balanceCents(d))
    }
}
