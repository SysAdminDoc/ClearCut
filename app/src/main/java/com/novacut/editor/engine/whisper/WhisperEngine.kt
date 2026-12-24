package com.novacut.editor.engine.whisper

import android.content.Context
import android.media.MediaCodec
import com.novacut.editor.engine.AppLog
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import androidx.annotation.VisibleForTesting
import com.novacut.editor.engine.AudioDecodeBudget
import com.novacut.editor.engine.CodecInstanceBudget
import com.novacut.editor.engine.ModelDownloadManager
import com.novacut.editor.engine.OnnxSessionFactory
import com.novacut.editor.engine.outputPcmLayout
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random
import com.novacut.editor.engine.redacted

data class WhisperSegment(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    /** What [WhisperOutputGuard] found worth checking. Empty for a clean segment. */
    val concerns: Set<WhisperConcern> = emptySet(),
)

enum class WhisperModelState {
    NOT_DOWNLOADED, DOWNLOADING, READY, ERROR
}

@Singleton
class WhisperEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val modelDownloadManager: ModelDownloadManager
) {
    /** One checkpoint's folder, its state and its parsed vocabulary. */
    private inner class Installation(val model: WhisperModel) {
        val dir = File(context.filesDir, model.dirName)
        val encoderFile = File(dir, "encoder_model.onnx")
        /** The plain decoder installs made before the merged one still have. */
        val decoderFile = File(dir, "decoder_model.onnx")
        /** The merged decoder with an attention cache, which new downloads fetch. */
        val cachedDecoderFile = File(dir, "decoder_model_merged.onnx")
        val vocabFile = File(dir, "vocab.json")
        val state = MutableStateFlow(
            if (hasMinimumFiles()) WhisperModelState.READY else WhisperModelState.NOT_DOWNLOADED
        )
        val readOnlyState: StateFlow<WhisperModelState> = state.asStateFlow()
        val progress = MutableStateFlow(0f)
        val readOnlyProgress: StateFlow<Float> = progress.asStateFlow()
        @Volatile var vocab: Map<Int, String>? = null

        fun hasMinimumFiles(): Boolean =
            encoderFile.exists() && encoderFile.length() >= model.minEncoderBytes &&
                (hasMinimumBytes(cachedDecoderFile) || hasMinimumBytes(decoderFile)) &&
                vocabFile.exists() && vocabFile.length() >= model.minVocabBytes

        private fun hasMinimumBytes(decoder: File): Boolean =
            decoder.exists() && decoder.length() >= model.minDecoderBytes

        private fun verifiedCachedDecoder(): File? = cachedDecoderFile.takeIf {
            ModelDownloadManager.verifyChecksumOrDelete(it, model.minDecoderBytes, model.cachedDecoderSha256)
        }

        private fun verifiedPlainDecoder(): File? = decoderFile.takeIf {
            ModelDownloadManager.verifyChecksumOrDelete(it, model.minDecoderBytes, model.decoderSha256)
        }

        /**
         * The decoder to load when the encoder and vocabulary verify too, else null. The
         * merged decoder wins; [preferPlain] lets the device test run the old path beside it.
         */
        fun verifiedDecoder(preferPlain: Boolean = false): File? {
            val encoderOk = ModelDownloadManager.verifyChecksumOrDelete(
                file = encoderFile,
                minimumBytes = model.minEncoderBytes,
                expectedSha256 = model.encoderSha256,
            )
            if (!encoderOk) return null
            val decoder = if (preferPlain) {
                verifiedPlainDecoder() ?: verifiedCachedDecoder()
            } else {
                verifiedCachedDecoder() ?: verifiedPlainDecoder()
            } ?: return null
            val vocabOk = ModelDownloadManager.verifyChecksumOrDelete(
                file = vocabFile,
                minimumBytes = model.minVocabBytes,
                expectedSha256 = model.vocabSha256,
            )
            return decoder.takeIf { vocabOk }
        }

        fun hasVerifiedFiles(): Boolean = verifiedDecoder() != null

        /** READY when verified files are on disk, otherwise [fallback]. */
        fun settle(fallback: WhisperModelState) {
            state.value = if (hasVerifiedFiles()) WhisperModelState.READY else fallback
            progress.value = 0f
        }

        fun sizeBytes(): Long =
            if (dir.exists()) dir.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L else 0L
    }

    private val installations = WhisperModel.entries.associateWith { Installation(it) }
    private fun installation(model: WhisperModel): Installation = installations.getValue(model)

    /** tiny.en's state. The English model is the one every older screen shows. */
    val modelState: StateFlow<WhisperModelState> = installation(WhisperModel.ENGLISH_TINY).readOnlyState
    val downloadProgress: StateFlow<Float> = installation(WhisperModel.ENGLISH_TINY).readOnlyProgress

    val multilingualModelState: StateFlow<WhisperModelState> =
        installation(WhisperModel.MULTILINGUAL_BASE).readOnlyState
    val multilingualDownloadProgress: StateFlow<Float> =
        installation(WhisperModel.MULTILINGUAL_BASE).readOnlyProgress

    @Volatile private var ortEnv: OrtEnvironment? = null

    /** Loads the plain decoder when both are installed, so a device test can compare the two paths. */
    @VisibleForTesting
    @Volatile internal var preferPlainDecoder = false

    companion object {
        private const val MAX_DECODE_TOKENS = 224

        fun estimateModelSizeMB(): Int = 146
    }

    /** Re-checks every checkpoint on disk and returns tiny.en's state. */
    fun refreshModelState(): WhisperModelState {
        WhisperModel.entries.forEach { refreshModelState(it) }
        return modelState.value
    }

    fun refreshModelState(model: WhisperModel): WhisperModelState {
        val install = installation(model)
        val state = when {
            !install.hasMinimumFiles() -> WhisperModelState.NOT_DOWNLOADED
            install.hasVerifiedFiles() -> WhisperModelState.READY
            else -> WhisperModelState.ERROR
        }
        install.state.value = state
        return state
    }

    /** Whether any checkpoint is installed. */
    fun isReady(): Boolean = WhisperModel.entries.any { isReady(it) }

    fun isReady(model: WhisperModel): Boolean {
        val install = installation(model)
        return install.state.value == WhisperModelState.READY && install.hasMinimumFiles()
    }

    /** The installed checkpoint that will transcribe [language], or null when none can. */
    fun modelFor(language: String): WhisperModel? =
        WhisperModel.choose(language, WhisperModel.entries.filterTo(mutableSetOf<WhisperModel>()) { isReady(it) })

    /**
     * Downloads one checkpoint from its pinned Hugging Face revision. Every file is
     * size-capped and SHA-256 checked before the model is marked ready.
     */
    suspend fun downloadModel(
        model: WhisperModel = WhisperModel.ENGLISH_TINY,
        wifiOnly: Boolean = false,
        onProgress: (Float) -> Unit = {}
    ): Boolean = withContext(Dispatchers.IO) {
        val install = installation(model)
        val name = if (model == WhisperModel.ENGLISH_TINY) "Whisper" else "Multilingual Whisper"
        try {
            install.state.value = WhisperModelState.DOWNLOADING
            install.progress.value = 0f
            install.dir.mkdirs()

            val files = listOf(
                ModelDownloadManager.ModelFile(
                    url = "${model.baseUrl}/${model.encoderPath}",
                    targetFile = install.encoderFile,
                    minimumBytes = model.minEncoderBytes,
                    estimatedBytes = model.encoderBytes,
                    maxBytes = model.encoderBytes,
                    displayName = "$name encoder",
                    sha256 = model.encoderSha256,
                    checksumRequired = true
                ),
                ModelDownloadManager.ModelFile(
                    url = "${model.baseUrl}/${model.cachedDecoderPath}",
                    targetFile = install.cachedDecoderFile,
                    minimumBytes = model.minDecoderBytes,
                    estimatedBytes = model.cachedDecoderBytes,
                    maxBytes = model.cachedDecoderBytes,
                    displayName = "$name decoder",
                    sha256 = model.cachedDecoderSha256,
                    checksumRequired = true
                ),
                ModelDownloadManager.ModelFile(
                    url = "${model.baseUrl}/vocab.json",
                    targetFile = install.vocabFile,
                    minimumBytes = model.minVocabBytes,
                    estimatedBytes = model.vocabBytes,
                    maxBytes = model.vocabBytes,
                    displayName = "$name vocabulary",
                    sha256 = model.vocabSha256,
                    checksumRequired = true
                )
            )

            modelDownloadManager.downloadFiles(
                files = files,
                totalEstimateBytes = model.totalBytes,
                connectTimeoutMs = 30_000,
                readTimeoutMs = 60_000,
                wifiOnly = wifiOnly
            ) { progress ->
                install.progress.value = progress.coerceIn(0f, 0.99f)
                onProgress(install.progress.value)
            }

            install.progress.value = 1f
            onProgress(1f)
            install.vocab = null
            if (install.hasVerifiedFiles()) {
                // The merged decoder replaces the plain one, so an older install's copy goes.
                if (install.cachedDecoderFile.isFile) install.decoderFile.delete()
                install.state.value = WhisperModelState.READY
                true
            } else {
                install.state.value = WhisperModelState.ERROR
                false
            }
        } catch (e: ModelDownloadManager.MeteredNetworkException) {
            install.settle(WhisperModelState.NOT_DOWNLOADED)
            throw e
        } catch (e: CancellationException) {
            // User cancel is not a model failure. The generic catch below would
            // otherwise swallow it and surface a bogus ERROR state.
            install.settle(WhisperModelState.NOT_DOWNLOADED)
            throw e
        } catch (e: Exception) {
            AppLog.w("WhisperEngine", "$name download failed", e)
            install.settle(WhisperModelState.ERROR)
            false
        }
    }

    /**
     * Transcribe audio from a video/audio URI.
     * Returns timed segments with transcribed text.
     */
    suspend fun transcribe(
        uri: Uri,
        language: String = "en",
        onProgress: (Float) -> Unit = {}
    ): List<WhisperSegment> = withContext(Dispatchers.IO) {
        // Callers check modelFor() first, so a language no installed checkpoint
        // knows is refused there with a reason. Here it just yields nothing.
        val model = modelFor(language) ?: return@withContext emptyList()
        val prompt = model.tokens.prompt(language) ?: return@withContext emptyList()
        val install = installation(model)
        val decoderFile = install.verifiedDecoder(preferPlainDecoder)
        if (decoderFile == null) {
            install.state.value = WhisperModelState.ERROR
            return@withContext emptyList()
        }

        onProgress(0.05f)

        // Step 1: Decode audio to PCM
        val (pcm, sampleRate) = decodeAudioToPcm(uri) ?: return@withContext emptyList()
        onProgress(0.15f)

        // Step 2: Resample to 16kHz if needed
        val audio16k = if (sampleRate != WhisperMel.SAMPLE_RATE) {
            resample(pcm, sampleRate, WhisperMel.SAMPLE_RATE)
        } else pcm
        onProgress(0.20f)

        // Step 3: Process in 30-second chunks
        val chunkSamples = WhisperMel.N_SAMPLES
        val numChunks = ((audio16k.size + chunkSamples - 1) / chunkSamples).coerceAtLeast(1)
        val allSegments = mutableListOf<WhisperSegment>()

        // Load vocab if not loaded
        if (install.vocab == null) loadVocab(install)
        val v = install.vocab ?: return@withContext emptyList()

        // Create ONNX sessions
        val env = ortEnv ?: OrtEnvironment.getEnvironment().also { ortEnv = it }
        var encoderHandle: OnnxSessionFactory.SessionHandle? = null
        var decoderHandle: OnnxSessionFactory.SessionHandle? = null

        try {
            try {
                encoderHandle = OnnxSessionFactory.createSession(env, install.encoderFile.absolutePath)
                decoderHandle = OnnxSessionFactory.createSession(env, decoderFile.absolutePath)
            } catch (e: Exception) {
                AppLog.e("WhisperEngine", "Failed to create ONNX sessions (model may be corrupt)", e)
                return@withContext emptyList()
            }
            val encoderSession = requireNotNull(encoderHandle).session
            val decoderSession = requireNotNull(decoderHandle).session
            val cacheLayout = WhisperCacheLayout.of(decoderSession.inputNames)

            for (chunk in 0 until numChunks) {
                // Long inputs mean many 30s chunks — honor cancellation per chunk.
                ensureActive()
                val chunkStart = chunk * chunkSamples
                val chunkAudio = FloatArray(chunkSamples)
                val copyLen = minOf(chunkSamples, audio16k.size - chunkStart)
                if (copyLen > 0) System.arraycopy(audio16k, chunkStart, chunkAudio, 0, copyLen)

                val chunkOffsetMs = (chunkStart.toLong() * 1000L) / WhisperMel.SAMPLE_RATE
                val chunkDurationMs = (copyLen.coerceAtLeast(0).toLong() * 1000L) / WhisperMel.SAMPLE_RATE

                // Whisper answers silence with "you" or "Thank you." while its no-speech
                // check lets the guess through, so audio too quiet to hold speech is skipped.
                if (WhisperDecoding.isTooQuietForSpeech(chunkAudio, copyLen)) {
                    onProgress(0.20f + 0.3f * (chunk + 1f) / numChunks)
                    continue
                }

                // Compute mel spectrogram
                val mel = WhisperMel.compute(chunkAudio)
                onProgress(0.20f + 0.3f * (chunk + 0.3f) / numChunks)

                // Run encoder
                val encoderOutput = runEncoder(env, encoderSession, mel)
                    ?: continue
                onProgress(0.20f + 0.3f * (chunk + 0.6f) / numChunks)

                // Run decoder (greedy with timestamps). Always close encoderOutput, even on exception.
                try {
                    val segments = runDecoder(
                        env, decoderSession, cacheLayout, encoderOutput, v, chunkOffsetMs, chunkDurationMs,
                        model.tokens, prompt,
                    )
                    allSegments.addAll(segments)
                } finally {
                    try { encoderOutput.close() } catch (e: Exception) { AppLog.w("WhisperEngine", "encoderOutput close failed", e) }
                }
                onProgress(0.20f + 0.3f * (chunk + 1f) / numChunks)
            }
        } finally {
            try {
                encoderHandle?.close()
            } finally {
                decoderHandle?.close()
            }
        }

        onProgress(1f)

        // Back-to-back copies of the same text become one segment
        WhisperOutputGuard.mergeRepeats(allSegments)
    }

    private fun runEncoder(
        env: OrtEnvironment,
        session: OrtSession,
        mel: FloatArray
    ): OnnxTensor? {
        val inputShape = longArrayOf(1, WhisperMel.N_MELS.toLong(), WhisperMel.N_FRAMES.toLong())
        val inputBuffer = FloatBuffer.wrap(mel)
        val inputTensor = OnnxTensor.createTensor(env, inputBuffer, inputShape)

        var results: OrtSession.Result? = null
        return try {
            results = session.run(mapOf("input_features" to inputTensor))
            val output = results.firstOrNull()?.value as? OnnxTensor ?: return null
            // Clone the tensor data before closing results so caller owns a fresh OnnxTensor.
            val data = output.floatBuffer
            val cloned = FloatArray(data.remaining())
            data.get(cloned)
            val shape = output.info.shape
            OnnxTensor.createTensor(env, FloatBuffer.wrap(cloned), shape)
        } catch (e: Exception) {
            AppLog.w("WhisperEngine", "Encoder run failed", e)
            null
        } finally {
            try { results?.close() } catch (e: Exception) { AppLog.w("WhisperEngine", "results close failed", e) }
            try { inputTensor.close() } catch (e: Exception) { AppLog.w("WhisperEngine", "inputTensor close failed", e) }
        }
    }

    // Suspend so each greedy step can honor cancellation (mirrors decodeAudioToPcm:
    // no CoroutineScope receiver here, so use currentCoroutineContext()).
    private suspend fun runDecoder(
        env: OrtEnvironment,
        session: OrtSession,
        cacheLayout: WhisperCacheLayout?,
        encoderOutput: OnnxTensor,
        vocab: Map<Int, String>,
        chunkOffsetMs: Long,
        chunkDurationMs: Long,
        special: WhisperTokens,
        prompt: IntArray,
    ): List<WhisperSegment> {
        // Greedy first. A decode that loops or isn't sure of itself is tried again at rising
        // temperatures, the reference fallback, and the first that passes is kept.
        val attempts = mutableListOf<WhisperOutputGuard.Attempt<Pair<WhisperDecoding.ChunkDecode, List<Int>>>>()
        for (temperature in listOf(0.0) + WhisperOutputGuard.FALLBACK_TEMPERATURES) {
            // Seeded per chunk and rung, so the same audio always gives the same captions.
            val random = Random(chunkOffsetMs * 31L + (temperature * 10).toLong())
            val decode = WhisperDecoding.ChunkDecode(special, temperature, random)
            val startedNs = System.nanoTime()
            val generated = if (cacheLayout != null) {
                decodeChunkCached(env, session, cacheLayout, encoderOutput, special, prompt, decode)
            } else {
                decodeChunk(env, session, encoderOutput, special, prompt, decode)
            }
            AppLog.i(
                "WhisperEngine",
                "Decoded the chunk at ${chunkOffsetMs}ms: ${generated.size} tokens in " +
                    "${(System.nanoTime() - startedNs) / 1_000_000}ms " +
                    "(${if (cacheLayout != null) "cached" else "uncached"} decoder, temperature $temperature)",
            )
            // Silence is skipped, never retried.
            if (decode.isSilence(generated.size)) return emptyList()
            val text = decodeTokens(generated.filter { it < special.eot }, vocab)
            val attempt = WhisperOutputGuard.Attempt(
                decode to generated,
                text,
                decode.averageLogProbability(generated.size),
            )
            attempts += attempt
            if (attempt.passes) break
        }
        val chosen = WhisperOutputGuard.pick(attempts) ?: return emptyList()
        val (decode, generated) = chosen.result
        return WhisperDecoding.segments(generated, chunkOffsetMs, chunkDurationMs, special) { decodeTokens(it, vocab) }
            .map { segment ->
                segment.copy(
                    concerns = WhisperOutputGuard.concerns(
                        segment.text,
                        chosen.averageLogProbability,
                        decode.noSpeechProbability,
                    )
                )
            }
    }

    private suspend fun decodeChunk(
        env: OrtEnvironment,
        session: OrtSession,
        encoderOutput: OnnxTensor,
        special: WhisperTokens,
        prompt: IntArray,
        decode: WhisperDecoding.ChunkDecode,
    ): List<Int> {
        // tiny.en takes the start token alone. A multilingual checkpoint takes the
        // start, language and transcribe tokens, so it can't drift into English.
        val tokens = prompt.mapTo(mutableListOf<Long>()) { it.toLong() }
        val generated = mutableListOf<Int>()

        for (step in 0 until MAX_DECODE_TOKENS) {
            currentCoroutineContext().ensureActive()
            val inputIds = LongBuffer.wrap(tokens.toLongArray())
            val inputShape = longArrayOf(1, tokens.size.toLong())
            var idTensor: OnnxTensor? = OnnxTensor.createTensor(env, inputIds, inputShape)
            var results: OrtSession.Result? = null

            val nextToken: Int
            try {
                results = session.run(mapOf(
                    "input_ids" to idTensor,
                    "encoder_hidden_states" to encoderOutput
                ))

                val logits = results.firstOrNull()?.value as? OnnxTensor
                if (logits == null) break
                nextToken = nextTokenFrom(logits, generated, decode) ?: break
            } catch (e: Exception) {
                AppLog.w("WhisperEngine", "Decoder step $step failed; keeping the text decoded so far", e)
                break
            } finally {
                results?.close()
                idTensor?.close()
                idTensor = null
            }

            if (nextToken == special.eot) break
            tokens.add(nextToken.toLong())
            generated.add(nextToken)
        }
        return generated
    }

    /**
     * The same greedy loop over a merged decoder, keeping each step's attention cache
     * (see [WhisperCacheLayout]). The first step runs the whole prompt, every later one
     * only the newest token, so a chunk costs one pass per token instead of one pass over
     * the whole prefix per token.
     */
    private suspend fun decodeChunkCached(
        env: OrtEnvironment,
        session: OrtSession,
        layout: WhisperCacheLayout,
        encoderOutput: OnnxTensor,
        special: WhisperTokens,
        prompt: IntArray,
        decode: WhisperDecoding.ChunkDecode,
    ): List<Int> {
        val generated = mutableListOf<Int>()
        val cacheShape = (session.inputInfo[layout.decoderPast.first()]?.info as? TensorInfo)?.shape
        val heads = cacheShape?.getOrNull(1) ?: -1L
        val headDim = cacheShape?.getOrNull(3) ?: -1L
        if (heads <= 0L || headDim <= 0L) {
            AppLog.e("WhisperEngine", "Merged decoder cache has no fixed head size: ${cacheShape?.toList()}")
            return generated
        }
        val owned = mutableListOf<OnnxTensor>()
        var first: OrtSession.Result? = null
        var previous: OrtSession.Result? = null
        try {
            // The first step's branch never reads the cache, but every input still needs a
            // tensor, so one zero row stands in for all of them.
            val placeholder = OnnxTensor.createTensor(
                env,
                FloatBuffer.allocate((heads * headDim).toInt()),
                longArrayOf(1, heads, 1, headDim),
            ).also(owned::add)
            val noCache = OnnxTensor.createTensor(env, booleanArrayOf(false)).also(owned::add)
            val useCache = OnnxTensor.createTensor(env, booleanArrayOf(true)).also(owned::add)
            var input = LongArray(prompt.size) { prompt[it].toLong() }

            for (step in 0 until MAX_DECODE_TOKENS) {
                currentCoroutineContext().ensureActive()
                val idTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(input), longArrayOf(1, input.size.toLong()))
                val nextToken: Int
                try {
                    val feed = HashMap<String, OnnxTensor>(layout.pastNames.size + 3)
                    feed["input_ids"] = idTensor
                    feed["encoder_hidden_states"] = encoderOutput
                    val firstStep = first
                    val lastStep = previous
                    if (firstStep == null || lastStep == null) {
                        feed[WhisperCacheLayout.USE_CACHE_BRANCH] = noCache
                        layout.pastNames.forEach { feed[it] = placeholder }
                    } else {
                        feed[WhisperCacheLayout.USE_CACHE_BRANCH] = useCache
                        layout.decoderPast.forEach { feed[it] = lastStep.tensor(layout.presentFor(it)) }
                        layout.encoderPast.forEach { feed[it] = firstStep.tensor(layout.presentFor(it)) }
                    }
                    val result = session.run(feed)
                    // The first step's encoder cache feeds every step, so it stays open to the end.
                    if (first == null) first = result else if (previous !== first) previous?.close()
                    previous = result
                    val logits = result.get("logits").orElse(null) as? OnnxTensor ?: break
                    nextToken = nextTokenFrom(logits, generated, decode) ?: break
                } catch (e: Exception) {
                    AppLog.w("WhisperEngine", "Cached decoder step $step failed; keeping the text decoded so far", e)
                    break
                } finally {
                    idTensor.close()
                }

                if (nextToken == special.eot) break
                generated.add(nextToken)
                input = longArrayOf(nextToken.toLong())
            }
        } finally {
            if (previous !== first) previous?.close()
            first?.close()
            owned.forEach { it.close() }
        }
        return generated
    }

    private fun OrtSession.Result.tensor(name: String): OnnxTensor =
        get(name).orElse(null) as? OnnxTensor ?: error("The merged decoder returned no $name")

    /**
     * The next token from one step's logits, or null when the output is malformed (a rank
     * under 3 or an empty dimension), which ends the chunk with the text decoded so far.
     */
    private fun nextTokenFrom(
        logits: OnnxTensor,
        generated: List<Int>,
        decode: WhisperDecoding.ChunkDecode,
    ): Int? {
        val shape = logits.info.shape
        if (shape.size < 3) {
            AppLog.e("WhisperEngine", "Decoder logits have unexpected rank ${shape.size}; aborting")
            return null
        }
        val logitsData = logits.floatBuffer
        val vocabSize = shape[2].toInt()
        val seqLen = shape[1].toInt()
        if (vocabSize <= 0 || seqLen <= 0) {
            AppLog.e("WhisperEngine", "Decoder logits have non-positive dims: shape=${shape.toList()}")
            return null
        }
        // Logits for the last token position
        val lastOffset = (seqLen - 1) * vocabSize
        val scores = FloatArray(vocabSize) { logitsData.get(lastOffset + it) }
        // No-speech is read where the start token sits, position 0.
        val noSpeechScores = if (generated.isEmpty() && seqLen > 1) {
            FloatArray(vocabSize) { logitsData.get(it) }
        } else {
            scores
        }
        return decode.next(scores, generated, noSpeechScores)
    }

    private fun decodeTokens(tokenIds: List<Int>, vocab: Map<Int, String>): String {
        val sb = StringBuilder()
        for (id in tokenIds) {
            val text = vocab[id] ?: continue
            // Whisper GPT-2 vocab uses Unicode byte encoding (e.g. "Ġ" = space prefix)
            sb.append(text)
        }
        return Gpt2ByteDecoder.decode(sb.toString())
    }

    private fun loadVocab(install: Installation) {
        val vocabFile = install.vocabFile
        if (!vocabFile.exists()) return
        try {
            val json = JSONObject(vocabFile.readText(Charsets.UTF_8))
            val map = mutableMapOf<Int, String>()
            json.keys().forEach { key ->
                val tokenId = json.getInt(key)
                map[tokenId] = key
            }
            install.vocab = map
        } catch (e: Exception) {
            AppLog.w("WhisperEngine", "Failed to load vocab from $vocabFile", e)
        }
    }

    /**
     * Decode audio from URI to mono float32 PCM.
     * Returns (samples, sampleRate) or null on failure.
     */
    private suspend fun decodeAudioToPcm(uri: Uri): Pair<FloatArray, Int>? {
        val extractor = MediaExtractor()
        val pcmDecode = AudioDecodeBudget.startDecode()
        try {
            extractor.setDataSource(context, uri, null)

            var audioIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val tf = extractor.getTrackFormat(i)
                if (tf.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    audioIndex = i
                    format = tf
                    break
                }
            }
            if (audioIndex < 0 || format == null) return null

            extractor.selectTrack(audioIndex)
            var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            if (sampleRate <= 0 || channels <= 0) return null
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null

            val decoderLease = CodecInstanceBudget.acquireDecoder(mime)
            val decoder = decoderLease.resource
            val chunks = mutableListOf<FloatArray>()
            var totalSamples = 0

            try {
                decoder.configure(format, null, null, 0)
                decoder.start()
                val bufferInfo = MediaCodec.BufferInfo()
                var eos = false

                while (!eos) {
                    currentCoroutineContext().ensureActive()
                    val inIdx = decoder.dequeueInputBuffer(10000)
                    if (inIdx >= 0) {
                        val buf = decoder.getInputBuffer(inIdx) ?: continue
                        val size = extractor.readSampleData(buf, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            eos = true
                        } else {
                            decoder.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                    var outIdx = decoder.dequeueOutputBuffer(bufferInfo, 10000)
                    while (outIdx >= 0 || outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            val (outChannels, outRate) = decoder.outputPcmLayout(channels, sampleRate)
                            channels = outChannels
                            sampleRate = outRate
                            outIdx = decoder.dequeueOutputBuffer(bufferInfo, 0)
                            continue
                        }
                        val outBuf = decoder.getOutputBuffer(outIdx)
                        if (outBuf != null && bufferInfo.size > 1) {
                            val buf = outBuf.duplicate()
                            val start = bufferInfo.offset.coerceIn(0, buf.capacity())
                            val rawEnd = (bufferInfo.offset + bufferInfo.size).coerceIn(start, buf.capacity())
                            val end = rawEnd - ((rawEnd - start) % 2)
                            buf.position(start)
                            buf.limit(end)
                            val shortBuf = buf.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            val samples = ShortArray(shortBuf.remaining())
                            shortBuf.get(samples)
                            // Mix to mono
                            val mono = FloatArray(samples.size / channels)
                            for (i in mono.indices) {
                                var sum = 0f
                                for (ch in 0 until channels) {
                                    val idx = i * channels + ch
                                    if (idx < samples.size) sum += samples[idx].toFloat()
                                }
                                mono[i] = sum / channels / 32768f
                            }
                            if (pcmDecode.exceedsBudget(totalSamples, mono.size)) {
                                AppLog.w("WhisperEngine", "Decoded PCM exceeds the in-memory budget; stopping decode")
                                decoder.releaseOutputBuffer(outIdx, false)
                                eos = true
                                break
                            }
                            chunks.add(mono)
                            totalSamples += mono.size
                        }
                        decoder.releaseOutputBuffer(outIdx, false)
                        if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            eos = true; break
                        }
                        outIdx = decoder.dequeueOutputBuffer(bufferInfo, 0)
                    }
                }
            } finally {
                decoderLease.close()
            }

            if (totalSamples == 0) return null

            val allSamples = FloatArray(totalSamples)
            var offset = 0
            for (chunk in chunks) {
                System.arraycopy(chunk, 0, allSamples, offset, chunk.size)
                offset += chunk.size
            }
            return allSamples to sampleRate
        } catch (e: Exception) {
            AppLog.w("WhisperEngine", "PCM decode failed for ${uri.redacted()}", e)
            return null
        } finally {
            extractor.release()
            pcmDecode.close()
        }
    }

    /**
     * Linear interpolation resampling.
     */
    private fun resample(input: FloatArray, srcRate: Int, dstRate: Int): FloatArray {
        if (srcRate == dstRate) return input
        // A malformed container can report a 0/negative sample rate; without this guard
        // ratio becomes Infinity → outLen overflows → OOM/crash. Skip resampling instead.
        if (srcRate <= 0 || dstRate <= 0) return input
        val ratio = dstRate.toDouble() / srcRate.toDouble()
        val outLen = (input.size * ratio).roundToInt()
        val output = FloatArray(outLen)
        for (i in 0 until outLen) {
            val srcPos = i / ratio
            val srcIdx = srcPos.toInt()
            val frac = (srcPos - srcIdx).toFloat()
            val s0 = input.getOrElse(srcIdx) { 0f }
            val s1 = input.getOrElse(srcIdx + 1) { s0 }
            output[i] = s0 + frac * (s1 - s0)
        }
        return output
    }

    fun deleteModel(model: WhisperModel = WhisperModel.ENGLISH_TINY) {
        val install = installation(model)
        install.dir.deleteRecursively()
        install.vocab = null
        install.state.value = WhisperModelState.NOT_DOWNLOADED
        install.progress.value = 0f
    }

    fun getModelSizeMB(): Long {
        return getModelSizeBytes().div(1024 * 1024)
    }

    /** Bytes on disk across every checkpoint. */
    fun getModelSizeBytes(): Long = installations.values.sumOf { it.sizeBytes() }

    fun getModelSizeBytes(model: WhisperModel): Long = installation(model).sizeBytes()
}

/**
 * Reverse of GPT-2's `bytes_to_unicode`: maps the vocab's Unicode chars back to
 * raw bytes, then decodes the byte stream as UTF-8 (with replacement).
 *
 * `bytes_to_unicode` keeps the printable ranges 0x21–0x7E, 0xA1–0xAC and
 * 0xAE–0xFF as themselves and remaps the remaining 68 bytes (0x00–0x20,
 * 0x7F–0xA0, 0xAD) to U+0100+n in order of appearance — so "Ġ" (U+0120) is byte
 * 0x20 (space) and "Ċ" (U+010A) is 0x0A. The previous char-by-char arithmetic
 * assumed code−0x100 for the whole U+0100..U+0200 range (wrong for
 * U+0121–U+0143, which are bytes 0x7F–0xA0 and 0xAD) and appended the mapped
 * bytes as chars instead of UTF-8-decoding them, corrupting curly quotes and
 * every non-ASCII transcription. Pure object so the contract is JVM-testable.
 */
internal object Gpt2ByteDecoder {
    private val charToByte: Map<Char, Byte> = buildMap {
        val selfMapped = (0x21..0x7E) + (0xA1..0xAC) + (0xAE..0xFF)
        for (b in selfMapped) put(b.toChar(), b.toByte())
        var n = 0
        for (b in 0..0xFF) {
            if (b !in selfMapped) {
                put((0x100 + n).toChar(), b.toByte())
                n++
            }
        }
    }

    fun decode(text: String): String {
        val bytes = java.io.ByteArrayOutputStream(text.length)
        for (ch in text) {
            val mapped = charToByte[ch]
            if (mapped != null) {
                bytes.write(mapped.toInt())
            } else {
                // Not a byte-encoder char (should not occur in a valid GPT-2 vocab):
                // pass it through as its own UTF-8 bytes rather than dropping it.
                bytes.write(ch.toString().toByteArray(Charsets.UTF_8))
            }
        }
        // String(bytes, UTF_8) substitutes U+FFFD for malformed sequences.
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }
}
