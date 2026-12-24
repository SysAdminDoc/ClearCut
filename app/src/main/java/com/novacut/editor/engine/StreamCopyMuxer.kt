package com.novacut.editor.engine

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import com.novacut.editor.engine.AppLog
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

/**
 * Stream-copy trim using Android's built-in [MediaExtractor] + [MediaMuxer].
 *
 * Two public entry points:
 *   * [trim] — single `startMs..endMs` window from a single source. Classic
 *     LosslessCut fast-trim.
 *   * [concat] — multiple windows from the **same** source muxed into a
 *     single output file, end-to-end. Matches the multi-clip-same-source
 *     case where a creator has sliced a single recording into keepers.
 *     Assumes all ranges share the same source codec/resolution/sample-rate —
 *     StreamCopyExportEngine is responsible for enforcing that precondition.
 *
 * Sample packets are never decoded; the work is ~filesystem-bound. ~50×
 * faster than Transformer on eligible timelines.
 *
 * Keyframe caveat: a copied range can only begin on a video sync frame, so
 * each range starts at the video sync frame at or before its trim point and
 * runs to just before its end. Every track in the range, audio included, is
 * rebased to that same sync frame so the sound stays on the picture. On
 * sparse-GOP sources a range starts up to one GOP earlier than requested.
 * [streamCopyRangeTimings] owns that arithmetic and is shared with the
 * export sheet's cut preview, so the preview shows what this muxer writes.
 */
@Singleton
class StreamCopyMuxer @Inject constructor(
    @ApplicationContext private val context: Context
) {

    /** A single sample-time window inside one source. */
    data class Range(val startMs: Long, val endMs: Long)

    suspend fun trim(
        inputUri: Uri,
        startMs: Long,
        endMs: Long,
        outputPath: String,
        onProgress: (Float) -> Unit = {}
    ): Boolean = concat(inputUri, listOf(Range(startMs, endMs)), outputPath, onProgress)

    /**
     * Mux a list of time windows from `inputUri` into a single output file,
     * preserving the original's sample codecs verbatim. Windows play in the
     * order given (timeline order), not source order. Each window starts at
     * its video sync frame on every track and advances every track's cursor
     * by the same span, so audio and video stay aligned across each join and
     * timestamps only move forward.
     */
    suspend fun concat(
        inputUri: Uri,
        ranges: List<Range>,
        outputPath: String,
        onProgress: (Float) -> Unit = {}
    ): Boolean = withContext(Dispatchers.IO) {
        val windows = ranges.filter { it.endMs > it.startMs }
        if (windows.isEmpty()) {
            AppLog.w(TAG, "no non-empty ranges")
            return@withContext false
        }
        val outputFile = File(outputPath)
        outputFile.parentFile?.mkdirs()
        if (outputFile.exists()) outputFile.delete()

        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        val trackMap = HashMap<Int, Int>() // src track index → dst track index
        try {
            extractor.setDataSource(context, inputUri, null)
            muxer = MediaMuxer(outputPath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            var maxSampleSize = 0
            var videoSrcIdx: Int? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (!(mime.startsWith("video/") || mime.startsWith("audio/"))) continue
                if (mime.startsWith("video/") && videoSrcIdx == null) videoSrcIdx = i
                val dstIdx = muxer.addTrack(fmt)
                trackMap[i] = dstIdx
                val size = fmt.safeInt(MediaFormat.KEY_MAX_INPUT_SIZE, 1_048_576)
                if (size > maxSampleSize) maxSampleSize = size
            }
            if (trackMap.isEmpty()) {
                AppLog.w(TAG, "no audio/video tracks in ${inputUri.redacted()}")
                return@withContext false
            }
            if (maxSampleSize <= 0) maxSampleSize = 1_048_576

            // Every track in a window starts at that window's video sync frame,
            // so resolve the sync frames once before any track is copied.
            val videoIdx = videoSrcIdx
            val timings = streamCopyRangeTimings(windows) { startUs ->
                if (videoIdx == null) return@streamCopyRangeTimings null
                extractor.selectTrack(videoIdx)
                extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                val syncUs = extractor.sampleTime
                extractor.unselectTrack(videoIdx)
                syncUs
            }

            muxer.start()
            muxerStarted = true

            val buffer = ByteBuffer.allocate(maxSampleSize)
            val info = MediaCodec.BufferInfo()
            val totalWindowUs = (timings.sumOf { it.spanUs } * trackMap.size).coerceAtLeast(1L)

            // Progress is a weighted sum across all tracks — video dominates
            // the byte budget but we advance the counter from each track's
            // writes so a quick audio loop doesn't leave the bar stuck at
            // "almost done" while video is still copying.
            var writtenTotalUs = 0L

            for ((srcIdx, dstIdx) in trackMap) {
                coroutineContext.ensureActive()
                extractor.selectTrack(srcIdx)
                var outCursorUs = 0L
                for (timing in timings) {
                    coroutineContext.ensureActive()
                    extractor.seekTo(timing.originUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                    while (true) {
                        coroutineContext.ensureActive()
                        buffer.clear()
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) break
                        val srcTime = extractor.sampleTime
                        if (timing.isPastEnd(srcTime)) break
                        val outputUs = timing.outputTimeUs(outCursorUs, srcTime)
                        if (outputUs == null) { extractor.advance(); continue }
                        info.offset = 0
                        info.size = size
                        info.presentationTimeUs = outputUs
                        info.flags = extractor.sampleFlagsForMuxer()
                        muxer.writeSampleData(dstIdx, buffer, info)
                        extractor.advance()
                    }
                    // Every track advances by the same span, so the next window starts at
                    // the same output time on audio and video, after everything written here.
                    outCursorUs += timing.spanUs
                    writtenTotalUs += timing.spanUs
                    onProgress((writtenTotalUs.toDouble() / totalWindowUs).toFloat().coerceIn(0f, 1f))
                }
                extractor.unselectTrack(srcIdx)
            }
            onProgress(1f)
            true
        } catch (e: CancellationException) {
            // Surface cancellation to the caller so it can tell the difference
            // between "user cancelled" and "mux failed" — the fallback path in
            // ExportDelegate would otherwise try Transformer when the user
            // actually asked to stop.
            runCatching { outputFile.delete() }
            throw e
        } catch (e: Exception) {
            AppLog.e(TAG, "stream-copy failed for ${inputUri.redacted()}", e)
            runCatching { outputFile.delete() }
            false
        } finally {
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun MediaFormat.safeInt(key: String, default: Int): Int =
        try { if (containsKey(key)) getInteger(key) else default } catch (_: Exception) { default }

    private fun MediaExtractor.sampleFlagsForMuxer(): Int {
        var out = 0
        if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
            out = out or MediaCodec.BUFFER_FLAG_KEY_FRAME
        }
        if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0) {
            out = out or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
        }
        return out
    }

    companion object { private const val TAG = "StreamCopyMuxer" }
}

/**
 * Output timing for one copied window. Every track in the window is rebased to [originUs], the
 * video sync frame at or before the trim point, so audio stays on the picture. Samples before the
 * origin (audio pre-roll, open-GOP leading frames) are dropped and the window ends just before
 * [endUs].
 */
internal data class StreamCopyRangeTiming(
    val requestedStartUs: Long,
    val originUs: Long,
    val endUs: Long,
) {
    /** Output time the window takes on every track. */
    val spanUs: Long get() = (endUs - originUs).coerceAtLeast(0L)

    /** How much earlier than requested the window starts. */
    val earlyStartUs: Long get() = requestedStartUs - originUs

    fun isPastEnd(sampleTimeUs: Long): Boolean = sampleTimeUs >= endUs

    /** Output time for a sample inside the window, or null for one outside it. */
    fun outputTimeUs(cursorUs: Long, sampleTimeUs: Long): Long? =
        if (sampleTimeUs < originUs || sampleTimeUs >= endUs) null else cursorUs + (sampleTimeUs - originUs)
}

/**
 * Resolve each window's origin from [previousVideoSyncUs]: the first video track's sync frame at or
 * before a time, or null for an audio-only source or a failed seek. Windows keep the order given.
 */
internal fun streamCopyRangeTimings(
    windows: List<StreamCopyMuxer.Range>,
    previousVideoSyncUs: (Long) -> Long?,
): List<StreamCopyRangeTiming> = windows.map { window ->
    val startUs = window.startMs * 1_000L
    val originUs = previousVideoSyncUs(startUs)?.takeIf { it in 0L..startUs } ?: startUs
    StreamCopyRangeTiming(requestedStartUs = startUs, originUs = originUs, endUs = window.endMs * 1_000L)
}
