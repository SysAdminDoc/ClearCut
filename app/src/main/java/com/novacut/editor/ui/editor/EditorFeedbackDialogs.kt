@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.novacut.editor.ui.editor

import com.novacut.editor.ui.theme.ClearCutAccents
import com.novacut.editor.ui.theme.LocalClearCutColors

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.ReportProblem
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.novacut.editor.R
import com.novacut.editor.engine.TimelineExchangeValidator
import com.novacut.editor.ui.theme.ClearCutDialogIcon
import com.novacut.editor.ui.theme.ClearCutPrimaryButton
import com.novacut.editor.ui.theme.Radius
import com.novacut.editor.ui.theme.Spacing

@Composable
internal fun AiRequirementInfoChip(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    val semanticColors = LocalClearCutColors.current
    Surface(
        modifier = modifier,
        color = accent.copy(alpha = 0.1f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.24f)),
        shape = RoundedCornerShape(Radius.lg)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = semanticColors.subtext
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelLarge,
                color = accent,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
internal fun BackupImportReportDialog(
    feedback: BackupImportFeedback,
    onDismiss: () -> Unit
) {
    val semanticColors = LocalClearCutColors.current
    val accent = if (feedback.succeeded) ClearCutAccents.Green else ClearCutAccents.Red
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            ClearCutDialogIcon(
                icon = if (feedback.succeeded) Icons.Default.TaskAlt else Icons.Default.Error,
                accent = accent
            )
        },
        title = {
            Text(
                text = feedback.title,
                color = semanticColors.text,
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            BackupImportReportBody(feedback = feedback, accent = accent)
        },
        confirmButton = {
            ClearCutPrimaryButton(
                text = stringResource(R.string.done),
                onClick = onDismiss,
                icon = Icons.Default.Check
            )
        },
        containerColor = semanticColors.panelHighest,
        titleContentColor = semanticColors.text,
        textContentColor = semanticColors.subtext,
        shape = RoundedCornerShape(Radius.xxl)
    )
}

@Composable
private fun BackupImportReportBody(
    feedback: BackupImportFeedback,
    accent: Color
) {
    val semanticColors = LocalClearCutColors.current
    val report = feedback.report
    Column(
        modifier = Modifier
            .heightIn(max = 420.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(Spacing.md)
    ) {
        Text(
            text = feedback.body,
            color = semanticColors.subtext,
            style = MaterialTheme.typography.bodyMedium
        )
        feedback.errorMessage?.let {
            ReportCallout(
                title = "Reason",
                body = it,
                accent = ClearCutAccents.Red
            )
        }
        FlowRow(
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(Spacing.sm),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(Spacing.sm)
        ) {
            ReportMetric("Schema", "v${report.schemaVersion}", accent)
            ReportMetric("Media", "${report.mediaResolved}/${report.mediaTotal}", if (report.mediaMissing > 0) ClearCutAccents.Peach else ClearCutAccents.Green)
            ReportMetric("Warnings", report.warnings.size.toString(), if (report.warnings.isEmpty()) ClearCutAccents.Green else ClearCutAccents.Yellow)
            ReportMetric("Project ID", if (report.projectIdCollided) "Regenerated" else "Clean", if (report.projectIdCollided) ClearCutAccents.Sapphire else ClearCutAccents.Green)
        }
        if (report.mediaMissing > 0) {
            ReportCallout(
                title = "Missing media",
                body = "${report.mediaMissing} linked file(s) were not bundled or could not be restored. Relink them before export.",
                accent = ClearCutAccents.Peach
            )
            report.unresolvedMediaUris.take(4).forEach { uri ->
                ReportIssueRow(
                    severity = "Media",
                    path = uri,
                    message = "Still points to the original location.",
                    suggestedFix = "Open Media Manager and relink this asset.",
                    accent = ClearCutAccents.Peach
                )
            }
            if (report.unresolvedMediaUris.size > 4) {
                Text(
                    text = "+${report.unresolvedMediaUris.size - 4} more missing media reference(s)",
                    color = semanticColors.subtext,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
        report.warnings.forEach { warning ->
            ReportIssueRow(
                severity = "Warning",
                path = "Archive",
                message = warning,
                suggestedFix = null,
                accent = ClearCutAccents.Yellow
            )
        }
    }
}

@Composable
internal fun TimelineExchangeReportDialog(
    feedback: TimelineExchangeFeedback,
    onDismiss: () -> Unit,
    onShare: (() -> Unit)? = null,
) {
    val semanticColors = LocalClearCutColors.current
    val accent = when {
        !feedback.succeeded -> ClearCutAccents.Red
        feedback.report.warnings.isNotEmpty() -> ClearCutAccents.Yellow
        else -> ClearCutAccents.Green
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            ClearCutDialogIcon(
                icon = if (feedback.succeeded) Icons.Default.IosShare else Icons.Default.ReportProblem,
                accent = accent
            )
        },
        title = {
            Text(
                text = feedback.title,
                color = semanticColors.text,
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            TimelineExchangeReportBody(feedback = feedback, accent = accent)
        },
        confirmButton = {
            ClearCutPrimaryButton(
                text = stringResource(R.string.done),
                onClick = onDismiss,
                icon = Icons.Default.Check
            )
        },
        dismissButton = onShare?.let { share ->
            {
                TextButton(onClick = share) {
                    Text(stringResource(R.string.share))
                }
            }
        },
        containerColor = semanticColors.panelHighest,
        titleContentColor = semanticColors.text,
        textContentColor = semanticColors.subtext,
        shape = RoundedCornerShape(Radius.xxl)
    )
}

@Composable
private fun TimelineExchangeReportBody(
    feedback: TimelineExchangeFeedback,
    accent: Color
) {
    val semanticColors = LocalClearCutColors.current
    val report = feedback.report
    Column(
        modifier = Modifier
            .heightIn(max = 420.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(Spacing.md)
    ) {
        Text(
            text = feedback.body,
            color = semanticColors.subtext,
            style = MaterialTheme.typography.bodyMedium
        )
        feedback.outputFileName?.let {
            ReportCallout(
                title = stringResource(R.string.timeline_report_saved_file),
                body = it,
                accent = ClearCutAccents.Green
            )
        }
        FlowRow(
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(Spacing.sm),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(Spacing.sm)
        ) {
            ReportMetric(stringResource(R.string.timeline_report_format), report.format.displayName, accent)
            ReportMetric(stringResource(R.string.timeline_report_blocking), report.errors.size.toString(), if (report.errors.isEmpty()) ClearCutAccents.Green else ClearCutAccents.Red)
            ReportMetric(stringResource(R.string.timeline_report_lossy), report.warnings.size.toString(), if (report.warnings.isEmpty()) ClearCutAccents.Green else ClearCutAccents.Yellow)
            ReportMetric(stringResource(R.string.timeline_report_notes), report.infos.size.toString(), ClearCutAccents.Sapphire)
        }
        report.issues.take(8).forEach { issue ->
            val issueAccent = when (issue.severity) {
                TimelineExchangeValidator.Severity.ERROR -> ClearCutAccents.Red
                TimelineExchangeValidator.Severity.WARNING -> ClearCutAccents.Yellow
                TimelineExchangeValidator.Severity.INFO -> ClearCutAccents.Sapphire
            }
            ReportIssueRow(
                severity = issue.severity.name.lowercase().replaceFirstChar { it.uppercase() },
                path = issue.path,
                message = issue.message,
                suggestedFix = issue.suggestedFix,
                accent = issueAccent
            )
        }
        if (report.issues.size > 8) {
            Text(
                text = "+${report.issues.size - 8} more issue(s)",
                color = semanticColors.subtext,
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
private fun ReportMetric(
    label: String,
    value: String,
    accent: Color
) {
    val semanticColors = LocalClearCutColors.current
    Surface(
        color = accent.copy(alpha = 0.11f),
        shape = RoundedCornerShape(Radius.sm),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.24f))
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = label,
                color = semanticColors.subtext,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = value,
                color = accent,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ReportCallout(
    title: String,
    body: String,
    accent: Color
) {
    val semanticColors = LocalClearCutColors.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = accent.copy(alpha = 0.09f),
        shape = RoundedCornerShape(Radius.lg),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.22f))
    ) {
        Column(
            modifier = Modifier.padding(Spacing.md),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(Spacing.xs)
        ) {
            Text(
                text = title,
                color = accent,
                style = MaterialTheme.typography.labelLarge
            )
            Text(
                text = body,
                color = semanticColors.subtext,
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
private fun ReportIssueRow(
    severity: String,
    path: String,
    message: String,
    suggestedFix: String?,
    accent: Color
) {
    val semanticColors = LocalClearCutColors.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = semanticColors.panel.copy(alpha = 0.74f),
        shape = RoundedCornerShape(Radius.lg),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.2f))
    ) {
        Column(
            modifier = Modifier.padding(Spacing.md),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(Spacing.xs)
        ) {
            Text(
                text = "$severity · $path",
                color = accent,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = message,
                color = semanticColors.text,
                style = MaterialTheme.typography.bodySmall
            )
            if (!suggestedFix.isNullOrBlank()) {
                Text(
                    text = suggestedFix,
                    color = semanticColors.subtext,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}
