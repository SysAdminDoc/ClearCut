package com.novacut.editor.ui.editor

import com.novacut.editor.model.Clip
import com.novacut.editor.model.TextOverlay
import kotlin.math.abs

internal const val ACCESSIBILITY_NUDGE_MS = 100L

private const val KEYBOARD_FINE_NUDGE_MS = 100L
private const val KEYBOARD_COARSE_NUDGE_MS = 1000L

internal enum class TimelineClipLongPressResult { OPENED_COMPOUND, TOGGLED_MULTI_SELECT }

internal fun dispatchTimelineClipLongPress(
    clipId: String,
    isCompound: Boolean,
    onOpenCompoundClip: (String) -> Boolean,
    onToggleMultiSelect: (String) -> Unit,
): TimelineClipLongPressResult {
    if (isCompound && onOpenCompoundClip(clipId)) {
        return TimelineClipLongPressResult.OPENED_COMPOUND
    }
    onToggleMultiSelect(clipId)
    return TimelineClipLongPressResult.TOGGLED_MULTI_SELECT
}

internal sealed interface TextLaneTap {
    data object MovePlayhead : TextLaneTap
    data class Select(val overlayId: String) : TextLaneTap
    data class Edit(val overlayId: String) : TextLaneTap
}

/**
 * What a tap on the text lane does. Subtitles sit edge to edge, so a stray touch used
 * to open an editor over the timeline, and a tap on empty lane started a new title:
 * now the first tap on a caption only selects it, a second tap on the selected one
 * opens it, and anywhere else only moves the playhead. New titles come from Text >
 * Add Text. A locked text track only moves the playhead.
 */
internal fun textLaneTap(
    tappedMs: Long,
    overlays: List<TextOverlay>,
    selectedOverlayId: String?,
    trackLocked: Boolean = false,
): TextLaneTap {
    if (trackLocked) return TextLaneTap.MovePlayhead
    val hit = overlays.lastOrNull { tappedMs >= it.startTimeMs && tappedMs < it.endTimeMs }
        ?: return TextLaneTap.MovePlayhead
    return if (hit.id == selectedOverlayId) TextLaneTap.Edit(hit.id) else TextLaneTap.Select(hit.id)
}

internal fun findSnapTarget(positionMs: Long, targets: List<Long>, thresholdMs: Long): Long? {
    return targets.minByOrNull { abs(it - positionMs) }
        ?.takeIf { abs(it - positionMs) <= thresholdMs }
}

internal fun Clip.containsTimelinePosition(positionMs: Long, timelineOffsetMs: Long = 0L): Boolean {
    val effectiveStartMs = timelineStartMs + timelineOffsetMs
    val effectiveEndMs = timelineEndMs + timelineOffsetMs
    return positionMs >= effectiveStartMs && positionMs < effectiveEndMs
}

internal fun Clip.accessibleSplitPointMs(playheadMs: Long, timelineOffsetMs: Long = 0L): Long? {
    val earliestEffectiveSplitMs = timelineStartMs + timelineOffsetMs + MIN_TIMELINE_CLIP_DURATION_MS
    val latestEffectiveSplitMs = timelineEndMs + timelineOffsetMs - MIN_TIMELINE_CLIP_DURATION_MS
    if (latestEffectiveSplitMs < earliestEffectiveSplitMs) return null
    val preferredEffectiveSplitMs = if (playheadMs in earliestEffectiveSplitMs..latestEffectiveSplitMs) {
        playheadMs
    } else {
        timelineStartMs + timelineOffsetMs + durationMs / 2
    }
    return (preferredEffectiveSplitMs - timelineOffsetMs).coerceIn(
        timelineStartMs + MIN_TIMELINE_CLIP_DURATION_MS,
        timelineEndMs - MIN_TIMELINE_CLIP_DURATION_MS,
    )
}

internal fun keyboardNudgeAmountMs(isShiftPressed: Boolean): Long =
    if (isShiftPressed) KEYBOARD_COARSE_NUDGE_MS else KEYBOARD_FINE_NUDGE_MS
