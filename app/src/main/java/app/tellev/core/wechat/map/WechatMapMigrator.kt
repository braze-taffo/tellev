package app.tellev.core.wechat.map

import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WX_MAP_SCHEMA_CURRENT
import app.tellev.core.wechat.WX_MAP_SCHEMA_V2
import app.tellev.core.wechat.WxContactPlaces
import app.tellev.core.wechat.WxFogRegion
import app.tellev.core.wechat.WxMapData
import app.tellev.core.wechat.WxPlace

/**
 * 「名称即 ID」迁移器（V2 docs/WECHAT_NEARBY_V2_DESIGN.md §3.2）：把旧档里的地点 id 引用
 * 一次性换算成地点名。解码后跑一次（[app.tellev.core.wechat.WechatStore]），以
 * [WxMapData.mapSchema] 标记保证幂等——标记 >= 当前值直接原样返回。
 *
 * 规则：
 * - 建「旧 id → 地点名」表（旧 manualName 并入 name 并标 [WxPlace.renamedByUser]）。
 * - 所有引用换名：联系人、附近的人、动态、活动、氛围事件、片区、我的位置、保底作息表。
 * - 旧档里 AI 给过坐标（或远方）的地点标已规划；没有坐标也没有来源记录的标待规划。
 * - [WxMapData.lastValidation] 引用旧 id，直接清掉（下次校验重出）。
 *
 * 纯函数，JVM 可测；没有地图的档不用迁移（引用表不存在，旧字段原样保留）。
 */
object WechatMapMigrator {

    /** A→H 契约：入口只有这一个；调用方不需要知道细节。 */
    fun migrate(data: WechatData): WechatData {
        val map = data.map ?: return data
        val base = if (map.mapSchema >= WX_MAP_SCHEMA_CURRENT) {
            data
        } else {
            // V2 之前：旧 id 引用换算成地点名；已是 V2 档（schema == 1）的直接跳到类型归一。
            val v2 = if (map.mapSchema < WX_MAP_SCHEMA_V2) migrateNames(data) else data
            migrateTypes(v2)
        }
        return repairPlaces(base)
    }

    /**
     * 待规划 / 片区错填自愈（2026-12-30，读档时幂等跑，不依赖 map schema）：
     * - 片区名被错填进 region（规划新地点时模型把【现有地点】表的「片区」列抄进 region，旧
     *   合并先置 planned=true 再写 region → 产出「已规划但不在任何雾团」的孤儿条目：不上
     *   本地图、不在待规划、跳转落空）：region 是片区名且不是雾团名 → 清空 region 还原本地
     *   地点，有合法坐标保持已规划，没有则退回待规划。
     * - 远方待规划（`地点@区域` 旧档创建即 planned=false，update 又只在 region 空时置
     *   planned）→ 区域已确定，置 planned=true。
     * - 已规划且 region 非空、但 fogRegions 里没有该区域 → 补一个雾团（缺雾团没有锚点与药丸）。
     */
    private fun repairPlaces(data: WechatData): WechatData {
        val map = data.map ?: return data
        val fogNames = map.fogRegions.map { it.name.trim() }.filter { it.isNotEmpty() }.toSet()
        val districtNames = map.districts.map { it.name.trim() }.filter { it.isNotEmpty() }.toSet()
        var changed = false
        val places = map.places.map { p ->
            val region = p.region.trim()
            val next = when {
                region.isEmpty() -> p
                region in districtNames && region !in fogNames ->
                    p.copy(region = "", planned = p.planned && p.x >= 0f && p.y >= 0f)
                !p.planned -> p.copy(planned = true)
                else -> p
            }
            if (next != p) changed = true
            next
        }
        val missingFog = places
            .filter { it.planned && it.region.isNotBlank() }
            .map { it.region.trim() }
            .filter { it.isNotEmpty() && it !in fogNames }
            .distinct()
        if (!changed && missingFog.isEmpty()) return data
        return data.copy(
            map = map.copy(
                places = places,
                fogRegions = map.fogRegions + missingFog.map { WxFogRegion(name = it) },
            ),
        )
    }

    /** 类型体系 v3：home → house（建筑形态），road / 未知类型 → other。 */
    private fun migrateTypes(data: WechatData): WechatData {
        val map = data.map ?: return data
        return data.copy(
            map = map.copy(
                places = map.places.map { it.copy(type = WxMapPlaceTypes.normalize(it.type)) },
                mapSchema = WX_MAP_SCHEMA_CURRENT,
            ),
        )
    }

    /** V2：旧 id 引用 → 地点名。 */
    private fun migrateNames(data: WechatData): WechatData {
        val map = data.map ?: return data
        // 旧 id → 最终地点名。manualName 优先（用户改过名）；重名时首个地点赢（与解析去重口径一致）。
        val idToName = LinkedHashMap<String, String>()
        val places = map.places.map { place ->
            val finalName = place.manualName?.takeIf { it.isNotBlank() } ?: place.name
            if (place.id.isNotBlank()) idToName.putIfAbsent(place.id, finalName)
            place.copy(
                name = finalName,
                manualName = null,
                renamedByUser = place.renamedByUser || !place.manualName.isNullOrBlank(),
                planned = place.region.isNotBlank() || (place.x >= 0f && place.y >= 0f),
            )
        }
        val ref: (String) -> String = { old -> idToName[old] ?: old }

        val migratedMap = map.copy(
            places = places,
            districts = map.districts.map { d ->
                d.copy(
                    places = if (d.places.isEmpty()) d.placeIds.map(ref) else d.places,
                    placeIds = emptyList(),
                )
            },
            contactDefaults = map.contactDefaults.mapValues { (_, p) -> p.mapped(ref) },
            myPlace = ref(map.myPlaceId).ifBlank { map.myPlace },
            myPlaceId = "",
            // 校验结果引用旧 id；清掉让下次校验重出。
            lastValidation = null,
            mapSchema = WX_MAP_SCHEMA_V2,
        )
        return data.copy(
            map = migratedMap,
            contacts = data.contacts.map { c ->
                val old = c.placeId ?: return@map c
                c.copy(placeName = ref(old).takeIf { it.isNotBlank() }, placeId = null)
            },
            nearbyPeople = data.nearbyPeople.map { p ->
                p.copy(placeName = ref(p.placeId), placeId = "")
            },
            localFeed = data.localFeed?.let { feed ->
                feed.copy(posts = feed.posts.map { it.copy(placeName = ref(it.placeId), placeId = "") })
            },
            activities = data.activities.map { it.copy(placeName = ref(it.placeId), placeId = "") },
            localEvents = data.localEvents.map { it.copy(placeName = ref(it.placeId), placeId = "") },
        )
    }

    /** 保底作息表的三个槽位都可能是旧 id：逐个过表（本来就是名字的查不到、原样保留）。 */
    private fun WxContactPlaces.mapped(ref: (String) -> String): WxContactPlaces = copy(
        home = home?.takeIf { it.isNotBlank() }?.let(ref),
        work = work?.takeIf { it.isNotBlank() }?.let(ref),
        hangouts = hangouts.map(ref),
    )
}
