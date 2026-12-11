package app.tellev.feature.chat

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import app.tellev.core.media.MediaGenerationRunner
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * Android first-frame poster extractor for generated videos: decodes frame 0 into a JPEG
 * written next to the video file, returning the bare file name. Thumbnail-only quality —
 * playback always reads the video itself.
 */
object AndroidMediaPosterExtractor : MediaGenerationRunner.PosterExtractor {
    override fun extract(videoFile: File, targetDir: File): String? = runCatching {
        MediaMetadataRetriever().use { retriever ->
            retriever.setDataSource(videoFile.absolutePath)
            val frame = retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: return@runCatching null
            val name = "mag-poster-${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(6)}.jpg"
            val out = File(targetDir, name)
            FileOutputStream(out).use { stream ->
                frame.compress(Bitmap.CompressFormat.JPEG, 85, stream)
            }
            name
        }
    }.getOrNull()
}
