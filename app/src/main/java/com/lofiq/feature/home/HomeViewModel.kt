package com.lofiq.feature.home

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lofiq.core.common.LofiQLogger
import com.lofiq.core.model.RecentSearchItem
import com.lofiq.core.model.Song
import com.lofiq.data.repository.HomeFeedCacheManager
import com.lofiq.data.repository.LibraryRepository
import com.lofiq.data.repository.MusicRepository
import com.lofiq.data.repository.SearchHistoryRepository
import com.lofiq.feature.home.discovery.ArtistIdentityNormalizer
import com.lofiq.feature.home.discovery.ContinuousDiscoveryPager
import com.lofiq.feature.home.discovery.DiscoveryShelfType
import com.lofiq.feature.home.discovery.DynamicShelfPlanner
import com.lofiq.feature.home.discovery.MusicContentClassifier
import com.lofiq.feature.home.discovery.MusicLanguage
import com.lofiq.feature.home.discovery.PersonalizedTasteProfile
import com.lofiq.feature.home.discovery.PlannedShelfSpec
import com.lofiq.feature.home.discovery.RecommendationQualityGate
import com.lofiq.feature.home.discovery.ShelfPaginationHelper
import com.lofiq.feature.home.discovery.TasteSignalInput
import com.lofiq.feature.home.discovery.TrackInteractionSignal
import com.lofiq.feature.home.discovery.UserTasteProfiler
import com.lofiq.playback.engine.PlaybackEngine
import com.lofiq.resolver.core.TrackIdentityMatcher
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject

enum class ShelfLayout {
    CAROUSEL,       // Layout A: Horizontal square artwork cards
    COMPACT_GRID,   // Layout E: Compact 2-column / 4-row quick-play rows
    FIVE_SONG_LIST, // Layout B: 5-song vertical ranked collection columns
    ARTIST_CIRCLE,  // Layout C: Circular artist portrait cards
    FEATURED_LARGE, // Layout D: Large spotlight visual hero cards
    DISCOVERY_MIX   // Layout F: Mixed spotlight card + companion tracks
}

typealias ArtistCardData = com.lofiq.data.model.ArtistCardData

@Immutable
data class HomeShelf(
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val layout: ShelfLayout = ShelfLayout.CAROUSEL,
    val songs: List<Song> = emptyList(),
    val artists: List<ArtistCardData> = emptyList(),
    val isLoading: Boolean = false,
    val isDehydrated: Boolean = false,
    val isLoadingMore: Boolean = false,
    val hasMoreSongs: Boolean = false,
    val paginationError: String? = null
)

@Immutable
data class HomeUiState(
    val shelves: List<HomeShelf> = emptyList(),
    val isInitialLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val isLoadingMore: Boolean = false,
    val isOfflineMode: Boolean = false,
    val errorMessage: String? = null,
    val selectedCategory: String = "All",
    val availableCategories: List<String> = listOf(
        "All",
        "Made For You",
        "Malayalam",
        "Tamil",
        "Hindi",
        "English",
        "Trending",
        "Romantic & Chill",
        "Party & Dance",
        "Workout",
        "Lo-Fi"
    ),
    val isPlaylistMixesReady: Boolean = false,
    val hasReachedEndOfFeed: Boolean = false,
    val isCreatingPersonalizedFeed: Boolean = false
)

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val musicRepository: MusicRepository,
    private val libraryRepository: LibraryRepository,
    private val authRepository: com.lofiq.auth.AuthRepository,
    private val spotifyAuthRepository: com.lofiq.data.spotify.SpotifyAuthRepository,
    private val artistImageProvider: com.lofiq.data.artist.ArtistImageProvider,
    private val homeFeedCacheManager: HomeFeedCacheManager,
    private val preferences: com.lofiq.core.datastore.LofiQPreferences,
    val playbackEngine: PlaybackEngine,
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context
) : ViewModel() {

    @Inject
    lateinit var searchHistoryRepository: SearchHistoryRepository

    companion object {
        const val MAX_ACTIVE_HYDRATED_SHELVES = ContinuousDiscoveryPager.MAX_ACTIVE_HYDRATED_SHELVES
        const val MAX_CACHED_SHELVES = HomeFeedCacheManager.MAX_CACHED_SHELVES
        const val MAX_SESSION_DISCOVERY_SHELVES = ContinuousDiscoveryPager.MAX_SESSION_SAFETY_SHELVES
        const val MAX_CONCURRENT_PREFETCH = 5
        const val MAX_RECENTLY_PLAYED_HOME = 16
        private const val MIN_DEDUP_SHELF_SONGS = 4

        private val DEFAULT_POPULAR_ARTISTS = listOf(
            "Sushin Shyam",
            "Anirudh Ravichander",
            "A.R. Rahman",
            "Arijit Singh",
            "Shreya Ghoshal",
            "K.S. Chithra",
            "K.J. Yesudas",
            "Sid Sriram",
            "Yuvan Shankar Raja",
            "Harris Jayaraj"
        )
    }

    val isYouTubeBannerPermanentlyDismissed: StateFlow<Boolean> = preferences.isYouTubeBannerPermanentlyDismissed
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = false
        )

    private val _isSessionBannerDismissed = MutableStateFlow(false)
    val isSessionBannerDismissed: StateFlow<Boolean> = _isSessionBannerDismissed.asStateFlow()

    fun dismissYouTubeBanner(permanently: Boolean) {
        if (permanently) {
            viewModelScope.launch {
                preferences.setYouTubeBannerPermanentlyDismissed(true)
            }
        } else {
            _isSessionBannerDismissed.value = true
        }
    }

    val userAccount: StateFlow<com.lofiq.auth.UserAccount> = authRepository.userAccount
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = com.lofiq.auth.UserAccount.GUEST
        )

    val spotifyAccount: StateFlow<com.lofiq.data.spotify.SpotifyAccount> = spotifyAuthRepository.spotifyAccount
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = com.lofiq.data.spotify.SpotifyAccount.GUEST
        )

    private val _isAuthenticating = MutableStateFlow(false)
    val isAuthenticating: StateFlow<Boolean> = _isAuthenticating.asStateFlow()

    private val _artistDetailTracks = MutableStateFlow<List<Song>>(emptyList())
    val artistDetailTracks: StateFlow<List<Song>> = _artistDetailTracks.asStateFlow()

    private val _isArtistDetailLoading = MutableStateFlow(false)
    val isArtistDetailLoading: StateFlow<Boolean> = _isArtistDetailLoading.asStateFlow()

    private val _artistDetailArtworkUrl = MutableStateFlow("")
    val artistDetailArtworkUrl: StateFlow<String> = _artistDetailArtworkUrl.asStateFlow()

    private val _uiState = MutableStateFlow(HomeUiState())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    // Thread-safe caches backing instant rendering, windowed memory, & continuous pagination
    private val shelfCache = ConcurrentHashMap<String, List<Song>>()
    private val verifiedShelfKeys = ConcurrentHashMap.newKeySet<String>()
    private val rehydratingCacheKeys = ConcurrentHashMap.newKeySet<String>()
    private val shelfPaginationStates = ConcurrentHashMap<String, ShelfPaginationHelper.ShelfPaginationState>()
    private val shelfPaginationJobs = ConcurrentHashMap<String, Job>()
    private val shelfPaginationSemaphore = Semaphore(
        if (com.lofiq.core.common.DevicePerformanceManager.isLowRamDevice(context)) 1 else 3
    )
    private val artistCache = CopyOnWriteArrayList<ArtistCardData>()
    private val plannedSpecsByCategory = ConcurrentHashMap<String, MutableList<PlannedShelfSpec>>()
    private val networkFetchSemaphore = Semaphore(
        if (com.lofiq.core.common.DevicePerformanceManager.isLowRamDevice(context)) 2 else MAX_CONCURRENT_PREFETCH
    )

    // Session seed tracking so endless discovery never repeats identical artists/tracks
    private val sessionDiscoveredArtists = CopyOnWriteArrayList<String>()
    private val sessionDiscoveredSeeds = CopyOnWriteArrayList<Song>()
    private val sessionSeenTrackIdentities = ConcurrentHashMap.newKeySet<String>()
    private val usedArtistSeedKeys = ConcurrentHashMap.newKeySet<String>()
    private val usedSongSeedIds = ConcurrentHashMap.newKeySet<String>()

    @Volatile private var viewportFirstShelfIndex = 0
    @Volatile private var viewportLastShelfIndex = 8
    @Volatile private var lastWindowAnchorIndex = 0

    // Local discovery signals & computed taste state
    @Volatile private var historySongs: List<Song> = emptyList()
    @Volatile private var favoriteSongs: List<Song> = emptyList()
    @Volatile private var downloadedSongs: List<Song> = emptyList()
    @Volatile private var playlistSongs: List<Song> = emptyList()
    @Volatile private var recentSearchItems: List<RecentSearchItem> = emptyList()
    @Volatile private var explicitPreferredLanguages: List<MusicLanguage> = emptyList()
    @Volatile private var explicitPreferredArtists: List<String> = emptyList()
    private val interactionSignals = CopyOnWriteArrayList<TrackInteractionSignal>()
    private val dislikedSongIds = ConcurrentHashMap.newKeySet<String>()
    private val dismissedShelfIds = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var currentTasteProfile: PersonalizedTasteProfile = PersonalizedTasteProfile()

    @Volatile private var currentFeedBatch = 0
    @Volatile private var consecutiveLowYieldBatches = 0
    @Volatile private var sessionSeed = 0
    @Volatile private var isLoadingMoreShelves = false
    @Volatile private var lastLiveRefreshTime = 0L
    @Volatile private var lastDoubleTapRefreshTime = 0L
    @Volatile private var pendingFeedRecovery = false
    @Volatile private var lastResolvedArtistSignature: String = ""
    @Volatile private var hasHydratedDiskOrLiveFeed = false
    @Volatile private var hasReceivedLocalData = false
    @Volatile private var isShowingWarmSnapshot = false
    @Volatile private var warmSnapshotAccountScope: String = ""
    @Volatile private var lastSavedSnapshotHash: Int = 0

    private var foregroundTimerJob: Job? = null
    private var prefetchShelfArtworksJob: Job? = null
    private var spotifyPersonalizationJob: Job? = null
    private var youtubePersonalizationJob: Job? = null
    private var lastPrefetchSignature: Int = 0
    private var rebuildJob: Job? = null
    private var signalPersistJob: Job? = null
    private var snapshotSaveJob: Job? = null
    private var refreshJob: Job? = null
    private var liveRefreshJob: Job? = null
    private var loadMoreJob: Job? = null

    init {
        restoreWarmSnapshotIfAvailable()
        loadPersistedSignals()
        observeExplicitMusicPreferences()
        observeLocalData()
        observePlaybackInteractions()
        observeAccountChanges()
        observeForegroundLiveSync()
        observeConnectivityRecovery()
        loadInitialFeed()
    }

    private fun restoreWarmSnapshotIfAvailable() {
        val snap = runCatching { homeFeedCacheManager.getMemoryLastHomeSnapshot() }.getOrNull() ?: return
        if (snap.shelves.isEmpty()) return
        applyWarmHomeSnapshot(snap)
    }

    private fun applyWarmHomeSnapshot(snapshot: HomeFeedCacheManager.LastHomeScreenSnapshot) {
        val restoredShelves = snapshot.shelves.map { persisted ->
            val layout = runCatching { ShelfLayout.valueOf(persisted.layoutName) }
                .getOrDefault(ShelfLayout.CAROUSEL)
            HomeShelf(
                id = persisted.id,
                title = persisted.title,
                subtitle = persisted.subtitle,
                layout = layout,
                songs = persisted.songs,
                artists = persisted.artists,
                hasMoreSongs = persisted.hasMoreSongs
            )
        }
        if (restoredShelves.isEmpty()) return

        val restoredArtists = restoredShelves
            .firstOrNull { it.layout == ShelfLayout.ARTIST_CIRCLE && it.artists.isNotEmpty() }
            ?.artists
        if (!restoredArtists.isNullOrEmpty() && artistCache.isEmpty()) {
            artistCache.addAll(restoredArtists)
        }

        isShowingWarmSnapshot = true
        warmSnapshotAccountScope = snapshot.accountScope
        _uiState.update { state ->
            state.copy(
                shelves = restoredShelves,
                availableCategories = if (snapshot.availableCategories.isNotEmpty()) {
                    snapshot.availableCategories
                } else {
                    state.availableCategories
                },
                isInitialLoading = false
            )
        }
        prefetchShelfArtworks(restoredShelves)
    }

    private fun schedulePersistLastHomeSnapshot(
        shelves: List<HomeShelf>,
        categories: List<String>
    ) {
        val snapshotShelves = shelves
            .asSequence()
            .filter { !it.isDehydrated && (it.songs.isNotEmpty() || it.artists.isNotEmpty()) }
            .take(HomeFeedCacheManager.MAX_SNAPSHOT_SHELVES)
            .map { shelf ->
                HomeFeedCacheManager.PersistedHomeShelf(
                    id = shelf.id,
                    title = shelf.title,
                    subtitle = shelf.subtitle,
                    layoutName = shelf.layout.name,
                    songs = shelf.songs.take(HomeFeedCacheManager.MAX_SNAPSHOT_SONGS_PER_SHELF),
                    artists = shelf.artists.take(HomeFeedCacheManager.MAX_SNAPSHOT_ARTISTS),
                    hasMoreSongs = shelf.hasMoreSongs
                )
            }
            .toList()
        if (snapshotShelves.isEmpty()) return

        val scope = resolveActiveAccountScope()
        val sig = 31 * scope.hashCode() + snapshotShelves.fold(1) { acc, s ->
            val trackSig = s.songs.fold(1) { a, song -> 31 * a + song.id.hashCode() }
            val artistSig = s.artists.fold(1) { a, art -> 31 * a + art.id.hashCode() + art.artworkUrl.hashCode() }
            31 * acc + s.id.hashCode() + trackSig + artistSig
        }
        if (sig == lastSavedSnapshotHash) return

        snapshotSaveJob?.cancel()
        snapshotSaveJob = viewModelScope.launch(Dispatchers.IO) {
            delay(350L)
            lastSavedSnapshotHash = sig
            homeFeedCacheManager.saveLastHomeSnapshot(
                HomeFeedCacheManager.LastHomeScreenSnapshot(
                    schemaVersion = 1,
                    accountScope = scope,
                    availableCategories = categories,
                    shelves = snapshotShelves,
                    savedAtMs = System.currentTimeMillis()
                )
            )
        }
    }

    private fun observeExplicitMusicPreferences() {
        viewModelScope.launch(Dispatchers.Default) {
            val langFlow = runCatching { preferences.preferredMusicLanguages }.getOrNull() ?: emptyFlow<List<String>>()
            val artistFlow = runCatching { preferences.preferredMusicArtists }.getOrNull() ?: emptyFlow<List<String>>()
            combine(
                langFlow.onStart { emit(emptyList()) },
                artistFlow.onStart { emit(emptyList()) }
            ) { rawLangs: List<String>, rawArtists: List<String> ->
                val langs = rawLangs.mapNotNull { MusicLanguage.fromDisplayName(it) }.distinct()
                val artists = rawArtists.map { ArtistIdentityNormalizer.canonicalDisplayName(it) }
                    .filter { it.isNotBlank() }
                    .distinctBy { ArtistIdentityNormalizer.canonicalKey(it) }
                langs to artists
            }.distinctUntilChanged().collect { (langs, artists) ->
                val changed = explicitPreferredLanguages != langs || explicitPreferredArtists != artists
                explicitPreferredLanguages = langs
                explicitPreferredArtists = artists

                val profile = recomputeTasteProfile()
                updateDynamicCategories(profile)
                if (changed && (langs.isNotEmpty() || artists.isNotEmpty())) {
                    updateDynamicArtists(profile)
                    rebuildShelves()
                }
            }
        }
    }

    private fun updateDynamicCategories(profile: PersonalizedTasteProfile) {
        val dynamicCategories = DynamicShelfPlanner.computeCategories(profile)
        _uiState.update { state ->
            val validSelected = if (dynamicCategories.contains(state.selectedCategory)) {
                state.selectedCategory
            } else {
                "All"
            }
            state.copy(
                availableCategories = dynamicCategories,
                selectedCategory = validSelected,
                isPlaylistMixesReady = playlistSongs.isNotEmpty() || favoriteSongs.isNotEmpty()
            )
        }
    }

    /**
     * Called immediately after completing first-launch onboarding or updating Music Preferences
     * in Settings. Invalidates only personalized discovery caches while keeping Downloads,
     * Local Music, Favorites, Playback History, and Accounts untouched.
     */
    fun applyExplicitPreferencesAndCreateFeed(
        languages: List<MusicLanguage>,
        artists: List<String>
    ) {
        viewModelScope.launch {
            explicitPreferredLanguages = languages.distinct()
            explicitPreferredArtists = artists.map { ArtistIdentityNormalizer.canonicalDisplayName(it) }
                .filter { it.isNotBlank() }
                .distinctBy { ArtistIdentityNormalizer.canonicalKey(it) }

            val profile = recomputeTasteProfile()
            updateDynamicCategories(profile)
            _uiState.update {
                it.copy(
                    isCreatingPersonalizedFeed = true,
                    isInitialLoading = true,
                    hasReachedEndOfFeed = false,
                    errorMessage = null
                )
            }

            isShowingWarmSnapshot = false
            lastSavedSnapshotHash = 0
            homeFeedCacheManager.invalidatePersonalizedRecommendations()
            shelfCache.clear()
            verifiedShelfKeys.clear()
            artistCache.clear()
            plannedSpecsByCategory.clear()
            sessionDiscoveredArtists.clear()
            sessionDiscoveredSeeds.clear()
            sessionSeenTrackIdentities.clear()
            usedArtistSeedKeys.clear()
            usedSongSeedIds.clear()
            currentFeedBatch = 0
            consecutiveLowYieldBatches = 0
            lastResolvedArtistSignature = ""

            if (playbackEngine.isOnlineNow()) {
                val lastPublishMs = java.util.concurrent.atomic.AtomicLong(0L)
                try {
                    // Bound initial blocking wait cleanly so slow providers never freeze HomeScreen
                    kotlinx.coroutines.withTimeoutOrNull(6_000L) {
                        fetchFeedBatch(0, forceRefresh = true) {
                            publishIncrementalShelvesIfReady(lastPublishMs, clearCreatingFlag = true)
                        }
                    }
                    rebuildShelves()
                } finally {
                    _uiState.update {
                        it.copy(
                            isCreatingPersonalizedFeed = false,
                            isInitialLoading = false
                        )
                    }
                }
            } else {
                pendingFeedRecovery = true
                _uiState.update {
                    it.copy(
                        isOfflineMode = true,
                        isCreatingPersonalizedFeed = false,
                        isInitialLoading = false
                    )
                }
            }
        }
    }

    private fun safeRecentSearchesFlow(): Flow<List<RecentSearchItem>> {
        return if (::searchHistoryRepository.isInitialized) {
            searchHistoryRepository.recentSearches
        } else {
            flowOf(emptyList())
        }
    }

    private fun loadPersistedSignals() {
        viewModelScope.launch(Dispatchers.IO) {
            val bundle = homeFeedCacheManager.loadDiscoverySignals()
            if (bundle.interactions.isNotEmpty()) {
                interactionSignals.clear()
                interactionSignals.addAll(bundle.interactions)
            }
            dislikedSongIds.addAll(bundle.dislikedSongIds)
            dismissedShelfIds.addAll(bundle.dismissedShelfIds)
            recomputeTasteProfile()
            rebuildShelves()
        }
    }

    private fun scheduleSignalsPersist() {
        signalPersistJob?.cancel()
        signalPersistJob = viewModelScope.launch(Dispatchers.IO) {
            delay(1_200L)
            homeFeedCacheManager.saveDiscoverySignals(
                HomeFeedCacheManager.DiscoverySignalsBundle(
                    interactions = interactionSignals.toList(),
                    dislikedSongIds = dislikedSongIds.toSet(),
                    dismissedShelfIds = dismissedShelfIds.toSet()
                )
            )
        }
    }

    private fun observePlaybackInteractions() {
        viewModelScope.launch(Dispatchers.Default) {
            var previousSong: Song? = null
            var previousStartedAt = 0L
            val sessionPlayCounts = HashMap<String, Int>()

            playbackEngine.currentSongFlow.collect { incoming ->
                val now = System.currentTimeMillis()
                val finished = previousSong
                if (finished != null && incoming?.id != finished.id) {
                    val elapsedMs = (now - previousStartedAt).coerceAtLeast(0L)
                    val progress = runCatching { playbackEngine.playbackProgress.value }.getOrNull()
                    val durationMs = progress?.durationMs?.takeIf { it > 0L } ?: finished.durationMs
                    val positionMs = progress?.positionMs?.coerceAtLeast(0L) ?: elapsedMs

                    val playCompleted = (durationMs > 0L && positionMs >= (durationMs * 0.70).toLong()) ||
                        elapsedMs >= 90_000L
                    val earlySkip = durationMs > 60_000L && elapsedMs in 2_000L..24_999L && !playCompleted
                    val count = (sessionPlayCounts[finished.id] ?: 0) + 1
                    sessionPlayCounts[finished.id] = count

                    if (playCompleted || earlySkip || count > 1) {
                        interactionSignals.add(
                            TrackInteractionSignal(
                                songId = finished.id,
                                title = finished.title,
                                artist = finished.artist,
                                album = finished.album,
                                playCompleted = playCompleted,
                                repeatedPlay = count > 1 || finished.playCount >= 2L,
                                earlySkip = earlySkip,
                                timestampMs = now
                            )
                        )
                        while (interactionSignals.size > HomeFeedCacheManager.MAX_INTERACTION_SIGNALS) {
                            interactionSignals.removeAt(0)
                        }
                        recomputeTasteProfile()
                        scheduleSignalsPersist()
                    }
                }
                if (incoming != null && incoming.id != previousSong?.id) {
                    previousSong = incoming
                    previousStartedAt = now
                } else if (incoming == null) {
                    previousSong = null
                }
            }
        }
    }

    private fun observeConnectivityRecovery() {
        viewModelScope.launch {
            runCatching { playbackEngine.connectivityState }.getOrNull()?.collect { state ->
                val offline = !state.isOnlineAndValidated
                _uiState.update { it.copy(isOfflineMode = offline) }
                if (!offline && (pendingFeedRecovery || shelfCache.isEmpty())) {
                    pendingFeedRecovery = false
                    if (shelfCache.isEmpty()) {
                        loadInitialFeed()
                    } else {
                        silentLiveRefresh()
                    }
                }
            }
        }
    }

    private fun observeForegroundLiveSync() {
        viewModelScope.launch {
            // Skip initial sticky true emission; loadInitialFeed owns cold-start cache restore first
            com.lofiq.LofiQApp.isForegroundFlow.drop(1).collect { isForeground ->
                if (isForeground) {
                    checkAndPerformLiveRefresh()
                    startForegroundPeriodicTimer()
                } else {
                    stopForegroundPeriodicTimer()
                }
            }
        }
    }

    private fun startForegroundPeriodicTimer() {
        stopForegroundPeriodicTimer()
        foregroundTimerJob = viewModelScope.launch {
            while (true) {
                delay(10 * 60 * 1000L)
                if (com.lofiq.LofiQApp.isAppInForeground) {
                    checkAndPerformLiveRefresh()
                }
            }
        }
    }

    private fun stopForegroundPeriodicTimer() {
        foregroundTimerJob?.cancel()
        foregroundTimerJob = null
    }

    private fun checkAndPerformLiveRefresh(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && ((now - lastLiveRefreshTime) < 15 * 60 * 1000L || liveRefreshJob?.isActive == true)) {
            return
        }
        lastLiveRefreshTime = now
        liveRefreshJob?.cancel()
        liveRefreshJob = viewModelScope.launch {
            // When cached shelves are already populated, yield initial startup/scroll headroom first
            if (!force && shelfCache.isNotEmpty()) {
                delay(3_200L)
            }
            silentLiveRefresh(forceRefresh = force)
            lastLiveRefreshTime = System.currentTimeMillis()
        }
    }

    private fun observeAccountChanges() {
        viewModelScope.launch(Dispatchers.Default) {
            combine(spotifyAccount, userAccount) { sp, yt -> sp to yt }
                .distinctUntilChanged { old, new ->
                    old.first.isLoggedIn == new.first.isLoggedIn &&
                        old.second.isLoggedIn == new.second.isLoggedIn &&
                        old.first.name == new.first.name &&
                        old.second.email == new.second.email
                }
                .collect { (sp, yt) ->
                    val newScope = resolveActiveAccountScope()
                    runCatching { preferences.setPreferenceAccountScope(newScope) }
                    val accountLoggedIn = sp.isLoggedIn || yt.isLoggedIn
                    if (isShowingWarmSnapshot &&
                        warmSnapshotAccountScope.isNotBlank() &&
                        accountLoggedIn &&
                        newScope != warmSnapshotAccountScope
                    ) {
                        isShowingWarmSnapshot = false
                        warmSnapshotAccountScope = ""
                        lastSavedSnapshotHash = 0
                        homeFeedCacheManager.invalidateLastHomeSnapshot()
                        shelfCache.clear()
                        verifiedShelfKeys.clear()
                        artistCache.clear()
                    }
                    if (sp.isLoggedIn) refreshSpotifyPersonalization(force = false)
                    if (yt.isLoggedIn) refreshYouTubePersonalization(force = false)
                    rebuildShelves()
                }
        }
    }

    private fun refreshSpotifyPersonalization(force: Boolean = false) {
        if (!force && homeFeedCacheManager.isShelfFresh("spotify_recommendations") &&
            shelfCache.containsKey("spotify_recommendations")
        ) {
            return
        }
        if (spotifyPersonalizationJob?.isActive == true && !force) return
        spotifyPersonalizationJob?.cancel()
        spotifyPersonalizationJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val spotifyFavorites = favoriteSongs.asSequence()
                    .filter { it.providerId == "spotify" || it.id.startsWith("sp_") }
                    .take(100)
                    .toList()
                val topArtist = spotifyFavorites
                    .flatMap { ArtistIdentityNormalizer.extractArtists(it.artist) }
                    .groupingBy { ArtistIdentityNormalizer.canonicalKey(it) }
                    .eachCount()
                    .maxByOrNull { it.value }
                    ?.key
                    ?.let { key ->
                        spotifyFavorites.flatMap { ArtistIdentityNormalizer.extractArtists(it.artist) }
                            .firstOrNull { ArtistIdentityNormalizer.canonicalKey(it) == key }
                    }

                val recommended = when {
                    topArtist != null -> musicRepository.searchSongs("$topArtist hits songs", limit = 18)
                    spotifyFavorites.isNotEmpty() -> musicRepository.getRelatedSongs(spotifyFavorites.first(), limit = 18)
                    else -> emptyList()
                }
                if (recommended.isNotEmpty()) {
                    shelfCache["spotify_recommendations"] = recommended
                    homeFeedCacheManager.saveShelfWithTtl(
                        "spotify_recommendations",
                        recommended,
                        PlannedShelfSpec.DEFAULT_PERSONALIZED_TTL_MS
                    )
                    rebuildShelves()
                }
            } catch (e: Exception) {
                LofiQLogger.w(LofiQLogger.Category.UI, "Error refreshing Spotify recommendations: ${e.message}")
            }
        }
    }

    private fun refreshYouTubePersonalization(force: Boolean = false) {
        if (!force && homeFeedCacheManager.isShelfFresh("youtube_mix") &&
            shelfCache.containsKey("youtube_mix")
        ) {
            return
        }
        if (youtubePersonalizationJob?.isActive == true && !force) return
        youtubePersonalizationJob?.cancel()
        youtubePersonalizationJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val ytFavorites = favoriteSongs.asSequence().filter {
                    !it.id.startsWith("sp_") && !it.id.startsWith("local_") &&
                        it.providerId != "local_download" && it.providerId != "spotify" && it.providerId != "local"
                }.take(50).toList()
                val seed = ytFavorites.firstOrNull() ?: historySongs.firstOrNull()
                if (seed != null) {
                    val recommended = musicRepository.getRelatedSongs(seed, limit = 18)
                    if (recommended.isNotEmpty()) {
                        shelfCache["youtube_mix"] = recommended
                        homeFeedCacheManager.saveShelfWithTtl(
                            "youtube_mix",
                            recommended,
                            PlannedShelfSpec.DEFAULT_PERSONALIZED_TTL_MS
                        )
                        rebuildShelves()
                    }
                }
            } catch (e: Exception) {
                LofiQLogger.w(LofiQLogger.Category.UI, "Error refreshing YouTube Music mix: ${e.message}")
            }
        }
    }

    private fun observeLocalData() {
        viewModelScope.launch(Dispatchers.Default) {
            val playlistFlow = libraryRepository.observePlaylists()
            combine(
                libraryRepository.observeHistory(),
                libraryRepository.observeFavorites(),
                libraryRepository.observeDownloads(),
                playlistFlow,
                safeRecentSearchesFlow()
            ) { history, favorites, downloads, _, searches ->
                SignalSnapshot(history, favorites, downloads, searches)
            }.distinctUntilChanged { old, new ->
                old.history.map { it.id } == new.history.map { it.id } &&
                    old.favorites.map { it.id } == new.favorites.map { it.id } &&
                    old.downloads.size == new.downloads.size &&
                    old.searches.size == new.searches.size
            }.collect { snapshot ->
                historySongs = snapshot.history
                favoriteSongs = snapshot.favorites
                downloadedSongs = snapshot.downloads
                recentSearchItems = snapshot.searches
                playlistSongs = withContext(Dispatchers.IO) { libraryRepository.getAllPlaylistSongsSync() }

                val prevTopKey = currentTasteProfile.topArtists.firstOrNull()?.canonicalKey
                val prevLang = currentTasteProfile.languageProfile.dominantLanguage
                val profile = recomputeTasteProfile()
                val newTopKey = profile.topArtists.firstOrNull()?.canonicalKey
                val newLang = profile.languageProfile.dominantLanguage

                // Auto-bootstrap onboarding state & inferred taste for existing users updating LofiQ
                val hasExistingUserData = snapshot.history.isNotEmpty() ||
                    snapshot.favorites.isNotEmpty() ||
                    snapshot.downloads.isNotEmpty() ||
                    playlistSongs.isNotEmpty() ||
                    userAccount.value.isLoggedIn ||
                    spotifyAccount.value.isLoggedIn
                if (hasExistingUserData) {
                    val activeScope = resolveActiveAccountScope()
                    val inferredLangs = profile.languageProfile.significantLanguages(0.14).map { it.displayName }
                    val inferredArtists = profile.topArtists.take(5).map { it.displayName }
                    viewModelScope.launch(Dispatchers.IO) {
                        runCatching {
                            preferences.bootstrapExistingUserIfNeeded(
                                inferredLanguages = inferredLangs,
                                inferredArtists = inferredArtists,
                                accountScope = activeScope
                            )
                        }
                    }
                }

                updateDynamicCategories(profile)

                val isFirstLocalSnapshot = !hasReceivedLocalData
                hasReceivedLocalData = true

                if ((prevTopKey != newTopKey || prevLang != newLang || artistCache.isEmpty()) &&
                    playbackEngine.isOnlineNow()
                ) {
                    updateDynamicArtists(profile)
                }

                if (isFirstLocalSnapshot && hasHydratedDiskOrLiveFeed && isShowingWarmSnapshot) {
                    isShowingWarmSnapshot = false
                    rebuildShelves(forceImmediateReplace = true)
                } else {
                    rebuildShelves()
                }
            }
        }
    }

    private data class SignalSnapshot(
        val history: List<Song>,
        val favorites: List<Song>,
        val downloads: List<Song>,
        val searches: List<RecentSearchItem>
    )

    private fun resolveActiveAccountScope(): String {
        val yt = userAccount.value
        if (yt.isLoggedIn) return "yt_${ArtistIdentityNormalizer.canonicalKey((yt.email ?: "").ifBlank { yt.name }).ifBlank { "user" }}"
        val sp = spotifyAccount.value
        if (sp.isLoggedIn) return "sp_${ArtistIdentityNormalizer.canonicalKey(sp.name).ifBlank { "user" }}"
        return "guest"
    }

    private fun recomputeTasteProfile(): PersonalizedTasteProfile {
        val profile = UserTasteProfiler.buildProfile(
            TasteSignalInput(
                history = historySongs.take(120),
                favorites = favoriteSongs.take(200),
                playlistSongs = playlistSongs.take(200),
                downloads = downloadedSongs.take(100),
                recentSearches = recentSearchItems,
                interactions = interactionSignals.toList(),
                explicitPreferredLanguages = explicitPreferredLanguages,
                explicitPreferredArtists = explicitPreferredArtists,
                dislikedSongIds = dislikedSongIds.toSet(),
                dismissedShelfIds = dismissedShelfIds.toSet()
            )
        )
        currentTasteProfile = profile
        return profile
    }

    /**
     * Resolves verified artist portraits ONLY via dedicated artist identity lookup.
     * Strictly refuses to fall back to random song artwork thumbnails when portrait lookup fails.
     */
    private fun updateDynamicArtists(profile: PersonalizedTasteProfile) {
        val relevantLangs = DynamicShelfPlanner.computeRelevantLanguagePool(profile)
        val languageSuggestions = com.lofiq.feature.home.discovery.OnboardingCatalog.suggestedArtistsForLanguages(
            languages = relevantLangs,
            limit = 12
        )
        val artistNames = buildList {
            profile.explicitArtists.forEach { add(it) }
            profile.topArtists.forEach { add(it.displayName) }
            languageSuggestions.forEach { add(it) }
            DEFAULT_POPULAR_ARTISTS.forEach { add(it) }
        }
        val normalizedUnique = mutableListOf<Pair<String, String>>()
        val seenKeys = HashSet<String>()
        for (rawName in artistNames) {
            ArtistIdentityNormalizer.extractArtists(rawName).forEach { cleanName ->
                val key = ArtistIdentityNormalizer.canonicalKey(cleanName)
                if (key.isNotBlank() && seenKeys.add(key) && normalizedUnique.size < 12) {
                    normalizedUnique += key to ArtistIdentityNormalizer.canonicalDisplayName(cleanName)
                }
            }
        }
        val signature = normalizedUnique.joinToString(",") { it.first }
        val hasMissingPortraits = artistCache.any {
            !com.lofiq.data.artist.ArtistImageProvider.isValidPortraitUrl(it.artworkUrl)
        }
        if (signature == lastResolvedArtistSignature && artistCache.isNotEmpty() && !hasMissingPortraits) return
        lastResolvedArtistSignature = signature

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val resolvedArtists = coroutineScope {
                    normalizedUnique.map { (key, displayName) ->
                        async {
                            networkFetchSemaphore.withPermit {
                                val matchingAffinity = profile.topArtists.firstOrNull { it.canonicalKey == key }
                                val artistProfile = artistImageProvider.resolveArtistProfile(displayName)
                                val canonicalName = ArtistIdentityNormalizer.canonicalDisplayName(
                                    artistProfile.displayName.ifBlank { displayName }
                                )
                                ArtistCardData(
                                    id = artistProfile.canonicalId.ifBlank { "artist_$key" },
                                    name = canonicalName,
                                    subtitle = when {
                                        matchingAffinity != null && matchingAffinity.score >= 8.0 -> "Top Artist in Your Mix"
                                        matchingAffinity != null -> "From Your Listening"
                                        else -> "Featured Artist"
                                    },
                                    // Verified artist portrait ONLY — blank triggers clean monogram ArtistAvatar.
                                    artworkUrl = artistProfile.portraitUrl,
                                    songs = matchingAffinity?.sampleSongs ?: emptyList()
                                )
                            }
                        }
                    }.awaitAll()
                }.distinctBy { ArtistIdentityNormalizer.canonicalKey(it.name) }

                if (resolvedArtists.isNotEmpty()) {
                    artistCache.clear()
                    artistCache.addAll(resolvedArtists)
                    homeFeedCacheManager.saveArtists(resolvedArtists)
                    rebuildShelves()
                }
            } catch (e: Exception) {
                LofiQLogger.w(LofiQLogger.Category.UI, "Error updating dynamic artists: ${e.message}")
            }
        }
    }

    private fun hydratePlannedSpecsForOfflineOrWarmStart(category: String = _uiState.value.selectedCategory) {
        val profile = recomputeTasteProfile()
        val currentYear = Calendar.getInstance().get(Calendar.YEAR)
        val bucket = plannedSpecsByCategory.getOrPut(category) { CopyOnWriteArrayList() }
        val existingKeys = bucket.map { it.cacheKey }.toMutableSet()
        // Hydrate batch 0..2 specs whose cache keys are already present in shelfCache (for instant offline/warm startup)
        for (b in 0..2) {
            val specs = DynamicShelfPlanner.planBatch(
                profile = profile,
                selectedCategory = category,
                batch = b,
                currentYear = currentYear,
                alreadyPlannedKeys = existingKeys,
                sessionSeed = sessionSeed
            )
            specs.forEach { spec ->
                if ((b == 0 || shelfCache.containsKey(spec.cacheKey)) && existingKeys.add(spec.cacheKey)) {
                    bucket.add(spec)
                }
            }
        }
    }

    fun loadInitialFeed() {
        // 1. Instant in-memory snapshot or memory shelf cache (<1ms)
        restoreWarmSnapshotIfAvailable()
        val memShelves = homeFeedCacheManager.getMemoryCachedShelves()
        val memArtists = homeFeedCacheManager.getMemoryCachedArtists()
        if (memShelves.isNotEmpty()) {
            shelfCache.putAll(memShelves)
            verifiedShelfKeys.addAll(memShelves.keys)
            if (memArtists.isNotEmpty()) {
                artistCache.clear()
                artistCache.addAll(
                    memArtists.map { artist ->
                        artist.copy(
                            artworkUrl = artist.artworkUrl.takeIf {
                                com.lofiq.data.artist.ArtistImageProvider.isValidPortraitUrl(it)
                            }.orEmpty()
                        )
                    }
                )
            }
            hydratePlannedSpecsForOfflineOrWarmStart("All")
            hasHydratedDiskOrLiveFeed = true
            if (hasReceivedLocalData || !isShowingWarmSnapshot) {
                isShowingWarmSnapshot = false
                rebuildShelves(forceImmediateReplace = true)
            }
            _uiState.update { it.copy(isInitialLoading = false) }
        }

        // 2. Fast single-file last-Home snapshot (<5ms) + Room batch restore + silent background refresh
        viewModelScope.launch(Dispatchers.Default) {
            if (_uiState.value.shelves.isEmpty()) {
                val diskSnap = runCatching { homeFeedCacheManager.prewarmLastHomeSnapshot() }.getOrNull()
                if (diskSnap != null && diskSnap.shelves.isNotEmpty()) {
                    applyWarmHomeSnapshot(diskSnap)
                }
            }

            if (shelfCache.isEmpty()) {
                val (diskShelves, diskArtists) = homeFeedCacheManager.loadFromDisk()
                if (diskShelves.isNotEmpty()) {
                    shelfCache.putAll(diskShelves)
                    verifiedShelfKeys.addAll(diskShelves.keys)
                    if (diskArtists.isNotEmpty()) {
                        artistCache.clear()
                        artistCache.addAll(
                            diskArtists.map { artist ->
                                artist.copy(
                                    artworkUrl = artist.artworkUrl.takeIf {
                                        com.lofiq.data.artist.ArtistImageProvider.isValidPortraitUrl(it)
                                    }.orEmpty()
                                )
                            }
                        )
                    }
                    hydratePlannedSpecsForOfflineOrWarmStart("All")
                    hasHydratedDiskOrLiveFeed = true
                    if (hasReceivedLocalData || _uiState.value.shelves.isEmpty()) {
                        isShowingWarmSnapshot = false
                        rebuildShelves(forceImmediateReplace = true)
                    }
                    _uiState.update { it.copy(isInitialLoading = false) }
                }
            }

            hasHydratedDiskOrLiveFeed = true

            if (!playbackEngine.isOnlineNow()) {
                pendingFeedRecovery = true
                if (hasReceivedLocalData) {
                    isShowingWarmSnapshot = false
                }
                _uiState.update {
                    it.copy(
                        isInitialLoading = false,
                        isOfflineMode = true,
                        errorMessage = if (shelfCache.isEmpty() && _uiState.value.shelves.isEmpty() && historySongs.isEmpty() && downloadedSongs.isEmpty()) {
                            "You're offline. Connect to Wi-Fi or mobile data to browse online music."
                        } else null
                    )
                }
                return@launch
            }

            if (shelfCache.isEmpty() && _uiState.value.shelves.isEmpty()) {
                _uiState.update { it.copy(isInitialLoading = true, isOfflineMode = false, errorMessage = null) }
                isShowingWarmSnapshot = false
                val lastPublishMs = java.util.concurrent.atomic.AtomicLong(0L)
                try {
                    kotlinx.coroutines.withTimeoutOrNull(6_000L) {
                        fetchFeedBatch(0, forceRefresh = false) {
                            publishIncrementalShelvesIfReady(lastPublishMs, clearCreatingFlag = false)
                        }
                    }
                    rebuildShelves()
                } finally {
                    _uiState.update { it.copy(isInitialLoading = false) }
                }
            } else {
                _uiState.update { it.copy(isInitialLoading = false, isOfflineMode = false, errorMessage = null) }
                checkAndPerformLiveRefresh(force = false)
            }
        }
    }

    /**
     * Triggered when user double-taps the Home tab or circular Home button while on HomeScreen.
     * Debounces rapid duplicate double-taps and stays offline-safe without retry loops.
     */
    fun refreshFromHomeDoubleTap(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (!playbackEngine.isOnlineNow()) {
            pendingFeedRecovery = true
            _uiState.update { it.copy(isRefreshing = false, isOfflineMode = true) }
            return false
        }
        if (_uiState.value.isRefreshing || (nowMs - lastDoubleTapRefreshTime) < 2_500L) {
            return false
        }
        lastDoubleTapRefreshTime = nowMs
        refreshFeed()
        return true
    }

    fun refreshFeed() {
        loadMoreJob?.cancel()
        isLoadingMoreShelves = false
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            if (!playbackEngine.isOnlineNow()) {
                pendingFeedRecovery = true
                _uiState.update {
                    it.copy(
                        isRefreshing = false,
                        isLoadingMore = false,
                        isOfflineMode = true,
                        errorMessage = if (shelfCache.isEmpty()) {
                            "You're offline. Connect to Wi-Fi or mobile data to refresh recommendations."
                        } else null
                    )
                }
                return@launch
            }
            _uiState.update {
                it.copy(
                    isRefreshing = true,
                    isLoadingMore = false,
                    isOfflineMode = false,
                    errorMessage = null,
                    hasReachedEndOfFeed = false
                )
            }
            currentFeedBatch = 0
            consecutiveLowYieldBatches = 0
            sessionSeed++
            viewportFirstShelfIndex = 0
            viewportLastShelfIndex = 8
            lastWindowAnchorIndex = 0
            sessionDiscoveredArtists.clear()
            sessionDiscoveredSeeds.clear()
            sessionSeenTrackIdentities.clear()
            usedArtistSeedKeys.clear()
            usedSongSeedIds.clear()
            val category = _uiState.value.selectedCategory
            plannedSpecsByCategory[category]?.clear()

            if (category == "All") {
                silentLiveRefresh(forceRefresh = true)
            } else {
                fetchCategoryBatch(category, batch = 0, forceRefresh = true)
            }
            lastLiveRefreshTime = System.currentTimeMillis()
            _uiState.update { it.copy(isRefreshing = false) }
        }
    }

    fun selectCategory(category: String) {
        if (_uiState.value.selectedCategory == category) return
        isShowingWarmSnapshot = false
        _uiState.update {
            it.copy(
                selectedCategory = category,
                hasReachedEndOfFeed = false,
                isLoadingMore = false
            )
        }
        currentFeedBatch = 0
        consecutiveLowYieldBatches = 0
        viewportFirstShelfIndex = 0
        viewportLastShelfIndex = 8
        lastWindowAnchorIndex = 0
        hydratePlannedSpecsForOfflineOrWarmStart(category)
        rebuildShelves(forceImmediateReplace = true)
        if (playbackEngine.isOnlineNow()) {
            viewModelScope.launch {
                fetchCategoryBatch(category, batch = 0, forceRefresh = false)
            }
        }
    }

    fun onVisibleShelfWindow(firstShelfIndex: Int, lastShelfIndex: Int) {
        viewportFirstShelfIndex = firstShelfIndex.coerceAtLeast(0)
        viewportLastShelfIndex = lastShelfIndex.coerceAtLeast(viewportFirstShelfIndex)

        val currentShelves = _uiState.value.shelves
        if (currentShelves.isEmpty()) return

        val rehydrateStart = (viewportFirstShelfIndex - 4).coerceAtLeast(0)
        val rehydrateEnd = (viewportLastShelfIndex + 4).coerceAtMost(currentShelves.size - 1)
        val specs = plannedSpecsByCategory[_uiState.value.selectedCategory].orEmpty().toList()
        val needsRehydrate = (rehydrateStart..rehydrateEnd).mapNotNull { idx ->
            val shelf = currentShelves.getOrNull(idx) ?: return@mapNotNull null
            if (!shelf.isDehydrated) return@mapNotNull null
            specs.firstOrNull { it.shelfId == shelf.id }
        }

        if (needsRehydrate.isNotEmpty()) {
            rehydrateShelves(needsRehydrate)
        } else if (currentShelves.size > MAX_ACTIVE_HYDRATED_SHELVES &&
            kotlin.math.abs(viewportFirstShelfIndex - lastWindowAnchorIndex) >= 6
        ) {
            lastWindowAnchorIndex = viewportFirstShelfIndex
            rebuildShelves()
        }
    }

    private fun rehydrateShelves(specsToRestore: List<PlannedShelfSpec>) {
        val pendingSpecs = specsToRestore.filter { rehydratingCacheKeys.add(it.cacheKey) }
        if (pendingSpecs.isEmpty()) return

        viewModelScope.launch(Dispatchers.IO) {
            var restoredAny = false
            try {
                for (spec in pendingSpecs) {
                    val diskSongs = homeFeedCacheManager.loadSingleShelfFromDisk(spec.cacheKey)
                    val songs = if (!diskSongs.isNullOrEmpty()) {
                        diskSongs
                    } else if (playbackEngine.isOnlineNow()) {
                        val fetched = networkFetchSemaphore.withPermit {
                            fetchSongsForSpec(spec, currentTasteProfile)
                        }
                        val ranked = UserTasteProfiler.rankAndDiversifyTracks(
                            candidates = fetched.filterNot { dislikedSongIds.contains(it.id) },
                            profile = currentTasteProfile,
                            preferredLanguage = spec.language,
                            limit = spec.limit
                        )
                        if (ranked.isNotEmpty()) {
                            homeFeedCacheManager.saveShelfWithTtl(spec.cacheKey, ranked, spec.ttlMs)
                        }
                        ranked
                    } else {
                        emptyList()
                    }
                    if (songs.isNotEmpty()) {
                        shelfCache[spec.cacheKey] = songs
                        verifiedShelfKeys.add(spec.cacheKey)
                        restoredAny = true
                    }
                }
                if (restoredAny) {
                    lastWindowAnchorIndex = viewportFirstShelfIndex
                    rebuildShelves()
                }
            } finally {
                pendingSpecs.forEach { rehydratingCacheKeys.remove(it.cacheKey) }
            }
        }
    }

    fun loadMoreShelves() {
        if (isLoadingMoreShelves || _uiState.value.isInitialLoading || _uiState.value.hasReachedEndOfFeed) return
        if (_uiState.value.shelves.size >= MAX_SESSION_DISCOVERY_SHELVES) {
            _uiState.update { it.copy(hasReachedEndOfFeed = true, isLoadingMore = false) }
            return
        }
        if (!playbackEngine.isOnlineNow()) {
            pendingFeedRecovery = true
            _uiState.update { it.copy(isOfflineMode = true, isLoadingMore = false) }
            return
        }

        loadMoreJob?.cancel()
        loadMoreJob = viewModelScope.launch {
            isLoadingMoreShelves = true
            _uiState.update { it.copy(isLoadingMore = true) }
            try {
                currentFeedBatch++
                val category = _uiState.value.selectedCategory
                val result = if (category == "All") {
                    fetchFeedBatch(currentFeedBatch, forceRefresh = false)
                } else {
                    fetchCategoryBatch(category, currentFeedBatch, forceRefresh = false)
                }

                if (result.plannedCount == 0) {
                    // Planner exhausted all unique seed/angle/facet queries for this session
                    _uiState.update { it.copy(hasReachedEndOfFeed = true) }
                } else {
                    if (result.novelShelfCount == 0) {
                        consecutiveLowYieldBatches++
                    } else {
                        consecutiveLowYieldBatches = 0
                    }
                    if (consecutiveLowYieldBatches >= ContinuousDiscoveryPager.MAX_CONSECUTIVE_LOW_YIELD_BATCHES ||
                        _uiState.value.shelves.size >= MAX_SESSION_DISCOVERY_SHELVES
                    ) {
                        _uiState.update { it.copy(hasReachedEndOfFeed = true) }
                    }
                }
            } finally {
                _uiState.update { it.copy(isLoadingMore = false) }
                isLoadingMoreShelves = false
            }
        }
    }

    private data class BatchExecutionResult(
        val plannedCount: Int,
        val novelShelfCount: Int
    )

    private suspend fun silentLiveRefresh(forceRefresh: Boolean = false) = withContext(Dispatchers.Default) {
        try {
            val profile = recomputeTasteProfile()
            val currentYear = Calendar.getInstance().get(Calendar.YEAR)
            val specs = DynamicShelfPlanner.planBatch(
                profile = profile,
                selectedCategory = "All",
                batch = 0,
                currentYear = currentYear,
                alreadyPlannedKeys = emptySet(),
                sessionSeed = sessionSeed,
                sessionDiscoveredArtists = sessionDiscoveredArtists.toList(),
                sessionDiscoveredSeeds = sessionDiscoveredSeeds.toList()
            )
            executePlannedSpecs(category = "All", specs = specs, forceRefresh = forceRefresh)
            updateDynamicArtists(profile)
            if (spotifyAccount.value.isLoggedIn) refreshSpotifyPersonalization(force = forceRefresh)
            if (userAccount.value.isLoggedIn) refreshYouTubePersonalization(force = forceRefresh)
            hasHydratedDiskOrLiveFeed = true
            isShowingWarmSnapshot = false
            rebuildShelves(forceImmediateReplace = true)
        } catch (e: Exception) {
            LofiQLogger.w(LofiQLogger.Category.UI, "Silent live refresh error: ${e.message}")
        }
    }

    private fun publishIncrementalShelvesIfReady(
        lastPublishMs: java.util.concurrent.atomic.AtomicLong,
        clearCreatingFlag: Boolean
    ) {
        val now = System.currentTimeMillis()
        val prev = lastPublishMs.get()
        if ((now - prev >= 160L || _uiState.value.shelves.isEmpty()) &&
            lastPublishMs.compareAndSet(prev, now)
        ) {
            rebuildShelves()
            if (_uiState.value.shelves.isNotEmpty()) {
                _uiState.update { state ->
                    state.copy(
                        isInitialLoading = false,
                        isCreatingPersonalizedFeed = if (clearCreatingFlag) false else state.isCreatingPersonalizedFeed
                    )
                }
            }
        }
    }

    private suspend fun fetchFeedBatch(
        batch: Int,
        forceRefresh: Boolean,
        onShelfPopulated: (() -> Unit)? = null
    ): BatchExecutionResult = withContext(Dispatchers.Default) {
        val profile = recomputeTasteProfile()
        val currentYear = Calendar.getInstance().get(Calendar.YEAR)
        val existingSpecs = plannedSpecsByCategory.getOrPut("All") { CopyOnWriteArrayList() }
        val alreadyKeys = existingSpecs.map { it.cacheKey }.toSet()

        val specs = DynamicShelfPlanner.planBatch(
            profile = profile,
            selectedCategory = "All",
            batch = batch,
            currentYear = currentYear,
            alreadyPlannedKeys = alreadyKeys,
            sessionSeed = sessionSeed,
            sessionDiscoveredArtists = sessionDiscoveredArtists.toList(),
            sessionDiscoveredSeeds = sessionDiscoveredSeeds.toList()
        )
        if (batch == 0) {
            updateDynamicArtists(profile)
        }
        val novelAdded = executePlannedSpecs(
            category = "All",
            specs = specs,
            forceRefresh = forceRefresh,
            onShelfPopulated = onShelfPopulated
        )
        rebuildShelves()
        return@withContext BatchExecutionResult(plannedCount = specs.size, novelShelfCount = novelAdded)
    }

    private suspend fun fetchCategoryBatch(category: String, batch: Int, forceRefresh: Boolean): BatchExecutionResult {
        if (category == "All") return fetchFeedBatch(batch, forceRefresh)
        return withContext(Dispatchers.Default) {
            val profile = recomputeTasteProfile()
            val currentYear = Calendar.getInstance().get(Calendar.YEAR)
            val existingSpecs = plannedSpecsByCategory.getOrPut(category) { CopyOnWriteArrayList() }
            val alreadyKeys = existingSpecs.map { it.cacheKey }.toSet()

            val specs = DynamicShelfPlanner.planBatch(
                profile = profile,
                selectedCategory = category,
                batch = batch,
                currentYear = currentYear,
                alreadyPlannedKeys = alreadyKeys,
                sessionSeed = sessionSeed,
                sessionDiscoveredArtists = sessionDiscoveredArtists.toList(),
                sessionDiscoveredSeeds = sessionDiscoveredSeeds.toList()
            )
            val novelAdded = executePlannedSpecs(category = category, specs = specs, forceRefresh = forceRefresh)
            rebuildShelves()
            BatchExecutionResult(plannedCount = specs.size, novelShelfCount = novelAdded)
        }
    }

    private suspend fun executePlannedSpecs(
        category: String,
        specs: List<PlannedShelfSpec>,
        forceRefresh: Boolean,
        onShelfPopulated: (() -> Unit)? = null
    ): Int {
        if (specs.isEmpty()) return 0
        val profile = currentTasteProfile
        val categorySpecs = plannedSpecsByCategory.getOrPut(category) { CopyOnWriteArrayList() }

        specs.forEach { spec ->
            if (categorySpecs.none { it.cacheKey == spec.cacheKey }) {
                categorySpecs.add(spec)
            }
            spec.artistFocus?.let { usedArtistSeedKeys.add(ArtistIdentityNormalizer.canonicalKey(it)) }
            spec.seedVideoId?.let { usedSongSeedIds.add(it) }
        }
        profile.topArtists.forEach { usedArtistSeedKeys.add(it.canonicalKey) }
        profile.recentSeedSongs.forEach { usedSongSeedIds.add(it.id) }

        var novelShelfYield = 0
        val toSave = ConcurrentHashMap<String, List<Song>>()
        val ttls = ConcurrentHashMap<String, Long>()
        val newlyFetchedTracks = CopyOnWriteArrayList<Song>()

        coroutineScope {
            specs.map { spec ->
                async(Dispatchers.IO) {
                    val isFresh = !forceRefresh && homeFeedCacheManager.isShelfFresh(spec.cacheKey)
                    val existing = shelfCache[spec.cacheKey] ?: homeFeedCacheManager.getMemoryCachedShelf(spec.cacheKey)
                    if (isFresh && !existing.isNullOrEmpty()) {
                        shelfCache[spec.cacheKey] = existing
                        verifiedShelfKeys.add(spec.cacheKey)
                        val unseenCount = existing.count {
                            !sessionSeenTrackIdentities.contains(ArtistIdentityNormalizer.canonicalTrackIdentity(it))
                        }
                        if (unseenCount >= 2) novelShelfYield++
                        existing.forEach { sessionSeenTrackIdentities.add(ArtistIdentityNormalizer.canonicalTrackIdentity(it)) }
                        return@async
                    }

                    val fetched = networkFetchSemaphore.withPermit {
                        fetchSongsForSpec(spec, profile)
                    }
                    val moodTag = if (spec.type == DiscoveryShelfType.MOOD_MIX) spec.title else null
                    val isArtistShelf = spec.type == DiscoveryShelfType.ARTIST_SPOTLIGHT ||
                        spec.type == DiscoveryShelfType.MORE_FROM_ARTIST
                    val ranked = RecommendationQualityGate.curateCandidates(
                        candidates = fetched.filterNot { dislikedSongIds.contains(it.id) },
                        profile = profile,
                        targetLanguage = spec.language,
                        moodTag = moodTag,
                        allowCrossLanguage = spec.type == DiscoveryShelfType.TRENDING_PREFERRED && profile.explicitLanguages.isEmpty(),
                        maxArtistRepeat = if (isArtistShelf) Int.MAX_VALUE else 3,
                        limit = spec.limit
                    )
                    if (ranked.isNotEmpty()) {
                        shelfCache[spec.cacheKey] = ranked
                        verifiedShelfKeys.add(spec.cacheKey)
                        toSave[spec.cacheKey] = ranked
                        ttls[spec.cacheKey] = spec.ttlMs
                        newlyFetchedTracks.addAll(ranked)

                        val unseenCount = ranked.count {
                            sessionSeenTrackIdentities.add(ArtistIdentityNormalizer.canonicalTrackIdentity(it))
                        }
                        if (unseenCount >= ContinuousDiscoveryPager.MIN_UNIQUE_DISCOVERY_TRACKS ||
                            (unseenCount >= 2 && ranked.size >= 4)
                        ) {
                            novelShelfYield++
                        }
                        onShelfPopulated?.invoke()
                    }
                }
            }.awaitAll()
        }

        if (newlyFetchedTracks.isNotEmpty()) {
            // Harvest fresh artist & radio seeds ONLY from music matching user's relevant languages
            val allowedLangs = RecommendationQualityGate.buildUserAllowedLanguages(profile)
            val relevantTracks = if (allowedLangs.isEmpty()) {
                newlyFetchedTracks
            } else {
                newlyFetchedTracks.filter { track ->
                    val detected = UserTasteProfiler.detectLanguagesFromSong(track)
                    detected.isEmpty() || detected.maxByOrNull { it.value }?.key in allowedLangs
                }
            }
            if (sessionDiscoveredArtists.size < 40 && relevantTracks.isNotEmpty()) {
                val extraArtists = ContinuousDiscoveryPager.extractNovelArtistsFromTracks(
                    tracks = relevantTracks,
                    alreadySeededArtistKeys = usedArtistSeedKeys + sessionDiscoveredArtists.map {
                        ArtistIdentityNormalizer.canonicalKey(it)
                    }.toSet(),
                    maxToExtract = 4
                )
                extraArtists.forEach { name ->
                    if (sessionDiscoveredArtists.size < 40) sessionDiscoveredArtists.add(name)
                }
            }
            if (sessionDiscoveredSeeds.size < 40 && relevantTracks.isNotEmpty()) {
                val extraSeeds = ContinuousDiscoveryPager.extractNovelSeedSongsFromTracks(
                    tracks = relevantTracks,
                    alreadyUsedSeedIds = usedSongSeedIds + sessionDiscoveredSeeds.map { it.id }.toSet(),
                    alreadyUsedCanonicalTracks = emptySet(),
                    maxToExtract = 4
                )
                extraSeeds.forEach { song ->
                    if (sessionDiscoveredSeeds.size < 40) sessionDiscoveredSeeds.add(song)
                }
            }
        }

        if (toSave.isNotEmpty()) {
            homeFeedCacheManager.saveShelvesBatch(toSave, ttls)
        }
        return novelShelfYield
    }

    fun getFullRecentlyPlayedSongs(): List<Song> {
        return historySongs
            .asSequence()
            .filterNot { dislikedSongIds.contains(it.id) }
            .distinctBy { ArtistIdentityNormalizer.canonicalTrackIdentity(it) }
            .take(50)
            .toList()
    }

    private suspend fun fetchShelfSearchPage(
        query: String,
        limit: Int
    ): com.lofiq.core.model.SearchSongsMorePage {
        val paged = runCatching { musicRepository.searchSongsPage(query, limit = limit) }.getOrNull()
        if (paged != null &&
            runCatching { paged.songs.size > 0 && paged.songs.firstOrNull() != null }.getOrDefault(false)
        ) {
            return paged
        }
        val legacy = runCatching { musicRepository.searchSongs(query, limit = limit) }.getOrDefault(emptyList())
        if (legacy.isEmpty()) {
            return paged ?: com.lofiq.core.model.SearchSongsMorePage()
        }
        val cursors = runCatching {
            val pair = musicRepository.getLastPaginationState(query)
            (pair.first as? String)?.takeIf { it.isNotBlank() } to (pair.second as? Int)
        }.getOrNull()
        return com.lofiq.core.model.SearchSongsMorePage(
            songs = legacy,
            nextYoutubeContinuationToken = cursors?.first,
            nextJioSaavnPage = cursors?.second
        )
    }

    private suspend fun fetchSongsForSpec(
        spec: PlannedShelfSpec,
        profile: PersonalizedTasteProfile
    ): List<Song> {
        return try {
            val moodTag = if (spec.type == DiscoveryShelfType.MOOD_MIX) spec.title else null
            var nextYtToken: String? = null
            var nextSaavnPage: Int? = 2
            val raw = when (spec.type) {
                DiscoveryShelfType.TRENDING_PREFERRED -> {
                    val targetLang = spec.language ?: profile.languageProfile.dominantLanguage
                    if (targetLang != null) {
                        val currentYear = Calendar.getInstance().get(Calendar.YEAR)
                        val page = fetchShelfSearchPage(
                            query = "${targetLang.searchPrefix} trending songs $currentYear official audio",
                            limit = spec.limit * 2
                        )
                        nextYtToken = page.nextYoutubeContinuationToken
                        nextSaavnPage = page.nextJioSaavnPage ?: 2
                        page.songs
                    } else {
                        musicRepository.getTrendingSongs(limit = spec.limit)
                    }
                }

                DiscoveryShelfType.BASED_ON_SONG -> {
                    val seedSong = spec.seedVideoId?.let { id ->
                        historySongs.firstOrNull { it.id == id }
                            ?: favoriteSongs.firstOrNull { it.id == id }
                            ?: downloadedSongs.firstOrNull { it.id == id }
                            ?: musicRepository.getSongById(id)
                    }
                    nextYtToken = null
                    nextSaavnPage = 1
                    if (seedSong != null) {
                        musicRepository.getRelatedSongs(seedSong, limit = spec.limit)
                    } else {
                        val page = fetchShelfSearchPage(spec.query, limit = spec.limit)
                        nextYtToken = page.nextYoutubeContinuationToken
                        nextSaavnPage = page.nextJioSaavnPage ?: 2
                        page.songs
                    }
                }

                else -> {
                    val fetchLimit = if (spec.language != null) spec.limit * 2 else spec.limit
                    val page = fetchShelfSearchPage(spec.query, limit = fetchLimit)
                    nextYtToken = page.nextYoutubeContinuationToken
                    nextSaavnPage = page.nextJioSaavnPage ?: 2
                    page.songs
                }
            }

            shelfPaginationStates[spec.shelfId] = ShelfPaginationHelper.ShelfPaginationState(
                shelfId = spec.shelfId,
                cacheKey = spec.cacheKey,
                baseQuery = spec.query,
                type = spec.type,
                language = spec.language,
                artistFocus = spec.artistFocus,
                seedVideoId = spec.seedVideoId,
                moodTag = moodTag,
                nextJioSaavnPage = nextSaavnPage,
                nextYoutubeContinuation = nextYtToken,
                queryVariantIndex = 0,
                loadedPages = 1,
                hasMore = true
            )

            val langFiltered = if (spec.language != null) {
                filterByDetectedLanguage(raw, spec.language, spec.limit)
            } else {
                raw
            }
            langFiltered.take(spec.limit)
        } catch (e: Exception) {
            LofiQLogger.w(LofiQLogger.Category.SEARCH, "Discovery fetch failed for '${spec.cacheKey}': ${e.message}")
            shelfCache[spec.cacheKey] ?: emptyList()
        }
    }

    /**
     * Independently loads the next page of genuine matching tracks for [shelfId] without
     * reloading unrelated Home shelves or resetting horizontal/vertical scroll positions.
     */
    fun loadMoreSongsForShelf(shelfId: String) {
        val spec = plannedSpecsByCategory.values.asSequence()
            .flatten()
            .firstOrNull { it.shelfId == shelfId }
            ?: return

        val existingState = shelfPaginationStates[shelfId] ?: ShelfPaginationHelper.ShelfPaginationState(
            shelfId = spec.shelfId,
            cacheKey = spec.cacheKey,
            baseQuery = spec.query,
            type = spec.type,
            language = spec.language,
            artistFocus = spec.artistFocus,
            seedVideoId = spec.seedVideoId,
            moodTag = if (spec.type == DiscoveryShelfType.MOOD_MIX) spec.title else null,
            nextJioSaavnPage = 2,
            hasMore = true
        )

        if (existingState.isLoadingMore || !existingState.hasMore) return

        if (!playbackEngine.isOnlineNow()) {
            val offlineState = existingState.copy(
                isLoadingMore = false,
                errorMessage = "Offline • Tap to retry"
            )
            shelfPaginationStates[shelfId] = offlineState
            updateShelfPaginationUi(shelfId, null, offlineState)
            return
        }

        val loadingState = existingState.copy(isLoadingMore = true, errorMessage = null)
        shelfPaginationStates[shelfId] = loadingState
        updateShelfPaginationUi(shelfId, null, loadingState)

        shelfPaginationJobs[shelfId]?.cancel()
        shelfPaginationJobs[shelfId] = viewModelScope.launch(Dispatchers.IO) {
            try {
                shelfPaginationSemaphore.withPermit {
                    val currentSongs = shelfCache[spec.cacheKey]
                        ?: _uiState.value.shelves.firstOrNull { it.id == shelfId }?.songs
                        ?: emptyList()
                    val variants = ShelfPaginationHelper.buildQueryVariants(
                        baseQuery = spec.query,
                        type = spec.type,
                        artistFocus = spec.artistFocus,
                        language = spec.language,
                        moodTag = existingState.moodTag
                    )

                    var cursorYt = existingState.nextYoutubeContinuation
                    var cursorSaavn = existingState.nextJioSaavnPage
                    var variantIdx = existingState.queryVariantIndex
                    var aggregatedNew = emptyList<Song>()
                    var attempts = 0
                    val seenIds = currentSongs.mapTo(HashSet()) { it.id }

                    while (aggregatedNew.isEmpty() && attempts < 2) {
                        attempts++
                        val activeQuery = variants.getOrElse(variantIdx) { spec.query }
                        val pageResult = if (!cursorYt.isNullOrBlank() || cursorSaavn != null) {
                            musicRepository.loadMoreSearchSongs(
                                query = activeQuery,
                                youtubeContinuationToken = cursorYt,
                                jiosaavnNextPage = cursorSaavn,
                                alreadySeenIds = seenIds,
                                limit = 24
                            )
                        } else if (variantIdx + 1 < variants.size) {
                            variantIdx++
                            val nextVariantQuery = variants[variantIdx]
                            fetchShelfSearchPage(nextVariantQuery, limit = 24)
                        } else {
                            break
                        }

                        cursorYt = pageResult.nextYoutubeContinuationToken
                        cursorSaavn = pageResult.nextJioSaavnPage

                        val filtered = ShelfPaginationHelper.filterAppendedCandidates(
                            candidates = pageResult.songs,
                            alreadyPresentSongs = currentSongs,
                            profile = currentTasteProfile,
                            dislikedSongIds = dislikedSongIds.toSet(),
                            targetLanguage = spec.language,
                            artistFocus = spec.artistFocus,
                            moodTag = existingState.moodTag
                        )
                        if (filtered.isNotEmpty()) {
                            aggregatedNew = filtered
                            break
                        }
                        // Advance cursor cleanly to next query variant when current cursor runs out
                        if (cursorYt.isNullOrBlank() && cursorSaavn == null) {
                            if (variantIdx + 1 < variants.size) {
                                variantIdx++
                                cursorSaavn = 1
                                cursorYt = null
                            } else {
                                break
                            }
                        }
                    }

                    val updatedList = if (aggregatedNew.isNotEmpty()) {
                        currentSongs + aggregatedNew
                    } else {
                        currentSongs
                    }
                    if (aggregatedNew.isNotEmpty()) {
                        shelfCache[spec.cacheKey] = updatedList
                        verifiedShelfKeys.add(spec.cacheKey)
                        runCatching {
                            homeFeedCacheManager.saveShelfWithTtl(spec.cacheKey, updatedList, spec.ttlMs)
                        }
                    }

                    val emptyStreak = if (aggregatedNew.isEmpty()) existingState.consecutiveEmptyPages + 1 else 0
                    val canContinue = emptyStreak < 2 && (
                        !cursorYt.isNullOrBlank() ||
                            cursorSaavn != null ||
                            variantIdx + 1 < variants.size
                        )

                    val finalState = loadingState.copy(
                        nextJioSaavnPage = cursorSaavn,
                        nextYoutubeContinuation = cursorYt,
                        queryVariantIndex = variantIdx,
                        loadedPages = existingState.loadedPages + 1,
                        consecutiveEmptyPages = emptyStreak,
                        isLoadingMore = false,
                        hasMore = canContinue,
                        errorMessage = null
                    )
                    shelfPaginationStates[shelfId] = finalState
                    updateShelfPaginationUi(shelfId, aggregatedNew.takeIf { it.isNotEmpty() }, finalState)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                LofiQLogger.w(LofiQLogger.Category.SEARCH, "Shelf pagination failed for $shelfId: ${e.message}")
                val failedState = loadingState.copy(
                    isLoadingMore = false,
                    errorMessage = "Tap to retry loading more"
                )
                shelfPaginationStates[shelfId] = failedState
                updateShelfPaginationUi(shelfId, null, failedState)
            }
        }
    }

    private fun updateShelfPaginationUi(
        shelfId: String,
        newlyAppended: List<Song>?,
        paginationState: ShelfPaginationHelper.ShelfPaginationState
    ) {
        _uiState.update { state ->
            var modified = false
            val updatedShelves = state.shelves.map { shelf ->
                if (shelf.id != shelfId) {
                    shelf
                } else {
                    modified = true
                    val combinedSongs = if (!newlyAppended.isNullOrEmpty()) {
                        (shelf.songs + newlyAppended).distinctBy {
                            ArtistIdentityNormalizer.canonicalTrackIdentity(it)
                        }
                    } else {
                        shelf.songs
                    }
                    shelf.copy(
                        songs = combinedSongs,
                        isLoadingMore = paginationState.isLoadingMore,
                        hasMoreSongs = paginationState.hasMore,
                        paginationError = paginationState.errorMessage
                    )
                }
            }
            if (modified) state.copy(shelves = updatedShelves) else state
        }
    }

    private fun filterByDetectedLanguage(
        songs: List<Song>,
        target: MusicLanguage,
        limit: Int
    ): List<Song> {
        val matching = songs.filter { song ->
            val explicitLang = MusicLanguage.fromDisplayName(song.language)
            if (explicitLang != null && explicitLang != target) return@filter false
            val scores = UserTasteProfiler.detectLanguagesFromSong(song)
            if (scores.isEmpty()) {
                // On targeted non-English regional shelves, reject untagged foreign DJ/club/spam uploads lacking any regional signal
                if (target != MusicLanguage.ENGLISH) {
                    val artistLower = song.artist.lowercase()
                    val looksForeignOrSpam = artistLower.contains("-official") ||
                        artistLower.startsWith("dj ") ||
                        artistLower.contains(" dj ")
                    !looksForeignOrSpam
                } else {
                    true
                }
            } else {
                (scores[target] ?: 0.0) >= (scores.values.maxOrNull() ?: 0.0) * 0.65
            }
        }
        return matching.take(limit)
    }

    fun dislikeSong(song: Song) {
        dislikedSongIds.add(song.id)
        scheduleSignalsPersist()
        rebuildShelves()
    }

    fun dismissShelf(shelfId: String) {
        dismissedShelfIds.add(shelfId)
        scheduleSignalsPersist()
        rebuildShelves()
    }

    private fun rebuildShelves(forceImmediateReplace: Boolean = false) {
        if (!forceImmediateReplace &&
            isShowingWarmSnapshot &&
            (!hasHydratedDiskOrLiveFeed || !hasReceivedLocalData) &&
            _uiState.value.shelves.isNotEmpty()
        ) {
            return
        }
        val hasExistingShelves = _uiState.value.shelves.isNotEmpty()
        rebuildJob?.cancel()
        rebuildJob = viewModelScope.launch(Dispatchers.Default) {
            // Coalesce rapid observer cascades once initial cached shelves are already on screen
            if (hasExistingShelves && !forceImmediateReplace) {
                delay(48)
            }
            val categoryAtBuild = _uiState.value.selectedCategory
            val built = buildShelvesSnapshot()
            _uiState.update { state ->
                if (state.shelves == built) state else state.copy(shelves = built)
            }
            if (categoryAtBuild == "All" &&
                !isShowingWarmSnapshot &&
                built.any { !it.isDehydrated && (it.songs.isNotEmpty() || it.artists.isNotEmpty()) }
            ) {
                schedulePersistLastHomeSnapshot(built, _uiState.value.availableCategories)
            }
            prefetchShelfArtworks(built)
        }
    }

    private fun buildShelvesSnapshot(): List<HomeShelf> {
        val category = _uiState.value.selectedCategory
        val profile = recomputeTasteProfile()
        val disliked = dislikedSongIds.toSet()
        val dismissed = dismissedShelfIds.toSet()
        val seenTrackIdentities = HashSet<String>()
        val seenShelfIds = HashSet<String>()
        val seenTitles = HashSet<String>()
        val shelvesList = mutableListOf<HomeShelf>()
        var lastLayout: ShelfLayout? = null
        var secondLastLayout: ShelfLayout? = null

        fun cleanSongs(raw: List<Song>, dedupAcrossShelves: Boolean): List<Song> {
            val base = raw.asSequence()
                .filterNot { disliked.contains(it.id) }
                .distinctBy { ArtistIdentityNormalizer.canonicalTrackIdentity(it) }
                .toList()
            if (!dedupAcrossShelves) {
                base.forEach { seenTrackIdentities.add(ArtistIdentityNormalizer.canonicalTrackIdentity(it)) }
                return base
            }
            val unique = base.filter { !seenTrackIdentities.contains(ArtistIdentityNormalizer.canonicalTrackIdentity(it)) }
            val result = if (unique.size >= MIN_DEDUP_SHELF_SONGS) {
                unique
            } else {
                (unique + base).distinctBy { ArtistIdentityNormalizer.canonicalTrackIdentity(it) }
            }
            result.forEach { seenTrackIdentities.add(ArtistIdentityNormalizer.canonicalTrackIdentity(it)) }
            return result
        }

        fun pickVariedLayout(preferred: ShelfLayout): ShelfLayout {
            val chosen = if (preferred == lastLayout && preferred == secondLastLayout) {
                when (preferred) {
                    ShelfLayout.CAROUSEL -> ShelfLayout.FIVE_SONG_LIST
                    ShelfLayout.COMPACT_GRID -> ShelfLayout.CAROUSEL
                    ShelfLayout.FIVE_SONG_LIST -> ShelfLayout.DISCOVERY_MIX
                    ShelfLayout.FEATURED_LARGE -> ShelfLayout.CAROUSEL
                    ShelfLayout.DISCOVERY_MIX -> ShelfLayout.FIVE_SONG_LIST
                    ShelfLayout.ARTIST_CIRCLE -> ShelfLayout.ARTIST_CIRCLE
                }
            } else {
                preferred
            }
            secondLastLayout = lastLayout
            lastLayout = chosen
            return chosen
        }

        fun addSongShelf(
            id: String,
            title: String,
            subtitle: String?,
            preferredLayout: ShelfLayout,
            songs: List<Song>,
            dedupAcrossShelves: Boolean = true
        ) {
            if (shelvesList.size >= MAX_SESSION_DISCOVERY_SHELVES) return
            if (dismissed.contains(id) || !seenShelfIds.add(id)) return
            if (!seenTitles.add(title.lowercase().trim())) return

            val prepared = cleanSongs(songs, dedupAcrossShelves = dedupAcrossShelves)
            if (prepared.isEmpty()) return

            val pagState = shelfPaginationStates[id]
            val isPaginatableCatalogShelf = plannedSpecsByCategory.values.asSequence()
                .flatten()
                .any { it.shelfId == id }
            shelvesList += HomeShelf(
                id = id,
                title = title,
                subtitle = subtitle,
                layout = pickVariedLayout(preferredLayout),
                songs = prepared,
                isLoadingMore = pagState?.isLoadingMore == true,
                hasMoreSongs = if (isPaginatableCatalogShelf) (pagState?.hasMore ?: true) else false,
                paginationError = pagState?.errorMessage
            )
        }

        fun addDehydratedShelf(
            id: String,
            title: String,
            subtitle: String?,
            preferredLayout: ShelfLayout
        ) {
            if (shelvesList.size >= MAX_SESSION_DISCOVERY_SHELVES) return
            if (dismissed.contains(id) || !seenShelfIds.add(id)) return
            if (!seenTitles.add(title.lowercase().trim())) return

            shelvesList += HomeShelf(
                id = id,
                title = title,
                subtitle = subtitle,
                layout = pickVariedLayout(preferredLayout),
                songs = emptyList(),
                isDehydrated = true
            )
        }

        if (category == "All") {
            buildAllFeedShelves(
                profile = profile,
                shelvesList = shelvesList,
                dismissed = dismissed,
                seenShelfIds = seenShelfIds,
                seenTitles = seenTitles,
                addSongShelf = ::addSongShelf,
                addDehydratedShelf = ::addDehydratedShelf
            )
        } else {
            buildCategoryFeedShelves(
                category = category,
                profile = profile,
                shelvesList = shelvesList,
                dismissed = dismissed,
                seenShelfIds = seenShelfIds,
                seenTitles = seenTitles,
                addSongShelf = ::addSongShelf,
                addDehydratedShelf = ::addDehydratedShelf
            )
        }

        // Enforce strict active RAM payload windowing while preserving stable LazyColumn shelf indices.
        if (shelvesList.size <= MAX_ACTIVE_HYDRATED_SHELVES) {
            return shelvesList
        }

        val activeIndices = ContinuousDiscoveryPager.computeActiveHydratedIndices(
            totalShelves = shelvesList.size,
            firstVisibleShelfIndex = viewportFirstShelfIndex,
            lastVisibleShelfIndex = viewportLastShelfIndex,
            maxHydrated = MAX_ACTIVE_HYDRATED_SHELVES
        )
        val activeSpecKeys = plannedSpecsByCategory[category].orEmpty()
            .filter { spec ->
                val idx = shelvesList.indexOfFirst { it.id == spec.shelfId }
                idx in activeIndices
            }
            .map { it.cacheKey }
            .toSet()

        if (shelfCache.size > MAX_ACTIVE_HYDRATED_SHELVES + 4) {
            val allPlannedKeys = plannedSpecsByCategory[category].orEmpty().map { it.cacheKey }.toSet()
            for (cachedKey in shelfCache.keys.toList()) {
                if (cachedKey in allPlannedKeys && !activeSpecKeys.contains(cachedKey)) {
                    shelfCache.remove(cachedKey)
                }
                if (shelfCache.size <= MAX_ACTIVE_HYDRATED_SHELVES + 4) break
            }
        }

        return shelvesList.mapIndexed { index, shelf ->
            if (index in activeIndices || shelf.layout == ShelfLayout.ARTIST_CIRCLE) {
                shelf
            } else {
                shelf.copy(songs = emptyList(), isDehydrated = true)
            }
        }
    }

    private fun buildAllFeedShelves(
        profile: PersonalizedTasteProfile,
        shelvesList: MutableList<HomeShelf>,
        dismissed: Set<String>,
        seenShelfIds: MutableSet<String>,
        seenTitles: MutableSet<String>,
        addSongShelf: (String, String, String?, ShelfLayout, List<Song>, Boolean) -> Unit,
        addDehydratedShelf: (String, String, String?, ShelfLayout) -> Unit
    ) {
        val hasPersonalSignals = !profile.isColdStart
        val relevantPool = DynamicShelfPlanner.computeRelevantLanguagePool(profile)
        val dominantLang = relevantPool.firstOrNull()
        val acceptedShelfTrackSets = mutableListOf<Set<String>>()

        fun addQualityGatedShelf(
            id: String,
            title: String,
            subtitle: String?,
            preferredLayout: ShelfLayout,
            rawSongs: List<Song>,
            expectedLanguage: MusicLanguage? = null,
            isPersonalPriorityShelf: Boolean = false,
            allowCrossLanguage: Boolean = false,
            dedupAcrossShelves: Boolean = true
        ): Boolean {
            val decision = RecommendationQualityGate.evaluateShelf(
                title = title,
                songs = rawSongs,
                profile = profile,
                expectedLanguage = expectedLanguage,
                isPersonalPriorityShelf = isPersonalPriorityShelf,
                allowCrossLanguage = allowCrossLanguage,
                acceptedShelfTrackSets = if (isPersonalPriorityShelf) emptyList() else acceptedShelfTrackSets
            )
            if (!decision.accepted) return false
            val sizeBefore = shelvesList.size
            addSongShelf(id, title, subtitle, preferredLayout, decision.validatedSongs, dedupAcrossShelves)
            if (shelvesList.size > sizeBefore) {
                acceptedShelfTrackSets += decision.validatedSongs
                    .map { ArtistIdentityNormalizer.canonicalTrackIdentity(it) }
                    .toSet()
                return true
            }
            return false
        }

        // 1. Offline Downloads shortcut shelf when user is offline
        if (downloadedSongs.isNotEmpty() && _uiState.value.isOfflineMode) {
            addSongShelf(
                "shelf_offline_downloads",
                "Ready Offline",
                "Downloaded tracks & local music available anytime",
                ShelfLayout.COMPACT_GRID,
                downloadedSongs.take(20),
                false
            )
        }

        // 2. HIGHEST PRIORITY: Recently Played (actual playback history ONLY, descending recency)
        val recentlyPlayedTracks = historySongs
            .asSequence()
            .filterNot { dislikedSongIds.contains(it.id) }
            .distinctBy { ArtistIdentityNormalizer.canonicalTrackIdentity(it) }
            .take(MAX_RECENTLY_PLAYED_HOME)
            .toList()
        if (recentlyPlayedTracks.isNotEmpty()) {
            addSongShelf(
                "shelf_recently_played",
                "Recently Played",
                "Jump back into songs you just played",
                ShelfLayout.COMPACT_GRID,
                recentlyPlayedTracks,
                false
            )
        }
        val recentlyPlayedIds = recentlyPlayedTracks
            .map { ArtistIdentityNormalizer.canonicalTrackIdentity(it) }
            .toSet()

        // 3. DISTINCT HIGH-RELEVANCE QUICK PICKS (5-song vertical layout, distinct from Recently Played)
        val quickPicksRaw = buildList {
            addAll(profile.heavyRotationSongs.take(18))
            addAll(favoriteSongs.take(100))
            addAll(playlistSongs.take(80))
            (profile.topArtists.map { it.displayName } + profile.explicitArtists)
                .distinctBy { ArtistIdentityNormalizer.canonicalKey(it) }
                .take(3)
                .forEach { artistName ->
                    shelfCache["dyn_artist_${ArtistIdentityNormalizer.canonicalKey(artistName)}"]?.let { addAll(it.take(6)) }
                }
            dominantLang?.let { lang ->
                shelfCache["dyn_mix_${lang.name.lowercase()}"]?.let { addAll(it.take(8)) }
                shelfCache["dyn_new_${lang.name.lowercase()}"]?.let { addAll(it.take(6)) }
                shelfCache["trending_pref_${lang.name.lowercase()}"]?.let { addAll(it.take(6)) }
            }
        }
        val filteredQuickPicks = RecommendationQualityGate.curateCandidates(
            candidates = quickPicksRaw,
            profile = profile,
            targetLanguage = dominantLang,
            excludeCanonicalTracks = recentlyPlayedIds,
            limit = 20
        )
        if (filteredQuickPicks.isNotEmpty()) {
            addQualityGatedShelf(
                id = "shelf_quick_picks",
                title = "Quick Picks",
                subtitle = if (hasPersonalSignals) "Relevant favorites & personalized tracks for right now" else "Fresh music selected for you",
                preferredLayout = ShelfLayout.FIVE_SONG_LIST,
                rawSongs = filteredQuickPicks,
                expectedLanguage = dominantLang,
                isPersonalPriorityShelf = true,
                dedupAcrossShelves = false
            )
        }

        // 4. Connected Spotify / YouTube Personalized Mixes
        if (spotifyAccount.value.isLoggedIn) {
            shelfCache["spotify_recommendations"]?.let {
                addQualityGatedShelf(
                    id = "shelf_spotify_recommendations",
                    title = "Based on Your Spotify Taste",
                    subtitle = "Recommendations inspired by your Spotify favorites",
                    preferredLayout = ShelfLayout.CAROUSEL,
                    rawSongs = it,
                    isPersonalPriorityShelf = true
                )
            }
        }
        if (userAccount.value.isLoggedIn) {
            shelfCache["youtube_mix"]?.let {
                addQualityGatedShelf(
                    id = "shelf_youtube_mix",
                    title = "YouTube Music Mix",
                    subtitle = "Smart picks from your YouTube listening",
                    preferredLayout = ShelfLayout.DISCOVERY_MIX,
                    rawSongs = it,
                    isPersonalPriorityShelf = true
                )
            }
        }

        // 5. Favourite Artists / Artists You Love (verified portraits or clean monograms ONLY)
        if (artistCache.isNotEmpty() && !dismissed.contains("shelf_top_artists") && seenShelfIds.add("shelf_top_artists")) {
            val artistTitle = if (hasPersonalSignals) "Artists You Love" else "Popular Artists"
            if (seenTitles.add(artistTitle.lowercase())) {
                shelvesList += HomeShelf(
                    id = "shelf_top_artists",
                    title = artistTitle,
                    subtitle = if (hasPersonalSignals) "From your preferences, favorites & listening" else "Voices matching your selected languages",
                    layout = ShelfLayout.ARTIST_CIRCLE,
                    artists = artistCache.toList()
                )
            }
        }

        // 6. Heavy Rotation & Forgotten Favorites (local zero-network smart shelves)
        if (profile.heavyRotationSongs.size >= 4) {
            addQualityGatedShelf(
                id = "shelf_heavy_rotation",
                title = "On Repeat",
                subtitle = "Tracks you keep replaying",
                preferredLayout = ShelfLayout.CAROUSEL,
                rawSongs = profile.heavyRotationSongs,
                isPersonalPriorityShelf = true
            )
        }
        if (profile.forgottenFavorites.size >= 4) {
            addQualityGatedShelf(
                id = "shelf_forgotten_favorites",
                title = "Forgotten Favourites",
                subtitle = "Liked songs you haven't played recently",
                preferredLayout = ShelfLayout.DISCOVERY_MIX,
                rawSongs = profile.forgottenFavorites,
                isPersonalPriorityShelf = true
            )
        }

        // 7. Dynamically Planned Personalized & Paginated Discovery Shelves (Batch 0..N), strictly quality-gated
        val dynamicSpecs = plannedSpecsByCategory["All"].orEmpty().toList()
        dynamicSpecs.forEachIndexed { index, spec ->
            val preferredLayout = when (spec.type) {
                DiscoveryShelfType.ARTIST_SPOTLIGHT -> ShelfLayout.CAROUSEL
                DiscoveryShelfType.BASED_ON_SONG -> ShelfLayout.DISCOVERY_MIX
                DiscoveryShelfType.LANGUAGE_NEW_RELEASES -> ShelfLayout.FEATURED_LARGE
                DiscoveryShelfType.TRENDING_PREFERRED -> ShelfLayout.FIVE_SONG_LIST
                DiscoveryShelfType.FORGOTTEN_FAVORITES -> ShelfLayout.DISCOVERY_MIX
                DiscoveryShelfType.HEAVY_ROTATION -> ShelfLayout.COMPACT_GRID
                DiscoveryShelfType.DISCOVER_NEW -> ShelfLayout.DISCOVERY_MIX
                DiscoveryShelfType.BECAUSE_YOU_SEARCHED -> ShelfLayout.COMPACT_GRID
                DiscoveryShelfType.MOOD_MIX -> if (index % 2 == 0) ShelfLayout.FIVE_SONG_LIST else ShelfLayout.CAROUSEL
                else -> when (index % 4) {
                    0 -> ShelfLayout.CAROUSEL
                    1 -> ShelfLayout.FIVE_SONG_LIST
                    2 -> ShelfLayout.COMPACT_GRID
                    else -> ShelfLayout.FEATURED_LARGE
                }
            }
            val cached = shelfCache[spec.cacheKey] ?: homeFeedCacheManager.getMemoryCachedShelf(spec.cacheKey)
            if (cached != null) {
                val hasExpanded = (shelfPaginationStates[spec.shelfId]?.loadedPages ?: 1) > 1
                addQualityGatedShelf(
                    id = spec.shelfId,
                    title = spec.title,
                    subtitle = spec.subtitle,
                    preferredLayout = preferredLayout,
                    rawSongs = cached,
                    expectedLanguage = spec.language,
                    isPersonalPriorityShelf = spec.type == DiscoveryShelfType.ARTIST_SPOTLIGHT ||
                        spec.type == DiscoveryShelfType.MORE_FROM_ARTIST ||
                        spec.type == DiscoveryShelfType.LANGUAGE_NEW_RELEASES ||
                        spec.type == DiscoveryShelfType.BASED_ON_SONG,
                    allowCrossLanguage = false,
                    dedupAcrossShelves = !hasExpanded
                )
            } else if (verifiedShelfKeys.contains(spec.cacheKey)) {
                addDehydratedShelf(spec.shelfId, spec.title, spec.subtitle, preferredLayout)
            }
        }
    }

    private fun buildCategoryFeedShelves(
        category: String,
        profile: PersonalizedTasteProfile,
        shelvesList: MutableList<HomeShelf>,
        dismissed: Set<String>,
        seenShelfIds: MutableSet<String>,
        seenTitles: MutableSet<String>,
        addSongShelf: (String, String, String?, ShelfLayout, List<Song>, Boolean) -> Unit,
        addDehydratedShelf: (String, String, String?, ShelfLayout) -> Unit
    ) {
        if (category == "Made For You") {
            if (favoriteSongs.isNotEmpty()) {
                addSongShelf(
                    "shelf_mfy_liked",
                    "Your Favorites & Loved",
                    "Tracks saved across your library",
                    ShelfLayout.FIVE_SONG_LIST,
                    favoriteSongs.take(20),
                    false
                )
            }
            if (historySongs.isNotEmpty()) {
                addSongShelf(
                    "shelf_mfy_recent",
                    "Recently Played",
                    "Jump right back in",
                    ShelfLayout.CAROUSEL,
                    historySongs.take(20),
                    true
                )
            }
            if (playlistSongs.isNotEmpty()) {
                addSongShelf(
                    "shelf_mfy_playlists",
                    "Inspired by Your Playlists",
                    "From tracks you've collected",
                    ShelfLayout.DISCOVERY_MIX,
                    UserTasteProfiler.rankAndDiversifyTracks(playlistSongs, profile, limit = 18),
                    true
                )
            }
        }

        val categorySpecs = plannedSpecsByCategory[category].orEmpty().toList()
        categorySpecs.forEachIndexed { index, spec ->
            val preferred = when {
                spec.type == DiscoveryShelfType.LANGUAGE_NEW_RELEASES -> ShelfLayout.FEATURED_LARGE
                spec.type == DiscoveryShelfType.BASED_ON_SONG -> ShelfLayout.DISCOVERY_MIX
                index % 3 == 0 -> ShelfLayout.FIVE_SONG_LIST
                index % 3 == 1 -> ShelfLayout.CAROUSEL
                else -> ShelfLayout.COMPACT_GRID
            }
            val songs = shelfCache[spec.cacheKey] ?: homeFeedCacheManager.getMemoryCachedShelf(spec.cacheKey)
            if (songs != null) {
                addSongShelf(spec.shelfId, spec.title, spec.subtitle, preferred, songs, true)
            } else if (verifiedShelfKeys.contains(spec.cacheKey)) {
                addDehydratedShelf(spec.shelfId, spec.title, spec.subtitle, preferred)
            }
        }

        if (category == "Made For You" && artistCache.isNotEmpty() &&
            !dismissed.contains("shelf_mfy_artists") && seenShelfIds.add("shelf_mfy_artists")
        ) {
            if (seenTitles.add("artists in your mix")) {
                shelvesList += HomeShelf(
                    id = "shelf_mfy_artists",
                    title = "Artists in Your Mix",
                    subtitle = "Voices shaping your recommendations",
                    layout = ShelfLayout.ARTIST_CIRCLE,
                    artists = artistCache.toList()
                )
            }
        }
    }

    private fun prefetchShelfArtworks(shelves: List<HomeShelf>) {
        val isLowRam = com.lofiq.core.common.DevicePerformanceManager.isLowRamDevice(context)
        val maxShelves = if (isLowRam) 3 else 10
        val maxPrefetchTargets = if (isLowRam) 12 else 64
        val dm = context.resources.displayMetrics
        val density = dm.density
        val screenWidthDp = dm.widthPixels / density.coerceAtLeast(1f)
        val carouselSpec = computeRecentlyPlayedCarouselSpec(screenWidthDp)
        val carouselPx = kotlin.math.round(carouselSpec.preferredItemWidthDp * density).toInt().coerceIn(320, 440)
        val compactPx = kotlin.math.round(48f * density).toInt()
        val spotlightPx = kotlin.math.round(64f * density).toInt()
        val albumPx = kotlin.math.round(140f * density).toInt()
        val featuredPx = kotlin.math.round(215f * density).toInt().coerceAtMost(480)
        val artistPx = kotlin.math.round(104f * density).toInt()

        // Build exact (resolvedUrl, targetPx) cache-key matches aligned with UI Composables
        val priorityTargets = LinkedHashMap<Pair<String, Int>, Unit>(if (isLowRam) 14 else 36)
        val trickleTargets = LinkedHashMap<Pair<String, Int>, Unit>(if (isLowRam) 4 else 36)
        for ((shelfIdx, shelf) in shelves.take(maxShelves).withIndex()) {
            val bucket = if (isLowRam || shelfIdx <= 4) priorityTargets else trickleTargets
            when {
                shelf.id == "shelf_recently_played" -> {
                    shelf.songs.take(10).forEach { song ->
                        val url = com.lofiq.core.common.ArtworkUtils.getOptimalArtwork(song)
                        if (url.isNotBlank()) bucket[url to carouselPx] = Unit
                    }
                }
                shelf.layout == ShelfLayout.ARTIST_CIRCLE -> {
                    shelf.artists.take(6).forEach { artist ->
                        if (com.lofiq.data.artist.ArtistImageProvider.isValidPortraitUrl(artist.artworkUrl)) {
                            bucket[artist.artworkUrl to artistPx] = Unit
                        }
                    }
                }
                shelf.layout == ShelfLayout.FEATURED_LARGE -> {
                    shelf.songs.take(4).forEach { song ->
                        val url = com.lofiq.core.common.ArtworkUtils.getOptimalArtwork(song)
                        if (url.isNotBlank()) bucket[url to featuredPx] = Unit
                    }
                }
                shelf.layout == ShelfLayout.CAROUSEL -> {
                    shelf.songs.take(6).forEach { song ->
                        val url = com.lofiq.core.common.ArtworkUtils.getOptimalArtwork(song)
                        if (url.isNotBlank()) bucket[url to albumPx] = Unit
                    }
                }
                shelf.layout == ShelfLayout.DISCOVERY_MIX -> {
                    shelf.songs.chunked(4).take(2).forEach { cluster ->
                        cluster.forEachIndexed { idx, song ->
                            val url = com.lofiq.core.common.ArtworkUtils.getOptimalArtwork(song)
                            if (url.isNotBlank()) {
                                bucket[url to if (idx == 0) spotlightPx else compactPx] = Unit
                            }
                        }
                    }
                }
                else -> {
                    shelf.songs.take(12).forEach { song ->
                        val url = com.lofiq.core.common.ArtworkUtils.getOptimalArtwork(song)
                        if (url.isNotBlank()) bucket[url to compactPx] = Unit
                    }
                }
            }
            if (priorityTargets.size + trickleTargets.size >= maxPrefetchTargets) break
        }

        val signature = priorityTargets.keys.hashCode() * 31 + trickleTargets.keys.hashCode()
        if (signature == lastPrefetchSignature) return
        lastPrefetchSignature = signature

        prefetchShelfArtworksJob?.cancel()
        prefetchShelfArtworksJob = viewModelScope.launch(Dispatchers.IO) {
            val imageLoader = coil.Coil.imageLoader(context)
            val cm = context.getSystemService(android.content.Context.CONNECTIVITY_SERVICE)
                as? android.net.ConnectivityManager
            val isMetered = cm?.isActiveNetworkMetered == true
            val networkPolicy = if (isMetered) {
                coil.request.CachePolicy.DISABLED
            } else {
                coil.request.CachePolicy.ENABLED
            }

            suspend fun enqueueBatch(keys: Set<Pair<String, Int>>, batchSize: Int, delayMs: Long) {
                var count = 0
                for ((url, targetPx) in keys) {
                    if (!isActive) break
                    runCatching {
                        val req = coil.request.ImageRequest.Builder(context)
                            .data(url)
                            .size(targetPx, targetPx)
                            .precision(coil.size.Precision.INEXACT)
                            .allowHardware(true)
                            .crossfade(false)
                            .networkCachePolicy(networkPolicy)
                            .build()
                        imageLoader.enqueue(req)
                    }
                    count++
                    if (delayMs > 0 && count % batchSize == 0) {
                        delay(delayMs)
                    }
                }
            }

            // Warm top visible/above-the-fold shelves cleanly, then trickle deeper shelves gently on higher-RAM devices
            enqueueBatch(priorityTargets.keys, batchSize = if (isLowRam) 4 else 8, delayMs = if (isLowRam) 16L else 8L)
            if (isActive && !isLowRam && trickleTargets.isNotEmpty()) {
                delay(24L)
                enqueueBatch(trickleTargets.keys, batchSize = 6, delayMs = 14L)
            }
        }
    }

    fun loadArtistCatalog(artist: ArtistCardData) {
        _artistDetailTracks.value = artist.songs
        _artistDetailArtworkUrl.value = artist.artworkUrl
        _isArtistDetailLoading.value = true

        viewModelScope.launch {
            try {
                val name = artist.name
                val (r1, r2, r3) = coroutineScope {
                    val portraitDef = if (!com.lofiq.data.artist.ArtistImageProvider.isValidPortraitUrl(artist.artworkUrl)) {
                        async {
                            val resolved = runCatching { artistImageProvider.resolveArtistProfile(name) }.getOrNull()
                            if (resolved != null && com.lofiq.data.artist.ArtistImageProvider.isValidPortraitUrl(resolved.portraitUrl)) {
                                _artistDetailArtworkUrl.value = resolved.portraitUrl
                            }
                        }
                    } else null
                    val def1 = async { runCatching { musicRepository.searchSongs("$name hits", limit = 25) }.getOrDefault(emptyList()) }
                    val def2 = async { runCatching { musicRepository.searchSongs("$name songs", limit = 25) }.getOrDefault(emptyList()) }
                    val def3 = async { runCatching { musicRepository.searchSongs("$name best tracks", limit = 20) }.getOrDefault(emptyList()) }

                    portraitDef?.await()
                    Triple(def1.await(), def2.await(), def3.await())
                }

                val targetKey = ArtistIdentityNormalizer.canonicalKey(name)
                val combined = (artist.songs + r1 + r2 + r3)
                    .distinctBy { ArtistIdentityNormalizer.canonicalTrackIdentity(it) }
                    .filter { song ->
                        val songArtists = ArtistIdentityNormalizer.extractArtists(song.artist)
                            .map { ArtistIdentityNormalizer.canonicalKey(it) }
                        val titleLower = song.title.lowercase()
                        songArtists.any { it == targetKey || it.contains(targetKey) } ||
                            titleLower.contains(name.lowercase().trim())
                    }

                _artistDetailTracks.value = if (combined.isNotEmpty()) {
                    combined
                } else {
                    (artist.songs + r1 + r2).distinctBy { it.id }
                }
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                if (t is VirtualMachineError) throw t
                LofiQLogger.w(LofiQLogger.Category.SEARCH, "Failed loading catalog for ${artist.name}: ${t.message}")
            } finally {
                _isArtistDetailLoading.value = false
            }
        }
    }

    fun clearArtistCatalog() {
        _artistDetailTracks.value = emptyList()
        _isArtistDetailLoading.value = false
    }

    fun playSong(
        song: Song,
        shelfSongs: List<Song>,
        sourceType: com.lofiq.core.model.QueueSourceType = com.lofiq.core.model.QueueSourceType.HOME_SHELF
    ) {
        val startIndex = shelfSongs.indexOfFirst { it.id == song.id }.coerceAtLeast(0)
        playbackEngine.playQueue(
            songs = shelfSongs,
            startIndex = startIndex,
            sourceType = sourceType
        )
    }

    fun playArtist(artist: ArtistCardData) {
        val targetArtistKey = ArtistIdentityNormalizer.canonicalKey(artist.name)
        val curatedLocal = artist.songs.filter { song ->
            MusicContentClassifier.classify(song).isMusicTrack &&
                !TrackIdentityMatcher.isKaraokeOrIncompatibleTrack(song.title, song.artist)
        }
        if (curatedLocal.isNotEmpty()) {
            playbackEngine.playQueue(
                songs = curatedLocal,
                startIndex = 0,
                sourceType = com.lofiq.core.model.QueueSourceType.ARTIST_RADIO,
                seedArtistName = artist.name
            )
        } else if (!playbackEngine.isOnlineNow()) {
            playbackEngine.showOfflineFeaturePrompt(
                title = "No internet connection",
                message = "Connect to Wi-Fi or mobile data to load tracks for ${artist.name}."
            ) {
                playArtist(artist)
            }
        } else {
            viewModelScope.launch {
                try {
                    val rawSongs = musicRepository.searchSongs(artist.name, limit = 25)
                    val cleanSongs = rawSongs
                        .filter { song ->
                            MusicContentClassifier.classify(song).isMusicTrack &&
                                !TrackIdentityMatcher.isKaraokeOrIncompatibleTrack(song.title, song.artist)
                        }
                        .sortedByDescending { song ->
                            val artistKeys = ArtistIdentityNormalizer.extractArtists(song.artist)
                                .map { ArtistIdentityNormalizer.canonicalKey(it) }
                            if (targetArtistKey.isNotBlank() && targetArtistKey in artistKeys) 1 else 0
                        }
                        .ifEmpty { artist.songs }
                    if (cleanSongs.isNotEmpty()) {
                        playbackEngine.playQueue(
                            songs = cleanSongs,
                            startIndex = 0,
                            sourceType = com.lofiq.core.model.QueueSourceType.ARTIST_RADIO,
                            seedArtistName = artist.name
                        )
                    } else if (!playbackEngine.isOnlineNow()) {
                        playbackEngine.showOfflineFeaturePrompt(
                            title = "No internet connection",
                            message = "Connect to Wi-Fi or mobile data to load tracks for ${artist.name}."
                        )
                    }
                } catch (t: Throwable) {
                    if (t is kotlinx.coroutines.CancellationException) throw t
                    if (t is VirtualMachineError) throw t
                    LofiQLogger.w(LofiQLogger.Category.SEARCH, "Failed playing artist ${artist.name}: ${t.message}")
                }
            }
        }
    }

    fun onAuthCookiesCaptured(cookies: String) {
        viewModelScope.launch {
            _isAuthenticating.value = true
            authRepository.saveCookiesAndSyncProfile(cookies)
            val syncLiked = launch { libraryRepository.syncRemoteLikedSongs(cookies) }
            val syncPlaylists = launch { libraryRepository.syncRemotePlaylists(cookies) }
            syncLiked.join()
            syncPlaylists.join()
            _isAuthenticating.value = false
            refreshFeed()
        }
    }

    fun onSpotifyCookiesCaptured(cookies: String) {
        viewModelScope.launch {
            _isAuthenticating.value = true
            val result = spotifyAuthRepository.saveCookiesAndSyncProfile(cookies)
            if (result.isSuccess) {
                spotifyAuthRepository.syncSpotifyLikedSongs()
                spotifyAuthRepository.syncSpotifyPlaylists()
            }
            _isAuthenticating.value = false
            refreshFeed()
        }
    }

    fun refreshAuthProfile() {
        viewModelScope.launch {
            val cookies = authRepository.getCookies() ?: return@launch
            _isAuthenticating.value = true
            authRepository.saveCookiesAndSyncProfile(cookies)
            val syncLiked = launch { libraryRepository.syncRemoteLikedSongs(cookies) }
            val syncPlaylists = launch { libraryRepository.syncRemotePlaylists(cookies) }
            syncLiked.join()
            syncPlaylists.join()
            _isAuthenticating.value = false
            refreshFeed()
        }
    }

    fun signOutAuth() {
        viewModelScope.launch {
            isShowingWarmSnapshot = false
            lastSavedSnapshotHash = 0
            homeFeedCacheManager.invalidateLastHomeSnapshot()
            authRepository.signOut()
            refreshFeed()
        }
    }

    fun signOutSpotify() {
        viewModelScope.launch {
            isShowingWarmSnapshot = false
            lastSavedSnapshotHash = 0
            homeFeedCacheManager.invalidateLastHomeSnapshot()
            spotifyAuthRepository.signOut()
            rebuildShelves(forceImmediateReplace = true)
        }
    }

    fun toggleFavorite(song: Song) {
        viewModelScope.launch {
            libraryRepository.toggleFavorite(song)
        }
    }

    override fun onCleared() {
        super.onCleared()
        stopForegroundPeriodicTimer()
        rebuildJob?.cancel()
        snapshotSaveJob?.cancel()
        prefetchShelfArtworksJob?.cancel()
    }
}
