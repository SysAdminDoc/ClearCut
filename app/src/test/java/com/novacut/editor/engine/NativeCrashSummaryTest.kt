package com.novacut.editor.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/** Reads the tombstone protobuf Android keeps for a native crash (field numbers from AOSP tombstone.proto). */
class NativeCrashSummaryTest {

    private val installPath = "/data/app/~~Zx9q==/com.novacut.editor-Ab3c==/base.apk!libonnxruntime.so"

    private fun tombstone(crashingTid: Int = 4242, extraBeforeThreads: Boolean = true): ByteArray {
        val signal = message {
            varint(1, 4) // number
            string(2, "SIGILL")
            varint(3, 1)
            string(4, "ILL_ILLOPC")
            varint(8, 1) // has_fault_address
            varint(9, 0x7b1c2d3e40L)
        }
        val mainThread = message {
            varint(1, 4000)
            string(2, "main")
            bytes(4, frame(relPc = 0x1000, function = "__epoll_pwait", offset = 8, file = "/apex/com.android.runtime/lib64/bionic/libc.so"))
        }
        val workerThread = message {
            varint(1, crashingTid.toLong())
            string(2, "pool-3-thread-1")
            bytes(3, message { string(1, "x0"); varint(2, 1) }) // a register, skipped
            bytes(4, frame(relPc = 0x5a1b2c, function = "MlasSgemmOperation", offset = 412, file = installPath))
            bytes(4, frame(relPc = 0x4f0010, function = "", offset = 0, file = installPath))
            bytes(4, frame(relPc = 0x2210, function = "Java_ai_onnxruntime_OrtSession_run", offset = 96,
                file = "/data/app/~~Zx9q==/com.novacut.editor-Ab3c==/base.apk!libonnxruntime4j_jni.so"))
        }
        return message {
            varint(1, 3) // arch
            string(2, "nubia/NX809J/NX809J:16/BP2A/1:user/release-keys")
            varint(5, 4000)
            varint(6, 4242)
            if (extraBeforeThreads) fixed64(99, 0x1122334455667788L) // unknown field: skipped
            bytes(10, signal)
            bytes(16, message { varint(1, 4000); bytes(2, mainThread) })
            bytes(16, message { varint(1, crashingTid.toLong()); bytes(2, workerThread) })
            bytes(17, message { string(7, "/system/lib64/libc.so") }) // a memory mapping, skipped
        }
    }

    @Test
    fun theCrashingThreadsTopFramesAreReadWithoutInstallPaths() {
        val summary = NativeCrashSummary.fromTombstone(tombstone())!!

        assertEquals(
            "signal: SIGILL (ILL_ILLOPC), fault addr 0x7b1c2d3e40\n" +
                "thread: pool-3-thread-1\n" +
                "#00 libonnxruntime.so (MlasSgemmOperation+412) rel_pc 0x5a1b2c\n" +
                "#01 libonnxruntime.so rel_pc 0x4f0010\n" +
                "#02 libonnxruntime4j_jni.so (Java_ai_onnxruntime_OrtSession_run+96) rel_pc 0x2210",
            summary,
        )
        assertFalse(summary.contains("/data/app"))
        assertEquals("SIGILL in libonnxruntime.so", NativeCrashSummary.headline(summary))
        assertTrue(NativeCrashSummary.framesMention(summary, "libonnxruntime"))
    }

    @Test
    fun aTombstoneCutShortStillGivesWhatCameBeforeTheCut() {
        val full = tombstone()
        // Drop the tail: the memory mapping and part of nothing else.
        val cut = full.copyOf(full.size - 10)
        val summary = NativeCrashSummary.fromTombstone(cut)!!
        assertTrue(summary, summary.startsWith("signal: SIGILL"))
        assertTrue(summary, summary.contains("#00 libonnxruntime.so"))
    }

    @Test
    fun withoutAMatchingTidTheFirstThreadIsUsed() {
        val summary = NativeCrashSummary.fromTombstone(tombstone(crashingTid = 5555))!!
        assertTrue(summary, summary.contains("thread: main"))
        assertFalse(NativeCrashSummary.framesMention(summary, "libonnxruntime"))
    }

    @Test
    fun textOrEmptyInputIsNotATombstone() {
        assertNull(NativeCrashSummary.fromTombstone(ByteArray(0)))
        assertNull(NativeCrashSummary.fromTombstone("Build fingerprint: 'x'\nAbort message: 'y'".toByteArray()))
        assertNull(NativeCrashSummary.headline("java.lang.IllegalStateException"))
        assertFalse(NativeCrashSummary.framesMention("#00 libonnxruntime.so", "libonnxruntime"))
    }

    @Test
    fun libraryNamesDropDirectoriesAndApkPrefixes() {
        assertEquals("libonnxruntime.so", NativeCrashSummary.libraryName(installPath))
        assertEquals("libc.so", NativeCrashSummary.libraryName("/apex/com.android.runtime/lib64/bionic/libc.so"))
        assertEquals("libfoo.so", NativeCrashSummary.libraryName("libfoo.so"))
    }

    private fun frame(relPc: Long, function: String, offset: Long, file: String) = message {
        varint(1, relPc)
        varint(2, 0x7b00000000L + relPc) // pc
        varint(3, 0x7ff0001000L) // sp
        if (function.isNotEmpty()) string(4, function)
        varint(5, offset)
        string(6, file)
        string(8, "a1b2c3")
    }

    private class Writer {
        val out = ByteArrayOutputStream()

        fun rawVarint(value: Long) {
            var v = value
            while (true) {
                if (v and 0x7fL.inv() == 0L) {
                    out.write(v.toInt())
                    return
                }
                out.write(((v and 0x7f) or 0x80).toInt())
                v = v ushr 7
            }
        }

        fun varint(field: Int, value: Long) {
            rawVarint((field.toLong() shl 3) or 0)
            rawVarint(value)
        }

        fun fixed64(field: Int, value: Long) {
            rawVarint((field.toLong() shl 3) or 1)
            for (i in 0 until 8) out.write(((value ushr (8 * i)) and 0xff).toInt())
        }

        fun bytes(field: Int, value: ByteArray) {
            rawVarint((field.toLong() shl 3) or 2)
            rawVarint(value.size.toLong())
            out.write(value)
        }

        fun string(field: Int, value: String) = bytes(field, value.toByteArray(Charsets.UTF_8))
    }

    private fun message(build: Writer.() -> Unit): ByteArray = Writer().apply(build).out.toByteArray()
}
