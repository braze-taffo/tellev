package app.tellev.core.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale

class WechatTimeFormatTest {
    private val zone = ZoneId.systemDefault()

    /** 当天某点（今天 15:20）的毫秒。 */
    private fun millis(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        java.time.ZonedDateTime.of(year, month, day, hour, minute, 0, 0, zone).toInstant().toEpochMilli()

    private fun today(hour: Int, minute: Int) = millis(
        LocalDate.now(zone).year, LocalDate.now(zone).monthValue, LocalDate.now(zone).dayOfMonth, hour, minute,
    )

    private fun now() = today(20, 0)

    /** 与实现同源的本地化短时间（不写死完整字符串，JDK CLDR 版本会变）。 */
    private fun shortTime(millis: Long, locale: Locale): String =
        java.time.format.DateTimeFormatter.ofLocalizedTime(java.time.format.FormatStyle.SHORT)
            .withLocale(locale)
            .format(java.time.Instant.ofEpochMilli(millis).atZone(zone))

    @Test fun `listTime shows a short time for the same day`() {
        val expected = shortTime(today(15, 20), Locale.SIMPLIFIED_CHINESE)
        val text = WechatTimeFormat.listTime(today(15, 20), now(), Locale.SIMPLIFIED_CHINESE, "昨天")
        assertEquals(expected, text)
        val en = WechatTimeFormat.listTime(today(8, 5), now(), Locale.ENGLISH, "Yesterday")
        assertEquals(shortTime(today(8, 5), Locale.ENGLISH), en)
    }

    @Test fun `listTime shows the yesterday label`() {
        val yesterday = LocalDate.now(zone).minusDays(1)
        val text = WechatTimeFormat.listTime(
            millis(yesterday.year, yesterday.monthValue, yesterday.dayOfMonth, 15, 20),
            now(), Locale.SIMPLIFIED_CHINESE, "昨天",
        )
        assertEquals("昨天", text)
        val en = WechatTimeFormat.listTime(
            millis(yesterday.year, yesterday.monthValue, yesterday.dayOfMonth, 15, 20),
            now(), Locale.ENGLISH, "Yesterday",
        )
        assertEquals("Yesterday", en)
    }

    @Test fun `listTime shows the weekday within six days and date beyond`() {
        val fiveDaysAgo = LocalDate.now(zone).minusDays(5)
        val weekday = WechatTimeFormat.listTime(
            millis(fiveDaysAgo.year, fiveDaysAgo.monthValue, fiveDaysAgo.dayOfMonth, 9, 0),
            now(), Locale.ENGLISH, "Yesterday",
        )
        assertNotEquals("Yesterday", weekday)
        assertTrue(weekday.length <= 4) // "Mon" 等
        // 跨年（去年同月同日）→ 带年份
        val lastYear = LocalDate.now(zone).minusDays(30).minusYears(1).let {
            LocalDate.now(zone).withYear(it.year).withMonth(12).withDayOfMonth(1)
        }
        val crossYear = WechatTimeFormat.listTime(
            millis(lastYear.year, 6, 15, 9, 0),
            now(), Locale.SIMPLIFIED_CHINESE, "昨天",
        )
        assertTrue("cross-year label should contain the year", crossYear.contains(lastYear.year.toString()))
    }

    @Test fun `separator keeps a short time on every level`() {
        val sameDay = WechatTimeFormat.separator(today(15, 20), now(), Locale.SIMPLIFIED_CHINESE, "昨天")
        assertEquals(shortTime(today(15, 20), Locale.SIMPLIFIED_CHINESE), sameDay)
        val yesterday = LocalDate.now(zone).minusDays(1)
        val sep = WechatTimeFormat.separator(
            millis(yesterday.year, yesterday.monthValue, yesterday.dayOfMonth, 15, 20),
            now(), Locale.SIMPLIFIED_CHINESE, "昨天",
        )
        assertEquals("昨天", sep.substringBefore(" ").trim())
        assertEquals(shortTime(millis(yesterday.year, yesterday.monthValue, yesterday.dayOfMonth, 15, 20), Locale.SIMPLIFIED_CHINESE), sep.substringAfter(" "))
    }

    @Test fun `zero millis produce an empty label`() {
        assertEquals("", WechatTimeFormat.listTime(0L, now(), Locale.SIMPLIFIED_CHINESE, "昨天"))
        assertEquals("", WechatTimeFormat.separator(0L, now(), Locale.SIMPLIFIED_CHINESE, "昨天"))
        assertEquals("", WechatTimeFormat.fullDateTime(0L, Locale.SIMPLIFIED_CHINESE))
    }

    @Test fun `fullDateTime is the yyyy-MM-dd HH colon mm stamp`() {
        val fixed = millis(2026, 12, 5, 23, 20)
        val text = WechatTimeFormat.fullDateTime(fixed, Locale.SIMPLIFIED_CHINESE)
        assertTrue(text.startsWith("2026-12-05 23:20"))
    }

    @Test fun `phoneClockWithWeekday appends the computed weekday`() {
        // 2026-12-28 是周一；星期只从毫秒算，不读系统时间。
        assertEquals(
            "2026-12-28 15:30 周一",
            WechatTimeFormat.phoneClockWithWeekday(millis(2026, 12, 28, 15, 30), Locale.SIMPLIFIED_CHINESE),
        )
        assertEquals(
            "2026-12-28 15:30 Mon",
            WechatTimeFormat.phoneClockWithWeekday(millis(2026, 12, 28, 15, 30), Locale.ENGLISH),
        )
    }

    @Test fun `phoneClockWithWeekday handles ancient and far-future years`() {
        // 古代年份不补零；公元前（负年）与五位数年份照常按前推格里历算出星期。
        assertEquals(
            "698-04-21 09:05 周四",
            WechatTimeFormat.phoneClockWithWeekday(millis(698, 4, 21, 9, 5), Locale.SIMPLIFIED_CHINESE),
        )
        assertEquals(
            "-52-03-15 15:30 周一",
            WechatTimeFormat.phoneClockWithWeekday(millis(-52, 3, 15, 15, 30), Locale.SIMPLIFIED_CHINESE),
        )
        assertEquals(
            "12000-01-01 12:00 周六",
            WechatTimeFormat.phoneClockWithWeekday(millis(12000, 1, 1, 12, 0), Locale.SIMPLIFIED_CHINESE),
        )
    }

    @Test fun `callDayPart splits day dusk and night at 6 17 19`() {
        // 边界（§8.4）：夜晚 19–06，白天 06–17，黄昏 17–19；未同步（0）按白天。
        assertEquals(CallDayPart.NIGHT, WechatTimeFormat.callDayPart(today(5, 59)))
        assertEquals(CallDayPart.DAY, WechatTimeFormat.callDayPart(today(6, 0)))
        assertEquals(CallDayPart.DAY, WechatTimeFormat.callDayPart(today(16, 59)))
        assertEquals(CallDayPart.DUSK, WechatTimeFormat.callDayPart(today(17, 0)))
        assertEquals(CallDayPart.DUSK, WechatTimeFormat.callDayPart(today(18, 59)))
        assertEquals(CallDayPart.NIGHT, WechatTimeFormat.callDayPart(today(19, 0)))
        assertEquals(CallDayPart.NIGHT, WechatTimeFormat.callDayPart(today(23, 59)))
        assertEquals(CallDayPart.NIGHT, WechatTimeFormat.callDayPart(today(0, 0)))
        assertEquals(CallDayPart.DAY, WechatTimeFormat.callDayPart(0L))
    }

    @Test fun `nearbySegmentKey splits the day into four fixed parts`() {
        // 4 段固定（设计纪要 §4）：0–6 凌晨 / 6–12 上午 / 12–18 下午 / 18–24 晚上。
        assertEquals("dawn", WechatTimeFormat.nearbySegmentPart(WechatTimeFormat.nearbySegmentKey(today(5, 59))))
        assertEquals("morning", WechatTimeFormat.nearbySegmentPart(WechatTimeFormat.nearbySegmentKey(today(6, 0))))
        assertEquals("morning", WechatTimeFormat.nearbySegmentPart(WechatTimeFormat.nearbySegmentKey(today(11, 59))))
        assertEquals("afternoon", WechatTimeFormat.nearbySegmentPart(WechatTimeFormat.nearbySegmentKey(today(12, 0))))
        assertEquals("afternoon", WechatTimeFormat.nearbySegmentPart(WechatTimeFormat.nearbySegmentKey(today(17, 59))))
        assertEquals("evening", WechatTimeFormat.nearbySegmentPart(WechatTimeFormat.nearbySegmentKey(today(18, 0))))
        assertEquals("evening", WechatTimeFormat.nearbySegmentPart(WechatTimeFormat.nearbySegmentKey(today(23, 59))))
        assertEquals("dawn", WechatTimeFormat.nearbySegmentPart(WechatTimeFormat.nearbySegmentKey(today(0, 0))))
    }

    @Test fun `nearbySegmentKey carries the date and blanks on unsynced time`() {
        assertEquals("", WechatTimeFormat.nearbySegmentKey(WX_TIME_UNSYNCED))
        val key = WechatTimeFormat.nearbySegmentKey(millis(2026, 12, 22, 15, 0))
        assertTrue("key should start with the date", key.startsWith("20261222#"))
        // 跨天 / 跨段 → key 变化，懒刷新据此判断过期。
        assertNotEquals(key, WechatTimeFormat.nearbySegmentKey(millis(2026, 12, 23, 15, 0)))
        assertNotEquals(key, WechatTimeFormat.nearbySegmentKey(millis(2026, 12, 22, 20, 0)))
    }
}
