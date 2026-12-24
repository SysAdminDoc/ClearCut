package com.novacut.editor.ui.editor

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Furthest the timeline may scroll: the project end plus a lead-out tail, so some of the
 * project always stays in view. A [visibleDurationMs] of zero or less means the width isn't
 * known yet, and then the whole project is allowed.
 */
internal fun timelineMaxScrollOffsetMs(totalDurationMs: Long, visibleDurationMs: Long): Long {
    val total = totalDurationMs.coerceAtLeast(0L)
    if (total == 0L) return 0L
    if (visibleDurationMs <= 0L) return total
    val leadOutPaddingMs = (visibleDurationMs / 4L).coerceIn(750L, 6_000L)
    val minVisibleContentMs = (visibleDurationMs - leadOutPaddingMs)
        .coerceAtLeast((visibleDurationMs / 2L).coerceAtLeast(1L))
    return (total - minVisibleContentMs).coerceAtLeast(0L)
}

internal data class TimelineEdgeScrollStep(val scrollDeltaMs: Long, val carryMs: Float)

/**
 * Scrolls the timeline while a clip or a trim handle is held near either edge of it.
 *
 * Inside the [EDGE_ZONE_DP] zone the speed grows with how deep the finger is, up to
 * [MAX_SPEED_ZONES_PER_SECOND] zone widths a second at the edge and past it. It only runs
 * toward the side the finger has moved, so grabbing something that already sits near an edge
 * doesn't set it off. Each step is whole project frames, the part of a frame left over is
 * carried to the next tick, and scrolling stops at zero and at [timelineMaxScrollOffsetMs].
 */
internal object TimelineEdgeScrollPolicy {
    const val EDGE_ZONE_DP = 48f
    const val MAX_SPEED_ZONES_PER_SECOND = 20f

    fun step(
        pointerXPx: Float,
        dragDeltaPx: Float,
        viewportWidthPx: Float,
        edgeZonePx: Float,
        pixelsPerMs: Float,
        frameDurationMs: Long,
        elapsedMs: Float,
        scrollOffsetMs: Long,
        maxScrollOffsetMs: Long,
        carryMs: Float = 0f,
    ): TimelineEdgeScrollStep {
        val idle = TimelineEdgeScrollStep(0L, 0f)
        if (viewportWidthPx <= 0f || edgeZonePx <= 0f || pixelsPerMs <= 0.001f) return idle
        if (!pointerXPx.isFinite() || !elapsedMs.isFinite() || elapsedMs <= 0f) return idle
        val zonePx = edgeZonePx.coerceAtMost(viewportWidthPx / 2f)
        val depth = when {
            dragDeltaPx < 0f && pointerXPx < zonePx -> (pointerXPx - zonePx) / zonePx
            dragDeltaPx > 0f && pointerXPx > viewportWidthPx - zonePx ->
                (pointerXPx - (viewportWidthPx - zonePx)) / zonePx
            else -> return idle
        }.coerceIn(-1f, 1f)
        val wantedMs = carryMs + depth * zonePx * MAX_SPEED_ZONES_PER_SECOND * (elapsedMs / 1_000f) / pixelsPerMs
        val frameMs = frameDurationMs.coerceAtLeast(1L)
        val requestedMs = (wantedMs / frameMs).toLong() * frameMs
        val targetMs = (scrollOffsetMs + requestedMs).coerceIn(0L, maxScrollOffsetMs.coerceAtLeast(0L))
        val reachedEnd = targetMs != scrollOffsetMs + requestedMs
        return TimelineEdgeScrollStep(targetMs - scrollOffsetMs, if (reachedEnd) 0f else wantedMs - requestedMs)
    }
}

/**
 * Runs [TimelineEdgeScrollPolicy] for the clip drag in progress. The timeline refreshes the
 * layout fields on every composition; a drag calls [begin], keeps [dragDeltaPx] current and
 * adds [followPx] to its own delta so the dragged clip or edge moves with the scroll.
 */
internal class TimelineEdgeScroll(private val scope: CoroutineScope) {
    var viewportWidthPx = 0f
    var pixelsPerMs = 0f
    var frameDurationMs = 1L
    var scrollOffsetMs = 0L
    var maxScrollOffsetMs = 0L
    var edgeZonePx = 0f
    var onScroll: (Long) -> Unit = {}

    /** How far the finger has moved since the drag began. */
    var dragDeltaPx = 0f

    /** True while a drag that can scroll is held, so the timeline keeps the dragged clip composed off screen. */
    var isDragging by mutableStateOf(false)
        private set
    private var startPointerXPx = 0f
    private var startScrollOffsetMs = 0L
    private var job: Job? = null

    /** Screen pixels the timeline has scrolled under the current drag. */
    fun followPx(): Float = if (job == null) 0f else (scrollOffsetMs - startScrollOffsetMs) * pixelsPerMs

    /** Starts a drag whose finger is at [pointerXPx] across the timeline. [onFollow] re-applies the drag after a scroll. */
    fun begin(pointerXPx: Float, onFollow: () -> Unit) {
        job?.cancel()
        startPointerXPx = pointerXPx
        startScrollOffsetMs = scrollOffsetMs
        dragDeltaPx = 0f
        isDragging = true
        job = scope.launch {
            var lastFrameNanos = 0L
            var followedScrollMs = scrollOffsetMs
            var carryMs = 0f
            while (isActive) {
                val frameNanos = withFrameNanos { it }
                val step = TimelineEdgeScrollPolicy.step(
                    pointerXPx = startPointerXPx + dragDeltaPx,
                    dragDeltaPx = dragDeltaPx,
                    viewportWidthPx = viewportWidthPx,
                    edgeZonePx = edgeZonePx,
                    pixelsPerMs = pixelsPerMs,
                    frameDurationMs = frameDurationMs,
                    elapsedMs = if (lastFrameNanos == 0L) 0f else (frameNanos - lastFrameNanos) / 1_000_000f,
                    scrollOffsetMs = scrollOffsetMs,
                    maxScrollOffsetMs = maxScrollOffsetMs,
                    carryMs = carryMs,
                )
                lastFrameNanos = frameNanos
                carryMs = step.carryMs
                if (step.scrollDeltaMs != 0L) {
                    // Count the scroll now so the clip moves in the same frame as the timeline.
                    scrollOffsetMs += step.scrollDeltaMs
                    onScroll(scrollOffsetMs)
                }
                if (scrollOffsetMs != followedScrollMs) {
                    followedScrollMs = scrollOffsetMs
                    onFollow()
                }
            }
        }
    }

    fun end() {
        job?.cancel()
        job = null
        isDragging = false
    }
}

@Composable
internal fun rememberTimelineEdgeScroll(
    viewportWidthPx: Float,
    pixelsPerMs: Float,
    frameDurationMs: Long,
    scrollOffsetMs: Long,
    totalDurationMs: Long,
    onScroll: (Long) -> Unit,
): TimelineEdgeScroll {
    val scope = rememberCoroutineScope()
    val edgeZonePx = with(LocalDensity.current) { TimelineEdgeScrollPolicy.EDGE_ZONE_DP.dp.toPx() }
    return remember(scope) { TimelineEdgeScroll(scope) }.apply {
        this.viewportWidthPx = viewportWidthPx
        this.pixelsPerMs = pixelsPerMs
        this.frameDurationMs = frameDurationMs
        this.scrollOffsetMs = scrollOffsetMs
        this.edgeZonePx = edgeZonePx
        this.onScroll = onScroll
        maxScrollOffsetMs = timelineMaxScrollOffsetMs(
            totalDurationMs,
            if (pixelsPerMs > 0.001f) (viewportWidthPx / pixelsPerMs).toLong() else 0L,
        )
    }
}
