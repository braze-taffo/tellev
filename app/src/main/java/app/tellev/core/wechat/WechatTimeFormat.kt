package app.tellev.core.wechat

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * 微信式分级时间（纯函数，只用 java.time，便于 JVM 单测）。
 * 「现在」一律由调用方传手机的共享时钟（timeSync.clockMillis），不要用系统时间。
 */
internal object WechatTimeFormat {
    /** 会话列表右列：同一天 → 短时间；昨天 → 「昨天」；6 天内 → 星期几；同年 → 「12月5日」；跨年 → 带年份。 */
    fun listTime(millis: Long, nowMillis: Long, locale: Locale, yesterdayLabel: String): String {
        if (millis <= 0L) return ""
        val zone = ZoneId.systemDefault()
        val time = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
        val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        return when {
            time == today -> DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).format(
                Instant.ofEpochMilli(millis).atZone(zone),
            )
            time == today.minusDays(1) -> yesterdayLabel
            time.isAfter(today.minusDays(6)) -> DateTimeFormatter.ofPattern("EEE").withLocale(locale).format(time)
            time.year == today.year -> DateTimeFormatter.ofPattern("MMMd").withLocale(locale).format(time)
            else -> DateTimeFormatter.ofPattern("yMMMd").withLocale(locale).format(time)
        }
    }

    /** 聊天窗口里的时间分隔条：与 [listTime] 同级，但昨天及更早都带短时间（「昨天 3:20」）。 */
    fun separator(millis: Long, nowMillis: Long, locale: Locale, yesterdayLabel: String): String {
        if (millis <= 0L) return ""
        val zone = ZoneId.systemDefault()
        val zoned = Instant.ofEpochMilli(millis).atZone(zone)
        val time = zoned.toLocalDate()
        val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        val shortTime = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).format(zoned)
        return when {
            time == today -> shortTime
            time == today.minusDays(1) -> "$yesterdayLabel $shortTime"
            time.isAfter(today.minusDays(6)) ->
                "${DateTimeFormatter.ofPattern("EEE").withLocale(locale).format(time)} $shortTime"
            time.year == today.year -> "${DateTimeFormatter.ofPattern("MMMd").withLocale(locale).format(time)} $shortTime"
            else -> "${DateTimeFormatter.ofPattern("yMMMd").withLocale(locale).format(time)} $shortTime"
        }
    }

    /** 「每段回复下方那行时间」的功能格式（保持既有信息密度）。 */
    fun fullDateTime(millis: Long, locale: Locale): String {
        if (millis <= 0L) return ""
        return DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withLocale(locale)
            .format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))
    }
}
