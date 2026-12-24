package com.novacut.editor.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Native capability probe for a supported APK ABI. The test is intentionally
 * green when the provider is absent: the production contract is XNNPACK when
 * loadable and an explicit CPU fallback otherwise. The result is logged so a
 * device run records which side of that contract the ABI exercised.
 */
@RunWith(AndroidJUnit4::class)
class OnnxSessionFactoryInstrumentationTest {

    @Test
    fun xnnpackRegistrationProbeIsSafeAndReportsCapability() {
        val result = OnnxSessionFactory.probeXnnpack()
        Log.i(
            "OnnxSessionFactoryTest",
            "XNNPACK available=${result.available} failure=${result.failureClass}",
        )
        assertTrue(
            "A failed XNNPACK probe must explain the fallback failure class.",
            result.available || !result.failureClass.isNullOrBlank(),
        )
    }

    /**
     * Issue #55's safe path (CPU only, KleidiAI off) has to load and run a real model:
     * ONNX Runtime must accept the config key and still compute the right answer.
     */
    @Test
    fun theSafePathAndTheNormalPathBothRunAMatMul() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val model = File(instrumentation.targetContext.cacheDir, "matmul-64.onnx")
        instrumentation.context.assets.open("matmul-64.onnx").use { input ->
            model.outputStream().use { input.copyTo(it) }
        }
        val environment = OrtEnvironment.getEnvironment()
        val safe = OnnxSessionFactory.RuntimePolicy(tryXnnpack = false, disableKleidiAi = true, reason = "test")
        val normal = OnnxSessionFactory.RuntimePolicy(tryXnnpack = true, disableKleidiAi = false, reason = null)
        for (policy in listOf(safe, normal)) {
            OnnxSessionFactory.createSession(environment, model.absolutePath, policy = policy).use { handle ->
                if (!policy.tryXnnpack) {
                    assertEquals(OnnxSessionFactory.ExecutionProvider.CPU, handle.provider)
                }
                val ones = Array(64) { FloatArray(64) { 1f } }
                OnnxTensor.createTensor(environment, ones).use { input ->
                    handle.session.run(mapOf("x" to input)).use { result ->
                        @Suppress("UNCHECKED_CAST")
                        val output = result[0].value as Array<FloatArray>
                        assertEquals(64, output.size)
                        output.forEach { row -> row.forEach { assertEquals(0.5f, it, 1e-6f) } }
                    }
                }
                Log.i("OnnxSessionFactoryTest", "MatMul ran on ${handle.provider} (KleidiAI off=${policy.disableKleidiAi})")
            }
        }
        assertTrue(model.delete())
    }
}
