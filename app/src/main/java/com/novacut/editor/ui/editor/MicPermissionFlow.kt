package com.novacut.editor.ui.editor

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.novacut.editor.engine.AppLog

/** What a tap on record does, given what Android reports about the microphone permission. */
internal enum class MicPermissionStep { START, REQUEST, EXPLAIN, OPEN_SETTINGS }

/**
 * Android reports no rationale both before the first request and after the user blocks
 * the permission for good, so [askedBefore] tells the two apart.
 */
internal fun micPermissionStep(granted: Boolean, showRationale: Boolean, askedBefore: Boolean): MicPermissionStep =
    when {
        granted -> MicPermissionStep.START
        showRationale -> MicPermissionStep.EXPLAIN
        askedBefore -> MicPermissionStep.OPEN_SETTINGS
        else -> MicPermissionStep.REQUEST
    }

/** The line the voiceover panel shows after a denial, with its one action. */
internal enum class MicPermissionNotice { EXPLAIN, OPEN_SETTINGS }

internal class MicPermissionFlow(
    val notice: MicPermissionNotice?,
    val onRecordTapped: () -> Unit,
    val onNoticeAction: () -> Unit,
)

private const val MIC_PREFS = "voiceover_mic_permission"
private const val MIC_ASKED = "asked"

/**
 * The voiceover microphone request, kept inside the voiceover panel: the first tap asks,
 * a denial explains why in the panel, a permanent denial points to app settings, and
 * coming back from settings with the permission on starts the recording that was asked for.
 */
@Composable
internal fun rememberMicPermissionFlow(onGranted: () -> Unit, onSettingsUnavailable: () -> Unit): MicPermissionFlow {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnGranted by rememberUpdatedState(onGranted)
    val prefs = remember(context) { context.getSharedPreferences(MIC_PREFS, Context.MODE_PRIVATE) }
    var notice by rememberSaveable { mutableStateOf<MicPermissionNotice?>(null) }
    var requestInFlight by rememberSaveable { mutableStateOf(false) }
    var awaitingSettings by rememberSaveable { mutableStateOf(false) }

    fun granted() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED

    fun showRationale() = context.findHostActivity()?.let {
        ActivityCompat.shouldShowRequestPermissionRationale(it, Manifest.permission.RECORD_AUDIO)
    } ?: false

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
        requestInFlight = false
        prefs.edit().putBoolean(MIC_ASKED, true).apply()
        if (isGranted) {
            notice = null
            currentOnGranted()
        } else {
            notice = if (showRationale()) MicPermissionNotice.EXPLAIN else MicPermissionNotice.OPEN_SETTINGS
        }
    }

    fun request() {
        if (requestInFlight) return
        requestInFlight = true
        launcher.launch(Manifest.permission.RECORD_AUDIO)
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && awaitingSettings) {
                awaitingSettings = false
                if (granted()) {
                    notice = null
                    currentOnGranted()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    return MicPermissionFlow(
        notice = notice,
        onRecordTapped = {
            when (micPermissionStep(granted(), showRationale(), prefs.getBoolean(MIC_ASKED, false))) {
                MicPermissionStep.START -> {
                    notice = null
                    currentOnGranted()
                }
                MicPermissionStep.REQUEST -> request()
                MicPermissionStep.EXPLAIN -> notice = MicPermissionNotice.EXPLAIN
                MicPermissionStep.OPEN_SETTINGS -> notice = MicPermissionNotice.OPEN_SETTINGS
            }
        },
        onNoticeAction = {
            when (notice) {
                MicPermissionNotice.EXPLAIN -> request()
                MicPermissionNotice.OPEN_SETTINGS -> {
                    val intent = Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null),
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(intent) }
                        .onSuccess { awaitingSettings = true }
                        .onFailure {
                            AppLog.w("MicPermissionFlow", "App settings didn't open", it)
                            onSettingsUnavailable()
                        }
                }
                null -> Unit
            }
        },
    )
}

private tailrec fun Context.findHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findHostActivity()
    else -> null
}
