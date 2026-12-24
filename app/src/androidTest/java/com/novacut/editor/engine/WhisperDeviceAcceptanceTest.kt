package com.novacut.editor.engine

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novacut.editor.engine.whisper.WhisperEngine
import com.novacut.editor.engine.whisper.WhisperModelState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Device acceptance for the pinned Whisper tiny.en model on the bundled ONNX
 * Runtime. speech-quick-brown-fox.m4a is a 3.7 second synthesized sentence,
 * "The quick brown fox jumps over the lazy dog."
 */
@RunWith(AndroidJUnit4::class)
class WhisperDeviceAcceptanceTest {

    @Test
    fun theBundledRuntimeTranscribesASpokenSentence() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val engine = WhisperEngine(context, ModelDownloadManager(context))
        assumeTrue(
            "Seed the pinned Whisper tiny.en files through AI Tools before running this acceptance test.",
            engine.refreshModelState() == WhisperModelState.READY,
        )
        val clip = File(context.cacheDir, "whisper-speech-${System.nanoTime()}.m4a")
        instrumentation.context.assets.open("speech-quick-brown-fox.m4a").use { input ->
            clip.outputStream().use(input::copyTo)
        }
        try {
            val transcript = engine.transcribe(Uri.fromFile(clip)).joinToString(" ") { it.text }.lowercase()

            assertTrue(
                "Whisper missed the spoken words: \"$transcript\"",
                listOf("quick", "brown", "fox", "lazy", "dog").all { it in transcript },
            )
        } finally {
            clip.delete()
        }
    }

    /**
     * The same sentence as 5.1 AAC, voice mostly in the center channel. Whisper used to
     * step through the decoder's output six samples a frame even when the decoder had
     * folded it to stereo, so it heard the audio three times too fast.
     */
    @Test
    fun aSurroundSoundClipIsTranscribedToo() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val engine = WhisperEngine(context, ModelDownloadManager(context))
        assumeTrue(
            "Seed the pinned Whisper tiny.en files through AI Tools before running this acceptance test.",
            engine.refreshModelState() == WhisperModelState.READY,
        )
        val clip = File(context.cacheDir, "whisper-speech-51-${System.nanoTime()}.m4a")
        instrumentation.context.assets.open("speech-quick-brown-fox-51.m4a").use { input ->
            clip.outputStream().use(input::copyTo)
        }
        try {
            Log.i("WhisperDeviceTest", "5.1 AAC decodes as ${decoderOutputLayout(clip)}")
            val transcript = engine.transcribe(Uri.fromFile(clip)).joinToString(" ") { it.text }.lowercase()

            assertTrue(
                "Whisper missed the spoken words in 5.1: \"$transcript\"",
                listOf("quick", "brown", "fox", "lazy", "dog").all { it in transcript },
            )
        } finally {
            clip.delete()
        }
    }

    /** "channels x rate" of what this phone's decoder hands back for [file]'s audio. */
    private fun decoderOutputLayout(file: File): String {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val track = (0 until extractor.trackCount).first {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
            }
            val format = extractor.getTrackFormat(track)
            extractor.selectTrack(track)
            val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            try {
                decoder.configure(format, null, null, 0)
                decoder.start()
                val info = MediaCodec.BufferInfo()
                repeat(200) {
                    val input = decoder.dequeueInputBuffer(10_000)
                    if (input >= 0) {
                        val size = extractor.readSampleData(decoder.getInputBuffer(input)!!, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        } else {
                            decoder.queueInputBuffer(input, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                    val output = decoder.dequeueOutputBuffer(info, 10_000)
                    if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val out = decoder.outputFormat
                        return "${out.getInteger(MediaFormat.KEY_CHANNEL_COUNT)} channels x " +
                            "${out.getInteger(MediaFormat.KEY_SAMPLE_RATE)} Hz (track says " +
                            "${format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)} x ${format.getInteger(MediaFormat.KEY_SAMPLE_RATE)})"
                    }
                    if (output >= 0) decoder.releaseOutputBuffer(output, false)
                }
                return "unknown"
            } finally {
                decoder.release()
            }
        } finally {
            extractor.release()
        }
    }

    @Test
    fun silenceProducesNoCaptions() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val engine = WhisperEngine(context, ModelDownloadManager(context))
        assumeTrue(
            "Seed the pinned Whisper tiny.en files through AI Tools before running this acceptance test.",
            engine.refreshModelState() == WhisperModelState.READY,
        )
        val clip = File(context.cacheDir, "whisper-silence-${System.nanoTime()}.wav")
        clip.writeBytes(silentWav(seconds = 10))
        try {
            val segments = engine.transcribe(Uri.fromFile(clip))

            assertTrue("Whisper captioned silence: $segments", segments.isEmpty())
        } finally {
            clip.delete()
        }
    }

    /**
     * The merged decoder's attention cache must not change what Whisper writes. New
     * downloads only fetch the merged decoder, so seed the plain `decoder_model.onnx`
     * beside `decoder_model_merged.onnx` in `files/whisper` to run this. The logcat line
     * gives both decode times for the record.
     */
    @Test
    fun theCachedDecoderWritesTheSameCaptionsAsThePlainOne() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val dir = File(context.filesDir, "whisper")
        assumeTrue(
            "Seed decoder_model.onnx beside decoder_model_merged.onnx to compare the two decoders.",
            File(dir, "decoder_model.onnx").isFile && File(dir, "decoder_model_merged.onnx").isFile,
        )
        val engine = WhisperEngine(context, ModelDownloadManager(context))
        assumeTrue(engine.refreshModelState() == WhisperModelState.READY)
        val clip = File(context.cacheDir, "whisper-speech-cache-${System.nanoTime()}.m4a")
        instrumentation.context.assets.open("speech-quick-brown-fox.m4a").use { input ->
            clip.outputStream().use(input::copyTo)
        }
        try {
            engine.preferPlainDecoder = true
            val plainStart = SystemClock.elapsedRealtime()
            val plain = engine.transcribe(Uri.fromFile(clip))
            val plainMs = SystemClock.elapsedRealtime() - plainStart
            engine.preferPlainDecoder = false
            val cachedStart = SystemClock.elapsedRealtime()
            val cached = engine.transcribe(Uri.fromFile(clip))
            val cachedMs = SystemClock.elapsedRealtime() - cachedStart
            Log.i("WhisperDeviceTest", "Transcribed with the plain decoder in ${plainMs}ms, cached in ${cachedMs}ms")

            assertTrue("The plain decoder wrote nothing", plain.isNotEmpty())
            assertEquals(
                plain.map { Triple(it.startMs, it.endMs, it.text) },
                cached.map { Triple(it.startMs, it.endMs, it.text) },
            )
        } finally {
            engine.preferPlainDecoder = false
            clip.delete()
        }
    }

    /** 16 kHz mono 16-bit PCM of digital silence, with a canonical 44-byte header. */
    private fun silentWav(seconds: Int): ByteArray {
        val sampleRate = 16_000
        val dataBytes = sampleRate * 2 * seconds
        return java.nio.ByteBuffer.allocate(44 + dataBytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + dataBytes); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1)
            putInt(sampleRate); putInt(sampleRate * 2); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(dataBytes)
        }.array()
    }
}
