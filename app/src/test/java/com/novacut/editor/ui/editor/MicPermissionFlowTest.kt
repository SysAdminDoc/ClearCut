package com.novacut.editor.ui.editor

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.novacut.editor.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MicPermissionFlowTest {

    @get:Rule
    val compose = createComposeRule()

    private fun string(id: Int) = ApplicationProvider.getApplicationContext<android.content.Context>().getString(id)

    @Test
    fun eachPermissionStateGetsItsOwnStep() {
        assertEquals(MicPermissionStep.START, micPermissionStep(granted = true, showRationale = false, askedBefore = true))
        assertEquals(MicPermissionStep.REQUEST, micPermissionStep(granted = false, showRationale = false, askedBefore = false))
        assertEquals(MicPermissionStep.EXPLAIN, micPermissionStep(granted = false, showRationale = true, askedBefore = true))
        // No rationale after an earlier request means Android blocked it for good: go to settings
        // instead of launching a request that returns denied without showing anything.
        assertEquals(MicPermissionStep.OPEN_SETTINGS, micPermissionStep(granted = false, showRationale = false, askedBefore = true))
    }

    @Test
    fun aBlockedMicrophoneOffersSettingsInsideTheVoiceoverPanel() {
        var actions = 0
        compose.setContent {
            VoiceoverRecorder(
                isRecording = false,
                recordingDurationMs = 0L,
                onStartRecording = {},
                onStopRecording = {},
                onClose = {},
                permissionNotice = MicPermissionNotice.OPEN_SETTINGS,
                onPermissionNoticeAction = { actions++ },
            )
        }

        compose.onNodeWithText(string(R.string.voiceover_mic_blocked)).assertExists()
        compose.onNodeWithText(string(R.string.voiceover_mic_open_settings)).performClick()
        assertEquals(1, actions)
    }
}
