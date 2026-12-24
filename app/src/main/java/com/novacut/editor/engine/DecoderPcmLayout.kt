package com.novacut.editor.engine

import android.media.MediaCodec
import android.media.MediaFormat

/**
 * Channel count and sample rate of the PCM this decoder now hands back, read when it
 * reports INFO_OUTPUT_FORMAT_CHANGED. The track's own format is only a first guess:
 * AAC decoders can fold 5.1 down to stereo and HE-AAC comes out at twice its
 * signalled rate, so stepping through stereo PCM six samples at a time made Whisper
 * hear 5.1 audio three times too fast. Falls back to [channels] and [sampleRate].
 */
internal fun MediaCodec.outputPcmLayout(channels: Int, sampleRate: Int): Pair<Int, Int> {
    val format = runCatching { outputFormat }.getOrNull() ?: return channels to sampleRate
    fun positive(key: String): Int? =
        format.takeIf { it.containsKey(key) }?.getInteger(key)?.takeIf { it > 0 }
    return (positive(MediaFormat.KEY_CHANNEL_COUNT) ?: channels) to
        (positive(MediaFormat.KEY_SAMPLE_RATE) ?: sampleRate)
}
