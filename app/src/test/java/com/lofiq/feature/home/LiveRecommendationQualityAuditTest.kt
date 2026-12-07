package com.lofiq.feature.home

import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.database.dao.MetadataCacheDao
import com.lofiq.core.database.dao.SongDao
import com.lofiq.core.model.Song
import com.lofiq.data.artist.ArtistImageProvider
import com.lofiq.data.jiosaavn.JioSaavnClient
import com.lofiq.data.repository.MusicRepository
import com.lofiq.feature.home.discovery.ArtistIdentityNormalizer
import com.lofiq.feature.home.discovery.DynamicShelfPlanner
import com.lofiq.feature.home.discovery.MusicContentClassifier
import com.lofiq.feature.home.discovery.MusicLanguage
import com.lofiq.feature.home.discovery.RecommendationQualityGate
import com.lofiq.feature.home.discovery.TasteSignalInput
import com.lofiq.feature.home.discovery.UserTasteProfiler
import com.lofiq.resolver.providers.youtube.YouTubeMetadataProvider
import io.mockk.mockk
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * Opt-in live provider quality audit inspecting real JioSaavn, InnerTube & ArtistImageProvider
 * outputs against a realistic test preference fixture (Malayalam + Tamil/Hindi + Jakes Bejoy/Sid Sriram).
 *
 * Execute via: `-DrunLiveDiscoveryAudit=true --tests com.lofiq.feature.home.LiveRecommendationQualityAuditTest`
 */
class LiveRecommendationQualityAuditTest {

    @Test
    fun `audit real provider recommendations across 30+ planned queries and 200+ candidates`() = runBlocking {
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
        val songDao = mockk<SongDao>(relaxed = true)
        val musicRepo = MusicRepository(ytProvider, jioSaavnClient, songDao, dispatchers)
        val metadataDao = mockk<MetadataCacheDao>(relaxed = true)
        val artistImageProvider = ArtistImageProvider(http, json, dispatchers, metadataDao)

        // Realistic fixture ONLY for quality audit (never hardcoded in production)
        val profile = UserTasteProfiler.buildProfile(
            TasteSignalInput(
                explicitPreferredLanguages = listOf(MusicLanguage.MALAYALAM, MusicLanguage.TAMIL, MusicLanguage.HINDI),
                explicitPreferredArtists = listOf("Jakes Bejoy", "Sid Sriram"),
                history = listOf(
                    Song(id = "parayuvaan", title = "Parayuvaan", artist = "Sid Sriram, Neha Nair", album = "Ishq Malayalam", durationSeconds = 250, providerId = "jiosaavn", language = "Malayalam")
                )
            )
        )

        val plannedKeys = LinkedHashSet<String>()
        val acceptedShelves = mutableListOf<Pair<String, List<Song>>>()
        val acceptedFingerprints = mutableListOf<Set<String>>()
        val rejectedNonMusic = mutableListOf<String>()
        val rejectedOffLanguage = mutableListOf<String>()
        val rejectedShelves = mutableListOf<String>()
        var totalCandidatesInspected = 0

        for (auditCategory in listOf("All", "Malayalam", "Tamil")) {
            for (batch in 0..10) {
                val specs = DynamicShelfPlanner.planBatch(
                    profile = profile,
                    selectedCategory = auditCategory,
                    batch = batch,
                    currentYear = 2026,
                    alreadyPlannedKeys = plannedKeys
                )
                if (specs.isEmpty()) break
                for (spec in specs) {
                    plannedKeys.add(spec.cacheKey)
                    val fetched = musicRepo.searchSongs(spec.query, limit = spec.limit * 2)
                    totalCandidatesInspected += fetched.size

                    fetched.forEach { song ->
                        val cls = MusicContentClassifier.classify(song)
                        if (!cls.isMusicTrack) {
                            rejectedNonMusic += "${song.title} (${song.artist}) [${cls.reason}]"
                        }
                    }

                    val curated = RecommendationQualityGate.curateCandidates(
                        candidates = fetched,
                        profile = profile,
                        targetLanguage = spec.language,
                        moodTag = spec.title,
                        limit = spec.limit
                    )
                    fetched.filter { MusicContentClassifier.classify(it).isMusicTrack && curated.none { c -> c.id == it.id } }
                        .forEach { rejected ->
                            rejectedOffLanguage += "${rejected.title} [${rejected.language.ifBlank { "untagged" }}]"
                        }

                    val gate = RecommendationQualityGate.evaluateShelf(
                        title = spec.title,
                        songs = curated,
                        profile = profile,
                        expectedLanguage = spec.language,
                        isPersonalPriorityShelf = false,
                        acceptedShelfTrackSets = acceptedFingerprints
                    )
                    if (gate.accepted) {
                        acceptedShelves += "$auditCategory:${spec.title}" to gate.validatedSongs
                        acceptedFingerprints += gate.validatedSongs.map { ArtistIdentityNormalizer.canonicalTrackIdentity(it) }.toSet()
                    } else {
                        rejectedShelves += "$auditCategory:${spec.title} [${gate.rejectionReason}]"
                    }
                }
            }
        }

        // Also inspect mood / monsoon queries specifically to verify real-provider rain-ambience rejection
        val monsoonRaw = musicRepo.searchSongs("Malayalam monsoon romantic film songs official audio", limit = 20)
        totalCandidatesInspected += monsoonRaw.size
        val monsoonCurated = RecommendationQualityGate.curateCandidates(
            candidates = monsoonRaw,
            profile = profile,
            targetLanguage = MusicLanguage.MALAYALAM,
            moodTag = "Relaxing Music",
            limit = 16
        )
        monsoonRaw.filterNot { MusicContentClassifier.classify(it).isMusicTrack }.forEach {
            rejectedNonMusic += "${it.title} (${it.artist}) [monsoon_check]"
        }
        if (monsoonCurated.size >= 4) {
            acceptedShelves += "Monsoon Acoustic Audit" to monsoonCurated
        }

        // Artist portrait audit
        val artistChecks = listOf("Jakes Bejoy", "Sid Sriram", "Sushin Shyam", "Anirudh Ravichander")
            .map { name -> artistImageProvider.resolveArtistProfile(name) }

        println("=== LIVE QUALITY AUDIT REPORT ===")
        println("Planned Queries: ${plannedKeys.size}")
        println("Total Candidates Inspected: $totalCandidatesInspected")
        println("Accepted Shelves (${acceptedShelves.size}): ${acceptedShelves.joinToString(" | ") { "${it.first}(${it.second.size})" }}")
        println("Rejected Shelves (${rejectedShelves.size}): ${rejectedShelves.joinToString(" | ")}")
        println("Rejected Non-Music Candidates (${rejectedNonMusic.size}): ${rejectedNonMusic.take(8).joinToString(" ; ")}")
        println("Rejected Unrelated/Filtered Candidates (${rejectedOffLanguage.size}): ${rejectedOffLanguage.take(8).joinToString(" ; ")}")
        println("Sample Accepted Songs: ${acceptedShelves.take(4).flatMap { it.second.take(3) }.joinToString(" ; ") { "${it.title} - ${it.artist}" }}")
        println("Artist Portraits: ${artistChecks.joinToString(" ; ") { "${it.displayName}->${it.portraitUrl.take(60)}(src=${it.source})" }}")

        assertTrue("Expected >= 200 inspected live candidates (got $totalCandidatesInspected)", totalCandidatesInspected >= 200)
        assertTrue("Expected accepted quality shelves > 0", acceptedShelves.isNotEmpty())
    }
}
