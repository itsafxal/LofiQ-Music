package com.lofiq.feature.home

import com.lofiq.core.model.Song
import com.lofiq.feature.home.discovery.DiscoveryShelfType
import com.lofiq.feature.home.discovery.DynamicShelfPlanner
import com.lofiq.feature.home.discovery.LanguageAffinityProfile
import com.lofiq.feature.home.discovery.MusicLanguage
import com.lofiq.feature.home.discovery.PersonalizedTasteProfile
import com.lofiq.feature.home.discovery.RankedArtistAffinity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DynamicShelfPlannerTest {

    private fun richProfile(): PersonalizedTasteProfile {
        val seed = Song(id = "yt_abc123", title = "Aavesham Theme", artist = "Sushin Shyam", durationSeconds = 190)
        return PersonalizedTasteProfile(
            topArtists = listOf(
                RankedArtistAffinity("sushin shyam", "Sushin Shyam", score = 18.0, sampleSongs = listOf(seed), primaryLanguage = MusicLanguage.MALAYALAM),
                RankedArtistAffinity("anirudh ravichander", "Anirudh Ravichander", score = 14.0, primaryLanguage = MusicLanguage.TAMIL),
                RankedArtistAffinity("arijit singh", "Arijit Singh", score = 9.0, primaryLanguage = MusicLanguage.HINDI)
            ),
            languageProfile = LanguageAffinityProfile(
                scores = mapOf(
                    MusicLanguage.MALAYALAM to 25.0,
                    MusicLanguage.TAMIL to 14.0,
                    MusicLanguage.HINDI to 8.0
                )
            ),
            preferredMoods = listOf("Romantic & Acoustic", "Late Night Chill"),
            recentSeedSongs = listOf(seed),
            isColdStart = false
        )
    }

    @Test
    fun `categories adapt dynamically to user top artist and dominant languages`() {
        val categories = DynamicShelfPlanner.computeCategories(richProfile())

        assertEquals("All", categories.first())
        assertTrue(categories.contains("Made For You"))
        assertTrue(categories.contains("Sushin Shyam"))
        assertTrue(categories.contains("Malayalam"))
        assertTrue(categories.contains("Tamil"))
        assertTrue(categories.contains("Hindi"))
    }

    @Test
    fun `pagination extends cleanly beyond batch 3 without repeating cache keys`() {
        val profile = richProfile()
        val plannedKeys = linkedSetOf<String>()

        for (batch in 0..8) {
            val specs = DynamicShelfPlanner.planBatch(
                profile = profile,
                selectedCategory = "All",
                batch = batch,
                currentYear = 2026,
                alreadyPlannedKeys = plannedKeys,
                sessionSeed = 0
            )
            assertTrue("Expected non-empty discovery specs for batch $batch", specs.isNotEmpty())
            specs.forEach { spec ->
                assertTrue(
                    "Duplicate shelf cacheKey generated across pages: ${spec.cacheKey}",
                    plannedKeys.add(spec.cacheKey)
                )
            }
        }
        assertTrue(plannedKeys.size >= 16)
    }

    @Test
    fun `cold start plan covers multi-language trending and varied angles`() {
        val coldProfile = PersonalizedTasteProfile(isColdStart = true)
        val batch0 = DynamicShelfPlanner.planBatch(
            profile = coldProfile,
            selectedCategory = "All",
            batch = 0,
            currentYear = 2026,
            alreadyPlannedKeys = emptySet()
        )
        assertTrue(batch0.any { it.type == DiscoveryShelfType.TRENDING_PREFERRED })
        assertTrue(batch0.any { it.type == DiscoveryShelfType.LANGUAGE_NEW_RELEASES })
    }
}
