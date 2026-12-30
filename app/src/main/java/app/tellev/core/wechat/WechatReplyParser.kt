package app.tellev.core.wechat

import app.tellev.core.media.MediaTagScanner
import app.tellev.core.model.MessageReasoning
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Calendar

/**
 * Parsers for the phone module's own output formats (original design).
 *
 * Chat replies: the model wraps its output in a `<wechat date="…" chatType="…" chatName="…">`
 * block; each line is one message, `[HH:mm] [类型]发送人: 内容`. Everything outside the block
 * (preambles, closing remarks, inlined `<think>` reasoning) is discarded; a reply without the
 * block still parses line-by-line. Contact generation: `昵称|备注|性别|关系|人设简介` rows
 * separated by pipes. Everything is tolerant: malformed lines are dropped rather than crashing.
 */
object WechatReplyParser {

    /**
     * How far ahead of the phone clock a stamped time may lie and still be kept: a reply runs
     * a few minutes, at most a few hours, past "now". Further ahead means an earlier day.
     */
    private const val AHEAD_TOLERANCE_MS = 6L * 60 * 60 * 1000

    /**
     * One message line of a reply. [type] is a `WX_MSG_*` constant; [text] is the text, the voice
     * transcript, the normalized `[image]…[/image]` / `[video]…[/video]` tag, or the reply text
     * of a quote. The payload fields are filled per type: red packet / transfer amount, the
     * greeting / description / street address, the transfer recipient or place name.
     */
    data class ParsedLine(
        val sender: String?,
        val text: String,
        val type: String = WX_MSG_TEXT,
        val time: ParsedTime? = null,
        val amount: String = "",
        /** 红包的拼手气份数（`金额元|份数|留言`，带「份 / 个」才认）；0 = 没写。 */
        val count: Int = 0,
        val note: String = "",
        val targetName: String = "",
        val quoteSender: String? = null,
        val quoteText: String = "",
        /** Picture / video: the Chinese summary written in front of the prompt tag. */
        val declare: String = "",
        /** Text messages: the thought withheld after `[内心]` — words nobody in the story hears. */
        val inner: String = "",
        /** 动作行（[ACTION_TAG]）：`WX_ACTION_*` 常量，"" = 普通消息行；[text] 是动作负载。 */
        val action: String = "",
        /**
         * 通话的动作 / 道具行标记（2026-12-21 通话三期）：`[视频通话·动作]` → [WX_CALL_ACT_LINE]，
         * `[视频通话·道具]` → [WX_CALL_ACT_PROP_PREFIX] + 道具名（带次数 `prop:戳一戳:3`）。
         * null = 普通消息行；[text] 是进上下文的行内容（道具行是 `[prop:名]` 原文）。
         * 落库时带进 [WxMessage.act]。
         */
        val act: String? = null,
        /**
         * 画面行的透视提示词（`[image_xray]` 的内容，未写为 null）：解析时从行里摘出、
         * 原样透传——派发生帧时**不要**对重建过的 `[image]` 标签二次解析（重建标签里没有
         * xray 段，二次解析会把透视提示词丢掉，2026-12-21 实测）。
         */
        val xrayPrompt: String? = null,
    )

    /**
     * Message time from the line prefix. Missing fields are 0: `[HH:mm]` has no date,
     * `[MM-dd HH:mm]` has no year, `[yyyy-MM-dd HH:mm]` is complete.
     */
    data class ParsedTime(
        val year: Int = 0,
        val month: Int = 0,
        val day: Int = 0,
        val hour: Int,
        val minute: Int,
    )

    /**
     * Leading speaker prefix, e.g. `小明: 你好` / `小明：你好`. Brackets are excluded so a
     * malformed time stamp (`[25:00] …`) stays part of the text; the `(?!//)` keeps URLs
     * intact (`https://…` is not a speaker called `https`). Numeric-only candidates are
     * rejected in code (see [splitSenderPrefix]).
     */
    private val SENDER_PREFIX = Regex("""^([^:：\n\[\]【】]{1,24})[:：](?!\s*/)\s*""")

    /** Leading timestamp prefix inside brackets: `[HH:mm]`, `[MM-dd HH:mm]` or `[yyyy-MM-dd HH:mm]`. */
    private val TIME_BRACKETED =
        Regex("""^\[(?:(\d{1,4})-(\d{1,2})-(\d{1,2})|(\d{1,2})-(\d{1,2}))?\s*(\d{1,2}):(\d{2})\]\s*""")

    /** The same stamps without the brackets the prompt asks for (models drop them at times). */
    private val TIME_BARE_DATED = Regex("""^(\d{1,2})-(\d{1,2})\s+(\d{1,2}):(\d{2})\s+""")
    private val TIME_BARE = Regex("""^(\d{1,2}):(\d{2})\s+""")

    /** Inlined reasoning blocks some models mix into the content field. */
    internal val THINK_BLOCK = MessageReasoning.block

    /**
     * The wrapper block the prompt asks for; its content is the whole reply. The opening tag
     * carries `date="yyyy-mm-dd" chatType="私聊|群聊" chatName="…"`: the block then says on its
     * own which conversation and day it belongs to, so replies lifted out of the story chat can
     * be routed too.
     */
    private val WECHAT_BLOCK = Regex("""<wechat\s*([^>]*)>([\s\S]*?)</wechat\s*>""", RegexOption.IGNORE_CASE)

    /** The first opening `<wechat …>` tag, closed or not: the fallback of [extractReplyBlock]. */
    private val WECHAT_OPEN = Regex("""<wechat\b\s*([^>]*)>""", RegexOption.IGNORE_CASE)

    /** A block tag standing alone on a line (`<wechat …>`, `</wechat>`, `<moments>`, `<topics>`). */
    private val BARE_BLOCK_TAG = Regex("""^</?\s*(?:wechat|moments|topics)\b[^<>]*>$""", RegexOption.IGNORE_CASE)

    /**
     * 任意独占一行的包裹标签（`<game>` / `</game>` / `<location>` …）：包装结构，永远不是气泡。
     * 兜底路径（没找到 `<wechat>` 块、整段当消息体）下，这类行以前会漏成「?」匿名气泡
     * （2026-12-26 实炸：think 里的行内引用让位置块剥穿整段回复）。
     */
    private val STANDALONE_TAG_LINE = Regex("""^</?[A-Za-z][\w:-]*(?:\s[^<>]*)?>$""")

    /** One `name="value"` attribute of the opening tag (straight or curly quotes). */
    private val BLOCK_ATTR = Regex("""(\w+)\s*=\s*["“]([^"”]*)["”]""")

    /** The block's `date="yyyy-mm-dd"`. */
    private val BLOCK_DATE = Regex("""(\d{1,4})-(\d{1,2})-(\d{1,2})""")

    /**
     * Message type tag in front of the sender: `[文本]江棠: 在吗`. English image/video tags are
     * not type tags — at the start of a line they are the prompt tag itself (no sender).
     * 视频通话的行用四类标签（2026-12-21 改名，与历史标注同一套；2026-12-22 台词标签
     * 由 `[视频通话·文本]` 改为 `[视频通话·语音]`，与聊天的 `[语音]` 同规则）：
     * `[视频通话·语音]`（台词）/ `[视频通话·画面]`（帧）/ `[视频通话·动作]`（纯动作）/
     * `[视频通话·道具]`（道具动画）；旧输出的 `[视频通话]` / `[视频通话·文本]` 兼容为台词；
     * 模型偶尔把画面标签写成 `[视频通话·画画]` / `[视频通话·画]`（2026-12-21 实测），
     * 一并兼容为帧。见 [WX_CALL_HISTORY_TAG] / [WX_CALL_FRAME_HISTORY_TAG]。
     */
    private val TYPE_TAG = Regex(
        """^\[(文本|text|视频通话·画面|视频通话·画画|视频通话·画|视频通话·语音|视频通话·文本|视频通话·动作|视频通话·道具|视频通话|语音|voice|图片|照片|视频|红包|hongbao|redpacket|转账|transfer|定位|位置|location|引用|quote)\]""",
        RegexOption.IGNORE_CASE,
    )

    /** Type-tag spellings folded onto the `WX_MSG_*` constants. */
    private val TYPE_ALIASES = mapOf(
        "文本" to WX_MSG_TEXT, "text" to WX_MSG_TEXT,
        "视频通话" to WX_MSG_TEXT,
        "视频通话·语音" to WX_MSG_TEXT,
        // 旧台词标签（2026-12-22 改名前的聊天记录 / 用户自定义槽位仍可能输出），保留兼容。
        "视频通话·文本" to WX_MSG_TEXT,
        "视频通话·动作" to WX_MSG_TEXT,
        "视频通话·道具" to WX_MSG_TEXT,
        "视频通话·画面" to WX_MSG_IMAGE,
        "视频通话·画画" to WX_MSG_IMAGE,
        "视频通话·画" to WX_MSG_IMAGE,
        "语音" to WX_MSG_VOICE, "voice" to WX_MSG_VOICE,
        "图片" to WX_MSG_IMAGE, "照片" to WX_MSG_IMAGE,
        "视频" to WX_MSG_VIDEO,
        "红包" to WX_MSG_REDPACKET, "hongbao" to WX_MSG_REDPACKET, "redpacket" to WX_MSG_REDPACKET,
        "转账" to WX_MSG_TRANSFER, "transfer" to WX_MSG_TRANSFER,
        "定位" to WX_MSG_LOCATION, "位置" to WX_MSG_LOCATION, "location" to WX_MSG_LOCATION,
        "引用" to WX_MSG_QUOTE, "quote" to WX_MSG_QUOTE,
    )

    /**
     * 动作行：`[领取红包]` / `[收转账]` / `[退转账]` / `[抢红包]名字1、名字2`。不产生消息，
     * 只把状态回写到「我」发的对应红包 / 转账上（见 [WechatReplyAssembler.actionsFromLines]）。
     * 领取与否由模型按剧情判断——提示词规则教它什么场景写哪一行。
     * 视频通话的两个动作行也在这一协议里：`[挂断]`（通话回复里结束通话）、
     * `[视频来电]`（正文回复里发起来电），见 [WX_ACTION_HANG_UP] / [WX_ACTION_VIDEO_CALL]。
     */
    private val ACTION_TAG = Regex(
        """^\[(领取红包|收红包|抢红包|收转账|接受转账|退转账|退还转账|挂断|视频来电)\]\s*(.*)$""",
        RegexOption.IGNORE_CASE,
    )

    /** 动作行拼写折叠到 `WX_ACTION_*` 常量（[WechatModels]）。 */
    private val ACTION_ALIASES = mapOf(
        "领取红包" to WX_ACTION_CLAIMED, "抢红包" to WX_ACTION_CLAIMED, "收红包" to WX_ACTION_CLAIMED,
        "收转账" to WX_ACTION_ACCEPTED, "接受转账" to WX_ACTION_ACCEPTED,
        "退转账" to WX_ACTION_RETURNED, "退还转账" to WX_ACTION_RETURNED,
        "挂断" to WX_ACTION_HANG_UP,
        "视频来电" to WX_ACTION_VIDEO_CALL,
    )

    /** The first number of an amount (`66.66元`, `¥500`). */
    private val AMOUNT = Regex("""\d+(?:\.\d{1,2})?""")

    /**
     * 道具行的负载：`[prop:大锤]`（冒号容忍全角、名字两侧留空），戳一戳带次数
     * `[prop:戳一戳:3]`（次数可省略 = 1）。名字按提示词教的写法原样留档
     * （act = [WX_CALL_ACT_PROP_PREFIX] + 名字[:次数]），Lottie / 震屏等效果的挑选在 UI 侧做
     * 宽松匹配（中文名与内部 id 都认，次数解析见 [WxCallProps.parseAct]）。
     */
    private val PROP_TAG = Regex("""\[prop[:：]\s*([^]:：\]]+?)\s*(?:[:：]\s*(\d+)\s*)?]""", RegexOption.IGNORE_CASE)

    /**
     * 画面行的透视提示词：`[image_xray]…[/image_xray]`（写在 `[/image]` 之后，与主画面
     * 同构图、仅服装全脱）。解析时先从内容里摘掉，剩下的照旧走主提示词链路。
     * 收尾标签可省（模型偶尔漏写）：没闭合时把开标签之后的内容都当透视提示词，避免
     * 被 [ANY_CLOSE_TAG] 剥掉后混进主提示词。跨行写法由 [foldMediaLineBreaks] 先折同一行。
     */
    private val XRAY_TAG = Regex("""\[(image_xray|xray)]([\s\S]*?)(?:\[/\1]|$)""", RegexOption.IGNORE_CASE)

    private val XRAY_OPEN_TAG = Regex("""\[(?:image_xray|xray)]""", RegexOption.IGNORE_CASE)
    private val XRAY_CLOSE_TAG = Regex("""\[/\s*(?:image_xray|xray)\s*]""", RegexOption.IGNORE_CASE)
    private val XRAY_LINE_START = Regex("""^\[/?\s*(?:image_xray|xray)\s*]""", RegexOption.IGNORE_CASE)

    /** Closing tag of any paired media notation, e.g. `[/img]`. */
    private val ANY_CLOSE_TAG = Regex("""\[/[^\]\s]+\]\s*$""")

    /**
     * Inner-thought markers: `[内心]` and its spellings open the part nobody else hears
     * ([splitInnerThought]). A marker never carries its content inside brackets — the thought
     * just runs to the end of the line (the paren form sheds its closing bracket).
     */
    private val INNER_OPEN = Regex(
        """\[(?:内心(?:描写|独白)?|心声|os)]|【(?:内心(?:描写|独白)?|心声)】|\[(?:内心(?:描写|独白)?|心声|os)[：:]|[(（](?:内心|inner[ ]thought)[：:]""",
        RegexOption.IGNORE_CASE,
    )

    /** A closing tag written into the thought itself (`好呀[内心]累了[/内心]`) is dropped. */
    private val INNER_CLOSE = Regex("""\[/?(?:内心(?:描写|独白)?|心声|os)]""", RegexOption.IGNORE_CASE)

    /**
     * 通话台词最前面的动作中括号 `[动作/神态]`（2026-12-22 新格式 `[动作](语气)台词`）的结束
     * 位置（不含；没有或不闭合返回 -1）。按方括号配对找最外层闭合，动作文字里万一嵌套了
     * 方括号也兜得住；开头的 `[内心]` / `[心声]` / `[os]` 是内心标记本身，不算动作括号。
     */
    internal fun leadingActionEnd(text: String): Int {
        val start = text.indexOfFirst { !it.isWhitespace() }
        if (start < 0 || text[start] != '[') return -1
        // 开头的 [内心]/[心声]/[os] 是内心标记本身；[img_Declare]/[image]/[video] 是画面行的
        // 结构标签——都不是动作括号，不跳过（否则画面行的 declare / 媒体头会被误略过）。
        if (INNER_OPEN.matchesAt(text, start)) return -1
        if (STRUCTURAL_SQUARE_HEAD.matchesAt(text, start)) return -1
        var depth = 0
        for (i in start until text.length) {
            when (text[i]) {
                '[' -> depth++
                ']' -> {
                    depth--
                    if (depth == 0) return i + 1
                }
            }
        }
        return -1
    }

    /** 画面行/ declare 开头的方括号结构标签：不算动作中括号。 */
    private val STRUCTURAL_SQUARE_HEAD =
        Regex("""^\[/?(?:image|img|video|img_Declare|video_Declare|pic_Declare)]""", RegexOption.IGNORE_CASE)

    /**
     * Split a text message into the words spoken and the thought withheld
     * (`说出口的话[内心]心里话`): the first inner marker opens the part nobody else hears, which
     * runs to the end of the line. The second value is blank when no marker opens a thought —
     * the text then comes back untouched.
     */
    fun splitInnerThought(text: String): Pair<String, String> {
        // [内心]/[心声]/[os] 标记只在方括号动作段之外认（2026-12-22 一行可有多个 [动作] 段）：
        // 动作文字里写到这些字样不算内心标记，按方括号嵌套深度跳过。
        var depth = 0
        var cursor = 0
        var mark: MatchResult? = null
        val matches = INNER_OPEN.findAll(text).iterator()
        while (matches.hasNext()) {
            val m = matches.next()
            while (cursor < m.range.first) {
                when (text[cursor]) {
                    '[' -> depth++
                    ']' -> if (depth > 0) depth--
                }
                cursor++
            }
            if (depth == 0) {
                mark = m
                break
            }
        }
        if (mark == null) return text to ""
        val spoken = text.substring(0, mark.range.first).trim()
        var inner = text.substring(mark.range.last + 1).trim()
        if (inner.isNotEmpty()) {
            inner = INNER_CLOSE.replace(inner, "").trim()
            if (mark.value.startsWith("（") || mark.value.startsWith("(")) inner = inner.trimEnd('）', ')').trim()
        }
        return spoken to inner
    }

    /**
     * Opening media tag: the app's own `[image]` / `[video]` and the `[img]` alias, nothing
     * else. `[img_Declare]` does not match (the bracket must follow the word).
     */
    private val MEDIA_HEAD = Regex("""^\[(image|img|video)\]""", RegexOption.IGNORE_CASE)

    /** An opening media tag inside a running text (a moments post's body). */
    private val INLINE_MEDIA_OPEN = Regex("""\[(image|img|video)\]""", RegexOption.IGNORE_CASE)

    /** A closing bracket tag that does not span lines: how a media tag inside a running text is closed. */
    private val INLINE_CLOSE_TAG = Regex("""\[/[^\]\n]*\]""")

    /**
     * A prompt that is nothing but a placeholder (`${GLOBAL_PROMPT}`, `{{提示词}}`): the model
     * copied the blank of a format example instead of filling it. Nothing to generate from.
     */
    private val PROMPT_PLACEHOLDER = Regex("""^\s*(?:\$\{[^{}]*\}|\{\{[^{}]*\}\})\s*$""")

    private fun isPromptPlaceholder(prompt: String): Boolean = PROMPT_PLACEHOLDER.matches(prompt)

    /**
     * One picture / video as written: [type] a `WX_MSG_*` constant, [prompt] what goes to the
     * generator, [declare] the Chinese summary in front of it (blank when none was written).
     * [xrayPrompt] = 画面行里跟在 `[/image]` 后的透视提示词（[XRAY_TAG]），未写为 null。
     */
    data class ParsedMedia(
        val type: String,
        val prompt: String,
        val declare: String,
        val xrayPrompt: String? = null,
    ) {
        /** The stored form: the prompt in the app's own tag. */
        val tag: String get() = mediaTag(type, prompt)
    }

    /** `[image]prompt[/image]` / `[video]prompt[/video]`: the one stored form of a media prompt. */
    fun mediaTag(type: String, prompt: String): String = when (type) {
        WX_MSG_VIDEO -> "[video]$prompt[/video]"
        else -> "[image]$prompt[/image]"
    }

    /**
     * The media item of a `[图片]` / `[视频]` line's content, or null when it carries no
     * prompt — or only a placeholder copied from a format example. The content is
     * `[img_Declare]中文简述[/img_Declare][image]prompt[/image]`: an
     * optional declare block opens it, then the app's own tag (`[img]…[/img]` folds onto it)
     * or, with no tag, the bare prompt. Nothing else is interpreted — whatever else was
     * written is the prompt, other image notations included.
     */
    fun parseMedia(content: String, type: String): ParsedMedia? {
        val (declare, rest0) = MediaTagScanner.takeLeadingDeclare(content)
        // 透视提示词先摘走（若有）：主体解析只看主画面标签，两段提示词互不污染。
        val xrayMatch = XRAY_TAG.find(rest0)
        val xrayPrompt = xrayMatch?.groupValues?.get(2)?.trim()?.takeIf { it.isNotEmpty() }
        val rest = if (xrayMatch != null) rest0.removeRange(xrayMatch.range) else rest0
        val text = rest.trim()
        val head = MEDIA_HEAD.find(text)
        val prompt = (if (head != null) text.substring(head.range.last + 1).replace(ANY_CLOSE_TAG, "") else text)
            .trim()
        if (prompt.isEmpty() || isPromptPlaceholder(prompt)) return null
        val video = if (head != null) head.groupValues[1].equals("video", ignoreCase = true) else type == WX_MSG_VIDEO
        return ParsedMedia(if (video) WX_MSG_VIDEO else WX_MSG_IMAGE, prompt, declare.orEmpty(), xrayPrompt)
    }

    /**
     * The media items of a moments post's body and the words left between them. Each
     * `[img_Declare]简述[/img_Declare][image]prompt[/image]` (the declare optional; videos the
     * same with `video`) is taken out in order of appearance; the remainder is the post's text.
     *
     * A prompt is closed by a closing tag on its own line, or else runs to the end of that
     * line. One exception: a line break right after the opening tag. A model that lays its tags
     * out the way an image-prompt world book's examples do writes the prompt on the lines after
     * `[image]` — with nothing on the tag's own line, it is read on up to its closing tag.
     */
    fun parseInlineMedia(body: String): Pair<List<ParsedMedia>, String> {
        val media = mutableListOf<ParsedMedia>()
        val spans = mutableListOf<IntRange>()
        var scanned = 0
        while (true) {
            val open = INLINE_MEDIA_OPEN.find(body, scanned) ?: break
            scanned = open.range.last + 1
            // The prompt starts after the tag's own spaces; its line ends at the first line break.
            var start = scanned
            while (start < body.length && (body[start] == ' ' || body[start] == '\t')) start++
            val lineEnd = body.indexOf('\n', start).let { if (it < 0) body.length else it }
            val closedOnLine = INLINE_CLOSE_TAG.find(body, start)?.takeIf { it.range.first < lineEnd }
            val (content, end) = when {
                closedOnLine != null -> body.substring(start, closedOnLine.range.first) to closedOnLine.range.last + 1
                // Nothing on the opening tag's line: the prompt lies on the lines after it, up to
                // its closing tag — which must come before the next opening tag.
                start >= lineEnd -> {
                    val nextOpen = INLINE_MEDIA_OPEN.find(body, scanned)
                    val close = INLINE_CLOSE_TAG.find(body, lineEnd)
                        ?.takeIf { nextOpen == null || it.range.first < nextOpen.range.first }
                    if (close == null) "" to lineEnd else body.substring(lineEnd, close.range.first) to close.range.last + 1
                }
                // Unclosed on its line: the prompt is what is left of the line.
                else -> body.substring(start, lineEnd) to lineEnd
            }
            val declare = MediaTagScanner.declareSpanBefore(body, open.range.first)
            spans += (declare?.range?.first ?: open.range.first) until end
            scanned = end
            val prompt = content.trim()
            if (prompt.isEmpty() || isPromptPlaceholder(prompt)) continue
            media += ParsedMedia(
                if (open.groupValues[1].equals("video", ignoreCase = true)) WX_MSG_VIDEO else WX_MSG_IMAGE,
                prompt,
                declare?.text.orEmpty(),
            )
        }
        if (spans.isEmpty()) return emptyList<ParsedMedia>() to body.trim()
        // The words between the items. A `|` / `｜` right next to an item is the older
        // `images="a|b"` format's separator written out of habit, not part of the post.
        val parts = mutableListOf<String>()
        var cursor = 0
        for (i in 0..spans.size) {
            val end = if (i < spans.size) spans[i].first else body.length
            var piece = body.substring(cursor, end)
            if (i > 0) piece = piece.trimStart().dropWhile { it == '|' || it == '｜' }.trimStart()
            if (i < spans.size) piece = piece.trimEnd().trimEnd('|', '｜').trimEnd()
            if (piece.isNotBlank()) parts += piece.trim()
            if (i < spans.size) cursor = spans[i].last + 1
        }
        return media to parts.joinToString(" ").replace(Regex("""\s+"""), " ").trim()
    }

    /** The `<wechat>` block of a reply: its body and what the opening tag declares. */
    data class ReplyBlock(
        val body: String,
        /** `date="yyyy-mm-dd"` of the tag (time of day 0); null when absent or not a date. */
        val date: ParsedTime?,
        /** [WX_CHAT_SINGLE] / [WX_CHAT_GROUP] read from `chatType`; null when absent. */
        val chatType: String?,
        /** `chatName` of the tag (the peer or the group); null when absent. */
        val chatName: String?,
    )

    // ----------------------------------------------------------------------
    // Moments blocks: <post> / <like> / <comment> lines of a <moments> block
    // ----------------------------------------------------------------------

    /**
     * One `<post id="7" author="…" time="…">text[img_Declare]…[/img_Declare][image]…[/image]</post>`
     * line of a moments block. [id] is the declared number of a new post; blank when the model
     * left it off (the assembler then numbers the post by its position among the batch).
     */
    data class ParsedMomentPost(
        val id: String,
        val author: String,
        val text: String,
        val time: ParsedTime?,
        /** The pictures / videos written in the body, then those of the older `images="a|b"` attribute. */
        val media: List<ParsedMedia>,
        /** 朋友圈「定位」（发帖协议可选 `location="…"` 属性）；null = 没带。 */
        val location: String? = null,
    )

    /** One `<like post="4" by="…"/>` line; [post] is the referenced post's number as written. */
    data class ParsedMomentLike(val post: String, val by: String)

    /**
     * One `<comment id="7.1" post="7" by="…" time="…" replyTo="7.1">text</comment>` line.
     * [id] is the declared comment number (`动态号.序号`); [replyTo] the answered comment's
     * number (blank = a direct comment on the post). Both are kept as written — the assembler
     * assigns the real numbers and keeps the written ones as aliases.
     */
    data class ParsedMomentComment(
        val id: String,
        val post: String,
        val by: String,
        val text: String,
        val time: ParsedTime?,
        val replyTo: String,
    )

    /** One `<moments>` block: everything the model wrote into it, in order. */
    data class MomentsBlock(
        val posts: List<ParsedMomentPost>,
        val likes: List<ParsedMomentLike>,
        val comments: List<ParsedMomentComment>,
    )

    private val MOMENTS_BLOCK = Regex("""<moments\b[^>]*>([\s\S]*?)</moments\s*>""", RegexOption.IGNORE_CASE)

    /** The first opening `<moments …>` tag, closed or not: the fallback of [extractMomentsBlocks]. */
    private val MOMENTS_OPEN = Regex("""<moments\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val MOMENT_POST = Regex("""<post\s*([^>]*)>([\s\S]*?)</post\s*>""", RegexOption.IGNORE_CASE)
    private val MOMENT_LIKE = Regex("""<like\s+([^>]*?)/?\s*>\s*(?:</like\s*>)?""", RegexOption.IGNORE_CASE)
    private val MOMENT_COMMENT = Regex("""<comment\s*([^>]*)>([\s\S]*?)</comment\s*>""", RegexOption.IGNORE_CASE)

    /** `HH:mm` (same day) or `yyyy-MM-dd HH:mm` (also `/`); null when neither. */
    private fun momentTime(raw: String?): ParsedTime? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        val dated = Regex("""(\d{1,4})[-/.](\d{1,2})[-/.](\d{1,2})[ T]+(\d{1,2}):(\d{2})""").find(text)
        if (dated != null) {
            return parsedTime(
                dated.groupValues[1].toInt(), dated.groupValues[2].toInt(), dated.groupValues[3].toInt(),
                dated.groupValues[4].toInt(), dated.groupValues[5].toInt(),
            )
        }
        val bare = Regex("""(\d{1,2}):(\d{2})""").find(text) ?: return null
        return parsedTime(0, 0, 0, bare.groupValues[1].toInt(), bare.groupValues[2].toInt())
    }

    /** Every `<moments>` block of a text, in order (phone requests and story floors share it). */
    fun extractMomentsBlocks(reply: String): List<MomentsBlock> {
        val withoutThink = THINK_BLOCK.replace(reply, " ")
        val bodies = MOMENTS_BLOCK.findAll(withoutThink).map { it.groupValues[1] }.toList()
        // No closed block but an opening tag: the model left the closer off, or the reply was
        // cut. From that tag to the end is the feed — post/like/comment scanners read it the
        // same way, and stray lines inside are ignored as they always were.
        val allBodies = if (bodies.isEmpty()) {
            MOMENTS_OPEN.find(withoutThink)?.let { listOf(withoutThink.substring(it.range.last + 1)) } ?: emptyList()
        } else bodies
        return allBodies.map { raw ->
            val body = CURRENT_TIME_TAG.replace(raw, " ")
            val posts = mutableListOf<ParsedMomentPost>()
            val likes = mutableListOf<ParsedMomentLike>()
            val comments = mutableListOf<ParsedMomentComment>()
            for (post in MOMENT_POST.findAll(body)) {
                val attrs = blockAttrs(post.groupValues[1])
                val author = attrs["author"]?.trim().orEmpty()
                // A post needs its words: pictures alone are not a post.
                val (media, text) = parseInlineMedia(post.groupValues[2])
                if (author.isEmpty() || text.isEmpty()) continue
                // `images="a|b"` is what earlier built-in prompts asked for; a user's own
                // preset may still write it.
                val older = attrs["images"]?.split('|', '｜')
                    ?.map { it.trim() }?.filter { it.isNotEmpty() }
                    ?.map { ParsedMedia(WX_MSG_IMAGE, it, "") }.orEmpty()
                posts += ParsedMomentPost(
                    attrs["id"].orEmpty().trim().removePrefix("#"),
                    author, text, momentTime(attrs["time"]), media + older,
                    attrs["location"]?.trim()?.takeIf { it.isNotEmpty() },
                )
            }
            for (like in MOMENT_LIKE.findAll(body)) {
                val attrs = blockAttrs(like.groupValues[1])
                val post = attrs["post"]?.trim()?.removePrefix("#").orEmpty()
                val by = attrs["by"]?.trim().orEmpty()
                if (post.isEmpty() || by.isEmpty()) continue
                likes += ParsedMomentLike(post, by)
            }
            for (comment in MOMENT_COMMENT.findAll(body)) {
                val attrs = blockAttrs(comment.groupValues[1])
                val post = attrs["post"]?.trim()?.removePrefix("#").orEmpty()
                val by = attrs["by"]?.trim().orEmpty()
                val text = comment.groupValues[2].trim()
                if (post.isEmpty() || by.isEmpty() || text.isEmpty()) continue
                comments += ParsedMomentComment(
                    attrs["id"].orEmpty().trim().removePrefix("#"),
                    post, by, text, momentTime(attrs["time"]),
                    attrs["replyto"].orEmpty().trim().removePrefix("#"),
                )
            }
            MomentsBlock(posts, likes, comments)
        }.toList()
    }

    /** `name="value"` attributes of one moments line's opening tag (keys lower-cased). */
    private fun blockAttrs(raw: String): Map<String, String> =
        BLOCK_ATTR.findAll(raw).associate { it.groupValues[1].lowercase() to it.groupValues[2].trim() }

    /**
     * Reduce a raw model reply to its first `<wechat>` block: strip inlined thinking, read the
     * opening tag's attributes and keep the block's body (or the whole text when there is no
     * block). A story floor can hold several blocks — [extractReplyBlocks] reads them all.
     */
    fun extractReplyBlock(reply: String): ReplyBlock {
        val withoutThink = THINK_BLOCK.replace(reply, " ")
        WECHAT_BLOCK.find(withoutThink)?.let { return toReplyBlock(it) }
        // No closed block but an opening tag: the model left the closer off, or the reply was
        // cut. From that tag to the end is the block; read line by line instead, the tag
        // itself would become a message with no sender.
        WECHAT_OPEN.find(withoutThink)?.let { open ->
            return toReplyBlock(open.groupValues[1], unwrapJsonShell(withoutThink.substring(open.range.last + 1).trim()))
        }
        return ReplyBlock(unwrapJsonShell(withoutThink).trim(), null, null, null)
    }

    /** JSON 壳解析（模型自己打包的回复对象；宽松模式容忍尾逗号 / 未加引号的键）。 */
    private val shellJson = Json { ignoreUnknownKeys = true; isLenient = true }

    /** JSON 壳里当正文的字段名（按优先级）；都没有就不是壳，原样返回。 */
    private val SHELL_BODY_KEYS = listOf("reply", "response", "text", "content", "message")

    /**
     * 剥模型自己套的 JSON 壳（2026-12-25）。同会话的模块任务教过「只输出 JSON」，模型偶尔把
     * 一轮聊天回复也打包成 `{"reply": "[21:31] [文本]江棠: …", "decision": "[好友申请]同意：…",
     * "impression": "[印象]…"}`（正文键也见过写成 `response`——2026-12-30 加好友裁决实测）——
     * 不剥的话 `"reply"` / `"response"` 行会被当成正文、花括号行被当成两条消息进气泡。
     * 正文（可带 ``` 围栏）是 JSON 对象且含字符串 [SHELL_BODY_KEYS] 之一时，还原成行协议：
     * 正文字段排第一，其余字符串字段（decision / impression …）各占一行跟在后面，交给
     * 裁决器 / 印象解析照常消费；不是这种形态一律原样返回。
     */
    fun unwrapJsonShell(text: String): String {
        val trimmed = text.trim()
        if (!trimmed.startsWith("{") && !trimmed.startsWith("```")) return text
        val body = if (trimmed.startsWith("```")) {
            trimmed.substringAfter('\n').substringBeforeLast("```").trim()
        } else {
            trimmed
        }
        if (!body.startsWith("{")) return text
        val obj = runCatching { shellJson.parseToJsonElement(body) }.getOrNull() as? JsonObject ?: return text
        fun string(key: String): String? = (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val bodyKey = SHELL_BODY_KEYS.firstOrNull { string(it)?.isNotBlank() == true } ?: return text
        return buildString {
            append(string(bodyKey)!!.trim())
            for ((key, value) in obj) {
                if (key == bodyKey) continue
                val line = (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim() ?: continue
                if (line.isEmpty()) continue
                append('\n').append(line)
            }
        }
    }

    /** Every `<wechat>` block of a text, in order (a story floor may talk to several windows). */
    fun extractReplyBlocks(reply: String): List<ReplyBlock> =
        WECHAT_BLOCK.findAll(THINK_BLOCK.replace(reply, " ")).map { toReplyBlock(it) }.toList()

    /** An opening `<wechat …>` / `<moments>` tag (its name captured). */
    private val PHONE_BLOCK_OPEN = Regex("""<(wechat|moments)\b[^>]*>""", RegexOption.IGNORE_CASE)

    /**
     * Char ranges of a floor that the phone owns: the bodies of every closed `<wechat …>` /
     * `<moments>` block, plus a trailing open block without its close tag yet (a reply still
     * streaming, or a model that forgot the closer) — everything from that tag to the end.
     * Media tags inside these ranges belong to the phone: the story's media pipeline must not
     * generate them (the phone imports the block and generates there), while the occurrence
     * numbering still comes from the unmasked scan, so callers skip matches by position.
     */
    fun phoneBlockRanges(reply: String): List<IntRange> {
        val ranges = mutableListOf<IntRange>()
        for (match in WECHAT_BLOCK.findAll(reply)) match.groups[2]?.let { ranges += it.range }
        for (match in MOMENTS_BLOCK.findAll(reply)) match.groups[1]?.let { ranges += it.range }
        // Only the last open tag can be unclosed — earlier ones are inside blocks covered above.
        val lastOpen = PHONE_BLOCK_OPEN.findAll(reply).lastOrNull()
        if (lastOpen != null) {
            val name = lastOpen.groupValues[1].lowercase()
            val close = if (name == "moments") "</moments" else "</wechat"
            if (reply.indexOf(close, lastOpen.range.last, ignoreCase = true) < 0) {
                ranges += lastOpen.range.last + 1 until reply.length
            }
        }
        return ranges
    }

    private fun toReplyBlock(match: MatchResult): ReplyBlock =
        toReplyBlock(match.groupValues[1], unwrapJsonShell(match.groupValues[2].trim()))

    private fun toReplyBlock(rawAttrs: String, body: String): ReplyBlock {
        val attrs = BLOCK_ATTR.findAll(rawAttrs)
            .associate { it.groupValues[1].lowercase() to it.groupValues[2].trim() }
        val date = attrs["date"]?.let { BLOCK_DATE.find(it) }?.let { m ->
            parsedTime(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt(), 0, 0)
        }
        val chatType = attrs["chattype"]?.let { value ->
            when {
                value.contains('群') || value.equals("group", ignoreCase = true) -> WX_CHAT_GROUP
                value.contains('私') || value.contains('单') || value.equals("single", ignoreCase = true) -> WX_CHAT_SINGLE
                else -> null
            }
        }
        return ReplyBlock(body, date, chatType, attrs["chatname"])
    }

    /** The message lines of a reply: its `<wechat>` block body, or the whole text. */
    fun extractReplyBody(reply: String): String = extractReplyBlock(reply).body

    /**
     * Split a model reply into message lines. Blank lines, markdown fences and pure-decoration
     * lines are dropped. Every line is `[date time] [类型]发送人: 内容` (see [parseMessageLine]);
     * a time of day inherits the date of the block's opening tag. The older line forms (no type
     * tag, `[image]…[/image]` prompt lines without a sender) still parse.
     */
    fun parseLines(reply: String): List<ParsedLine> = parseBlock(extractReplyBlock(reply))

    /** 一条话题卡最多留多少字：超长的截断（模型偶尔写半句话进去）。 */
    private const val TOPIC_CARD_MAX_CHARS = 40

    /** 一轮回复最多收几张话题卡。 */
    private const val TOPIC_CARD_LIMIT = 4

    /**
     * 话题卡块（§8.6 通话互动增强）：模型在 `</wechat>` 之后另起一个 `<topics>` 块，
     * 每行一条「{{user}} 接下来可能说的话」。块是通话回复的顺风车，不是消息——
     * [parseBlock] 会把它整个剥掉（写进块内也不该变成气泡，未知行会被静默当成文本漏出来），
     * [extractTopicCards] 负责把它读出来。
     */
    private val TOPICS_BLOCK = Regex("""<topics\s*>([\s\S]*?)</topics\s*>""", RegexOption.IGNORE_CASE)

    /** 第一个还没关上的 `<topics …>`：模型忘了写收尾标签时，从它到末尾都算块内。 */
    private val TOPICS_OPEN = Regex("""<topics\b[^>]*>""", RegexOption.IGNORE_CASE)

    /** 行首的列表记号（`-` / `•` / `*`），读话题时剥掉。 */
    private val TOPIC_BULLET = Regex("""^[-•*]\s*""")

    /**
     * 一条回复里所有 `<topics>` 块的话题卡，按书写先后取前 [TOPIC_CARD_LIMIT] 条：空行忽略、
     * 行首列表记号剥掉、单条截到 [TOPIC_CARD_MAX_CHARS] 字。没有块（或块里没写东西）返回空。
     */
    fun extractTopicCards(reply: String): List<String> {
        val withoutThink = THINK_BLOCK.replace(reply, " ")
        val bodies = TOPICS_BLOCK.findAll(withoutThink).map { it.groupValues[1] }.toMutableList()
        if (bodies.isEmpty()) {
            TOPICS_OPEN.find(withoutThink)?.let { bodies += withoutThink.substring(it.range.last + 1) }
        }
        val out = mutableListOf<String>()
        for (body in bodies) {
            for (raw in body.lines()) {
                val line = raw.trim().trim('*', '`', '“', '”').trim()
                if (line.isEmpty()) continue
                if (BARE_BLOCK_TAG.containsMatchIn(line)) continue
                val topic = TOPIC_BULLET.replace(line, "").trim()
                if (topic.isEmpty()) continue
                out += topic.take(TOPIC_CARD_MAX_CHARS)
                if (out.size >= TOPIC_CARD_LIMIT) return out
            }
        }
        return out
    }

    /** The message lines of one already extracted block. */
    fun parseBlock(block: ReplyBlock): List<ParsedLine> {
        // The reply's "time when over" line is read by [extractCurrentTime], never a message.
        // 话题卡块同理（§8.6）：整个剥掉再逐行读——即使模型把 <topics> 写进了 <wechat> 块内，
        // 它的行也不会变成气泡（双保险）。
        val body = CURRENT_TIME_TAG.replace(TOPICS_BLOCK.replace(block.body, " "), " ")
        if (body.isBlank()) return emptyList()
        val out = mutableListOf<ParsedLine>()
        for (raw in foldMediaLineBreaks(body)) {
            var line = raw.trim()
            if (line.isEmpty()) continue
            if (line.length >= 2 && (line.startsWith("```") || line.startsWith("---"))) continue
            // Strip wrapping markdown bold/quotes the model may add.
            line = line.trim('*', '"', '“', '”', '`').trim()
            if (line.isEmpty()) continue
            val stamped = splitTimePrefix(line)
            var time = stamped.first
            line = stamped.second.trim()
            if (line.isEmpty()) continue
            // A block tag on a line of its own is structure, never a message — even with a
            // stamp in front of it.
            if (BARE_BLOCK_TAG.containsMatchIn(line)) continue
            // Any other standalone wrapper tag (`<game>`, `</game>`, `<location>` …) likewise.
            if (STANDALONE_TAG_LINE.matches(line)) continue
            val blockDate = block.date
            if (time != null && blockDate != null && time.year == 0 && time.month == 0) {
                time = ParsedTime(blockDate.year, blockDate.month, blockDate.day, time.hour, time.minute)
            }
            parseMessageLine(line, time)?.let { parsed -> addParsed(out, parsed) }
        }
        return out
    }

    /** Continuation lines one picture / video message may take at most (a tag left open never runs off with the reply). */
    private const val MEDIA_LINE_FOLD_LIMIT = 12

    /** A line that opens with one of the media / declare tags, opening or closing. */
    private val MEDIA_TAG_LINE = Regex(
        """^\[/?\s*(?:image|img|video|img_Declare|video_Declare|pic_Declare)""",
        RegexOption.IGNORE_CASE,
    )

    private val MEDIA_PROMPT_OPEN = Regex("""\[(?:image|img|video)\]""", RegexOption.IGNORE_CASE)
    private val MEDIA_PROMPT_CLOSE = Regex("""\[/\s*(?:image|img|video)\s*\]""", RegexOption.IGNORE_CASE)
    private val DECLARE_OPEN = Regex("""(?:\[(?:img_Declare|video_Declare|pic_Declare)\]|<(?:img_Declare|video_Declare|pic_Declare)>)""", RegexOption.IGNORE_CASE)
    private val DECLARE_CLOSE = Regex("""(?:\[/\s*(?:img_Declare|video_Declare|pic_Declare)\s*\]|</\s*(?:img_Declare|video_Declare|pic_Declare)\s*>)""", RegexOption.IGNORE_CASE)

    /** The line, its time stamp removed (see [splitTimePrefix]). */
    private fun unstamped(line: String): String = splitTimePrefix(line).second.trimStart()

    /** A `[图片]` / `[视频]` message line, with or without a time stamp. */
    private fun isTypedMediaLine(line: String): Boolean {
        val tag = TYPE_TAG.find(unstamped(line)) ?: return false
        return TYPE_ALIASES[tag.groupValues[1].lowercase()].let { it == WX_MSG_IMAGE || it == WX_MSG_VIDEO }
    }

    /** Whether a declare or media tag opens in [text] and never closes. */
    private fun hasOpenMediaTag(text: String): Boolean =
        MEDIA_PROMPT_OPEN.findAll(text).count() > MEDIA_PROMPT_CLOSE.findAll(text).count() ||
            DECLARE_OPEN.findAll(text).count() > DECLARE_CLOSE.findAll(text).count() ||
            XRAY_OPEN_TAG.findAll(text).count() > XRAY_CLOSE_TAG.findAll(text).count()

    /** Whether the picture / video message [mediaLine] is whole: its prompt tag is closed. */
    private fun hasClosedPromptTag(mediaLine: String): Boolean =
        MEDIA_PROMPT_OPEN.findAll(mediaLine).count() <= MEDIA_PROMPT_CLOSE.findAll(mediaLine).count() &&
            MEDIA_PROMPT_CLOSE.containsMatchIn(mediaLine)

    /**
     * Whether [next] is one more piece of the picture / video message [mediaLine]: a tag it
     * opened is still unclosed, or the line opens with one of those tags — a closing tag, or
     * an opening one while the message's prompt tag is not closed yet. Once that tag is
     * closed the picture is whole: an opening tag after it is another line's.
     */
    private fun continuesMediaLine(mediaLine: String, next: String): Boolean {
        if (hasOpenMediaTag(mediaLine)) return true
        // 主画面行已闭合时，下一行若另起 [image_xray] / [xray] 标签仍属于同一帧（模型
        // 把透视提示词写到下一行的写法）；已带过透视段就不再把后续 xray 行并进来。
        if (XRAY_LINE_START.containsMatchIn(next)) return !XRAY_OPEN_TAG.containsMatchIn(mediaLine)
        if (!MEDIA_TAG_LINE.containsMatchIn(next)) return false
        return next.startsWith("[/") || !hasClosedPromptTag(mediaLine)
    }

    /**
     * The block body's lines with a picture / video message's line breaks folded back into
     * one line. A message is one line, but a model writing its tags the way an image-prompt
     * world book's examples lay them out breaks them across lines — `[img_Declare]`, the
     * description, `[/img_Declare]` and `[image]…[/image]` each on their own — which reads as
     * a picture whose prompt is `[img_Declare]`, then a senderless text, then a senderless
     * picture. So the lines after a `[图片]` / `[视频]` line are joined onto it while they
     * continue it ([continuesMediaLine]). A line with a time stamp (the next message), a
     * block or tag line, and a run past [MEDIA_LINE_FOLD_LIMIT] lines end the message.
     */
    internal fun foldMediaLineBreaks(body: String): List<String> {
        val out = mutableListOf<String>()
        // How many more lines the last output line, a picture / video message, still takes; 0 = none.
        var room = 0
        for (raw in body.lines()) {
            val line = raw.trim()
            val joins = room > 0 && line.isNotEmpty() && splitTimePrefix(line).first == null &&
                !line.startsWith("<") && !BARE_BLOCK_TAG.containsMatchIn(line) &&
                continuesMediaLine(out.last(), line)
            if (joins) {
                out[out.lastIndex] = out.last() + (if (line.startsWith("[")) "" else " ") + line
                room--
            } else {
                out += line
                room = if (isTypedMediaLine(line)) MEDIA_LINE_FOLD_LIMIT else 0
            }
        }
        return out
    }

    /**
     * A reply keeps at most [MAX_INNER_PER_REPLY] inner thoughts; beyond it the words survive
     * and the thought is dropped (a model that took the notation as an every-line habit would
     * otherwise fill the window with it).
     */
    private const val MAX_INNER_PER_REPLY = 2

    /**
     * One parsed line into the output, reading the inner-thought notation on text and voice
     * messages ([splitInnerThought]). A thought standing on its own line — nothing spoken, only
     * `[内心]…` — continues the previous text / voice message when it belongs to the same speaker
     * (a nameless line inherits them) and is dropped whole otherwise; so is a marker with
     * nothing on either side of it.
     */
    private fun addParsed(out: MutableList<ParsedLine>, parsed: ParsedLine) {
        // 动作行负载为空也不丢：它们不走文本的噪音过滤。
        if (parsed.action.isNotEmpty()) {
            out += parsed
            return
        }
        if (parsed.type != WX_MSG_TEXT && parsed.type != WX_MSG_VOICE) {
            out += parsed
            return
        }
        val (spoken, inner) = splitInnerThought(parsed.text)
        when {
            spoken.isEmpty() && inner.isEmpty() -> return // a marker alone on a line: noise
            spoken.isEmpty() -> {
                // A thought on its own line continues the previous text / voice message.
                val last = out.lastOrNull() ?: return
                if (last.type != WX_MSG_TEXT && last.type != WX_MSG_VOICE) return
                var thought = inner
                if (parsed.sender != null && parsed.sender != last.sender) return
                if (parsed.sender == null && last.sender != null) {
                    // The thought may carry the name (`[内心]林雨: …`): strip it when it names
                    // the same speaker; a different name (or a colon that is part of the words,
                    // read as a name) is not this speaker's thought — the line is dropped.
                    val split = splitSenderPrefix(inner)
                    when (split.first) {
                        null -> {}
                        last.sender -> thought = split.second
                        else -> return
                    }
                }
                out[out.lastIndex] = last.copy(inner = (last.inner + "\n" + thought).trim())
            }
            inner.isEmpty() -> out += parsed
            // Over the per-reply cap: the words survive, the thought is dropped — and the
            // marker with it (the raw text still carries it here).
            out.count { it.inner.isNotBlank() } >= MAX_INNER_PER_REPLY -> out += parsed.copy(text = spoken)
            else -> out += parsed.copy(text = spoken, inner = inner)
        }
    }

    /**
     * `<CurrentDateTime>2026-12-05 23:20:30</CurrentDateTime>`: a time a reply says it is over.
     * Accepted with `/` or `-` in the date, with or without seconds, tag name case-insensitive
     * (`current_time` / `currenttime` spellings too). The model now and then copies the Chinese
     * wording the prompts once used, so `2026年12月5日 23:20` and `12月5日 23:20` read the same —
     * a missing year falls back to the phone's current year ([extractCurrentTime]).
     */
    private val CURRENT_TIME_TAG = Regex(
        """<\s*(?:CurrentDateTime|current_time|currenttime)\s*>\s*""" +
            """(?:(?:(公元前|前|BC|B\.C\.)\s*)?(\d{1,4})\s*[-/.年]\s*)?""" +
            """(\d{1,2})\s*[-/.月]\s*(\d{1,2})\s*(?:日\s*|[ T]+)(\d{1,2}):(\d{2})(?::(\d{2}))?\s*<\s*/\s*\w+\s*>""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * A text without its `<wechat>` / `<moments>` blocks and time tags, for showing a story
     * floor to the model as plain story: the phone's own chat records and feed already hold
     * what those blocks said. An unclosed trailing moments block goes too — the closed-pass
     * above removes whole blocks, so any opening tag left in the text is one whose closer
     * never came, and everything from it on belongs to the feed.
     *
     * [keepTimeTags] keeps the `<CurrentDateTime>` tags: the time-inference request reads
     * floors with them (they are its evidence), while the phone's regular requests take the
     * time from `{{now}}` and must not see two.
     */
    fun stripWechat(text: String, keepTimeTags: Boolean = false): String {
        var out = MOMENTS_BLOCK.replace(WECHAT_BLOCK.replace(text, ""), "")
        if (!keepTimeTags) out = CURRENT_TIME_TAG.replace(out, "")
        val unclosed = MOMENTS_OPEN.find(out)
        if (unclosed != null) out = out.substring(0, unclosed.range.first)
        return out.replace(Regex("""\n{3,}"""), "\n\n").trim()
    }

    /**
     * A floor rewritten to carry exactly one time: every tag it had is gone first — the
     * reader keeps the newest of several, so an appended one would be shadowed by an older
     * tag left in place — then the new tag goes on its own line at the end. A blank floor
     * becomes the tag alone.
     */
    fun floorWithTimeTag(content: String, millis: Long): String {
        val body = removeAllTimeTags(content)
        val tag = timeTagText(millis)
        return if (body.isEmpty()) tag else "$body\n\n$tag"
    }

    /**
     * [floorWithTimeTag]'s first half: the floor with every time tag taken out. A tag that
     * stood on its own line leaves an empty line behind; the blank-line collapse and the
     * trim clear those without touching the story text.
     */
    fun removeAllTimeTags(text: String): String =
        CURRENT_TIME_TAG.replace(text, "").replace(Regex("""\n{3,}"""), "\n\n").trim()

    /**
     * 若楼层正文（忽略末尾空白）以时间标签收尾，返回该标签起点下标；否则 null。
     * 位置块回写（M1 2026-12-25）新增块要插在它之前，保证时间标签仍是最后一行。
     */
    fun trailingTimeTagStart(content: String): Int? {
        val trimmed = content.trimEnd()
        val last = CURRENT_TIME_TAG.findAll(trimmed).lastOrNull() ?: return null
        return if (last.range.last == trimmed.lastIndex) last.range.first else null
    }

    /**
     * The tag the phone reads ([CURRENT_TIME_TAG] / [extractCurrentTime]), in epoch millis on
     * the phone's calendar, as one line of text — the canonical form the app writes back.
     */
    fun timeTagText(millis: Long): String {
        // 古代世界观（2026-12-27）：用 java.time 的前推格里历，别用 Calendar/SimpleDateFormat
        // ——后者在 1582 年前走儒略历，会和解析侧差几天。年份不补前导零（698 而不是 0698，
        // 用户要求直接抹掉）；公元前显示成「前N」。
        val zoned = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault())
        val yearText = if (zoned.year <= 0) "前${1 - zoned.year}" else zoned.year.toString()
        return String.format(
            java.util.Locale.US,
            "<CurrentDateTime>%s-%02d-%02d %02d:%02d</CurrentDateTime>",
            yearText, zoned.monthValue, zoned.dayOfMonth, zoned.hour, zoned.minute,
        )
    }

    /**
     * The time a reply names as "now" once it is over ([CURRENT_TIME_TAG]), in epoch millis on
     * the phone's calendar. A reply may carry several tags; the newest valid one wins — a
     * malformed or implausible tag never shadows a good one. A tag with no year reads as the
     * phone's current year. Null when no tag parses into a real date.
     */
    fun extractCurrentTime(reply: String): Long? {
        // 没有年份的标签回落到系统年（少见兜底）。古代/架空世界观的标签都会带自己的数字年，
        // 这里不再把 2001 年以前当成"笔误"丢掉——公元 698 就是合法的负毫秒。
        val fallbackYear = Calendar.getInstance().get(Calendar.YEAR)
        val zone = ZoneId.systemDefault()
        return CURRENT_TIME_TAG.findAll(THINK_BLOCK.replace(reply, " "))
            .map { m ->
                runCatching {
                    val yearRaw = m.groupValues[2].toIntOrNull()
                    val year = when {
                        yearRaw == null -> fallbackYear
                        // 公元前 N 年 = ISO 前推格里历的 (1 - N) 年（ISO 有 0 年）。
                        m.groupValues[1].isNotBlank() -> 1 - yearRaw
                        else -> yearRaw
                    }
                    LocalDateTime.of(
                        year,
                        m.groupValues[3].toInt(),
                        m.groupValues[4].toInt(),
                        m.groupValues[5].toInt(),
                        m.groupValues[6].toInt(),
                        m.groupValues[7].toIntOrNull() ?: 0,
                    ).atZone(zone).toInstant().toEpochMilli()
                }.getOrNull()
            }
            .filterNotNull()
            .maxOrNull()
    }

    /**
     * The newest complete time a floor's `<wechat>` / `<moments>` blocks carry, in epoch millis.
     * Complete means a calendar date and a time of day: a wechat line's own date, else its
     * block's `date` plus the line's time of day; a moments line's full `time`, else its time
     * of day on the date of the floor's wechat blocks. A wechat block without `date`, a moments
     * line that has no date to borrow, and lines without a time (they take the floor's time
     * when imported) contribute nothing. Null when the blocks hold no complete time.
     *
     * A floor is dated by the newest of this and its time tags
     * ([WechatReplyAssembler.scanStoryTime]): a floor whose tag is missing or stale is still
     * dated by what its messages say.
     */
    fun latestBlockTime(reply: String): Long? {
        val text = THINK_BLOCK.replace(reply, " ")
        var latest: Long? = null
        var sharedDate: ParsedTime? = null
        val zone = ZoneId.systemDefault()
        fun offer(time: ParsedTime?) {
            if (time == null || time.year <= 0) return
            // java.time 前推格里历，和 [extractCurrentTime] 同一套历法；不再按 2001 下限丢古代时间。
            val millis = runCatching {
                LocalDateTime.of(time.year, time.month, time.day, time.hour, time.minute)
                    .atZone(zone).toInstant().toEpochMilli()
            }.getOrNull() ?: return
            if (latest == null || millis > latest!!) latest = millis
        }
        for (block in extractReplyBlocks(text)) {
            // The date every line of the block is read on; a block without one dates nothing.
            val date = block.date ?: continue
            if (sharedDate == null) sharedDate = date
            for (line in parseBlock(block)) {
                val time = line.time ?: continue
                offer(
                    if (time.month > 0) time.copy(year = if (time.year > 0) time.year else date.year)
                    else ParsedTime(date.year, date.month, date.day, time.hour, time.minute),
                )
            }
        }
        // A moments time of day alone has no date: the floor's wechat blocks lend theirs (a
        // full time needs no lender).
        for (moments in extractMomentsBlocks(text)) {
            for (post in moments.posts) offer(withDate(post.time, sharedDate))
            for (comment in moments.comments) offer(withDate(comment.time, sharedDate))
        }
        return latest
    }

    /**
     * A moments time on [date] when it carries no date of its own; null when it has neither
     * ([date] null = the floor's wechat blocks lend none).
     */
    private fun withDate(time: ParsedTime?, date: ParsedTime?): ParsedTime? {
        if (time == null) return null
        if (time.year > 0 && time.month > 0) return time
        if (date == null) return null
        return ParsedTime(date.year, date.month, date.day, time.hour, time.minute)
    }

    /**
     * Whether [text] is nothing but parenthesized / bracketed action — the kind of line a
     * video-call reply slips in place of a spoken line (`（屏幕一晃，画面切过来……）`). Such a
     * line must carry at least one bracket segment; a bare ellipsis or emoji stays speech.
     * Brackets may be nested; punctuation and whitespace outside them are ignored.
     */
    fun isActionOnlySpeech(text: String): Boolean {
        if (text.isBlank()) return false
        var depth = 0
        var sawBracket = false
        val rest = StringBuilder()
        for (ch in text) {
            when (ch) {
                '（', '(', '【', '[', '{', '｛' -> { depth++; sawBracket = true }
                '）', ')', '】', ']', '}', '｝' -> if (depth > 0) depth-- else return false
                else -> if (depth == 0) rest.append(ch)
            }
        }
        if (!sawBracket) return false
        return rest.all { it.isWhitespace() || it in "，,。.、；;：:…~～!！?？-—\"'“”‘’" }
    }

    /**
     * 通话回复里只有括号动作、没有台词的 `[视频通话]` 行修复：并进相邻的台词行，不留在通话里
     * 当一条静默气泡。括号动作统一放到台词前面（有后续台词就并到那条台词开头，没有后续就并到
     * 前一条台词开头）；整轮只有动作行时返回空列表（调用方按空回复处理）。非文本行（画面、
     * 动作行）原样保留；动作行附带的 `[内心]` 跟文本的内心合并。
     */
    fun mergeActionOnlyCallLines(lines: List<ParsedLine>): List<ParsedLine> {
        // 显式的 [视频通话·动作] 行是合法输出（2026-12-21 起 AI 可输出纯动作行），不参与合并。
        fun isSpeech(line: ParsedLine) =
            line.action.isEmpty() && line.act == null && line.type == WX_MSG_TEXT && !isActionOnlySpeech(line.text)
        val out = mutableListOf<ParsedLine>()
        val pending = mutableListOf<ParsedLine>()
        fun actionHead() = pending.joinToString("") { it.text.trim() }
        fun actionInner() = pending.mapNotNull { it.inner.takeIf(String::isNotBlank) }.joinToString("\n")
        fun mergeInto(target: ParsedLine) = target.copy(
            text = actionHead() + target.text.trimStart(),
            inner = listOf(target.inner, actionInner()).filter { it.isNotBlank() }.joinToString("\n"),
        )
        for (line in lines) {
            when {
                line.action.isEmpty() && line.act == null && line.type == WX_MSG_TEXT && isActionOnlySpeech(line.text) -> pending += line
                isSpeech(line) -> {
                    if (pending.isEmpty()) out += line else {
                        out += mergeInto(line)
                        pending.clear()
                    }
                }
                else -> out += line
            }
        }
        if (pending.isNotEmpty()) {
            val idx = out.indexOfLast { isSpeech(it) }
            if (idx >= 0) out[idx] = mergeInto(out[idx])
        }
        return out
    }

    /**
     * 通话回复是不是整轮没有一句说出口的台词：只有括号动作行和 / 或画面行。调用方据此
     * 重试一次，避免接通首轮只剩一条动作描写或一张画面。只有 `[挂断]` 等动作行的轮次、
     * 显式 `[视频通话·动作]` / `[视频通话·道具]` 行（合法输出）、以及带引用回复的轮次不算。
     */
    fun isCallReplyWithoutSpeech(lines: List<ParsedLine>): Boolean =
        lines.isNotEmpty() && lines.none { it.action.isNotEmpty() || it.act != null } &&
            lines.all {
                when (it.type) {
                    WX_MSG_IMAGE, WX_MSG_VIDEO -> true
                    WX_MSG_TEXT -> isActionOnlySpeech(it.text)
                    else -> false
                }
            }

    /**
     * One body line (time stamp already removed) as a message.
     *
     * With a type tag the rest is `发送人: 内容` and the content is read per type:
     *  - 文本: the text; `[图片]` / `[视频]`: the prompt and its summary ([parseMedia]); a
     *    line without a prompt is dropped;
     *  - 语音: what was said; 红包 / 转账: `金额元|留言`, a transfer to someone else in a group
     *    `收款人|金额元|说明`; 定位: `地点|地址`; 引用: `对方的名字: 原话|回复`.
     * Without a type tag the line is the older form: a text line with an optional sender, or an
     * English `[image]` / `[video]` prompt line that has no sender of its own.
     */
    private fun parseMessageLine(line: String, time: ParsedTime?): ParsedLine? {
        // 动作行先于消息类型行判断：它们不产生消息，负载原样带走（名字列表等）。
        val actionMatch = ACTION_TAG.find(line)
        if (actionMatch != null) {
            val kind = ACTION_ALIASES[actionMatch.groupValues[1].lowercase()] ?: return null
            return ParsedLine(null, actionMatch.groupValues[2].trim(), WX_MSG_TEXT, time, action = kind)
        }
        val tagMatch = TYPE_TAG.find(line)
        if (tagMatch != null) {
            val rawTag = tagMatch.groupValues[1].lowercase()
            val type = TYPE_ALIASES[rawTag] ?: WX_MSG_TEXT
            val split = splitSenderPrefix(line.substring(tagMatch.range.last + 1).trim())
            val content = split.second.trim()
            if (content.isEmpty()) return null
            if (type == WX_MSG_IMAGE || type == WX_MSG_VIDEO) {
                val media = parseMedia(content, type) ?: return null
                return ParsedLine(
                    split.first, media.tag, media.type, time,
                    declare = media.declare, xrayPrompt = media.xrayPrompt,
                )
            }
            // 道具行（[视频通话·道具]）：负载是 `[prop:名]` 或 `[prop:名:次数]`；模型漏写标签
            // 时整段内容当道具名兜底。也容忍模型把道具写成动作行（[视频通话·动作] + [prop:]）。
            if (rawTag == "视频通话·道具" || rawTag == "视频通话·动作") {
                val prop = PROP_TAG.find(content)
                if (prop != null) {
                    val name = prop.groupValues[1].trim()
                    val count = prop.groupValues[2].takeIf { it.isNotEmpty() }?.let { ":" + it }.orEmpty()
                    return ParsedLine(split.first, prop.value, WX_MSG_TEXT, time, act = WX_CALL_ACT_PROP_PREFIX + name + count)
                }
                if (rawTag == "视频通话·道具") {
                    return ParsedLine(split.first, content, WX_MSG_TEXT, time, act = WX_CALL_ACT_PROP_PREFIX + content)
                }
                // 纯动作行：内容原样进上下文（一般是括号动作句），胶囊按原文渲染。
                val body = content.replace(ANY_CLOSE_TAG, "").trim()
                if (body.isEmpty()) return null
                return ParsedLine(split.first, body, WX_MSG_TEXT, time, act = WX_CALL_ACT_LINE)
            }
            // 模型在通话里把画面行也写成台词标签（[视频通话]、[视频通话·语音] 或旧名
            // [视频通话·文本]）：内容带 declare / 媒体标签时按画面行解析（2026-12-18 实测）。
            if ((rawTag == "视频通话" || rawTag == "视频通话·语音" || rawTag == "视频通话·文本") &&
                looksLikeMediaContent(content)
            ) {
                val media = parseMedia(content, WX_MSG_IMAGE) ?: return null
                return ParsedLine(
                    split.first, media.tag, media.type, time,
                    declare = media.declare, xrayPrompt = media.xrayPrompt,
                )
            }
            // A matching closing tag (`[/语音]`) is accepted and dropped.
            val body = content.replace(ANY_CLOSE_TAG, "").trim()
            if (body.isEmpty()) return null
            return buildTyped(type, split.first, body, time)
        }
        // Older form: a media tag (its declare in front) opens the line and has no sender prefix.
        val bare = MediaTagScanner.takeLeadingDeclare(line).second.trimStart()
        if (MEDIA_HEAD.containsMatchIn(bare)) {
            val media = parseMedia(line, WX_MSG_IMAGE) ?: return null
            return ParsedLine(null, media.tag, media.type, time, declare = media.declare)
        }
        val split = splitSenderPrefix(line)
        val content = split.second.trim()
        if (content.isEmpty()) return null
        return ParsedLine(split.first, content, WX_MSG_TEXT, time)
    }

    /** Whether [content] opens with a media declare or prompt tag (a frame line, not speech). */
    private fun looksLikeMediaContent(content: String): Boolean {
        // 跳过台词前面的一个或多个动作中括号 [动作/神态]（2026-12-22）：它们只是显示内容，
        // 不该因为其后的文字/标签被当成画面行。
        var body = content
        while (true) {
            val actionEnd = leadingActionEnd(body)
            if (actionEnd <= 0) break
            body = body.substring(actionEnd).trimStart()
        }
        val (declare, rest) = MediaTagScanner.takeLeadingDeclare(body)
        return declare != null || MEDIA_HEAD.containsMatchIn(rest.trimStart())
    }

    /** Content of a typed line, read per message type (pictures and videos are read by [parseMedia]). */
    private fun buildTyped(type: String, sender: String?, content: String, time: ParsedTime?): ParsedLine? {
        val parts = content.split('|', '｜').map { it.trim() }
        return when (type) {
            WX_MSG_VOICE -> ParsedLine(sender, content, type, time)
            WX_MSG_REDPACKET -> {
                // `金额元|份数|留言`；份数是群聊拼手气用的，必须带「份」或「个」（`8.88元|3份|沾沾喜气`），
                // 裸数字不算份数（留言「520」是常见彩蛋）。没有份数时留言从第二段起。
                val amount = amountOf(parts.getOrNull(0))
                val count = packetCountOf(parts.getOrNull(1))
                ParsedLine(
                    sender, "", type, time,
                    amount = amount,
                    count = count,
                    note = when {
                        amount.isEmpty() && parts.size == 1 -> parts.joinToString("|")
                        count > 0 -> parts.drop(2).joinToString("|")
                        else -> parts.drop(1).joinToString("|")
                    }.trim(),
                )
            }
            WX_MSG_TRANSFER -> {
                // `收款人|金额元|说明` (a transfer to someone else) or `金额元|说明`.
                val toSomeone = parts.size >= 2 && amountOf(parts[0]).isEmpty() && amountOf(parts[1]).isNotEmpty()
                if (toSomeone) {
                    ParsedLine(
                        sender, "", type, time,
                        amount = amountOf(parts[1]),
                        note = parts.drop(2).joinToString("|").trim(),
                        targetName = parts[0],
                    )
                } else {
                    val amount = amountOf(parts.getOrNull(0))
                    ParsedLine(
                        sender, "", type, time,
                        amount = amount,
                        note = (if (amount.isEmpty() && parts.size == 1) parts else parts.drop(1)).joinToString("|").trim(),
                    )
                }
            }
            WX_MSG_LOCATION -> ParsedLine(
                sender, "", type, time,
                targetName = parts.getOrNull(0).orEmpty(),
                note = parts.drop(1).joinToString("|").trim(),
            )
            WX_MSG_QUOTE -> {
                val bar = content.indexOfFirst { it == '|' || it == '｜' }
                val quoted = splitSenderPrefix((if (bar >= 0) content.substring(0, bar) else "").trim())
                val replyText = (if (bar >= 0) content.substring(bar + 1) else content).trim()
                ParsedLine(
                    sender, replyText, type, time,
                    quoteSender = quoted.first,
                    quoteText = quoted.second.trim(),
                )
            }
            else -> ParsedLine(sender, content, WX_MSG_TEXT, time)
        }
    }

    /** `66.66元` / `¥500` → "66.66" / "500"; blank when there is no number. */
    private fun amountOf(raw: String?): String = raw?.let { AMOUNT.find(it)?.value }.orEmpty()

    /** `3份` / `3个` → 3；其他（含裸数字、留言）→ 0。 */
    private fun packetCountOf(raw: String?): Int =
        raw?.let { PACKET_COUNT.find(it)?.groupValues?.get(1)?.toIntOrNull() } ?: 0

    /** 红包负载里第二段的份数写法：1~3 位数字 + 「份」或「个」。 */
    private val PACKET_COUNT = Regex("""^(\d{1,3})\s*(?:份|个)$""")

    /** Split an optional leading `名字: ` off [line]; the name is null when there is none. */
    private fun splitSenderPrefix(line: String): Pair<String?, String> {
        val m = SENDER_PREFIX.find(line) ?: return null to line
        val name = m.groupValues[1].trim()
        // `12: 30` style fragments and bare numbers are text, not speakers.
        if (name.isEmpty() || name.all { it.isDigit() }) return null to line
        return name to line.substring(m.range.last + 1).trim()
    }

    /**
     * Split an optional leading time stamp off [line]. The stamp is null and the line is left
     * untouched when there is none or when it is not a real time (`[25:00]`).
     */
    private fun splitTimePrefix(line: String): Pair<ParsedTime?, String> {
        TIME_BRACKETED.find(line)?.let { m ->
            val time = parsedTime(
                year = m.groupValues[1].toIntOrNull() ?: 0,
                month = m.groupValues[2].toIntOrNull() ?: m.groupValues[4].toIntOrNull() ?: 0,
                day = m.groupValues[3].toIntOrNull() ?: m.groupValues[5].toIntOrNull() ?: 0,
                hour = m.groupValues[6].toInt(),
                minute = m.groupValues[7].toInt(),
            )
            // An impossible date keeps the time of day; an impossible time is no stamp at all.
            val hour = m.groupValues[6].toInt()
            val minute = m.groupValues[7].toInt()
            val stamp = time ?: if (hour in 0..23 && minute in 0..59) ParsedTime(hour = hour, minute = minute) else null
            return stamp to if (stamp == null) line else line.substring(m.range.last + 1)
        }
        TIME_BARE_DATED.find(line)?.let { m ->
            return parsedTime(0, m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt(), m.groupValues[4].toInt()) to
                line.substring(m.range.last + 1)
        }
        TIME_BARE.find(line)?.let { m ->
            return parsedTime(0, 0, 0, m.groupValues[1].toInt(), m.groupValues[2].toInt()) to
                line.substring(m.range.last + 1)
        }
        return null to line
    }

    /** [month]/[day] are 0 when the stamp carried no date; null when a field is not a real time. */
    private fun parsedTime(year: Int, month: Int, day: Int, hour: Int, minute: Int): ParsedTime? {
        if (hour !in 0..23 || minute !in 0..59) return null
        val noDate = month == 0 && day == 0
        if (!noDate && (month !in 1..12 || day !in 1..31)) return null
        return ParsedTime(year, month, day, hour, minute)
    }

    /**
     * Turn a parsed `[date time]` prefix into epoch millis on the phone clock. Missing fields
     * come from [now]; a stamped time far ahead of the clock (beyond [AHEAD_TOLERANCE_MS]) means
     * the model meant the previous day (`HH:mm`) or the previous year (`MM-dd HH:mm`); the
     * result never precedes [prev] (the message before it in the same reply), so one reply
     * stays monotonic.
     */
    fun resolveMessageTime(time: ParsedTime?, now: Long, prev: Long): Long {
        // prev = 0 表示「上一行没有时间」；不能用它和古代负毫秒取 max，否则一行的古代时间
        // 会被 0（1970）顶掉。
        if (time == null) return if (prev != 0L) maxOf(now, prev) else now
        // java.time 前推格里历（2026-12-27）：YearMonth 自己会裁月末，古代年份与
        // extractCurrentTime / timeTagText 同一套历法，不再被 Calendar 的儒略历拖偏几天。
        val zone = ZoneId.systemDefault()
        val base = Instant.ofEpochMilli(now).atZone(zone)
        val year = if (time.year > 0) time.year else base.year
        val month = if (time.month > 0) time.month else base.monthValue
        val day = if (time.month > 0) {
            time.day.coerceIn(1, java.time.YearMonth.of(year, month).lengthOfMonth())
        } else {
            base.dayOfMonth
        }
        fun at(y: Int, m: Int, d: Int): Long =
            LocalDateTime.of(y, m, d, time.hour, time.minute).atZone(zone).toInstant().toEpochMilli()
        var result = at(year, month, day)
        // A stamped time a little ahead of the clock is this reply running past "now": kept as
        // written. Only one far ahead is read as an earlier day or pinned to now.
        if (result - now > AHEAD_TOLERANCE_MS) {
            when {
                // A time of day that is still ahead of us belongs to yesterday.
                time.year == 0 && time.month == 0 -> {
                    result = at(year, month, day)
                        .let { java.time.Instant.ofEpochMilli(it).atZone(zone).minusDays(1).toInstant().toEpochMilli() }
                }
                // A month-day that is still ahead of us belongs to last year.
                time.year == 0 -> {
                    val y = year - 1
                    result = at(y, month, day.coerceIn(1, java.time.YearMonth.of(y, month).lengthOfMonth()))
                }
                // A full date in the future: the model guessed wrong, pin it to now.
                else -> result = now
            }
        }
        // One reply never goes backwards (a stamp earlier than the line before it is a slip).
        if (prev != 0L && result < prev) result = prev
        return result
    }

    /**
     * How far a story block's dated lines move forward when the model dated its opening tag
     * with the evening the scene started in but wrote the lines after midnight
     * (`date="2026-10-30"` with `[00:03]`): the block then lands the day before the message
     * it answers. One day only when the block's first dated line is earlier than the window's
     * last message ([lastMessageMillis]) AND one day later lies between that message and the
     * floor's own end ([floorTime]); zero otherwise.
     */
    fun midnightShiftMs(lines: List<ParsedLine>, lastMessageMillis: Long, floorTime: Long): Long {
        if (lastMessageMillis == 0L) return 0L
        val first = lines.firstNotNullOfOrNull { it.time }?.takeIf { it.month > 0 } ?: return 0L
        val at = Calendar.getInstance()
        at.isLenient = false
        at.clear()
        at.timeInMillis = floorTime
        if (first.year > 0) at.set(Calendar.YEAR, first.year)
        at.set(Calendar.MONTH, first.month - 1)
        at.set(Calendar.DAY_OF_MONTH, first.day.coerceIn(1, at.getActualMaximum(Calendar.DAY_OF_MONTH)))
        at.set(Calendar.HOUR_OF_DAY, first.hour)
        at.set(Calendar.MINUTE, first.minute)
        val start = runCatching { at.timeInMillis }.getOrNull() ?: return 0L
        if (start >= lastMessageMillis) return 0L
        at.add(Calendar.DAY_OF_MONTH, 1)
        val shifted = runCatching { at.timeInMillis }.getOrNull() ?: return 0L
        // The shift only exists to put the block back after the message it answers, inside
        // the floor: a block still earlier after it (a flashback) is left as written.
        return if (shifted in lastMessageMillis..floorTime) shifted - start else 0L
    }

    data class ParsedContact(
        val nickname: String,
        /**
         * 备注。AI 生成联系人不再产出备注（JSON 协议不要求、解析时忽略模型写的 remark；
         * 旧 5 列文本行的备注字段也忽略）——备注只由用户在联系人资料页手填，没填不影响功能。
         * 字段保留是为了与 [WxContact.remark] 对齐，生成路径恒为空。
         */
        val remark: String = "",
        val gender: String,
        val relation: String,
        val persona: String,
        /** JSON 协议解析出的结构化档案（旧 5 列文本行 = null，调用方回落 relationToMe/bio）。 */
        val profile: WxNearbyProfile? = null,
        /** JSON 协议附带的头像生图提示词（旧文本行没有）。 */
        val avatarPrompt: String = "",
        /** 人群底色字段（保留兼容旧存档）：JSON 里带 shade 就收，旧文本行没有，落 none。 */
        val shade: String = WX_SHADE_NONE,
    )

    data class ParsedAvatarPrompt(val nickname: String, val prompt: String)

    /**
     * Parse an avatar-prompt reply: one `[avatar=昵称]提示词[/avatar]` block per contact.
     * A missing close tag keeps the rest of the text up to the next block; blocks with an
     * empty name or prompt are dropped, duplicate names keep the first.
     */
    fun parseAvatarPrompts(reply: String): List<ParsedAvatarPrompt> {
        val out = mutableListOf<ParsedAvatarPrompt>()
        val starts = Regex("""\[avatar\s*[=＝]\s*([^\]]+)]""").findAll(reply).toList()
        for ((index, start) in starts.withIndex()) {
            val nickname = start.groupValues[1].trim()
            if (nickname.isEmpty()) continue
            val body = reply
                .substring(start.range.last + 1, starts.getOrNull(index + 1)?.range?.first ?: reply.length)
                .substringBefore("[/avatar]")
                .trim()
            if (body.isEmpty()) continue
            out += ParsedAvatarPrompt(nickname, body)
        }
        return out.distinctBy { it.nickname }
    }

    /**
     * Parse the AI contact generation reply. Two protocols:
     *  - JSON（统一档案新协议）：`{"contacts":[{…}]}`（也接受 `people` 键），每人复用附近的人
     *    的字段映射（[WechatNearbyGenerator.draftFromJson]）。名字只认 `name`（兼容 `nickname`
     *    别名）：它既是通讯录昵称又是联系人 id，必须是设定里的角色名；
     *  - 旧文本行：每行一个 `昵称|备注|性别|关系|人设`（全角 ｜ 也收；缺尾字段按空）。老用户
     *    的提示词槽位文本已固化，两套必须同时可解析；行格式没有昵称的丢弃。
     *
     * 两套协议都不收 AI 写的备注：备注只由用户在联系人资料页手填（[ParsedContact.remark]
     * 恒为空）。JSON 条目缺名字时丢弃而不是拿备注顶上——备注会变成 id（「妈」「江姐」），
     * 与正文 / 世界书里的角色名脱钩，备注还可能撞名。
     */
    fun parseContacts(reply: String): List<ParsedContact> {
        WechatNearbyGenerator.replyJsonObject(reply)?.let { obj ->
            val array = runCatching { obj["contacts"]?.jsonArray }.getOrNull()
                ?: runCatching { obj["people"]?.jsonArray }.getOrNull()
            if (array != null && array.isNotEmpty()) {
                val parsed = mutableListOf<ParsedContact>()
                for (element in array) {
                    val contactObj = element as? JsonObject ?: continue
                    val declaredName = jsonText(contactObj["name"]).ifBlank { jsonText(contactObj["nickname"]) }
                    if (declaredName.isEmpty()) continue
                    // draftFromJson 只读 name：模型写成 nickname 别名时补一份再走同一套解析。
                    val named = if (jsonText(contactObj["name"]).isEmpty()) {
                        JsonObject(contactObj + ("name" to JsonPrimitive(declaredName)))
                    } else {
                        contactObj
                    }
                    val draft = WechatNearbyGenerator.draftFromJson(named) ?: continue
                    parsed += ParsedContact(
                        nickname = draft.name,
                        remark = "",
                        // Draft.gender 是「男 / 女」中文；联系人档收 WX_GENDER_* 常量，转一次。
                        gender = normalizeGender(draft.gender),
                        relation = draft.profile.relationToMe,
                        persona = draft.profile.bio,
                        profile = draft.profile,
                        avatarPrompt = draft.avatarPrompt,
                        shade = draft.shade,
                    )
                }
                if (parsed.isNotEmpty()) return parsed.distinctBy { it.nickname }
            }
        }
        val out = mutableListOf<ParsedContact>()
        for (raw in reply.lines()) {
            val line = raw.trim().trim('*', '`').trim()
            if (line.isEmpty()) continue
            if (line.contains("【") || line.startsWith("#") || line.startsWith("```")) continue
            // Drop lines the parser cannot read (often the model's preamble sentence).
            if (!line.contains('|') && !line.contains('｜')) continue
            val fields = line.split('|', '｜').map { it.trim() }
            val nickname = fields.getOrNull(0).orEmpty()
            if (nickname.isEmpty()) continue
            out += ParsedContact(
                nickname = nickname,
                remark = "",
                gender = normalizeGender(fields.getOrNull(2).orEmpty()),
                relation = fields.getOrNull(3).orEmpty().removeOptionalMarker(),
                persona = fields.getOrNull(4).orEmpty().removeOptionalMarker(),
            )
        }
        return out.distinctBy { it.nickname }
    }

    /** A JSON field's trimmed text; blank for missing or non-primitive values. */
    private fun jsonText(element: JsonElement?): String =
        runCatching { element?.jsonPrimitive?.content?.trim().orEmpty() }.getOrDefault("")

    private fun normalizeGender(value: String): String {
        val v = value.trim().lowercase()
        return when {
            v.startsWith("男") || v == "male" || v == "m" -> WX_GENDER_MALE
            v.startsWith("女") || v == "female" || v == "f" -> WX_GENDER_FEMALE
            else -> WX_GENDER_UNKNOWN
        }
    }
}

/** Marker suffixes like （无） / (none) become blank fields. */
private fun String.removeOptionalMarker(): String {
    val t = trim()
    if (t.isEmpty()) return ""
    val stripped = t.removeSurrounding("（", "）").removeSurrounding("(", ")").trim()
    return when (stripped.lowercase()) {
        "", "无", "没有", "暂无", "none", "null", "-", "—" -> ""
        else -> stripped
    }
}
