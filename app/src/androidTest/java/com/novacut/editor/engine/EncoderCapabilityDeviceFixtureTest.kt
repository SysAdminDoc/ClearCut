package com.novacut.editor.engine

import android.media.MediaCodecList
import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.novacut.editor.model.ExportConfig
import com.novacut.editor.model.VideoCodec
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Runs the export preflight's capability rules against the real encoder list of the device
 * or emulator under test (API 26, 33 and 37 are the levels the roadmap asks for) and logs
 * each encoder's advertised limits, so a run doubles as a fixture capture.
 */
@RunWith(AndroidJUnit4::class)
class EncoderCapabilityDeviceFixtureTest {

    @Test
    fun everySelectableCodecAgreesWithTheEncodersItCameFrom() {
        val infos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { it.isEncoder }
        val selectable = ExportConfig.getAvailableCodecs()
        assertTrue(VideoCodec.H264 in selectable)

        for (codec in VideoCodec.entries) {
            val facts = infos
                .filter { info -> info.supportedTypes.any { it.equals(codec.mimeType, ignoreCase = true) } }
                .mapNotNull { EncoderFacts.from(it, codec.mimeType) }
            facts.forEach { encoder ->
                Log.i(
                    TAG,
                    "api=${Build.VERSION.SDK_INT} codec=${codec.name} encoder=${encoder.name} " +
                        "max=${encoder.maxWidth}x${encoder.maxHeight} bitrate=${encoder.bitrateRange} " +
                        "fps720=${encoder.maxFrameRateAt(1280, 720)} fps2160=${encoder.maxFrameRateAt(3840, 2160)}"
                )
            }
            if (codec != VideoCodec.H264) {
                assertTrue("$codec selectable without an encoder", (codec in selectable) == facts.isNotEmpty())
            }
            if (facts.isEmpty()) continue

            val modest = evaluateEncoderCapability(codec, facts, 640, 360, 30, 1_000_000)
            assertTrue("$codec refused 640x360 at 30 fps: ${modest.reason}", modest.known && modest.supported)
            val absurd = evaluateEncoderCapability(codec, facts, 16384, 16384, 240, 1_000_000_000)
            assertFalse("$codec accepted 16384x16384 at 240 fps", absurd.supported)
            assertTrue(absurd.reason?.isNotBlank() == true)
        }
    }

    private companion object {
        const val TAG = "EncoderFixture"
    }
}
