package com.lofiq.data.repository

import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.common.LofiQLogger
import com.lofiq.core.database.dao.FavoriteDao
import com.lofiq.core.database.dao.PlaybackHistoryDao
import com.lofiq.core.database.dao.PlaylistDao
import com.lofiq.core.database.dao.SongDao
import com.lofiq.core.database.entities.FavoriteEntity
import com.lofiq.core.database.entities.PlaylistEntity
import com.lofiq.core.database.entities.PlaylistSongCrossRef
import com.lofiq.core.database.entities.SongEntity
import com.lofiq.core.datastore.LofiQPreferences
import com.lofiq.core.model.*
import com.lofiq.data.artist.ArtistImageProvider
import com.lofiq.data.search.SearchRankingEngine
import com.lofiq.resolver.cache.ResolutionCache
import com.lofiq.resolver.core.TrackIdentityMatcher
import com.lofiq.resolver.providers.youtube.YouTubeMetadataProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MusicRepository @Inject constructor(
    private val youTubeMetadataProvider: YouTubeMetadataProvider,
    private val jioSaavnClient: com.lofiq.data.jiosaavn.JioSaavnClient,
    private val songDao: SongDao,
    private val dispatchers: DispatcherProvider
) {
    @Inject
    lateinit var artistImageProvider: ArtistImageProvider

    private data class CachedMultiSearch(
        val page: MultiEntitySearchPage,
        val cachedAtMs: Long
    )

    private data class CachedSuggestions(
        val suggestions: List<String>,
        val cachedAtMs: Long
    )

    private data class CachedPaginationState(
        val youtubeContinuationToken: String?,
        val jiosaavnNextPage: Int?,
        val cachedAtMs: Long
    )

    private val searchCacheLock = Any()
    private val multiSearchCache = Collections.synchronizedMap(
        object : LinkedHashMap<String, CachedMultiSearch>(40, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedMultiSearch>?): Boolean = size > 40
        }
    )
    private val suggestionCache = Collections.synchronizedMap(
        object : LinkedHashMap<String, CachedSuggestions>(40, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedSuggestions>?): Boolean = size > 40
        }
    )
    private val paginationCache = Collections.synchronizedMap(
        object : LinkedHashMap<String, CachedPaginationState>(40, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedPaginationState>?): Boolean = size > 40
        }
    )

    private companion object {
        const val SEARCH_CACHE_TTL_MS = 120_000L
    }

    fun getLastPaginationState(query: String): Pair<String?, Int?> {
        val key = SearchRankingEngine.normalizeQueryText(query)
        synchronized(searchCacheLock) {
            val cached = paginationCache[key] ?: return null to null
            if ((System.currentTimeMillis() - cached.cachedAtMs) > SEARCH_CACHE_TTL_MS) return null to null
            return cached.youtubeContinuationToken to cached.jiosaavnNextPage
        }
    }

    suspend fun searchSongs(query: String, limit: Int = 25): List<Song> = withContext(dispatchers.io) {
        if (query.isBlank()) return@withContext emptyList()
        val trimmedQuery = query.trim()

        val (saavnPage, ytPage) = coroutineScope {
            val saavnDeferred = async {
                runCatching { jioSaavnClient.searchSongsPaginated(trimmedQuery, limit = 20, page = 1) }
                    .getOrElse { e ->
                        if (e is CancellationException) throw e
                        com.lofiq.data.jiosaavn.JioSaavnSongPage(emptyList())
                    }
            }
            val ytDeferred = async {
                kotlinx.coroutines.withTimeoutOrNull(3_200L) {
                    runCatching { youTubeMetadataProvider.searchSongsPaginated(trimmedQuery, limit = limit, continuationToken = null) }
                        .getOrElse { e ->
                            if (e is CancellationException) throw e
                            com.lofiq.resolver.providers.youtube.YtSearchSongPage(emptyList(), null)
                        }
                } ?: com.lofiq.resolver.providers.youtube.YtSearchSongPage(emptyList(), null)
            }
            saavnDeferred.await() to ytDeferred.await()
        }

        val nextSaavn = if (saavnPage.hasMore) saavnPage.page + 1 else null
        synchronized(searchCacheLock) {
            paginationCache[SearchRankingEngine.normalizeQueryText(trimmedQuery)] = CachedPaginationState(
                youtubeContinuationToken = ytPage.continuationToken,
                jiosaavnNextPage = nextSaavn,
                cachedAtMs = System.currentTimeMillis()
            )
        }

        val combined = saavnPage.songs + ytPage.songs
        SearchRankingEngine.rankAndDeduplicateSongs(
            query = trimmedQuery,
            candidates = combined,
            limit = limit
        )
    }

    /**
     * Fetches Page 1 of [query] together with independent YouTube & JioSaavn pagination cursors
     * so individual HomeScreen shelves can progressively load additional pages without state collisions.
     */
    suspend fun searchSongsPage(query: String, limit: Int = 25): SearchSongsMorePage = withContext(dispatchers.io) {
        if (query.isBlank()) return@withContext SearchSongsMorePage()
        val trimmedQuery = query.trim()
        val errors = LinkedHashMap<String, String>()

        val (saavnPage, ytPage) = coroutineScope {
            val saavnDeferred = async {
                runCatching { jioSaavnClient.searchSongsPaginated(trimmedQuery, limit = 20, page = 1) }
                    .getOrElse { e ->
                        if (e is CancellationException) throw e
                        errors["jiosaavn"] = e.message ?: "Unavailable"
                        com.lofiq.data.jiosaavn.JioSaavnSongPage(emptyList())
                    }
            }
            val ytDeferred = async {
                kotlinx.coroutines.withTimeoutOrNull(3_200L) {
                    runCatching { youTubeMetadataProvider.searchSongsPaginated(trimmedQuery, limit = limit, continuationToken = null) }
                        .getOrElse { e ->
                            if (e is CancellationException) throw e
                            errors["youtube"] = e.message ?: "Unavailable"
                            com.lofiq.resolver.providers.youtube.YtSearchSongPage(emptyList(), null)
                        }
                } ?: com.lofiq.resolver.providers.youtube.YtSearchSongPage(emptyList(), null)
            }
            saavnDeferred.await() to ytDeferred.await()
        }

        val nextSaavn = if (saavnPage.hasMore) saavnPage.page + 1 else null
        val nextYt = ytPage.continuationToken?.takeIf { it.isNotBlank() }
        val ranked = SearchRankingEngine.rankAndDeduplicateSongs(
            query = trimmedQuery,
            candidates = saavnPage.songs + ytPage.songs,
            limit = limit
        )

        SearchSongsMorePage(
            songs = ranked,
            nextYoutubeContinuationToken = nextYt,
            nextJioSaavnPage = nextSaavn,
            hasMore = !nextYt.isNullOrBlank() || nextSaavn != null,
            providerErrors = errors
        )
    }

    suspend fun searchMultiEntity(
        query: String,
        category: SearchFilterCategory = SearchFilterCategory.ALL,
        limit: Int = 25,
        localHistorySongs: List<Song> = emptyList(),
        includeSongs: Boolean = true
    ): MultiEntitySearchPage = withContext(dispatchers.io) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return@withContext MultiEntitySearchPage(query = "", category = category)

        val cacheKey = "${category.name}:$includeSongs:${SearchRankingEngine.normalizeQueryText(trimmed)}"
        synchronized(searchCacheLock) {
            val cached = multiSearchCache[cacheKey]
            if (cached != null && (System.currentTimeMillis() - cached.cachedAtMs) < SEARCH_CACHE_TTL_MS) {
                return@withContext cached.page.copy(isFromCache = true)
            }
        }

        val providerErrors = LinkedHashMap<String, String>()
        val needSongs = includeSongs && (category == SearchFilterCategory.ALL || category == SearchFilterCategory.SONGS)
        val needAlbums = category == SearchFilterCategory.ALL || category == SearchFilterCategory.ALBUMS
        val needArtists = category == SearchFilterCategory.ALL || category == SearchFilterCategory.ARTISTS
        val needPlaylists = category == SearchFilterCategory.ALL || category == SearchFilterCategory.PLAYLISTS

        val pageResult = coroutineScope {
            val saavnSongsDef = if (needSongs) async {
                runCatching { jioSaavnClient.searchSongsPaginated(trimmed, limit = 20, page = 1) }
            } else null

            val ytSongsDef = if (needSongs) async {
                kotlinx.coroutines.withTimeoutOrNull(3_200L) {
                    runCatching { youTubeMetadataProvider.searchSongsPaginated(trimmed, limit = limit, continuationToken = null) }
                } ?: Result.success(com.lofiq.resolver.providers.youtube.YtSearchSongPage(emptyList(), null))
            } else null

            val saavnAutoDef = async {
                runCatching { jioSaavnClient.searchStructuredAutocomplete(trimmed) }
            }

            val ytSuggestDef = async {
                runCatching { youTubeMetadataProvider.getSearchSuggestions(trimmed) }
            }

            val ytAlbumsDef = if (needAlbums) async {
                runCatching { youTubeMetadataProvider.searchAlbums(trimmed, limit = 15) }
            } else null

            val ytPlaylistsDef = if (needPlaylists) async {
                runCatching { youTubeMetadataProvider.searchPlaylists(trimmed, limit = 15) }
            } else null

            val dynamicArtistsDef = if (needArtists && ::artistImageProvider.isInitialized) async {
                runCatching {
                    artistImageProvider.searchArtistsDynamic(trimmed, languages = emptyList(), limit = 15).map { card ->
                        Artist(
                            id = card.id,
                            name = card.name,
                            imageUrl = card.artworkUrl,
                            songCount = card.songs.size,
                            description = card.subtitle
                        )
                    }
                }
            } else null

            val saavnSongsRes = saavnSongsDef?.await()
            saavnSongsRes?.exceptionOrNull()?.let { e ->
                if (e is CancellationException) throw e
                providerErrors["jiosaavn_songs"] = e.message ?: "Unavailable"
            }

            val ytSongsRes = ytSongsDef?.await()
            ytSongsRes?.exceptionOrNull()?.let { e ->
                if (e is CancellationException) throw e
                providerErrors["youtube_songs"] = e.message ?: "Unavailable"
            }

            val saavnAuto = saavnAutoDef.await().getOrElse { e ->
                if (e is CancellationException) throw e
                providerErrors["jiosaavn_autocomplete"] = e.message ?: "Unavailable"
                com.lofiq.data.jiosaavn.JioSaavnStructuredSearch()
            }

            val ytSuggestions = ytSuggestDef.await().getOrElse { e ->
                if (e is CancellationException) throw e
                emptyList()
            }

            val ytAlbums = ytAlbumsDef?.await()?.getOrElse { e ->
                if (e is CancellationException) throw e
                providerErrors["youtube_albums"] = e.message ?: "Unavailable"
                emptyList()
            }.orEmpty()

            val ytPlaylists = ytPlaylistsDef?.await()?.getOrElse { e ->
                if (e is CancellationException) throw e
                providerErrors["youtube_playlists"] = e.message ?: "Unavailable"
                emptyList()
            }.orEmpty()

            val dynamicArtists = dynamicArtistsDef?.await()?.getOrElse { e ->
                if (e is CancellationException) throw e
                emptyList()
            }.orEmpty()

            val saavnSongsPage = saavnSongsRes?.getOrNull()
            val ytSongsPage = ytSongsRes?.getOrNull()

            val localHistoryIds = localHistorySongs.map { it.id }.toSet()
            val rawSongs = buildList {
                saavnSongsPage?.songs?.let { addAll(it) }
                if (needSongs) addAll(saavnAuto.songs)
                ytSongsPage?.songs?.let { addAll(it) }
            }
            val rankedSongs = if (needSongs) {
                SearchRankingEngine.rankAndDeduplicateSongs(
                    query = trimmed,
                    candidates = rawSongs,
                    localHistoryIds = localHistoryIds,
                    limit = limit
                )
            } else emptyList()

            val rankedAlbums = if (needAlbums) {
                SearchRankingEngine.rankAndDeduplicateAlbums(
                    query = trimmed,
                    albums = ytAlbums + saavnAuto.albums,
                    limit = 16
                )
            } else emptyList()

            val rankedArtists = if (needArtists) {
                SearchRankingEngine.rankAndDeduplicateArtists(
                    query = trimmed,
                    artists = dynamicArtists + saavnAuto.artists,
                    limit = 16
                )
            } else emptyList()

            val rankedPlaylists = if (needPlaylists) {
                SearchRankingEngine.rankAndDeduplicatePlaylists(
                    query = trimmed,
                    playlists = ytPlaylists + saavnAuto.playlists,
                    limit = 16
                )
            } else emptyList()

            val combinedSuggestions = (saavnAuto.suggestions + ytSuggestions)
                .distinctBy { SearchRankingEngine.normalizeQueryText(it) }
                .filterNot { it.equals(trimmed, ignoreCase = true) }
                .take(10)

            val topResult = SearchRankingEngine.selectTopResult(
                query = trimmed,
                category = category,
                songs = rankedSongs,
                albums = rankedAlbums,
                artists = rankedArtists,
                playlists = rankedPlaylists
            )

            val didYouMean = SearchRankingEngine.findConservativeDidYouMean(
                query = trimmed,
                songs = rankedSongs,
                artists = rankedArtists,
                suggestions = combinedSuggestions
            )

            val nextSaavn = if (saavnSongsPage?.hasMore == true) saavnSongsPage.page + 1 else null
            val nextYt = ytSongsPage?.continuationToken

            MultiEntitySearchPage(
                query = trimmed,
                category = category,
                topResult = topResult,
                songs = rankedSongs,
                albums = rankedAlbums,
                artists = rankedArtists,
                playlists = rankedPlaylists,
                suggestions = combinedSuggestions,
                didYouMeanQuery = didYouMean,
                youtubeContinuationToken = nextYt,
                jiosaavnNextPage = nextSaavn,
                hasMoreSongs = !nextYt.isNullOrBlank() || nextSaavn != null,
                isFromCache = false,
                providerErrors = providerErrors
            )
        }

        if (pageResult.songs.isNotEmpty() || pageResult.albums.isNotEmpty() ||
            pageResult.artists.isNotEmpty() || pageResult.playlists.isNotEmpty()
        ) {
            synchronized(searchCacheLock) {
                multiSearchCache[cacheKey] = CachedMultiSearch(pageResult, System.currentTimeMillis())
                suggestionCache[SearchRankingEngine.normalizeQueryText(trimmed)] =
                    CachedSuggestions(pageResult.suggestions, System.currentTimeMillis())
            }
        }
        pageResult
    }

    suspend fun loadMoreSearchSongs(
        query: String,
        youtubeContinuationToken: String?,
        jiosaavnNextPage: Int?,
        alreadySeenIds: Set<String>,
        limit: Int = 25
    ): SearchSongsMorePage = withContext(dispatchers.io) {
        if (youtubeContinuationToken.isNullOrBlank() && jiosaavnNextPage == null) {
            return@withContext SearchSongsMorePage()
        }
        val errors = LinkedHashMap<String, String>()
        val (ytPage, saavnPage) = coroutineScope {
            val ytDef = if (!youtubeContinuationToken.isNullOrBlank()) async {
                runCatching {
                    youTubeMetadataProvider.searchSongsPaginated(
                        query = query,
                        limit = limit,
                        continuationToken = youtubeContinuationToken
                    )
                }.getOrElse { e ->
                    if (e is CancellationException) throw e
                    errors["youtube"] = e.message ?: "Pagination failed"
                    com.lofiq.resolver.providers.youtube.YtSearchSongPage(emptyList(), null)
                }
            } else null

            val saavnDef = if (jiosaavnNextPage != null) async {
                runCatching {
                    jioSaavnClient.searchSongsPaginated(query = query, limit = 20, page = jiosaavnNextPage)
                }.getOrElse { e ->
                    if (e is CancellationException) throw e
                    errors["jiosaavn"] = e.message ?: "Pagination failed"
                    com.lofiq.data.jiosaavn.JioSaavnSongPage(emptyList(), page = jiosaavnNextPage, hasMore = false)
                }
            } else null

            (ytDef?.await() ?: com.lofiq.resolver.providers.youtube.YtSearchSongPage(emptyList(), null)) to
                (saavnDef?.await() ?: com.lofiq.data.jiosaavn.JioSaavnSongPage(emptyList(), hasMore = false))
        }

        val combined = (ytPage.songs + saavnPage.songs).filter { it.id !in alreadySeenIds }
        val ranked = SearchRankingEngine.rankAndDeduplicateSongs(query, combined, limit = limit)
            .filter { it.id !in alreadySeenIds }
        val nextYt = ytPage.continuationToken?.takeIf { it != youtubeContinuationToken }
        val nextSaavn = if (saavnPage.hasMore && jiosaavnNextPage != null) jiosaavnNextPage + 1 else null

        SearchSongsMorePage(
            songs = ranked,
            nextYoutubeContinuationToken = nextYt,
            nextJioSaavnPage = nextSaavn,
            hasMore = (!nextYt.isNullOrBlank() || nextSaavn != null) && ranked.isNotEmpty(),
            providerErrors = errors
        )
    }

    suspend fun loadAlbumTracks(album: Album): List<Song> = withContext(dispatchers.io) {
        val tracks = when {
            album.id.startsWith("saavn_alb_") -> jioSaavnClient.fetchAlbumTracks(album.id).second
            album.id.startsWith("MPREb_") || album.id.startsWith("OLAK") ->
                runCatching { youTubeMetadataProvider.fetchBrowseSongs(album.id, maxPages = 8) }.getOrDefault(emptyList())
            else -> emptyList()
        }
        if (tracks.isNotEmpty()) return@withContext tracks
        val fallbackQuery = listOf(album.title, album.artist).filter { it.isNotBlank() && it != "Album" }.joinToString(" ")
        if (fallbackQuery.isBlank()) return@withContext emptyList()
        searchSongs(fallbackQuery, limit = 20)
    }

    suspend fun loadPlaylistTracks(playlist: Playlist): List<Song> = withContext(dispatchers.io) {
        when {
            playlist.id.startsWith("saavn_pl_") -> jioSaavnClient.fetchPlaylistTracks(playlist.id).second
            else -> {
                val browseId = youTubeMetadataProvider.normalizePlaylistBrowseId(playlist.id)
                youTubeMetadataProvider.fetchBrowseSongs(browseId, maxPages = 12)
            }
        }
    }

    suspend fun loadArtistTracks(artist: Artist): List<Song> = withContext(dispatchers.io) {
        val browseTracks = if (artist.id.startsWith("UC") || artist.id.startsWith("MPLA")) {
            runCatching { youTubeMetadataProvider.fetchBrowseSongs(artist.id, maxPages = 4) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        if (browseTracks.size >= 8) return@withContext browseTracks
        val searched = searchSongs("${artist.name} songs", limit = 25)
        (browseTracks + searched).distinctBy { it.id }
    }

    suspend fun getSearchSuggestions(query: String): List<String> = withContext(dispatchers.io) {
        if (query.isBlank()) return@withContext emptyList()
        val key = SearchRankingEngine.normalizeQueryText(query)
        synchronized(searchCacheLock) {
            val cached = suggestionCache[key]
            if (cached != null && (System.currentTimeMillis() - cached.cachedAtMs) < SEARCH_CACHE_TTL_MS) {
                return@withContext cached.suggestions
            }
        }
        val (yt, saavn) = coroutineScope {
            val ytDef = async {
                runCatching { youTubeMetadataProvider.getSearchSuggestions(query) }.getOrDefault(emptyList())
            }
            val saavnDef = async {
                runCatching { jioSaavnClient.searchStructuredAutocomplete(query).suggestions }.getOrDefault(emptyList())
            }
            ytDef.await() to saavnDef.await()
        }
        val merged = (saavn + yt).distinctBy { SearchRankingEngine.normalizeQueryText(it) }.take(10)
        synchronized(searchCacheLock) {
            suggestionCache[key] = CachedSuggestions(merged, System.currentTimeMillis())
        }
        merged
    }

    suspend fun getAutocompleteSongs(query: String): List<Song> = withContext(dispatchers.io) {
        if (query.isBlank()) return@withContext emptyList()
        val songs = try { jioSaavnClient.getAutocomplete(query).first } catch (e: Exception) { emptyList() }
        val userWantsSpecialVersion = TrackIdentityMatcher.userRequestsSpecialVersion(query)
        if (userWantsSpecialVersion) songs else songs.filter { !TrackIdentityMatcher.isKaraokeOrIncompatibleTrack(it.title, it.artist) }
    }

    suspend fun getTrendingSongs(limit: Int = 20): List<Song> = withContext(dispatchers.io) {
        youTubeMetadataProvider.getTrendingSongs(limit = limit)
    }

    private val relatedQueueEngine: com.lofiq.playback.engine.QueueRecommendationEngine by lazy {
        com.lofiq.playback.engine.QueueRecommendationEngine(
            youTubeMetadataProvider = youTubeMetadataProvider,
            jioSaavnClient = jioSaavnClient,
            preferences = null
        )
    }

    suspend fun getRelatedSongs(seedSong: Song, limit: Int = 20): List<Song> = withContext(dispatchers.io) {
        val queueResult = runCatching {
            relatedQueueEngine.fetchNextRecommendedTracks(
                seedSong = seedSong,
                sourceType = QueueSourceType.SONG_RADIO,
                seedArtistName = com.lofiq.feature.home.discovery.ArtistIdentityNormalizer
                    .extractArtists(seedSong.artist)
                    .firstOrNull(),
                existingUpcomingSongs = emptyList(),
                recentlyPlayedSongs = listOf(seedSong),
                excludedCanonicalKeys = emptySet(),
                dislikedSongIds = emptySet(),
                limit = limit.coerceAtLeast(10)
            )
        }.getOrNull()

        val gatedFromEngine = (queueResult?.selectedForQueue.orEmpty() + queueResult?.rankedPreviewPool.orEmpty())
            .distinctBy { it.id }
            .filterNot { it.id == seedSong.id }
            .take(limit)

        if (gatedFromEngine.isNotEmpty()) {
            return@withContext gatedFromEngine
        }

        val radio = if (seedSong.id.startsWith("yt_") || seedSong.providerId == "youtube") {
            val videoId = seedSong.id.removePrefix("yt_").takeIf { it.isNotBlank() }
            if (videoId != null) {
                try {
                    youTubeMetadataProvider.fetchRadioSongs(videoId, limit = limit)
                } catch (_: Exception) {
                    emptyList()
                }
            } else {
                emptyList()
            }
        } else {
            emptyList()
        }

        val seedEvidence = com.lofiq.playback.engine.QueueAdmissionGate.extractSongLanguageEvidence(seedSong)
        val lockedMood = com.lofiq.playback.engine.QueueRecommendationPlanner.detectMood(seedSong)
        val primaryArtist = com.lofiq.feature.home.discovery.ArtistIdentityNormalizer
            .extractArtists(seedSong.artist)
            .firstOrNull()
            .orEmpty()
        val fallbackQuery = listOf(
            seedSong.title,
            primaryArtist,
            seedEvidence.language?.displayName.orEmpty()
        ).filter { it.isNotBlank() }.joinToString(" ")
        val searchFallback = if (fallbackQuery.isNotBlank()) {
            try {
                searchSongs(fallbackQuery)
            } catch (_: Exception) {
                emptyList()
            }
        } else {
            emptyList()
        }

        val combined = (radio + searchFallback).distinctBy { it.id }
        val blockedIds = hashSetOf(seedSong.id, seedSong.id.removePrefix("yt_"))
        val blockedCanonicalKeys = HashSet<String>().apply {
            addAll(com.lofiq.playback.engine.QueueRecommendationPlanner.equivalentTrackKeys(seedSong))
        }
        val isSpecialSeed = com.lofiq.playback.engine.QueueAdmissionGate.isExplicitSpecialContentSeed(seedSong)
        val admitted = mutableListOf<Song>()
        for (candidate in combined) {
            if (admitted.size >= limit) break
            val decision = com.lofiq.playback.engine.QueueAdmissionGate.evaluateCandidate(
                candidate = candidate,
                seedSong = seedSong,
                lockedLanguage = seedEvidence.language,
                lockedMood = lockedMood,
                sourceType = QueueSourceType.SONG_RADIO,
                blockedIds = blockedIds,
                blockedCanonicalKeys = blockedCanonicalKeys,
                isSpecialContentSession = isSpecialSeed,
                sourceLabel = "repository_related"
            )
            if (decision.admitted) {
                blockedIds.add(candidate.id)
                blockedIds.add(candidate.id.removePrefix("yt_"))
                blockedCanonicalKeys.addAll(com.lofiq.playback.engine.QueueRecommendationPlanner.equivalentTrackKeys(candidate))
                admitted.add(candidate)
            }
        }
        admitted
    }

    suspend fun getSongById(id: String): Song? = withContext(dispatchers.io) {
        songDao.getById(id)?.toDomain()
    }
}

@Singleton
class LibraryRepository @Inject constructor(
    private val favoriteDao: FavoriteDao,
    private val playlistDao: PlaylistDao,
    private val historyDao: PlaybackHistoryDao,
    private val songDao: SongDao,
    private val youTubeMetadataProvider: YouTubeMetadataProvider,
    private val firestoreSyncRepository: com.lofiq.data.firebase.FirestoreSyncRepository,
    private val dispatchers: DispatcherProvider,
    private val transactionRunner: com.lofiq.core.database.safety.DatabaseTransactionRunner =
        com.lofiq.core.database.safety.DatabaseTransactionRunner.DIRECT,
    private val databaseHealthTracker: com.lofiq.core.database.safety.DatabaseHealthTracker? = null
) {
    private val likedSyncMutex = Mutex()
    private val playlistSyncMutex = Mutex()

    fun observeFavorites(): Flow<List<Song>> {
        return favoriteDao.observeFavoriteSongs()
            .catch { error ->
                if (error is CancellationException) throw error
                databaseHealthTracker?.reportFailure(error)
                emit(emptyList())
            }
            .map { list ->
                databaseHealthTracker?.reportHealthy()
                list.map { it.toDomain(isFavorite = true) }
            }
    }

    fun observeDownloads(): Flow<List<Song>> {
        return songDao.observeDownloads()
            .catch { error ->
                if (error is CancellationException) throw error
                databaseHealthTracker?.reportFailure(error)
                emit(emptyList())
            }
            .map { list ->
                databaseHealthTracker?.reportHealthy()
                list.map { it.toDomain() }
            }
    }

    suspend fun searchOfflinePlayableSongs(query: String): List<Song> = withContext(dispatchers.io) {
        val clean = SearchRankingEngine.normalizeQueryText(query)
        val translitClean = SearchRankingEngine.transliteratedKey(query)
        if (clean.isBlank()) return@withContext emptyList()
        val downloaded = songDao.getDownloadsSync().map { it.toDomain() }
        val localMatches = songDao.searchLocal(query.trim())
            .map { it.toDomain() }
            .filter { song ->
                com.lofiq.core.common.NetworkErrorClassifier.isLocalTrackIdentifier(
                    providerId = song.providerId,
                    songId = song.id,
                    sourceUrl = song.sourceUrl
                )
            }
        val combined = (downloaded + localMatches)
            .distinctBy { it.id }
            .filter { song ->
                val haystack = SearchRankingEngine.normalizeQueryText("${song.title} ${song.artist} ${song.album}")
                val translitHaystack = SearchRankingEngine.transliteratedKey("${song.title} ${song.artist} ${song.album}")
                haystack.contains(clean) || (translitClean.isNotBlank() && translitHaystack.contains(translitClean))
            }
        SearchRankingEngine.rankAndDeduplicateSongs(query, combined, limit = 40)
    }

    suspend fun searchOfflineLibrary(
        query: String,
        isPlayableOffline: (Song) -> Boolean
    ): OfflineSearchCollection = withContext(dispatchers.io) {
        val clean = SearchRankingEngine.normalizeQueryText(query)
        val translitClean = SearchRankingEngine.transliteratedKey(query)
        if (clean.isBlank()) return@withContext OfflineSearchCollection()

        val downloaded = songDao.getDownloadsSync().map { it.toDomain() }
        val favorites = favoriteDao.observeFavoriteSongs().firstOrNull().orEmpty().map { it.toDomain(isFavorite = true) }
        val playlistEntities = playlistDao.observeAllPlaylists().firstOrNull().orEmpty()
        val playlistSongs = playlistEntities.flatMap { playlist ->
            playlistDao.getSongsForPlaylistSync(playlist.id).map { it.toDomain() }
        }
        val cachedSongs = songDao.searchLocal(query.trim()).map { it.toDomain() }

        fun matches(text: String): Boolean {
            val norm = SearchRankingEngine.normalizeQueryText(text)
            if (norm.contains(clean)) return true
            val tr = SearchRankingEngine.transliteratedKey(text)
            return translitClean.length >= 3 && tr.contains(translitClean)
        }

        val matchingSongs = (downloaded + favorites + playlistSongs + cachedSongs)
            .distinctBy { it.id }
            .filter { matches("${it.title} ${it.artist} ${it.album}") }

        val offlinePlayableIds = matchingSongs.filter(isPlayableOffline).mapTo(HashSet()) { it.id }

        // Prioritize genuinely offline-playable tracks ahead of cached streaming metadata
        val rankedPlayable = SearchRankingEngine.rankAndDeduplicateSongs(
            query = query,
            candidates = matchingSongs.filter { it.id in offlinePlayableIds },
            limit = 40
        )
        val rankedCachedOnly = SearchRankingEngine.rankAndDeduplicateSongs(
            query = query,
            candidates = matchingSongs.filter { it.id !in offlinePlayableIds },
            limit = 20
        )
        val orderedSongs = (rankedPlayable + rankedCachedOnly).distinctBy { it.id }

        val offlinePlaylists = playlistEntities
            .filter { matches("${it.name} ${it.description}") }
            .map {
                Playlist(
                    id = it.id,
                    name = it.name,
                    description = it.description,
                    artworkUrl = it.artworkUrl,
                    isSystem = it.isSystem,
                    createdAt = it.createdAt
                )
            }

        OfflineSearchCollection(
            songs = orderedSongs,
            offlinePlayableIds = offlinePlayableIds,
            playlists = offlinePlaylists
        )
    }

    suspend fun deleteDownload(songId: String) = withContext(dispatchers.io) {
        songDao.deleteDownload(songId)
    }

    suspend fun toggleFavorite(song: Song) = withContext(dispatchers.io) {
        val removed = transactionRunner.runInTransaction {
            val existing = songDao.getById(song.id)
            val entity = if (existing?.providerId == "local_download") {
                song.toEntity().copy(
                    providerId = "local_download",
                    sourceUrl = existing.sourceUrl,
                    addedAt = existing.addedAt
                )
            } else {
                song.toEntity()
            }
            songDao.insertOrUpdate(entity)
            if (favoriteDao.isFavorite(song.id)) {
                favoriteDao.removeFavorite(song.id)
                true
            } else {
                favoriteDao.addFavorite(FavoriteEntity(songId = song.id))
                false
            }
        }
        if (removed) {
            firestoreSyncRepository.removeFavoriteFromCloud(song.id)
        } else {
            firestoreSyncRepository.saveFavoriteToCloud(song)
        }
    }

    fun isFavorite(songId: String): Flow<Boolean> {
        return favoriteDao.observeIsFavorite(songId)
    }

    fun observePlaylists(): Flow<List<Playlist>> {
        return playlistDao.observeAllPlaylists()
            .catch { error ->
                if (error is CancellationException) throw error
                databaseHealthTracker?.reportFailure(error)
                emit(emptyList())
            }
            .map { list ->
                databaseHealthTracker?.reportHealthy()
            list.map {
                Playlist(
                    id = it.id,
                    name = it.name,
                    description = it.description,
                    artworkUrl = it.artworkUrl,
                    isSystem = it.isSystem,
                    createdAt = it.createdAt
                )
            }
        }
    }

    suspend fun createPlaylist(name: String, description: String = "") = withContext(dispatchers.io) {
        val playlist = PlaylistEntity(
            id = UUID.randomUUID().toString(),
            name = name,
            description = description,
            artworkUrl = "",
            isSystem = false,
            createdAt = System.currentTimeMillis()
        )
        playlistDao.insertPlaylist(playlist)
        firestoreSyncRepository.savePlaylistToCloud(
            Playlist(
                id = playlist.id,
                name = playlist.name,
                description = playlist.description,
                artworkUrl = playlist.artworkUrl,
                isSystem = playlist.isSystem,
                createdAt = playlist.createdAt
            )
        )
    }

    suspend fun deletePlaylist(playlistId: String) = withContext(dispatchers.io) {
        val existing = playlistDao.getPlaylistById(playlistId)
        if (existing != null) {
            playlistDao.deletePlaylist(existing)
            firestoreSyncRepository.deletePlaylistFromCloud(playlistId)
        }
    }

    suspend fun addSongToPlaylist(playlistId: String, song: Song) = withContext(dispatchers.io) {
        val (existing, songs) = transactionRunner.runInTransaction {
            val existingSong = songDao.getById(song.id)
            val entity = if (existingSong?.providerId == "local_download") {
                song.toEntity().copy(
                    providerId = "local_download",
                    sourceUrl = existingSong.sourceUrl,
                    addedAt = existingSong.addedAt
                )
            } else {
                song.toEntity()
            }
            songDao.insertOrUpdate(entity)
            val nextPosition = playlistDao.getNextSongPosition(playlistId)
            val crossRef = PlaylistSongCrossRef(
                playlistId = playlistId,
                songId = song.id,
                position = nextPosition,
                addedAt = System.currentTimeMillis()
            )
            playlistDao.addSongToPlaylist(crossRef)
            val playlist = playlistDao.getPlaylistById(playlistId)
            val playlistSongs = if (playlist != null) {
                playlistDao.getSongsForPlaylistSync(playlistId).map { it.toDomain() }
            } else {
                emptyList()
            }
            playlist to playlistSongs
        }
        if (existing != null) {
            firestoreSyncRepository.savePlaylistToCloud(
                Playlist(
                    id = existing.id,
                    name = existing.name,
                    description = existing.description,
                    artworkUrl = existing.artworkUrl,
                    isSystem = existing.isSystem,
                    createdAt = existing.createdAt,
                    songCount = songs.size
                ),
                songs = songs
            )
        }
    }

    suspend fun reorderPlaylistSongs(playlistId: String, orderedSongIds: List<String>) = withContext(dispatchers.io) {
        if (orderedSongIds.isEmpty()) return@withContext
        val (existing, songs) = transactionRunner.runInTransaction {
            playlistDao.reorderPlaylistSongs(playlistId, orderedSongIds)
            val playlist = playlistDao.getPlaylistById(playlistId)
            val reorderedSongs = if (playlist != null) {
                playlistDao.getSongsForPlaylistSync(playlistId).map { it.toDomain() }
            } else {
                emptyList()
            }
            playlist to reorderedSongs
        }
        if (existing != null) {
            firestoreSyncRepository.savePlaylistToCloud(
                Playlist(
                    id = existing.id,
                    name = existing.name,
                    description = existing.description,
                    artworkUrl = existing.artworkUrl,
                    isSystem = existing.isSystem,
                    createdAt = existing.createdAt,
                    songCount = songs.size
                ),
                songs = songs
            )
        }
    }

    fun observePlaylistSongs(playlistId: String): Flow<List<Song>> {
        return playlistDao.observeSongsForPlaylist(playlistId)
            .catch { error ->
                databaseHealthTracker?.reportFailure(error)
                emit(emptyList())
            }
            .map { list -> list.map { it.toDomain() } }
    }

    suspend fun getPlaylistSongsSync(playlistId: String): List<Song> = withContext(dispatchers.io) {
        try {
            playlistDao.getSongsForPlaylistSync(playlistId).map { it.toDomain() }
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun getAllPlaylistSongsSync(maxPlaylists: Int = 8): List<Song> = withContext(dispatchers.io) {
        try {
            val playlists = (playlistDao.observeAllPlaylists().firstOrNull() ?: emptyList()).take(maxPlaylists)
            val collected = ArrayList<Song>()
            for (playlist in playlists) {
                val songs = playlistDao.getSongsForPlaylistSync(playlist.id).map { it.toDomain() }
                collected.addAll(songs)
            }
            collected.distinctBy { it.id }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun observeHistory(): Flow<List<Song>> {
        return historyDao.observeRecentlyPlayed(50)
            .catch { error ->
                databaseHealthTracker?.reportFailure(error)
                emit(emptyList())
            }
            .map { list -> list.distinctBy { it.id }.map { it.toDomain() } }
    }

    suspend fun clearHistory() = withContext(dispatchers.io) {
        historyDao.clearHistory()
    }

    /**
     * Sync user's remote YouTube Music liked songs into local Room library
     */
    suspend fun syncRemoteLikedSongs(cookies: String): Int = withContext(dispatchers.io) {
        likedSyncMutex.withLock {
            try {
                val likedSongs = youTubeMetadataProvider.fetchBrowseLikedSongs(cookies)
                LofiQLogger.i(LofiQLogger.Category.PLAYBACK, "[LIBRARY][YOUTUBE] Liked songs fetched count=${likedSongs.size}")
                if (likedSongs.isNotEmpty()) {
                    val now = System.currentTimeMillis()
                    val favEntities = likedSongs.mapIndexed { idx, song ->
                        FavoriteEntity(songId = song.id, addedAt = now - idx * 1000L)
                    }
                    transactionRunner.runInTransaction {
                        songDao.insertOrUpdateAll(likedSongs.map { it.toEntity() })
                        favoriteDao.addFavorites(favEntities)
                    }
                    LofiQLogger.i(LofiQLogger.Category.PLAYBACK, "[LIBRARY][YOUTUBE] Successfully synced ${likedSongs.size} liked songs into Room")
                    return@withLock likedSongs.size
                }
            } catch (e: Exception) {
                LofiQLogger.w(LofiQLogger.Category.PLAYBACK, "syncRemoteLikedSongs failed: ${e.message}")
            }
            0
        }
    }

    /**
     * Sync user's remote YouTube Music playlists and their tracks into local Room library
     */
    suspend fun syncRemotePlaylists(cookies: String): Int = withContext(dispatchers.io) {
        playlistSyncMutex.withLock {
            var syncedCount = 0
            try {
                val remotePlaylists = youTubeMetadataProvider.fetchBrowseUserPlaylists(cookies)
                LofiQLogger.i(LofiQLogger.Category.PLAYBACK, "[LIBRARY][YOUTUBE] Playlists fetched count=${remotePlaylists.size}")
                for (pl in remotePlaylists) {
                    val existingPlaylist = playlistDao.getPlaylistById(pl.id)
                    val playlistEntity = PlaylistEntity(
                        id = pl.id,
                        name = pl.title,
                        description = pl.description,
                        artworkUrl = pl.artworkUrl,
                        isSystem = false,
                        createdAt = existingPlaylist?.createdAt ?: System.currentTimeMillis()
                    )

                    // Fetch songs for this playlist before mutating local DB so partial network failures never clear tracks
                    val songs = youTubeMetadataProvider.fetchBrowsePlaylistSongs(pl.id, cookies)
                    transactionRunner.runInTransaction {
                        playlistDao.insertPlaylist(playlistEntity)
                        if (songs.isNotEmpty()) {
                            songDao.insertOrUpdateAll(songs.map { it.toEntity() })
                            val crossRefs = songs.mapIndexed { index, song ->
                                PlaylistSongCrossRef(
                                    playlistId = pl.id,
                                    songId = song.id,
                                    position = index,
                                    addedAt = System.currentTimeMillis()
                                )
                            }
                            playlistDao.clearPlaylistSongs(pl.id)
                            playlistDao.addSongsToPlaylist(crossRefs)
                        }
                    }
                    if (songs.isNotEmpty()) {
                        LofiQLogger.i(LofiQLogger.Category.PLAYBACK, "[PLAYLIST][YOUTUBE] Playlist loaded playlistId=${pl.id} tracks=${songs.size}")
                    }
                    syncedCount++
                }
            } catch (e: Exception) {
                LofiQLogger.w(LofiQLogger.Category.PLAYBACK, "syncRemotePlaylists failed: ${e.message}")
            }
            syncedCount
        }
    }
}

@Singleton
class SettingsRepository @Inject constructor(
    private val preferences: LofiQPreferences,
    private val resolutionCache: ResolutionCache
) {
    val audioQuality: Flow<AudioQuality> = preferences.audioQuality
    val wifiAudioQuality: Flow<AudioQuality> = preferences.wifiAudioQuality
    val mobileAudioQuality: Flow<AudioQuality> = preferences.mobileAudioQuality
    val downloadQuality: Flow<AudioQuality> = preferences.downloadQuality
    val downloadWifiOnly: Flow<Boolean> = preferences.downloadWifiOnly
    val downloadSafTreeUri: Flow<String?> = preferences.downloadSafTreeUri
    val downloadAutoResume: Flow<Boolean> = preferences.downloadAutoResume
    val dynamicBackground: Flow<Boolean> = preferences.dynamicBackgroundEnabled
    val liquidGlassEnabled: Flow<Boolean> = preferences.liquidGlassEnabled
    val fullScreenArtworkEnabled: Flow<Boolean> = preferences.fullScreenArtworkEnabled
    val appIconTheme: Flow<com.lofiq.core.common.AppIconTheme> = preferences.appIconTheme.map {
        com.lofiq.core.common.AppIconTheme.fromId(it)
    }
    val customBrandColor: Flow<String?> = preferences.customBrandColor
    val seekbarStyle: Flow<com.lofiq.core.model.SeekbarStyle> = preferences.seekbarStyle
    val performanceModeEnabled: Flow<Boolean> = preferences.performanceModeEnabled
    val festiveThemeEnabled: Flow<Boolean> = preferences.festiveThemeEnabled
    val dismissedFestiveEventId: Flow<String?> = preferences.dismissedFestiveEventId

    suspend fun setAudioQuality(quality: AudioQuality) {
        preferences.setAudioQuality(quality)
    }

    suspend fun setWifiAudioQuality(quality: AudioQuality) {
        preferences.setWifiAudioQuality(quality)
    }

    suspend fun setMobileAudioQuality(quality: AudioQuality) {
        preferences.setMobileAudioQuality(quality)
    }

    suspend fun setDownloadQuality(quality: AudioQuality) {
        preferences.setDownloadQuality(quality)
    }

    suspend fun setDownloadWifiOnly(wifiOnly: Boolean) {
        preferences.setDownloadWifiOnly(wifiOnly)
    }

    suspend fun setDownloadSafTreeUri(uriString: String?) {
        preferences.setDownloadSafTreeUri(uriString)
    }

    suspend fun setDownloadAutoResume(enabled: Boolean) {
        preferences.setDownloadAutoResume(enabled)
    }

    suspend fun setDynamicBackground(enabled: Boolean) {
        preferences.setDynamicBackgroundEnabled(enabled)
    }

    suspend fun setLiquidGlassEnabled(enabled: Boolean) {
        preferences.setLiquidGlassEnabled(enabled)
    }

    suspend fun setFullScreenArtworkEnabled(enabled: Boolean) {
        preferences.setFullScreenArtworkEnabled(enabled)
    }

    suspend fun setAppIconTheme(theme: com.lofiq.core.common.AppIconTheme) {
        preferences.setAppIconTheme(theme.id)
    }

    suspend fun setCustomBrandColor(hex: String?) {
        preferences.setCustomBrandColor(hex)
    }

    suspend fun setSeekbarStyle(style: com.lofiq.core.model.SeekbarStyle) {
        preferences.setSeekbarStyle(style)
    }

    suspend fun setPerformanceModeEnabled(enabled: Boolean) {
        preferences.setPerformanceModeEnabled(enabled)
    }

    suspend fun setFestiveThemeEnabled(enabled: Boolean) {
        preferences.setFestiveThemeEnabled(enabled)
    }

    suspend fun setDismissedFestiveEventId(eventId: String?) {
        preferences.setDismissedFestiveEventId(eventId)
    }

    val crossfadeDurationSec: Flow<Int> = preferences.crossfadeDurationSec

    suspend fun setCrossfadeDurationSec(seconds: Int) {
        preferences.setCrossfadeDurationSec(seconds)
    }

    suspend fun clearCache() {
        resolutionCache.clear()
    }
}

// Mappers
fun SongEntity.toDomain(isFavorite: Boolean = false): Song {
    return Song(
        id = id,
        title = title,
        artist = artist,
        album = album,
        durationSeconds = durationSeconds,
        artworkUrl = artworkUrl,
        highResArtworkUrl = highResArtworkUrl,
        sourceUrl = sourceUrl,
        isFavorite = isFavorite,
        providerId = providerId,
        quality = AudioQuality.fromString(quality),
        addedAt = addedAt,
        playCount = playCount,
        lyrics = lyrics
    )
}

fun Song.toEntity(): SongEntity {
    return SongEntity(
        id = id,
        title = title,
        artist = artist,
        album = album,
        durationSeconds = durationSeconds,
        artworkUrl = artworkUrl,
        highResArtworkUrl = highResArtworkUrl,
        sourceUrl = sourceUrl,
        providerId = providerId,
        quality = quality.name,
        addedAt = addedAt,
        playCount = playCount,
        lyrics = lyrics
    )
}
