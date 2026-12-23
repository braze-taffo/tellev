package app.tellev.core.wechat

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 附近的人的 AI 提示词与回复解析（M4，纯函数，JVM 可测；设计纪要 §3 / §4 / §17.1）。
 * 模块（[WxNearbyModule] 的宿主实现）负责收集输入、调用 `runModuleGeneration` 并落盘；
 * 这里只拼提示词、解析 JSON 回复、做去重与档案合成。协议是一条纯 JSON 对象，
 * 解析宽松：缺字段落默认、坏字段丢弃，不把垃圾写进存档。
 */
internal object WechatNearbyGenerator {

    /** 首批人数上下限（§3：首批 6~8 人）。 */
    const val FIRST_BATCH_MIN = 6
    const val FIRST_BATCH_MAX = 8

    /** 换一批人数上下限（§3：换一批 4~6 人）。 */
    const val REFRESH_MIN = 4
    const val REFRESH_MAX = 6

    /** 用户一次最多创建几个（附近页表单限 1~5）。 */
    const val USER_CREATE_MAX = 5

    /** 世界书背景条目正文的截断长度。 */
    const val WORLD_ENTRY_CHARS = 200

    /** 最近剧情摘要的截断长度。 */
    const val STORY_CHARS = 3000

    /** 心情五档的合法取值（与 §15.1 的心情小色点一致；模型给了别的档次按「平静」落）。 */
    val MOODS = listOf("愉悦", "平静", "低落", "烦躁", "戒备")

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** 请求里的用户回合（systemPrompt 带全部材料）。 */
    const val USER_TURN = "请按上面的要求生成，只输出一个 JSON 对象，不要额外说明。"

    // ----------------------------------------------------------------------
    // 输入材料
    // ----------------------------------------------------------------------

    /** 一次生成 / 刷新请求共用的背景材料（模块侧收集，见 [WxNearbyModule]）。 */
    data class Inputs(
        /** 角色卡背景（共享上下文的【剧情背景】，宏已展开）。 */
        val worldBackground: String = "",
        /** 世界书设定全文（共享上下文的【世界设定】：会话设置、关键词模式、预算与宏展开与聊天同源）。 */
        val worldBookText: String = "",
        /** 最近剧情摘要（正文楼层，`名字: 内容` 逐行）。 */
        val storySummary: String = "",
        /** 地点词典摘要（本地地点，`id：名字（类型） 描述`）。 */
        val placeDigest: String = "",
        /** 我是谁（微信身份昵称 + 描述）。 */
        val myIdentity: String = "",
        /** 我此刻的地点名。 */
        val myPlaceName: String = "",
        /** 当前微信时间的刷新段 key（取时段中文用）。 */
        val segmentKey: String = "",
    )

    /** [Inputs.segmentKey] 的段部分 → 中文时段名（凌晨 / 上午 / 下午 / 晚上；空 key 落空串）。 */
    fun dayPartLabel(segmentKey: String): String = when (WechatTimeFormat.nearbySegmentPart(segmentKey)) {
        "dawn" -> "凌晨"
        "morning" -> "上午"
        "afternoon" -> "下午"
        "evening" -> "晚上"
        else -> ""
    }

    // ----------------------------------------------------------------------
    // 批量生成（第 1 类首推 / 换一批 / 第 3 类用户创建共用一套协议）
    // ----------------------------------------------------------------------

    /** 生成一个附近的人的档案草稿（解析产出，模块再转成 [WxNearbyPerson]）。 */
    data class Draft(
        val name: String = "",
        val gender: String = "",
        val placeId: String = "",
        val region: String = "",
        val profile: WxNearbyProfile = WxNearbyProfile(),
        val avatarPrompt: String = "",
        val mood: WxMoodState? = null,
        val statusText: String = "",
        val recentNotes: List<String> = emptyList(),
    )

    /** 一次批量解析的结果；[droppedNames] 是因重名被丢弃的（附近页可忽略）。 */
    data class ParsedBatch(val people: List<Draft> = emptyList(), val droppedNames: List<String> = emptyList())

    /**
     * 批量生成的提示词：第 1 类首推 / 换一批 / 第 3 类用户创建共用，
     * 差异只在 [count]、[directive]（用户创建的点题）与 [existingNames]（避重名）。
     * [placeNames] 用于把 id 与名字一起给模型（它更稳），校验仍按 id 严格做。
     */
    fun buildBatchPrompt(
        inputs: Inputs,
        count: Int,
        existingNames: Set<String>,
        placeNames: Map<String, String> = emptyMap(),
        directive: String = "",
    ): String = buildString {
        appendLine("你在为微信「附近的人」按世界观生成用户周围的人。他们是世界观内的人（贴合角色卡与世界书），")
        appendLine("不是泛泛路人；每个人都像此刻真的在这座城市里活动。")
        if (inputs.worldBackground.isNotBlank()) {
            appendLine("【世界观背景】")
            appendLine(inputs.worldBackground)
        }
        if (inputs.worldBookText.isNotBlank()) {
            appendLine("【世界书设定】")
            appendLine(inputs.worldBookText)
        }
        if (inputs.storySummary.isNotBlank()) {
            appendLine("【最近剧情】（不要让这些人参与主线剧情，他们只是身在同城的陌生人）")
            appendLine(inputs.storySummary)
        }
        if (inputs.placeDigest.isNotBlank()) {
            appendLine("【地点词典】placeId 必须从下面的 id 里选：")
            appendLine(inputs.placeDigest)
        }
        if (inputs.myIdentity.isNotBlank()) {
            appendLine("【我是谁】")
            appendLine(inputs.myIdentity)
        }
        if (inputs.myPlaceName.isNotBlank()) {
            appendLine("【我现在在哪】${inputs.myPlaceName}")
        }
        dayPartLabel(inputs.segmentKey).takeIf { it.isNotBlank() }?.let { appendLine("【现在是】$it") }
        if (directive.isNotBlank()) {
            appendLine("【用户点题】${directive}")
            appendLine("按点题要求设计这些人，其余仍须贴合世界观。")
        }
        appendLine("【要求】")
        appendLine("* 生成 $count 个人，互不相同、彼此之间可以有合理关系（relations 里写清）。")
        appendLine("* 性别比例默认女多男少：女性约占三分之二（至少一半以上），男性约占三分之一（约 1~2 人）；")
        appendLine("  除非【用户点题】明确指定了性别，否则保持女多男少，不要全男或男女各半。")
        if (placeNames.isNotEmpty()) {
            appendLine("* placeId 只能是【地点词典】里的本地地点 id（${placeNames.entries.take(12).joinToString("、") { "${it.key}=${it.value}" }} 等）。")
        }
        if (existingNames.isNotEmpty()) {
            appendLine("* 名字不能与这些重名：${existingNames.take(40).joinToString("、")}。")
        }
        appendLine("* 每人字段：name（中文名）、gender（男|女 之一）、placeId、")
        appendLine("  profile{identity 身份职业, appearance 样貌（脸型五官、发型发色、妆容、穿搭与配饰，写具体）, ")
        appendLine("  figure 身材（身高、体型、身材曲线与体态，写具体）, personality 性格, speechStyle 说话方式, ")
        appendLine("  relations 与世界/其他角色的关系, bio 背景}、")
        appendLine("  avatarPrompt（英文生图提示词，外貌特写、光线、风格）、mood（愉悦|平静|低落|烦躁|戒备 之一）、moodReason（一句原因）、")
        appendLine("  statusText（此刻在干什么，一句话）、recentNotes（最近 1~2 条小动态）。")
        appendLine("  样貌与身材必须具体完整（陌生人第一眼能看到/感受到的特征），不要只写「漂亮」「普通」这类空词。")
        appendLine("只输出 JSON：{\"people\":[{...}]}")
    }

    /**
     * 解析批量生成的回复。去重规则：名字（trim 后）与 [existingNames] 或本批已收的重名 → 丢弃；
     * placeId 不在 [validPlaceIds] 里 → 置空（人保留，页面显示「未知地点」）；
     * [allowRegion] 时才收远方区域名（仅第 3 类用户创建；且须在 [validRegions] 里，否则置空）。
     */
    fun parsePeople(
        reply: String,
        existingNames: Set<String> = emptySet(),
        validPlaceIds: Set<String> = emptySet(),
        validRegions: Set<String> = emptySet(),
        allowRegion: Boolean = false,
    ): ParsedBatch {
        val obj = replyJsonObject(reply) ?: return ParsedBatch()
        val array = runCatching { obj["people"]?.jsonArray }.getOrNull() ?: return ParsedBatch()
        val taken = mutableSetOf<String>()
        val dropped = mutableListOf<String>()
        val people = mutableListOf<Draft>()
        for (element in array) {
            val dto = runCatching { json.decodeFromJsonElement(DraftDto.serializer(), element.jsonObject) }.getOrNull() ?: continue
            val name = WechatNearbyScan.cleanCharacterName(dto.name)
            // 宏占位名（{{user}} 等）不是人，丢弃（与世界书扫描同一守卫）。
            if (!WechatNearbyScan.isPersonName(name)) continue
            if (normalizeName(name) in existingNames.map(::normalizeName) || normalizeName(name) in taken) {
                dropped += name
                continue
            }
            taken += normalizeName(name)
            val profile = WxNearbyProfile(
                identity = dto.profile.identity.ifBlank { dto.identity.trim() },
                appearance = dto.profile.appearance.ifBlank { dto.appearance.trim() },
                figure = dto.profile.figure.ifBlank { dto.figure.trim() },
                personality = dto.profile.personality.ifBlank { dto.personality.trim() },
                speechStyle = dto.profile.speechStyle.ifBlank { dto.speechStyle.trim() },
                relations = dto.profile.relations.ifBlank { dto.relations.trim() },
                bio = dto.profile.bio.ifBlank { dto.bio.trim() },
            )
            people += Draft(
                name = name,
                gender = normalizeGender(dto.gender),
                placeId = dto.placeId.trim().takeIf { it in validPlaceIds } ?: "",
                region = (if (allowRegion) dto.region.trim() else "").takeIf { it in validRegions } ?: "",
                profile = profile,
                avatarPrompt = dto.avatarPrompt.trim(),
                mood = normalizeMood(dto.mood)?.let { WxMoodState(it, dto.moodReason.trim()) },
                statusText = dto.statusText.trim(),
                recentNotes = dto.recentNotes.map { it.trim() }.filter { it.isNotBlank() }.take(3),
            )
        }
        return ParsedBatch(people, dropped)
    }

    /** 心情档次归一：不在五档里的取值按非法丢弃（不武断改成「平静」）。 */
    private fun normalizeMood(raw: String): String? = raw.trim().takeIf { it in MOODS }

    /** 性别归一：只收 男 / 女；其它写法（含空）一律留空，不猜。 */
    internal fun normalizeGender(raw: String): String = when (raw.trim().lowercase()) {
        "男", "male", "m", "boy", "男性", "男生" -> "男"
        "女", "female", "f", "girl", "女性", "女生" -> "女"
        else -> ""
    }

    private fun normalizeName(name: String): String = name.trim().replace(Regex("\\s+"), "")

    // ----------------------------------------------------------------------
    // 懒刷新（心情 / 近况 / 同城氛围事件；主动敲门一节由 WechatNearbyKnock 出）
    // ----------------------------------------------------------------------

    /** 送进刷新请求的一个过期者（只给心情层需要的材料，不给互动史）。 */
    data class StalePerson(
        val id: String,
        val name: String,
        /** 人设文本：第 1/3 类是结构化档案拼接，第 2 类是世界书条目内容。 */
        val persona: String = "",
        /** 此刻所在地点名。 */
        val placeName: String = "",
        /** 是否已互动（提示里不写互动史，但让模型知道这人是熟面孔）。 */
        val interacted: Boolean = false,
    )

    /** 一个人刷新后的心情层（profile / 互动史不在这里，永远不重写）。 */
    data class MoodUpdate(
        val mood: String = "",
        val reason: String = "",
        val statusText: String = "",
        val recentNotes: List<String> = emptyList(),
    ) {
        val hasMood: Boolean get() = mood.isNotBlank()
    }

    /** 一次懒刷新的解析结果（人员心情层 + 同城氛围事件）。 */
    data class MoodRefresh(
        val updates: Map<String, MoodUpdate> = emptyMap(),
        val events: List<WxLocalEvent> = emptyList(),
    )

    /** 哪些人过期了（本地主城的人；moodSegment != segment 或还没刷过心情）。雾团里的人不在附近列表。 */
    fun stalePeople(people: List<WxNearbyPerson>, segment: String): List<WxNearbyPerson> =
        people.filter { it.region.isBlank() && (it.moodSegment != segment || it.mood == null) }

    /**
     * 懒刷新的提示词：一次调用做三件事（§4 / §16）——过期者的心情近况、当天同城氛围事件、
     * 主动敲门（[extraSections] 是 `WechatNearbyKnock.promptSection` 出的一节，桩为空串照常拼接）。
     */
    fun buildMoodRefreshPrompt(
        inputs: Inputs,
        stale: List<StalePerson>,
        extraSections: String = "",
    ): String = buildString {
        appendLine("你在维护微信「附近的人」的状态。请按世界观与当前微信时间，刷新他们的心情与近况，")
        appendLine("并顺带给出本时段的同城氛围事件。")
        if (inputs.worldBackground.isNotBlank()) {
            appendLine("【世界观背景】")
            appendLine(inputs.worldBackground)
        }
        if (inputs.worldBookText.isNotBlank()) {
            appendLine("【世界书设定】")
            appendLine(inputs.worldBookText)
        }
        if (inputs.storySummary.isNotBlank()) {
            appendLine("【最近剧情】")
            appendLine(inputs.storySummary)
        }
        if (inputs.placeDigest.isNotBlank()) {
            appendLine("【地点词典】")
            appendLine(inputs.placeDigest)
        }
        if (inputs.myPlaceName.isNotBlank()) {
            appendLine("【用户现在在哪】${inputs.myPlaceName}")
        }
        dayPartLabel(inputs.segmentKey).takeIf { it.isNotBlank() }?.let { appendLine("【现在是】$it") }
        if (stale.isNotEmpty()) {
            appendLine("【要刷新的人】（persona 是他们的人设或世界书条目；place 是此刻地点）")
            for (person in stale) {
                val place = person.placeName.takeIf { it.isNotBlank() }?.let { "，此刻在 $it" } ?: ""
                val known = if (person.interacted) "（用户已认识）" else ""
                appendLine("* id=${person.id}｜${person.name}$known$place｜人设：${person.persona.take(1200).ifBlank { "（无档案，按世界观编）" }}")
            }
        }
        appendLine("【输出要求】")
        appendLine("* 对每个人给 mood（愉悦|平静|低落|烦躁|戒备 之一）、moodReason（一句原因，贴人设/地点/时段）、")
        appendLine("  statusText（此刻在干什么一句话）、recentNotes（最近 1~2 条小动态）。")
        appendLine("* localEvents 给 2~3 条本时段的同城事件（「今晚广场有夜市」「地铁停运检修」），")
        appendLine("  placeId 从【地点词典】选；没有合适的可给空数组。")
        if (extraSections.isNotBlank()) {
            appendLine(extraSections)
        }
        appendLine("只输出 JSON：{\"people\":[{\"id\",\"mood\",\"moodReason\",\"statusText\",\"recentNotes\"}],\"localEvents\":[{\"text\",\"placeId\"}]}")
    }

    /**
     * 解析懒刷新回复：人员按 id 收（不在 [personIds] 里的丢弃）、心情归一到五档；
     * 氛围事件整体替换旧的事件（segment 标注），placeId 不在 [validPlaceIds] 里则置空。
     * 敲门事件不走这里（`WechatNearbyKnock.parseEvents`）。
     */
    fun parseMoodRefresh(
        reply: String,
        personIds: Set<String>,
        validPlaceIds: Set<String> = emptySet(),
        segment: String = "",
    ): MoodRefresh {
        val obj = replyJsonObject(reply) ?: return MoodRefresh()
        val updates = mutableMapOf<String, MoodUpdate>()
        runCatching { obj["people"]?.jsonArray }.getOrNull()?.forEach { element ->
            val dto = runCatching { json.decodeFromJsonElement(MoodDto.serializer(), element.jsonObject) }.getOrNull() ?: return@forEach
            val id = dto.id.trim()
            if (id !in personIds) return@forEach
            updates[id] = MoodUpdate(
                mood = normalizeMood(dto.mood).orEmpty(),
                reason = dto.moodReason.trim(),
                statusText = dto.statusText.trim(),
                recentNotes = dto.recentNotes.map { it.trim() }.filter { it.isNotBlank() }.take(3),
            )
        }
        val events = mutableListOf<WxLocalEvent>()
        runCatching { obj["localEvents"]?.jsonArray }.getOrNull()?.forEach { element ->
            val dto = runCatching { json.decodeFromJsonElement(EventDto.serializer(), element.jsonObject) }.getOrNull() ?: return@forEach
            val text = dto.text.trim()
            if (text.isEmpty()) return@forEach
            events += WxLocalEvent(
                text = text,
                placeId = dto.placeId.trim().takeIf { it in validPlaceIds } ?: "",
                segment = segment,
            )
        }
        return MoodRefresh(updates, events)
    }

    /**
     * 把一次懒刷新的结果落进存档（纯函数）：人员只更新心情层（mood / moodSegment /
     * statusText / recentNotes）——**已互动者的档案与互动史不重写**，这里根本碰不到那些字段；
     * 同城氛围事件整体替换；最后写 [segment]（下次进页就不重复刷）。
     */
    fun applyMoodRefresh(
        data: WechatData,
        updates: Map<String, MoodUpdate>,
        events: List<WxLocalEvent>,
        segment: String,
    ): WechatData {
        val people = if (updates.isEmpty()) {
            data.nearbyPeople
        } else {
            data.nearbyPeople.map { person ->
                val update = updates[person.id] ?: return@map person
                person.copy(
                    mood = if (update.hasMood) WxMoodState(update.mood, update.reason) else person.mood,
                    moodSegment = segment,
                    statusText = update.statusText.ifBlank { person.statusText },
                    recentNotes = if (update.recentNotes.isEmpty()) person.recentNotes else update.recentNotes,
                )
            }
        }
        return data.copy(
            nearbyPeople = people,
            localEvents = events,
            nearbyRefreshedSegment = segment,
        )
    }

    // ----------------------------------------------------------------------
    // 档案合成（第 1/3 类转正后的正文注入条目；钩子 WechatModuleHooks.storyArchiveEntries 用）
    // ----------------------------------------------------------------------

    /**
     * 第 1 / 3 类的档案合成条目正文：profile 五字段 + 心情层拼成一段可读文本；
     * 全空返回空串（调用方跳过该条）。
     */
    fun archiveEntryContent(person: WxNearbyPerson): String {
        val profile = person.profile
        val lines = buildList {
            if (person.gender.isNotBlank()) add("性别：${person.gender}")
            if (profile.identity.isNotBlank()) add("身份：${profile.identity}")
            if (profile.appearance.isNotBlank()) add("外貌：${profile.appearance}")
            if (profile.figure.isNotBlank()) add("身材：${profile.figure}")
            if (profile.personality.isNotBlank()) add("性格：${profile.personality}")
            if (profile.speechStyle.isNotBlank()) add("说话方式：${profile.speechStyle}")
            if (profile.relations.isNotBlank()) add("关系：${profile.relations}")
            if (profile.bio.isNotBlank()) add("背景：${profile.bio}")
            person.mood?.let { if (it.mood.isNotBlank()) add("心情：${it.mood}${it.reason.takeIf { r -> r.isNotBlank() }?.let { r -> "（$r）" }.orEmpty()}") }
            if (person.statusText.isNotBlank()) add("最近：${person.statusText}")
            person.recentNotes.take(2).forEach { add("近况：$it") }
        }
        return lines.joinToString("\n")
    }

    /** 送进请求的人设文本：第 2 类用世界书条目内容（调用方读），其余用结构化档案拼接。 */
    fun personaText(person: WxNearbyPerson, worldEntryContent: String?): String =
        worldEntryContent?.takeIf { it.isNotBlank() } ?: archiveEntryContent(person)

    // ----------------------------------------------------------------------
    // JSON 协议（内部 DTO，不入存档）
    // ----------------------------------------------------------------------

    @Serializable
    private data class ProfileDto(
        val identity: String = "",
        val appearance: String = "",
        val figure: String = "",
        val personality: String = "",
        val speechStyle: String = "",
        val relations: String = "",
        val bio: String = "",
    )

    @Serializable
    private data class DraftDto(
        val name: String = "",
        val gender: String = "",
        val placeId: String = "",
        val region: String = "",
        val profile: ProfileDto = ProfileDto(),
        // 也接受扁平字段（模型偶尔不套 profile）。
        val identity: String = "",
        val appearance: String = "",
        val figure: String = "",
        val personality: String = "",
        val speechStyle: String = "",
        val relations: String = "",
        val bio: String = "",
        val avatarPrompt: String = "",
        val mood: String = "",
        val moodReason: String = "",
        val statusText: String = "",
        val recentNotes: List<String> = emptyList(),
    )

    @Serializable
    private data class MoodDto(
        val id: String = "",
        val mood: String = "",
        val moodReason: String = "",
        val statusText: String = "",
        val recentNotes: List<String> = emptyList(),
    )

    @Serializable
    private data class EventDto(val text: String = "", val placeId: String = "")

    /** 从回复里抠出 JSON 对象：剥代码栅栏，取首个 `{` 到最后一个 `}`。坏 JSON 返回 null。 */
    internal fun replyJsonObject(reply: String): JsonObject? {
        val stripped = reply.replace(Regex("```(?:json)?", RegexOption.IGNORE_CASE), "").trim()
        val start = stripped.indexOf('{')
        val end = stripped.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching {
            json.parseToJsonElement(stripped.substring(start, end + 1)).jsonObject
        }.getOrNull()
    }
}
