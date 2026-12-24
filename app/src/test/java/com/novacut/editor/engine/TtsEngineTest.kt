package com.novacut.editor.engine

import android.content.Context
import android.os.Looper
import android.speech.tts.TextToSpeech
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowTextToSpeech
import java.io.File
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TtsEngineTest {

    @Test
    fun synthesizeTurnsTextIntoAFinishedWavInTheTtsFolder() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val engine = TtsEngine(context)
        engine.initialize()
        val tts = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
        tts.onInitListener.onInit(TextToSpeech.SUCCESS)
        // The shadow writes the text to the requested file, then reports onStart and onDone.
        tts.simulateSynthesizeToFileResult(TextToSpeech.SUCCESS)
        val progress = CopyOnWriteArrayList<Float>()
        val scope = CoroutineScope(Dispatchers.IO)
        try {
            // synthesize hops to the main thread, which this test owns: run it from a
            // worker and pump the main looper until it finishes.
            val job = scope.async {
                engine.synthesize("Hello there", TtsEngine.VoiceStyle.DEEP, Locale.US) { progress += it }
            }
            val deadline = System.currentTimeMillis() + 10_000L
            while (!job.isCompleted && System.currentTimeMillis() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5L)
            }
            assertTrue("synthesis never finished", job.isCompleted)
            val wav = runBlocking { job.await() }

            assertNotNull("synthesis returned no file", wav)
            assertEquals(File(context.filesDir, "tts_output"), wav!!.parentFile)
            assertTrue(wav.name, wav.name.startsWith("tts_") && wav.name.endsWith(".wav"))
            assertFalse(wav.name, wav.name.endsWith(".partial.wav"))
            assertEquals("Hello there", wav.readText().trim())
            assertEquals("Hello there", tts.lastSynthesizeToFileText)
            // Written as a partial file first, then promoted to the finished name.
            assertFalse(tts.lastSynthesizeToFile.exists())
            assertEquals(listOf(0.1f, 1f), progress.toList())
        } finally {
            scope.cancel()
            engine.release()
        }
    }
}
