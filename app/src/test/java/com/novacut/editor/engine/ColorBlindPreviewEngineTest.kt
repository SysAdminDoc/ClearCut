package com.novacut.editor.engine

import com.novacut.editor.engine.ColorBlindPreviewEngine.Mode
import org.junit.Assert.assertArrayEquals
import org.junit.Test

class ColorBlindPreviewEngineTest {

    private fun apply(m: FloatArray, rgb: FloatArray) = FloatArray(3) { row ->
        m[row * 3] * rgb[0] + m[row * 3 + 1] * rgb[1] + m[row * 3 + 2] * rgb[2]
    }

    @Test
    fun simulationsKeepNeutralsNeutralAndAchromatopsiaShowsLuma() {
        // Dichromats see whites and grays the same as everyone (Brettel 1997), so no
        // simulation may tint them.
        for (mode in Mode.entries) {
            val m = ColorBlindPreviewEngine.matrixFor(mode)
            assertArrayEquals("$mode white", floatArrayOf(1f, 1f, 1f), apply(m, floatArrayOf(1f, 1f, 1f)), 1e-4f)
            assertArrayEquals("$mode gray", floatArrayOf(0.5f, 0.5f, 0.5f), apply(m, floatArrayOf(0.5f, 0.5f, 0.5f)), 1e-4f)
        }

        // Full color blindness shows every color as its Rec. 601 luma.
        val orange = floatArrayOf(1f, 0.5f, 0.2f)
        val luma = 0.299f * 1f + 0.587f * 0.5f + 0.114f * 0.2f
        assertArrayEquals(
            floatArrayOf(luma, luma, luma),
            apply(ColorBlindPreviewEngine.matrixFor(Mode.ACHROMATOPSIA), orange),
            1e-5f,
        )
        // Off leaves colors alone.
        assertArrayEquals(orange, apply(ColorBlindPreviewEngine.matrixFor(Mode.OFF), orange), 0f)
    }
}
