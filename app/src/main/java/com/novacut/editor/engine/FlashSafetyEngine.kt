package com.novacut.editor.engine

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.novacut.editor.engine.AppLog
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * WCAG 2.3.1 / ITU-R BT.1702 flash detector for photosensitive-epilepsy safety.
 *
 * We sample the clip at ~10 Hz and reduce each frame to its mean relative
 * luminance (linear sRGB, Rec. 709 weights) and its mean saturated-red level.
 * A general flash is a pair of opposing luminance changes of at least 10% of
 * the maximum where the darker state is below 0.80; a red flash is a pair of
 * opposing changes of more than 20 in (R - G - B) x 320 on saturated red.
 * More than three flashes (six transitions) inside any one second is reported,
 * and overlapping failing seconds merge into one warning.
 *
 * An approximation, not a replacement for Harding FPA: whole-frame means stand
 * in for the WCAG area rule, and 10 Hz sampling can't see flashes above 5 Hz.
 */
@Singleton
class FlashSafetyEngine @Inject constructor(
    @ApplicationContext private val context: Context
) {

    data class Warning(val startMs: Long, val endMs: Long, val kind: Kind)
    enum class Kind { GENERAL_FLASH, RED_FLASH }

    suspend fun analyze(uri: Uri, durationMs: Long): List<Warning> = withContext(Dispatchers.IO) {
        val retrieverLease = CodecInstanceBudget.acquireRetriever(context.contentResolver.getType(uri))
        val retriever = retrieverLease.resource
        val warnings = mutableListOf<Warning>()
        try {
            retriever.setDataSource(context, uri)
            val stepMs = 100L
            // Bound the sample count so hostile/implausible duration metadata
            // (negative, overflowed, or > 24h) cannot size a huge array or drive
            // an hours-long scan. > 24h skips proportional flash analysis.
            val sampleCount = MediaDurationPolicy.boundedSampleCount(durationMs, stepMs, MAX_FLASH_SAMPLES)
            if (sampleCount < 2) return@withContext warnings
            val lum = FloatArray(sampleCount)
            val red = FloatArray(lum.size)
            var t = 0L
            var i = 0
            while (i < lum.size) {
                ensureActive()
                val frame = retriever.getFrameAtTime(t * 1000L, MediaMetadataRetriever.OPTION_CLOSEST)
                if (frame != null) {
                    val stats = avgLumAndRed(frame)
                    lum[i] = stats.first
                    red[i] = stats.second
                    frame.recycle()
                }
                t += stepMs
                i++
            }
            warnings += flashWarnings(lum, stepMs, Kind.GENERAL_FLASH)
            warnings += flashWarnings(red, stepMs, Kind.RED_FLASH)
        } catch (e: Exception) {
            AppLog.w(TAG, "flash analysis failed", e)
        } finally {
            retrieverLease.close()
        }
        warnings
    }

    private fun avgLumAndRed(bmp: Bitmap): Pair<Float, Float> {
        val w = (bmp.width / 8).coerceAtLeast(8)
        val h = (bmp.height / 8).coerceAtLeast(8)
        val scaled = Bitmap.createScaledBitmap(bmp, w, h, true)
        val px = IntArray(w * h)
        scaled.getPixels(px, 0, w, 0, 0, w, h)
        if (scaled != bmp) scaled.recycle()
        return frameLuminanceAndRed(px)
    }

    companion object {
        private const val TAG = "FlashSafetyEngine"
        // 24h at one sample per 100 ms. Durations beyond this are skipped by
        // MediaDurationPolicy, so this is a belt-and-suspenders array ceiling.
        private const val MAX_FLASH_SAMPLES = 864_000

        /** General flash: each change is at least 10% of the maximum relative luminance... */
        private const val GENERAL_FLASH_MIN_CHANGE = 0.1f
        /** ...and the darker of the two states is below 0.80. */
        private const val GENERAL_FLASH_DARK_LIMIT = 0.8f
        /** Red flash: a change of more than 20 in (R - G - B) x 320, so 20 / 320 in linear RGB. */
        private const val RED_FLASH_MIN_CHANGE = 20f / 320f
        /** Saturated red: R / (R + G + B) of at least 0.8 in linear RGB. */
        private const val SATURATED_RED_SHARE = 0.8f
        /** Three flashes are six transitions; a seventh inside one second fails. */
        private const val MAX_TRANSITIONS_PER_SECOND = 6
        private const val FLASH_WINDOW_MS = 1000L

        private val SRGB_TO_LINEAR = FloatArray(256) { v ->
            val c = v / 255.0
            (if (c <= 0.04045) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)).toFloat()
        }

        /**
         * Mean relative luminance and mean saturated-red level (R - G - B on
         * saturated red pixels, zero elsewhere) of ARGB [pixels], both linear 0..1.
         */
        internal fun frameLuminanceAndRed(pixels: IntArray): Pair<Float, Float> {
            if (pixels.isEmpty()) return 0f to 0f
            var lum = 0.0
            var red = 0.0
            for (p in pixels) {
                val r = SRGB_TO_LINEAR[(p shr 16) and 0xFF]
                val g = SRGB_TO_LINEAR[(p shr 8) and 0xFF]
                val b = SRGB_TO_LINEAR[p and 0xFF]
                lum += 0.2126 * r + 0.7152 * g + 0.0722 * b
                val sum = r + g + b
                if (sum > 0f && r / sum >= SATURATED_RED_SHARE) red += (r - g - b).coerceAtLeast(0f)
            }
            val n = pixels.size.toDouble()
            return (lum / n).toFloat() to (red / n).toFloat()
        }

        /** Flash warnings for [signal] sampled every [stepMs], judged by the thresholds for [kind]. */
        internal fun flashWarnings(signal: FloatArray, stepMs: Long, kind: Kind): List<Warning> {
            val (minChange, darkLimit) = when (kind) {
                Kind.GENERAL_FLASH -> GENERAL_FLASH_MIN_CHANGE to GENERAL_FLASH_DARK_LIMIT
                Kind.RED_FLASH -> RED_FLASH_MIN_CHANGE to Float.POSITIVE_INFINITY
            }
            val times = flashTransitionSamples(signal, minChange, darkLimit).map { it * stepMs }
            val out = mutableListOf<Warning>()
            var start = -1L
            var end = -1L
            for (j in 0 until times.size - MAX_TRANSITIONS_PER_SECOND) {
                val last = times[j + MAX_TRANSITIONS_PER_SECOND]
                if (last - times[j] >= FLASH_WINDOW_MS) continue
                if (start >= 0L && times[j] <= end) {
                    end = maxOf(end, last)
                } else {
                    if (start >= 0L) out += Warning(start, end, kind)
                    start = times[j]
                    end = last
                }
            }
            if (start >= 0L) out += Warning(start, end, kind)
            return out
        }

        /**
         * Sample index where each qualifying transition reaches its extreme. A
         * transition runs between turning points and moves at least [minChange];
         * smaller wobbles don't split it. It counts only when its darker end is
         * below [darkLimit].
         */
        private fun flashTransitionSamples(signal: FloatArray, minChange: Float, darkLimit: Float): List<Int> {
            val out = mutableListOf<Int>()
            if (signal.size < 2) return out
            fun record(from: Float, to: Float, at: Int) {
                if (minOf(from, to) < darkLimit) out += at
            }
            var dir = 0 // +1 rising, -1 falling, 0 before the first full change
            var anchor = signal[0] // level of the last confirmed turning point
            var extreme = signal[0] // furthest level reached in the current direction
            var extremeAt = 0
            var low = signal[0]
            var high = signal[0]
            for (i in 1 until signal.size) {
                val v = signal[i]
                when {
                    dir == 0 -> {
                        low = minOf(low, v)
                        high = maxOf(high, v)
                        if (v - low >= minChange) {
                            dir = 1; anchor = low; extreme = v; extremeAt = i
                        } else if (high - v >= minChange) {
                            dir = -1; anchor = high; extreme = v; extremeAt = i
                        }
                    }
                    (v - extreme) * dir > 0f -> {
                        extreme = v; extremeAt = i
                    }
                    (extreme - v) * dir >= minChange -> {
                        record(anchor, extreme, extremeAt)
                        dir = -dir; anchor = extreme; extreme = v; extremeAt = i
                    }
                }
            }
            if (dir != 0) record(anchor, extreme, extremeAt)
            return out
        }
    }
}
