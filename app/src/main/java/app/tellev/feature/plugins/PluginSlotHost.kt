package app.tellev.feature.plugins

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.tellev.core.model.ChatMessage
import app.tellev.core.plugin.PluginPermission
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import app.tellev.core.plugin.PluginHub
import app.tellev.core.plugin.PluginNotification
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject

/**
 * 通用声明式 UI 插槽条（混合 UI 方案 C：共享公共界面由原生 Compose 统一渲染并标注来源，
 * 避免不同插件在共享页面内直接注入任意脚本互相污染）。
 */
@Composable
internal fun PluginSlots.Chips(
    slot: String,
    message: ChatMessage? = null,
    trailingSlot: String? = null,
    excludePluginIds: Set<String> = emptySet(),
) {
    // Keep both input groups in a single scrollable row. Each action retains its
    // own slot and priority, including when the soft keyboard reduces chat height.
    val rows = if (trailingSlot == null) items(slot) else items(slot) + items(trailingSlot)
    val items = if (excludePluginIds.isEmpty()) rows else rows.filterNot { it.pluginId in excludePluginIds }
    if (items.isEmpty()) return
    var widget by remember(items, message?.id) { mutableStateOf<app.tellev.core.plugin.RegisteredUiContribution?>(null) }
    widget?.let { entry ->
        SlotWidget(entry, message, Modifier.fillMaxWidth()) { widget = null }
        return
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (entry in items) {
            val contrib = entry.contribution
            AssistChip(
                onClick = { if (contrib.type == "widget") widget = entry else invoke(entry, message) },
                label = {
                    Text(
                        text = if (contrib.badge.isBlank()) contrib.label else contrib.label + " · " + contrib.badge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = if (contrib.icon == "auto_awesome") Icons.Default.AutoAwesome else Icons.Default.Extension,
                        contentDescription = entry.pluginName,
                        modifier = Modifier.size(16.dp),
                    )
                },
            )
        }
    }
}

/**
 * 全局插件应用内通知横幅宿主。
 * 当微信类或其他后台插件在页面关闭后仍通过 QuickJS 处理事件并调用 `ctx.ui.notify(...)` 时，
 * 在屏幕顶部优雅弹出横幅，点击可直达对应插件独立页面，5 秒自动收起。
 */
@Composable
fun PluginGlobalNotificationHost(
    hub: PluginHub,
    onOpenPluginPage: (pluginId: String, pagePath: String, params: JsonObject) -> Unit,
    modifier: Modifier = Modifier,
) {
    var active by remember { mutableStateOf<PluginNotification?>(null) }

    val grants by hub.permissionStore.state.collectAsState()
    val profile by hub.profileStore.state.collectAsState()
    LaunchedEffect(grants, profile, active?.id) {
        active?.let {
            if (!hub.isPluginEnabled(it.pluginId) ||
                !hub.permissionStore.isGranted(it.pluginId, PluginPermission.UI_REGISTER)
            ) active = null
        }
    }

    LaunchedEffect(hub) {
        hub.notifications.collect { notification ->
            active = notification
        }
    }

    LaunchedEffect(active?.id) {
        if (active != null) {
            delay(5000L)
            active = null
        }
    }

    AnimatedVisibility(
        visible = active != null,
        enter = slideInVertically { -it } + fadeIn(),
        exit = slideOutVertically { -it } + fadeOut(),
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        val note = active ?: return@AnimatedVisibility
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.inverseSurface,
            tonalElevation = 6.dp,
            shadowElevation = 6.dp,
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    active = null
                    if (!note.actionPage.isNullOrBlank() && hub.isPluginEnabled(note.pluginId) &&
                        hub.permissionStore.isGranted(note.pluginId, PluginPermission.UI_REGISTER)
                    ) {
                        val params = buildJsonObject {
                            put("notificationId", note.id)
                            if (hub.permissionStore.isGranted(note.pluginId, PluginPermission.CHAT_READ)) {
                                note.sessionId?.let { put("sessionId", it) }
                            }
                        }
                        onOpenPluginPage(note.pluginId, note.actionPage, params)
                    }
                },
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Default.Notifications,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.inverseOnSurface,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = note.title,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.inverseOnSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (note.body.isNotBlank()) {
                        Text(
                            text = note.body,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.85f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
