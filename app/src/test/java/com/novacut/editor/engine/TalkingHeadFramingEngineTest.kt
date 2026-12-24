package com.novacut.editor.engine

import android.content.ContextWrapper
import com.novacut.editor.engine.TalkingHeadFramingEngine.FrameCenter
import com.novacut.editor.model.KeyframeProperty
import org.junit.Assert.assertEquals
import org.junit.Test

class TalkingHeadFramingEngineTest {

    @Test
    fun skinCentroidFindsTheFaceBlock() {
        val w = 40
        val h = 30
        // Skin-tone block over columns 24..31 and rows 3..8 on a blue backdrop: its
        // middle is at x = 28 / 40 = 0.7 and y = 6 / 30 = 0.2.
        val skin = (0xFF shl 24) or (210 shl 16) or (160 shl 8) or 130
        val backdrop = (0xFF shl 24) or (30 shl 16) or (60 shl 8) or 200
        val pixels = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            if (x in 24..31 && y in 3..8) skin else backdrop
        }
        val (cx, cy) = TalkingHeadFramingEngine.skinCentroid(pixels, w, h)
        // Within one sample pixel of the block's middle.
        assertEquals(0.7f, cx, 1f / w)
        assertEquals(0.2f, cy, 1f / h)

        // No skin at all keeps the frame centered.
        assertEquals(0.5f to 0.5f, TalkingHeadFramingEngine.skinCentroid(IntArray(w * h) { backdrop }, w, h))
    }

    @Test
    fun keyframesMoveTheFaceToCenterAndTheTopThirdInClipTime() {
        val engine = TalkingHeadFramingEngine(ContextWrapper(null))
        // Clip trimmed to source 2000..3000 ms: source time maps to clip time minus 2000.
        val sourceToClip: (Long) -> Long? = { t -> if (t in 2000L..3000L) t - 2000L else null }
        val centers = listOf(
            FrameCenter(1500L, 0.1f, 0.1f), // before the trim: dropped
            FrameCenter(2500L, 0.75f, 0.5f),
        )

        val kfs = engine.toKeyframes(centers, clipDurationMs = 1000L, sourceToClipMs = sourceToClip)

        assertEquals(2, kfs.size)
        val x = kfs.single { it.property == KeyframeProperty.POSITION_X }
        val y = kfs.single { it.property == KeyframeProperty.POSITION_Y }
        assertEquals(500L, x.timeOffsetMs)
        assertEquals(500L, y.timeOffsetMs)
        // Position is in half-frame units (+X right, +Y down). A face a quarter frame
        // right of center moves left by half a unit; one at mid height moves up by
        // a sixth of the frame (a third of a unit) to sit on the top third line.
        assertEquals(-0.5f, x.value, 1e-4f)
        assertEquals(-1f / 3f, y.value, 1e-4f)
    }
}
