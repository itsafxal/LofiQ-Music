package com.lofiq.feature.home.discovery

import com.lofiq.core.model.Song

/**
 * Pure JVM-testable coordinator separating the three independent HomeScreen discovery bounds:
 *
 * 1. [HomeFeedCacheManager.MAX_CACHED_SHELVES] (44): LRU Room/L2 persistent shelf cache.
 * 2. [MAX_ACTIVE_HYDRATED_SHELVES] (32): Maximum shelves retaining full track lists in active UI RAM.
 * 3. [MAX_SESSION_SAFETY_SHELVES] (140): Defensive upper ceiling for continuous session discovery
 *    after exhausting genuine provider streams, dynamic artists, related-song seeds, and facets.
 *
 * Distant offscreen shelves outside the viewport window preserve their stable position & layout
 * metadata while dehydrating their song payloads cleanly, preventing scroll jumps and unbounded
 * memory growth during extended browsing past 28..100+ shelves.
 */
object ContinuousDiscoveryPager {

    /** Active hydrated shelves with full track payloads retained in UI RAM around viewport + hero top. */
    const val MAX_ACTIVE_HYDRATED_SHELVES = 32

    /** Top pinned hero shelves always kept warm for instant back-to-top navigation. */
    const val PINNED_HERO_SHELF_COUNT = 4

    /** Buffer radius around visible shelf indices within which shelves remain hydrated. */
    const val VIEWPORT_HYDRATION_RADIUS = 12

    /** Consecutive low-yield / duplicate-only batches before concluding provider inventory exhaustion. */
    const val MAX_CONSECUTIVE_LOW_YIELD_BATCHES = 3

    /** Defensive safety ceiling preventing infinite pathological network loops (~140 unique shelves). */
    const val MAX_SESSION_SAFETY_SHELVES = 140

    /** Minimum unique non-duplicate tracks required for a dynamically discovered shelf to be kept. */
    const val MIN_UNIQUE_DISCOVERY_TRACKS = 4

    /**
     * Computes the exact set of shelf indices in `0 until totalShelves` that should retain
     * full track payloads in active UI RAM given the user's current visible shelf range.
     */
    fun computeActiveHydratedIndices(
        totalShelves: Int,
        firstVisibleShelfIndex: Int,
        lastVisibleShelfIndex: Int,
        maxHydrated: Int = MAX_ACTIVE_HYDRATED_SHELVES,
        pinnedHeroCount: Int = PINNED_HERO_SHELF_COUNT,
        viewportRadius: Int = VIEWPORT_HYDRATION_RADIUS
    ): Set<Int> {
        if (totalShelves <= 0) return emptySet()
        if (totalShelves <= maxHydrated) {
            return (0 until totalShelves).toSet()
        }

        val active = LinkedHashSet<Int>(maxHydrated)

        // 1. Pin top hero shelves (Quick Picks, Latest Releases, Trending, Top Artists)
        val pinnedCap = pinnedHeroCount.coerceAtMost(totalShelves).coerceAtMost(maxHydrated)
        for (i in 0 until pinnedCap) {
            active.add(i)
        }

        // 2. Keep active viewport window & immediate scroll buffers hydrated
        val safeFirst = firstVisibleShelfIndex.coerceIn(0, totalShelves - 1)
        val safeLast = lastVisibleShelfIndex.coerceIn(safeFirst, totalShelves - 1)
        val center = (safeFirst + safeLast) / 2

        val windowStart = (safeFirst - viewportRadius).coerceAtLeast(0)
        val windowEnd = (safeLast + viewportRadius).coerceAtMost(totalShelves - 1)

        // Prioritize currently visible shelves first so active viewport never starves
        for (i in safeFirst..safeLast) {
            if (active.size >= maxHydrated) break
            active.add(i)
        }

        // Expand outward symmetrically from the viewport center within radius
        var offset = 1
        while (active.size < maxHydrated && (center - offset >= windowStart || center + offset <= windowEnd)) {
            val right = center + offset
            if (right in windowStart..windowEnd && active.size < maxHydrated) {
                active.add(right)
            }
            val left = center - offset
            if (left in windowStart..windowEnd && active.size < maxHydrated) {
                active.add(left)
            }
            offset++
        }

        return active
    }

    /**
     * Extracts fresh, canonicalized artist names from newly fetched tracks that have not yet been
     * seeded in this browsing session, enabling organic artist spotlight expansion as users scroll.
     */
    fun extractNovelArtistsFromTracks(
        tracks: List<Song>,
        alreadySeededArtistKeys: Set<String>,
        maxToExtract: Int = 8
    ): List<String> {
        if (tracks.isEmpty()) return emptyList()
        val counts = LinkedHashMap<String, Pair<String, Int>>()
        for (song in tracks) {
            for (artistName in ArtistIdentityNormalizer.extractArtists(song.artist)) {
                val key = ArtistIdentityNormalizer.canonicalKey(artistName)
                if (key.isBlank() || alreadySeededArtistKeys.contains(key)) continue
                val existing = counts[key]
                if (existing == null) {
                    counts[key] = ArtistIdentityNormalizer.canonicalDisplayName(artistName) to 1
                } else {
                    counts[key] = existing.first to (existing.second + 1)
                }
            }
        }
        return counts.values
            .sortedByDescending { it.second }
            .map { it.first }
            .take(maxToExtract)
    }

    /**
     * Extracts novel playable seed tracks from fetched discovery shelves (preferring distinct primary artists)
     * to power continuous radio-based `BASED_ON_SONG` shelves in deep scroll batches.
     */
    fun extractNovelSeedSongsFromTracks(
        tracks: List<Song>,
        alreadyUsedSeedIds: Set<String>,
        alreadyUsedCanonicalTracks: Set<String>,
        maxToExtract: Int = 6
    ): List<Song> {
        if (tracks.isEmpty()) return emptyList()
        val result = mutableListOf<Song>()
        val pickedArtists = HashSet<String>()
        for (song in tracks) {
            if (song.id.isBlank() || alreadyUsedSeedIds.contains(song.id)) continue
            val canonicalTrack = ArtistIdentityNormalizer.canonicalTrackIdentity(song)
            if (alreadyUsedCanonicalTracks.contains(canonicalTrack)) continue
            val primaryArtistKey = ArtistIdentityNormalizer.extractArtists(song.artist)
                .firstOrNull()?.let { ArtistIdentityNormalizer.canonicalKey(it) }.orEmpty()
            if (primaryArtistKey.isNotBlank() && !pickedArtists.add(primaryArtistKey)) continue
            result.add(song)
            if (result.size >= maxToExtract) break
        }
        return result
    }
}
