package com.novacut.editor.ui.editor

import android.net.FakeUri
import com.novacut.editor.model.Clip
import com.novacut.editor.model.TimelineTimebase
import com.novacut.editor.model.Track
import com.novacut.editor.model.TrackType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TimelineRollEditTest {

    private val fps30 = TimelineTimebase(30)

    @Test
    fun rollMovesOnlyTheSharedCutOnWholeFramesWithinTheMedia() {
        // A plays source 1000..3000 at timeline 0..2000, B plays 3000..5000 at 2000..4000, then a
        // gap and C at 6000. Both sources are 10 s long.
        val tracks = listOf(
            Track(
                id = "v",
                type = TrackType.VIDEO,
                index = 0,
                clips = listOf(
                    clip("A", start = 0L, trimStart = 1_000L, trimEnd = 3_000L),
                    clip("B", start = 2_000L, trimStart = 3_000L, trimEnd = 5_000L),
                    clip("C", start = 6_000L, trimStart = 0L, trimEnd = 1_000L),
                ),
            ),
        )
        val pairs = rollPairsAt(tracks, "B", outgoingEdge = false)
        assertEquals(listOf(RollPair("A", "B")), pairs)
        assertEquals(pairs, rollPairsAt(tracks, "A", outgoingEdge = true))
        // B's end meets nothing, so that drag stays a trim.
        assertNull(rollPairsAt(tracks, "B", outgoingEdge = true))

        // 2510 ms is frame 75.3 at 30 fps, so the cut lands on frame 75 (2500 ms).
        val rolled = rollEditPoint(tracks, pairs!!, 2_510L, fps30).single().clips.associateBy { it.id }
        assertEquals(0L, rolled.getValue("A").timelineStartMs)
        assertEquals(3_500L, rolled.getValue("A").trimEndMs)
        assertEquals(2_500L, rolled.getValue("B").timelineStartMs)
        assertEquals(3_500L, rolled.getValue("B").trimStartMs)
        assertEquals(4_000L, rolled.getValue("B").timelineEndMs)
        assertEquals(6_000L, rolled.getValue("C").timelineStartMs)

        // Far left stops at A's 100 ms minimum (frame 3); far right at B's minimum, 3900 ms.
        val left = rollEditPoint(tracks, pairs, 0L, fps30).single().clips.associateBy { it.id }
        assertEquals(100L, left.getValue("A").timelineEndMs)
        assertEquals(100L, left.getValue("B").timelineStartMs)
        assertEquals(4_000L, left.getValue("B").timelineEndMs)
        val right = rollEditPoint(tracks, pairs, 10_000L, fps30).single().clips.associateBy { it.id }
        assertEquals(3_900L, right.getValue("A").timelineEndMs)
        assertEquals(4_000L, right.getValue("B").timelineEndMs)
        assertEquals(4_900L, right.getValue("B").trimStartMs)
    }

    @Test
    fun linkedAudioRollsWithItsVideoAndLockedOrOneSidedLinksStayTrims() {
        fun timeline(audioLocked: Boolean = false, linkB: Boolean = true) = listOf(
            Track(
                id = "v",
                type = TrackType.VIDEO,
                index = 0,
                clips = listOf(
                    clip("A", start = 0L, trimStart = 0L, trimEnd = 2_000L, linked = "a"),
                    clip("B", start = 2_000L, trimStart = 1_000L, trimEnd = 3_000L, linked = "b".takeIf { linkB }),
                ),
            ),
            Track(
                id = "au",
                type = TrackType.AUDIO,
                index = 1,
                isLocked = audioLocked,
                clips = listOf(
                    clip("a", start = 0L, trimStart = 0L, trimEnd = 2_000L, linked = "A"),
                    clip("b", start = 2_000L, trimStart = 1_000L, trimEnd = 3_000L, linked = "B".takeIf { linkB }),
                ),
            ),
        )
        val tracks = timeline()
        val pairs = rollPairsAt(tracks, "A", outgoingEdge = true)
        assertEquals(listOf(RollPair("A", "B"), RollPair("a", "b")), pairs)

        val rolled = rollEditPoint(tracks, pairs!!, 1_500L, fps30).flatMap { it.clips }.associateBy { it.id }
        listOf("A", "a").forEach { assertEquals(it, 1_500L, rolled.getValue(it).timelineEndMs) }
        listOf("B", "b").forEach {
            assertEquals(it, 1_500L, rolled.getValue(it).timelineStartMs)
            assertEquals(it, 4_000L, rolled.getValue(it).timelineEndMs)
            assertEquals(it, 500L, rolled.getValue(it).trimStartMs)
        }
        // B's media starts 1000 ms before its In point, so the cut can't move back past 1000.
        val clamped = rollEditPoint(tracks, pairs, 0L, fps30).flatMap { it.clips }.associateBy { it.id }
        listOf("B", "b").forEach { assertEquals(it, 1_000L, clamped.getValue(it).timelineStartMs) }
        assertNull(rollPairsAt(timeline(audioLocked = true), "A", outgoingEdge = true))
        assertNull(rollPairsAt(timeline(linkB = false), "A", outgoingEdge = true))
    }

    private fun clip(id: String, start: Long, trimStart: Long, trimEnd: Long, linked: String? = null) = Clip(
        id = id,
        sourceUri = FakeUri,
        sourceDurationMs = 10_000L,
        timelineStartMs = start,
        trimStartMs = trimStart,
        trimEndMs = trimEnd,
        linkedClipId = linked,
    )
}
