package app.tellev.feature.wechat

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.focus.onFocusChanged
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
import androidx.core.view.WindowCompat
import app.tellev.LocalTellevGraph
import app.tellev.R
import app.tellev.core.wechat.WxChat
import app.tellev.core.wechat.WechatData
import app.tellev.feature.chat.ChatSessionAssets
import coil.compose.SubcomposeAsyncImage
import java.io.File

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
    actions: @Composable RowScope.() -> Unit = {},
    overlay: Boolean = false,
) {
    val bg = if (overlay) Color.Transparent else Wx.bg0
    val ink = if (overlay) Color.White else Wx.fg0
    // 带副标题的顶栏加高 16dp：标题/副标题居中，底下留出呼吸空间（之前副标题贴着消息区）。
    val barHeight = WxDim.TOP_BAR + if (subtitle != null) 16 else 0
    Column(modifier = modifier.background(bg)) {
        Row(
            modifier = Modifier
                .statusBarsPadding()
                .fillMaxWidth()
                .height(barHeight.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                Box(
                    modifier = Modifier
                        .size(WxDim.TOP_BAR.dp)
                        .clickable(onClick = onBack),
                    contentAlignment = Alignment.Center,
                ) {
                    WxIcon(WxIcBack, contentDescription = null, tint = ink, modifier = Modifier.size(24.dp))
                }
            } else {
                Spacer(Modifier.width(8.dp))
            }
            Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                if (titleAnnotated != null) {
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
                    Text(subtitle, fontSize = 11.sp, color = if (overlay) Color.White.copy(alpha = 0.8f) else Wx.fg1)
                }
            }
            Row(modifier = Modifier.height(barHeight.dp), verticalAlignment = Alignment.CenterVertically) {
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

/** 群头像：白底圆角方形，成员九宫格（最多 9 格，不满左上对齐）。 */
@Composable
internal fun WxGroupAvatar(data: WechatData, chat: WxChat, size: Dp) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(WxDim.AVATAR_CORNER.dp))
            .background(Wx.bg2),
    ) {
        val members = chat.memberIds.take(9)
        val cell = (size - 4.dp) / 3
        Column(
            modifier = Modifier.padding(2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            members.chunked(3).forEach { rowMembers ->
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    rowMembers.forEach { memberId ->
                        val contact = data.contact(memberId)
                        WxAvatar(
                            file = rememberWxAvatarFile(contact),
                            name = contact?.displayName().orEmpty(),
                            size = cell,
                            corner = 0.dp,
                        )
                    }
                    // 不满 3 个时左上对齐（留空即可）
                }
            }
        }
    }
}

/**
 * 「我」的内置默认头像（有设计感的固定配色矢量，仅「我」可选，不开放给联系人）。
 * userInfo.avatarPath 以 `builtin:<1-based 序号>` 存储；这是唯一的解析入口。
 */
internal val WX_DEFAULT_AVATARS: List<Int> = listOf(
    app.tellev.R.drawable.wx_avatar_01,
    app.tellev.R.drawable.wx_avatar_02,
    app.tellev.R.drawable.wx_avatar_03,
    app.tellev.R.drawable.wx_avatar_04,
    app.tellev.R.drawable.wx_avatar_05,
    app.tellev.R.drawable.wx_avatar_06,
    app.tellev.R.drawable.wx_avatar_07,
    app.tellev.R.drawable.wx_avatar_08,
)

internal const val WX_AVATAR_BUILTIN_PREFIX = "builtin:"

/** 「我」的唯一头像来源：内置默认头像 / 上传的图片 / 绑定的角色卡图，否则品牌绿底白字首字。 */
@Composable
internal fun WxMeAvatar(data: WechatData, sessionCharacterId: String?, size: Dp, modifier: Modifier = Modifier) {
    val stored = data.userInfo.avatarPath
    if (stored.startsWith(WX_AVATAR_BUILTIN_PREFIX)) {
        val index = stored.removePrefix(WX_AVATAR_BUILTIN_PREFIX).toIntOrNull()
        val res = index?.let { WX_DEFAULT_AVATARS.getOrNull(it - 1) }
        if (res != null) {
            androidx.compose.foundation.Image(
                androidx.compose.ui.res.painterResource(res),
                contentDescription = null,
                modifier = modifier
                    .size(size)
                    .clip(RoundedCornerShape(WxDim.AVATAR_CORNER.dp)),
            )
            return
        }
    } else if (stored.isNotBlank()) {
        val graph = LocalTellevGraph.current
        val file = remember(stored) { java.io.File(graph.dataStore.layout.root.toFile(), stored) }
        WxAvatar(file = file, name = data.userInfo.nickname, size = size, modifier = modifier)
        return
    }
    val graph = LocalTellevGraph.current
    val file = remember(sessionCharacterId) {
        sessionCharacterId?.takeIf { it.isNotBlank() }?.let {
            ChatSessionAssets.characterCardFile(it, graph.dataStore.layout)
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
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(WxDim.DIALOG_CORNER.dp),
            color = Wx.bg2,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .widthIn(max = WxDim.DIALOG_WIDTH.dp),
        ) {
            Column {
                Column(
                    modifier = Modifier.padding(
                        start = 24.dp, top = 32.dp, end = 24.dp, bottom = 16.dp,
                    ).fillMaxWidth(),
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
    busy: Boolean = false,
) {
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
        if (busy || (actionText != null && onAction != null) || (secondaryText != null && onSecondary != null)) {
            Row(modifier = Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (busy) {
                    // 生成中的待回复条：动作还在跑，转圈顶掉按钮——再点也没有了。
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = Wx.brand,
                    )
                }
                if (!busy && actionText != null && onAction != null) {
                    Text(
                        actionText,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = Wx.brand,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .clickable(onClick = onAction)
                            .padding(horizontal = 2.dp, vertical = 4.dp),
                    )
                }
                if (secondaryText != null && onSecondary != null) {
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
    content: @Composable () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = slideInHorizontally(WxPushSpec) { it },
        exit = slideOutHorizontally(WxPushSpec) { it },
    ) {
        Box(Modifier.fillMaxSize().background(Wx.bg0)) { content() }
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

/** 常用 emoji（8 列 × 6 行），Unicode 字符常量，不用图片资源。 */
private val WxEmojiSet = listOf(
    "😀", "😄", "😅", "🤣", "😊", "😍", "🤔", "😎",
    "🥳", "😢", "😭", "😤", "😠", "🤯", "😱", "🥺",
    "😜", "🤗", "🤭", "🤫", "😴", "🤤", "😪", "😵",
    "👍", "👎", "👌", "✌️", "🤝", "🙏", "👏", "💪",
    "❤️", "💔", "💕", "🌹", "🌸", "🌺", "🍀", "⭐",
    "🎉", "🎁", "🔥", "💡", "☕", "🍜", "🍰", "🍺",
)

/**
 * 微信式输入栏：语音键 - 白色圆角输入框 - 表情键 -「＋」；有字时「＋」淡出、绿色「发送」
 * 淡入（150ms 缩放+透明过渡）。表情键展开/收起输入栏上方的 48 宫格 emoji 面板。
 * [onInputFocus] 在输入框获得焦点时回调（聊天窗口用它把列表带回最底）。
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
    onPlusTap: () -> Unit,
    onInputFocus: () -> Unit = {},
) {
    var emojiOpen by remember { mutableStateOf(false) }
    Column(modifier = Modifier.background(Wx.bg0)) {
        if (emojiOpen) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Wx.bg1)
                    .heightIn(max = 240.dp)
                    .padding(8.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    WxEmojiSet.chunked(8).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { emoji ->
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clickable { onValueChange(value + emoji) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(emoji, fontSize = 24.sp)
                                }
                            }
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
                    onValueChange = onValueChange,
                    enabled = enabled,
                    maxLines = 4,
                    textStyle = textStyle,
                    cursorBrush = SolidColor(Wx.brand),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { if (it.isFocused) onInputFocus() },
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
                    .clickable { emojiOpen = !emojiOpen },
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
                            .clickable(onClick = onPlusTap),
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
                val x = if (alignLeft) {
                    anchorBounds.left.coerceAtLeast(8)
                } else {
                    (anchorBounds.right - popupContentSize.width).coerceAtMost(windowSize.width - popupContentSize.width - 8)
                }
                var y = anchorBounds.top - popupContentSize.height - 10
                // 上方放不下（贴近顶栏）：翻到气泡下方。
                if (y < 60) y = anchorBounds.bottom + 10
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

/**
 * 一张图片位：宽固定、高按图片真实高宽比自适应（[adaptTo] 传图片文件；读不出比例时用
 * [fallbackHeight]），带 [wxMediaFrame] 外框和右下角「简述」角标。
 * 点图是 [onOpen]（大图查看器，里面不再重复简述）；点角标，图片位原地换成随主题的简述板
 * （亮色白板、暗色黑板，上面是 declare 全文），再点一下回到图。
 */
@Composable
internal fun WxMediaSlot(
    width: Dp,
    fallbackHeight: Dp,
    declare: String,
    onOpen: () -> Unit,
    adaptTo: File? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val ratio = adaptTo?.let { remember(it) { wxImageHeightRatio(it) } }
    val imageHeight = ratio?.let { width * it.coerceIn(WX_IMAGE_MIN_RATIO, WX_IMAGE_MAX_RATIO) } ?: fallbackHeight
    var showDeclare by remember(declare) { mutableStateOf(false) }
    Box(
        Modifier
            .width(width)
            // 简述板至少占图的高度，文字更长时向下撑开，不截断。
            .then(if (showDeclare) Modifier.heightIn(min = imageHeight) else Modifier.height(imageHeight))
            .wxMediaFrame()
            .background(if (showDeclare) Wx.bg2 else Color.Transparent)
            .clickable { if (showDeclare) showDeclare = false else onOpen() },
    ) {
        if (showDeclare) {
            Text(
                declare,
                color = Wx.fg0,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                modifier = Modifier.padding(10.dp),
            )
        } else {
            content()
        }
        if (declare.isNotBlank()) {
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
