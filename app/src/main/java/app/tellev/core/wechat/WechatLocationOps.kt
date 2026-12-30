package app.tellev.core.wechat

import app.tellev.core.model.ChatMessage
import app.tellev.core.model.MessageReasoning

/**
 * 位置标签协议的解析与落档（M2；设计纪要 docs/WECHAT_MAP_NEARBY_DESIGN.md §2 / §18.5）。
 * 三条入口都被契约预埋进 WechatComms：
 *  - [applyStoryLocations]：正文楼层同步（syncWithStory）时，扫楼层文本里的
 *    `<location>角色=地点</location>`（可嵌在 `<game>` 等包裹标签内），更新角色与「我」的位置、
 *    把生地名增量追加进地点词典（AI 只按名字精确匹配，没有就增量追加）。
 *  - [applyChatReplyLocations]：微信回复落地后，扫回复文本里的 `<location>` 块（2026-12-24
 *    新协议：私聊每轮必带，标签从回复里剥掉不进气泡），更新联系人位置与词典。
 *  - [applyReplyLocations]：微信回复落地后，从回复的 `[定位]` 行更新该窗口联系人的位置。
 * 解析严格校验：烂格式丢弃，不污染词典；没声明就保持原位置或按作息表（[WechatRoutine]）回落。
 * 新增生地名落为 `planned=false` 的待规划地点，发现页「地图」行红点由它现算
 * （2026-12-28 单源化：事件灯 `discoverDot` 已删除）。
 */
internal object WechatLocationOps {

    /** `<location>` / `</location>` 标签本体（忽略大小写、容忍标签两侧空格）。 */
    private val LOCATION_OPEN = Regex("""<\s*location\s*>""", RegexOption.IGNORE_CASE)
    private val LOCATION_CLOSE = Regex("""<\s*/\s*location\s*>""", RegexOption.IGNORE_CASE)

    /** 一对配好的位置块标签区间。 */
    private data class LocationBlock(val open: IntRange, val close: IntRange)

    /**
     * 找出文本里所有成对的位置块。配对规则：**每个结束标签配它前面最近的、还没被配走的
     * 开始标签**（逆向配对）。思维块里常写示例句「只输出标签 + `<location>`块…」——
     * 那个孤零零的行内开始标签在前、真正的块在后：旧正则按「开始标签→最近的结束标签」
     * 懒匹配，会把示例和真正的 `<wechat>` 消息块一起吞掉（2026-12-26 实炸）；
     * 逆向配对时它抢不到任何结束标签，真块照常配对。合法行内块（如
     * `<game><location>…</location></game>`）不受影响。
     */
    private fun locationBlocks(text: String): List<LocationBlock> {
        val opens = LOCATION_OPEN.findAll(text).map { it.range }.toList()
        val closes = LOCATION_CLOSE.findAll(text).map { it.range }.toList()
        if (opens.isEmpty() || closes.isEmpty()) return emptyList()
        val out = mutableListOf<LocationBlock>()
        var oi = opens.lastIndex
        for (close in closes.asReversed()) {
            while (oi >= 0 && opens[oi].first > close.first) oi--
            if (oi >= 0) {
                out += LocationBlock(opens[oi], close)
                oi--
            }
        }
        // 按书写顺序返回（同一人多行声明时「后面的覆盖前面」，顺序不能反）。
        return out.sortedBy { it.open.first }
    }

    /** 「我」的写法之一（另一个是用户昵称本身）。 */
    private const val ME_NAME = "我"

    /** 位置来源（[WxContact.placeSource]）：正文标签。 */
    const val SOURCE_STORY = "story"

    /** 位置来源（[WxContact.placeSource]）：微信 `[定位]` 消息。 */
    const val SOURCE_WECHAT = "wechat"

    /** 地点名的远方区域后缀（`地点@区域`）。 */
    private val REGION_MARKS = charArrayOf('@', '＠')

    /**
     * 把回复文本里的 `<location>` 块整块剥掉（替换成一个空格）：标签是给 app 读的，
     * 不能漏进消息行解析（WechatReplyParser）变成气泡或乱行。
     * 先剥思维块再剥位置块（2026-12-26）：思维的示例行可能整行写一个假 `<location>`，
     * 不剥思维会被当成真块，连带吃掉真正的 `<wechat>` 消息块。
     */
    fun stripLocationBlocks(text: String): String {
        val withoutThink = MessageReasoning.block.replace(text, " ")
        val blocks = locationBlocks(withoutThink)
        if (blocks.isEmpty()) return withoutThink
        val sb = StringBuilder(withoutThink)
        for (block in blocks.asReversed()) sb.replace(block.open.first, block.close.last + 1, " ")
        return sb.toString()
    }

    /**
     * 一次位置解析的完整结果（2026-12-28）：落地后的手机 + 本次真正新增的生地名 + 没对上
     * 任何人的声明名。[data] 与 [applyStoryLocations] 的返回值相同；两个名单给「新地点待
     * 规划」/「位置声明没认出」提示用（以前这两种情况都是静默，用户看不出位置为什么没动）。
     */
    data class StoryLocationResult(
        val data: WechatData,
        val addedPlaces: List<String> = emptyList(),
        val unresolvedNames: List<String> = emptyList(),
    )

    /**
     * 正文楼层同步时的位置解析钩子。逐层剥掉内嵌思考块（与抽块同一套 [MessageReasoning.block]），
     * 再扫所有 `<location>` 块：块内每行 `角色=地点`（可带 `地点@区域` 标注远方区域）。
     * [data.map] 为 null（地图未初始化）时原样返回，不解析也不建词典。
     */
    fun applyStoryLocations(data: WechatData, messages: List<ChatMessage>): WechatData =
        applyStoryLocationsTracked(data, messages).data

    /** [applyStoryLocations] 的带账版本：多返回本次新增的生地名与没认出的角色名。 */
    fun applyStoryLocationsTracked(data: WechatData, messages: List<ChatMessage>): StoryLocationResult =
        storyFloorsTracked(data, messages) { true }

    /**
     * 分支楼层的位置解析（2026-12-28 二期，白名单版）：只认「主角（个人分支）/ 群成员
     * （群聊分支）+ 我」的行——[allowedContactIds] / [allowedNearbyIds] 分别是放行的联系人 /
     * 附近档案 id；不在名单里的行**直接跳过**：不落档、不建词典条目、也不记 unresolved（分支
     * 是另一条时间线，别的主线人物的位置声明不归它管）。名字对不上任何人的行仍记
     * [StoryLocationResult.unresolvedNames]（抓主角名写错）。调用方传分支自生楼层
     * （`branchFloorsAfterAnchor()`），前缀快照里的旧声明因此不被重扫。
     */
    fun applyBranchLocationsTracked(
        data: WechatData,
        messages: List<ChatMessage>,
        allowedContactIds: Set<String>,
        allowedNearbyIds: Set<String>,
    ): StoryLocationResult = storyFloorsTracked(data, messages) { who ->
        when (who) {
            is StoryWho.Me -> true
            is StoryWho.Contact -> who.contact.id in allowedContactIds
            is StoryWho.Nearby -> who.personId in allowedNearbyIds
        }
    }

    /** 扫楼层文本落位置（共用实现）：[allowed] 决定一条声明是否落档（正文入口恒真）。 */
    private fun storyFloorsTracked(
        data: WechatData,
        messages: List<ChatMessage>,
        allowed: (StoryWho) -> Boolean,
    ): StoryLocationResult {
        if (data.map == null) return StoryLocationResult(data)
        val text = messages.joinToString("\n") { MessageReasoning.block.replace(it.content, " ") }
        return applyLocationTextTracked(data, text, allowed)
    }

    /**
     * 微信回复落地时的位置解析钩子（`<location>` 标签协议，2026-12-24）：传**原始**回复
     * 文本（块还在里面），这里扫块落位置与词典。消息行走的是剥过块的文本（调用方先用
     * [stripLocationBlocks] 剥再 parseLines），两不干扰。[data.map] 为 null 时原样返回。
     */
    fun applyChatReplyLocations(data: WechatData, reply: String): WechatData =
        applyChatReplyLocationsTracked(data, reply).data

    /** [applyChatReplyLocations] 的记账版（2026-12-29）：带出新增地名 / 未认出名单。 */
    fun applyChatReplyLocationsTracked(data: WechatData, reply: String): StoryLocationResult {
        if (data.map == null) return StoryLocationResult(data)
        // 思维块里的示例 `<location>` 不是声明：先剥思维再扫（2026-12-26）。
        return applyLocationTextTracked(data, MessageReasoning.block.replace(reply, " "))
    }

    /** 扫一段文本里的所有 `<location>` 行并落档（调用方保证 [data.map] 非 null）。 */
    private fun applyLocationText(data: WechatData, text: String): WechatData =
        applyLocationTextTracked(data, text) { true }.data

    /** 一次解析的记账：本次新追加的生地名 / 含 `=` 却对不上任何人的角色名。 */
    private class LocationTracker {
        val added = LinkedHashSet<String>()
        val unresolved = LinkedHashSet<String>()
    }

    private fun applyLocationTextTracked(
        data: WechatData,
        text: String,
        allowed: (StoryWho) -> Boolean = { true },
    ): StoryLocationResult {
        val map = data.map ?: return StoryLocationResult(data)
        val tracker = LocationTracker()
        // ① 收集全部有效声明（按出现顺序，同一人后面写的覆盖前面写的）；
        // 不在白名单里的（分支入口）在这里丢弃——词典条目 / unresolved 都不碰。
        val settings = mutableListOf<StorySetting>()
        for (block in locationBlocks(text)) {
            val body = text.substring(block.open.last + 1, block.close.first)
            for (line in body.lines()) {
                for (setting in parseSettings(line, data, tracker)) {
                    if (allowed(setting.who)) settings += setting
                }
            }
        }
        if (settings.isEmpty()) {
            return StoryLocationResult(data, unresolvedNames = tracker.unresolved.toList())
        }
        var places = map.places
        var fogRegions = map.fogRegions
        val byName = HashMap<String, WxPlace>()
        for (place in places) byName.putIfAbsent(place.name.trim(), place)
        val contactUpdates = HashMap<String, ContactPlace>()
        val nearbyUpdates = HashMap<String, ContactPlace>()
        var myPlace: String? = null
        var myFogRegion: String? = null
        for (setting in settings) {
            val existing = byName[setting.place]
            val place = existing ?: run {
                val remote = setting.region.isNotEmpty()
                val added = WxPlace(
                    name = setting.place,
                    type = "other",
                    region = setting.region,
                    source = "ai",
                    // 本地生地名：只有名字，待规划（不画图、不占名额，V2 §4.2）；远方声明
                    // （`地点@区域`）区域已确定，直接算已规划（2026-12-30：以前永远 planned=false，
                    // 规划请求的 update 又只在 region 空时置 planned，这类地点永远留在待规划）。
                    planned = remote,
                )
                byName[setting.place] = added
                places = places + added
                // 本地待规划才提醒「去地图规划新地点」；远方区域已上图（下方补雾团），不进提醒。
                if (!remote) tracker.added += added.name
                added
            }
            val contactPlace = ContactPlace(
                // 远方角色不挂本地地点：placeName 置空、只挂区域。
                placeName = if (setting.region.isEmpty()) place.name else null,
                region = setting.region,
            )
            when (val who = setting.who) {
                is StoryWho.Me ->
                    // 「我」：本地挂地点名，远方只挂区域（二选一，另一个清空）。
                    if (setting.region.isEmpty()) {
                        myPlace = place.name
                        myFogRegion = ""
                    } else {
                        myPlace = ""
                        myFogRegion = setting.region
                    }
                // 有附近档案的人（转正 / 世界书关联）：写档案（2026-12-28 唯一权威），
                // 不再写联系人 place 字段（读侧已忽略，避免出现第三份值）。
                is StoryWho.Contact -> {
                    val linked = WechatGreetingOps.linkedNearbyPerson(data, who.contact)
                    if (linked != null) nearbyUpdates[linked.id] = contactPlace
                    else contactUpdates[who.contact.id] = contactPlace
                }
                // 临时会话的陌生人：挂到附近档案上（地图 / 附近列表读的就是它）。
                is StoryWho.Nearby -> nearbyUpdates[who.personId] = contactPlace
            }
        }
        // `地点@区域` 声明的远方区域必须是已登记雾团：不在 fogRegions 里就补一个
        // （缺雾团就没有锚点与药丸，地图上找不到这个区域，跳转也落空，2026-12-30）。
        for (region in settings.map { it.region }.filter { it.isNotEmpty() }) {
            if (fogRegions.none { it.name.trim() == region }) fogRegions = fogRegions + WxFogRegion(name = region)
        }
        if (contactUpdates.isEmpty() && nearbyUpdates.isEmpty() && myPlace == null && myFogRegion == null &&
            places == map.places && fogRegions == map.fogRegions
        ) {
            return StoryLocationResult(data, addedPlaces = tracker.added.toList(), unresolvedNames = tracker.unresolved.toList())
        }
        // 本地新增生地名落成 planned=false 的待规划地点：发现页地图行红点由它现算
        // （wxDiscoverDotState 的 mapHasPlan），不再单独点事件灯（2026-12-28 单源化）。
        val newMap = map.copy(
            places = places,
            fogRegions = fogRegions,
            myPlace = myPlace ?: map.myPlace,
            myFogRegion = myFogRegion ?: map.myFogRegion,
        )
        val updatedData = data.copy(
            map = newMap,
            contacts = data.contacts.map {
                val update = contactUpdates[it.id] ?: return@map it
                // 幂等（2026-12-28）：值与来源都没变时不更新时间戳 / 不产生新对象，
                // 避免每轮楼层同步都算一次变化、触发无谓回写。
                if (it.placeName.orEmpty() == update.placeName.orEmpty() &&
                    it.placeRegion == update.region && it.placeSource == SOURCE_STORY
                ) {
                    it
                } else {
                    it.copy(
                        placeName = update.placeName,
                        placeRegion = update.region,
                        placeSource = SOURCE_STORY,
                        placeSetAtMillis = data.nowMillis,
                    )
                }
            },
            nearbyPeople = data.nearbyPeople.map { person ->
                val update = nearbyUpdates[person.id] ?: return@map person
                if (person.placeName == update.placeName.orEmpty() && person.region == update.region) {
                    person
                } else {
                    person.copy(
                        placeName = update.placeName.orEmpty(),
                        region = update.region,
                        // 档案上的位置写入时间（2026-12-28）：剧情声明的位置同样有新鲜度。
                        placeSetAtMillis = data.nowMillis,
                    )
                }
            },
        )
        return StoryLocationResult(
            updatedData,
            addedPlaces = tracker.added.toList(),
            unresolvedNames = tracker.unresolved.toList(),
        )
    }

    /**
     * 微信回复落地时的位置解析钩子（[lines] 为该窗口解析出的消息行）：`[定位]` 行
     * （[WechatReplyParser.ParsedLine.targetName] = 地点名，note = 地址）更新该窗口联系人的
     * 位置。词典精确同名，没有就追加新地点再挂；其余行不动。
     * [data.map] 为 null 或窗口没有对应联系人（群聊）时原样返回。
     */
    fun applyReplyLocations(data: WechatData, chatId: String, lines: List<WechatReplyParser.ParsedLine>): WechatData =
        applyReplyLocationsTracked(data, chatId, lines).data

    /** [applyReplyLocations] 的记账版（2026-12-29）：带出本次新追加的待规划地名（横幅提醒用）。 */
    class ReplyLocationResult(val data: WechatData, val addedPlaces: List<String> = emptyList())

    fun applyReplyLocationsTracked(
        data: WechatData,
        chatId: String,
        lines: List<WechatReplyParser.ParsedLine>,
    ): ReplyLocationResult {
        val map = data.map ?: return ReplyLocationResult(data)
        val chat = data.chat(chatId) ?: return ReplyLocationResult(data)
        val contactId = chat.contactId
        // 群聊 [定位]（2026-12-28）：contactId 为空，按行 sender（显示名）归属到群成员落档。
        if (contactId.isEmpty()) {
            return applyGroupReplyLocations(data, chat, lines)
        }
        // 窗口对端：正式联系人，或临时会话的附近陌生人（2026-12-25 起也落 [定位] 行）。
        val contact = data.contact(contactId)
        val isNearby = contact == null && data.nearbyPeople.any { it.id == contactId }
        if (contact == null && !isNearby) return ReplyLocationResult(data)
        // 有附近档案的人（转正 / 世界书关联）：写档案（2026-12-28 唯一权威），不再写联系人
        // place 字段（读侧已忽略，避免再出现第三份值）。无档案联系人维持旧链。
        val linked = contact?.let { WechatGreetingOps.linkedNearbyPerson(data, it) }
        val targetPersonId = linked?.id ?: if (isNearby) contactId else null
        var places = map.places
        val byName = HashMap<String, WxPlace>()
        for (place in places) byName.putIfAbsent(place.name.trim(), place)
        val addedNames = LinkedHashSet<String>()
        var placeName: String? = null
        for (line in lines) {
            if (line.type != WX_MSG_LOCATION) continue
            val name = line.targetName.trim()
            if (name.isEmpty()) continue
            val existing = byName[name]
            val place = existing ?: run {
                // 微信 [定位] 自动追加的生地名：只有名字，待规划（V2 §4.2）。
                val added = WxPlace(name = name, type = "other", source = "ai", planned = false)
                byName[name] = added
                places = places + added
                addedNames += added.name
                added
            }
            placeName = place.name
        }
        if (placeName == null && places == map.places) return ReplyLocationResult(data)
        val landed = placeName
        return data.copy(
            map = map.copy(places = places),
            contacts = if (targetPersonId == null && landed != null) {
                data.contacts.map {
                    if (it.id == contactId) {
                        it.copy(
                            placeName = landed,
                            placeRegion = "",
                            placeSource = SOURCE_WECHAT,
                            placeSetAtMillis = data.nowMillis,
                        )
                    } else it
                }
            } else {
                data.contacts
            },
            nearbyPeople = if (targetPersonId != null && landed != null) {
                data.nearbyPeople.map {
                    if (it.id == targetPersonId) {
                        it.copy(placeName = landed, region = "", placeSetAtMillis = data.nowMillis)
                    } else it
                }
            } else {
                data.nearbyPeople
            },
        ).let { ReplyLocationResult(it, addedNames.toList()) }
    }

    /**
     * 群聊回复的 `[定位]` 行按发送者落档（2026-12-28，设计 §5.10）：`ParsedLine.sender` 是
     * 发送者**显示名**（[WechatReplyParser] 的口径），先按联系人 displayName / nickname 精确对，
     * 再对群成员里的附近人（name 相等且在该群 memberIds 里）；都对不上跳过——不误归给群主 /
     * 任意成员。有附近档案的人写档案（与单聊同口径），无档案联系人写联系人 place 字段；
     * 地名沿用词典精确匹配 / 增量追加。
     */
    private fun applyGroupReplyLocations(
        data: WechatData,
        chat: WxChat,
        lines: List<WechatReplyParser.ParsedLine>,
    ): ReplyLocationResult {
        val map = data.map ?: return ReplyLocationResult(data)
        var places = map.places
        val byName = HashMap<String, WxPlace>()
        for (place in places) byName.putIfAbsent(place.name.trim(), place)
        val addedNames = LinkedHashSet<String>()
        val contactUpdates = LinkedHashMap<String, ContactPlace>()
        val nearbyUpdates = LinkedHashMap<String, ContactPlace>()
        for (line in lines) {
            if (line.type != WX_MSG_LOCATION) continue
            val placeNameRaw = line.targetName.trim()
            val sender = line.sender?.trim().orEmpty()
            if (placeNameRaw.isEmpty() || sender.isEmpty()) continue
            val contact = data.contacts.firstOrNull {
                it.displayName().trim() == sender || it.nickname.trim() == sender
            }
            val nearby = if (contact == null) {
                data.nearbyPeople.firstOrNull { it.id in chat.memberIds && it.name.trim() == sender }
            } else {
                null
            }
            if (contact == null && nearby == null) continue
            val existing = byName[placeNameRaw]
            val place = existing ?: run {
                // 微信 [定位] 自动追加的生地名：只有名字，待规划（V2 §4.2）。
                val added = WxPlace(name = placeNameRaw, type = "other", source = "ai", planned = false)
                byName[placeNameRaw] = added
                places = places + added
                addedNames += added.name
                added
            }
            val contactPlace = ContactPlace(placeName = place.name, region = "")
            if (contact != null) {
                val linked = WechatGreetingOps.linkedNearbyPerson(data, contact)
                if (linked != null) nearbyUpdates[linked.id] = contactPlace
                else contactUpdates[contact.id] = contactPlace
            } else if (nearby != null) {
                nearbyUpdates[nearby.id] = contactPlace
            }
        }
        if (contactUpdates.isEmpty() && nearbyUpdates.isEmpty() && places == map.places) return ReplyLocationResult(data)
        return data.copy(
            map = map.copy(places = places),
            contacts = data.contacts.map {
                val update = contactUpdates[it.id] ?: return@map it
                if (it.placeName.orEmpty() == update.placeName.orEmpty() && it.placeRegion == update.region) {
                    it
                } else {
                    it.copy(
                        placeName = update.placeName,
                        placeRegion = update.region,
                        placeSource = SOURCE_WECHAT,
                        placeSetAtMillis = data.nowMillis,
                    )
                }
            },
            nearbyPeople = data.nearbyPeople.map { person ->
                val update = nearbyUpdates[person.id] ?: return@map person
                if (person.placeName == update.placeName.orEmpty() && person.region == update.region) {
                    person
                } else {
                    person.copy(
                        placeName = update.placeName.orEmpty(),
                        region = update.region,
                        placeSetAtMillis = data.nowMillis,
                    )
                }
            },
        ).let { ReplyLocationResult(it, addedNames.toList()) }
    }

    // ----------------------------------------------------------------------
    // M1 位置回写（2026-12-25）：微信侧位置变了 → 写进正文最近 AI 楼层的 <location> 块
    // ----------------------------------------------------------------------

    /** 一条要写回正文的整行位置文本（[contactId] = 联系人 id，空串 = 「我」）。 */
    data class FloorLocationChange(val contactId: String, val line: String)

    /**
     * 落地前 [before] 与落地后 [after] 的位置差异 → 变更集：正式联系人 + 「我」；
     * blocked 与附近的人跳过（拍板 #1）；位置与落地前相同的联系人不出。
     */
    fun floorLocationChanges(before: WechatData, after: WechatData): List<FloorLocationChange> {
        val changes = mutableListOf<FloorLocationChange>()
        val oldContacts = before.contacts.associateBy { it.id }
        for (contact in after.contacts) {
            if (contact.blocked) continue
            val old = oldContacts[contact.id]
            // 2026-12-28 动态状态单源：展示值统一走 [WechatRoutine.effectivePlace]（有档案的人
            // 读档案位置），档案因心情刷新 / 剧情变化时同样产生回写条目。
            val beforePlace = old?.let { WechatRoutine.effectivePlace(before, it, before.nowMillis) }
            val afterPlace = WechatRoutine.effectivePlace(after, contact, after.nowMillis)
            if (beforePlace == afterPlace) continue
            locationLine(
                contactPromptName(contact),
                afterPlace?.first?.takeIf { it.isNotBlank() },
                afterPlace?.second.orEmpty(),
                after,
            )?.let { changes += FloorLocationChange(contact.id, it) }
        }
        val oldMap = before.map
        val newMap = after.map
        if (newMap != null &&
            (oldMap?.myPlace.orEmpty() != newMap.myPlace || oldMap?.myFogRegion.orEmpty() != newMap.myFogRegion)
        ) {
            locationLine(ME_NAME, newMap.myPlace, newMap.myFogRegion, after)
                ?.let { changes += FloorLocationChange("", it) }
        }
        return changes
    }

    /**
     * 写进楼层的整行文本「名字=地点」；远方写「名字=地点@区域」（联系人的 placeName 为空时
     * 从地图里该区域的地点取一个名字，取不到用区域名兜底）。
     */
    private fun locationLine(name: String, placeName: String?, region: String, data: WechatData): String? {
        val local = placeName.orEmpty()
        if (region.isBlank()) {
            if (local.isBlank()) return null
            return "$name=$local"
        }
        val remote = local.ifBlank {
            data.map?.places?.lastOrNull { it.region == region }?.name?.takeIf { it.isNotBlank() } ?: region
        }
        return "$name=$remote@$region"
    }

    /**
     * 把位置变更写进楼层文本的 `<location>` 块：有块 → 命中变更集的人那一行替换成新行
     * （其余行、块外正文一字不动）；没块 → 新块插在楼层最末，末尾有时间标签则插在标签之前
     * （时间标签必须保持最后一行）。[changes] 为空 → 原样返回。
     */
    fun mergeFloorLocationBlock(content: String, data: WechatData, changes: List<FloorLocationChange>): String {
        if (changes.isEmpty()) return content
        val byId = changes.associateBy { it.contactId }
        val block = locationBlocks(content).lastOrNull()
        if (block != null) {
            val bodyStart = block.open.last + 1
            val bodyEnd = block.close.first
            val body = content.substring(bodyStart, bodyEnd)
            var changed = false
            val rebuilt = body.lines().joinToString("\n") { line ->
                val replaced = replaceLocationLine(line, data, byId)
                if (replaced == null) line else {
                    changed = true
                    replaced
                }
            }
            if (!changed) return content
            return content.replaceRange(bodyStart, bodyEnd, rebuilt)
        }
        val blockText = "<location>\n" + changes.joinToString("\n") { it.line } + "\n</location>"
        val tagStart = WechatReplyParser.trailingTimeTagStart(content)
        if (tagStart != null) {
            val before = content.substring(0, tagStart).trimEnd()
            val after = content.substring(tagStart).trimStart()
            return if (before.isEmpty()) "$blockText\n\n$after" else "$before\n\n$blockText\n\n$after"
        }
        val trimmed = content.trimEnd()
        return if (trimmed.isEmpty()) blockText else "$trimmed\n\n$blockText"
    }

    /**
     * 块内一行 → 替换后的行；命中变更集里的人则用新行替换（一行多人时只换命中的段，
     * 其余段原样保留）；没人命中 / 解析不了返回 null（原行保留）。
     */
    private fun replaceLocationLine(
        line: String,
        data: WechatData,
        byId: Map<String, FloorLocationChange>,
    ): String? {
        val segments = line.split(*SEGMENT_BREAKS)
        val hasEq = segments.any { seg -> seg.any { it == '=' || it == '＝' } }
        if (!hasEq) return null
        val out = mutableListOf<String>()
        var matched = false
        for (segment in segments) {
            val change = parseSetting(segment, data)?.let { setting ->
                when (val who = setting.who) {
                    is StoryWho.Me -> byId[""]
                    is StoryWho.Contact -> byId[who.contact.id]
                    is StoryWho.Nearby -> null
                }
            }
            if (change != null) {
                matched = true
                out += change.line
            } else {
                out += segment
            }
        }
        if (!matched) return null
        val indent = line.takeWhile { it.isWhitespace() }
        return indent + out.joinToString("，").trimStart()
    }

    // ----------------------------------------------------------------------
    // `<location>` 行的解析
    // ----------------------------------------------------------------------

    /** 一条 `角色=地点[@区域]` 声明（校验通过后才有）。 */
    private data class StorySetting(val who: StoryWho, val place: String, val region: String)

    /** 声明的对象：联系人（已按昵称 / 备注 / 显示名精确匹配上）、附近陌生人（临时会话的对端）或「我」。 */
    private sealed class StoryWho {
        data class Contact(val contact: WxContact) : StoryWho()
        data class Nearby(val personId: String) : StoryWho()
        object Me : StoryWho()
    }

    /** 一条声明落到联系人身上要写的字段（远方只挂区域，[placeName] 置空）。 */
    private data class ContactPlace(val placeName: String?, val region: String)

    /** 块内一行的分段切符：模型有时把一行多人写成 `江棠=A，林婉=B`（M5 2026-12-25 加固）。 */
    private val SEGMENT_BREAKS = charArrayOf('；', ';', '，', ',', '、')

    /**
     * 块内一行 → 零到多条声明：按 [SEGMENT_BREAKS] 切段，只保留含 `=`/`＝` 的段逐段解析；
     * 整行没有任何段含 `=` 时按现状整行解析（兼容）。代价：地点名自带逗号 / 顿号时被截成
     * 前半（「巴黎，法国」→「巴黎」）。
     */
    private fun parseSettings(line: String, data: WechatData, tracker: LocationTracker? = null): List<StorySetting> {
        val segments = line.split(*SEGMENT_BREAKS)
        val withEq = segments.filter { seg -> seg.any { it == '=' || it == '＝' } }
        if (withEq.isEmpty()) return listOfNotNull(parseSetting(line, data, tracker))
        return withEq.mapNotNull { parseSetting(it, data, tracker) }
    }

    /**
     * 一行声明文本 → [StorySetting]；格式错、角色名 / 地点名为空、角色匹配不上任何人时
     * 返回 null（丢弃该行，不报错、不污染词典）。
     */
    private fun parseSetting(line0: String, data: WechatData, tracker: LocationTracker? = null): StorySetting? {
        // 行首的列表记号（- / * / •）是模型的排版习惯，不是内容。
        val line = line0.trim().trimStart('-', '*', '•', '·').trim()
        if (line.isEmpty()) return null
        val eq = line.indexOfFirst { it == '=' || it == '＝' }
        if (eq <= 0) return null
        val whoName = line.substring(0, eq).trim()
        val placeRaw = line.substring(eq + 1).trim()
        if (whoName.isEmpty() || placeRaw.isEmpty()) return null
        // `地点@区域`：@ 后是远方区域名；@ 落在开头或结尾（一侧为空）不算远方标注。
        var at = -1
        for (mark in REGION_MARKS) {
            val idx = placeRaw.indexOf(mark)
            if (idx >= 0) {
                at = idx
                break
            }
        }
        val (place, region) = if (at > 0 && at < placeRaw.length - 1) {
            placeRaw.substring(0, at).trim() to placeRaw.substring(at + 1).trim()
        } else {
            placeRaw to ""
        }
        if (place.isEmpty()) return null
        val who = resolveWho(whoName, data) ?: run {
            // 格式完整却没对上人：记下名字，同步完给用户一条提示（以前是静默丢弃）。
            tracker?.unresolved?.add(whoName)
            return null
        }
        return StorySetting(who, place, region)
    }

    /**
     * 角色名 → 联系人（昵称 / 备注 / 显示名三者精确匹配，忽略首尾空格）、附近陌生人（昵称精确匹配，
     * 2026-12-25：临时会话的 `<location>` 也能落档）或「我」；匹配不上返回 null。联系人优先：
     * 已转正的人两边都有记录，正文声明走联系人。
     * 2026-12-28 加固：先按原样匹配，失败再用 [normalizedWhoName]（去引号 / 书名号 / 括注）试一次——
     * 模型爱把名单里的名字连「」一起抄下来、或写成「江棠（江姐）」，原样匹配会让整行静默丢失。
     */
    private fun resolveWho(name: String, data: WechatData): StoryWho? {
        for (who in listOf(name.trim(), normalizedWhoName(name)).distinct().filter { it.isNotEmpty() }) {
            if (who == ME_NAME) return StoryWho.Me
            val nick = data.userInfo.nickname.trim()
            if (nick.isNotEmpty() && who == nick) return StoryWho.Me
            val contact = data.contacts.firstOrNull {
                it.nickname.trim() == who || it.remark.trim() == who || it.displayName().trim() == who
            }
            if (contact != null) return StoryWho.Contact(contact)
            val nearby = data.nearbyPeople.firstOrNull { it.name.trim() == who }
            if (nearby != null) return StoryWho.Nearby(nearby.id)
        }
        return null
    }

    /** 名字两侧的成对包裹符（引号 / 书名号 / 方括号 / 圆括号，半角全角都收）。 */
    private val WHO_WRAPS = charArrayOf(
        '「', '」', '『', '』', '“', '”', '"', '\'', '‘', '’',
        '《', '》', '〈', '〉', '【', '】', '[', ']', '(', ')', '（', '）',
    )

    /**
     * 名字容错归一：去掉首尾空白与包裹符，再砍掉尾部括注（「江棠（江姐）」→「江棠」）。
     * 归一后为空时返回空串（调用方过滤）。
     */
    private fun normalizedWhoName(name: String): String {
        var s = name.trim().trim(*WHO_WRAPS).trim()
        val cut = s.indexOfFirst { it == '（' || it == '(' }
        if (cut > 0) s = s.substring(0, cut).trim()
        return s
    }
}
