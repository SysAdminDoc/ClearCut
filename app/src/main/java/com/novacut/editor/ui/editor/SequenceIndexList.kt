package com.novacut.editor.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.novacut.editor.R
import com.novacut.editor.engine.SequenceIndexFilter
import com.novacut.editor.engine.SequenceIndexKind
import com.novacut.editor.engine.SequenceIndexRow
import com.novacut.editor.engine.filteredBy
import com.novacut.editor.model.ClipLabel
import com.novacut.editor.model.TrackType
import com.novacut.editor.ui.theme.ClearCutAccents
import com.novacut.editor.ui.theme.LocalClearCutColors

/** Rows past this count stay hidden until a filter narrows the list, so huge projects stay responsive. */
private const val SEQUENCE_INDEX_VISIBLE_ROWS = 300

/**
 * Searchable, read-only list of every clip and marker in the sequence. Rows come from
 * [com.novacut.editor.engine.buildSequenceIndex], so the list always matches the timeline.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SequenceIndexList(
    rows: List<SequenceIndexRow>,
    onRowSelected: (SequenceIndexRow) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalClearCutColors.current
    var query by rememberSaveable { mutableStateOf("") }
    var trackId by remember { mutableStateOf<String?>(null) }
    var label by remember { mutableStateOf<ClipLabel?>(null) }
    var offlineOnly by rememberSaveable { mutableStateOf(false) }
    var proxyOnly by rememberSaveable { mutableStateOf(false) }
    var markersOnly by rememberSaveable { mutableStateOf(false) }
    val filter = SequenceIndexFilter(query, trackId, label, offlineOnly, proxyOnly, markersOnly)
    val visible = remember(rows, filter) { rows.filteredBy(filter) }
    val trackChoices = remember(rows) {
        rows.filter { it.kind == SequenceIndexKind.CLIP && it.trackId != null }
            .distinctBy { it.trackId }
            .sortedWith(compareBy({ it.trackType?.ordinal }, { it.trackNumber }))
    }
    val labelChoices = remember(rows) {
        rows.map { it.label }.filter { it != ClipLabel.NONE }.distinct().sortedBy { it.ordinal }
    }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text(stringResource(R.string.sequence_index_search), color = colors.subtext) },
            leadingIcon = {
                Icon(Icons.Default.Search, contentDescription = stringResource(R.string.cd_search), tint = colors.subtext)
            },
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = ClearCutAccents.Blue,
                unfocusedBorderColor = colors.cardStroke,
                focusedTextColor = colors.text,
                unfocusedTextColor = colors.text,
                cursorColor = ClearCutAccents.Blue
            )
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = markersOnly,
                onClick = { markersOnly = !markersOnly },
                label = { Text(stringResource(R.string.sequence_index_filter_markers)) }
            )
            FilterChip(
                selected = offlineOnly,
                onClick = { offlineOnly = !offlineOnly },
                label = { Text(stringResource(R.string.sequence_index_filter_offline)) }
            )
            FilterChip(
                selected = proxyOnly,
                onClick = { proxyOnly = !proxyOnly },
                label = { Text(stringResource(R.string.sequence_index_filter_proxy)) }
            )
            trackChoices.forEach { choice ->
                FilterChip(
                    selected = trackId == choice.trackId,
                    onClick = { trackId = if (trackId == choice.trackId) null else choice.trackId },
                    label = { Text(trackName(choice.trackType, choice.trackNumber)) }
                )
            }
        }
        if (labelChoices.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                labelChoices.forEach { choice ->
                    val selected = label == choice
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .background(Color(choice.argb), CircleShape)
                            .border(if (selected) 2.dp else 1.dp, if (selected) colors.text else colors.cardStroke, CircleShape)
                            .semantics { contentDescription = choice.displayName }
                            .clickable(role = Role.Button) { label = if (selected) null else choice }
                    )
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = pluralStringResource(R.plurals.sequence_index_count, visible.size, visible.size),
                style = MaterialTheme.typography.labelLarge,
                color = colors.subtext,
                modifier = Modifier.weight(1f)
            )
            if (!filter.isEmpty) {
                TextButton(onClick = {
                    query = ""
                    trackId = null
                    label = null
                    offlineOnly = false
                    proxyOnly = false
                    markersOnly = false
                }) { Text(stringResource(R.string.sequence_index_clear_filters)) }
            }
        }
        if (visible.isEmpty()) {
            Text(
                text = stringResource(
                    if (rows.isEmpty()) R.string.sequence_index_empty else R.string.sequence_index_no_matches
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.subtext
            )
        }
        visible.take(SEQUENCE_INDEX_VISIBLE_ROWS).forEach { row ->
            SequenceIndexRowItem(row = row, onClick = { onRowSelected(row) })
        }
        if (visible.size > SEQUENCE_INDEX_VISIBLE_ROWS) {
            Text(
                text = stringResource(R.string.sequence_index_truncated, SEQUENCE_INDEX_VISIBLE_ROWS),
                style = MaterialTheme.typography.bodySmall,
                color = colors.subtext
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SequenceIndexRowItem(row: SequenceIndexRow, onClick: () -> Unit) {
    val colors = LocalClearCutColors.current
    val isMarker = row.kind == SequenceIndexKind.MARKER
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.surfaceHigh,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top
        ) {
            Box(
                modifier = Modifier
                    .padding(top = 4.dp)
                    .size(10.dp)
                    .background(
                        when {
                            isMarker -> ClearCutAccents.Blue
                            row.label != ClipLabel.NONE -> Color(row.label.argb)
                            else -> colors.cardStroke
                        },
                        if (isMarker) RoundedCornerShape(2.dp) else CircleShape
                    )
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = row.title.ifBlank { stringResource(R.string.sequence_index_marker) },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val place = if (isMarker) {
                    stringResource(R.string.sequence_index_marker)
                } else {
                    val track = trackName(row.trackType, row.trackNumber)
                    row.mediaName?.takeIf { it != row.title }
                        ?.let { stringResource(R.string.sequence_index_meta, track, it) }
                        ?: track
                }
                Text(
                    text = place,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.subtext,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val timeline = if (isMarker) {
                    formatTimestamp(row.timelineInMs)
                } else {
                    stringResource(
                        R.string.sequence_index_meta,
                        stringResource(
                            R.string.sequence_index_range,
                            formatTimestamp(row.timelineInMs),
                            formatTimestamp(row.timelineOutMs)
                        ),
                        stringResource(R.string.sequence_index_duration, formatTimestamp(row.durationMs))
                    )
                }
                Text(text = timeline, style = MaterialTheme.typography.bodySmall, color = colors.text)
                if (row.sourceInMs != null && row.sourceOutMs != null) {
                    Text(
                        text = stringResource(
                            R.string.sequence_index_source_range,
                            formatTimestamp(row.sourceInMs),
                            formatTimestamp(row.sourceOutMs)
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.subtext
                    )
                }
                if (row.notes.isNotBlank()) {
                    Text(
                        text = row.notes,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.subtext,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (row.isOffline || row.hasProxy) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (row.isOffline) {
                            PremiumPanelPill(text = stringResource(R.string.sequence_index_filter_offline), accent = ClearCutAccents.Peach)
                        }
                        if (row.hasProxy) {
                            PremiumPanelPill(text = stringResource(R.string.sequence_index_filter_proxy), accent = ClearCutAccents.Green)
                        }
                    }
                }
            }
        }
    }
}

/** Switches the marker panel between its marker browser and the whole-sequence index. */
@Composable
internal fun SequenceIndexTabs(showIndex: Boolean, onShowIndex: (Boolean) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = !showIndex,
            onClick = { onShowIndex(false) },
            label = { Text(stringResource(R.string.sequence_index_tab_markers)) }
        )
        FilterChip(
            selected = showIndex,
            onClick = { onShowIndex(true) },
            label = { Text(stringResource(R.string.sequence_index_tab_everything)) }
        )
    }
}

@Composable
private fun trackName(type: TrackType?, number: Int?): String {
    val typeName = stringResource(
        when (type) {
            TrackType.AUDIO -> R.string.mixer_track_type_audio
            TrackType.OVERLAY -> R.string.mixer_track_type_overlay
            TrackType.TEXT -> R.string.mixer_track_type_text
            TrackType.ADJUSTMENT -> R.string.mixer_track_type_adjustment
            TrackType.VIDEO, null -> R.string.mixer_track_type_video
        }
    )
    return if (number == null) typeName else stringResource(R.string.sequence_index_track, typeName, number)
}
