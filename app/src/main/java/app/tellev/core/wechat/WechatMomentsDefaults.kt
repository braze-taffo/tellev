package app.tellev.core.wechat

import app.tellev.core.wechat.WechatPromptRules.postExampleTemplate
import app.tellev.core.wechat.WechatPromptRules.postMediaRule
import app.tellev.core.wechat.WechatPromptRules.promptLines
import app.tellev.core.wechat.WechatPromptRules.stageRule

internal object WechatMomentsDefaults {
    /** The pictures / videos of the moments example's two new posts, per tier. */
    private fun momentsExampleMedia(tier: String): Pair<String, String> = when (normalizeTier(tier)) {
        WX_TIER_IMAGE -> "[img_Declare]吧台上的一杯威士忌，冰球慢慢化开[/img_Declare][image]a glass of whisky on a bar counter, an ice sphere slowly melting, dim warm light[/image]" +
            "[img_Declare]窗外雨夜的街景，霓虹映在湿漉漉的马路上[/img_Declare][image]night city street seen through a rain-streaked bar window, neon signs reflected on the wet road[/image]" +
            "[img_Declare]吧台角落打盹的橘猫，尾巴垂了下来[/img_Declare][image]an orange tabby cat curled up dozing on a bar stool, tail hanging down, dim warm light[/image]" to
            "[img_Declare]一桌冒着热气的家常菜，四菜一汤[/img_Declare][image]a table of home-cooked dishes with steam rising, four dishes and a soup, warm kitchen light[/image]"
        WX_TIER_VIDEO -> "[video_Declare]杯里的威士忌晃出一圈圈波纹，冰球贴着杯壁转[/video_Declare][video]whisky swirling slowly in a glass on a bar counter, an ice sphere rolling along the glass, cinematic[/video]" +
            "[video_Declare]窗外的雨夜街景，霓虹灯在雨里晕开[/video_Declare][video]night city street seen through a rain-streaked bar window, neon signs blooming in the rain[/video]" +
            "[video_Declare]吧台角落的橘猫翻了个身继续打盹[/video_Declare][video]an orange tabby cat on a bar stool rolling over and dozing on, dim warm light[/video]" to
            "[video_Declare]家常菜端上桌，热气往上冒[/video_Declare][video]home-cooked dinner dishes carried to a table, steam rising, warm kitchen light[/video]"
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
    fun initialMomentsPrompt(tier: String): String {
        val (post7Media, post8Media) = momentsExampleMedia(tier)
        return promptLines(
            listOf(
                "你在为 {{user}} 的微信朋友圈生成内容，扮演「联系人」里列出的角色们。微信里的当前时间是 {{now}}。请遵守：",
                "1. 整个回复由两部分组成：第一行是时间标签 <CurrentDateTime>2026-12-05 23:20</CurrentDateTime>，格式「yyyy-MM-dd HH:mm」，表示这一轮结束时的时间；其余是一个 <moments>…</moments> 块。块以单独一行 </moments> 结束：最后一条动态或互动写完后必须紧接它，不能省略。除此之外不得输出任何文字（禁止前言后语、旁白或解释）。",
                """2. <moments> 块内可以有三种行：""",
                """- <post id="编号" author="联系人名字" time="2026-12-05 22:10">动态文字${postExampleTemplate(tier)}</post>：发一条新动态。""" +
                    "id 写这条新动态的编号：朋友圈现状末尾写了「本次新发的动态编号从 #几 起」，第一条新动态用它，第二条加 1，依此类推。" +
                    "author 必须一字不差取自联系人名单；time 可省略（默认当前时间），必须晚于或等于「上次刷新朋友圈」的时间、不能晚于当前时间。" +
                    postMediaRule(tier, "朋友圈现状"),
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
                "格式示例（名字、时间和内容只是示意。这个示例假设：上面朋友圈现状的最后一条是 #6，所以本次新发的动态编号从 #7 起；现状里的 #3 是江棠阿姨的动态，它下面已有评论 3.1、3.2）：",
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
}
