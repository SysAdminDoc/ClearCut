package com.novacut.editor.engine

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.util.UnstableApi
import com.novacut.editor.model.AudioChannelMapping
import com.novacut.editor.model.Clip
import com.novacut.editor.model.KeyframeProperty
import com.novacut.editor.model.Track
import com.novacut.editor.model.TrackType
import java.util.UUID

/**
 * Gains from each stereo source channel to the left and right outputs, one row per
 * input channel. Null means the clip plays its channels as recorded.
 */
internal fun channelMappingRows(mapping: AudioChannelMapping): List<Pair<Float, Float>>? = when (mapping) {
    AudioChannelMapping.PASS_THROUGH -> null
    AudioChannelMapping.LEFT_TO_STEREO -> listOf(1f to 1f, 0f to 0f)
    AudioChannelMapping.RIGHT_TO_STEREO -> listOf(0f to 0f, 1f to 1f)
}

/**
 * Routes a clip's source channels after the surround downmix, so it only ever sees
 * mono or stereo. Preview, video export, audio-only mixdown and stems all build their
 * audio chain through the same call, so they hear the same channels.
 *
 * A mono source has the one channel a left-only mapping asks for. Right-only gets no
 * matrix for one channel, so Media3 refuses the clip instead of quietly playing the
 * other side.
 */
@UnstableApi
internal fun channelMappingProcessor(mapping: AudioChannelMapping): ChannelMixingAudioProcessor? {
    val rows = channelMappingRows(mapping) ?: return null
    return ChannelMixingAudioProcessor().apply {
        putChannelMixingMatrix(
            ChannelMixingMatrix(2, 2, rows.flatMap { (toLeft, toRight) -> listOf(toLeft, toRight) }.toFloatArray())
        )
        if (mapping.requiredSourceChannels == 1) {
            putChannelMixingMatrix(ChannelMixingMatrix.createForConstantGain(1, 1))
        }
    }
}

/**
 * The clip whose sound a user hears when they pick [clipId]. A video clip with its audio
 * linked onto an audio track is muted in the mix, so routing goes to that linked clip.
 */
internal fun soundingClipId(tracks: List<Track>, clipId: String): String {
    val linkedId = tracks.asSequence().flatMap { it.clips }.firstOrNull { it.id == clipId }?.linkedClipId
        ?: return clipId
    val linkedIsAudio = tracks.any { track -> track.type == TrackType.AUDIO && track.clips.any { it.id == linkedId } }
    return if (linkedIsAudio) linkedId else clipId
}

/** The first audio track's channel count, or null when the source has none or can't be opened. */
internal fun probeAudioChannelCount(context: Context, uri: Uri): Int? {
    val extractor = MediaExtractor()
    return try {
        extractor.setDataSource(context, uri, null)
        (0 until extractor.trackCount).asSequence()
            .map { extractor.getTrackFormat(it) }
            .firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            ?.takeIf { it.containsKey(MediaFormat.KEY_CHANNEL_COUNT) }
            ?.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
    } catch (e: Exception) {
        AppLog.w("SourceChannelRouting", "Couldn't read the audio channel count", e)
        null
    } finally {
        extractor.release()
    }
}

/** Clips whose mapping needs a channel their source doesn't have, given each clip's probed channel count. */
internal fun clipsMissingMappedChannel(
    clips: List<Clip>,
    sourceChannelCounts: Map<String, Int>,
): List<Clip> = clips.filter { clip ->
    val channels = sourceChannelCounts[clip.id] ?: return@filter false
    channels in 1 until clip.audioChannelMapping.requiredSourceChannels
}

/**
 * Splits one clip's stereo sound into two mono sources: the clip keeps the left channel
 * and a copy on a new audio track right below the timeline's other tracks plays the right
 * channel. The copy carries only what shapes sound (trim, timing, speed, volume, fades,
 * audio effects) so nothing visual or captioned plays twice. Null when the clip can't be
 * split: missing, on a locked track, or a compound clip.
 */
internal fun splitClipToMonoSources(
    tracks: List<Track>,
    clipId: String,
    newClipId: String = UUID.randomUUID().toString(),
    newTrackId: String = UUID.randomUUID().toString(),
): List<Track>? {
    val clipId = soundingClipId(tracks, clipId)
    val sourceTrack = tracks.firstOrNull { track -> track.clips.any { it.id == clipId } } ?: return null
    if (sourceTrack.isLocked) return null
    val clip = sourceTrack.clips.first { it.id == clipId }
    if (clip.isCompound) return null

    val rightCopy = Clip(
        id = newClipId,
        assetId = clip.assetId,
        sourceUri = clip.sourceUri,
        sourceDurationMs = clip.sourceDurationMs,
        timelineStartMs = clip.timelineStartMs,
        audioSyncOffsetMs = if (sourceTrack.type == TrackType.AUDIO) clip.audioSyncOffsetMs else 0L,
        trimStartMs = clip.trimStartMs,
        trimEndMs = clip.trimEndMs,
        volume = clip.volume,
        speed = clip.speed,
        isReversed = clip.isReversed,
        fadeInMs = clip.fadeInMs,
        fadeOutMs = clip.fadeOutMs,
        keyframes = clip.keyframes.filter { it.property == KeyframeProperty.VOLUME },
        speedCurve = clip.speedCurve,
        audioEffects = clip.audioEffects,
        audioChannelMapping = AudioChannelMapping.RIGHT_TO_STEREO,
        proxyUri = clip.proxyUri,
        groupId = clip.groupId,
        sourceColorMetadata = clip.sourceColorMetadata,
        name = clip.name,
    )
    val rightTrack = Track(
        id = newTrackId,
        type = TrackType.AUDIO,
        index = (tracks.maxOfOrNull { it.index } ?: -1) + 1,
        clips = listOf(rightCopy),
        timelineOffsetMs = sourceTrack.timelineOffsetMs,
        volume = sourceTrack.volume,
        pan = sourceTrack.pan,
        audioEffects = sourceTrack.audioEffects,
    )
    return tracks.map { track ->
        if (track.id != sourceTrack.id) {
            track
        } else {
            track.copy(clips = track.clips.map {
                if (it.id == clipId) it.copy(audioChannelMapping = AudioChannelMapping.LEFT_TO_STEREO) else it
            })
        }
    } + rightTrack
}
