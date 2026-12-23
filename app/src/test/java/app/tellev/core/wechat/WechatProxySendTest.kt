package app.tellev.core.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AI 代发的解析与校验规则测试：发送人判定、七种类型的落库、金额与零钱校验。
 */
class WechatProxySendTest {

    private val contact = WxContact(id = "c1", nickname = "她")
    private val data = WechatData(
        userInfo = WxUserInfo(nickname = "阿泽"),
        contacts = listOf(contact),
        chats = listOf(WxChat(id = "chat1", type = WX_CHAT_SINGLE, contactId = "c1")),
    )
    private val chat = data.chats.first()

    private fun run(reply: String, data: WechatData = this.data, clock: Long = 1000L) =
        WechatProxySendOps.fromLines(chat, data, WechatReplyParser.parseLines(reply), clock)

    private fun lines(reply: String) = WechatReplyParser.parseLines(reply)

    // ----------------------------------------------------------------------
    // 发送人判定
    // ----------------------------------------------------------------------

    @Test
    fun isMineAcceptsBlankMyNameAndCommonSpellings() {
        assertTrue(WechatProxySendOps.isMine(null, "阿泽"))
        assertTrue(WechatProxySendOps.isMine("", "阿泽"))
        assertTrue(WechatProxySendOps.isMine("阿泽", "阿泽"))
        assertTrue(WechatProxySendOps.isMine("我", "阿泽"))
        assertTrue(WechatProxySendOps.isMine("{{user}}", "阿泽"))
        assertTrue(WechatProxySendOps.isMine("User", "user"))
        assertTrue(!WechatProxySendOps.isMine("她", "阿泽"))
    }

    @Test
    fun foreignSenderLinesAreDropped() {
        val outcome = run("[文本]她: 你好呀\n[文本]我: 在忙")
        assertEquals(1, outcome.messages.size)
        assertEquals(listOf(WechatProxySendOps.DropReason.NOT_ME), outcome.dropped.map { it.reason })
    }

    // ----------------------------------------------------------------------
    // 落库：一律是我的消息
    // ----------------------------------------------------------------------

    @Test
    fun messagesAreForcedToMe() {
        val outcome = run("[文本]我: 刚下课\n[语音]我: 累死了")
        assertEquals(2, outcome.messages.size)
        for (msg in outcome.messages) {
            assertEquals(WX_ME, msg.senderId)
            assertEquals("", msg.senderName)
            assertEquals(true, msg.fromAi)
        }
        assertEquals(1000L, outcome.messages[0].createdAtMillis)
        assertEquals(WX_MSG_VOICE, outcome.messages[1].type)
    }

    @Test
    fun textSplitsInnerThought() {
        val outcome = run("[文本]我: 谁想你了[内心]刚才还在翻你的朋友圈")
        assertEquals(1, outcome.messages.size)
        assertEquals("谁想你了", outcome.messages[0].text)
        assertEquals("刚才还在翻你的朋友圈", outcome.messages[0].inner)
    }

    @Test
    fun imageLinesStayPendingWithDeclare() {
        val outcome = run(
            "[图片]我: [img_Declare]栗色长发的我在玄关自拍[/img_Declare][image]a mirror selfie, warm indoor light[/image]",
        )
        assertEquals(1, outcome.messages.size)
        val msg = outcome.messages[0]
        assertEquals(WX_MSG_IMAGE, msg.type)
        assertEquals(WX_MEDIA_PENDING, msg.mediaStatus)
        assertEquals("栗色长发的我在玄关自拍", msg.declare)
        assertTrue(msg.text.contains("[image]"))
    }

    @Test
    fun redpacketAndTransferCarryPayload() {
        val withWallet = data.copy(wallet = WxWallet(openingCents = 1_000_00L, sinceMillis = 0L))
        val outcome = run("[红包]我: 66.66元|拿去喝奶茶\n[转账]我: 500元|这个月的房租", data = withWallet)
        assertEquals(WX_MSG_REDPACKET, outcome.messages[0].type)
        assertEquals("66.66", outcome.messages[0].amount)
        assertEquals("拿去喝奶茶", outcome.messages[0].note)
        assertEquals(WX_MSG_TRANSFER, outcome.messages[1].type)
        assertEquals("500", outcome.messages[1].amount)
    }

    @Test
    fun groupRedpacketSplitsSharesLikeHandSentOnes() {
        // 代发的群红包也走落库拆份额：写了份数按份数拆，没写就是 1 份。
        val group = WxChat(id = "g1", type = WX_CHAT_GROUP, groupName = "群", memberIds = listOf(WX_ME, "c1"))
        val groupData = data.copy(chats = listOf(group), wallet = WxWallet(openingCents = 1_000_00L, sinceMillis = 0L))
        val counted = WechatProxySendOps.fromLines(
            group, groupData, lines("[红包]我: 8.88元|2份|沾沾喜气"), 1000L,
        ).messages.single()
        assertEquals(2, counted.shares.size)
        assertEquals(888L, counted.shares.sum())
        val plain = WechatProxySendOps.fromLines(
            group, groupData, lines("[红包]我: 8.88元|沾沾喜气"), 1000L,
        ).messages.single()
        assertEquals(listOf(888L), plain.shares)
    }

    @Test
    fun quoteLineResolvesQuotedSender() {
        val outcome = run("[引用]我: 她: 在吗|在的在的")
        assertEquals(1, outcome.messages.size)
        val msg = outcome.messages[0]
        assertEquals(WX_MSG_QUOTE, msg.type)
        assertEquals("c1", msg.quoteSenderId)
        assertEquals("在吗", msg.quoteText)
        assertEquals("在的在的", msg.text)
    }

    @Test
    fun stampedTimesResolveAgainstClockAndStayMonotonic() {
        val outcome = run("[23:10] [文本]我: 早\n[23:12] [文本]我: 中午一起吃饭？", clock = 1000L)
        assertTrue(outcome.messages[0].createdAtMillis > 0L)
        assertTrue(outcome.messages[1].createdAtMillis >= outcome.messages[0].createdAtMillis)
    }

    // ----------------------------------------------------------------------
    // 金额与零钱校验
    // ----------------------------------------------------------------------

    @Test
    fun moneyLinesWithBadAmountAreDropped() {
        val outcome = run("[红包]我: 拿去花\n[文本]我: 文字还在")
        assertEquals(1, outcome.messages.size)
        assertEquals(listOf(WechatProxySendOps.DropReason.BAD_AMOUNT), outcome.dropped.map { it.reason })
    }

    @Test
    fun withoutWalletMoneyLinesAreDropped() {
        val outcome = run("[转账]我: 999999元|全给你", data = data)
        assertTrue(outcome.messages.isEmpty())
        assertEquals(listOf(WechatProxySendOps.DropReason.NO_WALLET), outcome.dropped.map { it.reason })
    }

    @Test
    fun overBalanceLinesAreDroppedAndCheckedInBatchOrder() {
        val wallet = WxWallet(openingCents = 100_00L, sinceMillis = 0L, totalAssetsCents = 100_00L)
        val walletData = data.copy(
            wallet = wallet,
            chats = listOf(
                WxChat(id = "chat1", type = WX_CHAT_SINGLE, contactId = "c1", messages = emptyList()),
            ),
        )
        val outcome = run("[转账]我: 60元|先转一笔\n[红包]我: 50元|再来一个", data = walletData)
        // 60 发出后剩 40，50 超出被丢。
        assertEquals(1, outcome.messages.size)
        assertEquals("60", outcome.messages[0].amount)
        assertEquals(listOf(WechatProxySendOps.DropReason.OVER_BALANCE), outcome.dropped.map { it.reason })
    }

    @Test
    fun exactlyBalancePasses() {
        val wallet = WxWallet(openingCents = 50_00L, sinceMillis = 0L)
        val walletData = data.copy(wallet = wallet)
        val outcome = run("[红包]我: 50元|刚好全部", data = walletData)
        assertEquals(1, outcome.messages.size)
        assertTrue(outcome.dropped.isEmpty())
    }

    // ----------------------------------------------------------------------
    // 提示词槽位与请求拼装
    // ----------------------------------------------------------------------

    @Test
    fun proxySendSlotIsNotTieredAndHasBuiltInText() {
        assertTrue(!WechatPromptSlot.PROXY_SEND.tiered)
        assertTrue(WechatPromptSlot.PROXY_SEND.defaultText().contains("[图片]"))
        assertEquals("proxySend", WechatPromptSlot.PROXY_SEND.id)
    }

    @Test
    fun systemPromptCarriesRulesInfoAndMaterials() {
        val settings = WechatSettings()
        val prompt = WechatPromptKit.buildProxySendSystemPrompt(
            settings = settings,
            data = data,
            chat = chat,
            worldText = "世界书文本",
            storyContext = "最近剧情文本",
            characterContext = "主角设定",
            nowMillis = 1_700_000_000_000L,
            historyText = "[2026-12-14 10:00] [文本]她: 在吗",
        )
        assertTrue(prompt.contains("AI 代发") || prompt.contains("代写"))
        assertTrue(prompt.contains("【基本信息】"))
        assertTrue(prompt.contains("零钱：未初始化"))
        assertTrue(prompt.contains("【聊天记录】"))
        assertTrue(prompt.contains("【聊天对象】"))
        assertTrue(prompt.contains("她"))
        assertTrue(prompt.contains("【剧情背景】"))
        assertTrue(prompt.contains("【最近剧情】"))
        assertTrue(prompt.contains("【世界设定】"))
    }

    @Test
    fun systemPromptShowsWalletBalance() {
        val walletData = data.copy(wallet = WxWallet(openingCents = 12_345L, sinceMillis = 0L))
        val prompt = WechatPromptKit.buildProxySendSystemPrompt(
            settings = WechatSettings(),
            data = walletData,
            chat = chat,
            worldText = "",
            storyContext = "",
            characterContext = "",
            nowMillis = 1L,
        )
        assertTrue(prompt.contains("¥123.45"))
    }

    @Test
    fun parseLinesOfProxyReplyIgnoreTimeTags() {
        // 模型多带了时间标签也不该把它当消息。
        val parsed = lines("<CurrentDateTime>2026-12-14 10:30</CurrentDateTime>\n[文本]我: 到了")
        assertEquals(1, parsed.size)
        assertNull(parsed[0].time)
    }

    // ----------------------------------------------------------------------
    // 钱包未初始化与余额校验
    // ----------------------------------------------------------------------

    @Test
    fun moneyLinesAreDroppedWithoutWallet() {
        val poor = data.copy(wallet = null)
        val outcome = run("[红包]我: 8.88元|沾沾喜气\n[转账]我: 50元|给你", data = poor)
        assertTrue(outcome.messages.none { it.type == WX_MSG_REDPACKET || it.type == WX_MSG_TRANSFER })
        assertEquals(
            listOf(WechatProxySendOps.DropReason.NO_WALLET, WechatProxySendOps.DropReason.NO_WALLET),
            outcome.dropped.map { it.reason },
        )
    }
}
