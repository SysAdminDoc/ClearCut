package com.novacut.editor.engine

import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File

/**
 * The longest gap between consecutive video sync samples, fed in file order. This is
 * the keyframe interval a file actually holds, whatever the encoder was asked for.
 * A file with fewer than two sync samples has no measurable spacing, so [longestUs]
 * stays null. The tail after the last keyframe never counts, because it ends at the
 * file's end rather than at another keyframe.
 */
internal class KeyframeSpacing {
    private var previousUs: Long? = null

    var longestUs: Long? = null
        private set

    val longestSeconds: Float?
        get() = longestUs?.let { it / 1_000_000f }

    fun addSyncSample(timeUs: Long) {
        val previous = previousUs
        if (previous != null) {
            if (timeUs <= previous) return
            val gap = timeUs - previous
            if (gap > (longestUs ?: 0L)) longestUs = gap
        }
        previousUs = timeUs
    }

    companion object {
        private const val MAX_SAMPLES_TO_SCAN = 200_000

        /** Reads the first video track's sync samples; null when the file has none to measure or can't be read. */
        fun ofVideoFile(file: File): Float? {
            val extractor = MediaExtractor()
            return try {
                extractor.setDataSource(file.absolutePath)
                val videoTrack = (0 until extractor.trackCount).firstOrNull { index ->
                    extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
                } ?: return null
                extractor.selectTrack(videoTrack)
                val spacing = KeyframeSpacing()
                var scanned = 0
                while (scanned++ < MAX_SAMPLES_TO_SCAN) {
                    val timeUs = extractor.sampleTime
                    if (timeUs < 0L) break
                    if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) spacing.addSyncSample(timeUs)
                    if (!extractor.advance()) break
                }
                spacing.longestSeconds
            } catch (e: Exception) {
                AppLog.w("KeyframeSpacing", "Couldn't read keyframe spacing from ${file.redacted()}", e)
                null
            } finally {
                runCatching { extractor.release() }
            }
        }
    }
}
