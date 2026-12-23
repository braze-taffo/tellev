package app.tellev.feature.tts

import android.content.Context
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import app.tellev.R
import app.tellev.core.tts.TTS_DEFAULT_CFG
import app.tellev.core.tts.TTS_DEFAULT_TIMESTEPS
import app.tellev.core.tts.TTS_EMOTION_LEVELS
import app.tellev.core.tts.TTS_MAX_CFG
import app.tellev.core.tts.TTS_MAX_TIMESTEPS
import app.tellev.core.tts.TTS_MIN_CFG
import app.tellev.core.tts.TTS_MIN_TIMESTEPS
import app.tellev.core.tts.TTS_STEP_CFG
import app.tellev.core.tts.TtsErrorKind
import app.tellev.core.tts.TtsException
import app.tellev.core.tts.emotionLevelIndex
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Small animated sound-wave bars shown while a TTS clip is playing. Caller sizes it via
 * [modifier] (e.g. `Modifier.size(18.dp)`) and supplies the contrasting [color].
 */
@Composable
fun TtsWaveBars(color: Color, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "tts-wave")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "tts-wave-progress",
    )
    Canvas(modifier) {
        val barCount = 3
        val gap = size.width * 0.14f
        val barWidth = (size.width - gap * (barCount - 1)) / barCount
        for (i in 0 until barCount) {
            val phase = (progress + i * 0.27f) % 1f
            val fraction = 0.32f + 0.68f * (1f - abs(phase * 2f - 1f))
            val height = size.height * fraction
            drawRoundRect(
                color = color,
                topLeft = Offset(i * (barWidth + gap), (size.height - height) / 2f),
                size = Size(barWidth, height),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
            )
        }
    }
}

/** Localized label of the emotion stop nearest to [emotion]. */
@Composable
fun ttsEmotionLabel(emotion: Double): String {
    val labels = listOf(
        R.string.tts_emotion_off,
        R.string.tts_emotion_slight,
        R.string.tts_emotion_medium,
        R.string.tts_emotion_strong,
        R.string.tts_emotion_intense,
    )
    return stringResource(labels[emotionLevelIndex(emotion)])
}

/** Five-stop emotion slider with its labels underneath (shared by settings and the chat ⋯ menu). */
@Composable
fun TtsEmotionSlider(
    emotion: Double,
    onEmotionChange: (Double) -> Unit,
    activeColor: Color,
    inactiveColor: Color,
    modifier: Modifier = Modifier,
) {
    val emotionIndex = emotionLevelIndex(emotion)
    val labels = listOf(
        R.string.tts_emotion_off,
        R.string.tts_emotion_slight,
        R.string.tts_emotion_medium,
        R.string.tts_emotion_strong,
        R.string.tts_emotion_intense,
    )
    Column(modifier = modifier) {
        Slider(
            value = emotionIndex.toFloat(),
            onValueChange = { raw ->
                val next = raw.roundToInt().coerceIn(0, TTS_EMOTION_LEVELS.lastIndex)
                if (next != emotionIndex) onEmotionChange(TTS_EMOTION_LEVELS[next])
            },
            valueRange = 0f..TTS_EMOTION_LEVELS.lastIndex.toFloat(),
            steps = TTS_EMOTION_LEVELS.size - 2,
            colors = SliderDefaults.colors(
                thumbColor = activeColor,
                activeTrackColor = activeColor,
                inactiveTrackColor = inactiveColor,
                activeTickColor = activeColor,
                inactiveTickColor = inactiveColor,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            labels.forEachIndexed { index, label ->
                Text(
                    text = stringResource(label),
                    style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
                    color = if (index == emotionIndex) activeColor else inactiveColor,
                    fontWeight = if (index == emotionIndex) FontWeight.Bold else FontWeight.Normal,
                )
            }
        }
    }
}

/**
 * VoxCPM2 的两个滑块（风格贴合强度 cfg_value / 合成精细度 inference_timesteps），设置页、聊天 ⋯
 * 菜单、联系人语音设置三处共用。
 *
 * 不用 Slider 的 `steps` 离散刻度：离散滑条 + 每帧回写状态的组合在拖动时会抖动、拇指乱飘、
 * 点按不落位。改用连续滑条自己取整：拖动跟手，状态按 0.1（cfg）/ 1（steps）取整落档；
 * 默认值做半格磁吸（进入默认值两侧半格范围就直接吸上去）并在轨道上画出默认值刻度线，
 * 吸附到默认值那一刻补一下较强震动确认。三处参数含义一致：cfg ∈ [0,5] 步进 0.1 默认 2.0，
 * steps ∈ [1,20] 步进 1 默认 10。
 */
@Composable
fun TtsVoxCpm2Sliders(
    cfgValue: Double,
    timesteps: Int,
    onCfgChange: (Double) -> Unit,
    onTimestepsChange: (Int) -> Unit,
    activeColor: Color,
    inactiveColor: Color,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    val defaultTag = stringResource(R.string.tts_value_is_default)
    val sliderColors = SliderDefaults.colors(
        thumbColor = activeColor,
        activeTrackColor = activeColor,
        inactiveTrackColor = inactiveColor,
    )
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(20.dp)) {
        // ── 风格贴合强度（cfg_value，0~5，0.1 一步，默认 2.0） ──
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    stringResource(R.string.tts_cfg_header),
                    style = MaterialTheme.typography.labelMedium,
                    color = activeColor,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    String.format(Locale.US, "%.1f", cfgValue) + if (cfgValue == TTS_DEFAULT_CFG) defaultTag else "",
                    style = MaterialTheme.typography.labelMedium,
                    color = inactiveColor,
                )
            }
            // 轨道上的默认值刻度线：细竖线标出 2.0 在 0~5 里的位置（40%）。
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .drawBehind {
                        val x = size.width * (TTS_DEFAULT_CFG - TTS_MIN_CFG).toFloat() /
                            (TTS_MAX_CFG - TTS_MIN_CFG).toFloat()
                        val y = size.height / 2f
                        val half = 8.dp.toPx()
                        drawLine(
                            color = activeColor.copy(alpha = 0.5f),
                            start = Offset(x, y - half),
                            end = Offset(x, y + half),
                            strokeWidth = 2.dp.toPx(),
                        )
                    },
            ) {
                Slider(
                    value = cfgValue.toFloat(),
                    onValueChange = { raw ->
                        val snapped = (raw * 10).roundToInt() / 10.0
                        // 磁吸：进入默认值两侧一格半的范围就直接吸到 2.0（比取整更"粘"），
                        // 再往外 1.8 / 2.2 仍可停留，不牺牲邻近刻度。
                        val next = if (abs(raw - TTS_DEFAULT_CFG) <= TTS_STEP_CFG * 1.5) TTS_DEFAULT_CFG
                        else snapped.coerceIn(TTS_MIN_CFG, TTS_MAX_CFG)
                        if (next == TTS_DEFAULT_CFG && cfgValue != TTS_DEFAULT_CFG) {
                            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        }
                        if (next != cfgValue) onCfgChange(next)
                    },
                    valueRange = TTS_MIN_CFG.toFloat()..TTS_MAX_CFG.toFloat(),
                    colors = sliderColors,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Text(
                text = stringResource(
                    when {
                        cfgValue > 3.0 -> R.string.tts_cfg_hint_high
                        cfgValue < 1.0 -> R.string.tts_cfg_hint_low
                        else -> R.string.tts_cfg_hint_mid
                    },
                ),
                style = MaterialTheme.typography.labelMedium,
                color = inactiveColor,
            )
        }
        // ── 合成精细度（inference_timesteps，1~20，1 一步，默认 10） ──
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    stringResource(R.string.tts_timesteps_header),
                    style = MaterialTheme.typography.labelMedium,
                    color = activeColor,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    timesteps.toString() + if (timesteps == TTS_DEFAULT_TIMESTEPS) defaultTag else "",
                    style = MaterialTheme.typography.labelMedium,
                    color = inactiveColor,
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .drawBehind {
                        val x = size.width * (TTS_DEFAULT_TIMESTEPS - TTS_MIN_TIMESTEPS).toFloat() /
                            (TTS_MAX_TIMESTEPS - TTS_MIN_TIMESTEPS).toFloat()
                        val y = size.height / 2f
                        val half = 8.dp.toPx()
                        drawLine(
                            color = activeColor.copy(alpha = 0.5f),
                            start = Offset(x, y - half),
                            end = Offset(x, y + half),
                            strokeWidth = 2.dp.toPx(),
                        )
                    },
            ) {
                Slider(
                    value = timesteps.toFloat(),
                    onValueChange = { raw ->
                        val next = if (abs(raw - TTS_DEFAULT_TIMESTEPS) <= 0.5f) TTS_DEFAULT_TIMESTEPS
                        else raw.roundToInt().coerceIn(TTS_MIN_TIMESTEPS, TTS_MAX_TIMESTEPS)
                        if (next == TTS_DEFAULT_TIMESTEPS && timesteps != TTS_DEFAULT_TIMESTEPS) {
                            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        }
                        if (next != timesteps) onTimestepsChange(next)
                    },
                    valueRange = TTS_MIN_TIMESTEPS.toFloat()..TTS_MAX_TIMESTEPS.toFloat(),
                    colors = sliderColors,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Text(
                text = stringResource(
                    when {
                        timesteps > TTS_DEFAULT_TIMESTEPS -> R.string.tts_timesteps_hint_high
                        timesteps < TTS_DEFAULT_TIMESTEPS -> R.string.tts_timesteps_hint_low
                        else -> R.string.tts_timesteps_hint_mid
                    },
                ),
                style = MaterialTheme.typography.labelMedium,
                color = inactiveColor,
            )
        }
    }
}

/** Localized user-facing message for any TTS failure (client errors map to specific hints). */
fun ttsErrorMessage(context: Context, error: Throwable): String {
    val ttsError = error as? TtsException
    if (ttsError == null) {
        val detail = error.message?.takeIf { it.isNotBlank() } ?: error::class.java.simpleName
        return context.getString(R.string.tts_error_unknown, detail)
    }
    return when (ttsError.kind) {
        TtsErrorKind.NETWORK -> context.getString(R.string.tts_error_network)
        TtsErrorKind.TIMEOUT -> context.getString(R.string.tts_error_timeout)
        TtsErrorKind.AUTH -> context.getString(R.string.tts_error_auth)
        TtsErrorKind.NOT_FOUND -> context.getString(R.string.tts_error_voice_missing)
        TtsErrorKind.LOADING -> context.getString(R.string.tts_error_loading)
        TtsErrorKind.BAD_REQUEST -> context.getString(
            R.string.tts_error_bad_request,
            ttsError.detail.ifBlank { "HTTP ${ttsError.httpCode}" },
        )
        TtsErrorKind.SERVER -> context.getString(
            R.string.tts_error_server,
            ttsError.detail.ifBlank { "HTTP ${ttsError.httpCode}" },
        )
        TtsErrorKind.EMPTY_AUDIO -> context.getString(R.string.tts_error_empty_audio)
        TtsErrorKind.EMPTY_TEXT -> context.getString(R.string.tts_error_empty_text)
        TtsErrorKind.SETTINGS -> context.getString(R.string.tts_settings_save_error)
        TtsErrorKind.NOT_CONNECTED -> context.getString(R.string.tts_error_not_connected)
        TtsErrorKind.UNKNOWN -> context.getString(
            R.string.tts_error_unknown,
            ttsError.detail.ifBlank { "UNKNOWN" },
        )
    }
}

// ── 音色层级树弹层 ──────────────────────────────────────────────────────────

/** 树的一行：收藏区标题、目录（可展开/收起）或音色文件（叶子）。 */
private sealed interface VoiceTreeRow {
    val depth: Int

    /** 收藏分组标题（固定在列表最顶部，没有收藏时不出现）。 */
    data class FavoritesHeader(override val depth: Int = 0) : VoiceTreeRow
    data class Folder(val path: String, val name: String, override val depth: Int) : VoiceTreeRow

    /** [inFavorites] = 这行来自顶部收藏分组（同样的音色在目录树里还有一份，定位只认目录树那份）。 */
    data class Leaf(
        val voice: String,
        val name: String,
        override val depth: Int,
        val inFavorites: Boolean = false,
    ) : VoiceTreeRow
}

/** 树节点：目录名 → 子节点；[voice] 非空 = 叶子（完整音色路径，原样回传给服务端）。 */
private class VoiceNode(val name: String) {
    val children = linkedMapOf<String, VoiceNode>()
    var voice: String? = null
}

/**
 * 音色层级树弹层（设置页试听与联系人资料页共用，配色由调用方给：设置页 Material、微信页 Wx）。
 *
 *  - 按 `/` 目录分段建树：文件夹行点一下展开/收起（▸/▾），音色文件是叶子行，选中项带 ✓；
 *    纯文件名的音色（如「软糯萝莉.wav」）直接列在根级。每层内目录在前、文件在后，按名排序。
 *  - 收藏（全局）：列表最顶部固定「★ 收藏」分组，收藏的音色按名平铺（已从服务端列表消失的
 *    不显示）；每个音色行尾的星标点一下收藏/取消，不关弹层，方便连着标记。
 *  - 打开时自动展开选中项所在的各级目录并滚动定位到它，长列表不用每次从头翻。定位只认
 *    目录树里那一份，不会停在顶部收藏分组。
 *  - 弹层宽度取 [anchorWidth]（锚点宽度）与 [minWidth] 的较大者；高度按内容自适应，超过
 *    [maxHeight] 出滚动。
 */
@Composable
fun TtsVoiceTreeMenu(
    voices: List<String>,
    selected: String,
    anchorWidth: Dp,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
    bg: Color,
    fg0: Color,
    fg2: Color,
    line: Color,
    accent: Color,
    /** 收藏的音色（完整路径，全局存 TTS 设置）；空 = 不显示收藏分组。 */
    favorites: List<String> = emptyList(),
    onToggleFavorite: (String) -> Unit = {},
    minWidth: Dp = 300.dp,
    maxHeight: Dp = 420.dp,
) {
    var expandedPaths by remember { mutableStateOf(setOf<String>()) }

    fun buildNode(voice: String, segments: List<String>, node: VoiceNode) {
        val head = segments.first()
        val child = node.children.getOrPut(head) { VoiceNode(head) }
        if (segments.size == 1) {
            child.voice = voice
        } else {
            buildNode(voice, segments.drop(1), child)
        }
    }

    fun collect(node: VoiceNode, path: String, depth: Int, out: MutableList<VoiceTreeRow>) {
        val folders = node.children.values.filter { it.voice == null }.sortedBy { it.name.lowercase() }
        val leaves = node.children.values.filter { it.voice != null }.sortedBy { it.name.lowercase() }
        folders.forEach { folder ->
            val folderPath = if (path.isEmpty()) folder.name else "$path/${folder.name}"
            out.add(VoiceTreeRow.Folder(folderPath, folder.name, depth))
            if (folderPath in expandedPaths) collect(folder, folderPath, depth + 1, out)
        }
        leaves.forEach { leaf ->
            val label = leaf.name.removeSuffix(".wav")
            out.add(VoiceTreeRow.Leaf(leaf.voice!!, label, depth))
        }
    }

    val root = remember(voices) {
        VoiceNode("").also { node ->
            voices.forEach { voice ->
                val normalized = voice.trim().replace('\\', '/')
                buildNode(normalized, normalized.split('/'), node)
            }
        }
    }
    // 选中值与目录里的音色路径统一成 / 再比较（旧数据里可能存的是 Windows 反斜杠）。
    val normalizedSelected = selected.trim().replace('\\', '/')
    // 收藏只显示当前服务端列表里还存在的（路径统一成 / 再比）；存储保留，服务端加回来即恢复。
    val favoriteSet = remember(favorites, voices) {
        val existing = voices.map { it.trim().replace('\\', '/') }.toSet()
        favorites.map { it.trim().replace('\\', '/') }.filterTo(mutableSetOf()) { it in existing }
    }

    fun ancestorPathsOf(target: String): Set<String> {
        val segments = target.trim().replace('\\', '/').split('/')
        return (1 until segments.size).map { prefix -> segments.take(prefix).joinToString("/") }.toSet()
    }

    // 打开那一刻先展开选中项所在目录，再滚动定位（每次打开都来一次；展开/收起不重新定位）。
    LaunchedEffect(selected) {
        expandedPaths = if (selected.isBlank()) emptySet() else ancestorPathsOf(selected)
    }
    val rows = remember(expandedPaths, voices, favoriteSet) {
        mutableListOf<VoiceTreeRow>().also { out ->
            if (favoriteSet.isNotEmpty()) {
                out.add(VoiceTreeRow.FavoritesHeader())
                favoriteSet.sortedBy { it.substringAfterLast('/').lowercase() }.forEach { voice ->
                    out.add(VoiceTreeRow.Leaf(voice, voice.substringAfterLast('/').removeSuffix(".wav"), 0, inFavorites = true))
                }
            }
            collect(root, "", 0, out)
        }
    }
    // 定位目标取目录树里那份（同一音色在收藏分组还有一份副本，且排在更前面）。
    val selectedIndex = rows.indexOfLast { it is VoiceTreeRow.Leaf && it.voice == normalizedSelected }
    val listState = rememberLazyListState()
    var didLocate by remember { mutableStateOf(false) }
    LaunchedEffect(rows) {
        if (!didLocate && selectedIndex >= 0) {
            listState.scrollToItem(selectedIndex)
            didLocate = true
        }
    }

    // 常规下拉方向：弹层贴在锚点正下方（间距 6dp）；锚点下方放不下才整体翻到锚点上方，
    // 水平方向右侧出屏就往左收。默认 Alignment 只能把弹层对齐锚点框内，够不到「框外下方」。
    val gapPx = with(LocalDensity.current) { 6.dp.roundToPx() }
    val belowAnchorProvider = remember(gapPx) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset {
                var x = anchorBounds.left
                if (x + popupContentSize.width > windowSize.width) {
                    x = (windowSize.width - popupContentSize.width).coerceAtLeast(0)
                }
                var y = anchorBounds.bottom + gapPx
                if (y + popupContentSize.height > windowSize.height) {
                    y = (anchorBounds.top - popupContentSize.height - gapPx).coerceAtLeast(0)
                }
                return IntOffset(x, y)
            }
        }
    }
    Popup(
        popupPositionProvider = belowAnchorProvider,
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = bg,
            shadowElevation = 12.dp,
            modifier = Modifier.width(anchorWidth.coerceAtLeast(minWidth)),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .heightIn(max = maxHeight)
                    .padding(vertical = 6.dp),
            ) {
                items(rows) { row ->
                    when (row) {
                        is VoiceTreeRow.FavoritesHeader -> {
                            Text(
                                stringResource(R.string.tts_favorites),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = accent,
                                modifier = Modifier.padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 4.dp),
                            )
                        }
                        is VoiceTreeRow.Folder -> {
                            val expanded = row.path in expandedPaths
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        expandedPaths =
                                            if (expanded) expandedPaths - row.path else expandedPaths + row.path
                                    }
                                    .padding(start = 16.dp * (row.depth + 1), end = 12.dp, top = 10.dp, bottom = 10.dp),
                            ) {
                                Text(
                                    if (expanded) "▾" else "▸",
                                    fontSize = 12.sp,
                                    color = accent,
                                    modifier = Modifier.width(18.dp),
                                )
                                Text(
                                    row.name,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = fg0,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        is VoiceTreeRow.Leaf -> {
                            val isSelected = row.voice == normalizedSelected
                            val isFavorite = row.voice in favoriteSet
                            val rowShape = RoundedCornerShape(6.dp)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 6.dp)
                                    .clip(rowShape)
                                    // 选中项整行浅品牌底高亮（原来只有文字变粗变色，一眼看不出来）。
                                    .background(if (isSelected) accent.copy(alpha = 0.14f) else Color.Transparent)
                                    .clickable {
                                        onSelect(row.voice)
                                        onDismiss()
                                    }
                                    .padding(
                                        start = 16.dp * (row.depth + 1),
                                        end = 10.dp,
                                        top = 10.dp,
                                        bottom = 10.dp,
                                    ),
                            ) {
                                Text(
                                    row.name,
                                    fontSize = 15.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                    color = if (isSelected) accent else fg0,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                // 星标只管收藏，点了不关弹层（连着标记几个）；与选中互不影响。
                                Text(
                                    if (isFavorite) "★" else "☆",
                                    fontSize = 17.sp,
                                    color = if (isFavorite) accent else fg2,
                                    modifier = Modifier
                                        .clickable { onToggleFavorite(row.voice) }
                                        .padding(start = 10.dp, top = 4.dp, bottom = 4.dp, end = 2.dp),
                                )
                                if (isSelected) {
                                    Spacer(Modifier.width(8.dp))
                                    Text("✓", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = accent)
                                }
                            }
                        }
                    }
                    // 根级条目之间一条浅分隔线，层内靠缩进区分不再加线。
                    if (row.depth == 0) {
                        HorizontalDivider(color = line, modifier = Modifier.padding(start = 12.dp, end = 12.dp))
                    }
                }
            }
        }
    }
}