package com.novacut.editor.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novacut.editor.model.Clip
import com.novacut.editor.model.ExportConfig
import com.novacut.editor.model.Resolution
import com.novacut.editor.model.Track
import com.novacut.editor.model.TrackType
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Device contracts for issue #54: photo timelines export, and preview survives its own end. */
@RunWith(AndroidJUnit4::class)
class StillImageTimelineInstrumentationTest {

    @Test
    fun aPhotoOnlyTimelineExportsAtItsTimelineLength() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val first = writeStill(context, "export-still-a.png", Color.RED)
        val second = writeStill(context, "export-still-b.png", Color.BLUE)
        val output = File(context.cacheDir, "still-export-${System.nanoTime()}.mp4")
        val engine = buildTestVideoEngine(context)
        try {
            val track = Track(
                type = TrackType.VIDEO,
                index = 0,
                clips = listOf(
                    stillClip(first, timelineStartMs = 0L, trimEndMs = 3_000L),
                    // A trimmed still must export at its trimmed length, not the 3 s source span.
                    stillClip(second, timelineStartMs = 3_000L, trimEndMs = 1_500L),
                ),
            )
            var completed = false
            var error: Exception? = null

            runBlocking {
                withTimeout(90_000L) {
                    engine.export(
                        tracks = listOf(track),
                        config = ExportConfig(resolution = Resolution.SD_480P, frameRate = 30),
                        outputFile = output,
                        onComplete = { completed = true },
                        onError = { error = it },
                    )
                }
            }

            assertNull("photo export reported an error: ${error?.message}", error)
            assertTrue("photo export did not complete", completed)
            val verification = ExportOutputVerifier.verify(
                outputFile = output,
                expectVideo = true,
                expectedDurationMs = 4_500L,
                durationToleranceMs = 250L,
            )
            assertTrue("photo export failed verification: ${verification.reason}", verification.valid)
        } finally {
            engine.release()
            first.delete()
            second.delete()
            output.delete()
        }
    }

    @Test
    fun previewPlaysAndScrubsAgainAfterTheTimelineEnds() = withPreviewSession { session ->
        session.prepare(startPositionMs = 0L, play = true)
        session.awaitEnded("first playback")

        // The editor's loop and Play-at-end both restart from the top; each pass
        // needs a player whose compositor has not already seen end of input.
        repeat(3) { pass ->
            session.playFromTop()
            session.awaitEnded("replay ${pass + 1}")
        }

        session.seekTo(500L)
        session.awaitReady("scrub after the end")
    }

    @Test
    fun previewOpenedWithThePlayheadAtTheEndPlaysFromTheTop() = withPreviewSession { session ->
        // A project reopens at its saved playhead. Parked at the end, the sequences
        // signal end of input without the player ever reporting it ended.
        session.prepare(startPositionMs = PREVIEW_TIMELINE_MS, play = false)
        session.awaitReady("prepare at the end")

        session.playFromTop()
        session.awaitEnded("playback from the top")
    }

    private fun withPreviewSession(block: (PreviewTestSession) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val video = copyTestAsset("trim-boundary.mp4", "replay-source.mp4")
        val still = writeStill(context, "replay-still.png", Color.GREEN)
        val track = Track(
            type = TrackType.VIDEO,
            index = 0,
            clips = listOf(
                Clip(
                    sourceUri = Uri.fromFile(video),
                    sourceDurationMs = 1_000L,
                    timelineStartMs = 0L,
                ),
                stillClip(still, timelineStartMs = 1_000L, trimEndMs = 1_000L, sourceDurationMs = 1_000L),
            ),
        )
        val session = PreviewTestSession(buildTestVideoEngine(context), listOf(track))
        try {
            block(session)
        } finally {
            session.release()
            video.delete()
            still.delete()
        }
    }

    private fun stillClip(
        file: File,
        timelineStartMs: Long,
        trimEndMs: Long,
        sourceDurationMs: Long = 3_000L,
    ) = Clip(
        sourceUri = Uri.fromFile(file),
        sourceDurationMs = sourceDurationMs,
        timelineStartMs = timelineStartMs,
        trimStartMs = 0L,
        trimEndMs = trimEndMs,
    )

    private fun writeStill(context: Context, name: String, color: Int): File {
        val file = File(context.cacheDir, name)
        val bitmap = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        try {
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            bitmap.recycle()
        }
        return file
    }

    private companion object {
        const val PREVIEW_TIMELINE_MS = 2_000L
    }
}
