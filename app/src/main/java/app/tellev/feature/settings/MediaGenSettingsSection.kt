@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.tellev.feature.settings

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.HelpOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.PopupProperties
import app.tellev.R
import app.tellev.core.i18n.S
import app.tellev.core.i18n.UiStrings
import app.tellev.core.media.ComfyWorkflowSurgery
import app.tellev.core.media.MEDIA_TYPE_IMAGE
import app.tellev.core.media.MEDIA_TYPE_VIDEO
import app.tellev.core.media.MediaBeautyPack
import app.tellev.core.media.MediaGenPreset
import app.tellev.core.media.MediaGenSettings
import app.tellev.core.media.MediaGenSettingsStore
import app.tellev.core.media.MediaGenStatus
import app.tellev.core.media.PromptStyleEntry
import app.tellev.core.media.duplicated
import app.tellev.core.media.withActivePresetRenamed
import app.tellev.core.media.withNewPreset
import app.tellev.core.media.withoutPreset
import app.tellev.core.media.withStyleAdded
import app.tellev.core.media.withStyleDuplicated
import app.tellev.core.media.withStyleRemoved
import app.tellev.core.provider.ComfyConnectionLists
import app.tellev.core.provider.ComfyUiAdapter
import app.tellev.core.provider.ComfyWorkflowTemplate
import app.tellev.core.provider.ProviderCatalog
import app.tellev.core.provider.ProviderConfig
import app.tellev.feature.chat.VideoPlayer
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Edit state for the media-backed ComfyUI settings section. Hoisted above the inner tab
 * switcher so in-flight edits survive tab changes; the host composable owns the debounced
 * auto-save loop (600 ms) that used to live in the standalone media settings screen.
 */
internal class MediaGenEditState(
    private val store: MediaGenSettingsStore,
    private val directory: MediaDirectory = MediaDirectory(),
    /** Called after each persist; the settings screen emits into [TellevGraph.mediaSettingsChanges]. */
    private val onSaved: (suspend (MediaGenSettings) -> Unit)? = null,
) {
    var settings by mutableStateOf<MediaGenSettings?>(null)
        private set
    var comfyStatusText by mutableStateOf("")
    var comfyConnecting by mutableStateOf(false)

    /** 配置档名称输入草稿（null = 无进行中输入；切档/新建/复制/删除时清空）。 */
    var nameDraft by mutableStateOf<String?>(null)

    /** 裁剪对话框的比例选择（会话内记忆，默认自由；plugin styleCropState.aspect 同款）。 */
    var cropAspectLocked by mutableStateOf(false)

    private var baseline: MediaGenSettings? = null
    suspend fun load() {
        val latest = store.loadForEdit()
        baseline = latest
        settings = latest
    }

    fun refresh(saved: MediaGenSettings) {
        if (baseline == saved || settings != baseline) return
        baseline = saved
        if (settings == null) settings = saved else update { saved }
    }

    suspend fun save() {
        val desired = settings ?: return
        val expected = baseline ?: return
        if (desired == expected) return
        val saved = store.editProfiles { latest ->
            // Never replay an old screen over a newer plugin edit or a moved credential.
            if (latest != expected) {
                baseline = latest
                update { latest }
                throw app.tellev.core.plugin.PluginException("CONFLICT", "media")
            }
            desired
        }
        baseline = saved
        onSaved?.invoke(saved)
    }

    private var connectionRevision = 0L

    fun update(transform: (MediaGenSettings) -> MediaGenSettings) {
        val before = settings ?: return
        val next = transform(before)
        val old = before.activePreset()
        val new = next.activePreset()
        if (old?.name != new?.name || old?.comfyUrl != new?.comfyUrl || old?.comfyAuth != new?.comfyAuth) {
            connectionRevision++
            comfyStatusText = ""
            comfyConnecting = false
        }
        settings = next
    }

    fun updatePreset(transform: (MediaGenPreset) -> MediaGenPreset) {
        update { s ->
            val active = s.activePreset() ?: return@update s
            val updated = transform(active)
            s.copy(
                presets = s.presets.map { if (it.name == active.name) updated else it },
            )
        }
    }

    /**
     * Connect button (plugin refreshComfyOptions): pull all five option lists from the server,
     * report connecting/success/partial/failure via [onNotify] (snackbar) and the inline status
     * line, and persist the lists in [ComfyListCache] so dropdowns survive restarts. A total
     * failure against the cached URL clears the cache (plugin resetComfyCache).
     */
    suspend fun connectComfy(adapter: ComfyUiAdapter, onNotify: (String) -> Unit) {
        val cur = settings ?: return
        val url = cur.comfyUrl.trim()
        if (url.isBlank() || comfyConnecting) return
        val connection = ++connectionRevision
        comfyConnecting = true
        comfyStatusText = UiStrings.get(S.mediagen_fetching, "")
        val config = ProviderConfig(
            providerType = ProviderCatalog.COMFYUI, baseUrl = url,
            headers = app.tellev.core.media.comfyAuthHeaders(cur.activePreset()?.comfyAuth.orEmpty()),
        )
        val lists = try {
            kotlinx.coroutines.withTimeout(cur.fetchTimeoutSec * 1000L) {
                directory.lists(config, cur.fetchTimeoutSec * 1000L, adapter::fetchConnectionLists)
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            if (connection != connectionRevision) return
            val reason = e.message ?: "timeout"
            comfyStatusText = "✗ " + UiStrings.get(S.mediagen_connect_failed, reason)
            onNotify(UiStrings.get(S.mediagen_connect_failed, reason))
            return
        } finally {
            if (connection == connectionRevision) comfyConnecting = false
        }
        if (connection != connectionRevision) return
        if (lists.failures.size == FETCH_LIST_COUNT) {
            if (cur.comfyListCache?.url == url) updatePreset { it.copy(comfyListCache = null) }
            comfyStatusText = "✗ " + UiStrings.get(S.mediagen_connect_failed, firstFailure(lists))
            onNotify(UiStrings.get(S.mediagen_connect_failed, firstFailure(lists)))
            return
        }
        // Merge: refreshed lists replace their cache entries; failed categories keep old values.
        // Cache lives on the active preset alongside its URL (连接信息随档).
        val cache = lists.mergedCache(url, cur.comfyListCache)
        updatePreset { it.copy(comfyListCache = cache) }
        comfyStatusText = "✓ " + UiStrings.get(
            S.mediagen_connect_success,
            cache.checkpoints.size, cache.samplers.size, cache.schedulers.size, cache.loras.size, cache.upscaleModels.size,
        )
        onNotify(
            if (lists.failures.isEmpty()) {
                UiStrings.get(
                    S.mediagen_connect_success,
                    cache.checkpoints.size, cache.samplers.size, cache.schedulers.size, cache.loras.size, cache.upscaleModels.size,
                )
            } else {
                UiStrings.get(S.mediagen_connect_partial, lists.failures.keys.joinToString(", "))
            },
        )
    }

    private fun firstFailure(lists: ComfyConnectionLists): String =
        lists.failures.values.firstOrNull() ?: "unknown error"

    companion object {
        const val FETCH_LIST_COUNT = 5
    }
}

/**
 * Tab 2「连接」: the active preset's ComfyUI connection (URL, auth, list fetch) and parameter
 * card. 配置档工具栏在「基础」页顶部；地址/鉴权/列表缓存全部随档，页面只是编辑当前激活档。
 */
internal fun LazyListScope.mediaGenConnectionItems(
    mg: MediaGenEditState,
    comfyAdapter: ComfyUiAdapter,
    onNotify: (String) -> Unit = {},
) {
    val s = mg.settings ?: return

    item(key = "mg_comfy_url") {
        LabeledSectionMediaGen(title = stringResource(R.string.mediagen_comfy_url)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = s.comfyUrl,
                    onValueChange = { v -> mg.updatePreset { it.copy(comfyUrl = v, comfyAuth = "", comfyListCache = null) } },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    placeholder = { Text("http://192.168.1.10:8188") },
                )
                val scope = rememberCoroutineScope()
                TextButton(
                    onClick = { scope.launch { mg.connectComfy(comfyAdapter, onNotify) } },
                    enabled = !mg.comfyConnecting,
                ) { Text(stringResource(R.string.mediagen_fetch_lists)) }
            }
            if (mg.comfyStatusText.isNotBlank()) {
                Text(mg.comfyStatusText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    val active = s.activePreset()
    if (active != null) {
        item(key = "mg_comfy_auth") {
            LabeledSectionMediaGen(title = stringResource(R.string.mediagen_comfy_auth)) {
                OutlinedTextField(
                    value = active.comfyAuth,
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    onValueChange = { v -> mg.updatePreset { it.copy(comfyAuth = v) } },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("user:password") },
                )
            }
        }
        item(key = "mg_preset_params") {
            // Parameter titles stay in English (ComfyUI terms, deliberately not localized);
            // the used-placeholder set drives the green border on fields the workflow binds.
            val usedPlaceholders = remember(active.workflowJson) {
                ComfyWorkflowTemplate.placeholderReport(active.workflowJson).used.toSet()
            }
            Card(colors = CardDefaults.cardColors()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val cache = s.comfyListCache
                    MediaGenComboField(
                        label = "Model",
                        value = active.model,
                        options = cache?.checkpoints.orEmpty(),
                        labels = cache?.checkpointLabels.orEmpty(),
                        usedInWorkflow = "model" in usedPlaceholders,
                    ) { v ->
                        mg.updatePreset { it.copy(model = v) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f)) {
                            MediaGenComboField(
                                label = "Sampler",
                                value = active.sampler,
                                options = cache?.samplers.orEmpty(),
                                usedInWorkflow = "sampler" in usedPlaceholders,
                            ) { v ->
                                mg.updatePreset { it.copy(sampler = v) }
                            }
                        }
                        Column(Modifier.weight(1f)) {
                            MediaGenComboField(
                                label = "Scheduler",
                                value = active.scheduler,
                                options = cache?.schedulers.orEmpty(),
                                usedInWorkflow = "scheduler" in usedPlaceholders,
                            ) { v ->
                                mg.updatePreset { it.copy(scheduler = v) }
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f)) {
                            MediaGenNumberFieldLabeled("Width", active.width.toString(), usedInWorkflow = "width" in usedPlaceholders) { v ->
                                v.toIntOrNull()?.let { n -> mg.updatePreset { it.copy(width = n) } }
                            }
                        }
                        Column(Modifier.weight(1f)) {
                            MediaGenNumberFieldLabeled("Height", active.height.toString(), usedInWorkflow = "height" in usedPlaceholders) { v ->
                                v.toIntOrNull()?.let { n -> mg.updatePreset { it.copy(height = n) } }
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f)) {
                            MediaGenNumberFieldLabeled("Steps", active.steps.toString(), usedInWorkflow = "steps" in usedPlaceholders) { v ->
                                v.toIntOrNull()?.let { n -> mg.updatePreset { it.copy(steps = n) } }
                            }
                        }
                        Column(Modifier.weight(1f)) {
                            MediaGenNumberFieldLabeled("CFG Scale", active.scale.toString(), usedInWorkflow = "scale" in usedPlaceholders) { v ->
                                v.toDoubleOrNull()?.let { n -> mg.updatePreset { it.copy(scale = n) } }
                            }
                        }
                    }
                    MediaGenNumberFieldLabeled("Seed (-1 = random)", active.seed.toString(), usedInWorkflow = "seed" in usedPlaceholders) { v ->
                        v.toLongOrNull()?.let { n -> mg.updatePreset { it.copy(seed = n) } }
                    }
                    MediaGenSwitchRow(stringResource(R.string.mediagen_force_random_seed), active.forceRandomSeed) { v ->
                        mg.updatePreset { it.copy(forceRandomSeed = v) }
                    }
                    MediaGenWorkflowJsonField(mg = mg, workflowJson = active.workflowJson)
                }
            }
        }
    }
}

/**
 * Workflow JSON editor with the plugin's "?" help popover: clicking the question mark lists
 * every placeholder with ✓ used / ✗ unused plus ⚠ for unsupported tokens, re-evaluated live
 * while typing; malformed JSON shows an inline error like the plugin's red textarea border.
 */
@Composable
private fun MediaGenWorkflowJsonField(mg: MediaGenEditState, workflowJson: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        var helpExpanded by remember { mutableStateOf(false) }
        val report = remember(workflowJson) { ComfyWorkflowTemplate.placeholderReport(workflowJson) }
        val jsonValid = remember(workflowJson) {
            workflowJson.isBlank() || ComfyWorkflowTemplate.parse(workflowJson) != null
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.mediagen_workflow_json),
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.weight(1f),
            )
            Box {
                IconButton(onClick = { helpExpanded = !helpExpanded }) {
                    Icon(Icons.Outlined.HelpOutline, contentDescription = null)
                }
                DropdownMenu(expanded = helpExpanded, onDismissRequest = { helpExpanded = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.mediagen_placeholder_title)) },
                        onClick = {},
                        enabled = false,
                    )
                    report.used.forEach { key ->
                        DropdownMenuItem(
                            text = { Text("%$key%", fontFamily = FontFamily.Monospace) },
                            onClick = {},
                            trailingIcon = { Icon(Icons.Filled.Check, null, tint = MediagenUsedGreen) },
                        )
                    }
                    report.unused.forEach { key ->
                        DropdownMenuItem(
                            text = { Text("%$key%", fontFamily = FontFamily.Monospace) },
                            onClick = {},
                            trailingIcon = { Icon(Icons.Filled.Close, null, tint = MaterialTheme.colorScheme.error) },
                        )
                    }
                    report.unsupported.forEach { key ->
                        DropdownMenuItem(
                            text = { Text("%$key%", fontFamily = FontFamily.Monospace) },
                            onClick = {},
                            trailingIcon = { Icon(Icons.Filled.Warning, null, tint = MaterialTheme.colorScheme.error) },
                        )
                    }
                }
            }
        }
        OutlinedTextField(
            value = workflowJson,
            onValueChange = { v -> mg.updatePreset { it.copy(workflowJson = v) } },
            modifier = Modifier.fillMaxWidth(),
            minLines = 4,
            maxLines = 10,
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            supportingText = {
                if (!jsonValid) {
                    Text(
                        stringResource(R.string.mediagen_workflow_invalid_json),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
        )
    }
}

/**
 * Searchable dropdown (plugin renderComfySelect upgraded per user request): tapping the
 * field or the arrow opens the server-provided list; typing filters it case-insensitively
 * and an exact typed match commits so hand-entered values stay possible. With no options
 * it degrades to a plain editable field. Uses a plain DropdownMenu anchored under the
 * field — ExposedDropdownMenuBox's editable anchor swallowed taps in this screen's
 * LazyColumn and never opened the menu.
 */
@Composable
private fun MediaGenComboField(
    label: String,
    value: String,
    options: List<String>,
    usedInWorkflow: Boolean = false,
    /** value → display label ("UNet: x" for diffusion models); the committed value stays raw. */
    labels: Map<String, String> = emptyMap(),
    onValueChange: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    // Field text = the selected value until the user turns it into a filter query;
    // re-keyed on external value changes (preset switch) so stale queries never linger.
    var query by remember(value) { mutableStateOf(value) }
    val focusManager = LocalFocusManager.current
    fun display(option: String): String = labels[option] ?: option
    // The non-focusable popup (see below) never sees the back key: without this handler
    // back would close the IME and then leave the screen with the menu still open.
    BackHandler(enabled = expanded) { expanded = false }
    OutlinedTextField(
        value = query,
        onValueChange = { v ->
            query = v
            expanded = options.isNotEmpty()
            if (options.isEmpty()) {
                onValueChange(v)
            } else {
                // Typing only filters; committing on an exact (case-insensitive) hit keeps
                // the stored value from churning while the query is half-typed.
                options.firstOrNull {
                    it.equals(v, ignoreCase = true) || display(it).equals(v, ignoreCase = true)
                }?.let(onValueChange)
            }
        },
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { if (it.isFocused && options.isNotEmpty()) expanded = true },
        label = { Text(label) },
        singleLine = true,
        colors = if (usedInWorkflow) mediagenUsedBorderColors() else OutlinedTextFieldDefaults.colors(),
        trailingIcon = {
            if (options.isNotEmpty()) {
                IconButton(onClick = { expanded = !expanded }) {
                    Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
                }
            }
        },
    )
    if (options.isNotEmpty()) {
        // Opening on a selected value shows the full list; it narrows as soon as the query
        // diverges from the committed value.
        val filtered = if (query.isBlank() || query.equals(value, ignoreCase = true)) {
            options
        } else {
            options.filter { it.contains(query, ignoreCase = true) || display(it).contains(query, ignoreCase = true) }
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            // Non-focusable popup: a focusable menu steals the window focus (and the IME)
            // from the text field, so typed filter characters never reach it.
            properties = PopupProperties(focusable = false),
        ) {
            filtered.forEach { option ->
                DropdownMenuItem(
                    // Ellipsis (not just maxLines=1): with softWrap still on, a long unbroken
                    // file name wraps to a hidden second line and renders as bare "UNet:".
                    text = { Text(display(option), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    onClick = {
                        onValueChange(option)
                        expanded = false
                        focusManager.clearFocus()
                    },
                )
            }
            if (filtered.isEmpty()) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.mediagen_no_match)) },
                    onClick = {},
                    enabled = false,
                )
            }
        }
    }
}

/**
 * LoRA 新增行（plugin comfy_lora_add_row）：输入即过滤「连接」拉到的 LoRA 列表，最多展示 100 条，
 * 点选项直接写入工作流；确认按钮走原版 confirmLoraAdd 语义——精确匹配 > 唯一过滤项 >
 * 列表为空时用输入原文。列表缺失时提示先连接，匹配失败时提示从下拉选择。
 */
@Composable
private fun MediaGenLoraAddField(
    loras: List<String>,
    onAdd: (String) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf(false) }
    var pickHint by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    BackHandler(enabled = expanded) { expanded = false }

    fun confirm() {
        val name = query.trim()
        if (name.isEmpty()) return
        val exact = loras.firstOrNull { it.equals(name, ignoreCase = true) }
        var resolved = exact
        if (resolved == null) {
            val filtered = loras.filter { it.contains(name, ignoreCase = true) }
            if (filtered.size == 1) resolved = filtered[0]
            else if (loras.isEmpty()) resolved = name
        }
        if (resolved == null) {
            pickHint = true
            return
        }
        pickHint = false
        onAdd(resolved)
        query = ""
        expanded = false
        focusManager.clearFocus()
    }

    OutlinedTextField(
        value = query,
        onValueChange = { v ->
            query = v
            pickHint = false
            expanded = loras.isNotEmpty()
        },
        modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.mediagen_add_lora)) },
        singleLine = true,
        supportingText = {
            val hintMessage = when {
                pickHint -> UiStrings.get(S.mediagen_lora_pick_hint)
                loras.isEmpty() -> UiStrings.get(S.mediagen_lora_no_list)
                else -> null
            }
            if (hintMessage != null) {
                Text(hintMessage, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        trailingIcon = {
            IconButton(onClick = { confirm() }) {
                Icon(Icons.Filled.Check, contentDescription = null)
            }
        },
    )
    if (loras.isNotEmpty() && expanded) {
        val filtered = if (query.isBlank()) loras else loras.filter { it.contains(query, ignoreCase = true) }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            // Non-focusable popup so the filter keystrokes keep reaching this field.
            properties = PopupProperties(focusable = false),
        ) {
            filtered.take(LORA_DROPDOWN_LIMIT).forEach { name ->
                DropdownMenuItem(
                    text = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    onClick = {
                        pickHint = false
                        onAdd(name)
                        query = ""
                        expanded = false
                        focusManager.clearFocus()
                    },
                )
            }
            if (filtered.size > LORA_DROPDOWN_LIMIT) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.mediagen_lora_more, filtered.size)) },
                    onClick = {},
                    enabled = false,
                )
            }
            if (filtered.isEmpty()) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.mediagen_no_match)) },
                    onClick = {},
                    enabled = false,
                )
            }
        }
    }
}

/** Dropdown caps at 100 entries like the plugin's renderLoraAddDropdown; typing narrows it. */
private const val LORA_DROPDOWN_LIMIT = 100

private fun mediaGenStrengthText(strength: Double): String =
    if (strength == strength.toLong().toDouble()) strength.toLong().toString() else strength.toString()

/** Tab 3「风格」: thumbnail grid (tap = switch/view) + single editor for the selected entry, then upscale / LoRA surgery. */
internal fun LazyListScope.mediaGenStyleItems(mg: MediaGenEditState) {
    val s = mg.settings ?: return
    val active = s.activePreset()
    if (active == null) {
        item(key = "mg_no_preset_hint") {
            Text(
                stringResource(R.string.mediagen_no_preset_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    item(key = "mg_styles") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.mediagen_styles), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text(stringResource(R.string.mediagen_style_cycle), style = MaterialTheme.typography.bodySmall)
                Switch(checked = active.styleCycle, onCheckedChange = { v -> mg.updatePreset { it.copy(styleCycle = v) } })
            }
            Text(
                stringResource(if (active.styleCycle) R.string.mediagen_style_hint_cycle else R.string.mediagen_style_hint_fixed),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // 缩略图网格（plugin renderStyleGallery）：点格子 = 设 activeStyleIndex——循环关即直接切换
            // 生成用的风格，循环开仅切换查看/编辑目标。chunked(4) 平铺 + 末行补空位保持等宽。
            active.styles.chunked(STYLE_GRID_COLUMNS).forEachIndexed { rowIdx, rowStyles ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    rowStyles.forEachIndexed { colIdx, style ->
                        val idx = rowIdx * STYLE_GRID_COLUMNS + colIdx
                        StyleGalleryCell(
                            style = style,
                            label = style.name.ifBlank { stringResource(R.string.mediagen_style_unnamed, idx + 1) },
                            selected = active.activeStyleIndex.coerceIn(0, active.styles.lastIndex) == idx,
                            onClick = { mg.updatePreset { it.copy(activeStyleIndex = idx) } },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    repeat(STYLE_GRID_COLUMNS - rowStyles.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            if (active.styles.isEmpty()) {
                Text(
                    stringResource(R.string.mediagen_style_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = { mg.updatePreset { it.withStyleAdded() } }) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Text(stringResource(R.string.mediagen_style_add))
            }
        }
    }

    // 单编辑器（plugin renderStyleEditor）：永远只渲染选中的一条。
    if (active.styles.isNotEmpty()) {
        item(key = "mg_style_editor") {
            val selIdx = active.activeStyleIndex.coerceIn(0, active.styles.lastIndex)
            val style = active.styles[selIdx]
            var deleteOpen by remember { mutableStateOf(false) }
            Card(colors = CardDefaults.cardColors()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.mediagen_style_name) + " ${selIdx + 1}",
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.weight(1f),
                        )
                        // 复制本风格条目：副本追加到末尾并选中（app 扩展，原版无单条复制）。
                        IconButton(onClick = { mg.updatePreset { it.withStyleDuplicated(selIdx) } }) {
                            Icon(Icons.Filled.ContentCopy, contentDescription = stringResource(R.string.mediagen_duplicate_style))
                        }
                        IconButton(onClick = { deleteOpen = true }) {
                            Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.mediagen_style_delete))
                        }
                    }
                    if (deleteOpen) {
                        val label = style.name.ifBlank { stringResource(R.string.mediagen_style_unnamed, selIdx + 1) }
                        AlertDialog(
                            onDismissRequest = { deleteOpen = false },
                            title = { Text(stringResource(R.string.mediagen_style_delete)) },
                            text = { Text(stringResource(R.string.mediagen_style_delete_confirm, label)) },
                            confirmButton = {
                                TextButton(onClick = {
                                    mg.updatePreset { it.withStyleRemoved(selIdx) }
                                    deleteOpen = false
                                }) { Text(stringResource(R.string.setimg_ok)) }
                            },
                            dismissButton = {
                                TextButton(onClick = { deleteOpen = false }) { Text(stringResource(R.string.setimg_cancel)) }
                            },
                        )
                    }
                    // 预览图（plugin mag_style_img_wrap）：点击放大，右上角悬浮 更换/删除。
                    MediaGenStyleImageRow(mg = mg, idx = selIdx, image = style.image)
                    MediaGenTextFieldRow(stringResource(R.string.mediagen_style_name), style.name) { v ->
                        mg.updatePreset { p -> p.copy(styles = p.styles.mapIndexed { i, e -> if (i == selIdx) e.copy(name = v) else e }) }
                    }
                    MediaGenTextFieldRow(stringResource(R.string.mediagen_style_prefix), style.prefix) { v ->
                        mg.updatePreset { p -> p.copy(styles = p.styles.mapIndexed { i, e -> if (i == selIdx) e.copy(prefix = v) else e }) }
                    }
                    MediaGenTextFieldRow(stringResource(R.string.mediagen_style_suffix), style.suffix) { v ->
                        mg.updatePreset { p -> p.copy(styles = p.styles.mapIndexed { i, e -> if (i == selIdx) e.copy(suffix = v) else e }) }
                    }
                    MediaGenTextFieldRow(stringResource(R.string.mediagen_style_negative), style.negative) { v ->
                        mg.updatePreset { p -> p.copy(styles = p.styles.mapIndexed { i, e -> if (i == selIdx) e.copy(negative = v) else e }) }
                    }
                    MediaGenNumberFieldLabeled(stringResource(R.string.mediagen_style_count), style.count.toString()) { v ->
                        v.toIntOrNull()?.let { n ->
                            mg.updatePreset { p -> p.copy(styles = p.styles.mapIndexed { i, e -> if (i == selIdx) e.copy(count = n) else e }) }
                        }
                    }
                }
            }
        }
    }

    item(key = "mg_upscale_lora") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            LabeledSectionMediaGen(title = stringResource(R.string.mediagen_upscale_model)) {
                val upscaleChoices = s.comfyListCache?.upscaleModels.orEmpty()
                if (upscaleChoices.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        upscaleChoices.take(6).forEach { model ->
                            FilterChip(
                                selected = active.upscaleModel == model,
                                onClick = {
                                    mg.updatePreset { it.copy(upscaleModel = if (it.upscaleModel == model) "" else model) }
                                },
                                label = { Text(model, maxLines = 1) },
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = active.upscaleModel,
                    onValueChange = { v -> mg.updatePreset { it.copy(upscaleModel = v) } },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
            }
            LabeledSectionMediaGen(title = stringResource(R.string.mediagen_loras)) {
                val loras = ComfyWorkflowSurgery.extractLoras(active.workflowJson)
                loras.forEach { lora ->
                    // Editing state keyed on the parsed strength: keystrokes that parse (incl.
                    // "0.") keep the local text alive, external changes (delete/re-add) resync.
                    var strengthText by remember(lora.nodeId, lora.strengthModel) {
                        mutableStateOf(mediaGenStrengthText(lora.strengthModel))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            lora.loraName,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        OutlinedTextField(
                            value = strengthText,
                            onValueChange = { v ->
                                strengthText = v
                                v.toDoubleOrNull()?.let { strength ->
                                    val updated = ComfyWorkflowSurgery.setLoraStrength(active.workflowJson, lora.nodeId, strength)
                                    if (updated != active.workflowJson) mg.updatePreset { it.copy(workflowJson = updated) }
                                }
                            },
                            modifier = Modifier.width(96.dp),
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        )
                        IconButton(onClick = {
                            val updated = ComfyWorkflowSurgery.removeLora(active.workflowJson, lora.nodeId)
                            mg.updatePreset { it.copy(workflowJson = updated) }
                        }) { Icon(Icons.Filled.Delete, contentDescription = null) }
                    }
                }
                MediaGenLoraAddField(
                    loras = s.comfyListCache?.loras.orEmpty(),
                    onAdd = { name ->
                        ComfyWorkflowSurgery.addLora(active.workflowJson, name)?.let { updated ->
                            mg.updatePreset { it.copy(workflowJson = updated) }
                        }
                    },
                )
            }
        }
    }
}

/**
 * Tab 1「基础」: 配置档工具栏（切换/新建/复制/删除）置顶，其后全部触发行为字段——总开关、
 * 媒体类型、正则、冷却、超时、描述标签、角色 tag、美化包——与「连接」「风格」一样都是
 * 激活档自己的字段：一个配置档 = 基础 + 连接 + 风格 完整一套。
 */
internal fun LazyListScope.mediaGenAutoItems(mg: MediaGenEditState) {
    val s = mg.settings ?: return

    // ── 配置档工具栏（plugin renderPresetDropdown 同款语义）：下拉切换 + 新建/复制/删除。──
    item(key = "mg_presets_header") {
        Column {
            Text(stringResource(R.string.mediagen_presets), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            var menuOpen by remember { mutableStateOf(false) }
            var deleteConfirm by remember { mutableStateOf<String?>(null) }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // 触发器：readOnly 字段在本页 LazyColumn 有吞点击前科（见 MediaGenComboField 注释），
                // 上面盖一层透明点击层自己接管展开。
                Box(Modifier.weight(1f)) {
                    OutlinedTextField(
                        value = s.activePreset()?.name ?: "",
                        onValueChange = {},
                        readOnly = true,
                        singleLine = true,
                        placeholder = { Text(stringResource(R.string.mediagen_preset_empty)) },
                        trailingIcon = { Icon(Icons.Filled.ArrowDropDown, contentDescription = null) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Box(
                        Modifier
                            .matchParentSize()
                            .clickable { menuOpen = true },
                    )
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        s.presets.forEach { preset ->
                            DropdownMenuItem(
                                text = { Text(preset.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                trailingIcon = if (preset.name == s.activePresetName) {
                                    {
                                        Icon(
                                            Icons.Filled.Check,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                } else {
                                    null
                                },
                                onClick = {
                                    mg.nameDraft = null
                                    mg.update { it.copy(activePresetName = preset.name) }
                                    menuOpen = false
                                },
                            )
                        }
                    }
                }
                // ＋ 新建：取最小未占用「Preset n」并激活（plugin createPreset；按数量取名在支持删除后会撞名）
                IconButton(onClick = {
                    mg.nameDraft = null
                    mg.update { it.withNewPreset() }
                }) { Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.mediagen_preset_new)) }
                // ⧉ 复制当前配置档（plugin duplicatePreset）：名字去重 + 基础/连接/风格整套装拷贝，并激活副本。
                IconButton(
                    enabled = s.presets.isNotEmpty(),
                    onClick = {
                        mg.nameDraft = null
                        mg.update { cur ->
                            val source = cur.activePreset() ?: return@update cur
                            val copy = source.duplicated(cur.presets.map { it.name })
                            cur.copy(
                                presets = cur.presets + copy,
                                activePresetName = copy.name,
                            )
                        }
                    },
                ) { Icon(Icons.Filled.ContentCopy, contentDescription = stringResource(R.string.mediagen_duplicate_preset)) }
                // 🗑 删除当前配置档（plugin deletePreset）：确认后删除，激活指针回落到剩余第一档；
                //   测试图按配置档名分库，不随档删除。
                IconButton(
                    enabled = s.presets.isNotEmpty(),
                    onClick = { deleteConfirm = s.activePresetName },
                ) { Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.mediagen_preset_delete)) }
            }
            deleteConfirm?.let { target ->
                AlertDialog(
                    onDismissRequest = { deleteConfirm = null },
                    title = { Text(stringResource(R.string.mediagen_preset_delete)) },
                    text = { Text(stringResource(R.string.mediagen_preset_delete_confirm, target)) },
                    confirmButton = {
                        TextButton(onClick = {
                            mg.nameDraft = null
                            mg.update { it.withoutPreset(target) }
                            deleteConfirm = null
                        }) { Text(stringResource(R.string.setimg_ok)) }
                    },
                    dismissButton = {
                        TextButton(onClick = { deleteConfirm = null }) { Text(stringResource(R.string.setimg_cancel)) }
                    },
                )
            }
            // 改名紧跟工具栏：名称输入走草稿，合法（trim 非空且不与其他档重名）即时落库并同步
            // 激活指针（withActivePresetRenamed 对非法值原样返回）；非法时不落库只标错；失焦丢弃
            // 草稿回显已存名。修掉旧实现两个 bug：改名不同步 activePresetName、改名可重名。
            s.activePreset()?.let { active ->
                val nameInvalid = mg.nameDraft?.trim()?.let { t ->
                    t.isNotEmpty() && s.presets.any { it.name == t && it.name != active.name }
                } == true
                OutlinedTextField(
                    value = mg.nameDraft ?: active.name,
                    onValueChange = { v ->
                        mg.nameDraft = v
                        mg.update { it.withActivePresetRenamed(v) }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { if (!it.isFocused) mg.nameDraft = null },
                    label = { Text(stringResource(R.string.mediagen_preset_name)) },
                    singleLine = true,
                    isError = nameInvalid,
                    supportingText = if (nameInvalid) {
                        { Text(stringResource(R.string.mediagen_preset_name_taken)) }
                    } else {
                        null
                    },
                )
            }
        }
    }

    item(key = "mg_master") {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.mediagen_enabled),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                Switch(checked = s.enabled, onCheckedChange = { v -> mg.updatePreset { it.copy(enabled = v) } })
            }
            Text(
                stringResource(
                    when (s.mediaType) {
                        MEDIA_TYPE_VIDEO -> R.string.mediagen_desc_video
                        else -> R.string.mediagen_desc
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // 媒体类型（plugin mediaType 单选）：图片/视频决定扫描哪套标签；「关闭」不设
            // 独立档位——总开关（enabled）已经承担停用，存储里的旧 disabled 值在 load 时
            // 收敛为图片模式。
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterChip(
                    selected = s.mediaType == MEDIA_TYPE_IMAGE,
                    onClick = { mg.updatePreset { it.copy(mediaType = MEDIA_TYPE_IMAGE) } },
                    label = { Text(stringResource(R.string.mediagen_media_type_image)) },
                )
                FilterChip(
                    selected = s.mediaType == MEDIA_TYPE_VIDEO,
                    onClick = { mg.updatePreset { it.copy(mediaType = MEDIA_TYPE_VIDEO) } },
                    label = { Text(stringResource(R.string.mediagen_media_type_video)) },
                )
            }
        }
    }

    item(key = "mg_trigger") {
        // 媒体类型决定本区块展示哪套字段：另一类型的正则/超时保留数值但不显示
        // （显示拆分仍扫两套正则，旧楼层的媒体槽不受影响）。
        val isVideo = s.mediaType == MEDIA_TYPE_VIDEO
        LabeledSectionMediaGen(
            title = stringResource(if (isVideo) R.string.mediagen_video_regex else R.string.mediagen_tag_regex),
        ) {
            OutlinedTextField(
                value = if (isVideo) s.videoRegex else s.tagRegex,
                onValueChange = { v ->
                    if (isVideo) mg.updatePreset { it.copy(videoRegex = v) } else mg.updatePreset { it.copy(tagRegex = v) }
                },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                placeholder = {
                    Text(
                        if (isVideo) "[video]…[/video]" else "[image]…[/image]",
                        fontFamily = FontFamily.Monospace,
                    )
                },
            )
        }
        // 描述标签（settings declareTags）：图片与视频共用，卡片描述的来源标签名，空 = 不捕获。
        LabeledSectionMediaGen(title = stringResource(R.string.mediagen_declare_tags)) {
            OutlinedTextField(
                value = s.declareTags,
                onValueChange = { v -> mg.updatePreset { it.copy(declareTags = v) } },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                placeholder = { Text("img_Declare,video_Declare", fontFamily = FontFamily.Monospace) },
                supportingText = { Text(stringResource(R.string.mediagen_declare_tags_hint)) },
            )
        }
        LabeledSectionMediaGen(title = stringResource(R.string.mediagen_cooldown_sec)) {
            MediaGenNumberField(
                value = (s.cooldownMs / 1000).toString(),
                onChanged = { v ->
                    val sec = v.toLongOrNull() ?: return@MediaGenNumberField
                    mg.updatePreset { it.copy(cooldownMs = sec * 1000) }
                },
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(modifier = Modifier.weight(1f)) {
                LabeledSectionMediaGen(title = stringResource(R.string.mediagen_fetch_timeout_sec)) {
                    MediaGenNumberField(
                        value = s.fetchTimeoutSec.toString(),
                        onChanged = { v -> v.toIntOrNull()?.let { n -> mg.updatePreset { it.copy(fetchTimeoutSec = n) } } },
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                LabeledSectionMediaGen(
                    title = stringResource(if (isVideo) R.string.mediagen_video_timeout_sec else R.string.mediagen_image_timeout_sec),
                ) {
                    if (isVideo) {
                        MediaGenNumberField(
                            value = s.videoGenTimeoutSec.toString(),
                            onChanged = { v -> v.toIntOrNull()?.let { n -> mg.updatePreset { it.copy(videoGenTimeoutSec = n) } } },
                        )
                    } else {
                        MediaGenNumberField(
                            value = s.imageGenTimeoutSec.toString(),
                            onChanged = { v -> v.toIntOrNull()?.let { n -> mg.updatePreset { it.copy(imageGenTimeoutSec = n) } } },
                        )
                    }
                }
            }
        }
        if (isVideo) {
            // 播放行为设置，对所有已生成视频生效；仅在视频模式露出。
            LabeledSectionMediaGen(title = stringResource(R.string.mediagen_video_default_sound)) {
                MediaGenSwitchRow(stringResource(R.string.mediagen_video_default_sound_hint), s.videoDefaultSound) { v ->
                    mg.updatePreset { it.copy(videoDefaultSound = v) }
                }
            }
        }
    }

    item(key = "mg_character_tags") {
        LabeledSectionMediaGen(title = stringResource(R.string.mediagen_character_tags)) {
            Text(
                stringResource(R.string.mediagen_character_tags_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val tagsText = s.characterTags.entries.joinToString("\n") { "${it.key}=${it.value}" }
            // Local text state: rebuilding the map on every keystroke would drop
            // lines that do not contain '=' yet and snap the field mid-typing.
            // Keyed by preset so switching 配置档 re-seeds the field with that preset's tags.
            var tagsEdit by remember(s.activePresetName) { mutableStateOf(tagsText) }
            OutlinedTextField(
                value = tagsEdit,
                onValueChange = { v ->
                    tagsEdit = v
                    val map = v.lines().filter { it.contains('=') }.associate { line ->
                        val idx = line.indexOf('=')
                        line.substring(0, idx).trim() to line.substring(idx + 1).trim()
                    }
                    mg.updatePreset { it.copy(characterTags = map) }
                },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
                maxLines = 6,
            )
        }
    }

    item(key = "mg_beauty_pack") {
        LabeledSectionMediaGen(title = stringResource(R.string.mediagen_beauty_pack)) {
            Text(
                stringResource(R.string.mediagen_beauty_pack_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val packs = s.beautyPacks
            // 生效包名：active 命中 → 首包（settings.effectiveBeautyPack 的 UI 侧同款解析）。
            val activePackName = packs.firstOrNull { it.name == s.activeBeautyPack }?.name
                ?: packs.firstOrNull()?.name.orEmpty()
            var renameOpen by remember { mutableStateOf(false) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                packs.forEach { pack ->
                    FilterChip(
                        selected = pack.name == activePackName,
                        onClick = { mg.updatePreset { it.copy(activeBeautyPack = pack.name) } },
                        label = { Text(pack.name) },
                    )
                }
                // ＋新建：首个包继承旧版 beautyPack 内容，之后新建空包；名字去重。
                FilterChip(
                    selected = false,
                    onClick = {
                        mg.updatePreset { p ->
                            val base = UiStrings.get(S.mediagen_beauty_pack_default)
                            val name = uniquePackName(base, p.beautyPacks.map { it.name })
                            val seed = if (p.beautyPacks.isEmpty()) p.beautyPack else emptyMap()
                            p.copy(
                                beautyPacks = p.beautyPacks + MediaBeautyPack(name = name, items = seed),
                                activeBeautyPack = name,
                            )
                        }
                    },
                    label = { Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.mediagen_beauty_pack_new)) },
                )
                if (packs.isNotEmpty()) {
                    FilterChip(
                        selected = false,
                        onClick = { renameOpen = true },
                        label = {
                            Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.mediagen_beauty_pack_rename))
                        },
                    )
                    FilterChip(
                        selected = false,
                        onClick = {
                            mg.updatePreset { p ->
                                val remaining = p.beautyPacks.filter { it.name != activePackName }
                                p.copy(
                                    beautyPacks = remaining,
                                    activeBeautyPack = remaining.firstOrNull()?.name.orEmpty(),
                                )
                            }
                        },
                        label = {
                            Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.mediagen_beauty_pack_delete))
                        },
                    )
                }
            }
            if (renameOpen && packs.isNotEmpty()) {
                var renameText by remember(activePackName) { mutableStateOf(activePackName) }
                AlertDialog(
                    onDismissRequest = { renameOpen = false },
                    title = { Text(stringResource(R.string.mediagen_beauty_pack_rename)) },
                    text = {
                        OutlinedTextField(
                            value = renameText,
                            onValueChange = { renameText = it },
                            singleLine = true,
                        )
                    },
                    confirmButton = {
                        TextButton(
                            enabled = renameText.trim().isNotEmpty() &&
                                (renameText.trim() == activePackName || packs.none { it.name == renameText.trim() }),
                            onClick = {
                                val newName = renameText.trim()
                                mg.updatePreset { p ->
                                    p.copy(
                                        beautyPacks = p.beautyPacks.map {
                                            if (it.name == activePackName) it.copy(name = newName) else it
                                        },
                                        activeBeautyPack = if (p.activeBeautyPack == activePackName) newName else p.activeBeautyPack,
                                    )
                                }
                                renameOpen = false
                            },
                        ) { Text(stringResource(R.string.setimg_ok)) }
                    },
                    dismissButton = {
                        TextButton(onClick = { renameOpen = false }) { Text(stringResource(R.string.setimg_cancel)) }
                    },
                )
            }
            if (packs.isEmpty()) {
                BeautyPackJsonEditor(
                    initial = s.beautyPack,
                    key = "${s.activePresetName}:legacy",
                    onChange = { parsed -> mg.updatePreset { it.copy(beautyPack = parsed) } },
                )
            } else {
                val activeItems = packs.firstOrNull { it.name == activePackName }?.items.orEmpty()
                BeautyPackJsonEditor(
                    initial = activeItems,
                    key = "${s.activePresetName}:$activePackName",
                    onChange = { parsed ->
                        mg.updatePreset { p ->
                            p.copy(beautyPacks = p.beautyPacks.map {
                                if (it.name == activePackName) it.copy(items = parsed) else it
                            })
                        }
                    },
                )
            }
        }
    }
}

/** `"${base}"`, `"${base} 2"`, … 首个未占用名（配置档复制同款规则）。 */
private fun uniquePackName(base: String, occupied: Collection<String>): String {
    var candidate = base
    var i = 2
    while (occupied.any { it == candidate }) {
        candidate = "$base $i"
        i++
    }
    return candidate
}

/**
 * 美化包 JSON 编辑器：文本与外部状态经 [key] 重置（切包不串内容），解析成功即写回。
 */
@Composable
private fun BeautyPackJsonEditor(initial: Map<String, String>, key: String, onChange: (Map<String, String>) -> Unit) {
    var beautyText by remember(key) {
        mutableStateOf(
            Json.encodeToString(
                JsonObject.serializer(),
                buildJsonObject { initial.forEach { (k, v) -> put(k, JsonPrimitive(v)) } },
            ),
        )
    }
    var beautyError by remember { mutableStateOf<String?>(null) }
    OutlinedTextField(
        value = beautyText,
        onValueChange = { v ->
            beautyText = v
            val parsed = runCatching {
                val obj = Json.parseToJsonElement(v) as? JsonObject
                obj?.entries?.associate { (k, e) -> k.trim() to (e as? JsonPrimitive)?.content.orEmpty() }
            }.getOrNull()
            if (parsed != null) {
                beautyError = null
                onChange(parsed.filterKeys { k -> k.isNotBlank() })
            } else {
                beautyError = "invalid JSON"
            }
        },
        modifier = Modifier.fillMaxWidth(),
        minLines = 3,
        maxLines = 8,
        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
        supportingText = { beautyError?.let { Text(it, color = MaterialTheme.colorScheme.error) } },
    )
}

@Composable
private fun LabeledSectionMediaGen(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        content()
    }
}

@Composable
private fun MediaGenTextFieldRow(label: String, value: String, onChanged: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChanged,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label) },
        singleLine = true,
    )
}

/**
 * Muted green shared with the help popover's ✓ tint: marks preset parameters the workflow
 * actually binds (placeholder present in the JSON). Dimmed when unfocused so it stays
 * coordinated with the warm theme without shouting.
 */
private val MediagenUsedGreen = Color(0xFF5D9E5D)

@Composable
private fun mediagenUsedBorderColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = MediagenUsedGreen,
    unfocusedBorderColor = MediagenUsedGreen.copy(alpha = 0.45f),
)

@Composable
private fun MediaGenNumberFieldLabeled(
    label: String,
    value: String,
    usedInWorkflow: Boolean = false,
    onChanged: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChanged,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        colors = if (usedInWorkflow) mediagenUsedBorderColors() else OutlinedTextFieldDefaults.colors(),
    )
}

@Composable
private fun MediaGenNumberField(value: String, onChanged: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChanged,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
}

@Composable
private fun MediaGenSwitchRow(label: String, checked: Boolean, onChanged: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChanged)
    }
}

/** 风格网格列数（plugin mag-style-thumb 网格在手机宽度下的等宽列数）。 */
private const val STYLE_GRID_COLUMNS = 4

/**
 * 风格缩略图格子（plugin mag-style-thumb）：正方形，无图时占位图标；底部名字条半透明黑底白字
 * 单行省略；选中 = primary 描边 + 右上角 ✓ 徽标。点击由外层设 activeStyleIndex。
 */
@Composable
private fun StyleGalleryCell(
    style: PromptStyleEntry,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .aspectRatio(1f)
            .clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick),
    ) {
        if (style.image.isNotBlank()) {
            AsyncImage(
                model = style.image,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                Icons.Filled.Image,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(24.dp),
            )
        }
        Text(
            label,
            color = Color.White,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color(0x66000000))
                .padding(horizontal = 4.dp, vertical = 2.dp),
        )
        if (selected) {
            Box(
                Modifier
                    .fillMaxSize()
                    .border(2.dp, MaterialTheme.colorScheme.primary, MaterialTheme.shapes.small),
            )
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(12.dp),
                )
            }
        }
    }
}

/** 悬浮在预览图右上角的半透明圆形小按钮（plugin mag_style_img_actions 同位）。 */
@Composable
private fun StyleOverlayButton(icon: ImageVector, desc: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(Color(0x66000000))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = desc, tint = Color.White, modifier = Modifier.size(18.dp))
    }
}

/**
 * 风格预览图区（plugin mag_style_img_wrap）：16:9 预览；空态整块可点上传；有图时点击放大，
 * 右上角悬浮「更换 / 删除」。选图先弹裁剪对话框（plugin openStyleImageCrop：跳过 = 原图直存，
 * 确认 = 裁剪产物压成 data URL 落进风格条目）。
 */
@Composable
private fun MediaGenStyleImageRow(mg: MediaGenEditState, idx: Int, image: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var zoomed by remember { mutableStateOf(false) }
    var cropSource by remember { mutableStateOf<android.net.Uri?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) cropSource = uri
    }

    // 宽度撑满、高度按图片原始比例（固定 16:9 会把竖图压扁）；空态占位保留 16:9。
    Box(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        if (image.isBlank()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clickable { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(
                    Icons.Filled.AddPhotoAlternate,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.mediagen_style_image_upload),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            AsyncImage(
                model = image,
                contentDescription = null,
                contentScale = ContentScale.FillWidth,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { zoomed = true },
            )
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StyleOverlayButton(
                    icon = Icons.Filled.Refresh,
                    desc = stringResource(R.string.mediagen_style_image_replace),
                ) { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                StyleOverlayButton(
                    icon = Icons.Filled.Delete,
                    desc = stringResource(R.string.mediagen_style_image_remove),
                ) {
                    mg.updatePreset { p ->
                        p.copy(styles = p.styles.mapIndexed { i, e -> if (i == idx) e.copy(image = "") else e })
                    }
                }
            }
        }
        if (busy) {
            CircularProgressIndicator(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(24.dp),
                strokeWidth = 2.dp,
            )
        }
    }

    cropSource?.let { uri ->
        StyleCropDialog(
            uri = uri,
            aspectLocked = mg.cropAspectLocked,
            onAspectChange = { mg.cropAspectLocked = it },
            onDismiss = { cropSource = null },
            onSkip = {
                cropSource = null
                busy = true
                scope.launch {
                    val url = MediaStyleImage.decodeToDataUrl(context, uri)
                    busy = false
                    if (url != null) {
                        mg.updatePreset { p ->
                            p.copy(styles = p.styles.mapIndexed { i, e -> if (i == idx) e.copy(image = url) else e })
                        }
                    }
                }
            },
            onCropped = { url ->
                cropSource = null
                mg.updatePreset { p ->
                    p.copy(styles = p.styles.mapIndexed { i, e -> if (i == idx) e.copy(image = url) else e })
                }
            },
        )
    }

    if (zoomed && image.isNotBlank()) {
        Dialog(onDismissRequest = { zoomed = false }) {
            AsyncImage(
                model = image,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { zoomed = false },
            )
        }
    }
}

/**
 * Tab 4「测试生成」(plugin runTestGenerate)：用当前激活配置档的完整管线（风格 + 美化包 + 放大）
 * 单次生成，不带角色 tag、不吃冷却；产物落入以配置档名为会话名的媒体库，聊天图库可见。
 */
internal fun LazyListScope.mediaGenTestItems(
    mg: MediaGenEditState,
    viewModel: SettingsViewModel,
) {
    val s = mg.settings ?: return
    item(key = "mg_test") {
        val run = viewModel.mediaTestRun.collectAsState().value
        val record = run?.record
        // 默认跟随当前媒体类型（关闭时按图片处理），切换可局部改。
        var testType by remember(s.mediaType) {
            mutableStateOf(if (s.mediaType == MEDIA_TYPE_VIDEO) MEDIA_TYPE_VIDEO else MEDIA_TYPE_IMAGE)
        }
        var prompt by remember { mutableStateOf("") }
        var elapsed by remember { mutableIntStateOf(0) }
        LaunchedEffect(run) {
            elapsed = 0
            if (run?.running == true) {
                while (true) {
                    delay(1000)
                    elapsed++
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(R.string.mediagen_test_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterChip(
                    selected = testType == MEDIA_TYPE_IMAGE,
                    onClick = { testType = MEDIA_TYPE_IMAGE },
                    label = { Text(stringResource(R.string.mediagen_media_type_image)) },
                )
                FilterChip(
                    selected = testType == MEDIA_TYPE_VIDEO,
                    onClick = { testType = MEDIA_TYPE_VIDEO },
                    label = { Text(stringResource(R.string.mediagen_media_type_video)) },
                )
            }
            OutlinedTextField(
                value = prompt,
                onValueChange = { prompt = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.mediagen_test_prompt)) },
                minLines = 2,
                maxLines = 5,
            )
            TextButton(
                enabled = prompt.isNotBlank() && run?.running != true && viewModel.mediaTestReady(testType, s.comfyGenerationReady()),
                onClick = { viewModel.runMediaTest(prompt, testType) },
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null)
                Text(
                    if (run?.running == true) {
                        UiStrings.get(S.mediagen_status_generating, elapsed.toString())
                    } else if (testType == MEDIA_TYPE_VIDEO) {
                        stringResource(R.string.mediagen_test_generate_video)
                    } else {
                        stringResource(R.string.mediagen_test_generate_image)
                    },
                )
            }
            when {
                run?.running == true -> CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                record?.status == MediaGenStatus.DONE -> {
                    val file = remember(record.relativePath) {
                        record.relativePath?.let { viewModel.mediaDataRoot.resolve(it).takeIf { f -> f.isFile } }
                    }
                    if (file != null) {
                        if (record.mediaType == MEDIA_TYPE_VIDEO) {
                            VideoPlayer(file = file, initiallyMuted = true, modifier = Modifier.fillMaxWidth())
                        } else {
                            AsyncImage(
                                model = file,
                                contentDescription = record.rawPrompt,
                                contentScale = ContentScale.FillWidth,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    Text(
                        record.prefixName ?: "",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                record?.status == MediaGenStatus.ERROR -> {
                    Text(
                        record.error ?: "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                else -> {}
            }
        }
    }
}
