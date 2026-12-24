package com.novacut.editor.engine

import android.net.FakeUri
import com.novacut.editor.model.Clip
import com.novacut.editor.model.SpeedCurve
import com.novacut.editor.model.SpeedPoint
import com.novacut.editor.model.Track
import com.novacut.editor.model.TrackType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipSpeedTest {

    private fun clip(speed: Float = 1f, curve: SpeedCurve? = null) = Clip(
        sourceUri = FakeUri,
        sourceDurationMs = 4_000L,
        timelineStartMs = 0L,
        speed = speed,
        speedCurve = curve,
    )

    @Test
    fun speedChangesKeepThePitchAndPlainClipsSetNoSpeed() {
        assertNull(clipSpeedParameters(clip()))

        val doubled = clipSpeedParameters(clip(speed = 2f))!!
        assertTrue(doubled.shouldMaintainPitch)
        assertEquals(2f, doubled.speedProvider.getSpeed(1_500_000L), 0f)

        val halved = clipSpeedParameters(clip(speed = 0.5f))!!
        assertTrue(halved.shouldMaintainPitch)
        assertEquals(0.5f, halved.speedProvider.getSpeed(0L), 0f)

        // A ramp from 1x to 3x over the clip reads 3x at its end and keeps the pitch too.
        val ramp = clipSpeedParameters(clip(curve = SpeedCurve(listOf(SpeedPoint(0f, 1f), SpeedPoint(1f, 3f)))))!!
        assertTrue(ramp.shouldMaintainPitch)
        assertEquals(3f, ramp.speedProvider.getSpeed(4_000_000L), 0.01f)
    }

    @Test
    fun theExportSheetNoteShowsOnlyWhenAClipChangesSpeed() {
        val plain = Track(type = TrackType.VIDEO, index = 0, clips = listOf(clip()))
        val fast = Track(type = TrackType.AUDIO, index = 1, clips = listOf(clip(speed = 1.5f)))
        assertFalse(anyClipChangesSpeed(listOf(plain)))
        assertTrue(anyClipChangesSpeed(listOf(plain, fast)))
    }
}
