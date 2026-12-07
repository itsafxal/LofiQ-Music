package com.lofiq.data.repository

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import com.lofiq.core.model.RecentSearchItem
import com.lofiq.core.model.Song
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class SearchHistoryRepositoryTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
        prettyPrint = false
    }

    private lateinit var tempDir: File
    private lateinit var storeFile: File

    private fun song(
        id: String,
        title: String = "Track $id",
        artist: String = "Artist $id",
        artworkUrl: String = "https://art.test/$id.jpg",
        highResArtworkUrl: String = "https://art.test/${id}_hq.jpg"
    ) = Song(
        id = id,
        title = title,
        artist = artist,
        album = "Album $id",
        durationSeconds = 210L,
        artworkUrl = artworkUrl,
        highResArtworkUrl = highResArtworkUrl,
        providerId = "youtube",
        lyrics = "Some long lyric body"
    )

    private fun createRepo(scope: TestScope): SearchHistoryRepository {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = scope.backgroundScope,
            produceFile = { storeFile }
        )
        return SearchHistoryRepository(dataStore, json)
    }

    @Before
    fun setup() {
        tempDir = Files.createTempDirectory("lofiq_search_history_test").toFile()
        storeFile = File(tempDir, "lofiq_search_history.preferences_pb")
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `addSong stores exact artwork title and artist metadata and distinguishes identical titles by id`() = runTest(UnconfinedTestDispatcher()) {
        val repo = createRepo(this)

        val godModeA = song(
            id = "yt_god_1",
            title = "God Mode",
            artist = "Artist One",
            artworkUrl = "https://art.test/god1.jpg",
            highResArtworkUrl = "https://art.test/god1_hq.jpg"
        )
        val godModeB = song(
            id = "yt_god_2",
            title = "God Mode",
            artist = "Artist Two",
            artworkUrl = "https://art.test/god2.jpg",
            highResArtworkUrl = "https://art.test/god2_hq.jpg"
        )

        repo.addSong(godModeA)
        repo.addSong(godModeB)

        val history = repo.recentSearches.first()
        assertEquals(2, history.size)

        val first = history[0] as RecentSearchItem.SongEntry
        val second = history[1] as RecentSearchItem.SongEntry

        assertEquals("yt_god_2", first.song.id)
        assertEquals("God Mode", first.song.title)
        assertEquals("Artist Two", first.song.artist)
        assertEquals("https://art.test/god2_hq.jpg", first.song.highResArtworkUrl)
        assertNull("Lyrics blob should not be persisted in search history", first.song.lyrics)

        assertEquals("yt_god_1", second.song.id)
        assertEquals("Artist One", second.song.artist)
        assertEquals("https://art.test/god1_hq.jpg", second.song.highResArtworkUrl)
    }

    @Test
    fun `repeated selection of same song deduplicates and moves entry to top`() = runTest(UnconfinedTestDispatcher()) {
        val repo = createRepo(this)
        val s1 = song("s1", title = "Song One")
        val s2 = song("s2", title = "Song Two")

        repo.addSong(s1)
        repo.addQuery("lofi beats")
        repo.addSong(s2)
        repo.addSong(s1) // Select s1 again

        val history = repo.recentSearches.first()
        assertEquals(3, history.size)
        assertEquals("song:s1", history[0].historyKey)
        assertEquals("song:s2", history[1].historyKey)
        assertEquals("query:lofi beats", history[2].historyKey)
    }

    @Test
    fun `individual removal deletes only target entry without affecting remaining history`() = runTest(UnconfinedTestDispatcher()) {
        val repo = createRepo(this)
        val s1 = song("s1")
        val s2 = song("s2")

        repo.addSong(s1)
        repo.addQuery("chill vibes")
        repo.addSong(s2)

        repo.removeItem("query:chill vibes")

        val afterQueryRemoval = repo.recentSearches.first()
        assertEquals(listOf("song:s2", "song:s1"), afterQueryRemoval.map { it.historyKey })

        repo.removeItem("song:s2")
        val afterSongRemoval = repo.recentSearches.first()
        assertEquals(listOf("song:s1"), afterSongRemoval.map { it.historyKey })
    }

    @Test
    fun `clearHistory wipes all items and prevents legacy resurrection across restarts`() = runTest(UnconfinedTestDispatcher()) {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { storeFile }
        )
        // Seed legacy plain-text search history prior to migration
        dataStore.edit { prefs ->
            prefs[SearchHistoryRepository.LEGACY_SEARCH_QUERIES_KEY] =
                json.encodeToString(listOf("Pavizha Mazha", "Arijit Singh"))
        }

        val repo = SearchHistoryRepository(dataStore, json)
        val migrated = repo.recentSearches.first()
        assertEquals(2, migrated.size)
        assertTrue(migrated.all { it is RecentSearchItem.QueryEntry })

        repo.addSong(song("s1", title = "God Mode"))
        assertEquals(3, repo.recentSearches.first().size)

        repo.clearHistory()
        assertTrue(repo.recentSearches.first().isEmpty())

        // Recreate repository on the same backing DataStore file to simulate app restart
        val restartedRepo = SearchHistoryRepository(dataStore, json)
        assertTrue("Cleared history must stay empty after restart", restartedRepo.recentSearches.first().isEmpty())
    }

    @Test
    fun `history persists across restarts and stays bounded at MAX_HISTORY_ITEMS`() = runTest(UnconfinedTestDispatcher()) {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { storeFile }
        )
        val repo = SearchHistoryRepository(dataStore, json)

        for (i in 1..30) {
            repo.addSong(song("s_$i", title = "Track $i"))
        }

        val saved = repo.recentSearches.first()
        assertEquals(SearchHistoryRepository.MAX_HISTORY_ITEMS, saved.size)
        assertEquals("song:s_30", saved.first().historyKey)
        assertEquals("song:s_6", saved.last().historyKey)

        // Simulate restart with fresh repository instance
        val restarted = SearchHistoryRepository(dataStore, json)
        val restored = restarted.recentSearches.first()
        assertEquals(SearchHistoryRepository.MAX_HISTORY_ITEMS, restored.size)
        assertEquals("song:s_30", restored.first().historyKey)
    }
}
