package com.lofiq.resolver.providers

import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.common.LofiQLogger
import com.lofiq.core.model.AudioQuality
import com.lofiq.core.model.Song
import com.lofiq.data.jiosaavn.JioSaavnClient
import com.lofiq.data.jiosaavn.JioSaavnSong
import com.lofiq.resolver.core.ResolveRequest
import com.lofiq.resolver.core.ResolutionResult
import com.lofiq.resolver.core.ResolverException
import com.lofiq.resolver.core.TrackIdentityMatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class JioSaavnProviderAdapter @Inject constructor(
    private val jioSaavnClient: JioSaavnClient,
    private val dispatchers: DispatcherProvider
) : ProviderAdapter {

    private companion object {
        private val LABEL_OR_NOISE_ARTIST_REGEX = Regex("(?i)youtube music artist|unknown|various artists|official video|official audio|t-series|sony music south|sony music|aditya music|lahari music|zee music company|zee music|yrf|saregama|speed records|eros now|tips official")
        private val DURATION_SUFFIX_REGEX = Regex("""\d{1,2}:\d{2}(:\d{2})?$""")
        private val FROM_MOVIE_BRACKET_REGEX = Regex("(?i)\\(from \".*?\"\\)|\\(from '.*?'\\)|\\[from \".*?\"\\]|\\[from '.*?'\\]|from \".*?\"|from '.*?'")
        private val OFFICIAL_LYRIC_MEDIA_REGEX = Regex("(?i)\\(official.*?\\)|\\[official.*?\\]|\\(lyric.*?\\)|\\[lyric.*?\\]|\\(audio\\)|\\[audio\\]|\\(video.*?\\)|\\[video.*?\\]")
        private val QUALITY_BRACKET_REGEX = Regex("(?i)\\(full.*?\\)|\\[full.*?\\]|\\(hd\\)|\\[hd\\]|\\(4k\\)|\\[4k\\]")
        private val FEAT_TAIL_REGEX = Regex("(?i)ft\\..*?|feat\\..*?")
        private val REMIX_BRACKET_REGEX = Regex("(?i)\\(remix\\)|\\[remix\\]")
        private val PIPE_DASH_TAIL_REGEX = Regex("(?i)[|\\-].*$")
        private val VIDEO_REMIX_WORDS_REGEX = Regex("(?i)\\b(full\\s*video\\s*song|full\\s*video|full\\s*song|video\\s*song|audio\\s*song|lyrical\\s*video|lyric\\s*video|official\\s*video|official\\s*audio|original\\s*track|4k\\s*ultra\\s*hd|4k|hd|remix)\\b")
        private val PIPE_DASH_SPLIT_REGEX = Regex("(?i)[|\\-–—]")
        private val VIDEO_WORDS_REGEX = Regex("(?i)\\b(full\\s*video\\s*song|full\\s*video|full\\s*song|video\\s*song|audio\\s*song|lyrical\\s*video|lyric\\s*video|official\\s*video|official\\s*audio|4k\\s*ultra\\s*hd|4k|hd)\\b")
        private val MULTI_SPACE_REGEX = Regex("\\s+")
        private val ALBUM_NOISE_REGEX = Regex("(?i)\\s*[\\[(](original\\s*motion\\s*picture\\s*soundtrack|soundtrack|ost|deluxe.*?|single|ep|from\\s+[\"'].*?[\"'])[\\])]|\\s*-\\s*(single|ep)\\s*$")
        private val ARTIST_QUERY_SPLIT_REGEX = Regex("(?i)\\s*[,/&;+|•~]\\s*|\\s+(feat\\.?|ft\\.?|featuring|with|and)\\s+")

        internal fun decodeBasicHtmlEntities(text: String): String {
            if (!text.contains('&')) return text
            return text
                .replace("&quot;", "\"")
                .replace("&amp;", "&")
                .replace("&#039;", "'")
                .replace("&apos;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
        }
    }

    override val providerId: String = "jiosaavn"
    override val displayName: String = "JioSaavn (320kbps)"
    override val capabilities: ProviderCapabilities = ProviderCapabilities(
        supportsSearch = true,
        supportsTrending = true,
        supportedBitrates = listOf(96, 160, 320),
        requiresHeaders = false
    )

    override suspend fun canHandle(request: ResolveRequest): Boolean {
        if (request.providerHint != null && request.providerHint != providerId && !request.allowFallback) {
            return false
        }
        return request.providerHint == "jiosaavn" || request.artistName.isNotBlank() || request.songTitle.isNotBlank()
    }

    override suspend fun resolve(request: ResolveRequest): ResolutionResult = withContext(dispatchers.io) {
        val startTime = System.currentTimeMillis()
        val reqId = request.requestId ?: ""

        val userWantsSpecialVersion = TrackIdentityMatcher.userRequestsSpecialVersion(request.songTitle)

        // 1. Try resolving directly if it's already a JioSaavn song ID (never direct-query yt_ IDs)
        val isJioSaavnDirectId = !TrackIdentityMatcher.isExplicitYouTubeId(request.songId) &&
            ((request.providerHint == "jiosaavn" && request.songId.isNotBlank()) ||
                (request.providerHint == null && request.songId.all { it.isDigit() } && request.songId.length >= 6))
        if (isJioSaavnDirectId) {
            val details = jioSaavnClient.getSongDetails(request.songId)
            if (details != null) {
                val directEval = if (request.songTitle.isNotBlank()) {
                    TrackIdentityMatcher.evaluate(
                        requestedTitle = request.songTitle,
                        requestedArtist = request.artistName,
                        requestedDurationSec = request.durationSeconds,
                        candidate = TrackIdentityMatcher.CandidateTrack(
                            providerId = providerId,
                            providerTrackId = details.id,
                            title = details.title,
                            artist = details.artist,
                            album = details.album,
                            durationSeconds = details.durationSeconds,
                            channelName = details.label.ifBlank { "jiosaavn" },
                            language = details.language
                        ),
                        requestedLanguage = request.language,
                        requestedAlbum = request.albumName
                    )
                } else null
                val incompatible = !userWantsSpecialVersion &&
                    TrackIdentityMatcher.isKaraokeOrIncompatibleTrack(details.title, details.artist)
                val directMismatch = directEval != null && !directEval.isAccepted && (
                    directEval.titleScore < 0.45 ||
                        directEval.reason.contains("Version mismatch", ignoreCase = true) ||
                        directEval.reason.contains("Incompatible", ignoreCase = true) ||
                        directEval.reason.contains("Explicit artist mismatch", ignoreCase = true) ||
                        directEval.reason.contains("Conflicting language", ignoreCase = true)
                    )
                if (!incompatible && !directMismatch && passesLanguageCheck(request, details)) {
                    val streamUrl = jioSaavnClient.resolveStreamUrl(details, request.preferredQuality)
                    if (!streamUrl.isNullOrBlank()) {
                        val (deliveredQuality, deliveredBitrate) = resolveDeliveredQualityAndBitrate(
                            streamUrl = streamUrl,
                            has320kbps = details.has320kbps,
                            requestedQuality = request.preferredQuality
                        )
                        return@withContext ResolutionResult(
                            songId = request.songId,
                            streamUrl = streamUrl,
                            bitrateKbps = deliveredBitrate,
                            quality = deliveredQuality,
                            mimeType = "audio/mp4",
                            providerId = providerId,
                            expiryEpochMs = System.currentTimeMillis() + 86400000L,
                            requestId = reqId,
                            resolvedTitle = details.title,
                            resolvedArtist = details.artist
                        )
                    }
                }
            }
        }

        // 2. Search by cleaned title & artist for high-fidelity 320kbps stream match
        val queries = buildSearchQueries(request, userWantsSpecialVersion)

        for (query in queries) {
            val results = try {
                jioSaavnClient.searchSongs(query, limit = 10)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }

            // Filter out karaoke/BGM/incompatible tracks when user requested a regular vocal song
            val candidatePool = if (userWantsSpecialVersion) results else results.filter {
                !TrackIdentityMatcher.isKaraokeOrIncompatibleTrack(it.title, it.artist)
            }

            // Evaluate and prioritize candidates by matching rules and score
            val evaluatedCandidates = candidatePool.map { candidate ->
                val eval = TrackIdentityMatcher.evaluate(
                    requestedTitle = request.songTitle,
                    requestedArtist = request.artistName,
                    requestedDurationSec = request.durationSeconds,
                    candidate = TrackIdentityMatcher.CandidateTrack(
                        providerId = providerId,
                        providerTrackId = candidate.id,
                        title = candidate.title,
                        artist = candidate.artist,
                        album = candidate.album,
                        durationSeconds = candidate.durationSeconds,
                        channelName = candidate.label.ifBlank { "jiosaavn" },
                        language = candidate.language
                    ),
                    requestedLanguage = request.language,
                    requestedAlbum = request.albumName
                )
                Triple(candidate, eval, eval.matchScore)
            }

            val validCandidates = evaluatedCandidates
                .filter { (candidate, eval, _) ->
                    if (!eval.isAccepted || !passesLanguageCheck(request, candidate)) {
                        LofiQLogger.d(
                            LofiQLogger.Category.RESOLVER,
                            "[JIOSAAVN][reqId=$reqId] Rejected candidate '${candidate.title}' by '${candidate.artist}' for request '${request.songTitle}' by '${request.artistName}' (${eval.reason})"
                        )
                        false
                    } else {
                        true
                    }
                }
                .sortedByDescending { it.third }

            for ((candidate, eval, _) in validCandidates) {
                val streamUrl = jioSaavnClient.resolveStreamUrl(candidate, request.preferredQuality)
                if (!streamUrl.isNullOrBlank()) {
                    val (deliveredQuality, deliveredBitrate) = resolveDeliveredQualityAndBitrate(
                        streamUrl = streamUrl,
                        has320kbps = candidate.has320kbps,
                        requestedQuality = request.preferredQuality
                    )
                    LofiQLogger.i(
                        LofiQLogger.Category.RESOLVER,
                        "[JIOSAAVN][reqId=$reqId] Resolved verified ${deliveredBitrate}kbps stream for '${request.songTitle}' -> '${candidate.title}' [${eval.matchTier}] in ${System.currentTimeMillis() - startTime}ms (score=${String.format(java.util.Locale.US, "%.2f", eval.matchScore)})"
                    )
                    return@withContext ResolutionResult(
                        songId = request.songId,
                        streamUrl = streamUrl,
                        bitrateKbps = deliveredBitrate,
                        quality = deliveredQuality,
                        mimeType = "audio/mp4",
                        providerId = providerId,
                        expiryEpochMs = System.currentTimeMillis() + 86400000L,
                        requestId = reqId,
                        resolvedTitle = candidate.title,
                        resolvedArtist = candidate.artist
                    )
                }
            }
        }

        throw ResolverException.SourceUnavailable(
            songId = request.songId,
            reason = "No verified JioSaavn stream match found for: '${request.songTitle}' by '${request.artistName}'"
        )
    }

    private fun resolveDeliveredQualityAndBitrate(
        streamUrl: String,
        has320kbps: Boolean,
        requestedQuality: AudioQuality
    ): Pair<AudioQuality, Int> {
        val lower = streamUrl.lowercase()
        return when {
            lower.contains("_96.") -> AudioQuality.DATA_SAVER to 96
            lower.contains("_160.") -> AudioQuality.STANDARD to 160
            lower.contains("_320.") -> AudioQuality.HIGH to 320
            requestedQuality == AudioQuality.DATA_SAVER -> AudioQuality.DATA_SAVER to 96
            requestedQuality == AudioQuality.STANDARD || !has320kbps -> AudioQuality.STANDARD to 160
            else -> AudioQuality.HIGH to 320
        }
    }

    private fun passesLanguageCheck(request: ResolveRequest, candidate: JioSaavnSong): Boolean {
        val explicitReqLang = request.language.trim().lowercase()
        val explicitCandLang = candidate.language.trim().lowercase()
        if (explicitReqLang.isNotBlank() &&
            explicitCandLang.isNotBlank() &&
            explicitReqLang != "unknown" &&
            explicitCandLang != "unknown" &&
            explicitReqLang != explicitCandLang
        ) {
            return false
        }

        val languages = listOf("tamil", "telugu", "hindi", "malayalam", "kannada", "punjabi", "bengali", "marathi")
        val reqFull = "${request.songTitle} ${request.albumName} ${request.artistName} $explicitReqLang".lowercase()
        val candFull = "${candidate.title} ${candidate.album} ${candidate.artist} $explicitCandLang".lowercase()

        for (lang in languages) {
            val reqSpecifiesLang = reqFull.contains("($lang)") || reqFull.contains("[$lang]") || reqFull.contains(" $lang") || explicitReqLang == lang
            val candSpecifiesLang = candFull.contains("($lang)") || candFull.contains("[$lang]") || candFull.contains(" $lang") || explicitCandLang == lang

            if (candSpecifiesLang && !reqSpecifiesLang) {
                val reqIsOtherLang = languages.any { other -> other != lang && (reqFull.contains(other) || explicitReqLang == other) }
                if (reqIsOtherLang) return false
            }
        }
        return true
    }

    internal fun buildSearchQueries(
        request: ResolveRequest,
        userWantsSpecialVersion: Boolean
    ): List<String> {
        val decodedTitle = decodeBasicHtmlEntities(request.songTitle).trim()
        val decodedArtist = decodeBasicHtmlEntities(request.artistName)
            .replace(LABEL_OR_NOISE_ARTIST_REGEX, "")
            .replace(DURATION_SUFFIX_REGEX, "")
            .trim()
        val decodedAlbum = decodeBasicHtmlEntities(request.albumName).trim()

        val cleanTitle = cleanSongTitle(decodedTitle, preserveSpecialVersion = userWantsSpecialVersion)
            .ifBlank { decodedTitle.lowercase() }
        val cleanAlbum = cleanAlbumTitle(decodedAlbum)

        val artistTokens = decodedArtist
            .split(ARTIST_QUERY_SPLIT_REGEX)
            .map { it.trim() }
            .filter { token ->
                token.isNotBlank() && !TrackIdentityMatcher.isGenericArtist(token)
            }
        val primaryArtist = artistTokens.firstOrNull().orEmpty()
        val compactMultiArtist = artistTokens.take(2).joinToString(" ").trim()

        // JioSaavn search accuracy degrades when `&`, commas, or soundtrack suffixes pollute `q`;
        // query cleanly with primary artist first, then clean album, and always keep clean title fallback.
        return buildList {
            if (userWantsSpecialVersion && decodedTitle.isNotBlank()) {
                if (primaryArtist.isNotBlank()) add("$decodedTitle $primaryArtist".trim())
                add(decodedTitle)
            }
            if (primaryArtist.isNotBlank()) add("$cleanTitle $primaryArtist".trim())
            if (cleanAlbum.isNotBlank() && !cleanAlbum.equals(cleanTitle, ignoreCase = true)) {
                add("$cleanTitle $cleanAlbum".trim())
            }
            if (compactMultiArtist.isNotBlank() && !compactMultiArtist.equals(primaryArtist, ignoreCase = true)) {
                add("$cleanTitle $compactMultiArtist".trim())
            }
            add(cleanTitle)
            if (decodedTitle.isNotBlank() && !decodedTitle.equals(cleanTitle, ignoreCase = true)) {
                add(decodedTitle)
            }
        }.filter { it.isNotBlank() }.distinctBy { it.lowercase() }.take(4)
    }

    private fun cleanAlbumTitle(album: String): String {
        if (album.isBlank()) return ""
        return album
            .replace(FROM_MOVIE_BRACKET_REGEX, "")
            .replace(ALBUM_NOISE_REGEX, "")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
    }

    private fun cleanSongTitle(title: String, preserveSpecialVersion: Boolean = false): String {
        var cleaned = title
            .replace(FROM_MOVIE_BRACKET_REGEX, "")
            .replace(OFFICIAL_LYRIC_MEDIA_REGEX, "")
            .replace(QUALITY_BRACKET_REGEX, "")
            .replace(FEAT_TAIL_REGEX, "")
        if (!preserveSpecialVersion) {
            cleaned = cleaned
                .replace(REMIX_BRACKET_REGEX, "")
                .replace(PIPE_DASH_TAIL_REGEX, "")
                .replace(VIDEO_REMIX_WORDS_REGEX, "")
        } else {
            cleaned = cleaned
                .replace(PIPE_DASH_SPLIT_REGEX, " ")
                .replace(VIDEO_WORDS_REGEX, "")
        }
        return cleaned
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
            .lowercase()
    }

    override suspend fun search(query: String, page: Int, limit: Int): List<Song> {
        return jioSaavnClient.searchSongs(query, limit).map { it.toSong() }
    }

    override suspend fun getSongDetails(songId: String): Song? {
        return jioSaavnClient.getSongDetails(songId)?.toSong()
    }

    override suspend fun getTrending(page: Int, limit: Int): List<Song> {
        return jioSaavnClient.searchSongs("Top Hits 2026", limit).map { it.toSong() }
    }
}
