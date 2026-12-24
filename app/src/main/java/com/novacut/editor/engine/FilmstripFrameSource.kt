package com.novacut.editor.engine

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.inspector.frame.FrameExtractor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.concurrent.TimeUnit

private const val FILMSTRIP_TAG = "FilmstripFrameSource"
private const val FILMSTRIP_FRAME_TIMEOUT_MS = 5_000L

/** Evenly spaced source times for a strip of [count] frames, the first at zero. */
internal fun filmstripFrameTimesUs(durationMs: Long, count: Int): List<Long> {
    if (durationMs <= 0L || count <= 0) return emptyList()
    val intervalUs = durationMs * 1000L / count
    return List(count) { it * intervalUs }
}

/** The key one thumbnail is cached under, shared by single thumbnails and filmstrips. */
internal fun thumbnailCacheKey(uri: Uri, timeUs: Long, width: Int, height: Int): String =
    "${uri}_${timeUs}_${width}x${height}"

/**
 * Decodes filmstrip frames with one Media3 [FrameExtractor] per strip. The extractor keeps
 * its decoder open between frames, seeks to the nearest sync frame and scales in its GL
 * pipeline, where MediaMetadataRetriever reopens the file and decodes full size for every
 * frame. Rotation is applied by the player, the same way preview shows the clip.
 */
@OptIn(UnstableApi::class)
internal class FilmstripFrameSource(private val context: Context) {

    /**
     * Returns the frames it decoded, keyed by requested time. A frame that fails or times
     * out ends the strip early, and the caller decodes whatever is missing another way.
     */
    suspend fun extract(
        uri: Uri,
        timesUs: List<Long>,
        width: Int,
        height: Int,
        mimeType: String?,
    ): Map<Long, Bitmap> {
        if (timesUs.isEmpty() || width <= 0 || height <= 0) return emptyMap()
        val frames = LinkedHashMap<Long, Bitmap>()
        val lease = CodecInstanceBudget.acquirePlayerBlocking(mimeType)
        try {
            val extractor = FrameExtractor.Builder(context, MediaItem.fromUri(uri))
                .setSeekParameters(SeekParameters.CLOSEST_SYNC)
                .setEffects(
                    listOf(Presentation.createForWidthAndHeight(width, height, Presentation.LAYOUT_STRETCH_TO_FIT))
                )
                .build()
            try {
                for (timeUs in timesUs) {
                    currentCoroutineContext().ensureActive()
                    val frame = extractor.getFrame(timeUs / 1000L)
                        .get(FILMSTRIP_FRAME_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    frames[timeUs] = fitTo(frame.bitmap, width, height)
                }
            } finally {
                extractor.close()
            }
        } catch (e: Exception) {
            // A cancelled caller stops here. A future cancelled by the extractor itself is
            // only a failed frame, so it falls through to the fallback like any other.
            currentCoroutineContext().ensureActive()
            if (e is InterruptedException) Thread.currentThread().interrupt()
            AppLog.w(
                FILMSTRIP_TAG,
                "Frame extractor stopped after ${frames.size}/${timesUs.size} frames for ${uri.redacted()}",
                e,
            )
        } finally {
            lease.close()
        }
        return frames
    }

    private fun fitTo(bitmap: Bitmap, width: Int, height: Int): Bitmap {
        if (bitmap.width == width && bitmap.height == height) return bitmap
        val scaled = Bitmap.createScaledBitmap(bitmap, width, height, true)
        if (scaled !== bitmap) bitmap.recycle()
        return scaled
    }
}
