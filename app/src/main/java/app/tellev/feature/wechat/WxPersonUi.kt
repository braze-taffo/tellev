package app.tellev.feature.wechat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tellev.R

/**
 * 附近的人 / 地图个人卡共用的展示小件：性别小签、档案字段行、动作小按钮。
 * 标签文案全部走 i18n，颜色只从 [Wx] 取。
 */

/** 性别小签：女 = 珊瑚色、男 = 蓝色；空 / 其它不显示。 */
@Composable
internal fun WxGenderBadge(gender: String, modifier: Modifier = Modifier) {
    val label = when (gender) {
        "男" -> stringResource(R.string.wx_gender_male)
        "女" -> stringResource(R.string.wx_gender_female)
        else -> return
    }
    val color = if (gender == "女") Wx.coral else Wx.blue
    Box(
        modifier
            .background(color.copy(alpha = 0.14f), RoundedCornerShape(4.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = 11.sp, color = color)
    }
}

/** 一条档案字段：左侧灰色标签 + 右侧正文（可折行）。 */
@Composable
internal fun WxProfileFieldRow(label: String, value: String, modifier: Modifier = Modifier) {
    if (value.isBlank()) return
    Row(
        verticalAlignment = Alignment.Top,
        modifier = modifier.fillMaxWidth().padding(vertical = 3.dp),
    ) {
        Text(
            label,
            fontSize = 12.sp,
            lineHeight = 18.sp,
            color = Wx.fg2,
            modifier = Modifier.width(64.dp),
        )
        Text(
            value,
            fontSize = 13.sp,
            lineHeight = 19.sp,
            color = Wx.fg0,
            modifier = Modifier.weight(1f),
        )
    }
}

/** 卡片内动作小按钮：品牌浅底 / 灰底，圆角 8dp，36dp 高。 */
@Composable
internal fun WxCardActionButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false,
    onClick: () -> Unit = {},
) {
    val ink = when {
        !enabled -> Wx.fg2
        primary -> Wx.brand
        else -> Wx.fg0
    }
    val bg = when {
        !enabled -> Wx.bg1
        primary -> Wx.brand.copy(alpha = 0.14f)
        else -> Wx.bg1
    }
    Box(
        modifier
            .background(bg, RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .defaultMinSize(minHeight = 30.dp)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            fontSize = 13.sp,
            lineHeight = 16.sp,
            // 关掉字体自带的上下留白：中文字形在固定高的按钮里才真正上下居中。
            style = TextStyle(platformStyle = PlatformTextStyle(includeFontPadding = false)),
            fontWeight = if (primary) FontWeight.SemiBold else FontWeight.Normal,
            color = ink,
            maxLines = 1,
        )
    }
}

/** 全宽动作按钮（档案面板底部用）：品牌实心 / 浅底两种。 */
@Composable
internal fun WxSheetActionButton(
    text: String,
    modifier: Modifier = Modifier,
    primary: Boolean = true,
    onClick: () -> Unit,
) {
    val bg = if (primary) Wx.brand else Wx.bg1
    val ink = if (primary) Color.White else Wx.fg0
    Box(
        modifier
            .fillMaxWidth()
            .background(bg, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = ink)
    }
}