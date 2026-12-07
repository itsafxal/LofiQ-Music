package com.lofiq.core.common

import com.lofiq.core.model.Song
import com.lofiq.data.download.DownloadRecoveryPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.Files

class OfflinePlayabilityAndRetryTest {

    @Test
    fun `cached metadata artwork and http urls are never treated as offline playable`() {
        val cachedOnlineSong = Song(
            id = "yt_123",
            title = "Midnight Lofi",
            artist = "Artist",
            artworkUrl = "https://img.example.com/art.jpg",
            sourceUrl = "https://rr1.googlevideo.com/videoplayback?expire=999999",
            providerId = "youtube"
        )
        assertFalse(
            OfflinePlayabilityChecker.hasVerifiedOfflineSource(cachedOnlineSong) { false }
        )
        // Even if naive file check accidentally returns true for non-local URI, http URLs must never pass
        assertFalse(
            NetworkConnectivityUiHelper.isReadableLocalUriOrFile(
                context = io.mockk.mockk(relaxed = true),
                candidate = "https://rr1.googlevideo.com/stream.m4a"
            )
        )
    }

    @Test
    fun `verified local downloaded audio file over minimum size threshold is playable offline`() {
        val tempDir = Files.createTempDirectory("lofiq_offline_test").toFile()
        try {
            val validAudio = File(tempDir, "valid_track.m4a").apply {
                writeBytes(ByteArray(15_000) { 1 })
            }
            val tinyCorruptAudio = File(tempDir, "corrupt_partial.m4a").apply {
                writeBytes(ByteArray(500) { 1 })
            }

            val validSong = Song(
                id = "dl_1",
                title = "Valid Offline",
                artist = "Tester",
                sourceUrl = validAudio.absolutePath,
                providerId = "local_download"
            )
            val corruptSong = Song(
                id = "dl_2",
                title = "Partial Corrupt",
                artist = "Tester",
                sourceUrl = tinyCorruptAudio.absolutePath,
                providerId = "local_download"
            )

            assertTrue(
                OfflinePlayabilityChecker.hasVerifiedOfflineSource(validSong) { path ->
                    val f = File(path)
                    f.isFile && f.length() > NetworkConnectivityUiHelper.MIN_VALID_AUDIO_BYTES
                }
            )
            assertFalse(
                OfflinePlayabilityChecker.hasVerifiedOfflineSource(corruptSong) { path ->
                    val f = File(path)
                    f.isFile && f.length() > NetworkConnectivityUiHelper.MIN_VALID_AUDIO_BYTES
                }
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `bounded exponential backoff respects bounds and caps retries`() {
        assertEquals(1_200L, BoundedNetworkRetryPolicy.computeDelayMs(0))
        assertEquals(2_400L, BoundedNetworkRetryPolicy.computeDelayMs(1))
        assertEquals(4_800L, BoundedNetworkRetryPolicy.computeDelayMs(2))
        assertEquals(9_600L, BoundedNetworkRetryPolicy.computeDelayMs(3))
        assertEquals(16_000L, BoundedNetworkRetryPolicy.computeDelayMs(4))
        assertEquals(16_000L, BoundedNetworkRetryPolicy.computeDelayMs(10))

        assertTrue(BoundedNetworkRetryPolicy.canRetry(0))
        assertTrue(BoundedNetworkRetryPolicy.canRetry(3))
        assertFalse(BoundedNetworkRetryPolicy.canRetry(4))
        assertFalse(BoundedNetworkRetryPolicy.canRetry(-1))
    }

    @Test
    fun `network failure classifier and download recovery policy classify transient drops accurately`() {
        assertTrue(NetworkErrorClassifier.isLikelyNetworkFailure(UnknownHostException("unable to resolve")))
        assertTrue(NetworkErrorClassifier.isLikelyNetworkFailure(SocketTimeoutException("read timed out")))
        assertTrue(NetworkErrorClassifier.isLikelyNetworkFailure(IllegalStateException("Download HTTP 403")))
        assertFalse(NetworkErrorClassifier.isLikelyNetworkFailure(IllegalArgumentException("Unsupported audio tag")))

        assertTrue(DownloadRecoveryPolicy.shouldRequestByteRange(existingBytes = 4096L, sameResolvedUrl = true))
        assertFalse(DownloadRecoveryPolicy.shouldRequestByteRange(existingBytes = 0L, sameResolvedUrl = true))
        assertFalse(DownloadRecoveryPolicy.shouldRequestByteRange(existingBytes = 4096L, sameResolvedUrl = false))

        assertTrue(DownloadRecoveryPolicy.isAppendPartialResponse(httpCode = 206, sentRangeRequest = true))
        assertFalse(DownloadRecoveryPolicy.isAppendPartialResponse(httpCode = 200, sentRangeRequest = true))

        assertTrue(
            DownloadRecoveryPolicy.shouldWaitForNetwork(
                isOnlineValidated = false,
                error = RuntimeException("any"),
                attemptIndex = 0
            )
        )
    }
}
