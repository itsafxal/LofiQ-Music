package com.lofiq.core.common

import com.lofiq.resolver.core.ResolverException
import com.lofiq.resolver.core.ResolverOutcome
import kotlinx.coroutines.delay

/**
 * Pure, testable bounded exponential backoff policy for automatic network recovery
 * across playback re-resolution, search recovery, feed sync, and download resumption.
 */
object BoundedNetworkRetryPolicy {
    const val DEFAULT_BASE_DELAY_MS = 1_200L
    const val DEFAULT_MAX_DELAY_MS = 16_000L
    const val DEFAULT_MAX_ATTEMPTS = 4

    /**
     * Computes deterministic delay for [attemptIndex] (0-based).
     */
    fun computeDelayMs(
        attemptIndex: Int,
        baseDelayMs: Long = DEFAULT_BASE_DELAY_MS,
        maxDelayMs: Long = DEFAULT_MAX_DELAY_MS
    ): Long {
        val safeAttempt = attemptIndex.coerceIn(0, 10)
        val multiplier = 1L shl safeAttempt
        val raw = baseDelayMs.saturatingMultiply(multiplier)
        return raw.coerceAtMost(maxDelayMs).coerceAtLeast(0L)
    }

    /**
     * Returns whether another retry should be executed for [attemptIndex] (0-based).
     */
    fun canRetry(attemptIndex: Int, maxAttempts: Int = DEFAULT_MAX_ATTEMPTS): Boolean {
        return attemptIndex in 0 until maxAttempts
    }

    /**
     * Suspends for the bounded backoff delay corresponding to [attemptIndex].
     */
    suspend fun awaitBackoff(
        attemptIndex: Int,
        baseDelayMs: Long = DEFAULT_BASE_DELAY_MS,
        maxDelayMs: Long = DEFAULT_MAX_DELAY_MS
    ) {
        val waitMs = computeDelayMs(attemptIndex, baseDelayMs, maxDelayMs)
        if (waitMs > 0L) {
            delay(waitMs)
        }
    }

    private fun Long.saturatingMultiply(other: Long): Long {
        if (this == 0L || other == 0L) return 0L
        return if (this > Long.MAX_VALUE / other) Long.MAX_VALUE else this * other
    }
}

/**
 * Classifies exceptions / error causes to distinguish recoverable network drops or expired
 * stream URLs from permanent local file corruption or user cancellation.
 */
object NetworkErrorClassifier {
    fun isLikelyNetworkFailure(throwable: Throwable?): Boolean {
        var cur = throwable
        var depth = 0
        while (cur != null && depth < 8) {
            if (cur is ResolverException.NetworkError || cur is ResolverException.Timeout) {
                return true
            }
            if (cur is ResolverException.AllProvidersFailed) {
                val hasNetworkAttempt = cur.attempts.any { attempt ->
                    attempt.outcome == ResolverOutcome.NETWORK_ERROR ||
                        attempt.outcome == ResolverOutcome.NETWORK_TIMEOUT ||
                        isNetworkMessage(attempt.reason)
                }
                if (hasNetworkAttempt) return true
            }
            if (cur is java.net.UnknownHostException ||
                cur is java.net.ConnectException ||
                cur is java.net.SocketTimeoutException ||
                cur is java.net.SocketException ||
                cur is java.io.InterruptedIOException ||
                cur is javax.net.ssl.SSLException ||
                cur is java.net.NoRouteToHostException
            ) {
                return true
            }
            val msg = cur.message?.lowercase().orEmpty()
            if (isNetworkMessage(msg)) {
                return true
            }
            cur = cur.cause
            depth++
        }
        return false
    }

    private fun isNetworkMessage(rawMessage: String?): Boolean {
        val msg = rawMessage?.lowercase().orEmpty()
        if (msg.isBlank()) return false
        return msg.contains("unable to resolve host") ||
            msg.contains("failed to connect") ||
            msg.contains("network is unreachable") ||
            msg.contains("software caused connection abort") ||
            msg.contains("connection reset") ||
            msg.contains("timeout") ||
            msg.contains("timed out") ||
            msg.contains("broken pipe") ||
            msg.contains("eof") ||
            msg.contains("http 5") ||
            msg.contains("http 403") ||
            msg.contains("http 410") ||
            msg.contains("http 429") ||
            msg.contains("response code: 403") ||
            msg.contains("response code: 410") ||
            msg.contains("response code: 50") ||
            msg.contains("internet") ||
            msg.contains("offline") ||
            msg.contains("no address associated")
    }

    fun isLocalTrackIdentifier(
        providerId: String,
        songId: String,
        sourceUrl: String
    ): Boolean {
        return providerId == "local" ||
            providerId == "local_download" ||
            songId.startsWith("content://") ||
            songId.startsWith("file://") ||
            sourceUrl.startsWith("content://") ||
            sourceUrl.startsWith("file://") ||
            (sourceUrl.isNotBlank() && !sourceUrl.startsWith("http://", ignoreCase = true) && !sourceUrl.startsWith("https://", ignoreCase = true) && sourceUrl.startsWith("/"))
    }
}
