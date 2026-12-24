package com.novacut.editor.model

/**
 * Which source channels a clip plays. Camera files often record one microphone per
 * side, so a clip can play just its left or right channel on both speakers.
 * Splitting a clip into two mono sources gives one clip of each.
 */
enum class AudioChannelMapping {
    PASS_THROUGH,
    LEFT_TO_STEREO,
    RIGHT_TO_STEREO;

    /** Channels the source must have for this mapping to play what it says. */
    val requiredSourceChannels: Int
        get() = if (this == RIGHT_TO_STEREO) 2 else 1

    companion object {
        /** Saved names that are missing or unknown read as pass-through. */
        fun fromStoredName(name: String?): AudioChannelMapping =
            entries.firstOrNull { it.name == name } ?: PASS_THROUGH
    }
}
