package com.novacut.editor.engine

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.muxer.BufferInfo
import com.novacut.editor.model.AudioCodec
import com.novacut.editor.model.ExportConfig
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

class AudioFileExportTest {

    @Test
    fun audioTargetsTheMuxersCannotTakeAreRefusedByNameBeforeEncoding() {
        val wav = ExportConfig(exportAudioOnly = true, audioCodec = AudioCodec.PCM)
        val ogg = ExportConfig(exportStemsOnly = true, audioCodec = AudioCodec.OPUS)
        assertNull(audioTargetRefusal(wav) { false })
        assertNull(audioTargetRefusal(ExportConfig(exportStemsOnly = true, audioCodec = AudioCodec.PCM)) { false })
        assertNull(audioTargetRefusal(ogg) { it == MimeTypes.AUDIO_OPUS })
        assertEquals(AudioTargetRefusal.NO_ENCODER_ON_DEVICE, audioTargetRefusal(ogg) { false })
        assertEquals(
            AudioTargetRefusal.NO_MUXER_FOR_CODEC,
            audioTargetRefusal(ExportConfig(exportAudioOnly = true, audioCodec = AudioCodec.FLAC)) { true },
        )
        assertEquals(
            AudioTargetRefusal.VIDEO_NEEDS_AAC,
            audioTargetRefusal(ExportConfig(audioCodec = AudioCodec.PCM)) { true },
        )
        assertNull(audioTargetRefusal(ExportConfig()) { false })

        val refused = UnsupportedAudioExportException(AudioCodec.OPUS, AudioTargetRefusal.NO_ENCODER_ON_DEVICE)
        assertEquals("This device has no Opus encoder", refused.message)

        assertEquals(AudioFileTarget.WAV, AudioFileTarget.forExport(wav))
        assertEquals(AudioFileTarget.OGG, AudioFileTarget.forExport(ogg))
        assertNull(AudioFileTarget.forExport(ExportConfig(exportAudioOnly = true)))
        assertNull(AudioFileTarget.forExport(ExportConfig(audioCodec = AudioCodec.PCM)))
        assertEquals(listOf(MimeTypes.AUDIO_RAW), AudioFileTarget.WAV.muxerFactory().getSupportedSampleMimeTypes(C.TRACK_TYPE_AUDIO))
        assertEquals(listOf(MimeTypes.AUDIO_OPUS), AudioFileTarget.OGG.muxerFactory().getSupportedSampleMimeTypes(C.TRACK_TYPE_AUDIO))
        assertTrue(AudioFileTarget.WAV.muxerFactory().getSupportedSampleMimeTypes(C.TRACK_TYPE_VIDEO).isEmpty())
    }

    @Test
    fun aWavExportHoldsExactlyTheMixedSamplesTransformerHandsTheEncoder() {
        // Transformer asks for audio/raw, finds no platform encoder claiming it, and
        // sends the request with no MIME type, so the passthrough has to cope with that.
        val requested = Format.Builder()
            .setSampleRate(48_000)
            .setChannelCount(2)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .build()
        val codec = PcmPassthroughEncoderFactory(object : androidx.media3.transformer.Codec.EncoderFactory {
            override fun createForAudioEncoding(format: Format, logSessionId: android.media.metrics.LogSessionId?) =
                error("the real encoder must not be asked")
            override fun createForVideoEncoding(format: Format, logSessionId: android.media.metrics.LogSessionId?) =
                error("no video in a WAV export")
        }).createForAudioEncoding(requested, null)
        assertEquals(MimeTypes.AUDIO_RAW, codec.getConfigurationFormat().sampleMimeType)
        assertEquals(C.ENCODING_PCM_16BIT, codec.getOutputFormat()?.pcmEncoding)

        val mix = ByteArray(4 * 1500) { (it * 7 + 3).toByte() }
        val dir = Files.createTempDirectory("wav-export-test-").toFile()
        try {
            val file = File(dir, "mix.wav")
            val muxer = AudioFileTarget.WAV.muxerFactory().create(file.absolutePath)
            val track = muxer.addTrack(codec.getOutputFormat()!!)
            // Source metadata Transformer forwards must not reach the WAV muxer, which throws on it.
            muxer.addMetadataEntry(object : Metadata.Entry {})

            val input = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DISABLED)
            val timesUs = mutableListOf<Long>()
            var offset = 0
            var timeUs = 0L
            while (offset < mix.size) {
                assertTrue(codec.maybeDequeueInputBuffer(input))
                val data = input.data!!
                val chunk = minOf(data.remaining(), mix.size - offset, 2_000)
                data.put(mix, offset, chunk)
                input.timeUs = timeUs
                input.setFlags(0)
                input.flip()
                codec.queueInputBuffer(input)
                offset += chunk
                // Like Transformer: end of stream lands on the same buffer, with no dequeue,
                // right after the last partial buffer.
                if (offset >= mix.size) {
                    input.timeUs = timeUs + chunk / 4 * 1_000_000L / 48_000
                    input.addFlag(C.BUFFER_FLAG_END_OF_STREAM)
                    input.flip()
                    codec.queueInputBuffer(input)
                }
                while (codec.getOutputBuffer() != null) {
                    val info = codec.getOutputBufferInfo()!!
                    timesUs += info.presentationTimeUs
                    muxer.writeSampleData(track, codec.getOutputBuffer()!!, BufferInfo(info.presentationTimeUs, info.size, 0))
                    codec.releaseOutputBuffer(false)
                }
                timeUs += chunk / 4 * 1_000_000L / 48_000
            }
            assertTrue(codec.isEnded())
            muxer.close()

            assertEquals(listOf(0L, 10_416L, 20_832L), timesUs)
            assertEquals(ExportContainer.WAV, detectExportContainer(file))
            assertEquals(ExportContainer.WAV, expectedContainerForExtension("wav"))
            assertArrayEquals(mix, wavDataChunk(file.readBytes()))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun floatMixesAreWrittenAs16BitAndOggFilesAreRecognized() {
        val codec = PcmPassthroughCodec(
            Format.Builder().setSampleRate(48_000).setChannelCount(1).setPcmEncoding(C.ENCODING_PCM_FLOAT).build(),
        )
        assertEquals(C.ENCODING_PCM_16BIT, codec.getOutputFormat().pcmEncoding)
        val input = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DISABLED)
        assertTrue(codec.maybeDequeueInputBuffer(input))
        listOf(1f, -1f, 0.5f, 2f, Float.NaN).forEach { input.data!!.putFloat(it) }
        input.flip()
        codec.queueInputBuffer(input)
        val out = codec.getOutputBuffer()!!.order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(listOf<Short>(32767, -32767, 16384, 32767, 0), List(5) { out.short })
        codec.releaseOutputBuffer(false)
        codec.signalEndOfInputStream()
        assertTrue(codec.isEnded())

        val dir = Files.createTempDirectory("ogg-detect-test-").toFile()
        try {
            val ogg = File(dir, "mix.ogg").apply { writeBytes("OggS".toByteArray() + ByteArray(24)) }
            assertEquals(ExportContainer.OGG, detectExportContainer(ogg))
            assertEquals(ExportContainer.OGG, expectedContainerForExtension("ogg"))
            val notWav = File(dir, "riff.avi").apply { writeBytes("RIFF0000AVI ".toByteArray()) }
            assertFalse(detectExportContainer(notWav) == ExportContainer.WAV)
            // Saved to the Music collection like M4A, with a type players recognize.
            assertTrue(exportUsesAudioCollection("mix.wav") && exportUsesAudioCollection("stem_1.ogg"))
            assertEquals("audio/x-wav", exportMimeTypeFor("mix.wav"))
            assertEquals("audio/ogg", exportMimeTypeFor("stem_1.ogg"))
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun wavDataChunk(bytes: ByteArray): ByteArray {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 12
        while (offset + 8 <= bytes.size) {
            val id = String(bytes, offset, 4, Charsets.US_ASCII)
            val size = buffer.getInt(offset + 4)
            if (id == "data") return bytes.copyOfRange(offset + 8, offset + 8 + size)
            offset += 8 + size + (size and 1)
        }
        error("no data chunk")
    }
}
