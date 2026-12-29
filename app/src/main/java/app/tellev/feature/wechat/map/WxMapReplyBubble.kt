package app.tellev.feature.wechat.map

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tellev.feature.wechat.Wx
import kotlin.math.hypot

/** 尾巴三顶点（屏幕 px）：尖端 + 根部两侧。 */
internal data class WxMapReplyTail(val tip: Offset, val baseA: Offset, val baseB: Offset)

/**
 * 尾巴几何（2026-12-27）：从气泡中心朝头像打线，取它与气泡边框（内缩 [inset]）的交点作根部，
 * 再向头像方向凸出 [reach]（最多到 62% 的距离，不越过头像圆心），两侧各 [baseHalf] 宽。
 * 纯函数，便于单测。
 */
internal fun wxMapReplyTailGeometry(
    width: Float,
    height: Float,
    targetX: Float,
    targetY: Float,
    inset: Float,
    reach: Float,
    baseHalf: Float,
    baseInset: Float,
): WxMapReplyTail? {
    if (width <= 2f || height <= 2f) return null
    val cx = width / 2f
    val cy = height / 2f
    val dx = targetX - cx
    val dy = targetY - cy
    val len = hypot(dx, dy)
    if (len < 1f) return null
    val tx = if (kotlin.math.abs(dx) > 0.01f) {
        (if (dx > 0f) width / 2f - inset else -(width / 2f - inset)) / dx
    } else {
        Float.MAX_VALUE
    }
    val ty = if (kotlin.math.abs(dy) > 0.01f) {
        (if (dy > 0f) height / 2f - inset else -(height / 2f - inset)) / dy
    } else {
        Float.MAX_VALUE
    }
    val s = minOf(tx, ty)
    if (s !in 0f..1f) return null
    val root = Offset(cx + dx * s, cy + dy * s)
    val ux = dx / len
    val uy = dy / len
    val reachOut = minOf(reach, len * 0.62f)
    val tip = Offset(root.x + ux * reachOut, root.y + uy * reachOut)
    val base = Offset(root.x - ux * baseInset, root.y - uy * baseInset)
    val px = -uy * baseHalf
    val py = ux * baseHalf
    return WxMapReplyTail(tip, Offset(base.x + px, base.y + py), Offset(base.x - px, base.y - py))
}

/**
 * 漫画式尾巴轮廓：从一侧根弯到尖端、再弯回另一侧根（二次贝塞尔，两侧内收），
 * 根部两点落在气泡边框内侧——填充时自然把描边「开一个口」，尾巴和气泡连成一体，
 * 不是硬贴一个三角（用户 2026-12-27「椭圆旁边加三角形」的反馈）。
 */
internal fun wxMapReplyTailPath(tail: WxMapReplyTail): Path = Path().apply {
    val mid = Offset((tail.baseA.x + tail.baseB.x) / 2f, (tail.baseA.y + tail.baseB.y) / 2f)
    val ctrlA = Offset(
        tail.baseA.x + (tail.tip.x - tail.baseA.x) * 0.35f + (mid.x - tail.baseA.x) * 0.25f,
        tail.baseA.y + (tail.tip.y - tail.baseA.y) * 0.35f + (mid.y - tail.baseA.y) * 0.25f,
    )
    val ctrlB = Offset(
        tail.baseB.x + (tail.tip.x - tail.baseB.x) * 0.35f + (mid.x - tail.baseB.x) * 0.25f,
        tail.baseB.y + (tail.tip.y - tail.baseB.y) * 0.35f + (mid.y - tail.baseB.y) * 0.25f,
    )
    moveTo(tail.baseA.x, tail.baseA.y)
    quadraticBezierTo(ctrlA.x, ctrlA.y, tail.tip.x, tail.tip.y)
    quadraticBezierTo(ctrlB.x, ctrlB.y, tail.baseB.x, tail.baseB.y)
    // 不 close：填充会隐性闭合，描边只沿两条弧走，接口处不横一道线。
}

/**
 * 未读回复气泡（2026-12-27 小说 / 漫画式）：
 * **纯白底**（暗色模式也一样）+ 深色文字 + 右上角未读红点；预览 10 字（见 [WX_MAP_REPLY_PREVIEW_CHARS]）。
 * [tailTarget] = 发送人头像中心相对气泡左上角的位置（dp）；尾巴是圆角气泡底部 / 顶部**鼓出来的一段**，
 * 两侧带弧度指向头像，和气泡共用底色、描边在接口处断开——不是三角形硬贴。
 * 外框尺寸（宽 × 26dp）由调用方按实测文本宽度定好，落位由调用方的平移负责。
 */
@Composable
internal fun WxMapReplyBubble(
    text: String,
    tailTarget: Offset? = null,
    modifier: Modifier = Modifier,
) {
    val bubbleBg = Color.White
    val ink = Color(0xFF1A1A1A)
    val line = Color(0x24000000)
    val red = Wx.red
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            val density = density
            val body = Path().apply {
                addRoundRect(
                    RoundRect(
                        Rect(0f, 0f, size.width, size.height),
                        CornerRadius(8.dp.toPx(), 8.dp.toPx()),
                    ),
                )
            }
            drawPath(body, bubbleBg)
            drawPath(body, line, style = Stroke(0.8f))
            val tail = tailTarget?.let { t ->
                wxMapReplyTailGeometry(
                    width = size.width,
                    height = size.height,
                    targetX = t.x * density,
                    targetY = t.y * density,
                    inset = 1.dp.toPx(),
                    reach = 10.dp.toPx(),
                    baseHalf = 6.5.dp.toPx(),
                    baseInset = 1.2.dp.toPx(),
                )
            }
            if (tail != null) {
                val tailPath = wxMapReplyTailPath(tail)
                // 先白填充盖住接口处的描边（尾巴与气泡连成一体），再沿尾巴外沿描回去。
                drawPath(tailPath, bubbleBg)
                drawPath(tailPath, line, style = Stroke(0.8f))
            }
        }
        Box(Modifier.padding(horizontal = WX_MAP_BUBBLE_PAD_X_DP.dp, vertical = 5.dp)) {
            Text(
                text,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Normal,
                color = ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            // 右上角未读红点（白底细环托出来）。
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 3.dp, end = 3.dp)
                    .size(7.dp)
                    .background(red, CircleShape)
                    .border(1.dp, bubbleBg, CircleShape),
            )
        }
    }
}