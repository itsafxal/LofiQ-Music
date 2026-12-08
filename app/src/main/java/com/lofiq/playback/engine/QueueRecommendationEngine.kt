package com.lofiq.playback.engine

import com.lofiq.core.common.LofiQLogger
import com.lofiq.core.datastore.LofiQPreferences
import com.lofiq.core.model.QueueSourceType
import com.lofiq.core.model.Song
import com.lofiq.data.jiosaavn.JioSaavnClient
import com.lofiq.feature.home.discovery.ArtistIdentityNormalizer
import com.lofiq.feature.home.discovery.MusicContentClassifier
import com.lofiq.resolver.core.TrackIdentityMatcher
import com.lofiq.resolver.providers.youtube.YouTubeMetadataProvider
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import com.lofiq.feature.home.discovery.MusicLanguage as DiscoveryLanguage

enum class QueueMood {
    ROMANTIC_MELODY,
    CHILL_ACOUSTIC,
    SAD_HEARTBREAK,
    HIGH_ENERGY_DANCE,
    TRIP_DRIVE,
    RAP_HIPHOP,
    DEVOTIONAL,
    NEUTRAL
}

data class QueueTrackAnalysis(
    val song: Song,
    val dominantLanguage: DiscoveryLanguage?,
    val languageConfidence: LanguageConfidence = LanguageConfidence.UNKNOWN,
    val languageScores: Map<DiscoveryLanguage, Double>,
    val mood: QueueMood,
    val primaryArtistKey: String,
    val allArtistKeys: Set<String>,
    val canonicalAlbumKey: String,
    val canonicalTrackKey: String
)

data class QueueRecommendationContext(
    val anchorLanguage: DiscoveryLanguage? = null,
    val anchorMood: QueueMood = QueueMood.NEUTRAL,
    val sourceType: QueueSourceType = QueueSourceType.SINGLE_SONG,
    val seedArtistKey: String? = null,
    val seedArtistDisplay: String? = null,
    val userPreferredLanguages: Set<DiscoveryLanguage> = emptySet(),
    val userFavoriteArtistKeys: Set<String> = emptySet(),
    val isSpecialContentSession: Boolean = false
)

data class QueueRecommendationResult(
    val selectedForQueue: List<Song>,
    val rankedPreviewPool: List<Song>,
    val anchorLanguage: DiscoveryLanguage?,
    val anchorMood: QueueMood
)

/**
 * Coroutine-scoped session lock execution hints passed from [PlaybackEngine] without breaking
 * existing 8-parameter mock contracts.
 */
data class QueueSessionExecutionContext(
    val lockedLanguage: DiscoveryLanguage? = null,
    val lockedMood: QueueMood? = null,
    val isSpecialContentSession: Boolean = false,
    val refillIteration: Int = 0,
    val favoriteSongs: List<Song> = emptyList()
) : AbstractCoroutineContextElement(QueueSessionExecutionContext) {
    companion object Key : CoroutineContext.Key<QueueSessionExecutionContext>
}

/**
 * Intelligent context-aware queue recommendation & ranking engine for LofiQ playback.
 *
 * Balances strict song-level session language & mood locking, vocal music validation via
 * [QueueAdmissionGate] & [MusicContentClassifier], InnerTube radio continuation + JioSaavn
 * catalog cross-verification & pagination, canonical deduplication across providers,
 * and diverse multi-refill sequencing.
 */
@Singleton
class QueueRecommendationEngine @Inject constructor(
    private val youTubeMetadataProvider: YouTubeMetadataProvider?,
    private val jioSaavnClient: JioSaavnClient?,
    private val preferences: LofiQPreferences?
) {
    /** Convenience constructor for unit tests without DI container. */
    constructor() : this(null, null, null)
    private val radioContinuationBySeed = ConcurrentHashMap<String, String>()
    private val resolvedVideoIdCache = ConcurrentHashMap<String, String>()
    private val catalogEnrichmentCache = ConcurrentHashMap<String, CatalogEnrichmentEntry>()

    private data class CatalogEnrichmentEntry(
        val language: String,
        val album: String
    )

    fun clearSessionContinuationCache() {
        radioContinuationBySeed.clear()
    }

    suspend fun fetchNextRecommendedTracks(
        seedSong: Song,
        sourceType: QueueSourceType,
        seedArtistName: String? = null,
        existingUpcomingSongs: List<Song>,
        recentlyPlayedSongs: List<Song>,
        excludedCanonicalKeys: Set<String>,
        dislikedSongIds: Set<String>,
        limit: Int = 12
    ): QueueRecommendationResult {
        val execCtx = currentCoroutineContext()[QueueSessionExecutionContext]
        val isSpecialContent = execCtx?.isSpecialContentSession == true ||
            (QueueAdmissionGate.isExplicitSpecialContentSeed(seedSong) &&
                sourceType !in setOf(
                    QueueSourceType.PLAYLIST,
                    QueueSourceType.ALBUM,
                    QueueSourceType.DOWNLOADS,
                    QueueSourceType.LOCAL_MUSIC
                ))

        // If user explicitly plays standalone BGM/instrumental, preserve playback cleanly without auto-injecting junk
        if (isSpecialContent) {
            return QueueRecommendationResult(
                selectedForQueue = emptyList(),
                rankedPreviewPool = emptyList(),
                anchorLanguage = execCtx?.lockedLanguage ?: QueueAdmissionGate.extractSongLanguageEvidence(seedSong).language,
                anchorMood = execCtx?.lockedMood ?: QueueRecommendationPlanner.detectMood(seedSong)
            )
        }

        val explicitLangs = runCatching {
            preferences?.preferredMusicLanguages?.first()
                ?.mapNotNull { DiscoveryLanguage.fromDisplayName(it) }
                ?: emptyList()
        }.getOrDefault(emptyList())

        val explicitArtists = runCatching {
            preferences?.preferredMusicArtists?.first() ?: emptyList()
        }.getOrDefault(emptyList())

        // Investigate uncertain seedSong metadata via JioSaavn catalog BEFORE locking session language
        val saavnClient = jioSaavnClient
        val enrichedSeedSong = if (execCtx?.lockedLanguage == null &&
            QueueAdmissionGate.extractSongLanguageEvidence(seedSong).confidence == LanguageConfidence.UNKNOWN &&
            saavnClient != null
        ) {
            enrichSongWithCatalogMetadata(seedSong, saavnClient)
        } else {
            seedSong
        }

        val recentContext = (recentlyPlayedSongs.takeLast(3) + existingUpcomingSongs.take(2)).distinctBy { it.id }
        val contextProfile = QueueRecommendationPlanner.buildContextProfile(
            seedSong = enrichedSeedSong,
            recentContextSongs = recentContext,
            sourceType = sourceType,
            seedArtistName = seedArtistName,
            explicitPreferredLanguages = explicitLangs,
            explicitFavoriteArtists = explicitArtists,
            lockedLanguageOverride = execCtx?.lockedLanguage,
            lockedMoodOverride = execCtx?.lockedMood,
            isSpecialContentSession = isSpecialContent
        )

        val candidates = mutableListOf<Song>()
        val refillIteration = execCtx?.refillIteration ?: 0

        // 1. Primary source: Genuine YouTube Music Radio (/next) with continuation token tracking & seed rotation
        val ytProvider = youTubeMetadataProvider
        if (ytProvider != null) {
            val radioSeeds = buildList {
                add(enrichedSeedSong)
                if (refillIteration > 0) {
                    val anchor = contextProfile.anchorLanguage
                    val validatedAlternates = (existingUpcomingSongs + recentlyPlayedSongs)
                        .distinctBy { it.id }
                        .filter { track ->
                            track.id != enrichedSeedSong.id &&
                                !QueueAdmissionGate.isExplicitSpecialContentSeed(track) &&
                                MusicContentClassifier.classify(track).isMusicTrack &&
                                (anchor == null || QueueAdmissionGate.extractSongLanguageEvidence(track).language == anchor)
                        }
                    if (validatedAlternates.isNotEmpty()) {
                        add(validatedAlternates[refillIteration % validatedAlternates.size])
                    }
                }
            }.distinctBy { it.id }

            for ((seedIdx, radioSeed) in radioSeeds.withIndex()) {
                val effectiveVideoId = resolveYouTubeVideoId(radioSeed, ytProvider)
                if (effectiveVideoId.isNullOrBlank()) continue

                val activeToken = radioContinuationBySeed[effectiveVideoId]
                val radioPage = runCatching {
                    ytProvider.fetchRadioPage(
                        videoId = effectiveVideoId,
                        continuationToken = activeToken,
                        limit = 25
                    )
                }.getOrNull()

                if (radioPage != null) {
                    if (!radioPage.continuationToken.isNullOrBlank() &&
                        radioPage.continuationToken != activeToken
                    ) {
                        radioContinuationBySeed[effectiveVideoId] = radioPage.continuationToken
                    } else if (activeToken != null && radioPage.songs.isEmpty() && seedIdx == 0) {
                        radioContinuationBySeed.remove(effectiveVideoId)
                        val freshPage = runCatching {
                            ytProvider.fetchRadioPage(videoId = effectiveVideoId, limit = 25)
                        }.getOrNull()
                        if (freshPage != null) {
                            candidates.addAll(freshPage.songs)
                            freshPage.continuationToken?.let { radioContinuationBySeed[effectiveVideoId] = it }
                        }
                    }
                    candidates.addAll(radioPage.songs)
                }
            }
        }

        // 2. Structured catalog search via JioSaavn (provides clean language & album metadata + deep pagination!)
        val baseQueries = QueueRecommendationPlanner.buildContextualQueries(
            seedSong = enrichedSeedSong,
            context = contextProfile
        )
        val queries = rotateQueries(baseQueries, refillIteration)
        val jioSaavnPage = ((refillIteration / 2) + 1).coerceAtMost(5)

        if (saavnClient != null) {
            for (query in queries.take(4)) {
                val saavnBatch = runCatching {
                    val results = if (jioSaavnPage == 1) {
                        saavnClient.searchSongs(query, limit = 18)
                    } else {
                        saavnClient.searchSongsPage(query, limit = 18, page = jioSaavnPage)
                    }
                    results.map { js ->
                        Song(
                            id = js.id,
                            title = js.title,
                            artist = js.artist,
                            album = js.album,
                            durationSeconds = js.durationSeconds,
                            artworkUrl = js.artworkUrl,
                            highResArtworkUrl = js.highResArtworkUrl,
                            providerId = "jiosaavn",
                            language = js.language
                        )
                    }
                }.getOrDefault(emptyList())
                candidates.addAll(saavnBatch)
            }
        }

        // 3. Optional favorite pool (strictly subjected to QueueAdmissionGate language/mood/vocal checks below)
        if (!execCtx?.favoriteSongs.isNullOrEmpty()) {
            candidates.addAll(execCtx!!.favoriteSongs.take(25))
        }

        // 4. YouTube contextual supplement only when candidate diversity/count is low
        val preFilteredConfirmedCount = candidates
            .distinctBy { ArtistIdentityNormalizer.canonicalTrackIdentity(it) }
            .count { cand ->
                MusicContentClassifier.classify(cand).isMusicTrack &&
                    QueueAdmissionGate.extractSongLanguageEvidence(cand).confidence != LanguageConfidence.UNKNOWN
            }

        if (preFilteredConfirmedCount < limit + 6 && ytProvider != null) {
            for (query in queries.take(3)) {
                if (candidates.size >= 65) break
                val batch = runCatching { ytProvider.searchSongs(query, limit = 12) }.getOrDefault(emptyList())
                candidates.addAll(batch)
            }
        }

        // 5. Bounded catalog cross-verification for untagged YouTube /next & search tracks
        val enrichedCandidates = if (saavnClient != null && contextProfile.anchorLanguage != null) {
            enrichUncertainCandidates(
                candidates = candidates,
                seedSong = enrichedSeedSong,
                saavnClient = saavnClient
            )
        } else {
            candidates
        }

        val rankedPool = QueueRecommendationPlanner.rankCandidates(
            candidates = enrichedCandidates,
            seedSong = enrichedSeedSong,
            context = contextProfile,
            existingUpcomingSongs = existingUpcomingSongs,
            recentlyPlayedSongs = recentlyPlayedSongs,
            excludedCanonicalKeys = excludedCanonicalKeys,
            dislikedSongIds = dislikedSongIds
        )

        val selected = QueueRecommendationPlanner.selectDiverseSequence(
            rankedCandidates = rankedPool,
            context = contextProfile,
            existingUpcomingSongs = existingUpcomingSongs,
            recentlyPlayedSongs = recentlyPlayedSongs,
            limit = limit
        )

        LofiQLogger.d(
            LofiQLogger.Category.PLAYBACK,
            "[QUEUE_ENGINE] seed='${enrichedSeedSong.title}' source=$sourceType refill=$refillIteration " +
                "lang=${contextProfile.anchorLanguage} mood=${contextProfile.anchorMood} " +
                "raw=${candidates.size} admitted=${rankedPool.size} selected=${selected.size}"
        )

        return QueueRecommendationResult(
            selectedForQueue = selected,
            rankedPreviewPool = rankedPool.take(15).map { it.analysis.song },
            anchorLanguage = contextProfile.anchorLanguage,
            anchorMood = contextProfile.anchorMood
        )
    }

    private fun rotateQueries(queries: List<String>, refillIteration: Int): List<String> {
        if (queries.size <= 1 || refillIteration <= 0) return queries
        val shift = refillIteration % queries.size
        return queries.drop(shift) + queries.take(shift)
    }

    private suspend fun enrichSongWithCatalogMetadata(
        song: Song,
        saavnClient: JioSaavnClient
    ): Song {
        catalogEnrichmentCache[song.id]?.let { cached ->
            return song.copy(
                language = song.language.ifBlank { cached.language },
                album = song.album.ifBlank { cached.album }
            )
        }
        val cleanTitle = TrackIdentityMatcher.normalize(song.title)
        val primaryArtist = ArtistIdentityNormalizer.extractArtists(song.artist).firstOrNull().orEmpty()
        val query = listOf(cleanTitle.ifBlank { song.title }, primaryArtist)
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .trim()
        if (query.isBlank()) return song

        val matches = runCatching { saavnClient.searchSongs(query, limit = 5) }.getOrDefault(emptyList())
        val bestMatch = matches
            .asSequence()
            .filter { it.language.isNotBlank() }
            .map { js ->
                val jsDomain = Song(
                    id = js.id,
                    title = js.title,
                    artist = js.artist,
                    album = js.album,
                    durationSeconds = js.durationSeconds,
                    providerId = "jiosaavn",
                    language = js.language
                )
                val eval = TrackIdentityMatcher.evaluate(
                    requestedTitle = song.title,
                    requestedArtist = song.artist,
                    requestedDurationSec = song.durationSeconds,
                    candidate = toCandidateTrack(jsDomain),
                    requestedLanguage = song.language,
                    requestedAlbum = song.album
                )
                jsDomain to eval
            }
            .filter { (_, eval) -> eval.isAccepted && eval.matchScore >= 0.60 && (eval.isArtistMatched || eval.titleScore >= 0.82) }
            .maxByOrNull { (_, eval) -> eval.matchScore }
            ?.first

        if (bestMatch != null) {
            catalogEnrichmentCache[song.id] = CatalogEnrichmentEntry(bestMatch.language, bestMatch.album)
            return song.copy(
                language = song.language.ifBlank { bestMatch.language },
                album = song.album.ifBlank { bestMatch.album }
            )
        }
        return song
    }

    private suspend fun enrichUncertainCandidates(
        candidates: List<Song>,
        seedSong: Song,
        saavnClient: JioSaavnClient
    ): List<Song> = coroutineScope {
        val semaphore = Semaphore(3)
        var networkLookupsRemaining = 20
        val jobs = candidates.map { cand ->
            val evidence = QueueAdmissionGate.extractSongLanguageEvidence(cand)
            val alreadyCached = catalogEnrichmentCache[cand.id]
            when {
                evidence.confidence != LanguageConfidence.UNKNOWN -> async { cand }
                alreadyCached != null -> async {
                    cand.copy(
                        language = cand.language.ifBlank { alreadyCached.language },
                        album = cand.album.ifBlank { alreadyCached.album }
                    )
                }
                cand.id == seedSong.id || !MusicContentClassifier.classify(cand).isMusicTrack -> async { cand }
                networkLookupsRemaining > 0 -> {
                    networkLookupsRemaining--
                    async {
                        semaphore.withPermit {
                            enrichSongWithCatalogMetadata(cand, saavnClient)
                        }
                    }
                }
                else -> async { cand }
            }
        }
        jobs.awaitAll()
    }

    private suspend fun resolveYouTubeVideoId(
        song: Song,
        provider: YouTubeMetadataProvider
    ): String? {
        val rawId = song.id.removePrefix("yt_").trim()
        if ((song.providerId == "youtube" || song.id.startsWith("yt_")) &&
            rawId.length == 11 &&
            YOUTUBE_VIDEO_ID_REGEX.matches(rawId)
        ) {
            return rawId
        }
        resolvedVideoIdCache[song.id]?.let { return it }

        val primaryArtist = ArtistIdentityNormalizer.extractArtists(song.artist).firstOrNull().orEmpty()
        val query = listOf(song.title, primaryArtist, song.language).filter { it.isNotBlank() }.joinToString(" ").trim()
        if (query.isBlank()) return null

        val seedIsSpecialVersion = TrackIdentityMatcher.userRequestsSpecialVersion(song.title)
        val searchHits = runCatching { provider.searchSongs(query, limit = 5) }.getOrDefault(emptyList())
        val verifiedHit = searchHits
            .asSequence()
            .filter { candidate ->
                MusicContentClassifier.classify(candidate).isMusicTrack &&
                    (seedIsSpecialVersion || !TrackIdentityMatcher.isKaraokeOrIncompatibleTrack(candidate.title, candidate.artist))
            }
            .map { candidate ->
                val eval = TrackIdentityMatcher.evaluate(
                    requestedTitle = song.title,
                    requestedArtist = song.artist,
                    requestedDurationSec = song.durationSeconds,
                    candidate = toCandidateTrack(candidate),
                    requestedLanguage = song.language,
                    requestedAlbum = song.album
                )
                candidate to eval
            }
            .filter { (_, eval) -> eval.isAccepted && eval.matchScore >= 0.60 && (eval.isArtistMatched || eval.titleScore >= 0.82) }
            .maxByOrNull { (_, eval) -> eval.matchScore }
            ?.first
            ?.id
            ?.let { candId -> TrackIdentityMatcher.extractYouTubeVideoId(candId) ?: candId.removePrefix("yt_").trim() }
            ?.takeIf { it.isNotBlank() }

        if (verifiedHit == null) {
            LofiQLogger.d(
                LofiQLogger.Category.PLAYBACK,
                "[QUEUE_ENGINE] Rejected unmatched YT radio seed fallback for '${song.title}' by '${song.artist}'"
            )
            return null
        }

        resolvedVideoIdCache[song.id] = verifiedHit
        return verifiedHit
    }

    private fun toCandidateTrack(song: Song): TrackIdentityMatcher.CandidateTrack {
        return TrackIdentityMatcher.CandidateTrack(
            providerId = song.providerId,
            providerTrackId = song.id,
            title = song.title,
            artist = song.artist,
            album = song.album,
            durationSeconds = song.durationSeconds,
            channelName = song.artist,
            language = song.language
        )
    }

    companion object {
        private val YOUTUBE_VIDEO_ID_REGEX = Regex("^[a-zA-Z0-9_-]{11}$")

        fun toVibeClassification(
            language: DiscoveryLanguage?,
            mood: QueueMood
        ): VibeClassification {
            val mappedLang = when (language) {
                DiscoveryLanguage.MALAYALAM -> MusicLanguage.MALAYALAM
                DiscoveryLanguage.TAMIL -> MusicLanguage.TAMIL
                DiscoveryLanguage.HINDI -> MusicLanguage.HINDI
                DiscoveryLanguage.TELUGU -> MusicLanguage.TELUGU
                DiscoveryLanguage.PUNJABI -> MusicLanguage.PUNJABI
                DiscoveryLanguage.KANNADA -> MusicLanguage.KANNADA
                DiscoveryLanguage.ENGLISH -> MusicLanguage.ENGLISH
                else -> MusicLanguage.OTHER
            }
            val mappedMood = when (mood) {
                QueueMood.ROMANTIC_MELODY -> MusicMood.ROMANTIC
                QueueMood.CHILL_ACOUSTIC -> MusicMood.CHILL_LOFI
                QueueMood.SAD_HEARTBREAK -> MusicMood.BREAKUP_SAD
                QueueMood.TRIP_DRIVE, QueueMood.HIGH_ENERGY_DANCE -> MusicMood.TRIP_VIBES
                QueueMood.RAP_HIPHOP -> MusicMood.RAP_HIPHOP
                QueueMood.DEVOTIONAL -> MusicMood.DEVOTIONAL
                QueueMood.NEUTRAL -> MusicMood.ALL_ROUNDER
            }
            return VibeClassification(mappedLang, mappedMood)
        }
    }
}

/**
 * Pure JVM-testable queue classification, relevance ranking, canonical deduplication,
 * and diversity sequencing engine.
 */
object QueueRecommendationPlanner {

    private val NON_ALNUM_INDIC_SPACE_REGEX = Regex("""[^a-z0-9\u0900-\u0DFF ]""")
    private val NON_ALNUM_INDIC_SPLIT_REGEX = Regex("""[^a-z0-9\u0900-\u0DFF]+""")
    private val NON_ASCII_ALNUM_SPACE_REGEX = Regex("""[^a-z0-9 ]""")
    private val COLLAPSE_WHITESPACE_REGEX = Regex("""\s+""")

    private val FROM_MOVIE_REGEX = Regex(
        """(?i)(?:\(\s*from\s*["'“]?([^"'”\)]+)["'”]?[^)]*\)|\[\s*from\s*["'“]?([^"'”\]]+)["'”]?[^\]]*\]|\bfrom\s+["'“]([^"'”]+)["'”])"""
    )

    private val ALBUM_NOISE_REGEX = Regex(
        """(?i)(original motion picture soundtrack|\bost\b|\bsoundtrack\b|\bdeluxe\b|\bedition\b|\bsingle\b|\bep\b|\bmalayalam\b|\btamil\b|\bhindi\b|\btelugu\b|\bkannada\b|\(19\d\d\)|\(20\d\d\)|\[\d{4}\]|\b20\d\d\b)"""
    )

    private val HARD_QUEUE_JUNK_KEYWORDS = listOf(
        "karaoke", "ringtone", "whatsapp status", "status video", "dialogue", "trailer",
        "teaser", "movie scene", "interview", "podcast", "audiobook", "asmr", "white noise",
        "brown noise", "rain sounds", "heavy rain", "thunderstorm", "8d audio", "slowed + reverb",
        "slowed and reverb", "reaction", "tutorial", "making video", "making of", "jukebox",
        "nonstop mashup", "audio launch", "success meet", "promo"
    )

    private val ROMANTIC_SIGNALS = listOf(
        "romantic", "romance", "love", "melody", "melodies", "pranayam", "kaadhal", "kadhal",
        "ishq", "mohabbat", "pyaar", "premam", "sneham", "duet", "heart", "soulmate",
        "aaradhike", "malare", "darshana", "uyire", "munbe vaa", "kannazhaga", "tum hi ho",
        "kesariya", "samajavaragamana", "jeevamshamayi", "parayuvaan", "pavizha mazha"
    )

    private val HIGH_ENERGY_SIGNALS = listOf(
        "kuthu", "item song", "party", "dance", "club", "dj", "remix", "bass boosted",
        "workout", "gym", "mass", "banger", "arabic kuthu", "illuminati", "aavesham",
        "naa ready", "badass", "hukum", "tauba tauba", "rowdy"
    )

    private val RAP_SIGNALS = listOf(
        "rap", "hip hop", "hip-hop", "hiphop", "drill", "trap", "cypher", "fejo",
        "dabzee", "baby jean", "neeraj madhav", "hanumankind", "seedhe maut", "divine", "emiway", "krsna"
    )

    private val SAD_SIGNALS = listOf(
        "sad", "breakup", "heartbreak", "pain", "tears", "dard", "pirivu", "vali", "kanneer",
        "channa mereya", "judai", "tadap", "tanhaai", "roothna", "broken heart"
    )

    private val CHILL_SIGNALS = listOf(
        "acoustic", "unplugged", "chill", "lofi", "lo-fi", "mellow", "soothing", "calm", "midnight"
    )

    private val TRIP_SIGNALS = listOf(
        "trip", "drive", "night drive", "road trip", "highway", "travel", "wanderlust"
    )

    private val DEVOTIONAL_SIGNALS = listOf(
        "devotional", "bhajan", "keerthanam", "stotram", "aarti", "qawwali", "harivarasanam",
        "mantra", "suprabhatam", "hanuman chalisa", "gospel", "prayer"
    )

    fun canonicalAlbumKey(song: Song): String {
        val rawAlbum = song.album.trim()
        val fromTitle = FROM_MOVIE_REGEX.find(song.title)?.let { match ->
            (1..3).firstNotNullOfOrNull { idx -> match.groupValues.getOrNull(idx)?.takeIf { it.isNotBlank() } }
        }.orEmpty()

        val source = when {
            rawAlbum.isNotBlank() && !rawAlbum.equals(song.title, ignoreCase = true) -> rawAlbum
            fromTitle.isNotBlank() -> fromTitle
            else -> ""
        }
        if (source.isBlank()) return ""

        val cleaned = source
            .replace(ALBUM_NOISE_REGEX, " ")
            .lowercase()
            .replace(NON_ALNUM_INDIC_SPACE_REGEX, " ")
            .replace(COLLAPSE_WHITESPACE_REGEX, " ")
            .trim()
        if (cleaned.length < 3 || cleaned == "single" || cleaned == "unknown") return ""
        return cleaned.replace(" ", "_")
    }

    fun analyzeTrack(song: Song): QueueTrackAnalysis {
        // Strict song-level language evidence ONLY: structured catalog language, Unicode script,
        // or explicit word-boundary song/film evidence. Never guess song language from artist names.
        val langEvidence = QueueAdmissionGate.extractSongLanguageEvidence(song)
        val artists = ArtistIdentityNormalizer.extractArtists(song.artist)
        val artistKeys = artists.map { ArtistIdentityNormalizer.canonicalKey(it) }.filter { it.isNotBlank() }

        return QueueTrackAnalysis(
            song = song,
            dominantLanguage = langEvidence.language,
            languageConfidence = langEvidence.confidence,
            languageScores = langEvidence.scores,
            mood = detectMood(song),
            primaryArtistKey = artistKeys.firstOrNull().orEmpty(),
            allArtistKeys = artistKeys.toSet(),
            canonicalAlbumKey = canonicalAlbumKey(song),
            canonicalTrackKey = ArtistIdentityNormalizer.canonicalTrackIdentity(song)
        )
    }

    fun detectMood(song: Song): QueueMood {
        val text = "${song.title} ${song.album} ${song.artist}".lowercase()
        val words = text.split(NON_ALNUM_INDIC_SPLIT_REGEX).toSet()

        if (DEVOTIONAL_SIGNALS.any { text.contains(it) }) return QueueMood.DEVOTIONAL
        if (RAP_SIGNALS.any { text.contains(it) } || "rap" in words) return QueueMood.RAP_HIPHOP
        if (SAD_SIGNALS.any { text.contains(it) }) return QueueMood.SAD_HEARTBREAK
        if (HIGH_ENERGY_SIGNALS.any { text.contains(it) } || "dance" in words || "dj" in words) {
            return QueueMood.HIGH_ENERGY_DANCE
        }
        if (TRIP_SIGNALS.any { text.contains(it) }) return QueueMood.TRIP_DRIVE
        if (ROMANTIC_SIGNALS.any { text.contains(it) } || "love" in words) return QueueMood.ROMANTIC_MELODY
        if (CHILL_SIGNALS.any { text.contains(it) }) return QueueMood.CHILL_ACOUSTIC
        return QueueMood.NEUTRAL
    }

    fun buildContextProfile(
        seedSong: Song,
        recentContextSongs: List<Song>,
        sourceType: QueueSourceType,
        seedArtistName: String? = null,
        explicitPreferredLanguages: List<DiscoveryLanguage> = emptyList(),
        explicitFavoriteArtists: List<String> = emptyList(),
        lockedLanguageOverride: DiscoveryLanguage? = null,
        lockedMoodOverride: QueueMood? = null,
        isSpecialContentSession: Boolean = false
    ): QueueRecommendationContext {
        val seedAnalysis = analyzeTrack(seedSong)
        val contextAnalyses = recentContextSongs.map { analyzeTrack(it) }

        // Lock active session language strictly to explicit session lock, seedSong, or validated collection context.
        // Never allow user onboarding language preferences to override or inject another language.
        val anchorLang = lockedLanguageOverride
            ?: seedAnalysis.dominantLanguage
            ?: contextAnalyses.mapNotNull { it.dominantLanguage }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key

        val anchorMood = lockedMoodOverride ?: if (seedAnalysis.mood != QueueMood.NEUTRAL) {
            seedAnalysis.mood
        } else {
            contextAnalyses.map { it.mood }.firstOrNull { it != QueueMood.NEUTRAL } ?: QueueMood.NEUTRAL
        }

        val resolvedSeedArtist = seedArtistName?.takeIf { it.isNotBlank() }
            ?: ArtistIdentityNormalizer.extractArtists(seedSong.artist).firstOrNull()
        val seedArtistKey = resolvedSeedArtist?.let { ArtistIdentityNormalizer.canonicalKey(it) }?.takeIf { it.isNotBlank() }

        return QueueRecommendationContext(
            anchorLanguage = anchorLang,
            anchorMood = anchorMood,
            sourceType = sourceType,
            seedArtistKey = seedArtistKey,
            seedArtistDisplay = resolvedSeedArtist,
            userPreferredLanguages = explicitPreferredLanguages.toSet(),
            userFavoriteArtistKeys = explicitFavoriteArtists.map { ArtistIdentityNormalizer.canonicalKey(it) }
                .filter { it.isNotBlank() }
                .toSet(),
            isSpecialContentSession = isSpecialContentSession || QueueAdmissionGate.isExplicitSpecialContentSeed(seedSong)
        )
    }

    fun buildContextualQueries(
        seedSong: Song,
        context: QueueRecommendationContext
    ): List<String> {
        val queries = mutableListOf<String>()
        val langName = context.anchorLanguage?.displayName.orEmpty()
        val artist = context.seedArtistDisplay.orEmpty()

        if (context.sourceType == QueueSourceType.ARTIST_RADIO && artist.isNotBlank()) {
            if (langName.isNotBlank()) {
                queries.add("$artist $langName songs")
                queries.add("$artist $langName hits")
            } else {
                queries.add("$artist hits songs")
            }
            queries.add("$artist latest songs")
        } else {
            if (artist.isNotBlank() && langName.isNotBlank()) {
                queries.add("$artist $langName songs")
            } else if (artist.isNotBlank() && langName.isBlank()) {
                queries.add("$artist songs")
            }

            val moodQuery = when (context.anchorMood) {
                QueueMood.ROMANTIC_MELODY -> "romantic melody songs"
                QueueMood.CHILL_ACOUSTIC -> "acoustic melody songs"
                QueueMood.SAD_HEARTBREAK -> "sad melody songs"
                QueueMood.HIGH_ENERGY_DANCE -> "party dance songs"
                QueueMood.TRIP_DRIVE -> "feel good travel songs"
                QueueMood.RAP_HIPHOP -> "hip hop rap songs"
                QueueMood.DEVOTIONAL -> "devotional songs"
                QueueMood.NEUTRAL -> "melody songs"
            }

            if (langName.isNotBlank()) {
                queries.add("$langName $moodQuery")
                queries.add("new $langName songs")
                queries.add("best $langName songs")
            } else {
                queries.add(moodQuery)
            }
        }
        return queries.distinct()
    }

    data class ScoredCandidate(
        val analysis: QueueTrackAnalysis,
        val score: Double,
        val isRecentRepeat: Boolean
    )

    private fun normalizedTitleKey(song: Song): String {
        val key = ArtistIdentityNormalizer.canonicalTrackIdentity(song.copy(artist = ""))
        return if (key.endsWith("_")) key.removeSuffix("_") else ""
    }

    private fun extractMovieOrAlbumKeys(song: Song): Set<String> {
        val keys = LinkedHashSet<String>(2)
        val primaryAlbum = canonicalAlbumKey(song)
        if (primaryAlbum.isNotBlank()) keys.add(primaryAlbum)

        val fromTitle = FROM_MOVIE_REGEX.find(song.title)?.let { match ->
            (1..3).firstNotNullOfOrNull { idx -> match.groupValues.getOrNull(idx)?.takeIf { it.isNotBlank() } }
        }.orEmpty()
        if (fromTitle.isNotBlank()) {
            val cleanedTitleAlbum = fromTitle
                .replace(ALBUM_NOISE_REGEX, " ")
                .lowercase()
                .replace(NON_ALNUM_INDIC_SPACE_REGEX, " ")
                .replace(COLLAPSE_WHITESPACE_REGEX, " ")
                .trim()
                .replace(" ", "_")
            if (cleanedTitleAlbum.length >= 3 && cleanedTitleAlbum != "single" && cleanedTitleAlbum != "unknown") {
                keys.add(cleanedTitleAlbum)
            }
        }
        return keys
    }

    private val DISTINCT_VARIANT_TOKENS = listOf(
        "remix", "lofi", "lo-fi", "slowed", "reverb", "cover", "live",
        "unplugged", "acoustic", "instrumental", "karaoke", "mashup", "reprise",
        "female", "male", "dj"
    )

    private val VARIANT_TOKEN_REGEXES = DISTINCT_VARIANT_TOKENS.map { token ->
        token to Regex("""(?i)\b${Regex.escape(token)}\b""")
    }

    private fun recordingVariantSignature(title: String): String {
        val lower = title.lowercase()
        val matched = VARIANT_TOKEN_REGEXES.mapNotNull { (token, regex) ->
            if (regex.containsMatchIn(lower)) token else null
        }
        return matched.sorted().joinToString("+")
    }

    /**
     * Generates canonical + composer/multi-credit + soundtrack-equivalent keys for cross-provider
     * and pruned-history duplicate blocking without conflating distinct remixes, covers, or live cuts.
     */
    fun equivalentTrackKeys(song: Song): Set<String> {
        val keys = LinkedHashSet<String>()
        keys.add(ArtistIdentityNormalizer.canonicalTrackIdentity(song))
        val titleKey = normalizedTitleKey(song)
        if (titleKey.isBlank()) return keys

        val variant = recordingVariantSignature(song.title)
        val titleVariantPrefix = if (variant.isBlank()) titleKey else "${titleKey}__v_$variant"

        val artistKeys = ArtistIdentityNormalizer.extractArtists(song.artist)
            .map { ArtistIdentityNormalizer.canonicalKey(it) }
            .filter { it.isNotBlank() }
        artistKeys.forEach { artistKey ->
            keys.add("${titleVariantPrefix}__a_$artistKey")
        }

        if (variant.isBlank()) {
            extractMovieOrAlbumKeys(song).forEach { movieKey ->
                keys.add("${titleVariantPrefix}__m_$movieKey")
            }
        }
        return keys
    }

    fun rankCandidates(
        candidates: List<Song>,
        seedSong: Song,
        context: QueueRecommendationContext,
        existingUpcomingSongs: List<Song> = emptyList(),
        recentlyPlayedSongs: List<Song> = emptyList(),
        excludedCanonicalKeys: Set<String> = emptySet(),
        dislikedSongIds: Set<String> = emptySet()
    ): List<ScoredCandidate> {
        if (candidates.isEmpty()) return emptyList()

        val seedAnalysis = analyzeTrack(seedSong)
        val blockedIds = HashSet<String>().apply {
            add(seedSong.id)
            add(seedSong.id.removePrefix("yt_"))
            addAll(dislikedSongIds)
            existingUpcomingSongs.forEach {
                add(it.id)
                add(it.id.removePrefix("yt_"))
            }
            recentlyPlayedSongs.forEach {
                add(it.id)
                add(it.id.removePrefix("yt_"))
            }
        }
        val blockedCanonical = HashSet<String>(excludedCanonicalKeys).apply {
            addAll(equivalentTrackKeys(seedSong))
            existingUpcomingSongs.forEach { addAll(equivalentTrackKeys(it)) }
            recentlyPlayedSongs.forEach { addAll(equivalentTrackKeys(it)) }
        }
        val recentPlayedCanonical = recentlyPlayedSongs
            .flatMap { equivalentTrackKeys(it) }
            .toSet()

        val blockedTitleArtists = HashMap<String, MutableSet<String>>()
        val blockedTitleWithUnknownArtist = HashSet<String>()
        val blockedTitleAlbums = HashMap<String, MutableSet<String>>()
        val blockedTitleDurations = HashMap<String, MutableList<Long>>()

        val referenceTracks = listOf(seedAnalysis) +
            existingUpcomingSongs.map { analyzeTrack(it) } +
            recentlyPlayedSongs.map { analyzeTrack(it) }

        referenceTracks.forEach { entry ->
            val titlePart = normalizedTitleKey(entry.song)
            val variant = recordingVariantSignature(entry.song.title)
            if (titlePart.isNotBlank()) {
                val tvKey = "$titlePart|$variant"
                if (entry.allArtistKeys.isEmpty()) {
                    blockedTitleWithUnknownArtist.add(tvKey)
                } else {
                    blockedTitleArtists.getOrPut(tvKey) { HashSet() }.addAll(entry.allArtistKeys)
                }
                if (variant.isBlank()) {
                    val movieKeys = extractMovieOrAlbumKeys(entry.song)
                    if (movieKeys.isNotEmpty()) {
                        blockedTitleAlbums.getOrPut(tvKey) { HashSet() }.addAll(movieKeys)
                    }
                }
                if (entry.song.durationSeconds > 60L) {
                    blockedTitleDurations.getOrPut(tvKey) { mutableListOf() }.add(entry.song.durationSeconds)
                }
            }
        }

        val seenCandidates = HashSet<String>(blockedCanonical)
        val scored = mutableListOf<ScoredCandidate>()

        for ((idx, candidate) in candidates.withIndex()) {
            // Mandatory centralized QueueAdmissionGate (strict language lock, BGM/instrumental/non-music,
            // disliked songs, duplicate IDs & canonical keys, mood compatibility)
            val decision = QueueAdmissionGate.evaluateCandidate(
                candidate = candidate,
                seedSong = seedSong,
                lockedLanguage = context.anchorLanguage,
                lockedMood = context.anchorMood,
                sourceType = context.sourceType,
                blockedIds = blockedIds,
                blockedCanonicalKeys = seenCandidates,
                dislikedSongIds = dislikedSongIds,
                isSpecialContentSession = context.isSpecialContentSession,
                sourceLabel = "planner_rank"
            )
            if (!decision.admitted) continue

            val analysis = analyzeTrack(candidate)
            val candidateEquivKeys = equivalentTrackKeys(candidate)

            val titlePart = normalizedTitleKey(candidate)
            val variant = recordingVariantSignature(candidate.title)
            val tvKey = "$titlePart|$variant"
            if (titlePart.isNotBlank()) {
                val knownArtistsForTitle = blockedTitleArtists[tvKey]
                val matchesBlockedArtist = knownArtistsForTitle != null &&
                    (analysis.allArtistKeys.isEmpty() || analysis.allArtistKeys.any { it in knownArtistsForTitle })
                val matchesUnknownArtistBlocked = tvKey in blockedTitleWithUnknownArtist

                val candidateAlbumKeys = if (variant.isBlank()) extractMovieOrAlbumKeys(candidate) else emptySet()
                val knownAlbumsForTitle = blockedTitleAlbums[tvKey]
                val matchesBlockedMovieOrAlbum = knownAlbumsForTitle != null &&
                    candidateAlbumKeys.any { it in knownAlbumsForTitle }

                val normalizedAlbumText = candidate.album.lowercase().replace(NON_ASCII_ALNUM_SPACE_REGEX, " ").replace(COLLAPSE_WHITESPACE_REGEX, "_")
                val albumCreditsBlockedArtist = knownArtistsForTitle != null &&
                    knownArtistsForTitle.any { artistKey -> artistKey.length >= 5 && normalizedAlbumText.contains(artistKey) }

                val titleWordCount = titlePart.split(" ").count { it.isNotBlank() }
                val knownDurations = blockedTitleDurations[tvKey]
                val matchesMultiWordStudioDuration = variant.isBlank() &&
                    titleWordCount >= 2 &&
                    candidate.durationSeconds > 60L &&
                    knownDurations != null &&
                    knownDurations.any { kotlin.math.abs(it - candidate.durationSeconds) <= 6L }

                if (matchesBlockedArtist ||
                    matchesUnknownArtistBlocked ||
                    matchesBlockedMovieOrAlbum ||
                    albumCreditsBlockedArtist ||
                    matchesMultiWordStudioDuration
                ) {
                    continue
                }
            }

            seenCandidates.addAll(candidateEquivKeys)
            if (titlePart.isNotBlank()) {
                if (analysis.allArtistKeys.isEmpty()) {
                    blockedTitleWithUnknownArtist.add(tvKey)
                } else {
                    blockedTitleArtists.getOrPut(tvKey) { HashSet() }.addAll(analysis.allArtistKeys)
                }
                if (variant.isBlank()) {
                    val movieKeys = extractMovieOrAlbumKeys(candidate)
                    if (movieKeys.isNotEmpty()) {
                        blockedTitleAlbums.getOrPut(tvKey) { HashSet() }.addAll(movieKeys)
                    }
                }
                if (candidate.durationSeconds > 60L) {
                    blockedTitleDurations.getOrPut(tvKey) { mutableListOf() }.add(candidate.durationSeconds)
                }
            }

            val isRecentRepeat = candidateEquivKeys.any { it in recentPlayedCanonical }

            var score = 100.0 - (idx * 0.35)

            // 1. Language alignment
            val anchorLang = context.anchorLanguage
            if (anchorLang != null) {
                val targetStrength = analysis.languageScores[anchorLang] ?: 0.0
                score += when {
                    analysis.dominantLanguage == anchorLang -> 65.0 + (targetStrength * 6.0).coerceAtMost(18.0)
                    targetStrength > 0.0 -> 35.0
                    else -> -25.0 // Unknown language candidate ranked well below confirmed anchor-language tracks
                }
            }

            // 2. Mood continuity
            score += moodCompatibilityScore(analysis.mood, context.anchorMood)

            // 3. Shared / companion artist affinity
            val sharesSeedArtist = seedAnalysis.allArtistKeys.any { it in analysis.allArtistKeys }
            val matchesRadioArtist = context.seedArtistKey != null && context.seedArtistKey in analysis.allArtistKeys
            if (context.sourceType == QueueSourceType.ARTIST_RADIO) {
                if (matchesRadioArtist) score += 75.0 else score -= 25.0
            } else if (sharesSeedArtist) {
                score += 22.0
            }

            // 4. Personal preference tie-breaker (bounded and strictly inside matching locked language)
            if (analysis.allArtistKeys.any { it in context.userFavoriteArtistKeys }) {
                score += 12.0
            }
            if (anchorLang != null && analysis.dominantLanguage != null && analysis.dominantLanguage in context.userPreferredLanguages) {
                score += 8.0
            }

            // 5. Same soundtrack/album penalty during non-album autoplay (reduces Khalifa-style clustering early)
            if (context.sourceType != QueueSourceType.ALBUM &&
                seedAnalysis.canonicalAlbumKey.isNotBlank() &&
                analysis.canonicalAlbumKey == seedAnalysis.canonicalAlbumKey
            ) {
                score -= 22.0
            }

            // 6. Recent history demotion (filtered first, only considered in emergency pool exhaustion)
            if (isRecentRepeat) {
                score -= 250.0
            }

            scored.add(ScoredCandidate(analysis = analysis, score = score, isRecentRepeat = isRecentRepeat))
        }

        return scored.sortedByDescending { it.score }
    }

    fun selectDiverseSequence(
        rankedCandidates: List<ScoredCandidate>,
        context: QueueRecommendationContext,
        existingUpcomingSongs: List<Song> = emptyList(),
        recentlyPlayedSongs: List<Song> = emptyList(),
        limit: Int = 12
    ): List<Song> {
        if (rankedCandidates.isEmpty() || limit <= 0) return emptyList()

        val tailHistory = (recentlyPlayedSongs.takeLast(4) + existingUpcomingSongs).map { analyzeTrack(it) }
        val artistWindowCount = HashMap<String, Int>()
        val albumWindowCount = HashMap<String, Int>()
        tailHistory.forEach { a ->
            if (a.primaryArtistKey.isNotBlank()) {
                artistWindowCount[a.primaryArtistKey] = (artistWindowCount[a.primaryArtistKey] ?: 0) + 1
            }
            if (a.canonicalAlbumKey.isNotBlank()) {
                albumWindowCount[a.canonicalAlbumKey] = (albumWindowCount[a.canonicalAlbumKey] ?: 0) + 1
            }
        }

        var lastArtist = tailHistory.lastOrNull()?.primaryArtistKey.orEmpty()
        var lastAlbum = tailHistory.lastOrNull()?.canonicalAlbumKey.orEmpty()

        val selected = mutableListOf<Song>()
        val pickedCanonical = HashSet<String>()
        val nonRecentPool = rankedCandidates.filterNot { it.isRecentRepeat }

        val isArtistRadio = context.sourceType == QueueSourceType.ARTIST_RADIO
        val maxSameArtist = if (isArtistRadio) Int.MAX_VALUE else 2
        val maxSameAlbum = 2

        // Pass 1: Strict diversity (never consecutive artist/album unless Artist Radio for artist, capped counts)
        for (item in nonRecentPool) {
            if (selected.size >= limit) break
            val a = item.analysis
            if (a.canonicalTrackKey in pickedCanonical) continue

            val sameAsLastArtist = !isArtistRadio && a.primaryArtistKey.isNotBlank() && a.primaryArtistKey == lastArtist
            val artistOverCap = !isArtistRadio && a.primaryArtistKey.isNotBlank() &&
                (artistWindowCount[a.primaryArtistKey] ?: 0) >= maxSameArtist

            val sameAsLastAlbum = a.canonicalAlbumKey.isNotBlank() && a.canonicalAlbumKey == lastAlbum
            val albumOverCap = a.canonicalAlbumKey.isNotBlank() &&
                (albumWindowCount[a.canonicalAlbumKey] ?: 0) >= maxSameAlbum

            if (!sameAsLastArtist && !artistOverCap && !sameAsLastAlbum && !albumOverCap) {
                selected.add(a.song)
                pickedCanonical.add(a.canonicalTrackKey)
                lastArtist = a.primaryArtistKey
                lastAlbum = a.canonicalAlbumKey
                if (a.primaryArtistKey.isNotBlank()) {
                    artistWindowCount[a.primaryArtistKey] = (artistWindowCount[a.primaryArtistKey] ?: 0) + 1
                }
                if (a.canonicalAlbumKey.isNotBlank()) {
                    albumWindowCount[a.canonicalAlbumKey] = (albumWindowCount[a.canonicalAlbumKey] ?: 0) + 1
                }
            }
        }

        // Pass 2: Relax artist/album caps ONLY for non-recent pool if strict pass didn't fill target
        if (selected.size < limit) {
            for (item in nonRecentPool) {
                if (selected.size >= limit) break
                val a = item.analysis
                if (a.canonicalTrackKey in pickedCanonical) continue

                val albumOverHardCap = a.canonicalAlbumKey.isNotBlank() &&
                    (albumWindowCount[a.canonicalAlbumKey] ?: 0) >= 3
                if (albumOverHardCap) continue

                selected.add(a.song)
                pickedCanonical.add(a.canonicalTrackKey)
                if (a.canonicalAlbumKey.isNotBlank()) {
                    albumWindowCount[a.canonicalAlbumKey] = (albumWindowCount[a.canonicalAlbumKey] ?: 0) + 1
                }
            }
        }

        return selected
    }

    fun passesMoodCompatibility(
        candidateMood: QueueMood,
        anchorMood: QueueMood
    ): Boolean {
        return when (anchorMood) {
            QueueMood.ROMANTIC_MELODY -> candidateMood !in setOf(
                QueueMood.HIGH_ENERGY_DANCE,
                QueueMood.RAP_HIPHOP,
                QueueMood.DEVOTIONAL
            )
            QueueMood.CHILL_ACOUSTIC -> candidateMood !in setOf(
                QueueMood.HIGH_ENERGY_DANCE,
                QueueMood.RAP_HIPHOP
            )
            QueueMood.SAD_HEARTBREAK -> candidateMood !in setOf(
                QueueMood.HIGH_ENERGY_DANCE,
                QueueMood.TRIP_DRIVE,
                QueueMood.DEVOTIONAL
            )
            QueueMood.DEVOTIONAL -> candidateMood in setOf(
                QueueMood.DEVOTIONAL,
                QueueMood.CHILL_ACOUSTIC,
                QueueMood.NEUTRAL
            )
            else -> true
        }
    }

    private fun moodCompatibilityScore(
        candidateMood: QueueMood,
        anchorMood: QueueMood
    ): Double {
        if (anchorMood == QueueMood.NEUTRAL) {
            return when (candidateMood) {
                QueueMood.ROMANTIC_MELODY, QueueMood.CHILL_ACOUSTIC, QueueMood.NEUTRAL -> 18.0
                else -> 6.0
            }
        }
        if (candidateMood == anchorMood) return 55.0
        return when (anchorMood) {
            QueueMood.ROMANTIC_MELODY -> when (candidateMood) {
                QueueMood.CHILL_ACOUSTIC -> 30.0
                QueueMood.SAD_HEARTBREAK -> 18.0
                QueueMood.NEUTRAL -> 14.0
                else -> -45.0
            }
            QueueMood.CHILL_ACOUSTIC -> when (candidateMood) {
                QueueMood.ROMANTIC_MELODY -> 28.0
                QueueMood.NEUTRAL -> 16.0
                else -> -30.0
            }
            QueueMood.SAD_HEARTBREAK -> when (candidateMood) {
                QueueMood.ROMANTIC_MELODY -> 24.0
                QueueMood.CHILL_ACOUSTIC -> 20.0
                QueueMood.NEUTRAL -> 12.0
                else -> -35.0
            }
            QueueMood.HIGH_ENERGY_DANCE -> when (candidateMood) {
                QueueMood.TRIP_DRIVE -> 32.0
                QueueMood.RAP_HIPHOP -> 16.0
                QueueMood.NEUTRAL -> 12.0
                QueueMood.SAD_HEARTBREAK -> -35.0
                else -> -10.0
            }
            QueueMood.TRIP_DRIVE -> when (candidateMood) {
                QueueMood.HIGH_ENERGY_DANCE -> 26.0
                QueueMood.CHILL_ACOUSTIC -> 12.0
                QueueMood.NEUTRAL -> 14.0
                else -> -15.0
            }
            QueueMood.RAP_HIPHOP -> when (candidateMood) {
                QueueMood.HIGH_ENERGY_DANCE -> 18.0
                QueueMood.TRIP_DRIVE -> 16.0
                QueueMood.NEUTRAL -> 10.0
                else -> -30.0
            }
            QueueMood.DEVOTIONAL -> when (candidateMood) {
                QueueMood.CHILL_ACOUSTIC -> 12.0
                QueueMood.NEUTRAL -> 4.0
                else -> -60.0
            }
            QueueMood.NEUTRAL -> 0.0
        }
    }
}
