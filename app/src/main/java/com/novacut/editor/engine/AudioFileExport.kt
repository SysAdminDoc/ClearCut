@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.novacut.editor.engine

import android.content.Context
import android.media.MediaCodecList
import androidx.media3.common.C
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.muxer.Muxer
import androidx.media3.muxer.MuxerException
import androidx.media3.muxer.OggMuxer
import androidx.media3.muxer.SeekableMuxerOutput
import androidx.media3.muxer.WavMuxer
import com.google.common.collect.ImmutableList
import com.novacut.editor.R
import com.novacut.editor.model.AudioCodec
import com.novacut.editor.model.ExportConfig
import java.io.FileOutputStream
import java.io.IOException

/**
 * Audio-only and stem files that aren't M4A. WAV holds the mix as uncompressed PCM and
 * Ogg holds it as Opus. Both run the same Transformer composition as the AAC path, so
 * pan, the effect chain, volume automation and normalization shape the same samples.
 * Only the last step differs: PCM goes straight to the WAV muxer through
 * [PcmPassthroughCodec], and Opus goes through the phone's Opus encoder to the Ogg muxer.
 */
internal enum class AudioFileTarget(val codec: AudioCodec, val sampleMimeType: String) {
    WAV(AudioCodec.PCM, MimeTypes.AUDIO_RAW),
    OGG(AudioCodec.OPUS, MimeTypes.AUDIO_OPUS);

    fun muxerFactory(): Muxer.Factory = AudioFileMuxerFactory(this)

    companion object {
        /** Null for video exports and for AAC in M4A, which keep Media3's own MP4 muxer. */
        fun forExport(config: ExportConfig): AudioFileTarget? =
            if (!config.exportAudioOnly && !config.exportStemsOnly) null
            else entries.firstOrNull { it.codec == config.audioCodec }
    }
}

/** Why an export can't be written with its audio codec. Checked before any encoder starts. */
enum class AudioTargetRefusal {
    /** Video files carry AAC audio only. */
    VIDEO_NEEDS_AAC,
    /** No container ClearCut writes accepts the codec. */
    NO_MUXER_FOR_CODEC,
    /** The phone has no encoder for the codec. */
    NO_ENCODER_ON_DEVICE;

    fun describe(codec: AudioCodec): String = when (this) {
        VIDEO_NEEDS_AAC -> "Video exports carry AAC audio only (requested ${codec.label})"
        NO_MUXER_FOR_CODEC -> "No M4A, WAV or Ogg muxer accepts ${codec.label} audio"
        NO_ENCODER_ON_DEVICE -> "This device has no ${codec.label} encoder"
    }
}

/** Null when [config]'s audio codec can be written for its export kind on this phone. */
internal fun audioTargetRefusal(
    config: ExportConfig,
    hasEncoder: (String) -> Boolean = ::deviceHasAudioEncoder,
): AudioTargetRefusal? {
    val codec = config.audioCodec
    if (!config.exportAudioOnly && !config.exportStemsOnly) {
        return if (AudioCodec.isSupportedForExport(codec)) null else AudioTargetRefusal.VIDEO_NEEDS_AAC
    }
    return when {
        codec !in AudioCodec.audioFileCodecs -> AudioTargetRefusal.NO_MUXER_FOR_CODEC
        // WAV needs no encoder and every phone has AAC. Opus arrived in Android 10.
        codec == AudioCodec.OPUS && !hasEncoder(codec.mimeType) -> AudioTargetRefusal.NO_ENCODER_ON_DEVICE
        else -> null
    }
}

private val deviceAudioEncoderMimeTypes: Set<String> by lazy {
    runCatching {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { it.isEncoder }
            .flatMap { it.supportedTypes.asList() }
            .map { it.lowercase() }
            .toSet()
    }.getOrDefault(emptySet())
}

internal fun deviceHasAudioEncoder(mimeType: String): Boolean = mimeType.lowercase() in deviceAudioEncoderMimeTypes

/** Whether Ogg exports can be offered: Android's Opus encoder arrived in Android 10. */
internal val opusEncoderOnDevice: Boolean get() = deviceHasAudioEncoder(AudioCodec.OPUS.mimeType)

/** [ExportConfig.withAudioCodecForMode] with this phone's Opus encoder taken into account. */
internal fun ExportConfig.withDeviceAudioCodec(): ExportConfig =
    withAudioCodecForMode(opusEncoderAvailable = opusEncoderOnDevice)

/** The refusal in words the export error card can show. */
internal fun Context.audioTargetRefusalMessage(e: UnsupportedAudioExportException): String = getString(
    when (e.refusal) {
        AudioTargetRefusal.VIDEO_NEEDS_AAC -> R.string.export_audio_refused_video_needs_aac
        AudioTargetRefusal.NO_MUXER_FOR_CODEC -> R.string.export_audio_refused_no_muxer
        AudioTargetRefusal.NO_ENCODER_ON_DEVICE -> R.string.export_audio_refused_no_encoder
    },
    e.codec.label,
)

private class AudioFileMuxerFactory(private val target: AudioFileTarget) : Muxer.Factory {
    override fun create(path: String): Muxer {
        val muxer = try {
            when (target) {
                AudioFileTarget.WAV -> WavMuxer(SeekableMuxerOutput.of(path))
                AudioFileTarget.OGG -> OggMuxer.Builder(FileOutputStream(path).channel).build()
            }
        } catch (e: IOException) {
            throw MuxerException("Couldn't open the ${target.name} output", e)
        }
        return MetadataFreeMuxer(muxer)
    }

    override fun getSupportedSampleMimeTypes(trackType: Int): ImmutableList<String> =
        if (trackType == C.TRACK_TYPE_AUDIO) ImmutableList.of(target.sampleMimeType) else ImmutableList.of()
}

/**
 * WAV and Ogg have no place for the MP4 metadata Transformer forwards from the source,
 * and both muxers throw on it, so it's dropped here.
 */
private class MetadataFreeMuxer(private val delegate: Muxer) : Muxer by delegate {
    override fun addMetadataEntry(metadataEntry: Metadata.Entry) = Unit
}
