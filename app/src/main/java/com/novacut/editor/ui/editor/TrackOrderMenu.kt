package com.novacut.editor.ui.editor

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.novacut.editor.R
import com.novacut.editor.model.Track
import com.novacut.editor.model.TrackMoveBlock
import com.novacut.editor.model.TrackMoveDirection
import com.novacut.editor.model.trackMoveBlock

/** Why a move can't happen, as a message, or null when it can (or there's simply nowhere to go). */
@StringRes
internal fun trackMoveBlockedMessage(block: TrackMoveBlock, direction: TrackMoveDirection): Int? = when (block) {
    TrackMoveBlock.TRACK_LOCKED -> R.string.timeline_track_move_locked
    TrackMoveBlock.NEIGHBOR_LOCKED -> if (direction == TrackMoveDirection.UP) {
        R.string.timeline_track_move_above_locked
    } else {
        R.string.timeline_track_move_below_locked
    }
    TrackMoveBlock.NONE, TrackMoveBlock.NO_NEIGHBOR -> null
}

/**
 * Move up and Move down for the track options menu. A direction with no track of the same kind
 * is left out; one blocked by a lock shows disabled with the reason as its label.
 */
@Composable
internal fun TrackOrderMenuItems(
    tracks: List<Track>,
    track: Track,
    onMove: (TrackMoveDirection) -> Unit,
) {
    val blocks = TrackMoveDirection.entries.associateWith { trackMoveBlock(tracks, track.id, it) }
    if (blocks.values.any { it == TrackMoveBlock.TRACK_LOCKED }) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.timeline_track_move_locked)) },
            leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null) },
            enabled = false,
            onClick = {},
        )
        return
    }
    TrackMoveDirection.entries.forEach { direction ->
        val block = blocks.getValue(direction)
        if (block == TrackMoveBlock.NO_NEIGHBOR) return@forEach
        val label = trackMoveBlockedMessage(block, direction)
            ?: if (direction == TrackMoveDirection.UP) R.string.timeline_track_move_up else R.string.timeline_track_move_down
        DropdownMenuItem(
            text = { Text(stringResource(label)) },
            leadingIcon = {
                Icon(
                    if (direction == TrackMoveDirection.UP) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
                    contentDescription = null,
                )
            },
            enabled = block == TrackMoveBlock.NONE,
            onClick = { onMove(direction) },
        )
    }
}
