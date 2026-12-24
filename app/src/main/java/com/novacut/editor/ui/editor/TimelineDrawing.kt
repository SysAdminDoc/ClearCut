package com.novacut.editor.ui.editor

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import com.novacut.editor.model.Clip
import com.novacut.editor.model.Keyframe
import com.novacut.editor.model.KeyframeProperty

internal fun DrawScope.drawTimeRuler(
    scrollOffsetMs: Long,
    pixelsPerMs: Float,
    width: Float,
    height: Float,
    textMeasurer: TextMeasurer,
    labelColor: Color,
    majorTickColor: Color,
    minorTickColor: Color,
) {
    if (pixelsPerMs <= 0f || !pixelsPerMs.isFinite() || width <= 0f) return
    val intervalMs = when {
        pixelsPerMs > 0.5f -> 1000L
        pixelsPerMs > 0.1f -> 5000L
        pixelsPerMs > 0.02f -> 10000L
        else -> 30000L
    }

    val startMs = (scrollOffsetMs / intervalMs) * intervalMs
    var currentMs = startMs
    val labelStyle = TextStyle(
        color = labelColor,
        fontSize = 9.sp
    )

    while (true) {
        val x = (currentMs - scrollOffsetMs) * pixelsPerMs
        if (x > width) break

        if (x >= 0) {
            val isMajor = currentMs % (intervalMs * 5) == 0L
            val tickHeight = if (isMajor) height * 0.4f else height * 0.25f

            drawLine(
                color = if (isMajor) majorTickColor else minorTickColor,
                start = Offset(x, height - tickHeight),
                end = Offset(x, height),
                strokeWidth = if (isMajor) 1.5f else 0.5f
            )

            if (isMajor) {
                val totalSeconds = (currentMs / 1000).toInt()
                val min = totalSeconds / 60
                val sec = totalSeconds % 60
                val label = if (min > 0) "$min:${"%02d".format(sec)}" else "${sec}s"
                val measured = textMeasurer.measure(label, labelStyle)
                drawText(
                    textLayoutResult = measured,
                    topLeft = Offset(x - measured.size.width / 2f, 1f)
                )
            }
        }
        currentMs += intervalMs
    }
}

/**
 * The canvas may show a slice of a much wider clip: [hiddenStartPx] and [hiddenEndPx]
 * are the parts beyond its edges, and only the bars inside it are drawn.
 */
internal fun DrawScope.drawTimelineWaveform(
    samples: List<Float>,
    color: Color,
    hiddenStartPx: Float = 0f,
    hiddenEndPx: Float = 0f,
) {
    if (samples.isEmpty()) return
    val steps = ((size.width + hiddenStartPx + hiddenEndPx) / 3f).toInt().coerceAtLeast(1)
    val samplesPerStep = samples.size.toFloat() / steps
    val centerY = size.height / 2f
    val maxAmp = size.height * 0.45f
    val firstStep = (hiddenStartPx / 3f).toInt().coerceIn(0, steps - 1)
    val lastStep = ((hiddenStartPx + size.width) / 3f).toInt().coerceIn(firstStep, steps - 1)

    for (i in firstStep..lastStep) {
        val sampleIndex = (i * samplesPerStep).toInt().coerceIn(0, samples.size - 1)
        val raw = samples[sampleIndex]
        val amplitude = if (raw.isFinite()) raw.coerceIn(0f, 1f) else 0f
        val barH = (amplitude * maxAmp).coerceAtLeast(1f)
        val x = i * 3f - hiddenStartPx

        drawLine(
            color = color.copy(alpha = 0.7f),
            start = Offset(x, centerY - barH),
            end = Offset(x, centerY + barH),
            strokeWidth = 2f
        )
    }
}

/**
 * Center-crops each thumbnail into its even share of the clip's width, as
 * ContentScale.Crop would, drawing only the ones inside this slice of the clip.
 */
internal fun DrawScope.drawTimelineThumbnails(frames: List<Bitmap>, hiddenStartPx: Float, hiddenEndPx: Float) {
    val clipWidthPx = size.width + hiddenStartPx + hiddenEndPx
    val range = visibleThumbnailRange(frames.size, clipWidthPx, hiddenStartPx, size.width)
    if (range.isEmpty()) return
    val slotPx = clipWidthPx / frames.size
    for (i in range) {
        val image = frames[i].asImageBitmap()
        if (image.width <= 0 || image.height <= 0) continue
        val left = (i * slotPx - hiddenStartPx).toInt()
        val right = ((i + 1) * slotPx - hiddenStartPx).toInt()
        val scale = maxOf(slotPx / image.width, size.height / image.height)
        val srcWidth = (slotPx / scale).toInt().coerceIn(1, image.width)
        val srcHeight = (size.height / scale).toInt().coerceIn(1, image.height)
        drawImage(
            image = image,
            srcOffset = IntOffset((image.width - srcWidth) / 2, (image.height - srcHeight) / 2),
            srcSize = IntSize(srcWidth, srcHeight),
            dstOffset = IntOffset(left, 0),
            dstSize = IntSize((right - left).coerceAtLeast(1), size.height.toInt()),
        )
    }
}

internal fun volumeKeyframesSorted(clip: Clip): List<Keyframe> =
    clip.keyframes
        .filter { it.property == KeyframeProperty.VOLUME }
        .sortedBy { it.timeOffsetMs }

internal fun DrawScope.drawTimelineWaveformPlaceholder(color: Color) {
    val steps = (size.width / 4f).toInt().coerceAtLeast(1)
    val centerY = size.height / 2f
    for (i in 0 until steps) {
        val x = i * 4f
        val amplitude = (kotlin.math.sin(i * 0.7) * 0.3 + 0.4).toFloat()
        val barH = (amplitude * size.height * 0.45f).coerceAtLeast(1f)
        drawLine(
            color = color.copy(alpha = 0.4f),
            start = Offset(x, centerY - barH),
            end = Offset(x, centerY + barH),
            strokeWidth = 2f
        )
    }
}
