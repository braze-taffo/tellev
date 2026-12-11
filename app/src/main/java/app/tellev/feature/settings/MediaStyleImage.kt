package app.tellev.feature.settings

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/**
 * Style thumbnail storage: the picked photo is decoded down-sampled, fitted inside
 * [MAX_EDGE] px and re-encoded as a JPEG data URL so it survives inside settings.json
 * without a sidecar file (the plugin keeps an ST upload path instead; tellev presets
 * are plain serializable state).
 */
internal object MediaStyleImage {
    /** Longest stored edge in px; style thumbnails are list-size previews, not assets. */
    const val MAX_EDGE = 512

    /** Decode cap for the crop dialog (longest edge); display and export share this decode. */
    const val CROP_MAX_EDGE = 2048

    /** Reject picks that would still serialize beyond this after compression. */
    const val MAX_DATA_URL_CHARS = 400_000

    /** Down-scale to ≤[MAX_EDGE] and re-encode as a `data:image/jpeg;base64,…` URL, or null on failure/too large. */
    suspend fun decodeToDataUrl(context: Context, uri: Uri): String? = withContext(Dispatchers.IO) {
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= MAX_EDGE || bounds.outHeight / (sample * 2) >= MAX_EDGE) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            } ?: return@runCatching null
            val scaled = fitInside(decoded, MAX_EDGE)
            val bytes = ByteArrayOutputStream().use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 80, out)
                out.toByteArray()
            }
            if (scaled !== decoded) decoded.recycle()
            val url = "data:image/jpeg;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
            if (url.length > MAX_DATA_URL_CHARS) null else url
        }.getOrNull()
    }

    private fun fitInside(bitmap: Bitmap, maxEdge: Int): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= maxEdge) return bitmap
        val scale = maxEdge.toFloat() / longest
        val out = Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1), (bitmap.height * scale).toInt().coerceAtLeast(1), true)
        bitmap.recycle()
        return out
    }

    /**
     * 解码为长边 ≤[CROP_MAX_EDGE] 的位图（裁剪对话框显示与导出共用同一次解码）。
     * 不处理 EXIF 方向：按用户决定，原图什么像素顺序就什么顺序裁。
     */
    suspend fun decodeForCrop(context: Context, uri: Uri): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= CROP_MAX_EDGE || bounds.outHeight / (sample * 2) >= CROP_MAX_EDGE) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            } ?: return@runCatching null
            fitInside(decoded, CROP_MAX_EDGE)
        }.getOrNull()
    }

    /** 统一出口：缩到 ≤[MAX_EDGE]、JPEG 80、data URL；超 [MAX_DATA_URL_CHARS] 视为失败返回 null。 */
    fun encodeDataUrl(source: Bitmap): String? {
        val scaled = fitInside(source, MAX_EDGE)
        val bytes = ByteArrayOutputStream().use { out ->
            scaled.compress(Bitmap.CompressFormat.JPEG, 80, out)
            out.toByteArray()
        }
        val url = "data:image/jpeg;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
        return if (url.length <= MAX_DATA_URL_CHARS) url else null
    }

    /** 位图坐标裁出后走 [encodeDataUrl]；窗口越界返回 null（调用方负责先钳好）。 */
    fun cropToDataUrl(source: Bitmap, sx: Int, sy: Int, sw: Int, sh: Int): String? {
        if (sx < 0 || sy < 0 || sw < 1 || sh < 1 || sx + sw > source.width || sy + sh > source.height) return null
        val cropped = Bitmap.createBitmap(source, sx, sy, sw, sh)
        return encodeDataUrl(cropped)
    }
}
