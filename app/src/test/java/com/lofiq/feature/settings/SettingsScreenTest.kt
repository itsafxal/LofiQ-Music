package com.lofiq.feature.settings

import android.content.Context
import com.lofiq.core.common.AppIconManager
import com.lofiq.core.common.AppIconTheme
import com.lofiq.core.common.NetworkQualityMonitor
import com.lofiq.core.common.NetworkTransportType
import com.lofiq.core.datastore.migrateNetworkAudioQuality
import com.lofiq.core.model.AudioQuality
import com.lofiq.core.model.SeekbarStyle
import com.lofiq.core.update.AppUpdateManager
import com.lofiq.data.download.DownloadStorageStats
import com.lofiq.data.download.TrackDownloadManager
import com.lofiq.data.repository.SettingsRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsScreenTest {

    private val testDispatcher = StandardTestDispatcher()

    private fun sampleSnapshot(
        isYouTubeConnected: Boolean = false,
        youtubeName: String? = null,
        isSpotifyConnected: Boolean = false,
        spotifyName: String? = null,
        isLiquidGlassEnabled: Boolean = true,
        isFullScreenArtworkEnabled: Boolean = false,
        isDynamicAmbienceEnabled: Boolean = true,
        isSeamlessPlayEnabled: Boolean = true,
        performanceModeSummary: String = "Glass",
        wifiAudioQuality: AudioQuality = AudioQuality.AUTO,
        mobileAudioQuality: AudioQuality = AudioQuality.AUTO,
        activeTransport: NetworkTransportType = NetworkTransportType.NONE,
        downloadedCount: Int = 0,
        downloadedBytes: Long = 0L,
        isClearingCache: Boolean = false,
        isDeletingDownloads: Boolean = false,
        installedVersionText: String = "v1.3.0 (1300)",
        updateStatusText: String = "Check for new versions"
    ) = SettingsCatalogSnapshot(
        isYouTubeConnected = isYouTubeConnected,
        youtubeName = youtubeName,
        isSpotifyConnected = isSpotifyConnected,
        spotifyName = spotifyName,
        isLiquidGlassEnabled = isLiquidGlassEnabled,
        isFullScreenArtworkEnabled = isFullScreenArtworkEnabled,
        isDynamicAmbienceEnabled = isDynamicAmbienceEnabled,
        isSeamlessPlayEnabled = isSeamlessPlayEnabled,
        performanceModeSummary = performanceModeSummary,
        wifiAudioQuality = wifiAudioQuality,
        mobileAudioQuality = mobileAudioQuality,
        activeTransport = activeTransport,
        downloadedCount = downloadedCount,
        downloadedBytes = downloadedBytes,
        isClearingCache = isClearingCache,
        isDeletingDownloads = isDeletingDownloads,
        installedVersionText = installedVersionText,
        updateStatusText = updateStatusText
    )

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `primary categories match exact five-category structure and order`() {
        assertEquals(
            listOf(
                SettingsCategory.ACCOUNTS,
                SettingsCategory.PLAYER_UI,
                SettingsCategory.NETWORK,
                SettingsCategory.STORAGE,
                SettingsCategory.SYSTEM_ABOUT
            ),
            SettingsCategory.entries
        )
        assertEquals(
            listOf(
                "Accounts" to "YouTube Music, Spotify",
                "Player & UI" to "Appearance, playback and audio",
                "Network" to "Wi-Fi, mobile data and streaming quality",
                "Storage" to "Local music, cache and downloads",
                "System, About & Updates" to "Version, updates and developer credits"
            ),
            SettingsCategory.entries.map { it.title to it.subtitle }
        )
    }

    @Test
    fun `catalog distributes all sections cleanly without promotional upsell items`() {
        val sections = buildSettingsCatalog(sampleSnapshot())
        val allTitles = sections.flatMap { it.entries }.map { it.title }
        assertTrue(allTitles.none { it.contains("Listener", ignoreCase = true) || it.contains("Subscribe", ignoreCase = true) })

        val accountIds = getCategorySections(sections, SettingsCategory.ACCOUNTS)
            .flatMap { it.entries }
            .map { it.id }
        assertEquals(listOf(SettingsItemId.YOUTUBE_ACCOUNT, SettingsItemId.SPOTIFY_ACCOUNT), accountIds)

        val playerUiIds = getCategorySections(sections, SettingsCategory.PLAYER_UI)
            .flatMap { it.entries }
            .map { it.id }
        assertEquals(
            listOf(
                SettingsItemId.APP_ICON_AND_COLOR,
                SettingsItemId.FULL_SCREEN_ARTWORK,
                SettingsItemId.SEEKBAR_STYLE,
                SettingsItemId.LIQUID_GLASS,
                SettingsItemId.DYNAMIC_AMBIENCE,
                SettingsItemId.PERFORMANCE_MODE,
                SettingsItemId.EQUALIZER,
                SettingsItemId.SEAMLESS_PLAY,
                SettingsItemId.MUSIC_PREFERENCES
            ),
            playerUiIds
        )

        val networkIds = getCategorySections(sections, SettingsCategory.NETWORK)
            .flatMap { it.entries }
            .map { it.id }
        assertEquals(
            listOf(SettingsItemId.WIFI_STREAMING_QUALITY, SettingsItemId.MOBILE_DATA_STREAMING_QUALITY),
            networkIds
        )

        val storageIds = getCategorySections(sections, SettingsCategory.STORAGE)
            .flatMap { it.entries }
            .map { it.id }
        assertEquals(
            listOf(
                SettingsItemId.LOCAL_MUSIC,
                SettingsItemId.DOWNLOAD_QUALITY,
                SettingsItemId.DOWNLOAD_WIFI_ONLY,
                SettingsItemId.DOWNLOAD_FOLDER,
                SettingsItemId.CLEAR_CACHE,
                SettingsItemId.DELETE_DOWNLOADS
            ),
            storageIds
        )

        val systemIds = getCategorySections(sections, SettingsCategory.SYSTEM_ABOUT)
            .flatMap { it.entries }
            .map { it.id }
        assertEquals(
            listOf(
                SettingsItemId.CHECK_FOR_UPDATES,
                SettingsItemId.APPLICATION_INFO,
                SettingsItemId.DEVELOPER_CREDITS
            ),
            systemIds
        )
    }

    @Test
    fun `catalog shows connected account names and downloaded storage summary`() {
        val snapshot = sampleSnapshot(
            isYouTubeConnected = true,
            youtubeName = "Afsal",
            isSpotifyConnected = true,
            spotifyName = "Spotify User",
            downloadedCount = 4,
            downloadedBytes = 12L * 1024L * 1024L
        )

        val sections = buildSettingsCatalog(snapshot)
        val accounts = getCategorySections(sections, SettingsCategory.ACCOUNTS).flatMap { it.entries }
        assertEquals("Afsal", accounts.first { it.id == SettingsItemId.YOUTUBE_ACCOUNT }.subtitle)
        assertEquals("Spotify User", accounts.first { it.id == SettingsItemId.SPOTIFY_ACCOUNT }.subtitle)

        val storage = getCategorySections(sections, SettingsCategory.STORAGE).flatMap { it.entries }
        val downloadsEntry = storage.first { it.id == SettingsItemId.DELETE_DOWNLOADS }
        assertEquals("4 songs • 12.0 MB", downloadsEntry.subtitle)
    }

    @Test
    fun `search filter finds items across all moved categories case-insensitively`() {
        val sections = buildSettingsCatalog(
            sampleSnapshot(
                wifiAudioQuality = AudioQuality.HIGH,
                mobileAudioQuality = AudioQuality.DATA_SAVER
            )
        )

        val eqResults = filterSettingsSections(sections, "bass")
        assertEquals(listOf(SettingsItemId.EQUALIZER), eqResults.flatMap { it.entries }.map { it.id })

        val spotifyResults = filterSettingsSections(sections, "SPOTIFY")
        assertEquals(listOf(SettingsItemId.SPOTIFY_ACCOUNT), spotifyResults.flatMap { it.entries }.map { it.id })

        val wifiResults = filterSettingsSections(sections, "wi-fi")
        assertEquals(
            listOf(SettingsItemId.WIFI_STREAMING_QUALITY, SettingsItemId.DOWNLOAD_WIFI_ONLY),
            wifiResults.flatMap { it.entries }.map { it.id }
        )

        val mobileResults = filterSettingsSections(sections, "mobile data")
        assertEquals(
            listOf(SettingsItemId.MOBILE_DATA_STREAMING_QUALITY, SettingsItemId.DOWNLOAD_WIFI_ONLY),
            mobileResults.flatMap { it.entries }.map { it.id }
        )

        val downloadsResults = filterSettingsSections(sections, "downloads")
        assertTrue(downloadsResults.flatMap { it.entries }.map { it.id }.containsAll(
            listOf(
                SettingsItemId.DOWNLOAD_QUALITY,
                SettingsItemId.DOWNLOAD_WIFI_ONLY,
                SettingsItemId.DOWNLOAD_FOLDER,
                SettingsItemId.DELETE_DOWNLOADS
            )
        ))

        val cacheResults = filterSettingsSections(sections, "clear cache")
        assertEquals(listOf(SettingsItemId.CLEAR_CACHE), cacheResults.flatMap { it.entries }.map { it.id })

        val versionResults = filterSettingsSections(sections, "version").flatMap { it.entries }.map { it.id }
        assertTrue(versionResults.contains(SettingsItemId.APPLICATION_INFO))

        val appInfoResults = filterSettingsSections(sections, "application information")
        assertEquals(listOf(SettingsItemId.APPLICATION_INFO), appInfoResults.flatMap { it.entries }.map { it.id })
    }

    @Test
    fun `search filter returns empty list when no setting matches query`() {
        val sections = buildSettingsCatalog(sampleSnapshot())
        val results = filterSettingsSections(sections, "nonexistent_setting_xyz")
        assertTrue(results.isEmpty())
    }

    @Test
    fun `formatStorageSize and shortQualityLabel format display labels accurately`() {
        assertEquals("0 MB", formatStorageSize(0L))
        assertEquals("512 KB", formatStorageSize(512L * 1024L))
        assertEquals("24.5 MB", formatStorageSize((24.5 * 1024 * 1024).toLong()))
        assertEquals("1.50 GB", formatStorageSize((1.5 * 1024 * 1024 * 1024).toLong()))

        assertEquals("Auto", shortQualityLabel(AudioQuality.AUTO))
        assertEquals("High", shortQualityLabel(AudioQuality.HIGH))
        assertEquals("Standard", shortQualityLabel(AudioQuality.STANDARD))
        assertEquals("Data Saver", shortQualityLabel(AudioQuality.DATA_SAVER))
    }

    @Test
    fun `migrateNetworkAudioQuality falls back to legacy quality until explicitly overridden`() {
        assertEquals(AudioQuality.HIGH, migrateNetworkAudioQuality(specificRaw = null, legacyRaw = "HIGH"))
        assertEquals(AudioQuality.DATA_SAVER, migrateNetworkAudioQuality(specificRaw = "DATA_SAVER", legacyRaw = "HIGH"))
        assertEquals(AudioQuality.AUTO, migrateNetworkAudioQuality(specificRaw = "INVALID", legacyRaw = "UNKNOWN"))
    }

    @Test
    fun `NetworkQualityMonitor resolves independent Wi-Fi and Mobile Data preferences`() {
        val monitor = spyk(NetworkQualityMonitor(mockk<Context>(relaxed = true)))
        every { monitor.determineNetworkQuality() } returns AudioQuality.STANDARD

        assertEquals(
            AudioQuality.HIGH,
            monitor.getEffectiveQuality(
                wifiPreference = AudioQuality.HIGH,
                mobilePreference = AudioQuality.DATA_SAVER,
                activeTransport = NetworkTransportType.WIFI
            )
        )
        assertEquals(
            AudioQuality.DATA_SAVER,
            monitor.getEffectiveQuality(
                wifiPreference = AudioQuality.HIGH,
                mobilePreference = AudioQuality.DATA_SAVER,
                activeTransport = NetworkTransportType.MOBILE_DATA
            )
        )
        assertEquals(
            AudioQuality.STANDARD,
            monitor.getEffectiveQuality(
                wifiPreference = AudioQuality.AUTO,
                mobilePreference = AudioQuality.HIGH,
                activeTransport = NetworkTransportType.WIFI
            )
        )
    }

    @Test
    fun `SettingsViewModel updates independent network qualities, search query, storage stats, and deletions`() = runTest {
        val context = mockk<Context>(relaxed = true)
        val audioQualityFlow = MutableStateFlow(AudioQuality.AUTO)
        val wifiQualityFlow = MutableStateFlow(AudioQuality.AUTO)
        val mobileQualityFlow = MutableStateFlow(AudioQuality.AUTO)
        val dynamicBgFlow = MutableStateFlow(true)
        val liquidGlassFlow = MutableStateFlow(true)
        val fullScreenArtFlow = MutableStateFlow(false)
        val appIconFlow = MutableStateFlow(AppIconTheme.PURPLE)
        val customBrandFlow = MutableStateFlow<String?>(null)
        val seekbarFlow = MutableStateFlow(SeekbarStyle.LOFIQ_WAVE)
        val performanceFlow = MutableStateFlow(false)
        val crossfadeFlow = MutableStateFlow(8)
        val transportFlow = MutableStateFlow(NetworkTransportType.WIFI)
        val dlQualityFlow = MutableStateFlow(AudioQuality.HIGH)
        val dlWifiOnlyFlow = MutableStateFlow(false)
        val dlSafUriFlow = MutableStateFlow<String?>(null)

        val settingsRepository = mockk<SettingsRepository>(relaxed = true) {
            every { audioQuality } returns audioQualityFlow
            every { wifiAudioQuality } returns wifiQualityFlow
            every { mobileAudioQuality } returns mobileQualityFlow
            every { downloadQuality } returns dlQualityFlow
            every { downloadWifiOnly } returns dlWifiOnlyFlow
            every { downloadSafTreeUri } returns dlSafUriFlow
            every { dynamicBackground } returns dynamicBgFlow
            every { liquidGlassEnabled } returns liquidGlassFlow
            every { fullScreenArtworkEnabled } returns fullScreenArtFlow
            every { appIconTheme } returns appIconFlow
            every { customBrandColor } returns customBrandFlow
            every { seekbarStyle } returns seekbarFlow
            every { performanceModeEnabled } returns performanceFlow
            every { crossfadeDurationSec } returns crossfadeFlow
            coEvery { setAudioQuality(any()) } answers {
                audioQualityFlow.value = firstArg()
            }
            coEvery { setWifiAudioQuality(any()) } answers {
                wifiQualityFlow.value = firstArg()
            }
            coEvery { setMobileAudioQuality(any()) } answers {
                mobileQualityFlow.value = firstArg()
            }
            coEvery { setLiquidGlassEnabled(any()) } answers {
                liquidGlassFlow.value = firstArg()
            }
            coEvery { setPerformanceModeEnabled(any()) } answers {
                performanceFlow.value = firstArg()
            }
            coEvery { setDynamicBackground(any()) } answers {
                dynamicBgFlow.value = firstArg()
            }
            coEvery { setDownloadQuality(any()) } answers {
                dlQualityFlow.value = firstArg()
            }
            coEvery { setDownloadWifiOnly(any()) } answers {
                dlWifiOnlyFlow.value = firstArg()
            }
            coEvery { setDownloadSafTreeUri(any()) } answers {
                dlSafUriFlow.value = firstArg()
            }
            coEvery { clearCache() } returns Unit
        }

        val appIconManager = mockk<AppIconManager>(relaxed = true)
        val appUpdateManager = mockk<AppUpdateManager>(relaxed = true)
        var currentStats = DownloadStorageStats(count = 3, totalBytes = 9_437_184L)
        val trackDownloadManager = mockk<TrackDownloadManager>(relaxed = true) {
            coEvery { getDownloadedStorageStats() } answers { currentStats }
            coEvery { deleteAllDownloads() } answers {
                val removed = currentStats.count
                currentStats = DownloadStorageStats(count = 0, totalBytes = 0L)
                removed
            }
        }
        val networkQualityMonitor = mockk<NetworkQualityMonitor>(relaxed = true) {
            every { getActiveTransport() } returns NetworkTransportType.WIFI
            every { observeActiveTransport() } returns transportFlow
        }

        val viewModel = SettingsViewModel(
            context = context,
            settingsRepository = settingsRepository,
            appIconManager = appIconManager,
            appUpdateManager = appUpdateManager,
            trackDownloadManager = trackDownloadManager,
            networkQualityMonitor = networkQualityMonitor
        )
        val collectorJob = backgroundScope.launch {
            viewModel.uiState.collect {}
        }
        advanceUntilIdle()

        viewModel.setSearchQuery("spotify")
        assertEquals("spotify", viewModel.searchQuery.first())

        viewModel.clearSearchQuery()
        assertEquals("", viewModel.searchQuery.first())

        viewModel.setWifiAudioQuality(AudioQuality.HIGH)
        viewModel.setMobileAudioQuality(AudioQuality.DATA_SAVER)
        viewModel.setDownloadQuality(AudioQuality.STANDARD)
        viewModel.setDownloadWifiOnly(true)
        viewModel.setLiquidGlassEnabled(false)
        viewModel.clearCache()
        advanceUntilIdle()

        assertEquals(AudioQuality.HIGH, viewModel.uiState.value.wifiAudioQuality)
        assertEquals(AudioQuality.DATA_SAVER, viewModel.uiState.value.mobileAudioQuality)
        assertEquals(AudioQuality.STANDARD, viewModel.uiState.value.downloadQuality)
        assertTrue(viewModel.uiState.value.downloadWifiOnly)
        assertEquals(NetworkTransportType.WIFI, viewModel.uiState.value.activeNetworkTransport)
        assertFalse(viewModel.uiState.value.liquidGlassEnabled)
        assertEquals(3, viewModel.uiState.value.downloadedCount)
        assertEquals(9_437_184L, viewModel.uiState.value.downloadedBytes)

        var deletedResult = -1
        viewModel.deleteAllDownloads { deletedResult = it }
        advanceUntilIdle()

        assertEquals(3, deletedResult)
        assertEquals(0, viewModel.uiState.value.downloadedCount)
        assertEquals(0L, viewModel.uiState.value.downloadedBytes)
        coVerify(exactly = 1) { settingsRepository.clearCache() }
        coVerify(exactly = 1) { trackDownloadManager.deleteAllDownloads() }
        collectorJob.cancel()
    }

    @Test
    fun `consolidated appearance settings default Full Screen Artwork OFF and eliminate duplicate overview entry`() = runTest {
        assertFalse(SettingsUiState().fullScreenArtworkEnabled)
        assertFalse(SettingsCatalogSnapshot().isFullScreenArtworkEnabled)

        val sections = buildSettingsCatalog(sampleSnapshot())
        val allEntries = sections.flatMap { it.entries }
        assertTrue(allEntries.none { it.title.equals("Appearance & Themes", ignoreCase = true) })
        assertEquals(allEntries.size, allEntries.map { it.id }.distinct().size)

        val appearanceSection = sections.first { it.id == "player_ui_appearance" }
        assertEquals(
            listOf(
                SettingsItemId.APP_ICON_AND_COLOR,
                SettingsItemId.FULL_SCREEN_ARTWORK,
                SettingsItemId.SEEKBAR_STYLE,
                SettingsItemId.LIQUID_GLASS,
                SettingsItemId.DYNAMIC_AMBIENCE,
                SettingsItemId.PERFORMANCE_MODE
            ),
            appearanceSection.entries.map { it.id }
        )

        val fullArtSearch = filterSettingsSections(sections, "Full Screen Artwork")
            .flatMap { it.entries }
            .map { it.id }
        assertEquals(listOf(SettingsItemId.FULL_SCREEN_ARTWORK), fullArtSearch)

        val appIconSearch = filterSettingsSections(sections, "App Icon & Color")
            .flatMap { it.entries }
            .map { it.id }
        assertEquals(listOf(SettingsItemId.APP_ICON_AND_COLOR), appIconSearch)

        // Preserves explicit user preference TRUE from repository
        val settingsRepository = mockk<SettingsRepository>(relaxed = true) {
            every { audioQuality } returns MutableStateFlow(AudioQuality.AUTO)
            every { wifiAudioQuality } returns MutableStateFlow(AudioQuality.AUTO)
            every { mobileAudioQuality } returns MutableStateFlow(AudioQuality.AUTO)
            every { downloadQuality } returns MutableStateFlow(AudioQuality.HIGH)
            every { downloadWifiOnly } returns MutableStateFlow(false)
            every { downloadSafTreeUri } returns MutableStateFlow(null)
            every { dynamicBackground } returns MutableStateFlow(true)
            every { liquidGlassEnabled } returns MutableStateFlow(true)
            every { fullScreenArtworkEnabled } returns MutableStateFlow(true)
            every { appIconTheme } returns MutableStateFlow(AppIconTheme.PURPLE)
            every { customBrandColor } returns MutableStateFlow(null)
            every { seekbarStyle } returns MutableStateFlow(SeekbarStyle.LOFIQ_WAVE)
            every { performanceModeEnabled } returns MutableStateFlow(false)
            every { crossfadeDurationSec } returns MutableStateFlow(8)
        }
        val viewModel = SettingsViewModel(
            context = mockk(relaxed = true),
            settingsRepository = settingsRepository,
            appIconManager = mockk(relaxed = true),
            appUpdateManager = mockk(relaxed = true),
            trackDownloadManager = mockk(relaxed = true),
            networkQualityMonitor = mockk(relaxed = true) {
                every { getActiveTransport() } returns NetworkTransportType.WIFI
                every { observeActiveTransport() } returns MutableStateFlow(NetworkTransportType.WIFI)
            }
        )
        val job = backgroundScope.launch { viewModel.uiState.collect {} }
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.fullScreenArtworkEnabled)

        viewModel.setFullScreenArtworkEnabled(false)
        advanceUntilIdle()
        coVerify(exactly = 1) { settingsRepository.setFullScreenArtworkEnabled(false) }
        job.cancel()
    }
}
