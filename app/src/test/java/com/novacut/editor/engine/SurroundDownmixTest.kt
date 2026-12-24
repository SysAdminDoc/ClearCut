package com.novacut.editor.engine

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.ByteBuffer
import java.nio.ByteOrder

// The mixer keeps its matrices in a SparseArray, which a plain JVM test stubs out.
@RunWith(RobolectricTestRunner::class)
class SurroundDownmixTest {

    @Test
    fun aFivePointOneFrameFoldsToStereoWithEachChannelOnItsOwnSide() {
        // FL FR FC LFE BL BR
        assertEquals(1_000 to 0, downmix(1_000, 0, 0, 0, 0, 0))
        assertEquals(0 to 1_000, downmix(0, 1_000, 0, 0, 0, 0))
        assertEquals(707 to 707, downmix(0, 0, 1_000, 0, 0, 0))
        assertEquals(500 to 500, downmix(0, 0, 0, 1_000, 0, 0))
        assertEquals(707 to 0, downmix(0, 0, 0, 0, 1_000, 0))
        assertEquals(0 to 707, downmix(0, 0, 0, 0, 0, 1_000))
    }

    @Test
    fun sevenPointOneSideChannelsLandOnTheirOwnSide() {
        // FL FR FC LFE BL BR SL SR
        assertEquals(707 to 0, downmix(0, 0, 0, 0, 0, 0, 1_000, 0))
        assertEquals(0 to 707, downmix(0, 0, 0, 0, 0, 0, 0, 1_000))
    }

    @Test
    fun monoAndStereoPassThroughUntouched() {
        for (channels in 1..2) {
            val processor = surroundDownmixProcessor()
            val output = processor.configure(AudioProcessor.AudioFormat(48_000, channels, C.ENCODING_PCM_16BIT))
            assertFalse("$channels-channel audio was remixed", processor.isActive)
            assertEquals(AudioProcessor.AudioFormat.NOT_SET, output)
        }
    }

    @Test
    fun everySurroundLayoutUpToEightChannelsBecomesStereo() {
        for (channels in 3..8) {
            val processor = surroundDownmixProcessor()
            val output = processor.configure(AudioProcessor.AudioFormat(48_000, channels, C.ENCODING_PCM_16BIT))
            assertTrue(processor.isActive)
            assertEquals("$channels channels", 2, output.channelCount)
        }
    }

    private fun downmix(vararg frame: Int): Pair<Int, Int> {
        val processor = surroundDownmixProcessor()
        processor.configure(AudioProcessor.AudioFormat(48_000, frame.size, C.ENCODING_PCM_16BIT))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        val input = ByteBuffer.allocateDirect(frame.size * 2).order(ByteOrder.nativeOrder())
        frame.forEach { input.putShort(it.toShort()) }
        input.flip()
        processor.queueInput(input)
        val output = processor.output
        return output.short.toInt() to output.short.toInt()
    }
}
