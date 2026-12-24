package com.novacut.editor.engine

import org.json.JSONArray

/** One downloadable file attached to a GitHub release. */
data class ReleaseAsset(
    val name: String,
    val sizeBytes: Long,
    val downloadUrl: String,
)

/**
 * Which release APK fits this device. Releases ship one APK per ABI plus a
 * universal APK that carries every ABI and is about four times larger, so the
 * update notice names the file the device should take instead of leaving the
 * user to pick from the release page.
 */
sealed interface AssetChoice {
    /** The device's primary ABI, from `Build.SUPPORTED_ABIS[0]`; blank when Android reported none. */
    val deviceAbi: String

    /** The release has an APK built for [deviceAbi]. */
    data class Matching(override val deviceAbi: String, val asset: ReleaseAsset) : AssetChoice

    /** No APK for [deviceAbi], so the universal build is the one to take. */
    data class Universal(override val deviceAbi: String, val asset: ReleaseAsset) : AssetChoice

    /** The release exposes no usable APK; only its page can help. */
    data class None(override val deviceAbi: String) : AssetChoice
}

object ReleaseAssetPicker {
    const val UNIVERSAL_SUFFIX = "-universal.apk"

    /** Only links into this repository's own release downloads are offered as a direct download. */
    const val DOWNLOAD_URL_PREFIX = "${UpdateChecker.RELEASES_PAGE}/download/"

    fun choose(assets: List<ReleaseAsset>, primaryAbi: String?): AssetChoice {
        val abi = primaryAbi?.trim().orEmpty()
        val apks = assets.filter { it.isUsableApk() }
        if (abi.isNotEmpty()) {
            apks.firstOrNull { it.name.endsWith("-$abi.apk") }?.let { return AssetChoice.Matching(abi, it) }
        }
        apks.firstOrNull { it.name.endsWith(UNIVERSAL_SUFFIX) }?.let { return AssetChoice.Universal(abi, it) }
        return AssetChoice.None(abi)
    }

    /** Reads the `assets` array of a GitHub release response; malformed entries are skipped. */
    fun parse(assets: JSONArray?): List<ReleaseAsset> {
        if (assets == null) return emptyList()
        return (0 until assets.length()).mapNotNull { index ->
            val entry = assets.optJSONObject(index) ?: return@mapNotNull null
            ReleaseAsset(
                name = entry.optString("name").trim(),
                sizeBytes = entry.optLong("size", 0L),
                downloadUrl = entry.optString("browser_download_url").trim(),
            )
        }
    }

    private fun ReleaseAsset.isUsableApk(): Boolean =
        name.endsWith(".apk") && sizeBytes > 0L && downloadUrl.startsWith(DOWNLOAD_URL_PREFIX)
}
