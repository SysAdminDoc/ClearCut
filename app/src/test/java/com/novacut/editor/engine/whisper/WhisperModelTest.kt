package com.novacut.editor.engine.whisper

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Token numbers come from the pinned revisions' added_tokens.json and
 * generation_config.json (whisper-tiny.en 2575352d, whisper-base 27a07b4b).
 */
class WhisperModelTest {

    @Test
    fun eachVocabularyBuildsItsOwnPrompt() {
        // tiny.en: start token alone.
        assertArrayEquals(intArrayOf(50257), WhisperTokens.ENGLISH.prompt("en-US"))
        assertNull(WhisperTokens.ENGLISH.prompt("es"))
        // whisper-base: start, Spanish (the fourth language), transcribe.
        assertArrayEquals(intArrayOf(50258, 50262, 50359), WhisperTokens.MULTILINGUAL.prompt("es-419"))
        assertArrayEquals(intArrayOf(50258, 50259, 50359), WhisperTokens.MULTILINGUAL.prompt("en"))
        // Java's legacy Hebrew code maps to Whisper's "he", token 50279.
        assertArrayEquals(intArrayOf(50258, 50279, 50359), WhisperTokens.MULTILINGUAL.prompt("iw"))
        assertEquals(99, WhisperLanguages.MULTILINGUAL.size)
        assertEquals(50357, 50259 + WhisperLanguages.MULTILINGUAL.lastIndex)
    }

    @Test
    fun aLanguageNoInstalledModelKnowsIsRefusedInsteadOfDecodedAsEnglish() {
        val englishOnly = setOf(WhisperModel.ENGLISH_TINY)
        val both = setOf(WhisperModel.ENGLISH_TINY, WhisperModel.MULTILINGUAL_BASE)

        assertNull(WhisperModel.choose("es", englishOnly))
        assertEquals(WhisperModel.ENGLISH_TINY, WhisperModel.choose("en_GB", englishOnly))
        assertEquals(WhisperModel.MULTILINGUAL_BASE, WhisperModel.choose("es", both))
        // English keeps the smaller model when it's installed.
        assertEquals(WhisperModel.ENGLISH_TINY, WhisperModel.choose("en", both))
        assertEquals(WhisperModel.MULTILINGUAL_BASE, WhisperModel.choose("en", setOf(WhisperModel.MULTILINGUAL_BASE)))
        // Zulu isn't one of Whisper's languages.
        assertNull(WhisperModel.choose("zu", both))
    }

    @Test
    fun theCaptionLanguageFollowsTheAppUntilOneIsPicked() {
        assertEquals("es", WhisperLanguages.resolve(preference = "", appLanguage = "es"))
        assertEquals("fr", WhisperLanguages.resolve(preference = "fr", appLanguage = "es"))
        assertEquals("he", WhisperLanguages.resolve(preference = "", appLanguage = "iw"))
        assertEquals("en", WhisperLanguages.resolve(preference = "", appLanguage = ""))
    }

    @Test
    fun multilingualNumberingSegmentsOnItsOwnTimestampsAndEndToken() {
        val tokens = WhisperTokens.MULTILINGUAL
        val vocabSize = 51865
        val first = FloatArray(vocabSize) { -100f }.also {
            it[400] = 5f // plain text scores higher, but the first token must be a timestamp
            it[50364 + 10] = 3f
        }
        assertEquals(50364 + 10, WhisperDecoding.nextToken(first, emptyList(), tokens))

        // 0.20 s, text, 1.00 s, then tiny.en's end token (50256) is plain text here.
        val generated = listOf(50364 + 10, 400, 50256, 50364 + 50)
        val segments = WhisperDecoding.segments(generated, 0L, 30_000L, tokens) { ids -> ids.joinToString(",") }
        assertEquals(listOf(WhisperSegment(200L, 1_000L, "400,50256")), segments)
    }
}
