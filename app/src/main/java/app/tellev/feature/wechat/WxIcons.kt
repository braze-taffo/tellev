package app.tellev.feature.wechat

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathNode
import androidx.compose.ui.graphics.vector.addPathNodes

/**
 * 微信风格线性图标，按名称取用，颜色一律由调用方的 tint 决定。
 *
 * 路径数据来自 WeUI Icon v1.0.0（https://github.com/weui/weui-icon），MIT License：
 *
 * Copyright 2020 Tencent, Inc.
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 * THE SOFTWARE.
 */

/**
 * 24×24 视口的图标数据，由 [WxIcon] 组件绘制（不要包成 ImageVector）：
 * 程序化 ImageVector 的 `pathFillType` 在部分 Compose 版本被忽略，镂空失效、
 * 轮廓图标渲染成实心；[Path.setFillType] 在渲染层始终生效。
 *
 * fillType 用 EvenOdd：WeUI 官方 CSS 里每个 path 都显式声明
 * `fill-rule='evenodd'`（weui-icon.css），必须照抄。
 */
class WxIconData(
    val source: String,
    pathStrings: List<String>,
    private val translationX: Float = 0f,
    private val fillType: PathFillType = PathFillType.EvenOdd,
    /** > 0 = 线框图标（按该宽度描边，不填充）；0 = 实心填充（WeUI 惯例）。 */
    private val strokeWidth: Float = 0f,
) {
    private val paths: List<Path> = pathStrings.map { str ->
        Path().apply {
            fillType = this@WxIconData.fillType
            replayPath(addPathNodes(normalizeArcFlags(str)), this)
        }
    }

    /** 描边样式（线框图标）或填充；构造期算好，绘制热路径不再新建对象。 */
    private val style = if (strokeWidth > 0f) {
        Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
    } else {
        Fill
    }

    /** 在任意 DrawScope 里按 24×24 视口坐标画出图标（调用方先 scale 到目标尺寸）。 */
    fun draw(scope: DrawScope, color: Color) {
        paths.forEach { path ->
            if (translationX != 0f) {
                scope.translate(translationX, 0f) { scope.drawPath(path, color, style = style) }
            } else {
                scope.drawPath(path, color, style = style)
            }
        }
    }

    override fun toString(): String = "WxIconData($source)"
}

/**
 * compose 的 `addPathNodes` 对紧贴的 SVG arc flag 解析有 bug：
 * `a8.8 8.8 0 100-17.6` 两条弧被并成一条且 large/sweep 取错值；
 * `A2.803 2.803 0 007.7 7` 整条弧命令被静默丢弃（实测探针验证）。
 * 这里把 arc 命令的字段逐个读出、强制用空格分隔后重拼，其余命令原样拷贝。
 */
private fun normalizeArcFlags(d: String): String {
    if (!d.contains('a') && !d.contains('A')) return d
    val out = StringBuilder(d.length + 16)
    var i = 0
    var cmd = ' '
    fun isSep(c: Char) = c.isWhitespace() || c == ','
    fun skipSep() { while (i < d.length && isSep(d[i])) i++ }

    /** 读一个数字字段追加到 out（前面补空格），没有数字时返回 false。 */
    fun number(): Boolean {
        skipSep()
        if (i >= d.length) return false
        val c = d[i]
        if (c != '+' && c != '-' && c != '.' && !c.isDigit()) return false
        out.append(' ')
        if (c == '+' || c == '-') { out.append(c); i++ }
        while (i < d.length && (d[i].isDigit() || d[i] == '.')) { out.append(d[i]); i++ }
        if (i < d.length && (d[i] == 'e' || d[i] == 'E')) {
            out.append('E'); i++
            if (i < d.length && (d[i] == '+' || d[i] == '-')) { out.append(d[i]); i++ }
            while (i < d.length && d[i].isDigit()) { out.append(d[i]); i++ }
        }
        return true
    }
    while (i < d.length) {
        val c = d[i]
        if (c.isLetter()) { cmd = c; out.append(c); i++; continue }
        if (cmd.lowercaseChar() != 'a') { out.append(c); i++; continue }
        // arc: rx ry rot large sweep x y（同一命令可携带多组参数）
        while (true) {
            if (!number()) break // rx
            if (!number()) break // ry
            if (!number()) break // x-axis-rotation
            skipSep()
            if (i >= d.length || !d[i].isDigit()) break
            out.append(' ').append(d[i]); i++ // large-arc-flag：单字符
            skipSep()
            if (i >= d.length || !d[i].isDigit()) break
            out.append(' ').append(d[i]); i++ // sweep-flag：单字符
            if (!number()) break // x
            if (!number()) break // y
            skipSep()
            if (i >= d.length || d[i].isLetter() ||
                !(d[i].isDigit() || d[i] == '+' || d[i] == '-' || d[i] == '.')
            ) break
        }
    }
    return out.toString()
}

/**
 * 按 SVG 路径规范把 [PathNode] 序列重放到 [Path]。
 * 不用官方 `toPath`：它在 `z` 闭合后接相对命令时没有把 currentPoint 重置回
 * 子路径起点，`zm0 1.2` 这类子路径会整体错位（实测：发现图标画成错位双圆团）。
 * 这里自己维护 current / subpathStart / lastControl（S/T 的反射语义）。
 */
private fun replayPath(nodes: List<PathNode>, target: Path) {
    var current = Offset.Zero
    var subpathStart = Offset.Zero
    var lastControl: Offset? = null
    fun move(x: Float, y: Float) {
        target.moveTo(x, y)
        current = Offset(x, y)
        subpathStart = current
        lastControl = null
    }
    fun line(x: Float, y: Float) {
        target.lineTo(x, y)
        current = Offset(x, y)
        lastControl = null
    }
    fun curve(c1: Offset, c2: Offset, end: Offset) {
        target.cubicTo(c1.x, c1.y, c2.x, c2.y, end.x, end.y)
        current = end
        lastControl = c2
    }
    fun quad(c1: Offset, end: Offset) {
        target.quadraticBezierTo(c1.x, c1.y, end.x, end.y)
        current = end
        lastControl = c1
    }

    /**
     * SVG 端点弧（W3C 规范附录 F）→ compose 的 arcTo(Rect, 起角°, 扫角°, forceMoveTo)。
     * 注意 arcTo 的角度单位是「度」；传弧度会把整圆画成 6.28° 的碎片。
     */
    fun arc(rxIn: Float, ryIn: Float, thetaDeg: Float, largeArc: Boolean, sweep: Boolean, end: Offset) {
        if (rxIn == 0f || ryIn == 0f) {
            line(end.x, end.y)
            return
        }
        var rx = kotlin.math.abs(rxIn)
        var ry = kotlin.math.abs(ryIn)
        val theta = Math.toRadians(thetaDeg.toDouble())
        val cosT = kotlin.math.cos(theta).toFloat()
        val sinT = kotlin.math.sin(theta).toFloat()
        val dx2 = (current.x - end.x) / 2f
        val dy2 = (current.y - end.y) / 2f
        val x1p = cosT * dx2 + sinT * dy2
        val y1p = -sinT * dx2 + cosT * dy2
        var rx2 = rx * rx
        var ry2 = ry * ry
        val px = x1p * x1p
        val py = y1p * y1p
        val radiusScale = px / rx2 + py / ry2
        if (radiusScale > 1f) {
            val s = kotlin.math.sqrt(radiusScale)
            rx *= s
            ry *= s
            rx2 = rx * rx
            ry2 = ry * ry
        }
        val sign = if (largeArc != sweep) 1f else -1f
        val numerator = rx2 * ry2 - rx2 * py - ry2 * px
        val denom = rx2 * py + ry2 * px
        val co = sign * kotlin.math.sqrt((numerator / denom).coerceAtLeast(0f))
        val cxp = co * rx * y1p / ry
        val cyp = -co * ry * x1p / rx
        val cx = cosT * cxp - sinT * cyp + (current.x + end.x) / 2f
        val cy = sinT * cxp + cosT * cyp + (current.y + end.y) / 2f

        fun angle(ux: Float, uy: Float, vx: Float, vy: Float): Float {
            val dot = ux * vx + uy * vy
            val len = kotlin.math.sqrt((ux * ux + uy * uy) * (vx * vx + vy * vy))
            var a = kotlin.math.acos((dot / len).coerceIn(-1f, 1f))
            if (ux * vy - uy * vx < 0) a = -a
            return a
        }
        val ux = (x1p - cxp) / rx
        val uy = (y1p - cyp) / ry
        val vx = (-x1p - cxp) / rx
        val vy = (-y1p - cyp) / ry
        val startAngle = angle(1f, 0f, ux, uy)
        var sweepAngle = angle(ux, uy, vx, vy)
        if (!sweep && sweepAngle > 0f) sweepAngle -= 2f * Math.PI.toFloat()
        if (sweep && sweepAngle < 0f) sweepAngle += 2f * Math.PI.toFloat()
        target.arcTo(
            androidx.compose.ui.geometry.Rect(cx - rx, cy - ry, cx + rx, cy + ry),
            Math.toDegrees(startAngle.toDouble()).toFloat(),
            Math.toDegrees(sweepAngle.toDouble()).toFloat(),
            forceMoveTo = false,
        )
        current = end
        lastControl = null
    }

    for (node in nodes) {
        when (node) {
            is PathNode.Close -> {
                target.close()
                current = subpathStart
                lastControl = null
            }
            is PathNode.MoveTo -> move(node.x, node.y)
            is PathNode.RelativeMoveTo -> move(current.x + node.dx, current.y + node.dy)
            is PathNode.LineTo -> line(node.x, node.y)
            is PathNode.RelativeLineTo -> line(current.x + node.dx, current.y + node.dy)
            is PathNode.HorizontalTo -> line(node.x, current.y)
            is PathNode.RelativeHorizontalTo -> line(current.x + node.dx, current.y)
            is PathNode.VerticalTo -> line(current.x, node.y)
            is PathNode.RelativeVerticalTo -> line(current.x, current.y + node.dy)
            is PathNode.CurveTo -> curve(
                Offset(node.x1, node.y1), Offset(node.x2, node.y2), Offset(node.x3, node.y3),
            )
            is PathNode.RelativeCurveTo -> curve(
                Offset(current.x + node.dx1, current.y + node.dy1),
                Offset(current.x + node.dx2, current.y + node.dy2),
                Offset(current.x + node.dx3, current.y + node.dy3),
            )
            is PathNode.ReflectiveCurveTo -> {
                val c1 = lastControl?.let { Offset(2 * current.x - it.x, 2 * current.y - it.y) } ?: current
                curve(c1, Offset(node.x1, node.y1), Offset(node.x2, node.y2))
            }
            is PathNode.RelativeReflectiveCurveTo -> {
                val c1 = lastControl?.let { Offset(2 * current.x - it.x, 2 * current.y - it.y) } ?: current
                curve(
                    c1,
                    Offset(current.x + node.dx1, current.y + node.dy1),
                    Offset(current.x + node.dx2, current.y + node.dy2),
                )
            }
            is PathNode.QuadTo -> quad(Offset(node.x1, node.y1), Offset(node.x2, node.y2))
            is PathNode.RelativeQuadTo -> quad(
                Offset(current.x + node.dx1, current.y + node.dy1),
                Offset(current.x + node.dx2, current.y + node.dy2),
            )
            is PathNode.ReflectiveQuadTo -> {
                val c1 = lastControl?.let { Offset(2 * current.x - it.x, 2 * current.y - it.y) } ?: current
                quad(c1, Offset(node.x, node.y))
            }
            is PathNode.RelativeReflectiveQuadTo -> {
                val c1 = lastControl?.let { Offset(2 * current.x - it.x, 2 * current.y - it.y) } ?: current
                quad(c1, Offset(current.x + node.dx, current.y + node.dy))
            }
            is PathNode.ArcTo -> arc(
                node.horizontalEllipseRadius, node.verticalEllipseRadius, node.theta,
                node.isMoreThanHalf, node.isPositiveArc, Offset(node.arcStartX, node.arcStartY),
            )
            is PathNode.RelativeArcTo -> arc(
                node.horizontalEllipseRadius, node.verticalEllipseRadius, node.theta,
                node.isMoreThanHalf, node.isPositiveArc,
                Offset(current.x + node.arcStartDx, current.y + node.arcStartDy),
            )
        }
    }
}

/*
 * 「微信」tab 的双气泡是原创绘制（两个带尾巴的对话气泡 + 四个圆点），不是 WeUI 素材，
 * 也没有描摹任何第三方图标；上方的 MIT 许可只覆盖本文件里其余取自 WeUI Icon 的路径。
 */
val WxIcChats: WxIconData by lazy { wxIcon("chat-double", "M2.79 12.1 A7.4 6.2 0 1 1 4.64 13.89 L2.6 16.6 Z M3.3 9 A5.9 4.7 0 1 0 15.1 9 A5.9 4.7 0 1 0 3.3 9 Z M5.35 8.6 A1.25 1.25 0 1 0 7.85 8.6 A1.25 1.25 0 1 0 5.35 8.6 Z M10.55 8.6 A1.25 1.25 0 1 0 13.05 8.6 A1.25 1.25 0 1 0 10.55 8.6 Z M18.09 21.03 A5.4 4.4 0 1 1 19.92 20.27 L22.4 22.4 Z M12.7 16.8 A3.9 2.9 0 1 0 20.5 16.8 A3.9 2.9 0 1 0 12.7 16.8 Z M13.9 16.3 A1 1 0 1 0 15.9 16.3 A1 1 0 1 0 13.9 16.3 Z M17.3 16.3 A1 1 0 1 0 19.3 16.3 A1 1 0 1 0 17.3 16.3 Z") }

val WxIcChatsFilled: WxIconData by lazy { wxIcon("chat-double-filled", "M2.79 12.1 A7.4 6.2 0 1 1 4.64 13.89 L2.6 16.6 Z M5.35 8.6 A1.25 1.25 0 1 0 7.85 8.6 A1.25 1.25 0 1 0 5.35 8.6 Z M10.55 8.6 A1.25 1.25 0 1 0 13.05 8.6 A1.25 1.25 0 1 0 10.55 8.6 Z M18.09 21.03 A5.4 4.4 0 1 1 19.92 20.27 L22.4 22.4 Z M13.9 16.3 A1 1 0 1 0 15.9 16.3 A1 1 0 1 0 13.9 16.3 Z M17.3 16.3 A1 1 0 1 0 19.3 16.3 A1 1 0 1 0 17.3 16.3 Z") }

val WxIcContacts: WxIconData by lazy { wxIcon("outlined-contacts", "M18.8 19.8v-.485c0-.229-.235-.605-.44-.705l-5.66-2.76c-1.527-.745-1.904-2.546-.81-3.843l.36-.428c.552-.654 1.05-2.014 1.05-2.868V7c0-1.545-1.254-2.8-2.8-2.8A2.803 2.803 0 007.7 7v1.71c0 .856.496 2.21 1.05 2.866l.36.429c1.097 1.299.715 3.099-.81 3.843L2.64 18.61c-.203.099-.44.479-.44.705v.485h16.6zM1 20v-.685c0-.685.498-1.483 1.114-1.784l5.66-2.762c.821-.4 1.012-1.288.42-1.99l-.362-.429C7.096 11.478 6.5 9.85 6.5 8.71V7a4 4 0 018 0v1.71c0 1.14-.6 2.773-1.332 3.642l-.361.428c-.59.699-.406 1.588.419 1.99l5.66 2.762c.615.3 1.114 1.093 1.114 1.783V20a1 1 0 01-1 1H2a1 1 0 01-1-1zm19-5.5h3v1.2h-3v-1.2zm-2-3h5v1.2h-5v-1.2zm-2-3h7v1.2h-7V8.5z") }

val WxIcContactsFilled: WxIconData by lazy { wxIcon("filled-contacts", "M1 20v-.685c0-.685.498-1.483 1.114-1.784l5.66-2.762c.821-.4 1.012-1.288.42-1.99l-.362-.429C7.096 11.478 6.5 9.85 6.5 8.71V7a4 4 0 018 0v1.71c0 1.14-.6 2.773-1.332 3.642l-.361.428c-.59.699-.406 1.588.419 1.99l5.66 2.762c.615.3 1.114 1.093 1.114 1.783V20a1 1 0 01-1 1H2a1 1 0 01-1-1zm19-5.5h3V16h-3v-1.5zm-2-3h5V13h-5v-1.5zm-2-3h7V10h-7V8.5z") }

val WxIcDiscover: WxIconData by lazy { wxIcon("outlined-discover", "M12 20.8a8.8 8.8 0 100-17.6 8.8 8.8 0 000 17.6zm0 1.2C6.477 22 2 17.523 2 12S6.477 2 12 2s10 4.477 10 10-4.477 10-10 10zm-.877-10.877l-1.856 3.61 3.61-1.856 1.856-3.61-3.61 1.856zm-.89-.89l5.891-3.03a.5.5 0 01.674.673l-3.03 5.892-5.892 3.03a.5.5 0 01-.674-.674l3.03-5.892z") }

val WxIcDiscoverFilled: WxIconData by lazy { wxIcon("filled-discover", "M12 22C6.477 22 2 17.523 2 12S6.477 2 12 2s10 4.477 10 10-4.477 10-10 10zm-1.396-11.396l-2.957 5.749 5.75-2.957 2.956-5.749-5.75 2.957z") }

val WxIcMe: WxIconData by lazy { wxIcon("outlined-me", "M20.3 19.8v-.485c0-.229-.235-.605-.44-.705l-5.66-2.76c-1.527-.745-1.904-2.546-.81-3.843l.36-.428c.552-.654 1.05-2.014 1.05-2.868V7c0-1.545-1.254-2.8-2.8-2.8A2.803 2.803 0 009.2 7v1.71c0 .856.496 2.21 1.05 2.866l.36.429c1.097 1.299.715 3.099-.81 3.843L4.14 18.61c-.203.099-.44.479-.44.705v.485h16.6zM2.5 20v-.685c0-.685.498-1.483 1.114-1.784l5.66-2.762c.821-.4 1.012-1.288.42-1.99l-.362-.429C8.596 11.478 8 9.85 8 8.71V7a4 4 0 018 0v1.71c0 1.14-.6 2.773-1.332 3.642l-.361.428c-.59.699-.406 1.588.419 1.99l5.66 2.762c.615.3 1.114 1.093 1.114 1.783V20a1 1 0 01-1 1h-17a1 1 0 01-1-1z") }

val WxIcMeFilled: WxIconData by lazy { wxIcon("filled-me", "M2.5 20v-.685c0-.685.498-1.483 1.114-1.784l5.66-2.762c.821-.4 1.012-1.288.42-1.99l-.362-.429C8.596 11.478 8 9.85 8 8.71V7a4 4 0 018 0v1.71c0 1.14-.6 2.773-1.332 3.642l-.361.428c-.59.699-.406 1.588.419 1.99l5.66 2.762c.615.3 1.114 1.093 1.114 1.783V20a1 1 0 01-1 1h-17a1 1 0 01-1-1z") }

val WxIcAdd: WxIconData by lazy { wxIcon("outlined-add", "M11.25 11.25V3.5h1.5v7.75h7.75v1.5h-7.75v7.75h-1.5v-7.75H3.5v-1.5h7.75z") }

/*
 * 地图 / 附近的人入口图标（发现页新入口，设计纪要 §15）：两张都是原创绘制，不取自 WeUI
 * 素材。地图 = 折页地图剪影，两道折痕用 EvenOdd 挖空；附近 = 定位图钉（中心圆挖空）。
 */
val WxIcMap: WxIconData by lazy {
    wxIcon(
        "outlined-map",
        "M2.5 6.4c0-.32.2-.6.5-.71L8.7 3.9c.15-.06.3-.06.45 0L14 5.8l5.7-2.1c.5-.18 1 .19 1 .72v12.4" +
            "c0 .32-.2.6-.5.71L14.4 19.9c-.15.06-.3.06-.45 0L9.6 18.1l-5.7 2.1c-.5.18-1-.19-1-.72V6.4z",
        "M8.4 5.3h1.2v12.6H8.4z",
        "M14.4 7.3h1.2v12.6h-1.2z",
    )
}

val WxIcNearby: WxIconData by lazy {
    wxIcon(
        "outlined-nearby",
        "M12 2.8a5.9 5.9 0 015.9 5.9c0 4.3-4.6 8.6-5.5 12.1a.5.5 0 01-.8 0C10.7 17.3 6.1 13 6.1 8.7A5.9 5.9 0 0112 2.8z",
        "M12 11.2a2.5 2.5 0 100-5 2.5 2.5 0 000 5z",
    )
}

val WxIcMore: WxIconData by lazy { wxIcon("outlined-more", "M6.75 12a1.75 1.75 0 11-3.5 0 1.75 1.75 0 013.5 0zM12 10.25a1.75 1.75 0 110 3.5 1.75 1.75 0 010-3.5zm7 0a1.75 1.75 0 110 3.5 1.75 1.75 0 010-3.5z") }

val WxIcSearch: WxIconData by lazy { wxIcon("outlined-search", "M16.31 15.561l4.114 4.115-.848.848-4.123-4.123a7 7 0 11.857-.84zM16.8 11a5.8 5.8 0 10-11.6 0 5.8 5.8 0 0011.6 0z") }

val WxIcBack: WxIconData by lazy { wxIcon("outlined-back", "M10 19.438L8.955 20.5l-7.666-7.79a1.02 1.02 0 010-1.42L8.955 3.5 10 4.563 2.682 12 10 19.438z", translationX = 6F) }

val WxIcClose: WxIconData by lazy { wxIcon("filled-close", "M12 10.586l5.657-5.657 1.414 1.414L13.414 12l5.657 5.657-1.414 1.414L12 13.414l-5.657 5.657-1.414-1.414L10.586 12 4.929 6.343 6.343 4.93z") }

val WxIcVoice: WxIconData by lazy { wxIcon("outlined-voice", "M12 22C6.477 22 2 17.523 2 12S6.477 2 12 2s10 4.477 10 10-4.477 10-10 10zm0-1.2a8.8 8.8 0 100-17.6 8.8 8.8 0 000 17.6zm.308-3.992A6.774 6.774 0 0014.3 12c0-1.83-.724-3.54-1.992-4.808l.849-.849A7.975 7.975 0 0115.5 12c0 2.21-.895 4.21-2.343 5.657l-.849-.849zm-1.98-1.98A3.983 3.983 0 0011.5 12a3.983 3.983 0 00-1.172-2.828l.849-.849A5.184 5.184 0 0112.7 12a5.184 5.184 0 01-1.523 3.677l-.849-.849zm-1.13-1.13L7.5 12l1.697-1.697c.434.434.703 1.034.703 1.697s-.269 1.263-.703 1.697z") }

/** 待生成语音（尚未合成进缓存）：圆环里一个向下箭头，与已可播放的 [WxIcVoice] 区分。原创绘制。 */
val WxIcVoicePending: WxIconData by lazy {
    wxIcon(
        "outlined-voice-pending",
        "M12 2.5 A9.5 9.5 0 1 1 12 21.5 A9.5 9.5 0 1 1 12 2.5 Z" +
            "M12 4.1 A7.9 7.9 0 1 0 12 19.9 A7.9 7.9 0 1 0 12 4.1 Z",
        "M11.15 6.8 H12.85 V11.7 H14.9 L12 15.3 L9.1 11.7 H11.15 Z",
    )
}

val WxIcKeyboard: WxIconData by lazy { wxIcon("outlined-keyboard", "M12 22C6.477 22 2 17.523 2 12S6.477 2 12 2s10 4.477 10 10-4.477 10-10 10zm0-1.2a8.8 8.8 0 100-17.6 8.8 8.8 0 000 17.6zM6.5 8h2v2h-2V8zm3 0h2v2h-2V8zm3 0h2v2h-2V8zm3 0h2v2h-2V8zm-9 3h2v2h-2v-2zm3 0h2v2h-2v-2zM9 15h6v2H9v-2zm3.5-4h2v2h-2v-2zm3 0h2v2h-2v-2z") }

val WxIcSticker: WxIconData by lazy { wxIcon("outlined-sticker", "M12 22C6.477 22 2 17.523 2 12S6.477 2 12 2s10 4.477 10 10-4.477 10-10 10zm0-1.2a8.8 8.8 0 100-17.6 8.8 8.8 0 000 17.6zm-6-8.3h12a6 6 0 11-12 0zm6 4.8a4.802 4.802 0 004.649-3.6H7.35A4.802 4.802 0 0012 17.3zm-3.5-6.8a1.5 1.5 0 110-3 1.5 1.5 0 010 3zm7 0a1.5 1.5 0 110-3 1.5 1.5 0 010 3z") }

val WxIcAddFriends: WxIconData by lazy { wxIcon("outlined-add-friends", "M7.832 12.35C7.096 11.478 6.5 9.85 6.5 8.71V7a4 4 0 018 0v1.71c0 1.14-.6 2.773-1.332 3.642l-.361.428c-.59.699-.406 1.588.419 1.99l5.66 2.762c.615.3 1.114 1.093 1.114 1.783v.687a1 1 0 01-1.001.998H2a.998.998 0 01-1-.998v-.687c0-.685.498-1.483 1.114-1.784l5.66-2.762c.821-.4 1.012-1.288.42-1.99l-.362-.429zM2.2 19.8h16.6v-.485c0-.229-.235-.605-.44-.705l-5.66-2.76c-1.527-.745-1.904-2.546-.81-3.843l.36-.428c.552-.654 1.05-2.014 1.05-2.868V7c0-1.545-1.254-2.8-2.8-2.8A2.803 2.803 0 007.7 7v1.71c0 .856.496 2.21 1.05 2.866l.36.429c1.097 1.299.715 3.099-.81 3.843L2.64 18.61c-.203.099-.44.479-.44.705v.485zm16.7-8.9V8h1.2v2.9H23v1.2h-2.9V15h-1.2v-2.9H16v-1.2h2.9z") }

val WxIcGroup: WxIconData by lazy { wxIcon("outlined-group-detail", "M2.2 19.8h16.6v-.485c0-.229-.235-.605-.44-.705l-5.66-2.76c-1.527-.745-1.904-2.546-.81-3.843l.36-.428c.552-.654 1.05-2.014 1.05-2.868V7c0-1.545-1.254-2.8-2.8-2.8A2.803 2.803 0 007.7 7v1.71c0 .856.496 2.21 1.05 2.866l.36.429c1.097 1.299.715 3.099-.81 3.843L2.64 18.61c-.203.099-.44.479-.44.705v.485zM13.496 4.35A3.38 3.38 0 0115 4c1.86 0 3.368 1.494 3.368 3.334v1.424c0 .95-.504 2.311-1.121 3.035l-.305.357c-.496.582-.341 1.324.353 1.659l4.767 2.3c.518.25.938.912.938 1.487v.572a.84.84 0 01-.843.832h-2.19c.022.106.033.212.033.315v.687a1 1 0 01-1.001.998H2a.998.998 0 01-1-.998v-.687c0-.685.498-1.483 1.114-1.784l5.66-2.762c.821-.4 1.012-1.288.42-1.99l-.362-.429C7.096 11.478 6.5 9.85 6.5 8.71V7c0-2.21 1.795-4 4-4a3.99 3.99 0 012.996 1.35zm.657 1.02A3.98 3.98 0 0114.5 7v1.71c0 1.14-.6 2.773-1.332 3.642l-.361.428c-.59.699-.406 1.588.419 1.99l5.66 2.762c.137.067.27.158.39.268H21.8v-.204c0-.111-.154-.354-.26-.406l-4.766-2.3c-1.401-.677-1.752-2.336-.745-3.518l.305-.358c.433-.508.834-1.593.834-2.256V7.334C17.168 6.159 16.2 5.2 15 5.2c-.3 0-.587.06-.847.17z") }

val WxIcTag: WxIconData by lazy { wxIcon("outlined-tag", "M3.207 14.207a1 1 0 010-1.414l9.5-9.5A1 1 0 0113.414 3H20a1 1 0 011 1v6.586a1 1 0 01-.293.707l-9.5 9.5a1 1 0 01-1.414 0l-6.586-6.586zM19.8 10.503V4.2h-6.303l-9.3 9.3 6.303 6.303 9.3-9.3zM16 9.5a1.5 1.5 0 110-3 1.5 1.5 0 010 3z") }

val WxIcSetting: WxIconData by lazy { wxIcon("outlined-setting", "M12.563 3.2h-1.126l-.645 2.578-.647.2a6.253 6.253 0 00-1.091.452l-.599.317-2.28-1.368-.796.797 1.368 2.28-.317.598a6.253 6.253 0 00-.453 1.091l-.199.647-2.578.645v1.126l2.578.645.2.647c.115.378.267.743.452 1.091l.317.599-1.368 2.28.797.796 2.28-1.368.598.317c.348.185.713.337 1.091.453l.647.199.645 2.578h1.126l.645-2.578.647-.2a6.253 6.253 0 001.091-.452l.599-.317 2.28 1.368.796-.797-1.368-2.28.317-.598c.185-.348.337-.713.453-1.091l.199-.647 2.578-.645v-1.126l-2.578-.645-.2-.647a6.253 6.253 0 00-.452-1.091l-.317-.599 1.368-2.28-.797-.796-2.28 1.368-.598-.317a6.253 6.253 0 00-1.091-.453l-.647-.199-.645-2.578zm2.945 2.17l1.833-1.1a1 1 0 011.221.15l1.018 1.018a1 1 0 01.15 1.221l-1.1 1.833c.22.412.4.847.54 1.3l2.073.519a1 1 0 01.757.97v1.438a1 1 0 01-.757.97l-2.073.519c-.14.453-.32.888-.54 1.3l1.1 1.833a1 1 0 01-.15 1.221l-1.018 1.018a1 1 0 01-1.221.15l-1.833-1.1c-.412.22-.847.4-1.3.54l-.519 2.073a1 1 0 01-.97.757h-1.438a1 1 0 01-.97-.757l-.519-2.073a7.453 7.453 0 01-1.3-.54l-1.833 1.1a1 1 0 01-1.221-.15L4.42 18.562a1 1 0 01-.15-1.221l1.1-1.833a7.453 7.453 0 01-.54-1.3l-2.073-.519A1 1 0 012 12.72v-1.438a1 1 0 01.757-.97l2.073-.519c.14-.453.32-.888.54-1.3L4.27 6.66a1 1 0 01.15-1.221L5.438 4.42a1 1 0 011.221-.15l1.833 1.1c.412-.22.847-.4 1.3-.54l.519-2.073A1 1 0 0111.28 2h1.438a1 1 0 01.97.757l.519 2.073c.453.14.888.32 1.3.54zM12 14.8a2.8 2.8 0 100-5.6 2.8 2.8 0 000 5.6zm0 1.2a4 4 0 110-8 4 4 0 010 8z") }

val WxIcQrCode: WxIconData by lazy { wxIcon("outlined-qr-code", "M11 19h2v2h-2v-2zm8-8h2v2h-2v-2zm-8 4h2v2h-2v-2zm4-4h2v2h-2v-2zM4 3h8a1 1 0 011 1v8a1 1 0 01-1 1H4a1 1 0 01-1-1V4a1 1 0 011-1zm.2 1.2v7.6h7.6V4.2H4.2zM7 7h2v2H7V7zm9-4h4a1 1 0 011 1v4a1 1 0 01-1 1h-4a1 1 0 01-1-1V4a1 1 0 011-1zm.2 4.8h3.6V4.2h-3.6v3.6zM16 15h4a1 1 0 011 1v4a1 1 0 01-1 1h-4a1 1 0 01-1-1v-4a1 1 0 011-1zm.2 4.8h3.6v-3.6h-3.6v3.6zM4 15h4a1 1 0 011 1v4a1 1 0 01-1 1H4a1 1 0 01-1-1v-4a1 1 0 011-1zm.2 4.8h3.6v-3.6H4.2v3.6z") }

val WxIcLink: WxIconData by lazy { wxIcon("outlined-link", "M17.657 12l-.849-.849 2.122-2.12a2.8 2.8 0 00-3.96-3.96l-3.89 3.888a2.8 2.8 0 000 3.96l-.848.849a4 4 0 010-5.657l3.89-3.89a4 4 0 015.656 5.658L17.657 12zM6.343 12l.849.849-2.122 2.12a2.8 2.8 0 003.96 3.96l3.89-3.888a2.8 2.8 0 000-3.96l.848-.849a4 4 0 010 5.657l-3.89 3.89a4 4 0 11-5.656-5.658L6.343 12z") }

val WxIcMoments: WxIconData by lazy { wxIcon("outlined-photo-wall", "M6 8V5a1 1 0 011-1h14a1 1 0 011 1v10a1 1 0 01-1 1h-3v-1.2h2.8V5.2H7.2V8H6zM3 8h14a1 1 0 011 1v10a1 1 0 01-1 1H3a1 1 0 01-1-1V9a1 1 0 011-1zm.2 1.2v9.6h13.6V9.2H3.2z") }

val WxIcFolder: WxIconData by lazy { wxIcon("outlined-folder", "M20.8 9V6.7H10.204L8.33 5.2H3.2V9h17.6zm0 1.2H3.2v8.6h17.6v-8.6zM3 4h5.75l1.875 1.5H21a1 1 0 011 1V19a1 1 0 01-1 1H3a1 1 0 01-1-1V5a1 1 0 011-1z") }

val WxIcNote: WxIconData by lazy { wxIcon("outlined-note", "M8.2 3.2v14.61H18a.8.8 0 00.8-.8V4a.8.8 0 00-.8-.8H8.2zM7 3.2H5.2v14.61H7V3.2zm11.8 15.643a1.993 1.993 0 01-.8.166H5.2V20.8H18a.8.8 0 00.8-.8v-1.157zM4 2h14a2 2 0 012 2v16a2 2 0 01-2 2H4V2z") }

/** 原创绘制：思考泡（对话泡 + 省略号），内心描写折叠标记用，与微信线描风格同构。 */
val WxIcInner: WxIconData by lazy { wxIcon(
    "outlined-inner-thought",
    // 外圈气泡（带左下尾巴）→ 内圈镂空 → 三颗实心点（落在镂空里，EvenOdd 计数后仍为实心）。
    "M12 3.5C7.3 3.5 3.6 6.5 3.6 10.3c0 2.2 1.2 4.1 3.1 5.3L5.4 20.3l4.4-3c.7.1 1.4.2 2.2.2 " +
        "4.7 0 8.4-3 8.4-6.8 0-3.9-3.7-7.2-8.4-7.2z" +
        "M12 4.8c-3.9 0-7.1 2.5-7.1 5.6 0 3.1 3.2 5.8 7.1 5.8s7.1-2.6 7.1-5.7c0-3.2-3.2-5.7-7.1-5.7z" +
        "M8.3 9.35a1.15 1.15 0 110 2.3 1.15 1.15 0 010-2.3z" +
        "M12 9.35a1.15 1.15 0 110 2.3 1.15 1.15 0 010-2.3z" +
        "M15.7 9.35a1.15 1.15 0 110 2.3 1.15 1.15 0 010-2.3z",
) }

val WxIcTime: WxIconData by lazy { wxIcon("outlined-time", "M12.6 11.503l3.891 3.891-.848.849L11.4 12V6h1.2v5.503zM12 22C6.477 22 2 17.523 2 12S6.477 2 12 2s10 4.477 10 10-4.477 10-10 10zm0-1.2a8.8 8.8 0 100-17.6 8.8 8.8 0 000 17.6z") }

val WxIcLike: WxIconData by lazy { wxIcon("outlined-like", "M19.285 12.645a3.8 3.8 0 00-5.416-5.332c-.192.192-.436.427-.732.707l-.823.775-.823-.775c-.297-.28-.54-.515-.733-.707a3.8 3.8 0 00-5.374 0c-1.468 1.469-1.485 3.844-.054 5.32l6.984 6.984 6.97-6.972zm-14.75-6.18a5 5 0 017.072 0c.182.182.418.41.707.682.288-.272.524-.5.707-.683a5 5 0 017.125 7.017l-7.125 7.126a1 1 0 01-1.414 0L4.48 13.48a5 5 0 01.055-7.017z") }

val WxIcLikeFilled: WxIconData by lazy { wxIcon("filled-like", "M4.536 5.778a5 5 0 017.07 0c.183.183.42.41.708.682.288-.272.524-.499.707-.682a5 5 0 017.125 7.016L13.02 19.92a1 1 0 01-1.414 0L4.48 12.795a5 5 0 01.055-7.017z") }

val WxIcComment: WxIconData by lazy { wxIcon("filled-comment", "M11 19l-2.293 2.293A1 1 0 017 20.586V19H3.5A1.5 1.5 0 012 17.5v-12A1.5 1.5 0 013.5 4h17A1.5 1.5 0 0122 5.5v12a1.5 1.5 0 01-1.5 1.5H11z") }

val WxIcCamera: WxIconData by lazy { wxIcon("outlined-camera", "M14.358 5.2H9.642l-2 3H3.2v10.6h17.6V8.2h-4.442l-2-3zm.374-1.2a.5.5 0 01.416.223L17 7h4a1 1 0 011 1v11a1 1 0 01-1 1H3a1 1 0 01-1-1V8a1 1 0 011-1h4l1.852-2.777A.5.5 0 019.268 4h5.464zM12 15.8a2.8 2.8 0 100-5.6 2.8 2.8 0 000 5.6zm0 1.2a4 4 0 110-8 4 4 0 010 8z") }

val WxIcRefresh: WxIconData by lazy { wxIcon("outlined-refresh", "M11.577 5.211a7.8 7.8 0 105.938 2.274l.849-.849a9 9 0 11-7.195-2.598l-1.19-1.19.85-.848 2.474 2.475a.5.5 0 010 .707l-.495.495-1.98 1.98-.848-.849 1.597-1.597z") }

val WxIcDelete: WxIconData by lazy { wxIcon("outlined-delete", "M6.774 6.4l.812 13.648a.8.8 0 00.798.752h7.232a.8.8 0 00.798-.752L17.226 6.4H6.774zm11.655 0l-.817 13.719A2 2 0 0115.616 22H8.384a2 2 0 01-1.996-1.881L5.571 6.4H3.5v-.7a.5.5 0 01.5-.5h16a.5.5 0 01.5.5v.7h-2.071zM14 3a.5.5 0 01.5.5v.7h-5v-.7A.5.5 0 0110 3h4zM9.5 9h1.2l.5 9H10l-.5-9zm3.8 0h1.2l-.5 9h-1.2l.5-9z") }

val WxIcPencil: WxIconData by lazy { wxIcon("outlined-pencil", "M14 3v1.2H4.2v15.6h15.6V10H21v10a1 1 0 01-1 1H4a1 1 0 01-1-1V4a1 1 0 011-1h10zm5.86-.254a.499.499 0 01.706 0l.706.705a.499.499 0 010 .706l-9.51 9.51-2.317 1.295a.3.3 0 01-.406-.41l1.312-2.296 9.51-9.51z") }

val WxIcLocation: WxIconData by lazy { wxIcon("outlined-location", "M12.065 21.243a.25.25 0 00-.006-.005l.006.005zm.182-.274a29.224 29.224 0 003.183-3.392c2.04-2.563 3.281-5.09 3.365-7.337a6.8 6.8 0 10-13.591 0c.085 2.247 1.327 4.774 3.366 7.337a29.224 29.224 0 003.183 3.392c.11.1.194.172.247.218.053-.046.137-.119.247-.218zm-.985 1.165S4 16.018 4 10a8 8 0 1116 0c0 6.018-7.262 12.134-7.262 12.134-.404.372-1.069.368-1.476 0zM12 12.8a2.8 2.8 0 100-5.6 2.8 2.8 0 000 5.6zm0 1.2a4 4 0 110-8 4 4 0 010 8z") }

val WxIcTransfer: WxIconData by lazy { wxIcon("outlined-transfer", "M3.2 11.2v9.6h9.6v-9.6H3.2zM10 10V3.002C10 2.456 10.449 2 11.002 2h9.996C21.544 2 22 2.449 22 3.002v9.996c0 .546-.449 1.002-1.002 1.002H14v6.998c0 .546-.449 1.002-1.002 1.002H3.002A1.007 1.007 0 012 20.998v-9.996C2 10.456 2.449 10 3.002 10H10zm1.2 0h1.798c.546 0 1.002.449 1.002 1.002V12.8h6.8V3.2h-9.6V10zm-2.255 4.697H6.781c.282.666.666 1.26 1.15 1.773a5.44 5.44 0 001.014-1.773zm2.28 0h-1.093c-.34.984-.803 1.802-1.397 2.476.724.52 1.6.904 2.65 1.136-.24.232-.55.695-.71.985-1.115-.29-2.02-.739-2.765-1.34-.79.623-1.745 1.079-2.888 1.397a6.025 6.025 0 00-.638-.991c1.108-.246 2.013-.623 2.744-1.158-.6-.695-1.064-1.528-1.44-2.505H4.543v-1.028h2.982a5.527 5.527 0 00-.34-.948l1.13-.333c.18.34.383.796.455 1.1l-.586.181h3.04v1.028zm6.326-4.06l-.43-1.367h-1.98l-.43 1.367H13.5L15.457 5h1.387l1.96 5.637h-1.253zm-1.434-4.559l-.722 2.309h1.472l-.722-2.309h-.028z") }

/** 原创绘制：红包（竖信封 + 中央封扣圆孔），「＋」面板与明细行用。 */
val WxIcRedpacket: WxIconData by lazy { wxIcon(
    "outlined-redpacket",
    // 信封主体（圆角竖矩形）→ 封口的弧形镂空 → 封扣圆孔。
    "M5 2h14a2 2 0 012 2v16a2 2 0 01-2 2H5a2 2 0 01-2-2V4a2 2 0 012-2zm0 2v2.7c2.3 1.6 4.7 2.4 7 2.4s4.7-.8 7-2.4V4H5z" +
        "M12 12.9a2.6 2.6 0 110 5.2 2.6 2.6 0 010-5.2z",
) }

/** 原创绘制：四角星（AI 代发的标识），「＋」面板用。 */
val WxIcSparkle: WxIconData by lazy { wxIcon(
    "outlined-sparkle",
    // 主星（尖角四芒）+ 右下角一颗小星，两个实心子形状。
    "M12 2l2.4 7.6L22 12l-7.6 2.4L12 22l-2.4-7.6L2 12l7.6-2.4z" +
        "M18.5 15.5l1 2.5 2.5 1-2.5 1-1 2.5-1-2.5-2.5-1 2.5-1z",
) }

/** 原创绘制：钱包（袋身 + 右侧卡口 + 扣眼圆点），「我」页钱包入口用。 */
val WxIcWallet: WxIconData by lazy { wxIcon(
    "outlined-wallet",
    // 袋身（圆角矩形）→ 右侧卡口镂空 → 卡口里的扣眼圆点（落在镂空里，EvenOdd 后仍为实心）。
    "M4 4h16a2 2 0 012 2v12a2 2 0 01-2 2H4a2 2 0 01-2-2V6a2 2 0 012-2zm10.6 4.7a1.2 1.2 0 00-1.2 1.2v4.2c0 .66.54 1.2 1.2 1.2H22V8.7h-7.4z" +
        "M20.9 12a1.4 1.4 0 11-2.8 0 1.4 1.4 0 112.8 0z",
) }

/** 视频通话：接听/挂断图标（Material Icons call / call_end，Apache-2.0；24×24 视口）。 */
val WxIcCall: WxIconData by lazy { wxIcon(
    "filled-call",
    "M6.62 10.79c1.44 2.83 3.76 5.14 6.59 6.59l2.2-2.2c.27-.27.67-.36 1.02-.24 1.12.37 2.33.57 3.57.57.55 0 1 .45 1 1V20c0 .55-.45 1-1 1-9.39 0-17-7.61-17-17 0-.55.45-1 1-1h3.5c.55 0 1 .45 1 1 0 1.25.2 2.45.57 3.57.11.35.03.74-.25 1.02l-2.2 2.2z",
) }

/** 视频通话：挂断（听筒向下）。 */
val WxIcCallEnd: WxIconData by lazy { wxIcon(
    "filled-call-end",
    "M12 9c-1.6 0-3.15.25-4.6.72v3.1c0 .39-.23.74-.56.9-.98.49-1.87 1.12-2.66 1.85-.18.18-.43.28-.7.28-.28 0-.53-.11-.71-.29L.29 13.08c-.18-.17-.29-.42-.29-.7 0-.28.11-.53.29-.71C3.34 8.78 7.46 7 12 7s8.66 1.78 11.71 4.67c.18.18.29.43.29.71 0 .28-.11.53-.29.71l-2.48 2.48c-.18.18-.43.29-.71.29-.27 0-.52-.11-.7-.28-.79-.74-1.69-1.36-2.67-1.85-.33-.16-.56-.5-.56-.9v-3.1C15.15 9.25 13.6 9 12 9z",
) }

/** 视频通话：最小化（向下小箭头，收到小窗）。 */
val WxIcMinimize: WxIconData by lazy { wxIcon(
    "filled-chevron-down",
    "M4.8 8.2 12 15.4l7.2-7.2-1.5-1.5L12 12.4 6.3 6.7z",
) }

/** 上下箭头（chevron up / alt down）。 */
val WxIcChevronUp: WxIconData by lazy { wxIcon(
    "filled-chevron-up",
    "M4.8 15.8 12 8.6l7.2 7.2-1.5 1.5L12 11.6 6.3 17.3z",
) }

val WxIcChevronDown: WxIconData by lazy { wxIcon(
    "filled-chevron-down-alt",
    "M4.8 8.2 12 15.4l7.2-7.2-1.5-1.5L12 12.4 6.3 6.7z",
) }

/** 视频通话：闭麦（麦克风，2026-12-21 通话三期右侧工具栏）。 */
val WxIcMic: WxIconData by lazy { wxIcon(
    "filled-mic",
    "M12 14.8a3.2 3.2 0 0 0 3.2-3.2V6.2a3.2 3.2 0 1 0-6.4 0v5.4a3.2 3.2 0 0 0 3.2 3.2zm6-3.2a6 6 0 0 1-12 0H4.4a7.6 7.6 0 0 0 6.8 7.56V21.6h1.6v-2.44A7.6 7.6 0 0 0 19.6 11.6z",
) }

/** 视频通话：遮挡镜头（眼睛加斜杠）。 */
val WxIcEyeOff: WxIconData by lazy { wxIcon(
    "filled-eye-off",
    "M12 5.2c-4.9 0-8.9 4.3-9.9 6.8 1 2.5 5 6.8 9.9 6.8s8.9-4.3 9.9-6.8c-1-2.5-5-6.8-9.9-6.8zm0 11.2a4.4 4.4 0 1 1 0-8.8 4.4 4.4 0 0 1 0 8.8zm0-2a2.4 2.4 0 1 0 0-4.8 2.4 2.4 0 0 0 0 4.8zM3.6 20.7l17-17 1.4 1.4-17 17z",
) }

/** 视频通话：透视开关（睁眼，与工具栏的放大镜区分：眼睛=要透视，放大镜=看透视）。 */
val WxIcEye: WxIconData by lazy { wxIcon(
    "filled-eye",
    "M12 5.2c-4.9 0-8.9 4.3-9.9 6.8 1 2.5 5 6.8 9.9 6.8s8.9-4.3 9.9-6.8c-1-2.5-5-6.8-9.9-6.8zm0 11.2a4.4 4.4 0 1 1 0-8.8 4.4 4.4 0 0 1 0 8.8zm0-2a2.4 2.4 0 1 0 0-4.8 2.4 2.4 0 0 0 0 4.8z",
) }

/** 视频通话：圆透镜显隐开关（圆环 + 实心圆点，与入口放大镜区分；2026-12-22）。 */
val WxIcLensCircle: WxIconData by lazy { wxIcon(
    "outlined-lens-circle",
    "M12 2.6a9.4 9.4 0 1 0 0 18.8 9.4 9.4 0 0 0 0-18.8zm0 1.6a7.8 7.8 0 1 1 0 15.6 7.8 7.8 0 0 1 0-15.6z" +
        "M12 8.6a3.4 3.4 0 1 0 0 6.8 3.4 3.4 0 0 0 0-6.8z",
) }

/** 视频通话：截屏（取景框 + 镜头圆点）。 */
val WxIcScreenshot: WxIconData by lazy { wxIcon(
    "filled-screenshot",
    "M4 4.6h5V6.2H5.6V9.6H4V4.6zm11 0h5v5h-1.6V6.2H15V4.6zM4 14.4h1.6v3.4H9v1.6H4v-5zm15.4 0H21v5h-5v-1.6h3.4v-3.4zM12 8.1a3.9 3.9 0 1 0 0 7.8 3.9 3.9 0 0 0 0-7.8zm0 1.6a2.3 2.3 0 1 1 0 4.6 2.3 2.3 0 0 1 0-4.6z",
) }

/** 视频通话：道具入口（礼物盒：盒盖横带 + 盒身 + 竖丝带，原创绘制；丝带镂空补实防 EvenOdd 打洞）。 */
val WxIcGift: WxIconData by lazy { wxIcon(
    "outlined-gift",
    // 盒盖横带（中间留丝带孔）→ 盒身（同留孔）→ 竖丝带矩形恰好填满两个孔并跨过盖身缝隙。
    "M3 6h18a1 1 0 011 1v1.4a1 1 0 01-1 1H3a1 1 0 01-1-1V7a1 1 0 011-1z" +
        "M10.5 6h3v3.4h-3z" +
        "M4.4 10.9h15.2a1 1 0 011 1v8.2a1 1 0 01-1 1H4.4a1 1 0 01-1-1v-8.2a1 1 0 011-1z" +
        "M10.5 10.9h3v10.2h-3z" +
        "M10.5 6h3v15.1h-3z",
) }

/** 统一构造入口（保持原命名，便于按名称取用）。 */
private fun wxIcon(
    source: String,
    vararg paths: String,
    translationX: Float = 0f,
    fillType: PathFillType = PathFillType.EvenOdd,
): WxIconData = WxIconData(source, paths.toList(), translationX, fillType)
