package com.lofiq.data.lyrics.matcher

import com.lofiq.core.model.Song
import com.lofiq.feature.home.discovery.ArtistIdentityNormalizer
import com.lofiq.resolver.core.TrackIdentityMatcher
import kotlin.math.abs

/**
 * Validates that returned lyrics candidates truly match the playing recording
 * across title, artist(s), album, duration, and version (remix/slowed/karaoke/live/instrumental).
 *
 * Prevents attaching unrelated tracks that happen to share a title word or first search hit.
 */
object LyricsIdentityMatcher {

    data class Evaluation(
        val isAccepted: Boolean,
        val score: Double,
        val reason: String
    )

    private val VERSION_MODIFIERS = listOf(
        "karaoke", "instrumental", "slowed", "reverb", "remix", "nightcore", "8d",
        "sped up", "speed up", "live", "unplugged", "acoustic", "lofi", "lo-fi", "cover"
    )

    fun canonicalRecordingKey(song: Song): String {
        val normTitle = TrackIdentityMatcher.normalize(song.title).ifBlank { song.title.lowercase().trim() }
        val primaryArtist = ArtistIdentityNormalizer.extractArtists(song.artist)
            .firstOrNull()
            ?.let { ArtistIdentityNormalizer.canonicalKey(it) }
            ?: song.artist.lowercase().trim()
        val versionTag = extractVersionModifiers(song.title).sorted().joinToString("+")
        val durationBucket = if (song.durationSeconds > 0L) (song.durationSeconds / 5L) else 0L
        return "${song.providerId}:${song.id}|$normTitle|$primaryArtist|$versionTag|d$durationBucket"
    }

    fun evaluateCandidate(
        song: Song,
        candidateTitle: String?,
        candidateArtist: String?,
        candidateAlbum: String? = null,
        candidateDurationSec: Long? = null,
        isInstrumentalCandidate: Boolean = false,
        candidateLyricsText: String? = null
    ): Evaluation {
        val scriptValidationFailure = validateScriptConsistency(song, candidateLyricsText)
        if (scriptValidationFailure != null) {
            return Evaluation(false, -85.0, scriptValidationFailure)
        }

        val cleanCandTitle = candidateTitle?.trim().orEmpty()
        if (cleanCandTitle.isBlank()) {
            // Providers without candidate metadata fields must only pass when duration aligns closely
            if (song.durationSeconds > 0L && candidateDurationSec != null && candidateDurationSec > 0L) {
                val diff = abs(song.durationSeconds - candidateDurationSec)
                if (diff > 15L) {
                    return Evaluation(false, -100.0, "Duration mismatch (${diff}s) with blank metadata")
                }
            }
            return Evaluation(true, 10.0, "Metadata omitted by provider")
        }

        val reqTitleNorm = TrackIdentityMatcher.normalize(song.title)
        val candTitleNorm = TrackIdentityMatcher.normalize(cleanCandTitle)
        val reqTranslit = TrackIdentityMatcher.normalizeTransliteration(song.title)
        val candTranslit = TrackIdentityMatcher.normalizeTransliteration(cleanCandTitle)

        val titleSimilarity = tokenJaccard(reqTitleNorm, candTitleNorm)
        val exactOrTranslitTitle = reqTitleNorm.isNotBlank() && (
            reqTitleNorm == candTitleNorm ||
                (reqTranslit.isNotBlank() && reqTranslit == candTranslit) ||
                (reqTitleNorm.length >= 4 && (candTitleNorm.startsWith(reqTitleNorm) || reqTitleNorm.startsWith(candTitleNorm)))
            )

        if (!exactOrTranslitTitle && titleSimilarity < 0.65) {
            return Evaluation(false, -80.0, "Title mismatch: '$cleanCandTitle' vs '${song.title}'")
        }

        // Strict version alignment check
        val requestedModifiers = extractVersionModifiers(song.title)
        val candidateModifiers = extractVersionModifiers(cleanCandTitle)
        if (isInstrumentalCandidate && "instrumental" !in requestedModifiers && "bgm" !in requestedModifiers) {
            // If LRCLIB marks instrumental=true, accept ONLY when song title is explicitly instrumental/bgm
            if (TrackIdentityMatcher.isKaraokeOrIncompatibleTrack(song.title, song.artist)) {
                return Evaluation(true, 40.0, "Matched explicit instrumental")
            }
        }
        val unexpectedCandMods = candidateModifiers - requestedModifiers
        val missingReqMods = requestedModifiers - candidateModifiers
        if (unexpectedCandMods.isNotEmpty()) {
            return Evaluation(false, -90.0, "Version mismatch: unexpected modifier(s) $unexpectedCandMods")
        }
        if ("karaoke" in missingReqMods || "instrumental" in missingReqMods) {
            return Evaluation(false, -70.0, "Requested instrumental/karaoke version missing on candidate")
        }

        // Artist verification (title alone is not sufficient unless album + duration strongly confirm)
        val reqArtists = ArtistIdentityNormalizer.extractArtists(song.artist)
            .map { ArtistIdentityNormalizer.canonicalKey(it) }
            .filter { it.isNotBlank() }
        val candArtists = ArtistIdentityNormalizer.extractArtists(candidateArtist.orEmpty())
            .map { ArtistIdentityNormalizer.canonicalKey(it) }
            .filter { it.isNotBlank() }
        val cleanCandArtistNorm = TrackIdentityMatcher.normalize(candidateArtist.orEmpty())
        val cleanReqArtistNorm = TrackIdentityMatcher.normalize(song.artist)

        val compactReqArtist = cleanReqArtistNorm.replace(" ", "")
        val compactCandArtist = cleanCandArtistNorm.replace(" ", "")
        val reqMeaningfulTokens = cleanReqArtistNorm.split(" ").filter { it.length >= 4 }.toSet()
        val candMeaningfulTokens = cleanCandArtistNorm.split(" ").filter { it.length >= 4 }.toSet()

        val artistMatches = when {
            reqArtists.isEmpty() || cleanReqArtistNorm.isBlank() || TrackIdentityMatcher.isGenericArtist(song.artist) -> true
            candArtists.isEmpty() && cleanCandArtistNorm.isBlank() -> false
            else -> reqArtists.any { ra ->
                val compRa = ra.replace(" ", "")
                candArtists.any { ca ->
                    val compCa = ca.replace(" ", "")
                    ca == ra || ca.contains(ra) || ra.contains(ca) ||
                        (compRa.length >= 4 && compCa.length >= 4 && (compCa == compRa || compCa.contains(compRa) || compRa.contains(compCa)))
                }
            } || (cleanReqArtistNorm.length >= 3 && (cleanCandArtistNorm.contains(cleanReqArtistNorm) || cleanReqArtistNorm.contains(cleanCandArtistNorm))) ||
                (compactReqArtist.length >= 4 && (compactCandArtist.contains(compactReqArtist) || compactReqArtist.contains(compactCandArtist))) ||
                reqMeaningfulTokens.any { it in candMeaningfulTokens }
        }

        val reqAlbumNorm = TrackIdentityMatcher.normalize(song.album)
        val candAlbumNorm = TrackIdentityMatcher.normalize(candidateAlbum.orEmpty())
        val albumMatches = reqAlbumNorm.length >= 3 && candAlbumNorm.isNotBlank() &&
            (reqAlbumNorm == candAlbumNorm || candAlbumNorm.contains(reqAlbumNorm) || reqAlbumNorm.contains(candAlbumNorm))

        if (!artistMatches && !albumMatches) {
            return Evaluation(false, -60.0, "Identical title without artist or album match")
        }

        // Duration verification
        var durationBonus = 0.0
        if (song.durationSeconds > 0L && candidateDurationSec != null && candidateDurationSec > 0L) {
            val diff = abs(song.durationSeconds - candidateDurationSec)
            if (diff > 18L) {
                return Evaluation(false, -75.0, "Duration mismatch (${diff}s): track=${song.durationSeconds}s vs cand=${candidateDurationSec}s")
            }
            durationBonus = when {
                diff <= 2L -> 25.0
                diff <= 6L -> 15.0
                else -> 5.0
            }
        }

        val scriptBonus = computeScriptAlignmentBonus(song, candidateLyricsText)
        val score = (if (exactOrTranslitTitle) 55.0 else titleSimilarity * 50.0) +
            (if (artistMatches) 35.0 else 12.0) +
            (if (albumMatches) 10.0 else 0.0) +
            durationBonus +
            scriptBonus

        return Evaluation(true, score, "Accepted (score=${score.toInt()})")
    }

    internal fun validateScriptConsistency(song: Song, lyricsText: String?): String? {
        if (lyricsText.isNullOrBlank()) return null
        val stats = countScripts(lyricsText)
        val nonAsciiTotal = stats.indicTotal + stats.foreignNonLatin
        if (nonAsciiTotal < 12) return null

        val songLang = song.language.trim().lowercase().ifBlank {
            TrackIdentityMatcher.detectLanguage("${song.title} ${song.artist} ${song.album}")
        }
        val expectedIndic = when (songLang) {
            "malayalam" -> "malayalam"
            "tamil" -> "tamil"
            "hindi", "marathi" -> "devanagari"
            "telugu" -> "telugu"
            "kannada" -> "kannada"
            "bengali", "bangla" -> "bengali"
            "punjabi" -> "gurmukhi"
            else -> ""
        }

        if (stats.foreignNonLatin >= 12 && stats.foreignNonLatin > nonAsciiTotal * 0.50 &&
            (expectedIndic.isNotEmpty() || songLang == "english" || songLang.isEmpty())
        ) {
            return "Lyrics script mismatch: non-matching foreign script dominated"
        }

        if (expectedIndic.isNotEmpty() && stats.indicTotal >= 12) {
            val dominantEntry = stats.indicCounts.maxByOrNull { it.value }
            if (dominantEntry != null && dominantEntry.key != expectedIndic &&
                dominantEntry.value >= stats.indicTotal * 0.55
            ) {
                return "Lyrics script mismatch: expected '$expectedIndic' for language '$songLang' but got '${dominantEntry.key}'"
            }
        }
        return null
    }

    private fun computeScriptAlignmentBonus(song: Song, lyricsText: String?): Double {
        if (lyricsText.isNullOrBlank()) return 0.0
        val songLang = song.language.trim().lowercase().ifBlank {
            TrackIdentityMatcher.detectLanguage("${song.title} ${song.artist} ${song.album}")
        }
        val expectedIndic = when (songLang) {
            "malayalam" -> "malayalam"
            "tamil" -> "tamil"
            "hindi", "marathi" -> "devanagari"
            "telugu" -> "telugu"
            "kannada" -> "kannada"
            "bengali", "bangla" -> "bengali"
            "punjabi" -> "gurmukhi"
            else -> ""
        }
        if (expectedIndic.isEmpty()) return 0.0
        val stats = countScripts(lyricsText)
        val matchingChars = stats.indicCounts[expectedIndic] ?: 0
        return if (matchingChars >= 15 && matchingChars >= stats.indicTotal * 0.60) 20.0 else 0.0
    }

    private data class ScriptStats(
        val indicCounts: Map<String, Int>,
        val indicTotal: Int,
        val foreignNonLatin: Int
    )

    private fun countScripts(text: String): ScriptStats {
        val indicCounts = HashMap<String, Int>()
        var indicTotal = 0
        var foreignNonLatin = 0
        for (ch in text) {
            val code = ch.code
            val indicKey = when (code) {
                in 0x0D00..0x0D7F -> "malayalam"
                in 0x0B80..0x0BFF -> "tamil"
                in 0x0900..0x097F -> "devanagari"
                in 0x0C00..0x0C7F -> "telugu"
                in 0x0C80..0x0CFF -> "kannada"
                in 0x0980..0x09FF -> "bengali"
                in 0x0A00..0x0A7F -> "gurmukhi"
                else -> null
            }
            if (indicKey != null) {
                indicCounts[indicKey] = (indicCounts[indicKey] ?: 0) + 1
                indicTotal++
            } else if (
                code in 0x0400..0x04FF || // Cyrillic
                code in 0x0600..0x06FF || // Arabic
                code in 0x3040..0x30FF || // Kana
                code in 0x4E00..0x9FFF || // CJK
                code in 0xAC00..0xD7AF    // Hangul
            ) {
                foreignNonLatin++
            }
        }
        return ScriptStats(indicCounts, indicTotal, foreignNonLatin)
    }

    private fun extractVersionModifiers(title: String): Set<String> {
        val lower = title.lowercase()
        val found = LinkedHashSet<String>()
        for (mod in VERSION_MODIFIERS) {
            if (Regex("""\b${Regex.escape(mod)}\b""").containsMatchIn(lower)) {
                found.add(mod)
            }
        }
        return found
    }

    private fun tokenJaccard(a: String, b: String): Double {
        if (a.isBlank() || b.isBlank()) return 0.0
        val sa = a.split(" ").filter { it.isNotBlank() }.toSet()
        val sb = b.split(" ").filter { it.isNotBlank() }.toSet()
        if (sa.isEmpty() || sb.isEmpty()) return 0.0
        val inter = sa.intersect(sb).size.toDouble()
        val union = sa.union(sb).size.toDouble()
        return if (union == 0.0) 0.0 else inter / union
    }
}
