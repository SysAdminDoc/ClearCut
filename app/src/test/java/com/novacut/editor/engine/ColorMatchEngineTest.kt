package com.novacut.editor.engine

import com.novacut.editor.model.ColorGrade
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.pow

class ColorMatchEngineTest {

    private fun argb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    /** Half the frame one color, half the other. */
    private fun twoTone(a: Int, b: Int) = IntArray(64) { if (it % 2 == 0) a else b }

    /** The grade shader's math (lift, gain, gamma, then offset) on one 0..1 channel. */
    private fun grade(x: Float, lift: Float, gamma: Float, gain: Float, offset: Float): Float {
        var v = x * gain + lift * (1f - x)
        v = max(v, 0f).pow(1f / max(gamma, 0.01f))
        return (v + offset).coerceIn(0f, 1f)
    }

    private fun graded(pixel: Int, g: ColorGrade): Triple<Float, Float, Float> {
        val r = ((pixel shr 16) and 0xFF) / 255f
        val gr = ((pixel shr 8) and 0xFF) / 255f
        val b = (pixel and 0xFF) / 255f
        return Triple(
            grade(r, g.liftR, g.gammaR, g.gainR, g.offsetR),
            grade(gr, g.liftG, g.gammaG, g.gainG, g.offsetG),
            grade(b, g.liftB, g.gammaB, g.gainB, g.offsetB),
        )
    }

    @Test
    fun matchedTargetTakesOnTheReferenceMeanAndSpread() {
        // Reference: (0.8, 0.6, 0.4) and (0.4, 0.2, 0.0), so mean (0.6, 0.4, 0.2), spread 0.2.
        val reference = twoTone(argb(204, 153, 102), argb(102, 51, 0))
        // Target: a gray pair 77 +/- 34, so mean 0.302 and spread 0.133 on every channel.
        val target = twoTone(argb(111, 111, 111), argb(43, 43, 43))

        val refStats = ColorMatchEngine.analyzePixels(reference)
        assertEquals(0.6f, refStats.avgR, 1e-4f)
        assertEquals(0.2f, refStats.stdB, 1e-4f)

        val g = ColorMatchEngine.generateColorMatch(refStats, ColorMatchEngine.analyzePixels(target))
        assertTrue(g.enabled)

        // Reinhard transfer maps each target tone onto the matching reference tone,
        // so the graded pair is the reference pair itself.
        val light = graded(argb(111, 111, 111), g)
        val dark = graded(argb(43, 43, 43), g)
        assertEquals(0.8f, light.first, 2e-3f)
        assertEquals(0.6f, light.second, 2e-3f)
        assertEquals(0.4f, light.third, 2e-3f)
        assertEquals(0.4f, dark.first, 2e-3f)
        assertEquals(0.2f, dark.second, 2e-3f)
        assertEquals(0.0f, dark.third, 2e-3f)
    }
}
