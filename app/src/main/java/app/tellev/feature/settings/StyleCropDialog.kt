package app.tellev.feature.settings

import android.graphics.Bitmap
import android.net.Uri
import android.util.Size
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.tellev.R
import app.tellev.core.media.CropRect
import app.tellev.core.media.computeCropResize
import app.tellev.core.media.hitHandle
import app.tellev.core.media.initialRect
import app.tellev.core.media.normalizeSquare
import app.tellev.core.media.toBitmapPixels
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * 风格图裁剪对话框（移植 plugin openStyleImageCrop / computeCropResize / applyStyleCrop）：
 * 图片 Fit 居中，选框初始为居中 80% 正方形；「自由 / 1:1」两种比例，锁定时只留四角把手；
 * 确认后选框（显示坐标）映射回位图坐标裁出并压成 ≤512px 的 data URL 交给 [onCropped]；
 * 「跳过，用原图」由调用方走原有 [MediaStyleImage.decodeToDataUrl] 整图直存。
 * 几何纯函数见 core/media/StyleCropGeometry.kt。
 */
@Composable
internal fun StyleCropDialog(
    uri: Uri,
    aspectLocked: Boolean,
    onAspectChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
    onSkip: () -> Unit,
    onCropped: (String) -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(uri) {
        bitmap = withContext(Dispatchers.IO) { MediaStyleImage.decodeForCrop(context, uri) }
    }

    // 舞台尺寸由 onSizeChanged 回填；显示尺寸 = 位图 Fit 进舞台
    var stageSize by remember { mutableStateOf(Size(0, 0)) }
    val bmp = bitmap
    val display = remember(bmp, stageSize) {
        if (bmp == null || stageSize.width == 0 || stageSize.height == 0) null
        else {
            val scale = minOf(stageSize.width.toFloat() / bmp.width, stageSize.height.toFloat() / bmp.height)
            Size((bmp.width * scale).roundToInt().coerceAtLeast(1), (bmp.height * scale).roundToInt().coerceAtLeast(1))
        }
    }
    var rect by remember { mutableStateOf<CropRect?>(null) }
    // 显示尺寸就绪后给居中 80% 正方形（plugin openStyleImageCrop 的 img.onload 时序）
    LaunchedEffect(display) {
        val d = display ?: return@LaunchedEffect
        if (rect == null) rect = initialRect(d.width.toFloat(), d.height.toFloat())
    }
    var exportFailed by remember { mutableStateOf(false) }

    Dialog(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
            // 标题行：标题 + 自由/1:1 切换 + 关闭
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp, top = 8.dp),
            ) {
                Text(
                    stringResource(R.string.mediagen_crop_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                FilterChip(
                    selected = !aspectLocked,
                    onClick = { onAspectChange(false) },
                    label = { Text(stringResource(R.string.mediagen_crop_free)) },
                )
                Spacer(Modifier.width(8.dp))
                FilterChip(
                    selected = aspectLocked,
                    onClick = {
                        onAspectChange(true)
                        val d = display ?: return@FilterChip
                        // 切 1:1：选框就地归正（plugin setStyleCropAspect）
                        rect = rect?.let { normalizeSquare(it, d.width.toFloat(), d.height.toFloat()) }
                    },
                    label = { Text("1:1") },
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.setimg_cancel))
                }
            }
            // 舞台：图片按显示尺寸精确摆放，选框覆盖层与其共用本地坐标系
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(420.dp)
                    .onSizeChanged { stageSize = Size(it.width, it.height) },
                contentAlignment = Alignment.Center,
            ) {
                val d = display
                if (bmp != null && d != null) {
                    // 显示尺寸（px）转 dp：图片框精确等于 Fit 后的显示大小，选框覆盖层共用其本地坐标
                    val wDp = with(density) { d.width.toFloat().toDp() }
                    val hDp = with(density) { d.height.toFloat().toDp() }
                    Box(Modifier.size(wDp, hDp)) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.FillBounds,
                            modifier = Modifier.fillMaxSize(),
                        )
                        rect?.let { r ->
                            CropRectOverlay(
                                rect = r,
                                aspectLocked = aspectLocked,
                                onRectChange = {
                                    rect = it
                                    exportFailed = false
                                },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                } else {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                }
            }
            // 底部操作行：跳过（原图直存）/ 取消 / 确认裁剪
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TextButton(onClick = onSkip) { Text(stringResource(R.string.mediagen_crop_skip)) }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.setimg_cancel)) }
                TextButton(
                    enabled = bmp != null && rect != null && display != null,
                    onClick = {
                        val b = bmp ?: return@TextButton
                        val r = rect ?: return@TextButton
                        val d = display ?: return@TextButton
                        val px = toBitmapPixels(r, b.width, b.height, d.width.toFloat(), d.height.toFloat())
                        val url = MediaStyleImage.cropToDataUrl(b, px.sx, px.sy, px.sw, px.sh)
                        if (url == null) {
                            exportFailed = true
                        } else {
                            onCropped(url)
                        }
                    },
                ) { Text(stringResource(R.string.mediagen_crop_confirm)) }
            }
            if (exportFailed) {
                Text(
                    stringResource(R.string.mediagen_crop_failed),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(start = 16.dp, bottom = 12.dp),
                )
            }
        }
    }
}

/**
 * 选框覆盖层：拖动平移/伸缩（触摸半径 20dp > 视觉把手 6dp），画框外压暗、白描边、
 * 三分辅助线与把手圆点（1:1 时只有四角把手，与 plugin 的把手显隐一致）。
 */
@Composable
private fun CropRectOverlay(
    rect: CropRect,
    aspectLocked: Boolean,
    onRectChange: (CropRect) -> Unit,
    modifier: Modifier = Modifier,
) {
    val handleRadius = with(LocalDensity.current) { 20.dp.toPx() }
    var dragStart by remember { mutableStateOf<CropRect?>(null) }
    var dragDir by remember { mutableStateOf("") }
    Box(
        modifier
            .pointerInput(aspectLocked, handleRadius) {
                detectDragGestures(
                    onDragStart = { pos ->
                        dragStart = rect
                        dragDir = hitHandle(pos.x, pos.y, rect, handleRadius, aspectLocked) ?: ""
                    },
                    onDrag = { change, amount ->
                        change.consume()
                        val start = dragStart ?: return@detectDragGestures
                        if (dragDir.isEmpty()) return@detectDragGestures
                        onRectChange(
                            computeCropResize(start, dragDir, amount.x, amount.y, size.width.toFloat(), size.height.toFloat(), aspectLocked),
                        )
                    },
                    onDragEnd = { dragStart = null },
                    onDragCancel = { dragStart = null },
                )
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val r = Rect(rect.x, rect.y, rect.x + rect.w, rect.y + rect.h)
            // 框外压暗（EvenOdd 挖洞）
            val dim = Path().apply {
                fillType = PathFillType.EvenOdd
                addRect(Rect(Offset.Zero, size))
                addRect(r)
            }
            drawPath(dim, Color(0x88000000))
            drawRect(Color.White, topLeft = r.topLeft, size = r.size, style = Stroke(1.dp.toPx()))
            // 三分辅助线
            val guide = Color.White.copy(alpha = 0.4f)
            for (i in 1..2) {
                val fx = r.left + r.width * i / 3f
                val fy = r.top + r.height * i / 3f
                drawLine(guide, Offset(fx, r.top), Offset(fx, r.bottom), strokeWidth = 1f)
                drawLine(guide, Offset(r.left, fy), Offset(r.right, fy), strokeWidth = 1f)
            }
            // 把手：四角恒有；边中点仅自由比例
            val knobRadius = 6.dp.toPx()
            val knobs = buildList {
                add(Offset(r.left, r.top))
                add(Offset(r.right, r.top))
                add(Offset(r.left, r.bottom))
                add(Offset(r.right, r.bottom))
                if (!aspectLocked) {
                    add(Offset(r.center.x, r.top))
                    add(Offset(r.center.x, r.bottom))
                    add(Offset(r.left, r.center.y))
                    add(Offset(r.right, r.center.y))
                }
            }
            knobs.forEach { drawCircle(Color.White, knobRadius, it) }
        }
    }
}
