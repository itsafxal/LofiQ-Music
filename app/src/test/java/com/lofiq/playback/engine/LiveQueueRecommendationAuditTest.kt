package com.lofiq.playback.engine

import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.model.QueueSourceType
import com.lofiq.core.model.Song
import com.lofiq.data.jiosaavn.JioSaavnClient
import com.lofiq.feature.home.discovery.ArtistIdentityNormalizer
import com.lofiq.feature.home.discovery.MusicContentClassifier
import com.lofiq.feature.home.discovery.MusicLanguage
import com.lofiq.resolver.providers.youtube.YouTubeMetadataProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * Opt-in live provider integration audit for FIX 15 QueueRecommendationEngine across real seeds:
 * Malayalam romantic, Malayalam movie hit (Khalifa cluster test), Tamil melody, Hindi romantic,
 * and Artist Radio.
 *
 * Execute via: `-DrunLiveDiscoveryAudit=true --tests com.lofiq.playback.engine.LiveQueueRecommendationAuditTest`
 */
class LiveQueueRecommendationAuditTest {

    @Test
    fun `audit real YouTube radio and JioSaavn queue recommendations across 5 realistic seeds`() = runBlocking {
        assumeTrue(
            "Skipped unless RUN_LIVE_DISCOVERY_AUDIT=true or -DrunLiveDiscoveryAudit=true is set",
            System.getenv("RUN_LIVE_DISCOVERY_AUDIT") == "true" ||
                System.getProperty("runLiveDiscoveryAudit") == "true"
        )

        val json = Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = true }
        val http = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
        val dispatchers = object : DispatcherProvider {
            override val main: CoroutineDispatcher = Dispatchers.Unconfined
            override val io: CoroutineDispatcher = Dispatchers.IO
            override val default: CoroutineDispatcher = Dispatchers.Default
            override val unconfined: CoroutineDispatcher = Dispatchers.Unconfined
        }

        val ytProvider = YouTubeMetadataProvider(http, json, dispatchers)
        val jioSaavnClient = JioSaavnClient(http, json, dispatchers)
        val queueEngine = QueueRecommendationEngine(ytProvider, jioSaavnClient, preferences = null)

        data class AuditScenario(
            val label: String,
            val seed: Song,
            val sourceType: QueueSourceType,
            val expectedLanguage: MusicLanguage,
            val seedArtistName: String? = null
        )

        val scenarios = listOf(
            AuditScenario(
                label = "Malayalam Romantic",
                seed = Song(
                    id = "ml_rom",
                    title = "Parayuvaan",
                    artist = "Sid Sriram, Neha Nair",
                    album = "Ishq",
                    language = "Malayalam",
                    providerId = "jiosaavn"
                ),
                sourceType = QueueSourceType.SEARCH_RESULT,
                expectedLanguage = MusicLanguage.MALAYALAM
            ),
            AuditScenario(
                label = "Malayalam Movie Hit (Khalifa)",
                seed = Song(
                    id = "ml_khalifa",
                    title = "Khalifa",
                    artist = "Jakes Bejoy",
                    album = "Khalifa",
                    language = "Malayalam",
                    providerId = "jiosaavn"
                ),
                sourceType = QueueSourceType.SEARCH_RESULT,
                expectedLanguage = MusicLanguage.MALAYALAM
            ),
            AuditScenario(
                label = "Tamil Melody",
                seed = Song(
                    id = "ta_mel",
                    title = "Munbe Vaa",
                    artist = "Shreya Ghoshal, Naresh Iyer",
                    album = "Sillunu Oru Kaadhal",
                    language = "Tamil",
                    providerId = "jiosaavn"
                ),
                sourceType = QueueSourceType.SEARCH_RESULT,
                expectedLanguage = MusicLanguage.TAMIL
            ),
            AuditScenario(
                label = "Hindi Romantic",
                seed = Song(
                    id = "hi_rom",
                    title = "Tum Hi Ho",
                    artist = "Arijit Singh",
                    album = "Aashiqui 2",
                    language = "Hindi",
                    providerId = "jiosaavn"
                ),
                sourceType = QueueSourceType.SINGLE_SONG,
                expectedLanguage = MusicLanguage.HINDI
            ),
            AuditScenario(
                label = "Artist Radio (Sid Sriram)",
                seed = Song(
                    id = "ar_sid",
                    title = "Uyire",
                    artist = "Sid Sriram",
                    album = "Gauthamante Radham",
                    language = "Malayalam",
                    providerId = "jiosaavn"
                ),
                sourceType = QueueSourceType.ARTIST_RADIO,
                expectedLanguage = MusicLanguage.MALAYALAM,
                seedArtistName = "Sid Sriram"
            )
        )

        println("=== LIVE QUEUE RECOMMENDATION AUDIT REPORT ===")
        for (scenario in scenarios) {
            val result = queueEngine.fetchNextRecommendedTracks(
                seedSong = scenario.seed,
                sourceType = scenario.sourceType,
                seedArtistName = scenario.seedArtistName,
                existingUpcomingSongs = emptyList(),
                recentlyPlayedSongs = listOf(scenario.seed),
                excludedCanonicalKeys = emptySet(),
                dislikedSongIds = emptySet(),
                limit = 10
            )
            val tracks = result.selectedForQueue
            assertEquals(scenario.expectedLanguage, result.anchorLanguage)
            assertTrue("Expected non-empty recommendations for ${scenario.label}", tracks.size >= 4)

            val nonMusicViolations = tracks.filterNot { MusicContentClassifier.classify(it).isMusicTrack }
            assertTrue("Non-music items leaked into ${scenario.label}: $nonMusicViolations", nonMusicViolations.isEmpty())

            val canonicalSet = tracks.map { ArtistIdentityNormalizer.canonicalTrackIdentity(it) }
            assertEquals("Duplicate songs leaked into ${scenario.label}", canonicalSet.distinct().size, canonicalSet.size)

            val sameAlbumCounts = tracks.map { QueueRecommendationPlanner.canonicalAlbumKey(it) }
                .filter { it.isNotBlank() }
                .groupingBy { it }
                .eachCount()
            assertTrue(
                "Album flood detected in ${scenario.label}: $sameAlbumCounts",
                sameAlbumCounts.values.all { it <= 2 }
            )

            println(
                "[${scenario.label}] anchorLang=${result.anchorLanguage}, mood=${result.anchorMood}, count=${tracks.size} -> " +
                    tracks.take(5).joinToString(" | ") { "${it.title} - ${it.artist} [${it.album}]" }
            )
        }
    }

    @Test
    fun `audit FIX 18 multi-refill 30-plus track queue accuracy across Malayalam Rap Film Romantic Artist and Tamil Hindi Telugu`() = runBlocking {
        assumeTrue(
            "Skipped unless RUN_LIVE_DISCOVERY_AUDIT=true or -DrunLiveDiscoveryAudit=true is set",
            System.getenv("RUN_LIVE_DISCOVERY_AUDIT") == "true" ||
                System.getProperty("runLiveDiscoveryAudit") == "true"
        )

        val json = Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = true }
        val http = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
        val dispatchers = object : DispatcherProvider {
            override val main: CoroutineDispatcher = Dispatchers.Unconfined
            override val io: CoroutineDispatcher = Dispatchers.IO
            override val default: CoroutineDispatcher = Dispatchers.Default
            override val unconfined: CoroutineDispatcher = Dispatchers.Unconfined
        }

        val ytProvider = YouTubeMetadataProvider(http, json, dispatchers)
        val jioSaavnClient = JioSaavnClient(http, json, dispatchers)
        val queueEngine = QueueRecommendationEngine(ytProvider, jioSaavnClient, preferences = null)

        data class MultiRefillScenario(
            val label: String,
            val seed: Song,
            val sourceType: QueueSourceType,
            val expectedLanguage: MusicLanguage,
            val seedArtistName: String? = null,
            val refills: Int = 3
        )

        val scenarios = listOf(
            MultiRefillScenario(
                label = "Malayalam Romantic (Untagged YT-style Seed)",
                seed = Song(
                    id = "ml_parayuvaan_yt",
                    title = "Parayuvaan",
                    artist = "Sid Sriram, Neha Nair",
                    album = "Ishq",
                    language = "",
                    durationSeconds = 266L,
                    providerId = "youtube"
                ),
                sourceType = QueueSourceType.SINGLE_SONG,
                expectedLanguage = MusicLanguage.MALAYALAM
            ),
            MultiRefillScenario(
                label = "Malayalam Film / Energetic",
                seed = Song(
                    id = "ml_illuminati",
                    title = "Illuminati",
                    artist = "Dabzee, Sushin Shyam",
                    album = "Aavesham",
                    language = "Malayalam",
                    providerId = "jiosaavn"
                ),
                sourceType = QueueSourceType.SINGLE_SONG,
                expectedLanguage = MusicLanguage.MALAYALAM
            ),
            MultiRefillScenario(
                label = "Malayalam Rap / Hip-Hop",
                seed = Song(
                    id = "ml_rap_fejo",
                    title = "Aparaatha",
                    artist = "Fejo",
                    album = "Aparaatha",
                    language = "Malayalam",
                    providerId = "jiosaavn"
                ),
                sourceType = QueueSourceType.SINGLE_SONG,
                expectedLanguage = MusicLanguage.MALAYALAM
            ),
            MultiRefillScenario(
                label = "Malayalam Artist Radio (Sushin Shyam)",
                seed = Song(
                    id = "ar_sushin",
                    title = "Kuthanthram",
                    artist = "Sushin Shyam, Vedan",
                    album = "Manjummel Boys",
                    language = "Malayalam",
                    providerId = "jiosaavn"
                ),
                sourceType = QueueSourceType.ARTIST_RADIO,
                expectedLanguage = MusicLanguage.MALAYALAM,
                seedArtistName = "Sushin Shyam"
            ),
            MultiRefillScenario(
                label = "Tamil Melody",
                seed = Song(
                    id = "ta_munbe",
                    title = "Munbe Vaa",
                    artist = "Shreya Ghoshal, Naresh Iyer",
                    album = "Sillunu Oru Kaadhal",
                    language = "Tamil",
                    providerId = "jiosaavn"
                ),
                sourceType = QueueSourceType.SINGLE_SONG,
                expectedLanguage = MusicLanguage.TAMIL
            ),
            MultiRefillScenario(
                label = "Hindi Romantic",
                seed = Song(
                    id = "hi_tumhi",
                    title = "Tum Hi Ho",
                    artist = "Arijit Singh",
                    album = "Aashiqui 2",
                    language = "Hindi",
                    durationSeconds = 262L,
                    providerId = "jiosaavn"
                ),
                sourceType = QueueSourceType.SINGLE_SONG,
                expectedLanguage = MusicLanguage.HINDI
            ),
            MultiRefillScenario(
                label = "Telugu Melody",
                seed = Song(
                    id = "te_samajavaragamana",
                    title = "Samajavaragamana",
                    artist = "Sid Sriram",
                    album = "Ala Vaikunthapurramuloo",
                    language = "Telugu",
                    providerId = "jiosaavn"
                ),
                sourceType = QueueSourceType.SINGLE_SONG,
                expectedLanguage = MusicLanguage.TELUGU
            )
        )

        println("=== FIX 18 LIVE MULTI-REFILL QUEUE AUDIT (TARGET: 30+ UNIQUE VALID TRACKS PER SCENARIO WHERE AVAILABLE) ===")
        for (scenario in scenarios) {
            QueueAdmissionGate.clearDiagnostics()
            queueEngine.clearSessionContinuationCache()
            val accumulated = mutableListOf<Song>()
            val excludedKeys = LinkedHashSet<String>()
            QueueRecommendationPlanner.equivalentTrackKeys(scenario.seed).forEach { excludedKeys.add(it) }

            var lockedLang: MusicLanguage? = QueueAdmissionGate.extractSongLanguageEvidence(scenario.seed).language
            var lockedMood: QueueMood? = QueueRecommendationPlanner.detectMood(scenario.seed).takeIf { it != QueueMood.NEUTRAL }

            for (iter in 0 until scenario.refills) {
                val execCtx = QueueSessionExecutionContext(
                    lockedLanguage = lockedLang,
                    lockedMood = lockedMood,
                    refillIteration = iter
                )
                val result = withContext(execCtx) {
                    queueEngine.fetchNextRecommendedTracks(
                        seedSong = scenario.seed,
                        sourceType = scenario.sourceType,
                        seedArtistName = scenario.seedArtistName,
                        existingUpcomingSongs = accumulated.takeLast(12),
                        recentlyPlayedSongs = listOf(scenario.seed) + accumulated.dropLast(12),
                        excludedCanonicalKeys = excludedKeys,
                        dislikedSongIds = emptySet(),
                        limit = 14
                    )
                }
                if (lockedLang == null) lockedLang = result.anchorLanguage
                if (lockedMood == null && result.anchorMood != QueueMood.NEUTRAL) lockedMood = result.anchorMood
                assertEquals("Anchor language mismatch in ${scenario.label}", scenario.expectedLanguage, result.anchorLanguage)

                result.selectedForQueue.forEach { track ->
                    val ev = QueueAdmissionGate.extractSongLanguageEvidence(track)
                    assertEquals("Cross-language or unconfirmed track leaked in ${scenario.label}: '${track.title}' lang='${track.language}'", scenario.expectedLanguage, ev.language)
                    assertTrue("Non-vocal or BGM/instrumental leaked in ${scenario.label}: '${track.title}'", MusicContentClassifier.classify(track).isMusicTrack)
                    accumulated.add(track)
                    QueueRecommendationPlanner.equivalentTrackKeys(track).forEach { excludedKeys.add(it) }
                }
            }

            val canonicalIds = accumulated.map { ArtistIdentityNormalizer.canonicalTrackIdentity(it) }
            assertEquals("Duplicate canonical track detected in ${scenario.label}", canonicalIds.distinct().size, canonicalIds.size)
            assertTrue("Expected multi-refill depth >= 15 tracks for ${scenario.label}, got ${accumulated.size}", accumulated.size >= 15)

            val rejCounts = QueueAdmissionGate.getRecentDiagnosticEntries()
                .filterNot { it.code == QueueAdmissionCode.ACCEPT_CONTEXT_COMPATIBLE }
                .groupingBy { it.code }
                .eachCount()

            println(
                "[FIX18_AUDIT][${scenario.label}] lang=$lockedLang totalTracks=${accumulated.size} rejections=$rejCounts " +
                    "sample=${accumulated.take(6).joinToString(" | ") { "${it.title} (${it.language})" }}"
            )
        }
    }
}
