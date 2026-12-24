package com.novacut.editor.engine

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PerformanceHintManager
import android.os.Process
import android.os.SystemClock
import androidx.annotation.RequiresApi
import java.io.File
import kotlin.math.roundToInt

/**
 * Pure rules for the export performance hint session. Work is measured per percent of
 * export progress: the target and the reported durations use the same unit, so the
 * scheduler sees a slowdown against the export's own early cadence.
 */
internal object ExportHintPolicy {
    /**
     * Thread name prefixes (as `/proc/self/task/<tid>/comm`, cut to 15 characters) of the
     * threads that do export work: Media3's transformer and effect threads, the player
     * that feeds them, codec callback loopers and FFmpeg's native worker.
     */
    val WORK_THREAD_PREFIXES = listOf("Transformer", "Effect:", "ExoPlayer", "MediaCodec_loop", "ffmpeg", "FFmpeg")
    const val MAX_THREADS = 16
    /** Progress samples averaged into the starting target. */
    const val CALIBRATION_SAMPLES = 3

    fun workThreadIds(threads: List<Pair<Int, String>>): IntArray = threads
        .filter { (_, name) -> WORK_THREAD_PREFIXES.any { name.startsWith(it) } }
        .map { it.first }
        .distinct()
        .take(MAX_THREADS)
        .toIntArray()

    fun preferPowerEfficiency(appInForeground: Boolean): Boolean = !appInForeground
}

/**
 * Turns progress observations into per-unit work durations. One unit is one percent of
 * export progress. [record] returns the duration of each finished unit, averaged over the
 * units the latest step covered, or null while progress hasn't moved a whole unit.
 */
internal class ExportCadenceTracker {
    private var lastUnits = -1
    private var lastNanos = 0L
    private val calibration = mutableListOf<Long>()
    var targetNanos: Long? = null
        private set

    fun record(progress: Float, nowNanos: Long): Long? {
        // Rounded at a tenth of a percent first, so 0.01f (stored just under 0.01) counts as one unit.
        val units = (progress.coerceIn(0f, 1f) * 1000f).roundToInt() / 10
        if (lastUnits < 0 || units < lastUnits) {
            lastUnits = units
            lastNanos = nowNanos
            return null
        }
        val advanced = units - lastUnits
        if (advanced <= 0) return null
        val perUnit = ((nowNanos - lastNanos) / advanced).coerceAtLeast(1L)
        lastUnits = units
        lastNanos = nowNanos
        if (targetNanos == null) {
            calibration += perUnit
            if (calibration.size >= ExportHintPolicy.CALIBRATION_SAMPLES) {
                targetNanos = calibration.sorted()[calibration.size / 2]
            }
        }
        return perUnit
    }
}

/** What the last export's hint session did, for the diagnostic bundle. */
internal data class ExportHintStatus(
    val created: Boolean,
    val threadCount: Int = 0,
    val reason: String,
    val preferredPowerEfficiency: Boolean = false,
)

internal object ExportPerformanceHints {
    @Volatile
    var lastStatus: ExportHintStatus? = null

    fun diagnosticSummary(): String = buildString {
        appendLine("# Export performance hint session (last export in this process)")
        val status = lastStatus
        if (status == null) {
            appendLine("export_hint\tnone\tno export has run")
        } else {
            appendLine(
                "export_hint\tcreated=${status.created}\tthreads=${status.threadCount}" +
                    "\tpower_efficiency=${status.preferredPowerEfficiency}\treason=${status.reason}"
            )
        }
        appendLine()
    }
}

/**
 * One export's hint session. Created after the export's own cadence is measured, fed
 * the actual per-unit durations, switched to power efficiency while the app is in the
 * background on Android 15 and later, and closed on every way an export ends. On devices
 * without the API it records why and does nothing else.
 */
internal class ExportPerformanceHint(private val context: Context) {
    private val tracker = ExportCadenceTracker()
    private var session: PerformanceHintManager.Session? = null
    private var powerEfficient = false
    private var finished = false

    fun onProgress(progress: Float) {
        if (finished) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            finishWith(ExportHintStatus(created = false, reason = "api_below_31"))
            return
        }
        val actual = tracker.record(progress, SystemClock.elapsedRealtimeNanos()) ?: return
        val target = tracker.targetNanos ?: return
        val current = session ?: createSession(target) ?: return
        runCatching { current.reportActualWorkDuration(actual) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            updatePowerEfficiency(current)
        }
    }

    fun close() {
        finished = true
        session?.let { runCatching { it.close() } }
        session = null
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun createSession(targetNanos: Long): PerformanceHintManager.Session? {
        val manager = context.getSystemService(PerformanceHintManager::class.java)
        if (manager == null) {
            finishWith(ExportHintStatus(created = false, reason = "no_hint_manager"))
            return null
        }
        val tids = ExportHintPolicy.workThreadIds(readThreads())
        if (tids.isEmpty()) {
            finishWith(ExportHintStatus(created = false, reason = "no_work_threads"))
            return null
        }
        val created = runCatching { manager.createHintSession(tids, targetNanos) }.getOrNull()
        if (created == null) {
            finishWith(ExportHintStatus(created = false, threadCount = tids.size, reason = "unsupported_on_device"))
            return null
        }
        session = created
        record(ExportHintStatus(created = true, threadCount = tids.size, reason = "target_ns=$targetNanos"))
        return created
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private fun updatePowerEfficiency(current: PerformanceHintManager.Session) {
        val wanted = ExportHintPolicy.preferPowerEfficiency(appInForeground())
        if (wanted == powerEfficient) return
        if (runCatching { current.setPreferPowerEfficiency(wanted) }.isSuccess) {
            powerEfficient = wanted
            if (wanted) ExportPerformanceHints.lastStatus?.let { record(it.copy(preferredPowerEfficiency = true)) }
        }
    }

    private fun appInForeground(): Boolean {
        val info = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(info)
        return info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    private fun readThreads(): List<Pair<Int, String>> {
        val tasks = File("/proc/${Process.myPid()}/task").listFiles() ?: return emptyList()
        return tasks.mapNotNull { task ->
            val tid = task.name.toIntOrNull() ?: return@mapNotNull null
            val name = runCatching { File(task, "comm").readText().trim() }.getOrNull() ?: return@mapNotNull null
            tid to name
        }
    }

    private fun finishWith(status: ExportHintStatus) {
        finished = true
        record(status)
    }

    private fun record(status: ExportHintStatus) {
        ExportPerformanceHints.lastStatus = status
    }
}
