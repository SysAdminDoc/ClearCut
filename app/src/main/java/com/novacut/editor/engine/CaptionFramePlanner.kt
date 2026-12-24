package com.novacut.editor.engine

import com.novacut.editor.model.Caption
import com.novacut.editor.model.CaptionStyleType
import com.novacut.editor.model.ExportConfig
import com.novacut.editor.model.Track
import com.novacut.editor.model.effectiveTimelineStartMs
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * What one caption looks like at one moment, shared by the editor preview and the
 * export overlay so both draw the same thing.
 *
 * Sizes are in pixels of a 1080-line frame, the same reference text overlays and the
 * ASS sidecar use; each renderer scales them by its own frame height. Padding, corner
 * radius and the bounce lift are in ems so the bar grows with the text.
 */
internal object CaptionFramePlanner {
    const val REFERENCE_HEIGHT = 1_080f
    const val BAR_PADDING_X_EM = 12f / 36f
    const val BAR_PADDING_Y_EM = 4f / 36f
    const val BAR_CORNER_EM = 8f / 36f
    const val BOUNCE_LIFT_EM = 8f / 36f
    /** Share of the frame width kept clear on each side before a caption wraps. */
    const val SIDE_MARGIN_FRACTION = 0.04f
    const val WORD_HIGHLIGHT_SCALE = 1.15f
    const val DIMMED_WORD_ALPHA = 0.5f

    enum class Weight(val value: Int) { NORMAL(400), MEDIUM(500), BOLD(700) }

    data class Run(
        val text: String,
        val color: Long,
        val alpha: Float = 1f,
        val sizeScale: Float = 1f,
        val weight: Weight = Weight.NORMAL,
    )

    /** Blur and offset in reference pixels. */
    data class Shadow(val color: Long, val alpha: Float, val blur: Float, val offset: Float = 1f)

    data class Frame(
        val runs: List<Run>,
        val fontFamily: String,
        val fontSize: Float,
        val positionY: Float,
        val background: Long? = null,
        val shadow: Shadow? = null,
        val liftEm: Float = 0f,
    ) {
        val text: String get() = runs.joinToString("") { it.text }
    }

    fun frameAt(caption: Caption, timeMs: Long): Frame? {
        if (timeMs < caption.startTimeMs || timeMs > caption.endTimeMs || caption.text.isEmpty()) return null
        val style = caption.style
        val spanMs = caption.endTimeMs - caption.startTimeMs
        val progress = if (spanMs > 0L) {
            ((timeMs - caption.startTimeMs).toFloat() / spanMs).coerceIn(0f, 1f)
        } else {
            0f
        }
        val wordStyle = style.type == CaptionStyleType.WORD_BY_WORD || style.type == CaptionStyleType.KARAOKE
        val type = if (wordStyle && caption.words.isEmpty()) CaptionStyleType.SUBTITLE_BAR else style.type
        val base = Frame(
            runs = listOf(Run(caption.text, style.color)),
            fontFamily = style.fontFamily,
            fontSize = style.fontSize,
            positionY = style.positionY.coerceIn(0f, 1f),
            background = style.backgroundColor,
            shadow = shadowFor(caption, 1f),
        )
        return when (type) {
            CaptionStyleType.SUBTITLE_BAR -> base.copy(
                runs = listOf(Run(caption.text, style.color, weight = Weight.MEDIUM)),
            )
            CaptionStyleType.WORD_BY_WORD -> {
                val active = caption.words.firstOrNull { timeMs in it.startTimeMs..it.endTimeMs }
                base.copy(
                    runs = wordRuns(caption) { word ->
                        if (word === active) {
                            Run(word.text, style.highlightColor, sizeScale = WORD_HIGHLIGHT_SCALE, weight = Weight.BOLD)
                        } else {
                            Run(word.text, style.color, alpha = DIMMED_WORD_ALPHA)
                        }
                    },
                    background = null,
                )
            }
            CaptionStyleType.KARAOKE -> base.copy(
                runs = wordRuns(caption) { word ->
                    if (timeMs >= word.startTimeMs) {
                        Run(word.text, style.highlightColor, weight = Weight.BOLD)
                    } else {
                        Run(word.text, style.color)
                    }
                },
            )
            CaptionStyleType.BOUNCE -> base.copy(
                runs = listOf(Run(caption.text, style.color, weight = Weight.BOLD)),
                liftEm = abs(sin(progress * PI.toFloat() * 3f)) * BOUNCE_LIFT_EM,
            )
            CaptionStyleType.TYPEWRITER -> {
                val visible = CaptionTextLayoutPolicy.visiblePrefix(caption.text, progress)
                if (visible.isEmpty()) return null
                base.copy(
                    runs = listOf(Run(visible + if (progress < 1f) "|" else "", style.color)),
                    fontFamily = "monospace",
                )
            }
            CaptionStyleType.MINIMAL -> {
                val alpha = when {
                    progress < 0.1f -> progress / 0.1f
                    progress > 0.9f -> (1f - progress) / 0.1f
                    else -> 1f
                }
                base.copy(
                    runs = listOf(Run(caption.text, style.color, alpha = alpha)),
                    background = null,
                    shadow = shadowFor(caption, alpha),
                )
            }
        }
    }

    private fun shadowFor(caption: Caption, alpha: Float): Shadow? {
        val style = caption.style
        return when {
            style.outline && style.outlineWidth > 0f ->
                Shadow(style.outlineColor, alpha, style.outlineWidth.coerceAtLeast(2f))
            style.shadow -> Shadow(0xFF000000, 0.75f * alpha, 4f)
            else -> null
        }
    }

    private inline fun wordRuns(caption: Caption, runFor: (com.novacut.editor.model.CaptionWord) -> Run): List<Run> =
        buildList {
            caption.words.forEachIndexed { index, word ->
                add(runFor(word))
                if (index < caption.words.lastIndex) add(Run(" ", caption.style.color))
            }
        }

    /** Combines a run's alpha with the alpha byte of its ARGB color. */
    fun argb(color: Long, alpha: Float): Int {
        val a = (((color ushr 24) and 0xFF) * alpha.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
        return (a shl 24) or (color and 0xFFFFFF).toInt()
    }
}

/**
 * Every clip's captions on the timeline clock. Words move with their caption, the
 * track's offset applies the same way it does to the clip, and nothing runs past the
 * end of the clip it belongs to.
 */
internal fun captionsOnTimeline(tracks: List<Track>): List<Caption> =
    tracks.flatMap { track ->
        track.clips.flatMap { clip ->
            val offsetMs = track.effectiveTimelineStartMs(clip)
            clip.captions.mapNotNull { caption -> caption.clippedTo(clip.durationMs)?.shiftedBy(offsetMs) }
        }
    }.sortedBy { it.startTimeMs }

internal fun Caption.shiftedBy(offsetMs: Long): Caption = if (offsetMs == 0L) this else copy(
    startTimeMs = startTimeMs + offsetMs,
    endTimeMs = endTimeMs + offsetMs,
    words = words.map { it.copy(startTimeMs = it.startTimeMs + offsetMs, endTimeMs = it.endTimeMs + offsetMs) },
)

private fun Caption.clippedTo(durationMs: Long): Caption? = when {
    startTimeMs >= durationMs -> null
    endTimeMs <= durationMs -> this
    else -> copy(endTimeMs = durationMs)
}

/**
 * Splits captions into the fewest groups whose members never overlap, so the export
 * draws each group with one overlay and one texture sampler.
 */
internal fun captionLanes(captions: List<Caption>): List<List<Caption>> {
    val lanes = mutableListOf<MutableList<Caption>>()
    for (caption in captions.sortedWith(compareBy({ it.startTimeMs }, { it.endTimeMs }))) {
        val lane = lanes.firstOrNull { it.last().endTimeMs <= caption.startTimeMs }
        if (lane != null) lane += caption else lanes += mutableListOf(caption)
    }
    return lanes
}

/** Whether this export draws Captions-panel captions into the picture. */
internal fun ExportConfig.drawsCaptions(tracks: List<Track>): Boolean =
    burnSubtitles && tracks.any { track -> track.clips.any { it.captions.isNotEmpty() } }
