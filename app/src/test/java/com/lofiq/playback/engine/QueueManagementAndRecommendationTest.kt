package com.lofiq.playback.engine

import android.content.Context
import android.net.Uri
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.lofiq.core.common.ConnectivityState
import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.common.NetworkConnectivityStatus
import com.lofiq.core.common.NetworkQualityMonitor
import com.lofiq.core.database.dao.QueueSnapshotDao
import com.lofiq.core.database.entities.QueueSnapshotEntity
import com.lofiq.core.database.entities.SongEntity
import com.lofiq.core.datastore.LofiQPreferences
import com.lofiq.core.model.AudioQuality
import com.lofiq.core.model.PlaybackRepeatMode
import com.lofiq.core.model.QueueItemTier
import com.lofiq.core.model.QueueSourceType
import com.lofiq.core.model.Song
import com.lofiq.data.jiosaavn.JioSaavnClient
import com.lofiq.feature.home.discovery.ArtistIdentityNormalizer
import com.lofiq.feature.home.discovery.MusicLanguage
import com.lofiq.resolver.core.ResolutionResult
import com.lofiq.resolver.manager.ResolverManager
import com.lofiq.resolver.providers.youtube.YouTubeMetadataProvider
import com.lofiq.resolver.providers.youtube.YtRadioPage
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class QueueManagementAndRecommendationTest {

    private val testDispatcher = StandardTestDispatcher()
    private val testDispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = testDispatcher
        override val io: CoroutineDispatcher = testDispatcher
        override val default: CoroutineDispatcher = testDispatcher
        override val unconfined: CoroutineDispatcher = testDispatcher
    }

    private lateinit var tempDir: File
    private lateinit var slotA: ExoPlayer
    private lateinit var slotB: ExoPlayer
    private lateinit var resolverManager: ResolverManager
    private lateinit var networkMonitor: NetworkQualityMonitor

    private fun song(
        id: String,
        title: String,
        artist: String = "Artist $id",
        album: String = "",
        language: String = "",
        durationSeconds: Long = 220L,
        providerId: String = "jiosaavn"
    ) = Song(
        id = id,
        title = title,
        artist = artist,
        album = album,
        durationSeconds = durationSeconds,
        artworkUrl = "https://example.com/$id.jpg",
        highResArtworkUrl = "https://example.com/${id}_hq.jpg",
        providerId = providerId,
        language = language
    )

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        tempDir = Files.createTempDirectory("lofiq_queue_mgmt_test").toFile()
        mockkStatic(Uri::class)
        every { Uri.parse(any()) } returns mockk(relaxed = true)
        every { Uri.fromFile(any()) } returns mockk(relaxed = true)

        slotA = mockk(relaxed = true) {
            every { playbackState } returns Player.STATE_READY
            every { volume } returns 1.0f
            every { audioSessionId } returns 101
            every { currentPosition } returns 0L
            every { duration } returns 220_000L
        }
        slotB = mockk(relaxed = true) {
            every { playbackState } returns Player.STATE_IDLE
            every { volume } returns 1.0f
            every { audioSessionId } returns 102
        }
        resolverManager = mockk(relaxed = true) {
            coEvery { resolve(any()) } returns ResolutionResult(
                songId = "resolved",
                streamUrl = "https://stream.example.com/audio.m4a",
                mimeType = "audio/mp4",
                bitrateKbps = 256,
                quality = AudioQuality.HIGH,
                providerId = "jiosaavn"
            )
        }
        networkMonitor = mockk(relaxed = true) {
            every { connectivityState } returns MutableStateFlow(
                ConnectivityState(
                    status = NetworkConnectivityStatus.ONLINE,
                    hasInternetCapability = true,
                    isValidated = true
                )
            )
            every { isOnlineNow() } returns true
        }
    }

    @After
    fun tearDown() {
        unmockkStatic(Uri::class)
        Dispatchers.resetMain()
        tempDir.deleteRecursively()
    }

    private fun createEngine(
        prefs: LofiQPreferences = mockk(relaxed = true) {
            every { crossfadeDurationSec } returns emptyFlow()
            every { wifiAudioQuality } returns emptyFlow()
            every { mobileAudioQuality } returns emptyFlow()
            every { repeatMode } returns emptyFlow()
            every { shuffleEnabled } returns emptyFlow()
            every { smartAutoplayEnabled } returns flowOf(true)
            every { queueSessionMetadataJson } returns flowOf(null)
        },
        queueDao: QueueSnapshotDao = mockk(relaxed = true) {
            coEvery { getPersistedQueue() } returns emptyList()
        },
        queueEngine: QueueRecommendationEngine? = QueueRecommendationEngine()
    ): PlaybackEngine {
        val context = mockk<Context>(relaxed = true) {
            every { getExternalFilesDir(any()) } returns tempDir
            every { filesDir } returns tempDir
        }
        return PlaybackEngine(
            context = context,
            playerSlotA = slotA,
            playerSlotB = slotB,
            audioRoutingManager = mockk(relaxed = true),
            resolverManager = resolverManager,
            resolutionCache = mockk(relaxed = true),
            prefetchManager = mockk(relaxed = true),
            youTubeMetadataProvider = null,
            songDao = mockk(relaxed = true),
            favoriteDao = mockk(relaxed = true),
            historyDao = mockk(relaxed = true),
            queueSnapshotDao = queueDao,
            preferences = prefs,
            networkQualityMonitor = networkMonitor,
            lyricsRepository = null,
            dispatchers = testDispatchers,
            audioFocusManager = mockk(relaxed = true) {
                every { requestAudioFocus() } returns true
                every { ensureAudioFocus() } returns true
            },
            wakeLockManager = mockk(relaxed = true),
            screenStateMonitor = mockk(relaxed = true),
            diagnosticLogger = mockk(relaxed = true),
            audioEffectsController = mockk(relaxed = true),
            queueRecommendationEngine = queueEngine
        )
    }

    // -------------------------------------------------------------------------
    // 1. Contextual Recommendation Quality, Language Lock, Mood & Anti-Flooding
    // -------------------------------------------------------------------------

    @Test
    fun `malayalam romantic seed locks Malayalam recommendations and rejects off-language or dance whiplash`() {
        val seed = song(
            id = "ml_seed",
            title = "Parayuvaan",
            artist = "Sid Sriram, Neha Nair",
            album = "Ishq",
            language = "Malayalam"
        )
        val context = QueueRecommendationPlanner.buildContextProfile(
            seedSong = seed,
            recentContextSongs = emptyList(),
            sourceType = QueueSourceType.SEARCH_RESULT
        )
        assertEquals(MusicLanguage.MALAYALAM, context.anchorLanguage)

        val candidates = listOf(
            song("ml_1", "Uyire", "Sid Sriram", album = "Gauthamante Radham", language = "Malayalam"),
            song("ml_2", "Jeevamshamayi", "KS Harisankar, Shreya Ghoshal", album = "Theevandi", language = "Malayalam"),
            song("hi_1", "Kesariya", "Arijit Singh", album = "Brahmastra", language = "Hindi"),
            song("ta_1", "Munbe Vaa", "Shreya Ghoshal", album = "Sillunu Oru Kaadhal", language = "Tamil"),
            song("en_1", "Blinding Lights", "The Weeknd", album = "After Hours", language = "English"),
            song("ml_party", "Lailakame DJ Club Remix", "DJ Night", album = "Party Mix", language = "Malayalam")
        )

        val ranked = QueueRecommendationPlanner.rankCandidates(
            candidates = candidates,
            seedSong = seed,
            context = context
        )
        val titles = ranked.map { it.analysis.song.title }
        assertTrue(titles.contains("Uyire"))
        assertTrue(titles.contains("Jeevamshamayi"))
        assertFalse("Hindi song must be excluded during Malayalam session", titles.contains("Kesariya"))
        assertFalse("Tamil song must be excluded during Malayalam session", titles.contains("Munbe Vaa"))
        assertFalse("English song must be excluded", titles.contains("Blinding Lights"))
        assertFalse("Party remix must be blocked in romantic melody mode", titles.contains("Lailakame DJ Club Remix"))
    }

    @Test
    fun `same-movie Khalifa soundtrack flood protection caps cluster tracks and avoids adjacent duplicates`() {
        val seed = song(
            id = "khalifa_1",
            title = "Khalifa Title Track",
            artist = "Jakes Bejoy",
            album = "Khalifa (Original Motion Picture Soundtrack)",
            language = "Malayalam"
        )
        val context = QueueRecommendationPlanner.buildContextProfile(
            seedSong = seed,
            recentContextSongs = emptyList(),
            sourceType = QueueSourceType.SEARCH_RESULT
        )

        val candidates = listOf(
            song("k2", "Nilaave (From \"Khalifa\")", "Jakes Bejoy", album = "Khalifa", language = "Malayalam"),
            song("k3", "Kanmani (From \"Khalifa\")", "Jakes Bejoy", album = "Khalifa", language = "Malayalam"),
            song("k4", "Mazha (From \"Khalifa\")", "Jakes Bejoy", album = "Khalifa", language = "Malayalam"),
            song("k5", "Raavu (From \"Khalifa\")", "Jakes Bejoy", album = "Khalifa", language = "Malayalam"),
            song("k6", "Theeram (From \"Khalifa\")", "Jakes Bejoy", album = "Khalifa", language = "Malayalam"),
            song("other_1", "Manavaalan Thug", "Dabzee, Sushin Shyam", album = "Thallumaala", language = "Malayalam"),
            song("other_2", "Pavizha Mazha", "KS Harisankar", album = "Athiran", language = "Malayalam"),
            song("other_3", "Kiliye", "Hesham Abdul Wahab", album = "Hridayam", language = "Malayalam"),
            song("other_4", "Aaradhike", "Sooraj Santhosh", album = "Ambili", language = "Malayalam"),
            song("other_5", "Oru Rathri Koodi", "Gopi Sundar", album = "Summer in Bethlehem", language = "Malayalam")
        )

        val ranked = QueueRecommendationPlanner.rankCandidates(
            candidates = candidates,
            seedSong = seed,
            context = context
        )
        val selected = QueueRecommendationPlanner.selectDiverseSequence(
            rankedCandidates = ranked,
            context = context,
            existingUpcomingSongs = emptyList(),
            recentlyPlayedSongs = listOf(seed),
            limit = 8
        )

        val khalifaCount = selected.count { QueueRecommendationPlanner.canonicalAlbumKey(it) == "khalifa" }
        assertTrue(
            "Same movie/album tracks from Khalifa must be capped (<= 2), got $khalifaCount",
            khalifaCount <= 2
        )
        // Ensure diverse movies/soundtracks make up most of the queue
        assertTrue(selected.size >= 6)
    }

    @Test
    fun `classifier and queue planner filter out ambient rain, ASMR, karaoke, trailers and podcasts`() {
        val seed = song(
            id = "hi_seed",
            title = "Tum Hi Ho",
            artist = "Arijit Singh",
            album = "Aashiqui 2",
            language = "Hindi"
        )
        val context = QueueRecommendationPlanner.buildContextProfile(
            seedSong = seed,
            recentContextSongs = emptyList(),
            sourceType = QueueSourceType.SINGLE_SONG
        )

        val candidates = listOf(
            song("rain", "Heavy Rain and Thunder Sounds for Sleeping", "Nature Sounds", language = "Hindi", durationSeconds = 3600),
            song("asmr", "ASMR Whispering Soft Rain", "Sleep Studio", language = "Hindi"),
            song("karaoke", "Agar Tum Saath Ho Karaoke Instrumental", "Karaoke Hub", language = "Hindi"),
            song("trailer", "Fighter Official Trailer Teaser", "Viakoma", language = "Hindi"),
            song("pod", "Arijit Singh Full Interview Podcast", "Talk Show", language = "Hindi", durationSeconds = 1900),
            song("valid_1", "Agar Tum Saath Ho", "Arijit Singh, Alka Yagnik", album = "Tamasha", language = "Hindi"),
            song("valid_2", "Channa Mereya", "Arijit Singh", album = "Ae Dil Hai Mushkil", language = "Hindi")
        )

        val ranked = QueueRecommendationPlanner.rankCandidates(candidates, seed, context)
        val titles = ranked.map { it.analysis.song.title }

        assertFalse(titles.any { it.contains("Heavy Rain") })
        assertFalse(titles.any { it.contains("ASMR") })
        assertFalse(titles.any { it.contains("Karaoke") })
        assertFalse(titles.any { it.contains("Trailer") })
        assertFalse(titles.any { it.contains("Podcast") })
        assertTrue(titles.contains("Agar Tum Saath Ho"))
        assertTrue(titles.contains("Channa Mereya"))
    }

    @Test
    fun `cross-provider canonical deduplication removes JioSaavn and YouTube duplicates and disliked tracks`() {
        val seed = song("s1", "Aaradhike", "Sooraj Santhosh", album = "Ambili", language = "Malayalam")
        val context = QueueRecommendationPlanner.buildContextProfile(seed, emptyList(), QueueSourceType.SINGLE_SONG)

        val candidates = listOf(
            song("yt_dup", "Aaradhike (Official Audio)", "Sooraj Santhosh", language = "Malayalam", providerId = "youtube"),
            song("js_reordered", "Aaradhike", "Rex Vijayan, Sooraj Santhosh", album = "Ambili", language = "Malayalam", providerId = "jiosaavn"),
            song("js_blank", "Aaradhike (From \"Ambili\")", "", album = "Malayalam Hits", language = "Malayalam", providerId = "jiosaavn"),
            song("js_a", "Malare", "Vijay Yesudas", album = "Premam", language = "Malayalam", providerId = "jiosaavn"),
            song("yt_a", "Malare - Premam Official Video", "Vijay Yesudas", language = "Malayalam", providerId = "youtube"),
            song("js_b", "Pavizha Mazha", "KS Harisankar", album = "Athiran", language = "Malayalam", providerId = "jiosaavn"),
            song("disliked", "Poomuthole", "Niranj Suresh", album = "Joseph", language = "Malayalam", providerId = "jiosaavn")
        )

        val ranked = QueueRecommendationPlanner.rankCandidates(
            candidates = candidates,
            seedSong = seed,
            context = context,
            dislikedSongIds = setOf("disliked"),
            excludedCanonicalKeys = emptySet()
        )
        val canonicalKeys = ranked.map { ArtistIdentityNormalizer.canonicalTrackIdentity(it.analysis.song) }

        assertEquals("Duplicate songs across providers must collapse cleanly", canonicalKeys.distinct().size, canonicalKeys.size)
        assertFalse(ranked.any { it.analysis.song.title.startsWith("Aaradhike") })
        assertFalse(ranked.any { it.analysis.song.id == "disliked" })
        assertTrue(ranked.any { it.analysis.song.id == "js_a" || it.analysis.song.id == "yt_a" })
    }

    @Test
    fun `artist radio prioritizes seed artist catalog over unrelated tracks`() {
        val seed = song("yt_sid1", "Kaanekkaane", "Sid Sriram", language = "Malayalam", providerId = "youtube")
        val context = QueueRecommendationPlanner.buildContextProfile(
            seedSong = seed,
            recentContextSongs = emptyList(),
            sourceType = QueueSourceType.ARTIST_RADIO,
            seedArtistName = "Sid Sriram"
        )
        val candidates = listOf(
            song("other", "Unrelated Hit", "Other Singer", language = "Malayalam"),
            song("sid2", "Uyire", "Sid Sriram", language = "Malayalam"),
            song("sid3", "Parayuvaan", "Sid Sriram, Neha Nair", language = "Malayalam")
        )
        val ranked = QueueRecommendationPlanner.rankCandidates(candidates, seed, context)
        assertTrue(
            "Top artist radio results must feature Sid Sriram first",
            ranked.take(2).all { it.analysis.song.artist.contains("Sid Sriram") }
        )
    }

    @Test
    fun `engine merges YouTube radio continuation and JioSaavn structured metadata cleanly`() = runTest(testDispatcher) {
        val seed = song("yt_AbCdEfGhIjK", "Munbe Vaa", "Shreya Ghoshal", language = "Tamil", providerId = "youtube")
        val ytProvider = mockk<YouTubeMetadataProvider> {
            coEvery { fetchRadioPage("AbCdEfGhIjK", any(), any()) } returns YtRadioPage(
                songs = listOf(
                    song("yt_11111111111", "New York Nagaram", "AR Rahman", language = "Tamil", providerId = "youtube"),
                    song("yt_22222222222", "Munbe Vaa (Official Video)", "Shreya Ghoshal", language = "Tamil", providerId = "youtube"),
                    song("yt_33333333333", "Noise Heavy Rain 10 Hours", "Nature", language = "Tamil", providerId = "youtube")
                ),
                continuationToken = "NEXT_TOKEN_1"
            )
        }
        val jioSaavn = mockk<JioSaavnClient>(relaxed = true)
        coEvery { jioSaavn.searchSongs(any(), any()) } returns emptyList()

        val engine = QueueRecommendationEngine(ytProvider, jioSaavn, null)
        val result = engine.fetchNextRecommendedTracks(
            seedSong = seed,
            sourceType = QueueSourceType.SEARCH_RESULT,
            existingUpcomingSongs = emptyList(),
            recentlyPlayedSongs = listOf(seed),
            excludedCanonicalKeys = emptySet(),
            dislikedSongIds = emptySet(),
            limit = 6
        )

        assertEquals(MusicLanguage.TAMIL, result.anchorLanguage)
        assertTrue(result.selectedForQueue.any { it.title == "New York Nagaram" })
        assertFalse(result.selectedForQueue.any { it.title.contains("Munbe Vaa") })
        assertFalse(result.selectedForQueue.any { it.title.contains("Heavy Rain") })
    }

    // -------------------------------------------------------------------------
    // 2. Real PlaybackEngine Queue Tier Ordering, Shuffle, Autoplay & Recovery
    // -------------------------------------------------------------------------

    private fun TestScope.drainQueueTasks() {
        repeat(4) { runCurrent() }
    }

    @Test
    fun `playNext LIFO and addToQueue FIFO follow A D C B E F order and sit ahead of autoplay filler`() = runTest(testDispatcher) {
        val engine = createEngine(queueEngine = null)
        try {
            val a = song("A", "Track A")
            val b = song("B", "Track B")
            val c = song("C", "Track C")
            val d = song("D", "Track D")
            val e = song("E", "Track E")
            val f = song("F", "Track F")

            engine.playSong(a, QueueSourceType.SINGLE_SONG)
            drainQueueTasks()

            engine.playNextInQueue(b)
            drainQueueTasks()
            engine.playNextInQueue(c)
            drainQueueTasks()
            engine.playNextInQueue(d)
            drainQueueTasks()
            engine.addToQueue(e)
            drainQueueTasks()
            engine.addToQueue(f)
            drainQueueTasks()

            val state = engine.playerState.value
            assertEquals(listOf("A", "D", "C", "B", "E", "F"), state.queue.map { it.id })
            assertEquals(QueueItemTier.CONTEXT_TRACK, state.queueItems[0].tier)
            assertEquals(QueueItemTier.MANUAL_PLAY_NEXT, state.queueItems[1].tier)
            assertEquals(QueueItemTier.MANUAL_ADDED, state.queueItems[4].tier)
        } finally {
            engine.release()
        }
    }

    @Test
    fun `disabling Smart Autoplay strips autoplay filler while preserving manual queued tracks`() = runTest(testDispatcher) {
        val prefs = mockk<LofiQPreferences>(relaxed = true) {
            every { crossfadeDurationSec } returns emptyFlow()
            every { wifiAudioQuality } returns emptyFlow()
            every { mobileAudioQuality } returns emptyFlow()
            every { repeatMode } returns emptyFlow()
            every { shuffleEnabled } returns emptyFlow()
            every { smartAutoplayEnabled } returns flowOf(true)
            every { queueSessionMetadataJson } returns flowOf(null)
        }
        val seed = song("ml_seed", "Parayuvaan", "Sid Sriram", language = "Malayalam")
        val auto1 = song("auto_1", "Uyire", "Sid Sriram", language = "Malayalam")
        val manualNext = song("manual_1", "Malare", "Vijay Yesudas", language = "Malayalam")

        val fakeQueueEngine = mockk<QueueRecommendationEngine>(relaxed = true) {
            coEvery {
                fetchNextRecommendedTracks(any(), any(), any(), any(), any(), any(), any(), any())
            } returns QueueRecommendationResult(
                selectedForQueue = listOf(auto1),
                rankedPreviewPool = listOf(auto1),
                anchorLanguage = MusicLanguage.MALAYALAM,
                anchorMood = QueueMood.ROMANTIC_MELODY
            )
        }
        val engine = createEngine(prefs = prefs, queueEngine = fakeQueueEngine)
        try {
            engine.playSong(seed, QueueSourceType.SEARCH_RESULT)
            drainQueueTasks()

            engine.playNextInQueue(manualNext)
            drainQueueTasks()
            assertEquals(listOf("ml_seed", "manual_1", "auto_1"), engine.playerState.value.queue.map { it.id })

            engine.setSmartAutoplay(false)
            drainQueueTasks()

            val afterDisable = engine.playerState.value
            assertFalse(afterDisable.isSmartAutoplayEnabled)
            assertEquals(listOf("ml_seed", "manual_1"), afterDisable.queue.map { it.id })
        } finally {
            engine.release()
        }
    }

    @Test
    fun `toggleShuffle keeps current and manual Play Next ahead while reversible unshuffle restores order`() = runTest(testDispatcher) {
        val engine = createEngine(queueEngine = null)
        try {
            val songs = (1..6).map { song("S$it", "Song $it", "Artist $it") }
            val playNextTrack = song("PN", "Manual Next", "Special")

            engine.playQueue(songs, startIndex = 0, sourceType = QueueSourceType.PLAYLIST)
            drainQueueTasks()
            engine.playNextInQueue(playNextTrack)
            drainQueueTasks()

            val originalIds = engine.playerState.value.queue.map { it.id }
            assertEquals(listOf("S1", "PN", "S2", "S3", "S4", "S5", "S6"), originalIds)

            engine.toggleShuffle()
            drainQueueTasks()
            val shuffledState = engine.playerState.value
            assertTrue(shuffledState.isShuffleEnabled)
            assertEquals("S1", shuffledState.queue[0].id)
            assertEquals("PN", shuffledState.queue[1].id)

            engine.toggleShuffle()
            drainQueueTasks()
            val restoredState = engine.playerState.value
            assertFalse(restoredState.isShuffleEnabled)
            assertEquals(originalIds, restoredState.queue.map { it.id })
        } finally {
            engine.release()
        }
    }

    @Test
    fun `cold boot restores persisted queue session paused with sourceType and autoplay setting`() = runTest(testDispatcher) {
        val jsonPayload = """
            {
              "sourceType": "${QueueSourceType.ALBUM.name}",
              "seedArtistName": "Sushin Shyam",
              "itemMeta": [
                {"orderIndex": 0, "tier": "${QueueItemTier.CONTEXT_TRACK.name}", "originalIndex": 0},
                {"orderIndex": 1, "tier": "${QueueItemTier.MANUAL_ADDED.name}", "originalIndex": 1}
              ]
            }
        """.trimIndent()
        val prefs = mockk<LofiQPreferences>(relaxed = true) {
            every { crossfadeDurationSec } returns emptyFlow()
            every { wifiAudioQuality } returns emptyFlow()
            every { mobileAudioQuality } returns emptyFlow()
            every { repeatMode } returns flowOf(PlaybackRepeatMode.OFF)
            every { shuffleEnabled } returns flowOf(false)
            every { smartAutoplayEnabled } returns flowOf(false)
            every { queueSessionMetadataJson } returns flowOf(jsonPayload)
            every { wasExplicitlyStopped } returns flowOf(false)
            every { lastPlayedPositionMs } returns flowOf(42_000L)
        }
        val queueDao = mockk<QueueSnapshotDao>(relaxed = true) {
            coEvery { getSnapshotItems() } returns listOf(
                QueueSnapshotEntity(songId = "T1", orderIndex = 0, isCurrent = true),
                QueueSnapshotEntity(songId = "T2", orderIndex = 1, isCurrent = false)
            )
            coEvery { getPersistedQueue() } returns listOf(
                SongEntity(
                    id = "T1",
                    title = "Track 1",
                    artist = "Sushin Shyam",
                    album = "Aavesham",
                    durationSeconds = 210L,
                    artworkUrl = "",
                    highResArtworkUrl = "",
                    sourceUrl = "",
                    providerId = "jiosaavn",
                    quality = AudioQuality.HIGH.name,
                    addedAt = 1_000L
                ),
                SongEntity(
                    id = "T2",
                    title = "Track 2",
                    artist = "Sushin Shyam",
                    album = "Aavesham",
                    durationSeconds = 200L,
                    artworkUrl = "",
                    highResArtworkUrl = "",
                    sourceUrl = "",
                    providerId = "jiosaavn",
                    quality = AudioQuality.HIGH.name,
                    addedAt = 2_000L
                )
            )
        }

        val engine = createEngine(prefs = prefs, queueDao = queueDao, queueEngine = null)
        try {
            drainQueueTasks()

            val restored = engine.playerState.value
            assertFalse("Cold boot restore must stay paused", restored.isPlaying)
            assertEquals("T1", restored.currentSong?.id)
            assertEquals(QueueSourceType.ALBUM, restored.queueSourceType)
            assertFalse(restored.isSmartAutoplayEnabled)
            assertEquals(QueueItemTier.MANUAL_ADDED, restored.queueItems[1].tier)
        } finally {
            engine.release()
        }
    }

    @Test
    fun `multi-language user preferences do not break single-language Malayalam active session`() {
        val seed = song("ml_1", "Parayuvaan", "Sid Sriram", album = "Ishq", language = "Malayalam")
        val context = QueueRecommendationPlanner.buildContextProfile(
            seedSong = seed,
            recentContextSongs = emptyList(),
            sourceType = QueueSourceType.SONG_RADIO,
            explicitPreferredLanguages = listOf(MusicLanguage.MALAYALAM, MusicLanguage.TAMIL, MusicLanguage.HINDI),
            explicitFavoriteArtists = listOf("Arijit Singh")
        )
        assertEquals(MusicLanguage.MALAYALAM, context.anchorLanguage)

        val candidates = listOf(
            song("hi_a", "Kesariya", "Arijit Singh", album = "Brahmastra", language = "Hindi"),
            song("ta_a", "Vaseegara", "Harris Jayaraj", album = "Minnale", language = "Tamil"),
            song("ml_a", "Uyire", "Sid Sriram", album = "Gauthamante Radham", language = "Malayalam")
        )
        val ranked = QueueRecommendationPlanner.rankCandidates(candidates, seed, context)
        assertEquals(listOf("ml_a"), ranked.map { it.analysis.song.id })
    }

    @Test
    fun `reorder remove and clear preserve active track and exclude removed song from refills`() = runTest(testDispatcher) {
        val seed = song("ml_seed", "Parayuvaan", "Sid Sriram", language = "Malayalam")
        val s1 = song("s1", "Uyire", "Sid Sriram", language = "Malayalam")
        val s2 = song("s2", "Malare", "Vijay Yesudas", language = "Malayalam")
        val s3 = song("s3", "Pavizha Mazha", "KS Harisankar", language = "Malayalam")

        val engine = createEngine(queueEngine = null)
        try {
            engine.playQueue(listOf(seed, s1, s2, s3), startIndex = 0, sourceType = QueueSourceType.PLAYLIST)
            drainQueueTasks()

            val upcoming = engine.playerState.value.queueItems.drop(1)
            engine.reorderUpcomingQueueItems(listOf(upcoming[2], upcoming[0], upcoming[1]))
            drainQueueTasks()
            assertEquals(listOf("ml_seed", "s3", "s1", "s2"), engine.playerState.value.queue.map { it.id })

            engine.removeQueueItem(1)
            drainQueueTasks()
            assertEquals(listOf("ml_seed", "s1", "s2"), engine.playerState.value.queue.map { it.id })

            engine.clearUpcomingQueue()
            drainQueueTasks()
            assertEquals(listOf("ml_seed"), engine.playerState.value.queue.map { it.id })
        } finally {
            engine.release()
        }
    }

    @Test
    fun `stale generation recommendation response is rejected when user switches track mid-fetch`() = runTest(testDispatcher) {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val mlSeed = song("ml_seed", "Parayuvaan", "Sid Sriram", language = "Malayalam")
        val taSeed = song("ta_seed", "Munbe Vaa", "Shreya Ghoshal", language = "Tamil")
        val staleMlTrack = song("ml_stale", "Uyire", "Sid Sriram", language = "Malayalam")
        val freshTaTrack = song("ta_fresh", "Vaseegara", "Harris Jayaraj", language = "Tamil")

        val fakeQueueEngine = mockk<QueueRecommendationEngine>(relaxed = true) {
            coEvery {
                fetchNextRecommendedTracks(
                    seedSong = mlSeed,
                    sourceType = any(),
                    seedArtistName = any(),
                    existingUpcomingSongs = any(),
                    recentlyPlayedSongs = any(),
                    excludedCanonicalKeys = any(),
                    dislikedSongIds = any(),
                    limit = any()
                )
            } coAnswers {
                gate.await()
                QueueRecommendationResult(
                    selectedForQueue = listOf(staleMlTrack),
                    rankedPreviewPool = listOf(staleMlTrack),
                    anchorLanguage = MusicLanguage.MALAYALAM,
                    anchorMood = QueueMood.ROMANTIC_MELODY
                )
            }
            coEvery {
                fetchNextRecommendedTracks(
                    seedSong = taSeed,
                    sourceType = any(),
                    seedArtistName = any(),
                    existingUpcomingSongs = any(),
                    recentlyPlayedSongs = any(),
                    excludedCanonicalKeys = any(),
                    dislikedSongIds = any(),
                    limit = any()
                )
            } returns QueueRecommendationResult(
                selectedForQueue = listOf(freshTaTrack),
                rankedPreviewPool = listOf(freshTaTrack),
                anchorLanguage = MusicLanguage.TAMIL,
                anchorMood = QueueMood.ROMANTIC_MELODY
            )
        }

        val engine = createEngine(queueEngine = fakeQueueEngine)
        try {
            engine.playSong(mlSeed, QueueSourceType.SEARCH_RESULT)
            drainQueueTasks()
            engine.playSong(taSeed, QueueSourceType.SEARCH_RESULT)
            drainQueueTasks()

            gate.complete(Unit)
            drainQueueTasks()

            val ids = engine.playerState.value.queue.map { it.id }
            assertFalse("Stale Malayalam batch must never leak into Tamil session", ids.contains("ml_stale"))
            assertTrue("Fresh Tamil batch must remain intact", ids.contains("ta_fresh"))
        } finally {
            engine.release()
        }
    }

    @Test
    fun `repeat mode cycles cleanly and user pause is respected when network recovers`() = runTest(testDispatcher) {
        val connectivityFlow = MutableStateFlow(
            ConnectivityState(status = NetworkConnectivityStatus.OFFLINE, hasInternetCapability = false, isValidated = false)
        )
        val recoveryMonitor = mockk<NetworkQualityMonitor>(relaxed = true) {
            every { connectivityState } returns connectivityFlow
            every { isOnlineNow() } answers { connectivityFlow.value.isOnlineAndValidated }
        }
        networkMonitor = recoveryMonitor

        val seed = song("ml_seed", "Parayuvaan", "Sid Sriram", language = "Malayalam")
        val nextTrack = song("ml_next", "Uyire", "Sid Sriram", language = "Malayalam")
        val fakeQueueEngine = mockk<QueueRecommendationEngine>(relaxed = true) {
            coEvery {
                fetchNextRecommendedTracks(any(), any(), any(), any(), any(), any(), any(), any())
            } returns QueueRecommendationResult(
                selectedForQueue = listOf(nextTrack),
                rankedPreviewPool = listOf(nextTrack),
                anchorLanguage = MusicLanguage.MALAYALAM,
                anchorMood = QueueMood.ROMANTIC_MELODY
            )
        }

        val engine = createEngine(queueEngine = fakeQueueEngine)
        try {
            connectivityFlow.value = ConnectivityState(NetworkConnectivityStatus.ONLINE, hasInternetCapability = true, isValidated = true)
            engine.playSong(seed, QueueSourceType.SINGLE_SONG)
            drainQueueTasks()

            engine.toggleRepeat()
            drainQueueTasks()
            assertEquals(PlaybackRepeatMode.ALL, engine.playerState.value.repeatMode)

            engine.toggleRepeat()
            drainQueueTasks()
            assertEquals(PlaybackRepeatMode.ONE, engine.playerState.value.repeatMode)

            // Pause intentionally, drop network, then recover -> playback stays paused
            engine.pause()
            drainQueueTasks()
            connectivityFlow.value = ConnectivityState(NetworkConnectivityStatus.OFFLINE, hasInternetCapability = false, isValidated = false)
            drainQueueTasks()
            connectivityFlow.value = ConnectivityState(NetworkConnectivityStatus.RECONNECTED, hasInternetCapability = true, isValidated = true)
            drainQueueTasks()

            assertFalse("Intentional pause must not auto-resume on network recovery", engine.playerState.value.isPlaying)
        } finally {
            engine.release()
        }
    }

    @Test
    fun `composer versus singer credits for same soundtrack track are deduplicated while covers and remixes remain distinct`() {
        val seed = song(
            id = "hi_seed",
            title = "Tum Hi Ho",
            artist = "Arijit Singh",
            album = "Aashiqui 2",
            language = "Hindi",
            durationSeconds = 262L,
            providerId = "jiosaavn"
        )
        val context = QueueRecommendationPlanner.buildContextProfile(
            seedSong = seed,
            recentContextSongs = emptyList(),
            sourceType = QueueSourceType.SINGLE_SONG
        )

        val candidates = listOf(
            song(
                id = "dup_composer",
                title = "Tum Hi Ho (From \"Aashiqui 2\")",
                artist = "Mithoon",
                album = "World Music Day - Best Of Bollywood Hits",
                language = "Hindi",
                durationSeconds = 262L,
                providerId = "jiosaavn"
            ),
            song(
                id = "valid_remix",
                title = "Agar Tum Saath Ho",
                artist = "Arijit Singh, Alka Yagnik",
                album = "Tamasha",
                language = "Hindi",
                durationSeconds = 341L
            ),
            song(
                id = "distinct_unplugged",
                title = "Tum Hi Ho (Unplugged)",
                artist = "Shraddha Sharma",
                album = "Unplugged Sessions",
                language = "Hindi",
                durationSeconds = 215L
            ),
            song(
                id = "distinct_live",
                title = "Tum Hi Ho (Live)",
                artist = "Arijit Singh",
                album = "Live In Concert",
                language = "Hindi",
                durationSeconds = 310L
            ),
            song(
                id = "distinct_lofi",
                title = "Tum Hi Ho (Lo-Fi Acoustic)",
                artist = "Lofi Studio",
                album = "Late Night Mix",
                language = "Hindi",
                durationSeconds = 198L
            )
        )

        val ranked = QueueRecommendationPlanner.rankCandidates(candidates, seed, context)
        val ids = ranked.map { it.analysis.song.id }
        assertFalse("Same OST track credited to composer instead of singer must be excluded", ids.contains("dup_composer"))
        assertTrue(ids.contains("valid_remix"))
        assertTrue("Genuine unplugged version must remain distinct", ids.contains("distinct_unplugged"))
        assertTrue("Genuine live performance must remain distinct", ids.contains("distinct_live"))
        assertTrue("Genuine lo-fi version must remain distinct", ids.contains("distinct_lofi"))

        // Also verify genuine dance/club remixes are NOT swallowed by duplicate detection when mood allows
        val neutralSeed = song(
            id = "hi_neutral",
            title = "Zinda",
            artist = "Siddharth Mahadevan",
            album = "Bhaag Milkha Bhaag",
            language = "Hindi",
            durationSeconds = 212L
        )
        val clubRemix = song(
            id = "hi_remix",
            title = "Zinda (Club Remix)",
            artist = "DJ Chetas",
            album = "Bollywood Remixes",
            language = "Hindi",
            durationSeconds = 212L
        )
        val neutralCtx = QueueRecommendationPlanner.buildContextProfile(neutralSeed, emptyList(), QueueSourceType.SINGLE_SONG)
        val neutralRanked = QueueRecommendationPlanner.rankCandidates(listOf(clubRemix), neutralSeed, neutralCtx)
        assertTrue("Genuine club remix must not be wrongly collapsed by duplicate filter", neutralRanked.any { it.analysis.song.id == "hi_remix" })

        val coverSong = song(
            id = "raw_cover",
            title = "Tum Hi Ho (Acoustic Cover)",
            artist = "Indie Vocalist",
            album = "Aashiqui 2",
            language = "Hindi",
            durationSeconds = 262L
        )
        assertTrue(
            "Equivalent keys must never conflate covers with studio OST seed",
            QueueRecommendationPlanner.equivalentTrackKeys(coverSong).none {
                it in QueueRecommendationPlanner.equivalentTrackKeys(seed)
            }
        )
    }

    @Test
    fun `repeat-prevention window blocks pruned queue songs and their multi-credit or composer variants`() = runTest(testDispatcher) {
        // Play a 35-track playlist starting at 0, advance past MAX_RETAINED_HISTORY_ITEMS (30) so track_0 is pruned from currentQueue
        val songs = (0..35).map { idx ->
            song(
                id = "tr_$idx",
                title = if (idx == 0) "Kiliye" else "Song Number $idx",
                artist = if (idx == 0) "Hesham Abdul Wahab" else "Singer $idx",
                album = if (idx == 0) "Hridayam" else "Movie $idx",
                language = "Malayalam",
                durationSeconds = 230L
            )
        }
        val prunedDuplicateSameArtist = song(
            id = "dup_pruned_yt",
            title = "Kiliye (Official Video)",
            artist = "Hesham Abdul Wahab",
            language = "Malayalam",
            durationSeconds = 230L,
            providerId = "youtube"
        )
        val prunedDuplicateMultiCredit = song(
            id = "dup_pruned_multi",
            title = "Kiliye (From \"Hridayam\")",
            artist = "Darshana Rajendran, Hesham Abdul Wahab",
            album = "Malayalam Hits",
            language = "Malayalam",
            durationSeconds = 230L,
            providerId = "jiosaavn"
        )
        val freshValidTrack = song(
            id = "ml_fresh",
            title = "Pavizha Mazha",
            artist = "KS Harisankar",
            album = "Athiran",
            language = "Malayalam",
            durationSeconds = 240L
        )

        val capturedExcluded = mutableListOf<Set<String>>()
        val capturedRecent = mutableListOf<List<Song>>()
        val spyQueueEngine = mockk<QueueRecommendationEngine>(relaxed = true) {
            coEvery {
                fetchNextRecommendedTracks(any(), any(), any(), any(), any(), any(), any(), any())
            } answers {
                val seed = arg<Song>(0)
                val source = arg<QueueSourceType>(1)
                val existing = arg<List<Song>>(3)
                val recent = arg<List<Song>>(4)
                val excluded = arg<Set<String>>(5)
                capturedRecent.add(recent)
                capturedExcluded.add(excluded)
                val ctx = QueueRecommendationPlanner.buildContextProfile(seed, emptyList(), source)
                val ranked = QueueRecommendationPlanner.rankCandidates(
                    candidates = listOf(prunedDuplicateSameArtist, prunedDuplicateMultiCredit, freshValidTrack),
                    seedSong = seed,
                    context = ctx,
                    existingUpcomingSongs = existing,
                    recentlyPlayedSongs = recent,
                    excludedCanonicalKeys = excluded
                )
                QueueRecommendationResult(
                    selectedForQueue = ranked.map { it.analysis.song },
                    rankedPreviewPool = ranked.map { it.analysis.song },
                    anchorLanguage = MusicLanguage.MALAYALAM,
                    anchorMood = QueueMood.NEUTRAL
                )
            }
        }

        val engine = createEngine(queueEngine = spyQueueEngine)
        try {
            engine.playQueue(songs, startIndex = 0, sourceType = QueueSourceType.PLAYLIST)
            drainQueueTasks()

            // Advance 33 steps forward -> currentIndex moves past MAX_RETAINED_HISTORY_ITEMS (30), pruning tr_0..tr_2
            repeat(33) {
                engine.next()
                drainQueueTasks()
            }

            // tr_0 was pruned from visible queue history, yet remains in repeat-prevention history & canonical keys
            assertFalse(engine.playerState.value.queue.any { it.id == "tr_0" })
            val latestExcluded = capturedExcluded.last()
            val latestRecentIds = capturedRecent.last().map { it.id }
            assertTrue("Pruned song must remain in recent repeat-prevention window", "tr_0" in latestRecentIds)
            assertTrue(
                "Equivalent keys for pruned song must remain in excludedCanonicalKeys",
                QueueRecommendationPlanner.equivalentTrackKeys(songs[0]).any { it in latestExcluded }
            )

            val appendedIds = engine.playerState.value.queue.map { it.id }
            assertFalse(appendedIds.contains("dup_pruned_yt"))
            assertFalse(appendedIds.contains("dup_pruned_multi"))
            assertTrue(appendedIds.contains("ml_fresh"))
        } finally {
            engine.release()
        }
    }
}
