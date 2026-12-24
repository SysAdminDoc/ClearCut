package com.novacut.editor.ui.editor

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.novacut.editor.model.Mask
import com.novacut.editor.model.MaskPoint
import com.novacut.editor.model.MaskType
import com.novacut.editor.ui.ClearCutTestTags
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Drives the mask overlay through the undo gesture and point update the editor's
 * ViewModel uses, wired the way EditorClipAdjustmentPanelHost wires them, and reads
 * back the undo stack and what was saved.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MaskHandleDragUndoTest {
    @get:Rule
    val compose = createComposeRule()

    private data class Snapshot(val description: String, val masks: List<Mask>)

    private val rectangle = Mask(
        type = MaskType.RECTANGLE,
        points = listOf(MaskPoint(0.25f, 0.25f), MaskPoint(0.75f, 0.75f)),
    )
    private var masks by mutableStateOf(listOf(rectangle))
    private val undoStack = mutableListOf<Snapshot>()
    private val saved = mutableListOf<List<Mask>>()

    private val gesture = ClipAdjustGesture(
        capture = { description -> Snapshot(description, masks) },
        push = { undoStack += it },
        restore = { masks = it.masks },
        save = { saved += masks },
    ) { initial, current -> initial.masks == current.masks }

    private fun drag(from: (Float, Float) -> Offset, to: (Float, Float) -> Offset) {
        val overlay = compose.onNodeWithTag(ClearCutTestTags.MASK_PREVIEW_OVERLAY)
        val size = overlay.fetchSemanticsNode().size
        val start = from(size.width.toFloat(), size.height.toFloat())
        val end = to(size.width.toFloat(), size.height.toFloat())
        overlay.performTouchInput {
            down(start)
            for (step in 1..16) moveTo(start + (end - start) * (step / 16f))
            up()
        }
        compose.waitForIdle()
    }

    @Test
    fun aMissChangesNothingAndTheNextHitLeavesOneUndoEntryAndOneSave() {
        compose.setContent {
            MaskPreviewOverlay(
                masks = masks,
                selectedMaskId = rectangle.id,
                previewWidth = 1f,
                previewHeight = 1f,
                onMaskPointMoved = { maskId, index, x, y ->
                    gesture.beforeMutation(ClipAdjustGesture.MOVE_MASK_POINT)
                    masks = masks.withMovedPoint(maskId, index, x, y)
                },
                onFreehandDraw = { _, _ -> },
                modifier = Modifier.size(320.dp),
                onMaskDragStarted = { gesture.begin(ClipAdjustGesture.MOVE_MASK_POINT) },
                onMaskDragEnded = { gesture.finish(ClipAdjustGesture.MOVE_MASK_POINT) },
            )
        }

        drag(from = { w, h -> Offset(w * 0.5f, h * 0.5f) }, to = { w, h -> Offset(w * 0.1f, h * 0.1f) })
        assertEquals("a miss records no undo entry", emptyList<Snapshot>(), undoStack)
        assertEquals("a miss saves nothing", emptyList<List<Mask>>(), saved)
        assertEquals(rectangle.points, masks.single().points)

        drag(from = { w, h -> Offset(w * 0.75f, h * 0.75f) }, to = { w, h -> Offset(w * 0.4f, h * 0.9f) })
        val entry = undoStack.single()
        assertEquals(ClipAdjustGesture.MOVE_MASK_POINT, entry.description)
        assertEquals("undo goes back to where the drag began", rectangle.points, entry.masks.single().points)
        val (untouched, moved) = saved.single().single().points
        assertEquals(MaskPoint(0.25f, 0.25f), untouched)
        assertEquals(0.4f, moved.x, 0.01f)
        assertEquals(0.9f, moved.y, 0.01f)
    }

    @Test
    fun movedPointIgnoresAnUnknownMaskOrIndex() {
        val list = listOf(rectangle)
        assertEquals(list, list.withMovedPoint("missing", 0, 0.1f, 0.1f))
        assertEquals(list, list.withMovedPoint(rectangle.id, 2, 0.1f, 0.1f))
        assertEquals(MaskPoint(0.1f, 0.2f), list.withMovedPoint(rectangle.id, 0, 0.1f, 0.2f).single().points[0])
    }
}
