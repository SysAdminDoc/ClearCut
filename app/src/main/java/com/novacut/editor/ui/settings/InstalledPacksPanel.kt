package com.novacut.editor.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Source
import androidx.compose.material.icons.filled.Tag
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.novacut.editor.R
import com.novacut.editor.engine.InstalledPack
import com.novacut.editor.engine.InstalledPackState
import com.novacut.editor.engine.InstalledPackType
import com.novacut.editor.ui.theme.ClearCutAccents
import com.novacut.editor.ui.theme.ClearCutChromeIconButton
import com.novacut.editor.ui.theme.ClearCutMetricPill
import com.novacut.editor.ui.theme.ClearCutSecondaryButton
import com.novacut.editor.ui.theme.LocalClearCutColors
import com.novacut.editor.ui.theme.Radius
import java.text.DateFormat
import java.util.Date

private const val MAX_LISTED_CAPABILITIES = 4

/**
 * The Installed packs control center: every data pack the owning managers
 * report, grouped by type. Actions run at once through the view model and
 * report back in the message strip, which offers Undo after a removal.
 */
@Composable
fun InstalledPacksPanel(
    state: InstalledPacksUiState,
    onRemove: (InstalledPack) -> Unit,
    onRestore: (InstalledPack) -> Unit,
    onUndo: () -> Unit,
    onDismissMessage: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Header(state)
        state.message?.let { message ->
            MessageStrip(
                message = message,
                isError = state.isError,
                canUndo = state.undoPack != null,
                onUndo = onUndo,
                onDismiss = onDismissMessage,
            )
        }
        val byType = state.packs.groupBy { it.type }
        InstalledPackType.entries.forEach { type ->
            TypeGroup(
                type = type,
                packs = byType[type].orEmpty(),
                actionsEnabled = state.busyPack == null,
                onRemove = onRemove,
                onRestore = onRestore,
            )
        }
    }
}

@Composable
private fun Header(state: InstalledPacksUiState) {
    val colors = LocalClearCutColors.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = stringResource(R.string.installed_packs_title),
            color = colors.text,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
        )
        val activeCount = state.packs.count { it.state == InstalledPackState.ACTIVE }
        Text(
            text = if (state.isLoading && state.packs.isEmpty()) {
                stringResource(R.string.installed_packs_loading)
            } else {
                pluralStringResource(R.plurals.installed_packs_active_count, activeCount, activeCount)
            },
            color = colors.subtext,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun MessageStrip(
    message: String,
    isError: Boolean,
    canUndo: Boolean,
    onUndo: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalClearCutColors.current
    val accent = if (isError) ClearCutAccents.Red else ClearCutAccents.Green
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .border(BorderStroke(1.dp, accent.copy(alpha = 0.55f)), RoundedCornerShape(Radius.lg))
            .background(accent.copy(alpha = 0.12f), RoundedCornerShape(Radius.lg))
            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = message,
            color = colors.text,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        if (canUndo) {
            ClearCutSecondaryButton(
                text = stringResource(R.string.installed_packs_undo),
                onClick = onUndo,
                icon = Icons.Default.Restore,
                contentColor = accent,
            )
        }
        ClearCutChromeIconButton(
            icon = Icons.Default.Close,
            contentDescription = stringResource(R.string.installed_packs_dismiss),
            onClick = onDismiss,
        )
    }
}

@Composable
private fun TypeGroup(
    type: InstalledPackType,
    packs: List<InstalledPack>,
    actionsEnabled: Boolean,
    onRemove: (InstalledPack) -> Unit,
    onRestore: (InstalledPack) -> Unit,
) {
    val colors = LocalClearCutColors.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(type.labelRes()),
                color = colors.text,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f, fill = false),
            )
            ClearCutMetricPill(text = packs.size.toString(), accent = type.accent())
        }
        if (packs.isEmpty()) {
            Text(
                text = stringResource(R.string.installed_packs_group_empty),
                color = colors.subtext,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        packs.forEach { pack ->
            PackCard(
                pack = pack,
                actionsEnabled = actionsEnabled,
                onRemove = onRemove,
                onRestore = onRestore,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PackCard(
    pack: InstalledPack,
    actionsEnabled: Boolean,
    onRemove: (InstalledPack) -> Unit,
    onRestore: (InstalledPack) -> Unit,
) {
    val colors = LocalClearCutColors.current
    val accent = pack.type.accent()
    val notRecorded = stringResource(R.string.installed_packs_not_recorded)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(BorderStroke(1.dp, colors.cardStrokeStrong.copy(alpha = 0.55f)), RoundedCornerShape(Radius.lg))
            .background(colors.panelHighest.copy(alpha = 0.55f), RoundedCornerShape(Radius.lg))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = pack.name,
                color = colors.text,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            when (pack.state) {
                InstalledPackState.ACTIVE -> ClearCutMetricPill(
                    text = stringResource(R.string.installed_packs_state_active),
                    accent = ClearCutAccents.Green,
                )
                InstalledPackState.REMOVED -> ClearCutMetricPill(
                    text = stringResource(R.string.installed_packs_state_removed),
                    accent = ClearCutAccents.Peach,
                )
            }
        }
        MetaLine(
            icon = Icons.Default.Tag,
            label = stringResource(R.string.installed_packs_version_label),
            value = pack.version ?: notRecorded,
            accent = accent,
        )
        MetaLine(
            icon = Icons.Default.Source,
            label = stringResource(R.string.installed_packs_origin_label),
            value = pack.origin ?: notRecorded,
            accent = accent,
        )
        MetaLine(
            icon = Icons.Default.Fingerprint,
            label = stringResource(R.string.installed_packs_hash_label),
            value = pack.contentHash?.let { stringResource(R.string.installed_packs_hash_value, it.take(16)) }
                ?: notRecorded,
            accent = accent,
        )
        MetaLine(
            icon = Icons.Default.Extension,
            label = stringResource(R.string.installed_packs_needs_label),
            value = capabilitySummary(pack.requiredCapabilities),
            accent = accent,
        )
        if (!pack.compatible) {
            MetaLine(
                icon = Icons.Default.Warning,
                label = stringResource(R.string.installed_packs_needs_label),
                value = stringResource(R.string.installed_packs_incompatible),
                accent = ClearCutAccents.Red,
            )
        }
        MetaLine(
            icon = Icons.Default.History,
            label = stringResource(R.string.installed_packs_rollback_label),
            value = pack.rollbackSavedAtEpochMs?.let { formatPackTime(it) }
                ?: stringResource(R.string.installed_packs_rollback_none),
            accent = accent,
        )
        if (pack.type == InstalledPackType.STABILIZATION_PROFILE) {
            MetaLine(
                icon = Icons.Default.Info,
                label = stringResource(R.string.installed_packs_type_stabilization),
                value = stringResource(R.string.installed_packs_stabilization_note),
                accent = ClearCutAccents.Sky,
            )
        }
        if (pack.canRemove || pack.canRestore) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (pack.canRestore) {
                    ClearCutSecondaryButton(
                        text = stringResource(
                            if (pack.state == InstalledPackState.ACTIVE) {
                                R.string.installed_packs_action_restore_previous
                            } else {
                                R.string.installed_packs_action_restore
                            }
                        ),
                        onClick = { onRestore(pack) },
                        icon = Icons.Default.Restore,
                        contentColor = ClearCutAccents.Green,
                        enabled = actionsEnabled,
                    )
                }
                if (pack.canRemove) {
                    ClearCutSecondaryButton(
                        text = stringResource(R.string.installed_packs_action_remove),
                        onClick = { onRemove(pack) },
                        icon = Icons.Default.Delete,
                        contentColor = ClearCutAccents.Red,
                        enabled = actionsEnabled,
                    )
                }
            }
        }
    }
}

@Composable
private fun capabilitySummary(capabilities: List<String>): String {
    if (capabilities.isEmpty()) return stringResource(R.string.installed_packs_needs_nothing)
    val shown = capabilities.take(MAX_LISTED_CAPABILITIES).joinToString(", ")
    val hidden = capabilities.size - MAX_LISTED_CAPABILITIES
    return if (hidden > 0) stringResource(R.string.installed_packs_needs_more, shown, hidden) else shown
}

@Composable
private fun formatPackTime(epochMs: Long): String {
    val locale = LocalConfiguration.current.locales[0]
    return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale).format(Date(epochMs))
}

@Composable
private fun MetaLine(
    icon: ImageVector,
    label: String,
    value: String,
    accent: Color,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = accent,
        )
        Column {
            Text(
                text = label,
                color = accent,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = value,
                color = LocalClearCutColors.current.subtext,
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

private fun InstalledPackType.labelRes(): Int = when (this) {
    InstalledPackType.TEMPLATE -> R.string.installed_packs_type_template
    InstalledPackType.EFFECT -> R.string.installed_packs_type_effect
    InstalledPackType.STYLE -> R.string.installed_packs_type_style
    InstalledPackType.LUT -> R.string.installed_packs_type_lut
    InstalledPackType.FONT -> R.string.installed_packs_type_font
    InstalledPackType.STABILIZATION_PROFILE -> R.string.installed_packs_type_stabilization
}

private fun InstalledPackType.accent(): Color = when (this) {
    InstalledPackType.TEMPLATE -> ClearCutAccents.Sapphire
    InstalledPackType.EFFECT -> ClearCutAccents.Mauve
    InstalledPackType.STYLE -> ClearCutAccents.Pink
    InstalledPackType.LUT -> ClearCutAccents.Peach
    InstalledPackType.FONT -> ClearCutAccents.Teal
    InstalledPackType.STABILIZATION_PROFILE -> ClearCutAccents.Sky
}
