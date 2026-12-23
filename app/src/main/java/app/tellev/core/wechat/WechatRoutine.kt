package app.tellev.core.wechat

import java.time.Instant
import java.time.ZoneId
import kotlin.random.Random

/**
 * 保底作息表（M2；设计纪要 docs/WECHAT_MAP_NEARBY_DESIGN.md §2「保底作息模拟」）。
 * 每个联系人一张默认地点表（[WxMapData.contactDefaults]：家 / 工作 / 常去），按微信时间的小时段
 * + 少量随机决定默认位置——零 AI 调用。剧情标签（story / wechat）是覆盖层：过期或没标签时
 * 回落到这里（[effectivePlace]），手动设置（manual）永不回落。
 *
 * 随机是确定性的：种子 = contactId.hashCode() * 31 + 时段序号，同一时段内稳定，跨时段才换。
 */
internal object WechatRoutine {

    /** 时段序号（[slotOf]）：0 凌晨 / 1 上午 / 2 下午 / 3 晚上。 */
    private const val SLOT_DAWN = 0
    private const val SLOT_MORNING = 1
    private const val SLOT_AFTERNOON = 2
    private const val SLOT_EVENING = 3

    /** 作息位置来源（[WxContact.placeSource]）。 */
    const val SOURCE_ROUTINE = "routine"

    /** 手动位置来源（[WxContact.placeSource]）：不回落作息。 */
    const val SOURCE_MANUAL = "manual"

    /**
     * [nowMillis]（微信时间）所在时段：0 凌晨（0–6）/ 1 上午（6–12）/ 2 下午（12–18）/
     * 3 晚上（18–24）。时间未同步（<=0）返回 null（无作息可算）。
     */
    internal fun slotOf(nowMillis: Long): Int? {
        if (nowMillis <= 0L) return null
        val hour = Instant.ofEpochMilli(nowMillis).atZone(ZoneId.systemDefault()).hour
        return when (hour) {
            in 0..5 -> SLOT_DAWN
            in 6..11 -> SLOT_MORNING
            in 12..17 -> SLOT_AFTERNOON
            else -> SLOT_EVENING
        }
    }

    /**
     * 联系人在 [nowMillis] 的作息地点 id（本地主城地点）：按时段读 [WxContactPlaces]
     * （凌晨 home / 上午下午 work，没有 work 用 hangouts / 晚上 hangouts 或 home），
     * 在候选里按确定性随机挑一个。地点不存在于词典、或它本身是远方地点（region 非空）
     * 时返回 null（作息只兜本地位置，远方归雾团、由标签协议管）。
     */
    fun routinePlace(data: WechatData, contactId: String, nowMillis: Long): String? {
        val map = data.map ?: return null
        val slot = slotOf(nowMillis) ?: return null
        val defaults = map.contactDefaults[contactId] ?: return null
        val candidates = when (slot) {
            SLOT_DAWN -> listOfNotNull(defaults.home)
            SLOT_EVENING -> defaults.hangouts + listOfNotNull(defaults.home)
            // 上午 / 下午：优先 work，没有 work 就在常去地点里挑。
            else -> if (defaults.work != null) listOf(defaults.work!!) else defaults.hangouts
        }.filter { it.isNotBlank() }
        if (candidates.isEmpty()) return null
        val picked = candidates[Random(contactId.hashCode() * 31 + slot).nextInt(candidates.size)]
        val place = map.places.firstOrNull { it.id == picked } ?: return null
        return if (place.region.isEmpty()) place.id else null
    }

    /**
     * 联系人在 [nowMillis] 实际所在的位置：`(placeId, region)` 二选一（另一个为空串）。
     * 覆盖顺序：剧情 / 微信标签未跨刷新段（[WechatTimeFormat.nearbySegmentKey]）时用它，
     * 跨了段即过期、回落作息；manual 永不回落（位置无效时返回 null，不给它编一个）；
     * 没有任何标签时就是作息。地图未初始化返回 null。
     */
    fun effectivePlace(data: WechatData, contact: WxContact, nowMillis: Long): Pair<String, String>? {
        val map = data.map ?: return null
        val source = contact.placeSource
        // story / wechat 标签按 placeSetAtMillis 判断是否过期：跨了刷新段即过期
        // （placeSetAtMillis 未写过 = 0 时段 key 为空串，与当前段必不同 → 视为过期）。
        val expired = (source == WechatLocationOps.SOURCE_STORY || source == WechatLocationOps.SOURCE_WECHAT) &&
            WechatTimeFormat.nearbySegmentKey(contact.placeSetAtMillis) != WechatTimeFormat.nearbySegmentKey(nowMillis)
        if (!expired) {
            val placeId = contact.placeId.orEmpty()
            if (placeId.isNotEmpty()) {
                val place = map.places.firstOrNull { it.id == placeId }
                // 地点还在词典且确是本地地点才认（被删 / 被改归远方 → 不可用）。
                if (place != null && place.region.isEmpty()) return placeId to ""
            } else if (contact.placeRegion.isNotEmpty()) {
                return "" to contact.placeRegion
            }
        }
        if (source == SOURCE_MANUAL) return null
        return routinePlace(data, contact.id, nowMillis)?.let { it to "" }
    }
}
