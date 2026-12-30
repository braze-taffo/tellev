package app.tellev.feature.wechat.feed

import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.wechat.WX_ME
import app.tellev.core.wechat.WX_MSG_VIDEO
import app.tellev.core.wechat.WechatActivityOps
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WechatLocalFeedOps
import app.tellev.core.wechat.WechatNearbyGenerator
import app.tellev.core.wechat.WechatRoutine
import app.tellev.core.wechat.WechatPromptKit
import app.tellev.core.wechat.WechatTimeFormat
import app.tellev.core.wechat.WxModuleContext
import app.tellev.core.wechat.WxModuleTask
import app.tellev.core.wechat.WxModuleTaskKinds
import app.tellev.core.wechat.moduleTaskMaterials
import app.tellev.core.wechat.normalizeTier
import app.tellev.core.wechat.WxActivity
import app.tellev.core.wechat.WxContact
import app.tellev.core.wechat.WxFeedPost
import app.tellev.core.wechat.WxMapData
import app.tellev.core.wechat.WxNearbyPerson
import app.tellev.feature.wechat.WxModuleHost
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import app.tellev.core.wechat.WechatGreetingOps

/**
 * 同城动态与活动模块宿主（M6；设计纪要 §7 / §9 / §16 / §17.2）。
 * 负责：动态墙的手动刷新与配图补全（AI 出 3~6 条 + 可顺带发起活动）、用户发帖 / 点赞 / 评论、
 * 作者回复评论（一次调用 1~2 条 + 互动建档）、活动的发布 / 召集 / 建群 / 到点「去现场」
 * 与状态流转。AI 调用一律走 [WxModuleHost.comms] 的 `runModuleGeneration`；提示词、解析
 * 与落库变换都在 core/wechat 的纯函数里（[WechatLocalFeedOps] / [WechatActivityOps]）。
 */
internal class WxFeedModule(private val host: WxModuleHost) {

    /** 一次生成 / 召集 / 建群进行中（防重入；UI 按它禁按钮、显细进度条）。 */
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy

    /**
     * 正在建群的活动 id（2026-12-26）：建群请求在跑时把那张卡的「建活动群」按钮置灰，
     * 点过就有反馈，不会继续闪、继续连点；结束（成功 / 失败）后清空。
     */
    private val _buildingGroup = MutableStateFlow<String?>(null)
    val buildingGroup: StateFlow<String?> = _buildingGroup

    /** 只表示「批量生成互动回复」在跑：顶部待回复条的转圈绑它，不被刷新/召集抢走。 */
    private val _interactionsBusy = MutableStateFlow(false)
    val interactionsBusy: StateFlow<Boolean> = _interactionsBusy

    /** 一次性提示（已建群、好友占位说明等）；UI 弹层确认后 [clearNotice]。 */
    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice

    /** 配图生成过一次但失败的帖 id（本次会话内不再反复重试，避免每次刷新都撞生图引擎）。 */
    private val failedImagePosts = mutableSetOf<String>()

    /** 后台配图任务（同一时间只跑一条，新帖进来时在循环里补上）。 */
    private var imageJob: Job? = null

    /** 用户点掉一次性提示。 */
    fun clearNotice() { _notice.value = null }

    /**
     * 动态上对「已是好友 / 已转正」的作者点「发消息」的占位入口（M6 不跳私聊，
     * 私聊入口在聊天列表；提示一句让用户知道去哪找）。
     */
    fun requestOpenChat() {
        _notice.value = UiStrings.get(S.wx_feed_friend_notice)
    }

    // ------------------------------------------------------------------
    // 动态墙
    // ------------------------------------------------------------------

    /**
     * 进动态 tab：只做本地的活动状态流转（open→live→ended），**不发任何请求**——
     * 不自动生成动态、不自动补配图，动态墙与配图一律由用户点「刷新」手动触发
     * （与附近页同一约定：页面零自动请求）。
     */
    fun openFeed() {
        tickActivities()
    }

    /** 手动刷新（下拉 / 点「刷新」）：无条件再生成一批。 */
    fun refreshFeed() = launchBusy {
        if (!requireSession()) return@launchBusy
        tickActivities()
        generateFeed()
        ensureFeedImages()
        // 发现页灯不再由「刷新响应」点亮：灯由内容现算（momentsUnread / 新人 / 未读等），
        // 刷新本身不是「有新东西要看」（2026-12-28 单源化）。
    }

    /** 用户发帖（authorKind="me"，直接落档不调 AI）。 */
    fun userPost(text: String, placeName: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        host.scope.launch {
            host.updatePhone {
                WechatLocalFeedOps.withUserPost(it, trimmed, placeName, it.nowMillis)
            }
        }
    }

    /** 点赞开关（「me」进出 likes）。 */
    fun toggleLike(postId: String) {
        host.scope.launch {
            host.updatePhone { WechatLocalFeedOps.withToggledLike(it, postId) }
        }
    }

    /**
     * 用户评论（2026-12-26 改批量）：只落本地存档并标「待回复」，不再逐条调 AI。
     * 动态页顶部亮「N 条评论待回复」，点「生成回复」由 [generateInteractions] 一次处理全部。
     */
    fun sendComment(postId: String, text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        host.scope.launch {
            val snapshot = host.data.value
            // 保留旧行为：微信时间没同步不落评论（否则评论文本会带 0 时间戳）。
            if (!snapshot.timeSynced) {
                host.reportError(UiStrings.get(S.wx_error_time_not_synced))
                return@launch
            }
            host.updatePhone { WechatLocalFeedOps.withUserComment(it, postId, trimmed, it.nowMillis) }
        }
    }

    /**
     * 批量生成动态评论的回复：把所有「用户评论了、作者还没回」的帖子合成一次请求，
     * 每个帖子由它自己的作者回 1~2 条；作者已注销的帖子顺手清掉待回复标记。
     */
    fun generateInteractions() {
        if (_busy.value) return
        _busy.value = true
        _interactionsBusy.value = true
        host.scope.launch {
            try {
                val snapshot = host.data.value
                if (!snapshot.timeSynced) {
                    host.reportError(UiStrings.get(S.wx_error_time_not_synced))
                    return@launch
                }
                val pending = WechatLocalFeedOps.pendingInteractions(snapshot)
                if (pending.isEmpty()) return@launch
                val items = mutableListOf<WechatLocalFeedOps.PendingInteraction>()
                val orphanPostIds = mutableSetOf<String>()
                for ((post, pendingComments) in pending) {
                    val author = feedAuthorOf(snapshot, post)
                    if (author == null) {
                        orphanPostIds += post.id
                        continue
                    }
                    val comments = pendingComments.map { it.text.trim() }
                    val commentIds = pendingComments.mapTo(HashSet()) { it.id }
                    val likedPosts = snapshot.localFeed?.posts.orEmpty()
                        .filter {
                            it.id != post.id && it.authorId == post.authorId &&
                                it.authorKind == post.authorKind && WX_ME in it.likes
                        }
                        .take(2)
                        .map { it.text }
                    items += WechatLocalFeedOps.PendingInteraction(
                        postId = post.id,
                        author = author,
                        postText = post.text,
                        placeName = placeNameOf(snapshot, post.placeName),
                        comments = comments,
                        commentIds = commentIds,
                        likedPosts = likedPosts,
                    )
                }
                // 作者已注销的帖：发请求前就清掉，避免 AI 失败时提示条被不可回复的计数卡住。
                if (orphanPostIds.isNotEmpty()) {
                    host.updatePhone { WechatLocalFeedOps.clearAwaitingForPosts(it, orphanPostIds) }
                }
                if (items.isEmpty()) return@launch
                val sessionId = host.sessionId.value
                val ctx = sessionId?.let {
                    runCatching {
                        host.comms.collectModuleContext(
                            it, snapshot,
                            moduleTaskMaterials(WxModuleTaskKinds.FEED_INTERACTIONS),
                            WxModuleTaskKinds.FEED_INTERACTIONS,
                        )
                    }.getOrNull()
                } ?: WxModuleContext()
                val prompt = WechatLocalFeedOps.buildBatchReplyPrompt(
                    items = items,
                    myName = snapshot.userInfo.nickname.ifBlank { "User" },
                    dayPart = WechatNearbyGenerator.dayPartLabel(WechatTimeFormat.nearbySegmentKey(snapshot.nowMillis)),
                    ctx = ctx,
                )
                val reply = if (sessionId != null) {
                    host.comms.runModuleTask(
                        sessionId, snapshot,
                        WxModuleTask(
                            kind = WxModuleTaskKinds.FEED_INTERACTIONS,
                            prompt = prompt,
                            userTurn = WechatLocalFeedOps.COMMENT_REPLY_USER_TURN,
                            validate = {
                                WechatLocalFeedOps.hasBatchReplyPayload(it) &&
                                    WechatLocalFeedOps.parseBatchReplies(it, items.size).isNotEmpty()
                            },
                        ),
                    )
                } else {
                    host.comms.runModuleGeneration(prompt.joined(), WechatLocalFeedOps.COMMENT_REPLY_USER_TURN)
                }
                if (!reply.ok) {
                    host.reportError(reply.error)
                    return@launch
                }
                val parsed = WechatLocalFeedOps.parseBatchReplies(reply.text, items.size)
                if (parsed.isEmpty()) {
                    host.reportError(UiStrings.get(S.wx_error_parse_failed))
                    return@launch
                }
                host.updatePhone { data ->
                    val (after, nearbyAuthors) = WechatLocalFeedOps.withBatchReplies(
                        data, items, parsed, data.nowMillis,
                    )
                    var result = after
                    nearbyAuthors.forEach { personId ->
                        result = WechatLocalFeedOps.withFeedChatNote(result, personId)
                    }
                    result
                }
            } finally {
                _busy.value = false
                _interactionsBusy.value = false
            }
        }
    }

    // ------------------------------------------------------------------
    // 活动
    // ------------------------------------------------------------------

    /** 用户发布活动（发起人 = 我；时间档位在 core 的 [WechatActivityOps.resolveStartMillis] 解）。 */
    fun publishActivity(
        title: String,
        description: String,
        placeName: String,
        timeBucket: String,
        maxPeople: Int,
        /** 性别要求与比例：由发布弹层显式给出（默认值只在弹层初值处定义一次，避免两套默认漂移）。 */
        genderFilter: String,
        maleRatio: Int,
        femaleRatio: Int,
    ) {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) {
            host.reportError(UiStrings.get(S.wx_activity_need_title))
            return
        }
        host.scope.launch {
            host.updatePhone { current ->
                WechatActivityOps.withUserActivity(
                    data = current,
                    title = trimmed,
                    description = description,
                    placeName = placeName,
                    startMillis = WechatActivityOps.resolveStartMillis(current.nowMillis, timeBucket),
                    maxPeople = maxPeople,
                    nowMillis = current.nowMillis,
                    genderFilter = genderFilter,
                    maleRatio = maleRatio,
                    femaleRatio = femaleRatio,
                )
            }
        }
    }

    /** 召集：一次调用让 AI 从名单里挑人报名（发起人与用户占掉自己那份席位）。 */
    fun recruit(activityId: String) {
        if (_busy.value) return
        _busy.value = true
        host.scope.launch {
            try {
                val snapshot = host.data.value
                val sessionId = host.sessionId.value
                val activity = snapshot.activities.firstOrNull { it.id == activityId } ?: return@launch
                val roster = WechatLocalFeedOps.roster(snapshot)
                val candidates = recruitCandidates(snapshot, activity, roster)
                if (candidates.isEmpty()) {
                    host.reportError(UiStrings.get(S.wx_activity_no_candidates))
                    return@launch
                }
                // 2026-12-26：满员（名额 0）直接返回，不再按「至少 1 个」白跑一次 AI 请求。
                val needed = WechatActivityOps.participantQuota(activity, activity.participantIds.size)
                if (needed <= 0) return@launch
                val ctx = sessionId?.let {
                    runCatching {
                        host.comms.collectModuleContext(it, snapshot, moduleTaskMaterials(WxModuleTaskKinds.RECRUIT), WxModuleTaskKinds.RECRUIT)
                    }.getOrNull()
                } ?: WxModuleContext()
                val prompt = WechatActivityOps.buildRecruitPrompt(
                    activity = activity,
                    placeName = placeNameOf(snapshot, activity.placeName),
                    // §4 修订：AI 要判「时间上说得通」，得给它活动的开始时刻。
                    startLine = WechatNearbyGenerator.nowAnchor(activity.startMillis),
                    organizerName = organizerNameOf(snapshot, activity),
                    candidates = candidates,
                    needed = needed,
                    dayPart = WechatNearbyGenerator.dayPartLabel(WechatTimeFormat.nearbySegmentKey(snapshot.nowMillis)),
                    ctx = ctx,
                )
                val reply = if (sessionId != null) {
                    host.comms.runModuleTask(
                        sessionId, snapshot,
                        WxModuleTask(
                            kind = WxModuleTaskKinds.RECRUIT,
                            prompt = prompt,
                            userTurn = WechatActivityOps.USER_TURN,
                            context = ctx,
                            validate = { WechatActivityOps.hasRecruitPayload(it, roster) },
                        ),
                    )
                } else {
                    host.comms.runModuleGeneration(prompt.joined(), WechatActivityOps.USER_TURN)
                }
                if (!reply.ok) {
                    host.reportError(reply.error)
                    return@launch
                }
                val picked = WechatActivityOps.parseRecruitReply(reply.text, candidates, needed, roster)
                if (picked.isEmpty()) {
                    host.reportError(UiStrings.get(S.wx_error_parse_failed))
                    return@launch
                }
                host.updatePhone { WechatActivityOps.withRecruits(it, activityId, picked) }
            } finally {
                _busy.value = false
            }
        }
    }

    /** 发起人的显示名（§4 修订：不再打印内部 id；发起人是用户时是昵称）。 */
    private fun organizerNameOf(data: WechatData, activity: WxActivity): String =
        if (activity.organizerKind == WechatActivityOps.ORGANIZER_ME) {
            data.userInfo.nickname.ifBlank { "User" }
        } else {
            data.groupMember(activity.organizerId)?.displayName().orEmpty()
                .ifBlank { activity.organizerId }
        }

    /** 手动勾选参与者（不调 AI）。 */
    fun pickParticipants(activityId: String, participantIds: List<String>) {
        if (participantIds.isEmpty()) return
        host.scope.launch {
            host.updatePhone { WechatActivityOps.withPickedParticipants(it, activityId, participantIds) }
        }
    }

    /** 建活动群：参与者以原 id 进群（拍板 #9 不再转正）→ 建 WX_CHAT_GROUP → AI 开场消息落群。 */
    fun buildActivityGroup(activityId: String) {
        if (_busy.value) return
        _busy.value = true
        _buildingGroup.value = activityId
        host.scope.launch {
            try {
                val snapshot = host.data.value
                val sessionId = host.sessionId.value
                val activity = snapshot.activities.firstOrNull { it.id == activityId } ?: return@launch
                if (activity.groupId.isNotBlank()) return@launch
                val participantPeople = participantsOf(snapshot, activity)
                if (participantPeople.isEmpty()) {
                    host.reportError(UiStrings.get(S.wx_activity_no_candidates))
                    return@launch
                }
                // 2026-12-26：发起人不是用户时也进群、进开场名单，且开场第一句由发起人说。
                val organizer = if (activity.organizerKind != WechatActivityOps.ORGANIZER_ME) {
                    candidateOf(snapshot, activity.organizerId)
                } else {
                    null
                }
                val speakers = buildList {
                    organizer?.let { add(it) }
                    addAll(participantPeople.map { it.candidate })
                }
                val ctx = sessionId?.let {
                    runCatching {
                        host.comms.collectModuleContext(it, snapshot, moduleTaskMaterials(WxModuleTaskKinds.ACTIVITY_GROUP_OPENING), WxModuleTaskKinds.ACTIVITY_GROUP_OPENING)
                    }.getOrNull()
                } ?: WxModuleContext()
                val prompt = WechatActivityOps.buildGroupOpeningPrompt(
                    activity = activity,
                    placeName = placeNameOf(snapshot, activity.placeName),
                    participants = speakers,
                    myName = snapshot.userInfo.nickname.ifBlank { "User" },
                    dayPart = WechatNearbyGenerator.dayPartLabel(WechatTimeFormat.nearbySegmentKey(snapshot.nowMillis)),
                    ctx = ctx,
                    organizerName = if (organizer != null) organizerNameOf(snapshot, activity) else "",
                )
                val reply = if (sessionId != null) {
                    host.comms.runModuleTask(
                        sessionId, snapshot,
                        WxModuleTask(
                            kind = WxModuleTaskKinds.ACTIVITY_GROUP_OPENING,
                            prompt = prompt,
                            userTurn = WechatActivityOps.OPENING_USER_TURN,
                            context = ctx,
                            validate = { WechatActivityOps.hasOpeningPayload(it) },
                        ),
                    )
                } else {
                    host.comms.runModuleGeneration(prompt.joined(), WechatActivityOps.OPENING_USER_TURN)
                }
                val lines = if (reply.ok) {
                    val parsed = WechatActivityOps.parseOpeningLines(reply.text, speakers)
                    // 发起人先说：AI 写了发起人的行就把它挪到第一行；没写不硬塞。
                    if (organizer != null) {
                        val first = parsed.indexOfFirst { it.senderId == organizer.id }
                        if (first > 0) listOf(parsed[first]) + parsed.filterIndexed { i, _ -> i != first } else parsed
                    } else {
                        parsed
                    }
                } else {
                    host.reportError(reply.error)
                    emptyList()
                }
                val updated = host.updatePhone {
                    WechatActivityOps.withActivityGroup(it, activityId, lines, it.nowMillis)
                }
                if (updated) _notice.value = UiStrings.get(S.wx_activity_group_done)
            } finally {
                _buildingGroup.value = null
                _busy.value = false
            }
        }
    }

    /**
     * 「去现场」（live 时卡片按钮）：生成开场，回调给 UI 填进正文输入框（M7 接线）。
     * 2026-12-25 §3.3：开场改成与建群开场同格式 `名字: 内容` 行，落进活动群（AI 消息）
     * 并回填正文输入框；群还没建时只回填不落群。
     */
    fun goOnsite(activityId: String, onOpening: (String) -> Unit) {
        if (_busy.value) {
            onOpening("")
            return
        }
        _busy.value = true
        host.scope.launch {
            try {
                val snapshot = host.data.value
                val sessionId = host.sessionId.value
                val activity = snapshot.activities.firstOrNull { it.id == activityId } ?: run {
                    onOpening(""); return@launch
                }
                val people = participantsOf(snapshot, activity)
                val ctx = sessionId?.let {
                    runCatching {
                        host.comms.collectModuleContext(it, snapshot, moduleTaskMaterials(WxModuleTaskKinds.ACTIVITY_ENCOUNTER), WxModuleTaskKinds.ACTIVITY_ENCOUNTER)
                    }.getOrNull()
                } ?: WxModuleContext()
                val prompt = WechatActivityOps.buildEncounterPrompt(
                    activity = activity,
                    placeName = placeNameOf(snapshot, activity.placeName),
                    participants = people.map { it.candidate },
                    myName = snapshot.userInfo.nickname.ifBlank { "User" },
                    myPlaceName = myPlaceNameOf(snapshot),
                    dayPart = WechatNearbyGenerator.dayPartLabel(WechatTimeFormat.nearbySegmentKey(snapshot.nowMillis)),
                    ctx = ctx,
                )
                val reply = if (sessionId != null) {
                    host.comms.runModuleTask(
                        sessionId, snapshot,
                        WxModuleTask(
                            kind = WxModuleTaskKinds.ACTIVITY_ENCOUNTER,
                            prompt = prompt,
                            userTurn = WechatActivityOps.OPENING_USER_TURN,
                            context = ctx,
                            validate = { WechatActivityOps.hasOpeningPayload(it) },
                        ),
                    )
                } else {
                    host.comms.runModuleGeneration(prompt.joined(), WechatActivityOps.OPENING_USER_TURN)
                }
                if (!reply.ok) {
                    host.reportError(reply.error)
                    onOpening("")
                    return@launch
                }
                val lines = WechatActivityOps.parseOpeningLines(reply.text, people.map { it.candidate })
                val opening = WechatActivityOps.openingText(lines)
                if (opening.isBlank()) {
                    host.reportError(UiStrings.get(S.wx_error_parse_failed))
                } else {
                    // 偶遇开场落进活动群（AI 消息）；群已建且行能对回人才落。
                    if (activity.groupId.isNotBlank()) {
                        host.updatePhone { WechatActivityOps.withGroupMessages(it, activity.groupId, lines, it.nowMillis) }
                    }
                }
                onOpening(opening)
            } finally {
                _busy.value = false
            }
        }
    }

    /** 手动结束活动（群保留）。 */
    fun endActivity(activityId: String) {
        host.scope.launch {
            host.updatePhone { WechatActivityOps.withEnded(it, activityId) }
        }
    }

    // ------------------------------------------------------------------
    // 输入材料收集
    // ------------------------------------------------------------------

    /**
     * 动态刷新的任务输入（恒注部分，拍板 #5）：背景材料改走 `feedContext` 裁过的
     * [WxModuleContext]，这里只收地点词典 / 名单行 / 同城事件 / 我的位置 / 时段。
     */
    private suspend fun collectInputs(data: WechatData): WechatLocalFeedOps.FeedInputs {
        val map = data.map
        val segmentKey = WechatTimeFormat.nearbySegmentKey(data.nowMillis)
        val myPlace = map?.places?.firstOrNull { it.name == map.myPlace }
        return WechatLocalFeedOps.FeedInputs(
            placeDigest = localPlaces(map).joinToString("\n") { place ->
                "- ${place.name}：${place.displayName}（${place.type}）"
            },
            authorsDigest = rosterDigest(data),
            localEvents = data.localEvents.joinToString("\n") { "- ${it.text}" },
            myPlaceName = myPlace?.displayName.orEmpty().ifBlank { map?.myFogRegion.orEmpty() },
            dayPart = WechatNearbyGenerator.dayPartLabel(segmentKey),
        )
    }

    /**
     * 可发帖名单行（拍板 #6/#7：AI 抄名字，名单 = roster + 身份 / 关系 / 住处 / 此刻在 /
     * 近况 / 人设一句话）。联系人行吃 `contactPromptLine(slim = true)` 的字段；附近的人行
     * 用档案的 身份 / 地点 / 近况。宏展开需要共享上下文，这里按需取一次。
     */
    private suspend fun rosterDigest(data: WechatData): String {
        val sessionId = host.sessionId.value
        val shared = sessionId?.let {
            runCatching { host.comms.sharedContext(it, data) }.getOrNull()
        } ?: app.tellev.core.wechat.WxSharedContext(userName = data.userInfo.nickname.ifBlank { "User" })
        return WechatLocalFeedOps.roster(data).take(24).mapNotNull { entry ->
            when (entry.kind) {
                WechatLocalFeedOps.KIND_CONTACT -> {
                    val contact = data.contact(entry.id) ?: return@mapNotNull null
                    buildString {
                        append("* ${entry.name}")
                        // 身份 / 关系 / 住处（瘦身行自带前导逗号；宏展开后截断）。
                        WechatGreetingOps.contactPromptLine(data, contact, slim = true)?.let { line ->
                            append(shared.expand(line).take(160))
                        }
                        WechatRoutine.effectivePlace(data, contact, data.nowMillis)?.first
                            ?.takeIf { it.isNotBlank() }?.let { append("，此刻在 $it") }
                        val persona = WechatGreetingOps.contactPersonaText(data, contact).ifBlank {
                            WechatGreetingOps.contactRelationText(data, contact)
                        }
                        if (persona.isNotBlank()) append("｜${shared.expand(persona).take(120)}")
                    }
                }
                else -> {
                    val person = data.nearbyPeople.firstOrNull { it.id == entry.id } ?: return@mapNotNull null
                    buildString {
                        append("* ${entry.name}")
                        person.profile.identity.takeIf { it.isNotBlank() }?.let { append("，身份 $it") }
                        person.placeName.takeIf { it.isNotBlank() }?.let { append("，此刻在 $it") }
                        person.statusText.takeIf { it.isNotBlank() }?.let { append("｜近况：$it") }
                        append("｜${WechatGreetingProfile.personaOf(person, host).take(120)}")
                    }
                }
            }
        }.joinToString("\n")
    }

    /** 已转正且联系人还在档的附近条目：不再作为独立的附近人参与动态作者/召集（联系人是同一人）。 */
    private fun WxNearbyPerson.hasLinkedContact(data: WechatData): Boolean =
        promotedContactId != null && data.contact(promotedContactId) != null

    /**
     * 此刻在远方雾区的联系人（不在本地主城）：同城动态不发他的帖、同城活动也不请他。
     * 常驻远方区域（[WxContact.placeRegion]）或标签 / 作息解析出远方 region 都算远方；
     * 解析不出位置（无地图数据 / manual 且地点已失效）按本地处理，与原先行为一致。
     */
    private fun WxContact.isAwayFromCity(data: WechatData, nowMillis: Long): Boolean {
        if (placeRegion.isNotBlank()) return true
        return WechatRoutine.effectivePlace(data, contact = this, nowMillis = nowMillis)?.second.orEmpty().isNotBlank()
    }

    /** 动态作者（附近的人或联系人）转成协议里的作者结构；查不到返回 null。 */
    private suspend fun feedAuthorOf(data: WechatData, post: WxFeedPost): WechatLocalFeedOps.FeedAuthor? {
        if (post.authorKind == WechatLocalFeedOps.KIND_CONTACT) {
            val contact = data.contact(post.authorId) ?: return null
            return WechatLocalFeedOps.FeedAuthor(
                id = contact.id,
                name = contact.displayName(),
                kind = WechatLocalFeedOps.KIND_CONTACT,
                persona = WechatGreetingOps.contactPersonaText(data, contact).ifBlank {
                    WechatGreetingOps.contactRelationText(data, contact)
                }.take(120),
            )
        }
        val person = WechatLocalFeedOps.authorPerson(data, post.authorId) ?: return null
        return WechatLocalFeedOps.FeedAuthor(
            id = person.id,
            name = person.name,
            kind = WechatLocalFeedOps.KIND_NEARBY,
            persona = WechatGreetingProfile.personaOf(person, host),
            statusText = person.statusText,
        )
    }

    /**
     * 召集候选：名单（roster）减去已是参与者的，再排除发起人自己（§4 修订 #4——AI 发起的
     * 活动里发起人此前也在候选里）。候选行按名字列（拍板 #6）。
     */
    private suspend fun recruitCandidates(
        data: WechatData,
        activity: WxActivity,
        roster: List<WechatLocalFeedOps.RosterEntry>,
    ): List<WechatActivityOps.Candidate> {
        val taken = activity.participantIds.toSet()
        val out = mutableListOf<WechatActivityOps.Candidate>()
        for (entry in roster) {
            if (entry.id in taken || entry.id == activity.organizerId) continue
            when (entry.kind) {
                WechatLocalFeedOps.KIND_CONTACT -> {
                    val contact = data.contact(entry.id) ?: continue
                    out += WechatActivityOps.Candidate(
                        id = contact.id,
                        name = entry.name,
                        persona = WechatGreetingOps.contactPersonaText(data, contact).ifBlank {
                            WechatGreetingOps.contactRelationText(data, contact)
                        }.take(120),
                        placeName = WechatRoutine.effectivePlace(data, contact, data.nowMillis)?.first.orEmpty(),
                        gender = WechatActivityOps.genderLabel(contact.gender),
                    )
                }
                else -> {
                    val person = data.nearbyPeople.firstOrNull { it.id == entry.id } ?: continue
                    out += WechatActivityOps.Candidate(
                        id = person.id,
                        name = entry.name,
                        persona = WechatGreetingProfile.personaOf(person, host).take(120),
                        placeName = person.placeName,
                        mood = person.mood?.mood.orEmpty(),
                        gender = WechatActivityOps.genderLabel(person.gender),
                    )
                }
            }
        }
        return out
    }

    /** 参与者现状（含人设），建群开场 / 去现场共用。 */
    private suspend fun participantsOf(
        data: WechatData,
        activity: WxActivity,
    ): List<ParticipantWithId> {
        val map = data.map
        val out = mutableListOf<ParticipantWithId>()
        for (participantId in activity.participantIds) {
            val person = data.nearbyPeople.firstOrNull { it.id == participantId }
            if (person != null) {
                out += ParticipantWithId(
                    personId = person.id,
                    contactId = person.promotedContactId.orEmpty(),
                    candidate = WechatActivityOps.Candidate(
                        id = person.id,
                        name = person.name,
                        persona = WechatGreetingProfile.personaOf(person, host).take(160),
                        placeName = person.placeName,
                        gender = WechatActivityOps.genderLabel(person.gender),
                    ),
                )
                continue
            }
            val contact = data.contact(participantId)
            if (contact != null) {
                out += ParticipantWithId(
                    personId = "",
                    contactId = contact.id,
                    candidate = WechatActivityOps.Candidate(
                        id = contact.id,
                        name = contact.displayName(),
                        persona = WechatGreetingOps.contactPersonaText(data, contact).ifBlank {
                            WechatGreetingOps.contactRelationText(data, contact)
                        }.take(160),
                        placeName = WechatRoutine.effectivePlace(data, contact, data.nowMillis)?.first.orEmpty(),
                        gender = WechatActivityOps.genderLabel(contact.gender),
                    ),
                )
            }
        }
        return out
    }

    /** 任意 id（附近的人 / 联系人）→ 候选（人设文本），建群开场给发起人用；找不到返回 null。 */
    private suspend fun candidateOf(data: WechatData, id: String): WechatActivityOps.Candidate? {
        data.nearbyPeople.firstOrNull { it.id == id }?.let { person ->
            return WechatActivityOps.Candidate(
                id = person.id,
                name = person.name,
                persona = WechatGreetingProfile.personaOf(person, host).take(160),
                placeName = person.placeName,
                mood = person.mood?.mood.orEmpty(),
                gender = WechatActivityOps.genderLabel(person.gender),
            )
        }
        val contact = data.contact(id) ?: return null
        return WechatActivityOps.Candidate(
            id = contact.id,
            name = contact.displayName(),
            persona = WechatGreetingOps.contactPersonaText(data, contact).ifBlank {
                WechatGreetingOps.contactRelationText(data, contact)
            }.take(160),
            placeName = WechatRoutine.effectivePlace(data, contact, data.nowMillis)?.first.orEmpty(),
            gender = WechatActivityOps.genderLabel(contact.gender),
        )
    }

    /** 一个参与者：附近的人 id（可能还没转正）与转正后的联系人 id（建群成员用）。 */
    private data class ParticipantWithId(
        val personId: String,
        val contactId: String,
        val candidate: WechatActivityOps.Candidate,
    )

    // ------------------------------------------------------------------
    // 骨架
    // ------------------------------------------------------------------

    /** 动态刷新落盘：动态 + AI 顺带发起的活动一起写（拍板 #5：迁 runModuleTask，走预设管线）。 */
    private suspend fun generateFeed() {
        val data = host.data.value
        if (!data.timeSynced) {
            host.reportError(UiStrings.get(S.wx_error_time_not_synced))
            return
        }
        val map = data.map ?: run {
            host.reportError(UiStrings.get(S.wx_nearby_error_no_map))
            return
        }
        val sessionId = host.sessionId.value ?: run {
            host.reportError(UiStrings.get(S.wx_nearby_error_no_session))
            return
        }
        // feedContext 裁过的背景材料（拍板 #5）；ctx.feed 已是「已有动态」摘要（避开选题重复）。
        val ctx = runCatching {
            host.comms.collectModuleContext(sessionId, data, moduleTaskMaterials(WxModuleTaskKinds.FEED), WxModuleTaskKinds.FEED)
        }.getOrDefault(WxModuleContext())
        val inputs = collectInputs(data)
        // 内容版本（提示词设置顶部那一档）决定这批动态是纯文字 / 配图 / 配视频。
        val tier = normalizeTier(host.settingsStore.load().contentTier)
        val prompt = WechatLocalFeedOps.buildFeedPrompt(
            inputs = inputs,
            count = (WechatLocalFeedOps.FEED_MIN..WechatLocalFeedOps.FEED_MAX).random(),
            myName = data.userInfo.nickname.ifBlank { "User" },
            tier = tier,
            ctx = ctx,
        )
        val reply = host.comms.runModuleTask(
            sessionId, data,
            WxModuleTask(
                kind = WxModuleTaskKinds.FEED,
                prompt = prompt,
                userTurn = WechatLocalFeedOps.USER_TURN,
                context = ctx,
                validate = { WechatLocalFeedOps.hasFeedPayload(it) },
            ),
        )
        if (!reply.ok) {
            host.reportError(reply.error)
            return
        }
        val validPlaceNames = localPlaces(map).map { it.name }.toSet()
        val roster = WechatLocalFeedOps.roster(data)
        val drafts = WechatLocalFeedOps.parseFeedDrafts(reply.text, roster, validPlaceNames, tier)
        val activityDrafts = WechatActivityOps.parseActivityDrafts(
            reply = reply.text,
            roster = roster,
            validPlaceNames = validPlaceNames,
            nowMillis = data.nowMillis,
        )
        if (drafts.isEmpty() && activityDrafts.isEmpty()) {
            host.reportError(UiStrings.get(S.wx_error_parse_failed))
            return
        }
        host.updatePhone { current ->
            val afterFeed = WechatLocalFeedOps.applyFeedRefresh(current, drafts, current.nowMillis)
            WechatActivityOps.withActivityDrafts(afterFeed, activityDrafts)
        }
        ensureFeedImages()
    }

    /**
     * 动态媒体（M6 遗留补齐）：文字先落档出卡片，媒体在后台一条条生成再回填
     * [app.tellev.core.wechat.WxFeedPost.imagePath]（图片走头像出图管线
     * [app.tellev.core.wechat.WechatComms.generateAvatarImage]，视频走共享媒体管线的视频分支
     * [app.tellev.core.wechat.WechatComms.generateFeedVideo]，都不等生成完才刷新）。
     * 没配引擎 / 内容版本是文字版（没有媒体提示词）就什么都不做，UI 保持占位。
     */
    private fun ensureFeedImages() {
        if (imageJob?.isActive == true) return
        val sessionId = host.sessionId.value ?: return
        if (WechatLocalFeedOps.postsAwaitingImage(host.data.value, failedImagePosts).isEmpty()) return
        imageJob = host.scope.launch {
            if (!runCatching { host.comms.imageGenerationReady() }.getOrDefault(false)) return@launch
            // 循环到没有待生成的帖：期间刷新落的新帖也能接上。
            while (true) {
                val post = WechatLocalFeedOps.postsAwaitingImage(host.data.value, failedImagePosts).firstOrNull() ?: break
                if (post.mediaType == WX_MSG_VIDEO) {
                    runCatching { host.comms.generateFeedVideo(post.imagePrompt) }
                        .onSuccess { media ->
                            host.updatePhone { current ->
                                WechatLocalFeedOps.withPostImage(
                                    current,
                                    post.id,
                                    media.relativePath,
                                    media.format,
                                    media.posterPath,
                                )
                            }
                        }
                        .onFailure {
                            // 单条失败跳过不中断整批；本次会话不再重试这条。
                            failedImagePosts += post.id
                        }
                } else {
                    runCatching { host.comms.generateAvatarImage(sessionId, post.id, post.imagePrompt) }
                        .onSuccess { image ->
                            host.updatePhone { current ->
                                WechatLocalFeedOps.withPostImage(current, post.id, image.originalPath)
                            }
                        }
                        .onFailure {
                            failedImagePosts += post.id
                        }
                }
            }
        }
    }

    /** 活动状态流转一遍（open→live→ended；无变化时纯函数自己短路）。 */
    private fun tickActivities() {
        host.scope.launch {
            host.updatePhone { WechatActivityOps.applyStatusFlow(it, it.nowMillis) }
        }
    }

    /** 地点显示名（用户改名优先）。 */
    private fun placeNameOf(data: WechatData, placeName: String): String =
        data.map?.places?.firstOrNull { it.name == placeName }?.displayName.orEmpty()

    /** 「我」此刻所在地点名（偶遇开场交代来处用）。 */
    private fun myPlaceNameOf(data: WechatData): String {
        val map = data.map ?: return ""
        return map.places.firstOrNull { it.name == map.myPlace }?.displayName
            ?.ifBlank { map.myFogRegion } ?: map.myFogRegion
    }

    private fun localPlaces(map: WxMapData?) = map?.places.orEmpty().filter { it.region.isBlank() }

    /** 当前会话选中的世界书：有会话级设置就用它（与聊天 `forSession` 同口径），否则回落全局设置。 */
    private suspend fun selectedWorldBookIds(data: WechatData): List<String> =
        data.sessionSettings?.worldBookIds ?: host.settingsStore.load().worldBookIds

    private fun requireSession(): Boolean {
        if (host.sessionId.value.isNullOrBlank()) {
            host.reportError(UiStrings.get(S.wx_nearby_error_no_session))
            return false
        }
        return true
    }

    /** busy 串行闸：进行中再来一次直接忽略（防连点）。 */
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
}

/**
 * 世界书角色 / 生成档案的人设文本读取（附近的人第 2 类实时读世界书条目，其余用结构化档案）。
 * 放在模块层是因为要碰 [WxModuleHost.dataStore]；core 的纯函数收不进 host。
 */
private object WechatGreetingProfile {

    /** 人设文本：世界书条目正文优先（实时读，条目被改跟着变；宏已展开），否则结构化档案。 */
    suspend fun personaOf(person: WxNearbyPerson, host: WxModuleHost): String {
        val ref = person.worldBookRef
        if (person.source == "worldbook" && ref != null) {
            val entry = runCatching {
                host.dataStore.readWorldBook(ref.bookId).entries.firstOrNull { it.id == ref.entryId }
            }.getOrNull()
            if (entry != null && entry.content.isNotBlank()) {
                val shared = host.sessionId.value?.let {
                    runCatching { host.comms.sharedContext(it, host.data.value) }.getOrNull()
                }
                val content = shared?.expand(entry.content) ?: entry.content
                return content.take(1200)
            }
        }
        return WechatGreetingOps.profileText(person)
    }
}
