package app.tellev.feature.plugins

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.tellev.R
import app.tellev.core.plugin.PluginManager
import app.tellev.core.plugin.PluginState
import app.tellev.core.plugin.PluginSourceType
import app.tellev.core.plugin.GrantProposal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 极简原生故障恢复界面（不依赖任何业务插件）。
 *
 * 触发条件：所有业务插件关闭、主界面插件（`app.home`）缺失或加载失败、连续启动崩溃、或用户手动进入。
 * 能力：
 * - 查看进入恢复模式的原因与错误详情
 * - 查看所有已安装插件并启停
 * - 直接从本地安装 `.zip` / `.tvplugin` 插件包
 * - 一键恢复官方默认配置（自动保留旧配置备份，绝不清空用户聊天记录与插件数据）
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecoveryScreen(
    pluginManager: PluginManager,
    onRecovered: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val plugins by pluginManager.plugins.collectAsState()
    val reason by pluginManager.recoveryReason.collectAsState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var feedback by remember { mutableStateOf<String?>(null) }

    var review by remember { mutableStateOf<List<GrantProposal>?>(null) }
    val grants by pluginManager.hub.permissionStore.state.collectAsState()
    val missing = remember(plugins, grants) {
        plugins.filter { it.enabled && it.sourceType == PluginSourceType.BUILTIN_NATIVE }.mapNotNull {
            val permissions = it.manifest.permissions.toSet() - grants[it.id]?.granted.orEmpty()
            if (permissions.isEmpty()) null else GrantProposal(it.manifest, permissions)
        }.sortedBy { it.manifest.id }
    }
    review?.let { requests ->
        androidx.activity.compose.BackHandler { review = null }
        GrantSelection(requests, restoring = true) { selection ->
            review = null
            if (selection.values.any { it.isNotEmpty() }) scope.launch {
                val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    pluginManager.approveRecoverySelection(selection)
                }
                if (ok) onRecovered() else feedback = context.getString(R.string.plugins_recovery_home_not_ready)
            }
        }
        return
    }
    var manage by remember { mutableStateOf(false) }
    if (manage) {
        androidx.activity.compose.BackHandler { manage = false }
        PluginManagerScreen(
            pluginManager, onOpenPluginPage = { _, _ -> }, onEnterRecovery = { manage = false },
            onBack = { manage = false },
        )
        return
    }
    val installLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            feedback = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        val res = pluginManager.installZip(stream, autoEnable = true)
                        context.getString(R.string.plugins_recovery_install_success, res.manifest.name, res.manifest.id, res.manifest.version)
                    } ?: context.getString(R.string.plugins_recovery_cannot_read)
                }.getOrElse { context.getString(R.string.plugins_install_failed, it.message.orEmpty()) }
            }
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Build, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.plugins_recovery_title))
                    }
                },
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (missing.isNotEmpty()) item {
                Button(onClick = { review = missing }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.plugins_grant_review_again))
                }
            }
            item {
                OutlinedButton(onClick = { manage = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.plugins_manage_modules))
                }
            }
            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                    ),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.Warning,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.plugins_recovery_banner_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = reason ?: stringResource(R.string.plugins_recovery_default_reason),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = stringResource(R.string.plugins_recovery_data_safe_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.85f),
                        )
                    }
                }
            }

            if (!feedback.isNullOrBlank()) {
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                        Text(
                            text = feedback.orEmpty(),
                            modifier = Modifier.padding(12.dp),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = {
                            scope.launch {
                                val backup = pluginManager.resetToOfficialDefaults()
                                feedback = if (backup != null) {
                                    context.getString(R.string.plugins_recovery_reset_backup, backup.fileName.toString())
                                } else {
                                    context.getString(R.string.plugins_profile_reset)
                                }
                                onRecovered()
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.plugins_recovery_reset_btn))
                    }
                    OutlinedButton(
                        onClick = { installLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.plugins_recovery_install_btn))
                    }
                }
            }

            item {
                OutlinedButton(
                    onClick = {
                        if (pluginManager.exitRecoveryModeIfHealthy()) {
                            onRecovered()
                        } else {
                            feedback = context.getString(R.string.plugins_recovery_home_not_ready)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.plugins_recovery_retry_btn))
                }
            }

            item {
                Text(
                    text = stringResource(R.string.plugins_recovery_installed_count, plugins.size),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            items(plugins, key = { it.id }) { plugin ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = plugin.manifest.name,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = "${plugin.id} · v${plugin.manifest.version} · ${plugin.state.name}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (plugin.state == PluginState.FAILED && !plugin.lastError.isNullOrBlank()) {
                                Text(
                                    text = stringResource(R.string.plugins_recovery_plugin_error, plugin.lastError),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                        Switch(
                            checked = plugin.enabled,
                            onCheckedChange = { checked ->
                                scope.launch {
                                    runCatching { pluginManager.setPluginEnabled(plugin.id, checked) }
                                        .onFailure { feedback = context.getString(R.string.plugins_recovery_action_failed, it.message.orEmpty()) }
                                }
                            },
                        )
                    }
                }
            }

            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}
