package app.tellev.feature.chat

import app.tellev.core.media.DEFAULT_MEDIA_TAG_REGEX
import app.tellev.core.media.DEFAULT_MEDIA_VIDEO_TAG_REGEX
import app.tellev.core.media.MEDIA_TYPE_IMAGE
import app.tellev.core.media.MEDIA_TYPE_VIDEO
import app.tellev.core.media.MediaGenPreset
import app.tellev.core.media.MediaGenSettings
import app.tellev.core.media.MediaGenStatus
import app.tellev.core.media.MediaRecord
import app.tellev.core.media.MediaTagScanner
import app.tellev.core.model.ChatMessage
import app.tellev.core.model.MessageRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Grouping / classification of the fullscreen media preview model (plugin preview modal parity). */
class MediaPreviewModelTest {

    private val regexes = listOf(DEFAULT_MEDIA_TAG_REGEX, DEFAULT_MEDIA_VIDEO_TAG_REGEX)
    private val sourceTypes = listOf(MEDIA_TYPE_IMAGE, MEDIA_TYPE_VIDEO)

    private fun message(
        content: String,
        id: String = "m1",
        role: MessageRole = MessageRole.Assistant,
    ) = ChatMessage(id = id, role = role, name = "Char", content = content, createdAtMillis = 1L)

    /** The prompt hash the scanner derives for the [index]-th tag of [text] (records must match it). */
    private fun hashOf(text: String, index: Int = 0): String =
        MediaTagScanner.scanMediaTagsMulti(text, regexes)[index].promptHash

    private fun record(
        id: String,
        messageId: String,
        status: MediaGenStatus,
        promptHash: String,
        occurrence: Int = 0,
        createdAt: Long = 100L,
        mediaType: String = MEDIA_TYPE_IMAGE,
        rawPrompt: String = "prompt",
        error: String? = null,
    ) = MediaRecord(
        id = id,
        sessionId = "s1",
        messageId = messageId,
        occurrence = occurrence,
        promptHash = promptHash,
        rawPrompt = rawPrompt,
        status = status,
        mediaType = mediaType,
        error = error,
        createdAtMillis = createdAt,
    )

    private fun build(
        messages: List<ChatMessage>,
        records: List<MediaRecord> = emptyList(),
        streaming: List<MediaRecord> = emptyList(),
        generating: Set<String> = emptySet(),
        failed: Map<String, String> = emptyMap(),
        streamActive: Boolean = false,
    ) = MediaPreviewModelBuilder.build(
        messages = messages,
        records = records,
        streamingRecords = streaming,
        regexSources = regexes,
        sourceMediaTypes = sourceTypes,
        characterTags = emptyMap(),
        declareTagNames = listOf("img_Declare", "video_Declare"),
        generatingHashes = generating,
        failedPrompts = failed,
        streamActive = streamActive,
    )

    @Test
    fun `floors are newest first with latest flag and stable numbering`() {
        val messages = listOf(
            message("old floor", id = "m0"),
            message("mid [image]a[/image]", id = "m1"),
            message("new [image]b[/image]", id = "m2"),
        )
        val model = build(messages, records = listOf(record("r1", "m1", MediaGenStatus.DONE, hashOf("mid [image]a[/image]"))))
        assertEquals(listOf("m2", "m1"), model.floors.map { it.messageId })
        assertEquals(2, model.floors[0].index)
        assertTrue(model.floors[0].isLatest)
        assertEquals(1, model.floors[1].index)
        assertEquals(1, model.floors[1].done.size)
    }

    @Test
    fun `records of deleted floors are dropped but their floor's bare tags still retry`() {
        val text = "[image]a[/image]"
        val messages = listOf(message(text, id = "m0"))
        val model = build(messages, records = listOf(record("r0", "gone", MediaGenStatus.DONE, hashOf(text))))
        assertEquals(listOf("m0"), model.floors.map { it.messageId })
        assertTrue(model.floors.single().done.isEmpty())
        assertEquals(1, model.floors.single().pending.size)
    }

    @Test
    fun `record statuses map to done and pending kinds`() {
        val text = "[image]a[/image][image]b[/image][image]c[/image][image]d[/image]"
        val messages = listOf(message(text, id = "m0"))
        val records = listOf(
            record("r0", "m0", MediaGenStatus.DONE, hashOf(text, 0), occurrence = 0, createdAt = 30),
            record("r1", "m0", MediaGenStatus.ERROR, hashOf(text, 1), occurrence = 1, createdAt = 20, error = "boom"),
            record("r2", "m0", MediaGenStatus.GENERATING, hashOf(text, 2), occurrence = 2, createdAt = 10),
            record("r3", "m0", MediaGenStatus.IDLE, hashOf(text, 3), occurrence = 3, createdAt = 5),
        )
        val model = build(messages, records = records)
        val floor = model.floors.single()
        assertEquals(1, floor.done.size)
        assertEquals("r0", floor.done[0].record.id)
        assertEquals(1, floor.done[0].seq)
        assertEquals(3, floor.pending.size)
        // Pending orders by tag position, not creation time.
        assertEquals(listOf("r1", "r2", "r3"), floor.pending.map { it.recordId })
        assertEquals(MediaPreviewItemKind.FAILED, floor.pending[0].kind)
        assertEquals("boom", floor.pending[0].error)
        assertEquals(MediaPreviewItemKind.GENERATING, floor.pending[1].kind)
        assertEquals(MediaPreviewItemKind.PENDING, floor.pending[2].kind)
        // Retryable counts pending + failed, not generating.
        assertEquals(2, model.retryableCount)
    }

    @Test
    fun `bare dormant tags become retryable pending entries`() {
        val messages = listOf(message(" Imported floor: [image]sleepy[/image] [video]clip[/video]", id = "m0"))
        val model = build(messages)
        val pending = model.floors.single().pending
        assertEquals(2, pending.size)
        assertEquals("sleepy", pending[0].rawPrompt)
        assertEquals(MEDIA_TYPE_IMAGE, pending[0].mediaType)
        assertEquals("clip", pending[1].rawPrompt)
        assertEquals(MEDIA_TYPE_VIDEO, pending[1].mediaType)
        assertEquals(0, pending[0].occurrence)
        assertEquals(1, pending[1].occurrence)
        assertEquals(2, model.retryableCount)
    }

    @Test
    fun `bare tags with a slot record are not duplicated`() {
        val text = "[image]a[/image]"
        val messages = listOf(message(text, id = "m0"))
        val model = build(messages, records = listOf(record("r0", "m0", MediaGenStatus.DONE, hashOf(text))))
        val floor = model.floors.single()
        assertEquals(1, floor.done.size)
        assertTrue(floor.pending.isEmpty())
    }

    @Test
    fun `bare tag hash classification uses generating and failed sets`() {
        val text = "[image]running[/image] [image]broken[/image] [image]idle[/image]"
        val messages = listOf(message(text, id = "m0"))
        val model = build(
            messages,
            generating = setOf(hashOf(text, 0)),
            failed = mapOf(hashOf(text, 1) to "timeout"),
        )
        val pending = model.floors.single().pending
        assertEquals(MediaPreviewItemKind.GENERATING, pending[0].kind)
        assertEquals(MediaPreviewItemKind.FAILED, pending[1].kind)
        assertEquals("timeout", pending[1].error)
        assertEquals(MediaPreviewItemKind.PENDING, pending[2].kind)
        assertEquals(2, model.retryableCount)
    }

    @Test
    fun `tags inside phone blocks are excluded`() {
        val text = "[image]story[/image] <wechat>hi [image]phone[/image]</wechat>"
        val model = build(listOf(message(text, id = "m0")))
        assertEquals(listOf("story"), model.floors.single().pending.map { it.rawPrompt })
    }

    @Test
    fun `streaming records hang off the latest floor`() {
        val latestText = "new [image]x[/image]"
        val messages = listOf(message("old", id = "m0"), message(latestText, id = "m1"))
        val streaming = listOf(record("s0", "streaming", MediaGenStatus.GENERATING, hashOf(latestText)))
        val model = build(messages, streaming = streaming)
        val latest = model.floors.first()
        assertEquals("m1", latest.messageId)
        assertTrue(latest.isLatest)
        assertEquals(1, latest.pending.size)
        assertEquals("s0", latest.pending[0].recordId)
    }

    @Test
    fun `last floor bare tags are skipped while streaming`() {
        val messages = listOf(
            message("[image]settled[/image]", id = "m0"),
            message("partial [image]growing[/image]", id = "m1"),
        )
        val model = build(messages, streamActive = true)
        assertEquals(listOf("settled"), model.floors.flatMap { it.pending }.map { it.rawPrompt })
    }

    @Test
    fun `user floors are not scanned for bare tags`() {
        val messages = listOf(message("[image]from user[/image]", id = "m0", role = MessageRole.User))
        val model = build(messages)
        assertTrue(model.isEmpty)
    }

    @Test
    fun `empty session yields an empty model`() {
        val model = build(emptyList())
        assertTrue(model.isEmpty)
        assertEquals(0, model.retryableCount)
    }

    @Test
    fun `media type mapping follows the settings like the trigger`() {
        // image regex blank → the filtered source list holds the video pattern at index 0,
        // and settings.tagMediaType maps that index to video (trigger parity).
        val settings = MediaGenSettings(presets = listOf(MediaGenPreset(name = "p", tagRegex = "", videoRegex = DEFAULT_MEDIA_VIDEO_TAG_REGEX)))
        val sources = listOf(settings.tagRegex, settings.videoRegex)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val types = sources.mapIndexed { i, _ -> settings.tagMediaType(i) }
        val model = MediaPreviewModelBuilder.build(
            messages = listOf(message("[video]clip[/video]", id = "m0")),
            records = emptyList(),
            streamingRecords = emptyList(),
            regexSources = sources,
            sourceMediaTypes = types,
            characterTags = emptyMap(),
            declareTagNames = emptyList(),
            generatingHashes = emptySet(),
            failedPrompts = emptyMap(),
            streamActive = false,
        )
        assertEquals(MEDIA_TYPE_VIDEO, model.floors.single().pending.single().mediaType)
    }
}
