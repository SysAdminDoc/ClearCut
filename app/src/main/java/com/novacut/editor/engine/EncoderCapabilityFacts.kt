package com.novacut.editor.engine

import android.media.MediaCodecInfo
import com.novacut.editor.model.VideoCodec

/**
 * What one encoder advertises for one MIME type, copied out of MediaCodecInfo so the
 * capability rules can be checked against fixture encoders without a device. These are
 * advertised limits only. The export contract still reads the finished file to record
 * the codec and container the platform really used.
 */
internal data class EncoderFacts(
    val name: String,
    val maxWidth: Int,
    val maxHeight: Int,
    val bitrateRange: IntRange,
    val isSizeSupported: (Int, Int) -> Boolean,
    val isSizeAndRateSupported: (Int, Int, Double) -> Boolean,
    /** Highest frame rate advertised at a size, or null when the encoder won't say. */
    val maxFrameRateAt: (Int, Int) -> Double?,
) {
    companion object {
        fun from(info: MediaCodecInfo, mimeType: String): EncoderFacts? {
            val caps = try {
                info.getCapabilitiesForType(mimeType)
            } catch (_: IllegalArgumentException) {
                return null
            } ?: return null
            val video = caps.videoCapabilities ?: return null
            return EncoderFacts(
                name = info.name,
                maxWidth = video.supportedWidths.upper,
                maxHeight = video.supportedHeights.upper,
                bitrateRange = video.bitrateRange.lower..video.bitrateRange.upper,
                isSizeSupported = video::isSizeSupported,
                isSizeAndRateSupported = video::areSizeAndRateSupported,
                maxFrameRateAt = { w, h -> runCatching { video.getSupportedFrameRatesFor(w, h).upper }.getOrNull() },
            )
        }
    }
}

/**
 * Decides whether any encoder in [encoders] takes the requested size, rate and bitrate.
 * A null list means the probe itself failed: the answer is then unknown and advisory,
 * never a refusal. An empty list means the device advertises no encoder for [codec].
 */
internal fun evaluateEncoderCapability(
    codec: VideoCodec,
    encoders: List<EncoderFacts>?,
    width: Int,
    height: Int,
    framerate: Int,
    bitrate: Int,
): EncoderCapabilityProbe.Capability {
    if (width <= 0 || height <= 0 || framerate <= 0 || bitrate <= 0) {
        return EncoderCapabilityProbe.Capability(false, "Invalid export dimensions")
    }
    if (encoders == null) {
        return EncoderCapabilityProbe.Capability(
            supported = false,
            reason = "Encoder capability could not be queried; output will be verified after export.",
            known = false,
        )
    }
    if (encoders.isEmpty()) {
        return EncoderCapabilityProbe.Capability(false, "No ${codec.label} encoder present, so H.264 is the safer choice.")
    }
    // Report the limit hit by the first encoder that declines, but any encoder that
    // accepts makes the whole codec supported (many devices add a permissive software one).
    var firstReason: String? = null
    for (encoder in encoders) {
        if (!encoder.isSizeSupported(width, height)) {
            firstReason = firstReason ?: "${codec.label} on this device tops out at ${encoder.maxWidth}×${encoder.maxHeight}"
            continue
        }
        if (!encoder.isSizeAndRateSupported(width, height, framerate.toDouble())) {
            val cap = encoder.maxFrameRateAt(width, height)?.toInt()
            firstReason = firstReason ?: if (cap != null) {
                "${codec.label} at ${width}×${height} is capped to $cap fps on this device"
            } else {
                "${codec.label} at ${width}×${height} can't run at $framerate fps on this device"
            }
            continue
        }
        if (bitrate !in encoder.bitrateRange) {
            firstReason = firstReason ?: "${codec.label} bitrate is capped at ${encoder.bitrateRange.last / 1_000_000} Mbps on this device"
            continue
        }
        return EncoderCapabilityProbe.Capability(true)
    }
    return EncoderCapabilityProbe.Capability(false, firstReason ?: "${codec.label} can't encode this configuration")
}
