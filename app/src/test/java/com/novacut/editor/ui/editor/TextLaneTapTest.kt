package com.novacut.editor.ui.editor

import com.novacut.editor.model.TextOverlay
import org.junit.Assert.assertEquals
import org.junit.Test

/** Issue #54 follow-up: brushing the subtitle lane kept opening the text editor. */
class TextLaneTapTest {

    private val subtitles = listOf(
        TextOverlay(id = "a", text = "first line", startTimeMs = 0L, endTimeMs = 1_500L),
        TextOverlay(id = "b", text = "second line", startTimeMs = 1_500L, endTimeMs = 3_000L),
        TextOverlay(id = "c", text = "after a pause", startTimeMs = 4_000L, endTimeMs = 5_000L),
    )

    @Test
    fun theFirstTapOnASubtitleOnlySelectsIt() {
        assertEquals(TextLaneTap.Select("b"), textLaneTap(2_000L, subtitles, selectedOverlayId = null))
        // Selecting a different one is still just a selection.
        assertEquals(TextLaneTap.Select("b"), textLaneTap(2_000L, subtitles, selectedOverlayId = "a"))
    }

    @Test
    fun aSecondTapOnTheSelectedSubtitleOpensIt() {
        assertEquals(TextLaneTap.Edit("b"), textLaneTap(1_500L, subtitles, selectedOverlayId = "b"))
    }

    @Test
    fun aTapBetweenSubtitlesOnlyMovesThePlayhead() {
        assertEquals(TextLaneTap.MovePlayhead, textLaneTap(3_500L, subtitles, selectedOverlayId = "b"))
        assertEquals(TextLaneTap.MovePlayhead, textLaneTap(9_000L, subtitles, selectedOverlayId = null))
    }

    @Test
    fun aLockedTextTrackOnlyMovesThePlayhead() {
        assertEquals(TextLaneTap.MovePlayhead, textLaneTap(2_000L, subtitles, selectedOverlayId = null, trackLocked = true))
        assertEquals(TextLaneTap.MovePlayhead, textLaneTap(2_000L, subtitles, selectedOverlayId = "b", trackLocked = true))
    }

    @Test
    fun anEmptyTextLaneNoLongerStartsANewTitle() {
        // The first report on the issue asked for titles to come from the menu only.
        assertEquals(TextLaneTap.MovePlayhead, textLaneTap(500L, emptyList(), selectedOverlayId = null))
    }
}
