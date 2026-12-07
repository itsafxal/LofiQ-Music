package com.lofiq.data.download

import com.lofiq.core.common.BoundedNetworkRetryPolicy
import com.lofiq.core.common.NetworkErrorClassifier

/**
 * Pure JVM-testable helpers governing partial download persistence, HTTP Range requests,
 * Content-Range / Retry-After validation, representation compatibility across expired URLs,
 * and automatic waiting-for-network resumption decisions.
 */
object DownloadRecoveryPolicy {

    private val CONTENT_RANGE_BYTES_REGEX = Regex("""^bytes\s+(\d+)-(\d+)/(\d+|\*)$""", RegexOption.IGNORE_CASE)
    private val CONTENT_RANGE_UNSATISFIED_REGEX = Regex("""^bytes\s+\*/(\d+)$""", RegexOption.IGNORE_CASE)

    data class ParsedContentRange(
        val start: Long,
        val end: Long,
        val totalLength: Long // -1L when '*' or unsatisfied
    )

    /**
     * Computes deterministic partial file name for [songId] so retries can inspect
     * existing downloaded bytes without colliding across tracks or leaving orphaned names.
     */
    fun partialFileNameForSong(songId: String): String {
        val sanitized = songId.replace(Regex("""[^a-zA-Z0-9_-]"""), "_")
        return "lofiq_dl_${sanitized}_${songId.hashCode()}.part"
    }

    /**
     * Returns whether an existing partial file can be resumed via HTTP `Range` header.
     */
    fun shouldRequestByteRange(existingBytes: Long, sameResolvedUrl: Boolean): Boolean {
        return sameResolvedUrl && existingBytes > 0L
    }

    /**
     * Given an HTTP status code when a `Range` request was sent, determines whether to append
     * to existing bytes (`206`) or truncate and write cleanly from byte `0` (`200`).
     */
    fun isAppendPartialResponse(httpCode: Int, sentRangeRequest: Boolean): Boolean {
        return sentRangeRequest && httpCode == 206
    }

    /**
     * Classifies whether a download failure is network-related and should transition to
     * [DownloadState.WAITING_FOR_NETWORK] instead of terminal failure.
     */
    fun shouldWaitForNetwork(
        isOnlineValidated: Boolean,
        error: Throwable?,
        attemptIndex: Int
    ): Boolean {
        if (!isOnlineValidated) return true
        return NetworkErrorClassifier.isLikelyNetworkFailure(error) &&
            BoundedNetworkRetryPolicy.canRetry(attemptIndex)
    }

    fun parseContentRangeHeader(header: String?): ParsedContentRange? {
        if (header.isNullOrBlank()) return null
        val trimmed = header.trim()
        CONTENT_RANGE_BYTES_REGEX.matchEntire(trimmed)?.let { m ->
            val start = m.groupValues[1].toLongOrNull() ?: return null
            val end = m.groupValues[2].toLongOrNull() ?: return null
            val total = m.groupValues[3].let { raw -> if (raw == "*") -1L else raw.toLongOrNull() ?: return null }
            return ParsedContentRange(start = start, end = end, totalLength = total)
        }
        CONTENT_RANGE_UNSATISFIED_REGEX.matchEntire(trimmed)?.let { m ->
            val total = m.groupValues[1].toLongOrNull() ?: return null
            return ParsedContentRange(start = -1L, end = -1L, totalLength = total)
        }
        return null
    }

    fun parseRetryAfterMs(header: String?, maxCapMs: Long = 60_000L): Long {
        val seconds = header?.trim()?.toLongOrNull() ?: return 5_000L
        if (seconds <= 0L) return 1_000L
        return (seconds * 1_000L).coerceAtMost(maxCapMs)
    }

    /**
     * Verifies whether a freshly resolved stream URL matches the existing partial download's
     * container, codec, bitrate, and total byte size before resuming mid-file.
     */
    fun isRepresentationCompatible(
        previousCodec: String?,
        newCodec: String?,
        previousContainer: String?,
        newContainer: String?,
        previousBitrateKbps: Int?,
        newBitrateKbps: Int?,
        previousExpectedBytes: Long,
        newExpectedBytes: Long
    ): Boolean {
        if (!previousContainer.isNullOrBlank() && !newContainer.isNullOrBlank() &&
            !previousContainer.equals(newContainer, ignoreCase = true)
        ) {
            return false
        }
        if (!previousCodec.isNullOrBlank() && !newCodec.isNullOrBlank() &&
            !previousCodec.equals(newCodec, ignoreCase = true)
        ) {
            return false
        }
        if (previousBitrateKbps != null && previousBitrateKbps > 0 &&
            newBitrateKbps != null && newBitrateKbps > 0 &&
            previousBitrateKbps != newBitrateKbps
        ) {
            return false
        }
        if (previousExpectedBytes > 0L && newExpectedBytes > 0L && previousExpectedBytes != newExpectedBytes) {
            return false
        }
        return true
    }
}
