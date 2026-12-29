package com.lofiq.data.search

import com.lofiq.core.model.Album
import com.lofiq.core.model.Artist
import com.lofiq.core.model.Playlist
import com.lofiq.core.model.SearchFilterCategory
import com.lofiq.core.model.SearchTopResult
import com.lofiq.core.model.Song
import com.lofiq.feature.home.discovery.ArtistIdentityNormalizer
import com.lofiq.resolver.core.TrackIdentityMatcher
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min

/**
 * Pure Kotlin relevance, multilingual script/transliteration normalization,
 * deduplication, and conservative typo-suggestion engine for Search.
 *
 * Design invariants:
 * - Never enforces onboarding/recommendation language locks on explicit user search.
 * - Preserves explicit special-version requests (BGM, instrumental, karaoke, remix, slowed, cover).
 * - Never silently replaces a valid user query; only proposes conservative "Did you mean" pills.
 * - Personal history boosts are strictly bounded tie-breakers and cannot override exact query matches.
 */
object SearchRankingEngine {

    // Use standard Unicode category classes (\p{Mn}, \p{P}) instead of \p{In...} / \p{Is...}:
    // Android 9 (API 28) and older ICU regex engines do not support \p{IsPunctuation} and throw
    // PatternSyntaxException inside <clinit>, causing ExceptionInInitializerError / NoClassDefFoundError.
    private val DIACRITICS_REGEX = Regex("\\p{Mn}+")
    private val PUNCT_REGEX = Regex("[\\p{Punct}\\p{P}]+")
    private val MULTI_SPACE_REGEX = Regex("\\s+")
    private val NON_LATIN_SCRIPTS_REGEX = Regex("[\\u0900-\\u0DFF]")

    fun normalizeQueryText(input: String): String {
        if (input.isBlank()) return ""
        val nfkc = Normalizer.normalize(input, Normalizer.Form.NFKC)
        val hasIndic = NON_LATIN_SCRIPTS_REGEX.containsMatchIn(nfkc)
        val noDiacritics = if (hasIndic) {
            // Preserve Indic vowel signs and matras (\u0900-\u0DFF) intact!
            nfkc
        } else {
            DIACRITICS_REGEX.replace(Normalizer.normalize(nfkc, Normalizer.Form.NFD), "")
        }
        return noDiacritics
            .lowercase(Locale.ROOT)
            .replace(PUNCT_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
    }

    fun transliteratedKey(input: String): String {
        val normalized = normalizeQueryText(input)
        if (normalized.isBlank()) return ""
        if (NON_LATIN_SCRIPTS_REGEX.containsMatchIn(normalized)) return normalized
        return TrackIdentityMatcher.normalizeTransliteration(normalized)
    }

    fun userRequestsExplicitSpecialVersion(query: String): Boolean {
        if (query.isBlank()) return false
        if (TrackIdentityMatcher.userRequestsSpecialVersion(query)) return true
        val lower = query.lowercase(Locale.ROOT)
        return Regex("""\b(cover|acoustic|piano|flute|violin|orchestral|bgm|instrumental|karaoke)\b""")
            .containsMatchIn(lower)
    }

    fun scoreSong(
        query: String,
        song: Song,
        localHistoryIds: Set<String> = emptySet(),
        providerPositionBonus: Double = 0.0
    ): Double {
        val normQuery = normalizeQueryText(query)
        if (normQuery.isBlank()) return 0.0
        val translitQuery = transliteratedKey(query)
        val queryTokens = normQuery.split(" ").filter { it.isNotBlank() }.toSet()

        val normTitle = normalizeQueryText(song.title)
        val cleanMatcherTitle = TrackIdentityMatcher.normalize(song.title)
        val translitTitle = transliteratedKey(song.title)
        val normArtist = normalizeQueryText(song.artist)
        val translitArtist = transliteratedKey(song.artist)
        val normAlbum = normalizeQueryText(song.album)

        var score = providerPositionBonus

        when {
            normTitle == normQuery || cleanMatcherTitle == normQuery -> score += 120.0
            translitQuery.isNotBlank() && translitTitle == translitQuery -> score += 104.0
            normTitle.startsWith(normQuery) || cleanMatcherTitle.startsWith(normQuery) -> score += 78.0
            translitQuery.isNotBlank() && translitTitle.startsWith(translitQuery) -> score += 68.0
            normTitle.contains(normQuery) -> score += 48.0
            translitQuery.isNotBlank() && translitTitle.contains(translitQuery) -> score += 40.0
        }

        val combinedTokens = "$normTitle $normArtist $normAlbum".split(" ").filter { it.isNotBlank() }.toSet()
        if (queryTokens.isNotEmpty()) {
            val matchedTokens = queryTokens.count { qt ->
                combinedTokens.any { ct ->
                    ct == qt || ct.startsWith(qt) || (transliteratedKey(ct) == transliteratedKey(qt) && qt.length >= 3)
                }
            }
            val tokenCoverage = matchedTokens.toDouble() / queryTokens.size.toDouble()
            score += tokenCoverage * 46.0
        }

        when {
            normArtist == normQuery -> score += 52.0
            translitQuery.isNotBlank() && translitArtist == translitQuery -> score += 44.0
            normArtist.contains(normQuery) -> score += 30.0
            queryTokens.any { qt -> qt.length >= 3 && (normArtist.contains(qt) || translitArtist.contains(transliteratedKey(qt))) } -> score += 18.0
        }

        if (normAlbum.isNotBlank() && (normAlbum == normQuery || normAlbum.contains(normQuery))) {
            score += 18.0
        }

        // Strict version alignment: reject/demote karaoke/remix clones unless user asked for them
        val wantsSpecial = userRequestsExplicitSpecialVersion(query)
        val candidateIsSpecial = TrackIdentityMatcher.isKaraokeOrIncompatibleTrack(song.title, song.artist) ||
            userRequestsExplicitSpecialVersion(song.title)
        if (!wantsSpecial && candidateIsSpecial) {
            score -= 65.0
        } else if (wantsSpecial && candidateIsSpecial) {
            score += 22.0
        }

        // Prefer structured metadata & high quality
        if (song.durationSeconds > 30L) score += 5.0
        if (song.artworkUrl.isNotBlank()) score += 3.0
        if (song.providerId == "jiosaavn") score += 2.5
        if (song.id in localHistoryIds) score += 6.0 // Strictly bounded tie-breaker

        return score
    }

    fun rankAndDeduplicateSongs(
        query: String,
        candidates: List<Song>,
        localHistoryIds: Set<String> = emptySet(),
        limit: Int = 35
    ): List<Song> {
        if (candidates.isEmpty()) return emptyList()
        val wantsSpecial = userRequestsExplicitSpecialVersion(query)
        val filtered = if (wantsSpecial) {
            candidates
        } else {
            val clean = candidates.filterNot { TrackIdentityMatcher.isKaraokeOrIncompatibleTrack(it.title, it.artist) }
            clean.ifEmpty { candidates }
        }

        val scored = filtered.mapIndexed { index, song ->
            val posBonus = ((filtered.size - index).coerceAtLeast(0).toDouble() / filtered.size.coerceAtLeast(1)) * 12.0
            song to scoreSong(query, song, localHistoryIds, providerPositionBonus = posBonus)
        }.sortedByDescending { it.second }

        val deduped = ArrayList<Song>(limit.coerceAtMost(scored.size))
        val seenIds = HashSet<String>()
        val seenCanonical = HashSet<String>()

        for ((song, _) in scored) {
            if (!seenIds.add(song.id)) continue
            val canonical = canonicalSongSignature(song)
            if (canonical.isNotBlank() && !seenCanonical.add(canonical)) continue
            deduped.add(song)
            if (deduped.size >= limit) break
        }
        return deduped
    }

    fun canonicalSongSignature(song: Song): String {
        val cleanTitle = TrackIdentityMatcher.normalize(song.title)
            .ifBlank { normalizeQueryText(song.title) }
        val primaryArtist = ArtistIdentityNormalizer.extractArtists(song.artist)
            .firstOrNull()
            ?.let { ArtistIdentityNormalizer.canonicalKey(it) }
            ?: normalizeQueryText(song.artist)
        val versionMarker = if (userRequestsExplicitSpecialVersion(song.title)) {
            Regex("""\b(bgm|instrumental|karaoke|slowed|reverb|remix|unplugged|live|cover|lofi)\b""")
                .find(song.title.lowercase(Locale.ROOT))?.value.orEmpty()
        } else ""
        return if (cleanTitle.isBlank()) song.id else "${cleanTitle}|${primaryArtist}|$versionMarker"
    }

    fun scoreArtist(query: String, artist: Artist): Double {
        val q = normalizeQueryText(query)
        if (q.isBlank()) return 0.0
        val tq = transliteratedKey(query)
        val n = normalizeQueryText(artist.name)
        val tn = transliteratedKey(artist.name)
        val qCanonicalKey = ArtistIdentityNormalizer.canonicalKey(query)
        val aCanonicalKey = ArtistIdentityNormalizer.canonicalKey(artist.name)
        var score = 0.0
        score += when {
            n == q -> 125.0
            qCanonicalKey.isNotBlank() && qCanonicalKey == aCanonicalKey -> 118.0
            tq.isNotBlank() && tn == tq -> 108.0
            n.startsWith(q) -> 80.0
            tq.isNotBlank() && tn.startsWith(tq) -> 68.0
            n.contains(q) -> 45.0
            else -> {
                val qTokens = q.split(" ").filter { it.length >= 2 }
                val hits = qTokens.count { n.contains(it) || (tq.length >= 3 && tn.contains(transliteratedKey(it))) }
                hits * 18.0
            }
        }
        if (com.lofiq.data.artist.ArtistImageProvider.isValidPortraitUrl(artist.imageUrl)) {
            score += 12.0
        }
        return score
    }

    fun rankAndDeduplicateArtists(query: String, artists: List<Artist>, limit: Int = 20): List<Artist> {
        val seenKeys = HashSet<String>()
        return artists
            .asSequence()
            .filter { it.name.isNotBlank() && !ArtistIdentityNormalizer.isGenericChannelOrNoise(it.name) }
            .map { artist ->
                val sanitizedPortrait = artist.imageUrl.takeIf {
                    com.lofiq.data.artist.ArtistImageProvider.isValidPortraitUrl(it)
                }.orEmpty()
                artist.copy(imageUrl = sanitizedPortrait)
            }
            .sortedByDescending { scoreArtist(query, it) }
            .filter { seenKeys.add(ArtistIdentityNormalizer.canonicalKey(it.name).ifBlank { it.id }) }
            .take(limit)
            .toList()
    }

    fun scoreAlbum(query: String, album: Album): Double {
        val q = normalizeQueryText(query)
        if (q.isBlank()) return 0.0
        val tq = transliteratedKey(query)
        val t = normalizeQueryText(album.title)
        val tt = transliteratedKey(album.title)
        val a = normalizeQueryText(album.artist)
        var score = 0.0
        score += when {
            t == q -> 118.0
            tq.isNotBlank() && tt == tq -> 100.0
            t.startsWith(q) -> 76.0
            t.contains(q) -> 48.0
            else -> {
                val qTokens = q.split(" ").filter { it.length >= 2 }
                val hits = qTokens.count { t.contains(it) || a.contains(it) }
                hits * 16.0
            }
        }
        if (a.contains(q)) score += 26.0
        if (album.artworkUrl.isNotBlank()) score += 4.0
        return score
    }

    fun rankAndDeduplicateAlbums(query: String, albums: List<Album>, limit: Int = 20): List<Album> {
        val seen = HashSet<String>()
        return albums
            .asSequence()
            .filter { it.id.isNotBlank() && it.title.isNotBlank() }
            .sortedByDescending { scoreAlbum(query, it) }
            .filter { album ->
                val sig = "${normalizeQueryText(album.title)}|${normalizeQueryText(album.artist)}"
                seen.add(album.id) && (sig.length < 3 || seen.add("sig:$sig"))
            }
            .take(limit)
            .toList()
    }

    fun rankAndDeduplicatePlaylists(query: String, playlists: List<Playlist>, limit: Int = 20): List<Playlist> {
        val q = normalizeQueryText(query)
        val seen = HashSet<String>()
        return playlists
            .asSequence()
            .filter { it.id.isNotBlank() && it.name.isNotBlank() }
            .sortedByDescending { pl ->
                val n = normalizeQueryText(pl.name)
                var s = when {
                    n == q -> 110.0
                    n.startsWith(q) -> 75.0
                    n.contains(q) -> 45.0
                    else -> q.split(" ").count { it.length >= 2 && n.contains(it) } * 15.0
                }
                if (pl.artworkUrl.isNotBlank()) s += 4.0
                s
            }
            .filter { seen.add(it.id) }
            .take(limit)
            .toList()
    }

    fun selectTopResult(
        query: String,
        category: SearchFilterCategory,
        songs: List<Song>,
        albums: List<Album>,
        artists: List<Artist>,
        playlists: List<Playlist>
    ): SearchTopResult? {
        return when (category) {
            SearchFilterCategory.SONGS -> songs.firstOrNull()?.let { SearchTopResult.SongMatch(it) }
            SearchFilterCategory.ALBUMS -> albums.firstOrNull()?.let { SearchTopResult.AlbumMatch(it) }
            SearchFilterCategory.ARTISTS -> artists.firstOrNull()?.let { SearchTopResult.ArtistMatch(it) }
            SearchFilterCategory.PLAYLISTS -> playlists.firstOrNull()?.let { SearchTopResult.PlaylistMatch(it) }
            SearchFilterCategory.ALL -> {
                val topSong = songs.firstOrNull()
                val topArtist = artists.firstOrNull()
                val topAlbum = albums.firstOrNull()
                val topPlaylist = playlists.firstOrNull()

                val songScore = topSong?.let { scoreSong(query, it) } ?: -1.0
                val artistScore = topArtist?.let { scoreArtist(query, it) } ?: -1.0
                val albumScore = topAlbum?.let { scoreAlbum(query, it) } ?: -1.0

                val normQ = normalizeQueryText(query)
                val exactArtistBonus = if (topArtist != null && normalizeQueryText(topArtist.name) == normQ) 14.0 else 0.0
                val exactAlbumBonus = if (topAlbum != null && normalizeQueryText(topAlbum.title) == normQ &&
                    !query.contains("song", ignoreCase = true)
                ) 6.0 else 0.0

                val bestScore = maxOf(songScore, artistScore + exactArtistBonus, albumScore + exactAlbumBonus)
                when {
                    bestScore <= 0.0 -> topPlaylist?.let { SearchTopResult.PlaylistMatch(it) }
                    artistScore + exactArtistBonus >= bestScore && topArtist != null && artistScore >= 95.0 ->
                        SearchTopResult.ArtistMatch(topArtist)
                    albumScore + exactAlbumBonus >= bestScore && topAlbum != null && albumScore >= 105.0 && songScore < 115.0 ->
                        SearchTopResult.AlbumMatch(topAlbum)
                    topSong != null -> SearchTopResult.SongMatch(topSong)
                    topArtist != null -> SearchTopResult.ArtistMatch(topArtist)
                    topAlbum != null -> SearchTopResult.AlbumMatch(topAlbum)
                    topPlaylist != null -> SearchTopResult.PlaylistMatch(topPlaylist)
                    else -> null
                }
            }
        }
    }

    /**
     * Proposes a conservative "Did you mean" correction ONLY when no exact title/artist match
     * exists and a close spelling/transliteration candidate is returned by providers or history.
     */
    fun findConservativeDidYouMean(
        query: String,
        songs: List<Song>,
        artists: List<Artist>,
        suggestions: List<String>
    ): String? {
        val normQ = normalizeQueryText(query)
        if (normQ.length < 4) return null

        val hasExactOrStrongPrefix = songs.any {
            val t = normalizeQueryText(it.title)
            t == normQ || transliteratedKey(it.title) == transliteratedKey(query)
        } || artists.any {
            normalizeQueryText(it.name) == normQ
        }
        if (hasExactOrStrongPrefix) return null

        val candidatePhrases = buildList {
            suggestions.forEach { add(it.trim()) }
            songs.take(5).forEach { add(it.title.trim()) }
            artists.take(3).forEach { add(it.name.trim()) }
        }.distinctBy { normalizeQueryText(it) }

        var bestCandidate: String? = null
        var bestDistance = Int.MAX_VALUE
        val maxAllowedDistance = if (normQ.length >= 8) 2 else 1

        for (candidate in candidatePhrases) {
            val normCand = normalizeQueryText(candidate)
            if (normCand.isBlank() || normCand == normQ) continue
            if (abs(normCand.length - normQ.length) > maxAllowedDistance) continue
            val dist = levenshteinDistance(normQ, normCand)
            val transDist = levenshteinDistance(transliteratedKey(query), transliteratedKey(candidate))
            val effectiveDist = min(dist, transDist)
            if (effectiveDist in 1..maxAllowedDistance && effectiveDist < bestDistance) {
                bestDistance = effectiveDist
                bestCandidate = candidate
            }
        }
        return bestCandidate
    }

    internal fun levenshteinDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        val prev = IntArray(b.length + 1) { it }
        val curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = min(min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
            }
            System.arraycopy(curr, 0, prev, 0, curr.size)
        }
        return prev[b.length]
    }
}
