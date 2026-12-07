package com.lofiq.core.model

import kotlinx.serialization.Serializable

/**
 * Represents a persisted entry in the user's Recent Searches list.
 * Supports both rich song selections (preserving exact song metadata & artwork)
 * and plain text queries submitted without selecting a specific song.
 */
@Serializable
sealed interface RecentSearchItem {
    val historyKey: String
    val timestampMs: Long

    @Serializable
    data class QueryEntry(
        val query: String,
        override val timestampMs: Long = System.currentTimeMillis()
    ) : RecentSearchItem {
        override val historyKey: String
            get() = "query:${query.trim().lowercase()}"
    }

    @Serializable
    data class SongEntry(
        val song: Song,
        override val timestampMs: Long = System.currentTimeMillis()
    ) : RecentSearchItem {
        override val historyKey: String
            get() = "song:${song.id}"
    }
}
