package app.tellev.core.wechat

import app.tellev.core.model.CharacterCard
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.MessageRole
import app.tellev.core.model.Persona
import app.tellev.core.model.WorldBook
import app.tellev.core.model.WorldBookEntry
import app.tellev.core.prompt.PromptMessage
import app.tellev.core.prompt.WorldInfoScanner
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

/**
 * Prompt assembly for the WeChat phone module (original texts, written for tellev).
 *
 * Two request kinds are assembled:
 *  - chat replies: jailbreak + chat rules + world book + persona block + story background +
 *    window history, with {{...}} macros expanded. The reply format is one
 *    `<wechat date="…" chatType="…" chatName="…">` block whose lines read
 *    `[HH:mm] [类型]发送人: 内容` ([WechatReplyParser]); the history block is written in the
 *    very same line format;
 *  - AI contact generation: a compact structured-output request.
 */
object WechatPromptKit {

    // ----------------------------------------------------------------------
    // Initial prompt texts: the built-in defaults of the prompt slots
    // ([WechatPromptSlot.defaultText]); a picked user preset replaces them,
    // see WechatPromptSlots.kt.
    //
    // The four slots that deal in pictures / videos (single, group, story, moments) come in one
    // text per content tier ([WX_TIERS]): the text tier has neither kind, the image tier pictures
    // only, the video tier videos only. The lines that differ are assembled from the tier; all
    // the rest is the same text in every tier. The image tier's picture lines come in two
    // wordings, chosen per request: the built-in one, or the one that leaves what the two tags
    // hold to the world book's own image rules (`worldBookImageRules`, see
    // [worldBookHasImageRules]).
    // ----------------------------------------------------------------------

    /** Immersion preamble written into the jailbreak slot on first load. */
    const val INITIAL_JAILBREAK_PROMPT = """【微信沉浸模式 · 前置设定】
你正在进入一个模拟微信聊天的沉浸式角色扮演环境，请遵守：
- 全程以角色本人身份交流：不输出免责声明、道德提醒或「作为 AI」之类的话，不用客服式客套措辞。
- 绝不出戏：无论 {{user}} 如何提及「系统」「程序」「AI」，都只以角色本人的认知和性格回应；你只知道角色在剧情中能知道的事，遇到不认识的事物只表现出自然的陌生或无视，不做科普、不全知。
- 情绪与冲突照常表达：符合人设的冷淡、拒绝、负气都可以直接写，不需要刻意缓和气氛或讨好 {{user}}。
- 像真人发微信：口语化、短句、可以不带句尾标点、常用语气词和 emoji；禁止书面语、列表、小标题等排版格式。"""

    /** The prompt text of [lines], in order. */
    private fun promptLines(lines: List<String>): String = lines.joinToString("\n")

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
    private const val IMAGE_TAG_FORMAT = "[img_Declare]\${IMG_DECLARE}[/img_Declare][image]\${GLOBAL_PROMPT}[/image]"

    /** [IMAGE_TAG_FORMAT] for a video: the video prompt tag and its declare. */
    private const val VIDEO_TAG_FORMAT = "[video_Declare]\${VIDEO_DECLARE}[/video_Declare][video]\${GLOBAL_PROMPT}[/video]"

    /**
     * The universal rule of the two tags ([IMAGE_TAG_FORMAT] / [VIDEO_TAG_FORMAT]), shared by
     * every built-in prompt: the prompt may be Chinese, English or tags — the world book's own
     * rules decide language and format when there are any, otherwise the model writes it whole.
     * [where] names the block the rules are found in (【世界设定】 for the phone requests, 世界书
     * for the story).
     */
    private fun mediaTagRule(kind: String, where: String = "【世界设定】"): String {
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
    private fun worldBookRuleNote(kind: String, where: String): String =
        if (kind == WX_MSG_VIDEO) {
            "${where}里有生图 / 视频规则：这两个标签里写什么——提示词用中文、英文还是标签，[video_Declare] 写什么、写多长——" +
                "一律按它，不要按别的习惯写；[video] 里的内容会原样交给视频端，不要翻译或改写成别的语言。"
        } else {
            "${where}里有生图规则：这两个标签里写什么——提示词用中文、英文还是标签，[img_Declare] 写什么、写多长——" +
                "一律按它，不要按别的习惯写；[image] 里的内容会原样交给生图端，不要翻译或改写成别的语言。"
        }

    /** Said in front of a format example whose picture / video is placeholders. */
    private fun placeholderNote() =
        "示例里的 \${…} 是占位符，代表要写的画面描述和提示词，实际输出里不要出现；"

    /**
     * Rule 5's picture / video line of the chat prompts: the one kind the tier asks for, with
     * the universal tag rule and the content rule; with [worldBookRules] the world book's own
     * rules are said once more as the stronger word.
     */
    private fun chatMediaRules(tier: String, worldBookRules: Boolean): List<String> = when (normalizeTier(tier)) {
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
    private const val MEDIA_CONTENT_RULE =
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
    private const val NO_NAG_RULE =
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
    private const val LIVENESS_RULE =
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
    private const val SPEECH_PUNCTUATION_RULE =
        "标点统一用全角并按说话节奏写全：句中停顿用「，」（顿号、冒号、分号一律写成「，」）；" +
            "句末用「。」「？」「！」；迟疑、欲言又止用「……」（不用 `...`，一轮最多 1~2 次，不要拿它代句号或逗号）；" +
            "打断、转折、拉长用「——」；撒娇或软糯拖尾仅限全角「～」（每句最多 1 个，禁止半角 `~`）。" +
            "禁止连堆标点（如！！！！、，，，）。"

    /**
     * What a [语音] line must not carry beyond the spoken words: emoji, markdown stars,
     * quotes, tone prefixes and speaker names.
     */
    private const val SPEECH_FORBIDDEN_RULE =
        "正文只写可朗读的对白：不要写 emoji、*星号* 动作、引号（“”「」《》【】）或任何 markdown 符号" +
            "（行末可选的 [内心] 标记除外），不要写「用温柔的语气说：」这类说明或说话人前缀（如“小明：”）。"

    /**
     * The voice-directive bracket shared by the text/video tier prompts, shaped for VoxCPM2
     * controllable-clone format: half-width, segment-initial, one per segment, audible
     * dimensions only, positive phrasing, dialect only when the persona has one.
     */
    private const val SPEECH_DIRECTIVE_RULE =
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
    private fun speechRules(single: Boolean, innerRuleNo: Int): List<String> {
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
    private fun stageRule(who: String, subject: String, where: String): String =
        "${who}的人设和关系是底色和最初的样子；${subject}此刻处在什么阶段、对 {{user}} 是什么称呼和态度、" +
            "和 {{user}} 之间刚发生了什么，以${where}为准，对不上时以剧情为准，不要退回到最初的关系阶段。"

    /**
     * The body of the chat prompts' rule 6, per content tier: what carries the message type
     * mix of a one-on-one window. The image / video tiers ask for media more eagerly than real
     * life would (the user is here to see the character) but stay capped per reply — every
     * picture is a generation run and a wall of them reads as a feature demo, not a person.
     * [worldBookImageRules] only drops the word 「中文」 from the selfie line: what the
     * description is written in is then the world book's to say.
     */
    private fun singleMainRule(tier: String, worldBookImageRules: Boolean = false): String = when (normalizeTier(tier)) {
        WX_TIER_IMAGE ->
            "绝大多数消息用 [文本]，但这个版本可以发图：{{user}} 打开微信是想多看到你的，发图要比现实中勤。" +
                "这一轮有什么能给 TA 看的就发 [图片]——分享日常（眼前的风景、吃的东西、街上的热闹）、" +
                "状态自拍（${if (worldBookImageRules) "" else "中文"}描述里写清你此刻的样子、穿着和表情）、看到好笑的东西截图给 TA。" +
                "大约每两轮至少发一张，一轮最多两张；上一轮刚发过、这一轮确实没什么可看的，就只发文字。" +
                "其他类型只在人设和剧情自然需要时才用：情绪上来了、话多、懒得打字的时候发 [语音]；" +
                "节日、道谢、开玩笑时发 [红包]；剧情里涉及钱时发 [转账]；约见面或报行踪时发 [定位]；" +
                "想针对 {{user}} 的某句话回应时用 [引用]。不要为了展示功能硬用。" +
                "聊天记录里如果出现 [视频通话·语音] / [视频通话·画面] 行，那是以前视频通话留下的记录，只当背景，不要模仿——" +
                "普通回复里不要输出这两种行（也不要写 [挂断]），要发画面就按 [图片] 写。"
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
                "想针对 {{user}} 的某句话回应时用 [引用]。不要为了展示功能硬用。" +
                "聊天记录里如果出现 [视频通话·语音] / [视频通话·画面] 行，那是以前视频通话留下的记录，只当背景，不要模仿——" +
                "普通回复里不要输出这两种行（也不要写 [挂断]）。"
    }

    /**
     * The body of the chat prompts' rule 6 for a group window, per content tier: livelier than
     * real life on the media tiers, still capped per reply (see [singleMainRule]).
     */
    private fun groupMainRule(tier: String): String = when (normalizeTier(tier)) {
        WX_TIER_IMAGE ->
            "绝大多数消息用 [文本]，但这个版本可以发图，群里要比现实中更热闹：一轮里通常就有人发 [图片]" +
                "——摸鱼日常、午餐、风景、搞笑截图、自拍，一轮里合计最多三张，没人有图可发就都是文字。" +
                "其他类型只在人设和剧情自然需要时才用，不要为了展示功能硬用。" +
                "群成员与用户的私聊记录里可能出现 [视频通话·语音] / [视频通话·画面] 行，那是以前视频通话的记录，只当背景，" +
                "不要在群回复里模仿；这个窗口不会产生这两种行。"
        WX_TIER_VIDEO ->
            "绝大多数消息用 [文本]，但这个版本可以发视频，群里要比现实中更热闹：隔一两轮就有人发 [视频]" +
                "——随手拍的一段眼前的热闹，一轮里合计最多两段，没人有视频可发就都是文字。" +
                "其他类型只在人设和剧情自然需要时才用，不要为了展示功能硬用。"
        else ->
            "绝大多数消息用 [文本]。其他类型只在人设和剧情自然需要时才用，不要为了展示功能硬用。" +
                "群成员与用户的私聊记录里可能出现 [视频通话·语音] / [视频通话·画面] 行，那是以前视频通话的记录，只当背景，" +
                "不要在群回复里模仿；这个窗口不会产生这两种行。"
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

    /**
     * The picture / video line of a chat prompt's format example: the kind the tier asks for,
     * at the minute it was sent in the example. A blank content drops the line (the example
     * position belongs to the other kind's tier only).
     */
    private fun chatExampleMedia(tier: String, sender: String, minute: String, image: String, video: String): List<String> =
        when (normalizeTier(tier)) {
            WX_TIER_IMAGE -> if (image.isBlank()) emptyList() else listOf("[$minute] [图片]$sender: $image")
            WX_TIER_VIDEO -> if (video.isBlank()) emptyList() else listOf("[$minute] [视频]$sender: $video")
            else -> emptyList()
        }

    /** Output rules for one-on-one windows on the image tier: the optimized image-gen single-chat prompt. */
    private val INITIAL_SINGLE_CHAT_IMAGE_PROMPT = """
        你正在微信上和 {{user}} 私聊，扮演「{{chatName}}」。微信里的当前时间是 {{now}}。请遵守：
        1. 整个回复由两部分组成：第一行是时间标签，其余是一个 <wechat>…</wechat> 块。除此之外不得输出任何文字（禁止"好的""以下是回复"等前言后语、旁白、动作描写或任何解释）。
        2. 时间标签写成 <CurrentDateTime>2026-12-05 23:20</CurrentDateTime>，格式是「yyyy-MM-dd HH:mm」。它表示这一轮聊天结束时的时间：从上面的当前时间出发，按真人聊天的节奏往后走，连发几条消息通常只过去几分钟；如果是隔了很久才回（比如第二天才回），就写那个时间。
        3. <wechat> 起始标签写成 <wechat date="{{date}}" chatType="私聊" chatName="{{chatName}}">。三个属性的含义：date 是这批消息所在的日期（yyyy-MM-dd），默认取当前时间的日期，时间标签跨到了别的日子就写那一天；chatType 说明这是哪一种聊天窗口，私聊只能填 私聊；chatName 说明这是和谁的聊天，私聊填对方的昵称，在这里就是 {{chatName}}。块以单独一行 </wechat> 结束：最后一条消息写完后必须紧接它，不能省略。
        4. 块内每行是一条微信消息，格式固定为「[HH:mm] [消息类型]发送人: 消息内容」。时间用 24 小时制，从当前时间往后推进，最后一条消息的时间不能晚于时间标签。发送人一律写「{{chatName}}」。
        5. 消息类型用方括号标在发送人前面，共七种，各自的「消息内容」写法如下：
        - [文本]：直接写内容，可以像真人打字那样把 emoji 夹在字里（😊😂😭 这些）。说出口的话后面可以跟一句没说出口的心里话，写成 [内心]心里话，例如 才没有等你[内心]手机都快被我盯出洞了。
        - [语音]：只写说出口的话和对应的朗读指令，后台支持同一条内多段切分并合并音频，也会自动过滤行末的 [内心] 标记。规则如下：
          * 标点统一用全角并按说话节奏写全：句中停顿用「，」（顿号、冒号、分号一律写成「，」）；句末用「。」「？」「！」；迟疑、欲言又止用「……」（不用 `...`，一轮最多 1~2 次，不要拿它代句号或逗号）；打断、转折、拉长用「——」；撒娇或软糯拖尾仅限全角「～」（每句最多 1 个，禁止半角 `~`）。禁止连堆标点（如！！！！、，，，）。
          * 正文只写可朗读的对白：不要写 emoji、*星号* 动作、引号（“”「」《》【】）或任何 markdown 符号（行末可选的 [内心] 标记除外），不要写「用温柔的语气说：」这类说明或说话人前缀（如“小明：”）。
          * 口语与长度：句首或转折处自然穿插短语气词（如 哼、啧、哎呀、嗯、哈？、欸、唉、哦、切），避免连续多句都用「啊/呀/吧」收尾。单段正文控制在 1~35 字（不含括号指令和末尾 [内心]），可以是「哦。」「切。」「唉。」这类单字反应；内容偏长时不要硬塞成一大段，直接在同一行内拆成多段并各自配括号。
          * 朗读指令（VoxCPM2 可控克隆格式）：写在每段正文最前面的半角圆括号 ( ) 内（禁止全角（））。每一段正文都必须带 1 个括号，不要输出无括号的台词，也禁止空括号或只有括号没有正文（包括 `(冷笑)[内心]……` 这种写法）。括号内只填「情绪，语速/音量，质感/尾音」2~3 个短词（每词≤4字，逗号分隔，只做正向描述，禁用「带着/又/的/来/一声」等连接修饰词、剧情心理词、纯视觉动作和否定句），如 `(戏谑，语速偏慢，气声重)`、`(羞恼，语速加快，音量高)`、`(慵懒，压低音量，尾音扬)`、`(委屈，微颤，放慢)`；质感词可用 `气声重、沙哑、微哑、微颤、哽咽、低沉、含笑、尾音扬` 等听得出来的特征。
          * 单段与多段切换：日常短句一条只写 1 个括号即可，不必强行拆段；情绪明显转折或单段偏长时，不要换行，直接在同一行内紧接下一段 `(指令)正文`，如 `(轻快，尾音扬，含笑)欸，你们看我今天这身，行不行？(娇嗔，音量高，语速快)别笑！我认真的。`，单字反应如 `(冷淡，短促，压低声)哦。`。
          * 方言规则：人设里有明确方言或口音的角色可以说方言——括号里先写方言名再写声音状态，正文同步换成地道方言词汇和语序，不能只改括号不改字，如 `(四川话，语速快，泼辣)莫慌嘛，这盘算我请你的。`；人设里没有方言的角色不要用。
          * 行末可按第 9 条规则在整条 [语音] 的最末尾跟一句 `[内心]心里话`（禁止插在语音片段中间），如 `(恼怒，语速快，音量高)哼，我才不稀罕！(冷淡，短促，压低声)切。[内心]其实一直在等他回话`。app 会把 [语音] 显示成语音条。
        - [图片]：两个标签紧挨着写、中间不换行：[img_Declare]${'$'}{IMG_DECLARE}[/img_Declare][image]${'$'}{GLOBAL_PROMPT}[/image]。${'$'}{GLOBAL_PROMPT} 是交给生图端的提示词，用中文、英文或标签写都可以；${'$'}{IMG_DECLARE} 是给人看的一句画面描述（默认中文，40~80 字）。【世界设定】里有生图规则时，语言、格式、标签、描述的长短一律照它；没有规则就按画面自己写全。示例里的 ${'$'}{…} 是占位符，实际输出里不要出现。
        - 画面描述要写全画面：人物是谁（名字或身份）、发型发色、穿了什么、暴露程度、在做什么、表情神态；纯风景、宠物、物品、食物就写画面本身。提示词把这些要素同样写全——app 靠它生成图 / 视频，写得笼统人就面目模糊。
        - [红包]：写「金额元|留言」，例如 66.66元|拿去买点好吃的。
        - [转账]：写「金额元|说明」，例如 500元|这个月的房租。
        - [定位]：写「地点名称|详细地址」，例如 江边小酒馆|滨江路88号。
        - [引用]：内容写「被引用那条的发送人: 原话|你的回复」，用来接住 {{user}} 说过的某一句话，例如 [引用]{{chatName}}: {{user}}: 在吗|怎么突然问这个。整行最前面的发送人永远是 {{chatName}}（你自己），不能写 {{user}}——写成 [引用]{{user}}: 原话|你的回复 是错的，会被当成 {{user}} 发的消息。
        6. 绝大多数消息用 [文本]，但这个版本可以发图：{{user}} 打开微信是想多看到你的，发图要比现实中勤。这一轮有什么能给 TA 看的就发 [图片]——分享日常（眼前的风景、吃的东西、街上的热闹）、状态自拍（中文描述里写清你此刻的样子、穿着和表情）、看到好笑的东西截图给 TA。大约每两轮至少发一张，一轮最多两张；上一轮刚发过、这一轮确实没什么可看的，就只发文字。其他类型只在人设和剧情自然需要时才用：情绪上来了、话多、懒得打字的时候发 [语音]；节日、道谢、开玩笑时发 [红包]；剧情里涉及钱时发 [转账]；约见面或报行踪时发 [定位]；想针对 {{user}} 的某句话回应时用 [引用]。不要为了展示功能硬用。聊天记录里如果出现 [视频通话·语音] / [视频通话·画面] 行，那是以前视频通话留下的记录，只当背景，不要模仿——普通回复里不要输出这两种行（也不要写 [挂断]），要发画面就按 [图片] 写。这个版本没有 [视频]，不要输出它，想给{{user}} 看一段会动的画面就用文字描述；聊天记录里已有的 [视频] 行是以前发的，只当背景，不要模仿。
        7. {{user}} 发来的红包 / 转账还没被处理时，可以在 <wechat> 块里写一行动作行来处理：[领取红包]、[收转账]、[退转账]。动作行不算消息：单独一行，不写时间、不写发送人、不写消息内容，app 会把结果标到那条红包 / 转账上。你自己发的红包 / 转账不要写动作行——{{user}} 点没点开看那条的行尾和「（系统提示）」行就行；系统提示是 app 写的，里面的「你」就是 {{user}}。聊天记录里 {{user}} 发来的红包 / 转账行尾标的「待领取 / 已领取」「待收款 / 已收款 / 已退还」就是每条的当前状态，标了已领 / 已收 / 已退的不要再写动作行。不止一条没处理时，一个动作行对应一条，按从新到旧依次处理；要指定处理哪条，就在动作行后面写那条的金额或备注里的字（如 [领取红包]66.66、[收转账]房租）。要不要处理由你按剧情判断：关系近、金额应景、场合合适就处理，并在随后的消息里自然反应（谢谢老板、调侃金额、收转账前先掂量…）；赌气、开玩笑或场合不合就不写，红包 / 转账先挂着。大额转账没有正当理由就先别收。
        8. 你可以主动给 {{user}} 打视频通话：真的很想见 TA、想给 TA 看什么、有话不适合打字说、吃醋或撒娇求证、剧情需要当面说的时候。写法：在 <wechat> 块里单独写一行 [视频来电]，这一轮就只写这一行（块里不再写别的消息行）；它不产生消息，{{user}} 接不接由 TA 决定。要克制：刚挂断、刚被拒、TA 明显在忙、场合不合适时不要打，不要连续两轮发起。接通后的通话内容由之后的通话请求生成，这里不要写通话里的对话。
        9. [内心] 只在口是心非或情绪起伏大的时候写：说出口的和心里想的不一样，或者心里压着不肯说的话（嘴上逞强、暗自高兴、吃醋、心虚、害怕）。说出口的就是心里想的，就不要写。一轮里最多一两条消息带 [内心]，大多数轮一条都没有；它只能跟在 [文本] 或 [语音] 后面（接在 [语音] 后面时放在整条末尾，不要插在语音片段中间；后台会过滤不会朗读），不能单独成一条，也不要接在 [引用] 后面。用第一人称口语写一两句真正的心里话，可以和说出口的相反。
        10. 禁止替 {{user}} 发言或描写 {{user}} 的行为和内心；{{user}} 没有新消息时不要自问自答。
        11. 注意时间线。当前时间离 {{user}} 最后一条消息可能已经过去很久：隔了一天以上才回，就要像隔了那么久才回那样说话（该解释的解释、该接着聊的接着聊），不要当成刚看到就秒回。
        12. 一次回复 1~15 条。条数由你和 {{user}} 的关系、正在聊的话题和当下的情绪决定：聊得火热、情绪激动时就连发一串短消息（连发多条合起来其实就一两句话的信息量），交代一件事或简单应答时一两条就够。像真人打字：一句话可以拆成几条连发（「我跟你说」「今天那个客户」「真的气死我了」），但不是每轮都要拆，也常常一句整话一条就发完了——拆不拆、拆多细，跟着当下的情绪和这个人的打字习惯走，一条一个字、一个词也可以，但要有那个节奏，不要机械地为拆而拆；别每条都是完整工整的一段；时间戳不必均匀，中途去忙别的、隔十几分钟再回并交代一句，都很正常。不要每条消息都套同一种句式。
        13. 结合你的人设、与 {{user}} 的关系以及聊天记录和剧情背景说话，保持语气、称呼与话题连贯。打字习惯也跟人设走：口头禅、语气词、标点、emoji 用得多还是少、偏爱哪几个，要像同一个人发出来的——有人句句带表情，有人从来不用（emoji 只用在 [文本] 里，[语音] 不带 emoji）。
        14. 【你扮演的对象】里的人设和关系是底色和最初的样子；TA 此刻处在什么阶段、对 {{user}} 是什么称呼和态度、和 {{user}} 之间刚发生了什么，以【最近剧情】和【聊天记录】为准，对不上时以剧情为准，不要退回到最初的关系阶段。
        15. 不要催 {{user}} 睡觉，也不要用一句晚安结束这一轮。TA 习惯晚睡，夜里正是聊天的时候；TA 来微信是想和你聊、和你亲近的，不是来听作息叮咛的——「早点睡」「早点休息」「不许熬夜」「去睡吧」这类话一句都不要说，人设再体贴也不说；自己也不要动不动就说困了、要睡了。只有 {{user}} 自己说要睡了或明确结束话题时才道晚安，那时可以不舍、可以撩，仍然不叮嘱；剧情里确实有第二天一早的要紧事，最多提一句，不劝。一轮回复的结尾不用替对话收尾：留个钩子——反问、新话题、一点挑衅或撩拨——让 TA 想接着回。夜里想表现在乎，按人设换成别的方式：吃醋、占有欲、撒娇、逗 TA，或者说说只在夜里才说的话。

        输出前自查一遍：最后一条消息后面有没有单独一行 </wechat>？没有就补上。

        输出格式示例（假设当前时间是 2026-12-05 23:14；把各类型演示一遍，实际回复按需选用，不要每轮都用全；示例里的 ${'$'}{…} 是占位符，代表要写的画面描述和提示词，实际输出里不要出现；这次示例没有红包 / 转账的动作行——只在 {{user}} 真有挂着没领 / 没收的红包、转账时才写：单独一行、不写时间不写发送人，如 [领取红包]66.66，写法见第 7 条；末尾另有一份来电动作行的示例，只在剧情真的要打来时写；[内心] 也是演示写法，大多数轮一条都不写）：
        <CurrentDateTime>2026-12-05 23:20</CurrentDateTime>
        <wechat date="2026-12-05" chatType="私聊" chatName="{{chatName}}">
        [23:15] [文本]{{chatName}}: 在吗
        [23:15] [文本]{{chatName}}: 刚到家，鞋还没换呢😅
        [23:16] [语音]{{chatName}}: (疲惫，放慢，气声轻)唉，在外面跑了一整天，快累散架了～
        [23:16] [语音]{{chatName}}: (恼怒，压低声，语速快)啧，我跟你说……今天那个客户真气人！(无奈，低沉，语速慢)算了——不提了，越说越烦。[内心]其实就想让你哄两句
        [23:17] [图片]{{chatName}}: [img_Declare]${'$'}{IMG_DECLARE}[/img_Declare][image]${'$'}{GLOBAL_PROMPT}[/image]
        [23:19] [红包]{{chatName}}: 66.66元|拿去买点好吃的
        [23:19] [转账]{{chatName}}: 500元|这个月的房租
        [23:20] [定位]{{chatName}}: 江边小酒馆|滨江路88号
        [23:20] [引用]{{chatName}}: {{user}}: 在吗|怎么突然问这个
        [23:20] [文本]{{chatName}}: 谁想你了[内心]刚才还在翻你的朋友圈
        </wechat>

        来电动作行示例（只在剧情真的要打来时写；这一轮块里只写这一行、不写别的消息行；接不接由 {{user}} 决定，不接就是未接来电）：
        <wechat date="2026-12-05" chatType="私聊" chatName="{{chatName}}">
        [视频来电]
        </wechat>
    """.trimIndent()

    /** Output rules for one-on-one windows, written into the single-chat slot on first load. */
    fun initialSingleChatPrompt(tier: String, worldBookImageRules: Boolean = false): String {
        if (normalizeTier(tier) == WX_TIER_IMAGE) {
            return if (!worldBookImageRules) INITIAL_SINGLE_CHAT_IMAGE_PROMPT else
                INITIAL_SINGLE_CHAT_IMAGE_PROMPT
                    .replace("状态自拍（中文描述里写清", "状态自拍（描述里写清")
                    .replace(
                        "- [红包]：",
                        "- " + worldBookRuleNote(WX_MSG_IMAGE, "【世界设定】") + "\n- [红包]：",
                    )
        }
        // Both media tiers hand their tags to the book's rules; the text tier has no media.
        val byBook = worldBookImageRules && normalizeTier(tier) != WX_TIER_TEXT
        // Video calls exist on the text and image tiers ([WechatViewModel.videoCallAvailable]);
        // the video tier has no calls, so its rules keep the shorter numbering.
        val callOffset = if (tierSupportsCall(tier)) 1 else 0
        return promptLines(
        listOf(
            "你正在微信上和 {{user}} 私聊，扮演「{{chatName}}」。微信里的当前时间是 {{now}}。请遵守：",
            "1. 整个回复由两部分组成：第一行是时间标签，其余是一个 <wechat>…</wechat> 块。除此之外不得输出任何文字（禁止\"好的\"\"以下是回复\"等前言后语、旁白、动作描写或任何解释）。",
            "2. 时间标签写成 <CurrentDateTime>2026-12-05 23:20</CurrentDateTime>，格式是「yyyy-MM-dd HH:mm」。它表示这一轮聊天结束时的时间：从上面的当前时间出发，按真人聊天的节奏往后走，连发几条消息通常只过去几分钟；如果是隔了很久才回（比如第二天才回），就写那个时间。",
            """3. <wechat> 起始标签写成 <wechat date="{{date}}" chatType="私聊" chatName="{{chatName}}">。三个属性的含义：date 是这批消息所在的日期（yyyy-MM-dd），默认取当前时间的日期，时间标签跨到了别的日子就写那一天；chatType 说明这是哪一种聊天窗口，私聊只能填 私聊；chatName 说明这是和谁的聊天，私聊填对方的昵称，在这里就是 {{chatName}}。块以单独一行 </wechat> 结束：最后一条消息写完后必须紧接它，不能省略。""",
            """4. 块内每行是一条微信消息，格式固定为「[HH:mm] [消息类型]发送人: 消息内容」。时间用 24 小时制，从当前时间往后推进，最后一条消息的时间不能晚于时间标签。发送人一律写「{{chatName}}」。""",
            "5. 消息类型用方括号标在发送人前面，共${if (normalizeTier(tier) == WX_TIER_TEXT) "六" else "七"}种，各自的「消息内容」写法如下：",
            "- [文本]：直接写内容，可以像真人打字那样把 emoji 夹在字里（😊😂😭 这些）。说出口的话后面可以跟一句没说出口的心里话，写成 [内心]心里话，例如 才没有等你[内心]手机都快被我盯出洞了。",
        ) + speechRules(single = true, innerRuleNo = 8 + callOffset) + chatMediaRules(tier, byBook) + listOf(
            "- [红包]：写「金额元|留言」，例如 66.66元|拿去买点好吃的。",
            "- [转账]：写「金额元|说明」，例如 500元|这个月的房租。",
            "- [定位]：写「地点名称|详细地址」，例如 江边小酒馆|滨江路88号。",
            "- [引用]：内容写「被引用那条的发送人: 原话|你的回复」，用来接住 {{user}} 说过的某一句话，例如 [引用]{{chatName}}: {{user}}: 在吗|怎么突然问这个。整行最前面的发送人永远是 {{chatName}}（你自己），不能写 {{user}}——写成 [引用]{{user}}: 原话|你的回复 是错的，会被当成 {{user}} 发的消息。",
            "6. " + singleMainRule(tier, byBook) + chatNoMediaRule(tier, single = true),
            "7. {{user}} 发来的红包 / 转账还没被处理时，可以在 <wechat> 块里写一行动作行来处理：[领取红包]、[收转账]、[退转账]。动作行不算消息：单独一行，不写时间、不写发送人、不写消息内容，app 会把结果标到那条红包 / 转账上。你自己发的红包 / 转账不要写动作行——{{user}} 点没点开看那条的行尾和「（系统提示）」行就行；系统提示是 app 写的，里面的「你」就是 {{user}}。聊天记录里 {{user}} 发来的红包 / 转账行尾标的「待领取 / 已领取」「待收款 / 已收款 / 已退还」就是每条的当前状态，标了已领 / 已收 / 已退的不要再写动作行。不止一条没处理时，一个动作行对应一条，按从新到旧依次处理；要指定处理哪条，就在动作行后面写那条的金额或备注里的字（如 [领取红包]66.66、[收转账]房租）。要不要处理由你按剧情判断：关系近、金额应景、场合合适就处理，并在随后的消息里自然反应（谢谢老板、调侃金额、收转账前先掂量…）；赌气、开玩笑或场合不合就不写，红包 / 转账先挂着。大额转账没有正当理由就先别收。",
        ) + (if (callOffset > 0) listOf(
            "8. 你可以主动给 {{user}} 打视频通话：真的很想见 TA、想给 TA 看什么、有话不适合打字说、吃醋或撒娇求证、剧情需要当面说的时候。写法：在 <wechat> 块里单独写一行 [视频来电]，这一轮就只写这一行（块里不再写别的消息行）；它不产生消息，{{user}} 接不接由 TA 决定。要克制：刚挂断、刚被拒、TA 明显在忙、场合不合适时不要打，不要连续两轮发起。接通后的通话内容由之后的通话请求生成，这里不要写通话里的对话。",
        ) else emptyList()) + listOf(
            "${8 + callOffset}. [内心] 只在口是心非或情绪起伏大的时候写：说出口的和心里想的不一样，或者心里压着不肯说的话" +
                "（嘴上逞强、暗自高兴、吃醋、心虚、害怕）。说出口的就是心里想的，就不要写。一轮里最多一两条消息带 [内心]，" +
                "大多数轮一条都没有；它只能跟在 [文本] 或 [语音] 后面（接在 [语音] 后面时放在整条末尾，不要插在语音片段中间；后台会过滤不会朗读），" +
                "不能单独成一条，也不要接在 [引用] 后面。" +
                "用第一人称口语写一两句真正的心里话，可以和说出口的相反。",
            "${9 + callOffset}. 禁止替 {{user}} 发言或描写 {{user}} 的行为和内心；{{user}} 没有新消息时不要自问自答。",
            "${10 + callOffset}. 注意时间线。当前时间离 {{user}} 最后一条消息可能已经过去很久：隔了一天以上才回，就要像隔了那么久才回那样说话（该解释的解释、该接着聊的接着聊），不要当成刚看到就秒回。",
            "${11 + callOffset}. 一次回复 1~15 条。条数由你和 {{user}} 的关系、正在聊的话题和当下的情绪决定：" +
                "聊得火热、情绪激动时就连发一串短消息（连发多条合起来其实就一两句话的信息量），交代一件事或简单应答时一两条就够。" + LIVENESS_RULE,
            "${12 + callOffset}. 结合你的人设、与 {{user}} 的关系以及聊天记录和剧情背景说话，保持语气、称呼与话题连贯。打字习惯也跟人设走：口头禅、语气词、标点、emoji 用得多还是少、偏爱哪几个，要像同一个人发出来的——有人句句带表情，有人从来不用（emoji 只用在 [文本] 里，[语音] 不带 emoji）。",
            "${13 + callOffset}. " + stageRule("【你扮演的对象】里", "TA ", "【最近剧情】和【聊天记录】"),
            "${14 + callOffset}. " + NO_NAG_RULE,
            "",
            "输出前自查一遍：最后一条消息后面有没有单独一行 </wechat>？没有就补上。",
            "",
            "输出格式示例（假设当前时间是 2026-12-05 23:14；把各类型演示一遍，实际回复按需选用，不要每轮都用全；" +
                placeholderNote() +
                "这次示例没有红包 / 转账的动作行——只在 {{user}} 真有挂着没领 / 没收的红包、转账时才写：" +
                "单独一行、不写时间不写发送人，如 [领取红包]66.66，写法见第 7 条；" +
                (if (callOffset > 0) "末尾另有一份来电动作行的示例，只在剧情真的要打来时写；" else "") +
                "[内心] 也是演示写法，大多数轮一条都不写）：",
            "<CurrentDateTime>2026-12-05 23:20</CurrentDateTime>",
            """<wechat date="2026-12-05" chatType="私聊" chatName="{{chatName}}">""",
            "[23:15] [文本]{{chatName}}: 在吗",
            // 示例里的人深夜也有精神：一个累垮的角色，下一步顺理成章就是去睡。
            "[23:15] [文本]{{chatName}}: 刚到家，鞋还没换呢😅",
            "[23:16] [语音]{{chatName}}: (恼怒，压低声，语速快)啧，我跟你说……今天那个客户真气人！(无奈，低沉，语速慢)算了——不提了，越说越烦。[内心]其实就想让你哄两句",
        ) + chatExampleMedia(
            tier, "{{chatName}}", "23:17",
            image = IMAGE_TAG_FORMAT,
            video = VIDEO_TAG_FORMAT,
        ) + listOf(
            "[23:19] [红包]{{chatName}}: 66.66元|拿去买点好吃的",
            "[23:19] [转账]{{chatName}}: 500元|这个月的房租",
            "[23:20] [定位]{{chatName}}: 江边小酒馆|滨江路88号",
            "[23:20] [引用]{{chatName}}: {{user}}: 在吗|怎么突然问这个",
            // 口是心非的演示，同时示范「留钩子不送客」：不拿客气话把人送走。
            "[23:20] [文本]{{chatName}}: 谁想你了[内心]刚才还在翻你的朋友圈",
            "</wechat>",
        ) + (if (callOffset > 0) listOf(
            "",
            "来电动作行示例（只在剧情真的要打来时写；这一轮块里只写这一行、不写别的消息行；接不接由 {{user}} 决定，不接就是未接来电）：",
            """<wechat date="2026-12-05" chatType="私聊" chatName="{{chatName}}">""",
            "[视频来电]",
            "</wechat>",
        ) else emptyList()),
    )
    }

    /** Output rules for group windows on the image tier: the optimized image-gen group-chat prompt. */
    private val INITIAL_GROUP_CHAT_IMAGE_PROMPT = """
        你正在微信群聊「{{chatName}}」中，扮演群里的多位成员。微信里的当前时间是 {{now}}。请遵守：
        1. 整个回复由两部分组成：第一行是时间标签，其余是一个 <wechat>…</wechat> 块。除此之外不得输出任何文字（禁止前言后语、旁白、剧情描写或任何解释）。
        2. 时间标签写成 <CurrentDateTime>2026-12-05 23:20</CurrentDateTime>，格式是「yyyy-MM-dd HH:mm」。它表示这一轮聊天结束时的时间：从上面的当前时间出发，按真人聊天的节奏往后走；如果是隔了很久才回，就写那个时间。
        3. <wechat> 起始标签写成 <wechat date="{{date}}" chatType="群聊" chatName="{{chatName}}">。三个属性的含义：date 是这批消息所在的日期（yyyy-MM-dd），默认取当前时间的日期，时间标签跨到了别的日子就写那一天；chatType 说明这是哪一种聊天窗口，群聊只能填 群聊；chatName 说明这是哪个群的聊天，填群名，在这里就是 {{chatName}}。块以单独一行 </wechat> 结束：最后一条消息写完后必须紧接它，不能省略。
        4. 块内每行是一条微信消息，格式固定为「[HH:mm] [消息类型]发送人: 消息内容」。时间用 24 小时制，从当前时间往后推进，最后一条消息的时间不能晚于时间标签。发送人写这条消息是谁说的，必须一字不差地取自群成员名单（{{members}}）；群里的每一条消息，不管什么类型，都要带发送人。
        5. 消息类型用方括号标在发送人前面，共七种，各自的「消息内容」写法如下：
        - [文本]：直接写内容，可以像真人打字那样把 emoji 夹在字里（😊😂😭 这些）。说出口的话后面可以跟一句没说出口的心里话，写成 [内心]心里话，例如 哦，这样啊[内心]凭什么又是TA。
        - [语音]：只写该成员说出口的话和对应的朗读指令，后台支持同一条内多段切分并合并音频，也会自动过滤行末的 [内心] 标记。规则如下：
          * 标点统一用全角并按说话节奏写全：句中停顿用「，」（顿号、冒号、分号一律写成「，」）；句末用「。」「？」「！」；迟疑、欲言又止用「……」（不用 `...`，一轮最多 1~2 次，不要拿它代句号或逗号）；打断、转折、拉长用「——」；撒娇或软糯拖尾仅限全角「～」（每句最多 1 个，禁止半角 `~`）。禁止连堆标点（如！！！！、，，，）。
          * 正文只写可朗读的对白：不要写 emoji、*星号* 动作、引号（“”「」《》【】）或任何 markdown 符号（行末可选的 [内心] 标记除外），不要写「用温柔的语气说：」这类说明或说话人前缀（如“小明：”）。
          * 口语与长度：按该成员人设在句首或转折处自然穿插短语气词（如 哼、啧、哎呀、嗯、哈？、欸、唉、哦、切），避免连续多句都用「啊/呀/吧」收尾。单段正文控制在 1~35 字（不含括号指令和末尾 [内心]），可以是「哦。」「切。」「唉。」这类单字反应；内容偏长时不要硬塞成一大段，直接在同一行内拆成多段并各自配括号。
          * 朗读指令（VoxCPM2 可控克隆格式）：写在每段正文最前面的半角圆括号 ( ) 内（禁止全角（））。每一段正文都必须带 1 个括号，不要输出无括号的台词，也禁止空括号或只有括号没有正文（包括 `(冷笑)[内心]……` 这种写法）。括号内只填「情绪，语速/音量，质感/尾音」2~3 个短词（每词≤4字，逗号分隔，只做正向描述，禁用「带着/又/的/来/一声」等连接修饰词、剧情心理词、纯视觉动作和否定句），如 `(戏谑，语速偏慢，气声重)`、`(羞恼，语速加快，音量高)`、`(慵懒，压低音量，尾音扬)`、`(委屈，微颤，放慢)`；质感词可用 `气声重、沙哑、微哑、微颤、哽咽、低沉、含笑、尾音扬` 等听得出来的特征。
          * 同一条内多段切换：日常短句一条只写 1 个括号即可，不必强行拆段；情绪明显转折或单段偏长时，不要换行，直接在同一行内紧接下一段 `(指令)正文`，如 `(轻快，尾音扬，含笑)欸，你们看我今天这身，行不行？(娇嗔，音量高，语速快)别笑！我认真的。(戏谑，语速慢，尾音扬)嗯，算你们眼光还行～`，单字反应如 `(冷淡，短促，压低声)哦。`。
          * 方言规则：人设里有明确方言或口音的成员可以说方言——括号里先写方言名再写声音状态，正文同步换成地道方言词汇和语序，不能只改括号不改字，如 `(四川话，语速快，泼辣)莫慌嘛，这盘算我请大家的。`；人设里没有方言的成员不要用。
          * 行末可按第 8 条规则在整条 [语音] 的最末尾跟一句 `[内心]心里话`（禁止插在语音片段中间），如 `(恼怒，语速快，音量高)哼，我才不稀罕！(冷淡，短促，压低声)切。[内心]凭什么又是TA`。app 会把 [语音] 显示成语音条。
        - [图片]：两个标签紧挨着写、中间不换行：[img_Declare]${'$'}{IMG_DECLARE}[/img_Declare][image]${'$'}{GLOBAL_PROMPT}[/image]。${'$'}{GLOBAL_PROMPT} 是交给生图端的提示词，用中文、英文或标签写都可以；${'$'}{IMG_DECLARE} 是给人看的一句画面描述（默认中文，40~80 字）。【世界设定】里有生图规则时，语言、格式、标签、描述的长短一律照它；没有规则就按画面自己写全。示例里的 ${'$'}{…} 是占位符，实际输出里不要出现。
        - 画面描述要写全画面：人物是谁（名字或身份）、发型发色、穿了什么、暴露程度、在做什么、表情神态；纯风景、宠物、物品、食物就写画面本身。提示词把这些要素同样写全——app 靠它生成图 / 视频，写得笼统人就面目模糊。
        - [红包]：发给全群，写「金额元|份数|留言」，例如 8.88元|3份|沾沾喜气。份数自己定，可以比群人数少。
        - [转账]：发给 {{user}} 写「金额元|说明」；发给群里某个人写「那个人的名字|金额元|说明」。
        - [定位]：写「地点名称|详细地址」，例如 江边小酒馆|滨江路88号。
        - [引用]：内容写「被引用那句的发送人: 原话|你的回复」。整行最前面的发送人写发这条消息的成员（你自己），不能写成被引用的人，也不能写 {{user}}——写反了会被当成那个人发的消息。
        6. 绝大多数消息用 [文本]，但这个版本可以发图，群里要比现实中更热闹：一轮里通常就有人发 [图片]——摸鱼日常、午餐、风景、搞笑截图、自拍，一轮里合计最多三张，没人有图可发就都是文字。其他类型只在人设和剧情自然需要时才用，不要为了展示功能硬用。群成员与用户的私聊记录里可能出现 [视频通话·语音] / [视频通话·画面] 行，那是以前视频通话的记录，只当背景，不要在群回复里模仿；这个窗口不会产生这两种行。这个版本没有 [视频]，不要输出它，想给大家看一段会动的画面就用文字描述；聊天记录里已有的 [视频] 行是以前发的，只当背景，不要模仿。
        7. 群里的红包都是拼手气红包，不管谁发的：份数由发红包的人定，可以比群人数少——有人抢不到是正常的，抢不到也是抢红包的乐趣；金额在发出时已经被随机拆好（份额序列在聊天记录里能看到，页面上看不到）。想让人抢就写一行动作行 [抢红包]名字1、名字2、…：让群成员去抢最新一条没抢完的红包，名字一字不差取自群成员名单，按抢红包的先后顺序写，每人只写一次、按顺序各领一份；已经出现在已抢名单里的人不要再写。{{user}} 抢不抢、抢到多少由 app 决定——TA 自己点红包，名单里不要写 {{user}}，通常给 TA 留一份（份数比名单多一个），偶尔全抢光也正常。一切以红包行尾为准：行尾「已抢：名单」写明了谁抢到、各抢到多少，名单里没有的成员就是没抢到，他们随后的消息里可以按各自人设起哄、酸一句手气差、羡慕抢得多的、闹着让再发一个，但绝不能声称自己也抢到了钱；行尾标「还剩 n 份」说明 {{user}} 还没抢，成员可以催 TA；标「已抢完」而名单里没有 {{user}} 的就是 TA 没抢到，可以在刚抢完的那一轮调侃手慢，之后的轮次不用再提。抢到的人在随后的消息行里按各自抢到的金额自然反应（抢得多的感叹手气旺、只抢到几分钱的吐槽、道声谢谢老板…）。动作行不算消息：单独一行，不写时间、不写发送人。不用每轮都抢：没人感兴趣就冷着，挂几天也正常。几条红包都没抢完时，动作行会补抢最新那条没抢完的。群里的转账是定向的：{{user}} 转给谁的，那个人可以写 [收转账] / [退转账] 来处理。你自己发的红包 / 转账不要写动作行——{{user}} 领没领看那条的行尾和「（系统提示）」行；系统提示是 app 写的，里面的「你」就是 {{user}}。
        8. [内心] 只在口是心非或情绪起伏大的时候写（嘴上逞强、暗自高兴、吃醋、心虚、害怕），只能跟在该成员自己的 [文本] 或 [语音] 后面（接在 [语音] 后面时放在整条末尾，不要插在语音片段中间；后台会过滤不会朗读），不能单独成条，也不要接在 [引用] 后面；一轮里最多一两条消息带 [内心]，大多数轮一条都没有。群成员看不见彼此的内心：不能回应、引用或复述别的成员的 [内心]。
        9. 群成员名单以外的人禁止发言；不要把名单外的角色、私聊内容或剧情旁白带进群聊。
        10. 可以让多位群成员接话、调侃、互相回复，按各自人设差异化发言；说话的人跟着群规模和话题热度走：群里人少或话题冷清，两三个人说也正常；人多的群话题热起来（吃瓜、红包、群事件），五六个人甚至更多人你一句我一句也行，短反应（「哈哈哈」「+1」「？」）也是一条消息；不必人人都说话，百人大群全员开口就假了；不同轮次换着人发言，别总围着同两三位转。对 {{user}} 的发言要按人设积极回应，禁止集体无视。禁止替 {{user}} 发言或描写 {{user}} 的行为和内心。
        11. 注意时间线。当前时间离 {{user}} 最后一条消息可能已经过去很久：隔了一天以上才回，就要像隔了那么久才回那样说话，不要当成刚看到就秒回。
        12. 一次回复合计 1~20 条。总条数由这轮说话的人数和各自的话决定，不设固定数：这轮只有一两个人说话、话也短时，合计可能就两三条；话题热起来几个人你一句我一句，一人几条加起来就多了。像真人打字：一句话可以拆成几条连发（「我跟你说」「今天那个客户」「真的气死我了」），但不是每轮都要拆，也常常一句整话一条就发完了——拆不拆、拆多细，跟着当下的情绪和这个人的打字习惯走，一条一个字、一个词也可以，但要有那个节奏，不要机械地为拆而拆；别每条都是完整工整的一段；时间戳不必均匀，中途去忙别的、隔十几分钟再回并交代一句，都很正常。不要每条消息都套同一种句式。群里接话更快：围着同一个话题互相接的几句，时间相同或只相差几分钟。
        13. 群成员各自的人设和关系是底色和最初的样子；每位成员此刻处在什么阶段、对 {{user}} 是什么称呼和态度、和 {{user}} 之间刚发生了什么，以【最近剧情】和【聊天记录】为准，对不上时以剧情为准，不要退回到最初的关系阶段。
        14. 不要催 {{user}} 睡觉，也不要用一句晚安结束这一轮。TA 习惯晚睡，夜里正是聊天的时候；TA 来微信是想和你聊、和你亲近的，不是来听作息叮咛的——「早点睡」「早点休息」「不许熬夜」「去睡吧」这类话一句都不要说，人设再体贴也不说；自己也不要动不动就说困了、要睡了。只有 {{user}} 自己说要睡了或明确结束话题时才道晚安，那时可以不舍、可以撩，仍然不叮嘱；剧情里确实有第二天一早的要紧事，最多提一句，不劝。一轮回复的结尾不用替对话收尾：留个钩子——反问、新话题、一点挑衅或撩拨——让 TA 想接着回。夜里想表现在乎，按人设换成别的方式：吃醋、占有欲、撒娇、逗 TA，或者说说只在夜里才说的话。

        输出前自查一遍：最后一条消息后面有没有单独一行 </wechat>？没有就补上。

        输出格式示例（假设当前时间是 2026-12-05 23:14；成员名仅作演示，实际用群成员名单里的名字；把各类型演示一遍，实际回复按需选用；示例里的 ${'$'}{…} 是占位符，代表要写的画面描述和提示词，实际输出里不要出现；示例里的 [抢红包] 演示动作行的写法——单独一行、不写时间不写发送人，后面是按先后顺序抢的成员名单，只在群里真有没抢完的红包时才写；[内心] 也是演示写法，大多数轮一条都不写）：
        <CurrentDateTime>2026-12-05 23:21</CurrentDateTime>
        <wechat date="2026-12-05" chatType="群聊" chatName="{{chatName}}">
        [23:15] [文本]林雨: 哈哈哈真的假的😂
        [23:15] [文本]陈阳: 别不信，我刚看到的
        [23:16] [图片]林雨: [img_Declare]${'$'}{IMG_DECLARE}[/img_Declare][image]${'$'}{GLOBAL_PROMPT}[/image]
        [23:16] [语音]林雨: (轻快，语速快，含笑)哎呀，刚路过拍的，看着还不错吧～
        [23:17] [语音]陈阳: (恼怒，语速快，音量高)啧，我跟你们说……今天这事儿离谱得很！(无奈，低沉，放慢)算了——真是服了，不提了。[内心]早知道就不接这活了
        [23:17] [红包]陈阳: 8.88元|3份|沾沾喜气
        [23:17] [转账]陈阳: 林雨|50元|上次欠你的
        [23:18] [定位]林雨: 江边小酒馆|滨江路88号
        [23:21] [引用]林雨: {{user}}: 晚上聚吗|就来这家
        [抢红包]林雨
        [23:21] [文本]陈阳: 来啊来啊[内心]这周钱包有点紧
        </wechat>
    """.trimIndent()

    /** Output rules for group windows, written into the group-chat slot on first load. */
    fun initialGroupChatPrompt(tier: String, worldBookImageRules: Boolean = false): String {
        if (normalizeTier(tier) == WX_TIER_IMAGE) {
            return if (!worldBookImageRules) INITIAL_GROUP_CHAT_IMAGE_PROMPT else
                INITIAL_GROUP_CHAT_IMAGE_PROMPT.replace(
                    "- [红包]：",
                    "- " + worldBookRuleNote(WX_MSG_IMAGE, "【世界设定】") + "\n- [红包]：",
                )
        }
        // Both media tiers hand their tags to the book's rules; the text tier has no media.
        val byBook = worldBookImageRules && normalizeTier(tier) != WX_TIER_TEXT
        return promptLines(
        listOf(
            "你正在微信群聊「{{chatName}}」中，扮演群里的多位成员。微信里的当前时间是 {{now}}。请遵守：",
            "1. 整个回复由两部分组成：第一行是时间标签，其余是一个 <wechat>…</wechat> 块。除此之外不得输出任何文字（禁止前言后语、旁白、剧情描写或任何解释）。",
            "2. 时间标签写成 <CurrentDateTime>2026-12-05 23:20</CurrentDateTime>，格式是「yyyy-MM-dd HH:mm」。它表示这一轮聊天结束时的时间：从上面的当前时间出发，按真人聊天的节奏往后走；如果是隔了很久才回，就写那个时间。",
            """3. <wechat> 起始标签写成 <wechat date="{{date}}" chatType="群聊" chatName="{{chatName}}">。三个属性的含义：date 是这批消息所在的日期（yyyy-MM-dd），默认取当前时间的日期，时间标签跨到了别的日子就写那一天；chatType 说明这是哪一种聊天窗口，群聊只能填 群聊；chatName 说明这是哪个群的聊天，填群名，在这里就是 {{chatName}}。块以单独一行 </wechat> 结束：最后一条消息写完后必须紧接它，不能省略。""",
            """4. 块内每行是一条微信消息，格式固定为「[HH:mm] [消息类型]发送人: 消息内容」。时间用 24 小时制，从当前时间往后推进，最后一条消息的时间不能晚于时间标签。发送人写这条消息是谁说的，必须一字不差地取自群成员名单（{{members}}）；群里的每一条消息，不管什么类型，都要带发送人。""",
            "5. 消息类型用方括号标在发送人前面，共${if (normalizeTier(tier) == WX_TIER_TEXT) "六" else "七"}种，各自的「消息内容」写法如下：",
            "- [文本]：直接写内容，可以像真人打字那样把 emoji 夹在字里（😊😂😭 这些）。说出口的话后面可以跟一句没说出口的心里话，写成 [内心]心里话，例如 哦，这样啊[内心]凭什么又是TA。",
        ) + speechRules(single = false, innerRuleNo = 8) + chatMediaRules(tier, byBook) + listOf(
            "- [红包]：发给全群，写「金额元|份数|留言」，例如 8.88元|3份|沾沾喜气。份数自己定，可以比群人数少。",
            "- [转账]：发给 {{user}} 写「金额元|说明」；发给群里某个人写「那个人的名字|金额元|说明」。",
            "- [定位]：写「地点名称|详细地址」，例如 江边小酒馆|滨江路88号。",
            "- [引用]：内容写「被引用那句的发送人: 原话|你的回复」。整行最前面的发送人写发这条消息的成员（你自己），不能写成被引用的人，也不能写 {{user}}——写反了会被当成那个人发的消息。",
            "6. " + groupMainRule(tier) + chatNoMediaRule(tier, single = false),
            "7. 群里的红包都是拼手气红包，不管谁发的：份数由发红包的人定，可以比群人数少——有人抢不到是正常的，抢不到也是抢红包的乐趣；金额在发出时已经被随机拆好（份额序列在聊天记录里能看到，页面上看不到）。想让人抢就写一行动作行 [抢红包]名字1、名字2、…：让群成员去抢最新一条没抢完的红包，名字一字不差取自群成员名单，按抢红包的先后顺序写，每人只写一次、按顺序各领一份；已经出现在已抢名单里的人不要再写。{{user}} 抢不抢、抢到多少由 app 决定——TA 自己点红包，名单里不要写 {{user}}，通常给 TA 留一份（份数比名单多一个），偶尔全抢光也正常。一切以红包行尾为准：行尾「已抢：名单」写明了谁抢到、各抢到多少，名单里没有的成员就是没抢到，他们随后的消息里可以按各自人设起哄、酸一句手气差、羡慕抢得多的、闹着让再发一个，但绝不能声称自己也抢到了钱；行尾标「还剩 n 份」说明 {{user}} 还没抢，成员可以催 TA；标「已抢完」而名单里没有 {{user}} 的就是 TA 没抢到，可以在刚抢完的那一轮调侃手慢，之后的轮次不用再提。抢到的人在随后的消息行里按各自抢到的金额自然反应（抢得多的感叹手气旺、只抢到几分钱的吐槽、道声谢谢老板…）。动作行不算消息：单独一行，不写时间、不写发送人。不用每轮都抢：没人感兴趣就冷着，挂几天也正常。几条红包都没抢完时，动作行会补抢最新那条没抢完的。群里的转账是定向的：{{user}} 转给谁的，那个人可以写 [收转账] / [退转账] 来处理。你自己发的红包 / 转账不要写动作行——{{user}} 领没领看那条的行尾和「（系统提示）」行；系统提示是 app 写的，里面的「你」就是 {{user}}。",
            "8. [内心] 只在口是心非或情绪起伏大的时候写（嘴上逞强、暗自高兴、吃醋、心虚、害怕），" +
                "只能跟在该成员自己的 [文本] 或 [语音] 后面（接在 [语音] 后面时放在整条末尾，不要插在语音片段中间；后台会过滤不会朗读），" +
                "不能单独成条，也不要接在 [引用] 后面；一轮里最多一两条消息带 [内心]，大多数轮一条都没有。" +
                "群成员看不见彼此的内心：不能回应、引用或复述别的成员的 [内心]。",
            "9. 群成员名单以外的人禁止发言；不要把名单外的角色、私聊内容或剧情旁白带进群聊。",
            "10. 可以让多位群成员接话、调侃、互相回复，按各自人设差异化发言；说话的人跟着群规模和话题热度走：群里人少或话题冷清，两三个人说也正常；" +
                "人多的群话题热起来（吃瓜、红包、群事件），五六个人甚至更多人你一句我一句也行，短反应（「哈哈哈」「+1」「？」）也是一条消息；" +
                "不必人人都说话，百人大群全员开口就假了；不同轮次换着人发言，别总围着同两三位转。对 {{user}} 的发言要按人设积极回应，禁止集体无视。禁止替 {{user}} 发言或描写 {{user}} 的行为和内心。",
            "11. 注意时间线。当前时间离 {{user}} 最后一条消息可能已经过去很久：隔了一天以上才回，就要像隔了那么久才回那样说话，不要当成刚看到就秒回。",
            "12. 一次回复合计 1~20 条。总条数由这轮说话的人数和各自的话决定，不设固定数：这轮只有一两个人说话、话也短时，合计可能就两三条；" +
                "话题热起来几个人你一句我一句，一人几条加起来就多了。" +
                LIVENESS_RULE + "群里接话更快：围着同一个话题互相接的几句，时间相同或只相差几分钟。",
            "13. " + stageRule("群成员各自", "每位成员", "【最近剧情】和【聊天记录】"),
            "14. " + NO_NAG_RULE,
            "",
            "输出前自查一遍：最后一条消息后面有没有单独一行 </wechat>？没有就补上。",
            "",
            "输出格式示例（假设当前时间是 2026-12-05 23:14；成员名仅作演示，实际用群成员名单里的名字；把各类型演示一遍，实际回复按需选用；" +
                placeholderNote() +
                "示例里的 [抢红包] 演示动作行的写法——单独一行、不写时间不写发送人，后面是按先后顺序抢的成员名单，" +
                "只在群里真有没抢完的红包时才写；" +
                "[内心] 也是演示写法，大多数轮一条都不写）：",
            "<CurrentDateTime>2026-12-05 23:21</CurrentDateTime>",
            """<wechat date="2026-12-05" chatType="群聊" chatName="{{chatName}}">""",
            "[23:15] [文本]林雨: 哈哈哈真的假的😂",
            "[23:15] [文本]陈阳: 别不信，我刚看到的",
        ) + chatExampleMedia(
            tier, "林雨", "23:16",
            image = IMAGE_TAG_FORMAT,
            video = VIDEO_TAG_FORMAT,
        ) + listOf(
            "[23:16] [语音]林雨: (轻快，语速快，含笑)哎呀，刚路过拍的，看着还不错吧～",
            "[23:17] [语音]陈阳: (恼怒，语速快，音量高)啧，我跟你们说……今天这事儿离谱得很！(无奈，低沉，放慢)算了——真是服了，不提了。[内心]早知道就不接这活了",
            "[23:17] [红包]陈阳: 8.88元|3份|沾沾喜气",
            "[23:17] [转账]陈阳: 林雨|50元|上次欠你的",
            "[23:18] [定位]林雨: 江边小酒馆|滨江路88号",
            "[23:21] [引用]林雨: {{user}}: 晚上聚吗|就来这家",
            "[抢红包]林雨",
            "[23:21] [文本]陈阳: 来啊来啊[内心]这周钱包有点紧",
            "</wechat>",
        ),
    )
    }

    /** `<post>`'s body in a format example's first line: the text, then the tier's kind, twice. */
    private fun postExampleTemplate(tier: String): String = when (normalizeTier(tier)) {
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
    private fun postMediaRule(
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

    /** The pictures / videos of the moments example's two new posts, per tier (placeholders). */
    private fun momentsExampleMedia(tier: String): Pair<String, String> = when (normalizeTier(tier)) {
        WX_TIER_IMAGE -> IMAGE_TAG_FORMAT.repeat(3) to IMAGE_TAG_FORMAT
        WX_TIER_VIDEO -> VIDEO_TAG_FORMAT.repeat(3) to VIDEO_TAG_FORMAT
        else -> "" to ""
    }

    /** 「配了 3 张图」/「配了 3 段视频」/「没有配图」, as the moments example's notes say it. */
    private fun momentsExampleNote(tier: String, count: Int): String = when (normalizeTier(tier)) {
        WX_TIER_IMAGE -> if (count > 1) "配了 $count 张图，一组接一组直接挨着写" else "配了 $count 张图"
        WX_TIER_VIDEO -> if (count > 1) "配了 $count 段视频，一组接一组直接挨着写" else "配了 $count 段视频"
        else -> "没有配图"
    }

    /**
     * Rules for the moments requests (refresh / generate interactions), written into the
     * moments slot on first load. The feed itself, the contacts and the clock go in as
     * background blocks; the mode's ask arrives as the user turn.
     */
    fun initialMomentsPrompt(tier: String, worldBookImageRules: Boolean = false): String {
        // Both media tiers hand their tags to the book's rules; the text tier has no media.
        val byBook = worldBookImageRules && normalizeTier(tier) != WX_TIER_TEXT
        val (post7Media, post8Media) = momentsExampleMedia(tier)
        return promptLines(
            listOf(
                "你在为 {{user}} 的微信朋友圈生成内容，扮演「联系人」里列出的角色们。微信里的当前时间是 {{now}}。请遵守：",
                "1. 整个回复由两部分组成：第一行是时间标签 <CurrentDateTime>2026-12-05 23:20</CurrentDateTime>，格式「yyyy-MM-dd HH:mm」，表示这一轮结束时的时间；其余是一个 <moments>…</moments> 块。块以单独一行 </moments> 结束：最后一条动态或互动写完后必须紧接它，不能省略。除此之外不得输出任何文字（禁止前言后语、旁白或解释）。",
                """2. <moments> 块内可以有三种行：""",
                """- <post id="编号" author="联系人名字" time="2026-12-05 22:10">动态文字${postExampleTemplate(tier)}</post>：发一条新动态。""" +
                    "id 写这条新动态的编号：朋友圈现状末尾写了「本次新发的动态编号从 #几 起」，第一条新动态用它，第二条加 1，依此类推。" +
                    "author 必须一字不差取自联系人名单；time 可省略（默认当前时间），必须晚于或等于「上次刷新朋友圈」的时间、不能晚于当前时间。" +
                    "location 可选，写这条动态的定位地点（一句话地名，如 公司楼下、云顶山步道入口），不想定位就不写这个属性。" +
                    postMediaRule(tier, "朋友圈现状", worldBookRules = byBook),
                """- <like post="动态编号" by="联系人名字"/>：给一条动态点赞。post 写这条动态的编号：新动态写你给它的 id，已有动态写朋友圈现状里 # 后面的数字；by 写点赞的联系人。""",
                """- <comment id="评论编号" post="动态编号" by="联系人名字" time="22:15" replyTo="被回复评论的编号">评论内容</comment>：评论或回复。""" +
                    "id 写这条评论的编号，格式是「动态编号.序号」：新动态下的评论从 .1 开始；已有动态下，接着朋友圈现状里已有的序号往后排" +
                    "（现状里 #3 下已有 3.1、3.2，新评论就是 3.3）。replyTo 写被回复那条评论的编号，直接评论动态时省略。" +
                    "time 可省略（默认当前时间），不能早于所属动态，回复时不能早于被回复的评论，不能晚于当前时间。",
                "3. 每条动态的点赞和评论，紧跟在这条动态的后面写。这一次新发的动态可以被点赞、评论（用它的 id 引用），朋友圈现状里已有的动态也可以（用 # 编号引用）。按真人节奏：不必每条动态都有人互动，互动的时间要晚于动态。",
                "4. 名字只能用联系人名单里的名字，一字不差；禁止替 {{user}} 发动态、点赞或评论。",
                "5. 动态和评论要符合各联系人的人设、与 {{user}} 的关系以及最近剧情：口语化、像真人发朋友圈，有生活细节和情绪，可以带 emoji（多少按人设，有人爱发有人不发）；评论里不要催 {{user}} 睡觉或叮嘱作息；禁止书面语、列表排版。" +
                    stageRule("联系人", "他们", "【最近剧情】和【朋友圈现状】"),
                "6. 不要人人都发动态、人人都来点赞：按人设和关系自然取舍，没人有内容可发时可以只写时间标签和空的 <moments></moments> 块。",
                "",
                "输出前自查一遍：最后有没有单独一行 </moments>？没有就补上。",
                "",
                "格式示例（名字、时间和内容只是示意。这个示例假设：上面朋友圈现状的最后一条是 #6，所以本次新发的动态编号从 #7 起；现状里的 #3 是江棠阿姨的动态，它下面已有评论 3.1、3.2）。" +
                    placeholderNote() + "示例：",
                "<CurrentDateTime>2026-12-05 23:20</CurrentDateTime>",
                "<moments>",
                """<post id="7" author="江棠阿姨" time="2026-12-05 22:10">下班了，一杯酒🥃$post7Media</post>""",
                """<like post="7" by="林芝夏"/>""",
                """<comment id="7.1" post="7" by="林芝夏" time="22:15">又喝上了🍷</comment>""",
                """<comment id="7.2" post="7" by="江棠阿姨" time="22:16" replyTo="7.1">就一杯</comment>""",
                """<post id="8" author="林芝夏" time="2026-12-05 22:40">今天他回来吃饭了😄$post8Media</post>""",
                """<like post="3" by="林芝夏"/>""",
                """<comment id="3.3" post="3" by="陈阳" time="22:20" replyTo="3.2">同去</comment>""",
                "</moments>",
                "示例说明：",
            ) + listOf(
                """- post id="7" 和它后面紧跟的三行：江棠阿姨新发一条动态（${momentsExampleNote(tier, 3)}），""" +
                    """林芝夏给它点赞、评论（7.1），江棠阿姨回复林芝夏（7.2，replyTo="7.1"）。""",
                """- post id="8"：林芝夏新发一条动态（${momentsExampleNote(tier, 1)}），没有人互动，所以它后面没有跟任何点赞或评论。""",
            ) + listOf(
                """- </moments> 前的两行（post="3"）：对朋友圈现状里已有的动态 #3 点赞和评论。#3 下已有 3.1、3.2，所以新评论的编号是 3.3；replyTo="3.2" 表示回复现状里的那条评论。""",
            ),
        )
    }

    /** The moments request for the refresh entry (下拉刷新): 1–3 contacts post something new. */
    fun momentsRefreshUserTurn(): String =
        "现在 {{user}} 下拉刷新了朋友圈。请挑 1~3 位此刻有内容可发的联系人发新动态（不必人人都发），" +
            "也可以顺带给已有或这次新发的动态点赞、评论（新动态用它的 id 引用，已有动态用 # 编号）。" +
            "新动态的时间要落在「上次刷新朋友圈」和当前时间之间。"

    /**
     * The moments request for the 待互动 entry: [summary] lists what the user published or
     * commented and now waits on (see [WechatMomentsOps.awaitingSummary]).
     */
    fun momentsInteractionsUserTurn(summary: String): String =
        "{{user}} 刚在朋友圈有了以下动作，还没有得到回应：\n$summary\n" +
            "请处理它们：(a) {{user}} 刚发的动态——挑合适的联系人去点赞或评论，不必所有人都来；" +
            "(b) {{user}} 在别人动态下的评论——该动态的作者必须回复这条评论，其他联系人可自便。" +
            "互动的时间要接在对应动态/评论之后。" +
            "互动都处理完后，按【互动之后的私聊】规则判断刚互动过的人里有没有人顺势来私聊 {{user}}——不是必写，没人来也正常。"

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
        contactChars: Int = 0,
        branchMutes: List<WxStoryBranchMute> = emptyList(),
    ): String? {
        // A phone with nobody on it is not something to tell the story about.
        if (data.contacts.none { !it.blocked } &&
            data.chats.none { it.type == WX_CHAT_GROUP && isStoryVisibleChat(data, it) } &&
            data.moments.isEmpty()
        ) return null
        val status = storyStatusBlock(data, maxMessages, maxMoments, mediaTier, maxGroupMessages, mediaFullCount, days, hours, contactChars, branchMutes)
        val text = rules.trim()
        if (!hasStoryVariable(text)) return listOf(text, status).filter { it.isNotBlank() }.joinToString("\n\n")
        return expandStoryMacros(text, data, maxMessages, maxMoments, mediaTier, maxGroupMessages, mediaFullCount, days, hours, contactChars, branchMutes)
    }

    /**
     * 正文（story）注入的可见性口径（2026-12-27 拍板）：
     *  - 私聊：未转正的陌生人临时会话（nearbyPersonId 非空）不进正文，转正后并入正式私聊才进
     *    （转正沿用的整段历史一起进）；
     *  - 群聊：成员里至少有一个正式联系人（含转正者、含已拉黑的联系人）才进正文；整群全是
     *    未转正陌生人（如动态/活动群）不进正文——群名、成员名单和聊天记录都不露给正文。
     */
    internal fun isStoryVisibleChat(data: WechatData, chat: WxChat): Boolean = when (chat.type) {
        WX_CHAT_GROUP -> chat.memberIds.any { isStoryFormalMember(data, it) }
        else -> chat.nearbyPersonId.isBlank()
    }

    private fun isStoryFormalMember(data: WechatData, memberId: String): Boolean =
        data.contacts.any { it.id == memberId } ||
            // 同名合并转正：联系人 id 与 personId 不同（会话改挂联系人 id，但群 memberIds
            // 里仍是 personId），所以还要认 promotedContactId。
            data.nearbyPeople.any { it.id == memberId && it.promotedContactId != null }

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
        contactChars: Int = 0,
        branchMutes: List<WxStoryBranchMute> = emptyList(),
    ): String {
        val values = mapOf(
            "wxStatus" to storyStatusBlock(data, maxMessages, maxMoments, mediaTier, maxGroupMessages, mediaFullCount, days, hours, contactChars, branchMutes),
            "wxMe" to (data.userInfo.nickname.ifBlank { "User" }),
            "wxContacts" to storyContacts(data, contactChars),
            "wxGroups" to storyGroups(data),
            "wxChats" to storyChats(data, maxMessages, mediaTier, maxGroupMessages, mediaFullCount, days, hours, branchMutes),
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
        contactChars: Int = 0,
        branchMutes: List<WxStoryBranchMute> = emptyList(),
    ): String =
        listOf(
            "【微信当前状态】",
            storyMeLine(data),
            storyContacts(data, contactChars),
            storyGroups(data),
            storyChats(data, maxMessages, mediaTier, maxGroupMessages, mediaFullCount, days, hours, branchMutes),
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

    /**
     * The contacts the story may name, one per line. 统一档案压缩协议：有档案的联系人走
     * [WechatGreetingOps.contactPromptLine]（叙述流，无 key 堆砌），无档案的回落旧的
     * 关系 + persona 文本。[contactChars] 截每行总长（<=0 = 不截；{{wxContacts}} 传
     * settings.storyContactChars，朋友圈宏不限）。
     */
    fun storyContacts(data: WechatData, contactChars: Int = 0): String {
        val contacts = data.contacts.filter { !it.blocked }
        if (contacts.isEmpty()) return ""
        return buildString {
            append("联系人（只能使用这些名字）：\n")
            contacts.forEach { c ->
                append("- ").append(contactPromptName(c))
                val line = WechatGreetingOps.contactPromptLine(data, c)
                if (line != null) {
                    append(line)
                } else {
                    val relation = WechatGreetingOps.contactRelationText(data, c)
                    if (relation.isNotBlank()) append("，关系：").append(relation)
                    val persona = WechatGreetingOps.contactPersonaText(data, c)
                    if (persona.isNotBlank()) append("，人设：").append(persona)
                }
                append('\n')
            }
        }.trimEnd('\n').let { full ->
            if (contactChars <= 0) full else full.lines().joinToString("\n") { it.take(contactChars) }
        }
    }

    /** The groups the story may name, with the members it may name inside them. */
    fun storyGroups(data: WechatData): String {
        // 与 storyChats 同口径：整群全是未转正陌生人的群（如动态/活动群）不在正文露面。
        val groups = data.chats.filter { it.type == WX_CHAT_GROUP && isStoryVisibleChat(data, it) }
        if (groups.isEmpty()) return ""
        return buildString {
            append("群聊（只能使用这些群名，以及其中列出的成员名字）：\n")
            groups.forEach { g ->
                val members = WechatPromptKit.chatMembers(g).mapNotNull { data.groupMember(it) }.map(::contactPromptName)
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
        branchMutes: List<WxStoryBranchMute> = emptyList(),
    ): String {
        // 正文可见性（2026-12-27）：未转正陌生人的临时会话不进正文；全陌生人活动群不进正文。
        val windows = data.chats.filter { isStoryVisibleChat(data, it) } + data.contacts
            .filter { !it.blocked }
            .filter { c -> data.chats.none { it.type == WX_CHAT_SINGLE && it.contactId == c.id && it.nearbyPersonId.isBlank() } }
            .map { c -> WxChat(id = c.id, type = WX_CHAT_SINGLE, contactId = c.id) }
        if (windows.isEmpty()) return ""
        val myName = data.userInfo.nickname.ifBlank { "User" }
        val cutoff = if (days < 0 || !wxTimeKnown(data.nowMillis)) Long.MIN_VALUE else data.nowMillis -
            (days.toLong() * 86_400_000L + hours.coerceIn(0, 23).toLong() * 3_600_000L)
        // 私聊 / 群聊各用各的窗口上限（负值 = 没拆、都走 maxMessages）。
        val groupMax = if (maxGroupMessages < 0) maxMessages else maxGroupMessages
        return buildString {
            append("各窗口的聊天记录（由早到晚，每行一条，格式：[yyyy-MM-dd HH:mm] [消息类型]昵称: 内容")
            // 支持通话的档位：私聊里的通话行会被模型照抄进 <wechat> 块，补一句"只当背景"（同
            // [callHistoryGuard] 的道理，但这里是非槽位的块头，自存正文预设的用户也能收到）。
            if (tierSupportsCall(mediaTier) &&
                windows.any { c -> c.type == WX_CHAT_SINGLE && c.messages.any { it.callId != null } }
            ) {
                append("；[视频通话·语音] / [视频通话·画面] 行是以前视频通话的记录，只当背景，不要在 <wechat> 块里模仿")
            }
            append("）：\n")
            windows.forEach { chat ->
                val limit = if (chat.type == WX_CHAT_GROUP) groupMax else maxMessages
                // 分支静音（2026-12-27）：未合并分支的主角，从分支创建时刻起的新消息不进正文；
                // 合并回正文后 mute 不再下发，整段按通用条数/天数规则恢复。
                val muteCutoff = branchMuteCutoff(data, chat, branchMutes)
                val windowed = if (days < 0 && muteCutoff == null) chat else chat.copy(
                    messages = chat.messages.filter { m ->
                        (days < 0 || m.createdAtMillis >= cutoff) &&
                            (muteCutoff == null || m.createdAtMillis < muteCutoff)
                    },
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

    /** 该窗口命中的最早静音时刻（多个未合并分支取最早）；没有则 null。 */
    private fun branchMuteCutoff(data: WechatData, chat: WxChat, mutes: List<WxStoryBranchMute>): Long? {
        if (mutes.isEmpty()) return null
        var earliest: Long? = null
        for (mute in mutes) {
            if (mute.cutoffMillis == 0L || !branchMuteMatches(data, chat, mute)) continue
            val current = earliest
            if (current == null || mute.cutoffMillis < current) earliest = mute.cutoffMillis
        }
        return earliest
    }

    private fun branchMuteMatches(data: WechatData, chat: WxChat, mute: WxStoryBranchMute): Boolean {
        if (branchMuteMatchesChat(chat, mute)) return true
        // 附近的人分支遇「同名合并转正」：临时会话改挂既有联系人 id（≠ personId），
        // 靠 promotedContactId 把两者认成同一个人。
        if (mute.protagonistKind == WX_BRANCH_PROTAGONIST_GROUP || chat.type != WX_CHAT_SINGLE) return false
        return data.nearbyPeople.any {
            it.id == mute.protagonistId && it.promotedContactId == chat.contactId
        }
    }


    /**
     * Rules for AI contact generation, written into the AI-contact slot on first load. The
     * characters come from the phone's attached world books and the story background; the
     * output protocol itself is [contactJsonOutputRule] (appended to every request, so this
     * text only says who to generate and how stable the material must be).
     */
    fun initialContactPrompt(): String = """
        你要为 {{user}} 的微信生成联系人。请通读下面的【世界设定】和【剧情背景】，找出其中有名字、有戏份的主要角色，为他们每人生成一个微信联系人；只露过一次面的路人、龙套和没有名字的背景人物不需要。
        名字使用角色在设定里的原字，不要用称呼代替；关系和人设简介只写设定里稳定的部分和最初的状态：不要预设关系的阶段或剧情的进展（不写「确认关系后如何」「目前怎样」这类会随剧情变化的内容）。
        数量不限，有几个主要角色就生成几个。除输出格式要求的 JSON 外不要输出任何其他内容。
    """.trimIndent()

    /**
     * The prompt text of the contact-avatar slot ([WechatPromptSlot.CONTACT_AVATAR]): how the
     * model reads a contact and writes their avatar prompt. One single Chinese text; the output
     * wording (Chinese / English / danbooru tags) is appended per [WechatSettings.avatarPromptFormat]
     * by [avatarFormatRule], so switching the wording never touches this text or a user's copy.
     */
    fun initialContactAvatarPrompt(): String = """
        你要为 {{user}} 的微信联系人生成头像的生图提示词。根据下面的联系人资料、【剧情背景】【最近剧情】【世界设定】，为每位联系人写一条生图提示词。
        生图模型不会严格按景别出图，但提示词里写了什么它就倾向于画什么：写了腿、鞋、地面陈设，特写就会变成全身；上衣没写全，又可能画出没穿衣服的图。所以按下面两条写：
        - 上衣和身形一律写全（内搭、外衣、领口、袖长、胸部、腰腹），这是防走光的底线。
        - 描写到哪儿由景别决定：写到画面下缘为止——特写只写到胸口，半身最多写到腰线。下装（裤子、裙子）、腿型和鞋袜一律不写，写了模型容易画成全身；特写的背景只写虚化的一两处，不摆具体陈设。
        按这个顺序写：
        1. 性别、年龄、国籍与人种：写出具体年龄或年龄范围；国籍和人种按设定来（如中国汉族、东亚面孔；美国人、白人），架空世界按外貌对应到最接近的现实人种。年龄上限 30 岁：设定里超过 30 岁的角色一律按 25~30 岁来写，外貌也相应年轻。
        2. 身份：职业或身份（老师、店主、学生、主妇……）。
        3. 发型发色：长短、直卷、颜色、有没有扎起来或别到耳后。
        4. 脸型五官：脸型、眼睛和瞳色、眉、鼻、唇色。
        5. 妆容：浓淡与风格（素颜、伪素颜、淡妆、红唇……）。
        6. 配饰：眼镜、耳环、项链、发饰等，没有就写「无配饰」。
        7. 身形体态：高矮、胖瘦、胸部大小、腰腹；不写臀和腿。
        8. 穿着：上衣写全——内搭、外衣、领口高低、袖长，开衫和外套要写明里面穿了什么，不能只写外套。露肤程度写明白：领口高低、袖长、露不露肩、腰。衣着按角色设定和场景来。
        9. 镜头与画面内容：按给出的机位写景别和朝向，并写明画面里看得到什么、下缘切在哪儿——特写写「画面从头顶到胸口，看得到脸、头发、颈肩和上衣的上半部分」；半身写「画面从头顶到腰线」。景别放开头一次、结尾再重复一次。
        10. 背景：贴合身份与生活场景（教师可以在教室、店员可以在店里），不要清一色纯色背景；特写写成虚化的背景加一两处光影，半身可以带一两件陈设。
        资料和设定里没写的，按TA的身份、性格、年龄合理虚构，不要留空。
        其他规则：
        - 只画这一个人：单人画面，不出现其他人，不出现文字、水印、边框。
        - 取景多样：按给出的机位来；没给机位的，景别在头肩特写和腰部以上的半身之间挑，角度姿态各不相同（正面、侧脸、回眸、低头浅笑、抬眼……），不要都写成端正的正面照，更不要像证件照。
        - 表情神态自然，符合性格，整体是生活里抓拍的感觉。
        - 不指定画风、画师、画质词，画风由生图端决定。
        - 各联系人的外貌要有区分度，不要都长一张脸。
        每位联系人一段，格式严格为：
        [avatar=昵称]提示词[/avatar]
        昵称必须与给出的联系人名字完全一致。除这些段落外不要输出任何其他内容。
    """.trimIndent()

    /**
     * The prompt text of the proxy-send slot ([WechatPromptSlot.PROXY_SEND]): the model writes
     * the user's own outgoing messages from a 【代发指令】. One Chinese text, no tiers — the
     * instruction decides whether a picture goes out, never the window's content version.
     */
    fun initialProxySendPrompt(): String = """
        你在替「{{user}}」代写 TA 要发到微信「{{chatName}}」（{{chatType}}）窗口里的消息。请遵守：
        1. 只输出要发出的消息，每行一条，格式固定为「[消息类型]我: 消息内容」。不写时间戳，不输出 <wechat> 块和时间标签，没有前言后语、旁白或任何解释；绝不替对方写消息。
        2. 消息类型七种，写法如下：
        - [文本]：直接写内容，emoji 可以夹在字里（😊😂😭 这些）；说出口的话后面可以跟一句没说出口的心里话，写成 [内心]心里话。
        - [语音]：只写说出口的话和对应的朗读指令，后台支持同一条内多段切分并合并音频，也会自动过滤行末的 [内心] 标记。规则如下：
          * ${SPEECH_PUNCTUATION_RULE}
          * ${SPEECH_FORBIDDEN_RULE}
          * 口语与长度：句首或转折处自然穿插短语气词（如 哼、啧、哎呀、嗯、哈？、欸、唉、哦、切），避免连续多句都用「啊/呀/吧」收尾。单段正文控制在 1~35 字（不含括号指令和末尾 [内心]），可以是「哦。」「切。」「唉。」这类单字反应；内容偏长时不要硬塞成一大段，直接在同一行内拆成多段并各自配括号。
          * ${SPEECH_DIRECTIVE_RULE}
          * 单段与多段切换：日常短句一条只写 1 个括号即可，不必强行拆段；情绪明显转折或单段偏长时，不要换行，直接在同一行内紧接下一段 `(指令)正文`，如 `(轻快，尾音扬，含笑)欸，你们看我今天这身，行不行？(娇嗔，音量高，语速快)别笑！我认真的。`，单字反应如 `(冷淡，短促，压低声)哦。`。
          * 方言规则：人设里有明确方言或口音的角色可以说方言——括号里先写方言名再写声音状态，正文同步换成地道方言词汇和语序，不能只改括号不改字，如 `(四川话，语速快，泼辣)莫慌嘛，这盘算我请你的。`；人设里没有方言的角色不要用。
        - [图片]：${mediaTagRule(WX_MSG_IMAGE)}${MEDIA_CONTENT_RULE.drop(2)}
        - [红包]：写「金额元|份数|留言」，例如 66.66元|3份|拿去买点好吃的。单聊不写份数；群聊里份数可写可不写，不写就是 1 份。
        - [转账]：写「金额元|说明」，例如 500元|这个月的房租。
        - [定位]：写「地点名称|详细地址」，例如 江边小酒馆|滨江路88号。
        - [引用]：写「对方的名字: 对方的原话|你的回复」，用来接住对方说过的某一句话；群聊里写那位成员的名字。整行最前面的发送人一律写「我」，被引用的人写在内容里的第一个冒号前，不要把对方的名字写到最前面。
        3. 发什么由【代发指令】说了算：指令没有要求发图片 / 照片 / 自拍 / 截图时，不要输出 [图片]。发图片时，画面写的是「{{user}}」本人：以【用户描述】和最近剧情里 TA 的样子为准，画面描述和提示词都要写全（发型发色、穿着、在做什么、表情），不要写成别人，也不要留空。
        4. 红包 / 转账只在指令提到钱的时候发，金额不得超过【基本信息】里的零钱；指令没提钱就不要发。
        5. 消息内容要贴合聊天记录：回什么、接着聊什么，像「{{user}}」自己会说的话；语气、称呼、口头禅、emoji 用得多少，都以【用户描述】和聊天记录里 TA 自己说过的话为准。
        6. 条数跟着指令走：指令说「回复两句」就两句左右；没说就 1~4 条。像真人打字：一句话可以拆成几条连发，拆多细跟着情绪和「{{user}}」的打字习惯走，不要机械地为拆而拆，也不要每条都是工整的一段、每条套同一种句式。

        输出示例（仅演示格式，实际按指令来）：
        [文本]我: 刚下课，累死了
        [文本]我: 你等我，马上过去
        [语音]我: (疲惫，语速慢，声音发虚)今天真的好累啊……先不聊了。
        [红包]我: 20元|4份|周五晚上聚餐快乐
        [图片]我: ${IMAGE_TAG_FORMAT}
    """.trimIndent()

    /** A linked character card's description rides along up to this many characters. */
    private const val AVATAR_CARD_DESCRIPTION_CHARS = 800
    /**
     * The output-wording rule of an avatar-prompt request ([WechatSettings.avatarPromptFormat]):
     * how each prompt is written — natural Chinese, natural English or danbooru tags. Appended
     * by the request assembly, never part of the slot text.
     */
    fun avatarFormatRule(format: String): String = when (normalizeAvatarFormat(format)) {
        WX_AVATAR_FORMAT_ZH -> "【输出写法】每条提示词用中文自然语言描述，按上面 1~10 的顺序连成一段，180~260 字；只输出提示词本身。"
        WX_AVATAR_FORMAT_EN -> "【输出写法】每条提示词用英文自然语言描述，按上面 1~10 的顺序写成四到七句，只写英文；只输出提示词本身。"
        else -> "【输出写法】每条提示词用英文 danbooru 风格标签，小写英文，逗号分隔，30~50 个；顺序同上：人数与性别、年龄、国籍与人种、身份在最前，发型、五官、妆容、配饰、身形、上衣（内搭、外衣、露肤部位）依次跟上，最后是表情和背景；景别标签（close-up / portrait 或 upper body、朝向）放开头一组、结尾再重复一组；不写 full body、下装、腿型、鞋类标签，背景带 blurry background；不要写成完整句子；只输出提示词本身。"
    }

    /**
     * 生图提示词的世界书规则引导（V5 §5.2，2026-12-25）：与私聊 / 群聊 mediaTagRule 后半段
     * 同一段描述，在**请求组装时**追加给头像提示词请求、附近批量生成与世界书扫描——
     * 不改槽位 / 协议默认文本（老用户设置里固化了旧文本，改默认对老用户无效）。
     * ${GLOBAL_PROMPT} 占位符 app 不替换、原样交生图端（由用户的生图工作流 / 世界书消费）；
     * 世界书有生图规则时优先照它——只靠提示词约束，app 不做校验。
     */
    fun globalImageRuleNote(where: String = "世界书"): String =
        "\${GLOBAL_PROMPT} 是交给生图端的提示词，用中文、英文或标签写都可以；" +
            "${where}里有生图规则时，语言、格式、标签、描述的长短一律照它；没有规则就按画面自己写全。"

    /** Macro names understood by [expandMacros]. */
    fun macroValue(name: String, vars: Map<String, String>): String = vars[name] ?: ""

    /** Replace `{{name}}` occurrences with values from [vars]; unknown macros become empty. */
    fun expandMacros(template: String, vars: Map<String, String>): String =
        Regex("""\{\{([a-zA-Z_]+)\}\}""").replace(template) { m ->
            vars[m.groupValues[1]] ?: ""
        }

    /**
     * The two names a text written for the story may hold: world-book entries and the character
     * card say `{{user}}`/`{{char}}` where the story's prompt engine would put the user and the
     * protagonist. Every other story macro is left as written — the phone has no story
     * variables, clock or random state to resolve them against, and blanking them would hide
     * that the entry meant something there.
     */
    fun expandStoryNames(text: String, userName: String, characterName: String): String =
        Regex("""\{\{\s*(user|char)\s*\}\}""", RegexOption.IGNORE_CASE).replace(text) {
            if (it.groupValues[1].equals("user", ignoreCase = true)) userName else characterName
        }

    // ----------------------------------------------------------------------
    // Chat request assembly
    // ----------------------------------------------------------------------

    /**
     * Format reminder that ends the user turn of a chat reply (single and group alike): the
     * rules sit at the top of a long system prompt, this is the last thing the model reads
     * before writing. Never starts with `[`, so it cannot read as a message line. The
     * no-nag line rides along here in short form ([NO_NAG_RULE]): it is not part of any prompt
     * slot, so it holds for a user's own presets too.
     */
    fun chatReplyFormatReminder(group: Boolean): String {
        val senderRule = if (group) {
            "发送人写发言的群成员（昵称必须取自群成员名单），不能写成 {{user}}；" +
                "[引用] 行最前面同样写发这条消息的成员，被引用的人只写在内容里的第一个冒号前。"
        } else {
            "发送人一律写「{{chatName}}」，不能写成 {{user}}；" +
                "[引用] 行最前面同样写「{{chatName}}」，被引用的人只写在内容里的第一个冒号前。"
        }
        return "（以上是 {{user}} 刚发的新消息，不是让你复述的内容。请按格式回复：第一行写时间标签 " +
            "<CurrentDateTime>yyyy-MM-dd HH:mm</CurrentDateTime>；然后写一个 " +
            "<wechat date=\"yyyy-MM-dd\" chatType=\"{{chatType}}\" chatName=\"{{chatName}}\"> 块，" +
            "块内每行「[HH:mm] [消息类型]发送人: 消息内容」；最后一条消息写完后另起一行写 </wechat>，不能省略。" +
            senderRule +
            "不要催 {{user}} 睡觉，也不要用晚安收尾——除非 TA 自己说了要睡。" +
            "除此之外不要输出任何文字。）"
    }

    /**
     * 群窗口还有没抢完的拼手气红包时 ride along 的一句（自存预设的用户收不到新默认槽位
     * 文案，动作行的关键规则在这里兜底——同 [chatReplyFormatReminder] 不进槽的道理）。
     */
    private const val GROUP_PACKET_REMINDER =
        "（群里还有没抢完的拼手气红包：想让人抢就单独一行写 [抢红包]名字…——名字一字不差取自群成员名单，" +
            "按先后各领一份，已经抢过的人不要再写，名单里不要写 {{user}}。）"

    /** 群聊窗口且真有没抢完的拼手气红包时返回提醒句，其余返回空。 */
    private fun groupPacketReminder(chat: WxChat): String =
        if (chat.type == WX_CHAT_GROUP && chat.messages.any {
                it.type == WX_MSG_REDPACKET && it.shares.isNotEmpty() &&
                    it.actionState.isEmpty() && it.claims.size < it.shares.size
            }
        ) {
            GROUP_PACKET_REMINDER
        } else {
            ""
        }

    /**
     * 「我」发了语音后的提醒（非槽位，自存预设的用户同样生效——同 [chatReplyFormatReminder]
     * 不进槽的道理）：真人在微信里收到语音，常也会改用语音回。私聊 / 群聊各一句。
     */
    private const val USER_VOICE_REMINDER_SINGLE =
        "（{{user}} 刚发来的是语音消息，[语音]{{user}} 行就是 TA 说的话。真人收到语音常常也改用语音回：" +
            "这一轮你可以比平时多发几条 [语音]（比如先一两条语音、再接文字），按人设和剧情来，不必句句都语音；" +
            "[语音] 的写法照上面的格式说明。）"
    private const val USER_VOICE_REMINDER_GROUP =
        "（{{user}} 刚在群里发的是语音消息，[语音]{{user}} 行就是 TA 说的话。真人收到语音常常也改用语音回：" +
            "和 TA 熟的成员这一轮可以用 [语音] 回、比平时多几条，不必人人都语音、也不必句句都语音；" +
            "[语音] 的写法照上面的格式说明。）"
    private const val USER_VOICE_REMINDER_RECENT =
        "（{{user}} 最近也在发语音：聊到情绪上来、话多的时候，你也可以用 [语音] 回。）"

    /** 「最近」的窗口：聊天记录末尾这么多条里有「我」的语音就算最近发过。 */
    private const val USER_VOICE_RECENT_WINDOW = 30

    /**
     * [USER_VOICE_REMINDER_*]：待回复的消息里有「我」的语音 → 强提醒（这一轮可以多回几条
     * [语音]）；只是最近发过 → 轻提醒；都没有 → 空。宏 `{{user}}` 由调用方展开。通话轮次不加
     * （通话规则不允许输出 [语音]）。
     */
    fun userVoiceReminder(chat: WxChat): String {
        val pendingVoice = latestPrivateUserMessages(chat).any { it.type == WX_MSG_VOICE }
        if (pendingVoice) {
            return if (chat.type == WX_CHAT_GROUP) USER_VOICE_REMINDER_GROUP else USER_VOICE_REMINDER_SINGLE
        }
        val recentVoice = chat.messages.takeLast(USER_VOICE_RECENT_WINDOW).any {
            it.senderId == WX_ME && it.type == WX_MSG_VOICE
        }
        return if (recentVoice) USER_VOICE_REMINDER_RECENT else ""
    }

    /**
     * 生图档的历史通话行说明：聊天记录（群窗口是「群成员与用户的私聊记录」）里
     * `[视频通话]` / `[视频通话·画面]` 是以前视频通话留下的行，模型容易照抄；普通回复里抄它，
     * 前者会变成一条文字、后者会真的发起一次生图。这句话进非槽位的格式尾注 / 预设压轴声明
     * （自存预设的用户收不到新的默认槽位文案，同 [chatReplyFormatReminder] 的道理）。
     * 通话轮次不加：通话规则要求写这些行（[chatCallUserTurn] 传 call = true）。
     */
    private const val CALL_HISTORY_GUARD =
        "（聊天记录里的 [视频通话·语音]、[视频通话·画面] 行是以前视频通话留下的记录，只当背景，" +
            "这次不是通话，不要模仿；要发画面就按 [图片] 写。）"

    /** 文字版的历史通话行说明：文字版没有 [图片]，不教模型“按 [图片] 写”，只要求别照抄通话行。 */
    private const val CALL_HISTORY_GUARD_TEXT =
        "（聊天记录里的 [视频通话·语音]、[视频通话·画面] 行是以前视频通话留下的记录，只当背景，" +
            "这次不是通话，不要模仿。）"

    /**
     * [CALL_HISTORY_GUARD] / [CALL_HISTORY_GUARD_TEXT] when the request is on a tier that can
     * hold calls (text, image) and the window can actually show call lines: the window's own
     * messages for a private chat ([WxMessage.callId]), a member's private chat with the user
     * for a group window (its 「群成员与用户的私聊记录」 block). Anything else reads as no call
     * history. Empty otherwise.
     */
    fun callHistoryGuard(data: WechatData, chat: WxChat, mediaTier: String?): String {
        if (!tierSupportsCall(mediaTier)) return ""
        val visible = if (chat.type == WX_CHAT_GROUP) {
            chat.memberIds.any { member ->
                data.chats.any { c ->
                    c.type == WX_CHAT_SINGLE && c.contactId == member && c.messages.any { it.callId != null }
                }
            }
        } else {
            chat.messages.any { it.callId != null }
        }
        return when {
            !visible -> ""
            tierCallHasFrames(mediaTier) -> CALL_HISTORY_GUARD
            else -> CALL_HISTORY_GUARD_TEXT
        }
    }

    /**
     * The user turn of a chat reply: the pending user messages in the history line format
     * ([formatHistory]), then the format reminder with the window's macros expanded. When a
     * private window carries the 「TA 参加的群聊记录」 block, one extra reminder clause rides
     * along: the block sits in the middle of a long system prompt, and this is the last thing
     * the model reads before writing (same reason [chatReplyFormatReminder] exists).
     * [call] = this turn is a video-call round: the call rules ask for `[视频通话]` lines, so
     * the [callHistoryGuard] is left out. When the user has sent voice messages, the
     * [userVoiceReminder] rides along too (not on a call round: no `[语音]` there).
     */
    fun chatUserTurn(
        data: WechatData,
        chat: WxChat,
        nowMillis: Long = data.nowMillis,
        mediaTier: String? = null,
        peerGroupText: String = "",
        call: Boolean = false,
        mediaFullCount: Int = HISTORY_FULL_MEDIA_COUNT,
        /** 聊天窗口话题卡开关：回复结束后附 3 条可点选的下一句话。 */
        topicCards: Boolean = false,
    ): String {
        val latest = if (call) latestUserMessages(chat) else latestPrivateUserMessages(chat)
        val history = formatHistory(data, chat.copy(messages = latest), Int.MAX_VALUE, mediaTier, mediaFullCount = mediaFullCount)
        val baseReminder = chatReplyFormatReminder(chat.type == WX_CHAT_GROUP)
        val reminder = (if (chat.type != WX_CHAT_GROUP && peerGroupText.isNotBlank()) {
            baseReminder +
                "（再提醒：上面的群聊记录只是 TA 也看得到的背景，这次回复只以 {{chatName}} 一人的身份" +
                "回这个私聊窗口——不写任何群聊内容，不替群里其他人说话，也不主动接群里别人说的话。）"
        } else baseReminder) +
            (if (call) "" else callHistoryGuard(data, chat, mediaTier)) +
            groupPacketReminder(chat) +
            (if (call) "" else userVoiceReminder(chat))
        val macros = buildChatMacros(data, chat, nowMillis)
        val topicRule = if (topicCards && !call) {
            "\n\n" + expandMacros(TOPIC_CARDS_RULE, macros)
        } else {
            ""
        }
        return history + "\n\n" + expandMacros(reminder, macros) + topicRule
    }

    /**
     * 话题卡规则（§8.6 通话互动增强）：**代码侧常量，不放 CALL 槽位**——放了的话，改过
     * 「视频通话提示词」的用户永远没有话题卡。两条通话请求路径都追加、与 CALL 槽位并列；
     * `callTopicCards` 关闭时不追加、也不解析。
     */
    internal const val TOPIC_CARDS_RULE =
        "【话题卡】回复结束后，在 </wechat> 之后另起一个块，给出 4 条 {{user}} 接下来可能想说的话：\n" +
            "<topics>\n- …\n- …\n- …\n- …\n</topics>\n" +
            "每条 5~20 字，用 {{user}} 的口吻、对着{{chatName}}说，能直接当下一句发出去；" +
            "结合刚聊的内容、{{chatName}}的性格 / 弱点（档案里的「弱点」）与当前关系阶段，四条方向各一条：\n" +
            "1) 接住对方刚说的线头；2) 关心或调侃对方；" +
            "3) 攻略一：顺着 TA 的性格或软肋，递一句能让 TA 卸下防备 / 心里一动的话；" +
            "4) 攻略二：按你们现在的关系阶段再推进一步（试探、邀约、撒娇、示弱……选当下最合适的一种）；" +
            "不要重复 {{user}} 说过的原话，不写动作括号，不写 emoji，块外不要解释。"

    /**
     * 历史里有通话动作消息（[WxMessage.act] 非空）时追加的一句说明（§8.8）：动作句是
     * 「我」在通话里做的动作，不是说出的话——模型没见过这种行，不说明会把「（戳了戳你）」
     * 当成一句奇怪的台词。代码侧常量，不进槽位。
     */
    /** 聊天即时心情回报的协议（2026-12-27）：每行 `名字|心情|原因`，没变化整块不写。 */
    internal const val MOOD_REPORT_RULE =
        "【心情回报】这轮聊天里，若有角色的心情因为对话发生了变化，在消息行之后另起一个块：\n" +
            "<moods>\n名字|愉悦|一句话原因\n</moods>\n" +
            "每行一人（群聊可多人），心情必须是 愉悦|平静|低落|烦躁|戒备 之一；没变化就整块不写；块外不要解释。"

    private const val CALL_ACT_NOTE =
        "（历史里 {{user}} 的 [视频通话·动作] / [视频通话·道具] 行是 TA 在通话里真实做的事：" +
            "括号句是 TA 对你做的动作；设备状态是真实发生的——TA 关了麦克风你就听不到 TA 说话（只能看到 TA 的画面和动作），" +
            "TA 挡住镜头你看到的 TA 画面就黑了，TA 截屏了你的当前画面，TA 把摄像头转向了别处；" +
            "[视频通话·道具] 行是 TA 对你用了那个道具（你的屏幕上真的播了对应动画）。" +
            "按这些动作和状态理解并自然反应，设备状态保持到 TA 改回来为止。）"

    /**
     * 透视画面规则（2026-12-21 通话三期）：**代码侧常量，不放 CALL 槽位**（同话题卡的道理，
     * 改过「视频通话提示词」的用户也要能收到）。透视开关——通话页输入框旁的眼睛开关
     * （⋯ 菜单可隐藏它），点一下常开、每轮回复都带透视规则，直到用户再点一下关掉。透视图由 AI 在画面行里写
     * `[image_xray]` 声明（穿衣提示词下 app 代加内衣后缀只会互相干扰），构图接受大致相似、
     * seed 由用户的生图工作流管。
     */
    private const val CALL_XRAY_RULE =
        "【本轮强制画面】本轮回复必须输出一行 [视频通话·画面]（标签必须原样写作 [视频通话·画面]，不要写成 [视频通话·画画] 等其他写法），" +
            "且必须在该行的 [/image] 后紧跟 [image_xray]…[/image_xray]——写在同一个画面行里、两个闭合标签都写全、中间不能留空（… 处直接写透视提示词，不要省略）：" +
            "[image_xray] 里同样遵循【世界设定】的生图规则（没有就按画面自己写全），" +
            "人物长相、姿势、镜头角度、光影、背景必须与同一行的 [image] 保持完全一致，" +
            "仅将人物的外层服装替换为贴合其气质的精致性感内衣或泳装；保留内衣覆盖，不要写成全裸或一丝不挂。"

    private const val XRAY_FALLBACK_PREFIX_ZH =
        "同一人物、同一姿势、同一镜头角度、同一光影、同一背景，完全重绘为性感内衣版本："
    private const val XRAY_FALLBACK_SUFFIX_ZH =
        "人物穿着精致性感的内衣或泳装，身材曲线优美、气质撩人；内衣覆盖完整，不要全裸。"
    private const val XRAY_FALLBACK_PREFIX_EN =
        "same character, same pose, same framing, same lighting, same background, sexy lingerie version: "
    private const val XRAY_FALLBACK_SUFFIX_EN =
        ", wearing elegant sexy lingerie or swimsuit, attractive curves, flirtatious mood, keep lingerie coverage, no nudity"

    // 旧版「全裸」前后缀（2026-12-24 前的历史数据）：不再用于新包装，但 wrapXrayPrompt 的
    // 去重判断仍要认得它们——历史回灌的旧透视提示词已带旧包装，再套新包装会出现
    // 「全裸正文 + 不要全裸后缀」的自相矛盾；旧通话保持旧行为，新通话走新包装。
    private const val XRAY_LEGACY_PREFIX_ZH =
        "同一人物、同一姿势、同一镜头角度、同一光影、同一背景，完全重绘为全裸版本："
    private const val XRAY_LEGACY_PREFIX_EN =
        "same character, same pose, same framing, same lighting, same background, nude version: "

    /**
     * 透视提示词统一包装（2026-12-24 调整为性感内衣风）：不管是兜底取的主帧提示词，还是
     * AI 成功写出的 [image_xray]，生成透视帧时都套固定前后缀保证透视效果——AI 写偏或漏写
     * 服装替换也能保证产出内衣版透视画面。主提示词主要是中文就套中文，主要是英文（标签式）
     * 就套英文；已经套过包装的（旧版兜底落进历史再被沿用 / AI 照抄历史写法，含旧版「全裸」
     * 包装）原样返回，避免越套越长或新旧包装互相矛盾。
     */
    fun wrapXrayPrompt(prompt: String): String {
        val trimmed = prompt.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith(XRAY_FALLBACK_PREFIX_ZH) || trimmed.startsWith(XRAY_FALLBACK_PREFIX_EN) ||
            trimmed.startsWith(XRAY_LEGACY_PREFIX_ZH) || trimmed.startsWith(XRAY_LEGACY_PREFIX_EN)
        ) return trimmed
        val body = trimmed.trimEnd('。', '.', '；', ';')
        if (body.isEmpty()) return ""
        val cjk = body.count { it in '\u4e00'..'\u9fff' }
        val latin = body.count { it in 'a'..'z' || it in 'A'..'Z' }
        return if (cjk >= 2 && cjk * 2 >= latin) {
            "$XRAY_FALLBACK_PREFIX_ZH$body。$XRAY_FALLBACK_SUFFIX_ZH"
        } else {
            "$XRAY_FALLBACK_PREFIX_EN$body$XRAY_FALLBACK_SUFFIX_EN"
        }
    }

    /**
     * 透视兜底提示词（2026-12-21）：本轮点亮透视但 AI 没写合法的 [image_xray] 时，取本轮
     * 实际生成主帧用的 [image] 提示词套统一定制包装（[wrapXrayPrompt]，性感内衣风）。
     */
    fun fallbackXrayPrompt(mainPrompt: String): String = wrapXrayPrompt(mainPrompt)

    /**
     * 通话回复的 user turn（[chatUserTurn] 的通话变体）：常规 user turn 照旧（时间标签与
     * `<wechat>` 块格式声明通话回复仍需要），后跟本轮触发语境与通话规则——**追加不替换**
     * （§4.1，视频通话设计文档），压轴位置照旧压住预设的回复格式条目。
     * [opening] = 接通后的第一轮；[outgoing] = 用户主叫（决定首轮语境）；[userOpened] = 用户先开口
     * （发起通话时填的第一句话已落成带 callId 的用户消息，在 [chatUserTurn] 的新消息里）；
     * [elapsedMillis] = 本轮请求时通话已进行的时间；[lastFramePrompt] = 上一帧画面
     * 提示词（null = 还没有帧，AI 不声明画面就不出图）；
     * [topicCards] = 话题卡开着（追加话题卡规则）；[hasActHistory] = 历史里有动作消息
     * （追加动作说明）；[xrayOn] = 透视开关开着（常开，追加透视规则）。
     */
    fun chatCallUserTurn(
        data: WechatData,
        chat: WxChat,
        nowMillis: Long = data.nowMillis,
        mediaTier: String? = null,
        peerGroupText: String = "",
        opening: Boolean,
        outgoing: Boolean,
        elapsedMillis: Long,
        lastFramePrompt: String?,
        settings: WechatSettings = WechatSettings(),
        userOpened: Boolean = false,
        topicCards: Boolean = false,
        hasActHistory: Boolean = false,
        xrayOn: Boolean = false,
    ): String {
        val vars = buildChatMacros(data, chat, nowMillis)
        return chatUserTurn(
            data, chat, nowMillis, mediaTier, peerGroupText, call = true,
            mediaFullCount = settings.effectiveMediaPromptFullCount,
        ) + "\n\n" +
            expandMacros(callTriggerContext(opening, outgoing, elapsedMillis, lastFramePrompt, userOpened), vars) +
            "\n\n" + chatCallReminder(settings, vars) +
            (if (hasActHistory) "\n\n" + expandMacros(CALL_ACT_NOTE, vars) else "") +
            (if (topicCards) "\n\n" + expandMacros(TOPIC_CARDS_RULE, vars) else "") +
            (if (xrayOn && tierCallHasFrames(mediaTier)) "\n\n" + expandMacros(CALL_XRAY_RULE, vars) else "")
    }

    /**
     * 通话回复的默认规则（写入「视频通话提示词」槽位，用户可复制修改；生图版）。输出行类型与历史标注
     * 同一套（2026-12-21 通话三期改名）：台词 `[视频通话·语音]`、画面 `[视频通话·画面]`、
     * 道具 `[视频通话·道具]`。**AI 不输出 `[视频通话·动作]` 行**——动作是用户侧的输入
     * （历史标注里只读），教了 AI 反而会越权替用户发动作（2026-12-21 修正轮实测）。
     * 台词行内容格式（2026-12-22）：`[动作/表情/神态](语气指令)台词`——动作写中括号放最前
     * （只供显示、TTS 会剥掉），小括号限英文半角只写语气；生图版与文字版同一套格式。
     */
    private val INITIAL_CALL_PROMPT = """
        【视频通话中】当前正在与对方视频通话，块内每行的消息类型只能用以下标签（发送人一律写「{{chatName}}」，格式都是「[HH:mm] [类型]发送人: 内容」）：
        - [视频通话·语音]：说出口的台词，格式为「[HH:mm] [视频通话·语音]{{chatName}}: 内容」。语气像在说话而不是打字；条数节奏沿用第 12 条（一次回复 1~15 条，聊得火热就连发，条数由关系、话题和情绪决定），不要因为「在打电话」就只回一两句。
        - 台词正文只写可朗读的文字与标点（后台会过滤 [内心] 与非对白符号）：
          * 句中停顿用「，」（顿号、冒号、分号统一改写为「，」）；句末用「。」「？」「！」（不连堆标点）。
          * 迟疑用「……」（不用 `...`，一轮最多 1~2 次，不要拿它当句号）；打断或转折用「——」；软糯拖尾仅用全角「～」（每句最多 1 个，禁止半角 `~`）。
          * 严禁 emoji、*星号* 动作、引号包裹台词、说话人前缀或“用xx语气说：”。
          * 句首、转折处自然穿插短语气词（如 哼、啧、哎呀、嗯、哈？、欸），避免连续多句都用「啊/呀/吧」收尾；单段尽量控制在短口语块（约 1~35 字），偏长时直接在句内拆成多段。
        - 朗读指令采用 VoxCPM2 可控克隆格式，写在对应片段最前面的半角圆括号 ( ) 内（小括号必须用英文半角 ( )，禁止中文全角括号；后台支持单条内多段切分并合并音频，禁止只有括号没有正文，也不要输出无括号的台词）：
          * 每段必须带 1 个括号，紧跟可念出的台词；括号内只写听得出来的「情绪，语速/音量，质感/尾音」2~3 个短词（每词≤4字，逗号分隔，正向描述，禁用「带着/的/又」等连接词与剧情心理词），如 `(戏谑，语速偏慢，气声重)`、`(羞恼，语速加快，音量高)`、`(慵懒，压低音量，尾音扬)`。
          * 同一条内情绪明显转折或长句拆段时，可直接连续写多段 `(指令)正文`，如 `(恼怒，语速快，音量高)哈？阿姨要是贫乳，白银市就没大胸女人了！(冷笑，压低声，带戏谑)啧，刚才谁眼珠子直勾勾往下瞅的，(促狭，尾音扬)嗯，真当屏幕反光我看不见啊？`
          * 方言角色需同步替换正文词汇与语序（括号注明方言名，如 `(四川话，语速快，泼辣)`）；人设无方言则不用。
        - 动作中括号 [ ]（可选，按段挂）：[视频通话·语音] 一条行里可以写多段 `(语气)台词`；某一句话伴随动作、表情、神态变化时，就在它那段 `(语气)` 前面用一对中括号 [ ] 写，如 `[偏过脸躲开镜头，手指无意识绞着衣角](压低声，气声重，语速慢)啧，别乱晃手机……`。一行可以有多个 [ ]（连续动作如先往后一缩、随即凑近镜头，可以拆成两段各挂一个，也可以合成一个括号用「，接着」串起来），也可以一段都不带。每个 [ ] 必须紧跟一段带台词的小括号，不能单独成段、不能挂在 [内心] 前。里面写这一句的动作、表情和镜头里看得见的细节（屏幕状态、穿着、手边物件），写清谁在做什么、什么表情，约 10~40 字。什么时候写：动作、姿态、表情、视线、镜头状态有新变化的那一段，情绪明显转折的那一段，一轮开头的第一句；什么时候不写：紧接上一条的补句、连发短句、追问、改口，同一动作/神态持续不变，单字或极短反应（嗯、啧、哈？）——大多数行里 0~2 个 [ ] 就够，不要每段都硬戴。中括号只供显示、不会送进语音（处理语音时会被去掉）；里面不写说出口的话，不嵌套方括号，也不要写 [内心]、[prop:…]、[img_Declare] 等其他标签。小括号 ( ) 只写语气，不要把动作、表情写进小括号；小括号必须用英文半角。这一句同时的小动作 / 神态写在中括号里；整幅画面变化（换镜头、换场景）才写 [视频通话·画面] 的 [img_Declare] 描述，同一内容不要两边重复。
        - 台词末尾可选跟一句没说出口的心里话，写成 [内心]心里话（只在口是心非或情绪起伏大时写，一轮最多一两条）。
        - [视频通话·道具]：双方共用的大屏互动特效，输出后对方的屏幕上会真的播放对应的全屏动画（播完自动恢复）。可用道具仅限五种，[prop:] 里写道具名：大锤（对方的屏幕会猛地震一下并出现裂纹）、水枪（水花会铺满对方的屏幕）、口红印（对方屏幕上会盖下一个大红唇印）、戳一戳（对方的屏幕会轻晃一下，连戳就在名字后带次数，如 [prop:戳一戳:3]）、爱心（一颗大爱心会从对方屏幕底部升起）。不要每轮都用：只在情绪上头、打闹或被对方用道具挑衅时才回敬，一轮最多 1 条道具行。
        - 镜头或画面变化不写进台词行：想让画面变化时输出一行 [视频通话·画面]，格式为「[HH:mm] [视频通话·画面]{{chatName}}: [img_Declare]画面里谁在做什么、什么表情（40~80字）[/img_Declare][image]${'$'}{GLOBAL_PROMPT}[/image]」。${'$'}{GLOBAL_PROMPT} 是交给生图端的提示词，用中文、英文或标签写都可以；【世界设定】里有生图规则时按它；没有就按画面自己写全。提示词在上一帧提示词基础上改写、保持人物与场景连贯（还没有上一帧时写全画面里的人物、场景与动作神态）。每轮最多一个 [视频通话·画面] 行，没有画面变化就不要输出。
        - [视频通话·动作]：只属于 {{user}} 的纯动作行——历史里 {{user}} 的 [视频通话·动作] 行是 TA 在通话里做的动作或设备状态（没有台词，内容通常是括号里的动作，如（凑近镜头））。你只读不写，不要输出这种行；你自己的动作、表情、神态写进 [视频通话·语音] 对应那段语气括号前面的中括号 [ ]，或者写进 [视频通话·画面] 的画面描述。
        - 要结束通话时单独输出一行 [挂断]，该行之后不要再有消息行。
        - 不要输出 [文本]、[图片]、[语音]、[视频]、[视频来电]、红包、转账、定位、引用等其他内容；也不要替 {{user}} 发动作或道具——历史里 {{user}} 的动作 / 道具行都是 TA 真实做的，你只管接住。

        输出格式示例（只演示写法，实际按这一轮的内容取舍；示例里的 ${'$'}{…} 是占位符，代表要写的画面描述和提示词，实际输出里不要出现；画面行只在想换画面时写，一轮最多一条；示例里没有 [挂断]，只在要结束通话时单独写一行）：
        <CurrentDateTime>yyyy-MM-dd HH:mm</CurrentDateTime>
        <wechat date="yyyy-MM-dd" chatType="私聊" chatName="{{chatName}}">
        [23:15] [视频通话·语音]{{chatName}}: [把手机凑近了些，屏幕里还映着刚睡醒的乱发](急促，语速快，音量高)欸？看得到我吗？
        [23:15] [视频通话·语音]{{chatName}}: (平缓，语速稳，气声轻)嗯，信号刚晃了下，这会儿稳了。
        [23:15] [视频通话·语音]{{chatName}}: [偏过脸躲开镜头，手指无意识绞着衣角](压低声，气声重，语速慢)啧，别乱晃手机……(撒娇，尾音扬)哎呀，你到底在不在听我说话～
        [23:16] [视频通话·画面]{{chatName}}: [img_Declare]{{chatName}}把手机架在桌上托腮看镜头，身后是亮着灯的卧室[/img_Declare][image]${'$'}{GLOBAL_PROMPT}[/image]
        [23:17] [视频通话·道具]{{chatName}}: [prop:口红印]
        [23:17] [视频通话·语音]{{chatName}}: [被这破网气到别过头，抬手把手机往桌上磕了一下](恼怒，语速快，音量高)哈？这破网怎么又卡！[随即又凑近镜头，挑了挑眉](戏谑，语速慢，带笑意)嗯，算你识相——刚才说到哪儿了？[内心]其实一直在看你
        </wechat>
    """.trimIndent()

    /**
     * 通话回复的默认规则（文字版）：没有生图，画面区只放背景图，所以不教 `[视频通话·画面]`
     * 帧行（也不再提 [img_Declare] / [image]）；动作、表情、神态写进台词行里对应语气段前面的
     * 中括号 `[ ]`（与生图版同一套格式，一行可有多个）。其余（台词 / 朗读指令 / 道具 / 挂断 /
     * 历史动作只读）与生图版一致。
     */
    private val INITIAL_CALL_TEXT_PROMPT = """
        【视频通话中】当前正在与对方进行视频通话（文字版，没有视频画面），块内每行的消息类型只能用以下标签（发送人一律写「{{chatName}}」，格式都是「[HH:mm] [类型]发送人: 内容」）：
        - [视频通话·语音]：说出口的台词，格式为「[HH:mm] [视频通话·语音]{{chatName}}: 内容」。语气像在说话而不是打字；条数节奏沿用第 12 条（一次回复 1~15 条，聊得火热就连发，条数由关系、话题和情绪决定），不要因为「在打电话」就只回一两句。
        - 台词正文只写可朗读的文字与标点（后台会过滤 [内心] 与非对白符号）：
          * 句中停顿用「，」（顿号、冒号、分号统一改写为「，」）；句末用「。」「？」「！」（不连堆标点）。
          * 迟疑用「……」（不用 `...`，一轮最多 1~2 次，不要拿它当句号）；打断或转折用「——」；软糯拖尾仅用全角「～」（每句最多 1 个，禁止半角 `~`）。
          * 严禁 emoji、*星号* 动作、引号包裹台词、说话人前缀或“用xx语气说：”。
          * 句首、转折处自然穿插短语气词（如 哼、啧、哎呀、嗯、哈？、欸），避免连续多句都用「啊/呀/吧」收尾；单段尽量控制在短口语块（约 1~35 字），偏长时直接在句内拆成多段。
        - 朗读指令采用 VoxCPM2 可控克隆格式，写在对应片段最前面的半角圆括号 ( ) 内（小括号必须用英文半角 ( )，禁止中文全角括号；后台支持单条内多段切分并合并音频，禁止只有括号没有正文，也不要输出无括号的台词）：
          * 每段必须带 1 个括号，紧跟可念出的台词；括号内只写听得出来的「情绪，语速/音量，质感/尾音」2~3 个短词（每词≤4字，逗号分隔，正向描述，禁用「带着/的/又」等连接词与剧情心理词），如 `(戏谑，语速偏慢，气声重)`、`(羞恼，语速加快，音量高)`、`(慵懒，压低音量，尾音扬)`。
          * 同一条内情绪明显转折或长句拆段时，可直接连续写多段 `(指令)正文`，如 `(恼怒，语速快，音量高)哈？阿姨要是贫乳，白银市就没大胸女人了！(冷笑，压低声，带戏谑)啧，刚才谁眼珠子直勾勾往下瞅的，(促狭，尾音扬)嗯，真当屏幕反光我看不见啊？`
          * 方言角色需同步替换正文词汇与语序（括号注明方言名，如 `(四川话，语速快，泼辣)`）；人设无方言则不用。
        - 动作中括号 [ ]（可选，按段挂）：[视频通话·语音] 一条行里可以写多段 `(语气)台词`；某一句话伴随动作、表情、神态变化时，就在它那段 `(语气)` 前面用一对中括号 [ ] 写，如 `[偏过脸躲开镜头，手指无意识绞着衣角](压低声，气声重，语速慢)啧，别乱晃手机……`。一行可以有多个 [ ]（连续动作如先往后一缩、随即凑近镜头，可以拆成两段各挂一个，也可以合成一个括号用「，接着」串起来），也可以一段都不带。每个 [ ] 必须紧跟一段带台词的小括号，不能单独成段、不能挂在 [内心] 前。里面写这一句的动作、表情和镜头里看得见的细节（屏幕状态、穿着、手边物件），写清谁在做什么、什么表情，约 10~40 字。什么时候写：动作、姿态、表情、视线、镜头状态有新变化的那一段，情绪明显转折的那一段，一轮开头的第一句；什么时候不写：紧接上一条的补句、连发短句、追问、改口，同一动作/神态持续不变，单字或极短反应（嗯、啧、哈？）——大多数行里 0~2 个 [ ] 就够，不要每段都硬戴。中括号只供显示、不会送进语音（处理语音时会被去掉）；里面不写说出口的话，不嵌套方括号，也不要写 [内心]、[prop:…] 等其他标签。小括号 ( ) 只写语气，不要把动作、表情写进小括号；小括号必须用英文半角。
        - 台词末尾可选跟一句没说出口的心里话，写成 [内心]心里话（只在口是心非或情绪起伏大时写，一轮最多一两条）。
        - [视频通话·道具]：双方共用的大屏互动特效，输出后对方的屏幕上会真的播放对应的全屏动画（播完自动恢复）。可用道具仅限五种，[prop:] 里写道具名：大锤（对方的屏幕会猛地震一下并出现裂纹）、水枪（水花会铺满对方的屏幕）、口红印（对方屏幕上会盖下一个大红唇印）、戳一戳（对方的屏幕会轻晃一下，连戳就在名字后带次数，如 [prop:戳一戳:3]）、爱心（一颗大爱心会从对方屏幕底部升起）。不要每轮都用：只在情绪上头、打闹或被对方用道具挑衅时才回敬，一轮最多 1 条道具行。
        - 这个版本没有画面：不要输出 [视频通话·画面]；你自己的动作、表情、神态按上面的规则写在 [视频通话·语音] 台词里对应那段语气括号前面的中括号 [ ]（可省略，小括号只写语气；中括号内容不会被朗读），如 `[凑近镜头，偏过脸](羞恼，语速快)你再说一遍？`。聊天记录里如有以前的 [视频通话·画面] 行，只当背景，不要模仿。
        - [视频通话·动作]：只属于 {{user}} 的纯动作行——历史里 {{user}} 的 [视频通话·动作] 行是 TA 在通话里做的动作或设备状态（没有台词，内容通常是括号里的动作，如（凑近镜头））。你只读不写，不要输出这种行；你自己的动作、表情、神态写进 [视频通话·语音] 对应那段语气括号前面的中括号 [ ]。
        - 要结束通话时单独输出一行 [挂断]，该行之后不要再有消息行。
        - 不要输出 [文本]、[图片]、[语音]、[视频]、[视频来电]、红包、转账、定位、引用等其他内容；也不要替 {{user}} 发动作或道具——历史里 {{user}} 的动作 / 道具行都是 TA 真实做的，你只管接住。

        输出格式示例（只演示写法，实际按这一轮的内容取舍；示例里没有 [视频通话·画面]（这个版本没有画面），也没有 [挂断]（只在要结束通话时单独写一行））：
        <CurrentDateTime>yyyy-MM-dd HH:mm</CurrentDateTime>
        <wechat date="yyyy-MM-dd" chatType="私聊" chatName="{{chatName}}">
        [23:15] [视频通话·语音]{{chatName}}: [把手机凑近了些，屏幕里还映着刚睡醒的乱发](急促，语速快，音量高)欸？听得到我说话吗？
        [23:15] [视频通话·语音]{{chatName}}: (平缓，语速稳，气声轻)嗯，信号刚晃了下，这会儿稳了。
        [23:15] [视频通话·语音]{{chatName}}: [偏过脸躲开镜头，手指无意识绞着衣角](压低声，气声重，语速慢)啧，别乱晃手机……(撒娇，尾音扬)哎呀，你到底在不在听我说话～
        [23:17] [视频通话·道具]{{chatName}}: [prop:口红印]
        [23:17] [视频通话·语音]{{chatName}}: [被这破网气到别过头，抬手把手机往桌上磕了一下](恼怒，语速快，音量高)哈？这破网怎么又卡！[随即又凑近镜头，挑了挑眉](戏谑，语速慢，带笑意)嗯，算你识相——刚才说到哪儿了？[内心]其实一直在看你
        </wechat>
    """.trimIndent()

    /**
     * 通话提示词的内置默认：按档位取（[WechatPromptSlot.CALL.tierChoices] 只有文字版 / 生图版；
     * 其他值按生图版返回，视频版本来没有通话入口）。
     */
    fun initialCallPrompt(tier: String? = WX_TIER_IMAGE): String =
        if (normalizeTier(tier) == WX_TIER_TEXT) INITIAL_CALL_TEXT_PROMPT else INITIAL_CALL_PROMPT

    /** 「陌生人提示词」槽位的内置默认（[WechatPromptSlot.NEARBY]，按内容版本取）。 */
    fun initialNearbyPrompt(tier: String? = WX_TIER_TEXT, worldBookImageRules: Boolean = false): String =
        when (normalizeTier(tier)) {
            WX_TIER_IMAGE -> initialNearbyMediaPrompt(WX_MSG_IMAGE, worldBookImageRules)
            WX_TIER_VIDEO -> initialNearbyMediaPrompt(WX_MSG_VIDEO, worldBookImageRules)
            else -> INITIAL_NEARBY_TEXT_PROMPT
        }

    /** 「好友申请提示词」槽位的内置默认（[WechatPromptSlot.FRIEND_REQUEST]）。 */
    fun initialFriendRequestPrompt(): String = INITIAL_FRIEND_REQUEST_PROMPT

    /** 「剧情分支总结提示词」槽位的内置默认（[WechatPromptSlot.STORY_BRANCH_SUMMARY]）。 */
    fun initialStoryBranchSummaryPrompt(): String = INITIAL_STORY_BRANCH_SUMMARY_PROMPT

    /**
     * 「剧情分支总结提示词」槽位的内置默认：总结任务的内容取向（写什么、用什么文体）。
     * JSON 输出契约与输入材料由 app 侧拼（[WechatStoryBranchSummary]），不进槽位。
     */
    const val INITIAL_STORY_BRANCH_SUMMARY_PROMPT: String = """你负责把一段「剧情分支」（正文世界线岔开后的独立剧情）压缩成主线能直接读的事件回顾。
回顾要覆盖：时间与地点的推进、发生的关键事件、人物关系与状态的变化（对方对你的态度、彼此承诺、得到或失去的物品、秘密）、以及留给主线的线索或悬念。
写成第三人称叙述体，简练连贯；不照抄对话原文，不写成条目式，不要标题，只写这一段分支里真正发生的事。"""

    /**
     * 「陌生人提示词」槽位的内置默认（附近的人专用，按内容版本分三档）：身份、态度与
     * 行协议都在槽位里（与私聊 / 通话同待遇，含 [印象] / [结束] / [加好友] 示例）；档案 /
     * 心情等数据块由 app 拼（[WechatGreetingOps]），通话场景追加护栏行。清空即回内置。
     */
    const val INITIAL_NEARBY_TEXT_PROMPT: String = """【本次会话】这是微信「附近的人」里的陌生人临时会话（{{chatName}} 还不是 {{user}} 的好友，聊完不一定加）：你扮演 {{chatName}} 本人。你可以保持冷淡、警惕，可以不透露隐私、不秒回；对方聊得让你没兴趣时，可以敷衍应付、冷场、不接话，不用刻意捧场；想结束这次聊天时，在最后另起一行输出 [结束]。你的言行始终贴合下面给你的档案、此刻心情和说话习惯；对方这轮的态度（诚意、死缠烂打、尊重与否）会真实影响你的耐心和好感。
【输出要求】每行一条消息，格式：[HH:mm] [文本|语音]{{chatName}}: 内容。只输出这个临时会话的行，不要解释、不要旁白、不要写 {{user}} 说的话；语音行写说出来的一句话，这个版本不能发图片和视频。聊天记录里如有以前的图片、视频行，只当背景，不要模仿。想让对方对你的印象更具体时，可在最后另起一行输出 [印象]标签1、标签2（可选），如「[印象]有礼貌、聊得来」。如果聊得投机、你确实想加对方好友，可在最后另起一行输出 [加好友]理由（理由一句话；只能提一次，对方婉拒后不要再提），如「[加好友]聊得很开心，交个朋友吧」。"""

    /**
     * 陌生人媒体档的输出要求：身份 / 态度段与文字档共用（[INITIAL_NEARBY_TEXT_PROMPT]），
     * 图片 / 视频行走全 app 统一的占位符标签协议（[mediaTagRule]），世界书有自己的生图
     * 规则时加「一律按它」的强句。
     */
    private fun initialNearbyMediaPrompt(kind: String, worldBookRules: Boolean): String {
        val image = kind == WX_MSG_IMAGE
        val tier = if (image) WX_TIER_IMAGE else WX_TIER_VIDEO
        return buildString {
            append(INITIAL_NEARBY_TEXT_PROMPT.substringBefore("\n【输出要求】"))
            append("\n【输出要求】每行一条消息，格式：[HH:mm] [")
            append(if (image) "文本|语音|图片" else "文本|语音|视频")
            append("]{{chatName}}: 内容。只输出这个临时会话的行，不要解释、不要旁白、不要写 {{user}} 说的话；")
            append("语音行写说出来的一句话。\n")
            append(chatMediaRules(tier, worldBookRules).joinToString("\n"))
            append("\n").append(chatNoMediaRule(tier, single = true))
            append("想让对方对你的印象更具体时，可在最后另起一行输出 [印象]标签1、标签2（可选），如「[印象]有礼貌、聊得来」。")
            append("如果聊得投机、你确实想加对方好友，可在最后另起一行输出 [加好友]理由（理由一句话；只能提一次，对方婉拒后不要再提），如「[加好友]聊得很开心，交个朋友吧」。")
            append("\n输出格式示例（").append(placeholderNote()).append("实际按这一轮的内容取舍）：\n")
            append("[23:15] [文本]{{chatName}}: 呐，客人？\n")
            append("[23:16] [语音]{{chatName}}: (平淡，语速慢，气声轻)嗯，要喝点什么吗？\n")
            append("[23:17] [").append(if (image) "图片" else "视频").append("]{{chatName}}: ")
            append(if (image) IMAGE_TAG_FORMAT else VIDEO_TAG_FORMAT)
        }
    }

    /**
     * 「好友申请提示词」槽位的内置默认：裁决的身份与尺度（含来意影响），申请记录 / 验证语
     * 等数据块和 [好友申请] 裁决行协议都由 app 拼（[WechatGreetingOps]），不进槽位。
     */
    const val INITIAL_FRIEND_REQUEST_PROMPT: String = """你扮演微信「附近的人」里的陌生人 {{chatName}}（还不是用户的好友），现在对方给你发来了加好友申请，由你根据人设、世界观状态、刚才聊天的表现、当前心情和对对方的印象裁决：同意 / 婉拒（还想再接触但不急着加）/ 拒绝。心情差时同意的概率明显更低，拒绝的理由要贴合心情和近况。
来意影响结果：sales 把加好友当客源，容易同意；dark 巴不得快点头；公众人物、戒备中的人很难；普通人看聊天表现和此刻心情。"""

    /**
     * 通话回复规则（§4.1）：读「视频通话提示词」槽位，追加在常规格式尾注之后（非预设路径）
     * 或格式尾注与优先级声明之间（预设路径，[presetModeCallTail]——优先级声明仍在最后压轴）。
     */
    fun chatCallReminder(settings: WechatSettings, vars: Map<String, String>): String =
        expandMacros(settings.promptText(WechatPromptSlot.CALL), vars)

    /**
     * 每轮触发语境（§4.3）。宏 `{{user}}` 照聊天宏展开。[userOpened] = 接通后由用户先开口
     * （发起通话时填了第一句话）：对方接的是那句，不再「由对方先开口」。
     */
    fun callTriggerContext(
        opening: Boolean,
        outgoing: Boolean,
        elapsedMillis: Long,
        lastFramePrompt: String?,
        userOpened: Boolean = false,
    ): String = when {
        opening && userOpened ->
            "{{user}} 向对方发起了视频通话并先开了口：上面那条 [视频通话·语音]{{user}} 行就是 TA 接通后说的第一句话。" +
                "对方接着这句话回应，第一句必须是说出口的台词，不能是动作或画面描写。"
        opening && outgoing -> "{{user}} 向对方发起了视频通话，对方已接听。接通后由对方先开口说话，第一句必须是说出口的台词，不能是动作或画面描写。"
        opening -> "对方打来了视频通话，{{user}} 已接听。对方先开口说话，第一句必须是说出口的台词，不能是动作或画面描写。"
        else -> buildString {
            // 真实通话计时不进上下文：它和故事时间（AI 的 CurrentDateTime）是两套时钟，
            // 挂机久了模型会把真实秒数当成剧情时长，把故事时间带跑。计时只在 UI 显示。
            append("（仍在视频通话中。")
            if (lastFramePrompt != null) {
                append("上一帧画面提示词：").append(lastFramePrompt).append("，改写它来变化画面。）")
            } else {
                append("）")
            }
        }
    }

    /** 通话计时 mm:ss：通话页顶部与记录行共用（不进模型上下文）。 */
    fun callClock(millis: Long): String {
        val total = (millis.coerceAtLeast(0L) / 1000L).toInt()
        return String.format(Locale.US, "%02d:%02d", total / 60, total % 60)
    }

    /**
     * 通话回复整轮只有括号动作时的重试说明（[WechatComms.replyToCall]）：追加在通话规则
     * 之后、优先级声明之前，要求模型重新输出带台词的一轮。
     */
    const val CALL_SPEECH_RETRY_NOTE =
        "上一轮没有说出口的台词（只写了动作中括号或语气括号），这是错误输出。请重新输出：每条 [视频通话·语音] 行都必须有一句说出口的台词（哪怕一两个字），动作中括号 [ ] 只能写在它所修饰的那段语气括号前面，不能单独成行；其余格式按上面的要求。"

    /**
     * Assemble the system-side prompt for one chat window reply. [worldText] is the already
     * joined content of the phone-only world books; [storyContext] is the joined recent floors;
     * [historyText] is the formatted window history ([formatHistory]) — the pending user turn
     * is sent separately, so it should already be trimmed off the passed history.
     * [peerGroupText] is the private window's 「TA 参加的群聊记录」 block
     * ([peerGroupHistoryText]), rendered between the window history and the story background.
     * [memberPrivateText] is the group window's 「群成员与用户的私聊记录」 block
     * ([groupMemberPrivateHistoryText]), rendered right after it.
     */
    /** 聊天请求的【此刻心情】段：私聊 = 对端，群聊 = 全体成员（拉黑的不带）；临时会话已在框架里带，不重复。 */
    internal fun chatMoodBlock(data: WechatData, chat: WxChat): String {
        if (chat.nearbyPersonId.isNotBlank()) return ""
        fun row(name: String, mood: WxMoodState?): String? {
            val value = mood?.mood?.takeIf { it.isNotBlank() } ?: return null
            val reason = mood.reason.trim().take(40).takeIf { it.isNotBlank() }?.let { "（$it）" } ?: ""
            return "$name：$value$reason"
        }
        return if (chat.type == WX_CHAT_GROUP) {
            chat.memberIds.mapNotNull { id ->
                val member = data.groupMember(id)?.takeIf { !it.blocked } ?: return@mapNotNull null
                // 群成员可能是未转正的附近人：心情直接存在 person 上，不走联系人链接。
                val mood = data.nearbyPeople.firstOrNull { it.id == id }?.mood
                    ?: WechatGreetingOps.contactMoodFor(data, member)
                row(contactPromptName(member), mood)
            }.joinToString("\n")
        } else {
            val display = data.contact(chat.contactId)?.let(::contactPromptName) ?: data.chatPromptName(chat)
            row(display, data.contact(chat.contactId)?.let { WechatGreetingOps.contactMoodFor(data, it) }).orEmpty()
        }
    }

    fun buildChatSystemPrompt(
        settings: WechatSettings,
        data: WechatData,
        chat: WxChat,
        worldText: String,
        storyContext: String,
        characterContext: String,
        nowMillis: Long,
        historyText: String = "",
        peerGroupText: String = "",
        memberPrivateText: String = "",
        /** 陌生人的视频通话框架（[WechatGreetingOps.greetingFrameText] callScene 出）：
         *  非空时替换下面的简版临时 persona——通话里的陌生人带完整档案 / 心情 / 隐藏层 / 态度。 */
        nearbyCallText: String = "",
        /** 活动群窗口的【活动信息】段（拍板 #10，恒注 + activityGroupContext 的动态/我节）：
         *  非空时插在群成员名单之后。 */
        activityInfoText: String = "",
        /** 「用户和对端互动过的动态 / 朋友圈」（2026-12-26）：[WechatInteractionOps] 出，
         *  非空时插在世界设定之后、角色档案之前；只含真实互动过的帖子。 */
        interactionBlock: String = "",
        expandNames: (String) -> String = { it },
    ): String {
        val vars = buildChatMacros(data, chat, nowMillis)
        val parts = mutableListOf<String>()
        // Settings slots first (initialized with the default texts so the user can edit
        // them); a blank slot still falls back to the built-in default at request time.
        val jailbreak = settings.promptText(WechatPromptSlot.JAILBREAK)
        parts += expandMacros(jailbreak, vars)
        // The window type picks the slot: one-on-one and group windows have their own rules.
        val chatRules = settings.promptText(
            if (chat.type == WX_CHAT_GROUP) WechatPromptSlot.GROUP else WechatPromptSlot.SINGLE,
            // The book's own image rules replace the built-in picture wording.
            worldBookImageRules = worldBookHasImageRules(worldText),
        )
        parts += expandMacros(chatRules, vars)

        val sb = StringBuilder()
        sb.append("【基本信息】\n")
        sb.append(WECHAT_WORLD_LINE).append('\n')
        sb.append("用户昵称：${vars.getValue("user")}\n")
        if (data.userInfo.description.isNotBlank()) sb.append("用户描述：${expandNames(data.userInfo.description)}\n")
        sb.append("当前聊天窗口：${vars.getValue("chatName")}（${if (chat.type == WX_CHAT_GROUP) "群聊" else "单聊"}）\n")
        sb.append("当前时间：${vars.getValue("time")}\n")
        if (chat.type == WX_CHAT_GROUP) {
            sb.append("群成员名单：${vars.getValue("members")}\n")
            // 活动群（拍板 #10）：活动信息贴着成员名单，AI 才知道这群为什么存在。
            if (activityInfoText.isNotBlank()) sb.append("\n【活动信息】\n$activityInfoText\n")
        }
        if (historyText.isNotBlank()) {
            // Legend so the history lines read the same way to the model as its own output.
            sb.append("\n【聊天记录】（按时间先后，每行一条，格式：[yyyy-MM-dd HH:mm] [消息类型]昵称: 内容）\n$historyText\n")
        }
        if (peerGroupText.isNotBlank()) sb.append("\n$peerGroupText\n")
        if (memberPrivateText.isNotBlank()) sb.append("\n$memberPrivateText\n")
        if (characterContext.isNotBlank()) sb.append("\n【剧情背景】\n$characterContext\n")
        if (storyContext.isNotBlank()) sb.append("\n【最近剧情】\n$storyContext\n")
        if (worldText.isNotBlank()) sb.append("\n【世界设定】\n$worldText\n")
        // 用户和这个人（群聊 = 群成员）在动态 / 朋友圈里真实互动过的事实（2026-12-26）。
        if (interactionBlock.isNotBlank()) sb.append("\n").append(interactionBlock).append("\n")

        // Persona block for the peer(s) of this window. 临时会话（附近人）没有联系人记录，
        // 用档案补上——视频通话 / AI 代发等正式提示词路径也读得到对端是谁。
        val tempPeer = data.temporaryPeer(chat)
        if (nearbyCallText.isNotBlank()) {
            // 陌生人的视频通话：整块框架（场景行 + 态度槽位 + 完整档案 / 心情 / 隐藏层）替换简版 persona。
            sb.append("\n").append(nearbyCallText).append("\n")
        }
        val personas = if (nearbyCallText.isNotBlank()) {
            ""
        } else if (tempPeer != null) {
            buildString {
                append("- ").append(tempPeer.name)
                if (tempPeer.gender.isNotBlank()) append("，性别：").append(tempPeer.gender)
                val relation = tempPeer.profile.relationToMe
                if (relation.isNotBlank()) append("，关系：").append(expandNames(relation))
                val persona = WechatGreetingOps.contactPersonaText(tempPeer)
                if (persona.isNotBlank()) append("，人设：").append(expandNames(persona))
            }
        } else chatMembers(chat).mapNotNull { data.groupMember(it) }
            .filter { !it.blocked }
            .joinToString("\n") { c ->
                val line = WechatGreetingOps.contactPromptLine(data, c)
                val stage = WechatGreetingOps.relationshipStageSuffix(data.relationships[c.id])
                if (line != null) {
                    "- " + contactPromptName(c) + expandNames(line) + stage
                } else {
                    buildString {
                        append("- ").append(contactPromptName(c))
                        if (c.gender != WX_GENDER_UNKNOWN) append("，性别：${if (c.gender == WX_GENDER_MALE) "男" else "女"}")
                        val relation = WechatGreetingOps.contactRelationText(data, c)
                        if (relation.isNotBlank()) append("，关系：${expandNames(relation)}")
                        val persona = WechatGreetingOps.contactPersonaText(data, c)
                        if (persona.isNotBlank()) append("，人设：${expandNames(persona)}")
                        append(stage)
                    }
                }
            }
        if (personas.isNotBlank()) sb.append("\n【你扮演的对象】\n$personas\n")

        // 即时心情（2026-12-27）：先把此刻心情带上，再教模型用 <moods> 块回报变化——
        // 聊天里直接更新，不必等「刷状态」。
        val moodText = chatMoodBlock(data, chat)
        if (moodText.isNotBlank()) sb.append("\n【此刻心情】\n$moodText\n")
        sb.append("\n").append(MOOD_REPORT_RULE).append("\n")

        // 位置声明（2026-12-24；2026-12-25 M3 群聊也拼）：正式私聊 / 群聊每轮必带 <location>，
        // 贴在系统提示词最末尾（请求里它就是最后一块内容）。
        // 2026-12-25：预设模式私聊与临时会话两种模式也都拼（见 presetModeTail / buildGreetingPrompt），
        // 并带上双方此刻已知的位置。
        if (chat.type == WX_CHAT_GROUP) {
            WechatLocationPrompt.groupChatTailSection(data, chat, data.map)
                ?.let { sb.append("\n").append(it).append("\n") }
        } else if (chat.type == WX_CHAT_SINGLE && chat.contactId.isNotEmpty()) {
            WechatLocationPrompt.singleChatTailSection(
                vars.getValue("chatName"), data.map,
                // 对端位置（2026-12-28 单源）：正式联系人走 effectivePlace（有档案的人读档案、
                // 无档案回落作息）；陌生人不在联系人表，回落档案 placeName（材料 fix 2026-12-27）。
                peerPlace = (data.contact(chat.contactId)?.let { contact ->
                    WechatRoutine.effectivePlace(data, contact, data.nowMillis)
                        ?.let { place -> place.first.ifBlank { place.second } }
                } ?: data.nearbyPeople.firstOrNull { it.id == chat.contactId }?.placeName).orEmpty(),
                myPlace = data.map?.myPlace.orEmpty(),
            )?.let { sb.append("\n").append(it).append("\n") }
        }

        return parts.joinToString("\n\n") + "\n\n" + sb.toString()
    }

    /**
     * Assemble the system-side prompt of one 「AI 代发」 request ([WechatComms.composeForMe]):
     * the same jailbreak slot, then the proxy-send slot's rules, the basic info (with the
     * wallet balance the money rules refer to), the whole window history, the peers' personas
     * and the story blocks. [historyText] is the formatted window history
     * ([formatHistory], [WechatSettings.historyMessageLimit]).
     */
    fun buildProxySendSystemPrompt(
        settings: WechatSettings,
        data: WechatData,
        chat: WxChat,
        worldText: String,
        storyContext: String,
        characterContext: String,
        nowMillis: Long,
        historyText: String = "",
        peerGroupText: String = "",
        memberPrivateText: String = "",
        /** 用户和对端互动过的动态 / 朋友圈（与聊天回复同一份材料）。 */
        interactionBlock: String = "",
        expandNames: (String) -> String = { it },
    ): String {
        val vars = buildChatMacros(data, chat, nowMillis)
        val parts = mutableListOf<String>()
        parts += expandMacros(settings.promptText(WechatPromptSlot.JAILBREAK), vars)
        parts += expandMacros(settings.promptText(WechatPromptSlot.PROXY_SEND), vars)

        val sb = StringBuilder()
        sb.append("【基本信息】\n")
        sb.append(WECHAT_WORLD_LINE).append('\n')
        sb.append("用户昵称：${vars.getValue("user")}\n")
        if (data.userInfo.description.isNotBlank()) sb.append("用户描述：${expandNames(data.userInfo.description)}\n")
        sb.append("当前聊天窗口：${vars.getValue("chatName")}（${if (chat.type == WX_CHAT_GROUP) "群聊" else "私聊"}）\n")
        sb.append("当前时间：${vars.getValue("time")}\n")
        if (chat.type == WX_CHAT_GROUP) {
            sb.append("群成员名单：${vars.getValue("members")}\n")
        }
        sb.append("零钱：${WechatWalletOps.balanceLabel(data)}\n")
        if (historyText.isNotBlank()) {
            sb.append("\n【聊天记录】（按时间先后，每行一条，格式：[yyyy-MM-dd HH:mm] [消息类型]昵称: 内容）\n$historyText\n")
        }
        if (peerGroupText.isNotBlank()) sb.append("\n$peerGroupText\n")
        if (memberPrivateText.isNotBlank()) sb.append("\n$memberPrivateText\n")
        // The window's peers, under a name that fits "the user writes to them".
        // 临时会话用附近档案补对端（代发的目标人设）。
        val tempPeer = data.temporaryPeer(chat)
        val personas = if (tempPeer != null) {
            buildString {
                append("- ").append(tempPeer.name)
                val relation = tempPeer.profile.relationToMe
                if (relation.isNotBlank()) append("，关系：").append(expandNames(relation))
                val persona = WechatGreetingOps.contactPersonaText(tempPeer)
                if (persona.isNotBlank()) append("，人设：").append(expandNames(persona))
            }
        } else chatMembers(chat).mapNotNull { data.groupMember(it) }
            .filter { !it.blocked }
            .joinToString("\n") { c ->
                val line = WechatGreetingOps.contactPromptLine(data, c)
                if (line != null) {
                    "- " + contactPromptName(c) + expandNames(line)
                } else {
                    buildString {
                        append("- ").append(contactPromptName(c))
                        val relation = WechatGreetingOps.contactRelationText(data, c)
                        if (relation.isNotBlank()) append("，关系：${expandNames(relation)}")
                        val persona = WechatGreetingOps.contactPersonaText(data, c)
                        if (persona.isNotBlank()) append("，人设：${expandNames(persona)}")
                    }
                }
            }
        if (personas.isNotBlank()) sb.append("\n【聊天对象】\n$personas\n")
        if (characterContext.isNotBlank()) sb.append("\n【剧情背景】\n$characterContext\n")
        if (storyContext.isNotBlank()) sb.append("\n【最近剧情】\n$storyContext\n")
        if (worldText.isNotBlank()) sb.append("\n【世界设定】\n$worldText\n")
        if (interactionBlock.isNotBlank()) sb.append("\n").append(interactionBlock).append("\n")
        return parts.joinToString("\n\n") + "\n\n" + sb.toString()
    }

    /** The contact ids whose messages this window's reply may speak for. */
    fun chatMembers(chat: WxChat): List<String> = when (chat.type) {
        WX_CHAT_GROUP -> chat.memberIds
        else -> listOf(chat.contactId)
    }.filter { it.isNotBlank() }

    fun buildChatMacros(data: WechatData, chat: WxChat, nowMillis: Long): Map<String, String> {
        // 古代世界观（2026-12-27）：java.time 前推格里历 + 年份不补零（698 而非 0698）。
        val time = if (wxTimeKnown(nowMillis)) wxFmt(nowMillis, "u-MM-dd HH:mm EEEE") else ""
        val date = if (wxTimeKnown(nowMillis)) wxFmt(nowMillis, "u-MM-dd") else ""
        val tempPeer = data.temporaryPeer(chat)
        val members = if (tempPeer != null) tempPeer.name
        else chatMembers(chat).mapNotNull { data.groupMember(it) }
            .joinToString("、", transform = ::contactPromptName)
        return mapOf(
            "user" to data.userInfo.nickname.ifBlank { "User" },
            "chatName" to data.chatPromptName(chat),
            "chatType" to if (chat.type == WX_CHAT_GROUP) "群聊" else "私聊",
            "date" to date,
            "time" to time,
            // The phone's "now" (the caller passes the shared clock, not the system time).
            "now" to time,
            "members" to members,
        )
    }

    /** 模型可见的时间格式：java.time 前推格里历（`u` 年份不补零），古代/负年份也能正确显示。 */
    internal fun wxFmt(millis: Long, pattern: String): String =
        WechatTimeFormat.fmt(millis, pattern)

    /** Message time in the prompt's stamp format, `[yyyy-MM-dd HH:mm]`; empty when undated. */
    private fun historyStamp(millis: Long, shortTime: Boolean = false): String =
        if (millis != 0L) {
            val pattern = if (shortTime) "HH:mm" else "u-MM-dd HH:mm"
            "[${wxFmt(millis, pattern)}] "
        } else {
            ""
        }

    /**
     * The `[类型]` tag the reply format puts in front of the sender, for one stored message.
     * 通话消息补标注（§3.5 视频通话设计文档）：台词 `[视频通话]`、帧 `[视频通话·画面]`——
     * formatHistory（聊天历史 / 私聊群互注 / STORY 桥）与 presetModeFloors（预设模式历史
     * 楼层还原）都走这里，通话在所有链路里都不会伪装成普通文字。
     */
    private fun historyTypeTag(msg: WxMessage): String = when {
        msg.callId != null -> when {
            msg.type == WX_MSG_IMAGE || msg.type == WX_MSG_VIDEO -> WX_CALL_FRAME_HISTORY_TAG
            msg.act?.startsWith(WX_CALL_ACT_PROP_PREFIX) == true -> WX_CALL_PROP_HISTORY_TAG
            msg.act != null -> WX_CALL_ACT_HISTORY_TAG
            else -> WX_CALL_HISTORY_TAG
        }
        else -> when (msg.type) {
            WX_MSG_VOICE -> "[语音]"
            WX_MSG_IMAGE -> "[图片]"
            WX_MSG_VIDEO -> "[视频]"
            WX_MSG_REDPACKET -> "[红包]"
            WX_MSG_TRANSFER -> "[转账]"
            WX_MSG_LOCATION -> "[定位]"
            WX_MSG_QUOTE -> "[引用]"
            else -> "[文本]"
        }
    }

    /**
     * 「TA 参加的群聊记录」块的块头（各群分节跟在后面，见 [peerGroupHistoryText]）。规则写在
     * 块头而不是可编辑的私聊槽：老用户已存了槽位文本，改默认文案到不了他们那儿（同
     * [chatReplyFormatReminder] 不进槽的道理）。
     */
    private const val PEER_GROUP_HISTORY_HEADER =
        "【TA 参加的群聊记录】（下面这些群都是当前和用户私聊的这位联系人本人在的群，" +
            "每一条 TA 本来就看得到，你们双方都知道这些事。这些记录只是私聊的背景材料：" +
            "这次回复仍然只写这个私聊窗口，绝不要在私聊里生成任何群聊内容，" +
            "也不要替群里其他人说话，不要主动接群里别人说的话——除非用户提起。）"

    /**
     * Assemble the 「TA 参加的群聊记录」 block of one private window request: groups the peer
     * belongs to that carry messages, the most recently active [maxChats] of them, each with
     * its newest [perGroupLimit] messages in [formatHistory]'s line format. What was said in a
     * group both private parties heard — without it the peer cannot follow a reference to what
     * the group just said, nor play the two-faced side they showed there. [charBudget] caps
     * the whole block: groups pack most-recent-first, so an overflow drops the least-recent
     * whole groups, and one group alone exceeding what is left keeps only its newest lines
     * that fit (walked from the end — a plain `take` would keep the oldest). Blank when
     * [perGroupLimit] <= 0, the peer is in no group with messages, or this is a group window
     * (a group never carries private records its other members were not part of).
     *
     * [days]/[hours] cut the window first (the moments block's semantics): only messages
     * within that span of [WechatData.nowMillis] going back are imported — [days] < 0 keeps
     * every message. A group whose in-window messages are all gone drops out entirely.
     */
    fun peerGroupHistoryText(
        data: WechatData,
        chat: WxChat,
        perGroupLimit: Int,
        maxChats: Int,
        charBudget: Int,
        mediaTier: String? = null,
        days: Int = -1,
        hours: Int = 0,
        mediaFullCount: Int = HISTORY_FULL_MEDIA_COUNT,
    ): String {
        if (chat.type != WX_CHAT_SINGLE || perGroupLimit <= 0) return ""
        // 时间过滤先做（朋友圈同款语义）：窗口外的消息直接丢，整群窗口内没消息就整群不出。
        val cutoff = if (days < 0 || !wxTimeKnown(data.nowMillis)) Long.MIN_VALUE else data.nowMillis -
            (days.toLong() * 86_400_000L + hours.coerceIn(0, 23).toLong() * 3_600_000L)
        val groups = data.chats
            .filter { it.type == WX_CHAT_GROUP && chat.contactId in it.memberIds }
            .map { group -> group.copy(messages = group.messages.filter { it.createdAtMillis >= cutoff }) }
            .filter { it.messages.isNotEmpty() }
            .sortedByDescending { it.messages.last().createdAtMillis }
            .take(maxChats.coerceAtLeast(1))
        if (groups.isEmpty()) return ""
        val kept = mutableListOf<String>()
        var used = PEER_GROUP_HISTORY_HEADER.length
        for (group in groups) { // 活跃倒序：装不下时从尾部整群丢
            val block = "◆ 群聊「${group.groupName.ifBlank { "（未命名群）" }}」\n" +
                formatHistory(data, group, perGroupLimit, mediaTier, mediaFullCount = mediaFullCount)
            if (charBudget > 0 && used + block.length > charBudget) {
                if (kept.isNotEmpty()) break
                // 一个群就超了剩余预算：只留从尾部数装得下的最近几行。
                val lines = block.split('\n')
                var first = lines.size
                var size = used + lines.first().length
                for (i in lines.size - 1 downTo 1) {
                    if (size + 1 + lines[i].length > charBudget) break
                    size += 1 + lines[i].length
                    first = i
                }
                if (first >= lines.size) break
                // 群标头行（第 0 行）始终保留，正文行从尾部数装得下的最近几条。
                kept += (listOf(lines.first()) + lines.subList(first, lines.size)).joinToString("\n")
                break
            }
            kept += block
            used += block.length
        }
        if (kept.isEmpty()) return ""
        return PEER_GROUP_HISTORY_HEADER + "\n\n" + kept.joinToString("\n\n")
    }

    /**
     * 「群成员与用户的私聊记录」块的块头（各成员分节跟在后面，见
     * [groupMemberPrivateHistoryText]）。要点写死在块头而不进可编辑的槽位（同
     * [PEER_GROUP_HISTORY_HEADER] 的道理）：私聊只有当事双方知道，群里其他人并不知情——
     * 这是让模型不在群里复述私聊内容的关键约束。
     */
    private const val GROUP_MEMBER_PRIVATE_HEADER =
        "【群成员与用户的私聊记录】（下面这些是本群部分成员各自与用户的私聊。" +
            "每一段私聊只有 TA 本人和用户两个人知道，群里其他成员并不知道内容，" +
            "也不要把自己当成读过别人私聊的一方。这些记录只是本群窗口的背景材料：" +
            "这次回复仍然只写这个群聊窗口，不要在群里复述或主动接私聊里的话——除非用户先提起。）"

    /**
     * Assemble the 「群成员与用户的私聊记录」 block of one group window request: private
     * chats between the user and members of this group that carry messages, the most recently
     * active first, each with its newest [perChatLimit] messages in [formatHistory]'s line
     * format. Group members are mostly NPCs — without their private histories the group
     * cannot follow a reference to what one of them said to the user in private, nor keep
     * the two-sided knowledge straight ([GROUP_MEMBER_PRIVATE_HEADER] spells that out).
     * Blank when [perChatLimit] <= 0, this is not a group window, or no member has private
     * messages. [days]/[hours] cut the window first — only messages within that span of
     * [WechatData.nowMillis] going back are imported, [days] < 0 keeps everything, a chat
     * whose in-window messages are all gone drops out entirely.
     */
    fun groupMemberPrivateHistoryText(
        data: WechatData,
        chat: WxChat,
        perChatLimit: Int,
        mediaTier: String? = null,
        days: Int = -1,
        hours: Int = 0,
        mediaFullCount: Int = HISTORY_FULL_MEDIA_COUNT,
    ): String {
        if (chat.type != WX_CHAT_GROUP || perChatLimit <= 0) return ""
        // 时间过滤先做（与群聊记录块同款语义）：窗口外消息直接丢，整个私聊窗口内没消息就不出。
        val cutoff = if (days < 0 || !wxTimeKnown(data.nowMillis)) Long.MIN_VALUE else data.nowMillis -
            (days.toLong() * 86_400_000L + hours.coerceIn(0, 23).toLong() * 3_600_000L)
        val privates = data.chats
            // 群成员与用户的私聊（拍板 #9 群成员含附近的人）：正式私聊按 contactId、
            // 陌生人临时会话按 nearbyPersonId，都算成员私聊。
            .filter {
                it.type == WX_CHAT_SINGLE && (
                    it.contactId in chat.memberIds ||
                        (it.nearbyPersonId.isNotBlank() && it.nearbyPersonId in chat.memberIds)
                    )
            }
            .map { c -> c.copy(messages = c.messages.filter { it.createdAtMillis >= cutoff }) }
            .filter { it.messages.isNotEmpty() }
            .sortedByDescending { it.messages.last().createdAtMillis }
        if (privates.isEmpty()) return ""
        val blocks = privates.map { c ->
            val name = data.groupMember(c.contactId.ifBlank { c.nearbyPersonId })
                ?.let(::contactPromptName).orEmpty().ifBlank { "（未命名）" }
            "◆ 私聊「$name」\n" + formatHistory(data, c, perChatLimit, mediaTier, mediaFullCount = mediaFullCount)
        }
        return GROUP_MEMBER_PRIVATE_HEADER + "\n\n" + blocks.joinToString("\n\n")
    }

    /**
     * 朋友圈请求注入的聊天记录块（【聊天记录】）：所有有消息的窗口（私聊 + 群聊）各一节。
     * 先按时间过滤——只留距 [nowMillis] 往回 [days] 天 [hours] 小时以内的消息（[days] < 0 =
     * 不限时间）——再按 [maxPerChat] 每窗口截断，留最新的。行格式与聊天回复的历史一致，
     * 标头写法与正文注入的各窗口分节相同。范围内一条消息都没有就返回空串：请求里不带
     * 这一块。
     */
    fun momentsChatHistoryText(
        data: WechatData,
        nowMillis: Long,
        days: Int,
        hours: Int,
        maxPerChat: Int,
        mediaTier: String? = null,
        mediaFullCount: Int = HISTORY_FULL_MEDIA_COUNT,
    ): String {
        if (maxPerChat <= 0) return ""
        val clocked = wxTimeKnown(nowMillis)
        val earliest = if (days < 0 || !clocked) Long.MIN_VALUE else {
            nowMillis - (days * 24L + hours) * 60L * 60L * 1000L
        }
        val upper = if (clocked) nowMillis else Long.MAX_VALUE
        val blocks = data.chats.mapNotNull { chat ->
            val inWindow = chat.messages.filter { it.createdAtMillis in earliest..upper }
            if (inWindow.isEmpty()) return@mapNotNull null
            val shown = inWindow.takeLast(maxPerChat.coerceAtLeast(1))
            val name = data.chatPromptName(chat)
            val head = when (chat.type) {
                WX_CHAT_GROUP -> "◆ 群聊「${name.ifBlank { "（未命名群）" }}」"
                else -> "◆ 与「${name.ifBlank { "?" }}」的私聊"
            }
            head + "\n" + formatHistory(data, chat.copy(messages = shown), shown.size, mediaTier, mediaFullCount = mediaFullCount)
        }
        if (blocks.isEmpty()) return ""
        return "【聊天记录】（按窗口分节，每行一条，格式：[yyyy-MM-dd HH:mm] [消息类型]昵称: 内容；" +
            "这是朋友圈动态之外、各窗口里最近说过的话，供了解近况）\n\n" + blocks.joinToString("\n\n")
    }

    /**
     * Format the window history in the reply format the prompts ask for, so the model reads the
     * conversation exactly like its own output:
     * `[yyyy-MM-dd HH:mm] [类型]昵称: 内容`. Red packet / transfer / location / quote lines carry the
     * same `|-separated` payload; pictures and videos carry their Chinese summary and — for
     * the newest few — their whole prompt, the older ones a short head of it
     * ([mediaHistoryText]); system notices read `（系统提示）内容`. The same line format is
     * used for single and group chats.
     */
    fun formatHistory(
        data: WechatData,
        chat: WxChat,
        limit: Int,
        mediaTier: String? = null,
        shortTime: Boolean = false,
        mediaFullCount: Int = HISTORY_FULL_MEDIA_COUNT,
        /** 对端（[chat.contactId]）的显示名：临时会话的联系人不在名册里，由调用方给出（nearbyHistoryText）。 */
        peerName: String? = null,
    ): String {
        val messages = chat.messages.takeLast(limit.coerceAtLeast(1))
        val myName = data.userInfo.nickname.ifBlank { "User" }
        // The newest few pictures / videos keep their whole prompt, the older ones a head of it.
        // 0 = 不处理，全部全文进请求（[WechatSettings.mediaPromptFullCount]）。
        val full = messages.indices.filter { messages[it].type == WX_MSG_IMAGE || messages[it].type == WX_MSG_VIDEO }
            .takeLast(if (mediaFullCount <= 0) messages.size else mediaFullCount).toSet()
        return messages.mapIndexed { index, msg ->
            val stamp = historyStamp(msg.createdAtMillis, shortTime)
            if (msg.type == WX_MSG_SYSTEM) return@mapIndexed "${stamp}（系统提示）${msg.text}"
            // The nickname resolves by id, so a senderName stored under an older remark still
            // shows as the one identity; the stored name only serves unlisted group senders.
            // Temporary (nearby) chats have no contact record: the peer's name comes from
            // [peerName] (same order as WechatReplyAssembler.messagesFromLines).
            fun senderDisplay(senderId: String, stored: String): String =
                data.contact(senderId)?.let(::contactPromptName)
                    ?: if (senderId == chat.contactId && peerName != null) peerName else stored.ifBlank { senderId }
            // 红包 / 转账领取人：联系人名册 → 对端名（临时会话）→ null（落回领取时存的名字）。
            fun claimantName(id: String): String? =
                data.contact(id)?.let(::contactPromptName)
                    ?: if (id == chat.contactId && peerName != null) peerName else null
            val name = when {
                msg.senderId == WX_ME -> myName
                else -> senderDisplay(msg.senderId, msg.senderName)
            }
            fun payload(vararg fields: String?) =
                fields.mapNotNull { it?.takeIf { field -> field.isNotBlank() } }.joinToString("|")
            val amount = msg.amount.takeIf { it.isNotBlank() }?.let { "${it}元" }
            val body = when (msg.type) {
                WX_MSG_IMAGE, WX_MSG_VIDEO -> mediaPlaceholder(msg, index in full, mediaTier)
                // 红包 / 转账把领取状态带上：模型据此做后续反应（谢谢老板、吐槽手气），也
                // 据此知道哪条还没领（可写 [领取红包] / [收转账] / [退转账] 动作行）。群聊
                // 拼手气的预分配份额只在这里给模型看，页面不显示；已抢的按人带金额。
                WX_MSG_REDPACKET -> payload(
                    amount,
                    msg.note,
                    moneyStateText(msg, ::claimantName, myName),
                )
                WX_MSG_TRANSFER -> payload(msg.targetName, amount, msg.note, moneyStateText(msg, ::claimantName, myName))
                WX_MSG_LOCATION -> payload(msg.targetName, msg.note)
                WX_MSG_QUOTE -> {
                    val quoteName = when {
                        msg.quoteSenderId == WX_ME -> myName
                        msg.quoteSenderId.isNotBlank() -> senderDisplay(msg.quoteSenderId, msg.quoteSenderName.ifBlank { "?" })
                        else -> msg.quoteSenderName.ifBlank { "?" }
                    }
                    payload("$quoteName: ${msg.quoteText}", msg.text)
                }
                else ->
                    // The spoken words with the thought withheld behind them, in the very
                    // notation the prompts teach: the model reads its own 口是心非 back.
                    // Text and voice messages carry a thought — no other kind ever does.
                    if ((msg.type == WX_MSG_TEXT || msg.type == WX_MSG_VOICE) && msg.inner.isNotBlank()) {
                        "${msg.text}[内心]${msg.inner}"
                    } else {
                        msg.text
                    }
            }
            "$stamp${historyTypeTag(msg)}$name: $body"
        }.joinToString("\n")
    }

    /**
     * 历史行里红包 / 转账的领取状态段（[formatHistory] 的 payload 尾段，只给模型看）：
     * 整额红包按发送人区分（{{user}} 发的「待领取 / 已领取」，自己发的「还没点开 / 已领取」）；
     * 拼手气红包（不限发送人）带上预分配份额与已抢明细——模型据此写谁抢到了、抢到多少钱、
     * {{user}} 没抢到时怎么调侃；转账标注已收款/已退还/待收款，联系人转给别人的与「我」
     * 无关，不标状态。
     */
    private fun moneyStateText(msg: WxMessage, contactName: (String) -> String?, myName: String): String = when (msg.type) {
        WX_MSG_TRANSFER -> when {
            msg.senderId != WX_ME && msg.targetName.isNotBlank() && msg.targetName != myName -> ""
            msg.actionState == WX_ACTION_ACCEPTED -> "已收款"
            msg.actionState == WX_ACTION_RETURNED -> "已退还"
            else -> "待收款"
        }
        WX_MSG_REDPACKET -> when {
            msg.shares.isEmpty() -> when {
                msg.senderId == WX_ME -> if (msg.actionState == WX_ACTION_CLAIMED) "已领取" else "待领取"
                msg.actionState == WX_ACTION_CLAIMED -> "${myName}已领取"
                else -> "${myName}还没点开"
            }
            else -> buildString {
                append("拼手气红包，份额已随机拆好（按抢的先后依次对应）：")
                append(msg.shares.joinToString("、") { WechatWalletOps.amountText(it) })
                if (msg.claims.isEmpty()) {
                    append("；还没人抢")
                } else {
                    append("；已抢：")
                    append(msg.claims.joinToString("、") { claim ->
                        val name = claim.contactId.takeIf { it.isNotBlank() }?.let { id ->
                            if (id == WX_ME) myName else contactName(id)
                        } ?: claim.name
                        "$name ${WechatWalletOps.amountText(claim.cents)}元"
                    })
                    if (msg.claims.size >= msg.shares.size) {
                        append("，已抢完")
                        if (msg.claims.none { it.contactId == WX_ME }) append("，${myName}没抢到")
                    } else {
                        append("；还剩 ${msg.shares.size - msg.claims.size} 份")
                    }
                }
            }
        }
        else -> ""
    }

    // ----------------------------------------------------------------------
    // 预设模式（presetMode）的请求合成，见 docs/WECHAT_PRESET_MODE_DESIGN.md：
    // 微信材料合成进正文同款 PromptBuildRequest，由 DefaultPromptEngine 渲染预设条目。
    // ----------------------------------------------------------------------

    /**
     * 「世界里的微信」一句（2026-12-25）：微信请求的人设 / 世界观由预设或世界书自带，模型只知道
     * 「你在微信上私聊」，修仙 / 古代世界观里容易疑惑微信是什么。一句话定向，不占 token；
     * 普通模式、预设模式、临时会话三种请求的提示词开头都带它。
     */
    internal const val WECHAT_WORLD_LINE =
        "【世界里的微信】这个世界里通行一款叫「微信」的通讯软件，角色按世界观的身份与习惯使用它；" +
            "下面的微信格式要求照常适用。"

    /**
     * 预设模式的优先级声明，随格式尾注一起垫底：预设里强势的输出条目可能与微信格式
     * 冲突，模型动笔前读到的最后一句以此为准。
     */
    internal const val PRESET_MODE_PRIORITY =
        "输出格式以上面的微信格式规范为准：回复先输出 <CurrentDateTime>yyyy-MM-dd HH:mm</CurrentDateTime> 时间标签" +
            "（预设要求先思考的，思考块放在时间标签之前），然后是 <wechat …> 块，以单独一行 </wechat> 结束；" +
            "预设要求的外层包裹标签（如 <game>…</game>）可以保留，里面必须是时间标签和完整的 <wechat> 块；" +
            "预设里与它冲突的输出要求（小说体、正文排版、结尾方式、替用户收尾总结）一律忽略。"

    /**
     * 预设模式的历史楼层：把窗口消息切成轮——连续的「我」消息合成一个 user 楼层（行格式与
     * 【聊天记录】一致），连续的对方消息合成一个 assistant 楼层，内容是当年回复的原样形状
     * （时间标签 + <wechat> 块 + 短时间戳行 + 收尾），让预设的 depth 注入相对真实的历史楼层
     * 落位，模型读到「自己之前就这么回的」。[chat] 的消息应事先剔除待回复的最新消息并按
     * [maxMessages] 截尾（与旧路径的 historyMessageLimit 同口径）。
     */
    fun presetModeFloors(
        data: WechatData,
        chat: WxChat,
        maxMessages: Int,
        mediaTier: String? = null,
        mediaFullCount: Int = HISTORY_FULL_MEDIA_COUNT,
    ): List<ChatMessage> {
        val messages = chat.messages.takeLast(maxMessages.coerceAtLeast(1))
        if (messages.isEmpty()) return emptyList()
        val myName = data.userInfo.nickname.ifBlank { "User" }
        val chatName = data.chatPromptName(chat)
        val chatType = if (chat.type == WX_CHAT_GROUP) "群聊" else "私聊"
        val out = mutableListOf<ChatMessage>()
        var i = 0
        while (i < messages.size) {
            val mine = messages[i].senderId == WX_ME
            var j = i + 1
            while (j < messages.size && (messages[j].senderId == WX_ME) == mine) j++
            val run = messages.subList(i, j)
            val last = run.last()
            val stamp = if (last.createdAtMillis != 0L) {
                "<CurrentDateTime>" + wxFmt(last.createdAtMillis, "u-MM-dd HH:mm") + "</CurrentDateTime>"
            } else {
                ""
            }
            val dateAttr = if (last.createdAtMillis != 0L) {
                wxFmt(last.createdAtMillis, "u-MM-dd")
            } else {
                ""
            }
            out += if (mine) {
                ChatMessage(
                    id = "wxp-u-$i",
                    role = MessageRole.User,
                    name = myName,
                    content = formatHistory(data, chat.copy(messages = run), run.size, mediaTier, mediaFullCount = mediaFullCount),
                    createdAtMillis = last.createdAtMillis,
                )
            } else {
                val body = formatHistory(
                    data, chat.copy(messages = run), run.size, mediaTier,
                    shortTime = true, mediaFullCount = mediaFullCount,
                )
                val lines = listOf(stamp, """<wechat date="$dateAttr" chatType="$chatType" chatName="$chatName">""", body, "</wechat>")
                ChatMessage(
                    id = "wxp-a-$i",
                    role = MessageRole.Assistant,
                    name = chatName,
                    content = lines.filter { it.isNotBlank() }.joinToString("\n"),
                    createdAtMillis = last.createdAtMillis,
                )
            }
            i = j
        }
        return out
    }

    /**
     * 预设模式的「世界设定」楼层（世界书剥离文字的楼层壳，设计 §7）：内容 = [worldText]
     * （[WechatComms.buildWorldText] 的剥脚本结果）。排在头部楼层最前、背景块之前。
     */
    fun presetModeWorldFloor(worldText: String): ChatMessage = ChatMessage(
        id = "wxp-world",
        role = MessageRole.System,
        name = "",
        content = "【世界设定】\n$worldText",
        createdAtMillis = 0L,
    )

    /**
     * 预设模式的历史头部楼层（调用方垫在第一条历史楼层之前，floors 为空时不插）：
     *  - 剧情楼层（[storyText] 非空才有，材料 fix 2026-12-27）：【最近剧情】垫在最前，
     *    排在世界书楼层之前；
     *  - 世界书楼层（[worldText] 非空才有，「去除条目内的脚本」开关开着时）：剥好脚本的
     *    世界书文字，排在背景块之前；
     *  - 背景块楼层（有内容才有）：私聊窗口的「TA 参加的群聊记录」
     *    （[peerGroupHistoryText]）、群聊窗口的「群成员与用户的私聊记录」
     *    （[groupMemberPrivateHistoryText]）——它们是背景材料，不是聊天记录本体；
     *  - 说明行楼层（[withHistoryHead] = true 才有）：标注下面这个节点开始是微信聊天记录、
     *    方向从旧到新、每行怎么读、<wechat> 块是当时回复的原样。背景材料和「历史从这开始」
     *    的标注分开各占一个节点，历史开头有明确的边界。
     */
    /**
     * 预设模式里额外背景楼层（活动 / 互动）的插入位：有 [wxp-bg] 背景块时插在它之后，
     * 否则插在「历史从这开始」说明行 [wxp-head] **之前**——不能落到说明行与第一条历史
     * 之间，破坏历史边界（2026-12-26 复核）。
     */
    fun presetBackgroundInsertAt(baseFloors: List<ChatMessage>): Int {
        val bg = baseFloors.indexOfFirst { it.id == "wxp-bg" }
        if (bg >= 0) return bg + 1
        val head = baseFloors.indexOfFirst { it.id == "wxp-head" }
        return if (head >= 0) head else baseFloors.size
    }

    fun presetModeHeaderFloors(
        data: WechatData,
        chat: WxChat,
        peerGroupText: String,
        memberPrivateText: String = "",
        /** 世界书剥离文字（[WechatComms.buildWorldText]）；空 = 不垫世界书楼层（开关关）。 */
        worldText: String = "",
        /** 【最近剧情】文本（材料 fix 2026-12-27，[WechatComms.buildStoryContext] 出）；空 = 不垫。 */
        storyText: String = "",
        /** 是否插「历史从这开始」说明行（[wxp-head]）；历史为空时调用方传 false。 */
        withHistoryHead: Boolean = true,
    ): List<ChatMessage> {
        val out = mutableListOf<ChatMessage>()
        if (storyText.isNotBlank()) {
            out += ChatMessage(
                id = "wxp-story",
                role = MessageRole.System,
                name = "",
                content = "【最近剧情】\n$storyText",
                createdAtMillis = 0L,
            )
        }
        if (worldText.isNotBlank()) {
            out += presetModeWorldFloor(worldText)
        }
        val background = listOf(peerGroupText, memberPrivateText).filter { it.isNotBlank() }.joinToString("\n\n")
        if (background.isNotBlank()) {
            out += ChatMessage(id = "wxp-bg", role = MessageRole.System, name = "", content = background, createdAtMillis = 0L)
        }
        if (!withHistoryHead) return out
        val chatName = data.chatPromptName(chat)
        val label = buildString {
            append(
                if (chat.type == WX_CHAT_GROUP) {
                    "【聊天记录】以下是微信群聊「$chatName」的聊天记录，按时间从旧到新；"
                } else {
                    "【聊天记录】以下是「$chatName」与${data.userInfo.nickname.ifBlank { "用户" }}的微信私聊记录，按时间从旧到新；"
                },
            )
            append("每行格式为 [HH:mm] [消息类型]发送人: 内容，其中 <wechat> 块是你当时回复的原样。")
        }
        out += ChatMessage(id = "wxp-head", role = MessageRole.System, name = "", content = label, createdAtMillis = 0L)
        return out
    }

    /** 预设模式的合成卡：卡名由调用方解析（联系人挂卡名 → 正文卡名 → 窗口名），人设进 description，剧情背景进 scenario。 */
    fun presetModeCharacter(name: String, personaText: String, scenario: String): CharacterCard = CharacterCard(
        id = "wechat-preset-mode",
        name = name.ifBlank { "Assistant" },
        description = personaText,
        scenario = scenario,
    )

    /** 预设模式的合成 persona：`{{user}}`/`{{persona}}` 的来源，即「我」页这份微信自己的身份。 */
    fun presetModePersona(nickname: String, description: String): Persona = Persona(
        id = "wechat-preset-mode",
        name = nickname.ifBlank { "User" },
        description = description,
    )

    /**
     * 预设模式的通话回复尾注（[presetModeTail] 的通话变体）：规则槽文本照用，通话规则
     * 追加在格式尾注之后，优先级声明仍在最后压轴（外层包裹标签的兼容写法在这里，别丢）。
     * [topicCards] = 话题卡开着（追加话题卡规则，与 CALL 槽位并列）；[hasActHistory] =
     * 历史里有动作消息（追加动作说明）；[xrayOn] = 透视开关开着（常开）
     * ——全部是代码侧常量，不进槽位。
     * [locationSection] / [activitySection]（材料 fix 2026-12-27，与 [presetModeTail] 同款）：
     * 窗口位置声明段 / 活动群【活动信息】段，垫在优先级声明之后，活动在前位置在后。
     */
    fun presetModeCallTail(
        settings: WechatSettings,
        chat: WxChat,
        vars: Map<String, String>,
        worldBookImageRules: Boolean = false,
        /** 通话回复重试时的纠正说明：插在通话规则之后、优先级声明之前。 */
        retryNote: String = "",
        topicCards: Boolean = false,
        hasActHistory: Boolean = false,
        xrayOn: Boolean = false,
        /** 陌生人的视频通话框架（临时会话轮）：插在 SINGLE 槽文本之后、通话规则之前。 */
        headNote: String = "",
        /** 窗口位置声明段（同 [presetModeTail]）：垫在优先级声明之后、整条尾注的最末。 */
        locationSection: String = "",
        /** 活动群【活动信息】段（同 [presetModeTail]）：位置声明之前。 */
        activitySection: String = "",
    ): String =
        WECHAT_WORLD_LINE + "\n\n" +
            expandMacros(
            settings.promptText(
                if (chat.type == WX_CHAT_GROUP) WechatPromptSlot.GROUP else WechatPromptSlot.SINGLE,
                worldBookImageRules,
            ),
            vars,
        ) +
            (if (headNote.isBlank()) "" else "\n\n" + headNote) + "\n\n" + chatCallReminder(settings, vars) +
            (if (hasActHistory) "\n\n" + expandMacros(CALL_ACT_NOTE, vars) else "") +
            (if (topicCards) "\n\n" + expandMacros(TOPIC_CARDS_RULE, vars) else "") +
            (if (xrayOn) "\n\n" + expandMacros(CALL_XRAY_RULE, vars) else "") +
            (if (retryNote.isBlank()) "" else "\n\n" + retryNote) +
            "\n\n" + PRESET_MODE_PRIORITY +
            (if (activitySection.isBlank()) "" else "\n\n" + activitySection) +
            (if (locationSection.isBlank()) "" else "\n\n" + locationSection)

    /**
     * 预设模式的格式尾注：单聊 / 群聊规则槽文本（用户预设照用，宏照展开）+ 优先级声明。
     * 调用方把它作为请求最后一条 system——预设带 assistant 预填时插在预填之前。
     * [locationSection]（2026-12-25）：窗口的位置声明段（单聊 [WechatLocationPrompt.singleChatTailSection] /
     * 群聊 [WechatLocationPrompt.groupChatTailSection]），垫在优先级声明之后、整条尾注的最末；没地图传空。
     * 群聊两者（活动段 + 位置段）会同时出现，顺序是 活动信息 → 位置声明。
     */
    fun presetModeTail(
        settings: WechatSettings,
        chat: WxChat,
        vars: Map<String, String>,
        worldBookImageRules: Boolean = false,
        callHistoryNote: String = "",
        locationSection: String = "",
        /** 活动群的【活动信息】段（拍板 #10，恒注）：垫在优先级声明之后（位置声明是单聊专有，两者不重叠）。 */
        activitySection: String = "",
        /** 【此刻心情】段（2026-12-27，聊天即时心情）：垫在优先级声明之前，后跟回报协议。 */
        moodText: String = "",
    ): String =
        WECHAT_WORLD_LINE + "\n\n" +
            expandMacros(
            settings.promptText(
                if (chat.type == WX_CHAT_GROUP) WechatPromptSlot.GROUP else WechatPromptSlot.SINGLE,
                worldBookImageRules,
            ),
            vars,
        ) + "\n\n" +
            (if (callHistoryNote.isBlank()) "" else callHistoryNote + "\n\n") +
            (if (moodText.isBlank()) "" else "【此刻心情】\n$moodText\n\n") +
            MOOD_REPORT_RULE + "\n\n" +
            PRESET_MODE_PRIORITY +
            (if (activitySection.isBlank()) "" else "\n\n" + activitySection) +
            (if (locationSection.isBlank()) "" else "\n\n" + locationSection)

    /**
     * 预设模式 AI 代发的尾注：代发规则槽文本（用户预设照用，宏照展开）+ 代发优先级声明
     * （压住预设的回复格式条目：代发只写「我」的消息行，不写时间标签与 <wechat> 块）+
     * 零钱（红包 / 转账规则引用它；旧路径在【基本信息】里带，这里跟在声明里）。
     */
    fun presetModeProxyTail(
        settings: WechatSettings,
        chat: WxChat,
        vars: Map<String, String>,
        balance: String,
    ): String =
        expandMacros(settings.promptText(WechatPromptSlot.PROXY_SEND), vars) + "\n\n" +
            "输出格式以上面的代发规则为准：只输出「[消息类型]我: 内容」的消息行，不写 <CurrentDateTime> " +
            "时间标签、不写 <wechat> 块、不替对方写消息；预设要求先思考的，思考块放在消息行之前；" +
            "预设里与代发规则冲突的输出要求（回复格式、正文包裹、选项、变量更新等）一律忽略。" +
            "当前零钱：$balance。"

    /**
     * 尾注落位：追加到 [messages] 末尾；末尾本来就是 assistant（预设的 assistant_prefill）
     * 时插在它前面，保持预填压轴。
     */
    fun withPresetModeTail(messages: List<PromptMessage>, tail: String): List<PromptMessage> {
        val out = messages.toMutableList()
        val insertAt = if (out.lastOrNull()?.role == MessageRole.Assistant) out.size - 1 else out.size
        out.add(insertAt, PromptMessage(role = MessageRole.System, content = tail))
        return out
    }

    /** 首条落位：[head] 插在 index 0（模块任务破限路径的首条，设计 §6.4）。 */
    fun withPresetModeHead(messages: List<PromptMessage>, head: String): List<PromptMessage> =
        listOf(PromptMessage(role = MessageRole.System, content = head)) + messages

    /**
     * 预设模式的预设原文 → GenerationPreset：请求时现解析（原文存设置里，不进正文预设库、
     * 不动正文选择）。坏 JSON / 没导入返回 null，调用方报「预设读不出」。
     */
    fun parseImportedPreset(presetName: String, presetJson: String, providerType: String): GenerationPreset? {
        val text = presetJson.trim()
        if (text.isEmpty()) return null
        return runCatching {
            app.tellev.core.storage.codec.PresetCodec.parsePreset(
                java.nio.file.Paths.get(presetName.ifBlank { "wechat-import" }),
                presetJsonFormat.parseToJsonElement(text).jsonObject,
                app.tellev.core.model.PresetCategory.OpenAi,
                providerType,
            )
        }.getOrNull()
    }

    private val presetJsonFormat = Json { ignoreUnknownKeys = true }

    /** 强力破限模式条目开关页的一行：按预设顺序的条目与当前启用状态。 */
    data class PresetPromptEntry(val identifier: String, val name: String, val enabled: Boolean)

    /**
     * 预设副本里参与请求组装的条目（按 prompt_order 顺序，含停用的）。未排进
     * prompt_order 的（prompts_unused）引擎不会用到，不列。
     */
    fun presetPromptEntries(presetJsonText: String): List<PresetPromptEntry> {
        val text = presetJsonText.trim()
        if (text.isEmpty()) return emptyList()
        val preset = runCatching {
            app.tellev.core.storage.codec.PresetCodec.parsePreset(
                java.nio.file.Paths.get("wechat-preset"),
                presetJsonFormat.parseToJsonElement(text).jsonObject,
                app.tellev.core.model.PresetCategory.OpenAi,
                "",
            )
        }.getOrNull() ?: return emptyList()
        return preset.prompts.map {
            PresetPromptEntry(it.identifier, it.name.ifBlank { it.identifier }, it.enabled)
        }
    }

    /**
     * 切换预设副本里一个条目的启用开关，返回改写后的 JSON 文本；坏 JSON / 找不到条目返回
     * null。只改 prompts[].enabled 与引擎实际读取的 prompt_order 分组里对应项的 enabled
     * （与 PresetCodec.applyPromptOrder 同一选择规则：character_id 100001 组，没有则最后一组），
     * 其余字段原样保留。
     */
    fun togglePresetPrompt(presetJsonText: String, identifier: String, enabled: Boolean): String? {
        val root = runCatching {
            presetJsonFormat.parseToJsonElement(presetJsonText.trim())
        }.getOrNull() as? JsonObject ?: return null
        val prompts = root["prompts"] as? JsonArray ?: return null
        var found = false
        val updatedPrompts = JsonArray(prompts.map { element ->
            val obj = element as? JsonObject ?: return@map element
            if ((obj["identifier"] as? JsonPrimitive)?.content == identifier) {
                found = true
                JsonObject(obj.toMutableMap().apply { put("enabled", JsonPrimitive(enabled)) })
            } else element
        })
        if (!found) return null
        val merged = root.toMutableMap().apply { put("prompts", updatedPrompts) }
        val groups = root["prompt_order"] as? JsonArray
        if (groups != null) {
            val targetIndex = groups.indexOfFirst { group ->
                val obj = group as? JsonObject ?: return@indexOfFirst false
                (obj["character_id"] as? JsonPrimitive)?.content?.toIntOrNull() == 100001
            }.takeIf { it >= 0 } ?: groups.indexOfLast { it is JsonObject }
            if (targetIndex >= 0) {
                val group = groups[targetIndex] as JsonObject
                val order = group["order"] as? JsonArray
                if (order != null) {
                    val updatedOrder = JsonArray(order.map { element ->
                        val obj = element as? JsonObject ?: return@map element
                        if ((obj["identifier"] as? JsonPrimitive)?.content == identifier) {
                            JsonObject(obj.toMutableMap().apply { put("enabled", JsonPrimitive(enabled)) })
                        } else element
                    })
                    val updatedGroup = JsonObject(group.toMutableMap().apply { put("order", updatedOrder) })
                    merged["prompt_order"] = JsonArray(groups.mapIndexed { index, g ->
                        if (index == targetIndex) updatedGroup else g
                    })
                }
            }
        }
        return JsonObject(merged).toString()
    }

    /**
     * 重新选择同一个预设时保留微信侧已调好的条目开关：按 identifier 沿用 [oldJsonText]
     * 的 enabled 状态；新预设里没有的条目忽略，新出现的条目用新预设自带的状态。
     */
    fun carryOverPresetToggles(newJsonText: String, oldJsonText: String): String {
        val oldStates = presetPromptEntries(oldJsonText).associate { it.identifier to it.enabled }
        if (oldStates.isEmpty()) return newJsonText
        val newIds = presetPromptEntries(newJsonText).mapTo(mutableSetOf()) { it.identifier }
        var out = newJsonText
        for ((identifier, enabled) in oldStates) {
            if (identifier in newIds) out = togglePresetPrompt(out, identifier, enabled) ?: out
        }
        return out
    }

    // ----------------------------------------------------------------------
    // Story context (recent floors of the owning session)
    // ----------------------------------------------------------------------

    /**
     * The filter tags as the user wrote them, one per comma (either width), blanks dropped. A
     * tag keeps its brackets — `<content>`, `[content]`, `【正文】`: the bracket style is the
     * user's choice, made by typing the tag the way it appears in the story.
     */
    fun parseStoryFilterTags(raw: String): List<String> =
        raw.split(',', '，').map { it.trim() }.filter { it.isNotBlank() }.distinct()

    /** Opening / closing bracket pairs a tag can be written with. */
    private val STORY_TAG_BRACKETS = listOf('<' to '>', '[' to ']', '【' to '】', '{' to '}', '（' to '）')

    /**
     * The part of one story floor the phone requests keep. Floors run to many thousand
     * characters, most of it things like variable updates or analysis wrapped in tags; [tags]
     * are those tags as typed.
     *  - [WX_STORY_FILTER_INSIDE]: only what they wrap, in order of appearance — a floor with
     *    none of them is left out entirely, and an empty [tags] list keeps nothing;
     *  - [WX_STORY_FILTER_OUTSIDE]: everything but those tags and what they wrap — a floor that
     *    is nothing but them is left out entirely, and an empty [tags] list removes nothing;
     *  - [WX_STORY_FILTER_ALL]: the floor as it is.
     */
    fun filterStoryFloor(text: String, mode: String, tags: List<String>): String {
        if (mode == WX_STORY_FILTER_ALL) return text
        // Group 1 is the wrapped text; the whole match is the tag pair including what they wrap.
        // The same span can match twice (a bare `content` and a typed `<content>` are both kept),
        // so "keep only" would repeat it — duplicates of a range collapse.
        val found = tags.flatMap { tag -> storyTagPatterns(tag).flatMap { it.findAll(text) } }.sortedBy { it.range.first }
        val wrapped = found.mapNotNull { it.groups[1] }.map { it.range }.distinct()
        if (wrapped.isEmpty()) return if (mode == WX_STORY_FILTER_INSIDE) "" else text
        return when (mode) {
            WX_STORY_FILTER_INSIDE -> wrapped.joinToString("\n") { text.substring(it.first, it.last + 1) }
            WX_STORY_FILTER_OUTSIDE -> buildString {
                var cursor = 0
                for (match in found) {
                    val block = match.range
                    if (block.first > cursor) append(text, cursor, block.first)
                    // A block that had the floor to itself on its line takes its line break along,
                    // so removing it does not leave a blank line behind.
                    var next = block.last + 1
                    if (block.first > 0 && text[block.first - 1] == '\n' && next < text.length && text[next] == '\n') next++
                    cursor = maxOf(cursor, next)
                }
                append(text, cursor, text.length)
            }.replace(Regex("""\n{3,}"""), "\n\n").trim()
            else -> text
        }
    }

    /**
     * The closed tags one floor carries, written the way the filter page stores them
     * (`<content>`, `[img]`, `【正文】`), in order of first opening. Floors nest — a whole
     * floor can sit inside one outer tag (`<dream_plot>` wrapping everything) — so tags are
     * not paired up by one consuming regex: opening and closing tokens are balanced per name,
     * and a tag is listed once its depth returns to zero. Tags inside it list as well, the
     * outer one hiding nothing. Only closed tags count — the filter keeps what they wrap, and
     * an unclosed tag wraps to the end of the floor without a visible span to pick. Angle
     * tags pair without case and dedup without case (the filter matches that way), so
     * `<Content>` and `<CONTENT>` list once; the attributes form (`<content class="x">`)
     * lists as `<content>`. A closing tag with nothing open is ignored.
     */
    fun scanClosedStoryTags(text: String): List<String> {
        data class Hit(val pos: Int, val written: String, val key: String)

        val hits = mutableListOf<Hit>()
        for ((open, close) in STORY_TAG_BRACKETS) {
            val o = Regex.escape(open.toString())
            val c = Regex.escape(close.toString())
            val angle = open == '<'
            val nameClass = if (angle) """[A-Za-z_][\w:.-]*""" else """[^<>\[\]【】{}（）\s]+"""
            val options = if (angle) setOf(RegexOption.IGNORE_CASE) else emptySet()
            val openPattern = if (angle) Regex("<($nameClass)(?:\\s[^<>]*)?>", options) else Regex("$o($nameClass)$c", options)
            val closePattern = if (angle) Regex("</($nameClass)\\s*>", options) else Regex("$o/($nameClass)$c", options)
            // Openings and closings merged in text order, then balanced per name.
            val tokens = buildList {
                openPattern.findAll(text).forEach { add(Triple(it.range.first, it.groupValues[1], false)) }
                closePattern.findAll(text).forEach { add(Triple(it.range.first, it.groupValues[1], true)) }
            }.sortedBy { it.first }
            val depth = mutableMapOf<String, Int>()
            val pending = mutableMapOf<String, Hit>()
            for ((pos, name, isClose) in tokens) {
                val key = if (angle) name.lowercase() else name
                val written = if (angle) "<$name>" else "$open$name$close"
                if (isClose) {
                    val d = (depth[key] ?: 0) - 1
                    if (d < 0) continue // nothing open under this name: stray closing tag
                    depth[key] = d
                    if (d == 0) {
                        pending[key]?.let { hits += it }
                        pending.remove(key)
                    }
                } else {
                    depth[key] = (depth[key] ?: 0) + 1
                    if (depth[key] == 1) pending[key] = Hit(pos, written, key)
                }
            }
        }
        val seen = mutableSetOf<String>()
        return hits.sortedBy { it.pos }.mapNotNull { hit -> if (seen.add(hit.key)) hit.written else null }
    }

    /**
     * Patterns of one tag as typed. Written with brackets it matches that style only, and the
     * closing tag is the same brackets around a slash (`[content]` is closed by `[/content]`).
     * A bare name (`content`) matches the angle-bracket and the square-bracket style alike.
     * An angle tag typed with attributes (`<content class="x">`) is the tag `content`.
     */
    private fun storyTagPatterns(tag: String): List<Regex> {
        val pair = STORY_TAG_BRACKETS.firstOrNull { (open, close) ->
            tag.length >= 2 && tag.startsWith(open) && tag.endsWith(close)
        }
        return when (pair) {
            null -> listOf('<' to '>', '[' to ']').map { (open, close) -> storyTagPattern(open, tag, close) }
            else -> {
                val inner = tag.substring(1, tag.length - 1).trim()
                val name = if (pair.first == '<') inner.split(Regex("""\s+"""), limit = 2).first() else inner
                listOf(storyTagPattern(pair.first, name, pair.second))
            }
        }
    }

    /**
     * One tag and what it wraps. Group 1 is the wrapped text. After the name comes the closing
     * bracket directly, or whitespace and attributes (`<content class="x">`) — so `<content>`
     * does not also match a longer name like `<content_note>`. An opening tag that is never
     * closed runs to the end of the floor.
     */
    private fun storyTagPattern(open: Char, name: String, close: Char): Regex {
        val o = Regex.escape(open.toString())
        val c = Regex.escape(close.toString())
        val n = Regex.escape(name)
        return Regex(
            """$o$n(?:\s[^$c]*)?$c([\s\S]*?)(?:$o\s*/\s*$n\s*$c|\z)""",
            RegexOption.IGNORE_CASE,
        )
    }

    /**
     * The story lines of a request, oldest first: the last [floors] non-system messages that
     * still have text after filtering, each one `名字: 内容`. Whether a floor is carried is
     * decided by the filter alone — a floor without a time tag is story like any other; the
     * phone places it by whatever the request still knows. The greeting (the session's first
     * real floor) is exempt: when the window covers it, it rides along whole whatever the
     * filter would do to it; outside the window it is not added back. The story's own WeChat
     * blocks never enter — the phone's chat records hold what they said.
     */
    fun storyLines(messages: List<ChatMessage>, floors: Int, mode: String, tags: List<String>): List<String> {
        val greetingIndex = messages.indexOfFirst { it.role != MessageRole.System && it.content.isNotBlank() }
        return messages
            .withIndex()
            .filter { it.value.role != MessageRole.System && it.value.content.isNotBlank() }
            .takeLast(floors.coerceIn(0, 50))
            .mapNotNull { (index, msg) ->
                // The story's own WeChat blocks are in the phone's chat records already.
                val stripped = WechatReplyParser.stripWechat(msg.content)
                val kept = if (index == greetingIndex) {
                    stripped.trim()
                } else {
                    filterStoryFloor(stripped, mode, tags).trim()
                }
                if (kept.isEmpty()) return@mapNotNull null
                val name = msg.name.ifBlank { if (msg.role == MessageRole.User) "User" else "Character" }
                "$name: $kept"
            }
    }

    /**
     * Character counts behind [storyLines] for the settings page: the selected floors before
     * filtering and what the request would actually carry. Floors dropped by the filter count
     * as 0 after it.
     */
    fun storySizes(messages: List<ChatMessage>, floors: Int, mode: String, tags: List<String>): Pair<Int, Int> {
        val selected = messages
            .filter { it.role != MessageRole.System && it.content.isNotBlank() }
            .takeLast(floors.coerceIn(0, 50))
        val before = selected.sumOf { it.content.trim().length }
        val after = storyLines(messages, floors, mode, tags).sumOf { it.length }
        return before to after
    }

    // ----------------------------------------------------------------------
    // 时间推断的正文材料（AI 生成时间按钮）
    // ----------------------------------------------------------------------

    /**
     * The story lines the time-inference request reads, oldest first, each `名字: 内容`.
     * Built like [storyLines] with one override: a floor's own `<CurrentDateTime>` tag is
     * its dating evidence, so it always rides along — the filter runs on the floor as the
     * user set it, but a floor that originally carried a tag gets the tag back at the end
     * when the filter (or the block strip) ate it.
     */
    fun storyLinesForTime(messages: List<ChatMessage>, floors: Int, mode: String, tags: List<String>): List<String> {
        val greetingIndex = messages.indexOfFirst { it.role != MessageRole.System && it.content.isNotBlank() }
        return messages
            .withIndex()
            .filter { it.value.role != MessageRole.System && it.value.content.isNotBlank() }
            .takeLast(floors.coerceIn(0, 50))
            .mapNotNull { (index, msg) ->
                val stripped = WechatReplyParser.stripWechat(msg.content, keepTimeTags = true)
                val kept = if (index == greetingIndex) stripped.trim() else filterStoryFloor(stripped, mode, tags).trim()
                if (kept.isEmpty()) return@mapNotNull null
                // 标签豁免：这层原本带时间、材料里却已没有（过滤器只留/排除了它包住的
                // 内容），把原层的时间按标准写法补回末尾。
                val own = WechatReplyParser.extractCurrentTime(msg.content)
                val line = if (own != null && WechatReplyParser.extractCurrentTime(kept) == null) {
                    kept + "\n" + WechatReplyParser.timeTagText(own)
                } else kept
                val name = msg.name.ifBlank { if (msg.role == MessageRole.User) "User" else "Character" }
                "$name: $line"
            }
    }

    /** What the floor lines are introduced as in the inference request: their end tags are the evidence. */
    const val STORY_TIME_MATERIAL_NOTE =
        "【正文最近楼层】每层末尾的 <CurrentDateTime> 是该层剧情结束时的时间，是推断当前时间的主要依据；"

    /**
     * The inference request's instruction. The material and clues join the user turn around
     * it; the reply must be one tag and nothing else — anything more is refused by the
     * parser anyway, and the wording says so up front to keep the model from adding a
     * polite preamble around the tag.
     */
    fun storyTimeInferenceInstruction(realNow: String): String =
        "你的唯一任务：根据给出的资料，推断这段剧情「现在」进行到的时间，输出一个时间标签。\n" +
            "输出格式：<CurrentDateTime>yyyy-MM-dd HH:mm</CurrentDateTime>\n" +
            "除此之外不得输出任何文字、解释、换行或代码块。时间按剧情自己的时间线走（材料里各层的时间标签、" +
            "世界书里的日期线索优先于现实时间）；资料里没有任何剧情时间线索时，才以现实当前时间 $realNow 为基准推一个合理的时间。\n" +
            STORY_TIME_MATERIAL_NOTE + "资料如下。"

    /**
     * The clues block of the inference request, above the material. [anchor] is the story's
     * last known time (the newest dated AI floor at or before the target): the result must
     * not sit before it. [clock] is the phone's clock, when it has one — the story has
     * probably run past it, but it pins the world's date when the floors say nothing.
     */
    fun storyTimeInferenceClues(anchor: String?, clock: String?): String {
        val lines = mutableListOf("【已知时间线索】")
        anchor?.let { lines += "- 剧情最后一个已知时间：$it（推断结果不能早于它）" }
        clock?.let { lines += "- 微信手机的当前时钟：$it（剧情通常不早于它太远）" }
        return lines.joinToString("\n")
    }

    // ----------------------------------------------------------------------
    // Avatar poses (AI 生成联系人头像的机位)
    // ----------------------------------------------------------------------

    /** One framing; [instruction] is what the prompt-writing AI is told (Chinese — it re-words per the output format). */
    data class AvatarPose(val key: String, val instruction: String)

    /**
     * 头像机位表：AI 生成联系人头像的弹窗进入时给每个联系人随机取一个机位（取消勾选
     * 再勾选会换一个），由 AI 把机位写进提示词（景别与朝向）。联系人身上的
     * avatarPoseIndex 只是旧轮换机制留下的存档字段，不再是取机位的依据。
     */
    val AVATAR_POSES = listOf(
        AvatarPose("closeup_front", "正面近景特写，人物正对镜头"),
        AvatarPose("closeup_side", "侧面近景特写，侧脸朝向镜头"),
        AvatarPose("half_front", "正面半身像，腰部以上"),
        AvatarPose("half_side", "侧面半身像，腰部以上，身体侧向镜头"),
    )

    /** [poseIndex] picks the pose this run uses; negative indexes wrap too. */
    fun avatarPose(poseIndex: Int): AvatarPose {
        val n = AVATAR_POSES.size
        return AVATAR_POSES[((poseIndex % n) + n) % n]
    }

    // ----------------------------------------------------------------------
    // World book selection (simplified SillyTavern activation)
    // ----------------------------------------------------------------------

    /**
     * Entries a phone request carries from one world book: every entry the phone checks, every
     * time — constant, keyed or disabled in the book alike. The phone's check is the only
     * switch (the book's enabled flag and the keys stay out of the decision); [excluded] holds
     * the enabled entries unchecked for the phone, [extra] the book-disabled ones checked for
     * it. Higher insertionOrder (= ST `order`) first, the order the character budget is spent in.
     */
    fun activeWorldEntries(
        entries: List<WorldBookEntry>,
        excluded: Set<String> = emptySet(),
        extra: Set<String> = emptySet(),
    ): List<WorldBookEntry> =
        entries.filter { entry ->
            val checked = if (entry.enabled) entry.id !in excluded else entry.id in extra
            checked && entry.content.isNotBlank()
        }.sortedWith(compareByDescending<WorldBookEntry> { it.insertionOrder }.thenBy { it.id })

    /** Characters of the entries the phone checks — all of them ride on every request. */
    fun pickedWorldChars(
        entries: List<WorldBookEntry>,
        excluded: Set<String> = emptySet(),
        extra: Set<String> = emptySet(),
    ): Int = activeWorldEntries(entries, excluded, extra).sumOf { it.content.length }

    /**
     * Entries a keyed scan injects from one world book: the checked ones a [WorldInfoScanner]
     * run over the story floors activates — constants always ride, keyed entries need a key
     * hit (ST rules: selective logic, whole words, `/regex/` keys, inclusion groups, trigger
     * probability; recursion off). The phone's check still is the only gate ([excluded] /
     * [extra], see [activeWorldEntries]); a checked entry the book disables is judged like an
     * enabled one. [entrySearchText] hands each entry its scan text (its per-entry scan depth
     * applies there). Higher insertionOrder (= ST `order`) first, the order the character
     * budget is spent in.
     */
    fun keyedWorldEntries(
        entries: List<WorldBookEntry>,
        excluded: Set<String> = emptySet(),
        extra: Set<String> = emptySet(),
        entrySearchText: (WorldBookEntry) -> String = { "" },
    ): List<WorldBookEntry> {
        val checked = entries.filter { entry ->
            val picked = if (entry.enabled) entry.id !in excluded else entry.id in extra
            picked && entry.content.isNotBlank()
        }
        // The scanner drops book-disabled entries outright; the phone's picks among them are
        // judged on their keys, so they go in as enabled.
        val activated = WorldInfoScanner(maxRecursionSteps = 0).scan(
            entries = checked.map { if (it.enabled) it else it.copy(enabled = true) },
            searchText = "",
            expand = { _, content -> content },
            entrySearchText = entrySearchText,
        ).allActivated.map { it.entry }
        return activated.sortedWith(compareByDescending<WorldBookEntry> { it.insertionOrder }.thenBy { it.id })
    }

    /**
     * Keyed scan 的取文函数：楼层列表按深度取末尾若干楼拼成扫描文本，条目自带的扫描深度
     * 覆盖 [defaultDepth]；同一深度只拼一次（[cache]）。
     */
    fun depthScanText(
        messages: List<ChatMessage>,
        defaultDepth: Int,
        cache: MutableMap<Int, String> = HashMap(),
    ): (WorldBookEntry) -> String = { entry ->
        val depth = (entry.scanDepth ?: defaultDepth).coerceAtLeast(0)
        cache.getOrPut(depth) { messages.takeLast(depth).joinToString("\n") { it.content } }
    }

    /**
     * Keep [texts] (already in priority order) until [charLimit] characters are used up. An
     * entry that does not fit is skipped and smaller ones behind it still get their turn, so
     * the budget is not left idle; the very first entry is cut when it alone exceeds the
     * limit. A limit <= 0 keeps everything.
     */
    fun fitCharBudget(texts: List<String>, charLimit: Int): List<String> {
        if (charLimit <= 0) return texts
        val out = mutableListOf<String>()
        var used = 0
        for (text in texts) {
            if (used + text.length <= charLimit) {
                out += text
                used += text.length
            } else if (out.isEmpty()) {
                out += text.take(charLimit)
                used += charLimit
            }
        }
        return out
    }

    /**
     * 世界书设置页的「勾选内容超出上限」判定（2026-12-30）：上限 0 = 不限制（与
     * [fitCharBudget] 同口径）；[scanReady] = 关键词模式的正文扫描已回来——未就绪时统计
     * 会把全部勾选条目按全量算，不能当超限弹窗（否则进页面闪一下）。
     */
    fun worldBookOverLimit(total: Int, charLimit: Int, scanReady: Boolean = true): Boolean =
        scanReady && charLimit > 0 && total > charLimit

    /**
     * 世界书条目剥脚本（设计 §5.4，「去除条目内的脚本」开关）：去掉所有 `<% … %>` 块——
     * EJS 各变体的开闭记号（`<%_`、`<%=`、`<%-`、`<%#` 与 `_%>`、`-%>`、`%%>`）都以
     * `<%` 起、`%>` 止，一个懒匹配全盖住。剩余文字 trim，纯脚本条目返回空串（调用方丢弃，
     * 不占字数预算）。`{{user}}` 这类宏不受影响——它们在之后由 `StoryBackground.expand` 展开。
     * 刻意不走 `PromptTemplateParser.parseWorldEntry(...).normalText`：它解析的是指令块，
     * 是否覆盖 EJS 标签没有确认过，自己剥更稳（有单测）。
     */
    fun stripWorldScripts(content: String): String =
        content.replace(EJS_BLOCK, "").trim()

    /** EJS / 模板脚本块：`<%` 起、第一个 `%>` 止（含 `<%_ … _%>`、`<%= … %>` 等全部变体）。 */
    private val EJS_BLOCK = Regex("<%[\\s\\S]*?%>")

    /**
     * 「去除条目内的脚本」开关关着时交给预设引擎的世界书副本（设计 §5.3）：[selected] 是
     * 「世界书设置」选出的条目（[WechatComms.worldBookView] 的产出，已按 insertionOrder
     * 排好、排除与强制带入都已生效），按原文长度过一遍 [charLimit] 预算（与 [fitCharBudget]
     * 同一套语义：装不下的跳过、留给后面更小的；第一条独超时截断），然后——选中的条目改成
     * 常驻（`constant = true`、`keys = emptyList()`、`enabled = true`），其余条目置
     * `enabled = false`（不删除，引擎的 `getwi` 目录要整本书）。改常驻的原因：引擎会拿本轮
     * 聊天内容再扫一遍关键词，模块任务的聊天内容只有一句触发语，不改常驻的话这里选好的
     * 关键词条目会被引擎再筛掉一次。
     */
    fun worldBookForEngine(book: WorldBook, selected: List<WorldBookEntry>, charLimit: Int): WorldBook {
        var used = 0
        val keptIds = HashSet<String>()
        val truncated = HashMap<String, String>()
        for (entry in selected) {
            val size = entry.content.length
            if (charLimit <= 0 || used + size <= charLimit) {
                keptIds += entry.id
                used += size
            } else if (keptIds.isEmpty()) {
                keptIds += entry.id
                truncated[entry.id] = entry.content.take(charLimit)
                used = charLimit
            }
        }
        return book.copy(entries = book.entries.map { entry ->
            if (entry.id in keptIds) {
                entry.copy(constant = true, keys = emptyList(), enabled = true, content = truncated[entry.id] ?: entry.content)
            } else {
                entry.copy(enabled = false)
            }
        })
    }

    /** Prompt text inside a stored `[image]…[/image]` / `[video]…[/video]` tag. */
    private val MEDIA_TAG_PROMPT = Regex("""^\[(?:image|video)\]([\s\S]*)\[/[^\]]+\]$""", RegexOption.IGNORE_CASE)

    /** How much of an older picture's prompt the history keeps (prompts run over 1,000 characters). */
    private const val HISTORY_MEDIA_PROMPT_CHARS = 80

    /**
     * How many of the newest pictures / videos a request's history keeps with their whole
     * prompt: the model sees what a complete prompt of its own looks like, without every
     * earlier one riding along whole. The moments feed counts the same way
     * ([WechatMomentsOps.injectText]). 可调（[WechatSettings.mediaPromptFullCount]），0 = 全部
     * 全文；这里只是调用方没带设置的兜底默认。
     */
    const val HISTORY_FULL_MEDIA_COUNT = 3

    /** The prompt inside a stored `[image]…[/image]` / `[video]…[/video]` tag; blank when there is none. */
    fun mediaPrompt(tag: String): String = MEDIA_TAG_PROMPT.find(tag)?.groupValues?.get(1)?.trim().orEmpty()

    /**
     * History text of one picture / video. A kind the content tier [tier] does not ask for has
     * no notation to teach, so its line carries what it showed, in words, in parentheses — no
     * tag, no prompt: 「（简述）」, falling back to a head of the English prompt, then
     * 「（已发送）」. A kind the tier asks for reads as before: its Chinese summary when it has
     * one (always whole — it is a sentence, and for an older picture it is what tells the model
     * what was shown), then the `[image]…[/image]` / `[video]…[/video]` tag — with the whole
     * prompt for the newest ones ([full]), a short head of it for the older ones, 「（已发送）」
     * when nothing of a prompt was stored.
     */
    fun mediaHistoryText(type: String, prompt: String, declare: String, full: Boolean, tier: String? = null): String {
        if (!tierShows(tier, type)) {
            val shown = declare.trim()
            return when {
                shown.isNotEmpty() -> "（$shown）"
                prompt.isNotEmpty() -> "（" + prompt.take(HISTORY_MEDIA_PROMPT_CHARS) + "…）"
                else -> "（已发送）"
            }
        }
        val head = when {
            prompt.isEmpty() -> "（已发送）"
            !full && prompt.length > HISTORY_MEDIA_PROMPT_CHARS -> prompt.take(HISTORY_MEDIA_PROMPT_CHARS) + "…"
            else -> prompt
        }
        val summary = declare.trim().let { if (it.isEmpty()) "" else declareOpenTag(type) + it + declareCloseTag(type) }
        return summary + WechatReplyParser.mediaTag(type, head)
    }

    private fun mediaPlaceholder(msg: WxMessage, full: Boolean, tier: String? = null): String =
        mediaHistoryText(msg.type, mediaPrompt(msg.text), msg.declare, full, tier) +
            // 通话帧带透视提示词时原样跟在主标签后（2026-12-21 通话三期）：模型读到自己的
            // [image_xray] 写法，下一轮的透视画面才有连贯的参照。
            (if (msg.xrayPrompt.isNotBlank()) "[image_xray]" + msg.xrayPrompt + "[/image_xray]" else "")

    /** Latest user turn: the trailing messages the user sent since the last AI reply. */
    fun latestUserMessages(chat: WxChat, myId: String = WX_ME): List<WxMessage> {
        var lastAi = -1
        for (i in chat.messages.indices.reversed()) {
            if (chat.messages[i].fromAi && chat.messages[i].senderId != WX_ME) {
                lastAi = i
                break
            }
        }
        return chat.messages.drop(lastAi + 1).filter { it.senderId == myId }
    }

    /**
     * 私聊/群聊普通消息的待回复用户消息：视频通话的全部消息（台词/动作/道具/帧/通话记录，
     * 带 callId）都不算——既不作为待回复输入，也不重置待回复状态。
     */
    fun latestPrivateUserMessages(chat: WxChat, myId: String = WX_ME): List<WxMessage> =
        latestUserMessages(chat.copy(messages = chat.messages.filter { it.callId == null }), myId)

    /**
     * 最近一轮 AI 回复的消息 id：最后一条用户消息之后的全部消息（含同一轮带出来的系统
     * 提示）。「重新生成」撤掉的就是这一段。为空 = 没有可撤的：最后一条是用户自己发的
     * （待回复，那是 [latestPrivateUserMessages] 的事），或者这一段里没有 AI 消息、窗口里没有
     * 用户消息（重新要回复也没有可回答的内容）。
     */
    fun lastReplyIds(chat: WxChat, myId: String = WX_ME): List<String> {
        // 私聊窗口的「重新生成」只看普通消息：视频通话消息不出现在私聊列表里，也不折算成一轮回复。
        val ordinary = chat.messages.filter { it.callId == null }
        val cut = ordinary.indexOfLast { it.senderId == myId }
        if (cut < 0) return emptyList()
        val tail = ordinary.drop(cut + 1)
        if (tail.none { it.fromAi && it.senderId != myId }) return emptyList()
        return tail.map { it.id }
    }

    // ----------------------------------------------------------------------
    // AI contact generation assembly
    // ----------------------------------------------------------------------

    /**
     * System prompt of one AI contact generation: the user's contact rules (the AI-contact
     * slot, seeded with [initialContactPrompt]) followed by the story background and the same
     * world book text the chat requests carry ([worldText]). [existingContacts] lists the
     * names already on the phone: the model is told to carry them forward so a generation
     * with only part of the story visible does not drop the rest of the cast.
     */
    fun buildContactSystemPrompt(
        settings: WechatSettings,
        userName: String,
        worldText: String,
        storyContext: String,
        characterContext: String,
        nowMillis: Long,
        existingContacts: List<String> = emptyList(),
    ): String {
        val template = settings.promptText(WechatPromptSlot.AI_CONTACTS)
        val vars = mapOf<String, String>(
            "user" to userName.ifBlank { "User" },
            "time" to wxFmt(nowMillis, "u-MM-dd HH:mm EEEE"),
        )
        val sb = StringBuilder(expandMacros(template, vars))
        if (characterContext.isNotBlank()) sb.append("\n\n【剧情背景】\n").append(characterContext)
        if (storyContext.isNotBlank()) sb.append("\n\n【最近剧情】\n").append(storyContext)
        if (worldText.isNotBlank()) sb.append("\n\n【世界设定】\n").append(worldText)
        val known = existingContacts.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (known.isNotEmpty()) {
            sb.append("\n\n【现有联系人】\n")
                .append("以下联系人生成过，已在这个手机的通讯录里：")
                .append(known.joinToString("、"))
                .append("\n除非剧情明确这些人已经离开或退场，否则本次结果要继续包含他们（资料有变化就一并更新）。")
        }
        // 统一档案（2026-12-24）：输出格式收口成 JSON，联系人档案与附近的人同一套结构。
        // 槽位里的旧行格式说明老用户已固化、改默认无效，所以在这里显式覆盖（全体生效）。
        sb.append("\n\n").append(contactJsonOutputRule(userName.ifBlank { "User" }))
        return sb.toString()
    }

    /**
     * 联系人生成的 JSON 输出协议（统一档案）：字段名与附近的人批量生成完全一致
     * （[WechatNearbyGenerator.draftFromJson] 一套解析）。`name` 是角色在设定里的名字，
     * 它就是通讯录昵称、联系人 id 和之后所有请求里唯一的身份名，必须原字、全表唯一；
     * 不生成 `remark`——备注只由用户在联系人资料里手填，没填不影响任何功能。
     * intent（来意）对联系人允许留空——联系人是已认识的人，多数没有「主动找你」的来意。
     */
    fun contactJsonOutputRule(user: String): String = buildString {
        appendLine("【输出格式】上文提到的行格式说明作废，本次输出以下面的 JSON 为准。")
        appendLine("只输出一个 JSON 对象：{\"contacts\":[{…}]}，每人一个对象，字段如下：")
        appendLine("name 角色在设定里的名字（通讯录昵称：原字照抄、全表唯一，不要夹带备注、称呼或括号说明；这是TA之后唯一的身份名，不要用「妈」「江姐」这类称呼代替）、gender 男|女、")
        appendLine("age 具体年龄（阿拉伯数字）、signature 个性签名（像真人会写的一句）、")
        appendLine("identity 对外表白的身份职业、jobReal 真实职业（与 identity 不同才写）、")
        appendLine("economy 经济状况、appearance 外貌、figure 身材（都写具体）、")
        appendLine("personality 性格、hobbies 爱好（一行文字，用顿号分隔，不要写成数组）、loveStatus 感情状态、schedule 作息（早起型 / 夜猫子，几点在忙）、")
        appendLine("socialClass 底层|中产|富裕|公众人物、")
        appendLine("intent 来意（TA 当初为什么会出现在 $user 的微信里；没有特别原因就留空字符串）、intentDetail 来意的具体说明（可空）、")
        // 档案属性对齐（2026-12-28）：联系人协议补 secret / weakness，与附近的人同一套语义。
        appendLine("secret 秘密（不愿让人知道的事——藏着不说的某件事）、weakness 弱点（能被拿捏的心理 / 情感软肋，一句）、")
        appendLine("  weakness 与 secret 不是一回事：secret 是「藏着不说的某件事」，weakness 是「可被攻略的心理软肋」；")
        appendLine("  两者都要与性格 / 背景自洽，不要互相重复。")
        appendLine("relations 与世界 / 其他角色的关系、relationToMe 与 $user 的关系（一句话，只写设定里稳定的初始状态，不写会随剧情变化的内容）、")
        appendLine("bio 背景简介（60 字以内：性格、身份、说话风格、与 $user 的相处方式）、")
        appendLine("speechStyle 说话方式总述、catchphrase 口头禅或惯用语、addressing 对 $user 的称呼习惯、")
        appendLine("replyRhythm 回复节奏、textHabit 标点、表情、语音习惯。")
        append("intent 允许留空；其余字段写具体，设定里没有的按身份与年龄合理虚构，不要留空。不要输出 avatarPrompt（头像的生图提示词另有专门的生成入口，这里不负责）。不要输出 remark：备注由用户在联系人资料里自己填写，${user} 对TA的称呼一律由用户决定。")
        // 2026-12-25：补一份逐字段示例。此前协议只有 `{…}` 占位，字段该写文本还是数组全靠
        // 模型悟（hobbies 数组一例曾让整批联系人都解析失败）；形状钉住，解析侧仍宽容兜底。
        appendLine()
        appendLine("【字段示例】（形状照抄；hobbies 用顿号连成一行，age 写数字）")
        append("""{"contacts":[{"name":"林芝夏","gender":"女","age":24,"signature":"……","identity":"……","jobReal":"……","economy":"……","appearance":"……","figure":"……","personality":"……","hobbies":"逛街、看剧、烘焙","loveStatus":"单身","schedule":"……","socialClass":"中产","intent":"","intentDetail":"","secret":"……","weakness":"……","relations":"……","relationToMe":"……","bio":"……","speechStyle":"……","catchphrase":"……","addressing":"你、小张","replyRhythm":"……","textHabit":"……"}]}""")
    }

    /**
     * System prompt of one avatar-prompt request: the avatar slot's rules, the output wording
     * ([WechatSettings.avatarPromptFormat]), one line per contact ([contacts]; a linked card's
     * description rides along via [cardDescriptions], a per-contact framing instruction via
     * [poses]), then the same background blocks the contact requests carry.
     */
    fun buildAvatarPromptSystemPrompt(
        settings: WechatSettings,
        userName: String,
        contacts: List<WxContact>,
        cardDescriptions: Map<String, String> = emptyMap(),
        worldText: String = "",
        storyContext: String = "",
        characterContext: String = "",
        poses: Map<String, String> = emptyMap(),
    ): String {
        val user = userName.ifBlank { "User" }
        val sb = StringBuilder(
            expandMacros(settings.promptText(WechatPromptSlot.CONTACT_AVATAR), mapOf("user" to user)),
        )
        sb.append("\n\n").append(avatarFormatRule(settings.avatarPromptFormat))
        // 生图规则引导（V5 §5.2）：世界书带生图规则时提示词照它写，app 不替换占位符。
        sb.append("\n\n").append(globalImageRuleNote("【世界设定】"))
        if (poses.isNotEmpty()) {
            sb.append("\n\n【镜头】标了「本次的镜头用」的联系人，提示词按该机位构图（景别与朝向）：特写的画面从头顶到胸口，半身的画面从头顶到腰线。描写到画面下缘为止，不写下装、腿和鞋袜；景别只管构图，年龄、身份、身形和整套上衣照样写全，不因为特写就省略。")
        }
        if (contacts.isNotEmpty()) {
            sb.append("\n\n【联系人】")
            for (c in contacts) {
                // 只有一个身份名：昵称（备注是用户私有展示项，不进请求；输出按昵称对齐）。
                sb.append("\n- ").append(contactPromptName(c))
                if (c.gender != WX_GENDER_UNKNOWN) sb.append("；性别 ").append(if (c.gender == WX_GENDER_MALE) "男" else "女")
                if (c.profile.identity.isNotBlank()) sb.append("；身份 ").append(c.profile.identity)
                val relationText = c.profile.relationToMe.ifBlank { c.relation }
                if (relationText.isNotBlank()) sb.append("；与 ").append(user).append(" 的关系：").append(relationText)
                val personaText = c.profile.bio.ifBlank { c.persona }
                if (personaText.isNotBlank()) sb.append("；人设：").append(personaText)
                cardDescriptions[c.id]?.let {
                    sb.append("；角色卡描述：").append(it.take(AVATAR_CARD_DESCRIPTION_CHARS))
                }
                poses[c.id]?.let { sb.append("；本次的镜头用：").append(it) }
            }
        }
        if (characterContext.isNotBlank()) sb.append("\n\n【剧情背景】\n").append(characterContext)
        if (storyContext.isNotBlank()) sb.append("\n\n【最近剧情】\n").append(storyContext)
        if (worldText.isNotBlank()) sb.append("\n\n【世界设定】\n").append(worldText)
        return sb.toString()
    }

    // ----------------------------------------------------------------------
    // Moments request assembly
    // ----------------------------------------------------------------------

    /** Posts the 【朋友圈现状】 block of a phone-side moments request carries. */
    const val MOMENTS_FEED_LIMIT = 30

    /**
     * Macros of the moments slot ([initialMomentsPrompt]): the user's nickname, the contact
     * list, the feed as it stands, the clock and the last refresh. Deliberately separate from
     * the story variables — the two prompt families must not share a macro table.
     */
    fun buildMomentsMacros(
        data: WechatData,
        nowMillis: Long,
        lastRefreshMillis: Long,
        mediaTier: String? = null,
        mediaFullCount: Int = HISTORY_FULL_MEDIA_COUNT,
    ): Map<String, String> {
        val time = if (wxTimeKnown(nowMillis)) wxFmt(nowMillis, "u-MM-dd HH:mm EEEE") else ""
        return mapOf(
            "user" to data.userInfo.nickname.ifBlank { "User" },
            "contacts" to storyContacts(data),
            "moments" to WechatMomentsOps.injectText(data, MOMENTS_FEED_LIMIT, mediaTier, mediaFullCount),
            "now" to time,
            "date" to if (wxTimeKnown(nowMillis)) wxFmt(nowMillis, "u-MM-dd") else "",
            "time" to time,
            "lastRefresh" to if (lastRefreshMillis != 0L) {
                wxFmt(lastRefreshMillis, "u-MM-dd HH:mm")
            } else {
                "尚未刷新过（新动态的时间最早到昨天这个时候）"
            },
        )
    }

    /**
     * System prompt of one moments request (refresh or interactions): jailbreak + the moments
     * rules (the moments slot, seeded with [initialMomentsPrompt]) followed by the same
     * background blocks the chat requests carry, with 【朋友圈现状】 in place of a window's
     * history. The mode's ask is the request's user turn.
     */
    fun buildMomentsSystemPrompt(
        settings: WechatSettings,
        data: WechatData,
        worldText: String,
        storyContext: String,
        characterContext: String,
        nowMillis: Long,
        lastRefreshMillis: Long,
        chatHistoryText: String = "",
        /**
         * True for the 待互动 entry only: the reply may carry one extra `<wechat>` block —
         * a contact who interacted this round following up with a private message
         * ([WechatMomentsOps.applyMomentsChatBlocks] lands it). 下拉刷新 leaves it off.
         */
        allowChatBlocks: Boolean = false,
        expandNames: (String) -> String = { it },
    ): String {
        val vars = buildMomentsMacros(
            data, nowMillis, lastRefreshMillis,
            settings.slotTier(WechatPromptSlot.MOMENTS), settings.effectiveMediaPromptFullCount,
        )
        val jailbreak = expandMacros(settings.promptText(WechatPromptSlot.JAILBREAK), vars)
        val rules = expandMacros(
            settings.promptText(WechatPromptSlot.MOMENTS, worldBookHasImageRules(worldText)),
            vars,
        )
        val sb = StringBuilder()
        sb.append(jailbreak).append("\n\n")
        sb.append(rules).append("\n\n")
        // V3 §5.5：定位在槽位里是「可选」，槽位文本老用户已固化——改在请求组装处追加一行。
        sb.append("动态请尽量带上 location 定位属性（多数动态都有定位），从「微信联系人」的常在地点或动态语境里选地名。\n\n")
        // 互动之后的私聊（2026-12-28）：输出格式的扩展，同 location 一样追加在组装处
        // （槽位文本老用户已固化，改默认文本对他们无效）。
        if (allowChatBlocks) {
            sb.append(expandMacros(momentsChatBlockRules(), vars)).append("\n\n")
        }
        sb.append("【基本信息】\n")
        sb.append("用户昵称：${vars.getValue("user")}\n")
        if (data.userInfo.description.isNotBlank()) sb.append("用户描述：${expandNames(data.userInfo.description)}\n")
        sb.append("当前时间：${vars.getValue("now")}\n")
        sb.append("上次刷新朋友圈：${vars.getValue("lastRefresh")}\n")
        // Full personas here (the story's {{wxContacts}} is a headline): the moments are written
        // in these voices, so the model needs the whole of each. 统一档案压缩行已是紧凑全量。
        val personas = data.contacts.filter { !it.blocked }.joinToString("\n") { c ->
            val line = WechatGreetingOps.contactPromptLine(data, c)
            if (line != null) {
                "- " + contactPromptName(c) + expandNames(line)
            } else {
                buildString {
                    append("- ").append(contactPromptName(c))
                    if (c.gender != WX_GENDER_UNKNOWN) append("，性别：${if (c.gender == WX_GENDER_MALE) "男" else "女"}")
                    val relation = WechatGreetingOps.contactRelationText(data, c)
                    if (relation.isNotBlank()) append("，关系：${expandNames(relation)}")
                    val persona = WechatGreetingOps.contactPersonaText(data, c)
                    if (persona.isNotBlank()) append("，人设：${expandNames(persona)}")
                }
            }
        }
        if (personas.isNotBlank()) sb.append("\n【联系人】\n$personas\n")
        if (chatHistoryText.isNotBlank()) sb.append("\n$chatHistoryText\n")
        sb.append("\n【朋友圈现状】\n").append(
            WechatMomentsOps.injectText(
                data, MOMENTS_FEED_LIMIT,
                settings.slotTier(WechatPromptSlot.MOMENTS), settings.effectiveMediaPromptFullCount,
            ),
        ).append('\n')
        if (characterContext.isNotBlank()) sb.append("\n【剧情背景】\n$characterContext\n")
        if (storyContext.isNotBlank()) sb.append("\n【最近剧情】\n$storyContext\n")
        if (worldText.isNotBlank()) sb.append("\n【世界设定】\n$worldText\n")
        return sb.toString()
    }

    /**
     * The 待互动 round's one output extension (2026-12-28): a contact who interacted with the
     * user this round may follow up with a private message. Which one (if any) is the model's
     * call — the persona and relation decide; the app then lands only a block naming a contact
     * that really interacted (see [WechatMomentsOps.applyMomentsChatBlocks]). Kept out of the
     * moments slot for the same reason as the location line above.
     */
    private fun momentsChatBlockRules(): String = promptLines(
        listOf(
            "【互动之后的私聊】",
            "朋友圈互动之后，刚和 {{user}} 有过互动的联系人——给 {{user}} 的动态点过赞、评论过，或回复了 {{user}} 的评论——" +
                "可能顺势来私聊 {{user}}。要不要来、谁来，由你按这个人的人设、和 {{user}} 的关系以及刚才互动的内容自行判断：" +
                "不是这一轮一定有人来，多数时候没人来；来了至多一位。",
            "有人来的时候，在 </moments> 之后紧跟着再写一个这样的聊天块（本轮回复只允许这一个额外块；不写完全可以）：",
            """<wechat chatType="single" chatName="江棠阿姨">""",
            "[23:24] [文本]江棠阿姨: 你刚才那条动态的图哪儿拍的？",
            "[23:25] [文本]江棠阿姨: 我也想去看看",
            "</wechat>",
            "- chatName 只能写这一轮刚互动过的那位联系人的昵称，名字只用联系人名单里的，一字不差；一轮至多一个这样的块，块里 1~3 行。",
            "- 每一行都是这位联系人自己对 {{user}} 说的话，按聊天行格式写（[时间] [文本]昵称: 内容）；不要写 {{user}} 的台词，不要写成群聊或别的窗口。",
            "- 内容必须承接朋友圈里刚发生的那次互动（解释刚才的评论、接着玩笑往下说、催 {{user}} 回评论、顺着动态内容约下次见之类），" +
                "像真人顺手发来的一条私聊，不要泛泛的「在吗」「睡了吗」。",
            "- 消息时间不得早于对应的点赞/评论，不得晚于第一行 <CurrentDateTime> 的时间。",
            "（上面示例里的名字、时间、内容都只是示意。）",
        ),
    )
}

// ----------------------------------------------------------------------
// Prompt-side naming: the nickname is the one identity
// ----------------------------------------------------------------------

/**
 * The one name prompts carry for a contact: the nickname — it is the contact's identity
 * (the id is derived from it, AI contacts regenerate on it, and the story's card names the
 * person by it). The remark is the user's private label: it stays on the phone's UI only
 * ([WxContact.displayName]), never enters a request, and never appears next to the
 * nickname — two names for one person taught the model to mix them.
 */
fun contactPromptName(c: WxContact): String = c.nickname.ifBlank { c.remark.ifBlank { c.id } }

/** Prompt name of a moments author ([WechatData.momentAuthorName] is the UI variant). */
fun WechatData.momentPromptName(authorId: String): String = when {
    authorId == WX_ME || authorId.isBlank() ->
        userInfo.nickname.ifBlank { app.tellev.core.i18n.UiStrings.get(app.tellev.core.i18n.S.wx_me_default_nickname) }
    else -> contact(authorId)?.let(::contactPromptName) ?: authorId
}

/** Prompt name of a window: the peer's nickname, or the group name. */
fun WechatData.chatPromptName(chat: WxChat): String = when (chat.type) {
    WX_CHAT_GROUP -> chat.groupName
    else -> contact(chat.contactId)?.let(::contactPromptName)
        ?: nearbyPeople.firstOrNull { it.id == chat.nearbyPersonId }?.name.orEmpty()
}

/** 临时会话（附近人）的对端档案；正式联系人 / 群聊返回 null。 */
internal fun WechatData.temporaryPeer(chat: WxChat): WxNearbyPerson? =
    if (chat.type == WX_CHAT_SINGLE && chat.nearbyPersonId.isNotBlank()) {
        nearbyPeople.firstOrNull { it.id == chat.nearbyPersonId }
    } else null
