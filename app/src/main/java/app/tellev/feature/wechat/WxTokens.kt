package app.tellev.feature.wechat

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import app.tellev.core.wechat.WX_WX_THEME_CLASSIC
import app.tellev.core.wechat.WX_WX_THEME_NIGHT
import app.tellev.core.wechat.map.WxMapTheme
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
 * 地图「语义色」（V7 docs/WECHAT_MAP_V7_DESIGN.md §5.1）：**不随地图主题变**——
 * 心情五档、图钉类别色、「我」与「我的家」角标固定一套，保证辨识度。
 * 底图（纸面 / 路 / 水 / 绿地 / 雾带 / 标签）走 [WxMapBaseColors]，随 theme 换皮肤。
 */
@Immutable
data class WxMapColors(
    /** 「我」的位置点。 */
    val meDot: Color,
    /** 心情五档小色点：愉悦 / 平静 / 低落 / 烦躁 / 戒备。 */
    val moodJoy: Color,
    val moodCalm: Color,
    val moodLow: Color,
    val moodAnnoy: Color,
    val moodGuard: Color,
    /** 图钉类别色：居住 / 工作 / 餐饮 / 学习 / 公园 / 医疗 / 商业 / 生活娱乐 / 其它。 */
    val pinHome: Color,
    val pinWork: Color,
    val pinCafe: Color,
    val pinSchool: Color,
    val pinPark: Color,
    val pinHospital: Color,
    val pinShop: Color,
    val pinLife: Color,
    val pinOther: Color,
    /** 「我的家」角标黄（V6 docs/WECHAT_NEARBY_V6_DESIGN.md §2.2：现 9 族颜色没有黄）。 */
    val pinHomeMark: Color,
)

/** 语义色固定一套（原亮色微信那套；心情色 / 图钉色不跟主题，暗色下也照用）。 */
val WxMapSemantic = WxMapColors(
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
    pinShop = Color(0xFFD99A2B),
    pinLife = Color(0xFF9C6ADE),
    pinOther = Color(0xFF6467F0),
    pinHomeMark = Color(0xFFFFC300),
)

/** 地图页语义色：永远这一套（附近的人卡片取心情色也走这里）。 */
@Composable
@ReadOnlyComposable
fun wxMapColors(): WxMapColors = WxMapSemantic

/**
 * 地图「底图色板」（V7 §5.1）：纸面 / 街区块 / 路 / 水 / 绿地 / 雾带 / 标签底字，随 theme + 明暗换。
 * 一期实装 modern_warm / ancient_ink 各明暗两套；其余主题映射到最接近的一套（见 [wxMapBaseColors]）。
 */
@Immutable
data class WxMapBaseColors(
    /** 纸面底（地图画布底色）。 */
    val paper: Color,
    /** 街区块与描边。 */
    val block: Color,
    val blockLine: Color,
    /** 道路：描边层（宽一档）与路面。 */
    val roadCase: Color,
    val roadFill: Color,
    /** 水系与岸线。 */
    val water: Color,
    val waterEdge: Color,
    /** 绿地与小树点。 */
    val park: Color,
    val parkTree: Color,
    /** 雾带 / 雾团（边缘羽化）。 */
    val fog: Color,
    /** 地点浮字的描边色（浅色纸面配白、夜间配深灰）。 */
    val pinBg: Color,
    /** 标签底 / 字。 */
    val labelBg: Color,
    val labelFg: Color,
    /** 地块底（V8 §4.1：占地块的填充，与街区块同值；公园 BLOB 仍用 park）。 */
    val parcelFill: Color,
    /** 地块描边 / 屋顶描边。 */
    val parcelLine: Color,
    /** 楼体屋顶（2.5D 顶层）。 */
    val roof: Color,
    /** 楼体立面侧面。 */
    val wall: Color,
    /** 楼体投影。 */
    val shadow: Color,
)

/** 现代暖调 · 亮：米白偏暖的纸面。 */
val WxMapBaseModernWarmLight = WxMapBaseColors(
    paper = Color(0xFFF8F4EC),
    block = Color(0xFFEFE9DE),
    blockLine = Color(0xFFDFD7C8),
    roadCase = Color(0xFFE4DCCB),
    roadFill = Color(0xFFFFFFFF),
    water = Color(0xFFCBE2F0),
    waterEdge = Color(0xFFB3D2E6),
    park = Color(0xFFDDEBD3),
    parkTree = Color(0xFFB9D3A8),
    fog = Color(0xCCF4F1EA),
    pinBg = Color(0xFFFFFFFF),
    labelBg = Color(0xF2FFFFFF),
    labelFg = Color(0xFF1A1A1A),
    parcelFill = Color(0xFFEFE9DE),
    parcelLine = Color(0xFFC4B8A2),
    roof = Color(0xFFFFFFFF),
    wall = Color(0xFFD5D1C8),
    shadow = Color(0x33000000),
)

/** 现代暖调 · 暗：夜间深色暖纸面。 */
val WxMapBaseModernWarmDark = WxMapBaseColors(
    paper = Color(0xFF1D1B18),
    block = Color(0xFF2E2A25),
    blockLine = Color(0xFF4A433A),
    roadCase = Color(0xFF403A31),
    roadFill = Color(0xFF5E564A),
    water = Color(0xFF20394D),
    waterEdge = Color(0xFF2E5470),
    park = Color(0xFF2A4026),
    parkTree = Color(0xFF3E5A38),
    fog = Color(0xB3191713),
    pinBg = Color(0xFF1D1B18),
    labelBg = Color(0xCC262320),
    labelFg = Color(0xE6FFFFFF),
    parcelFill = Color(0xFF2E2A25),
    parcelLine = Color(0xFF544C41),
    roof = Color(0xFF6E6659),
    wall = Color(0xFF464037),
    shadow = Color(0x66000000),
)

/** 现代冷调 · 亮：冷灰蓝的都市纸面（V8 §3.1：modern_dark 在浅色微信下用它，不再是黑底）。 */
val WxMapBaseModernCoolLight = WxMapBaseColors(
    paper = Color(0xFFF2F4F6),
    block = Color(0xFFE6EAEE),
    blockLine = Color(0xFFC9D1D8),
    roadCase = Color(0xFFDCE1E5),
    roadFill = Color(0xFFFFFFFF),
    water = Color(0xFFC9DDF0),
    waterEdge = Color(0xFFADC7DD),
    park = Color(0xFFD8E8D4),
    parkTree = Color(0xFFA6C4A1),
    fog = Color(0xCCF2F5F7),
    pinBg = Color(0xFFFFFFFF),
    labelBg = Color(0xF2FFFFFF),
    labelFg = Color(0xFF1A1D20),
    parcelFill = Color(0xFFE6EAEE),
    parcelLine = Color(0xFFBBC5CD),
    roof = Color(0xFFFFFFFF),
    wall = Color(0xFFC7CED4),
    shadow = Color(0x33000000),
)

/** 现代冷调 · 暗：夜间冷灰蓝纸面。 */
val WxMapBaseModernCoolDark = WxMapBaseColors(
    paper = Color(0xFF181A1D),
    block = Color(0xFF22262A),
    blockLine = Color(0xFF3E454C),
    roadCase = Color(0xFF2E343A),
    roadFill = Color(0xFF525A62),
    water = Color(0xFF1C2E3D),
    waterEdge = Color(0xFF2A4558),
    park = Color(0xFF203024),
    parkTree = Color(0xFF314838),
    fog = Color(0xB3141618),
    pinBg = Color(0xFF22262A),
    labelBg = Color(0xCC1E2124),
    labelFg = Color(0xE6FFFFFF),
    parcelFill = Color(0xFF22262A),
    parcelLine = Color(0xFF464E56),
    roof = Color(0xFF707A82),
    wall = Color(0xFF434A51),
    shadow = Color(0x66000000),
)

/** 古代水墨 · 明（2026-12-26 对齐原型 ancient_ink 的宣纸色调）：宣纸色 + 淡墨路。 */
val WxMapBaseAncientInkLight = WxMapBaseColors(
    paper = Color(0xFFEBE4D4),
    block = Color(0xFFE2D9C5),
    blockLine = Color(0xFFC4BAA6),
    roadCase = Color(0xFFC2B8A3),
    roadFill = Color(0xFFF4EFE3),
    water = Color(0xFFBACED1),
    waterEdge = Color(0xFFA2BBC0),
    park = Color(0xFFC7D8BD),
    parkTree = Color(0xFF7B9678),
    fog = Color(0xCCEBE4D4),
    pinBg = Color(0xFFF4EFE3),
    labelBg = Color(0xF2F4EFE3),
    labelFg = Color(0xFF2A2622),
    parcelFill = Color(0xFFE2D9C5),
    parcelLine = Color(0xFFA79880),
    roof = Color(0xFF4B555D),
    wall = Color(0xFFC3B8A4),
    shadow = Color(0x33000000),
)

/** 古代水墨 · 暗：墨夜纸面 + 灰墨路。 */
val WxMapBaseAncientInkDark = WxMapBaseColors(
    paper = Color(0xFF1A1917),
    block = Color(0xFF282623),
    blockLine = Color(0xFF45413A),
    roadCase = Color(0xFF3A362F),
    roadFill = Color(0xFF6E675C),
    water = Color(0xFF22383C),
    waterEdge = Color(0xFF325256),
    park = Color(0xFF2B3324),
    parkTree = Color(0xFF45503A),
    fog = Color(0xB31A1916),
    pinBg = Color(0xFF1A1917),
    labelBg = Color(0xCC23211E),
    labelFg = Color(0xE6F2EBDD),
    parcelFill = Color(0xFF282623),
    parcelLine = Color(0xFF4E4941),
    roof = Color(0xFF4A565E),
    wall = Color(0xFF4F4941),
    shadow = Color(0x66000000),
)

/** 修仙卷轴 · 明（原型 xianxia_scroll）：淡青纸 + 更淡的绿。 */
val WxMapBaseXianxiaLight = WxMapBaseColors(
    paper = Color(0xFFEAF0EB),
    block = Color(0xFFD6E3DA),
    blockLine = Color(0xFFBFCEC4),
    roadCase = Color(0xFFC9D6CD),
    roadFill = Color(0xFFF6F8F3),
    water = Color(0xFFB8D8DC),
    waterEdge = Color(0xFF9AC2C9),
    park = Color(0xFFC9E0CF),
    parkTree = Color(0xFF6B9B82),
    fog = Color(0xCCEAF0EB),
    pinBg = Color(0xFFF6F8F3),
    labelBg = Color(0xF2F2F7F4),
    labelFg = Color(0xFF233632),
    parcelFill = Color(0xFFD6E3DA),
    parcelLine = Color(0xFFA9BFB2),
    roof = Color(0xFF395E6B),
    wall = Color(0xFFCFD8D3),
    shadow = Color(0x33000000),
)

/** 修仙卷轴 · 暗：夜山青纸面。 */
val WxMapBaseXianxiaDark = WxMapBaseColors(
    paper = Color(0xFF161C19),
    block = Color(0xFF202922),
    blockLine = Color(0xFF36443B),
    roadCase = Color(0xFF2A332D),
    roadFill = Color(0xFF4E5F55),
    water = Color(0xFF1C3336),
    waterEdge = Color(0xFF2C4A4D),
    park = Color(0xFF1F2E26),
    parkTree = Color(0xFF315243),
    fog = Color(0xB3161B18),
    pinBg = Color(0xFF202922),
    labelBg = Color(0xCC1B211D),
    labelFg = Color(0xE6E8F2EA),
    parcelFill = Color(0xFF202922),
    parcelLine = Color(0xFF3A4A40),
    roof = Color(0xFF4A6E74),
    wall = Color(0xFF3A4A43),
    shadow = Color(0x66000000),
)

/** 西幻羊皮纸 · 明（原型 fantasy_parchment）：羊皮纸 + 砖红顶。 */
val WxMapBaseFantasyLight = WxMapBaseColors(
    paper = Color(0xFFF0E2C5),
    block = Color(0xFFE5D3B0),
    blockLine = Color(0xFFCBB48E),
    roadCase = Color(0xFFC6AE84),
    roadFill = Color(0xFFF6EDD2),
    water = Color(0xFFA9C8CC),
    waterEdge = Color(0xFF8EB5BE),
    park = Color(0xFFCBD6A6),
    parkTree = Color(0xFF869C5E),
    fog = Color(0xCCF0E2C5),
    pinBg = Color(0xFFF6EDD2),
    labelBg = Color(0xF2F6EDD2),
    labelFg = Color(0xFF3D2B1A),
    parcelFill = Color(0xFFE5D3B0),
    parcelLine = Color(0xFFB49A72),
    roof = Color(0xFFB35C44),
    wall = Color(0xFFCBB48E),
    shadow = Color(0x33000000),
)

/** 西幻羊皮纸 · 暗：夜羊皮纸面。 */
val WxMapBaseFantasyDark = WxMapBaseColors(
    paper = Color(0xFF201A12),
    block = Color(0xFF2C2417),
    blockLine = Color(0xFF4A3E2C),
    roadCase = Color(0xFF3A3020),
    roadFill = Color(0xFF63523A),
    water = Color(0xFF1F3438),
    waterEdge = Color(0xFF2E4A50),
    park = Color(0xFF2A2E18),
    parkTree = Color(0xFF47502B),
    fog = Color(0xB3201A12),
    pinBg = Color(0xFF2C2417),
    labelBg = Color(0xCC241D13),
    labelFg = Color(0xE6F5EBD6),
    parcelFill = Color(0xFF2C2417),
    parcelLine = Color(0xFF54452F),
    roof = Color(0xFF7A3A2C),
    wall = Color(0xFF4A3A28),
    shadow = Color(0x66000000),
)

/**
 * 主题 → 底图色板（V8 §3.1：色相归主题，**明暗一律跟微信当前模式**——
 * AI 生成那一刻判的「夜景城市」跟用户什么时候打开无关）：
 * 2026-12-26 九期三期补齐五主题各自的明暗底色（此前修仙 / 西幻回落古代水墨、暗色共用一套）。
 */
fun wxMapBaseColors(theme: String, isDark: Boolean): WxMapBaseColors =
    when (WxMapTheme.normalize(theme)) {
        WxMapTheme.MODERN_WARM -> if (isDark) WxMapBaseModernWarmDark else WxMapBaseModernWarmLight
        WxMapTheme.MODERN_DARK -> if (isDark) WxMapBaseModernCoolDark else WxMapBaseModernCoolLight
        WxMapTheme.ANCIENT_INK -> if (isDark) WxMapBaseAncientInkDark else WxMapBaseAncientInkLight
        WxMapTheme.XIANXIA_SCROLL -> if (isDark) WxMapBaseXianxiaDark else WxMapBaseXianxiaLight
        WxMapTheme.FANTASY_PARCHMENT -> if (isDark) WxMapBaseFantasyDark else WxMapBaseFantasyLight
        else -> if (isDark) WxMapBaseModernWarmDark else WxMapBaseModernWarmLight
    }

/** 画布用：按地图 theme + 微信当前明暗取底图色板。 */
@Composable
@ReadOnlyComposable
fun wxMapBaseColorsFor(theme: String): WxMapBaseColors =
    wxMapBaseColors(theme, LocalWxPalette.current.isDark)

/**
 * 九期城市色板（移植自 HTML 原型的 THEME）：街区 / 楼体 / 树 / 海 / 山丘 / 路名 / 渐晕。
 * 2026-12-26 九期三期：补齐「5 主题 × 明暗」共 10 套（原型 THEMES 的色调原值 + 各主题自己的暗色），
 * 不再让古代 / 修仙 / 西幻回落到暖调、暗色也不共用一套。建筑仍按类型出不同形态（原型那套统一楼体不照搬）。
 */
@Immutable
data class WxMapCityColors(
    /** 围合园区底色：公寓 / 宅邸 / 公园 / 学校 / 医院。 */
    val parcelApartment: Color,
    val parcelHouse: Color,
    val parcelPark: Color,
    val parcelSchool: Color,
    val parcelHospital: Color,
    /** 围合园区描边。 */
    val parcelBorder: Color,
    /** 街心绿地。 */
    val pocketGreen: Color,
    /** 开放街角铺装。 */
    val paving: Color,
    /** 道路：路缘描边 / 路面 / 中心虚线（世界像素线宽，不走 dp）。 */
    val roadCase: Color,
    val roadFill: Color,
    val roadDash: Color,
    /** 海：深海 / 浅海 / 沙滩 / 海岸绿化带。 */
    val seaDeep: Color,
    val seaShallow: Color,
    val beach: Color,
    val coastGreen: Color,
    /** 山丘绿坡：主坡 / 次坡。 */
    val hill: Color,
    val hillLight: Color,
    /** 树冠三色 / 树干。 */
    val treeFill: List<Color>,
    val treeTrunk: Color,
    /** 楼体投影。 */
    val shadow: Color,
    /** 普通楼三面：屋顶 / 左立面 / 右立面。 */
    val bldgTop: Color,
    val bldgLeft: Color,
    val bldgRight: Color,
    /** 玻璃楼三面。 */
    val glassTop: Color,
    val glassLeft: Color,
    val glassRight: Color,
    /** 立面窗格线 / 玻璃楼横向窗线。 */
    val windowLine: Color,
    val glassLine: Color,
    /** 路名：字 / 描边光晕。 */
    val roadLabel: Color,
    val labelHalo: Color,
    /** 画布四边渐晕色（与纸面同色）。 */
    val vignette: Color,
) {
    /** 围合园区底色；非围合类型（店 / 楼 / 站）返回 null = 不铺底。 */
    fun parcelFill(type: String): Color? = when (type) {
        "apartment", "inn", "hotel" -> parcelApartment
        "house", "courtyard", "cave", "sect" -> parcelHouse
        "park", "square", "spring", "pavilion" -> parcelPark
        "school" -> parcelSchool
        "hospital", "clinic" -> parcelHospital
        else -> null
    }
}

/** 现代暖调 · 亮（HTML 原型 modern_warm 原值；路名沿用 app 已调浅的一档）。 */
val WxMapCityWarmLight = WxMapCityColors(
    parcelApartment = Color(0xFFEAE3D4),
    parcelHouse = Color(0xFFE0EBD8),
    parcelPark = Color(0xFFD3E7C4),
    parcelSchool = Color(0xFFE6EEDB),
    parcelHospital = Color(0xFFF3E4E2),
    parcelBorder = Color(0x73B6AD9E),
    pocketGreen = Color(0xB8D3E7C4),
    paving = Color(0xB8E1D9CB),
    roadCase = Color(0xFFDED7C8),
    roadFill = Color(0xFFFFFFFF),
    roadDash = Color(0xB3C6BDAE),
    seaDeep = Color(0xFFAED9EB),
    seaShallow = Color(0xFFC8E7F4),
    beach = Color(0xFFF3E4C2),
    coastGreen = Color(0xFFCDE2BC),
    hill = Color(0x9EB8D4A4),
    hillLight = Color(0x73CDE2BA),
    treeFill = listOf(Color(0xFF93C17E), Color(0xFF7FAF6D), Color(0xFFA5CB90)),
    treeTrunk = Color(0xFF998268),
    shadow = Color(0x29564E40),
    bldgTop = Color(0xFFF8F4EC),
    bldgLeft = Color(0xFFE2D9C9),
    bldgRight = Color(0xFFCBBFA9),
    glassTop = Color(0xFFCFE4EF),
    glassLeft = Color(0xFF9ABED3),
    glassRight = Color(0xFF759DB7),
    windowLine = Color(0x6B746C5E),
    glassLine = Color(0x80FFFFFF),
    roadLabel = Color(0xFFA69D8E),
    labelHalo = Color(0xF2FFFFFF),
    vignette = Color(0xFAF4F0E6),
)

/** 现代冷调 · 亮（原型 modern_dark 在浅色模式下的冷灰蓝版，V8 §3.1 起沿用）。 */
val WxMapCityCoolLight = WxMapCityColors(
    parcelApartment = Color(0xFFE4E6EA),
    parcelHouse = Color(0xFFDBE6DC),
    parcelPark = Color(0xFFCDE2CC),
    parcelSchool = Color(0xFFE0EBE2),
    parcelHospital = Color(0xFFF0E4E6),
    parcelBorder = Color(0x6BAEB4BC),
    pocketGreen = Color(0xB8C8E0CC),
    paving = Color(0xADE0E2E6),
    roadCase = Color(0xFFDBE0E5),
    roadFill = Color(0xFFFFFFFF),
    roadDash = Color(0xADB8BFC7),
    seaDeep = Color(0xFFA6CFE6),
    seaShallow = Color(0xFFC4E2F2),
    beach = Color(0xFFEFE4CC),
    coastGreen = Color(0xFFC6DEBE),
    hill = Color(0x99AECFB8),
    hillLight = Color(0x6BC2DCD2),
    treeFill = listOf(Color(0xFF86BC86), Color(0xFF74A976), Color(0xFF9AC89A)),
    treeTrunk = Color(0xFF8E8478),
    shadow = Color(0x263E4650),
    bldgTop = Color(0xFFF6F8FA),
    bldgLeft = Color(0xFFDAE0E6),
    bldgRight = Color(0xFFC1C9D1),
    glassTop = Color(0xFFCFE4EF),
    glassLeft = Color(0xFF9ABED3),
    glassRight = Color(0xFF759DB7),
    windowLine = Color(0x665E6A74),
    glassLine = Color(0x80FFFFFF),
    roadLabel = Color(0xFF9AA2AA),
    labelHalo = Color(0xF2FFFFFF),
    vignette = Color(0xFAF2F5F7),
)

/** 古代水墨 · 亮（HTML 原型 ancient_ink 原值）：宣纸、青灰瓦、淡墨路。 */
val WxMapCityAncientInkLight = WxMapCityColors(
    parcelApartment = Color(0xFFE2D9C5),
    parcelHouse = Color(0xFFDAE0CE),
    parcelPark = Color(0xFFC7D8BD),
    parcelSchool = Color(0xFFDFD7C4),
    parcelHospital = Color(0xFFE6D5CC),
    parcelBorder = Color(0x6B6E6658),
    pocketGreen = Color(0xB8C7D8BD),
    paving = Color(0x99C4BAA6),
    roadCase = Color(0xFFC2B8A3),
    roadFill = Color(0xFFF4EFE3),
    roadDash = Color(0x59827868),
    seaDeep = Color(0xFFA2BBC0),
    seaShallow = Color(0xFFBACED1),
    beach = Color(0xFFDFD4B8),
    coastGreen = Color(0xFFC4D2BA),
    hill = Color(0x758AA290),
    hillLight = Color(0x57A2B6A6),
    treeFill = listOf(Color(0xFF7B9678), Color(0xFF658063), Color(0xFF8BA488)),
    treeTrunk = Color(0xFF6D5B4B),
    shadow = Color(0x332E2626),
    bldgTop = Color(0xFF4B555D),
    bldgLeft = Color(0xFFDCD3C1),
    bldgRight = Color(0xFFC3B8A4),
    glassTop = Color(0xFF5C6B73),
    glassLeft = Color(0xFFD1C7B4),
    glassRight = Color(0xFFB8AD99),
    windowLine = Color(0x734A4238),
    glassLine = Color(0x4DFFFFFF),
    roadLabel = Color(0xFF8A8172),
    labelHalo = Color(0xF2F4EFE3),
    vignette = Color(0xFAEBE4D4),
)

/** 修仙卷轴 · 亮（HTML 原型 xianxia_scroll 原值）：淡青纸、玉色楼、更淡的绿地。 */
val WxMapCityXianxiaLight = WxMapCityColors(
    parcelApartment = Color(0x94D6E6DC),
    parcelHouse = Color(0x94D0E2D8),
    parcelPark = Color(0xA6BEDCC6),
    parcelSchool = Color(0x94D4E0D8),
    parcelHospital = Color(0x94DEDCD8),
    parcelBorder = Color(0x52749286),
    pocketGreen = Color(0xB0BBD9C6),
    paving = Color(0x66C6D6CE),
    roadCase = Color(0x5282988E),
    roadFill = Color(0xFFF6F8F3),
    roadDash = Color(0x736E8A7E),
    seaDeep = Color(0xFF9AC2C9),
    seaShallow = Color(0xFFB8D8DC),
    beach = Color(0xFFDCE5D8),
    coastGreen = Color(0xFFC2D9C8),
    hill = Color(0x6B84AE9A),
    hillLight = Color(0x4D9EC2B0),
    treeFill = listOf(Color(0xFF6B9B82), Color(0xFF58876F), Color(0xFF82B097)),
    treeTrunk = Color(0xFF6A5D52),
    shadow = Color(0x292C423A),
    bldgTop = Color(0xFF395E6B),
    bldgLeft = Color(0xFFEAECE6),
    bldgRight = Color(0xFFCFD8D3),
    glassTop = Color(0xFF4B7A88),
    glassLeft = Color(0xFFDCE4E0),
    glassRight = Color(0xFFC2CFCB),
    windowLine = Color(0x61425C56),
    glassLine = Color(0x59FFFFFF),
    roadLabel = Color(0xFF5E7B73),
    labelHalo = Color(0xF2F2F7F4),
    vignette = Color(0xFAEAF0EB),
)

/** 西幻羊皮纸 · 亮（HTML 原型 fantasy_parchment 原值）：羊皮纸、砖红瓦、暖褐路。 */
val WxMapCityFantasyLight = WxMapCityColors(
    parcelApartment = Color(0xFFE5D3B0),
    parcelHouse = Color(0xFFDFD1AE),
    parcelPark = Color(0xFFCBD6A6),
    parcelSchool = Color(0xFFE4D3B0),
    parcelHospital = Color(0xFFE8CEC0),
    parcelBorder = Color(0x6B8A6C48),
    pocketGreen = Color(0xB8CBD6A6),
    paving = Color(0xA6D0BC96),
    roadCase = Color(0xFFC6AE84),
    roadFill = Color(0xFFF6EDD2),
    roadDash = Color(0x6692764E),
    seaDeep = Color(0xFF8EB5BE),
    seaShallow = Color(0xFFA9C8CC),
    beach = Color(0xFFE4CF9E),
    coastGreen = Color(0xFFC8D09E),
    hill = Color(0x7AA8B67A),
    hillLight = Color(0x57BAC490),
    treeFill = listOf(Color(0xFF869C5E), Color(0xFF70864B), Color(0xFF98AD6E)),
    treeTrunk = Color(0xFF7A583B),
    shadow = Color(0x384C361E),
    bldgTop = Color(0xFFB35C44),
    bldgLeft = Color(0xFFE5D3B3),
    bldgRight = Color(0xFFCBB48E),
    glassTop = Color(0xFF8B5E4B),
    glassLeft = Color(0xFFDAC5A0),
    glassRight = Color(0xFFBFA67E),
    windowLine = Color(0x6B60442A),
    glassLine = Color(0x59FFF5E1),
    roadLabel = Color(0xFF856948),
    labelHalo = Color(0xF2F8EED6),
    vignette = Color(0xFAF0E2C5),
)

/** 现代暖调 · 暗：夜间暖纸面上的同一座城。 */
val WxMapCityWarmDark = WxMapCityColors(
    parcelApartment = Color(0xFF35302A),
    parcelHouse = Color(0xFF2E352C),
    parcelPark = Color(0xFF2A3A28),
    parcelSchool = Color(0xFF30372F),
    parcelHospital = Color(0xFF3A2F31),
    parcelBorder = Color(0x6B5A5248),
    pocketGreen = Color(0xB82C3D2A),
    paving = Color(0xAD332F2A),
    roadCase = Color(0xFF403A31),
    roadFill = Color(0xFF6A6154),
    roadDash = Color(0xADA09584),
    seaDeep = Color(0xFF1F3A4E),
    seaShallow = Color(0xFF274A61),
    beach = Color(0xFF4A4234),
    coastGreen = Color(0xFF33412C),
    hill = Color(0x99324A30),
    hillLight = Color(0x6B3A5236),
    treeFill = listOf(Color(0xFF3E5E3C), Color(0xFF365536), Color(0xFF466A42)),
    treeTrunk = Color(0xFF5A4E40),
    // 十期：暗色板楼体三面整体提亮、投影加深——此前楼顶色和夜纸面太接近，城区糊成一片暗色平涂。
    shadow = Color(0x88000000),
    bldgTop = Color(0xFF9A9284),
    bldgLeft = Color(0xFF6E675A),
    bldgRight = Color(0xFF57503F),
    glassTop = Color(0xFF4E6B80),
    glassLeft = Color(0xFF35505F),
    glassRight = Color(0xFF273D4B),
    windowLine = Color(0x661A1714),
    glassLine = Color(0x66C8DCE8),
    roadLabel = Color(0xFFABA396),
    labelHalo = Color(0xF2262320),
    vignette = Color(0xFA1D1B18),
)

/** 现代冷调 · 暗：夜蓝灰纸面 + 亮窗（霓虹夜景的色相，明暗仍跟微信模式）。 */
val WxMapCityCoolDark = WxMapCityColors(
    parcelApartment = Color(0xFF232832),
    parcelHouse = Color(0xFF1F2A27),
    parcelPark = Color(0xFF1F2C23),
    parcelSchool = Color(0xFF242B31),
    parcelHospital = Color(0xFF2C252B),
    parcelBorder = Color(0x6B46505A),
    pocketGreen = Color(0xB81F2C23),
    paving = Color(0xAD22262A),
    roadCase = Color(0xFF2E343A),
    roadFill = Color(0xFF525A62),
    roadDash = Color(0xAD6C7884),
    seaDeep = Color(0xFF1C2E3D),
    seaShallow = Color(0xFF21394D),
    beach = Color(0xFF3A3B38),
    coastGreen = Color(0xFF22332B),
    hill = Color(0x992B3F35),
    hillLight = Color(0x6B2F4A3E),
    treeFill = listOf(Color(0xFF2F4A3B), Color(0xFF274237), Color(0xFF365A47)),
    treeTrunk = Color(0xFF4B4E44),
    // 十期：同上，夜蓝灰纸面上的楼群提亮一档。
    shadow = Color(0x88000000),
    bldgTop = Color(0xFF52616D),
    bldgLeft = Color(0xFF3E4A55),
    bldgRight = Color(0xFF2E3944),
    glassTop = Color(0xFF38BDF8),
    glassLeft = Color(0xFF0284C7),
    glassRight = Color(0xFF0369A1),
    windowLine = Color(0x80FDE047),
    glassLine = Color(0x73BAE6FD),
    roadLabel = Color(0xFF8A939B),
    labelHalo = Color(0xF2181A1D),
    vignette = Color(0xFA181A1D),
)

/** 古代水墨 · 暗：墨夜纸面，青灰瓦在夜色里还能认出来。 */
val WxMapCityAncientInkDark = WxMapCityColors(
    parcelApartment = Color(0xFF2E2A24),
    parcelHouse = Color(0xFF2A322A),
    parcelPark = Color(0xFF273225),
    parcelSchool = Color(0xFF2C3228),
    parcelHospital = Color(0xFF352B2C),
    parcelBorder = Color(0x6B4E4941),
    pocketGreen = Color(0xB8233225),
    paving = Color(0xAD332F29),
    roadCase = Color(0xFF3A362F),
    roadFill = Color(0xFF6E675C),
    roadDash = Color(0xAD8F8676),
    seaDeep = Color(0xFF223A3E),
    seaShallow = Color(0xFF2B4A4E),
    beach = Color(0xFF4A4232),
    coastGreen = Color(0xFF303C2C),
    hill = Color(0x993A4A38),
    hillLight = Color(0x6B42564A),
    treeFill = listOf(Color(0xFF3C4C3A), Color(0xFF344232), Color(0xFF455642)),
    treeTrunk = Color(0xFF52463B),
    // 十期：墨夜纸面（#1A1917）上青灰瓦 #4A565E 几乎读不出来，楼体三面提亮 + 投影加深。
    shadow = Color(0x88000000),
    bldgTop = Color(0xFF64747E),
    bldgLeft = Color(0xFF7A7060),
    bldgRight = Color(0xFF5C5244),
    glassTop = Color(0xFF5C6B73),
    glassLeft = Color(0xFF4A4A42),
    glassRight = Color(0xFF393A33),
    windowLine = Color(0x664A4238),
    glassLine = Color(0x4DFFFFFF),
    roadLabel = Color(0xFF9A9184),
    labelHalo = Color(0xF21A1917),
    vignette = Color(0xFA1A1917),
)

/** 修仙卷轴 · 暗：夜山青，楼顶玉色压暗成深青。 */
val WxMapCityXianxiaDark = WxMapCityColors(
    parcelApartment = Color(0xFF202B24),
    parcelHouse = Color(0xFF1F2A23),
    parcelPark = Color(0xFF1D2C24),
    parcelSchool = Color(0xFF222B25),
    parcelHospital = Color(0xFF292625),
    parcelBorder = Color(0x523A4A40),
    pocketGreen = Color(0xB81D2C24),
    paving = Color(0xAD1F2922),
    roadCase = Color(0xFF2A332D),
    roadFill = Color(0xFF4E5F55),
    roadDash = Color(0xAD57705F),
    seaDeep = Color(0xFF1B3336),
    seaShallow = Color(0xFF23484A),
    beach = Color(0xFF343C30),
    coastGreen = Color(0xFF21382C),
    hill = Color(0x99305246),
    hillLight = Color(0x6B386050),
    treeFill = listOf(Color(0xFF315C4A), Color(0xFF284E3E), Color(0xFF3A6C58)),
    treeTrunk = Color(0xFF4A4038),
    // 十期：夜山青纸面上玉色楼顶提亮一档。
    shadow = Color(0x88000000),
    bldgTop = Color(0xFF567A80),
    bldgLeft = Color(0xFF4F5F51),
    bldgRight = Color(0xFF3C4A40),
    glassTop = Color(0xFF4B7A88),
    glassLeft = Color(0xFF3D5049),
    glassRight = Color(0xFF2F3B36),
    windowLine = Color(0x61425C56),
    glassLine = Color(0x59FFFFFF),
    roadLabel = Color(0xFF6F8C81),
    labelHalo = Color(0xF2161B18),
    vignette = Color(0xFA161C19),
)

/** 西幻羊皮纸 · 暗：夜羊皮 + 砖红瓦压成暗赭。 */
val WxMapCityFantasyDark = WxMapCityColors(
    parcelApartment = Color(0xFF322717),
    parcelHouse = Color(0xFF2E2617),
    parcelPark = Color(0xFF252C16),
    parcelSchool = Color(0xFF302617),
    parcelHospital = Color(0xFF372320),
    parcelBorder = Color(0x6B5A4630),
    pocketGreen = Color(0xB8252E18),
    paving = Color(0xAD2A2113),
    roadCase = Color(0xFF3A3020),
    roadFill = Color(0xFF63523A),
    roadDash = Color(0xAD8A7048),
    seaDeep = Color(0xFF1F3438),
    seaShallow = Color(0xFF2A4648),
    beach = Color(0xFF4A3E24),
    coastGreen = Color(0xFF30381F),
    hill = Color(0x99464A2C),
    hillLight = Color(0x6B56683A),
    treeFill = listOf(Color(0xFF4A5E32), Color(0xFF3E5028), Color(0xFF586C3C)),
    treeTrunk = Color(0xFF5A4224),
    // 十期：夜羊皮上砖红瓦压得太暗，楼体三面提亮一档。
    shadow = Color(0x88000000),
    bldgTop = Color(0xFF9C5646),
    bldgLeft = Color(0xFF6A553C),
    bldgRight = Color(0xFF523F2C),
    glassTop = Color(0xFF8B5E4B),
    glassLeft = Color(0xFF5A4A36),
    glassRight = Color(0xFF42362A),
    windowLine = Color(0x80FFE9B0),
    glassLine = Color(0x59FFF5E1),
    roadLabel = Color(0xFFA88A5C),
    labelHalo = Color(0xF2201A12),
    vignette = Color(0xFA201A12),
)

/** 主题 + 明暗 → 城市色板（2026-12-26：5 主题 × 明暗 = 10 套，各主题有自己的暗色）。 */
fun wxMapCityColors(theme: String, isDark: Boolean): WxMapCityColors =
    when (WxMapTheme.normalize(theme)) {
        WxMapTheme.MODERN_WARM -> if (isDark) WxMapCityWarmDark else WxMapCityWarmLight
        WxMapTheme.MODERN_DARK -> if (isDark) WxMapCityCoolDark else WxMapCityCoolLight
        WxMapTheme.ANCIENT_INK -> if (isDark) WxMapCityAncientInkDark else WxMapCityAncientInkLight
        WxMapTheme.XIANXIA_SCROLL -> if (isDark) WxMapCityXianxiaDark else WxMapCityXianxiaLight
        WxMapTheme.FANTASY_PARCHMENT -> if (isDark) WxMapCityFantasyDark else WxMapCityFantasyLight
        else -> if (isDark) WxMapCityWarmDark else WxMapCityWarmLight
    }

/** 旧名别名（九期一期只有一套暗色）：语义等同暖调暗色，保留给已有引用。 */
val WxMapCityDark: WxMapCityColors get() = WxMapCityWarmDark

/** 画布用：按地图 theme + 微信当前明暗取城市色板。 */
@Composable
@ReadOnlyComposable
fun wxMapCityColorsFor(theme: String): WxMapCityColors =
    wxMapCityColors(theme, LocalWxPalette.current.isDark)

/**
 * 地名文字色（V8 §3.2）：类别色是按白底调的，暗纸面上直接用会看不清——纸面暗时向白提亮 45%，
 * 类别辨识不丢；浅纸面原样返回。图钉圆章本身不提亮（仍是 [WxMapColors] 的类别色）。
 */
fun wxMapLabelTint(tint: Color, paper: Color): Color =
    if (paper.luminance() < 0.35f) lerp(tint, Color.White, 0.45f) else tint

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
