@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.novacut.editor.engine

import android.media.MediaCodec
import android.media.metrics.LogSessionId
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Util
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.transformer.Codec
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * The "encoder" behind WAV exports. It hands Transformer's mixed PCM to the muxer
 * byte for byte, so a WAV holds exactly the samples the AAC encoder would have been
 * fed. Float PCM, which the WAV muxer refuses, is written as 16-bit.
 */
internal class PcmPassthroughCodec(requested: Format) : Codec {
    private val floatInput = requested.pcmEncoding == C.ENCODING_PCM_FLOAT

    // Transformer only asks for audio/raw when a platform encoder claims it, which none
    // does, so the request can arrive with no sample MIME type at all.
    private val inputFormat: Format = requested.buildUpon().setSampleMimeType(MimeTypes.AUDIO_RAW).build()
    private val outputFormat: Format = inputFormat.buildUpon()
        .setPcmEncoding(if (floatInput) C.ENCODING_PCM_16BIT else requested.pcmEncoding)
        .build()

    // A whole number of frames, so a buffer never splits a sample.
    private val input: ByteBuffer = ByteBuffer
        .allocateDirect(FRAMES_PER_BUFFER * Util.getPcmFrameSize(requested.pcmEncoding, requested.channelCount))
        .order(ByteOrder.nativeOrder())
    private val ready = ArrayDeque<Pair<ByteBuffer, Long>>()
    private var inputEnded = false

    override fun getConfigurationFormat(): Format = inputFormat

    override fun getName(): String = NAME

    override fun getInputSurface(): Surface = throw UnsupportedOperationException("PCM passthrough takes buffers")

    override fun maybeDequeueInputBuffer(inputBuffer: DecoderInputBuffer): Boolean {
        if (inputEnded || ready.size >= MAX_READY_BUFFERS) return false
        input.clear()
        inputBuffer.data = input
        return true
    }

    override fun queueInputBuffer(inputBuffer: DecoderInputBuffer) {
        // Copied out at once: Transformer reuses the buffer, and can queue end of stream
        // on it straight after a last partial buffer without dequeuing again.
        val data = inputBuffer.data
        if (data != null && data.hasRemaining()) {
            ready.addLast(copyOut(data) to inputBuffer.timeUs)
        }
        if (inputBuffer.isEndOfStream) inputEnded = true
    }

    override fun signalEndOfInputStream() {
        inputEnded = true
    }

    override fun getInputFormat(): Format = inputFormat

    override fun getOutputFormat(): Format = outputFormat

    override fun getOutputBuffer(): ByteBuffer? = ready.firstOrNull()?.first

    override fun getOutputBufferInfo(): MediaCodec.BufferInfo? = ready.firstOrNull()?.let { (buffer, timeUs) ->
        MediaCodec.BufferInfo().apply {
            offset = 0
            size = buffer.remaining()
            presentationTimeUs = timeUs
            flags = 0
        }
    }

    override fun releaseOutputBuffer(render: Boolean) {
        ready.removeFirstOrNull()
    }

    override fun releaseOutputBuffer(renderPresentationTimeUs: Long) {
        ready.removeFirstOrNull()
    }

    override fun isEnded(): Boolean = inputEnded && ready.isEmpty()

    override fun release() {
        ready.clear()
    }

    // Reads through a duplicate: like MediaCodec, queueing must leave the caller's
    // position alone, or the end-of-stream flip that follows would resend the samples.
    private fun copyOut(data: ByteBuffer): ByteBuffer {
        if (!floatInput) {
            val copy = ByteBuffer.allocate(data.remaining()).order(ByteOrder.LITTLE_ENDIAN)
            copy.put(data.duplicate()).flip()
            return copy
        }
        val floats = data.duplicate().order(ByteOrder.nativeOrder())
        val out = ByteBuffer.allocate(floats.remaining() / Float.SIZE_BYTES * Short.SIZE_BYTES)
            .order(ByteOrder.LITTLE_ENDIAN)
        while (floats.remaining() >= Float.SIZE_BYTES) {
            val sample = floats.float
            val clamped = if (sample.isNaN()) 0f else sample.coerceIn(-1f, 1f)
            out.putShort((clamped * Short.MAX_VALUE).roundToInt().toShort())
        }
        out.flip()
        return out
    }

    companion object {
        const val NAME = "clearcut.pcm-passthrough"
        private const val FRAMES_PER_BUFFER = 4096
        private const val MAX_READY_BUFFERS = 2
    }
}

/**
 * Installed only for WAV exports: every audio track goes through [PcmPassthroughCodec]
 * and video, which an audio-only export never has, stays with the real encoders.
 */
internal class PcmPassthroughEncoderFactory(private val delegate: Codec.EncoderFactory) : Codec.EncoderFactory {
    override fun createForAudioEncoding(format: Format, logSessionId: LogSessionId?): Codec =
        PcmPassthroughCodec(format)

    override fun createForVideoEncoding(format: Format, logSessionId: LogSessionId?): Codec =
        delegate.createForVideoEncoding(format, logSessionId)

    override fun isVideoFormatSupported(format: Format): Boolean = delegate.isVideoFormatSupported(format)

    override fun audioNeedsEncoding(): Boolean = delegate.audioNeedsEncoding()

    override fun videoNeedsEncoding(): Boolean = delegate.videoNeedsEncoding()
}
