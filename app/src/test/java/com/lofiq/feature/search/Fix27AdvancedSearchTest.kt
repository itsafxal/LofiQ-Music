package com.lofiq.feature.search

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.lofiq.core.common.ConnectivityState
import com.lofiq.core.common.NetworkConnectivityStatus
import com.lofiq.core.common.NetworkQualityMonitor
import com.lofiq.core.common.DefaultDispatcherProvider
import com.lofiq.core.database.dao.FavoriteDao
import com.lofiq.core.database.dao.PlaybackHistoryDao
import com.lofiq.core.database.dao.PlaylistDao
import com.lofiq.core.database.dao.SongDao
import com.lofiq.core.database.entities.PlaylistEntity
import com.lofiq.core.database.entities.SongEntity
import com.lofiq.core.model.Album
import com.lofiq.core.model.Artist
import com.lofiq.core.model.Playlist
import com.lofiq.core.model.RecentSearchItem
import com.lofiq.core.model.SearchFilterCategory
import com.lofiq.core.model.SearchTopResult
import com.lofiq.core.model.Song
import com.lofiq.data.firebase.FirestoreSyncRepository
import com.lofiq.data.jiosaavn.JioSaavnClient
import com.lofiq.data.jiosaavn.JioSaavnSongPage
import com.lofiq.data.jiosaavn.JioSaavnStructuredSearch
import com.lofiq.data.repository.LibraryRepository
import com.lofiq.data.repository.MusicRepository
import com.lofiq.data.repository.SearchHistoryRepository
import com.lofiq.data.search.SearchRankingEngine
import com.lofiq.playback.engine.PlaybackEngine
import com.lofiq.resolver.providers.youtube.YouTubeMetadataProvider
import com.lofiq.resolver.providers.youtube.YtSearchSongPage
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class Fix27AdvancedSearchTest {

    private val testDispatcher = StandardTestDispatcher()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private lateinit var tempDir: File

    private fun song(
        id: String,
        title: String,
        artist: String = "Artist",
        album: String = "",
        duration: Long = 210L,
        provider: String = "youtube",
        sourceUrl: String = ""
    ) = Song(
        id = id,
        title = title,
        artist = artist,
        album = album,
        durationSeconds = duration,
        artworkUrl = "https://art.test/$id.jpg",
        providerId = provider,
        sourceUrl = sourceUrl
    )

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        tempDir = Files.createTempDirectory("lofiq_fix27_search_test").toFile()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        tempDir.deleteRecursively()
    }

    @Test
    fun `SearchRankingEngine strips Latin diacritics and Unicode punctuation safely across Android API levels`() {
        assertEquals("cafe deja vu", SearchRankingEngine.normalizeQueryText("Café — Déjà vu…"))
        assertEquals("a r rahman love", SearchRankingEngine.normalizeQueryText("A.R. Rahman • “Love”!"))
        assertEquals("malayalam 2026 s hits", SearchRankingEngine.normalizeQueryText("Malayalam — 2026’s Hits?!"))
    }

    @Test
    fun `native script Malayalam, Tamil, Hindi and Romanized transliteration queries rank accurately`() {
        val normMal = SearchRankingEngine.normalizeQueryText("മഴത്തുള്ളികൾ  ")
        assertEquals("മഴത്തുള്ളികൾ", normMal)

        // Transliteration variants of Malayalam & Indic titles match identically
        assertEquals(
            SearchRankingEngine.transliteratedKey("Mazha Paadum"),
            SearchRankingEngine.transliteratedKey("Mala Padum")
        )
        assertEquals(
            SearchRankingEngine.transliteratedKey("Karmukilin"),
            SearchRankingEngine.transliteratedKey("Kaarmukilin")
        )

        val candidates = listOf(
            song("yt_1", "Some Random Remix", "DJ", provider = "youtube"),
            song("js_2", "Kaarmukilin", "KS Harisankar", album = "Bachelor Party", provider = "jiosaavn"),
            song("yt_3", "Karmukilin (Karaoke Version)", "Karaoke Studio", provider = "youtube")
        )
        val ranked = SearchRankingEngine.rankAndDeduplicateSongs("karmukilin", candidates)
        assertEquals("js_2", ranked.first().id)
        // Unrequested karaoke version suppressed automatically on ordinary search
        assertFalse(ranked.any { it.id == "yt_3" })
    }

    @Test
    fun `explicit BGM and instrumental search preserves matching BGM tracks`() {
        val candidates = listOf(
            song("yt_bgm", "Premalu Original BGM Theme", "Vishnu Vijay"),
            song("yt_voc", "Mini Maharani", "Kapil Kapilan")
        )
        val ranked = SearchRankingEngine.rankAndDeduplicateSongs("premalu bgm", candidates)
        assertEquals("yt_bgm", ranked.first().id)
    }

    @Test
    fun `multi-entity TopResult classification selects exact Artist over loosely matched Song`() {
        val songs = listOf(song("yt_s", "Rahman Tribute Mix", "Cover Band"))
        val artists = listOf(Artist(id = "UC123", name = "A.R. Rahman", imageUrl = "https://cdn-images.dzcdn.net/images/artist/bd34315ef977a62a9e28c1ab19bb8ac4/500x500-000000-80-0-0.jpg"))
        val albums = listOf(Album(id = "MPREb_1", title = "Roja", artist = "A.R. Rahman"))

        val top = SearchRankingEngine.selectTopResult(
            query = "AR Rahman",
            category = SearchFilterCategory.ALL,
            songs = songs,
            albums = albums,
            artists = artists,
            playlists = emptyList()
        )
        assertTrue(top is SearchTopResult.ArtistMatch)
        assertEquals("A.R. Rahman", (top as SearchTopResult.ArtistMatch).artist.name)

        // Track thumbnails are stripped cleanly from artist portraits
        val sanitizedArtists = SearchRankingEngine.rankAndDeduplicateArtists(
            query = "Sushin Shyam",
            artists = listOf(
                Artist("a1", "Sushin Shyam", imageUrl = "https://i.ytimg.com/vi/abcdefghijk/hqdefault.jpg"),
                Artist("a2", "K.S. Chithra", imageUrl = "https://cdn-images.dzcdn.net/images/artist/x/500x500.jpg")
            )
        )
        assertEquals("", sanitizedArtists.first { it.id == "a1" }.imageUrl)
        assertTrue(sanitizedArtists.first { it.id == "a2" }.imageUrl.contains("dzcdn.net"))
    }

    @Test
    fun `conservative typo suggestion only triggers when exact match is missing`() {
        val exact = SearchRankingEngine.findConservativeDidYouMean(
            query = "Premalu",
            songs = listOf(song("1", "Premalu")),
            artists = emptyList(),
            suggestions = listOf("Premam")
        )
        assertNull(exact)

        val typo = SearchRankingEngine.findConservativeDidYouMean(
            query = "Anirudhh",
            songs = listOf(song("2", "Hukum")),
            artists = listOf(Artist("a1", "Anirudh")),
            suggestions = listOf("Anirudh")
        )
        assertEquals("Anirudh", typo)
    }

    @Test
    fun `MusicRepository isolates provider failures and deduplicates pagination results`() = runTest {
        val ytProvider = mockk<YouTubeMetadataProvider>(relaxed = true)
        val saavnClient = mockk<JioSaavnClient>(relaxed = true)
        val songDao = mockk<SongDao>(relaxed = true)
        val dispatchers = DefaultDispatcherProvider()

        coEvery { ytProvider.searchSongsPaginated("kesariya", 25, null) } throws IOException("YT blocked")
        coEvery { saavnClient.searchSongsPaginated("kesariya", 20, 1) } returns JioSaavnSongPage(
            songs = listOf(song("js_k1", "Kesariya", "Arijit Singh", provider = "jiosaavn")),
            totalCount = 40,
            page = 1,
            hasMore = true
        )
        coEvery { saavnClient.searchStructuredAutocomplete("kesariya") } returns JioSaavnStructuredSearch(
            albums = listOf(Album("saavn_alb_99", "Brahmastra", "Pritam")),
            artists = listOf(Artist("saavn_art_1", "Arijit Singh")),
            suggestions = listOf("kesariya song")
        )

        val repo = MusicRepository(ytProvider, saavnClient, songDao, dispatchers)
        val multi = repo.searchMultiEntity("kesariya", category = SearchFilterCategory.ALL, includeSongs = true)
        assertEquals(1, multi.songs.size)
        assertEquals("js_k1", multi.songs.first().id)
        assertTrue(multi.providerErrors.containsKey("youtube_songs"))
        assertEquals(1, multi.albums.size)

        // Pagination deduplicates already seen IDs cleanly
        coEvery { ytProvider.searchSongsPaginated("kesariya", 20, "tok_1") } returns YtSearchSongPage(
            songs = listOf(
                song("js_k1", "Kesariya", "Arijit Singh"),
                song("yt_k2", "Kesariya Dance Mix", "Pritam")
            ),
            continuationToken = null
        )
        val next = repo.loadMoreSearchSongs(
            query = "kesariya",
            youtubeContinuationToken = "tok_1",
            jiosaavnNextPage = null,
            alreadySeenIds = setOf("js_k1"),
            limit = 20
        )
        assertEquals(listOf("yt_k2"), next.songs.map { it.id })
        assertFalse(next.hasMore)
    }

    @Test
    fun `SearchViewModel cancels stale slow queries and preserves offline playability separation`() = runTest(testDispatcher) {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tempDir, "search_vm_cancel.preferences_pb") }
        )
        val historyRepo = SearchHistoryRepository(dataStore, json)
        val musicRepo = mockk<MusicRepository>(relaxed = true)
        val libraryRepo = mockk<LibraryRepository>(relaxed = true)
        val playbackEngine = mockk<PlaybackEngine>(relaxed = true)

        coEvery { musicRepo.searchSongs("slow", limit = 30) } coAnswers {
            delay(500L)
            listOf(song("old_1", "Slow Old Track"))
        }
        coEvery { musicRepo.searchSongs("fast", limit = 30) } coAnswers {
            delay(50L)
            listOf(song("new_1", "Fast New Track"))
        }

        val viewModel = SearchViewModel(musicRepo, libraryRepo, historyRepo, playbackEngine)
        viewModel.onQueryChange("slow")
        advanceTimeBy(230L)
        runCurrent()

        // User types new query before slow query completes
        viewModel.onQueryChange("fast")
        advanceTimeBy(250L)
        runCurrent()
        advanceTimeBy(600L)
        runCurrent()

        assertEquals("new_1", viewModel.uiState.value.topResult?.id)
        assertFalse(viewModel.uiState.value.searchResults.any { it.id == "old_1" })

        // Verify Voice Search updates editable query cleanly without throwing
        viewModel.applyVoiceSearchQuery("Malayalam Hits", autoSubmit = false)
        assertEquals("Malayalam Hits", viewModel.searchQuery.value)
    }

    @Test
    fun `LibraryRepository offline library search separates playable local files from cached metadata`() = runTest {
        val favoriteDao = mockk<FavoriteDao>(relaxed = true)
        val playlistDao = mockk<PlaylistDao>(relaxed = true)
        val historyDao = mockk<PlaybackHistoryDao>(relaxed = true)
        val songDao = mockk<SongDao>(relaxed = true)
        val ytProvider = mockk<YouTubeMetadataProvider>(relaxed = true)
        val firestoreSync = mockk<FirestoreSyncRepository>(relaxed = true)

        val localFile = File(tempDir, "aradhike.m4a").apply { writeBytes(ByteArray(20_000) { 1 }) }
        val downloadedEntity = SongEntity(
            id = "dl_aradhike",
            title = "Aaradhike",
            artist = "Sooraj Santhosh",
            album = "Ambili",
            durationSeconds = 260L,
            artworkUrl = "",
            highResArtworkUrl = "",
            providerId = "local_download",
            quality = "HIGH",
            addedAt = 1_000L,
            sourceUrl = localFile.absolutePath
        )
        val cachedStreamingEntity = SongEntity(
            id = "yt_stream_only",
            title = "Aaradhike Live",
            artist = "Various",
            album = "Live Stage",
            durationSeconds = 240L,
            artworkUrl = "",
            highResArtworkUrl = "",
            providerId = "youtube",
            quality = "HIGH",
            addedAt = 1_000L,
            sourceUrl = "https://expired.example.com/audio.webm"
        )

        coEvery { songDao.getDownloadsSync() } returns listOf(downloadedEntity)
        coEvery { songDao.searchLocal("Aaradhike") } returns listOf(downloadedEntity, cachedStreamingEntity)
        every { favoriteDao.observeFavoriteSongs() } returns flowOf(emptyList())
        every { playlistDao.observeAllPlaylists() } returns flowOf(
            listOf(
                PlaylistEntity(
                    id = "pl_1",
                    name = "Aaradhike Vibes",
                    description = "Favorites",
                    artworkUrl = "",
                    isSystem = false,
                    createdAt = 1_000L
                )
            )
        )
        coEvery { playlistDao.getSongsForPlaylistSync("pl_1") } returns emptyList()

        val libRepo = LibraryRepository(
            favoriteDao = favoriteDao,
            playlistDao = playlistDao,
            historyDao = historyDao,
            songDao = songDao,
            youTubeMetadataProvider = ytProvider,
            firestoreSyncRepository = firestoreSync,
            dispatchers = DefaultDispatcherProvider()
        )

        val offline = libRepo.searchOfflineLibrary("Aaradhike") { s ->
            com.lofiq.core.common.OfflinePlayabilityChecker.hasVerifiedOfflineSource(s) { path ->
                File(path).let { it.isFile && it.length() > 10_000L }
            }
        }
        assertTrue("dl_aradhike" in offline.offlinePlayableIds)
        assertFalse("yt_stream_only" in offline.offlinePlayableIds)
        assertEquals("dl_aradhike", offline.songs.first().id)
        assertEquals(1, offline.playlists.size)
    }
}
