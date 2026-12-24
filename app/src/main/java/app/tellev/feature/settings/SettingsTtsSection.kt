package app.tellev.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import app.tellev.R
import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.tts.TTS_PROVIDER_LOCAL
import app.tellev.core.tts.TTS_PROVIDER_VOXCPM2
import app.tellev.core.tts.TtsAudioPlayer
import app.tellev.core.tts.TtsConnectResult
import app.tellev.core.tts.TtsPersistence
import app.tellev.core.tts.TtsPlayPhase
import app.tellev.core.tts.TtsRuntime
import app.tellev.core.tts.TtsSettings
import app.tellev.core.tts.loadTtsInstallPrompt
import app.tellev.core.tts.ttsVoiceLabel
import app.tellev.feature.tts.TtsEmotionSlider
import app.tellev.feature.tts.TtsVoiceTreeMenu
import app.tellev.feature.tts.TtsVoxCpm2Sliders
import app.tellev.feature.tts.TtsWaveBars
import app.tellev.feature.tts.ttsErrorMessage
import kotlinx.coroutines.launch

/** 主设置页 TTS 入口卡片的摘要行：开关与连接状态。 */
internal fun ttsEntrySummary(settings: TtsSettings): String = when {
    !settings.enabled -> UiStrings.get(S.tts_entry_summary_off)
    !settings.isConnected() -> UiStrings.get(S.tts_entry_summary_disconnected)
    else -> UiStrings.get(S.tts_entry_summary_connected, settings.conn().voices.size)
}

@Composable
internal fun TtsEntryCard(
    settings: TtsSettings,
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
                Icons.Default.RecordVoiceOver,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(stringResource(R.string.tts_entry_title), style = MaterialTheme.typography.titleMedium)
                Text(
                    ttsEntrySummary(settings),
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

internal fun LazyListScope.ttsDetailsItems(
    runtime: TtsRuntime,
    caller: app.tellev.core.plugin.PluginCallContext,
    player: TtsAudioPlayer,
    onNotify: (String) -> Unit,
) {
    item(key = "tts_content") {
        TtsDetailsContent(runtime = runtime, caller = caller, player = player, onNotify = onNotify)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TtsDetailsContent(
    runtime: TtsRuntime,
    caller: app.tellev.core.plugin.PluginCallContext,
    player: TtsAudioPlayer,
    onNotify: (String) -> Unit,
) {
    val settings by runtime.settings.collectAsState()
    val playback by player.state.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val persistence by runtime.persistence.collectAsState()
    if (persistence == TtsPersistence.LOADING) {
        CircularProgressIndicator()
        return
    }
    if (persistence != TtsPersistence.READY) {
        val readError = persistence == TtsPersistence.READ_ERROR
        Text(
            stringResource(if (readError) R.string.tts_settings_read_error else R.string.tts_settings_save_error),
            color = MaterialTheme.colorScheme.error,
        )
        FilledTonalButton(onClick = runtime::retrySettings) { Text(stringResource(R.string.tts_retry)) }
        if (readError) return
    }
    val conn = settings.conn()
    var connecting by remember(settings.provider, conn.baseUrl, conn.apiKey) { mutableStateOf(false) }
    var connectOk by remember(settings.provider, conn.baseUrl, conn.apiKey) { mutableStateOf<Boolean?>(null) }
    var connectMessage by remember(settings.provider, conn.baseUrl, conn.apiKey) { mutableStateOf<String?>(null) }
    var apiKeyVisible by remember(settings.provider, conn.baseUrl, conn.apiKey) { mutableStateOf(false) }
    var voiceMenu by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // ── 总开关 ──
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
            ),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Default.RecordVoiceOver,
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(stringResource(R.string.tts_switch_title), style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(R.string.tts_switch_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Switch(
                    checked = settings.enabled,
                    onCheckedChange = { value -> runtime.update { it.copy(enabled = value) } },
                )
            }
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

        // ── 服务商（本地 IndexTTS / VoxCPM2；各自保存服务端与音色） ──
        SectionHeader(
            icon = Icons.Default.Cloud,
            title = stringResource(R.string.tts_provider_header),
        )
        // 三个 chip 放不下一行时整个 chip 换行（FlowRow），chip 内文字不折行——
        // 之前用 Row 平分宽度，「其他（暂未开放）」被挤成一字一行。
        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
        androidx.compose.foundation.layout.FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FilterChip(
                selected = settings.provider == TTS_PROVIDER_LOCAL,
                onClick = { runtime.update { it.copy(provider = TTS_PROVIDER_LOCAL) } },
                label = { Text(stringResource(R.string.tts_provider_local), maxLines = 1) },
            )
            FilterChip(
                selected = settings.provider == TTS_PROVIDER_VOXCPM2,
                onClick = { runtime.update { it.copy(provider = TTS_PROVIDER_VOXCPM2) } },
                label = { Text(stringResource(R.string.tts_provider_voxcpm2), maxLines = 1) },
            )
            FilterChip(
                selected = false,
                onClick = {},
                enabled = false,
                label = { Text(stringResource(R.string.tts_provider_soon), maxLines = 1) },
            )
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

        // ── 服务端地址 / 可选 API Key / 连接（随所选 provider 各自保存） ──
        SectionHeader(
            icon = Icons.Default.Dns,
            title = stringResource(R.string.tts_server_header),
        )
        OutlinedTextField(
            value = conn.baseUrl,
            onValueChange = { value -> runtime.update { it.withConn { c -> c.copy(baseUrl = value) } } },
            label = { Text(stringResource(R.string.tts_server_url_label)) },
            placeholder = { Text(stringResource(R.string.tts_server_url_placeholder)) },
            supportingText = { Text(stringResource(R.string.tts_server_url_help)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
        )
        OutlinedTextField(
            value = conn.apiKey,
            onValueChange = { value -> runtime.update { it.withConn { c -> c.copy(apiKey = value) } } },
            label = { Text(stringResource(R.string.tts_api_key_label)) },
            supportingText = { Text(stringResource(R.string.tts_api_key_help)) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            visualTransformation = if (apiKeyVisible) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(onClick = { apiKeyVisible = !apiKeyVisible }) {
                    Icon(
                        if (apiKeyVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                        contentDescription = null,
                    )
                }
            },
        )
        FilledTonalButton(
            onClick = {
                scope.launch {
                    connecting = true
                    connectOk = null
                    connectMessage = null
                    when (val result = runtime.connect(caller)) {
                        is TtsConnectResult.Success -> {
                            connectOk = true
                            connectMessage = if (result.voices.isEmpty()) {
                                context.getString(R.string.tts_connect_empty)
                            } else {
                                context.getString(R.string.tts_connect_success, result.voices.size)
                            }
                        }
                        is TtsConnectResult.Failure -> {
                            connectOk = false
                            connectMessage = ttsErrorMessage(context, result.error)
                        }
                    }
                    connecting = false
                }
            },
            enabled = !connecting,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (connecting) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(modifier = Modifier.width(8.dp))
            }
            Text(stringResource(if (connecting) R.string.tts_connecting else R.string.tts_connect_button))
        }
        connectMessage?.let { message ->
            val ok = connectOk == true
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = if (ok) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.errorContainer,
                ),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        text = stringResource(if (ok) R.string.tts_connect_ok_title else R.string.tts_connect_failed_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = if (ok) MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onErrorContainer,
                    )
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (ok) MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

        // ── 情绪强度：五档离散滑块（仅 IndexTTS；VoxCPM2 用括号指令控制语气，没有这一项） ──
        if (settings.supportsEmotion()) {
            SectionHeader(
                icon = Icons.Default.GraphicEq,
                title = stringResource(R.string.tts_emotion_header),
            )
            Text(
                stringResource(R.string.tts_emotion_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TtsEmotionSlider(
                emotion = settings.emotion,
                onEmotionChange = { next -> runtime.update { it.copy(emotion = next) } },
                activeColor = MaterialTheme.colorScheme.primary,
                inactiveColor = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
        }

        // ── VoxCPM2 专属参数：风格贴合强度（cfg_value）+ 合成精细度（inference_timesteps） ──
        if (settings.supportsVoxCpm2Params()) {
            SectionHeader(
                icon = Icons.Default.GraphicEq,
                title = stringResource(R.string.tts_voxcpm2_params_header),
            )
            Text(
                stringResource(R.string.tts_cfg_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                stringResource(R.string.tts_timesteps_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TtsVoxCpm2Sliders(
                cfgValue = settings.cfgValue,
                timesteps = settings.inferenceTimesteps,
                onCfgChange = { next -> runtime.update { it.copy(cfgValue = next) } },
                onTimestepsChange = { next -> runtime.update { it.copy(inferenceTimesteps = next) } },
                activeColor = MaterialTheme.colorScheme.primary,
                inactiveColor = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
        }

        // ── 试听：选音色 + 文本 + 试听（转圈后自动播放） ──
        SectionHeader(
            icon = Icons.AutoMirrored.Filled.VolumeUp,
            title = stringResource(R.string.tts_preview_header),
        )
        val voices = conn.voices
        val selectedVoice = conn.previewVoice.takeIf { it in voices } ?: voices.firstOrNull().orEmpty()
        val density = LocalDensity.current
        var voiceAnchorPx by remember { mutableIntStateOf(0) }
        ExposedDropdownMenuBox(
            expanded = voiceMenu,
            onExpandedChange = { if (voices.isNotEmpty()) voiceMenu = it },
        ) {
            OutlinedTextField(
                value = if (selectedVoice.isBlank()) {
                    stringResource(R.string.tts_preview_voice_empty)
                } else {
                    ttsVoiceLabel(selectedVoice)
                },
                onValueChange = {},
                readOnly = true,
                enabled = voices.isNotEmpty(),
                label = { Text(stringResource(R.string.tts_preview_voice_label)) },
                supportingText = if (voices.isNotEmpty()) {
                    { Text(stringResource(R.string.tts_voices_count, voices.size)) }
                } else {
                    null
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = voices.isNotEmpty()),
                trailingIcon = {
                    ExposedDropdownMenuDefaults.TrailingIcon(expanded = voiceMenu)
                },
            )
            // 目录树弹层：替换 M3 的平铺下拉（多级音色名拼一行被截断，层级也看不出来）。
            if (voiceMenu && voices.isNotEmpty()) {
                TtsVoiceTreeMenu(
                    voices = voices,
                    selected = selectedVoice,
                    anchorWidth = with(density) { voiceAnchorPx.toDp() },
                    onDismiss = { voiceMenu = false },
                    onSelect = { voice ->
                        runtime.update { it.withConn { c -> c.copy(previewVoice = voice) } }
                        voiceMenu = false
                    },
                    favorites = settings.favoriteVoices,
                    onToggleFavorite = { runtime.toggleFavoriteVoice(it) },
                    bg = MaterialTheme.colorScheme.surfaceContainerHigh,
                    fg0 = MaterialTheme.colorScheme.onSurface,
                    fg2 = MaterialTheme.colorScheme.onSurfaceVariant,
                    line = MaterialTheme.colorScheme.outlineVariant,
                    accent = MaterialTheme.colorScheme.primary,
                )
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .onSizeChanged { voiceAnchorPx = it.width },
            )
        }
        val defaultPreviewText = stringResource(R.string.tts_preview_default_text)
        val previewText = settings.previewText.ifBlank { defaultPreviewText }
        OutlinedTextField(
            value = previewText,
            onValueChange = { value -> runtime.update { it.copy(previewText = value) } },
            label = { Text(stringResource(R.string.tts_preview_text_label)) },
            modifier = Modifier.fillMaxWidth(),
            minLines = 2,
            maxLines = 4,
        )
        val previewKey = "tts-settings-preview"
        val synthesizing = playback.key == previewKey && playback.phase == TtsPlayPhase.SYNTHESIZING
        val playing = playback.key == previewKey && playback.phase == TtsPlayPhase.PLAYING
        FilledTonalButton(
            onClick = {
                when {
                    !settings.isReady() -> onNotify(context.getString(R.string.tts_error_not_connected))
                    selectedVoice.isBlank() -> onNotify(context.getString(R.string.tts_preview_need_voice))
                    previewText.isBlank() -> onNotify(context.getString(R.string.tts_preview_need_text))
                    else -> {
                        val voice = selectedVoice
                        val text = previewText
                        player.play(
                            key = previewKey,
                            synthesize = { runtime.synthesize(voice, text, context = caller) },
                            onError = { error ->
                                onNotify(ttsErrorMessage(context, error))
                            },
                        )
                    }
                }
            },
            enabled = !synthesizing,
            modifier = Modifier.fillMaxWidth(),
        ) {
            when {
                synthesizing -> {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.tts_preview_synthesizing))
                }
                playing -> {
                    TtsWaveBars(
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.tts_preview_playing))
                }
                else -> {
                    Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.tts_preview_button))
                }
            }
        }

        // ── 部署本机服务：放页尾，常用配置在上、安装提示词垫底 ──
        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
        TtsInstallPromptCard(provider = settings.provider, onNotify = onNotify)
    }
}

/**
 * 本地部署安装提示词卡片：说明 + 一键复制，内容随所选服务商切换。
 * 合并了「从零安装引擎 + OpenAI 兼容服务」的提示词原文很长，不在手机上展开，只给复制按钮。
 */
@Composable
private fun TtsInstallPromptCard(
    provider: String,
    onNotify: (String) -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val providerLabel = stringResource(
        if (provider == TTS_PROVIDER_VOXCPM2) R.string.tts_provider_voxcpm2 else R.string.tts_provider_local,
    )
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        ),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.Cloud,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    stringResource(R.string.tts_install_header, providerLabel),
                    style = MaterialTheme.typography.titleSmall,
                )
            }
            Text(
                stringResource(R.string.tts_install_desc, providerLabel),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                stringResource(R.string.tts_install_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FilledTonalButton(
                onClick = {
                    runCatching { loadTtsInstallPrompt(context, provider) }
                        .onSuccess { prompt ->
                            clipboard.setText(AnnotatedString(prompt))
                            onNotify(context.getString(R.string.tts_install_copied))
                        }
                        .onFailure {
                            onNotify(context.getString(R.string.tts_install_copy_failed))
                        }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.tts_install_copy))
            }
        }
    }
}