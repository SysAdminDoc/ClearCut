package com.novacut.editor.ui.editor

import com.novacut.editor.R
import com.novacut.editor.engine.VideoEngine

/** The two lines a terminal export failure must produce: the cause, then the fix. */
internal data class ExportFailureCopy(
    @androidx.annotation.StringRes val messageRes: Int,
    @androidx.annotation.StringRes val remediationRes: Int,
)

/**
 * Every terminal export failure maps to its own pair of strings. Seven distinct
 * failures used to collapse into one "export failed" sentence with no remediation,
 * which left the user with nothing to act on and the triager with nothing to read.
 */
internal fun exportFailureCopyFor(cause: VideoEngine.ExportFailureCause?): ExportFailureCopy =
    when (cause) {
        VideoEngine.ExportFailureCause.SETUP_FAILED -> ExportFailureCopy(
            R.string.export_failure_setup, R.string.export_failure_setup_fix
        )
        VideoEngine.ExportFailureCause.ENCODER_FAILED -> ExportFailureCopy(
            R.string.export_failure_encoder, R.string.export_failure_encoder_fix
        )
        VideoEngine.ExportFailureCause.EMPTY_OUTPUT -> ExportFailureCopy(
            R.string.export_failure_empty_output, R.string.export_failure_empty_output_fix
        )
        VideoEngine.ExportFailureCause.VERIFICATION_FAILED -> ExportFailureCopy(
            R.string.export_failure_verification, R.string.export_failure_verification_fix
        )
        VideoEngine.ExportFailureCause.STALLED -> ExportFailureCopy(
            R.string.export_failure_stalled, R.string.export_failure_stalled_fix
        )
        VideoEngine.ExportFailureCause.SERVICE_TIMEOUT -> ExportFailureCopy(
            R.string.export_failure_service_timeout, R.string.export_failure_service_timeout_fix
        )
        VideoEngine.ExportFailureCause.STORAGE -> ExportFailureCopy(
            R.string.export_failure_storage, R.string.export_failure_storage_fix
        )
        VideoEngine.ExportFailureCause.AUDIO_ENCODE_FAILED -> ExportFailureCopy(
            R.string.export_failure_audio_encode, R.string.export_failure_audio_encode_fix
        )
        VideoEngine.ExportFailureCause.MIXED_RENDER_FAILED -> ExportFailureCopy(
            R.string.export_failure_mixed_render, R.string.export_failure_mixed_render_fix
        )
        VideoEngine.ExportFailureCause.SUBTITLE_BURN_IN_FAILED -> ExportFailureCopy(
            R.string.export_failure_subtitle_burn, R.string.export_failure_subtitle_burn_fix
        )
        VideoEngine.ExportFailureCause.STAGE_REFUSED -> ExportFailureCopy(
            R.string.export_failure_stage_refused, R.string.export_failure_stage_refused_fix
        )
        VideoEngine.ExportFailureCause.GPU_EFFECT_DEGRADED -> ExportFailureCopy(
            R.string.export_failure_gpu_degraded, R.string.export_failure_gpu_degraded_fix
        )
        VideoEngine.ExportFailureCause.GRAPHICS_UNSUPPORTED -> ExportFailureCopy(
            R.string.export_failure_graphics, R.string.export_failure_graphics_fix
        )
        VideoEngine.ExportFailureCause.UNKNOWN, null -> ExportFailureCopy(
            R.string.export_video_failed_message, R.string.export_failure_unknown_fix
        )
    }
