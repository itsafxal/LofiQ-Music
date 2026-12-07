package com.lofiq.data.repository

import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.common.LofiQLogger
import com.lofiq.core.database.dao.MetadataCacheDao
import com.lofiq.core.database.entities.CachedMetadataEntity
import com.lofiq.core.model.Song
import com.lofiq.data.model.ArtistCardData
import com.lofiq.feature.home.discovery.ArtistIdentityNormalizer
import com.lofiq.feature.home.discovery.MusicContentClassifier
import com.lofiq.feature.home.discovery.TrackInteractionSignal
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class HomeFeedCacheManager @Inject constructor(
    private val metadataCacheDao: MetadataCacheDao,
    private val json: Json,
    private val dispatchers: DispatcherProvider,
    private val diagnosticsTracker: com.lofiq.data.sync.SyncDiagnosticsTracker? = null,
    private val databaseHealthTracker: com.lofiq.core.database.safety.DatabaseHealthTracker? = null
) {
    private val inMemoryShelves = ConcurrentHashMap<String, List<Song>>()
    private val inMemoryShelfTimestamps = ConcurrentHashMap<String, Long>()
    private val inMemoryShelfExpiries = ConcurrentHashMap<String, Long>()
    private val inMemoryArtists = Collections.synchronizedList(mutableListOf<ArtistCardData>())
    @Volatile private var isLoadedFromDisk = false
    private val loadMutex = Mutex()
    private val _isFeedDataReadyFlow = kotlinx.coroutines.flow.MutableStateFlow(false)
    val isFeedDataReadyFlow: kotlinx.coroutines.flow.StateFlow<Boolean> = _isFeedDataReadyFlow.asStateFlow()

    companion object {
        private const val PREFIX_SHELF = "home_feed_shelf_v2_"
        private const val KEY_ARTISTS = "home_feed_artists_v2"
        private const val KEY_SIGNALS = "home_discovery_signals_v1"
        const val DEFAULT_SHELF_TTL_MS = 8L * 60L * 60L * 1000L
        const val MAX_CACHED_SHELVES = 44
        const val MAX_INTERACTION_SIGNALS = 150

        val PRIMARY_SHELF_KEYS = listOf(
            "dynamic_artist_0",
            "dynamic_artist_1",
            "dynamic_artist_2",
            "dynamic_artist_3",
            "dynamic_artist_4",
            "dynamic_seed_song",
            "heavy_rotation",
            "new_releases",
            "spotify_recommendations",
            "youtube_mix",
            "malayalam_trending",
            "malayalam_melodies",
            "malayalam_sushin",
            "malayalam_nostalgia",
            "malayalam_lofi",
            "malayalam_hesham",
            "malayalam_vineeth",
            "malayalam_party",
            "malayalam_vidyasagar",
            "malayalam_hiphop",
            "malayalam_gopi",
            "tamil_hits",
            "tamil_anirudh",
            "tamil_rahman",
            "tamil_romance",
            "tamil_kuthu",
            "tamil_yuvan",
            "tamil_harris",
            "tamil_sid",
            "tamil_santhosh",
            "tamil_ilayaraja",
            "trending_india",
            "bollywood_hits",
            "hindi_arijit",
            "hindi_melodies",
            "hindi_shreya",
            "hindi_pritam",
            "hindi_soul",
            "hindi_sonu",
            "hindi_diljit",
            "suggestions_for_you",
            "south_hits",
            "punjabi_hits",
            "romantic_melodies",
            "lofi_chill",
            "indie_india",
            "party_anthems",
            "retro_classics",
            "global_top",
            "workout_beats",
            "acoustic_peace",
            "devotional_peace"
        )
    }

    suspend fun loadFromDisk(): Pair<Map<String, List<Song>>, List<ArtistCardData>> = withContext(dispatchers.io) {
        if (isLoadedFromDisk && inMemoryShelves.isNotEmpty()) {
            return@withContext Pair(HashMap(inMemoryShelves), ArrayList(inMemoryArtists))
        }

        loadMutex.withLock {
            if (isLoadedFromDisk && inMemoryShelves.isNotEmpty()) {
                return@withContext Pair(HashMap(inMemoryShelves), ArrayList(inMemoryArtists))
            }

            val loadedShelves = mutableMapOf<String, List<Song>>()
            try {
                // High-performance single-query batch load of all cached shelves (<20ms)
                val entities = metadataCacheDao.getByPrefix(PREFIX_SHELF)
                val entityMap = entities.associateBy { it.key.removePrefix(PREFIX_SHELF) }

                val obsoleteLegacyFragments = listOf("rainy_coffeehouse", "dyn_facet_", "stage_classics", "duet_harmonies")
                val cleanedDiskUpdates = mutableListOf<CachedMetadataEntity>()
                val processedKeys = mutableSetOf<String>()
                for (key in PRIMARY_SHELF_KEYS) {
                    val entity = entityMap[key]
                    if (entity != null) processedKeys.add(key)
                    if (entity != null && entity.jsonContent.isNotBlank() &&
                        obsoleteLegacyFragments.none { key.contains(it) }
                    ) {
                        try {
                            val decoded = json.decodeFromString<List<Song>>(entity.jsonContent)
                            val songs = decoded.filter { MusicContentClassifier.classify(it).isMusicTrack }
                            if (songs.isNotEmpty()) {
                                loadedShelves[key] = songs
                                inMemoryShelves[key] = songs
                                inMemoryShelfTimestamps[key] = entity.cachedAt
                                inMemoryShelfExpiries[key] = entity.expiresAt
                                if (songs.size < decoded.size) {
                                    cleanedDiskUpdates.add(entity.copy(jsonContent = json.encodeToString(songs)))
                                }
                            } else {
                                metadataCacheDao.delete(PREFIX_SHELF + key)
                            }
                        } catch (e: Exception) {
                            LofiQLogger.w(LofiQLogger.Category.CACHE, "Failed to decode cached shelf '$key': ${e.message}")
                        }
                    } else if (entity != null && obsoleteLegacyFragments.any { key.contains(it) }) {
                        metadataCacheDao.delete(PREFIX_SHELF + key)
                    }
                }

                // Also load any dynamic/custom shelves that were persisted under PREFIX_SHELF
                for ((shelfKey, entity) in entityMap) {
                    if (!processedKeys.contains(shelfKey) && !loadedShelves.containsKey(shelfKey) && entity.jsonContent.isNotBlank()) {
                        if (obsoleteLegacyFragments.any { shelfKey.contains(it) }) {
                            metadataCacheDao.delete(PREFIX_SHELF + shelfKey)
                            continue
                        }
                        try {
                            val decoded = json.decodeFromString<List<Song>>(entity.jsonContent)
                            val songs = decoded.filter { MusicContentClassifier.classify(it).isMusicTrack }
                            if (songs.isNotEmpty()) {
                                loadedShelves[shelfKey] = songs
                                inMemoryShelves[shelfKey] = songs
                                inMemoryShelfTimestamps[shelfKey] = entity.cachedAt
                                inMemoryShelfExpiries[shelfKey] = entity.expiresAt
                                if (songs.size < decoded.size) {
                                    cleanedDiskUpdates.add(entity.copy(jsonContent = json.encodeToString(songs)))
                                }
                            } else {
                                metadataCacheDao.delete(PREFIX_SHELF + shelfKey)
                            }
                        } catch (_: Exception) {}
                    }
                }
                if (cleanedDiskUpdates.isNotEmpty()) {
                    runCatching { metadataCacheDao.putAll(cleanedDiskUpdates) }
                }
                databaseHealthTracker?.reportHealthy()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                databaseHealthTracker?.reportFailure(e)
                LofiQLogger.w(LofiQLogger.Category.CACHE, "Batch shelf load error: ${e.message}")
            }

            val loadedArtists = mutableListOf<ArtistCardData>()
            try {
                val entity = metadataCacheDao.get(KEY_ARTISTS)
                if (entity != null && entity.jsonContent.isNotBlank()) {
                    // Scrub any legacy poisoned song-thumbnail URLs on load so artist portraits stay accurate.
                    val artists = json.decodeFromString<List<ArtistCardData>>(entity.jsonContent)
                        .map { card ->
                            val cleanUrl = if (card.artworkUrl.isNotBlank() && ArtistIdentityNormalizer.isLikelyTrackThumbnailUrl(card.artworkUrl)) {
                                ""
                            } else {
                                card.artworkUrl
                            }
                            card.copy(artworkUrl = cleanUrl)
                        }
                    if (artists.isNotEmpty()) {
                        loadedArtists.addAll(artists)
                        synchronized(inMemoryArtists) {
                            inMemoryArtists.clear()
                            inMemoryArtists.addAll(artists)
                        }
                    }
                }
            } catch (e: Exception) {
                LofiQLogger.w(LofiQLogger.Category.CACHE, "Failed to decode cached artists: ${e.message}")
            }

            isLoadedFromDisk = true
            _isFeedDataReadyFlow.value = inMemoryShelves.isNotEmpty()
            if (loadedShelves.isNotEmpty()) {
                diagnosticsTracker?.recordCacheHit()
            } else {
                diagnosticsTracker?.recordCacheMiss()
            }
            LofiQLogger.i(
                LofiQLogger.Category.CACHE,
                "HomeFeedCacheManager: Restored ${loadedShelves.size} shelves and ${loadedArtists.size} artists from persistent cache in a single batch"
            )
            Pair(loadedShelves, loadedArtists)
        }
    }

    fun isShelfFresh(key: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val songs = inMemoryShelves[key] ?: return false
        if (songs.isEmpty()) return false
        val expiresAt = inMemoryShelfExpiries[key] ?: 0L
        if (expiresAt > 0L) {
            return nowMs < expiresAt
        }
        val cachedAt = inMemoryShelfTimestamps[key] ?: 0L
        if (cachedAt <= 0L) return false
        return (nowMs - cachedAt) < DEFAULT_SHELF_TTL_MS
    }

    suspend fun saveShelvesBatch(
        shelves: Map<String, List<Song>>,
        ttlByKeyMs: Map<String, Long> = emptyMap()
    ) = withContext(dispatchers.io) {
        if (shelves.isEmpty()) return@withContext
        val cleanShelves = shelves.mapValues { (_, songs) ->
            songs.filter { MusicContentClassifier.classify(it).isMusicTrack }
        }.filterValues { it.isNotEmpty() }
        if (cleanShelves.isEmpty()) return@withContext
        val now = System.currentTimeMillis()
        inMemoryShelves.putAll(cleanShelves)
        cleanShelves.keys.forEach { key ->
            val ttl = ttlByKeyMs[key] ?: DEFAULT_SHELF_TTL_MS
            inMemoryShelfTimestamps[key] = now
            inMemoryShelfExpiries[key] = now + ttl
        }
        _isFeedDataReadyFlow.value = inMemoryShelves.isNotEmpty()
        val entities = cleanShelves.mapNotNull { (key, songs) ->
            if (songs.isEmpty()) return@mapNotNull null
            try {
                val jsonContent = json.encodeToString(songs)
                val ttl = ttlByKeyMs[key] ?: DEFAULT_SHELF_TTL_MS
                CachedMetadataEntity(
                    key = PREFIX_SHELF + key,
                    jsonContent = jsonContent,
                    cachedAt = now,
                    expiresAt = now + ttl
                )
            } catch (e: Exception) {
                LofiQLogger.w(LofiQLogger.Category.CACHE, "Failed to serialize shelf '$key': ${e.message}")
                null
            }
        }
        if (entities.isNotEmpty()) {
            try {
                metadataCacheDao.putAll(entities)
                databaseHealthTracker?.reportHealthy()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                databaseHealthTracker?.reportFailure(e)
                LofiQLogger.w(LofiQLogger.Category.CACHE, "Failed to batch persist ${entities.size} shelves: ${e.message}")
            }
        }
        evictExcessShelvesIfNeeded()
    }

    suspend fun saveShelf(key: String, songs: List<Song>) = saveShelfWithTtl(key, songs, DEFAULT_SHELF_TTL_MS)

    suspend fun saveShelfWithTtl(
        key: String,
        songs: List<Song>,
        ttlMs: Long = DEFAULT_SHELF_TTL_MS
    ) = withContext(dispatchers.io) {
        val cleanSongs = songs.filter { MusicContentClassifier.classify(it).isMusicTrack }
        if (cleanSongs.isEmpty()) return@withContext
        val now = System.currentTimeMillis()
        inMemoryShelves[key] = cleanSongs
        inMemoryShelfTimestamps[key] = now
        inMemoryShelfExpiries[key] = now + ttlMs
        _isFeedDataReadyFlow.value = inMemoryShelves.isNotEmpty()
        try {
            val jsonContent = json.encodeToString(cleanSongs)
            metadataCacheDao.put(
                CachedMetadataEntity(
                    key = PREFIX_SHELF + key,
                    jsonContent = jsonContent,
                    cachedAt = now,
                    expiresAt = now + ttlMs
                )
            )
            evictExcessShelvesIfNeeded()
        } catch (e: Exception) {
            LofiQLogger.w(LofiQLogger.Category.CACHE, "Failed to persist shelf '$key': ${e.message}")
        }
    }

    private suspend fun evictExcessShelvesIfNeeded() {
        if (inMemoryShelves.size <= MAX_CACHED_SHELVES) return
        val victims = inMemoryShelfTimestamps.entries
            .sortedBy { it.value }
            .take((inMemoryShelves.size - MAX_CACHED_SHELVES).coerceAtLeast(0))
            .map { it.key }
        for (key in victims) {
            inMemoryShelves.remove(key)
            inMemoryShelfTimestamps.remove(key)
            inMemoryShelfExpiries.remove(key)
            try {
                metadataCacheDao.delete(PREFIX_SHELF + key)
            } catch (_: Exception) {}
        }
    }

    suspend fun saveArtists(artists: List<ArtistCardData>) = withContext(dispatchers.io) {
        if (artists.isEmpty()) return@withContext
        synchronized(inMemoryArtists) {
            inMemoryArtists.clear()
            inMemoryArtists.addAll(artists)
        }
        try {
            val jsonContent = json.encodeToString(artists)
            metadataCacheDao.put(
                CachedMetadataEntity(
                    key = KEY_ARTISTS,
                    jsonContent = jsonContent,
                    cachedAt = System.currentTimeMillis()
                )
            )
        } catch (e: Exception) {
            LofiQLogger.w(LofiQLogger.Category.CACHE, "Failed to persist artists: ${e.message}")
        }
    }

    @Serializable
    data class DiscoverySignalsBundle(
        val interactions: List<TrackInteractionSignal> = emptyList(),
        val dislikedSongIds: Set<String> = emptySet(),
        val dismissedShelfIds: Set<String> = emptySet()
    )

    suspend fun loadDiscoverySignals(): DiscoverySignalsBundle = withContext(dispatchers.io) {
        try {
            val entity = metadataCacheDao.get(KEY_SIGNALS) ?: return@withContext DiscoverySignalsBundle()
            if (entity.jsonContent.isBlank()) return@withContext DiscoverySignalsBundle()
            json.decodeFromString<DiscoverySignalsBundle>(entity.jsonContent)
        } catch (e: Exception) {
            LofiQLogger.w(LofiQLogger.Category.CACHE, "Failed to load discovery signals: ${e.message}")
            DiscoverySignalsBundle()
        }
    }

    suspend fun saveDiscoverySignals(bundle: DiscoverySignalsBundle) = withContext(dispatchers.io) {
        try {
            val bounded = bundle.copy(
                interactions = bundle.interactions.takeLast(MAX_INTERACTION_SIGNALS),
                dislikedSongIds = bundle.dislikedSongIds.toList().takeLast(200).toSet(),
                dismissedShelfIds = bundle.dismissedShelfIds.toList().takeLast(60).toSet()
            )
            metadataCacheDao.put(
                CachedMetadataEntity(
                    key = KEY_SIGNALS,
                    jsonContent = json.encodeToString(bounded),
                    cachedAt = System.currentTimeMillis(),
                    expiresAt = System.currentTimeMillis() + 90L * 24L * 60L * 60L * 1000L
                )
            )
        } catch (e: Exception) {
            LofiQLogger.w(LofiQLogger.Category.CACHE, "Failed to save discovery signals: ${e.message}")
        }
    }

    fun getMemoryCachedShelves(): Map<String, List<Song>> = HashMap(inMemoryShelves)

    fun getMemoryCachedShelf(key: String): List<Song>? = inMemoryShelves[key]

    suspend fun loadSingleShelfFromDisk(key: String): List<Song>? = withContext(dispatchers.io) {
        inMemoryShelves[key]?.let { return@withContext it }
        try {
            val entity = metadataCacheDao.get(PREFIX_SHELF + key) ?: return@withContext null
            if (entity.jsonContent.isBlank()) return@withContext null
            val songs = json.decodeFromString<List<Song>>(entity.jsonContent)
            if (songs.isNotEmpty()) {
                inMemoryShelves[key] = songs
                inMemoryShelfTimestamps[key] = entity.cachedAt
                inMemoryShelfExpiries[key] = entity.expiresAt
                evictExcessShelvesIfNeeded()
                songs
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun getMemoryCachedArtists(): List<ArtistCardData> = synchronized(inMemoryArtists) { ArrayList(inMemoryArtists) }

    fun hasMemoryCache(): Boolean = inMemoryShelves.isNotEmpty()

    suspend fun invalidateShelf(key: String) = withContext(dispatchers.io) {
        inMemoryShelves.remove(key)
        inMemoryShelfTimestamps.remove(key)
        inMemoryShelfExpiries.remove(key)
        try {
            metadataCacheDao.delete(PREFIX_SHELF + key)
        } catch (e: Exception) {
            LofiQLogger.w(LofiQLogger.Category.CACHE, "Failed to invalidate shelf '$key': ${e.message}")
        }
    }

    suspend fun clearAllCaches() = withContext(dispatchers.io) {
        inMemoryShelves.clear()
        inMemoryShelfTimestamps.clear()
        inMemoryShelfExpiries.clear()
        synchronized(inMemoryArtists) {
            inMemoryArtists.clear()
        }
        try {
            metadataCacheDao.deleteByPrefix(PREFIX_SHELF)
            metadataCacheDao.delete(KEY_ARTISTS)
        } catch (e: Exception) {
            LofiQLogger.w(LofiQLogger.Category.CACHE, "Failed to clear feed caches: ${e.message}")
        }
    }

    /**
     * Invalidates personalized Home discovery caches after onboarding/preference edits
     * while preserving Downloads, Local Music, Favorites, Playback History, and Accounts.
     */
    suspend fun invalidatePersonalizedRecommendations() = clearAllCaches()
}
