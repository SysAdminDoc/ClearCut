package com.novacut.editor.ui.editor

import android.content.res.Resources
import com.novacut.editor.R
import com.novacut.editor.engine.SmartReframeEngine
import com.novacut.editor.model.Clip
import com.novacut.editor.model.Track
import com.novacut.editor.model.TrackType

/** Which clips one Smart Reframe pass covers. */
enum class ReframeScope { SELECTED_CLIP, WHOLE_TIMELINE }

/**
 * The clips a pass reframes: the selected clip (or, with nothing selected, the first clip
 * with a picture), or every clip with a picture on the main video tracks. Overlay tracks
 * keep their picture-in-picture layout.
 */
internal fun reframeTargets(
    tracks: List<Track>,
    selectedClipId: String?,
    scope: ReframeScope,
    hasVisual: (Clip) -> Boolean,
): List<Clip> = when (scope) {
    ReframeScope.SELECTED_CLIP -> {
        val clips = tracks.flatMap { it.clips }
        val pick = clips.firstOrNull { it.id == selectedClipId }?.takeIf(hasVisual)
            ?: if (selectedClipId == null) clips.firstOrNull(hasVisual) else null
        listOfNotNull(pick)
    }
    ReframeScope.WHOLE_TIMELINE ->
        tracks.filter { it.type == TrackType.VIDEO }.flatMap { it.clips }.filter(hasVisual)
}

internal data class ReframedClip(
    val clip: Clip,
    val framing: SmartReframeEngine.ReframeFraming,
    val followedFaces: Boolean,
)

internal data class ReframePass(
    val scope: ReframeScope,
    val targetCount: Int,
    val reframed: List<ReframedClip>,
    val outcome: ReframeOutcome,
) {
    /** Clips face tracking ran on but found no face in, cropped around the busiest region instead. */
    val busiestRegionCount: Int get() = reframed.count { !it.followedFaces }
}

/**
 * Frames every target, one at a time, without touching the timeline, so a cancel part way
 * through leaves nothing half done and the caller applies the whole pass as one undo step.
 */
internal suspend fun runReframePass(
    scope: ReframeScope,
    targets: List<Clip>,
    faceTrackingReady: Boolean,
    faceTrackingAllowed: Boolean,
    trackFaces: suspend (Clip) -> SmartReframeEngine.ReframeFraming?,
    busiestRegion: suspend (Clip) -> SmartReframeEngine.ReframeFraming?,
    onProgress: (done: Int, total: Int) -> Unit,
): ReframePass {
    val reframed = ArrayList<ReframedClip>(targets.size)
    onProgress(0, targets.size)
    targets.forEachIndexed { index, clip ->
        val faces = if (faceTrackingReady) trackFaces(clip) else null
        val framing = faces ?: busiestRegion(clip)
        if (framing != null) reframed += ReframedClip(clip, framing, followedFaces = faces != null)
        onProgress(index + 1, targets.size)
    }
    val outcome = when {
        targets.isEmpty() -> ReframeOutcome.NO_CLIP
        !faceTrackingReady && !faceTrackingAllowed -> ReframeOutcome.NO_CONSENT
        !faceTrackingReady -> ReframeOutcome.NO_FACE_MODEL
        reframed.any { it.followedFaces } -> ReframeOutcome.FACES
        else -> ReframeOutcome.NO_FACE_FOUND
    }
    return ReframePass(scope, targets.size, reframed, outcome)
}

/** The message a finished pass shows: the outcome for one clip, counts for the timeline. */
internal fun reframePassMessage(pass: ReframePass, aspectLabel: String, resources: Resources): String {
    if (pass.scope == ReframeScope.SELECTED_CLIP || pass.targetCount == 0) {
        return resources.getString(pass.outcome.messageRes, aspectLabel)
    }
    val counts = resources.getQuantityString(
        R.plurals.vm_reframed_timeline, pass.targetCount, pass.reframed.size, pass.targetCount, aspectLabel
    )
    val detail = when (pass.outcome) {
        ReframeOutcome.NO_CONSENT -> resources.getString(R.string.vm_reframe_timeline_no_consent)
        ReframeOutcome.NO_FACE_MODEL -> resources.getString(R.string.vm_reframe_timeline_no_face_model)
        else -> pass.busiestRegionCount.takeIf { it > 0 }?.let {
            resources.getQuantityString(R.plurals.vm_reframed_timeline_busiest, it, it)
        }
    }
    return if (detail == null) counts else "$counts $detail"
}
