package com.novacut.editor.engine

import com.novacut.editor.model.Caption
import com.novacut.editor.model.Track

/**
 * Limits a caption is checked against. The defaults follow Netflix's English timed-text
 * guide: 42 characters a line, two lines, 20 characters a second for adult programs
 * (17 for children's), and five-sixths of a second to seven seconds on screen.
 */
data class CaptionQualityRules(
    val maxCharsPerSecond: Int = ADULT_CPS,
    val minDurationMs: Long = 833L,
    val maxDurationMs: Long = 7_000L,
    val maxLines: Int = 2,
    val maxCharsPerLine: Int = 42,
    /** The caption's vertical anchor must stay inside the title-safe band. */
    val safeTop: Float = 0.1f,
    val safeBottom: Float = 0.9f,
) {
    companion object {
        const val ADULT_CPS = 20
        const val CHILDREN_CPS = 17
    }
}

enum class CaptionIssueKind {
    READING_SPEED,
    TOO_SHORT,
    TOO_LONG,
    TOO_MANY_LINES,
    LINE_TOO_LONG,
    OVERLAP,
    OUTSIDE_SAFE_AREA,
    INVALID_TIMING,
}

/**
 * One problem with one caption. [measured] is what the check read (characters a second,
 * milliseconds, lines, characters), so the warning can say how far off it is. Nothing
 * here ever changes the caption.
 */
data class CaptionIssue(
    val captionId: String,
    val kind: CaptionIssueKind,
    val measured: Float,
    val startTimeMs: Long,
)

object CaptionQualityChecker {

    /** Checks one clip's captions, in clip time, against [rules]. */
    fun check(captions: List<Caption>, rules: CaptionQualityRules): List<CaptionIssue> {
        val issues = mutableListOf<CaptionIssue>()
        val ordered = captions.sortedWith(compareBy({ it.startTimeMs }, { it.endTimeMs }))
        ordered.forEachIndexed { index, caption ->
            fun flag(kind: CaptionIssueKind, measured: Float) {
                issues += CaptionIssue(caption.id, kind, measured, caption.startTimeMs)
            }
            val durationMs = caption.endTimeMs - caption.startTimeMs
            // WebVTT needs a cue to start at or after zero and end strictly after it starts.
            if (caption.startTimeMs < 0L || durationMs <= 0L) {
                flag(CaptionIssueKind.INVALID_TIMING, durationMs.toFloat())
            } else {
                val visibleChars = caption.text.count { !it.isWhitespace() }
                val cps = visibleChars * 1_000f / durationMs
                if (cps > rules.maxCharsPerSecond) flag(CaptionIssueKind.READING_SPEED, cps)
                if (durationMs < rules.minDurationMs) flag(CaptionIssueKind.TOO_SHORT, durationMs.toFloat())
                if (durationMs > rules.maxDurationMs) flag(CaptionIssueKind.TOO_LONG, durationMs.toFloat())
            }
            val lines = caption.text.trim().lines()
            if (lines.size > rules.maxLines) flag(CaptionIssueKind.TOO_MANY_LINES, lines.size.toFloat())
            val longest = lines.maxOfOrNull { it.trim().length } ?: 0
            if (longest > rules.maxCharsPerLine) flag(CaptionIssueKind.LINE_TOO_LONG, longest.toFloat())
            val next = ordered.getOrNull(index + 1)
            if (next != null && next.startTimeMs < caption.endTimeMs) {
                flag(CaptionIssueKind.OVERLAP, (caption.endTimeMs - next.startTimeMs).toFloat())
            }
            val y = caption.style.positionY
            if (y < rules.safeTop || y > rules.safeBottom) flag(CaptionIssueKind.OUTSIDE_SAFE_AREA, y)
        }
        return issues
    }

    /** Every clip's captions, checked in that clip's time, then listed in timeline order. */
    fun checkTimeline(tracks: List<Track>, rules: CaptionQualityRules): List<CaptionIssue> =
        tracks.flatMap { it.clips }
            .flatMap { clip ->
                check(clip.captions, rules)
                    .map { it.copy(startTimeMs = it.startTimeMs + clip.timelineStartMs) }
            }
            .sortedBy { it.startTimeMs }
}
