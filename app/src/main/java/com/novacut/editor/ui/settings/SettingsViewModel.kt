package com.novacut.editor.ui.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.novacut.editor.R
import com.novacut.editor.engine.AppSettings
import com.novacut.editor.engine.AppearanceMode
import com.novacut.editor.engine.AssetChoice
import com.novacut.editor.engine.ConnectivityObserver
import com.novacut.editor.engine.InstalledBuildAbi
import com.novacut.editor.engine.InstalledPack
import com.novacut.editor.engine.InstalledPackAction
import com.novacut.editor.engine.InstalledPackCenter
import com.novacut.editor.engine.InstalledPackState
import com.novacut.editor.engine.InstalledPackType
import com.novacut.editor.engine.ModelDownloadManager
import com.novacut.editor.engine.ProxyEngine
import com.novacut.editor.engine.managedMediaDir
import com.novacut.editor.engine.SettingsRepository
import com.novacut.editor.engine.UpdateChecker
import com.novacut.editor.engine.segmentation.SegmentationEngine
import com.novacut.editor.engine.whisper.WhisperEngine
import com.novacut.editor.engine.whisper.WhisperModel
import com.novacut.editor.model.*
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class AiModelStorageUiState(
    val whisperBytes: Long = 0L,
    val multilingualWhisperBytes: Long = 0L,
    val segmentationBytes: Long = 0L,
    val isRemovingWhisper: Boolean = false,
    val isRemovingMultilingualWhisper: Boolean = false,
    val isRemovingSegmentation: Boolean = false,
    val feedbackMessage: String? = null
) {
    val speechBytes: Long get() = whisperBytes + multilingualWhisperBytes
    val totalBytes: Long get() = speechBytes + segmentationBytes
}

data class DiagnosticExportBundleUi(
    val path: String,
    val fileName: String,
    val sizeBytes: Long
)

data class ProjectStorageUiState(
    val managedMediaBytes: Long = 0L,
    val proxyCacheBytes: Long = 0L,
    val isClearingProxies: Boolean = false,
    val feedbackMessage: String? = null
) {
    val totalBytes: Long get() = managedMediaBytes + proxyCacheBytes
}

data class DiagnosticExportUiState(
    val isExporting: Boolean = false,
    val bundle: DiagnosticExportBundleUi? = null,
    val message: String? = null,
    val errorMessage: String? = null
)

data class SettingsResetNoticeUiState(
    val reportId: String,
    val recordedAtEpochMs: Long,
)

data class UpdateCheckUiState(
    val isChecking: Boolean = false,
    val latestVersion: String? = null,
    val releaseUrl: String? = null,
    /** The APK that fits this device, linked directly; the release page when there's none. */
    val downloadUrl: String? = null,
    val asset: AssetChoice? = null,
    val message: String? = null,
    val isError: Boolean = false,
) {
    val updateAvailable: Boolean get() = latestVersion != null && releaseUrl != null
}

data class InstalledPacksUiState(
    val packs: List<InstalledPack> = emptyList(),
    val isLoading: Boolean = false,
    /** Type and key of the pack an action is running on; other actions wait until it clears. */
    val busyPack: Pair<InstalledPackType, String>? = null,
    val message: String? = null,
    val isError: Boolean = false,
    /** The pack Undo brings back after a removal, through its manager's rollback copy. */
    val undoPack: InstalledPack? = null,
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val repo: SettingsRepository,
    private val whisperEngine: WhisperEngine,
    private val segmentationEngine: SegmentationEngine,
    private val mediaPipeGate: com.novacut.editor.engine.MediaPipeUsageGate,
    private val diagnosticBundleBuilder: DiagnosticBundleBuilder,
    private val updateChecker: UpdateChecker,
    private val proxyEngine: ProxyEngine,
    private val connectivityObserver: ConnectivityObserver,
    private val installedPackCenter: InstalledPackCenter,
) : ViewModel() {

    val settings: StateFlow<AppSettings> = repo.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppSettings())

    /** Live internet state used to gate model downloads and update checks before they fail. */
    val networkAvailable: StateFlow<Boolean> = connectivityObserver.isOnline

    val whisperModelState = whisperEngine.modelState
    val multilingualWhisperModelState = whisperEngine.multilingualModelState
    val segmentationModelState = segmentationEngine.modelState

    private val _aiModelStorage = MutableStateFlow(AiModelStorageUiState())
    val aiModelStorage: StateFlow<AiModelStorageUiState> = _aiModelStorage.asStateFlow()

    private val _projectStorage = MutableStateFlow(ProjectStorageUiState())
    val projectStorage: StateFlow<ProjectStorageUiState> = _projectStorage.asStateFlow()

    private val _diagnosticExport = MutableStateFlow(DiagnosticExportUiState())
    val diagnosticExport: StateFlow<DiagnosticExportUiState> = _diagnosticExport.asStateFlow()

    private val _settingsResetNotice = MutableStateFlow<SettingsResetNoticeUiState?>(null)
    val settingsResetNotice: StateFlow<SettingsResetNoticeUiState?> = _settingsResetNotice.asStateFlow()

    private val _updateCheck = MutableStateFlow(UpdateCheckUiState())
    val updateCheck: StateFlow<UpdateCheckUiState> = _updateCheck.asStateFlow()

    private val _installedPacks = MutableStateFlow(InstalledPacksUiState())
    /** Every installed data pack, for the Installed packs control center. */
    val installedPacks: StateFlow<InstalledPacksUiState> = _installedPacks.asStateFlow()

    private val _installedBuildAbi = MutableStateFlow<InstalledBuildAbi.Kind>(InstalledBuildAbi.Kind.Unknown)
    /** Which release APK is installed (one ABI, or universal), for the About section. */
    val installedBuildAbi: StateFlow<InstalledBuildAbi.Kind> = _installedBuildAbi.asStateFlow()

    init {
        refreshAiModelStorage()
        refreshSettingsResetNoticeAfterSettingsLoad()
        refreshInstalledBuildAbi()
    }

    private fun refreshInstalledBuildAbi() {
        viewModelScope.launch {
            val info = appContext.applicationInfo
            val apkPaths = listOfNotNull(info.sourceDir) + info.splitSourceDirs.orEmpty()
            _installedBuildAbi.value = withContext(Dispatchers.IO) { InstalledBuildAbi.read(apkPaths) }
        }
    }

    fun setResolution(v: Resolution) = viewModelScope.launch { repo.updateResolution(v) }
    fun setFrameRate(v: Int) = viewModelScope.launch { repo.updateFrameRate(v) }
    fun setAspectRatio(v: AspectRatio) = viewModelScope.launch { repo.updateAspectRatio(v) }
    fun setAutoSave(v: Boolean) = viewModelScope.launch { repo.updateAutoSave(v) }
    fun setAutoSaveInterval(v: Int) = viewModelScope.launch { repo.updateAutoSaveInterval(v.coerceIn(15, 300)) }
    fun setProxyResolution(v: ProxyResolution) = viewModelScope.launch { repo.updateProxyResolution(v) }
    fun setDefaultCodec(codec: String) = viewModelScope.launch { repo.updateDefaultCodec(codec) }
    fun setProxyEnabled(enabled: Boolean) = viewModelScope.launch { repo.updateProxyEnabled(enabled) }
    fun setEditorMode(mode: String) = viewModelScope.launch { repo.updateEditorMode(mode) }
    fun setHapticEnabled(enabled: Boolean) = viewModelScope.launch { repo.updateHapticEnabled(enabled) }
    fun setShowWaveforms(v: Boolean) = viewModelScope.launch { repo.updateShowWaveforms(v) }
    fun setDefaultTrackHeight(v: Int) = viewModelScope.launch { repo.updateDefaultTrackHeight(v) }
    fun setSnapToBeat(v: Boolean) = viewModelScope.launch { repo.updateSnapToBeat(v) }
    fun setSnapToMarker(v: Boolean) = viewModelScope.launch { repo.updateSnapToMarker(v) }
    fun setThumbnailCacheSize(v: Int) = viewModelScope.launch { repo.updateThumbnailCacheSize(v) }
    fun setThumbnailCacheAutomatic() = viewModelScope.launch { repo.clearThumbnailCacheSize() }
    fun setDefaultExportQuality(v: String) = viewModelScope.launch { repo.updateDefaultExportQuality(v) }
    fun setAiModelWifiOnly(v: Boolean) = viewModelScope.launch { repo.updateAiModelWifiOnly(v) }
    fun setTranscriptionLanguage(code: String) = viewModelScope.launch { repo.updateTranscriptionLanguage(code) }
    fun setIncludeDiagnosticTimelineShape(v: Boolean) =
        viewModelScope.launch { repo.updateIncludeDiagnosticTimelineShape(v) }
    fun setAppearanceMode(v: AppearanceMode) = viewModelScope.launch { repo.updateAppearanceMode(v) }

    /**
     * Grant or revoke consent for Google MediaPipe on-device Tasks (selfie
     * segmentation, smart reframe). Revoking closes any live task and blocks
     * recreation until re-consent. See [MediaPipeUsageGate].
     */
    fun setMediaPipeConsent(granted: Boolean) = viewModelScope.launch {
        if (granted) mediaPipeGate.grantConsent() else mediaPipeGate.revokeConsent()
    }

    /** Disclosure surfaced by the MediaPipe consent row. */
    val mediaPipeDisclosure get() = mediaPipeGate.disclosure

    fun setUpdateCheckEnabled(v: Boolean) = viewModelScope.launch {
        repo.updateUpdateCheckEnabled(v)
        if (!v) {
            // Clear any stale notice the moment the user opts out.
            _updateCheck.value = UpdateCheckUiState()
        }
    }

    /**
     * Run the opt-in passive update check. No-op (other than a feedback
     * message) when the user has not enabled it — the gate is enforced again
     * inside [UpdateChecker] so the network is never touched.
     */
    fun checkForUpdate() {
        if (_updateCheck.value.isChecking) return
        if (!networkAvailable.value) {
            _updateCheck.value = UpdateCheckUiState(
                message = appContext.getString(R.string.settings_update_offline),
                isError = false,
            )
            return
        }
        viewModelScope.launch {
            val enabled = repo.settings.first().updateCheckEnabled
            _updateCheck.update { it.copy(isChecking = true, message = null, isError = false) }
            val result = updateChecker.check(userEnabled = enabled)
            _updateCheck.value = when (result) {
                is UpdateChecker.Result.UpdateAvailable -> UpdateCheckUiState(
                    latestVersion = result.latestVersion,
                    releaseUrl = result.releaseUrl,
                    downloadUrl = result.downloadUrl,
                    asset = result.asset,
                    message = null,
                )
                UpdateChecker.Result.UpToDate -> UpdateCheckUiState(
                    message = appContext.getString(R.string.settings_update_up_to_date)
                )
                UpdateChecker.Result.Unavailable -> UpdateCheckUiState(
                    message = appContext.getString(R.string.settings_update_enable_prompt)
                )
                UpdateChecker.Result.Offline -> UpdateCheckUiState(
                    message = appContext.getString(R.string.settings_update_offline),
                    isError = false,
                )
                is UpdateChecker.Result.Failed -> UpdateCheckUiState(
                    message = appContext.getString(R.string.settings_update_check_failed),
                    isError = true,
                )
            }
        }
    }

    fun dismissUpdateCheckMessage() {
        _updateCheck.update { it.copy(message = null, isError = false) }
    }

    fun refreshAiModelStorage() {
        viewModelScope.launch {
            val (speechBytes, segmentationBytes) = withContext(Dispatchers.IO) {
                whisperEngine.refreshModelState()
                segmentationEngine.refreshModelState()
                val speech = whisperEngine.getModelSizeBytes(WhisperModel.ENGLISH_TINY) to
                    whisperEngine.getModelSizeBytes(WhisperModel.MULTILINGUAL_BASE)
                speech to segmentationEngine.getModelSizeBytes()
            }
            _aiModelStorage.update {
                it.copy(
                    whisperBytes = speechBytes.first,
                    multilingualWhisperBytes = speechBytes.second,
                    segmentationBytes = segmentationBytes
                )
            }
        }
    }

    fun dismissAiModelStorageFeedback() {
        _aiModelStorage.update { it.copy(feedbackMessage = null) }
    }

    fun refreshProjectStorage() {
        viewModelScope.launch {
            val (mediaBytes, proxyBytes) = withContext(Dispatchers.IO) {
                val media = managedMediaDir(appContext).let { dir ->
                    if (dir.isDirectory) dir.walkTopDown().filter { it.isFile }.sumOf { it.length() } else 0L
                }
                val proxy = proxyEngine.getCacheSize()
                media to proxy
            }
            _projectStorage.update {
                it.copy(managedMediaBytes = mediaBytes, proxyCacheBytes = proxyBytes)
            }
        }
    }

    fun clearProxyCache() {
        if (_projectStorage.value.isClearingProxies) return
        _projectStorage.update { it.copy(isClearingProxies = true, feedbackMessage = null) }
        viewModelScope.launch {
            // A throw here used to leave isClearingProxies true forever, so the control
            // stayed busy and the screen could never retry. Reset in finally, and report
            // what the clear actually did instead of announcing success unconditionally.
            var message: String? = null
            try {
                val result = withContext(Dispatchers.IO) { proxyEngine.clearProxies() }
                message = when {
                    result.failed > 0 -> appContext.getString(
                        R.string.settings_proxy_clear_partial_toast,
                        result.deleted,
                        result.deleted + result.failed
                    )
                    result.keptInUse > 0 -> appContext.getString(
                        R.string.settings_proxy_cleared_kept_toast,
                        result.keptInUse
                    )
                    else -> appContext.getString(R.string.settings_proxy_cleared_toast)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                com.novacut.editor.engine.AppLog.w("SettingsViewModel", "proxy cache clear failed", t)
                message = appContext.getString(R.string.settings_proxy_clear_failed_toast)
            } finally {
                val proxyBytes = runCatching {
                    withContext(NonCancellable + Dispatchers.IO) { proxyEngine.getCacheSize() }
                }.getOrElse { _projectStorage.value.proxyCacheBytes }
                _projectStorage.update {
                    it.copy(
                        proxyCacheBytes = proxyBytes,
                        isClearingProxies = false,
                        feedbackMessage = message ?: it.feedbackMessage
                    )
                }
            }
        }
    }

    fun dismissProjectStorageFeedback() {
        _projectStorage.update { it.copy(feedbackMessage = null) }
    }

    fun refreshInstalledPacks() {
        _installedPacks.update { it.copy(isLoading = true) }
        viewModelScope.launch {
            try {
                val packs = installedPackCenter.list()
                _installedPacks.update { it.copy(packs = packs) }
            } finally {
                _installedPacks.update { it.copy(isLoading = false) }
            }
        }
    }

    /** Remove right away through the owning manager; the message offers Undo from its rollback copy. */
    fun removeInstalledPack(pack: InstalledPack) = runInstalledPackAction(pack) {
        if (installedPackCenter.remove(pack)) {
            _installedPacks.update {
                it.copy(
                    message = appContext.getString(R.string.installed_packs_removed_message, pack.name),
                    isError = false,
                    undoPack = pack.takeIf { InstalledPackAction.RESTORE in InstalledPackCenter.supportedActions(pack.type) },
                )
            }
        } else {
            _installedPacks.update {
                it.copy(
                    message = appContext.getString(R.string.installed_packs_remove_failed_message, pack.name),
                    isError = true,
                )
            }
        }
    }

    fun restoreInstalledPack(pack: InstalledPack) = runInstalledPackAction(pack) {
        val restored = installedPackCenter.restore(pack)
        val messageRes = when {
            !restored -> R.string.installed_packs_restore_failed_message
            pack.state == InstalledPackState.ACTIVE -> R.string.installed_packs_restored_previous_message
            else -> R.string.installed_packs_restored_message
        }
        _installedPacks.update {
            it.copy(message = appContext.getString(messageRes, pack.name), isError = !restored)
        }
    }

    fun undoInstalledPackRemoval() {
        val pack = _installedPacks.value.undoPack ?: return
        restoreInstalledPack(pack.copy(state = InstalledPackState.REMOVED))
    }

    fun dismissInstalledPackMessage() {
        _installedPacks.update { it.copy(message = null, isError = false, undoPack = null) }
    }

    private fun runInstalledPackAction(pack: InstalledPack, action: suspend () -> Unit) {
        if (_installedPacks.value.busyPack != null) return
        _installedPacks.update {
            it.copy(busyPack = pack.type to pack.key, message = null, isError = false, undoPack = null)
        }
        viewModelScope.launch {
            try {
                action()
            } finally {
                val packs = withContext(NonCancellable) { installedPackCenter.list() }
                _installedPacks.update { it.copy(packs = packs, busyPack = null) }
            }
        }
    }

    fun setIncludeDiagnosticRawErrorText(v: Boolean) =
        viewModelScope.launch { repo.updateIncludeDiagnosticRawErrorText(v) }

    fun setIncludeDiagnosticHeapDump(v: Boolean) =
        viewModelScope.launch { repo.updateIncludeDiagnosticHeapDump(v) }

    fun exportDiagnosticBundle() {
        if (_diagnosticExport.value.isExporting) return
        viewModelScope.launch {
            _diagnosticExport.update {
                it.copy(isExporting = true, message = null, errorMessage = null)
            }
            try {
                val bundle = diagnosticBundleBuilder.build()
                _diagnosticExport.update {
                    it.copy(
                        isExporting = false,
                        bundle = DiagnosticExportBundleUi(
                            path = bundle.file.absolutePath,
                            fileName = bundle.file.name,
                            sizeBytes = bundle.file.length()
                        ),
                        message = diagnosticExportMessage(
                            timelineShapeRequested = bundle.timelineShapeRequested,
                            timelineShapeIncluded = bundle.timelineShapeIncluded
                        ),
                        errorMessage = null
                    )
                }
            } catch (error: CancellationException) {
                _diagnosticExport.update { it.copy(isExporting = false) }
                throw error
            } catch (error: Exception) {
                _diagnosticExport.update {
                    it.copy(
                        isExporting = false,
                        errorMessage = appContext.getString(R.string.settings_diagnostic_export_create_failed),
                        message = null
                    )
                }
            }
        }
    }

    fun dismissDiagnosticExportMessage() {
        _diagnosticExport.update { it.copy(message = null, errorMessage = null) }
    }

    fun dismissSettingsResetNotice() {
        _settingsResetNotice.value = null
    }

    fun reportDiagnosticShareFailure() {
        _diagnosticExport.update {
            it.copy(
                message = null,
                errorMessage = appContext.getString(R.string.settings_diagnostic_export_share_failed)
            )
        }
    }

    private fun refreshSettingsResetNoticeAfterSettingsLoad() {
        viewModelScope.launch {
            try {
                repo.settings.first()
            } catch (error: CancellationException) {
                throw error
            } catch (e: Exception) {
                com.novacut.editor.engine.AppLog.e("SettingsViewModel", "DataStore read failed, using defaults", e)
            }
            val latest = withContext(Dispatchers.IO) { repo.latestSettingsResetReport() }
            _settingsResetNotice.value = latest?.let {
                SettingsResetNoticeUiState(
                    reportId = it.id,
                    recordedAtEpochMs = it.recordedAtEpochMs,
                )
            }
        }
    }

    private fun diagnosticExportMessage(
        timelineShapeRequested: Boolean,
        timelineShapeIncluded: Boolean
    ): String {
        return when {
            timelineShapeIncluded ->
                appContext.getString(R.string.settings_diagnostic_saved_with_timeline)
            timelineShapeRequested ->
                appContext.getString(R.string.settings_diagnostic_saved_no_timeline)
            else ->
                appContext.getString(R.string.settings_diagnostic_saved_generic)
        }
    }

    fun downloadWhisperModel() = downloadWhisper(WhisperModel.ENGLISH_TINY)

    fun downloadMultilingualWhisperModel() = downloadWhisper(WhisperModel.MULTILINGUAL_BASE)

    private fun AiModelStorageUiState.withSpeechBytes(model: WhisperModel, bytes: Long) = when (model) {
        WhisperModel.ENGLISH_TINY -> copy(whisperBytes = bytes)
        WhisperModel.MULTILINGUAL_BASE -> copy(multilingualWhisperBytes = bytes)
    }

    private fun downloadWhisper(model: WhisperModel) {
        viewModelScope.launch {
            _aiModelStorage.update { it.copy(feedbackMessage = null) }
            val wifiOnly = repo.settings.first().aiModelWifiOnly
            try {
                val success = whisperEngine.downloadModel(model = model, wifiOnly = wifiOnly)
                val bytes = withContext(Dispatchers.IO) { whisperEngine.getModelSizeBytes(model) }
                _aiModelStorage.update {
                    it.withSpeechBytes(model, bytes).copy(
                        feedbackMessage = if (success) {
                            appContext.getString(R.string.settings_whisper_installed_feedback)
                        } else {
                            appContext.getString(R.string.settings_whisper_verify_failed_feedback)
                        }
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _aiModelStorage.update {
                    it.copy(
                        feedbackMessage = when (error) {
                            is ModelDownloadManager.OfflineNetworkException ->
                                appContext.getString(R.string.settings_model_offline)
                            is ModelDownloadManager.MeteredNetworkException ->
                                appContext.getString(R.string.settings_model_wifi_only_feedback)
                            else ->
                                appContext.getString(R.string.settings_whisper_download_failed_feedback)
                        }
                    )
                }
            }
        }
    }

    fun downloadSegmentationModel() {
        viewModelScope.launch {
            _aiModelStorage.update { it.copy(feedbackMessage = null) }
            val wifiOnly = repo.settings.first().aiModelWifiOnly
            try {
                val success = segmentationEngine.downloadModel(wifiOnly = wifiOnly)
                val bytes = withContext(Dispatchers.IO) { segmentationEngine.getModelSizeBytes() }
                _aiModelStorage.update {
                    it.copy(
                        segmentationBytes = bytes,
                        feedbackMessage = if (success) {
                            appContext.getString(R.string.settings_segmentation_installed_feedback)
                        } else {
                            appContext.getString(R.string.settings_segmentation_verify_failed_feedback)
                        }
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _aiModelStorage.update {
                    it.copy(
                        feedbackMessage = when (error) {
                            is ModelDownloadManager.OfflineNetworkException ->
                                appContext.getString(R.string.settings_model_offline)
                            is ModelDownloadManager.MeteredNetworkException ->
                                appContext.getString(R.string.settings_model_wifi_only_feedback)
                            else ->
                                appContext.getString(R.string.settings_segmentation_download_failed_feedback)
                        }
                    )
                }
            }
        }
    }

    fun removeWhisperModel() = removeWhisper(WhisperModel.ENGLISH_TINY)

    fun removeMultilingualWhisperModel() = removeWhisper(WhisperModel.MULTILINGUAL_BASE)

    private fun AiModelStorageUiState.removingSpeech(model: WhisperModel, removing: Boolean) = when (model) {
        WhisperModel.ENGLISH_TINY -> copy(isRemovingWhisper = removing)
        WhisperModel.MULTILINGUAL_BASE -> copy(isRemovingMultilingualWhisper = removing)
    }

    private fun removeWhisper(model: WhisperModel) {
        viewModelScope.launch {
            val before = withContext(Dispatchers.IO) { whisperEngine.getModelSizeBytes(model) }
            _aiModelStorage.update { it.removingSpeech(model, true).copy(feedbackMessage = null) }
            val success = withContext(Dispatchers.IO) {
                runCatching { whisperEngine.deleteModel(model) }.isSuccess
            }
            val after = withContext(Dispatchers.IO) { whisperEngine.getModelSizeBytes(model) }
            _aiModelStorage.update {
                it.withSpeechBytes(model, after).removingSpeech(model, false).copy(
                    feedbackMessage = if (success) {
                        appContext.getString(
                            R.string.settings_whisper_removed_feedback,
                            formatStorageBytes(before - after)
                        )
                    } else {
                        appContext.getString(R.string.settings_whisper_remove_failed_feedback)
                    }
                )
            }
        }
    }

    fun removeSegmentationModel() {
        viewModelScope.launch {
            val before = withContext(Dispatchers.IO) { segmentationEngine.getModelSizeBytes() }
            _aiModelStorage.update { it.copy(isRemovingSegmentation = true, feedbackMessage = null) }
            val success = withContext(Dispatchers.IO) {
                runCatching { segmentationEngine.deleteModel() }.isSuccess
            }
            val after = withContext(Dispatchers.IO) { segmentationEngine.getModelSizeBytes() }
            _aiModelStorage.update {
                it.copy(
                    segmentationBytes = after,
                    isRemovingSegmentation = false,
                    feedbackMessage = if (success) {
                        appContext.getString(
                            R.string.settings_segmentation_removed_feedback,
                            formatStorageBytes(before - after)
                        )
                    } else {
                        appContext.getString(R.string.settings_segmentation_remove_failed_feedback)
                    }
                )
            }
        }
    }
}

fun formatStorageBytes(bytes: Long): String {
    val safeBytes = bytes.coerceAtLeast(0L)
    return when {
        safeBytes < 1024L -> "$safeBytes B"
        safeBytes < 1024L * 1024L -> "${safeBytes / 1024L} KB"
        safeBytes < 1024L * 1024L * 1024L -> {
            val mb = safeBytes / (1024.0 * 1024.0)
            String.format(java.util.Locale.getDefault(), "%.1f MB", mb)
        }
        else -> {
            val gb = safeBytes / (1024.0 * 1024.0 * 1024.0)
            String.format(java.util.Locale.getDefault(), "%.2f GB", gb)
        }
    }
}
