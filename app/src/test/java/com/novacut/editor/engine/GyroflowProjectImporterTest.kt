package com.novacut.editor.engine

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GyroflowProjectImporterTest {

    @Test
    fun exportedProjectMapsLensSyncSmoothingAndCrop() {
        val text = GyroflowProjectFixture.json().toString()
        val sha = DeclarativePackContract.sha256Hex(text.toByteArray())

        val result = GyroflowProjectImporter.mapProject(text, text.length.toLong(), sha, "Beach run.gyroflow")

        val mapped = result as? GyroflowProjectImporter.Result.Mapped ?: error("Expected a mapped profile, got $result")
        val profile = mapped.profile
        assertEquals("gyroflow-${sha.take(16)}", profile.id)
        assertEquals("Beach run", profile.name)
        assertEquals("GoPro HERO11 Black Wide", profile.lens.name)
        assertEquals(2.92f, profile.lens.focalLengthMm!!, 0.0001f)
        assertEquals(0.05f, profile.lens.distortionK1, 0.0001f)
        assertEquals(-0.01f, profile.lens.distortionK2, 0.0001f)
        assertEquals(0.7f, profile.motion.smoothingStrength, 0.0001f)
        // 2 x 1.2 s time constant over the 100 ms nominal analysis interval.
        assertEquals(24, profile.motion.smoothingWindow)
        assertNull(profile.motion.analysisIntervalMs)
        assertEquals(1.2f, profile.cropScale, 0.0001f)
        assertEquals(0.2f, profile.motion.cropPercentage, 0.0001f)
        // Median Gyroflow offset is +43 ms (picture after gyro), so ClearCut looks motion up 43 ms earlier.
        assertEquals(-43L, profile.syncOffsetMs)
        val source = profile.importedFrom!!
        assertEquals("gyroflow", source.format)
        assertEquals(4, source.formatVersion)
        assertEquals("1.6.1", source.appVersion)
        assertEquals(sha, source.sourceSha256)
        assertTrue(mapped.warnings.any { it.contains("gyro data is left out") })
        assertTrue(mapped.warnings.any { it.contains("automatic zoom becomes a fixed crop") })
        assertTrue(mapped.warnings.any { it.contains("Rolling shutter") })
        assertTrue(mapped.warnings.any { it.contains("higher ones are left out") })
    }

    @Test
    fun unsafeOrUnsupportedProjectsAreRejectedWithStableReasons() {
        val cases = listOf(
            case(GyroflowProjectImporter.REASON_SCRIPT_CONTENT) { root ->
                root.getJSONObject("stabilization").getJSONArray("smoothing_params")
                    .put(JSONObject().put("name", "per_axis").put("value", 0).put("custom_qml", "Connections {}"))
            },
            case(GyroflowProjectImporter.REASON_FUTURE_VERSION) { root -> root.put("version", 5) },
            case(GyroflowProjectImporter.REASON_INVALID_VERSION) { root -> root.put("version", "four") },
            case(GyroflowProjectImporter.REASON_VALUE_OUT_OF_RANGE) { root ->
                root.getJSONObject("stabilization").getJSONArray("smoothing_params").getJSONObject(0).put("value", 3.0)
            },
            case(GyroflowProjectImporter.REASON_UNSUPPORTED_TRANSFORM) { root ->
                root.getJSONObject("stabilization").put("horizon_lock_amount", 50.0)
            },
            case(GyroflowProjectImporter.REASON_UNSUPPORTED_TRANSFORM) { root ->
                root.put("keyframes", JSONObject().put("AdditionalRotationZ", JSONObject().put("0", JSONObject().put("value", 5.0))))
            },
            case(GyroflowProjectImporter.REASON_UNSUPPORTED_PROJECTION) { root ->
                root.getJSONObject("stabilization").put("output_projection", "stereographic")
            },
            case(GyroflowProjectImporter.REASON_UNSUPPORTED_LENS) { root ->
                root.getJSONObject("calibration_data").put("distortion_model", "poly5")
            },
            case(GyroflowProjectImporter.REASON_UNSUPPORTED_SMOOTHING) { root ->
                root.getJSONObject("stabilization").put("method", "Future smoother")
            },
        )
        cases.forEach { (reason, mutate) ->
            val root = GyroflowProjectFixture.json().also(mutate)
            assertEquals(reason, rejectionOf(root.toString()))
        }

        val deep = "{\"title\":\"Gyroflow data file\",\"deep\":" + "[".repeat(40) + "]".repeat(40) + "}"
        assertEquals(GyroflowProjectImporter.REASON_TOO_DEEP, rejectionOf(deep))
        val text = GyroflowProjectFixture.json().toString()
        val tooLarge = GyroflowProjectImporter.mapProject(
            text,
            GyroflowProjectImporter.MAX_PROJECT_BYTES + 1L,
            DeclarativePackContract.sha256Hex(text.toByteArray()),
            "big.gyroflow",
        )
        assertEquals(
            GyroflowProjectImporter.REASON_TOO_LARGE,
            (tooLarge as GyroflowProjectImporter.Result.Rejected).reasonCode,
        )
    }

    private fun rejectionOf(text: String): String {
        val result = GyroflowProjectImporter.mapProject(
            text,
            text.length.toLong(),
            DeclarativePackContract.sha256Hex(text.toByteArray()),
            "case.gyroflow",
        )
        return (result as? GyroflowProjectImporter.Result.Rejected)?.reasonCode ?: "not rejected: $result"
    }

    private fun case(reason: String, mutate: (JSONObject) -> Unit): Pair<String, (JSONObject) -> Unit> = reason to mutate
}

/** A trimmed `export_gyroflow_data` project (format v4) as Gyroflow 1.6 writes it, "Simple" type. */
internal object GyroflowProjectFixture {
    fun json(): JSONObject = JSONObject(
        """
        {
          "title": "Gyroflow data file",
          "version": 4,
          "app_version": "1.6.1",
          "videofile": "C:/Footage/GX010123.MP4",
          "calibration_data": {
            "name": "",
            "note": "",
            "calibrated_by": "Gyroflow",
            "camera_brand": "GoPro",
            "camera_model": "HERO11 Black",
            "lens_model": "Wide",
            "camera_setting": "",
            "calib_dimension": {"w": 3840, "h": 2160},
            "orig_dimension": {"w": 3840, "h": 2160},
            "frame_readout_time": 8.9,
            "input_horizontal_stretch": 1.0,
            "input_vertical_stretch": 1.0,
            "fps": 59.94,
            "official": true,
            "asymmetrical": false,
            "fisheye_params": {
              "RMS_error": 0.41,
              "camera_matrix": [[1810.2, 0.0, 1920.0], [0.0, 1810.2, 1080.0], [0.0, 0.0, 1.0]],
              "distortion_coeffs": [0.05, -0.01, 0.003, 0.0]
            },
            "distortion_model": "opencv_fisheye",
            "focal_length": 2.92,
            "global_shutter": false
          },
          "date": "2026-12-20",
          "image_sequence_start": 0,
          "image_sequence_fps": 0.0,
          "background_color": [0.0, 0.0, 0.0, 0.0],
          "background_mode": 0,
          "background_margin": 0.0,
          "background_margin_feather": 0.0,
          "light_refraction_coefficient": 1.0,
          "video_info": {
            "width": 3840, "height": 2160, "rotation": 0.0, "num_frames": 1798,
            "fps": 59.94, "duration_ms": 29996.6, "fps_scale": null,
            "vfr_fps": 59.94, "vfr_duration_ms": 29996.6, "created_at": null
          },
          "stabilization": {
            "fov": 1.0,
            "method": "Default",
            "smoothing_params": [
              {"name": "smoothness", "value": 0.7},
              {"name": "smoothness_pitch", "value": 0.5},
              {"name": "smoothness_yaw", "value": 0.5},
              {"name": "smoothness_roll", "value": 0.5},
              {"name": "per_axis", "value": 0.0},
              {"name": "trim_range_only", "value": 1.0},
              {"name": "max_smoothness", "value": 1.2},
              {"name": "alpha_0_1s", "value": 0.1}
            ],
            "frame_readout_time": 8.9,
            "frame_readout_direction": "TopToBottom",
            "adaptive_zoom_window": 4.0,
            "adaptive_zoom_center_offset": [0.0, 0.0],
            "adaptive_zoom_method": 1,
            "additional_rotation": [0.0, 0.0, 0.0],
            "additional_translation": [0.0, 0.0, 0.0],
            "lens_correction_amount": 1.0,
            "output_projection": "rectilinear",
            "horizon_lock_amount": 0.0,
            "horizon_lock_roll": 0.0,
            "horizon_lock_pitch_enabled": false,
            "horizon_lock_pitch": 0.0,
            "use_gravity_vectors": false,
            "horizon_lock_integration_method": 1,
            "video_speed": 1.0,
            "max_zoom": 120.0,
            "max_zoom_iterations": 5,
            "fixed_zoom": false,
            "zoom_limit_whole_clip": true,
            "frame_offset": 0
          },
          "gyro_source": {
            "filepath": "C:/Footage/GX010123.MP4",
            "all_metadata": true,
            "lpf": 0.0,
            "rotation": [0.0, 0.0, 0.0],
            "imu_orientation": "YxZ",
            "integration_method": 1,
            "sample_index": 0,
            "detected_source": "GoPro HERO11 Black",
            "file_metadata": "Wk4pBF3uQ9x7bTqV",
            "optical_tracking": "None"
          },
          "offsets": {"1000000": 42.0, "15000000": 43.0, "28000000": 44.5},
          "keyframes": {},
          "trim_ranges_ms": [[0.0, 29996.6]],
          "output": {
            "codec": "H.265/HEVC",
            "codec_options": "",
            "output_folder": "C:/Footage/",
            "output_filename": "GX010123_stabilized.mp4",
            "output_width": 3840,
            "output_height": 2160,
            "bitrate": 100.0,
            "use_gpu": true,
            "audio": true,
            "pixel_format": "",
            "encoder_options": "",
            "metadata": {"comment": ""},
            "keyframe_distance": 1.0,
            "preserve_other_tracks": false,
            "pad_with_black": false,
            "export_trims_separately": false,
            "audio_codec": "AAC",
            "interpolation": "Lanczos4"
          },
          "synchronization": {
            "initial_offset": 0, "initial_offset_inv": false, "search_size": 5, "calc_initial_fast": false,
            "max_sync_points": 5, "every_nth_frame": 1, "time_per_syncpoint": 0.5, "of_method": 2,
            "offset_method": 2, "pose_method": 0, "auto_sync_points": true
          },
          "muted": false,
          "playback_speed": 1.0
        }
        """.trimIndent(),
    )
}
