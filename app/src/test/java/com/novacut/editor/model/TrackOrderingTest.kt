package com.novacut.editor.model

import android.net.TestUri
import android.net.Uri
import com.novacut.editor.engine.AutoSaveState
import com.novacut.editor.engine.CompositionPlanBuilder
import com.novacut.editor.engine.PreviewCompositionPlan
import com.novacut.editor.engine.ProjectDocumentApplicator
import com.novacut.editor.engine.ProjectDocumentReadResult
import com.novacut.editor.engine.TimelineExchangeEngine
import com.novacut.editor.ui.editor.orderedTimelineTracks
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class TrackOrderingTest {

    private val baseClip = clip("base-clip", "file:///media/base.mp4", groupId = "group-1", linkedClipId = "voice-clip")
        .copy(effects = listOf(Effect(type = EffectType.BRIGHTNESS, params = mapOf("value" to 0.2f))))
    private val text = Track(id = "text", type = TrackType.TEXT, index = 0)
    private val base = Track(id = "base", type = TrackType.VIDEO, index = 1, clips = listOf(baseClip), opacity = 0.7f)
    private val voice = Track(
        id = "voice", type = TrackType.AUDIO, index = 2,
        clips = listOf(clip("voice-clip", "file:///media/voice.m4a", groupId = "group-1", linkedClipId = "base-clip")),
    )
    private val logo = Track(id = "logo", type = TrackType.OVERLAY, index = 3, clips = listOf(clip("logo-clip", "file:///media/logo.png")))
    private val broll = Track(id = "broll", type = TrackType.VIDEO, index = 4, clips = listOf(clip("broll-clip", "file:///media/broll.mp4")))
    private val music = Track(id = "music", type = TrackType.AUDIO, index = 5, clips = listOf(clip("music-clip", "file:///media/music.m4a")))
    private val tracks = listOf(text, base, voice, logo, broll, music)

    @Test
    fun movingATrackTradesPlacesWithItsOwnKindAndLeavesEveryClipAlone() {
        // Picture tracks show the higher index on top, the layer that renders above; audio reads downward.
        assertEquals(listOf("text", "logo", "broll", "base", "voice", "music"), orderedTimelineTracks(tracks).map { it.id })

        val moved = moveTrackInTimeline(tracks, "base", TrackMoveDirection.UP)!!

        assertEquals(listOf("text", "logo", "base", "broll", "voice", "music"), timelineTrackOrder(moved).map { it.id })
        assertEquals(listOf("text", "broll", "voice", "logo", "base", "music"), moved.map { it.id })
        assertEquals(base.copy(index = 4), moved.single { it.id == "base" })
        assertEquals(broll.copy(index = 1), moved.single { it.id == "broll" })
        listOf(text, voice, logo, music).forEach { untouched -> assertSame(untouched, moved.single { it.id == untouched.id }) }

        // Only tracks of the same kind trade places, and the ends of a kind stop the move.
        assertNull(moveTrackInTimeline(moved, "base", TrackMoveDirection.UP))
        assertEquals(TrackMoveBlock.NO_NEIGHBOR, trackMoveBlock(moved, "voice", TrackMoveDirection.UP))
        assertEquals(listOf("text", "logo", "broll", "base", "music", "voice"),
            timelineTrackOrder(moveTrackInTimeline(moved, "voice", TrackMoveDirection.DOWN)!!.let {
                moveTrackInTimeline(it, "base", TrackMoveDirection.DOWN)!!
            }).map { it.id })

        // Tracks that share an index still move, and come out with distinct ones.
        val twins = listOf(base.copy(index = 1), broll.copy(index = 1))
        val separated = moveTrackInTimeline(twins, "base", TrackMoveDirection.UP)!!
        assertEquals(listOf("base", "broll"), timelineTrackOrder(separated).map { it.id })
        assertEquals(setOf(0, 1), separated.map { it.index }.toSet())
    }

    @Test
    fun aLockedTrackKeepsItsPlace() {
        val locked = tracks.map { if (it.id == "broll") it.copy(isLocked = true) else it }

        assertEquals(TrackMoveBlock.TRACK_LOCKED, trackMoveBlock(locked, "broll", TrackMoveDirection.DOWN))
        assertEquals(TrackMoveBlock.NEIGHBOR_LOCKED, trackMoveBlock(locked, "base", TrackMoveDirection.UP))
        assertNull(moveTrackInTimeline(locked, "broll", TrackMoveDirection.DOWN))
        assertNull(moveTrackInTimeline(locked, "base", TrackMoveDirection.UP))
        assertEquals(TrackMoveBlock.NONE, trackMoveBlock(locked, "voice", TrackMoveDirection.DOWN))
    }

    @Test
    fun previewAndExportLayerPictureTracksInTimelineOrder() {
        val moved = moveTrackInTimeline(tracks, "base", TrackMoveDirection.UP)!!
        val expectedTopFirst = timelineTrackOrder(moved)
            .filter { it.type == TrackType.VIDEO || it.type == TrackType.OVERLAY }
            .map { it.id }

        // The overlay stays on top even though a video track holds a higher index.
        assertEquals(listOf("logo", "base", "broll"), expectedTopFirst)
        assertEquals(expectedTopFirst, CompositionPlanBuilder.build(moved).visualTracks.map { it.id })
        assertEquals(expectedTopFirst, PreviewCompositionPlan.create(moved).visualTracks.map { it.id })
        assertEquals(listOf("logo", "broll", "base"), CompositionPlanBuilder.build(tracks).visualTracks.map { it.id })
    }

    @Test
    fun movedOrderSurvivesTheProjectDocumentAndOtioExport() {
        val moved = moveTrackInTimeline(tracks, "voice", TrackMoveDirection.DOWN)!!
        val state = AutoSaveState(projectId = "order", tracks = moved)
        fun List<Track>.layout() = map { track -> Triple(track.id, track.index, track.clips.map { it.id to it.timelineStartMs }) }

        // Autosave keeps list order, indexes and clips.
        assertEquals(moved.layout(), AutoSaveState.deserialize(state.serialize(), ::testUri).tracks.layout())

        // The project document is what an archive packs as project.json.
        val document = ProjectDocumentApplicator.capture(Project(id = "order"), state)
        val loaded = (ProjectDocumentApplicator.read(ProjectDocumentApplicator.encode(document)) as ProjectDocumentReadResult.Loaded)
            .document.state.tracks
        assertEquals(moved.map { it.id to it.index }, loaded.map { it.id to it.index })
        assertEquals(timelineTrackOrder(moved).map { it.id }, timelineTrackOrder(loaded).map { it.id })

        val engine = TimelineExchangeEngine(null)
        val otio = engine.exportToOtio(tracks = moved, projectName = "order")
        val children = JSONObject(otio).getJSONObject("tracks").getJSONArray("children")
        val written = (0 until children.length()).map {
            children.getJSONObject(it).getJSONObject("metadata").getString("clearcut_track_id")
        }
        assertEquals(listOf("base", "broll", "logo", "music", "voice"), written)

        val imported = engine.importFromOtio(otio, ::testUri)
        assertEquals(
            timelineTrackOrder(moved).filter { it.type != TrackType.TEXT }.map { it.id },
            timelineTrackOrder(imported.tracks).map { it.id },
        )
    }

    private fun clip(id: String, uri: String, groupId: String? = null, linkedClipId: String? = null) = Clip(
        id = id,
        sourceUri = testUri(uri),
        sourceDurationMs = 2_000L,
        timelineStartMs = 0L,
        trimStartMs = 0L,
        trimEndMs = 2_000L,
        groupId = groupId,
        linkedClipId = linkedClipId,
    )

    private fun testUri(raw: String): Uri =
        TestUri(raw = raw, schemeValue = raw.substringBefore(':'), segment = raw.substringAfterLast('/'))
}
