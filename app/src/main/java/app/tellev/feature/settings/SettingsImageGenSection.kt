package app.tellev.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import app.tellev.R
import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.provider.ComfyUiAdapter
import app.tellev.core.provider.NovelAiImageSettings
import app.tellev.core.provider.NovelAiImageRelay
import app.tellev.core.provider.ProviderCatalog

/** 主设置页生图入口卡片的摘要行：当前引擎与各引擎配置状态。 */
internal fun imageGenSummary(state: SettingsUiState, mediaConfigured: Boolean): String {
    val engineName = when (state.imageEngine) {
        ProviderCatalog.NOVELAI_IMAGE -> "NovelAI"
        else -> "ComfyUI"
    }
    val configured = UiStrings.get(S.setimg_state_configured)
    val unconfigured = UiStrings.get(S.setimg_state_unconfigured)
    val parts = listOf(
        "ComfyUI " + if (mediaConfigured) configured else unconfigured,
        "NovelAI " + if ((if (state.novelAiSettings.useRelay) state.novelAiRelayToken else state.novelAiToken).isNotBlank() &&
            runCatching { NovelAiImageRelay.validate(state.novelAiSettings) }.isSuccess) configured else unconfigured,
    )
    return UiStrings.get(S.setimg_entry_summary, engineName, parts.joinToString(" · "))
}

@Composable
internal fun ImageGenEntryCard(
    state: SettingsUiState,
    mediaConfigured: Boolean,
    onClick: () -> Unit,
) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Default.Tune,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(stringResource(R.string.setimg_entry_title), style = MaterialTheme.typography.titleMedium)
                Text(
                    imageGenSummary(state, mediaConfigured),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
internal fun LazyListScope.imageGenDetailsItems(
    state: SettingsUiState,
    viewModel: SettingsViewModel,
    mediaGen: MediaGenEditState,
    comfyAdapter: ComfyUiAdapter,
    comfyTab: Int,
    onComfyTabChange: (Int) -> Unit,
    onOpenNovelAiParamsDialog: () -> Unit,
    novelAiTokenVisible: Boolean,
    onToggleNovelAiTokenVisible: () -> Unit,
    onNotify: (String) -> Unit = {},
) {
    // ── 生图引擎：聊天「生成图片」按钮走哪个引擎，各引擎配置见下方对应区块 ──
    item(key = "image_engine_header") {
        SectionHeader(
            icon = Icons.Default.Tune,
            title = stringResource(R.string.setimg_engine_header),
        )
    }
    item(key = "image_engine") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(R.string.setimg_engine_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = state.imageEngine == ProviderCatalog.COMFYUI,
                    onClick = { viewModel.selectImageEngine(ProviderCatalog.COMFYUI) },
                    label = { Text(stringResource(R.string.setimg_engine_comfy)) },
                )
                FilterChip(
                    selected = state.imageEngine == ProviderCatalog.NOVELAI_IMAGE,
                    onClick = { viewModel.selectImageEngine(ProviderCatalog.NOVELAI_IMAGE) },
                    label = { Text(stringResource(R.string.setimg_engine_novelai)) },
                )
            }
        }
    }
    item(key = "image_engine_divider") {
        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
    }

    // ── 生图模型（ComfyUI）：媒体预设系统，区块内四页签（自动 / 连接 / 风格 / 测试）；
    //    激活预设带工作流时聊天界面才出现生图入口 ──
    item(key = "comfy_header") {
        SectionHeader(
            icon = Icons.Default.Palette,
            title = stringResource(R.string.setimg_comfy_header),
        )
    }
    item(key = "comfy_tabs") {
        TabRow(selectedTabIndex = comfyTab) {
            Tab(
                selected = comfyTab == 0,
                onClick = { onComfyTabChange(0) },
                text = { Text(stringResource(R.string.mediagen_tab_auto), maxLines = 1) },
            )
            Tab(
                selected = comfyTab == 1,
                onClick = { onComfyTabChange(1) },
                text = { Text(stringResource(R.string.mediagen_tab_connection), maxLines = 1) },
            )
            Tab(
                selected = comfyTab == 2,
                onClick = { onComfyTabChange(2) },
                text = { Text(stringResource(R.string.mediagen_tab_style), maxLines = 1) },
            )
            Tab(
                selected = comfyTab == 3,
                onClick = { onComfyTabChange(3) },
                text = { Text(stringResource(R.string.mediagen_tab_test), maxLines = 1) },
            )
        }
    }
    when (comfyTab) {
        0 -> mediaGenAutoItems(mediaGen)
        1 -> mediaGenConnectionItems(mediaGen, comfyAdapter, onNotify)
        2 -> mediaGenStyleItems(mediaGen)
        else -> mediaGenTestItems(mediaGen, viewModel)
    }

    item(key = "comfy_divider") {
        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
    }

    // ── NovelAI 生图（远程）：行为对齐酒馆 novel 源 ──
    item(key = "novelai_header") {
        SectionHeader(
            icon = Icons.Default.Cloud,
            title = stringResource(R.string.setimg_novelai_header),
        )
    }
    item(key = "novelai_source") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !state.novelAiSettings.useRelay,
                onClick = { viewModel.updateNovelAiSettings { it.copy(useRelay = false) } },
                label = { Text(stringResource(R.string.setimg_novelai_official)) })
            FilterChip(selected = state.novelAiSettings.useRelay,
                onClick = { viewModel.updateNovelAiSettings { it.copy(useRelay = true) } },
                label = { Text(stringResource(R.string.setimg_novelai_relay)) })
        }
    }
    if (state.novelAiSettings.useRelay) {
        item(key = "novelai_relay_url") {
            OutlinedTextField(
                value = state.novelAiSettings.relayBaseUrl,
                onValueChange = { value -> viewModel.updateNovelAiSettings { it.copy(relayBaseUrl = value) } },
                label = { Text(stringResource(R.string.setimg_novelai_relay_url)) },
                supportingText = { Text(stringResource(R.string.setimg_novelai_relay_help)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(), singleLine = true,
            )
        }
        item(key = "novelai_relay_paths") {
            var expanded by remember { mutableStateOf(false) }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { expanded = !expanded }) { Text(stringResource(R.string.setimg_novelai_relay_paths)) }
                if (expanded) {
                    OutlinedTextField(value = state.novelAiSettings.relayGeneratePath,
                        onValueChange = { value -> viewModel.updateNovelAiSettings { it.copy(relayGeneratePath = value) } },
                        label = { Text(stringResource(R.string.setimg_novelai_generate_path)) },
                        placeholder = { Text("/ai/generate-image") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(value = state.novelAiSettings.relayStatusPath,
                        onValueChange = { value -> viewModel.updateNovelAiSettings { it.copy(relayStatusPath = value) } },
                        label = { Text(stringResource(R.string.setimg_novelai_status_path)) },
                        placeholder = { Text("/user/subscription") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(value = state.novelAiSettings.relayUpscalePath,
                        onValueChange = { value -> viewModel.updateNovelAiSettings { it.copy(relayUpscalePath = value) } },
                        label = { Text(stringResource(R.string.setimg_novelai_upscale_path)) },
                        placeholder = { Text("/ai/upscale") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                }
            }
        }
    }
    item(key = "novelai_token") {
        OutlinedTextField(
            value = if (state.novelAiSettings.useRelay) state.novelAiRelayToken else state.novelAiToken,
            onValueChange = if (state.novelAiSettings.useRelay) viewModel::updateNovelAiRelayToken else viewModel::updateNovelAiToken,
            label = { Text(stringResource(if (state.novelAiSettings.useRelay) R.string.setimg_novelai_relay_key else R.string.setimg_novelai_token_label)) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            visualTransformation = if (novelAiTokenVisible) VisualTransformation.None
            else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(onClick = onToggleNovelAiTokenVisible) {
                    Icon(
                        if (novelAiTokenVisible) Icons.Default.VisibilityOff
                        else Icons.Default.Visibility,
                        contentDescription = null,
                    )
                }
            },
            supportingText = {
                Text(stringResource(if (state.novelAiSettings.useRelay) R.string.setimg_novelai_relay_key_help else R.string.setimg_novelai_token_help))
            },
        )
    }
    item(key = "novelai_model") {
        var novelModelMenu by remember { mutableStateOf(false) }
        val modelDisplay = NovelAiImageSettings.MODELS
            .firstOrNull { it.first == state.novelAiSettings.model }
            ?.second ?: state.novelAiSettings.model
        ExposedDropdownMenuBox(
            expanded = novelModelMenu,
            onExpandedChange = { novelModelMenu = it },
        ) {
            OutlinedTextField(
                value = modelDisplay,
                onValueChange = {},
                readOnly = true,
                label = { Text(stringResource(R.string.setimg_model_label)) },
                modifier = Modifier
                    .fillMaxWidth()
                    .menuAnchor(MenuAnchorType.PrimaryNotEditable),
                trailingIcon = {
                    ExposedDropdownMenuDefaults.TrailingIcon(expanded = novelModelMenu)
                },
            )
            ExposedDropdownMenu(
                expanded = novelModelMenu,
                onDismissRequest = { novelModelMenu = false },
            ) {
                NovelAiImageSettings.MODELS.forEach { (id, name) ->
                    DropdownMenuItem(
                        text = { Text(name) },
                        onClick = {
                            viewModel.updateNovelAiSettings { it.copy(model = id) }
                            novelModelMenu = false
                        },
                    )
                }
            }
        }
    }
    if (state.novelAiSettings.useRelay) {
        item(key = "novelai_relay_model") {
            OutlinedTextField(value = state.novelAiSettings.relayModel,
                onValueChange = { value -> viewModel.updateNovelAiSettings { it.copy(relayModel = value) } },
                label = { Text(stringResource(R.string.setimg_novelai_relay_model)) },
                supportingText = { Text(stringResource(R.string.setimg_novelai_relay_model_help)) },
                modifier = Modifier.fillMaxWidth(), singleLine = true)
        }
    }
    item(key = "novelai_params") {
        OutlinedButton(
            onClick = onOpenNovelAiParamsDialog,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.setimg_novelai_params_button))
        }
    }
    item(key = "novelai_actions") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = viewModel::testNovelAiImage,
                modifier = Modifier.weight(1f),
                enabled = !state.isTestingNovelAi,
            ) {
                if (state.isTestingNovelAi) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }
                Text(stringResource(if (state.isTestingNovelAi) R.string.setimg_testing
                    else if (state.novelAiSettings.useRelay) R.string.setimg_test_connection else R.string.setimg_test_token))
            }
            FilledTonalButton(
                onClick = viewModel::saveNovelAiImageConfig,
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.setimg_save))
            }
        }
    }
    if (state.novelAiStatus != null) {
        item(key = "novelai_status") {
            val status = state.novelAiStatus!!
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = if (status.available) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.errorContainer,
                ),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        text = if (state.novelAiSettings.useRelay) stringResource(R.string.setimg_test_connection)
                            else if (status.available) stringResource(R.string.setimg_token_ok) else stringResource(R.string.setimg_token_unavailable),
                        style = MaterialTheme.typography.titleSmall,
                        color = if (status.available) MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onErrorContainer,
                    )
                    Text(
                        text = status.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (status.available) MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }
        }
    }
    item(key = "novelai_divider") {
        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NovelAiImageParamsDialog(
    state: SettingsUiState,
    viewModel: SettingsViewModel,
    onDismiss: () -> Unit,
) {
    val settings = state.novelAiSettings
    var steps by remember { mutableStateOf(settings.steps.toString()) }
    var cfg by remember { mutableStateOf(settings.scale.toString()) }
    var width by remember { mutableStateOf(settings.width.toString()) }
    var height by remember { mutableStateOf(settings.height.toString()) }
    var sampler by remember { mutableStateOf(settings.sampler) }
    var samplerMenu by remember { mutableStateOf(false) }
    var scheduler by remember { mutableStateOf(settings.scheduler) }
    var schedulerMenu by remember { mutableStateOf(false) }
    var seed by remember { mutableStateOf(settings.seed.toString()) }
    var upscale by remember { mutableStateOf(settings.upscaleRatio.toString()) }
    var sm by remember { mutableStateOf(settings.sm) }
    var smDyn by remember { mutableStateOf(settings.smDyn) }
    var decrisper by remember { mutableStateOf(settings.decrisper) }
    var varietyBoost by remember { mutableStateOf(settings.varietyBoost) }
    var anlasGuard by remember { mutableStateOf(settings.anlasGuard) }
    var prefix by remember { mutableStateOf(settings.promptPrefix) }
    var negative by remember { mutableStateOf(settings.negativePrompt) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.setimg_novelai_params_dialog_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    stringResource(R.string.setimg_novelai_params_dialog_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = steps,
                        onValueChange = { steps = it },
                        label = { Text(stringResource(R.string.setimg_steps_label)) },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        supportingText = { Text(stringResource(R.string.setimg_novelai_steps_help)) },
                    )
                    OutlinedTextField(
                        value = cfg,
                        onValueChange = { cfg = it },
                        label = { Text("CFG") },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = width,
                        onValueChange = { width = it },
                        label = { Text(stringResource(R.string.setimg_width_label)) },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    OutlinedTextField(
                        value = height,
                        onValueChange = { height = it },
                        label = { Text(stringResource(R.string.setimg_height_label)) },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ExposedDropdownMenuBox(
                        expanded = samplerMenu,
                        onExpandedChange = { samplerMenu = it },
                        modifier = Modifier.weight(1f),
                    ) {
                        OutlinedTextField(
                            value = sampler,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text(stringResource(R.string.setimg_novelai_sampler_label)) },
                            modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable),
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = samplerMenu) },
                        )
                        ExposedDropdownMenu(
                            expanded = samplerMenu,
                            onDismissRequest = { samplerMenu = false },
                        ) {
                            NovelAiImageSettings.SAMPLERS.forEach { name ->
                                DropdownMenuItem(
                                    text = { Text(name) },
                                    onClick = {
                                        sampler = name
                                        samplerMenu = false
                                    },
                                )
                            }
                        }
                    }
                    ExposedDropdownMenuBox(
                        expanded = schedulerMenu,
                        onExpandedChange = { schedulerMenu = it },
                        modifier = Modifier.weight(1f),
                    ) {
                        OutlinedTextField(
                            value = scheduler,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text(stringResource(R.string.setimg_novelai_scheduler_label)) },
                            modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable),
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = schedulerMenu) },
                        )
                        ExposedDropdownMenu(
                            expanded = schedulerMenu,
                            onDismissRequest = { schedulerMenu = false },
                        ) {
                            NovelAiImageSettings.SCHEDULERS.forEach { name ->
                                DropdownMenuItem(
                                    text = { Text(name) },
                                    onClick = {
                                        scheduler = name
                                        schedulerMenu = false
                                    },
                                )
                            }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = seed,
                        onValueChange = { seed = it },
                        label = { Text(stringResource(R.string.setimg_seed_label)) },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        supportingText = { Text(stringResource(R.string.setimg_seed_help)) },
                    )
                    OutlinedTextField(
                        value = upscale,
                        onValueChange = { upscale = it },
                        label = { Text(stringResource(R.string.setimg_upscale_label)) },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        supportingText = { Text(stringResource(R.string.setimg_upscale_help)) },
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.setimg_smea_label), modifier = Modifier.weight(1f))
                        Switch(checked = sm, onCheckedChange = { sm = it })
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.setimg_smea_dyn_label), modifier = Modifier.weight(1f))
                        Switch(checked = smDyn, onCheckedChange = { smDyn = it })
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.setimg_decrisper_label), modifier = Modifier.weight(1f))
                        Switch(checked = decrisper, onCheckedChange = { decrisper = it })
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.setimg_variety_label), modifier = Modifier.weight(1f))
                        Switch(checked = varietyBoost, onCheckedChange = { varietyBoost = it })
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.setimg_anlas_guard_label), modifier = Modifier.weight(1f))
                        Switch(checked = anlasGuard, onCheckedChange = { anlasGuard = it })
                    }
                }
                OutlinedTextField(
                    value = prefix,
                    onValueChange = { prefix = it },
                    label = { Text(stringResource(R.string.setimg_prefix_label)) },
                    modifier = Modifier.fillMaxWidth(),
                    supportingText = { Text(stringResource(R.string.setimg_prefix_help)) },
                )
                OutlinedTextField(
                    value = negative,
                    onValueChange = { negative = it },
                    label = { Text(stringResource(R.string.setimg_negative_label)) },
                    modifier = Modifier.fillMaxWidth(),
                    supportingText = { Text(stringResource(R.string.setimg_novelai_negative_help)) },
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    viewModel.updateNovelAiSettings { current ->
                        current.copy(
                            steps = steps.trim().toIntOrNull() ?: current.steps,
                            scale = cfg.trim().toDoubleOrNull() ?: current.scale,
                            width = width.trim().toIntOrNull() ?: current.width,
                            height = height.trim().toIntOrNull() ?: current.height,
                            sampler = sampler.trim().ifBlank { current.sampler },
                            scheduler = scheduler.trim().ifBlank { current.scheduler },
                            seed = seed.trim().toLongOrNull() ?: -1L,
                            upscaleRatio = upscale.trim().toDoubleOrNull() ?: current.upscaleRatio,
                            sm = sm,
                            smDyn = smDyn,
                            decrisper = decrisper,
                            varietyBoost = varietyBoost,
                            anlasGuard = anlasGuard,
                            promptPrefix = prefix,
                            negativePrompt = negative,
                        )
                    }
                    onDismiss()
                },
            ) {
                Text(stringResource(R.string.setimg_ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.setimg_cancel))
            }
        },
    )
}
