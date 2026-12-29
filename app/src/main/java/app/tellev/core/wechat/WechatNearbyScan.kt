package app.tellev.core.wechat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 世界书扫描（找第 2 类「精心创建的角色」，V3 docs/WECHAT_NEARBY_V3_DESIGN.md §3，纯函数，JVM 可测）：
 * 只把视野内的条目（全量注入 = 全部非空条目；关键词模式 = 与聊天请求同一套判定命中的条目）
 * 发给 AI，识别角色并直接产出完整 v2 档案（与随机生成同一套结构化字段 + 朋友圈 4~6 条）。
 * 协议是「更新已有 + 新增新增」：已存在的角色按 entryId upsert，removed 里的删除。
 * [fingerprint] 是视野条目 id 集合的稳定哈希，用于进页时提示按钮闪烁（不自动发请求）。
 */
internal object WechatNearbyScan {

    /**
     * 条目装载预算（2026-12-25）：扫描不再有自己的截断/条数上限，条目行整体走
     * 微信世界书设置的 [WechatSettings.worldBookCharLimit]（与聊天注入【世界书设定】
     * 同一个可配置预算，数值与 [WechatSettings] 的默认 50000 保持一致）——装不下的条目
     * 经 [withinBudget] 本轮整条跳过。生产调用恒显式传参，这个默认只兜测试与未接线的调用点。
     */
    const val DEFAULT_CHAR_BUDGET = 50000

    /** 送进请求的一个条目。 */
    data class ScanEntry(
        val entryId: String,
        /** 条目名（comment 优先，其次第一个 key）——只是给模型的语境，识别结果以模型给的为准。 */
        val name: String = "",
        val content: String = "",
    )

    /** 已存在的世界书角色（提示词里让模型按现在的条目内容更新它们）。 */
    data class KnownCharacter(val entryId: String, val name: String)

    /** 识别出的一个角色条目：完整档案草稿（模块转成 [WxNearbyPerson]）。 */
    data class ScannedCharacter(val entryId: String, val draft: WechatNearbyGenerator.Draft) {
        val name: String get() = draft.name
    }

    /** 一次扫描的解析结果：要 upsert 的角色 + 要删的 entryId。 */
    data class ScanResult(
        val characters: List<ScannedCharacter> = emptyList(),
        val removed: List<String> = emptyList(),
        /** 因「已在附近的人里 / 已是联系人在档」被丢弃的条数（空结果文案据此区分「没角色」和「没新角色」）。 */
        val duplicates: Int = 0,
    )

    /**
     * 视野条目 id 集合的稳定哈希（V3 §3.2）：排序后拼接取 hash；空集合返回空串。
     * 多本书各算各的，记在各书的 [WxWorldBookScan.fingerprint] 里。
     */
    fun fingerprint(entryIds: Collection<String>): String =
        if (entryIds.isEmpty()) "" else entryIds.sorted().joinToString("\u0001").hashCode().toString(16)

    /** 扫描条目行格式（与 buildPrompt 的【条目】段逐字一致；预算装载按这一行的长度算）。 */
    private fun entryLine(entry: ScanEntry): String =
        "${entry.entryId} ｜ ${cleanCharacterName(entry.name).ifBlank { "（无名）" }} ｜ ${entry.content}"

    /**
     * 视野条目 → 扫描条目（材料 fix 2026-12-27）：先按 [stripScripts] 决定剥不剥脚本
     * （[WechatPromptKit.stripWorldScripts]，顺序与 WechatComms.buildWorldText 一致：先剥再
     * 宏展开）、再宏展开。[expand] 传 null = 不展开（单测 / 脏检查只看内容空不空）。
     * 剥空条目（纯脚本）整条丢弃——不进扫描请求、不占预算、也不进指纹 / pendingIds
     * （否则脏检查与落档指纹对不上，红点常亮）。
     */
    fun scanEntriesOf(
        entries: List<app.tellev.core.model.WorldBookEntry>,
        stripScripts: Boolean,
        expand: ((String) -> String)? = null,
    ): List<ScanEntry> = entries.mapNotNull { entry ->
        val raw = entry.content.trim()
        val stripped = if (stripScripts) WechatPromptKit.stripWorldScripts(raw) else raw
        // 剥空的条目（纯脚本）不进扫描、不占预算、不进指纹。
        if (stripped.isBlank()) return@mapNotNull null
        ScanEntry(
            entryId = entry.id,
            name = entry.comment.ifBlank { entry.keys.firstOrNull().orEmpty() },
            content = expand?.invoke(stripped) ?: stripped,
        )
    }

    /**
     * 脏检查用的视野条目 id（与 [scanEntriesOf] 同口径）：剥空条目不算进视野——
     * worldbookUnchanged / refreshWorldbookDirty 与扫描落档的指纹必须对同一批条目算，
     * 不然纯脚本条目会让红点永远亮着。
     */
    fun viewEntryIds(entries: List<app.tellev.core.model.WorldBookEntry>, stripScripts: Boolean): List<String> =
        entries.mapNotNull { entry ->
            val raw = entry.content.trim()
            val stripped = if (stripScripts) WechatPromptKit.stripWorldScripts(raw) else raw
            if (stripped.isBlank()) null else entry.id
        }

    /**
     * 条目按 [charBudget] **整条装载**（2026-12-25）：装不下的条目整条跳过、不留半条
     * （与 [WechatPromptKit.fitCharBudget] 的「首条独超截断」不同——半条角色转出来是残档），
     * 预算剩余继续给后面更小的条目；<=0 不限。调用方（[WxNearbyModule.scanWorldBooks]）
     * 用同一函数先算「本轮实际装载的条目」：指纹只记装载的，被预算挤掉的条目记进
     * [WxWorldBookScan.pendingIds]，红点保持亮、下一轮再扫到。
     */
    fun withinBudget(entries: List<ScanEntry>, charBudget: Int): List<ScanEntry> {
        if (charBudget <= 0) return entries
        var used = 0
        return entries.filter { entry ->
            val size = entryLine(entry).length
            if (used + size <= charBudget) {
                used += size
                true
            } else {
                false
            }
        }
    }

    /**
     * 扫描请求的提示词（请求 1：只初始化还没出现过的世界书新人）：输出完整 v2 档案与 moments；
     * 附「用户/主角的设定条目不是附近的人，不要选」的排除句，以及三组「已初始化跳过」名单：
     *  - [initialized]：本书已有附近档案的角色（含转正者），不要再输出；
     *  - [skipContactNames]：已是联系人且已有附近档案的人，不要再输出；
     *  - [linkableContacts]：现有联系人但还没有附近档案，若对应条目是角色可照常输出，程序会关联。
     * [extraContext] = 角色卡 / 最近剧情 / 我的身份三段材料（ctx.toText 出的整块文本）：
     * 条目列表本身就是世界书（视野走世界书设置，不另注世界书材料），但输出协议有
     * relationToMe、排除「用户 / 主角条目」也需要知道「我」是谁——没有这三段 AI 只能瞎编。
     * [placeNames] 地点名 → 类型注记（地图本地地点，与批量生成同一口径，2026-12-28）：
     * 世界书角色落档时也要有此刻地点与三档作息，location / home / work / hangouts 只能从这份
     * 词典里选，模块落档前再过一遍白名单。
     * [charBudget] = 微信世界书设置的字数预算（[WechatSettings.worldBookCharLimit]）：
     * 条目行经 [withinBudget] 整条装载，装不下的本轮跳过（与聊天注入同一个预算来源，
     * 但不留半条残档）；<=0 不限。
     */
    fun buildPrompt(
        bookName: String,
        entries: List<ScanEntry>,
        initialized: List<KnownCharacter> = emptyList(),
        skipContactNames: List<String> = emptyList(),
        linkableContacts: List<String> = emptyList(),
        extraContext: String = "",
        placeNames: Map<String, String> = emptyMap(),
        charBudget: Int = DEFAULT_CHAR_BUDGET,
        /** 头像提示词的输出写法（V5 §5.1：跟随「生成结果写法」设置，不再固定英文）。 */
        avatarFormat: String = WX_AVATAR_FORMAT_TAGS,
        /** 内容版本（2026-12-25 拍板 #1，同 [WechatNearbyGenerator.buildBatchPrompt].mediaTier）。 */
        mediaTier: String = WX_TIER_IMAGE,
    ): WxModulePrompt {
        val tier = normalizeTier(mediaTier)
        // head：三段式定稿模板（§6.5）+ 原开头三行（含书名，文本不改，只挪位置）；
        // 末尾追加生图规则引导（V5 §5.2：请求头部，不改默认文本；文字版没有媒体字段，整段不出现）。
        val head = buildString {
            append(wxModulePromptHead(WxModuleTaskKinds.BOOK_SCAN))
            append("\n\n下面是一本世界书《")
            append(bookName)
            append("》的全部条目。请找出其中「精心创建的角色条目」——")
            append("作者用心写的、有完整人设可以当角色扮演的那类条目（有名字、性格、经历、说话方式等），")
            appendLine("而不是普通的地名 / 物品 / 设定 / 组织 / 单句备忘。")
            if (tier != WX_TIER_TEXT) {
                append(
                    "输出里的 avatarPrompt / moments 的 " +
                        (if (tier == WX_TIER_VIDEO) "videoPrompt 都是生视频提示词：" else "imagePrompt 都是生图提示词：") +
                        WechatPromptKit.globalImageRuleNote("书里的设定条目") + "。\n",
                )
                append(WechatPromptKit.avatarFormatRule(avatarFormat))
            }
        }
        val materialText = buildString {
            if (extraContext.isNotBlank()) {
                appendLine(extraContext.trim())
                appendLine()
            }
            // 2026-12-28：地点词典（与批量生成同一份本地地点表）——扫描建档也要落地点/作息。
            if (placeNames.isNotEmpty()) {
                appendLine("【地点词典】（括号内是场所类型注记；location / home / work / hangouts 只写地名本身，不要带括号；")
                appendLine("home 只能选住宅类地点）")
                appendLine(
                    placeNames.entries.joinToString("、") { (name, note) ->
                        if (note.isBlank()) name else "$name（$note）"
                    },
                )
                appendLine()
            }
            appendLine("【条目】每行一条：entryId ｜ 名字 ｜ 正文")
            // 与聊天注入同一个预算来源：装不下的条目整条跳过（不留半条残档），预算剩余
            // 继续给后面更小的条目。
            for (entry in withinBudget(entries, charBudget)) {
                appendLine(entryLine(entry))
            }
            if (initialized.isNotEmpty()) {
                appendLine("【已在附近的人里、本次不要输出的角色】（下面这些从本书早期版本提取过，已经有附近档案；")
                appendLine("不要再列进 characters；已从世界书删除的条目仍可在 removed 里列出 id）")
                initialized.forEach { appendLine("- ${it.entryId}｜${it.name}") }
            }
            if (skipContactNames.isNotEmpty()) {
                appendLine("【已是联系人且已在附近档案中、本次不要输出的人物】")
                skipContactNames.forEach { appendLine("- $it") }
            }
            if (linkableContacts.isNotEmpty()) {
                appendLine("【现有联系人（尚无附近档案）】以下人物已是联系人但还没有附近档案；")
                appendLine("若世界书里有对应的角色条目，照常输出完整档案，程序会把它关联到联系人：")
                linkableContacts.forEach { appendLine("- $it") }
            }
        }
        val task = buildString {
            appendLine("【输出要求】characters 里给出每个角色条目的 entryId（必须来自上面）与它的人物本名 name。")
            appendLine("name 必须是角色在设定里的真实姓名（如「林芝夏」），不是条目名、标签或注释——")
            appendLine("不要带上「/深度」、深 4、关键词、括号注记等内容，也不要带 / ｜ 等分隔符；")
            appendLine("找不到一个明确人名就不要列这个条目。")
            appendLine("用户/主角的设定条目不是附近的人，不要选。")
            // 2026-12-28：地点/作息也进扫描档案（此前扫描落档的人没有地点，附近页恒显示「未知地点」）。
            if (placeNames.isNotEmpty()) {
                appendLine("location / home / work / hangouts 从【地点词典】选地名（home 必须选住宅类地点），")
                appendLine("没有合适的留空，不要自造地名；homeStatus / workStatus / hangoutStatus 各一句短文案（可空）。")
            } else {
                appendLine("location / home / work / hangouts 一律留空（本轮没有地点词典）。")
            }
            appendLine("【输出】只输出一个 JSON 对象：")
            if (tier == WX_TIER_TEXT) {
                appendLine("{\"characters\":[{\"entryId\",\"name\",\"gender\",")
            } else {
                appendLine("{\"characters\":[{\"entryId\",\"name\",\"gender\",\"avatarPrompt\",")
            }
            appendLine("\"profile\":{\"signature\",\"age\",\"identity\",\"appearance\",\"figure\",\"personality\",")
            appendLine("\"speechStyle\",\"catchphrase\",\"addressing\",\"replyRhythm\",\"textHabit\",\"relations\",\"relationToMe\",\"bio\",")
            appendLine("\"hidden\":{\"jobReal\",\"economy\",\"hobbies\",\"loveStatus\",\"schedule\",\"socialClass\",")
            appendLine("\"intent\",\"intentDetail\",\"secret\",\"weakness\"}},")
            appendLine("\"location\",\"home\",\"work\",\"hangouts\",\"homeStatus\",\"workStatus\",\"hangoutStatus\",")
            appendLine(
                when (tier) {
                    WX_TIER_TEXT -> "\"moments\":[{\"text\",\"hoursAgo\",\"location\"}]}],"
                    WX_TIER_VIDEO -> "\"moments\":[{\"text\",\"hoursAgo\",\"videoPrompt\",\"declare\",\"location\"}]}],"
                    else -> "\"moments\":[{\"text\",\"hoursAgo\",\"imagePrompt\",\"declare\",\"location\"}]}],"
                },
            )
            appendLine("\"removed\":[\"entryId\"]}")
            appendLine("profile 各字段的含义与陌生人批量生成协议相同；moments 每人 4~6 条、按时间倒序。")
        }
        return WxModulePrompt(
            head = head,
            materials = wxModuleMaterials(materialText),
            task = task,
        )
    }

    /**
     * 解析扫描回复：entryId 必须在 [validEntryIds] 里且不在 [excludedEntryIds]（已初始化的世界书角色）；
     * [excludedNames]（用户昵称 / 正文主角 / 已有联系人且已有附近档案的名字）里的名字整条丢弃；
     * 解析后先按 name 去重（保留首个 entryId，同名条目不建两个人）。
     */
    fun parseReply(
        reply: String,
        validEntryIds: Set<String> = emptySet(),
        excludedNames: Set<String> = emptySet(),
        excludedEntryIds: Set<String> = emptySet(),
        /** 解析兜底的内容版本（2026-12-25 拍板 #1）：文字版把媒体字段置空，见 draftFromJson。 */
        mediaTier: String = WX_TIER_IMAGE,
    ): ScanResult {
        val stripped = reply.replace(Regex("```(?:json)?", RegexOption.IGNORE_CASE), "").trim()
        val root = runCatching { Json.parseToJsonElement(stripped) }.getOrNull() ?: return ScanResult()
        val array: JsonArray = runCatching {
            when (root) {
                is JsonObject -> root["characters"]?.jsonArray
                is JsonArray -> root
                else -> null
            }
        }.getOrNull() ?: JsonArray(emptyList())
        val excluded = excludedNames.map(::normalizeName).toSet()
        val seenIds = mutableSetOf<String>()
        val seenNames = mutableSetOf<String>()
        val characters = mutableListOf<ScannedCharacter>()
        // 因「已在档」被丢弃的条数（entryId 非法 / 解析失败这类解析噪音不算）。
        var duplicates = 0
        for (element in array) {
            val obj = runCatching { element.jsonObject }.getOrNull() ?: continue
            val entryId = obj["entryId"]?.jsonPrimitive?.content?.trim().orEmpty()
            if (entryId.isEmpty() || entryId !in validEntryIds) continue
            if (entryId in excludedEntryIds) {
                duplicates++
                continue
            }
            if (entryId in seenIds) continue
            val draft = WechatNearbyGenerator.draftFromJson(obj, mediaTier) ?: continue
            val name = normalizeName(draft.name)
            if (name in excluded || name in seenNames) {
                duplicates++
                continue
            }
            seenIds += entryId
            seenNames += name
            characters += ScannedCharacter(entryId, draft)
        }
        val removed = mutableListOf<String>()
        runCatching { (root as? JsonObject)?.get("removed")?.jsonArray }.getOrNull()?.forEach { element ->
            val id = runCatching { element.jsonPrimitive.content.trim() }.getOrNull().orEmpty()
            if (id.isNotEmpty() && id in validEntryIds && id !in removed) removed += id
        }
        return ScanResult(characters, removed, duplicates)
    }

    /**
     * 世界书条目名 / 模型给出的名字 → 人物本名：去掉条目常带的「/深度」「|关键词」「（注记）」等尾巴。
     * 例如「林芝夏/深度」→「林芝夏」。只切分隔符与括号注记，保留中文名里的「·」（如「艾米莉·王」）。
     */
    fun cleanCharacterName(raw: String): String {
        var s = raw.trim().trim('"', '“', '”', ' ')
        if (s.isEmpty()) return ""
        // 整个名字被括号 / 书名号包起来时先剥壳（如「【林芝夏】」），保留后面的注记待下面切掉。
        val pairs = listOf('【' to '】', '[' to ']', '《' to '》', '「' to '」', '（' to '）', '(' to ')')
        for ((open, close) in pairs) {
            if (s.startsWith(open)) {
                val end = s.indexOf(close)
                if (end > 0) {
                    val inner = s.substring(1, end).trim()
                    if (inner.isNotEmpty()) s = inner + s.substring(end + 1)
                }
            }
        }
        val cut = s.indexOfAny(charArrayOf('/', '／', '|', '｜', '（', '(', '【', '['))
        if (cut >= 0) s = s.substring(0, cut)
        return s.trim().trim('【', '】', '[', ']', '《', '》', '「', '」', '"', '“', '”', ' ').trim()
    }

    /** 合格的角色名：非空、不含 `{{…}}` 宏占位（{{user}} / {{char}} 条目不是附近的人）。 */
    internal fun isPersonName(name: String): Boolean =
        name.isNotBlank() && !name.contains("{{") && !name.contains("}}")

    internal fun normalizeName(name: String): String = name.trim().replace(Regex("\\s+"), "")
}