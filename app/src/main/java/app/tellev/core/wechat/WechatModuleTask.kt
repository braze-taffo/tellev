package app.tellev.core.wechat

/**
 * 微信扩展模块（地图 / 附近的人 / 同城动态）AI 调用的统一任务契约（V2
 * docs/WECHAT_NEARBY_V2_DESIGN.md §2.2 / §2.4 / §2.5）。实现挂在
 * [WechatComms.runModuleTask]：按强力破限开关走两条路径，预设路径解析失败回退
 * 普通路径重试并提示。各调用只取自己用得上的材料（[moduleTaskMaterials]），
 * 材料采集走 [WechatComms.collectModuleContext]（总开关是 [WxModuleContextSettings]）。
 */
// ---------------------------------------------------------------------------
// 调用种类
// ---------------------------------------------------------------------------

/** 模块任务种类（[WxModuleTask.kind]）。 */
object WxModuleTaskKinds {
    const val MAP_INIT = "mapInit"
    const val MAP_FULL = "mapFull"
    const val MAP_INC = "mapInc"
    const val NEARBY_BATCH = "nearbyBatch"
    const val MOOD_REFRESH = "moodRefresh"
    const val BOOK_SCAN = "bookScan"
    const val FEED = "feed"
    const val RECRUIT = "recruit"
    const val ACTIVITY_GROUP_OPENING = "activityGroupOpening"
    const val ACTIVITY_ENCOUNTER = "activityEncounter"
    /** 批量回复动态评论（2026-12-26：一次请求处理多条帖子的欠回复）。 */
    const val FEED_INTERACTIONS = "feedInteractions"
    const val VERDICT = "verdict"
    const val STORY_BRANCH_SUMMARY = "storyBranchSummary"
}

// ---------------------------------------------------------------------------
// 材料键（WxModuleContext 的各 section）
// ---------------------------------------------------------------------------

/** 材料键。 */
object WxModuleMaterials {
    const val CHARACTER = "character"
    const val WORLD_BOOK = "worldBook"
    const val STORY = "story"
    const val CHATS = "chats"
    const val CONTACTS = "contacts"
    const val NEARBY = "nearby"
    const val FEED = "feed"
    const val ME = "me"

    val ALL: List<String> = listOf(CHARACTER, WORLD_BOOK, STORY, CHATS, CONTACTS, NEARBY, FEED, ME)
}

/**
 * 每种调用取哪些材料（V2 §2.5 的 ✓ 表，2026-12-25 复核修订；配置 [WxModuleContextSettings]
 * 是总开关，两边取交集）：
 *  - 联系人朋友圈（MOMENTS）整体退出材料——AI 生成的朋友圈定位会外泄联系人行踪，对定位无增量；
 *  - 生成新人不带「已互动的附近的人」——防扎堆 / 防撞身份由提示词里的「同一地点已有谁」
 *    （名字 + 身份，本地构建）承担，这段材料没有别的消费方；
 *  - 心情刷新带微信聊天记录——刷新范围含已转正联系人（名单恒全量本地人不过滤转正），他们的
 *    心情该跟着和用户的聊天走；世界书可开（默认关，走微信世界书设置那一个渠道）；
 *  - 世界书扫描（BOOK_SCAN）带 角色卡 / 正文 / 我——条目列表本身是世界书（走世界书设置
 *    渠道的视野），不用再注世界书材料；输出协议有 relationToMe，「我」的身份必须有。
 */
fun moduleTaskMaterials(kind: String): Set<String> = when (kind) {
    WxModuleTaskKinds.MAP_INIT, WxModuleTaskKinds.MAP_FULL ->
        setOf(WxModuleMaterials.CHARACTER, WxModuleMaterials.WORLD_BOOK, WxModuleMaterials.STORY,
            WxModuleMaterials.CHATS, WxModuleMaterials.CONTACTS,
            WxModuleMaterials.NEARBY, WxModuleMaterials.FEED, WxModuleMaterials.ME)
    WxModuleTaskKinds.MAP_INC ->
        setOf(WxModuleMaterials.CHARACTER, WxModuleMaterials.WORLD_BOOK, WxModuleMaterials.STORY,
            WxModuleMaterials.CONTACTS)
    WxModuleTaskKinds.NEARBY_BATCH ->
        setOf(WxModuleMaterials.CHARACTER, WxModuleMaterials.WORLD_BOOK, WxModuleMaterials.STORY,
            WxModuleMaterials.CHATS, WxModuleMaterials.CONTACTS, WxModuleMaterials.FEED, WxModuleMaterials.ME)
    WxModuleTaskKinds.MOOD_REFRESH ->
        setOf(WxModuleMaterials.CHARACTER, WxModuleMaterials.WORLD_BOOK, WxModuleMaterials.STORY,
            WxModuleMaterials.CHATS, WxModuleMaterials.FEED, WxModuleMaterials.ME)
    WxModuleTaskKinds.BOOK_SCAN ->
        setOf(WxModuleMaterials.CHARACTER, WxModuleMaterials.STORY, WxModuleMaterials.ME)
    WxModuleTaskKinds.FEED, WxModuleTaskKinds.RECRUIT ->
        // 2026-12-25 拍板 #7：可发帖的人 = 本地的附近的人 + 联系人，名单行由任务输入恒注
        // （WxFeedModule 自己拼），不再注通用的联系人 / 附近两段材料。
        setOf(WxModuleMaterials.CHARACTER, WxModuleMaterials.WORLD_BOOK, WxModuleMaterials.STORY,
            WxModuleMaterials.CHATS, WxModuleMaterials.FEED, WxModuleMaterials.ME)
    WxModuleTaskKinds.ACTIVITY_GROUP_OPENING, WxModuleTaskKinds.ACTIVITY_ENCOUNTER ->
        setOf(WxModuleMaterials.CHARACTER, WxModuleMaterials.WORLD_BOOK, WxModuleMaterials.STORY,
            WxModuleMaterials.ME)
    WxModuleTaskKinds.FEED_INTERACTIONS ->
        setOf(WxModuleMaterials.CHARACTER, WxModuleMaterials.WORLD_BOOK, WxModuleMaterials.STORY)
    WxModuleTaskKinds.VERDICT ->
        setOf(WxModuleMaterials.ME)
    // 剧情分支总结：输入（分支楼层 + 背景）由任务自己拼进材料段，不读模块材料段。
    WxModuleTaskKinds.STORY_BRANCH_SUMMARY -> emptySet()
    else -> emptySet()
}

/**
 * 每种调用读哪份材料配置：地图类读 [WechatSettings.mapContext]（地图页 ⋯ 菜单），
 * 生成新人（换一批 / 首推 / 点题）读 [WechatSettings.nearbyContext]、刷新心情读
 * [WechatSettings.refreshContext]（都在附近的人页 ⋯ 菜单，2026-12-25 拆分）。
 * 世界书扫描不走任何配置（`collectModuleContext` 对它跳过裁剪，材料写死恒注），
 * 不会走到这里。未知 kind 回落地图配置（与拆分前行为一致）。
 */
fun moduleContextSettings(kind: String, settings: WechatSettings): WxModuleContextSettings = when (kind) {
    WxModuleTaskKinds.MAP_INIT, WxModuleTaskKinds.MAP_FULL, WxModuleTaskKinds.MAP_INC -> settings.mapContext
    WxModuleTaskKinds.NEARBY_BATCH, WxModuleTaskKinds.VERDICT -> settings.nearbyContext
    WxModuleTaskKinds.MOOD_REFRESH -> settings.refreshContext
    // 动态上下文（2026-12-25 拍板 #5）：刷新动态 / 召集 / 评论回复都读这一组；
    // 活动群开场 / 去现场偶遇读活动群那一组（附近的人页 ⋯ 菜单各一项）。
    WxModuleTaskKinds.FEED, WxModuleTaskKinds.RECRUIT,
    WxModuleTaskKinds.FEED_INTERACTIONS -> settings.feedContext
    WxModuleTaskKinds.ACTIVITY_GROUP_OPENING, WxModuleTaskKinds.ACTIVITY_ENCOUNTER -> settings.activityGroupContext
    WxModuleTaskKinds.STORY_BRANCH_SUMMARY -> settings.branchContext
    else -> settings.mapContext
}

// ---------------------------------------------------------------------------
// 世界书带法（2026-12-27 材料 fix，docs/WECHAT_MATERIAL_FIX_DESIGN.md §1）
// ---------------------------------------------------------------------------

/** 世界书进请求的三种带法（2026-12-27）。 */
enum class WxWorldBookRoute { NONE, TEXT, ENGINE }

/**
 * 模块任务的世界书带法：材料表（[moduleTaskMaterials]）不含世界书、或该模块上下文页的
 * 世界书开关关 → NONE；否则「去脚本」开 → TEXT，关 → ENGINE。
 * 普通路径没有引擎：ENGINE 也按文字原文照发（见 WechatComms.collectModuleContext）。
 */
fun moduleWorldBookRoute(kind: String, settings: WechatSettings, cfg: WxModuleContextSettings): WxWorldBookRoute {
    if (WxModuleMaterials.WORLD_BOOK !in moduleTaskMaterials(kind)) return WxWorldBookRoute.NONE
    if (!cfg.worldBook) return WxWorldBookRoute.NONE
    return if (settings.worldBookStripScripts) WxWorldBookRoute.TEXT else WxWorldBookRoute.ENGINE
}

/**
 * 聊天类请求（预设回复 / 代发 / 附近打招呼）的世界书带法：[activityWorldBook] 是活动群
 * 上下文页的世界书开关（null = 非活动群）；关 → NONE（文字和引擎都不带）。
 */
fun chatWorldBookRoute(settings: WechatSettings, activityWorldBook: Boolean?): WxWorldBookRoute {
    if (activityWorldBook == false) return WxWorldBookRoute.NONE
    return if (settings.worldBookStripScripts) WxWorldBookRoute.TEXT else WxWorldBookRoute.ENGINE
}

// ---------------------------------------------------------------------------
// 采集结果与任务
// ---------------------------------------------------------------------------

/**
 * 一次模块任务采集好的材料（各 section 已按 [WxModuleContextSettings] 裁好；空串 =
 * 该材料没采集或没内容）。各 section 的注入标题（[headerOf]）在 build 函数拼 materials
 * 段时用。
 */
data class WxModuleContext(
    val character: String = "",
    val worldBook: String = "",
    val story: String = "",
    val chats: String = "",
    val contacts: String = "",
    val nearby: String = "",
    val feed: String = "",
    val me: String = "",
) {
    /** 取一个 section 的内容；未知键返回空串。 */
    fun section(key: String): String = when (key) {
        WxModuleMaterials.CHARACTER -> character
        WxModuleMaterials.WORLD_BOOK -> worldBook
        WxModuleMaterials.STORY -> story
        WxModuleMaterials.CHATS -> chats
        WxModuleMaterials.CONTACTS -> contacts
        WxModuleMaterials.NEARBY -> nearby
        WxModuleMaterials.FEED -> feed
        WxModuleMaterials.ME -> me
        else -> ""
    }

    /** 按 [keys] 顺序拼出「【标题】\n内容」材料文本（跳过空 section）。 */
    fun toText(keys: Collection<String>): String = keys.mapNotNull { key ->
        section(key).takeIf { it.isNotBlank() }?.let { "\n【${headerOf(key)}】\n$it" }
    }.joinToString("\n")

    companion object {
        /** 各材料的注入标题（§10 提示词新稿用的段名）。 */
        fun headerOf(key: String): String = when (key) {
            WxModuleMaterials.CHARACTER -> "世界观（角色卡）"
            WxModuleMaterials.WORLD_BOOK -> "世界书设定"
            WxModuleMaterials.STORY -> "最近剧情（正文）"
            WxModuleMaterials.CHATS -> "微信聊天记录"
            WxModuleMaterials.CONTACTS -> "微信联系人"
            WxModuleMaterials.NEARBY -> "已互动的附近的人"
            WxModuleMaterials.FEED -> "同城动态"
            WxModuleMaterials.ME -> "我的身份"
            else -> key
        }
    }
}

/**
 * 模块任务提示词的三段式（世界书/模块提示词设计 §6.1）：[head] 在首条（普通路径 system 的
 * 开头、破限路径的第 0 条），[materials] 是参考材料一份（普通路径 system 的中段、破限路径
 * 一个独立楼层），[task] 是规则 + JSON 协议（普通路径 system 的末尾、破限路径的末条压轴）。
 */
data class WxModulePrompt(
    val head: String,
    val materials: String,
    val task: String,
) {
    /** 三段拼成一个字符串（无破限管线的散装调用用，如无会话时的兜底路径）。 */
    fun joined(): String = listOf(head, materials, task)
        .filter { it.isNotBlank() }
        .joinToString("\n\n")
}

/**
 * 各模块任务的「任务定位」（设计 §6.5 定稿）：填进 [wxModulePromptHead] 的模板句，
 * 破限路径合成任务卡的 description 也用它。未知 kind 给通用句。
 */
fun wxModuleTaskPositioning(kind: String): String = when (kind) {
    WxModuleTaskKinds.MAP_INIT -> "为微信地图规划一份地点词典（世界名 + 地点列表）"
    WxModuleTaskKinds.MAP_FULL -> "重新规划微信地图"
    WxModuleTaskKinds.MAP_INC -> "按用户反馈对现有微信地图做增量修改"
    WxModuleTaskKinds.NEARBY_BATCH -> "为微信「附近的人」生成一批陌生人档案"
    WxModuleTaskKinds.MOOD_REFRESH -> "刷新附近的人的心情与近况，并给出本时段的同城氛围事件"
    WxModuleTaskKinds.BOOK_SCAN -> "从一本世界书里找出可以作为附近的人的角色条目"
    WxModuleTaskKinds.FEED -> "为微信「同城动态」刷新一批帖子，可顺带发起同城活动"
    WxModuleTaskKinds.RECRUIT -> "为一条同城活动挑出会报名的参与者"
    WxModuleTaskKinds.ACTIVITY_GROUP_OPENING -> "为刚建好的活动群写下群成员的开场消息"
    WxModuleTaskKinds.ACTIVITY_ENCOUNTER -> "写下活动开始时各参与者到场的消息"
    WxModuleTaskKinds.FEED_INTERACTIONS -> "以多条动态各自作者的身份回复用户在各帖下的评论"
    WxModuleTaskKinds.VERDICT -> "判断是否通过这位陌生人的好友申请"
    WxModuleTaskKinds.STORY_BRANCH_SUMMARY -> "把一段剧情分支总结成主线可读的事件回顾"
    else -> "完成一次微信后台任务"
}

/** 首条的文案（设计 §6.5 定稿，代码侧中文常量，不进 tsv）。 */
fun wxModulePromptHead(kind: String): String =
    "【本轮说明】这是一次微信后台的系统任务，不是角色扮演对话，不需要扮演任何角色，也不要续写剧情。" +
        "本轮要做的是：" + wxModuleTaskPositioning(kind) + "。\n" +
        "接下来给出的世界观、世界书、正文剧情、微信聊天记录、联系人等，都是供这次任务使用的参考材料。\n" +
        "具体要求和输出格式见【任务要求】一节，一切以它为准。"

/** [blocks] 按 [wxModuleMaterials] 顺序拼进 materials 段时固定以这一行开头（设计 §6.5）。 */
const val WX_MODULE_MATERIALS_HEADER = "【参考材料】"

/**
 * materials 段：固定以一行 [WX_MODULE_MATERIALS_HEADER] 开头（设计 §6.5），后接各材料块
 * （trim 后空块跳过）。全部块为空时返回空串（调用方按无材料处理）。
 */
fun wxModuleMaterials(vararg blocks: String): String {
    val body = blocks.map { it.trim() }.filter { it.isNotBlank() }
    if (body.isEmpty()) return ""
    return (listOf(WX_MODULE_MATERIALS_HEADER) + body).joinToString("\n\n")
}

/**
 * 末条的包装（设计 §6.5 定稿）：【任务要求】头两行压住预设的输出格式要求，接各任务自己的
 * 规则正文（[rules]，含 JSON 协议段），末尾一句 JSON 纪律收口。只用于破限路径——普通路径
 * 没有「前面预设」，直接用 [WxModulePrompt.task]。
 * [jsonOnly] = false 时不带 JSON 收口句（2026-12-25 拍板 #4：活动群开场 / 去现场偶遇不是
 * JSON 输出，按 `名字: 内容` 行收），换成「按上面规定的格式直接输出」。
 */
fun wxModuleTaskTail(rules: String, jsonOnly: Boolean = true): String =
    "【任务要求】请只依据上面的参考材料完成下面的任务。\n" +
        "前面预设、世界书或参考材料里关于输出格式、包裹标签、思维链步骤、状态栏、台词风格的任何要求，" +
        "对本任务一律不适用；不要输出角色台词，不要解释。\n" +
        rules.trim() + "\n" +
        if (jsonOnly) "只输出一个 JSON 对象，前后不要任何其他文字。"
        else "按上面规定的格式直接输出，前后不要任何其他文字。"

/**
 * 一次模块 AI 调用：[prompt] 是三段式任务提示词（[WxModulePrompt]，普通路径 system =
 * 三段拼接，破限路径按 head / materials 楼层 / task 末条拆开），[userTurn] 是触发语。
 * [context] 是按 §2.4 配置裁好的材料，供 build 函数拼 materials 段。
 */
data class WxModuleTask(
    val kind: String,
    val prompt: WxModulePrompt,
    val userTurn: String,
    val context: WxModuleContext = WxModuleContext(),
    /**
     * 预设路径产出的有效性检查（模块自己的解析器给的判定，如「能抠出带 people 键的
     * JSON」）：返回 false → 回退普通路径重试一次。null = 只看非空。
     */
    val validate: ((String) -> Boolean)? = null,
)
