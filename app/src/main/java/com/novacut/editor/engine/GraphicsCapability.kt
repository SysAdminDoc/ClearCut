package com.novacut.editor.engine

import android.app.ActivityManager
import android.content.Context
import androidx.media3.common.util.GlUtil

/**
 * Media3 renders still images through an OpenGL ES 3 context. A GPU that only offers
 * ES 2 (some Android Go and older budget phones) can't create one, so photo clips fail
 * in preview and export while video-only projects still work. This tells those
 * failures apart from a bad file so the user isn't sent to relink a photo that's fine.
 */
object GraphicsCapability {
    /** `reqGlEsVersion` packs the major version in the high 16 bits. */
    const val GLES_3_0 = 0x30000

    private const val MAX_CAUSE_DEPTH = 16

    fun supportsEs3(reqGlEsVersion: Int): Boolean = reqGlEsVersion >= GLES_3_0

    /** True when the device reports ES 3 or later, or when it can't be asked. */
    fun deviceSupportsEs3(context: Context): Boolean {
        val reported = context.getSystemService(ActivityManager::class.java)
            ?.deviceConfigurationInfo
            ?.reqGlEsVersion
            ?: return true
        return supportsEs3(reported)
    }

    /**
     * Whether [error] came from the GPU being unable to open the ES 3 context photos need.
     * `eglChooseConfig` failing is that case on any device. Any other GL failure counts
     * only when the device itself reports no ES 3, since a capable GPU can fail for
     * unrelated reasons (memory, a driver bug in one effect).
     */
    fun isMissingEs3Context(error: Throwable?, deviceSupportsEs3: Boolean): Boolean {
        var current = error
        var depth = 0
        val seen = HashSet<Throwable>()
        while (current != null && depth < MAX_CAUSE_DEPTH && seen.add(current)) {
            val message = current.message.orEmpty()
            if (message.contains("eglChooseConfig", ignoreCase = true) ||
                message.contains("EGL_BAD_CONFIG", ignoreCase = true) ||
                message.contains("no ES 3", ignoreCase = true)
            ) {
                return true
            }
            if (!deviceSupportsEs3 && current is GlUtil.GlException) return true
            current = current.cause
            depth++
        }
        return false
    }
}
