package com.novacut.editor.engine

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novacut.editor.model.Clip
import com.novacut.editor.model.TimelineTimebase
import com.novacut.editor.model.Track
import com.novacut.editor.model.TrackType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * FCPXML is parsed with the platform's own XML stack, which on a phone is not the JDK
 * parser the JVM suite runs on. These run the same documents through the device's
 * parser: a plain round trip (which failed on every phone while ClearCut set parser
 * features Android rejects), an external entity aimed at an app-private file, and a
 * nested entity bomb. Both hostile documents are refused for their internal DTD.
 */
@RunWith(AndroidJUnit4::class)
class FcpxmlDeviceParserInstrumentationTest {
    private val engine = TimelineExchangeEngine(null)

    @Test
    fun anExportedFcpxmlImportsBackThroughTheDeviceParser() {
        val source = Clip(
            id = "device-clip",
            sourceUri = Uri.parse("file:///sdcard/Movies/device-clip.mp4"),
            sourceDurationMs = 2_000L,
            timelineStartMs = 0L,
            trimStartMs = 0L,
            trimEndMs = 2_000L,
            name = "Device clip",
        )
        val xml = engine.exportToFcpxml(
            tracks = listOf(Track(type = TrackType.VIDEO, index = 0, clips = listOf(source))),
            projectName = "Device parser",
            timebase = TimelineTimebase(30),
        )

        val imported = engine.importFromFcpxml(xml, Uri::parse)

        assertEquals(emptyList<String>(), imported.warnings)
        assertEquals("Device clip", imported.tracks.single().clips.single().name)
    }

    /** The JVM suite's fcpxml-storyline.fcpxml fixture, run through the phone's parser. */
    @Test
    fun aStorylineWithEveryElementKindImportsThroughTheDeviceParser() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE fcpxml>
            <fcpxml version="1.11">
              <resources>
                <format id="r0" name="FFVideoFormat1080p30" frameDuration="1/30s" width="1920" height="1080"/>
                <asset id="r1" name="Opening" start="0s" duration="20s" hasVideo="1" hasAudio="1">
                  <media-rep kind="original-media" src="file:///sdcard/Movies/opening.mov"/>
                </asset>
                <asset id="r2" name="Interview" start="0s" duration="60s" hasVideo="1" hasAudio="1">
                  <media-rep kind="original-media" src="file:///sdcard/Movies/interview.mov"/>
                </asset>
                <effect id="r3" name="Basic Title" uid=".../Titles.localized/Basic Title.moti"/>
                <media id="r4" name="Compound">
                  <sequence format="r0" duration="2s">
                    <spine>
                      <asset-clip ref="r2" name="Inside the compound" offset="0s" start="40s" duration="2s"/>
                    </spine>
                  </sequence>
                </media>
              </resources>
              <library>
                <event name="Fixture">
                  <project name="Storyline">
                    <sequence format="r0" duration="12s" tcStart="3600s" tcFormat="NDF">
                      <spine>
                        <asset-clip ref="r1" name="Opening" offset="3600s" start="1s" duration="2s">
                          <title ref="r3" name="Lower third" lane="1" offset="3/2s" duration="1s">
                            <text><text-style ref="ts1">Jane Doe</text-style></text>
                            <text-style-def id="ts1"><text-style font="Helvetica" fontSize="63"/></text-style-def>
                          </title>
                          <asset-clip ref="r2" name="B-roll" lane="1" offset="1s" start="0s" duration="1s"/>
                        </asset-clip>
                        <clip name="Interview" offset="3602s" start="12s" duration="3s">
                          <video ref="r2" offset="10s" start="25s" duration="30s">
                            <audio ref="r2" lane="-1" offset="25s" start="25s" duration="30s"/>
                          </video>
                        </clip>
                        <transition name="Cross Dissolve" offset="3604s" duration="1s"/>
                        <title ref="r3" name="Card" offset="3605s" duration="2s">
                          <text><text-style ref="ts2">Chapter Two</text-style></text>
                          <text-style-def id="ts2"><text-style font="Helvetica" fontSize="80"/></text-style-def>
                        </title>
                        <transition name="Cross Dissolve" offset="3606s" duration="1s"/>
                        <sync-clip name="Synced" offset="3607s" duration="1s"/>
                        <ref-clip ref="r4" name="Compound" offset="3608s" duration="1s"/>
                        <mc-clip ref="r4" name="Multicam" offset="3609s" duration="1s"/>
                        <clip name="Stack" offset="3610s" duration="1s">
                          <spine>
                            <asset-clip ref="r1" offset="0s" start="0s" duration="1/2s"/>
                            <asset-clip ref="r2" offset="1/2s" start="0s" duration="1/2s"/>
                          </spine>
                        </clip>
                        <future-thing name="Newer element" offset="3611s" duration="1s"/>
                      </spine>
                    </sequence>
                  </project>
                </event>
              </library>
            </fcpxml>
        """.trimIndent()

        val imported = engine.importFromFcpxml(xml, Uri::parse)

        val clips = imported.tracks.single().clips
        assertEquals(listOf("Opening", "Interview"), clips.map { it.name })
        assertEquals(listOf(0L, 2_000L), clips.map { it.timelineStartMs })
        assertEquals(listOf(1_000L, 27_000L), clips.map { it.trimStartMs })
        assertEquals(listOf("Jane Doe", "Chapter Two"), imported.textOverlays.map { it.text })
        assertEquals(listOf(500L, 5_000L), imported.textOverlays.map { it.startTimeMs })
        val skipped = listOf(
            "1 connected asset-clip", "2 transition", "1 sync-clip", "1 ref-clip", "1 mc-clip", "1 clip", "1 future-thing",
        )
        assertEquals(imported.warnings.joinToString("\n"), skipped.size, imported.warnings.size)
        skipped.forEachIndexed { index, what ->
            assertTrue(imported.warnings[index], imported.warnings[index].startsWith("FCPXML import skipped $what element(s): "))
        }
    }

    @Test
    fun anExternalEntityNeverReadsALocalFile() {
        val secret = "fcpxml-secret-${UUID.randomUUID()}"
        val target = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "fcpxml-secret.txt")
        target.writeText(secret)
        try {
            val xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE fcpxml [<!ENTITY leak SYSTEM "file://${target.absolutePath}">]>
                <fcpxml version="1.10">
                  <resources>
                    <format id="r1" frameDuration="1/30s"/>
                    <asset id="r2" name="&leak;" src="file:///sdcard/Movies/a.mp4" duration="2s" hasVideo="1"/>
                  </resources>
                  <library><event><project name="&leak;"><sequence format="r1"><spine>
                    <asset-clip ref="r2" name="&leak;" offset="0s" start="0s" duration="2s"/>
                  </spine></sequence></project></event></library>
                </fcpxml>
            """.trimIndent()

            val imported = runCatching { engine.importFromFcpxml(xml, Uri::parse) }

            val seen = imported.getOrNull()?.let { result ->
                result.tracks.flatMap { it.clips }.mapNotNull { it.name } + result.warnings
            }.orEmpty() + listOfNotNull(imported.exceptionOrNull()?.message)
            assertFalse("the entity's file reached the import: $seen", seen.any { it.contains(secret) })
            assertEquals(listOf(INTERNAL_DTD_REFUSAL), imported.getOrNull()?.warnings)
        } finally {
            target.delete()
        }
    }

    @Test
    fun aNestedEntityBombIsRefusedWithoutExpanding() {
        val levels = (1..9).joinToString("\n") { level ->
            val previous = "&e${level - 1};"
            "<!ENTITY e$level \"${previous.repeat(10)}\">"
        }
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE fcpxml [
            <!ENTITY e0 "lol">
            $levels
            ]>
            <fcpxml version="1.10">
              <resources><format id="r1" frameDuration="1/30s"/>
                <asset id="r2" src="file:///sdcard/Movies/a.mp4" duration="2s" hasVideo="1"/></resources>
              <library><event><project name="bomb"><sequence format="r1"><spine>
                <asset-clip ref="r2" name="&e9;" offset="0s" start="0s" duration="2s"/>
              </spine></sequence></project></event></library>
            </fcpxml>
        """.trimIndent()

        val started = System.nanoTime()
        val imported = runCatching { engine.importFromFcpxml(xml, Uri::parse) }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L

        assertTrue("parsing took ${elapsedMs}ms", elapsedMs < 5_000L)
        val longestName = imported.getOrNull()?.tracks.orEmpty()
            .flatMap { it.clips }.maxOfOrNull { it.name?.length ?: 0 } ?: 0
        assertTrue("an entity expanded into a ${longestName}-character name", longestName < 10_000)
        assertEquals(listOf(INTERNAL_DTD_REFUSAL), imported.getOrNull()?.warnings)
    }

    private companion object {
        const val INTERNAL_DTD_REFUSAL =
            "Failed to parse FCPXML: the file declares an internal DTD, which ClearCut doesn't load"
    }
}
