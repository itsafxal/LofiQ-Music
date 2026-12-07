package com.lofiq.core.model

import androidx.compose.runtime.Immutable

enum class SearchFilterCategory(val label: String) {
    ALL("All"),
    SONGS("Songs"),
    ALBUMS("Albums"),
    ARTISTS("Artists"),
    PLAYLISTS("Playlists")
}

@Immutable
sealed interface SearchTopResult {
    @Immutable
    data class SongMatch(val song: Song) : SearchTopResult

    @Immutable
    data class AlbumMatch(val album: Album) : SearchTopResult

    @Immutable
    data class ArtistMatch(val artist: Artist) : SearchTopResult

    @Immutable
    data class PlaylistMatch(val playlist: Playlist) : SearchTopResult
}

@Immutable
data class MultiEntitySearchPage(
    val query: String,
    val category: SearchFilterCategory = SearchFilterCategory.ALL,
    val topResult: SearchTopResult? = null,
    val songs: List<Song> = emptyList(),
    val albums: List<Album> = emptyList(),
    val artists: List<Artist> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    val suggestions: List<String> = emptyList(),
    val didYouMeanQuery: String? = null,
    val youtubeContinuationToken: String? = null,
    val jiosaavnNextPage: Int? = null,
    val hasMoreSongs: Boolean = false,
    val offlinePlayableIds: Set<String> = emptySet(),
    val isFromCache: Boolean = false,
    val providerErrors: Map<String, String> = emptyMap()
)

@Immutable
data class SearchSongsMorePage(
    val songs: List<Song> = emptyList(),
    val nextYoutubeContinuationToken: String? = null,
    val nextJioSaavnPage: Int? = null,
    val hasMore: Boolean = false,
    val providerErrors: Map<String, String> = emptyMap()
)

@Immutable
data class OfflineSearchCollection(
    val songs: List<Song> = emptyList(),
    val offlinePlayableIds: Set<String> = emptySet(),
    val albums: List<Album> = emptyList(),
    val artists: List<Artist> = emptyList(),
    val playlists: List<Playlist> = emptyList()
)
