package app.tellev.feature.chat

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.OndemandVideo
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.tellev.R
import app.tellev.core.media.MEDIA_TYPE_VIDEO
import app.tellev.core.wechat.WechatMediaFiles
import app.tellev.core.media.MediaGenStatus
import app.tellev.core.media.MediaRecord
import coil.compose.AsyncImage
import coil.size.SizeResolver
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

/**
 * Fullscreen media preview (plugin media preview modal, rewritten as a Material 3 fullscreen
 * dialog): floors newest→oldest, per-floor copy/regenerate actions, meta row with style badge /
 * timestamp / dual prompt copy, declare above the media, plus the「只看未生成/失败」filter whose
 * entries include record-less dormant tags (retry creates the slot).
 * The gallery tab remains reachable regardless of which phone provider is active.
 */
@Composable
fun MediaPreviewScreen(
    model: MediaPreviewModel?,
    tab: Int,
    onTabChange: (Int) -> Unit,
    pendingOnly: Boolean,
    onPendingOnlyChange: (Boolean) -> Unit,
    dataRoot: File,
    videoDefaultSound: Boolean,
    regeneratingIds: Set<String>,
    floorRegenBusy: Set<String>,
    snackbarHostState: SnackbarHostState,
    onRetryPending: (MediaPreviewItem.Pending) -> Unit,
    onRegenerateFloor: (MediaPreviewFloor) -> Unit,
    onCopyFloor: (MediaPreviewFloor) -> Unit,
    sessionId: String?,
    sessionMedia: List<MediaRecord>,
    onClose: () -> Unit,
) {
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize()) {
            // Scaffold 的 snackbarHost 在 Dialog 窗口里会被定位到屏幕外（实测只露出一条边），
            // 反馈提示改为手动浮层：贴在内容上方居中，列表/图库都可见。
            Box(modifier = Modifier.fillMaxSize()) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(start = 16.dp, end = 4.dp),
                    ) {
                        Text(
                            stringResource(R.string.mediagen_preview),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Spacer(Modifier.weight(1f))
                        PendingOnlyFilter(
                            checked = pendingOnly,
                            retryableCount = model?.retryableCount ?: 0,
                            enabled = tab == 0,
                            onChange = onPendingOnlyChange,
                        )
                        IconButton(onClick = onClose) {
                            Icon(Icons.Filled.Close, contentDescription = null)
                        }
                    }
                    if (sessionId != null) TabRow(selectedTabIndex = tab) {
                        Tab(selected = tab == 0, onClick = { onTabChange(0) }, text = {
                            Text(stringResource(R.string.mediagen_preview))
                        })
                        Tab(selected = tab == 1, onClick = { onTabChange(1) }, text = {
                            Text(stringResource(R.string.mediagen_gallery))
                        })
                    }
                    if (tab == 0 || sessionId == null) {
                        PreviewList(
                            model = model,
                            pendingOnly = pendingOnly,
                            dataRoot = dataRoot,
                            videoDefaultSound = videoDefaultSound,
                            regeneratingIds = regeneratingIds,
                            floorRegenBusy = floorRegenBusy,
                            snackbarHostState = snackbarHostState,
                            onRetryPending = onRetryPending,
                            onRegenerateFloor = onRegenerateFloor,
                            onCopyFloor = onCopyFloor,
                        )
                    } else {
                        app.tellev.feature.plugins.GalleryModule("chat/media", sessionId, "story", onClose) { album, delete ->
                            val byId = remember(sessionMedia) { sessionMedia.associateBy { it.id } }
                            val entries = remember(album) { album.entries.associateBy { it.recordId } }
                            GalleryTab(
                                sessionMedia = album.entries.mapNotNull { byId[it.recordId]?.takeIf { record -> record.relativePath == it.path } },
                                dataRoot = dataRoot,
                                videoDefaultSound = videoDefaultSound,
                                onDeleteMedia = { rows -> delete(rows.mapNotNull { entries[it.id] }) },
                            )
                        }
                    }
                }
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 32.dp),
                )
            }
        }
    }
}

@Composable
private fun PendingOnlyFilter(
    checked: Boolean,
    retryableCount: Int,
    enabled: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.clickable(enabled = enabled) { onChange(!checked) },
    ) {
        Checkbox(checked = checked, onCheckedChange = { onChange(it) }, enabled = enabled)
        Text(
            stringResource(R.string.mediagen_preview_only_pending),
            style = MaterialTheme.typography.bodyMedium,
        )
        if (retryableCount > 0) {
            Text(
                " ($retryableCount)",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Preview list (floor groups)
// ---------------------------------------------------------------------------

@Composable
private fun PreviewList(
    model: MediaPreviewModel?,
    pendingOnly: Boolean,
    dataRoot: File,
    videoDefaultSound: Boolean,
    regeneratingIds: Set<String>,
    floorRegenBusy: Set<String>,
    snackbarHostState: SnackbarHostState,
    onRetryPending: (MediaPreviewItem.Pending) -> Unit,
    onRegenerateFloor: (MediaPreviewFloor) -> Unit,
    onCopyFloor: (MediaPreviewFloor) -> Unit,
) {
    var lightbox by remember { mutableStateOf<MediaRecord?>(null) }
    // 过滤态只显示有未落地条目的楼层（原版 unfulfilled 视图不含楼层分隔行空架）。
    val visibleFloors = if (pendingOnly) {
        model?.floors?.filter { it.pending.isNotEmpty() } ?: emptyList()
    } else {
        model?.floors ?: emptyList()
    }
    if (visibleFloors.isEmpty()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(48.dp))
            Text(
                stringResource(
                    if (pendingOnly) R.string.mediagen_preview_pending_empty
                    else R.string.mediagen_preview_empty
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            for (floor in visibleFloors) {
                item(key = "floor:${floor.messageId}") {
                    FloorSection(
                        floor = floor,
                        pendingOnly = pendingOnly,
                        dataRoot = dataRoot,
                        regeneratingIds = regeneratingIds,
                        floorRegenBusy = floorRegenBusy,
                        snackbarHostState = snackbarHostState,
                        onRetryPending = onRetryPending,
                        onRegenerateFloor = onRegenerateFloor,
                        onCopyFloor = onCopyFloor,
                        onOpenLightbox = { lightbox = it },
                    )
                }
            }
        }
    }
    lightbox?.let { record ->
        MediaLightbox(
            record = record,
            dataRoot = dataRoot,
            defaultSound = videoDefaultSound,
            onDismiss = { lightbox = null },
        )
    }
}

@Composable
private fun FloorSection(
    floor: MediaPreviewFloor,
    pendingOnly: Boolean,
    dataRoot: File,
    regeneratingIds: Set<String>,
    floorRegenBusy: Set<String>,
    snackbarHostState: SnackbarHostState,
    onRetryPending: (MediaPreviewItem.Pending) -> Unit,
    onRegenerateFloor: (MediaPreviewFloor) -> Unit,
    onCopyFloor: (MediaPreviewFloor) -> Unit,
    onOpenLightbox: (MediaRecord) -> Unit,
) {
    // 最新楼也标楼层号（用户反馈「看不出是哪一层回复的图」）：最新 · 第 N 楼
    val label = if (floor.isLatest) {
        stringResource(R.string.mediagen_preview_latest) + " · " +
            stringResource(R.string.mediagen_preview_floor, floor.index.toString())
    } else {
        stringResource(R.string.mediagen_preview_floor_media, floor.index)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
        )
        Spacer(Modifier.width(8.dp))
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            thickness = 2.dp,
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.4f),
        )
        Spacer(Modifier.width(4.dp))
        IconButton(onClick = { onCopyFloor(floor) }) {
            Icon(
                Icons.Filled.ContentCopy,
                contentDescription = stringResource(R.string.mediagen_preview_floor_copy),
                modifier = Modifier.size(18.dp),
            )
        }
        // 楼层重生只对已落地媒体有意义；过滤态走条目自己的重试。
        val busy = floor.messageId in floorRegenBusy
        if (!pendingOnly) {
            IconButton(enabled = !busy && floor.done.isNotEmpty(), onClick = { onRegenerateFloor(floor) }) {
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Icon(
                        Icons.Filled.Refresh,
                        contentDescription = stringResource(R.string.mediagen_preview_floor_regen),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
    if (pendingOnly) {
        if (floor.pending.isEmpty()) return
        for (item in floor.pending) {
            PendingEntryCard(item = item, onRetry = onRetryPending)
        }
    } else {
        if (floor.done.isEmpty()) return
        for (item in floor.done) {
            DoneMediaRow(
                item = item,
                dataRoot = dataRoot,
                regenerating = item.record.id in regeneratingIds,
                snackbarHostState = snackbarHostState,
                onOpen = onOpenLightbox,
            )
        }
    }
}

@Composable
private fun DoneMediaRow(
    item: MediaPreviewItem.Done,
    dataRoot: File,
    regenerating: Boolean,
    snackbarHostState: SnackbarHostState,
    onOpen: (MediaRecord) -> Unit,
) {
    val record = item.record
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        // Meta row: 第 N 张 · style badge · timestamp · copy-final / copy-raw (plugin preview-media-time)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.mediagen_preview_seq, item.seq),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
            )
            record.prefixName?.takeIf { it.isNotBlank() }?.let { badge ->
                Spacer(Modifier.width(6.dp))
                StyleBadge(badge)
            }
            val time = remember(record.createdAtMillis) {
                mediaTimeFormatter.format(Instant.ofEpochMilli(record.createdAtMillis).atZone(ZoneId.systemDefault()))
            }
            Spacer(Modifier.width(6.dp))
            Text(
                time,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            Spacer(Modifier.weight(1f))
            IconButton(
                onClick = {
                    clipboard.setText(AnnotatedString(record.finalPrompt.ifBlank { record.rawPrompt }))
                    scope.launch { snackbarHostState.showSnackbar(ctx.getString(R.string.mediagen_copied_final)) }
                },
                enabled = record.rawPrompt.isNotBlank(),
            ) {
                Icon(
                    Icons.Filled.ContentCopy,
                    contentDescription = stringResource(R.string.mediagen_copy_final_prompt),
                    modifier = Modifier.size(16.dp),
                )
            }
            IconButton(
                onClick = {
                    clipboard.setText(AnnotatedString(record.rawPrompt))
                    scope.launch { snackbarHostState.showSnackbar(ctx.getString(R.string.mediagen_copied_raw)) }
                },
                enabled = record.rawPrompt.isNotBlank(),
            ) {
                Icon(
                    Icons.Filled.Code,
                    contentDescription = stringResource(R.string.mediagen_copy_raw_prompt),
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        // 描述跟随正文观感（正文色、正文字号），不再用弱化的灰色小字。
        record.declare?.takeIf { it.isNotBlank() }?.let { declare ->
            Text(
                declare,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(bottom = 4.dp),
            )
        }
        MediaBox(
            record = record,
            dataRoot = dataRoot,
            regenerating = regenerating,
            onOpen = { onOpen(record) },
        )
    }
}

@Composable
internal fun MediaBox(
    record: MediaRecord,
    dataRoot: File,
    regenerating: Boolean = false,
    onOpen: () -> Unit,
) {
    val file = remember(record.relativePath, dataRoot) {
        record.relativePath?.takeIf { it.isNotBlank() }?.let { rel ->
            WechatMediaFiles.resolve(dataRoot, rel)?.takeIf { f -> f.isFile }
        }
    }
    val isVideo = record.mediaType == MEDIA_TYPE_VIDEO
    val poster = remember(record.posterPath, dataRoot) {
        record.posterPath?.takeIf { it.isNotBlank() }?.let { rel ->
            WechatMediaFiles.resolve(dataRoot, rel)?.takeIf { f -> f.isFile }
        }
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !regenerating && file != null, onClick = onOpen),
    ) {
        if (file == null) {
            Box(
                modifier = Modifier.fillMaxWidth().height(120.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(R.string.mediagen_media_slot_pending),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else if (isVideo) {
            AsyncImage(
                model = poster ?: file,
                contentDescription = record.rawPrompt,
                contentScale = ContentScale.FillWidth,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(8.dp)
                    .clip(RoundedCornerShape(8.dp)),
            )
            Icon(
                Icons.Filled.PlayArrow,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.9f),
                modifier = Modifier.align(Alignment.Center).size(48.dp),
            )
        } else {
            // 与正文气泡里的图同款观感：8dp 边距 + 8dp 圆角。
            PreviewImage(
                file = file,
                contentDescription = record.rawPrompt,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(8.dp)
                    .clip(RoundedCornerShape(8.dp)),
            )
        }
        if (regenerating) RegenOverlay()
    }
}

/** Full-width image at the original aspect ratio with the bubble's decode budget. */
@Composable
private fun PreviewImage(file: File, contentDescription: String?, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val decodeWidth = context.resources.displayMetrics.widthPixels
    val budget = coil.size.Size(decodeWidth, decodeWidth * 2)
    AsyncImage(
        model = coil.request.ImageRequest.Builder(context)
            .data(file)
            .size(SizeResolver(budget))
            .build(),
        contentDescription = contentDescription,
        contentScale = ContentScale.FillWidth,
        modifier = modifier,
    )
}

@Composable
private fun StyleBadge(name: String) {
    Text(
        name,
        style = MaterialTheme.typography.labelSmall,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp))
            .padding(horizontal = 6.dp, vertical = 1.dp),
    )
}

// ---------------------------------------------------------------------------
// Pending / failed entries (「只看未生成/失败」filter)
// ---------------------------------------------------------------------------

@Composable
private fun PendingEntryCard(
    item: MediaPreviewItem.Pending,
    onRetry: (MediaPreviewItem.Pending) -> Unit,
) {
    val failed = item.kind == MediaPreviewItemKind.FAILED
    val borderColor = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outlineVariant
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        item.declare?.takeIf { it.isNotBlank() }?.let { declare ->
            Text(
                declare,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(bottom = 2.dp),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (failed) {
                        Modifier.border(1.dp, borderColor, RoundedCornerShape(8.dp))
                    } else {
                        // Dashed outline for pending/generating (plugin preview-pending-card).
                        Modifier.drawBehind {
                            val stroke = Stroke(
                                width = 1.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 6.dp.toPx())),
                            )
                            drawRoundRect(
                                color = borderColor,
                                cornerRadius = CornerRadius(8.dp.toPx()),
                                style = stroke,
                            )
                        }
                    },
                )
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            Icon(
                if (item.mediaType == MEDIA_TYPE_VIDEO) Icons.Filled.OndemandVideo else Icons.Filled.Image,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.mediagen_preview_pending_seq, item.seq),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        kindLabel(item.kind),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        stringResource(
                            if (item.mediaType == MEDIA_TYPE_VIDEO) R.string.mediagen_tag_video
                            else R.string.mediagen_tag_image
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    item.rawPrompt.take(300),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
                if (failed && !item.error.isNullOrBlank()) {
                    Text(
                        "⚠ " + item.error.take(200),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            if (item.kind == MediaPreviewItemKind.GENERATING) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            } else {
                IconButton(onClick = { onRetry(item) }) {
                    Icon(
                        Icons.Filled.Refresh,
                        contentDescription = stringResource(R.string.mediagen_retry_title),
                        tint = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun kindLabel(kind: MediaPreviewItemKind): String = when (kind) {
    MediaPreviewItemKind.PENDING -> stringResource(R.string.mediagen_kind_pending)
    MediaPreviewItemKind.FAILED -> stringResource(R.string.mediagen_kind_failed)
    MediaPreviewItemKind.GENERATING -> stringResource(R.string.mediagen_kind_generating)
}

// ---------------------------------------------------------------------------
// Library tab (current session's records, live)
// ---------------------------------------------------------------------------

@Composable
private fun GalleryTab(
    sessionMedia: List<MediaRecord>,
    dataRoot: File,
    videoDefaultSound: Boolean,
    onDeleteMedia: (List<MediaRecord>) -> Unit,
) {
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var lightbox by remember { mutableStateOf<MediaRecord?>(null) }
    // 最新生成的排前面，方便刚出的图直接可见。
    val done = sessionMedia
        .filter { it.status == MediaGenStatus.DONE && WechatMediaFiles.owned(it.relativePath.orEmpty()) }
    if (done.isEmpty()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(48.dp))
            Text(
                stringResource(R.string.mediagen_gallery_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    } else {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 16.dp),
            ) {
                TextButton(onClick = {
                    selected = if (selected.size == done.size) emptySet() else done.map { it.id }.toSet()
                }) { Text(stringResource(R.string.mediagen_select_all)) }
                Spacer(Modifier.weight(1f))
                TextButton(
                    enabled = selected.isNotEmpty(),
                    onClick = {
                        onDeleteMedia(done.filter { it.id in selected })
                        selected = emptySet()
                    },
                ) { Text(stringResource(R.string.mediagen_delete_selected)) }
            }
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(done, key = { it.id }) { record ->
                    val isSelected = record.id in selected
                    Column(modifier = Modifier.padding(4.dp)) {
                        // Tap previews (lightbox); the checkbox is the only selection input.
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(110.dp)
                                .clickable { lightbox = record },
                        ) {
                            GalleryThumb(record = record, dataRoot = dataRoot, modifier = Modifier.fillMaxSize())
                            if (record.mediaType == MEDIA_TYPE_VIDEO) {
                                Icon(
                                    Icons.Filled.PlayArrow,
                                    contentDescription = null,
                                    tint = Color.White.copy(alpha = 0.9f),
                                    modifier = Modifier.align(Alignment.Center).size(32.dp),
                                )
                            }
                        }
                        // 底部信息：勾选框 + 风格名（如有）+ 文件大小 + 创建时间。
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = isSelected, onCheckedChange = {
                                selected = if (it) selected + record.id else selected - record.id
                            })
                            Column(modifier = Modifier.weight(1f)) {
                                record.prefixName?.takeIf { it.isNotBlank() }?.let { badge ->
                                    Text(
                                        text = badge,
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                val meta = remember(record.relativePath, record.createdAtMillis) {
                                    val file = record.relativePath?.let { rel ->
                                        WechatMediaFiles.resolve(dataRoot, rel)?.takeIf { f -> f.isFile }
                                    }
                                    buildString {
                                        file?.let { append(formatMediaSize(it.length())) }
                                        if (isNotEmpty()) append(" · ")
                                        append(
                                            mediaTimeFormatter.format(
                                                Instant.ofEpochMilli(record.createdAtMillis)
                                                    .atZone(ZoneId.systemDefault())
                                            )
                                        )
                                    }
                                }
                                Text(
                                    text = meta,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    lightbox?.let { record ->
        MediaLightbox(
            record = record,
            dataRoot = dataRoot,
            defaultSound = videoDefaultSound,
            onDismiss = { lightbox = null },
        )
    }
}

/** Gallery cell thumbnail: the poster frame for videos, the file itself for images. */
@Composable
private fun GalleryThumb(record: MediaRecord, dataRoot: File, modifier: Modifier = Modifier) {
    val file = remember(record.relativePath, record.posterPath) {
        val rel = record.posterPath?.takeIf { it.isNotBlank() && record.mediaType == MEDIA_TYPE_VIDEO }
            ?: record.relativePath
        rel?.let { WechatMediaFiles.resolve(dataRoot, it)?.takeIf { f -> f.isFile } }
    }
    if (file == null) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Text(
                stringResource(R.string.mediagen_media_slot_pending),
                style = MaterialTheme.typography.labelSmall,
            )
        }
    } else {
        AsyncImage(
            model = file,
            contentDescription = record.rawPrompt,
            contentScale = ContentScale.Crop,
            modifier = modifier,
        )
    }
}

private val mediaTimeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

/** Grid cell meta text: compact file size, e.g. `312 B` / `148.3 KB` / `2.05 MB`. */
private fun formatMediaSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
    else -> String.format(java.util.Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
}
