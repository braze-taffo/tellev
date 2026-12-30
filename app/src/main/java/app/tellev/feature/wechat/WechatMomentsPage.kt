package app.tellev.feature.wechat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tellev.LocalTellevGraph
import app.tellev.R
import app.tellev.core.media.MEDIA_TYPE_IMAGE
import app.tellev.core.media.MEDIA_TYPE_VIDEO
import app.tellev.core.media.MediaGenStatus
import app.tellev.core.media.MediaRecord
import app.tellev.core.wechat.WX_ME
import app.tellev.core.wechat.WX_MEDIA_DELETED
import app.tellev.core.wechat.WX_MEDIA_DONE
import app.tellev.core.wechat.WX_MEDIA_ERROR
import app.tellev.core.wechat.WX_MEDIA_GENERATING
import app.tellev.core.wechat.WX_MSG_VIDEO
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WechatMomentsOps
import app.tellev.core.wechat.WxMomentComment
import app.tellev.core.wechat.WxMomentImage
import app.tellev.core.wechat.WxMomentPost
import app.tellev.feature.chat.ChatSessionAssets
import app.tellev.feature.chat.MediaLightbox
import coil.compose.SubcomposeAsyncImage
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The moments feed (发现 tab → 朋友圈): a transparent top bar laid over the cover gradient
 * (solid once scrolled past it), pull-to-refresh (the phone-side request), the 待互动 bar, and
 * post cards with likes, comments and replies. Long presses edit / delete posts and comments —
 * the user's own and the AI's alike. Before the clock is synced (S0) the page is read-only,
 * with the same banner as the chat list.
 * 单个联系人的「TA 的朋友圈」不再走本页（V3 §5.1 统一到 WxPersonMomentsPage）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WechatMomentsPage(
    viewModel: WechatViewModel,
    data: WechatData,
    onBack: () -> Unit,
) {
    val timeSync by viewModel.timeSync.collectAsState()
    val busy by viewModel.busyMoments.collectAsState()
    val aiTimeBusy by viewModel.aiTimeBusy.collectAsState()
    val wxSettings by viewModel.settings.collectAsState()
    // Entering the page (and any feed change while it is open) clears the unseen count.
    LaunchedEffect(data.moments.size) { viewModel.markMomentsSeen() }

    // Whatever a long-press or a button started.
    var showPublish by rememberSaveable { mutableStateOf(false) }
    var showTimeDialog by rememberSaveable { mutableStateOf(false) }
    var commentTarget by remember { mutableStateOf<Pair<String, WxMomentComment?>?>(null) } // postId to replyTo
    var menuForPost by remember { mutableStateOf<WxMomentPost?>(null) }
    var menuForComment by remember { mutableStateOf<Pair<String, WxMomentComment>?>(null) }
    var editingPost by remember { mutableStateOf<WxMomentPost?>(null) }
    var deletingPost by remember { mutableStateOf<WxMomentPost?>(null) }
    var editingComment by remember { mutableStateOf<Pair<String, WxMomentComment>?>(null) }
    var deletingComment by remember { mutableStateOf<Pair<String, WxMomentComment>?>(null) }
    var lightboxImage by remember { mutableStateOf<WxMomentImage?>(null) }
    // 只读上下文说明（2026-12-26）：朋友圈没有独立上下文配置页，顶栏 ⓘ 列清刷新 / 互动
    // 请求固定带了什么、当前窗口与条数在哪调。
    var contextInfoOpen by rememberSaveable { mutableStateOf(false) }

    // System back closes the comment input before it leaves the page.
    BackHandler(enabled = commentTarget != null) { commentTarget = null }

    val readOnly = timeSync.state == WechatViewModel.TimeSyncState.UNSYNCED
    val listState = rememberLazyListState()
    // 顶栏是浮层：滚过封面后从透明白图标切成 bg0 实底 + 居中标题 + 深色图标。
    val density = LocalDensity.current
    val scrolled by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 300
        }
    }
    val scrolledAny = scrolled

    // Root Box: the overlay top bar on top; the inline comment input pins to its bottom.
    Box(Modifier.fillMaxSize().background(Wx.bg0)) {
        Column(Modifier.fillMaxSize()) {
            if (timeSync.state != WechatViewModel.TimeSyncState.SYNCED) {
                // S0 / S1: the feed may not be dated right, so the banner travels with the page.
                // It sits below the floating 44dp top bar and above the status bar inset.
                WechatTimeBanner(
                    stale = timeSync.state == WechatViewModel.TimeSyncState.STALE,
                    clockText = if (app.tellev.core.wechat.wxTimeKnown(timeSync.clockMillis)) formatPhoneClock(timeSync.clockMillis) else "",
                    hasContacts = data.contacts.isNotEmpty(),
                    busy = aiTimeBusy,
                    onSetTime = { showTimeDialog = true },
                    onInferTime = { viewModel.inferTime() },
                    onResync = { viewModel.resyncStory() },
                    modifier = Modifier.statusBarsPadding().padding(top = 44.dp),
                )
            }
            val awaiting = WechatMomentsOps.awaitingCount(data)
            if (awaiting > 0) {
                WxNoticeBar(
                    text = stringResource(R.string.wx_moments_awaiting_bar, awaiting),
                    actionText = stringResource(R.string.wx_moments_generate_interactions),
                    onAction = { viewModel.generateMomentInteractions() },
                    modifier = Modifier
                        .statusBarsPadding()
                        .padding(top = 44.dp),
                )
            }
            PullToRefreshBox(
                isRefreshing = busy,
                onRefresh = { if (!readOnly) viewModel.refreshMoments() },
                modifier = Modifier.fillMaxSize(),
            ) {
                val posts = data.moments
                    .sortedByDescending { it.no }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 24.dp),
                ) {
                    item(key = "moments-header") { MomentsCover(viewModel, data) }
                    if (posts.isEmpty()) {
                        item(key = "moments-empty") {
                            Box(Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
                                Text(stringResource(R.string.wx_moments_empty), color = Wx.fg1, fontSize = 14.sp)
                            }
                        }
                    }
                    itemsIndexed(posts, key = { _, post -> post.id }) { _, post ->
                        MomentPostCard(
                            post = post,
                            authorName = data.momentAuthorName(post.contactId),
                            avatar = { MomentAvatar(viewModel = viewModel, data = data, authorId = post.contactId, size = WxDim.AVATAR_MESSAGE.dp) },
                            busy = busy,
                            nameOf = { data.momentAuthorName(it) },
                            onLike = { viewModel.toggleMomentLike(post.id) },
                            onComment = { commentTarget = post.id to null },
                            onLongPress = { menuForPost = post },
                            onImageClick = { lightboxImage = it },
                            onRetryImage = { image -> viewModel.retryMomentMedia(post.id, image.id) },
                            onCommentLongPress = { comment -> menuForComment = post.id to comment },
                        )
                    }
                }
            }
        }

        // 浮层顶栏：透明盖在封面渐变上，滚过封面后变实底；过滤模式（TA 的朋友圈）始终实底带标题。
        WxTopBar(
            title = if (scrolledAny) stringResource(R.string.wx_moments_title) else "",
            onBack = onBack,
            overlay = !scrolledAny,
            actions = {
                // 只读上下文说明：刷新 / 互动请求带了哪些材料、条数在哪调。
                IconButton(onClick = { contextInfoOpen = true }) {
                    WxIcon(
                        WxIcNote,
                        contentDescription = stringResource(R.string.wx_ctxinfo_entry),
                        tint = if (scrolledAny) Wx.fg0 else Color.White,
                        modifier = Modifier.size(24.dp),
                    )
                }
                // The camera opens the publish dialog; unsynced (S0) it stays dark.
                IconButton(onClick = { showPublish = true }, enabled = !readOnly) {
                    WxIcon(
                        WxIcCamera,
                        contentDescription = stringResource(R.string.wx_moments_publish),
                        tint = if (readOnly) (if (scrolledAny) Wx.fg3 else Color.White.copy(alpha = 0.45f))
                        else (if (scrolledAny) Wx.fg0 else Color.White),
                        modifier = Modifier.size(24.dp),
                    )
                }
            },
            modifier = if (scrolledAny) Modifier.background(Wx.bg0) else Modifier,
        )

        // The inline comment input: pinned to the bottom, naming who is being answered.
        commentTarget?.let { (postId, replyTo) ->
            if (data.momentPost(postId) == null) {
                commentTarget = null
            } else {
                CommentInputBar(
                    modifier = Modifier.align(Alignment.BottomCenter),
                    replyToName = replyTo?.let { data.momentAuthorName(it.authorId) },
                    onSend = { text ->
                        viewModel.commentMoment(postId, text, replyTo)
                        commentTarget = null
                    },
                    onDismiss = { commentTarget = null },
                )
            }
        }
    }

    if (showPublish) {
        PublishDialog(
            onPublish = {
                viewModel.publishMoment(it)
                showPublish = false
            },
            onDismiss = { showPublish = false },
        )
    }

    // Manual clock entry, the same dialog the chat list uses.
    WechatTimeDialog(
        visible = showTimeDialog,
        initialMillis = timeSync.clockMillis,
        onDismiss = { showTimeDialog = false },
        onConfirm = { millis ->
            viewModel.setTimeManually(millis)
            showTimeDialog = false
        },
    )

    // The long-press menus (dark, like the chat bubbles'), then what they started.
    menuForPost?.let { post ->
        WxDarkMenu(expanded = true, onDismiss = { menuForPost = null }) {
            WxMenuItem(stringResource(R.string.wx_msg_edit)) {
                menuForPost = null
                editingPost = post
            }
            WxMenuItem(stringResource(R.string.wx_msg_delete)) {
                menuForPost = null
                deletingPost = post
            }
        }
    }
    menuForComment?.let { (postId, comment) ->
        WxDarkMenu(expanded = true, onDismiss = { menuForComment = null }) {
            WxMenuItem(stringResource(R.string.wx_msg_edit)) {
                menuForComment = null
                editingComment = postId to comment
            }
            WxMenuItem(stringResource(R.string.wx_msg_delete)) {
                menuForComment = null
                deletingComment = postId to comment
            }
        }
    }
    editingPost?.let { post ->
        TextEditDialog(
            title = stringResource(R.string.wx_moments_edit_post),
            initial = post.text,
            onSave = {
                viewModel.editMomentPost(post.id, it)
                editingPost = null
            },
            onDismiss = { editingPost = null },
        )
    }
    editingComment?.let { (postId, comment) ->
        TextEditDialog(
            title = stringResource(R.string.wx_moments_edit_comment),
            initial = comment.text,
            onSave = {
                viewModel.editMomentComment(postId, comment.id, it)
                editingComment = null
            },
            onDismiss = { editingComment = null },
        )
    }
    deletingPost?.let { post ->
        WxDialog(
            onDismiss = { deletingPost = null },
            text = stringResource(R.string.wx_moments_delete_post_confirm),
            confirmText = stringResource(R.string.wx_msg_delete),
            onConfirm = {
                viewModel.deleteMomentPost(post.id)
                deletingPost = null
            },
            dismissText = stringResource(R.string.wx_cancel),
            destructive = true,
        )
    }
    deletingComment?.let { (postId, comment) ->
        WxDialog(
            onDismiss = { deletingComment = null },
            text = stringResource(R.string.wx_moments_delete_comment_confirm),
            confirmText = stringResource(R.string.wx_msg_delete),
            onConfirm = {
                viewModel.deleteMomentComment(postId, comment.id)
                deletingComment = null
            },
            dismissText = stringResource(R.string.wx_cancel),
            destructive = true,
        )
    }
    lightboxImage?.let { image ->
        val graph = LocalTellevGraph.current
        // The moments picture / video as a plain done image record, which is all the viewer needs.
        val record = remember(image.id, image.path, image.prompt, image.type) {
            MediaRecord(
                id = image.id,
                sessionId = "",
                messageId = image.id,
                occurrence = 0,
                promptHash = "",
                rawPrompt = image.prompt,
                status = MediaGenStatus.DONE,
                relativePath = image.path,
                mediaType = if (image.type == WX_MSG_VIDEO) MEDIA_TYPE_VIDEO else MEDIA_TYPE_IMAGE,
                format = image.format.ifBlank { image.path.substringAfterLast('.').ifBlank { "png" } },
                posterPath = image.posterPath.takeIf { it.isNotBlank() },
                // 简述在九宫格的图片位上原地看（「简述」角标），大图查看器里不再重复。
                declare = null,
            )
        }
        MediaLightbox(
            record = record,
            dataRoot = remember { graph.dataStore.layout.root.toFile() },
            defaultSound = false,
            onDismiss = { lightboxImage = null },
        )
    }
    if (contextInfoOpen) {
        WxContextInfoDialog(
            title = stringResource(R.string.wx_ctxinfo_title_moments),
            sections = wxMomentsContextInfoSections(data, wxSettings),
            onDismiss = { contextInfoOpen = false },
        )
    }
}

/** The cover banner with the user's avatar and nickname, WeChat-moments style. */
@Composable
private fun MomentsCover(viewModel: WechatViewModel, data: WechatData) {
    // 高度 = 270dp + 状态栏：渐变底直接画到状态栏下面（顶栏是浮层，内容顶部不留白）。
    val density = LocalDensity.current
    val statusBarDp = with(density) {
        WindowInsets.statusBars.getBottom(density).toDp()
    }
    Box(
        Modifier
            .fillMaxWidth()
            .height(270.dp + statusBarDp)
            .background(Brush.verticalGradient(listOf(Wx.coverTop, Wx.coverBottom))),
    ) {
        Row(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 16.dp, bottom = 16.dp)
                .statusBarsPadding(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                data.userInfo.nickname.ifBlank { stringResource(R.string.wx_me_default_nickname) },
                color = Color.White,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.width(12.dp))
            // 60dp 头像，2dp 白边、8dp 圆角
            Box(
                Modifier
                    .border(2.dp, Color.White, RoundedCornerShape(8.dp))
                    .padding(1.dp),
            ) {
                MomentAvatar(viewModel = viewModel, data = data, authorId = WX_ME, size = WxDim.AVATAR_COVER.dp - 2.dp)
            }
        }
    }
}

/** Avatar of a post's author or a commenter: the contact's, or the user's card avatar. */
@Composable
internal fun MomentAvatar(viewModel: WechatViewModel, data: WechatData, authorId: String, size: androidx.compose.ui.unit.Dp) {
    if (authorId == WX_ME || authorId.isBlank()) {
        val sessionInfo by viewModel.sessionInfo.collectAsState()
        WxMeAvatar(data = data, sessionCharacterId = sessionInfo?.characterId, size = size)
    } else {
        WxContactAvatar(data = data, contactId = authorId, size = size)
    }
}

/**
 * One post card: header (avatar, name, text, pictures), the ···/♡ action strip and the thread.
 * V2 §7.4 抽成内部通用卡：作者信息（[authorName] / [avatar]）、点赞与评论名字（[nameOf]）、
 * [canComment]（陌生人朋友圈不可评论：不显示评论键）、定位（时间行后「· 地点名」）都参数化——
 * 主朋友圈、联系人的「TA 的朋友圈」与陌生人朋友圈共用。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MomentPostCard(
    post: WxMomentPost,
    authorName: String,
    avatar: @Composable () -> Unit,
    busy: Boolean,
    nameOf: (String) -> String,
    onLike: () -> Unit,
    onComment: (() -> Unit)?,
    onLongPress: () -> Unit,
    onImageClick: (WxMomentImage) -> Unit,
    onRetryImage: (WxMomentImage) -> Unit,
    onCommentLongPress: (WxMomentComment) -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(Wx.bg0)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            avatar()
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    authorName,
                    color = Wx.link,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                if (post.text.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        post.text,
                        fontSize = WxDim.BUBBLE_TEXT.sp,
                        lineHeight = 24.sp,
                        color = Wx.fg0,
                        modifier = Modifier.longPress(onLongPress),
                    )
                }
                if (post.images.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    MomentImageGrid(images = post.images, onClick = onImageClick, onRetry = onRetryImage)
                }
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // 时间行后带「· 地点名」（样式照同城动态卡 WxFeedCards 的拼法）。
                    Text(
                        listOf(formatFullTime(post.createdAtMillis), post.location?.takeIf { it.isNotBlank() })
                            .filterNotNull().joinToString(" · "),
                        fontSize = 13.sp,
                        color = Wx.fg2,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                    if (busy) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = Wx.fg2)
                        Spacer(Modifier.width(8.dp))
                    }
                    // 「··· ♡」操作条：bg1 底圆角 4dp，两个 20dp 图标中间竖 hairline。
                    Row(
                        Modifier
                            .background(Wx.bg1, RoundedCornerShape(4.dp)),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (onComment != null) {
                            Box(
                                Modifier.size(width = 34.dp, height = 28.dp).clickable(onClick = onComment),
                                contentAlignment = Alignment.Center,
                            ) {
                                WxIcon(WxIcComment, contentDescription = stringResource(R.string.wx_moments_comment_action), tint = Wx.link, modifier = Modifier.size(20.dp))
                            }
                            Box(Modifier.width(1.dp).height(18.dp).background(Wx.line))
                        }
                        Box(
                            Modifier.size(width = 34.dp, height = 28.dp).clickable(onClick = onLike),
                            contentAlignment = Alignment.Center,
                        ) {
                            WxIcon(
                                if (WX_ME in post.likes) WxIcLikeFilled else WxIcLike,
                                contentDescription = stringResource(R.string.wx_moments_like),
                                tint = Wx.link,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
                // The likes and the thread sit on the light grey block WeChat puts under a post.
                if (post.likes.isNotEmpty() || post.comments.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .background(Wx.bg1, RoundedCornerShape(4.dp))
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    ) {
                        if (post.likes.isNotEmpty()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                WxIcon(
                                    WxIcLikeFilled,
                                    contentDescription = null,
                                    tint = Wx.link,
                                    modifier = Modifier.size(13.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    post.likes.joinToString("、") { nameOf(it) },
                                    color = Wx.link,
                                    fontSize = 15.sp,
                                )
                            }
                        }
                        if (post.likes.isNotEmpty() && post.comments.isNotEmpty()) {
                            Spacer(Modifier.height(4.dp))
                            Box(Modifier.fillMaxWidth().height(1.dp).background(Wx.line))
                            Spacer(Modifier.height(4.dp))
                        }
                        post.comments.forEach { comment ->
                            val target = comment.replyToId.takeIf { it.isNotBlank() }
                                ?.let { id -> post.comments.firstOrNull { it.id == id } }
                            Row(
                                Modifier.fillMaxWidth().longPress { onCommentLongPress(comment) },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                // 昵称与「回复 X」是链接色，冒号后的正文是黑字。
                                Text(
                                    commentLine(nameOf, comment, target?.let { nameOf(it.authorId) }, Wx.link, Wx.fg0),
                                    fontSize = 15.sp,
                                    lineHeight = 21.sp,
                                    modifier = Modifier.weight(1f),
                                )
                                if (comment.awaitingReply) {
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        stringResource(R.string.wx_moments_awaiting_reply),
                                        color = Wx.orange,
                                        fontSize = 11.sp,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    Spacer(Modifier.height(1.dp))
}

/** 点赞/评论行：昵称 + 「回复 X」为链接色，正文为 fg0。 */
private fun commentLine(
    nameOf: (String) -> String,
    comment: WxMomentComment,
    targetName: String?,
    linkColor: Color,
    inkColor: Color,
) = buildAnnotatedString {
    withStyle(SpanStyle(color = linkColor)) { append(nameOf(comment.authorId)) }
    if (targetName != null) {
        withStyle(SpanStyle(color = linkColor)) { append(" 回复 ") }
        withStyle(SpanStyle(color = linkColor)) { append(targetName) }
    }
    withStyle(SpanStyle(color = inkColor)) {
        append("：")
        append(comment.text)
    }
}

/**
 * The post's pictures and videos, laid out like WeChat: one picture alone shows large (its own
 * ratio), two or four go in two columns, anything else in three — the grid cells square
 * (centre-cropped), not shrunk to the picture's ratio. Slots still generating keep spinning.
 */
@Composable
internal fun MomentImageGrid(
    images: List<WxMomentImage>,
    onClick: (WxMomentImage) -> Unit,
    onRetry: (WxMomentImage) -> Unit,
) {
    val graph = LocalTellevGraph.current
    val dataRoot = remember { graph.dataStore.layout.root.toFile() }
    // 列数按正版：1 张一列、2/4 张两列、其余三列。
    val columns = when (images.size) {
        1 -> 1
        2, 4 -> 2
        else -> 3
    }
    androidx.compose.foundation.layout.BoxWithConstraints {
        val gap = 4.dp
        // 格宽由这块实际可用的宽度算（头像右侧的正文列）；单图限宽 220dp，双列格限 150dp。
        val cell = if (columns == 1) {
            minOf(maxWidth, 220.dp)
        } else {
            minOf((maxWidth - gap * (columns - 1)) / columns, if (columns == 2) 150.dp else maxWidth)
        }
        images.chunked(columns).forEach { row ->
            Row(Modifier.padding(bottom = gap), horizontalArrangement = Arrangement.spacedBy(gap)) {
                row.forEach { image ->
                    val slot = Modifier.size(cell)
                    val prompt = remember(image.prompt) { image.prompt.trim() }
                    when (image.status) {
                        WX_MEDIA_DONE -> {
                            val file = remember(image.path) { File(dataRoot, image.path) }
                            if (image.type == WX_MSG_VIDEO) {
                                // 同聊天气泡：封面 + ▶；没有封面时用视频底色。
                                Box(modifier = slot.wxMediaFrame().clickable { onClick(image) }) {
                                    val poster = remember(image.posterPath) {
                                        image.posterPath.takeIf { it.isNotBlank() }?.let { File(dataRoot, it) }
                                    }
                                    if (poster != null && poster.isFile) {
                                        SubcomposeAsyncImage(
                                            model = poster,
                                            contentDescription = null,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                    } else {
                                        Box(Modifier.fillMaxSize().background(Wx.videoPosterBg))
                                    }
                                    Text(
                                        "▶",
                                        color = Color.White,
                                        fontSize = 24.sp,
                                        modifier = Modifier.align(Alignment.Center),
                                    )
                                }
                            } else if (columns == 1) {
                                // 单图：高度按图片真实比例自适应（读不出比例时保持正方形）。
                                WxMediaSlot(width = cell, fallbackHeight = cell, declare = image.declare, onOpen = { onClick(image) }, adaptTo = file, prompt = prompt) {
                                    SubcomposeAsyncImage(
                                        model = file,
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                            } else {
                                // 多图：正方形格居中裁切（正版九宫格的样子），不再按比例缩成一条。
                                WxMediaSlot(width = cell, fallbackHeight = cell, declare = image.declare, onOpen = { onClick(image) }, prompt = prompt) {
                                    SubcomposeAsyncImage(
                                        model = file,
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                            }
                        }
                        // 媒体库里物理删掉了：格位还在，只显示「已删除」，不给重试。
                        WX_MEDIA_DELETED -> Box(
                            modifier = slot.wxMediaFrame().background(Wx.bg1),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                WxIcon(WxIcDelete, contentDescription = null, tint = Wx.fg2, modifier = Modifier.size(22.dp))
                                Text(
                                    stringResource(
                                        if (image.type == WX_MSG_VIDEO) R.string.wx_media_deleted_video
                                        else R.string.wx_media_deleted_image,
                                    ),
                                    fontSize = 10.sp,
                                    color = Wx.fg2,
                                )
                            }
                        }
                        // 图没生成出来，简述还能告诉用户这本该是一张什么图（角标原地看）。
                        WX_MEDIA_ERROR -> WxMediaSlot(width = cell, fallbackHeight = cell, declare = image.declare, onOpen = { onRetry(image) }, prompt = prompt) {
                            Column(
                                modifier = Modifier.fillMaxSize().background(Wx.bg1).padding(8.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                WxIcon(WxIcRefresh, contentDescription = null, tint = Wx.fg1)
                                Text(stringResource(R.string.wx_media_failed), fontSize = 10.sp, color = Wx.fg1)
                            }
                        }
                        else -> Box(
                            modifier = slot.wxMediaFrame().background(Wx.bg1),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = if (image.status == WX_MEDIA_GENERATING) Wx.brand else Wx.fg2,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** The inline comment input pinned to the page bottom (with its 回复 hint). */
@Composable
internal fun CommentInputBar(
    modifier: Modifier = Modifier,
    replyToName: String?,
    onSend: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by rememberSaveable { mutableStateOf("") }
    Column(
        modifier
            .fillMaxWidth()
            .background(Wx.bg2)
            .navigationBarsPadding()
            .imePadding(),
    ) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Wx.line))
        if (replyToName != null) {
            Text(
                stringResource(R.string.wx_moments_reply_hint, replyToName),
                fontSize = 12.sp,
                color = Wx.fg1,
                modifier = Modifier.padding(start = 12.dp, top = 6.dp),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            WxTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.weight(1f),
                placeholder = stringResource(R.string.wx_moments_comment_hint),
                maxLines = 4,
            )
            val canSend = text.isNotBlank()
            // 紧凑发送键（高 40dp 的主按钮）
            Box(
                modifier = Modifier
                    .padding(start = 8.dp, bottom = 1.dp)
                    .height(40.dp)
                    .background(if (canSend) Wx.brand else Wx.brand.copy(alpha = 0.4f), RoundedCornerShape(WxDim.BUTTON_CORNER.dp))
                    .clickable(enabled = canSend) { onSend(text.trim()) }
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.wx_send), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
            }
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clickable(onClick = onDismiss),
                contentAlignment = Alignment.Center,
            ) {
                WxIcon(WxIcClose, contentDescription = stringResource(R.string.wx_cancel), tint = Wx.fg1, modifier = Modifier.size(20.dp))
            }
        }
    }
}

/** The publish dialog (v1: text only; the 「帮我写」 entry comes later). */
@Composable
private fun PublishDialog(onPublish: (String) -> Unit, onDismiss: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    WxDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.wx_moments_publish),
        content = {
            WxTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = stringResource(R.string.wx_moments_publish_hint),
                minLines = 3,
                maxLines = 8,
            )
        },
        confirmText = stringResource(R.string.wx_moments_publish_send),
        onConfirm = { onPublish(text.trim()) },
        dismissText = stringResource(R.string.wx_cancel),
    )
}

/** An edit dialog for a post's or a comment's text. */
@Composable
private fun TextEditDialog(title: String, initial: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var text by rememberSaveable { mutableStateOf(initial) }
    WxDialog(
        onDismiss = onDismiss,
        title = title,
        content = {
            WxTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth(),
                maxLines = 6,
            )
        },
        confirmText = stringResource(R.string.wx_save),
        onConfirm = { onSave(text.trim()) },
        dismissText = stringResource(R.string.wx_cancel),
    )
}

/** Long-press without a ripple, taps untouched (same trick as the chat bubbles). */
@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.longPress(onLongPress: () -> Unit): Modifier = composed {
    combinedClickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = null,
        onClick = {},
        onLongClick = onLongPress,
    )
}

/** Full `yyyy-MM-dd HH:mm` stamp under a post. */
private fun formatFullTime(millis: Long): String =
    if (millis != 0L) app.tellev.core.wechat.WechatTimeFormat.fmt(millis, "u-MM-dd HH:mm") else ""
