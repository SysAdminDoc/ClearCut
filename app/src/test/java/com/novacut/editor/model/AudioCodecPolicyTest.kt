package com.novacut.editor.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioCodecPolicyTest {
    @Test
    fun selectableExportCodecs_areLimitedToTheVerifiedAacPath() {
        assertEquals(listOf(AudioCodec.AAC), AudioCodec.supportedExportCodecs)
    }

    @Test
    fun legacyCodecValues_remainRepresentableButAreNotExportSupported() {
        assertTrue(AudioCodec.isSupportedForExport(AudioCodec.AAC))
        assertFalse(AudioCodec.isSupportedForExport(AudioCodec.OPUS))
        assertFalse(AudioCodec.isSupportedForExport(AudioCodec.FLAC))
        assertEquals(AudioCodec.OPUS, ExportConfig(audioCodec = AudioCodec.OPUS).audioCodec)
    }

    @Test
    fun audioOnlyAndStemExportsOfferWavAndOggWhileVideoKeepsAac() {
        val video = ExportConfig()
        val audioOnly = ExportConfig(exportAudioOnly = true)
        val stems = ExportConfig(exportStemsOnly = true)
        assertEquals(listOf(AudioCodec.AAC), AudioCodec.exportChoicesFor(video, opusEncoderAvailable = true))
        assertEquals(
            listOf(AudioCodec.AAC, AudioCodec.PCM, AudioCodec.OPUS),
            AudioCodec.exportChoicesFor(audioOnly, opusEncoderAvailable = true),
        )
        assertEquals(listOf(AudioCodec.AAC, AudioCodec.PCM), AudioCodec.exportChoicesFor(stems, opusEncoderAvailable = false))
        assertEquals("wav", AudioCodec.PCM.audioFileExtension)
        assertEquals("ogg", AudioCodec.OPUS.audioFileExtension)
        assertEquals("m4a", AudioCodec.AAC.audioFileExtension)
        assertEquals(null, AudioCodec.FLAC.audioFileExtension)

        // Switching a WAV setup back to a video export, or to a phone with no Opus
        // encoder, falls back to AAC instead of failing at export time.
        val wav = audioOnly.copy(audioCodec = AudioCodec.PCM)
        assertEquals(wav, wav.withAudioCodecForMode(opusEncoderAvailable = false))
        assertEquals(AudioCodec.AAC, wav.copy(exportAudioOnly = false).withAudioCodecForMode(true).audioCodec)
        assertEquals(AudioCodec.AAC, stems.copy(audioCodec = AudioCodec.OPUS).withAudioCodecForMode(false).audioCodec)
        assertEquals(AudioCodec.AAC, stems.copy(audioCodec = AudioCodec.FLAC).withAudioCodecForMode(true).audioCodec)

        assertEquals(ExportConfig.PCM_STEREO_48K_BITRATE, wav.effectiveAudioBitrate)
        assertEquals(1536, wav.audioKbps)
        assertEquals(audioOnly.audioBitrate, audioOnly.effectiveAudioBitrate)
    }
}
