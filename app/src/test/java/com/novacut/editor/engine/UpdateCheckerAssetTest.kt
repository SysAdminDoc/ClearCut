package com.novacut.editor.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The update notice names the APK that fits the device's primary ABI and links
 * straight to it, falls back to the universal APK when the device's ABI has no
 * build, and to the release page when the release has neither.
 */
class UpdateCheckerAssetTest {

    private val version = "v3.83.0"
    private val download = "${UpdateChecker.RELEASES_PAGE}/download/$version"

    private fun releaseJson(assets: List<Triple<String, Long, String>>): String {
        val assetJson = assets.joinToString(",") { (name, size, url) ->
            """{"name":"$name","size":$size,"browser_download_url":"$url"}"""
        }
        return """{"tag_name":"$version","html_url":"${UpdateChecker.RELEASES_PAGE}/tag/$version","assets":[$assetJson]}"""
    }

    private val fullRelease = releaseJson(
        listOf(
            Triple("ClearCut-$version-arm64-v8a.apk", 93_427_407L, "$download/ClearCut-$version-arm64-v8a.apk"),
            Triple("ClearCut-$version-arm64-v8a.apk.sha256", 98L, "$download/ClearCut-$version-arm64-v8a.apk.sha256"),
            Triple("ClearCut-$version-armeabi-v7a.apk", 95_014_625L, "$download/ClearCut-$version-armeabi-v7a.apk"),
            Triple("ClearCut-$version-universal.apk", 364_993_254L, "$download/ClearCut-$version-universal.apk"),
            Triple("ClearCut-$version-x86.apk", 109_947_803L, "$download/ClearCut-$version-x86.apk"),
            Triple("ClearCut-$version-x86_64.apk", 110_610_951L, "$download/ClearCut-$version-x86_64.apk"),
        )
    )

    private fun check(body: String, abi: String?): UpdateChecker.Result.UpdateAvailable {
        val result = UpdateChecker.parseLatestRelease(body, currentVersion = "3.82.0", primaryAbi = abi)
        assertTrue("expected an update, got $result", result is UpdateChecker.Result.UpdateAvailable)
        return result as UpdateChecker.Result.UpdateAvailable
    }

    @Test
    fun everyPublishedAbiGetsItsOwnApkAndADirectLink() {
        val sizes = mapOf(
            "arm64-v8a" to 93_427_407L,
            "armeabi-v7a" to 95_014_625L,
            "x86" to 109_947_803L,
            "x86_64" to 110_610_951L,
        )
        sizes.forEach { (abi, size) ->
            val result = check(fullRelease, abi)
            val choice = result.asset
            assertTrue("$abi should match its own APK, got $choice", choice is AssetChoice.Matching)
            choice as AssetChoice.Matching
            assertEquals(abi, choice.deviceAbi)
            assertEquals("ClearCut-$version-$abi.apk", choice.asset.name)
            assertEquals(size, choice.asset.sizeBytes)
            assertEquals("$download/ClearCut-$version-$abi.apk", result.downloadUrl)
        }
    }

    @Test
    fun anAbiWithNoBuildIsToldToTakeTheUniversalApk() {
        val result = check(fullRelease, "riscv64")
        val choice = result.asset
        assertTrue("riscv64 should fall back to universal, got $choice", choice is AssetChoice.Universal)
        choice as AssetChoice.Universal
        assertEquals("riscv64", choice.deviceAbi)
        assertEquals("ClearCut-$version-universal.apk", choice.asset.name)
        assertEquals(364_993_254L, choice.asset.sizeBytes)
        assertEquals("$download/ClearCut-$version-universal.apk", result.downloadUrl)
    }

    @Test
    fun aMissingAbiApkFallsBackToUniversalAndAMissingUniversalToTheReleasePage() {
        val noArm64 = releaseJson(
            listOf(Triple("ClearCut-$version-universal.apk", 364_993_254L, "$download/ClearCut-$version-universal.apk"))
        )
        assertTrue(check(noArm64, "arm64-v8a").asset is AssetChoice.Universal)

        val noApks = releaseJson(
            listOf(Triple("ClearCut-$version-arm64-v8a.apk.sha256", 98L, "$download/ClearCut-$version-arm64-v8a.apk.sha256"))
        )
        val result = check(noApks, "arm64-v8a")
        assertEquals(AssetChoice.None("arm64-v8a"), result.asset)
        assertEquals("${UpdateChecker.RELEASES_PAGE}/tag/$version", result.downloadUrl)
    }

    @Test
    fun aDownloadLinkOutsideThisRepositorysReleasesIsNeverOffered() {
        val foreign = releaseJson(
            listOf(Triple("ClearCut-$version-arm64-v8a.apk", 93_427_407L, "https://example.com/ClearCut-$version-arm64-v8a.apk"))
        )
        val result = check(foreign, "arm64-v8a")
        assertEquals(AssetChoice.None("arm64-v8a"), result.asset)
        assertEquals("${UpdateChecker.RELEASES_PAGE}/tag/$version", result.downloadUrl)
    }

    @Test
    fun noReportedAbiStillGetsTheUniversalApk() {
        assertTrue(check(fullRelease, null).asset is AssetChoice.Universal)
        assertTrue(check(fullRelease, "").asset is AssetChoice.Universal)
    }

    @Test
    fun theSameVersionIsUpToDate() {
        assertEquals(
            UpdateChecker.Result.UpToDate,
            UpdateChecker.parseLatestRelease(fullRelease, currentVersion = "3.83.0", primaryAbi = "arm64-v8a"),
        )
    }

    @Test
    fun installedBuildAbiReadsTheApksNativeLibraryFolders() {
        val split = sequenceOf("AndroidManifest.xml", "classes.dex", "lib/", "lib/arm64-v8a/", "lib/arm64-v8a/libonnxruntime.so")
        assertEquals(InstalledBuildAbi.Kind.Single("arm64-v8a"), InstalledBuildAbi.fromEntryNames(split))

        val universal = sequenceOf(
            "lib/x86_64/libffmpegkit.so",
            "lib/arm64-v8a/libffmpegkit.so",
            "lib/armeabi-v7a/libffmpegkit.so",
            "lib/x86/libffmpegkit.so",
        )
        assertEquals(
            InstalledBuildAbi.Kind.Universal(listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")),
            InstalledBuildAbi.fromEntryNames(universal),
        )
        assertEquals(InstalledBuildAbi.Kind.Unknown, InstalledBuildAbi.fromEntryNames(sequenceOf("classes.dex", "lib/")))
    }
}
