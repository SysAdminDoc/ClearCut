package com.novacut.editor.engine

import android.content.Context
import android.media.MediaCodecList
import android.os.Build
import androidx.media3.transformer.ExportException
import com.novacut.editor.model.VideoCodec
import dagger.hilt.android.qualifiers.ApplicationContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

private const val INCIDENT_DIR = "diagnostics/export-incidents"
private const val MAX_INCIDENT_FILES = 10
private const val MAX_INCIDENT_BYTES = 128L * 1024L
private const val MAX_PROGRESS_SAMPLES = 40

data class ExportIncidentBundle(
    val id: String = UUID.randomUUID().toString(),
    val appVersion: String,
    val deviceModel: String,
    val androidSdk: Int,
    val projectId: String,
    val projectName: String,
    val failedPhase: String,
    val errorClass: String,
    val errorMessage: String,
    val encoderPath: String,
    val codecLabel: String,
    val resolutionLabel: String,
    val frameRate: Int,
    val exportAudioOnly: Boolean,
    val hdrRequested: Boolean,
    val streamCopyAttempted: Boolean,
    val timelineDurationMs: Long,
    val elapsedMs: Long,
    val progressSamples: List<Float>,
    val mediaWarningCount: Int,
    val mediaBlockingCount: Int,
    val mediaHealthSummary: String?,
    val timestampEpochMs: Long,
    /**
     * Stable redacted id of the clip the failure was attributed to, when a stage
     * knew which one it was. Lets a user say "it is always this clip" without
     * ever naming the file.
     */
    val subjectAssetId: String? = null,
    /** What the user can actually do about it. Never blank. */
    val remediation: String = ExportRemediation.UNKNOWN,
) {
    /**
     * The report a user can copy out of the app. Names the stage, the codec,
     * the device, the asset (redacted), and the next step — the five things a
     * failure report is useless without.
     *
     * Raw encoder text is opt-in because codec errors can quote filenames,
     * captions, or paths that generic redaction cannot recognize.
     */
    fun toCopyableReport(includeRawErrorText: Boolean = false): String = buildString {
        appendLine("ClearCut export failure report")
        appendLine("incident: ${id.take(8)}")
        appendLine("app: $appVersion (Android SDK $androidSdk)")
        appendLine("device: $deviceModel")
        appendLine("stage: $failedPhase")
        val reportError = if (includeRawErrorText && errorMessage.isNotBlank()) {
            errorMessage
        } else {
            "[redacted; enable raw error text in Settings]"
        }
        appendLine("error: $errorClass — $reportError")
        appendLine("codec: $codecLabel via $encoderPath")
        appendLine("output: $resolutionLabel @ ${frameRate}fps" + if (hdrRequested) " (HDR requested)" else "")
        appendLine("audio-only: $exportAudioOnly, stream-copy attempted: $streamCopyAttempted")
        appendLine("timeline: ${timelineDurationMs}ms, failed after ${elapsedMs}ms")
        appendLine("media: $mediaWarningCount warning(s), $mediaBlockingCount blocker(s)")
        if (subjectAssetId != null) appendLine("clip: $subjectAssetId")
        appendLine("what to try: $remediation")
    }
}

/**
 * Failure-stage guidance. An error class alone tells a user nothing they can act
 * on; every stage the export can fail in maps to a concrete next step.
 */
object ExportRemediation {
    const val UNKNOWN = "Retry the export. If it fails again, share this report."

    fun forPhase(
        failedPhase: String,
        hdrRequested: Boolean,
        streamCopyAttempted: Boolean,
        codecLabel: String = "",
        stillImageCount: Int = 0,
    ): String = when {
        failedPhase.equals("reverse-render", ignoreCase = true) ->
            "Shorten the reversed clip or turn reverse off for it, then export again."
        failedPhase.equals("storage", ignoreCase = true) ->
            "Free up device storage, or export at a lower resolution, then try again."
        failedPhase.equals("subtitle-burn", ignoreCase = true) ->
            "Export without burned-in subtitles to confirm, then re-add them one caption track at a time."
        failedPhase.equals("audio-encoder", ignoreCase = true) ->
            "Try a different audio codec in Export settings; AAC is supported on every device."
        failedPhase.equals("encoder", ignoreCase = true) && hdrRequested ->
            "Turn off HDR metadata in Export settings — this device's encoder rejected the HDR profile."
        failedPhase.equals("encoder", ignoreCase = true) && streamCopyAttempted ->
            "Turn off fast stream-copy in Export settings so the timeline is fully re-encoded."
        failedPhase.equals("encoder", ignoreCase = true) &&
            codecLabel.equals(VideoCodec.H264.label, ignoreCase = true) ->
            "Try a lower resolution; this device's encoder rejected the current settings."
        failedPhase.equals("encoder", ignoreCase = true) ->
            "Try a lower resolution or the H.264 codec; this device's encoder rejected the current settings."
        failedPhase.equals("setup", ignoreCase = true) && stillImageCount > 0 ->
            "The export stopped before encoding began, while preparing the timeline's photos. " +
                "Export a short range without photos to find the one it stops on, replace that photo, then export again."
        failedPhase.equals("setup", ignoreCase = true) ->
            "The export stopped before encoding began. Export a shorter range to find the clip it stops on, " +
                "replace or remove that clip, then export again."
        failedPhase.equals("source", ignoreCase = true) ->
            "Open Media Manager and relink any missing clips, then export again."
        failedPhase.equals("decoder", ignoreCase = true) ->
            "A clip couldn't be decoded on this device. Replace or remove the clip named in this report, then export again."
        failedPhase.equals("audio-processing", ignoreCase = true) ->
            "A clip's sound couldn't be mixed. Mute the clip named in this report, then export again."
        failedPhase.equals("video-effects", ignoreCase = true) ->
            "Turn off the effects on the clip named in this report, then export again."
        failedPhase.equals("muxer", ignoreCase = true) ->
            "Free up device storage and export again. If it repeats, share this report."
        failedPhase.equals("output-check", ignoreCase = true) ->
            "The finished file didn't match the export settings. Export again, and share this report if it repeats."
        failedPhase.equals("graphics", ignoreCase = true) ->
            "This device's graphics can't render photos. Remove the photos from the timeline, " +
                "or export the project on a newer phone."
        else -> UNKNOWN
    }
}

/**
 * The error's name as a report shows it. Media3's ExportException carries the useful
 * part in its error code; other names stay readable in release builds because
 * proguard-rules.pro keeps Throwable class names.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun exportErrorName(error: Throwable?): String = when (error) {
    null -> "Unknown"
    is ExportException -> "ExportException ${error.errorCodeName}"
    else -> error.javaClass.simpleName.ifBlank { error.javaClass.name }
}

/**
 * The export stage a failure belongs to, so the report and its advice point at the right place.
 *
 * A plain exception carries no stage of its own, so [cause] (what the engine recorded when it
 * stopped) decides. A failure with no stage, raised before any progress ([encodedAnything]
 * false), happened while the export was being set up: blaming the encoder there sent people
 * after a lower resolution when a photo never got as far as the encoder (#54).
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun exportFailurePhase(
    error: Throwable,
    cause: VideoEngine.ExportFailureCause? = null,
    encodedAnything: Boolean = true,
): String {
    val beforeEncoding = if (encodedAnything) "encoder" else "setup"
    // Media3 files a GL context failure under frame processing, which would send the user
    // to turn off effects the clip doesn't have.
    if (cause == VideoEngine.ExportFailureCause.GRAPHICS_UNSUPPORTED) return "graphics"
    return when (error) {
        is ExportStageException -> error.stage
        is ExportVerificationException -> "output-check"
        is ExportStorageException -> "storage"
        is UnsupportedAudioExportException -> "audio-encoder"
        is ExportException -> when (error.errorCode) {
            in 2000..2999 -> "source"
            in 3000..3999 -> "decoder"
            in 4000..4999 -> "encoder"
            in 5000..5999 -> "video-effects"
            in 6000..6999 -> "audio-processing"
            in 7000..7999 -> "muxer"
            else -> beforeEncoding
        }
        else -> when (cause) {
            VideoEngine.ExportFailureCause.SETUP_FAILED -> "setup"
            VideoEngine.ExportFailureCause.STORAGE -> "storage"
            VideoEngine.ExportFailureCause.EMPTY_OUTPUT -> "muxer"
            VideoEngine.ExportFailureCause.VERIFICATION_FAILED -> "output-check"
            VideoEngine.ExportFailureCause.AUDIO_ENCODE_FAILED -> "audio-encoder"
            VideoEngine.ExportFailureCause.SUBTITLE_BURN_IN_FAILED -> "subtitle-burn"
            VideoEngine.ExportFailureCause.GPU_EFFECT_DEGRADED -> "video-effects"
            VideoEngine.ExportFailureCause.ENCODER_FAILED,
            VideoEngine.ExportFailureCause.STALLED -> "encoder"
            else -> beforeEncoding
        }
    }
}

@Singleton
class ExportIncidentStore internal constructor(private val incidentDir: File) {

    @Inject
    constructor(@ApplicationContext context: Context) : this(File(context.filesDir, INCIDENT_DIR))

    fun save(bundle: ExportIncidentBundle): File {
        incidentDir.mkdirs()
        val file = File(incidentDir, "incident-${bundle.id.take(8)}.json")
        writeUtf8TextAtomically(file, toJson(bundle).toString(2))
        pruneOldIncidents()
        return file
    }

    fun readAll(): List<ExportIncidentBundle> {
        if (!incidentDir.isDirectory) return emptyList()
        return incidentDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?.sortedByDescending { it.lastModified() }
            ?.take(MAX_INCIDENT_FILES)
            ?.mapNotNull { file ->
                if (file.length() > MAX_INCIDENT_BYTES) return@mapNotNull null
                runCatching { fromJson(JSONObject(file.readText(Charsets.UTF_8))) }.getOrNull()
            }
            ?: emptyList()
    }

    /**
     * @param includeRawErrorText when true, the shared bundle carries each incident's
     * raw encoder error string. It is withheld by default because a codec error can
     * quote a filename, a caption, or a path, and generic redaction cannot recognise
     * arbitrary user text -- but with only `errorClass` a triager often cannot tell two
     * different failures apart, so the user can consent to include it.
     */
    fun buildDiagnosticJson(includeRawErrorText: Boolean = false): String? {
        val incidents = readAll()
        if (incidents.isEmpty()) return null
        val projectPseudonyms = linkedMapOf<String, String>()
        val array = JSONArray()
        for (incident in incidents) {
            val projectKey = incident.projectId.takeIf { it.isNotBlank() }
                ?: "incident:${incident.id}"
            val pseudonym = projectPseudonyms.getOrPut(projectKey) {
                "project-${projectPseudonyms.size + 1}"
            }
            array.put(toDiagnosticJson(incident, pseudonym, includeRawErrorText))
        }
        return array.toString(2)
    }

    fun clear() {
        if (!incidentDir.isDirectory) return
        incidentDir.listFiles()?.forEach { runCatching { it.delete() } }
    }

    private fun pruneOldIncidents() {
        val files = incidentDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        files.drop(MAX_INCIDENT_FILES).forEach { runCatching { it.delete() } }
    }

    companion object {
        const val BUNDLE_ENTRY = "export-incidents.json"

        fun forContext(context: Context): ExportIncidentStore {
            return ExportIncidentStore(File(context.filesDir, INCIDENT_DIR))
        }

        fun toJson(bundle: ExportIncidentBundle): JSONObject = JSONObject().apply {
            put("id", bundle.id)
            put("appVersion", bundle.appVersion)
            put("deviceModel", bundle.deviceModel)
            put("androidSdk", bundle.androidSdk)
            put("projectId", bundle.projectId)
            put("projectName", bundle.projectName)
            put("failedPhase", bundle.failedPhase)
            put("errorClass", bundle.errorClass)
            put("errorMessage", bundle.errorMessage)
            put("encoderPath", bundle.encoderPath)
            put("codecLabel", bundle.codecLabel)
            put("resolutionLabel", bundle.resolutionLabel)
            put("frameRate", bundle.frameRate)
            put("exportAudioOnly", bundle.exportAudioOnly)
            put("hdrRequested", bundle.hdrRequested)
            put("streamCopyAttempted", bundle.streamCopyAttempted)
            put("timelineDurationMs", bundle.timelineDurationMs)
            put("elapsedMs", bundle.elapsedMs)
            put("progressSamples", JSONArray().apply {
                bundle.progressSamples.forEach { put(it.toDouble()) }
            })
            put("mediaWarningCount", bundle.mediaWarningCount)
            put("mediaBlockingCount", bundle.mediaBlockingCount)
            put("mediaHealthSummary", bundle.mediaHealthSummary ?: JSONObject.NULL)
            put("timestampEpochMs", bundle.timestampEpochMs)
            put("subjectAssetId", bundle.subjectAssetId ?: JSONObject.NULL)
            put("remediation", bundle.remediation)
        }

        /**
         * Whitelist-only representation for a user-shared diagnostic ZIP.
         *
         * Private incident files retain project context and free-form failure
         * details for local retry/history. The shared form deliberately omits
         * project identity, error text, and media-health prose because generic
         * redaction cannot recognize arbitrary filenames, captions, or names.
         */
        internal fun toDiagnosticJson(
            bundle: ExportIncidentBundle,
            projectPseudonym: String,
            includeRawErrorText: Boolean = false,
        ): JSONObject = JSONObject().apply {
            put("schema", "com.clearcut.export-incident.shared.v1")
            put("id", bundle.id)
            put("appVersion", bundle.appVersion)
            put("deviceModel", bundle.deviceModel)
            put("androidSdk", bundle.androidSdk)
            put("projectPseudonym", projectPseudonym)
            put("failedPhase", bundle.failedPhase)
            put("errorClass", bundle.errorClass)
            // Only present with explicit consent; see buildDiagnosticJson.
            if (includeRawErrorText && bundle.errorMessage.isNotBlank()) {
                put("errorMessage", bundle.errorMessage)
            }
            put("encoderPath", bundle.encoderPath)
            put("codecLabel", bundle.codecLabel)
            put("resolutionLabel", bundle.resolutionLabel)
            put("frameRate", bundle.frameRate)
            put("exportAudioOnly", bundle.exportAudioOnly)
            put("hdrRequested", bundle.hdrRequested)
            put("streamCopyAttempted", bundle.streamCopyAttempted)
            put("timelineDurationMs", bundle.timelineDurationMs)
            put("elapsedMs", bundle.elapsedMs)
            put("progressSamples", JSONArray().apply {
                bundle.progressSamples.forEach { put(it.toDouble()) }
            })
            put("mediaWarningCount", bundle.mediaWarningCount)
            put("mediaBlockingCount", bundle.mediaBlockingCount)
            put("timestampEpochMs", bundle.timestampEpochMs)
            // Already a digest, never a path — safe to share.
            put("subjectAssetId", bundle.subjectAssetId ?: JSONObject.NULL)
            put("remediation", bundle.remediation)
        }

        fun fromJson(json: JSONObject): ExportIncidentBundle? {
            val id = json.optString("id").takeIf { it.isNotBlank() } ?: return null
            val progressArray = json.optJSONArray("progressSamples")
            val samples = if (progressArray != null) {
                (0 until progressArray.length()).map { progressArray.optDouble(it, 0.0).toFloat() }
            } else emptyList()
            return ExportIncidentBundle(
                id = id,
                appVersion = json.optString("appVersion", "unknown"),
                deviceModel = json.optString("deviceModel", "unknown"),
                androidSdk = json.optInt("androidSdk", 0),
                projectId = json.optString("projectId", ""),
                projectName = json.optString("projectName", "Untitled"),
                failedPhase = json.optString("failedPhase", "unknown"),
                errorClass = json.optString("errorClass", "unknown"),
                errorMessage = json.optString("errorMessage", ""),
                encoderPath = json.optString("encoderPath", "unknown"),
                codecLabel = json.optString("codecLabel", "unknown"),
                resolutionLabel = json.optString("resolutionLabel", "unknown"),
                frameRate = json.optInt("frameRate", 0),
                exportAudioOnly = json.optBoolean("exportAudioOnly", false),
                hdrRequested = json.optBoolean("hdrRequested", false),
                streamCopyAttempted = json.optBoolean("streamCopyAttempted", false),
                timelineDurationMs = json.optLong("timelineDurationMs", 0L),
                elapsedMs = json.optLong("elapsedMs", 0L),
                progressSamples = samples,
                mediaWarningCount = json.optInt("mediaWarningCount", 0),
                mediaBlockingCount = json.optInt("mediaBlockingCount", 0),
                mediaHealthSummary = if (json.isNull("mediaHealthSummary")) null
                    else json.optString("mediaHealthSummary").takeIf { it.isNotBlank() },
                timestampEpochMs = json.optLong("timestampEpochMs", 0L),
                subjectAssetId = if (json.isNull("subjectAssetId")) null
                    else json.optString("subjectAssetId").takeIf { it.isNotBlank() },
                remediation = json.optString("remediation")
                    .takeIf { it.isNotBlank() } ?: ExportRemediation.UNKNOWN,
            )
        }
    }
}

object ExportIncidentBuilder {

    fun build(
        appVersion: String,
        projectId: String,
        projectName: String,
        failedPhase: String,
        error: Throwable?,
        errorMessage: String?,
        codecLabel: String,
        resolutionLabel: String,
        frameRate: Int,
        exportAudioOnly: Boolean,
        hdrRequested: Boolean,
        streamCopyAttempted: Boolean,
        timelineDurationMs: Long,
        startedAtMs: Long,
        finishedAtMs: Long = System.currentTimeMillis(),
        progressSamples: List<Float> = emptyList(),
        mediaWarningCount: Int = 0,
        mediaBlockingCount: Int = 0,
        mediaHealthSummary: String? = null,
        subjectAssetId: String? = null,
        stillImageCount: Int = 0,
    ): ExportIncidentBundle {
        val encoderPath = detectEncoderPath(codecLabel)
        val errorClassName = exportErrorName(error)
        val safeMessage = DiagnosticExportEngine.redactSensitive(
            errorMessage ?: error?.message ?: "No error details"
        )
        val boundedSamples = if (progressSamples.size > MAX_PROGRESS_SAMPLES) {
            val step = progressSamples.size.toFloat() / MAX_PROGRESS_SAMPLES
            (0 until MAX_PROGRESS_SAMPLES).map { i ->
                progressSamples[(i * step).toInt().coerceAtMost(progressSamples.lastIndex)]
            }
        } else {
            progressSamples.toList()
        }

        return ExportIncidentBundle(
            appVersion = appVersion,
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}",
            androidSdk = Build.VERSION.SDK_INT,
            projectId = projectId,
            projectName = projectName,
            failedPhase = failedPhase,
            errorClass = errorClassName,
            errorMessage = safeMessage,
            encoderPath = encoderPath,
            codecLabel = codecLabel,
            resolutionLabel = resolutionLabel,
            frameRate = frameRate,
            exportAudioOnly = exportAudioOnly,
            hdrRequested = hdrRequested,
            streamCopyAttempted = streamCopyAttempted,
            timelineDurationMs = timelineDurationMs.coerceAtLeast(0L),
            elapsedMs = (finishedAtMs - startedAtMs).coerceAtLeast(0L),
            progressSamples = boundedSamples,
            mediaWarningCount = mediaWarningCount.coerceAtLeast(0),
            mediaBlockingCount = mediaBlockingCount.coerceAtLeast(0),
            mediaHealthSummary = mediaHealthSummary?.takeIf { it.isNotBlank() },
            timestampEpochMs = finishedAtMs,
            subjectAssetId = subjectAssetId?.takeIf { it.isNotBlank() },
            remediation = ExportRemediation.forPhase(
                failedPhase, hdrRequested, streamCopyAttempted, codecLabel, stillImageCount,
            ),
        )
    }

    private fun detectEncoderPath(codecLabel: String): String {
        val mimeType = when {
            codecLabel.contains("H.265", ignoreCase = true) ||
                codecLabel.contains("HEVC", ignoreCase = true) -> "video/hevc"
            codecLabel.contains("AV1", ignoreCase = true) -> "video/av01"
            codecLabel.contains("VP9", ignoreCase = true) -> "video/x-vnd.on2.vp9"
            else -> "video/avc"
        }
        return try {
            val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { it.isEncoder }
                .filter { info ->
                    info.supportedTypes.any { it.equals(mimeType, ignoreCase = true) }
                }
            if (codecs.isEmpty()) return "none"
            val hwEncoder = codecs.firstOrNull { !it.name.startsWith("c2.android.") }
            val swEncoder = codecs.firstOrNull { it.name.startsWith("c2.android.") }
            when {
                hwEncoder != null -> "hardware: ${hwEncoder.name}"
                swEncoder != null -> "software: ${swEncoder.name}"
                else -> codecs.first().name
            }
        } catch (_: Exception) {
            "unknown"
        }
    }
}
