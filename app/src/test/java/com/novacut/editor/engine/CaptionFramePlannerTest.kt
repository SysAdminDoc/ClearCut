package com.novacut.editor.engine

import android.net.FakeUri
import com.novacut.editor.model.Caption
import com.novacut.editor.model.CaptionStyle
import com.novacut.editor.model.CaptionStyleType
import com.novacut.editor.model.CaptionWord
import com.novacut.editor.model.Clip
import com.novacut.editor.model.Track
import com.novacut.editor.model.TrackType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CaptionFramePlannerTest {
    private val words = listOf(
        CaptionWord("Hello", 0L, 400L),
        CaptionWord("there", 500L, 900L),
    )

    private fun caption(type: CaptionStyleType, withWords: Boolean = true) = Caption(
        text = "Hello there",
        startTimeMs = 0L,
        endTimeMs = 1_000L,
        words = if (withWords) words else emptyList(),
        style = CaptionStyle(type = type),
    )

    @Test
    fun eachStyleLooksTheWayThePreviewDrewIt() {
        val style = CaptionStyle()
        val bar = CaptionFramePlanner.frameAt(caption(CaptionStyleType.SUBTITLE_BAR), 300L)!!
        assertEquals(listOf(CaptionFramePlanner.Run("Hello there", style.color, weight = CaptionFramePlanner.Weight.MEDIUM)), bar.runs)
        assertEquals(style.backgroundColor, bar.background)
        assertEquals(CaptionFramePlanner.Shadow(style.outlineColor, 1f, 2f), bar.shadow)

        val wordByWord = CaptionFramePlanner.frameAt(caption(CaptionStyleType.WORD_BY_WORD), 600L)!!
        assertEquals(
            listOf(
                CaptionFramePlanner.Run("Hello", style.color, alpha = 0.5f),
                CaptionFramePlanner.Run(" ", style.color),
                CaptionFramePlanner.Run("there", style.highlightColor, sizeScale = 1.15f, weight = CaptionFramePlanner.Weight.BOLD),
            ),
            wordByWord.runs,
        )
        assertNull(wordByWord.background)
        val noWords = CaptionFramePlanner.frameAt(caption(CaptionStyleType.WORD_BY_WORD, withWords = false), 600L)!!
        assertEquals(bar.runs, noWords.runs)
        assertEquals(style.backgroundColor, noWords.background)

        val karaoke = CaptionFramePlanner.frameAt(caption(CaptionStyleType.KARAOKE), 450L)!!
        assertEquals(style.highlightColor, karaoke.runs[0].color)
        assertEquals(style.color, karaoke.runs[2].color)
        assertEquals(style.backgroundColor, karaoke.background)

        val bounce = CaptionFramePlanner.frameAt(caption(CaptionStyleType.BOUNCE), 500L)!!
        assertEquals(CaptionFramePlanner.Weight.BOLD, bounce.runs.single().weight)
        // |sin(0.5 * pi * 3)| is 1, the top of the hop.
        assertEquals(8f / 36f, bounce.liftEm, 1e-4f)

        val typewriter = CaptionFramePlanner.frameAt(caption(CaptionStyleType.TYPEWRITER), 500L)!!
        assertEquals(CaptionTextLayoutPolicy.visiblePrefix("Hello there", 0.5f) + "|", typewriter.text)
        assertEquals("monospace", typewriter.fontFamily)
        assertEquals("Hello there", CaptionFramePlanner.frameAt(caption(CaptionStyleType.TYPEWRITER), 1_000L)!!.text)

        val minimal = CaptionFramePlanner.frameAt(caption(CaptionStyleType.MINIMAL), 50L)!!
        assertEquals(0.5f, minimal.runs.single().alpha, 1e-4f)
        assertEquals(0.5f, minimal.shadow!!.alpha, 1e-4f)
        assertNull(minimal.background)

        assertNull(CaptionFramePlanner.frameAt(caption(CaptionStyleType.SUBTITLE_BAR), 1_001L))
        // A caption at 0.85 keeps its whole box in the frame, as the preview's bias alignment does.
        assertEquals(1f - 2f * ((1_080f - 100f) * 0.85f + 50f) / 1_080f, CaptionBitmapRenderer.centerNdcY(0.85f, 100f, 1_080f, 0f), 1e-5f)
    }

    @Test
    fun timelineCaptionsMoveTheirWordsStopAtTheClipEndAndShareLanes() {
        val clip = Clip(
            sourceUri = FakeUri,
            sourceDurationMs = 10_000L,
            timelineStartMs = 2_000L,
            trimStartMs = 0L,
            trimEndMs = 3_000L,
            captions = listOf(
                caption(CaptionStyleType.KARAOKE),
                Caption(text = "Runs long", startTimeMs = 500L, endTimeMs = 5_000L),
                Caption(text = "After the clip", startTimeMs = 3_000L, endTimeMs = 4_000L),
            ),
        )
        val track = Track(type = TrackType.VIDEO, index = 0, clips = listOf(clip), timelineOffsetMs = 100L)

        // Caption times are clip time; the clip plays 3 s from 2.1 s on the timeline.
        val timeline = captionsOnTimeline(listOf(track))

        assertEquals(listOf(2_100L, 2_600L), timeline.map { it.startTimeMs })
        assertEquals(listOf(2_100L, 2_600L), timeline[0].words.map { it.startTimeMs })
        assertEquals(5_100L, timeline[1].endTimeMs)
        assertEquals(1, captionLanes(listOf(timeline[0], timeline[0].copy(id = "b").shiftedBy(1_000L))).size)
        assertEquals(2, captionLanes(timeline).size)
    }
}
