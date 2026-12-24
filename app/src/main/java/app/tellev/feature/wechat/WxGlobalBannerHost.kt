package app.tellev.feature.wechat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.tellev.core.wechat.WX_CHAT_SINGLE
import app.tellev.core.wechat.WechatData

/**
 * App 内全局顶部横幅的宿主：挂在根导航（[app.tellev.ui.TellevRoot]）Scaffold 之上，
 * 用户不在微信 tab 时显示微信样式的横幅——新单聊/群聊消息与朋友圈生成成功。
 * 队列在 [WechatViewModel.globalNotices]，一次一条，5 秒或点按消失，同 key 合并计数。
 * 点聊天横幅：跳到微信 tab 并打开对应窗口；点朋友圈横幅：跳到微信并打开朋友圈。
 * 微信页内的横幅由 WechatScreen 自己渲染（聊天新消息的页内路由 + 朋友圈同款横幅）。
 */
@Composable
internal fun WxGlobalBannerHost(
    viewModel: WechatViewModel,
    data: WechatData,
    onNavigateToWechat: () -> Unit,
) {
    val notices by viewModel.globalNotices.collectAsState()
    val current = notices.firstOrNull() ?: return
    AnimatedVisibility(
        visible = true,
        enter = slideInVertically(tween(250)) { -it } + fadeIn(tween(250)),
        exit = slideOutVertically(tween(200)) { -it } + fadeOut(tween(200)),
        modifier = Modifier.fillMaxSize(),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .statusBarsPadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            WxBanner(
                token = current.seq,
                avatar = {
                    val chat = current.chatId?.let { id -> data.chat(id) }
                    val contact = chat?.takeIf { it.type == WX_CHAT_SINGLE }?.contactId
                    when {
                        contact != null -> WxContactAvatar(data = data, contactId = contact, size = 36.dp)
                        chat != null -> WxAvatarBox(data = data, chat = chat, size = 36.dp)
                        else -> Box(
                            Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(WxDim.AVATAR_CORNER.dp))
                                .background(Wx.moments),
                            contentAlignment = Alignment.Center,
                        ) {
                            WxIcon(WxIcMoments, Color.White, modifier = Modifier.size(22.dp))
                        }
                    }
                },
                title = current.title,
                preview = current.preview,
                badge = current.count,
                onDismiss = { viewModel.dismissGlobalNotice(current.seq) },
                onClick = {
                    viewModel.dismissGlobalNotice(current.seq)
                    if (current.chatId != null) {
                        viewModel.requestOpenChat(current.chatId)
                    } else {
                        viewModel.requestOpenMoments()
                    }
                    onNavigateToWechat()
                },
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
}
