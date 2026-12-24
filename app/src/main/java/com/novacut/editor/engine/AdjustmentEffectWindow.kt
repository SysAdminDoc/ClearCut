package com.novacut.editor.engine

import android.graphics.Matrix
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.RgbMatrix
import com.novacut.editor.engine.segmentation.SegmentationGlEffect

/**
 * The part of a media clip an adjustment clip covers, in microseconds from the media clip's
 * own start (the clock text and image overlays use). Null when it covers the whole clip, so
 * the effect can apply as is.
 */
internal fun adjustmentWindowUs(
    clipStartMs: Long,
    clipDurationMs: Long,
    adjustmentStartMs: Long,
    adjustmentEndMs: Long,
): LongRange? {
    val startMs = (adjustmentStartMs - clipStartMs).coerceAtLeast(0L)
    val endMs = (adjustmentEndMs - clipStartMs).coerceAtMost(clipDurationMs)
    if (startMs <= 0L && endMs >= clipDurationMs) return null
    return (startMs * 1_000L) until (endMs * 1_000L)
}

private val IDENTITY_RGB_MATRIX = floatArrayOf(
    1f, 0f, 0f, 0f,
    0f, 1f, 0f, 0f,
    0f, 0f, 1f, 0f,
    0f, 0f, 0f, 1f,
)

/**
 * [effect] applied only to frames whose presentation time falls in [window]; other frames pass
 * through. Every effect an adjustment clip can build supports this. Null for an effect type
 * that doesn't, which then stays off that clip rather than spilling past the adjustment clip.
 */
@UnstableApi
internal fun limitEffectToWindow(
    effect: androidx.media3.common.Effect,
    window: LongRange,
): androidx.media3.common.Effect? = when (effect) {
    is ShaderEffect -> effect.limitedTo(window)
    is SegmentationGlEffect -> effect.limitedTo(window)
    is RgbMatrix -> RgbMatrix { presentationTimeUs, useHdr ->
        if (presentationTimeUs in window) effect.getMatrix(presentationTimeUs, useHdr) else IDENTITY_RGB_MATRIX.copyOf()
    }
    is MatrixTransformation -> object : MatrixTransformation {
        override fun configure(inputWidth: Int, inputHeight: Int): Size = effect.configure(inputWidth, inputHeight)
        override fun getMatrix(presentationTimeUs: Long): Matrix =
            if (presentationTimeUs in window) effect.getMatrix(presentationTimeUs) else Matrix()
    }
    else -> null
}
