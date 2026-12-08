package com.lofiq.feature.home.discovery

import com.lofiq.core.model.Song
import com.lofiq.resolver.core.TrackIdentityMatcher

/**
 * Result of classifying a candidate track for automatic HomeScreen music recommendations.
 */
data class MusicClassificationResult(
    val isMusicTrack: Boolean,
    val confidence: Double,
    val reason: String
)

/**
 * Multi-signal content validation layer preventing environmental audio, white noise, ASMR,
 * podcasts, interviews, trailers, and non-musical videos from entering music recommendations
 * while preserving legitimate songs containing ambiguous words like "rain" or "sleep".
 *
 * Applies strictly to automatic HomeScreen curation — manual Search remains unrestricted.
 */
object MusicContentClassifier {

    private val BGM_AND_SCORE_PHRASES = listOf(
        "background score", "original score", "original background score", "background music",
        "theme music", "theme track", "title theme", "announcement theme", "official announcement",
        "teaser theme", "trailer theme", "trailer score", "promo theme", "promotional theme",
        "first look theme", "glimpse theme", "motion poster", "hero theme", "villain theme",
        "character theme", "bgm theme", "bgm suite", "score suite", "instrumental theme",
        "score theme", "opening theme", "ending theme", "ost theme", "ost score",
        "film score", "movie score", "soundtrack suite", "intro bgm", "mass bgm"
    )

    private val INSTRUMENTAL_ONLY_PHRASES = listOf(
        "no vocals", "without vocals", "instrumental version", "instrumental cover",
        "karaoke version", "karaoke track", "karaoke with lyrics", "backing track",
        "minus one", "minus 1", "tune only", "only tune", "music only", "only music",
        "flute tune", "piano tune", "violin tune", "guitar tune", "sax tune",
        "flute version", "piano version", "violin version", "guitar version",
        "flute cover", "piano cover", "violin cover", "guitar cover", "saxophone cover",
        "veena cover", "sitar cover", "harmonica cover", "orchestral cover",
        "whistle theme", "whistle version", "ringtone", "caller tune", "hello tune",
        "solo piano", "solo flute", "solo violin", "solo guitar"
    )

    private val BGM_WORD_REGEX = Regex("""(?i)\b(?:b\.g\.m|bgm)\b""")
    private val INSTRUMENTAL_WORD_REGEX = Regex("""(?i)\b(?:instrumental|karaoke)\b""")
    private val NON_VOCAL_INSTRUMENT_PARENTHETICAL_REGEX = Regex(
        """(?i)(?:\(|\[|[-–—|]\s*)(?:flute|piano|violin|saxophone|veena|sitar|harmonica|orchestral)(?:\s+(?:version|cover|tune|instrumental|solo))?\s*(?:\)|\]|$)"""
    )

    private val HARD_NON_MUSIC_PHRASES = listOf(
        "rain sounds", "heavy rain", "thunderstorm", "thunder and rain", "rain on window",
        "rain on roof", "rain ambience", "rain for sleep", "rain falling", "pouring rain sound",
        "nature sounds", "forest sounds", "ocean waves", "sea waves", "waterfall sounds",
        "river sounds", "wind sounds", "campfire crackling", "fireplace sounds", "birds chirping",
        "crickets chirping", "night sounds", "background noise", "ambient noise",
        "white noise", "brown noise", "pink noise", "green noise", "fan sound", "fan noise",
        "asmr", "tingles", "binaural beats", "solfeggio", "432hz healing", "528hz frequency",
        "healing frequency", "sleep aid", "deep sleep sounds", "sleeping baby",
        "guided meditation", "breathing exercise", "yoga nidra",
        "full podcast", "podcast episode", "full interview", "audiobook", "audio book",
        "official trailer", "teaser trailer", "movie trailer", "news bulletin",
        "reaction video", "unboxing", "gameplay", "walkthrough", "coding tutorial",
        "spoken word", "standup comedy", "comedy sketch", "full speech", "lecture",
        "audio jukebox", "video jukebox", "jukebox", "nonstop mix", "non-stop mix",
        "full album audio", "movie dialogue", "dialogue promo", "teaser promo"
    )

    private val TRAILING_THEME_REGEX = Regex(
        """(?i)(?:\(|\[|[-–—:]\s*|\s+)theme\s*(?:\)|\]|$)"""
    )

    private val VOCAL_SONG_EVIDENCE_REGEX = Regex(
        """(?i)\b(song|songs|vocal|vocals|lyrical|lyrics|singer|duet|feat\.?|ft\.?|featuring|rap|hip[\s-]?hop|unplugged)\b"""
    )

    private val SINGLE_AMBIGUOUS_AMBIENT_TITLE_REGEX = Regex(
        """^(rain|heavy rain|rainy night|thunder|ocean|waterfall|sleep|silence|meditation|forest|white noise)$"""
    )

    private val AMBIENT_UPLOADER_KEYWORDS = listOf(
        "rainy mood", "nature sound", "naturalsound", "sleep sound", "whitenoise",
        "asmr", "relaxing sound", "ambience", "meditation music", "calm sleep",
        "thunderstorm", "podcast", "news", "trailers", "clips"
    )

    private val LONG_SLEEP_OR_AMBIENCE_TERMS = listOf(
        "hours", "hour", "1hr", "2hr", "3hr", "8hr", "10hr", "nonstop loop",
        "sleep", "study ambience", "ambience", "meditation", "soundscape", "nature"
    )

    private val MUSICAL_EVIDENCE_TERMS = listOf(
        "official audio", "official video", "lyrical", "song", "melody", "acoustic",
        "unplugged", "ost", "soundtrack", "from \"", "album", "single",
        "duet", "feat", "ft.", "remix", "lofi", "lo-fi"
    )

    private val NON_RELAXED_OR_LOUD_TERMS = listOf(
        "kuthu", "item song", "dj remix", "bass boosted", "workout", "gym", "mass banger", "party anthem"
    )

    /**
     * Evaluates whether [song] is a legitimate musical track safe for automatic recommendations.
     */
    fun classify(song: Song): MusicClassificationResult {
        val title = song.title.trim()
        val artist = song.artist.trim()
        val album = song.album.trim()

        if (title.isBlank() || song.id.isBlank()) {
            return MusicClassificationResult(false, 0.0, "blank_title_or_id")
        }

        val combined = "$title $artist $album".lowercase()
        val lowerTitle = title.lowercase()
        val lowerArtist = artist.lowercase()

        // 1a. Explicit non-vocal BGM, score suites, or promotional themes
        val matchedBgmPhrase = BGM_AND_SCORE_PHRASES.firstOrNull { combined.contains(it) }
        if (matchedBgmPhrase != null) {
            return MusicClassificationResult(false, 0.05, "bgm_score:$matchedBgmPhrase")
        }
        if (BGM_WORD_REGEX.containsMatchIn(lowerTitle) ||
            (TRAILING_THEME_REGEX.containsMatchIn(lowerTitle) && !VOCAL_SONG_EVIDENCE_REGEX.containsMatchIn(combined))
        ) {
            return MusicClassificationResult(false, 0.08, "bgm_score:theme_or_bgm")
        }

        // 1b. Explicit instrumental-only, tune-only, karaoke, ringtone, or solo instrument covers
        val matchedInstrumentalPhrase = INSTRUMENTAL_ONLY_PHRASES.firstOrNull { combined.contains(it) }
        if (matchedInstrumentalPhrase != null) {
            return MusicClassificationResult(false, 0.06, "instrumental_only:$matchedInstrumentalPhrase")
        }
        if (INSTRUMENTAL_WORD_REGEX.containsMatchIn(combined) ||
            NON_VOCAL_INSTRUMENT_PARENTHETICAL_REGEX.containsMatchIn(lowerTitle)
        ) {
            return MusicClassificationResult(false, 0.09, "instrumental_only:marker")
        }

        // 1c. Explicit non-musical audio / environmental soundscape / podcast / trailer / jukebox phrases
        val matchedHardPhrase = HARD_NON_MUSIC_PHRASES.firstOrNull { combined.contains(it) }
        if (matchedHardPhrase != null) {
            return MusicClassificationResult(false, 0.05, "excluded_phrase:$matchedHardPhrase")
        }

        // 2. Non-musical karaoke/BGM/announcement-theme/tutorial filters already defined in resolver
        if (TrackIdentityMatcher.isKaraokeOrIncompatibleTrack(title, artist)) {
            return MusicClassificationResult(false, 0.1, "karaoke_or_incompatible")
        }

        // 3. Ambient uploader / noise channel keywords unless backed by a licensed music catalog
        val isLicensedCatalog = song.providerId.equals("jiosaavn", ignoreCase = true) ||
            song.providerId.equals("spotify", ignoreCase = true) ||
            song.providerId.equals("local", ignoreCase = true) ||
            song.providerId.equals("local_download", ignoreCase = true)
        val hasTrustedChannel = TrackIdentityMatcher.TrustedMusicChannels.isTrustedChannel(artist) ||
            lowerArtist.endsWith("- topic")

        if (!isLicensedCatalog && !hasTrustedChannel &&
            AMBIENT_UPLOADER_KEYWORDS.any { lowerArtist.contains(it) }
        ) {
            return MusicClassificationResult(false, 0.08, "ambient_or_non_music_uploader")
        }

        // 4. Duration heuristics: reject ultra-short clips (<35s) & multi-minute ambience loops (>18m)
        if (song.durationSeconds in 1L..34L) {
            return MusicClassificationResult(false, 0.15, "duration_too_short")
        }
        if (song.durationSeconds > 1080L) {
            if (!isLicensedCatalog && LONG_SLEEP_OR_AMBIENCE_TERMS.any { combined.contains(it) }) {
                return MusicClassificationResult(false, 0.12, "long_ambient_loop")
            }
            if (song.durationSeconds > 1500L) {
                return MusicClassificationResult(false, 0.15, "excessive_duration_non_track")
            }
        }

        // 5. Standalone nature-word title check without real musical backing (e.g., title == "Rain",
        //    "Thunder & Rain" uploaded by unknown generic channel without album or music metadata)
        val isSingleAmbiguousTitle = lowerTitle.matches(SINGLE_AMBIGUOUS_AMBIENT_TITLE_REGEX)
        val hasRealArtist = ArtistIdentityNormalizer.extractArtists(artist).isNotEmpty() &&
            !lowerArtist.contains("youtube music artist") &&
            !lowerArtist.contains("unknown")
        val hasAlbum = album.isNotBlank() && !album.equals(title, ignoreCase = true)
        val hasMusicTerms = MUSICAL_EVIDENCE_TERMS.any { combined.contains(it) }

        if (isSingleAmbiguousTitle && !isLicensedCatalog && !hasTrustedChannel && !hasAlbum && !hasMusicTerms) {
            return MusicClassificationResult(false, 0.2, "unverified_ambiguous_ambient_title")
        }

        // 6. Compute confidence score across verified music signals
        var confidence = 0.45
        if (isLicensedCatalog) confidence += 0.35
        if (hasTrustedChannel) confidence += 0.25
        if (hasAlbum) confidence += 0.15
        if (hasRealArtist) confidence += 0.15
        if (song.durationSeconds in 75L..540L) confidence += 0.10
        if (hasMusicTerms) confidence += 0.08

        val clamped = confidence.coerceIn(0.0, 1.0)
        return MusicClassificationResult(
            isMusicTrack = clamped >= 0.50,
            confidence = clamped,
            reason = if (clamped >= 0.50) "verified_music" else "low_music_confidence"
        )
    }

    /**
     * Validates that [song] fits a curated mood shelf semantically without letting ambient noise
     * or starkly contrasting genres (e.g. loud workout/kuthu bangers inside Relaxing Music) pass.
     */
    fun matchesMoodCategory(song: Song, moodTitleOrCategory: String): Boolean {
        val base = classify(song)
        if (!base.isMusicTrack) return false

        val moodLower = moodTitleOrCategory.lowercase()
        val songLower = "${song.title} ${song.album} ${song.artist}".lowercase()

        return when {
            moodLower.contains("rain") || moodLower.contains("monsoon") ||
                moodLower.contains("relax") || moodLower.contains("chill") ||
                moodLower.contains("night") || moodLower.contains("peace") -> {
                !NON_RELAXED_OR_LOUD_TERMS.any { songLower.contains(it) }
            }
            moodLower.contains("rap") || moodLower.contains("hip") -> {
                !songLower.contains("lullaby") && !songLower.contains("meditation") && !songLower.contains("devotional")
            }
            moodLower.contains("workout") || moodLower.contains("party") || moodLower.contains("energetic") -> {
                !songLower.contains("sleep") && !songLower.contains("lullaby") && !songLower.contains("sad melody")
            }
            else -> true
        }
    }
}
