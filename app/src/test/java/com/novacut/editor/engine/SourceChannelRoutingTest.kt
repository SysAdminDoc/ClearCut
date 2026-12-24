package com.novacut.editor.engine

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.novacut.editor.model.AudioChannelMapping
import com.novacut.editor.model.Caption
import com.novacut.editor.model.Clip
import com.novacut.editor.model.Track
import com.novacut.editor.model.TrackType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.ByteBuffer
import java.nio.ByteOrder

// The mixer keeps its matrices in a SparseArray, which a plain JVM test stubs out.
@RunWith(RobolectricTestRunner::class)
class SourceChannelRoutingTest {

    @Test
    fun eachMappingPlaysTheChannelsItNamesAndRightOnlyRefusesAMonoSource() {
        assertEquals(1_000 to 1_000, route(AudioChannelMapping.LEFT_TO_STEREO, 1_000, -2_000))
        assertEquals(-2_000 to -2_000, route(AudioChannelMapping.RIGHT_TO_STEREO, 1_000, -2_000))
        assertNull(channelMappingProcessor(AudioChannelMapping.PASS_THROUGH))

        val leftOnMono = channelMappingProcessor(AudioChannelMapping.LEFT_TO_STEREO)!!
        leftOnMono.configure(AudioProcessor.AudioFormat(48_000, 1, C.ENCODING_PCM_16BIT))
        assertFalse("a mono source already is its left channel", leftOnMono.isActive)

        try {
            channelMappingProcessor(AudioChannelMapping.RIGHT_TO_STEREO)!!
                .configure(AudioProcessor.AudioFormat(48_000, 1, C.ENCODING_PCM_16BIT))
            fail("right-only played a mono source instead of refusing it")
        } catch (_: AudioProcessor.UnhandledAudioFormatException) {
        }
        val monoRightClip = clip("mono", AudioChannelMapping.RIGHT_TO_STEREO)
        val stereoRightClip = clip("stereo", AudioChannelMapping.RIGHT_TO_STEREO)
        assertEquals(
            listOf(monoRightClip),
            clipsMissingMappedChannel(listOf(monoRightClip, stereoRightClip), mapOf("mono" to 1, "stereo" to 2)),
        )
    }

    @Test
    fun splittingPutsTheRightChannelOnANewAudioTrackAndFollowsLinkedAudio() {
        val video = clip("video", AudioChannelMapping.PASS_THROUGH).copy(
            linkedClipId = "audio",
            captions = listOf(Caption(text = "hi", startTimeMs = 0L, endTimeMs = 500L)),
        )
        val audio = clip("audio", AudioChannelMapping.PASS_THROUGH).copy(timelineStartMs = 2_000L, fadeInMs = 300L)
        val tracks = listOf(
            Track(id = "v", type = TrackType.VIDEO, index = 0, clips = listOf(video)),
            Track(id = "a", type = TrackType.AUDIO, index = 1, clips = listOf(audio), timelineOffsetMs = 40L),
        )

        // Picking the video clip splits the linked clip, since that's the one you hear.
        val split = splitClipToMonoSources(tracks, "video", newClipId = "right", newTrackId = "r")!!

        assertEquals(AudioChannelMapping.PASS_THROUGH, split[0].clips.single().audioChannelMapping)
        assertEquals(AudioChannelMapping.LEFT_TO_STEREO, split[1].clips.single().audioChannelMapping)
        val newTrack = split.single { it.id == "r" }
        assertEquals(TrackType.AUDIO, newTrack.type)
        assertEquals(40L, newTrack.timelineOffsetMs)
        val right = newTrack.clips.single()
        assertEquals(AudioChannelMapping.RIGHT_TO_STEREO, right.audioChannelMapping)
        assertEquals(2_000L, right.timelineStartMs)
        assertEquals(300L, right.fadeInMs)
        assertTrue(right.captions.isEmpty())

        val locked = tracks.map { if (it.id == "a") it.copy(isLocked = true) else it }
        assertNull(splitClipToMonoSources(locked, "audio"))
    }

    private fun clip(id: String, mapping: AudioChannelMapping) = Clip(
        id = id,
        sourceUri = Uri.parse("file:///clip-$id.mp4"),
        sourceDurationMs = 4_000L,
        timelineStartMs = 0L,
        audioChannelMapping = mapping,
    )

    private fun route(mapping: AudioChannelMapping, left: Int, right: Int): Pair<Int, Int> {
        val processor = channelMappingProcessor(mapping)!!
        processor.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        val input = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder())
        input.putShort(left.toShort()).putShort(right.toShort()).flip()
        processor.queueInput(input)
        val output = processor.output
        return output.short.toInt() to output.short.toInt()
    }
}
