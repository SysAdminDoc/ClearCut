package com.novacut.editor.engine

import android.net.FakeUri
import com.novacut.editor.model.Caption
import com.novacut.editor.model.Clip
import com.novacut.editor.model.DEFAULT_SUBTITLE_TRACK_ID
import com.novacut.editor.model.SubtitleTrack
import com.novacut.editor.model.Track
import com.novacut.editor.model.TrackType
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class SubtitleTracksTest {
    private fun stateWith(captions: List<Caption>, subtitleTracks: List<SubtitleTrack> = emptyList()) = AutoSaveState(
        projectId = "subtitle-tracks",
        tracks = listOf(
            Track(
                type = TrackType.VIDEO,
                index = 0,
                clips = listOf(Clip(sourceUri = FakeUri, sourceDurationMs = 10_000L, timelineStartMs = 0L, captions = captions)),
            )
        ),
        subtitleTracks = subtitleTracks,
    )

    @Test
    fun namedLanguageTracksRoundTripAndOlderProjectsLoadAsOneDefaultTrack() {
        val spanish = SubtitleTrack(id = "es-sdh", name = "Español (SDH)", language = "es", isSdh = true)
        val chinese = SubtitleTrack(id = "zh", name = "中文", language = "zh-CN", isEnabled = false)
        val captions = listOf(
            Caption(text = "Hello", startTimeMs = 0L, endTimeMs = 1_000L),
            Caption(text = "[música] Hola", startTimeMs = 0L, endTimeMs = 1_000L, trackId = "es-sdh"),
            Caption(text = "你好", startTimeMs = 500L, endTimeMs = 1_500L, trackId = "zh"),
        )
        val tracks = listOf(SubtitleTrack(DEFAULT_SUBTITLE_TRACK_ID, "English", "en", isDefault = true), spanish, chinese)

        val restored = AutoSaveState.deserialize(stateWith(captions, tracks).serialize()) { FakeUri }
        assertEquals(tracks, restored.subtitleTracks)
        assertEquals(
            listOf(DEFAULT_SUBTITLE_TRACK_ID, "es-sdh", "zh"),
            restored.tracks.single().clips.single().captions.map(Caption::trackId),
        )

        val legacy = JSONObject(stateWith(captions.take(1)).serialize()).apply { remove("subtitleTracks") }
        val migrated = AutoSaveState.deserialize(legacy.toString()) { FakeUri }
        assertEquals(listOf(SubtitleTrack(DEFAULT_SUBTITLE_TRACK_ID, "", isDefault = true)), migrated.subtitleTracks)
        assertEquals(DEFAULT_SUBTITLE_TRACK_ID, migrated.tracks.single().clips.single().captions.single().trackId)
    }

    @Test
    fun normalizingKeepsOneDefaultUniqueIdsCanonicalTagsAndATrackForEveryCaption() {
        val normalized = normalizeSubtitleTracks(
            stored = listOf(
                SubtitleTrack(id = "a", name = "  A  ", language = "pt_br", isDefault = true),
                SubtitleTrack(id = "a", name = "duplicate"),
                SubtitleTrack(id = "b", name = "B", language = "  ", isDefault = true),
                SubtitleTrack(id = " ", name = "blank id"),
            ),
            captionTrackIds = setOf("a", "orphan"),
        )
        assertEquals(listOf("a", "b", "orphan"), normalized.map { it.id })
        assertEquals(listOf(true, false, false), normalized.map { it.isDefault })
        assertEquals("pt-BR", normalized[0].language)
        assertEquals("A", normalized[0].name)
        assertEquals("", normalized[1].language)
        assertEquals(".zh-CN.sdh", SubtitleTrack("x", "", "zh-CN", isSdh = true).fileTag())
    }
}
