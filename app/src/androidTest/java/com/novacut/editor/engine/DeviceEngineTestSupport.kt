package com.novacut.editor.engine

import android.content.Context
import android.graphics.PixelFormat
import android.media.ImageReader
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.HandlerThread
import androidx.media3.common.AudioAttributes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.Size
import androidx.media3.transformer.CompositionPlayer
import androidx.test.platform.app.InstrumentationRegistry
import com.novacut.editor.engine.segmentation.SegmentationEngine
import com.novacut.editor.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** A [VideoEngine] wired the way the app's Hilt graph wires it, minus the UI. */
internal fun buildTestVideoEngine(context: Context): VideoEngine {
    val scope = CoroutineScope(SupervisorJob())
    val segmentation = SegmentationEngine(
        context,
        ModelDownloadManager(context),
        MediaPipeUsageGate(
            consentVersionFlow = flowOf(0),
            persistConsentVersion = {},
            scope = scope,
        ),
    )
    return VideoEngine(
        context = context,
        segmentationEngine = segmentation,
        streamCopyEngine = StreamCopyExportEngine(StreamCopyMuxer(context)),
        ffmpegEngine = FFmpegEngine(context),
        fontRegistry = FontRegistry(context),
        memoryTrimRegistry = MemoryTrimRegistry(),
        productHealthLedger = ProductHealthLedger(context),
    )
}

/** Copies a test-APK asset into the app's cache so the engine can open it by file URI. */
internal fun copyTestAsset(name: String, targetName: String = name): File {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val file = File(instrumentation.targetContext.cacheDir, targetName)
    instrumentation.context.assets.open(name).use { input ->
        file.outputStream().use(input::copyTo)
    }
    return file
}

/** The first audio track's format in [file], or null when it has none. */
internal fun audioTrackFormat(file: File): MediaFormat? {
    val extractor = MediaExtractor()
    return try {
        extractor.setDataSource(file.absolutePath)
        (0 until extractor.trackCount)
            .map(extractor::getTrackFormat)
            .firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
    } finally {
        extractor.release()
    }
}

/** Width and height as a player shows [file], with the container's rotation applied. */
internal fun videoDisplaySize(file: File): Pair<Int, Int> {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(file.absolutePath)
        fun read(key: Int) = retriever.extractMetadata(key)?.toIntOrNull() ?: 0
        val width = read(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
        val height = read(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
        if (read(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 == 0) {
            width to height
        } else {
            height to width
        }
    } finally {
        retriever.release()
    }
}

/** Drives a [VideoEngine] preview the way the editor does, on the main thread. */
internal class PreviewTestSession(private val engine: VideoEngine, private val tracks: List<Track>) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val failure = AtomicReference<PlaybackException?>()
    private val ended = AtomicReference(CountDownLatch(1))
    private val ready = AtomicReference(CountDownLatch(1))
    private val imageThread = HandlerThread("preview-test-frames").apply { start() }
    private val imageReader = ImageReader.newInstance(64, 64, PixelFormat.RGBA_8888, 3).apply {
        setOnImageAvailableListener({ reader ->
            reader.acquireLatestImage()?.close()
        }, Handler(imageThread.looper))
    }
    private var boundPlayer: Player? = null

    init {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) ready.get().countDown()
                if (playbackState == Player.STATE_ENDED) {
                    ready.get().countDown()
                    ended.get().countDown()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                failure.set(error)
                ready.get().countDown()
                ended.get().countDown()
            }
        }
        instrumentation.runOnMainSync { engine.setPlayerListener(listener) }
    }

    fun prepare(startPositionMs: Long, play: Boolean) = onMain {
        bindSurface()
        engine.prepareTimeline(tracks, startPositionMs = startPositionMs)
        if (play) engine.play()
    }

    fun playFromTop() = onMain {
        engine.playFromTimelinePosition(0L, restartSession = true)
        if (bindSurface()) {
            // The replacement asked for audio focus before bindSurface() could
            // turn focus handling off, and the denial dropped its play request.
            engine.pause()
            engine.play()
        }
    }

    fun seekTo(positionMs: Long) = onMain {
        engine.seekTo(positionMs)
        bindSurface()
    }

    fun awaitEnded(step: String) = await(ended, step, "end")

    fun awaitReady(step: String) = await(ready, step, "settle")

    private fun await(latch: AtomicReference<CountDownLatch>, step: String, what: String) {
        assertTrue("$step did not $what", latch.get().await(30, TimeUnit.SECONDS))
        assertNull("$step failed: ${failure.get()?.let { "${it.errorCodeName}: ${it.cause?.message ?: it.message}" }}", failure.get())
    }

    private fun onMain(action: () -> Unit) {
        ended.set(CountDownLatch(1))
        ready.set(CountDownLatch(1))
        instrumentation.runOnMainSync(action)
    }

    /** Returns true when the engine handed out a new player instance. */
    private fun bindSurface(): Boolean {
        val player = engine.getPlayer() as CompositionPlayer
        if (player === boundPlayer) return false
        // Android 15 denies audio focus to a process with no foreground
        // activity, which would hold playback forever under instrumentation.
        player.setAudioAttributes(AudioAttributes.DEFAULT, false)
        player.setVideoSurface(imageReader.surface, Size(64, 64))
        boundPlayer = player
        return true
    }

    fun release() {
        instrumentation.runOnMainSync { engine.release() }
        imageReader.close()
        imageThread.quitSafely()
    }
}
