package com.novacut.editor.engine

import android.net.FakeUri
import org.junit.Assert.assertEquals
import org.junit.Test

class FilmstripFrameSourceTest {

    @Test
    fun stripTimesMatchTheRetrieverLayoutAndShareTheSingleThumbnailCacheKey() {
        assertEquals(listOf(0L, 2_500_000L, 5_000_000L, 7_500_000L), filmstripFrameTimesUs(10_000L, 4))
        assertEquals(emptyList<Long>(), filmstripFrameTimesUs(0L, 4))
        assertEquals(emptyList<Long>(), filmstripFrameTimesUs(10_000L, 0))
        assertEquals("${FakeUri}_2500000_80x45", thumbnailCacheKey(FakeUri, 2_500_000L, 80, 45))
    }
}
