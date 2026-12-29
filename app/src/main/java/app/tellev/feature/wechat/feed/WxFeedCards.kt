package app.tellev.feature.wechat.feed

import android.graphics.BitmapFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tellev.LocalTellevGraph
import app.tellev.R
import app.tellev.core.media.MediaGenStatus
import app.tellev.core.media.MediaRecord
import app.tellev.core.media.MEDIA_TYPE_VIDEO
import app.tellev.core.wechat.WX_ME
import app.tellev.core.wechat.WX_MSG_VIDEO
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WechatLocalFeedOps
import app.tellev.core.wechat.WechatTimeFormat
import app.tellev.core.wechat.WxFeedComment
import app.tellev.core.wechat.WxFeedPost
import app.tellev.feature.chat.MediaLightbox
import app.tellev.feature.wechat.Wx
import app.tellev.feature.wechat.WxAvatar
import app.tellev.feature.wechat.WxIcComment
import app.tellev.feature.wechat.WxIcLike
import app.tellev.feature.wechat.WxIcLikeFilled
import app.tellev.feature.wechat.WxIcon
import app.tellev.feature.wechat.WxIconData
import app.tellev.feature.wechat.WxMeAvatar
import app.tellev.feature.wechat.WxTextField
import app.tellev.feature.wechat.nearby.rememberNearbyAvatarFile
import app.tellev.feature.wechat.rememberWxAvatarFile
import coil.compose.SubcomposeAsyncImage
import java.io.File
import java.util.Locale

/**
 * 动态墙的卡片与小组件（M6；设计纪要 §7 / §15.4 的延伸）：
 * 一条动态 = 头像 / 名 / 时间 / 文本 / 图占位 / 定位 / 点赞 / 评论 / 打招呼；
 * 评论区展开后显示已有评论与输入框。作者是我时头像用 [WxMeAvatar]。
 */

/** 动态作者的头像文件：附近的人用生成的头像，联系人走上传 / 角色卡，我没有头像文件。 */
@Composable
internal fun rememberFeedAvatarFile(data: WechatData, post: WxFeedPost): File? {
    if (post.authorId == WX_ME || post.authorKind == WechatLocalFeedOps.KIND_ME) return null
    if (post.authorKind == WechatLocalFeedOps.KIND_CONTACT) {
        return rememberWxAvatarFile(data.contact(post.authorId))
    }
    val person = data.nearbyPeople.firstOrNull { it.id == post.authorId } ?: return null
    return rememberNearbyAvatarFile(person)
}

/** 动态作者显示名：查不到（删档 / 已刷掉）时显示「已注销」。 */
@Composable
internal fun feedAuthorLabel(data: WechatData, post: WxFeedPost): String =
    WechatLocalFeedOps.authorName(data, post.authorId, post.authorKind)
        ?: stringResource(R.string.wx_feed_muted_note)

/** 一条动态卡（[expanded] 时评论区展开；回调都由页面层接模块动作）。 */
@Composable
internal fun WxFeedPostCard(
    data: WechatData,
    post: WxFeedPost,
    authorName: String,
    placeName: String,
    timeText: String,
    canGreet: Boolean,
    expanded: Boolean,
    commentDraft: String,
    onToggleLike: () -> Unit,
    onToggleComments: () -> Unit,
    onGreet: () -> Unit,
    onOpenChat: () -> Unit,
    onCommentDraftChange: (String) -> Unit,
    onSendComment: () -> Unit,
) {
    val graph = LocalTellevGraph.current
    val dataRoot = remember(graph) { graph.dataStore.layout.root.toFile() }
    val liked = WX_ME in post.likes
    var lightboxOpen by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .background(Wx.bg2, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FeedAvatar(data = data, post = post, authorName = authorName, size = 40.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    authorName,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Wx.fg0,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    listOf(timeText, placeName.takeIf { it.isNotBlank() }).filterNotNull().joinToString(" · "),
                    fontSize = 12.sp,
                    color = Wx.fg2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (post.text.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                post.text,
                fontSize = 15.sp,
                lineHeight = 21.sp,
                color = Wx.fg0,
            )
        }
        // 配图 / 配视频（内容版本决定媒体种类）：生成落定显示媒体，视频出封面 + ▶、点开播放；
        // 只有提示词还没落路径时显示占位。2026-12-26：按媒体真实宽高比自适应，不再固定
        // 120dp 高 + 裁切（竖图 / 横图都会被裁得只剩中间一条）。
        val imagePath = post.imagePath?.takeIf { it.isNotBlank() }
        if (imagePath != null || post.imagePrompt.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            val imageFile = imagePath?.let { rel -> remember(rel, dataRoot) { File(dataRoot, rel) } }
            val posterFile = post.posterPath.takeIf { it.isNotBlank() }?.let { rel ->
                remember(post.posterPath, dataRoot) { File(dataRoot, rel) }
            }
            // 显示用的媒体文件：图片本体 / 视频封面。
            val shownFile = if (post.mediaType == WX_MSG_VIDEO) posterFile else imageFile
            val aspect = remember(shownFile?.absolutePath) {
                mediaAspectRatio(shownFile) ?: if (post.mediaType == WX_MSG_VIDEO) 16f / 9f else 0f
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .then(
                        if (aspect > 0f) {
                            // 极端比例钳制：超长竖图 / 超宽横图不至于撑满一屏或压成一条。
                            Modifier.aspectRatio(aspect.coerceIn(0.5f, 2.5f))
                        } else {
                            Modifier.height(120.dp)
                        },
                    )
                    .clip(RoundedCornerShape(8.dp))
                    .background(Wx.bg1)
                    .then(if (imagePath != null) Modifier.clickable { lightboxOpen = true } else Modifier),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    imagePath == null -> Text(
                        stringResource(if (post.mediaType == WX_MSG_VIDEO) R.string.wx_feed_video_placeholder else R.string.wx_feed_image_placeholder),
                        fontSize = 13.sp,
                        color = Wx.fg2,
                    )
                    post.mediaType == WX_MSG_VIDEO -> {
                        // 同聊天气泡 / 朋友圈九宫格：封面 + ▶；没有封面时用视频底色。
                        if (posterFile != null && posterFile.isFile) {
                            SubcomposeAsyncImage(
                                model = posterFile,
                                contentDescription = null,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Box(Modifier.fillMaxSize().background(Wx.videoPosterBg))
                        }
                        Text("▶", color = Color.White, fontSize = 26.sp)
                    }
                    else -> {
                        SubcomposeAsyncImage(
                            model = imageFile,
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        // 底部操作（2026-12-25 卡片化改版）：赞 / 评论改成图标 + 数字；打招呼 / 发消息保留成
        // 右下角小胶囊（这是真实功能入口，不能删）。
        Row(verticalAlignment = Alignment.CenterVertically) {
            FeedIconAction(
                icon = if (liked) WxIcLikeFilled else WxIcLike,
                count = post.likes.size,
                active = liked,
                onClick = onToggleLike,
            )
            Spacer(Modifier.width(16.dp))
            FeedIconAction(
                icon = WxIcComment,
                count = post.comments.size,
                active = expanded,
                onClick = onToggleComments,
            )
            Spacer(Modifier.weight(1f))
            when {
                canGreet -> FeedActionPill(label = stringResource(R.string.wx_nearby_greet), onClick = onGreet)
                post.authorKind != WechatLocalFeedOps.KIND_ME ->
                    FeedActionPill(label = stringResource(R.string.wx_feed_message), onClick = onOpenChat)
            }
        }
        if (expanded) {
            Spacer(Modifier.height(4.dp))
            FeedCommentArea(
                data = data,
                comments = post.comments,
                commentDraft = commentDraft,
                onDraftChange = onCommentDraftChange,
                onSend = onSendComment,
            )
        }
        // 点媒体看大图 / 放视频（与聊天气泡、朋友圈同一个查看器）。
        if (lightboxOpen) {
            val path = post.imagePath?.takeIf { it.isNotBlank() }
            if (path != null) {
                val record = remember(post.id, path, post.mediaType, post.format, post.posterPath, post.imagePrompt) {
                    MediaRecord(
                        id = post.id,
                        sessionId = "",
                        messageId = post.id,
                        occurrence = 0,
                        promptHash = "",
                        rawPrompt = post.imagePrompt,
                        status = MediaGenStatus.DONE,
                        relativePath = path,
                        mediaType = post.mediaType,
                        format = post.format.ifBlank { path.substringAfterLast('.', "png") },
                        posterPath = post.posterPath.takeIf { it.isNotBlank() },
                        declare = null,
                    )
                }
                MediaLightbox(
                    record = record,
                    dataRoot = dataRoot,
                    defaultSound = false,
                    onDismiss = { lightboxOpen = false },
                )
            }
        }
    }
}

/** 作者头像：我走 [WxMeAvatar]（跟随正文身份的头像），别人用档案 / 联系人头像，缺了首字占位。 */
@Composable
private fun FeedAvatar(data: WechatData, post: WxFeedPost, authorName: String, size: androidx.compose.ui.unit.Dp) {
    if (post.authorId == WX_ME || post.authorKind == WechatLocalFeedOps.KIND_ME) {
        WxMeAvatar(
            data = data,
            sessionCharacterId = "",
            size = size,
        )
    } else {
        WxAvatar(file = rememberFeedAvatarFile(data, post), name = authorName, size = size)
    }
}

/** 赞 / 评论：图标 + 数字（点过的高亮；数字为 0 时不显示）。 */
@Composable
private fun FeedIconAction(icon: WxIconData, count: Int, active: Boolean, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
    ) {
        WxIcon(
            icon,
            contentDescription = null,
            tint = if (active) Wx.brand else Wx.fg1,
            modifier = Modifier.size(15.dp),
        )
        if (count > 0) {
            Spacer(Modifier.width(4.dp))
            Text(
                "$count",
                fontSize = 13.sp,
                color = if (active) Wx.brand else Wx.fg1,
                maxLines = 1,
            )
        }
    }
}

/** 卡片右下角的小胶囊（打招呼 / 发消息）。 */
@Composable
private fun FeedActionPill(label: String, onClick: () -> Unit) {
    Text(
        label,
        fontSize = 12.sp,
        color = Wx.brand,
        maxLines = 1,
        modifier = Modifier
            .background(Wx.brand.copy(alpha = 0.12f), RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

/** 评论区：已有评论逐条 + 输入框与发送。 */
@Composable
private fun FeedCommentArea(
    data: WechatData,
    comments: List<WxFeedComment>,
    commentDraft: String,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        if (comments.isEmpty()) {
            Text(
                stringResource(R.string.wx_feed_no_comments),
                fontSize = 13.sp,
                color = Wx.fg2,
                modifier = Modifier.padding(vertical = 4.dp),
            )
        }
        comments.forEachIndexed { index, comment ->
            val name = WechatLocalFeedOps.authorName(data, comment.authorId, comment.authorKind)
                ?: stringResource(R.string.wx_feed_muted_note)
            Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.Top) {
                Text(
                    name,
                    fontSize = 13.sp,
                    color = Wx.brand,
                    modifier = Modifier.width(72.dp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    comment.text,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = Wx.fg0,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            WxTextField(
                value = commentDraft,
                onValueChange = onDraftChange,
                placeholder = stringResource(R.string.wx_feed_comment_hint),
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                stringResource(R.string.wx_feed_send),
                fontSize = 14.sp,
                color = if (commentDraft.isBlank()) Wx.fg3 else Wx.brand,
                modifier = Modifier
                    .clickable(enabled = commentDraft.isNotBlank(), onClick = onSend)
                    .padding(horizontal = 4.dp, vertical = 6.dp),
            )
        }
    }
}

/** 动态时间（照会话列表的分级：同天短时间 / 昨天 / 星期 / 日期）。 */
@Composable
internal fun feedTimeText(data: WechatData, millis: Long): String =
    WechatTimeFormat.listTime(
        millis = millis,
        nowMillis = data.nowMillis,
        locale = Locale.getDefault(),
        yesterdayLabel = stringResource(R.string.wx_time_yesterday),
    )

/** 本地图片 / 视频封面的宽高比（只读尺寸头、不解码像素）；文件缺失或读不出返回 null。 */
private fun mediaAspectRatio(file: File?): Float? {
    val f = file?.takeIf { it.isFile } ?: return null
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    return runCatching {
        BitmapFactory.decodeFile(f.absolutePath, opts)
        if (opts.outWidth > 0 && opts.outHeight > 0) {
            opts.outWidth.toFloat() / opts.outHeight.toFloat()
        } else {
            null
        }
    }.getOrNull()
}

/** 评论区空态复用（WxFeedPostCard 里也直接用字符串资源，这里给 LazyColumn 的空态用）。 */
@Composable
internal fun FeedEmptyHint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = Wx.fg1,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp),
    )
}
