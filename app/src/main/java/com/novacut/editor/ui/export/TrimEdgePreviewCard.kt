package com.novacut.editor.ui.export

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import android.graphics.Bitmap
import com.novacut.editor.R
import com.novacut.editor.engine.TrimEdgePlanner
import com.novacut.editor.engine.TrimEdgePreviewer
import com.novacut.editor.ui.ClearCutTestTags
import com.novacut.editor.ui.theme.ClearCutAccents
import com.novacut.editor.ui.theme.ClearCutSecondaryButton
import com.novacut.editor.ui.theme.LocalClearCutColors
import com.novacut.editor.ui.theme.Radius
import java.util.Locale

/**
 * Shows where an untouched trim really starts and ends with the export settings as they are, with
 * the first and last frame it will write. When Fast Trim would start early, [onExactCuts] turns Fast
 * Trim off for this export; the trim itself is never touched.
 */
@Composable
internal fun TrimEdgePreviewCard(
    preview: TrimEdgePreviewer.Preview,
    onExactCuts: () -> Unit,
) {
    val colors = LocalClearCutColors.current
    val plan = preview.plan
    val accent = if (plan.imprecise) ClearCutAccents.Yellow else ClearCutAccents.Green
    Surface(
        modifier = Modifier.fillMaxWidth().testTag(ClearCutTestTags.EXPORT_TRIM_EDGE_PREVIEW),
        color = accent.copy(alpha = 0.06f),
        shape = RoundedCornerShape(Radius.lg),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.24f)),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.trim_edges_title),
                style = MaterialTheme.typography.titleSmall,
                color = colors.text,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                EdgeFrame(
                    bitmap = preview.headFrame,
                    label = stringResource(R.string.trim_edges_first_frame, formatCutTime(plan.head.resolvedMs)),
                    modifier = Modifier.weight(1f),
                )
                EdgeFrame(
                    bitmap = preview.tailFrame,
                    label = stringResource(R.string.trim_edges_last_frame, formatCutTime(plan.tail.resolvedMs)),
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                text = when {
                    plan.path == TrimEdgePlanner.Path.FAST_COPY && plan.imprecise -> stringResource(
                        R.string.trim_edges_fast_early,
                        formatCutTime(plan.head.resolvedMs),
                        formatCutSeconds(plan.earliestStartMs),
                        formatCutTime(plan.head.requestedMs),
                    )
                    plan.path == TrimEdgePlanner.Path.FAST_COPY -> stringResource(R.string.trim_edges_fast_exact)
                    plan.path == TrimEdgePlanner.Path.SMART_TRIM -> stringResource(R.string.trim_edges_smart_exact)
                    else -> stringResource(R.string.trim_edges_render_exact)
                },
                style = MaterialTheme.typography.bodySmall,
                color = colors.subtextStrong,
            )
            if (plan.path == TrimEdgePlanner.Path.FAST_COPY && plan.earlyJoinCount > 0) {
                Text(
                    text = pluralStringResource(
                        R.plurals.trim_edges_fast_early_joins,
                        plan.earlyJoinCount,
                        plan.earlyJoinCount,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.subtextStrong,
                )
            }
            if (plan.path == TrimEdgePlanner.Path.FAST_COPY && plan.imprecise) {
                ClearCutSecondaryButton(
                    text = stringResource(R.string.trim_edges_exact_action),
                    onClick = onExactCuts,
                    icon = Icons.Default.ContentCut,
                    contentColor = ClearCutAccents.Yellow,
                )
                Text(
                    text = stringResource(R.string.trim_edges_exact_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.subtext,
                )
            }
        }
    }
}

@Composable
private fun EdgeFrame(bitmap: Bitmap?, label: String, modifier: Modifier) {
    val colors = LocalClearCutColors.current
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(Radius.md))
                .background(colors.panelRaised),
        ) {
            if (bitmap != null) {
                val image = remember(bitmap) { bitmap.asImageBitmap() }
                Image(
                    bitmap = image,
                    contentDescription = label,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
                )
            }
        }
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = colors.subtext)
    }
}

/** Same shape as the trim fields, so a time here reads like the one typed there. */
private fun formatCutTime(ms: Long): String {
    val totalSec = ms.coerceAtLeast(0L) / 1000.0
    val min = (totalSec / 60).toInt()
    val sec = totalSec % 60
    return if (min > 0) String.format(Locale.US, "%d:%05.2f", min, sec)
    else String.format(Locale.US, "%.2f", sec)
}

@Composable
private fun formatCutSeconds(ms: Long): String =
    stringResource(R.string.trim_edges_seconds, String.format(Locale.US, "%.2f", ms / 1000.0))
