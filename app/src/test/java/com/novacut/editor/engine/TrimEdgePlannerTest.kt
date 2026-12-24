package com.novacut.editor.engine

import android.net.FakeUri
import com.novacut.editor.model.ExportConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrimEdgePlannerTest {
    // Sync frames every 2 seconds, like many phone recordings.
    private val keyframesUs = listOf(0L, 2_000_000L, 4_000_000L, 6_000_000L)
    private val previousSync: (Long) -> Long? = { t -> keyframesUs.lastOrNull { it <= t } }
    private val frameMs = 33L

    private fun eligibility(vararg ranges: StreamCopyMuxer.Range) = StreamCopyExportEngine.Eligibility(
        eligible = true,
        reason = "eligible",
        sourceUri = FakeUri,
        ranges = ranges.toList(),
    )

    @Test
    fun fastCopyShowsTheKeyframeEachRangeReallyStartsOn() {
        val plan = requireNotNull(
            TrimEdgePlanner.plan(
                TrimEdgePlanner.Path.FAST_COPY,
                eligibility(StreamCopyMuxer.Range(3_250L, 5_000L), StreamCopyMuxer.Range(6_500L, 7_000L)),
                frameMs,
                previousSync,
            )
        )

        assertEquals(TrimEdgePlanner.Cut(requestedMs = 3_250L, resolvedMs = 2_000L), plan.head)
        assertEquals(-1_250L, plan.head.deltaMs)
        // A copy runs to the trim's end, so the last cut is exact.
        assertEquals(TrimEdgePlanner.Cut(7_000L, 7_000L), plan.tail)
        assertEquals(1_250L, plan.earliestStartMs)
        assertEquals(1, plan.earlyJoinCount)
        assertTrue(plan.imprecise)

        // A trim that already sits on a keyframe copies exactly.
        val onKeyframe = requireNotNull(
            TrimEdgePlanner.plan(
                TrimEdgePlanner.Path.FAST_COPY,
                eligibility(StreamCopyMuxer.Range(4_000L, 5_000L)),
                frameMs,
                previousSync,
            )
        )
        assertFalse(onKeyframe.imprecise)
    }

    @Test
    fun turningFastTrimOffCutsExactlyWithoutTouchingTheTrim() {
        val config = ExportConfig()
        assertTrue(TrimEdgePlanner.fastCopyAllowed(config, 0, 0, resumeRequested = false))

        // The card's "Cut exactly" turns the switch off, which moves the export to an exact path.
        val exact = config.copy(allowStreamCopy = false)
        assertFalse(TrimEdgePlanner.fastCopyAllowed(exact, 0, 0, resumeRequested = false))
        val path = TrimEdgePlanner.path(fastCopyAllowed = false, smartTrimEligible = true)
        assertEquals(TrimEdgePlanner.Path.SMART_TRIM, path)

        var syncLookups = 0
        val plan = requireNotNull(
            TrimEdgePlanner.plan(path, eligibility(StreamCopyMuxer.Range(3_250L, 5_000L)), frameMs) {
                syncLookups++
                previousSync(it)
            }
        )
        assertEquals(TrimEdgePlanner.Cut(3_250L, 3_250L), plan.head)
        assertEquals(TrimEdgePlanner.Cut(5_000L, 5_000L), plan.tail)
        assertFalse(plan.imprecise)
        assertEquals(0, syncLookups)

        // Settings the copy can't honor take the render path, markers that become chapters included.
        assertFalse(TrimEdgePlanner.fastCopyAllowed(config.copy(scrubMetadata = true), 0, 0, false))
        assertFalse(TrimEdgePlanner.fastCopyAllowed(config, textOverlayCount = 1, imageOverlayCount = 0, resumeRequested = false))
        val withMarkers = config.copy(includeChapterMarkers = true)
        assertFalse(TrimEdgePlanner.fastCopyAllowed(withMarkers, 0, 0, false, pendingChapterMarkers = 2))
        assertTrue(TrimEdgePlanner.fastCopyAllowed(withMarkers, 0, 0, false, pendingChapterMarkers = 0))
        assertEquals(TrimEdgePlanner.Path.FULL_RENDER, TrimEdgePlanner.path(false, smartTrimEligible = false))
    }
}
