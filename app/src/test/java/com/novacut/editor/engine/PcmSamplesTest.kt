package com.novacut.editor.engine

import android.media.AudioFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PcmSamplesTest {

    @Test
    fun floatDecoderOutputReadsAsTheSame16BitSamplesAndOtherEncodingsAreRefused() {
        val expected = shortArrayOf(0, 1, -1, 1_234, -20_000, Short.MAX_VALUE, Short.MIN_VALUE)
        // Two bytes of padding ahead of the samples, as a decoder's buffer offset can leave.
        val pcm16 = ByteBuffer.allocate(2 + expected.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        pcm16.putShort(7)
        expected.forEach { pcm16.putShort(it) }
        assertArrayEquals(expected, pcmSamples(pcm16, 2, expected.size * 2, AudioFormat.ENCODING_PCM_16BIT))

        val pcmFloat = ByteBuffer.allocate(4 + expected.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        pcmFloat.putFloat(0.5f)
        expected.forEach { pcmFloat.putFloat(it / 32768f) }
        val fromFloat = pcmSamples(pcmFloat, 4, expected.size * 4, AudioFormat.ENCODING_PCM_FLOAT)
        expected.indices.forEach { i -> assertEquals("sample $i", expected[i].toDouble(), fromFloat[i].toDouble(), 1.0) }

        // Float past full scale clips instead of wrapping around.
        val loud = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putFloat(1.5f).putFloat(-2f)
        assertArrayEquals(
            shortArrayOf(Short.MAX_VALUE, Short.MIN_VALUE),
            pcmSamples(loud, 0, 8, AudioFormat.ENCODING_PCM_FLOAT),
        )

        val refused = assertThrows(UnsupportedPcmEncodingException::class.java) {
            pcmSamples(pcm16, 0, 4, AudioFormat.ENCODING_PCM_8BIT)
        }
        assertEquals(AudioFormat.ENCODING_PCM_8BIT, refused.encoding)
    }
}
