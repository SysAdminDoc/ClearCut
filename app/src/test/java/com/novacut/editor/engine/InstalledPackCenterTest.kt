package com.novacut.editor.engine

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

@RunWith(RobolectricTestRunner::class)
class InstalledPackCenterTest {

    private val context = RuntimeEnvironment.getApplication()
    private val stylePacks = StylePackManager(context)
    private val luts = LutRegistry(context)
    private val effects = EffectShareEngine(context)
    private val stabilization = StabilizationProfileManager(context)
    private val center = InstalledPackCenter(
        templateManager = TemplateManager(context),
        effectShareEngine = effects,
        stylePackManager = stylePacks,
        lutRegistry = luts,
        fontRegistry = FontRegistry(context),
        stabilizationProfileManager = stabilization,
    )

    @Test
    fun projectsWhatEachOwningManagerRecords() {
        installFixtures()

        val packs = center.snapshot()

        val style = packs.single { it.type == InstalledPackType.STYLE }
        assertEquals(STYLE_ID, style.key)
        assertEquals("Center Pack", style.name)
        assertEquals("2", style.version)
        assertEquals("local import", style.origin)
        assertTrue(style.contentHash.orEmpty().matches(SHA256))
        assertEquals(listOf(DeclarativePackContract.STYLE_PACK_CAPABILITY), style.requiredCapabilities)
        assertTrue(style.compatible)
        assertEquals(InstalledPackState.ACTIVE, style.state)
        assertNull(style.rollbackSavedAtEpochMs)
        assertEquals(setOf(InstalledPackAction.REMOVE), style.actions)

        val lut = packs.single { it.type == InstalledPackType.LUT }
        assertEquals(LUT_NAME, lut.key)
        assertNull(lut.version)
        assertTrue(lut.contentHash.orEmpty().matches(SHA256))
        assertEquals(listOf(DeclarativePackContract.LUT_PACK_CAPABILITY), lut.requiredCapabilities)

        val effect = packs.single { it.type == InstalledPackType.EFFECT }
        assertEquals("Warm look", effect.name)
        assertEquals("1", effect.version)
        assertEquals("ClearCut effect export", effect.origin)
        assertTrue(effect.contentHash.orEmpty().matches(SHA256))
        assertEquals(listOf(DeclarativePackContract.EFFECT_PACK_CAPABILITY), effect.requiredCapabilities)
        assertTrue(effect.compatible)
        assertEquals(setOf(InstalledPackAction.REMOVE), effect.actions)

        val profile = packs.single { it.type == InstalledPackType.STABILIZATION_PROFILE }
        assertEquals(StabilizationProfileManager.DEFAULT_PROFILE.name, profile.name)
        assertEquals(listOf(DeclarativePackContract.STABILIZATION_PROFILE_CAPABILITY), profile.requiredCapabilities)
        assertTrue("stabilization has no remove or rollback to delegate to", profile.actions.isEmpty())
        assertFalse(runBlocking { center.remove(profile) })
        assertNotNull(stabilization.activeProfile())
    }

    @Test
    fun removeAndRestoreGoThroughTheOwningManagersRollback() = runBlocking {
        installFixtures()
        val style = center.list().single { it.type == InstalledPackType.STYLE }
        val effect = center.list().single { it.type == InstalledPackType.EFFECT }

        assertTrue(center.remove(style))
        assertTrue(center.remove(effect))
        assertFalse(stylePacks.isInstalled(STYLE_ID))
        assertTrue(effects.listSavedEffects().isEmpty())

        val removed = center.list()
        val removedStyle = removed.single { it.type == InstalledPackType.STYLE }
        assertEquals(InstalledPackState.REMOVED, removedStyle.state)
        assertEquals(setOf(InstalledPackAction.RESTORE), removedStyle.actions)
        assertTrue((removedStyle.rollbackSavedAtEpochMs ?: 0L) > 0L)
        val removedEffect = removed.single { it.type == InstalledPackType.EFFECT }
        assertEquals(InstalledPackState.REMOVED, removedEffect.state)
        assertEquals(effect.contentHash, removedEffect.contentHash)

        assertTrue(center.restore(removedStyle))
        assertTrue(center.restore(removedEffect))
        assertTrue(stylePacks.isInstalled(STYLE_ID))
        assertEquals(listOf(effect.key), effects.listSavedEffects().map { it.name })

        val restored = center.list()
        assertEquals(
            listOf(InstalledPackState.ACTIVE, InstalledPackState.ACTIVE),
            restored.filter { it.type == InstalledPackType.STYLE || it.type == InstalledPackType.EFFECT }
                .map { it.state },
        )
        assertNull(restored.single { it.type == InstalledPackType.STYLE }.rollbackSavedAtEpochMs)
    }

    private fun installFixtures() {
        assertEquals(StylePackFailure.NONE, stylePacks.importFromJson(stylePackJson()).failure)
        File(context.filesDir, "luts/$LUT_NAME").apply {
            parentFile?.mkdirs()
            writeText(validCube())
        }
        assertNotNull(runBlocking { effects.exportEffects("Warm look", emptyList(), null) })
        val profile = stabilization.validateJson(
            stabilization.encode(StabilizationProfileManager.DEFAULT_PROFILE).toString()
        )
        assertTrue(stabilization.install(profile).isValid)
    }

    private fun stylePackJson(): String = """
        {
          "schemaVersion": 1,
          "id": "$STYLE_ID",
          "name": "Center Pack",
          "version": 2,
          "author": "ClearCut tests",
          "license": "MIT",
          "styles": [
            { "id": "style-a", "type": "CLASSIC", "fontSize": 30 }
          ]
        }
    """.trimIndent()

    private fun validCube(): String = buildString {
        appendLine("LUT_3D_SIZE 2")
        repeat(8) { appendLine("0 0 0") }
    }

    private companion object {
        const val STYLE_ID = "center-pack"
        const val LUT_NAME = "center.cube"
        val SHA256 = Regex("[0-9a-f]{64}")
    }
}
