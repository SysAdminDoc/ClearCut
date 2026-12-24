package com.novacut.editor.ui.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelineEdgeScrollPolicyTest {

    private val frameMs = 33L

    private fun step(
        x: Float,
        dragDelta: Float,
        scroll: Long = 10_000L,
        max: Long = 60_000L,
        pixelsPerMs: Float = 0.15f,
        carry: Float = 0f,
        elapsedMs: Float = 16f,
    ) = TimelineEdgeScrollPolicy.step(
        pointerXPx = x,
        dragDeltaPx = dragDelta,
        viewportWidthPx = 1_000f,
        edgeZonePx = 100f,
        pixelsPerMs = pixelsPerMs,
        frameDurationMs = frameMs,
        elapsedMs = elapsedMs,
        scrollOffsetMs = scroll,
        maxScrollOffsetMs = max,
        carryMs = carry,
    )

    @Test
    fun scrollsTowardTheEdgeTheFingerMovedToAndFasterDeeperIn() {
        assertEquals(0L, step(x = 500f, dragDelta = 400f).scrollDeltaMs)
        // Grabbing something already near the edge, or pulling back from it, doesn't scroll.
        assertEquals(0L, step(x = 950f, dragDelta = -50f).scrollDeltaMs)
        assertEquals(0L, step(x = 950f, dragDelta = 0f).scrollDeltaMs)
        // The first frame of a drag has no elapsed time to scale by.
        assertEquals(0L, step(x = 990f, dragDelta = 300f, elapsedMs = 0f).scrollDeltaMs)

        val shallow = step(x = 920f, dragDelta = 300f).scrollDeltaMs
        val deep = step(x = 990f, dragDelta = 300f).scrollDeltaMs
        assertEquals(33L, shallow)
        assertEquals(165L, deep)
        assertEquals(198L, step(x = 1_000f, dragDelta = 300f).scrollDeltaMs)
        assertEquals(198L, step(x = 1_400f, dragDelta = 300f).scrollDeltaMs)
        assertEquals(-165L, step(x = 10f, dragDelta = -300f).scrollDeltaMs)
    }

    @Test
    fun stepsAreWholeFramesAndStopAtTheTimelineEnds() {
        // Zoomed far in, one tick is less than a frame: it carries over until a whole frame is due.
        val slow = step(x = 920f, dragDelta = 300f, pixelsPerMs = 15f)
        assertEquals(0L, slow.scrollDeltaMs)
        assertTrue(slow.carryMs > 0f)
        val due = step(x = 920f, dragDelta = 300f, pixelsPerMs = 15f, carry = 32.8f)
        assertEquals(frameMs, due.scrollDeltaMs)
        assertTrue(due.carryMs in 0f..1f)

        assertEquals(0L, step(x = 10f, dragDelta = -300f, scroll = 0L).scrollDeltaMs)
        val nearEnd = step(x = 990f, dragDelta = 300f, scroll = 59_990L)
        assertEquals(10L, nearEnd.scrollDeltaMs)
        assertEquals(0f, nearEnd.carryMs)
        assertEquals(0L, step(x = 990f, dragDelta = 300f, scroll = 60_000L).scrollDeltaMs)
    }

    @Test
    fun maxScrollKeepsTheLeadOutTail() {
        assertEquals(52_500L, timelineMaxScrollOffsetMs(totalDurationMs = 60_000L, visibleDurationMs = 10_000L))
        assertEquals(3_750L, timelineMaxScrollOffsetMs(totalDurationMs = 5_000L, visibleDurationMs = 2_000L))
        assertEquals(0L, timelineMaxScrollOffsetMs(totalDurationMs = 0L, visibleDurationMs = 2_000L))
        assertEquals(60_000L, timelineMaxScrollOffsetMs(totalDurationMs = 60_000L, visibleDurationMs = 0L))
    }
}
