package com.novacut.editor.ui.projects

import android.os.Build
import android.text.format.DateUtils
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.novacut.editor.R
import com.novacut.editor.engine.CrashRecordSummary
import com.novacut.editor.engine.NativeCrashSummary
import com.novacut.editor.engine.ProcessExitRecorder
import com.novacut.editor.engine.ProcessExitSnapshot
import com.novacut.editor.ui.ClearCutTestTags
import com.novacut.editor.ui.theme.ClearCutAccents
import com.novacut.editor.ui.theme.ClearCutChromeIconButton
import com.novacut.editor.ui.theme.ClearCutSecondaryButton
import com.novacut.editor.ui.theme.LocalClearCutColors
import com.novacut.editor.ui.theme.Radius
import com.novacut.editor.ui.theme.Spacing
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

enum class CrashReportKind { CRASH, NOT_RESPONDING, LOW_MEMORY, MEMORY_LIMIT, RESOURCE_LIMIT }

/** The newest crash or abnormal exit the user hasn't seen yet. */
data class CrashReportNotice(
    val kind: CrashReportKind,
    val occurredAtEpochMs: Long,
    /**
     * Saving, copying or dismissing sets aside exactly these events, by key, so a
     * clock that ran ahead when one was recorded can't hide later ones.
     */
    val coveredEvents: Set<String> = emptySet(),
    /** The exception class for a crash ClearCut recorded, otherwise Android's exit reason. */
    val detail: String,
    /** The version that crashed, when the crash record says. */
    val appVersion: String? = null,
    /** Signal, thread and top frames of a native crash, when Android kept its tombstone. */
    val nativeStack: String? = null,
)

data class CrashReportDevice(
    val appVersion: String,
    val manufacturer: String,
    val model: String,
    val androidRelease: String,
    val sdkInt: Int,
    val abi: String,
) {
    companion object {
        fun current(appVersion: String) = CrashReportDevice(
            appVersion = appVersion,
            manufacturer = Build.MANUFACTURER.orEmpty(),
            model = Build.MODEL.orEmpty(),
            androidRelease = Build.VERSION.RELEASE.orEmpty(),
            sdkInt = Build.VERSION.SDK_INT,
            abi = processAbi(),
        )
    }
}

/** The ABI this process runs as: a 32-bit APK on a 64-bit phone runs armeabi-v7a, not the phone's first ABI. */
private fun processAbi(): String {
    val abis = if (android.os.Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS else Build.SUPPORTED_32_BIT_ABIS
    return (abis.firstOrNull() ?: Build.SUPPORTED_ABIS.firstOrNull()).orEmpty()
}

object CrashReportNoticePolicy {
    /** Older events are history rather than news. The diagnostic ZIP still has them. */
    const val LOOKBACK_MS = 14L * 24 * 60 * 60 * 1000

    /**
     * A crash record from before the pid was kept matches the exit Android logs a
     * moment after the process dies.
     */
    internal const val CRASH_EXIT_MATCH_MS = 10_000L

    /** With the pid on both sides, a slow death still matches, and pids don't come back that fast. */
    internal const val CRASH_EXIT_PID_MATCH_MS = 60L * 60 * 1000

    fun latest(
        crashes: List<CrashRecordSummary>,
        exits: List<ProcessExitSnapshot>,
        acknowledgedThroughEpochMs: Long,
        nowEpochMs: Long,
        acknowledgedEvents: Set<String> = emptySet(),
    ): CrashReportNotice? {
        val since = nowEpochMs - LOOKBACK_MS
        // Only older builds wrote this time. One ahead of the clock came from a clock
        // that ran ahead, and trusting it would hide every real crash until it catches up.
        val watermark = acknowledgedThroughEpochMs.takeIf { it <= nowEpochMs } ?: Long.MIN_VALUE
        fun isNew(at: Long, key: String) = at > watermark && at >= since && key !in acknowledgedEvents

        val covered = LinkedHashSet<String>()
        val notices = crashes.filter { isNew(it.recordedAtEpochMs, eventKey(it)) }.map { crash ->
            covered += eventKey(crash)
            CrashReportNotice(
                kind = CrashReportKind.CRASH,
                occurredAtEpochMs = crash.recordedAtEpochMs,
                detail = crash.rootClassName,
                appVersion = crash.appVersion.ifBlank { null },
            )
        }.toMutableList()
        for (exit in exits) {
            if (!isNew(exit.timestampEpochMs, eventKey(exit))) continue
            val kind = kindOf(exit) ?: continue
            covered += eventKey(exit)
            // The crash record already tells this one, and names the exception.
            val recorded = exit.reasonCode == ProcessExitRecorder.REASON_CRASH && crashes.any { recordedExit(it, exit) }
            if (recorded) continue
            val nativeStack = exit.traceExcerpt
                ?.takeIf { exit.reasonCode == ProcessExitRecorder.REASON_CRASH_NATIVE }
                ?.takeIf { NativeCrashSummary.headline(it) != null }
            val reason = if (kind == CrashReportKind.MEMORY_LIMIT) "MEMORY_LIMITER" else ProcessExitRecorder.reasonName(exit.reasonCode)
            notices += CrashReportNotice(
                kind = kind,
                occurredAtEpochMs = exit.timestampEpochMs,
                detail = NativeCrashSummary.headline(nativeStack)?.let { "$reason: $it" } ?: reason,
                nativeStack = nativeStack,
            )
        }
        return notices.maxByOrNull { it.occurredAtEpochMs }?.copy(coveredEvents = covered)
    }

    internal fun eventKey(crash: CrashRecordSummary) = "crash:${crash.recordedAtEpochMs}:${crash.rootClassName}"

    internal fun eventKey(exit: ProcessExitSnapshot) = "exit:${exit.timestampEpochMs}:${exit.pid}:${exit.reasonCode}"

    private fun recordedExit(crash: CrashRecordSummary, exit: ProcessExitSnapshot): Boolean {
        val gap = exit.timestampEpochMs - crash.recordedAtEpochMs
        return if (crash.pid != null && exit.pid > 0) {
            crash.pid == exit.pid && gap in -CRASH_EXIT_MATCH_MS..CRASH_EXIT_PID_MATCH_MS
        } else {
            gap in 0..CRASH_EXIT_MATCH_MS
        }
    }

    /**
     * Exits worth a word with the user. Android reclaims memory from apps in the
     * background all the time, so a low-memory kill only counts while ClearCut was
     * on screen or running an export.
     */
    internal fun kindOf(exit: ProcessExitSnapshot): CrashReportKind? {
        val wasVisible = exit.importance in 1..ProcessExitRecorder.IMPORTANCE_PERCEPTIBLE
        return when (exit.reasonCode) {
            ProcessExitRecorder.REASON_CRASH,
            ProcessExitRecorder.REASON_CRASH_NATIVE,
            ProcessExitRecorder.REASON_INITIALIZATION_FAILURE -> CrashReportKind.CRASH
            ProcessExitRecorder.REASON_ANR -> CrashReportKind.NOT_RESPONDING
            ProcessExitRecorder.REASON_EXCESSIVE_RESOURCE_USAGE -> CrashReportKind.RESOURCE_LIMIT
            ProcessExitRecorder.REASON_LOW_MEMORY -> CrashReportKind.LOW_MEMORY.takeIf { wasVisible }
            ProcessExitRecorder.REASON_OTHER -> CrashReportKind.MEMORY_LIMIT.takeIf {
                wasVisible && ProcessExitRecorder.isMemoryLimiterKill(exit.description)
            }
            else -> null
        }
    }

    /** A GitHub issue body, in English for the tracker, with only what triage needs. */
    fun issueBody(notice: CrashReportNotice, device: CrashReportDevice): String {
        val at = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(Date(notice.occurredAtEpochMs))
        val what = when (notice.kind) {
            CrashReportKind.CRASH -> "ClearCut closed unexpectedly"
            CrashReportKind.NOT_RESPONDING -> "ClearCut stopped responding and Android closed it"
            CrashReportKind.LOW_MEMORY -> "Android closed ClearCut while the phone was low on memory"
            CrashReportKind.MEMORY_LIMIT -> "Android closed ClearCut for going over its memory limit"
            CrashReportKind.RESOURCE_LIMIT -> "Android closed ClearCut for using too many system resources"
        }
        return buildString {
            appendLine("### What happened")
            appendLine("$what (${notice.detail}) at $at UTC.")
            appendLine()
            appendLine("### What I was doing")
            appendLine("(Describe what you were doing just before it happened.)")
            appendLine()
            appendLine("### Device")
            appendLine("- ClearCut: ${device.appVersion}")
            if (notice.appVersion != null && notice.appVersion != device.appVersion) {
                appendLine("- Version it happened in: ${notice.appVersion}")
            }
            appendLine("- Device: ${device.manufacturer} ${device.model}".trimEnd())
            appendLine("- Android: ${device.androidRelease} (API ${device.sdkInt})")
            appendLine("- ABI: ${device.abi}")
            notice.nativeStack?.let { stack ->
                appendLine()
                appendLine("### Native crash")
                appendLine("```")
                appendLine(stack)
                appendLine("```")
            }
        }
    }

    fun reportFileName(notice: CrashReportNotice): String =
        "ClearCut-report-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date(notice.occurredAtEpochMs)) + ".zip"
}

@Composable
internal fun CrashReportBanner(
    notice: CrashReportNotice,
    saving: Boolean,
    onSaveReport: () -> Unit,
    onCopySummary: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalClearCutColors.current
    val context = LocalContext.current
    val at = DateUtils.formatDateTime(
        context,
        notice.occurredAtEpochMs,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH
    )
    val title = stringResource(
        when (notice.kind) {
            CrashReportKind.CRASH -> R.string.crash_notice_crash
            CrashReportKind.NOT_RESPONDING -> R.string.crash_notice_not_responding
            CrashReportKind.LOW_MEMORY -> R.string.crash_notice_low_memory
            CrashReportKind.MEMORY_LIMIT -> R.string.crash_notice_memory_limit
            CrashReportKind.RESOURCE_LIMIT -> R.string.crash_notice_resource_limit
        },
        at
    )
    Surface(
        modifier = modifier
            .testTag(ClearCutTestTags.CRASH_REPORT_BANNER)
            .semantics { liveRegion = LiveRegionMode.Polite },
        color = colors.panelHighest,
        shape = RoundedCornerShape(Radius.lg),
        border = BorderStroke(1.dp, ClearCutAccents.Peach.copy(alpha = 0.32f))
    ) {
        Column(
            modifier = Modifier.padding(Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(Spacing.md)
            ) {
                Icon(
                    imageVector = Icons.Default.ErrorOutline,
                    contentDescription = null,
                    tint = ClearCutAccents.Peach,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(22.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        color = colors.text,
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = stringResource(R.string.crash_notice_body),
                        color = colors.subtext,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                ClearCutChromeIconButton(
                    icon = Icons.Default.Close,
                    contentDescription = stringResource(R.string.crash_notice_dismiss),
                    onClick = onDismiss,
                    modifier = Modifier.testTag(ClearCutTestTags.CRASH_REPORT_DISMISS)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                ClearCutSecondaryButton(
                    text = stringResource(R.string.crash_notice_save_report),
                    onClick = onSaveReport,
                    icon = Icons.Default.Download,
                    enabled = !saving,
                    modifier = Modifier
                        .weight(1f)
                        .testTag(ClearCutTestTags.CRASH_REPORT_SAVE)
                )
                ClearCutSecondaryButton(
                    text = stringResource(R.string.crash_notice_copy_summary),
                    onClick = onCopySummary,
                    icon = Icons.Default.ContentCopy,
                    modifier = Modifier
                        .weight(1f)
                        .testTag(ClearCutTestTags.CRASH_REPORT_COPY)
                )
            }
        }
    }
}
