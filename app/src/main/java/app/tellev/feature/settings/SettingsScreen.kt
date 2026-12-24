package app.tellev.feature.settings

import app.tellev.core.plugin.builtin.LibraryChoices
import app.tellev.feature.plugins.visibleTo
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import app.tellev.feature.plugins.Chips
import app.tellev.feature.plugins.rememberPluginSlots
import app.tellev.core.plugin.PluginPlatformConstants.Slots
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.tellev.R
import app.tellev.LocalTellevGraph
import app.tellev.core.guide.GuideKind
import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.model.GenerationPreset
import app.tellev.core.model.Persona
import app.tellev.core.model.PresetCategory
import app.tellev.core.provider.ComfyUiAdapter
import app.tellev.core.provider.ProviderCatalog
import app.tellev.feature.update.UpdateViewModel
import app.tellev.util.UriUtils
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.FilterChip
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsScreen(
    viewModel: SettingsViewModel,
    updateViewModel: UpdateViewModel,
    onOpenProviderSettings: () -> Unit,
    providerDetailsOnly: Boolean = false,
    onOpenImageGenSettings: () -> Unit = {},
    imageGenDetailsOnly: Boolean = false,
    onOpenTtsSettings: () -> Unit = {},
    ttsDetailsOnly: Boolean = false,
    presetFocusRequest: Int = 0,
    onOpenGuide: (GuideKind) -> Unit = {},
    onBack: () -> Unit = {},
    onManagePlugins: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val access = viewModel.access
    val state by viewModel.uiState.collectAsState()
    if (providerDetailsOnly && !(access.providers && access.network) ||
        imageGenDetailsOnly && !access.media || ttsDetailsOnly && !access.tts
    ) {
        androidx.compose.foundation.layout.Box(
            Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center,
        ) {
            TextButton(onClick = onManagePlugins) { Text(stringResource(R.string.plugins_manage_modules)) }
        }
        return
    }
    val updateState by updateViewModel.uiState.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var settingsSection by rememberSaveable { mutableIntStateOf(0) }
    val visiblePresets = if (settingsSection == 0 && access.presets &&
        !providerDetailsOnly && !imageGenDetailsOnly && !ttsDetailsOnly
    ) LibraryChoices.presets.visibleTo(access.actor, state.presets, access.ancestors) else emptyList()
    val context = LocalContext.current
    val versionUnknown = stringResource(R.string.setscreen_version_unknown)
    val versionName = remember(context, versionUnknown) {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: versionUnknown
    }
    var editingPreset by remember { mutableStateOf<GenerationPreset?>(null) }
    var selectedPresetCategory by remember { mutableStateOf(PresetCategory.OpenAi) }

    var showPresetDialog by remember { mutableStateOf(false) }
    var showAddSecretDialog by remember { mutableStateOf(false) }
    var showPersonaDialog by remember { mutableStateOf(false) }
    var editingPersona by remember { mutableStateOf<Persona?>(null) }
    var showExportDialog by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var apiKeyVisible by remember { mutableStateOf(false) }
    var pendingPresetImportUri by remember { mutableStateOf<Uri?>(null) }
    var pendingPresetExport by remember { mutableStateOf<GenerationPreset?>(null) }
    var showAdvancedDialog by remember { mutableStateOf(false) }
    var showNovelAiParamsDialog by remember { mutableStateOf(false) }
    var novelAiTokenVisible by remember { mutableStateOf(false) }
    var pendingDeleteConfigId by remember { mutableStateOf<String?>(null) }

    // Media-backed ComfyUI section state (imageGenDetailsOnly): edits live above the inner
    // tab switcher and auto-save 600 ms after the last change (debounced).
    val graph = LocalTellevGraph.current
    val appearance = state.copy(
        interfaceStyle = graph.interfaceStyleFlow.collectAsState().value,
        themeMode = graph.themeModeFlow.collectAsState().value,
        themeAccent = graph.themeAccentFlow.collectAsState().value,
        chatBubbleAlpha = graph.chatBubbleAlphaFlow.collectAsState().value,
        chatFontSizeSp = graph.chatFontSizeSpFlow.collectAsState().value,
        chatImmersive = graph.chatImmersiveFlow.collectAsState().value,
    )
    val mediaGen = remember {
        MediaGenEditState(graph.sharedMediaSettingsStore, viewModel.mediaDirectory) {
            // 设置页保存即广播：聊天侧收集后补扫最新楼层，错误模式下 finalized 的楼层自愈。
            graph.mediaSettingsChanges.emit(it)
            graph.pluginHub.postConfigChange(SettingsPlugin.ID, "media")
        }
    }
    val comfyAdapter = remember {
        (graph.providerRegistry.find(ProviderCatalog.COMFYUI) as? ComfyUiAdapter)
            ?: ComfyUiAdapter()
    }
    var comfyTab by rememberSaveable { mutableIntStateOf(0) }
    if (imageGenDetailsOnly) {
        LaunchedEffect(Unit) {
            try {
                mediaGen.load()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                snackbarHostState.showSnackbar(context.getString(R.string.provctl_load_failed, "ComfyUI"))
            }
        }
        LaunchedEffect(mediaGen) {
            graph.mediaSettingsChanges.collect { mediaGen.refresh(it) }
        }
        LaunchedEffect(mediaGen.settings) {
            if (mediaGen.settings != null) {
                kotlinx.coroutines.delay(600)
                try {
                    mediaGen.save()
                    snackbarHostState.showSnackbar(context.getString(R.string.setimg_media_saved))
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    snackbarHostState.showSnackbar(context.getString(R.string.provctl_save_failed, "ComfyUI"))
                }
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        uri?.let {
            viewModel.importBackup(context, it)
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri: Uri? ->
        uri?.let {
            viewModel.exportBackup(context, it)
        }
    }

    val presetImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        uri?.let { pendingPresetImportUri = it }
    }

    val presetExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri: Uri? ->
        val preset = pendingPresetExport
        pendingPresetExport = null
        if (uri != null && preset != null) viewModel.exportPreset(context, uri, preset)
    }

    LaunchedEffect(state.selectedProviderId) {
        selectedPresetCategory = when (state.selectedProviderId) {
            "textgen-webui", "ollama", "llama-cpp" -> PresetCategory.TextGen
            "kobold", "koboldcpp", "horde" -> PresetCategory.Kobold
            "novelai" -> PresetCategory.NovelAi
            else -> PresetCategory.OpenAi
        }
    }

    LaunchedEffect(state.error) {
        state.error?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearError()
        }
    }

    LaunchedEffect(state.info) {
        state.info?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearInfo()
        }
    }

    LaunchedEffect(presetFocusRequest, state.isLoading, providerDetailsOnly) {
        if (access.presets && presetFocusRequest > 0 && !state.isLoading && !providerDetailsOnly &&
            !imageGenDetailsOnly && !ttsDetailsOnly
        ) {
            settingsSection = 0
            // Provider card/divider, image card/divider, TTS card/divider, wechat card/divider.
            listState.animateScrollToItem(7)
        }
    }

    // Entry-card summary reflects the media preset store; re-read when returning from
    // the image-gen details page after edits.
    if (!providerDetailsOnly && !imageGenDetailsOnly && !ttsDetailsOnly) {
        LaunchedEffect(Unit) { viewModel.refreshMediaConfigured() }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        when {
                            providerDetailsOnly -> stringResource(R.string.setscreen_title_provider)
                            imageGenDetailsOnly -> stringResource(R.string.setscreen_title_imagegen)
                            ttsDetailsOnly -> stringResource(R.string.setscreen_title_tts)
                            else -> stringResource(R.string.setscreen_title_settings)
                        },
                    )
                },
                navigationIcon = {
                    if (providerDetailsOnly || imageGenDetailsOnly || ttsDetailsOnly) {
                        IconButton(onClick = onBack) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.setscreen_back_cd),
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
        modifier = modifier,
    ) { padding ->
        if (state.isLoading && state.providers.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
        } else {
            Column(Modifier.fillMaxSize().padding(padding)) {
            if (!providerDetailsOnly && !imageGenDetailsOnly && !ttsDetailsOnly) {
                rememberPluginSlots().Chips(Slots.APP_SETTINGS)
                val categories = listOf(R.string.ui_settings_models, R.string.ui_settings_identity,
                    R.string.ui_settings_appearance, R.string.ui_settings_data)
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    categories.forEachIndexed { index, label ->
                        FilterChip(
                            selected = settingsSection == index,
                            onClick = { settingsSection = index; scope.launch { listState.scrollToItem(0) } },
                            label = { Text(stringResource(label)) },
                        )
                    }
                }
            }
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                contentPadding = PaddingValues(16.dp),
            ) {
                if (ttsDetailsOnly) {
                    ttsDetailsItems(
                        runtime = graph.ttsRuntime,
                        caller = app.tellev.core.plugin.PluginCallContext(
                            access.actor, "audio.tts", callerChain = access.ancestors,
                        ),
                        player = graph.ttsPlayer,
                        onNotify = { scope.launch { snackbarHostState.showSnackbar(it) } },
                    )
                } else if (imageGenDetailsOnly) {
                    imageGenDetailsItems(
                        state = state,
                        viewModel = viewModel,
                        mediaGen = mediaGen,
                        comfyAdapter = comfyAdapter,
                        comfyTab = comfyTab,
                        onComfyTabChange = { comfyTab = it },
                        onOpenNovelAiParamsDialog = { showNovelAiParamsDialog = true },
                        novelAiTokenVisible = novelAiTokenVisible,
                        onToggleNovelAiTokenVisible = { novelAiTokenVisible = !novelAiTokenVisible },
                        onNotify = { scope.launch { snackbarHostState.showSnackbar(it) } },
                    )
                } else if (providerDetailsOnly) {
                    providerDetailsItems(
                        state = state,
                        viewModel = viewModel,
                        apiKeyVisible = apiKeyVisible,
                        onToggleApiKeyVisible = { apiKeyVisible = !apiKeyVisible },
                        onOpenAdvancedDialog = { showAdvancedDialog = true },
                        onDeleteCustomConfigClick = { pendingDeleteConfigId = it },
                    )
                } else {
                    val missing = when (settingsSection) {
                        0 -> !access.providers || !access.media || !access.tts || !access.presets || !access.secrets || !access.preferences
                        1 -> !access.personas
                        2 -> !access.appearance || !access.preferences
                        else -> !access.backup || !access.network
                    }
                    if (missing) item {
                        Column {
                            Text(
                                stringResource(R.string.plugins_section_permissions, access.actor),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(onClick = onManagePlugins) { Text(stringResource(R.string.plugins_manage_modules)) }
                        }
                    }
                    if (settingsSection == 0) {
                    if (access.providers) item(key = "provider_quick_switch") {
                        ProviderQuickSwitchCard(
                            state = state,
                            onSelect = viewModel::activateProvider,
                            onManage = onOpenProviderSettings,
                        )
                    }

                    if (access.providers) item(key = "provider_quick_divider") {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    }

                    if (access.media) item(key = "imagegen_entry") {
                        ImageGenEntryCard(
                            state = state,
                            mediaConfigured = state.mediaConfigured,
                            onClick = onOpenImageGenSettings,
                        )
                    }

                    if (access.media) item(key = "imagegen_entry_divider") {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    }

                    if (access.tts) item(key = "tts_entry") {
                        val ttsSettings by graph.ttsRuntime.settings.collectAsState()
                        TtsEntryCard(settings = ttsSettings, onClick = onOpenTtsSettings)
                    }

                    if (access.tts) item(key = "tts_entry_divider") {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    }

                    if (access.preferences) item(key = "wechat_switch") {
                        val wechatEnabled by graph.wechatEnabledFlow.collectAsState()
                        WechatSwitchCard(enabled = wechatEnabled, onToggle = { if (access.preferences) graph.setWechatEnabled(it) })
                    }

                    if (access.preferences) item(key = "wechat_switch_divider") {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    }

                    if (access.presets) presetSectionItems(
                        state = state.copy(presets = visiblePresets),
                        selectedPresetCategory = selectedPresetCategory,
                        onSelectCategory = { selectedPresetCategory = it },
                        onImportClick = { if (access.files) presetImportLauncher.launch("*/*") else onManagePlugins() },
                        onCreateClick = { showPresetDialog = true },
                        onSelectPreset = { viewModel.selectPreset(it) },
                        onExportPreset = {
                            if (access.files) {
                                pendingPresetExport = it
                                presetExportLauncher.launch("${it.id}.json")
                            } else onManagePlugins()
                        },
                        onDeletePreset = { viewModel.deletePreset(it.id, it.providerType) },
                        onEditPreset = { editingPreset = it },
                    )
                    if (access.secrets) secretSectionItems(
                        state = state,
                        onAddSecret = { showAddSecretDialog = true },
                        onDeleteSecret = { viewModel.deleteSecret(it) },
                    )
                    }

                    if (settingsSection == 1) {
                    if (access.personas) personaSectionItems(
                        state = state,
                        onAddPersona = {
                            editingPersona = null
                            showPersonaDialog = true
                        },
                        onEditPersona = {
                            editingPersona = it
                            showPersonaDialog = true
                        },
                        onDeletePersona = { viewModel.deletePersona(it) },
                    )
                    }

                    if (settingsSection == 2) {
                    if (access.appearance) appearanceSectionItems(
                        state = appearance,
                        onSetThemeMode = viewModel::setThemeMode,
                        onSetThemeAccent = viewModel::setThemeAccent,
                        onSetChatBubbleAlpha = viewModel::setChatBubbleAlpha,
                        onSetChatFontSizeSp = viewModel::setChatFontSizeSp,
                        onSetChatImmersive = viewModel::setChatImmersive,
                        onSetInterfaceStyle = viewModel::setInterfaceStyle,
                    )

                    if (access.preferences) languageSectionItems(
                        state = state,
                        onSetLanguage = { tag ->
                            viewModel.setLanguage(tag)
                            (context as? android.app.Activity)?.recreate()
                        },
                    )
                    }

                    if (settingsSection == 3) {
                    if (access.backup) backupSectionItems(
                        onExportClick = { showExportDialog = true },
                        onImportClick = { showImportDialog = true },
                    )

                    if (access.network) aboutSectionItems(
                        versionName = versionName,
                        updateState = updateState,
                        updateViewModel = updateViewModel,
                        onOpenGuide = onOpenGuide,
                    )
                    }
                }
            }
            }
        }
    }

    // Preset creation dialog
    if (!providerDetailsOnly && showPresetDialog) {
        PresetCreationDialog(
            providers = state.providers.map { it.id to it.displayName },
            onDismiss = { showPresetDialog = false },
            onSave = { preset ->
                viewModel.savePreset(preset)
                showPresetDialog = false
            },
        )
    }

    if (!providerDetailsOnly) editingPreset?.let { preset ->
        PresetEditDialog(
            preset = preset,
            onDismiss = { editingPreset = null },
            onSave = {
                viewModel.savePreset(it)
                editingPreset = null
            },
            onSaveAs = { changed, name ->
                viewModel.copyPreset(changed, name)
                editingPreset = null
            },
            onRename = { changed, name ->
                viewModel.renamePreset(changed, name)
                editingPreset = null
            },
        )
    }

    if (!providerDetailsOnly) pendingPresetImportUri?.let { uri ->
        val fileName = remember(uri) { UriUtils.resolveDisplayName(context, uri) }
            ?: uri.lastPathSegment
            ?: "preset.json"
        PresetImportCategoryDialog(
            fileName = fileName,
            initialCategory = when (selectedPresetCategory) {
                PresetCategory.OpenAi -> "openai"
                PresetCategory.TextGen -> "textgen"
                PresetCategory.Kobold -> "kobold"
                PresetCategory.NovelAi -> "novelai"
            },
            onDismiss = { pendingPresetImportUri = null },
            onConfirm = { category ->
                viewModel.importPreset(context, uri, category)
                pendingPresetImportUri = null
            },
        )
    }

    if (!providerDetailsOnly && showAddSecretDialog) {
        AddSecretDialog(
            onDismiss = { showAddSecretDialog = false },
            onSave = { key, value ->
                viewModel.addSecret(key, value)
                showAddSecretDialog = false
            },
        )
    }

    if (!providerDetailsOnly && showPersonaDialog) {
        PersonaEditDialog(
            existing = editingPersona,
            onDismiss = {
                showPersonaDialog = false
                editingPersona = null
            },
            onSave = { name, description ->
                val editing = editingPersona
                if (editing == null) {
                    viewModel.addPersona(name, description)
                } else {
                    viewModel.updatePersona(editing.id, name, description)
                }
                showPersonaDialog = false
                editingPersona = null
            },
        )
    }

    if (!providerDetailsOnly && showExportDialog) {
        BackupExportDialog(
            onDismiss = { showExportDialog = false },
            onConfirm = {
                exportLauncher.launch("tellev-backup-${System.currentTimeMillis()}.zip")
                showExportDialog = false
            },
        )
    }

    if (!providerDetailsOnly && showImportDialog) {
        BackupImportDialog(
            onDismiss = { showImportDialog = false },
            onConfirm = {
                importLauncher.launch("application/zip")
                showImportDialog = false
            },
        )
    }

    if (showAdvancedDialog) {
        CompatibilityAdvancedDialog(
            state = state,
            viewModel = viewModel,
            onDismiss = { showAdvancedDialog = false },
        )
    }

    if (showNovelAiParamsDialog) {
        NovelAiImageParamsDialog(
            state = state,
            viewModel = viewModel,
            onDismiss = { showNovelAiParamsDialog = false },
        )
    }

    pendingDeleteConfigId?.let { configId ->
        val configName = state.customConfigs.firstOrNull { it.id == configId }?.name
            ?: stringResource(R.string.setscreen_this_config)
        AlertDialog(
            onDismissRequest = { pendingDeleteConfigId = null },
            title = { Text(stringResource(R.string.setscreen_delete_config_title)) },
            text = { Text(stringResource(R.string.setscreen_delete_config_message, configName)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteCustomConfig(configId)
                        pendingDeleteConfigId = null
                    },
                ) {
                    Text(stringResource(R.string.setscreen_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteConfigId = null }) {
                    Text(stringResource(R.string.setscreen_cancel))
                }
            },
        )
    }
}
