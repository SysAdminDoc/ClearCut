package com.novacut.editor.engine

import android.net.FakeUri
import com.novacut.editor.engine.db.toProjectMediaAsset
import com.novacut.editor.engine.db.toProjectMediaAssetEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureMetadataTest {

    private val xmp = """
        <x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF><rdf:Description
            xmpDM:tapeName="A001" xmpDM:scene="12B" xmpDM:takeNumber="3"
            tiff:Make="Blackmagic Design" tiff:Model="Blackmagic Design Pocket 6K"
            exif:GPSLatitude="40,26.767N" exif:GPSLongitude="79,58.933W">
          <xmpDM:startTimeCode rdf:parseType="Resource">
            <xmpDM:timeFormat>25Timecode</xmpDM:timeFormat>
            <xmpDM:timeValue>01:02:03:04</xmpDM:timeValue>
          </xmpDM:startTimeCode>
        </rdf:Description></rdf:RDF></x:xmpmeta>
    """.trimIndent()

    @Test
    fun xmpCaptureFieldsAreReadAndLocationNeverReachesTheModel() {
        val normalized = CaptureMetadataNormalizer.normalize(
            parseXmpCaptureFields(xmp).copy(creationTime = "2026-05-01T10:00:00Z", audioChannelCount = 2),
            nowEpochMs = 1_800_000_000_000L,
        )

        val capture = normalized.metadata
        assertEquals("01:02:03:04", capture.startTimecode)
        assertEquals("A001", capture.reel)
        assertEquals("12B", capture.scene)
        assertEquals("3", capture.take)
        assertEquals("Blackmagic Design Pocket 6K", capture.camera)
        assertEquals(2, capture.audioChannelCount)
        assertEquals(emptyList<String>(), normalized.diagnostics)
        val stored = capture.toJson().toString()
        assertFalse(stored.contains("40,26") || stored.contains("GPS", ignoreCase = true))
    }

    @Test
    fun invalidFieldsAreDroppedWithADiagnosticAndTextIsBounded() {
        val normalized = CaptureMetadataNormalizer.normalize(
            RawCaptureFields(
                startTimecode = "25:00:00:00",
                reel = "R".repeat(200) + Char(7),
                creationTime = "1970-01-01T00:00:00Z",
                audioChannelCount = 99,
            ),
            nowEpochMs = 1_800_000_000_000L,
        )

        assertNull(normalized.metadata.startTimecode)
        assertNull(normalized.metadata.creationTimeEpochMs)
        assertNull(normalized.metadata.audioChannelCount)
        assertEquals(CaptureMetadataNormalizer.MAX_TEXT_CHARS, normalized.metadata.reel?.length)
        assertEquals(3, normalized.diagnostics.size)
    }

    @Test
    fun captureSurvivesProjectSaveRoomMirrorAndSidecar() {
        val capture = CaptureMetadata(
            startTimecode = "10:00:00;12",
            reel = "B002",
            take = "7",
            creationTimeEpochMs = 1_777_000_000_123L,
            audioChannelCount = 4,
        )
        val asset = ProjectMediaAsset(
            assetId = "asset-1",
            managedUri = "file:///managed/clip.mp4",
            originalUri = "content://picker/clip",
            displayName = "clip.mp4",
            mediaType = "video",
            mimeType = "video/mp4",
            sizeBytes = 10L,
            durationMs = 1_000L,
            width = 1920,
            height = 1080,
            quickFingerprint = "fp",
            importStatus = "ready",
            lastVerifiedAtEpochMs = 5L,
            capture = capture,
        )

        val saved = AutoSaveState(projectId = "p", mediaAssets = listOf(asset)).serialize()
        assertEquals(capture, AutoSaveState.deserialize(saved) { FakeUri }.mediaAssets.single().capture)
        assertEquals(capture, asset.toProjectMediaAssetEntity("p").toProjectMediaAsset().capture)
        val sidecar = org.json.JSONObject(saved).getJSONArray("mediaAssets").getJSONObject(0)
        assertEquals(capture, projectMediaAssetFromJson(sidecar)?.capture)
        assertTrue(captureMetadataFromJson(org.json.JSONObject()) == null)
    }
}
