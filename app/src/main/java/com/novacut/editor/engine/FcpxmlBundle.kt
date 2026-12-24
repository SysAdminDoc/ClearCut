package com.novacut.editor.engine

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.zip.ZipFile

/**
 * Reads a Final Cut Pro `.fcpxmld` bundle: a folder holding `Info.fcpxml` plus data
 * files such as tracking or Cinematic data. On Android it arrives as a picked folder,
 * or as the zip a Mac makes when the bundle is sent somewhere. Both are untrusted, so
 * the listing is checked against entry, size, depth, path and link limits before the
 * one file ClearCut needs is read, and nothing else is ever extracted.
 */
internal object FcpxmlBundle {
    const val INFO_FILE = "Info.fcpxml"
    const val MAX_ENTRIES = 1_000
    const val MAX_DEPTH = 8
    const val MAX_EXPANDED_BYTES = 512L * 1024L * 1024L
    const val MAX_ARCHIVE_BYTES = 512L * 1024L * 1024L
    const val MAX_XML_BYTES = 25_000_000L
    private const val MAX_PATH_CHARS = 1_024
    private const val MAX_CENTRAL_DIRECTORY_BYTES = 16L * 1024L * 1024L

    /** One file or folder in the bundle, by its path from the top of the archive or folder. */
    data class Entry(
        val path: String,
        val sizeBytes: Long,
        val isDirectory: Boolean = false,
        val isSymlink: Boolean = false,
    )

    sealed interface Result {
        /**
         * [root] is where the bundle starts ("" or "Name.fcpxmld/"), [files] are every file
         * path in it, and [entryUri] opens one of them in place. A zip answers null for every
         * path, since nothing past Info.fcpxml is extracted.
         */
        data class Loaded(
            val xml: String,
            val root: String,
            val files: Set<String>,
            val entryUri: (String) -> android.net.Uri? = { null },
        ) : Result
        data class Refused(val reason: String) : Result
    }

    /** Why a listing isn't safe to read, or null when it's within every limit. */
    fun checkListing(entries: List<Entry>): String? {
        if (entries.size > MAX_ENTRIES) return "it holds more than $MAX_ENTRIES files and folders"
        var expanded = 0L
        for (entry in entries) {
            if (entry.isSymlink) return "it contains a link (${entry.path.take(80)}), which ClearCut doesn't follow"
            pathIssue(entry.path)?.let { return it }
            if (entry.sizeBytes < 0L) return "an entry reports a negative size"
            expanded += entry.sizeBytes
            if (expanded > MAX_EXPANDED_BYTES) {
                return "it expands past ${MAX_EXPANDED_BYTES / (1024L * 1024L)} MB"
            }
        }
        return null
    }

    private fun pathIssue(path: String): String? {
        if (path.isEmpty() || path.length > MAX_PATH_CHARS || path.any { it.code == 0 } || '\\' in path) {
            return "an entry has a name ClearCut can't trust"
        }
        if (path.startsWith("/") || (path.length >= 2 && path[1] == ':')) return "an entry has an absolute path"
        val segments = path.trimEnd('/').split('/')
        if (segments.any { it == ".." }) return "an entry points outside the bundle"
        if (segments.size > MAX_DEPTH) return "an entry is nested more than $MAX_DEPTH folders deep"
        return null
    }

    /** Where the bundle starts: Info.fcpxml at the top, or inside one `.fcpxmld` folder. */
    fun findRoot(files: Collection<String>): String? {
        val candidates = files.filter { path ->
            path == INFO_FILE || (
                path.endsWith("/$INFO_FILE") &&
                    path.count { it == '/' } == 1 &&
                    path.substringBefore('/').endsWith(".fcpxmld", ignoreCase = true)
                )
        }
        return candidates.singleOrNull()?.removeSuffix(INFO_FILE)
    }

    /**
     * The bundle path a src names, or null when it isn't a file inside the bundle. A src
     * with a scheme or an absolute path (the Mac locations Final Cut writes for media) is
     * never local, and a relative one may not climb above the bundle's top.
     */
    fun resolveLocal(src: String, root: String, files: Set<String>): String? {
        val trimmed = src.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("/") || ':' in trimmed.substringBefore('/')) return null
        val decoded = percentDecode(trimmed) ?: return null
        val segments = ArrayDeque<String>()
        for (segment in decoded.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (segments.isEmpty()) return null else segments.removeLast()
                else -> segments.addLast(segment)
            }
        }
        if (segments.isEmpty()) return null
        return (root + segments.joinToString("/")).takeIf { it in files }
    }

    /** Check a zip of a bundle and read its Info.fcpxml, extracting nothing else. */
    fun readArchive(file: File): Result {
        if (file.length() > MAX_ARCHIVE_BYTES) {
            return Result.Refused("the archive is larger than ${MAX_ARCHIVE_BYTES / (1024L * 1024L)} MB")
        }
        val entries = try {
            readCentralDirectory(file)
        } catch (_: IOException) {
            return Result.Refused("it isn't a zip archive ClearCut can read")
        }
        checkListing(entries)?.let { return Result.Refused(it) }
        val files = entries.filterNot { it.isDirectory }.map { it.path }.toSet()
        val root = findRoot(files) ?: return Result.Refused("it has no $INFO_FILE at the top of the bundle")
        val xml: String? = try {
            ZipFile(file).use { zip ->
                val entry = zip.getEntry(root + INFO_FILE)
                    ?: return Result.Refused("its $INFO_FILE can't be read")
                zip.getInputStream(entry).use { readUtf8(it, MAX_XML_BYTES) }
            }
        } catch (_: IOException) {
            return Result.Refused("its $INFO_FILE can't be read")
        }
        if (xml == null) return Result.Refused("its $INFO_FILE is larger than ${MAX_XML_BYTES / 1_000_000L} MB")
        return Result.Loaded(xml = xml, root = root, files = files)
    }

    /** Copy [input] to [output]; false once more than [maxBytes] would have been written. */
    fun copyBounded(input: InputStream, output: java.io.OutputStream, maxBytes: Long): Boolean {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) return true
            total += read
            if (total > maxBytes) return false
            output.write(buffer, 0, read)
        }
    }

    /** Text of [input], or null once it passes [maxBytes]. */
    fun readUtf8(input: InputStream, maxBytes: Long): String? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) return null
            output.write(buffer, 0, read)
        }
        return output.toString(Charsets.UTF_8.name())
    }

    /**
     * The archive's own index. java.util.zip hides the Unix mode a zip records per entry,
     * so this reads it directly to see links. Zip64 archives are refused; a bundle never
     * needs one.
     */
    private fun readCentralDirectory(file: File): List<Entry> {
        RandomAccessFile(file, "r").use { archive ->
            val length = archive.length()
            if (length < END_RECORD_SIZE) throw IOException("too short for a zip")
            val tailSize = minOf(length, END_RECORD_SIZE + 65_535L).toInt()
            val tail = ByteArray(tailSize)
            archive.seek(length - tailSize)
            archive.readFully(tail)
            val end = (tailSize - END_RECORD_SIZE.toInt() downTo 0).firstOrNull { le32(tail, it) == END_SIGNATURE }
                ?: throw IOException("no end of central directory")
            val count = le16(tail, end + 10)
            val directorySize = le32(tail, end + 12).toLong() and 0xFFFFFFFFL
            val directoryOffset = le32(tail, end + 16).toLong() and 0xFFFFFFFFL
            if (count == 0xFFFF || directorySize == 0xFFFFFFFFL || directoryOffset == 0xFFFFFFFFL) {
                throw IOException("zip64 archives aren't read")
            }
            if (directorySize > MAX_CENTRAL_DIRECTORY_BYTES || directoryOffset + directorySize > length) {
                throw IOException("central directory out of range")
            }
            val directory = ByteArray(directorySize.toInt())
            archive.seek(directoryOffset)
            archive.readFully(directory)
            val entries = ArrayList<Entry>()
            var position = 0
            // One past the limit is enough for checkListing to refuse the archive.
            repeat(minOf(count, MAX_ENTRIES + 1)) {
                if (position + CENTRAL_HEADER_SIZE > directory.size || le32(directory, position) != CENTRAL_SIGNATURE) {
                    throw IOException("bad central directory header")
                }
                val madeBy = le16(directory, position + 4)
                val expandedSize = le32(directory, position + 24).toLong() and 0xFFFFFFFFL
                val nameLength = le16(directory, position + 28)
                val extraLength = le16(directory, position + 30)
                val commentLength = le16(directory, position + 32)
                val externalAttributes = le32(directory, position + 38)
                val nameStart = position + CENTRAL_HEADER_SIZE
                if (nameStart + nameLength > directory.size) throw IOException("entry name out of range")
                val name = String(directory, nameStart, nameLength, Charsets.UTF_8)
                val unixMode = if ((madeBy ushr 8) == UNIX_HOST) (externalAttributes ushr 16) and 0xFFFF else 0
                entries += Entry(
                    path = name,
                    sizeBytes = expandedSize,
                    isDirectory = name.endsWith("/"),
                    isSymlink = (unixMode and 0xF000) == 0xA000,
                )
                position = nameStart + nameLength + extraLength + commentLength
            }
            return entries
        }
    }

    private fun percentDecode(value: String): String? {
        if ('%' !in value) return value
        val bytes = ByteArrayOutputStream()
        var index = 0
        while (index < value.length) {
            val char = value[index]
            if (char == '%') {
                if (index + 2 >= value.length) return null
                val byte = value.substring(index + 1, index + 3).toIntOrNull(16) ?: return null
                bytes.write(byte)
                index += 3
            } else {
                bytes.write(char.toString().toByteArray(Charsets.UTF_8))
                index++
            }
        }
        return bytes.toString(Charsets.UTF_8.name())
    }

    private fun le16(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)

    private fun le32(bytes: ByteArray, at: Int): Int =
        le16(bytes, at) or (le16(bytes, at + 2) shl 16)

    private const val END_SIGNATURE = 0x06054b50
    private const val CENTRAL_SIGNATURE = 0x02014b50
    private const val END_RECORD_SIZE = 22L
    private const val CENTRAL_HEADER_SIZE = 46
    private const val UNIX_HOST = 3
}
