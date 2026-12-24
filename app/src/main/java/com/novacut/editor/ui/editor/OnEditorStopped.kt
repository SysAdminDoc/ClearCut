package com.novacut.editor.ui.editor

import androidx.compose.runtime.Composable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

/**
 * Runs [onStopped] when the editor leaves the screen: Home, another app, or the screen
 * turning off. A preview playing in the background keeps decoding, and on Android 17
 * it can't be heard anyway without a foreground service.
 */
@Composable
internal fun OnEditorStopped(onStopped: () -> Unit) {
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { onStopped() }
}
