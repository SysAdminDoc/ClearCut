package com.novacut.editor.engine

import android.net.Uri
import com.novacut.editor.model.ExportConfig

/**
 * Where an untouched single-source trim really starts and ends once it is exported.
 *
 * Fast Trim copies the encoded samples, so each range can only begin on a video sync frame
 * ([streamCopyRangeTimings], the same arithmetic the muxer uses). Media3 smart trim re-encodes the
 * frames around each cut and a full render decodes everything, so both cut exactly where the user
 * trimmed. The export sheet shows this plan, with the first and last frame, before anything is
 * written, and offers an exact cut when Fast Trim would start early. The authored trim never moves.
 */
object TrimEdgePlanner {
    enum class Path { FAST_COPY, SMART_TRIM, FULL_RENDER }

    data class Cut(val requestedMs: Long, val resolvedMs: Long) {
        val deltaMs: Long get() = resolvedMs - requestedMs
    }

    data class Range(val head: Cut, val tail: Cut)

    data class Plan(
        val path: Path,
        val sourceUri: Uri,
        val ranges: List<Range>,
        val frameMs: Long,
    ) {
        val head: Cut get() = ranges.first().head
        val tail: Cut get() = ranges.last().tail

        /** The most any range starts before its trim point. */
        val earliestStartMs: Long get() = ranges.maxOf { -it.head.deltaMs }.coerceAtLeast(0L)

        /** Later ranges that also start early, each repeating a moment of footage at its join. */
        val earlyJoinCount: Int get() = ranges.drop(1).count { -it.head.deltaMs > frameMs }

        /** True when a cut lands more than one frame away from where it was trimmed. */
        val imprecise: Boolean get() = earliestStartMs > frameMs
    }

    /**
     * The export settings Fast Trim can honor. A copied packet stream keeps the source's cadence and
     * metadata and can't carry anything drawn on top, so every request that needs rendered or
     * filtered output takes the render path instead. [pendingChapterMarkers] counts timeline markers
     * the export will turn into chapters when the config asks for them.
     */
    fun fastCopyAllowed(
        config: ExportConfig,
        textOverlayCount: Int,
        imageOverlayCount: Int,
        resumeRequested: Boolean,
        pendingChapterMarkers: Int = 0,
    ): Boolean {
        if (!config.allowStreamCopy || resumeRequested) return false
        // CFR requests need the rendered path so the chosen rate is in the output samples.
        if (config.forceConstantFrameRate) return false
        // Copied samples keep the source's keyframes, so a fixed interval needs the rendered path.
        if (config.keyframeIntervalSeconds != null) return false
        // Copied samples keep the source metadata, so scrub and opt-in metadata policies need a render.
        if (config.scrubMetadata) return false
        if (config.preserveSourceLocationMetadata || config.preserveSourceStreamMetadata) return false
        // A selected range rebases every track, overlay and caption, which only the renderer does.
        if (config.timelineRange != null) return false
        if (textOverlayCount > 0 || imageOverlayCount > 0) return false
        if (config.chapters.isNotEmpty()) return false
        if (config.includeChapterMarkers && pendingChapterMarkers > 0) return false
        if (config.subtitleFormat != null || config.transparentBackground) return false
        if (config.exportAsGif || config.captureFrameOnly || config.exportAsContactSheet) return false
        if (config.exportAudioOnly || config.exportStemsOnly) return false
        if (config.watermark != null) return false
        return true
    }

    fun path(fastCopyAllowed: Boolean, smartTrimEligible: Boolean): Path = when {
        fastCopyAllowed -> Path.FAST_COPY
        smartTrimEligible -> Path.SMART_TRIM
        else -> Path.FULL_RENDER
    }

    /**
     * Plan the cuts for [eligibility]'s ranges, or null when the timeline isn't a copyable trim.
     * [previousVideoSyncUs] answers the first video track's sync frame at or before a time, which is
     * what the muxer seeks to; it's only asked on the Fast Trim path.
     */
    fun plan(
        path: Path,
        eligibility: StreamCopyExportEngine.Eligibility,
        frameMs: Long,
        previousVideoSyncUs: (Long) -> Long?,
    ): Plan? {
        val sourceUri = eligibility.sourceUri ?: return null
        if (!eligibility.eligible) return null
        val windows = eligibility.ranges.filter { it.endMs > it.startMs }
        if (windows.isEmpty()) return null
        val ranges = if (path == Path.FAST_COPY) {
            streamCopyRangeTimings(windows, previousVideoSyncUs).map { timing ->
                val endMs = timing.endUs / 1_000L
                Range(
                    head = Cut(timing.requestedStartUs / 1_000L, timing.originUs / 1_000L),
                    tail = Cut(endMs, endMs),
                )
            }
        } else {
            windows.map { Range(Cut(it.startMs, it.startMs), Cut(it.endMs, it.endMs)) }
        }
        return Plan(path, sourceUri, ranges, frameMs.coerceAtLeast(1L))
    }
}
