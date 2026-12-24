package com.novacut.editor.engine

import com.novacut.editor.model.VideoCodec
import com.novacut.editor.model.selectableVideoCodecs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fixture encoders shaped like what phones advertise: a hardware encoder with a pixel-rate
 * budget (so 4K gets fewer frames than 1080p) and a smaller software encoder.
 */
class EncoderCapabilityFixtureTest {

    private fun encoder(name: String, maxW: Int, maxH: Int, pixelsPerSecond: Double, maxMbps: Int) = EncoderFacts(
        name = name,
        maxWidth = maxW,
        maxHeight = maxH,
        bitrateRange = 1..maxMbps * 1_000_000,
        isSizeSupported = { w, h -> w in 2..maxW && h in 2..maxH && w % 2 == 0 && h % 2 == 0 },
        isSizeAndRateSupported = { w, h, fps -> w <= maxW && h <= maxH && w.toDouble() * h * fps <= pixelsPerSecond },
        maxFrameRateAt = { w, h -> pixelsPerSecond / (w.toDouble() * h) },
    )

    private val p1080x60 = 1920.0 * 1080 * 60
    private val avc = listOf(encoder("c2.hw.avc", 3840, 2160, p1080x60, 100), encoder("c2.sw.avc", 2048, 2048, 1920.0 * 1080 * 30, 40))
    private val hevc = listOf(encoder("c2.hw.hevc", 4096, 2176, 3840.0 * 2160 * 60, 150))
    private val vp9 = listOf(encoder("c2.sw.vp9", 2048, 2048, 1920.0 * 1080 * 30, 40))

    private fun check(codec: VideoCodec, encoders: List<EncoderFacts>?, w: Int, h: Int, fps: Int, mbps: Int) =
        evaluateEncoderCapability(codec, encoders, w, h, fps, mbps * 1_000_000)

    @Test
    fun sizeRateAndBitrateLimitsAcrossTheFourCodecs() {
        assertTrue(check(VideoCodec.H264, avc, 1920, 1080, 60, 20).supported)
        assertEquals(
            "H.264 at 3840×2160 is capped to 15 fps on this device",
            check(VideoCodec.H264, avc, 3840, 2160, 30, 40).reason,
        )
        assertEquals("H.264 bitrate is capped at 100 Mbps on this device", check(VideoCodec.H264, avc, 1280, 720, 30, 120).reason)
        assertTrue(check(VideoCodec.HEVC, hevc, 3840, 2160, 60, 100).supported)
        assertEquals("H.265/HEVC on this device tops out at 4096×2176", check(VideoCodec.HEVC, hevc, 7680, 4320, 30, 100).reason)
        assertEquals("VP9 on this device tops out at 2048×2048", check(VideoCodec.VP9, vp9, 3840, 2160, 30, 20).reason)
        assertTrue(check(VideoCodec.VP9, vp9, 1920, 1080, 30, 20).supported)
        assertEquals("No AV1 encoder present, so H.264 is the safer choice.", check(VideoCodec.AV1, emptyList(), 1920, 1080, 30, 10).reason)
    }

    @Test
    fun anUnreadableEncoderListStaysAdvisoryAndRulesOutNoCodec() {
        val unknown = check(VideoCodec.AV1, null, 1920, 1080, 30, 10)
        assertFalse(unknown.known)
        assertFalse(unknown.supported)
        assertEquals(VideoCodec.entries.toList(), selectableVideoCodecs(null))
        assertEquals(
            listOf(VideoCodec.H264, VideoCodec.HEVC, VideoCodec.VP9),
            selectableVideoCodecs(setOf("video/hevc", "VIDEO/X-VND.ON2.VP9", "audio/mp4a-latm")),
        )
    }
}
