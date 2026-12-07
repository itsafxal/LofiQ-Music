package com.lofiq.feature.home.discovery

import com.lofiq.core.model.Song
import com.lofiq.resolver.core.TrackIdentityMatcher

/**
 * Pure JVM-testable helper governing independent progressive pagination inside
 * HomeScreen categories (`Best of Anirudh`, `Your Mix`, mood/regional shelves, etc.).
 *
 * Ensures:
 * - No fixed total-track cap across genuine continuation pages
 * - Strict preservation of music purity, artist identity (`artistFocus`), mood & language
 * - Canonical deduplication against tracks already visible in that shelf
 * - Clean query-variant fallback only when primary cursor pages exhaust, terminating honestly
 *   instead of looping duplicate content when no new matching tracks exist
 */
object ShelfPaginationHelper {

    data class ShelfPaginationState(
        val shelfId: String,
        val cacheKey: String,
        val baseQuery: String,
        val type: DiscoveryShelfType,
        val language: MusicLanguage? = null,
        val artistFocus: String? = null,
        val seedVideoId: String? = null,
        val moodTag: String? = null,
        val nextJioSaavnPage: Int? = 2,
        val nextYoutubeContinuation: String? = null,
        val queryVariantIndex: Int = 0,
        val loadedPages: Int = 1,
        val consecutiveEmptyPages: Int = 0,
        val isLoadingMore: Boolean = false,
        val hasMore: Boolean = true,
        val errorMessage: String? = null
    )

    fun buildQueryVariants(
        baseQuery: String,
        type: DiscoveryShelfType,
        artistFocus: String?,
        language: MusicLanguage?,
        moodTag: String?
    ): List<String> {
        val cleanedBase = baseQuery.trim()
        val variants = LinkedHashSet<String>()
        if (cleanedBase.isNotBlank()) variants.add(cleanedBase)

        when {
            !artistFocus.isNullOrBlank() -> {
                val langPrefix = language?.searchPrefix?.let { "$it " }.orEmpty()
                variants.add("$artistFocus ${langPrefix}top hit songs official audio".trim())
                variants.add("$artistFocus melody songs official audio")
                variants.add("$artistFocus latest soundtrack songs")
                variants.add("$artistFocus best tracks all time")
                variants.add("$artistFocus duets collaborations songs")
            }
            type == DiscoveryShelfType.BASED_ON_SONG -> {
                val langPrefix = language?.searchPrefix?.let { "$it " }.orEmpty()
                if (cleanedBase.isNotBlank()) {
                    variants.add("$cleanedBase similar tracks")
                }
                variants.add("${langPrefix}melody film hit songs official audio".trim())
                variants.add("${langPrefix}popular acoustic hit songs".trim())
            }
            !moodTag.isNullOrBlank() -> {
                val langPrefix = language?.searchPrefix ?: ""
                variants.add("$langPrefix $moodTag latest hits official audio".trim())
                variants.add("$langPrefix $moodTag evergreen film songs".trim())
                variants.add("$langPrefix $moodTag independent songs".trim())
            }
            language != null -> {
                val p = language.searchPrefix
                variants.add("$p superhit film songs official audio")
                variants.add("$p evergreen melody hit songs")
                variants.add("$p popular soundtrack tracks")
                variants.add("$p independent music songs")
            }
        }
        return variants.toList()
    }

    /**
     * Filters newly paginated tracks so they strictly belong to this shelf's music,
     * language, artist focus, and mood rules while never duplicating already-present songs.
     */
    fun filterAppendedCandidates(
        candidates: List<Song>,
        alreadyPresentSongs: List<Song>,
        profile: PersonalizedTasteProfile,
        dislikedSongIds: Set<String>,
        targetLanguage: MusicLanguage? = null,
        artistFocus: String? = null,
        moodTag: String? = null
    ): List<Song> {
        if (candidates.isEmpty()) return emptyList()

        val seenIdentities = alreadyPresentSongs
            .mapTo(HashSet()) { ArtistIdentityNormalizer.canonicalTrackIdentity(it) }
        val seenIds = alreadyPresentSongs.mapTo(HashSet()) { it.id }

        val targetArtistKey = artistFocus?.let { ArtistIdentityNormalizer.canonicalKey(it) }.orEmpty()
        val allowedLanguages = RecommendationQualityGate.buildUserAllowedLanguages(profile)

        val accepted = mutableListOf<Song>()
        for (song in candidates) {
            if (song.id in seenIds || dislikedSongIds.contains(song.id)) continue
            if (!MusicContentClassifier.classify(song).isMusicTrack) continue
            if (TrackIdentityMatcher.isKaraokeOrIncompatibleTrack(song.title, song.artist)) continue

            if (!moodTag.isNullOrBlank() && !MusicContentClassifier.matchesMoodCategory(song, moodTag)) {
                continue
            }

            if (targetArtistKey.isNotBlank()) {
                val songArtistKeys = ArtistIdentityNormalizer.extractArtists(song.artist)
                    .map { ArtistIdentityNormalizer.canonicalKey(it) }
                val matchesArtist = songArtistKeys.any {
                    it == targetArtistKey ||
                        (targetArtistKey.length >= 4 && (it.contains(targetArtistKey) || targetArtistKey.contains(it)))
                } || ArtistIdentityNormalizer.canonicalKey(song.title).contains(targetArtistKey)
                if (!matchesArtist) continue
            }

            if (targetLanguage != null) {
                val explicitLang = MusicLanguage.fromDisplayName(song.language)
                if (explicitLang != null && explicitLang != targetLanguage) continue
                val scores = UserTasteProfiler.detectLanguagesFromSong(song)
                if (scores.isNotEmpty()) {
                    val dominantScore = scores.values.maxOrNull() ?: 0.0
                    val targetScore = scores[targetLanguage] ?: 0.0
                    val topLang = scores.maxByOrNull { it.value }?.key
                    if (targetScore < dominantScore * 0.65 && topLang !in allowedLanguages) {
                        continue
                    }
                } else if (targetLanguage != MusicLanguage.ENGLISH) {
                    val artistLower = song.artist.lowercase()
                    if (artistLower.contains("-official") || artistLower.startsWith("dj ") || artistLower.contains(" dj ")) {
                        continue
                    }
                }
            }

            val canonicalTrack = ArtistIdentityNormalizer.canonicalTrackIdentity(song)
            if (!seenIdentities.add(canonicalTrack)) continue
            seenIds.add(song.id)
            accepted += song
        }

        return accepted
    }
}
