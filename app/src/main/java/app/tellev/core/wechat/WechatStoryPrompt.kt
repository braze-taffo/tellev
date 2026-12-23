package app.tellev.core.wechat

import app.tellev.core.model.Persona
import app.tellev.core.wechat.WechatPromptHistory.HISTORY_FULL_MEDIA_COUNT
import app.tellev.core.wechat.WechatPromptHistory.formatHistory
import app.tellev.core.wechat.WechatPromptHistory.latestPrivateUserMessages
import app.tellev.core.wechat.WechatPromptKit.callHistoryGuard
import app.tellev.core.wechat.WechatPromptRules.IMAGE_TAG_FORMAT
import app.tellev.core.wechat.WechatPromptRules.LIVENESS_RULE
import app.tellev.core.wechat.WechatPromptRules.MEDIA_CONTENT_RULE
import app.tellev.core.wechat.WechatPromptRules.NO_NAG_RULE
import app.tellev.core.wechat.WechatPromptRules.SPEECH_DIRECTIVE_RULE
import app.tellev.core.wechat.WechatPromptRules.SPEECH_FORBIDDEN_RULE
import app.tellev.core.wechat.WechatPromptRules.SPEECH_PUNCTUATION_RULE
import app.tellev.core.wechat.WechatPromptRules.VIDEO_TAG_FORMAT
import app.tellev.core.wechat.WechatPromptRules.chatExampleMedia
import app.tellev.core.wechat.WechatPromptRules.mediaTagRule
import app.tellev.core.wechat.WechatPromptRules.placeholderNote
import app.tellev.core.wechat.WechatPromptRules.postExampleTemplate
import app.tellev.core.wechat.WechatPromptRules.postMediaRule
import app.tellev.core.wechat.WechatPromptRules.promptLines
import app.tellev.core.wechat.WechatPromptRules.stageRule
import app.tellev.core.wechat.WechatPromptRules.worldBookRuleNote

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
    fun initialStoryWechatPrompt(tier: String, worldBookImageRules: Boolean = false): String {
        // Both media tiers hand their tags to the book's rules; the text tier has no media.
        val byBook = worldBookImageRules && normalizeTier(tier) != WX_TIER_TEXT
        // The story example's two chat blocks and two new posts, per tier (placeholders).
        val singleImage = IMAGE_TAG_FORMAT
        val groupVideo = VIDEO_TAG_FORMAT
        val (post5Media, post6Media) = when (normalizeTier(tier)) {
            WX_TIER_IMAGE -> IMAGE_TAG_FORMAT.repeat(2) to IMAGE_TAG_FORMAT
            WX_TIER_VIDEO -> VIDEO_TAG_FORMAT.repeat(2) to VIDEO_TAG_FORMAT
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
                "【二、微信内容：先看近况，待处理的尽量回应，没有就按剧情决定】",
                "上面的聊天记录和朋友圈是这条时间线里真实发生过的近况，不是孤立的附录。写正文前先看一遍：和当前剧情相关的约定、话题、情绪、近况要自然接上（正文里提到、角色因此有反应，或需要时写 <wechat> 块回应），不要让正文整轮无视微信里的内容、显得两个世界割裂；但只需关注与当下剧情相关的部分——时间隔了很久、话题已经过去或与当前剧情无关的旧记录只当背景，不回应、不硬接，也不要用旧记录把剧情拉回去；关系阶段和称呼以正文最近的剧情为准。",
                """1. 记录里标了"尚未回复"的窗口，表示 {{user}} 在微信里发了消息但还没得到回应：这次回复尽量替对应的联系人或群聊把回应写出来，放进 <wechat> 块（可以简短，也可以带情绪，按隔了多久来写）；除非按第 3 条的场合判断，这个人此刻真的非常不适合回消息，那这一轮先不写、之后再回。{{user}} 已经发出的那几条就在聊天记录里，不要再写一遍，只写对方的回应。另外，记录里行尾标着「待领取 / 待收款 / 还没点开 / 还剩 n 份」的红包和转账就是还没被处理的（{{wxMe}} 发的待对方领，群成员发的拼手气红包待抢），同样可以在对应窗口的 <wechat> 块里处理掉（动作行写法见【三、块的写法】末条），要不要处理由你按剧情和关系判断，挂着不管也是正常的。""",
                "2. 朋友圈里标了「还没有人评论点赞」的，是 {{user}} 刚发的动态：尽量让合适的联系人去点赞或评论；标了「XX 尚未回复」的评论，尽量让该动态的作者回复它；同样按第 3 条看场合，这个人真的不合适时可以先空着，之后再互动。",
                "3. 写之前先看场合（场合判断优先于待处理标记）：按正文最近的剧情，这个要开口的人此刻在哪、在做什么，掏得出手机吗。" +
                    "和 {{user}} 当面在一起的，有话当面说，不给 {{user}} 发微信，在群里也不发言；" +
                    "睡着、开车、正做着分不了心的事、手机不在手边的，发不了；" +
                    "这一楼的动作是连贯的、只过了一两分钟，谁都没空打字。" +
                    "是这样的人，这一轮就不写 TA，换别人；没人合适，就一个块都不写，待处理的之后再说。" +
                    "一时走不开的场合（开会、上课这类）不算发不了：会晚回、回得短，或者散了才回，消息时间照这个写。" +
                    "发动态、点赞、评论也是同一个道理。",
                "4. 过了上一条的场合之后，待处理的事回应完或这轮不适合回应时，写不写其余微信由剧情决定：剧情合适的时候，联系人或群聊可以主动给 {{user}} 发消息（<wechat> 块），联系人也可以发朋友圈，或给已有、新发的动态点赞和评论（<moments> 块）。不要为了写而写，不要每轮都发，也不必把所有窗口都写满；没有合适的内容，这一轮就一个块都不写、只写正文——这是完全正常的（但时间标签照常必须写）。",
            ) + (if (tierSupportsCall(tier)) listOf(
                // §4.2 视频通话设计文档：文字版 / 生图版正文声明视频来电能力（行标签全文统一
                // [视频来电]）；视频版不含这段——AI 拿不到格式声明就输出不了可解析的来电行。
                "5. 剧情合适时可以让对方打来视频通话——真的很想见 TA、想给 TA 看什么、有话不适合打字说、吃醋或撒娇求证、剧情需要当面说。写法：在对应私聊的 <wechat> 块里单独写一行 [视频来电]，这一轮那个块里就只写这一行、不写别的消息行；它不产生消息，{{user}} 接不接由 TA 决定。要克制：刚挂断、刚被拒、TA 明显在忙或场合不合适时不要打，不要连续两轮发起。接通后的通话内容由之后的通话请求产生，正文里不要写通话中的对话内容。",
            ) else emptyList()) + listOf(
                (if (tierSupportsCall(tier)) "6." else "5.") +
                    " 一次回复可以输出多个 <wechat> 块——每个块写一个窗口，私聊、群聊都可以，有几个窗口有话就写几个块——和最多一个 <moments> 块。块与块之间、块的前后都不要写解释。",
                (if (tierSupportsCall(tier)) "7." else "6.") +
                    " 联系人在微信里聊天时守下面这条，和 TA 在微信里单独聊时一样：" + NO_NAG_RULE,
                (if (tierSupportsCall(tier)) "8." else "7.") +
                    " 联系人在微信里的称呼、态度、亲疏要跟正文当前的阶段一致：" + stageRule("上面列出的联系人和群成员", "他们", "正文最近的剧情和上面的聊天记录"),
                "",
                "【三、块的写法】",
                "1. <moments> 块的写法（每条动态的点赞和评论紧跟在这条动态的后面写）：",
                """- <post id="编号" author="联系人昵称" time="yyyy-MM-dd HH:mm">动态文字${postExampleTemplate(tier)}</post> 发新动态：""" +
                    "id 写这条新动态的编号——上面朋友圈末尾写了「本次新发的动态编号从 #几 起」，第一条新动态用它，第二条加 1；time 可省略。" +
                    postMediaRule(tier, "上面朋友圈", worldBookRules = byBook, where = "世界书"),
                """- <like post="动态编号" by="联系人昵称"/> 点赞：post 写动态编号，新动态用它的 id，已有动态用朋友圈现状里 # 后面的数字。""",
                """- <comment id="评论编号" post="动态编号" by="联系人昵称" time="HH:mm" replyTo="被回复评论的编号">评论内容</comment> 评论或回复：""" +
                    "评论编号是「动态编号.序号」，新动态下的从 .1 开始，已有动态下接着现状里已有的序号往后排；replyTo 写被回复评论的编号，直接评论时省略；" +
                    "时间不能早于所属动态，回复时不能早于被回复的评论，不能晚于当前时间。",
                "- 可以对这一次新发的动态互动（用它的 id 引用），也可以对朋友圈现状里已有的动态互动（用 # 编号引用）；不必每条动态都有人互动；昵称一字不差用联系人名单里的昵称；禁止替 {{user}} 发动态、点赞或评论。",
                """2. <wechat> 块以 <wechat date="yyyy-MM-dd" chatType="私聊或群聊" chatName="窗口名"> 开始，以 </wechat> 结束。三个属性的含义：date 是这批消息所在的日期；chatType 说明这是哪一种聊天窗口，私聊填 私聊，群聊填 群聊；chatName 是这个窗口在 {{user}} 的微信里显示的名字，也就是对方：私聊填对方联系人的昵称，群聊填群名，都用上面列出的昵称或群名，一字不差。""" +
                    "这部手机是 {{user}} 的，窗口一律以对方命名：chatName 永远不是 {{user}} 自己的昵称「{{wxMe}}」——哪怕是联系人主动来找 {{user}}、这个窗口还没有聊天记录、或者块里也写到了 {{user}}，都一样。" +
                    "写错的样子：林雨和 {{user}} 的私聊写成 chatName=\"{{wxMe}}\"；正确的样子：chatName=\"林雨\"。" +
                    """块内每行一条消息，格式固定为「[HH:mm] [消息类型]发送人: 消息内容」，时间为 24 小时制，接着该窗口聊天记录里已有消息的时间往后写，不要倒退；新消息的时间要贴近当前正文的剧情时间，不能晚于时间标签，也不能只是把很久以前的最后一条记录往后推一两分钟——隔了很久才回应就按隔了这么久的时间写。""" +
                    "聊天记录里的行是已经发出去的旧消息：禁止原样或只改几个字地把它们再写一遍，新消息只写还没有发生的内容，接着最后一条往后聊；" +
                    "这个窗口没有新话可说，这一轮就不写它的块。" +
                    "正文叙述里已经写出来的微信对话不要原样再放进 <wechat> 块，反过来块里的消息也不要和正文重复；正文写到手机响、看消息或回消息时，块里的内容要和正文对得上。",
            ) + listOf(
                "3. 消息类型用方括号标在发送人前面，共${if (normalizeTier(tier) == WX_TIER_TEXT) "六" else "七"}种：",
                "  * [文本]：直接写内容（可以夹 emoji）；说出口的话后面可以跟一句没说出口的心里话，写成 [内心]心里话。",
                "    - [内心] 只在口是心非或情绪起伏大的时候写：说出口的和心里想的不一样，或者心里压着不肯说的话（嘴上逞强、暗自高兴、吃醋、心虚、害怕）。说出口的就是心里想的，就不要写。一轮里最多一两条消息带 [内心]，大多数轮一条都没有；它只能跟在 [文本] 或 [语音] 后面（接在 [语音] 后面时放在整条末尾，不要插在语音片段中间；后台会过滤不会朗读），不能单独成一条，也不要接在 [引用] 后面。用第一人称口语写一两句真正的心里话，可以和说出口的相反。",
                "  * [语音]：只写说出口的话和对应的朗读指令，后台支持同一条内多段切分并合并音频，也会自动过滤行末的 [内心] 标记。规则如下：",
                "    - $SPEECH_PUNCTUATION_RULE",
                "    - $SPEECH_FORBIDDEN_RULE",
                "    - 口语与长度：句首或转折处自然穿插短语气词（如 哼、啧、哎呀、嗯、哈？、欸、唉、哦、切），避免连续多句都用「啊/呀/吧」收尾。单段正文控制在 1~35 字（不含括号指令和末尾 [内心]），可以是「哦。」「切。」「唉。」这类单字反应；内容偏长时不要硬塞成一大段，直接在同一行内拆成多段并各自配括号。",
                "    - $SPEECH_DIRECTIVE_RULE",
                "    - 单段与多段切换：日常短句一条只写 1 个括号即可，不必强行拆段；情绪明显转折或单段偏长时，不要换行，直接在同一行内紧接下一段 `(指令)正文`，如 `(轻快，尾音扬，含笑)欸，你们看我今天这身，行不行？(娇嗔，音量高，语速快)别笑！我认真的。`，单字反应如 `(冷淡，短促，压低声)哦。`。",
                "    - 方言规则：人设里有明确方言或口音的角色可以说方言——括号里先写方言名再写声音状态，正文同步换成地道方言词汇和语序，不能只改括号不改字，如 `(四川话，语速快，泼辣)莫慌嘛，这盘算我请你的。`；人设里没有方言的角色不要用。",
                "    - 行末可在整条 [语音] 的最末尾跟一句 `[内心]心里话`（禁止插在语音片段中间），如 `(恼怒，语速快，音量高)哼，我才不稀罕！(冷淡，短促，压低声)切。[内心]其实一直在等他回话`。app 会把 [语音] 显示成语音条。",
            ) + when (normalizeTier(tier)) {
                WX_TIER_IMAGE -> listOf(
                    "  * [图片]：" + mediaTagRule(WX_MSG_IMAGE, "世界书") +
                        "剧情里有想给对方看的东西就发图，比现实中勤一些，一轮最多两张；",
                )
                WX_TIER_VIDEO -> listOf(
                    "  * [视频]：" + mediaTagRule(WX_MSG_VIDEO, "世界书") +
                        "剧情里有想给对方看的画面就拍一段，比现实中勤一些，一轮最多一段；",
                )
                else -> emptyList()
            } + listOf(
                "  * [红包]：写「金额元|留言」，群聊拼手气写「金额元|份数|留言」。",
                "  * [转账]：写「金额元|说明」，转给群里某个人时写「那个人的昵称|金额元|说明」。",
                "  * [定位]：写「地点名称|详细地址」。",
                "  * [引用]：写「被引用那句的发送人: 原话|回复」，整行最前面的发送人写发这条回复的人（联系人或 {{wxMe}}），不能把被引用的人写到最前面。",
                "  " + when (normalizeTier(tier)) {
                    WX_TIER_IMAGE -> "这个版本没有 [视频]，不要输出它；聊天记录里已有的 [视频] 行是以前发的，只当背景，不要模仿。" +
                        MEDIA_CONTENT_RULE.drop(2) +
                        (if (byBook) worldBookRuleNote(WX_MSG_IMAGE, "世界书") else "")
                    WX_TIER_VIDEO -> "这个版本没有 [图片]，不要输出它；聊天记录里已有的 [图片] 行是以前发的，只当背景，不要模仿。" +
                        MEDIA_CONTENT_RULE.drop(2) +
                        (if (byBook) worldBookRuleNote(WX_MSG_VIDEO, "世界书") else "")
                    else -> "这个版本没有 [图片] 和 [视频]，不要输出它们；聊天记录里已有的 [图片]、[视频] 行是以前发的，只当背景，不要模仿。"
                },
                "  聊天记录里 [内心] 后面是那个人没说出口的话，只有 TA 自己知道：{{user}} 和别的角色都不能像是听见了它，更不能替 {{user}} 写内心。角色只知道 TA 自己参与的对话和看到的朋友圈：不要把别人私聊里的内容、别的渠道的对话或别人没说出口的 [内心] 写进群聊或另一个私聊，也不要让不知道的角色提起它们。" +
                    (if (tierSupportsCall(tier))
                        "聊天记录里的 [视频通话·语音]、[视频通话·画面] 行是以前视频通话留下的记录，只当背景，不要在 <wechat> 块里写这两种行（也不要写 [挂断]）。"
                    else ""),
                "4. 发送人写发这条消息的人的昵称：联系人和群成员用上面列出的昵称，{{user}} 自己发的写「{{wxMe}}」。[引用] 里被引用那句的发送人也一样；整行最前面的发送人仍是发这条回复的人，不要把被引用的人写到最前面。",
                "5. [文本] 以外的类型只在剧情自然需要时才用：情绪上来了、话多、懒得打字的时候发 [语音]；节日、道谢、开玩笑时发 [红包]；剧情里涉及钱时发 [转账]；约见面或报行踪时发 [定位]；想接住对方说过的某句话时用 [引用]。不要为了展示功能硬用。",
                "6. 微信消息要像真人发的：" + LIVENESS_RULE + "条数由这个人和 {{user}} 的关系、正在聊的话题和当下的情绪决定：聊得火热就连发一串短消息，交代一件事或简单应答一两条就够。" +
                    "时间戳跟着正文的时间线走。每个角色的打字习惯跟人设走——口头禅、语气词、emoji 用多少、偏爱哪几个，要像同一个人发出来的（emoji 只用在 [文本] 里，[语音] 不带 emoji）；" +
                    "群聊里说话的人跟着群规模和话题热度走：人少或话题冷清，两三个人说也正常；人多的群话题热起来，五六个人甚至更多人接话也行，短反应也是一条消息；" +
                    "不必人人都发言，有人只回一两个字，有人这轮不吭声也是正常的。",
                "7. 动作行（处理还没被领 / 收的红包、转账）：记录里红包 / 转账行尾标着「待领取 / 已领取」「待收款 / 已收款 / 已退还」「还没点开」「还剩 n 份 / 已抢完」的就是各条的当前状态，在对应窗口的 <wechat> 块里写一行动作行来处理。动作行不算消息行：单独一行，不写时间、不写发送人。" +
                    "私聊块里：[领取红包] 领红包，[收转账] 收转账，[退转账] 退转账——处理的是 {{wxMe}} 发出去、对方还没领 / 收的；操作人就是窗口对方。" +
                    "群聊块里：[抢红包]昵称1、昵称2、… 让群成员去抢最新一条没抢完的拼手气红包（不管谁发的）——昵称一字不差取自群成员名单，按抢的先后顺序写，每人只写一次、各领一份，已经出现在已抢名单里的人不要再写；{{user}} 抢不抢由 TA 自己点，名单里不要写 {{wxMe}}，通常留一份给 TA。" +
                    "红包份数由发红包的人定，可以比群人数少：没被写到名字的成员就是没抢到，他们可以在随后的消息里按各自人设起哄、酸一句手气差、羡慕抢得多的、闹着让再发一个，但绝不能声称自己也抢到了钱；" +
                    "谁抢到了以记录里红包行尾的已抢名单为准，名单里没有的不能冒领；标「已抢完」而名单里没有 {{wxMe}} 的就是 TA 没抢到，只在刚抢完的那一轮调侃手慢，之后的轮次不用再提。抢到 / 收到的在随后的消息行里按金额和关系自然反应（谢谢老板、调侃金额…）。" +
                    "「（系统提示）」行是 app 写的，里面的「你」就是 {{user}}；{{wxMe}} 自己发的红包 / 转账不要写动作行。要不要领 / 收由剧情和关系决定：关系近、金额应景就处理，赌气、开玩笑或场合不合就先挂着；挂着的不用每轮都处理。",
                "",
                "格式示例（名字、时间和内容都是示意——窗口、成员和编号实际按上面列出的和剧情来写；像下面这样，一次回复可以同时写多个窗口，私聊群聊都可以，也可以只有一个块或没有块。时间标签按第一部分的要求，放在所有块的后面。" +
                    "示例里的 [领取红包] 和 [抢红包] 只是演示动作行的写法——动作行处理的是还没被领 / 收的红包和转账（看行尾状态），示例的上下文里并没有这样的红包，不要照抄；" +
                    (if (tierSupportsCall(tier)) "末尾另有一段 [视频来电] 的动作行写法示例，只在剧情真的要打来时用。" else "") +
                    "这个示例假设：上面朋友圈的最后一条是 #4，所以新动态编号从 #5 起；#2 下已有评论 2.1）。" +
                    placeholderNote() + "示例：",
                """<wechat date="2026-12-05" chatType="私聊" chatName="林雨">""",
                "[23:15] [文本]林雨: 在吗[内心]正想找你",
                "[23:16] [语音]林雨: (恼怒，压低声，语速快)啧，我跟你说……今天那个客户真气人！(无奈，低沉，语速慢)算了——不提了，越说越烦。[内心]其实就想让你哄两句",
            ) + chatExampleMedia(
                tier, "林雨", "23:17", image = singleImage, video = VIDEO_TAG_FORMAT,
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
                "[抢红包]林雨、陈阳",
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
            ) + (if (tierSupportsCall(tier)) listOf(
                "",
                "来电动作行的写法示例（只在剧情真的要打来时用：私聊 <wechat> 块里只写这一行、块里不写别的消息行；它不产生消息，接不接由 {{user}} 决定；接通后的通话内容由之后的通话请求产生，正文里不要写）：",
                """<wechat date="2026-12-05" chatType="私聊" chatName="林雨">""",
                "[视频来电]",
                "</wechat>",
            ) else emptyList()) + listOf(
                "",
                "输出前自查一遍：这次回复里有没有 <CurrentDateTime>yyyy-MM-dd HH:mm</CurrentDateTime>？没有就补上；有，再看它不早于聊天记录里最晚一条消息的时间。" +
                        "写了 <wechat> 块的，再看每个块的 chatName：是对方联系人的昵称或群名，不是「{{wxMe}}」；" +
                    "每个块里开口的人，有没有正和 {{user}} 当面在一起、或者发不了消息的，有就把 TA 那几行删掉；" +
                    "和当前剧情相关的微信近况有没有自然接上，不要整轮当微信不存在。",
            ),
        )
    }

    // ----------------------------------------------------------------------
    // What the story is told about the phone (the story variables)
    // ----------------------------------------------------------------------

    /** The story variables of 「正文微信提示词」; see [expandStoryMacros] for what each holds. */
    private val STORY_MACROS = listOf("wxStatus", "wxMe", "wxContacts", "wxGroups", "wxChats", "wxMoments")

    /** Persona characters per contact the story is given (the full text goes to the phone). */
    private const val STORY_PERSONA_CHARS = 120

    /**
     * The text the story is given for the phone: the user's rules with the story variables
     * replaced by the phone's facts. A rules text that uses none of them is left alone and gets
     * the whole 【微信当前状态】 after it, as before the variables existed. Null when there is
     * no phone to tell the story about (no contact, no group, nothing on the feed).
     *
     * [maxMessages] caps private windows, [maxGroupMessages] group windows (负值 = 沿用
     * [maxMessages]，即两版拆开前的行为)；窗口各自的截断在 [storyChats]。
     */
    fun storyEntryContent(
        rules: String,
        data: WechatData,
        maxMessages: Int,
        maxMoments: Int = 10,
        mediaTier: String? = null,
        maxGroupMessages: Int = -1,
        mediaFullCount: Int = HISTORY_FULL_MEDIA_COUNT,
        days: Int = -1,
        hours: Int = 0,
    ): String? {
        // A phone with nobody on it is not something to tell the story about.
        if (data.contacts.none { !it.blocked } && data.chats.none { it.type == WX_CHAT_GROUP } &&
            data.moments.isEmpty()
        ) return null
        val status = storyStatusBlock(data, maxMessages, maxMoments, mediaTier, maxGroupMessages, mediaFullCount, days, hours)
        val text = rules.trim()
        if (!hasStoryVariable(text)) return listOf(text, status).filter { it.isNotBlank() }.joinToString("\n\n")
        return expandStoryMacros(text, data, maxMessages, maxMoments, mediaTier, maxGroupMessages, mediaFullCount, days, hours)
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
        maxGroupMessages: Int = -1,
        mediaFullCount: Int = HISTORY_FULL_MEDIA_COUNT,
        days: Int = -1,
        hours: Int = 0,
    ): String {
        val values = mapOf(
            "wxStatus" to storyStatusBlock(data, maxMessages, maxMoments, mediaTier, maxGroupMessages, mediaFullCount, days, hours),
            "wxMe" to (data.userInfo.nickname.ifBlank { "User" }),
            "wxContacts" to storyContacts(data),
            "wxGroups" to storyGroups(data),
            "wxChats" to storyChats(data, maxMessages, mediaTier, maxGroupMessages, mediaFullCount, days, hours),
            "wxMoments" to momentsStoryBlock(data, maxMoments, mediaTier, mediaFullCount, days, hours),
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
    fun storyStatusBlock(
        data: WechatData,
        maxMessages: Int,
        maxMoments: Int = 10,
        mediaTier: String? = null,
        maxGroupMessages: Int = -1,
        mediaFullCount: Int = HISTORY_FULL_MEDIA_COUNT,
        days: Int = -1,
        hours: Int = 0,
    ): String =
        listOf(
            "【微信当前状态】",
            storyMeLine(data),
            storyContacts(data),
            storyGroups(data),
            storyChats(data, maxMessages, mediaTier, maxGroupMessages, mediaFullCount, days, hours),
            momentsStoryBlock(data, maxMoments, mediaTier, mediaFullCount, days, hours),
        ).filter { it.isNotBlank() }.joinToString("\n")

    /** The feed section of the status block; blank while the feed is empty. */
    private fun momentsStoryBlock(
        data: WechatData,
        maxMoments: Int,
        mediaTier: String? = null,
        mediaFullCount: Int = HISTORY_FULL_MEDIA_COUNT,
        days: Int = -1,
        hours: Int = 0,
    ): String {
        if (data.moments.isEmpty()) return ""
        return "朋友圈现状：\n" + WechatMomentsOps.injectText(data, maxMoments, mediaTier, mediaFullCount, days, hours)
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
    fun storyChats(
        data: WechatData,
        maxMessages: Int,
        mediaTier: String? = null,
        maxGroupMessages: Int = -1,
        mediaFullCount: Int = HISTORY_FULL_MEDIA_COUNT,
        days: Int = -1,
        hours: Int = 0,
    ): String {
        val windows = data.chats + data.contacts
            .filter { !it.blocked }
            .filter { c -> data.chats.none { it.type == WX_CHAT_SINGLE && it.contactId == c.id } }
            .map { c -> WxChat(id = c.id, type = WX_CHAT_SINGLE, contactId = c.id) }
        if (windows.isEmpty()) return ""
        val myName = data.userInfo.nickname.ifBlank { "User" }
        val cutoff = if (days < 0) Long.MIN_VALUE else data.nowMillis -
            (days.toLong() * 86_400_000L + hours.coerceIn(0, 23).toLong() * 3_600_000L)
        // 私聊 / 群聊各用各的窗口上限（负值 = 没拆、都走 maxMessages）。
        val groupMax = if (maxGroupMessages < 0) maxMessages else maxGroupMessages
        return buildString {
            append("各窗口的聊天记录（由早到晚，每行一条，格式：[yyyy-MM-dd HH:mm] [消息类型]昵称: 内容")
            // 支持通话的档位：私聊里的通话行会被模型照抄进 <wechat> 块，补一句"只当背景"（同
            // [callHistoryGuard] 的道理，但这里是非槽位的块头，自存正文预设的用户也能收到）。
            if (tierSupportsCall(mediaTier) &&
                data.chats.any { c -> c.type == WX_CHAT_SINGLE && c.messages.any { it.callId != null } }
            ) {
                append("；[视频通话·语音] / [视频通话·画面] 行是以前视频通话的记录，只当背景，不要在 <wechat> 块里模仿")
            }
            append("）：\n")
            windows.forEach { chat ->
                val limit = if (chat.type == WX_CHAT_GROUP) groupMax else maxMessages
                val windowed = if (days < 0) chat else chat.copy(
                    messages = chat.messages.filter { it.createdAtMillis >= cutoff },
                )
                val pending = latestPrivateUserMessages(windowed).size
                val name = data.chatPromptName(windowed).ifBlank { "?" }
                append("◆ ").append(if (windowed.type == WX_CHAT_GROUP) "群聊「$name」" else "与「$name」的私聊")
                append(
                    when {
                        windowed.messages.isEmpty() ->
                            if (chat.messages.isEmpty()) "（还没有聊天记录）" else "（时间范围内没有聊天记录）"
                        pending > 0 -> "（最后 $pending 条是 $myName 发出、尚未回复的消息）"
                        else -> ""
                    },
                ).append('\n')
                if (windowed.messages.isNotEmpty()) {
                    append(formatHistory(data, windowed, limit.coerceAtLeast(1), mediaTier, mediaFullCount = mediaFullCount)).append('\n')
                }
            }
        }.trimEnd('\n')
    }
}
