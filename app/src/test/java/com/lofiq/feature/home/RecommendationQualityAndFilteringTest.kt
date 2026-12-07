package com.lofiq.feature.home

import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.database.dao.MetadataCacheDao
import com.lofiq.core.database.entities.CachedMetadataEntity
import com.lofiq.core.model.Song
import com.lofiq.data.repository.HomeFeedCacheManager
import com.lofiq.feature.home.discovery.DynamicShelfPlanner
import com.lofiq.feature.home.discovery.MusicContentClassifier
import com.lofiq.feature.home.discovery.MusicLanguage
import com.lofiq.feature.home.discovery.RecommendationQualityGate
import com.lofiq.feature.home.discovery.TasteSignalInput
import com.lofiq.feature.home.discovery.UserTasteProfiler
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RecommendationQualityAndFilteringTest {

    private val testDispatcher = StandardTestDispatcher()
    private val dispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = testDispatcher
        override val io: CoroutineDispatcher = testDispatcher
        override val default: CoroutineDispatcher = testDispatcher
        override val unconfined: CoroutineDispatcher = testDispatcher
    }
    private val json = Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = true }

    @Test
    fun `MusicContentClassifier rejects rain, thunderstorm, white noise, ASMR, and podcasts`() {
        val nonMusicSamples = listOf(
            Song(id = "yt_rain_1", title = "Heavy Rain and Thunderstorm Sounds for Sleeping", artist = "Nature Sounds", durationSeconds = 3600),
            Song(id = "yt_rain_2", title = "Rain on Tin Roof Ambience", artist = "Rainy Mood", durationSeconds = 1800),
            Song(id = "yt_noise_1", title = "Brown Noise & White Noise Deep Sleep", artist = "Sleep Aid Audio", durationSeconds = 2400),
            Song(id = "yt_asmr_1", title = "ASMR Tapping & Whispering Tingles", artist = "ASMR Channel", durationSeconds = 950),
            Song(id = "yt_pod_1", title = "Malayalam Film Industry Full Interview Podcast", artist = "Talk Show", durationSeconds = 2100),
            Song(id = "yt_trailer_1", title = "Upcoming Movie Official Trailer", artist = "Studio Trailers", durationSeconds = 135),
            Song(id = "yt_nature_bare", title = "Rain", artist = "Calm Nature Ambience", durationSeconds = 1200)
        )

        nonMusicSamples.forEach { sample ->
            val result = MusicContentClassifier.classify(sample)
            assertFalse(
                "Expected non-music item '${sample.title}' to be rejected (reason=${result.reason})",
                result.isMusicTrack
            )
        }
    }

    @Test
    fun `MusicContentClassifier preserves legitimate songs containing rain, sleep, or silence`() {
        val validSongs = listOf(
            Song(id = "s_1", title = "Rain Over Me", artist = "Pitbull, Marc Anthony", album = "Planet Pit", durationSeconds = 231, providerId = "jiosaavn"),
            Song(id = "s_2", title = "Mazha Paattu", artist = "Sushin Shyam", album = "Mollywood Classics", durationSeconds = 248, providerId = "jiosaavn", language = "Malayalam"),
            Song(id = "s_3", title = "Silence", artist = "Marshmello, Khalid", album = "Silence - Single", durationSeconds = 181, providerId = "youtube"),
            Song(id = "s_4", title = "Sleeping In", artist = "The Postal Service", album = "Give Up", durationSeconds = 260, providerId = "youtube"),
            Song(id = "s_5", title = "Rainy Day", artist = "Jakes Bejoy", album = "Malayalam OST", durationSeconds = 212, providerId = "jiosaavn", language = "Malayalam")
        )

        validSongs.forEach { song ->
            val result = MusicContentClassifier.classify(song)
            assertTrue(
                "Expected legitimate song '${song.title}' to pass (reason=${result.reason}, score=${result.confidence})",
                result.isMusicTrack
            )
        }
    }

    @Test
    fun `explicit Malayalam preferences and Romanized titles suppress unrelated Telugu flood`() {
        val profile = UserTasteProfiler.buildProfile(
            TasteSignalInput(
                explicitPreferredLanguages = listOf(MusicLanguage.MALAYALAM),
                explicitPreferredArtists = listOf("Jakes Bejoy", "Sid Sriram")
            )
        )

        assertFalse(profile.isColdStart)
        assertEquals(MusicLanguage.MALAYALAM, profile.languageProfile.dominantLanguage)

        val candidates = listOf(
            Song(id = "m1", title = "Parayuvaan", artist = "Sid Sriram, Neha Nair", album = "Ishq Malayalam", durationSeconds = 250, providerId = "jiosaavn", language = "Malayalam"),
            Song(id = "m2", title = "Mazha Kondulla", artist = "Jakes Bejoy", album = "Kaduva", durationSeconds = 230, providerId = "jiosaavn", language = "Malayalam"),
            Song(id = "t1", title = "Butta Bomma", artist = "Armaan Malik", album = "Ala Vaikunthapurramuloo", durationSeconds = 200, providerId = "jiosaavn", language = "Telugu"),
            Song(id = "t2", title = "Pushpa Telugu Hit", artist = "DSP", album = "Pushpa Telugu", durationSeconds = 210, providerId = "jiosaavn", language = "Telugu"),
            Song(id = "rain_bad", title = "Thunderstorm Rain Sounds for Sleep", artist = "Sleep Nature", durationSeconds = 1800)
        )

        val curated = RecommendationQualityGate.curateCandidates(
            candidates = candidates,
            profile = profile,
            targetLanguage = MusicLanguage.MALAYALAM,
            limit = 10
        )

        assertTrue(curated.any { it.id == "m1" })
        assertTrue(curated.any { it.id == "m2" })
        assertFalse(curated.any { it.id == "t1" || it.id == "t2" || it.id == "rain_bad" })

        // Unrelated Telugu-heavy shelf is rejected cleanly by Shelf Quality Gate
        val teluguShelfDecision = RecommendationQualityGate.evaluateShelf(
            title = "Telugu Favorites",
            songs = (1..7).map { i ->
                Song(id = "tel_$i", title = "Telugu Track $i", artist = "Thaman S", album = "Tollywood", durationSeconds = 200, providerId = "jiosaavn", language = "Telugu")
            },
            profile = profile,
            expectedLanguage = MusicLanguage.TELUGU
        )
        assertFalse(teluguShelfDecision.accepted)
    }

    @Test
    fun `shelf quality gate rejects duplicate high-overlap and awkward artificial shelves`() {
        val profile = UserTasteProfiler.buildProfile(
            TasteSignalInput(explicitPreferredLanguages = listOf(MusicLanguage.MALAYALAM))
        )
        val firstSongs = (1..8).map { i ->
            Song(id = "s_$i", title = "Song $i", artist = "Sushin Shyam", durationSeconds = 210, providerId = "jiosaavn", language = "Malayalam")
        }
        val duplicateSongs = firstSongs.take(6) + listOf(
            Song(id = "s_9", title = "Song 9", artist = "Jakes Bejoy", durationSeconds = 200, providerId = "jiosaavn", language = "Malayalam")
        )

        val firstDecision = RecommendationQualityGate.evaluateShelf(
            title = "Your Malayalam Mix",
            songs = firstSongs,
            profile = profile,
            expectedLanguage = MusicLanguage.MALAYALAM
        )
        assertTrue(firstDecision.accepted)

        val acceptedFingerprints = listOf(
            firstDecision.validatedSongs.map { "${it.title.lowercase()}_${it.artist.lowercase().replace(" ", "_")}" }.toSet()
        )
        val dupDecision = RecommendationQualityGate.evaluateShelf(
            title = "Another Malayalam Mix",
            songs = duplicateSongs,
            profile = profile,
            expectedLanguage = MusicLanguage.MALAYALAM,
            acceptedShelfTrackSets = acceptedFingerprints
        )
        assertFalse("High-overlap duplicate shelf must be rejected", dupDecision.accepted)

        val awkwardDecision = RecommendationQualityGate.evaluateShelf(
            title = "Unknown Artist Best Radio",
            songs = firstSongs,
            profile = profile
        )
        assertFalse("Artificial awkward shelf title must be rejected", awkwardDecision.accepted)
    }

    @Test
    fun `HomeFeedCacheManager scrubs legacy low-quality rainy ambience shelves on load`() = runTest(testDispatcher) {
        val dao = mockk<MetadataCacheDao>(relaxed = true)
        val manager = HomeFeedCacheManager(dao, json, dispatchers)

        val badLegacyShelf = CachedMetadataEntity(
            key = "home_feed_shelf_v2_dyn_angle_rainy_coffeehouse_malayalam",
            jsonContent = json.encodeToString(
                listOf(Song(id = "bad_rain", title = "Heavy Rain Thunderstorm", artist = "Nature Sounds", durationSeconds = 3000))
            ),
            cachedAt = System.currentTimeMillis()
        )
        val mixedCacheShelf = CachedMetadataEntity(
            key = "home_feed_shelf_v2_dyn_mix_malayalam",
            jsonContent = json.encodeToString(
                listOf(
                    Song(id = "bad_asmr", title = "ASMR Sleep Rain Sounds", artist = "Sleep", durationSeconds = 2000),
                    Song(id = "g1", title = "Kudukku", artist = "Shaan Rahman", durationSeconds = 200, providerId = "jiosaavn", language = "Malayalam"),
                    Song(id = "g2", title = "Illuminati", artist = "Sushin Shyam", durationSeconds = 210, providerId = "jiosaavn", language = "Malayalam"),
                    Song(id = "g3", title = "Jeevamshamayi", artist = "Haricharan", durationSeconds = 240, providerId = "jiosaavn", language = "Malayalam"),
                    Song(id = "g4", title = "Uyire", artist = "Sid Sriram", durationSeconds = 220, providerId = "jiosaavn", language = "Tamil")
                )
            ),
            cachedAt = System.currentTimeMillis()
        )

        coEvery { dao.getByPrefix(any()) } returns listOf(badLegacyShelf, mixedCacheShelf)
        coEvery { dao.get("home_feed_artists_v2") } returns null

        val (loaded, _) = manager.loadFromDisk()
        assertFalse(loaded.containsKey("dyn_angle_rainy_coffeehouse_malayalam"))
        assertTrue(loaded.containsKey("dyn_mix_malayalam"))
        assertFalse(loaded["dyn_mix_malayalam"]!!.any { it.id == "bad_asmr" })
        coVerify { dao.delete("home_feed_shelf_v2_dyn_angle_rainy_coffeehouse_malayalam") }
    }

    @Test
    fun `DynamicShelfPlanner generates natural titles restricted to user relevant languages`() {
        val profile = UserTasteProfiler.buildProfile(
            TasteSignalInput(
                explicitPreferredLanguages = listOf(MusicLanguage.MALAYALAM),
                explicitPreferredArtists = listOf("Jakes Bejoy")
            )
        )
        val batch0 = DynamicShelfPlanner.planBatch(
            profile = profile,
            selectedCategory = "All",
            batch = 0,
            currentYear = 2026,
            alreadyPlannedKeys = emptySet()
        )
        assertTrue(batch0.any { it.title.contains("Jakes Bejoy") })
        assertTrue(batch0.any { it.title == "Your Malayalam Mix" })
        assertFalse("Must not force unrelated Telugu shelves for Malayalam-only user", batch0.any { it.language == MusicLanguage.TELUGU })
    }
}
