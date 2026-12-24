package com.novacut.editor.engine.whisper

import android.net.FakeUri
import com.novacut.editor.ai.CaptionEntry
import com.novacut.editor.model.Clip
import com.novacut.editor.model.MarkerColor
import com.novacut.editor.model.TimelineMarker
import com.novacut.editor.ui.editor.captionReviewMarkers
import com.novacut.editor.ui.editor.captionsOnClipTimeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WhisperOutputGuardTest {

    @Test
    fun loopsAndGuessesAreFlaggedWithTheReferenceThresholdsAndTheRetryKeepsTheFirstPass() {
        val loop = "Thank you. ".repeat(30)
        val speech = "We drove up the coast on Saturday and stopped for lunch in Mendocino."
        assertTrue(WhisperOutputGuard.compressionRatio(loop) > 2.4)
        assertTrue(WhisperOutputGuard.compressionRatio(speech) < 2.4)
        assertTrue(WhisperOutputGuard.hasRepeatedPhrase("no, no, no, no"))
        assertTrue(WhisperOutputGuard.hasRepeatedPhrase("so I said thank you thank you thank you thank you"))
        assertFalse(WhisperOutputGuard.hasRepeatedPhrase("no, no, no. That one."))
        assertFalse(WhisperOutputGuard.hasRepeatedPhrase(speech))

        assertEquals(emptySet<WhisperConcern>(), WhisperOutputGuard.concerns(speech, -0.3, 0.1))
        assertEquals(setOf(WhisperConcern.REPEAT_LOOP), WhisperOutputGuard.concerns(loop, -0.3, 0.1))
        assertEquals(setOf(WhisperConcern.LOW_CONFIDENCE), WhisperOutputGuard.concerns(speech, -1.2, 0.1))
        // Sure of its words while the model thought nobody spoke: the reference lets this through.
        assertEquals(setOf(WhisperConcern.SPEECH_OVER_SILENCE), WhisperOutputGuard.concerns(speech, -0.3, 0.7))
        assertEquals(setOf(WhisperConcern.LOW_CONFIDENCE), WhisperOutputGuard.concerns(speech, -1.2, 0.7))

        val greedyLoop = WhisperOutputGuard.Attempt("t0", loop, -0.2)
        val unsure = WhisperOutputGuard.Attempt("t0.2", speech, -1.4)
        val clean = WhisperOutputGuard.Attempt("t0.4", speech, -0.5)
        assertEquals("t0.4", WhisperOutputGuard.pick(listOf(greedyLoop, unsure, clean))?.result)
        // Nothing passed: a broken loop beats the loop, however sure the loop was.
        assertEquals("t0.2", WhisperOutputGuard.pick(listOf(greedyLoop, unsure))?.result)

        val copies = (0 until 5).map { WhisperSegment(it * 1_000L, it * 1_000L + 900L, "Thanks for watching!") }
        val merged = WhisperOutputGuard.mergeRepeats(copies)
        assertEquals(1, merged.size)
        assertEquals(4_900L, merged.single().endMs)
        assertEquals(setOf(WhisperConcern.REPEAT_LOOP), merged.single().concerns)
        assertEquals(emptySet<WhisperConcern>(), WhisperOutputGuard.mergeRepeats(copies.take(2)).single().concerns)
    }

    @Test
    fun transcribedCaptionsLandWhereTheClipPlaysThemWithAMarkerOnEachFlaggedOne() {
        // The clip plays source 5 s to 15 s at double speed, starting 1 s into the timeline.
        val clip = Clip(
            sourceUri = FakeUri,
            sourceDurationMs = 30_000L,
            timelineStartMs = 1_000L,
            trimStartMs = 5_000L,
            trimEndMs = 15_000L,
            speed = 2f,
        )
        val captions = listOf(
            CaptionEntry(4_000L, 6_000L, "before the In point"),
            CaptionEntry(14_000L, 20_000L, "Thank you.", concerns = setOf(WhisperConcern.LOW_CONFIDENCE)),
            CaptionEntry(16_000L, 17_000L, "after the Out point"),
        )
        val placed = captionsOnClipTimeline(captions, clip, clipTimelineStartMs = 1_000L)
        assertEquals(listOf(1_000L to 1_500L, 5_500L to 6_000L), placed.map { it.startMs to it.endMs })

        val loop = CaptionEntry(
            7_000L,
            8_000L,
            "no no no no",
            concerns = setOf(WhisperConcern.LOW_CONFIDENCE, WhisperConcern.REPEAT_LOOP),
        )
        val existing = listOf(TimelineMarker(timeMs = 5_500L, label = "LOW_CONFIDENCE"))
        val markers = captionReviewMarkers(placed + loop, existing) { it.name }
        assertEquals(listOf(7_000L to "REPEAT_LOOP"), markers.map { it.timeMs to it.label })
        assertEquals(MarkerColor.RED, markers.single().color)
    }
}
