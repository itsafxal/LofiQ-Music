package com.lofiq.feature.home

import com.lofiq.core.model.RecentSearchItem
import com.lofiq.core.model.Song
import com.lofiq.feature.home.discovery.MusicLanguage
import com.lofiq.feature.home.discovery.TasteSignalInput
import com.lofiq.feature.home.discovery.TrackInteractionSignal
import com.lofiq.feature.home.discovery.UserTasteProfiler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UserTasteProfilerTest {

    private val now = 1_750_000_000_000L
    private val oneDayMs = 24L * 60L * 60L * 1000L

    private fun song(
        id: String,
        title: String,
        artist: String,
        album: String = "",
        addedAt: Long = now,
        playCount: Long = 1L
    ) = Song(
        id = id,
        title = title,
        artist = artist,
        album = album,
        durationSeconds = 210,
        addedAt = addedAt,
        playCount = playCount
    )

    @Test
    fun `recent listening signals outweigh stale history via recency decay`() {
        val recentArtistTrack = song("s1", "Illuminati", "Sushin Shyam", album = "Aavesham (Malayalam)", addedAt = now - oneDayMs)
        val oldArtistTrack = song("s2", "Old Anthem", "Legacy Artist", addedAt = now - 60L * oneDayMs)

        val profile = UserTasteProfiler.buildProfile(
            TasteSignalInput(
                favorites = listOf(recentArtistTrack, oldArtistTrack),
                nowMs = now
            )
        )

        assertTrue(profile.topArtists.isNotEmpty())
        assertEquals("sushin_shyam", profile.topArtists.first().canonicalKey)
    }

    @Test
    fun `early skips penalize affinity while completions and repeats reinforce it`() {
        val lovedSong = song("s_loved", "Uyire", "Sid Sriram", addedAt = now - 2 * oneDayMs)
        val skippedSong = song("s_skip", "Skipped Track", "Skippable Singer", addedAt = now - 2 * oneDayMs)

        val profile = UserTasteProfiler.buildProfile(
            TasteSignalInput(
                history = listOf(lovedSong, skippedSong),
                interactions = listOf(
                    TrackInteractionSignal(
                        songId = "s_loved",
                        title = "Uyire",
                        artist = "Sid Sriram",
                        playCompleted = true,
                        repeatedPlay = true,
                        timestampMs = now - 1_000L
                    ),
                    TrackInteractionSignal(
                        songId = "s_skip",
                        title = "Skipped Track",
                        artist = "Skippable Singer",
                        earlySkip = true,
                        timestampMs = now - 1_000L
                    ),
                    TrackInteractionSignal(
                        songId = "s_skip",
                        title = "Skipped Track",
                        artist = "Skippable Singer",
                        earlySkip = true,
                        timestampMs = now - 500L
                    )
                ),
                nowMs = now
            )
        )

        val rankedKeys = profile.topArtists.map { it.canonicalKey }
        assertTrue(rankedKeys.contains("sid_sriram"))
        if (rankedKeys.contains("skippable_singer")) {
            val sidScore = profile.topArtists.first { it.canonicalKey == "sid_sriram" }.score
            val skipScore = profile.topArtists.first { it.canonicalKey == "skippable_singer" }.score
            assertTrue(sidScore > skipScore)
        }
    }

    @Test
    fun `language affinity uses script and metadata rather than stereotyping artist name`() {
        val malayalamTrack = song(
            id = "m1",
            title = "മലയാളം മെലഡി",
            artist = "A.R. Rahman",
            album = "Malayalam Soundtrack"
        )
        val searchQuery = RecentSearchItem.QueryEntry(
            query = "malayalam acoustic unplugged",
            timestampMs = now
        )

        val profile = UserTasteProfiler.buildProfile(
            TasteSignalInput(
                favorites = listOf(malayalamTrack),
                recentSearches = listOf(searchQuery),
                nowMs = now
            )
        )

        assertEquals(MusicLanguage.MALAYALAM, profile.languageProfile.dominantLanguage)
        assertFalse(profile.isColdStart)
    }

    @Test
    fun `disliked tracks are suppressed from profile and candidate ranking`() {
        val liked = song("s1", "Good Song", "Favorite Artist")
        val disliked = song("s2", "Unwanted Song", "Favorite Artist")

        val profile = UserTasteProfiler.buildProfile(
            TasteSignalInput(
                favorites = listOf(liked, disliked),
                dislikedSongIds = setOf("s2"),
                nowMs = now
            )
        )

        val ranked = UserTasteProfiler.rankAndDiversifyTracks(
            candidates = listOf(disliked, liked),
            profile = profile,
            limit = 10
        )

        assertFalse(ranked.any { it.id == "s2" })
        assertTrue(ranked.any { it.id == "s1" })
    }

    @Test
    fun `forgotten favorites surface older liked tracks not played recently`() {
        val olderLiked = song("old_fav", "Classic Gem", "K.S. Chithra", addedAt = now - 30L * oneDayMs)
        val recentPlay = song("rec_play", "Today Hit", "Sushin Shyam", addedAt = now - oneDayMs)

        val profile = UserTasteProfiler.buildProfile(
            TasteSignalInput(
                favorites = listOf(olderLiked, recentPlay),
                history = listOf(recentPlay),
                nowMs = now
            )
        )

        assertTrue(profile.forgottenFavorites.any { it.id == "old_fav" })
        assertFalse(profile.forgottenFavorites.any { it.id == "rec_play" })
    }

    @Test
    fun `cold start profile marks empty history clearly`() {
        val profile = UserTasteProfiler.buildProfile(TasteSignalInput(nowMs = now))
        assertTrue(profile.isColdStart)
        assertTrue(profile.topArtists.isEmpty())
    }
}
