package com.novacut.editor.ui.editor

import com.novacut.editor.R
import com.novacut.editor.engine.TimelineExchangeValidator
import com.novacut.editor.engine.TimelineExportCoordinator
import java.io.File

data class TimelineExchangeFeedback(
    val succeeded: Boolean,
    val title: String,
    val body: String,
    val outputFileName: String?,
    val report: TimelineExchangeValidator.Report,
    /** The written file, so the report can offer to share it off the phone. */
    val outputPath: String? = null,
    val mimeType: String? = null,
)

/** What a finished timeline export shows: the report dialog, and a toast when one is still wanted. */
internal data class TimelineExportOutcome(
    val feedback: TimelineExchangeFeedback,
    val toast: String?,
)

/** The editor's current timeline as an export request, at the project's own rate and frame size. */
internal fun timelineExportRequest(
    state: EditorState,
    format: TimelineExportCoordinator.Format,
    outputDirectory: File,
): TimelineExportCoordinator.Request = TimelineExportCoordinator.Request(
    format = format,
    tracks = state.tracks,
    textOverlays = state.textOverlays,
    projectName = state.project.name,
    frameRate = state.exportConfig.frameRate,
    outputDirectory = outputDirectory,
    timelineMarkers = state.timelineMarkers,
    timebase = state.project.timelineTimebase,
    frameSize = state.project.resolution.forAspect(state.project.aspectRatio),
)

/**
 * Turns a timeline export result into localized feedback. A written file always gets the
 * report, since its Share button is the only easy way to get the file off the phone.
 */
internal fun timelineExportOutcome(
    result: TimelineExportCoordinator.Result,
    text: (Int, Array<out Any>) -> String,
): TimelineExportOutcome {
    val name = result.report.format.displayName
    val file = result.outputFile
    if (result.blocked || file == null) {
        val first = result.report.errors.firstOrNull()
        return TimelineExportOutcome(
            feedback = TimelineExchangeFeedback(
                succeeded = false,
                title = text(R.string.timeline_export_blocked_title, arrayOf(name)),
                body = text(R.string.timeline_export_blocked_body, emptyArray()),
                outputFileName = null,
                report = result.report,
            ),
            toast = first?.let { text(blockedToast(result.format), arrayOf(it.path, it.message)) },
        )
    }
    val withNotes = result.report.issues.isNotEmpty()
    return TimelineExportOutcome(
        feedback = TimelineExchangeFeedback(
            succeeded = true,
            title = text(
                if (withNotes) R.string.timeline_export_notes_title else R.string.timeline_export_done_title,
                arrayOf(name),
            ),
            body = text(
                if (withNotes) R.string.timeline_export_notes_body else R.string.timeline_export_done_body,
                emptyArray(),
            ),
            outputFileName = file.name,
            report = result.report,
            outputPath = file.absolutePath,
            mimeType = result.format.mimeType,
        ),
        toast = null,
    )
}

internal fun timelineExportFailedToast(format: TimelineExportCoordinator.Format): Int = when (format) {
    TimelineExportCoordinator.Format.OTIO -> R.string.editor_otio_export_failed_toast
    TimelineExportCoordinator.Format.FCPXML -> R.string.editor_fcpxml_export_failed_toast
    TimelineExportCoordinator.Format.EDL -> R.string.editor_edl_export_failed_toast
    TimelineExportCoordinator.Format.EDIT_DECISION_JSON -> R.string.editor_edit_decision_json_export_failed_toast
}

private fun blockedToast(format: TimelineExportCoordinator.Format): Int = when (format) {
    TimelineExportCoordinator.Format.OTIO -> R.string.vm_otio_blocked_toast
    TimelineExportCoordinator.Format.FCPXML -> R.string.vm_fcpxml_blocked_toast
    TimelineExportCoordinator.Format.EDL -> R.string.vm_edl_blocked_toast
    TimelineExportCoordinator.Format.EDIT_DECISION_JSON -> R.string.vm_edit_decision_json_blocked_toast
}
