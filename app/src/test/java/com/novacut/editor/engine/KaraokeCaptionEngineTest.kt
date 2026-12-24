package com.novacut.editor.engine

import com.novacut.editor.engine.KaraokeCaptionEngine.KaraokeStyle
import com.novacut.editor.model.TextAnimation
import com.novacut.editor.model.WordTimestamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KaraokeCaptionEngineTest {

    private val words = listOf(
        WordTimestamp("hello", 0L, 400L),
        WordTimestamp("big", 400L, 700L),
        WordTimestamp("world", 700L, 1200L),
        WordTimestamp("this", 1300L, 1500L),
        WordTimestamp("is", 1500L, 1700L),
    )

    @Test
    fun groupsWordsIntoCuesTimedFromFirstWordToLastWord() {
        val cues = KaraokeCaptionEngine().generate(words, KaraokeStyle.SUBWAY, wordsPerCue = 3)

        assertEquals(listOf("HELLO BIG WORLD", "THIS IS"), cues.map { it.text })
        assertEquals(listOf(0L to 1200L, 1300L to 1700L), cues.map { it.startTimeMs to it.endTimeMs })
        assertEquals(listOf("karaoke_0_0", "karaoke_1_1300"), cues.map { it.id })
        // Subway style: yellow words on a dark box that slide up.
        val subway = cues.first()
        assertEquals(TextAnimation.SLIDE_UP, subway.animationIn)
        assertEquals(0xFFL, (subway.color shr 16) and 0xFF)
        assertEquals(0x3BL, subway.color and 0xFF)
        assertTrue("box background is opaque enough to read", (subway.backgroundColor ushr 24) >= 0xCC)

        // MrBeast style: giant bouncing white words with a black stroke.
        val beast = KaraokeCaptionEngine().generate(words.take(1), KaraokeStyle.MRBEAST).single()
        assertEquals(TextAnimation.BOUNCE, beast.animationIn)
        assertEquals(0xFFFFFFFFL, beast.color)
        assertTrue(beast.strokeWidth > 0f && beast.fontSize > subway.fontSize)
    }
}
