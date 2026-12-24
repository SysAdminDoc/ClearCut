package com.novacut.editor.ui.editor

import com.novacut.editor.model.Mask

/**
 * One undo entry per handle drag in the keyframe and mask editors. Per-pointer-frame
 * undo pushes evicted the whole undo stack in a single drag, so [begin] opens the
 * gesture, [beforeMutation] snapshots the document before its first change, and
 * [finish] pushes that snapshot and saves once, only when the drag changed something.
 */
internal class ClipAdjustGesture<T>(
    private val capture: (String) -> T,
    private val push: (T) -> Unit,
    private val restore: (T) -> Unit,
    private val save: () -> Unit,
    equivalent: (T, T) -> Boolean,
) {
    private val transaction = GestureUndoTransaction(equivalent)

    fun begin(description: String) {
        transaction.begin(description)
    }

    fun beforeMutation(description: String) {
        if (!transaction.isActive(description)) return
        transaction.captureBeforeMutation(description) { capture(description) }
    }

    fun finish(description: String) {
        val result = transaction.finish(
            description = description,
            commit = true,
            current = { capture(description) },
            onCommit = push,
            onCancel = restore,
        )
        if (result.committedChange) save()
    }

    companion object {
        const val MOVE_KEYFRAME = "Move keyframe"
        const val MOVE_MASK_POINT = "Move mask point"
    }
}

/**
 * These masks with point [index] of mask [maskId] at ([x], [y]), its Bezier handles carried by the same offset;
 * an unknown mask or index changes nothing.
 */
internal fun List<Mask>.withMovedPoint(maskId: String, index: Int, x: Float, y: Float): List<Mask> = map { mask ->
    if (mask.id == maskId && index in mask.points.indices) {
        mask.copy(points = mask.points.toMutableList().apply {
            val point = get(index)
            // Each handle keeps its offset from the point; written this way a corner's handles land exactly on it.
            set(
                index,
                point.copy(
                    x = x,
                    y = y,
                    handleInX = x + (point.handleInX - point.x),
                    handleInY = y + (point.handleInY - point.y),
                    handleOutX = x + (point.handleOutX - point.x),
                    handleOutY = y + (point.handleOutY - point.y),
                ),
            )
        })
    } else {
        mask
    }
}
