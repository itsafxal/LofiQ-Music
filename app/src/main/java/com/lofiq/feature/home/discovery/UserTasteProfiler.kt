package com.lofiq.feature.home.discovery

import com.lofiq.core.model.RecentSearchItem
import com.lofiq.core.model.Song
import kotlin.math.exp

/**
 * Pure JVM-testable taste profiling, language detection, recency decay, and candidate ranking engine.
 */
object UserTasteProfiler {

    private const val RECENCY_HALF_LIFE_MS = 14.0 * 24.0 * 60.0 * 60.0 * 1000.0 // 14 days
    private const val FORGOTTEN_MIN_AGE_MS = 14L * 24L * 60L * 60L * 1000L

    private val LANGUAGE_SIGNAL_TERMS: Map<MusicLanguage, List<String>> = mapOf(
        MusicLanguage.MALAYALAM to listOf(
            "malayalam", "mollywood", "kerala", "kochi", "onam", "monsoon",
            "manjummel", "aavesham", "premalu", "bramayugam", "bougainvillea", "arm",
            "hridayam", "kumbalangi", "bangalore days", "premam", "uyare", "ishq malayalam",
            "parayuvaan", "malare", "jeevamshamayi", "mazha", "pranayam", "ormakal", "mizhi",
            "entammede", "theruvukal", "aaradhike", "kaathalae", "varshangalkku", "neelakasham"
        ),
        MusicLanguage.TAMIL to listOf(
            "tamil", "kollywood", "chennai", "kuthu", "gaana", "leo", "jailer", "vikram",
            "amaran", "kaithi", "master", "96 movie", "alaipayuthey", "kaadhal", "azhage",
            "nenjam", "munbe", "ennavale", "hosanna", "thangamey", "vaathi", "marakkuma"
        ),
        MusicLanguage.HINDI to listOf(
            "hindi", "bollywood", "desi", "aashiqui", "rockstar", "yjhd", "tamasha",
            "brahmastra", "stree", "tum hi", "mohabbat", "ishq", "safar", "raabta", "kesariya"
        ),
        MusicLanguage.TELUGU to listOf(
            "telugu", "tollywood", "hyderabad", "pushpa", "rrr", "kalki", "devara",
            "ala vaikunthapurramuloo", "hi nanna", "sita ramam", "samajavaragamana", "buttabomma"
        ),
        MusicLanguage.KANNADA to listOf(
            "kannada", "sandalwood", "bengaluru", "kgf", "kantara", "sapta sagaradaache"
        ),
        MusicLanguage.PUNJABI to listOf(
            "punjabi", "bhangra", "moose wala", "diljit", "karan aujla", "ap dhillon",
            "shubh", "gurdas", "patiala"
        ),
        MusicLanguage.BENGALI to listOf(
            "bengali", "bangla", "tollywood bangla", "rabindra sangeet", "anupam roy",
            "moner manush", "boishakh"
        ),
        MusicLanguage.MARATHI to listOf(
            "marathi", "lavani", "natrang", "sairat", "ajay-atul", "zingaat", "ved marathi"
        ),
        MusicLanguage.ENGLISH to listOf(
            "english", "pop", "billboard", "synthwave", "indie pop", "r&b", "chillhop",
            "lo-fi beats", "weeknd", "taylor swift", "dua lipa", "billie eilish", "coldplay"
        )
    )

    private val MOOD_KEYWORDS: Map<String, List<String>> = mapOf(
        "Romantic Melodies" to listOf("love", "romance", "romantic", "unplugged", "acoustic", "heart", "melody", "ishq", "kaadhal", "pranayam"),
        "Late Night Mix" to listOf("lofi", "lo-fi", "chill", "night", "midnight", "slowed", "reverb", "calm", "mellow"),
        "Feel Good Mix" to listOf("party", "dance", "upbeat", "feel good", "vibe", "happy", "groovy", "banger"),
        "Rap & Hip-Hop" to listOf(
            "rap", "hip hop", "hiphop", "hip-hop", "drill", "trap", "cypher", "freestyle", "bars",
            "fejo", "vedan", "dabzee", "baby jean", "thirumali", "hanumankind", "asal kolaar",
            "arivu", "paal dabba", "divine", "krsna", "seedhe maut", "raftaar", "mc stan"
        ),
        "Relaxing Music" to listOf("acoustic", "piano", "focus", "serene", "soft", "unplugged")
    )

    /**
     * Evaluates all user signals into a balanced, recency-weighted [PersonalizedTasteProfile].
     */
    fun buildProfile(input: TasteSignalInput): PersonalizedTasteProfile {
        val artistScores = mutableMapOf<String, Double>()
        val artistDisplay = mutableMapOf<String, String>()
        val artistSamples = mutableMapOf<String, MutableList<Song>>()
        val artistSampleIds = mutableMapOf<String, HashSet<String>>()
        val languageScores = mutableMapOf<MusicLanguage, Double>()
        val moodScores = mutableMapOf<String, Double>()
        val songScoreMap = mutableMapOf<String, Double>()
        val songById = mutableMapOf<String, Song>()

        fun addSongSignal(song: Song, baseWeight: Double, timestampMs: Long) {
            if (input.dislikedSongIds.contains(song.id)) return
            val decay = computeRecencyWeight(input.nowMs, timestampMs)
            val weighted = baseWeight * decay

            songById[song.id] = song
            songScoreMap[song.id] = (songScoreMap[song.id] ?: 0.0) + weighted

            val detectedLangs = detectLanguagesFromSong(song)
            for ((lang, langStrength) in detectedLangs) {
                languageScores[lang] = (languageScores[lang] ?: 0.0) + weighted * langStrength
            }

            detectMoodsFromText("${song.title} ${song.album}").forEach { mood ->
                moodScores[mood] = (moodScores[mood] ?: 0.0) + weighted * 0.5
            }

            val artists = ArtistIdentityNormalizer.extractArtists(song.artist)
            for (artistName in artists) {
                val key = ArtistIdentityNormalizer.canonicalKey(artistName)
                if (key.isBlank()) continue
                artistDisplay.putIfAbsent(key, artistName)
                artistScores[key] = (artistScores[key] ?: 0.0) + weighted
                val sampleIds = artistSampleIds.getOrPut(key) { HashSet() }
                if (sampleIds.add(song.id)) {
                    val sampleList = artistSamples.getOrPut(key) { mutableListOf() }
                    if (sampleList.size < 25) {
                        sampleList.add(song)
                    }
                }
            }
        }

        // 1. Explicit Liked Tracks carry strong lasting intent
        for ((index, song) in input.favorites.withIndex()) {
            val orderTs = if (song.addedAt > 0L) song.addedAt else input.nowMs - index * 3_600_000L
            addSongSignal(song, baseWeight = 5.0, timestampMs = orderTs)
        }

        // 2. Listening History (recent position weighted + repeat plays)
        for ((index, song) in input.history.withIndex()) {
            val repeatBoost = kotlin.math.min(song.playCount.coerceAtLeast(1L).toDouble(), 5.0)
            // Recent entries in history list appear at index 0 -> higher recency if addedAt absent
            val approxTs = input.nowMs - index * 4_200_000L
            addSongSignal(song, baseWeight = 2.4 + (repeatBoost * 0.9), timestampMs = approxTs)
        }

        // 3. Playlist Tracks (+3.5)
        for (song in input.playlistSongs) {
            addSongSignal(song, baseWeight = 3.5, timestampMs = song.addedAt.takeIf { it > 0L } ?: input.nowMs)
        }

        // 4. Downloads (+4.0 — high intentional offline commitment)
        for (song in input.downloads) {
            addSongSignal(song, baseWeight = 4.0, timestampMs = song.addedAt.takeIf { it > 0L } ?: input.nowMs)
        }

        // 5. Behavioral Playback Completion / Repeat / Early Skip Adjustments
        for (signal in input.interactions) {
            if (input.dislikedSongIds.contains(signal.songId)) continue
            val decay = computeRecencyWeight(input.nowMs, signal.timestampMs)
            val delta = when {
                signal.repeatedPlay -> 3.0 * decay
                signal.playCompleted -> 2.0 * decay
                signal.earlySkip -> -0.6 * decay // Gentle skip damping; single skip != dislike
                else -> 0.5 * decay
            }
            val key = ArtistIdentityNormalizer.extractArtists(signal.artist)
                .firstOrNull()?.let { ArtistIdentityNormalizer.canonicalKey(it) }
            if (!key.isNullOrBlank()) {
                artistScores[key] = ((artistScores[key] ?: 0.0) + delta).coerceAtLeast(0.0)
            }
            songScoreMap[signal.songId] = ((songScoreMap[signal.songId] ?: 0.0) + delta).coerceAtLeast(0.0)
        }

        // 6. Search History (queries + tapped search songs, lighter than repeated listening)
        val searchQueries = mutableListOf<String>()
        for (item in input.recentSearches) {
            when (item) {
                is RecentSearchItem.SongEntry -> {
                    addSongSignal(item.song, baseWeight = 2.2, timestampMs = item.timestampMs)
                }
                is RecentSearchItem.QueryEntry -> {
                    searchQueries.add(item.query)
                    val decay = computeRecencyWeight(input.nowMs, item.timestampMs)
                    for ((lang, langStrength) in detectLanguagesFromText(item.query)) {
                        languageScores[lang] = (languageScores[lang] ?: 0.0) + (2.4 * decay * langStrength)
                    }
                    detectMoodsFromText(item.query).forEach { mood ->
                        moodScores[mood] = (moodScores[mood] ?: 0.0) + (1.8 * decay)
                    }
                }
            }
        }

        // 0. Explicit Onboarding / Music Preference Seeds (strong cold-start anchor, naturally
        // blended with actual listening behavior as history grows)
        input.explicitPreferredLanguages.forEachIndexed { idx, lang ->
            val explicitWeight = (18.0 - (idx * 2.5)).coerceAtLeast(8.0)
            languageScores[lang] = (languageScores[lang] ?: 0.0) + explicitWeight
        }
        val primaryExplicitLang = input.explicitPreferredLanguages.firstOrNull()
        input.explicitPreferredArtists.forEachIndexed { idx, rawArtist ->
            val canonicalName = ArtistIdentityNormalizer.canonicalDisplayName(rawArtist)
            val key = ArtistIdentityNormalizer.canonicalKey(canonicalName)
            if (key.isNotBlank()) {
                artistDisplay.putIfAbsent(key, canonicalName)
                val artistWeight = (12.0 - (idx * 1.0)).coerceAtLeast(6.0)
                artistScores[key] = (artistScores[key] ?: 0.0) + artistWeight
            }
        }

        val rankedArtists = artistScores.entries
            .filter { it.value > 0.3 }
            .sortedByDescending { it.value }
            .take(15)
            .map { (key, score) ->
                val samples = artistSamples[key].orEmpty()
                val dominantArtistLang = samples
                    .flatMap { detectLanguagesFromSong(it).entries }
                    .groupBy { it.key }
                    .mapValues { e -> e.value.sumOf { it.value } }
                    .maxByOrNull { it.value }
                    ?.key
                    ?: if (input.explicitPreferredArtists.any { ArtistIdentityNormalizer.canonicalKey(it) == key }) primaryExplicitLang else null
                RankedArtistAffinity(
                    canonicalKey = key,
                    displayName = artistDisplay[key] ?: key,
                    score = score,
                    sampleSongs = samples.distinctBy { ArtistIdentityNormalizer.canonicalTrackIdentity(it) },
                    primaryLanguage = dominantArtistLang
                )
            }

        val heavyRotation = songScoreMap.entries
            .filter { !input.dislikedSongIds.contains(it.key) && it.value >= 3.5 }
            .sortedByDescending { it.value }
            .mapNotNull { songById[it.key] }
            .distinctBy { ArtistIdentityNormalizer.canonicalTrackIdentity(it) }
            .take(18)

        val recentSeedPool = (input.history.take(8) + input.favorites.take(5))
            .filter { !input.dislikedSongIds.contains(it.id) }
            .distinctBy { ArtistIdentityNormalizer.canonicalTrackIdentity(it) }
            .take(10)

        val recentIds = input.history.take(15).map { it.id }.toSet()
        val forgottenFavorites = (input.favorites + input.playlistSongs)
            .filter {
                !input.dislikedSongIds.contains(it.id) &&
                    !recentIds.contains(it.id) &&
                    (it.addedAt == 0L || (input.nowMs - it.addedAt) >= FORGOTTEN_MIN_AGE_MS || input.favorites.size >= 8)
            }
            .distinctBy { ArtistIdentityNormalizer.canonicalTrackIdentity(it) }
            .take(16)

        val isColdStart = input.history.isEmpty() &&
            input.favorites.isEmpty() &&
            input.playlistSongs.isEmpty() &&
            input.downloads.isEmpty() &&
            input.recentSearches.isEmpty() &&
            input.explicitPreferredLanguages.isEmpty() &&
            input.explicitPreferredArtists.isEmpty()

        val sortedMoods = moodScores.entries
            .sortedByDescending { it.value }
            .map { it.key }
            .ifEmpty { listOf("Romantic Melodies", "Late Night Mix", "Feel Good Mix") }

        val interactedIds = (input.history.map { it.id } + input.favorites.map { it.id } + input.downloads.map { it.id }).toSet()

        return PersonalizedTasteProfile(
            isColdStart = isColdStart,
            topArtists = rankedArtists,
            languageProfile = LanguageAffinityProfile(languageScores.toMap()),
            explicitLanguages = input.explicitPreferredLanguages,
            explicitArtists = input.explicitPreferredArtists.map { ArtistIdentityNormalizer.canonicalDisplayName(it) }.distinct(),
            recentSeedSongs = recentSeedPool,
            heavyRotationSongs = heavyRotation,
            forgottenFavorites = forgottenFavorites,
            recentSearchQueries = searchQueries.distinct().take(6),
            preferredMoods = sortedMoods,
            dislikedSongIds = input.dislikedSongIds,
            dismissedShelfIds = input.dismissedShelfIds,
            interactedSongIds = interactedIds
        )
    }

    /**
     * Exponential recency decay factor ensuring newer listening & searches outrank stale old history.
     */
    fun computeRecencyWeight(nowMs: Long, eventTimestampMs: Long): Double {
        if (eventTimestampMs <= 0L || eventTimestampMs >= nowMs) return 1.0
        val ageMs = (nowMs - eventTimestampMs).toDouble()
        return exp(-0.693147 * (ageMs / RECENCY_HALF_LIFE_MS)).coerceIn(0.18, 1.0)
    }

    /**
     * Detects probable languages from a [Song] using explicit catalog language metadata first,
     * Unicode script, and title/album soundtrack clues rather than stereotyping artist names.
     */
    fun detectLanguagesFromSong(song: Song): Map<MusicLanguage, Double> {
        val out = mutableMapOf<MusicLanguage, Double>()
        if (song.language.isNotBlank()) {
            MusicLanguage.fromDisplayName(song.language)?.let { explicitLang ->
                out[explicitLang] = 2.4
            }
        }
        // Inspect title + album primarily so multilingual artists (e.g., A.R. Rahman, Sid Sriram)
        // classify by the actual track/soundtrack rather than a single artist bias.
        val trackText = "${song.title} ${song.album}".trim()
        detectLanguagesFromText(trackText).forEach { (lang, score) ->
            out[lang] = (out[lang] ?: 0.0) + score
        }
        return out
    }

    fun detectLanguagesFromText(rawText: String): Map<MusicLanguage, Double> {
        val out = mutableMapOf<MusicLanguage, Double>()
        val lower = rawText.lowercase()

        // 1. Unicode script signals (highest reliability)
        if (rawText.any { it in '\u0D00'..'\u0D7F' }) out[MusicLanguage.MALAYALAM] = (out[MusicLanguage.MALAYALAM] ?: 0.0) + 1.5
        if (rawText.any { it in '\u0B80'..'\u0BFF' }) out[MusicLanguage.TAMIL] = (out[MusicLanguage.TAMIL] ?: 0.0) + 1.5
        if (rawText.any { it in '\u0900'..'\u097F' }) out[MusicLanguage.HINDI] = (out[MusicLanguage.HINDI] ?: 0.0) + 1.5
        if (rawText.any { it in '\u0C00'..'\u0C7F' }) out[MusicLanguage.TELUGU] = (out[MusicLanguage.TELUGU] ?: 0.0) + 1.5
        if (rawText.any { it in '\u0C80'..'\u0CFF' }) out[MusicLanguage.KANNADA] = (out[MusicLanguage.KANNADA] ?: 0.0) + 1.5
        if (rawText.any { it in '\u0A00'..'\u0A7F' }) out[MusicLanguage.PUNJABI] = (out[MusicLanguage.PUNJABI] ?: 0.0) + 1.5
        if (rawText.any { it in '\u0980'..'\u09FF' }) out[MusicLanguage.BENGALI] = (out[MusicLanguage.BENGALI] ?: 0.0) + 1.5

        // 2. Explicit language, film/soundtrack, and Romanized lyrical keyword signals
        for ((lang, terms) in LANGUAGE_SIGNAL_TERMS) {
            val matches = terms.count { term -> lower.contains(term) }
            if (matches > 0) {
                out[lang] = (out[lang] ?: 0.0) + (0.9 * matches.coerceAtMost(2))
            }
        }

        // Fallback mild English inference if purely Latin with Western pop markers
        if (out.isEmpty() && lower.isNotBlank()) {
            if (lower.contains("english") || lower.contains("remix") || lower.contains("lofi") || lower.contains("lo-fi")) {
                out[MusicLanguage.ENGLISH] = 0.45
            }
        }

        return out
    }

    private fun detectMoodsFromText(rawText: String): List<String> {
        val lower = rawText.lowercase()
        return MOOD_KEYWORDS.entries
            .filter { (_, kws) -> kws.any { lower.contains(it) } }
            .map { it.key }
    }

    /**
     * Ranks candidate tracks against the user's [PersonalizedTasteProfile], filters disliked items,
     * deduplicates across canonical track IDs, and caps same-artist concentration for diversity.
     */
    fun rankAndDiversifyTracks(
        candidates: List<Song>,
        profile: PersonalizedTasteProfile,
        excludeCanonicalIds: Set<String> = emptySet(),
        preferredLanguage: MusicLanguage? = null,
        maxArtistRepeat: Int = 2,
        limit: Int = 18
    ): List<Song> {
        if (candidates.isEmpty()) return emptyList()

        val artistAffinityMap = profile.topArtists.associate { it.canonicalKey to it.score }
        val scored = mutableListOf<Pair<Song, Double>>()
        val seenKeys = HashSet<String>(excludeCanonicalIds)

        for ((index, song) in candidates.withIndex()) {
            if (profile.dislikedSongIds.contains(song.id)) continue
            val trackKey = ArtistIdentityNormalizer.canonicalTrackIdentity(song)
            if (!seenKeys.add(trackKey)) continue

            var score = 10.0 - (index * 0.12) // Preserve mild API relevance prior

            // Artist affinity boost
            val songArtists = ArtistIdentityNormalizer.extractArtists(song.artist)
            for (a in songArtists) {
                val aScore = artistAffinityMap[ArtistIdentityNormalizer.canonicalKey(a)] ?: 0.0
                score += aScore * 0.45
            }

            // Language alignment boost
            val langMatches = detectLanguagesFromSong(song)
            for ((lang, strength) in langMatches) {
                score += profile.languageProfile.weightFraction(lang) * 6.0 * strength
                if (preferredLanguage == lang) score += 3.5
            }

            // Mild novelty bonus for tracks the user hasn't heard yet
            if (!profile.interactedSongIds.contains(song.id)) {
                score += 1.25
            }

            // Artwork completeness slight quality preference
            if (song.artworkUrl.isNotBlank() || song.highResArtworkUrl.isNotBlank()) {
                score += 0.4
            }

            scored.add(song to score)
        }

        val sorted = scored.sortedByDescending { it.second }
        val artistCounts = mutableMapOf<String, Int>()
        val diversified = mutableListOf<Song>()
        val pickedIds = HashSet<String>()

        for ((song, _) in sorted) {
            val primaryArtist = ArtistIdentityNormalizer.extractArtists(song.artist)
                .firstOrNull()?.let { ArtistIdentityNormalizer.canonicalKey(it) }
                ?: song.artist.lowercase()

            val currentCount = artistCounts[primaryArtist] ?: 0
            if (currentCount < maxArtistRepeat) {
                artistCounts[primaryArtist] = currentCount + 1
                diversified.add(song)
                pickedIds.add(ArtistIdentityNormalizer.canonicalTrackIdentity(song))
                if (diversified.size >= limit) break
            }
        }

        // Preserve shelf viability (e.g. Artist Spotlight or small single-artist Favorites)
        // when strict diversity yields fewer than 8 tracks.
        val minimumTarget = kotlin.math.min(limit, 8)
        if (diversified.size < minimumTarget) {
            for ((song, _) in sorted) {
                if (diversified.size >= minimumTarget) break
                if (pickedIds.add(ArtistIdentityNormalizer.canonicalTrackIdentity(song))) {
                    diversified.add(song)
                }
            }
        }

        return diversified
    }
}
