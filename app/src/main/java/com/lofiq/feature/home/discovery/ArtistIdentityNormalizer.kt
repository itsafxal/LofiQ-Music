package com.lofiq.feature.home.discovery

import com.lofiq.core.model.Song

/**
 * Canonical artist identity parser and media deduplication utilities.
 *
 * Prevents treating comma-separated collaborations as single artist entities,
 * strips featured/movie tags cleanly, normalizes common alias spellings, and detects
 * track/video thumbnails that must never masquerade as artist portraits.
 */
object ArtistIdentityNormalizer {

    private val EXCLUDED_TOKENS = setOf(
        "unknown artist", "unknown", "various artists", "various", "artist",
        "youtube", "topic", "audio", "music", "soundtrack", "ost", "theme",
        "t-series", "sony music", "zee music", "think music", "saregama",
        "speed records", "yrf", "tips", "lahari music", "aditya music",
        "muzik247", "satyam audios", "millennium audios", "manorama music"
    )

    private val ALIAS_CANONICAL_DISPLAY = mapOf(
        "ar rahman" to "A.R. Rahman",
        "a r rahman" to "A.R. Rahman",
        "a.r. rahman" to "A.R. Rahman",
        "a. r. rahman" to "A.R. Rahman",
        "kj yesudas" to "K.J. Yesudas",
        "k j yesudas" to "K.J. Yesudas",
        "k.j. yesudas" to "K.J. Yesudas",
        "yesudas" to "K.J. Yesudas",
        "ks chithra" to "K.S. Chithra",
        "k s chithra" to "K.S. Chithra",
        "k.s. chithra" to "K.S. Chithra",
        "chithra" to "K.S. Chithra",
        "spb" to "S.P. Balasubrahmanyam",
        "s p balasubrahmanyam" to "S.P. Balasubrahmanyam",
        "s.p. balasubrahmanyam" to "S.P. Balasubrahmanyam",
        "gv prakash" to "G.V. Prakash Kumar",
        "g v prakash" to "G.V. Prakash Kumar",
        "g.v. prakash" to "G.V. Prakash Kumar",
        "g.v. prakash kumar" to "G.V. Prakash Kumar",
        "anirudh" to "Anirudh Ravichander",
        "anirudh ravichander" to "Anirudh Ravichander",
        "yuvan" to "Yuvan Shankar Raja",
        "u1" to "Yuvan Shankar Raja",
        "yuvan shankar raja" to "Yuvan Shankar Raja",
        "ilaiyaraaja" to "Ilaiyaraaja",
        "ilayaraja" to "Ilaiyaraaja",
        "mg sreekumar" to "M.G. Sreekumar",
        "m.g. sreekumar" to "M.G. Sreekumar",
        "yo yo honey singh" to "Honey Singh",
        "honey singh" to "Honey Singh",
        "kk" to "KK",
        "dsp" to "Devi Sri Prasad",
        "devi sri prasad" to "Devi Sri Prasad",
        "thaman" to "Thaman S",
        "thaman s" to "Thaman S",
        "s thaman" to "Thaman S"
    )

    /**
     * Splits a multi-artist credit string (e.g. "Jakes Bejoy, Kapil Kapilan & Sushin Shyam (From '...')")
     * into individual canonical artist display names while preserving order and deduplicating aliases.
     */
    fun extractArtists(rawArtist: String): List<String> {
        if (rawArtist.isBlank() || rawArtist.equals("unknown artist", ignoreCase = true)) {
            return emptyList()
        }

        val cleaned = rawArtist
            .replace(Regex("""(?i)\s*-\s*topic$"""), "")
            .replace(Regex("""(?i)\(.*?\)|\[.*?\]"""), " ")
            .replace(Regex("""(?i)\b(feat\.?|ft\.?|featuring|with)\b"""), ",")
            .replace("•", ",")
            .replace("|", ",")
            .trim()

        val rawTokens = cleaned.split(Regex("""(?i),\s*|\s+&\s+|\s*/\s*|;\s*|\s+\+\s+|\s+x\s+"""))
        val seenKeys = LinkedHashSet<String>()
        val result = mutableListOf<String>()

        for (rawToken in rawTokens) {
            val token = rawToken.trim().trim('"', '\'', '-', '|', '•', '.')
            if (token.length < 2 || token.all { it.isDigit() }) continue
            val lower = token.lowercase()
            if (EXCLUDED_TOKENS.contains(lower)) continue
            if (EXCLUDED_TOKENS.any { lower == "$it topic" || lower.contains("official") }) continue

            val key = canonicalKey(token)
            if (key.isNotBlank() && seenKeys.add(key)) {
                result.add(canonicalDisplayName(token))
            }
        }

        return result
    }

    fun isGenericChannelOrNoise(rawName: String): Boolean {
        val lower = rawName.lowercase()
            .replace(Regex("""(?i)\s*-\s*topic$"""), "")
            .trim()
        if (lower.length < 2 || lower.all { it.isDigit() }) return true
        if (EXCLUDED_TOKENS.contains(lower)) return true
        return EXCLUDED_TOKENS.any { lower == "$it topic" || lower.contains("official") || lower == "$it channel" }
    }

    /**
     * Normalized lookup key for deduplicating artist aliases ("A.R. Rahman" == "AR Rahman").
     */
    fun canonicalKey(artistName: String): String {
        val compact = artistName
            .lowercase()
            .replace(Regex("""(?i)\s*-\s*topic$"""), "")
            .replace(".", " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        val display = ALIAS_CANONICAL_DISPLAY[compact]
        val base = display?.lowercase()?.replace(".", " ")?.replace(Regex("""\s+"""), " ")?.trim() ?: compact
        return base.replace(Regex("""[^a-z0-9\u0900-\u0DFF]"""), "_")
            .replace(Regex("""_+"""), "_")
            .trim('_')
    }

    fun canonicalDisplayName(artistName: String): String {
        val compact = artistName
            .replace(Regex("""(?i)\s*-\s*topic$"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
        val lookupKey = compact.lowercase().replace(".", " ").replace(Regex("""\s+"""), " ").trim()
        return ALIAS_CANONICAL_DISPLAY[lookupKey] ?: compact
    }

    /**
     * Generates a canonical media identity key across providers (YouTube / JioSaavn / Spotify / Local)
     * to prevent showing identical songs repeatedly under slight title variations.
     */
    fun canonicalTrackIdentity(song: Song): String {
        val cleanTitle = song.title
            .lowercase()
            .replace(Regex("""(?i)\(.*?(?:from|lyrical|video|audio|official|lofi|slowed|reverb|version|remix|ost).*?\)"""), " ")
            .replace(Regex("""(?i)\[.*?\]"""), " ")
            .replace(Regex("""[^a-z0-9\u0900-\u0DFF ]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        val primaryArtist = extractArtists(song.artist).firstOrNull()?.let { canonicalKey(it) }.orEmpty()
        return if (cleanTitle.isNotBlank()) "${cleanTitle}_$primaryArtist" else song.id
    }

    /**
     * Rejects known video/song artwork patterns (e.g. YouTube video thumbnails, obvious song square covers
     * previously saved into legacy artist cache) so artist cards only carry verified artist portraits.
     */
    fun isLikelyTrackThumbnailUrl(url: String): Boolean {
        if (url.isBlank()) return false
        val lower = url.lowercase()
        return lower.contains("i.ytimg.com/vi/") ||
            lower.contains("img.youtube.com/vi/") ||
            lower.contains("i.ytimg.com/vi_webp/") ||
            (lower.contains("saavncdn.com/") && !lower.contains("/artists/")) ||
            lower.contains("artist-default") ||
            lower.contains("default-user")
    }
}
