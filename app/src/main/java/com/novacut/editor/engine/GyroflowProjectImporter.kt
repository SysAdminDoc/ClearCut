package com.novacut.editor.engine

import com.novacut.editor.model.StabilizationLensProfile
import com.novacut.editor.model.StabilizationMotionProfile
import com.novacut.editor.model.StabilizationProfile
import com.novacut.editor.model.StabilizationProfileSource
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Reads a Gyroflow project (`.gyroflow`, the JSON Gyroflow's `export_gyroflow_data` writes,
 * [StabilizationEngine.GYROFLOW_PROJECT_SOURCE_URL]) strictly as data and maps the settings ClearCut's
 * offline stabilizer can honor into an ordinary [StabilizationProfile].
 *
 * Nothing in the file is executed or decoded past JSON: the embedded motion blobs (base91 CBOR) are never
 * decompressed, media paths are dropped, keys that look like scripts are refused, and settings that would
 * change the picture in a way ClearCut can't reproduce are refused with a stable reason code instead of
 * being silently dropped. The caller re-validates the mapped profile through the normal ClearCut envelope.
 */
internal object GyroflowProjectImporter {
    const val FORMAT = StabilizationProfileSource.GYROFLOW
    const val TITLE = "Gyroflow data file"
    const val MAX_PROJECT_BYTES = 8_000_000L
    const val MAX_NESTING_DEPTH = 24
    const val MAX_JSON_ELEMENTS = 200_000
    const val MAX_SUPPORTED_VERSION = 4

    /** Gyroflow reads a project with no `version` as version 2 (`import_gyroflow_data`). */
    private const val IMPLIED_VERSION = 2
    private const val MAX_SYNC_POINTS = 5_000
    private const val MAX_SMOOTHING_PARAMS = 64
    private const val MAX_DISTORTION_COEFFS = 16
    private const val MAX_TEXT_FIELD = 256
    private const val MAX_NAME_LENGTH = 80

    /** The interval most devices analyze at (StabilizationPolicy.analysisIntervalMs). */
    private const val NOMINAL_ANALYSIS_INTERVAL_MS = 100.0
    private const val MAX_SMOOTHING_WINDOW = 31
    private const val MAX_CROP_SCALE = 1.3
    private const val EPSILON = 1e-6

    const val REASON_MAPPED = "GYROFLOW_MAPPED"
    const val REASON_TOO_LARGE = "GYROFLOW_TOO_LARGE"
    const val REASON_TOO_DEEP = "GYROFLOW_TOO_DEEP"
    const val REASON_TOO_COMPLEX = "GYROFLOW_TOO_COMPLEX"
    const val REASON_INVALID_JSON = "GYROFLOW_INVALID_JSON"
    const val REASON_INVALID_VERSION = "GYROFLOW_INVALID_VERSION"
    const val REASON_FUTURE_VERSION = "GYROFLOW_FUTURE_VERSION"
    const val REASON_SCRIPT_CONTENT = "GYROFLOW_SCRIPT_CONTENT"
    const val REASON_VALUE_OUT_OF_RANGE = "GYROFLOW_VALUE_OUT_OF_RANGE"
    const val REASON_UNSUPPORTED_PROJECTION = "GYROFLOW_UNSUPPORTED_PROJECTION"
    const val REASON_UNSUPPORTED_LENS = "GYROFLOW_UNSUPPORTED_LENS"
    const val REASON_UNSUPPORTED_SMOOTHING = "GYROFLOW_UNSUPPORTED_SMOOTHING"
    const val REASON_UNSUPPORTED_TRANSFORM = "GYROFLOW_UNSUPPORTED_TRANSFORM"

    /** Key fragments that only ever name code, matched anywhere in a key (`custom_qml` included). */
    private val scriptKeyFragments = setOf(
        "javascript", "qml", "executable", "entrypoint", "wasm", "bytecode", "shellcode", "sourcecode",
    )

    /**
     * Whole words that name code, matched against a key's words so Gyroflow's own `codec`,
     * `encoder_options` and `sample_index`, and camera metadata like `time_code`, stay data.
     */
    private val scriptKeyWords = setOf(
        "bash", "cmd", "command", "commands", "dex", "dll", "eval", "exec", "jar", "js", "lua",
        "plugin", "plugins", "python", "script", "scripts",
    )

    /** Keys that are code when they stand alone. */
    private val scriptKeys = setOf("code")

    private val byteOrderMark = Char(0xFEFF).toString()

    /** Keyframe tracks that move, rotate or level the picture, which a static ClearCut profile can't hold. */
    private val geometryKeyframeTypes = setOf(
        "VideoRotation", "ZoomingCenterX", "ZoomingCenterY",
        "AdditionalRotationX", "AdditionalRotationY", "AdditionalRotationZ",
        "AdditionalTranslationX", "AdditionalTranslationY", "AdditionalTranslationZ",
        "LockHorizonAmount", "LockHorizonRoll", "LockHorizonPitchEnabled", "LockHorizonPitch",
    )

    /** Keyframe tracks ClearCut can flatten to the project's base value. */
    private val flattenableKeyframeTypes = setOf(
        "Fov", "ZoomingSpeed", "MaxZoom", "BackgroundMargin", "BackgroundFeather",
        "LensCorrectionStrength", "LightRefractionCoeff", "VideoSpeed",
        "SmoothingParamTimeConstant", "SmoothingParamTimeConstant2", "SmoothingParamSmoothness",
        "SmoothingParamPitch", "SmoothingParamRoll", "SmoothingParamYaw",
    )

    private val supportedDistortionModels = setOf("opencv_fisheye", "opencv_standard")
    private val embeddedMotionKeys = setOf(
        "raw_imu", "quaternions", "image_orientations", "gravity_vectors", "file_metadata",
        "integrated_quaternions", "smoothed_quaternions", "synced_imu_timestamps",
        "synced_imu_timestamps_with_per_frame_offset", "adaptive_zoom_fovs", "optical_correction",
        "focal_lengths", "smoothed_focal_lengths",
    )
    private val appVersionPattern = Regex("^\\d{1,4}(?:\\.\\d{1,6}){0,3}(?:[-+][0-9A-Za-z.-]{1,24})?$")

    sealed interface Result {
        /** The file isn't a Gyroflow project; let the ClearCut profile parser report on it. */
        data object NotGyroflow : Result

        data class Rejected(
            val reasonCode: String,
            val message: String,
        ) : Result

        data class Mapped(
            val profile: StabilizationProfile,
            val warnings: List<String>,
        ) : Result
    }

    private class Rejection(val reasonCode: String, message: String) : Exception(message)

    /** True when the name or the text says this is a Gyroflow project, before anything is parsed. */
    fun looksLikeProject(text: String, displayName: String?): Boolean =
        hasProjectExtension(displayName) || text.contains(TITLE)

    fun hasProjectExtension(displayName: String?): Boolean =
        displayName?.trim()?.lowercase(Locale.US)
            ?.endsWith(".${StabilizationEngine.GYROFLOW_PROJECT_FILE_EXTENSION}") == true

    /**
     * Map a Gyroflow project. [byteCount] is the size read from disk, [sourceSha256] that file's hash,
     * kept as provenance on the profile so the original can be identified later.
     */
    fun mapProject(
        text: String,
        byteCount: Long,
        sourceSha256: String,
        displayName: String?,
    ): Result {
        if (byteCount > MAX_PROJECT_BYTES) {
            return Result.Rejected(
                REASON_TOO_LARGE,
                "This Gyroflow project is larger than ${MAX_PROJECT_BYTES / 1_000_000} MB. " +
                    "Export it again from Gyroflow without gyro data.",
            )
        }
        shapeRejection(text)?.let { shape ->
            if (shape.reasonCode != REASON_TOO_COMPLEX) return shape
            return shape.copy(message = "${shape.message} Export the Gyroflow project again without gyro data.")
        }
        val root = try {
            JSONObject(text.removePrefix(byteOrderMark))
        } catch (_: Exception) {
            return Result.Rejected(REASON_INVALID_JSON, "This Gyroflow project isn't valid JSON.")
        }
        if (root.has("packType") || root.has("profileVersion")) return Result.NotGyroflow
        if (root.optString("title", "") != TITLE && !hasProjectExtension(displayName)) return Result.NotGyroflow
        return try {
            map(root, sourceSha256, displayName)
        } catch (rejection: Rejection) {
            Result.Rejected(rejection.reasonCode, rejection.message.orEmpty())
        }
    }

    /**
     * Bound nesting and size before org.json builds a tree: its parser recurses once per level, so a
     * deeply nested file would overflow the stack instead of failing cleanly.
     */
    fun shapeRejection(text: String): Result.Rejected? {
        var depth = 0
        var elements = 0
        var inString = false
        var escaped = false
        for (char in text) {
            if (inString) {
                when {
                    escaped -> escaped = false
                    char == '\\' -> escaped = true
                    char == '"' -> inString = false
                }
                continue
            }
            when (char) {
                '"' -> inString = true
                '{', '[' -> {
                    depth++
                    elements++
                    if (depth > MAX_NESTING_DEPTH) {
                        return Result.Rejected(
                            REASON_TOO_DEEP,
                            "This file nests data more than $MAX_NESTING_DEPTH levels deep.",
                        )
                    }
                }
                '}', ']' -> depth--
                ',' -> elements++
            }
            if (elements > MAX_JSON_ELEMENTS) {
                return Result.Rejected(REASON_TOO_COMPLEX, "This file holds more than $MAX_JSON_ELEMENTS values.")
            }
        }
        return null
    }

    private fun map(root: JSONObject, sourceSha256: String, displayName: String?): Result.Mapped {
        val warnings = mutableListOf<String>()
        rejectScriptKeys(root, "")
        val version = readVersion(root, warnings)
        val appVersion = readAppVersion(root)

        val stabilization = optObject(root, "stabilization")
        val calibration = optObject(root, "calibration_data")
        val gyroSource = optObject(root, "gyro_source")

        rejectUnsupportedTransforms(root, stabilization, calibration, warnings)
        val lens = mapLens(calibration, stabilization, warnings)
        val smoothing = mapSmoothing(stabilization, warnings)
        val crop = mapCrop(stabilization, warnings)
        val syncOffsetMs = mapSync(root, stabilization, warnings)

        if (gyroSource != null && embeddedMotionKeys.any(gyroSource::has)) {
            warnings += "The project's gyro data is left out. ClearCut measures the motion from the clip itself."
        }
        warnings += "Gyroflow smooths camera rotation from gyro data and ClearCut smooths the shift it " +
            "measures in the picture, so expect a similar result, not an identical one."

        val profile = try {
            StabilizationProfile(
                id = "gyroflow-${sourceSha256.take(16)}",
                name = profileName(displayName),
                lens = lens,
                motion = StabilizationMotionProfile(
                    smoothingStrength = smoothing.strength,
                    cropPercentage = crop.cropPercentage,
                    smoothingWindow = smoothing.window,
                ),
                cropScale = crop.cropScale,
                syncOffsetMs = syncOffsetMs,
                importedFrom = StabilizationProfileSource(
                    format = FORMAT,
                    formatVersion = version,
                    appVersion = appVersion,
                    sourceSha256 = sourceSha256,
                ),
            )
        } catch (error: IllegalArgumentException) {
            throw Rejection(
                REASON_VALUE_OUT_OF_RANGE,
                "The mapped profile is outside ClearCut's limits: ${error.message.orEmpty()}",
            )
        }
        return Result.Mapped(profile = profile, warnings = warnings)
    }

    private fun readVersion(root: JSONObject, warnings: MutableList<String>): Int {
        val raw = root.opt("version")
        if (raw == null || raw == JSONObject.NULL) {
            warnings += "The project has no format version, so it's read as version $IMPLIED_VERSION like Gyroflow does."
            return IMPLIED_VERSION
        }
        val value = (raw as? Number)?.toDouble()
        if (value == null || !value.isFinite() || value % 1.0 != 0.0 || value < 1.0) {
            throw Rejection(REASON_INVALID_VERSION, "The project's format version isn't a positive whole number.")
        }
        if (value > MAX_SUPPORTED_VERSION) {
            throw Rejection(
                REASON_FUTURE_VERSION,
                "This project uses Gyroflow format v${value.toLong()}. ClearCut reads up to v$MAX_SUPPORTED_VERSION.",
            )
        }
        return value.toInt()
    }

    private fun readAppVersion(root: JSONObject): String? {
        val raw = root.opt("app_version")
        if (raw == null || raw == JSONObject.NULL) return null
        val text = (raw as? String)?.trim()
        if (text.isNullOrEmpty()) return null
        if (!appVersionPattern.matches(text)) {
            throw Rejection(REASON_INVALID_VERSION, "The project's Gyroflow app version isn't a version number.")
        }
        return text
    }

    private fun rejectScriptKeys(value: Any?, path: String) {
        when (value) {
            is JSONObject -> value.keys().forEach { key ->
                if (isScriptKey(key)) {
                    throw Rejection(
                        REASON_SCRIPT_CONTENT,
                        "The project carries script or executable content at ${pathOf(path, key)}, which ClearCut refuses.",
                    )
                }
                rejectScriptKeys(value.opt(key), pathOf(path, key))
            }
            is JSONArray -> for (index in 0 until value.length()) {
                rejectScriptKeys(value.opt(index), "$path[$index]")
            }
        }
    }

    internal fun isScriptKey(key: String): Boolean {
        val compact = key.filter(Char::isLetterOrDigit).lowercase(Locale.US)
        if (compact in scriptKeys || scriptKeyFragments.any(compact::contains)) return true
        return key.replace(Regex("([a-z0-9])([A-Z])"), "$1 $2")
            .split(Regex("[^A-Za-z0-9]+"))
            .any { it.lowercase(Locale.US) in scriptKeyWords }
    }

    private fun rejectUnsupportedTransforms(
        root: JSONObject,
        stabilization: JSONObject?,
        calibration: JSONObject?,
        warnings: MutableList<String>,
    ) {
        val projection = stabilization?.let { optText(it, "output_projection") }
        when (projection) {
            null, "", "rectilinear" -> Unit
            "automatic" -> warnings += "Gyroflow's automatic projection is read as rectilinear, the only one ClearCut draws."
            else -> throw Rejection(
                REASON_UNSUPPORTED_PROJECTION,
                "The project draws a $projection projection. ClearCut only draws rectilinear video.",
            )
        }

        if (calibration != null) {
            val model = optText(calibration, "distortion_model")
            if (!model.isNullOrEmpty() && model !in supportedDistortionModels) {
                throw Rejection(
                    REASON_UNSUPPORTED_LENS,
                    "The lens profile uses the $model distortion model. ClearCut reads OpenCV fisheye and standard lenses.",
                )
            }
            val digitalLens = optText(calibration, "digital_lens")
            if (!digitalLens.isNullOrEmpty()) {
                throw Rejection(
                    REASON_UNSUPPORTED_LENS,
                    "The lens profile applies the $digitalLens digital lens, which ClearCut can't reproduce.",
                )
            }
            listOf("input_horizontal_stretch", "input_vertical_stretch").forEach { key ->
                val stretch = optNumber(calibration, key, "calibration_data")
                if (stretch != null && abs(stretch) > EPSILON && abs(stretch - 1.0) > EPSILON) {
                    throw Rejection(
                        REASON_UNSUPPORTED_LENS,
                        "The lens profile stretches the picture (calibration_data.$key), which ClearCut can't reproduce.",
                    )
                }
            }
        }
        val refraction = optNumber(root, "light_refraction_coefficient", "")
        if (refraction != null && abs(refraction - 1.0) > EPSILON) {
            throw Rejection(
                REASON_UNSUPPORTED_LENS,
                "The project corrects for underwater light refraction, which ClearCut can't reproduce.",
            )
        }

        if (stabilization != null) {
            listOf("additional_rotation", "additional_translation").forEach { key ->
                val values = optNumberArray(stabilization, key, maxLength = 3)
                if (values.any { abs(it) > EPSILON }) {
                    throw Rejection(
                        REASON_UNSUPPORTED_TRANSFORM,
                        "The project adds a fixed ${key.substringAfter('_')} (stabilization.$key). ClearCut profiles can't hold one.",
                    )
                }
            }
            val centerOffset = optNumberArray(stabilization, "adaptive_zoom_center_offset", maxLength = 2)
            if (centerOffset.any { abs(it) > EPSILON }) {
                throw Rejection(
                    REASON_UNSUPPORTED_TRANSFORM,
                    "The project zooms off center. ClearCut always crops around the middle of the frame.",
                )
            }
            val horizonLock = optNumber(stabilization, "horizon_lock_amount", "stabilization")
            if (horizonLock != null) {
                requireRange("stabilization.horizon_lock_amount", horizonLock, 0.0, 100.0)
                if (horizonLock > EPSILON) {
                    throw Rejection(
                        REASON_UNSUPPORTED_TRANSFORM,
                        "The project locks the horizon. ClearCut corrects shift only, so turn horizon lock off in Gyroflow and export again.",
                    )
                }
            }
        }

        val keyframes = optObject(root, "keyframes") ?: return
        val flattened = mutableListOf<String>()
        keyframes.keys().forEach { type ->
            val track = keyframes.opt(type)
            val hasKeys = when (track) {
                is JSONObject -> track.length() > 0
                is JSONArray -> track.length() > 0
                else -> false
            }
            if (!hasKeys) return@forEach
            when (type) {
                in geometryKeyframeTypes -> throw Rejection(
                    REASON_UNSUPPORTED_TRANSFORM,
                    "The project animates $type, which moves the picture in a way a ClearCut profile can't hold.",
                )
                in flattenableKeyframeTypes -> flattened += type
                else -> throw Rejection(
                    REASON_UNSUPPORTED_TRANSFORM,
                    "The project animates $type, a Gyroflow setting ClearCut doesn't know.",
                )
            }
        }
        if (flattened.isNotEmpty()) {
            warnings += "Animated settings use their base values: ${flattened.sorted().joinToString()}."
        }
    }

    private fun mapLens(
        calibration: JSONObject?,
        stabilization: JSONObject?,
        warnings: MutableList<String>,
    ): StabilizationLensProfile {
        val readout = stabilization?.let { optNumber(it, "frame_readout_time", "stabilization") }
            ?: calibration?.let { optNumber(it, "frame_readout_time", "calibration_data") }
        if (readout != null && abs(readout) > EPSILON) {
            warnings += "Rolling shutter correction isn't carried over."
        }
        if (calibration == null || calibration.length() == 0) {
            return StabilizationLensProfile(name = "Gyroflow project without a lens profile")
        }
        val name = listOf("camera_brand", "camera_model", "lens_model", "camera_setting")
            .mapNotNull { optText(calibration, it) }
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .ifBlank { optText(calibration, "name").orEmpty() }
            .let(::cleanText)
            .ifBlank { "Gyroflow lens profile" }

        val focalLength = optNumber(calibration, "focal_length", "calibration_data")?.also {
            requireRange("calibration_data.focal_length", it, 0.5, 2_000.0)
        }

        val fisheye = optObject(calibration, "fisheye_params")
        val coefficients = fisheye?.let {
            optNumberArray(it, "distortion_coeffs", maxLength = MAX_DISTORTION_COEFFS)
        }.orEmpty()
        val k1 = coefficients.getOrElse(0) { 0.0 }
        val k2 = coefficients.getOrElse(1) { 0.0 }
        requireRange("calibration_data.fisheye_params.distortion_coeffs[0]", k1, -2.0, 2.0)
        requireRange("calibration_data.fisheye_params.distortion_coeffs[1]", k2, -2.0, 2.0)
        if (coefficients.drop(2).any { abs(it) > EPSILON }) {
            warnings += "ClearCut keeps the lens's first two distortion terms. The higher ones are left out."
        }
        if (abs(k1) > EPSILON || abs(k2) > EPSILON) {
            warnings += "ClearCut keeps the lens profile with the stabilization but doesn't undistort the picture."
        }
        val interpolations = calibration.opt("interpolations")
        if ((interpolations as? JSONObject)?.length()?.let { it > 0 } == true) {
            warnings += "The zoom lens steps in the profile are left out. Only its base calibration is kept."
        }
        return StabilizationLensProfile(
            name = name,
            focalLengthMm = focalLength?.toFloat(),
            distortionK1 = k1.toFloat(),
            distortionK2 = k2.toFloat(),
        )
    }

    private data class Smoothing(val strength: Float, val window: Int)

    private fun mapSmoothing(stabilization: JSONObject?, warnings: MutableList<String>): Smoothing {
        val method = stabilization?.let { optText(it, "method") }?.ifBlank { null } ?: "Default"
        val params = readSmoothingParams(stabilization)
        fun param(name: String, default: Double, min: Double, max: Double): Double {
            val value = params[name] ?: return default
            requireRange("stabilization.smoothing_params.$name", value, min, max)
            return value
        }
        fun perAxisStrength(): Double {
            val perAxis = (params["per_axis"] ?: 0.0) > 0.5
            val overall = param("smoothness", 0.5, 0.001, 1.0)
            if (!perAxis) return overall
            val pitch = param("smoothness_pitch", 0.5, 0.001, 1.0)
            val yaw = param("smoothness_yaw", 0.5, 0.001, 1.0)
            param("smoothness_roll", 0.5, 0.001, 1.0)
            warnings += "Per-axis smoothness becomes one value, the average of pitch and yaw. Roll isn't used."
            return (pitch + yaw) / 2.0
        }
        return when (method) {
            "Default" -> {
                val strength = perAxisStrength()
                param("alpha_0_1s", 0.1, 0.01, 1.0)
                Smoothing(strength.toFloat(), windowFor(param("max_smoothness", 1.0, 0.1, 5.0), warnings))
            }
            "Optimal path" -> {
                val strength = perAxisStrength()
                Smoothing(strength.toFloat(), windowFor(param("max_time_constant", 2.0, 0.1, 10.0), warnings))
            }
            "Plain 3D" -> Smoothing(1f, windowFor(param("time_constant", 0.25, 0.01, 10.0), warnings))
            "Fixed camera" -> {
                listOf("roll", "pitch", "yaw").forEach { axis ->
                    if (abs(param(axis, 0.0, -360.0, 360.0)) > EPSILON) {
                        throw Rejection(
                            REASON_UNSUPPORTED_TRANSFORM,
                            "The fixed camera is turned ($axis). ClearCut can hold the camera still but can't turn it.",
                        )
                    }
                }
                Smoothing(1f, MAX_SMOOTHING_WINDOW)
            }
            "No smoothing" -> {
                warnings += "Smoothing is off in this project, so the profile won't steady the picture."
                Smoothing(0f, 1)
            }
            else -> throw Rejection(
                REASON_UNSUPPORTED_SMOOTHING,
                "The project uses the ${cleanText(method)} smoothing method, which ClearCut doesn't know.",
            )
        }
    }

    private fun readSmoothingParams(stabilization: JSONObject?): Map<String, Double> {
        val raw = stabilization?.opt("smoothing_params")
        if (raw == null || raw == JSONObject.NULL) return emptyMap()
        val array = raw as? JSONArray
            ?: throw Rejection(REASON_VALUE_OUT_OF_RANGE, "stabilization.smoothing_params isn't a list.")
        if (array.length() > MAX_SMOOTHING_PARAMS) {
            throw Rejection(REASON_VALUE_OUT_OF_RANGE, "stabilization.smoothing_params has too many entries.")
        }
        val params = LinkedHashMap<String, Double>()
        for (index in 0 until array.length()) {
            val entry = array.optJSONObject(index) ?: continue
            val name = optText(entry, "name")?.takeIf { it.isNotEmpty() } ?: continue
            val value = optNumber(entry, "value", "stabilization.smoothing_params.$name") ?: continue
            params[name] = value
        }
        return params
    }

    /**
     * A centered moving average over `2 * timeConstant / interval` samples removes as much random shake as
     * an exponential smoother with that time constant, which is what Gyroflow's smoothers are built on.
     */
    private fun windowFor(timeConstantSeconds: Double, warnings: MutableList<String>): Int {
        val samples = (2.0 * timeConstantSeconds * 1_000.0 / NOMINAL_ANALYSIS_INTERVAL_MS).roundToInt()
        if (samples > MAX_SMOOTHING_WINDOW) {
            warnings += "Gyroflow's ${"%.2f".format(Locale.US, timeConstantSeconds)} s smoothing is capped at " +
                "ClearCut's longest window, about ${"%.1f".format(Locale.US, MAX_SMOOTHING_WINDOW * NOMINAL_ANALYSIS_INTERVAL_MS / 1_000.0)} s."
        }
        return samples.coerceIn(1, MAX_SMOOTHING_WINDOW)
    }

    private data class Crop(val cropScale: Float, val cropPercentage: Float)

    private fun mapCrop(stabilization: JSONObject?, warnings: MutableList<String>): Crop {
        val fov = stabilization?.let { optNumber(it, "fov", "stabilization") } ?: 1.0
        requireRange("stabilization.fov", fov, 0.1, 5.0)
        val window = stabilization?.let { optNumber(it, "adaptive_zoom_window", "stabilization") } ?: 4.0
        requireRange("stabilization.adaptive_zoom_window", window, -1.0, 60.0)
        val maxZoomPresent = stabilization?.has("max_zoom") == true
        val maxZoom = stabilization?.let { optNumber(it, "max_zoom", "stabilization") }
            ?: if (maxZoomPresent) null else 130.0
        maxZoom?.let { requireRange("stabilization.max_zoom", it, 100.0, 1_000.0) }
        val fixedZoom = stabilization?.optBoolean("fixed_zoom", false) == true

        // Gyroflow's zoom modes (zooming::calculate_fovs): below -0.9 a static zoom, above zero a dynamic one,
        // in between no zoom at all, so the borders show.
        val staticZoom = window < -0.9
        val dynamicZoom = window > 0.0001
        val raw = when {
            !staticZoom && !dynamicZoom -> 1.0 / fov
            maxZoom == null -> {
                warnings += "The project has no zoom limit, so ClearCut crops its most, 30 percent."
                MAX_CROP_SCALE
            }
            else -> {
                if (!(staticZoom && fixedZoom)) {
                    warnings += "Gyroflow's automatic zoom becomes a fixed crop at its zoom limit."
                }
                maxZoom / 100.0 / fov
            }
        }
        if (raw > MAX_CROP_SCALE + EPSILON) {
            warnings += "The ${"%.0f".format(Locale.US, raw * 100.0)}% zoom is more than ClearCut crops, so it's set to 130%."
        } else if (raw < 1.0 - EPSILON) {
            warnings += "ClearCut can't zoom out past the frame, so the crop starts at 100%."
        }
        val cropScale = (raw.coerceIn(1.0, MAX_CROP_SCALE) * 1_000.0).roundToLong() / 1_000.0
        return Crop(
            cropScale = cropScale.toFloat(),
            cropPercentage = (cropScale - 1.0).coerceIn(0.0, 0.3).toFloat(),
        )
    }

    /**
     * Gyroflow stores sync points as `{gyro timestamp in microseconds: offset in ms}`, where the picture's time is the
     * gyro time plus the offset. ClearCut looks motion up at `source time + syncOffsetMs`, so the sign flips.
     */
    private fun mapSync(root: JSONObject, stabilization: JSONObject?, warnings: MutableList<String>): Long {
        stabilization?.let { optNumber(it, "frame_offset", "stabilization") }?.let { frames ->
            requireRange("stabilization.frame_offset", frames, -10_000.0, 10_000.0)
            if (abs(frames) > EPSILON) warnings += "Gyroflow's frame offset isn't carried over."
        }
        val raw = root.opt("offsets")
        if (raw == null || raw == JSONObject.NULL) {
            warnings += "The project has no sync points, so the sync offset is 0 ms."
            return 0L
        }
        val offsets = raw as? JSONObject
            ?: throw Rejection(REASON_VALUE_OUT_OF_RANGE, "offsets isn't a map of sync points.")
        if (offsets.length() > MAX_SYNC_POINTS) {
            throw Rejection(REASON_VALUE_OUT_OF_RANGE, "The project has more than $MAX_SYNC_POINTS sync points.")
        }
        val values = ArrayList<Double>(offsets.length())
        offsets.keys().forEach { key ->
            if (key.trim().toLongOrNull() == null) {
                throw Rejection(REASON_VALUE_OUT_OF_RANGE, "Sync point \"${cleanText(key)}\" isn't a timestamp.")
            }
            val offset = optNumber(offsets, key, "offsets") ?: return@forEach
            requireRange("offsets[$key]", offset, -60_000.0, 60_000.0)
            values += offset
        }
        if (values.isEmpty()) {
            warnings += "The project has no sync points, so the sync offset is 0 ms."
            return 0L
        }
        values.sort()
        val median = if (values.size % 2 == 1) {
            values[values.size / 2]
        } else {
            (values[values.size / 2 - 1] + values[values.size / 2]) / 2.0
        }
        val spread = values.last() - values.first()
        if (spread > 1.0) {
            warnings += "${values.size} sync points spread over ${"%.0f".format(Locale.US, spread)} ms become one offset, their median."
        }
        return -median.roundToLong()
    }

    private fun profileName(displayName: String?): String {
        val stem = displayName
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
            ?.let { name ->
                val dot = name.lastIndexOf('.')
                if (dot > 0) name.substring(0, dot) else name
            }
            ?.let(::cleanText)
            .orEmpty()
        return stem.ifBlank { "Gyroflow project" }
    }

    private fun cleanText(raw: String): String =
        raw.filterNot { it.isISOControl() }
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(MAX_NAME_LENGTH)
            .trim()

    private fun optObject(parent: JSONObject, key: String): JSONObject? {
        val value = parent.opt(key)
        if (value == null || value == JSONObject.NULL) return null
        return value as? JSONObject
            ?: throw Rejection(REASON_VALUE_OUT_OF_RANGE, "$key isn't an object.")
    }

    private fun optText(parent: JSONObject, key: String): String? {
        val value = parent.opt(key)
        if (value == null || value == JSONObject.NULL) return null
        val text = value as? String ?: return null
        if (text.length > MAX_TEXT_FIELD) {
            throw Rejection(REASON_VALUE_OUT_OF_RANGE, "$key is longer than $MAX_TEXT_FIELD characters.")
        }
        return text.trim()
    }

    private fun optNumber(parent: JSONObject, key: String, section: String): Double? {
        val value = parent.opt(key)
        if (value == null || value == JSONObject.NULL) return null
        val number = (value as? Number)?.toDouble()
        if (number == null || !number.isFinite()) {
            throw Rejection(REASON_VALUE_OUT_OF_RANGE, "${pathOf(section, key)} isn't a number.")
        }
        return number
    }

    private fun optNumberArray(parent: JSONObject, key: String, maxLength: Int): List<Double> {
        val value = parent.opt(key)
        if (value == null || value == JSONObject.NULL) return emptyList()
        val array = value as? JSONArray
            ?: throw Rejection(REASON_VALUE_OUT_OF_RANGE, "$key isn't a list of numbers.")
        if (array.length() > maxLength) {
            throw Rejection(REASON_VALUE_OUT_OF_RANGE, "$key has more than $maxLength values.")
        }
        return (0 until array.length()).map { index ->
            val number = (array.opt(index) as? Number)?.toDouble()
            if (number == null || !number.isFinite()) {
                throw Rejection(REASON_VALUE_OUT_OF_RANGE, "$key[$index] isn't a number.")
            }
            number
        }
    }

    private fun requireRange(field: String, value: Double, min: Double, max: Double) {
        if (value < min || value > max) {
            throw Rejection(
                REASON_VALUE_OUT_OF_RANGE,
                "$field is ${formatNumber(value)}, outside Gyroflow's ${formatNumber(min)} to ${formatNumber(max)}.",
            )
        }
    }

    private fun formatNumber(value: Double): String =
        if (value % 1.0 == 0.0 && abs(value) < 1e9) value.toLong().toString() else "%.4g".format(Locale.US, value)

    private fun pathOf(parent: String, key: String): String = if (parent.isEmpty()) key else "$parent.$key"
}
