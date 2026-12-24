package com.novacut.editor.engine.whisper

import java.util.Locale

/**
 * The Whisper checkpoints ClearCut can download. Each is a separate, pinned,
 * hash-verified download into its own folder, so installing one never touches
 * the other.
 *
 * [ENGLISH_TINY] keeps the folder and pins it has always used, so existing
 * installs stay valid. [MULTILINGUAL_BASE] is onnx-community's int8 export of
 * whisper-base, which covers the 99 languages Whisper was trained on.
 *
 * New downloads fetch the merged decoder ([cachedDecoderPath]), which keeps each
 * step's attention keys and values so a token costs one decoder pass over itself.
 * The plain decoder ([decoderPath]) reruns the whole prefix every token. It's still
 * pinned so installs made before the merged decoder keep transcribing.
 */
enum class WhisperModel(
    internal val dirName: String,
    internal val baseUrl: String,
    internal val encoderPath: String,
    internal val decoderPath: String,
    internal val encoderSha256: String,
    internal val decoderSha256: String,
    internal val vocabSha256: String,
    internal val encoderBytes: Long,
    internal val decoderBytes: Long,
    internal val cachedDecoderPath: String,
    internal val cachedDecoderSha256: String,
    internal val cachedDecoderBytes: Long,
    internal val vocabBytes: Long,
    internal val minEncoderBytes: Long,
    internal val minDecoderBytes: Long,
) {
    ENGLISH_TINY(
        dirName = "whisper",
        baseUrl = "https://huggingface.co/onnx-community/whisper-tiny.en/resolve/2575352d61be1bf7225cf8f8b268a4678025fc58",
        encoderPath = "onnx/encoder_model.onnx",
        decoderPath = "onnx/decoder_model.onnx",
        encoderSha256 = "8c361b9430a5ef6619ee64b7fe06c725df19f36d508cc8b847064b34a888a3fe",
        decoderSha256 = "14f1d425a4821feeba77cf93eeeaf812ca816f2e3fec382b4f0fa93d29de710e",
        vocabSha256 = "f6bd25a65e4e63ca31360e9fb11c7e4f9a391a78385d640acd814092dd6eee4f",
        encoderBytes = 32_904_992L,
        decoderBytes = 118_395_947L,
        cachedDecoderPath = "onnx/decoder_model_merged.onnx",
        cachedDecoderSha256 = "33581ce4a48f9a59dad036a3939a24f290e0756e05387b977fe6f613460b495e",
        cachedDecoderBytes = 118_552_291L,
        vocabBytes = 999_186L,
        minEncoderBytes = 5L * 1024L * 1024L,
        minDecoderBytes = 5L * 1024L * 1024L,
    ),
    MULTILINGUAL_BASE(
        dirName = "whisper-base",
        baseUrl = "https://huggingface.co/onnx-community/whisper-base/resolve/27a07b4b52b3a4c5886134bb4320e93e1a4bbc7c",
        encoderPath = "onnx/encoder_model_int8.onnx",
        decoderPath = "onnx/decoder_model_int8.onnx",
        encoderSha256 = "ca6177401f86a2c6b4dc5f7fc02fbca680678906bd0c22f6d89f0b80f124253f",
        decoderSha256 = "c859636f4463dd5a9ea752546c6c7badeb48ab3e22b340cafef08a15552fcb2e",
        vocabSha256 = "50d6a919f0a0601d56a04eb583c780d18553aa388254ba3158eb6a00f13e2c1a",
        encoderBytes = 23_201_297L,
        decoderBytes = 53_310_178L,
        cachedDecoderPath = "onnx/decoder_model_merged_int8.onnx",
        cachedDecoderSha256 = "fa3ef9902734ce5ae6f9ef2bdb2ba9a6c4b5785b09f4f420ce036573dc9d090b",
        cachedDecoderBytes = 53_693_315L,
        vocabBytes = 1_036_584L,
        minEncoderBytes = 5L * 1024L * 1024L,
        minDecoderBytes = 5L * 1024L * 1024L,
    );

    internal val minVocabBytes: Long get() = 4L * 1024L
    /** What a new download fetches: the encoder, the merged decoder and the vocabulary. */
    internal val totalBytes: Long get() = encoderBytes + cachedDecoderBytes + vocabBytes

    internal val tokens: WhisperTokens
        get() = when (this) {
            ENGLISH_TINY -> WhisperTokens.ENGLISH
            MULTILINGUAL_BASE -> WhisperTokens.MULTILINGUAL
        }

    /** Whether this checkpoint can transcribe [language] (any BCP 47 tag or ISO 639 code). */
    fun handles(language: String): Boolean = tokens.handles(language)

    companion object {
        /**
         * The installed checkpoint that should transcribe [language], or null when none
         * of [ready] can. English stays on tiny.en when it's installed, so people who
         * only use English keep the smaller model.
         */
        fun choose(language: String, ready: Set<WhisperModel>): WhisperModel? {
            val code = WhisperLanguages.normalize(language)
            if (ENGLISH_TINY in ready && ENGLISH_TINY.handles(code)) return ENGLISH_TINY
            if (MULTILINGUAL_BASE in ready && MULTILINGUAL_BASE.handles(code)) return MULTILINGUAL_BASE
            return null
        }
    }
}

/**
 * Special-token numbering of one Whisper vocabulary. Values come from each pinned
 * revision's added_tokens.json and generation_config.json.
 */
internal class WhisperTokens private constructor(
    val eot: Int,
    val sot: Int,
    val noSpeech: Int,
    val noTimestamps: Int,
    val timestampBegin: Int,
    /** The transcribe task token, or -1 for an English-only vocabulary that takes no task. */
    private val transcribe: Int,
    /** Language codes in token order: language i is token sot + 1 + i. */
    val languages: List<String>,
    /** Text-token half of suppress_tokens: brackets, quotes, music notes and the like. */
    val nonSpeech: IntArray,
) {
    fun handles(language: String): Boolean = WhisperLanguages.normalize(language) in languages

    /**
     * The decoder prompt for [language], or null when this vocabulary can't transcribe it.
     * English-only models take the start token alone. Multilingual ones take the start
     * token, the language token and the transcribe task token.
     */
    fun prompt(language: String): IntArray? {
        val index = languages.indexOf(WhisperLanguages.normalize(language))
        if (index < 0) return null
        return if (transcribe < 0) intArrayOf(sot) else intArrayOf(sot, sot + 1 + index, transcribe)
    }

    companion object {
        val ENGLISH = WhisperTokens(
            eot = 50256,
            sot = 50257,
            noSpeech = 50361,
            noTimestamps = 50362,
            timestampBegin = 50363,
            transcribe = -1,
            languages = listOf("en"),
            nonSpeech = intArrayOf(
                1, 2, 7, 8, 9, 10, 14, 25, 26, 27, 28, 29, 31, 58, 59, 60, 61, 62, 63, 90, 91, 92, 93,
                357, 366, 438, 532, 685, 705, 796, 930, 1058, 1220, 1267, 1279, 1303, 1343, 1377, 1391,
                1635, 1782, 1875, 2162, 2361, 2488, 3467, 4008, 4211, 4600, 4808, 5299, 5855, 6329, 7203,
                9609, 9959, 10563, 10786, 11420, 11709, 11907, 13163, 13697, 13700, 14808, 15306, 16410,
                16791, 17992, 19203, 19510, 20724, 22305, 22935, 27007, 30109, 30420, 33409, 34949,
                40283, 40493, 40549, 47282, 49146,
            ),
        )

        val MULTILINGUAL = WhisperTokens(
            eot = 50257,
            sot = 50258,
            noSpeech = 50362,
            noTimestamps = 50363,
            timestampBegin = 50364,
            transcribe = 50359,
            languages = WhisperLanguages.MULTILINGUAL,
            nonSpeech = intArrayOf(
                1, 2, 7, 8, 9, 10, 14, 25, 26, 27, 28, 29, 31, 58, 59, 60, 61, 62, 63, 90, 91, 92, 93,
                359, 503, 522, 542, 873, 893, 902, 918, 922, 931, 1350, 1853, 1982, 2460, 2627, 3246,
                3253, 3268, 3536, 3846, 3961, 4183, 4667, 6585, 6647, 7273, 9061, 9383, 10428, 10929,
                11938, 12033, 12331, 12562, 13793, 14157, 14635, 15265, 15618, 16553, 16604, 18362,
                18956, 20075, 21675, 22520, 26130, 26161, 26435, 28279, 29464, 31650, 32302, 32470,
                36865, 42863, 47425, 49870, 50254,
            ),
        )
    }
}

/** Language codes as Whisper names them, and the mapping from Android locale tags. */
object WhisperLanguages {
    /** The multilingual checkpoints' languages in token order (tokenizer.json's LANGUAGES). */
    val MULTILINGUAL: List<String> = listOf(
        "en", "zh", "de", "es", "ru", "ko", "fr", "ja", "pt", "tr", "pl", "ca", "nl", "ar", "sv",
        "it", "id", "hi", "fi", "vi", "he", "uk", "el", "ms", "cs", "ro", "da", "hu", "ta", "no",
        "th", "ur", "hr", "bg", "lt", "la", "mi", "ml", "cy", "sk", "te", "fa", "lv", "bn", "sr",
        "az", "sl", "kn", "et", "mk", "br", "eu", "is", "hy", "ne", "mn", "bs", "kk", "sq", "sw",
        "gl", "mr", "pa", "si", "km", "sn", "yo", "so", "af", "oc", "ka", "be", "tg", "sd", "gu",
        "am", "yi", "lo", "uz", "fo", "ht", "ps", "tk", "nn", "mt", "sa", "lb", "my", "bo", "tl",
        "mg", "as", "tt", "haw", "ln", "ha", "ba", "jw", "su",
    )

    // Java's legacy codes and the Android tags whose Whisper code differs.
    private val ALIASES = mapOf(
        "iw" to "he",
        "in" to "id",
        "ji" to "yi",
        "nb" to "no",
        "jv" to "jw",
        "fil" to "tl",
    )

    /** "es-419", "pt_BR", "iw" and "ES" become "es", "pt", "he" and "es". */
    fun normalize(code: String): String {
        val base = code.trim().lowercase(Locale.ROOT).substringBefore('-').substringBefore('_')
        return ALIASES[base] ?: base
    }

    /**
     * The language Auto Captions should transcribe: the saved [preference], or the app's
     * own language when the preference is blank (the default).
     */
    fun resolve(preference: String, appLanguage: String): String =
        normalize(preference.ifBlank { appLanguage }).ifBlank { "en" }

    /** A saved preference is either blank (follow the app) or a language some checkpoint knows. */
    fun isValidPreference(preference: String): Boolean =
        preference.isBlank() || normalize(preference) in MULTILINGUAL

    /**
     * The language's name in [displayLocale], e.g. "Spanish", or "Español" in a Spanish
     * list. Pass [titleCase] false for a name inside a sentence ("los subtítulos en español").
     */
    fun displayName(
        code: String,
        displayLocale: Locale = Locale.getDefault(),
        titleCase: Boolean = true,
    ): String {
        val normalized = normalize(code)
        val tag = if (normalized == "jw") "jv" else normalized
        val name = Locale.forLanguageTag(tag).getDisplayLanguage(displayLocale)
        if (name.isBlank() || name.equals(tag, ignoreCase = true)) return normalized
        if (!titleCase) return name
        return name.replaceFirstChar { if (it.isLowerCase()) it.titlecase(displayLocale) else it.toString() }
    }
}
