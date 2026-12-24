package com.novacut.editor.ui.editor

import com.novacut.editor.ai.CaptionEntry
import com.novacut.editor.engine.whisper.WhisperConcern
import com.novacut.editor.model.Clip
import com.novacut.editor.model.MarkerColor
import com.novacut.editor.model.TimelineMarker

/**
 * Moves captions transcribed from [clip]'s whole source file onto the timeline: only the
 * part inside the clip's trim survives, mapped through its speed and direction, starting
 * at [clipTimelineStartMs].
 */
internal fun captionsOnClipTimeline(
    captions: List<CaptionEntry>,
    clip: Clip,
    clipTimelineStartMs: Long,
): List<CaptionEntry> = captions.mapNotNull { caption ->
    val fromMs = maxOf(caption.startMs, clip.trimStartMs)
    val toMs = minOf(caption.endMs, clip.trimEndMs)
    if (toMs <= fromMs) return@mapNotNull null
    val a = clip.sourceTimeToTimelineOffsetMs(fromMs) ?: return@mapNotNull null
    val b = clip.sourceTimeToTimelineOffsetMs(toMs) ?: return@mapNotNull null
    if (a == b) return@mapNotNull null
    caption.copy(startMs = clipTimelineStartMs + minOf(a, b), endMs = clipTimelineStartMs + maxOf(a, b))
}.sortedBy { it.startMs }

/**
 * A red marker at the start of each caption Whisper flagged, named for its strongest
 * reason. Markers already on the timeline with the same time and name aren't repeated.
 */
internal fun captionReviewMarkers(
    captions: List<CaptionEntry>,
    existing: List<TimelineMarker>,
    label: (WhisperConcern) -> String,
): List<TimelineMarker> = captions.mapNotNull { caption ->
    val concern = REVIEW_ORDER.firstOrNull { it in caption.concerns } ?: return@mapNotNull null
    val name = label(concern)
    if (existing.any { it.timeMs == caption.startMs && it.label == name }) return@mapNotNull null
    TimelineMarker(timeMs = caption.startMs, label = name, color = MarkerColor.RED)
}

// A loop is certainly wrong, words over silence are probably invented, a low score may be fine.
private val REVIEW_ORDER = listOf(
    WhisperConcern.REPEAT_LOOP,
    WhisperConcern.SPEECH_OVER_SILENCE,
    WhisperConcern.LOW_CONFIDENCE,
)
