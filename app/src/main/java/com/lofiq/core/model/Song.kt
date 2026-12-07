package com.lofiq.core.model

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable

@Immutable
@Serializable
data class Song(
    val id: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val durationSeconds: Long = 0L,
    val artworkUrl: String = "",
    val highResArtworkUrl: String = "",
    val sourceUrl: String = "",
    val isFavorite: Boolean = false,
    val providerId: String = "youtube",
    val quality: AudioQuality = AudioQuality.HIGH,
    val addedAt: Long = System.currentTimeMillis(),
    val playCount: Long = 0L,
    val lyrics: String? = null,
    val language: String = ""
) {
    val durationMs: Long
        get() = durationSeconds * 1000L
}

@Immutable
@Serializable
data class Artist(
    val id: String,
    val name: String,
    val imageUrl: String = "",
    val songCount: Int = 0,
    val description: String = ""
)

@Immutable
@Serializable
data class Album(
    val id: String,
    val title: String,
    val artist: String,
    val artworkUrl: String = "",
    val year: String = "",
    val songCount: Int = 0
)

@Immutable
@Serializable
data class Playlist(
    val id: String,
    val name: String,
    val description: String = "",
    val artworkUrl: String = "",
    val isSystem: Boolean = false,
    val songCount: Int = 0,
    val createdAt: Long = System.currentTimeMillis()
)

enum class QueueSourceType {
    SINGLE_SONG,
    ALBUM,
    PLAYLIST,
    ARTIST_RADIO,
    SONG_RADIO,
    HOME_SHELF,
    RECENTLY_PLAYED,
    SEARCH_RESULT,
    DOWNLOADS,
    LOCAL_MUSIC,
    LIKED_SONGS
}

enum class QueueItemTier {
    MANUAL_PLAY_NEXT,
    MANUAL_ADDED,
    CONTEXT_TRACK,
    AUTOPLAY_RECOMMENDATION
}

@Immutable
@Serializable
data class QueueItem(
    val id: String,
    val song: Song,
    val originalIndex: Int = 0,
    val isCurrent: Boolean = false,
    val tier: QueueItemTier = QueueItemTier.CONTEXT_TRACK,
    val addedAtMs: Long = 0L
)
