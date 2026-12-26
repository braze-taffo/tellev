package app.tellev.feature.plugins

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.tellev.R
import app.tellev.ui.PageMargin
import app.tellev.ui.PageSegments
import app.tellev.ui.PageToolbar
import app.tellev.ui.pageWidth
import app.tellev.core.plugin.PluginManager
import app.tellev.core.plugin.PluginPermission
import app.tellev.core.plugin.PluginSourceType
import app.tellev.core.plugin.PluginState
import app.tellev.core.plugin.PluginStatusSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Tellev 下一代插件管理中心。
 *
 * 4 个清晰视图：
 * 1. 插件：查看/筛选官方与第三方插件、本地安装 `.zip`/`.tvplugin`、启停、打开独立页面、卸载（可选保留数据）。
 * 2. 服务连接：按服务接口管理全局提供者与按消费者定向连接（例如正文用 DeepSeek、微信用 Gemini），重启持久化。
 * 3. 配置方案（Profiles）：切换、另存、导出脱敏 JSON、恢复官方默认组合。
 * 4. 权限与恢复：通俗中文权限管理开关、运行诊断与原生安全恢复入口。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PluginManagerScreen(
    pluginManager: PluginManager,
    onOpenPluginPage: (pluginId: String, pagePath: String) -> Unit,
    onEnterRecovery: () -> Unit,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
) {
    val plugins by pluginManager.plugins.collectAsState()
    val services by pluginManager.hub.servicesSnapshot.collectAsState()
    val profileState by pluginManager.hub.profileStore.state.collectAsState()
    val permState by pluginManager.hub.permissionStore.state.collectAsState()
    val activeProfile = profileState.profiles[profileState.activeProfileId]

    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }

    var selectedTab by remember { mutableIntStateOf(0) }
    var permissionFocus by remember { mutableStateOf<String?>(null) }
    var serviceQuery by remember { mutableStateOf("") }
    var filterMode by remember { mutableStateOf("all") } // all | third_party | official
    var advancedMode by remember { mutableStateOf(false) }
    var uninstallTarget by remember { mutableStateOf<PluginStatusSnapshot?>(null) }
    var uninstallKeepData by remember { mutableStateOf(true) }
    var showSaveProfileDialog by remember { mutableStateOf(false) }
    var newProfileName by remember { mutableStateOf("") }

    var showMarket by remember { mutableStateOf(false) }
    if (showMarket) {
        PluginMarketScreen(
            manager = pluginManager,
            onBack = { showMarket = false },
            onOpen = onOpenPluginPage,
            onReview = { showMarket = false; permissionFocus = it; selectedTab = 3 },
            modifier = modifier,
        )
        return
    }

    val installLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val msg = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        val res = pluginManager.installZip(stream, autoEnable = true)
                        if (res.isUpgrade) {
                            context.getString(R.string.plugins_install_updated, res.manifest.name, res.previousVersion.orEmpty(), res.manifest.version)
                        } else {
                            context.getString(R.string.plugins_install_success, res.manifest.name)
                        }
                    } ?: context.getString(R.string.plugins_install_cannot_open)
                }.getOrElse { context.getString(R.string.plugins_install_failed, it.message.orEmpty()) }
            }
            snackbar.showSnackbar(msg)
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            PageToolbar(
                title = stringResource(R.string.plugins_center_title),
                backLabel = stringResource(R.string.plugins_back),
                onBack = onBack,
                actions = {
                    TextButton(onClick = { advancedMode = !advancedMode }) {
                        Text(stringResource(if (advancedMode) R.string.plugins_view_normal else R.string.plugins_view_advanced))
                    }
                    IconButton(onClick = { installLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) }) {
                        Icon(Icons.Default.Add, contentDescription = stringResource(R.string.plugins_install_cd))
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding).pageWidth(),
        ) {
            PageSegments(
                labels = listOf(
                    stringResource(R.string.plugins_tab_plugins, plugins.size),
                    stringResource(R.string.plugins_tab_connections),
                    stringResource(R.string.plugins_tab_profiles),
                    stringResource(R.string.plugins_tab_permissions),
                ),
                selected = selectedTab,
                onSelect = { selectedTab = it },
                modifier = Modifier.padding(horizontal = PageMargin, vertical = 4.dp),
            )

            when (selectedTab) {
                0 -> PluginsListTab(
                    plugins = plugins,
                    missing = { item -> item.manifest.permissions.count { permState[item.id]?.granted?.contains(it) != true } },
                    onReview = { permissionFocus = it; selectedTab = 3 },
                    filterMode = filterMode,
                    advancedMode = advancedMode,
                    onFilterChange = { filterMode = it },
                    onMarketClick = { showMarket = true },
                    onInstallClick = { installLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
                    onToggle = { id, enabled ->
                        scope.launch {
                            runCatching { pluginManager.setPluginEnabled(id, enabled) }
                                .onFailure { snackbar.showSnackbar(context.getString(R.string.plugins_toggle_failed, it.message.orEmpty())) }
                        }
                    },
                    onOpenUi = onOpenPluginPage,
                    onRequestUninstall = {
                        uninstallKeepData = true
                        uninstallTarget = it
                    },
                )

                1 -> ServiceConnectionsTab(
                    query = serviceQuery,
                    onQuery = { serviceQuery = it },
                    onReview = { permissionFocus = it; selectedTab = 3 },
                    plugins = plugins,
                    services = services,
                    globalConnections = activeProfile?.globalConnections.orEmpty(),
                    consumerConnections = activeProfile?.consumerConnections.orEmpty(),
                    onSetGlobal = { service, providerId ->
                        pluginManager.hub.profileStore.setGlobalConnection(service, providerId)
                        scope.launch {
                            val msg = if (providerId != null && !pluginManager.hub.canProvideService(providerId, service)) {
                                context.getString(R.string.plugins_conn_unavailable, providerId)
                            } else {
                                context.getString(R.string.plugins_conn_global_updated, service)
                            }
                            snackbar.showSnackbar(msg)
                        }
                    },
                    onSetConsumer = { consumer, service, providerId ->
                        pluginManager.hub.profileStore.setConsumerConnection(consumer, service, providerId)
                        scope.launch {
                            val msg = if (providerId != null && !pluginManager.hub.canProvideService(providerId, service)) {
                                context.getString(R.string.plugins_conn_unavailable, providerId)
                            } else {
                                context.getString(R.string.plugins_conn_consumer_updated, consumer, service)
                            }
                            snackbar.showSnackbar(msg)
                        }
                    },
                )

                2 -> ProfilesTab(
                    activeProfileId = profileState.activeProfileId,
                    profiles = profileState.profiles.values.sortedBy { !it.builtIn },
                    onSwitch = { id ->
                        scope.launch {
                            pluginManager.switchProfile(id)
                            snackbar.showSnackbar(context.getString(R.string.plugins_profile_switched))
                        }
                    },
                    onSaveAs = {
                        newProfileName = ""
                        showSaveProfileDialog = true
                    },
                    onExport = {
                        val exported = pluginManager.hub.profileStore.exportProfileJson()
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("tellev-profile", exported))
                        scope.launch { snackbar.showSnackbar(context.getString(R.string.plugins_profile_exported)) }
                    },
                    onResetDefault = {
                        scope.launch {
                            val backup = pluginManager.resetToOfficialDefaults()
                            snackbar.showSnackbar(
                                context.getString(if (backup != null) R.string.plugins_profile_reset_backup else R.string.plugins_profile_reset),
                            )
                        }
                    },
                )

                3 -> PermissionsAndRecoveryTab(
                    plugins = plugins.sortedBy { it.id != permissionFocus },
                    permState = permState,
                    onTogglePermission = { pluginId, perm, granted ->
                        if (granted) {
                            pluginManager.hub.permissionStore.grant(pluginId, perm)
                        } else {
                            pluginManager.hub.permissionStore.revoke(pluginId, perm)
                        }
                    },
                    onEnterRecovery = onEnterRecovery,
                )
            }
        }
    }

    uninstallTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { uninstallTarget = null },
            title = { Text(stringResource(R.string.plugins_uninstall_title, target.manifest.name)) },
            text = {
                Column {
                    Text(stringResource(R.string.plugins_uninstall_body, target.id))
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = uninstallKeepData, onCheckedChange = { uninstallKeepData = it })
                        Text(stringResource(R.string.plugins_uninstall_keep_data))
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val keep = uninstallKeepData
                    uninstallTarget = null
                    scope.launch {
                        runCatching { pluginManager.uninstallPlugin(target.id, keepData = keep) }
                            .onSuccess { snackbar.showSnackbar(context.getString(R.string.plugins_uninstall_done, target.manifest.name)) }
                            .onFailure { snackbar.showSnackbar(context.getString(R.string.plugins_uninstall_failed, it.message.orEmpty())) }
                    }
                }) { Text(stringResource(R.string.plugins_uninstall_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { uninstallTarget = null }) { Text(stringResource(R.string.plugins_cancel)) }
            },
        )
    }

    if (showSaveProfileDialog) {
        AlertDialog(
            onDismissRequest = { showSaveProfileDialog = false },
            title = { Text(stringResource(R.string.plugins_save_profile_title)) },
            text = {
                OutlinedTextField(
                    value = newProfileName,
                    onValueChange = { newProfileName = it },
                    label = { Text(stringResource(R.string.plugins_save_profile_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    enabled = newProfileName.isNotBlank(),
                    onClick = {
                        val name = newProfileName.trim()
                        val id = "user.${System.currentTimeMillis()}"
                        pluginManager.hub.profileStore.saveProfileAs(id, name, context.getString(R.string.plugins_save_profile_desc))
                        showSaveProfileDialog = false
                        scope.launch { snackbar.showSnackbar(context.getString(R.string.plugins_save_profile_saved, name)) }
                    },
                ) { Text(stringResource(R.string.plugins_save)) }
            },
            dismissButton = {
                TextButton(onClick = { showSaveProfileDialog = false }) { Text(stringResource(R.string.plugins_cancel)) }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PluginsListTab(
    missing: (PluginStatusSnapshot) -> Int,
    onReview: (String) -> Unit,
    plugins: List<PluginStatusSnapshot>,
    filterMode: String,
    advancedMode: Boolean,
    onFilterChange: (String) -> Unit,
    onMarketClick: () -> Unit,
    onInstallClick: () -> Unit,
    onToggle: (String, Boolean) -> Unit,
    onOpenUi: (String, String) -> Unit,
    onRequestUninstall: (PluginStatusSnapshot) -> Unit,
) {
    val filtered = remember(plugins, filterMode) {
        when (filterMode) {
            "third_party" -> plugins.filter { it.sourceType == PluginSourceType.THIRD_PARTY_JS }
            "official" -> plugins.filter { it.manifest.official }
            else -> plugins
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = PageMargin, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Button(onClick = onMarketClick) { Text(stringResource(R.string.market_title)) }
                OutlinedButton(onClick = onInstallClick) { Text(stringResource(R.string.plugins_install_button)) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = filterMode == "all", onClick = { onFilterChange("all") }, label = { Text(stringResource(R.string.plugins_filter_all)) })
                FilterChip(selected = filterMode == "third_party", onClick = { onFilterChange("third_party") }, label = { Text(stringResource(R.string.plugins_filter_third_party)) })
                FilterChip(selected = filterMode == "official", onClick = { onFilterChange("official") }, label = { Text(stringResource(R.string.plugins_filter_official)) })
            }
        }

        items(filtered, key = { it.id }) { item ->
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    modifier = Modifier.align(Alignment.CenterVertically),
                                    text = item.manifest.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    modifier = Modifier.align(Alignment.CenterVertically),
                                    text = stringResource(if (item.manifest.official) R.string.plugins_badge_official else R.string.plugins_badge_third_party),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (item.manifest.official) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary,
                                )
                            }
                            if (item.manifest.description.isNotBlank()) {
                                Text(
                                    text = item.manifest.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Switch(
                            modifier = Modifier.semantics { contentDescription = item.manifest.name },
                            checked = item.enabled,
                            onCheckedChange = { onToggle(item.id, it) },
                        )
                    }

                    val ungranted = missing(item)
                    if (ungranted > 0 && item.enabled) {
                        TextButton(onClick = { onReview(item.id) }) {
                            Text(stringResource(R.string.plugins_review_permissions, ungranted))
                        }
                    }

                    if (item.missingRequiredServices.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = stringResource(R.string.plugins_missing_services, item.missingRequiredServices.joinToString(", ")),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (item.state == PluginState.FAILED && !item.lastError.isNullOrBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.plugins_runtime_error, item.lastError),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }

                    if (advancedMode) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = stringResource(R.string.plugins_advanced_meta, item.id, item.manifest.version, item.state.name, item.loadDurationMs),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val provides = item.manifest.resolvedServices().map { it.name }
                        if (provides.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.padding(top = 4.dp),
                            ) {
                                provides.forEach { svc ->
                                    AssistChip(onClick = {}, label = { Text(stringResource(R.string.plugins_provides_chip, svc)) })
                                }
                            }
                        }
                    }

                    val hasUi = !item.manifest.ui.isNullOrBlank() && item.enabled
                    val canUninstall = item.sourceType == PluginSourceType.THIRD_PARTY_JS
                    if (hasUi || canUninstall) {
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (hasUi) {
                                OutlinedButton(onClick = { onOpenUi(item.id, item.manifest.ui.orEmpty()) }) {
                                    Icon(Icons.Default.OpenInBrowser, contentDescription = null)
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.plugins_open_page))
                                }
                            }
                            if (canUninstall) {
                                TextButton(onClick = { onRequestUninstall(item) }) {
                                    Icon(Icons.Default.Delete, contentDescription = null)
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.plugins_uninstall))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfilesTab(
    activeProfileId: String,
    profiles: List<app.tellev.core.plugin.PluginProfile>,
    onSwitch: (String) -> Unit,
    onSaveAs: () -> Unit,
    onExport: () -> Unit,
    onResetDefault: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = PageMargin, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onSaveAs, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.plugins_profile_save_as)) }
                OutlinedButton(onClick = onExport, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.plugins_profile_export)) }
            }
        }
        items(profiles, key = { it.id }) { profile ->
            val isActive = profile.id == activeProfileId
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = if (isActive) {
                    CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
                } else {
                    CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = profile.name + if (isActive) stringResource(R.string.plugins_profile_active_suffix) else "",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = stringResource(R.string.plugins_profile_stats, profile.enabledPlugins.size, profile.globalConnections.size),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (!isActive) {
                        Button(onClick = { onSwitch(profile.id) }) { Text(stringResource(R.string.plugins_profile_switch)) }
                    }
                }
            }
        }
        item {
            OutlinedButton(
                onClick = onResetDefault,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Default.Refresh, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.plugins_profile_reset_button))
            }
        }
    }
}

@Composable
private fun PermissionsAndRecoveryTab(
    plugins: List<PluginStatusSnapshot>,
    permState: Map<String, app.tellev.core.plugin.PluginPermissionRecord>,
    onTogglePermission: (String, PluginPermission, Boolean) -> Unit,
    onEnterRecovery: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = PageMargin, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.plugins_recovery_card_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(stringResource(R.string.plugins_recovery_card_desc), style = MaterialTheme.typography.bodySmall)
                    }
                    OutlinedButton(onClick = onEnterRecovery) {
                        Icon(Icons.Default.Build, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.plugins_recovery_enter))
                    }
                }
            }
        }

        val withPerms = plugins.filter { it.manifest.permissions.isNotEmpty() }
        items(withPerms, key = { it.id }) { plugin ->
            val rec = permState[plugin.id]
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "${plugin.manifest.name} (${plugin.id})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(6.dp))
                    plugin.manifest.permissions.forEach { perm ->
                        val granted = rec?.granted?.contains(perm) == true
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .toggleable(granted, role = Role.Switch) { onTogglePermission(plugin.id, perm, it) }
                                .heightIn(min = 48.dp).padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = permissionFriendlyLabel(perm) + if (perm.highRisk) stringResource(R.string.plugins_perm_high_risk_suffix) else "",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (perm.highRisk) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(end = 10.dp),
                                )
                            }
                            Switch(checked = granted, onCheckedChange = null)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun permissionFriendlyLabel(perm: PluginPermission): String = when (perm) {
    PluginPermission.CHARACTER_READ -> stringResource(R.string.plugins_perm_character_read)
    PluginPermission.CHAT_READ -> stringResource(R.string.plugins_perm_chat_read)
    PluginPermission.CHAT_WRITE -> stringResource(R.string.plugins_perm_chat_write)
    PluginPermission.PROMPT_MODIFY -> stringResource(R.string.plugins_perm_prompt_modify)
    PluginPermission.LLM_INVOKE -> stringResource(R.string.plugins_perm_llm_invoke)
    PluginPermission.NETWORK -> stringResource(R.string.plugins_perm_network)
    PluginPermission.FILES -> stringResource(R.string.plugins_perm_files)
    PluginPermission.MEDIA -> stringResource(R.string.plugins_perm_media)
    PluginPermission.CLIPBOARD -> stringResource(R.string.plugins_perm_clipboard)
    PluginPermission.MICROPHONE -> stringResource(R.string.plugins_perm_microphone)
    PluginPermission.STORAGE -> stringResource(R.string.plugins_perm_storage)
    PluginPermission.EVENTS -> stringResource(R.string.plugins_perm_events)
    PluginPermission.SERVICE_CALL -> stringResource(R.string.plugins_perm_service_call)
    PluginPermission.UI_REGISTER -> stringResource(R.string.plugins_perm_ui_register)
    PluginPermission.SETTINGS_READ -> stringResource(R.string.plugins_perm_settings_read)
    PluginPermission.SETTINGS_WRITE -> stringResource(R.string.plugins_perm_settings_write)
    PluginPermission.CHARACTER_WRITE -> stringResource(R.string.plugins_perm_character_write)
    PluginPermission.WORLDBOOK_READ -> stringResource(R.string.plugins_perm_worldbook_read)
    PluginPermission.WORLDBOOK_WRITE -> stringResource(R.string.plugins_perm_worldbook_write)
    PluginPermission.PRESET_READ -> stringResource(R.string.plugins_perm_preset_read)
    PluginPermission.PRESET_WRITE -> stringResource(R.string.plugins_perm_preset_write)
    PluginPermission.CREATION_READ -> stringResource(R.string.plugins_perm_creation_read)
    PluginPermission.CREATION_WRITE -> stringResource(R.string.plugins_perm_creation_write)
    PluginPermission.WECHAT_READ -> stringResource(R.string.plugins_perm_wechat_read)
    PluginPermission.WECHAT_WRITE -> stringResource(R.string.plugins_perm_wechat_write)
    PluginPermission.SETTINGS_MANAGE -> stringResource(R.string.plugins_perm_settings_manage)
    PluginPermission.PROVIDER_MANAGE -> stringResource(R.string.plugins_perm_provider_manage)
    PluginPermission.MEDIA_MANAGE -> stringResource(R.string.plugins_perm_media_manage)
    PluginPermission.PERSONA_MANAGE -> stringResource(R.string.plugins_perm_persona_manage)
    PluginPermission.SECRETS_MANAGE -> stringResource(R.string.plugins_perm_secrets_manage)
    PluginPermission.BACKUP_MANAGE -> stringResource(R.string.plugins_perm_backup_manage)
    PluginPermission.COMPAT_INVOKE -> stringResource(R.string.plugins_perm_compat_invoke)
    PluginPermission.SERVICE_REPLACE -> stringResource(R.string.plugins_perm_service_replace)
}
