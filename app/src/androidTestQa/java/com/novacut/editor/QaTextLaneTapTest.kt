package com.novacut.editor

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.novacut.editor.model.TextOverlay
import com.novacut.editor.ui.ClearCutTestTags
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #54: a stray touch on the subtitle track used to open the text editor over the
 * timeline, and a tap on empty track started a new title. Taps here go through the real
 * timeline and the text track's own tap handler.
 */
@RunWith(AndroidJUnit4::class)
class QaTextLaneTapTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val editor = QaEditorHarness(compose, fixtureName = "qa-text-lane-fixture")

    @Before
    fun setUp() = editor.setUp()

    @After
    fun tearDown() = editor.tearDown()

    @Test
    fun oneTapSelectsACaptionASecondOpensItAndEmptyTrackOnlyMovesThePlayhead() {
        editor.importFixture()
        val overlay = addTextFromTheTextTool()
        val tag = ClearCutTestTags.TIMELINE_TEXT_PREFIX + overlay.id
        editor.waitForTag(tag)

        compose.onNodeWithTag(tag).performTouchInput { click(center) }
        compose.waitForIdle()
        compose.onNodeWithTag(tag).assertIsSelected()
        assertFalse("the first tap on a caption opened the text editor", textEditorOpen())

        compose.onNodeWithTag(tag).performTouchInput { click(center) }
        compose.waitUntil(timeoutMillis = 5_000L) { textEditorOpen() }
        Espresso.pressBack()
        compose.waitUntil(timeoutMillis = 5_000L) { !textEditorOpen() }

        val block = compose.onNodeWithTag(tag).fetchSemanticsNode()
        val screenWidth = compose.onNodeWithTag(ClearCutTestTags.EDITOR_SCREEN).fetchSemanticsNode().size.width
        val emptyTrack = block.positionInRoot +
            Offset(block.size.width + 32f * editor.density, block.size.height / 2f)
        assertTrue(
            "the caption fills the visible text track, so there is no empty spot to tap",
            emptyTrack.x < screenWidth - 8f * editor.density,
        )
        editor.touchInRoot { toLocal -> click(toLocal(emptyTrack)) }

        compose.onNodeWithTag(tag).assertIsNotSelected()
        assertFalse("a tap on empty text track opened the text editor", textEditorOpen())
        assertEquals(
            "taps on the text track never add text",
            listOf(overlay.id),
            editor.awaitState { true }.textOverlays.map { it.id },
        )
    }

    private fun addTextFromTheTextTool(): TextOverlay {
        compose.onNodeWithTag(ClearCutTestTags.EDITOR_TOOL_TAB_PREFIX + "text").performClick()
        editor.waitForTag(ClearCutTestTags.EDITOR_TOOL_ACTION_LIST)
        compose.onNodeWithTag(ClearCutTestTags.EDITOR_TOOL_ACTION_LIST)
            .performScrollToNode(hasTestTag(ClearCutTestTags.EDITOR_TOOL_ACTION_PREFIX + "add_text"))
        compose.onNodeWithTag(ClearCutTestTags.EDITOR_TOOL_ACTION_PREFIX + "add_text").performClick()
        compose.waitUntil(timeoutMillis = 5_000L) { textEditorOpen() }
        compose.onNode(hasText(editor.targetContext.getString(R.string.text_editor_save)) and hasClickAction())
            .performClick()
        compose.waitUntil(timeoutMillis = 5_000L) { !textEditorOpen() }
        return editor.awaitState { it.textOverlays.size == 1 }.textOverlays.single()
    }

    private fun textEditorOpen(): Boolean = compose
        .onAllNodesWithText(editor.targetContext.getString(R.string.panel_text_editor_subtitle), useUnmergedTree = true)
        .fetchSemanticsNodes()
        .isNotEmpty()
}
