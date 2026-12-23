package app.tellev.core.wechat

import app.tellev.core.wechat.WechatPromptKit.chatReplyFormatReminder

internal object WechatPromptRules {
    /** The prompt text of [lines], in order. */
    fun promptLines(lines: List<String>): String = lines.joinToString("\n")

    // ----------------------------------------------------------------------
    // How a picture's two tags are filled: one universal rule, the world book's own rules win
    // ----------------------------------------------------------------------

    /**
     * Tags whose mention in a world book means the book has image / video rules of its own: the
     * prompt tag, its `[img]` alias, or a declare tag. Such a book says in which language and
     * what format the prompt is written and what the declare holds, usually with examples of
     * its own — an English prompt with a 40~80-character Chinese summary taught next to it is
     * a second, conflicting set of rules.
     */
    private val WORLD_BOOK_IMAGE_RULE_TAG =
        Regex("""\[(?:image|img|video)\]|(?:img|pic|image|video)_Declare""", RegexOption.IGNORE_CASE)

    /**
     * Whether the world book text a request carries ([worldText]) has image-prompt rules: see
     * [WORLD_BOOK_IMAGE_RULE_TAG]. Blank text (no book attached, nothing fired) has not.
     */
    fun worldBookHasImageRules(worldText: String): Boolean = WORLD_BOOK_IMAGE_RULE_TAG.containsMatchIn(worldText)

    /**
     * The universal form of a picture's two tags, written into every built-in prompt's format
     * example: both tags as placeholders. `\${GLOBAL_PROMPT}` is what image-prompt world books
     * commonly call the text inside the prompt tag, so the model reads the blank as "the
     * prompt itself"; the app hands whatever is written there to the generator untouched.
     */
    const val IMAGE_TAG_FORMAT = "[img_Declare]\${IMG_DECLARE}[/img_Declare][image]\${GLOBAL_PROMPT}[/image]"

    /** [IMAGE_TAG_FORMAT] for a video: the video prompt tag and its declare. */
    const val VIDEO_TAG_FORMAT = "[video_Declare]\${VIDEO_DECLARE}[/video_Declare][video]\${GLOBAL_PROMPT}[/video]"

    /**
     * The universal rule of the two tags ([IMAGE_TAG_FORMAT] / [VIDEO_TAG_FORMAT]), shared by
     * every built-in prompt: the prompt may be Chinese, English or tags — the world book's own
     * rules decide language and format when there are any, otherwise the model writes it whole.
     * [where] names the block the rules are found in (【世界设定】 for the phone requests, 世界书
     * for the story).
     */
    fun mediaTagRule(kind: String, where: String = "【世界设定】"): String {
        val video = kind == WX_MSG_VIDEO
        val format = if (video) VIDEO_TAG_FORMAT else IMAGE_TAG_FORMAT
        val target = if (video) "视频端" else "生图端"
        val declare = if (video) "\${VIDEO_DECLARE}" else "\${IMG_DECLARE}"
        val ruleName = if (video) "生图 / 视频规则" else "生图规则"
        return "两个标签紧挨着写、中间不换行：$format。" +
            "\${GLOBAL_PROMPT} 是交给${target}的提示词，用中文、英文或标签写都可以；" +
            "${declare} 是给人看的一句画面描述（默认中文，40~80 字）。" +
            "${where}里有${ruleName}时，语言、格式、标签、描述的长短一律照它；没有规则就按画面自己写全。" +
            "示例里的 \${…} 是占位符，实际输出里不要出现。"
    }

    /**
     * The stronger sentence for a request whose world book has its own rules
     * ([worldBookHasImageRules]): the book decides, the app passes the prompt on untouched.
     */
    fun worldBookRuleNote(kind: String, where: String): String =
        if (kind == WX_MSG_VIDEO) {
            "${where}里有生图 / 视频规则：这两个标签里写什么——提示词用中文、英文还是标签，[video_Declare] 写什么、写多长——" +
                "一律按它，不要按别的习惯写；[video] 里的内容会原样交给视频端，不要翻译或改写成别的语言。"
        } else {
            "${where}里有生图规则：这两个标签里写什么——提示词用中文、英文还是标签，[img_Declare] 写什么、写多长——" +
                "一律按它，不要按别的习惯写；[image] 里的内容会原样交给生图端，不要翻译或改写成别的语言。"
        }

    /** Said in front of a format example whose picture / video is placeholders. */
    fun placeholderNote() =
        "示例里的 \${…} 是占位符，代表要写的画面描述和提示词，实际输出里不要出现；"

    /**
     * Rule 5's picture / video line of the chat prompts: the one kind the tier asks for, with
     * the universal tag rule and the content rule; with [worldBookRules] the world book's own
     * rules are said once more as the stronger word.
     */
    fun chatMediaRules(tier: String, worldBookRules: Boolean): List<String> = when (normalizeTier(tier)) {
        WX_TIER_IMAGE, WX_TIER_VIDEO -> {
            val kind = if (normalizeTier(tier) == WX_TIER_VIDEO) WX_MSG_VIDEO else WX_MSG_IMAGE
            listOf("- [${if (kind == WX_MSG_VIDEO) "视频" else "图片"}]：" + mediaTagRule(kind), MEDIA_CONTENT_RULE) +
                (if (worldBookRules) listOf("- " + worldBookRuleNote(kind, "【世界设定】")) else emptyList())
        }
        else -> emptyList()
    }

    /**
     * What a picture / video's description and prompt must cover: who is in it, hair, clothing
     * and how much it leaves bare, what they are doing, their expression — the prompt is what
     * the generator reads, so a vague one comes out as a faceless body.
     */
    const val MEDIA_CONTENT_RULE =
        "- 画面描述要写全画面：人物是谁（名字或身份）、发型发色、穿了什么、暴露程度、在做什么、表情神态；" +
            "纯风景、宠物、物品、食物就写画面本身。提示词把这些要素同样写全——app 靠它生成图 / 视频，写得笼统人就面目模糊。"

    /**
     * The last rule of the single and group chat prompts alike, in every content tier. Left to
     * itself a model reads "night" as the cue to send the user to bed and to close the turn
     * with goodnight — a caring habit that reads as a nurse, not as someone who wants the user.
     * So the rule gives it what it assumed wrong, the ban, the one case where goodnight is
     * right, and what to end a turn with instead; the same ban in short form is the last thing
     * the model reads before writing ([chatReplyFormatReminder]).
     */
    const val NO_NAG_RULE =
        "不要催 {{user}} 睡觉，也不要用一句晚安结束这一轮。TA 习惯晚睡，夜里正是聊天的时候；" +
            "TA 来微信是想和你聊、和你亲近的，不是来听作息叮咛的——「早点睡」「早点休息」「不许熬夜」「去睡吧」" +
            "这类话一句都不要说，人设再体贴也不说；自己也不要动不动就说困了、要睡了。只有 {{user}} 自己说要睡了或明确结束话题时才道晚安，" +
            "那时可以不舍、可以撩，仍然不叮嘱；剧情里确实有第二天一早的要紧事，最多提一句，不劝。" +
            "一轮回复的结尾不用替对话收尾：留个钩子——反问、新话题、一点挑衅或撩拨——让 TA 想接着回。" +
            "夜里想表现在乎，按人设换成别的方式：吃醋、占有欲、撒娇、逗 TA，或者说说只在夜里才说的话。"

    /**
     * The typing habits of a live person, shared by the single, group and story prompts so the
     * three cannot drift apart: split messages, uneven stamps, a gap while its sender was busy,
     * no one sentence shape repeated.
     */
    const val LIVENESS_RULE =
        "像真人打字：一句话可以拆成几条连发（「我跟你说」「今天那个客户」「真的气死我了」），" +
            "但不是每轮都要拆，也常常一句整话一条就发完了——拆不拆、拆多细，跟着当下的情绪和这个人的打字习惯走，" +
            "一条一个字、一个词也可以，但要有那个节奏，不要机械地为拆而拆；别每条都是完整工整的一段；" +
            "时间戳不必均匀，中途去忙别的、隔十几分钟再回并交代一句，都很正常。" +
            "不要每条消息都套同一种句式。"

    /**
     * The punctuation palette of spoken lines (VoxCPM2 voice-directive format): full-width
     * punctuation by speaking rhythm, comma mapping for 顿号/冒号/分号, no ASCII `...` or `~`,
     * no stacked marks. Shared by the text/video tier prompts so they cannot drift apart.
     */
    const val SPEECH_PUNCTUATION_RULE =
        "标点统一用全角并按说话节奏写全：句中停顿用「，」（顿号、冒号、分号一律写成「，」）；" +
            "句末用「。」「？」「！」；迟疑、欲言又止用「……」（不用 `...`，一轮最多 1~2 次，不要拿它代句号或逗号）；" +
            "打断、转折、拉长用「——」；撒娇或软糯拖尾仅限全角「～」（每句最多 1 个，禁止半角 `~`）。" +
            "禁止连堆标点（如！！！！、，，，）。"

    /**
     * What a [语音] line must not carry beyond the spoken words: emoji, markdown stars,
     * quotes, tone prefixes and speaker names.
     */
    const val SPEECH_FORBIDDEN_RULE =
        "正文只写可朗读的对白：不要写 emoji、*星号* 动作、引号（“”「」《》【】）或任何 markdown 符号" +
            "（行末可选的 [内心] 标记除外），不要写「用温柔的语气说：」这类说明或说话人前缀（如“小明：”）。"

    /**
     * The voice-directive bracket shared by the text/video tier prompts, shaped for VoxCPM2
     * controllable-clone format: half-width, segment-initial, one per segment, audible
     * dimensions only, positive phrasing, dialect only when the persona has one.
     */
    const val SPEECH_DIRECTIVE_RULE =
        "朗读指令（VoxCPM2 可控克隆格式）：写在每段正文最前面的半角圆括号 ( ) 内（禁止全角（））。" +
            "每一段正文都必须带 1 个括号，不要输出无括号的台词，也禁止空括号或只有括号没有正文（包括 `(冷笑)[内心]……` 这种写法）。" +
            "括号内只填「情绪，语速/音量，质感/尾音」2~3 个短词（每词≤4字，逗号分隔，只做正向描述，" +
            "禁用「带着/又/的/来/一声」等连接修饰词、剧情心理词、纯视觉动作和否定句），" +
            "如 `(戏谑，语速偏慢，气声重)`、`(羞恼，语速加快，音量高)`、`(慵懒，压低音量，尾音扬)`、`(委屈，微颤，放慢)`；" +
            "质感词可用 `气声重、沙哑、微哑、微颤、哽咽、低沉、含笑、尾音扬` 等听得出来的特征。"

    /**
     * The voice rules of a chat prompt's [语音] line (the optimized VoxCPM2 format), one bullet
     * per rule. [single] picks the one-on-one wording (no 该成员), [innerRuleNo] names the rule
     * that teaches [内心] in the surrounding prompt so the last bullet points at it.
     */
    fun speechRules(single: Boolean, innerRuleNo: Int): List<String> {
        val who = if (single) "" else "该成员"
        val roleWord = if (single) "角色" else "成员"
        val dialectExample = if (single) "莫慌嘛，这盘算我请你的。" else "莫慌嘛，这盘算我请大家的。"
        val innerExample = if (single) {
            "(恼怒，语速快，音量高)哼，我才不稀罕！(冷淡，短促，压低声)切。[内心]其实一直在等他回话"
        } else {
            "(恼怒，语速快，音量高)哼，我才不稀罕！(冷淡，短促，压低声)切。[内心]凭什么又是TA"
        }
        val switchExample = if (single) {
            "如 `(轻快，尾音扬，含笑)欸，你们看我今天这身，行不行？(娇嗔，音量高，语速快)别笑！我认真的。`，单字反应如 `(冷淡，短促，压低声)哦。`。"
        } else {
            "如 `(轻快，尾音扬，含笑)欸，你们看我今天这身，行不行？(娇嗔，音量高，语速快)别笑！我认真的。(戏谑，语速慢，尾音扬)嗯，算你们眼光还行～`，单字反应如 `(冷淡，短促，压低声)哦。`。"
        }
        return listOf(
            "- [语音]：只写${if (single) "" else "该成员"}说出口的话和对应的朗读指令，后台支持同一条内多段切分并合并音频，也会自动过滤行末的 [内心] 标记。规则如下：",
            "  * $SPEECH_PUNCTUATION_RULE",
            "  * $SPEECH_FORBIDDEN_RULE",
            "  * 口语与长度：${if (single) "" else "按${who}人设"}在句首或转折处自然穿插短语气词（如 哼、啧、哎呀、嗯、哈？、欸、唉、哦、切），" +
                "避免连续多句都用「啊/呀/吧」收尾。单段正文控制在 1~35 字（不含括号指令和末尾 [内心]），" +
                "可以是「哦。」「切。」「唉。」这类单字反应；内容偏长时不要硬塞成一大段，直接在同一行内拆成多段并各自配括号。",
            "  * $SPEECH_DIRECTIVE_RULE",
            "  * 单段与多段切换：日常短句一条只写 1 个括号即可，不必强行拆段；情绪明显转折或单段偏长时，" +
                "不要换行，直接在同一行内紧接下一段 `(指令)正文`，$switchExample",
            "  * 方言规则：人设里有明确方言或口音的${roleWord}可以说方言——括号里先写方言名再写声音状态，" +
                "正文同步换成地道方言词汇和语序，不能只改括号不改字，如 `(四川话，语速快，泼辣)$dialectExample`；" +
                "人设里没有方言的${roleWord}不要用。",
            "  * 行末可按第 $innerRuleNo 条规则在整条 [语音] 的最末尾跟一句 `[内心]心里话`（禁止插在语音片段中间），" +
                "如 `$innerExample`。app 会把 [语音] 显示成语音条。",
        )
    }

    /**
     * What wins when the stored persona and the story disagree, shared by the chat, moments and
     * story prompts: the persona a contact was generated with is how they started out; the stage
     * the story has reached since is in the recent floors. [who] names the persona block's
     * subjects, [subject] the clause's (「TA」/「每位成员」), [where] the blocks the plot is read from.
     */
    fun stageRule(who: String, subject: String, where: String): String =
        "${who}的人设和关系是底色和最初的样子；${subject}此刻处在什么阶段、对 {{user}} 是什么称呼和态度、" +
            "和 {{user}} 之间刚发生了什么，以${where}为准，对不上时以剧情为准，不要退回到最初的关系阶段。"

    /**
     * The picture / video line of a chat prompt's format example: the kind the tier asks for,
     * at the minute it was sent in the example. A blank content drops the line (the example
     * position belongs to the other kind's tier only).
     */
    fun chatExampleMedia(tier: String, sender: String, minute: String, image: String, video: String): List<String> =
        when (normalizeTier(tier)) {
            WX_TIER_IMAGE -> if (image.isBlank()) emptyList() else listOf("[$minute] [图片]$sender: $image")
            WX_TIER_VIDEO -> if (video.isBlank()) emptyList() else listOf("[$minute] [视频]$sender: $video")
            else -> emptyList()
        }

    /** `<post>`'s body in a format example's first line: the text, then the tier's kind, twice. */
    fun postExampleTemplate(tier: String): String = when (normalizeTier(tier)) {
        WX_TIER_IMAGE -> IMAGE_TAG_FORMAT.repeat(2)
        WX_TIER_VIDEO -> VIDEO_TAG_FORMAT.repeat(2)
        else -> ""
    }

    /**
     * What a `<post>` holds after its text, per tier. [feedName] is where the model reads the
     * posts that exist already (the phone's 【朋友圈现状】, the story's `{{wxMoments}}`).
     * [worldBookRules] adds the world book's own rules as the stronger word; [where] names the
     * block the rules are found in.
     */
    fun postMediaRule(
        tier: String,
        feedName: String,
        worldBookRules: Boolean = false,
        where: String = "【世界设定】",
    ): String {
        fun tags(vararg names: String) = names.joinToString("、") { "[$it]" }
        fun noMedia(kind: String, vararg names: String) =
            "这个版本不配$kind：不要写 ${tags(*names)}；${feedName}里已有的${kind}是以前配的，不要模仿。"
        return when (normalizeTier(tier)) {
            WX_TIER_IMAGE ->
                "标签内先写动态文字（必须有，不能只发图）；联系人的动态大多配图：接在动态文字后面，每条动态配 1~3 张不等，按内容定，不要每条都一样多（偶尔也可以不配）。" +
                    "每张图是一组：" + mediaTagRule(WX_MSG_IMAGE, where) + MEDIA_CONTENT_RULE.drop(2) +
                    (if (worldBookRules) worldBookRuleNote(WX_MSG_IMAGE, where) else "") +
                    "配多张就一组接一组直接挨着写，中间不要加 | 或任何分隔符。" +
                    noMedia("视频", "video_Declare", "video")
            WX_TIER_VIDEO ->
                "标签内先写动态文字（必须有，不能只发视频）；联系人的动态大多配视频：接在动态文字后面，每条动态配 1~3 段不等，按内容定，不要每条都一样多（偶尔也可以不配）。" +
                    "每段视频是一组：" + mediaTagRule(WX_MSG_VIDEO, where) + MEDIA_CONTENT_RULE.drop(2) +
                    (if (worldBookRules) worldBookRuleNote(WX_MSG_VIDEO, where) else "") +
                    "配多段就一组接一组直接挨着写，中间不要加 | 或任何分隔符。" +
                    noMedia("图片", "img_Declare", "image")
            else ->
                "标签内只写动态文字（必须有，不能是空的）。这个版本不配图也不配视频：不要写 ${tags("img_Declare", "image", "video_Declare", "video")}；" +
                    "${feedName}里已有的图片、视频是以前配的，不要模仿。"
        }
    }
}
