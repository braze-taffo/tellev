package app.tellev.core.wechat

import app.tellev.core.wechat.WechatPromptRules.LIVENESS_RULE
import app.tellev.core.wechat.WechatPromptRules.MEDIA_CONTENT_RULE
import app.tellev.core.wechat.WechatPromptRules.NO_NAG_RULE
import app.tellev.core.wechat.WechatPromptRules.chatExampleMedia
import app.tellev.core.wechat.WechatPromptRules.postExampleTemplate
import app.tellev.core.wechat.WechatPromptRules.postMediaRule
import app.tellev.core.wechat.WechatPromptRules.promptLines
import app.tellev.core.wechat.WechatPromptRules.stageRule

internal object WechatStoryPrompt {
    /**
     * Rules for writing WeChat replies inside the story chat: the built-in text of the story
     * slot ([WechatPromptSlot.STORY]), injected into the story's request like a constant world
     * book entry. The phone's own facts go in through the story variables ([expandStoryMacros]);
     * `{{user}}` and the story's other macros are left to the story's prompt engine.
     *
     * The time tag comes first and apart from the WeChat rules on purpose. Framed as one more
     * WeChat rule, it was skipped whenever a reply had no WeChat in it — a story floor then
     * carries no time for the phone to place it by.
     */
    fun initialStoryWechatPrompt(tier: String): String {
        // The story example's two chat blocks and two new posts, per tier.
        // 示例里的人深夜也有精神（同单聊示例）：不给「累了就该睡了」留引子。
        val singleImage = "[img_Declare]栗色长发的林雨刚进门还没换下外面那条裙子，站在玄关的镜子前回头自拍，裙摆掀起一角，冲镜头笑[/img_Declare]" +
            "[image]a young woman with long chestnut hair taking a mirror selfie in the hallway, still in the dress she wore out, " +
            "the hem lifted a little, looking back over her shoulder with a smile, warm indoor light, anime style[/image]"
        val groupVideo = "[video_Declare]清晨的山间步道起了薄雾，路灯还没灭[/video_Declare]" +
            "[video]morning mist drifting over a green mountain trail, street lamps still lit, cinematic[/video]"
        val (post5Media, post6Media) = when (normalizeTier(tier)) {
            WX_TIER_IMAGE ->
                "[img_Declare]江边的晚霞把云烧成橘红色[/img_Declare][image]sunset glow burning the clouds orange over a riverside promenade, warm tones[/image]" +
                    "[img_Declare]入夜的江边步道空无一人，路灯刚亮[/img_Declare][image]an empty riverside walking path at dusk, street lamps just lit, warm tones[/image]" to
                    "[img_Declare]摊在木桌上的云顶山步道地图，边角起了毛[/img_Declare][image]a well-worn paper hiking trail map of a green mountain spread on a wooden table[/image]"
            WX_TIER_VIDEO ->
                "[video_Declare]晚霞里的流云慢慢从江面飘过[/video_Declare][video]clouds drifting slowly over a riverside promenade at sunset, warm tones[/video]" +
                    "[video_Declare]路灯刚亮的江边步道，晚风把落叶吹起[/video_Declare][video]an empty riverside walking path at dusk with fallen leaves swept by the wind, street lamps just lit[/video]" to
                    "[video_Declare]手指沿着云顶山步道地图上的路线划过去[/video_Declare][video]a finger tracing the route on a paper hiking trail map of a green mountain spread on a table, handheld close-up[/video]"
            else -> "" to ""
        }
        return promptLines(
            listOf(
                "【正文里的微信】",
                "{{user}} 有一部手机微信，微信昵称是「{{wxMe}}」。",
                "",
                "微信里有哪些人和群（联系人的昵称、群聊的群名只能用这里列出的，一字不差；不要发明新的联系人或群聊，也不要把正文里的其他人物写进微信）：",
                "{{wxContacts}}",
                "{{wxGroups}}",
                "",
                "各窗口的聊天记录（由早到晚，每行一条，格式：[yyyy-MM-dd HH:mm] [消息类型]昵称: 内容）：",
                "{{wxChats}}",
                "",
                "{{user}} 的朋友圈（最近几条，# 后的编号供你引用，末尾写了本次新发动态的起始编号）：",
                "{{wxMoments}}",
                "",
                "写正文时必须遵守下面三部分要求。",
                "",
                "【一、时间标签：每次回复都必须写，和有没有微信内容无关】",
                "每次回复都必须带一个时间标签 <CurrentDateTime>yyyy-MM-dd HH:mm</CurrentDateTime>，表示这段正文结束时的时间，例如 <CurrentDateTime>2026-12-05 23:20</CurrentDateTime>。",
                "- 它不是微信的规则：这一轮没有任何微信内容、只写了正文，也必须写，一次都不能漏。",
                "- 位置固定：放在这一次所有 <wechat>、<moments> 块的后面；这次没有写任何 <wechat>、<moments> 块时，紧跟在正文叙述结束的地方。",
                "- 时间按剧情自己的时间线写，与现实时间无关；不能早于上面聊天记录里最晚一条消息的时间（每行开头中括号里就是那条消息的时间）。正文和微信共用同一条时间线：微信消息的时间要和正文里发生的事对得上，正文里过了多久，微信里也过了多久。",
                "",
                "【二、微信内容：有待处理的事必须写，没有就按剧情决定】",
                """1. 记录里标了"尚未回复"的窗口，表示 {{user}} 在微信里发了消息但还没得到回应：这次回复必须替对应的联系人或群聊把回应写出来，放进 <wechat> 块；其余正文照常写。{{user}} 已经发出的那几条就在聊天记录里，不要再写一遍，只写对方的回应。""",
                "2. 朋友圈里标了「还没有人评论点赞」的，是 {{user}} 刚发的动态：必须有合适的联系人去点赞或评论；标了「XX 尚未回复」的评论，该动态的作者必须回复它。",
                "3. 没有上面这些待处理的事时，写不写微信由剧情决定：剧情合适的时候，联系人或群聊可以主动给 {{user}} 发消息（<wechat> 块），联系人也可以发朋友圈，或给已有、新发的动态点赞和评论（<moments> 块）。不要为了写而写，不要每轮都发；没有合适的内容，这一轮就一个块都不写、只写正文——这是完全正常的（但时间标签照常必须写）。",
                "4. 一次回复可以输出多个 <wechat> 块——每个块写一个窗口，私聊、群聊都可以，有几个窗口有话就写几个块——和最多一个 <moments> 块。块与块之间、块的前后都不要写解释。",
                "5. 联系人在微信里聊天时守下面这条，和 TA 在微信里单独聊时一样：" + NO_NAG_RULE,
                "6. 联系人在微信里的称呼、态度、亲疏要跟正文当前的阶段一致：" + stageRule("上面列出的联系人和群成员", "他们", "正文最近的剧情和上面的聊天记录"),
                "",
                "【三、块的写法】",
                "1. <moments> 块的写法（每条动态的点赞和评论紧跟在这条动态的后面写）：",
                """- <post id="编号" author="联系人昵称" time="yyyy-MM-dd HH:mm">动态文字${postExampleTemplate(tier)}</post> 发新动态：""" +
                    "id 写这条新动态的编号——上面朋友圈末尾写了「本次新发的动态编号从 #几 起」，第一条新动态用它，第二条加 1；time 可省略。" +
                    postMediaRule(tier, "上面朋友圈"),
                """- <like post="动态编号" by="联系人昵称"/> 点赞：post 写动态编号，新动态用它的 id，已有动态用朋友圈现状里 # 后面的数字。""",
                """- <comment id="评论编号" post="动态编号" by="联系人昵称" time="HH:mm" replyTo="被回复评论的编号">评论内容</comment> 评论或回复：""" +
                    "评论编号是「动态编号.序号」，新动态下的从 .1 开始，已有动态下接着现状里已有的序号往后排；replyTo 写被回复评论的编号，直接评论时省略；" +
                    "时间不能早于所属动态，回复时不能早于被回复的评论，不能晚于当前时间。",
                "- 可以对这一次新发的动态互动（用它的 id 引用），也可以对朋友圈现状里已有的动态互动（用 # 编号引用）；不必每条动态都有人互动；昵称一字不差用联系人名单里的昵称；禁止替 {{user}} 发动态、点赞或评论。",
                """2. <wechat> 块以 <wechat date="yyyy-MM-dd" chatType="私聊或群聊" chatName="窗口名"> 开始，以 </wechat> 结束。三个属性的含义：date 是这批消息所在的日期；chatType 说明这是哪一种聊天窗口，私聊填 私聊，群聊填 群聊；chatName 是这个窗口在 {{user}} 的微信里显示的名字，也就是对方：私聊填对方联系人的昵称，群聊填群名，都用上面列出的昵称或群名，一字不差。""" +
                    "这部手机是 {{user}} 的，窗口一律以对方命名：chatName 永远不是 {{user}} 自己的昵称「{{wxMe}}」——哪怕是联系人主动来找 {{user}}、这个窗口还没有聊天记录、或者块里也写到了 {{user}}，都一样。" +
                    "写错的样子：林雨和 {{user}} 的私聊写成 chatName=\"{{wxMe}}\"；正确的样子：chatName=\"林雨\"。" +
                    """块内每行一条消息，格式固定为「[HH:mm] [消息类型]发送人: 消息内容」，时间为 24 小时制，接着该窗口聊天记录里已有消息的时间往后写，不要倒退。""",
                "3. 消息类型用方括号标在发送人前面，共${if (normalizeTier(tier) == WX_TIER_TEXT) "六" else "七"}种：[文本] 直接写内容（可以夹 emoji），" +
                    "说出口的话后面可以跟一句没说出口的心里话，写成 [内心]心里话——只在口是心非或情绪起伏大时写，一轮最多一两条、大多数轮一条都没有，只能跟在 [文本] 后面；[语音] 写说出来的话；" +
                    when (normalizeTier(tier)) {
                        WX_TIER_IMAGE -> "[图片] 先写 [img_Declare]画面里谁在做什么[/img_Declare] 的中文描述（40~80 字），紧接着写英文生图提示词并放在 [image]…[/image] 里——剧情里有想给对方看的东西就发图，比现实中勤一些，一轮最多两张；"
                        WX_TIER_VIDEO -> "[视频] 先写 [video_Declare]画面里谁在做什么[/video_Declare] 的中文描述（40~80 字），紧接着写英文视频提示词并放在 [video]…[/video] 里——剧情里有想给对方看的画面就拍一段，比现实中勤一些，一轮最多一段；"
                        else -> ""
                    } +
                    "[红包] 写「金额元|留言」；[转账] 写「金额元|说明」，转给群里某个人时写「那个人的昵称|金额元|说明」；[定位] 写「地点名称|详细地址」；[引用] 写「被引用那句的发送人: 原话|回复」。" +
                    when (normalizeTier(tier)) {
                        WX_TIER_IMAGE -> "这个版本没有 [视频]，不要输出它；聊天记录里已有的 [视频] 行是以前发的，只当背景，不要模仿。" + MEDIA_CONTENT_RULE.drop(2)
                        WX_TIER_VIDEO -> "这个版本没有 [图片]，不要输出它；聊天记录里已有的 [图片] 行是以前发的，只当背景，不要模仿。" + MEDIA_CONTENT_RULE.drop(2)
                        else -> "这个版本没有 [图片] 和 [视频]，不要输出它们；聊天记录里已有的 [图片]、[视频] 行是以前发的，只当背景，不要模仿。"
                    } +
                    "聊天记录里 [内心] 后面是那个人没说出口的话，只有 TA 自己知道：{{user}} 和别的角色都不能像是听见了它，更不能替 {{user}} 写内心。",
                "4. 发送人写发这条消息的人的昵称：联系人和群成员用上面列出的昵称，{{user}} 自己发的写「{{wxMe}}」。[引用] 里被引用那句的发送人也一样。",
                "5. [文本] 以外的类型只在剧情自然需要时才用：情绪上来了、懒得打字的时候发 [语音]；节日、道谢、开玩笑时发 [红包]；剧情里涉及钱时发 [转账]；约见面或报行踪时发 [定位]；想接住对方说过的某句话时用 [引用]。不要为了展示功能硬用。",
                "6. 微信消息要像真人发的：" + LIVENESS_RULE + "时间戳跟着正文的时间线走。每个角色的打字习惯跟人设走——口头禅、语气词、emoji 用多少、偏爱哪几个，要像同一个人发出来的；" +
                    "群聊里不必人人都发言，挑和话题有关的两三位说话，有人只回一两个字，有人这轮不吭声也是正常的。",
                "",
                "格式示例（名字、时间和内容都是示意——窗口、成员和编号实际按上面列出的和剧情来写；像下面这样，一次回复可以同时写多个窗口，私聊群聊都可以，也可以只有一个块或没有块。时间标签按第一部分的要求，放在所有块的后面。这个示例假设：上面朋友圈的最后一条是 #4，所以新动态编号从 #5 起；#2 下已有评论 2.1）：",
                """<wechat date="2026-12-05" chatType="私聊" chatName="林雨">""",
                "[23:15] [文本]林雨: 在吗[内心]正想找你",
                "[23:16] [语音]林雨: 我跟你说，今天遇到个人，你绝对猜不到",
            ) + chatExampleMedia(
                tier, "林雨", "23:17", image = singleImage,
                video = "[video_Declare]窗外的雨夜，雨水顺着玻璃往下淌，楼下霓虹映在湿漉漉的街面上[/video_Declare]" +
                    "[video]heavy rain streaming down a window glass at night, neon lights reflected on the wet street below, cinematic[/video]",
            ) + listOf(
                "[23:18] [红包]林雨: 66.66元|拿去喝杯热的",
                "[23:19] [引用]林雨: {{wxMe}}: 在吗|怎么突然问这个",
                "</wechat>",
                """<wechat date="2026-12-05" chatType="群聊" chatName="周末爬山群">""",
                "[23:15] [文本]陈阳: 周末爬山定了吗",
                "[23:16] [文本]林雨: 定了！周六早上八点山下集合🎉",
                "[23:17] [转账]陈阳: 林雨|50元|上次买水的钱",
            ) + chatExampleMedia(
                // The group block's example line is the video tier's; the image tier leaves it out.
                tier, "林雨", "23:18", image = "", video = groupVideo,
            ) + listOf(
                "[23:19] [定位]林雨: 云顶山步道入口|云顶山路12号",
                "</wechat>",
                "<moments>",
                """<post id="5" author="林雨" time="2026-12-05 23:10">今天晚风很好🌿$post5Media</post>""",
                """<like post="5" by="陈阳"/>""",
                """<comment id="5.1" post="5" by="陈阳" time="23:11">风速正好</comment>""",
                """<comment id="5.2" post="5" by="林雨" time="23:12" replyTo="5.1">周末去这里看日落吧</comment>""",
                """<post id="6" author="陈阳" time="2026-12-05 23:13">明天爬山定了吗$post6Media</post>""",
                """<like post="2" by="林雨"/>""",
                """<comment id="2.2" post="2" by="陈阳" time="23:14" replyTo="2.1">我也去</comment>""",
                "</moments>",
                "<CurrentDateTime>2026-12-05 23:20</CurrentDateTime>",
                """<moments> 部分说明：post id="5" 是林雨新发的动态，后面三行是它的赞、评论和对评论的回复（5.2 回复 5.1）；post id="6" 是陈阳新发的动态，没有人互动；最后两行是对已有动态 #2 的赞和评论，因为 #2 下已有 2.1，新评论的编号是 2.2。""",
                "",
                "输出前自查一遍：这次回复里有没有 <CurrentDateTime>yyyy-MM-dd HH:mm</CurrentDateTime>？没有就补上；有，再看它不早于聊天记录里最晚一条消息的时间。" +
                    "写了 <wechat> 块的，再看每个块的 chatName：是对方联系人的昵称或群名，不是「{{wxMe}}」。",
            ),
        )
    }

    /** The story variables of 「正文微信提示词」; see [expandStoryMacros] for what each holds. */
    private val STORY_MACROS = listOf("wxStatus", "wxMe", "wxContacts", "wxGroups", "wxChats", "wxMoments")

    /** Persona characters per contact the story is given (the full text goes to the phone). */
    private const val STORY_PERSONA_CHARS = 120

    /**
     * The text the story is given for the phone: the user's rules with the story variables
     * replaced by the phone's facts. A rules text that uses none of them is left alone and gets
     * the whole 【微信当前状态】 after it, as before the variables existed. Null when there is
     * no phone to tell the story about (no contact, no group, nothing on the feed).
     */
    fun storyEntryContent(
        rules: String,
        data: WechatData,
        maxMessages: Int,
        maxMoments: Int = 10,
        mediaTier: String? = null,
    ): String? {
        // A phone with nobody on it is not something to tell the story about.
        if (data.contacts.none { !it.blocked } && data.chats.none { it.type == WX_CHAT_GROUP } &&
            data.moments.isEmpty()
        ) return null
        val status = storyStatusBlock(data, maxMessages, maxMoments, mediaTier)
        val text = rules.trim()
        if (!hasStoryVariable(text)) return listOf(text, status).filter { it.isNotBlank() }.joinToString("\n\n")
        return expandStoryMacros(text, data, maxMessages, maxMoments, mediaTier)
    }

    /**
     * Replace the story variables in [text]:
     *  - `{{wxStatus}}` — everything below as one 【微信当前状态】 block;
     *  - `{{wxMe}}` — the user's WeChat nickname;
     *  - `{{wxContacts}}` — the contacts, with relation and persona;
     *  - `{{wxGroups}}` — the groups and their members;
     *  - `{{wxChats}}` — every window's recent history, unanswered messages marked 「尚未回复」;
     *  - `{{wxMoments}}` — the moments feed, with the `#no` the model's likes/comments reference
     *    and the 待互动 / 尚未回复 markers ([WechatMomentsOps.injectText]).
     * A variable with nothing behind it (no group, no message) becomes empty. There is
     * deliberately no clock variable: the story runs on its own timeline and dates itself;
     * the phone's chat records carry each message's time in their lines.
     */
    fun expandStoryMacros(
        text: String,
        data: WechatData,
        maxMessages: Int,
        maxMoments: Int = 10,
        mediaTier: String? = null,
    ): String {
        val values = mapOf(
            "wxStatus" to storyStatusBlock(data, maxMessages, maxMoments, mediaTier),
            "wxMe" to (data.userInfo.nickname.ifBlank { "User" }),
            "wxContacts" to storyContacts(data),
            "wxGroups" to storyGroups(data),
            "wxChats" to storyChats(data, maxMessages, mediaTier),
            "wxMoments" to momentsStoryBlock(data, maxMoments, mediaTier),
        )
        var out = text
        for ((name, value) in values) {
            out = Regex("""\{\{\s*$name\s*\}\}""").replace(out) { value }
        }
        return out.replace(Regex("""\n{3,}"""), "\n\n").trim()
    }

    private fun hasStoryVariable(text: String): Boolean =
        STORY_MACROS.any { Regex("""\{\{\s*$it\s*\}\}""").containsMatchIn(text) }

    /** 【微信当前状态】 whole: what [wxStatus] expands to. Blank when the phone has nobody. */
    fun storyStatusBlock(data: WechatData, maxMessages: Int, maxMoments: Int = 10, mediaTier: String? = null): String =
        listOf(
            "【微信当前状态】",
            storyMeLine(data),
            storyContacts(data),
            storyGroups(data),
            storyChats(data, maxMessages, mediaTier),
            momentsStoryBlock(data, maxMoments, mediaTier),
        ).filter { it.isNotBlank() }.joinToString("\n")

    /** The feed section of the status block; blank while the feed is empty. */
    private fun momentsStoryBlock(data: WechatData, maxMoments: Int, mediaTier: String? = null): String {
        if (data.moments.isEmpty()) return ""
        return "朋友圈现状：\n" + WechatMomentsOps.injectText(data, maxMoments, mediaTier)
    }

    private fun storyMeLine(data: WechatData): String {
        val myName = data.userInfo.nickname.ifBlank { "User" }
        return "$myName 在微信里的昵称：$myName"
    }

    /** The contacts the story may name, one per line, with relation and persona. */
    fun storyContacts(data: WechatData): String {
        val contacts = data.contacts.filter { !it.blocked }
        if (contacts.isEmpty()) return ""
        return buildString {
            append("联系人（只能使用这些名字）：\n")
            contacts.forEach { c ->
                append("- ").append(contactPromptName(c))
                if (c.relation.isNotBlank()) append("，关系：").append(c.relation)
                if (c.persona.isNotBlank()) append("，人设：").append(c.persona.take(STORY_PERSONA_CHARS))
                append('\n')
            }
        }.trimEnd('\n')
    }

    /** The groups the story may name, with the members it may name inside them. */
    fun storyGroups(data: WechatData): String {
        val groups = data.chats.filter { it.type == WX_CHAT_GROUP }
        if (groups.isEmpty()) return ""
        return buildString {
            append("群聊（只能使用这些群名，以及其中列出的成员名字）：\n")
            groups.forEach { g ->
                val members = WechatPromptKit.chatMembers(g).mapNotNull { data.contact(it) }.map(::contactPromptName)
                append("- ").append(g.groupName.ifBlank { "（未命名群）" }).append("：成员 ").append(members.joinToString("、")).append('\n')
            }
        }.trimEnd('\n')
    }

    /**
     * Every window the story may write into, recent history newest last; a window that owes the
     * user a reply says so. A contact who was never chatted with has no window object yet (the
     * first block addressed to them makes one) and is listed anyway, as an empty window: read
     * with no record under it, the story saw no example of what a private window with them is
     * called and named the block after the user instead of the contact.
     */
    fun storyChats(data: WechatData, maxMessages: Int, mediaTier: String? = null): String {
        val windows = data.chats + data.contacts
            .filter { !it.blocked }
            .filter { c -> data.chats.none { it.type == WX_CHAT_SINGLE && it.contactId == c.id } }
            .map { c -> WxChat(id = c.id, type = WX_CHAT_SINGLE, contactId = c.id) }
        if (windows.isEmpty()) return ""
        val myName = data.userInfo.nickname.ifBlank { "User" }
        return buildString {
            append("各窗口的聊天记录（由早到晚，每行一条，格式：[yyyy-MM-dd HH:mm] [消息类型]昵称: 内容）：\n")
            windows.forEach { chat ->
                val pending = WechatPromptHistory.latestUserMessages(chat).size
                val name = data.chatPromptName(chat).ifBlank { "?" }
                append("◆ ").append(if (chat.type == WX_CHAT_GROUP) "群聊「$name」" else "与「$name」的私聊")
                append(
                    when {
                        chat.messages.isEmpty() -> "（还没有聊天记录）"
                        pending > 0 -> "（最后 $pending 条是 $myName 发出、尚未回复的消息）"
                        else -> ""
                    },
                ).append('\n')
                if (chat.messages.isNotEmpty()) {
                    append(WechatPromptHistory.formatHistory(data, chat, maxMessages.coerceAtLeast(1), mediaTier)).append('\n')
                }
            }
        }.trimEnd('\n')
    }
}
