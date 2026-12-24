package com.novacut.editor.engine

import com.novacut.editor.model.Caption
import com.novacut.editor.model.DEFAULT_SUBTITLE_TRACK_ID
import com.novacut.editor.model.SubtitleTrack
import com.novacut.editor.model.Track
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

internal const val MAX_SUBTITLE_TRACKS = 32
private const val MAX_SUBTITLE_TRACK_ID_CHARS = 64
private const val MAX_SUBTITLE_TRACK_NAME_CHARS = 64

/**
 * A well-formed track list for these captions: at least one track, ids unique, exactly
 * one default, and a track for every id a caption names, so no caption is unreachable.
 * Projects from before subtitle tracks load as one default track holding every caption.
 */
internal fun normalizeSubtitleTracks(stored: List<SubtitleTrack>, captionTrackIds: Set<String>): List<SubtitleTrack> {
    val tracks = mutableListOf<SubtitleTrack>()
    val seen = mutableSetOf<String>()
    for (track in stored) {
        val id = track.id.trim().take(MAX_SUBTITLE_TRACK_ID_CHARS)
        if (id.isEmpty() || !seen.add(id) || tracks.size >= MAX_SUBTITLE_TRACKS) continue
        tracks += track.copy(
            id = id,
            name = track.name.trim().take(MAX_SUBTITLE_TRACK_NAME_CHARS),
            language = sanitizeLanguageTag(track.language),
        )
    }
    val needed = if (tracks.isEmpty()) captionTrackIds + DEFAULT_SUBTITLE_TRACK_ID else captionTrackIds
    for (id in needed.sortedBy { if (it == DEFAULT_SUBTITLE_TRACK_ID) "" else it }) {
        if (id !in seen && seen.add(id)) tracks += SubtitleTrack(id = id, name = "")
    }
    val defaultIndex = tracks.indexOfFirst { it.isDefault }.coerceAtLeast(0)
    return tracks.mapIndexed { index, track -> track.copy(isDefault = index == defaultIndex) }
}

/** A BCP 47 tag in canonical form, or empty for a blank or undetermined one. */
internal fun sanitizeLanguageTag(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    val tag = Locale.forLanguageTag(trimmed.replace('_', '-')).toLanguageTag()
    return if (tag == "und") "" else tag
}

/** Every subtitle track id the clips' captions name. */
internal fun List<Track>.captionTrackIds(): Set<String> =
    flatMapTo(mutableSetOf()) { track -> track.clips.flatMap { clip -> clip.captions.map(Caption::trackId) } }

internal fun List<Caption>.onSubtitleTrack(trackId: String): List<Caption> = filter { it.trackId == trackId }

internal fun List<SubtitleTrack>.defaultSubtitleTrack(): SubtitleTrack? = firstOrNull { it.isDefault } ?: firstOrNull()

/** The track with [id], or the default track when [id] is null or names no track. */
internal fun List<SubtitleTrack>.resolveSubtitleTrack(id: String?): SubtitleTrack? =
    firstOrNull { it.id == id } ?: defaultSubtitleTrack()

/** The part of a subtitle file name that says which track it holds, such as `.zh-CN.sdh`. */
internal fun SubtitleTrack.fileTag(): String = buildString {
    if (language.isNotEmpty()) append('.').append(language)
    if (isSdh) append(".sdh")
}

internal fun List<SubtitleTrack>.subtitleTracksToJson(): JSONArray = JSONArray().apply {
    forEach { track ->
        put(JSONObject().apply {
            put("id", track.id)
            put("name", track.name)
            if (track.language.isNotEmpty()) put("language", track.language)
            put("default", track.isDefault)
            if (track.isSdh) put("sdh", true)
            if (!track.isEnabled) put("enabled", false)
        })
    }
}

internal fun subtitleTracksFromJson(array: JSONArray?, captionTrackIds: Set<String>): List<SubtitleTrack> {
    val stored = (0 until minOf(array?.length() ?: 0, MAX_SUBTITLE_TRACKS)).mapNotNull { index ->
        val json = array?.optJSONObject(index) ?: return@mapNotNull null
        SubtitleTrack(
            id = json.optString("id", ""),
            name = json.optString("name", ""),
            language = json.optString("language", ""),
            isDefault = json.optBoolean("default", false),
            isSdh = json.optBoolean("sdh", false),
            isEnabled = json.optBoolean("enabled", true),
        )
    }
    return normalizeSubtitleTracks(stored, captionTrackIds)
}
