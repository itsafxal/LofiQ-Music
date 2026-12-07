package com.lofiq.data.download

import androidx.annotation.VisibleForTesting
import com.lofiq.core.common.LofiQLogger
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Clean-room HTTP Range & chunked download engine backed by [OkHttpClient].
 *
 * Features:
 *  - Uses bounded `512 KB` byte-range chunks where supported (with `If-Range` validator safety)
 *    to bypass provider CDN throttling safely without parallel request storms.
 *  - Validates HTTP `206` `Content-Range` start/end/total strictly before appending bytes.
 *  - Safely restarts from offset `0` on HTTP `200` responses when servers ignore `Range`.
 *  - Handles HTTP `416` (`bytes` unsatisfied range with total length) honestly (completing only on exact full-length match).
 *  - Classifies `401/403/410` (expired/auth), `404` (permanent), and `429/503` (`Retry-After`).
 *  - Supports instant cooperative Pause and Cancel mid-chunk without leaking sockets.
 */
class HttpRangeTransferEngine(
    private val okHttpClient: OkHttpClient,
    @VisibleForTesting internal val chunkSizeBytes: Long = DEFAULT_CHUNK_SIZE_BYTES,
    @VisibleForTesting internal val allowLoopbackHttpForTest: Boolean = false
) {
    companion object {
        const val DEFAULT_CHUNK_SIZE_BYTES: Long = 512L * 1024L
        private const val IO_BUFFER_BYTES: Int = 16 * 1024
        private const val MIN_SPEED_WINDOW_MS: Long = 250L
    }

    data class TransferProgress(
        val downloadedBytes: Long,
        val totalBytes: Long, // -1L when unknown (indeterminate)
        val speedBytesPerSec: Long,
        val etaSeconds: Long, // -1L when unknown
        val isIndeterminate: Boolean
    )

    sealed class TransferResult {
        data class Completed(
            val totalBytesWritten: Long,
            val expectedTotalBytes: Long,
            val eTag: String?,
            val lastModified: String?,
            val acceptRangesSupported: Boolean,
            val detectedMimeType: String?
        ) : TransferResult()

        data class Paused(
            val bytesWritten: Long,
            val expectedTotalBytes: Long,
            val eTag: String?,
            val lastModified: String?,
            val acceptRangesSupported: Boolean?
        ) : TransferResult()

        data object Cancelled : TransferResult()

        data class ExpiredOrAuthRequired(
            val httpCode: Int,
            val bytesWritten: Long,
            val message: String
        ) : TransferResult()

        data class RateLimited(
            val httpCode: Int,
            val retryAfterMs: Long,
            val bytesWritten: Long
        ) : TransferResult()

        data class PermanentError(
            val httpCode: Int,
            val message: String
        ) : TransferResult()

        data class NetworkOrIoError(
            val error: Throwable,
            val bytesWritten: Long,
            val expectedTotalBytes: Long,
            val eTag: String?,
            val lastModified: String?,
            val acceptRangesSupported: Boolean?
        ) : TransferResult()
    }

    fun isTrustedDownloadUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.startsWith("https://", ignoreCase = true)) return true
        if (allowLoopbackHttpForTest &&
            (trimmed.startsWith("http://127.0.0.1") || trimmed.startsWith("http://localhost"))
        ) {
            return true
        }
        return false
    }

    fun transferToPartialFile(
        url: String,
        headers: Map<String, String>,
        partialFile: File,
        initialExpectedTotalBytes: Long = -1L,
        initialETag: String? = null,
        initialLastModified: String? = null,
        initialAcceptRanges: Boolean? = null,
        isPauseRequested: () -> Boolean,
        isCancelRequested: () -> Boolean,
        isSuperseded: () -> Boolean = { false },
        onMetadataObserved: (
            bytesWritten: Long,
            totalBytes: Long,
            eTag: String?,
            lastModified: String?,
            acceptRanges: Boolean?
        ) -> Unit = { _, _, _, _, _ -> },
        onCallCreated: ((okhttp3.Call) -> Unit)? = null,
        onProgress: (TransferProgress) -> Unit = {}
    ): TransferResult {
        if (!isTrustedDownloadUrl(url)) {
            return TransferResult.PermanentError(0, "Untrusted or unsupported download URL protocol")
        }

        var currentOffset = if (partialFile.exists() && partialFile.isFile) partialFile.length().coerceAtLeast(0L) else 0L
        var totalExpected = initialExpectedTotalBytes
        var knownETag = initialETag?.takeIf { it.isNotBlank() }
        var knownLastMod = initialLastModified?.takeIf { it.isNotBlank() }
        var acceptRanges = initialAcceptRanges
        var detectedMime: String? = null

        var lastProgressEmitMs = 0L
        var lastSpeedSampleMs = System.currentTimeMillis()
        var lastSpeedSampleBytes = currentOffset
        var emaSpeedBps = 0L

        try {
            while (true) {
                if (isCancelRequested()) return TransferResult.Cancelled
                if (isPauseRequested() || isSuperseded()) {
                    return TransferResult.Paused(currentOffset, totalExpected, knownETag, knownLastMod, acceptRanges)
                }

                if (totalExpected > 0L && currentOffset >= totalExpected) {
                    return TransferResult.Completed(
                        totalBytesWritten = currentOffset,
                        expectedTotalBytes = totalExpected,
                        eTag = knownETag,
                        lastModified = knownLastMod,
                        acceptRangesSupported = acceptRanges == true,
                        detectedMimeType = detectedMime
                    )
                }

                // Request a bounded chunk when Range is known supported OR on initial chunk probe (>= 0)
                // If acceptRanges == false (server already returned full 200 without Range), request full stream sequentially.
                val useChunkedRange = acceptRanges != false
                val reqBuilder = Request.Builder().url(url)
                headers.forEach { (k, v) -> reqBuilder.header(k, v) }
                if (!headers.keys.any { it.equals("User-Agent", ignoreCase = true) }) {
                    reqBuilder.header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                }

                val requestedEnd: Long
                val sentRangeHeader: Boolean
                if (useChunkedRange) {
                    requestedEnd = if (totalExpected > 0L) {
                        minOf(currentOffset + chunkSizeBytes - 1L, totalExpected - 1L)
                    } else {
                        currentOffset + chunkSizeBytes - 1L
                    }
                    reqBuilder.header("Range", "bytes=$currentOffset-$requestedEnd")
                    if (currentOffset > 0L) {
                        val validator = knownETag ?: knownLastMod
                        if (!validator.isNullOrBlank()) {
                            reqBuilder.header("If-Range", validator)
                        }
                    }
                    sentRangeHeader = true
                } else {
                    requestedEnd = -1L
                    sentRangeHeader = false
                }

                val call = okHttpClient.newCall(reqBuilder.build())
                onCallCreated?.invoke(call)
                val response: Response = call.execute()
                response.use { resp ->
                    val code = resp.code
                    val respETag = resp.header("ETag")?.takeIf { it.isNotBlank() }
                    val respLastMod = resp.header("Last-Modified")?.takeIf { it.isNotBlank() }
                    val respAcceptRanges = resp.header("Accept-Ranges")
                    val mime = resp.header("Content-Type")?.substringBefore(';')?.trim()?.takeIf { it.isNotBlank() }
                    if (mime != null) detectedMime = mime

                    when (code) {
                        401, 403, 410 -> {
                            return TransferResult.ExpiredOrAuthRequired(
                                httpCode = code,
                                bytesWritten = currentOffset,
                                message = "Stream authorization or signature expired (HTTP $code)"
                            )
                        }
                        404 -> {
                            return TransferResult.PermanentError(404, "Audio stream unavailable (HTTP 404)")
                        }
                        429, 503 -> {
                            val retryMs = DownloadRecoveryPolicy.parseRetryAfterMs(resp.header("Retry-After"))
                            return TransferResult.RateLimited(code, retryMs, currentOffset)
                        }
                        416 -> {
                            val parsed416 = DownloadRecoveryPolicy.parseContentRangeHeader(resp.header("Content-Range"))
                            val remoteTotal = parsed416?.totalLength ?: -1L
                            if (remoteTotal > 0L && currentOffset == remoteTotal) {
                                return TransferResult.Completed(
                                    totalBytesWritten = currentOffset,
                                    expectedTotalBytes = remoteTotal,
                                    eTag = respETag ?: knownETag,
                                    lastModified = respLastMod ?: knownLastMod,
                                    acceptRangesSupported = acceptRanges ?: true,
                                    detectedMimeType = detectedMime
                                )
                            }
                            return TransferResult.ExpiredOrAuthRequired(
                                httpCode = 416,
                                bytesWritten = currentOffset,
                                message = "Range not satisfiable for offset $currentOffset (remote=$remoteTotal)"
                            )
                        }
                        206 -> {
                            val crHeader = resp.header("Content-Range")
                            val cr = DownloadRecoveryPolicy.parseContentRangeHeader(crHeader)
                            if (cr != null) {
                                if (cr.start != currentOffset || cr.end < cr.start) {
                                    LofiQLogger.w(
                                        LofiQLogger.Category.PLAYBACK,
                                        "[DOWNLOAD] Mismatched Content-Range '$crHeader' for expected offset=$currentOffset"
                                    )
                                    return TransferResult.NetworkOrIoError(
                                        error = IOException("Mismatched Content-Range start=${cr.start}, expected=$currentOffset"),
                                        bytesWritten = currentOffset,
                                        expectedTotalBytes = totalExpected,
                                        eTag = knownETag,
                                        lastModified = knownLastMod,
                                        acceptRangesSupported = acceptRanges
                                    )
                                }
                                if (cr.totalLength > 0L) {
                                    if (totalExpected > 0L && totalExpected != cr.totalLength) {
                                        // Remote entity length changed unexpectedly while resuming -> restart safely!
                                        return TransferResult.ExpiredOrAuthRequired(
                                            httpCode = 206,
                                            bytesWritten = currentOffset,
                                            message = "Remote representation size changed (${totalExpected} -> ${cr.totalLength})"
                                        )
                                    }
                                    totalExpected = cr.totalLength
                                }
                            } else if (currentOffset > 0L) {
                                return TransferResult.NetworkOrIoError(
                                    error = IOException("Missing Content-Range header on HTTP 206 resume"),
                                    bytesWritten = currentOffset,
                                    expectedTotalBytes = totalExpected,
                                    eTag = knownETag,
                                    lastModified = knownLastMod,
                                    acceptRangesSupported = acceptRanges
                                )
                            }

                            // Check ETag consistency if resuming across requests
                            if (currentOffset > 0L && knownETag != null && respETag != null && knownETag != respETag) {
                                return TransferResult.ExpiredOrAuthRequired(
                                    httpCode = 206,
                                    bytesWritten = currentOffset,
                                    message = "Remote ETag changed while resuming partial download"
                                )
                            }
                            if (respETag != null) knownETag = respETag
                            if (respLastMod != null) knownLastMod = respLastMod
                            acceptRanges = true
                        }
                        200 -> {
                            // Server ignored Range header (or does not support partial content, or entity changed).
                            if (currentOffset > 0L && sentRangeHeader) {
                                LofiQLogger.i(
                                    LofiQLogger.Category.PLAYBACK,
                                    "[DOWNLOAD] Server returned HTTP 200 to Range request; resetting partial file from byte 0 safely"
                                )
                            }
                            // Must NEVER append a full HTTP 200 body onto existing partial bytes!
                            currentOffset = 0L
                            if (partialFile.exists()) partialFile.delete()
                            knownETag = respETag
                            knownLastMod = respLastMod
                            acceptRanges = when {
                                respAcceptRanges.equals("none", ignoreCase = true) -> false
                                respAcceptRanges.equals("bytes", ignoreCase = true) -> true
                                else -> false
                            }
                            val contentLen = resp.body?.contentLength() ?: -1L
                            totalExpected = if (contentLen > 0L) contentLen else -1L
                        }
                        else -> {
                            return if (code in 500..599) {
                                TransferResult.NetworkOrIoError(
                                    error = IOException("Server error HTTP $code"),
                                    bytesWritten = currentOffset,
                                    expectedTotalBytes = totalExpected,
                                    eTag = knownETag,
                                    lastModified = knownLastMod,
                                    acceptRangesSupported = acceptRanges
                                )
                            } else {
                                TransferResult.PermanentError(code, "Download failed with HTTP $code")
                            }
                        }
                    }

                    onMetadataObserved(currentOffset, totalExpected, knownETag, knownLastMod, acceptRanges)

                    val body = resp.body ?: return TransferResult.NetworkOrIoError(
                        error = IOException("Empty HTTP response body"),
                        bytesWritten = currentOffset,
                        expectedTotalBytes = totalExpected,
                        eTag = knownETag,
                        lastModified = knownLastMod,
                        acceptRangesSupported = acceptRanges
                    )

                    val bodyLen = body.contentLength()
                    val appendMode = (code == 206 && currentOffset > 0L)
                    if (!appendMode && partialFile.exists() && currentOffset == 0L) {
                        partialFile.delete()
                    }
                    partialFile.parentFile?.let { if (!it.exists()) it.mkdirs() }

                    var chunkBytesWritten = 0L
                    body.byteStream().use { input ->
                        FileOutputStream(partialFile, appendMode).use { output ->
                            val buffer = ByteArray(IO_BUFFER_BYTES)
                            while (true) {
                                if (isCancelRequested()) {
                                    output.flush()
                                    return TransferResult.Cancelled
                                }
                                if (isPauseRequested() || isSuperseded()) {
                                    output.flush()
                                    return TransferResult.Paused(
                                        bytesWritten = currentOffset,
                                        expectedTotalBytes = totalExpected,
                                        eTag = knownETag,
                                        lastModified = knownLastMod,
                                        acceptRangesSupported = acceptRanges
                                    )
                                }
                                val read = input.read(buffer)
                                if (read == -1) break
                                if (read > 0) {
                                    output.write(buffer, 0, read)
                                    currentOffset += read
                                    chunkBytesWritten += read

                                    val nowMs = System.currentTimeMillis()
                                    val elapsedSpeedMs = nowMs - lastSpeedSampleMs
                                    if (elapsedSpeedMs >= MIN_SPEED_WINDOW_MS) {
                                        val deltaBytes = (currentOffset - lastSpeedSampleBytes).coerceAtLeast(0L)
                                        val instantBps = (deltaBytes * 1000L) / elapsedSpeedMs.coerceAtLeast(1L)
                                        emaSpeedBps = if (emaSpeedBps <= 0L) instantBps else ((emaSpeedBps * 7 + instantBps * 3) / 10)
                                        lastSpeedSampleMs = nowMs
                                        lastSpeedSampleBytes = currentOffset
                                    }

                                    if (nowMs - lastProgressEmitMs >= 200L || (totalExpected > 0L && currentOffset >= totalExpected)) {
                                        lastProgressEmitMs = nowMs
                                        val eta = if (totalExpected > 0L && emaSpeedBps > 0L) {
                                            ((totalExpected - currentOffset).coerceAtLeast(0L) / emaSpeedBps)
                                        } else -1L
                                        onProgress(
                                            TransferProgress(
                                                downloadedBytes = currentOffset,
                                                totalBytes = totalExpected,
                                                speedBytesPerSec = emaSpeedBps,
                                                etaSeconds = eta,
                                                isIndeterminate = totalExpected <= 0L
                                            )
                                        )
                                    }
                                }
                            }
                            output.flush()
                        }
                    }

                    // Detect mid-stream truncation if server declared exact chunk or full length and closed early
                    if (bodyLen > 0L && chunkBytesWritten < bodyLen) {
                        return TransferResult.NetworkOrIoError(
                            error = IOException("Connection closed early ($chunkBytesWritten / $bodyLen bytes in segment)"),
                            bytesWritten = currentOffset,
                            expectedTotalBytes = totalExpected,
                            eTag = knownETag,
                            lastModified = knownLastMod,
                            acceptRangesSupported = acceptRanges
                        )
                    }

                    // Completion conditions:
                    // 1. Full 200 response finished cleanly until EOF.
                    // 2. HTTP 206 total length is unknown AND this chunk returned < requested chunk size (EOF reached).
                    // 3. Total length is known AND currentOffset == totalExpected.
                    val reachedKnownEnd = totalExpected > 0L && currentOffset >= totalExpected
                    val reachedSequentialEof = code == 200
                    val reachedChunkedEofWithoutTotal = code == 206 && totalExpected <= 0L && chunkBytesWritten < (requestedEnd - (currentOffset - chunkBytesWritten) + 1L)
                    if (reachedKnownEnd || reachedSequentialEof || reachedChunkedEofWithoutTotal) {
                        val finalTotal = if (totalExpected > 0L) totalExpected else currentOffset
                        return TransferResult.Completed(
                            totalBytesWritten = currentOffset,
                            expectedTotalBytes = finalTotal,
                            eTag = knownETag,
                            lastModified = knownLastMod,
                            acceptRangesSupported = acceptRanges == true,
                            detectedMimeType = detectedMime
                        )
                    }
                }
            }
        } catch (e: Exception) {
            if (isCancelRequested()) return TransferResult.Cancelled
            if (isPauseRequested() || isSuperseded()) {
                return TransferResult.Paused(currentOffset, totalExpected, knownETag, knownLastMod, acceptRanges)
            }
            return TransferResult.NetworkOrIoError(
                error = e,
                bytesWritten = currentOffset,
                expectedTotalBytes = totalExpected,
                eTag = knownETag,
                lastModified = knownLastMod,
                acceptRangesSupported = acceptRanges
            )
        }
    }
}
