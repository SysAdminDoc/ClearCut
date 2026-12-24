package com.novacut.editor.engine

import android.content.ContextWrapper
import android.net.FakeUri
import android.net.SecondFakeUri
import com.novacut.editor.engine.VideoMattingEngine.MattingConfig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The matting engine is a stub until the RVM model ships, so it must keep reporting
 * "not ready" and refuse work instead of handing back fake output.
 */
class VideoMattingEngineTest {

    @Test
    fun stubReportsNotReadyAndProducesNothing() = runBlocking {
        val engine = VideoMattingEngine(ContextWrapper(null))

        assertFalse(engine.isModelReady())
        assertFalse(engine.downloadModel())
        assertNull(engine.processVideo(FakeUri, SecondFakeUri))

        // The default config is the preview setup: preview quality at the preview ratio.
        val config = MattingConfig()
        assertEquals(MattingConfig.Quality.PREVIEW, config.quality)
        assertEquals(VideoMattingEngine.PREVIEW_DOWNSAMPLE_RATIO, config.downsampleRatio, 0f)
        assertEquals(MattingConfig.BackgroundMode.TRANSPARENT, config.backgroundMode)
    }
}
