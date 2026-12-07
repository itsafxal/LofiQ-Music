package com.lofiq.playback.engine

import com.lofiq.core.common.BoundedNetworkRetryPolicy
import com.lofiq.core.common.NetworkErrorClassifier
import com.lofiq.core.model.PlaybackIntent
import com.lofiq.core.model.Song

/**
 * Pending online playback recovery snapshot stored when a streaming track stalls or fails
 * due to a network interruption while user intent remained [PlaybackIntent.PLAY].
 */
data class PendingPlaybackRecovery(
    val song: Song,
    val resumePositionMs: Long,
    val sessionGeneration: Long,
    val retryAttempt: Int = 0
)

/**
 * UI prompt emitted when a user selects an online-only track (not downloaded/local)
 * while the device is offline or lacks validated internet connectivity.
 */
data class OfflinePlaybackPrompt(
    val song: Song? = null,
    val title: String = "No internet connection",
    val customMessage: String? = null,
    val pendingQueue: List<Song>? = null,
    val pendingStartIndex: Int = 0,
    val retryCallback: (() -> Unit)? = null,
    val timestampMs: Long = System.currentTimeMillis()
)

/**
 * Pure state-transition decisions for playback offline guarding and automatic recovery.
 */
object PlaybackNetworkRecoveryPolicy {

    /**
     * Determines whether a playback/stream resolution error should pause into
     * waiting-for-network recovery rather than failing permanently or skipping tracks.
     */
    fun shouldEnterWaitingForNetwork(
        isTrackPlayableOffline: Boolean,
        isOnlineValidated: Boolean,
        playbackIntent: PlaybackIntent,
        error: Throwable?
    ): Boolean {
        if (isTrackPlayableOffline) return false
        if (playbackIntent != PlaybackIntent.PLAY) return false
        if (!isOnlineValidated) return true
        return NetworkErrorClassifier.isLikelyNetworkFailure(error)
    }

    /**
     * Returns whether an active [PendingPlaybackRecovery] should execute automatically
     * once validated internet returns (or when a bounded retry timer fires).
     */
    fun shouldAutoRecover(
        pending: PendingPlaybackRecovery?,
        currentIntent: PlaybackIntent,
        currentSongId: String?,
        currentSessionGeneration: Long,
        isOnlineValidated: Boolean,
        isCurrentlyPlaying: Boolean
    ): Boolean {
        if (pending == null) return false
        if (!isOnlineValidated) return false
        if (currentIntent != PlaybackIntent.PLAY) return false
        if (currentSessionGeneration != pending.sessionGeneration) return false
        if (currentSongId != pending.song.id) return false
        if (isCurrentlyPlaying) return false
        return BoundedNetworkRetryPolicy.canRetry(
            attemptIndex = pending.retryAttempt,
            maxAttempts = BoundedNetworkRetryPolicy.DEFAULT_MAX_ATTEMPTS + 1
        )
    }

    /**
     * Identifies transient network/offline error banners so they can be cleared cleanly
     * once validated connectivity returns.
     */
    fun isNetworkRelatedErrorMessage(message: String?): Boolean {
        if (message.isNullOrBlank()) return false
        val lower = message.lowercase()
        return lower.contains("internet") ||
            lower.contains("offline") ||
            lower.contains("network") ||
            lower.contains("reconnecting") ||
            lower.contains("connection") ||
            lower.contains("timed out") ||
            lower.contains("timeout")
    }
}
