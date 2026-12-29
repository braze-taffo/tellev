package app.tellev.feature.wechat.nearby

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tellev.LocalTellevGraph
import app.tellev.R
import app.tellev.core.media.MEDIA_TYPE_IMAGE
import app.tellev.core.media.MEDIA_TYPE_VIDEO
import app.tellev.core.media.MediaGenStatus
import app.tellev.core.media.MediaRecord
import app.tellev.core.wechat.WX_ME
import app.tellev.core.wechat.WX_MSG_VIDEO
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WechatGreetingOps
import app.tellev.core.wechat.WxMomentComment
import app.tellev.core.wechat.WxMomentImage
import app.tellev.feature.chat.MediaLightbox
import app.tellev.feature.wechat.CommentInputBar
import app.tellev.feature.wechat.MomentAvatar
import app.tellev.feature.wechat.MomentPostCard
import app.tellev.feature.wechat.Wx
import app.tellev.feature.wechat.WxAvatar
import app.tellev.feature.wechat.WxDim
import app.tellev.feature.wechat.WxGenderBadge
import app.tellev.feature.wechat.WxTopBar
import app.tellev.feature.wechat.WechatViewModel

/**
 * 「TA 的朋友圈」个人主页（V3 §5.1：唯一的朋友圈个人页）。
 * 两种模式共用一套版面（以附近的人版样式为准：头像 + 昵称 + 副标题 + 条数 + 帖子列表）：
 *  - [personId]（陌生人）：读 [app.tellev.core.wechat.WxNearbyPerson.moments]，可点赞、不可评论；
 *  - [contactId]（联系人 / 转正者）：读主流 [WechatData.moments]，点赞 / 评论走现有主流 API。
 * 承载层是 [app.tellev.feature.wechat.WxSlideOver]（带滑返手势）；顶栏下内容列用 weight 排布，
 * 修单条帖子被顶栏遮住的问题（V3 §5.2）。
 */
@Composable
internal fun WxPersonMomentsPage(
    viewModel: WechatViewModel,
    data: WechatData,
    personId: String? = null,
    contactId: String? = null,
    onBack: () -> Unit,
) {
    val person = personId?.let { id -> data.nearbyPeople.firstOrNull { it.id == id } }
    val contact = contactId?.let { id -> data.contact(id) }
    if (person == null && contact == null) {
        // 目标被删除（换一批 / 删除联系人）后自动退出。
        LaunchedEffect(personId, contactId) { onBack() }
        return
    }
    var lightboxImage by remember { mutableStateOf<WxMomentImage?>(null) }
    // 联系人模式的评论输入条（陌生人不可评论）。
    var commentTarget by remember { mutableStateOf<String?>(null) }
    BackHandler(enabled = commentTarget != null) { commentTarget = null }

    val posts = if (person != null) {
        person.moments.sortedByDescending { it.createdAtMillis }
    } else {
        data.moments.filter { it.contactId == contactId }.sortedByDescending { it.no }
    }
    val name = person?.name ?: contact?.displayName().orEmpty()
    val gender = person?.gender ?: contact?.gender.orEmpty()
    val subtitle = if (person != null) {
        person.profile.signature.takeIf { it.isNotBlank() }
            ?: person.profile.identity.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.wx_nearby_tag_stranger)
    } else {
        val relation = contact?.let { WechatGreetingOps.contactRelationText(data, it) }.orEmpty()
        relation.ifBlank { stringResource(R.string.wx_nearby_tag_friend) }
    }
    val avatar: @Composable () -> Unit = {
        if (person != null) {
            WxAvatar(file = rememberNearbyAvatarFile(person), name = person.name, size = WxDim.AVATAR_MESSAGE.dp, corner = 8.dp)
        } else if (contactId != null) {
            MomentAvatar(viewModel = viewModel, data = data, authorId = contactId, size = WxDim.AVATAR_MESSAGE.dp)
        }
    }
    Box(Modifier.fillMaxSize().background(Wx.bg0)) {
        Column(Modifier.fillMaxSize()) {
            WxTopBar(title = stringResource(R.string.wx_person_moments_title), onBack = onBack)
            // 顶部头像 + 昵称 + 签名 / 关系。
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                if (person != null) {
                    WxAvatar(file = rememberNearbyAvatarFile(person), name = person.name, size = 48.dp, corner = 10.dp)
                } else if (contactId != null) {
                    MomentAvatar(viewModel = viewModel, data = data, authorId = contactId, size = 48.dp)
                }
                Column(Modifier.padding(start = 12.dp).weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            name,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Wx.fg0,
                            maxLines = 1,
                        )
                        if (gender.isNotBlank()) WxGenderBadge(gender, Modifier.padding(start = 6.dp))
                    }
                    if (subtitle.isNotBlank()) {
                        Text(
                            subtitle,
                            fontSize = 12.sp,
                            color = Wx.fg1,
                            maxLines = 1,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
                Text(
                    stringResource(R.string.wx_person_moments_count, posts.size),
                    fontSize = 12.sp,
                    color = Wx.fg2,
                )
            }
            if (posts.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(
                        stringResource(R.string.wx_moments_empty),
                        color = Wx.fg1,
                        fontSize = 14.sp,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.Top,
                ) {
                    items(posts, key = { it.id }) { post ->
                        MomentPostCard(
                            post = post,
                            authorName = if (person != null) person.name else data.momentAuthorName(post.contactId),
                            avatar = avatar,
                            busy = false,
                            nameOf = { id ->
                                if (person != null) {
                                    if (id == WX_ME || id == "") data.userInfo.nickname.ifBlank { "User" } else id
                                } else {
                                    data.momentAuthorName(id)
                                }
                            },
                            // 陌生人可点赞不可评论；联系人完整互动（点赞 / 评论走主流 API）。
                            onLike = {
                                if (person != null) viewModel.nearbyModule.togglePersonMomentLike(post.id)
                                else viewModel.toggleMomentLike(post.id)
                            },
                            onComment = if (person == null) {
                                { commentTarget = post.id }
                            } else {
                                null
                            },
                            onLongPress = {},
                            onImageClick = { lightboxImage = it },
                            onRetryImage = { image ->
                                if (person != null) {
                                    viewModel.nearbyModule.retryPersonMomentMedia(post.id, image.id)
                                } else {
                                    viewModel.retryMomentMedia(post.id, image.id)
                                }
                            },
                            onCommentLongPress = { _: WxMomentComment -> },
                        )
                        Spacer(Modifier.height(1.dp).background(Wx.bg1))
                    }
                }
            }
        }
        commentTarget?.let { postId ->
            CommentInputBar(
                modifier = Modifier.align(Alignment.BottomCenter),
                replyToName = null,
                onSend = { text ->
                    viewModel.commentMoment(postId, text, null)
                    commentTarget = null
                },
                onDismiss = { commentTarget = null },
            )
        }
    }
    lightboxImage?.let { image ->
        val graph = LocalTellevGraph.current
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
}