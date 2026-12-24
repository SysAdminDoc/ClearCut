package com.novacut.editor.model

import androidx.compose.runtime.Immutable
import java.util.UUID

/**
 * Word-level transcript primitives shared across the ASR, text-based editing,
 * auto-chapter, cut assistant, caption translation and karaoke-caption pipelines.
 */
@Immutable
data class WordTimestamp(
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val confidence: Float = 1f
)

/** One caption-sized stretch of speech, with its words when the transcriber timed them. */
@Immutable
data class TranscriptionSegment(
    val text: String,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val words: List<WordTimestamp> = emptyList()
)

@Immutable
data class Transcript(
    val id: String = UUID.randomUUID().toString(),
    val clipId: String,
    val words: List<WordTimestamp> = emptyList(),
    val language: String = "en"
) {
    val fullText: String get() = words.joinToString(" ") { it.text }
    val durationMs: Long get() = words.lastOrNull()?.endMs ?: 0L
}
