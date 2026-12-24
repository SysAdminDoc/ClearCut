package com.novacut.editor

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/**
 * Offline dependency truth gate.
 *
 * The version catalog is intentionally pinned and the committed snapshot is
 * refreshed separately from authoritative Maven/release metadata. This test
 * never needs network access: it checks that every tracked pin has provenance,
 * a review date, and an executable compatibility path before a catalog change
 * can be treated as current.
 *
 * Refresh: `python scripts/refresh_dependency_freshness.py`
 * Probe: `python scripts/probe_dependency_upgrade.py --dependency <key> --version <candidate>`
 */
class DependencyFreshnessTest {

    private companion object {
        const val REVIEW_HORIZON_DAYS = 30
    }

    private val trackedVersionKeys = setOf(
        "agp",
        "kotlin",
        "ksp",
        "composeBom",
        "media3",
        "hilt",
        "room",
        "coroutines",
        "coreKtx",
        "activity",
        "lifecycle",
        "navigation",
        "coil",
        "okhttp",
        "sqlite",
        "lottieCompose",
        "onnxruntime",
        "mediapipe",
        "protobufJavalite",
        "robolectric",
        "androidxBenchmark",
        "gradleWrapper",
    )

    @Test
    fun sourceBackedSnapshotMatchesThePinnedCatalog() {
        val root = locateRepoRoot() ?: return
        val snapshotFile = File(root, "scripts/dependency_freshness_snapshot.json")
        assertTrue("Committed dependency freshness snapshot is missing.", snapshotFile.isFile)
        val snapshot = JSONObject(snapshotFile.readText())
        assertEquals(1, snapshot.getInt("schemaVersion"))
        assertTrue(
            "Refresh command must remain executable from the repository root.",
            snapshot.getString("refreshCommand").contains("scripts/refresh_dependency_freshness.py"),
        )
        assertTrue(
            "Catalog changes must be gated by the local compatibility probe.",
            snapshot.getJSONObject("policy").getBoolean("catalogChangesRequireProbe"),
        )
        assertEquals(
            "strict",
            snapshot.getJSONObject("policy").getString("dependencyVerification"),
        )
        val policy = snapshot.getJSONObject("policy")
        val reviewHorizonDays = policy.getInt("reviewHorizonDays")
        assertEquals("Review horizon must remain the fixed 30-day policy.", REVIEW_HORIZON_DAYS, reviewHorizonDays)
        assertTrue(
            "Offline freshness report command must remain executable.",
            policy.getString("offlineReportCommand").contains("scripts/check_dependency_freshness.py"),
        )

        val asOf = LocalDate.now(ZoneOffset.UTC)
        val reviewDates = linkedMapOf<String, LocalDate>()
        val facts = snapshot.getJSONObject("facts")
        facts.keys().forEach { factKey ->
            val fact = facts.getJSONObject(factKey)
            assertIsoDate(fact.getString("reviewedOn"), "$factKey review date")
            reviewDates["fact $factKey"] = LocalDate.parse(fact.getString("reviewedOn"))
            assertHttpUrl(fact.getString("source"), "$factKey source")
        }
        reviewDates["snapshot"] = LocalDate.parse(snapshot.getString("reviewedOn"))

        // The wrapper pin lives in gradle-wrapper.properties, not the catalog.
        val catalog = parseCatalogVersions(root) + ("gradleWrapper" to wrapperGradleVersion(root))
        val dependencies = snapshot.getJSONObject("dependencies")
        trackedVersionKeys.forEach { key ->
            assertTrue("Snapshot is missing tracked dependency '$key'.", dependencies.has(key))
            val entry = dependencies.getJSONObject(key)
            val pinned = entry.getString("pinnedVersion")
            assertEquals("Snapshot pin for '$key' drifted from libs.versions.toml.", pinned, catalog[key])
            assertHttpUrl(entry.getString("source"), "$key release source")
            assertHttpUrl(entry.getString("metadataSource"), "$key metadata source")
            assertIsoDate(entry.getString("reviewedOn"), "$key review date")
            reviewDates[key] = LocalDate.parse(entry.getString("reviewedOn"))

            val probe = entry.getJSONObject("compatibilityProbe")
            if (entry.getString("state") == "probing" || probe.getString("status") == "running") {
                // probe_dependency_upgrade.py names the dependency it is probing; any other
                // unfinished probe is a leftover from a run that never restored the snapshot.
                assertEquals(
                    "$key holds an unfinished compatibility probe.",
                    key,
                    System.getenv("CLEARCUT_DEPENDENCY_PROBE"),
                )
            }
            assertTrue(
                "$key must name the executable compatibility probe.",
                probe.getString("command").contains("scripts/probe_dependency_upgrade.py"),
            )
            val decision = entry.getJSONObject("candidateDecision")
            assertNonBlank(decision.getString("action"), "$key candidate decision")
            assertNonBlank(decision.getString("candidateVersion"), "$key candidate version")
            assertTrue(
                "$key candidate decision must retain an executable probe.",
                decision.getString("probe").contains("scripts/probe_dependency_upgrade.py"),
            )
            if (key == "androidxBenchmark") {
                assertEquals("pre-release", entry.getString("state"))
                assertEquals("retain-beta", decision.getString("action"))
                assertEquals("beta", decision.getString("releaseChannel"))
                assertTrue(decision.has("stableAlternative"))
            }
            if (probe.getString("status") == "passed") {
                assertEquals(
                    "A passing probe cannot describe a different catalog pin.",
                    pinned,
                    probe.getString("version"),
                )
            }
            val state = entry.getString("state")
            if (state != "current") {
                assertNonBlank(entry.getString("reason"), "$key hold reason")
                assertNonBlank(entry.getString("unblockCondition"), "$key unblock condition")
                assertTrue(
                    "$key unblock condition must be executable, not a vague reminder.",
                    entry.getString("unblockCondition").contains("scripts/probe_dependency_upgrade.py"),
                )
            }
            if (state == "held") {
                assertEquals("Held candidates must declare a hold decision.", "hold", decision.getString("action"))
                assertTrue(
                    "Held candidate must differ from the pinned version until its probe passes.",
                    decision.getString("candidateVersion") != pinned,
                )
            }
            if (state == "pre-release") {
                assertEquals("Pre-release entries must declare a retain-beta decision.", "retain-beta", decision.getString("action"))
                assertTrue(
                    "Pre-release candidate must retain an executable probe.",
                    decision.getString("probe").contains("scripts/probe_dependency_upgrade.py"),
                )
            }
            if (state == "migration-required") {
                assertEquals("Migration-required entries must remain held.", "hold", decision.getString("action"))
            }
        }
        val stale = staleReviews(reviewDates, asOf, reviewHorizonDays)
        assertTrue(staleReviewMessage(stale, asOf, reviewHorizonDays, snapshot.getString("refreshCommand")), stale.isEmpty())
    }

    @Test
    fun theExpiryGateNamesEveryStaleEntryAndTheRefreshCommand() {
        val asOf = LocalDate.of(2026, 12, 24)
        val stale = staleReviews(
            linkedMapOf(
                "kotlin" to LocalDate.of(2026, 10, 5),
                "okhttp" to LocalDate.of(2026, 11, 24),
                "room" to LocalDate.of(2026, 11, 23),
                "coil" to LocalDate.of(2026, 12, 25),
            ),
            asOf,
            REVIEW_HORIZON_DAYS,
        )

        assertEquals(listOf("kotlin", "room", "coil"), stale.keys.toList())
        val message = staleReviewMessage(stale, asOf, REVIEW_HORIZON_DAYS, "python scripts/refresh_dependency_freshness.py")
        assertTrue(message, message.contains("kotlin (reviewed 2026-10-05)"))
        assertTrue(message, message.contains("coil (reviewed 2026-12-25, in the future)"))
        assertTrue(message, message.contains("python scripts/refresh_dependency_freshness.py"))
    }

    @Test
    fun knownUpstreamReleaseFactsStaySourceBacked() {
        val root = locateRepoRoot() ?: return
        val facts = JSONObject(
            File(root, "scripts/dependency_freshness_snapshot.json").readText()
        ).getJSONObject("facts")

        val agp = facts.getJSONObject("agp_9_2_0")
        assertEquals("9.2.0", agp.getString("version"))
        assertEquals("stable", agp.getString("status"))
        assertEquals("9.4.1", agp.getString("requiresGradle"))
        assertHttpUrl(agp.getString("source"), "AGP 9.2 source")

        val lifecycle = facts.getJSONObject("lifecycle_2_11_0")
        assertEquals("2.11.0", lifecycle.getString("version"))
        assertEquals("stable", lifecycle.getString("status"))
        assertEquals("9.2.0", lifecycle.getString("requiresAgp"))
        assertHttpUrl(lifecycle.getString("source"), "Lifecycle 2.11 source")

        val room = facts.getJSONObject("room3_0_0")
        assertEquals("3.0.0", room.getString("version"))
        assertEquals("stable", room.getString("status"))
        assertEquals("androidx.room3:room3-runtime", room.getString("coordinate"))
        assertHttpUrl(room.getString("source"), "Room 3 source")
    }

    @Test
    fun everyTrackedKeyExistsInTheVersionCatalog() {
        val root = locateRepoRoot() ?: return
        // The wrapper's version lives in gradle-wrapper.properties, not the catalog.
        val catalog = parseCatalogVersions(root) + ("gradleWrapper" to wrapperGradleVersion(root))
        val missing = trackedVersionKeys.filterNot { it in catalog }
        assertTrue(
            "Tracked dependency keys missing from libs.versions.toml: $missing",
            missing.isEmpty(),
        )
    }

    /** Review dates older than the horizon, or later than today. */
    private fun staleReviews(
        reviewDates: Map<String, LocalDate>,
        asOf: LocalDate,
        horizonDays: Int,
    ): Map<String, LocalDate> = reviewDates.filterValues { reviewedOn ->
        ChronoUnit.DAYS.between(reviewedOn, asOf) !in 0..horizonDays
    }

    private fun staleReviewMessage(
        stale: Map<String, LocalDate>,
        asOf: LocalDate,
        horizonDays: Int,
        refreshCommand: String,
    ): String = "Dependency freshness evidence is past its ${horizonDays}-day horizon as of $asOf: " +
        stale.entries.joinToString(", ") { (key, reviewedOn) ->
            "$key (reviewed $reviewedOn${if (reviewedOn.isAfter(asOf)) ", in the future" else ""})"
        } + ". Refresh it from the repository root with `$refreshCommand`, then rerun this test."

    private fun wrapperGradleVersion(root: File): String {
        val properties = File(root, "gradle/wrapper/gradle-wrapper.properties").readText()
        return requireNotNull(Regex("""gradle-(\d+(?:\.\d+)+)-(?:bin|all)\.zip""").find(properties)) {
            "gradle-wrapper.properties names no Gradle distribution"
        }.groupValues[1]
    }

    private fun parseCatalogVersions(root: File): Map<String, String> {
        val toml = File(root, "gradle/libs.versions.toml")
        if (!toml.exists()) return emptyMap()

        val versions = mutableMapOf<String, String>()
        var inVersionsSection = false
        for (line in toml.readLines()) {
            val trimmed = line.trim()
            if (trimmed == "[versions]") {
                inVersionsSection = true
                continue
            }
            if (trimmed.startsWith("[") && trimmed != "[versions]") {
                inVersionsSection = false
                continue
            }
            if (inVersionsSection && "=" in trimmed) {
                val parts = trimmed.split("=", limit = 2)
                val key = parts[0].trim()
                val value = parts[1].trim().removeSurrounding("\"")
                versions[key] = value
            }
        }
        return versions
    }

    private fun assertHttpUrl(value: String, label: String) {
        assertTrue("$label must be an HTTPS URL.", value.startsWith("https://"))
    }

    private fun assertIsoDate(value: String, label: String) {
        assertTrue("$label must use YYYY-MM-DD.", Regex("\\d{4}-\\d{2}-\\d{2}").matches(value))
    }

    private fun assertNonBlank(value: String, label: String) {
        assertTrue("$label must not be blank.", value.trim().isNotEmpty())
    }

    private fun locateRepoRoot(): File? {
        val userDir = System.getProperty("user.dir") ?: return null
        var dir: File? = File(userDir).absoluteFile
        repeat(6) {
            val current = dir ?: return null
            if (File(current, ".git").exists()) return current
            dir = current.parentFile
        }
        return null
    }
}
