package com.novacut.editor.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportPerformanceHintTest {

    private val ms = 1_000_000L

    @Test
    fun targetComesFromTheExportsOwnEarlyCadenceAndWorkThreadsAreChosenByName() {
        val tracker = ExportCadenceTracker()
        assertNull(tracker.record(0f, 0L))
        assertEquals(100 * ms, tracker.record(0.01f, 100 * ms))
        assertNull(tracker.record(0.019f, 150 * ms))
        assertEquals(100 * ms, tracker.record(0.03f, 300 * ms))
        assertNull(tracker.targetNanos)
        assertEquals(150 * ms, tracker.record(0.04f, 450 * ms))
        assertEquals(100 * ms, tracker.targetNanos)

        val threads = listOf(
            1 to "main",
            2 to "Transformer:Int",
            3 to "Effect:DefaultV",
            4 to "RenderThread",
            5 to "MediaCodec_loop",
        ) + (100 until 130).map { it to "ExoPlayer:Playb" }
        val tids = ExportHintPolicy.workThreadIds(threads)
        assertArrayEquals(intArrayOf(2, 3, 5), tids.take(3).toIntArray())
        assertEquals(ExportHintPolicy.MAX_THREADS, tids.size)
        assertTrue(ExportHintPolicy.preferPowerEfficiency(appInForeground = false))
    }
}
