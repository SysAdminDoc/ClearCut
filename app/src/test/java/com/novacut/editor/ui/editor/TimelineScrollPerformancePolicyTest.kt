package com.novacut.editor.ui.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TimelineScrollPerformancePolicyTest {
    @Test
    fun thumbnailPreloadPaddingKeepsAUsefulMinimum() {
        assertEquals(2_000L, TimelineScrollPerformancePolicy.thumbnailPreloadPaddingMs(0L))
        assertEquals(2_000L, TimelineScrollPerformancePolicy.thumbnailPreloadPaddingMs(1_000L))
        assertEquals(5_000L, TimelineScrollPerformancePolicy.thumbnailPreloadPaddingMs(10_000L))
    }

    @Test
    fun expensiveContentOnlyRendersWhenItsClipIsVisible() {
        assertTrue(TimelineScrollPerformancePolicy.shouldRenderExpensiveContent(true))
        assertFalse(TimelineScrollPerformancePolicy.shouldRenderExpensiveContent(false))
    }

    @Test
    fun timelineGatesClipContentOnVisibilityAndDrawsOnlyTheFramesInView() {
        val source = locate("app/src/main/java/com/novacut/editor/ui/editor/Timeline.kt").readText()

        assertTrue(source.contains("onVisibilityChanged(minFractionVisible = 0f)"))
        assertTrue(source.contains("TimelineScrollPerformancePolicy.shouldRenderExpensiveContent"))
        // The strip draws the thumbnails inside the clip's on-screen slice and no others
        // (TimelineClipLayoutTest covers which ones).
        assertTrue(source.contains("drawTimelineThumbnails(thumbs, clipWindow.hiddenStartPx, clipWindow.hiddenEndPx)"))
    }

    @Test
    fun frameTimingBenchmarkStillExercisesTimelineScrubbing() {
        val source = locate(
            "baselineprofile/src/main/java/com/novacut/baselineprofile/StartupAndEditorMacrobenchmark.kt"
        ).readText()

        assertTrue(source.contains("FrameTimingMetric()"))
        assertTrue(source.contains("scrubTimelineViewport()"))
    }

    private fun locate(relativePath: String): File {
        return listOf(File(relativePath), File("../$relativePath"))
            .firstOrNull(File::exists)
            ?: error("$relativePath not found")
    }
}
