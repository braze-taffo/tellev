package app.tellev.core.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WechatVideoCallPromptTest {

    private fun contact(id: String, nickname: String) = WxContact(id = id, nickname = nickname)

    private fun data(vararg contacts: WxContact) = WechatData(
        userInfo = WxUserInfo(nickname = "阿测"),
        contacts = contacts.toList(),
        chats = contacts.map { WxChat(id = it.id, type = WX_CHAT_SINGLE, contactId = it.id) },
    )

    private fun chat(contactId: String) = WxChat(id = contactId, type = WX_CHAT_SINGLE, contactId = contactId)

    // ----------------------------------------------------------------------
    // 通话回复尾注与触发语境（§4.1 / §4.3）
    // ----------------------------------------------------------------------

    @Test fun `call reminder appends the call rules without replacing the format reminder`() {
        val d = data(contact("p1", "林雨"))
        val imageCall = WechatSettings(promptTiers = mapOf(WechatPromptSlot.CALL.id to WX_TIER_IMAGE))
        val turn = WechatPromptKit.chatCallUserTurn(
            d, chat("p1"), mediaTier = WX_TIER_IMAGE,
            opening = false, outgoing = true, elapsedMillis = 47_000L, lastFramePrompt = null,
            settings = imageCall,
        )
        // 常规格式尾注仍在（追加不替换）：时间标签与 <wechat> 块格式声明。
        assertTrue(turn.contains("<CurrentDateTime>"))
        assertTrue(turn.contains("<wechat"))
        // 通话规则齐：行类型 [视频通话]、帧行 [视频通话·画面]、[内心]、[挂断]、其余类型禁用。
        assertTrue(turn.contains("【视频通话中】"))
        assertTrue(turn.contains("[视频通话·语音]"))
        assertTrue(turn.contains("[视频通话·画面]"))
        assertTrue(turn.contains("[内心]"))
        assertTrue(turn.contains("[挂断]"))
        assertTrue(turn.contains("img_Declare"))
        assertTrue(turn.contains("不要输出 [文本]、[图片]"))
        // 每条台词必须有说出口的话；括号动作不能单独成行（纯括号回复的事故）。
        assertTrue(turn.contains("禁止只有括号没有正文，也不要输出无括号的台词"))
        // 画面行用通用占位符提示词，不写死语言。
        assertTrue(turn.contains("[image]${'$'}{GLOBAL_PROMPT}[/image]"))
        assertTrue(turn.contains("用中文、英文或标签写都可以"))
        assertTrue(turn.contains("[23:15] [视频通话·语音]林雨: [把手机凑近了些，屏幕里还映着刚睡醒的乱发](急促，语速快，音量高)欸？看得到我吗？"))
        // 说出口的话只写可朗读的文字与标点，不带 emoji 或星号动作。
        assertTrue(turn.contains("台词正文只写可朗读的文字与标点"))
        assertTrue(turn.contains("严禁 emoji"))
        // 朗读指令采用 VoxCPM2 可控克隆格式（英文半角、段首、每段一个）；动作写中括号放台词最前。
        assertTrue(turn.contains("朗读指令采用 VoxCPM2 可控克隆格式，写在对应片段最前面的半角圆括号 ( ) 内"))
        assertTrue(turn.contains("小括号必须用英文半角"))
        assertTrue(turn.contains("每段必须带 1 个括号"))
        assertTrue(turn.contains("动作中括号 [ ]（可选，按段挂）"))
        assertTrue(turn.contains("一行可以有多个 [ ]"))
        assertTrue(turn.contains("每个 [ ] 必须紧跟一段带台词的小括号"))
        assertTrue(turn.contains("什么时候写：动作、姿态、表情、视线、镜头状态有新变化的那一段"))
        assertTrue(turn.contains("什么时候不写：紧接上一条的补句、连发短句、追问、改口"))
        assertTrue(turn.contains("[偏过脸躲开镜头，手指无意识绞着衣角](压低声，气声重，语速慢)"))
        assertTrue(turn.contains("中括号只供显示、不会送进语音"))
        assertTrue(turn.contains("方言角色需同步替换正文词汇与语序"))
        // 通话中语境只说仍在通话，真实计时不进上下文（避免污染 AI 的故事时间）。
        assertTrue(turn.contains("仍在视频通话中"))
        assertTrue(!turn.contains("已进行"))
        assertTrue(!turn.contains("00:47"))
        // 没有上一帧时不写「上一帧画面提示词」段。
        assertTrue(!turn.contains("上一帧画面提示词"))
    }

    @Test fun `the call prompt teaches the directive format and opening rounds demand speech first`() {
        val prompt = WechatPromptKit.initialCallPrompt()
        assertTrue(prompt.contains("禁止只有括号没有正文，也不要输出无括号的台词"))
        assertTrue(prompt.contains("[23:15] [视频通话·语音]{{chatName}}: [把手机凑近了些，屏幕里还映着刚睡醒的乱发](急促，语速快，音量高)欸？看得到我吗？"))
        assertTrue(prompt.contains("[23:15] [视频通话·语音]{{chatName}}: [偏过脸躲开镜头，手指无意识绞着衣角](压低声，气声重，语速慢)啧，别乱晃手机……(撒娇，尾音扬)哎呀，你到底在不在听我说话～"))
        assertTrue(prompt.contains("[23:17] [视频通话·语音]{{chatName}}: [被这破网气到别过头，抬手把手机往桌上磕了一下](恼怒，语速快，音量高)哈？这破网怎么又卡！[随即又凑近镜头，挑了挑眉](戏谑，语速慢，带笑意)"))
        // 动作写中括号放台词最前，语气用小括号；示例里保留一条不带动作的台词示可省略。
        assertTrue(prompt.contains("动作中括号 [ ]（可选，按段挂）"))
        assertTrue(prompt.contains("一行可以有多个 [ ]"))
        assertTrue(prompt.contains("[23:15] [视频通话·语音]{{chatName}}: (平缓，语速稳，气声轻)嗯，信号刚晃了下，这会儿稳了。"))
        // 示例里没有只剩括号的段，也没有旧版全角动作括号混进台词。
        assertTrue(!prompt.contains("（把手机举高了些"))
        assertTrue(!prompt.contains("(羞恼，语速快)（凑近镜头）"))
        assertTrue(WechatPromptKit.CALL_SPEECH_RETRY_NOTE.contains("每条 [视频通话·语音] 行都必须有一句说出口的台词"))
        val outgoing = WechatPromptKit.callTriggerContext(opening = true, outgoing = true, elapsedMillis = 0L, lastFramePrompt = null)
        assertTrue(outgoing.contains("第一句必须是说出口的台词"))
        val incoming = WechatPromptKit.callTriggerContext(opening = true, outgoing = false, elapsedMillis = 0L, lastFramePrompt = null)
        assertTrue(incoming.contains("第一句必须是说出口的台词"))
        // 持续通话轮次不带首轮要求。
        val ongoing = WechatPromptKit.callTriggerContext(opening = false, outgoing = false, elapsedMillis = 1_000L, lastFramePrompt = null)
        assertTrue(!ongoing.contains("第一句必须是说出口的台词"))
    }

    @Test fun `preset mode call retry note sits before the priority declaration`() {
        val settings = WechatSettings()
        val d = data(contact("p1", "林雨"))
        val vars = WechatPromptKit.buildChatMacros(d, chat("p1"), 0L)
        val tail = WechatPromptKit.presetModeCallTail(settings, chat("p1"), vars, retryNote = "请重新输出带台词的一轮")
        assertTrue(tail.contains("请重新输出带台词的一轮"))
        assertTrue(tail.indexOf("请重新输出带台词的一轮") < tail.indexOf("一律忽略"))
        // 不带重试说明时与旧尾注保持一致。
        assertTrue(!WechatPromptKit.presetModeCallTail(settings, chat("p1"), vars).contains("请重新输出带台词的一轮"))
    }

    @Test fun `preset mode call tail carries location and activity sections after the priority line`() {
        // 材料 fix 2026-12-27：通话尾注补位置声明与活动信息，顺序与 presetModeTail 一致——
        // 优先级声明之后、活动在前位置在后。
        val d = data(contact("p1", "林雨"))
        val vars = WechatPromptKit.buildChatMacros(d, chat("p1"), 0L)
        val tail = WechatPromptKit.presetModeCallTail(
            WechatSettings(), chat("p1"), vars,
            locationSection = "【位置声明】测试段",
            activitySection = "【活动信息】\n活动：夜市",
        )
        val priorityAt = tail.indexOf(WechatPromptKit.PRESET_MODE_PRIORITY)
        assertTrue(priorityAt >= 0)
        assertTrue(priorityAt < tail.indexOf("【活动信息】"))
        assertTrue(tail.indexOf("【活动信息】") < tail.indexOf("【位置声明】测试段"))
        assertTrue(tail.endsWith("【位置声明】测试段"))
        // 都不传时末尾就是优先级声明（原行为不变）。
        assertTrue(WechatPromptKit.presetModeCallTail(WechatSettings(), chat("p1"), vars).endsWith(WechatPromptKit.PRESET_MODE_PRIORITY))
    }

    @Test fun `the text and image tier single prompt teach how to start a call and show the action line`() {
        // 文字版（无画面通话）与生图版都有通话能力；视频版没有。
        listOf(WX_TIER_IMAGE, WX_TIER_TEXT).forEach { tier ->
            val prompt = WechatPromptKit.initialSingleChatPrompt(tier)
            assertTrue("$tier", prompt.contains("你可以主动给 {{user}} 打视频通话"))
            assertTrue("$tier", prompt.contains("[视频来电]"))
            assertTrue("$tier", prompt.contains("这一轮就只写这一行"))
            assertTrue("$tier", prompt.contains("来电动作行示例"))
            // 通话来电是第 8 条，条数规则仍是第 12 条，通话提示词引用它。
            assertTrue("$tier", prompt.contains("8. 你可以主动给 {{user}} 打视频通话"))
            assertTrue("$tier", prompt.contains("12. 一次回复 1~15 条"))
        }
        val video = WechatPromptKit.initialSingleChatPrompt(WX_TIER_VIDEO)
        assertTrue(!video.contains("[视频来电]"))
        assertTrue(!video.contains("你可以主动给 {{user}} 打视频通话"))
    }

    @Test fun `the text and image tier story prompt show the call action line`() {
        listOf(WX_TIER_IMAGE, WX_TIER_TEXT).forEach { tier ->
            val prompt = WechatPromptKit.initialStoryWechatPrompt(tier)
            assertTrue("$tier", prompt.contains("[视频来电]"))
            assertTrue("$tier", prompt.contains("来电动作行的写法示例"))
            assertTrue("$tier", prompt.contains("想给 TA 看什么"))
        }
        assertTrue(!WechatPromptKit.initialStoryWechatPrompt(WX_TIER_VIDEO).contains("[视频来电]"))
    }

    @Test fun `the text tier call prompt has no picture frame and keeps the voice and prop rules`() {
        val text = WechatPromptKit.initialCallPrompt(WX_TIER_TEXT)
        assertTrue(text.contains("【视频通话中】"))
        assertTrue(text.contains("文字版，没有视频画面"))
        assertTrue(text.contains("[视频通话·语音]"))
        assertTrue(text.contains("[视频通话·道具]"))
        assertTrue(text.contains("[挂断]"))
        assertTrue(text.contains("不要输出 [文本]、[图片]、[语音]、[视频]、[视频来电]"))
        assertTrue(text.contains("条数节奏沿用第 12 条"))
        assertTrue(text.contains("这个版本没有画面"))
        // 文字版与生图版同一套台词格式：动作中括号放最前、英文半角小括号写语气。
        assertTrue(text.contains("动作中括号 [ ]（可选，按段挂）"))
        assertTrue(text.contains("一行可以有多个 [ ]"))
        assertTrue(text.contains("小括号必须用英文半角"))
        assertTrue(text.contains("[23:15] [视频通话·语音]{{chatName}}: [把手机凑近了些，屏幕里还映着刚睡醒的乱发](急促，语速快，音量高)欸？听得到我说话吗？"))
        assertTrue(text.contains("[23:17] [视频通话·语音]{{chatName}}: [被这破网气到别过头，抬手把手机往桌上磕了一下](恼怒，语速快，音量高)哈？这破网怎么又卡！[随即又凑近镜头，挑了挑眉](戏谑，语速慢，带笑意)"))
        assertTrue(!text.contains("（凑近镜头）你再说一遍"))
        // 图像帧相关的东西整套不在文字版默认文案里。
        assertTrue(!text.contains("[视频通话·画面]{{chatName}}"))
        assertTrue(!text.contains("img_Declare"))
        assertTrue(!text.contains("[image]"))
        assertTrue(!text.contains("[image_xray]"))
        assertTrue(!text.contains("生图"))
        // 生图版默认文案保持原样，仍教画面帧行。
        val image = WechatPromptKit.initialCallPrompt(WX_TIER_IMAGE)
        assertTrue(image.contains("[视频通话·画面]"))
        assertTrue(image.contains("img_Declare"))
        assertEquals(image, WechatPromptKit.initialCallPrompt())
    }

    @Test fun `a text tier call turn never carries xray rules even with the toggle on`() {
        val d = data(contact("p1", "林雨"))
        val turn = WechatPromptKit.chatCallUserTurn(
            d, chat("p1"), mediaTier = WX_TIER_TEXT,
            opening = false, outgoing = true, elapsedMillis = 1_000L, lastFramePrompt = null,
            xrayOn = true,
        )
        assertTrue(turn.contains("【视频通话中】"))
        assertTrue(turn.contains("文字版，没有视频画面"))
        assertTrue(!turn.contains("本轮强制画面"))
        assertTrue(!turn.contains("[image_xray]"))
        assertTrue(!turn.contains("img_Declare"))
    }

    @Test fun `a call round never carries the call history guard`() {
        val base = data(contact("p1", "林雨"))
        val d = base.copy(chats = base.chats.map {
            it.copy(messages = listOf(
                WxMessage(
                    id = "m1", senderId = "p1", type = WX_MSG_TEXT, text = "喂",
                    createdAtMillis = 1L, fromAi = true, callId = "call-1",
                ),
            ))
        })
        val turn = WechatPromptKit.chatCallUserTurn(
            d, d.chats.single(), mediaTier = WX_TIER_IMAGE,
            opening = false, outgoing = true, elapsedMillis = 1_000L, lastFramePrompt = null,
        )
        // 通话规则要求写 [视频通话]，历史通话行说明不能混进来。
        assertTrue(!turn.contains("这次不是通话"))
        // 同一个窗口的普通轮次会带上。
        assertTrue(WechatPromptKit.chatUserTurn(d, d.chats.single(), mediaTier = WX_TIER_IMAGE).contains("这次不是通话"))
    }

    @Test fun `call trigger contexts differ for opening outgoing and ongoing rounds`() {
        val out = WechatPromptKit.callTriggerContext(opening = true, outgoing = true, elapsedMillis = 0L, lastFramePrompt = null)
        assertTrue(out.contains("向对方发起了视频通话"))
        val incoming = WechatPromptKit.callTriggerContext(opening = true, outgoing = false, elapsedMillis = 0L, lastFramePrompt = null)
        assertTrue(incoming.contains("对方打来了视频通话"))
        val ongoing = WechatPromptKit.callTriggerContext(
            opening = false, outgoing = false, elapsedMillis = 75_000L,
            lastFramePrompt = "a woman by the window at dusk",
        )
        assertTrue(!ongoing.contains("已进行"))
        assertTrue(!ongoing.contains("01:15"))
        assertTrue(ongoing.contains("a woman by the window at dusk"))
        assertTrue(ongoing.contains("改写它来变化画面"))
    }

    @Test fun `call clock formats mm-ss`() {
        assertEquals("00:00", WechatPromptKit.callClock(0L))
        assertEquals("00:47", WechatPromptKit.callClock(47_000L))
        assertEquals("61:05", WechatPromptKit.callClock(3_665_000L))
    }

    @Test fun `preset mode call tail keeps the call rules and the priority declaration last`() {
        val settings = WechatSettings(promptTiers = mapOf(WechatPromptSlot.CALL.id to WX_TIER_IMAGE))
        val d = data(contact("p1", "林雨"))
        val vars = WechatPromptKit.buildChatMacros(d, chat("p1"), 0L)
        val tail = WechatPromptKit.presetModeCallTail(settings, chat("p1"), vars)
        assertTrue(tail.contains("【视频通话中】"))
        assertTrue(tail.contains("[视频通话·画面]"))
        // 压轴的是优先级声明，且外层包裹标签的兼容写法还在（§4.4 红线）。
        assertTrue(tail.trimEnd().endsWith("一律忽略。"))
        assertTrue(tail.contains("预设要求的外层包裹标签"))
        // 帧提示词规则同时覆盖有/无上一帧两种情况（固定文案，整段可复制编辑）。
        assertTrue(tail.contains("在上一帧提示词基础上改写"))
        assertTrue(tail.contains("写全画面里的人物"))
    }

    @Test fun `the call prompt slot drives the reminder and can be overridden by a preset`() {
        val d = data(contact("p1", "林雨"))
        val preset = WechatPromptPreset("id", "我的通话版", "【视频通话中】自定义规则 {{chatName}}")
        val settings = WechatSettings(
            promptPresets = mapOf(WechatPromptSlot.CALL.id to listOf(preset)),
            promptSelection = mapOf(WechatPromptSlot.CALL.id to preset.id),
        )
        val turn = WechatPromptKit.chatCallUserTurn(
            d, chat("p1"), mediaTier = WX_TIER_IMAGE,
            opening = false, outgoing = true, elapsedMillis = 1_000L, lastFramePrompt = null,
            settings = settings,
        )
        assertTrue(turn.contains("【视频通话中】自定义规则 林雨"))
        assertTrue(!turn.contains("[视频通话·画面]"))
    }

    // ----------------------------------------------------------------------
    // 通话文档变换（WechatReplyAssembler 的纯函数）
    // ----------------------------------------------------------------------

    @Test fun `a new incoming call replaces the old one and the old one goes missed`() {
        val d0 = WechatReplyAssembler.withNewCall(
            data(contact("p1", "林雨"), contact("p2", "陈阳")).copy(nowMillis = 1000L),
            WxVideoCall(id = "call-0", contactId = "p1", direction = WX_CALL_DIRECTION_OUT, startedAtMillis = 900L, endedAtMillis = 0L, durationSec = 0),
        )
        val first = WxPendingCall(id = "call-in-1", contactId = "p1", createdAtMillis = 1000L)
        val d1 = WechatReplyAssembler.withIncomingCall(d0, first, missedText = "未接来电")
        assertEquals(first, d1.pendingVideoCall)
        // 再来一通（另一人）：顶替，旧来电落「未接来电」到旧联系人的私聊。
        val second = WxPendingCall(id = "call-in-2", contactId = "p2", createdAtMillis = 2000L)
        val d2 = WechatReplyAssembler.withIncomingCall(d1, second, missedText = "未接来电")
        assertEquals(second, d2.pendingVideoCall)
        val missed = d2.chat("p1")!!.messages.last()
        assertEquals(WX_MSG_SYSTEM, missed.type)
        assertEquals("未接来电", missed.text)
        assertNull(missed.callId) // 未接来电不可点击
        // 重复写同一通不顶替、不落记录。
        val d3 = WechatReplyAssembler.withIncomingCall(d2, second, missedText = "未接来电")
        assertEquals(d2, d3)
    }

    @Test fun `clearing a pending call can land the missed record`() {
        val d0 = WechatReplyAssembler.withIncomingCall(
            data(contact("p1", "林雨")).copy(nowMillis = 1000L),
            WxPendingCall(id = "call-in-1", contactId = "p1", createdAtMillis = 1000L),
            missedText = "",
        )
        // 接听：清掉来电，不落记录。
        val accepted = WechatReplyAssembler.withoutPendingCall(d0)
        assertNull(accepted.pendingVideoCall)
        assertEquals(0, accepted.chat("p1")!!.messages.size)
        // 拒接：清掉来电，落「未接来电」。
        val rejected = WechatReplyAssembler.withoutPendingCall(d0, missedText = "未接来电")
        assertNull(rejected.pendingVideoCall)
        assertEquals("未接来电", rejected.chat("p1")!!.messages.last().text)
    }

    @Test fun `a generated frame lands as a call image message`() {
        val d0 = WechatReplyAssembler.withNewCall(
            data(contact("p1", "林雨")).copy(nowMillis = 5000L),
            WxVideoCall(id = "call-1", contactId = "p1", direction = WX_CALL_DIRECTION_OUT, startedAtMillis = 4000L, endedAtMillis = 0L, durationSec = 0),
        ).let { base ->
            base.copy(chats = base.chats.map {
                if (it.id != "p1") it else it.copy(messages = listOf(
                    WxMessage(id = "m1", senderId = WX_ME, type = WX_MSG_TEXT, text = "在吗", createdAtMillis = 4500L),
                ))
            })
        }
        val withFrame = WechatReplyAssembler.withCallFrame(
            d0, chatId = "p1", callId = "call-1",
            prompt = "a woman by the window", declare = "她坐在窗边",
            path = "user/images/call-1-f1.png", format = "png", error = "", status = WX_MEDIA_DONE,
        )
        val frame = withFrame.chat("p1")!!.messages.last()
        assertEquals(WX_MSG_IMAGE, frame.type)
        assertEquals("call-1", frame.callId)
        assertEquals(WX_MEDIA_DONE, frame.mediaStatus)
        assertEquals("user/images/call-1-f1.png", frame.mediaPath)
        assertEquals("她坐在窗边", frame.declare)
        assertTrue(frame.text.contains("[image]"))
        // 帧的时间不早于窗口已有消息。
        assertTrue(frame.createdAtMillis >= 4500L)
        // 失败帧也落库（FAILED 状态），通话页过滤。
        val failed = WechatReplyAssembler.withCallFrame(
            withFrame, "p1", "call-1", prompt = "x", declare = "", path = "", format = "png",
            error = "boom", status = WX_MEDIA_ERROR,
        )
        val bad = failed.chat("p1")!!.messages.last()
        assertEquals(WX_MEDIA_ERROR, bad.mediaStatus)
        assertEquals("call-1", bad.callId)
        // 兜底续帧只换画面：不落消息。
        val silent = WechatReplyAssembler.withCallLastFrame(failed, "call-1", "user/images/call-1-f2.png")
        assertEquals(failed.chat("p1")!!.messages.size, silent.chat("p1")!!.messages.size)
        assertEquals("user/images/call-1-f2.png", silent.videoCalls.first { it.id == "call-1" }.lastFramePath)
    }

    @Test fun `ending a call twice keeps a single duration record`() {
        val d0 = WechatReplyAssembler.withNewCall(
            data(contact("p1", "林雨")).copy(nowMillis = WX_TIME_UNSYNCED),
            WxVideoCall(id = "call-1", contactId = "p1", direction = WX_CALL_DIRECTION_OUT, startedAtMillis = 1000L, endedAtMillis = 0L, durationSec = 0),
        )
        val once = WechatReplyAssembler.withEndedCall(
            d0, "call-1", endedAtMillis = 106_000L, durationText = "通话时长 01:45", durationSec = 105,
        )
        // 挂断先做内存乐观更新、随后异步落盘会再跑一次 transform：幂等，不能落两条记录。
        val twice = WechatReplyAssembler.withEndedCall(
            once, "call-1", endedAtMillis = 106_000L, durationText = "通话时长 01:45", durationSec = 105,
        )
        val records = twice.chat("p1")!!.messages.filter { it.callId == "call-1" && it.type == WX_MSG_SYSTEM }
        assertEquals(1, records.size)
        assertEquals("通话时长 01:45", records.single().text)
        assertEquals(105, twice.videoCalls.first { it.id == "call-1" }.durationSec)
    }

    @Test fun `ending a call writes the duration record with the call id`() {
        val d0 = WechatReplyAssembler.withNewCall(
            data(contact("p1", "林雨")).copy(nowMillis = WX_TIME_UNSYNCED),
            WxVideoCall(id = "call-1", contactId = "p1", direction = WX_CALL_DIRECTION_OUT, startedAtMillis = 1000L, endedAtMillis = 0L, durationSec = 0),
        )
        // 时长是独立入参（真实秒数），不再从 endedAt - startedAt 反推。
        val ended = WechatReplyAssembler.withEndedCall(
            d0, "call-1", endedAtMillis = 106_000L, durationText = "通话时长 01:45", durationSec = 105,
        )
        val call = ended.videoCalls.first { it.id == "call-1" }
        assertEquals(105, call.durationSec)
        assertEquals(106_000L, call.endedAtMillis)
        val record = ended.chat("p1")!!.messages.last()
        assertEquals(WX_MSG_SYSTEM, record.type)
        assertEquals("通话时长 01:45", record.text)
        assertEquals("call-1", record.callId) // 可点击 → 快照页
    }

    @Test fun `ending a call keeps the real duration even when story time drifted`() {
        // 故事时钟与真实时长互不干扰：通话 5 秒但回复轮把时间推到了 +2 小时，记录的
        // durationSec 仍按调用方给的真实秒数落，endedAt 用调用方给的时钟时刻。
        val d0 = WechatReplyAssembler.withNewCall(
            data(contact("p1", "林雨")).copy(nowMillis = 7_200_000L),
            WxVideoCall(id = "call-2", contactId = "p1", direction = WX_CALL_DIRECTION_OUT, startedAtMillis = 1000L, endedAtMillis = 0L, durationSec = 0),
        )
        val ended = WechatReplyAssembler.withEndedCall(
            d0, "call-2", endedAtMillis = 7_200_000L, durationText = "通话时长 00:05", durationSec = 5,
        )
        val call = ended.videoCalls.first { it.id == "call-2" }
        assertEquals(5, call.durationSec)
        assertEquals(7_200_000L, call.endedAtMillis)
    }

    // ----------------------------------------------------------------------
    // 注入标注（§3.5）：formatHistory 与 presetModeFloors 的通话行类型
    // ----------------------------------------------------------------------

    @Test fun `formatHistory annotates call messages as video call lines`() {
        val d = data(contact("p1", "林雨"))
        val chat = chat("p1").copy(messages = listOf(
            WxMessage(id = "m1", senderId = WX_ME, type = WX_MSG_TEXT, text = "喂", createdAtMillis = 1000L, callId = "call-1"),
            WxMessage(id = "m2", senderId = "p1", type = WX_MSG_TEXT, text = "看得到我吗", createdAtMillis = 2000L, fromAi = true, callId = "call-1"),
            WxMessage(id = "m3", senderId = "p1", type = WX_MSG_IMAGE, text = "[image]a woman[/image]", declare = "她挥手", createdAtMillis = 3000L, fromAi = true, callId = "call-1"),
            // 普通消息不受影响。
            WxMessage(id = "m4", senderId = "p1", type = WX_MSG_TEXT, text = "挂了", createdAtMillis = 4000L, fromAi = true),
            // 记录行走系统提示路径，不标 [视频通话]。
            WxMessage(id = "m5", senderId = "", type = WX_MSG_SYSTEM, text = "通话时长 00:30", createdAtMillis = 5000L, callId = "call-1"),
        ))
        val history = WechatPromptKit.formatHistory(d, chat, 10)
        assertTrue(history.contains("[视频通话·语音]阿测: 喂"))
        assertTrue(history.contains("[视频通话·语音]林雨: 看得到我吗"))
        assertTrue(history.contains("[视频通话·画面]林雨: "))
        assertTrue(history.contains("[文本]林雨: 挂了"))
        assertTrue(history.contains("（系统提示）通话时长 00:30"))
    }

    @Test fun `preset mode floors keep the call annotations`() {
        val d = data(contact("p1", "林雨"))
        val chat = chat("p1").copy(messages = listOf(
            WxMessage(id = "m1", senderId = WX_ME, type = WX_MSG_TEXT, text = "喂", createdAtMillis = 1000L, callId = "call-1"),
            WxMessage(id = "m2", senderId = "p1", type = WX_MSG_TEXT, text = "看得到我吗", createdAtMillis = 2000L, fromAi = true, callId = "call-1"),
            WxMessage(id = "m3", senderId = "p1", type = WX_MSG_IMAGE, text = "[image]a woman[/image]", declare = "她挥手", createdAtMillis = 3000L, fromAi = true, callId = "call-1"),
        ))
        val floors = WechatPromptKit.presetModeFloors(d, chat, 10, WX_TIER_IMAGE)
        assertEquals(2, floors.size)
        val assistant = floors.last { it.role == app.tellev.core.model.MessageRole.Assistant }.content
        // 原始行是 [文本] / [图片]，还原 <wechat> 块时必须补上通话标注。
        assertTrue(assistant.contains("[视频通话·语音]林雨: 看得到我吗"))
        assertTrue(assistant.contains("[视频通话·画面]林雨: "))
        assertTrue(!assistant.contains("[文本]林雨: 看得到我吗"))
    }

    @Test fun `user-opened call asks the contact to answer the user first line`() {
        val byUser = WechatPromptKit.callTriggerContext(
            opening = true, outgoing = true, elapsedMillis = 0L, lastFramePrompt = null, userOpened = true,
        )
        assertTrue(byUser.contains("先开了口"))
        assertTrue(byUser.contains("第一句必须是说出口的台词"))
        assertTrue(!byUser.contains("由对方先开口"))
        // 没填第一句（默认）照旧：接通后对方先开口。
        assertTrue(
            WechatPromptKit.callTriggerContext(opening = true, outgoing = true, elapsedMillis = 0L, lastFramePrompt = null)
                .contains("由对方先开口"),
        )
    }

    @Test fun `topic card rule rides both call paths only when enabled`() {
        val d = data(contact("p1", "林雨"))
        val on = WechatPromptKit.chatCallUserTurn(
            d, chat("p1"), mediaTier = WX_TIER_IMAGE,
            opening = false, outgoing = true, elapsedMillis = 1_000L, lastFramePrompt = null,
            topicCards = true,
        )
        assertTrue(on.contains("【话题卡】"))
        assertTrue(on.contains("<topics>"))
        assertTrue(on.contains("</wechat> 之后另起一个块"))
        // 代码侧常量：规则与 CALL 槽位并列追加，关闭时两个路径都没有。
        val off = WechatPromptKit.chatCallUserTurn(
            d, chat("p1"), mediaTier = WX_TIER_IMAGE,
            opening = false, outgoing = true, elapsedMillis = 1_000L, lastFramePrompt = null,
        )
        assertTrue(!off.contains("【话题卡】"))
        val vars = WechatPromptKit.buildChatMacros(d, chat("p1"), 0L)
        val presetOn = WechatPromptKit.presetModeCallTail(WechatSettings(), chat("p1"), vars, topicCards = true)
        val presetOff = WechatPromptKit.presetModeCallTail(WechatSettings(), chat("p1"), vars)
        assertTrue(presetOn.contains("【话题卡】"))
        assertTrue(!presetOff.contains("【话题卡】"))
        // 预设路径的优先级声明仍压轴（重试说明与话题卡都插在它前面）。
        assertTrue(presetOn.trimEnd().endsWith("一律忽略。"))
        assertTrue(presetOn.indexOf("【话题卡】") < presetOn.indexOf("一律忽略"))
    }

    @Test fun `the act explanation rides the call turn only when act history exists`() {
        val d = data(contact("p1", "林雨"))
        val withoutAct = WechatPromptKit.chatCallUserTurn(
            d, chat("p1"), mediaTier = WX_TIER_IMAGE,
            opening = false, outgoing = true, elapsedMillis = 1_000L, lastFramePrompt = null,
        )
        assertTrue(!withoutAct.contains("按动作理解并回应"))
        // 历史里有动作消息（act 非空）才追加。
        val withActData = d.copy(chats = d.chats.map {
            it.copy(messages = listOf(
                WxMessage(id = "m1", senderId = WX_ME, type = WX_MSG_TEXT, text = "（戳了戳你）", createdAtMillis = 1L, callId = "c1", act = "poke"),
            ))
        })
        val withAct = WechatPromptKit.chatCallUserTurn(
            withActData, withActData.chats.single(), mediaTier = WX_TIER_IMAGE,
            opening = false, outgoing = true, elapsedMillis = 1_000L, lastFramePrompt = null,
            hasActHistory = true,
        )
        assertTrue(withAct.contains("按这些动作和状态理解并自然反应"))
        assertTrue(withAct.contains("真实做的事"))
        // 预设路径同款；历史里有 act 但开关没开（默认参数）也不加——开关由调用方按历史现算。
        val vars = WechatPromptKit.buildChatMacros(withActData, withActData.chats.single(), 0L)
        assertTrue(
            WechatPromptKit.presetModeCallTail(WechatSettings(), withActData.chats.single(), vars, hasActHistory = true)
                .contains("按这些动作和状态理解并自然反应"),
        )
    }

@Test fun `the revision-round prompt explains action lines and teaches five props`() {
    val prompt = WechatPromptKit.initialCallPrompt()
    // [视频通话·动作] 要讲清楚是什么（只属于 {{user}} 的纯动作行，AI 只读不写）。
    assertTrue(prompt.contains("- [视频通话·动作]：只属于 {{user}} 的纯动作行"))
    assertTrue(prompt.contains("你只读不写，不要输出这种行"))
    // 道具五种（戳一戳 / 爱心已从动作归入道具），各自写明屏幕效果，戳一戳带次数。
    assertTrue(prompt.contains("[prop:口红印]"))
    assertTrue(prompt.contains("[prop:戳一戳:3]"))
    listOf("大锤", "水枪", "口红印", "戳一戳", "爱心").forEach { name ->
        assertTrue(prompt.contains(name))
    }
}

@Test fun `xray rules are one-shot only and ride both call paths`() {
    val data = WechatData(chats = listOf(WxChat(id = "c1", type = WX_CHAT_SINGLE, contactId = "p1")))
    val chat = data.chats.single()
    // 全局常开已并入眼睛开关：规则跟着常开态 xrayOn 走。
    val once = WechatPromptKit.chatCallUserTurn(
        data, chat, mediaTier = WX_TIER_IMAGE,
        opening = false, outgoing = true, elapsedMillis = 1_000L, lastFramePrompt = null,
        xrayOn = true,
    )
    assertTrue(once.contains("本轮强制画面"))
    assertTrue(once.contains("[image_xray]"))
    // 强调标签原样、同一行、不留空，并明确不要写成 [视频通话·画画]。
    assertTrue(once.contains("不要写成 [视频通话·画画]"))
    assertTrue(once.contains("写在同一个画面行里"))
    assertTrue(once.contains("中间不能留空"))
    val plain = WechatPromptKit.chatCallUserTurn(
        data, chat, mediaTier = WX_TIER_IMAGE,
        opening = false, outgoing = true, elapsedMillis = 1_000L, lastFramePrompt = null,
    )
    assertTrue(!plain.contains("本轮强制画面"))
    // 预设路径同款。
    val vars = WechatPromptKit.buildChatMacros(data, chat, 0L)
    val presetOnce = WechatPromptKit.presetModeCallTail(WechatSettings(), chat, vars, xrayOn = true)
    assertTrue(presetOnce.contains("本轮强制画面"))
    assertTrue(!WechatPromptKit.presetModeCallTail(WechatSettings(), chat, vars).contains("本轮强制画面"))
}

@Test fun `xray fallback wraps the frame prompt in the prompt language`() {
    val zh = WechatPromptKit.fallbackXrayPrompt("少女穿白色衬衫坐在窗边")
    assertTrue(zh.contains("完全重绘为性感内衣版本"))
    assertTrue(zh.contains("少女穿白色衬衫坐在窗边"))
    assertTrue(zh.contains("内衣覆盖完整"))
    val en = WechatPromptKit.fallbackXrayPrompt("1girl, white shirt, sitting by window")
    assertTrue(en.contains("sexy lingerie version: 1girl, white shirt, sitting by window"))
    assertTrue(en.contains("wearing elegant sexy lingerie or swimsuit"))
    // 空提示词不生成无效包装。
    assertEquals("", WechatPromptKit.fallbackXrayPrompt("  "))
}

@Test fun `xray wrapper also guards ai-written prompts and is idempotent`() {
    // AI 成功写出 [image_xray] 时，生成前同样套统一前后缀（写偏 / 漏服装替换也有保障）。
    val zh = WechatPromptKit.wrapXrayPrompt("少女裹着浴巾坐在床边")
    assertTrue(zh.startsWith("同一人物、同一姿势、同一镜头角度、同一光影、同一背景，完全重绘为性感内衣版本："))
    assertTrue(zh.contains("少女裹着浴巾坐在床边"))
    assertTrue(zh.endsWith("人物穿着精致性感的内衣或泳装，身材曲线优美、气质撩人；内衣覆盖完整，不要全裸。"))
    // 已套过包装的（旧数据沿用 / AI 照抄历史写法）不再重复套。
    assertEquals(zh, WechatPromptKit.wrapXrayPrompt(zh))

    val en = WechatPromptKit.wrapXrayPrompt("1girl, red dress, sitting on bed")
    assertTrue(en.startsWith("same character, same pose, same framing, same lighting, same background, sexy lingerie version: "))
    assertTrue(en.endsWith("wearing elegant sexy lingerie or swimsuit, attractive curves, flirtatious mood, keep lingerie coverage, no nudity"))
    assertEquals(en, WechatPromptKit.wrapXrayPrompt(en))
    assertEquals("", WechatPromptKit.wrapXrayPrompt("  "))
}

@Test fun `xray wrapper passes legacy nude prompts through unchanged`() {
    // 旧版「全裸」包装（历史回灌 / 兜底续帧沿用）认得但不重套：旧通话保持旧行为，
    // 避免全裸正文再被套上「不要全裸」新后缀导致自相矛盾。
    val legacyZh = "同一人物、同一姿势、同一镜头角度、同一光影、同一背景，完全重绘为全裸版本：少女穿白色衬衫坐在窗边。人物全身赤裸，不穿任何衣物、内衣、袜子或鞋，全身皮肤裸露、没有任何衣物遮挡。"
    assertEquals(legacyZh, WechatPromptKit.wrapXrayPrompt(legacyZh))
    val legacyEn = "same character, same pose, same framing, same lighting, same background, nude version: 1girl, white shirt, sitting by window, completely nude, naked, bare skin, no clothes, no underwear, no socks, no shoes, fully unclothed, uncensored"
    assertEquals(legacyEn, WechatPromptKit.wrapXrayPrompt(legacyEn))
}
}
