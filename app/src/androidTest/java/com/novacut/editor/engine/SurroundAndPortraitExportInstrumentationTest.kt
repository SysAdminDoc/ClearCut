package com.novacut.editor.engine

import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novacut.editor.model.AspectRatio
import com.novacut.editor.model.Clip
import com.novacut.editor.model.ExportConfig
import com.novacut.editor.model.Resolution
import com.novacut.editor.model.TimelineTimebase
import com.novacut.editor.model.Track
import com.novacut.editor.model.TrackType
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Collections

/**
 * Device contracts for the second report on issue #54: a clip with 5.1 sound must
 * export and replay, and a 9:16 export must pass its own output check.
 */
@RunWith(AndroidJUnit4::class)
class SurroundAndPortraitExportInstrumentationTest {

    @Test
    fun aSurroundSoundClipExportsWithStereoSound() {
        val surround = copyTestAsset("surround-51.mp4")
        try {
            val output = exportOnce(
                listOf(videoTrack(clip(surround, timelineStartMs = 0L, sourceDurationMs = 2_000L))),
                ExportConfig(resolution = Resolution.SD_480P, frameRate = 30),
            )
            try {
                val audio = audioTrackFormat(output)
                assertNotNull("the export lost its sound", audio)
                assertEquals(2, audio!!.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
            } finally {
                output.delete()
            }
        } finally {
            surround.delete()
        }
    }

    @Test
    fun aSurroundSoundClipAfterAStereoClipExports() {
        val surround = copyTestAsset("surround-51.mp4")
        val mono = copyTestAsset("export-30s-av.mp4")
        try {
            val track = videoTrack(
                clip(mono, timelineStartMs = 0L, sourceDurationMs = 30_000L, trimEndMs = 1_000L),
                clip(surround, timelineStartMs = 1_000L, sourceDurationMs = 2_000L),
            )
            exportOnce(listOf(track), ExportConfig(resolution = Resolution.SD_480P, frameRate = 30)).delete()
        } finally {
            surround.delete()
            mono.delete()
        }
    }

    @Test
    fun previewReplaysASurroundSoundClip() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val surround = copyTestAsset("surround-51.mp4", "surround-replay.mp4")
        val session = PreviewTestSession(
            buildTestVideoEngine(context),
            listOf(videoTrack(clip(surround, timelineStartMs = 0L, sourceDurationMs = 2_000L))),
        )
        try {
            session.prepare(startPositionMs = 0L, play = true)
            session.awaitEnded("first playback")
            repeat(2) { pass ->
                session.playFromTop()
                session.awaitEnded("replay ${pass + 1}")
            }
        } finally {
            session.release()
            surround.delete()
        }
    }

    @Test
    fun aPortraitExportPassesItsOwnOutputCheck() {
        val landscape = copyTestAsset("trim-boundary.mp4", "portrait-export-source.mp4")
        val config = ExportConfig(
            resolution = Resolution.SD_480P,
            aspectRatio = AspectRatio.RATIO_9_16,
            frameRate = 30,
        )
        try {
            val output = exportOnce(
                listOf(videoTrack(clip(landscape, timelineStartMs = 0L, sourceDurationMs = 1_000L))),
                config,
            )
            try {
                assertEquals(expectedDisplaySize(config), videoDisplaySize(output))
            } finally {
                output.delete()
            }
        } finally {
            landscape.delete()
        }
    }

    @Test
    fun aTimelineThatStartsWithAGapExportsAtTheRequestedSize() {
        // Media3 fills a leading gap with 16x16 blank frames; the encoder must not
        // take its size from them.
        val source = copyTestAsset("trim-boundary.mp4", "leading-gap-source.mp4")
        val config = ExportConfig(resolution = Resolution.SD_480P, frameRate = 30)
        try {
            val output = exportOnce(
                listOf(videoTrack(clip(source, timelineStartMs = 500L, sourceDurationMs = 1_000L))),
                config,
            )
            try {
                assertEquals(expectedDisplaySize(config), videoDisplaySize(output))
            } finally {
                output.delete()
            }
        } finally {
            source.delete()
        }
    }

    @Test
    fun everyOfferedFrameRateExportsAtThatRate() {
        // Issue #56 added 25 and 50; phone footage is usually 30 fps, so the higher
        // rates have to repeat frames rather than keep the source's 30.
        val source = copyTestAsset("trim-boundary.mp4", "frame-rate-source.mp4")
        try {
            for (rate in TimelineTimebase.FRAME_RATE_CHOICES) {
                val output = exportOnce(
                    listOf(videoTrack(clip(source, timelineStartMs = 0L, sourceDurationMs = 1_000L))),
                    ExportConfig(resolution = Resolution.SD_480P, frameRate = rate),
                )
                try {
                    val frames = videoSampleCount(output)
                    Log.i("FrameRateExport", "requested $rate fps, wrote $frames frames in 1 s")
                    assertEquals("frames written for 1 s at $rate fps", rate.toFloat(), frames.toFloat(), 1.5f)
                } finally {
                    output.delete()
                }
            }
        } finally {
            source.delete()
        }
    }

    private fun videoSampleCount(file: File): Int {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val track = (0 until extractor.trackCount).first {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/")
            }
            extractor.selectTrack(track)
            var count = 0
            while (extractor.sampleTime >= 0L) {
                count++
                extractor.advance()
            }
            return count
        } finally {
            extractor.release()
        }
    }

    private fun expectedDisplaySize(config: ExportConfig): Pair<Int, Int> {
        val (width, height) = config.resolution.forAspect(config.aspectRatio)
        val safe = Media3ExportRobustnessPolicy.encoderSafeDimensions(width, height)
        return safe.width to safe.height
    }

    /**
     * Runs one export and requires exactly one terminal callback: a completion. A
     * failure reported twice used to leave a bare Exception as the copied report.
     */
    private fun exportOnce(tracks: List<Track>, config: ExportConfig): File {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val output = File(context.cacheDir, "shape-export-${System.nanoTime()}.mp4")
        val engine = buildTestVideoEngine(context)
        val errors = Collections.synchronizedList(mutableListOf<Exception>())
        var completions = 0
        try {
            runBlocking {
                withTimeout(120_000L) {
                    engine.export(
                        tracks = tracks,
                        config = config,
                        outputFile = output,
                        onComplete = { completions++ },
                        onError = { errors += it },
                    )
                }
            }
        } finally {
            engine.release()
        }
        val described = errors.joinToString { failure ->
            val code = (failure as? androidx.media3.transformer.ExportException)?.errorCodeName
            listOfNotNull(failure.javaClass.simpleName, code, failure.message).joinToString(": ")
        }
        assertTrue("export failed: $described", errors.isEmpty())
        assertEquals("export completions", 1, completions)
        assertTrue("export wrote nothing", output.length() > 0L)
        return output
    }

    private fun videoTrack(vararg clips: Clip) = Track(type = TrackType.VIDEO, index = 0, clips = clips.toList())

    private fun clip(
        file: File,
        timelineStartMs: Long,
        sourceDurationMs: Long,
        trimEndMs: Long = sourceDurationMs,
    ) = Clip(
        sourceUri = Uri.fromFile(file),
        sourceDurationMs = sourceDurationMs,
        timelineStartMs = timelineStartMs,
        trimStartMs = 0L,
        trimEndMs = trimEndMs,
    )
}
