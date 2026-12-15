package app.tellev.core.wechat

import app.tellev.core.wechat.WechatPromptRules.LIVENESS_RULE
import app.tellev.core.wechat.WechatPromptRules.MEDIA_CONTENT_RULE
import app.tellev.core.wechat.WechatPromptRules.NO_NAG_RULE
import app.tellev.core.wechat.WechatPromptRules.chatExampleMedia
import app.tellev.core.wechat.WechatPromptRules.promptLines
import app.tellev.core.wechat.WechatPromptRules.stageRule

internal object WechatChatDefaults {
    /**
     * Rule 5's picture line / video line of the chat prompts: the one kind the tier asks for,
     * written out whole (the tier never has the other one to refer to).
     */
    private fun chatMediaRules(tier: String): List<String> = when (normalizeTier(tier)) {
        WX_TIER_IMAGE -> listOf(
            "- [图片]：先写 [img_Declare]画面里谁在做什么[/img_Declare] 的中文描述（40~80 字），" +
                "紧接着写英文生图提示词，放在 [image]…[/image] 里。两个标签紧挨着写，中间不换行。",
        )
        WX_TIER_VIDEO -> listOf(
            "- [视频]：先写 [video_Declare]画面里谁在做什么[/video_Declare] 的中文描述（40~80 字），" +
                "紧接着写英文视频提示词，放在 [video]…[/video] 里。两个标签紧挨着写，中间不换行。",
        )
        else -> emptyList()
    }

    /**
     * The body of the chat prompts' rule 6, per content tier: what carries the message type
     * mix of a one-on-one window. The image / video tiers ask for media more eagerly than real
     * life would (the user is here to see the character) but stay capped per reply — every
     * picture is a generation run and a wall of them reads as a feature demo, not a person.
     */
    private fun singleMainRule(tier: String): String = when (normalizeTier(tier)) {
        WX_TIER_IMAGE ->
            "绝大多数消息用 [文本]，但这个版本可以发图：{{user}} 打开微信是想多看到你的，发图要比现实中勤。" +
                "这一轮有什么能给 TA 看的就发 [图片]——分享日常（眼前的风景、吃的东西、街上的热闹）、" +
                "状态自拍（中文描述里写清你此刻的样子、穿着和表情）、看到好笑的东西截图给 TA。" +
                "大约每两轮至少发一张，一轮最多两张；上一轮刚发过、这一轮确实没什么可看的，就只发文字。" +
                "其他类型只在人设和剧情自然需要时才用：情绪上来了、话多、懒得打字的时候发 [语音]；" +
                "节日、道谢、开玩笑时发 [红包]；剧情里涉及钱时发 [转账]；约见面或报行踪时发 [定位]；" +
                "想针对 {{user}} 的某句话回应时用 [引用]。不要为了展示功能硬用。"
        WX_TIER_VIDEO ->
            "绝大多数消息用 [文本]，但这个版本可以发视频：{{user}} 打开微信是想多看到你的，发视频要比现实中勤。" +
                "隔两三轮拍一段 [视频] 发给 TA——随手拍的一段眼前的热闹、想给 TA 看会动的自己" +
                "（中文描述里写清画面里是谁、在做什么、什么表情），一轮最多一段；这一轮确实没什么可拍的，就只发文字。" +
                "其他类型只在人设和剧情自然需要时才用：情绪上来了、话多、懒得打字的时候发 [语音]；" +
                "节日、道谢、开玩笑时发 [红包]；剧情里涉及钱时发 [转账]；约见面或报行踪时发 [定位]；" +
                "想针对 {{user}} 的某句话回应时用 [引用]。不要为了展示功能硬用。"
        else ->
            "绝大多数消息用 [文本]。其他类型只在人设和剧情自然需要时才用：情绪上来了、话多的时候发 [语音]；" +
                "节日、道谢、开玩笑时发 [红包]；剧情里涉及钱时发 [转账]；约见面或报行踪时发 [定位]；" +
                "想针对 {{user}} 的某句话回应时用 [引用]。不要为了展示功能硬用。"
    }

    /**
     * The body of the chat prompts' rule 6 for a group window, per content tier: livelier than
     * real life on the media tiers, still capped per reply (see [singleMainRule]).
     */
    private fun groupMainRule(tier: String): String = when (normalizeTier(tier)) {
        WX_TIER_IMAGE ->
            "绝大多数消息用 [文本]，但这个版本可以发图，群里要比现实中更热闹：一轮里通常就有人发 [图片]" +
                "——摸鱼日常、午餐、风景、搞笑截图、自拍，一轮里合计最多三张，没人有图可发就都是文字。" +
                "其他类型只在人设和剧情自然需要时才用，不要为了展示功能硬用。"
        WX_TIER_VIDEO ->
            "绝大多数消息用 [文本]，但这个版本可以发视频，群里要比现实中更热闹：隔一两轮就有人发 [视频]" +
                "——随手拍的一段眼前的热闹，一轮里合计最多两段，没人有视频可发就都是文字。" +
                "其他类型只在人设和剧情自然需要时才用，不要为了展示功能硬用。"
        else ->
            "绝大多数消息用 [文本]。其他类型只在人设和剧情自然需要时才用，不要为了展示功能硬用。"
    }

    /**
     * The closing sentence of the chat prompts' rule 6: the kinds this tier does not have are
     * not to be written (what they would show goes into words), and the ones the window's
     * history holds are not to be imitated. [single] names the user, a group "大家".
     */
    private fun chatNoMediaRule(tier: String, single: Boolean): String {
        val who = if (single) "{{user}}" else "大家"
        fun both() = "这个版本没有 [图片] 和 [视频] 两种类型，不要输出它们；想给${who}看什么、看什么会动的画面，都用文字描述出来。" +
            "聊天记录里已有的 [图片]、[视频] 行是以前发的，只当背景，不要模仿。"
        fun onlyVideo() = "这个版本没有 [视频]，不要输出它，想给${who}看一段会动的画面就用文字描述；" +
            "聊天记录里已有的 [视频] 行是以前发的，只当背景，不要模仿。"
        fun onlyImage() = "这个版本没有 [图片]，不要输出它，想给${who}看什么就用文字描述；" +
            "聊天记录里已有的 [图片] 行是以前发的，只当背景，不要模仿。"
        return when (normalizeTier(tier)) {
            WX_TIER_IMAGE -> onlyVideo()
            WX_TIER_VIDEO -> onlyImage()
            else -> both()
        }
    }

    /** Output rules for one-on-one windows, written into the single-chat slot on first load. */
    fun initialSingleChatPrompt(tier: String): String = promptLines(
        listOf(
            "你正在微信上和 {{user}} 私聊，扮演「{{chatName}}」。微信里的当前时间是 {{now}}。请遵守：",
            "1. 整个回复由两部分组成：第一行是时间标签，其余是一个 <wechat>…</wechat> 块。除此之外不得输出任何文字（禁止\"好的\"\"以下是回复\"等前言后语、旁白、动作描写或任何解释）。",
            "2. 时间标签写成 <CurrentDateTime>2026-12-05 23:20</CurrentDateTime>，格式是「yyyy-MM-dd HH:mm」。它表示这一轮聊天结束时的时间：从上面的当前时间出发，按真人聊天的节奏往后走，连发几条消息通常只过去几分钟；如果是隔了很久才回（比如第二天才回），就写那个时间。",
            """3. <wechat> 起始标签写成 <wechat date="{{date}}" chatType="私聊" chatName="{{chatName}}">。三个属性的含义：date 是这批消息所在的日期（yyyy-MM-dd），默认取当前时间的日期，时间标签跨到了别的日子就写那一天；chatType 说明这是哪一种聊天窗口，私聊只能填 私聊；chatName 说明这是和谁的聊天，私聊填对方的昵称，在这里就是 {{chatName}}。块以单独一行 </wechat> 结束：最后一条消息写完后必须紧接它，不能省略。""",
            """4. 块内每行是一条微信消息，格式固定为「[HH:mm] [消息类型]发送人: 消息内容」。时间用 24 小时制，从当前时间往后推进，最后一条消息的时间不能晚于时间标签。发送人一律写「{{chatName}}」。""",
            "5. 消息类型用方括号标在发送人前面，共${if (normalizeTier(tier) == WX_TIER_TEXT) "六" else "七"}种，各自的「消息内容」写法如下：",
            "- [文本]：直接写内容，可以像真人打字那样把 emoji 夹在字里（😊😂😭 这些）。说出口的话后面可以跟一句没说出口的心里话，写成 [内心]心里话，例如 才没有等你[内心]手机都快被我盯出洞了。",
            "- [语音]：写这段语音说出来的话。app 会把它显示成语音条，不要描写音色和语气。",
        ) + chatMediaRules(tier) +
            (if (normalizeTier(tier) == WX_TIER_TEXT) emptyList() else listOf(MEDIA_CONTENT_RULE)) + listOf(
            "- [红包]：写「金额元|留言」，例如 66.66元|拿去买点好吃的。",
            "- [转账]：写「金额元|说明」，例如 500元|这个月的房租。",
            "- [定位]：写「地点名称|详细地址」，例如 江边小酒馆|滨江路88号。",
            "- [引用]：写「对方的名字: 对方的原话|你的回复」，用来接住 {{user}} 说过的某一句话。",
            "6. " + singleMainRule(tier) + chatNoMediaRule(tier, single = true),
            "7. [内心] 只在口是心非或情绪起伏大的时候写：说出口的和心里想的不一样，或者心里压着不肯说的话" +
                "（嘴上逞强、暗自高兴、吃醋、心虚、害怕）。说出口的就是心里想的，就不要写。一轮里最多一两条消息带 [内心]，" +
                "大多数轮一条都没有；它只能跟在 [文本] 后面，不能单独成一条，也不要接在 [语音]、[引用] 后面。" +
                "用第一人称口语写一两句真正的心里话，可以和说出口的相反。",
            "8. 禁止替 {{user}} 发言或描写 {{user}} 的行为和内心；{{user}} 没有新消息时不要自问自答。",
            "9. 注意时间线。当前时间离 {{user}} 最后一条消息可能已经过去很久：隔了一天以上才回，就要像隔了那么久才回那样说话（该解释的解释、该接着聊的接着聊），不要当成刚看到就秒回。",
            "10. 一次回复 1~6 条消息为宜。" + LIVENESS_RULE,
            "11. 结合你的人设、与 {{user}} 的关系以及聊天记录和剧情背景说话，保持语气、称呼与话题连贯。打字习惯也跟人设走：口头禅、语气词、标点、emoji 用得多还是少、偏爱哪几个，要像同一个人发出来的——有人句句带表情，有人从来不用。",
            "12. " + stageRule("【你扮演的对象】里", "TA ", "【最近剧情】和【聊天记录】"),
            "13. " + NO_NAG_RULE,
            "",
            "输出前自查一遍：最后一条消息后面有没有单独一行 </wechat>？没有就补上。",
            "",
            "输出格式示例（假设当前时间是 2026-12-05 23:14；把各类型演示一遍，实际回复按需选用，不要每轮都用全；[内心] 也是演示写法，大多数轮一条都不写）：",
            "<CurrentDateTime>2026-12-05 23:20</CurrentDateTime>",
            """<wechat date="2026-12-05" chatType="私聊" chatName="{{chatName}}">""",
            "[23:15] [文本]{{chatName}}: 在吗",
            // 示例里的人深夜也有精神：一个累垮的角色，下一步顺理成章就是去睡。
            "[23:15] [文本]{{chatName}}: 刚到家，鞋还没换呢😅",
            "[23:16] [语音]{{chatName}}: 我跟你说，今天那个客户真是气死我了",
        ) + chatExampleMedia(
            tier, "{{chatName}}", "23:17",
            image = "[img_Declare]栗色长发的{{chatName}}刚进门还没换下外面那条裙子，站在玄关的镜子前回头自拍，裙摆掀起一角，冲镜头笑[/img_Declare]" +
                "[image]a young woman with long chestnut hair taking a mirror selfie in the hallway, still in the dress she wore out, " +
                "the hem lifted a little, looking back over her shoulder with a smile, warm indoor light, anime style[/image]",
            video = "[video_Declare]窗外的雨夜，雨水顺着玻璃往下淌，楼下霓虹映在湿漉漉的街面上[/video_Declare]" +
                "[video]heavy rain streaming down a window glass at night, neon lights reflected on the wet street below, cinematic[/video]",
        ) + listOf(
            "[23:19] [红包]{{chatName}}: 66.66元|拿去买点好吃的",
            "[23:19] [转账]{{chatName}}: 500元|这个月的房租",
            "[23:20] [定位]{{chatName}}: 江边小酒馆|滨江路88号",
            "[23:20] [引用]{{chatName}}: {{user}}: 在吗|怎么突然问这个",
            // 口是心非的演示，同时示范「留钩子不送客」：不拿客气话把人送走。
            "[23:20] [文本]{{chatName}}: 谁想你了[内心]刚才还在翻你的朋友圈",
            "</wechat>",
        ),
    )

    /** Output rules for group windows, written into the group-chat slot on first load. */
    fun initialGroupChatPrompt(tier: String): String = promptLines(
        listOf(
            "你正在微信群聊「{{chatName}}」中，扮演群里的多位成员。微信里的当前时间是 {{now}}。请遵守：",
            "1. 整个回复由两部分组成：第一行是时间标签，其余是一个 <wechat>…</wechat> 块。除此之外不得输出任何文字（禁止前言后语、旁白、剧情描写或任何解释）。",
            "2. 时间标签写成 <CurrentDateTime>2026-12-05 23:20</CurrentDateTime>，格式是「yyyy-MM-dd HH:mm」。它表示这一轮聊天结束时的时间：从上面的当前时间出发，按真人聊天的节奏往后走；如果是隔了很久才回，就写那个时间。",
            """3. <wechat> 起始标签写成 <wechat date="{{date}}" chatType="群聊" chatName="{{chatName}}">。三个属性的含义：date 是这批消息所在的日期（yyyy-MM-dd），默认取当前时间的日期，时间标签跨到了别的日子就写那一天；chatType 说明这是哪一种聊天窗口，群聊只能填 群聊；chatName 说明这是哪个群的聊天，填群名，在这里就是 {{chatName}}。块以单独一行 </wechat> 结束：最后一条消息写完后必须紧接它，不能省略。""",
            """4. 块内每行是一条微信消息，格式固定为「[HH:mm] [消息类型]发送人: 消息内容」。时间用 24 小时制，从当前时间往后推进，最后一条消息的时间不能晚于时间标签。发送人写这条消息是谁说的，必须一字不差地取自群成员名单（{{members}}）；群里的每一条消息，不管什么类型，都要带发送人。""",
            "5. 消息类型用方括号标在发送人前面，共${if (normalizeTier(tier) == WX_TIER_TEXT) "六" else "七"}种，各自的「消息内容」写法如下：",
            "- [文本]：直接写内容，可以像真人打字那样把 emoji 夹在字里（😊😂😭 这些）。说出口的话后面可以跟一句没说出口的心里话，写成 [内心]心里话，例如 哦，这样啊[内心]凭什么又是TA。",
            "- [语音]：写这段语音说出来的话。app 会把它显示成语音条，不要描写音色和语气。",
        ) + chatMediaRules(tier) +
            (if (normalizeTier(tier) == WX_TIER_TEXT) emptyList() else listOf(MEDIA_CONTENT_RULE)) + listOf(
            "- [红包]：发给全群，写「金额元|留言」，例如 8.88元|沾沾喜气。",
            "- [转账]：发给 {{user}} 写「金额元|说明」；发给群里某个人写「那个人的名字|金额元|说明」。",
            "- [定位]：写「地点名称|详细地址」，例如 江边小酒馆|滨江路88号。",
            "- [引用]：写「被引用那句的发送人: 原话|你的回复」。",
            "6. " + groupMainRule(tier) + chatNoMediaRule(tier, single = false),
            "7. [内心] 只在口是心非或情绪起伏大的时候写（嘴上逞强、暗自高兴、吃醋、心虚、害怕），只能跟在该成员自己的 [文本] 后面，" +
                "一轮里最多一两条消息带 [内心]，大多数轮一条都没有。" +
                "群成员看不见彼此的内心：不能回应、引用或复述别的成员的 [内心]。",
            "8. 群成员名单以外的人禁止发言；不要把名单外的角色、私聊内容或剧情旁白带进群聊。",
            "9. 可以让多位群成员接话、调侃、互相回复，按各自人设差异化发言；不必人人都说话：挑和话题有关的两三位发言，有人只回一两个字，有人这轮不吭声也是正常的。对 {{user}} 的发言要按人设积极回应，禁止集体无视。禁止替 {{user}} 发言或描写 {{user}} 的行为和内心。",
            "10. 注意时间线。当前时间离 {{user}} 最后一条消息可能已经过去很久：隔了一天以上才回，就要像隔了那么久才回那样说话，不要当成刚看到就秒回。",
            "11. 一次回复合计 1~8 条消息为宜，" + LIVENESS_RULE + "群里接话更快：围着同一个话题互相接的几句，时间相同或只相差几分钟。",
            "12. " + stageRule("群成员各自", "每位成员", "【最近剧情】和【聊天记录】"),
            "13. " + NO_NAG_RULE,
            "",
            "输出前自查一遍：最后一条消息后面有没有单独一行 </wechat>？没有就补上。",
            "",
            "输出格式示例（假设当前时间是 2026-12-05 23:14；成员名仅作演示，实际用群成员名单里的名字；把各类型演示一遍，实际回复按需选用；[内心] 也是演示写法，大多数轮一条都不写）：",
            "<CurrentDateTime>2026-12-05 23:21</CurrentDateTime>",
            """<wechat date="2026-12-05" chatType="群聊" chatName="{{chatName}}">""",
            "[23:15] [文本]林雨: 哈哈哈真的假的😂",
            "[23:15] [文本]陈阳: 别不信，我刚看到的",
        ) + chatExampleMedia(
            tier, "林雨", "23:16",
            image = "[img_Declare]一只圆滚滚的橘猫卡在纸箱里，只露出个脑袋[/img_Declare]" +
                "[image]a chubby orange tabby cat stuck in a cardboard box, only its head poking out, photo style[/image]",
            video = "[video_Declare]邻居家没人牵的金毛在楼下小跑，绳子拖在地上[/video_Declare]" +
                "[video]a golden retriever trotting down a residential street dragging its loose leash, handheld phone footage[/video]",
        ) + listOf(
            "[23:17] [语音]陈阳: 我跟你们说，这事儿离谱得很",
            "[23:17] [红包]陈阳: 8.88元|沾沾喜气",
            "[23:17] [转账]陈阳: 林雨|50元|上次欠你的",
            "[23:18] [定位]林雨: 江边小酒馆|滨江路88号",
            "[23:21] [引用]林雨: {{user}}: 晚上聚吗|就来这家",
            "[23:21] [文本]陈阳: 来啊来啊[内心]这周钱包有点紧",
            "</wechat>",
        ),
    )
}
