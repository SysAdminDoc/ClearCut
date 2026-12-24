package com.novacut.editor.engine.whisper

/**
 * How a merged Whisper decoder (Optimum's export, `decoder_model_merged*.onnx`) carries
 * its attention cache from one greedy step to the next.
 *
 * The first step runs the whole prompt with [USE_CACHE_BRANCH] false and returns a
 * `present.N.*` tensor for every `past_key_values.N.*` input. Every later step feeds
 * only the newest token with [USE_CACHE_BRANCH] true:
 * - [decoderPast] inputs take the previous step's matching `present` outputs, which grow
 *   by one row each step;
 * - [encoderPast] inputs take the first step's outputs for the whole chunk. In the cached
 *   branch the encoder outputs are placeholders, so feeding those back would wipe the
 *   cross-attention.
 */
internal class WhisperCacheLayout private constructor(
    /** Every cache input, in a stable order. */
    val pastNames: List<String>,
) {
    val decoderPast: List<String> = pastNames.filter { ".decoder." in it }
    val encoderPast: List<String> = pastNames.filter { ".encoder." in it }

    /** The output that feeds [pastName] on the following step. */
    fun presentFor(pastName: String): String = PRESENT + pastName.removePrefix(PAST)

    companion object {
        const val USE_CACHE_BRANCH = "use_cache_branch"
        private const val PAST = "past_key_values"
        private const val PRESENT = "present"

        /**
         * The layout of a decoder with these input names, or null for a decoder without a
         * cache (the plain `decoder_model*.onnx`, which reruns the whole prefix every token).
         */
        fun of(inputNames: Collection<String>): WhisperCacheLayout? {
            if (USE_CACHE_BRANCH !in inputNames) return null
            val past = inputNames.filter { it.startsWith("$PAST.") }.sorted()
            if (past.isEmpty()) return null
            val layout = WhisperCacheLayout(past)
            // Every cache input has to be either a self-attention or a cross-attention tensor,
            // or the step loop wouldn't know where its next value comes from.
            if (layout.decoderPast.size + layout.encoderPast.size != past.size) return null
            if (layout.decoderPast.isEmpty() || layout.encoderPast.isEmpty()) return null
            return layout
        }
    }
}
