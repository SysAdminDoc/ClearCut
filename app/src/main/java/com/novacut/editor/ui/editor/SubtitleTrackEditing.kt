package com.novacut.editor.ui.editor

import com.novacut.editor.engine.captionTrackIds
import com.novacut.editor.engine.normalizeSubtitleTracks
import com.novacut.editor.engine.resolveSubtitleTrack
import com.novacut.editor.model.DEFAULT_SUBTITLE_TRACK_ID
import com.novacut.editor.model.SubtitleTrack
import com.novacut.editor.model.Track

internal val DEFAULT_SUBTITLE_TRACKS = listOf(SubtitleTrack(id = DEFAULT_SUBTITLE_TRACK_ID, name = "", isDefault = true))

/**
 * These subtitle tracks, made well formed against the captions on [tracks], with the
 * active track kept when it still exists and moved to the default track otherwise.
 */
internal fun EditorCaptionState.withSubtitleTracks(
    subtitleTracks: List<SubtitleTrack>,
    tracks: List<Track>,
): EditorCaptionState {
    val normalized = normalizeSubtitleTracks(subtitleTracks, tracks.captionTrackIds())
    val active = normalized.resolveSubtitleTrack(activeSubtitleTrackId)?.id ?: DEFAULT_SUBTITLE_TRACK_ID
    return copy(subtitleTracks = normalized, activeSubtitleTrackId = active)
}
