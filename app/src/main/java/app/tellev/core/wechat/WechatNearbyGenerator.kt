package app.tellev.core.wechat

import kotlin.math.ceil
import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.wechat.map.WxMapPlaceTypes
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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

    /** 世界书背景条目正文的截断长度。 */
    const val WORLD_ENTRY_CHARS = 200

    /** 最近剧情摘要的截断长度。 */
    const val STORY_CHARS = 3000

    /**
     * 每处独栋的住户上限（V6 docs/WECHAT_NEARBY_V6_DESIGN.md §1.5，程序侧封顶）：
     * 住户数 ≥ 4 的独栋，新人的家 / 补齐的作息落进去就整档置空。
     */
    const val HOUSE_HOLDS_CAP = 4

    /**
     * 已住满的独栋（V6 §1.5，纯函数）：类型 ∈ [app.tellev.core.wechat.map.WxMapPlaceTypes.DETACHED]
     * 且住户数 ≥ [HOUSE_HOLDS_CAP] 的地点名。住户数 = 附近的人 `routine.home` + 联系人
     * `contactDefaults.home` 各算一户、[WxMapData.myHomes] 命中再算 1（「我」）。
     * [placeTypes] 是 地点名 → 建筑类型。
     */
    fun fullDetachedHouses(data: WechatData, placeTypes: Map<String, String>): Set<String> {
        if (data.map == null) return emptySet()
        val counts = HashMap<String, Int>()
        for (person in data.nearbyPeople) {
            person.routine?.home?.takeIf { it.isNotBlank() }?.let { home ->
                counts[home] = (counts[home] ?: 0) + 1
            }
        }
        for (contact in data.contacts) {
            data.map.contactDefaults[contact.id]?.home?.takeIf { !it.isNullOrBlank() }?.let { home ->
                counts[home] = (counts[home] ?: 0) + 1
            }
        }
        data.map.myHomes.forEach { home -> counts[home] = (counts[home] ?: 0) + 1 }
        return counts.filterKeys { name ->
            WxMapPlaceTypes.normalize(placeTypes[name].orEmpty()) in WxMapPlaceTypes.DETACHED
        }.filterValues { it >= HOUSE_HOLDS_CAP }.keys
    }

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
        /** 我的昵称（敲门协议里「主动向用户（{{user}}）打招呼」的实际名字）。 */
        val userName: String = "",
        /** 我此刻的地点名。 */
        val myPlaceName: String = "",
        /** 当前微信时间的刷新段 key（取时段中文用）。 */
        val segmentKey: String = "",
        /**
         * 本轮请求的「现在」——手动刷新时是 targetTime（弹窗确认的快进终点），不是当前钟点
         * （V4 §1.4 双锚点）。<=0 退化成旧的单行时段词。
         */
        val nowMillis: Long = WX_TIME_UNSYNCED,
        /** 上次刷新完成时刻（[WechatData.nearbyRefreshedAtMillis]）；0 = 从没刷过，省去【时间推进】段。 */
        val refreshedAtMillis: Long = 0L,
    )

    /** [Inputs.segmentKey] 的段部分 → 中文时段名（凌晨 / 上午 / 下午 / 晚上；空 key 落空串）。 */
    fun dayPartLabel(segmentKey: String): String = when (WechatTimeFormat.nearbySegmentPart(segmentKey)) {
        "dawn" -> "凌晨"
        "morning" -> "上午"
        "afternoon" -> "下午"
        "evening" -> "晚上"
        else -> ""
    }

    /**
     * 提示词的【现在是】锚点（V4 §1.4）：完整日期 + 钟点 + 时段，如「12月24日 20:30（晚上）」。
     * [millis] 未同步（<=0）返回空串（调用方退化成旧行）。
     */
    fun nowAnchor(millis: Long): String {
        if (millis == 0L || !wxTimeKnown(millis)) return ""
        val zoned = java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault())
        val part = dayPartLabel(WechatTimeFormat.nearbySegmentKey(millis))
        val clock = "%02d:%02d".format(java.util.Locale.ROOT, zoned.hour, zoned.minute)
        return "${zoned.monthValue}月${zoned.dayOfMonth}日 $clock（$part）"
    }

    /**
     * 提示词的【时间推进】锚点（V4 §1.4）：「距上次刷新过去了 1 小时 20 分（上次：19:10）」。
     * [refreshedAtMillis] = 0（从没刷过）或晚于 [nowMillis] 时返回空串。
     */
    fun elapsedAnchor(nowMillis: Long, refreshedAtMillis: Long): String {
        if (refreshedAtMillis == 0L || refreshedAtMillis >= nowMillis) return ""
        val minutes = ((nowMillis - refreshedAtMillis) / 60_000L).coerceAtLeast(1L)
        val hours = minutes / 60
        val rest = minutes % 60
        val span = when {
            hours > 0 && rest > 0 -> "$hours 小时 $rest 分"
            hours > 0 -> "$hours 小时"
            else -> "$rest 分钟"
        }
        val last = "%02d:%02d".format(
            java.util.Locale.ROOT,
            java.time.Instant.ofEpochMilli(refreshedAtMillis).atZone(java.time.ZoneId.systemDefault()).hour,
            java.time.Instant.ofEpochMilli(refreshedAtMillis).atZone(java.time.ZoneId.systemDefault()).minute,
        )
        return "距上次刷新过去了 $span（上次：$last）"
    }

    // ----------------------------------------------------------------------
    // 批量生成（第 1 类首推 / 换一批 / 第 3 类用户创建共用一套协议）
    // ----------------------------------------------------------------------

    /** 生成一个附近的人的档案草稿（解析产出，模块再转成 [WxNearbyPerson]）。 */
    data class Draft(
        val name: String = "",
        val gender: String = "",
        val placeName: String = "",
        val region: String = "",
        val profile: WxNearbyProfile = WxNearbyProfile(),
        val shade: String = WX_SHADE_NONE,
        val avatarPrompt: String = "",
        val mood: WxMoodState? = null,
        val statusText: String = "",
        val recentNotes: List<String> = emptyList(),
        /** TA 的陌生人朋友圈（V2 §7：模块换算成 WxMomentPost 存 [WxNearbyPerson.moments]）。 */
        val moments: List<MomentDraft> = emptyList(),
        /** 三档作息（V4 §2.2：parsePeople 过地点白名单，非法整档置空）。 */
        val routine: WxNearbyRoutine? = null,
    )

    /** 一次批量解析的结果；[droppedNames] 是因重名被丢弃的（附近页可忽略）。 */
    data class ParsedBatch(
        val people: List<Draft> = emptyList(),
        val droppedNames: List<String> = emptyList(),
        /** 回复顶层 currentDatetime 解出的微信时间（V4 §1.3）；AI 没给或格式坏为 0。 */
        val currentDatetimeMillis: Long = WX_TIME_UNSYNCED,
    )

    /**
     * 批量生成的提示词（V2 §10.5 新稿，逐字；第 1 类首推 / 换一批共用，
     * 差异只在 [count]、[genderMode]（设置）与 [existingNames]（避重名，含黑名单）。
     * [materials] 是 runModuleTask 采到的
     * 聊天记录 / 联系人 / 同城动态材料（ctx.toText 出的整块文本）；已有附近的人不再单独
     * 注一段——「同一地点已有谁」[occupants] 已覆盖（名单 + 身份），防扎堆同时防职业撞车。
     * A（普通人）/ B（带招揽来意）人数由 [batchComposition] 按时段算好写进提示词。
     * [placeNames] 地点名 → 类型注记（V2 §3「名称即 ID」，location 非词典名解析时保留原文；
     * 注记让 AI 知道哪处能当住处——协议要求家从住宅类地点里选）。
     */
    fun buildBatchPrompt(
        inputs: Inputs,
        count: Int,
        existingNames: Set<String>,
        placeNames: Map<String, String> = emptyMap(),
        genderMode: String = WX_NEARBY_GENDER_FEMALE_ONLY,
        materials: String = "",
        /** 同一地点已有的人（地点名 → 「名字（身份）」表），让新人不要扎堆（V3 §2.2③）。 */
        occupants: Map<String, List<String>> = emptyMap(),
        /** 头像提示词的输出写法（V5 §5.1：跟随「生成结果写法」设置，不再固定英文）。 */
        avatarFormat: String = WX_AVATAR_FORMAT_TAGS,
        /**
         * 年龄区间（V6 docs/WECHAT_NEARBY_V6_DESIGN.md §3.3，岁）：0 = 不限，两端都 0 时
         * 提示词不出现年龄句。只进提示词，不做硬过滤。
         */
        ageMin: Int = 0,
        ageMax: Int = 0,
        /**
         * 内容版本（2026-12-25 拍板 #1：跟「内容版本」总开关 [WechatSettings.contentTier]）：
         * 文字版协议不出现 avatarPrompt / imagePrompt / videoPrompt；生图版两者可空；
         * 视频版 avatarPrompt 可空 + 朋友圈 videoPrompt 可空。
         */
        mediaTier: String = WX_TIER_IMAGE,
        /**
         * 各处住着谁（V6 docs/WECHAT_NEARBY_V6_DESIGN.md §1.3，按**住处** routine.home /
         * contactDefaults.home 分组、只列有住户的地点）：地点名 → 「名字（身份）」列表。
         * 「我」由调用方列为「我（用户）」。
         */
        households: Map<String, List<String>> = emptyMap(),
        /** 地点名 → 建筑类型（[WxMapPlaceTypes] 的 type 值）：判断哪处是独栋、哪处已住满。 */
        placeTypes: Map<String, String> = emptyMap(),
    ): WxModulePrompt {
        val composition = batchComposition(count, genderMode, inputs.segmentKey)
        val tier = normalizeTier(mediaTier)
        // head：三段式定稿模板（§6.5）+ 原开头两行（文本不改，只挪位置）。
        val head = wxModulePromptHead(WxModuleTaskKinds.NEARBY_BATCH) + "\n\n" +
            "你在为微信「附近的人」生成用户周围的一批陌生人。他们是世界观内的人，贴合角色卡与世界书，" +
            "不是泛泛路人；每个人都像此刻真的在这座城市里生活、谋生。他们彼此要形形色色。"
        val materialText = buildString {
            if (inputs.worldBackground.isNotBlank()) {
                appendLine("【世界观背景】")
                appendLine(inputs.worldBackground)
            }
            if (inputs.worldBookText.isNotBlank()) {
                appendLine("【世界书设定】")
                appendLine(inputs.worldBookText)
            }
            if (inputs.storySummary.isNotBlank()) {
                appendLine("【最近剧情】（不要让他们参与主线剧情，他们只是身在同城的陌生人）")
                appendLine(inputs.storySummary)
            }
            if (materials.isNotBlank()) {
                appendLine(materials.trim())
            }
            if (placeNames.isNotEmpty()) {
                appendLine("【地点词典】location 只能从下面的地名里选，没有合适的留空（括号内是场所类型，住宅类才能当 home）：")
                appendLine(placeNames.entries.joinToString("、") { (name, note) -> if (note.isBlank()) name else "$name（$note）" })
            }
            if (inputs.myIdentity.isNotBlank()) {
                appendLine("【我是谁】")
                appendLine(inputs.myIdentity)
            }
            if (inputs.myPlaceName.isNotBlank()) {
                appendLine("【我现在在哪】${inputs.myPlaceName}")
            }
            // V3 §2.2③：同一地点已有谁（无人地点不列）。
            if (occupants.isNotEmpty()) {
                appendLine("【同一地点已有谁】（新人不要扎堆：每个地点已有的人如下）")
                occupants.forEach { (place, names) ->
                    appendLine("- $place：${names.joinToString("、")}")
                }
                appendLine("- （无人的地点不列）")
            }
            // V6 §1.3：按**住处**分组的住户名单（那节管「此刻在哪」，这节管「谁住这」）。
            if (households.isNotEmpty()) {
                appendLine("【各处住着谁】（按住处。独栋 = 别墅 / 府邸 / 宅院 / 洞府，只住一户人家）")
                households.forEach { (place, residents) ->
                    val type = WxMapPlaceTypes.normalize(placeTypes[place].orEmpty())
                    val detached = type in WxMapPlaceTypes.DETACHED
                    val tag = if (detached) "独栋" else WxMapPlaceTypes.labelOf(type)
                    // 独栋已住满（[HOUSE_HOLDS_CAP] 封顶）：行尾标注，不要再安排人住进来。
                    val full = detached && residents.size >= HOUSE_HOLDS_CAP
                    val head = if (tag.isBlank()) place else "$place（$tag）"
                    appendLine(
                        "- $head：${residents.joinToString("、")}" +
                            if (full) "（已住满，不要再安排人住进来）" else "",
                    )
                }
                appendLine("- 独栋的新住户必须是现住户的家人 / 亲属 / 同住伴侣 / 雇主与住家佣人，并在自己的 relations 里")
                appendLine("  写明与同住者的关系；公寓 / 小区 / 客栈 / 宗门是多家混住，住户之间可以互不相识，不必硬拉关系。")
            }
            // V4 §1.4：完整时刻锚点（新人初见即知道现在是几点）；没带时间退化成旧行时段词。
            nowAnchor(inputs.nowMillis).takeIf { it.isNotBlank() }?.let { appendLine("【现在是】$it") }
                ?: dayPartLabel(inputs.segmentKey).takeIf { it.isNotBlank() }?.let { appendLine("【现在是】$it") }
        }
        val task = buildString {
            appendLine("【构成要求】")
            appendLine("* 共 $count 人。性别：${composition.genderLine}。")
            // V6 §3.3：年龄区间（设置页配，0 = 不限；只进提示词，解析不做硬过滤）。
            ageLine(ageMin, ageMax)?.let {
                appendLine("* $it")
            }
            val nameList = existingNames.toList()
            if (nameList.isNotEmpty()) {
                appendLine("* 名字不能与这些人重名：${nameList.take(40).joinToString("、")}。")
            }
            appendLine("* 阶层要拉开：至少覆盖 3 个阶层（底层 / 中产 / 富裕或公众人物），不能个个都是普通白领或学生。")
            appendLine("  公众人物（明星、模特、网红、世家子弟，或世界观里的对应身份）最多 1 人。")
            // V4 §2.2：三档作息的分配规则（按地图 era 措辞交给 AI）。
            appendLine("* 住处（home）从地点词典的住宅类地点里选：按阶层分配——超高收入（公众人物）")
            appendLine("  → 高档住宅（大平层/江景公寓/府邸/洞府，全城就一处，最多一两户）；")
            appendLine("  中产 → 小区/普通宅院/宗门弟子居所；普通与低收入 → 公寓/老小区/城中村/长住酒店/旅馆/客栈/坊市陋巷。")
            appendLine("  词典里没有更高档的就选最接近的。")
            // V6 §1.3：独栋只住一户人家，同住者必须彼此有关系。
            appendLine("* 同一处住多人是常态（大平层、小区、宗门都是），别一户一人，也别全城挤一处；")
            appendLine("  独栋（别墅 / 府邸 / 宅院 / 洞府）只住一户人家：要么一个人独居，要么是一家人 / 伴侣 / 主仆同住，")
            appendLine("  同住的彼此必须有关系（写进各自的 relations），不能是几个互不相识的陌生人各占一间。")
            appendLine("* 有固定住处的人，relationToMe 里不要写「路过 / 偶尔经过 / 来这边办事」这种把 TA 说成外人的话。")
            appendLine("* work / hangouts 同样只能用地点词典的地名；文案（三句状态）贴人设与时代口吻。")
            appendLine("* 每人都有一个来意 intent：")
            appendLine("  chat 无聊想找人聊｜dating 想认识人、找对象｜sales 推销、揽客｜recruit 招人、拉会员｜")
            appendLine("  seekHelp 求助｜network 拓展人脉｜curiosity 随便看看。")
            appendLine("* 【人群构成】")
            appendLine("  这批是世界观内真实生活、谋生的普通人：营生合法、明面能说；街头巷尾的日常职业都可以写。")
            appendLine("  合法不等于无趣：把职业与生活质感写具体——中介的销售话术、微商的刷屏、势利的富家子、")
            appendLine("  职场里的勾心斗角、欠债与攀比、感情里的算计和试探。烦人、世故、有秘密都可以。")
            appendLine("  来意分布：普通人（chat / dating / curiosity）约 ${composition.normal} 人；带招揽性质的（sales / recruit）约 ${composition.soliciting} 人；")
            appendLine("  seekHelp / network 合计 0~1 人。")
            appendLine("  阶层要拉开：至少覆盖 3 个阶层（底层 / 中产 / 富裕或公众人物）；公众人物最多 1 人。")
            appendLine("  每人照常写 jobReal / secret / weakness / 明面与隐藏之间的缝隙。")
            appendLine("【每人字段】")
            appendLine("name 中文名、gender、age 具体年龄（阿拉伯数字，写准确岁数，不要写年龄段）、signature 个性签名（像真人会写的一句）、")
            appendLine("identity 对外表白的身份职业、jobReal 真实职业（与 identity 不同才写）、")
            appendLine("economy 经济状况（收入、消费、住处档次）、appearance 外貌、figure 身材（都写具体）、")
            appendLine("personality 性格、hobbies 爱好（一行文字，用顿号分隔，不要写成数组）、loveStatus 感情状态、schedule 作息（早起型 / 夜猫子，几点在忙）、")
            appendLine("socialClass 底层|中产|富裕|公众人物、intent、intentDetail 来意的具体说明（想拉客去哪家店、在推销什么）、")
            appendLine("secret 秘密（不愿让陌生人知道的事）、weakness 弱点（能被拿捏的心理 / 情感软肋，一句）、relations 与世界 / 其他角色的关系、relationToMe 与用户的关系、bio 背景、location、")
            appendLine("* weakness 和 secret 不是一回事：secret 是「藏着不说的某件事」，weakness 是「可被攻略的心理软肋」")
            appendLine("  （吃软不吃硬、缺爱、怕被抛弃、荣誉心重、耳根子软、护短、对某个身份 / 某类人没有抵抗力……）。")
            appendLine("  weakness 要和性格 / 背景 / 来意自洽，不要写成又一条秘密，也不要和 secret 重复。")
            appendLine("speechStyle 说话方式总述、catchphrase 口头禅或惯用语、addressing 对陌生人的称呼习惯、")
            appendLine("replyRhythm 回复节奏（秒回 / 隔几分钟 / 常已读不回 / 一次连发几条短句）、")
            appendLine("textHabit 标点、表情、语音习惯（爱用省略号、句尾带「哈哈」、爱发语音条）、")
            if (tier == WX_TIER_TEXT) {
                appendLine("mood 愉悦|平静|低落|烦躁|戒备、moodReason 一句原因、")
            } else {
                appendLine("avatarPrompt 人物头像的生图提示词（可空）、mood 愉悦|平静|低落|烦躁|戒备、moodReason 一句原因、")
            }
            appendLine("statusText 此刻在干什么、recentNotes 最近 1~2 条小动态、")
            appendLine("home 家（必填，地点词典里的住宅类地点）、work 工作地（可空）、hangouts 常去地点（可多个）、")
            appendLine("homeStatus 深夜在家时的状态短句、workStatus 工作时的状态短句、hangoutStatus 出来玩时的状态短句、")
            appendLine("moments 这个人的朋友圈 4~6 条，按时间倒序：")
            when (tier) {
                WX_TIER_TEXT -> appendLine("  {\"text\",\"hoursAgo\"（几小时前发的：纯数字，单位小时，如 2、28；不要写「2小时前」这种文字），\"location\"（优先取地点词典的地名，否则自由文本，可空）}。")
                WX_TIER_IMAGE -> appendLine("  {\"text\",\"hoursAgo\"（几小时前发的：纯数字，单位小时，如 2、28；不要写「2小时前」这种文字），\"imagePrompt\"（可空），\"declare\"（这张配图的中文一句话图注，像发帖人写的；可空），\"location\"（优先取地点词典的地名，否则自由文本，可空）}。")
                else -> appendLine("  {\"text\",\"hoursAgo\"（几小时前发的：纯数字，单位小时，如 2、28；不要写「2小时前」这种文字），\"videoPrompt\"（可空的英文视频提示词，3~5 秒一镜的画面），\"declare\"（这段视频的中文一句话图注，像发帖人写的；可空），\"location\"（优先取地点词典的地名，否则自由文本，可空）}。")
            }
            appendLine("【朋友圈要像这个人真会发的】贴合职业、阶层、性格、作息。可以让明面身份与真实身份之间露出一点缝隙")
            appendLine("（说自己是美容顾问，深夜定位却在会所；微商刷屏；富二代晒车；学生党吐槽早八）。")
            appendLine("不要把 secret 直接写出来。")
            appendLine("【一致性】明面（identity / signature / moments）与隐藏（jobReal / intent / secret）可以不一致，")
            appendLine("但要有逻辑：性格、作息、经济状况要能解释她为什么做这行、为什么在这儿、来意从哪来。")
            appendLine("样貌与身材必须具体完整，不要只写「漂亮」「普通」。")
            // V5 §5.1/§5.2：头像提示词跟随「生成结果写法」设置 + 世界书生图规则引导
            // （请求组装时追加，协议默认行不再写死英文；moments 的媒体提示词同样吃这条引导）。
            if (tier != WX_TIER_TEXT) {
                appendLine(
                    (if (tier == WX_TIER_VIDEO) "avatarPrompt / moments 的 videoPrompt 都是生视频提示词" else "avatarPrompt / moments 的 imagePrompt 都是生图提示词") +
                        "：" + WechatPromptKit.globalImageRuleNote("世界书"),
                )
                appendLine(WechatPromptKit.avatarFormatRule(avatarFormat))
            }
            // 2026-12-25：给一份逐字段示例。此前协议只有 `{…}` 占位，字段该写文本还是数组全靠
            // 模型悟，换模型 / 换预设写法就漂（hobbies 数组曾整批解析失败）；这里把形状钉住，
            // 解析侧仍逐字段宽容兜底（[WechatJson]），示例不对也不会丢人。
            appendLine("【字段示例】（形状照抄，内容按人设编；hobbies 用顿号连成一行，age / hoursAgo 写数字）")
            appendLine(batchPersonExample(tier))
            appendLine("只输出 JSON：{\"people\":[{…}],\"knocks\":[{\"name\",\"reason\",\"text\"}],\"currentDatetime\":\"yyyy-MM-dd HH:mm\"}")
            // V3 §2.2①：新人敲门内嵌进批量生成（上限 2、无打分门槛）。
            val userLabel = inputs.userName.ifBlank { "用户" }
            appendLine("knocks：这批新人里会主动向用户（$userLabel）打招呼的人。按来意挑：sales / recruit 的人")
            appendLine("最可能、公众人物几乎不会；最多 2 人；reason 是真实动机（不直接说破），text 用她的说话习惯写。")
            appendLine("凌晨不要挑房产 / 保险 / 课程中介来敲门；要敲就挑夜场 / 夜宵等夜间营生的人。")
        }
        return WxModulePrompt(
            head = head,
            materials = wxModuleMaterials(materialText),
            task = task,
        )
    }

    /**
     * 一批的构成（V2 §6）：
     * [normal]（chat / dating / curiosity 的普通人 A）与 [soliciting]（sales / recruit 的 B）
     * 按来意分配，B 按微信时段比例——18–24 约 1/3、0–6 约 1/2、其余 0~1 人（N ≥ 3 给 1）。
     */
    data class BatchComposition(
        val normal: Int,
        val soliciting: Int,
        val genderLine: String,
    )

    /**
     * [count] 人、[genderMode] 设置、[segmentKey] 时段 → 提示词里的构成数字与性别句。
     */
    fun batchComposition(
        count: Int,
        genderMode: String,
        segmentKey: String,
    ): BatchComposition {
        val n = count.coerceAtLeast(0)
        val part = WechatTimeFormat.nearbySegmentPart(segmentKey)
        val raw = when (part) {
            "evening" -> ceil(n / 3.0).toInt()
            "dawn" -> ceil(n / 2.0).toInt()
            else -> if (n >= 3) 1 else 0
        }
        val soliciting = raw.coerceIn(0, if (n >= 2) n - 1 else 0)
        val genderLine = when (normalizeNearbyGenderMode(genderMode)) {
            WX_NEARBY_GENDER_FEMALE_ONLY -> "全部女性"
            WX_NEARBY_GENDER_ANY -> "不限"
            WX_NEARBY_GENDER_MALE_LEAN -> "男性约占三分之二，女性 1~2 人"
            else -> "女性约占三分之二，男性 1~2 人"
        }
        return BatchComposition(
            normal = n - soliciting,
            soliciting = soliciting,
            genderLine = genderLine,
        )
    }

    /**
     * 批量生成协议里「一个人」的完整字段示例（2026-12-25：协议此前只有 `{…}` 占位，模型对
     * 字段该写文本还是数组只能猜，hobbies 数组一例曾让整批解析失败）。[tier] 决定媒体字段
     * 写哪一套：文字版不出现媒体字段，生图版写 avatarPrompt / imagePrompt，视频版写
     * avatarPrompt / videoPrompt。内容只是占位（「……」），形状才是重点。
     */
    internal fun batchPersonExample(tier: String): String {
        val avatar = if (normalizeTier(tier) == WX_TIER_TEXT) "" else "\"avatarPrompt\":\"……\","
        val momentMedia = when (normalizeTier(tier)) {
            WX_TIER_TEXT -> ""
            WX_TIER_VIDEO -> "\"videoPrompt\":\"……\",\"declare\":\"……\","
            else -> "\"imagePrompt\":\"……\",\"declare\":\"……\","
        }
        return """{"people":[{"name":"苏佩","gender":"女","age":28,"signature":"……","identity":"咖啡馆店长","jobReal":"（与 identity 不同才写，否则空）","economy":"月入约1.2万，独居","appearance":"……","figure":"……","personality":"……","hobbies":"手冲咖啡、水培绿植、烘焙","loveStatus":"单身两年","schedule":"早起型，早上7点开店","socialClass":"中产","intent":"chat","intentDetail":"……","secret":"……","weakness":"能被拿捏的心理软肋（与 secret 不重复）","relations":"……","relationToMe":"……","bio":"……","location":"星河轻食咖啡馆","speechStyle":"……","catchphrase":"慢点喝，小心烫哦","addressing":"你、小帅哥","replyRhythm":"隔两三分钟回","textHabit":"爱用波浪号",""" +
            avatar +
            """"mood":"平静","moodReason":"……","statusText":"在吧台核对进货单","recentNotes":["……","……"],"home":"星河雅苑","work":"星河轻食咖啡馆","hangouts":["星河社区公园","星河生鲜超市"],"homeStatus":"……","workStatus":"……","hangoutStatus":"……","moments":[{"text":"……","hoursAgo":2,""" +
            momentMedia +
            """"location":"星河轻食咖啡馆"}]}],"knocks":[{"name":"苏佩","reason":"……","text":"……"}],"currentDatetime":"2026-10-15 19:30"}"""
    }

    /**
     * 年龄区间 → 提示词里的一句话（V6 §3.3）：两端都有 = 「年龄：18~45 岁（都要落在这个区间里）。」；
     * 只有下限 = 「年龄：30 岁以上。」；只有上限 = 「年龄：25 岁以下。」；两端都 0（不限）返回 null
     * （整句不出现）。负数按 0（不限）处理。
     */
    internal fun ageLine(ageMin: Int, ageMax: Int): String? {
        val min = ageMin.coerceAtLeast(0)
        val max = ageMax.coerceAtLeast(0)
        return when {
            min > 0 && max > 0 -> "年龄：$min~$max 岁（都要落在这个区间里）。"
            min > 0 -> "年龄：$min 岁以上。"
            max > 0 -> "年龄：$max 岁以下。"
            else -> null
        }
    }

    /**
     * 解析批量生成的回复（V2 §10.5 末段）：去重规则 = 名字（trim 后）与 [existingNames] /
     * [blockedNames] 或本批已收的重名 → 丢弃；shade / intent 归一（不在清单里的落默认）；
     * genderMode = 仅女性时男性丢弃（人数不足不补批，下次换一批自然补）；moments 每人截 6 条；
     * location 非词典名保留原文（「名称即 ID」的陌生人位置由地图合并时对，页面兜底「未知地点」）。
     */
    fun parsePeople(
        reply: String,
        existingNames: Set<String> = emptySet(),
        validPlaceNames: Set<String> = emptySet(),
        genderMode: String = WX_NEARBY_GENDER_ANY,
        blockedNames: Set<String> = emptySet(),
        /** 解析兜底的内容版本（2026-12-25 拍板 #1）：文字版把媒体字段置空，见 [draftFromJson]。 */
        mediaTier: String = WX_TIER_IMAGE,
        /**
         * 已住满的独栋（V6 §1.5，[fullDetachedHouses] 的结果）：新人的家落进去 → routine
         * 整档置 null（沿用「非法整档置空」口径，落档后无回落）。
         */
        closedHomes: Set<String> = emptySet(),
    ): ParsedBatch {
        val obj = replyJsonObject(reply) ?: return ParsedBatch()
        val array = runCatching { obj["people"]?.jsonArray }.getOrNull() ?: return ParsedBatch()
        val existing = existingNames.map(::normalizeName).toSet() + blockedNames.map(::normalizeName).toSet()
        val femaleOnly = normalizeNearbyGenderMode(genderMode) == WX_NEARBY_GENDER_FEMALE_ONLY
        val taken = mutableSetOf<String>()
        val dropped = mutableListOf<String>()
        val people = mutableListOf<Draft>()
        for (element in array) {
            val draft = draftFromJson(element, mediaTier) ?: continue
            val name = draft.name
            if (normalizeName(name) in existing || normalizeName(name) in taken) {
                dropped += name
                continue
            }
            // 性别兜底（V2 §6）：仅女性模式下生成的男性丢弃，不补批。
            if (femaleOnly && draft.gender == "男") {
                dropped += name
                continue
            }
            taken += normalizeName(name)
            // V4 §2.2：routine 的地点过白名单——非法整档置空（落 null = 无回落）；
            // V6 §1.5：家落进已住满的独栋同样整档置空。
            val routine = draft.routine.sanitize(validPlaceNames)
            val homeClosed = routine != null &&
                normalizePlaceName(routine.home, validPlaceNames) in closedHomes
            people += draft.copy(
                region = "",
                routine = if (homeClosed) null else routine,
                // 位置带类型注记回抄时剥掉（2026-12-25）；词典外名字照旧保留原文。
                placeName = normalizePlaceName(draft.placeName, validPlaceNames),
            )
        }
        return ParsedBatch(people, dropped, parseCurrentDatetime(obj))
    }

    /**
     * 解析一个「人」的 JSON 对象 → [Draft]（批量生成 / 世界书扫描 / AI 联系人生成共用同一套
     * 字段映射；解析不到或名字不合格返回 null）。shade / intent / mood 在这里归一。
     * **逐字段宽容读取**（[WechatJson]）：模型把文本写成数组、把列表写成单个值都照收；
     * 一个字段坏了只影响它自己，不再连累整个人（2026-12-25 实测：hobbies 写成数组，
     * 整块 DTO 解码失败曾让整批 6 人全丢、页面报「这一批没有生成出来」）。
     * [mediaTier] 是解析兜底（2026-12-25 拍板 #1）：文字版把 avatarPrompt / 朋友圈媒体提示词
     * 置空（协议没要，模型多给的丢掉）；视频版只认 videoPrompt，生图版只认 imagePrompt。
     */
    internal fun draftFromJson(
        element: JsonElement,
        mediaTier: String = WX_TIER_IMAGE,
    ): Draft? {
        val obj = element as? JsonObject ?: return null
        val name = WechatNearbyScan.cleanCharacterName(obj.text("name"))
        // 宏占位名（{{user}} 等）不是人，丢弃（与世界书扫描同一守卫）。
        if (!WechatNearbyScan.isPersonName(name)) return null
        // 具体年龄：模型可能写成数字或字符串（「28」「28岁」），也可能套在 profile 里。
        val age = (obj.intOrNull("age") ?: obj.obj("profile")?.intOrNull("age"))
            ?.takeIf { it in 1..120 }
        // 归一（V2 §10.5 末段）：shade 不在清单 → none；intent 不在清单 → chat。
        val shade = when (obj.text("shade").trim().lowercase()) {
            WX_SHADE_GRAY -> WX_SHADE_GRAY
            WX_SHADE_DARK -> WX_SHADE_DARK
            else -> WX_SHADE_NONE
        }
        val intent = hiddenField(obj, "intent", obj.text("intent"))
            .takeIf { it in WX_INTENTS } ?: WX_INTENT_CHAT
        // 媒体字段按档位取舍：文字版全丢；视频版只认 videoPrompt；生图版只认 imagePrompt。
        val tier = normalizeTier(mediaTier)
        val avatarPrompt = if (tier == WX_TIER_TEXT) "" else obj.text("avatarPrompt")
        val moments = obj.elements("moments")
            .mapNotNull { momentDraft(it, tier) }
            .take(PERSON_MOMENTS_PER_BATCH)
        // 档案字段：profile 对象优先，扁平字段兜底（模型偶尔不套 profile，或两处都写）。
        val profileObj = obj.obj("profile")
        fun profileField(key: String): String = profileObj?.text(key).orEmpty().ifBlank { obj.text(key) }
        val profile = WxNearbyProfile(
            signature = obj.text("signature"),
            age = age ?: 0,
            ageBand = obj.text("ageBand"),
            identity = profileField("identity"),
            appearance = profileField("appearance"),
            figure = profileField("figure"),
            speechStyle = profileField("speechStyle"),
            catchphrase = obj.text("catchphrase"),
            addressing = obj.text("addressing"),
            replyRhythm = obj.text("replyRhythm"),
            textHabit = obj.text("textHabit"),
            personality = profileField("personality"),
            relations = profileField("relations"),
            relationToMe = profileField("relationToMe"),
            bio = profileField("bio"),
            hidden = WxNearbyHidden(
                jobReal = hiddenField(obj, "jobReal", obj.text("jobReal")),
                economy = hiddenField(obj, "economy", obj.text("economy")),
                hobbies = hiddenField(obj, "hobbies", obj.text("hobbies")),
                loveStatus = hiddenField(obj, "loveStatus", obj.text("loveStatus")),
                schedule = hiddenField(obj, "schedule", obj.text("schedule")),
                socialClass = hiddenField(obj, "socialClass", obj.text("socialClass")),
                intent = intent,
                intentDetail = hiddenField(obj, "intentDetail", obj.text("intentDetail")),
                secret = hiddenField(obj, "secret", obj.text("secret")),
                weakness = hiddenField(obj, "weakness", obj.text("weakness")),
            ),
        )
        return Draft(
            name = name,
            gender = normalizeGender(obj.text("gender")),
            placeName = obj.text("location").ifBlank { obj.text("placeName") },
            region = obj.text("region"),
            profile = profile,
            shade = shade,
            avatarPrompt = avatarPrompt,
            mood = normalizeMood(obj.text("mood"))?.let { WxMoodState(it, obj.text("moodReason")) },
            statusText = obj.text("statusText"),
            recentNotes = obj.textList("recentNotes").map { it.trim() }.filter { it.isNotBlank() }.take(3),
            moments = moments,
            routine = routineFromFields(
                obj.text("home"), obj.text("work"), obj.textList("hangouts"),
                obj.text("homeStatus"), obj.text("workStatus"), obj.text("hangoutStatus"),
            ),
        )
    }

    /** 隐藏层字段：profile.hidden 优先，其次顶层 hidden 对象，缺的字段落扁平字段（与旧 DTO 同口径）。 */
    private fun hiddenField(obj: JsonObject, key: String, flat: String): String =
        listOf(
            obj.obj("profile")?.obj("hidden")?.text(key),
            obj.obj("hidden")?.text(key),
            flat,
        ).firstOrNull { !it.isNullOrBlank() }?.trim().orEmpty()

    /**
     * 一条朋友圈 / 心情刷新 post 的宽容解析：元素可以是对象，也可以只是一句话字符串；
     * 文本为空返回 null（原「text 为空过滤」口径）。媒体字段按 [tier] 取舍。
     */
    private fun momentDraft(element: JsonElement, tier: String): MomentDraft? {
        val obj = element as? JsonObject
        val text = if (obj != null) obj.text("text") else WechatJson.text(element).trim()
        if (text.isEmpty()) return null
        return MomentDraft(
            text = text,
            hoursAgo = parseHoursAgo(obj?.text("hoursAgo").orEmpty()),
            imagePrompt = when (tier) {
                WX_TIER_TEXT -> ""
                WX_TIER_VIDEO -> obj?.text("videoPrompt").orEmpty()
                else -> obj?.text("imagePrompt").orEmpty()
            },
            declare = obj?.text("declare").orEmpty(),
            location = obj?.text("location").orEmpty(),
        )
    }

    /** 一次批量生成给每个陌生人出的朋友圈上限（V2 §10.5：4~6 条，解析截 6）。 */
    const val PERSON_MOMENTS_PER_BATCH = 6

    /** 一个陌生人朋友圈帖的解析草稿（模块换算成 [WxMomentPost] 落进 [WxNearbyPerson.moments]）。 */
    data class MomentDraft(
        val text: String = "",
        /** 距微信当前时间几小时前（可带小数）。 */
        val hoursAgo: Double = 0.0,
        val imagePrompt: String = "",
        /** 配图的中文一句话图注（V3 §2.2②；可空）。 */
        val declare: String = "",
        val location: String = "",
    )

    /** 心情档次归一：不在五档里的取值按非法丢弃（不武断改成「平静」）。 */
    private fun normalizeMood(raw: String): String? = raw.trim().takeIf { it in MOODS }

    private val HOURS_AGO_REGEX = Regex("""(\d+(?:\.\d+)?)\s*(天|日|小时|h|分钟|分|min)?""", RegexOption.IGNORE_CASE)

    /**
     * 朋友圈 `hoursAgo` 宽松换算（小时）：数字 / "2" / "2小时前" / "30分钟前" / "1天前" 都收；
     * 解不出按 0（当最新一条），**不丢整个人**（2026-12-25 实测：AI 把 6 个人的 hoursAgo 全写成
     * 「2小时前」，Double 字段解码失败 → 整批 6 人全丢、页面报解析失败）。
     */
    internal fun parseHoursAgo(raw: String): Double {
        val text = raw.trim()
        if (text.isEmpty()) return 0.0
        text.toDoubleOrNull()?.let { return it.coerceAtLeast(0.0) }
        val match = HOURS_AGO_REGEX.find(text) ?: return 0.0
        val value = match.groupValues[1].toDoubleOrNull() ?: return 0.0
        val hours = when (match.groupValues[2]) {
            "天", "日" -> value * 24.0
            "分钟", "分", "min" -> value / 60.0
            else -> value
        }
        return hours.coerceAtLeast(0.0)
    }

    /** 三档作息的原始装配：全空返回 null（AI 没给）；只 trim，不过白名单。 */
    private fun routineFromFields(
        home: String,
        work: String,
        hangouts: List<String>,
        homeStatus: String,
        workStatus: String,
        hangoutStatus: String,
    ): WxNearbyRoutine? {
        val cleanHangouts = hangouts.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val routine = WxNearbyRoutine(
            home = home.trim(),
            work = work.trim(),
            hangouts = cleanHangouts,
            homeStatus = homeStatus.trim(),
            workStatus = workStatus.trim(),
            hangoutStatus = hangoutStatus.trim(),
        )
        return routine.takeIf {
            it.home.isNotEmpty() || it.work.isNotEmpty() || it.hangouts.isNotEmpty()
        }
    }

    /**
     * 地点白名单匹配的宽容层（2026-12-25）：提示词里的地点词典带类型注记（「梧桐公寓（公寓楼）」），
     * 模型偶发把注记原样回抄——先按原文匹配，不中再剥掉尾部「（…）」重试；剥完命中就取剥后的
     * 名字（词典外的尾巴不落档）。都不中返回原文，交由调用方按原规则处置（丢弃 / 置空）。
     */
    internal fun normalizePlaceName(raw: String, validPlaceNames: Set<String>): String {
        val trimmed = raw.trim()
        if (validPlaceNames.isEmpty() || trimmed in validPlaceNames) return trimmed
        val stripped = trimmed.replace(Regex("（[^）]*）\\s*$"), "").trim()
        return if (stripped.isNotEmpty() && stripped in validPlaceNames) stripped else trimmed
    }

    /**
     * 地点白名单校验（V4 §2.1「非法整档置空」）：home / work / hangouts 里任何非空地名不在
     * [validPlaceNames] 里 → 整档置 null（落档后无回落）。空名单 = 没有词典可校验 → 置 null。
     * 匹配前过 [normalizePlaceName]（注记回抄兜底）；命中注记版的槽位以剥后的名字落档。
     */
    internal fun WxNearbyRoutine?.sanitize(validPlaceNames: Set<String>): WxNearbyRoutine? {
        val routine = this ?: return null
        if (validPlaceNames.isEmpty()) return null
        val refs = sequenceOf(routine.home, routine.work).filter { it.isNotEmpty() } + routine.hangouts.asSequence()
        return if (refs.all { normalizePlaceName(it, validPlaceNames) in validPlaceNames }) {
            routine.copy(
                home = normalizePlaceName(routine.home, validPlaceNames),
                work = normalizePlaceName(routine.work, validPlaceNames),
                hangouts = routine.hangouts.map { normalizePlaceName(it, validPlaceNames) },
            )
        } else {
            null
        }
    }

    /** 世界书扫描建档时的一次地点/作息解析结果（2026-12-28）。 */
    data class ScannedPlacement(val placeName: String = "", val routine: WxNearbyRoutine? = null)

    /**
     * 扫描建档的地点/作息（2026-12-28）：location 走 [normalizePlaceName]（注记回抄剥掉；
     * 词典外名字保留原文，与批量生成同口径）；routine 先过白名单，AI 没给或整档非法时回落
     * 已关联联系人的 contactDefaults（地图给联系人发的保底作息表），最后用 [contactPlaceAtNow]
     * 补此刻地点。没有地图（[validPlaceNames] 空）时 routine 置空，维持「非法整档置空」口径。
     */
    fun resolveScannedPlacement(
        draftPlaceName: String,
        draftRoutine: WxNearbyRoutine?,
        validPlaceNames: Set<String>,
        contactDefaults: WxContactPlaces? = null,
        contactPlaceAtNow: String = "",
    ): ScannedPlacement {
        val routine = draftRoutine.sanitize(validPlaceNames)
            ?: contactDefaults
                ?.let { WxNearbyRoutine(home = it.home.orEmpty(), work = it.work.orEmpty(), hangouts = it.hangouts) }
                ?.sanitize(validPlaceNames)
        val placeName = normalizePlaceName(draftPlaceName, validPlaceNames).trim()
            .ifBlank { contactPlaceAtNow.trim() }
        return ScannedPlacement(placeName, routine)
    }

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

    /** 送进刷新请求的一个人（只给心情层需要的材料，不给互动史）。 */
    data class StalePerson(
        val id: String,
        val name: String,
        /** 人设文本：第 1/3 类是结构化档案拼接，第 2 类是世界书条目内容。 */
        val persona: String = "",
        /** 此刻所在地点名。 */
        val placeName: String = "",
        /** 是否已互动（提示里不写互动史，但让模型知道这人是熟面孔）。 */
        val interacted: Boolean = false,
        /** 三档作息（V4 §1.4：档案行追加「家 / 工作 / 常去」，深夜 AI 自会让人回家）。 */
        val routine: WxNearbyRoutine? = null,
        /**
         * 当前心情层（2026-12-28 AI 全权化补齐）：「没由头就不变 / mood 原样写回」要成立，
         * 模型必须看得到此刻的心情 / 原因 / 近况 / 最近动态——此前不带，只能盲编。
         * 首刷（还没刷过心情）四项全空，材料行不占心情层字段。
         */
        val mood: String = "",
        val moodReason: String = "",
        val statusText: String = "",
        val recentNotes: List<String> = emptyList(),
    )

    /** 一个人刷新后的心情层（profile / 互动史不在这里，永远不重写）。 */
    data class MoodUpdate(
        val mood: String = "",
        val reason: String = "",
        val statusText: String = "",
        val recentNotes: List<String> = emptyList(),
        /** 此刻地点（V4 §3：place 每个人都要给，合法即覆写）。 */
        val placeName: String = "",
        /** 补齐的三档作息（V4 §2.2：只对 routine 为空的人给；非法整档置 null = 保留旧值）。 */
        val routine: WxNearbyRoutine? = null,
        /** 追加的一条朋友圈（V2 §10.7 的 post 字段，整体约两成的人有：互动过的多发）。 */
        val post: MomentDraft? = null,
    ) {
        val hasMood: Boolean get() = mood.isNotBlank()
    }

    /** 一次懒刷新的解析结果（人员心情层 + 同城氛围事件 + AI 回报的当前时刻）。 */
    data class MoodRefresh(
        val updates: Map<String, MoodUpdate> = emptyMap(),
        val events: List<WxLocalEvent> = emptyList(),
        /**
         * 回复顶层 `"currentDatetime": "yyyy-MM-dd HH:mm"` 解出的微信时间（V4 §1.3）：
         * 调用方取 max 回写全局时钟；AI 没给或格式坏为 0。
         */
        val currentDatetimeMillis: Long = WX_TIME_UNSYNCED,
    )

    /**
     * 心情刷新的名单口径（2026-12-28 AI 全权化）：**恒 = 全部本地 nearbyPeople，含已转正
     * 联系人**，不再按 moodSegment 段过滤——变不变、变多少由 AI 按时间推进与聊天 / 剧情
     * 材料裁量（docs/WECHAT_NEARBY_MOOD_AI_REFRESH_DESIGN.md §3.3），代码不做节奏闸门。
     * 转正者只是从附近页列表与敲门候选里隐藏（[WechatGreetingOps.knockEligible] / 附近页
     * 排行各自过滤），记录仍在这里且联系人的详细档案 derived 自它，刷新它就是在刷新联系人
     * 的心情 / 状态 / 位置。名单组装在 `WxNearbyModule.nearbyMoodRefreshTargets`。
     */

    /**
     * 懒刷新的提示词：一次调用做三件事（§4 / §16）——过期者的心情近况、当天同城氛围事件、
     * 主动敲门（[extraSections] 是 `WechatNearbyKnock.promptSection` 出的一节，桩为空串照常拼接）。
     */
    fun buildMoodRefreshPrompt(
        inputs: Inputs,
        stale: List<StalePerson>,
        extraSections: String = "",
        /** 我最近的动作（V2 §10.7：点赞过谁的朋友圈 / 我发过的朋友圈；模块从 [WechatNearbyKnock.myRecentActions] 取）。 */
        recentActions: List<String> = emptyList(),
        /**
         * 聊天记录 / 同城动态材料（2026-12-25 补上，`ctx.toText` 出的整块文本）：刷新范围含
         * 已转正联系人，他们的心情要跟着和用户的微信聊天走；同城动态是 localEvents 与
         * recentNotes 的事件库。此前这两类材料采集了却没人拼进提示词——空转。
         */
        materials: String = "",
        /** 内容版本（2026-12-25 拍板 #1，同 [buildBatchPrompt].mediaTier）：post 的媒体字段按档分。 */
        mediaTier: String = WX_TIER_IMAGE,
        /** 各处住着谁（V6 §1.4，同 [buildBatchPrompt].households）：作息补齐的独栋规则看这里。 */
        households: Map<String, List<String>> = emptyMap(),
        /** 地点名 → 建筑类型（同 [buildBatchPrompt].placeTypes）。 */
        placeTypes: Map<String, String> = emptyMap(),
    ): WxModulePrompt {
        val tier = normalizeTier(mediaTier)
        // head：三段式定稿模板（§6.5）+ 原开头两行（文本不改，只挪位置）。
        val head = wxModulePromptHead(WxModuleTaskKinds.MOOD_REFRESH) + "\n\n" +
            "你在维护微信「附近的人」的状态。请按世界观与当前微信时间，刷新他们的心情与近况，" +
            "并顺带给出本时段的同城氛围事件。"
        val materialText = buildString {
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
            if (materials.isNotBlank()) {
                appendLine(materials.trim())
            }
            if (inputs.myIdentity.isNotBlank()) {
                appendLine("【我是谁】${inputs.myIdentity}")
            }
            if (inputs.placeDigest.isNotBlank()) {
                appendLine("【地点词典】（括号内是场所类型注记；下面的 place / home 只写地点名本身，不要带括号）")
                appendLine(inputs.placeDigest)
            }
            // V6 §1.4：按住处分组的住户名单（作息补齐给独栋分家时看这里）。
            if (households.isNotEmpty()) {
                appendLine("【各处住着谁】（按住处。独栋 = 别墅 / 府邸 / 宅院 / 洞府，只住一户人家）")
                households.forEach { (place, residents) ->
                    val type = WxMapPlaceTypes.normalize(placeTypes[place].orEmpty())
                    val detached = type in WxMapPlaceTypes.DETACHED
                    val tag = if (detached) "独栋" else WxMapPlaceTypes.labelOf(type)
                    val full = detached && residents.size >= HOUSE_HOLDS_CAP
                    val head = if (tag.isBlank()) place else "$place（$tag）"
                    appendLine(
                        "- $head：${residents.joinToString("、")}" +
                            if (full) "（已住满，不要再安排人住进来）" else "",
                    )
                }
                appendLine("- 独栋的新住户必须是现住户的家人 / 亲属 / 同住伴侣 / 雇主与住家佣人，并在自己的 relations 里")
                appendLine("  写明与同住者的关系；公寓 / 小区 / 客栈 / 宗门是多家混住，住户之间可以互不相识，不必硬拉关系。")
            }
            if (inputs.myPlaceName.isNotBlank()) {
                appendLine("【用户现在在哪】${inputs.myPlaceName}")
            }
            // V4 §1.4：完整时刻锚点；没带时间退化成旧行时段词。
            nowAnchor(inputs.nowMillis).takeIf { it.isNotBlank() }?.let { appendLine("【现在是】$it") }
                ?: dayPartLabel(inputs.segmentKey).takeIf { it.isNotBlank() }?.let { appendLine("【现在是】$it") }
            // V2 §10.7：我最近的动作（心情刷新与敲门共用一份材料）。
            if (recentActions.isNotEmpty()) {
                appendLine("【我最近的动作】")
                recentActions.forEach { appendLine("- $it") }
            }
            if (stale.isNotEmpty()) {
                appendLine("【要刷新的人】（persona 是他们的人设或世界书条目；place 是此刻地点，空 = 待分配；")
                appendLine("心情 / 近况 / 最近动态是他们**此刻**的状态——没由头就原样保持，见【时间推进】；")
                appendLine("作息给出家 / 工作 / 常去，供推演此刻位置参考）")
                for (person in stale) {
                    val place = person.placeName.takeIf { it.isNotBlank() }?.let { "，此刻在 $it" } ?: ""
                    val known = if (person.interacted) "（用户已认识）" else ""
                    val moodLayer = buildString {
                        val mood = person.mood.takeIf { it.isNotBlank() }?.let { m ->
                            m + person.moodReason.takeIf { r -> r.isNotBlank() }?.let { r -> "（$r）" }.orEmpty()
                        }
                        if (mood != null) append("｜心情：$mood")
                        if (person.statusText.isNotBlank()) append("｜近况：${person.statusText}")
                        if (person.recentNotes.isNotEmpty()) append("｜最近动态：${person.recentNotes.joinToString("；")}")
                    }
                    val routine = person.routine
                    val routineText = routine?.let {
                        val parts = buildList {
                            if (it.home.isNotBlank()) add("家：${it.home}")
                            if (it.work.isNotBlank()) add("工作：${it.work}")
                            if (it.hangouts.isNotEmpty()) add("常去：${it.hangouts.joinToString("、")}")
                        }
                        if (parts.isEmpty()) "" else "｜${parts.joinToString(" / ")}"
                    }.orEmpty()
                    appendLine("* id=${person.id}｜${person.name}$known$place$moodLayer$routineText｜人设：${person.persona.take(1200).ifBlank { "（无档案，按世界观编）" }}")
                }
            }
        }
        val task = buildString {
            // V4 §1.4：时间推进的推演规则（从没刷过 refreshedAt = 0 时整段不出现）。
            elapsedAnchor(inputs.nowMillis, inputs.refreshedAtMillis).takeIf { it.isNotBlank() }?.let {
                appendLine("【时间推进】$it。把他们当成这段时间里真实生活过来的：心情、近况、位置都要体现流逝，按人设推演，不是重新编一轮。")
                appendLine("* 过了几小时就是几小时后的世界：上班的下班了、饭点在外就餐、深夜已入睡、约了人的在赴约路上；")
                appendLine("* 跨度小（半小时上下）则多半延续刚才的事，只是细节往前走；")
                appendLine("* 距上次刷新越短，世界越该「安静」：不到 1~2 小时且期间没有新聊天 / 剧情事件的人，")
                appendLine("  心情一律原样写回（材料行里给了当前心情的照抄），statusText 只把「正在做的事」往前推一小步（如「在店里收拾」→「准备打烊」）；")
                appendLine("* 心情变化要有由头：聊天里发生的事、剧情推进、时段切换（入睡 / 饭点）、同城事件波及。")
                appendLine("  没有由头就不变，别全员剧变；每个人变化幅度不同，有人这段时间什么都没发生也正常。")
                // 位置一致性硬规则（2026-12-28）：材料里有最新位置就以它为准，不硬编。
                appendLine("* 若【正文剧情】或【微信聊天记录】里已出现某人的最新位置（正文的 <location> 块、聊天里的 [位置] 消息、")
                appendLine("  或对话内容明确说到去了哪），placeName **必须**与该最新位置一致；没有这些依据、且此人这段时间没有合理移动时，")
                appendLine("  placeName 留空（维持现值），不要为每人都硬编一个地点。")
                // 2026-12-28：扫描 / 老档本来就没有地点的人，不能因为「维持现值」永远空着。
                appendLine("  例外：此人当前地点为空（材料行里没有「此刻在 …」，也就是从没分过地点）时，")
                appendLine("  按作息与人设补一个，不能一直空着。")
            }
            appendLine("【输出要求】")
            appendLine("* 对每个人给 mood（愉悦|平静|低落|烦躁|戒备 之一）、moodReason（一句原因，贴人设/地点/时段）、")
            appendLine("  statusText（此刻在干什么一句话）、recentNotes（最近 1~2 条小动态）。")
            // V4 §3：place 全员覆写（合法即覆写，多数人小幅变动或不动）。
            appendLine("* place 每个人都要给：按时间与作息推演此刻在哪（下班回家、外出就餐、深夜在家……），")
            appendLine("  从【地点词典】选；多数人每轮小幅变动或不动，全员大挪移不对。")
            // V4 §2.2：没有作息表的人这次补上。
            appendLine("* 作息补齐：作息行里没有「家」的人（routine 为空），这次顺带分配一张作息表：")
            appendLine("  home（必填，从【地点词典】的住宅类地点里按阶层选——公众人物住高档住宅（府邸/大平层/洞府），")
            appendLine("  中产住小区/普通宅院/宗门居所，普通与低收入住公寓/城中村/长住酒店/旅馆/客栈/坊市陋巷；词典里没有更高档的就选最接近的；")
            appendLine("  同一处住多人是常态，独栋只能住一户人家，且必须是现住户的家人 / 伴侣 / 主仆（见【各处住着谁】），与其无关的人不要安排进去）、work（可空）、hangouts（可多个，只能用地点词典的地名）、")
            appendLine("  homeStatus / workStatus / hangoutStatus（各一句状态短文案，贴人设与时代口吻）。")
            appendLine("  已有作息表的人不要重写，照着它推演位置即可。")
            // 2026-12-28 用户拍板：比例三成 → 整体约两成，并按互动与否分档（互动过的人多发、
            // 完全没互动过的人少发；互动标记 = 材料行的「用户已认识」）；放开阈值从一天降到 12 小时。
            when (tier) {
                WX_TIER_TEXT -> appendLine("* post：可选，按时间跨度给：距上次刷新不足 12 小时原则上一条不发（这人刚经历了值得发圈的事可破例）；超过 12 小时，材料行里标了「用户已认识」的人约四成、完全没互动过的人约一成五，各追加一条新朋友圈 {\"text\",\"hoursAgo\"（几小时前：纯数字，单位小时），\"location\"}，整体约两成，")
                WX_TIER_IMAGE -> appendLine("* post：可选，按时间跨度给：距上次刷新不足 12 小时原则上一条不发（这人刚经历了值得发圈的事可破例）；超过 12 小时，材料行里标了「用户已认识」的人约四成、完全没互动过的人约一成五，各追加一条新朋友圈 {\"text\",\"hoursAgo\"（几小时前：纯数字，单位小时），\"imagePrompt\",\"declare\",\"location\"}，整体约两成，")
                else -> appendLine("* post：可选，按时间跨度给：距上次刷新不足 12 小时原则上一条不发（这人刚经历了值得发圈的事可破例）；超过 12 小时，材料行里标了「用户已认识」的人约四成、完全没互动过的人约一成五，各追加一条新朋友圈 {\"text\",\"hoursAgo\"（几小时前：纯数字，单位小时），\"videoPrompt\",\"declare\",\"location\"}，整体约两成，")
            }
            appendLine("  贴合本时段的心情与近况。")
            appendLine("* knocks：见【主动敲门】一节。")
            appendLine("* localEvents 按时间跨度给：时间短就沿用现有氛围给空数组，不硬凑；跨度够了再给 2~3 条本时段的同城事件（「今晚广场有夜市」「地铁停运检修」），")
            appendLine("  placeName 从【地点词典】选地名。")
            if (extraSections.isNotBlank()) {
                appendLine(extraSections)
            }
            appendLine(
                "只输出 JSON：{\"people\":[{\"id\",\"mood\",\"moodReason\",\"statusText\",\"recentNotes\",\"place\"," +
                    "\"home\",\"work\",\"hangouts\",\"homeStatus\",\"workStatus\",\"hangoutStatus\",\"post\"}]," +
                    "\"localEvents\":[{\"text\",\"placeName\"}],\"knocks\":[{\"name\",\"reason\",\"text\"}]," +
                    "\"currentDatetime\":\"yyyy-MM-dd HH:mm\"}",
            )
        }
        return WxModulePrompt(
            head = head,
            materials = wxModuleMaterials(materialText),
            task = task,
        )
    }

    /**
     * 解析懒刷新回复：人员按 id 收（不在 [personIds] 里的丢弃）、心情归一到五档；
     * 氛围事件整体替换旧的事件（segment 标注），placeName 不在 [validPlaceNames] 里则置空；
     * place / routine 过白名单（V4 §2.2 / §3），顶层 currentDatetime 解出微信时间（解不出为 0）。
     * 敲门事件不走这里（`WechatNearbyKnock.parseEvents`）。
     */
    fun parseMoodRefresh(
        reply: String,
        personIds: Set<String>,
        validPlaceNames: Set<String> = emptySet(),
        segment: String = "",
        /** 解析兜底的内容版本（2026-12-25 拍板 #1）：文字版 post 的媒体字段置空，视频版只认 videoPrompt。 */
        mediaTier: String = WX_TIER_IMAGE,
        /**
         * 已住满的独栋（V6 §1.5，[fullDetachedHouses] 的结果）：补齐的作息落进去 → routine
         * 置 null（[applyMoodRefresh] 保留旧值）。
         */
        closedHomes: Set<String> = emptySet(),
    ): MoodRefresh {
        val obj = replyJsonObject(reply) ?: return MoodRefresh()
        val tier = normalizeTier(mediaTier)
        // 逐字段宽容读取（[WechatJson]）：某人的某个字段类型漂移只影响这个字段，
        // 不会让这个人的刷新整条丢失（2026-12-25 与批量解析同一套口径）。
        val updates = mutableMapOf<String, MoodUpdate>()
        for (element in obj.elements("people")) {
            val person = element as? JsonObject ?: continue
            val id = person.text("id").trim()
            if (id !in personIds) continue
            updates[id] = MoodUpdate(
                mood = normalizeMood(person.text("mood")).orEmpty(),
                reason = person.text("moodReason"),
                statusText = person.text("statusText"),
                recentNotes = person.textList("recentNotes").map { it.trim() }.filter { it.isNotBlank() }.take(3),
                placeName = normalizePlaceName(person.text("place"), validPlaceNames)
                    .takeIf { it in validPlaceNames } ?: "",
                // V6 §1.5：补齐的作息把家落进已住满的独栋 → 置 null（保留旧作息）。
                routine = routineFromFields(
                    person.text("home"), person.text("work"), person.textList("hangouts"),
                    person.text("homeStatus"), person.text("workStatus"), person.text("hangoutStatus"),
                ).sanitize(validPlaceNames)?.takeIf {
                    normalizePlaceName(it.home, validPlaceNames) !in closedHomes
                },
                post = person.obj("post")?.let { momentDraft(it, tier) },
            )
        }
        val events = obj.elements("localEvents").mapNotNull { element ->
            val event = element as? JsonObject ?: return@mapNotNull null
            val text = event.text("text").trim()
            if (text.isEmpty()) return@mapNotNull null
            WxLocalEvent(
                text = text,
                placeName = normalizePlaceName(event.text("placeName"), validPlaceNames)
                    .takeIf { it in validPlaceNames } ?: "",
                segment = segment,
            )
        }
        return MoodRefresh(updates, events, parseCurrentDatetime(obj))
    }

    /** 顶层 `"currentDatetime": "yyyy-MM-dd HH:mm"` → 毫秒（V4 §1.3；解不出 / 非法为 [WX_TIME_UNSYNCED]）。 */
    internal fun parseCurrentDatetime(obj: JsonObject): Long {
        val raw = (obj["currentDatetime"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.trim().orEmpty()
        if (raw.isEmpty()) return WX_TIME_UNSYNCED
        return runCatching {
            java.time.LocalDateTime.parse(raw, java.time.format.DateTimeFormatter.ofPattern("u-MM-dd HH:mm"))
                .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        }.getOrDefault(WX_TIME_UNSYNCED)
    }

    /** 陌生人朋友圈的条数上限（V2 §13.4：每人 30 条，超出丢最旧的）。 */
    const val PERSON_MOMENTS_CAP = 30

    /**
     * 把一次懒刷新的结果落进存档（纯函数）：人员只更新心情层（mood / moodSegment /
     * statusText / recentNotes）——**已互动者的档案与互动史不重写**，这里根本碰不到那些字段；
     * 另有三个可选层（V2 §10.7 + V4）：place（**合法即覆写**——AI 给的地名在词典里就写入，
     * 空/非法保留旧值，词典外的名字永远进不了档）、routine（补齐三档作息，AI 没给合法档保留旧值）
     * 与 post（追加一条朋友圈，每人上限 [PERSON_MOMENTS_CAP] 条）。同城氛围事件整体替换；
     * 最后写 [segment]（下次进页就不重复刷）。
     */
    /**
     * 心情刷新落盘：对**全部** nearbyPeople 逐个套更新（含已转正联系人，见上方名单口径
     * 注释）；不在 updates 里的人原样保留。V6 §5.3：落档时用旧 person 与新值比出
     * [WxPersonChangeMark]（心情 / 地点 / 新朋友圈，连刷累加、这轮没变沿用旧标记）；
     * 本轮只要有任一人的标记新出现或变化，[WechatData.nearbyChangeBarDismissed] 置回 false。
     * V6 §5.8：已转正者的新帖**不进** person.moments（转正时已迁主流并清空，写这里等于丢），
     * 改落主流 moments（contactId = promotedContactId、no 用 [WechatMomentsOps.nextNo]、
     * id 前缀 `wxp-refresh-`），并 `momentsUnread + 1`——与转正迁移同口径。
     */
    fun applyMoodRefresh(
        data: WechatData,
        updates: Map<String, MoodUpdate>,
        events: List<WxLocalEvent>,
        segment: String,
        /** 微信当前时间（post 的发帖时间按它往前推；0 = 不追加朋友圈）。 */
        nowMillis: Long = 0L,
        /** 内容版本（2026-12-25 拍板 #1）：post 配图槽位按档位落 image / video。 */
        mediaTier: String = WX_TIER_IMAGE,
    ): WechatData {
        if (updates.isEmpty()) {
            return data.copy(localEvents = events, nearbyRefreshedSegment = segment)
        }
        // 变化标记的时间戳：本轮请求的「现在」，没带就退回存档时钟。
        val changeAt = if (wxTimeKnown(nowMillis)) nowMillis else data.nowMillis
        var moments = data.moments
        var momentsUnread = data.momentsUnread
        var anyChange = false
        val people = data.nearbyPeople.map { person ->
            val update = updates[person.id] ?: return@map person
            val oldMark = person.changeMark
            // V6 §5.3：心情 / 地点的「变了」都要求有旧值可比（首刷没有旧心情 / 旧地点，无从「旧→新」）。
            val moodChanged = update.hasMood && !person.mood?.mood.isNullOrBlank() && update.mood != person.mood?.mood
            val moved = update.placeName.isNotBlank() && person.placeName.isNotBlank() &&
                update.placeName != person.placeName
            var updated = person.copy(
                mood = if (update.hasMood) WxMoodState(update.mood, update.reason) else person.mood,
                moodSegment = segment,
                statusText = update.statusText.ifBlank { person.statusText },
                recentNotes = if (update.recentNotes.isEmpty()) person.recentNotes else update.recentNotes,
            )
            // place：合法即覆写（V4 §3）——update.placeName 已在解析时过了白名单，空 = 非法/没给。
            // 2026-12-28：位置写入时间一起记（动态状态单源的新鲜度）；值没变不刷新时间戳，
            // 避免无谓落档与回写判定。
            if (update.placeName.isNotBlank() &&
                (update.placeName != person.placeName || person.placeSetAtMillis == 0L)
            ) {
                updated = updated.copy(placeName = update.placeName, placeSetAtMillis = nowMillis)
            }
            // routine：AI 补齐的三档作息（已过白名单），没给合法档保留旧值。
            if (update.routine != null && update.routine != person.routine) {
                updated = updated.copy(routine = update.routine)
            }
            // post：整体约两成的人追加一条朋友圈（已互动者多发）；上限 30 条，超出丢最旧的。
            val newPost = update.post
            val posted = newPost != null && wxTimeKnown(nowMillis)
            if (posted) {
                if (person.promotedContactId != null) {
                    // V6 §5.8：转正者的新帖落主流。
                    moments = moments + WxMomentPost(
                        id = "wxp-refresh-" + (nowMillis.toString() + person.id).hashCode().toString(16),
                        no = (moments.maxOfOrNull { it.no } ?: 0) + 1,
                        contactId = person.promotedContactId,
                        text = newPost.text,
                        images = if (newPost.imagePrompt.isBlank()) {
                            emptyList()
                        } else {
                            listOf(
                                WxMomentImage(
                                    id = "wxni-refresh-" + (nowMillis.toString() + person.id + newPost.text.hashCode())
                                        .hashCode().toString(16),
                                    prompt = newPost.imagePrompt,
                                    declare = newPost.declare,
                                    // 视频版的朋友圈槽位落视频（generateMomentMedia 已支持）。
                                    type = if (normalizeTier(mediaTier) == WX_TIER_VIDEO) WX_MSG_VIDEO else WX_MSG_IMAGE,
                                ),
                            )
                        },
                        createdAtMillis = (nowMillis - (newPost.hoursAgo.coerceAtLeast(0.0) * 3_600_000.0).toLong()).coerceAtMost(nowMillis),
                        fromAi = true,
                        location = newPost.location.takeIf { it.isNotBlank() },
                    )
                    momentsUnread += 1
                } else {
                    updated = updated.copy(
                        moments = appendPersonMoment(
                            updated.moments,
                            WxMomentPost(
                                id = "wxnp-refresh-" + (nowMillis.toString() + person.id).hashCode().toString(16),
                                no = (updated.moments.maxOfOrNull { it.no } ?: 0) + 1,
                                contactId = "",
                                text = newPost.text,
                                images = if (newPost.imagePrompt.isBlank()) {
                                    emptyList()
                                } else {
                                    listOf(
                                        WxMomentImage(
                                            id = "wxni-refresh-" + (nowMillis.toString() + person.id + newPost.text.hashCode())
                                                .hashCode().toString(16),
                                            prompt = newPost.imagePrompt,
                                            declare = newPost.declare,
                                            type = if (normalizeTier(mediaTier) == WX_TIER_VIDEO) WX_MSG_VIDEO else WX_MSG_IMAGE,
                                        ),
                                    )
                                },
                                createdAtMillis = (nowMillis - (newPost.hoursAgo.coerceAtLeast(0.0) * 3_600_000.0).toLong()).coerceAtMost(nowMillis),
                                fromAi = true,
                                location = newPost.location.takeIf { it.isNotBlank() },
                            ),
                        ),
                    )
                }
            }
            // V6 §5.3：变化标记——三项没变沿用旧标记（不清，等用户看），四项全空置 null；
            // 心情 / 地点连刷几轮没看时保留**最早**那个旧值。
            if (moodChanged || moved || posted) anyChange = true
            val newMark = WxPersonChangeMark(
                fromMood = if (moodChanged) {
                    oldMark?.fromMood?.takeIf { it.isNotBlank() } ?: person.mood?.mood.orEmpty()
                } else {
                    oldMark?.fromMood.orEmpty()
                },
                fromPlace = if (moved) {
                    oldMark?.fromPlace?.takeIf { it.isNotBlank() } ?: person.placeName
                } else {
                    oldMark?.fromPlace.orEmpty()
                },
                newPosts = if (posted) (oldMark?.newPosts ?: 0) + 1 else oldMark?.newPosts ?: 0,
                atMillis = if (moodChanged || moved || posted) changeAt else oldMark?.atMillis ?: 0L,
            )
            updated.copy(changeMark = newMark.takeUnless { it.isEmpty })
        }
        // 作息镜像（2026-12-28）：转正者的 routine 是权威，覆盖写 contactDefaults（供仍在读
        // 那张表的提示词材料 / 住户分组使用）。
        return WechatContactMerge.withNearbyRoutineDefaults(
            data.copy(
                nearbyPeople = people,
                localEvents = events,
                nearbyRefreshedSegment = segment,
                moments = moments,
                momentsUnread = momentsUnread,
                nearbyChangeBarDismissed = if (anyChange) false else data.nearbyChangeBarDismissed,
            ),
        )
    }

    /** 追加一条陌生人朋友圈并执行 [PERSON_MOMENTS_CAP] 上限（新的保留，最旧的丢）。 */
    fun appendPersonMoment(existing: List<WxMomentPost>, post: WxMomentPost): List<WxMomentPost> =
        (existing + post).let { merged ->
            if (merged.size <= PERSON_MOMENTS_CAP) merged
            else merged.sortedByDescending { it.createdAtMillis }.take(PERSON_MOMENTS_CAP)
        }

    // ----------------------------------------------------------------------
    // 刷新变化提醒（V6 docs/WECHAT_NEARBY_V6_DESIGN.md §5.2–§5.5，纯函数供单测）
    // ----------------------------------------------------------------------

    /** 附近页刷新变化汇总（V6 §5.5）：从存档派生，不另存状态。 */
    data class NearbyChangeSummary(
        /** 心情变化人数（changeMark.fromMood 非空）。 */
        val moodChanged: Int = 0,
        /** 换地点人数（fromPlace 非空）。 */
        val moved: Int = 0,
        /** 新朋友圈总条数（newPosts 求和）。 */
        val newPosts: Int = 0,
    ) {
        val any: Boolean get() = moodChanged > 0 || moved > 0 || newPosts > 0
    }

    /** [WechatData] 里的变化汇总（附近页汇总条吃这一份）。 */
    fun nearbyChangeSummary(data: WechatData): NearbyChangeSummary {
        val marks = data.nearbyPeople.mapNotNull { it.changeMark }
        return NearbyChangeSummary(
            moodChanged = marks.count { it.fromMood.isNotBlank() },
            moved = marks.count { it.fromPlace.isNotBlank() },
            newPosts = marks.sumOf { it.newPosts },
        )
    }

    /** 刷新前的名单 + 本轮 updates → 本轮变化汇总（横幅预览用，V6 §5.7；不落档）。 */
    fun previewChangeSummary(before: List<WxNearbyPerson>, updates: Map<String, MoodUpdate>): NearbyChangeSummary {
        var mood = 0
        var moved = 0
        var posts = 0
        for (person in before) {
            val update = updates[person.id] ?: continue
            if (update.hasMood && !person.mood?.mood.isNullOrBlank() && update.mood != person.mood?.mood) mood++
            if (update.placeName.isNotBlank() && person.placeName.isNotBlank() && update.placeName != person.placeName) moved++
            if (update.post != null) posts++
        }
        return NearbyChangeSummary(mood, moved, posts)
    }

    /**
     * 汇总条 / 横幅的文案（V6 §5.5 / §5.7）：非零项用「 · 」连（缺项短句变体）；
     * 全零返回空串。前缀「本次刷新：」在词条里。
     */
    fun changeSummaryText(summary: NearbyChangeSummary): String {
        val parts = buildList {
            if (summary.moodChanged > 0) add(UiStrings.get(S.wx_nearby_change_part_mood, summary.moodChanged))
            if (summary.moved > 0) add(UiStrings.get(S.wx_nearby_change_part_move, summary.moved))
            if (summary.newPosts > 0) add(UiStrings.get(S.wx_nearby_change_part_posts, summary.newPosts))
        }
        if (parts.isEmpty()) return ""
        return UiStrings.get(S.wx_nearby_change_prefix) + parts.joinToString(" · ")
    }

    /** 点开该人的档案面板（V6 §5.4）：该人 changeMark 整个清掉。 */
    fun markChangeSeen(data: WechatData, personId: String): WechatData {
        if (data.nearbyPeople.none { it.id == personId && it.changeMark != null }) return data
        return data.copy(
            nearbyPeople = data.nearbyPeople.map {
                if (it.id == personId && it.changeMark != null) it.copy(changeMark = null) else it
            },
        )
    }

    /**
     * 打开该人的朋友圈页（V6 §5.4，按 personId 或 promotedContactId 找档案）：**只清该人的
     * newPosts**，心情 / 地点标记留着；清完全空则整标记置 null。
     */
    fun markMomentsSeen(
        data: WechatData,
        personId: String? = null,
        contactId: String? = null,
    ): WechatData {
        val target = data.nearbyPeople.firstOrNull {
            (personId != null && it.id == personId) || (contactId != null && it.promotedContactId == contactId)
        } ?: return data
        val mark = target.changeMark ?: return data
        if (mark.newPosts <= 0) return data
        val cleared = mark.copy(newPosts = 0)
        return data.copy(
            nearbyPeople = data.nearbyPeople.map {
                if (it.id == target.id) it.copy(changeMark = cleared.takeUnless { m -> m.isEmpty }) else it
            },
        )
    }

    /** 点汇总条（V6 §5.4）：**只隐藏汇总条**，不动任何人的卡片标记。 */
    fun dismissChangeBar(data: WechatData): WechatData =
        if (data.nearbyChangeBarDismissed) data else data.copy(nearbyChangeBarDismissed = true)

    // ----------------------------------------------------------------------
    // 档案合成（第 1/3 类转正后的正文注入条目；钩子 WechatModuleHooks.storyArchiveEntries 用）
    // ----------------------------------------------------------------------

    /**
     * 第 1 / 3 类的档案合成条目正文（V2 §5.3）：**只写明面与性格**——来意和秘密不进正文，
     * 避免正文 AI 替她说破（隐藏层走转正时的联系人 persona）。全空返回空串（调用方跳过该条）。
     */
    fun archiveEntryContent(person: WxNearbyPerson): String {
        val profile = person.profile
        val lines = buildList {
            if (person.gender.isNotBlank()) add("性别：${person.gender}")
            if (profile.signature.isNotBlank()) add("签名：${profile.signature}")
            if (profile.age > 0) add("年龄：${profile.age}") else if (profile.ageBand.isNotBlank()) add("年龄：${profile.ageBand}")
            if (profile.identity.isNotBlank()) add("身份：${profile.identity}")
            if (profile.appearance.isNotBlank()) add("外貌：${profile.appearance}")
            if (profile.figure.isNotBlank()) add("身材：${profile.figure}")
            if (profile.personality.isNotBlank()) add("性格：${profile.personality}")
            person.mood?.let { if (it.mood.isNotBlank()) add("心情：${it.mood}${it.reason.takeIf { r -> r.isNotBlank() }?.let { r -> "（$r）" }.orEmpty()}") }
            if (person.statusText.isNotBlank()) add("最近：${person.statusText}")
            person.recentNotes.take(2).forEach { add("近况：$it") }
        }
        return lines.joinToString("\n")
    }

    // ----------------------------------------------------------------------
    // JSON 协议（逐字段宽容读取，见 [WechatJson]；不再整块 DTO 解码）
    // ----------------------------------------------------------------------

    /**
     * 回复是不是一份可用的批量 JSON（runModuleTask 预设路径的 [WxModuleTask.validate] 用）：
     * 能抠出带非空 people 数组的 JSON 对象才算数。
     */
    fun hasPeoplePayload(reply: String): Boolean {
        val obj = replyJsonObject(reply) ?: return false
        val array = runCatching { obj["people"]?.jsonArray }.getOrNull() ?: return false
        return array.isNotEmpty()
    }

    /**
     * 回复是不是一份可用的扫描 JSON（[WxModuleTask.validate] 用）：能抠出带 characters 或
     * removed 数组的 JSON 对象才算数（两个都能给空数组 = 这本书没有角色）。
     */
    fun hasScanPayload(reply: String): Boolean {
        val obj = replyJsonObject(reply) ?: return false
        return runCatching { obj["characters"]?.jsonArray }.getOrNull() != null ||
            runCatching { obj["removed"]?.jsonArray }.getOrNull() != null
    }

    /**
     * 回复是不是一份可用的心情刷新 JSON：有 people / localEvents / knocks 任意一个键
     * 且非空数组即算数（氛围事件可给空数组，但那也是模型按协议出的）。
     */
    fun hasMoodPayload(reply: String): Boolean {
        val obj = replyJsonObject(reply) ?: return false
        return listOf("people", "localEvents", "knocks").any { key ->
            val array = runCatching { obj[key]?.jsonArray }.getOrNull()
            array != null
        }
    }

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
