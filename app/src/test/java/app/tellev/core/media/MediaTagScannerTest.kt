package app.tellev.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaTagScannerTest {

    private fun scan(
        text: String,
        regex: String = DEFAULT_MEDIA_TAG_REGEX,
        characterTags: Map<String, String> = emptyMap(),
        allowUnclosed: Boolean = true,
    ) = MediaTagScanner.scanMediaTags(text, regex, characterTags, allowUnclosed)

    @Test
    fun `paired tag extraction with multiline body`() {
        val tags = scan("hello\n[image]masterpiece,\n1girl, smile[/image]\nbye")
        assertEquals(1, tags.size)
        assertEquals("masterpiece,\n1girl, smile".replace(Regex("""\s+"""), " "), tags[0].rawPrompt)
        assertEquals("[image]masterpiece,\n1girl, smile[/image]", tags[0].originalTag)
    }

    @Test
    fun `unclosed tag falls back to inline branch`() {
        val tags = scan("look: [image]a girl under the sky\nnext line stays out")
        assertEquals(1, tags.size)
        assertEquals("a girl under the sky", tags[0].rawPrompt)
    }

    @Test
    fun `unclosed branch is disabled while streaming`() {
        assertEquals(0, scan("[image]half prompt", allowUnclosed = false).size)
        assertEquals(1, scan("[image]full[/image]", allowUnclosed = false).size)
    }

    @Test
    fun `empty pair body yields no tag`() {
        assertEquals(0, scan("[image]   [/image]").size)
    }

    @Test
    fun `html entities in prompt are decoded`() {
        val tags = scan("[image]a &quot;quoted&quot; &amp; b&#10;c[/image]")
        assertEquals(1, tags.size)
        assertEquals("a \"quoted\" & b c", tags[0].rawPrompt)
    }

    @Test
    fun `tag inside html attribute value is skipped`() {
        val text = "<span data-prompt=\"[image]poison[/image]\">body [image]real[/image]</span>"
        val tags = scan(text)
        assertEquals(1, tags.size)
        assertEquals("real", tags[0].rawPrompt)
    }

    @Test
    fun `literal tag inside html comment cannot swallow the first real tag`() {
        // Prompt notes write 「[image]内写中文长句」 inside a comment; a raw whole-text scan
        // used to pair that mention with the first real closer, the swallowed real tag was
        // dropped with the comment match, and every later slot shifted by one occurrence.
        val text = "<!-- 格式说明：[image]内写中文长句 -->正文一 [image]first prompt[/image] 正文二 [image]second[/image]"
        val tags = scan(text)
        assertEquals(2, tags.size)
        assertEquals("first prompt", tags[0].rawPrompt)
        assertEquals("second", tags[1].rawPrompt)
        assertEquals(text.indexOf("[image]first"), tags[0].matchIndex)
    }

    @Test
    fun `declare before a comment still associates with the tag after it`() {
        val text = "[img_Declare]近景简述[/img_Declare]<!-- 提示词注释：[image] 格式 -->[image]real prompt[/image]"
        val tags = scan(text)
        assertEquals(1, tags.size)
        assertEquals("近景简述", tags[0].declare)
    }

    @Test
    fun `tag inside think block is skipped`() {
        val text = "<think>output format: [image]prompt here[/image] required</think>\nbody [image]real[/image]"
        val tags = scan(text)
        assertEquals(1, tags.size)
        assertEquals("real", tags[0].rawPrompt)
    }

    @Test
    fun `unclosed think block swallows everything after it`() {
        val text = "<think>reasoning without closing tag\n[image]trapped[/image]"
        assertEquals(0, scan(text).size)
    }

    @Test
    fun `snake match from think mention cannot swallow the real body tag`() {
        // Think text mentions an unclosed [image]; a whole-text scan would pair it with the
        // body tag's closer and the body tag would never match (the plugin's "page 1 missing" bug).
        val text = "<think>必须输出 [image] 格式说明，例如 [image]xxx[/image] 结构</think>\n正文 [image]real prompt[/image]"
        val tags = scan(text)
        assertEquals(1, tags.size)
        assertEquals("real prompt", tags[0].rawPrompt)
    }

    @Test
    fun `reverse snake from unclosed body tag cannot swallow think closer mention`() {
        val text = "正文 [image]orphan prompt\n<think>反思示例 [/image] 不算数</think>"
        val tags = scan(text)
        assertEquals(1, tags.size)
        assertEquals("orphan prompt", tags[0].rawPrompt)
    }

    @Test
    fun `self closing think tag opens no range`() {
        val text = "<think/> [image]real[/image]"
        val tags = scan(text)
        assertEquals(1, tags.size)
    }

    @Test
    fun `duplicate prompts get occurrence-suffixed hashes`() {
        val tags = scan("[image]same prompt[/image] mid [image]same prompt[/image] [image]other[/image]")
        assertEquals(3, tags.size)
        assertEquals(tags[0].promptHash, tags[1].promptHash.substringBefore('#'))
        assertTrue(tags[1].promptHash.endsWith("#1"))
        assertEquals(0, tags[0].occurrence)
        assertEquals(1, tags[1].occurrence)
        assertEquals(2, tags[2].occurrence)
    }

    @Test
    fun `hash is computed on the character-tag-modified prompt`() {
        val tags = scan(
            "[image]Lisa smiles[/image]",
            characterTags = mapOf("Lisa" to "1girl, chestnut hair"),
        )
        assertEquals(1, tags.size)
        assertTrue(tags[0].characterTagsInjected)
        assertEquals("Lisa, 1girl, chestnut hair smiles", tags[0].modifiedPrompt)
        val expected = MediaPromptPipeline.promptHash(
            MediaPromptPipeline.normalizePrompt("Lisa, 1girl, chestnut hair smiles"),
        )
        assertEquals(expected, tags[0].promptHash)
    }

    @Test
    fun `declare block adjacent to tag is associated`() {
        val text = "[img_Declare]海边夕阳[/img_Declare]\n[image]sunset[/image]\ntext\n[image]other[/image]"
        val tags = scan(text)
        assertEquals(2, tags.size)
        assertEquals("海边夕阳", tags[0].declare)
        assertNull(tags[1].declare)
    }

    @Test
    fun `pic declare legacy format is supported`() {
        val text = "<pic_Declare>旧卡描述</pic_Declare> [image]prompt[/image]"
        val tags = scan(text)
        assertEquals(1, tags.size)
        assertEquals("旧卡描述", tags[0].declare)
    }

    private fun scanDeclare(
        text: String,
        names: List<String>,
    ) = MediaTagScanner.scanMediaTags(
        text,
        DEFAULT_MEDIA_TAG_REGEX,
        declarePattern = MediaTagScanner.declareRegexOf(names),
    )

    @Test
    fun `configured declare names capture bracket and angle forms`() {
        val text = "[img_desc]甲[/img_desc] [image]p1[/image] <img_desc>乙</img_desc> [image]p2[/image]"
        val tags = scanDeclare(text, listOf("img_desc"))
        assertEquals(2, tags.size)
        assertEquals("甲", tags[0].declare)
        assertEquals("乙", tags[1].declare)
    }

    @Test
    fun `declare capture is disabled with an empty name list`() {
        val tags = scanDeclare("[img_Declare]描述[/img_Declare] [image]p[/image]", emptyList())
        assertEquals(1, tags.size)
        assertNull(tags[0].declare)
    }

    @Test
    fun `configured names replace the legacy default, not add to it`() {
        // Only "desc" configured: legacy [img_Declare] is no longer captured.
        val tags = scanDeclare("[img_Declare]A[/img_Declare] [desc]B[/desc] [image]p[/image]", listOf("desc"))
        assertEquals(1, tags.size)
        assertEquals("B", tags[0].declare)
    }

    @Test
    fun `declare regex names are escaped and case-insensitive`() {
        // The dot must match itself (not _), and case is ignored.
        val text = "[IMG.DESC]hill[/IMG.DESC] [image]p[/image]"
        val tags = scanDeclare(text, listOf("img.desc"))
        assertEquals(1, tags.size)
        assertEquals("hill", tags[0].declare)
    }

    @Test
    fun `custom regex literal with flags is accepted`() {
        val tags = scan("x [pic]hello[/pic] y", regex = "/\\[pic\\][ \\t]*([\\s\\S]*?)[ \\t]*\\[\\/pic\\]/gi")
        assertEquals(1, tags.size)
        assertEquals("hello", tags[0].rawPrompt)
    }

    @Test
    fun `invalid regex yields no tags`() {
        assertEquals(0, scan("[image]x[/image]", regex = "/[unclosed/").size)
    }

    @Test
    fun `match index maps back to original coordinates`() {
        val text = "prefix <think>note [image]mention[/image]</think> tail [image]real[/image]"
        val tags = scan(text)
        assertEquals(1, tags.size)
        assertEquals(text.indexOf("[image]real"), tags[0].matchIndex)
        assertEquals("[image]real[/image]", tags[0].originalTag)
    }

    @Test
    fun `position zero tag is never treated as inside an html tag`() {
        val tags = scan("[image]first thing in message[/image]")
        assertEquals(1, tags.size)
    }

    private fun scanMulti(
        text: String,
        regexes: List<String> = listOf(DEFAULT_MEDIA_TAG_REGEX, DEFAULT_MEDIA_VIDEO_TAG_REGEX),
        characterTags: Map<String, String> = emptyMap(),
    ) = MediaTagScanner.scanMediaTagsMulti(text, regexes, characterTags, allowUnclosedBranch = true)

    @Test
    fun `multi scan merges image and video patterns in text order`() {
        val text = "[image]a[/image] mid [video]b[/video]"
        val tags = scanMulti(text)
        assertEquals(2, tags.size)
        assertEquals("a", tags[0].rawPrompt)
        assertEquals("b", tags[1].rawPrompt)
        assertEquals(text.indexOf("[image]a"), tags[0].matchIndex)
        assertEquals(text.indexOf("[video]b"), tags[1].matchIndex)
    }

    @Test
    fun `overlapping matches across patterns are dropped by index`() {
        // The image pattern also matches "[video]..." bodies' tags? No — but a custom
        // pattern matching a prefix of another match must not create two slots.
        val broad = """\[video\][\s\S]*"""
        val text = "[video]trailer[/video]"
        val tags = scanMulti(text, regexes = listOf(DEFAULT_MEDIA_VIDEO_TAG_REGEX, broad))
        assertEquals(1, tags.size)
    }

    @Test
    fun `occurrence numbering spans the merged list like the display scan`() {
        val text = "[image]one[/image] [video]two[/video] [image]three[/image]"
        val tags = scanMulti(text)
        assertEquals(3, tags.size)
        assertEquals(0, tags[0].occurrence)
        assertEquals(1, tags[1].occurrence)
        assertEquals(2, tags[2].occurrence)
    }

    @Test
    fun `multi scan keeps guards from the single-pattern scan`() {
        val text = "<think>[image]note[/image]</think> body [image]real[/image] [video]clip[/video]"
        val tags = scanMulti(text)
        assertEquals(2, tags.size)
        assertEquals("real", tags[0].rawPrompt)
        assertEquals("clip", tags[1].rawPrompt)
    }

    @Test
    fun `empty regex list yields no tags (fallback lives in the coordinator)`() {
        val tags = MediaTagScanner.scanMediaTagsMulti(
            "[image]solo[/image]",
            emptyList(),
            emptyMap(),
            allowUnclosedBranch = true,
        )
        assertTrue(tags.isEmpty())
    }

    @Test
    fun `source index reports which pattern matched`() {
        val text = "[image]a[/image] [video]b[/video] [image]c[/image]"
        val tags = scanMulti(text)
        assertEquals(listOf(0, 1, 0), tags.map { it.sourceIndex })
    }

    @Test
    fun `source index follows the source list order with the image pattern blank`() {
        // Display-scan order drops blank patterns: the video pattern alone sits at index 0.
        val tags = scanMulti("[video]clip[/video]", regexes = listOf("", DEFAULT_MEDIA_VIDEO_TAG_REGEX))
        assertEquals(1, tags.size)
        assertEquals(0, tags[0].sourceIndex)
    }

    @Test
    fun `source index stays 0 when only the image pattern is set`() {
        val tags = scanMulti("[image]a[/image]", regexes = listOf(DEFAULT_MEDIA_TAG_REGEX, ""))
        assertEquals(1, tags.size)
        assertEquals(0, tags[0].sourceIndex)
    }


    // ---------------------------------------------------------------------------
    // floorTagsText (media preview floor copy)
    // ---------------------------------------------------------------------------

    private fun floorText(
        text: String,
        regexes: List<String> = listOf(DEFAULT_MEDIA_TAG_REGEX, DEFAULT_MEDIA_VIDEO_TAG_REGEX),
        declareNames: List<String> = emptyList(),
        exclude: List<IntRange> = emptyList(),
    ) = MediaTagScanner.floorTagsText(text, regexes, declareNames, exclude)

    @Test
    fun `floor text keeps declares and tags in order and drops the body`() {
        val text = "before [img_Declare]a girl in a car[/img_Declare] mid [image]1girl, smile[/image] after"
        assertEquals("[img_Declare]a girl in a car[/img_Declare]\n[image]1girl, smile[/image]", floorText(text))
    }

    @Test
    fun `floor text keeps all three legacy declare formats`() {
        val text = "<pic_Declare>old style</pic_Declare> x [video_Declare]clip desc[/video_Declare] y [video]road[/video]"
        assertEquals(
            "<pic_Declare>old style</pic_Declare>\n[video_Declare]clip desc[/video_Declare]\n[video]road[/video]",
            floorText(text),
        )
    }

    @Test
    fun `floor text includes configured declare names`() {
        val text = "[style_Declare]cinematic[/style_Declare] [image]a[/image]"
        assertEquals("[style_Declare]cinematic[/style_Declare]\n[image]a[/image]", floorText(text, declareNames = listOf("style_Declare")))
    }

    @Test
    fun `floor text skips think-block format examples`() {
        val text = "<think>output [image]example[/image] and [img_Declare]desc[/img_Declare]</think> [image]real[/image]"
        assertEquals("[image]real[/image]", floorText(text))
    }

    @Test
    fun `floor text skips excluded ranges like phone blocks`() {
        val text = "[image]story[/image] <wechat>hi [image]phone[/image] [img_Declare]phone desc[/img_Declare]</wechat>"
        val ranges = app.tellev.core.wechat.WechatReplyParser.phoneBlockRanges(text)
        assertEquals("[image]story[/image]", floorText(text, exclude = ranges))
    }

    @Test
    fun `floor text of a bodyless floor is empty`() {
        assertEquals("", floorText("plain narration only"))
    }
}