package app.tellev.feature.wechat.feed

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tellev.R
import app.tellev.core.wechat.NearbyChatStore
import app.tellev.core.wechat.WX_BRANCH_PROTAGONIST_GROUP
import app.tellev.core.wechat.WechatActivityOps
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WechatLocalFeedOps
import app.tellev.core.wechat.WechatRoutine
import app.tellev.core.wechat.WxActivity
import app.tellev.feature.wechat.Wx
import app.tellev.feature.wechat.WxActionSheet
import app.tellev.feature.wechat.WxActionSheetItem
import app.tellev.feature.wechat.WxDialog
import app.tellev.feature.wechat.WxNoticeBar
import app.tellev.feature.wechat.WxSlideOver
import app.tellev.feature.wechat.WxTextButton
import app.tellev.feature.wechat.WxTextField
import app.tellev.feature.wechat.WechatViewModel
import app.tellev.feature.wechat.greeting.WxGreetingWindow
import app.tellev.feature.wechat.nearby.WxNearbyProfileSheet
import app.tellev.feature.wechat.nearby.wxNearbyTagState

/**
 * 附近的人页的第二段 tab「附近动态」（M6；设计纪要 §7 / §9 / §15.4）。
 * 动态墙（BBS / 微博感）：AI 发小动态（进 tab 懒刷新 / 点「刷新」强刷）、用户发帖、
 * 点赞、评论与作者回复、动态上直接打招呼（推 M5 的打招呼窗口层）；
 * 活动区：发布（弹层表单）/ 召集 / 手动选人 / 建活动群 / 到点「去现场」（生成偶遇开场，
 * 经 [onEncounterOpening] 回调预填正文输入框——M7 接线）。
 */
@Composable
internal fun WxLocalFeedTab(
    viewModel: WechatViewModel,
    onEncounterOpening: (String) -> Unit = {},
    /** 发消息 / 进活动群：交给宿主关模块层并打开目标聊天窗口（WechatScreen 接线）。 */
    onOpenChat: (String) -> Unit = {},
    /** 敲门窗口 ⋯ 菜单「剧情分支」出口：转交宿主打开分支创建页（陌生人也能开分支）。 */
    onOpenStoryBranch: (String, String) -> Unit = { _, _ -> },
    /** 敲门窗口「剧情分支进行中」横幅「查看」出口：转交宿主打开指定分支窗口。 */
    onOpenBranchWindow: (String) -> Unit = {},
    /** 活动参与人里的纯好友联系人（没附近档案）：交给宿主打开联系人资料页（屏幕级推层）。 */
    onOpenContactProfile: (String) -> Unit = {},
    /** 已创建过分支的 (主角类型, 主角 id) 集合（2026-12-28）：活动卡「分支」按钮的显隐依据。 */
    branchTargets: Set<Pair<String, String>> = emptySet(),
    /** 临时会话位置气泡点击 → 地图聚焦（2026-12-30）：交给宿主打开/定位地图。 */
    onOpenLocationInMap: (String, String, String?) -> Unit = { _, _, _ -> },
    /** 临时会话位置提示弹窗「去地图」→ 宿主裸开地图。 */
    onOpenChatMap: () -> Unit = {},
) {
    val module = viewModel.feedModule
    val data by viewModel.data.collectAsState()
    val busy by module.busy.collectAsState()
    val interactionsBusy by module.interactionsBusy.collectAsState()
    /** 正在建群的活动 id（点过「建活动群」→ 该卡按钮置灰，直到请求结束）。 */
    val buildingGroup by module.buildingGroup.collectAsState()
    val notice by module.notice.collectAsState()

    var postDraft by rememberSaveable { mutableStateOf("") }
    var expandedPostId by rememberSaveable { mutableStateOf<String?>(null) }
    var commentDraft by rememberSaveable { mutableStateOf("") }
    var greetingPersonId by rememberSaveable { mutableStateOf<String?>(null) }
    var publishDialog by rememberSaveable { mutableStateOf(false) }
    // 发布活动暂未开放：入口置灰，点击只提示。
    var publishUnavailable by rememberSaveable { mutableStateOf(false) }
    var pickActivityId by rememberSaveable { mutableStateOf<String?>(null) }
    // 活动详情页与档案面板（2026-12-28）：整卡点开详情，详情/卡上点头像看人。
    // 详情层退场动画期间用最后一次的非空 id 撑住滑完（同 WechatScreen 资料页的做法）。
    var detailActivityId by rememberSaveable { mutableStateOf<String?>(null) }
    var lastDetailActivityId by remember { mutableStateOf<String?>(null) }
    var profilePersonId by rememberSaveable { mutableStateOf<String?>(null) }

    // 打招呼层开着时返回键先关它（页面在 WechatScreen 的 SlideOver 里组合得更晚，BackHandler 优先）。
    BackHandler(enabled = greetingPersonId != null) { greetingPersonId = null }
    // 详情页 / 档案面板开着时返回键先关自己（后组合的优先）。
    BackHandler(enabled = detailActivityId != null) { detailActivityId = null }
    BackHandler(enabled = profilePersonId != null) { profilePersonId = null }

    // 进 tab：只做本地活动状态流转，不发任何请求；动态墙 / 配图全部由「刷新」手动触发。
    LaunchedEffect(Unit) { module.openFeed() }
    // 从动态卡打开某个人的打招呼会话，同样算「看过」→ 清该人的「新」角标。
    LaunchedEffect(greetingPersonId) {
        greetingPersonId?.let(viewModel.nearbyModule::markNearbyPersonSeen)
    }

    // 点成员头像：有附近档案的开档案面板；纯好友联系人开联系人资料页；「我」/已注销不可点。
    val openMember: (WxActivityMember) -> Unit = { member ->
        val person = member.person
        if (person != null) {
            profilePersonId = person.id
        } else {
            member.contact?.let { onOpenContactProfile(it.id) }
        }
    }

    val posts = data.localFeed?.posts.orEmpty()
    // 2026-12-26：评论只落本地，顶部按「用户评了、作者还没回」的条数亮批量生成入口。
    val awaiting = WechatLocalFeedOps.awaitingCount(data)
    val map = data.map
    val activities = data.activities.sortedWith(
        compareByDescending<WxActivity> { it.status != WechatActivityOps.STATUS_ENDED }
            .thenBy { it.startMillis },
    )

    // 根节点必须是 Box：打招呼的 SlideOver 要叠在列表之上；放在 Column 里会被 fillMaxSize
    // 的 LazyColumn 挤成 0 高度（实测动态卡点「打招呼」毫无反应）。
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().background(Wx.bg0)) {
            if (busy) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                    color = Wx.brand,
                    trackColor = Wx.bg1,
                )
            }
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (awaiting > 0) {
                    item(key = "interactions") {
                        WxNoticeBar(
                            text = stringResource(R.string.wx_feed_interactions_awaiting, awaiting),
                            actionText = stringResource(R.string.wx_feed_generate_interactions),
                            onAction = { module.generateInteractions() },
                            busy = interactionsBusy,
                        )
                    }
                }
                // 发帖入口（2026-12-25 改版）：单行卡片 + 右侧绿底「发布」胶囊。
                // 「刷新」挪到顶部状态条右侧（wx_feed_refresh_dynamic），避免和「发布」挤在一行。
                item(key = "composer") {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(Wx.bg2, RoundedCornerShape(14.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        WxTextField(
                            value = postDraft,
                            onValueChange = { postDraft = it },
                            placeholder = stringResource(R.string.wx_feed_compose_hint),
                            minLines = 1,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(10.dp))
                        PublishPill(
                            text = stringResource(R.string.wx_feed_publish),
                            enabled = postDraft.isNotBlank(),
                            onClick = {
                                module.userPost(postDraft, placeName = "")
                                postDraft = ""
                            },
                        )
                    }
                }

                // 活动区。
                item(key = "activity-header") {
                    SectionHeader(
                        title = stringResource(R.string.wx_activity_title),
                        trailing = {
                            OutlinedPill(
                                text = "＋ " + stringResource(R.string.wx_activity_publish),
                                enabled = false,
                            ) { publishUnavailable = true }
                        },
                    )
                }
                if (activities.isEmpty()) {
                    item(key = "activity-empty") {
                        FeedEmptyHint(stringResource(R.string.wx_activity_empty))
                    }
                } else {
                    items(activities, key = { "act-" + it.id }) { activity ->
                        // 群分支入口（2026-12-28）：建了活动群且还没建过对应分支才显示「分支」。
                        val groupBranchTarget = WX_BRANCH_PROTAGONIST_GROUP to activity.groupId
                        WxActivityCard(
                            activity = activity,
                            placeName = activity.placeName,
                            timeText = activityTimeText(data, activity),
                            organizerName = organizerLabel(data, activity),
                            onRecruit = { module.recruit(activity.id) },
                            onPick = { pickActivityId = activity.id },
                            onBuildGroup = { module.buildActivityGroup(activity.id) },
                            building = buildingGroup == activity.id,
                            onOnsite = { module.goOnsite(activity.id, onEncounterOpening) },
                            onOpenGroup = { if (activity.groupId.isNotBlank()) onOpenChat(activity.groupId) },
                            onEnd = { module.endActivity(activity.id) },
                            onOpenDetail = { detailActivityId = activity.id },
                            members = activityMembers(data, activity),
                            onMember = openMember,
                            onOpenBranch = if (activity.groupId.isNotBlank() && groupBranchTarget !in branchTargets) {
                                { onOpenStoryBranch(groupBranchTarget.first, groupBranchTarget.second) }
                            } else {
                                null
                            },
                        )
                    }
                }

                // 动态墙。
                item(key = "feed-header") {
                    SectionHeader(
                        title = stringResource(R.string.wx_feed_section_title),
                        trailing = {
                            Text(
                                stringResource(R.string.wx_feed_sorted_by_time),
                                fontSize = 11.sp,
                                color = Wx.fg2,
                            )
                        },
                    )
                }
                if (posts.isEmpty()) {
                    item(key = "feed-empty") {
                        FeedEmptyHint(stringResource(R.string.wx_feed_empty))
                    }
                } else {
                    items(posts, key = { it.id }) { post ->
                        WxFeedPostCard(
                            data = data,
                            post = post,
                            authorName = feedAuthorLabel(data, post),
                            placeName = post.placeName,
                            timeText = feedTimeText(data, post.createdAtMillis),
                            canGreet = WechatLocalFeedOps.canGreetAuthor(data, post),
                            expanded = expandedPostId == post.id,
                            commentDraft = if (expandedPostId == post.id) commentDraft else "",
                            onToggleLike = { module.toggleLike(post.id) },
                            onToggleComments = {
                                if (expandedPostId == post.id) {
                                    expandedPostId = null
                                    commentDraft = ""
                                } else {
                                    expandedPostId = post.id
                                    commentDraft = ""
                                }
                            },
                            onGreet = {
                                // 附近的人（未转正）：直接推打招呼窗口；已转正 / 联系人走占位提示。
                                if (WechatLocalFeedOps.canGreetAuthor(data, post)) greetingPersonId = post.authorId
                                else module.requestOpenChat()
                            },
                            onOpenChat = {
                                // 已是好友的作者：直达私聊（没有会话就建一条）；查不到联系人时回退提示。
                                val contactId = WechatLocalFeedOps.chatContactIdFor(data, post)
                                if (contactId != null) {
                                    viewModel.openSingleChat(contactId) { chatId -> onOpenChat(chatId) }
                                } else {
                                    module.requestOpenChat()
                                }
                            },
                            onCommentDraftChange = { commentDraft = it },
                            onSendComment = {
                                val text = commentDraft
                                if (text.isNotBlank()) {
                                    module.sendComment(post.id, text)
                                    commentDraft = ""
                                }
                            },
                        )
                    }
                }
                item(key = "footer") { Spacer(Modifier.height(12.dp)) }
            }
        }

        // 活动详情页（2026-12-28）：整卡点开；支持右滑返回。
        if (detailActivityId != null) lastDetailActivityId = detailActivityId
        WxSlideOver(visible = detailActivityId != null, swipeBack = { detailActivityId = null }) {
            val shownActivity = activities.firstOrNull { it.id == (detailActivityId ?: lastDetailActivityId) }
            if (shownActivity != null) {
                WxActivityDetailPage(
                    data = data,
                    activity = shownActivity,
                    onBack = { detailActivityId = null },
                    onMember = openMember,
                )
            } else if (lastDetailActivityId != null) {
                // 活动被结束/清掉后残留在退场动画里：当场收掉，别卡住。
                LaunchedEffect(lastDetailActivityId) { detailActivityId = null }
            }
        }

        // 打招呼临时会话（M5 的窗口；层内再推一层 SlideOver，不碰 WechatScreen）。
        WxSlideOver(visible = greetingPersonId != null) {
            val personId = greetingPersonId
            if (personId != null) {
                WxGreetingWindow(
                    viewModel, personId,
                    onBack = { greetingPersonId = null },
                    onOpenStoryBranch = onOpenStoryBranch,
                    onOpenBranchWindow = onOpenBranchWindow,
                    onOpenLocationInMap = onOpenLocationInMap,
                    onOpenChatMap = onOpenChatMap,
                )
            }
        }

        // 附近档案面板（2026-12-28：详情页/卡上点头像的「看人」出口）。
        // 组合在详情层之后 = 盖在最上面；自己画遮罩，不用包 SlideOver。
        profilePersonId?.let { personId ->
            val person = data.nearbyPeople.firstOrNull { it.id == personId }
            if (person != null) {
                // V4 §2.3：作息回落只影响 UI 呈现（提示词组装直读存档值）。
                val effective = WechatRoutine.effectiveNearby(data, person, data.nowMillis)
                // 显示兜底（2026-12-28）：档案没地点时，已关联联系人回落 contactDefaults 作息。
                val shownPlace = WechatRoutine.displayNearbyPlaceName(data, person, data.nowMillis)
                WxNearbyProfileSheet(
                    person = person,
                    placeName = map?.places?.firstOrNull { it.name == shownPlace }?.displayName.orEmpty(),
                    statusText = effective?.second,
                    tags = wxNearbyTagState(data, person),
                    knockReason = NearbyChatStore.view(data, person.id)?.knockReason.orEmpty(),
                    knockFallback = NearbyChatStore.view(data, person.id)?.knockFallback == true,
                    newPosts = person.changeMark?.newPosts ?: 0,
                    onDismiss = { profilePersonId = null },
                    onGreet = {
                        profilePersonId = null
                        greetingPersonId = person.id
                    },
                    onOpenChat = if (person.promotedContactId != null) {
                        {
                            profilePersonId = null
                            person.promotedContactId?.let { contactId ->
                                viewModel.openSingleChat(contactId) { chatId -> onOpenChat(chatId) }
                            }
                        }
                    } else {
                        null
                    },
                )
            } else {
                // 档案被删：当场收掉。
                LaunchedEffect(personId) { profilePersonId = null }
            }
        }
}

    // 发布活动表单。
    if (publishDialog) {
        ActivityPublishDialog(
            data = data,
            onDismiss = { publishDialog = false },
            onPublish = { title, description, placeName, bucket, maxPeople, genderFilter, maleRatio, femaleRatio ->
                module.publishActivity(
                    title, description, placeName, bucket, maxPeople,
                    genderFilter = genderFilter, maleRatio = maleRatio, femaleRatio = femaleRatio,
                )
                publishDialog = false
            },
        )
    }

    // 手动选人（从附近池 + 好友里勾）。
    val pickActivity = activities.firstOrNull { it.id == pickActivityId }
    if (pickActivity != null) {
        ParticipantPickDialog(
            data = data,
            activity = pickActivity,
            onDismiss = { pickActivityId = null },
            onPick = { ids ->
                module.pickParticipants(pickActivity.id, ids)
                pickActivityId = null
            },
        )
    }

    // 一次性提示（已建群、好友占位说明）。
    if (notice != null) {
        WxDialog(
            onDismiss = module::clearNotice,
            text = notice,
            confirmText = stringResource(R.string.wx_nearby_confirm),
            onConfirm = module::clearNotice,
        )
    }

    // 发布活动暂未开放提示。
    if (publishUnavailable) {
        WxDialog(
            onDismiss = { publishUnavailable = false },
            text = stringResource(R.string.wx_coming_soon),
            confirmText = stringResource(R.string.wx_nearby_confirm),
            onConfirm = { publishUnavailable = false },
        )
    }
}

/** 分区小标头（附近活动 / 最新动态，2026-12-25 改为白字加粗），右侧可带一个动作钮。 */
@Composable
private fun SectionHeader(title: String, trailing: (@Composable () -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = Wx.fg0,
            modifier = Modifier.weight(1f),
        )
        trailing?.invoke()
    }
}

/** 实心品牌绿胶囊（发布）；输入为空时变灰不可点。 */
@Composable
private fun PublishPill(text: String, enabled: Boolean, onClick: () -> Unit) {
    Text(
        text,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        color = if (enabled) Color.White else Wx.fg2,
        maxLines = 1,
        modifier = Modifier
            .background(
                if (enabled) Wx.brand else Wx.brand.copy(alpha = 0.12f),
                RoundedCornerShape(15.dp),
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 7.dp),
    )
}

/** 描边品牌绿胶囊（发布活动）；[enabled] = false 时置灰但仍可点（用于提示暂未开放）。 */
@Composable
private fun OutlinedPill(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    val color = if (enabled) Wx.brand else Wx.fg2
    Text(
        text,
        fontSize = 13.sp,
        color = color,
        maxLines = 1,
        modifier = Modifier
            .border(1.dp, color.copy(alpha = if (enabled) 0.55f else 0.4f), RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 4.dp),
    )
}

/** 活动发起人显示名（我 → 昵称；删档的显示「已注销」）。 */
@Composable
private fun organizerLabel(data: WechatData, activity: WxActivity): String =
    WechatLocalFeedOps.authorName(data, activity.organizerId, activity.organizerKind)
        ?.let { stringResource(R.string.wx_activity_organizer, it) }
        ?: stringResource(R.string.wx_feed_muted_note)

/**
 * 发布活动弹层：主题 / 说明 / 地点（列表点选，可不限）/ 时间三档 / 人数上限（2~10，默认 6）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActivityPublishDialog(
    data: WechatData,
    onDismiss: () -> Unit,
    onPublish: (
        title: String,
        description: String,
        placeName: String,
        bucket: String,
        maxPeople: Int,
        genderFilter: String,
        maleRatio: Int,
        femaleRatio: Int,
    ) -> Unit,
) {
    var title by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }
    var placeName by rememberSaveable { mutableStateOf("") }
    var placeSheet by rememberSaveable { mutableStateOf(false) }
    var bucket by rememberSaveable { mutableStateOf(WechatActivityOps.BUCKET_SOON) }
    var maxPeople by rememberSaveable { mutableStateOf(WechatActivityOps.DEFAULT_PEOPLE) }
    // 召集性别要求（2026-12-26）：只写进召集提示词，app 不按它过滤 AI 挑出来的人。
    var genderFilter by rememberSaveable { mutableStateOf(WechatActivityOps.GENDER_ANY) }
    var maleRatio by rememberSaveable { mutableStateOf(WechatActivityOps.RATIO_MIN) }
    var femaleRatio by rememberSaveable { mutableStateOf(WechatActivityOps.RATIO_MIN) }
    // 选中「按比例」时让弹窗内容滚到底（比例段在最下面，小屏上首屏外）；nonce 保证来回切也能再滚。
    var ratioScrollNonce by rememberSaveable { mutableIntStateOf(0) }
    val places = data.map?.places.orEmpty().filter { it.region.isBlank() }

    WxDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.wx_activity_publish),
        scrollToBottomKey = if (genderFilter == WechatActivityOps.GENDER_RATIO) ratioScrollNonce else null,
        content = {
            Column(
                Modifier.fillMaxWidth().padding(top = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                WxTextField(
                    value = title,
                    onValueChange = { title = it },
                    placeholder = stringResource(R.string.wx_activity_name_hint),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                WxTextField(
                    value = description,
                    onValueChange = { description = it },
                    placeholder = stringResource(R.string.wx_activity_desc_hint),
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth(),
                )
                DialogFieldLabel(stringResource(R.string.wx_activity_place_label))
                Text(
                    text = places.firstOrNull { it.name == placeName }?.displayName
                        ?: stringResource(R.string.wx_activity_place_none),
                    fontSize = 15.sp,
                    color = Wx.brand,
                    modifier = Modifier
                        .clickable { placeSheet = true }
                        .padding(vertical = 2.dp),
                )
                DialogFieldLabel(stringResource(R.string.wx_activity_time_label))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        WechatActivityOps.BUCKET_SOON to R.string.wx_activity_time_soon,
                        WechatActivityOps.BUCKET_TONIGHT to R.string.wx_activity_time_tonight,
                        WechatActivityOps.BUCKET_TOMORROW to R.string.wx_activity_time_tomorrow,
                    ).forEach { (value, labelRes) ->
                        BucketChip(
                            label = stringResource(labelRes),
                            active = bucket == value,
                            onClick = { bucket = value },
                        )
                    }
                }
                DialogFieldLabel(stringResource(R.string.wx_activity_people_label))
                CountStepper(
                    label = "",
                    value = maxPeople,
                    min = WechatActivityOps.MIN_PEOPLE,
                    max = WechatActivityOps.MAX_PEOPLE,
                    onChange = { maxPeople = it },
                )
                // 召集性别要求：不限 / 仅男性 / 仅女性 / 按比例（比例只在选中「按比例」时出现）。
                // 只写进召集提示词，app 不按它过滤 AI 的结果。
                DialogFieldLabel(stringResource(R.string.wx_activity_gender_label))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf(
                        WechatActivityOps.GENDER_ANY to R.string.wx_activity_gender_any,
                        WechatActivityOps.GENDER_MALE_ONLY to R.string.wx_activity_gender_male,
                        WechatActivityOps.GENDER_FEMALE_ONLY to R.string.wx_activity_gender_female,
                        WechatActivityOps.GENDER_RATIO to R.string.wx_activity_gender_ratio,
                    ).forEach { (value, labelRes) ->
                        BucketChip(
                            label = stringResource(labelRes),
                            active = genderFilter == value,
                            onClick = {
                                genderFilter = value
                                if (value == WechatActivityOps.GENDER_RATIO) ratioScrollNonce++
                            },
                        )
                    }
                }
                if (genderFilter == WechatActivityOps.GENDER_RATIO) {
                    // 男女份数竖排两行（2026-12-27）：原来横排中间硬塞 " : "，冒号贴在男性
                    // 步进器的「＋」后面，观感像「女：」——竖排直接用行标签，冒号问题消失。
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        CountStepper(
                            label = stringResource(R.string.wx_gender_male),
                            value = maleRatio,
                            min = WechatActivityOps.RATIO_MIN,
                            max = WechatActivityOps.RATIO_MAX,
                            onChange = { maleRatio = it },
                        )
                        CountStepper(
                            label = stringResource(R.string.wx_gender_female),
                            value = femaleRatio,
                            min = WechatActivityOps.RATIO_MIN,
                            max = WechatActivityOps.RATIO_MAX,
                            onChange = { femaleRatio = it },
                        )
                    }
                }
            }
        },
        confirmText = stringResource(R.string.wx_activity_confirm),
        dismissText = stringResource(R.string.wx_nearby_cancel),
        confirmEnabled = title.isNotBlank(),
        onConfirm = {
            onPublish(title.trim(), description.trim(), placeName, bucket, maxPeople, genderFilter, maleRatio, femaleRatio)
        },
    )

    if (placeSheet) {
        WxActionSheet(
            onDismiss = { placeSheet = false },
            items = buildList {
                add(WxActionSheetItem(label = stringResource(R.string.wx_activity_place_none)))
                places.take(10).forEach { place ->
                    add(WxActionSheetItem(label = place.displayName))
                }
            },
            cancelText = stringResource(R.string.wx_nearby_cancel),
            onSelectItem = { index ->
                placeName = if (index == 0) "" else places.getOrNull(index - 1)?.name ?: ""
                placeSheet = false
            },
        )
    }
}

/** 表单里的小字段标签。 */
@Composable
private fun DialogFieldLabel(text: String) {
    Text(text, fontSize = 13.sp, color = Wx.fg2)
}

/** 「− n ＋」小号步进器：人数上限与男女份数共用（[label] 空 = 只显示数字）。 */
@Composable
private fun CountStepper(label: String, value: Int, min: Int, max: Int, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (label.isNotEmpty()) {
            Text(label, fontSize = 14.sp, color = Wx.fg1)
        }
        WxTextButton(text = "−", onClick = { if (value > min) onChange(value - 1) })
        Text(
            "$value",
            fontSize = 17.sp,
            color = Wx.fg0,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        WxTextButton(text = "＋", onClick = { if (value < max) onChange(value + 1) })
    }
}

/** 三选一的时间档 chip（选中画浅品牌底）。 */
@Composable
private fun BucketChip(label: String, active: Boolean, onClick: () -> Unit) {
    Text(
        label,
        fontSize = 14.sp,
        color = if (active) Wx.brand else Wx.fg1,
        modifier = Modifier
            .then(
                if (active) {
                    Modifier.background(Wx.brand.copy(alpha = 0.10f), RoundedCornerShape(6.dp))
                } else {
                    Modifier.background(Wx.bg1, RoundedCornerShape(6.dp))
                },
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

/** 手动选参与者弹层：附近的人 + 好友的复选列表（已是参与者的勾着出现）。 */
@Composable
private fun ParticipantPickDialog(
    data: WechatData,
    activity: WxActivity,
    onDismiss: () -> Unit,
    onPick: (List<String>) -> Unit,
) {
    val candidates = buildList {
        data.nearbyPeople.filter { it.region.isBlank() }.forEach { person ->
            add(person.id to person.name)
        }
        data.contacts.forEach { contact ->
            if (data.nearbyPeople.none { it.promotedContactId == contact.id }) {
                add(contact.id to contact.displayName())
            }
        }
    }
    // 勾选集合用 List 存（rememberSaveable 的 Bundle 不收 HashSet）。
    val checked = rememberSaveable { mutableStateOf(activity.participantIds.toList()) }
    // 2026-12-26：按活动人数上限限制勾选（发起人/用户已占席位）；超出以前是保存时静默截断。
    val cap = WechatActivityOps.participantQuota(activity, 0)
    WxDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.wx_activity_pick_manual),
        content = {
            // WxDialog 内容区已自带滚动列，这里不能再套 verticalScroll（嵌套拿无限高约束会崩）。
            Column(
                Modifier.fillMaxWidth().padding(top = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    stringResource(R.string.wx_activity_pick_cap, checked.value.size, cap),
                    fontSize = 12.sp,
                    color = Wx.fg2,
                )
                if (candidates.isEmpty()) {
                    Text(
                        stringResource(R.string.wx_activity_no_candidates),
                        fontSize = 14.sp,
                        color = Wx.fg2,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                    )
                }
                candidates.forEach { (id, name) ->
                    val selected = id in checked.value
                    val atCap = !selected && checked.value.size >= cap
                    Text(
                        text = (if (selected) "✓ " else "") + name,
                        fontSize = 15.sp,
                        color = when {
                            selected -> Wx.brand
                            atCap -> Wx.fg2
                            else -> Wx.fg0
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = selected || !atCap) {
                                checked.value = if (selected) checked.value - id else checked.value + id
                            }
                            .padding(vertical = 6.dp),
                    )
                }
            }
        },
        confirmText = stringResource(R.string.wx_nearby_confirm),
        dismissText = stringResource(R.string.wx_nearby_cancel),
        confirmEnabled = checked.value.isNotEmpty(),
        onConfirm = { onPick(checked.value.toList()) },
    )
}
