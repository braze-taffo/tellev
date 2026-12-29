package app.tellev.feature.wechat.map

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.animation.core.animate
import kotlinx.coroutines.launch
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import kotlinx.coroutines.delay
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import kotlinx.coroutines.Job
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Text
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import app.tellev.R
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WechatGreetingOps
import app.tellev.core.wechat.WechatRoutine
import app.tellev.core.wechat.WX_GENDER_FEMALE
import app.tellev.core.wechat.WX_GENDER_MALE
import app.tellev.core.wechat.WxContact
import app.tellev.core.wechat.WX_ME
import app.tellev.core.wechat.WX_MSG_TEXT
import app.tellev.core.wechat.WxGreetingChat
import app.tellev.core.wechat.WxMapData
import app.tellev.core.wechat.WxNearbyPerson
import app.tellev.core.wechat.WxPlace
import app.tellev.core.wechat.map.WxDistrictShape
import app.tellev.core.wechat.map.WxFootprint
import app.tellev.core.wechat.map.WxMapPlaceSizes
import app.tellev.core.wechat.map.WxMapPlaceTypes
import app.tellev.core.wechat.map.WxMapLayout
import app.tellev.core.wechat.map.WxMapLayoutMath
import app.tellev.core.wechat.map.WxMapRules
import app.tellev.core.wechat.map.WxOutskirtsKind
import app.tellev.core.wechat.map.wxMapOutskirtsCells
import app.tellev.core.wechat.map.WxMapScale
import app.tellev.core.wechat.map.WxMapTheme
import app.tellev.core.wechat.map.WxMapWorld
import app.tellev.core.wechat.map.WxPlacedPin
import app.tellev.core.wechat.map.WxPoint
import app.tellev.feature.wechat.WxAvatar
import app.tellev.feature.wechat.WxIcon
import app.tellev.feature.wechat.WxIconData
import app.tellev.feature.wechat.WxIcContacts
import app.tellev.feature.wechat.WxIcNearby
import app.tellev.feature.wechat.WxMeAvatar
import app.tellev.feature.wechat.WxMapBaseColors
import app.tellev.feature.wechat.WxMapColors
import app.tellev.feature.wechat.Wx
import app.tellev.feature.wechat.wxMapBaseColorsFor
import app.tellev.feature.wechat.wxMapCityColorsFor
import app.tellev.feature.wechat.wxMapColors
import app.tellev.feature.wechat.nearby.NEARBY_CAT_ALL
import app.tellev.feature.wechat.nearby.NEARBY_CAT_AWAITING
import app.tellev.feature.wechat.nearby.NEARBY_CAT_CHATTED
import app.tellev.feature.wechat.nearby.NEARBY_CAT_NEW
import app.tellev.feature.wechat.nearby.NEARBY_CAT_NEW_GREETING
import app.tellev.feature.wechat.nearby.NEARBY_CAT_PROMOTED
import app.tellev.feature.wechat.nearby.nearbyInCategory
import app.tellev.feature.wechat.wxMapLabelTint
import java.io.File
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt

// ----------------------------------------------------------------------
// 纯函数：视口 / 命中 / 人形模型（JVM 可测，设计纪要 §17.1）
// ----------------------------------------------------------------------

/** 画布视口：缩放 + 平移（transformOrigin 固定左上，数学才好逆推）。 */
internal data class WxMapViewState(
    val scale: Float = 1f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
)

/**
 * 外部聚焦请求（附近卡片地址行「看位置」跳入）：[key] 变化时画布飞到 (nx, ny) 居中。
 * nx / ny 是底图归一化坐标；key 带 nonce，同一个人再次点击也能重新触发。
 */
internal data class WxMapFocusTarget(
    val key: String,
    val nx: Float,
    val ny: Float,
    /** 目标人物的命中 key（`nearby:<id>` / `contact:<id>`）；null = 只飞过去不高亮头像。 */
    val personKey: String? = null,
    /** 目标地点名（图章高亮用；远方雾团为 null）。 */
    val placeName: String? = null,
    /** 顶部浮条「名字 · 地点」文案；null = 不显示浮条（2026-12-28）。 */
    val label: String? = null,
)

/** 捏合缩放的上下限（设计纪要任务包：0.6 ~ 3.0）与首次进入时的默认比例（V8 §4B.1：默认贴身 1.8×，能看见楼）。 */
internal const val WX_MAP_MIN_SCALE = 0.6f
internal const val WX_MAP_MAX_SCALE = 3.0f
internal const val WX_MAP_DEFAULT_SCALE = 1.3f

internal fun wxMapClampScale(scale: Float, min: Float = WX_MAP_MIN_SCALE, max: Float = WX_MAP_MAX_SCALE): Float =
    scale.coerceIn(min, max)

/**
 * 缩放的量化档位（2026-12-27 性能）：1/8 步进取整。标签避让 / 片区名避让 / 命中目标
 * 这些平方级重活全部改用档位值、只在档位变化时重算——拖动不改缩放就整段跳过
 * （之前它们 keyed on 精确 view，手指每动一像素就整份重算一遍，是「不丝滑」的另一半根因）。
 * 渲染仍用精确 scale，档位差最多 1/16，避让几何上不可感。
 */
internal fun wxMapQuantizeScale(scale: Float): Float = (scale * 8f).roundToInt() / 8f

/** 视口偏移允许范围（V8 §4B.2）：世界矩形 [-m, 1+m] 必须盖住视口。 */
internal data class WxMapPanBounds(
    val minX: Float,
    val maxX: Float,
    val minY: Float,
    val maxY: Float,
)

/** 视口偏移允许范围：世界矩形 [-m, 1+m] 盖住视口；世界比视口还小时（min > 0）取居中值。 */
internal fun wxMapPanBounds(width: Float, height: Float, scale: Float): WxMapPanBounds {
    val m = WxMapRules.WORLD_MARGIN
    fun axis(len: Float): Pair<Float, Float> {
        val world = len * (1f + 2f * m) * scale
        val min = len - world
        val max = len * m * scale
        return if (min > 0f) ((min + max) / 2f) to ((min + max) / 2f) else min to max
    }
    val (minX, maxX) = axis(width)
    val (minY, maxY) = axis(height)
    return WxMapPanBounds(minX, maxX, minY, maxY)
}

/** 越界上限（dp，V8 §4B.2）：拖到世界边缘最多再越过这么多（换像素乘 density）。 */
internal const val WX_MAP_OVERSHOOT_MAX_DP = 80f

/** 越界阻尼（V8 §4B.2）：超出部分按 1/3 走，最多越过 [maxOver]（屏幕像素）。 */
internal fun wxMapResist(value: Float, min: Float, max: Float, maxOver: Float): Float = when {
    value < min -> min - ((min - value) / 3f).coerceAtMost(maxOver)
    value > max -> max + ((value - max) / 3f).coerceAtMost(maxOver)
    else -> value
}

/** 松手 / 一切程序化落位后的硬夹位（无阻尼）。 */
internal fun wxMapClampToPanBounds(view: WxMapViewState, width: Float, height: Float): WxMapViewState {
    val b = wxMapPanBounds(width, height, view.scale)
    return view.copy(
        offsetX = view.offsetX.coerceIn(b.minX, b.maxX),
        offsetY = view.offsetY.coerceIn(b.minY, b.maxY),
    )
}

/** 视口线性插值（回弹动画用）：缩放与两个偏移各做 lerp。 */
internal fun wxMapLerpView(from: WxMapViewState, to: WxMapViewState, t: Float): WxMapViewState = WxMapViewState(
    scale = from.scale + (to.scale - from.scale) * t,
    offsetX = from.offsetX + (to.offsetX - from.offsetX) * t,
    offsetY = from.offsetY + (to.offsetY - from.offsetY) * t,
)

// ----------------------------------------------------------------------
// 惯性滑动（2026-12-27）：拖动期间用 VelocityTracker 记松手速度，松手后按指数
// 衰减继续滑——「左滑一下地图跟着惯性继续滑」。数学收在这几个纯函数里（JVM 可测）。
// ----------------------------------------------------------------------

/** 起滑速度下限（dp/s）：松手速度低于它视为轻放，直接走夹位回弹，不滑。 */
internal const val WX_MAP_FLING_MIN_VELOCITY_DP = 300f

/** 收滑速度（dp/s）：惯性衰减到这条以下就停，交回弹夹位收尾。 */
internal const val WX_MAP_FLING_STOP_VELOCITY_DP = 80f

/** 惯性衰减系数（1/s）：速度按 exp(-t × 此值) 衰减，越大停得越快（2000px/s 全程约 0.6s）。 */
internal const val WX_MAP_FLING_DECAY = 3.2f

/** 单帧步长上限（s）：掉帧 / 首帧时间戳跳变时防位置跳变。 */
internal const val WX_MAP_FLING_MAX_DT = 0.05f

/**
 * 惯性滑动一步（视口 px，dt 秒）：偏移按**衰减前**的速度前进（与位置积分一致），
 * 速度按指数衰减；撞到世界边界（[wxMapResist] 越界阻尼）且还在往外推 → 该轴速度清零
 * （越界余量留给收滑时的硬夹位 + 回弹）。
 * 返回 新视口 to (新速度X to 新速度Y)；[dtSeconds] ≤ 0 时原样返回。
 */
internal fun wxMapFlingStep(
    view: WxMapViewState,
    velocityX: Float,
    velocityY: Float,
    dtSeconds: Float,
    width: Float,
    height: Float,
    maxOver: Float,
): Pair<WxMapViewState, Pair<Float, Float>> {
    if (dtSeconds <= 0f) return view to (velocityX to velocityY)
    val factor = exp(-dtSeconds * WX_MAP_FLING_DECAY)
    var vx = velocityX * factor
    var vy = velocityY * factor
    val b = wxMapPanBounds(width, height, view.scale)
    val rawX = view.offsetX + velocityX * dtSeconds
    val rawY = view.offsetY + velocityY * dtSeconds
    val x = wxMapResist(rawX, b.minX, b.maxX, maxOver)
    val y = wxMapResist(rawY, b.minY, b.maxY, maxOver)
    if ((rawX < b.minX && velocityX < 0f) || (rawX > b.maxX && velocityX > 0f)) vx = 0f
    if ((rawY < b.minY && velocityY < 0f) || (rawY > b.maxY && velocityY > 0f)) vy = 0f
    return view.copy(offsetX = x, offsetY = y) to (vx to vy)
}

/**
 * 以画布上的某点（归一化坐标）为中心、按 [scale] 缩放后的视口；「回到我的位置」与首次进入共用。
 * V8 §4B.1：夹位范围从「内容区盖满视口」改成「世界矩形盖满视口」（[wxMapPanBounds]）。
 */
internal fun wxMapViewCenteredOn(
    nx: Float,
    ny: Float,
    width: Float,
    height: Float,
    scale: Float = WX_MAP_DEFAULT_SCALE,
): WxMapViewState {
    val s = wxMapClampScale(scale)
    if (width <= 0f || height <= 0f) return WxMapViewState(scale = s)
    val x = nx.coerceIn(0f, 1f)
    val y = ny.coerceIn(0f, 1f)
    val b = wxMapPanBounds(width, height, s)
    return WxMapViewState(
        scale = s,
        offsetX = (width / 2f - x * width * s).coerceIn(b.minX, b.maxX),
        offsetY = (height / 2f - y * height * s).coerceIn(b.minY, b.maxY),
    )
}

/**
 * 一次手势（缩放 + 拖动）落到视口上：以手势质心为锚点——先算质心下的内容点，
 * 换新缩放后把该内容点拉回质心，再叠加拖动量。缩放被 clamp。
 * [width] / [height] / [maxOver] 都给出时按**新缩放**取 [wxMapPanBounds] 对 x / y 过一遍
 * [wxMapResist]（越界阻尼）；不传时行为与老版完全一致。
 */
internal fun wxMapApplyGesture(
    state: WxMapViewState,
    centroidX: Float,
    centroidY: Float,
    gestureZoom: Float,
    panX: Float,
    panY: Float,
    min: Float = WX_MAP_MIN_SCALE,
    max: Float = WX_MAP_MAX_SCALE,
    width: Float = 0f,
    height: Float = 0f,
    maxOver: Float = 0f,
): WxMapViewState {
    val newScale = wxMapClampScale(state.scale * gestureZoom, min, max)
    val safeOld = if (state.scale <= 0f) 1f else state.scale
    val anchorX = (centroidX - state.offsetX) / safeOld
    val anchorY = (centroidY - state.offsetY) / safeOld
    var x = centroidX - newScale * anchorX + panX
    var y = centroidY - newScale * anchorY + panY
    if (width > 0f && height > 0f) {
        val b = wxMapPanBounds(width, height, newScale)
        x = wxMapResist(x, b.minX, b.maxX, maxOver)
        y = wxMapResist(y, b.minY, b.maxY, maxOver)
    }
    return WxMapViewState(scale = newScale, offsetX = x, offsetY = y)
}

/** 归一化画布坐标（0..1）→ 视口像素。 */
internal fun wxMapNormToPx(nx: Float, ny: Float, width: Float, height: Float, view: WxMapViewState): Offset =
    Offset(nx * width * view.scale + view.offsetX, ny * height * view.scale + view.offsetY)

/** 视口像素 → 归一化画布坐标（[wxMapNormToPx] 的逆）。 */
internal fun wxMapPxToNorm(x: Float, y: Float, width: Float, height: Float, view: WxMapViewState): Offset {
    val s = if (view.scale <= 0f) 1f else view.scale
    val w = if (width <= 0f) 1f else width
    val h = if (height <= 0f) 1f else height
    return Offset((x - view.offsetX) / s / w, (y - view.offsetY) / s / h)
}

/**
 * 一个可点击目标：key 是 hit kind + id 的组合，content 坐标是内容层像素（未乘视口变换）。
 * 几何按**视觉形状**定义（2026-12-27 重做命中的口径）：圆 = 图标画出来的圆，矩形 = 名字条 /
 * 气泡 / 雾团药丸画出来的框；**不再内置手指余量**——触点半径由 [wxMapPickTarget] 的探针统一加。
 */
internal data class WxMapHitTarget(
    val key: String,
    val contentX: Float,
    val contentY: Float,
    /** 圆形（图标）的视觉半径（视口像素，恒定屏幕大小）。0 = 没有圆。 */
    val radiusPx: Float = 0f,
    /**
     * 矩形（名字条 / 未读气泡 / 雾团药丸）的半宽 / 半高（视口像素）。与 [radiusPx] 可同时存在
     * （地点 = 圆章 + 名字条两个形状，任一被指尖碰到都算）。
     */
    val halfWidthPx: Float = 0f,
    val halfHeightPx: Float = 0f,
    /** 矩形的中心相对 [contentX] / [contentY] 的视口像素偏移（地点名字条挂在圆章下方）。 */
    val rectOffsetX: Float = 0f,
    val rectOffsetY: Float = 0f,
)

/**
 * 指尖探针半径（dp，2026-12-27）：判定「手指有没有碰到」用的触点半径——圆 / 矩形是图标本身，
 * 探针是手指肚的余量。20dp 头像 + 8dp 探针 ≈ 手指碰到头像边缘就算。
 */
internal const val WX_MAP_HIT_PROBE_DP = 8f

/** 探针覆盖打点：9×9 采样（每个轴），算「碰到多少面积」——同 tap 命中多个目标时取覆盖最大者。 */
private const val WX_MAP_HIT_PROBE_GRID = 9

/**
 * 命中检测（2026-12-27 重做 + 当日追加 z 序判定）：视口坐标转回内容坐标后分两层判：
 *
 * ① **触点落进哪个画出来的形状（圆 / 矩形）里 → 判画在最上面的那个**。调用方必须按
 *    **绘制顺序**构造 [targets]（列表末尾 = 最后画 = 最上层）。放大后头像环相邻头像只隔
 *    ~13dp（< 24dp 头像直径），画在上层的头像被下层邻居压住近一半：旧口径「覆盖面积最大者胜」
 *    会把点在上层头像左侧那片的触摸送给下层邻居（实测星河雅苑公寓点男性头像开了左下女性的卡）。
 *    视觉上这个像素属于谁（谁在上面），就判谁。
 * ② 都不在形状里、只有指尖探针碰到（[probePx]）→ 覆盖面积最大者胜；同覆盖面积取离中心更近的；
 *    再并列时 person / me / reply 优先，雾团排在最后。两层都没有 = 没点中，返回 null。
 *
 * [probePx] = 探针半径（视口像素，调用方按 [WX_MAP_HIT_PROBE_DP] 换算；0 = 退化为按点判定，
 * 单元测试用）。目标是屏幕像素几何（反向缩放后视觉恒定），内容空间比较时统一 ÷ scale。
 */
internal fun wxMapPickTarget(
    x: Float,
    y: Float,
    width: Float,
    height: Float,
    view: WxMapViewState,
    targets: List<WxMapHitTarget>,
    probePx: Float = 0f,
): WxMapHitTarget? {
    val norm = wxMapPxToNorm(x, y, width, height, view)
    val cx = norm.x * width
    val cy = norm.y * height
    val s = if (view.scale <= 0f) 1f else view.scale
    val probe = probePx.coerceAtLeast(0f) / s
    // ① 触点本体在形状里：从绘制顺序末尾往前找，第一个命中的就是画在最上面的。
    for (i in targets.indices.reversed()) {
        if (wxMapHitCoverage(cx, cy, targets[i], 0f, s) > 0) return targets[i]
    }
    if (probe <= 0f) return null
    // ② 探针兜底（旧口径保留）：覆盖面积最大者胜。
    var best: WxMapHitTarget? = null
    var bestCover = 0
    var bestDist = Float.MAX_VALUE
    var bestPriority = -1
    for (t in targets) {
        val cover = wxMapHitCoverage(cx, cy, t, probe, s)
        if (cover <= 0) continue
        val d = hypot(cx - t.contentX, cy - t.contentY)
        val priority = when (wxMapHitKind(t.key)) {
            "fog" -> 0
            "place" -> 1
            else -> 2 // person / me / reply
        }
        val better = cover > bestCover ||
            (cover == bestCover && (
                d < bestDist - 1e-3f ||
                    (kotlin.math.abs(d - bestDist) <= 1e-3f && priority > bestPriority)
                ))
        if (better) {
            best = t
            bestCover = cover
            bestDist = d
            bestPriority = priority
        }
    }
    return best
}

/** 探针圆（内容坐标半径 [probe]，圆心 [px],[py]）盖住目标形状的采样点数。 */
private fun wxMapHitCoverage(
    px: Float,
    py: Float,
    t: WxMapHitTarget,
    probe: Float,
    s: Float,
): Int {
    val r = t.radiusPx / s
    val hw = t.halfWidthPx / s
    val hh = t.halfHeightPx / s
    val rx = t.contentX + t.rectOffsetX / s
    val ry = t.contentY + t.rectOffsetY / s
    fun inside(x: Float, y: Float): Boolean {
        if (r > 0f && hypot(x - t.contentX, y - t.contentY) <= r) return true
        if (hw > 0f && hh > 0f &&
            kotlin.math.abs(x - rx) <= hw && kotlin.math.abs(y - ry) <= hh
        ) return true
        return false
    }
    if (probe <= 0f) return if (inside(px, py)) 1 else 0
    val n = WX_MAP_HIT_PROBE_GRID
    var hit = 0
    for (i in 0 until n) {
        val sx = px - probe + (2f * probe) * (i + 0.5f) / n
        for (j in 0 until n) {
            val sy = py - probe + (2f * probe) * (j + 0.5f) / n
            if (inside(sx, sy)) hit++
        }
    }
    return hit
}

/** hit key 的拼装与拆解：`place:<id>` / `fog:<region>` / `person:<key>`。 */
internal fun wxMapHitKey(kind: String, id: String): String = "$kind:$id"

internal fun wxMapHitKind(key: String): String = key.substringBefore(':', "")
internal fun wxMapHitId(key: String): String = key.substringAfter(':', "")

/** 人物 key 的拼装（联系人 / 附近的人上图的 key 口径），渲染、命中、动画与页面共用。 */
internal fun wxMapNearbyPersonKey(id: String): String = wxMapHitKey("nearby", id)

/**
 * 头像环「新人波纹 / 敲门新回复」查表键（2026-12-28 修）：联系人头像若关联了附近档案
 * （转正 / 世界书扫描匹配到已有联系人），动效状态存在档案上、按 `nearby:<档案id>` 查——
 * 直接用 [WxMapPerson.key]（`contact:<id>`）永远查不到，世界书扫出的新人在地图上零动效
 * （用户 2026-12-28 实报）。有档案 id 一律用它的附近键，否则退回自身 key。
 */
internal fun wxMapRingStateKey(person: WxMapPerson): String =
    person.archivePersonId?.takeIf { it.isNotBlank() }?.let { wxMapNearbyPersonKey(it) } ?: person.key

/** 心情变化光环时长（ms）：页面清动画 key 与头像动画共用一个值。 */
internal const val WX_MAP_MOOD_WAVE_MS = 2400


/**
 * 雾团药丸中心在画布对应轴上的钳位：锚点贴边时整颗药丸仍完整落在画布内
 * （中心最多挪半个药丸长）。[topInsetPx] = 顶部筛选条高度（安全区，V7 §5.6：
 * 药丸中心至少在筛选条下缘以下）。渲染与命中检测共用这一份计算。
 */
internal fun wxMapFogPillCenterPx(
    anchorPx: Float,
    canvasLen: Float,
    pillLen: Float,
    topInsetPx: Float = 0f,
): Float {
    if (pillLen <= 0f || canvasLen <= 0f) return anchorPx
    val half = pillLen / 2f
    if (half >= canvasLen / 2f) return canvasLen / 2f
    val lo = half + topInsetPx
    val hi = canvasLen - half
    if (lo > hi) return canvasLen / 2f
    return anchorPx.coerceIn(lo, hi)
}

// ----------------------------------------------------------------------
// 安全区（V7 §5.6）：屏幕固定件占掉的可摆放区域（dp）
// ----------------------------------------------------------------------

/** 顶部筛选条高度（dp，chips 行 + 内边距 + V8 §3.5 的淡底呼吸空间）。 */
internal const val WX_MAP_TOP_BAR_DP = 56f
/** 左下图例 + 比例尺占掉的高度（dp）。 */
internal const val WX_MAP_BOTTOM_SAFE_DP = 76f

/** 屏幕固定件占位（dp 绝对坐标）：顶部一条、底部一条（图例 + 比例尺 + 回位钮）。 */
internal fun wxMapSafeAreaObstacles(widthPx: Float, heightPx: Float, pxPerDp: Float): List<WxMapLabelRect> {
    if (widthPx <= 0f || heightPx <= 0f || pxPerDp <= 0f) return emptyList()
    val wDp = widthPx / pxPerDp
    val hDp = heightPx / pxPerDp
    return listOf(
        WxMapLabelRect(0f, 0f, wDp, WX_MAP_TOP_BAR_DP),
        WxMapLabelRect(0f, hDp - WX_MAP_BOTTOM_SAFE_DP, wDp, hDp),
    )
}

// ----------------------------------------------------------------------
// 地点标签避让（纯函数：图钉几何 → 每个标签的中心偏移，JVM 可测）
// ----------------------------------------------------------------------

/** 图钉圆章半径 / 浮字与圆章间隙 / 名字浮字估算高度（9sp 字，无底）。 */
internal const val WX_MAP_PIN_RADIUS_DP = 12f
private const val WX_MAP_LABEL_GAP_DP = 2f
internal const val WX_MAP_LABEL_HEIGHT_DP = 16f

/** 默认标签中心相对图钉中心的偏移（dp）：正下方，圆章下缘 + 间隙 + 半个标签高。 */
internal val WX_MAP_LABEL_DEFAULT_CENTER: Offset =
    Offset(0f, WX_MAP_PIN_RADIUS_DP + WX_MAP_LABEL_GAP_DP + WX_MAP_LABEL_HEIGHT_DP / 2f)

/** 名字浮字估算宽度（dp）：每个全角字 9dp（半角约 0.6 字宽），无底药丸的内边距。 */
internal fun wxMapLabelWidthDp(text: String): Float {
    var units = 0f
    for (ch in text) units += if (ch.code <= 0x7F) 0.6f else 1f
    return 9f * units
}

/** dp 空间矩形（避让用，闭区间语义按开区间算重叠）。 */
internal data class WxMapLabelRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun overlapArea(other: WxMapLabelRect): Float {
        val w = minOf(right, other.right) - maxOf(left, other.left)
        val h = minOf(bottom, other.bottom) - maxOf(top, other.top)
        return if (w > 0f && h > 0f) w * h else 0f
    }
}

/**
 * 地点标签避让：给每个图钉挑一个标签中心偏移（dp，相对图钉锚点），让标签尽量
 * 不压别的图钉圆章、不压已放好的标签、也不被推出画布。候选按「下 → 上 → 右 → 左 →
 * 四个斜角」依次试，取重叠面积最小的（全零直接采用）。画布尺寸未知时退回默认位。
 */
internal fun wxMapPlaceLabelOffsets(
    places: List<WxPlacedPin>,
    labelOf: (String) -> String,
    widthPx: Float,
    heightPx: Float,
    pxPerDp: Float,
    /** 额外的不可压占位（dp 绝对坐标；「我」的头像 + 名牌、顶部筛选条等）。 */
    extraObstacles: List<WxMapLabelRect> = emptyList(),
    /** 地点名 → 它的占地矩形（dp 绝对坐标；V8 §3.3：别家的占地是障碍，自家的不是）。 */
    parcelOf: (String) -> WxMapLabelRect? = { null },
): Map<String, Offset> {
    val out = LinkedHashMap<String, Offset>()
    if (places.isEmpty()) return out
    if (widthPx <= 0f || heightPx <= 0f || pxPerDp <= 0f) {
        for (p in places) out[p.placeName] = WX_MAP_LABEL_DEFAULT_CENTER
        return out
    }
    val wDp = widthPx / pxPerDp
    val hDp = heightPx / pxPerDp
    val canvasRect = WxMapLabelRect(0f, 0f, wDp, hDp)
    val anchors = places.map { Offset(it.x * wDp, it.y * hDp) }
    // 各家的占地矩形按 places 顺序预计算；打分时只算别人家的（不进 obstacles——
    // 那个列表不区分是谁的，而且会被后面已放好的标签复用）。
    val parcels = places.map { parcelOf(it.placeName) }
    val obstacles = ArrayList<WxMapLabelRect>(places.size * 2 + extraObstacles.size)
    obstacles += extraObstacles
    // 图钉圆章占位：任何标签都不该盖住图钉。
    for (a in anchors) {
        obstacles += WxMapLabelRect(
            a.x - WX_MAP_PIN_RADIUS_DP,
            a.y - WX_MAP_PIN_RADIUS_DP,
            a.x + WX_MAP_PIN_RADIUS_DP,
            a.y + WX_MAP_PIN_RADIUS_DP,
        )
    }
    for ((i, pin) in places.withIndex()) {
        val label = labelOf(pin.placeName)
        val halfW = wxMapLabelWidthDp(label) / 2f
        val halfH = WX_MAP_LABEL_HEIGHT_DP / 2f
        val rx = WX_MAP_PIN_RADIUS_DP + WX_MAP_LABEL_GAP_DP + halfW
        val dy = WX_MAP_PIN_RADIUS_DP + WX_MAP_LABEL_GAP_DP + halfH
        val a = anchors[i]
        val candidates = listOf(
            WX_MAP_LABEL_DEFAULT_CENTER,
            Offset(0f, -dy),
            Offset(rx, 0f),
            Offset(-rx, 0f),
            Offset(rx * 0.72f, dy * 0.72f),
            Offset(-rx * 0.72f, dy * 0.72f),
            Offset(rx * 0.72f, -dy * 0.72f),
            Offset(-rx * 0.72f, -dy * 0.72f),
        )
        var best = WX_MAP_LABEL_DEFAULT_CENTER
        var bestScore = Float.MAX_VALUE
        for (c in candidates) {
            val cx = a.x + c.x
            val cy = a.y + c.y
            val rect = WxMapLabelRect(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
            var score = 0f
            for (o in obstacles) score += rect.overlapArea(o)
            // 别家的地块也算障碍：地块变大后，别的地点的名字不该压在这块地上（自家的允许）。
            for ((j, parcel) in parcels.withIndex()) {
                if (j != i && parcel != null) score += rect.overlapArea(parcel)
            }
            // 超出画布的标签部分也算代价，避免被推到看不见的地方。
            val inside = rect.overlapArea(canvasRect)
            val total = (rect.right - rect.left) * (rect.bottom - rect.top)
            score += total - inside
            if (score < bestScore - 1e-4f) {
                bestScore = score
                best = c
            }
            if (bestScore <= 1e-4f) break
        }
        out[pin.placeName] = best
        val cx = a.x + best.x
        val cy = a.y + best.y
        obstacles += WxMapLabelRect(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
    }
    return out
}

/**
 * 片区名避让：片区名默认在片区多边形质心，但质心常被图钉 / 地点标签占住。
 * 在质心周围按「下→上→右→左→四斜角」由近到远试候选点，取与图钉圆章、地点标签、
 * 已放好的片区名重叠最少且不出画布的位置。返回 片区名 → 标签中心（dp，绝对坐标）。
 */
internal fun wxMapDistrictLabelCenters(
    districts: List<WxDistrictShape>,
    places: List<WxPlacedPin>,
    placeLabelOf: (String) -> String,
    placeOffsets: Map<String, Offset>,
    widthPx: Float,
    heightPx: Float,
    pxPerDp: Float,
    /** 额外的不可压占位（屏幕固定件的安全区，V7 §5.6）。 */
    extraObstacles: List<WxMapLabelRect> = emptyList(),
): Map<String, Offset> {
    val out = LinkedHashMap<String, Offset>()
    if (districts.isEmpty()) return out
    val wDp = if (pxPerDp > 0f) widthPx / pxPerDp else 0f
    val hDp = if (pxPerDp > 0f) heightPx / pxPerDp else 0f
    if (wDp <= 0f || hDp <= 0f) {
        for (d in districts) {
            val c = wxMapPolygonCentroid(d.polygon)
            out[d.name] = Offset(c.x * wDp, c.y * hDp)
        }
        return out
    }
    val anchors = places.map { Offset(it.x * wDp, it.y * hDp) }
    val obstacles = ArrayList<WxMapLabelRect>(extraObstacles)
    for (a in anchors) {
        obstacles += WxMapLabelRect(
            a.x - WX_MAP_PIN_RADIUS_DP,
            a.y - WX_MAP_PIN_RADIUS_DP,
            a.x + WX_MAP_PIN_RADIUS_DP,
            a.y + WX_MAP_PIN_RADIUS_DP,
        )
    }
    for ((i, pin) in places.withIndex()) {
        val off = placeOffsets[pin.placeName] ?: WX_MAP_LABEL_DEFAULT_CENTER
        val cx = anchors[i].x + off.x
        val cy = anchors[i].y + off.y
        val halfW = wxMapLabelWidthDp(placeLabelOf(pin.placeName)) / 2f
        val halfH = WX_MAP_LABEL_HEIGHT_DP / 2f
        obstacles += WxMapLabelRect(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
    }
    val canvasRect = WxMapLabelRect(0f, 0f, wDp, hDp)
    val dirs = listOf(
        Offset(0f, 1f), Offset(0f, -1f), Offset(1f, 0f), Offset(-1f, 0f),
        Offset(0.7f, 0.7f), Offset(-0.7f, 0.7f), Offset(0.7f, -0.7f), Offset(-0.7f, -0.7f),
    )
    for (d in districts) {
        val centroid = wxMapPolygonCentroid(d.polygon)
        val base = Offset(centroid.x * wDp, centroid.y * hDp)
        val halfW = wxMapLabelWidthDp(d.name) / 2f
        val halfH = WX_MAP_LABEL_HEIGHT_DP / 2f
        val candidates = ArrayList<Offset>()
        candidates += base
        for (r in floatArrayOf(14f, 28f, 44f, 64f)) {
            for (dir in dirs) candidates += Offset(base.x + dir.x * r, base.y + dir.y * r)
        }
        var best = base
        var bestScore = Float.MAX_VALUE
        for (c in candidates) {
            val rect = WxMapLabelRect(c.x - halfW, c.y - halfH, c.x + halfW, c.y + halfH)
            var score = 0f
            for (o in obstacles) score += rect.overlapArea(o)
            val total = (rect.right - rect.left) * (rect.bottom - rect.top)
            score += total - rect.overlapArea(canvasRect)
            if (score < bestScore - 1e-4f) {
                bestScore = score
                best = c
            }
            if (bestScore <= 1e-4f) break
        }
        out[d.name] = best
        obstacles += WxMapLabelRect(best.x - halfW, best.y - halfH, best.x + halfW, best.y + halfH)
    }
    return out
}

// ----------------------------------------------------------------------
// 地图上的人（联系人 + 附近的人统一成一个形状，供图钉堆 / 卡片 / 偶遇共用）
// ----------------------------------------------------------------------

/**
 * 地图上的一个人。[key] 同时是命中 key：`contact:<id>` / `nearby:<id>`；
 * [placeName] 非空 = 在本地主城该地点；否则 [region] 非空 = 在远方雾团；两者都空 = 不上图。
 */
internal data class WxMapPerson(
    val key: String,
    /** 正式联系人的 id；附近的人未转正为 null。 */
    val contactId: String?,
    val nearbyId: String?,
    /**
     * 这个人的附近档案 id（2026-12-28）：点头像有档案就直接开完整档案面板。
     * 不动 [nearbyId] 语义（命中 key / 导出分类 / 聚焦目标都靠它）——联系人条目这里
     * 是关联档案（转正 / 世界书关联）的 id，普通联系人 null。
     */
    val archivePersonId: String? = null,
    val name: String,
    val avatarFile: File?,
    /** 心情档次（愉悦 / 平静 / 低落 / 烦躁 / 戒备）；null = 没有心情数据。 */
    val mood: String?,
    val statusText: String,
    val placeName: String,
    val region: String,
    /** 正式好友实线描边；未互动附近的人虚线。 */
    val friend: Boolean,
    /** 一句话档案（联系人 relation / 附近的人 identity+bio）。 */
    val profile: String,
    /** 最近小动态（附近的人）。 */
    val recentNotes: List<String>,
    /** 性别（男 / 女 / 空 = 未知）。 */
    val gender: String = "",
    val identity: String = "",
    val appearance: String = "",
    val figure: String = "",
    val personality: String = "",
    val speechStyle: String = "",
    val relations: String = "",
    /** 与「我」的关系（明面字段）。 */
    val relationToMe: String = "",
    val bio: String = "",
    /** 人群深浅（none / gray / dark；联系人取其关联的附近档案）。 */
    val shade: String = "",
    /** 心情动画的命中 key（`nearby:<id>`）：联系人没有自己的心情层，跟关联的附近档案对齐；空 = 用 [key]。 */
    val moodAnimKey: String = "",
)

/**
 * 把存档里的联系人 + 附近的人解析成地图上的人：联系人经 [WechatRoutine.effectivePlace]
 * 解析（剧情 / 微信标签新鲜用标签，过期或没有回落作息表）；附近的人直读字段
 * （placeName 非空用 placeName，否则 region）。
 */
internal fun wxMapResolvePeople(
    data: WechatData,
    root: File,
): List<WxMapPerson> = buildList {
    for (c in data.contacts) {
        val resolved = WechatRoutine.effectivePlace(data, c, data.nowMillis)
        val placeName = resolved?.first.orEmpty()
        val region = if (placeName.isEmpty()) resolved?.second.orEmpty().trim() else ""
        if (placeName.isEmpty() && region.isEmpty()) continue
        val linked = WechatGreetingOps.linkedNearbyPerson(data, c)
        val linkedProfile = linked?.profile
        add(
            WxMapPerson(
                key = "contact:${c.id}",
                contactId = c.id,
                nearbyId = null,
                // 转正 / 世界书关联者找回档案；普通联系人为 null（仍开地图小卡）。
                archivePersonId = linked?.id,
                name = c.displayName(),
                avatarFile = wxMapAvatarFile(c.avatarPath, c.characterId, root),
                // 转正联系人的心情存在关联的附近档案上（懒刷新统一维护）。
                mood = linked?.mood?.mood?.takeIf { it.isNotBlank() },
                statusText = "",
                placeName = placeName,
                region = region,
                friend = true,
                profile = WechatGreetingOps.contactRelationText(data, c),
                recentNotes = emptyList(),
                gender = when (c.gender) {
                    WX_GENDER_MALE -> "男"
                    WX_GENDER_FEMALE -> "女"
                    else -> ""
                },
                identity = linkedProfile?.identity.orEmpty(),
                appearance = linkedProfile?.appearance.orEmpty(),
                figure = linkedProfile?.figure.orEmpty(),
                personality = linkedProfile?.personality.orEmpty(),
                speechStyle = linkedProfile?.speechStyle.orEmpty(),
                relations = linkedProfile?.relations.orEmpty(),
                relationToMe = WechatGreetingOps.contactRelationText(data, c),
                bio = WechatGreetingOps.contactPersonaText(data, c),
                // 有附近档案时以它为准；AI 直接生成的联系人用自带底色（2026-12-26）。
                shade = linked?.shade ?: c.shade,
                moodAnimKey = linked?.let { wxMapNearbyPersonKey(it.id) }.orEmpty(),
            ),
        )
    }
    for (p in data.nearbyPeople) {
        // 已转正且联系人还在档：统一只画联系人那条（同一人不再重复出现两个头像）。
        if (p.promotedContactId != null && data.contact(p.promotedContactId) != null) continue
        // V4 §2.3：心情档过期且有作息表 → 位置与状态文案一起按作息回落（UI 呈现层，
        // 提示词组装仍直读存档值）。
        val effective = WechatRoutine.effectiveNearby(data, p, data.nowMillis)
        val placeName = (effective?.first ?: p.placeName).trim()
        val region = if (placeName.isEmpty()) p.region.trim() else ""
        if (placeName.isEmpty() && region.isEmpty()) continue
        add(
            WxMapPerson(
                key = wxMapNearbyPersonKey(p.id),
                contactId = p.promotedContactId,
                nearbyId = p.id,
                archivePersonId = p.id,
                name = p.name,
                avatarFile = p.avatarPath?.takeIf { it.isNotBlank() }
                    ?.let { File(root, it).takeIf { f -> f.isFile } },
                mood = p.mood?.mood?.takeIf { it.isNotBlank() },
                statusText = effective?.second ?: p.statusText,
                placeName = placeName,
                region = region,
                friend = p.interacted || p.promotedContactId != null,
                profile = p.profile.identity,
                recentNotes = p.recentNotes,
                gender = p.gender,
                identity = p.profile.identity,
                appearance = p.profile.appearance,
                figure = p.profile.figure,
                personality = p.profile.personality,
                speechStyle = p.profile.speechStyle,
                relations = p.profile.relations,
                relationToMe = p.profile.relationToMe,
                bio = p.profile.bio,
                shade = p.shade,
            ),
        )
    }
}

/** 联系人头像：上传头像文件优先，回落绑定的角色卡文件（与 rememberWxAvatarFile 同规则）。 */
internal fun wxMapAvatarFile(avatarPath: String, characterId: String, root: File): File? {
    avatarPath.takeIf { it.isNotBlank() }?.let {
        val f = File(root, it)
        if (f.isFile) return f
    }
    characterId.takeIf { it.isNotBlank() }?.let {
        // 与 ChatSessionAssets.characterCardFile 同规则：png / webp / json 三种扩展名。
        for (ext in listOf("png", "webp", "json")) {
            val f = File(root, "characters/$it.$ext")
            if (f.isFile) return f
        }
    }
    return null
}

/** 图钉上人物堆的归属：本地按地点名分组，远方按区域名分组。 */
internal fun wxMapPeopleAtPlace(people: List<WxMapPerson>, placeName: String): List<WxMapPerson> =
    people.filter { it.placeName == placeName }

internal fun wxMapPeopleInRegion(people: List<WxMapPerson>, region: String): List<WxMapPerson> =
    people.filter { it.region == region }

/**
 * 附近的人筛选（2026-12-28，纯函数供单测）：有附近档案的人按分类 [category]（[NEARBY_CAT_ALL] = 不筛）
 * 和用户标签 [tag] 过滤；没有附近档案的普通联系人恒显示。聚焦目标 [focusPersonKey] 即使被筛掉也
 * 留在结果里（跳过去不能落在空白上）。
 */
internal fun wxMapFilterPeople(
    data: app.tellev.core.wechat.WechatData,
    people: List<WxMapPerson>,
    category: String,
    tag: String,
    focusPersonKey: String? = null,
): List<WxMapPerson> {
    val nearbyById = data.nearbyPeople.associateBy { it.id }
    val matched = people.filter { p ->
        val person = p.archivePersonId?.let { nearbyById[it] } ?: return@filter true
        val categoryOk = category == NEARBY_CAT_ALL || nearbyInCategory(data, person, category)
        val tagOk = tag.isBlank() || tag in person.tags
        categoryOk && tagOk
    }
    val forced = focusPersonKey?.let { key -> people.firstOrNull { it.key == key } }
    return if (forced != null && matched.none { it.key == forced.key }) matched + forced else matched
}

/** 住宅形态（回落到「我」的位置时优先挑这些；home 只为旧档兼容）。 */
private val WX_MAP_HOME_TYPES = setOf("house", "apartment", "courtyard", "cave", "home")

/**
 * 「我」在画布上的地点名（已做回落）：myPlace 必须是已上图的本地地点；否则依次回落 myHomes →
 * 第一处住宅类地点。都没有返回空串（不画「我」；老档不追溯强画）。
 */
internal fun wxMapMePlaceName(map: WxMapData, layout: WxMapLayout): String {
    val painted = layout.places.mapTo(HashSet()) { it.placeName }
    if (map.myPlace.isNotBlank() && map.myPlace in painted) return map.myPlace
    map.myHomes.firstOrNull { it in painted }?.let { return it }
    return map.places
        .firstOrNull { it.planned && it.region.isEmpty() && it.name in painted && it.type in WX_MAP_HOME_TYPES }
        ?.name.orEmpty()
}

// ----------------------------------------------------------------------
// 配色映射（纯函数：色值都来自 WxMapColors，不出现字面量）
// ----------------------------------------------------------------------

/** 地点类型 → 图钉类别色（按「居住 / 工作 / 餐饮住宿 / 学习 / 公园 / 医疗 / 商业 / 生活娱乐」分族）。 */
internal fun wxMapPinColor(type: String, c: WxMapColors): Color = when (type) {
    // 居住。
    "house", "apartment", "courtyard", "cave", "home" -> c.pinHome
    // 工作 / 行政 / 交通。
    "work", "yamen", "station" -> c.pinWork
    // 餐饮与住宿。
    "cafe", "restaurant", "bar", "teahouse", "inn", "hotel" -> c.pinCafe
    // 学习。
    "school" -> c.pinSchool
    // 公园 / 灵泉。
    "park", "spring" -> c.pinPark
    // 医疗。
    "hospital", "clinic" -> c.pinHospital
    // 商业。
    "shop", "market" -> c.pinShop
    // 生活娱乐 / 文化 / 门中场所。
    "cinema", "gym", "square", "stage", "temple", "sect", "alchemy", "arena", "pavilion" -> c.pinLife
    else -> c.pinOther
}

/** 心情档次 → 小色点；未知 / 空 = 平静灰。 */
internal fun wxMapMoodColor(mood: String?, c: WxMapColors): Color = when (mood) {
    "愉悦" -> c.moodJoy
    "低落" -> c.moodLow
    "烦躁" -> c.moodAnnoy
    "戒备" -> c.moodGuard
    null, "" -> c.moodCalm
    else -> c.moodCalm
}

// ----------------------------------------------------------------------
// 画布
// ----------------------------------------------------------------------

/**
 * 地图画布（设计纪要 §15.1）：底层 Canvas 按「纸面 → 片区 → 公园 → 河 → 道路」绘制，
 * 上层 Compose 画图钉 / 人物头像堆 / 雾团 / 「我」；最顶再压一层四边羽化雾带。
 * 手势：捏合缩放（0.6~3.0，质心锚定）+ 拖动 + 双击放大 + 单击命中检测（图钉 / 头像 / 雾团）。
 * 右下悬浮钮回到「我」的位置（重置视口）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WxMapCanvas(
    map: WxMapData,
    layout: WxMapLayout,
    people: List<WxMapPerson>,
    modifier: Modifier = Modifier,
    /** 微信「我」的手机资料（头像 / 资料卡）；null = 只按 myPlace 画一个品牌色圆点。 */
    me: WechatData? = null,
    /** 正文会话的角色卡 id（「我」没上传头像时回落角色卡图）。 */
    meCharacterId: String? = null,
    /** 「我」在地图上的地点名（已做回落；空 = 不上图）。 */
    mePlaceName: String = "",
    /** 心情刚变、正在播光环动画的人（`nearby:<id>` / `contact:<id>`）。 */
    animatedMoodKeys: Set<String> = emptySet(),
    /** 有未读消息 / 未看敲门的人（同 key 口径）：头像播呼吸圈。 */
    unreadKeys: Set<String> = emptySet(),
    /** 本批新刷出来、还没看过档案 / 会话的附近的人（`nearby:<id>`）：心情色扩散水波。 */
    newKeys: Set<String> = emptySet(),
    /** 有新回复 / 未看敲门的附近的人（同 key 口径）：心情色原地呼吸描边环。 */
    replyKeys: Set<String> = emptySet(),
    /** 未读回复的气泡预览（V8 §4A：key = wxMapNearbyPersonKey(personId) → 一句话）。 */
    replyPreviews: Map<String, String> = emptyMap(),
    /** 外部聚焦请求（附近卡片「看位置」进图）；key 变化即飞一次，null 不动作。 */
    focusTarget: WxMapFocusTarget? = null,
    /** 附近的人筛选面板（2026-12-28）：分类计数 / 用户标签 / 当前选中的分类与标签。 */
    nearbyFilterCounts: Map<String, Int> = emptyMap(),
    nearbyFilterTags: List<String> = emptyList(),
    nearbyFilterCategory: String = NEARBY_CAT_ALL,
    nearbyFilterTag: String = "",
    /** 面板里选了分类 / 标签：两个值一起回传（分类 = [NEARBY_CAT_ALL] 表示不筛）。 */
    onNearbyFilterChange: (String, String) -> Unit = { _, _ -> },
    onPlaceTap: (WxPlace) -> Unit = {},
    onFogTap: (String) -> Unit = {},
    onPersonTap: (WxMapPerson) -> Unit = {},
    /** 点未读回复气泡：直接进打招呼会话，不看档案卡（V8 §0.8）。 */
    onReplyTap: (WxMapPerson) -> Unit = {},
    onMeTap: () -> Unit = {},
    onBlankTap: () -> Unit = {},
) {
    val mc = wxMapColors()
    // 底图皮肤随地图 theme（V7 §5.1）：纸面 / 路 / 水 / 绿地 / 雾带 / 标签底。
    val base = wxMapBaseColorsFor(map.theme)
    // 九期城市色板（街区 / 楼体 / 树 / 海）与路名测量器。
    val cityColors = wxMapCityColorsFor(map.theme)
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    // 视口回弹动画等程序化动画的协程域（手势回调里拿不到 CoroutineScope）。
    val scope = rememberCoroutineScope()
    var view by remember(map.id) { mutableStateOf(WxMapViewState(scale = WX_MAP_DEFAULT_SCALE)) }
    var canvasPx by remember { mutableStateOf(IntOffset(0, 0)) }
    // 惯性滑动动画 job（2026-12-27）：拖动 / 双击手势开始时先取消；两个 pointerInput 块共用，放 state。
    val flingJob = remember { mutableStateOf<Job?>(null) }
    // 外部聚焦（附近卡片「看位置」进图）：key 变化 / 画布尺寸首次就绪时飞到目标居中。
    // canvasPx 进 key 是为了「刚打开地图层、首帧还没量到尺寸」的时序——尺寸就绪后再飞。
    LaunchedEffect(focusTarget, canvasPx) {
        val target = focusTarget ?: return@LaunchedEffect
        val w = canvasPx.x.toFloat()
        val h = canvasPx.y.toFloat()
        if (w <= 0f || h <= 0f) return@LaunchedEffect
        flingJob.value?.cancel()
        val from = view
        val to = wxMapViewCenteredOn(target.nx, target.ny, w, h, WX_MAP_DEFAULT_SCALE)
        animate(0f, 1f, animationSpec = tween(320, easing = FastOutSlowInEasing)) { t, _ ->
            view = WxMapViewState(
                scale = from.scale + (to.scale - from.scale) * t,
                offsetX = from.offsetX + (to.offsetX - from.offsetX) * t,
                offsetY = from.offsetY + (to.offsetY - from.offsetY) * t,
            )
        }
    }
    // 定位光圈（2026-12-28）：聚焦 key 变化 → 目标图章 + 头像各播 3 圈脉冲（约 3 秒）后熄灭。
    var highlightKey by remember(map.id) { mutableStateOf<String?>(null) }
    var highlightFrac by remember { mutableStateOf(0f) }
    LaunchedEffect(focusTarget) {
        val target = focusTarget ?: return@LaunchedEffect
        highlightKey = target.key
        animate(0f, 1f, animationSpec = tween(2400, easing = LinearEasing)) { t, _ ->
            highlightFrac = t
        }
        highlightKey = null
    }
    // 视口派生量（2026-12-27 性能）：invScale 是精确值，给渲染（捏合时逐帧变，graphicsLayer 里Deferred 读）；
    // ringScale / qScale 是量化档位，给头像环几何与避让 / 命中这些重活——拖动不改缩放就整段不重算。
    val invScale by remember { derivedStateOf { 1f / view.scale.coerceAtLeast(0.01f) } }
    val ringScale by remember { derivedStateOf { wxMapRingScale(view.scale) } }
    val ringMax = wxMapAvatarRingMax(ringScale)
    val qScale by remember { derivedStateOf { wxMapQuantizeScale(view.scale) } }
    val qInvScale = 1f / qScale.coerceAtLeast(0.01f)
    // 指尖探针半径（px）：命中判定统一加的手指余量（2026-12-27 命中重做）。
    val hitProbePx = with(density) { WX_MAP_HIT_PROBE_DP.dp.toPx() }
    val lod = wxMapLodLevel(qScale)
    // 视口对准「我」：首次拿到画布尺寸、或「我」的地点 / 坐标变了（重新生成地图）时重新对准。
    var centeredKey by remember(map.id) { mutableStateOf<String?>(null) }
    // 顶部筛选：typeFilter = 类型筛选；peopleOnly = 只留当前有人的地点；homeOnly = 只看我的家
    // （V6 §2.3，myHomes 非空时才有这一项）；三者互斥。
    var typeFilter by rememberSaveable(map.id) { mutableStateOf<String?>(null) }
    var peopleOnly by rememberSaveable(map.id) { mutableStateOf(false) }
    var homeOnly by rememberSaveable(map.id) { mutableStateOf(false) }
    // 附近的人筛选面板展开态（2026-12-28）；选中值本身在页面层（要算过滤后的人）。
    var filterPanelOpen by rememberSaveable(map.id) { mutableStateOf(false) }

    val placesByName = remember(map) { map.places.associateBy { it.name } }
    // 筛选后仍要上台面的图钉：不合条件的连人带标签一起隐藏（「我」不受筛选影响）。
    val visiblePins = remember(layout, placesByName, typeFilter, peopleOnly, homeOnly, map.myHomes, people) {
        when {
            homeOnly -> layout.places.filter { it.placeName in map.myHomes }
            typeFilter != null -> layout.places.filter { placesByName[it.placeName]?.type == typeFilter }
            peopleOnly -> layout.places.filter { wxMapPeopleAtPlace(people, it.placeName).isNotEmpty() }
            else -> layout.places
        }
    }
    // 筛选没命中的地点：街区 / 楼整体压暗（不隐藏，城市还是一座城）。
    val dimmedPlaces = remember(layout, visiblePins) {
        val visible = visiblePins.mapTo(HashSet()) { it.placeName }
        layout.places.map { it.placeName }.filter { it !in visible }.toSet()
    }
    // 顶部 chips 的类型清单：当前图里出现的类型，按数量降序（other 不占位）。
    val filterTypes = remember(layout, placesByName) {
        val counts = LinkedHashMap<String, Int>()
        for (pin in layout.places) {
            val type = placesByName[pin.placeName]?.type ?: continue
            if (type == WxMapPlaceTypes.OTHER) continue
            counts[type] = (counts[type] ?: 0) + 1
        }
        counts.entries.sortedByDescending { it.value }.map { it.key }
    }
    // 气泡宽度实测（九期二期）：按字体真实量出来，估算公式只做兜底——估算偏窄时字会被省略号吃掉。
    val bubbleMeasurer = rememberTextMeasurer()
    val bubbleWidthsDp = remember(replyPreviews, density, bubbleMeasurer) {
        val style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Normal)
        replyPreviews.mapValues { (_, text) ->
            bubbleMeasurer.measure(AnnotatedString(text), style).size.width / density.density + WX_MAP_BUBBLE_PAD_X_DP * 2f
        }
    }
    // 文本 → 实测宽度；同一地点同一条预览对应同一个人，按文本查即可，查不到走估算。
    val bubbleWidthByText = remember(bubbleWidthsDp) { HashMap<String, Float>().apply { bubbleWidthsDp.forEach { (k, v) -> put(replyPreviews[k].orEmpty(), v) } } }
    fun bubbleW(text: String): Float = bubbleWidthByText[text] ?: wxMapBubbleWidthDp(text)
    // 未读回复气泡（V8 §4A.3）：地点名 → personKey → 气泡中心相对图钉的偏移（dp）。
    // 常驻（无计时器、无同屏上限）；已读后 replyPreviews 不再含此人，气泡随重组消失。
    // 这份表四处共用：① 名字避让障碍 ② 片区名避让障碍 ③ 命中圈 ④ WxMapPin 渲染。
    //
    // 2026-12-27 修漂移：落位/钳位必须在**屏幕空间**算。图钉的归一化 x 可以 > 1（世界比视口宽），
    // 之前用「归一化 × 画布 dp」当锚点再按画布宽钳位，等于把在视口外的图钉也当作基准，
    // 缩放后气泡相对头像越拉越远。现在先把图钉投到屏幕 dp，再钳进视口，最后折回相对偏移
    // （气泡在反向缩放的图钉层里画，屏幕 dp 偏移是恒定的）。图钉在视口外就不画它的气泡。
    // derivedStateOf（2026-12-27 性能）：拖动每帧都会重算，但内容不变（结构相等）就不向下游
    // 传播——labelOffsets / targets 这些 keyed on 它的重活整段跳过。
    val replyBubbleCenters by remember {
        derivedStateOf {
            val pxPerDp = density.density
            if (pxPerDp <= 0f || canvasPx.x <= 0 || canvasPx.y <= 0) {
                emptyMap()
            } else {
                val wDp = canvasPx.x / pxPerDp
                val hDp = canvasPx.y / pxPerDp
                buildMap {
                    for (pin in visiblePins) {
                        // 图钉在屏幕上的位置（dp）。
                        val pinSX = (pin.x * canvasPx.x * view.scale + view.offsetX) / pxPerDp
                        val pinSY = (pin.y * canvasPx.y * view.scale + view.offsetY) / pxPerDp
                        // 图钉整个在视口外就不画它的气泡（否则会贴边悬空、看着像跑位）。
                        if (pinSX < -80f || pinSX > wDp + 80f || pinSY < -80f || pinSY > hDp + 80f) continue
                        // 只取当前缩放档位的槽位上限内、有预览的人（people 顺序）。
                        val withPreview = wxMapPeopleAtPlace(people, pin.placeName)
                            .take(ringMax)
                            .mapNotNull { p -> replyPreviews[p.key]?.let { p to it } }
                        if (withPreview.isEmpty()) continue
                        val centers = wxMapReplyBubbleCentersForWidths(
                            withPreview.map { bubbleW(it.second) },
                            pinSX,
                            pinSY,
                            wDp,
                            ringRadiusDp = wxMapAvatarRingRadiusDp(ringScale),
                        )
                        put(pin.placeName, withPreview.indices.associate { i -> withPreview[i].first.key to centers[i] })
                    }
                }
            }
        }
    }
    LaunchedEffect(canvasPx, mePlaceName, layout) {
        if (canvasPx.x <= 0 || canvasPx.y <= 0) return@LaunchedEffect
        val pin = layout.places.firstOrNull { it.placeName == mePlaceName }
        val key = pin?.let { "${it.placeName}:${it.x}:${it.y}" } ?: "none"
        if (centeredKey == key) return@LaunchedEffect
        view = if (pin != null) {
            wxMapViewCenteredOn(pin.x, pin.y, canvasPx.x.toFloat(), canvasPx.y.toFloat(), WX_MAP_DEFAULT_SCALE)
        } else {
            // 「我」不在本地地图：世界居中（V8 §4B.1），不再把内容区左上角钉在屏幕左上。
            wxMapViewCenteredOn(0.5f, 0.5f, canvasPx.x.toFloat(), canvasPx.y.toFloat(), WX_MAP_DEFAULT_SCALE)
        }
        centeredKey = key
    }
    // 地点标签避让：同一张底图 + 画布尺寸下偏移固定。keyed on 量化缩放档位（2026-12-27
    // 性能）：拖动不改缩放就不重算（view → qInvScale / ringScale）。
    val labelOffsets = remember(visiblePins, placesByName, canvasPx, density, mePlaceName, layout, people, replyBubbleCenters, qInvScale, ringScale) {
        val extra = ArrayList<WxMapLabelRect>()
        val pxPerDp = density.density
        if (canvasPx.x > 0 && canvasPx.y > 0 && pxPerDp > 0f) {
            // 图钉层的偏移都是屏幕 dp（外面有反向缩放），换到内容坐标要乘 inv（量化档位）。
            val inv = qInvScale
            // 「我」的头像（20dp，图钉左下角）+ 呼吸圈：占位略放大，免得地点名压上来。
            if (mePlaceName.isNotBlank()) {
                layout.places.firstOrNull { it.placeName == mePlaceName }?.let { mePin ->
                    val center = wxMapMeCenterDp()
                    val ax = mePin.x * canvasPx.x / pxPerDp + center.x * inv
                    val ay = mePin.y * canvasPx.y / pxPerDp + center.y * inv
                    val r = 16f * inv
                    extra += WxMapLabelRect(ax - r, ay - r, ax + r, ay + r)
                }
            }
            // 每个地点头像环上的头像 / 「+N」气泡也别让名字压上去（V7 §5.5 环形几何）。
            val half = WX_MAP_AVATAR_SIZE_DP / 2f
            for (pin in visiblePins) {
                val slots = wxMapAvatarSlotCount(wxMapPeopleAtPlace(people, pin.placeName).size, ringScale)
                for (i in 0 until slots) {
                    val c = wxMapAvatarRingCenterDp(i, ringScale)
                    val ax = pin.x * canvasPx.x / pxPerDp + c.x * inv
                    val ay = pin.y * canvasPx.y / pxPerDp + c.y * inv
                    val hr = half * inv
                    extra += WxMapLabelRect(ax - hr, ay - hr, ax + hr, ay + hr)
                }
            }
            // 屏幕固定件的安全区（V7 §5.6）：顶部筛选条 / 底部图例 + 比例尺也不许压。
            extra += wxMapSafeAreaObstacles(canvasPx.x.toFloat(), canvasPx.y.toFloat(), pxPerDp)
            // 未读回复气泡也是地名的障碍（V8 §4A.3）：翻转时地名会让位。
            for (pin in visiblePins) {
                val centers = replyBubbleCenters[pin.placeName] ?: continue
                for ((personKey, center) in centers) {
                    val text = replyPreviews[personKey] ?: continue
                    val cx = pin.x * canvasPx.x / pxPerDp + center.x * inv
                    val cy = pin.y * canvasPx.y / pxPerDp + center.y * inv
                    val halfW = bubbleW(text) / 2f * inv
                    val halfH = WX_MAP_BUBBLE_HEIGHT_DP / 2f * inv
                    extra += WxMapLabelRect(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
                }
            }
        }
        wxMapPlaceLabelOffsets(
            places = visiblePins,
            labelOf = { name -> placesByName[name]?.displayName.orEmpty() },
            widthPx = canvasPx.x.toFloat(),
            heightPx = canvasPx.y.toFloat(),
            pxPerDp = density.density,
            extraObstacles = extra,
            // 别家的占地是地名障碍，自家的不是（V8 §3.3：默认位就在图钉正下方，
            // 把自己的地当障碍会把所有名字推得到处飞）。
            parcelOf = { name ->
                layout.footprints.firstOrNull { it.placeName == name }?.let { fp ->
                    WxMapLabelRect(
                        (fp.center.x - fp.halfW) * canvasPx.x / pxPerDp,
                        (fp.center.y - fp.halfH) * canvasPx.y / pxPerDp,
                        (fp.center.x + fp.halfW) * canvasPx.x / pxPerDp,
                        (fp.center.y + fp.halfH) * canvasPx.y / pxPerDp,
                    )
                }
            },
        )
    }
    // 片区名避让：默认质心常压在图钉/地点标签下，按同一套障碍物挪到空处。
    // key 同样收窄到量化缩放档位（2026-12-27 性能），拖动期间不重算。
    val districtCenters = remember(layout.districts, labelOffsets, visiblePins, placesByName, canvasPx, density, replyBubbleCenters, qInvScale) {
        val pxPerDp = density.density
        // 片区名同样避开顶部筛选条、底部图例 / 比例尺（V7 §5.6）与未读回复气泡（V8 §4A.3）。
        val extra = ArrayList<WxMapLabelRect>()
        extra += wxMapSafeAreaObstacles(canvasPx.x.toFloat(), canvasPx.y.toFloat(), pxPerDp)
        if (canvasPx.x > 0 && canvasPx.y > 0 && pxPerDp > 0f) {
            val inv = qInvScale
            for (pin in visiblePins) {
                val centers = replyBubbleCenters[pin.placeName] ?: continue
                for ((personKey, center) in centers) {
                    val text = replyPreviews[personKey] ?: continue
                    val cx = pin.x * canvasPx.x / pxPerDp + center.x * inv
                    val cy = pin.y * canvasPx.y / pxPerDp + center.y * inv
                    val halfW = wxMapBubbleWidthDp(text) / 2f * inv
                    val halfH = WX_MAP_BUBBLE_HEIGHT_DP / 2f * inv
                    extra += WxMapLabelRect(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
                }
            }
        }
        wxMapDistrictLabelCenters(
            districts = layout.districts,
            places = visiblePins,
            placeLabelOf = { name -> placesByName[name]?.displayName.orEmpty() },
            placeOffsets = labelOffsets,
            widthPx = canvasPx.x.toFloat(),
            heightPx = canvasPx.y.toFloat(),
            pxPerDp = pxPerDp,
            extraObstacles = extra,
        )
    }
    // 雾团药丸实测尺寸：渲染贴边钳位与命中目标中心共用（尺寸出来前按锚点原位置）。
    val fogPillSizes = remember { mutableStateMapOf<String, IntSize>() }
    val fogPillSizesSnapshot = fogPillSizes.toMap()
    // 命中目标：图钉 + 头像环 + 雾团（V7 §5.3：图钉/头像反向缩放，命中几何按 invScale 收进内容坐标）。
    // **插入顺序必须等于绘制顺序**（末尾画在最上层）：wxMapPickTarget 的 z 序判定按列表倒序找第一个
    // 被触点盖住的目标——未读气泡画在头像下面就必须排在头像前面，雾团里的「我」同理。
    // invScale / lod 已在开头声明（量化档位，2026-12-27 性能）：拖动期间这份列表不重建。
    val targets = remember(
        visiblePins, mePlaceName, people, canvasPx, density, fogPillSizesSnapshot, qInvScale, lod, ringScale, layout,
        replyBubbleCenters, replyPreviews, bubbleWidthsDp,
    ) {
        val w = canvasPx.x.toFloat()
        val h = canvasPx.y.toFloat()
        if (w <= 0f || h <= 0f) {
            emptyList()
        } else {
            buildList {
                // 2026-12-27 命中重做：几何改回**视觉形状**（头像圆 12dp / 圆章 12dp / 名字条矩形 /
                // 雾团药丸矩形），手指余量统一由 pick 的探针加——不再有 30~41dp 的隐形大触达圈。
                val personR = with(density) { (WX_MAP_AVATAR_SIZE_DP / 2f).dp.toPx() }
                val placeIconR = with(density) { WX_MAP_PIN_RADIUS_DP.dp.toPx() }
                val moreBubbleR = with(density) { (WX_MAP_AVATAR_MORE_SIZE_DP / 2f).dp.toPx() }
                fun ringOffset(center: Offset): Pair<Float, Float> = with(density) {
                    (center.x.dp.toPx() * qInvScale) to (center.y.dp.toPx() * qInvScale)
                }
                for (pin in visiblePins) {
                    val place = placesByName[pin.placeName]
                    // 地点 = 圆章圆 + 名字条矩形（名字条随避让偏移；标签在该 LOD 下不画就不挂矩形）。
                    val labelCenter = labelOffsets[pin.placeName] ?: WX_MAP_LABEL_DEFAULT_CENTER
                    val labelShown = place != null &&
                        wxMapLodShowsLabel(lod, place.type, place.size)
                    val labelHalfW = with(density) { (wxMapLabelWidthDp(place?.displayName.orEmpty()) / 2f + 2f).dp.toPx() }
                    val labelHalfH = with(density) { (WX_MAP_LABEL_HEIGHT_DP / 2f + 2f).dp.toPx() }
                    val (lox, loy) = ringOffset(labelCenter)
                    add(
                        WxMapHitTarget(
                            wxMapHitKey("place", pin.placeName),
                            pin.x * w,
                            pin.y * h,
                            radiusPx = placeIconR,
                            halfWidthPx = if (labelShown) labelHalfW else 0f,
                            halfHeightPx = if (labelShown) labelHalfH else 0f,
                            rectOffsetX = if (labelShown) lox else 0f,
                            rectOffsetY = if (labelShown) loy else 0f,
                        ),
                    )
                    // 2026-12-26：九期的「街区本体也可点」大圈已删——它按 d/r 抢走头像 / 气泡点击，
                    // 恢复「只有图钉图标可点」的老行为（用户拍板）。
                    val here = wxMapPeopleAtPlace(people, pin.placeName)
                    if (lod == WX_MAP_LOD_FULL) {
                        // 插入顺序 = 绘制顺序（末尾画在最上层，pick 的 z 序判定依赖它）：
                        // WxMapPin 里画圆章 → 名字条 → 未读回复气泡 → 头像环 → 「+N」。
                        // 未读回复气泡的命中**矩形**（2026-12-26）：宽 = 实测宽度 + 2dp 手指余量、
                        // 高 = 气泡高 + 2dp。只算框内——不再用圆，免得把手伸到头像环 / 图钉上抢点击；
                        // 它画在头像下面，所以排在头像前面。
                        val centers = replyBubbleCenters[pin.placeName].orEmpty()
                        for ((personKey, center) in centers) {
                            val text = replyPreviews[personKey] ?: continue
                            val halfW = with(density) { (bubbleW(text) / 2f + 2f).dp.toPx() }
                            val halfH = with(density) { (WX_MAP_BUBBLE_HEIGHT_DP / 2f + 2f).dp.toPx() }
                            val (ox, oy) = ringOffset(center)
                            add(
                                WxMapHitTarget(
                                    wxMapHitKey("reply", personKey),
                                    pin.x * w + ox,
                                    pin.y * h + oy,
                                    radiusPx = 0f,
                                    halfWidthPx = halfW,
                                    halfHeightPx = halfH,
                                ),
                            )
                        }
                        for ((i, person) in here.take(ringMax).withIndex()) {
                            val (ox, oy) = ringOffset(wxMapAvatarRingCenterDp(i, ringScale))
                            add(
                                WxMapHitTarget(
                                    wxMapHitKey("person", person.key),
                                    pin.x * w + ox,
                                    pin.y * h + oy,
                                    personR,
                                ),
                            )
                        }
                        // 人比槽位多：「+N」气泡等同点地点（打开地点卡片看全都在场的人）。
                        if (here.size > ringMax) {
                            val (ox, oy) = ringOffset(wxMapAvatarRingCenterDp(ringMax, ringScale))
                            add(WxMapHitTarget(wxMapHitKey("place", pin.placeName), pin.x * w + ox, pin.y * h + oy, moreBubbleR))
                        }
                    } else if (lod == WX_MAP_LOD_MAJOR && here.isNotEmpty()) {
                        // 中档头像折成「+N」气泡（槽位 0），点它等同点地点。
                        val (ox, oy) = ringOffset(wxMapAvatarRingCenterDp(0))
                        add(WxMapHitTarget(wxMapHitKey("place", pin.placeName), pin.x * w + ox, pin.y * h + oy, moreBubbleR))
                    }
                }
                // 「我」的头像在所属图钉左下角：命中圆心与渲染几何同源（wxMapMeCenterDp）。
                if (mePlaceName.isNotBlank()) {
                    layout.places.firstOrNull { it.placeName == mePlaceName }?.let { pin ->
                        val (ox, oy) = ringOffset(wxMapMeCenterDp())
                        val meR = with(density) { (WX_MAP_ME_AVATAR_DP / 2f).dp.toPx() }
                        add(
                            WxMapHitTarget(
                                wxMapHitKey("me", "me"),
                                pin.x * w + ox,
                                pin.y * h + oy,
                                meR,
                            ),
                        )
                    }
                }
                val topBarPx = with(density) { WX_MAP_TOP_BAR_DP.dp.toPx() }
                for (anchor in layout.fogAnchors) {
                    val size = fogPillSizesSnapshot[anchor.region]
                    val anchorX = anchor.cx * w
                    val anchorY = anchor.cy * h
                    val clampedX = wxMapFogPillCenterPx(anchorX, w, size?.width?.toFloat() ?: 0f)
                    val clampedY = wxMapFogPillCenterPx(anchorY, h, size?.height?.toFloat() ?: 0f, topBarPx)
                    // 药丸层整体反向缩放：内容坐标里的中心 = 锚点 + （钳位偏移 × invScale，量化档位）。
                    val cx = anchorX + (clampedX - anchorX) * qInvScale
                    val cy = anchorY + (clampedY - anchorY) * qInvScale
                    // 雾团 = 药丸画出来的矩形（尺寸实测后才有；还没量到就退一个 13dp 的圆）。
                    val pillHalfW = (size?.width ?: 0) / 2f
                    val pillHalfH = (size?.height ?: 0) / 2f
                    add(
                        WxMapHitTarget(
                            wxMapHitKey("fog", anchor.region),
                            cx,
                            cy,
                            radiusPx = if (pillHalfW <= 0f || pillHalfH <= 0f) with(density) { 13f.dp.toPx() } else 0f,
                            halfWidthPx = pillHalfW,
                            halfHeightPx = pillHalfH,
                        ),
                    )
                    // 「我」在远方：药丸里那颗小头像也要能点开「我」卡片（十期补漏：此前没挂命中目标）。
                    // 圆心与渲染同源：药丸钳位中心 + invScale 收进的「右内边距 + 小头像半径」。
                    // 画在药丸 Row 里、先于区域头像环 → 插入顺序也排在区域头像前面（z 序判定依赖）。
                    if (mePlaceName.isBlank() && map.myFogRegion == anchor.region && lod == WX_MAP_LOD_FULL) {
                        val meR = with(density) { (18f / 2f).dp.toPx() }
                        val pillW = fogPillSizesSnapshot[anchor.region]?.width?.toFloat() ?: 0f
                        val inset = with(density) { (10f + 18f / 2f).dp.toPx() }
                        add(
                            WxMapHitTarget(
                                wxMapHitKey("me", "me"),
                                cx + (pillW / 2f - inset) * qInvScale,
                                cy,
                                meR,
                            ),
                        )
                    }
                    if (lod == WX_MAP_LOD_FULL) {
                        val inRegion = wxMapPeopleInRegion(people, anchor.region)
                        for ((i, person) in inRegion.take(ringMax).withIndex()) {
                            val (ox, oy) = ringOffset(wxMapAvatarRingCenterDp(i, ringScale))
                            add(
                                WxMapHitTarget(
                                    wxMapHitKey("person", person.key),
                                    cx + ox,
                                    cy + oy,
                                    personR,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    // 点击回调必须读**当前**的命中表 / 人物表 / 地名表（2026-12-27 实炸修复）：
    // pointerInput(Unit) 只在首次组合启动一次、之后不重启，闭包会一直捕获**最初那份**列表——
    // 放大后 targets 早就按新 qInvScale / ringScale 重建了，点击却还拿 1.3× 的旧几何去比：
    // 实机星河雅苑公寓最大缩放点最上面的男性头像，旧几何里那个点落在温楚楚（当时 -90° 槽）
    // 的探针范围，于是打开了根本不与男性重叠的女性资料。place 图钉的命中位置与缩放无关，
    // 所以只有人物头像（和名字条 / 气泡这些按 invScale 收进内容坐标的）点错。
    val targetsNow by rememberUpdatedState(targets)
    val peopleNow by rememberUpdatedState(people)
    val placesByNameNow by rememberUpdatedState(placesByName)

    Box(
        modifier
            .fillMaxSize()
            .onSizeChanged { canvasPx = IntOffset(it.width, it.height) }
            .clipToBounds()
            .pointerInput(Unit) {
                // 拖动 / 捏合（V8 §4B.3 手写变换手势，与 Compose detectTransformGestures 同构，
                // 唯一区别是循环结束多一次硬夹位 + 回弹动画）。过 touchSlop 才 consume，
                // 不然另一个 pointerInput 里的 detectTapGestures 收不到单击。
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    // 手指真正按下才停掉正在滑行的惯性（点图钉 / 按住地图都算接管视口，2026-12-27）。
                    // 取消必须放在 awaitFirstDown 之后：awaitEachGesture 是循环，每次手势结束都会
                    // 立刻重进块体——放在前面等于「松手瞬间就把刚起的惯性 cancel 掉」，滑行永远
                    // 跑不起来（02:27 实炸根因：日志里起滑后 1ms 就出现下一轮手势开头的取消）。
                    flingJob.value?.cancel()
                    flingJob.value = null
                    // 松手速度（2026-12-27 惯性滑动）：只跟单指轨迹，双指捏合不喂点。
                    val tracker = VelocityTracker()
                    var pastSlop = false
                    var zoom = 1f
                    var pan = Offset.Zero
                    val touchSlop = viewConfiguration.touchSlop
                    do {
                        val event = awaitPointerEvent()
                        val canceled = event.changes.any { it.isConsumed }
                        if (!canceled) {
                            if (event.changes.size == 1) {
                                val change = event.changes[0]
                                tracker.addPosition(change.uptimeMillis, change.position)
                            }
                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()
                            if (!pastSlop) {
                                zoom *= zoomChange
                                pan += panChange
                                val centroid = event.calculateCentroid(useCurrent = false)
                                val biggest = maxOf(size.width, size.height).toFloat().coerceAtLeast(1f)
                                val zoomMotion = kotlin.math.abs(1f - zoom) * biggest
                                val panMotion = pan.getDistance()
                                if (zoomMotion > touchSlop || panMotion > touchSlop) pastSlop = true
                            }
                            if (pastSlop) {
                                val isMultiTouch = event.changes.size > 1
                                val centroid = event.calculateCentroid(useCurrent = false)
                                val effectiveZoom = zoomChange.takeIf { isMultiTouch } ?: 1f
                                if (effectiveZoom != 1f || panChange != Offset.Zero) {
                                    view = wxMapApplyGesture(
                                        view,
                                        centroid.x,
                                        centroid.y,
                                        effectiveZoom,
                                        panChange.x,
                                        panChange.y,
                                        width = canvasPx.x.toFloat(),
                                        height = canvasPx.y.toFloat(),
                                        maxOver = WX_MAP_OVERSHOOT_MAX_DP * density.density,
                                    )
                                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                                }
                            }
                        }
                    } while (!canceled && event.changes.any { it.pressed })
                    // 手势结束：速度够 → 惯性滑行（指数衰减 + 撞边界停 + 回弹）；
                    // 不够 → 只做硬夹位 + 320ms 动画回弹（和雾团箭头的动画一个写法）。
                    val w = canvasPx.x.toFloat()
                    val h = canvasPx.y.toFloat()
                    if (w > 0f && h > 0f) {
                        val pxPerDp = density.density
                        val velocity = tracker.calculateVelocity()
                        val maxOver = WX_MAP_OVERSHOOT_MAX_DP * pxPerDp
                        if (hypot(velocity.x, velocity.y) >= WX_MAP_FLING_MIN_VELOCITY_DP * pxPerDp) {
                            // 先把越界余量夹回世界再起滑，起点干净。
                            val start = wxMapClampToPanBounds(view, w, h)
                            view = start
                            flingJob.value = scope.launch {
                                var vx = velocity.x
                                var vy = velocity.y
                                var v = start
                                var last = 0L
                                val stopVel = WX_MAP_FLING_STOP_VELOCITY_DP * pxPerDp
                                while (true) {
                                    val now = withFrameNanos { it }
                                    if (last == 0L) {
                                        last = now
                                        continue
                                    }
                                    val dt = ((now - last) / 1e9f).coerceIn(0f, WX_MAP_FLING_MAX_DT)
                                    last = now
                                    val (next, nextV) = wxMapFlingStep(v, vx, vy, dt, w, h, maxOver)
                                    v = next
                                    vx = nextV.first
                                    vy = nextV.second
                                    view = v
                                    if (hypot(vx, vy) < stopVel) break
                                }
                                // 收滑：硬夹位 + 回弹，与拖动结束同一套。
                                val target = wxMapClampToPanBounds(v, w, h)
                                if (target != v) {
                                    animate(0f, 1f, animationSpec = tween(320, easing = FastOutSlowInEasing)) { t, _ ->
                                        view = wxMapLerpView(v, target, t)
                                    }
                                }
                            }
                        } else {
                            val from = view
                            val target = wxMapClampToPanBounds(from, w, h)
                            if (target != from) {
                                scope.launch {
                                    animate(0f, 1f, animationSpec = tween(320, easing = FastOutSlowInEasing)) { t, _ ->
                                        view = wxMapLerpView(from, target, t)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { pos ->
                        val w = canvasPx.x.toFloat()
                        val h = canvasPx.y.toFloat()
                        val hit = if (w > 0f && h > 0f) wxMapPickTarget(pos.x, pos.y, w, h, view, targetsNow, hitProbePx) else null
                        if (hit == null) {
                            onBlankTap()
                            return@detectTapGestures
                        }
                        when (wxMapHitKind(hit.key)) {
                            "place" -> placesByNameNow[wxMapHitId(hit.key)]?.let(onPlaceTap) ?: onBlankTap()
                            "fog" -> onFogTap(wxMapHitId(hit.key))
                            "person" -> peopleNow.firstOrNull { it.key == wxMapHitId(hit.key) }?.let(onPersonTap)
                                ?: onBlankTap()
                            // 点未读回复气泡：直接进打招呼会话（V8 §0.8）。
                            "reply" -> peopleNow.firstOrNull { it.key == wxMapHitId(hit.key) }?.let(onReplyTap)
                                ?: onBlankTap()
                            "me" -> onMeTap()
                            else -> onBlankTap()
                        }
                    },
                    onDoubleTap = { pos ->
                        // 双击接管视口：先停掉惯性滑行。
                        flingJob.value?.cancel()
                        flingJob.value = null
                        view = wxMapApplyGesture(view, pos.x, pos.y, 1.6f, 0f, 0f)
                        // 贴边双击会把镜头推出世界，硬夹回边界（V8 §4B.3）。
                        val w = canvasPx.x.toFloat()
                        val h = canvasPx.y.toFloat()
                        if (w > 0f && h > 0f) view = wxMapClampToPanBounds(view, w, h)
                    },
                )
            },
    ) {
        // 底图画布挪到变换层之外（V8 §4B.4）：自己在 draw 里套视口变换，内容无限延伸——
        // 世界外也是纸面 + 郊区 + 雾，拖到头不再露出空白。
        Canvas(Modifier.fillMaxSize()) {
            drawCityBaseMap(layout, base, cityColors, view, dimmedPlaces, textMeasurer, theme = map.theme)
        }
        // 变换层：片区名 + 图钉三层 + 雾团，全部随捏合缩放平移（左上原点，数学与命中检测一致）。
        // graphicsLayer 用 lambda 形式（2026-12-27 性能）：视口变化只在 layer 阶段生效，
        // 不为平移触发整棵子树重组。
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = view.scale
                    scaleY = view.scale
                    translationX = view.offsetX
                    translationY = view.offsetY
                    transformOrigin = TransformOrigin(0f, 0f)
                },
        ) {
            // 片区名（AI 给了才画；位置按避让结果落点）。淡淡的水印感，不再压一层白药丸。
            layout.districts.forEach { d ->
                val c = districtCenters[d.name] ?: return@forEach
                WxMapDistrictLabel(
                    text = d.name,
                    base = base,
                    modifier = Modifier.graphicsLayer {
                        translationX = c.x.dp.toPx() - size.width / 2f
                        translationY = c.y.dp.toPx() - size.height / 2f
                        // 反向缩放（V7 §5.3）：片区块放大、区名保持正常大小（绕自身中心，位置不变）。
                        scaleX = invScale
                        scaleY = invScale
                    },
                )
            }
            // 地点图钉（含人物头像堆）；按顶部筛选只画命中的类型。
            visiblePins.forEach { pin ->
                val place = placesByName[pin.placeName] ?: return@forEach
                WxMapPin(
                    place = place,
                    people = wxMapPeopleAtPlace(people, pin.placeName),
                    mc = mc,
                    base = base,
                    invScale = invScale,
                    lod = lod,
                    meHere = pin.placeName == mePlaceName,
                    // 「我的家」黄色小房子角标（V6 §2.2）：placeName ∈ myHomes。
                    isHome = pin.placeName in map.myHomes,
                    // 定位光圈（2026-12-28）：图章按地点名、头像按人物 key 命中。
                    highlight = highlightKey != null && focusTarget?.placeName == pin.placeName,
                    highlightFrac = highlightFrac,
                    highlightPersonKey = if (highlightKey != null) focusTarget?.personKey else null,
                    animatedMoodKeys = animatedMoodKeys,
                    unreadKeys = unreadKeys,
                    newKeys = newKeys,
                    replyKeys = replyKeys,
                    labelCenter = labelOffsets[pin.placeName] ?: WX_MAP_LABEL_DEFAULT_CENTER,
                    bubbleWidth = ::bubbleW,
                    replyBubbles = run {
                        val here = wxMapPeopleAtPlace(people, pin.placeName)
                        replyBubbleCenters[pin.placeName].orEmpty().toList().mapIndexed { row, (personKey, center) ->
                            val text = replyPreviews[personKey] ?: return@mapIndexed null
                            // 尾巴只给第 0 行（最靠近头像的那条），指向这个人头像环槽位的中心。
                            val slot = here.indexOfFirst { it.key == personKey }
                            val target =
                                if (row == 0 && slot in 0 until ringMax) {
                                    wxMapAvatarRingCenterDp(slot, ringScale)
                                } else {
                                    null
                                }
                            WxMapReplyBubbleSpec(text, center, target) as WxMapReplyBubbleSpec?
                        }.filterNotNull()
                    },
                    modifier = Modifier.offset {
                        IntOffset((pin.x * canvasPx.x).roundToInt(), (pin.y * canvasPx.y).roundToInt())
                    },
                )
            }
            // 「我」标记：本地地点图上是头像 + 「我」名牌；在远方时贴雾团（药丸里画小头像）。
            if (mePlaceName.isNotBlank()) {
                layout.places.firstOrNull { it.placeName == mePlaceName }?.let { pin ->
                    WxMapMeMarker(
                        me = me,
                        characterId = meCharacterId,
                        mc = mc,
                        invScale = invScale,
                        modifier = Modifier.offset {
                            IntOffset((pin.x * canvasPx.x).roundToInt(), (pin.y * canvasPx.y).roundToInt())
                        },
                    )
                }
            }
            // 雾团药丸（一远方区域一团：☁ + 区域名 + 该区域的人）；锚点贴边时整颗向内钳住。
            layout.fogAnchors.forEach { anchor ->
                WxMapFogPill(
                    region = anchor.region,
                    people = wxMapPeopleInRegion(people, anchor.region),
                    meHere = mePlaceName.isBlank() && map.myFogRegion == anchor.region,
                    me = me,
                    characterId = meCharacterId,
                    mc = mc,
                    base = base,
                    invScale = invScale,
                    lod = lod,
                    anchorNormX = anchor.cx,
                    anchorNormY = anchor.cy,
                    canvasWidthPx = canvasPx.x.toFloat(),
                    canvasHeightPx = canvasPx.y.toFloat(),
                    animatedMoodKeys = animatedMoodKeys,
                    unreadKeys = unreadKeys,
                    newKeys = newKeys,
                    replyKeys = replyKeys,
                    highlightPersonKey = if (highlightKey != null) focusTarget?.personKey else null,
                    highlightFrac = highlightFrac,
                    onSize = { fogPillSizes[anchor.region] = it },
                    modifier = Modifier.offset {
                        IntOffset((anchor.cx * canvasPx.x).roundToInt(), (anchor.cy * canvasPx.y).roundToInt())
                    },
                )
            }
        }

        // 右下悬浮钮：回到我的位置（把「我」的图钉居中到默认比例；不在变换层里，不跟着缩放跑）。
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp)
                .size(44.dp)
                .background(Wx.bg2, CircleShape)
                .border(1.dp, Wx.line, CircleShape)
                .pointerInput(mePlaceName, layout.places) {
                    detectTapGestures {
                        val pin = layout.places.firstOrNull { it.placeName == mePlaceName }
                        view = if (pin != null && canvasPx.x > 0 && canvasPx.y > 0) {
                            wxMapViewCenteredOn(
                                pin.x, pin.y, canvasPx.x.toFloat(), canvasPx.y.toFloat(), WX_MAP_DEFAULT_SCALE,
                            )
                        } else {
                            // 「我」不在图上：回世界居中（与首次进入同一口径，V8 §4B.1）。
                            wxMapViewCenteredOn(0.5f, 0.5f, canvasPx.x.toFloat(), canvasPx.y.toFloat(), WX_MAP_DEFAULT_SCALE)
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            WxIcon(WxIcNearby, contentDescription = stringResource(R.string.wx_map_recenter), tint = Wx.fg1, modifier = Modifier.size(20.dp))
        }
        // 顶部类型筛选 chips：全部 / 有人 N / 筛选 / 家（V6 §2.3，myHomes 非空时才有）/ 各类型（横滑）。
        // 有附近的人时也要显示（否则「筛选」入口没地方放，2026-12-28）。
        if (filterTypes.size > 1 || typeFilter != null || peopleOnly || map.myHomes.isNotEmpty() ||
            nearbyFilterCounts.values.any { it > 0 } ||
            nearbyFilterCategory != NEARBY_CAT_ALL || nearbyFilterTag.isNotBlank()
        ) {
            // 下拉展开时盖一层透明点击区：点地图空白 = 收起（下拉是非聚焦弹层，
            // y 序在 chips / 下拉之下，按钮自己的点击不受影响）。
            if (filterPanelOpen) {
                Box(
                    Modifier
                        .matchParentSize()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { filterPanelOpen = false },
                )
            }
            // 淡底板（V8 §3.5b）：胶囊行压在底图上，地名不再从胶囊后面透出来；
            // 用地图纸面色（不是 Wx.bg0），让胶囊带和底图是一张纸。
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .fillMaxWidth()
                    .height(64.dp)
                    .background(
                        Brush.verticalGradient(
                            0f to base.paper.copy(alpha = 0.92f),
                            1f to base.paper.copy(alpha = 0f),
                        ),
                    ),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                WxMapTypeChip(
                    label = stringResource(R.string.wx_map_filter_all),
                    icon = null,
                    tint = Wx.brand,
                    selected = typeFilter == null && !peopleOnly && !homeOnly &&
                        nearbyFilterCategory == NEARBY_CAT_ALL && nearbyFilterTag.isBlank(),
                    onClick = {
                        // 2026-12-28：「全部」= 清空所有筛选（含附近的人分类 / 标签），
                        // 「筛选」chip 同时回到未选中，下拉收起。
                        typeFilter = null
                        peopleOnly = false
                        homeOnly = false
                        filterPanelOpen = false
                        if (nearbyFilterCategory != NEARBY_CAT_ALL || nearbyFilterTag.isNotBlank()) {
                            onNearbyFilterChange(NEARBY_CAT_ALL, "")
                        }
                    },
                )
                WxMapTypeChip(
                    label = stringResource(R.string.wx_map_filter_people_count, people.size),
                    icon = WxIcContacts,
                    tint = Wx.brand,
                    selected = peopleOnly,
                    onClick = {
                        filterPanelOpen = false
                        peopleOnly = !peopleOnly
                        if (peopleOnly) {
                            typeFilter = null
                            homeOnly = false
                        }
                    },
                )
                // 「筛选」chip（2026-12-28）：下拉选附近的人分类 / 标签；已有筛选时再点一次 =
                // 退出筛选（清空分类与标签并收起下拉），未筛选时点开 / 收起下拉。
                Box {
                    WxMapTypeChip(
                        label = stringResource(R.string.wx_map_filter_chip),
                        icon = null,
                        tint = Wx.brand,
                        selected = nearbyFilterCategory != NEARBY_CAT_ALL || nearbyFilterTag.isNotBlank(),
                        onClick = {
                            val hasFilter = nearbyFilterCategory != NEARBY_CAT_ALL || nearbyFilterTag.isNotBlank()
                            if (hasFilter) {
                                filterPanelOpen = false
                                onNearbyFilterChange(NEARBY_CAT_ALL, "")
                            } else {
                                filterPanelOpen = !filterPanelOpen
                            }
                        },
                    )
                    WxMapNearbyFilterMenu(
                        expanded = filterPanelOpen,
                        onDismissRequest = { filterPanelOpen = false },
                        counts = nearbyFilterCounts,
                        tags = nearbyFilterTags,
                        category = nearbyFilterCategory,
                        tag = nearbyFilterTag,
                        paper = base.paper,
                        onSelect = onNearbyFilterChange,
                    )
                }
                // 「家」chip（V6 §2.3）：只看我的家，黄色小房子。
                if (map.myHomes.isNotEmpty()) {
                    WxMapTypeChip(
                        label = stringResource(R.string.wx_map_filter_home),
                        icon = wxMapTypeIcon("house"),
                        tint = mc.pinHomeMark,
                        selected = homeOnly,
                        onClick = {
                            filterPanelOpen = false
                            homeOnly = !homeOnly
                            if (homeOnly) {
                                typeFilter = null
                                peopleOnly = false
                            }
                        },
                    )
                }
                for (type in filterTypes) {
                    WxMapTypeChip(
                        label = stringResource(wxMapTypeLabelRes(type)),
                        icon = wxMapTypeIcon(type),
                        tint = wxMapPinColor(type, mc),
                        selected = typeFilter == type,
                        onClick = {
                            filterPanelOpen = false
                            typeFilter = if (typeFilter == type) null else type
                            peopleOnly = false
                            homeOnly = false
                        },
                    )
                }
            }
        }
        if (layout.corrected || layout.wholeFallback) {
            // 横幅是提示不是常驻装饰：4 秒后自动收起（2026-12-25 之前它跟着 layout 的派生布尔常驻）。
            // key 带上地点序列与兜底类型：换了地图 / 从局部修正变整图兜底会再提示一次。
            val bannerKey = "${layout.wholeFallback}|${layout.places.joinToString(",") { it.placeName }}"
            var bannerVisible by remember(bannerKey) { mutableStateOf(true) }
            LaunchedEffect(bannerKey) {
                delay(4000)
                bannerVisible = false
            }
            if (bannerVisible) {
                WxFloatingLabel(
                    text = stringResource(if (layout.wholeFallback) R.string.wx_map_fallback_whole else R.string.wx_map_fallback_fixed),
                    bg = base.labelBg,
                    fg = base.labelFg,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(12.dp),
                )
            }
        }
        // 左下比例尺（V7 §5.8）：一条定长刻度线 + 数字，放在心情图例上方。
        if (canvasPx.x > 0 && canvasPx.y > 0) {
            WxMapScaleBarView(
                metersPerUnit = WxMapScale.metersPerUnit(map.scale),
                widthPx = canvasPx.x.toFloat(),
                // 量化档位（2026-12-27 性能）：比例尺只在缩放跨过 1/8 档时重算，拖动不碰它。
                viewScale = qScale,
                ancient = WxMapTheme.isAncient(map.theme),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 12.dp, bottom = 50.dp),
            )
        }
        // 屏幕边缘远方箭头（V7 §5.7）：屏幕外的远方区域在安全区边框上给方向指示，点一下镜头飞过去。
        if (canvasPx.x > 0 && canvasPx.y > 0) {
            val w = canvasPx.x.toFloat()
            val h = canvasPx.y.toFloat()
            val pxPerDp = density.density
            val safePx = WxMapLabelRect(
                left = 10f * pxPerDp,
                top = WX_MAP_TOP_BAR_DP * pxPerDp,
                right = w - 10f * pxPerDp,
                bottom = h - WX_MAP_BOTTOM_SAFE_DP * pxPerDp,
            )
            val arrows = wxMapEdgeArrows(
                fogs = layout.fogAnchors.map { anchor ->
                    anchor.region to wxMapNormToPx(anchor.cx, anchor.cy, w, h, view)
                },
                width = w,
                height = h,
                safe = safePx,
                minSpacingPx = with(density) { 110.dp.toPx() },
            )
            for (arrow in arrows) {
                WxMapEdgeArrowView(
                    arrow = arrow,
                    base = base,
                    onClick = {
                        layout.fogAnchors.firstOrNull { it.region == arrow.region }?.let { anchor ->
                            val from = view
                            val to = wxMapViewCenteredOn(anchor.cx, anchor.cy, w, h, WX_MAP_DEFAULT_SCALE)
                            scope.launch {
                                animate(0f, 1f, animationSpec = tween(320, easing = FastOutSlowInEasing)) { t, _ ->
                                    view = WxMapViewState(
                                        scale = from.scale + (to.scale - from.scale) * t,
                                        offsetX = from.offsetX + (to.offsetX - from.offsetX) * t,
                                        offsetY = from.offsetY + (to.offsetY - from.offsetY) * t,
                                    )
                                }
                            }
                        }
                    },
                )
            }
        }
        // 底部心情图例：圈圈颜色 ↔ 心情档次（左下角；与右下回位按钮错开）。
        WxMapMoodLegend(
            mc = mc,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = 12.dp, bottom = 14.dp),
        )
    }
}

/**
 * 屏幕边缘远方箭头（V7 §5.7）：贴着安全区边框放一个三角箭头（指向区域方向）+ 区域名小药丸。
 * 屏幕固定件——不随缩放变大；点击由调用方做视口动画。
 */
@Composable
private fun WxMapEdgeArrowView(
    arrow: WxMapEdgeArrow,
    base: WxMapBaseColors,
    onClick: () -> Unit,
) {
    Box(Modifier.offset { IntOffset(arrow.x.roundToInt(), arrow.y.roundToInt()) }) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .graphicsLayer {
                    // 药丸贴着边框往里放（向外只留箭头尖端那一点点）。
                    translationX = -size.width / 2f - arrow.dirX * size.width * 0.5f
                    translationY = -size.height / 2f - arrow.dirY * size.height * 0.5f
                }
                .clip(RoundedCornerShape(12.dp))
                .background(base.labelBg)
                .border(1.dp, base.blockLine, RoundedCornerShape(12.dp))
                .clickable(onClick = onClick)
                .padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            Canvas(Modifier.size(10.dp)) {
                val cx = size.width / 2f
                val cy = size.height / 2f
                val r = size.minDimension / 2f
                val px = -arrow.dirY
                val py = arrow.dirX
                val path = Path().apply {
                    moveTo(cx + arrow.dirX * r, cy + arrow.dirY * r)
                    lineTo(cx - arrow.dirX * r * 0.4f + px * r * 0.8f, cy - arrow.dirY * r * 0.4f + py * r * 0.8f)
                    lineTo(cx - arrow.dirX * r * 0.4f - px * r * 0.8f, cy - arrow.dirY * r * 0.4f - py * r * 0.8f)
                    close()
                }
                drawPath(path, base.labelFg)
            }
            Text(
                arrow.region,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = base.labelFg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
    }
}

/** 左下比例尺（V7 §5.8）：一条 60~120dp 的刻度线 + 距离数字（现代 m/km，古代里）。 */
@Composable
private fun WxMapScaleBarView(
    metersPerUnit: Float,
    widthPx: Float,
    viewScale: Float,
    ancient: Boolean,
    modifier: Modifier = Modifier,
) {
    val pxPerDp = LocalDensity.current.density
    val bar = wxMapScaleBar(metersPerUnit, widthPx, viewScale, pxPerDp, ancient)
    val label = if (ancient) {
        stringResource(R.string.wx_map_unit_li, wxMapFormatAmount(bar.meters / 500f))
    } else if (bar.meters >= 1000) {
        stringResource(R.string.wx_map_unit_km, wxMapFormatAmount(bar.meters / 1000f))
    } else {
        stringResource(R.string.wx_map_unit_m, bar.meters)
    }
    // DrawScope 里不能取 Composable 色，先 hoist。
    val tickColor = Wx.fg1
    Row(
        verticalAlignment = Alignment.CenterVertically,
        // V8 §3.5c 减重：白卡片底和描边去掉，只留一条细线 + 数字。
        modifier = modifier.padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Canvas(Modifier.size(bar.lengthDp.dp, 6.dp)) {
            val y = size.height / 2f
            drawLine(tickColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1.5.dp.toPx(), cap = StrokeCap.Round)
            // 两端小竖线，像地图比例尺的刻度。
            val tick = 2.5.dp.toPx()
            drawLine(tickColor, Offset(0f, y - tick), Offset(0f, y + tick), strokeWidth = 1.5.dp.toPx())
            drawLine(tickColor, Offset(size.width, y - tick), Offset(size.width, y + tick), strokeWidth = 1.5.dp.toPx())
        }
        Text(
            label,
            fontSize = 10.sp,
            color = Wx.fg1,
            maxLines = 1,
            modifier = Modifier.padding(start = 5.dp),
        )
    }
}

// ----------------------------------------------------------------------
// 画布内的自绘小件
// ----------------------------------------------------------------------

/** 多边形质心（点列平均即可，片区名标签用）。 */
internal fun wxMapPolygonCentroid(points: List<WxPoint>): Offset {
    if (points.isEmpty()) return Offset.Zero
    var sx = 0f
    var sy = 0f
    for (p in points) {
        sx += p.x
        sy += p.y
    }
    return Offset(sx / points.size, sy / points.size)
}

/** 头像直径（dp）：命中中心与渲染几何必须共用这一份。 */
internal const val WX_MAP_AVATAR_SIZE_DP = 24f

/** 「+N」气泡直径（dp）：比头像小一号，与头像同环。 */
internal const val WX_MAP_AVATAR_MORE_SIZE_DP = 20f

/** 头像环半径（dp，V7 §5.5：围着地图钉摆、集中在上半圈，避免压住下方地名；V8 §3.6 加大到不压图钉）。 */
internal const val WX_MAP_AVATAR_RING_RADIUS_DP = 22f

/** 环形头像在**默认比例**下最多直接摆几个（≥4 人只摆前 3 个 + 「+N」气泡）。 */
internal const val WX_MAP_AVATAR_RING_MAX = 3

/**
 * 当前缩放下头像环最多直接摆几个头像（十期）：放大地图后头像层反向缩放腾出的空间
 * 换成更多槽位——≥1.5× 摆 5 个、≥2.2× 摆 7 个，「+N」只在人真的多到摆不下时才出现。
 */
internal fun wxMapAvatarRingMax(scale: Float): Int = when {
    scale >= WX_MAP_AVATAR_RING_SCALE_HIGH -> 7
    scale >= WX_MAP_AVATAR_RING_SCALE_MID -> 5
    else -> WX_MAP_AVATAR_RING_MAX
}

/** 槽位分档的缩放门槛。 */
internal const val WX_MAP_AVATAR_RING_SCALE_MID = 1.5f
internal const val WX_MAP_AVATAR_RING_SCALE_HIGH = 2.2f

/**
 * 头像环几何用的代表缩放（2026-12-27 性能）：槽数 / 环半径只在跨过 1.5 / 2.2 门槛时变，
 * 渲染、命中、避让统一读这个值——拖动 / 捏合中的连续微调不再逐帧重排头像环
 * （`wxMapAvatarRingMax(1f)` 就是默认档 3 槽，与「< 1.5」分支等价）。
 */
internal fun wxMapRingScale(scale: Float): Float = when {
    scale >= WX_MAP_AVATAR_RING_SCALE_HIGH -> WX_MAP_AVATAR_RING_SCALE_HIGH
    scale >= WX_MAP_AVATAR_RING_SCALE_MID -> WX_MAP_AVATAR_RING_SCALE_MID
    else -> 1f
}

/** 当前缩放下头像环的半径（dp）：槽位多时环跟着放大，头像不叠罗汉。 */
internal fun wxMapAvatarRingRadiusDp(scale: Float): Float = when (wxMapAvatarRingMax(scale)) {
    7 -> 38f
    5 -> 30f
    else -> WX_MAP_AVATAR_RING_RADIUS_DP
}

/**
 * 第 [index] 个头像**中心**相对锚点（图钉 / 雾团锚点）的偏移（dp）。
 * 头像槽在上半圈从 -150° 到 -30° 均匀铺开（3 槽时即 -150/-90/-30，与历史布局一致）；
 * index ≥ 槽位上限 = 「+N」气泡槽（右下半圈 30°）。
 * 渲染、命中、标签避让三处共用这一份几何（改一处必须同步三处）。
 */
internal fun wxMapAvatarRingCenterDp(index: Int, scale: Float = WX_MAP_DEFAULT_SCALE): Offset {
    val slots = wxMapAvatarRingMax(scale)
    val radius = wxMapAvatarRingRadiusDp(scale)
    val degrees = if (index in 0 until slots && slots > 1) {
        -150f + 120f * index / (slots - 1)
    } else {
        30f
    }
    val rad = Math.toRadians(degrees.toDouble())
    return Offset(
        (radius * kotlin.math.cos(rad)).toFloat(),
        (radius * kotlin.math.sin(rad)).toFloat(),
    )
}

/** 实际要摆的槽位数：人数没超上限各占一环；超了用上限个头像 + 1 个「+N」气泡。 */
internal fun wxMapAvatarSlotCount(people: Int, scale: Float = WX_MAP_DEFAULT_SCALE): Int =
    if (people > wxMapAvatarRingMax(scale)) wxMapAvatarRingMax(scale) + 1 else people

// ----------------------------------------------------------------------
// 未读回复的漫画对话框（V8 §4A）：预览 / 几何（纯函数，JVM 可测）
// ----------------------------------------------------------------------

/** 气泡最多显示的字数（按字符数，超出截断加「…」；2026-12-26 用户要求 18 → 10，气泡别再拉太长）。 */
internal const val WX_MAP_REPLY_PREVIEW_CHARS = 10

/** 一句话预览：换行/连续空白压成单空格，超过 [WX_MAP_REPLY_PREVIEW_CHARS] 个字符截断加「…」；空白返回 ""。 */
internal fun wxMapReplyPreview(raw: String): String {
    val collapsed = raw.trim().replace(Regex("\\s+"), " ")
    if (collapsed.isEmpty()) return ""
    return if (collapsed.length <= WX_MAP_REPLY_PREVIEW_CHARS) {
        collapsed
    } else {
        collapsed.take(WX_MAP_REPLY_PREVIEW_CHARS) + "…"
    }
}

/**
 * 每个有未读的附近的人 → 气泡文本。key = wxMapNearbyPersonKey(personId)（与 replyKeys 同口径）。
 * 只收 !knockSeen 或 unreadOf(personId) > 0 的会话——和页面 replyKeys 的条件完全一致。
 * 优先级：① 未读范围里对方发的最后一条文字消息（read = readMessageCount，-1 视为全部已读）；
 * ② 没有就取未看敲门（!knockSeen）的 knockReason；③ 都没有 → 不出现在结果里。
 */
internal fun wxMapReplyPreviews(views: List<WxGreetingChat>, unreadOf: (String) -> Int): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    for (chat in views) {
        val unread = unreadOf(chat.personId)
        if (chat.knockSeen && unread <= 0) continue
        // ① 只看未读范围：未读的那条是图片就不往前翻旧文字（会显示一条早就看过的话）。
        val read = if (chat.readMessageCount < 0) chat.messages.size else chat.readMessageCount.coerceIn(0, chat.messages.size)
        val unreadText = chat.messages
            .drop(read)
            .lastOrNull { it.senderId != WX_ME && it.type == WX_MSG_TEXT && it.text.isNotBlank() }
            ?.text
        val preview = unreadText?.let(::wxMapReplyPreview).orEmpty()
        if (preview.isNotBlank()) {
            out[wxMapNearbyPersonKey(chat.personId)] = preview
            continue
        }
        // ② 没有未读文字时退回未看敲门的原因。
        if (!chat.knockSeen) {
            val knock = wxMapReplyPreview(chat.knockReason)
            if (knock.isNotBlank()) out[wxMapNearbyPersonKey(chat.personId)] = knock
        }
    }
    return out
}

/** 气泡高 / 与头像的间隙 / 行距 / 最大宽（dp）。2026-12-26 去尾巴，不再需要尾巴高度。 */
internal const val WX_MAP_BUBBLE_HEIGHT_DP = 26f
internal const val WX_MAP_BUBBLE_GAP_DP = 3f
internal const val WX_MAP_BUBBLE_ROW_GAP_DP = 4f
internal const val WX_MAP_BUBBLE_MAX_WIDTH_DP = 150f

/** 气泡左右内边距（dp，单侧）。 */
internal const val WX_MAP_BUBBLE_PAD_X_DP = 11f

/**
 * 一个待画的未读回复气泡：文本 + 中心相对图钉的偏移（dp）+ 尾巴目标（相对图钉 dp，null = 不画）。
 * 2026-12-26：尾巴按用户要求加回（只给第 0 行，指向发送人头像环槽位）。
 */
internal data class WxMapReplyBubbleSpec(val text: String, val center: Offset, val tailTarget: Offset?)

/** 气泡宽度的估算（dp，避让 / 落位 / 命中共用）：11sp 字全角 11dp、半角 6.6dp，加左右内边距 16dp，封顶 150。 */
internal fun wxMapBubbleWidthDp(text: String): Float {
    var wide = 0f
    var narrow = 0f
    for (ch in text) {
        if (ch.code <= 0x7F) narrow++ else wide++
    }
    return minOf(16f + 11f * wide + 6.6f * narrow, WX_MAP_BUBBLE_MAX_WIDTH_DP)
}

/**
 * 一个图钉上所有气泡的中心（dp，**两轴都相对图钉锚点**），下标与 [texts] 对应。
 * 默认在头像环上方叠成一摞（第 0 行最靠近头像，-56dp 起，行高 30dp）；整摞的顶端低于顶部安全区时
 * 整摞翻到图钉下方（那里有地名，地名会让位，见 4A.3）。水平方向整摞对图钉中线（相对 x 通常 0），
 * 贴边时按气泡半宽把**画布上的绝对位置**夹进 [4dp, wDp - 4dp] 再折算回相对偏移。
 */
internal fun wxMapReplyBubbleCentersDp(
    texts: List<String>,
    pinXDp: Float,
    pinYDp: Float,
    wDp: Float,
): List<Offset> = wxMapReplyBubbleCentersForWidths(texts.map(::wxMapBubbleWidthDp), pinXDp, pinYDp, wDp)

/** [wxMapReplyBubbleCentersDp] 的本体：按每个气泡的**实测宽度**（dp）落位。 */
internal fun wxMapReplyBubbleCentersForWidths(
    widths: List<Float>,
    pinXDp: Float,
    pinYDp: Float,
    wDp: Float,
    /** 头像环半径（dp，随缩放分档）：气泡摞从环顶往上排，别压住放大后的头像。 */
    ringRadiusDp: Float = WX_MAP_AVATAR_RING_RADIUS_DP,
): List<Offset> {
    if (widths.isEmpty()) return emptyList()
    val rowPitch = WX_MAP_BUBBLE_HEIGHT_DP + WX_MAP_BUBBLE_ROW_GAP_DP
    val upY = { k: Int ->
        -(ringRadiusDp + WX_MAP_AVATAR_SIZE_DP / 2f) - WX_MAP_BUBBLE_GAP_DP -
            WX_MAP_BUBBLE_HEIGHT_DP / 2f - k * rowPitch
    }
    val labelDefaultY = WX_MAP_LABEL_DEFAULT_CENTER.y + WX_MAP_LABEL_HEIGHT_DP / 2f + 4f
    val downY = { k: Int ->
        labelDefaultY + WX_MAP_BUBBLE_GAP_DP + WX_MAP_BUBBLE_HEIGHT_DP / 2f + k * rowPitch
    }
    val lastTop = upY(widths.size - 1) - WX_MAP_BUBBLE_HEIGHT_DP / 2f
    val flipped = pinYDp + lastTop < WX_MAP_TOP_BAR_DP + 4f
    return widths.mapIndexed { k, width ->
        val y = (if (flipped) downY(k) else upY(k))
        val halfW = width / 2f
        val absX = pinXDp.coerceIn(4f + halfW, (wDp - 4f - halfW).coerceAtLeast(4f + halfW))
        Offset(absX - pinXDp, y)
    }
}

/** 「+N」里 N 的值：人数减 3，不足 1 返回 0（不显示气泡）。 */
/** 「+N」气泡里的人数：人数超出当前缩放的槽位上限的部分。 */
internal fun wxMapAvatarMoreCount(people: Int, scale: Float = WX_MAP_DEFAULT_SCALE): Int =
    (people - wxMapAvatarRingMax(scale)).coerceAtLeast(0)

// ----------------------------------------------------------------------
// LOD（V7 §5.4）：按缩放档位自动隐藏地名 / 头像
// ----------------------------------------------------------------------

internal const val WX_MAP_LOD_HIDDEN = 0
internal const val WX_MAP_LOD_MAJOR = 1
internal const val WX_MAP_LOD_FULL = 2

/** 缩放档位：s < 0.75 隐藏全部地名与头像；0.75 ≤ s < 1.0 只留大地点；s ≥ 1.0 全显示。 */
internal fun wxMapLodLevel(scale: Float): Int = when {
    scale < 0.75f -> WX_MAP_LOD_HIDDEN
    scale < 1.0f -> WX_MAP_LOD_MAJOR
    else -> WX_MAP_LOD_FULL
}

/** 该档位下是否显示这个地点的名字：MAJOR 只留 L 级与公园/车站/商场。 */
internal fun wxMapLodShowsLabel(level: Int, type: String, size: String): Boolean = when (level) {
    WX_MAP_LOD_HIDDEN -> false
    WX_MAP_LOD_MAJOR ->
        WxMapPlaceSizes.of(size, type) == WxMapPlaceSizes.L || type in WX_MAP_LOD_MAJOR_TYPES
    else -> true
}

/** MAJOR 档额外显示的「主要地点」类型（公园/车站/商场）。 */
internal val WX_MAP_LOD_MAJOR_TYPES = setOf("park", "station", "market")

// ----------------------------------------------------------------------
// 屏幕边缘远方箭头（V7 §5.7）
// ----------------------------------------------------------------------

/**
 * 一个屏幕边缘箭头：远方区域在屏幕外时，落在安全区边框上的指示点。
 * [x]/[y] = 箭头尖端（像素）；[dirX]/[dirY] = 从安全区中心指出去的单位方向。
 */
internal data class WxMapEdgeArrow(
    val region: String,
    val x: Float,
    val y: Float,
    val dirX: Float,
    val dirY: Float,
)

/**
 * 计算屏幕边缘箭头（V7 §5.7）：[fogs] = 区域名 → 该远方区域的屏幕坐标。
 * - 屏幕内（落在安全区里）→ 不显示箭头（地图上的药丸就能点）；
 * - 屏幕外 → 从安全区中心朝该点打射线，与安全区边框求交，箭头落在边框上；
 * - 同一条边上多个箭头：沿边排序后按 [minSpacingPx] 推开，收不下时靠两端钳住，互不重叠。
 */
internal fun wxMapEdgeArrows(
    fogs: List<Pair<String, Offset>>,
    width: Float,
    height: Float,
    safe: WxMapLabelRect,
    minSpacingPx: Float,
): List<WxMapEdgeArrow> {
    if (fogs.isEmpty() || width <= 0f || height <= 0f) return emptyList()
    val left = safe.left.coerceIn(0f, width)
    val right = safe.right.coerceIn(0f, width)
    val top = safe.top.coerceIn(0f, height)
    val bottom = safe.bottom.coerceIn(0f, height)
    if (right <= left || bottom <= top) return emptyList()
    val cx = (left + right) / 2f
    val cy = (top + bottom) / 2f

    data class Raw(val region: String, val x: Float, val y: Float, val dx: Float, val dy: Float, val edge: Int)
    val raw = mutableListOf<Raw>()
    for ((region, p) in fogs) {
        val inside = p.x in left..right && p.y in top..bottom
        if (inside) continue
        val dx = p.x - cx
        val dy = p.y - cy
        val len = hypot(dx, dy).coerceAtLeast(1e-4f)
        val ux = dx / len
        val uy = dy / len
        // 射线与安全区矩形四条边的交点。edge：0 = 上 / 1 = 下 / 2 = 左 / 3 = 右。
        var t = Float.MAX_VALUE
        var edge = -1
        if (ux > 1e-5f) { val tt = (right - cx) / ux; if (tt < t) { t = tt; edge = 3 } }
        if (ux < -1e-5f) { val tt = (left - cx) / ux; if (tt < t) { t = tt; edge = 2 } }
        if (uy > 1e-5f) { val tt = (bottom - cy) / uy; if (tt < t) { t = tt; edge = 1 } }
        if (uy < -1e-5f) { val tt = (top - cy) / uy; if (tt < t) { t = tt; edge = 0 } }
        if (edge < 0) continue
        raw += Raw(region, cx + ux * t, cy + uy * t, ux, uy, edge)
    }

    // 同边的箭头沿边排序后按最小间距推开；两边往返夹一次，保证不超边界。
    val out = mutableListOf<WxMapEdgeArrow>()
    for (edge in 0..3) {
        val horizontal = edge <= 1
        val group = raw.filter { it.edge == edge }.sortedBy { if (horizontal) it.x else it.y }
        if (group.isEmpty()) continue
        val lo = if (horizontal) left else top
        val hi = if (horizontal) right else bottom
        val spans = group.map { if (horizontal) it.x else it.y }.toMutableList()
        for (i in 1 until spans.size) {
            if (spans[i] - spans[i - 1] < minSpacingPx) spans[i] = spans[i - 1] + minSpacingPx
        }
        // 超出右/下界的整体往回推。
        for (i in spans.indices.reversed()) {
            val maxV = hi - (spans.size - 1 - i) * minSpacingPx
            if (spans[i] > maxV) spans[i] = maxV
        }
        for ((i, item) in group.withIndex()) {
            val along = spans[i].coerceIn(lo, hi)
            out += when (edge) {
                0 -> WxMapEdgeArrow(item.region, along, top, item.dx, item.dy)
                1 -> WxMapEdgeArrow(item.region, along, bottom, item.dx, item.dy)
                2 -> WxMapEdgeArrow(item.region, left, along, item.dx, item.dy)
                else -> WxMapEdgeArrow(item.region, right, along, item.dx, item.dy)
            }
        }
    }
    return out
}

// ----------------------------------------------------------------------
// 比例尺 + 距离（V7 §4.6 / §5.8）
// ----------------------------------------------------------------------

/** 比例尺刻度：选一个 60~120dp 长、尽量接近 90dp 的整数刻度。 */
internal data class WxMapScaleBar(val meters: Int, val lengthDp: Float)

/** 现代米制刻度；古代用里（1 里 = 500 米），候选值折成 0.5/1/2/5/10 里。 */
private val WX_MAP_SCALE_TICKS = intArrayOf(100, 200, 500, 1000, 2000, 5000)
private val WX_MAP_SCALE_TICKS_ANCIENT = intArrayOf(250, 500, 1000, 2500, 5000)

internal fun wxMapScaleBar(
    metersPerUnit: Float,
    widthPx: Float,
    viewScale: Float,
    pxPerDp: Float,
    ancient: Boolean = false,
): WxMapScaleBar {
    val ticks = if (ancient) WX_MAP_SCALE_TICKS_ANCIENT else WX_MAP_SCALE_TICKS
    val safeWidth = (widthPx * viewScale).coerceAtLeast(1f)
    val metersPerPx = metersPerUnit / safeWidth
    val safeDensity = if (pxPerDp <= 0f) 1f else pxPerDp
    val best = ticks
        .map { it to (it / metersPerPx / safeDensity) }
        .minByOrNull { kotlin.math.abs(it.second - 90f) }!!
    return WxMapScaleBar(best.first, best.second)
}

/** 两地点的距离信息（地点卡距离行用）：[meters] 真实距离，[minutes] 步行分钟。 */
internal data class WxMapDistanceInfo(val meters: Float, val minutes: Int)

/**
 * 某地点到「我」的距离（V7 §5.8）：任一图钉缺失 / 是同一个地点 → null（不显示距离行）。
 */
internal fun wxMapDistanceBetween(
    layout: WxMapLayout,
    mePlaceName: String,
    placeName: String,
    scale: String,
): WxMapDistanceInfo? {
    if (mePlaceName.isBlank() || placeName.isBlank() || mePlaceName == placeName) return null
    val me = layout.places.firstOrNull { it.placeName == mePlaceName } ?: return null
    val target = layout.places.firstOrNull { it.placeName == placeName } ?: return null
    val meters = WxMapLayoutMath.normDistanceMeters(WxPoint(me.x, me.y), WxPoint(target.x, target.y), scale)
    return WxMapDistanceInfo(meters, WxMapLayoutMath.walkingMinutes(meters))
}

/** 距离数值文案里的数字部分：整数去掉小数，否则一位小数。 */
internal fun wxMapFormatAmount(value: Float): String {
    val rounded = kotlin.math.round(value.toDouble()).toInt()
    return if (kotlin.math.abs(value - rounded) < 0.05f) rounded.toString() else String.format(java.util.Locale.ROOT, "%.1f", value)
}

/** 「刻钟」数（1 刻钟 = 15 分钟，向上取整、至少 1）。 */
internal fun wxMapQuarterHours(minutes: Int): Int = ((minutes + 14) / 15).coerceAtLeast(1)

/** 心情动画的命中 key：联系人跟关联附近档案的 key 对齐，其余用自身 key。 */
internal fun wxMapMoodAnimKey(person: WxMapPerson): String = person.moodAnimKey.ifBlank { person.key }

// ----------------------------------------------------------------------
// 图钉三层（Compose 件，画在变换层里）
// ----------------------------------------------------------------------

/**
 * 地点图钉：24dp 类别色实心圆章 + 白色类型图标 + 轻阴影 + 名字浮字；人物头像堆贴右上。
 * [meHere] = 「我」在此：圆章描边换红色，与左下角的「我」头像同色呼应。
 * [isHome] = 我家（placeName ∈ myHomes，V6 §2.2）：圆章左上角叠 14dp 黄色圆角方章 + 白色小房子。
 * [labelCenter] 是标签中心相对锚点的偏移（dp），由 [wxMapPlaceLabelOffsets] 避让算出。
 */
@Composable
private fun WxMapPin(
    place: WxPlace,
    people: List<WxMapPerson>,
    mc: WxMapColors,
    base: WxMapBaseColors,
    /** 图钉反向缩放系数（1 / view.scale）：地图放大、图钉与文字保持正常大小（V7 §5.3）。 */
    invScale: Float = 1f,
    /** 当前 LOD 档位：决定地名与头像环是否显示（V7 §5.4）。 */
    lod: Int = WX_MAP_LOD_FULL,
    meHere: Boolean = false,
    isHome: Boolean = false,
    /** 定位光圈（2026-12-28）：聚焦跳转后图章播 3 圈脉冲。 */
    highlight: Boolean = false,
    highlightFrac: Float = 0f,
    /** 聚焦目标的人物 key：头像环上给这个人播同一套光圈。 */
    highlightPersonKey: String? = null,
    animatedMoodKeys: Set<String> = emptySet(),
    unreadKeys: Set<String> = emptySet(),
    newKeys: Set<String> = emptySet(),
    replyKeys: Set<String> = emptySet(),
    labelCenter: Offset = WX_MAP_LABEL_DEFAULT_CENTER,
    /** 未读回复气泡（V8 §4A.3）：文本 + 中心相对图钉的偏移（dp）+ 尾巴目标（只有第 0 行有）。 */
    replyBubbles: List<WxMapReplyBubbleSpec> = emptyList(),
    modifier: Modifier = Modifier,
    /** 气泡宽度（dp）：组合层按字体实测的结果，查不到时由调用方回落估算。 */
    bubbleWidth: (String) -> Float = ::wxMapBubbleWidthDp,
) {
    val tint = wxMapPinColor(place.type, mc)
    val highlightColor = Wx.brand
    Box(
        modifier.graphicsLayer {
            // 绕锚点（本 Box 左上角）反向缩放：子件的屏幕尺寸与相对偏移都保持恒定。
            scaleX = invScale
            scaleY = invScale
            transformOrigin = TransformOrigin(0f, 0f)
        },
    ) {
        // 圆章中心落在锚点；实心类别色底 + 白色图标（other / 未知退回白点）。
        Box(
            Modifier
                .size((WX_MAP_PIN_RADIUS_DP * 2f).dp)
                .graphicsLayer {
                    translationX = -size.width / 2f
                    translationY = -size.height / 2f
                }
                .drawBehind {
                    // 定位脉冲（2026-12-28）：3 圈错相位扩散，约 2.4 秒后随 highlight 熄灭。
                    if (!highlight) return@drawBehind
                    for (lag in floatArrayOf(0f, 0.34f, 0.67f)) {
                        val frac = ((highlightFrac * 3f + lag) % 1f)
                        drawCircle(
                            highlightColor,
                            radius = size.minDimension / 2f + 4.dp.toPx() + 18.dp.toPx() * frac,
                            alpha = (1f - frac) * 0.8f,
                            style = Stroke(2.dp.toPx()),
                        )
                    }
                }
                .shadow(1.5.dp, CircleShape)
                .background(tint, CircleShape)
                .border(if (meHere) 2.5.dp else 1.5.dp, if (meHere) mc.pinHospital else Color.White, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            val icon = wxMapTypeIcon(place.type)
            if (icon != null) {
                WxIcon(icon, tint = Color.White, modifier = Modifier.size(12.dp))
            } else {
                Box(Modifier.size(8.dp).background(Color.White, CircleShape))
            }
        }
        // 我的家角标（V6 §2.2）：14dp 黄色圆角方章（角 4dp）+ 1.5dp 白边 + 白色 9dp 小房子，
        // 方章中心落在圆章边缘外 3dp（左上 45° 对角线；左下是「我」头像、右上是人物堆，都不冲突）。
        if (isHome) {
            val homeIcon = wxMapTypeIcon("house")
            Box(
                Modifier
                    .size(14.dp)
                    .graphicsLayer {
                        val d = (WX_MAP_PIN_RADIUS_DP + 3f).dp.toPx()
                        val diag = d / kotlin.math.sqrt(2f)
                        translationX = -diag - size.width / 2f
                        translationY = -diag - size.height / 2f
                    }
                    .shadow(1.dp, RoundedCornerShape(4.dp))
                    .background(mc.pinHomeMark, RoundedCornerShape(4.dp))
                    .border(1.5.dp, Color.White, RoundedCornerShape(4.dp)),
                contentAlignment = Alignment.Center,
            ) {
                if (homeIcon != null) {
                    WxIcon(homeIcon, tint = Color.White, modifier = Modifier.size(9.dp))
                } else {
                    Box(Modifier.size(5.dp).background(Color.White, RoundedCornerShape(1.5.dp)))
                }
            }
        }
        // 名字浮字：按避让偏移落位（中心对齐）；描边 + 类型色实心字，没有白药丸底。
        // 暗纸面上类别色向白提亮（V8 §3.2），圆章本身的类别色不变。
        if (wxMapLodShowsLabel(lod, place.type, place.size)) {
            WxMapPlaceLabel(
                text = place.displayName,
                tint = wxMapLabelTint(tint, base.paper),
                halo = base.pinBg,
                modifier = Modifier.graphicsLayer {
                    translationX = labelCenter.x.dp.toPx() - size.width / 2f
                    translationY = labelCenter.y.dp.toPx() - size.height / 2f
                },
            )
        }
        // 未读回复气泡（V8 §4A.3）：中心由画布预算好（两轴相对图钉的偏移 dp）。
        // 外框用估算宽度定尺寸（避让 / 命中共用同一估算），落位只做平移、不读 size——
        // 实测 wrap 内容的 Box 在 graphicsLayer 里 size 读数不可靠（实机气泡偏了半个身位）。
        // 气泡只在头像环也可见的档位画（2026-12-26）：缩到 <1.0× 头像收起时，气泡别再悬空乱飘。
        if (lod == WX_MAP_LOD_FULL) replyBubbles.forEachIndexed { i, bubble ->
            val boxW = bubbleWidth(bubble.text)
            val boxLeft = bubble.center.x - boxW / 2f
            val boxTop = bubble.center.y - WX_MAP_BUBBLE_HEIGHT_DP / 2f
            WxMapReplyBubble(
                text = bubble.text,
                // 尾巴目标 = 头像中心相对气泡左上角（dp）；没有目标（非第 0 行 / 人不在环上）就不画尾巴。
                tailTarget = bubble.tailTarget?.let { Offset(it.x - boxLeft, it.y - boxTop) },
                modifier = Modifier
                    .size(boxW.dp, WX_MAP_BUBBLE_HEIGHT_DP.dp)
                    .graphicsLayer {
                        translationX = boxLeft.dp.toPx()
                        translationY = boxTop.dp.toPx()
                    },
            )
        }
        // 头像环（V7 §5.5）：默认 3 人围着图钉上半圈；放大后槽位变多（十期），人真多到放不下才有「+N」。
        if (lod == WX_MAP_LOD_FULL) {
            val scale = 1f / invScale
            val ringMax = wxMapAvatarRingMax(scale)
            val shown = minOf(people.size, ringMax)
            for (i in 0 until shown) {
                val person = people[i]
                // 新人波纹 / 敲门新回复按「档案的附近键」查（联系人头像也能继承关联档案的动效）。
                val ringKey = wxMapRingStateKey(person)
                WxMapPersonAvatar(
                    person = person,
                    mc = mc,
                    moodChanged = wxMapMoodAnimKey(person) in animatedMoodKeys,
                    unread = person.key in unreadKeys,
                    isNew = ringKey in newKeys,
                    newReply = ringKey in replyKeys,
                    highlight = highlightPersonKey != null && person.key == highlightPersonKey,
                    highlightFrac = highlightFrac,
                    modifier = Modifier.wxMapAvatarRingModifier(i, scale),
                )
            }
            val more = wxMapAvatarMoreCount(people.size, scale)
            if (more > 0) {
                WxMapAvatarMoreBubble(count = more, modifier = Modifier.wxMapAvatarRingModifier(ringMax, scale))
            }
        } else if (lod == WX_MAP_LOD_MAJOR && people.isNotEmpty()) {
            // 中档：不露头像，折成一个「+N」气泡（槽位 0）。
            WxMapAvatarMoreBubble(count = people.size, modifier = Modifier.wxMapAvatarRingModifier(0))
        }
    }
}

/** 头像环槽位的布局修饰符：中心 = [wxMapAvatarRingCenterDp]，左上角再退半个头像。 */
private fun Modifier.wxMapAvatarRingModifier(index: Int, scale: Float = WX_MAP_DEFAULT_SCALE): Modifier {
    val center = wxMapAvatarRingCenterDp(index, scale)
    val half = WX_MAP_AVATAR_SIZE_DP / 2f
    return offset {
        IntOffset((center.x - half).dp.roundToPx(), (center.y - half).dp.roundToPx())
    }
}

/** 「+N」气泡（V7 §5.5）：头像环上的第 4 槽，点击等同点地点。 */
@Composable
private fun WxMapAvatarMoreBubble(count: Int, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(WX_MAP_AVATAR_MORE_SIZE_DP.dp)
            .shadow(1.dp, CircleShape)
            .background(Wx.bg2, CircleShape)
            .border(1.dp, Wx.lineStrong, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            stringResource(R.string.wx_map_more_people, count),
            fontSize = 8.sp,
            fontWeight = FontWeight.SemiBold,
            color = Wx.fg1,
            maxLines = 1,
        )
    }
}

/**
 * 24dp 圆头像 + 心情色描边环（画在头像外侧实线；颜色即心情档，底部图例对照）。
 * 动态层从内到外各归各的形态（2026-12-25 五期重排）：
 * [newReply] = 有新回复 / 未看敲门（附近的人）：**QQ 式弹跳**——头像整体上跳 4dp 再落回（约 500ms），
 * 停 1.2s 再跳，循环；心情环画在头像 drawBehind 里，随头像一起位移不错位；弹跳优先，新人波暂停；
 * [isNew] = 本批新人：**常驻循环扩散波**（从头像边缘外扩 12dp、alpha 0.6 渐隐，周期 1800ms，主题色，
 * 与「我」的红圈同画法颜色不同）；点头像即熄；
 * [moodChanged] = 心情刚变：播两次心情色光环（约 2.4s，不动）；
 * [unread] = 正式联系人私聊未读：琥珀色呼吸圈持续向外扩散（保留现状）。
 */
@Composable
private fun WxMapPersonAvatar(
    person: WxMapPerson,
    mc: WxMapColors,
    modifier: Modifier = Modifier,
    moodChanged: Boolean = false,
    unread: Boolean = false,
    isNew: Boolean = false,
    newReply: Boolean = false,
    /** 定位光圈（2026-12-28）：聚焦跳转后给这个人播 3 圈品牌色脉冲。 */
    highlight: Boolean = false,
    highlightFrac: Float = 0f,
) {
    val moodColor = wxMapMoodColor(person.mood, mc)
    val highlightColor = Wx.brand
    // 头像本体 + 心情环：弹跳时整体位移，环不能和头像错位。
    val avatar: @Composable (Modifier) -> Unit = { base ->
        WxAvatar(
            file = person.avatarFile,
            name = person.name,
            size = 22.dp,
            corner = 11.dp,
            modifier = base
                .drawBehind {
                    // 心情色描边环画在头像**外侧**（半径 = 头像半径 + 环宽）：此前画在内侧，
                    // 被不透明头像整个盖住，地图上的头像看起来全是灰色（2026-12-25）。
                    val stroke = 1.5.dp.toPx()
                    drawCircle(
                        moodColor,
                        radius = size.minDimension / 2f + stroke / 2f + 0.5.dp.toPx(),
                        style = Stroke(width = stroke),
                    )
                },
        )
    }
    Box(modifier.size(WX_MAP_AVATAR_SIZE_DP.dp)) {
        // 定位焦点：品牌色 3 圈脉冲（约 2.4 秒后熄灭，2026-12-28）。
        if (highlight) {
            Box(
                Modifier
                    .matchParentSize()
                    .drawBehind {
                        for (lag in floatArrayOf(0f, 0.34f, 0.67f)) {
                            val frac = ((highlightFrac * 3f + lag) % 1f)
                            drawCircle(
                                highlightColor,
                                radius = size.minDimension / 2f + 6.dp.toPx() + 14.dp.toPx() * frac,
                                alpha = (1f - frac) * 0.8f,
                                style = Stroke(2.dp.toPx()),
                            )
                        }
                    },
            )
        }
        // 新人：常驻循环扩散波；有未读弹跳时让位（弹跳优先）。
        // 颜色跟心情环一致（2026-12-25 用户口径：边框 = 心情色，波纹 = 边框色）。
        if (isNew && !newReply) {
            val wave by rememberInfiniteTransition(label = "wx-map-new").animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(1800, easing = LinearEasing)),
                label = "wx-map-new-frac",
            )
            Box(
                Modifier
                    .matchParentSize()
                    .drawBehind {
                        drawCircle(
                            moodColor,
                            radius = size.minDimension / 2f + 12.dp.toPx() * wave,
                            alpha = (1f - wave) * 0.6f,
                            style = Stroke(2.dp.toPx()),
                        )
                    },
            )
        }
        if (newReply) {
            // 新消息「快速双细环」：两道错半周期的细环、900ms 一圈（与新人那道慢而粗的单环区分）。
            val ping by rememberInfiniteTransition(label = "wx-map-reply-ping").animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing)),
                label = "wx-map-reply-ping-frac",
            )
            Box(
                Modifier
                    .matchParentSize()
                    .drawBehind {
                        for (lag in floatArrayOf(0f, 0.5f)) {
                            val frac = (ping + lag) % 1f
                            drawCircle(
                                moodColor,
                                radius = size.minDimension / 2f + 9.dp.toPx() * frac,
                                alpha = (1f - frac) * 0.7f,
                                style = Stroke(1.5.dp.toPx()),
                            )
                        }
                    },
            )
            // QQ 式弹跳（加速版）：110ms 上跳 4dp、220ms 落回，每 900ms 跳一次。
            val bounce by rememberInfiniteTransition(label = "wx-map-bounce").animateFloat(
                initialValue = 0f,
                targetValue = 0f,
                animationSpec = infiniteRepeatable(
                    keyframes {
                        durationMillis = 900
                        0f at 0
                        -1f at 110 using FastOutSlowInEasing
                        0f at 220
                    },
                ),
                label = "wx-map-bounce-frac",
            )
            Box(Modifier.align(Alignment.Center).graphicsLayer { translationY = 4.dp.toPx() * bounce }) {
                avatar(Modifier)
            }
        } else {
            Box(Modifier.align(Alignment.Center)) {
                avatar(Modifier)
            }
        }
        // 心情变化光环：两波向外扩散后淡出。
        if (moodChanged) {
            val wave = remember { Animatable(0f) }
            // key 带心情值：窗口内再次变化（A→B→C）也会重新播。
            LaunchedEffect(wxMapMoodAnimKey(person), person.mood) {
                wave.snapTo(0f)
                wave.animateTo(1f, tween(WX_MAP_MOOD_WAVE_MS, easing = LinearEasing))
            }
            Box(
                Modifier
                    .matchParentSize()
                    .drawBehind {
                        if (wave.value >= 1f) return@drawBehind
                        val frac = (wave.value * 2f) % 1f
                        drawCircle(
                            moodColor,
                            radius = size.minDimension / 2f + 12.dp.toPx() * frac,
                            alpha = (1f - frac) * 0.75f,
                        )
                    },
            )
        }
        // 联系人私聊未读：心情色描边一圈圈向外扩散（波纹与边框同色；有新消息弹跳时让位）。
        if (unread && !newReply) {
            val pulse by rememberInfiniteTransition(label = "wx-map-unread").animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(1400, easing = LinearEasing)),
                label = "wx-map-unread-frac",
            )
            Box(
                Modifier
                    .matchParentSize()
                    .drawBehind {
                        drawCircle(
                            moodColor,
                            radius = size.minDimension / 2f + 9.dp.toPx() * pulse,
                            alpha = (1f - pulse) * 0.85f,
                            style = Stroke(2.dp.toPx()),
                        )
                    },
            )
        }
    }
}

/** 「我」的头像直径（dp）；标记与命中几何共用。比图钉（24dp）小，不再整颗盖住所在地图钉。 */
internal const val WX_MAP_ME_AVATAR_DP = 20f

/**
 * 「我」头像**圆心**相对所在图钉锚点的偏移（dp）：贴图钉左下角，图钉的类型图标照常露出；
 * 人物头像堆固定在图钉右上（x ≥ +2dp），两边结构上不会撞。
 */
internal fun wxMapMeCenterDp(): Offset = Offset(-WX_MAP_ME_AVATAR_DP / 2f - 4f, WX_MAP_ME_AVATAR_DP / 2f + 4f)

/**
 * 「我」的位置：微信「我」的头像（内置 / 上传 / 角色卡 / 首字兜底）+ 红色描边 +
 * 持续循环的红圈呼吸（一圈圈向外扩散，明显可辨）。锚点是所在图钉的锚点，头像圆心按 [wxMapMeCenterDp] 偏到左下。
 */
@Composable
private fun WxMapMeMarker(
    me: WechatData?,
    characterId: String?,
    mc: WxMapColors,
    modifier: Modifier = Modifier,
    /** 反向缩放系数：地图放大时「我」的头像保持正常大小（V7 §5.3）。 */
    invScale: Float = 1f,
) {
    val pulse by rememberInfiniteTransition(label = "wx-map-me").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1500, easing = LinearEasing)),
        label = "wx-map-me-frac",
    )
    // 红色主题（不引新色：直接用地图像钉的医院红）。
    val red = mc.pinHospital
    val avatar = WX_MAP_ME_AVATAR_DP.dp
    val center = wxMapMeCenterDp()
    Box(
        modifier.graphicsLayer {
            // 平移也要乘 invScale：命中圆心 = 锚点 + invScale·centerDp（targets 里 ringOffset 同源），
            // 这里若不乘，放大后头像实际画的位置会偏离命中圈，点上去没反应（十期修的实伤）。
            translationX = (center.x.dp.toPx() - avatar.toPx() / 2f) * invScale
            translationY = (center.y.dp.toPx() - avatar.toPx() / 2f) * invScale
            scaleX = invScale
            scaleY = invScale
            transformOrigin = TransformOrigin(0f, 0f)
        },
    ) {
        // 持续呼吸：红圈一圈圈向外扩散，波与波相接不断。
        Box(
            Modifier
                .size(avatar)
                .drawBehind {
                    drawCircle(
                        red,
                        radius = size.minDimension / 2f + 12.dp.toPx() * pulse,
                        alpha = (1f - pulse) * 0.7f,
                        style = Stroke(2.5.dp.toPx()),
                    )
                },
        )
        // 头像裁成圆形 + 红色描边，和地图上其它人的头像同一形态。
        Box(
            Modifier
                .size(avatar)
                .clip(CircleShape)
                .border(2.5.dp, red, CircleShape),
        ) {
            if (me != null) {
                WxMeAvatar(me, characterId, avatar)
            } else {
                Box(Modifier.fillMaxSize().background(red, CircleShape))
            }
        }
    }
}

/**
 * 雾团药丸：☁ 云记号 + 区域名 + 「我」的点；人物头像按**绝对定位**画在药丸
 * 钳位后的中心旁（与命中检测同一份几何：中心 = 钳位中心 + [wxMapStackCenterDp]），
 * 这样缩放 / 贴边时头像的视觉位置和可点位置始终重合。
 */
@Composable
private fun WxMapFogPill(
    region: String,
    people: List<WxMapPerson>,
    meHere: Boolean,
    modifier: Modifier = Modifier,
    me: WechatData? = null,
    characterId: String? = null,
    mc: WxMapColors,
    base: WxMapBaseColors,
    /** 反向缩放系数：贴边的药丸与头像保持正常大小（V7 §5.3）。 */
    invScale: Float = 1f,
    /** LOD 档位：低缩放时头像环隐藏（V7 §5.4）。 */
    lod: Int = WX_MAP_LOD_FULL,
    anchorNormX: Float,
    anchorNormY: Float,
    canvasWidthPx: Float,
    canvasHeightPx: Float,
    animatedMoodKeys: Set<String> = emptySet(),
    unreadKeys: Set<String> = emptySet(),
    newKeys: Set<String> = emptySet(),
    replyKeys: Set<String> = emptySet(),
    /** 聚焦目标的人物 key + 脉冲进度：雾团里的人也播定位光圈（2026-12-28）。 */
    highlightPersonKey: String? = null,
    highlightFrac: Float = 0f,
    onSize: (IntSize) -> Unit,
) {
    val density = LocalDensity.current
    var pillSize by remember { mutableStateOf(IntSize(0, 0)) }
    val anchorX = anchorNormX * canvasWidthPx
    val anchorY = anchorNormY * canvasHeightPx
    val topBarPx = with(density) { WX_MAP_TOP_BAR_DP.dp.toPx() }
    // 绕锚点反向缩放：药丸与头像在屏幕上保持正常大小（地图放大只拉开锚点之间的距离）。
    Box(
        modifier.graphicsLayer {
            scaleX = invScale
            scaleY = invScale
            transformOrigin = TransformOrigin(0f, 0f)
        },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .onSizeChanged {
                    pillSize = IntSize(it.width, it.height)
                    onSize(IntSize(it.width, it.height))
                }
                .graphicsLayer {
                    // 锚点在画布边带上时把整颗药丸往画布内钳，避免被裁掉一半；
                    // 顶部还要让出筛选条高度（V7 §5.6，默认视角下不被按钮压住）。
                    val centerX = wxMapFogPillCenterPx(anchorX, canvasWidthPx, size.width)
                    val centerY = wxMapFogPillCenterPx(anchorY, canvasHeightPx, size.height, topBarPx)
                    translationX = centerX - anchorX - size.width / 2f
                    translationY = centerY - anchorY - size.height / 2f
                }
                .background(base.fog, RoundedCornerShape(14.dp))
                .border(1.dp, base.blockLine, RoundedCornerShape(14.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            WxCloudGlyph(color = base.labelFg)
            Text(
                region,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = base.labelFg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 4.dp),
            )
            if (meHere) {
                // 「我」在远方：药丸里挂一张小头像，和本地标记同源。
                Box(
                    Modifier
                        .padding(start = 6.dp)
                        .size(18.dp)
                        .clip(CircleShape)
                        .border(1.5.dp, mc.meDot, CircleShape),
                ) {
                    if (me != null) {
                        WxMeAvatar(me, characterId, 18.dp)
                    } else {
                        Box(Modifier.fillMaxSize().background(mc.meDot, CircleShape))
                    }
                }
            }
        }
        // 头像环：1~3 人围着药丸上半圈；≥4 人只摆前 3 + 「+N」气泡（V7 §5.5）。
        // 绝对定位在钳位后的药丸中心旁；与命中检测同一份几何（中心 + invScale 收进内容坐标）。
        val clampedCenterX = wxMapFogPillCenterPx(anchorX, canvasWidthPx, pillSize.width.toFloat())
        val clampedCenterY = wxMapFogPillCenterPx(anchorY, canvasHeightPx, pillSize.height.toFloat(), topBarPx)
        if (lod == WX_MAP_LOD_FULL) {
            val scale = 1f / invScale
            val ringMax = wxMapAvatarRingMax(scale)
            val shown = minOf(people.size, ringMax)
            for (i in 0 until shown) {
                val person = people[i]
                val ringKey = wxMapRingStateKey(person)
                WxMapPersonAvatar(
                    person = person,
                    mc = mc,
                    moodChanged = wxMapMoodAnimKey(person) in animatedMoodKeys,
                    unread = person.key in unreadKeys,
                    isNew = ringKey in newKeys,
                    newReply = ringKey in replyKeys,
                    highlight = highlightPersonKey != null && person.key == highlightPersonKey,
                    highlightFrac = highlightFrac,
                    modifier = Modifier.wxMapFogAvatarModifier(i, clampedCenterX, anchorX, clampedCenterY, anchorY, scale),
                )
            }
            val more = wxMapAvatarMoreCount(people.size, scale)
            if (more > 0) {
                WxMapAvatarMoreBubble(
                    count = more,
                    modifier = Modifier.wxMapFogAvatarModifier(ringMax, clampedCenterX, anchorX, clampedCenterY, anchorY, scale),
                )
            }
        }
    }
}

/** 雾团药丸旁头像环槽位的布局修饰符：中心 = 钳位后的药丸中心 + 环槽偏移。 */
private fun Modifier.wxMapFogAvatarModifier(
    index: Int,
    clampedCenterX: Float,
    anchorX: Float,
    clampedCenterY: Float,
    anchorY: Float,
    scale: Float = WX_MAP_DEFAULT_SCALE,
): Modifier {
    val center = wxMapAvatarRingCenterDp(index, scale)
    val half = WX_MAP_AVATAR_SIZE_DP / 2f
    return graphicsLayer {
        translationX = clampedCenterX - anchorX + center.x.dp.toPx() - size.width / 2f
        translationY = clampedCenterY - anchorY + center.y.dp.toPx() - size.height / 2f
    }
}

/** 小云记号（不引 emoji：两个圆 + 底条拼一朵云）。 */
@Composable
private fun WxCloudGlyph(color: Color) {
    Canvas(Modifier.size(14.dp, 10.dp)) {
        drawCircle(color, radius = 3.4.dp.toPx(), center = Offset(size.width * 0.34f, size.height * 0.62f))
        drawCircle(color, radius = 4.4.dp.toPx(), center = Offset(size.width * 0.62f, size.height * 0.48f))
        drawRoundRect(
            color,
            topLeft = Offset(size.width * 0.16f, size.height * 0.62f),
            size = androidx.compose.ui.geometry.Size(size.width * 0.66f, size.height * 0.3f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()),
        )
    }
}

/** 半透明白底药丸标签（图钉名 / 片区名 / +N）。 */
@Composable
private fun WxFloatingLabel(
    text: String,
    bg: Color,
    fg: Color,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 11.sp,
    fontWeight: FontWeight = FontWeight.Normal,
    paddingH: Dp = 6.dp,
    paddingV: Dp = 2.dp,
) {
    Box(
        modifier
            .background(bg, RoundedCornerShape(8.dp))
            .padding(horizontal = paddingH, vertical = paddingV),
    ) {
        Text(text, fontSize = fontSize, fontWeight = fontWeight, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** 片区名：淡字 + 同纸面色细描边（水印感），不跟地点浮字抢注意力。 */
@Composable
private fun WxMapDistrictLabel(text: String, base: WxMapBaseColors, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val halo = with(density) { 1.2.dp.toPx() }
    val style = TextStyle(fontSize = 9.5.sp, fontWeight = FontWeight.Medium, letterSpacing = 1.5.sp)
    Box(modifier) {
        Text(
            text,
            style = style.copy(color = base.paper, drawStyle = Stroke(width = halo, join = StrokeJoin.Round)),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text,
            style = style.copy(color = base.labelFg.copy(alpha = 0.50f)),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 地点名浮字：类型色实心字 + 纸面色描边，像真实地图的 POI 名称（[halo] 来自底图色板）。 */
@Composable
private fun WxMapPlaceLabel(text: String, tint: Color, halo: Color, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val haloWidth = with(density) { 1.6.dp.toPx() }
    val style = TextStyle(fontSize = 9.sp, fontWeight = FontWeight.SemiBold)
    Box(modifier) {
        Text(
            text,
            style = style.copy(color = halo, drawStyle = Stroke(width = haloWidth, join = StrokeJoin.Round, cap = StrokeCap.Round)),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text,
            style = style.copy(color = tint),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 地图「筛选」下拉（2026-12-28 从盖地图的浮层改成下拉菜单）：分类（全部 / 聊过 / 新招呼 /
 * 新人 / 待回复 / 已转正）+ 用户标签两组，FlowRow 自动换行、超出可滚动；纸面底色 + 圆角阴影，
 * 与地图底图同一张纸。选中值在页面层（要算过滤后的人），这里只负责展示和回传。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WxMapNearbyFilterMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    counts: Map<String, Int>,
    tags: List<String>,
    category: String,
    tag: String,
    paper: Color,
    onSelect: (String, String) -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        // 非聚焦弹层（2026-12-28）：点地图空白由页内透明层收起；点「筛选」chip 本身
        // 要能被点中（再点一次 = 退出筛选），不能被弹层的 outside-dismiss 吞掉。
        properties = PopupProperties(focusable = false),
        shape = RoundedCornerShape(14.dp),
        containerColor = paper.copy(alpha = 0.99f),
        tonalElevation = 0.dp,
        shadowElevation = 10.dp,
        border = BorderStroke(1.dp, Wx.line),
    ) {
        Column(
            Modifier
                .widthIn(min = 248.dp, max = 320.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val categoryOptions = listOf(
                NEARBY_CAT_CHATTED to R.string.wx_nearby_cat_chatted,
                NEARBY_CAT_NEW_GREETING to R.string.wx_nearby_cat_new_greeting,
                NEARBY_CAT_NEW to R.string.wx_nearby_cat_new,
                NEARBY_CAT_AWAITING to R.string.wx_nearby_tag_pending_reply,
                NEARBY_CAT_PROMOTED to R.string.wx_nearby_cat_promoted,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                WxMapTypeChip(
                    label = stringResource(R.string.wx_nearby_cat_all),
                    icon = null,
                    tint = Wx.brand,
                    selected = category == NEARBY_CAT_ALL,
                    onClick = { onSelect(NEARBY_CAT_ALL, tag) },
                )
                categoryOptions.forEach { (cat, labelRes) ->
                    val count = counts[cat] ?: 0
                    if (count > 0 || cat == category) {
                        WxMapTypeChip(
                            label = stringResource(labelRes) + " $count",
                            icon = null,
                            tint = Wx.brand,
                            selected = cat == category,
                            onClick = { onSelect(if (category == cat) NEARBY_CAT_ALL else cat, tag) },
                        )
                    }
                }
            }
            if (tags.isNotEmpty()) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(Wx.line.copy(alpha = 0.65f)),
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    tags.forEach { item ->
                        WxMapTypeChip(
                            label = item,
                            icon = null,
                            tint = Wx.blue,
                            selected = item == tag,
                            onClick = { onSelect(category, if (tag == item) "" else item) },
                        )
                    }
                }
            }
        }
    }
}

/** 顶部类型筛选 chip：图标 + 名称；选中态用类型色描边 + 淡底。 */
@Composable
private fun WxMapTypeChip(
    label: String,
    icon: WxIconData?,
    tint: Color,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) tint.copy(alpha = 0.16f) else Wx.bg2.copy(alpha = 0.94f))
            .border(1.dp, if (selected) tint else Wx.line, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        if (icon != null) {
            WxIcon(icon, tint = tint, modifier = Modifier.size(13.dp))
        } else {
            Box(Modifier.size(7.dp).background(tint, CircleShape))
        }
        Text(
            label,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = Wx.fg1,
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}

/** 心情图例的五个档次（顺序与颜色 key 对齐 wxMapMoodColor）。 */
private val WX_MAP_LEGEND_MOODS = listOf("愉悦", "平静", "低落", "烦躁", "戒备")

/** 心情档次 → 图例文案（复用附近的人的心情词条）。 */
internal fun wxMapMoodLabelRes(mood: String): Int = when (mood) {
    "愉悦" -> R.string.wx_nearby_mood_joy
    "低落" -> R.string.wx_nearby_mood_low
    "烦躁" -> R.string.wx_nearby_mood_annoy
    "戒备" -> R.string.wx_nearby_mood_guard
    else -> R.string.wx_nearby_mood_calm
}

/**
 * 地图左下角的心情图例：解释头像外圈颜色。
 * 十期：默认收成五个色点的小药丸（不再常驻占一排），点一下展开文字、再点收回。
 */
@Composable
private fun WxMapMoodLegend(mc: WxMapColors, modifier: Modifier = Modifier) {
    var expanded by remember { mutableStateOf(false) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (expanded) 7.dp else 5.dp),
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable { expanded = !expanded }
            .background(Wx.bg2.copy(alpha = 0.92f), RoundedCornerShape(10.dp))
            .border(1.dp, Wx.line, RoundedCornerShape(10.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        for (mood in WX_MAP_LEGEND_MOODS) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(6.dp).background(wxMapMoodColor(mood, mc), CircleShape))
                if (expanded) {
                    Text(
                        stringResource(wxMapMoodLabelRes(mood)),
                        fontSize = 9.sp,
                        color = Wx.fg2,
                        modifier = Modifier.padding(start = 2.dp),
                    )
                }
            }
        }
    }
}
