package com.lofiq.feature.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lofiq.core.common.NetworkQualityMonitor
import com.lofiq.core.common.NetworkTransportType
import com.lofiq.core.model.AudioQuality
import com.lofiq.core.update.AppUpdateManager
import com.lofiq.core.update.UpdateInfo
import com.lofiq.data.download.TrackDownloadManager
import com.lofiq.data.repository.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.io.File
import androidx.compose.ui.graphics.Color
import com.lofiq.core.common.AppIconManager
import com.lofiq.core.common.AppIconTheme
import javax.inject.Inject

import com.lofiq.core.model.SeekbarStyle

data class SettingsUiState(
    val audioQuality: AudioQuality = AudioQuality.AUTO,
    val wifiAudioQuality: AudioQuality = AudioQuality.AUTO,
    val mobileAudioQuality: AudioQuality = AudioQuality.AUTO,
    val activeNetworkTransport: NetworkTransportType = NetworkTransportType.NONE,
    val downloadQuality: AudioQuality = AudioQuality.HIGH,
    val downloadWifiOnly: Boolean = false,
    val downloadSafTreeUri: String? = null,
    val downloadFolderLabel: String = "Music/LofiQ (Default)",
    val downloadFolderStatus: com.lofiq.data.download.SafDownloadStorage.SafFolderStatus = com.lofiq.data.download.SafDownloadStorage.SafFolderStatus.NOT_CONFIGURED,
    val crossfadeSeconds: Int = 8,
    val dynamicBackground: Boolean = true,
    val liquidGlassEnabled: Boolean = false,
    val fullScreenArtworkEnabled: Boolean = false,
    val appIconTheme: AppIconTheme = AppIconTheme.PURPLE,
    val customBrandColorHex: String? = null,
    val seekbarStyle: SeekbarStyle = SeekbarStyle.LOFIQ_WAVE,
    val performanceModeEnabled: Boolean = false,
    val downloadedCount: Int = 0,
    val downloadedBytes: Long = 0L,
    val isDeletingDownloads: Boolean = false,
    val cacheClearedMessage: String? = null,
    val isCheckingUpdate: Boolean = false,
    val isDownloadingUpdate: Boolean = false,
    val downloadProgress: Float = 0f,
    val updateInfo: UpdateInfo? = null,
    val updateError: String? = null,
    val isUpToDate: Boolean = false
) {
    val activeBrandColor: Color
        get() = com.lofiq.ui.theme.AccentWhite
}

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val appIconManager: AppIconManager,
    val appUpdateManager: AppUpdateManager,
    private val trackDownloadManager: TrackDownloadManager,
    private val networkQualityMonitor: NetworkQualityMonitor
) : ViewModel() {

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _storageState = MutableStateFlow(StorageStateHolder())
    private val _updateState = MutableStateFlow(
        UpdateStateHolder()
    )

    private data class StorageStateHolder(
        val downloadedCount: Int = 0,
        val downloadedBytes: Long = 0L,
        val isDeletingDownloads: Boolean = false
    )

    private data class NetworkSettingsPack(
        val legacyQuality: AudioQuality,
        val wifiQuality: AudioQuality,
        val mobileQuality: AudioQuality,
        val activeTransport: NetworkTransportType
    )

    data class UpdateStateHolder(
        val isChecking: Boolean = false,
        val isDownloading: Boolean = false,
        val downloadProgress: Float = 0f,
        val updateInfo: UpdateInfo? = null,
        val updateError: String? = null,
        val isUpToDate: Boolean = false
    )

    private data class VisualSettingsPack(
        val iconTheme: AppIconTheme,
        val customHex: String?,
        val seekStyle: SeekbarStyle,
        val performanceMode: Boolean,
        val crossfadeSec: Int
    )

    private data class DownloadSettingsPack(
        val quality: AudioQuality,
        val wifiOnly: Boolean,
        val safTreeUri: String?
    )

    val uiState: StateFlow<SettingsUiState> = combine(
        combine(
            combine(
                settingsRepository.audioQuality,
                settingsRepository.wifiAudioQuality,
                settingsRepository.mobileAudioQuality,
                networkQualityMonitor.observeActiveTransport()
            ) { legacyQ, wifiQ, mobileQ, transport ->
                NetworkSettingsPack(legacyQ, wifiQ, mobileQ, transport)
            },
            settingsRepository.dynamicBackground,
            settingsRepository.liquidGlassEnabled,
            settingsRepository.fullScreenArtworkEnabled,
            combine(
                settingsRepository.appIconTheme,
                settingsRepository.customBrandColor,
                settingsRepository.seekbarStyle,
                settingsRepository.performanceModeEnabled,
                settingsRepository.crossfadeDurationSec
            ) { iconTheme, customHex, seekStyle, perfMode, crossfade ->
                VisualSettingsPack(iconTheme, customHex, seekStyle, perfMode, crossfade)
            }
        ) { netPack, dynamicBg, liquidGlass, fullScreenArtwork, pack ->
            SettingsUiState(
                audioQuality = netPack.legacyQuality,
                wifiAudioQuality = netPack.wifiQuality,
                mobileAudioQuality = netPack.mobileQuality,
                activeNetworkTransport = netPack.activeTransport,
                crossfadeSeconds = pack.crossfadeSec,
                dynamicBackground = dynamicBg,
                liquidGlassEnabled = liquidGlass,
                fullScreenArtworkEnabled = fullScreenArtwork,
                appIconTheme = pack.iconTheme,
                customBrandColorHex = pack.customHex,
                seekbarStyle = pack.seekStyle,
                performanceModeEnabled = pack.performanceMode
            )
        },
        combine(
            settingsRepository.downloadQuality,
            settingsRepository.downloadWifiOnly,
            settingsRepository.downloadSafTreeUri
        ) { dlQuality, dlWifiOnly, dlSafUri ->
            DownloadSettingsPack(dlQuality, dlWifiOnly, dlSafUri)
        },
        _storageState,
        _updateState
    ) { baseState, dlPack, storageState, updateState ->
        val folderDescriptor = com.lofiq.data.download.SafDownloadStorage.inspectSafFolder(context, dlPack.safTreeUri)
        baseState.copy(
            downloadQuality = dlPack.quality,
            downloadWifiOnly = dlPack.wifiOnly,
            downloadSafTreeUri = dlPack.safTreeUri,
            downloadFolderLabel = folderDescriptor.displayLabel,
            downloadFolderStatus = folderDescriptor.status,
            downloadedCount = storageState.downloadedCount,
            downloadedBytes = storageState.downloadedBytes,
            isDeletingDownloads = storageState.isDeletingDownloads,
            isCheckingUpdate = updateState.isChecking,
            isDownloadingUpdate = updateState.isDownloading,
            downloadProgress = updateState.downloadProgress,
            updateInfo = updateState.updateInfo,
            updateError = updateState.updateError,
            isUpToDate = updateState.isUpToDate
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = SettingsUiState()
    )

    val festiveThemeEnabled: StateFlow<Boolean> = settingsRepository.festiveThemeEnabled
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = true
        )

    val dismissedFestiveEventId: StateFlow<String?> = settingsRepository.dismissedFestiveEventId
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = null
        )

    val currentLauncherIcon: AppIconTheme
        get() = appIconManager.getCurrentActiveIconTheme()

    fun setSeekbarStyle(style: SeekbarStyle) {
        viewModelScope.launch {
            settingsRepository.setSeekbarStyle(style)
        }
    }

    fun setInAppTheme(theme: AppIconTheme) {
        viewModelScope.launch {
            settingsRepository.setCustomBrandColor(theme.hexCode)
            settingsRepository.setAppIconTheme(theme)
        }
    }

    fun applyLauncherIcon(theme: AppIconTheme) {
        viewModelScope.launch {
            settingsRepository.setCustomBrandColor(theme.hexCode)
            settingsRepository.setAppIconTheme(theme)
            appIconManager.setAppIcon(theme, killProcessAfter = true)
        }
    }

    fun setAppIconTheme(theme: AppIconTheme) {
        setInAppTheme(theme)
    }

    fun setCustomBrandColor(color: Color) {
        val r = (color.red * 255).toInt().coerceIn(0, 255)
        val g = (color.green * 255).toInt().coerceIn(0, 255)
        val b = (color.blue * 255).toInt().coerceIn(0, 255)
        val hex = String.format("#%02X%02X%02X", r, g, b)
        val nearestAlias = AppIconTheme.findNearestAlias(color)
        viewModelScope.launch {
            settingsRepository.setCustomBrandColor(hex)
            settingsRepository.setAppIconTheme(nearestAlias)
        }
    }

    fun applyCustomColorAndRestart(color: Color) {
        val r = (color.red * 255).toInt().coerceIn(0, 255)
        val g = (color.green * 255).toInt().coerceIn(0, 255)
        val b = (color.blue * 255).toInt().coerceIn(0, 255)
        val hex = String.format("#%02X%02X%02X", r, g, b)
        val nearestAlias = AppIconTheme.findNearestAlias(color)
        viewModelScope.launch {
            settingsRepository.setCustomBrandColor(hex)
            settingsRepository.setAppIconTheme(nearestAlias)
            appIconManager.setAppIcon(nearestAlias, killProcessAfter = true)
        }
    }

    init {
        refreshStorageStats()
        viewModelScope.launch {
            runCatching {
                trackDownloadManager.storageStats.collect { stats ->
                    _storageState.update {
                        it.copy(downloadedCount = stats.count, downloadedBytes = stats.totalBytes)
                    }
                }
            }
        }
    }

    fun setAudioQuality(quality: AudioQuality) {
        viewModelScope.launch {
            settingsRepository.setAudioQuality(quality)
        }
    }

    fun setWifiAudioQuality(quality: AudioQuality) {
        viewModelScope.launch {
            settingsRepository.setWifiAudioQuality(quality)
        }
    }

    fun setMobileAudioQuality(quality: AudioQuality) {
        viewModelScope.launch {
            settingsRepository.setMobileAudioQuality(quality)
        }
    }

    fun setDownloadQuality(quality: AudioQuality) {
        viewModelScope.launch {
            settingsRepository.setDownloadQuality(quality)
        }
    }

    fun setDownloadWifiOnly(wifiOnly: Boolean) {
        viewModelScope.launch {
            settingsRepository.setDownloadWifiOnly(wifiOnly)
        }
    }

    fun setDownloadSafTreeUri(uriString: String?) {
        viewModelScope.launch {
            settingsRepository.setDownloadSafTreeUri(uriString)
        }
    }

    fun clearDownloadSafTreeUri() {
        viewModelScope.launch {
            val previous = uiState.value.downloadSafTreeUri
            com.lofiq.data.download.SafDownloadStorage.releasePersistableTreePermission(context, previous)
            settingsRepository.setDownloadSafTreeUri(null)
        }
    }

    fun refreshStorageStats() {
        viewModelScope.launch {
            trackDownloadManager.reconcileDownloadsSync()
            val stats = trackDownloadManager.getDownloadedStorageStats()
            _storageState.update {
                it.copy(downloadedCount = stats.count, downloadedBytes = stats.totalBytes)
            }
        }
    }

    fun deleteAllDownloads(onComplete: (Int) -> Unit = {}) {
        viewModelScope.launch {
            _storageState.update { it.copy(isDeletingDownloads = true) }
            val removed = trackDownloadManager.deleteAllDownloads()
            val stats = trackDownloadManager.getDownloadedStorageStats()
            _storageState.update {
                it.copy(
                    downloadedCount = stats.count,
                    downloadedBytes = stats.totalBytes,
                    isDeletingDownloads = false
                )
            }
            onComplete(removed)
        }
    }

    fun setCrossfadeSeconds(seconds: Int) {
        viewModelScope.launch {
            settingsRepository.setCrossfadeDurationSec(seconds)
        }
    }

    fun setDynamicBackground(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setDynamicBackground(enabled)
        }
    }

    fun setLiquidGlassEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setLiquidGlassEnabled(enabled)
        }
    }

    fun setFullScreenArtworkEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setFullScreenArtworkEnabled(enabled)
        }
    }

    fun setPerformanceModeEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setPerformanceModeEnabled(enabled)
        }
    }

    fun setFestiveThemeEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setFestiveThemeEnabled(enabled)
        }
    }

    fun dismissFestiveBanner(eventId: String) {
        if (eventId.isBlank()) return
        viewModelScope.launch {
            settingsRepository.setDismissedFestiveEventId(eventId)
        }
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun clearSearchQuery() {
        _searchQuery.value = ""
    }

    fun clearCache() {
        viewModelScope.launch {
            settingsRepository.clearCache()
        }
    }

    fun checkForUpdates() {
        viewModelScope.launch {
            val token = runCatching { networkQualityMonitor.connectivityToken() }.getOrDefault("")
            val isOnline = if (token.isEmpty()) true else {
                token == com.lofiq.core.common.NetworkConnectivityStatus.ONLINE.name ||
                    token == com.lofiq.core.common.NetworkConnectivityStatus.RECONNECTED.name
            }
            if (!isOnline) {
                _updateState.update {
                    it.copy(
                        isChecking = false,
                        updateError = "You're offline. Connect to Wi-Fi or mobile data to check for updates.",
                        isUpToDate = false
                    )
                }
                return@launch
            }
            _updateState.update { it.copy(isChecking = true, updateError = null, isUpToDate = false) }
            val result = appUpdateManager.checkForUpdate(context)
            result.onSuccess { info ->
                if (info.hasUpdate) {
                    _updateState.update { it.copy(isChecking = false, updateInfo = info, isUpToDate = false) }
                    appUpdateManager.showUpdateAvailableNotification(context, info)
                } else {
                    _updateState.update { it.copy(isChecking = false, updateInfo = null, isUpToDate = true) }
                    appUpdateManager.dismissUpdateNotification(context)
                }
            }.onFailure { error ->
                _updateState.update {
                    it.copy(
                        isChecking = false,
                        updateError = error.localizedMessage ?: "Failed to check for updates",
                        isUpToDate = false
                    )
                }
            }
        }
    }

    fun dismissUpdateDialog() {
        _updateState.update { it.copy(updateInfo = null, isUpToDate = false, updateError = null) }
    }

    fun downloadAndInstallUpdate(context: Context, updateInfo: UpdateInfo) {
        viewModelScope.launch {
            _updateState.update { it.copy(isDownloading = true, downloadProgress = 0f) }
            val result = appUpdateManager.downloadApk(
                context = context,
                apkUrl = updateInfo.apkUrl,
                expectedChecksum = updateInfo.checksum,
                endpointType = updateInfo.resolvedEndpoint
            ) { progress ->
                _updateState.update { it.copy(downloadProgress = progress) }
            }
            result.onSuccess { file ->
                _updateState.update { it.copy(isDownloading = false, updateInfo = null) }
                appUpdateManager.dismissUpdateNotification(context)
                appUpdateManager.clearDismissedUpdate(context)
                val installResult = appUpdateManager.installApk(context, file)
                if (installResult.isFailure) {
                    _updateState.update {
                        it.copy(
                            updateError = installResult.exceptionOrNull()?.message ?: "Installation aborted"
                        )
                    }
                }
            }.onFailure { error ->
                _updateState.update {
                    it.copy(
                        isDownloading = false,
                        updateError = "Download failed: ${error.localizedMessage}"
                    )
                }
            }
        }
    }
}
