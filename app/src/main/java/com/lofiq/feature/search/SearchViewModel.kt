package com.lofiq.feature.search

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lofiq.core.common.LofiQLogger
import com.lofiq.core.common.OfflinePlayabilityChecker
import com.lofiq.core.model.Album
import com.lofiq.core.model.Artist
import com.lofiq.core.model.MultiEntitySearchPage
import com.lofiq.core.model.Playlist
import com.lofiq.core.model.QueueSourceType
import com.lofiq.core.model.RecentSearchItem
import com.lofiq.core.model.SearchFilterCategory
import com.lofiq.core.model.SearchTopResult
import com.lofiq.core.model.Song
import com.lofiq.data.repository.LibraryRepository
import com.lofiq.data.repository.MusicRepository
import com.lofiq.data.repository.SearchHistoryRepository
import com.lofiq.data.search.SearchRankingEngine
import com.lofiq.playback.engine.PlaybackEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

@Immutable
data class SearchDetailState(
    val title: String,
    val subtitle: String,
    val typeLabel: String,
    val artworkUrl: String = "",
    val tracks: List<Song> = emptyList(),
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val sourceType: QueueSourceType = QueueSourceType.PLAYLIST,
    val seedArtistName: String? = null
)

@Immutable
data class SearchUiState(
    val query: String = "",
    val selectedCategory: SearchFilterCategory = SearchFilterCategory.ALL,
    val topResult: Song? = null,
    val topMatchEntity: SearchTopResult? = null,
    val searchResults: List<Song> = emptyList(),
    val albums: List<Album> = emptyList(),
    val artists: List<Artist> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    val querySuggestions: List<String> = emptyList(),
    val didYouMeanQuery: String? = null,
    val isSearching: Boolean = false,
    val isRefreshing: Boolean = false,
    val isLoadingMore: Boolean = false,
    val canLoadMoreSongs: Boolean = false,
    val isOfflineMode: Boolean = false,
    val isShowingOfflineResults: Boolean = false,
    val offlinePlayableIds: Set<String> = emptySet(),
    val pendingOnlineQuery: String? = null,
    val providerErrors: Map<String, String> = emptyMap(),
    val errorMessage: String? = null
)

@OptIn(FlowPreview::class)
@HiltViewModel
class SearchViewModel @Inject constructor(
    private val musicRepository: MusicRepository,
    private val libraryRepository: LibraryRepository,
    private val searchHistoryRepository: SearchHistoryRepository,
    val playbackEngine: PlaybackEngine
) : ViewModel() {

    @Inject
    lateinit var networkQualityMonitor: com.lofiq.core.common.NetworkQualityMonitor

    @Inject
    lateinit var artistImageProvider: com.lofiq.data.artist.ArtistImageProvider

    private var connectivityObserverJob: Job? = null

    private fun isOnlineNow(): Boolean {
        if (!::networkQualityMonitor.isInitialized) return true
        val token = runCatching { networkQualityMonitor.connectivityToken() }.getOrDefault("")
        if (token.isEmpty()) return true
        return token == com.lofiq.core.common.NetworkConnectivityStatus.ONLINE.name ||
            token == com.lofiq.core.common.NetworkConnectivityStatus.RECONNECTED.name
    }

    fun ensureNetworkObserverStarted() {
        if (connectivityObserverJob?.isActive == true || !::networkQualityMonitor.isInitialized) return
        val token = runCatching { networkQualityMonitor.connectivityToken() }.getOrDefault("")
        if (token.isEmpty()) return
        connectivityObserverJob = viewModelScope.launch {
            networkQualityMonitor.connectivityState.collect { state ->
                val isOffline = !state.isOnlineAndValidated
                val pending = _uiState.value.pendingOnlineQuery
                _uiState.update { it.copy(isOfflineMode = isOffline) }
                if (!isOffline && !pending.isNullOrBlank() && _searchQuery.value.trim().equals(pending, ignoreCase = true)) {
                    _uiState.update { it.copy(pendingOnlineQuery = null) }
                    performSearch(pending, force = true)
                }
            }
        }
    }

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _uiState = MutableStateFlow(SearchUiState())
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    private val _detailState = MutableStateFlow<SearchDetailState?>(null)
    val detailState: StateFlow<SearchDetailState?> = _detailState.asStateFlow()

    val recentSearches: StateFlow<List<RecentSearchItem>> = searchHistoryRepository.recentSearches
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    private val activeSearchGeneration = AtomicLong(0L)
    private var searchJob: Job? = null
    private var paginationJob: Job? = null
    private var detailJob: Job? = null
    private var lastDispatchedQuery: String? = null
    private var lastDispatchedCategory: SearchFilterCategory = SearchFilterCategory.ALL
    private var nextYtContinuation: String? = null
    private var nextSaavnPage: Int? = null
    private val seenSongIds = LinkedHashSet<String>()

    companion object {
        private const val MAX_PAGINATED_SONGS = 120
    }

    init {
        viewModelScope.launch {
            _searchQuery
                .debounce(220L)
                .distinctUntilChanged()
                .collect { query ->
                    performSearch(query)
                }
        }
    }

    fun onQueryChange(newQuery: String) {
        _searchQuery.value = newQuery
        _uiState.update { it.copy(query = newQuery) }
        if (newQuery.isBlank()) {
            cancelActiveSearches()
            lastDispatchedQuery = null
            resetResultsToBlank()
        }
    }

    fun submitQuery(query: String) {
        val trimmed = query.trim()
        if (trimmed.isNotBlank()) {
            _searchQuery.value = trimmed
            _uiState.update { it.copy(query = trimmed) }
            saveQueryToHistory(trimmed)
            performSearch(trimmed, force = true)
        }
    }

    fun applyVoiceSearchQuery(recognizedText: String, autoSubmit: Boolean = true) {
        val cleaned = recognizedText.trim()
        if (cleaned.isBlank()) return
        if (autoSubmit) {
            submitQuery(cleaned)
        } else {
            onQueryChange(cleaned)
        }
    }

    fun setCategory(category: SearchFilterCategory) {
        if (_uiState.value.selectedCategory == category) return
        _uiState.update { state ->
            val updatedTop = SearchRankingEngine.selectTopResult(
                query = state.query,
                category = category,
                songs = listOfNotNull(state.topResult) + state.searchResults,
                albums = state.albums,
                artists = state.artists,
                playlists = state.playlists
            )
            state.copy(selectedCategory = category, topMatchEntity = updatedTop)
        }
        val trimmed = _searchQuery.value.trim()
        if (trimmed.isNotBlank() && category != SearchFilterCategory.ALL) {
            val missingEntityData = when (category) {
                SearchFilterCategory.SONGS -> _uiState.value.topResult == null && _uiState.value.searchResults.isEmpty()
                SearchFilterCategory.ALBUMS -> _uiState.value.albums.isEmpty()
                SearchFilterCategory.ARTISTS -> _uiState.value.artists.isEmpty()
                SearchFilterCategory.PLAYLISTS -> _uiState.value.playlists.isEmpty()
                SearchFilterCategory.ALL -> false
            }
            if (missingEntityData) {
                performSearch(trimmed, force = true)
            }
        }
    }

    fun clearQuery() {
        cancelActiveSearches()
        lastDispatchedQuery = null
        _searchQuery.value = ""
        resetResultsToBlank()
    }

    private fun cancelActiveSearches() {
        activeSearchGeneration.incrementAndGet()
        searchJob?.cancel()
        searchJob = null
        paginationJob?.cancel()
        paginationJob = null
    }

    private fun resetResultsToBlank() {
        nextYtContinuation = null
        nextSaavnPage = null
        seenSongIds.clear()
        _uiState.update {
            it.copy(
                query = "",
                topResult = null,
                topMatchEntity = null,
                searchResults = emptyList(),
                albums = emptyList(),
                artists = emptyList(),
                playlists = emptyList(),
                querySuggestions = emptyList(),
                didYouMeanQuery = null,
                isSearching = false,
                isRefreshing = false,
                isLoadingMore = false,
                canLoadMoreSongs = false,
                offlinePlayableIds = emptySet(),
                providerErrors = emptyMap(),
                errorMessage = null
            )
        }
    }

    fun removeHistoryItem(item: RecentSearchItem) {
        viewModelScope.launch {
            searchHistoryRepository.removeItem(item.historyKey)
        }
    }

    fun clearAllHistory() {
        viewModelScope.launch {
            searchHistoryRepository.clearHistory()
        }
    }

    private fun saveQueryToHistory(query: String) {
        viewModelScope.launch {
            searchHistoryRepository.addQuery(query)
        }
    }

    fun refresh() {
        ensureNetworkObserverStarted()
        val trimmed = _searchQuery.value.trim()
        if (trimmed.isNotBlank()) {
            _uiState.update { it.copy(isRefreshing = true) }
            performSearch(trimmed, force = true, fromRefresh = true)
        } else {
            _uiState.update { it.copy(isRefreshing = false) }
        }
    }

    private fun performSearch(
        query: String,
        force: Boolean = false,
        fromRefresh: Boolean = false
    ) {
        ensureNetworkObserverStarted()
        val trimmed = query.trim()
        val activeCategory = _uiState.value.selectedCategory
        if (trimmed.isBlank()) {
            cancelActiveSearches()
            lastDispatchedQuery = null
            _uiState.update {
                it.copy(
                    topResult = null,
                    topMatchEntity = null,
                    searchResults = emptyList(),
                    albums = emptyList(),
                    artists = emptyList(),
                    playlists = emptyList(),
                    querySuggestions = emptyList(),
                    didYouMeanQuery = null,
                    isSearching = false,
                    isRefreshing = false,
                    isLoadingMore = false,
                    canLoadMoreSongs = false,
                    isShowingOfflineResults = false,
                    pendingOnlineQuery = null,
                    errorMessage = null
                )
            }
            return
        }

        if (!force && trimmed == lastDispatchedQuery && activeCategory == lastDispatchedCategory) {
            return
        }

        lastDispatchedQuery = trimmed
        lastDispatchedCategory = activeCategory
        val generation = activeSearchGeneration.incrementAndGet()
        searchJob?.cancel()
        paginationJob?.cancel()

        searchJob = viewModelScope.launch {
            if (!isOnlineNow()) {
                _uiState.update {
                    it.copy(
                        isSearching = !fromRefresh,
                        isOfflineMode = true,
                        pendingOnlineQuery = trimmed,
                        errorMessage = null
                    )
                }
                val offlineResult = runCatching {
                    val collection = libraryRepository.searchOfflineLibrary(trimmed) { song ->
                        OfflinePlayabilityChecker.isLocalOrDownloadedSongId(song)
                    }
                    val libSongs = runCatching { collection.songs }.getOrDefault(null).orEmpty()
                    val libPlaylists = runCatching { collection.playlists }.getOrDefault(null).orEmpty()
                    if (libSongs.isNotEmpty() || libPlaylists.isNotEmpty()) {
                        collection
                    } else {
                        val fallbackSongs = libraryRepository.searchOfflinePlayableSongs(trimmed)
                        com.lofiq.core.model.OfflineSearchCollection(
                            songs = fallbackSongs,
                            offlinePlayableIds = fallbackSongs.mapTo(HashSet()) { it.id }
                        )
                    }
                }.getOrDefault(com.lofiq.core.model.OfflineSearchCollection())

                if (generation != activeSearchGeneration.get()) return@launch
                applyOfflineCollection(trimmed, activeCategory, offlineResult, isOfflineNotice = true)
                LofiQLogger.d(LofiQLogger.Category.SEARCH, "Offline search for '$trimmed': ${offlineResult.songs.size} local matches")
                return@launch
            }

            _uiState.update {
                it.copy(
                    isSearching = !fromRefresh,
                    isOfflineMode = false,
                    isShowingOfflineResults = false,
                    isLoadingMore = false,
                    errorMessage = null
                )
            }
            try {
                val historyEntries = recentSearches.value
                val historySongs = historyEntries.filterIsInstance<RecentSearchItem.SongEntry>().map { it.song }

                val (remoteSuggestions, rawSongs, rawMultiPage) = kotlinx.coroutines.coroutineScope {
                    val suggestionsDef = async {
                        runCatching { musicRepository.getSearchSuggestions(trimmed) }.getOrElse { e ->
                            if (e is CancellationException) throw e
                            emptyList()
                        }
                    }
                    val songsDef = async {
                        musicRepository.searchSongs(trimmed, limit = 30)
                    }
                    val multiDef = async {
                        runCatching {
                            musicRepository.searchMultiEntity(
                                query = trimmed,
                                category = activeCategory,
                                limit = 30,
                                localHistorySongs = historySongs,
                                includeSongs = false
                            )
                        }.getOrElse { e ->
                            if (e is CancellationException) throw e
                            MultiEntitySearchPage(query = trimmed, category = activeCategory)
                        }
                    }

                    val sugg = runCatching { suggestionsDef.await() }.getOrElse { e ->
                        if (e is CancellationException) throw e
                        emptyList()
                    }
                    Triple(sugg, songsDef.await(), multiDef.await())
                }
                // Safely sanitize relaxed/mocked MultiEntitySearchPage in unit tests
                val safeAlbums: List<Album> = runCatching { rawMultiPage.albums }.getOrDefault(null) ?: emptyList()
                val safeArtists: List<Artist> = runCatching { rawMultiPage.artists }.getOrDefault(null) ?: emptyList()
                val safePlaylists: List<Playlist> = runCatching { rawMultiPage.playlists }.getOrDefault(null) ?: emptyList()
                val safeMultiSuggestions: List<String> = runCatching { rawMultiPage.suggestions }.getOrDefault(null) ?: emptyList()
                val safeYtToken: String? = runCatching { rawMultiPage.youtubeContinuationToken }.getOrNull()?.takeIf { it.isNotBlank() }
                val safeSaavnNext: Int? = runCatching { rawMultiPage.jiosaavnNextPage }.getOrNull()
                val safeDidYouMean: String? = runCatching { rawMultiPage.didYouMeanQuery }.getOrNull()?.takeIf { it.isNotBlank() }
                val safeProviderErrors: Map<String, String> = runCatching { rawMultiPage.providerErrors }.getOrDefault(null) ?: emptyMap()

                if (generation != activeSearchGeneration.get()) return@launch

                // Mid-request connectivity loss fallback
                if (rawSongs.isEmpty() && safeAlbums.isEmpty() &&
                    safeArtists.isEmpty() && safePlaylists.isEmpty() && !isOnlineNow()
                ) {
                    val fallbackCollection = runCatching {
                        val lib = libraryRepository.searchOfflineLibrary(trimmed) { song ->
                            OfflinePlayabilityChecker.isLocalOrDownloadedSongId(song)
                        }
                        val libSongs = runCatching { lib.songs }.getOrDefault(null).orEmpty()
                        val libPlaylists = runCatching { lib.playlists }.getOrDefault(null).orEmpty()
                        if (libSongs.isNotEmpty() || libPlaylists.isNotEmpty()) lib
                        else {
                            val playable = libraryRepository.searchOfflinePlayableSongs(trimmed)
                            com.lofiq.core.model.OfflineSearchCollection(
                                songs = playable,
                                offlinePlayableIds = playable.mapTo(HashSet()) { it.id }
                            )
                        }
                    }.getOrDefault(com.lofiq.core.model.OfflineSearchCollection())
                    if (generation != activeSearchGeneration.get()) return@launch
                    applyOfflineCollection(trimmed, activeCategory, fallbackCollection, isOfflineNotice = true)
                    return@launch
                }

                val rankedSongs = SearchRankingEngine.rankAndDeduplicateSongs(
                    query = trimmed,
                    candidates = rawSongs,
                    localHistoryIds = historySongs.mapTo(HashSet()) { it.id },
                    limit = 30
                )

                val bestSongMatch = rankedSongs.firstOrNull { song ->
                    val normT = SearchRankingEngine.normalizeQueryText(song.title)
                    val normQ = SearchRankingEngine.normalizeQueryText(trimmed)
                    normT == normQ || normT.startsWith(normQ)
                } ?: rankedSongs.firstOrNull()

                val otherSongs = if (bestSongMatch != null) {
                    rankedSongs.filterNot { it.id == bestSongMatch.id }
                } else {
                    rankedSongs
                }

                seenSongIds.clear()
                rankedSongs.forEach { seenSongIds.add(it.id) }

                val paginationPair = runCatching {
                    val pair = musicRepository.getLastPaginationState(trimmed)
                    (pair.first as? String)?.takeIf { it.isNotBlank() } to (pair.second as? Int)
                }.getOrNull()
                nextYtContinuation = paginationPair?.first ?: safeYtToken
                nextSaavnPage = paginationPair?.second ?: safeSaavnNext

                val cleanRemoteSuggestions = (remoteSuggestions + safeMultiSuggestions)
                    .filterIsInstance<String>()
                val blendedSuggestions = buildBlendedSuggestions(trimmed, cleanRemoteSuggestions, historyEntries)
                val topEntity = SearchRankingEngine.selectTopResult(
                    query = trimmed,
                    category = activeCategory,
                    songs = rankedSongs,
                    albums = safeAlbums,
                    artists = safeArtists,
                    playlists = safePlaylists
                )
                val didYouMean = safeDidYouMean ?: SearchRankingEngine.findConservativeDidYouMean(
                    query = trimmed,
                    songs = rankedSongs,
                    artists = safeArtists,
                    suggestions = blendedSuggestions
                )

                _uiState.update {
                    it.copy(
                        topResult = bestSongMatch,
                        topMatchEntity = topEntity,
                        searchResults = otherSongs,
                        albums = safeAlbums,
                        artists = safeArtists,
                        playlists = safePlaylists,
                        querySuggestions = blendedSuggestions,
                        didYouMeanQuery = didYouMean,
                        isSearching = false,
                        isRefreshing = false,
                        isLoadingMore = false,
                        canLoadMoreSongs = (!nextYtContinuation.isNullOrBlank() || nextSaavnPage != null) && rankedSongs.size < MAX_PAGINATED_SONGS,
                        isOfflineMode = false,
                        isShowingOfflineResults = false,
                        offlinePlayableIds = emptySet(),
                        pendingOnlineQuery = null,
                        providerErrors = safeProviderErrors
                    )
                }
                enrichMissingSearchArtistPortraits(generation)
                LofiQLogger.d(
                    LofiQLogger.Category.SEARCH,
                    "Search completed for '$trimmed': songs=${rankedSongs.size}, albums=${safeAlbums.size}, artists=${safeArtists.size}, playlists=${safePlaylists.size}"
                )
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (t is VirtualMachineError) throw t
                if (generation != activeSearchGeneration.get()) return@launch
                LofiQLogger.e(LofiQLogger.Category.SEARCH, "Search error: ${t.message}")
                val isNetErr = !isOnlineNow() || com.lofiq.core.common.NetworkErrorClassifier.isLikelyNetworkFailure(t)
                _uiState.update {
                    it.copy(
                        isSearching = false,
                        isRefreshing = false,
                        isOfflineMode = isNetErr,
                        pendingOnlineQuery = if (isNetErr) trimmed else null,
                        errorMessage = if (isNetErr) {
                            "Connection unavailable. Check your internet to search online."
                        } else {
                            "Failed to search: ${t.localizedMessage ?: "Unexpected error"}"
                        }
                    )
                }
            }
        }
    }

    private fun applyOfflineCollection(
        query: String,
        category: SearchFilterCategory,
        collection: com.lofiq.core.model.OfflineSearchCollection,
        isOfflineNotice: Boolean
    ) {
        val songs = collection.songs
        val bestMatch = songs.firstOrNull { song ->
            val t = SearchRankingEngine.normalizeQueryText(song.title)
            val q = SearchRankingEngine.normalizeQueryText(query)
            t == q || t.startsWith(q)
        } ?: songs.firstOrNull()
        val otherResults = if (bestMatch != null) songs.filterNot { it.id == bestMatch.id } else songs

        val localSuggestions = recentSearches.value
            .mapNotNull { item ->
                when (item) {
                    is RecentSearchItem.QueryEntry -> item.query
                    is RecentSearchItem.SongEntry -> item.song.title
                }
            }
            .filter {
                val n = SearchRankingEngine.normalizeQueryText(it)
                val q = SearchRankingEngine.normalizeQueryText(query)
                n.contains(q) && !n.equals(q, ignoreCase = true)
            }
            .distinct()
            .take(6)

        nextYtContinuation = null
        nextSaavnPage = null
        seenSongIds.clear()
        songs.forEach { seenSongIds.add(it.id) }

        val topEntity = SearchRankingEngine.selectTopResult(
            query = query,
            category = category,
            songs = songs,
            albums = collection.albums,
            artists = collection.artists,
            playlists = collection.playlists
        )

        _uiState.update {
            it.copy(
                topResult = bestMatch,
                topMatchEntity = topEntity,
                searchResults = otherResults,
                albums = collection.albums,
                artists = collection.artists,
                playlists = collection.playlists,
                querySuggestions = localSuggestions,
                didYouMeanQuery = null,
                isSearching = false,
                isRefreshing = false,
                isLoadingMore = false,
                canLoadMoreSongs = false,
                isOfflineMode = isOfflineNotice,
                isShowingOfflineResults = isOfflineNotice,
                offlinePlayableIds = collection.offlinePlayableIds,
                pendingOnlineQuery = if (isOfflineNotice) query else null,
                errorMessage = if (songs.isEmpty() && collection.playlists.isEmpty()) {
                    "You're offline. Online search requires Wi-Fi or mobile data."
                } else {
                    "Offline results from your Library, Downloads & Local Music."
                }
            )
        }
    }

    private fun buildBlendedSuggestions(
        query: String,
        remote: List<String>,
        history: List<RecentSearchItem>
    ): List<String> {
        val normQuery = SearchRankingEngine.normalizeQueryText(query)
        val localMatches = history.mapNotNull { entry ->
            val label = when (entry) {
                is RecentSearchItem.QueryEntry -> entry.query
                is RecentSearchItem.SongEntry -> entry.song.title
            }
            label.takeIf { SearchRankingEngine.normalizeQueryText(it).contains(normQuery) }
        }
        return (localMatches + remote)
            .map { it.trim() }
            .filter { it.isNotBlank() && !it.equals(query, ignoreCase = true) }
            .distinctBy { SearchRankingEngine.normalizeQueryText(it) }
            .take(10)
    }

    fun loadMoreSongs() {
        val current = _uiState.value
        val trimmed = current.query.trim()
        if (trimmed.isBlank() || current.isLoadingMore || !current.canLoadMoreSongs || current.isOfflineMode) return
        if (seenSongIds.size >= MAX_PAGINATED_SONGS) {
            _uiState.update { it.copy(canLoadMoreSongs = false) }
            return
        }
        val ytToken = nextYtContinuation
        val saavnPage = nextSaavnPage
        if (ytToken.isNullOrBlank() && saavnPage == null) {
            _uiState.update { it.copy(canLoadMoreSongs = false) }
            return
        }

        val generation = activeSearchGeneration.get()
        paginationJob?.cancel()
        _uiState.update { it.copy(isLoadingMore = true) }

        paginationJob = viewModelScope.launch {
            try {
                val page = musicRepository.loadMoreSearchSongs(
                    query = trimmed,
                    youtubeContinuationToken = ytToken,
                    jiosaavnNextPage = saavnPage,
                    alreadySeenIds = seenSongIds.toSet(),
                    limit = 20
                )
                if (generation != activeSearchGeneration.get()) return@launch
                val newSongs = page.songs.filter { seenSongIds.add(it.id) }
                nextYtContinuation = page.nextYoutubeContinuationToken
                nextSaavnPage = page.nextJioSaavnPage
                _uiState.update { state ->
                    val merged = (state.searchResults + newSongs).take(MAX_PAGINATED_SONGS)
                    val stillHasMore = page.hasMore && merged.size < MAX_PAGINATED_SONGS && newSongs.isNotEmpty()
                    state.copy(
                        searchResults = merged,
                        isLoadingMore = false,
                        canLoadMoreSongs = stillHasMore
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation != activeSearchGeneration.get()) return@launch
                _uiState.update { it.copy(isLoadingMore = false) }
            }
        }
    }

    private var detailRetryAction: (() -> Unit)? = null

    fun retryDetailCollection() {
        detailRetryAction?.invoke()
    }

    fun openAlbum(album: Album) {
        detailRetryAction = { openAlbum(album) }
        detailJob?.cancel()
        _detailState.value = SearchDetailState(
            title = album.title,
            subtitle = album.artist.ifBlank { "Album" } + if (album.year.isNotBlank()) " • ${album.year}" else "",
            typeLabel = "ALBUM",
            artworkUrl = album.artworkUrl,
            tracks = emptyList(),
            isLoading = true,
            errorMessage = null,
            sourceType = QueueSourceType.ALBUM
        )
        detailJob = viewModelScope.launch {
            var loadError: String? = null
            val tracks = try {
                if (isOnlineNow()) {
                    musicRepository.loadAlbumTracks(album)
                } else {
                    val offline = libraryRepository.searchOfflinePlayableSongs(album.title)
                    if (offline.isEmpty()) {
                        loadError = "You're offline. Connect to load this album."
                    }
                    offline
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                loadError = if (!isOnlineNow() || com.lofiq.core.common.NetworkErrorClassifier.isLikelyNetworkFailure(e)) {
                    "Connection issue while loading album."
                } else {
                    "Unable to load album tracks right now."
                }
                emptyList()
            }
            _detailState.update { current ->
                current?.copy(tracks = tracks, isLoading = false, errorMessage = loadError)
            }
        }
    }

    private fun enrichMissingSearchArtistPortraits(generation: Long) {
        if (!::artistImageProvider.isInitialized || !isOnlineNow()) return
        val snapshot = _uiState.value
        val topArtist = (snapshot.topMatchEntity as? SearchTopResult.ArtistMatch)?.artist
        val namesToResolve = buildList {
            if (topArtist != null && !com.lofiq.data.artist.ArtistImageProvider.isValidPortraitUrl(topArtist.imageUrl)) {
                add(topArtist.name)
            }
            snapshot.artists
                .filter { !com.lofiq.data.artist.ArtistImageProvider.isValidPortraitUrl(it.imageUrl) }
                .take(10)
                .forEach { add(it.name) }
        }.distinct()
        if (namesToResolve.isEmpty()) return

        viewModelScope.launch {
            val resolvedMap = runCatching {
                artistImageProvider.resolveArtistPortraitsBatch(namesToResolve, maxCount = 10)
            }.getOrDefault(emptyMap())
            if (resolvedMap.isEmpty() || generation != activeSearchGeneration.get()) return@launch

            _uiState.update { cur ->
                val updatedArtists = cur.artists.map { artist ->
                    if (com.lofiq.data.artist.ArtistImageProvider.isValidPortraitUrl(artist.imageUrl)) {
                        artist
                    } else {
                        val key = com.lofiq.feature.home.discovery.ArtistIdentityNormalizer.canonicalKey(artist.name)
                        val resolved = resolvedMap[key]
                        if (resolved != null && com.lofiq.data.artist.ArtistImageProvider.isValidPortraitUrl(resolved.portraitUrl)) {
                            artist.copy(
                                id = resolved.canonicalId.ifBlank { artist.id },
                                imageUrl = resolved.portraitUrl
                            )
                        } else {
                            artist
                        }
                    }
                }
                val curTopArtist = (cur.topMatchEntity as? SearchTopResult.ArtistMatch)?.artist
                val updatedTop = if (curTopArtist != null &&
                    !com.lofiq.data.artist.ArtistImageProvider.isValidPortraitUrl(curTopArtist.imageUrl)
                ) {
                    val key = com.lofiq.feature.home.discovery.ArtistIdentityNormalizer.canonicalKey(curTopArtist.name)
                    val resolved = resolvedMap[key]
                    if (resolved != null && com.lofiq.data.artist.ArtistImageProvider.isValidPortraitUrl(resolved.portraitUrl)) {
                        SearchTopResult.ArtistMatch(
                            curTopArtist.copy(
                                id = resolved.canonicalId.ifBlank { curTopArtist.id },
                                imageUrl = resolved.portraitUrl
                            )
                        )
                    } else cur.topMatchEntity
                } else cur.topMatchEntity

                cur.copy(artists = updatedArtists, topMatchEntity = updatedTop)
            }
        }
    }

    fun openArtist(artist: Artist) {
        detailRetryAction = { openArtist(artist) }
        detailJob?.cancel()
        _detailState.value = SearchDetailState(
            title = artist.name,
            subtitle = artist.description.ifBlank { "Artist" },
            typeLabel = "ARTIST",
            artworkUrl = artist.imageUrl,
            tracks = emptyList(),
            isLoading = true,
            errorMessage = null,
            sourceType = QueueSourceType.ARTIST_RADIO,
            seedArtistName = artist.name
        )
        detailJob = viewModelScope.launch {
            val detailArtworkJob = if (
                !com.lofiq.data.artist.ArtistImageProvider.isValidPortraitUrl(artist.imageUrl) &&
                ::artistImageProvider.isInitialized &&
                isOnlineNow()
            ) {
                launch {
                    val resolved = runCatching { artistImageProvider.resolveArtistProfile(artist.name) }.getOrNull()
                    if (resolved != null && com.lofiq.data.artist.ArtistImageProvider.isValidPortraitUrl(resolved.portraitUrl)) {
                        _detailState.update { cur ->
                            if (cur != null && cur.title == artist.name && cur.typeLabel == "ARTIST") {
                                cur.copy(artworkUrl = resolved.portraitUrl)
                            } else cur
                        }
                    }
                }
            } else null

            var loadError: String? = null
            val tracks = try {
                if (isOnlineNow()) {
                    musicRepository.loadArtistTracks(artist)
                } else {
                    val offline = libraryRepository.searchOfflinePlayableSongs(artist.name)
                    if (offline.isEmpty()) {
                        loadError = "You're offline. Connect to load tracks for ${artist.name}."
                    }
                    offline
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                loadError = if (!isOnlineNow() || com.lofiq.core.common.NetworkErrorClassifier.isLikelyNetworkFailure(e)) {
                    "Connection issue while loading artist tracks."
                } else {
                    "Unable to load artist tracks right now."
                }
                emptyList()
            }
            _detailState.update { current ->
                current?.copy(
                    tracks = tracks,
                    isLoading = false,
                    errorMessage = loadError,
                    subtitle = if (tracks.isNotEmpty()) "Artist • ${tracks.size} Tracks" else artist.description.ifBlank { "Artist" }
                )
            }
        }
    }

    fun openPlaylist(playlist: Playlist) {
        detailRetryAction = { openPlaylist(playlist) }
        detailJob?.cancel()
        _detailState.value = SearchDetailState(
            title = playlist.name,
            subtitle = playlist.description.ifBlank { "Playlist" },
            typeLabel = "PLAYLIST",
            artworkUrl = playlist.artworkUrl,
            tracks = emptyList(),
            isLoading = true,
            errorMessage = null,
            sourceType = QueueSourceType.PLAYLIST
        )
        detailJob = viewModelScope.launch {
            var loadError: String? = null
            val tracks = try {
                val localPl = libraryRepository.getPlaylistSongsSync(playlist.id)
                if (localPl.isNotEmpty()) {
                    localPl
                } else if (isOnlineNow()) {
                    musicRepository.loadPlaylistTracks(playlist)
                } else {
                    loadError = "You're offline. Connect to load this playlist."
                    emptyList()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                loadError = if (!isOnlineNow() || com.lofiq.core.common.NetworkErrorClassifier.isLikelyNetworkFailure(e)) {
                    "Connection issue while loading playlist."
                } else {
                    "Unable to load playlist tracks right now."
                }
                emptyList()
            }
            _detailState.update { current ->
                current?.copy(
                    tracks = tracks,
                    isLoading = false,
                    errorMessage = loadError,
                    subtitle = if (tracks.isNotEmpty()) "${tracks.size} Tracks" else playlist.description.ifBlank { "Playlist" }
                )
            }
        }
    }

    fun closeDetailCollection() {
        detailJob?.cancel()
        _detailState.value = null
    }

    fun playDetailSong(song: Song, queue: List<Song>) {
        val detail = _detailState.value
        viewModelScope.launch {
            searchHistoryRepository.addSong(song)
        }
        val idx = queue.indexOfFirst { it.id == song.id }.coerceAtLeast(0)
        playbackEngine.playQueue(
            songs = queue,
            startIndex = idx,
            sourceType = detail?.sourceType ?: QueueSourceType.SEARCH_RESULT,
            seedArtistName = detail?.seedArtistName
        )
    }

    fun playSong(song: Song) {
        viewModelScope.launch {
            searchHistoryRepository.addSong(song)
        }
        playbackEngine.playSong(song, sourceType = QueueSourceType.SEARCH_RESULT)
    }

    fun playRecentSong(entry: RecentSearchItem.SongEntry) {
        playSong(entry.song)
    }

    fun toggleFavorite(song: Song) {
        viewModelScope.launch {
            libraryRepository.toggleFavorite(song)
        }
    }
}
