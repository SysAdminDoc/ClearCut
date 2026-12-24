package com.novacut.editor.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReframePanLimitsTest {

    private val eps = 1e-4f

    @Test
    fun sameAspectHasNoPan() {
        val (x, y) = reframePanLimits(16f / 9f, 16f / 9f)
        assertEquals(0f, x, eps)
        assertEquals(0f, y, eps)
    }

    @Test
    fun landscapeToPortraitPansHorizontallyOnly() {
        // 16:9 -> 9:16 fills height; only horizontal headroom.
        val (x, y) = reframePanLimits(16f / 9f, 9f / 16f)
        assertTrue("horizontal pan headroom expected", x > 0.5f)
        assertEquals("no vertical pan when height is filled", 0f, y, eps)
    }

    @Test
    fun portraitToLandscapePansVerticallyOnly() {
        // 9:16 -> 16:9 fills width; only vertical headroom.
        val (x, y) = reframePanLimits(9f / 16f, 16f / 9f)
        assertEquals("no horizontal pan when width is filled", 0f, x, eps)
        assertTrue("vertical pan headroom expected", y > 0.5f)
    }

    @Test
    fun aSubjectRightOfCenterMovesTheSourceLeftInAPortraitReframe() {
        // Smart Crop used to move the source toward the subject, pushing it out of the crop.
        val (x, y) = reframePosition(0.7f, 0.5f, 16f / 9f, 9f / 16f)
        assertEquals(-0.4f, x, eps)
        assertEquals(0f, y, eps)
    }

    @Test
    fun aSubjectNearTheEdgeStopsWhereTheCropMeetsTheFrameEdge() {
        // 16:9 -> 9:16 shows 81/256 of the width, so the pan stops at 1 - 81/256.
        val maxPan = 1f - (9f / 16f) / (16f / 9f)
        val (left, _) = reframePosition(0f, 0.5f, 16f / 9f, 9f / 16f)
        val (right, _) = reframePosition(1f, 0.5f, 16f / 9f, 9f / 16f)
        assertEquals(maxPan, left, eps)
        assertEquals(-maxPan, right, eps)
    }

    @Test
    fun aSubjectLowInAPortraitSourceMovesTheSourceUpInALandscapeReframe() {
        val (x, y) = reframePosition(0.9f, 0.6f, 9f / 16f, 16f / 9f)
        assertEquals("width is filled, so no sideways pan", 0f, x, eps)
        assertEquals(-0.2f, y, eps)
    }

    @Test
    fun aClipTheSameShapeAsTheProjectHasNothingToCrop() {
        assertTrue(!reframeHasRoom(854f / 480f, 16f / 9f))
        assertTrue(!reframeHasRoom(0f, 9f / 16f))
        assertTrue(reframeHasRoom(16f / 9f, 9f / 16f))
        assertTrue(reframeHasRoom(4f / 3f, 16f / 9f))
    }

    @Test
    fun anUnknownSourceShapeLeavesTheClipCentered() {
        val (x, y) = reframePosition(0.8f, 0.2f, 0f, 9f / 16f)
        assertEquals(0f, x, eps)
        assertEquals(0f, y, eps)
    }

    @Test
    fun degenerateRatiosAreClampedToZero() {
        assertEquals(0f to 0f, reframePanLimits(0f, 1f))
        assertEquals(0f to 0f, reframePanLimits(1f, -2f))
    }
}
