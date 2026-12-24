package com.novacut.editor.engine

import android.net.FakeUri
import com.novacut.editor.ai.reframePosition
import com.novacut.editor.model.Clip
import com.novacut.editor.model.KeyframeProperty
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartReframeFramingTest {

    private val landscape = 16f / 9f
    private val portrait = 9f / 16f
    private val eps = 1e-4f

    private fun result(centersX: List<Float>, stepMs: Long = 500L, sourceRatio: Float = landscape) =
        SmartReframeEngine.ReframeResult(
            cropWindows = centersX.map { SmartReframeEngine.CropWindow(it, 0.5f, 0.3f, 0.8f) },
            frameRate = 30f,
            strategy = SmartReframeEngine.ReframeStrategy.PAN,
            sampleTimesMs = centersX.indices.map { it * stepMs },
            sourceAspectRatio = sourceRatio,
        )

    private fun clip(trimStartMs: Long = 0L, trimEndMs: Long = 10_000L, speed: Float = 1f, reversed: Boolean = false) =
        Clip(
            sourceUri = FakeUri,
            sourceDurationMs = 10_000L,
            timelineStartMs = 0L,
            trimStartMs = trimStartMs,
            trimEndMs = trimEndMs,
            speed = speed,
            isReversed = reversed,
        )

    @Test
    fun keyframesLandWhereTheTrimmedFasterClipShowsEachSample() {
        // 21 samples over the 10 s source; the clip shows 2..6 s at 2x, so 2 s on the timeline.
        val centers = (0..20).map { 0.2f + 0.03f * it }
        val framing = SmartReframeEngine.framingFor(clip(2_000L, 6_000L, speed = 2f), result(centers), portrait)
        assertNotNull(framing)
        val xs = framing!!.keyframes.filter { it.property == KeyframeProperty.POSITION_X }
        assertEquals((0..8).map { it * 250L }, xs.map { it.timeOffsetMs })
        // Sample 4 (2 s) opens the clip, so its framing is the starting position.
        val (startX, _) = reframePosition(centers[4], 0.5f, landscape, portrait)
        assertEquals(startX, framing.positionX, eps)
        assertEquals(startX, xs.first().value, eps)
        assertEquals(reframePosition(centers[12], 0.5f, landscape, portrait).first, xs.last().value, eps)
    }

    @Test
    fun aSubjectOnTheRightMovesTheSourceLeft() {
        val framing = SmartReframeEngine.framingFor(clip(), result(listOf(0.65f, 0.7f, 0.75f)), portrait)!!
        assertTrue(framing.positionX < 0f)
        assertTrue(framing.keyframes.all { it.value < 0f })
    }

    @Test
    fun aPortraitReframeOfALandscapeShotNeverPansVertically() {
        val framing = SmartReframeEngine.framingFor(clip(), result(listOf(0.3f, 0.5f, 0.7f)), portrait)!!
        assertTrue(framing.keyframes.none { it.property == KeyframeProperty.POSITION_Y })
        assertEquals(0f, framing.positionY, eps)
    }

    @Test
    fun aStillSubjectNeedsNoKeyframes() {
        val framing = SmartReframeEngine.framingFor(clip(), result(List(10) { 0.6f }), portrait)!!
        assertTrue(framing.keyframes.isEmpty())
        assertEquals(reframePosition(0.6f, 0.5f, landscape, portrait).first, framing.positionX, eps)
    }

    @Test
    fun aHoldInTheMiddleOfAPanKeepsOnlyItsEnds() {
        val centers = listOf(0.3f, 0.5f, 0.5f, 0.5f, 0.5f, 0.7f)
        val xs = SmartReframeEngine.framingFor(clip(), result(centers), portrait)!!.keyframes
        assertEquals(listOf(0L, 500L, 2_000L, 2_500L), xs.map { it.timeOffsetMs })
    }

    @Test
    fun aReversedClipPlaysTheSamplesBackwards() {
        val centers = listOf(0.3f, 0.4f, 0.5f, 0.6f, 0.7f)
        val framing = SmartReframeEngine.framingFor(clip(0L, 2_000L, reversed = true), result(centers), portrait)!!
        assertEquals(reframePosition(0.7f, 0.5f, landscape, portrait).first, framing.positionX, eps)
        assertEquals(listOf(0L, 500L, 1_000L, 1_500L, 2_000L), framing.keyframes.map { it.timeOffsetMs })
    }

    @Test
    fun aTrimShorterThanTheSampleSpacingHoldsTheNearestSample() {
        val framing = SmartReframeEngine.framingFor(
            clip(2_100L, 2_300L), result((0..20).map { 0.2f + 0.03f * it }), portrait
        )!!
        assertTrue(framing.keyframes.isEmpty())
        assertEquals(reframePosition(0.2f + 0.03f * 4, 0.5f, landscape, portrait).first, framing.positionX, eps)
    }

    @Test
    fun windowsWithoutTimesAreRefused() {
        val unmatched = result(listOf(0.4f, 0.6f)).copy(sampleTimesMs = listOf(0L))
        assertNull(SmartReframeEngine.framingFor(clip(), unmatched, portrait))
    }
}
