package com.lofiq.resolver.providers.youtube

import com.lofiq.core.common.LofiQLogger
import com.lofiq.core.model.Song
import com.lofiq.resolver.core.ResolveRequest
import com.lofiq.resolver.core.ResolutionResult
import com.lofiq.resolver.core.ResolverException
import com.lofiq.resolver.core.TrackIdentityMatcher
import com.lofiq.resolver.providers.ProviderAdapter
import com.lofiq.resolver.providers.ProviderCapabilities
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class YouTubeResolver private constructor(
    private val metadataProvider: YouTubeMetadataProvider,
    private val streamExtractor: YouTubeStreamExtractor,
    private val streamValidator: com.lofiq.resolver.core.StreamValidator?,
    @Suppress("UNUSED_PARAMETER") marker: Unit
) : ProviderAdapter {

    @Inject
    constructor(
        metadataProvider: YouTubeMetadataProvider,
        streamExtractor: YouTubeStreamExtractor,
        streamValidator: com.lofiq.resolver.core.StreamValidator
    ) : this(
        metadataProvider = metadataProvider,
        streamExtractor = streamExtractor,
        streamValidator = streamValidator,
        marker = Unit
    )

    constructor(
        metadataProvider: YouTubeMetadataProvider,
        streamExtractor: YouTubeStreamExtractor
    ) : this(
        metadataProvider = metadataProvider,
        streamExtractor = streamExtractor,
        streamValidator = null,
        marker = Unit
    )

    override val providerId: String = "youtube"
    override val displayName: String = "LofiQ Embedded YouTube Resolver"

    override val capabilities: ProviderCapabilities = ProviderCapabilities(
        supportsSearch = true,
        supportsTrending = true,
        supportedBitrates = listOf(50, 70, 128, 160),
        requiresHeaders = false
    )

    override suspend fun canHandle(request: ResolveRequest): Boolean {
        return request.providerHint == null || request.providerHint == providerId || request.providerHint == "spotify" || request.songTitle.isNotBlank()
    }

    private data class CandidateRef(
        val videoId: String,
        val title: String,
        val artist: String
    )

    override suspend fun resolve(request: ResolveRequest): ResolutionResult {
        LofiQLogger.i(LofiQLogger.Category.RESOLVER, "YouTubeResolver: resolving request for '${request.songTitle}' [id: ${request.songId}]")

        val candidates = mutableListOf<CandidateRef>()

        // Check if songId is a direct 11-char YouTube video ID (raw or yt_-prefixed)
        val directVideoId = TrackIdentityMatcher.extractYouTubeVideoId(request.songId)
        if (directVideoId != null) {
            candidates.add(CandidateRef(directVideoId, request.songTitle, request.artistName))
        }

        // Search candidates by title and artist if needed
        val query = "${request.songTitle} ${request.artistName}".trim()
        if (candidates.isEmpty() && query.isNotBlank()) {
            searchAndAddCandidates(query, request, candidates)
        }
        if (candidates.isEmpty() && query.isNotBlank()) {
            val fallbackQuery = "$query official audio".trim()
            searchAndAddCandidates(fallbackQuery, request, candidates)
        }

        if (candidates.isEmpty()) {
            throw ResolverException.SourceUnavailable(
                request.songId,
                "No YouTube audio match found matching identity for: '${request.songTitle}' by '${request.artistName}'"
            )
        }

        var lastException: Exception? = null
        var index = 0
        var didFallbackSearch = false
        val maxCandidates = 3
        while (index < candidates.size && index < maxCandidates) {
            val candidateRef = candidates[index]
            val candidateId = candidateRef.videoId
            try {
                val updatedRequest = request.copy(songId = candidateId)
                val perCandidateTimeoutMs = when {
                    request.forceYouTubePoToken -> 11_500L
                    request.allowFallback -> 4_500L
                    else -> 6_000L
                }
                val result = kotlinx.coroutines.withTimeoutOrNull(perCandidateTimeoutMs) {
                    streamExtractor.extractAudioStream(updatedRequest)
                } ?: throw ResolverException.Timeout(perCandidateTimeoutMs)

                // Verify candidate stream reaches valid playable audio before returning
                if (streamValidator != null) {
                    val isValid = streamValidator.validateStream(result.streamUrl, result.headers)
                    if (!isValid) {
                        throw ResolverException.ExtractionError(
                            candidateId,
                            "Stream validation probe rejected candidate $candidateId"
                        )
                    }
                }

                LofiQLogger.i(LofiQLogger.Category.RESOLVER, "YouTubeResolver successfully resolved candidate $candidateId for '${request.songTitle}'")
                return result.copy(
                    resolvedTitle = result.resolvedTitle.ifBlank { candidateRef.title },
                    resolvedArtist = result.resolvedArtist.ifBlank { candidateRef.artist }
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                lastException = e
                LofiQLogger.w(LofiQLogger.Category.RESOLVER, "Candidate $candidateId failed: ${e.message}, trying next candidate...")

                // If direct video ID candidate failed and fallback search is allowed, search strictly via identity verification
                if (!didFallbackSearch && candidates.size <= 1 && request.allowFallback && query.isNotBlank()) {
                    didFallbackSearch = true
                    searchAndAddCandidates(query, request, candidates)
                    if (candidates.size <= 1) {
                        val cleanTitle = TrackIdentityMatcher.normalize(request.songTitle)
                        val primaryArtist = TrackIdentityMatcher.extractArtistNames(request.artistName).firstOrNull().orEmpty()
                        val cleanQuery = "$cleanTitle $primaryArtist".trim()
                        if (cleanQuery.isNotBlank() && !cleanQuery.equals(query, ignoreCase = true)) {
                            searchAndAddCandidates(cleanQuery, request, candidates)
                        }
                    }
                }
            }
            index++
        }

        throw lastException ?: ResolverException.SourceUnavailable(
            request.songId,
            "All candidate streams failed for '${request.songTitle}'"
        )
    }

    private suspend fun searchAndAddCandidates(
        query: String,
        request: ResolveRequest,
        candidates: MutableList<CandidateRef>
    ) {
        if (query.isBlank()) return
        val searchResults = try {
            metadataProvider.searchSongs(query, limit = 10)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }

        val userWantsSpecialVersion = TrackIdentityMatcher.userRequestsSpecialVersion(request.songTitle)

        // Strictly validate candidate identity against the requested track
        val validCandidates = searchResults.filter { candidate ->
            userWantsSpecialVersion || !TrackIdentityMatcher.isKaraokeOrIncompatibleTrack(candidate.title, candidate.artist)
        }.mapNotNull { candidate ->
            val eval = com.lofiq.resolver.core.TrackIdentityMatcher.evaluate(
                requestedTitle = request.songTitle,
                requestedArtist = request.artistName,
                requestedDurationSec = request.durationSeconds,
                candidate = com.lofiq.resolver.core.TrackIdentityMatcher.CandidateTrack(
                    providerId = providerId,
                    providerTrackId = candidate.id,
                    title = candidate.title,
                    artist = candidate.artist,
                    album = candidate.album,
                    durationSeconds = candidate.durationSeconds,
                    channelName = candidate.artist,
                    language = candidate.language
                ),
                requestedLanguage = request.language,
                requestedAlbum = request.albumName
            )
            if (eval.isAccepted) {
                val canonicalVideoId = TrackIdentityMatcher.extractYouTubeVideoId(candidate.id) ?: candidate.id
                CandidateRef(canonicalVideoId, candidate.title, candidate.artist) to eval.matchScore
            } else {
                LofiQLogger.d(
                    LofiQLogger.Category.RESOLVER,
                    "YouTubeResolver: rejected candidate '${candidate.title}' by '${candidate.artist}' (${eval.reason})"
                )
                null
            }
        }.sortedByDescending { it.second }

        validCandidates.forEach { (candRef, _) ->
            if (candidates.none { it.videoId == candRef.videoId }) {
                candidates.add(candRef)
            }
        }
    }

    override suspend fun search(query: String, page: Int, limit: Int): List<Song> {
        return metadataProvider.searchSongs(query, limit)
    }

    override suspend fun getSongDetails(songId: String): Song? {
        // Construct Song metadata from YouTube videoId
        return Song(
            id = songId,
            title = "YouTube Track",
            artist = "YouTube Music",
            artworkUrl = "https://i.ytimg.com/vi/$songId/hqdefault.jpg",
            highResArtworkUrl = "https://i.ytimg.com/vi/$songId/hqdefault.jpg",
            providerId = providerId
        )
    }

    override suspend fun getTrending(page: Int, limit: Int): List<Song> {
        return metadataProvider.getTrendingSongs(limit)
    }
}
