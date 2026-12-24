package com.novacut.editor.engine

import android.net.FakeUri
import com.novacut.editor.engine.TextBasedEditEngine.CutRange
import com.novacut.editor.model.Clip
import com.novacut.editor.model.WordTimestamp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class TextBasedEditEngineTest {

    private val engine = TextBasedEditEngine()

    @Test
    fun removedWordsBecomeTrimClampedCutsWithShortGapsMerged() = runBlocking {
        // Clip shows source 1000..6000 ms.
        val clip = Clip(
            sourceUri = FakeUri,
            sourceDurationMs = 10_000L,
            timelineStartMs = 0L,
            trimStartMs = 1_000L,
            trimEndMs = 6_000L,
        )
        val words = listOf(
            WordTimestamp("So", 900L, 1_100L), // 0: starts before the trim
            WordTimestamp("um", 1_100L, 1_300L), // 1: touches word 0
            WordTimestamp("today", 1_300L, 1_700L), // 2
            WordTimestamp("we", 1_800L, 1_900L), // 3
            WordTimestamp("like", 2_000L, 2_200L), // 4: 100 ms after word 3
            WordTimestamp("cut", 2_300L, 2_500L), // 5
            WordTimestamp("end", 5_900L, 6_200L), // 6: runs past the trim
            WordTimestamp("after", 7_000L, 7_200L), // 7: wholly outside the clip
        )

        val cuts = engine.computeCutRanges(clip, words, setOf(0, 1, 3, 4, 6, 7, 99))

        assertEquals(
            listOf(
                CutRange(1_000L, 1_300L), // words 0 and 1, clamped to the trim start
                CutRange(1_800L, 2_200L), // words 3 and 4, merged across a 100 ms gap
                CutRange(5_900L, 6_000L), // word 6, clamped to the trim end
            ),
            cuts,
        )
    }

    @Test
    fun fillerDetectionCatchesSingleWordsAndTwoWordPhrases() {
        val words = listOf("Um,", "I", "think", "you", "know", "it's", "basically", "fine.")
            .mapIndexed { i, w -> WordTimestamp(w, i * 300L, i * 300L + 250L) }

        assertEquals(setOf(0, 3, 4, 6), engine.fillerWordIndices(words))
    }
}
