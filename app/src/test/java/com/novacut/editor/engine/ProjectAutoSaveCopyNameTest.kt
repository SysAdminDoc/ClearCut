package com.novacut.editor.engine

import com.novacut.editor.model.Project
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

@RunWith(RobolectricTestRunner::class)
class ProjectAutoSaveCopyNameTest {

    private val context = RuntimeEnvironment.getApplication()
    private val ids = listOf("copy-name-original", "copy-name-duplicate")

    @After
    fun tearDown() {
        File(context.filesDir, "autosave").listFiles()
            ?.filter { file -> ids.any { file.name.startsWith(it) } }
            ?.forEach { it.delete() }
    }

    @Test
    fun aDuplicateOpensUnderItsOwnNameAndLeavesTheOriginalAlone() = runBlocking {
        val autoSave = ProjectAutoSave(context)
        val original = ProjectDocumentApplicator.capture(
            project = Project(id = ids[0], name = "Slideshow"),
            state = AutoSaveState(projectId = ids[0]),
        )
        assertTrue(autoSave.saveNow(original))

        assertTrue(autoSave.copyAutoSave(ids[0], ids[1], toProjectName = "Slideshow (Copy)"))

        val copy = autoSave.loadRecoveryDataWithOutcome(ids[1]) as ProjectAutoSave.LoadOutcome.Loaded
        assertEquals("Slideshow (Copy)", copy.document?.project?.name)
        assertEquals(ids[1], copy.document?.project?.id)
        val source = autoSave.loadRecoveryDataWithOutcome(ids[0]) as ProjectAutoSave.LoadOutcome.Loaded
        assertEquals("Slideshow", source.document?.project?.name)
    }
}
