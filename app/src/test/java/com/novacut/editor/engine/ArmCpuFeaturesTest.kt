package com.novacut.editor.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArmCpuFeaturesTest {

    // Shaped like an Android 16 kernel on a Snapdragon 8 Elite Gen 5: SME and its
    // sub-features, no sme2 (issue #55's nubia NX809J is one of these).
    private val smeOnly = """
        processor	: 0
        BogoMIPS	: 38.40
        Features	: fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp cpuid asimdrdm jscvt fcma lrcpc dcpop sha3 sm3 sm4 asimddp sha512 asimdfhm dit uscat ilrcpc flagm ssbs sb paca pacg dcpodp flagm2 frint i8mm bf16 bti ecv afp wfxt sme smei16i64 smef64f64 smeb16f32 smef16f32 smef32f32 smefa64
        CPU implementer	: 0x51
        CPU part	: 0x002

        processor	: 1
        Features	: fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics sme smei16i64 smef64f64
    """.trimIndent()

    @Test
    fun smeWithoutSme2IsSpotted() {
        val features = ArmCpuFeatures.parse(smeOnly)
        assertTrue("sme" in features)
        assertTrue("i8mm" in features)
        assertFalse("sme2" in features)
        assertTrue(ArmCpuFeatures.hasSmeWithoutSme2(features))
    }

    @Test
    fun sme2AndPlainNeonPhonesKeepTheNormalPath() {
        val withSme2 = ArmCpuFeatures.parse("Features\t: fp asimd i8mm sme sme2 sme2p1 smef16f16\n")
        assertFalse(ArmCpuFeatures.hasSmeWithoutSme2(withSme2))
        // A Galaxy S22 lists no SME at all.
        val noSme = ArmCpuFeatures.parse("Features\t: fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics i8mm bf16\n")
        assertFalse(ArmCpuFeatures.hasSmeWithoutSme2(noSme))
    }

    @Test
    fun otherLinesAndOddSpacingDoNotLeakIn() {
        val features = ArmCpuFeatures.parse("Hardware\t: sme\nfeatures :  FP   ASIMD\t\tSME \n\n")
        assertEquals(setOf("fp", "asimd", "sme"), features)
        assertEquals(emptySet<String>(), ArmCpuFeatures.parse(""))
    }
}
