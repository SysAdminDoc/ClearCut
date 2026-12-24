package com.novacut.editor.ui.editor

import android.content.Context
import androidx.annotation.StringRes
import com.novacut.editor.R
import com.novacut.editor.engine.GraphicsCapability

/**
 * The preview toast for an unrecoverable player error. When the GPU can't open the
 * ES 3 context photos need, the file is fine and relinking it won't help, so the
 * toast names the device instead of the clip.
 */
@StringRes
internal fun previewFailureToastRes(error: Throwable?, deviceSupportsEs3: Boolean): Int =
    if (GraphicsCapability.isMissingEs3Context(error, deviceSupportsEs3)) {
        R.string.vm_preview_graphics_unsupported_toast
    } else {
        R.string.vm_preview_playback_failed_toast
    }

/** A one-time heads-up, the first time a photo lands on a timeline on a device without ES 3. */
internal object PhotoGraphicsNotice {
    private const val PREFS = "graphics_capability"
    private const val KEY_SHOWN = "photo_es3_notice_shown"

    fun shouldShow(addedPhoto: Boolean, deviceSupportsEs3: Boolean, alreadyShown: Boolean): Boolean =
        addedPhoto && !deviceSupportsEs3 && !alreadyShown

    fun maybeShow(context: Context, addedPhoto: Boolean, notice: (String) -> Unit) {
        if (!addedPhoto) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val show = shouldShow(
            addedPhoto = true,
            deviceSupportsEs3 = GraphicsCapability.deviceSupportsEs3(context),
            alreadyShown = prefs.getBoolean(KEY_SHOWN, false),
        )
        if (!show) return
        prefs.edit().putBoolean(KEY_SHOWN, true).apply()
        notice(context.getString(R.string.editor_photo_graphics_notice_toast))
    }
}
