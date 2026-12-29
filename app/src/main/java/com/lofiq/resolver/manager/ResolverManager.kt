package com.lofiq.resolver.manager

import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.common.LofiQLogger
import com.lofiq.core.model.AudioQuality
import com.lofiq.resolver.cache.ResolutionCache
import com.lofiq.resolver.core.*
import com.lofiq.resolver.providers.ProviderAdapter
import kotlinx.coroutines.*
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ResolverManager @Inject constructor(
    private val providers: Set<@JvmSuppressWildcards ProviderAdapter>,
    private val cache: ResolutionCache,
    private val streamValidator: StreamValidator,
    private val dispatchers: DispatcherProvider
) : Resolver {

    private class InFlightEntry(
        val deferred: Deferred<ResolutionResult>,
        val waiters: AtomicInteger = AtomicInteger(0)
    )

    // Ref-counted in-flight deduplication: merges concurrent requests for the same key while
    // aborting orphan network calls immediately if every awaiting caller is cancelled (e.g. rapid skips).
    private val inFlightResolutions = ConcurrentHashMap<String, InFlightEntry>()
    private val managerScope = CoroutineScope(SupervisorJob() + dispatchers.io)

    suspend fun invalidateCache(songId: String, quality: AudioQuality) {
        cache.invalidate("${songId}_${quality.name}")
    }

    override suspend fun resolve(request: ResolveRequest): ResolutionResult = withContext(dispatchers.io) {
        val reqId = request.requestId ?: UUID.randomUUID().toString().take(8)
        val cacheKey = "${request.songId}_${request.preferredQuality.name}"
        val startTime = System.currentTimeMillis()

        // 1. Check Resolution Cache (Memory + DB) with strict recording & policy identity validation
        val cached = cache.get(cacheKey)
        if (cached != null && isCacheEntryCompatible(request, cached)) {
            val duration = System.currentTimeMillis() - startTime
            LofiQLogger.i(
                LofiQLogger.Category.RESOLVER,
                "[RESOLVER][reqId=$reqId] CACHE_HIT songId=${request.songId} provider=${cached.providerId} duration=${duration}ms bitrate=${cached.bitrateKbps}kbps mime=${cached.mimeType}"
            )
            return@withContext cached.copy(requestId = reqId)
        } else if (cached != null) {
            LofiQLogger.w(
                LofiQLogger.Category.RESOLVER,
                "[RESOLVER][reqId=$reqId] CACHE_REJECTED_IDENTITY songId=${request.songId} cachedSongId=${cached.songId} cachedProvider=${cached.providerId}"
            )
            cache.invalidate(cacheKey)
        }

        // 2. Reference-counted In-flight Request Deduplication
        val entry = inFlightResolutions.compute(cacheKey) { _, existing ->
            val target = if (existing != null && existing.deferred.isActive) {
                LofiQLogger.d(
                    LofiQLogger.Category.RESOLVER,
                    "[RESOLVER][reqId=$reqId] IN_FLIGHT_REUSE for songId=${request.songId}"
                )
                existing
            } else {
                InFlightEntry(
                    deferred = managerScope.async {
                        executeResolutionPipeline(request.copy(requestId = reqId), cacheKey)
                    }
                )
            }
            target.waiters.incrementAndGet()
            target
        }!!

        try {
            entry.deferred.await()
        } finally {
            val remaining = entry.waiters.decrementAndGet()
            if (remaining <= 0) {
                inFlightResolutions.remove(cacheKey, entry)
                if (!entry.deferred.isCompleted) {
                    entry.deferred.cancel()
                }
            }
        }
    }

    private suspend fun executeResolutionPipeline(
        request: ResolveRequest,
        cacheKey: String
    ): ResolutionResult {
        val reqId = request.requestId ?: UUID.randomUUID().toString().take(8)
        val pipelineStart = System.currentTimeMillis()

        LofiQLogger.i(
            LofiQLogger.Category.RESOLVER,
            "[RESOLVER][reqId=$reqId] STATE=REQUESTED songId=${request.songId} title='${request.songTitle}' artist='${request.artistName}' quality=${request.preferredQuality}"
        )

        return withTimeoutOrNull(request.timeoutMs) {
            val extractedYoutubeId = TrackIdentityMatcher.extractYouTubeVideoId(request.songId)
            val isExplicitYtId = TrackIdentityMatcher.isExplicitYouTubeId(request.songId)
            val isJioSaavnId = request.providerHint == "jiosaavn" ||
                (!isExplicitYtId && request.songId.all { it.isDigit() } && request.songId.length >= 6)

            // Priority preserves user-selected source first (exact YouTube ID for YouTube tracks,
            // direct JioSaavn 320kbps ID/match for JioSaavn tracks), falling back strictly via identity verification.
            // If a provider already failed during playback (failedProviderId), keep it as a final PO-Token/retry fallback
            // behind un-failed providers instead of removing it completely.
            val eligibleProviders = providers
                .filter { it.canHandle(request) }
                .sortedWith(
                    compareBy { provider ->
                        when {
                            request.failedProviderId != null && provider.providerId == request.failedProviderId -> 20
                            request.providerHint != null && provider.providerId == request.providerHint -> 0
                            isExplicitYtId && provider.providerId == "youtube" -> 1
                            isJioSaavnId && provider.providerId == "jiosaavn" -> 1
                            request.providerHint != null && provider.providerId != request.providerHint -> {
                                when (provider.providerId) {
                                    "jiosaavn" -> 10
                                    "youtube" -> 11
                                    "piped" -> 12
                                    "direct_http" -> 13
                                    else -> 14
                                }
                            }
                            request.songTitle.isNotBlank() && provider.providerId == "jiosaavn" -> 2
                            extractedYoutubeId != null && provider.providerId == "youtube" -> 2
                            provider.providerId == "youtube" -> 3
                            provider.providerId == "piped" -> 4
                            provider.providerId == "direct_http" -> 5
                            else -> 6
                        }
                    }
                )

            if (eligibleProviders.isEmpty()) {
                val error = ResolverException.ProviderNotFound(request.providerHint ?: "any")
                LofiQLogger.w(LofiQLogger.Category.RESOLVER, "[RESOLVER][reqId=$reqId] STATE=FAILED reason=NO_ELIGIBLE_PROVIDERS for ${request.songId}")
                throw error
            }

            val attemptSummaries = mutableListOf<ProviderAttemptSummary>()

            for ((providerIndex, provider) in eligibleProviders.withIndex()) {
                // DirectHttp queries JioSaavn autocomplete; skip redundantly if JioSaavn already missed this track
                if (provider.providerId == "direct_http" &&
                    !request.songId.startsWith("http://") &&
                    !request.songId.startsWith("https://") &&
                    attemptSummaries.any { it.providerId == "jiosaavn" }
                ) {
                    continue
                }
                val hasRemainingFallback = request.allowFallback && providerIndex < eligibleProviders.lastIndex
                val providerStart = System.currentTimeMillis()
                var retryCount = 0
                // Avoid double-retrying primary providers when fallback providers are waiting
                val maxRetries = if (hasRemainingFallback) 0 else 1

                while (retryCount <= maxRetries) {
                    try {
                        val currentRemaining = request.timeoutMs - (System.currentTimeMillis() - pipelineStart)
                        val providerTimeout = when (provider.providerId) {
                            "youtube" -> when {
                                request.forceYouTubePoToken -> maxOf(9_000L, minOf(12_000L, currentRemaining))
                                hasRemainingFallback -> minOf(5_000L, maxOf(3_500L, currentRemaining - 2_500L))
                                else -> maxOf(6_500L, minOf(10_000L, currentRemaining))
                            }
                            else -> minOf(7_000L, maxOf(2_500L, currentRemaining))
                        }

                        LofiQLogger.i(
                            LofiQLogger.Category.RESOLVER,
                            "[RESOLVER][reqId=$reqId] STATE=PRIMARY_PROVIDER_RESOLUTION provider=${provider.providerId} (${provider.displayName}) try=${retryCount + 1}"
                        )

                        val result = withTimeoutOrNull(providerTimeout) {
                            provider.resolve(request)
                        } ?: throw ResolverException.Timeout(providerTimeout)

                        // Stream Validation
                        LofiQLogger.i(
                            LofiQLogger.Category.RESOLVER,
                            "[RESOLVER][reqId=$reqId] STATE=STREAM_VALIDATION provider=${provider.providerId} url=${result.streamUrl.take(60)}..."
                        )

                        val isValid = streamValidator.validateStream(result.streamUrl, result.headers)
                        if (!isValid) {
                            LofiQLogger.w(
                                LofiQLogger.Category.RESOLVER,
                                "[RESOLVER][reqId=$reqId] STREAM_VALIDATION_FAILED provider=${provider.providerId} url=${result.streamUrl.take(60)}..."
                            )
                            attemptSummaries.add(
                                ProviderAttemptSummary(
                                    providerId = provider.providerId,
                                    outcome = ResolverOutcome.STREAM_VALIDATION_FAILED,
                                    reason = "Validation probe rejected stream URL",
                                    latencyMs = System.currentTimeMillis() - providerStart
                                )
                            )
                            break // Fall back to next eligible provider in priority chain
                        }

                        // Store in ResolutionCache anchored to request.songId and return verified result
                        val finalResult = result.copy(
                            songId = request.songId,
                            requestId = reqId,
                            resolvedTitle = result.resolvedTitle.ifBlank { request.songTitle },
                            resolvedArtist = result.resolvedArtist.ifBlank { request.artistName },
                            cachePolicyVersion = ResolutionResult.CURRENT_POLICY_VERSION
                        )
                        cache.put(cacheKey, finalResult)

                        val totalDuration = System.currentTimeMillis() - pipelineStart
                        LofiQLogger.i(
                            LofiQLogger.Category.RESOLVER,
                            "[RESOLVER][reqId=$reqId] STATE=PLAYBACK_CONFIRMED songId=${finalResult.songId} provider=${finalResult.providerId} duration=${totalDuration}ms bitrate=${finalResult.bitrateKbps}kbps mime=${finalResult.mimeType}"
                        )
                        return@withTimeoutOrNull finalResult

                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        val duration = System.currentTimeMillis() - providerStart
                        val outcome = when (e) {
                            is ResolverException.AuthRequired -> ResolverOutcome.AUTHENTICATION_REQUIRED
                            is ResolverException.RateLimited -> ResolverOutcome.RATE_LIMITED
                            is ResolverException.Timeout -> ResolverOutcome.NETWORK_TIMEOUT
                            is ResolverException.NetworkError -> ResolverOutcome.NETWORK_ERROR
                            is ResolverException.ExtractionError -> ResolverOutcome.EXTRACTION_FAILED
                            is ResolverException.SourceUnavailable -> ResolverOutcome.SOURCE_UNAVAILABLE
                            else -> ResolverOutcome.SOURCE_UNAVAILABLE
                        }

                        val reason = e.message ?: e.javaClass.simpleName
                        attemptSummaries.add(
                            ProviderAttemptSummary(
                                providerId = provider.providerId,
                                outcome = outcome,
                                reason = reason,
                                latencyMs = duration
                            )
                        )

                        LofiQLogger.w(
                            LofiQLogger.Category.RESOLVER,
                            "[RESOLVER][reqId=$reqId] PROVIDER_FAILED provider=${provider.providerId} outcome=$outcome reason=$reason duration=${duration}ms"
                        )

                        // Retry only on transient network glitches
                        if ((outcome == ResolverOutcome.NETWORK_ERROR || outcome == ResolverOutcome.NETWORK_TIMEOUT) && retryCount < maxRetries) {
                            retryCount++
                            delay(200)
                            continue
                        }

                        // Non-recoverable or retry exhausted -> advance to next provider
                        break
                    }
                }

                if (!request.allowFallback) {
                    break
                }
            }

            val totalDuration = System.currentTimeMillis() - pipelineStart
            LofiQLogger.e(
                LofiQLogger.Category.RESOLVER,
                "[RESOLVER][reqId=$reqId] STATE=FAILED ALL_PROVIDERS_FAILED songId=${request.songId} attempts=${attemptSummaries.size} duration=${totalDuration}ms"
            )
            throw ResolverException.AllProvidersFailed(request.songId, attemptSummaries)
        } ?: throw ResolverException.Timeout(request.timeoutMs)
    }

    private fun isCacheEntryCompatible(request: ResolveRequest, cached: ResolutionResult): Boolean {
        val songIdMatches = cached.songId == request.songId ||
            cached.songId == TrackIdentityMatcher.extractYouTubeVideoId(request.songId)
        if (!songIdMatches) return false
        if (cached.isExpired || cached.cachePolicyVersion < ResolutionResult.CURRENT_POLICY_VERSION) return false
        if (request.forceYouTubePoToken &&
            cached.providerId == "youtube" &&
            !cached.streamUrl.contains("pot=", ignoreCase = true)
        ) {
            return false
        }
        if (!request.allowFallback && request.providerHint != null && cached.providerId != request.providerHint) {
            return false
        }
        if (cached.resolvedTitle.isNotBlank() && request.songTitle.isNotBlank()) {
            val eval = TrackIdentityMatcher.evaluate(
                requestedTitle = request.songTitle,
                requestedArtist = request.artistName,
                requestedDurationSec = request.durationSeconds,
                candidate = TrackIdentityMatcher.CandidateTrack(
                    providerId = cached.providerId,
                    providerTrackId = cached.songId,
                    title = cached.resolvedTitle,
                    artist = cached.resolvedArtist,
                    durationSeconds = cached.durationMs / 1000L,
                    language = request.language
                ),
                requestedLanguage = request.language,
                requestedAlbum = request.albumName
            )
            if (!eval.isAccepted) return false
        }
        return true
    }
}

