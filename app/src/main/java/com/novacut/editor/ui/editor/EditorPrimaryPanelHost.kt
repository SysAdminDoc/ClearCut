package com.novacut.editor.ui.editor

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.zIndex
import com.novacut.editor.R
import com.novacut.editor.engine.ExportColorConfidenceEngine
import com.novacut.editor.engine.SmartRenderEngine
import com.novacut.editor.engine.TrimEdgePreviewer
import com.novacut.editor.engine.soundingClipId
import com.novacut.editor.model.AudioChannelMapping
import com.novacut.editor.model.Clip
import com.novacut.editor.model.Resolution
import com.novacut.editor.model.Effect
import com.novacut.editor.model.EffectType
import com.novacut.editor.model.TrackType
import com.novacut.editor.model.Transition
import com.novacut.editor.ui.ClearCutTestTags
import com.novacut.editor.ui.export.ExportSheet
import com.novacut.editor.ui.export.ExportSheetPresentation
import com.novacut.editor.ui.mediapicker.MediaPickerSheet
import com.novacut.editor.ui.mediapicker.MediaPickerSelection
import java.io.File

@Composable
fun BoxScope.EditorPrimaryPanelHost(
    state: EditorState,
    viewModel: EditorViewModel,
    selectedClip: Clip?,
    playheadMs: Long,
    useEmbeddedExportPane: Boolean,
    embeddedExportPaneWidth: Dp,
    context: Context,
    onStartExportRequested: (File) -> Unit = { outputDir -> viewModel.startExport(outputDir) },
    onStartVoiceoverRecording: () -> Unit,
    micPermissionNotice: MicPermissionNotice? = null,
    onMicPermissionNoticeAction: () -> Unit = {}
) {
    BottomSheetSlot(
        visible = state.panels.isOpen(PanelId.MEDIA_PICKER),
        modifier = Modifier.align(Alignment.BottomCenter)
    ) {
        MediaPickerSheet(
            onMediaSelected = { uri, mediaType ->
                val trackType = when (mediaType) {
                    "audio" -> TrackType.AUDIO
                    else -> TrackType.VIDEO
                }
                viewModel.addClipToTrack(uri, trackType)
            },
            onMediaBatchSelected = { selections: List<MediaPickerSelection> ->
                viewModel.addMediaSequence(
                    selections.map { selection ->
                        SequenceMediaItem(
                            uri = selection.uri,
                            trackType = when (selection.mediaType) {
                                "audio" -> TrackType.AUDIO
                                else -> TrackType.VIDEO
                            },
                            createdNewCopy = selection.createdNewCopy,
                        )
                    },
                )
            },
            onClose = viewModel::hideMediaPicker,
            modifier = Modifier.testTag(ClearCutTestTags.MEDIA_PICKER_SHEET)
        )
    }

    BottomSheetSlot(
        visible = state.panels.isOpen(PanelId.EFFECTS),
        modifier = Modifier.align(Alignment.BottomCenter)
    ) {
        Column {
            MiniPlayerBar(
                isPlaying = state.isPlaybackRequested,
                playheadMs = playheadMs,
                totalDurationMs = state.totalDurationMs,
                onTogglePlayback = viewModel::togglePlayback,
                onSeek = viewModel::seekTo
            )
            EffectsPanel(
                selectedClip = selectedClip,
                trackedObjects = state.trackedObjects,
                onAddEffect = { effectType ->
                    val clipId = state.selectedClipId ?: return@EffectsPanel
                    val effect = Effect(type = effectType, params = EffectType.defaultParams(effectType))
                    viewModel.addEffect(clipId, effect)
                    viewModel.selectEffect(effect.id)
                    viewModel.hideEffectsPanel()
                },
                onAddTrackedMosaic = { trackedObject ->
                    viewModel.applyTrackedMosaicToObject(trackedObject.id)
                    viewModel.hideEffectsPanel()
                },
                onClose = viewModel::hideEffectsPanel
            )
        }
    }

    BottomSheetSlot(
        visible = state.currentTool == EditorTool.SPEED && state.selectedClipId != null,
        modifier = Modifier.align(Alignment.BottomCenter)
    ) {
        Column {
            MiniPlayerBar(
                isPlaying = state.isPlaybackRequested,
                playheadMs = playheadMs,
                totalDurationMs = state.totalDurationMs,
                onTogglePlayback = viewModel::togglePlayback,
                onSeek = viewModel::seekTo
            )
            val clip = selectedClip
            if (clip != null) {
                SpeedPanel(
                    currentSpeed = clip.speed,
                    isReversed = clip.isReversed,
                    onSpeedDragStarted = viewModel::beginSpeedChange,
                    onSpeedDragEnded = viewModel::endSpeedChange,
                    onSpeedChanged = { viewModel.setClipSpeed(clip.id, it) },
                    onReversedChanged = { viewModel.setClipReversed(clip.id, it) },
                    onClose = { viewModel.setTool(EditorTool.NONE) }
                )
            }
        }
    }

    BottomSheetSlot(
        visible = state.panels.isOpen(PanelId.TRANSITION_PICKER),
        modifier = Modifier.align(Alignment.BottomCenter)
    ) {
        Column {
            MiniPlayerBar(
                isPlaying = state.isPlaybackRequested,
                playheadMs = playheadMs,
                totalDurationMs = state.totalDurationMs,
                onTogglePlayback = viewModel::togglePlayback,
                onSeek = viewModel::seekTo
            )
            val clip = selectedClip
            TransitionPicker(
                onTransitionSelected = { type ->
                    val clipId = state.selectedClipId ?: return@TransitionPicker
                    viewModel.setTransition(clipId, Transition(type = type))
                },
                onRemoveTransition = {
                    val clipId = state.selectedClipId ?: return@TransitionPicker
                    viewModel.setTransition(clipId, null)
                },
                onDurationChanged = { durationMs ->
                    val clipId = state.selectedClipId ?: return@TransitionPicker
                    viewModel.setTransitionDuration(clipId, durationMs)
                },
                onDurationDragStarted = viewModel::beginTransitionDurationChange,
                onEasingChanged = { easing ->
                    val clipId = state.selectedClipId ?: return@TransitionPicker
                    viewModel.setTransitionEasing(clipId, easing)
                },
                onClose = viewModel::hideTransitionPicker,
                currentTransition = clip?.headTransition
            )
        }
    }

    BottomSheetSlot(
        visible = state.panels.isOpen(PanelId.TEXT_EDITOR),
        modifier = Modifier.align(Alignment.BottomCenter)
    ) {
        val editingOverlay = state.editingTextOverlayId?.let { id ->
            state.textOverlays.firstOrNull { it.id == id }
        }
        val fontImportLauncher = rememberLauncherForActivityResult(
            contract = androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
        ) { uri -> if (uri != null) viewModel.importFont(uri) }
        TextEditorSheet(
            existingOverlay = editingOverlay,
            playheadMs = playheadMs,
            onSave = { overlay ->
                if (editingOverlay != null) {
                    viewModel.updateTextOverlay(overlay)
                } else {
                    viewModel.addTextOverlay(overlay)
                }
                viewModel.hideTextEditor()
            },
            onClose = viewModel::hideTextEditor,
            importedFonts = viewModel.getImportedFonts(),
            onImportFont = { fontImportLauncher.launch(arrayOf("font/ttf", "font/otf", "application/x-font-ttf", "application/x-font-opentype", "application/octet-stream")) }
        )
    }

    val exportPanelContent: @Composable () -> Unit = {
        val exportSmartRenderSummary = remember(state.tracks, state.exportConfig, state.textOverlays) {
            SmartRenderEngine.getSummary(
                SmartRenderEngine.analyzeTimeline(
                    tracks = state.tracks,
                    config = state.exportConfig,
                    textOverlays = state.textOverlays
                )
            ).takeIf { it.totalSegments > 0 }
        }
        val sourceHdrSummary = remember(state.tracks) {
            ExportColorConfidenceEngine.summarizeSources(state.tracks)
        }
        val trimEdgePreview by produceState<TrimEdgePreviewer.Preview?>(
            null,
            state.tracks,
            state.exportConfig,
            state.textOverlays.size,
            state.imageOverlays.size,
            state.timelineMarkers.size,
            state.project.frameRate,
        ) { value = viewModel.previewTrimEdges() }
        ExportSheet(
            config = state.exportConfig,
            projectName = state.project.name,
            exportState = state.exportState,
            exportProgress = state.exportProgress,
            aspectRatio = state.project.aspectRatio,
            errorMessage = state.exportErrorMessage,
            exportWarning = state.exportWarningMessage,
            trimOptimizationDisclosure = state.export.trimOptimizationDisclosure,
            trimEdgePreview = trimEdgePreview,
            exportStartTime = state.exportStartTime,
            totalDurationMs = state.totalDurationMs,
            playheadMs = playheadMs,
            timelineTimebase = state.project.timelineTimebase,
            smartRenderSummary = exportSmartRenderSummary,
            sourceHdrSummary = sourceHdrSummary,
            tracks = state.tracks,
            hasTextOverlays = state.textOverlays.isNotEmpty(),
            hasImageOverlays = state.imageOverlays.isNotEmpty(),
            textOverlays = state.textOverlays,
            imageOverlays = state.imageOverlays,
            aiUsageLedger = state.aiUsageLedger,
            exportHistory = state.exportHistory,
            encoderName = state.export.encoderName,
            stallWarning = state.export.stallWarning,
            lastExportedFilePath = state.lastExportedFilePath,
            incidentReport = state.export.lastIncidentReport,
            suggestedResolution = Resolution.FHD_1080P,
            suggestedFps = state.project.frameRate,
            presentation = if (useEmbeddedExportPane) {
                ExportSheetPresentation.EMBEDDED_PANE
            } else {
                ExportSheetPresentation.BOTTOM_SHEET
            },
            onConfigChanged = viewModel::updateExportConfig,
            onStartExport = {
                val moviesDir = context.getExternalFilesDir(android.os.Environment.DIRECTORY_MOVIES)
                val outputDir = File(moviesDir ?: context.filesDir, "ClearCut").apply { mkdirs() }
                onStartExportRequested(outputDir)
            },
            onShare = {
                viewModel.getShareIntent()?.let { intent ->
                    context.startActivity(Intent.createChooser(intent, context.getString(R.string.editor_share_video)))
                }
            },
            onSaveToGallery = viewModel::saveToGallery,
            onCancel = viewModel::cancelExport,
            onResumeExport = viewModel::resumeExport,
            onExportOtio = viewModel::exportToOtio,
            onExportFcpxml = viewModel::exportToFcpxml,
            onExportEdl = viewModel::exportToEdl,
            onExportEditDecisionJson = viewModel::exportToEditDecisionJson,
            onCaptureFrame = viewModel::captureFrame,
            onExportSubtitles = { format -> viewModel.exportSubtitles(format) },
            onClearAiUsageLedger = viewModel::clearAiUsageLedger,
            onClose = viewModel::hideExportSheet
        )
    }
    if (useEmbeddedExportPane) {
        SidePanelSlot(
            visible = state.panels.isOpen(PanelId.EXPORT_SHEET),
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .width(embeddedExportPaneWidth)
                .zIndex(8f)
        ) {
            exportPanelContent()
        }
    } else {
        BottomSheetSlot(
            visible = state.panels.isOpen(PanelId.EXPORT_SHEET),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            exportPanelContent()
        }
    }

    BottomSheetSlot(
        visible = state.panels.isOpen(PanelId.AUDIO),
        modifier = Modifier.align(Alignment.BottomCenter)
    ) {
        Column {
            MiniPlayerBar(
                isPlaying = state.isPlaybackRequested,
                playheadMs = playheadMs,
                totalDurationMs = state.totalDurationMs,
                onTogglePlayback = viewModel::togglePlayback,
                onSeek = viewModel::seekTo
            )
            val clip = selectedClip
            AudioPanel(
                clip = clip,
                waveform = clip?.let { state.waveforms[it.id] },
                onVolumeChanged = { volume ->
                    val clipId = state.selectedClipId ?: return@AudioPanel
                    viewModel.setClipVolume(clipId, volume)
                },
                onVolumeDragStarted = viewModel::beginVolumeChange,
                onVolumeDragEnded = viewModel::endVolumeChange,
                onFadeInChanged = { fadeMs ->
                    val clipId = state.selectedClipId ?: return@AudioPanel
                    viewModel.setClipFadeIn(clipId, fadeMs)
                },
                onFadeOutChanged = { fadeMs ->
                    val clipId = state.selectedClipId ?: return@AudioPanel
                    viewModel.setClipFadeOut(clipId, fadeMs)
                },
                onFadeDragEnded = viewModel::endFadeAdjust,
                onFadeDragStarted = viewModel::beginFadeAdjust,
                onStartVoiceover = viewModel::showVoiceoverPanel,
                onClose = viewModel::hideAudioPanel,
                channelMapping = clip?.let { selected ->
                    val soundingId = soundingClipId(state.tracks, selected.id)
                    state.tracks.asSequence().flatMap { it.clips }.firstOrNull { it.id == soundingId }?.audioChannelMapping
                } ?: AudioChannelMapping.PASS_THROUGH,
                onChannelMappingChanged = { mapping ->
                    val clipId = state.selectedClipId ?: return@AudioPanel
                    viewModel.audioMixerDelegate.setClipAudioChannelMapping(clipId, mapping)
                },
                onSplitChannelsToMono = {
                    val clipId = state.selectedClipId ?: return@AudioPanel
                    viewModel.audioMixerDelegate.splitClipAudioToMono(clipId)
                }
            )
        }
    }

    BottomSheetSlot(
        visible = state.panels.isOpen(PanelId.VOICEOVER_RECORDER),
        modifier = Modifier.align(Alignment.BottomCenter)
    ) {
        VoiceoverRecorder(
            isRecording = state.isRecordingVoiceover,
            recordingDurationMs = state.voiceoverDurationMs,
            onStartRecording = onStartVoiceoverRecording,
            onStopRecording = viewModel::stopVoiceover,
            onClose = viewModel::hideVoiceoverPanel,
            permissionNotice = micPermissionNotice,
            onPermissionNoticeAction = onMicPermissionNoticeAction
        )
    }
}
