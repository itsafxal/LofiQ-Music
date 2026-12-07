package com.lofiq.feature.search

import com.lofiq.core.common.DefaultDispatcherProvider
import com.lofiq.core.model.SearchFilterCategory
import com.lofiq.core.model.Song
import com.lofiq.data.jiosaavn.JioSaavnClient
import com.lofiq.data.lyrics.LyricsRepository
import com.lofiq.data.lyrics.embedded.LocalEmbeddedLyricsReader
import com.lofiq.data.lyrics.model.LyricsLookupStatus
import com.lofiq.data.lyrics.model.LyricsSyncType
import com.lofiq.data.lyrics.provider.BetterLyricsProvider
import com.lofiq.data.lyrics.provider.KugouLyricsProvider
import com.lofiq.data.lyrics.provider.LrcLibLyricsProvider
import com.lofiq.data.repository.MusicRepository
import com.lofiq.resolver.providers.youtube.YouTubeMetadataProvider
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

/**
 * Opt-in live provider integration audit for FIX 27 Search & Lyrics across
 * all required multi-entity, multilingual, explicit-version, and synced-lyrics scenarios.
 *
 * Execute via: `-DrunLiveDiscoveryAudit=true --tests com.lofiq.feature.search.LiveSearchAndLyricsAuditTest`
 */
class LiveSearchAndLyricsAuditTest {

    private val isEnabled: Boolean
        get() = System.getProperty("runLiveDiscoveryAudit") == "true" ||
            System.getenv("RUN_LIVE_DISCOVERY_AUDIT") == "true"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()
    private val dispatchers = DefaultDispatcherProvider()

    @Test
    fun `live multi-entity and multilingual search audit across 12 required scenarios`() = runBlocking {
        assumeTrue("Skipped unless -DrunLiveDiscoveryAudit=true is set", isEnabled)

        val ytProvider = YouTubeMetadataProvider(httpClient, json, dispatchers)
        val saavnClient = JioSaavnClient(httpClient, json, dispatchers)
        val musicRepo = MusicRepository(ytProvider, saavnClient, mockk(relaxed = true), dispatchers)

        val scenarios = listOf(
            "Malayalam song title" to "മലരേ നീയെന്നെ",
            "Romanized Malayalam title" to "Karmukilin",
            "Malayalam artist" to "Sushin Shyam",
            "Malayalam album" to "Premalu",
            "Tamil vocal song" to "Hukum Anirudh",
            "Hindi song" to "Kesariya Arijit Singh",
            "Telugu song" to "Butta Bomma",
            "Rap artist" to "Hanumankind",
            "Explicit instrumental query" to "Interstellar Piano Instrumental",
            "Explicit BGM query" to "Vikram BGM Theme",
            "Ambiguous song title" to "Believer",
            "Exact album or playlist query" to "Aavesham"
        )

        val failures = mutableListOf<String>()
        for ((label, query) in scenarios) {
            val page = musicRepo.searchMultiEntity(
                query = query,
                category = SearchFilterCategory.ALL,
                limit = 15,
                includeSongs = true
            )
            println(
                "[LIVE_SEARCH][$label] q='$query' -> songs=${page.songs.size} " +
                    "(top='${page.songs.firstOrNull()?.title}' [${page.songs.firstOrNull()?.providerId}:${page.songs.firstOrNull()?.id}]), " +
                    "albums=${page.albums.size}, artists=${page.artists.size}, playlists=${page.playlists.size}, errors=${page.providerErrors}"
            )
            val totalEntities = page.songs.size + page.albums.size + page.artists.size + page.playlists.size
            if (totalEntities == 0) {
                failures.add("$label ('$query') returned 0 results")
            }
        }
        assertTrue("Live search failures: $failures", failures.isEmpty())
    }

    @Test
    fun `live lyrics retrieval, mismatch protection, and local embedded audit across 6 scenarios`() = runBlocking {
        assumeTrue("Skipped unless -DrunLiveDiscoveryAudit=true is set", isEnabled)

        val better = BetterLyricsProvider(httpClient, json)
        val lrcLib = LrcLibLyricsProvider(httpClient, json)
        val kugou = KugouLyricsProvider(httpClient, json)
        val repo = LyricsRepository(
            context = null,
            lrcLibProvider = lrcLib,
            kugouProvider = kugou,
            betterLyricsProvider = better,
            translationProvider = null,
            metadataCacheDao = null,
            dispatchers = dispatchers
        )

        // 1. Line-timed / synced recording
        val lineTimedSong = Song(
            id = "yt_lrc_1",
            title = "Blinding Lights",
            artist = "The Weeknd",
            album = "After Hours",
            durationSeconds = 200L
        )
        val lineLyrics = repo.getLyrics(lineTimedSong)
        println("[LIVE_LYRICS][Synced/Word] '${lineTimedSong.title}' -> source=${lineLyrics.source}, syncType=${lineLyrics.syncType}, lines=${lineLyrics.lines.size}, status=${lineLyrics.status}")
        assertTrue(lineLyrics.syncType == LyricsSyncType.LINE_SYNCED || lineLyrics.syncType == LyricsSyncType.WORD_SYNCED)

        // 2. Non-existent nonsense track -> clean NOT_FOUND without fabricating lyrics
        val missingSong = Song(
            id = "yt_missing_xyz",
            title = "XyzQwkNonExistentTrack998172",
            artist = "Unknown Synthetic Performer 9981",
            durationSeconds = 180L
        )
        val missingLyrics = repo.getLyrics(missingSong)
        println("[LIVE_LYRICS][Missing] -> syncType=${missingLyrics.syncType}, status=${missingLyrics.status}, lines=${missingLyrics.lines.size}")
        assertEquals(LyricsSyncType.NOT_FOUND, missingLyrics.syncType)
        assertTrue(missingLyrics.lines.isEmpty())

        // 3. Version mismatch protection (requesting a Karaoke/Slowed version won't falsely claim matching lyrics if rejected or missing)
        val mismatchedSong = Song(
            id = "yt_mismatch_1",
            title = "Blinding Lights (8D Slowed Karaoke Version)",
            artist = "Synthetic Karaoke Ensemble",
            durationSeconds = 260L
        )
        val mismatchedLyrics = repo.getLyrics(mismatchedSong)
        println("[LIVE_LYRICS][Mismatch] -> syncType=${mismatchedLyrics.syncType}, status=${mismatchedLyrics.status}, source=${mismatchedLyrics.source}")
        assertTrue(
            mismatchedLyrics.status == LyricsLookupStatus.NOT_FOUND ||
                mismatchedLyrics.status == LyricsLookupStatus.MISMATCH_REJECTED
        )

        // 4. Local container embedded lyrics extraction (synthetic ID3v2 USLT)
        val usltText = "[00:01.00]Embedded Local Verification Line"
        val lyricBytes = usltText.toByteArray(StandardCharsets.UTF_8)
        val usltPayload = byteArrayOf(3, 'e'.code.toByte(), 'n'.code.toByte(), 'g'.code.toByte(), 0) + lyricBytes
        val frameHead = "USLT".toByteArray(Charsets.US_ASCII) + byteArrayOf(
            0, 0, ((usltPayload.size ushr 8) and 0xFF).toByte(), (usltPayload.size and 0xFF).toByte(), 0, 0
        )
        val id3Body = frameHead + usltPayload
        val sz = id3Body.size
        val id3Bytes = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0, 0, 0, ((sz ushr 7) and 0x7F).toByte(), (sz and 0x7F).toByte()) + id3Body
        val embedded = LocalEmbeddedLyricsReader.extractFromStream(BufferedInputStream(ByteArrayInputStream(id3Bytes)))
        println("[LIVE_LYRICS][Embedded] -> format=${embedded?.containerFormat}, synced=${embedded?.isSynced}")
        assertNotNull(embedded)
        assertTrue(embedded!!.isSynced)
    }
}
