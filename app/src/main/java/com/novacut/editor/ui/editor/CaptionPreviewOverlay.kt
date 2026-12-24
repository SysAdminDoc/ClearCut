package com.novacut.editor.ui.editor

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.novacut.editor.engine.BidiTextPolicy
import com.novacut.editor.engine.CaptionBitmapRenderer
import com.novacut.editor.engine.CaptionFontFallbackPolicy
import com.novacut.editor.engine.CaptionFramePlanner
import com.novacut.editor.model.Caption

/**
 * Draws the captions active at [currentTimeMs] inside the video frame. Every style
 * decision comes from [CaptionFramePlanner], the same plan the export overlay draws,
 * and sizes scale with the frame the way they scale with the exported picture.
 *
 * @param captions captions on the timeline clock (see `captionsOnTimeline`).
 */
@Composable
fun CaptionPreviewOverlay(
    captions: List<Caption>,
    currentTimeMs: Long,
    frameWidth: Dp,
    frameHeight: Dp,
    modifier: Modifier = Modifier,
) {
    val frames = captions.mapNotNull { CaptionFramePlanner.frameAt(it, currentTimeMs) }
    if (frames.isEmpty()) return
    Box(modifier = modifier.fillMaxSize()) {
        frames.forEach { frame -> CaptionFrameText(frame, frameWidth, frameHeight) }
    }
}

@Composable
private fun BoxScope.CaptionFrameText(frame: CaptionFramePlanner.Frame, frameWidth: Dp, frameHeight: Dp) {
    val density = LocalDensity.current
    val dpPerReferencePx = frameHeight.value / CaptionFramePlanner.REFERENCE_HEIGHT
    val fontDp = frame.fontSize * dpPerReferencePx
    val pxPerReferencePx = with(density) { frameHeight.toPx() } / CaptionFramePlanner.REFERENCE_HEIGHT
    val text = frame.text
    val annotated = buildAnnotatedString {
        frame.runs.forEach { run ->
            withStyle(
                SpanStyle(
                    color = Color(CaptionFramePlanner.argb(run.color, run.alpha)),
                    fontSize = with(density) { (fontDp * run.sizeScale).dp.toSp() },
                    fontWeight = FontWeight(run.weight.value),
                )
            ) {
                append(run.text)
            }
        }
    }
    val shadow = frame.shadow?.let {
        Shadow(
            color = Color(CaptionFramePlanner.argb(it.color, it.alpha)),
            offset = Offset(it.offset * pxPerReferencePx, it.offset * pxPerReferencePx),
            blurRadius = it.blur * pxPerReferencePx,
        )
    }
    val barModifier = frame.background?.let { background ->
        val cornerPx = with(density) { (CaptionFramePlanner.BAR_CORNER_EM * fontDp).dp.toPx() }
        Modifier
            .drawBehind {
                drawRoundRect(
                    Color(CaptionFramePlanner.argb(background, 1f)),
                    cornerRadius = CornerRadius(cornerPx, cornerPx),
                )
            }
            .padding(
                horizontal = (CaptionFramePlanner.BAR_PADDING_X_EM * fontDp).dp,
                vertical = (CaptionFramePlanner.BAR_PADDING_Y_EM * fontDp).dp,
            )
    } ?: Modifier
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .align(BiasAlignment(0f, frame.positionY * 2f - 1f))
            .offset(y = -(frame.liftEm * fontDp).dp)
            .padding(horizontal = frameWidth * CaptionFramePlanner.SIDE_MARGIN_FRACTION),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = annotated,
            textAlign = TextAlign.Center,
            fontFamily = previewFontFamily(frame.fontFamily, text),
            style = TextStyle(
                shadow = shadow,
                textDirection = if (BidiTextPolicy.baseDirection(text) == BidiTextPolicy.Direction.RTL) {
                    TextDirection.Rtl
                } else {
                    TextDirection.Ltr
                },
            ),
            modifier = barModifier,
        )
    }
}

private fun previewFontFamily(name: String, text: String): FontFamily {
    if (CaptionFontFallbackPolicy.fallbackForText(text) !=
        CaptionFontFallbackPolicy.FontFamily.SYSTEM_SANS_SERIF
    ) return FontFamily.SansSerif
    return when (CaptionBitmapRenderer.previewFamily(name)) {
        "serif" -> FontFamily.Serif
        "monospace" -> FontFamily.Monospace
        "cursive" -> FontFamily.Cursive
        else -> FontFamily.SansSerif
    }
}
