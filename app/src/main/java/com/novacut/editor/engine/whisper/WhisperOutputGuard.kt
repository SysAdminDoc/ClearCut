package com.novacut.editor.engine.whisper

import java.util.zip.Deflater

/** Why a transcribed segment is worth a second look. Nothing here changes the text. */
enum class WhisperConcern {
    /** The text loops: it compresses too well, or a short phrase repeats back to back. */
    REPEAT_LOOP,

    /** The decoder's average log probability fell under the reference -1.0. */
    LOW_CONFIDENCE,

    /**
     * The model put no-speech above 60% yet decoded text it was sure of. The reference skips
     * a chunk only when both are low, so this is where Whisper writes words over silence.
     */
    SPEECH_OVER_SILENCE,
}

/**
 * The reference transcribe() checks (openai/whisper): a decode is retried at a higher
 * temperature when its text compresses better than 2.4 to 1 or its average log probability
 * is under -1.0, and whatever still fails after the retries is flagged for review.
 */
internal object WhisperOutputGuard {
    const val COMPRESSION_RATIO_THRESHOLD = 2.4
    const val LOG_PROBABILITY_THRESHOLD = -1.0
    const val NO_SPEECH_THRESHOLD = 0.6

    /**
     * The reference ladder stops at 1.0. Each rung is a whole extra decode of a 30-second
     * chunk on the phone's CPU, so ClearCut stops after three.
     */
    val FALLBACK_TEMPERATURES = listOf(0.2, 0.4, 0.6)

    /** A phrase of up to this many words repeated this many times in a row is a loop. */
    private const val MAX_LOOP_PHRASE_WORDS = 4
    private const val LOOP_REPEATS = 4

    /** UTF-8 length over zlib-compressed length, as zlib.compress measures it in the reference. */
    fun compressionRatio(text: String): Double {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty()) return 0.0
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
        try {
            deflater.setInput(bytes)
            deflater.finish()
            val buffer = ByteArray(bytes.size + 64)
            var compressed = 0
            while (!deflater.finished()) {
                compressed += deflater.deflate(buffer)
            }
            return bytes.size.toDouble() / compressed.coerceAtLeast(1)
        } finally {
            deflater.end()
        }
    }

    /** True when one to four words repeat four or more times back to back. */
    fun hasRepeatedPhrase(text: String): Boolean {
        val words = text.lowercase()
            .split(Regex("\\s+"))
            .map { it.trim { c -> !c.isLetterOrDigit() } }
            .filter { it.isNotEmpty() }
        for (size in 1..MAX_LOOP_PHRASE_WORDS) {
            var start = 0
            while (start + size * LOOP_REPEATS <= words.size) {
                val phrase = words.subList(start, start + size)
                var repeats = 1
                while (start + size * (repeats + 1) <= words.size &&
                    words.subList(start + size * repeats, start + size * (repeats + 1)) == phrase
                ) {
                    repeats++
                }
                if (repeats >= LOOP_REPEATS) return true
                start++
            }
        }
        return false
    }

    fun loops(text: String): Boolean =
        compressionRatio(text) > COMPRESSION_RATIO_THRESHOLD || hasRepeatedPhrase(text)

    /** The reference retry rule for one chunk's whole decoded text. */
    fun needsRetry(text: String, averageLogProbability: Double): Boolean =
        compressionRatio(text) > COMPRESSION_RATIO_THRESHOLD ||
            averageLogProbability < LOG_PROBABILITY_THRESHOLD

    /** What to flag on a segment, from its own text and its chunk's decode statistics. */
    fun concerns(
        segmentText: String,
        averageLogProbability: Double,
        noSpeechProbability: Double,
    ): Set<WhisperConcern> = buildSet {
        if (loops(segmentText)) add(WhisperConcern.REPEAT_LOOP)
        if (averageLogProbability < LOG_PROBABILITY_THRESHOLD) add(WhisperConcern.LOW_CONFIDENCE)
        if (noSpeechProbability > NO_SPEECH_THRESHOLD && averageLogProbability >= LOG_PROBABILITY_THRESHOLD) {
            add(WhisperConcern.SPEECH_OVER_SILENCE)
        }
    }

    /**
     * Joins back-to-back segments with the same text (under 200 ms apart) into one. Four or
     * more in a row is the model stuck on a phrase, so the joined segment is flagged.
     */
    fun mergeRepeats(segments: List<WhisperSegment>): List<WhisperSegment> {
        val merged = mutableListOf<WhisperSegment>()
        var copies = 0
        for (segment in segments) {
            val previous = merged.lastOrNull()
            if (previous != null && segment.startMs - previous.endMs < 200 && segment.text == previous.text) {
                copies++
                val concerns = previous.concerns + segment.concerns +
                    if (copies >= LOOP_REPEATS) setOf(WhisperConcern.REPEAT_LOOP) else emptySet()
                merged[merged.lastIndex] = previous.copy(endMs = segment.endMs, concerns = concerns)
            } else {
                merged += segment
                copies = 1
            }
        }
        return merged
    }

    /** One decode of a chunk at one temperature. */
    data class Attempt<T>(
        val result: T,
        val text: String,
        val averageLogProbability: Double,
    ) {
        val passes: Boolean get() = !needsRetry(text, averageLogProbability)
    }

    /**
     * The decode to keep: the first that passes, as the reference does. When none passes, the
     * one with the least looping text, then the most confident, so a broken loop beats the
     * greedy decode that produced it.
     */
    fun <T> pick(attempts: List<Attempt<T>>): Attempt<T>? =
        attempts.firstOrNull { it.passes } ?: attempts.minWithOrNull(
            compareBy<Attempt<T>> { compressionRatio(it.text) > COMPRESSION_RATIO_THRESHOLD }
                .thenByDescending { it.averageLogProbability }
        )
}
