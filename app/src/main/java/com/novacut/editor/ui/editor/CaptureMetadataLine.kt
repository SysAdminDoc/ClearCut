package com.novacut.editor.ui.editor

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.novacut.editor.R
import com.novacut.editor.engine.CaptureMetadata
import com.novacut.editor.ui.theme.LocalClearCutColors
import java.text.DateFormat
import java.util.Date
import java.util.TimeZone

/** One quiet line of camera facts for a media bin row: reel, scene, take, timecode, camera, date, channels. */
@Composable
internal fun CaptureMetadataLine(capture: CaptureMetadata) {
    if (capture.isEmpty) return
    val shotDate = remember(capture.creationTimeEpochMs) {
        capture.creationTimeEpochMs?.let { epochMs ->
            // Capture times without a zone are stored as UTC, so UTC shows the camera's own date.
            DateFormat.getDateInstance(DateFormat.MEDIUM).apply { timeZone = TimeZone.getTimeZone("UTC") }
                .format(Date(epochMs))
        }
    }
    val parts = listOfNotNull(
        capture.reel?.let { stringResource(R.string.media_capture_reel, it) },
        capture.scene?.let { stringResource(R.string.media_capture_scene, it) },
        capture.take?.let { stringResource(R.string.media_capture_take, it) },
        capture.startTimecode?.let { stringResource(R.string.media_capture_timecode, it) },
        capture.camera,
        shotDate?.let { stringResource(R.string.media_capture_shot, it) },
        capture.audioChannelCount?.let {
            pluralStringResource(R.plurals.media_capture_audio_channels, it, it)
        },
    )
    Text(
        text = parts.joinToString(" · "),
        style = MaterialTheme.typography.bodySmall,
        color = LocalClearCutColors.current.subtext,
    )
}
