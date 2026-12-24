package com.novacut.editor.engine

import java.io.File

/**
 * The CPU features the kernel lists on the "Features" lines of /proc/cpuinfo. These
 * come from the same hardware capability bits native libraries (ONNX Runtime's MLAS
 * among them) check, so they say which instructions those libraries will try.
 */
object ArmCpuFeatures {

    /** Every feature named on any "Features" line, lower-cased. */
    fun parse(cpuinfo: String): Set<String> =
        cpuinfo.lineSequence()
            .filter { it.substringBefore(':').trim().equals("Features", ignoreCase = true) }
            .flatMap { line -> line.substringAfter(':').split(' ', '\t').asSequence() }
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .toSet()

    /** Empty when /proc/cpuinfo can't be read (or on a non-Arm build host). */
    val current: Set<String> by lazy {
        runCatching { parse(File("/proc/cpuinfo").readText()) }.getOrDefault(emptySet())
    }

    /**
     * SME without SME2 (Snapdragon 8 Gen 5 and 8 Elite Gen 5, for example). ONNX
     * Runtime's KleidiAI kernels have run SME2 instructions on these chips whenever
     * they report SME, which kills the process with SIGILL.
     */
    fun hasSmeWithoutSme2(features: Set<String>): Boolean =
        "sme" in features && "sme2" !in features
}
