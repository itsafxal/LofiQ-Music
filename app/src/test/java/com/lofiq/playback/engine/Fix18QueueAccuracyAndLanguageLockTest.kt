package com.lofiq.playback.engine

import android.content.Context
import android.net.Uri
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.lofiq.core.common.ConnectivityState
import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.common.NetworkConnectivityStatus
import com.lofiq.core.common.NetworkQualityMonitor
import com.lofiq.core.database.dao.FavoriteDao
import com.lofiq.core.database.dao.QueueSnapshotDao
import com.lofiq.core.database.dao.SongDao
import com.lofiq.core.database.entities.QueueSnapshotEntity
import com.lofiq.core.database.entities.SongEntity
import com.lofiq.core.datastore.LofiQPreferences
import com.lofiq.core.model.AudioQuality
import com.lofiq.core.model.PlaybackRepeatMode
import com.lofiq.core.model.QueueItemTier
import com.lofiq.core.model.QueueSourceType
import com.lofiq.core.model.Song
import com.lofiq.data.jiosaavn.JioSaavnClient
import com.lofiq.data.jiosaavn.JioSaavnSong
import com.lofiq.data.repository.MusicRepository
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
import kotlinx.coroutines.CompletableDeferred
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
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class Fix18QueueAccuracyAndLanguageLockTest {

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
        artist: String = "Singer $id",
        album: String = "",
        language: String = "",
        durationSeconds: Long = 225L,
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

    private fun jioSong(
        id: String,
        title: String,
        artist: String,
        album: String,
        language: String,
        durationSeconds: Long = 225L
    ) = JioSaavnSong(
        id = id,
        title = title,
        artist = artist,
        album = album,
        durationSeconds = durationSeconds,
        artworkUrl = "https://example.com/$id.jpg",
        highResArtworkUrl = "https://example.com/${id}_hq.jpg",
        language = language
    )

    @Before
    fun setup() {
        QueueAdmissionGate.clearDiagnostics()
        Dispatchers.setMain(testDispatcher)
        tempDir = Files.createTempDirectory("lofiq_fix18_queue_test").toFile()
        mockkStatic(Uri::class)
        every { Uri.parse(any()) } returns mockk(relaxed = true)
        every { Uri.fromFile(any()) } returns mockk(relaxed = true)

        slotA = mockk(relaxed = true) {
            every { playbackState } returns Player.STATE_READY
            every { volume } returns 1.0f
            every { audioSessionId } returns 201
            every { currentPosition } returns 0L
            every { duration } returns 225_000L
        }
        slotB = mockk(relaxed = true) {
            every { playbackState } returns Player.STATE_IDLE
            every { volume } returns 1.0f
            every { audioSessionId } returns 202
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
                ConnectivityState(NetworkConnectivityStatus.ONLINE, hasInternetCapability = true, isValidated = true)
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

    private fun TestScope.drainQueueTasks() {
        runCurrent()
        runCurrent()
        runCurrent()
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
            every { preferredMusicLanguages } returns flowOf(listOf("Malayalam", "Hindi", "Tamil"))
            every { preferredMusicArtists } returns flowOf(listOf("Arijit Singh", "Anirudh Ravichander"))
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
        val favDao = mockk<FavoriteDao>(relaxed = true) {
            every { observeFavoriteSongs() } returns flowOf(emptyList())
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
            favoriteDao = favDao,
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

    @Test
    fun `malayalam session rejects hindi tamil english and unknown-language unconfirmed candidates`() {
        val seed = song("ml_seed", "Parayuvaan", "Sid Sriram, Neha Nair", album = "Ishq", language = "Malayalam")
        val context = QueueRecommendationPlanner.buildContextProfile(
            seedSong = seed,
            recentContextSongs = emptyList(),
            sourceType = QueueSourceType.SINGLE_SONG,
            explicitPreferredLanguages = listOf(MusicLanguage.MALAYALAM, MusicLanguage.HINDI, MusicLanguage.TAMIL)
        )
        assertEquals(MusicLanguage.MALAYALAM, context.anchorLanguage)

        val candidates = listOf(
            song("ml_ok", "Jeevamshamayi", "KS Harisankar", album = "Theevandi", language = "Malayalam"),
            song("hi_bad", "Kesariya", "Arijit Singh", album = "Brahmastra", language = "Hindi"),
            song("ta_bad", "Munbe Vaa", "Shreya Ghoshal", album = "Sillunu Oru Kaadhal", language = "Tamil"),
            song("en_bad", "Starboy", "The Weeknd", album = "Starboy", language = "English"),
            song("unknown_yt", "Random Unlabelled Track", "Unknown Singer", album = "Mix 2024", language = "", providerId = "youtube")
        )

        val ranked = QueueRecommendationPlanner.rankCandidates(candidates, seed, context)
        assertEquals(listOf("ml_ok"), ranked.map { it.analysis.song.id })

        val diagnostics = QueueAdmissionGate.getRecentDiagnosticEntries()
        assertEquals(QueueAdmissionCode.REJECT_LANGUAGE_MISMATCH, diagnostics.first { it.candidateId == "hi_bad" }.code)
        assertEquals(QueueAdmissionCode.REJECT_LANGUAGE_MISMATCH, diagnostics.first { it.candidateId == "ta_bad" }.code)
        assertEquals(QueueAdmissionCode.REJECT_UNKNOWN_LANGUAGE, diagnostics.first { it.candidateId == "unknown_yt" }.code)
        assertEquals(QueueAdmissionCode.ACCEPT_CONTEXT_COMPATIBLE, diagnostics.first { it.candidateId == "ml_ok" }.code)
    }

    @Test
    fun `romanized malayalam Parayuvaan from Ishq and multilingual artists are never misclassified by keyword or artist guessing`() {
        // Malayalam song from movie "Ishq" WITHOUT language tag must NOT falsely classify as Hindi
        val parayuvaanUntagged = song(
            id = "yt_parayuvaan",
            title = "Parayuvaan (From \"Ishq\")",
            artist = "Sid Sriram, Neha Nair",
            album = "Ishq",
            language = "",
            providerId = "youtube"
        )
        val evidence = QueueAdmissionGate.extractSongLanguageEvidence(parayuvaanUntagged)
        assertEquals(MusicLanguage.MALAYALAM, evidence.language)
        assertEquals(LanguageConfidence.CONFIRMED_SONG_EVIDENCE, evidence.confidence)

        // Pan-India composer Jakes Bejoy on an untagged Tamil/Telugu ambiguous track must remain UNKNOWN
        // rather than getting force-stamped as Malayalam based on artist name alone!
        val jakesUntagged = song(
            id = "yt_jakes_unknown",
            title = "Oru Kadhai",
            artist = "Jakes Bejoy, Sid Sriram",
            album = "Mystery Thriller",
            language = "",
            providerId = "youtube"
        )
        val artistOnlyEvidence = QueueAdmissionGate.extractSongLanguageEvidence(jakesUntagged)
        assertEquals(null, artistOnlyEvidence.language)
        assertEquals(LanguageConfidence.UNKNOWN, artistOnlyEvidence.confidence)
    }

    @Test
    fun `non-vocal BGM, score suites, announcement themes, instrumentals, karaoke and jukebox are rejected while rap and vocal songs pass`() {
        val seed = song("ml_seed", "Illuminati", "Dabzee, Sushin Shyam", album = "Aavesham", language = "Malayalam")
        val context = QueueRecommendationPlanner.buildContextProfile(seed, emptyList(), QueueSourceType.SINGLE_SONG)

        val candidates = listOf(
            song("bgm_1", "Marco Original Background Score", "Ravi Basrur", album = "Marco OST", language = "Malayalam"),
            song("bgm_2", "Athiradi Official Announcement Theme", "Vishnu Vijay", album = "Single", language = "Malayalam"),
            song("inst_1", "Malare (Flute Instrumental Cover)", "Flute Studio", album = "Instrumental Hits", language = "Malayalam"),
            song("inst_2", "Pavizha Mazha - Piano Version", "Piano Cover", album = "Solo Keys", language = "Malayalam"),
            song("karaoke_1", "Uyire Karaoke Track", "Karaoke Hub", language = "Malayalam"),
            song("juke_1", "Top 20 Malayalam Songs Audio Jukebox", "Muzik247", durationSeconds = 3200, language = "Malayalam"),
            song("ring_1", "Viral Malayalam Caller Tune", "Ringtone", durationSeconds = 40, language = "Malayalam"),
            song("rap_ok", "Jaada (Malayalam Rap)", "Dabzee, Baby Jean", album = "Aavesham", language = "Malayalam"),
            song("vocal_ok", "Manavaalan Thug", "Dabzee, SA", album = "Thallumaala", language = "Malayalam")
        )

        val ranked = QueueRecommendationPlanner.rankCandidates(candidates, seed, context)
        val ids = ranked.map { it.analysis.song.id }.toSet()
        assertEquals(setOf("rap_ok", "vocal_ok"), ids)

        val diags = QueueAdmissionGate.getRecentDiagnosticEntries().associateBy { it.candidateId }
        assertEquals(QueueAdmissionCode.REJECT_BGM, diags["bgm_1"]?.code)
        assertEquals(QueueAdmissionCode.REJECT_BGM, diags["bgm_2"]?.code)
        assertEquals(QueueAdmissionCode.REJECT_INSTRUMENTAL, diags["inst_1"]?.code)
        assertEquals(QueueAdmissionCode.REJECT_INSTRUMENTAL, diags["inst_2"]?.code)
        assertEquals(QueueAdmissionCode.REJECT_INSTRUMENTAL, diags["karaoke_1"]?.code)
        assertEquals(QueueAdmissionCode.REJECT_NON_MUSIC, diags["juke_1"]?.code)
    }

    @Test
    fun `untagged YouTube radio tracks are cross-verified with JioSaavn catalog or rejected if unconfirmed`() = runTest(testDispatcher) {
        // Seed comes from YouTube WITHOUT language tag ("Kiliye" from Hridayam)
        val ytSeed = song(
            id = "yt_AbCdEfGhIjK",
            title = "Kiliye (Official Video)",
            artist = "Hesham Abdul Wahab",
            language = "",
            durationSeconds = 230L,
            providerId = "youtube"
        )
        val ytProvider = mockk<YouTubeMetadataProvider> {
            coEvery { fetchRadioPage("AbCdEfGhIjK", any(), any()) } returns YtRadioPage(
                songs = listOf(
                    // Valid untagged track WITHOUT hardcoded phrase -> only admitted & enriched via JioSaavn cross-verification!
                    song("yt_11111111111", "Oru Venal Kaattu", "Shahabaz Aman", language = "", durationSeconds = 225L, providerId = "youtube"),
                    // Misattributed Hindi track on YT without tag that JioSaavn identifies as Hindi -> REJECTED!
                    song("yt_22222222222", "Apna Bana Le", "Arijit Singh", language = "", durationSeconds = 261L, providerId = "youtube"),
                    // Completely unconfirmed random video on YT -> REJECTED as UNKNOWN!
                    song("yt_33333333333", "Unknown Mystery Clip", "Some Channel", language = "", durationSeconds = 210L, providerId = "youtube")
                ),
                continuationToken = "NEXT_PAGE_1"
            )
            coEvery { searchSongs(any(), any()) } returns emptyList()
        }
        val jioSaavn = mockk<JioSaavnClient>(relaxed = true) {
            coEvery { searchSongs(match { it.contains("Kiliye", ignoreCase = true) }, any()) } returns listOf(
                jioSong("js_kiliye", "Kiliye", "Hesham Abdul Wahab", "Hridayam", "Malayalam", 230L)
            )
            coEvery { searchSongs(match { it.contains("Oru Venal Kaattu", ignoreCase = true) }, any()) } returns listOf(
                jioSong("js_venal", "Oru Venal Kaattu", "Shahabaz Aman", "Venal", "Malayalam", 225L)
            )
            coEvery { searchSongs(match { it.contains("Apna Bana Le", ignoreCase = true) }, any()) } returns listOf(
                jioSong("js_apna", "Apna Bana Le", "Arijit Singh", "Bhediya", "Hindi", 261L)
            )
            coEvery { searchSongs(match { it.contains("Unknown Mystery Clip", ignoreCase = true) }, any()) } returns emptyList()
            coEvery { searchSongs(match { !it.contains("Kiliye", ignoreCase = true) && !it.contains("Oru Venal", ignoreCase = true) && !it.contains("Apna Bana Le", ignoreCase = true) && !it.contains("Unknown Mystery", ignoreCase = true) }, any()) } returns emptyList()
        }

        val engine = QueueRecommendationEngine(ytProvider, jioSaavn, null)
        val result = engine.fetchNextRecommendedTracks(
            seedSong = ytSeed,
            sourceType = QueueSourceType.SINGLE_SONG,
            existingUpcomingSongs = emptyList(),
            recentlyPlayedSongs = listOf(ytSeed),
            excludedCanonicalKeys = emptySet(),
            dislikedSongIds = emptySet(),
            limit = 10
        )

        assertEquals(MusicLanguage.MALAYALAM, result.anchorLanguage)
        val selectedIds = result.selectedForQueue.map { it.id }
        assertTrue("Cross-verified YT Malayalam track must be admitted", "yt_11111111111" in selectedIds)
        assertFalse("Cross-verified Hindi YT track must be rejected", "yt_22222222222" in selectedIds)
        assertFalse("Unconfirmed YT track must be rejected", "yt_33333333333" in selectedIds)
        assertEquals("Malayalam", result.selectedForQueue.first { it.id == "yt_11111111111" }.language)
    }

    @Test
    fun `PlaybackEngine preserves immutable Malayalam session lock across transitions and multi-language prefs`() = runTest(testDispatcher) {
        val mlSeed = song("ml_seed", "Parayuvaan", "Sid Sriram", album = "Ishq", language = "Malayalam")
        val mlNext = song("ml_next", "Uyire", "Sid Sriram", album = "Gauthamante Radham", language = "Malayalam")
        val mlRefill = song("ml_refill", "Aaradhike", "Sooraj Santhosh", album = "Ambili", language = "Malayalam")
        val hiLeak = song("hi_leak", "Kesariya", "Arijit Singh", album = "Brahmastra", language = "Hindi")

        val capturedSeeds = mutableListOf<Song>()
        val capturedLockedLangs = mutableListOf<MusicLanguage?>()
        val fakeQueueEngine = mockk<QueueRecommendationEngine>(relaxed = true) {
            coEvery {
                fetchNextRecommendedTracks(any(), any(), any(), any(), any(), any(), any(), any())
            } coAnswers {
                val passedSeed = arg<Song>(0)
                val execCtx = kotlin.coroutines.coroutineContext[QueueSessionExecutionContext]
                capturedSeeds.add(passedSeed)
                capturedLockedLangs.add(execCtx?.lockedLanguage)
                val candidates = listOf(mlNext, mlRefill, hiLeak)
                val ctx = QueueRecommendationPlanner.buildContextProfile(
                    seedSong = passedSeed,
                    recentContextSongs = emptyList(),
                    sourceType = QueueSourceType.SINGLE_SONG,
                    lockedLanguageOverride = execCtx?.lockedLanguage
                )
                val ranked = QueueRecommendationPlanner.rankCandidates(
                    candidates = candidates,
                    seedSong = passedSeed,
                    context = ctx,
                    existingUpcomingSongs = arg(3),
                    recentlyPlayedSongs = arg(4)
                )
                QueueRecommendationResult(
                    selectedForQueue = candidates, // Intentionally include hiLeak to verify PlaybackEngine's gate blocks it too!
                    rankedPreviewPool = ranked.map { it.analysis.song },
                    anchorLanguage = ctx.anchorLanguage,
                    anchorMood = ctx.anchorMood
                )
            }
        }

        val engine = createEngine(queueEngine = fakeQueueEngine)
        try {
            engine.playSong(mlSeed, QueueSourceType.SINGLE_SONG)
            drainQueueTasks()

            // Verify PlaybackEngine gate blocked hiLeak even if upstream returned it!
            val q1Ids = engine.playerState.value.queue.map { it.id }
            assertTrue("ml_next" in q1Ids)
            assertFalse("Hindi leak must be stopped at PlaybackEngine gate", "hi_leak" in q1Ids)

            // Advance to next track -> sessionSeedSong & lockedSessionLanguage remain anchored to mlSeed!
            engine.next()
            drainQueueTasks()

            assertTrue(capturedSeeds.all { it.id == "ml_seed" })
            assertTrue(capturedLockedLangs.all { it == MusicLanguage.MALAYALAM })
        } finally {
            engine.release()
        }
    }

    @Test
    fun `snapshot restoration strips invalid off-language or BGM autoplay entries while keeping manual queue items paused`() = runTest(testDispatcher) {
        val legacySnapshotJson = """
            {
              "schemaVersion": 1,
              "sourceType": "${QueueSourceType.SINGLE_SONG.name}",
              "itemMeta": [
                {"orderIndex": 0, "tier": "${QueueItemTier.CONTEXT_TRACK.name}", "originalIndex": 0},
                {"orderIndex": 1, "tier": "${QueueItemTier.MANUAL_PLAY_NEXT.name}", "originalIndex": 1},
                {"orderIndex": 2, "tier": "${QueueItemTier.AUTOPLAY_RECOMMENDATION.name}", "originalIndex": 2},
                {"orderIndex": 3, "tier": "${QueueItemTier.AUTOPLAY_RECOMMENDATION.name}", "originalIndex": 3},
                {"orderIndex": 4, "tier": "${QueueItemTier.AUTOPLAY_RECOMMENDATION.name}", "originalIndex": 4}
              ]
            }
        """.trimIndent()

        val prefs = mockk<LofiQPreferences>(relaxed = true) {
            every { crossfadeDurationSec } returns emptyFlow()
            every { wifiAudioQuality } returns emptyFlow()
            every { mobileAudioQuality } returns emptyFlow()
            every { repeatMode } returns flowOf(PlaybackRepeatMode.OFF)
            every { shuffleEnabled } returns flowOf(false)
            every { smartAutoplayEnabled } returns flowOf(true)
            every { queueSessionMetadataJson } returns flowOf(legacySnapshotJson)
            every { wasExplicitlyStopped } returns flowOf(false)
            every { lastPlayedPositionMs } returns flowOf(15_000L)
        }
        val queueDao = mockk<QueueSnapshotDao>(relaxed = true) {
            coEvery { getSnapshotItems() } returns listOf(
                QueueSnapshotEntity("ml_cur", 0, isCurrent = true),
                QueueSnapshotEntity("manual_hi", 1, isCurrent = false),
                QueueSnapshotEntity("auto_hi_bad", 2, isCurrent = false),
                QueueSnapshotEntity("auto_bgm_bad", 3, isCurrent = false),
                QueueSnapshotEntity("auto_ml_ok", 4, isCurrent = false)
            )
            coEvery { getPersistedQueue() } returns listOf(
                entity("ml_cur", "Parayuvaan", "Sid Sriram", "Ishq", "Malayalam Hits"),
                entity("manual_hi", "Manual Hindi Song", "Arijit Singh", "Tamasha"),
                entity("auto_hi_bad", "Kesariya Hindi", "Arijit Singh", "Brahmastra"),
                entity("auto_bgm_bad", "Marco Announcement Theme", "Ravi Basrur", "Marco"),
                entity("auto_ml_ok", "Pavizha Mazha", "KS Harisankar", "Athiran Malayalam")
            )
        }

        val engine = createEngine(prefs = prefs, queueDao = queueDao, queueEngine = null)
        try {
            drainQueueTasks()
            val restored = engine.playerState.value
            assertFalse("Cold boot must always stay paused", restored.isPlaying)
            val ids = restored.queue.map { it.id }
            assertTrue("Current Malayalam track preserved", "ml_cur" in ids)
            assertTrue("Manual Play Next track preserved regardless of language", "manual_hi" in ids)
            assertTrue("Valid Malayalam autoplay track preserved", "auto_ml_ok" in ids)
            assertFalse("Cross-language Hindi autoplay leak stripped on restore", "auto_hi_bad" in ids)
            assertFalse("BGM announcement theme autoplay leak stripped on restore", "auto_bgm_bad" in ids)
        } finally {
            engine.release()
        }
    }

    @Test
    fun `explicit special-content BGM plays cleanly without triggering random autoplay filler`() = runTest(testDispatcher) {
        val bgmSeed = song("bgm_seed", "Vikram Title BGM", "Anirudh Ravichander", album = "Vikram", language = "Tamil")
        val fakeQueueEngine = mockk<QueueRecommendationEngine>(relaxed = true)
        val engine = createEngine(queueEngine = fakeQueueEngine)
        try {
            engine.playSong(bgmSeed, QueueSourceType.SINGLE_SONG)
            drainQueueTasks()

            val state = engine.playerState.value
            assertEquals(listOf("bgm_seed"), state.queue.map { it.id })
        } finally {
            engine.release()
        }
    }

    @Test
    fun `safe queue exhaustion does not pad with unconfirmed or cross-language filler when valid pool is tiny`() = runTest(testDispatcher) {
        val seed = song("ml_seed", "Aaradhike", "Sooraj Santhosh", album = "Ambili", language = "Malayalam")
        val ytProvider = mockk<YouTubeMetadataProvider> {
            coEvery { fetchRadioPage(any(), any(), any()) } returns YtRadioPage(
                songs = listOf(
                    song("yt_unconfirmed", "Random Viral Audio", "Channel X", language = "", providerId = "youtube")
                )
            )
            coEvery { searchSongs(any(), any()) } returns emptyList()
        }
        val jioSaavn = mockk<JioSaavnClient>(relaxed = true) {
            coEvery { searchSongs(any(), any()) } returns listOf(
                jioSong("js_ml_1", "Malare", "Vijay Yesudas", "Premam", "Malayalam"),
                jioSong("js_ta_1", "Munbe Vaa", "Shreya Ghoshal", "Sillunu Oru Kaadhal", "Tamil"),
                jioSong("js_hi_1", "Channa Mereya", "Arijit Singh", "Ae Dil Hai Mushkil", "Hindi")
            )
        }
        val engine = QueueRecommendationEngine(ytProvider, jioSaavn, null)
        val result = engine.fetchNextRecommendedTracks(
            seedSong = seed,
            sourceType = QueueSourceType.SINGLE_SONG,
            existingUpcomingSongs = emptyList(),
            recentlyPlayedSongs = listOf(seed),
            excludedCanonicalKeys = emptySet(),
            dislikedSongIds = emptySet(),
            limit = 12
        )

        assertEquals(listOf("js_ml_1"), result.selectedForQueue.map { it.id })
        assertEquals(listOf("js_ml_1"), result.rankedPreviewPool.map { it.id })
    }

    @Test
    fun `MusicRepository getRelatedSongs enforces QueueAdmissionGate language lock and vocal checks`() = runTest(testDispatcher) {
        val seed = song("yt_seed", "Parayuvaan", "Sid Sriram", album = "Ishq Malayalam", language = "Malayalam", providerId = "youtube")
        val ytProvider = mockk<YouTubeMetadataProvider> {
            coEvery { fetchRadioPage(any(), any(), any()) } returns YtRadioPage(
                songs = listOf(
                    song("yt_bgm", "Athiradi Announcement Theme", "Vishnu Vijay", language = "Malayalam", providerId = "youtube"),
                    song("yt_unknown", "Random Unverified Clip", "Unknown", language = "", providerId = "youtube")
                )
            )
            coEvery { fetchRadioSongs(any(), any()) } returns emptyList()
            coEvery { searchSongs(any(), any()) } returns emptyList()
        }
        val jioClient = mockk<JioSaavnClient>(relaxed = true) {
            coEvery { searchSongs(any(), any()) } returns listOf(
                jioSong("js_valid", "Jeevamshamayi", "KS Harisankar", "Theevandi", "Malayalam"),
                jioSong("js_hindi", "Kesariya", "Arijit Singh", "Brahmastra", "Hindi")
            )
        }
        val repo = MusicRepository(
            youTubeMetadataProvider = ytProvider,
            jioSaavnClient = jioClient,
            songDao = mockk<SongDao>(relaxed = true),
            dispatchers = testDispatchers
        )
        val related = withContext(testDispatchers.io) {
            repo.getRelatedSongs(seed, limit = 10)
        }
        assertEquals(listOf("js_valid"), related.map { it.id })
    }

    @Test
    fun `stale async generation does not leak into newly switched language session`() = runTest(testDispatcher) {
        val gate = CompletableDeferred<Unit>()
        val mlSeed = song("ml_seed", "Parayuvaan", "Sid Sriram", album = "Ishq", language = "Malayalam")
        val hiSeed = song("hi_seed", "Tum Hi Ho", "Arijit Singh", album = "Aashiqui 2", language = "Hindi")
        val staleMl = song("ml_stale", "Uyire", "Sid Sriram", language = "Malayalam")
        val freshHi = song("hi_fresh", "Agar Tum Saath Ho", "Arijit Singh", album = "Tamasha", language = "Hindi")

        val fakeQueueEngine = mockk<QueueRecommendationEngine>(relaxed = true) {
            coEvery {
                fetchNextRecommendedTracks(mlSeed, any(), any(), any(), any(), any(), any(), any())
            } coAnswers {
                gate.await()
                QueueRecommendationResult(listOf(staleMl), listOf(staleMl), MusicLanguage.MALAYALAM, QueueMood.ROMANTIC_MELODY)
            }
            coEvery {
                fetchNextRecommendedTracks(hiSeed, any(), any(), any(), any(), any(), any(), any())
            } returns QueueRecommendationResult(listOf(freshHi), listOf(freshHi), MusicLanguage.HINDI, QueueMood.ROMANTIC_MELODY)
        }

        val engine = createEngine(queueEngine = fakeQueueEngine)
        try {
            engine.playSong(mlSeed, QueueSourceType.SINGLE_SONG)
            drainQueueTasks()
            engine.playSong(hiSeed, QueueSourceType.SINGLE_SONG)
            drainQueueTasks()

            gate.complete(Unit)
            drainQueueTasks()

            val ids = engine.playerState.value.queue.map { it.id }
            assertFalse("ml_stale" in ids)
            assertTrue("hi_fresh" in ids)
        } finally {
            engine.release()
        }
    }

    private fun entity(
        id: String,
        title: String,
        artist: String,
        album: String,
        titleSuffix: String = ""
    ) = SongEntity(
        id = id,
        title = title,
        artist = artist,
        album = "$album $titleSuffix".trim(),
        durationSeconds = 220L,
        artworkUrl = "",
        highResArtworkUrl = "",
        sourceUrl = "",
        providerId = "jiosaavn",
        quality = AudioQuality.HIGH.name,
        addedAt = 1_000L
    )
}
