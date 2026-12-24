package com.novacut.editor.ui.editor

import android.net.FakeUri
import com.novacut.editor.model.Clip
import com.novacut.editor.model.Track
import com.novacut.editor.model.TrackType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScopeClipAtTest {

    private fun clip(id: String, startMs: Long, lengthMs: Long) = Clip(
        id = id,
        sourceUri = FakeUri,
        sourceDurationMs = lengthMs,
        timelineStartMs = startMs,
        trimEndMs = lengthMs,
    )

    private val tracks = listOf(
        Track(id = "v", type = TrackType.VIDEO, index = 0, clips = listOf(clip("a", 0L, 4_000L), clip("b", 4_000L, 4_000L))),
        Track(id = "o", type = TrackType.OVERLAY, index = 1, clips = listOf(clip("logo", 2_000L, 4_000L))),
    )

    @Test
    fun theScopesReadTheClipUnderThePlayheadNotASelectedClipElsewhere() {
        // "a" is selected but the playhead sits in "b".
        assertEquals("b", scopeClipAt(tracks, selectedClipId = "a", playheadMs = 5_000L)?.id)
        // A selected clip under the playhead wins over the main track.
        assertEquals("logo", scopeClipAt(tracks, selectedClipId = "logo", playheadMs = 5_000L)?.id)
        assertNull(scopeClipAt(tracks, selectedClipId = null, playheadMs = 9_000L))
    }
}
