package com.novacut.editor.ui.editor

import android.net.Uri
import com.novacut.editor.model.Clip
import com.novacut.editor.model.SourceColorMetadata
import com.novacut.editor.model.Track

/**
 * Clips imported before ClearCut read source color have no [SourceColorMetadata], so they
 * can't prove they match the project's color: stream copy and trim optimization render them
 * and Keep HDR calls them unchecked. A project open reads them once and saves the result.
 */

/** The source of every clip, compound children included, whose color was never inspected. */
internal fun uninspectedColorSources(tracks: List<Track>): Map<String, Uri> {
    val sources = LinkedHashMap<String, Uri>()
    fun visit(clip: Clip) {
        if (!clip.sourceColorMetadata.isInspected) sources.putIfAbsent(clip.sourceUri.toString(), clip.sourceUri)
        clip.compoundClips.forEach(::visit)
    }
    tracks.forEach { track -> track.clips.forEach(::visit) }
    return sources
}

/** [tracks] with each still uninspected clip whose source is in [inspected] filled in. */
internal fun withBackfilledColor(
    tracks: List<Track>,
    inspected: Map<String, SourceColorMetadata>,
): List<Track> {
    fun fill(clip: Clip): Clip {
        val metadata = inspected[clip.sourceUri.toString()]
            ?.takeIf { !clip.sourceColorMetadata.isInspected }
        return clip.copy(
            sourceColorMetadata = metadata ?: clip.sourceColorMetadata,
            compoundClips = clip.compoundClips.map(::fill),
        )
    }
    return tracks.map { track -> track.copy(clips = track.clips.map(::fill)) }
}
