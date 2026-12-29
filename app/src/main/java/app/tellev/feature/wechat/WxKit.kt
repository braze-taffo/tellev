package app.tellev.feature.wechat

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.core.view.WindowCompat
import app.tellev.LocalTellevGraph
import app.tellev.R
import app.tellev.core.media.MEDIA_TYPE_IMAGE
import app.tellev.core.media.MediaRecord
import app.tellev.core.wechat.WxChat
import app.tellev.core.wechat.WxContact
import app.tellev.core.wechat.WechatData
import app.tellev.feature.chat.ChatSessionAssets
import coil.compose.SubcomposeAsyncImage
import java.io.File
import kotlin.math.roundToInt

// ----------------------------------------------------------------------
// 图标
// ----------------------------------------------------------------------

/**
 * WeUI 图标绘制组件：在 24×24 视口上画 [WxIconData]（EvenOdd 镂空由 Path.setFillType
 * 保证，见 WxIcons.kt 头注），自动缩放到 modifier 给定的尺寸。
 * 默认 24dp——Canvas 没有尺寸就是 0×0，图标会整个消失（历史 bug：⋯/＋ 因此隐形）。
 */
@Composable
internal fun WxIcon(
    data: WxIconData,
    tint: Color,
    modifier: Modifier = Modifier.size(24.dp),
    contentDescription: String? = null,
) {
    androidx.compose.foundation.Canvas(
        modifier.let {
            if (contentDescription != null) it.semantics { this.contentDescription = contentDescription }
            else it
        },
    ) {
        scale(size.width / 24f, size.height / 24f, pivot = Offset.Zero) {
            data.draw(this, tint)
        }
    }
}

// ----------------------------------------------------------------------
// 顶栏 / tab 栏
// ----------------------------------------------------------------------

/** 微信 44dp 顶栏：底色延伸进状态栏，标题居中 17sp 半粗；overlay 模式给朋友圈用。 */
@Composable
internal fun WxTopBar(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    subtitle: String? = null,
    /** 有值时替代 [title]（富文本：微信页标题带灰色未读数）。 */
    titleAnnotated: androidx.compose.ui.text.AnnotatedString? = null,
    /** 副标题可点时提供（聊天窗的「时间未同步，点此手动设置」）。 */
    onSubtitleClick: (() -> Unit)? = null,
    /** 有值时替代居中标题（如「附近的人 / 附近动态」页签），此时 [title] 不会被渲染。 */
    center: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    overlay: Boolean = false,
    /** 标题列避让右侧按钮（V8 §3.5a：地图页副标题「世界名」不再撞「附近的人」胶囊）；默认 false 其它页面不变。 */
    avoidActions: Boolean = false,
) {
    val bg = if (overlay) Color.Transparent else Wx.bg0
    val ink = if (overlay) Color.White else Wx.fg0
    // 带副标题的顶栏加高 16dp：标题/副标题居中，底下留出呼吸空间（之前副标题贴着消息区）。
    val barHeight = WxDim.TOP_BAR + if (subtitle != null) 16 else 0
    var actionsWidthPx by remember { mutableStateOf(0) }
    Column(modifier = modifier.background(bg)) {
        Box(
            modifier = Modifier
                .statusBarsPadding()
                .fillMaxWidth()
                .height(barHeight.dp),
        ) {
            val density = LocalDensity.current
            // 标题按整条顶栏居中（正版的排法）：左右图标浮在两端，不挤占标题的居中区域。
            // fillMaxSize + wrapContentSize 让长标题有完整宽度可省略，同时保持居中。
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .wrapContentSize(Alignment.Center)
                    .then(
                        if (avoidActions) {
                            Modifier.padding(
                                start = if (onBack != null) WxDim.TOP_BAR.dp else 0.dp,
                                end = with(density) { actionsWidthPx.toDp() },
                            )
                        } else {
                            Modifier
                        },
                    ),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (center != null) {
                    // 居中插槽（页签等）：宽度按内容自撑，两端图标不受挤占。
                    center()
                } else if (titleAnnotated != null) {
                    Text(
                        titleAnnotated,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    Text(
                        title,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (subtitle != null) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        subtitle,
                        fontSize = 11.sp,
                        color = if (overlay) Color.White.copy(alpha = 0.8f) else Wx.fg1,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = if (onSubtitleClick != null) {
                            Modifier.clickable(onClick = onSubtitleClick)
                        } else {
                            Modifier
                        },
                    )
                }
            }
            if (onBack != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .size(WxDim.TOP_BAR.dp)
                        .clickable(onClick = onBack),
                    contentAlignment = Alignment.Center,
                ) {
                    WxIcon(WxIcBack, contentDescription = null, tint = ink, modifier = Modifier.size(24.dp))
                }
            }
            Row(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .height(barHeight.dp)
                    .onSizeChanged { actionsWidthPx = it.width },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                actions()
            }
        }
    }
}

/** 微信 tab 规格。 */
internal data class WxTabSpec(val label: String, val icon: WxIconData, val selectedIcon: WxIconData)

/** 底部 tab 栏：图标 26dp + 文字 10sp，选中绿；顶部 hairline，底部补导航栏 inset。 */
@Composable
internal fun WxTabBar(
    items: List<WxTabSpec>,
    selected: Int,
    onSelect: (Int) -> Unit,
    badge: (index: Int) -> Int = { 0 },
) {
    Column(modifier = Modifier.background(Wx.bg1)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(Wx.line),
        )
        Row(modifier = Modifier.fillMaxWidth().height(WxDim.TAB_BAR_ROW.dp)) {
            items.forEachIndexed { index, spec ->
                val isSel = index == selected
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .clickable { onSelect(index) },
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(contentAlignment = Alignment.Center) {
                            WxIcon(
                                if (isSel) spec.selectedIcon else spec.icon,
                                tint = if (isSel) Wx.brand else Wx.tabInactive,
                                contentDescription = spec.label,
                                modifier = Modifier.size(WxDim.TAB_ICON.dp),
                            )
                            val count = badge(index)
                            if (count > 0) {
                                Box(
                                    modifier = Modifier.align(Alignment.TopEnd).padding(top = 0.dp, start = 10.dp),
                                ) {
                                    WxBadge(count, dot = index != 0)
                                }
                            }
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            spec.label,
                            fontSize = WxDim.TAB_LABEL.sp,
                            lineHeight = 14.sp,
                            color = if (isSel) Wx.brand else Wx.tabInactive,
                            fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
            }
        }
        androidx.compose.foundation.layout.Spacer(
            Modifier.windowInsetsPadding(WindowInsets.navigationBars).fillMaxWidth(),
        )
    }
}

// ----------------------------------------------------------------------
// 分组列表
// ----------------------------------------------------------------------

/** 白底分组容器：上下各一条 hairline；组与组之间由调用方插入 8dp 的 bg0 间隔。 */
@Composable
internal fun WxCellsGroup(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = modifier.background(Wx.bg2)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Wx.line))
        content()
        Box(Modifier.fillMaxWidth().height(1.dp).background(Wx.line))
    }
}

/** 大类之间的整宽分割线（1dp，用加深的 lineStrong）：上下文设置页这类多分类页里隔开各节。 */
@Composable
internal fun WxSectionDivider() {
    Box(
        Modifier
            .padding(vertical = 8.dp)
            .fillMaxWidth()
            .height(1.dp)
            .background(Wx.lineStrong),
    )
}

/** 描边圆角卡片：圈住设置页里的子块（如私聊页里的「TA 所在的群聊」），让主/子层级一眼可分。 */
@Composable
internal fun WxBorderedCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, Wx.lineStrong, RoundedCornerShape(12.dp))
            .padding(vertical = 4.dp),
        content = content,
    )
}

/** WeUI 单元格：56dp 高、16dp 边距、底部 hairline（从文字起点缩进）。 */
@Composable
internal fun WxCell(
    title: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    desc: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    showDivider: Boolean = true,
    dividerInset: Dp? = null,
) {
    var rowModifier = Modifier
        .fillMaxWidth()
        .defaultMinSize(minHeight = WxDim.CELL_MIN_HEIGHT.dp)
    if (onClick != null) rowModifier = rowModifier.clickable(onClick = onClick)
    Column(modifier = modifier.background(Wx.bg2)) {
        Row(
            modifier = rowModifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leading != null) {
                leading()
                Spacer(Modifier.width(12.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontSize = WxDim.CELL_TITLE.sp, lineHeight = 24.sp, color = Wx.fg0)
                if (!desc.isNullOrBlank()) {
                    Text(desc, fontSize = WxDim.CELL_DESC.sp, lineHeight = 20.sp, color = Wx.fg1)
                }
            }
            if (trailing != null) {
                Spacer(Modifier.width(16.dp))
                trailing()
            }
            if (onClick != null) {
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = Wx.fg2,
                    modifier = Modifier.size(width = 12.dp, height = 24.dp),
                )
            }
        }
        if (showDivider) {
            val inset = dividerInset ?: if (leading != null) 16.dp + 28.dp + 12.dp else 16.dp
            Box(
                Modifier
                    .padding(start = inset)
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(Wx.line),
            )
        }
    }
}

/** 彩色圆角小图标底（入口行的 leading）。 */
@Composable
internal fun WxIconChip(icon: WxIconData, tint: Color, size: Dp = 28.dp) {
    Box(
        modifier = Modifier
            .size(size)
            .background(tint.copy(alpha = 0.12f), RoundedCornerShape(WxDim.AVATAR_CORNER.dp)),
        contentAlignment = Alignment.Center,
    ) {
        WxIcon(icon, tint = tint, modifier = Modifier.size(20.dp))
    }
}

@Composable
internal fun WxSectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        fontSize = WxDim.SECTION_TITLE.sp,
        lineHeight = 20.sp,
        color = Wx.fg1,
        modifier = modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
    )
}

/** 微信搜索框：bg2 高 34dp 圆角 6dp，左侧放大镜。 */
@Composable
internal fun WxSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String,
) {
    Box(
        modifier = modifier
            .background(Wx.bg0)
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp)
                .background(Wx.bg2, RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WxIcon(WxIcSearch, contentDescription = null, tint = Wx.fg2, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty()) {
                    Text(placeholder, fontSize = 14.sp, color = Wx.fg2)
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = TextStyle(fontSize = 14.sp, color = Wx.fg0),
                    cursorBrush = SolidColor(Wx.brand),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (query.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .clickable { onQueryChange("") },
                    contentAlignment = Alignment.Center,
                ) {
                    WxIcon(WxIcClose, contentDescription = null, tint = Wx.fg2, modifier = Modifier.size(14.dp))
                }
            }
        }
    }
}

/** 未读徽标：数字或圆点；count <= 0 不画。[ring] 在数字徽标外圈加 2dp 白边（压在头像上时用）。 */
@Composable
internal fun WxBadge(count: Int, modifier: Modifier = Modifier, dot: Boolean = false, ring: Boolean = false) {
    if (count <= 0) return
    if (dot) {
        Box(
            modifier = modifier
                .size(8.dp)
                .background(Wx.red, RoundedCornerShape(4.dp)),
        )
    } else {
        val badge: @Composable () -> Unit = {
            Box(
                modifier = Modifier
                    .widthIn(min = 18.dp)
                    .height(18.dp)
                    .background(Wx.red, RoundedCornerShape(9.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (count > 99) "99+" else count.toString(),
                    fontSize = WxDim.BADGE_TEXT.sp,
                    lineHeight = WxDim.BADGE_TEXT.sp,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                )
            }
        }
        if (ring) {
            // 白描边：外层白底圆角垫在徽标底下，各边露出 2dp。
            Box(
                modifier = modifier
                    .background(Wx.bg2, RoundedCornerShape(11.dp))
                    .padding(2.dp),
            ) { badge() }
        } else {
            Box(modifier = modifier) { badge() }
        }
    }
}

// ----------------------------------------------------------------------
// 头像
// ----------------------------------------------------------------------

/**
 * 头像的大图查看记录：优先原图（裁剪前的完整图），没有才用 256 裁切；提示词带上
 * 角色特征提示词，查看器里可以复制。头像不是 AI 生成的（无任何图）返回 null。
 */
internal fun wxAvatarMediaRecord(contact: WxContact): MediaRecord? {
    val rel = contact.avatarOriginalPath.ifBlank { contact.avatarPath }.takeIf { it.isNotBlank() } ?: return null
    return MediaRecord(
        id = contact.id,
        sessionId = "",
        messageId = contact.id,
        occurrence = 0,
        promptHash = "",
        rawPrompt = contact.avatarPrompt,
        status = app.tellev.core.media.MediaGenStatus.DONE,
        relativePath = rel,
        mediaType = MEDIA_TYPE_IMAGE,
        format = rel.substringAfterLast('.', "png"),
        prefixName = contact.displayName(),
    )
}

/** 圆角方形头像：图片或首字占位。占位底色取 bg1（不复用 CharacterAvatar 的 primaryContainer）。 */
@Composable
internal fun WxAvatar(
    file: File?,
    name: String,
    size: Dp,
    modifier: Modifier = Modifier,
    corner: Dp = WxDim.AVATAR_CORNER.dp,
) {
    // 占位首字随头像尺寸缩放：大头像（列表/资料）用固定规格，小头像（消息 40dp、
    // 群九宫格格子更小）按尺寸比例缩，避免字溢出格子。
    val labelSize = when {
        size >= 56.dp -> 24.sp
        size >= 48.dp -> 20.sp
        else -> minOf(size.value * 0.42f, 18f).sp
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(corner))
            .background(Wx.bg1),
        contentAlignment = Alignment.Center,
    ) {
        if (file != null) {
            SubcomposeAsyncImage(
                model = file,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                name.firstOrNull()?.toString() ?: "?",
                fontSize = labelSize,
                color = Wx.fg1,
            )
        }
    }
}

/**
 * 头像光环的真实状态（§8.2 通话互动增强）：光环只由真实状态驱动，没有常驻动画。
 * - [None]：不亮（列表里绝大多数头像都这样，不创建任何动画对象）；
 * - [Thinking]：本轮回复生成中——贴着头像边缘转动的 270° 渐变弧（周期约 1.2s），像加载环长在头像上；
 * - [Speaking]：该头像对应的台词正在 TTS 合成 / 播放——贴边柔光环呼吸（alpha 0.25↔0.75、
 *   整体放大到 1.06，约 0.7s 往返）。
 */
internal enum class WxAvatarGlow { None, Thinking, Speaking }

/**
 * 带状态光环的头像容器（包住现有 [WxAvatar] / [WxContactAvatar]，不改它们本身）。
 * [glow] 由调用方按真实状态算（谁在播谁的头像亮）；[tint] 是光环颜色——聊天页用品牌色，
 * 通话页整页深色、传白色才看得见。[None] 分支不创建 InfiniteTransition。
 */
@Composable
internal fun WxAvatarRing(
    glow: WxAvatarGlow,
    size: Dp,
    modifier: Modifier = Modifier,
    corner: Dp = WxDim.AVATAR_CORNER.dp,
    tint: Color = Wx.brand,
    content: @Composable () -> Unit,
) {
    when (glow) {
        WxAvatarGlow.None -> Box(modifier.size(size)) { content() }
        WxAvatarGlow.Speaking -> {
            // 呼吸光圈：贴着头像边框的柔光环，亮 0.25↔0.75、整体放大到 1.06，约 0.7s 往返。
            val breath by rememberInfiniteTransition(label = "wx-avatar-glow").animateFloat(
                initialValue = 0.25f,
                targetValue = 0.75f,
                animationSpec = infiniteRepeatable(tween(700, easing = LinearEasing), RepeatMode.Reverse),
                label = "wx-avatar-glow-alpha",
            )
            val shape = RoundedCornerShape(corner)
            Box(modifier.size(size)) {
                Box(
                    Modifier
                        .matchParentSize()
                        .graphicsLayer {
                            val s = 1f + 0.06f * breath
                            scaleX = s
                            scaleY = s
                        }
                        .clip(shape)
                        .background(tint.copy(alpha = breath * 0.16f))
                        .border(2.dp, tint.copy(alpha = breath), shape),
                )
                content()
            }
        }
        WxAvatarGlow.Thinking -> {
            // 思考弧：贴着头像边缘转动的 270° 渐变弧，像加载环长在头像上（不转圈放外面，占地大）。
            val spin by rememberInfiniteTransition(label = "wx-avatar-think").animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = infiniteRepeatable(tween(1200, easing = LinearEasing)),
                label = "wx-avatar-think-spin",
            )
            Box(modifier.size(size)) {
                Canvas(Modifier.matchParentSize()) {
                    val stroke = 2.5.dp.toPx()
                    val inset = stroke / 2
                    drawArc(
                        brush = Brush.sweepGradient(listOf(tint.copy(alpha = 0f), tint)),
                        startAngle = spin - 270f,
                        sweepAngle = 270f,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = Size(this.size.width - stroke, this.size.height - stroke),
                        style = Stroke(width = stroke, cap = StrokeCap.Round),
                    )
                }
                content()
            }
        }
    }
}

/** 群头像：白底圆角方形，成员九宫格（最多 9 格，不满左上对齐）。 */
@Composable
internal fun WxGroupAvatar(data: WechatData, chat: WxChat, size: Dp) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(WxDim.AVATAR_CORNER.dp))
            .background(Wx.bg2),
        contentAlignment = Alignment.Center,
    ) {
        val members = chat.memberIds.take(9)
        if (members.isEmpty()) return@Box
        // 格子按成员数铺满整块头像（正版排法）：1/2/3 人各占一行铺满，4 人 2×2，
        // 5 人起 3×3；不满一行时居中补位，小头像带圆角。
        val gap = 2.dp
        val pad = 2.dp
        val cols = when (members.size) {
            1 -> 1
            2 -> 2
            3 -> 3
            4 -> 2
            else -> 3
        }
        val cell = (size - pad * 2 - gap * (cols - 1)) / cols
        Column(
            modifier = Modifier.padding(pad),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            members.chunked(cols).forEach { rowMembers ->
                Row(
                    horizontalArrangement = Arrangement.spacedBy(gap),
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                ) {
                    rowMembers.forEach { memberId ->
                        // 群成员含附近的人（拍板 #9）：读侧投影拿头像 / 名字。
                        val contact = data.groupMember(memberId)
                        WxAvatar(
                            file = rememberWxAvatarFile(contact),
                            name = contact?.displayName().orEmpty(),
                            size = cell,
                            corner = 2.dp,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 「我」的内置默认头像（仅「我」可选，不开放给联系人）：纯色块由明到暗排布，
 * 不带任何图形。userInfo.avatarPath 以 `builtin:<id>` 存储，id 稳定不变，
 * 列表扩容或重排都不会让已选头像错位；这是唯一的解析入口（[wxBuiltinAvatarRes]）。
 */
internal data class WxBuiltinAvatar(val id: String, val res: Int)

internal val WX_DEFAULT_AVATARS: List<WxBuiltinAvatar> = listOf(
    WxBuiltinAvatar("mono_01", app.tellev.R.drawable.wx_avatar_mono_01),
    WxBuiltinAvatar("mono_02", app.tellev.R.drawable.wx_avatar_mono_02),
    WxBuiltinAvatar("mono_03", app.tellev.R.drawable.wx_avatar_mono_03),
    WxBuiltinAvatar("mono_04", app.tellev.R.drawable.wx_avatar_mono_04),
    WxBuiltinAvatar("mono_05", app.tellev.R.drawable.wx_avatar_mono_05),
    WxBuiltinAvatar("mono_06", app.tellev.R.drawable.wx_avatar_mono_06),
    WxBuiltinAvatar("mono_07", app.tellev.R.drawable.wx_avatar_mono_07),
    WxBuiltinAvatar("mono_08", app.tellev.R.drawable.wx_avatar_mono_08),
)

internal const val WX_AVATAR_BUILTIN_PREFIX = "builtin:"

/** 旧版按序号存储（`builtin:<1..8>`）的迁移表：序号 i 对应原第 i 张矢量图的新 id。 */
private val WX_AVATAR_LEGACY_INDEX_TO_ID: Map<String, String> =
    (1..8).associate { it.toString() to "mono_%02d".format(it) }

/** 全部内置头像 id → 资源，解析 [wxBuiltinAvatarRes] 用。 */
internal val WX_AVATARS_BY_ID: Map<String, Int> =
    WX_DEFAULT_AVATARS.associate { it.id to it.res }

/** `builtin:<id>`（含旧版 `builtin:<序号>`）→ 规范 id；非内置或未知 id 返回 null。 */
internal fun wxBuiltinAvatarId(stored: String): String? {
    if (!stored.startsWith(WX_AVATAR_BUILTIN_PREFIX)) return null
    val id = stored.removePrefix(WX_AVATAR_BUILTIN_PREFIX)
    if (id in WX_AVATARS_BY_ID) return id
    return WX_AVATAR_LEGACY_INDEX_TO_ID[id]?.takeIf { it in WX_AVATARS_BY_ID }
}

/** `builtin:<id>`（含旧版 `builtin:<序号>`）→ drawable 资源；非内置或未知 id 返回 null。 */
internal fun wxBuiltinAvatarRes(stored: String): Int? =
    wxBuiltinAvatarId(stored)?.let { WX_AVATARS_BY_ID[it] }

/** 「我」的唯一头像来源：内置默认头像 / 上传的图片 / 绑定的角色卡图，否则品牌绿底白字首字。 */
@Composable
internal fun WxMeAvatar(data: WechatData, sessionCharacterId: String?, size: Dp, modifier: Modifier = Modifier) {
    val stored = data.userInfo.avatarPath
    val builtinRes = wxBuiltinAvatarRes(stored)
    if (builtinRes != null) {
        androidx.compose.foundation.Image(
            androidx.compose.ui.res.painterResource(builtinRes),
            contentDescription = null,
            modifier = modifier
                .size(size)
                .clip(RoundedCornerShape(WxDim.AVATAR_CORNER.dp)),
        )
        return
    }
    if (!stored.startsWith(WX_AVATAR_BUILTIN_PREFIX) && stored.isNotBlank()) {
        val graph = LocalTellevGraph.current
        val file = remember(stored) { java.io.File(graph.dataStore.layout.root.toFile(), stored) }
        WxAvatar(file = file, name = data.userInfo.nickname, size = size, modifier = modifier)
        return
    }
    val graph = LocalTellevGraph.current
    val file = remember(sessionCharacterId) {
        sessionCharacterId?.takeIf { it.isNotBlank() }?.let {
            // 只有带图片的卡能当头像；纯 .json 卡（没有内嵌图）交给品牌底 + 首字兜底。
            ChatSessionAssets.characterCardFile(it, graph.dataStore.layout)
                ?.takeIf { f -> !f.name.endsWith(".json", ignoreCase = true) }
        }
    }
    if (file != null) {
        WxAvatar(file = file, name = data.userInfo.nickname, size = size, modifier = modifier)
    } else {
        Box(
            modifier = modifier
                .size(size)
                .clip(RoundedCornerShape(WxDim.AVATAR_CORNER.dp))
                .background(Wx.brand),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                data.userInfo.nickname.firstOrNull()?.toString() ?: "?",
                color = Color.White,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

// ----------------------------------------------------------------------
// 按钮 / 输入
// ----------------------------------------------------------------------

/** 微信主按钮：48dp 圆角 8dp，brand 底白字；destructive 用红色。 */
@Composable
internal fun WxPrimaryButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
    /** true = 浅底绿字的次级样式：在表单/对话框里醒目但不压过整页的实心主按钮。 */
    tonal: Boolean = false,
    onClick: () -> Unit,
) {
    val solid = if (destructive) Wx.red else Wx.brand
    val container = if (tonal) solid.copy(alpha = 0.12f) else solid
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(WxDim.BUTTON_HEIGHT.dp)
            .background(
                if (enabled) container else container.copy(alpha = 0.4f),
                RoundedCornerShape(WxDim.BUTTON_CORNER.dp),
            )
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            color = when {
                !enabled -> Color.White.copy(alpha = 0.6f)
                tonal -> solid
                else -> Color.White
            },
        )
    }
}

/** 文字按钮：16sp link 色，44dp 点击区。 */
@Composable
internal fun WxTextButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = Wx.link) {
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, fontSize = 16.sp, color = color)
    }
}

/** 表单输入框：bg1 底圆角 4dp 最小高 40dp，没有外框和浮动 label。 */
@Composable
internal fun WxTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    singleLine: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    enabled: Boolean = true,
    /** 只读展示：文字可选中复制但不能改（内置提示词），字色淡一档以示区别。 */
    readOnly: Boolean = false,
    /** 键盘类型等（金额栏用数字键盘）；默认行为不变。 */
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    password: Boolean = false,
) {
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = WxDim.TEXT_FIELD_MIN_HEIGHT.dp)
            .background(Wx.bg1, RoundedCornerShape(4.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty() && placeholder != null) {
            Text(placeholder, fontSize = 17.sp, color = Wx.fg2, maxLines = 1)
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            enabled = enabled,
            readOnly = readOnly,
            keyboardOptions = if (password) {
                KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password)
            } else keyboardOptions,
            visualTransformation = if (password) {
                androidx.compose.ui.text.input.PasswordVisualTransformation()
            } else androidx.compose.ui.text.input.VisualTransformation.None,
            textStyle = TextStyle(fontSize = 17.sp, lineHeight = 24.sp, color = if (readOnly) Wx.fg1 else Wx.fg0),
            cursorBrush = SolidColor(Wx.brand),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

// ----------------------------------------------------------------------
// 对话框 / 菜单 / 提示条
// ----------------------------------------------------------------------

/** 微信式对话框：灰白居中、12dp 圆角、底部文字按钮带上下分割线。 */
@Composable
internal fun WxDialog(
    onDismiss: () -> Unit,
    title: String? = null,
    text: String? = null,
    content: (@Composable () -> Unit)? = null,
    confirmText: String? = null,
    onConfirm: (() -> Unit)? = null,
    confirmEnabled: Boolean = true,
    dismissText: String? = null,
    onDismissConfirm: (() -> Unit)? = null,
    destructive: Boolean = false,
    /** 底栏的删除位染红（destructive 染的是确认位；删除在删除位时用它）。 */
    dismissDestructive: Boolean = false,
    /** 底栏中间的第三个动作（如「发消息」），绿色文字钮。 */
    middleText: String? = null,
    onMiddle: (() -> Unit)? = null,
    /**
     * 内容滚到底部的请求 key：值变化（或从 null 变为非 null）时把滚动内容区滚到底——
     * 给「点『按比例』后比例设置在首屏外」这类弹窗用（2026-12-27）。null = 不动。
     */
    scrollToBottomKey: Any? = null,
) {
    Dialog(onDismissRequest = onDismiss) {
        val configuration = LocalConfiguration.current
        val scroll = rememberScrollState()
        // 请求 key 变化（含弹窗刚挂起时已带着请求）：等首帧布局量出内容高度再滚到底。
        LaunchedEffect(scrollToBottomKey) {
            if (scrollToBottomKey != null) {
                withFrameNanos { }
                scroll.animateScrollTo(scroll.maxValue.coerceAtLeast(0))
            }
        }
        Surface(
            shape = RoundedCornerShape(WxDim.DIALOG_CORNER.dp),
            color = Wx.bg2,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .widthIn(max = WxDim.DIALOG_WIDTH.dp)
                // 内容再长也不超过屏幕 85%，底栏按钮始终可见（超出部分内容区滚动）。
                .heightIn(max = (configuration.screenHeightDp * 0.85f).dp),
        ) {
            Column {
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(scroll)
                        .padding(
                            start = 24.dp, top = 32.dp, end = 24.dp, bottom = 16.dp,
                        )
                        .fillMaxWidth(),
                ) {
                    if (!title.isNullOrBlank()) {
                        Text(
                            title,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Wx.fg0,
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                    if (!text.isNullOrBlank()) {
                        Text(
                            text,
                            fontSize = 14.sp,
                            lineHeight = 22.sp,
                            color = Wx.fg1,
                            modifier = Modifier.padding(top = if (title == null) 0.dp else 12.dp),
                        )
                    }
                    content?.invoke()
                }
                if (confirmText != null || dismissText != null || middleText != null) {
                    Box(Modifier.fillMaxWidth().height(1.dp).background(Wx.line))
                    Row(modifier = Modifier.height(56.dp)) {
                        var placed = false
                        if (dismissText != null) {
                            DialogButton(
                                dismissText,
                                if (dismissDestructive) Wx.red else Wx.fg0,
                                onClick = { onDismissConfirm?.invoke(); onDismiss() },
                            )
                            placed = true
                        }
                        if (middleText != null) {
                            if (placed) Box(Modifier.width(1.dp).fillMaxHeight().background(Wx.line))
                            DialogButton(middleText, Wx.brand, onClick = { onMiddle?.invoke() })
                            placed = true
                        }
                        if (confirmText != null) {
                            if (placed) Box(Modifier.width(1.dp).fillMaxHeight().background(Wx.line))
                            DialogButton(
                                confirmText,
                                if (destructive) Wx.red else Wx.brand,
                                enabled = confirmEnabled,
                                onClick = { if (confirmEnabled) { onConfirm?.invoke(); onDismiss() } },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 对话框底部按钮：占满剩余宽度，点击有 ripple；[enabled] false 时整钮变灰不可点。 */
@Composable
private fun RowScope.DialogButton(text: String, color: Color, onClick: () -> Unit, enabled: Boolean = true) {
    val ink = if (enabled) color else Wx.fg3
    Box(
        modifier = Modifier
            .weight(1f)
            .fillMaxSize()
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = ink)
    }
}

// ----------------------------------------------------------------------
// 底部弹出选择单（action sheet）
// ----------------------------------------------------------------------

/** [WxActionSheet] 的一行。 */
internal data class WxActionSheetItem(
    val label: String,
    /** 一行灰色小字说明（内置档位的差别）；空白不显示。 */
    val note: String = "",
    /** 当前行：label 染品牌色、行首打绿勾。 */
    val selected: Boolean = false,
)

/**
 * 微信式底部弹出选择单：上半屏变暗，下半屏是一组圆角条目（点第 [onSelectItem] 行，调用方
 * 负责关掉），外加单独一格的取消键；点空白、下滑、系统返回键都走 [onDismiss]。底层用
 * [ModalBottomSheet]（定位、insets、下滑手势都是它管），微信皮自己包。比 [WxDarkMenu] 适合
 * 「从 N 项里选一个」的表单场景——浮层盖住正文，这个铺满宽度、不遮内容。
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun WxActionSheet(
    onDismiss: () -> Unit,
    items: List<WxActionSheetItem>,
    cancelText: String,
    modifier: Modifier = Modifier,
    onSelectItem: (index: Int) -> Unit = {},
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Color.Transparent,
        tonalElevation = 0.dp,
        dragHandle = null,
    ) {
        Column(modifier.fillMaxWidth().padding(horizontal = 8.dp).navigationBarsPadding()) {
            // 条目多了就内部滚动、压住高度上限：取消键必须一直在底部够得着。
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = SHEET_MAX_CONTENT.dp)
                    .verticalScroll(rememberScrollState())
                    .background(Wx.bg2, RoundedCornerShape(WxDim.DIALOG_CORNER.dp))
                    .padding(vertical = 4.dp),
            ) {
                items.forEachIndexed { index, item ->
                    if (index > 0) {
                        Box(Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(1.dp).background(Wx.line))
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = WxDim.CELL_MIN_HEIGHT.dp)
                            .clickable { onSelectItem(index) }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        if (item.selected) {
                            val brand = Wx.brand
                            androidx.compose.foundation.Canvas(Modifier.size(20.dp)) {
                                val path = androidx.compose.ui.graphics.Path()
                                path.moveTo(size.width * 0.15f, size.height * 0.55f)
                                path.lineTo(size.width * 0.42f, size.height * 0.82f)
                                path.lineTo(size.width * 0.85f, size.height * 0.18f)
                                drawPath(
                                    path, brand,
                                    style = androidx.compose.ui.graphics.drawscope.Stroke(
                                        width = 2.2.dp.toPx(),
                                        cap = androidx.compose.ui.graphics.StrokeCap.Round,
                                        join = androidx.compose.ui.graphics.StrokeJoin.Round,
                                    ),
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                item.label,
                                fontSize = 17.sp,
                                lineHeight = 23.sp,
                                color = if (item.selected) Wx.brand else Wx.fg0,
                            )
                            if (item.note.isNotBlank()) {
                                Text(item.note, fontSize = 13.sp, lineHeight = 18.sp, color = Wx.fg1)
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Wx.bg2, RoundedCornerShape(WxDim.DIALOG_CORNER.dp))
                    .clickable(onClick = onDismiss)
                    .padding(vertical = 16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(cancelText, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Wx.fg0)
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

/** [WxActionSheet] 条目区的滚动上限（dp）：超过它内部滚动，取消键不被顶出屏幕。 */
private const val SHEET_MAX_CONTENT = 420

/** 长按菜单：保留 M3 DropdownMenu 的定位与关闭行为，换微信深色皮。 */
@Composable
internal fun WxDarkMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = LocalWxPalette.current
    androidx.compose.material3.MaterialTheme(
        colorScheme = palette.toMaterialScheme().copy(
            surface = palette.menuBg,
            surfaceContainer = palette.menuBg,
            surfaceContainerLow = palette.menuBg,
            surfaceContainerHigh = palette.menuBg,
            surfaceContainerHighest = palette.menuBg,
            onSurface = palette.menuFg,
        ),
    ) {
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = onDismiss,
            shape = RoundedCornerShape(WxDim.MENU_CORNER.dp),
            containerColor = palette.menuBg,
            content = content,
        )
    }
}

/** 深色长按菜单里的统一菜单项：52dp / 17sp / menuFg。 */
@Composable
internal fun WxMenuItem(text: String, modifier: Modifier = Modifier, dangerous: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(WxDim.MENU_ITEM_HEIGHT.dp)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            fontSize = 17.sp,
            color = if (dangerous) Wx.red else Wx.menuFg,
        )
    }
}

/** 提示条（待回复 / 手机时间未同步）：warnBg 底，文字在上、文字按钮一行在下；[busy] 时按钮位换转圈。 */
@Composable
internal fun WxNoticeBar(
    text: String,
    modifier: Modifier = Modifier,
    actionText: String? = null,
    onAction: (() -> Unit)? = null,
    secondaryText: String? = null,
    onSecondary: (() -> Unit)? = null,
    tertiaryText: String? = null,
    onTertiary: (() -> Unit)? = null,
    busy: Boolean = false,
    /** [busy] 时显示在转圈右侧的一句短注（如「已等待 12 秒」）；null = 只转圈。 */
    busyNote: String? = null,
    /** [busy] 时转圈旁的「停止」钮（取消这轮生成）；null = 不给取消。 */
    busyCancelText: String? = null,
    onCancel: (() -> Unit)? = null,
    /**
     * 紧凑悬浮样式（2026-12-22，聊天窗口待回复条 / AI 代写条）：单行圆角卡片、左右留边，
     * 文字在左、操作按钮做成胶囊在右，同视频通话页 CallNoticeBar 的排版；配色跟随聊天主题。
     */
    compact: Boolean = false,
) {
    if (compact) {
        val shape = RoundedCornerShape(14.dp)
        Row(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .clip(shape)
                .background(Wx.bg2)
                .border(1.dp, Wx.lineStrong.copy(alpha = 0.55f), shape)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                color = Wx.fg0,
                modifier = Modifier.weight(1f),
            )
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                    color = Wx.brand,
                )
                if (busyNote != null) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        busyNote,
                        fontSize = 12.sp,
                        color = Wx.fg1,
                    )
                }
                if (busyCancelText != null && onCancel != null) {
                    Spacer(Modifier.width(12.dp))
                    Text(
                        busyCancelText,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = Wx.fg0,
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .border(1.dp, Wx.lineStrong, RoundedCornerShape(14.dp))
                            .clickable(onClick = onCancel)
                            .padding(horizontal = 14.dp, vertical = 4.dp),
                    )
                }
            } else if (actionText != null && onAction != null) {
                Spacer(Modifier.width(8.dp))
                Text(
                    actionText,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color.White,
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(Wx.brand)
                        .clickable(onClick = onAction)
                        .padding(horizontal = 14.dp, vertical = 5.dp),
                )
            }
        }
        return
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Wx.warnBg)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(
            text,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            color = Wx.warnInk,
        )
        if (busy || (actionText != null && onAction != null) || (secondaryText != null && onSecondary != null) ||
            (tertiaryText != null && onTertiary != null)
        ) {
            Row(modifier = Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (busy) {
                    // 生成中的待回复条：转圈 + 已等待时长；旁边给「停止」——卡住的请求要能中止。
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = Wx.brand,
                    )
                    if (busyNote != null) {
                        Text(
                            busyNote,
                            fontSize = 13.sp,
                            color = Wx.warnInk,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                    if (busyCancelText != null && onCancel != null) {
                        Spacer(Modifier.width(12.dp))
                        Text(
                            busyCancelText,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = Wx.warnInk,
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .border(1.dp, Wx.warnInk.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
                                .clickable(onClick = onCancel)
                                .padding(horizontal = 14.dp, vertical = 4.dp),
                        )
                    }
                }
                if (!busy && actionText != null && onAction != null) {
                    // 主动作做成实心胶囊按钮：纯色文字看起来像一句提示语，看不出能点
                    // （生成回复）；实心底 + 反色字一眼就是按钮。
                    Text(
                        actionText,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White,
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(Wx.brand)
                            .clickable(onClick = onAction)
                            .padding(horizontal = 14.dp, vertical = 5.dp),
                    )
                }
                if (!busy && secondaryText != null && onSecondary != null) {
                    Text(
                        secondaryText,
                        fontSize = 13.sp,
                        color = Wx.warnInk,
                        modifier = Modifier
                            .padding(start = 16.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .clickable(onClick = onSecondary)
                            .padding(horizontal = 2.dp, vertical = 4.dp),
                    )
                }
                if (!busy && tertiaryText != null && onTertiary != null) {
                    Text(
                        tertiaryText,
                        fontSize = 13.sp,
                        color = Wx.warnInk,
                        modifier = Modifier
                            .padding(start = 16.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .clickable(onClick = onTertiary)
                            .padding(horizontal = 2.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

// ----------------------------------------------------------------------
// 页面推入过渡
// ----------------------------------------------------------------------

/** 微信式推入页的时长与曲线（进出共用 280ms，标准减速）。 */
private val WxPushSpec = tween<IntOffset>(durationMillis = 280, easing = FastOutSlowInEasing)

/**
 * 微信式推入层：[visible] 时内容从右侧滑入盖住底页，退场滑回右侧。
 * 退场动画期间内容仍组合着滑出去——调用方传「最后一次的非空目标」即可，
 * 别因为状态清空（回到 null/""）让内容当场消失。全屏不透明（bg0 打底）。
 */
@Composable
internal fun WxSlideOver(
    visible: Boolean,
    modifier: Modifier = Modifier,
    /** 右滑返回（V3 §5.1：朋友圈个人页要能滑返；其它层不传即为原行为）。 */
    swipeBack: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = slideInHorizontally(WxPushSpec) { it },
        exit = slideOutHorizontally(WxPushSpec) { it },
    ) {
        // 根容器要吃掉空白处的点击：背景不参与事件消费，推入层自身没接到点击时会
        // 漏给底下 Scaffold 同位置的控件（实测：攻略页右上角空白点出了联系人页的「+」菜单）。
        // 子控件自己的点击不受影响（命中测试先走更深的子节点）。
        var base = Modifier
            .fillMaxSize()
            .background(Wx.bg0)
            .clickable(
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                indication = null,
            ) {}
        if (swipeBack != null) {
            base = base.pointerInput(visible) {
                var dragged = 0f
                detectHorizontalDragGestures(
                    onDragStart = { dragged = 0f },
                    onHorizontalDrag = { _, delta -> if (delta > 0f) dragged += delta },
                    onDragEnd = {
                        // 拖过屏幕两成宽就算返回（内容不含横向滚动，不会互相抢手势）。
                        if (dragged > size.width * 0.2f) swipeBack()
                    },
                )
            }
        }
        Box(base) { content() }
    }
}

// ----------------------------------------------------------------------
// 系统栏
// ----------------------------------------------------------------------

/** 把系统栏贴成微信底色；离开页面时恢复传入的 App 主题颜色。 */
@Composable
internal fun WxSystemBars(
    palette: WxPalette,
    restoreStatusBar: Color,
    restoreNavBar: Color,
    restoreDark: Boolean,
) {
    val view = LocalView.current
    val context = LocalContext.current
    val window = remember(context) {
        generateSequence(context) { (it as? android.content.ContextWrapper)?.baseContext }
            .filterIsInstance<android.app.Activity>().firstOrNull()?.window
    }
    DisposableEffect(palette.isDark) {
        if (window != null) {
            window.statusBarColor = palette.bg0.toArgb()
            window.navigationBarColor = palette.bg1.toArgb()
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !palette.isDark
                isAppearanceLightNavigationBars = !palette.isDark
            }
        }
        onDispose {
            if (window != null) {
                window.statusBarColor = restoreStatusBar.toArgb()
                window.navigationBarColor = restoreNavBar.toArgb()
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = !restoreDark
                    isAppearanceLightNavigationBars = !restoreDark
                }
            }
        }
    }
}

// ----------------------------------------------------------------------
// 聊天输入栏
// ----------------------------------------------------------------------

/** 常用 emoji（48 个），Unicode 字符常量，不用图片资源。 */
private val WxEmojiSet = listOf(
    "😀", "😄", "😅", "🤣", "😊", "😍", "🤔", "😎",
    "🥳", "😢", "😭", "😤", "😠", "🤯", "😱", "🥺",
    "😜", "🤗", "🤭", "🤫", "😴", "🤤", "😪", "😵",
    "👍", "👎", "👌", "✌️", "🤝", "🙏", "👏", "💪",
    "❤️", "💔", "💕", "🌹", "🌸", "🌺", "🍀", "⭐",
    "🎉", "🎁", "🔥", "💡", "☕", "🍜", "🍰", "🍺",
)

/** 表情面板一页 8 列 × 3 行，48 个正好两页，左右滑动翻页（正版同款）。 */
private const val WX_EMOJI_COLUMNS = 8
private const val WX_EMOJI_ROWS = 3

/**
 * 微信式输入栏：语音键 - 白色圆角输入框 - 表情键 -「＋」；有字时「＋」淡出、绿色「发送」
 * 淡入（150ms 缩放+透明过渡）。表情键展开/收起输入栏上方的 emoji 面板（8 列 × 3 行一页，
 * 左右滑动翻页、下方页点），展开时收起键盘（正版同款）；「＋」展开/收起 [plusContent]
 * 面板（红包 / 转账 / AI 代发 / 重新生成），两者互斥，返回键先关面板。点输入框本身
 * （面板开着时键盘已经收起，焦点不变、onFocusChanged 不会再来一次）把两个面板都收起。
 * [onInputFocus] 在输入框获得焦点时回调（聊天窗口用它把列表带回最底）。
 * [plusContent] 收到一个 close 回调：项点完要关面板的（重新生成）调它，开对话框的不调。
 */
@Composable
internal fun WxInputBar(
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean,
    placeholder: String,
    sendLabel: String,
    onSend: () -> Unit,
    onVoiceTap: () -> Unit,
    onInputFocus: () -> Unit = {},
    /** 「＋」面板的内容（红包 / 转账 / AI 代发 / 重新生成宫格）；null = 没有「＋」功能。 */
    plusContent: (@Composable (close: () -> Unit) -> Unit)? = null,
) {
    var emojiOpen by remember { mutableStateOf(false) }
    var plusOpen by remember { mutableStateOf(false) }
    BackHandler(enabled = plusOpen || emojiOpen) {
        plusOpen = false
        emojiOpen = false
    }
    val keyboard = LocalSoftwareKeyboardController.current
    // 输入框按下的瞬间收面板：表情面板开着时键盘已收起、焦点还在输入框上，再点它不会有
    // 焦点变化事件，只能看按压态。
    val fieldInteraction = remember { MutableInteractionSource() }
    val fieldPressed by fieldInteraction.collectIsPressedAsState()
    LaunchedEffect(fieldPressed) {
        if (!fieldPressed) return@LaunchedEffect
        val hadPanel = emojiOpen || plusOpen
        emojiOpen = false
        plusOpen = false
        if (hadPanel) keyboard?.show()
    }
    fun setInput(text: String) {
        onValueChange(text)
        // 开始打字就收起「＋」面板：发送键已经占住那个位置，面板没必要还开着。
        if (text.isNotBlank()) plusOpen = false
    }
    Column(modifier = Modifier.background(Wx.bg0)) {
        if (plusOpen && plusContent != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Wx.bg0)
                    .heightIn(min = 168.dp)
                    .padding(horizontal = 20.dp, vertical = 20.dp),
            ) {
                plusContent { plusOpen = false }
            }
        }
        if (emojiOpen) {
            val pages = remember { WxEmojiSet.chunked(WX_EMOJI_COLUMNS * WX_EMOJI_ROWS) }
            val pagerState = rememberPagerState(pageCount = { pages.size })
            Column(Modifier.fillMaxWidth().background(Wx.bg1)) {
                HorizontalPager(state = pagerState, modifier = Modifier.fillMaxWidth()) { page ->
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        pages[page].chunked(WX_EMOJI_COLUMNS).forEach { row ->
                            // 列宽平分屏宽：比 36dp 定宽格子大，窄屏也不挤。
                            Row(Modifier.fillMaxWidth()) {
                                row.forEach { emoji ->
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 40.dp)
                                            .clickable { onValueChange(value + emoji) },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(emoji, fontSize = 26.sp)
                                    }
                                }
                                repeat(WX_EMOJI_COLUMNS - row.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
                // 页点：当前页用正文色，其余用分割线色（fg1/lineStrong 在暗色下几乎同色，分不清）；只有一页时不画。
                if (pages.size > 1) {
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 8.dp),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        repeat(pages.size) { index ->
                            Box(
                                Modifier
                                    .padding(horizontal = 3.dp)
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(if (index == pagerState.currentPage) Wx.fg0 else Wx.lineStrong),
                            )
                        }
                    }
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Wx.bg0)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clickable(onClick = onVoiceTap),
                contentAlignment = Alignment.Center,
            ) {
                WxIcon(WxIcVoice, contentDescription = null, tint = Wx.fg0, modifier = Modifier.size(WxDim.TAB_ICON.dp))
            }
            // 输入框：单行 ~36dp（正文 22sp 行高 + 上下 7dp），多行随内容长高到 4 行。
            Box(
                modifier = Modifier
                    .weight(1f)
                    .background(Wx.bg2, RoundedCornerShape(6.dp))
                    .padding(horizontal = 10.dp, vertical = 7.dp)
                    .defaultMinSize(minHeight = 22.dp),
            ) {
                val textStyle = TextStyle(
                    fontSize = 17.sp,
                    lineHeight = 22.sp,
                    color = Wx.fg0,
                    platformStyle = PlatformTextStyle(includeFontPadding = false),
                )
                BasicTextField(
                    value = value,
                    onValueChange = ::setInput,
                    enabled = enabled,
                    maxLines = 4,
                    textStyle = textStyle,
                    cursorBrush = SolidColor(Wx.brand),
                    interactionSource = fieldInteraction,
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged {
                            if (it.isFocused) {
                                // 键盘弹出（焦点从别处回来）也收面板：两个面板都占着输入栏上方。
                                emojiOpen = false
                                plusOpen = false
                                onInputFocus()
                            }
                        },
                )
                if (value.isEmpty()) {
                    Text(
                        placeholder,
                        style = textStyle.copy(color = Wx.fg2),
                        maxLines = 1,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clickable {
                        emojiOpen = !emojiOpen
                        plusOpen = false
                        // 正版同款：表情面板顶替键盘的位置，开面板先收键盘；焦点留在输入框，
                        // 再点输入框时由上面的按压态把面板收起并把键盘叫回来。
                        if (emojiOpen) keyboard?.hide() else keyboard?.show()
                    },
                contentAlignment = Alignment.Center,
            ) {
                WxIcon(WxIcSticker, contentDescription = null, tint = Wx.fg0, modifier = Modifier.size(WxDim.TAB_ICON.dp))
            }
            // ＋ ↔ 发送：淡出/淡入带轻微缩放，不再瞬切。两侧同高避免行高跳变。
            AnimatedContent(
                targetState = value.isNotBlank(),
                transitionSpec = {
                    (fadeIn(tween(150)) + scaleIn(initialScale = 0.6f, animationSpec = tween(150))) togetherWith
                        (fadeOut(tween(150)) + scaleOut(targetScale = 0.6f, animationSpec = tween(150)))
                },
                contentAlignment = Alignment.Center,
                label = "wx-input-trailing",
            ) { hasText ->
                if (hasText) {
                    Box(
                        modifier = Modifier
                            .height(40.dp)
                            .padding(start = 2.dp, top = 2.dp, bottom = 2.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .background(Wx.brand, RoundedCornerShape(WxDim.SEND_CORNER.dp))
                                .clickable(enabled = enabled, onClick = onSend)
                                .padding(horizontal = 14.dp)
                                .heightIn(min = 32.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(sendLabel, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                        }
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clickable(enabled = plusContent != null) {
                                plusOpen = !plusOpen
                                emojiOpen = false
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        WxIcon(WxIcAdd, contentDescription = null, tint = Wx.fg0, modifier = Modifier.size(WxDim.TAB_ICON.dp))
                    }
                }
            }
        }
    }
}

// ----------------------------------------------------------------------
// 气泡形状
// ----------------------------------------------------------------------

/** 微信气泡：6dp 圆角矩形 + 一侧 6dp 小尾巴（mine 在右，对方在左）。不做 RTL 镜像。 */
internal fun wxBubbleShape(mine: Boolean): Shape = object : Shape {
    override fun createOutline(
        size: androidx.compose.ui.geometry.Size,
        layoutDirection: androidx.compose.ui.unit.LayoutDirection,
        density: Density,
    ): androidx.compose.ui.graphics.Outline {
        val r = with(density) { 6.dp.toPx() }
        val tail = with(density) { 6.dp.toPx() }
        val top = with(density) { 14.dp.toPx() }
        val w = size.width
        val h = size.height
        val path = androidx.compose.ui.graphics.Path()
        if (mine) {
            // 主体占 [0, w - tail]
            val bodyRight = w - tail
            path.addRoundRect(androidx.compose.ui.geometry.RoundRect(0f, 0f, bodyRight, h, CornerRadius(r)))
            // 尾巴：贴在主体右缘外侧的实心三角
            path.moveTo(bodyRight, top)
            path.lineTo(w, top + tail)
            path.lineTo(bodyRight, top + 2 * tail)
            path.close()
        } else {
            // 镜像：主体占 [tail, w]
            path.addRoundRect(androidx.compose.ui.geometry.RoundRect(tail, 0f, w, h, CornerRadius(r)))
            path.moveTo(tail, top)
            path.lineTo(0f, top + tail)
            path.lineTo(tail, top + 2 * tail)
            path.close()
        }
        return androidx.compose.ui.graphics.Outline.Generic(path)
    }
}

/** [WxPlusPanel] 的一个入口。 */
internal data class WxPlusItem(
    val label: String,
    val icon: WxIconData,
    val tint: Color,
    val onClick: () -> Unit,
)

/**
 * 「＋」面板（红包 / 转账 / AI 代发）：微信式宫格，对齐正版——每格 60dp 微灰圆角块
 * （bg1，比面板底色浅一档，不是纯白）+ 单色图标（正版「＋」宫格全黑，彩色只在别处用）
 * + 名称，一行最多四个；[WxInputBar] 负责展开与关闭，这里只画。
 */
@Composable
internal fun WxPlusPanel(items: List<WxPlusItem>) {
    Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
        items.chunked(4).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { item ->
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(onClick = item.onClick)
                            .padding(vertical = 2.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(60.dp)
                                .background(Wx.bg1, RoundedCornerShape(15.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            WxIcon(item.icon, contentDescription = item.label, tint = item.tint, modifier = Modifier.size(28.dp))
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(item.label, fontSize = 12.sp, color = Wx.fg1, maxLines = 1)
                    }
                }
                repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/**
 * 整页遮罩：微信不可用时（总开关关闭 / 没有绑定正文会话）盖住全部内容，吞掉所有
 * 点击，只留居中的图标、说明文字和可选按钮（如「去设置」）。
 */
@Composable
internal fun WxBlockMask(
    message: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: () -> Unit = {},
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Wx.bg0)
            .pointerInput(Unit) { awaitPointerEventScope { while (true) { awaitPointerEvent() } } },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            WxIcon(WxIcChats, Wx.fg3, modifier = Modifier.size(56.dp))

            Spacer(Modifier.height(16.dp))
            Text(
                message,
                fontSize = 15.sp,
                color = Wx.fg1,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.padding(horizontal = 32.dp),
            )
            if (actionLabel != null) {
                Spacer(Modifier.height(20.dp))
                Surface(
                    onClick = onAction,
                    shape = RoundedCornerShape(WxDim.BUTTON_CORNER.dp),
                    color = Wx.bg0,
                    border = androidx.compose.foundation.BorderStroke(1.dp, Wx.brand),
                ) {
                    Text(
                        actionLabel,
                        fontSize = 15.sp,
                        color = Wx.brand,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp),
                    )
                }
            }
        }
    }
}

// ----------------------------------------------------------------------
// 长按菜单（真微信样式）与多选
// ----------------------------------------------------------------------

/** 真微信样式深色横条菜单的项：高 44dp、17sp、横排，文字左右各留 14dp。 */
@Composable
internal fun WxBubbleMenuItem(text: String, dangerous: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .height(44.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, fontSize = 17.sp, color = if (dangerous) Wx.red else Wx.menuFg, maxLines = 1)
    }
}

/**
 * 真微信样式的长按菜单：深色横条贴在气泡上方（自己发的右对齐、对方的左对齐），
 * 横排放不下时折行，下缘带指向气泡的小三角；点菜单外任意处关闭。
 * [anchor] 是气泡在窗口坐标系的 bounds（气泡 onGloballyPositioned 捕获）。
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun WxBubbleMenu(
    expanded: Boolean,
    anchor: androidx.compose.ui.geometry.Rect?,
    mine: Boolean,
    onDismiss: () -> Unit,
    content: @Composable RowScope.() -> Unit,
) {
    if (!expanded || anchor == null) return
    val density = LocalDensity.current
    val screenWidth = with(density) { androidx.compose.ui.platform.LocalContext.current.resources.displayMetrics.widthPixels.toDp() }
    // 气泡靠左半屏 → 菜单左对齐（三角在左），靠右 → 右对齐。
    val alignLeft = with(density) { anchor.center.x < screenWidth.toPx() / 2f }
    androidx.compose.ui.window.Popup(
        popupPositionProvider = object : androidx.compose.ui.window.PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: androidx.compose.ui.unit.IntRect,
                windowSize: androidx.compose.ui.unit.IntSize,
                layoutDirection: androidx.compose.ui.unit.LayoutDirection,
                popupContentSize: androidx.compose.ui.unit.IntSize,
            ): androidx.compose.ui.unit.IntOffset {
                // 定位完全按调用方传的 [anchor]（窗口坐标）：通讯录与聊天气泡的长按菜单都贴手指。
                // 系统的 anchorBounds 是 Popup 父布局的 bounds（整行/整列），
                // 拿它定位会让 x 跑到行首。
                val maxX = (windowSize.width - popupContentSize.width - 8).coerceAtLeast(8)
                val x = if (alignLeft) {
                    anchor.left.roundToInt().coerceIn(8, maxX)
                } else {
                    (anchor.right - popupContentSize.width).roundToInt().coerceIn(8, maxX)
                }
                var y = anchor.top.roundToInt() - popupContentSize.height - 10
                // 上方放不下（贴近顶栏）：翻到锚点下方。
                if (y < 60) y = anchor.bottom.roundToInt() + 10
                return androidx.compose.ui.unit.IntOffset(x, y)
            }
        },
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.PopupProperties(focusable = true),
    ) {
        val menuBg = Wx.menuBg
        Column {
            Surface(
                shape = RoundedCornerShape(WxDim.MENU_CORNER.dp),
                color = menuBg,
                shadowElevation = 8.dp,
            ) {
                androidx.compose.foundation.layout.FlowRow(
                    modifier = Modifier.padding(vertical = 2.dp).widthIn(max = screenWidth - 16.dp),
                    maxItemsInEachRow = 5,
                ) { content() }
            }
            // 指向气泡的小三角（实心菱形，与菜单同色）。
            androidx.compose.foundation.Canvas(Modifier.size(12.dp, 6.dp)) {
                val w = size.width
                val h = size.height
                val cx = if (alignLeft) 24.dp.toPx() else w - 24.dp.toPx()
                val path = androidx.compose.ui.graphics.Path()
                path.moveTo(cx - 6.dp.toPx(), 0f)
                path.lineTo(cx, h)
                path.lineTo(cx + 6.dp.toPx(), 0f)
                path.close()
                drawPath(path, menuBg)
            }
        }
    }
}

/** 多选模式的圆形勾选框：未选空心，选中品牌绿底白勾。 */
@Composable
internal fun WxSelectCircle(selected: Boolean) {
    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(androidx.compose.foundation.shape.CircleShape)
            .then(
                if (selected) Modifier.background(Wx.brand)
                else Modifier.border(1.5.dp, Wx.fg2, androidx.compose.foundation.shape.CircleShape)
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            androidx.compose.foundation.Canvas(Modifier.size(12.dp)) {
                val w = size.width
                val h = size.height
                val path = androidx.compose.ui.graphics.Path()
                path.moveTo(w * 0.15f, h * 0.55f)
                path.lineTo(w * 0.42f, h * 0.8f)
                path.lineTo(w * 0.85f, h * 0.22f)
                drawPath(
                    path, Color.White,
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round),
                )
            }
        }
    }
}

// ----------------------------------------------------------------------
// 图片位（聊天气泡与朋友圈共用）：外框、自适应高度、简述角标
// ----------------------------------------------------------------------

/** 自适应高度的限幅：高 = 宽 × 真实高宽比，夹在 0.5~1.6 倍宽之间（长图不至于撑爆列表）。 */
private const val WX_IMAGE_MIN_RATIO = 0.5f
private const val WX_IMAGE_MAX_RATIO = 1.6f

private val wxImageRatioCache = java.util.concurrent.ConcurrentHashMap<String, Float>()

/**
 * 图片的真实高宽比（高/宽）：只读文件头、不解码位图；文件缺失或读不出来返回 null。
 * 结果按「路径 + 修改时间 + 大小」缓存，图被重新生成后不会拿到旧比例。
 */
internal fun wxImageHeightRatio(file: File): Float? {
    if (!file.isFile) return null
    val key = "${file.path}:${file.lastModified()}:${file.length()}"
    wxImageRatioCache[key]?.let { return it }
    val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    android.graphics.BitmapFactory.decodeFile(file.path, opts)
    val ratio = if (opts.outWidth > 0 && opts.outHeight > 0) opts.outHeight.toFloat() / opts.outWidth else null
    if (ratio != null) {
        if (wxImageRatioCache.size > 512) wxImageRatioCache.clear()
        wxImageRatioCache[key] = ratio
    }
    return ratio
}

/** 图片/视频位的外框：像装裱照片——圆角白色卡纸衬一圈，内嵌发丝线，底下垫极浅投影。 */
internal fun Modifier.wxMediaFrame(): Modifier = composed {
    val outerShape = RoundedCornerShape(WxDim.MEDIA_FRAME_CORNER.dp)
    val innerShape = RoundedCornerShape((WxDim.MEDIA_FRAME_CORNER - 2).dp)
    val matte = Wx.bg2 // 卡纸：亮色白、暗色深板，随主题
    val line = Wx.lineStrong
    this
        .shadow(2.dp, outerShape)
        .clip(outerShape)
        .background(matte)
        .padding(WxDim.FRAME_MATTE.dp)
        .clip(innerShape)
        .drawWithContent {
            drawContent()
            // 发丝线画在内缘上，让卡纸和图的分界始终可见（上一版压在图边缘的线太淡看不见）。
            drawRoundRect(
                color = line,
                cornerRadius = CornerRadius(innerShape.topStart.toPx(size, this)),
                style = Stroke(width = 1.dp.toPx()),
            )
        }
}

/** 简述板的高度上限：太长的提示词在板内上下滚动看，不把列表撑到没边。 */
private val WxDeclareBoardMaxHeight = 420.dp

/**
 * 一张图片位：宽固定、高按图片真实高宽比自适应（[adaptTo] 传图片文件；读不出比例时用
 * [fallbackHeight]），带 [wxMediaFrame] 外框和右下角「简述」角标。
 * 点图是 [onOpen]（大图查看器，里面不再重复简述）；点角标，图片位原地换成随主题的简述板
 * （亮色白板、暗色黑板）：上面是 declare 全文，分割线之下是图的原始提示词 [prompt]
 * （`[image]…[/image]` 里的内容），板高有限、内容太长时板内滚动，再点一下回到图。
 * [interactive] 为 false（多选模式）时位内的点击都不挂：气泡内 enabled=false 的 clickable
 * 照样吃掉 down 事件，外层负责勾选的 clickable 收不到，多选就只能选到进多选的那一条。
 */
@Composable
internal fun WxMediaSlot(
    width: Dp,
    fallbackHeight: Dp,
    declare: String,
    onOpen: () -> Unit,
    adaptTo: File? = null,
    prompt: String = "",
    interactive: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    val ratio = adaptTo?.let { remember(it) { wxImageHeightRatio(it) } }
    val imageHeight = ratio?.let { width * it.coerceIn(WX_IMAGE_MIN_RATIO, WX_IMAGE_MAX_RATIO) } ?: fallbackHeight
    var showDeclare by remember(declare) { mutableStateOf(false) }
    val promptText = prompt.trim()
    Box(
        Modifier
            .width(width)
            // 简述板至少占图的高度，文字更长时向下撑开（到上限为止，板内滚动），不截断。
            .then(
                if (showDeclare) Modifier.heightIn(min = imageHeight, max = WxDeclareBoardMaxHeight)
                else Modifier.height(imageHeight),
            )
            .wxMediaFrame()
            .background(if (showDeclare) Wx.bg2 else Color.Transparent)
            .then(
                if (interactive) Modifier.clickable { if (showDeclare) showDeclare = false else onOpen() }
                else Modifier,
            ),
    ) {
        if (showDeclare) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(10.dp),
            ) {
                if (declare.isNotBlank()) {
                    Text(declare, color = Wx.fg0, fontSize = 13.sp, lineHeight = 19.sp)
                }
                if (promptText.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(Wx.lineStrong))
                    Spacer(Modifier.height(8.dp))
                    Text(promptText, color = Wx.fg1, fontSize = 12.sp, lineHeight = 17.sp)
                }
            }
        } else {
            content()
        }
        // V3 §5.3：有 declare 或至少有提示词就显示「简述」角标（陌生人配图原来只有提示词，
        // 角标因此永不出现）；板里 declare 空就只显示提示词段。
        if ((declare.isNotBlank() || promptText.isNotBlank()) && interactive) {
            WxDeclareChip(active = showDeclare, modifier = Modifier.align(Alignment.BottomEnd)) {
                showDeclare = !showDeclare
            }
        }
    }
}

/** 「简述」角标：半透明黑底白字；[active]（正显示简述板）时换成品牌色底，表示点它切回图片。 */
@Composable
internal fun WxDeclareChip(active: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Text(
        stringResource(R.string.wx_media_declare),
        color = Color.White,
        fontSize = 10.sp,
        lineHeight = 14.sp,
        modifier = modifier
            .padding(6.dp)
            .background(if (active) Wx.brand else Color.Black.copy(alpha = 0.45f), RoundedCornerShape(4.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 2.dp),
    )
}

// ----------------------------------------------------------------------
// 顶部横幅（页内与全局共用）
// ----------------------------------------------------------------------

/**
 * 微信样式的顶部横幅：12dp 圆角、bg2 底、8dp 阴影，36dp 头像 + 标题/预览 + 角标。
 * 5 秒自动消失（[token] 变化即重新计时），点击整个横幅触发 [onClick]。
 * 页内（WechatScreen）与 app 全局（WxGlobalBannerHost）共用这一个组件。
 */
@Composable
internal fun WxBanner(
    token: Any,
    avatar: @Composable () -> Unit,
    title: String,
    preview: String,
    badge: Int,
    onDismiss: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(token) {
        kotlinx.coroutines.delay(5000)
        onDismiss()
    }
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = Wx.bg2,
        shadowElevation = 8.dp,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            avatar()
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Wx.fg0, maxLines = 1)
                Text(preview, fontSize = 12.sp, color = Wx.fg1, maxLines = 1)
            }
            if (badge > 0) {
                Spacer(Modifier.width(6.dp))
                WxBadge(badge)
            }
        }
    }
}
