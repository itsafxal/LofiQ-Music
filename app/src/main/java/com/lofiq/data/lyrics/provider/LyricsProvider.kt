package com.lofiq.data.lyrics.provider

import com.lofiq.core.model.Song
import com.lofiq.data.lyrics.model.LyricsResult

interface LyricsProvider {
    val name: String

    suspend fun getLyrics(
        title: String,
        artist: String,
        album: String? = null,
        durationSeconds: Long? = null
    ): LyricsResult?

    suspend fun getLyricsForSong(song: Song): LyricsResult? = getLyrics(
        title = song.title,
        artist = song.artist,
        album = song.album.takeIf { it.isNotBlank() },
        durationSeconds = song.durationSeconds.takeIf { it > 0L }
    )
}
