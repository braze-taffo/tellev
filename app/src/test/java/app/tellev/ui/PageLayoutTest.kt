package app.tellev.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PageLayoutTest {
    @Test
    fun narrowPhoneKeepsSixStandardDestinationsVisible() {
        // 320dp minus the bar's two outer margins and its two inner pads.
        val available = 320.dp - 10.dp * 2 - 4.dp * 2
        val width = tabItemWidth(available, 6)
        assertTrue(width >= 48.dp)
        assertEquals(available.value, width.value * 6, .01f)
    }

    @Test
    fun extraDestinationsScrollBeforeTouchTargetsBecomeTooSmall() {
        assertEquals(48.dp, tabItemWidth(300.dp, 7))
        assertEquals(90.dp, tabItemWidth(630.dp, 7))
        assertEquals(320.dp, tabItemWidth(320.dp, 1))
    }

    @Test
    fun settingsSegmentsUseTwoRowsOnlyWhenThereIsRoomForThem() {
        val labels = listOf(172.dp, 88.dp, 130.dp, 65.dp)
        assertEquals(2, segmentRowSize(labels, 276.dp, compactHeight = false))
        assertEquals(4, segmentRowSize(labels, 276.dp, compactHeight = true))
        assertEquals(4, segmentRowSize(labels, 455.dp, compactHeight = false))
        assertEquals(3, segmentRowSize(labels.take(3), 276.dp, compactHeight = false))
    }

    @Test
    fun missingArtworkUsesAWholeUnicodeCodePoint() {
        assertEquals("白", characterInitial("  白露"))
        assertEquals("🍃", characterInitial("🍃叶子"))
        assertEquals("", characterInitial(" \n"))
    }
}
