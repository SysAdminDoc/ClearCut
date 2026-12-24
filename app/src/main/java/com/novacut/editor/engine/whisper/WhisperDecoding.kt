package com.novacut.editor.engine.whisper

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Greedy decoding for Whisper's timestamp mode, after the reference decoder's
 * timestamp rules, and the step that turns generated tokens into timed segments.
 * Pure functions, so they can be checked without a model.
 *
 * The constants below are tiny.en's English-only numbering. Every function takes
 * a [WhisperTokens], so a multilingual checkpoint decodes with its own numbering
 * (everything from the start token on sits one higher there).
 */
internal object WhisperDecoding {
    const val EOT = 50256             // <|endoftext|>
    const val SOT = 50257             // <|startoftranscript|>
    const val NO_SPEECH = 50361       // <|nocaptions|>
    const val NO_TIMESTAMPS = 50362   // <|notimestamps|>
    const val TIMESTAMP_BEGIN = 50363 // <|0.00|>; each step is 20 ms

    private const val MS_PER_TIMESTAMP = 20L
    private const val MAX_INITIAL_TIMESTAMP_STEPS = 50 // the first segment starts by 1.00 s

    // The reference transcribe() defaults: no_speech_threshold and logprob_threshold.
    private const val NO_SPEECH_THRESHOLD = 0.6
    private const val LOG_PROBABILITY_THRESHOLD = -1.0

    // -60 dBFS RMS. Whispered speech recorded on a phone sits around -40 dBFS.
    private const val SPEECH_FLOOR_RMS = 0.001
    private const val SPEECH_WINDOW_SAMPLES = 1_600 // 100 ms at 16 kHz

    /**
     * Picks the next token from the last position's [logits], given the tokens
     * generated after the prompt so far. Returns [EOT] to stop. Overwrites
     * suppressed entries of [logits].
     */
    fun nextToken(
        logits: FloatArray,
        generated: List<Int>,
        tokens: WhisperTokens = WhisperTokens.ENGLISH,
        temperature: Double = 0.0,
        random: Random = Random.Default,
    ): Int {
        val timestampBegin = tokens.timestampBegin
        if (logits.size <= timestampBegin) return argmax(logits)

        // Special tokens and non-speech symbols never appear in a transcript:
        // <|startoftranscript|>, the language and task tokens, <|startofprev|>,
        // <|nocaptions|>, brackets and music notes. Left alone,
        // tiny.en also answers <|notimestamps|> and plain text, which gives no
        // segment boundaries at all.
        suppress(logits, tokens.sot, timestampBegin)
        for (token in tokens.nonSpeech) if (token < logits.size) logits[token] = Float.NEGATIVE_INFINITY
        if (generated.isEmpty()) {
            suppress(logits, 0, timestampBegin)
            suppress(logits, timestampBegin + MAX_INITIAL_TIMESTAMP_STEPS + 1, logits.size)
            return choose(logits, temperature, random)
        }

        val lastWasTimestamp = generated.last() >= timestampBegin
        val penultimateWasTimestamp = generated.size < 2 || generated[generated.size - 2] >= timestampBegin
        if (lastWasTimestamp) {
            if (penultimateWasTimestamp) {
                // An opening timestamp: text comes next.
                suppress(logits, timestampBegin, logits.size)
            } else {
                // A closing timestamp: the next segment opens, or decoding ends.
                suppress(logits, 0, tokens.eot)
            }
        }
        val lastTimestamp = generated.lastOrNull { it >= timestampBegin }
        if (lastTimestamp != null) {
            // Timestamps never go backwards, and a segment never has zero length.
            val floor = if (lastWasTimestamp && !penultimateWasTimestamp) lastTimestamp else lastTimestamp + 1
            suppress(logits, timestampBegin, floor.coerceAtMost(logits.size))
        }
        // When all timestamps together outweigh the likeliest single other token,
        // the segment ends here.
        if (timestampMassWins(logits, timestampBegin)) suppress(logits, 0, timestampBegin)
        return choose(logits, temperature, random)
    }

    /**
     * The model's no-speech probability, from the first step's logits at the start
     * token's position, before anything is suppressed.
     */
    fun noSpeechProbability(logits: FloatArray, tokens: WhisperTokens = WhisperTokens.ENGLISH): Double {
        if (logits.size <= tokens.noSpeech) return 0.0
        val total = logSumExp(logits)
        return if (total.isFinite()) exp(logits[tokens.noSpeech] - total) else 0.0
    }

    /** Log probability of [token] under logits that [nextToken] already filtered. */
    fun logProbability(logits: FloatArray, token: Int): Double = logits[token] - logSumExp(logits)

    /**
     * The reference decoder's silence check. A chunk is dropped only when the model
     * puts no-speech above 60% and the tokens it decoded, the closing EOT included,
     * average under -1 nats. Quiet speech the model is sure of keeps its captions.
     */
    fun isSilence(noSpeechProbability: Double, sumLogProbability: Double, generatedCount: Int): Boolean =
        noSpeechProbability > NO_SPEECH_THRESHOLD &&
            sumLogProbability / (generatedCount + 1) <= LOG_PROBABILITY_THRESHOLD

    /**
     * One chunk's decode steps, in the reference order: the no-speech probability
     * from the first step's untouched logits, then the token, then its log
     * probability under the logits [nextToken] filtered.
     */
    class ChunkDecode(
        private val tokens: WhisperTokens = WhisperTokens.ENGLISH,
        private val temperature: Double = 0.0,
        private val random: Random = Random.Default,
    ) {
        var noSpeechProbability = 0.0
            private set
        private var sumLogProbability = 0.0

        /**
         * [noSpeechLogits] is the start token's position on the first step. With a
         * multilingual prompt (start, language, task) that isn't the last position.
         */
        fun next(logits: FloatArray, generated: List<Int>, noSpeechLogits: FloatArray = logits): Int {
            if (generated.isEmpty()) noSpeechProbability = noSpeechProbability(noSpeechLogits, tokens)
            val token = nextToken(logits, generated, tokens, temperature, random)
            sumLogProbability += logProbability(logits, token)
            return token
        }

        fun isSilence(generatedCount: Int): Boolean =
            isSilence(noSpeechProbability, sumLogProbability, generatedCount)

        /** The reference avg_logprob: the closing EOT counts as a decoded token. */
        fun averageLogProbability(generatedCount: Int): Double = sumLogProbability / (generatedCount + 1)
    }

    /**
     * Whether the first [length] samples of [audio] are too quiet to contain speech: no
     * 100 ms window reaches the speech floor, so a short quiet phrase in an otherwise
     * silent chunk still counts.
     */
    fun isTooQuietForSpeech(audio: FloatArray, length: Int = audio.size): Boolean {
        val count = length.coerceIn(0, audio.size)
        var start = 0
        while (start < count) {
            val end = minOf(start + SPEECH_WINDOW_SAMPLES, count)
            var sumSquares = 0.0
            for (i in start until end) sumSquares += audio[i].toDouble() * audio[i]
            if (sqrt(sumSquares / (end - start)) >= SPEECH_FLOOR_RMS) return false
            start = end
        }
        return true
    }

    /**
     * Text between an opening and a closing timestamp becomes one segment. Text the
     * model ends without a closing timestamp runs to [chunkDurationMs].
     */
    fun segments(
        generated: List<Int>,
        chunkOffsetMs: Long,
        chunkDurationMs: Long,
        tokens: WhisperTokens = WhisperTokens.ENGLISH,
        decode: (List<Int>) -> String,
    ): List<WhisperSegment> {
        val segments = mutableListOf<WhisperSegment>()
        val text = mutableListOf<Int>()
        var startMs = 0L
        fun flush(endMs: Long) {
            if (text.isEmpty()) return
            val decoded = decode(text).trim()
            if (decoded.isNotBlank()) {
                segments += WhisperSegment(
                    startMs = chunkOffsetMs + startMs,
                    endMs = chunkOffsetMs + maxOf(endMs, startMs),
                    text = decoded,
                )
            }
            text.clear()
        }
        for (token in generated) {
            when {
                token >= tokens.timestampBegin -> {
                    val ms = (token - tokens.timestampBegin) * MS_PER_TIMESTAMP
                    flush(ms)
                    startMs = ms
                }
                token < tokens.eot -> text += token
            }
        }
        flush(chunkDurationMs)
        return segments
    }

    private fun timestampMassWins(logits: FloatArray, timestampBegin: Int): Boolean {
        var maxOther = Float.NEGATIVE_INFINITY
        for (i in 0 until timestampBegin) if (logits[i] > maxOther) maxOther = logits[i]
        var maxTimestamp = Float.NEGATIVE_INFINITY
        for (i in timestampBegin until logits.size) if (logits[i] > maxTimestamp) maxTimestamp = logits[i]
        if (maxTimestamp == Float.NEGATIVE_INFINITY) return false
        if (maxOther == Float.NEGATIVE_INFINITY) return true
        var sum = 0.0
        for (i in timestampBegin until logits.size) sum += exp((logits[i] - maxTimestamp).toDouble())
        return maxTimestamp + ln(sum) > maxOther
    }

    private fun logSumExp(logits: FloatArray): Double {
        var max = Float.NEGATIVE_INFINITY
        for (value in logits) if (value > max) max = value
        if (max == Float.NEGATIVE_INFINITY) return Double.NEGATIVE_INFINITY
        var sum = 0.0
        for (value in logits) sum += exp((value - max).toDouble())
        return max + ln(sum)
    }

    private fun suppress(logits: FloatArray, from: Int, until: Int) {
        for (i in from until until) logits[i] = Float.NEGATIVE_INFINITY
    }

    /**
     * Greedy at temperature 0. Above it, a draw from softmax(logits / temperature) over the
     * tokens [nextToken] left standing, which is how the reference fallback breaks a loop.
     */
    private fun choose(logits: FloatArray, temperature: Double, random: Random): Int {
        if (temperature <= 0.0) return argmax(logits)
        val best = argmax(logits)
        val top = logits[best]
        if (top == Float.NEGATIVE_INFINITY) return best
        var total = 0.0
        val weights = DoubleArray(logits.size) { i ->
            exp((logits[i] - top) / temperature).also { total += it }
        }
        var draw = random.nextDouble() * total
        for (i in weights.indices) {
            draw -= weights[i]
            if (draw <= 0.0 && weights[i] > 0.0) return i
        }
        return best
    }

    private fun argmax(logits: FloatArray): Int {
        var best = 0
        var bestLogit = Float.NEGATIVE_INFINITY
        for (i in logits.indices) {
            if (logits[i] > bestLogit) {
                bestLogit = logits[i]
                best = i
            }
        }
        return best
    }
}
