package com.novacut.editor.ui.editor

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MiniPlayerBarTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun jumpButtonsMoveFiveSecondsAndStopAtTheEndsAndTheSliderSpeaksBothTimes() {
        val seeks = mutableListOf<Long>()
        compose.setContent {
            MiniPlayerBar(
                isPlaying = false,
                playheadMs = 3_000L,
                totalDurationMs = 7_000L,
                onTogglePlayback = {},
                onSeek = { seeks += it },
            )
        }

        compose.onNodeWithContentDescription("Back 5 seconds").performClick()
        compose.onNodeWithContentDescription("Forward 5 seconds").performClick()

        assertEquals(listOf(0L, 7_000L), seeks)
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "00:03 of 00:07"))
            .assertExists()
    }
}
