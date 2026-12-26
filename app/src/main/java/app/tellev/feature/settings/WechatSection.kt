package app.tellev.feature.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import app.tellev.R

/**
 * App 设置 → 模型 页的「使用微信」总开关卡片。关闭后正文上下文不注入任何微信
 * 内容、微信侧一切生成停止、微信页面整体遮罩；数据保留，重新打开即恢复。
 * 开关状态与写入都经 TellevGraph.wechatEnabledFlow（运行时镜像），微信页即时生效。
 */
@Composable
internal fun WechatSwitchCard(
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    val title = stringResource(R.string.settings_wechat_title)
    SettingsEntry(
        icon = Icons.Default.Forum,
        title = title,
        summary = stringResource(R.string.settings_wechat_subtitle),
    ) {
        Switch(checked = enabled, onCheckedChange = onToggle, modifier = Modifier.semantics { contentDescription = title })
    }
}
