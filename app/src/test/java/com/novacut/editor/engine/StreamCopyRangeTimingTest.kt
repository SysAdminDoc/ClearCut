package com.novacut.editor.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamCopyRangeTimingTest {
    // A phone recording with a sync frame every 3.2 seconds.
    private val keyframesUs = listOf(0L, 3_200_000L, 6_400_000L)
    private val previousSync: (Long) -> Long? = { t -> keyframesUs.lastOrNull { it <= t } }

    @Test
    fun audioAndVideoFromTheSameInstantLandTogether() {
        val timing = streamCopyRangeTimings(listOf(StreamCopyMuxer.Range(4_000L, 6_000L)), previousSync).single()

        assertEquals(3_200_000L, timing.originUs)
        assertEquals(800_000L, timing.earlyStartUs)
        // The video sync frame the copy starts on opens the output.
        assertEquals(0L, timing.outputTimeUs(0L, 3_200_000L))
        // Sound and picture from 4.0 s in the source share one output time on every track.
        assertEquals(800_000L, timing.outputTimeUs(0L, 4_000_000L))
        assertNull("audio before the sync frame is dropped", timing.outputTimeUs(0L, 3_179_000L))
        assertTrue(timing.isPastEnd(6_000_000L))
        assertEquals(2_800_000L, timing.spanUs)
    }

    @Test
    fun windowsKeepTimelineOrderAndNeverOverlapOnOutput() {
        // The edit plays the later part of the recording first.
        val timings = streamCopyRangeTimings(
            listOf(StreamCopyMuxer.Range(6_400L, 8_000L), StreamCopyMuxer.Range(1_000L, 2_000L)),
            previousSync,
        )
        assertEquals(listOf(6_400_000L, 0L), timings.map { it.originUs })

        var cursorUs = 0L
        var lastWrittenUs = -1L
        for (timing in timings) {
            val firstUs = requireNotNull(timing.outputTimeUs(cursorUs, timing.originUs))
            assertTrue("window starts after the previous one", firstUs > lastWrittenUs)
            lastWrittenUs = requireNotNull(timing.outputTimeUs(cursorUs, timing.endUs - 1L))
            cursorUs += timing.spanUs
        }

        val audioOnly = streamCopyRangeTimings(listOf(StreamCopyMuxer.Range(1_000L, 2_000L))) { null }.single()
        assertEquals(1_000_000L, audioOnly.originUs)
    }
}
