package com.novacut.editor.engine

import com.novacut.editor.model.ProxyResolution
import org.junit.Assert.assertEquals
import org.junit.Test

/** A proxy rendered at one resolution setting must never stand in for another. */
class ProxyCacheKeyTest {

    private val source = "content://media/external/video/media/42"

    @Test
    fun eachResolutionGetsItsOwnFileAndARenderCleansUpTheOthers() {
        val keys = ProxyResolution.entries.map { ProxyEngine.cacheKey(source, it) }
        assertEquals(ProxyResolution.entries.size, keys.toSet().size)

        // Older builds named the file by the source hash alone.
        val legacy = keys.first().substringBefore('_')
        val otherSource = ProxyEngine.cacheKey("content://media/external/video/media/43", ProxyResolution.HALF)

        val stale = ProxyEngine.staleSiblingKeys(keys + legacy + otherSource + "unrelated", source, ProxyResolution.EIGHTH)

        assertEquals(
            setOf(
                ProxyEngine.cacheKey(source, ProxyResolution.HALF),
                ProxyEngine.cacheKey(source, ProxyResolution.QUARTER),
                legacy,
            ),
            stale.toSet(),
        )
    }
}
