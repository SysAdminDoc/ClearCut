package com.novacut.editor.engine

import android.content.ContextWrapper
import com.novacut.editor.engine.AutoChapterEngine.ChapterCandidate
import com.novacut.editor.model.ChapterMarker
import com.novacut.editor.model.WordTimestamp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class AutoChapterEngineTest {

    private val engine = AutoChapterEngine(ContextWrapper(null))

    @Test
    fun aTopicShiftBecomesAChapterAtTheFirstWordOfTheNewTopic() = runBlocking {
        // 60 words about fruit, then 60 about the night sky, one word every 500 ms.
        // The 24-word windows either side of word 60 share no words (similarity 0),
        // while every other split shares some, so the only topic boundary is word 60.
        val fruit = listOf("apple", "banana", "cherry")
        val sky = listOf("moon", "star", "sky")
        val words = (0 until 120).map { i ->
            val text = if (i < 60) fruit[i % 3] else sky[(i - 60) % 3]
            WordTimestamp(text, i * 500L, i * 500L + 400L)
        }

        val chapters = engine.detect(words)

        // Titled with the first eight words of the new topic.
        assertEquals(listOf(ChapterCandidate(30_000L, "moon star sky moon star sky moon star")), chapters)
    }

    @Test
    fun youTubeClipboardStartsAtZeroAndUsesHoursOnlyWhenNeeded() {
        val text = engine.formatYouTubeClipboard(
            listOf(ChapterMarker(65_000L, "Setup"), ChapterMarker(3_725_000L, "Wrap up")),
        )
        assertEquals("00:00 Intro\n01:05 Setup\n1:02:05 Wrap up", text)
    }
}
