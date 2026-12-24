package com.novacut.editor.engine

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.webkit.MimeTypeMap
import com.novacut.editor.model.ExportConfig
import com.novacut.editor.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Builds the export sheet's cut preview for an untouched single-source trim: the [TrimEdgePlanner]
 * plan for the path this export will take, plus the first and last frame it will write.
 */
class TrimEdgePreviewer(
    private val context: Context,
    private val probe: MediaDiagnosticsProbe,
    private val streamCopy: StreamCopyExportEngine,
) {
    data class Preview(
        val plan: TrimEdgePlanner.Plan,
        val headFrame: Bitmap?,
        val tailFrame: Bitmap?,
    )

    suspend fun preview(
        tracks: List<Track>,
        config: ExportConfig,
        textOverlayCount: Int,
        imageOverlayCount: Int,
        trackedObjectCount: Int,
        globalTransitionCount: Int,
        pendingChapterMarkers: Int,
        frameRate: Int,
    ): Preview? = withContext(Dispatchers.IO) {
        val eligibility = streamCopy.analyze(
            tracks = tracks,
            hasEffectsOrOverlays = textOverlayCount + imageOverlayCount > 0,
            colorPolicy = config.colorPolicy,
        )
        val uri = eligibility.sourceUri
        if (!eligibility.eligible || uri == null) return@withContext null
        val fastCopy = TrimEdgePlanner.fastCopyAllowed(
            config = config,
            textOverlayCount = textOverlayCount,
            imageOverlayCount = imageOverlayCount,
            resumeRequested = false,
            pendingChapterMarkers = pendingChapterMarkers,
        )
        val smartTrim = !fastCopy && Media3TrimOptimizationPolicy.evaluate(
            tracks = tracks,
            config = config,
            inputMimeType = mimeType(uri),
            textOverlayCount = textOverlayCount,
            imageOverlayCount = imageOverlayCount,
            trackedObjectCount = trackedObjectCount,
            globalTransitionCount = globalTransitionCount,
        ).eligible
        val frameMs = 1_000L / frameRate.coerceIn(1, 240)
        val plan = TrimEdgePlanner.plan(TrimEdgePlanner.path(fastCopy, smartTrim), eligibility, frameMs) { startUs ->
            probe.findNearestSyncFrame(uri, startUs / 1_000L, SyncFrameDirection.PREVIOUS)?.times(1_000L)
        } ?: return@withContext null
        ensureActive()
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val head = frameAt(retriever, plan.head.resolvedMs)
            ensureActive()
            // The tail cut is exclusive, so the last frame written sits one frame before it.
            val tailMs = (plan.tail.resolvedMs - plan.frameMs).coerceAtLeast(plan.head.resolvedMs)
            Preview(plan, head, frameAt(retriever, tailMs))
        } catch (e: RuntimeException) {
            // The times still explain the cuts when a frame can't be read.
            AppLog.w(TAG, "cut preview frames unavailable for ${uri.redacted()}", e)
            Preview(plan, null, null)
        } finally {
            runCatching { retriever.release() }
        }
    }

    /** One small frame of [uri] at [sourceMs], or null when it can't be read (a still, a lost file). */
    suspend fun sourceFrame(uri: Uri, sourceMs: Long): Bitmap? = withContext(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            frameAt(retriever, sourceMs)
        } catch (e: RuntimeException) {
            AppLog.w(TAG, "frame unavailable for ${uri.redacted()}", e)
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun mimeType(uri: Uri): String? =
        context.contentResolver.getType(uri) ?: uri.lastPathSegment
            ?.substringAfterLast('.', missingDelimiterValue = "")
            ?.lowercase()
            ?.takeIf { it.isNotBlank() }
            ?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) }

    private fun frameAt(retriever: MediaMetadataRetriever, ms: Long): Bitmap? {
        val us = ms.coerceAtLeast(0L) * 1_000L
        val option = MediaMetadataRetriever.OPTION_CLOSEST
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            return retriever.getScaledFrameAtTime(us, option, THUMB_PX, THUMB_PX)
        }
        val frame = retriever.getFrameAtTime(us, option) ?: return null
        val scale = THUMB_PX.toFloat() / maxOf(frame.width, frame.height)
        if (scale >= 1f) return frame
        val scaled = Bitmap.createScaledBitmap(
            frame,
            (frame.width * scale).toInt().coerceAtLeast(1),
            (frame.height * scale).toInt().coerceAtLeast(1),
            true,
        )
        if (scaled !== frame) frame.recycle()
        return scaled
    }

    private companion object {
        const val TAG = "TrimEdgePreviewer"
        const val THUMB_PX = 320
    }
}
