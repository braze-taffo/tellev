package app.tellev.feature.wechat

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import app.tellev.core.wechat.WX_WX_THEME_CLASSIC
import app.tellev.core.wechat.WX_WX_THEME_NIGHT
import app.tellev.ui.theme.ThemeAccent
import app.tellev.ui.theme.darkColors
import app.tellev.ui.theme.lightColors

/**
 * 微信调色板：亮色全部来自 WeUI 2.4 官方 token，暗色来自 WeUI 的
 * `data-weui-theme=dark`。本文件是微信页唯一允许出现 `Color(0x...)` 字面量的地方；
 * 组件一律通过 [Wx] 门面取色。尺寸与字号见 [WxDim]。
 */
@Immutable
data class WxPalette(
    val isDark: Boolean,
    val brand: Color,
    val brandPressed: Color,
    val link: Color,
    val red: Color,
    val orange: Color,
    val fg0: Color,
    val fg1: Color,
    val fg2: Color,
    val fg3: Color,
    val line: Color,
    val lineStrong: Color,
    val bg0: Color,
    val bg1: Color,
    val bg2: Color,
    val active: Color,
    val pinned: Color,
    val bubbleMine: Color,
    val menuBg: Color,
    val menuFg: Color,
    val warnBg: Color,
    val warnInk: Color,
    val redpacketTop: Color,
    val redpacketBottom: Color,
    /** 已拆开的红包（已领取/抢完）：浅米橙纸色，与未拆的亮橙红区分。 */
    val redpacketOpenedTop: Color,
    val redpacketOpenedBottom: Color,
    val transferBg: Color,
    val transferCoin: Color,
    val coverTop: Color,
    val coverBottom: Color,
    val videoPosterBg: Color,
    val transferInk: Color,
    val transferDivider: Color,
    val moments: Color,
    val tabInactive: Color,
    val blue: Color,
    val purple: Color,
    val green: Color,
    val coral: Color,
    /** 攻略进度的主色（爱心粉）：亮色/暗色两套各一份，组件一律走 [Wx.heart]。 */
    val heart: Color,
)

val WxLightPalette = WxPalette(
    isDark = false,
    brand = Color(0xFF07C160),
    brandPressed = Color(0xFF06AE56),
    link = Color(0xFF576B95),
    red = Color(0xFFFA5151),
    orange = Color(0xFFFA9D3B),
    fg0 = Color(0xFF1A1A1A),
    fg1 = Color(0xFF888888),
    fg2 = Color(0xFFB2B2B2),
    fg3 = Color(0xFFCCCCCC),
    line = Color(0x0D000000),
    lineStrong = Color(0xFFD9D9D9),
    bg0 = Color(0xFFEDEDED),
    bg1 = Color(0xFFF7F7F7),
    bg2 = Color(0xFFFFFFFF),
    active = Color(0xFFECECEC),
    pinned = Color(0xFFF2F2F2),
    bubbleMine = Color(0xFF95EC69),
    menuBg = Color(0xFF4C4C4C),
    menuFg = Color(0xFFFFFFFF),
    warnBg = Color(0xFFFFF7E6),
    warnInk = Color(0xFF8A6A12),
    redpacketTop = Color(0xFFFFB27A),
    redpacketBottom = Color(0xFFF25B45),
    redpacketOpenedTop = Color(0xFFF5D7A3),
    redpacketOpenedBottom = Color(0xFFE9B36A),
    transferBg = Color(0xFFF8D648),
    transferCoin = Color(0xFFF2A93B),
    coverTop = Color(0xFF3B4A5A),
    coverBottom = Color(0xFF15191E),
    videoPosterBg = Color(0xFF222222),
    transferInk = Color(0xFF7A5A12),
    transferDivider = Color(0x338A6A12),
    moments = Color(0xFF3F7DD5),
    tabInactive = Color(0xFF999999),
    blue = Color(0xFF10AEFF),
    purple = Color(0xFF6467F0),
    green = Color(0xFF3CC51F),
    coral = Color(0xFFEB6F6F),
    heart = Color(0xFFFA5A7A),
)

val WxDarkPalette = WxPalette(
    isDark = true,
    brand = Color(0xFF07C160),
    brandPressed = Color(0xFF06AE56),
    link = Color(0xFF7D90A9),
    red = Color(0xFFFA5151),
    orange = Color(0xFFC87D2F),
    fg0 = Color(0xCCFFFFFF),
    fg1 = Color(0x80FFFFFF),
    fg2 = Color(0x4DFFFFFF),
    fg3 = Color(0x33FFFFFF),
    line = Color(0x0DFFFFFF),
    lineStrong = Color(0x4DFFFFFF),
    bg0 = Color(0xFF111111),
    bg1 = Color(0xFF1E1E1E),
    bg2 = Color(0xFF191919),
    active = Color(0xFF373737),
    pinned = Color(0xFF262626),
    bubbleMine = Color(0xFF3EB575),
    menuBg = Color(0xFF404040),
    menuFg = Color(0xFFFFFFFF),
    warnBg = Color(0xFF2E2716),
    warnInk = Color(0xFFE6B84C),
    redpacketTop = Color(0xFFFFB27A),
    redpacketBottom = Color(0xFFF25B45),
    redpacketOpenedTop = Color(0xFFF5D7A3),
    redpacketOpenedBottom = Color(0xFFE9B36A),
    transferBg = Color(0xFFF8D648),
    transferCoin = Color(0xFFF2A93B),
    coverTop = Color(0xFF3B4A5A),
    coverBottom = Color(0xFF15191E),
    videoPosterBg = Color(0xFF222222),
    transferInk = Color(0xFF7A5A12),
    transferDivider = Color(0x338A6A12),
    moments = Color(0xFF3F7DD5),
    tabInactive = Color(0x8CFFFFFF),
    blue = Color(0xFF10AEFF),
    purple = Color(0xFF6467F0),
    green = Color(0xFF3CC51F),
    coral = Color(0xFFEB6F6F),
    heart = Color(0xFFE8708C),
)

val LocalWxPalette = staticCompositionLocalOf { WxLightPalette }

/** 微信官方品牌绿：经典/夜间固定皮肤的种子色。 */
internal val WxGreen = Color(0xFF07C160)

/** RGB → HSV（h 0..360，s/v 0..1），供品牌色派生用。 */
private fun Color.toHsv(): Triple<Float, Float, Float> {
    val max = maxOf(red, green, blue)
    val min = minOf(red, green, blue)
    val d = max - min
    val h = when {
        d == 0f -> 0f
        max == red -> 60f * (((green - blue) / d) % 6f)
        max == green -> 60f * ((blue - red) / d + 2f)
        else -> 60f * ((red - green) / d + 4f)
    }
    return Triple(if (h < 0f) h + 360f else h, if (max == 0f) 0f else d / max, max)
}

/**
 * 用品牌种子色换肤：中性色（背景/文字/分割线）和语义彩色（红包/链接/图标彩色组）
 * 保持微信官方值不动——「微信还是微信，只是品牌氛围随主题变了」。随种子派生的只有：
 * brand/brandPressed（品牌主色与按压态）、bubbleMine（我方气泡）、朋友圈封面渐变。
 * 明暗两套基板就是 [WxLightPalette] / [WxDarkPalette]，派生只改色相相关字段。
 */
internal fun wxThemePalette(isDark: Boolean, brandSeed: Color): WxPalette {
    val base = if (isDark) WxDarkPalette else WxLightPalette
    val (h, s, _) = brandSeed.toHsv()
    fun tone(sMul: Float, v: Float, alpha: Float = 1f) = Color.hsv(h, (s * sMul).coerceIn(0f, 1f), v, alpha)
    return base.copy(
        brand = brandSeed,
        // 按压态：亮色模式加深（v×0.88），暗色模式提亮（各通道 +0.10 封顶）
        brandPressed = if (isDark) Color(
            (brandSeed.red + 0.10f).coerceAtMost(1f),
            (brandSeed.green + 0.10f).coerceAtMost(1f),
            (brandSeed.blue + 0.10f).coerceAtMost(1f),
        ) else tone(1f, 0.88f),
        // 我方气泡：官方亮色 95EC69 是种子色相的浅亮色调，官方暗色 3EB575 是中亮度
        // 色调；低饱和种子（墨黑）在暗色下压成深灰，否则灰底白字对比度不够
        bubbleMine = if (isDark) tone(0.85f, if (s < 0.15f) 0.30f else 0.45f) else tone(0.75f, 0.93f),
        // 朋友圈封面：官方是蓝灰渐变，主题化后换成种子色相的暗调
        coverTop = tone(0.6f, 0.35f),
        coverBottom = tone(0.45f, 0.10f),
    )
}

/**
 * 按微信主题设置解析色板：
 * - [WX_WX_THEME_FOLLOW_APP]：品牌色取 App 当前主题（[accent]）的主色，明暗跟随 [appDark]；
 * - [WX_WX_THEME_CLASSIC]：官方浅色微信；[WX_WX_THEME_NIGHT]：官方夜间微信。
 * 未知设置值回落到跟随 App。
 */
internal fun resolveWxPalette(wxTheme: String, appDark: Boolean, accent: ThemeAccent): WxPalette = when (wxTheme) {
    WX_WX_THEME_CLASSIC -> WxLightPalette
    WX_WX_THEME_NIGHT -> WxDarkPalette
    else -> {
        val scheme = if (appDark) accent.darkColors() else accent.lightColors()
        wxThemePalette(isDark = appDark, brandSeed = scheme.primary)
    }
}

/** 微信页取色门面：全部只读属性，组件里不许出现 Color(0x...)。 */
object Wx {
    val brand: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.brand
    val brandPressed: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.brandPressed
    val link: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.link
    val red: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.red
    val orange: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.orange
    val fg0: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.fg0
    val fg1: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.fg1
    val fg2: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.fg2
    val fg3: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.fg3
    val line: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.line
    val lineStrong: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.lineStrong
    val bg0: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.bg0
    val bg1: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.bg1
    val bg2: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.bg2
    val active: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.active
    val pinned: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.pinned
    val bubbleMine: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.bubbleMine
    val menuBg: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.menuBg
    val menuFg: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.menuFg
    val warnBg: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.warnBg
    val warnInk: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.warnInk
    val redpacketTop: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.redpacketTop
    val redpacketBottom: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.redpacketBottom
    val redpacketOpenedTop: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.redpacketOpenedTop
    val redpacketOpenedBottom: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.redpacketOpenedBottom
    val transferBg: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.transferBg
    val transferCoin: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.transferCoin
    val coverTop: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.coverTop
    val coverBottom: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.coverBottom
    val videoPosterBg: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.videoPosterBg
    val transferInk: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.transferInk
    val transferDivider: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.transferDivider
    val moments: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.moments
    val tabInactive: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.tabInactive
    val blue: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.blue
    val purple: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.purple
    val green: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.green
    val coral: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.coral
    val heart: Color @Composable @ReadOnlyComposable get() = LocalWxPalette.current.heart
}

/**
 * 地图页专属配色（设计纪要 §15；地图色只定义在这里——本文件是微信页唯一允许
 * `Color(0x...)` 字面量的地方）。亮色是浅色平面示意图（米白纸面 / 浅灰路 / 浅蓝水 /
 * 浅绿公园），暗色一套深灰蓝底图；心情五档与图钉类别色两套共用（暗色微调）。
 */
@Immutable
data class WxMapColors(
    /** 纸面底（地图画布底色）。 */
    val paper: Color,
    /** 街区块与描边。 */
    val block: Color,
    val blockLine: Color,
    /** 道路：描边层（宽一档的浅灰）与路面。 */
    val roadCase: Color,
    val roadFill: Color,
    /** 水系与岸线。 */
    val water: Color,
    val waterEdge: Color,
    /** 绿地与小树点。 */
    val park: Color,
    val parkTree: Color,
    /** 雾带 / 雾团（边缘羽化的半透明白 / 夜间深灰蓝）。 */
    val fog: Color,
    /** 地点图钉底与标签底 / 字。 */
    val pinBg: Color,
    val labelBg: Color,
    val labelFg: Color,
    /** 「我」的位置点。 */
    val meDot: Color,
    /** 心情五档小色点：愉悦 / 平静 / 低落 / 烦躁 / 戒备。 */
    val moodJoy: Color,
    val moodCalm: Color,
    val moodLow: Color,
    val moodAnnoy: Color,
    val moodGuard: Color,
    /** 图钉类别色：家 / 公司 / 咖啡 / 学校 / 公园 / 医院 / 其它。 */
    val pinHome: Color,
    val pinWork: Color,
    val pinCafe: Color,
    val pinSchool: Color,
    val pinPark: Color,
    val pinHospital: Color,
    val pinOther: Color,
)

/** 地图浅色底图（亮色微信 / 浅色主题）。 */
val WxMapLight = WxMapColors(
    paper = Color(0xFFF7F5EF),
    block = Color(0xFFEFEDE6),
    blockLine = Color(0xFFE0DDD4),
    roadCase = Color(0xFFE3E1DC),
    roadFill = Color(0xFFFDFDFB),
    water = Color(0xFFCDE4F2),
    waterEdge = Color(0xFFB5D4E8),
    park = Color(0xFFDCEBD5),
    parkTree = Color(0xFFB8D3AC),
    fog = Color(0xCCF2F1EC),
    pinBg = Color(0xFFFFFFFF),
    labelBg = Color(0xD9FFFFFF),
    labelFg = Color(0xFF1A1A1A),
    meDot = Color(0xFF10AEFF),
    moodJoy = Color(0xFF07C160),
    moodCalm = Color(0xFF9AA0A6),
    moodLow = Color(0xFF6B84A0),
    moodAnnoy = Color(0xFFFA9D3B),
    moodGuard = Color(0xFFFA5151),
    pinHome = Color(0xFF07C160),
    pinWork = Color(0xFF10AEFF),
    pinCafe = Color(0xFFFA9D3B),
    pinSchool = Color(0xFF3F7DD5),
    pinPark = Color(0xFF3CC51F),
    pinHospital = Color(0xFFFA5151),
    pinOther = Color(0xFF6467F0),
)

/** 地图暗色底图（夜间微信）：深灰蓝纸面、压暗的路 / 水 / 绿。 */
val WxMapDark = WxMapColors(
    paper = Color(0xFF1C1F24),
    block = Color(0xFF23272E),
    blockLine = Color(0xFF2E333B),
    roadCase = Color(0xFF333A42),
    roadFill = Color(0xFF3B434C),
    water = Color(0xFF1D3242),
    waterEdge = Color(0xFF27455A),
    park = Color(0xFF223528),
    parkTree = Color(0xFF2F4A38),
    fog = Color(0xB3191C21),
    pinBg = Color(0xFF2C313A),
    labelBg = Color(0xCC22262C),
    labelFg = Color(0xCCFFFFFF),
    meDot = Color(0xFF10AEFF),
    moodJoy = Color(0xFF07C160),
    moodCalm = Color(0xFF8A9199),
    moodLow = Color(0xFF7B94AE),
    moodAnnoy = Color(0xFFC87D2F),
    moodGuard = Color(0xFFFA5151),
    pinHome = Color(0xFF07C160),
    pinWork = Color(0xFF10AEFF),
    pinCafe = Color(0xFFC87D2F),
    pinSchool = Color(0xFF5B8FD9),
    pinPark = Color(0xFF3CC51F),
    pinHospital = Color(0xFFFA5151),
    pinOther = Color(0xFF8286F5),
)

/** 地图页取色：跟随微信当前明暗（经典 / 夜间 / 跟随 App 均覆盖）。 */
@Composable
@ReadOnlyComposable
fun wxMapColors(): WxMapColors = if (LocalWxPalette.current.isDark) WxMapDark else WxMapLight

/** 尺寸与字号常量（dp / sp，来自 WeUI 与微信小程序设计指南）。 */
object WxDim {
    const val TOP_BAR = 44
    const val TAB_ICON = 26
    const val TAB_BAR_ROW = 54
    const val TAB_LABEL = 10
    const val CELL_MIN_HEIGHT = 56
    const val CELL_TITLE = 17
    const val CELL_DESC = 14
    const val SECTION_TITLE = 14
    const val CHAT_ROW_HEIGHT = 72
    const val AVATAR_LIST = 48
    const val AVATAR_MESSAGE = 40
    const val AVATAR_ME_PROFILE = 56
    const val AVATAR_COVER = 60
    /** 正版头像是 4dp 的小圆角方形。 */
    const val AVATAR_CORNER = 4
    const val BUBBLE_CORNER = 6
    /** 气泡尾巴的长度（dp）：贴在主体外，正文内边距要在尾巴侧多让一份。 */
    const val BUBBLE_TAIL = 6
    /** 图片/视频位的圆角（dp）：聊天气泡与朋友圈九宫格共用的外框。 */
    const val MEDIA_FRAME_CORNER = 6
    /** 图片外框白色卡纸的厚度（dp）：图片和外线之间的一圈衬边。 */
    const val FRAME_MATTE = 3
    const val BUBBLE_TEXT = 17
    const val BADGE_TEXT = 12
    const val DIALOG_WIDTH = 300
    const val DIALOG_CORNER = 12
    const val BUTTON_HEIGHT = 48
    const val BUTTON_CORNER = 8
    const val TEXT_FIELD_MIN_HEIGHT = 40
    const val MENU_ITEM_HEIGHT = 52
    const val MENU_CORNER = 8
    const val SEND_CORNER = 4
}

/** 让页内残留的 M3 组件（开关、下拉、进度条等）跟微信调色板走。 */
internal fun WxPalette.toMaterialScheme(): ColorScheme =
    (if (isDark) darkColorScheme() else lightColorScheme()).copy(
        primary = brand, onPrimary = Color.White,
        primaryContainer = brand.copy(alpha = 0.12f), onPrimaryContainer = brand,
        secondary = link, onSecondary = Color.White, secondaryContainer = bg1, onSecondaryContainer = fg0,
        tertiary = orange, onTertiary = Color.White, tertiaryContainer = orange.copy(alpha = 0.12f), onTertiaryContainer = orange,
        background = bg0, onBackground = fg0, surface = bg2, onSurface = fg0,
        surfaceVariant = bg1, onSurfaceVariant = fg1, surfaceDim = bg0, surfaceBright = bg2,
        surfaceContainerLowest = bg2, surfaceContainerLow = bg1, surfaceContainer = bg1,
        surfaceContainerHigh = active, surfaceContainerHighest = active,
        outline = lineStrong, outlineVariant = line,
        error = red, onError = Color.White, errorContainer = red.copy(alpha = 0.12f), onErrorContainer = red,
    )
