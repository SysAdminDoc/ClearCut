package com.novacut.editor.engine

import android.content.ContextWrapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Cover score = 0.35 sharpness + 0.25 rule-of-thirds + 0.40 skin coverage. Rule of
 * thirds is 1 - 2 x distance to the nearest third line (0.33 / 0.66), so a frame
 * centered at 0.5 scores 1 - 2 x 0.16 = 0.68 on each axis.
 */
class AiThumbnailEngineTest {

    private val engine = AiThumbnailEngine(ContextWrapper(null))

    private fun argb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    private fun frame(pixel: (x: Int, y: Int) -> Int) = IntArray(W * H) { pixel(it % W, it / W) }

    @Test
    fun scoresSharpnessThirdsAndSkinByTheirWeights() {
        // Flat gray: no detail, no skin, no colored edges (so the centroid falls to
        // the middle): only 0.25 x 0.68 of thirds.
        val flatGray = engine.scorePixels(frame { _, _ -> argb(128, 128, 128) }, W, H)
        assertEquals(0.17f, flatGray, 1e-4f)

        // A black and white checkerboard has a Laplacian of +/-1020 everywhere, far past
        // full sharpness, and is still gray, so it adds the whole 0.35.
        val checker = engine.scorePixels(
            frame { x, y -> if ((x + y) % 2 == 0) argb(255, 255, 255) else argb(0, 0, 0) }, W, H,
        )
        assertEquals(0.52f, checker, 1e-4f)

        // A flat skin-tone frame is all skin (+0.40) with its edge mass spread evenly,
        // so its centroid sits in the middle give or take half a pixel.
        val skin = engine.scorePixels(frame { _, _ -> argb(200, 150, 120) }, W, H)
        assertEquals(0.57f, skin, 0.01f)

        assertTrue("a sharp frame outranks a flat one", checker > flatGray)
    }

    private companion object {
        const val W = 32
        const val H = 18
    }
}
