package com.lofiq.feature.home

import com.lofiq.core.model.Song
import com.lofiq.feature.home.discovery.ArtistIdentityNormalizer
import com.lofiq.feature.home.discovery.ContinuousDiscoveryPager
import com.lofiq.feature.home.discovery.DynamicShelfPlanner
import com.lofiq.feature.home.discovery.LanguageAffinityProfile
import com.lofiq.feature.home.discovery.MusicLanguage
import com.lofiq.feature.home.discovery.PersonalizedTasteProfile
import com.lofiq.feature.home.discovery.RankedArtistAffinity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinuousDiscoveryPaginationTest {

    private fun sampleProfile(): PersonalizedTasteProfile {
        val seeds = (1..12).map { i ->
            Song(
                id = "seed_$i",
                title = "Seed Track $i",
                artist = "Artist $i",
                durationSeconds = 200
            )
        }
        val artists = (1..12).map { i ->
            RankedArtistAffinity(
                canonicalKey = "artist_$i",
                displayName = "Artist $i",
                score = 20.0 - i,
                sampleSongs = listOf(seeds[i - 1]),
                primaryLanguage = MusicLanguage.MALAYALAM
            )
        }
        return PersonalizedTasteProfile(
            isColdStart = false,
            topArtists = artists,
            languageProfile = LanguageAffinityProfile(
                scores = mapOf(
                    MusicLanguage.MALAYALAM to 30.0,
                    MusicLanguage.TAMIL to 18.0,
                    MusicLanguage.HINDI to 10.0
                )
            ),
            recentSeedSongs = seeds,
            recentSearchQueries = listOf("acoustic", "chill", "night drive", "duets")
        )
    }

    @Test
    fun `planner sustains over 100 unique logical shelves past legacy 28 limit without duplicates`() {
        val profile = sampleProfile()
        val plannedKeys = LinkedHashSet<String>()
        val plannedIds = LinkedHashSet<String>()
        val discoveredArtists = mutableListOf<String>()
        val discoveredSeeds = mutableListOf<Song>()

        for (batch in 0..55) {
            val specs = DynamicShelfPlanner.planBatch(
                profile = profile,
                selectedCategory = "All",
                batch = batch,
                currentYear = 2026,
                alreadyPlannedKeys = plannedKeys,
                sessionSeed = 0,
                sessionDiscoveredArtists = discoveredArtists,
                sessionDiscoveredSeeds = discoveredSeeds
            )
            for (spec in specs) {
                assertTrue("Duplicate cacheKey at batch $batch: ${spec.cacheKey}", plannedKeys.add(spec.cacheKey))
                assertTrue("Duplicate shelfId at batch $batch: ${spec.shelfId}", plannedIds.add(spec.shelfId))
            }
            // Simulate organic artist & song discovery from each fetched batch
            if (batch < 35) {
                discoveredArtists.add("Discovered Vocalist ${batch + 1}")
                discoveredSeeds.add(
                    Song(
                        id = "organic_seed_$batch",
                        title = "Organic Discovery $batch",
                        artist = "Discovered Vocalist ${batch + 1}",
                        durationSeconds = 215
                    )
                )
            }
        }

        assertTrue(
            "Expected >= 100 unique logical shelves across continuous session (got ${plannedKeys.size})",
            plannedKeys.size >= 100
        )
    }

    @Test
    fun `active RAM hydration window stays bounded to 32 across 110 shelves while keeping top and viewport warm`() {
        val total = 110
        val earlyWindow = ContinuousDiscoveryPager.computeActiveHydratedIndices(
            totalShelves = total,
            firstVisibleShelfIndex = 5,
            lastVisibleShelfIndex = 10
        )
        assertTrue(earlyWindow.size <= ContinuousDiscoveryPager.MAX_ACTIVE_HYDRATED_SHELVES)
        assertTrue((0..3).all { it in earlyWindow })
        assertTrue((5..10).all { it in earlyWindow })

        val deepWindow = ContinuousDiscoveryPager.computeActiveHydratedIndices(
            totalShelves = total,
            firstVisibleShelfIndex = 88,
            lastVisibleShelfIndex = 93
        )
        assertEquals(ContinuousDiscoveryPager.MAX_ACTIVE_HYDRATED_SHELVES, deepWindow.size)
        assertTrue((0..3).all { it in deepWindow })
        assertTrue((88..93).all { it in deepWindow })
        assertFalse("Old mid-feed shelf 25 should dehydrate to protect RAM", deepWindow.contains(25))
    }

    @Test
    fun `organic artist and seed extractors skip already known artists and duplicate tracks`() {
        val fetched = listOf(
            Song(id = "s1", title = "Song A", artist = "Artist 1, Fresh Singer", durationSeconds = 190),
            Song(id = "s2", title = "Song A (Official Audio)", artist = "Artist 1, Fresh Singer", durationSeconds = 190),
            Song(id = "s3", title = "Song B", artist = "Another Composer", durationSeconds = 210)
        )
        val novelArtists = ContinuousDiscoveryPager.extractNovelArtistsFromTracks(
            tracks = fetched,
            alreadySeededArtistKeys = setOf(ArtistIdentityNormalizer.canonicalKey("Artist 1"))
        )
        assertFalse(novelArtists.any { ArtistIdentityNormalizer.canonicalKey(it) == "artist_1" })
        assertTrue(novelArtists.contains("Fresh Singer"))
        assertTrue(novelArtists.contains("Another Composer"))

        val novelSeeds = ContinuousDiscoveryPager.extractNovelSeedSongsFromTracks(
            tracks = fetched,
            alreadyUsedSeedIds = setOf("s1"),
            alreadyUsedCanonicalTracks = setOf(ArtistIdentityNormalizer.canonicalTrackIdentity(fetched[0]))
        )
        assertEquals(1, novelSeeds.size)
        assertEquals("s3", novelSeeds.first().id)
    }

    @Test
    fun `language category tabs paginate deeply beyond legacy batch limits without repeating keys`() {
        val profile = sampleProfile()
        val seenKeys = LinkedHashSet<String>()
        for (batch in 0..14) {
            val specs = DynamicShelfPlanner.planBatch(
                profile = profile,
                selectedCategory = "Malayalam",
                batch = batch,
                currentYear = 2026,
                alreadyPlannedKeys = seenKeys
            )
            specs.forEach { spec ->
                assertTrue("Repeated Malayalam key: ${spec.cacheKey}", seenKeys.add(spec.cacheKey))
            }
        }
        assertTrue("Expected deep Malayalam shelves beyond batch 3 (got ${seenKeys.size})", seenKeys.size >= 16)
    }
}
