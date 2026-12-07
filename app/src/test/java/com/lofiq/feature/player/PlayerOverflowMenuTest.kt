package com.lofiq.feature.player

import com.lofiq.core.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerOverflowMenuTest {

    @Test
    fun `buildSongShareText includes YouTube Music URL for valid 11-char video ids`() {
        val song = Song(
            id = "dQw4w9WgXcQ",
            title = "Never Gonna Give You Up",
            artist = "Rick Astley",
            providerId = "youtube"
        )

        val shareText = buildSongShareText(song)
        assertTrue(shareText.contains("Never Gonna Give You Up"))
        assertTrue(shareText.contains("Rick Astley"))
        assertTrue(shareText.contains("https://music.youtube.com/watch?v=dQw4w9WgXcQ"))
    }

    @Test
    fun `buildSongShareText falls back cleanly for local or non-YouTube tracks`() {
        val localSong = Song(
            id = "content://media/external/audio/media/42",
            title = "   ",
            artist = "",
            providerId = "local"
        )

        val shareText = buildSongShareText(localSong)
        assertEquals("Listening to Unknown Track by Unknown Artist on LofiQ", shareText)
        assertFalse(shareText.contains("music.youtube.com"))
    }

    @Test
    fun `computeOverflowPanelWidthDp occupies roughly 70 percent of screen width within bounds`() {
        assertEquals(273f, computeOverflowPanelWidthDp(390), 0.5f)
        assertEquals(288.4f, computeOverflowPanelWidthDp(412), 0.5f)
        assertEquals(340f, computeOverflowPanelWidthDp(600), 0.5f)
        assertEquals(244f, computeOverflowPanelWidthDp(320), 0.5f)
    }

    @Test
    fun `computeOverflowTransformOriginY tracks three-dot anchor within safe bounds`() {
        assertEquals(0.06f, computeOverflowTransformOriginY(null), 0.001f)
        assertEquals(0.58f, computeOverflowTransformOriginY(0.58f), 0.001f)
        assertEquals(0.03f, computeOverflowTransformOriginY(-0.2f), 0.001f)
        assertEquals(0.88f, computeOverflowTransformOriginY(1.2f), 0.001f)
    }

    @Test
    fun `resolveOverflowActionGroups organizes supported actions into three groups cleanly`() {
        val fullGroups = resolveOverflowActionGroups(hasAlbumAction = true, hasSyncManager = true)
        assertEquals(3, fullGroups.size)
        assertEquals(
            listOf(
                OverflowActionId.ADD_TO_PLAYLIST,
                OverflowActionId.PLAY_NEXT,
                OverflowActionId.ADD_TO_QUEUE
            ),
            fullGroups[0]
        )
        assertEquals(
            listOf(
                OverflowActionId.DOWNLOAD,
                OverflowActionId.OPEN_ALBUM,
                OverflowActionId.LYRICS
            ),
            fullGroups[1]
        )
        assertEquals(
            listOf(
                OverflowActionId.EQUALIZER,
                OverflowActionId.SONG_INFO,
                OverflowActionId.SLEEP_TIMER,
                OverflowActionId.LISTEN_TOGETHER
            ),
            fullGroups[2]
        )

        val compactGroups = resolveOverflowActionGroups(hasAlbumAction = false, hasSyncManager = false)
        assertFalse(compactGroups.flatten().contains(OverflowActionId.OPEN_ALBUM))
        assertFalse(compactGroups.flatten().contains(OverflowActionId.LISTEN_TOGETHER))
    }
}
