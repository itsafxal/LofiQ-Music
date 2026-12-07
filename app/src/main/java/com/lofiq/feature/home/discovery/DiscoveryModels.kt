package com.lofiq.feature.home.discovery

import com.lofiq.core.model.RecentSearchItem
import com.lofiq.core.model.Song

/**
 * Behavioral playback/feedback event persisted locally to adapt HomeScreen recommendations
 * without altering core audio playback.
 */
@kotlinx.serialization.Serializable
data class TrackInteractionSignal(
    val songId: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val playCompleted: Boolean = false,
    val repeatedPlay: Boolean = false,
    val earlySkip: Boolean = false,
    val timestampMs: Long = System.currentTimeMillis()
)

/**
 * Supported discovery languages scored from metadata, script, catalog & search signals.
 */
enum class MusicLanguage(
    val displayName: String,
    val nativeName: String,
    val searchPrefix: String
) {
    MALAYALAM("Malayalam", "മലയാളം", "Malayalam"),
    TAMIL("Tamil", "தமிழ்", "Tamil"),
    HINDI("Hindi", "हिन्दी", "Hindi"),
    ENGLISH("English", "English", "English"),
    TELUGU("Telugu", "తెలుగు", "Telugu"),
    KANNADA("Kannada", "ಕನ್ನಡ", "Kannada"),
    PUNJABI("Punjabi", "ਪੰਜਾਬੀ", "Punjabi"),
    BENGALI("Bengali", "বাংলা", "Bengali"),
    MARATHI("Marathi", "मराठी", "Marathi");

    companion object {
        fun fromDisplayName(raw: String): MusicLanguage? {
            return entries.firstOrNull {
                it.displayName.equals(raw.trim(), ignoreCase = true) ||
                    it.nativeName.equals(raw.trim(), ignoreCase = true)
            }
        }
    }
}

/**
 * Ranked artist affinity computed from liked tracks, weighted recent plays, searches & playlists.
 */
data class RankedArtistAffinity(
    val canonicalKey: String,
    val displayName: String,
    val score: Double,
    val sampleSongs: List<Song> = emptyList(),
    val primaryLanguage: MusicLanguage? = null
)

/**
 * Ranked language affinity distribution (supports multilingual users smoothly).
 */
data class LanguageAffinityProfile(
    val scores: Map<MusicLanguage, Double> = emptyMap()
) {
    val orderedLanguages: List<MusicLanguage>
        get() = scores.entries
            .sortedByDescending { it.value }
            .map { it.key }

    val dominantLanguage: MusicLanguage?
        get() = orderedLanguages.firstOrNull()

    val secondaryLanguages: List<MusicLanguage>
        get() = orderedLanguages.drop(1)

    fun weightFraction(language: MusicLanguage): Double {
        val total = scores.values.sum().coerceAtLeast(1e-6)
        return (scores[language] ?: 0.0) / total
    }

    fun significantLanguages(minFraction: Double = 0.14): List<MusicLanguage> {
        return orderedLanguages.filter { weightFraction(it) >= minFraction }
    }
}

/**
 * Complete personalized taste snapshot derived cleanly from on-device user signals.
 */
data class PersonalizedTasteProfile(
    val isColdStart: Boolean = true,
    val topArtists: List<RankedArtistAffinity> = emptyList(),
    val languageProfile: LanguageAffinityProfile = LanguageAffinityProfile(),
    val explicitLanguages: List<MusicLanguage> = emptyList(),
    val explicitArtists: List<String> = emptyList(),
    val recentSeedSongs: List<Song> = emptyList(),
    val heavyRotationSongs: List<Song> = emptyList(),
    val forgottenFavorites: List<Song> = emptyList(),
    val recentSearchQueries: List<String> = emptyList(),
    val preferredMoods: List<String> = emptyList(),
    val dislikedSongIds: Set<String> = emptySet(),
    val dismissedShelfIds: Set<String> = emptySet(),
    val interactedSongIds: Set<String> = emptySet()
)

/**
 * Bundle of raw local user signals passed into [UserTasteProfiler].
 */
data class TasteSignalInput(
    val history: List<Song> = emptyList(),
    val favorites: List<Song> = emptyList(),
    val playlistSongs: List<Song> = emptyList(),
    val downloads: List<Song> = emptyList(),
    val recentSearches: List<RecentSearchItem> = emptyList(),
    val interactions: List<TrackInteractionSignal> = emptyList(),
    val explicitPreferredLanguages: List<MusicLanguage> = emptyList(),
    val explicitPreferredArtists: List<String> = emptyList(),
    val dislikedSongIds: Set<String> = emptySet(),
    val dismissedShelfIds: Set<String> = emptySet(),
    val nowMs: Long = System.currentTimeMillis()
)

/**
 * Dynamic shelf archetype used for category diversity, freshness TTLs, and layout matching.
 */
enum class DiscoveryShelfType {
    QUICK_PICKS,
    RECENTLY_PLAYED,
    HEAVY_ROTATION,
    FORGOTTEN_FAVORITES,
    BASED_ON_SONG,
    ARTIST_SPOTLIGHT,
    MORE_FROM_ARTIST,
    ARTISTS_YOU_LOVE,
    LANGUAGE_MIX,
    LANGUAGE_NEW_RELEASES,
    TRENDING_PREFERRED,
    DISCOVER_NEW,
    MOOD_MIX,
    BECAUSE_YOU_SEARCHED,
    ACCOUNT_MIX,
    COLD_START_FEATURED
}

/**
 * Planned dynamic recommendation section query specification executed asynchronously per batch.
 */
data class PlannedShelfSpec(
    val cacheKey: String,
    val shelfId: String,
    val title: String,
    val subtitle: String,
    val type: DiscoveryShelfType,
    val query: String,
    val limit: Int = 18,
    val language: MusicLanguage? = null,
    val seedVideoId: String? = null,
    val artistFocus: String? = null,
    val ttlMs: Long = DEFAULT_PERSONALIZED_TTL_MS,
    val preferredRank: Int = 0
) {
    companion object {
        const val TRENDING_TTL_MS = 4L * 60L * 60L * 1000L       // 4 hours
        const val NEW_RELEASES_TTL_MS = 6L * 60L * 60L * 1000L   // 6 hours
        const val DEFAULT_PERSONALIZED_TTL_MS = 8L * 60L * 60L * 1000L // 8 hours
        const val EVERGREEN_MOOD_TTL_MS = 14L * 60L * 60L * 1000L // 14 hours
    }
}
