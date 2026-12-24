package com.novacut.editor.ui.editor

import com.novacut.editor.R
import com.novacut.editor.engine.TimelineExchangeEngine
import com.novacut.editor.engine.TimelineExchangeValidator
import com.novacut.editor.engine.TimelineExportCoordinator
import com.novacut.editor.model.AspectRatio
import com.novacut.editor.model.Project
import com.novacut.editor.model.TimelineTimebase
import com.novacut.editor.model.Track
import com.novacut.editor.model.TrackType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TimelineExportFlowTest {

    private val text: (Int, Array<out Any>) -> String = { id, args -> "$id(${args.joinToString()})" }

    private fun report(vararg issues: TimelineExchangeValidator.Issue) = TimelineExchangeValidator.Report(
        format = TimelineExchangeEngine.TimelineExchangeFormat.FCPXML,
        direction = TimelineExchangeValidator.Direction.EXPORT,
        issues = issues.toList(),
    )

    @Test
    fun aWrittenFileAlwaysOpensTheReportWithWhatSharingNeeds() {
        val file = File("exports/Beach day.fcpxml")
        val outcome = timelineExportOutcome(
            TimelineExportCoordinator.Result(TimelineExportCoordinator.Format.FCPXML, report(), file),
            text,
        )

        assertTrue(outcome.feedback.succeeded)
        assertEquals("${R.string.timeline_export_done_title}(Final Cut Pro XML)", outcome.feedback.title)
        assertEquals(file.absolutePath, outcome.feedback.outputPath)
        assertEquals("application/xml", outcome.feedback.mimeType)
        assertNull(outcome.toast)
    }

    @Test
    fun aBlockedExportNamesTheFirstProblemAndOffersNoFile() {
        val issue = TimelineExchangeValidator.Issue(TimelineExchangeValidator.Severity.ERROR, "Track 1", "No clips")
        val outcome = timelineExportOutcome(
            TimelineExportCoordinator.Result(TimelineExportCoordinator.Format.EDL, report(issue)),
            text,
        )

        assertFalse(outcome.feedback.succeeded)
        assertNull(outcome.feedback.outputPath)
        assertEquals("${R.string.vm_edl_blocked_toast}(Track 1, No clips)", outcome.toast)
    }

    @Test
    fun aVerticalProjectExportsAVerticalFcpxmlSequence() {
        val state = EditorState(project = Project(aspectRatio = AspectRatio.RATIO_9_16))
        val request = timelineExportRequest(state, TimelineExportCoordinator.Format.FCPXML, File("exports"))
        assertEquals(1080 to 1920, request.frameSize)

        val xml = TimelineExchangeEngine(null).exportToFcpxml(
            tracks = listOf(Track(type = TrackType.VIDEO, index = 0)),
            projectName = "Vertical",
            timebase = TimelineTimebase(30),
            width = request.frameSize.first,
            height = request.frameSize.second,
        )
        assertTrue(xml.contains("width=\"1080\" height=\"1920\""))
    }
}
