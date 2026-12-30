package app.tellev.core.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WechatPromptSlotsTest {
    /** [base] with one preset for [slot] and the slot picked on it. */
    private fun using(slot: WechatPromptSlot, text: String, base: WechatSettings = WechatSettings()) = base.copy(
        promptPresets = base.promptPresets + (slot.id to listOf(WechatPromptPreset("id", "我的版本", text))),
        promptSelection = base.promptSelection + (slot.id to "id"),
    )

    @Test fun `a slot with nothing picked uses its built-in text`() {
        val settings = WechatSettings()
        val defaults = WechatPromptSlot.entries.map { it.defaultText() }
        // Every slot has one, each its own.
        assertTrue(defaults.all { it.isNotBlank() })
        assertEquals(defaults.size, defaults.toSet().size)
        for (slot in WechatPromptSlot.entries) {
            assertEquals(slot.defaultText(), settings.promptText(slot))
            assertNull(settings.pickedPrompt(slot))
        }
    }

    @Test fun `the picked preset's text is what the slot sends`() {
        val settings = using(WechatPromptSlot.GROUP, "  群聊专属规则\n")
        assertEquals("群聊专属规则", settings.promptText(WechatPromptSlot.GROUP))
        assertEquals("我的版本", settings.pickedPrompt(WechatPromptSlot.GROUP)?.name)
        // Only that slot: the others still send their built-in texts.
        assertEquals(WechatPromptSlot.SINGLE.defaultText(), settings.promptText(WechatPromptSlot.SINGLE))
    }

    @Test fun `a pick that points at nothing, or at a blank preset, falls back to the built-in text`() {
        val slot = WechatPromptSlot.STORY
        val gone = WechatSettings(promptSelection = mapOf(slot.id to "deleted"))
        assertEquals(slot.defaultText(), gone.promptText(slot))
        assertNull(gone.pickedPrompt(slot))

        val blank = using(slot, "   ")
        assertEquals(slot.defaultText(), blank.promptText(slot))
        assertNull(blank.pickedPrompt(slot))
    }

    @Test fun `presets belong to their own slot`() {
        val settings = using(WechatPromptSlot.MOMENTS, "朋友圈规则")
        assertEquals(1, settings.promptPresets(WechatPromptSlot.MOMENTS).size)
        assertTrue(settings.promptPresets(WechatPromptSlot.JAILBREAK).isEmpty())
        assertFalse(settings.promptText(WechatPromptSlot.JAILBREAK).contains("朋友圈规则"))
    }

    @Test fun `new preset ids do not repeat`() {
        val ids = List(200) { newPromptPresetId() }
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test fun `tiered slots read their built-in text in the stored tier`() {
        val tiered = WechatPromptSlot.entries.filter { it.tiered }
        assertEquals(
            setOf(WechatPromptSlot.SINGLE, WechatPromptSlot.GROUP, WechatPromptSlot.STORY, WechatPromptSlot.MOMENTS, WechatPromptSlot.NEARBY, WechatPromptSlot.CALL),
            tiered.toSet(),
        )
        // The call slot only comes in text and image (calls exist on those tiers only).
        assertEquals(WX_CALL_TIERS, WechatPromptSlot.CALL.tierChoices)
        assertEquals(WX_TIERS, WechatPromptSlot.SINGLE.tierChoices)
        assertEquals(WX_TIERS, WechatPromptSlot.NEARBY.tierChoices)
        // Nothing stored: the text tier.
        val settings = WechatSettings()
        tiered.forEach { slot ->
            assertEquals(WX_TIER_TEXT, settings.slotTier(slot))
            assertEquals(slot.defaultText(WX_TIER_TEXT), settings.promptText(slot))
            assertTrue(settings.promptText(slot).contains("不要模仿"))
        }
        // The stranger slot's protocol kinds follow the tier: image adds pictures, video swaps them.
        assertTrue(settings.promptText(WechatPromptSlot.NEARBY).contains("[文本|语音]"))
        val imageNearby = settings.copy(promptTiers = mapOf(WechatPromptSlot.NEARBY.id to WX_TIER_IMAGE))
        assertTrue(imageNearby.promptText(WechatPromptSlot.NEARBY).contains("[文本|语音|图片]"))
        val videoNearby = settings.copy(promptTiers = mapOf(WechatPromptSlot.NEARBY.id to WX_TIER_VIDEO))
        assertTrue(videoNearby.promptText(WechatPromptSlot.NEARBY).contains("[文本|语音|视频]"))
        // The call slot's text built-in has no picture frame; the image one does.
        assertTrue(settings.promptText(WechatPromptSlot.CALL).contains("这个版本没有画面"))
        assertTrue(settings.promptText(WechatPromptSlot.CALL).contains("不要模仿"))
        assertFalse(settings.promptText(WechatPromptSlot.CALL).contains("[img_Declare]"))
        val imageCall = settings.copy(promptTiers = mapOf(WechatPromptSlot.CALL.id to WX_TIER_IMAGE))
        assertEquals(WX_TIER_IMAGE, imageCall.slotTier(WechatPromptSlot.CALL))
        assertTrue(imageCall.promptText(WechatPromptSlot.CALL).contains("[img_Declare]"))
        assertFalse(imageCall.promptText(WechatPromptSlot.CALL).contains("这个版本没有画面"))
        // A stored tier switches the built-in text; a preset pick still wins over it.
        val video = settings.copy(promptTiers = mapOf(WechatPromptSlot.SINGLE.id to WX_TIER_VIDEO))
        assertEquals(WX_TIER_VIDEO, video.slotTier(WechatPromptSlot.SINGLE))
        assertTrue(video.promptText(WechatPromptSlot.SINGLE).contains("[video_Declare]"))
        assertFalse(video.promptText(WechatPromptSlot.SINGLE).contains("[img_Declare]"))
        // An unknown stored value reads as the text tier.
        val broken = settings.copy(promptTiers = mapOf(WechatPromptSlot.GROUP.id to "whatever"))
        assertEquals(WX_TIER_TEXT, broken.slotTier(WechatPromptSlot.GROUP))
        // A picked preset is sent verbatim regardless of the tier.
        val picked = using(WechatPromptSlot.SINGLE, "只发文字。").copy(promptTiers = mapOf(WechatPromptSlot.SINGLE.id to WX_TIER_VIDEO))
        assertEquals("只发文字。", picked.promptText(WechatPromptSlot.SINGLE))
    }

    @Test fun `tiers gate the media kinds they ask for`() {
        assertFalse(tierAllows(WX_TIER_TEXT, WX_MSG_IMAGE))
        assertFalse(tierAllows(WX_TIER_TEXT, WX_MSG_VIDEO))
        assertTrue(tierAllows(WX_TIER_IMAGE, WX_MSG_IMAGE))
        assertFalse(tierAllows(WX_TIER_IMAGE, WX_MSG_VIDEO))
        assertFalse(tierAllows(WX_TIER_VIDEO, WX_MSG_IMAGE))
        assertTrue(tierAllows(WX_TIER_VIDEO, WX_MSG_VIDEO))
        // The unrestricted read (no tier) keeps both kinds.
        assertTrue(tierShows(null, WX_MSG_IMAGE))
        assertTrue(tierShows(null, WX_MSG_VIDEO))
    }

    @Test fun `a damaged stored tier reads as the text tier`() {
        assertEquals(WX_TIER_TEXT, normalizeTier(null))
        assertEquals(WX_TIER_TEXT, normalizeTier("nope"))
        assertEquals(WX_TIER_VIDEO, normalizeTier(WX_TIER_VIDEO))
    }

    @Test fun `calls are allowed on text and image tiers and frames only on image`() {
        assertTrue(tierSupportsCall(WX_TIER_TEXT))
        assertTrue(tierSupportsCall(WX_TIER_IMAGE))
        assertFalse(tierSupportsCall(WX_TIER_VIDEO))
        assertFalse(tierCallHasFrames(WX_TIER_TEXT))
        assertTrue(tierCallHasFrames(WX_TIER_IMAGE))
        assertFalse(tierCallHasFrames(WX_TIER_VIDEO))
    }
}
