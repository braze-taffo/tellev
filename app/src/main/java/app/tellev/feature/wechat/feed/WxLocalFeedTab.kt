package app.tellev.feature.wechat.feed

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tellev.R
import app.tellev.core.wechat.WechatActivityOps
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WechatLocalFeedOps
import app.tellev.core.wechat.WxActivity
import app.tellev.feature.wechat.Wx
import app.tellev.feature.wechat.WxActionSheet
import app.tellev.feature.wechat.WxActionSheetItem
import app.tellev.feature.wechat.WxDialog
import app.tellev.feature.wechat.WxSlideOver
import app.tellev.feature.wechat.WxTextButton
import app.tellev.feature.wechat.WxTextField
import app.tellev.feature.wechat.WechatViewModel
import app.tellev.feature.wechat.greeting.WxGreetingWindow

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
) {
    val module = viewModel.feedModule
    val data by viewModel.data.collectAsState()
    val busy by module.busy.collectAsState()
    val notice by module.notice.collectAsState()

    var postDraft by rememberSaveable { mutableStateOf("") }
    var expandedPostId by rememberSaveable { mutableStateOf<String?>(null) }
    var commentDraft by rememberSaveable { mutableStateOf("") }
    var greetingPersonId by rememberSaveable { mutableStateOf<String?>(null) }
    var publishDialog by rememberSaveable { mutableStateOf(false) }
    var pickActivityId by rememberSaveable { mutableStateOf<String?>(null) }

    // 打招呼层开着时返回键先关它（页面在 WechatScreen 的 SlideOver 里组合得更晚，BackHandler 优先）。
    BackHandler(enabled = greetingPersonId != null) { greetingPersonId = null }

    // 进 tab：活动状态流转 + 动态墙懒刷新（为空或跨了刷新段才调 AI）。
    LaunchedEffect(Unit) { module.openFeed() }

    val posts = data.localFeed?.posts.orEmpty()
    val map = data.map
    val activities = data.activities.sortedWith(
        compareByDescending<WxActivity> { it.status != WechatActivityOps.STATUS_ENDED }
            .thenBy { it.startMillis },
    )

    Column(Modifier.fillMaxSize().background(Wx.bg0)) {
        if (busy) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(2.dp),
                color = Wx.brand,
                trackColor = Wx.bg1,
            )
        }
        LazyColumn(Modifier.fillMaxSize()) {
            // 发帖入口：输入 + 发布（不带定位的简版；AI 发的带定位）。
            item(key = "composer") {
                Column(Modifier.fillMaxWidth().background(Wx.bg0).padding(horizontal = 16.dp, vertical = 10.dp)) {
                    WxTextField(
                        value = postDraft,
                        onValueChange = { postDraft = it },
                        placeholder = stringResource(R.string.wx_feed_compose_hint),
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Spacer(Modifier.weight(1f))
                        WxTextButton(
                            text = stringResource(R.string.wx_feed_refresh),
                            onClick = module::refreshFeed,
                            color = Wx.fg1,
                        )
                        Spacer(Modifier.width(12.dp))
                        WxTextButton(
                            text = stringResource(R.string.wx_feed_publish),
                            onClick = {
                                module.userPost(postDraft, placeId = "")
                                postDraft = ""
                            },
                        )
                    }
                }
            }

            // 活动区。
            item(key = "activity-header") {
                SectionHeader(
                    title = stringResource(R.string.wx_activity_title),
                    trailing = {
                        WxTextButton(
                            text = stringResource(R.string.wx_activity_publish),
                            onClick = { publishDialog = true },
                        )
                    },
                )
            }
            if (activities.isEmpty()) {
                item(key = "activity-empty") {
                    FeedEmptyHint(stringResource(R.string.wx_activity_empty))
                }
            } else {
                items(activities, key = { "act-" + it.id }) { activity ->
                    WxActivityCard(
                        data = data,
                        activity = activity,
                        placeName = map?.places?.firstOrNull { it.id == activity.placeId }?.displayName.orEmpty(),
                        timeText = activityTimeText(data, activity),
                        organizerName = organizerLabel(data, activity),
                        onRecruit = { module.recruit(activity.id) },
                        onPick = { pickActivityId = activity.id },
                        onBuildGroup = { module.buildActivityGroup(activity.id) },
                        onOnsite = { module.goOnsite(activity.id, onEncounterOpening) },
                        onOpenGroup = { if (activity.groupId.isNotBlank()) onOpenChat(activity.groupId) },
                        onEnd = { module.endActivity(activity.id) },
                    )
                    SectionDivider()
                }
            }

            // 动态墙。
            item(key = "feed-header") {
                SectionHeader(title = stringResource(R.string.wx_feed_section_title))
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
                        placeName = map?.places?.firstOrNull { it.id == post.placeId }?.displayName.orEmpty(),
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
                    SectionDivider()
                }
            }
            item(key = "footer") { Spacer(Modifier.height(24.dp)) }
        }
    }

    // 打招呼临时会话（M5 的窗口；层内再推一层 SlideOver，不碰 WechatScreen）。
    WxSlideOver(visible = greetingPersonId != null) {
        val personId = greetingPersonId
        if (personId != null) {
            WxGreetingWindow(viewModel, personId, onBack = { greetingPersonId = null })
        }
    }

    // 发布活动表单。
    if (publishDialog) {
        ActivityPublishDialog(
            data = data,
            onDismiss = { publishDialog = false },
            onPublish = { title, description, placeId, bucket, maxPeople ->
                module.publishActivity(title, description, placeId, bucket, maxPeople)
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
}

/** 分区小标头（活动 / 动态），右侧可带一个动作钮。 */
@Composable
private fun SectionHeader(title: String, trailing: (@Composable () -> Unit)? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(Wx.bg0)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, fontSize = 13.sp, color = Wx.fg2, modifier = Modifier.weight(1f))
        trailing?.invoke()
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(Wx.line))
}

/** 卡片之间的 1dp 分隔线。 */
@Composable
private fun SectionDivider() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(Wx.bg0))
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
@Composable
private fun ActivityPublishDialog(
    data: WechatData,
    onDismiss: () -> Unit,
    onPublish: (title: String, description: String, placeId: String, bucket: String, maxPeople: Int) -> Unit,
) {
    var title by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }
    var placeId by rememberSaveable { mutableStateOf("") }
    var placeSheet by rememberSaveable { mutableStateOf(false) }
    var bucket by rememberSaveable { mutableStateOf(WechatActivityOps.BUCKET_SOON) }
    var maxPeople by rememberSaveable { mutableStateOf(WechatActivityOps.DEFAULT_PEOPLE) }
    val places = data.map?.places.orEmpty().filter { it.region.isBlank() }

    WxDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.wx_activity_publish),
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
                    text = places.firstOrNull { it.id == placeId }?.displayName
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    WxTextButton(text = "−", onClick = { if (maxPeople > WechatActivityOps.MIN_PEOPLE) maxPeople -= 1 })
                    Text(
                        "$maxPeople",
                        fontSize = 17.sp,
                        color = Wx.fg0,
                        modifier = Modifier.padding(horizontal = 10.dp),
                    )
                    WxTextButton(text = "＋", onClick = { if (maxPeople < WechatActivityOps.MAX_PEOPLE) maxPeople += 1 })
                }
            }
        },
        confirmText = stringResource(R.string.wx_activity_confirm),
        dismissText = stringResource(R.string.wx_nearby_cancel),
        confirmEnabled = title.isNotBlank(),
        onConfirm = { onPublish(title.trim(), description.trim(), placeId, bucket, maxPeople) },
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
                placeId = if (index == 0) "" else places.getOrNull(index - 1)?.id ?: ""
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
    WxDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.wx_activity_pick_manual),
        content = {
            Column(
                Modifier.fillMaxWidth().padding(top = 12.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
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
                    Text(
                        text = (if (selected) "✓ " else "") + name,
                        fontSize = 15.sp,
                        color = if (selected) Wx.brand else Wx.fg0,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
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
