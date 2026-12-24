package com.novacut.editor.ui.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.novacut.editor.R
import com.novacut.editor.model.AudioChannelMapping
import com.novacut.editor.ui.theme.ClearCutAccents
import com.novacut.editor.ui.theme.LocalClearCutColors

/** Picks which source channels a clip plays, or splits them into two mono clips. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AudioChannelRoutingCard(
    mapping: AudioChannelMapping,
    onMappingChanged: (AudioChannelMapping) -> Unit,
    onSplitToMono: () -> Unit,
) {
    val semanticColors = LocalClearCutColors.current
    PremiumPanelCard(accent = ClearCutAccents.Sapphire) {
        Text(
            text = stringResource(R.string.audio_channels_title),
            style = MaterialTheme.typography.titleMedium,
            color = semanticColors.text
        )
        Text(
            text = stringResource(R.string.audio_channels_description),
            style = MaterialTheme.typography.bodyMedium,
            color = semanticColors.subtext
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AudioChannelMapping.entries.forEach { option ->
                FilterChip(
                    selected = mapping == option,
                    onClick = { onMappingChanged(option) },
                    label = { Text(stringResource(option.labelResource())) }
                )
            }
        }
        OutlinedButton(
            onClick = onSplitToMono,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp)
        ) {
            Text(stringResource(R.string.audio_channels_split))
        }
    }
}

private fun AudioChannelMapping.labelResource(): Int = when (this) {
    AudioChannelMapping.PASS_THROUGH -> R.string.audio_channels_both
    AudioChannelMapping.LEFT_TO_STEREO -> R.string.audio_channels_left
    AudioChannelMapping.RIGHT_TO_STEREO -> R.string.audio_channels_right
}
