package app.tellev.feature.chat

import app.tellev.core.media.DEFAULT_MEDIA_TAG_REGEX
import app.tellev.core.media.MediaGenStatus
import app.tellev.core.media.MediaRecord
import app.tellev.core.media.MediaTagScanner
import app.tellev.core.model.MessageRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SplitMediaEntriesTest {

    private fun record(occurrence: Int, messageId: String = "m1") = MediaRecord(
        id = "s1:$messageId:$occurrence",
        sessionId = "s1",
        messageId = messageId,
        occurrence = occurrence,
        promptHash = "h$occurrence",
        rawPrompt = "raw $occurrence",
        finalPrompt = "final $occurrence",
        status = MediaGenStatus.DONE,
        relativePath = "user/images/x$occurrence.png",
        createdAtMillis = occurrence.toLong(),
    )

    @Test
    fun `text segments split around tags preserving order`() {
        val segments = listOf(
            TavernRenderSegment.Text("before [image]one[/image] middle [image]two[/image] after"),
        )
        val entries = splitMediaEntries(
            segments, MessageRole.Assistant, "m1",
            records = listOf(record(0), record(1)),
        )
        val kinds = entries.map { it::class.simpleName }
        assertEquals(listOf("TextEntry", "MediaEntry", "TextEntry", "MediaEntry", "TextEntry"), kinds)
        assertEquals("before ", (entries[0] as ChatDisplayEntry.TextEntry).segment.text)
        assertEquals(" middle ", (entries[2] as ChatDisplayEntry.TextEntry).segment.text)
        assertEquals(" after", (entries[4] as ChatDisplayEntry.TextEntry).segment.text)
        assertEquals("one", (entries[1] as ChatDisplayEntry.MediaEntry).rawPrompt)
        assertEquals("two", (entries[3] as ChatDisplayEntry.MediaEntry).rawPrompt)
    }

    @Test
    fun `occurrence numbering runs across segments`() {
        val segments = listOf(
            TavernRenderSegment.Text("a [image]p1[/image]"),
            TavernRenderSegment.Reasoning("thinking text"),
            TavernRenderSegment.Text("[image]p2[/image] b"),
        )
        val entries = splitMediaEntries(segments, MessageRole.Assistant, "m1", records = listOf(record(0), record(1)))
        val media = entries.filterIsInstance<ChatDisplayEntry.MediaEntry>()
        assertEquals(2, media.size)
        assertEquals(0, media[0].occurrence)
        assertEquals(1, media[1].occurrence)
        assertEquals("thinking text", (entries[2] as ChatDisplayEntry.Passthrough).segment.let { (it as TavernRenderSegment.Reasoning).content })
    }

    @Test
    fun `unmatched tags fall back to their original text`() {
        val segments = listOf(TavernRenderSegment.Text("x [image]orphan[/image] y"))
        val entries = splitMediaEntries(segments, MessageRole.Assistant, "m1", records = emptyList())
        assertEquals(1, entries.size)
        assertEquals("x [image]orphan[/image] y", (entries[0] as ChatDisplayEntry.TextEntry).segment.text)
    }

    @Test
    fun `user messages never split`() {
        val segments = listOf(TavernRenderSegment.Text("[image]ask[/image]"))
        val entries = splitMediaEntries(segments, MessageRole.User, "m1", records = listOf(record(0)))
        assertEquals(1, entries.size)
        assertTrue(entries[0] is ChatDisplayEntry.TextEntry)
    }

    @Test
    fun `frontend segments pass through`() {
        val segments = listOf(
            TavernRenderSegment.Frontend("<div>html</div>"),
            TavernRenderSegment.Text("[image]p[/image]"),
        )
        val entries = splitMediaEntries(segments, MessageRole.Assistant, "m1", records = listOf(record(0)))
        assertTrue(entries[0] is ChatDisplayEntry.Passthrough)
        assertTrue(entries[1] is ChatDisplayEntry.MediaEntry)
    }

    @Test
    fun `record lookup matches message and occurrence`() {
        val segments = listOf(TavernRenderSegment.Text("[image]a[/image] [image]b[/image]"))
        val entries = splitMediaEntries(
            segments, MessageRole.Assistant, "m1",
            records = listOf(record(0), record(1, messageId = "other")),
        )
        // Second tag's record belongs to another message → falls back to text.
        assertEquals(3, entries.size)
        assertTrue(entries[0] is ChatDisplayEntry.MediaEntry)
        assertTrue(entries[1] is ChatDisplayEntry.TextEntry)
        assertTrue(entries[2] is ChatDisplayEntry.TextEntry)
        assertEquals("[image]b[/image]", (entries[2] as ChatDisplayEntry.TextEntry).segment.text)
    }

    private fun declareRecord(occurrence: Int, declare: String?) = record(occurrence)
        .copy(declare = declare)

    @Test
    fun `declare block is stripped from text when the card shows it`() {
        val segments = listOf(TavernRenderSegment.Text("[img_Declare]海边夕阳[/img_Declare]\n[image]sunset[/image]\ntail"))
        val entries = splitMediaEntries(
            segments, MessageRole.Assistant, "m1",
            records = listOf(declareRecord(0, "海边夕阳")),
        )
        val kinds = entries.map { it::class.simpleName }
        assertEquals(listOf("MediaEntry", "TextEntry"), kinds)
        // The newline that separated the tag from the tail stays (same as before the strip).
        assertEquals("\ntail", (entries[1] as ChatDisplayEntry.TextEntry).segment.text)
    }

    @Test
    fun `declare stays in text when the record has no declare`() {
        val segments = listOf(TavernRenderSegment.Text("[img_Declare]海边夕阳[/img_Declare] [image]sunset[/image]"))
        val entries = splitMediaEntries(
            segments, MessageRole.Assistant, "m1",
            records = listOf(declareRecord(0, null)),
        )
        // Legacy record without a captured declare: the block stays visible.
        assertEquals(2, entries.size)
        assertEquals("[img_Declare]海边夕阳[/img_Declare] ", (entries[0] as ChatDisplayEntry.TextEntry).segment.text)
    }

    @Test
    fun `configured declare tag names participate in stripping`() {
        val segments = listOf(TavernRenderSegment.Text("<img_desc>描写</img_desc> [image]p[/image] tail"))
        val entries = splitMediaEntries(
            segments, MessageRole.Assistant, "m1",
            records = listOf(declareRecord(0, "描写")),
            declareTagNames = listOf("img_desc"),
        )
        assertEquals(listOf("MediaEntry", "TextEntry"), entries.map { it::class.simpleName })
        assertEquals(" tail", (entries[1] as ChatDisplayEntry.TextEntry).segment.text)
    }

    @Test
    fun `legacy pic declare strips for old records`() {
        val segments = listOf(TavernRenderSegment.Text("<pic_Declare>旧卡描述</pic_Declare> [image]p[/image] tail"))
        val entries = splitMediaEntries(
            segments, MessageRole.Assistant, "m1",
            records = listOf(declareRecord(0, "旧卡描述")),
        )
        assertEquals(listOf("MediaEntry", "TextEntry"), entries.map { it::class.simpleName })
    }

    @Test
    fun `raw-text record scan and segment display scan agree despite comments`() {
        // A prompt-note comment mentioning 「[image]」 used to swallow the first real tag in the
        // coordinator's whole-text scan: records then numbered blocks 2..4 as 0..2 while the
        // display scan (comments already stripped from segments) numbered 1..4, shifting every
        // card by one and leaving the last slot without a record.
        val raw = (
            "<!-- 格式说明：[image]内写中文长句 -->" +
            "【甲 · 其一】[img_Declare]甲一简述[/img_Declare][image]甲一[/image]" +
            "【甲 · 其二】[img_Declare]甲二简述[/img_Declare][image]甲二[/image]" +
            "【乙 · 其一】[img_Declare]乙一简述[/img_Declare][image]乙一[/image]" +
            "【乙 · 其二】[img_Declare]乙二简述[/img_Declare][image]乙二[/image]"
        )
        val scanned = MediaTagScanner.scanMediaTagsMulti(raw, listOf(DEFAULT_MEDIA_TAG_REGEX))
        assertEquals(listOf("甲一", "甲二", "乙一", "乙二"), scanned.map { it.rawPrompt })

        // Display side: the comment never reaches the rendered text segment.
        val body = raw.substringAfter("-->")
        val segments = listOf(TavernRenderSegment.Text(body))
        val records = scanned.map { tag ->
            record(tag.occurrence).copy(rawPrompt = tag.rawPrompt, promptHash = tag.promptHash)
        }
        val entries = splitMediaEntries(segments, MessageRole.Assistant, "m1", records = records)
        val media = entries.filterIsInstance<ChatDisplayEntry.MediaEntry>()
        assertEquals(4, media.size)
        assertEquals(listOf("甲一", "甲二", "乙一", "乙二"), media.map { it.rawPrompt })
        // Every slot found a record: nothing falls back to raw tag text.
        assertTrue(media.all { it.record != null })
    }
}
