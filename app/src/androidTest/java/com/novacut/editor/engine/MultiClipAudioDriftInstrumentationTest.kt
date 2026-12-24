package com.novacut.editor.engine

import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novacut.editor.model.Clip
import com.novacut.editor.model.ExportConfig
import com.novacut.editor.model.Resolution
import com.novacut.editor.model.Track
import com.novacut.editor.model.TrackType
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Media3 sequences drift when an item's audio runs past its video (androidx/media#921,
 * fixed upstream only for audio that runs short). `sync-flash-beep.mp4` is one second of
 * 30 fps video that opens on three white frames, with 1.04 s of audio that opens on a
 * 50 ms 1 kHz beep. Twenty copies back to back put a flash and a beep at every second,
 * and the last beep has to land within one frame of where the first one did.
 */
@RunWith(AndroidJUnit4::class)
class MultiClipAudioDriftInstrumentationTest {

    @Test
    fun twentyClipsKeepTheLastBeepOnItsFlash() {
        // getFramesAtIndex arrived in API 28.
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = copyTestAsset("sync-flash-beep.mp4", "drift-source-${System.nanoTime()}.mp4")
        val output = File(context.cacheDir, "drift-output-${System.nanoTime()}.mp4")
        val engine = buildTestVideoEngine(context)
        try {
            val clips = (0 until CLIPS).map { index ->
                Clip(
                    sourceUri = Uri.fromFile(source),
                    sourceDurationMs = 1_000L,
                    timelineStartMs = index * 1_000L,
                    trimStartMs = 0L,
                    trimEndMs = 1_000L,
                )
            }
            val track = Track(type = TrackType.VIDEO, index = 0, clips = clips)
            var completed = false
            var error: Exception? = null
            runBlocking {
                withTimeout(240_000L) {
                    engine.export(
                        tracks = listOf(track),
                        config = ExportConfig(resolution = Resolution.SD_480P, frameRate = 30),
                        outputFile = output,
                        onComplete = { completed = true },
                        onError = { error = it },
                    )
                }
            }
            assertNull("the twenty-clip export reported an error: ${error?.message}", error)
            assertTrue("the twenty-clip export did not complete", completed)

            val flashes = flashOnsetsMs(output)
            val beeps = beepOnsetsMs(output)
            val offsets = flashes.zip(beeps) { flash, beep -> beep - flash }
            Log.i(TAG, "flashes $flashes, beeps $beeps, audio minus video per clip (ms) $offsets")
            assertEquals("flashes found in the export: $flashes", CLIPS, flashes.size)
            assertEquals("beeps found in the export: $beeps", CLIPS, beeps.size)
            val drift = offsets.last() - offsets.first()
            assertTrue(
                "audio drifted ${drift}ms between the first clip and the last (offsets $offsets)",
                abs(drift) <= FRAME_MS,
            )
        } finally {
            engine.release()
            source.delete()
            output.delete()
        }
    }

    /** Where each run of bright frames starts, by the frame's presentation time. */
    private fun flashOnsetsMs(file: File): List<Long> {
        val times = videoSampleTimesUs(file)
        val retriever = MediaMetadataRetriever()
        val onsets = mutableListOf<Long>()
        try {
            retriever.setDataSource(file.absolutePath)
            val params = MediaMetadataRetriever.BitmapParams().apply { preferredConfig = Bitmap.Config.RGB_565 }
            var wasBright = false
            var index = 0
            while (index < times.size) {
                val batch = retriever.getFramesAtIndex(index, minOf(FRAME_BATCH, times.size - index), params)
                if (batch.isEmpty()) break
                batch.forEachIndexed { offset, bitmap ->
                    val bright = meanLuma(bitmap) > 128f
                    if (bright && !wasBright) onsets += times[index + offset] / 1_000L
                    wasBright = bright
                    bitmap.recycle()
                }
                index += batch.size
            }
        } finally {
            retriever.release()
        }
        return onsets
    }

    private fun meanLuma(bitmap: Bitmap): Float {
        var sum = 0f
        for (gy in 0 until GRID) {
            for (gx in 0 until GRID) {
                val color = bitmap.getPixel(
                    ((gx + 0.5f) * bitmap.width / GRID).toInt(),
                    ((gy + 0.5f) * bitmap.height / GRID).toInt(),
                )
                sum += 0.299f * Color.red(color) + 0.587f * Color.green(color) + 0.114f * Color.blue(color)
            }
        }
        return sum / (GRID * GRID)
    }

    private fun videoSampleTimesUs(file: File): List<Long> {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            val track = (0 until extractor.trackCount).first {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            }
            extractor.selectTrack(track)
            buildList {
                while (extractor.sampleTime >= 0L) {
                    add(extractor.sampleTime)
                    extractor.advance()
                }
            }.sorted()
        } finally {
            extractor.release()
        }
    }

    /** Where each beep starts: the first loud sample after at least 200 ms of quiet. */
    private fun beepOnsetsMs(file: File): List<Long> {
        val extractor = MediaExtractor()
        extractor.setDataSource(file.absolutePath)
        val track = (0 until extractor.trackCount).first {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        }
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        val onsets = mutableListOf<Long>()
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var quiet = Long.MAX_VALUE / 2
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                if (!inputDone) {
                    val input = codec.dequeueInputBuffer(10_000)
                    if (input >= 0) {
                        val size = extractor.readSampleData(codec.getInputBuffer(input)!!, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(input, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val output = codec.dequeueOutputBuffer(info, 10_000)
                if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    rate = codec.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = codec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                } else if (output >= 0) {
                    val samples = codec.getOutputBuffer(output)!!.order(ByteOrder.nativeOrder()).asShortBuffer()
                    val frames = samples.remaining() / channels
                    for (frame in 0 until frames) {
                        var level = 0f
                        for (channel in 0 until channels) level += abs(samples.get(frame * channels + channel) / 32768f)
                        level /= channels
                        if (level > 0.2f && quiet >= rate / 5) {
                            onsets += (info.presentationTimeUs + frame * 1_000_000L / rate) / 1_000L
                        }
                        quiet = if (level < 0.05f) quiet + 1 else 0
                    }
                    codec.releaseOutputBuffer(output, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }
            }
        } finally {
            codec.release()
            extractor.release()
        }
        return onsets
    }

    private companion object {
        const val TAG = "AudioDriftTest"
        const val CLIPS = 20
        const val FRAME_MS = 34L
        const val FRAME_BATCH = 15
        const val GRID = 8
    }
}
