package com.novacut.editor.engine

import android.media.MediaExtractor
import android.media.MediaFormat
import com.novacut.editor.engine.AppLog
import java.io.File
import java.io.RandomAccessFile

enum class ExportContainer {
    MP4,
    WEBM,
    WAV,
    OGG,
    UNKNOWN,
}

data class ExportVerificationResult(
    val valid: Boolean,
    val reason: String? = null,
    val hasVideo: Boolean = false,
    val hasAudio: Boolean = false,
    val durationMs: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val trackCount: Int = 0,
    val videoMimeType: String? = null,
    val audioMimeType: String? = null,
    val frameRate: Float = 0f,
    val container: ExportContainer = ExportContainer.UNKNOWN,
    val fastStart: Boolean = false,
    /** True when the artifact has readable media tracks and a positive duration. */
    val playable: Boolean = false,
    /** True when the container can begin progressive delivery without a remux. */
    val streamSafe: Boolean = false,
)

enum class ExportDeliveryStatus {
    INVALID,
    PLAYABLE,
    STREAM_SAFE,
}

val ExportVerificationResult.deliveryStatus: ExportDeliveryStatus
    get() = when {
        !playable -> ExportDeliveryStatus.INVALID
        streamSafe -> ExportDeliveryStatus.STREAM_SAFE
        else -> ExportDeliveryStatus.PLAYABLE
    }

class ExportVerificationException(
    val verification: ExportVerificationResult,
) : IllegalStateException(verification.reason ?: "Export output contract rejected the artifact")

/**
 * Why the file's own length fails: no audio or video track named a duration at all,
 * or the ones that did all said zero. Null once a track reports a positive length.
 */
internal fun missingDurationReason(anyTrackReportedDuration: Boolean, durationMs: Long): String? = when {
    !anyTrackReportedDuration -> "Output reports no duration"
    durationMs <= 0L -> "Output has zero duration"
    else -> null
}

/** Return a failure only when an encoded artifact is materially shorter than requested. */
internal fun outputDurationFailureReason(
    expectedDurationMs: Long,
    actualDurationMs: Long,
    durationToleranceMs: Long,
): String? {
    if (expectedDurationMs <= 0L) return null
    val tolerance = durationToleranceMs.coerceAtLeast(0L)
    val minimumDurationMs = if (tolerance >= expectedDurationMs) {
        1L
    } else {
        expectedDurationMs - tolerance
    }
    return if (actualDurationMs < minimumDurationMs) {
        "Output is shorter than expected (${actualDurationMs}ms vs ${expectedDurationMs}ms)"
    } else {
        null
    }
}

object ExportOutputVerifier {

    private const val TAG = "ExportOutputVerifier"
    private const val FRAME_RATE_TOLERANCE = 0.5f

    fun verify(
        outputFile: File,
        expectVideo: Boolean = true,
        expectAudio: Boolean = false,
        expectedDurationMs: Long = 0L,
        durationToleranceMs: Long = 2000L,
        expectedVideoMimeType: String? = null,
        expectedAudioMimeType: String? = null,
        expectedVideoWidth: Int? = null,
        expectedVideoHeight: Int? = null,
        expectedFrameRate: Float? = null,
        expectedContainer: ExportContainer? = null,
        requireFastStart: Boolean = false,
    ): ExportVerificationResult {
        if (!outputFile.exists()) {
            return ExportVerificationResult(false, reason = "Output file does not exist")
        }
        if (outputFile.length() <= 0L) {
            return ExportVerificationResult(false, reason = "Output file is empty")
        }

        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(outputFile.absolutePath)
            val trackCount = extractor.trackCount
            if (trackCount <= 0) {
                return ExportVerificationResult(
                    false,
                    reason = "Output file has no media tracks",
                    trackCount = 0
                )
            }

            var hasVideo = false
            var hasAudio = false
            var maxDurationUs = 0L
            var durationReported = false
            var width = 0
            var height = 0
            var videoMimeType: String? = null
            var audioMimeType: String? = null
            var frameRate = 0f

            for (i in 0 until trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                when {
                    mime.startsWith("video/") -> {
                        hasVideo = true
                        videoMimeType = mime
                        // Media3 encodes portrait output as landscape plus a 90 degree
                        // rotation flag, so the stored sides are swapped for 9:16 exports.
                        val (displayWidth, displayHeight) = displayDimensions(
                            storedWidth = format.getIntSafe(MediaFormat.KEY_WIDTH),
                            storedHeight = format.getIntSafe(MediaFormat.KEY_HEIGHT),
                            rotationDegrees = format.getIntSafe(MediaFormat.KEY_ROTATION),
                        )
                        width = displayWidth
                        height = displayHeight
                        frameRate = format.getFloatSafe(MediaFormat.KEY_FRAME_RATE)
                        if (format.containsKey(MediaFormat.KEY_DURATION)) {
                            durationReported = true
                            val dur = format.getLongSafe(MediaFormat.KEY_DURATION)
                            if (dur > maxDurationUs) maxDurationUs = dur
                        }
                    }
                    mime.startsWith("audio/") -> {
                        hasAudio = true
                        audioMimeType = mime
                        if (format.containsKey(MediaFormat.KEY_DURATION)) {
                            durationReported = true
                            val dur = format.getLongSafe(MediaFormat.KEY_DURATION)
                            if (dur > maxDurationUs) maxDurationUs = dur
                        }
                    }
                }
            }

            val durationMs = maxDurationUs / 1000L
            val container = detectExportContainer(outputFile)
            val fastStart = container == ExportContainer.MP4 && hasFastStartMp4Layout(outputFile)
            val streamSafe = when (container) {
                ExportContainer.MP4 -> fastStart
                // A WAV header and Ogg's first pages both come before the audio.
                ExportContainer.WEBM, ExportContainer.WAV, ExportContainer.OGG -> true
                ExportContainer.UNKNOWN -> false
            }

            if (expectVideo && !hasVideo) {
                return ExportVerificationResult(
                    false,
                    reason = "Expected video track but output has none",
                    hasVideo = false, hasAudio = hasAudio,
                    durationMs = durationMs, width = width, height = height,
                    trackCount = trackCount
                )
            }

            // An audio-only export that still carries a video track is a broken
            // artifact (the timeline's picture leaked into an "audio only" file).
            // Checked before the missing-audio guard so a mislabelled video is
            // reported as the video leak it is. Fail closed so the caller deletes
            // it instead of publishing a video mislabelled as audio.
            if (!expectVideo && hasVideo) {
                return ExportVerificationResult(
                    false,
                    reason = "Audio-only export unexpectedly contains a video track",
                    hasVideo = true, hasAudio = hasAudio,
                    durationMs = durationMs, width = width, height = height,
                    trackCount = trackCount
                )
            }

            if (expectAudio && !hasAudio) {
                return ExportVerificationResult(
                    false,
                    reason = "Expected audio track but output has none",
                    hasVideo = hasVideo, hasAudio = false,
                    durationMs = durationMs, width = width, height = height,
                    trackCount = trackCount
                )
            }

            missingDurationReason(durationReported, durationMs)?.let { reason ->
                return ExportVerificationResult(
                    false,
                    reason = reason,
                    hasVideo = hasVideo, hasAudio = hasAudio,
                    durationMs = 0L, width = width, height = height,
                    trackCount = trackCount,
                    videoMimeType = videoMimeType,
                    audioMimeType = audioMimeType,
                    frameRate = frameRate,
                    container = container,
                    fastStart = fastStart,
                )
            }

            outputDurationFailureReason(
                expectedDurationMs = expectedDurationMs,
                actualDurationMs = durationMs,
                durationToleranceMs = durationToleranceMs,
            )?.let { reason ->
                return ExportVerificationResult(
                    false,
                    reason = reason,
                    hasVideo = hasVideo,
                    hasAudio = hasAudio,
                    durationMs = durationMs,
                    width = width,
                    height = height,
                    trackCount = trackCount,
                    videoMimeType = videoMimeType,
                    audioMimeType = audioMimeType,
                    frameRate = frameRate,
                    container = container,
                    fastStart = fastStart,
                    playable = true,
                    streamSafe = streamSafe,
                )
            }

            val contractMismatch = when {
                expectedVideoMimeType != null && videoMimeType != expectedVideoMimeType ->
                    "Video codec mismatch (requested $expectedVideoMimeType, actual ${videoMimeType ?: "none"})"
                expectedAudioMimeType != null && (expectAudio || hasAudio) && audioMimeType != expectedAudioMimeType ->
                    "Audio codec mismatch (requested $expectedAudioMimeType, actual ${audioMimeType ?: "none"})"
                expectedVideoWidth != null && width != expectedVideoWidth ->
                    "Video width mismatch (requested $expectedVideoWidth, actual $width)"
                expectedVideoHeight != null && height != expectedVideoHeight ->
                    "Video height mismatch (requested $expectedVideoHeight, actual $height)"
                expectedFrameRate != null && frameRate > 0f && kotlin.math.abs(frameRate - expectedFrameRate) > FRAME_RATE_TOLERANCE ->
                    "Video frame-rate mismatch (requested ${expectedFrameRate}fps, actual ${frameRate}fps)"
                expectedFrameRate != null && frameRate <= 0f ->
                    "Video frame rate is missing from the output"
                expectedContainer != null && container != expectedContainer ->
                    "Container mismatch (requested $expectedContainer, actual $container)"
                else -> streamSafeContractFailure(container, fastStart, requireFastStart)
            }
            if (contractMismatch != null) {
                return ExportVerificationResult(
                    false,
                    reason = contractMismatch,
                    hasVideo = hasVideo,
                    hasAudio = hasAudio,
                    durationMs = durationMs,
                    width = width,
                    height = height,
                    trackCount = trackCount,
                    videoMimeType = videoMimeType,
                    audioMimeType = audioMimeType,
                    frameRate = frameRate,
                    container = container,
                    fastStart = fastStart,
                    playable = true,
                    streamSafe = streamSafe,
                )
            }

            if (expectedDurationMs > 0L && durationToleranceMs > 0L) {
                val drift = kotlin.math.abs(durationMs - expectedDurationMs)
                if (drift > durationToleranceMs && drift > expectedDurationMs / 2) {
                    AppLog.w(TAG, "Duration drift: expected ${expectedDurationMs}ms, got ${durationMs}ms (drift ${drift}ms)")
                }
            }

            return ExportVerificationResult(
                valid = true,
                hasVideo = hasVideo,
                hasAudio = hasAudio,
                durationMs = durationMs,
                width = width,
                height = height,
                trackCount = trackCount,
                videoMimeType = videoMimeType,
                audioMimeType = audioMimeType,
                frameRate = frameRate,
                container = container,
                fastStart = fastStart,
                playable = true,
                streamSafe = streamSafe,
            )
        } catch (e: Exception) {
            AppLog.e(TAG, "Verification failed for ${outputFile.redacted()}", e)
            return ExportVerificationResult(
                false,
                reason = "Cannot read output: ${e.javaClass.simpleName}: ${e.message}"
            )
        } finally {
            runCatching { extractor.release() }
        }
    }

    /**
     * The color the file's first video track is tagged with. Untagged video plays as SDR.
     * Null when the file has no video track or can't be read.
     */
    fun observedColor(outputFile: File): DeliveredColor? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(outputFile.absolutePath)
            (0 until extractor.trackCount)
                .map(extractor::getTrackFormat)
                .firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                ?.let { format ->
                    when (format.getIntSafe(MediaFormat.KEY_COLOR_TRANSFER)) {
                        MediaFormat.COLOR_TRANSFER_HLG -> DeliveredColor.HLG
                        MediaFormat.COLOR_TRANSFER_ST2084 -> DeliveredColor.PQ
                        else -> DeliveredColor.SDR
                    }
                }
        } catch (e: Exception) {
            AppLog.w(TAG, "Could not read the output color of ${outputFile.redacted()}", e)
            null
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun MediaFormat.getIntSafe(key: String): Int {
        return try { getInteger(key) } catch (_: Exception) { 0 }
    }

    private fun MediaFormat.getFloatSafe(key: String): Float {
        return try { getFloat(key) } catch (_: Exception) {
            getIntSafe(key).toFloat()
        }
    }

    private fun MediaFormat.getLongSafe(key: String): Long {
        return try { getLong(key) } catch (_: Exception) { 0L }
    }
}

/** Width and height as a player shows them: a quarter-turn rotation flag swaps the stored sides. */
internal fun displayDimensions(storedWidth: Int, storedHeight: Int, rotationDegrees: Int): Pair<Int, Int> =
    if (Math.floorMod(rotationDegrees, 180) == 90) storedHeight to storedWidth else storedWidth to storedHeight

internal fun streamSafeContractFailure(
    container: ExportContainer,
    fastStart: Boolean,
    requireFastStart: Boolean,
): String? = if (
    requireFastStart && container == ExportContainer.MP4 && !fastStart
) {
    "Output is playable but not stream-safe: MP4 metadata is after media data"
} else {
    null
}

internal fun expectedContainerForExtension(extension: String): ExportContainer = when {
    extension.equals("mp4", ignoreCase = true) || extension.equals("m4a", ignoreCase = true) ->
        ExportContainer.MP4
    extension.equals("webm", ignoreCase = true) -> ExportContainer.WEBM
    extension.equals("wav", ignoreCase = true) -> ExportContainer.WAV
    extension.equals("ogg", ignoreCase = true) || extension.equals("opus", ignoreCase = true) ->
        ExportContainer.OGG
    else -> ExportContainer.UNKNOWN
}

internal fun detectExportContainer(file: File): ExportContainer {
    return runCatching {
        RandomAccessFile(file, "r").use { randomAccessFile ->
            val header = ByteArray(minOf(randomAccessFile.length(), 12L).toInt())
            randomAccessFile.readFully(header)
            when {
                header.hasBytesAt(0, WEBM_MAGIC) -> return@use ExportContainer.WEBM
                header.hasBytesAt(0, RIFF_MAGIC) && header.hasBytesAt(8, WAVE_MAGIC) -> return@use ExportContainer.WAV
                header.hasBytesAt(0, OGG_MAGIC) -> return@use ExportContainer.OGG
            }
            val layout = readMp4Layout(randomAccessFile)
            if (layout.hasMp4Atoms) ExportContainer.MP4 else ExportContainer.UNKNOWN
        }
    }.getOrDefault(ExportContainer.UNKNOWN)
}

internal fun hasFastStartMp4Layout(file: File): Boolean {
    return runCatching {
        RandomAccessFile(file, "r").use { randomAccessFile ->
            val layout = readMp4Layout(randomAccessFile)
            layout.moovOffset >= 0L && layout.mdatOffset >= 0L && layout.moovOffset < layout.mdatOffset
        }
    }.getOrDefault(false)
}

private data class Mp4Layout(
    val hasMp4Atoms: Boolean,
    val moovOffset: Long,
    val mdatOffset: Long,
)

private fun readMp4Layout(file: RandomAccessFile): Mp4Layout {
    val fileLength = file.length()
    var offset = 0L
    var hasMp4Atoms = false
    var moovOffset = -1L
    var mdatOffset = -1L
    var atomCount = 0

    while (offset + 8L <= fileLength && atomCount++ < MAX_TOP_LEVEL_ATOMS) {
        file.seek(offset)
        val declaredSize = file.readInt().toLong() and 0xffffffffL
        val typeBytes = ByteArray(4)
        file.readFully(typeBytes)
        val type = String(typeBytes, Charsets.US_ASCII)
        val headerSize: Long
        val atomSize: Long
        if (declaredSize == 1L) {
            if (offset + 16L > fileLength) break
            atomSize = file.readLong()
            headerSize = 16L
        } else {
            atomSize = if (declaredSize == 0L) fileLength - offset else declaredSize
            headerSize = 8L
        }
        if (atomSize < headerSize || atomSize > fileLength - offset) break

        when (type) {
            "ftyp", "styp", "moov", "mdat", "free", "wide" -> hasMp4Atoms = true
        }
        if (type == "moov" && moovOffset < 0L) moovOffset = offset
        if (type == "mdat" && mdatOffset < 0L) mdatOffset = offset
        offset += atomSize
    }

    return Mp4Layout(hasMp4Atoms, moovOffset, mdatOffset)
}

private val WEBM_MAGIC = byteArrayOf(0x1a, 0x45.toByte(), 0xdf.toByte(), 0xa3.toByte())
private val RIFF_MAGIC = "RIFF".toByteArray(Charsets.US_ASCII)
private val WAVE_MAGIC = "WAVE".toByteArray(Charsets.US_ASCII)
private val OGG_MAGIC = "OggS".toByteArray(Charsets.US_ASCII)

private fun ByteArray.hasBytesAt(offset: Int, expected: ByteArray): Boolean =
    size >= offset + expected.size && expected.indices.all { this[offset + it] == expected[it] }
private const val MAX_TOP_LEVEL_ATOMS = 1024
