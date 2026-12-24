package com.novacut.editor.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.style.ForegroundColorSpan
import android.text.style.MetricAffectingSpan
import android.text.style.RelativeSizeSpan
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import com.novacut.editor.model.Caption
import kotlin.math.ceil

/**
 * Draws one lane of Captions-panel captions into the exported picture, styled by
 * [CaptionFramePlanner] exactly as the preview draws them.
 *
 * Extending Media3's [androidx.media3.effect.TextOverlay] keeps captions on Media3's
 * text path, which stays HDR with one sampler; the bitmap itself is drawn here so the
 * caption can wrap, sit on a rounded bar and keep its shadow inside the texture.
 *
 * Caption times are relative to the clip this overlay is attached to, the same clock
 * [ExportTextOverlay] uses.
 */
@UnstableApi
internal class ExportCaptionOverlay(
    private val captions: List<Caption>,
) : androidx.media3.effect.TextOverlay() {

    private var frameWidth = 1_920
    private var frameHeight = 1_080
    private var lastFrame: CaptionFramePlanner.Frame? = null
    private var lastBitmap: Bitmap? = null
    private val blank: Bitmap by lazy { Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888) }

    override fun configure(videoSize: Size) {
        if (videoSize.width > 0 && videoSize.height > 0 &&
            (videoSize.width != frameWidth || videoSize.height != frameHeight)
        ) {
            frameWidth = videoSize.width
            frameHeight = videoSize.height
            lastFrame = null
            lastBitmap = null
        }
    }

    private fun frameAt(presentationTimeUs: Long): CaptionFramePlanner.Frame? {
        val timeMs = presentationTimeUs / 1_000L
        val caption = captions.lastOrNull { timeMs in it.startTimeMs..it.endTimeMs } ?: return null
        return CaptionFramePlanner.frameAt(caption, timeMs)
    }

    override fun getText(presentationTimeUs: Long): SpannableString =
        SpannableString(frameAt(presentationTimeUs)?.text.orEmpty())

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        val frame = frameAt(presentationTimeUs) ?: return blank
        lastBitmap?.takeIf { frame == lastFrame }?.let { return it }
        val bitmap = CaptionBitmapRenderer.render(frame, frameWidth, frameHeight)?.let(::straightAlphaReplacement) ?: blank
        lastFrame = frame
        lastBitmap = bitmap
        return bitmap
    }

    override fun getVertexTransformation(presentationTimeUs: Long): FloatArray {
        val frame = frameAt(presentationTimeUs) ?: return OFFSCREEN
        val bitmapHeight = getBitmap(presentationTimeUs).height.toFloat()
        val height = frameHeight.toFloat()
        val liftPx = frame.liftEm * frame.fontSize * height / CaptionFramePlanner.REFERENCE_HEIGHT
        val ty = CaptionBitmapRenderer.centerNdcY(frame.positionY, bitmapHeight, height, liftPx)
        if (!ty.isFinite()) return OFFSCREEN
        return floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, ty, 0f, 1f,
        )
    }

    private companion object {
        val OFFSCREEN = floatArrayOf(
            0f, 0f, 0f, 0f,
            0f, 0f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 0f, 0f, 1f,
        )
    }
}

internal object CaptionBitmapRenderer {
    /**
     * Where the caption's center sits in normalized device coordinates. The preview
     * places the caption box with a bias alignment, so a caption at 0.85 keeps its whole
     * box inside the frame instead of centering on that line.
     */
    fun centerNdcY(positionY: Float, boxHeight: Float, frameHeight: Float, liftPx: Float): Float {
        if (frameHeight <= 0f) return Float.NaN
        val centerPx = (frameHeight - boxHeight) * positionY.coerceIn(0f, 1f) + boxHeight / 2f - liftPx
        return 1f - 2f * centerPx / frameHeight
    }

    fun render(frame: CaptionFramePlanner.Frame, frameWidth: Int, frameHeight: Int): Bitmap? {
        val text = frame.text
        if (text.isEmpty() || frameWidth <= 0 || frameHeight <= 0) return null
        val scale = frameHeight / CaptionFramePlanner.REFERENCE_HEIGHT
        val fontPx = (frame.fontSize * scale).coerceAtLeast(1f)
        val base = Typeface.create(
            CaptionFontFallbackPolicy.familyNameForText(previewFamily(frame.fontFamily), text),
            Typeface.NORMAL,
        )
        val spannable = SpannableString(text)
        var start = 0
        for (run in frame.runs) {
            val end = start + run.text.length
            if (end > start) {
                spannable.setSpan(
                    ForegroundColorSpan(CaptionFramePlanner.argb(run.color, run.alpha)),
                    start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
                spannable.setSpan(WeightSpan(weighted(base, run.weight)), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (run.sizeScale != 1f) {
                    spannable.setSpan(RelativeSizeSpan(run.sizeScale), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            start = end
        }
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = fontPx
            typeface = base
        }
        var shadowMargin = 0f
        frame.shadow?.let { shadow ->
            val blur = (shadow.blur * scale).coerceAtLeast(0.5f)
            val offset = shadow.offset * scale
            paint.setShadowLayer(blur, offset, offset, CaptionFramePlanner.argb(shadow.color, shadow.alpha))
            shadowMargin = ceil(blur + offset)
        }
        val padX = if (frame.background != null) CaptionFramePlanner.BAR_PADDING_X_EM * fontPx else 0f
        val padY = if (frame.background != null) CaptionFramePlanner.BAR_PADDING_Y_EM * fontPx else 0f
        val maxWidth = (frameWidth * (1f - 2f * CaptionFramePlanner.SIDE_MARGIN_FRACTION) - 2f * padX)
            .toInt().coerceAtLeast(1)
        val direction = if (BidiTextPolicy.baseDirection(text) == BidiTextPolicy.Direction.RTL) {
            TextDirectionHeuristics.RTL
        } else {
            TextDirectionHeuristics.LTR
        }
        fun layout(width: Int): StaticLayout =
            StaticLayout.Builder.obtain(spannable, 0, spannable.length, paint, width)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setTextDirection(direction)
                .setIncludePad(true)
                .build()
        val desired = ceil(Layout.getDesiredWidth(spannable, paint)).toInt().coerceIn(1, maxWidth)
        var staticLayout = layout(desired)
        val widest = (0 until staticLayout.lineCount)
            .maxOfOrNull { ceil(staticLayout.getLineWidth(it)).toInt() }
            ?.coerceIn(1, desired) ?: desired
        if (widest < desired) staticLayout = layout(widest)
        val boxWidth = staticLayout.width + 2f * padX
        val boxHeight = staticLayout.height + 2f * padY
        val bitmap = Bitmap.createBitmap(
            ceil(boxWidth + 2f * shadowMargin).toInt().coerceAtLeast(1),
            ceil(boxHeight + 2f * shadowMargin).toInt().coerceAtLeast(1),
            Bitmap.Config.ARGB_8888,
        )
        val canvas = Canvas(bitmap)
        frame.background?.let { background ->
            val corner = CaptionFramePlanner.BAR_CORNER_EM * fontPx
            canvas.drawRoundRect(
                RectF(shadowMargin, shadowMargin, shadowMargin + boxWidth, shadowMargin + boxHeight),
                corner,
                corner,
                Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CaptionFramePlanner.argb(background, 1f) },
            )
        }
        canvas.translate(shadowMargin + padX, shadowMargin + padY)
        staticLayout.draw(canvas)
        return bitmap
    }

    /** The preview's family mapping: serif, monospace and cursive by name, sans-serif otherwise. */
    fun previewFamily(name: String): String = when (name) {
        "serif", "monospace", "cursive" -> name
        else -> "sans-serif"
    }

    private fun weighted(base: Typeface, weight: CaptionFramePlanner.Weight): Typeface =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Typeface.create(base, weight.value, false)
        } else {
            Typeface.create(base, if (weight == CaptionFramePlanner.Weight.BOLD) Typeface.BOLD else Typeface.NORMAL)
        }

    private class WeightSpan(private val typeface: Typeface) : MetricAffectingSpan() {
        override fun updateDrawState(tp: TextPaint) {
            tp.typeface = typeface
        }

        override fun updateMeasureState(tp: TextPaint) {
            tp.typeface = typeface
        }
    }
}
