package com.novacut.editor.model

import androidx.compose.runtime.Immutable

/** The track every caption made before subtitle tracks existed belongs to. */
const val DEFAULT_SUBTITLE_TRACK_ID = "default"

/**
 * One named subtitle track: a language version, an SDH track or a commentary track.
 * Captions name their track through [Caption.trackId]. [language] is a BCP 47 tag,
 * or empty when the track hasn't been given one.
 */
@Immutable
data class SubtitleTrack(
    val id: String,
    val name: String,
    val language: String = "",
    val isDefault: Boolean = false,
    val isSdh: Boolean = false,
    val isEnabled: Boolean = true,
)
