package com.novacut.editor.engine

import com.novacut.editor.model.Clip
import com.novacut.editor.model.ClipLabel
import com.novacut.editor.model.TimelineMarker
import com.novacut.editor.model.Track
import com.novacut.editor.model.TrackType
import com.novacut.editor.model.effectiveTimelineEndMs
import com.novacut.editor.model.effectiveTimelineStartMs

/**
 * A read-only table of everything placed in the sequence (top-level clips and markers),
 * derived from the project document on every read. Nothing here is persisted, so the
 * index can never drift from the timeline it describes.
 */
enum class SequenceIndexKind { CLIP, MARKER }

data class SequenceIndexRow(
    val kind: SequenceIndexKind,
    val id: String,
    val trackId: String?,
    val trackType: TrackType?,
    /** 1-based position among tracks of the same type, ordered by track index. */
    val trackNumber: Int?,
    val title: String,
    val mediaName: String?,
    val label: ClipLabel,
    val notes: String,
    val timelineInMs: Long,
    val timelineOutMs: Long,
    val sourceInMs: Long?,
    val sourceOutMs: Long?,
    val hasProxy: Boolean,
    val isOffline: Boolean,
) {
    val durationMs: Long get() = (timelineOutMs - timelineInMs).coerceAtLeast(0L)
}

data class SequenceIndexFilter(
    val query: String = "",
    val trackId: String? = null,
    val label: ClipLabel? = null,
    val offlineOnly: Boolean = false,
    val proxyOnly: Boolean = false,
    val markersOnly: Boolean = false,
) {
    val isEmpty: Boolean
        get() = query.isBlank() && trackId == null && label == null &&
            !offlineOnly && !proxyOnly && !markersOnly
}

/**
 * Builds the index rows sorted by timeline position. [mediaName] names a clip's source
 * file; it is a parameter so callers decide how a URI becomes a name.
 */
fun buildSequenceIndex(
    tracks: List<Track>,
    markers: List<TimelineMarker>,
    offlineClipIds: Set<String>,
    mediaName: (Clip) -> String?,
): List<SequenceIndexRow> {
    val numberByTrackId = HashMap<String, Int>()
    tracks.groupBy { it.type }.values.forEach { sameType ->
        sameType.sortedBy { it.index }.forEachIndexed { position, track ->
            numberByTrackId[track.id] = position + 1
        }
    }
    val clipRows = tracks.flatMap { track ->
        track.clips.map { clip ->
            val media = mediaName(clip)?.takeIf { it.isNotBlank() }
            SequenceIndexRow(
                kind = SequenceIndexKind.CLIP,
                id = clip.id,
                trackId = track.id,
                trackType = track.type,
                trackNumber = numberByTrackId[track.id],
                title = clip.name?.takeIf { it.isNotBlank() } ?: media ?: clip.id.take(8),
                mediaName = media,
                label = clip.clipLabel,
                notes = "",
                timelineInMs = track.effectiveTimelineStartMs(clip),
                timelineOutMs = track.effectiveTimelineEndMs(clip),
                sourceInMs = clip.trimStartMs,
                sourceOutMs = clip.trimEndMs,
                hasProxy = clip.proxyUri != null,
                isOffline = clip.id in offlineClipIds,
            )
        }
    }
    val markerRows = markers.map { marker ->
        SequenceIndexRow(
            kind = SequenceIndexKind.MARKER,
            id = marker.id,
            trackId = null,
            trackType = null,
            trackNumber = null,
            title = marker.label,
            mediaName = null,
            label = ClipLabel.NONE,
            notes = marker.notes,
            timelineInMs = marker.timeMs,
            timelineOutMs = marker.timeMs,
            sourceInMs = null,
            sourceOutMs = null,
            hasProxy = false,
            isOffline = false,
        )
    }
    return (clipRows + markerRows).sortedWith(
        compareBy<SequenceIndexRow> { it.timelineInMs }
            .thenBy { it.kind }
            .thenBy { it.trackType?.ordinal ?: Int.MAX_VALUE }
            .thenBy { it.trackNumber ?: Int.MAX_VALUE }
    )
}

/**
 * Applies [filter]. The text query matches clip names, media names, marker labels and
 * marker notes, ignoring case. Track, label, proxy and offline filters only keep clips,
 * since a marker has none of those.
 */
fun List<SequenceIndexRow>.filteredBy(filter: SequenceIndexFilter): List<SequenceIndexRow> {
    val query = filter.query.trim()
    val clipOnly = filter.trackId != null || filter.label != null ||
        filter.offlineOnly || filter.proxyOnly
    return filter { row ->
        val matchesKind = when {
            filter.markersOnly -> row.kind == SequenceIndexKind.MARKER
            clipOnly -> row.kind == SequenceIndexKind.CLIP
            else -> true
        }
        matchesKind &&
            (filter.trackId == null || row.trackId == filter.trackId) &&
            (filter.label == null || row.label == filter.label) &&
            (!filter.offlineOnly || row.isOffline) &&
            (!filter.proxyOnly || row.hasProxy) &&
            (query.isEmpty() || row.matchesText(query))
    }
}

private fun SequenceIndexRow.matchesText(query: String): Boolean =
    title.contains(query, ignoreCase = true) ||
        mediaName?.contains(query, ignoreCase = true) == true ||
        notes.contains(query, ignoreCase = true)
