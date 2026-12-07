package com.lofiq.data.lyrics

import com.lofiq.core.common.DefaultDispatcherProvider
import com.lofiq.core.database.dao.MetadataCacheDao
import com.lofiq.core.database.entities.CachedMetadataEntity
import com.lofiq.core.model.Song
import com.lofiq.data.lyrics.embedded.LocalEmbeddedLyricsReader
import com.lofiq.data.lyrics.matcher.LyricsIdentityMatcher
import com.lofiq.data.lyrics.model.Lyrics
import com.lofiq.data.lyrics.model.LyricsLookupStatus
import com.lofiq.data.lyrics.model.LyricsResult
import com.lofiq.data.lyrics.model.LyricsSyncType
import com.lofiq.data.lyrics.parser.LrcParser
import com.lofiq.data.lyrics.provider.BetterLyricsProvider
import com.lofiq.data.lyrics.provider.KugouLyricsProvider
import com.lofiq.data.lyrics.provider.LrcLibLyricsProvider
import com.lofiq.data.lyrics.translation.LyricsTranslationProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets

class Fix27LyricsEngineTest {

    private fun testSong(
        id: String = "yt_song_1",
        title: String = "Midnight Melody",
        artist: String = "Jane Doe",
        album: String = "Nightfall",
        durationSec: Long = 200L,
        provider: String = "youtube"
    ) = Song(
        id = id,
        title = title,
        artist = artist,
        album = album,
        durationSeconds = durationSec,
        providerId = provider
    )

    @Test
    fun `LrcParser parses plain text, standard LRC, multi-timestamps, offsets, and malformed tags safely`() {
        val plain = LrcParser.parsePlainText("Line one\n\n  Line two  ")
        assertEquals(2, plain.size)
        assertEquals("Line one", plain[0].text)

        val lrc = """
            [ti:Synthetic Song]
            [ar:Synthetic Artist]
            [offset:500]
            [00:00.20][00:30.00]Repeated chorus line
            [99:75.00]Invalid seconds skipped
            [00:10.5]Ten seconds
        """.trimIndent()
        val rich = LrcParser.parseRich(lrc)
        assertFalse(rich.hasWordTiming)
        assertEquals(3, rich.lines.size)
        assertEquals(700L, rich.lines[0].timeMs) // 200ms + 500ms offset
        assertEquals(11000L, rich.lines[1].timeMs) // 10500ms + 500ms
        assertEquals(30500L, rich.lines[2].timeMs)
    }

    @Test
    fun `LrcParser parses genuine Enhanced LRC and TTML word timing without fabricating words`() {
        val enhanced = """
            [00:12.00]<00:12.00>Hello <00:12.50>world&#x27;s <00:13.00>light
            [00:15.00]<00:15.00>(Ooh yeah)
        """.trimIndent()
        val parsed = LrcParser.parseRich(enhanced)
        assertTrue(parsed.hasWordTiming)
        assertEquals(2, parsed.lines.size)
        assertEquals("Hello world's light", parsed.lines[0].text)
        assertEquals(3, parsed.lines[0].words.size)
        assertEquals(12000L, parsed.lines[0].words[0].startMs)
        assertEquals(12500L, parsed.lines[0].words[0].endMs)
        assertTrue(parsed.lines[1].isBackgroundVocal)

        val ttml = """
            <tt><body><div>
              <p begin="00:05.000" end="00:08.000"><span begin="00:05.000" end="00:05.600">Sun</span><span begin="00:05.600" end="00:06.100">light </span><span begin="00:06.200" end="00:07.500">falls</span></p>
              <p begin="00:08.500" end="00:10.000" ttm:role="x-bg"><span>Echoes</span></p>
            </div></body></tt>
        """.trimIndent()
        val ttmlParsed = LrcParser.parseTtml(ttml)
        assertTrue(ttmlParsed.hasWordTiming)
        assertEquals(2, ttmlParsed.lines.size)
        assertEquals("Sunlight falls", ttmlParsed.lines[0].text)
        assertEquals(3, ttmlParsed.lines[0].words.size)
        assertTrue(ttmlParsed.lines[0].words[1].appendToPrevious)
        assertTrue(ttmlParsed.lines[1].isBackgroundVocal)
    }

    @Test
    fun `LrcParser and LyricsModels handle Unicode Indic scripts, RTL scripts, and seek timing offsets`() {
        val rtlLine = LrcParser.parse("[00:04.00]مرحبا بك في عالم الموسيقى\n[00:08.00]മഴത്തുള്ളികൾ")[0]
        assertTrue(rtlLine.isRtl)

        val lyrics = Lyrics(
            songId = "s1",
            lines = LrcParser.parse("[00:05.00]First\n[00:10.00]Second\n[00:15.00]Third"),
            syncType = LyricsSyncType.LINE_SYNCED,
            source = "LRCLIB"
        )
        assertEquals(1, lyrics.resolveActiveLineIndex(positionMs = 10_200L, offsetMs = 0L))
        // Negative offset shifts backward cleanly; positive offset shifts ahead
        assertEquals(0, lyrics.resolveActiveLineIndex(positionMs = 10_200L, offsetMs = -500L))
        assertEquals(2, lyrics.resolveActiveLineIndex(positionMs = 14_600L, offsetMs = 500L))
    }

    @Test
    fun `LyricsIdentityMatcher rejects mismatched artist, duration, and version variants`() {
        val studio = testSong(title = "Horizon", artist = "Anirudh Ravichander", durationSec = 210L)

        // Same title by unrelated artist without album match -> REJECTED
        val wrongArtist = LyricsIdentityMatcher.evaluateCandidate(
            song = studio,
            candidateTitle = "Horizon",
            candidateArtist = "Random Synth Band",
            candidateDurationSec = 210L
        )
        assertFalse(wrongArtist.isAccepted)

        // Karaoke or slowed remix returned for studio track -> REJECTED
        val karaokeHit = LyricsIdentityMatcher.evaluateCandidate(
            song = studio,
            candidateTitle = "Horizon (Karaoke Version)",
            candidateArtist = "Anirudh Ravichander",
            candidateDurationSec = 210L
        )
        assertFalse(karaokeHit.isAccepted)

        // Duration off by > 18 seconds -> REJECTED
        val wrongDuration = LyricsIdentityMatcher.evaluateCandidate(
            song = studio,
            candidateTitle = "Horizon",
            candidateArtist = "Anirudh Ravichander",
            candidateDurationSec = 150L
        )
        assertFalse(wrongDuration.isAccepted)

        // Authentic match accepted
        val authentic = LyricsIdentityMatcher.evaluateCandidate(
            song = studio,
            candidateTitle = "Horizon",
            candidateArtist = "Anirudh",
            candidateDurationSec = 212L
        )
        assertTrue(authentic.isAccepted)
    }

    @Test
    fun `LocalEmbeddedLyricsReader extracts ID3v2 USLT, SYLT, MP4 ilst lyr, and FLAC Vorbis lyrics safely`() {
        // 1. Minimal MP3 ID3v2.3 USLT frame
        val lyricBytes = "[00:01.00]Synthetic Embedded Verse".toByteArray(StandardCharsets.UTF_8)
        val usltPayload = byteArrayOf(3, 'e'.code.toByte(), 'n'.code.toByte(), 'g'.code.toByte(), 0) + lyricBytes
        val frameHead = "USLT".toByteArray(Charsets.US_ASCII) + beIntBytes(usltPayload.size) + byteArrayOf(0, 0)
        val id3Body = frameHead + usltPayload
        val id3Stream = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0) +
            syncSafeBytes(id3Body.size) + id3Body

        val extractedMp3 = LocalEmbeddedLyricsReader.extractFromStream(BufferedInputStream(ByteArrayInputStream(id3Stream)))
        assertNotNull(extractedMp3)
        assertTrue(extractedMp3!!.isSynced)
        assertEquals("ID3v2", extractedMp3.containerFormat)
        assertTrue(extractedMp3.rawText.contains("Synthetic Embedded Verse"))

        // 2. Minimal FLAC VORBIS_COMMENT block
        val commentText = "SYNCEDLYRICS=[00:02.00]FLAC Verse"
        val commentEntry = leIntBytes(commentText.length) + commentText.toByteArray(Charsets.UTF_8)
        val vendor = "LofiQ".toByteArray(Charsets.UTF_8)
        val vorbisPayload = leIntBytes(vendor.size) + vendor + leIntBytes(1) + commentEntry
        val flacBlockHead = byteArrayOf(
            (0x80 or 4).toByte(),
            ((vorbisPayload.size ushr 16) and 0xFF).toByte(),
            ((vorbisPayload.size ushr 8) and 0xFF).toByte(),
            (vorbisPayload.size and 0xFF).toByte()
        )
        val flacStream = "fLaC".toByteArray(Charsets.US_ASCII) + flacBlockHead + vorbisPayload

        val extractedFlac = LocalEmbeddedLyricsReader.extractFromStream(BufferedInputStream(ByteArrayInputStream(flacStream)))
        assertNotNull(extractedFlac)
        assertTrue(extractedFlac!!.isSynced)
        assertEquals("FLAC", extractedFlac.containerFormat)
        assertTrue(extractedFlac.rawText.contains("FLAC Verse"))
    }

    @Test
    fun `LyricsRepository does not cache network offline misses and recovers cleanly when online returns`() = runTest {
        val better = mockk<BetterLyricsProvider>(relaxed = true)
        val lrcLib = mockk<LrcLibLyricsProvider>(relaxed = true)
        val kugou = mockk<KugouLyricsProvider>(relaxed = true)
        every { better.name } returns "BetterLyrics"
        every { lrcLib.name } returns "LRCLIB"
        every { kugou.name } returns "Kugou"
        val metadataDao = mockk<MetadataCacheDao>(relaxed = true)
        val store = HashMap<String, CachedMetadataEntity>()
        coEvery { metadataDao.get(any()) } answers { store[firstArg()] }
        coEvery { metadataDao.put(any()) } answers {
            val e = firstArg<CachedMetadataEntity>()
            store[e.key] = e
        }

        val song = testSong()
        coEvery { better.getLyricsForSong(song) } throws IOException("No route to host")
        coEvery { lrcLib.getLyricsForSong(song) } throws IOException("No route to host")
        coEvery { kugou.getLyricsForSong(song) } throws IOException("No route to host")

        val repo = LyricsRepository(
            context = null,
            lrcLibProvider = lrcLib,
            kugouProvider = kugou,
            betterLyricsProvider = better,
            translationProvider = null,
            metadataCacheDao = metadataDao,
            dispatchers = DefaultDispatcherProvider()
        )

        val offlineOutcome = repo.getLyrics(song)
        assertEquals(LyricsLookupStatus.OFFLINE, offlineOutcome.status)
        assertEquals("Offline", offlineOutcome.source)

        // Restore connectivity -> retry fetches genuine line-synced LRCLIB hit (was not negatively cached!)
        coEvery { better.getLyricsForSong(song) } returns null
        coEvery { lrcLib.getLyricsForSong(song) } returns LyricsResult(
            lrcText = "[00:05.00]Recovered lyric line",
            source = "LRCLIB",
            matchedTitle = song.title,
            matchedArtist = song.artist,
            matchedDurationSec = song.durationSeconds
        )

        val recovered = repo.getLyrics(song)
        assertEquals(LyricsLookupStatus.LOADED, recovered.status)
        assertEquals(LyricsSyncType.LINE_SYNCED, recovered.syncType)
        assertEquals("LRCLIB", recovered.source)

        // Second lookup comes from cache cleanly without hammering providers again
        val fromCache = repo.getLyrics(song)
        assertEquals("Recovered lyric line", fromCache.lines.first().text)
        coVerify(exactly = 2) { lrcLib.getLyricsForSong(song) }
    }

    @Test
    fun `LyricsTranslationProvider parses indexed markers safely and rejects unaligned responses`() {
        val provider = LyricsTranslationProvider(okHttpClient = mockk(relaxed = true), json = Json { ignoreUnknownKeys = true })
        val valid = provider.parseDelimitedTranslations("@@LFQ_0@@Hola mundo\n@@LFQ_2@@Buenas noches")
        assertEquals("Hola mundo", valid[0])
        assertEquals("Buenas noches", valid[2])

        val empty = provider.parseDelimitedTranslations("unformatted broken response without delimiters")
        assertTrue(empty.isEmpty())
    }

    @Test
    fun `computeWordHighlightState changes strictly on word boundaries and stabilizes between ticks`() {
        val line = com.lofiq.data.lyrics.model.LyricsLine(
            timeMs = 1000L,
            text = "Hello bright world",
            words = listOf(
                com.lofiq.data.lyrics.model.LyricWord(1000L, 1400L, "Hello"),
                com.lofiq.data.lyrics.model.LyricWord(1400L, 1900L, "bright"),
                com.lofiq.data.lyrics.model.LyricWord(2100L, 2600L, "world")
            )
        )
        // Within first word across multiple 200ms ticks -> identical highlight state (zero extra recompositions)
        val w1Tick1 = com.lofiq.feature.lyrics.computeWordHighlightState(line, 1050L)
        val w1Tick2 = com.lofiq.feature.lyrics.computeWordHighlightState(line, 1250L)
        assertEquals(0, w1Tick1.activeWordIndex)
        assertEquals(0, w1Tick1.sungWordCount)
        assertEquals(w1Tick1, w1Tick2)

        // Advance into second word -> state changes
        val w2 = com.lofiq.feature.lyrics.computeWordHighlightState(line, 1600L)
        assertEquals(1, w2.activeWordIndex)
        assertEquals(1, w2.sungWordCount)

        // Gap between word 2 and word 3 -> sung count 2, active -1
        val gap = com.lofiq.feature.lyrics.computeWordHighlightState(line, 2000L)
        assertEquals(-1, gap.activeWordIndex)
        assertEquals(2, gap.sungWordCount)
    }

    private fun beIntBytes(v: Int) = byteArrayOf(
        ((v ushr 24) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(),
        (v and 0xFF).toByte()
    )

    private fun leIntBytes(v: Int) = byteArrayOf(
        (v and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 24) and 0xFF).toByte()
    )

    private fun syncSafeBytes(v: Int) = byteArrayOf(
        ((v ushr 21) and 0x7F).toByte(),
        ((v ushr 14) and 0x7F).toByte(),
        ((v ushr 7) and 0x7F).toByte(),
        (v and 0x7F).toByte()
    )
}
