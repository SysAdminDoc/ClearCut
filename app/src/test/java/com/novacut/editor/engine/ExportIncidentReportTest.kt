package com.novacut.editor.engine

import androidx.media3.transformer.ExportException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Export failed" is not a report. Every failure a user can copy out must name
 * the stage, the codec, the device, the clip (redacted), and what to do next.
 */
class ExportIncidentReportTest {

    @Test
    fun theCopyableReportNamesStageCodecDeviceAssetAndRemediation() {
        val report = bundle(
            failedPhase = "reverse-render",
            subjectAssetId = RedactedLog.assetId("content://media/1"),
        ).toCopyableReport()

        assertTrue(report.contains("stage: reverse-render"))
        assertTrue(report.contains("codec: H.265"))
        assertTrue(report.contains("device: Pixel Test"))
        assertTrue(report.contains("clip: asset#"))
        assertTrue(report.contains("what to try:"))
        assertTrue(report.contains("Shorten the reversed clip"))
    }

    @Test
    fun theReportNeverCarriesARawPath() {
        val report = bundle(
            failedPhase = "encoder",
            subjectAssetId = RedactedLog.path("/storage/emulated/0/DCIM/private.mp4"),
        ).toCopyableReport()

        assertFalse(report.contains("private.mp4"))
        assertFalse(report.contains("DCIM"))
    }

    @Test
    fun everyStageMapsToConcreteGuidance() {
        val phases = listOf("reverse-render", "storage", "subtitle-burn", "audio-encoder", "encoder", "setup")
        for (phase in phases) {
            val guidance = ExportRemediation.forPhase(phase, hdrRequested = false, streamCopyAttempted = false)
            assertTrue("$phase must have specific guidance", guidance.isNotBlank())
            assertFalse("$phase fell through to the generic message", guidance == ExportRemediation.UNKNOWN)
        }
    }

    @Test
    fun encoderGuidanceAdaptsToWhatWasRequested() {
        val hdr = ExportRemediation.forPhase("encoder", hdrRequested = true, streamCopyAttempted = false)
        val streamCopy = ExportRemediation.forPhase("encoder", hdrRequested = false, streamCopyAttempted = true)
        val plain = ExportRemediation.forPhase("encoder", hdrRequested = false, streamCopyAttempted = false)

        assertTrue(hdr.contains("HDR"))
        assertTrue(streamCopy.contains("stream-copy"))
        assertTrue(plain.contains("H.264"))
    }

    @Test
    fun anEncoderFailureOnH264DoesNotSuggestSwitchingToH264() {
        val guidance = ExportRemediation.forPhase(
            "encoder",
            hdrRequested = false,
            streamCopyAttempted = false,
            codecLabel = "H.264",
        )

        assertFalse(guidance.contains("H.264"))
        assertTrue(guidance.contains("lower resolution"))
    }

    @Test
    fun aMedia3FailureIsNamedByItsErrorCodeAndFiledUnderItsStage() {
        val cases = mapOf(
            ExportException.ERROR_CODE_IO_FILE_NOT_FOUND to "source",
            ExportException.ERROR_CODE_DECODER_INIT_FAILED to "decoder",
            ExportException.ERROR_CODE_ENCODER_INIT_FAILED to "encoder",
            ExportException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED to "video-effects",
            ExportException.ERROR_CODE_AUDIO_PROCESSING_FAILED to "audio-processing",
            ExportException.ERROR_CODE_MUXING_FAILED to "muxer",
        )
        for ((code, phase) in cases) {
            val error = ExportException.createForAssetLoader(IllegalStateException("boom"), code)
            assertEquals(phase, exportFailurePhase(error))
            assertEquals("ExportException ${ExportException.getErrorCodeName(code)}", exportErrorName(error))
            assertFalse(
                "$phase fell through to the generic message",
                ExportRemediation.forPhase(phase, hdrRequested = false, streamCopyAttempted = false) ==
                    ExportRemediation.UNKNOWN,
            )
        }
    }

    @Test
    fun aFailureBeforeAnyEncodedFrameIsASetupFailureNotAnEncoderFailure() {
        // #54: a photo export threw IllegalStateException from Media3's image loader
        // 63 ms in, and the report blamed the encoder and suggested a lower resolution.
        val plain = IllegalStateException("Image asset loader failed")
        assertEquals(
            "setup",
            exportFailurePhase(plain, VideoEngine.ExportFailureCause.SETUP_FAILED, encodedAnything = false),
        )
        assertEquals("setup", exportFailurePhase(plain, cause = null, encodedAnything = false))

        val unspecified = ExportException.createForAssetLoader(plain, ExportException.ERROR_CODE_UNSPECIFIED)
        assertEquals("setup", exportFailurePhase(unspecified, encodedAnything = false))
        assertEquals("encoder", exportFailurePhase(unspecified, encodedAnything = true))

        assertEquals(
            "muxer",
            exportFailurePhase(IllegalStateException("Empty output file"), VideoEngine.ExportFailureCause.EMPTY_OUTPUT),
        )

        val photos = ExportRemediation.forPhase("setup", hdrRequested = false, streamCopyAttempted = false, stillImageCount = 3)
        val noPhotos = ExportRemediation.forPhase("setup", hdrRequested = false, streamCopyAttempted = false)
        assertTrue(photos.contains("photo"))
        assertFalse(noPhotos.contains("photo"))
        for (advice in listOf(photos, noPhotos)) {
            assertFalse(advice.contains("lower resolution"))
            assertFalse(advice.contains("relink"))
        }
    }

    @Test
    fun aFailedOutputCheckIsItsOwnStageNotAnEncoderFailure() {
        val error = ExportVerificationException(
            ExportVerificationResult(valid = false, reason = "Video width mismatch (requested 852, actual 128)")
        )

        assertEquals("output-check", exportFailurePhase(error))
        assertEquals("ExportVerificationException", exportErrorName(error))
    }

    @Test
    fun anUnknownStageStillTellsTheUserSomething() {
        val guidance = ExportRemediation.forPhase("something-new", hdrRequested = false, streamCopyAttempted = false)

        assertEquals(ExportRemediation.UNKNOWN, guidance)
        assertTrue(guidance.isNotBlank())
    }

    @Test
    fun aReportWithoutASubjectOmitsTheClipLineRatherThanPrintingNull() {
        val report = bundle(failedPhase = "encoder", subjectAssetId = null).toCopyableReport()

        assertFalse(report.contains("clip:"))
        assertFalse(report.contains("null"))
    }

    private fun bundle(failedPhase: String, subjectAssetId: String?) = ExportIncidentBundle(
        id = "0123456789abcdef",
        appVersion = "3.77.0",
        deviceModel = "Pixel Test",
        androidSdk = 36,
        projectId = "project-1",
        projectName = "Test",
        failedPhase = failedPhase,
        errorClass = "IllegalStateException",
        errorMessage = "encoder rejected the format",
        encoderPath = "hardware: c2.test.hevc",
        codecLabel = "H.265",
        resolutionLabel = "4K",
        frameRate = 30,
        exportAudioOnly = false,
        hdrRequested = false,
        streamCopyAttempted = false,
        timelineDurationMs = 120_000L,
        elapsedMs = 4_200L,
        progressSamples = listOf(0f, 0.2f),
        mediaWarningCount = 1,
        mediaBlockingCount = 0,
        mediaHealthSummary = "3 refs, 1 warnings, 0 blocking",
        timestampEpochMs = 1_753_800_000_000L,
        subjectAssetId = subjectAssetId,
        remediation = ExportRemediation.forPhase(failedPhase, hdrRequested = false, streamCopyAttempted = false),
    )
}
