package com.lofiq.feature.home

import android.content.Context
import com.lofiq.auth.AuthRepository
import com.lofiq.auth.UserAccount
import com.lofiq.core.common.ConnectivityState
import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.common.NetworkConnectivityStatus
import com.lofiq.core.database.dao.MetadataCacheDao
import com.lofiq.core.database.entities.CachedMetadataEntity
import com.lofiq.core.datastore.LofiQPreferences
import com.lofiq.core.model.PlaybackProgress
import com.lofiq.core.model.Song
import com.lofiq.data.artist.ArtistImageProvider
import com.lofiq.data.artist.ResolvedArtistProfile
import com.lofiq.data.repository.HomeFeedCacheManager
import com.lofiq.data.repository.LibraryRepository
import com.lofiq.data.repository.MusicRepository
import com.lofiq.data.spotify.SpotifyAccount
import com.lofiq.data.spotify.SpotifyAuthRepository
import com.lofiq.feature.home.discovery.ContinuousDiscoveryPager
import com.lofiq.playback.engine.PlaybackEngine
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModelContinuousDiscoveryTest {

    private val testDispatcher = StandardTestDispatcher()
    private val json = Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = true }

    private lateinit var metadataStore: ConcurrentHashMap<String, CachedMetadataEntity>
    private lateinit var metadataCacheDao: MetadataCacheDao
    private lateinit var cacheManager: HomeFeedCacheManager
    private lateinit var musicRepository: MusicRepository
    private lateinit var libraryRepository: LibraryRepository
    private lateinit var authRepository: AuthRepository
    private lateinit var spotifyAuthRepository: SpotifyAuthRepository
    private lateinit var artistImageProvider: ArtistImageProvider
    private lateinit var preferences: LofiQPreferences
    private lateinit var playbackEngine: PlaybackEngine
    private lateinit var context: Context
    private lateinit var connectivityFlow: MutableStateFlow<ConnectivityState>

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        mockkStatic(coil.Coil::class)
        every { coil.Coil.imageLoader(any()) } returns mockk(relaxed = true)

        metadataStore = ConcurrentHashMap()
        metadataCacheDao = object : MetadataCacheDao {
            override suspend fun get(key: String): CachedMetadataEntity? = metadataStore[key]
            override suspend fun getByKeys(keys: List<String>): List<CachedMetadataEntity> =
                keys.mapNotNull { metadataStore[it] }
            override suspend fun getByPrefix(prefix: String): List<CachedMetadataEntity> =
                metadataStore.entries.filter { it.key.startsWith(prefix) }.map { it.value }
            override suspend fun put(item: CachedMetadataEntity) { metadataStore[item.key] = item }
            override suspend fun putAll(items: List<CachedMetadataEntity>) {
                items.forEach { metadataStore[it.key] = it }
            }
            override suspend fun delete(key: String) { metadataStore.remove(key) }
            override suspend fun deleteByPrefix(prefix: String) {
                metadataStore.keys.filter { it.startsWith(prefix) }.forEach { metadataStore.remove(it) }
            }
            override suspend fun deleteAll() { metadataStore.clear() }
            override suspend fun deleteExpired(now: Long) {
                metadataStore.entries.filter { it.value.expiresAt in 1 until now }.forEach { metadataStore.remove(it.key) }
            }
        }

        val dispatchers = object : DispatcherProvider {
            override val main: CoroutineDispatcher = testDispatcher
            override val io: CoroutineDispatcher = Dispatchers.IO
            override val default: CoroutineDispatcher = Dispatchers.Default
            override val unconfined: CoroutineDispatcher = Dispatchers.Unconfined
        }
        cacheManager = HomeFeedCacheManager(metadataCacheDao, json, dispatchers)

        connectivityFlow = MutableStateFlow(ConnectivityState(status = NetworkConnectivityStatus.ONLINE))
        musicRepository = mockk(relaxed = true)
        libraryRepository = mockk(relaxed = true) {
            every { observeHistory() } returns flowOf(emptyList())
            every { observeFavorites() } returns flowOf(emptyList())
            every { observeDownloads() } returns flowOf(emptyList())
            every { observePlaylists() } returns flowOf(emptyList())
            coEvery { getAllPlaylistSongsSync(any()) } returns emptyList()
        }
        authRepository = mockk(relaxed = true) {
            every { userAccount } returns MutableStateFlow(UserAccount.GUEST)
        }
        spotifyAuthRepository = mockk(relaxed = true) {
            every { spotifyAccount } returns MutableStateFlow(SpotifyAccount.GUEST)
        }
        artistImageProvider = mockk(relaxed = true) {
            coEvery { resolveArtistProfile(any()) } answers {
                val name = firstArg<String>()
                ResolvedArtistProfile(
                    canonicalKey = name.lowercase(),
                    canonicalId = "artist_${name.lowercase()}",
                    displayName = name,
                    portraitUrl = ""
                )
            }
        }
        preferences = mockk(relaxed = true) {
            every { isYouTubeBannerPermanentlyDismissed } returns flowOf(false)
        }
        playbackEngine = mockk(relaxed = true) {
            every { connectivityState } returns connectivityFlow
            every { isOnlineNow() } answers { connectivityFlow.value.isOnlineAndValidated }
            every { currentSongFlow } returns MutableStateFlow(null)
            every { playbackProgress } returns MutableStateFlow(PlaybackProgress())
        }
        context = mockk(relaxed = true)
    }

    @After
    fun tearDown() {
        unmockkStatic(coil.Coil::class)
        Dispatchers.resetMain()
    }

    private fun pumpUntil(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            testDispatcher.scheduler.runCurrent()
            if (predicate()) return
            Thread.sleep(15)
        }
        testDispatcher.scheduler.runCurrent()
    }

    private fun createViewModel(): HomeViewModel = HomeViewModel(
        musicRepository = musicRepository,
        libraryRepository = libraryRepository,
        authRepository = authRepository,
        spotifyAuthRepository = spotifyAuthRepository,
        artistImageProvider = artistImageProvider,
        homeFeedCacheManager = cacheManager,
        preferences = preferences,
        playbackEngine = playbackEngine,
        context = context
    )

    @Test
    fun `loadMoreShelves paginates past 28 shelves while keeping active hydrated shelves capped at 32`() {
        val queryCounter = AtomicInteger(0)
        coEvery { musicRepository.getTrendingSongs(any()) } answers {
            val batch = queryCounter.incrementAndGet()
            (1..12).map { i ->
                Song(
                    id = "tr_${batch}_$i",
                    title = "Trending Track $batch-$i",
                    artist = "Artist_${batch}_$i",
                    durationSeconds = 200
                )
            }
        }
        coEvery { musicRepository.searchSongs(any(), any()) } answers {
            val batch = queryCounter.incrementAndGet()
            (1..10).map { i ->
                Song(
                    id = "sr_${batch}_$i",
                    title = "Discovery Track $batch-$i",
                    artist = "Discoverer_${batch}_$i",
                    durationSeconds = 195
                )
            }
        }
        coEvery { musicRepository.getRelatedSongs(any(), any()) } answers {
            val batch = queryCounter.incrementAndGet()
            (1..10).map { i ->
                Song(
                    id = "rel_${batch}_$i",
                    title = "Related Track $batch-$i",
                    artist = "Companion_${batch}_$i",
                    durationSeconds = 205
                )
            }
        }

        val vm = createViewModel()
        pumpUntil { !vm.uiState.value.isInitialLoading && vm.uiState.value.shelves.isNotEmpty() }

        var guard = 0
        while (vm.uiState.value.shelves.size <= 34 && guard < 24) {
            val before = vm.uiState.value.shelves.size
            vm.onVisibleShelfWindow(before - 4, before - 1)
            vm.loadMoreShelves()
            pumpUntil { !vm.uiState.value.isLoadingMore && vm.uiState.value.shelves.size > before }
            guard++
        }

        val state = vm.uiState.value
        assertTrue(
            "Expected continuous pagination past 28 shelves (got ${state.shelves.size})",
            state.shelves.size > 28
        )
        assertFalse(
            "Valid unique inventory should not hit premature exhaustion at ${state.shelves.size} shelves",
            state.hasReachedEndOfFeed
        )

        val hydratedCount = state.shelves.count { !it.isDehydrated && it.layout != ShelfLayout.ARTIST_CIRCLE }
        assertTrue(
            "Active hydrated shelves ($hydratedCount) must remain <= ${ContinuousDiscoveryPager.MAX_ACTIVE_HYDRATED_SHELVES}",
            hydratedCount <= ContinuousDiscoveryPager.MAX_ACTIVE_HYDRATED_SHELVES
        )
        assertTrue("Some far-offscreen early shelves should dehydrate safely", state.shelves.any { it.isDehydrated })

        // Scrolling back toward top rehydrates dehydrated early shelves smoothly from cache
        val dehydratedIndex = state.shelves.indexOfFirst { it.isDehydrated }
        vm.onVisibleShelfWindow(dehydratedIndex.coerceAtLeast(0), (dehydratedIndex + 4).coerceAtMost(state.shelves.size - 1))
        pumpUntil { !vm.uiState.value.shelves[dehydratedIndex].isDehydrated }
        assertFalse(vm.uiState.value.shelves[dehydratedIndex].isDehydrated)
    }

    @Test
    fun `pagination stops cleanly on genuine inventory exhaustion and suspends offline until reconnected`() {
        val seedSongs = (1..8).map { i ->
            Song(id = "fixed_$i", title = "Repeated Track $i", artist = "Repeated Artist $i", durationSeconds = 180)
        }
        coEvery { musicRepository.getTrendingSongs(any()) } returns seedSongs
        coEvery { musicRepository.searchSongs(any(), any()) } returns seedSongs
        coEvery { musicRepository.getRelatedSongs(any(), any()) } returns seedSongs

        val vm = createViewModel()
        pumpUntil { !vm.uiState.value.isInitialLoading && vm.uiState.value.shelves.isNotEmpty() }

        // Repeatedly paginating when provider yields only duplicates triggers graceful exhaustion
        var steps = 0
        while (!vm.uiState.value.hasReachedEndOfFeed && steps < 10) {
            vm.loadMoreShelves()
            pumpUntil { !vm.uiState.value.isLoadingMore }
            steps++
        }
        assertTrue("Duplicate-only provider output must trigger hasReachedEndOfFeed", vm.uiState.value.hasReachedEndOfFeed)

        // Switching to offline suspends pagination safely and resumes when online returns
        connectivityFlow.value = ConnectivityState(status = NetworkConnectivityStatus.OFFLINE)
        pumpUntil { vm.uiState.value.isOfflineMode }
        vm.selectCategory("Malayalam")
        pumpUntil { vm.uiState.value.selectedCategory == "Malayalam" }

        val callsBeforeOfflineLoad = AtomicInteger(0)
        coEvery { musicRepository.searchSongs(any(), any()) } answers {
            callsBeforeOfflineLoad.incrementAndGet()
            seedSongs
        }
        vm.loadMoreShelves()
        pumpUntil(200) { false }
        assertEquals(0, callsBeforeOfflineLoad.get())
        assertFalse(vm.uiState.value.hasReachedEndOfFeed)
    }

    @Test
    fun `recently played sits first using history only and quick picks stays distinct`() {
        val recentHistory = (1..6).map { i ->
            Song(
                id = "hist_$i",
                title = "Recent Track $i",
                artist = "Sushin Shyam",
                durationSeconds = 210,
                providerId = "jiosaavn",
                language = "Malayalam"
            )
        } + Song(
            id = "hist_1_dup",
            title = "Recent Track 1",
            artist = "Sushin Shyam",
            durationSeconds = 210,
            providerId = "jiosaavn",
            language = "Malayalam"
        )
        val favoritesList = (1..8).map { i ->
            Song(
                id = "fav_$i",
                title = "Favorite Hit $i",
                artist = "Jakes Bejoy",
                durationSeconds = 205,
                providerId = "jiosaavn",
                language = "Malayalam"
            )
        }
        every { libraryRepository.observeHistory() } returns flowOf(recentHistory)
        every { libraryRepository.observeFavorites() } returns flowOf(favoritesList)

        val vm = createViewModel()
        pumpUntil {
            val ids = vm.uiState.value.shelves.map { it.id }
            ids.contains("shelf_recently_played") && ids.contains("shelf_quick_picks")
        }

        val shelves = vm.uiState.value.shelves
        assertEquals(0, shelves.indexOfFirst { it.id == "shelf_recently_played" })
        val recentShelf = shelves.first { it.id == "shelf_recently_played" }
        assertEquals(6, recentShelf.songs.size) // Deduplicated duplicate Recent Track 1

        val quickShelf = shelves.first { it.id == "shelf_quick_picks" }
        org.junit.Assert.assertEquals(ShelfLayout.FIVE_SONG_LIST, quickShelf.layout)
        val recentIds = recentShelf.songs.map { it.id }.toSet()
        assertFalse(
            "Quick Picks must stay distinct from top Recently Played spotlight",
            quickShelf.songs.any { it.id in recentIds }
        )
    }

    private fun assertEquals(expected: Int, actual: Int) {
        org.junit.Assert.assertEquals(expected, actual)
    }
}
