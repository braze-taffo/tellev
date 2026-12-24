package app.tellev.feature.chat

import android.widget.VideoView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.tellev.R
import app.tellev.core.media.MEDIA_TYPE_VIDEO
import app.tellev.core.media.MediaRecord
import coil.compose.AsyncImage
import coil.request.ImageRequest
import java.io.File

/**
 * 全屏图片查看：单击关闭（与正文一致）、双指捏合缩放（1x–6x）、放大后拖动、双击在 1x/2.5x 间切换。
 * 正文气泡图与 MediaLightbox（媒体预览/微信聊天/朋友圈/头像放大）共用，保证全 App 一致的放大体验。
 */
@Composable
internal fun FullscreenImageViewer(
    imageRequest: ImageRequest,
    contentDescription: String?,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        var scale by remember { mutableFloatStateOf(1f) }
        var offset by remember { mutableStateOf(Offset.Zero) }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable { onDismiss() },
            contentAlignment = Alignment.Center,
        ) {
            AsyncImage(
                model = imageRequest,
                contentDescription = contentDescription,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    }
                    .pointerInput(Unit) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            scale = (scale * zoom).coerceIn(1f, 6f)
                            offset = if (scale > 1f) offset + pan else Offset.Zero
                        }
                    }
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onTap = { onDismiss() },
                            onDoubleTap = {
                                if (scale > 1f) {
                                    scale = 1f
                                    offset = Offset.Zero
                                } else {
                                    scale = 2.5f
                                }
                            },
                        )
                    },
            )
        }
    }
}

/**
 * Fullscreen media viewer shared by chat bubbles, the gallery and the wechat module:
 * images open the same tap-to-close zoomable viewer as chat bubbles; video keeps the
 * looping VideoView. Video starts muted unless [defaultSound]; the speaker button
 * toggles sound on a user gesture.
 */
@Composable
fun MediaLightbox(
    record: MediaRecord,
    dataRoot: File,
    defaultSound: Boolean,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val file = remember(record.relativePath) {
            record.relativePath?.takeIf { it.isNotBlank() }?.let { rel ->
                dataRoot.resolve(rel).takeIf { it.isFile }
            }
        }
        if (file == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable { onDismiss() },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(R.string.mediagen_media_slot_pending),
                    modifier = Modifier.padding(32.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        } else if (record.mediaType == MEDIA_TYPE_VIDEO) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable { onDismiss() },
                contentAlignment = Alignment.Center,
            ) {
                VideoPlayer(
                    file = file,
                    initiallyMuted = !defaultSound,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else {
            // 全屏查看不做解码预算：捏合放大后小图会糊，按原始尺寸解码。
            FullscreenImageViewer(
                imageRequest = ImageRequest.Builder(context).data(file).build(),
                contentDescription = record.rawPrompt,
                onDismiss = onDismiss,
            )
        }
    }
}

/**
 * 可左右滑动的全屏查看器：媒体库的网格点开后进这里，按传入的列表连续翻页（图片/视频
 * 可混排）。图片页 1x 时横向拖动翻页；双击放大后手势交给图片平移/缩放，翻页暂停，
 * 缩回 1x 或双击复位后恢复。点任意处关闭。
 */
@Composable
fun MediaPagerLightbox(
    records: List<MediaRecord>,
    initialIndex: Int,
    dataRoot: File,
    defaultSound: Boolean = false,
    onDismiss: () -> Unit,
) {
    if (records.isEmpty()) return
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val pagerState = rememberPagerState(
            initialPage = initialIndex.coerceIn(0, records.lastIndex),
            pageCount = { records.size },
        )
        var zoomed by remember { mutableStateOf(false) }
        // 翻页后重置缩放锁：新的一页从 1x 开始，横向滑动优先翻页。
        LaunchedEffect(pagerState.currentPage) { zoomed = false }
        // Dialog 内容自身默认透明：铺黑底，图片的留白处不会透出底下的页面。
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(
                state = pagerState,
                userScrollEnabled = !zoomed,
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                val record = records[page]
                val file = remember(record.relativePath) {
                    record.relativePath?.takeIf { it.isNotBlank() }?.let { rel ->
                        dataRoot.resolve(rel).takeIf { it.isFile }
                    }
                }
                when {
                    file == null -> Box(
                        modifier = Modifier.fillMaxSize().clickable { onDismiss() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.mediagen_media_slot_pending),
                            modifier = Modifier.padding(32.dp),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    record.mediaType == MEDIA_TYPE_VIDEO -> Box(
                        modifier = Modifier.fillMaxSize().clickable { onDismiss() },
                        contentAlignment = Alignment.Center,
                    ) {
                        VideoPlayer(
                            file = file,
                            initiallyMuted = !defaultSound,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    else -> PagerImagePage(
                        file = file,
                        description = record.rawPrompt,
                        onZoomChange = { isZoomed ->
                            if (pagerState.currentPage == page) zoomed = isZoomed
                        },
                        onDismiss = onDismiss,
                    )
                }
            }
            // 页码浮在状态栏下方，白色半透明胶囊；不遮图也不挡滑动。
            Text(
                "${pagerState.currentPage + 1} / ${records.size}",
                color = Color.White,
                fontSize = 12.sp,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 12.dp)
                    .background(Color.Black.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}

/** Pager 内的一页图片：1x 时把横向手势让给翻页；放大后接管平移与捏合。 */
@Composable
private fun PagerImagePage(
    file: File,
    description: String?,
    onZoomChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var scale by remember(file.path) { mutableFloatStateOf(1f) }
    var offset by remember(file.path) { mutableStateOf(Offset.Zero) }
    var zoomed by remember(file.path) { mutableStateOf(false) }
    val request = remember(file.path) {
        // 全屏查看不设解码预算：放大后按原始尺寸看。
        ImageRequest.Builder(context).data(file).build()
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        AsyncImage(
            model = request,
            contentDescription = description,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                }
                .then(
                    if (zoomed) {
                        Modifier.pointerInput(file.path) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                scale = (scale * zoom).coerceIn(1f, 6f)
                                offset = if (scale > 1f) offset + pan else Offset.Zero
                                if (scale <= 1f) {
                                    zoomed = false
                                    onZoomChange(false)
                                }
                            }
                        }
                    } else {
                        Modifier
                    },
                )
                .pointerInput(zoomed, file.path) {
                    detectTapGestures(
                        onTap = { onDismiss() },
                        onDoubleTap = {
                            if (zoomed) {
                                scale = 1f
                                offset = Offset.Zero
                                zoomed = false
                                onZoomChange(false)
                            } else {
                                scale = 2.5f
                                zoomed = true
                                onZoomChange(true)
                            }
                        },
                    )
                },
        )
    }
}

/**
 * Looping VideoView used inside the lightbox; starts playing immediately. The speaker button
 * toggles sound in-place (VideoView needs a user gesture for audible playback anyway).
 */
@Composable
fun VideoPlayer(file: File, initiallyMuted: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    // VideoView exposes no volume API; the prepared MediaPlayer does the muting instead.
    var media by remember(file) { mutableStateOf<android.media.MediaPlayer?>(null) }
    val player = remember(file) {
        VideoView(context).apply {
            setVideoPath(file.absolutePath)
            setOnPreparedListener { mp ->
                mp.isLooping = true
                mp.setVolume(if (initiallyMuted) 0f else 1f, if (initiallyMuted) 0f else 1f)
                media = mp
                start()
            }
        }
    }
    var soundOn by remember(file) { mutableStateOf(!initiallyMuted) }
    Row(modifier = modifier) {
        AndroidView(factory = { player }, modifier = Modifier.weight(1f))
        IconButton(onClick = {
            soundOn = !soundOn
            media?.setVolume(if (soundOn) 1f else 0f, if (soundOn) 1f else 0f)
        }) {
            Icon(
                if (soundOn) Icons.Filled.VolumeUp else Icons.Filled.VolumeOff,
                contentDescription = null,
            )
        }
    }
}
