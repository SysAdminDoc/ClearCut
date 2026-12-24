package com.novacut.editor.engine

import android.app.ActivityManager
import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import com.novacut.editor.engine.AppLog
import android.webkit.MimeTypeMap
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.effect.*
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.transformer.*
import androidx.core.content.ContextCompat
import com.novacut.editor.engine.EffectBuilder.addColorGradingEffects
import com.novacut.editor.engine.EffectBuilder.addOpacityAndTransformEffects
import com.novacut.editor.engine.segmentation.SegmentationEngine
import com.novacut.editor.model.*
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "VideoEngine"
private const val DEFAULT_STILL_IMAGE_DURATION_MS = 3_000L
private const val SPEED_CURVE_PREVIEW_STEP_US = 10_000L

private fun logAndroid15LoudnessIntegration(stage: String) {
    if (Android15MediaPolicy.loudnessIntegrationForSdk(Build.VERSION.SDK_INT) ==
        Android15MediaPolicy.LoudnessIntegration.MEDIA3_PLATFORM_CONTROLLER
    ) {
        AppLog.d(
            TAG,
            "$stage audio uses Media3 1.11.1's API-35 LoudnessCodecController integration"
        )
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun formatTransformerFallback(
    original: TransformationRequest,
    fallback: TransformationRequest,
): String {
    fun describe(request: TransformationRequest): String =
        "video=${request.videoMimeType ?: "default"}, " +
            "audio=${request.audioMimeType ?: "default"}, " +
            "height=${request.outputHeight}, hdrMode=${request.hdrMode}"

    return "Media3 export fallback applied: requested [${describe(original)}], " +
        "actual [${describe(fallback)}]"
}

/**
 * Longest clip the reverse pre-render will attempt. Anything above this is
 * refused up front rather than started and abandoned; export preflight reads the
 * same constant so the user learns about it before work begins.
 */
const val MAX_REVERSE_CLIP_DURATION_MS = 5L * 60 * 1000

/**
 * Raised when a render stage cannot honour the timeline's intent and no
 * consented fallback exists. Carries the stage and subject so the failure names
 * the clip instead of a generic "export failed".
 */
class ExportStageException(
    val stage: String,
    val subjectId: String?,
    override val message: String,
) : Exception(message)

/**
 * Android stopped an export from outside: the foreground service ran out of
 * media-processing time. Nothing about the timeline failed. [preservedPartial]
 * is the unfinished MP4 kept for Transformer.resume when the export was started
 * as resumable and had written something; otherwise the output was deleted.
 */
class ExportInterruptedException(
    override val message: String,
    val preservedPartial: File? = null,
) : Exception(message)

/**
 * Runs [block] until it finishes or [exportState] leaves EXPORTING. When the
 * export stops first, [block] is cancelled and [stopped] throws the reason.
 */
internal suspend fun <T> runWhileExporting(
    exportState: StateFlow<ExportState>,
    stopped: () -> Unit,
    block: suspend () -> T,
): T = coroutineScope {
    val work = async { block() }
    val watch = launch {
        exportState.first { it != ExportState.EXPORTING }
        work.cancel()
    }
    try {
        work.await()
    } catch (e: CancellationException) {
        // Cancelled from outside, not by the watcher: that stays a cancellation.
        ensureActive()
        stopped()
        throw e
    } finally {
        watch.cancel()
    }
}

internal fun nextSampledSpeedChangeTimeUs(
    timeUs: Long,
    durationUs: Long,
    stepUs: Long = SPEED_CURVE_PREVIEW_STEP_US,
): Long {
    if (timeUs < 0L || durationUs <= 0L || stepUs <= 0L || timeUs >= durationUs) return C.TIME_UNSET
    val bucket = timeUs / stepUs
    if (bucket >= Long.MAX_VALUE / stepUs) return C.TIME_UNSET
    val nextUs = (bucket + 1L) * stepUs
    return if (nextUs < durationUs) nextUs else C.TIME_UNSET
}

internal fun frameCaptureBitmapFormat(captureFormat: FrameCaptureFormat): Bitmap.CompressFormat =
    if (captureFormat == FrameCaptureFormat.JPEG) {
        Bitmap.CompressFormat.JPEG
    } else {
        Bitmap.CompressFormat.PNG
    }

internal fun frameCaptureQuality(captureFormat: FrameCaptureFormat): Int =
    if (captureFormat == FrameCaptureFormat.JPEG) 95 else 100

/**
 * The user-visible explanation for a reversed clip that the export pipeline
 * has consent to render forward. Keep this beside the engine limit so the
 * preflight copy and the runtime warning cannot drift apart.
 */
internal fun reverseRenderFallbackMessage(
    clipId: String,
    clipDurationMs: Long,
    reverseRenderAvailable: Boolean,
    maxDurationMs: Long = MAX_REVERSE_CLIP_DURATION_MS,
): String? {
    if (!reverseRenderAvailable) {
        return "Clip $clipId is reversed, but reverse rendering is unavailable on this device. " +
            "It would be exported playing forward."
    }
    if (clipDurationMs <= maxDurationMs) return null
    return "Clip $clipId is reversed and ${clipDurationMs / 1000}s long, over the " +
        "${maxDurationMs / 1000}s reverse limit. It would be exported playing forward."
}

internal fun playbackSessionNeedsReset(
    forceRestart: Boolean,
    playbackState: Int,
    hasPlayerError: Boolean,
    playbackRequested: Boolean = true
): Boolean = forceRestart || hasPlayerError ||
    playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED ||
    (playbackState == Player.STATE_BUFFERING && !playbackRequested)

internal fun canCoalesceAdjacentPreviewCuts(left: Clip, right: Clip): Boolean =
    left.timelineEndMs == right.timelineStartMs &&
        left.trimEndMs == right.trimStartMs &&
        left.sourceUri == right.sourceUri &&
        left.proxyUri == right.proxyUri &&
        left.assetId == right.assetId &&
        left.sourceDurationMs == right.sourceDurationMs &&
        left.speed == right.speed &&
        !left.isReversed && !right.isReversed &&
        left.speedCurve == null && right.speedCurve == null &&
        left.effects.isEmpty() && right.effects.isEmpty() &&
        left.keyframes.isEmpty() && right.keyframes.isEmpty() &&
        left.masks.isEmpty() && right.masks.isEmpty() &&
        left.audioEffects.isEmpty() && right.audioEffects.isEmpty() &&
        left.motionTrackingData == null && right.motionTrackingData == null &&
        left.headTransition == null && left.tailTransition == null &&
        right.headTransition == null && right.tailTransition == null &&
        left.fadeInMs == 0L && left.fadeOutMs == 0L &&
        right.fadeInMs == 0L && right.fadeOutMs == 0L &&
        left.volume == right.volume &&
        left.opacity == right.opacity &&
        left.rotation == right.rotation &&
        left.scaleX == right.scaleX && left.scaleY == right.scaleY &&
        left.positionX == right.positionX && left.positionY == right.positionY &&
        left.anchorX == right.anchorX && left.anchorY == right.anchorY &&
        left.blendMode == right.blendMode &&
        left.colorGrade == right.colorGrade &&
        !left.isCompound && !right.isCompound

internal fun coalesceAdjacentPreviewCuts(clips: List<Clip>): List<Clip> {
    if (clips.size < 2) return clips
    val coalesced = mutableListOf<Clip>()
    clips.sortedBy { it.timelineStartMs }.forEach { clip ->
        val previous = coalesced.lastOrNull()
        if (previous != null && canCoalesceAdjacentPreviewCuts(previous, clip)) {
            coalesced[coalesced.lastIndex] = previous.copy(trimEndMs = clip.trimEndMs)
        } else {
            coalesced += clip
        }
    }
    return coalesced
}

@Singleton
@androidx.annotation.OptIn(UnstableApi::class, ExperimentalApi::class)
class VideoEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val segmentationEngine: SegmentationEngine,
    private val streamCopyEngine: StreamCopyExportEngine,
    private val ffmpegEngine: FFmpegEngine,
    private val fontRegistry: FontRegistry,
    memoryTrimRegistry: MemoryTrimRegistry,
    private val productHealthLedger: ProductHealthLedger,
) {
    private data class MediaCharacteristics(
        val isStillImage: Boolean,
        val hasVisual: Boolean,
        val hasAudio: Boolean
    )

    private data class VisualTrackSequence(
        val sequence: EditedMediaItemSequence,
        val hasEmbeddedAudio: Boolean,
        val compositorLayer: ClearCutCompositorLayer
    )

    private data class LottieBackendPlan(
        val overlay: LottieOverlaySpec,
        val overlayStartUs: Long,
        val overlayDurationUs: Long,
        val decision: LottieOverlayBackendDecision
    )

    private data class TransformerExportPlan(
        val composition: Composition,
        val mimeType: String,
        val trimOptimizationEnabled: Boolean = false,
    )

    private var player: CompositionPlayer? = null
    private var playerLease: CodecLease<Unit>? = null
    private var playerListener: Player.Listener? = null

    // Media3 1.11's MultipleInputVideoGraph never clears a DefaultVideoCompositor
    // input once it has signalled end of input, and CompositionPlayer builds that
    // graph once per instance. After a sequence reaches its end, the next frame
    // fails checkState(!isInputEnded), so every replay, loop, scrub, or project
    // opened later showed "can't decode" until the app restarted (issue #54). Each
    // player gets its own watch, and a spent player is replaced before it is asked
    // for another frame. Looping is driven from outside for the same reason: the
    // player's own REPEAT_MODE_ALL wraps straight into the dead compositor.
    private var previewGraphWatch: EndOfInputWatchingVideoGraphFactory? = null
    private val previewGraphSpent: Boolean get() = previewGraphWatch?.inputEnded == true
    private var previewScrubbingEnabled = false
    private val _previewPlayerGeneration = MutableStateFlow(0)

    /** Bumped whenever the preview player instance is replaced; views rebind to [getPlayer]. */
    val previewPlayerGeneration: StateFlow<Int> = _previewPlayerGeneration
    private val previewGraphListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) previewGraphWatch?.inputEnded = true
        }

        override fun onPlayerError(error: PlaybackException) {
            if (error.errorCode == PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED) {
                previewGraphWatch?.inputEnded = true
            }
        }
    }
    private var previewCompositionPlan = PreviewCompositionPlan.create(emptyList())
    private var previewTracks: List<Track> = emptyList()
    private var previewMissingClipIds: Set<String> = emptySet()
    private var previewConfig: ExportConfig = ExportConfig()
    private var noisyReceiverRegistered = false
    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(receivingContext: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                player?.pause()
            }
        }
    }

    private val maxHeapBytes = Runtime.getRuntime().maxMemory()
    private val isLowRamDevice = context.getSystemService(ActivityManager::class.java)?.isLowRamDevice == true

    private var previewTrackedObjects: List<TrackedObject> = emptyList()
    // Memory-bounded bitmap cache. The initial bound is 1/8 of available heap; the
    // Settings "thumbnail cache size" control resizes it through
    // [setThumbnailCacheSizeMb], which is what makes that control do anything at all.
    // Don't recycle evicted bitmaps — they may still be referenced by Compose Image nodes
    private val thumbnailCache = object : android.util.LruCache<String, Bitmap>(
        ThumbnailCachePolicy.automaticBytes(maxHeapBytes)
    ) {
        override fun sizeOf(key: String, bitmap: Bitmap): Int {
            return bitmap.byteCount
        }
        override fun entryRemoved(evicted: Boolean, key: String, oldValue: Bitmap, newValue: Bitmap?) {
            // Don't recycle — may still be referenced by Compose
            // Bitmap will be GC'd when no longer referenced
        }
    }
    private val thumbnailAspectCache = ConcurrentHashMap<String, Pair<Int, Int>>()
    private val filmstripFrameSource = FilmstripFrameSource(context)

    init {
        memoryTrimRegistry.register(
            MemoryTrimAction.CLEAR_THUMBNAILS,
            "video.thumbnailCache",
        ) {
            clearThumbnailCache()
        }
    }

    /**
     * Apply the user's thumbnail cache budget. Explicit settings are bounded by
     * [ThumbnailCachePolicy], while automatic mode retains the historical heap/8
     * ceiling. Shrinking evicts immediately, which is the observable effect the
     * control promises.
     */
    fun setThumbnailCacheSizeMb(sizeMb: Int?) {
        val bytes = ThumbnailCachePolicy.resolveBytes(sizeMb, maxHeapBytes, isLowRamDevice)
        if (thumbnailCache.maxSize() == bytes) return
        val budgetLabel = sizeMb?.let { "${bytes / (1024 * 1024)} MB" } ?: "automatic heap/8"
        AppLog.d(TAG, "Thumbnail cache resized to $budgetLabel")
        thumbnailCache.resize(bytes)
    }

    // Active Transformer for export cancellation
    @Volatile private var activeTransformer: Transformer? = null
    @Volatile private var activeExportOutputFile: File? = null
    @Volatile private var activeResumeSourceFile: File? = null
    private val preservedCancelledOutputPaths = ConcurrentHashMap.newKeySet<String>()
    // The output of the running export when its caller can resume it; whether a
    // service timeout stopped such a run, and the partial output it kept.
    @Volatile private var resumableExportOutput: File? = null
    @Volatile private var interruptedResumable = false
    @Volatile private var interruptedPartial: File? = null
    private val healthScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun recordHealth(event: HealthEvent) {
        healthScope.launch { productHealthLedger.record(event) }
    }

    private val mediaCharacteristicsCache = ConcurrentHashMap<String, MediaCharacteristics>()

    private val _exportProgress = MutableStateFlow(0f)
    val exportProgress: StateFlow<Float> = _exportProgress

    private val _exportState = MutableStateFlow(ExportState.IDLE)
    val exportState: StateFlow<ExportState> = _exportState

    private val _exportErrorMessage = MutableStateFlow<String?>(null)
    val exportErrorMessage: StateFlow<String?> = _exportErrorMessage

    /** Latest non-fatal export disclosure, such as an accepted reverse fallback. */
    private val _exportWarningMessage = MutableStateFlow<String?>(null)
    val exportWarningMessage: StateFlow<String?> = _exportWarningMessage

    /** The trim strategy selected for the active export and Media3's terminal result. */
    private val _trimOptimizationDisclosure =
        MutableStateFlow<Media3TrimOptimizationPolicy.Disclosure?>(null)
    val trimOptimizationDisclosure: StateFlow<Media3TrimOptimizationPolicy.Disclosure?> =
        _trimOptimizationDisclosure

    private val _exportDegradationOutcome = MutableStateFlow<RenderDegradationOutcome?>(null)
    val exportDegradationOutcome: StateFlow<RenderDegradationOutcome?> = _exportDegradationOutcome

    /**
     * Why the last export ended in ERROR. Every terminal path below already computes
     * a specific reason; without a typed carrier the UI could only fall back to one
     * generic sentence, so a stalled encoder, a zero-byte output and a failed
     * verification all read identically to the user.
     */
    enum class ExportFailureCause {
        /** The composition or transformer could not be built. */
        SETUP_FAILED,

        /** Media3 Transformer reported an ExportException while encoding. */
        ENCODER_FAILED,

        /** Encoding reported success but wrote a zero-byte file. */
        EMPTY_OUTPUT,

        /** The written file failed post-export track verification. */
        VERIFICATION_FAILED,

        /** No progress for the stall timeout; the export was treated as hung. */
        STALLED,

        /** Android stopped the media-processing foreground service before the export finished. */
        SERVICE_TIMEOUT,

        /** Storage preflight refused the write (space, path, or permission). */
        STORAGE,

        /** The audio-only or stems encode failed. */
        AUDIO_ENCODE_FAILED,

        /** The mixed FFmpeg/Transformer render path failed. */
        MIXED_RENDER_FAILED,

        /** A stage refused to change render intent and stopped the export. */
        STAGE_REFUSED,

        /** A GPU effect used a visual fallback during export. */
        GPU_EFFECT_DEGRADED,

        /** The GPU couldn't open the OpenGL ES 3 context photo clips need. */
        GRAPHICS_UNSUPPORTED,

        /** No cause was recorded — the only outcome that may use generic copy. */
        UNKNOWN,
    }

    private val _exportFailureCause = MutableStateFlow<ExportFailureCause?>(null)
    val exportFailureCause: StateFlow<ExportFailureCause?> = _exportFailureCause

    /** Record a terminal failure reason next to its message. */
    private fun failExport(cause: ExportFailureCause, message: String) {
        _exportErrorMessage.value = message
        _exportFailureCause.value = cause
        recordHealth(HealthEvent.ExportFailed(cause.name))
    }

    private fun publishRenderDegradation(outcome: RenderDegradationOutcome) {
        _exportDegradationOutcome.value = outcome
        healthScope.launch {
            productHealthLedger.record(HealthEvent.ExportGpuEffectDegraded(outcome.summary))
        }
    }

    /** Keep every runtime fallback visible when several clips share one export. */
    private fun appendExportWarning(message: String) {
        val existing = _exportWarningMessage.value
            ?.split('\n')
            ?.filter(String::isNotBlank)
            .orEmpty()
        _exportWarningMessage.value = (existing + message).distinct().joinToString("\n")
    }

    /**
     * Get or create the composition-backed preview player. Must be called from main thread.
     */
    @androidx.annotation.OptIn(UnstableApi::class)
    fun getPlayer(): Player {
        if (player == null) {
            val lease = CodecInstanceBudget.acquirePlayerBlocking()
            try {
                val loadControl = DefaultLoadControl.Builder()
                    .setBufferDurationsMs(
                        /* minBufferMs */ 5_000,
                        /* maxBufferMs */ 50_000,
                        /* bufferForPlaybackMs */ 1_500,
                        /* bufferForPlaybackAfterRebufferMs */ 3_000
                    )
                    .setPrioritizeTimeOverSizeThresholds(true)
                    .build()
                val previewAudioAttributes = ClearCutAudioFocusPolicy.buildPreviewAttributes()
                logAndroid15LoudnessIntegration("Preview")
                val graphWatch = EndOfInputWatchingVideoGraphFactory(MultipleInputVideoGraph.Factory())
                player = CompositionPlayer.Builder(context)
                    .setLoadControl(loadControl)
                    .setVideoGraphFactory(graphWatch)
                    .setAudioAttributes(previewAudioAttributes, true)
                    .build()
                    .apply {
                        addListener(previewGraphListener)
                        playerListener?.let(::addListener)
                    }
                previewGraphWatch = graphWatch
                playerLease = lease
            } catch (t: Throwable) {
                player?.release()
                player = null
                lease.close()
                throw t
            }
            if (!noisyReceiverRegistered) {
                ContextCompat.registerReceiver(
                    context,
                    noisyReceiver,
                    IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                    ContextCompat.RECEIVER_NOT_EXPORTED,
                )
                noisyReceiverRegistered = true
            }
        }
        return requireNotNull(player) { "CompositionPlayer failed to initialize" }
    }

    /**
     * Enable/disable scrubbing mode for optimized frequent seeking (e.g., timeline dragging).
     */
    @androidx.annotation.OptIn(UnstableApi::class)
    fun setScrubbingMode(enabled: Boolean) {
        previewScrubbingEnabled = enabled
        player?.setScrubbingModeEnabled(enabled)
    }

    /**
     * Replaces a preview player whose compositor has seen end of input. The fresh
     * instance keeps the scrubbing mode; callers set the composition.
     */
    @androidx.annotation.OptIn(UnstableApi::class)
    private fun replaceSpentPreviewPlayer(): Boolean {
        val spent = player ?: return false
        if (!previewGraphSpent) return false
        // Release can time out on a busy device and reports that as a player
        // error. It belongs to an instance nobody watches any more, so it must not
        // reach the session and stop the replacement.
        spent.removeListener(previewGraphListener)
        playerListener?.let(spent::removeListener)
        spent.release()
        player = null
        previewGraphWatch = null
        playerLease?.close()
        playerLease = null
        val fresh = getPlayer() as CompositionPlayer
        if (previewScrubbingEnabled) fresh.setScrubbingModeEnabled(true)
        _previewPlayerGeneration.value += 1
        return true
    }

    fun setPlayerListener(listener: Player.Listener) {
        playerListener?.let { player?.removeListener(it) }
        playerListener = listener
        player?.addListener(listener)
    }

    fun removePlayerListener() {
        playerListener?.let { player?.removeListener(it) }
        playerListener = null
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    fun prepareTimeline(
        tracks: List<Track>,
        missingClipIds: Set<String> = emptySet(),
        startPositionMs: Long = 0L,
        config: ExportConfig = ExportConfig(),
        trackedObjects: List<TrackedObject> = emptyList(),
    ) {
        val previous = getPlayer() as CompositionPlayer
        val resumePlayback = previous.playWhenReady && previous.playbackState != Player.STATE_ENDED
        replaceSpentPreviewPlayer()
        val p = getPlayer() as CompositionPlayer
        p.pause()
        previewTrackedObjects = trackedObjects
        previewTracks = tracks
        previewMissingClipIds = missingClipIds
        previewConfig = config
        previewCompositionPlan = PreviewCompositionPlan.create(tracks)
        val composition = buildPreviewComposition(
            plan = previewCompositionPlan,
            tracks = tracks,
            missingClipIds = missingClipIds,
            config = config,
            trackedObjects = trackedObjects,
        )
        p.setComposition(composition, startPositionMs.coerceIn(0L, previewCompositionPlan.durationMs))
        setPreviewSpeed(1f)
        p.prepare()
        if (resumePlayback) p.play()
    }

    fun seekTo(positionMs: Long) {
        if (renewSpentPreviewPlayer(positionMs)) return
        player?.seekTo(positionMs.coerceIn(0L, previewCompositionPlan.durationMs))
    }

    /** Swaps a spent preview player for a fresh one prepared at [positionMs]. */
    @androidx.annotation.OptIn(UnstableApi::class)
    private fun renewSpentPreviewPlayer(positionMs: Long): Boolean {
        if (!previewGraphSpent || player == null) return false
        replaceSpentPreviewPlayer()
        prepareTimeline(
            tracks = previewTracks,
            missingClipIds = previewMissingClipIds,
            startPositionMs = positionMs,
            config = previewConfig,
            trackedObjects = previewTrackedObjects,
        )
        return true
    }

    fun getAbsolutePositionMs(): Long = player?.currentPosition
        ?.coerceIn(0L, previewCompositionPlan.durationMs) ?: 0L

    fun play() { player?.play() }

    fun playFromTimelinePosition(positionMs: Long, restartSession: Boolean = false) {
        if (renewSpentPreviewPlayer(positionMs)) {
            player?.play()
            return
        }
        val p = player ?: return
        val resetSession = playbackSessionNeedsReset(
            forceRestart = restartSession,
            playbackState = p.playbackState,
            hasPlayerError = p.playerError != null,
            playbackRequested = p.playWhenReady
        )
        if (resetSession) {
            // A seek can move an ended player to BUFFERING before Play runs,
            // while retaining the stale ended media period/decoder session.
            // Stop first so prepare creates a fresh period at the edit point.
            p.stop()
        }
        p.seekTo(positionMs.coerceIn(0L, previewCompositionPlan.durationMs))
        if (resetSession || p.playbackState == Player.STATE_IDLE) {
            p.prepare()
        }
        p.play()
    }

    fun pause() { player?.pause() }
    fun isPlaying(): Boolean = player?.isPlaying ?: false
    fun isPlaybackRequested(): Boolean = player?.playWhenReady == true
    fun isPlaybackEnded(): Boolean = player?.playbackState == Player.STATE_ENDED

    fun getVideoDuration(uri: Uri): Long {
        val retrieverLease = CodecInstanceBudget.acquireRetrieverBlocking(resolveMimeType(uri))
        val retriever = retrieverLease.resource
        return try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (e: Exception) {
            0L
        } finally {
            retrieverLease.close()
        }
    }

    fun getMediaDuration(uri: Uri): Long {
        return if (isImageUri(uri)) DEFAULT_STILL_IMAGE_DURATION_MS else getVideoDuration(uri)
    }

    fun isStillImage(uri: Uri): Boolean = getMediaCharacteristics(uri).isStillImage

    fun hasVisualTrack(uri: Uri): Boolean = getMediaCharacteristics(uri).hasVisual

    fun hasAudioTrack(uri: Uri): Boolean = getMediaCharacteristics(uri).hasAudio

    fun isMotionVideo(uri: Uri): Boolean {
        val media = getMediaCharacteristics(uri)
        return media.hasVisual && !media.isStillImage
    }

    fun getVideoResolution(uri: Uri): Pair<Int, Int> {
        val retrieverLease = CodecInstanceBudget.acquireRetrieverBlocking(resolveMimeType(uri))
        val retriever = retrieverLease.resource
        return try {
            retriever.setDataSource(context, uri)
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            w to h
        } catch (e: Exception) {
            0 to 0
        } finally {
            retrieverLease.close()
        }
    }

    /**
     * Cached SDR thumbnail path for one frame.
     *
     * Single thumbnails stay on MediaMetadataRetriever. Timeline filmstrips go
     * through [extractThumbnailStrip], which decodes with Media3's
     * `media3-inspector-frame` FrameExtractor and falls back to this path.
     */
    fun extractThumbnail(uri: Uri, timeUs: Long, width: Int = 160, height: Int = 90): Bitmap? {
        val key = thumbnailCacheKey(uri, timeUs, width, height)
        thumbnailCache.get(key)?.let { return it }

        val retrieverLease = CodecInstanceBudget.acquireRetrieverBlocking(resolveMimeType(uri))
        val retriever = retrieverLease.resource
        var frame: Bitmap? = null
        return try {
            retriever.setDataSource(context, uri)
            frame = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            val original = frame ?: return null
            // createScaledBitmap allocates natively and may throw OOM (an Error,
            // not an Exception) or IllegalArgumentException for zero-area sizes —
            // catch Throwable so the source `frame` is always recycled before
            // returning null. Previously OOM here leaked a full-resolution frame.
            val scaled = try {
                Bitmap.createScaledBitmap(original, width, height, true)
            } catch (t: Throwable) {
                AppLog.w(TAG, "Thumbnail scale failed at ${timeUs}us for ${uri.redacted()}", t)
                null
            }
            if (scaled == null) {
                // Original frame is the only reference we own; recycle and bail.
                original.recycle()
                frame = null
                return null
            }
            if (scaled !== original) {
                original.recycle()
                frame = null
            }
            thumbnailCache.put(key, scaled)
            scaled
        } catch (e: Exception) {
            // Cooperative cancellation isn't possible here (sync API), but any
            // IO / setDataSource failure must still recycle the partial frame
            // before we return so we don't accumulate native bitmaps.
            frame?.recycle()
            AppLog.w(TAG, "Thumbnail extract failed at ${timeUs}us for ${uri.redacted()}", e)
            null
        } finally {
            retrieverLease.close()
        }
    }

    /** Extract a thumbnail at [width] while retaining the source media aspect ratio. */
    fun extractThumbnail(uri: Uri, timeUs: Long, width: Int): Bitmap? {
        val resolution = thumbnailAspectCache[uri.toString()] ?: getVideoResolution(uri).also {
            if (it.first > 0 && it.second > 0) {
                thumbnailAspectCache[uri.toString()] = it
            }
        }
        val (targetWidth, targetHeight) = aspectPreservingThumbnailSize(
            targetWidth = width,
            sourceWidth = resolution.first,
            sourceHeight = resolution.second,
        )
        return extractThumbnail(uri, timeUs, targetWidth, targetHeight)
    }

    suspend fun extractThumbnailStrip(
        uri: Uri,
        count: Int,
        width: Int = 80,
        height: Int = 45
    ): List<Bitmap> = withContext(Dispatchers.IO) {
        val timesUs = filmstripFrameTimesUs(getVideoDuration(uri), count)
        if (timesUs.isEmpty()) return@withContext emptyList()

        val cached = timesUs.associateWith { thumbnailCache.get(thumbnailCacheKey(uri, it, width, height)) }
        val missing = timesUs.filter { cached[it] == null }
        val extracted = if (missing.isEmpty()) {
            emptyMap()
        } else {
            val startedAt = android.os.SystemClock.elapsedRealtime()
            filmstripFrameSource.extract(uri, missing, width, height, resolveMimeType(uri)).also { frames ->
                frames.forEach { (timeUs, bitmap) ->
                    thumbnailCache.put(thumbnailCacheKey(uri, timeUs, width, height), bitmap)
                }
                AppLog.i(
                    TAG,
                    "Filmstrip: ${frames.size}/${missing.size} frames from the frame extractor in " +
                        "${android.os.SystemClock.elapsedRealtime() - startedAt} ms for ${uri.redacted()}"
                )
            }
        }
        timesUs.mapNotNull { timeUs ->
            cached[timeUs] ?: extracted[timeUs] ?: extractThumbnail(uri, timeUs, width, height)
        }
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    suspend fun export(
        tracks: List<Track>,
        config: ExportConfig,
        outputFile: File,
        timelineDurationMsOverride: Long? = null,
        resumeFromFile: File? = null,
        textOverlays: List<com.novacut.editor.model.TextOverlay> = emptyList(),
        imageOverlays: List<ImageOverlay> = emptyList(),
        lottieOverlays: List<LottieOverlaySpec> = emptyList(),
        trackedObjects: List<TrackedObject> = emptyList(),
        globalTransitions: List<GlobalTransition> = emptyList(),
        resumableOnInterruption: Boolean = false,
        onProgress: (Float) -> Unit = {},
        onComplete: () -> Unit = {},
        onError: (Exception) -> Unit = {},
        onFallbackApplied: (String) -> Unit = {},
    ) {
        if (!AudioCodec.isSupportedForExport(config.audioCodec)) {
            onError(UnsupportedAudioExportException(config.audioCodec))
            return
        }
        val requestedDurationMs = timelineDurationMsOverride?.coerceAtLeast(0L)
            ?: tracks.maxOfOrNull { track ->
                track.clips.maxOfOrNull { clip -> track.effectiveTimelineEndMs(clip) } ?: 0L
            }?.coerceAtLeast(0L) ?: 0L
        val storageCheck = ExportStoragePolicy.check(
            request = ExportStoragePolicy.request(
                durationMs = requestedDurationMs,
                config = config,
                tracks = tracks,
                sourceSizeBytes = { clip -> querySourceSize(context, clip.sourceUri).takeIf { it > 0L } },
            ),
            outputDirectory = outputFile.parentFile ?: context.cacheDir,
            cacheDirectory = context.cacheDir,
        )
        if (!storageCheck.canProceed) {
            val failure = requireNotNull(storageCheck.failure)
            onError(ExportStorageException(failure, context.exportStorageFailureMessage(failure)))
            return
        }
        // Atomic check-and-set to prevent two concurrent exports from racing
        synchronized(this) {
            if (_exportState.value == ExportState.EXPORTING) {
                AppLog.w(TAG, "Export already in progress")
                return
            }
            _exportState.value = ExportState.EXPORTING
            activeExportOutputFile = outputFile
            activeResumeSourceFile = resumeFromFile
            resumableExportOutput = outputFile.takeIf { resumableOnInterruption }
            interruptedResumable = false
            interruptedPartial = null
        }
        recordHealth(HealthEvent.EXPORT_ATTEMPT)
        _exportProgress.value = 0f
        _exportErrorMessage.value = null
        _exportFailureCause.value = null
        _exportWarningMessage.value = null
        _exportDegradationOutcome.value = null
        _trimOptimizationDisclosure.value = null

        val preRenderTempFiles = mutableListOf<File>()
        val degradationLedger = RenderDegradationLedger()
        try {
            val trimOptimizationDecision = evaluateTrimOptimization(
                tracks = tracks,
                config = config,
                outputExtension = outputFile.extension,
                textOverlayCount = textOverlays.size,
                imageOverlayCount = imageOverlays.size,
                lottieOverlayCount = lottieOverlays.size,
                trackedObjectCount = trackedObjects.count { it.isEnabled },
                globalTransitionCount = globalTransitions.size,
                resumeRequested = resumeFromFile != null,
            )
            AppLog.d(
                TAG,
                "Media3 trim optimization eligible=${trimOptimizationDecision.eligible} " +
                    "reason=${trimOptimizationDecision.reason}",
            )
            _trimOptimizationDisclosure.value =
                Media3TrimOptimizationPolicy.disclosureFor(trimOptimizationDecision)
            val sourceMetadataEntries = sourceMetadataEntries(tracks, config)
            val reversedTracks = preRenderReversedClips(tracks, preRenderTempFiles, onProgress)
            val processedTracks = if (config.forceConstantFrameRate) {
                preRenderConstantFrameRateClips(
                    tracks = reversedTracks,
                    frameRate = config.frameRate,
                    tempFiles = preRenderTempFiles,
                    onProgress = { progress -> onProgress(0.1f + progress * 0.1f) },
                )
            } else {
                reversedTracks
            }
            ensureExportActive("video pre-render")

            val transformerPlan = buildTransformerExportPlan(
                tracks = processedTracks,
                config = config,
                textOverlays = textOverlays,
                imageOverlays = imageOverlays,
                lottieOverlays = lottieOverlays,
                trackedObjects = trackedObjects,
                globalTransitions = globalTransitions,
                durationOverrideMs = timelineDurationMsOverride,
                trimOptimizationEnabled = trimOptimizationDecision.eligible,
                degradationLedger = degradationLedger,
            )

            startTransformerWithPolling(
                composition = transformerPlan.composition,
                mimeType = transformerPlan.mimeType,
                config = config,
                outputFile = outputFile,
                storageRequest = ExportStoragePolicy.request(
                    durationMs = requestedDurationMs,
                    config = config,
                    tracks = processedTracks,
                    sourceSizeBytes = { clip -> querySourceSize(context, clip.sourceUri).takeIf { it > 0L } },
                ),
                expectedDurationMs = requestedDurationMs,
                resumeFromFile = resumeFromFile,
                trimOptimizationEnabled = transformerPlan.trimOptimizationEnabled,
                degradationLedger = degradationLedger,
                metadataEntries = sourceMetadataEntries,
                onProgress = onProgress,
                onComplete = {
                    preRenderTempFiles.forEach { it.delete() }
                    onComplete()
                },
                onError = { e ->
                    preRenderTempFiles.forEach { it.delete() }
                    onError(e)
                },
                onFallbackApplied = onFallbackApplied,
            )
        } catch (e: CancellationException) {
            // User cancelled while pre-rendering or before the transformer
            // started. cancelExport() had no transformer to tear down in that
            // window, so the scratch files are cleaned up here instead. Not an
            // error — don't invoke onError; rethrow so the launching coroutine
            // finishes as cancelled (ExportDelegate handles this contract).
            AppLog.d(TAG, "Export cancelled during setup", e)
            preRenderTempFiles.forEach { it.delete() }
            if (_exportState.value == ExportState.EXPORTING) {
                _exportState.value = ExportState.CANCELLED
            }
            _exportProgress.value = 0f
            activeTransformer = null
            activeExportOutputFile = null
            activeResumeSourceFile = null
            if (preservedCancelledOutputPaths.remove(outputFile.absolutePath).not()) {
                runCatching { outputFile.delete() }
                runCatching { resumeFromFile?.delete() }
            }
            throw e
        } catch (e: Exception) {
            AppLog.e(TAG, "Export setup failed", e)
            preRenderTempFiles.forEach { it.delete() }
            // A service timeout during pre-render already recorded its own cause.
            if (e !is ExportInterruptedException) {
                failExport(ExportFailureCause.SETUP_FAILED, e.message ?: "Export setup failed")
            }
            _exportState.value = ExportState.ERROR
            _exportProgress.value = 0f
            activeTransformer = null
            activeExportOutputFile = null
            activeResumeSourceFile = null
            // Nothing was encoded yet. A resumable run that Android stopped keeps
            // the partial it was resuming from, so Resume still works.
            val keepResumeSource = e is ExportInterruptedException && interruptedResumable
            interruptedResumable = false
            interruptedPartial = null
            outputFile.delete()
            if (!keepResumeSource) runCatching { resumeFromFile?.delete() }
            onError(e)
        }
    }

    /**
     * Export a single mixed-down audio artifact containing no video track:
     * AAC in `.m4a`, PCM in `.wav` or Opus in `.ogg`. Every audible timeline
     * audio source — dedicated audio tracks plus the embedded audio of visual
     * tracks — is composited through the same per-clip volume / fade /
     * keyframe / track-gain processors used by the full export, whatever the
     * codec. Only the encoder and muxer differ (see [AudioFileTarget]).
     *
     * FLAC has no muxer and Opus needs the phone's encoder, so either fails
     * here with a named [AudioTargetRefusal] before any encoder work starts,
     * rather than silently producing a fallback file.
     */
    @androidx.annotation.OptIn(UnstableApi::class)
    suspend fun exportAudio(
        tracks: List<Track>,
        config: ExportConfig,
        outputFile: File,
        timelineDurationMsOverride: Long? = null,
        onProgress: (Float) -> Unit = {},
        onComplete: () -> Unit = {},
        onError: (Exception) -> Unit = {},
        onFallbackApplied: (String) -> Unit = {},
    ) {
        audioTargetRefusal(config)?.let { refusal ->
            onError(UnsupportedAudioExportException(config.audioCodec, refusal))
            return
        }
        val totalDurationMs = timelineDurationMsOverride?.coerceAtLeast(0L)
            ?: tracks.maxOfOrNull { track ->
                track.clips.maxOfOrNull { clip -> track.effectiveTimelineEndMs(clip) } ?: 0L
            }?.coerceAtLeast(0L) ?: 0L
        if (!beginExportSession(outputFile)) return
        val reversedTempFiles = mutableListOf<File>()
        try {
            val processedTracks = preRenderReversedClips(tracks, reversedTempFiles, onProgress)
            ensureExportActive("reversed-clip pre-render")
            val sourceMetadataEntries = sourceMetadataEntries(tracks, config)
            val composition = buildAudioOnlyComposition(processedTracks, totalDurationMs)
            startTransformerWithPolling(
                composition = composition,
                // Ignored: the composition carries no video sequence, so the
                // muxer emits an audio-only track set regardless of this hint.
                mimeType = MimeTypes.VIDEO_H264,
                config = config,
                outputFile = outputFile,
                storageRequest = ExportStoragePolicy.request(
                    durationMs = totalDurationMs,
                    config = config,
                    tracks = processedTracks,
                    sourceSizeBytes = { clip -> querySourceSize(context, clip.sourceUri).takeIf { it > 0L } },
                ),
                expectedDurationMs = totalDurationMs,
                metadataEntries = sourceMetadataEntries,
                onProgress = onProgress,
                onComplete = { reversedTempFiles.forEach { it.delete() }; onComplete() },
                onError = { e -> reversedTempFiles.forEach { it.delete() }; onError(e) },
                onFallbackApplied = onFallbackApplied,
            )
        } catch (e: CancellationException) {
            failExportSession(outputFile, reversedTempFiles, cancelled = true)
            throw e
        } catch (e: Exception) {
            AppLog.e(TAG, "Audio export setup failed", e)
            failExportSession(outputFile, reversedTempFiles, cancelled = false, message = e.message)
            onError(e)
        }
    }

    /**
     * Export one deterministic file per audible timeline audio track (a "stem"
     * set), in the same format [exportAudio] would write for [config]'s audio
     * codec. Tracks are emitted in timeline index order; each stem carries that
     * track's own gain / fade / keyframe automation. Visual tracks contribute a
     * stem only when they carry embedded audio. Returns nothing directly —
     * [onComplete] receives the ordered list of written files so the caller can
     * record the full output set. A failure on any stem aborts the set and never
     * falls back to a video artifact.
     */
    @androidx.annotation.OptIn(UnstableApi::class)
    suspend fun exportAudioStems(
        tracks: List<Track>,
        config: ExportConfig,
        outputFileFor: (index: Int, trackName: String) -> File,
        timelineDurationMsOverride: Long? = null,
        onProgress: (Float) -> Unit = {},
        onComplete: (List<File>) -> Unit = {},
        onError: (Exception) -> Unit = {},
        onFallbackApplied: (String) -> Unit = {},
    ) {
        audioTargetRefusal(config)?.let { refusal ->
            onError(UnsupportedAudioExportException(config.audioCodec, refusal))
            return
        }
        val totalDurationMs = timelineDurationMsOverride?.coerceAtLeast(0L)
            ?: tracks.maxOfOrNull { track ->
                track.clips.maxOfOrNull { clip -> track.effectiveTimelineEndMs(clip) } ?: 0L
            }?.coerceAtLeast(0L) ?: 0L
        val stemTracks = buildAudioMixdownTracks(tracks)
            .filter { isTrackAudibleForMix(it, tracks.filter { t -> t.isSolo }.map { t -> t.id }.toSet()) }
            .sortedBy { it.index }
        if (stemTracks.isEmpty()) {
            onError(IllegalStateException("No audible audio tracks to export as stems"))
            return
        }
        // Reserve the primary output up front so cancellation deletes it.
        val firstFile = outputFileFor(0, stemTrackName(stemTracks[0], 0))
        if (!beginExportSession(firstFile)) return
        val reversedTempFiles = mutableListOf<File>()
        val written = mutableListOf<File>()
        try {
            val processedTracks = preRenderReversedClips(tracks, reversedTempFiles, onProgress)
            ensureExportActive("reversed-clip pre-render")
            val sourceMetadataEntries = sourceMetadataEntries(tracks, config)
            val processedStems = buildAudioMixdownTracks(processedTracks)
                .filter { it.id in stemTracks.map { s -> s.id }.toSet() }
                .sortedBy { it.index }
            processedStems.forEachIndexed { index, stem ->
                ensureExportActive("stem ${index + 1}")
                val outFile = if (index == 0) firstFile
                    else outputFileFor(index, stemTrackName(stem, index))
                activeExportOutputFile = outFile
                val composition = buildSingleTrackAudioComposition(stem, totalDurationMs)
                var stemError: Exception? = null
                startTransformerWithPolling(
                    composition = composition,
                    mimeType = MimeTypes.VIDEO_H264,
                    config = config,
                    outputFile = outFile,
                    storageRequest = ExportStoragePolicy.request(
                        durationMs = totalDurationMs,
                        config = config,
                        tracks = listOf(stem),
                        sourceSizeBytes = { clip -> querySourceSize(context, clip.sourceUri).takeIf { it > 0L } },
                    ),
                    expectedDurationMs = totalDurationMs,
                    metadataEntries = sourceMetadataEntries,
                    onProgress = { p ->
                        val base = index.toFloat() / processedStems.size
                        onProgress(base + p / processedStems.size)
                    },
                    onComplete = { written.add(outFile) },
                    onError = { e -> stemError = e },
                    onFallbackApplied = onFallbackApplied,
                    // Keep the session EXPORTING between stems; only the final
                    // COMPLETE is published after the whole set succeeds.
                    markCompleteOnFinish = false,
                )
                stemError?.let { throw it }
            }
            reversedTempFiles.forEach { it.delete() }
            _exportState.value = ExportState.COMPLETE
            _exportProgress.value = 1f
            activeExportOutputFile = null
            onComplete(written.toList())
        } catch (e: CancellationException) {
            written.forEach { runCatching { it.delete() } }
            failExportSession(firstFile, reversedTempFiles, cancelled = true)
            throw e
        } catch (e: Exception) {
            AppLog.e(TAG, "Stem export failed", e)
            written.forEach { runCatching { it.delete() } }
            failExportSession(firstFile, reversedTempFiles, cancelled = false, message = e.message)
            onError(e)
        }
    }

    private fun stemTrackName(track: Track, index: Int): String =
        "${track.type.name.lowercase()}${track.index + 1}"

    /** Atomic check-and-set of the export state machine shared by audio exports. */
    private fun beginExportSession(outputFile: File): Boolean {
        synchronized(this) {
            if (_exportState.value == ExportState.EXPORTING) {
                AppLog.w(TAG, "Export already in progress")
                return false
            }
            _exportState.value = ExportState.EXPORTING
            activeExportOutputFile = outputFile
            activeResumeSourceFile = null
            resumableExportOutput = null
        }
        recordHealth(HealthEvent.EXPORT_ATTEMPT)
        _exportProgress.value = 0f
        _exportErrorMessage.value = null
        _exportFailureCause.value = null
        _exportWarningMessage.value = null
        _trimOptimizationDisclosure.value = null
        return true
    }

    private fun failExportSession(
        outputFile: File,
        reversedTempFiles: List<File>,
        cancelled: Boolean,
        message: String? = null,
    ) {
        reversedTempFiles.forEach { it.delete() }
        if (cancelled) {
            if (_exportState.value == ExportState.EXPORTING) {
                _exportState.value = ExportState.CANCELLED
            }
        } else {
            failExport(ExportFailureCause.AUDIO_ENCODE_FAILED, message ?: "Audio export failed")
            _exportState.value = ExportState.ERROR
        }
        _exportProgress.value = 0f
        activeTransformer = null
        activeExportOutputFile = null
        activeResumeSourceFile = null
        runCatching { outputFile.delete() }
    }

    /**
     * Whether the reverse pre-render backend is usable on this device. Export
     * preflight probes this so an unavailable backend is disclosed before work
     * starts instead of degrading to forward video mid-render.
     */
    fun isReverseRenderAvailable(): Boolean = ffmpegEngine.isAvailable()

    private suspend fun preRenderReversedClips(
        tracks: List<Track>,
        tempFiles: MutableList<File>,
        onProgress: (Float) -> Unit
    ): List<Track> {
        val reversedClips = tracks.flatMap { track ->
            track.clips.filter { it.isReversed }.map { track to it }
        }
        if (reversedClips.isEmpty()) return tracks

        // Both remaining fallbacks below are visible to export preflight, which
        // requires the user to accept them before this runs. Repeat the
        // disclosure at the point where the fallback is actually applied so
        // the completed export never looks indistinguishable from a faithful
        // reverse render.
        val reverseRenderAvailable = ffmpegEngine.isAvailable()
        if (!reverseRenderAvailable) {
            reversedClips.forEach { (_, clip) ->
                reverseRenderFallbackMessage(
                    clipId = clip.id,
                    clipDurationMs = clip.trimEndMs - clip.trimStartMs,
                    reverseRenderAvailable = false,
                )?.let(::appendExportWarning)
            }
            return tracks
        }

        val maxReverseDurationMs = MAX_REVERSE_CLIP_DURATION_MS
        val clipReplacements = mutableMapOf<String, Clip>()

        for ((index, pair) in reversedClips.withIndex()) {
            // cancelExport() has no transformer to cancel while FFmpeg owns
            // this phase — honor the CANCELLED state between clips so a
            // cancelled export stops queueing minutes of reverse renders.
            if (_exportState.value != ExportState.EXPORTING) break
            val (_, clip) = pair
            val clipDurationMs = clip.trimEndMs - clip.trimStartMs
            reverseRenderFallbackMessage(
                clipId = clip.id,
                clipDurationMs = clipDurationMs,
                reverseRenderAvailable = true,
                maxDurationMs = maxReverseDurationMs,
            )?.let { fallbackMessage ->
                AppLog.w(TAG, fallbackMessage)
                appendExportWarning(fallbackMessage)
                continue
            }

            val tempFile = File(context.cacheDir, "reverse_${clip.id}_${System.nanoTime()}.mp4")
            // Registered before the encode so a cancelled export cleans up the partial file too.
            tempFiles.add(tempFile)
            // Audio-less sources have no [0:a] to areverse — mapping it
            // aborted the render and silently fell back to forward video.
            val hasAudio = hasAudioTrack(clip.sourceUri)
            // A cancel or a service timeout ends the FFmpeg session at once instead of
            // letting it encode to the end while the export already counts as stopped.
            val success = runWhileExporting(_exportState, stopped = { ensureExportActive("reverse pre-render") }) {
                ffmpegEngine.reverseClipToFile(
                    inputUri = clip.sourceUri,
                    outputFile = tempFile,
                    trimStartMs = clip.trimStartMs,
                    trimEndMs = clip.trimEndMs,
                    hasAudio = hasAudio,
                    onProgress = { p ->
                        val base = index.toFloat() / reversedClips.size
                        val weight = 1f / reversedClips.size
                        onProgress((base + p * weight) * 0.1f)
                    }
                )
            }

            if (success && tempFile.exists() && tempFile.length() > 0) {
                val reversedDurationMs = getVideoDuration(android.net.Uri.fromFile(tempFile))
                    .takeIf { it > 0 } ?: clipDurationMs
                clipReplacements[clip.id] = clip.copy(
                    sourceUri = android.net.Uri.fromFile(tempFile),
                    trimStartMs = 0L,
                    trimEndMs = reversedDurationMs,
                    sourceDurationMs = reversedDurationMs,
                    isReversed = false
                )
                AppLog.d(TAG, "Pre-rendered reversed clip ${clip.id} → ${tempFile.name}")
            } else {
                tempFile.delete()
                // Fail closed. Continuing here would export forward video for a
                // clip the timeline shows reversed, with nothing but a log line
                // to say so.
                throw ExportStageException(
                    stage = "reverse-render",
                    subjectId = clip.id,
                    message = "Reverse rendering failed for clip ${clip.id}. " +
                        "Export stopped so it cannot ship forward video in place of the reversed clip."
                )
            }
        }

        if (clipReplacements.isEmpty()) return tracks

        return tracks.map { track ->
            track.copy(clips = track.clips.map { clip ->
                clipReplacements[clip.id] ?: clip
            })
        }
    }

    private suspend fun preRenderConstantFrameRateClips(
        tracks: List<Track>,
        frameRate: Int,
        tempFiles: MutableList<File>,
        onProgress: (Float) -> Unit,
    ): List<Track> {
        val visualClips = tracks.flatMap { track ->
            if (track.type == TrackType.VIDEO || track.type == TrackType.OVERLAY) {
                track.clips
                    .filterNot { clip -> isImageUri(clip.sourceUri) }
                    .map { track to it }
            } else {
                emptyList()
            }
        }
        if (visualClips.isEmpty()) return tracks
        if (!ffmpegEngine.isAvailable()) {
            throw ExportStageException(
                stage = "cfr-normalize",
                subjectId = null,
                message = "Constant frame-rate export requires the bundled frame-normalization backend.",
            )
        }

        val clipReplacements = mutableMapOf<String, Clip>()
        for ((index, pair) in visualClips.withIndex()) {
            ensureExportActive("constant frame-rate pre-render")
            val (_, clip) = pair
            val tempFile = File(context.cacheDir, "cfr_${clip.id}_${System.nanoTime()}.mp4")
            tempFiles.add(tempFile)
            val success = runWhileExporting(_exportState, stopped = { ensureExportActive("constant frame-rate pre-render") }) {
                ffmpegEngine.normalizeVideoFrameRate(
                    inputUri = clip.sourceUri,
                    outputFile = tempFile,
                    frameRate = frameRate,
                    onProgress = { progress ->
                        val base = index.toFloat() / visualClips.size
                        val weight = 1f / visualClips.size
                        onProgress(base + progress * weight)
                    },
                )
            }
            if (!success || !tempFile.isFile || tempFile.length() <= 0L) {
                throw ExportStageException(
                    stage = "cfr-normalize",
                    subjectId = clip.id,
                    message = "Constant frame-rate normalization failed for clip ${clip.id}.",
                )
            }
            val normalizedDurationMs = getVideoDuration(Uri.fromFile(tempFile))
                .takeIf { it > 0L }
                ?: clip.sourceDurationMs
            val safeTrimStartMs = clip.trimStartMs.coerceIn(0L, (normalizedDurationMs - 1L).coerceAtLeast(0L))
            val safeTrimEndMs = clip.trimEndMs.coerceIn(
                (safeTrimStartMs + 1L).coerceAtMost(normalizedDurationMs),
                normalizedDurationMs.coerceAtLeast(safeTrimStartMs + 1L),
            )
            clipReplacements[clip.id] = clip.copy(
                sourceUri = Uri.fromFile(tempFile),
                sourceDurationMs = normalizedDurationMs,
                trimStartMs = safeTrimStartMs,
                trimEndMs = safeTrimEndMs,
            )
        }

        return tracks.map { track ->
            track.copy(clips = track.clips.map { clip -> clipReplacements[clip.id] ?: clip })
        }
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    suspend fun exportMixed(
        plan: MixedRenderComposer.CompositionPlan,
        tracks: List<Track>,
        config: ExportConfig,
        outputFile: File,
        textOverlays: List<com.novacut.editor.model.TextOverlay> = emptyList(),
        imageOverlays: List<ImageOverlay> = emptyList(),
        lottieOverlays: List<LottieOverlaySpec> = emptyList(),
        trackedObjects: List<TrackedObject> = emptyList(),
        onProgress: (Float) -> Unit = {},
        onComplete: () -> Unit = {},
        onError: (Exception) -> Unit = {},
        onFallbackApplied: (String) -> Unit = {},
    ): Boolean {
        if (plan.benefit != MixedRenderComposer.Benefit.Mixed || !plan.needsConcat) return false
        if (config.forceConstantFrameRate) {
            AppLog.d(TAG, "Mixed export skipped: constant frame rate requires one rendered cadence")
            return false
        }
        if (tracks.any { it.timelineOffsetMs != 0L }) {
            AppLog.d(TAG, "Mixed export skipped: per-track timeline offsets require full Transformer composition")
            return false
        }
        if (textOverlays.isNotEmpty() || imageOverlays.isNotEmpty() ||
            lottieOverlays.isNotEmpty() || trackedObjects.any { it.isEnabled } ||
            config.drawsCaptions(tracks)
        ) {
            AppLog.d(TAG, "Mixed export skipped: overlays or tracked objects require whole-timeline Transformer")
            return false
        }
        if (!ffmpegEngine.isAvailable()) {
            AppLog.d(TAG, "Mixed export skipped: FFmpeg concat unavailable")
            return false
        }

        preflightMixedStreamCopyRuns(plan, tracks, config)?.let { reason ->
            AppLog.d(TAG, "Mixed export skipped: $reason")
            return false
        }

        val storageCheck = ExportStoragePolicy.check(
            request = ExportStoragePolicy.request(
                durationMs = tracks.maxOfOrNull { track ->
                    track.clips.maxOfOrNull { clip -> track.effectiveTimelineEndMs(clip) } ?: 0L
                }?.coerceAtLeast(0L) ?: 0L,
                config = config,
                tracks = tracks,
                mixedRender = true,
                sourceSizeBytes = { clip -> querySourceSize(context, clip.sourceUri).takeIf { it > 0L } },
            ),
            outputDirectory = outputFile.parentFile ?: context.cacheDir,
            cacheDirectory = context.cacheDir,
        )
        if (!storageCheck.canProceed) {
            val failure = requireNotNull(storageCheck.failure)
            onError(ExportStorageException(failure, context.exportStorageFailureMessage(failure)))
            return true
        }

        synchronized(this) {
            if (_exportState.value == ExportState.EXPORTING) {
                AppLog.w(TAG, "Export already in progress")
                return true
            }
            _exportState.value = ExportState.EXPORTING
            activeExportOutputFile = outputFile
        }
        recordHealth(HealthEvent.EXPORT_ATTEMPT)
        _exportProgress.value = 0f
        _exportErrorMessage.value = null
        _exportFailureCause.value = null
        _exportWarningMessage.value = null
        _exportDegradationOutcome.value = null
        _trimOptimizationDisclosure.value = null

        val parentDir = outputFile.parentFile ?: context.cacheDir
        val tempDir = File(
            parentDir,
            ".clearcut-mixed-${MixedRenderComposer.sanitiseStem(outputFile.nameWithoutExtension)}-" +
                System.currentTimeMillis()
        )
        val runWeightSum = plan.runs.sumOf { it.run.durationMs.coerceAtLeast(1L) }
        val concatWeight = (runWeightSum / 20L).coerceAtLeast(1L)
        val totalWeight = (runWeightSum + concatWeight).coerceAtLeast(1L)
        val degradationLedger = RenderDegradationLedger()
        var completedWeight = 0L

        fun publishMixedProgress(baseWeight: Long, stepWeight: Long, progress: Float) {
            val mixedProgress = (
                baseWeight.toDouble() + stepWeight.toDouble() * progress.coerceIn(0f, 1f)
            ) / totalWeight.toDouble()
            val clamped = mixedProgress.toFloat().coerceIn(0f, 0.99f)
            _exportProgress.value = clamped
            onProgress(clamped)
        }

        return try {
            withContext(Dispatchers.IO) { tempDir.mkdirs() }
            val outputsByName = mutableMapOf<String, File>()
            val sourceMetadataEntries = sourceMetadataEntries(tracks, config)

            for (execution in plan.runs.sortedBy { it.index }) {
                ensureExportActive("mixed run ${execution.index}")
                val stepWeight = execution.run.durationMs.coerceAtLeast(1L)
                val runOutput = File(tempDir, execution.outputFileName)
                when (execution.engine) {
                    MixedRenderComposer.Engine.STREAM_COPY -> {
                        val runTracks = MixedRenderExportPlanner.sliceTracksForRun(
                            tracks = tracks,
                            run = execution.run,
                            normaliseTimelineStart = false
                        )
                        val eligibility = streamCopyEngine.analyze(runTracks, hasEffectsOrOverlays = false, colorPolicy = config.colorPolicy)
                        if (!eligibility.eligible) {
                            throw IllegalStateException(
                                "Mixed stream-copy run ${execution.index} is not eligible: ${eligibility.reason}"
                            )
                        }
                        requireStorageImmediatelyBeforeOutput(
                            request = ExportStoragePolicy.request(
                                durationMs = execution.run.durationMs,
                                config = config,
                                tracks = runTracks,
                                sourceSizeBytes = { clip -> querySourceSize(context, clip.sourceUri).takeIf { it > 0L } },
                            ),
                            outputFile = runOutput,
                        )
                        val ok = streamCopyEngine.execute(
                            e = eligibility,
                            outputPath = runOutput.absolutePath,
                            onProgress = { progress ->
                                publishMixedProgress(completedWeight, stepWeight, progress)
                            }
                        )
                        if (!ok) {
                            throw IllegalStateException("Mixed stream-copy run ${execution.index} failed")
                        }
                    }
                    MixedRenderComposer.Engine.TRANSFORMER -> {
                        val runTracks = MixedRenderExportPlanner.sliceTracksForRun(
                            tracks = tracks,
                            run = execution.run,
                            normaliseTimelineStart = true
                        )
                        val transformerPlan = buildTransformerExportPlan(
                            tracks = runTracks,
                            config = config,
                            textOverlays = emptyList(),
                            imageOverlays = emptyList(),
                            lottieOverlays = emptyList(),
                            trackedObjects = emptyList(),
                            degradationLedger = degradationLedger,
                        )
                        var segmentError: Exception? = null
                        startTransformerWithPolling(
                            composition = transformerPlan.composition,
                            mimeType = transformerPlan.mimeType,
                            config = config,
                            outputFile = runOutput,
                            storageRequest = ExportStoragePolicy.request(
                                durationMs = execution.run.durationMs,
                                config = config,
                                tracks = runTracks,
                                sourceSizeBytes = { clip -> querySourceSize(context, clip.sourceUri).takeIf { it > 0L } },
                            ),
                            expectedDurationMs = execution.run.durationMs,
                            degradationLedger = degradationLedger,
                            metadataEntries = sourceMetadataEntries,
                            onProgress = { progress ->
                                publishMixedProgress(completedWeight, stepWeight, progress)
                            },
                            onComplete = {
                                publishMixedProgress(completedWeight, stepWeight, 1f)
                            },
                            onError = { error -> segmentError = error },
                            onFallbackApplied = onFallbackApplied,
                            markCompleteOnFinish = false
                        )
                        segmentError?.let { throw it }
                    }
                }
                ensureVerifiedExportOutput(
                    outputFile = runOutput,
                    label = "Mixed run ${execution.index}",
                    expectedDurationMs = execution.run.durationMs,
                    config = config,
                )
                outputsByName[execution.outputFileName] = runOutput
                completedWeight += stepWeight
                publishMixedProgress(completedWeight, 1L, 0f)
            }

            ensureExportActive("mixed concat")
            val concat = plan.concat ?: return false
            val concatInputs = concat.inputs.map { name ->
                outputsByName[name] ?: throw IllegalStateException("Mixed concat input missing: $name")
            }
            requireStorageImmediatelyBeforeOutput(
                request = ExportStoragePolicy.request(
                    durationMs = tracks.maxOfOrNull { track ->
                        track.clips.maxOfOrNull { clip -> track.effectiveTimelineEndMs(clip) } ?: 0L
                    }?.coerceAtLeast(0L) ?: 0L,
                    config = config,
                    tracks = tracks.map { track ->
                        track.copy(clips = track.clips.map { it.copy(isReversed = false) })
                    },
                    sourceSizeBytes = { clip -> querySourceSize(context, clip.sourceUri).takeIf { it > 0L } },
                ),
                outputFile = outputFile,
            )
            activeExportOutputFile = outputFile
            val concatOk = runWhileExporting(_exportState, stopped = { ensureExportActive("mixed concat") }) {
                ffmpegEngine.concat(
                    inputFiles = concatInputs,
                    outputFile = outputFile,
                    onProgress = { progress ->
                        publishMixedProgress(completedWeight, concatWeight, progress)
                    }
                )
            }
            if (!concatOk) {
                throw IllegalStateException("Mixed FFmpeg concat failed")
            }
            ensureVerifiedExportOutput(
                outputFile = outputFile,
                label = "Mixed concat",
                expectedDurationMs = tracks.maxOfOrNull { track ->
                    track.clips.maxOfOrNull { clip -> track.effectiveTimelineEndMs(clip) } ?: 0L
                }?.coerceAtLeast(0L) ?: 0L,
                config = config,
            )

            synchronized(this) {
                // A cancel or service timeout during the concat outranks the finished file.
                ensureExportActive("mixed finish")
                _exportState.value = ExportState.COMPLETE
            }
            _exportProgress.value = 1f
            activeExportOutputFile = null
            onProgress(1f)
            onComplete()
            true
        } catch (e: CancellationException) {
            AppLog.d(TAG, "Mixed export cancelled", e)
            if (_exportState.value == ExportState.EXPORTING) {
                _exportState.value = ExportState.CANCELLED
            }
            _exportProgress.value = 0f
            activeTransformer = null
            activeExportOutputFile = null
            runCatching { outputFile.delete() }
            throw e
        } catch (e: Exception) {
            AppLog.e(TAG, "Mixed export failed", e)
            // After a service timeout a run or the concat can fail on its own
            // (its output was deleted); the timeout is still why the export stopped.
            val interrupted = e as? ExportInterruptedException ?: interruptionOrNull()
            if (interrupted == null) {
                failExport(ExportFailureCause.MIXED_RENDER_FAILED, e.message ?: "Mixed export failed")
            }
            _exportState.value = ExportState.ERROR
            _exportProgress.value = 0f
            activeTransformer = null
            activeExportOutputFile = null
            runCatching { outputFile.delete() }
            onError(interrupted ?: e)
            true
        } finally {
            runCatching { tempDir.deleteRecursively() }
        }
    }

    private fun preflightMixedStreamCopyRuns(
        plan: MixedRenderComposer.CompositionPlan,
        tracks: List<Track>,
        config: ExportConfig,
    ): String? {
        for (execution in plan.runs) {
            if (execution.engine != MixedRenderComposer.Engine.STREAM_COPY) continue
            val runTracks = MixedRenderExportPlanner.sliceTracksForRun(
                tracks = tracks,
                run = execution.run,
                normaliseTimelineStart = false
            )
            val eligibility = streamCopyEngine.analyze(runTracks, hasEffectsOrOverlays = false, colorPolicy = config.colorPolicy)
            if (!eligibility.eligible) {
                return "stream-copy run ${execution.index} is not eligible: ${eligibility.reason}"
            }
        }
        return null
    }

    /** The typed failure for an export Android stopped from outside, or null. */
    private fun interruptionOrNull(preservedPartial: File? = null): ExportInterruptedException? =
        if (_exportFailureCause.value == ExportFailureCause.SERVICE_TIMEOUT) {
            ExportInterruptedException(_exportErrorMessage.value ?: "Export interrupted", preservedPartial)
        } else {
            null
        }

    /**
     * Clears only the handles this run still owns. A batch can start its next
     * export while an old polling loop unwinds, and that loop must not clear
     * the new run's transformer or files.
     */
    private fun releaseRunHandles(transformer: Transformer, outputFile: File, resumeFromFile: File?) {
        synchronized(this) {
            if (activeTransformer === transformer) activeTransformer = null
            if (activeExportOutputFile == outputFile) activeExportOutputFile = null
            if (activeResumeSourceFile == resumeFromFile) activeResumeSourceFile = null
        }
    }

    private fun ensureExportActive(step: String) {
        when (_exportState.value) {
            ExportState.EXPORTING -> Unit
            ExportState.CANCELLED -> throw CancellationException("Export cancelled during $step")
            ExportState.ERROR -> throw interruptionOrNull() ?: IllegalStateException(
                _exportErrorMessage.value ?: "Export failed during $step"
            )
            else -> throw CancellationException("Export stopped during $step")
        }
    }

    private fun ensureNonEmptyExportOutput(outputFile: File, label: String) {
        if (!outputFile.exists() || outputFile.length() <= 0L) {
            throw IllegalStateException("$label produced an empty output file")
        }
    }

    private fun ensureVerifiedExportOutput(
        outputFile: File,
        label: String,
        expectedDurationMs: Long,
        config: ExportConfig,
    ) {
        ensureNonEmptyExportOutput(outputFile, label)
        val verification = ExportOutputVerifier.verify(
            outputFile = outputFile,
            expectVideo = true,
            expectedDurationMs = expectedDurationMs,
            requireFastStart = config.requiresStreamSafeOutput(outputFile.extension),
        )
        if (!verification.valid) {
            throw IllegalStateException(
                "$label failed output verification: ${verification.reason ?: "invalid output"}"
            )
        }
    }

    private fun resolveTrimOptimizationInputMimeType(tracks: List<Track>): String? {
        val clip = tracks
            .filter { it.clips.isNotEmpty() }
            .flatMap { it.clips }
            .singleOrNull()
            ?: return null
        return resolveMimeType(clip.sourceUri)
    }

    private fun encoderSafeOutputDimensions(config: ExportConfig): Pair<Int, Int> {
        val (width, height) = config.resolution.forAspect(config.aspectRatio)
        val safe = Media3ExportRobustnessPolicy.encoderSafeDimensions(width, height)
        return safe.width to safe.height
    }

    private fun evaluateTrimOptimization(
        tracks: List<Track>,
        config: ExportConfig,
        outputExtension: String,
        textOverlayCount: Int,
        imageOverlayCount: Int,
        lottieOverlayCount: Int,
        trackedObjectCount: Int,
        globalTransitionCount: Int,
        resumeRequested: Boolean,
    ): Media3TrimOptimizationPolicy.Decision {
        val inputMimeType = resolveTrimOptimizationInputMimeType(tracks)
        return Media3TrimOptimizationPolicy.evaluate(
            tracks = tracks,
            config = config,
            inputMimeType = inputMimeType,
            outputExtension = outputExtension,
            textOverlayCount = textOverlayCount,
            imageOverlayCount = imageOverlayCount,
            lottieOverlayCount = lottieOverlayCount,
            trackedObjectCount = trackedObjectCount,
            globalTransitionCount = globalTransitionCount,
            resumeRequested = resumeRequested,
        )
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    private fun buildTransformerExportPlan(
        tracks: List<Track>,
        config: ExportConfig,
        textOverlays: List<com.novacut.editor.model.TextOverlay>,
        imageOverlays: List<ImageOverlay>,
        lottieOverlays: List<LottieOverlaySpec>,
        trackedObjects: List<TrackedObject>,
        globalTransitions: List<GlobalTransition> = emptyList(),
        durationOverrideMs: Long? = null,
        trimOptimizationEnabled: Boolean = false,
        degradationLedger: RenderDegradationLedger? = null,
    ): TransformerExportPlan {
        val compositionPlan = CompositionPlanBuilder.build(
            tracks = tracks,
            additionalDurationsMs = listOf(
                textOverlays.maxOfOrNull { it.endTimeMs } ?: 0L,
                imageOverlays.maxOfOrNull { it.endTimeMs } ?: 0L,
                lottieOverlays.maxOfOrNull { it.endTimeMs } ?: 0L,
            ),
        )
        // Media3 composites lower input IDs above later inputs. The pure plan
        // lists picture tracks top lane first, in timeline order, so overlays
        // stay above base video and a moved track moves its layer in both
        // preview and export.
        val visibleVideoTracks = compositionPlan.visualTracks
        if (visibleVideoTracks.isEmpty()) {
            throw IllegalStateException("No video clips to export")
        }
        val soloTrackIds = compositionPlan.soloTrackIds
        val (targetW, targetH) = encoderSafeOutputDimensions(config)

        val totalTimelineDurationMs = durationOverrideMs?.coerceAtLeast(0L)
            ?: compositionPlan.durationMs
        val reversedCount = visibleVideoTracks.sumOf { track -> track.clips.count { it.isReversed } }
        if (reversedCount > 0) {
            AppLog.w(TAG, "Export: $reversedCount reversed clip(s) not pre-rendered (FFmpeg unavailable or over limit)")
        }
        val burnedCaptions = if (config.burnSubtitles) captionsOnTimeline(tracks) else emptyList()
        val hdrOverlaySummary = HdrOverlayAssetInspector.inspect(
            context = context,
            textOverlays = textOverlays,
            imageOverlays = imageOverlays,
            watermark = config.watermark,
            captions = burnedCaptions,
        )
        val colorPlan = ColorRenderPlanner.plan(
            policy = config.colorPolicy,
            visualTracks = visibleVideoTracks,
            totalDurationMs = totalTimelineDurationMs,
            codec = if (config.transparentBackground) VideoCodec.VP9 else config.codec,
            overlays = hdrOverlaySummary,
            device = HdrDeviceSupport.current,
            isStill = { isImageUri(it.sourceUri) },
            decoderToneMaps = HdrDeviceSupport::decoderToneMaps,
        )
        colorPlan.blockers.firstOrNull()?.let { issue ->
            throw ExportStageException(
                stage = "Color policy",
                subjectId = null,
                message = context.getString(issue.messageRes),
            )
        }
        val hdrOutput = colorPlan.hdrMode == ColorHdrMode.KEEP_HDR && colorPlan.expected.isHdr
        HdrOverlayPolicy.throwIfSamplerBudgetExceeded(
            HdrOverlayPolicy.evaluate(
                hdrRequested = hdrOutput,
                codec = config.codec,
                overlays = hdrOverlaySummary,
            )
        )
        val visualTrackSequences = buildVideoSequences(
            visibleVideoTracks = visibleVideoTracks,
            soloTrackIds = soloTrackIds,
            tracks = tracks,
            totalTimelineDurationMs = totalTimelineDurationMs,
            config = config,
            targetW = targetW,
            globalTransitions = globalTransitions,
            targetH = targetH,
            textOverlays = textOverlays,
            imageOverlays = imageOverlays,
            lottieOverlays = lottieOverlays,
            trackedObjects = trackedObjects,
            captions = burnedCaptions,
            hdrOutput = hdrOutput,
            degradationLedger = degradationLedger,
        )
        val unsupportedTrackBlendModes = visualTrackSequences
            .count { it.compositorLayer.blendMode != BlendMode.NORMAL }
        if (unsupportedTrackBlendModes > 0) {
            AppLog.w(
                TAG,
                "Export: $unsupportedTrackBlendModes track blend mode(s) render with normal alpha " +
                    "because Media3's public compositor settings expose alpha/transform only"
            )
        }

        val audioSequences = buildAudioSequences(tracks, soloTrackIds, totalTimelineDurationMs)
        val allSequences = buildList {
            visualTrackSequences.forEach { add(it.sequence) }
            addAll(audioSequences)
        }
        val hasEmbeddedVisualAudio = visualTrackSequences.any { it.hasEmbeddedAudio }

        val composition = CompositionBuilder.build(
            CompositionBuildRequest(
                sequences = allSequences,
                hasAudioTracks = audioSequences.isNotEmpty(),
                hasEmbeddedVisualAudio = hasEmbeddedVisualAudio,
                targetWidth = targetW,
                targetHeight = targetH,
                hasMultipleVideoSequences = visualTrackSequences.size > 1,
                hdrMode = colorPlan.hdrMode,
                compositorLayers = visualTrackSequences.map { it.compositorLayer },
                pinOutputSize = !trimOptimizationEnabled,
            )
        )

        val mimeType = if (config.transparentBackground) {
            MimeTypes.VIDEO_VP9
        } else when (config.codec) {
            VideoCodec.HEVC -> MimeTypes.VIDEO_H265
            VideoCodec.H264 -> MimeTypes.VIDEO_H264
            VideoCodec.AV1 -> MimeTypes.VIDEO_AV1
            VideoCodec.VP9 -> MimeTypes.VIDEO_VP9
        }

        return TransformerExportPlan(
            composition = composition,
            mimeType = mimeType,
            trimOptimizationEnabled = trimOptimizationEnabled,
        )
    }

    /**
     * Normalise the timeline into audio-only tracks for a standalone audio
     * mixdown / stem export. Dedicated audio tracks pass through unchanged;
     * visual tracks are re-typed as audio and reduced to just the clips whose
     * source actually carries an audio track (silent visual clips become gaps),
     * so the shared [buildAudioSequences] path can apply the same gain / fade /
     * keyframe automation without pulling in a video sequence.
     */
    private fun buildAudioMixdownTracks(tracks: List<Track>): List<Track> {
        return tracks.mapNotNull { track ->
            when (track.type) {
                TrackType.AUDIO -> track.takeIf { it.clips.isNotEmpty() }
                else -> {
                    val audible = track.clips.filter { hasAudioTrack(it.sourceUri) }
                    if (audible.isEmpty()) null
                    else track.copy(type = TrackType.AUDIO, clips = audible)
                }
            }
        }
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    private fun buildAudioOnlyComposition(
        tracks: List<Track>,
        totalTimelineDurationMs: Long,
    ): Composition {
        val mixdownTracks = buildAudioMixdownTracks(tracks)
        val soloTrackIds = mixdownTracks.filter { it.isSolo }.map { it.id }.toSet()
        val audioSequences = buildAudioSequences(mixdownTracks, soloTrackIds, totalTimelineDurationMs)
        if (audioSequences.isEmpty()) {
            throw IllegalStateException("No audible audio to export")
        }
        return CompositionBuilder.build(
            CompositionBuildRequest(
                sequences = audioSequences,
                hasAudioTracks = true,
                hasEmbeddedVisualAudio = false,
                targetWidth = 0,
                targetHeight = 0,
                allowAudioTransmux = false,
            )
        )
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    private fun buildSingleTrackAudioComposition(
        track: Track,
        totalTimelineDurationMs: Long,
    ): Composition {
        // A single-track stem is never soloed against itself.
        val audioSequences = buildAudioSequences(listOf(track), emptySet(), totalTimelineDurationMs)
        if (audioSequences.isEmpty()) {
            throw IllegalStateException("Stem track ${track.index} produced no audible audio")
        }
        return CompositionBuilder.build(
            CompositionBuildRequest(
                sequences = audioSequences,
                hasAudioTracks = true,
                hasEmbeddedVisualAudio = false,
                targetWidth = 0,
                targetHeight = 0,
                allowAudioTransmux = false,
            )
        )
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    private fun buildVideoSequences(
        visibleVideoTracks: List<Track>,
        soloTrackIds: Set<String>,
        tracks: List<Track>,
        totalTimelineDurationMs: Long,
        config: ExportConfig,
        targetW: Int,
        globalTransitions: List<GlobalTransition> = emptyList(),
        targetH: Int,
        textOverlays: List<com.novacut.editor.model.TextOverlay>,
        imageOverlays: List<ImageOverlay>,
        lottieOverlays: List<LottieOverlaySpec>,
        trackedObjects: List<TrackedObject>,
        captions: List<com.novacut.editor.model.Caption> = emptyList(),
        hdrOutput: Boolean = false,
        previewMode: Boolean = false,
        degradationLedger: RenderDegradationLedger? = null,
    ): List<VisualTrackSequence> {
        return visibleVideoTracks.mapIndexed { inputId, track ->
            val includesEmbeddedAudio = track.clips.any { clip ->
                clip.durationMs > 0L && hasAudioTrack(clip.sourceUri)
            }
            val trackAudioGain = if (includesEmbeddedAudio && isTrackAudibleForMix(track, soloTrackIds)) {
                track.volume.coerceIn(0f, 2f)
            } else {
                0f
            }
            val hasEmbeddedAudio = trackAudioGain > 0f
            VisualTrackSequence(
                sequence = buildVideoSequence(
                    clips = track.clips,
                    audioTrack = track,
                    totalTimelineDurationMs = totalTimelineDurationMs,
                    videoMuted = !hasEmbeddedAudio,
                    trackAudioGain = trackAudioGain,
                    tracks = tracks,
                    config = config,
                    targetW = targetW,
                    targetH = targetH,
                    textOverlays = textOverlays,
                    imageOverlays = imageOverlays,
                    lottieOverlays = lottieOverlays,
                    trackedObjects = trackedObjects,
                    captions = captions,
                    hdrOutput = hdrOutput,
                    globalTransitions = globalTransitions,
                    previewMode = previewMode,
                    degradationLedger = degradationLedger,
                ),
                hasEmbeddedAudio = hasEmbeddedAudio,
                compositorLayer = ClearCutCompositorLayer(
                    inputId = inputId,
                    trackId = track.id,
                    trackIndex = track.index,
                    opacity = track.opacity,
                    blendMode = track.blendMode
                )
            )
        }
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    private fun buildVideoSequence(
        clips: List<Clip>,
        audioTrack: Track,
        totalTimelineDurationMs: Long,
        videoMuted: Boolean,
        trackAudioGain: Float,
        tracks: List<Track>,
        config: ExportConfig,
        targetW: Int,
        targetH: Int,
        textOverlays: List<com.novacut.editor.model.TextOverlay>,
        imageOverlays: List<ImageOverlay>,
        lottieOverlays: List<LottieOverlaySpec>,
        trackedObjects: List<TrackedObject>,
        captions: List<com.novacut.editor.model.Caption> = emptyList(),
        hdrOutput: Boolean = false,
        globalTransitions: List<GlobalTransition> = emptyList(),
        previewMode: Boolean = false,
        degradationLedger: RenderDegradationLedger? = null,
    ): EditedMediaItemSequence {
        val sortedClips = shiftedTimelineClips(clips, audioTrack.timelineOffsetMs)
        val trackTypes = if (videoMuted) {
            setOf(C.TRACK_TYPE_VIDEO)
        } else {
            setOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO)
        }
        val builder = EditedMediaItemSequence.Builder(trackTypes)
        var clipIndex = 0

        for (step in buildTimelineSequenceSteps(sortedClips, totalTimelineDurationMs)) {
            when (step) {
                is TimelineSequenceStep.GapStep -> {
                    builder.addGap(durationMsToUs(step.durationMs))
                }
                is TimelineSequenceStep.ClipStep -> {
                    val clip = step.clip
                    val nextClip = sortedClips.getOrNull(clipIndex + 1)
                    val nextTransition = clip.tailTransition
                        ?: nextClip
                            ?.takeIf { it.timelineStartMs <= clip.timelineEndMs }
                            ?.headTransition
                    builder.addItem(
                        buildEditedMediaItem(
                            clip = clip,
                            audioTrack = audioTrack,
                            videoMuted = videoMuted,
                            trackAudioGain = trackAudioGain,
                            tracks = tracks,
                            config = config,
                            targetW = targetW,
                            targetH = targetH,
                            textOverlays = textOverlays,
                            imageOverlays = imageOverlays,
                            lottieOverlays = lottieOverlays,
                            trackedObjects = trackedObjects,
                            captions = captions,
                            hdrOutput = hdrOutput,
                            nextClipTransition = nextTransition,
                            globalTransitions = globalTransitions,
                            previewMode = previewMode,
                            degradationLedger = degradationLedger,
                        )
                    )
                    clipIndex++
                }
            }
        }

        return builder.build()
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    private fun buildEditedMediaItem(
        clip: Clip,
        audioTrack: Track,
        videoMuted: Boolean,
        trackAudioGain: Float,
        tracks: List<Track>,
        config: ExportConfig,
        targetW: Int,
        targetH: Int,
        textOverlays: List<com.novacut.editor.model.TextOverlay>,
        imageOverlays: List<ImageOverlay>,
        lottieOverlays: List<LottieOverlaySpec>,
        trackedObjects: List<TrackedObject>,
        captions: List<com.novacut.editor.model.Caption> = emptyList(),
        hdrOutput: Boolean = false,
        nextClipTransition: Transition? = null,
        globalTransitions: List<GlobalTransition> = emptyList(),
        previewMode: Boolean = false,
        degradationLedger: RenderDegradationLedger? = null,
    ): EditedMediaItem {
        val mediaItem = buildMediaItemForClip(clip, clip.sourceUri)
        val safeDimensions = Media3ExportRobustnessPolicy.encoderSafeDimensions(targetW, targetH)
        val linkedAudioTrackPresent = clip.linkedClipId?.let { linkedId ->
            tracks.any { track ->
                track.type == TrackType.AUDIO && track.clips.any { it.id == linkedId }
            }
        } == true

        val videoEffects = buildList<androidx.media3.common.Effect> {
            val clipTrackedObjects = trackedObjects.filter { it.sourceClipId == clip.id && it.isEnabled }
            for (effect in clip.effects.filter {
                it.enabled && PreviewRenderPolicy.includesEffect(it.type, previewMode)
            }) {
                EffectBuilder.buildVideoEffect(
                    effect = effect,
                    segmentationEngine = segmentationEngine,
                    trackedObjects = clipTrackedObjects,
                    sourceTimeOffsetMs = clip.trimStartMs,
                    degradationLedger = degradationLedger,
                )?.let { add(it) }
            }
            addColorGradingEffects(clip)

            val maskTimeMs = clip.durationMs / 2
            for (mask in clip.masks) {
                val points = KeyframeEngine.interpolateMaskPoints(mask, maskTimeMs)
                when (mask.type) {
                    com.novacut.editor.model.MaskType.RECTANGLE -> {
                        if (points.size >= 2) {
                            val cx = (points[0].x + points[1].x) / 2f
                            val cy = (points[0].y + points[1].y) / 2f
                            val w = kotlin.math.abs(points[1].x - points[0].x)
                            val h = kotlin.math.abs(points[1].y - points[0].y)
                            add(EffectShaders.rectangleMask(cx, cy, w, h, mask.feather / 100f, if (mask.inverted) 1f else 0f))
                        }
                    }
                    com.novacut.editor.model.MaskType.ELLIPSE -> {
                        if (points.size >= 2) {
                            add(EffectShaders.ellipseMask(
                                points[0].x, points[0].y,
                                points[1].x, points[1].y,
                                mask.feather / 100f, if (mask.inverted) 1f else 0f
                            ))
                        }
                    }
                    else -> {}
                }
            }

            if (clip.blendMode != com.novacut.editor.model.BlendMode.NORMAL) {
                add(EffectShaders.blendMode(clip.blendMode, clip.opacity))
            }

            if (PreviewRenderPolicy.includesTransitions(previewMode)) {
                clip.headTransition?.let {
                    add(EffectBuilder.buildTransitionEffect(it, degradationLedger))
                }
                nextClipTransition?.let {
                    add(EffectBuilder.buildTransitionOutEffect(it, clip.durationMs, degradationLedger))
                }
                GlobalTransitionEffect.forClip(globalTransitions, clip.timelineStartMs, clip.timelineEndMs)
                    ?.let { add(it) }
            }

            addOpacityAndTransformEffects(clip)

            val clipStart = clip.timelineStartMs
            val clipEnd = clip.timelineEndMs
            val overlapping = textOverlays.filter { overlay ->
                overlay.startTimeMs < clipEnd && overlay.endTimeMs > clipStart
            }
            val overlappingImages = imageOverlays.filter { overlay ->
                overlay.startTimeMs < clipEnd && overlay.endTimeMs > clipStart
            }
            val overlappingLottie = lottieOverlays.filter { lo ->
                lo.startTimeMs < clipEnd && lo.endTimeMs > clipStart
            }
            val lottieBackendPlans = overlappingLottie.map { lo ->
                val relStartUs = ((lo.startTimeMs - clipStart).coerceAtLeast(0L)) * 1000L
                val durationUs = (lo.endTimeMs - lo.startTimeMs).coerceAtLeast(1L) * 1000L
                val decision = chooseLottieOverlayBackend(
                    preserveHdr = hdrOutput,
                    overlayDurationUs = durationUs,
                    compositionDurationUs = lottieCompositionDurationUs(lo.composition)
                )
                LottieBackendPlan(lo, relStartUs, durationUs, decision)
            }
            // Build a combined overlay list for text/image overlays and the optional
            // brand watermark. Keeping them in one OverlayEffect
            // (vs. two consecutive effects) lets Media3 composite them in a
            // single GL pass, so a project-wide watermark has no extra cost
            // when no timeline overlays overlap this clip.
            val overlayList = buildList<TextureOverlay> {
                overlapping.forEach { overlay ->
                    val relStart = (overlay.startTimeMs - clipStart).coerceAtLeast(0L)
                    val relEnd = (overlay.endTimeMs - clipStart).coerceAtMost(clip.durationMs)
                    // Stroke-width > 0 requires Canvas rendering with a
                    // distinct stroke+fill color pair, which SpannableString
                    // cannot express. Fall through to the bitmap-based path
                    // only when strokes are active so the cheap text path is
                    // unchanged for the vast majority of overlays.
                    if (overlay.strokeWidth > 0f) {
                        add(StrokedTextBitmapOverlay(overlay, relStart, relEnd, fontRegistry))
                    } else {
                        add(ExportTextOverlay(overlay, relStart, relEnd, fontRegistry))
                    }
                }
                if (!previewMode) {
                    val clipCaptions = captions
                        .filter { it.startTimeMs < clipEnd && it.endTimeMs > clipStart }
                        .map { it.shiftedBy(-clipStart) }
                    captionLanes(clipCaptions).forEach { lane -> add(ExportCaptionOverlay(lane)) }
                }
                overlappingImages.forEach { overlay ->
                    val relStart = (overlay.startTimeMs - clipStart).coerceAtLeast(0L)
                    val relEnd = (overlay.endTimeMs - clipStart).coerceAtMost(clip.durationMs)
                    val animated = ExportAnimatedImageOverlay.isAnimatedSource(context, overlay.sourceUri)
                    if (animated) {
                        ExportAnimatedImageOverlay.create(
                            context = context,
                            overlay = overlay,
                            relStartMs = relStart,
                            relEndMs = relEnd,
                            outputFrameWidth = safeDimensions.width,
                        )?.let { add(it) }
                    } else {
                        ExportImageOverlay.create(
                            context = context,
                            overlay = overlay,
                            relStartMs = relStart,
                            relEndMs = relEnd,
                            outputFrameWidth = safeDimensions.width,
                        )?.let { add(it) }
                    }
                }
                config.watermark?.let { watermark ->
                    ExportWatermarkOverlay.create(
                        context = context,
                        watermark = watermark,
                        outputFrameWidth = safeDimensions.width
                    )?.let { add(it) }
                }
            }
            if (overlayList.isNotEmpty()) {
                add(OverlayEffect(com.google.common.collect.ImmutableList.copyOf(overlayList)))
            }

            for (plan in lottieBackendPlans) {
                val lo = plan.overlay
                when (plan.decision.backend) {
                    LottieOverlayBackend.MEDIA3_LOTTIE -> add(
                        OverlayEffect(
                            listOf<TextureOverlay>(
                                Media3LottieTextureOverlay(
                                    composition = lo.composition,
                                    overlayStartUs = plan.overlayStartUs,
                                    overlayDurationUs = plan.overlayDurationUs,
                                    textReplacements = lo.textReplacements
                                )
                            )
                        )
                    )
                    LottieOverlayBackend.CLEARCUT_SHADER -> {
                        AppLog.d(TAG, "Export: keeping custom Lottie shader path (${plan.decision.reason})")
                        add(LottieOverlayEffect(
                            lottieEngine = lo.engine,
                            composition = lo.composition,
                            overlayStartUs = plan.overlayStartUs,
                            overlayDurationUs = plan.overlayDurationUs,
                            textReplacements = lo.textReplacements
                        ))
                    }
                }
            }

            val adjustmentTracks = tracks.filter { it.type == TrackType.ADJUSTMENT && it.isVisible }
            for (adjTrack in adjustmentTracks) {
                for (adjClip in adjTrack.clips) {
                    if (adjClip.timelineStartMs < clipEnd && adjClip.timelineEndMs > clipStart) {
                        // An adjustment clip changes only the frames it covers.
                        val window = adjustmentWindowUs(
                            clipStartMs = clipStart,
                            clipDurationMs = clip.durationMs,
                            adjustmentStartMs = adjClip.timelineStartMs,
                            adjustmentEndMs = adjClip.timelineEndMs,
                        )
                        for (effect in adjClip.effects.filter { it.enabled }) {
                            EffectBuilder.buildVideoEffect(
                                effect = effect,
                                segmentationEngine = segmentationEngine,
                                degradationLedger = degradationLedger,
                            )?.let { built ->
                                if (window == null) add(built) else limitEffectToWindow(built, window)?.let { add(it) }
                            }
                        }
                    }
                }
            }

            if (previewMode) {
                ColorBlindGlEffect.create(colorBlindMode)?.let { add(it) }
            } else {
                add(FrameDropEffect.createDefaultFrameDropEffect(config.frameRate.toFloat()))
            }
            add(
                Presentation.createForWidthAndHeight(
                    safeDimensions.width,
                    safeDimensions.height,
                    // The clip transform runs before this, inside the clip's own frame,
                    // so a filled clip's position pans the cropped window.
                    if (clip.fillFrame) {
                        Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
                    } else {
                        Presentation.LAYOUT_SCALE_TO_FIT
                    },
                )
            )
        }

        val audioProcessors = buildAudioProcessors(
            clip = clip,
            track = audioTrack,
            muted = videoMuted || linkedAudioTrackPresent,
            trackAudioGain = trackAudioGain,
        )
        val exportVideoEffects = if (degradationLedger != null) {
            videoEffects.map { effect ->
                if (effect is ShaderEffect) {
                    effect.withDegradationLedger(degradationLedger, "clip ${clip.id}")
                } else effect
            }
        } else videoEffects

        val itemBuilder = EditedMediaItem.Builder(mediaItem)
            .setEffects(Effects(audioProcessors, exportVideoEffects))
            // Media3 applies clipping to this declared input duration. Supplying
            // the retained duration makes any non-zero trim start invalid.
            .setDurationUs(durationMsToUs(clip.sourceDurationMs.coerceAtLeast(1L)))
        if (mediaItem.localConfiguration?.imageDurationMs != C.TIME_UNSET) {
            // A still has no frame rate of its own, and Media3's ImageAssetLoader
            // checkState()s one before any encoder opens. Without it every export
            // containing a photo failed at once with a bare IllegalStateException
            // (issue #54). A speed change below still applies its own cap.
            itemBuilder.setFrameRate(config.frameRate.coerceAtLeast(1))
        }

        applyClipSpeed(
            itemBuilder = itemBuilder,
            clip = clip,
            outputFrameRate = config.frameRate,
            forceConstantFrameRate = config.forceConstantFrameRate,
        )
        return itemBuilder.build()
    }

    private fun applyClipSpeed(
        itemBuilder: EditedMediaItem.Builder,
        clip: Clip,
        outputFrameRate: Int? = null,
        forceConstantFrameRate: Boolean = false,
    ) {
        val hasSpeedCurve = clip.speedCurve != null && clip.speedCurve.points.size >= 2
        val hasConstantSpeedChange = clip.speed != 1.0f
        outputFrameRate?.let { frameRate ->
            Media3ExportRobustnessPolicy
                .speedFrameRateCap(
                    outputFrameRate = frameRate,
                    speedChanged = hasSpeedCurve || hasConstantSpeedChange,
                    forceConstantFrameRate = forceConstantFrameRate,
                )
                ?.let(itemBuilder::setFrameRate)
        }

        if (hasSpeedCurve) {
            val curve = clip.speedCurve
            val clipDurMs = clip.trimEndMs - clip.trimStartMs
            itemBuilder.setSpeed(object : androidx.media3.common.audio.SpeedProvider {
                override fun getSpeed(presentationTimeUs: Long): Float {
                    val timeMs = presentationTimeUs / 1000L
                    return curve.getSpeedAt(timeMs, clipDurMs).coerceIn(0.1f, 100f)
                }
                override fun getNextSpeedChangeTimeUs(timeUs: Long): Long =
                    nextSampledSpeedChangeTimeUs(
                        timeUs = timeUs,
                        durationUs = durationMsToUs(clipDurMs),
                    )
            })
        } else if (clip.speed != 1.0f) {
            val constSpeed = clip.speed.coerceIn(0.1f, 100f)
            itemBuilder.setSpeed(object : androidx.media3.common.audio.SpeedProvider {
                override fun getSpeed(presentationTimeUs: Long): Float = constSpeed
                override fun getNextSpeedChangeTimeUs(timeUs: Long): Long = androidx.media3.common.C.TIME_UNSET
            })
        }
    }

    private fun buildMediaItemForClip(
        clip: Clip,
        mediaUri: Uri
    ): MediaItem {
        val builder = MediaItem.Builder().setUri(mediaUri)
        return if (isImageUri(mediaUri)) {
            builder
                .setImageDurationMs(clip.durationMs.coerceAtLeast(1L))
                .build()
        } else {
            builder
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(clip.trimStartMs)
                        .setEndPositionMs(clip.trimEndMs)
                        .build()
                )
                .build()
        }
    }

    private fun isImageUri(uri: Uri): Boolean {
        val mimeType = resolveMimeType(uri)
        if (!mimeType.isNullOrBlank()) {
            return mimeType.startsWith("image/")
        }
        val extension = uri.lastPathSegment
            ?.substringAfterLast('.', missingDelimiterValue = "")
            ?.lowercase()
            ?: return false
        return extension in setOf("jpg", "jpeg", "png", "webp", "bmp", "gif", "heic", "heif")
    }

    private fun resolveMimeType(uri: Uri): String? {
        context.contentResolver.getType(uri)?.let { return it }
        val extension = uri.lastPathSegment
            ?.substringAfterLast('.', missingDelimiterValue = "")
            ?.lowercase()
            ?.takeIf { it.isNotBlank() }
            ?: return null
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
    }

    private fun getMediaCharacteristics(uri: Uri): MediaCharacteristics {
        val key = uri.toString()
        mediaCharacteristicsCache[key]?.let { return it }

        val probed = probeMediaCharacteristics(uri)
        mediaCharacteristicsCache.putIfAbsent(key, probed)
        return mediaCharacteristicsCache[key] ?: probed
    }

    private fun probeMediaCharacteristics(uri: Uri): MediaCharacteristics {
        if (isImageUri(uri)) {
            return MediaCharacteristics(
                isStillImage = true,
                hasVisual = true,
                hasAudio = false
            )
        }

        val mimeType = resolveMimeType(uri)
        val fallbackHasVisual = mimeType?.startsWith("video/") == true
        val fallbackHasAudio = mimeType?.startsWith("audio/") == true
        val extractor = MediaExtractor()

        return try {
            extractor.setDataSource(context, uri, emptyMap())
            var hasVisual = false
            var hasAudio = false

            for (trackIndex in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(trackIndex)
                val trackMimeType = format.getString(MediaFormat.KEY_MIME).orEmpty()
                when {
                    trackMimeType.startsWith("video/") -> hasVisual = true
                    trackMimeType.startsWith("audio/") -> hasAudio = true
                }
            }

            MediaCharacteristics(
                isStillImage = false,
                hasVisual = hasVisual || fallbackHasVisual,
                hasAudio = hasAudio || fallbackHasAudio
            )
        } catch (e: Exception) {
            AppLog.w(TAG, "Unable to probe media characteristics for ${uri.redacted()}", e)
            MediaCharacteristics(
                isStillImage = false,
                hasVisual = fallbackHasVisual,
                hasAudio = fallbackHasAudio
            )
        } finally {
            try {
                extractor.release()
            } catch (_: Exception) {
            }
        }
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    private fun buildPreviewComposition(
        plan: PreviewCompositionPlan,
        tracks: List<Track>,
        missingClipIds: Set<String>,
        config: ExportConfig,
        trackedObjects: List<TrackedObject>,
    ): Composition {
        val compositionDurationMs = plan.durationMs.coerceAtLeast(1L)
        val previewConfig = config.copy(resolution = Resolution.HD_720P)
        val (targetW, targetH) = encoderSafeOutputDimensions(previewConfig)
        val resolvedTracks = tracks.map { track ->
            track.copy(
                clips = track.clips
                    .filterNot { it.id in missingClipIds }
                    .let { clips ->
                        if (track.type == TrackType.VIDEO || track.type == TrackType.OVERLAY) {
                            coalesceAdjacentPreviewCuts(clips).map { clip ->
                                clip.copy(sourceUri = resolvePreviewMediaUri(clip))
                            }
                        } else {
                            clips
                        }
                    }
            )
        }
        val resolvedById = resolvedTracks.associateBy(Track::id)
        val visualTracks = plan.visualTracks.mapNotNull { resolvedById[it.id] }
            .filter { it.clips.any { clip -> clip.durationMs > 0L } }
        val colorPlan = ColorRenderPlanner.plan(
            policy = config.colorPolicy,
            visualTracks = visualTracks,
            totalDurationMs = compositionDurationMs,
            device = HdrDeviceSupport.current,
            isStill = { isImageUri(it.sourceUri) },
            decoderToneMaps = HdrDeviceSupport::decoderToneMaps,
        )
        val previewHdrMode = colorPlan.previewHdrMode
        val visualSequences = buildVideoSequences(
            visibleVideoTracks = visualTracks,
            soloTrackIds = plan.soloTrackIds,
            tracks = resolvedTracks,
            totalTimelineDurationMs = compositionDurationMs,
            config = previewConfig,
            targetW = targetW,
            targetH = targetH,
            textOverlays = emptyList(),
            imageOverlays = emptyList(),
            lottieOverlays = emptyList(),
            trackedObjects = trackedObjects,
            hdrOutput = previewHdrMode == ColorHdrMode.KEEP_HDR && colorPlan.expected.isHdr,
            previewMode = true,
        )
        val audioSequences = buildAudioSequences(
            tracks = resolvedTracks,
            soloTrackIds = plan.soloTrackIds,
            totalTimelineDurationMs = compositionDurationMs,
        )
        val sequences = buildList {
            if (visualSequences.isEmpty()) {
                add(
                    EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_VIDEO))
                        .addGap(durationMsToUs(compositionDurationMs))
                        .build()
                )
            } else {
                visualSequences.forEach { add(it.sequence) }
            }
            addAll(audioSequences)
        }
        return CompositionBuilder.build(
            CompositionBuildRequest(
                sequences = sequences,
                hasAudioTracks = audioSequences.isNotEmpty(),
                hasEmbeddedVisualAudio = visualSequences.any { it.hasEmbeddedAudio },
                targetWidth = targetW,
                targetHeight = targetH,
                hasMultipleVideoSequences = visualSequences.size > 1,
                hdrMode = previewHdrMode,
                compositorLayers = visualSequences.map { it.compositorLayer },
                allowAudioTransmux = false,
            )
        )
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    private fun buildAudioSequences(
        tracks: List<Track>,
        soloTrackIds: Set<String>,
        totalTimelineDurationMs: Long,
    ): List<EditedMediaItemSequence> {
        val audioTracks = tracks
            .sortedBy { it.index }
            .filter {
                it.type == TrackType.AUDIO &&
                    shiftedTimelineClips(
                        it.clips,
                        it.timelineOffsetMs,
                        includeClipAudioSyncOffset = true,
                    ).isNotEmpty() &&
                    isTrackAudibleForMix(it, soloTrackIds)
            }
        return audioTracks.map { at ->
            val builder = EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_AUDIO))
            for (step in buildTimelineSequenceSteps(
                clips = at.clips,
                totalDurationMs = totalTimelineDurationMs,
                timelineOffsetMs = at.timelineOffsetMs,
                includeClipAudioSyncOffset = true,
            )) {
                when (step) {
                    is TimelineSequenceStep.GapStep -> {
                        builder.addGap(durationMsToUs(step.durationMs))
                    }
                    is TimelineSequenceStep.ClipStep -> {
                        val clip = step.clip
                        val mediaItem = MediaItem.Builder()
                            .setUri(clip.sourceUri)
                            .setClippingConfiguration(
                                MediaItem.ClippingConfiguration.Builder()
                                    .setStartPositionMs(clip.trimStartMs)
                                    .setEndPositionMs(clip.trimEndMs)
                                    .build()
                            )
                            .build()
                        val processors = buildAudioProcessors(
                            clip = clip,
                            track = at,
                            muted = false,
                            trackAudioGain = at.volume.coerceIn(0f, 2f),
                        )
                        val itemBuilder = EditedMediaItem.Builder(mediaItem)
                                .setEffects(Effects(processors, emptyList()))
                                .setRemoveVideo(true)
                                .setDurationUs(durationMsToUs(clip.sourceDurationMs.coerceAtLeast(1L)))
                        applyClipSpeed(itemBuilder, clip)
                        builder.addItem(itemBuilder.build())
                    }
                }
            }
            builder.build()
        }
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    private fun buildAudioProcessors(
        clip: Clip,
        track: Track,
        muted: Boolean,
        trackAudioGain: Float,
    ): List<AudioProcessor> = buildList {
        // First, so every later processor and Media3's mixer only see mono or stereo.
        add(surroundDownmixProcessor())
        if (muted) {
            add(
                VolumeAudioProcessor(
                    volume = 0f,
                    fadeInMs = 0L,
                    fadeOutMs = 0L,
                    clipDurationMs = clip.durationMs,
                    keyframes = emptyList(),
                )
            )
            return@buildList
        }
        channelMappingProcessor(clip.audioChannelMapping)?.let { add(it) }

        val hasKeyframedVolume = clip.keyframes.any { it.property == KeyframeProperty.VOLUME }
        val needsVolume = clip.volume != 1.0f
        val needsFade = clip.fadeInMs > 0L || clip.fadeOutMs > 0L
        val needsTrackGain = trackAudioGain != 1.0f
        if (hasKeyframedVolume || needsVolume || needsFade || needsTrackGain) {
            add(
                VolumeAudioProcessor(
                    volume = clip.volume,
                    fadeInMs = clip.fadeInMs,
                    fadeOutMs = clip.fadeOutMs,
                    clipDurationMs = clip.durationMs,
                    keyframes = if (hasKeyframedVolume) clip.keyframes else emptyList(),
                    postGain = trackAudioGain,
                )
            )
        }

        if (track.pan != 0f) add(PanAudioProcessor(track.pan))

        val effects = clip.audioEffects + track.audioEffects
        if (effects.any { it.enabled }) add(AudioEffectsAudioProcessor(effects))
    }

    private fun collectPreviewClips(tracks: List<Track>): List<Clip> {
        val primaryVisualTrack = tracks
            .sortedBy { it.index }
            .firstOrNull { (it.type == TrackType.VIDEO || it.type == TrackType.OVERLAY) && it.isVisible && it.clips.isNotEmpty() }
            ?: return emptyList()
        return primaryVisualTrack.clips.sortedBy { it.timelineStartMs }
    }

    private fun resolvePreviewMediaUri(clip: Clip): Uri {
        val proxyUri = clip.proxyUri ?: return clip.sourceUri
        if (isReadableMediaUri(proxyUri)) {
            return proxyUri
        }
        AppLog.w(TAG, "Ignoring unreadable proxy for clip ${clip.id}: $proxyUri")
        return clip.sourceUri
    }

    private fun isReadableMediaUri(uri: Uri): Boolean {
        if (uri.scheme == "file") {
            val file = uri.path?.let(::File) ?: return false
            return file.isFile && file.length() > 0L
        }

        return try {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { descriptor ->
                descriptor.length != 0L
            } == true
        } catch (_: Exception) {
            false
        }
    }

    private fun isTrackAudibleForMix(track: Track, soloTrackIds: Set<String>): Boolean {
        return track.isVisible && !track.isMuted && (soloTrackIds.isEmpty() || track.id in soloTrackIds)
    }

    private suspend fun sourceMetadataEntries(
        tracks: List<Track>,
        config: ExportConfig,
    ): List<androidx.media3.common.Metadata.Entry> {
        return withContext(Dispatchers.IO) {
            if (config.scrubMetadata) return@withContext emptyList()
            val sourceMetadata = SourceMetadataProbe(context).probe(tracks)
            SourceMetadataPolicy.entriesFor(
                metadata = sourceMetadata,
                scrubMetadata = config.scrubMetadata,
                preserveLocation = config.preserveSourceLocationMetadata,
                preserveStreamTags = config.preserveSourceStreamMetadata,
            )
        }
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    private suspend fun startTransformerWithPolling(
        composition: Composition,
        mimeType: String,
        config: ExportConfig,
        outputFile: File,
        storageRequest: ExportStoragePolicy.Request,
        onProgress: (Float) -> Unit,
        onComplete: () -> Unit,
        onError: (Exception) -> Unit,
        onFallbackApplied: (String) -> Unit = {},
        markCompleteOnFinish: Boolean = true,
        expectedDurationMs: Long = 0L,
        resumeFromFile: File? = null,
        trimOptimizationEnabled: Boolean = false,
        degradationLedger: RenderDegradationLedger? = null,
        metadataEntries: List<androidx.media3.common.Metadata.Entry> = emptyList(),
    ) {
        audioTargetRefusal(config)?.let { throw UnsupportedAudioExportException(config.audioCodec, it) }
        val audioFile = AudioFileTarget.forExport(config)
        withContext(Dispatchers.Main) {
            // Cancelled before the transformer was built: starting it anyway
            // would run a detached full encode whose state-guarded listener
            // never fires — leaking scratch files and burning CPU/battery
            // until the encode finishes on its own.
            if (_exportState.value != ExportState.EXPORTING) {
                if (_exportState.value == ExportState.ERROR) interruptionOrNull()?.let { throw it }
                throw CancellationException("Export cancelled before encoding started")
            }
            requireStorageImmediatelyBeforeOutput(storageRequest, outputFile)
            var terminalReached = false
            // Media3 1.11's Transformer SequenceAudioRenderer is a
            // MediaCodecAudioRenderer. On API 35+ it attaches Android's
            // LoudnessCodecController to the input decoder internally; the
            // app deliberately does not reflect into Transformer's private
            // codec or create an unattached controller.
            logAndroid15LoudnessIntegration("Export")
            val encoderFactory = DefaultEncoderFactory.Builder(context)
                .setEnableCodecDbLite(true)
                .setRequestedVideoEncoderSettings(
                    VideoEncoderSettings.Builder()
                        .setBitrate(config.videoBitrate)
                        // Encoders may ignore this; history reads the real spacing back from the file.
                        .setiFrameIntervalSeconds(config.encoderKeyframeIntervalSeconds)
                        .build()
                )
                .setRequestedAudioEncoderSettings(
                    AudioEncoderSettings.Builder()
                        .setBitrate(config.audioBitrate)
                        .build()
                )
                .build()
            val transformerBuilder = Transformer.Builder(context)
                .setAudioMimeType(audioFile?.sampleMimeType ?: MimeTypes.AUDIO_AAC)
                .setEncoderFactory(
                    if (audioFile == AudioFileTarget.WAV) PcmPassthroughEncoderFactory(encoderFactory) else encoderFactory
                )
            // The WAV and Ogg muxers take no video MIME type, and build() checks it against them.
            if (audioFile == null) transformerBuilder.setVideoMimeType(mimeType)
            if (trimOptimizationEnabled) {
                transformerBuilder.experimentalSetTrimOptimizationEnabled(true)
            }
            transformerBuilder.setAssetLoaderFactory(
                Media3DecoderFallback.assetLoaderFactory(context) { note ->
                    AppLog.w(TAG, note)
                    onFallbackApplied(note)
                }
            )
            transformerBuilder.setMuxerFactory(
                audioFile?.muxerFactory() ?: MetadataPreservingMuxerFactory(
                    delegate = DefaultMuxer.Factory(),
                    entries = metadataEntries,
                )
            )
            val transformer = transformerBuilder.build()

            val listener = object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    // Guard against callbacks arriving after cancellation or timeout, or
                    // after a newer export replaced this one.
                    if (_exportState.value != ExportState.EXPORTING || activeTransformer !== transformer) return
                    if (trimOptimizationEnabled) {
                        val optimizationOutcome =
                            Media3TrimOptimizationPolicy.optimizationOutcome(exportResult.optimizationResult)
                        _trimOptimizationDisclosure.value =
                            _trimOptimizationDisclosure.value?.copy(outcome = optimizationOutcome)
                        AppLog.d(
                            TAG,
                            "Media3 trim optimization result=$optimizationOutcome " +
                                "(${exportResult.optimizationResult})",
                        )
                    }
                    // Defensive: a 0-byte file means encoding silently produced nothing usable
                    // (can happen on certain hardware-encoder edge cases when input is malformed).
                    // Reporting COMPLETE for a 0-byte file would let the user share / save an
                    // unplayable artifact and trust that it succeeded. Surface as ERROR instead.
                    if (!outputFile.exists() || outputFile.length() <= 0L) {
                        AppLog.e(TAG, "Transformer reported COMPLETE but output file is empty: ${outputFile.redacted()}")
                        failExport(ExportFailureCause.EMPTY_OUTPUT, "Export produced an empty file")
                        _exportState.value = ExportState.ERROR
                        _exportProgress.value = 0f
                        activeExportOutputFile = null
                        runCatching { outputFile.delete() }
                        runCatching { resumeFromFile?.delete() }
                        // Without this the poll loop sees ERROR and reports the same
                        // failure a second time as a bare Exception.
                        terminalReached = true
                        onError(IllegalStateException("Empty output file"))
                        return
                    }
                    renderDegradationExceptionOrNull(degradationLedger?.outcome())?.let { failure ->
                        val outcome = failure.outcome
                        AppLog.e(TAG, "GPU effect degradation detected: ${outcome.summary}")
                        publishRenderDegradation(outcome)
                        failExport(ExportFailureCause.GPU_EFFECT_DEGRADED, outcome.summary)
                        _exportState.value = ExportState.ERROR
                        _exportProgress.value = 0f
                        activeExportOutputFile = null
                        runCatching { outputFile.delete() }
                        runCatching { resumeFromFile?.delete() }
                        terminalReached = true
                        onError(failure)
                        return
                    }
                    val verification = ExportOutputVerifier.verify(
                        outputFile = outputFile,
                        expectVideo = !config.exportAudioOnly && !config.exportStemsOnly,
                        expectAudio = config.exportAudioOnly || config.exportStemsOnly,
                        expectedDurationMs = expectedDurationMs,
                        expectedVideoMimeType = if (!config.exportAudioOnly && !config.exportStemsOnly) {
                            config.codec.mimeType
                        } else {
                            null
                        },
                        expectedAudioMimeType = config.audioCodec.mimeType,
                        expectedVideoWidth = if (!config.exportAudioOnly && !config.exportStemsOnly) {
                            encoderSafeOutputDimensions(config).first
                        } else {
                            null
                        },
                        expectedVideoHeight = if (!config.exportAudioOnly && !config.exportStemsOnly) {
                            encoderSafeOutputDimensions(config).second
                        } else {
                            null
                        },
                        expectedFrameRate = if (!config.exportAudioOnly && !config.exportStemsOnly) {
                            config.frameRate.toFloat()
                        } else {
                            null
                        },
                        expectedContainer = expectedContainerForExtension(outputFile.extension),
                        requireFastStart = config.requiresStreamSafeOutput(outputFile.extension),
                    )
                    if (!verification.valid) {
                        AppLog.e(
                            TAG,
                            "Post-export verification failed (${verification.deliveryStatus}): ${verification.reason}",
                        )
                        failExport(ExportFailureCause.VERIFICATION_FAILED, verification.reason ?: "Export verification failed")
                        _exportState.value = ExportState.ERROR
                        _exportProgress.value = 0f
                        activeExportOutputFile = null
                        runCatching { outputFile.delete() }
                        runCatching { resumeFromFile?.delete() }
                        terminalReached = true
                        onError(ExportVerificationException(verification))
                        return
                    }
                    runCatching { resumeFromFile?.delete() }
                    terminalReached = true
                    if (markCompleteOnFinish) {
                        _exportState.value = ExportState.COMPLETE
                        _exportProgress.value = 1f
                        activeExportOutputFile = null
                    }
                    recordHealth(HealthEvent.EXPORT_COMPLETE)
                    onComplete()
                }

                override fun onError(
                    composition: Composition,
                    exportResult: ExportResult,
                    exportException: ExportException
                ) {
                    // Guard against callbacks arriving after cancellation or timeout, or
                    // after a newer export replaced this one.
                    if (_exportState.value != ExportState.EXPORTING || activeTransformer !== transformer) return
                    AppLog.e(TAG, "Export failed", exportException)
                    val failureCause = if (
                        GraphicsCapability.isMissingEs3Context(exportException, GraphicsCapability.deviceSupportsEs3(context))
                    ) {
                        ExportFailureCause.GRAPHICS_UNSUPPORTED
                    } else {
                        ExportFailureCause.ENCODER_FAILED
                    }
                    failExport(failureCause, exportException.message ?: "Export encoding failed")
                    _exportState.value = ExportState.ERROR
                    _exportProgress.value = 0f
                    activeExportOutputFile = null
                    outputFile.delete()
                    runCatching { resumeFromFile?.delete() }
                    terminalReached = true
                    onError(exportException)
                }

                override fun onFallbackApplied(
                    composition: Composition,
                    originalTransformationRequest: TransformationRequest,
                    fallbackTransformationRequest: TransformationRequest,
                ) {
                    val message = formatTransformerFallback(
                        original = originalTransformationRequest,
                        fallback = fallbackTransformationRequest,
                    )
                    AppLog.w(TAG, message)
                    onFallbackApplied(message)
                }
            }

            transformer.addListener(listener)
            activeTransformer = transformer
            if (resumeFromFile != null) {
                // resume(composition, outputFilePath, oldFilePath): the new file comes
                // first. Swapped, Media3 writes the result over the old partial and
                // leaves the new output empty.
                transformer.resume(
                    composition,
                    outputFile.absolutePath,
                    resumeFromFile.absolutePath,
                )
            } else {
                transformer.start(composition, outputFile.absolutePath)
            }

            val holder = ProgressHolder()
            // Hang detector, NOT a wall-clock ceiling: a healthy long export
            // (4K, software AV1/VP9, thermal throttling — which this app itself
            // induces) can legitimately run well past 10 minutes while making
            // steady progress. Only cancel after STALL_TIMEOUT_POLLS with no
            // progress advance; reset the stall counter whenever progress moves.
            val stallTimeoutPolls = 2400 // 10 minutes of NO progress at 250ms
            var stallPolls = 0
            var lastProgress = -1
            while (
                _exportState.value == ExportState.EXPORTING && activeTransformer === transformer &&
                !terminalReached && stallPolls < stallTimeoutPolls
            ) {
                val state = transformer.getProgress(holder)
                if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                    if (holder.progress > lastProgress) {
                        lastProgress = holder.progress
                        stallPolls = 0
                    } else {
                        stallPolls++
                    }
                    _exportProgress.value = holder.progress / 100f
                    onProgress(holder.progress / 100f)
                } else {
                    // Progress unavailable (still initializing) counts as a
                    // stall tick so a transformer that never starts is caught.
                    stallPolls++
                }
                delay(250)
            }
            if (stallPolls >= stallTimeoutPolls && _exportState.value == ExportState.EXPORTING && !terminalReached) {
                AppLog.w(TAG, "Export made no progress for 10 minutes — treating as a hang")
                cancelTransformerAndAwaitTermination(transformer)
                failExport(ExportFailureCause.STALLED, "Export stalled with no progress for 10 minutes")
                _exportState.value = ExportState.ERROR
                _exportProgress.value = 0f
                outputFile.delete()
                runCatching { resumeFromFile?.delete() }
                activeExportOutputFile = null
                terminalReached = true
                onError(Exception("Export stalled"))
            }
            if (_exportState.value == ExportState.ERROR && !terminalReached) {
                val message = _exportErrorMessage.value ?: "Export failed"
                // A service timeout on a resumable run keeps its partials; the
                // caller settles which one to keep, as it does after a cancel.
                val keepPartials = interruptedResumable
                val preserved = interruptedPartial
                interruptedResumable = false
                interruptedPartial = null
                if (preserved?.absolutePath != outputFile.absolutePath) outputFile.delete()
                if (!keepPartials) runCatching { resumeFromFile?.delete() }
                releaseRunHandles(transformer, outputFile, resumeFromFile)
                terminalReached = true
                onError(interruptionOrNull(preserved) ?: Exception(message))
            }
            if (_exportState.value == ExportState.CANCELLED && !terminalReached) {
                // transformer.cancel() (already invoked by cancelExport()) fires
                // no listener callback, so neither onComplete nor onError runs.
                // Signal the caller so per-export scratch files (reversed-clip
                // pre-renders, mixed-run segments) still get cleaned up.
                releaseRunHandles(transformer, outputFile, resumeFromFile)
                throw CancellationException("Export cancelled")
            }
            // Ensure the file-handle mirror is always nulled when the transformer
            // reference is cleared, regardless of which branch above set the
            // terminal state. Previously the only nulls lived inside the listener
            // callbacks, so an early-return path (e.g. timeout where the listener
            // fires late or not at all) would leave `activeExportOutputFile`
            // pointing at a deleted file — a subsequent `cancelExport()` would
            // then try to delete that stale path and log an IO error.
            releaseRunHandles(transformer, outputFile, resumeFromFile)
        }
    }

    /**
     * Media3's Transformer.cancel() is the termination fence for an export: it
     * blocks until TransformerInternal has released the sample exporters and
     * muxer. Keep output cleanup after this call because cancellation does not
     * dispatch a listener callback that could safely own the delete.
     */
    @androidx.annotation.OptIn(UnstableApi::class)
    private fun cancelTransformerAndAwaitTermination(transformer: Transformer) {
        transformer.cancel()
    }

    private fun requireStorageImmediatelyBeforeOutput(
        request: ExportStoragePolicy.Request,
        outputFile: File,
    ) {
        val check = ExportStoragePolicy.check(
            request = request,
            outputDirectory = outputFile.parentFile ?: context.cacheDir,
            cacheDirectory = context.cacheDir,
        )
        val failure = check.failure ?: return
        val message = context.exportStorageFailureMessage(failure)
        failExport(ExportFailureCause.STORAGE, message)
        _exportState.value = ExportState.ERROR
        _exportProgress.value = 0f
        activeExportOutputFile = null
        runCatching { outputFile.delete() }
        throw ExportStorageException(failure, message)
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    fun cancelExport(preservePartial: Boolean = false): File? {
        // Synchronize to match the check-and-set in export(). Without this, cancelExport()
        // could read activeExportOutputFile as null (stale) in the narrow window after
        // _exportState was set to EXPORTING but before activeExportOutputFile was assigned —
        // both happen inside the same synchronized block in export(), but non-synchronized
        // reads have no formal happens-before guarantee for the non-volatile field.
        var preservedOutput: File? = null
        synchronized(this) {
            if (_exportState.value != ExportState.EXPORTING) return null
            AppLog.d(TAG, "Cancelling export")
            _exportState.value = ExportState.CANCELLED
            recordHealth(HealthEvent.EXPORT_CANCELLED)
            activeTransformer?.let(::cancelTransformerAndAwaitTermination)
            activeTransformer = null
            val outputFile = activeExportOutputFile
            if (preservePartial && outputFile != null) {
                preservedCancelledOutputPaths += outputFile.absolutePath
                preservedOutput = outputFile
            } else {
                outputFile?.delete()
                activeResumeSourceFile?.delete()
            }
            activeExportOutputFile = null
            activeResumeSourceFile = null
        }
        _exportProgress.value = 0f
        return preservedOutput
    }

    fun failExportDueToForegroundServiceTimeout(message: String): Boolean {
        synchronized(this) {
            if (_exportState.value != ExportState.EXPORTING) return false
            AppLog.w(TAG, "Failing export after foreground service media-processing timeout")
            failExport(ExportFailureCause.SERVICE_TIMEOUT, message)
            _exportState.value = ExportState.ERROR
            activeTransformer?.let(::cancelTransformerAndAwaitTermination)
            activeTransformer = null
            val output = activeExportOutputFile
            if (output != null && output == resumableExportOutput) {
                // Transformer.cancel leaves a partial MP4 Media3 can resume, the same
                // as a user cancel. Keep it when it has data, and keep any partial
                // this run resumed from; the editor settles which one the history keeps.
                interruptedResumable = true
                interruptedPartial = output.takeIf { it.isFile && it.length() > 0L }
                if (interruptedPartial == null) output.delete()
            } else {
                output?.delete()
                activeResumeSourceFile?.delete()
                interruptedResumable = false
                interruptedPartial = null
            }
            resumableExportOutput = null
            activeExportOutputFile = null
            activeResumeSourceFile = null
        }
        _exportProgress.value = 0f
        return true
    }

    // --- Preview effects & speed ---

    // v3.69 color-blind preview — a single-mode post-effect appended to every
    // clip's preview chain. Never touches the export path.
    @Volatile
    private var colorBlindMode: ColorBlindPreviewEngine.Mode = ColorBlindPreviewEngine.Mode.OFF

    fun setColorBlindMode(mode: ColorBlindPreviewEngine.Mode) {
        if (mode == colorBlindMode) return
        colorBlindMode = mode
        if (previewTracks.isNotEmpty()) {
            prepareTimeline(
                tracks = previewTracks,
                missingClipIds = previewMissingClipIds,
                startPositionMs = getAbsolutePositionMs(),
                config = previewConfig,
                trackedObjects = previewTrackedObjects,
            )
        }
    }

    fun setPreviewSpeed(speed: Float) {
        try {
            val safeSpeed = if (speed.isFinite() && speed > 0f) speed.coerceIn(0.1f, 100f) else 1f
            player?.playbackParameters = androidx.media3.common.PlaybackParameters(safeSpeed)
        } catch (e: Exception) {
            AppLog.w(TAG, "Failed to set preview speed", e)
        }
    }

    /**
     * Freeze-frame export path.
     *
     * Current output is SDR PNG/JPEG, so MediaMetadataRetriever is still adequate.
     * Future HDR still export should use [FrameExtractionPolicy] and Media3's
     * `androidx.media3.inspector.frame.FrameExtractor`.
     */
    fun extractFrameToFile(
        uri: Uri,
        timeMs: Long,
        captureFormat: FrameCaptureFormat = FrameCaptureFormat.JPEG,
    ): File? {
        val retrieverLease = CodecInstanceBudget.acquireRetrieverBlocking(resolveMimeType(uri))
        val retriever = retrieverLease.resource
        return try {
            retriever.setDataSource(context, uri)
            val frame = retriever.getFrameAtTime(
                timeMs * 1000L,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            ) ?: return null
            val outputFiles = createFreezeFrameOutputFiles(context, captureFormat.extension)
            try {
                outputFiles.partialFile.outputStream().use { out ->
                    if (!frame.compress(frameCaptureBitmapFormat(captureFormat), frameCaptureQuality(captureFormat), out)) {
                        throw IllegalStateException("Freeze frame encoder returned no data")
                    }
                }
                finalizeFrameOutputFile(outputFiles.partialFile, outputFiles.outputFile)
                    ?: throw IllegalStateException("Freeze frame output was empty")
            } catch (e: Exception) {
                cleanupFrameOutputFiles(outputFiles.partialFile, outputFiles.outputFile)
                throw e
            } finally {
                frame.recycle()
            }
        } catch (e: Exception) {
            AppLog.w(TAG, "Frame extraction failed", e)
            null
        } finally {
            retrieverLease.close()
        }
    }

    fun clearThumbnailCache() {
        thumbnailCache.evictAll()
        thumbnailAspectCache.clear()
    }

    fun resetExportState() {
        _exportState.value = ExportState.IDLE
        _exportProgress.value = 0f
        _exportFailureCause.value = null
        _exportWarningMessage.value = null
        _exportDegradationOutcome.value = null
        _trimOptimizationDisclosure.value = null
    }

    fun release() {
        removePlayerListener()
        player?.release()
        player = null
        previewGraphWatch = null
        playerLease?.close()
        playerLease = null
        if (noisyReceiverRegistered) {
            runCatching { context.unregisterReceiver(noisyReceiver) }
            noisyReceiverRegistered = false
        }
        previewTracks = emptyList()
        previewCompositionPlan = PreviewCompositionPlan.create(emptyList())
        clearThumbnailCache()
        healthScope.cancel()
    }

}

enum class ExportState { IDLE, EXPORTING, COMPLETE, ERROR, CANCELLED }
