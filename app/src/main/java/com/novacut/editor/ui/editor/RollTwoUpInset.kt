package com.novacut.editor.ui.editor

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.novacut.editor.R
import kotlinx.coroutines.delay

/** The frames either side of a cut while a roll drags it. */
internal data class RollPreview(
    val outgoingUri: Uri,
    val outgoingSourceMs: Long,
    val incomingUri: Uri,
    val incomingSourceMs: Long,
)

/**
 * Two-up view for a roll: the outgoing clip's last frame beside the incoming clip's first. Both
 * are read from the sources, so they follow the drag before the player timeline is rebuilt when
 * the finger lifts.
 */
@Composable
internal fun RollTwoUpInset(
    preview: RollPreview,
    loadFrame: suspend (Uri, Long) -> Bitmap?,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .padding(top = 12.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color.Black.copy(alpha = 0.72f))
            .padding(6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        RollFrame(
            uri = preview.outgoingUri,
            sourceMs = preview.outgoingSourceMs,
            label = stringResource(R.string.roll_outgoing_frame),
            loadFrame = loadFrame,
        )
        RollFrame(
            uri = preview.incomingUri,
            sourceMs = preview.incomingSourceMs,
            label = stringResource(R.string.roll_incoming_frame),
            loadFrame = loadFrame,
        )
    }
}

@Composable
private fun RollFrame(
    uri: Uri,
    sourceMs: Long,
    label: String,
    loadFrame: suspend (Uri, Long) -> Bitmap?,
) {
    // Keep the last frame up while the next one decodes, so the inset never blinks empty.
    var frame by remember(uri) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(uri, sourceMs) {
        // A drag moves the cut many times a second; decode once it holds still for a moment.
        delay(FRAME_SETTLE_MS)
        loadFrame(uri, sourceMs)?.let { frame = it }
    }
    Column(
        modifier = Modifier.semantics { contentDescription = label },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(width = 112.dp, height = 63.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Color(0xFF1E1E2E)),
        ) {
            frame?.let {
                Image(
                    bitmap = it.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = Color.White,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

private const val FRAME_SETTLE_MS = 90L
