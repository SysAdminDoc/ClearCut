package com.novacut.editor.model

/**
 * Reusable offline stabilization assumptions. This is deliberately data-only:
 * it describes the lens, motion search, crop, and sync choices used for a
 * future analysis, never executable code or a source-media path.
 */
data class StabilizationProfile(
    val id: String = "balanced-handheld",
    val name: String = "Balanced handheld",
    val lens: StabilizationLensProfile = StabilizationLensProfile(),
    val motion: StabilizationMotionProfile = StabilizationMotionProfile(),
    val cropScale: Float = 1.1f,
    val syncOffsetMs: Long = 0L,
    /** Set when the profile was converted from another app's file, kept for provenance. */
    val importedFrom: StabilizationProfileSource? = null,
) {
    init {
        require(id.isNotBlank() && id.length <= 128) { "Stabilization profile id is invalid" }
        require(name.isNotBlank() && name.length <= 120) { "Stabilization profile name is invalid" }
        require(cropScale.isFinite() && cropScale in 1f..1.3f) {
            "Stabilization profile crop scale must be between 1 and 1.3"
        }
        require(syncOffsetMs in -60_000L..60_000L) {
            "Stabilization profile sync offset must remain within 60 seconds"
        }
    }
}

/**
 * The file a profile was converted from: its format and version, the app version that wrote it when the
 * file says, and the SHA-256 of the original bytes. Never a path to that file.
 */
data class StabilizationProfileSource(
    val format: String,
    val formatVersion: Int,
    val appVersion: String? = null,
    val sourceSha256: String,
) {
    init {
        require(format in SUPPORTED_FORMATS) { "Stabilization profile source format is not supported" }
        require(formatVersion in 1..999) { "Stabilization profile source version is invalid" }
        require(appVersion == null || appVersion.length in 1..40) { "Stabilization profile source app version is invalid" }
        require(sourceSha256.length == 64 && sourceSha256.all { it in "0123456789abcdef" }) {
            "Stabilization profile source hash must be a lowercase SHA-256"
        }
    }

    companion object {
        const val GYROFLOW = "gyroflow"
        val SUPPORTED_FORMATS = setOf(GYROFLOW)
    }
}

data class StabilizationMotionProfile(
    val smoothingStrength: Float = 0.5f,
    val cropPercentage: Float = 0.15f,
    val algorithm: String = "LK_OPTICAL_FLOW",
    val maxFeatures: Int = 300,
    val useAffine: Boolean = true,
    val analysisIntervalMs: Long? = null,
    val smoothingWindow: Int = 5,
) {
    init {
        require(smoothingStrength.isFinite() && smoothingStrength in 0f..1f)
        require(cropPercentage.isFinite() && cropPercentage in 0f..0.3f)
        require(maxFeatures in 1..1_000)
        require(analysisIntervalMs == null || analysisIntervalMs in 1L..10_000L)
        require(smoothingWindow in 1..31)
    }
}
