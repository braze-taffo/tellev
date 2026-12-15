package app.tellev.core.wechat

internal object WechatPromptRules {
    /** The prompt text of [lines], in order. */
    fun promptLines(lines: List<String>): String = lines.joinToString("\n")

    /**
     * What a picture / video's Chinese description and English prompt must cover: who is in it,
     * hair, clothing and how much it leaves bare, what they are doing, their expression — the
     * prompt is what the generator reads, so a vague one comes out as a faceless body.
     */
    const val MEDIA_CONTENT_RULE =
        "- 中文描述要写全画面：人物是谁（名字或身份）、发型发色、穿了什么、暴露程度、在做什么、表情神态；" +
            "纯风景、宠物、物品、食物就写画面本身。英文提示词把这些要素同样写全——app 靠它生成图，写得笼统人就面目模糊。"

    /**
     * The last rule of the single and group chat prompts alike, in every content tier. Left to
     * itself a model reads "night" as the cue to send the user to bed and to close the turn
     * with goodnight — a caring habit that reads as a nurse, not as someone who wants the user.
     * So the rule gives it what it assumed wrong, the ban, the one case where goodnight is
     * right, and what to end a turn with instead; the same ban in short form is the last thing
     * the model reads before writing (the chat reply reminder).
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
        "像真人打字：一句话可以拆成两三条连发（「我跟你说」「今天那个客户」「真的气死我了」），" +
            "别每条都是完整工整的一段；时间戳不必均匀，中途去忙别的、隔十几分钟再回并交代一句，都很正常。" +
            "不要每条消息都套同一种句式。"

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
        WX_TIER_IMAGE ->
            "[img_Declare]图片1的中文简述[/img_Declare][image]英文提示词1[/image][img_Declare]图片2的中文简述[/img_Declare][image]英文提示词2[/image]"
        WX_TIER_VIDEO ->
            "[video_Declare]视频1的中文简述[/video_Declare][video]英文提示词1[/video][video_Declare]视频2的中文简述[/video_Declare][video]英文提示词2[/video]"
        else -> ""
    }

    /**
     * What a `<post>` holds after its text, per tier. [feedName] is where the model reads the
     * posts that exist already (the phone's 【朋友圈现状】, the story's `{{wxMoments}}`).
     */
    fun postMediaRule(tier: String, feedName: String): String {
        fun tags(vararg names: String) = names.joinToString("、") { "[$it]" }
        fun noMedia(kind: String, vararg names: String) =
            "这个版本不配$kind：不要写 ${tags(*names)}；${feedName}里已有的${kind}是以前配的，不要模仿。"
        return when (normalizeTier(tier)) {
            WX_TIER_IMAGE ->
                "标签内先写动态文字（必须有，不能只发图）；联系人的动态大多配图：接在动态文字后面，每条动态配 1~3 张不等，按内容定，不要每条都一样多（偶尔也可以不配）。" +
                    "每张图是一组：[img_Declare]画面里谁在做什么[/img_Declare] 紧跟 [image]英文生图提示词[/image]。" +
                    MEDIA_CONTENT_RULE.drop(2) +
                    "配多张就一组接一组直接挨着写，中间不要加 | 或任何分隔符。" +
                    noMedia("视频", "video_Declare", "video")
            WX_TIER_VIDEO ->
                "标签内先写动态文字（必须有，不能只发视频）；联系人的动态大多配视频：接在动态文字后面，每条动态配 1~3 段不等，按内容定，不要每条都一样多（偶尔也可以不配）。" +
                    "每段视频是一组：[video_Declare]画面里谁在做什么[/video_Declare] 紧跟 [video]英文视频提示词[/video]。" +
                    MEDIA_CONTENT_RULE.drop(2) +
                    "配多段就一组接一组直接挨着写，中间不要加 | 或任何分隔符。" +
                    noMedia("图片", "img_Declare", "image")
            else ->
                "标签内只写动态文字（必须有，不能是空的）。这个版本不配图也不配视频：不要写 ${tags("img_Declare", "image", "video_Declare", "video")}；" +
                    "${feedName}里已有的图片、视频是以前配的，不要模仿。"
        }
    }
}
