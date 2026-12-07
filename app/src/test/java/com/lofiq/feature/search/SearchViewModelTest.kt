package com.lofiq.feature.search

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.lofiq.core.model.RecentSearchItem
import com.lofiq.core.model.QueueSourceType
import com.lofiq.core.model.Song
import com.lofiq.data.repository.LibraryRepository
import com.lofiq.data.repository.MusicRepository
import com.lofiq.data.repository.SearchHistoryRepository
import com.lofiq.playback.engine.PlaybackEngine
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    private lateinit var tempDir: File
    private lateinit var musicRepository: MusicRepository
    private lateinit var libraryRepository: LibraryRepository
    private lateinit var playbackEngine: PlaybackEngine

    private fun song(id: String, title: String = "Title $id", artist: String = "Artist $id") = Song(
        id = id,
        title = title,
        artist = artist,
        artworkUrl = "https://art.test/$id.jpg",
        highResArtworkUrl = "https://art.test/${id}_hq.jpg",
        providerId = "youtube"
    )

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        tempDir = Files.createTempDirectory("lofiq_search_vm_test").toFile()
        musicRepository = mockk(relaxed = true)
        libraryRepository = mockk(relaxed = true)
        playbackEngine = mockk(relaxed = true)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        tempDir.deleteRecursively()
    }

    @Test
    fun `playSong saves full song metadata and plays exact song`() = runTest(testDispatcher) {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tempDir, "search_vm_1.preferences_pb") }
        )
        val historyRepo = SearchHistoryRepository(dataStore, json)
        val viewModel = SearchViewModel(musicRepository, libraryRepository, historyRepo, playbackEngine)

        val collectorJob = backgroundScope.launch { viewModel.recentSearches.collect {} }

        val chosen = song("gm_1", title = "God Mode", artist = "Karan Aujla")
        viewModel.playSong(chosen)
        runCurrent()

        verify(exactly = 1) { playbackEngine.playSong(chosen, QueueSourceType.SEARCH_RESULT) }
        val saved = historyRepo.recentSearches.first()
        assertEquals(1, saved.size)
        val entry = saved.first() as RecentSearchItem.SongEntry
        assertEquals("gm_1", entry.song.id)
        assertEquals("God Mode", entry.song.title)
        assertEquals("Karan Aujla", entry.song.artist)
        assertEquals("https://art.test/gm_1_hq.jpg", entry.song.highResArtworkUrl)

        collectorJob.cancel()
    }

    @Test
    fun `submitQuery saves text query entry and avoids duplicate network calls from debounce`() = runTest(testDispatcher) {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tempDir, "search_vm_2.preferences_pb") }
        )
        val historyRepo = SearchHistoryRepository(dataStore, json)
        coEvery { musicRepository.getSearchSuggestions("God Mode") } returns listOf("god mode song")
        coEvery { musicRepository.searchSongs("God Mode", limit = 30) } returns listOf(song("gm_1", "God Mode"))

        val viewModel = SearchViewModel(musicRepository, libraryRepository, historyRepo, playbackEngine)
        viewModel.submitQuery("God Mode")
        runCurrent()
        advanceTimeBy(300L)
        runCurrent()

        coVerify(exactly = 1) { musicRepository.searchSongs("God Mode", limit = 30) }
        val saved = historyRepo.recentSearches.first()
        assertEquals(1, saved.size)
        assertEquals(RecentSearchItem.QueryEntry::class, saved.first()::class)
        assertEquals("God Mode", (saved.first() as RecentSearchItem.QueryEntry).query)
        assertEquals("gm_1", viewModel.uiState.value.topResult?.id)
    }

    @Test
    fun `removeHistoryItem and clearAllHistory never trigger playback or search`() = runTest(testDispatcher) {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tempDir, "search_vm_3.preferences_pb") }
        )
        val historyRepo = SearchHistoryRepository(dataStore, json)
        val s1 = song("s1", "Track 1")
        historyRepo.addSong(s1)
        historyRepo.addQuery("lofi")

        val viewModel = SearchViewModel(musicRepository, libraryRepository, historyRepo, playbackEngine)
        runCurrent()

        viewModel.removeHistoryItem(RecentSearchItem.SongEntry(s1))
        runCurrent()

        assertEquals(1, historyRepo.recentSearches.first().size)
        verify(exactly = 0) { playbackEngine.playSong(any(), any()) }
        coVerify(exactly = 0) { musicRepository.searchSongs(any(), any()) }

        viewModel.clearAllHistory()
        runCurrent()

        assertTrue(historyRepo.recentSearches.first().isEmpty())
        verify(exactly = 0) { playbackEngine.playSong(any(), any()) }
        coVerify(exactly = 0) { musicRepository.searchSongs(any(), any()) }
    }
}
