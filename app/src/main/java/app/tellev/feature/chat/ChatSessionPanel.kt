package app.tellev.feature.chat

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.tellev.R
import app.tellev.core.model.ChatSessionSummary

/** 会话列表排序。 */
internal enum class SessionSort { RECENT, CREATED, TITLE }

/** 纯函数，便于单测：按查询过滤 + 按选定键排序。 */
internal fun List<ChatSessionSummary>.arrange(query: String, sort: SessionSort): List<ChatSessionSummary> {
    val trimmed = query.trim()
    val filtered = if (trimmed.isEmpty()) this
    else filter { it.displayTitle.contains(trimmed, ignoreCase = true) }
    return when (sort) {
        SessionSort.RECENT -> filtered.sortedByDescending { it.lastMessageAtMillis }
        SessionSort.CREATED -> filtered.sortedByDescending { it.createdAtMillis }
        SessionSort.TITLE -> filtered.sortedWith(compareBy { it.displayTitle })
    }
}

/** 经典界面与 DSH 抽屉共用的会话管理面板：浏览 / 搜索 / 排序 / 重命名 / 多选批量删除。 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
internal fun ChatSessionSheet(
    sessions: List<ChatSessionSummary>,
    currentSessionId: String?,
    busy: Boolean,
    onOpenSession: (String) -> Unit,
    onRenameSession: (id: String, title: String) -> Unit,
    onDeleteSessions: (ids: List<String>) -> Unit,
    onNewSession: () -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var query by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf(SessionSort.RECENT) }
    var manageMode by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var renamingId by rememberSaveable { mutableStateOf<String?>(null) }
    var sortMenuOpen by remember { mutableStateOf(false) }
    var menuOpenFor by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) { onRefresh() }
    LaunchedEffect(sessions) {
        val ids = sessions.map { it.id }.toSet()
        selected = selected.filter { it in ids }
    }
    val visible = sessions.arrange(query, sort)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = null,
    ) {
        Column(modifier = Modifier.fillMaxHeight(0.92f)) {
            Surface(tonalElevation = 3.dp) {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(56.dp)
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (!manageMode) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.chat_sessions),
                                    style = MaterialTheme.typography.titleLarge,
                                )
                                Text(
                                    text = stringResource(R.string.chat_session_count, sessions.size),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Box {
                                IconButton(onClick = { sortMenuOpen = true }) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.Sort,
                                        contentDescription = stringResource(R.string.chat_session_sort),
                                    )
                                }
                                DropdownMenu(expanded = sortMenuOpen, onDismissRequest = { sortMenuOpen = false }) {
                                    SessionSort.entries.forEach { option ->
                                        DropdownMenuItem(
                                            text = {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    if (sort == option) {
                                                        Icon(
                                                            Icons.Default.Check,
                                                            contentDescription = null,
                                                            modifier = Modifier.size(16.dp),
                                                            tint = MaterialTheme.colorScheme.primary,
                                                        )
                                                    } else {
                                                        Box(modifier = Modifier.size(16.dp))
                                                    }
                                                    Text(
                                                        text = stringResource(sortLabel(option)),
                                                        modifier = Modifier.padding(start = 8.dp),
                                                    )
                                                }
                                            },
                                            onClick = {
                                                sort = option
                                                sortMenuOpen = false
                                            },
                                        )
                                    }
                                }
                            }
                            TextButton(onClick = { manageMode = true }) {
                                Text(stringResource(R.string.chat_session_manage))
                            }
                            IconButton(onClick = onNewSession) {
                                Icon(Icons.Default.Add, contentDescription = stringResource(R.string.chat_new_session))
                            }
                        } else {
                            Text(
                                text = stringResource(R.string.chat_session_selected, selected.size),
                                style = MaterialTheme.typography.titleLarge,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = {
                                    selected = if (selected.size == visible.size) emptyList()
                                    else visible.map { it.id }
                                },
                            ) {
                                Text(stringResource(R.string.chat_session_select_all))
                            }
                            TextButton(onClick = { manageMode = false; selected = emptyList() }) {
                                Text(stringResource(R.string.chat_session_done))
                            }
                        }
                    }
                    if (busy) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                placeholder = { Text(stringResource(R.string.chat_drawer_search_sessions)) },
            )
            if (visible.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 48.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        Icons.Outlined.Forum,
                        contentDescription = null,
                        modifier = Modifier.size(40.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(R.string.chat_drawer_no_sessions),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
            } else {
                LazyColumn(modifier = Modifier.weight(1f)) {
                    items(visible, key = { it.id }) { session ->
                        val isSelected = session.id in selected
                        val isCurrent = session.id == currentSessionId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 72.dp)
                                .combinedClickable(
                                    onClick = {
                                        if (manageMode) {
                                            selected =
                                                if (isSelected) selected - session.id else selected + session.id
                                        } else onOpenSession(session.id)
                                    },
                                    onLongClick = {
                                        if (!manageMode) {
                                            manageMode = true
                                            selected = selected + session.id
                                        }
                                    },
                                )
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (manageMode) {
                                Checkbox(checked = isSelected, onCheckedChange = { checked ->
                                    selected = if (checked) selected + session.id else selected - session.id
                                })
                                Box(modifier = Modifier.width(4.dp))
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = session.displayTitle,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = if (isCurrent) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Row(
                                    modifier = Modifier.padding(top = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (isCurrent) {
                                        Text(
                                            text = stringResource(R.string.chat_session_current),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier
                                                .background(
                                                    MaterialTheme.colorScheme.primaryContainer,
                                                    RoundedCornerShape(6.dp),
                                                )
                                                .padding(horizontal = 6.dp, vertical = 1.dp),
                                        )
                                        Box(modifier = Modifier.width(6.dp))
                                    }
                                    Text(
                                        text = sessionMetaLine(session),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Text(
                                text = sessionListTime(session.lastMessageAtMillis),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 12.dp),
                            )
                            if (!manageMode) {
                                Box {
                                    IconButton(
                                        onClick = { menuOpenFor = session.id },
                                        modifier = Modifier.size(28.dp),
                                    ) {
                                        Icon(
                                            Icons.Default.MoreVert,
                                            contentDescription = stringResource(R.string.chat_session_more),
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                    DropdownMenu(
                                        expanded = menuOpenFor == session.id,
                                        onDismissRequest = { menuOpenFor = null },
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.chat_rename_session)) },
                                            onClick = {
                                                renamingId = session.id
                                                menuOpenFor = null
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.chat_delete_session)) },
                                            onClick = {
                                                menuOpenFor = null
                                                onDeleteSessions(listOf(session.id))
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (manageMode) {
                Surface(tonalElevation = 3.dp) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = {
                            selected = if (selected.size == visible.size) emptyList() else visible.map { it.id }
                        }) {
                            Text(stringResource(R.string.chat_session_select_all))
                        }
                        Button(
                            onClick = {
                                onDeleteSessions(selected.toList())
                                selected = emptyList()
                            },
                            enabled = selected.isNotEmpty(),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(stringResource(R.string.chat_session_delete_selected, selected.size))
                        }
                    }
                }
            }
        }
    }

    renamingId?.let { id ->
        val original = sessions.firstOrNull { it.id == id }?.title.orEmpty()
        var text by rememberSaveable(id) { mutableStateOf(original) }
        AlertDialog(
            onDismissRequest = { renamingId = null },
            title = { Text(stringResource(R.string.chat_rename_session)) },
            text = {
                Column {
                    Text(
                        text = stringResource(R.string.chat_rename_session_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        singleLine = true,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = text.trim().isNotEmpty(),
                    onClick = {
                        onRenameSession(id, text)
                        renamingId = null
                    },
                ) {
                    Text(stringResource(R.string.chat_session_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { renamingId = null }) {
                    Text(stringResource(R.string.chat_cancel))
                }
            },
        )
    }
}

@Composable
private fun sortLabel(sort: SessionSort): Int = when (sort) {
    SessionSort.RECENT -> R.string.chat_session_sort_recent
    SessionSort.CREATED -> R.string.chat_session_sort_created
    SessionSort.TITLE -> R.string.chat_session_sort_title
}

/** 元信息行：「32 条消息 · 184 KB · 创建于 2026-12-01 09:30:00 · 修改于 …」，未知项直接省略。 */
@Composable
private fun sessionMetaLine(session: ChatSessionSummary): String {
    val context = LocalContext.current
    val parts = mutableListOf<String>()
    if (session.messageCount >= 0) {
        parts += context.getString(R.string.chat_session_meta_messages, session.messageCount)
    }
    if (session.fileSizeBytes > 0) {
        parts += android.text.format.Formatter.formatShortFileSize(context, session.fileSizeBytes)
    }
    if (session.createdAtMillis > 0) {
        parts += context.getString(R.string.chat_session_meta_created, sessionTimestamp(session.createdAtMillis))
    }
    // 创建后没怎么动过的会话两个时间几乎相同（开场白处理也会在一两分钟内重写文件），
    // 修改时间至少要比创建晚 10 分钟才单独显示
    val modifiedLater = session.modifiedAtMillis - session.createdAtMillis >= 600_000L
    if (session.modifiedAtMillis > 0 && (modifiedLater || session.createdAtMillis <= 0L)) {
        parts += context.getString(R.string.chat_session_meta_modified, sessionTimestamp(session.modifiedAtMillis))
    }
    return parts.joinToString(" · ")
}

/** 精确到秒的时间戳，如 2026-12-06 07:22:31。 */
private fun sessionTimestamp(millis: Long): String =
    java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        .format(java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault()))

/** 列表右侧时间：精确到秒；当年省略年份，跨年带完整日期。 */
@Composable
private fun sessionListTime(millis: Long): String {
    if (millis <= 0L) return ""
    val time = java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault())
    val pattern = if (time.year == java.time.LocalDate.now().year) "MM-dd HH:mm:ss" else "yyyy-MM-dd HH:mm:ss"
    return java.time.format.DateTimeFormatter.ofPattern(pattern).format(time)
}
