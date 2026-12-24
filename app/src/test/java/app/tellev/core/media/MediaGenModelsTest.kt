package app.tellev.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaGenModelsTest {

    @Test
    fun `tag media type follows the matched pattern index`() {
        val settings = MediaGenSettings() // both regexes set: image=0, video=1
        assertEquals(MEDIA_TYPE_IMAGE, settings.tagMediaType(0))
        assertEquals(MEDIA_TYPE_VIDEO, settings.tagMediaType(1))
    }

    @Test
    fun `tag media type maps index 0 to video when the image regex is blank`() {
        val settings = MediaGenSettings(presets = listOf(MediaGenPreset(name = "p", tagRegex = "")))
        assertEquals(MEDIA_TYPE_VIDEO, settings.tagMediaType(0))
    }

    @Test
    fun `no video regex means every tag is an image tag`() {
        val settings = MediaGenSettings(presets = listOf(MediaGenPreset(name = "p", videoRegex = "  ")))
        assertEquals(MEDIA_TYPE_IMAGE, settings.tagMediaType(0))
        assertEquals(MEDIA_TYPE_IMAGE, settings.tagMediaType(1))
    }

    @Test
    fun `duplicated appends copy suffix and resets cursor`() {
        val preset = MediaGenPreset(
            name = "Anime",
            steps = 30,
            styleCursorRow = 2,
            styleCursorUsed = 1,
            styles = listOf(PromptStyleEntry(name = "a"), PromptStyleEntry(name = "b")),
        )
        val copy = preset.duplicated(listOf("Anime"))
        assertEquals("Anime copy", copy.name)
        assertEquals(30, copy.steps)
        assertEquals(0, copy.styleCursorRow)
        assertEquals(0, copy.styleCursorUsed)
        // Per-entry copies, not shared instances.
        assertNotSame(preset.styles[0], copy.styles[0])
        assertEquals(preset.styles, copy.styles)
    }

    @Test
    fun `duplicated walks the numeric suffix when the first candidate is taken`() {
        val preset = MediaGenPreset(name = "Preset")
        val occupied = listOf("Preset", "Preset copy")
        assertEquals("Preset copy 2", preset.duplicated(occupied).name)
        assertEquals(
            "Preset copy 3",
            preset.duplicated(listOf("Preset", "Preset copy", "Preset copy 2")).name,
        )
    }

    @Test
    fun `blank preset name falls back to Preset base`() {
        val copy = MediaGenPreset(name = "").duplicated(emptyList())
        assertEquals("Preset copy", copy.name)
    }

    @Test
    fun `withNewPreset picks the smallest unused Preset n and activates it`() {
        val settings = MediaGenSettings(
            presets = listOf(MediaGenPreset(name = "Preset 1"), MediaGenPreset(name = "Preset 3")),
            activePresetName = "Preset 3",
        )
        val next = settings.withNewPreset()
        assertEquals("Preset 2", next.activePresetName)
        assertEquals(3, next.presets.size)
        assertEquals("Preset 2", next.presets.last().name)
    }

    @Test
    fun `withoutPreset removes the preset and falls back to the first remaining`() {
        val settings = MediaGenSettings(
            presets = listOf(MediaGenPreset(name = "A"), MediaGenPreset(name = "B")),
            activePresetName = "B",
        )
        val removed = settings.withoutPreset("B")
        assertEquals(listOf("A"), removed.presets.map { it.name })
        assertEquals("A", removed.activePresetName)
        val empty = removed.withoutPreset("A")
        assertEquals(0, empty.presets.size)
        assertEquals("", empty.activePresetName)
    }

    @Test
    fun `withActivePresetRenamed syncs the active pointer and rejects blank or taken names`() {
        val settings = MediaGenSettings(
            presets = listOf(MediaGenPreset(name = "A"), MediaGenPreset(name = "B")),
            activePresetName = "B",
        )
        val renamed = settings.withActivePresetRenamed(" C ")
        assertEquals("C", renamed.activePresetName)
        assertEquals(listOf("A", "C"), renamed.presets.map { it.name })
        assertEquals(settings, settings.withActivePresetRenamed("A")) // 重名拒绝
        assertEquals(settings, settings.withActivePresetRenamed("   ")) // 空名拒绝
        assertEquals(settings, settings.withActivePresetRenamed("B")) // 无变化原样返回
    }

    @Test
    fun `withStyleAdded appends an entry and selects it`() {
        val preset = MediaGenPreset(name = "P", styles = listOf(PromptStyleEntry(name = "a")))
        val next = preset.withStyleAdded()
        assertEquals(2, next.styles.size)
        assertEquals(1, next.activeStyleIndex)
    }

    @Test
    fun `withStyleDuplicated appends a per-field copy and selects it`() {
        val preset = MediaGenPreset(
            name = "P",
            styles = listOf(PromptStyleEntry(name = "a", prefix = "p", count = 3)),
        )
        val next = preset.withStyleDuplicated(0)
        assertEquals(2, next.styles.size)
        assertEquals(1, next.activeStyleIndex)
        assertEquals(PromptStyleEntry(name = "a", prefix = "p", count = 3), next.styles[1])
        assertNotSame(preset.styles[0], next.styles[1])
        // 越界原样返回
        assertEquals(preset, preset.withStyleDuplicated(9))
    }

    @Test
    fun `withStyleRemoved clamps the selection and repairs the cycle cursor`() {
        val styles = listOf(
            PromptStyleEntry(name = "a"),
            PromptStyleEntry(name = "b"),
            PromptStyleEntry(name = "c"),
        )
        // 删中游标行：used 清零（row 现在指向挤上来的下一条），选中条钳回有效范围
        val mid = MediaGenPreset(name = "P", styles = styles, activeStyleIndex = 2, styleCursorRow = 1, styleCursorUsed = 1)
            .withStyleRemoved(1)
        assertEquals(listOf("a", "c"), mid.styles.map { it.name })
        assertEquals(1, mid.activeStyleIndex)
        assertEquals(1, mid.styleCursorRow)
        assertEquals(0, mid.styleCursorUsed)
        // 删游标之前的行：row 前移一位，used 不动
        val before = MediaGenPreset(name = "P", styles = styles, activeStyleIndex = 0, styleCursorRow = 2, styleCursorUsed = 1)
            .withStyleRemoved(0)
        assertEquals(listOf("b", "c"), before.styles.map { it.name })
        assertEquals(1, before.styleCursorRow)
        assertEquals(1, before.styleCursorUsed)
        // 全删光后选中归零
        assertEquals(0, before.withStyleRemoved(1).withStyleRemoved(0).activeStyleIndex)
    }

    @Test
    fun `effectiveBeautyPack resolves active then first then legacy map`() {
        val packs = listOf(
            MediaBeautyPack(name = "soft", items = mapOf("beauty:a" to "soft skin")),
            MediaBeautyPack(name = "sharp", items = mapOf("beauty:a" to "sharp")),
        )
        val byActive = MediaGenSettings(presets = listOf(MediaGenPreset(name = "p", beautyPacks = packs, activeBeautyPack = "sharp")))
        assertEquals(mapOf("beauty:a" to "sharp"), byActive.effectiveBeautyPack())

        val byFallback = MediaGenSettings(presets = listOf(MediaGenPreset(name = "p", beautyPacks = packs)))
        assertEquals(mapOf("beauty:a" to "soft skin"), byFallback.effectiveBeautyPack())

        val legacy = MediaGenSettings(presets = listOf(MediaGenPreset(name = "p", beautyPack = mapOf("beauty:a" to "legacy"))))
        assertEquals(mapOf("beauty:a" to "legacy"), legacy.effectiveBeautyPack())

        // Active name that no longer exists must not blank out the pack.
        val dangling = MediaGenSettings(presets = listOf(MediaGenPreset(name = "p", beautyPacks = packs, activeBeautyPack = "gone")))
        assertEquals(mapOf("beauty:a" to "soft skin"), dangling.effectiveBeautyPack())
    }

    @Test
    fun `genTimeoutSec switches per media type with defaults for invalid values`() {
        val settings = MediaGenSettings(presets = listOf(MediaGenPreset(name = "p", imageGenTimeoutSec = 45, videoGenTimeoutSec = 600)))
        assertEquals(45, settings.genTimeoutSec(MEDIA_TYPE_IMAGE))
        assertEquals(600, settings.genTimeoutSec(MEDIA_TYPE_VIDEO))
        assertEquals(
            DEFAULT_MEDIA_IMAGE_TIMEOUT_SEC,
            MediaGenSettings(presets = listOf(MediaGenPreset(name = "p", imageGenTimeoutSec = 0))).genTimeoutSec(MEDIA_TYPE_IMAGE),
        )
        assertEquals(
            DEFAULT_MEDIA_VIDEO_TIMEOUT_SEC,
            MediaGenSettings(presets = listOf(MediaGenPreset(name = "p", videoGenTimeoutSec = -1))).genTimeoutSec(MEDIA_TYPE_VIDEO),
        )
    }

    @Test
    fun `effectiveDeclareTags splits separators and blanks disable capture`() {
        assertEquals(
            listOf("img_Declare", "video_Declare"),
            MediaGenSettings().effectiveDeclareTags(),
        )
        assertEquals(
            listOf("img_desc", "img_text"),
            MediaGenSettings(presets = listOf(MediaGenPreset(name = "p", declareTags = "img_desc，img_text , ,"))).effectiveDeclareTags(),
        )
        assertTrue(MediaGenSettings(presets = listOf(MediaGenPreset(name = "p", declareTags = " "))).effectiveDeclareTags().isEmpty())
    }

    // -------------------------------------------------------------------
    // MediaRecordRescan.rekey — edited-floor self-heal
    // -------------------------------------------------------------------

    private fun record(sessionId: String, messageId: String, occurrence: Int, hash: String) = MediaRecord(
        id = MediaRecord.slotKey(sessionId, messageId, occurrence),
        sessionId = sessionId,
        messageId = messageId,
        occurrence = occurrence,
        promptHash = hash,
        rawPrompt = "raw $hash",
        status = MediaGenStatus.DONE,
        relativePath = "user/images/$hash.png",
        createdAtMillis = 1L,
    )

    private fun tag(occurrence: Int, hash: String, video: Boolean = false) = MediaTagScanner.ScannedMediaTag(
        occurrence = occurrence,
        originalTag = if (video) "[video]v[/video]" else "[image]p[/image]",
        matchIndex = occurrence,
        rawPrompt = "raw $hash",
        modifiedPrompt = "raw $hash",
        characterTagsInjected = false,
        promptHash = hash,
        declare = null,
    )

    @Test
    fun `misaligned records re-key to the scanned slots without losing state`() {
        // An older scan numbered blocks 2..4 as occurrences 0..2; the fixed scan finds four
        // tags. Each existing generation moves to its prompt's real slot, keeping status/file.
        val records = listOf(
            record("s", "m", 0, "h-b"),
            record("s", "m", 1, "h-c"),
            record("s", "m", 2, "h-d"),
        )
        val tags = listOf(tag(0, "h-a"), tag(1, "h-b"), tag(2, "h-c"), tag(3, "h-d"))
        val rekeyed = MediaRecordRescan.rekey(records, tags, "s", "m")
        assertEquals(listOf(1, 2, 3), rekeyed.map { it.occurrence })
        assertTrue(rekeyed.all { it.status == MediaGenStatus.DONE && it.relativePath != null })
        assertEquals("user/images/h-b.png", rekeyed.first { it.occurrence == 1 }.relativePath)
        // Nothing occupies occurrence 0 anymore: the caller's creation path fills it fresh.
        assertTrue(rekeyed.none { it.occurrence == 0 })
    }

    @Test
    fun `moved record replaces the stale record occupying its target slot`() {
        val records = listOf(
            record("s", "m", 0, "h-a"),     // stays
            record("s", "m", 1, "h-b"),     // moves to 2
            record("s", "m", 2, "h-stale"), // prompt gone from the text; sits on 2
        )
        val tags = listOf(tag(0, "h-a"), tag(2, "h-b"))
        val rekeyed = MediaRecordRescan.rekey(records, tags, "s", "m")
        assertEquals(sortedSetOf("s:m:0", "s:m:2"), rekeyed.mapTo(mutableSetOf()) { it.id })
        assertEquals("h-b", rekeyed.first { it.occurrence == 2 }.promptHash)
    }

    @Test
    fun `rekey vacates the source slot so fresh creation can fill it`() {
        val records = listOf(record("s", "m", 0, "h-b")) // moves to 1
        val tags = listOf(tag(0, "h-a"), tag(1, "h-b"))
        val rekeyed = MediaRecordRescan.rekey(records, tags, "s", "m")
        assertEquals(listOf("s:m:1"), rekeyed.map { it.id })
        assertEquals(1, rekeyed[0].occurrence)
    }

    @Test
    fun `media type flip keeps the old record in place`() {
        val records = listOf(record("s", "m", 5, "h-v")) // stored as image
        val tags = listOf(tag(0, "h-v", video = true))   // the same prompt now scans as video
        assertEquals(listOf(5), MediaRecordRescan.rekey(records, tags, "s", "m").map { it.occurrence })
    }

    @Test
    fun `records of other messages pass through untouched`() {
        val other = record("s", "other", 0, "h-a")
        val rekeyed = MediaRecordRescan.rekey(listOf(other), listOf(tag(3, "h-a")), "s", "m")
        assertEquals(0, rekeyed[0].occurrence)
        assertEquals("other", rekeyed[0].messageId)
    }
}
