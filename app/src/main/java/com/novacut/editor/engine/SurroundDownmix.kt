package com.novacut.editor.engine

import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.util.UnstableApi

private const val HALF_POWER = 0.7071f

/**
 * Stereo fold-down for 3 to 8 channel sources: one (left, right) share per input
 * channel, in Android's channel order. Media3 1.11's own constant-power tables are
 * written per output channel but read per input channel, which sends a 5.1 file's
 * LFE entirely to the right speaker, so the rows are spelled out here.
 */
internal fun surroundToStereoRows(channelCount: Int): List<Pair<Float, Float>>? {
    val left = 1f to 0f
    val right = 0f to 1f
    val center = HALF_POWER to HALF_POWER
    val lfe = 0.5f to 0.5f
    val backLeft = HALF_POWER to 0f
    val backRight = 0f to HALF_POWER
    val backCenter = 0.5f to 0.5f
    return when (channelCount) {
        3 -> listOf(left, right, center)
        4 -> listOf(left, right, backLeft, backRight)
        5 -> listOf(left, right, center, backLeft, backRight)
        6 -> listOf(left, right, center, lfe, backLeft, backRight)
        7 -> listOf(left, right, center, lfe, backLeft, backRight, backCenter)
        8 -> listOf(left, right, center, lfe, backLeft, backRight, backLeft, backRight)
        else -> null
    }
}

/**
 * Folds surround sources to stereo ahead of every other clip processor. Export
 * promises 2-channel AAC, but Media3 keeps the first clip's channel count, so a
 * 5.1 phone recording at the head of a timeline came out as 6-channel audio.
 * Mono and stereo pass through untouched.
 */
@UnstableApi
internal fun surroundDownmixProcessor(): ChannelMixingAudioProcessor =
    ChannelMixingAudioProcessor().apply {
        putChannelMixingMatrix(ChannelMixingMatrix.createForConstantGain(1, 1))
        putChannelMixingMatrix(ChannelMixingMatrix.createForConstantGain(2, 2))
        for (channels in 3..8) {
            val rows = surroundToStereoRows(channels) ?: continue
            val coefficients = rows.flatMap { (toLeft, toRight) -> listOf(toLeft, toRight) }
            putChannelMixingMatrix(ChannelMixingMatrix(channels, 2, coefficients.toFloatArray()))
        }
    }
