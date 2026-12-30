package app.tellev.core.wechat.map

import app.tellev.core.wechat.NearbyChatStore
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WX_MAP_SCHEMA_CURRENT
import app.tellev.core.wechat.WxContactPlaces
import app.tellev.core.wechat.WxMapData
import app.tellev.core.wechat.WxFogRegion
import app.tellev.core.wechat.WxNearbyPerson
import app.tellev.core.wechat.WxNearbyRoutine
import app.tellev.core.wechat.WxPlace
import kotlin.math.sqrt

/**
 * 地图相关的档内操作（纯函数，JVM 可测；V2 docs/WECHAT_NEARBY_V2_DESIGN.md §3.3 / §4.3 / §4.4）。
 */
object WechatMapOps {

    /**
     * 改地点名 = 级联：地点名 + 同一次落盘里所有引用（联系人、附近的人、动态、活动、
     * 氛围事件、片区、保底作息表、我的位置）一起换名。改完不会出现引用断掉的状态。
     * [oldName] 不存在时返回 null（调用方原样落盘）。
     */
    fun renamePlaceCascade(data: WechatData, oldName: String, newName: String): WechatData? {
        if (oldName.isBlank() || newName.isBlank() || oldName == newName) return null
        val map = data.map ?: return null
        if (map.places.none { it.name == oldName }) return null
        return data.copy(
            map = map.copy(
                places = map.places.map { p -> if (p.name == oldName) p.copy(name = newName, renamedByUser = true) else p },
                districts = map.districts.map { d -> d.copy(places = d.places.map { it.ref(oldName, newName) }) },
                contactDefaults = map.contactDefaults.mapValues { (_, v) -> v.copy(
                    home = v.home.refOrNull(oldName, newName),
                    work = v.work.refOrNull(oldName, newName),
                    hangouts = v.hangouts.map { it.ref(oldName, newName) },
                ) },
                myPlace = map.myPlace.ref(oldName, newName),
                myHomes = map.myHomes.map { it.ref(oldName, newName) },
            ),
            contacts = data.contacts.map { c ->
                if (c.placeName == oldName) c.copy(placeName = newName) else c
            },
            nearbyPeople = data.nearbyPeople.map { p ->
                // V4 §5：routine 里的地点名引用与 placeName 同待遇，一起换名（不出现断引用）。
                val routine = p.routine?.renamed(oldName, newName)
                if (p.placeName == oldName || routine != p.routine) p.copy(placeName = p.placeName.ref(oldName, newName), routine = routine)
                else p
            },
            localFeed = data.localFeed?.let { f ->
                f.copy(posts = f.posts.map { it.copy(placeName = it.placeName.ref(oldName, newName)) })
            },
            activities = data.activities.map { a -> a.copy(placeName = a.placeName.ref(oldName, newName)) },
            localEvents = data.localEvents.map { e -> e.copy(placeName = e.placeName.ref(oldName, newName)) },
        )
    }

    // ------------------------------------------------------------------
    // 全量替换（V2 §4.3）
    // ------------------------------------------------------------------

    /**
     * 全量替换：新图整体替换旧图；renamedByUser 的地点新图里没有同名 → 追加旧地点（保名）；
     * 保留的人（世界书角色 / 用户创建 / 已转正 / interacted）的 placeName 按名字对、对不上置空；
     * 未保留的附近的人连打招呼记录一起删（调用方只在 AI 成功后调它，失败一个不动由调用方保证）。
     * contactDefaults（用新图重出的）引用新图没有的名字 → 置空。
     */
    fun applyFullMapReplace(current: WxMapData, parsed: WxMapData, data: WechatData): WechatData {
        val renamedNames = current.places.filter { it.renamedByUser }.mapTo(HashSet()) { it.name.trim() }
        val newNames = parsed.places.mapTo(HashSet()) { it.name.trim() }
        // ★ 名字必须沿用：新图里同名的标回 renamedByUser；没有同名 → 追加旧地点（保名）。
        val places = parsed.places.map { p -> if (p.name.trim() in renamedNames) p.copy(renamedByUser = true) else p } +
            current.places.filter { it.renamedByUser && it.name.trim() !in newNames }
        val preMap = parsed.copy(
            id = current.id,
            places = places,
            createdAtMillis = current.createdAtMillis,
            lastValidation = null,
            mapSchema = WX_MAP_SCHEMA_CURRENT,
        )
        val names = preMap.places.mapTo(HashSet()) { it.name.trim() }
        // contactDefaults / myHomes 引用了新图没有的名字 → 置空（V2 §4.3）。
        val nextMap = preMap.copy(
            contactDefaults = preMap.contactDefaults.mapValues { (_, v) -> v.blankUnknown(names) },
            myHomes = preMap.myHomes.map { it.trim() }.filter { it.isNotEmpty() && it in names }.distinct(),
        )
        val retained = data.nearbyPeople.filter { keepThroughFullReplace(it) }
        val removedIds = data.nearbyPeople.filterNot { keepThroughFullReplace(it) }.mapTo(HashSet()) { it.id }
        return NearbyChatStore.removeAll(data, removedIds).copy(
            map = nextMap,
            nearbyPeople = retained.map { p ->
                val place = p.placeName.trim()
                val placeBlanked = place.isNotEmpty() && place !in names
                // V4 §5：routine 引用与新图对不上 → 置空（与 contactDefaults 同待遇）。
                val routine = p.routine?.blankUnknownRoutine(names)
                if (placeBlanked || routine != p.routine) {
                    p.copy(placeName = if (placeBlanked) "" else p.placeName, routine = routine)
                } else {
                    p
                }
            },
        )
    }

    /** 全量替换时保留的人：世界书角色、用户创建、已转正、已互动（V2 §4.3）。 */
    private fun keepThroughFullReplace(person: WxNearbyPerson): Boolean =
        person.source == SOURCE_WORLDBOOK ||
            person.source == SOURCE_USER ||
            person.promotedContactId != null ||
            person.interacted

    private const val SOURCE_WORLDBOOK = "worldbook"
    private const val SOURCE_USER = "user"

    // ------------------------------------------------------------------
    // 增量合并（V2 §4.4 规则 1–7）
    // ------------------------------------------------------------------

    /** 增量合并的结果：[data] 为 null 表示有需要确认的删除（[blockedRemovals]）且未获允许，不要落盘。 */
    data class WxMapIncMerge(
        val data: WechatData?,
        /** AI 的 note，原样给 UI 显示。 */
        val note: String = "",
        /** 被联系人作息 / 人引用、需要确认才能删的地点名。 */
        val blockedRemovals: List<String> = emptyList(),
    )

    /**
     * 增量合并（V2 §4.4）：
     *  - add 名字已存在 → 按 update 处理；本地地点满 16（planned 的本地地点数）不加（远方不受限）；
     *  - update 名字对不上 → 整条丢；只改给出来的字段；○（planned=false）补齐坐标后 planned=true；
     *  - newName 只在 [allowRename]（用户反馈明确说了话）时接受，走 [renamePlaceCascade] 级联；
     *  - remove 被引用（联系人保底作息 / 联系人 placeName / 附近的人 placeName）且 [allowRemove]=false
     *    → 返回 [WxMapIncMerge.blockedRemovals] 让调用方弹确认；确认后删地点 + 相关引用置空；
     *  - districts 按名字 upsert（成员过滤成现存地点）；被改动地点的坐标越界夹回、重叠沿连线推开；
     *  - 路网 / 片区 / 环境由现有 layout 自动重算（调用方拿结果落盘即可）。
     */
    internal fun applyIncrementalChanges(
        map: WxMapData,
        data: WechatData,
        result: WxMapGenerator.WxMapIncResult,
        allowRemove: Boolean = false,
        allowRename: Boolean = false,
    ): WxMapIncMerge {
        val blocked = result.remove.filter { name -> hasInhabitants(data, name) }
        if (result.remove.isNotEmpty() && blocked.isNotEmpty() && !allowRemove) {
            return WxMapIncMerge(data = null, note = result.note, blockedRemovals = blocked)
        }

        val places = LinkedHashMap<String, WxPlace>()
        map.places.forEach { places[it.name] = it }
        var localCount = places.values.count { it.region.isBlank() && it.planned }
        val changedNames = HashSet<String>()
        val renames = mutableListOf<Pair<String, String>>()

        // 规则 1：add（名字已存在 → 按 update 处理；本地满 16 不加）。
        for (add in result.add) {
            val name = add.name.trim()
            if (name.isEmpty()) continue
            val existing = places[name]
            if (existing != null) {
                places[name] = applyUpdate(
                    existing,
                    WxMapGenerator.WxMapIncUpdate(
                        name = name,
                        type = add.type,
                        size = add.size.ifBlank { null },
                        x = add.x.takeIf { it >= 0f },
                        y = add.y.takeIf { it >= 0f },
                        road = add.road.ifBlank { null },
                        region = add.region.ifBlank { null },
                        description = add.description.ifBlank { null },
                    ),
                )
                changedNames += name
                continue
            }
            if (add.region.isBlank()) {
                if (localCount >= WxMapRules.MAX_LOCAL_PLACES) continue
                localCount++
            }
            places[name] = add
            changedNames += name
        }

        // 规则 2 / 3：update（名字对不上整条丢；只改给出来的字段；○ 补齐坐标转已规划）。
        for (update in result.update) {
            val name = update.name.trim()
            val existing = places[name] ?: continue
            places[name] = applyUpdate(existing, update)
            changedNames += name
            val newName = update.newName?.trim()
            if (allowRename && !newName.isNullOrEmpty() && newName != name) renames += name to newName
        }

        // 规则（remove 确认后）：删地点 + 相关引用置空。
        var nextData = data
        for (name in result.remove) {
            if (name !in places) continue
            places.remove(name)
            nextData = removePlaceRefs(nextData, name)
        }

        // 规则 5：districts 按名字 upsert；成员过滤成现存地点。
        val districts = map.districts.toMutableList()
        for (district in result.districts) {
            val name = district.name.trim()
            if (name.isEmpty()) continue
            val index = districts.indexOfFirst { it.name == name }
            val upserted = district.copy(
                name = name,
                places = district.places.map { it.trim() }.filter { it in places },
                // V7 §2.3：districts 增量支持 direction；新回复没给方位时沿用旧片区的。
                direction = district.direction.ifBlank { districts.getOrNull(index)?.direction.orEmpty() },
            )
            if (index >= 0) districts[index] = upserted else districts += upserted
        }
        // 顺带清掉指向已删地点的旧片区成员。
        val sanitizedDistricts = districts.map { d -> d.copy(places = d.places.filter { it in places }) }

        // 本轮改动里变成已规划的远方地点：region 不在 fogRegions 时补一个雾团（缺雾团就没有
        // 锚点，跳转 / 雾团药丸都落空，2026-12-30 远端待规划修复）。
        val missingFogRegions = places.values
            .filter { it.name in changedNames && it.planned && it.region.isNotBlank() }
            .map { it.region.trim() }
            .filter { region -> map.fogRegions.none { it.name.trim() == region } }
            .distinct()
        val nextMap = map.copy(
            places = places.values.toList(),
            districts = sanitizedDistricts,
            fogRegions = map.fogRegions + missingFogRegions.map { WxFogRegion(name = it) },
            lastValidation = null,
        )
        var working = nextData.copy(map = nextMap)
        // 规则 2：newName 走级联改名（地点 + 全部引用，一次落盘内不出现断引用）。
        for ((old, new) in renames) {
            working = renamePlaceCascade(working, old, new) ?: working
        }
        // 规则 4：被改动地点的坐标越界夹回、与现有地点重叠沿连线推开（局部兜底，AI 只被告知规则）。
        working = working.copy(map = repairChangedCoords(working.map!!, changedNames))

        return WxMapIncMerge(data = working, note = result.note.trim())
    }

    /**
     * 只改给出来的字段；○（planned=false）转已规划的口径（2026-12-30 修）：
     *  - 本地待规划（region 空）：必须有合法 x/y 才算规划完成，按本地地点落位；update 里带出来的
     *    非空 region 一律忽略——模型常把【现有地点】表的「片区」列抄进 region，旧实现先置
     *    planned=true 再写 region，造出「已规划但 region 不是任何雾团」的孤儿条目（不上图、
     *    不在待规划、跳转没目标）。没坐标时保持待规划，region 也不写，免得脱离待规划列表；
     *  - 远方待规划（region 非空，来自 `<location>地点@区域`）：区域已确定，规划即转已规划；
     *    坐标可有可无，update 给的 region 非空才覆盖。
     */
    private fun applyUpdate(place: WxPlace, update: WxMapGenerator.WxMapIncUpdate): WxPlace {
        var p = place
        update.type?.let { p = p.copy(type = WxMapPlaceTypes.normalize(it)) }
        // V7 §2.3：增量 add / update 支持 size；非法值归一后为空串（布局再按类型默认表补）。
        update.size?.let { p = p.copy(size = WxMapPlaceSizes.normalize(it)) }
        update.road?.let { p = p.copy(road = it.trim()) }
        update.description?.let { p = p.copy(description = it.trim()) }
        val x = update.x
        val y = update.y
        val hasCoord = x != null && y != null
        val updateRegion = update.region?.trim()?.takeIf { it.isNotEmpty() }
        if (!p.planned) {
            if (p.region.isBlank()) {
                if (hasCoord) {
                    p = p.copy(x = x!!, y = y!!, region = "", planned = true)
                }
            } else {
                if (hasCoord) p = p.copy(x = x!!, y = y!!)
                if (updateRegion != null) p = p.copy(region = updateRegion)
                p = p.copy(planned = true)
            }
        } else {
            if (hasCoord) p = p.copy(x = x!!, y = y!!)
            update.region?.let { p = p.copy(region = it.trim()) }
        }
        return p
    }

    /**
     * 被改动的本地地点做局部坐标兜底：越界夹回边距；与任何已落位本地地点距离 < [WxMapRules.OVERLAP]
     * 时沿连线推开。只动 [changedNames] 里的地点（校验只看被改动的地点，§4.4 规则 4）。
     */
    private fun repairChangedCoords(map: WxMapData, changedNames: Set<String>): WxMapData {
        val local = map.places.filter { it.region.isBlank() && it.planned && it.x >= 0f && it.y >= 0f }
        // 被改动的地点：缺坐标（负值，交引擎补位）不参与；越界坐标照样夹回。
        val changed = map.places.filter {
            it.name in changedNames && it.region.isBlank() && it.planned &&
                (it.x >= 0f || it.y >= 0f)
        }
        if (changed.isEmpty()) return map
        val others = local.filterNot { it.name in changedNames }
        val repaired = HashMap<String, Pair<Float, Float>>()
        for (place in changed) {
            var x = place.x.coerceIn(WxMapRules.MARGIN, 1f - WxMapRules.MARGIN)
            var y = place.y.coerceIn(WxMapRules.MARGIN, 1f - WxMapRules.MARGIN)
            var moved = x != place.x || y != place.y
            repeat(PUSH_ROUNDS) {
                for (other in others) {
                    val ox = repaired[other.name]?.first ?: other.x
                    val oy = repaired[other.name]?.second ?: other.y
                    val d = dist(x, y, ox, oy)
                    if (d >= WxMapRules.OVERLAP) continue
                    val need = WxMapRules.OVERLAP - d + 0.004f
                    val dirX: Float
                    val dirY: Float
                    if (d < 1e-5f) {
                        dirX = 1f
                        dirY = 0f
                    } else {
                        dirX = (x - ox) / d
                        dirY = (y - oy) / d
                    }
                    x = (x + dirX * need).coerceIn(WxMapRules.MARGIN, 1f - WxMapRules.MARGIN)
                    y = (y + dirY * need).coerceIn(WxMapRules.MARGIN, 1f - WxMapRules.MARGIN)
                    moved = true
                }
            }
            if (moved) repaired[place.name] = x to y
        }
        if (repaired.isEmpty()) return map
        return map.copy(
            places = map.places.map { p ->
                repaired[p.name]?.let { (x, y) -> p.copy(x = x, y = y, fixed = true) } ?: p
            },
        )
    }

    private const val PUSH_ROUNDS = 4

    private fun dist(ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = ax - bx
        val dy = ay - by
        return sqrt(dx * dx + dy * dy)
    }

    // ------------------------------------------------------------------
    // 删地点（级联置空引用）
    // ------------------------------------------------------------------

    /**
     * 「X 住在这里 / Y 在这里」：删地点前要确认的依据——保底作息表（contactDefaults）、
     * 我的住处（myHomes）、联系人或附近的人的 placeName 指向它、或某个陌生人的三档作息
     * （V4 §5）引用它。返回 true = 有人住 / 常去，需要确认。
     */
    fun hasInhabitants(data: WechatData, placeName: String): Boolean {
        val name = placeName.trim()
        if (name.isEmpty()) return false
        if (data.map?.contactDefaults?.any { (_, v) ->
                v.home == name || v.work == name || name in v.hangouts
            } == true
        ) {
            return true
        }
        if (data.map?.myHomes?.contains(name) == true) return true
        if (data.contacts.any { it.placeName == name }) return true
        if (data.nearbyPeople.any { it.placeName == name }) return true
        if (data.nearbyPeople.any { p ->
                p.routine?.let { it.home == name || it.work == name || name in it.hangouts } == true
            }
        ) {
            return true
        }
        return false
    }

    /**
     * 删地点 + 相关引用置空（同一次落盘）：片区成员、保底作息表、我的位置、联系人 / 附近的人 /
     * 动态 / 活动 / 氛围事件的 placeName。地点不存在时返回 null（调用方原样落盘）。
     */
    fun removePlaceCascade(data: WechatData, placeName: String): WechatData? {
        val name = placeName.trim()
        val map = data.map ?: return null
        if (name.isEmpty() || map.places.none { it.name == name }) return null
        return removePlaceRefs(data, name)
    }

    /** [removePlaceCascade] 的本体：假定地点存在，引用置空。 */
    private fun removePlaceRefs(data: WechatData, name: String): WechatData {
        val map = data.map
        return data.copy(
            map = map?.copy(
                places = map.places.filterNot { it.name == name },
                districts = map.districts.map { d -> d.copy(places = d.places.filterNot { it == name }) },
                contactDefaults = map.contactDefaults.mapValues { (_, v) -> v.copy(
                    home = v.home.takeIf { it != name },
                    work = v.work.takeIf { it != name },
                    hangouts = v.hangouts.filterNot { it == name },
                ) },
                myPlace = map.myPlace.takeIf { it != name }.orEmpty(),
                myHomes = map.myHomes.filterNot { it == name },
            ),
            contacts = data.contacts.map { c -> if (c.placeName == name) c.copy(placeName = null) else c },
            nearbyPeople = data.nearbyPeople.map { p ->
                // V4 §5：routine 引用同待遇——被删地点的槽位置空（逐槽，不清整档）。
                val routine = p.routine?.let {
                    if (it.home == name || it.work == name || name in it.hangouts) {
                        it.copy(
                            home = it.home.takeIf { h -> h != name }.orEmpty(),
                            work = it.work.takeIf { w -> w != name }.orEmpty(),
                            hangouts = it.hangouts.filterNot { h -> h == name },
                        )
                    } else {
                        it
                    }
                }
                if (p.placeName == name || routine != p.routine) p.copy(placeName = p.placeName.takeIf { it != name }.orEmpty(), routine = routine)
                else p
            },
            localFeed = data.localFeed?.let { f ->
                f.copy(posts = f.posts.map { it.copy(placeName = it.placeName.takeIf { n -> n != name }.orEmpty()) })
            },
            activities = data.activities.map { a -> a.copy(placeName = a.placeName.takeIf { n -> n != name }.orEmpty()) },
            localEvents = data.localEvents.map { e -> e.copy(placeName = e.placeName.takeIf { n -> n != name }.orEmpty()) },
        )
    }

    /** 引用换名：等于 [oldName] 才换，其余原样。 */
    private fun String.ref(oldName: String, newName: String): String = if (this == oldName) newName else this

    /** 可空版引用换名：null 原样返回。 */
    private fun String?.refOrNull(oldName: String, newName: String): String? =
        this?.let { if (it == oldName) newName else it }

    /** 陌生人三档作息的引用换名（V4 §5）：三档槽位逐个过表，无变化返回原对象。 */
    private fun WxNearbyRoutine.renamed(oldName: String, newName: String): WxNearbyRoutine {
        val next = copy(
            home = home.ref(oldName, newName),
            work = work.ref(oldName, newName),
            hangouts = hangouts.map { it.ref(oldName, newName) },
        )
        return if (next == this) this else next
    }

    /** 陌生人三档作息：引用不在 [names] 里的槽位 → 置空（全量替换后对不上的兜底，V4 §5）。 */
    private fun WxNearbyRoutine.blankUnknownRoutine(names: Set<String>): WxNearbyRoutine = copy(
        home = home.trim().takeIf { it.isNotEmpty() && it in names }.orEmpty(),
        work = work.trim().takeIf { it.isNotEmpty() && it in names }.orEmpty(),
        hangouts = hangouts.map { it.trim() }.filter { it.isNotEmpty() && it in names }.distinct(),
    )

    /** 保底作息表：引用不在 [names] 里的地点名 → 置空（全量替换后地点对不上的兜底，V2 §4.3）。 */
    private fun WxContactPlaces.blankUnknown(names: Set<String>): WxContactPlaces = copy(
        home = home?.trim()?.takeIf { it.isNotEmpty() && it in names },
        work = work?.trim()?.takeIf { it.isNotEmpty() && it in names },
        hangouts = hangouts.map { it.trim() }.filter { it.isNotEmpty() && it in names },
    )
}
