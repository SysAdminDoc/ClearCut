package com.novacut.editor.engine

import android.net.FakeUri
import com.novacut.editor.model.Clip
import com.novacut.editor.model.ClipLabel
import com.novacut.editor.model.TimelineMarker
import com.novacut.editor.model.Track
import com.novacut.editor.model.TrackType
import org.junit.Assert.assertEquals
import org.junit.Test

class SequenceIndexTest {

    private fun clip(id: String, startMs: Long, trimStart: Long, trimEnd: Long, name: String? = null, label: ClipLabel = ClipLabel.NONE) =
        Clip(
            id = id,
            sourceUri = FakeUri,
            sourceDurationMs = 60_000L,
            timelineStartMs = startMs,
            trimStartMs = trimStart,
            trimEndMs = trimEnd,
            name = name,
            clipLabel = label,
        )

    private val interview = clip("a", startMs = 0L, trimStart = 2_000L, trimEnd = 6_000L, name = "Interview", label = ClipLabel.RED)
    private val broll = clip("b", startMs = 4_000L, trimStart = 0L, trimEnd = 3_000L)
    private val music = clip("m", startMs = 1_000L, trimStart = 10_000L, trimEnd = 20_000L)
    private val tracks = listOf(
        Track(id = "v1", type = TrackType.VIDEO, index = 0, clips = listOf(interview)),
        Track(id = "v2", type = TrackType.VIDEO, index = 1, clips = listOf(broll)),
        Track(id = "a1", type = TrackType.AUDIO, index = 2, clips = listOf(music), timelineOffsetMs = 500L),
    )
    private val markers = listOf(TimelineMarker(id = "k", timeMs = 4_500L, label = "Chorus", notes = "swap the take"))
    private val media = mapOf("a" to "INT_001.mp4", "b" to "BROLL.mov", "m" to "song.wav")

    private fun index() = buildSequenceIndex(tracks, markers, offlineClipIds = setOf("b")) { media[it.id] }

    @Test
    fun rowsCarryTimelineAndSourceRangesInTimelineOrderWithPerTypeTrackNumbers() {
        val rows = index()

        assertEquals(listOf("a", "m", "b", "k"), rows.map { it.id })
        val musicRow = rows[1]
        assertEquals(1_500L to 11_500L, musicRow.timelineInMs to musicRow.timelineOutMs)
        assertEquals(10_000L to 20_000L, musicRow.sourceInMs to musicRow.sourceOutMs)
        assertEquals(10_000L, musicRow.durationMs)
        assertEquals(1, musicRow.trackNumber)
        assertEquals(2, rows[2].trackNumber)
        assertEquals("Interview", rows[0].title)
        assertEquals("BROLL.mov", rows[2].title)
        assertEquals(SequenceIndexKind.MARKER, rows[3].kind)
    }

    @Test
    fun filtersMatchMediaNamesMarkerNotesTrackLabelAndOfflineState() {
        val rows = index()

        assertEquals(listOf("a"), rows.filteredBy(SequenceIndexFilter(query = "int_0")).map { it.id })
        assertEquals(listOf("k"), rows.filteredBy(SequenceIndexFilter(query = "SWAP")).map { it.id })
        assertEquals(listOf("b"), rows.filteredBy(SequenceIndexFilter(offlineOnly = true)).map { it.id })
        assertEquals(listOf("a"), rows.filteredBy(SequenceIndexFilter(label = ClipLabel.RED)).map { it.id })
        assertEquals(listOf("m"), rows.filteredBy(SequenceIndexFilter(trackId = "a1")).map { it.id })
        assertEquals(listOf("k"), rows.filteredBy(SequenceIndexFilter(markersOnly = true)).map { it.id })
        assertEquals(emptyList<String>(), rows.filteredBy(SequenceIndexFilter(proxyOnly = true)).map { it.id })
    }
}
