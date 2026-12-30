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
        if (!wxTimeKnown(nowMillis)) return null
        val hour = Instant.ofEpochMilli(nowMillis).atZone(ZoneId.systemDefault()).hour
        return when (hour) {
            in 0..5 -> SLOT_DAWN
            in 6..11 -> SLOT_MORNING
            in 12..17 -> SLOT_AFTERNOON
            else -> SLOT_EVENING
        }
    }

    /**
     * 联系人在 [nowMillis] 的作息地点名（本地主城地点）：按时段读 [WxContactPlaces]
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
        val place = map.places.firstOrNull { it.name == picked } ?: return null
        return if (place.region.isEmpty()) place.name else null
    }

    /**
     * 联系人在 [nowMillis] 实际所在的位置：`(地点名, region)` 二选一（另一个为空串）。
     * 覆盖顺序：剧情 / 微信标签未跨刷新段（[WechatTimeFormat.nearbySegmentKey]）时用它，
     * 跨了段即过期、回落作息；manual 永不回落（位置无效时返回 null，不给它编一个）；
     * 没有任何标签时就是作息。地图未初始化返回 null。
     */
    fun effectivePlace(data: WechatData, contact: WxContact, nowMillis: Long): Pair<String, String>? {
        // 有附近档案的人（转正 / 世界书关联）：动态状态以档案为唯一权威（2026-12-28），
        // 联系人身上的 place* 字段一律忽略。档案新鲜 / 作息回落，再依次取存档地点、远方区域；
        // 都没有才落到下面联系人旧链（容错）。
        val linked = WechatGreetingOps.linkedNearbyPerson(data, contact)
        if (linked != null) {
            effectiveNearby(data, linked, nowMillis)?.let { return it.first to "" }
            val linkedMap = data.map
            if (linkedMap != null) {
                val archived = linked.placeName.trim()
                if (archived.isNotEmpty()) {
                    val place = linkedMap.places.firstOrNull { it.name == archived }
                    if (place != null && place.region.isEmpty()) return archived to ""
                }
            }
            if (linked.region.isNotEmpty()) return "" to linked.region
            // 档案没位置 / 没地图：落到联系人旧链（容错，不编位置）。
        }
        val map = data.map ?: return null
        val source = contact.placeSource
        // story / wechat 标签按 placeSetAtMillis 判断是否过期：跨了刷新段即过期
        // （placeSetAtMillis 未写过 = 0 时段 key 为空串，与当前段必不同 → 视为过期）。
        val expired = (source == WechatLocationOps.SOURCE_STORY || source == WechatLocationOps.SOURCE_WECHAT) &&
            WechatTimeFormat.nearbySegmentKey(contact.placeSetAtMillis) != WechatTimeFormat.nearbySegmentKey(nowMillis)
        if (!expired) {
            val placeName = contact.placeName.orEmpty()
            if (placeName.isNotEmpty()) {
                val place = map.places.firstOrNull { it.name == placeName }
                // 地点还在词典且确是本地地点才认（被删 / 被改归远方 → 不可用）。
                if (place != null && place.region.isEmpty()) return placeName to ""
            } else if (contact.placeRegion.isNotEmpty()) {
                return "" to contact.placeRegion
            }
        }
        if (source == SOURCE_MANUAL) return null
        return routinePlace(data, contact.id, nowMillis)?.let { it to "" }
    }

    /**
     * 陌生人在 [nowMillis] 的作息回落（V4 docs/WECHAT_NEARBY_V4_DESIGN.md §2.3）：
     * `(地点名, 状态文案)`。触发条件与联系人同口径——心情档过期（[WxNearbyPerson.moodSegment]
     * != 当前刷新段）且 [WxNearbyPerson.routine] 非空；新鲜或没有作息表返回 null（维持现状，
     * 显示旧地点旧状态）。按时段选档：凌晨→home（homeStatus）、上午/下午→work 优先否则
     * hangouts（workStatus）、晚上→hangouts 与 home **一起进候选**、按确定性随机排先后
     * （种子 = personId.hashCode() * 31 + 时段序号，与联系人同法）——晚上不是人人都回家，
     * 有人有夜生活、有人宅家，同一人同一时段稳定。档位地点不在词典 / 是远方地点 → 逐档
     * 降级（如 hangouts→home→null），全空返回 null。位置与状态文案一起换：杜绝「人在家、
     * 状态在加班」的错位。状态文案为空时退回通用短句。
     */
    fun effectiveNearby(data: WechatData, person: WxNearbyPerson, nowMillis: Long): Pair<String, String>? {
        val routine = person.routine ?: return null
        val segmentKey = WechatTimeFormat.nearbySegmentKey(nowMillis)
        val moodFresh = segmentKey == person.moodSegment
        // 地点新鲜度（2026-12-28）：placeSetAtMillis 有值按它判；老档 0 回落 moodSegment
        // （保持旧行为）。任一新鲜都维持存档值——典型是剧情 / 私聊刚写了位置、心情还没刷到
        // 这一段，不能拿作息把剧情刚定的位置冲掉（statusText 可能落后一段，可接受）。
        val placeFresh = if (person.placeSetAtMillis > 0L) {
            WechatTimeFormat.nearbySegmentKey(person.placeSetAtMillis) == segmentKey
        } else {
            moodFresh
        }
        if (moodFresh || placeFresh) return null
        val map = data.map ?: return null
        val slot = slotOf(nowMillis) ?: return null
        // 候选按档位优先级排：地点在词典且是本地地点才算可用；状态跟档位走。
        var candidates = when (slot) {
            SLOT_DAWN -> listOf(
                NearbyCandidate(routine.home, routine.homeStatus, "在休息"),
            )
            SLOT_MORNING, SLOT_AFTERNOON -> listOf(
                NearbyCandidate(routine.work, routine.workStatus, "在忙"),
                NearbyCandidate(routine.hangouts.randomPick(person.id, slot), routine.hangoutStatus, "在外面"),
                NearbyCandidate(routine.home, routine.homeStatus, "在休息"),
            )
            else -> routine.hangouts.map { NearbyCandidate(it, routine.hangoutStatus, "在外面") } +
                listOf(NearbyCandidate(routine.home, routine.homeStatus, "在休息"))
        }
        // 晚上：候选（常去 + 家）按确定性随机轮转排先后——有人泡吧、有人宅家，逐档降级保留。
        if (slot == SLOT_EVENING && candidates.size > 1) {
            val shift = Random(person.id.hashCode() * 31 + slot).nextInt(candidates.size)
            candidates = candidates.drop(shift) + candidates.take(shift)
        }
        for (candidate in candidates) {
            val name = candidate.place?.trim().orEmpty()
            if (name.isEmpty()) continue
            val place = map.places.firstOrNull { it.name == name } ?: continue
            if (place.region.isNotEmpty()) continue
            val status = candidate.status.ifBlank { candidate.fallback }
            return place.name to status
        }
        return null
    }

    /**
     * 附近档案的**显示**地点（2026-12-28）：作息回落 → 存档 placeName → 已关联联系人的位置链
     * （[effectivePlace]，含 contactDefaults 兜底）。只供 UI 呈现，提示词材料仍直读存档值
     * （与 [effectiveNearby] 同一口径）。返回空串 = 真的没有位置（页面兜底「未知地点」）。
     * 场景：世界书扫描档案 / 地图生成时还没吃到作息的老档，关联联系人后也能显示地点。
     */
    fun displayNearbyPlaceName(data: WechatData, person: WxNearbyPerson, nowMillis: Long): String {
        effectiveNearby(data, person, nowMillis)?.first?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        person.placeName.trim().takeIf { it.isNotEmpty() }?.let { return it }
        val contactId = person.promotedContactId ?: return ""
        val contact = data.contacts.firstOrNull { it.id == contactId } ?: return ""
        return effectivePlace(data, contact, nowMillis)?.first.orEmpty().trim()
    }

    /** hangouts 里按确定性随机挑一个（空表返回 null）；同一人同一时段稳定。 */
    private fun List<String>.randomPick(personId: String, slot: Int): String? {
        val items = map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (items.isEmpty()) return null
        return items[Random(personId.hashCode() * 31 + slot).nextInt(items.size)]
    }

    /** 作息回落的一个档位候选：地点名（可空）+ 档位状态文案 + 文案为空时的通用短句。 */
    private data class NearbyCandidate(val place: String?, val status: String, val fallback: String)
}
