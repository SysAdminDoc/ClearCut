package com.novacut.editor.ui.editor

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.novacut.editor.R
import com.novacut.editor.engine.CaptionIssue
import com.novacut.editor.engine.CaptionIssueKind
import com.novacut.editor.engine.CaptionQualityChecker
import com.novacut.editor.engine.CaptionQualityRules
import com.novacut.editor.model.Track
import com.novacut.editor.ui.theme.ClearCutAccents
import com.novacut.editor.ui.theme.LocalClearCutColors
import java.util.Locale

private const val CAPTION_CHECK_PREFS = "caption_checks"
private const val MAX_CPS_KEY = "max_cps"

/** The rules the user picked: only the reading-speed limit is a choice, the rest are fixed. */
internal fun captionQualityRules(context: Context): CaptionQualityRules = CaptionQualityRules(
    maxCharsPerSecond = context.getSharedPreferences(CAPTION_CHECK_PREFS, Context.MODE_PRIVATE)
        .getInt(MAX_CPS_KEY, CaptionQualityRules.ADULT_CPS),
)

internal fun saveCaptionMaxCps(context: Context, cps: Int) {
    context.getSharedPreferences(CAPTION_CHECK_PREFS, Context.MODE_PRIVATE).edit().putInt(MAX_CPS_KEY, cps).apply()
}

/**
 * Subtitle export goes ahead only once the user has seen the warnings for the captions as
 * they are now. The first try shows the count; trying again with the same captions is the
 * explicit choice to keep them, and any edit that changes the warnings asks again.
 */
internal class CaptionExportReview {
    private var reviewed: List<CaptionIssue>? = null

    /** The message to show instead of exporting, or null when export may go ahead. */
    fun blockedMessage(tracks: List<Track>, context: Context): String? {
        val issues = CaptionQualityChecker.checkTimeline(tracks, captionQualityRules(context))
        if (issues.isEmpty() || issues == reviewed) return null
        reviewed = issues
        return context.resources.getQuantityString(R.plurals.subtitle_export_review, issues.size, issues.size)
    }
}

@Composable
internal fun captionIssueText(issue: CaptionIssue, rules: CaptionQualityRules): String {
    val at = formatCaptionTime(issue.startTimeMs)
    return when (issue.kind) {
        CaptionIssueKind.READING_SPEED ->
            stringResource(R.string.caption_check_reading_speed, at, issue.measured.toInt(), rules.maxCharsPerSecond)
        CaptionIssueKind.TOO_SHORT ->
            stringResource(R.string.caption_check_too_short, at, issue.measured / 1_000f, rules.minDurationMs / 1_000f)
        CaptionIssueKind.TOO_LONG ->
            stringResource(R.string.caption_check_too_long, at, issue.measured / 1_000f, rules.maxDurationMs / 1_000f)
        CaptionIssueKind.TOO_MANY_LINES ->
            stringResource(R.string.caption_check_too_many_lines, at, issue.measured.toInt(), rules.maxLines)
        CaptionIssueKind.LINE_TOO_LONG ->
            stringResource(R.string.caption_check_line_too_long, at, issue.measured.toInt(), rules.maxCharsPerLine)
        CaptionIssueKind.OVERLAP ->
            stringResource(R.string.caption_check_overlap, at, issue.measured / 1_000f)
        CaptionIssueKind.OUTSIDE_SAFE_AREA -> stringResource(R.string.caption_check_safe_area, at)
        CaptionIssueKind.INVALID_TIMING -> stringResource(R.string.caption_check_invalid_timing, at)
    }
}

/** Warnings for one clip's captions. Tapping one jumps to that caption; nothing is rewritten. */
@Composable
internal fun CaptionChecksCard(
    issues: List<CaptionIssue>,
    rules: CaptionQualityRules,
    onMaxCpsChange: (Int) -> Unit,
    onIssueSelected: (CaptionIssue) -> Unit,
) {
    val semanticColors = LocalClearCutColors.current
    PremiumPanelCard(accent = if (issues.isEmpty()) ClearCutAccents.Green else ClearCutAccents.Peach) {
        Text(
            text = stringResource(R.string.caption_checks_title),
            style = MaterialTheme.typography.titleMedium,
            color = semanticColors.text
        )
        Text(
            text = stringResource(
                if (issues.isEmpty()) R.string.caption_checks_none else R.string.caption_checks_description
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = semanticColors.subtext
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = rules.maxCharsPerSecond == CaptionQualityRules.ADULT_CPS,
                onClick = { onMaxCpsChange(CaptionQualityRules.ADULT_CPS) },
                label = { Text(stringResource(R.string.caption_checks_cps_adult, CaptionQualityRules.ADULT_CPS)) }
            )
            FilterChip(
                selected = rules.maxCharsPerSecond == CaptionQualityRules.CHILDREN_CPS,
                onClick = { onMaxCpsChange(CaptionQualityRules.CHILDREN_CPS) },
                label = { Text(stringResource(R.string.caption_checks_cps_children, CaptionQualityRules.CHILDREN_CPS)) }
            )
        }
        issues.forEach { issue ->
            Text(
                text = captionIssueText(issue, rules),
                style = MaterialTheme.typography.bodyMedium,
                color = ClearCutAccents.Peach,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onIssueSelected(issue) }
                    .padding(vertical = 6.dp)
            )
        }
    }
}

private fun formatCaptionTime(ms: Long): String {
    val totalSeconds = (ms / 1000f).coerceAtLeast(0f)
    val minutes = (totalSeconds / 60f).toInt()
    return String.format(Locale.getDefault(), "%d:%04.1f", minutes, totalSeconds % 60f)
}
