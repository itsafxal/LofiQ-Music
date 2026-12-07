package com.lofiq.feature.search

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.lofiq.core.common.ConnectivityState
import com.lofiq.core.common.NetworkConnectivityStatus
import com.lofiq.core.common.NetworkQualityMonitor
import com.lofiq.core.model.Song
import com.lofiq.data.repository.LibraryRepository
import com.lofiq.data.repository.MusicRepository
import com.lofiq.data.repository.SearchHistoryRepository
import com.lofiq.playback.engine.PlaybackEngine
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class SearchOfflineRecoveryTest {

    private val testDispatcher = StandardTestDispatcher()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private lateinit var tempDir: File
    private lateinit var musicRepository: MusicRepository
    private lateinit var libraryRepository: LibraryRepository
    private lateinit var playbackEngine: PlaybackEngine
    private lateinit var networkMonitor: NetworkQualityMonitor
    private lateinit var connectivityFlow: MutableStateFlow<ConnectivityState>

    private fun song(id: String, title: String, providerId: String = "youtube") = Song(
        id = id,
        title = title,
        artist = "Artist $id",
        providerId = providerId
    )

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        tempDir = Files.createTempDirectory("lofiq_search_offline_test").toFile()
        musicRepository = mockk(relaxed = true)
        libraryRepository = mockk(relaxed = true)
        playbackEngine = mockk(relaxed = true)
        connectivityFlow = MutableStateFlow(ConnectivityState(status = NetworkConnectivityStatus.OFFLINE))
        networkMonitor = mockk(relaxed = true) {
            every { connectivityState } returns connectivityFlow
            every { connectivityToken() } answers { connectivityFlow.value.status.name }
            every { checkOnlineOrNull() } answers { connectivityFlow.value.isOnlineAndValidated }
            every { isOnlineNow() } answers { connectivityFlow.value.isOnlineAndValidated }
        }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        tempDir.deleteRecursively()
    }

    @Test
    fun `offline search searches local tracks cleanly and auto-recovers online when internet returns`() = runTest(testDispatcher) {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tempDir, "search_offline.preferences_pb") }
        )
        val historyRepo = SearchHistoryRepository(dataStore, json)
        val offlineTrack = song("dl_1", "Midnight Rain", providerId = "local_download")
        val onlineTrack = song("yt_99", "Midnight City", providerId = "youtube")

        coEvery { libraryRepository.searchOfflinePlayableSongs("midnight") } returns listOf(offlineTrack)
        coEvery { musicRepository.getSearchSuggestions("midnight") } returns listOf("midnight city")
        coEvery { musicRepository.searchSongs("midnight", limit = 30) } returns listOf(onlineTrack)

        val viewModel = SearchViewModel(musicRepository, libraryRepository, historyRepo, playbackEngine)
        viewModel.networkQualityMonitor = networkMonitor
        viewModel.ensureNetworkObserverStarted()
        runCurrent()

        viewModel.submitQuery("midnight")
        runCurrent()
        advanceTimeBy(300L)
        runCurrent()

        // Must preserve query, find local tracks, avoid doomed remote search, and stage pending query
        coVerify(exactly = 0) { musicRepository.searchSongs("midnight", any()) }
        assertTrue(viewModel.uiState.value.isOfflineMode)
        assertTrue(viewModel.uiState.value.isShowingOfflineResults)
        assertEquals("midnight", viewModel.uiState.value.pendingOnlineQuery)
        assertEquals("dl_1", viewModel.uiState.value.topResult?.id)

        // Restore connectivity -> pending query must auto-trigger online search
        connectivityFlow.value = ConnectivityState(status = NetworkConnectivityStatus.RECONNECTED)
        runCurrent()

        coVerify(exactly = 1) { musicRepository.searchSongs("midnight", limit = 30) }
        assertFalse(viewModel.uiState.value.isOfflineMode)
        assertFalse(viewModel.uiState.value.isShowingOfflineResults)
        assertNull(viewModel.uiState.value.pendingOnlineQuery)
        assertEquals("yt_99", viewModel.uiState.value.topResult?.id)
    }
}
