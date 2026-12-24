package com.novacut.editor.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class OnnxSessionFactoryTest {

    @Test
    fun successfulXnnpackProbeSelectsTheAcceleratedProvider() {
        var probeCalls = 0
        val selection = OnnxSessionFactory.selectProvider {
            probeCalls += 1
        }

        assertEquals(1, probeCalls)
        assertEquals(OnnxSessionFactory.ExecutionProvider.XNNPACK, selection.provider)
        assertTrue(selection.xnnpackAttempted)
        assertFalse(selection.fellBackToCpu)
    }

    @Test
    fun providerFailureFallsBackToCpuWithoutRetryingTheFailedProvider() {
        var probeCalls = 0
        val selection = OnnxSessionFactory.selectProvider {
            probeCalls += 1
            error("simulated missing XNNPACK native provider")
        }

        assertEquals(1, probeCalls)
        assertEquals(OnnxSessionFactory.ExecutionProvider.CPU, selection.provider)
        assertTrue(selection.xnnpackAttempted)
        assertTrue(selection.fellBackToCpu)
    }

    @Test
    fun xnnpackThreadPoolIsBoundedAndNeverZero() {
        assertEquals(1, OnnxSessionFactory.xnnpackThreadCount(0))
        assertEquals(1, OnnxSessionFactory.xnnpackThreadCount(1))
        assertEquals(4, OnnxSessionFactory.xnnpackThreadCount(4))
        assertEquals(4, OnnxSessionFactory.xnnpackThreadCount(32))
    }

    @Test
    fun smeWithoutSme2SkipsXnnpackAndTurnsKleidiAiOff() {
        // Issue #55: Whisper closed the app on a Snapdragon 8 Elite Gen 5 phone.
        val policy = OnnxSessionFactory.policyFor(setOf("fp", "asimd", "i8mm", "sme", "smef64f64"), nativeCrashSeen = false)
        assertFalse(policy.tryXnnpack)
        assertTrue(policy.disableKleidiAi)

        val normal = OnnxSessionFactory.policyFor(setOf("fp", "asimd", "i8mm", "sme", "sme2"), nativeCrashSeen = false)
        assertTrue(normal.tryXnnpack)
        assertFalse(normal.disableKleidiAi)
        assertEquals(null, normal.reason)
    }

    @Test
    fun anEarlierNativeCrashInOnnxRuntimeTurnsOnTheSafePath() {
        val policy = OnnxSessionFactory.policyFor(setOf("fp", "asimd"), nativeCrashSeen = true)
        assertFalse(policy.tryXnnpack)
        assertTrue(policy.disableKleidiAi)
    }

    @Test
    fun onlyANativeCrashInsideOnnxRuntimeLeavesTheMarker() {
        val dir = java.nio.file.Files.createTempDirectory("onnx-safe").toFile()
        try {
            val marker = File(dir, OnnxSessionFactory.SAFE_MODE_FILE)
            val ortStack = "signal: SIGILL (ILL_ILLOPC)\n#00 libonnxruntime.so (MlasSgemmOperation+412) rel_pc 0x5a1b2c"
            val libcStack = "signal: SIGSEGV (SEGV_MAPERR)\n#00 libc.so (memcpy+20) rel_pc 0x1000"

            OnnxSessionFactory.noteStartup(marker, listOf(exit(ProcessExitRecorder.REASON_CRASH_NATIVE, libcStack)))
            assertFalse(marker.exists())
            OnnxSessionFactory.noteStartup(marker, listOf(exit(ProcessExitRecorder.REASON_CRASH, ortStack)))
            assertFalse(marker.exists())
            assertTrue(OnnxSessionFactory.currentPolicy().tryXnnpack || ArmCpuFeatures.hasSmeWithoutSme2(ArmCpuFeatures.current))

            OnnxSessionFactory.noteStartup(marker, listOf(exit(ProcessExitRecorder.REASON_CRASH_NATIVE, ortStack)))
            assertTrue(marker.exists())
            assertTrue(OnnxSessionFactory.currentPolicy().disableKleidiAi)
            // A later clean start keeps it: the phone hasn't changed.
            OnnxSessionFactory.noteStartup(marker, emptyList())
            assertTrue(OnnxSessionFactory.currentPolicy().disableKleidiAi)
        } finally {
            OnnxSessionFactory.noteStartup(File(dir, "absent"), emptyList())
            dir.deleteRecursively()
        }
    }

    private fun exit(reason: Int, trace: String) = ProcessExitSnapshot(
        timestampEpochMs = 1_800_000_000_000L,
        reasonCode = reason,
        status = 0,
        pid = 4000,
        processName = "com.novacut.editor",
        importance = 100,
        pssKb = 0,
        rssKb = 0,
        traceExcerpt = trace,
    )

    @Test
    fun whisperAndInpaintingUseTheSharedSessionFactory() {
        val root = locateRepoRoot()
        val whisper = File(
            root,
            "app/src/main/java/com/novacut/editor/engine/whisper/WhisperEngine.kt",
        ).readText()
        val inpainting = File(
            root,
            "app/src/main/java/com/novacut/editor/engine/InpaintingEngine.kt",
        ).readText()

        assertTrue(whisper.contains("OnnxSessionFactory.createSession"))
        assertTrue(inpainting.contains("OnnxSessionFactory.createSession"))
        assertFalse(inpainting.contains("OrtSession.SessionOptions"))
    }

    private fun locateRepoRoot(): File {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        repeat(6) {
            val current = requireNotNull(directory) { "Could not locate repository root" }
            if (File(current, ".git").exists()) return current
            directory = current.parentFile
        }
        error("Could not locate repository root")
    }
}
