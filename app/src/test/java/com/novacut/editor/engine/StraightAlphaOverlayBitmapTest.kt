package com.novacut.editor.engine

import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.nio.ByteBuffer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StraightAlphaOverlayBitmapTest {

    @Test
    fun aSoftEdgeReachesMedia3AtFullColorSoItsBlendDoesNotDarkenIt() {
        // A half-transparent white edge pixel, drawn the way Android draws: premultiplied.
        val drawn = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        drawn.eraseColor(Color.argb(128, 255, 255, 255))
        assertTrue("Android stores it premultiplied", storedBytes(drawn)[0] in 126..130)

        val straight = StraightAlphaOverlayBitmap()
        val handed = straight.of(drawn)
        val bytes = storedBytes(handed)
        assertEquals(128, bytes[3])
        // Media3 blends rgb * a + video * (1 - a). At 255 over black that's the 128 the
        // edge should be; the premultiplied 128 would come out 64, the dark fringe.
        assertTrue("stored red ${bytes[0]}", bytes[0] >= 254)

        assertSame("unchanged contents reuse the copy", handed, straight.of(drawn))
        // Gray channels read the same whether the native store is RGBA (a phone) or BGRA
        // (Robolectric's desktop Skia), so only the alpha byte tells the copies apart.
        drawn.eraseColor(Color.argb(64, 255, 255, 255))
        val recopied = storedBytes(straight.of(drawn))
        assertEquals("new contents are copied again", 64, recopied[3])
        assertTrue("recopied red ${recopied[0]}", recopied[0] >= 250)
    }

    private fun storedBytes(bitmap: Bitmap): IntArray {
        val buffer = ByteBuffer.allocate(bitmap.byteCount)
        bitmap.copyPixelsToBuffer(buffer)
        // ARGB_8888 stores alpha in the last byte; the color order depends on the native store.
        return IntArray(4) { buffer.get(it).toInt() and 0xFF }
    }
}
