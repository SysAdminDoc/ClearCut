package com.novacut.editor.ui.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.novacut.editor.R
import com.novacut.editor.engine.SyncFrameDirection
import com.novacut.editor.ui.ClearCutTestTags
import com.novacut.editor.ui.theme.ClearCutAccents

/**
 * Moves the playhead to the selected clip's previous or next source sync frame, so a trim made at
 * the playhead lands where Fast Trim can copy it exactly.
 */
@Composable
internal fun SyncFrameJumpButtons(
    clipId: String,
    onJump: (String, SyncFrameDirection) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(
            onClick = { onJump(clipId, SyncFrameDirection.PREVIOUS) },
            modifier = Modifier.testTag(ClearCutTestTags.TIMELINE_TRIM_PREVIOUS_SYNC),
        ) {
            Icon(Icons.Default.SkipPrevious, contentDescription = null, tint = ClearCutAccents.Blue, modifier = Modifier.size(18.dp))
            Text(
                text = stringResource(R.string.media_diagnostics_previous_sync),
                style = MaterialTheme.typography.labelSmall,
                color = ClearCutAccents.Blue,
            )
        }
        TextButton(
            onClick = { onJump(clipId, SyncFrameDirection.NEXT) },
            modifier = Modifier.testTag(ClearCutTestTags.TIMELINE_TRIM_NEXT_SYNC),
        ) {
            Text(
                text = stringResource(R.string.media_diagnostics_next_sync),
                style = MaterialTheme.typography.labelSmall,
                color = ClearCutAccents.Blue,
            )
            Icon(Icons.Default.SkipNext, contentDescription = null, tint = ClearCutAccents.Blue, modifier = Modifier.size(18.dp))
        }
    }
}
