package com.novacut.editor.engine

import androidx.media3.common.C
import androidx.media3.common.SpeedParameters
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import com.novacut.editor.model.Clip

/**
 * The speed a clip plays and exports at, or null when it runs at a plain 1x.
 *
 * Preview and export both take their speed from here, so they can't disagree, and the
 * audio keeps its original pitch: a 2x clip sounds faster, not higher, and a 0.5x clip
 * sounds slower, not lower. Media3's plain `setSpeed(SpeedProvider)` resamples instead,
 * which raised voices an octave at 2x. A deliberate pitch change is the mixer's pitch
 * shift effect, not a side effect of speed. `SpeedParameters` is `@ExperimentalApi` in
 * Media3 1.11, so a Media3 bump has to keep `SpeedPitchInstrumentationTest` green.
 */
@androidx.annotation.OptIn(UnstableApi::class, ExperimentalApi::class)
internal fun clipSpeedParameters(clip: Clip): SpeedParameters? {
    val curve = clip.speedCurve
    val provider: SpeedProvider = when {
        curve != null && curve.points.size >= 2 -> {
            val clipDurMs = clip.trimEndMs - clip.trimStartMs
            object : SpeedProvider {
                override fun getSpeed(presentationTimeUs: Long): Float =
                    curve.getSpeedAt(presentationTimeUs / 1000L, clipDurMs).coerceIn(MIN_SPEED, MAX_SPEED)

                override fun getNextSpeedChangeTimeUs(timeUs: Long): Long =
                    nextSampledSpeedChangeTimeUs(timeUs = timeUs, durationUs = durationMsToUs(clipDurMs))
            }
        }
        clip.speed != 1.0f -> {
            val constant = clip.speed.coerceIn(MIN_SPEED, MAX_SPEED)
            object : SpeedProvider {
                override fun getSpeed(presentationTimeUs: Long): Float = constant
                override fun getNextSpeedChangeTimeUs(timeUs: Long): Long = C.TIME_UNSET
            }
        }
        else -> return null
    }
    return SpeedParameters(provider, /* shouldMaintainPitch = */ true)
}

/** True when any clip on these tracks plays at something other than a plain 1x. */
internal fun anyClipChangesSpeed(tracks: List<com.novacut.editor.model.Track>): Boolean =
    tracks.any { track ->
        track.clips.any { clip ->
            clip.speed != 1.0f || (clip.speedCurve != null && clip.speedCurve.points.size >= 2)
        }
    }

private const val MIN_SPEED = 0.1f
private const val MAX_SPEED = 100f
