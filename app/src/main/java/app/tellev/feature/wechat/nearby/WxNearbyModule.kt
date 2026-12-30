package app.tellev.feature.wechat.nearby

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.wechat.WechatContactMerge
import app.tellev.core.wechat.WechatGreetingOps
import app.tellev.core.wechat.WechatLocationOps
import app.tellev.core.wechat.NearbyChatStore
import app.tellev.core.wechat.WX_CHAT_SINGLE
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WechatNearbyGenerator
import app.tellev.core.wechat.WechatNearbyScan
import app.tellev.core.wechat.WechatNearbyKnock
import app.tellev.core.wechat.WechatRoutine
import app.tellev.core.wechat.WechatTimeFormat
import app.tellev.core.wechat.WX_MEDIA_PENDING
import app.tellev.core.wechat.WX_MSG_IMAGE
import app.tellev.core.wechat.WX_MSG_VIDEO
import app.tellev.core.wechat.WX_TIER_IMAGE
import app.tellev.core.wechat.WX_TIER_VIDEO
import app.tellev.core.wechat.WX_TIME_UNSYNCED
import app.tellev.core.wechat.wxTimeKnown
import app.tellev.core.wechat.WxModuleMaterials
import app.tellev.core.wechat.WxModuleTask
import app.tellev.core.wechat.WxModuleTaskKinds
import app.tellev.core.wechat.contactPromptName
import app.tellev.core.wechat.moduleTaskMaterials
import app.tellev.core.wechat.normalizeTier
import app.tellev.core.wechat.map.WxMapPlaceTypes
import app.tellev.core.wechat.WxNearbyPerson
import app.tellev.core.wechat.WxWorldBookRef
import app.tellev.core.wechat.WxWorldBookScan
import app.tellev.feature.wechat.WxModuleHost
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 附近的人模块状态与动作宿主（V3 docs/WECHAT_NEARBY_V3_DESIGN.md）。
 * 页面零自动刷新，一切由用户手动触发。统一成两个请求：
 *  - 请求 2（增量刷新）：心情刷新覆盖所有未转正的本地人（含未转正的世界书角色），
 *    更新心情 / 状态 / 最近小动态 / 敲门 / 空位置补地点 / 朋友圈追加；
 *  - 请求 1（初始化新人）：随机批量生成（含内嵌敲门）或世界书扫描新增（只补还没出现过的角色）；
 *  两个按钮都并发发出「请求 2 + 请求 1」，各自成功部分照常保留、失败各自报错：
 *  - [openNearby] 只做本地数据整理 + 世界书指纹比对（[worldbookDirty] 让按钮闪烁），不发请求；
 *  - 「刷新随机陌生人」= 请求 2（强制全量）并发 随机批量生成新人；
 *  - 「刷新世界书陌生人」= 请求 2（强制全量）并发 按视野（全量 / 关键词）扫描世界书新人；
 *  - 首次空池只发一次生成请求（新人 + 心情 + 朋友圈 + 敲门一次全齐）。
 * AI 调用走 [WxModuleHost.comms] 的 `runModuleTask`；提示词与解析都在 core/wechat 的纯函数里。
 */
/** 确认层里「全部保留」时自动打的标签（V2 §9.3：规则只有一条——有标签就不刷）。 */
internal const val WX_NEARBY_KEEP_TAG = "保留"

/** 确认层可列的人（V2 §9.3）：本地、非世界书角色、非用户创建、未转正。 */
internal fun nearbyRefreshCandidates(data: WechatData): List<WxNearbyPerson> =
    data.nearbyPeople.filter {
        it.region.isBlank() && it.worldBookRef == null && it.source != "user" && it.promotedContactId == null
    }

/** 确认层的默认勾选（勾 = 保留）：聊过或有标签的人（V2 §9.3）。 */
internal fun nearbyRefreshDefaultKept(candidates: List<WxNearbyPerson>): Set<String> =
    candidates.filter { it.interacted || it.tags.isNotEmpty() }.map { it.id }.toSet()

/**
 * 确认后自动打「保留」标签的：被保留、原本既没互动又没标签的（下次默认继续保留）。
 * 用户手动删过「保留」（[WxNearbyPerson.keepSuppressed]）的人不再自动补（2026-12-28）。
 */
internal fun nearbyRefreshAutoKeepTags(candidates: List<WxNearbyPerson>, kept: Set<String>): Set<String> =
    candidates.filter { it.id in kept && !it.interacted && it.tags.isEmpty() && !it.keepSuppressed }
        .map { it.id }.toSet()

/** 时间快进控件的默认时长（分钟；V4 §1.1：滚轮默认停在 1:00）。 */
internal const val WX_NEARBY_DEFAULT_ELAPSED_MINUTES = 60L

/**
 * 【各处住着谁】的住户聚合（V6 docs/WECHAT_NEARBY_V6_DESIGN.md §1.3，纯函数供单测）：
 * 按**住处**分组（附近的人 routine.home / 联系人 contactDefaults.home / myHomes 的「我（用户）」），
 * 同名成员去重，只列有住户的本地地点。返回 住户表（地点名 → 「名字（身份）」）与 地点类型表
 * （地点名 → type；独栋判定与封顶都要用）。
 */
internal fun householdsOf(data: WechatData): Pair<Map<String, List<String>>, Map<String, String>> {
    val map = data.map ?: return emptyMap<String, List<String>>() to emptyMap()
    val placeTypes = map.places.filter { it.region.isBlank() }.associate { it.name to it.type }
    val households = LinkedHashMap<String, LinkedHashSet<String>>()
    fun add(home: String, member: String) {
        if (home.isBlank() || home !in placeTypes) return
        households.getOrPut(home) { LinkedHashSet() } += member
    }
    for (person in data.nearbyPeople) {
        person.routine?.home?.takeIf { it.isNotBlank() }?.let { home ->
            val identity = person.profile.identity.takeIf { it.isNotBlank() }
            add(home, if (identity != null) "${person.name}（$identity）" else person.name)
        }
    }
    for (contact in data.contacts) {
        // 2026-12-28 单源：有附近档案的人以档案 routine 为准，否则读 contactDefaults。
        val home = WechatGreetingOps.linkedNearbyPerson(data, contact)?.routine?.home
            ?.takeIf { it.isNotBlank() }
            ?: map.contactDefaults[contact.id]?.home?.takeIf { !it.isNullOrBlank() }
        home?.let {
            val rel = contact.relation.takeIf { it.isNotBlank() }
            val name = contactPromptName(contact)
            add(it, if (rel != null) "$name（$rel）" else name)
        }
    }
    map.myHomes.forEach { add(it, "我（用户）") }
    return households.mapValues { it.value.toList() } to placeTypes
}

// ----------------------------------------------------------------------
// 附近页分类过滤（V5 §3.1：现算不落档，纯函数供单测）
// ----------------------------------------------------------------------

internal const val NEARBY_CAT_ALL = "all"
internal const val NEARBY_CAT_NEW = "new"
internal const val NEARBY_CAT_CHATTED = "chatted"
internal const val NEARBY_CAT_NEW_GREETING = "new_greeting"
internal const val NEARBY_CAT_AWAITING = "awaiting"
internal const val NEARBY_CAT_PROMOTED = "promoted"

/** 分类下的人数（chips 上的角标数；按列表口径去重后统计）。 */
internal fun nearbyCategoryCounts(data: WechatData, people: List<WxNearbyPerson>): Map<String, Int> = mapOf(
    NEARBY_CAT_NEW to people.count { it.isNew },
    NEARBY_CAT_CHATTED to people.count { nearbyHasReplied(data, it) },
    NEARBY_CAT_NEW_GREETING to people.count { nearbyIsNewGreeting(data, it) },
    NEARBY_CAT_AWAITING to people.count { nearbyAwaitingReply(data, it) },
    NEARBY_CAT_PROMOTED to people.count { it.promotedContactId != null },
)

/**
 * 「聊过」：user 至少回过一条——打招呼会话里有我发的消息，或转正后正式私聊里有我发的消息。
 * 只被敲门/招呼命中过、还没回过的不算（那些归「新招呼」）。口径收在 core 的
 * [WechatGreetingOps.hasRepliedGreeting]，这里只做委托（禁止两份实现）。
 */
internal fun nearbyHasReplied(data: WechatData, person: WxNearbyPerson): Boolean =
    WechatGreetingOps.hasRepliedGreeting(data, person)

/**
 * 「新招呼」：对方打过招呼、user 一条没回过（回了就归「聊过」），且**还没看过**
 * （有未读对方消息或敲门未看）；已转正的不算。
 * 2026-12-27 口径修正：进过临时会话（markKnockSeen 拉满已读）即不再算新招呼，
 * 与未读角标 / 顶部敲门横幅「看过即清」一致；进去看完没回的归「待回复」标签
 * （[nearbyAwaitingReply]，只是标签，不是过滤分类）。
 */
internal fun nearbyIsNewGreeting(data: WechatData, person: WxNearbyPerson): Boolean =
    !nearbyHasReplied(data, person) && nearbyHasUnread(data, person)

/**
 * 「待回复」：对方打过招呼、user 还没回，但已经把招呼看过了（新招呼看过后剩下的状态）。
 * 2026-12-28 起既是卡片名称旁的灰色标签，也是独立过滤分类（新招呼看完没回就落到这里）；
 * 会话已结束（拒绝/拒加好友）的不算。
 */
internal fun nearbyAwaitingReply(data: WechatData, person: WxNearbyPerson): Boolean =
    person.promotedContactId == null &&
        person.greetedMe &&
        !nearbyHasReplied(data, person) &&
        !nearbyIsNewGreeting(data, person) &&
        NearbyChatStore.view(data, person.id)?.ended != true

/**
 * 卡片 / 档案面板 / 联系人资料页共用的状态标签（2026-12-28 单源化）。
 * 渲染顺序固定：好友 | N 条新招呼 | N 条新回复 | 待回复 | 聊过 | 世界书 | 新朋友圈 ×N。
 */
internal data class WxNearbyTagState(
    /** 已转正 → 「好友」。 */
    val promoted: Boolean = false,
    /** worldBookRef != null → 「世界书」。 */
    val worldBook: Boolean = false,
    /** 没回过 && 未看 → 「N 条新招呼」（红）。 */
    val newGreetingCount: Int = 0,
    /** 未读 > 0 且（已转正 || 已回过）→ 「N 条新回复」（蓝）。 */
    val newReplyCount: Int = 0,
    /** 看过没回 → 「待回复」（灰）。 */
    val awaitingReply: Boolean = false,
    /** 回过 → 「聊过」（灰）。 */
    val hasReplied: Boolean = false,
    /** tags 含「保留」（2026-12-28 从「我的标签」行挪到状态标签行，可点 × 删除）。 */
    val keep: Boolean = false,
    /** changeMark.newPosts → 「新朋友圈 +N」。 */
    val newPosts: Int = 0,
)

/** [WxNearbyTagState] 的现算（纯函数，卡片 / 档案面板 / 联系人资料页同吃这一份）。 */
internal fun wxNearbyTagState(data: WechatData, person: WxNearbyPerson): WxNearbyTagState {
    val promoted = person.promotedContactId != null
    val replied = nearbyHasReplied(data, person)
    val greetingCount = if (nearbyIsNewGreeting(data, person)) {
        maxOf(1, WechatGreetingOps.unreadGreetingCount(data, person.id))
    } else {
        0
    }
    // 「新回复」：未读 > 0 且（已转正 || 已回过）。转正后不管我在正式私聊里发没发过，
    // 对方再发来都不该算「招呼」——读正式单聊 unread（打开会话时清零，手动读口径一致）；
    // 未转正且回过 → 读打招呼会话未读。
    val unread = if (promoted) {
        data.chats.firstOrNull { it.type == WX_CHAT_SINGLE && it.contactId == person.promotedContactId }
            ?.unread ?: 0
    } else {
        WechatGreetingOps.unreadGreetingCount(data, person.id)
    }
    return WxNearbyTagState(
        promoted = promoted,
        worldBook = person.worldBookRef != null,
        newGreetingCount = greetingCount,
        newReplyCount = if (unread > 0 && (promoted || replied)) unread else 0,
        awaitingReply = nearbyAwaitingReply(data, person),
        hasReplied = replied,
        keep = WX_NEARBY_KEEP_TAG in person.tags,
        newPosts = person.changeMark?.newPosts ?: 0,
    )
}

/** 「有新消息」（聊过 chip 的红点口径）：打招呼会话有没看过的对方消息，或敲门还没看过。 */
internal fun nearbyHasUnread(data: WechatData, person: WxNearbyPerson): Boolean {
    // 已转正的人不吃打招呼通道（同 applyKnockEvents 口径）：历史误落的未读不再顶红点。
    if (person.promotedContactId != null) return false
    return WechatGreetingOps.unreadGreetingCount(data, person.id) > 0 ||
        NearbyChatStore.view(data, person.id)?.knockSeen == false
}

/**
 * 「聊过」chip 的红点口径（2026-12-28 用户反馈修正）：只数**回过消息的人**发来的新消息——
 * 未转正读打招呼会话未读，转正读正式单聊 unread，与卡片「N 条新回复」蓝标同源
 * （[wxNearbyTagState]），转正好友来消息同样点亮。
 * 没回过的人的未读归「新招呼」chip（它的数字已提示），不再在「聊过」上重复点亮——
 * 修正前用的是全局 [nearbyHasUnread]，导致「新招呼」里的人顶亮「聊过」红点、
 * 点进「聊过」却没有任何待回的人（用户 2026-12-28 实报）。
 */
internal fun nearbyChattedNewReplyCount(data: WechatData, people: List<WxNearbyPerson>): Int =
    people.count { person ->
        val tags = wxNearbyTagState(data, person)
        tags.hasReplied && tags.newReplyCount > 0
    }

/** 人是否落在分类里（[NEARBY_CAT_ALL] 与未知值恒真）。 */
internal fun nearbyInCategory(data: WechatData, person: WxNearbyPerson, category: String): Boolean =
    when (category) {
        NEARBY_CAT_NEW -> person.isNew
        NEARBY_CAT_CHATTED -> nearbyHasReplied(data, person)
        NEARBY_CAT_NEW_GREETING -> nearbyIsNewGreeting(data, person)
        NEARBY_CAT_AWAITING -> nearbyAwaitingReply(data, person)
        NEARBY_CAT_PROMOTED -> person.promotedContactId != null
        else -> true
    }

/**
 * 心情刷新的待刷新名单（2026-12-28 AI 全权化）：**恒全量本地人**（转正联系人也刷、雾团不含），
 * 不再按刷新段过滤——变不变由 AI 按时间推进裁量（docs/WECHAT_NEARBY_MOOD_AI_REFRESH_DESIGN.md）。
 * [excludePersonIds] = 排除名单（串行分支的本轮新人——自带首帧心情，不该被二次覆盖），
 * 直接不进请求，不走「刷了再丢弃」。
 */
internal fun nearbyMoodRefreshTargets(
    data: WechatData,
    excludePersonIds: Set<String> = emptySet(),
): List<WxNearbyPerson> =
    data.nearbyPeople.filter { it.region.isBlank() && it.id !in excludePersonIds }

internal class WxNearbyModule(private val host: WxModuleHost) {

    /** 刷新 / 生成中的 busy 态（附近页两个按钮共用；生成中禁重复触发）。 */
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy

    /** 世界书视野变了（指纹与上次扫描记录对不上）：按钮②闪烁，提醒用户可刷（V3 §3.2）。 */
    private val _worldbookDirty = MutableStateFlow(false)
    val worldbookDirty: StateFlow<Boolean> = _worldbookDirty

    // ------------------------------------------------------------------
    // 对外动作（UI 按这些签名绑定）
    // ------------------------------------------------------------------

    /**
     * 进附近的人页（V3 §1.1）：只做本地数据整理（名字清洗、世界书指纹比对），
     * **不**自动重扫 / 自动首批 / 自动心情刷新——一切由用户点按钮触发。
     * 顺带清掉地图右上角「附近的人」胶囊的闪烁引导（引导使命完成）。
     */
    fun openNearby() {
        host.scope.launch {
            if (host.data.value.nearbyHint) {
                host.updatePhone { it.copy(nearbyHint = false) }
            }
            if (host.sessionId.value.isNullOrBlank()) return@launch
            runCatching { normalizeWorldBookNames() }
            // 旧档 / 删联系人后的悬空转正标记：进页自愈（解绑成普通陌生人，档案头像保留）。
            runCatching {
                val current = host.data.value
                if (WechatContactMerge.detachMissingContacts(current) != current) {
                    host.updatePhone { WechatContactMerge.detachMissingContacts(it) }
                }
            }
            refreshWorldbookDirty()
        }
    }

    /**
     * 首次空池生成（V3 §1.4）：只发**一次**生成请求——新人（含初始心情、朋友圈、内嵌敲门）
     * 一次全齐，不弹确认层。失败报错、页面保持空态。
     */
    fun firstBatch() = launchBusy {
        if (!requireSession()) return@launchBusy
        val data = host.data.value
        if (!data.timeSynced) {
            host.reportError(UiStrings.get(S.wx_nearby_error_time))
            return@launchBusy
        }
        val generated = generateBatch(
            WechatNearbyGenerator.FIRST_BATCH_MIN..WechatNearbyGenerator.FIRST_BATCH_MAX,
            includeKnocks = true,
        ) ?: return@launchBusy
        appendPeople(generated.people)
        applyNewKnocks(generated.knocks)
        ensureMinKnocks()
    }

    /**
     * 「刷新随机陌生人」（V3 §1.2 / §2.3）：[dropIds] = 确认层里没勾「保留」的人；
     * [autoTagIds] = 勾了保留、原本既没互动又没标签的人（自动打 [WX_NEARBY_KEEP_TAG]）。
     * 并发发出两个请求（各自成功部分照常保留、失败各自报错）：
     *  ① 请求 2：心情刷新（老人：心情 / 近况 / 敲门 / 朋友圈追加，**忽略刷新段强制全量**）；
     *  ② 请求 1：批量生成（新人 + 内嵌敲门）→ 成功后才删勾掉的人（连打招呼记录）、打保留标签、加新人。
     * 生成失败 → 已落的心情刷新保留，不删不加。[elapsedMinutes] = 时间快进（V4 §1，弹窗选）。
     * [refreshMoodsToo] = 弹窗复选「同时刷新附近人状态」（V5 §3.2，默认勾）；不勾 → 只建人不刷心情。
     */
    fun refreshRandom(
        dropIds: Set<String> = emptySet(),
        autoTagIds: Set<String> = emptySet(),
        elapsedMinutes: Long = WX_NEARBY_DEFAULT_ELAPSED_MINUTES,
        refreshMoodsToo: Boolean = true,
    ) = launchBusy {
        if (!requireSession()) return@launchBusy
        val data = host.data.value
        if (!data.timeSynced) {
            host.reportError(UiStrings.get(S.wx_nearby_error_time))
            return@launchBusy
        }
        // 地图没初始化就不必先花调用：直接报错（两条请求都缺地图）。
        if (data.map == null) {
            host.reportError(UiStrings.get(S.wx_nearby_error_no_map))
            return@launchBusy
        }
        // V4 §1.3：确认弹窗选「过去了多久」→ targetTime 贯穿本轮请求与落库，不先改钟。
        val targetTime = data.nowMillis + elapsedMinutes.coerceAtLeast(0L) * 60_000L
        val serial = serialRefresh()
        val segment = WechatTimeFormat.nearbySegmentKey(targetTime)
        // 并发（旧默认）：请求 1（心情刷新）与请求 2（生成新人）同时发，两路都回来再落库。
        val generated: GeneratedBatch? = if (!serial) {
            var batchResult: GeneratedBatch? = null
            var moodResult: Long? = null
            if (refreshMoodsToo) {
                coroutineScope {
                    // 未保留名单（dropIds）排除出心情刷新：并发时人还没删，不排除的话
                    // 提示词名单 / 敲门候选仍会带上他们，生成成功后再被删——白花一次调用。
                    val mood = async { refreshMoods(targetTime = targetTime, excludePersonIds = dropIds) }
                    val batch = async {
                        generateBatch(
                            WechatNearbyGenerator.REFRESH_MIN..WechatNearbyGenerator.REFRESH_MAX,
                            includeKnocks = true,
                            targetTime = targetTime,
                        )
                    }
                    moodResult = mood.await()
                    batchResult = batch.await()
                }
            } else {
                batchResult = generateBatch(
                    WechatNearbyGenerator.REFRESH_MIN..WechatNearbyGenerator.REFRESH_MAX,
                    includeKnocks = true,
                    targetTime = targetTime,
                )
            }
            // 任一请求有成功部分才回写时钟（全失败不动钟）；AI 回传优先、缺省至少快进所选时长。
            if (moodResult != null || batchResult != null) {
                advanceClock(targetTime, maxOf(moodResult ?: WX_TIME_UNSYNCED, batchResult?.currentDatetimeMillis ?: WX_TIME_UNSYNCED))
            }
            batchResult
        } else {
            // 串行（新默认，2026-12-25）：先创建人并落库，再刷心情——心情刷新看得到刚建的人，
            // 同一时刻只有一个 LLM 请求在跑；刷心情排除本轮新人（V5 §3.2：他们自带首帧心情）。
            val batchResult = generateBatch(
                WechatNearbyGenerator.REFRESH_MIN..WechatNearbyGenerator.REFRESH_MAX,
                includeKnocks = true,
                targetTime = targetTime,
            )
            if (batchResult != null) {
                host.updatePhone { current -> appendRefreshedPeople(current, dropIds, autoTagIds, batchResult.people) }
            }
            val moodResult = if (refreshMoodsToo) {
                refreshMoods(
                    targetTime = targetTime,
                    excludePersonIds = batchResult?.people?.mapTo(HashSet()) { it.id } ?: emptySet(),
                )
            } else {
                null
            }
            if (moodResult != null || batchResult != null) {
                advanceClock(targetTime, maxOf(moodResult ?: WX_TIME_UNSYNCED, batchResult?.currentDatetimeMillis ?: WX_TIME_UNSYNCED))
            }
            batchResult
        }
        if (generated == null) {
            ensureMinKnocks()
            return@launchBusy
        }
        if (serial) {
            // 人已经在串行分支里落库（心情刷新要先看到他们）；这里只补标签。
            if (autoTagIds.isNotEmpty()) {
                host.updatePhone { current -> appendRefreshedPeople(current, emptySet(), autoTagIds, emptyList()) }
            }
        } else {
            host.updatePhone { current -> appendRefreshedPeople(current, dropIds, autoTagIds, generated.people) }
        }
        applyNewKnocks(generated.knocks, segment)
        ensureMinKnocks()
        // 头像 / 配图后台生成，不等生图完才放 busy（图槽自己转圈）。
        launchMediaWork {
            generateAvatars(generated.people)
            generateMomentMediaFor(generated.people)
        }
    }

    /** 刷新后落库：删掉要换掉的人、给自动保留的人打标签、追加新人。 */
    private fun appendRefreshedPeople(
        current: WechatData,
        dropIds: Set<String>,
        autoTagIds: Set<String>,
        people: List<WxNearbyPerson>,
    ): WechatData {
        var next = dropPeople(current, dropIds)
        if (autoTagIds.isNotEmpty()) {
            next = next.copy(
                nearbyPeople = next.nearbyPeople.map { person ->
                    if (person.id in autoTagIds && person.tags.isEmpty()) {
                        person.copy(tags = person.tags + WX_NEARBY_KEEP_TAG)
                    } else {
                        person
                    }
                },
            )
        }
        return next.copy(nearbyPeople = next.nearbyPeople + people)
    }

    /** 「刷新心情串行」开关（设置项 nearbySerialRefresh，默认开）：读不到按开处理。 */
    private suspend fun serialRefresh(): Boolean =
        runCatching { host.settingsStore.load().nearbySerialRefresh }.getOrDefault(true)

    /**
     * 「刷新世界书陌生人」：并发发出 请求 2（强制全量刷所有未转正本地人的心情等）
     * 与 请求 1（按视野扫描世界书，只初始化还没出现过的角色）；各自成功部分照常保留、失败各自报错。
     * 地图没初始化直接报错（扫出的角色没有地点可分配，与随机刷新同一道门）；
     * 点过之后无论结果如何闪烁都清除（是否扫成由失败提示告知）。
     * [elapsedMinutes] = 时间快进（V4 §1，新弹层选「过去了多久」）。
     * [refreshMoodsToo] = 弹窗复选「同时刷新附近人状态」（V5 §3.2，默认勾）；不勾 → 只扫描不刷心情。
     * [regenAvatarIds] = 折叠区勾选「同时重新生成头像」的人（§2.4）：只在刷了心情（refreshMoodsToo）
     * 且心情刷新成功后后台强制重出图；刷新失败不触发生成。
     */
    fun refreshWorldbooks(
        elapsedMinutes: Long = WX_NEARBY_DEFAULT_ELAPSED_MINUTES,
        refreshMoodsToo: Boolean = true,
        regenAvatarIds: Set<String> = emptySet(),
        regenPoses: Map<String, String> = emptyMap(),
    ) = launchBusy {
        if (!requireSession()) return@launchBusy
        if (!host.data.value.timeSynced) {
            host.reportError(UiStrings.get(S.wx_nearby_error_time))
            return@launchBusy
        }
        if (host.data.value.map == null) {
            host.reportError(UiStrings.get(S.wx_nearby_error_no_map))
            return@launchBusy
        }
        // 没有可扫的世界书视野就先报错返回：连请求 2 也不发（不能白花一次心情刷新）。
        val sessionId = host.sessionId.value
        val views = if (sessionId.isNullOrBlank()) null else
            runCatching { host.comms.worldBookView(sessionId, host.data.value) }.getOrNull()
        if (views.isNullOrEmpty()) {
            host.reportError(UiStrings.get(S.wx_nearby_error_no_worlds))
            _worldbookDirty.value = false
            return@launchBusy
        }
        // V4 §1.3：targetTime 贯穿两路请求，都返回后按 max 回写。
        val targetTime = host.data.value.nowMillis + elapsedMinutes.coerceAtLeast(0L) * 60_000L
        val serial = serialRefresh()
        try {
            if (serial) {
                // 串行（新默认）：先扫世界书（扫到的人当场落库），再刷心情——排除本轮刚扫出的人
                // （V5 §3.2：他们自带首帧心情，不该被二次覆盖）。
                val scan = scanWorldBooks(targetTime)
                val moodResult = if (refreshMoodsToo) {
                    refreshMoods(targetTime = targetTime, excludePersonIds = scan.createdIds)
                } else {
                    null
                }
                if (moodResult != null || scan.ok) {
                    advanceClock(targetTime, moodResult ?: WX_TIME_UNSYNCED)
                }
                if (moodResult != null) regenerateAvatars(regenAvatarIds, regenPoses)
            } else {
                coroutineScope {
                    val mood = async { refreshMoods(targetTime = targetTime) }
                    val scan = async { scanWorldBooks(targetTime) }
                    val moodResult = mood.await()
                    val scanOk = scan.await().ok
                    // 任一请求有成功部分才回写时钟（V4 §1.3⑥：全失败不动钟）。
                    if (moodResult != null || scanOk) {
                        advanceClock(targetTime, moodResult ?: WX_TIME_UNSYNCED)
                    }
                    if (moodResult != null) regenerateAvatars(regenAvatarIds, regenPoses)
                }
            }
            ensureMinKnocks()
            } finally {
            _worldbookDirty.value = false
        }
    }

    /**
     * 「只刷新心情」（V5 §3.2，按钮组第三个）：只发请求 2 强制全量重刷（转正者口径不变），
     * 弹窗只选时间（可填 0 = 不快进只刷）。失败报错不动钟。
     * [regenAvatarIds] = 折叠区勾选「同时重新生成头像」的人（§2.4）：刷新成功后后台强制重出图；
     * [regenPoses] = 每人本次的镜头指示（弹窗里点镜头切换），拼进出图提示词。
     */
    fun refreshMoodsOnly(
        elapsedMinutes: Long = 0L,
        regenAvatarIds: Set<String> = emptySet(),
        regenPoses: Map<String, String> = emptyMap(),
    ) = launchBusy {
        if (!requireSession()) return@launchBusy
        val data = host.data.value
        if (!data.timeSynced) {
            host.reportError(UiStrings.get(S.wx_nearby_error_time))
            return@launchBusy
        }
        if (data.map == null) {
            host.reportError(UiStrings.get(S.wx_nearby_error_no_map))
            return@launchBusy
        }
        val targetTime = data.nowMillis + elapsedMinutes.coerceAtLeast(0L) * 60_000L
        val moodResult = refreshMoods(targetTime = targetTime)
        if (moodResult != null) {
            advanceClock(targetTime, moodResult)
            regenerateAvatars(regenAvatarIds, regenPoses)
        }
        ensureMinKnocks()
    }

    /** 删除一个附近的人：打招呼记录 / 档案 / 印象一起清（已转正的走联系人删除，不经这里）。 */
    fun deleteNearbyPerson(personId: String) {
        host.scope.launch {
            host.updatePhone { current ->
                // 数据层也挡一道（UI 已隐藏入口）：已转正的人删档案会只剩联系人那半份，
                // 正确顺序是先到通讯录删联系人（档案会解绑），再回来删附近的人。
                if (current.nearbyPeople.any { it.id == personId && it.promotedContactId != null }) {
                    current
                } else {
                    dropPeople(current, setOf(personId))
                }
            }
        }
    }

    /** 用户打标签（V2 §9.2：自由输入 + 从已有标签里选，可多个；有标签的人换一批不刷）。 */
    fun setPersonTags(personId: String, tags: List<String>) {
        host.scope.launch {
            host.updatePhone { current ->
                val clean = tags.map { t -> t.trim() }.filter { t -> t.isNotEmpty() }.distinct()
                current.copy(
                    nearbyPeople = current.nearbyPeople.map {
                        if (it.id == personId) {
                            // 手动重新加回「保留」→ 解除删除留下的抑制（2026-12-28）。
                            it.copy(
                                tags = clean,
                                keepSuppressed = if (WX_NEARBY_KEEP_TAG in clean) false else it.keepSuppressed,
                            )
                        } else {
                            it
                        }
                    },
                )
            }
        }
    }

    /**
     * 点「保留」标签上的 × 删除它（2026-12-28）：只删这个标签并记下抑制——
     * 换一批不再默认勾选、也不再自动补回「保留」；其他标签不动。
     */
    fun dismissKeepTag(personId: String) {
        host.scope.launch {
            host.updatePhone { current ->
                current.copy(
                    nearbyPeople = current.nearbyPeople.map {
                        if (it.id == personId) {
                            it.copy(
                                tags = it.tags.filter { tag -> tag != WX_NEARBY_KEEP_TAG },
                                keepSuppressed = true,
                            )
                        } else {
                            it
                        }
                    },
                )
            }
        }
    }

    /** 拉黑（V2 §9.5）：删除（人 + 打招呼记录）+ 名字进黑名单；之后批量生成不许同名、解析丢同名、永不敲门。 */
    fun blockPerson(personId: String) {
        host.scope.launch {
            host.updatePhone { current ->
                val person = current.nearbyPeople.firstOrNull { it.id == personId }
                // 已转正的人由通讯录那边管（UI 也隐藏拉黑）：数据层同样拒绝，避免只留联系人半份。
                if (person?.promotedContactId != null) {
                    current
                } else {
                    val without = dropPeople(current, setOf(personId))
                    if (person == null) {
                        without
                    } else {
                        without.copy(nearbyBlocklist = (without.nearbyBlocklist + person.name.trim()).distinct())
                    }
                }
            }
        }
    }

    /** 用户手动改名（§3：第 1/3 类只允许改名，其余档案 AI 生成不重写；世界书角色的名字跟条目）。 */
    fun renameNearbyPerson(personId: String, name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        host.scope.launch {
            host.updatePhone { current ->
                current.copy(
                    nearbyPeople = current.nearbyPeople.map {
                        if (it.id == personId && it.worldBookRef == null) it.copy(name = trimmed) else it
                    },
                )
            }
        }
    }

    // ------------------------------------------------------------------
    // 刷新变化提醒（V6 docs/WECHAT_NEARBY_V6_DESIGN.md §5.4：全部手动清除）
    // ------------------------------------------------------------------

    /** 点开该人的档案面板（附近页 / 地图都算）：只有这个人的 changeMark 清掉。 */
    fun markChangeSeen(personId: String) {
        host.scope.launch {
            host.updatePhone { WechatNearbyGenerator.markChangeSeen(it, personId) }
        }
    }

    /** 打开该人的朋友圈页（personId 或 promotedContactId）：只清该人的 newPosts。 */
    fun markMomentsSeen(personId: String? = null, contactId: String? = null) {
        host.scope.launch {
            host.updatePhone { WechatNearbyGenerator.markMomentsSeen(it, personId, contactId) }
        }
    }

    /** 点汇总条：只隐藏汇总条（nearbyChangeBarDismissed = true），不动任何人的卡片标记。 */
    fun dismissChangeBar() {
        host.scope.launch {
            host.updatePhone { WechatNearbyGenerator.dismissChangeBar(it) }
        }
    }

    /** 看过某个人的档案 / 打招呼会话：「新」角标清掉（其余人的角标不受影响）。 */
    fun markNearbyPersonSeen(personId: String) {
        host.scope.launch {
            if (host.data.value.nearbyPeople.none { it.id == personId && it.isNew }) return@launch
            host.updatePhone { current ->
                current.copy(
                    nearbyPeople = current.nearbyPeople.map {
                        if (it.id == personId && it.isNew) it.copy(isNew = false) else it
                    },
                )
            }
        }
    }

    /** 顶栏「N 人给你打过招呼」点一下：全部标已读（未回复的红点仍按最后一条消息显示）。 */
    fun dismissKnockBanner() {
        host.scope.launch {
            if (NearbyChatStore.views(host.data.value).none { !it.knockSeen }) return@launch
            host.updatePhone { WechatGreetingOps.dismissKnockBanner(it) }
        }
    }

    // ------------------------------------------------------------------
    // 陌生人的朋友圈（V2 §7）
    // ------------------------------------------------------------------

    /** 我对一个陌生人朋友圈帖的点赞开关（写回 [WxNearbyPerson.moments] 的 likes；V2 §7.1）。 */
    fun togglePersonMomentLike(postId: String) {
        host.scope.launch {
            host.updatePhone { app.tellev.core.wechat.WechatMomentsOps.toggleMyStrangerLike(it, postId) }
        }
    }

    /** 手动重试一张陌生人朋友圈的配图（照 retryMomentMedia；失败静默，卡片上保留可重试槽位）。 */
    fun retryPersonMomentMedia(postId: String, imageId: String) {
        host.scope.launch {
            val sessionId = host.sessionId.value ?: return@launch
            runCatching { host.comms.generateMomentMedia(sessionId, postId, imageId) }
            host.updatePhone { it }
        }
    }

    // ------------------------------------------------------------------
    // 批量生成
    // ------------------------------------------------------------------

    /** 一次批量生成的结果：新人 + 已对回本批新人 id 的敲门事件（V3 §2.2①）+ AI 回报的当前时刻。 */
    private data class GeneratedBatch(
        val people: List<WxNearbyPerson>,
        val knocks: List<WechatNearbyKnock.KnockEvent> = emptyList(),
        /** 回复顶层 currentDatetime 解出的微信时间（V4 §1.3）；AI 没给为 0。 */
        val currentDatetimeMillis: Long = WX_TIME_UNSYNCED,
    )

    /**
     * 生成一批附近的人（V2 §10.5 协议 + V3 §2.2 的 knocks / 同一地点已有谁），
     * **不写档**——调用方决定何时落。返回 null = 请求失败 / 解析为空（调用方报错后什么都不动）。
     * [range] 随机取人数；[includeKnocks] = 本批新人可内嵌敲门（首次 / 换一批）；
     * [targetTime] = 时间快进的「现在」（V4 §1.3；<=0 用当前时钟），新人时间戳全用它。
     */
    private suspend fun generateBatch(
        range: IntRange,
        includeKnocks: Boolean = false,
        targetTime: Long = WX_TIME_UNSYNCED,
    ): GeneratedBatch? {
        val data = host.data.value
        val map = data.map ?: run {
            host.reportError(UiStrings.get(S.wx_nearby_error_no_map))
            return null
        }
        val sessionId = host.sessionId.value ?: return null
        val settings = host.settingsStore.load()
        val now = targetTime.takeIf { wxTimeKnown(it) } ?: data.nowMillis
        val ctx = runCatching {
            host.comms.collectModuleContext(sessionId, data, moduleTaskMaterials(WxModuleTaskKinds.NEARBY_BATCH), WxModuleTaskKinds.NEARBY_BATCH)
        }.getOrDefault(app.tellev.core.wechat.WxModuleContext())
        val inputs = collectInputs(ctx, now)
        val segment = WechatTimeFormat.nearbySegmentKey(now)
        // 排重名单用提示词里的身份名（昵称），备注只影响手机上的显示。
        val existingNames = data.contacts.map { contactPromptName(it) } + data.nearbyPeople.map { it.name }
        val count = range.random()
        // V3 §2.2③：同一地点已有谁（本地人的地点 → 「名字（身份）」）。已有附近的人不再
        // 单独注材料段——这段名单 + 身份已覆盖防扎堆与防职业撞车两个用途。
        val occupants = data.nearbyPeople
            .filter { it.region.isBlank() && it.placeName.isNotBlank() }
            .groupBy({ it.placeName }) { p ->
                p.profile.identity.takeIf { it.isNotBlank() }?.let { "${p.name}（$it）" } ?: p.name
            }
        // V6 §1.3：按**住处**分组的住户名单 + 地点类型（独栋规则与封顶都吃这两份）。
        val households = householdsOf(data)
        val prompt = WechatNearbyGenerator.buildBatchPrompt(
            inputs = inputs,
            count = count,
            existingNames = existingNames.toSet() + data.nearbyBlocklist.toSet(),
            // 地名带类型注记：协议要求 home 从住宅类地点里选，只给光秃秃地名 AI 全靠猜。
            placeNames = localPlaces(map).associate { it.name to WxMapPlaceTypes.labelOf(it.type) },
            genderMode = settings.nearbyGenderMode,
            // 头像写法跟随「生成结果写法」设置（V5 §5.1，不再固定英文）。
            avatarFormat = settings.avatarPromptFormat,
            // 年龄区间（V6 §3.3：设置页配，0 = 不限；只进提示词不做硬过滤）。
            ageMin = settings.nearbyAgeMin,
            ageMax = settings.nearbyAgeMax,
            // 内容版本档位（2026-12-25 拍板 #1）：文字版协议不出现媒体字段。
            mediaTier = normalizeTier(settings.contentTier),
            materials = ctx.toText(
                listOf(
                    WxModuleMaterials.CHATS, WxModuleMaterials.CONTACTS, WxModuleMaterials.FEED,
                ),
            ),
            occupants = occupants,
            // V6 §1.3：按住处分组的住户名单（独栋只住一户人家）。
            households = households.first,
            placeTypes = households.second,
        )
        val reply = host.comms.runModuleTask(
            sessionId, data,
            WxModuleTask(
                kind = WxModuleTaskKinds.NEARBY_BATCH,
                prompt = prompt,
                userTurn = WechatNearbyGenerator.USER_TURN,
                context = ctx,
                validate = { WechatNearbyGenerator.hasPeoplePayload(it) },
            ),
        )
        if (!reply.ok) {
            host.reportError(reply.error)
            return null
        }
        val parsed = WechatNearbyGenerator.parsePeople(
            reply = reply.text,
            existingNames = existingNames.toSet(),
            // V4 §2.2：routine 的地点白名单（location 本身仍保留原文，见解析注释）。
            validPlaceNames = map.places.map { it.name }.toSet(),
            genderMode = settings.nearbyGenderMode,
            blockedNames = data.nearbyBlocklist.toSet(),
            mediaTier = normalizeTier(settings.contentTier),
            // V6 §1.5：已住满的独栋——新人的家落进去 routine 整档置空。
            closedHomes = WechatNearbyGenerator.fullDetachedHouses(data, households.second),
        )
        if (parsed.people.isEmpty()) {
            host.reportError(UiStrings.get(S.wx_nearby_error_parse))
            return null
        }
        val people = parsed.people.map { draft ->
            WxNearbyPerson(
                id = newId(),
                name = draft.name,
                gender = draft.gender,
                source = "generated",
                region = draft.region,
                placeName = draft.placeName,
                profile = draft.profile,
                shade = draft.shade,
                avatarPrompt = draft.avatarPrompt,
                mood = draft.mood,
                statusText = draft.statusText,
                recentNotes = draft.recentNotes,
                moments = personMoments(draft, now, normalizeTier(settings.contentTier)),
                persisted = false,
                moodSegment = segment,
                createdAtMillis = now,
                isNew = true,
                routine = draft.routine,
            )
        }
        // V3 §2.2①：本批新人里的敲门（按 name 对回本批新人、上限 2、无打分门槛）。
        val knocks = if (includeKnocks) {
            WechatNearbyKnock.bindBatchKnocks(WechatNearbyKnock.parseKnockEvents(reply.text), people)
        } else {
            emptyList()
        }
        return GeneratedBatch(people, knocks, parsed.currentDatetimeMillis)
    }

    /** 生成结果落盘 + 按需补头像与朋友圈配图（首推 / 用户创建共用）。 */
    private suspend fun appendPeople(people: List<WxNearbyPerson>) {
        host.updatePhone { it.copy(nearbyPeople = it.nearbyPeople + people) }
        launchMediaWork {
            generateAvatars(people)
            generateMomentMediaFor(people)
        }
    }

    /** 本批新人敲门落档（V3 §2.2①：复用心情刷新同一套纯函数，本批最多 2 条在 bindBatchKnocks 里限好）。 */
    private suspend fun applyNewKnocks(events: List<WechatNearbyKnock.KnockEvent>, segment: String = "") {
        if (events.isEmpty()) return
        val seg = segment.ifBlank { WechatTimeFormat.nearbySegmentKey(host.data.value.nowMillis) }
        host.updatePhone { current ->
            WechatGreetingOps.applyKnockEvents(current, events, seg, current.nowMillis)
        }
    }

    /**
     * 「每段至少 N 人敲门」的兜底：AI 的敲门事件落完之后，人数还不够就用档案本地补开场白。
     * 设置 0 = 不保证；本段已经够数时什么都不做。
     */
    private suspend fun ensureMinKnocks() {
        val settings = host.settingsStore.load()
        val min = WechatGreetingOps.clampKnocksPerSegment(settings.knockMinPerSegment)
        if (min <= 0) return
        val data = host.data.value
        val segment = WechatTimeFormat.nearbySegmentKey(data.nowMillis)
        if (segment.isBlank()) return
        val map = data.map
        val myPlaceName = map?.places?.firstOrNull { it.name == map.myPlace }?.displayName.orEmpty()
            .ifBlank { map?.myFogRegion.orEmpty() }
        host.updatePhone { current ->
            WechatGreetingOps.ensureMinimumKnocks(
                current, segment, min, current.nowMillis,
                genderMode = settings.nearbyGenderMode,
                myPlaceName = myPlaceName,
            )
        }
    }

    /** 从存档里删掉 [ids] 的人（连临时会话）；空集合原样返回。 */
    private fun dropPeople(current: WechatData, ids: Set<String>): WechatData {
        if (ids.isEmpty()) return current
        return NearbyChatStore.removeAll(current, ids).copy(
            nearbyPeople = current.nearbyPeople.filterNot { it.id in ids },
        )
    }

    /** 解析草稿 → 陌生人的朋友圈帖（V2 §7：contactId 留空、no 本地序号、时间按微信时间往前推；媒体槽位按内容版本落 image / video）。 */
    private fun personMoments(
        draft: WechatNearbyGenerator.Draft,
        now: Long,
        mediaTier: String = WX_TIER_IMAGE,
    ): List<app.tellev.core.wechat.WxMomentPost> {
        val mediaType = if (normalizeTier(mediaTier) == WX_TIER_VIDEO) WX_MSG_VIDEO else WX_MSG_IMAGE
        return draft.moments.mapIndexed { index, m ->
            app.tellev.core.wechat.WxMomentPost(
                id = "wxnp-" + UUID.randomUUID().toString().take(8),
                no = index + 1,
                contactId = "",
                text = m.text,
                images = if (m.imagePrompt.isBlank()) {
                    emptyList()
                } else {
                    listOf(
                        app.tellev.core.wechat.WxMomentImage(
                            id = "wxni-" + UUID.randomUUID().toString().take(8),
                            prompt = m.imagePrompt,
                            declare = m.declare,
                            type = mediaType,
                        ),
                    )
                },
                createdAtMillis = (now - (m.hoursAgo.coerceAtLeast(0.0) * 3_600_000.0).toLong()).coerceAtMost(now),
                fromAi = true,
                location = m.location.takeIf { it.isNotBlank() },
            )
        }
    }

    /**
     * 朋友圈配图走现有管线（[WechatComms.generateMomentMedia]，不裁方）；没配生图就纯文字。
     * 只补 [WX_MEDIA_PENDING] 槽位：已完成的图不重生成（每次心情刷新不再把旧图全部重刷一遍），
     * 失败的槽位留给 UI 上的手动重试。
     */
    private suspend fun generateMomentMediaFor(people: List<WxNearbyPerson>) {
        if (!runCatching { host.comms.imageGenerationReady() }.getOrDefault(false)) return
        val sessionId = host.sessionId.value ?: return
        var started = false
        for (person in people) {
            for (post in person.moments) {
                for (image in post.images) {
                    if (image.prompt.isBlank() || image.status != WX_MEDIA_PENDING) continue
                    runCatching {
                        host.comms.generateMomentMedia(sessionId, post.id, image.id) { started = true }
                    }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                }
            }
        }
        // generateMomentMedia 直接写文档不走 updatePhone：图开跑 / 落定后刷一次屏幕数据。
        if (started) host.updatePhone { it }
    }

    // ------------------------------------------------------------------
    // 世界书扫描（第 2 类）
    // ------------------------------------------------------------------

    /**
     * 世界书自上次扫描后有没有变化：任一本书指纹不同或还有待装载条目 = 有变化；没扫过也算有变化。
     * 与 [refreshWorldbookDirty] 同一套判定，但现算、不吃缓存的 `_worldbookDirty`——点击失败后
     * 那个标志已被清掉，不可靠。「刷新世界书陌生人」点按钮时先问它：没变化先弹确认（可继续）。
     */
    suspend fun worldbookUnchanged(): Boolean {
        val sessionId = host.sessionId.value ?: return false
        val views = runCatching { host.comms.worldBookView(sessionId, host.data.value) }.getOrNull().orEmpty()
        if (views.isEmpty()) return false
        val scans = host.data.value.worldBookScans
        val stripScripts = host.settingsStore.load().worldBookStripScripts
        return views.all { (bookId, entries) ->
            val record = scans[bookId]
            record != null &&
                // 与扫描落档同一口径：剥空条目（纯脚本）不算视野，不然指纹对不上红点常亮。
                WechatNearbyScan.fingerprint(WechatNearbyScan.viewEntryIds(entries, stripScripts)) == record.fingerprint &&
                record.pendingIds.isNullOrEmpty()
        }
    }

    /** 视野是否与上次扫描的指纹对不上（V3 §3.2）：只读本地，不发请求。 */
    private suspend fun refreshWorldbookDirty() {
        val data = host.data.value
        val sessionId = host.sessionId.value
        if (sessionId.isNullOrBlank()) {
            _worldbookDirty.value = false
            return
        }
        val views = runCatching { host.comms.worldBookView(sessionId, data) }.getOrNull().orEmpty()
        val stripScripts = host.settingsStore.load().worldBookStripScripts
        _worldbookDirty.value = views.any { (bookId, entries) ->
            val record = data.worldBookScans[bookId]
            // 两类该扫：视野变了（指纹对不上），或上次有被字数预算挤掉、还没扫到的条目。
            // 视野 id 与扫描落档同一口径：剥空条目（纯脚本）不算（材料 fix 2026-12-27）。
            WechatNearbyScan.fingerprint(WechatNearbyScan.viewEntryIds(entries, stripScripts)) != record?.fingerprint ||
                !record?.pendingIds.isNullOrEmpty()
        }
    }

    /**
     * 逐本勾选的世界书扫描（请求 1：只初始化还没出现过的世界书新人）：视野跟随微信世界书模式
     * （全量 / 关键词）。已初始化的角色（本书已有附近档案，含转正者）在提示词里点名不要输出，
     * 程序侧也按 entryId / 名字兜底丢弃；已是联系人但还没有附近档案的同名角色照常建档并关联
     * （`promotedContactId`）；removed 的旧条目连同打招呼记录删除。已有的人的属性更新由
     * 请求 2（心情刷新）负责，这里不再刷新已有档案/朋友圈。
     * [targetTime] = 时间快进的「现在」（V4 §1.3）：扫出新人的建档时间戳全用它；<=0 用当前时钟。
     * 返回 [ScanOutcome]：[ScanOutcome.ok] = 没有请求失败（调用方据此决定是否回写时钟）；
     * [ScanOutcome.createdIds] = 本轮扫出落库的新人 id（V5 §3.2：串行刷心情排除他们）。
     */
    private suspend fun scanWorldBooks(targetTime: Long = 0L): ScanOutcome {
        val data = host.data.value
        val sessionId = host.sessionId.value ?: return ScanOutcome(false)
        val views = runCatching { host.comms.worldBookView(sessionId, data) }.getOrNull()
        if (views.isNullOrEmpty()) {
            host.reportError(UiStrings.get(S.wx_nearby_error_no_worlds))
            return ScanOutcome(false)
        }
        val shared = runCatching { host.comms.sharedContext(sessionId, data) }.getOrNull()
        // 设置与三段材料（角色卡 / 正文 / 我）整轮不变：循环外算一次，别每本书重读盘 / 重采集。
        val scanSettings = host.settingsStore.load()
        val scanSnapshot = host.data.value
        val scanCtx = runCatching {
            host.comms.collectModuleContext(
                sessionId, scanSnapshot, moduleTaskMaterials(WxModuleTaskKinds.BOOK_SCAN),
                WxModuleTaskKinds.BOOK_SCAN,
            )
        }.getOrNull()
        val scanExtraContext = scanCtx?.toText(
            listOf(WxModuleMaterials.CHARACTER, WxModuleMaterials.STORY, WxModuleMaterials.ME),
        ).orEmpty()
        // 本轮实际落档的变更数（新增 / 删除）；全程为零就按 duplicatesAll 分流提示（没角色 / 没新角色）。
        var changed = 0
        // 各书汇总的「因已在档被丢弃」条数（§2.5：空结果文案据此区分「没角色」和「没新角色」）。
        var duplicatesAll = 0
        // 全书循环汇总的扫出新人 id（V5 §3.2 串行刷心情排除用）。
        val createdAll = HashSet<String>()
        val hardExcluded = hardExcludedNames(data, shared?.characterName.orEmpty())
        // 地点词典（2026-12-28）：扫描建档也落地点/作息——与批量生成同一份本地地点表，
        // 白名单用全量地名（远方地点也能被引用，与 parsePeople 同口径）。
        val scanPlaceNames = localPlaces(scanSnapshot.map)
            .associate { it.name to WxMapPlaceTypes.labelOf(it.type) }
        val scanValidPlaces = scanSnapshot.map?.places?.map { it.name }?.toSet().orEmpty()
        for ((bookId, entries) in views) {
            val book = runCatching { host.dataStore.readWorldBook(bookId) }.getOrNull() ?: continue
            // 条目先按「去除条目内的脚本」决定剥不剥、剥空的丢弃（纯脚本条目不进请求不占
            // 预算），再宏展开——顺序与 buildWorldText 一致（材料 fix 2026-12-27）。
            val scanEntries = WechatNearbyScan.scanEntriesOf(entries, scanSettings.worldBookStripScripts) {
                shared?.expand(it) ?: it
            }
            val snapshot = scanSnapshot
            val initialized = snapshot.nearbyPeople
                .filter { it.worldBookRef?.bookId == bookId }
                .mapNotNull { person ->
                    person.worldBookRef?.entryId?.takeIf { it.isNotBlank() }?.let {
                        WechatNearbyScan.KnownCharacter(it, person.name)
                    }
                }
            val withArchiveIds = snapshot.contacts
                .filter { c -> snapshot.nearbyPeople.any { it.promotedContactId == c.id } }
                .mapTo(HashSet()) { it.id }
            val skipContactNames = snapshot.contacts.filter { it.id in withArchiveIds }.map { contactPromptName(it) }
            val linkableContacts = snapshot.contacts.filterNot { it.id in withArchiveIds }.map { contactPromptName(it) }
            val initializedNames = initialized.map { it.name } +
                snapshot.nearbyPeople.filter { it.worldBookRef != null }.map { it.name }
            // 条目按预算整条装载：本轮实际发送的子集。指纹只记这些——被预算挤掉的条目
            // 记 pendingIds，红点保持亮、下一轮再装载（否则它们被记成「已扫」永远扫不到）。
            val loadedEntries = WechatNearbyScan.withinBudget(scanEntries, scanSettings.worldBookCharLimit)
            val prompt = WechatNearbyScan.buildPrompt(
                bookName = book.name.ifBlank { bookId },
                entries = loadedEntries,
                initialized = initialized,
                skipContactNames = skipContactNames,
                linkableContacts = linkableContacts,
                extraContext = scanExtraContext,
                // 地点词典（2026-12-28）：世界书角色建出来就要有此刻地点与三档作息。
                placeNames = scanPlaceNames,
                // 条目装载走微信世界书设置的字数预算（与聊天注入同一预算来源，2026-12-25）。
                charBudget = scanSettings.worldBookCharLimit,
                // 头像写法跟随「生成结果写法」设置（V5 §5.1）。
                avatarFormat = scanSettings.avatarPromptFormat,
                // 内容版本档位（2026-12-25 拍板 #1）：文字版协议不出现媒体字段。
                mediaTier = normalizeTier(scanSettings.contentTier),
            )
            val reply = host.comms.runModuleTask(
                sessionId, host.data.value,
                WxModuleTask(
                    kind = WxModuleTaskKinds.BOOK_SCAN,
                    prompt = prompt,
                    userTurn = WechatNearbyGenerator.USER_TURN,
                    validate = { WechatNearbyGenerator.hasScanPayload(it) },
                ),
            )
            if (!reply.ok) {
                host.reportError(reply.error)
                return ScanOutcome(false, createdAll)
            }
            val result = WechatNearbyScan.parseReply(
                reply = reply.text,
                validEntryIds = entries.map { it.id }.toSet(),
                excludedNames = hardExcluded + skipContactNames + initializedNames,
                excludedEntryIds = initialized.map { it.entryId }.toSet(),
                mediaTier = normalizeTier(scanSettings.contentTier),
            )
            duplicatesAll += result.duplicates
            // 扫出新人的建档时间戳用 targetTime（时间快进的「现在」），扫到的世界书时间线对齐。
            val now = targetTime.takeIf { wxTimeKnown(it) } ?: host.data.value.nowMillis
            val created = mutableListOf<WxNearbyPerson>()
            host.updatePhone { current ->
                val existingIds = current.nearbyPeople
                    .filter { it.worldBookRef?.bookId == bookId }
                    .mapNotNull { it.worldBookRef?.entryId?.takeIf { e -> e.isNotBlank() } }
                    .toSet()
                val contactByName = HashMap<String, app.tellev.core.wechat.WxContact>()
                for (contact in current.contacts) {
                    normalizePersonName(contact.nickname).takeIf { it.isNotEmpty() }
                        ?.let { contactByName.putIfAbsent(it, contact) }
                    normalizePersonName(contact.displayName()).takeIf { it.isNotEmpty() }
                        ?.let { contactByName.putIfAbsent(it, contact) }
                }
                var list = current.nearbyPeople
                for (scan in result.characters) {
                    val nameNorm = normalizePersonName(scan.name)
                    // 兜底去重：已有同 entryId 或同名的世界书附近档案（含转正者）→ 不再建第二个。
                    if (scan.entryId in existingIds) continue
                    if (list.any { it.worldBookRef != null && normalizePersonName(it.name) == nameNorm }) continue
                    val contact = contactByName[nameNorm]
                    // 已是联系人且已有附近档案 → 跳过；没有档案的同名联系人 → 建档并关联。
                    if (contact != null && list.any { it.promotedContactId == contact.id }) continue
                    // 地点/作息（2026-12-28）：扫描协议已给地点词典；已关联联系人的档案还能
                    // 沿用地图发的 contactDefaults（先联系人后扫描也不至于没位置）。
                    val contactDefaults = contact?.let { current.map?.contactDefaults?.get(it.id) }
                    val contactPlaceAtNow = if (contact != null && current.map != null) {
                        WechatRoutine.routinePlace(current, contact.id, now).orEmpty()
                    } else {
                        ""
                    }
                    val placement = WechatNearbyGenerator.resolveScannedPlacement(
                        draftPlaceName = scan.draft.placeName,
                        draftRoutine = scan.draft.routine,
                        validPlaceNames = scanValidPlaces,
                        contactDefaults = contactDefaults,
                        contactPlaceAtNow = contactPlaceAtNow,
                    )
                    val person = WxNearbyPerson(
                        id = newId(),
                        name = scan.name,
                        gender = scan.draft.gender,
                        source = "worldbook",
                        worldBookRef = WxWorldBookRef(bookId, scan.entryId),
                        placeName = placement.placeName,
                        profile = scan.draft.profile,
                        shade = scan.draft.shade,
                        avatarPrompt = scan.draft.avatarPrompt,
                        statusText = scan.draft.statusText,
                        moments = personMoments(scan.draft, now, normalizeTier(scanSettings.contentTier)),
                        persisted = true,
                        promotedContactId = contact?.id,
                        moodSegment = "",
                        // 建档当刻的地点算「新鲜」：本时段先显式显示，下一时段再按 routine 回落。
                        placeSetAtMillis = if (placement.placeName.isNotBlank()) now else 0L,
                        createdAtMillis = now,
                        isNew = true,
                        routine = placement.routine,
                    )
                    created += person
                    changed++
                    createdAll += person.id
                    list = list + person
                }
                val removedEntryIds = result.removed.toSet()
                val removedIds = current.nearbyPeople
                    .filter { it.worldBookRef?.bookId == bookId && it.worldBookRef?.entryId in removedEntryIds }
                    .map { it.id }
                    .toSet()
                if (removedIds.isNotEmpty()) {
                    changed += removedIds.size
                    list = list.filterNot { it.id in removedIds }
                }
                val updated = NearbyChatStore.removeAll(current, removedIds).copy(
                    nearbyPeople = list,
                    worldBookScans = current.worldBookScans + (
                        bookId to WxWorldBookScan(
                            bookId = bookId,
                            entryCount = book.entries.size,
                            characterRefs = created.mapNotNull { it.worldBookRef },
                            scannedAtMillis = now,
                            fingerprint = WechatNearbyScan.fingerprint(loadedEntries.map { it.entryId }),
                            pendingIds = scanEntries.filterNot { it in loadedEntries }.map { it.entryId },
                        )
                        ),
                )
                // 新扫出的联系人关联档案：补 promotedContactId / 联系人 worldBookRef，迁朋友圈到主流。
                WechatContactMerge.linkWorldBookNearbyArchives(updated)
            }
            val createdIds = created.mapTo(HashSet()) { it.id }
            val createdNow = host.data.value.nearbyPeople.filter { it.id in createdIds }
            launchMediaWork {
                generateAvatars(createdNow.filter { it.avatarPath == null && it.avatarPrompt.isNotBlank() })
                generateMomentMediaFor(createdNow)
            }
        }
        // 视野里有条目但一个角色都没扫出来：给一条反馈（此前是完全静默，用户以为按钮没反应）。
        // 全是已在档的重复 → 「没新角色」；书里本来就没有角色条目 → 「没发现角色」。
        if (changed == 0) {
            host.reportError(
                UiStrings.get(if (duplicatesAll > 0) S.wx_nearby_scan_no_new else S.wx_nearby_scan_empty),
            )
        }
        return ScanOutcome(ok = true, createdIds = createdAll)
    }

    /** [scanWorldBooks] 的结果：ok = 没有请求失败；createdIds = 本轮扫出落库的新人 id。 */
    private data class ScanOutcome(val ok: Boolean, val createdIds: Set<String> = emptySet())

    /** 旧存档里带「/深度」等世界书条目注释的名字（如「林芝夏/深度」）顺手恢复成人物本名。 */
    private suspend fun normalizeWorldBookNames() {
        val current = host.data.value
        val fixed = current.nearbyPeople.map { person ->
            if (person.worldBookRef == null) return@map person
            val cleaned = WechatNearbyScan.cleanCharacterName(person.name)
            if (cleaned.isNotBlank() && cleaned != person.name) person.copy(name = cleaned) else person
        }
        if (fixed != current.nearbyPeople) {
            host.updatePhone { it.copy(nearbyPeople = fixed) }
        }
    }

    /** 硬排除名单：用户昵称 / 正文主角。联系人的去留由扫描调用方按「有没有附近档案」分类处理。 */
    private fun hardExcludedNames(data: WechatData, characterName: String): Set<String> = buildSet {
        data.userInfo.nickname.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
        characterName.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
    }

    // ------------------------------------------------------------------
    // 心情刷新（2026-12-28 AI 全权化：每次都真调 AI，名单恒全量，变不变交给 AI 裁量）
    // ------------------------------------------------------------------

    /**
     * 心情刷新（老人：心情 / 近况 / 敲门 / 朋友圈追加）。每次调用都真发请求——同段不再跳过、
     * 名单恒全量（AI 全权化），没由头的变化由提示词让 AI 原样写回。[targetTime] = 时间快进的
     * 「现在」（V4 §1.3）：提示词双锚点、敲门与朋友圈时间戳全用它；<=0 用当前时钟。
     * [excludePersonIds] = 不进待刷新名单的人（V5 §3.2：串行分支排除本轮新人——他们自带
     * 首帧心情，不该被二次覆盖）。
     * 返回 null = 请求失败（调用方据此中止整轮）；成功 = AI 回报的 currentDatetime（没给为 0，
     * 调用方取 max 回写时钟）。
     */
    private suspend fun refreshMoods(
        targetTime: Long = WX_TIME_UNSYNCED,
        excludePersonIds: Set<String> = emptySet(),
    ): Long? {
        val data = host.data.value
        val sessionId = host.sessionId.value ?: return null
        if (!data.timeSynced) {
            host.reportError(UiStrings.get(S.wx_nearby_error_time))
            return null
        }
        val now = targetTime.takeIf { wxTimeKnown(it) } ?: data.nowMillis
        val segment = WechatTimeFormat.nearbySegmentKey(now)
        if (segment.isBlank()) return null
        val stale = nearbyMoodRefreshTargets(data, excludePersonIds)
        if (stale.isEmpty()) return WX_TIME_UNSYNCED
        val settings = host.settingsStore.load()
        // 主动敲门人数：每段**至少** N 人（0 = 不保证）；读时钳进合法范围。
        val knockMin = WechatGreetingOps.clampKnocksPerSegment(settings.knockMinPerSegment)
        val map = data.map
        // 刷新名单的对话对方 id（转正者 = 联系人 id，纯陌生人 = person.id，同一 id 空间）：
        // 聊天记录材料里这些人的会话排最前，保证 12 个会话名额里不被挤掉。
        val peerIds = stale.map { it.promotedContactId ?: it.id }.toSet()
        val ctx = runCatching {
            host.comms.collectModuleContext(
                sessionId, data, moduleTaskMaterials(WxModuleTaskKinds.MOOD_REFRESH),
                WxModuleTaskKinds.MOOD_REFRESH, prioritizePeerIds = peerIds,
            )
        }.getOrDefault(app.tellev.core.wechat.WxModuleContext())
        val inputs = collectInputs(ctx, now)
        // V6 §1.4：按**住处**分组的住户名单 + 地点类型（作息补齐的独栋规则与封顶）。
        val households = householdsOf(data)
        // V3 §3.4：世界书角色不再实时读条目做 persona，统一走结构化档案（与随机生成同一路径）。
        // 名单人设走瘦身版：推心情只要身份 / 性格 / 作息 / 来意这些；说话方式由敲门一节
        // 单独给全量（候选人要写第一条消息）。
        val prompt = WechatNearbyGenerator.buildMoodRefreshPrompt(
            inputs = inputs,
            stale = stale.map { person ->
                WechatNearbyGenerator.StalePerson(
                    id = person.id,
                    name = person.name,
                    persona = WechatGreetingOps.profileTextSlim(person),
                    placeName = person.placeName,
                    interacted = person.interacted,
                    routine = person.routine,
                    // 当前心情层（AI 全权化）：没由头就原样写回的前提是模型看得到现状。
                    mood = person.mood?.mood.orEmpty(),
                    moodReason = person.mood?.reason.orEmpty(),
                    statusText = person.statusText,
                    recentNotes = person.recentNotes,
                )
            },
            // 敲门一节（V2 §10.6 新稿；没有合格的人返回空串照常拼接）。
            extraSections = WechatNearbyKnock.promptSection(
                data, segment, now, knockMin,
                genderMode = settings.nearbyGenderMode,
                myPlaceName = inputs.myPlaceName,
                excludePersonIds = excludePersonIds,
            ),
            recentActions = WechatNearbyKnock.myRecentActions(data),
            // 聊天记录（转正联系人的心情跟着聊走，刷新名单会话已置顶）+ 同城动态（事件库）。
            // 世界书经 inputs.worldBookText 走（refreshContext.worldBook 开着才有）。
            materials = ctx.toText(listOf(WxModuleMaterials.CHATS, WxModuleMaterials.FEED)),
            // 内容版本档位（2026-12-25 拍板 #1）：post 媒体字段按档分。
            mediaTier = normalizeTier(settings.contentTier),
            // V6 §1.4：按住处分组的住户名单（作息补齐的独栋规则）。
            households = households.first,
            placeTypes = households.second,
        )
        val reply = host.comms.runModuleTask(
            sessionId, data,
            WxModuleTask(
                kind = WxModuleTaskKinds.MOOD_REFRESH,
                prompt = prompt,
                userTurn = WechatNearbyGenerator.USER_TURN,
                context = ctx,
                validate = { WechatNearbyGenerator.hasMoodPayload(it) },
            ),
        )
        if (!reply.ok) {
            host.reportError(reply.error)
            return null
        }
        val parsed = WechatNearbyGenerator.parseMoodRefresh(
            reply = reply.text,
            personIds = stale.map { it.id }.toSet(),
            validPlaceNames = map?.places.orEmpty().map { it.name }.toSet(),
            segment = segment,
            mediaTier = normalizeTier(settings.contentTier),
            // V6 §1.5：补齐的作息把家落进已住满的独栋 → routine 置 null（保留旧作息）。
            closedHomes = WechatNearbyGenerator.fullDetachedHouses(data, householdsOf(host.data.value).second),
        )
        // V2 §8.1：knocks 进心情刷新的 JSON（旧的「JSON 里夹 [敲门] 行」机制已移除）。
        // 排除名单（并发刷新里的 dropIds）即便被模型写进 knocks 也不落。
        val knockEvents = WechatNearbyKnock.parseKnockEvents(reply.text, host.data.value)
            .filter { it.personId !in excludePersonIds }
        host.updatePhone { current ->
            var updated = WechatNearbyGenerator.applyMoodRefresh(
                current, parsed.updates, parsed.events, segment, nowMillis = now,
                mediaTier = normalizeTier(settings.contentTier),
            )
            updated = WechatGreetingOps.applyKnockEvents(updated, knockEvents, segment, now)
            updated
        }
        // 正文回写（2026-12-28）：心情刷新落档后位置变化的转正者同样写回正文最近 AI 楼层的
        // <location> 块（与聊天回复落地同一个钩子；未转正陌生人天然不进正文）。
        val locationChanges = WechatLocationOps.floorLocationChanges(data, host.data.value)
        if (locationChanges.isNotEmpty()) host.comms.locationWriteBack?.invoke(sessionId, locationChanges)
        // 追加的朋友圈可能带配图提示词：补图走现有管线（只补 pending 槽位，后台生成不占 busy）。
        val pendingPeople = host.data.value.nearbyPeople
        // V6 §5.8 + §10 核实点：generateMomentMedia 本来就能找到主流帖（data.momentPost 优先），
        // 但驱动器只扫 person.moments——转正者的新帖落主流后要单独驱动它们的 pending 槽位。
        val promotedWithPostIds = stale.filter { it.promotedContactId != null && parsed.updates[it.id]?.post != null }
            .map { "wxp-refresh-" + (now.toString() + it.id).hashCode().toString(16) }
            .toSet()
        launchMediaWork {
            generateMomentMediaFor(pendingPeople)
            generateMainMomentMediaFor(host.data.value, promotedWithPostIds)
        }
        // V6 §5.7：本轮变化的全局横幅（无变化不发；横幅是通知不是标记，用户点掉不退卡片标记）。
        host.notifyNearbyRefreshed(
            WechatNearbyGenerator.changeSummaryText(
                WechatNearbyGenerator.previewChangeSummary(data.nearbyPeople, parsed.updates),
            ),
        )
        return parsed.currentDatetimeMillis
    }

    /**
     * 主流朋友圈帖的 pending 配图补齐（V6 §5.8）：与 [generateMomentMediaFor] 同一套管线，
     * 只扫 [postIds] 这一批（上一轮失败留给手动重试的槽位不重生成）。
     */
    private suspend fun generateMainMomentMediaFor(data: WechatData, postIds: Set<String>) {
        if (postIds.isEmpty()) return
        if (!runCatching { host.comms.imageGenerationReady() }.getOrDefault(false)) return
        val sessionId = host.sessionId.value ?: return
        var started = false
        for (post in data.moments) {
            if (post.id !in postIds) continue
            for (image in post.images) {
                if (image.prompt.isBlank() || image.status != WX_MEDIA_PENDING) continue
                runCatching {
                    host.comms.generateMomentMedia(sessionId, post.id, image.id) { started = true }
                }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            }
        }
        if (started) host.updatePhone { it }
    }

    // ------------------------------------------------------------------
    // 头像（§3：配置了引擎就后台批量出，没配置 UI 用首字占位）
    // ------------------------------------------------------------------

    private suspend fun generateAvatars(
        people: List<WxNearbyPerson>,
        force: Boolean = false,
        poses: Map<String, String> = emptyMap(),
    ) {
        if (!runCatching { host.comms.imageGenerationReady() }.getOrDefault(false)) {
            // 没配生图引擎：头像全部回落到关联联系人的现有头像。
            people.forEach { seedAvatarFromLinkedContact(it) }
            return
        }
        val sessionId = host.sessionId.value ?: return
        var firstFailure: String? = null
        for (person in people) {
            if (!force && person.avatarPath != null) continue
            if (person.avatarPrompt.isBlank()) {
                seedAvatarFromLinkedContact(person)
                continue
            }
            // 本次机位（弹窗里点镜头切换）：构图要求拼在现有提示词末尾，不出图时代码不改写人设。
            val pose = poses[person.id]?.trim().orEmpty()
            val prompt = if (pose.isNotBlank()) "${person.avatarPrompt}，本次构图：$pose" else person.avatarPrompt
            runCatching { host.comms.generateAvatarImage(sessionId, person.id, prompt) }
                .onSuccess { result ->
                    host.updatePhone { current ->
                        // 已转正的：头像同时回写关联联系人（V5 §4.4，单向：附近 → 联系人）。
                        val contactId = current.nearbyPeople
                            .firstOrNull { it.id == person.id }?.promotedContactId
                        WechatContactMerge.withAvatarFromNearby(
                            current.copy(
                                nearbyPeople = current.nearbyPeople.map {
                                    if (it.id == person.id) it.copy(
                                        avatarPath = result.avatarPath,
                                        avatarOriginalPath = result.originalPath,
                                    ) else it
                                },
                            ),
                            personId = person.id,
                            contactId = contactId,
                            avatarPath = result.avatarPath,
                            avatarOriginalPath = result.originalPath,
                        )
                    }
                }
                // 单人失败跳过，不中断整批（§3：没配引擎 / 出不了图就用首字占位）；
                // 整批结束只报一条失败提示，不逐张刷 snackbar。出不了图的顺手借关联联系人的头像。
                .onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    if (firstFailure == null) firstFailure = it.message
                    seedAvatarFromLinkedContact(person)
                }
        }
        if (firstFailure != null) host.reportError(firstFailure)
    }

    /** 附近的人没出过头像时借用关联联系人的头像（V5 §4.4 的反向兜底；联系人也没头像就保持占位）。 */
    private suspend fun seedAvatarFromLinkedContact(person: WxNearbyPerson) {
        val contactId = person.promotedContactId ?: return
        if (person.avatarPath != null) return
        host.updatePhone { current ->
            val contact = current.contacts.firstOrNull { it.id == contactId }
            val contactAvatar = contact?.avatarPath
            if (contactAvatar.isNullOrBlank()) current
            else current.copy(
                nearbyPeople = current.nearbyPeople.map {
                    if (it.id == person.id && it.avatarPath == null) it.copy(
                        avatarPath = contactAvatar,
                        // 借来的头像也带上原图，档案点开看大图同样清晰。
                        avatarOriginalPath = contact.avatarOriginalPath,
                    ) else it
                },
            )
        }
    }

    /**
     * 「同时重新生成头像」：勾选的人用现有 avatarPrompt 强制重出图（旧头像保留到新图成功）。
     * [poses] = 每人本次的镜头指示（弹窗里点镜头切换），以构图要求拼在提示词末尾。
     */
    private suspend fun regenerateAvatars(personIds: Set<String>, poses: Map<String, String> = emptyMap()) {
        if (personIds.isEmpty()) return
        val people = host.data.value.nearbyPeople.filter { it.id in personIds && it.avatarPrompt.isNotBlank() }
        if (people.isEmpty()) return
        launchMediaWork { generateAvatars(people, force = true, poses = poses) }
    }

    // ------------------------------------------------------------------
    // 输入材料收集
    // ------------------------------------------------------------------

    /**
     * 生成 / 刷新共用的背景材料：走 runModuleTask 采到的模块材料（会话世界书设置 / 宏展开 /
     * 正文过滤同聊天）。[nowMillis] = 本轮请求的「现在」（V4 §1.3：手动刷新传 targetTime），
     * 提示词双锚点与时段词按它算；<=0 用当前时钟。
     */
    private suspend fun collectInputs(
        ctx: app.tellev.core.wechat.WxModuleContext,
        nowMillis: Long = 0L,
    ): WechatNearbyGenerator.Inputs {
        val data = host.data.value
        val map = data.map
        val myPlace = map?.places?.firstOrNull { it.name == map.myPlace }
        val now = nowMillis.takeIf { wxTimeKnown(it) } ?: data.nowMillis
        return WechatNearbyGenerator.Inputs(
            worldBackground = ctx.character.trim(),
            worldBookText = ctx.worldBook.trim(),
            storySummary = ctx.story.trim(),
            placeDigest = localPlaces(map).joinToString("\n") { WxMapPlaceTypes.annotate(it.name, it.type) },
            myIdentity = buildString {
                if (ctx.me.isNotBlank()) append(ctx.me)
            }.trim().ifBlank {
                data.userInfo.nickname
            },
            userName = data.userInfo.nickname,
            myPlaceName = myPlace?.displayName.orEmpty().ifBlank { map?.myFogRegion.orEmpty() },
            segmentKey = WechatTimeFormat.nearbySegmentKey(now),
            nowMillis = now,
            refreshedAtMillis = data.nearbyRefreshedAtMillis,
        )
    }

    private fun localPlaces(map: app.tellev.core.wechat.WxMapData?) =
        map?.places.orEmpty().filter { it.region.isBlank() }

    // ------------------------------------------------------------------
    // 时间快进的时钟回写（V4 §1.3）
    // ------------------------------------------------------------------

    /**
     * 刷新成功后回写微信时钟：`nowMillis = max(当前值, AI 回传值, targetTime)`（只进不退，
     * 与聊天回复 `<CurrentDateTime>` 同规则）；AI 没回传或格式坏（=0）时至少快进用户所选时长。
     * [nearbyRefreshedAtMillis] 同步成新时钟，供下一轮算「距上次过去多久」。
     * 只在调用方确认有成功部分后调用（全失败不动钟）。
     */
    private suspend fun advanceClock(targetTime: Long, aiMillis: Long) {
        if (!wxTimeKnown(targetTime)) return
        var advancedTo = WX_TIME_UNSYNCED
        val written = host.updatePhone { current ->
            val next = maxOf(current.nowMillis, aiMillis, targetTime)
            if (next == current.nowMillis && current.nearbyRefreshedAtMillis == next) {
                current
            } else {
                if (next > current.nowMillis) advancedTo = next
                current.copy(nowMillis = next, nearbyRefreshedAtMillis = next)
            }
        }
        // M2（2026-12-25）：微信时钟往前推 → 回写正文最近 AI 楼层的时间标签（经宿主钩子）。
        val sessionId = host.sessionId.value
        if (written && wxTimeKnown(advancedTo) && !sessionId.isNullOrBlank()) {
            host.comms.clockWriteBack?.invoke(sessionId, advancedTo)
        }
    }

    // ------------------------------------------------------------------
    // 骨架
    // ------------------------------------------------------------------

    private fun requireSession(): Boolean {
        if (host.sessionId.value.isNullOrBlank()) {
            host.reportError(UiStrings.get(S.wx_nearby_error_no_session))
            return false
        }
        return true
    }

    /** busy 串行闸：进行中再来一次直接忽略（附近页两个按钮共用、生成中禁重复触发）。 */
    private fun launchBusy(block: suspend () -> Unit) {
        if (_busy.value) return
        _busy.value = true
        host.scope.launch {
            try {
                block()
            } catch (error: Exception) {
                host.reportError(error.message)
            } finally {
                _busy.value = false
            }
        }
    }

    /** 后台生图队列：头像 / 朋友圈配图不占 busy（图槽自己转圈），多轮触发的生图串行排队。 */
    private val mediaMutex = Mutex()

    private fun launchMediaWork(block: suspend () -> Unit) {
        host.scope.launch {
            mediaMutex.withLock {
                try {
                    block()
                } catch (error: kotlinx.coroutines.CancellationException) {
                    throw error
                } catch (error: Exception) {
                    host.reportError(error.message)
                }
            }
        }
    }

    private fun normalizePersonName(name: String): String = name.trim().replace(Regex("\\s+"), "")

    private fun newId(): String = "wxn-${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(6)}"
}