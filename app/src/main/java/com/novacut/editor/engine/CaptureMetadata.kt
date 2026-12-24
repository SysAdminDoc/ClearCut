package com.novacut.editor.engine

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import org.json.JSONObject
import java.nio.charset.StandardCharsets

/**
 * Camera-side facts about a source file that help group and review footage: start
 * timecode, reel, camera, scene, take, when it was shot and how many audio channels
 * it carries. Every field is optional, bounded and normalized. Location is never part
 * of this model, so GPS tags in a file's XMP or container never reach the project.
 */
data class CaptureMetadata(
    val startTimecode: String? = null,
    val reel: String? = null,
    val camera: String? = null,
    val scene: String? = null,
    val take: String? = null,
    val creationTimeEpochMs: Long? = null,
    val audioChannelCount: Int? = null,
) {
    val isEmpty: Boolean
        get() = startTimecode == null && reel == null && camera == null && scene == null &&
            take == null && creationTimeEpochMs == null && audioChannelCount == null

    /** Text the media bin search matches against. */
    fun searchText(): String = listOfNotNull(startTimecode, reel, camera, scene, take).joinToString(" ")
}

/** Raw strings as a file reports them, before any bound or validation. */
internal data class RawCaptureFields(
    val startTimecode: String? = null,
    val reel: String? = null,
    val camera: String? = null,
    val scene: String? = null,
    val take: String? = null,
    val creationTime: String? = null,
    val audioChannelCount: Int? = null,
)

internal data class NormalizedCapture(
    val metadata: CaptureMetadata,
    /** One line per field that was present but ignored, naming the field and why. */
    val diagnostics: List<String>,
)

internal object CaptureMetadataNormalizer {
    const val MAX_TEXT_CHARS = 64
    const val MAX_AUDIO_CHANNELS = 32

    /** Footage stamped before 1990 is a camera with an unset clock, not real capture time. */
    private const val EARLIEST_CAPTURE_EPOCH_MS = 631_152_000_000L
    private const val CLOCK_SKEW_ALLOWANCE_MS = 24L * 60L * 60L * 1000L
    private val TIMECODE = Regex("^(\\d{2}):(\\d{2}):(\\d{2})([:;.])(\\d{2,3})$")

    fun normalize(raw: RawCaptureFields, nowEpochMs: Long = System.currentTimeMillis()): NormalizedCapture {
        val diagnostics = mutableListOf<String>()
        val timecode = raw.startTimecode?.trim()?.takeIf { it.isNotEmpty() }?.let { value ->
            normalizeTimecode(value) ?: null.also { diagnostics += "timecode: not HH:MM:SS:FF" }
        }
        val created = raw.creationTime?.trim()?.takeIf { it.isNotEmpty() }?.let { value ->
            val parsed = parseSourceCreationTime(value)
            when {
                parsed == null -> null.also { diagnostics += "creationTime: unreadable date" }
                parsed < EARLIEST_CAPTURE_EPOCH_MS || parsed > nowEpochMs + CLOCK_SKEW_ALLOWANCE_MS ->
                    null.also { diagnostics += "creationTime: outside the plausible range" }
                else -> parsed
            }
        }
        val channels = raw.audioChannelCount?.let { count ->
            count.takeIf { it in 1..MAX_AUDIO_CHANNELS }
                ?: null.also { diagnostics += "audioChannels: $count is out of range" }
        }
        return NormalizedCapture(
            metadata = CaptureMetadata(
                startTimecode = timecode,
                reel = boundedText(raw.reel),
                camera = boundedText(raw.camera),
                scene = boundedText(raw.scene),
                take = boundedText(raw.take),
                creationTimeEpochMs = created,
                audioChannelCount = channels,
            ),
            diagnostics = diagnostics,
        )
    }

    internal fun normalizeTimecode(value: String): String? {
        val match = TIMECODE.matchEntire(value) ?: return null
        val (h, m, s, separator, f) = match.destructured
        if (h.toInt() > 23 || m.toInt() > 59 || s.toInt() > 59 || f.toInt() > 119) return null
        val frameSeparator = if (separator == ";") ";" else ":"
        return "$h:$m:$s$frameSeparator${f.padStart(2, '0')}"
    }

    private fun boundedText(value: String?): String? = value
        ?.filterNot { it.isISOControl() }
        ?.replace(Regex("\\s+"), " ")
        ?.trim()
        ?.take(MAX_TEXT_CHARS)
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
}

private const val MAX_XMP_CHARS = 512 * 1024
private const val MAX_XMP_VALUE_CHARS = 256

/**
 * Reads the capture fields Adobe's dynamic-media XMP schema defines (start timecode,
 * tape/reel name, scene, take, camera) plus TIFF make and model. GPS and every other
 * location property are deliberately never looked up.
 */
internal fun parseXmpCaptureFields(xmp: String): RawCaptureFields {
    val text = if (xmp.length > MAX_XMP_CHARS) xmp.substring(0, MAX_XMP_CHARS) else xmp
    val timecodeStart = text.indexOf("xmpDM:startTimeCode")
    val timecode = if (timecodeStart >= 0) {
        xmpValue(text.substring(timecodeStart, minOf(text.length, timecodeStart + 600)), "xmpDM:timeValue")
    } else {
        null
    }
    val make = xmpValue(text, "tiff:Make")
    val model = xmpValue(text, "tiff:Model")
    val camera = when {
        make != null && model != null && model.startsWith(make, ignoreCase = true) -> model
        make != null && model != null -> "$make $model"
        else -> model ?: make ?: xmpValue(text, "xmpDM:cameraModel") ?: xmpValue(text, "xmpDM:cameraLabel")
    }
    return RawCaptureFields(
        startTimecode = timecode,
        reel = xmpValue(text, "xmpDM:tapeName") ?: xmpValue(text, "xmpDM:reelName"),
        camera = camera,
        scene = xmpValue(text, "xmpDM:scene"),
        take = xmpValue(text, "xmpDM:takeNumber") ?: xmpValue(text, "xmpDM:shotName"),
        creationTime = xmpValue(text, "xmp:CreateDate") ?: xmpValue(text, "photoshop:DateCreated"),
    )
}

private fun xmpValue(xmp: String, name: String): String? {
    val patterns = listOf(
        Regex("$name\\s*=\\s*\"([^\"]{0,$MAX_XMP_VALUE_CHARS})\""),
        Regex("$name\\s*=\\s*'([^']{0,$MAX_XMP_VALUE_CHARS})'"),
        Regex("<$name(?:\\s[^>]*)?>\\s*([^<]{0,$MAX_XMP_VALUE_CHARS})</$name>"),
    )
    return patterns.firstNotNullOfOrNull { it.find(xmp)?.groupValues?.get(1) }
        ?.let(::decodeXmlEntities)
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
}

private fun decodeXmlEntities(value: String): String = value
    .replace("&lt;", "<")
    .replace("&gt;", ">")
    .replace("&quot;", "\"")
    .replace("&apos;", "'")
    .replace("&amp;", "&")

internal fun CaptureMetadata.toJson(): JSONObject = JSONObject().apply {
    startTimecode?.let { put("timecode", it) }
    reel?.let { put("reel", it) }
    camera?.let { put("camera", it) }
    scene?.let { put("scene", it) }
    take?.let { put("take", it) }
    creationTimeEpochMs?.let { put("createdAtEpochMs", it) }
    audioChannelCount?.let { put("audioChannels", it) }
}

/**
 * Reads capture metadata saved by [toJson]. Stored values pass through the normalizer
 * again, so a hand-edited or damaged document can't widen the bounds. Returns null when
 * nothing usable is left.
 */
internal fun captureMetadataFromJson(json: JSONObject?): CaptureMetadata? {
    if (json == null) return null
    fun text(key: String): String? = json.optString(key, "").takeIf { it.isNotEmpty() }
    val created = json.optLong("createdAtEpochMs", -1L).takeIf { it > 0L }
    val normalized = CaptureMetadataNormalizer.normalize(
        RawCaptureFields(
            startTimecode = text("timecode"),
            reel = text("reel"),
            camera = text("camera"),
            scene = text("scene"),
            take = text("take"),
            creationTime = created?.let { java.time.Instant.ofEpochMilli(it).toString() },
            audioChannelCount = json.optInt("audioChannels", 0).takeIf { it != 0 },
        )
    ).metadata
    return normalized.takeUnless { it.isEmpty }
}

/**
 * Probes [uri] for capture metadata using an already opened [retriever] for the date and
 * XMP, and a short-lived extractor for the audio channel count.
 */
internal fun readCaptureMetadata(
    context: Context,
    uri: Uri,
    retriever: MediaMetadataRetriever,
): NormalizedCapture {
    val xmpFields = readXmp(context, uri, retriever)?.let(::parseXmpCaptureFields) ?: RawCaptureFields()
    val raw = xmpFields.copy(
        creationTime = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)
            ?: xmpFields.creationTime,
        audioChannelCount = readAudioChannelCount(context, uri),
    )
    return CaptureMetadataNormalizer.normalize(raw)
}

private fun readXmp(context: Context, uri: Uri, retriever: MediaMetadataRetriever): String? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
    val offset = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_XMP_OFFSET)?.toLongOrNull()
    val length = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_XMP_LENGTH)?.toIntOrNull()
    if (offset == null || length == null || offset < 0L || length !in 1..MAX_XMP_CHARS) return null
    return runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            var skipped = 0L
            while (skipped < offset) {
                val step = input.skip(offset - skipped)
                if (step <= 0L) return@use null
                skipped += step
            }
            val bytes = ByteArray(length)
            var read = 0
            while (read < length) {
                val count = input.read(bytes, read, length - read)
                if (count < 0) break
                read += count
            }
            String(bytes, 0, read, StandardCharsets.UTF_8)
        }
    }.getOrNull()
}

private fun readAudioChannelCount(context: Context, uri: Uri): Int? {
    val extractor = MediaExtractor()
    return try {
        extractor.setDataSource(context, uri, emptyMap())
        (0 until extractor.trackCount)
            .map { extractor.getTrackFormat(it) }
            .firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            ?.takeIf { it.containsKey(MediaFormat.KEY_CHANNEL_COUNT) }
            ?.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
    } catch (_: Exception) {
        null
    } finally {
        runCatching { extractor.release() }
    }
}
