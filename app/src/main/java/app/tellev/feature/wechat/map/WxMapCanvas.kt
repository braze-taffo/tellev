package app.tellev.feature.wechat.map

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.Text
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tellev.R
import app.tellev.core.wechat.WechatData
import app.tellev.core.wechat.WechatRoutine
import app.tellev.core.wechat.WX_GENDER_FEMALE
import app.tellev.core.wechat.WX_GENDER_MALE
import app.tellev.core.wechat.WxContact
import app.tellev.core.wechat.WxMapData
import app.tellev.core.wechat.WxNearbyPerson
import app.tellev.core.wechat.WxPlace
import app.tellev.core.wechat.map.WxDistrictShape
import app.tellev.core.wechat.map.WxMapLayout
import app.tellev.core.wechat.map.WxPlacedPin
import app.tellev.core.wechat.map.WxPoint
import app.tellev.feature.wechat.WxAvatar
import app.tellev.feature.wechat.WxIcon
import app.tellev.feature.wechat.WxIcNearby
import app.tellev.feature.wechat.WxMapColors
import app.tellev.feature.wechat.Wx
import app.tellev.feature.wechat.wxMapColors
import java.io.File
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

/** 捏合缩放的上下限（设计纪要任务包：0.6 ~ 3.0）。 */
internal const val WX_MAP_MIN_SCALE = 0.6f
internal const val WX_MAP_MAX_SCALE = 3.0f

internal fun wxMapClampScale(scale: Float, min: Float = WX_MAP_MIN_SCALE, max: Float = WX_MAP_MAX_SCALE): Float =
    scale.coerceIn(min, max)

/**
 * 一次手势（缩放 + 拖动）落到视口上：以手势质心为锚点——先算质心下的内容点，
 * 换新缩放后把该内容点拉回质心，再叠加拖动量。缩放被 clamp。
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
): WxMapViewState {
    val newScale = wxMapClampScale(state.scale * gestureZoom, min, max)
    val safeOld = if (state.scale <= 0f) 1f else state.scale
    val anchorX = (centroidX - state.offsetX) / safeOld
    val anchorY = (centroidY - state.offsetY) / safeOld
    return WxMapViewState(
        scale = newScale,
        offsetX = centroidX - newScale * anchorX + panX,
        offsetY = centroidY - newScale * anchorY + panY,
    )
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

/** 一个可点击目标：key 是 hit kind + id 的组合，content 坐标是内容层像素（未乘视口变换）。 */
internal data class WxMapHitTarget(
    val key: String,
    val contentX: Float,
    val contentY: Float,
    /** 命中半径（视口像素，不随缩放变小）。 */
    val radiusPx: Float,
)

/**
 * 命中检测：视口坐标转回内容坐标后，半径内找最近目标；没有就 null（空白 → 关卡片）。
 * [WxMapHitTarget.radiusPx] 定义在视口像素（手指精度不随缩放变），比较时换算回内容空间。
 */
internal fun wxMapPickTarget(
    x: Float,
    y: Float,
    width: Float,
    height: Float,
    view: WxMapViewState,
    targets: List<WxMapHitTarget>,
): WxMapHitTarget? {
    val norm = wxMapPxToNorm(x, y, width, height, view)
    val cx = norm.x * width
    val cy = norm.y * height
    val s = if (view.scale <= 0f) 1f else view.scale
    var best: WxMapHitTarget? = null
    var bestD = Float.MAX_VALUE
    for (t in targets) {
        val d = hypot(cx - t.contentX, cy - t.contentY)
        if (d <= t.radiusPx / s && d < bestD) {
            bestD = d
            best = t
        }
    }
    return best
}

/** hit key 的拼装与拆解：`place:<id>` / `fog:<region>` / `person:<key>`。 */
internal fun wxMapHitKey(kind: String, id: String): String = "$kind:$id"

internal fun wxMapHitKind(key: String): String = key.substringBefore(':', "")
internal fun wxMapHitId(key: String): String = key.substringAfter(':', "")

/** 命中半径（dp）。人物头像堆最小、雾团最大。 */
internal val WX_MAP_HIT_PLACE = 26.dp
internal val WX_MAP_HIT_PERSON = 18.dp
internal val WX_MAP_HIT_FOG = 30.dp

/**
 * 雾团药丸中心在画布对应轴上的钳位：锚点贴边时整颗药丸仍完整落在画布内
 * （中心最多挪半个药丸长）。渲染与命中检测共用这一份计算。
 */
internal fun wxMapFogPillCenterPx(anchorPx: Float, canvasLen: Float, pillLen: Float): Float {
    if (pillLen <= 0f || canvasLen <= 0f) return anchorPx
    val half = pillLen / 2f
    if (half >= canvasLen / 2f) return canvasLen / 2f
    return anchorPx.coerceIn(half, canvasLen - half)
}

// ----------------------------------------------------------------------
// 地点标签避让（纯函数：图钉几何 → 每个标签的中心偏移，JVM 可测）
// ----------------------------------------------------------------------

/** 图钉圆章半径 / 标签与圆章间隙 / 标签药丸估算高度（11sp 字 + 2dp 上下内边距）。 */
internal const val WX_MAP_PIN_RADIUS_DP = 16f
private const val WX_MAP_LABEL_GAP_DP = 2f
internal const val WX_MAP_LABEL_HEIGHT_DP = 20f

/** 默认标签中心相对图钉中心的偏移（dp）：正下方，圆章下缘 + 间隙 + 半个标签高。 */
internal val WX_MAP_LABEL_DEFAULT_CENTER: Offset =
    Offset(0f, WX_MAP_PIN_RADIUS_DP + WX_MAP_LABEL_GAP_DP + WX_MAP_LABEL_HEIGHT_DP / 2f)

/** 标签药丸估算宽度（dp）：6dp 横内边距 ×2 + 每个全角字 11dp（半角约 0.6 字宽）。 */
internal fun wxMapLabelWidthDp(text: String): Float {
    var units = 0f
    for (ch in text) units += if (ch.code <= 0x7F) 0.6f else 1f
    return 6f * 2f + 11f * units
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
): Map<String, Offset> {
    val out = LinkedHashMap<String, Offset>()
    if (places.isEmpty()) return out
    if (widthPx <= 0f || heightPx <= 0f || pxPerDp <= 0f) {
        for (p in places) out[p.placeId] = WX_MAP_LABEL_DEFAULT_CENTER
        return out
    }
    val wDp = widthPx / pxPerDp
    val hDp = heightPx / pxPerDp
    val canvasRect = WxMapLabelRect(0f, 0f, wDp, hDp)
    val anchors = places.map { Offset(it.x * wDp, it.y * hDp) }
    val obstacles = ArrayList<WxMapLabelRect>(places.size * 2)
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
        val label = labelOf(pin.placeId)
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
        out[pin.placeId] = best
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
    val obstacles = ArrayList<WxMapLabelRect>()
    for (a in anchors) {
        obstacles += WxMapLabelRect(
            a.x - WX_MAP_PIN_RADIUS_DP,
            a.y - WX_MAP_PIN_RADIUS_DP,
            a.x + WX_MAP_PIN_RADIUS_DP,
            a.y + WX_MAP_PIN_RADIUS_DP,
        )
    }
    for ((i, pin) in places.withIndex()) {
        val off = placeOffsets[pin.placeId] ?: WX_MAP_LABEL_DEFAULT_CENTER
        val cx = anchors[i].x + off.x
        val cy = anchors[i].y + off.y
        val halfW = wxMapLabelWidthDp(placeLabelOf(pin.placeId)) / 2f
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
 * [placeId] 非空 = 在本地主城该地点；否则 [region] 非空 = 在远方雾团；两者都空 = 不上图。
 */
internal data class WxMapPerson(
    val key: String,
    /** 正式联系人的 id；附近的人未转正为 null。 */
    val contactId: String?,
    val nearbyId: String?,
    val name: String,
    val avatarFile: File?,
    /** 心情档次（愉悦 / 平静 / 低落 / 烦躁 / 戒备）；null = 没有心情数据。 */
    val mood: String?,
    val statusText: String,
    val placeId: String,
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
    val bio: String = "",
)

/**
 * 把存档里的联系人 + 附近的人解析成地图上的人：联系人经 [WechatRoutine.effectivePlace]
 * 解析（剧情 / 微信标签新鲜用标签，过期或没有回落作息表）；附近的人直读字段
 * （placeId 非空用 placeId，否则 region）。
 */
internal fun wxMapResolvePeople(
    data: WechatData,
    root: File,
): List<WxMapPerson> = buildList {
    for (c in data.contacts) {
        val resolved = WechatRoutine.effectivePlace(data, c, data.nowMillis)
        val placeId = resolved?.first.orEmpty()
        val region = if (placeId.isEmpty()) resolved?.second.orEmpty().trim() else ""
        if (placeId.isEmpty() && region.isEmpty()) continue
        add(
            WxMapPerson(
                key = "contact:${c.id}",
                contactId = c.id,
                nearbyId = null,
                name = c.displayName(),
                avatarFile = wxMapAvatarFile(c.avatarPath, c.characterId, root),
                mood = null,
                statusText = "",
                placeId = placeId,
                region = region,
                friend = true,
                profile = c.relation,
                recentNotes = emptyList(),
                gender = when (c.gender) {
                    WX_GENDER_MALE -> "男"
                    WX_GENDER_FEMALE -> "女"
                    else -> ""
                },
                identity = "",
                relations = c.relation,
                bio = c.persona,
            ),
        )
    }
    for (p in data.nearbyPeople) {
        val placeId = p.placeId.trim()
        val region = if (placeId.isEmpty()) p.region.trim() else ""
        if (placeId.isEmpty() && region.isEmpty()) continue
        add(
            WxMapPerson(
                key = "nearby:${p.id}",
                contactId = p.promotedContactId,
                nearbyId = p.id,
                name = p.name,
                avatarFile = p.avatarPath?.takeIf { it.isNotBlank() }
                    ?.let { File(root, it).takeIf { f -> f.isFile } },
                mood = p.mood?.mood?.takeIf { it.isNotBlank() },
                statusText = p.statusText,
                placeId = placeId,
                region = region,
                friend = p.interacted || p.promotedContactId != null,
                profile = p.profile.identity.ifBlank { p.profile.bio }.ifBlank { p.profile.personality },
                recentNotes = p.recentNotes,
                gender = p.gender,
                identity = p.profile.identity,
                appearance = p.profile.appearance,
                figure = p.profile.figure,
                personality = p.profile.personality,
                speechStyle = p.profile.speechStyle,
                relations = p.profile.relations,
                bio = p.profile.bio,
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

/** 图钉上人物堆的归属：本地按 placeId 分组，远方按区域名分组。 */
internal fun wxMapPeopleAtPlace(people: List<WxMapPerson>, placeId: String): List<WxMapPerson> =
    people.filter { it.placeId == placeId }

internal fun wxMapPeopleInRegion(people: List<WxMapPerson>, region: String): List<WxMapPerson> =
    people.filter { it.region == region }

// ----------------------------------------------------------------------
// 配色映射（纯函数：色值都来自 WxMapColors，不出现字面量）
// ----------------------------------------------------------------------

/** 地点类型 → 图钉类别色。 */
internal fun wxMapPinColor(type: String, c: WxMapColors): Color = when (type) {
    "home" -> c.pinHome
    "work" -> c.pinWork
    "cafe" -> c.pinCafe
    "school" -> c.pinSchool
    "park" -> c.pinPark
    "hospital" -> c.pinHospital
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

/** 道路种类 → 线宽（dp）：主路宽、连接路中、小巷细（设计纪要 §14.3）。 */
internal fun wxMapRoadWidthDp(kind: String): Float = when (kind) {
    "main" -> 6.5f
    "link" -> 3.5f
    else -> 1.5f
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
@Composable
internal fun WxMapCanvas(
    map: WxMapData,
    layout: WxMapLayout,
    people: List<WxMapPerson>,
    modifier: Modifier = Modifier,
    onPlaceTap: (WxPlace) -> Unit = {},
    onFogTap: (String) -> Unit = {},
    onPersonTap: (WxMapPerson) -> Unit = {},
    onBlankTap: () -> Unit = {},
) {
    val mc = wxMapColors()
    val density = LocalDensity.current
    var view by remember { mutableStateOf(WxMapViewState()) }
    var canvasPx by remember { mutableStateOf(IntOffset(0, 0)) }

    val placesById = remember(map) { map.places.associateBy { it.id } }
    // 地点标签避让：同一张底图 + 画布尺寸下偏移固定，只在布局/尺寸变化时重算。
    val labelOffsets = remember(layout, placesById, canvasPx, density) {
        wxMapPlaceLabelOffsets(
            places = layout.places,
            labelOf = { id -> placesById[id]?.displayName.orEmpty() },
            widthPx = canvasPx.x.toFloat(),
            heightPx = canvasPx.y.toFloat(),
            pxPerDp = density.density,
        )
    }
    // 片区名避让：默认质心常压在图钉/地点标签下，按同一套障碍物挪到空处。
    val districtCenters = remember(layout, labelOffsets, placesById, canvasPx, density) {
        wxMapDistrictLabelCenters(
            districts = layout.districts,
            places = layout.places,
            placeLabelOf = { id -> placesById[id]?.displayName.orEmpty() },
            placeOffsets = labelOffsets,
            widthPx = canvasPx.x.toFloat(),
            heightPx = canvasPx.y.toFloat(),
            pxPerDp = density.density,
        )
    }
    // 雾团药丸实测尺寸：渲染贴边钳位与命中目标中心共用（尺寸出来前按锚点原位置）。
    val fogPillSizes = remember { mutableStateMapOf<String, IntSize>() }
    val fogPillSizesSnapshot = fogPillSizes.toMap()
    // 命中目标：图钉 + 每个头像 + 雾团（内容层像素 = 归一化 × 画布 + 头像堆偏移）。
    val targets = remember(layout, people, canvasPx, density, fogPillSizesSnapshot) {
        val w = canvasPx.x.toFloat()
        val h = canvasPx.y.toFloat()
        if (w <= 0f || h <= 0f) {
            emptyList()
        } else {
            buildList {
                val placeR = with(density) { WX_MAP_HIT_PLACE.toPx() }
                val personR = with(density) { WX_MAP_HIT_PERSON.toPx() }
                val fogR = with(density) { WX_MAP_HIT_FOG.toPx() }
                for (pin in layout.places) {
                    add(WxMapHitTarget(wxMapHitKey("place", pin.placeId), pin.x * w, pin.y * h, placeR))
                    for ((i, person) in wxMapPeopleAtPlace(people, pin.placeId).withIndex()) {
                        val off = wxMapStackOffsetDp(i)
                        add(
                            WxMapHitTarget(
                                wxMapHitKey("person", person.key),
                                pin.x * w + with(density) { off.x.dp.toPx() },
                                pin.y * h + with(density) { off.y.dp.toPx() },
                                personR,
                            ),
                        )
                    }
                }
                for (anchor in layout.fogAnchors) {
                    val size = fogPillSizesSnapshot[anchor.region]
                    val cx = wxMapFogPillCenterPx(anchor.cx * w, w, size?.width?.toFloat() ?: 0f)
                    val cy = wxMapFogPillCenterPx(anchor.cy * h, h, size?.height?.toFloat() ?: 0f)
                    add(WxMapHitTarget(wxMapHitKey("fog", anchor.region), cx, cy, fogR))
                    for ((i, person) in wxMapPeopleInRegion(people, anchor.region).withIndex()) {
                        val off = wxMapStackOffsetDp(i)
                        add(
                            WxMapHitTarget(
                                wxMapHitKey("person", person.key),
                                cx + with(density) { off.x.dp.toPx() },
                                cy + with(density) { off.y.dp.toPx() },
                                personR,
                            ),
                        )
                    }
                }
            }
        }
    }

    Box(
        modifier
            .fillMaxSize()
            .onSizeChanged { canvasPx = IntOffset(it.width, it.height) }
            .clipToBounds()
            .pointerInput(Unit) {
                detectTransformGestures { centroid, pan, gestureZoom, _ ->
                    view = wxMapApplyGesture(view, centroid.x, centroid.y, gestureZoom, pan.x, pan.y)
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { pos ->
                        val w = canvasPx.x.toFloat()
                        val h = canvasPx.y.toFloat()
                        val hit = if (w > 0f && h > 0f) wxMapPickTarget(pos.x, pos.y, w, h, view, targets) else null
                        if (hit == null) {
                            onBlankTap()
                            return@detectTapGestures
                        }
                        when (wxMapHitKind(hit.key)) {
                            "place" -> placesById[wxMapHitId(hit.key)]?.let(onPlaceTap) ?: onBlankTap()
                            "fog" -> onFogTap(wxMapHitId(hit.key))
                            "person" -> people.firstOrNull { it.key == wxMapHitId(hit.key) }?.let(onPersonTap)
                                ?: onBlankTap()
                            else -> onBlankTap()
                        }
                    },
                    onDoubleTap = { pos ->
                        view = wxMapApplyGesture(view, pos.x, pos.y, 1.6f, 0f, 0f)
                    },
                )
            },
    ) {
        // 变换层：底图 + 图钉三层 + 雾，全部随捏合缩放平移（左上原点，数学与命中检测一致）。
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer(
                    scaleX = view.scale,
                    scaleY = view.scale,
                    translationX = view.offsetX,
                    translationY = view.offsetY,
                    transformOrigin = TransformOrigin(0f, 0f),
                ),
        ) {
            Canvas(Modifier.fillMaxSize()) { drawBaseMap(layout, mc) }
            // 片区名（AI 给了才画；位置按避让结果落点）。
            layout.districts.forEach { d ->
                val c = districtCenters[d.name] ?: return@forEach
                WxFloatingLabel(
                    text = d.name,
                    bg = mc.labelBg,
                    fg = mc.labelFg,
                    modifier = Modifier.graphicsLayer {
                        translationX = c.x.dp.toPx() - size.width / 2f
                        translationY = c.y.dp.toPx() - size.height / 2f
                    },
                )
            }
            // 地点图钉（含人物头像堆）。
            layout.places.forEach { pin ->
                val place = placesById[pin.placeId] ?: return@forEach
                WxMapPin(
                    place = place,
                    people = wxMapPeopleAtPlace(people, pin.placeId),
                    mc = mc,
                    labelCenter = labelOffsets[pin.placeId] ?: WX_MAP_LABEL_DEFAULT_CENTER,
                    modifier = Modifier.offset {
                        IntOffset((pin.x * canvasPx.x).roundToInt(), (pin.y * canvasPx.y).roundToInt())
                    },
                )
            }
            // 「我」标记：本地地点图上，远方贴雾团（雾团药丸里已画 meHere 点）。
            if (map.myPlaceId.isNotBlank()) {
                layout.places.firstOrNull { it.placeId == map.myPlaceId }?.let { pin ->
                    WxMapMeMarker(
                        mc = mc,
                        modifier = Modifier.offset {
                            IntOffset((pin.x * canvasPx.x).roundToInt(), (pin.y * canvasPx.y).roundToInt())
                        },
                    )
                }
            }
            // 四边羽化雾带压在地图与图钉上、雾团药丸之下（贴边的雾团不能被雾带糊暗）。
            Canvas(Modifier.fillMaxSize()) { drawFogBand(mc) }
            // 雾团药丸（一远方区域一团：☁ + 区域名 + 该区域的人）；锚点贴边时整颗向内钳住。
            layout.fogAnchors.forEach { anchor ->
                WxMapFogPill(
                    region = anchor.region,
                    people = wxMapPeopleInRegion(people, anchor.region),
                    meHere = map.myPlaceId.isBlank() && map.myFogRegion == anchor.region,
                    mc = mc,
                    anchorNormX = anchor.cx,
                    anchorNormY = anchor.cy,
                    canvasWidthPx = canvasPx.x.toFloat(),
                    canvasHeightPx = canvasPx.y.toFloat(),
                    onSize = { fogPillSizes[anchor.region] = it },
                    modifier = Modifier.offset {
                        IntOffset((anchor.cx * canvasPx.x).roundToInt(), (anchor.cy * canvasPx.y).roundToInt())
                    },
                )
            }
        }

        // 右下悬浮钮：回到我的位置（重置视口；不在变换层里，不跟着缩放跑）。
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp)
                .size(44.dp)
                .background(Wx.bg2, CircleShape)
                .border(1.dp, Wx.line, CircleShape)
                .pointerInput(Unit) { detectTapGestures { view = WxMapViewState() } },
            contentAlignment = Alignment.Center,
        ) {
            WxIcon(WxIcNearby, contentDescription = stringResource(R.string.wx_map_recenter), tint = Wx.fg1, modifier = Modifier.size(20.dp))
        }
        // 左下角小图例：四类常见地点的图钉配色。
        if (layout.places.isNotEmpty()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 12.dp, bottom = 16.dp)
                    .background(Wx.bg2.copy(alpha = 0.90f), RoundedCornerShape(10.dp))
                    .border(1.dp, Wx.line, RoundedCornerShape(10.dp))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            ) {
                for (type in listOf("home", "work", "cafe", "park")) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(7.dp)
                                .background(wxMapPinColor(type, mc), CircleShape),
                        )
                        Text(
                            stringResource(wxMapTypeLabelRes(type)),
                            fontSize = 10.sp,
                            color = Wx.fg1,
                            modifier = Modifier.padding(start = 3.dp),
                        )
                    }
                }
            }
        }
        if (layout.corrected || layout.wholeFallback) {
            WxFloatingLabel(
                text = stringResource(if (layout.wholeFallback) R.string.wx_map_fallback_whole else R.string.wx_map_fallback_fixed),
                bg = mc.labelBg,
                fg = mc.labelFg,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(12.dp),
            )
        }
    }
}

// ----------------------------------------------------------------------
// 画布内的自绘小件
// ----------------------------------------------------------------------

/** 底图四件套：纸面 → 片区色块 → 公园 → 河（桥简化为路面直接压过）→ 道路（case 宽一档 + fill）。 */
private fun DrawScope.drawBaseMap(layout: WxMapLayout, mc: WxMapColors) {
    drawRect(mc.paper)
    // 片区色块 + 细描边。
    for (d in layout.districts) {
        val path = wxMapPolygonPath(d.polygon, size.width, size.height)
        drawPath(path, mc.block)
        drawPath(path, mc.blockLine, style = Stroke(1.dp.toPx()))
    }
    // 公园：圆角绿地 + 小树点。
    for (p in layout.parks) {
        val center = Offset(p.center.x * size.width, p.center.y * size.height)
        drawCircle(mc.park, p.radius * size.width, center)
        if (p.outline.isNotEmpty()) {
            drawPath(
                wxMapPolygonPath(p.outline, size.width, size.height),
                mc.parkTree,
                alpha = 0.6f,
                style = Stroke(1.dp.toPx()),
            )
        }
        // 小树点按确定性位置撒几颗（不引入随机，重算不跳）。
        for (i in 0 until 4) {
            val angle = i * 1.7f
            val rr = p.radius * size.width * 0.5f
            drawCircle(
                mc.parkTree,
                2.dp.toPx(),
                Offset(center.x + rr * kotlin.math.cos(angle), center.y + rr * kotlin.math.sin(angle)),
            )
        }
    }
    // 河：岸线宽一档，再压水色；交点处道路后画自然成桥。
    layout.river?.let { river ->
        val width = (river.width * size.width).coerceAtLeast(2.dp.toPx())
        val path = wxMapPolylinePath(river.points, size.width, size.height)
        drawPath(path, mc.waterEdge, style = Stroke(width + 2.dp.toPx(), cap = StrokeCap.Round))
        drawPath(path, mc.water, style = Stroke(width, cap = StrokeCap.Round))
    }
    // 道路：先全量画描边层，再全量画路面，接缝不留痕。
    for (road in layout.roads) {
        val path = wxMapPolylinePath(road.points, size.width, size.height)
        val w = wxMapRoadWidthDp(road.kind).dp.toPx()
        drawPath(path, mc.roadCase, style = Stroke(w + 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
    for (road in layout.roads) {
        val path = wxMapPolylinePath(road.points, size.width, size.height)
        val w = wxMapRoadWidthDp(road.kind).dp.toPx()
        drawPath(path, mc.roadFill, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** 四边羽化雾带：两层半透明矩形近似羽化（内层淡、外层浓）。 */
private fun DrawScope.drawFogBand(mc: WxMapColors) {
    val fog = mc.fog
    val deep = fog.copy(alpha = (fog.alpha + 0.35f).coerceAtMost(1f))
    val thin = size.height * 0.10f
    val wide = size.height * 0.05f
    val thinX = size.width * 0.10f
    // 内层淡。
    drawRect(Brush.verticalGradient(0f to fog, 1f to Color.Transparent, startY = 0f, endY = thin))
    drawRect(Brush.verticalGradient(0f to Color.Transparent, 1f to fog, startY = size.height - thin, endY = size.height))
    drawRect(Brush.horizontalGradient(0f to fog, 1f to Color.Transparent, startX = 0f, endX = thinX))
    drawRect(Brush.horizontalGradient(0f to Color.Transparent, 1f to fog, startX = size.width - thinX, endX = size.width))
    // 外层浓。
    drawRect(Brush.verticalGradient(0f to deep, 1f to Color.Transparent, startY = 0f, endY = wide))
    drawRect(Brush.verticalGradient(0f to Color.Transparent, 1f to deep, startY = size.height - wide, endY = size.height))
    drawRect(Brush.horizontalGradient(0f to deep, 1f to Color.Transparent, startX = 0f, endX = wide))
    drawRect(Brush.horizontalGradient(0f to Color.Transparent, 1f to deep, startX = size.width - wide, endX = size.width))
}

/** 折线 / 多边形路径：归一化点列 → 像素 Path。 */
private fun wxMapPolylinePath(points: List<WxPoint>, w: Float, h: Float): Path = Path().apply {
    points.forEachIndexed { i, p ->
        val x = p.x * w
        val y = p.y * h
        if (i == 0) moveTo(x, y) else lineTo(x, y)
    }
}

private fun wxMapPolygonPath(points: List<WxPoint>, w: Float, h: Float): Path = wxMapPolylinePath(points, w, h).apply { close() }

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

/**
 * 人物头像堆第 i 个头像中心相对锚点（图钉 / 雾团锚点）的偏移（dp 值，正 y 向下）：
 * 贴右上角一排，往右排开——渲染与命中检测共用这一份偏移。
 */
internal fun wxMapStackOffsetDp(index: Int): Offset = Offset(14f + index * 15f, -14f)

// ----------------------------------------------------------------------
// 图钉三层（Compose 件，画在变换层里）
// ----------------------------------------------------------------------

/**
 * 地点图钉：32dp 白底圆章 + 类别色点 + 名字标签药丸；人物头像堆贴右上。
 * [labelCenter] 是标签中心相对锚点的偏移（dp），由 [wxMapPlaceLabelOffsets] 避让算出。
 */
@Composable
private fun WxMapPin(
    place: WxPlace,
    people: List<WxMapPerson>,
    mc: WxMapColors,
    labelCenter: Offset = WX_MAP_LABEL_DEFAULT_CENTER,
    modifier: Modifier = Modifier,
) {
    Box(modifier) {
        // 圆章中心落在锚点。
        Box(
            Modifier
                .size(32.dp)
                .graphicsLayer {
                    translationX = -size.width / 2f
                    translationY = -size.height / 2f
                }
                .background(mc.pinBg, CircleShape)
                .border(1.dp, mc.blockLine, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(12.dp)
                    .background(wxMapPinColor(place.type, mc), CircleShape),
            )
        }
        // 名字标签：按避让偏移落位（中心对齐）。
        WxFloatingLabel(
            text = place.displayName,
            bg = mc.labelBg,
            fg = mc.labelFg,
            modifier = Modifier.graphicsLayer {
                translationX = labelCenter.x.dp.toPx() - size.width / 2f
                translationY = labelCenter.y.dp.toPx() - size.height / 2f
            },
        )
        // 人物头像堆：最多露 2 个，多的进 +N；每个头像 = 环描边（好友实线 / 未互动虚线）+ 心情点。
        people.take(2).forEachIndexed { i, person ->
            val off = wxMapStackOffsetDp(i)
            WxMapPersonAvatar(
                person = person,
                mc = mc,
                modifier = Modifier.offset { IntOffset(off.x.dp.roundToPx(), off.y.dp.roundToPx()) },
            )
        }
        if (people.size > 2) {
            val off = wxMapStackOffsetDp(2)
            WxFloatingLabel(
                text = stringResource(R.string.wx_map_more_people, people.size - 2),
                bg = mc.labelBg,
                fg = mc.labelFg,
                modifier = Modifier.offset { IntOffset(off.x.dp.roundToPx(), off.y.dp.roundToPx()) },
            )
        }
    }
}

/** 24dp 圆头像 + 关系描边环 + 右下心情色点。 */
@Composable
private fun WxMapPersonAvatar(person: WxMapPerson, mc: WxMapColors, modifier: Modifier = Modifier) {
    val ring = if (person.friend) mc.pinWork else mc.labelFg
    Box(modifier.size(24.dp)) {
        WxAvatar(
            file = person.avatarFile,
            name = person.name,
            size = 22.dp,
            corner = 11.dp,
            modifier = Modifier
                .align(Alignment.Center)
                .drawBehind {
                    val stroke = 1.5.dp.toPx()
                    drawCircle(
                        ring,
                        radius = size.minDimension / 2f - stroke / 2f,
                        style = Stroke(
                            width = stroke,
                            // 未互动的附近的人虚线描边；正式好友实线。
                            pathEffect = if (person.friend) {
                                null
                            } else {
                                PathEffect.dashPathEffect(floatArrayOf(4f, 3f))
                            },
                        ),
                    )
                },
        )
        Box(
            Modifier
                .align(Alignment.BottomEnd)
                .size(8.dp)
                .background(wxMapMoodColor(person.mood, mc), CircleShape),
        )
    }
}

/** 「我」的位置：品牌色圆点 + 描边 + 呼吸光环。 */
@Composable
private fun WxMapMeMarker(mc: WxMapColors, modifier: Modifier = Modifier) {
    val breath by rememberInfiniteTransition(label = "wx-map-me").animateFloat(
        initialValue = 0.12f,
        targetValue = 0.45f,
        animationSpec = infiniteRepeatable(tween(1600, easing = LinearEasing), RepeatMode.Reverse),
        label = "wx-map-me-alpha",
    )
    Box(
        modifier
            .size(28.dp)
            // 锚点是圆心：整体往回挪半格。
            .graphicsLayer {
                translationX = -size.width / 2f
                translationY = -size.height / 2f
            }
            .drawBehind {
                drawCircle(mc.meDot.copy(alpha = breath), radius = size.minDimension / 2f)
                drawCircle(mc.meDot, radius = 5.dp.toPx())
                drawCircle(mc.pinBg, radius = 5.dp.toPx(), style = Stroke(2.dp.toPx()))
            },
    )
}

/** 雾团药丸：☁ 云记号 + 区域名 + 该区域人物头像堆；「我」在远方时多一个 meDot。 */
@Composable
private fun WxMapFogPill(
    region: String,
    people: List<WxMapPerson>,
    meHere: Boolean,
    mc: WxMapColors,
    anchorNormX: Float,
    anchorNormY: Float,
    canvasWidthPx: Float,
    canvasHeightPx: Float,
    onSize: (IntSize) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier.onSizeChanged { onSize(IntSize(it.width, it.height)) }) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .graphicsLayer {
                    // 锚点在画布边带上时把整颗药丸往画布内钳，避免被裁掉一半。
                    val anchorX = anchorNormX * canvasWidthPx
                    val anchorY = anchorNormY * canvasHeightPx
                    val centerX = wxMapFogPillCenterPx(anchorX, canvasWidthPx, size.width)
                    val centerY = wxMapFogPillCenterPx(anchorY, canvasHeightPx, size.height)
                    translationX = centerX - anchorX - size.width / 2f
                    translationY = centerY - anchorY - size.height / 2f
                }
                .background(mc.fog, RoundedCornerShape(14.dp))
                .border(1.dp, mc.blockLine, RoundedCornerShape(14.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            WxCloudGlyph(color = mc.labelFg)
            Text(
                region,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = mc.labelFg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 4.dp),
            )
            if (meHere) {
                Box(
                    Modifier
                        .padding(start = 6.dp)
                        .size(8.dp)
                        .background(mc.meDot, CircleShape),
                )
            }
            // 头像堆最多露 2 个，多的进 +N。
            people.take(2).forEachIndexed { i, person ->
                val off = wxMapStackOffsetDp(i)
                WxMapPersonAvatar(
                    person = person,
                    mc = mc,
                    modifier = Modifier.offset { IntOffset(off.x.dp.roundToPx(), off.y.dp.roundToPx()) },
                )
            }
            if (people.size > 2) {
                Text(
                    stringResource(R.string.wx_map_more_people, people.size - 2),
                    fontSize = 11.sp,
                    color = mc.labelFg,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }
        }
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
private fun WxFloatingLabel(text: String, bg: Color, fg: Color, modifier: Modifier = Modifier) {
    Box(
        modifier
            .background(bg, RoundedCornerShape(8.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(text, fontSize = 11.sp, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
