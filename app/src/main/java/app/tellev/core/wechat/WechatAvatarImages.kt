package app.tellev.core.wechat

import java.io.File

/**
 * AI 联系人头像的后处理：自动裁剪窗口与位图侧的裁剪落盘。窗口计算是纯函数（JVM 可测）；
 * 位图工作收在 [AvatarImageCropper] 后面，让 WechatComms 的出图链路在 JVM 单测里可跑。
 */

/** An AI avatar's square crop window, in source pixels. */
data class AvatarCropWindow(val left: Int, val top: Int, val side: Int)

/**
 * 自动裁剪窗口：边长取短边；垂直起点在高度的 5% 处（100×200 → 裁 10..110，人物靠上的
 * 构图不切头顶），水平居中。原图不比窗口高（含正方形）时不偏移，贴着顶部取。
 */
fun avatarCropWindow(width: Int, height: Int): AvatarCropWindow {
    require(width > 0 && height > 0) { "avatar source must have pixels: ${width}x$height" }
    val side = minOf(width, height)
    val left = (width - side) / 2
    val top = (height * 5 / 100).coerceAtMost(height - side)
    return AvatarCropWindow(left, top, side)
}

/**
 * The bitmap half of an AI avatar: crop [source] by [avatarCropWindow] and write a 256×256 PNG
 * (the same size the manual crop dialog outputs) to [target]. False on any failure — the
 * caller keeps the un-cropped original so the user can re-crop by hand.
 */
fun interface AvatarImageCropper {
    fun crop(source: File, target: File): Boolean
}

/** android.graphics implementation: decode downsampled to ≤1280, crop, scale, PNG. */
object AndroidAvatarImageCropper : AvatarImageCropper {

    /** Output size, matching the manual crop dialog's 256×256 PNG. */
    const val AVATAR_SIZE = 256

    override fun crop(source: File, target: File): Boolean {
        return try {
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(source.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1280) sample *= 2
            val decoded = android.graphics.BitmapFactory.decodeFile(
                source.absolutePath,
                android.graphics.BitmapFactory.Options().apply { inSampleSize = sample },
            ) ?: return false
            val window = avatarCropWindow(decoded.width, decoded.height)
            val cropped = android.graphics.Bitmap.createBitmap(
                decoded, window.left, window.top, window.side, window.side,
            )
            val scaled = if (cropped.width != AVATAR_SIZE) {
                android.graphics.Bitmap.createScaledBitmap(cropped, AVATAR_SIZE, AVATAR_SIZE, true)
            } else {
                cropped
            }
            target.parentFile?.mkdirs()
            target.outputStream().use { out ->
                scaled.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
            }
            true
        } catch (e: Exception) {
            false
        }
    }
}
