package com.novacut.editor.engine.whisper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class WhisperCacheLayoutTest {

    // Input names as onnx-community's whisper-tiny.en decoder_model_merged.onnx declares them
    // at the pinned revision: four layers, each with self- and cross-attention keys and values.
    private val mergedInputs = buildList {
        add("input_ids")
        add("encoder_hidden_states")
        for (layer in 0 until 4) {
            for (kind in listOf("decoder", "encoder")) {
                add("past_key_values.$layer.$kind.key")
                add("past_key_values.$layer.$kind.value")
            }
        }
        add("use_cache_branch")
    }

    @Test
    fun aMergedDecoderFeedsSelfAttentionForwardAndCrossAttentionFromTheFirstStep() {
        val found = WhisperCacheLayout.of(mergedInputs)
        assertNotNull(found)
        val layout = found!!

        assertEquals(16, layout.pastNames.size)
        assertEquals(8, layout.decoderPast.size)
        assertEquals(8, layout.encoderPast.size)
        // Each cache input is fed by the output with the same layer and kind.
        assertEquals("present.0.decoder.key", layout.presentFor("past_key_values.0.decoder.key"))
        assertEquals("present.3.encoder.value", layout.presentFor("past_key_values.3.encoder.value"))
        assertEquals(
            (0 until 4).flatMap { listOf("past_key_values.$it.decoder.key", "past_key_values.$it.decoder.value") }.sorted(),
            layout.decoderPast,
        )
    }

    @Test
    fun aDecoderWithoutACacheOrWithAnUnknownCacheInputKeepsThePlainLoop() {
        // decoder_model.onnx, the plain decoder older installs keep.
        assertNull(WhisperCacheLayout.of(listOf("input_ids", "encoder_hidden_states")))
        // Cache inputs without the branch switch can't be run step by step.
        assertNull(WhisperCacheLayout.of(mergedInputs - "use_cache_branch"))
        // A cache input that is neither self- nor cross-attention has no known source.
        assertNull(WhisperCacheLayout.of(mergedInputs + "past_key_values.0.alignment.key"))
    }
}
