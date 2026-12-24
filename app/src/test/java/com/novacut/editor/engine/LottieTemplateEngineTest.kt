package com.novacut.editor.engine

import android.content.Context
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.airbnb.lottie.LottieCompositionFactory
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LottieTemplateEngineTest {

    @Test
    fun rendersTheFrameAtTheRequestedTimeAndTheFinishedCardForReducedMotion() {
        // One second (30 frames at 30 fps) of a white square fading in linearly.
        val composition = LottieCompositionFactory.fromJsonStringSync(FADE_IN_JSON, null).value!!
        assertEquals(1000f, composition.duration, 1f)
        val engine = LottieTemplateEngine(ApplicationProvider.getApplicationContext<Context>())

        fun alphaAt(timeMs: Long, reducedMotion: Boolean = false): Int {
            val frame = engine.renderFrame(composition, timeMs, 100, 100, forceReducedMotion = reducedMotion)
            return Color.alpha(frame.getPixel(50, 50)).also { frame.recycle() }
        }

        assertEquals(0, alphaAt(0L))
        assertEquals(128f, alphaAt(500L).toFloat(), 3f) // halfway through the fade
        assertEquals(255, alphaAt(1_000L))
        assertEquals(255, alphaAt(9_000L)) // past the end holds the last frame
        assertEquals(255, alphaAt(0L, reducedMotion = true)) // reduced motion shows the finished card
    }

    private companion object {
        const val FADE_IN_JSON = """{"v":"5.7.4","fr":30,"ip":0,"op":30,"w":100,"h":100,"nm":"fade","ddd":0,"assets":[],
"layers":[{"ddd":0,"ind":1,"ty":1,"nm":"white","sr":1,
"ks":{"o":{"a":1,"k":[{"t":0,"s":[0],"o":{"x":[0],"y":[0]},"i":{"x":[1],"y":[1]}},{"t":30,"s":[100]}]},
"r":{"a":0,"k":0},"p":{"a":0,"k":[50,50,0]},"a":{"a":0,"k":[50,50,0]},"s":{"a":0,"k":[100,100,100]}},
"ao":0,"sw":100,"sh":100,"sc":"#ffffff","ip":0,"op":31,"st":0,"bm":0}]}"""
    }
}
