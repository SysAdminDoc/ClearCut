package com.novacut.editor.engine

import com.novacut.editor.engine.StylusMidiEngine.Transport
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

/**
 * ShuttleXpress / ShuttlePro MIDI layout: CC 1 is the absolute shuttle ring (64 is
 * center, 0 full reverse, 127 full forward), CC 2 the relative jog wheel (1..63
 * clockwise, 65..127 counterclockwise), CC 64..68 buttons pressed at 64 or more.
 */
class StylusMidiEngineTest {

    private class Recorder : StylusMidiEngine.Listener {
        val events = mutableListOf<String>()
        override fun onJog(delta: Int) { events += "jog $delta" }
        override fun onShuttle(speed: Float) { events += "shuttle %.3f".format(Locale.ROOT, speed) }
        override fun onTransport(action: Transport) { events += "transport $action" }
        override fun onMark() { events += "mark" }
    }

    private fun send(vararg ccValue: Pair<Int, Int>): List<String> {
        val recorder = Recorder()
        for ((cc, value) in ccValue) StylusMidiEngine.dispatchControlChange(cc, value, recorder)
        return recorder.events
    }

    @Test
    fun controlChangesBecomeShuttleJogAndTransportEvents() {
        assertEquals(
            listOf(
                "shuttle 1.000", // full forward
                "shuttle -1.000", // full reverse, clamped
                "shuttle 0.000", // center
                "shuttle 0.000", // one step off center is inside the dead zone
                "shuttle 0.508", // 32 / 63 forward
            ),
            send(1 to 127, 1 to 0, 1 to 64, 1 to 65, 1 to 96),
        )
        assertEquals(listOf("jog 1", "jog -1"), send(2 to 1, 2 to 127))
        assertEquals(
            listOf("transport PLAY", "transport STOP", "transport PREV", "transport NEXT", "mark"),
            send(64 to 127, 64 to 0, 65 to 127, 66 to 64, 67 to 100, 68 to 127, 68 to 10, 7 to 127),
        )
    }
}
