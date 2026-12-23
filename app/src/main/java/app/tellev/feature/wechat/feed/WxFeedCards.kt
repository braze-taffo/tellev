package app.tellev.feature.wechat.feed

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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tellev.LocalTellevGraph
import app.tellev.R
import app.tellev.core.wechat.WX_ME
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WechatLocalFeedOps
import app.tellev.core.wechat.WechatTimeFormat
import app.tellev.core.wechat.WxFeedComment
import app.tellev.core.wechat.WxFeedPost
import app.tellev.feature.wechat.Wx
import app.tellev.feature.wechat.WxAvatar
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
    Column(
        Modifier
            .fillMaxWidth()
            .background(Wx.bg2)
            .padding(horizontal = 16.dp, vertical = 12.dp),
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
        // 配图：后台生图落定显示图片；只有 imagePrompt 还没落 imagePath 时显示占位。
        val imagePath = post.imagePath?.takeIf { it.isNotBlank() }
        if (imagePath != null || post.imagePrompt.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(120.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Wx.bg1),
                contentAlignment = Alignment.Center,
            ) {
                if (imagePath != null) {
                    val file = remember(imagePath, dataRoot) { File(dataRoot, imagePath) }
                    SubcomposeAsyncImage(
                        model = file,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Text(
                        stringResource(R.string.wx_feed_image_placeholder),
                        fontSize = 13.sp,
                        color = Wx.fg2,
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            FeedAction(
                label = stringResource(R.string.wx_feed_like) + if (post.likes.isEmpty()) "" else " ${post.likes.size}",
                active = liked,
                onClick = onToggleLike,
            )
            FeedAction(
                label = stringResource(R.string.wx_feed_comment) + if (post.comments.isEmpty()) "" else " ${post.comments.size}",
                active = expanded,
                onClick = onToggleComments,
            )
            when {
                canGreet -> FeedAction(label = stringResource(R.string.wx_nearby_greet), active = false, onClick = onGreet)
                post.authorKind != WechatLocalFeedOps.KIND_ME -> FeedAction(
                    label = stringResource(R.string.wx_feed_message),
                    active = false,
                    onClick = onOpenChat,
                )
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

/** 赞 / 评论 / 打招呼的文字小按钮（点过的高亮）。 */
@Composable
private fun FeedAction(label: String, active: Boolean, onClick: () -> Unit) {
    Text(
        label,
        fontSize = 13.sp,
        color = if (active) Wx.brand else Wx.fg1,
        modifier = Modifier
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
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
