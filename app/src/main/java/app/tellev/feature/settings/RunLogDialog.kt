package app.tellev.feature.settings

import android.widget.Toast
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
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

/**
 * 运行日志查看页：展示 provider HTTP 调用的环形缓冲（最近 [ProviderCallLog.MAX_ENTRIES] 条，
 * 新的在前）。打开"记录请求与回复内容"后，每条可一键复制发给模型的完整内容和
 * 合并后的回复文本，点条目展开全文（含 SSE 响应原文）。排障入口：设置 → 数据 → 关于 → 运行日志。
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

/** 一条调用：概要行 + 复制输入 / 复制输出；点开看发送内容和原始响应。 */
@Composable
private fun RunLogRow(entry: ProviderCallLog.Entry, expanded: Boolean, onToggle: () -> Unit, onCopy: (String) -> Unit) {
    val detail = entry.detail
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = detail != null, onClick = onToggle)
            .padding(vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = ProviderCallLog.formatLine(entry),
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
                    if (detail.complete && !detail.response.isNullOrEmpty()) {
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

@Composable
private fun CopyButton(label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

/**
 * 可选中复制的全文块；边框圈住正文范围。全文直接展开，滚动交给外层列表（内嵌的限高
 * 滚动块在列表里拖不动，长请求/响应会读不到后半段）。
 */
@Composable
private fun DetailBlock(label: String, text: String) {
    Text(text = label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    SelectionContainer {
        Text(
            text = text,
            style = LogTextStyle,
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp, vertical = 6.dp),
        )
    }
}
