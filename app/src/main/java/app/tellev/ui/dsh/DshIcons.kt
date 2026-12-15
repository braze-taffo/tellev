package app.tellev.ui.dsh

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

object DshIcons {
    /** 数据库圆柱，用于模型选择。 */
    val Database: ImageVector by lazy {
        ImageVector.Builder(
            name = "DshDatabase",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // 圆柱轮廓：顶椭圆 + 两侧竖线 + 底弧。
                moveTo(12f, 3f)
                curveTo(7.6f, 3f, 4f, 4.1f, 4f, 5.5f)
                verticalLineToRelative(13f)
                curveTo(4f, 19.9f, 7.6f, 21f, 12f, 21f)
                curveToRelative(4.4f, 0f, 8f, -1.1f, 8f, -2.5f)
                verticalLineToRelative(-13f)
                curveTo(20f, 4.1f, 16.4f, 3f, 12f, 3f)
                close()
                // 中间分隔弧（顶层数据带）。
                moveTo(4f, 9f)
                curveTo(4f, 10.4f, 7.6f, 11.5f, 12f, 11.5f)
                curveToRelative(4.4f, 0f, 8f, -1.1f, 8f, -2.5f)
            }
        }.build()
    }

    /** 删除（tabler trash 语义，会话行），圆头描边，替代 Material 填充图标。 */
    val Trash: ImageVector by lazy {
        ImageVector.Builder(
            name = "DshTrash",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // M4 7h16
                moveTo(4f, 7f)
                horizontalLineToRelative(16f)
                // M10 11v6 / M14 11v6
                moveTo(10f, 11f)
                verticalLineToRelative(6f)
                moveTo(14f, 11f)
                verticalLineToRelative(6f)
                // M6 7v12a2 2 0 0 0 2 2h8a2 2 0 0 0 2-2V7
                moveTo(6f, 7f)
                verticalLineToRelative(12f)
                arcTo(2f, 2f, 0f, false, false, 8f, 21f)
                horizontalLineToRelative(8f)
                arcTo(2f, 2f, 0f, false, false, 18f, 19f)
                verticalLineTo(7f)
                // M9 7V5a1 1 0 0 1 1-1h4a1 1 0 0 1 1 1v2
                moveTo(9f, 7f)
                verticalLineTo(5f)
                arcTo(1f, 1f, 0f, false, true, 10f, 4f)
                horizontalLineToRelative(4f)
                arcTo(1f, 1f, 0f, false, true, 15f, 5f)
                verticalLineTo(7f)
            }
        }.build()
    }

    /** Lucide 描边图标：SVG 路径串直接解析，2px 圆头描边，跟随 Icon tint。 */
    private fun lucide(name: String, vararg paths: String): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            paths.forEach { data ->
                addPath(
                    pathData = PathParser().parsePathString(data).toNodes(),
                    stroke = SolidColor(Color.Black),
                    strokeLineWidth = 2f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                )
            }
        }.build()

    /** 回形针（Lucide paperclip）：输入区文件入口，点按直接唤起系统文件选择器。 */
    val Paperclip: ImageVector by lazy {
        lucide(
            "DshPaperclip",
            "m21.44 11.05-9.19 9.19a6 6 0 0 1-8.49-8.49l8.57-8.57A4 4 0 1 1 18 8.84l-8.59 8.57a2 2 0 0 1-2.83-2.83l8.49-8.48",
        )
    }

    /** 关闭（Lucide x）：附件条移除键。 */
    val Close: ImageVector by lazy { lucide("DshClose", "M18 6 6 18", "m6 6 12 12") }
}
