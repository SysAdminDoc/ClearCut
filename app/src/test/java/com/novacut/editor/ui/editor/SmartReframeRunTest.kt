package com.novacut.editor.ui.editor

import android.net.FakeUri
import com.novacut.editor.engine.SmartReframeEngine
import com.novacut.editor.model.Clip
import com.novacut.editor.model.Track
import com.novacut.editor.model.TrackType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class SmartReframeRunTest {

    private fun clip(id: String) = Clip(
        id = id,
        sourceUri = FakeUri,
        sourceDurationMs = 5_000L,
        timelineStartMs = 0L,
        trimStartMs = 0L,
        trimEndMs = 5_000L,
    )

    private val tracks = listOf(
        Track(type = TrackType.VIDEO, index = 0, clips = listOf(clip("face"), clip("scenery"), clip("blank"))),
        Track(type = TrackType.VIDEO, index = 1, clips = listOf(clip("broll"), clip("sound-only"))),
        Track(type = TrackType.OVERLAY, index = 2, clips = listOf(clip("pip"))),
        Track(type = TrackType.AUDIO, index = 3, clips = listOf(clip("music"))),
    )
    private val hasPicture: (Clip) -> Boolean = { it.id != "sound-only" && it.id != "music" }

    @Test
    fun theWholeTimelineCoversEveryVideoClipWithAPictureButLeavesOverlaysAlone() {
        val ids = reframeTargets(tracks, selectedClipId = "scenery", ReframeScope.WHOLE_TIMELINE, hasPicture).map { it.id }
        assertEquals(listOf("face", "scenery", "blank", "broll"), ids)

        assertEquals(
            listOf("scenery"),
            reframeTargets(tracks, "scenery", ReframeScope.SELECTED_CLIP, hasPicture).map { it.id },
        )
        // Nothing selected keeps the old single-clip behavior: the first clip with a picture.
        assertEquals(listOf("face"), reframeTargets(tracks, null, ReframeScope.SELECTED_CLIP, hasPicture).map { it.id })
        assertEquals(emptyList<String>(), reframeTargets(tracks, "music", ReframeScope.SELECTED_CLIP, hasPicture).map { it.id })
    }

    @Test
    fun aPassCountsBusiestRegionFallbacksAndReportsProgressPerClip() = runBlocking {
        val framing = SmartReframeEngine.ReframeFraming(0.1f, 0f, emptyList())
        val targets = reframeTargets(tracks, null, ReframeScope.WHOLE_TIMELINE, hasPicture)
        val progress = mutableListOf<Pair<Int, Int>>()

        val pass = runReframePass(
            scope = ReframeScope.WHOLE_TIMELINE,
            targets = targets,
            faceTrackingReady = true,
            faceTrackingAllowed = true,
            trackFaces = { if (it.id == "face") framing else null },
            busiestRegion = { if (it.id == "blank") null else framing },
            onProgress = { done, total -> progress += done to total },
        )

        assertEquals(4, pass.targetCount)
        assertEquals(listOf("face", "scenery", "broll"), pass.reframed.map { it.clip.id })
        assertEquals(2, pass.busiestRegionCount)
        assertEquals(ReframeOutcome.FACES, pass.outcome)
        assertEquals(listOf(0 to 4, 1 to 4, 2 to 4, 3 to 4, 4 to 4), progress)
    }

    @Test
    fun aReadyModelThatFindsNoFaceSaysSoInsteadOfBlamingTheDownload() = runBlocking {
        val framing = SmartReframeEngine.ReframeFraming(0f, 0f, emptyList())
        fun pass(ready: Boolean, allowed: Boolean) = runBlocking {
            runReframePass(
                scope = ReframeScope.SELECTED_CLIP,
                targets = listOf(clip("scenery")),
                faceTrackingReady = ready,
                faceTrackingAllowed = allowed,
                trackFaces = { null },
                busiestRegion = { framing },
                onProgress = { _, _ -> },
            ).outcome
        }
        assertEquals(ReframeOutcome.NO_FACE_FOUND, pass(ready = true, allowed = true))
        assertEquals(ReframeOutcome.NO_FACE_MODEL, pass(ready = false, allowed = true))
        assertEquals(ReframeOutcome.NO_CONSENT, pass(ready = false, allowed = false))
    }
}
