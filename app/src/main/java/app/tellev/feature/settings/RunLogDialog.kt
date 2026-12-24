package app.tellev.feature.settings

import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.tellev.R
import app.tellev.core.provider.ProviderCallLog
import kotlinx.coroutines.launch

/**
 * 运行日志查看页：展示模型 API / ComfyUI / TTS HTTP 调用的环形缓冲（最近
 * [ProviderCallLog.MAX_ENTRIES] 条，新的在前，并持久化到本地，重启后仍可查看）。
 * 打开"记录请求与回复内容"后，每条可一键复制发给模型的完整内容和合并后的回复文本；
 * 点条目展开全文（含 SSE 响应原文），长文块限高独立滚动并带可拖滚动条与顶部/底部跳转。
 * 排障入口：设置 → 数据 → 关于 → 运行日志。
 */
@Composable
internal fun RunLogDialog(onDismiss: () -> Unit) {
    // 正文随流式响应填充、读完才算完整：缓冲变化时重新读取，条目状态才会推进。
    val revision by ProviderCallLog.changes.collectAsState()
    var refreshTick by remember { mutableStateOf(0) }
    val entries = remember(revision, refreshTick) { ProviderCallLog.recent() }
    var expanded by remember { mutableStateOf<ProviderCallLog.Entry?>(null) }
    var detailEnabled by remember { mutableStateOf(ProviderCallLog.detailEnabled) }
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val copiedMessage = stringResource(R.string.runlog_copied)
    val copy: (String) -> Unit = { text ->
        clipboardManager.setText(AnnotatedString(text))
        Toast.makeText(context, copiedMessage, Toast.LENGTH_SHORT).show()
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = stringResource(R.string.runlog_title, entries.size),
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(modifier = Modifier.padding(top = 4.dp))
                Text(
                    text = stringResource(R.string.runlog_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.padding(top = 8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.runlog_detail_switch), style = MaterialTheme.typography.bodyMedium)
                        Text(
                            stringResource(R.string.runlog_detail_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = detailEnabled, onCheckedChange = { enabled ->
                        ProviderCallLog.setDetailEnabled(enabled)
                        detailEnabled = enabled
                    })
                }
                Spacer(modifier = Modifier.padding(top = 8.dp))
                if (entries.isEmpty()) {
                    Text(
                        text = stringResource(R.string.runlog_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 24.dp),
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 440.dp),
                    ) {
                        itemsIndexed(entries.asReversed(), key = { _, entry -> entry.seq }) { _, entry ->
                            RunLogRow(
                                entry = entry,
                                expanded = expanded === entry,
                                onToggle = { expanded = if (expanded === entry) null else entry },
                                onCopy = copy,
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.padding(top = 8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { refreshTick++ }, enabled = entries.isNotEmpty()) {
                        Text(stringResource(R.string.runlog_refresh))
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    TextButton(onClick = { copy(ProviderCallLog.exportText()) }, enabled = entries.isNotEmpty()) {
                        Text(stringResource(R.string.runlog_copy))
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    TextButton(
                        onClick = {
                            ProviderCallLog.clear()
                            expanded = null
                        },
                        enabled = entries.isNotEmpty(),
                    ) {
                        Text(stringResource(R.string.runlog_clear))
                    }
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.runlog_close))
                    }
                }
            }
        }
    }
}

private val LogTextStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp)

/** 一条调用：类型标签 + 概要行 + 复制输入 / 复制输出；点开看发送内容和原始响应。 */
@Composable
private fun RunLogRow(entry: ProviderCallLog.Entry, expanded: Boolean, onToggle: () -> Unit, onCopy: (String) -> Unit) {
    val detail = entry.detail
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = detail != null, onClick = onToggle)
            .padding(vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            val usage = entry.usage
            if (entry.kind == ProviderCallLog.Kind.API && usage != null) {
                UsageSummary(usage)
                Spacer(modifier = Modifier.width(6.dp))
            }
            KindBadge(entry.kind)
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = ProviderCallLog.formatLine(entry, includeKind = false),
                style = LogTextStyle,
                maxLines = if (expanded) Int.MAX_VALUE else 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (detail != null) {
                if (!detail.complete) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                }
                Column(horizontalAlignment = Alignment.End) {
                    detail.request?.let { request ->
                        CopyButton(stringResource(R.string.runlog_copy_input)) { onCopy(request) }
                    }
                    if (detail.complete && !detail.binary && !detail.response.isNullOrEmpty()) {
                        CopyButton(stringResource(R.string.runlog_copy_output)) { onCopy(detail.responseText) }
                    }
                }
            }
        }
        if (expanded && detail != null) {
            Spacer(modifier = Modifier.padding(top = 4.dp))
            DetailBlock(stringResource(R.string.runlog_input), detail.request ?: stringResource(R.string.runlog_no_input))
            if (detail.responseText.isNotBlank()) {
                DetailBlock(stringResource(R.string.runlog_reply), detail.responseText)
            }
            val raw = detail.response.orEmpty()
            DetailBlock(
                label = stringResource(R.string.runlog_raw_response),
                text = if (detail.complete || raw.isNotBlank()) {
                    raw
                } else {
                    stringResource(R.string.runlog_receiving)
                },
            )
        }
        HorizontalDivider()
    }
}

/** 仅模型 API 的 token 统计：命中率在最前，其下是输入/输出 token 量。 */
@Composable
private fun UsageSummary(usage: ProviderCallLog.TokenUsage) {
    val rate = usage.hitRatePercent
    val input = usage.inputTokens
    val output = usage.outputTokens
    val inputLabel = if (input != null) stringResource(R.string.runlog_tokens_input, input) else null
    val outputLabel = if (output != null) stringResource(R.string.runlog_tokens_output, output) else null
    val tokenText = listOfNotNull(inputLabel, outputLabel).joinToString(" / ")
    Column {
        if (rate != null) {
            Text(
                text = stringResource(R.string.runlog_cache_hit, formatPercent(rate)),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
            )
        }
        if (tokenText.isNotEmpty()) {
            Text(
                text = tokenText,
                style = LogTextStyle.copy(fontSize = 10.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

private fun formatPercent(value: Double): String {
    val rounded = kotlin.math.round(value)
    return if (kotlin.math.abs(value - rounded) < 0.05) {
        String.format(java.util.Locale.US, "%.0f%%", value)
    } else {
        String.format(java.util.Locale.US, "%.1f%%", value)
    }
}

@Composable
private fun KindBadge(kind: ProviderCallLog.Kind) {
    val container = when (kind) {
        ProviderCallLog.Kind.API -> MaterialTheme.colorScheme.primaryContainer
        ProviderCallLog.Kind.COMFYUI -> MaterialTheme.colorScheme.secondaryContainer
        ProviderCallLog.Kind.TTS -> MaterialTheme.colorScheme.tertiaryContainer
    }
    val content = when (kind) {
        ProviderCallLog.Kind.API -> MaterialTheme.colorScheme.onPrimaryContainer
        ProviderCallLog.Kind.COMFYUI -> MaterialTheme.colorScheme.onSecondaryContainer
        ProviderCallLog.Kind.TTS -> MaterialTheme.colorScheme.onTertiaryContainer
    }
    Surface(color = container, contentColor = content, shape = RoundedCornerShape(4.dp)) {
        Text(
            text = kind.label,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
        )
    }
}

@Composable
private fun CopyButton(label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

/**
 * 可选中复制的全文块：限高约半屏，块内独立滚动，右侧带明显的可拖动滚动条，
 * 标题旁有顶部 / 底部快捷跳转按钮。外层日志列表仍可滑动，手势进入块内由块接管。
 */
@Composable
private fun DetailBlock(label: String, text: String) {
    val scrollState = rememberScrollState()
    val scope = rememberCoroutineScope()
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = { scope.launch { scrollState.animateScrollTo(0) } },
                enabled = scrollState.canScrollBackward,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
            ) {
                Text(stringResource(R.string.runlog_jump_top), style = MaterialTheme.typography.labelSmall)
            }
            TextButton(
                onClick = { scope.launch { scrollState.animateScrollTo(scrollState.maxValue) } },
                enabled = scrollState.canScrollForward,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
            ) {
                Text(stringResource(R.string.runlog_jump_bottom), style = MaterialTheme.typography.labelSmall)
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 260.dp)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp)),
        ) {
            SelectionContainer {
                Text(
                    text = text,
                    style = LogTextStyle,
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(scrollState)
                        .padding(start = 8.dp, top = 6.dp, bottom = 6.dp, end = 24.dp),
                )
            }
            LogScrollbar(
                scrollState = scrollState,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .width(18.dp)
                    .padding(vertical = 2.dp),
            )
        }
    }
}

/**
 * 明显的可拖动滚动条：粉笔色滑块 + 轨道，拖动按比例映射到 [ScrollState]。
 * Android Compose 没有内置滚动条组件，这里用 Canvas + 拖拽手势自己画。
 */
@Composable
private fun LogScrollbar(scrollState: ScrollState, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val minThumbPx = with(density) { 36.dp.toPx() }
    val trackWidthPx = with(density) { 10.dp.toPx() }
    var trackHeight by remember { mutableIntStateOf(0) }
    var dragging by remember { mutableStateOf(false) }
    val thumbColor = MaterialTheme.colorScheme.primary.copy(alpha = if (dragging) 1f else 0.7f)
    val trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
    Canvas(
        modifier = modifier
            .onSizeChanged { trackHeight = it.height }
            .pointerInput(scrollState) {
                detectDragGestures(
                    onDragStart = { dragging = true },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false },
                ) { change, dragAmount ->
                    change.consume()
                    val max = scrollState.maxValue
                    if (max <= 0 || trackHeight <= 0) return@detectDragGestures
                    val thumb = scrollbarThumbHeight(trackHeight.toFloat(), minThumbPx)
                    val usable = (trackHeight - thumb).coerceAtLeast(1f)
                    scrollState.dispatchRawDelta(dragAmount.y / usable * max)
                }
            },
    ) {
        val max = scrollState.maxValue
        if (max <= 0 || trackHeight <= 0) return@Canvas
        val thumb = scrollbarThumbHeight(trackHeight.toFloat(), minThumbPx)
        val fraction = (scrollState.value.toFloat() / max).coerceIn(0f, 1f)
        val top = fraction * (trackHeight - thumb)
        val left = (size.width - trackWidthPx) / 2f
        val radius = CornerRadius(trackWidthPx / 2f, trackWidthPx / 2f)
        drawRoundRect(
            color = trackColor,
            topLeft = Offset(left, 0f),
            size = Size(trackWidthPx, trackHeight.toFloat()),
            cornerRadius = radius,
        )
        drawRoundRect(
            color = thumbColor,
            topLeft = Offset(left, top),
            size = Size(trackWidthPx, thumb),
            cornerRadius = radius,
        )
    }
}

private fun scrollbarThumbHeight(trackHeight: Float, minThumbPx: Float): Float =
    (trackHeight * 0.22f).coerceAtLeast(minThumbPx).coerceAtMost(trackHeight)
