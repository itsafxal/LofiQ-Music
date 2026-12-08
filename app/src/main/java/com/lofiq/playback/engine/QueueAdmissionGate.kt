package com.lofiq.playback.engine

import com.lofiq.core.common.LofiQLogger
import com.lofiq.core.model.QueueSourceType
import com.lofiq.core.model.Song
import com.lofiq.feature.home.discovery.ArtistIdentityNormalizer
import com.lofiq.feature.home.discovery.MusicContentClassifier
import com.lofiq.feature.home.discovery.MusicLanguage as DiscoveryLanguage
import java.util.Locale

enum class LanguageConfidence {
    CONFIRMED_METADATA,
    CONFIRMED_SONG_EVIDENCE,
    UNKNOWN
}

data class SongLanguageEvidence(
    val language: DiscoveryLanguage?,
    val confidence: LanguageConfidence,
    val scores: Map<DiscoveryLanguage, Double> = emptyMap(),
    val reason: String = ""
)

enum class QueueAdmissionCode {
    ACCEPT_CONTEXT_COMPATIBLE,
    REJECT_LANGUAGE_MISMATCH,
    REJECT_UNKNOWN_LANGUAGE,
    REJECT_BGM,
    REJECT_INSTRUMENTAL,
    REJECT_NON_MUSIC,
    REJECT_DUPLICATE,
    REJECT_STALE_SESSION,
    REJECT_MOOD_MISMATCH,
    REJECT_DISLIKED,
    REJECT_RECORDING_MISMATCH
}

data class QueueAdmissionDecision(
    val admitted: Boolean,
    val code: QueueAdmissionCode,
    val reason: String,
    val resolvedLanguage: DiscoveryLanguage? = null,
    val languageConfidence: LanguageConfidence = LanguageConfidence.UNKNOWN
)

data class QueueDiagnosticEntry(
    val timestampMs: Long,
    val source: String,
    val seedTitle: String,
    val lockedLanguage: String?,
    val lockedMood: String,
    val candidateId: String,
    val candidateTitle: String,
    val candidateLanguage: String,
    val code: QueueAdmissionCode,
    val reason: String
)

/**
 * Mandatory centralized gatekeeper for every automatic queue, Smart Autoplay, Radio,
 * continuation, fallback, and snapshot restoration entry.
 *
 * Enforces:
 * - Non-vocal BGM, instrumental, karaoke, and non-music exclusion
 * - Strict song-level language lock (never guessing language from artist names or relaxing on small pools)
 * - Mood compatibility against the active session anchor
 * - Canonical & multi-credit duplicate prevention
 */
object QueueAdmissionGate {

    private const val MAX_DIAGNOSTIC_ENTRIES = 160
    private val diagnosticLock = Any()
    private val diagnosticEntries = ArrayDeque<QueueDiagnosticEntry>(MAX_DIAGNOSTIC_ENTRIES)

    private val EXPLICIT_LANGUAGE_TITLE_WORDS: Map<DiscoveryLanguage, Set<String>> = mapOf(
        DiscoveryLanguage.MALAYALAM to setOf("malayalam", "mollywood", "malayali"),
        DiscoveryLanguage.TAMIL to setOf("tamil", "tamizh", "kollywood"),
        DiscoveryLanguage.HINDI to setOf("hindi", "bollywood", "hindustani"),
        DiscoveryLanguage.TELUGU to setOf("telugu", "tollywood"),
        DiscoveryLanguage.KANNADA to setOf("kannada", "sandalwood"),
        DiscoveryLanguage.PUNJABI to setOf("punjabi", "bhangra"),
        DiscoveryLanguage.BENGALI to setOf("bengali", "bangla"),
        DiscoveryLanguage.MARATHI to setOf("marathi"),
        DiscoveryLanguage.ENGLISH to setOf("english")
    )

    // Strict word/phrase song-level evidence markers in Romanized title/album ONLY.
    // Deliberately avoids ambiguous cross-language film words ("ishq", "uyire", "leo", "vikram", "arm")
    // and never guesses language from artist/composer names alone.
    private val SONG_EVIDENCE_PHRASES: Map<DiscoveryLanguage, List<String>> = mapOf(
        DiscoveryLanguage.MALAYALAM to listOf(
            "ishq malayalam", "manjummel boys", "aavesham", "premalu", "hridayam",
            "kumbalangi nights", "bangalore days", "varshangalkku shesham",
            "neelakasham pachakadal", "parayuvaan", "pavizha mazha", "jeevamshamayi",
            "aaradhike", "theruvukal", "malare", "entammede jimmikki", "jimmikki kammal",
            "darshana", "illuminati", "kudukku", "pranayam", "mizhi", "ormakal",
            "vaathilil", "neermizhi", "poovayi", "kilivaathil", "mazhaneer", "karale",
            "mazha", "kannoram", "thanneermathan", "neermathalam", "chempoove"
        ),
        DiscoveryLanguage.TAMIL to listOf(
            "alaipayuthey", "munbe vaa", "vaseegara", "nenjukkul", "ennavale", "hosanna",
            "thangamey", "vaathi coming", "marakkuma", "arabic kuthu", "naa ready",
            "kannazhaga", "kanmani anbodu", "po nee po", "rowdy baby", "kaattu payale",
            "maruvaarthai", "ennai kollathey", "kaadhal", "kadhal", "kuthu", "anbe",
            "96 movie", "96 tamil", "vinnaithaandi varuvaaya"
        ),
        DiscoveryLanguage.HINDI to listOf(
            "tum hi ho", "aashiqui 2", "kesariya", "channa mereya", "agar tum saath ho",
            "raataan lambiyan", "apna bana le", "ve kamleya", "o maahi", "chaleya",
            "kabira", "kun faya kun", "kal ho naa ho", "pehla nasha", "badtameez dil",
            "tujhe dekha", "shayad", "mohabbat", "pyaar", "zindagi", "dilbar",
            "rockstar", "tamasha", "brahmastra", "ae dil hai mushkil", "yjhd"
        ),
        DiscoveryLanguage.TELUGU to listOf(
            "samajavaragamana", "butta bomma", "oo antava", "srivalli",
            "ala vaikunthapurramuloo", "sita ramam", "hi nanna", "saami saami",
            "inthandham", "kurchi madathapetti", "pushpa", "devara", "kalki 2898"
        ),
        DiscoveryLanguage.KANNADA to listOf(
            "belageddu", "singara siriye", "varaha roopam", "sapta sagaradaache",
            "kantara", "kgf", "mungaru male", "rajakumara"
        ),
        DiscoveryLanguage.PUNJABI to listOf(
            "295", "sidhu moose wala", "excuses", "brown munde", "softly",
            "tauba tauba", "lover diljit", "hass hass", "g.o.a.t", "patiala peg"
        ),
        DiscoveryLanguage.BENGALI to listOf(
            "rabindra sangeet", "moner manush", "boishakh", "amake amar moto"
        ),
        DiscoveryLanguage.MARATHI to listOf(
            "zingaat", "sairat", "yad lagla", "natrang", "ved tuze"
        )
    )

    private val SPECIAL_CONTENT_ALLOW_REGEX = Regex(
        """(?i)\b(?:bgm|b\.g\.m|background\s+(?:score|music)|original\s+score|instrumental|karaoke|theme\s+(?:music|track|score)|soundtrack\s+suite)\b"""
    )

    private val NON_VOCAL_JUNK_WORDS = listOf(
        "karaoke", "ringtone", "whatsapp status", "status video", "dialogue", "trailer",
        "teaser", "movie scene", "interview", "podcast", "audiobook", "asmr", "white noise",
        "brown noise", "rain sounds", "heavy rain", "thunderstorm", "8d audio", "slowed + reverb",
        "slowed and reverb", "reaction", "tutorial", "making video", "making of", "jukebox",
        "nonstop", "non-stop mix", "audio launch", "success meet", "promo", "announcement theme"
    )

    fun isExplicitSpecialContentSeed(song: Song): Boolean {
        val text = "${song.title} ${song.album}"
        return SPECIAL_CONTENT_ALLOW_REGEX.containsMatchIn(text) ||
            TRAILING_SPECIAL_THEME_REGEX.containsMatchIn(song.title)
    }

    private val TRAILING_SPECIAL_THEME_REGEX = Regex(
        """(?i)(?:\(|\[|[-–—:]\s*|\s+)theme\s*(?:\)|\]|$)"""
    )

    /**
     * Extracts song-level language evidence strictly from structured catalog language metadata,
     * regional Unicode scripts, explicit language tags in title/album, and unambiguous Romanized
     * song/film clues. Never infers song language from artist/composer names or user preferences.
     */
    fun extractSongLanguageEvidence(
        song: Song,
        verifiedCatalogLanguage: DiscoveryLanguage? = null
    ): SongLanguageEvidence {
        val scores = LinkedHashMap<DiscoveryLanguage, Double>()

        if (verifiedCatalogLanguage != null) {
            scores[verifiedCatalogLanguage] = 4.0
            return SongLanguageEvidence(
                language = verifiedCatalogLanguage,
                confidence = LanguageConfidence.CONFIRMED_METADATA,
                scores = scores,
                reason = "verified_catalog:${verifiedCatalogLanguage.displayName}"
            )
        }

        val rawLang = song.language.trim()
        if (rawLang.isNotBlank()) {
            val parsed = parseStructuredLanguage(rawLang)
            if (parsed != null) {
                scores[parsed] = 3.5
                return SongLanguageEvidence(
                    language = parsed,
                    confidence = LanguageConfidence.CONFIRMED_METADATA,
                    scores = scores,
                    reason = "song_metadata:${parsed.displayName}"
                )
            }
        }

        // Script signals from title + album + artist Unicode ranges (region-unique scripts)
        val scriptText = "${song.title} ${song.album}"
        if (scriptText.any { it in '\u0D00'..'\u0D7F' }) scores[DiscoveryLanguage.MALAYALAM] = (scores[DiscoveryLanguage.MALAYALAM] ?: 0.0) + 2.5
        if (scriptText.any { it in '\u0B80'..'\u0BFF' }) scores[DiscoveryLanguage.TAMIL] = (scores[DiscoveryLanguage.TAMIL] ?: 0.0) + 2.5
        if (scriptText.any { it in '\u0900'..'\u097F' }) scores[DiscoveryLanguage.HINDI] = (scores[DiscoveryLanguage.HINDI] ?: 0.0) + 2.2
        if (scriptText.any { it in '\u0C00'..'\u0C7F' }) scores[DiscoveryLanguage.TELUGU] = (scores[DiscoveryLanguage.TELUGU] ?: 0.0) + 2.5
        if (scriptText.any { it in '\u0C80'..'\u0CFF' }) scores[DiscoveryLanguage.KANNADA] = (scores[DiscoveryLanguage.KANNADA] ?: 0.0) + 2.5
        if (scriptText.any { it in '\u0A00'..'\u0A7F' }) scores[DiscoveryLanguage.PUNJABI] = (scores[DiscoveryLanguage.PUNJABI] ?: 0.0) + 2.5
        if (scriptText.any { it in '\u0980'..'\u09FF' }) scores[DiscoveryLanguage.BENGALI] = (scores[DiscoveryLanguage.BENGALI] ?: 0.0) + 2.5

        // Exact word-boundary explicit language label in title or album (e.g., "Malayalam Song", "(Tamil)")
        val titleAndAlbum = "${song.title} ${song.album}".lowercase(Locale.ROOT)
        for ((lang, tokens) in EXPLICIT_LANGUAGE_TITLE_WORDS) {
            for (token in tokens) {
                if (containsWholePhrase(titleAndAlbum, token)) {
                    scores[lang] = (scores[lang] ?: 0.0) + 2.0
                }
            }
        }

        // Romanized song/film evidence on word boundaries only
        for ((lang, phrases) in SONG_EVIDENCE_PHRASES) {
            for (phrase in phrases) {
                if (containsWholePhrase(titleAndAlbum, phrase)) {
                    scores[lang] = (scores[lang] ?: 0.0) + 1.25
                }
            }
        }

        val sorted = scores.entries.sortedByDescending { it.value }
        val top = sorted.firstOrNull()
        val runnerUp = sorted.getOrNull(1)

        // Require unambiguous song-level dominance when relying on text/script signals
        if (top != null && top.value >= 1.25) {
            val isUnambiguous = runnerUp == null || top.value >= runnerUp.value * 1.35
            if (isUnambiguous) {
                return SongLanguageEvidence(
                    language = top.key,
                    confidence = LanguageConfidence.CONFIRMED_SONG_EVIDENCE,
                    scores = scores,
                    reason = "song_evidence:${top.key.displayName}"
                )
            }
        }

        return SongLanguageEvidence(
            language = null,
            confidence = LanguageConfidence.UNKNOWN,
            scores = scores,
            reason = if (scores.isEmpty()) "no_song_language_signal" else "ambiguous_song_language_signals"
        )
    }

    fun parseStructuredLanguage(raw: String): DiscoveryLanguage? {
        val clean = raw.trim()
        if (clean.isBlank() ||
            clean.equals("all-rounder", ignoreCase = true) ||
            clean.equals("other", ignoreCase = true) ||
            clean.equals("unknown", ignoreCase = true)
        ) {
            return null
        }
        return DiscoveryLanguage.fromDisplayName(clean)
            ?: DiscoveryLanguage.entries.firstOrNull { it.name.equals(clean, ignoreCase = true) }
    }

    fun evaluateCandidate(
        candidate: Song,
        seedSong: Song,
        lockedLanguage: DiscoveryLanguage?,
        lockedMood: QueueMood,
        sourceType: QueueSourceType,
        blockedIds: Set<String> = emptySet(),
        blockedCanonicalKeys: Set<String> = emptySet(),
        dislikedSongIds: Set<String> = emptySet(),
        isSpecialContentSession: Boolean = false,
        sessionGenerationMatches: Boolean = true,
        verifiedCatalogLanguage: DiscoveryLanguage? = null,
        sourceLabel: String = "queue_planner"
    ): QueueAdmissionDecision {
        val candLangEvidence = extractSongLanguageEvidence(candidate, verifiedCatalogLanguage)

        fun reject(code: QueueAdmissionCode, reason: String): QueueAdmissionDecision {
            recordDiagnostic(
                source = sourceLabel,
                seedTitle = seedSong.title,
                lockedLanguage = lockedLanguage,
                lockedMood = lockedMood,
                candidate = candidate,
                resolvedLang = candLangEvidence.language,
                code = code,
                reason = reason
            )
            return QueueAdmissionDecision(
                admitted = false,
                code = code,
                reason = reason,
                resolvedLanguage = candLangEvidence.language,
                languageConfidence = candLangEvidence.confidence
            )
        }

        if (!sessionGenerationMatches) {
            return reject(QueueAdmissionCode.REJECT_STALE_SESSION, "stale_playback_generation")
        }

        val cleanCandId = candidate.id.removePrefix("yt_")
        if (candidate.id in dislikedSongIds || cleanCandId in dislikedSongIds) {
            return reject(QueueAdmissionCode.REJECT_DISLIKED, "disliked_track")
        }

        if (candidate.id in blockedIds || cleanCandId in blockedIds) {
            return reject(QueueAdmissionCode.REJECT_DUPLICATE, "duplicate_song_id")
        }

        if (blockedCanonicalKeys.isNotEmpty()) {
            val candKeys = QueueRecommendationPlanner.equivalentTrackKeys(candidate)
            if (candKeys.any { it in blockedCanonicalKeys }) {
                return reject(QueueAdmissionCode.REJECT_DUPLICATE, "duplicate_canonical_or_credit_variant")
            }
        }

        // Strict vocal music validation for automatic recommendations
        if (!isSpecialContentSession) {
            val classification = MusicContentClassifier.classify(candidate)
            if (!classification.isMusicTrack) {
                val code = when {
                    classification.reason.startsWith("bgm_score:") -> QueueAdmissionCode.REJECT_BGM
                    classification.reason.startsWith("instrumental_only:") ||
                        classification.reason == "karaoke_or_incompatible" -> QueueAdmissionCode.REJECT_INSTRUMENTAL
                    else -> QueueAdmissionCode.REJECT_NON_MUSIC
                }
                return reject(code, classification.reason)
            }

            val candCombined = "${candidate.title} ${candidate.album} ${candidate.artist}".lowercase(Locale.ROOT)
            val seedCombined = "${seedSong.title} ${seedSong.album}".lowercase(Locale.ROOT)
            val matchedJunk = NON_VOCAL_JUNK_WORDS.firstOrNull {
                containsWholePhrase(candCombined, it) && !containsWholePhrase(seedCombined, it)
            }
            if (matchedJunk != null) {
                val code = if (matchedJunk == "karaoke") QueueAdmissionCode.REJECT_INSTRUMENTAL else QueueAdmissionCode.REJECT_NON_MUSIC
                return reject(code, "junk_keyword:$matchedJunk")
            }
        }

        // Strict Session Language Lock (never bypassed when pool is small; Downloads/Local preserve collection play)
        val skipLanguageLock = sourceType == QueueSourceType.DOWNLOADS ||
            sourceType == QueueSourceType.LOCAL_MUSIC

        if (!skipLanguageLock) {
            if (lockedLanguage == null) {
                // Seed language itself is unknown/unconfirmed: never inject broad regional recommendations
                if (candLangEvidence.confidence == LanguageConfidence.UNKNOWN) {
                    return reject(QueueAdmissionCode.REJECT_UNKNOWN_LANGUAGE, "seed_and_candidate_language_unknown")
                }
            } else {
                // Seed language is locked -> candidate MUST have confirmed matching song-level language!
                if (candLangEvidence.confidence == LanguageConfidence.UNKNOWN || candLangEvidence.language == null) {
                    return reject(
                        QueueAdmissionCode.REJECT_UNKNOWN_LANGUAGE,
                        "unconfirmed_language_for_locked_${lockedLanguage.displayName}:${candLangEvidence.reason}"
                    )
                }
                if (candLangEvidence.language != lockedLanguage) {
                    return reject(
                        QueueAdmissionCode.REJECT_LANGUAGE_MISMATCH,
                        "expected_${lockedLanguage.displayName}_got_${candLangEvidence.language.displayName}"
                    )
                }
            }
        }

        // Strict mood compatibility against immutable locked mood
        val candMood = QueueRecommendationPlanner.detectMood(candidate)
        if (!QueueRecommendationPlanner.passesMoodCompatibility(candMood, lockedMood)) {
            return reject(
                QueueAdmissionCode.REJECT_MOOD_MISMATCH,
                "mood_${candMood.name}_incompatible_with_${lockedMood.name}"
            )
        }

        recordDiagnostic(
            source = sourceLabel,
            seedTitle = seedSong.title,
            lockedLanguage = lockedLanguage,
            lockedMood = lockedMood,
            candidate = candidate,
            resolvedLang = candLangEvidence.language,
            code = QueueAdmissionCode.ACCEPT_CONTEXT_COMPATIBLE,
            reason = candLangEvidence.reason
        )
        return QueueAdmissionDecision(
            admitted = true,
            code = QueueAdmissionCode.ACCEPT_CONTEXT_COMPATIBLE,
            reason = candLangEvidence.reason,
            resolvedLanguage = candLangEvidence.language,
            languageConfidence = candLangEvidence.confidence
        )
    }

    fun getRecentDiagnosticEntries(): List<QueueDiagnosticEntry> {
        synchronized(diagnosticLock) {
            return diagnosticEntries.toList()
        }
    }

    fun clearDiagnostics() {
        synchronized(diagnosticLock) {
            diagnosticEntries.clear()
        }
    }

    internal fun recordDiagnostic(
        source: String,
        seedTitle: String,
        lockedLanguage: DiscoveryLanguage?,
        lockedMood: QueueMood,
        candidate: Song,
        resolvedLang: DiscoveryLanguage?,
        code: QueueAdmissionCode,
        reason: String
    ) {
        val entry = QueueDiagnosticEntry(
            timestampMs = System.currentTimeMillis(),
            source = source,
            seedTitle = seedTitle,
            lockedLanguage = lockedLanguage?.displayName,
            lockedMood = lockedMood.name,
            candidateId = candidate.id,
            candidateTitle = candidate.title,
            candidateLanguage = candidate.language.ifBlank { resolvedLang?.displayName.orEmpty() },
            code = code,
            reason = reason
        )
        synchronized(diagnosticLock) {
            while (diagnosticEntries.size >= MAX_DIAGNOSTIC_ENTRIES) {
                diagnosticEntries.removeFirst()
            }
            diagnosticEntries.addLast(entry)
        }
        runCatching {
            LofiQLogger.d(
                LofiQLogger.Category.PLAYBACK,
                "[QUEUE_GATE][$source] $code track='${candidate.title}' lang='${entry.candidateLanguage}' " +
                    "locked=${lockedLanguage?.displayName ?: "NONE"} mood=${lockedMood.name} reason=$reason"
            )
        }
    }

    private fun containsWholePhrase(text: String, phrase: String): Boolean {
        if (text.isBlank() || phrase.isBlank()) return false
        val needle = phrase.lowercase(Locale.ROOT)
        if (needle.length > text.length) return false
        var searchFrom = 0
        val maxStart = text.length - needle.length
        while (searchFrom <= maxStart) {
            val idx = text.indexOf(needle, startIndex = searchFrom)
            if (idx < 0) return false
            val end = idx + needle.length
            val leftOk = idx == 0 || !Character.isLetterOrDigit(Character.codePointBefore(text, idx))
            val rightOk = end == text.length || !Character.isLetterOrDigit(Character.codePointAt(text, end))
            if (leftOk && rightOk) return true
            searchFrom = idx + 1
        }
        return false
    }
}
