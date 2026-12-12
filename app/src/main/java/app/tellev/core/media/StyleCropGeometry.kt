package app.tellev.core.media

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 风格图裁剪选框几何（plugin computeCropResize 系列的纯函数移植，core 不依赖 Compose/Android，
 * 单位一律为显示像素）。dir 为 "nw"/"n"/"ne"/"e"/"se"/"s"/"sw"/"w"（把手）或 "move"（框内拖动）；
 * aspectLocked=true 即 1:1，只接受四角把手并锁定正方形。
 */

/** 选框最小边（plugin STYLE_CROP_MIN）。 */
const val STYLE_CROP_MIN: Float = 24f

/** 显示坐标系的选框。 */
data class CropRect(val x: Float, val y: Float, val w: Float, val h: Float)

/** 位图像素坐标系下的裁剪窗口（已钳到边界）。 */
data class CropPixels(val sx: Int, val sy: Int, val sw: Int, val sh: Int)

private val CORNERS = listOf("nw", "ne", "sw", "se")
private val EDGES = listOf("n", "e", "s", "w")

/** 选框中心位置（把手命中测试用）。 */
private fun CropRect.cx(): Float = x + w / 2f

private fun CropRect.cy(): Float = y + h / 2f

/** 初始选框：居中的 80% 正方形（plugin openStyleImageCrop img.onload）。 */
fun initialRect(width: Float, height: Float): CropRect {
    val s = min(width, height) * 0.8f
    return CropRect((width - s) / 2f, (height - s) / 2f, s, s)
}

/**
 * 命中测试：返回拖动方向。把手（1:1 时只有四角）优先，框内回退 "move"，框外为 null。
 * [radius] 为触摸半径（px），大于视觉把手半径。
 */
fun hitHandle(px: Float, py: Float, rect: CropRect, radius: Float, aspectLocked: Boolean): String? {
    val dirs = if (aspectLocked) CORNERS else CORNERS + EDGES
    for (dir in dirs) {
        val hx = when (dir) {
            "nw" -> rect.x
            "ne", "e", "se" -> rect.x + rect.w
            else -> rect.cx()
        }
        val hy = when (dir) {
            "nw", "n", "ne" -> rect.y
            "sw", "s", "se" -> rect.y + rect.h
            else -> rect.cy()
        }
        val dx = px - hx
        val dy = py - hy
        if (dx * dx + dy * dy <= radius * radius) return dir
    }
    val insideX = px >= rect.x && px <= rect.x + rect.w
    val insideY = py >= rect.y && py <= rect.y + rect.h
    return if (insideX && insideY) "move" else null
}

/**
 * 由起点选框 + 方向/位移算新选框（plugin computeCropResize 逐行移植）。
 * "move" 平移不越界；1:1 只走四角、以 |dx|/|dy| 大者定边长并按未越界方向钳制（对角充当锚点）；
 * 自由比例每个方向位独立调自己那条边，[STYLE_CROP_MIN] 防对边穿过。
 */
fun computeCropResize(start: CropRect, dir: String, dx: Float, dy: Float, w: Float, h: Float, aspectLocked: Boolean): CropRect {
    if (dir == "move") {
        return CropRect(
            (start.x + dx).coerceIn(0f, maxOf(0f, w - start.w)),
            (start.y + dy).coerceIn(0f, maxOf(0f, h - start.h)),
            start.w,
            start.h,
        )
    }
    if (aspectLocked) {
        var s = start.w
        if (dir == "se") s = start.w + max(dx, dy)
        else if (dir == "nw") s = start.w - max(dx, dy)
        else if (dir == "ne") s = start.w + max(dx, -dy)
        else if (dir == "sw") s = start.w + max(-dx, dy)
        // 越界钳制：拖出图片边界的方向停住，对角保持不动
        if (dir.contains('e')) s = min(s, w - start.x)
        if (dir.contains('w')) s = min(s, start.x + start.w)
        if (dir.contains('s')) s = min(s, h - start.y)
        if (dir.contains('n')) s = min(s, start.y + start.h)
        s = max(s, STYLE_CROP_MIN)
        val x = if (dir.contains('w')) start.x + start.w - s else start.x
        val y = if (dir.contains('n')) start.y + start.h - s else start.y
        return CropRect(x, y, s, s)
    }
    // 自由比例：每条边独立调，MIN 防对边穿过
    var r = start
    if (dir.contains('e')) r = r.copy(w = (start.w + dx).coerceIn(STYLE_CROP_MIN, maxOf(STYLE_CROP_MIN, w - start.x)))
    if (dir.contains('s')) r = r.copy(h = (start.h + dy).coerceIn(STYLE_CROP_MIN, maxOf(STYLE_CROP_MIN, h - start.y)))
    if (dir.contains('w')) {
        val x = (start.x + dx).coerceIn(0f, maxOf(0f, start.x + start.w - STYLE_CROP_MIN))
        r = r.copy(x = x, w = start.x + start.w - x)
    }
    if (dir.contains('n')) {
        val y = (start.y + dy).coerceIn(0f, maxOf(0f, start.y + start.h - STYLE_CROP_MIN))
        r = r.copy(y = y, h = start.y + start.h - y)
    }
    return r
}

/**
 * 比例切到 1:1 时选框就地归正（plugin setStyleCropAspect）：短边为边长、钳进边界、左上角锚定。
 */
fun normalizeSquare(rect: CropRect, w: Float, h: Float): CropRect {
    val s = min(rect.w, rect.h).coerceIn(STYLE_CROP_MIN, max(STYLE_CROP_MIN, min(w, h)))
    return CropRect(
        rect.x.coerceIn(0f, maxOf(0f, w - s)),
        rect.y.coerceIn(0f, maxOf(0f, h - s)),
        s,
        s,
    )
}

/**
 * 显示坐标选框 → 位图像素裁剪窗口（plugin applyStyleCrop 的映射）：按显示/位图比例放大后
 * 钳到边界，宽高至少 1px。
 */
fun toBitmapPixels(rect: CropRect, bitmapWidth: Int, bitmapHeight: Int, displayWidth: Float, displayHeight: Float): CropPixels {
    if (bitmapWidth <= 0 || bitmapHeight <= 0 || displayWidth <= 0f || displayHeight <= 0f) {
        return CropPixels(0, 0, 1, 1)
    }
    val sx = (rect.x * bitmapWidth / displayWidth).roundToInt().coerceIn(0, bitmapWidth - 1)
    val sy = (rect.y * bitmapHeight / displayHeight).roundToInt().coerceIn(0, bitmapHeight - 1)
    val sw = max(1, min((rect.w * bitmapWidth / displayWidth).roundToInt(), bitmapWidth - sx))
    val sh = max(1, min((rect.h * bitmapHeight / displayHeight).roundToInt(), bitmapHeight - sy))
    return CropPixels(sx, sy, sw, sh)
}
