package com.novacut.editor.engine

import com.novacut.editor.engine.FlashSafetyEngine.Kind
import com.novacut.editor.engine.FlashSafetyEngine.Warning
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * WCAG 2.3.1 (and ITU-R BT.1702) general-flash rule: a flash is a pair of opposing
 * changes of at least 10% relative luminance where the darker state is below 0.80,
 * and more than three flashes in any one second fails.
 */
class FlashSafetyEngineTest {

    /** A square-wave flash sampled the way the engine samples a clip: every 100 ms for 3 s. */
    private fun squareWave(flashesPerSecond: Int, low: Float, high: Float): FloatArray {
        val periodMs = 1000L / flashesPerSecond
        return FloatArray(30) { i ->
            val t = i * STEP_MS
            if (t % periodMs < periodMs / 2) high else low
        }
    }

    private fun generalWarnings(signal: FloatArray) =
        FlashSafetyEngine.flashWarnings(signal, STEP_MS, Kind.GENERAL_FLASH)

    @Test
    fun fourFlashesPerSecondFailsAndTwoPasses() {
        // At 4 Hz the 100 ms samples flip at 200, 300, 400 and 500 ms of every half
        // second, so every second holds eight transitions (four flashes) from the
        // first flip at 200 ms to the last sample at 2900 ms.
        assertEquals(
            listOf(Warning(200L, 2900L, Kind.GENERAL_FLASH)),
            generalWarnings(squareWave(4, low = 0.1f, high = 0.9f)),
        )
        // Two flashes a second is four transitions per second: allowed.
        assertEquals(emptyList<Warning>(), generalWarnings(squareWave(2, low = 0.1f, high = 0.9f)))
    }

    @Test
    fun aFlashNeedsATenPercentSwingAndADarkStateBelowPointEight() {
        // A 0.12 swing is a flash, so four a second fails...
        assertEquals(1, generalWarnings(squareWave(4, low = 0.40f, high = 0.52f)).size)
        // ...but a 0.08 swing isn't one at all.
        assertEquals(emptyList<Warning>(), generalWarnings(squareWave(4, low = 0.40f, high = 0.48f)))
        // A swing between 0.85 and 1.0 never dips below 0.80, so it isn't a general flash.
        assertEquals(emptyList<Warning>(), generalWarnings(squareWave(4, low = 0.85f, high = 1.0f)))
    }

    @Test
    fun framesAreMeasuredInRelativeLuminanceNotGammaEncodedLuma() {
        val white = 0xFFFFFFFF.toInt()
        val midGray = 0xFF808080.toInt()
        val pureRed = 0xFFFF0000.toInt()
        val black = 0xFF000000.toInt()

        assertEquals(1f, FlashSafetyEngine.frameLuminanceAndRed(IntArray(4) { white }).first, 1e-4f)
        // sRGB 128 decodes to 0.2159 linear (IEC 61966-2-1), not 0.502.
        assertEquals(0.2159f, FlashSafetyEngine.frameLuminanceAndRed(IntArray(4) { midGray }).first, 5e-4f)

        // Half the frame saturated red: luminance 0.2126 / 2, red level (R - G - B) / 2.
        val (lum, red) = FlashSafetyEngine.frameLuminanceAndRed(intArrayOf(pureRed, black, pureRed, black))
        assertEquals(0.1063f, lum, 1e-4f)
        assertEquals(0.5f, red, 1e-4f)
        // White isn't saturated red, so it adds nothing to the red level.
        assertEquals(0f, FlashSafetyEngine.frameLuminanceAndRed(IntArray(4) { white }).second, 1e-6f)
    }

    private companion object {
        const val STEP_MS = 100L
    }
}
