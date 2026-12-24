package com.novacut.editor.ui.editor

import android.net.TestUri
import com.novacut.editor.model.Clip
import com.novacut.editor.model.SourceColorMetadata
import com.novacut.editor.model.Track
import com.novacut.editor.model.TrackType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceColorBackfillTest {

    private fun uri(name: String) = TestUri("file:///media/$name", "file", name)

    private fun clip(id: String, source: String, metadata: SourceColorMetadata = SourceColorMetadata()) = Clip(
        id = id,
        sourceUri = uri(source),
        sourceDurationMs = 1_000L,
        timelineStartMs = 0L,
        trimEndMs = 1_000L,
        sourceColorMetadata = metadata,
    )

    @Test
    fun fillsOnlyUninspectedClipsWhoseSourceWasReadAndLeavesTheRest() {
        val checked = SourceColorMetadata(colorTransfer = "SDR", inspectedAtMs = 5L)
        val inner = clip("inner", "inner.mp4")
        val compound = clip("compound", "outer.mp4").copy(compoundClips = listOf(inner))
        val tracks = listOf(
            Track(
                type = TrackType.VIDEO,
                index = 0,
                clips = listOf(clip("old", "old.mp4"), clip("again", "old.mp4"), clip("done", "done.mp4", checked), compound),
            ),
        )

        assertEquals(listOf("file:///media/old.mp4", "file:///media/outer.mp4", "file:///media/inner.mp4"),
            uninspectedColorSources(tracks).keys.toList())

        val hlg = SourceColorMetadata(colorTransfer = "HLG", inspectedAtMs = 9L)
        val filled = withBackfilledColor(tracks, mapOf("file:///media/old.mp4" to hlg, "file:///media/done.mp4" to hlg))
            .single().clips.associateBy { it.id }

        assertEquals(hlg, filled.getValue("old").sourceColorMetadata)
        assertEquals(hlg, filled.getValue("again").sourceColorMetadata)
        assertEquals("an inspected clip keeps what it had", checked, filled.getValue("done").sourceColorMetadata)
        assertFalse("unread media stays uninspected", filled.getValue("compound").compoundClips.single().sourceColorMetadata.isInspected)
        assertTrue(uninspectedColorSources(listOf(tracks.single().copy(clips = filled.values.toList()))).keys
            .none { it.endsWith("old.mp4") })
    }
}
