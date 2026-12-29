package app.tellev.feature.wechat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * AI 话题卡行（聊天窗口与视频通话共用）：3 条「你接下来可以说的话」，点一条填进输入框。
 * 暗色品牌色胶囊 + 小闪光图标，与正式聊天 / 通话同一视觉；亮色用半透明绿胶囊 + 绿描边绿字。
 */
@Composable
internal fun ChatTopicCardsRow(
    cards: List<String>,
    onPick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val dark = LocalWxPalette.current.isDark
    // 亮色：胶囊半透明绿底 + 深绿字，浮在消息上时滚过的消息能从胶囊里透出来；暗色保持原样。
    val ink = if (dark) Color.White else Wx.brandPressed
    val pillBg = if (dark) Wx.brand.copy(alpha = 0.30f) else Wx.brand.copy(alpha = 0.16f)
    val pillBorder = Wx.brand.copy(alpha = 0.55f)
    Row(
        modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        cards.forEach { card ->
            Row(
                Modifier
                    .clip(RoundedCornerShape(50))
                    .background(pillBg)
                    .border(1.dp, pillBorder, RoundedCornerShape(50))
                    .clickable { onPick(card) }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WxIcon(
                    WxIcSparkle,
                    contentDescription = null,
                    tint = if (dark) Color.White.copy(alpha = 0.85f) else ink.copy(alpha = 0.85f),
                    modifier = Modifier.size(13.dp),
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    card,
                    color = ink,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}