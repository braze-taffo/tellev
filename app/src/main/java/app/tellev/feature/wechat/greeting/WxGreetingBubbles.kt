package app.tellev.feature.wechat.greeting

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tellev.R
import app.tellev.core.wechat.WxMessage
import app.tellev.core.wechat.WX_ME
import app.tellev.core.wechat.WX_MSG_IMAGE
import app.tellev.core.wechat.WX_MSG_SYSTEM
import app.tellev.core.wechat.WX_MSG_VOICE
import app.tellev.feature.wechat.Wx
import app.tellev.feature.wechat.wxBubbleShape

/**
 * 打招呼会话的气泡（复用微信的气泡形状与配色，简化到临时会话需要的四种）：
 * 文本 / 语音（占位，点击无播放——本期不出音）/ 图片（占位）/ 系统说明行。
 * 陌生人的气泡带发送人名（「我」的照微信习惯不署名）。
 */
@Composable
internal fun WxGreetingBubble(message: WxMessage, personName: String, myName: String) {
    if (message.type == WX_MSG_SYSTEM) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text(message.text, fontSize = 11.sp, color = Wx.fg2)
        }
        return
    }
    val mine = message.senderId == WX_ME
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (mine) androidx.compose.foundation.layout.Arrangement.End
        else androidx.compose.foundation.layout.Arrangement.Start,
        verticalAlignment = Alignment.Bottom,
    ) {
        if (!mine) {
            Text(
                message.senderName.ifBlank { personName },
                fontSize = 11.sp,
                color = Wx.fg2,
                modifier = Modifier.padding(end = 6.dp),
            )
        }
        WxGreetingBubbleBody(message = message, mine = mine)
    }
}

@Composable
private fun WxGreetingBubbleBody(message: WxMessage, mine: Boolean) {
    val bg = if (mine) Wx.bubbleMine else Wx.bg2
    when (message.type) {
        WX_MSG_VOICE -> {
            val seconds = message.durationSec.coerceIn(1, 60)
            Row(
                modifier = Modifier
                    .background(bg, remember(mine) { wxBubbleShape(mine) })
                    .clickable { /* 本期只展示：语音占位不接播放。 */ }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.wx_hi_voice), fontSize = 14.sp, color = Wx.fg0)
                Text(
                    "\"${seconds}\"",
                    fontSize = 12.sp,
                    color = Wx.fg1,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        }
        WX_MSG_IMAGE -> Box(
            modifier = Modifier
                .background(bg, remember(mine) { wxBubbleShape(mine) })
                .widthIn(min = 96.dp)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                message.declare.ifBlank { stringResource(R.string.wx_hi_image) },
                fontSize = 13.sp,
                lineHeight = 18.sp,
                color = Wx.fg1,
            )
        }
        else -> Box(
            modifier = Modifier
                .background(bg, remember(mine) { wxBubbleShape(mine) })
                .widthIn(max = 280.dp)
                .padding(horizontal = 12.dp, vertical = 9.dp),
        ) {
            Text(
                message.text,
                fontSize = 16.sp,
                lineHeight = 22.sp,
                color = Wx.fg0,
            )
        }
    }
}
