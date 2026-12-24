package com.novacut.editor.model

/**
 * Track order rules shared by the timeline, preview, export and interchange.
 *
 * The timeline is the stack. Tracks are grouped by kind from the top down (text, overlay,
 * adjustment, video, audio). Inside a picture kind the track with the higher persisted
 * [Track.index] sits higher and renders above the ones below it, so the lane you see on top is
 * the layer on top. Audio reads downward like A1, A2, so audio keeps ascending index.
 *
 * A track moves only among tracks of its own kind, by trading places (index and list position)
 * with its neighbour. Clips never change: their times, links, groups, locks and effects stay
 * as they were, since links and groups point at clip ids, not track positions. A locked track
 * keeps its place: it can't move, and no other track can trade places with it.
 */
enum class TrackMoveDirection { UP, DOWN }

enum class TrackMoveBlock { NONE, NO_NEIGHBOR, TRACK_LOCKED, NEIGHBOR_LOCKED }

private fun trackKindRank(type: TrackType): Int = when (type) {
    TrackType.TEXT -> 0
    TrackType.OVERLAY -> 1
    TrackType.ADJUSTMENT -> 2
    TrackType.VIDEO -> 3
    TrackType.AUDIO -> 4
}

/** Tracks from the top of the timeline down. Picture tracks earlier in this list render above later ones. */
fun timelineTrackOrder(tracks: List<Track>): List<Track> =
    tracks.sortedWith(
        compareBy<Track> { trackKindRank(it.type) }
            .thenBy { if (it.type == TrackType.AUDIO) it.index else -it.index }
    )

private fun trackMoveNeighbor(tracks: List<Track>, trackId: String, direction: TrackMoveDirection): Track? {
    val ordered = timelineTrackOrder(tracks)
    val position = ordered.indexOfFirst { it.id == trackId }
    if (position < 0) return null
    val neighbor = ordered.getOrNull(if (direction == TrackMoveDirection.UP) position - 1 else position + 1)
    return neighbor?.takeIf { it.type == ordered[position].type }
}

fun trackMoveBlock(tracks: List<Track>, trackId: String, direction: TrackMoveDirection): TrackMoveBlock {
    val track = tracks.firstOrNull { it.id == trackId } ?: return TrackMoveBlock.NO_NEIGHBOR
    val neighbor = trackMoveNeighbor(tracks, trackId, direction) ?: return TrackMoveBlock.NO_NEIGHBOR
    return when {
        track.isLocked -> TrackMoveBlock.TRACK_LOCKED
        neighbor.isLocked -> TrackMoveBlock.NEIGHBOR_LOCKED
        else -> TrackMoveBlock.NONE
    }
}

/** Gives tracks that share an index distinct ones, keeping their current order. */
private fun withDistinctTrackIndexes(tracks: List<Track>): List<Track> {
    if (tracks.map { it.index }.toSet().size == tracks.size) return tracks
    val rankByPosition = tracks.indices
        .sortedWith(compareBy<Int> { tracks[it].index }.thenBy { it })
        .withIndex()
        .associate { (rank, position) -> position to rank }
    return tracks.mapIndexed { position, track -> track.copy(index = rankByPosition.getValue(position)) }
}

/** Moves one track a step up or down among its own kind, or returns null when [trackMoveBlock] says no. */
fun moveTrackInTimeline(tracks: List<Track>, trackId: String, direction: TrackMoveDirection): List<Track>? {
    val normalized = withDistinctTrackIndexes(tracks)
    if (trackMoveBlock(normalized, trackId, direction) != TrackMoveBlock.NONE) return null
    val trackPosition = normalized.indexOfFirst { it.id == trackId }
    val neighbor = trackMoveNeighbor(normalized, trackId, direction) ?: return null
    val neighborPosition = normalized.indexOfFirst { it.id == neighbor.id }
    val track = normalized[trackPosition]
    return normalized.toMutableList().apply {
        this[trackPosition] = neighbor.copy(index = track.index)
        this[neighborPosition] = track.copy(index = neighbor.index)
    }
}
