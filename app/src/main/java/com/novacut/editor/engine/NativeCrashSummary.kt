package com.novacut.editor.engine

import java.io.InputStream

/**
 * Turns the tombstone Android hands back for a native crash (ApplicationExitInfo's
 * trace on Android 12 and later, a protobuf per AOSP's debuggerd tombstone.proto)
 * into a few lines a person can read: the signal, the crashing thread and its top
 * frames. Without it a native crash report says only CRASH_NATIVE.
 *
 * Library paths are cut to their file names, so app install paths stay out of reports.
 */
object NativeCrashSummary {

    /** Header line every summary starts with; other code keys off it. */
    const val SIGNAL_PREFIX = "signal: "
    internal const val MAX_FRAMES = 8
    internal const val MAX_TOMBSTONE_BYTES = 4 * 1024 * 1024

    // tombstone.proto field numbers.
    private const val TOMBSTONE_TID = 6
    private const val TOMBSTONE_SIGNAL = 10
    private const val TOMBSTONE_ABORT_MESSAGE = 14
    private const val TOMBSTONE_THREADS = 16
    private const val SIGNAL_NAME = 2
    private const val SIGNAL_CODE_NAME = 4
    private const val SIGNAL_HAS_FAULT_ADDRESS = 8
    private const val SIGNAL_FAULT_ADDRESS = 9
    private const val MAP_KEY = 1
    private const val MAP_VALUE = 2
    private const val THREAD_ID = 1
    private const val THREAD_NAME = 2
    private const val THREAD_BACKTRACE = 4
    private const val FRAME_REL_PC = 1
    private const val FRAME_FUNCTION_NAME = 4
    private const val FRAME_FUNCTION_OFFSET = 5
    private const val FRAME_FILE_NAME = 6

    fun read(input: InputStream): String? {
        val bytes = readBytesWithLimit(input, MAX_TOMBSTONE_BYTES)
        return fromTombstone(bytes)
    }

    /** Null when [bytes] holds no signal or no frames, so a text trace can be kept instead. */
    fun fromTombstone(bytes: ByteArray): String? {
        var tid = -1L
        var signal: Signal? = null
        var abortMessage: String? = null
        val threads = ArrayList<Pair<Long, Proto>>()
        // A tombstone cut short by the read limit still yields what came before the cut;
        // threads (16) are written before the large memory maps (17) and logs (18).
        runCatching {
            val reader = Proto(bytes, 0, bytes.size)
            while (reader.hasMore()) {
                val tag = reader.tag()
                when (tag.field) {
                    TOMBSTONE_TID -> if (tag.wire == WIRE_VARINT) tid = reader.varint() else reader.skip(tag.wire)
                    TOMBSTONE_SIGNAL -> if (tag.wire == WIRE_LEN) signal = readSignal(reader.message()) else reader.skip(tag.wire)
                    TOMBSTONE_ABORT_MESSAGE -> if (tag.wire == WIRE_LEN) abortMessage = reader.string() else reader.skip(tag.wire)
                    TOMBSTONE_THREADS -> if (tag.wire == WIRE_LEN) readThreadEntry(reader.message())?.let(threads::add) else reader.skip(tag.wire)
                    else -> reader.skip(tag.wire)
                }
            }
        }
        val crashing = threads.firstOrNull { it.first == tid }?.second ?: threads.firstOrNull()?.second
        val thread = crashing?.let { runCatching { readThread(it) }.getOrNull() }
        if (signal == null && thread?.frames.isNullOrEmpty()) return null
        return buildString {
            val sig = signal
            append(SIGNAL_PREFIX)
            append(sig?.name?.ifBlank { null } ?: "unknown")
            sig?.codeName?.ifBlank { null }?.let { append(" (").append(it).append(')') }
            if (sig?.faultAddress != null) append(", fault addr 0x").append(java.lang.Long.toHexString(sig.faultAddress))
            abortMessage?.trim()?.ifBlank { null }?.let { append('\n').append("abort: ").append(it.lineSequence().first().take(160)) }
            thread?.name?.ifBlank { null }?.let { append('\n').append("thread: ").append(it) }
            thread?.frames?.take(MAX_FRAMES)?.forEachIndexed { index, frame ->
                append('\n').append('#').append(index.toString().padStart(2, '0')).append(' ').append(frame)
            }
        }
    }

    /** "SIGILL in libonnxruntime.so", from a summary this object wrote; null for anything else. */
    fun headline(summary: String?): String? {
        if (summary == null || !summary.startsWith(SIGNAL_PREFIX)) return null
        val signalName = summary.removePrefix(SIGNAL_PREFIX).substringBefore(' ').substringBefore(',').trim()
        val topLibrary = summary.lineSequence()
            .firstOrNull { it.startsWith("#00 ") }
            ?.removePrefix("#00 ")
            ?.substringBefore(' ')
        return if (topLibrary.isNullOrBlank()) signalName else "$signalName in $topLibrary"
    }

    /** True when any reported frame of [summary] ran inside [library]. */
    fun framesMention(summary: String?, library: String): Boolean =
        summary != null && summary.startsWith(SIGNAL_PREFIX) &&
            summary.lineSequence().any { it.startsWith("#") && it.contains(library) }

    private class Signal(val name: String?, val codeName: String?, val faultAddress: Long?)
    private class CrashThread(val name: String?, val frames: List<String>)

    private fun readSignal(reader: Proto): Signal {
        var name: String? = null
        var codeName: String? = null
        var hasFault = false
        var fault = 0L
        while (reader.hasMore()) {
            val tag = reader.tag()
            when {
                tag.field == SIGNAL_NAME && tag.wire == WIRE_LEN -> name = reader.string()
                tag.field == SIGNAL_CODE_NAME && tag.wire == WIRE_LEN -> codeName = reader.string()
                tag.field == SIGNAL_HAS_FAULT_ADDRESS && tag.wire == WIRE_VARINT -> hasFault = reader.varint() != 0L
                tag.field == SIGNAL_FAULT_ADDRESS && tag.wire == WIRE_VARINT -> fault = reader.varint()
                else -> reader.skip(tag.wire)
            }
        }
        return Signal(name, codeName, fault.takeIf { hasFault })
    }

    private fun readThreadEntry(entry: Proto): Pair<Long, Proto>? {
        var key = -1L
        var value: Proto? = null
        while (entry.hasMore()) {
            val tag = entry.tag()
            when {
                tag.field == MAP_KEY && tag.wire == WIRE_VARINT -> key = entry.varint()
                tag.field == MAP_VALUE && tag.wire == WIRE_LEN -> value = entry.message()
                else -> entry.skip(tag.wire)
            }
        }
        return value?.let { key to it }
    }

    private fun readThread(reader: Proto): CrashThread {
        var name: String? = null
        val frames = ArrayList<String>()
        while (reader.hasMore()) {
            val tag = reader.tag()
            when {
                tag.field == THREAD_ID && tag.wire == WIRE_VARINT -> reader.varint()
                tag.field == THREAD_NAME && tag.wire == WIRE_LEN -> name = reader.string()
                tag.field == THREAD_BACKTRACE && tag.wire == WIRE_LEN && frames.size < MAX_FRAMES ->
                    frames += readFrame(reader.message())
                else -> reader.skip(tag.wire)
            }
        }
        return CrashThread(name, frames)
    }

    private fun readFrame(reader: Proto): String {
        var relPc = 0L
        var function: String? = null
        var offset = 0L
        var file: String? = null
        while (reader.hasMore()) {
            val tag = reader.tag()
            when {
                tag.field == FRAME_REL_PC && tag.wire == WIRE_VARINT -> relPc = reader.varint()
                tag.field == FRAME_FUNCTION_NAME && tag.wire == WIRE_LEN -> function = reader.string()
                tag.field == FRAME_FUNCTION_OFFSET && tag.wire == WIRE_VARINT -> offset = reader.varint()
                tag.field == FRAME_FILE_NAME && tag.wire == WIRE_LEN -> file = reader.string()
                else -> reader.skip(tag.wire)
            }
        }
        val library = file?.let(::libraryName)?.ifBlank { null } ?: "<unknown>"
        val symbol = function?.ifBlank { null }?.let { " ($it+$offset)" }.orEmpty()
        return "$library$symbol rel_pc 0x${java.lang.Long.toHexString(relPc)}"
    }

    /** "/data/app/~~x/base.apk!libfoo.so" and "/system/lib64/libc.so" become their library names. */
    internal fun libraryName(path: String): String =
        path.substringAfterLast('/').substringAfterLast('!')

    private const val WIRE_VARINT = 0
    private const val WIRE_I64 = 1
    private const val WIRE_LEN = 2
    private const val WIRE_I32 = 5

    private class Tag(val field: Int, val wire: Int)

    /** A minimal protobuf reader over [buf] from [start] to [end]. Throws on malformed input. */
    private class Proto(private val buf: ByteArray, start: Int, private val end: Int) {
        private var pos = start

        fun hasMore(): Boolean = pos < end

        fun tag(): Tag {
            val raw = varint()
            return Tag(field = (raw ushr 3).toInt(), wire = (raw and 0x7).toInt())
        }

        fun varint(): Long {
            var shift = 0
            var result = 0L
            while (true) {
                require(pos < end) { "truncated varint" }
                val b = buf[pos++].toInt()
                result = result or ((b and 0x7f).toLong() shl shift)
                if (b and 0x80 == 0) return result
                shift += 7
                require(shift < 64) { "varint too long" }
            }
        }

        fun message(): Proto {
            val length = varint()
            require(length >= 0 && length <= end - pos) { "truncated message" }
            val child = Proto(buf, pos, pos + length.toInt())
            pos += length.toInt()
            return child
        }

        fun string(): String {
            val length = varint()
            require(length >= 0 && length <= end - pos) { "truncated string" }
            val text = String(buf, pos, length.toInt(), Charsets.UTF_8)
            pos += length.toInt()
            return text
        }

        fun skip(wire: Int) {
            when (wire) {
                WIRE_VARINT -> varint()
                WIRE_I64 -> advance(8)
                WIRE_LEN -> {
                    val length = varint()
                    require(length >= 0) { "negative length" }
                    advance(length)
                }
                WIRE_I32 -> advance(4)
                else -> throw IllegalArgumentException("unsupported wire type $wire")
            }
        }

        private fun advance(count: Long) {
            require(count <= end - pos) { "truncated field" }
            pos += count.toInt()
        }
    }

    private fun readBytesWithLimit(input: InputStream, limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val chunk = ByteArray(16 * 1024)
        while (out.size() < limit) {
            val read = input.read(chunk, 0, minOf(chunk.size, limit - out.size()))
            if (read < 0) break
            out.write(chunk, 0, read)
        }
        return out.toByteArray()
    }
}
