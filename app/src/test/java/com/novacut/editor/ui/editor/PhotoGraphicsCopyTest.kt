package com.novacut.editor.ui.editor

import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlUtil
import androidx.media3.transformer.ExportException
import com.novacut.editor.R
import com.novacut.editor.engine.ExportRemediation
import com.novacut.editor.engine.GraphicsCapability
import com.novacut.editor.engine.VideoEngine
import com.novacut.editor.engine.exportFailurePhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoGraphicsCopyTest {

    // What a GLES 2-only GPU throws when Media3's ImageRenderer asks for an ES 3 config.
    private fun missingEs3Export(): ExportException = ExportException.createForAssetLoader(
        VideoFrameProcessingException(GlUtil.GlException("eglChooseConfig failed.")),
        ExportException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED,
    )

    @Test
    fun aMissingEs3ContextBlamesTheDeviceNotTheFile() {
        assertTrue(GraphicsCapability.isMissingEs3Context(missingEs3Export(), deviceSupportsEs3 = true))
        assertEquals(
            R.string.vm_preview_graphics_unsupported_toast,
            previewFailureToastRes(missingEs3Export(), deviceSupportsEs3 = true),
        )

        val badFile = ExportException.createForAssetLoader(
            IllegalStateException("Decoder init failed"),
            ExportException.ERROR_CODE_DECODER_INIT_FAILED,
        )
        assertFalse(GraphicsCapability.isMissingEs3Context(badFile, deviceSupportsEs3 = false))
        assertEquals(R.string.vm_preview_playback_failed_toast, previewFailureToastRes(badFile, deviceSupportsEs3 = true))

        // Any other GL failure counts only on a device that reports no ES 3.
        val drawFailure = VideoFrameProcessingException(GlUtil.GlException("glDrawArrays error"))
        assertFalse(GraphicsCapability.isMissingEs3Context(drawFailure, deviceSupportsEs3 = true))
        assertTrue(GraphicsCapability.isMissingEs3Context(drawFailure, deviceSupportsEs3 = false))
        assertTrue(GraphicsCapability.supportsEs3(0x30002))
        assertFalse(GraphicsCapability.supportsEs3(0x20000))
    }

    @Test
    fun aGraphicsExportFailureGetsItsOwnCopyAndAdvice() {
        val copy = exportFailureCopyFor(VideoEngine.ExportFailureCause.GRAPHICS_UNSUPPORTED)
        assertEquals(R.string.export_failure_graphics, copy.messageRes)
        assertEquals(R.string.export_failure_graphics_fix, copy.remediationRes)

        // Media3 files it under frame processing, which would otherwise say "turn off the effects".
        val phase = exportFailurePhase(missingEs3Export(), VideoEngine.ExportFailureCause.GRAPHICS_UNSUPPORTED)
        assertEquals("graphics", phase)
        val advice = ExportRemediation.forPhase(phase, hdrRequested = false, streamCopyAttempted = false)
        assertNotEquals(ExportRemediation.UNKNOWN, advice)
        assertTrue(advice.contains("photos"))
    }

    @Test
    fun thePhotoNoticeShowsOnceAndOnlyWithoutEs3() {
        assertTrue(PhotoGraphicsNotice.shouldShow(addedPhoto = true, deviceSupportsEs3 = false, alreadyShown = false))
        assertFalse(PhotoGraphicsNotice.shouldShow(addedPhoto = true, deviceSupportsEs3 = false, alreadyShown = true))
        assertFalse(PhotoGraphicsNotice.shouldShow(addedPhoto = true, deviceSupportsEs3 = true, alreadyShown = false))
        assertFalse(PhotoGraphicsNotice.shouldShow(addedPhoto = false, deviceSupportsEs3 = false, alreadyShown = false))
    }
}
