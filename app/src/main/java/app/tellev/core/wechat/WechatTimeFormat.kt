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

    /**
     * 微信时间落在哪个时段（§8.4 通话互动增强）：白天 06–17、黄昏 17–19、夜晚 19–06。
     * 通话画面按它套「本机屏幕感」（夜晚偏暖压暗收拢），时间源是微信全局时间，不读系统时间；
     * 未同步（=0）按白天。JVM 可测，与 [listTime] / [separator] 放一起。
     */
    fun callDayPart(millis: Long): CallDayPart {
        if (millis <= 0L) return CallDayPart.DAY
        val hour = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).hour
        return when (hour) {
            in 6..16 -> CallDayPart.DAY
            in 17..18 -> CallDayPart.DUSK
            else -> CallDayPart.NIGHT
        }
    }

    /**
     * 附近的人的心情 / 近况刷新段 key（设计纪要 §4：4 段固定 0–6 凌晨 / 6–12 上午 /
     * 12–18 下午 / 18–24 晚上，按微信时间）。返回 `"yyyyMMdd#dawn|morning|afternoon|evening"`：
     * 日期变了或跨段都算过期，懒刷新按它判断；未同步（=0）返回空串（不能刷）。
     */
    fun nearbySegmentKey(millis: Long): String {
        if (millis <= 0L) return ""
        val zoned = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault())
        val dayPart = when (zoned.hour) {
            in 0..5 -> "dawn"
            in 6..11 -> "morning"
            in 12..17 -> "afternoon"
            else -> "evening"
        }
        return "%04d%02d%02d#%s".format(
            Locale.ROOT,
            zoned.year, zoned.monthValue, zoned.dayOfMonth, dayPart,
        )
    }

    /** [nearbySegmentKey] 的段部分（`#` 后）：换日期的旧值判断「过期了几个段」用。 */
    fun nearbySegmentPart(segmentKey: String): String =
        segmentKey.substringAfter('#', missingDelimiterValue = "")
}

/** 通话画面的时段（[WechatTimeFormat.callDayPart]）：决定画面的色调滤镜与暗角强度。 */
internal enum class CallDayPart { DAY, DUSK, NIGHT }

/** 附近的人的刷新段（[WechatTimeFormat.nearbySegmentKey]）。 */
internal enum class WxDayPart { DAWN, MORNING, AFTERNOON, EVENING }
