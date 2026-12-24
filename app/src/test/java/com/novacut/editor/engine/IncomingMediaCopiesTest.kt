package com.novacut.editor.engine

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

@RunWith(RobolectricTestRunner::class)
class IncomingMediaCopiesTest {

    private val context = RuntimeEnvironment.getApplication()

    @Test
    fun aFailedProbeOnMediaAnotherProjectOwnsLeavesItInPlace() {
        // A file already in managed media, as another project's clip would be.
        val shared = File(managedMediaDir(context).apply { mkdirs() }, "shared-clip.mp4")
            .apply { writeBytes(ByteArray(64) { it.toByte() }) }
        val copied = mutableListOf<Uri>()
        val copies = IncomingMediaCopies(context, copied)

        val managed = copies.take(Uri.fromFile(shared), "video")
        assertNotNull(managed)
        assertEquals(shared.canonicalFile, File(managed!!.path!!))
        assertTrue("a reused file isn't a copy to roll back", copied.isEmpty())

        copies.discard(managed)
        assertTrue("the shared file must survive the failed probe", shared.isFile)
        assertTrue(mediaAssetSidecarFileFor(shared.canonicalFile).isFile)
    }

    @Test
    fun aFreshCopyThatFailsIsStillDeleted() {
        val outside = File(context.cacheDir, "incoming.mp4").apply { writeBytes(ByteArray(64) { 7 }) }
        val copied = mutableListOf<Uri>()
        val copies = IncomingMediaCopies(context, copied)

        val managed = copies.take(Uri.fromFile(outside), "video")
        assertNotNull(managed)
        assertNotEquals(outside.canonicalFile, File(managed!!.path!!))
        assertEquals(listOf(managed), copied)

        copies.discard(managed)
        assertFalse("a copy made for a failed item is removed", File(managed.path!!).exists())
        assertTrue(copied.isEmpty())
        assertTrue("the user's own file is never touched", outside.isFile)
    }
}
