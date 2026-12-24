package com.novacut.editor.engine

import androidx.media3.effect.RgbMatrix
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AdjustmentEffectWindowTest {

    @Test
    fun anAdjustmentClipCoveringPartOfAClipChangesOnlyThoseFrames() {
        // Media clip on the timeline from 1 s to 11 s; adjustment clip from 3 s to 5 s.
        val window = adjustmentWindowUs(
            clipStartMs = 1_000L,
            clipDurationMs = 10_000L,
            adjustmentStartMs = 3_000L,
            adjustmentEndMs = 5_000L,
        )
        assertEquals(2_000_000L until 4_000_000L, window)

        val darken = floatArrayOf(
            0.5f, 0f, 0f, 0f,
            0f, 0.5f, 0f, 0f,
            0f, 0f, 0.5f, 0f,
            0f, 0f, 0f, 1f,
        )
        val limited = limitEffectToWindow(RgbMatrix { _, _ -> darken }, window!!) as RgbMatrix
        assertArrayEquals(darken, limited.getMatrix(3_000_000L, false), 0f)
        val identity = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)
        assertArrayEquals(identity, limited.getMatrix(1_000_000L, false), 0f)
        assertArrayEquals(identity, limited.getMatrix(4_000_000L, false), 0f)
    }

    @Test
    fun anAdjustmentClipSpanningTheWholeClipNeedsNoWindow() {
        assertNull(
            adjustmentWindowUs(
                clipStartMs = 1_000L,
                clipDurationMs = 10_000L,
                adjustmentStartMs = 0L,
                adjustmentEndMs = 12_000L,
            )
        )
    }
}
