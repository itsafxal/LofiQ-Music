package com.lofiq.feature.home.discovery

import com.lofiq.core.model.Song

/**
 * Output of validating and scoring candidate songs or shelves before UI presentation.
 */
data class ShelfQualityDecision(
    val accepted: Boolean,
    val validatedSongs: List<Song>,
    val averageConfidence: Double,
    val rejectionReason: String? = null
)

/**
 * Enforce music-only purity, category/language relevance, duplicate suppression,
 * and cross-shelf similarity checks before any shelf reaches HomeScreen.
 */
object RecommendationQualityGate {

    const val MIN_DISCOVERY_SHELF_SONGS = 6
    const val MIN_PERSONALIZED_SHELF_SONGS = 4
    const val MAX_SHELF_JACCARD_OVERLAP = 0.48
    const val MIN_USER_LANGUAGE_RATIO = 0.55

    private val AWKWARD_TITLE_PATTERNS = listOf(
        Regex("""(?i)\bunknown artist\b"""),
        Regex("""(?i)\byoutube music artist\b"""),
        Regex("""(?i)\b2010s highlights\b.*\b2000s\b"""),
        Regex("""(?i)\bnull\b"""),
        Regex("""^\s*$""")
    )

    fun isValidShelfTitle(title: String): Boolean {
        val trimmed = title.trim()
        if (trimmed.length < 4 || trimmed.length > 64) return false
        return AWKWARD_TITLE_PATTERNS.none { it.containsMatchIn(trimmed) }
    }

    /**
     * Filters candidates through [MusicContentClassifier], optional mood constraints,
     * user language safety rules, and [UserTasteProfiler.rankAndDiversifyTracks].
     */
    fun curateCandidates(
        candidates: List<Song>,
        profile: PersonalizedTasteProfile,
        targetLanguage: MusicLanguage? = null,
        moodTag: String? = null,
        excludeCanonicalTracks: Set<String> = emptySet(),
        allowCrossLanguage: Boolean = false,
        maxArtistRepeat: Int = 2,
        limit: Int = 18
    ): List<Song> {
        if (candidates.isEmpty()) return emptyList()

        val activeUserLanguages = buildUserAllowedLanguages(profile)

        val musicFiltered = candidates.filter { song ->
            if (profile.dislikedSongIds.contains(song.id)) return@filter false
            val classResult = MusicContentClassifier.classify(song)
            if (!classResult.isMusicTrack) return@filter false
            if (moodTag != null && !MusicContentClassifier.matchesMoodCategory(song, moodTag)) {
                return@filter false
            }

            // If user has explicit/clear regional taste and this isn't a deliberate outside discovery shelf,
            // reject tracks positively identified as an unrelated language or untagged foreign DJ/club spam.
            if (!allowCrossLanguage && activeUserLanguages.isNotEmpty()) {
                val explicitSongLang = MusicLanguage.fromDisplayName(song.language)
                if (explicitSongLang != null &&
                    !activeUserLanguages.contains(explicitSongLang) &&
                    explicitSongLang != targetLanguage
                ) {
                    return@filter false
                }
                val detected = UserTasteProfiler.detectLanguagesFromSong(song)
                if (detected.isNotEmpty()) {
                    val dominantDetected = detected.maxByOrNull { it.value }
                    if (dominantDetected != null && dominantDetected.value >= 0.85) {
                        val matchesTargetOrUser = activeUserLanguages.contains(dominantDetected.key) ||
                            (targetLanguage != null && dominantDetected.key == targetLanguage)
                        if (!matchesTargetOrUser) {
                            return@filter false
                        }
                    }
                } else if (targetLanguage != null && targetLanguage != MusicLanguage.ENGLISH) {
                    val artistLower = song.artist.lowercase()
                    if (artistLower.contains("-official") || artistLower.startsWith("dj ") || artistLower.contains(" dj ")) {
                        return@filter false
                    }
                }
            }
            true
        }

        return UserTasteProfiler.rankAndDiversifyTracks(
            candidates = musicFiltered,
            profile = profile,
            excludeCanonicalIds = excludeCanonicalTracks,
            preferredLanguage = targetLanguage,
            maxArtistRepeat = maxArtistRepeat,
            limit = limit
        )
    }

    /**
     * Final shelf gate verifying track count, title clarity, language relevance,
     * and similarity against all previously accepted session shelves.
     */
    fun evaluateShelf(
        title: String,
        songs: List<Song>,
        profile: PersonalizedTasteProfile,
        expectedLanguage: MusicLanguage? = null,
        isPersonalPriorityShelf: Boolean = false,
        allowCrossLanguage: Boolean = false,
        acceptedShelfTrackSets: List<Set<String>> = emptyList()
    ): ShelfQualityDecision {
        if (!isValidShelfTitle(title)) {
            return ShelfQualityDecision(false, emptyList(), 0.0, "invalid_title")
        }

        val classified = songs.map { it to MusicContentClassifier.classify(it) }
            .filter { it.second.isMusicTrack && !profile.dislikedSongIds.contains(it.first.id) }
            .distinctBy { ArtistIdentityNormalizer.canonicalTrackIdentity(it.first) }

        val validSongs = classified.map { it.first }
        val minRequired = if (isPersonalPriorityShelf) MIN_PERSONALIZED_SHELF_SONGS else MIN_DISCOVERY_SHELF_SONGS
        if (validSongs.size < minRequired) {
            return ShelfQualityDecision(false, emptyList(), 0.0, "insufficient_valid_music_tracks")
        }

        // Language appropriateness check for user discovery shelves
        if (!allowCrossLanguage && !isPersonalPriorityShelf) {
            val userAllowed = buildUserAllowedLanguages(profile)
            if (expectedLanguage != null && userAllowed.isNotEmpty() && expectedLanguage !in userAllowed) {
                return ShelfQualityDecision(false, emptyList(), 0.0, "unrelated_expected_language:$expectedLanguage")
            }
            val effectiveTargetLanguages = if (expectedLanguage != null) {
                setOf(expectedLanguage)
            } else {
                userAllowed
            }
            if (effectiveTargetLanguages.isNotEmpty()) {
                var classifiedLangCount = 0
                var matchingLangCount = 0
                for (song in validSongs) {
                    val detected = UserTasteProfiler.detectLanguagesFromSong(song)
                    val topLang = detected.maxByOrNull { it.value }
                    if (topLang != null && topLang.value >= 0.9) {
                        classifiedLangCount++
                        if (effectiveTargetLanguages.contains(topLang.key)) {
                            matchingLangCount++
                        }
                    }
                }
                if (classifiedLangCount >= 3) {
                    val ratio = matchingLangCount.toDouble() / classifiedLangCount.toDouble()
                    if (ratio < MIN_USER_LANGUAGE_RATIO) {
                        return ShelfQualityDecision(false, emptyList(), 0.0, "unrelated_language_ratio:$ratio")
                    }
                }
            }
        }

        // Duplicate / high-overlap shelf rejection using canonical track fingerprints
        if (!isPersonalPriorityShelf && acceptedShelfTrackSets.isNotEmpty()) {
            val currentIds = validSongs.map { ArtistIdentityNormalizer.canonicalTrackIdentity(it) }.toSet()
            for (prevIds in acceptedShelfTrackSets) {
                if (prevIds.isEmpty()) continue
                val overlap = currentIds.count { it in prevIds }
                val denom = kotlin.math.min(currentIds.size, prevIds.size).coerceAtLeast(1)
                val overlapRatio = overlap.toDouble() / denom.toDouble()
                if (overlapRatio > MAX_SHELF_JACCARD_OVERLAP) {
                    return ShelfQualityDecision(false, emptyList(), 0.0, "duplicate_shelf_overlap:$overlapRatio")
                }
            }
        }

        val avgConfidence = classified.map { it.second.confidence }.average()
        return ShelfQualityDecision(
            accepted = true,
            validatedSongs = validSongs,
            averageConfidence = avgConfidence,
            rejectionReason = null
        )
    }

    fun buildUserAllowedLanguages(profile: PersonalizedTasteProfile): Set<MusicLanguage> {
        val result = linkedSetOf<MusicLanguage>()
        result.addAll(profile.explicitLanguages)
        if (profile.explicitLanguages.isEmpty()) {
            result.addAll(profile.languageProfile.significantLanguages())
        } else {
            // Also permit languages clearly established by real listening (>= 22% of affinity)
            profile.languageProfile.orderedLanguages.forEach { lang ->
                if (profile.languageProfile.weightFraction(lang) >= 0.22) {
                    result.add(lang)
                }
            }
        }
        return result
    }
}
