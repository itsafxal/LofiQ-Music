package com.lofiq.playback.engine

import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.lofiq.core.common.AudioRoutingManager
import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.common.NetworkQualityMonitor
import com.lofiq.core.database.dao.FavoriteDao
import com.lofiq.core.database.dao.MetadataCacheDao
import com.lofiq.core.database.dao.PlaybackHistoryDao
import com.lofiq.core.database.dao.QueueSnapshotDao
import com.lofiq.core.database.dao.SongDao
import com.lofiq.core.database.entities.CachedMetadataEntity
import com.lofiq.core.database.entities.QueueSnapshotEntity
import com.lofiq.core.database.entities.SongEntity
import com.lofiq.core.datastore.LofiQPreferences
import com.lofiq.core.model.AudioQuality
import com.lofiq.core.model.PlaybackIntent
import com.lofiq.core.model.PlaybackRepeatMode
import com.lofiq.core.model.QueueItemTier
import com.lofiq.core.model.QueueSourceType
import com.lofiq.core.model.Song
import com.lofiq.data.jiosaavn.JioSaavnClient
import com.lofiq.data.jiosaavn.JioSaavnSong
import com.lofiq.data.repository.MusicRepository
import com.lofiq.feature.home.discovery.MusicLanguage as DiscoveryLanguage
import com.lofiq.resolver.cache.ResolutionCache
import com.lofiq.resolver.core.ResolveRequest
import com.lofiq.resolver.core.ResolutionResult
import com.lofiq.resolver.core.ResolverException
import com.lofiq.resolver.core.StreamValidator
import com.lofiq.resolver.core.TrackIdentityMatcher
import com.lofiq.resolver.manager.ResolverManager
import com.lofiq.resolver.prefetch.PrefetchManager
import com.lofiq.resolver.providers.JioSaavnProviderAdapter
import com.lofiq.resolver.providers.youtube.YouTubeMetadataProvider
import com.lofiq.resolver.providers.youtube.YouTubeResolver
import com.lofiq.resolver.providers.youtube.YouTubeStreamExtractor
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class Fix22QueueAndStreamIdentityHardeningTest {

    private class FakeSlot(val name: String, val sessionId: Int) {
        val listeners = mutableListOf<Player.Listener>()
        val items = mutableListOf<MediaItem>()
        var volume: Float = 1f
        var playWhenReady: Boolean = false
        var playbackState: Int = Player.STATE_IDLE
        var isPlaying: Boolean = false
        var positionMs: Long = 0L
        var durationMs: Long = 180_000L
        var bufferedMs: Long = 30_000L
        var repeatMode: Int = Player.REPEAT_MODE_OFF
    }

    private fun createFakeExoPlayer(slot: FakeSlot): ExoPlayer {
        val handler = InvocationHandler { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.getOrNull(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "FakeExoPlayer(${slot.name})"
                "getAudioSessionId" -> slot.sessionId
                "addListener" -> {
                    val listener = args?.getOrNull(0) as? Player.Listener
                    if (listener != null && !slot.listeners.contains(listener)) slot.listeners.add(listener)
                    Unit
                }
                "removeListener" -> {
                    slot.listeners.remove(args?.getOrNull(0) as? Player.Listener)
                    Unit
                }
                "getVolume" -> slot.volume
                "setVolume" -> { slot.volume = args!![0] as Float; Unit }
                "getPlayWhenReady" -> slot.playWhenReady
                "setPlayWhenReady" -> { slot.playWhenReady = args!![0] as Boolean; Unit }
                "getPlaybackState" -> slot.playbackState
                "isPlaying" -> slot.isPlaying
                "getCurrentPosition" -> slot.positionMs
                "getDuration" -> slot.durationMs
                "getBufferedPosition" -> slot.bufferedMs
                "getMediaItemCount" -> slot.items.size
                "getCurrentMediaItem" -> slot.items.firstOrNull()
                "getRepeatMode" -> slot.repeatMode
                "setRepeatMode" -> { slot.repeatMode = args!![0] as Int; Unit }
                "setMediaItem" -> {
                    slot.items.clear()
                    slot.items.add(args!![0] as MediaItem)
                    val second = args.getOrNull(1)
                    if (second is Long) slot.positionMs = second
                    Unit
                }
                "prepare" -> {
                    slot.playbackState = Player.STATE_READY
                    slot.listeners.toList().forEach { it.onPlaybackStateChanged(Player.STATE_READY) }
                    Unit
                }
                "play" -> {
                    slot.playWhenReady = true
                    slot.isPlaying = true
                    slot.playbackState = Player.STATE_READY
                    slot.listeners.toList().forEach { it.onIsPlayingChanged(true) }
                    Unit
                }
                "pause" -> {
                    slot.playWhenReady = false
                    slot.isPlaying = false
                    slot.listeners.toList().forEach { it.onIsPlayingChanged(false) }
                    Unit
                }
                "stop" -> {
                    slot.playWhenReady = false
                    slot.isPlaying = false
                    slot.playbackState = Player.STATE_IDLE
                    slot.listeners.toList().forEach { it.onPlaybackStateChanged(Player.STATE_IDLE) }
                    Unit
                }
                "clearMediaItems" -> { slot.items.clear(); Unit }
                "seekTo" -> {
                    val pos = args?.lastOrNull() as? Long
                    if (pos != null) slot.positionMs = pos
                    Unit
                }
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    java.lang.Float.TYPE -> 0f
                    java.lang.Double.TYPE -> 0.0
                    java.lang.Short.TYPE -> 0.toShort()
                    java.lang.Byte.TYPE -> 0.toByte()
                    else -> null
                }
            }
        }
        return Proxy.newProxyInstance(
            ExoPlayer::class.java.classLoader,
            arrayOf(ExoPlayer::class.java),
            handler
        ) as ExoPlayer
    }

    private val testDispatcher = StandardTestDispatcher()
    private val testDispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = testDispatcher
        override val io: CoroutineDispatcher = testDispatcher
        override val default: CoroutineDispatcher = testDispatcher
        override val unconfined: CoroutineDispatcher = testDispatcher
    }

    private lateinit var tempDir: File
    private lateinit var slotA: FakeSlot
    private lateinit var slotB: FakeSlot
    private lateinit var playerA: ExoPlayer
    private lateinit var playerB: ExoPlayer
    private lateinit var context: Context
    private lateinit var prefs: LofiQPreferences
    private lateinit var resolverManager: ResolverManager
    private lateinit var queueSnapshotDao: QueueSnapshotDao
    private lateinit var savedMetadataJsonList: MutableList<String>
    private lateinit var queueEngineMock: QueueRecommendationEngine
    private lateinit var engine: PlaybackEngine

    private fun song(
        id: String,
        title: String = "Track $id",
        artist: String = "Artist $id",
        album: String = "Album $id",
        language: String = "",
        durationSec: Long = 220L,
        providerId: String = "jiosaavn"
    ) = Song(
        id = id,
        title = title,
        artist = artist,
        album = album,
        durationSeconds = durationSec,
        providerId = providerId,
        language = language
    )

    private fun buildEngine(
        smartAutoplay: Boolean = true,
        customPrefs: LofiQPreferences? = null,
        customSnapshotDao: QueueSnapshotDao = queueSnapshotDao,
        customResolver: ResolverManager = resolverManager,
        customQueueEngine: QueueRecommendationEngine? = queueEngineMock
    ): PlaybackEngine {
        val p = customPrefs ?: prefs
        if (customPrefs == null) {
            every { p.smartAutoplayEnabled } returns MutableStateFlow(smartAutoplay)
        }
        return PlaybackEngine(
            context = context,
            playerSlotA = playerA,
            playerSlotB = playerB,
            audioRoutingManager = mockk<AudioRoutingManager>(relaxed = true),
            resolverManager = customResolver,
            resolutionCache = mockk<ResolutionCache>(relaxed = true),
            prefetchManager = mockk<PrefetchManager>(relaxed = true),
            youTubeMetadataProvider = null,
            songDao = mockk<SongDao>(relaxed = true),
            favoriteDao = mockk<FavoriteDao>(relaxed = true),
            historyDao = mockk<PlaybackHistoryDao>(relaxed = true),
            queueSnapshotDao = customSnapshotDao,
            preferences = p,
            networkQualityMonitor = mockk<NetworkQualityMonitor>(relaxed = true).apply {
                every { getEffectiveQuality(any()) } answers { firstArg() }
            },
            lyricsRepository = null,
            dispatchers = testDispatchers,
            audioFocusManager = mockk<PlaybackAudioFocusManager>(relaxed = true).apply {
                every { requestAudioFocus() } returns true
                every { ensureAudioFocus() } returns true
                every { isAudioFocusHeld } returns true
            },
            wakeLockManager = mockk(relaxed = true),
            screenStateMonitor = mockk(relaxed = true),
            diagnosticLogger = mockk(relaxed = true),
            audioEffectsController = mockk(relaxed = true),
            queueRecommendationEngine = customQueueEngine
        )
    }

    private fun runEngineTest(vararg extras: () -> PlaybackEngine?, block: suspend TestScope.() -> Unit) =
        runTest(testDispatcher) {
            try {
                block()
            } finally {
                extras.forEach { runCatching { it()?.release() } }
                runCatching { engine.release() }
                runCurrent()
            }
        }

    @Before
    fun setup() {
        tempDir = Files.createTempDirectory("lofiq_fix22_test").toFile()
        mockkStatic(Uri::class)
        every { Uri.parse(any()) } returns mockk(relaxed = true)
        mockkStatic(Environment::class)
        every { Environment.getExternalStoragePublicDirectory(any()) } returns tempDir

        slotA = FakeSlot("A", 101)
        slotB = FakeSlot("B", 202)
        playerA = createFakeExoPlayer(slotA)
        playerB = createFakeExoPlayer(slotB)

        context = mockk(relaxed = true)
        every { context.filesDir } returns tempDir
        every { context.getExternalFilesDir(any()) } returns tempDir

        savedMetadataJsonList = mutableListOf()
        prefs = mockk(relaxed = true)
        every { prefs.repeatMode } returns MutableStateFlow(PlaybackRepeatMode.OFF)
        every { prefs.shuffleEnabled } returns MutableStateFlow(false)
        every { prefs.crossfadeDurationSec } returns MutableStateFlow(8)
        every { prefs.audioQuality } returns MutableStateFlow(AudioQuality.HIGH)
        every { prefs.wasExplicitlyStopped } returns MutableStateFlow(false)
        every { prefs.lastPlayedPositionMs } returns MutableStateFlow(0L)
        every { prefs.smartAutoplayEnabled } returns MutableStateFlow(true)
        every { prefs.queueSessionMetadataJson } returns MutableStateFlow(null)
        coEvery { prefs.saveQueueSessionMetadata(any()) } answers {
            savedMetadataJsonList.add(firstArg())
        }

        queueSnapshotDao = mockk(relaxed = true)
        coEvery { queueSnapshotDao.getSnapshotItems() } returns emptyList()

        resolverManager = mockk(relaxed = true)
        coEvery { resolverManager.resolve(any()) } answers {
            val req = firstArg<ResolveRequest>()
            ResolutionResult(
                songId = req.songId,
                streamUrl = "https://cdn.lofiq.test/${req.songId}.m4a",
                providerId = "jiosaavn",
                quality = AudioQuality.HIGH,
                bitrateKbps = 320,
                mimeType = "audio/mp4",
                resolvedTitle = req.songTitle,
                resolvedArtist = req.artistName
            )
        }

        queueEngineMock = mockk(relaxed = true)
        engine = buildEngine()
    }

    @After
    fun tearDown() {
        runCatching { engine.release() }
        unmockkStatic(Uri::class)
        unmockkStatic(Environment::class)
        tempDir.deleteRecursively()
    }

    @Test
    fun `newly resolved lockedSessionLanguage persists even when refill returns zero eligible candidates`() = runEngineTest {
        val seedUnknownMeta = song(
            id = "seed_untagged",
            title = "Koode Song",
            artist = "Unknown Indie",
            album = "Unknown",
            language = "",
            providerId = "youtube"
        )

        var callCount = 0
        val capturedLockedLangs = mutableListOf<DiscoveryLanguage?>()
        coEvery {
            queueEngineMock.fetchNextRecommendedTracks(any(), any(), any(), any(), any(), any(), any(), any())
        } coAnswers {
            val ctx = kotlin.coroutines.coroutineContext[QueueSessionExecutionContext]
            capturedLockedLangs.add(ctx?.lockedLanguage)
            callCount++
            if (callCount == 1) {
                // First refill discovers anchor language MALAYALAM but yields zero eligible tracks
                QueueRecommendationResult(
                    selectedForQueue = emptyList(),
                    rankedPreviewPool = emptyList(),
                    anchorLanguage = DiscoveryLanguage.MALAYALAM,
                    anchorMood = QueueMood.ROMANTIC_MELODY
                )
            } else {
                QueueRecommendationResult(
                    selectedForQueue = listOf(
                        song("ml1", "Malayalam Track", "KS Harisankar", "Movie A", "Malayalam")
                    ),
                    rankedPreviewPool = emptyList(),
                    anchorLanguage = DiscoveryLanguage.MALAYALAM,
                    anchorMood = QueueMood.ROMANTIC_MELODY
                )
            }
        }

        engine.playSong(seedUnknownMeta, QueueSourceType.SINGLE_SONG)
        runCurrent()

        // Even with empty selectedForQueue, snapshot metadata MUST persist MALAYALAM lock
        assertTrue(savedMetadataJsonList.isNotEmpty())
        assertTrue(
            "Expected lockedLanguageName=MALAYALAM in persisted snapshot metadata: ${savedMetadataJsonList.last()}",
            savedMetadataJsonList.last().contains("\"lockedLanguageName\":\"MALAYALAM\"")
        )
        assertEquals(1, engine.playerState.value.queue.size)

        // Trigger a later refill (e.g. toggle smart autoplay off/on) -> lockedLanguage MUST already be MALAYALAM
        engine.setSmartAutoplay(false)
        runCurrent()
        engine.setSmartAutoplay(true)
        runCurrent()

        assertTrue(capturedLockedLangs.size >= 2)
        assertNull(capturedLockedLangs[0])
        assertEquals(DiscoveryLanguage.MALAYALAM, capturedLockedLangs[1])
        assertEquals(2, engine.playerState.value.queue.size)
        assertEquals("ml1", engine.playerState.value.queue[1].id)
    }

    @Test
    fun `stale language refill from prior session cannot overwrite new session locked language`() = runEngineTest {
        val delayedFirstRefill = CompletableDeferred<QueueRecommendationResult>()
        val secondRefill = CompletableDeferred<QueueRecommendationResult>()

        coEvery {
            queueEngineMock.fetchNextRecommendedTracks(any(), any(), any(), any(), any(), any(), any(), any())
        } coAnswers {
            val seed = firstArg<Song>()
            if (seed.id == "ml_seed") delayedFirstRefill.await() else secondRefill.await()
        }

        val mlSeed = song("ml_seed", "Malayalam Seed", "Artist A", "Album A", "Malayalam")
        val taSeed = song("ta_seed", "Tamil Seed", "Artist B", "Album B", "Tamil")

        engine.playSong(mlSeed, QueueSourceType.SINGLE_SONG)
        runCurrent()

        engine.playSong(taSeed, QueueSourceType.SINGLE_SONG)
        runCurrent()

        // Complete the stale Malayalam refill AFTER Tamil session started -> must be discarded!
        delayedFirstRefill.complete(
            QueueRecommendationResult(
                selectedForQueue = listOf(song("ml_late", "Late ML", "Artist A", "Album A", "Malayalam")),
                rankedPreviewPool = emptyList(),
                anchorLanguage = DiscoveryLanguage.MALAYALAM,
                anchorMood = QueueMood.NEUTRAL
            )
        )
        runCurrent()

        secondRefill.complete(
            QueueRecommendationResult(
                selectedForQueue = listOf(song("ta_ok", "Valid Tamil", "Artist B", "Album B", "Tamil")),
                rankedPreviewPool = emptyList(),
                anchorLanguage = DiscoveryLanguage.TAMIL,
                anchorMood = QueueMood.NEUTRAL
            )
        )
        runCurrent()

        val queueIds = engine.playerState.value.queue.map { it.id }
        assertTrue(queueIds.contains("ta_seed"))
        assertTrue(queueIds.contains("ta_ok"))
        assertFalse("Stale Malayalam refill must never enter Tamil session queue", queueIds.contains("ml_late"))
    }

    @Test
    fun `QueueRecommendationEngine resolveYouTubeVideoId rejects unmatched fallback instead of seeding wrong radio`() = runEngineTest {
        val ytProvider = mockk<YouTubeMetadataProvider>(relaxed = true)
        val saavnClient = mockk<JioSaavnClient>(relaxed = true)

        val seed = song(
            id = "js_seed_ml",
            title = "Parayuvaan",
            artist = "Sid Sriram",
            album = "Ishq",
            language = "Malayalam",
            durationSec = 266L,
            providerId = "jiosaavn"
        )
        // YouTube search returns unrelated song + wrong language/BGM version only
        coEvery { ytProvider.searchSongs(any(), any()) } returns listOf(
            Song(id = "bad_vid_1234", title = "Totally Unrelated Hindi Remix", artist = "DJ Random", providerId = "youtube", language = "Hindi"),
            Song(id = "bad_bgm_5678", title = "Parayuvaan BGM Score", artist = "Random Channel", providerId = "youtube")
        )
        coEvery { saavnClient.searchSongs(any(), any()) } returns emptyList()

        val realQueueEngine = QueueRecommendationEngine(ytProvider, saavnClient, preferences = null)
        val result = realQueueEngine.fetchNextRecommendedTracks(
            seedSong = seed,
            sourceType = QueueSourceType.SINGLE_SONG,
            existingUpcomingSongs = emptyList(),
            recentlyPlayedSongs = listOf(seed),
            excludedCanonicalKeys = emptySet(),
            dislikedSongIds = emptySet(),
            limit = 10
        )

        // CRITICAL: fetchRadioPage must NEVER be called with an unverified firstOrNull video ID!
        coVerify(exactly = 0) { ytProvider.fetchRadioPage(any(), any(), any()) }
        assertTrue(result.selectedForQueue.isEmpty())
    }

    @Test
    fun `YouTubeResolver resolves yt_-prefixed direct media IDs directly without generic search`() = runEngineTest {
        val ytMeta = mockk<YouTubeMetadataProvider>(relaxed = true)
        val ytExtractor = mockk<YouTubeStreamExtractor>()
        val validator = mockk<StreamValidator>()
        coEvery { validator.validateStream(any(), any()) } returns true
        coEvery { ytExtractor.extractAudioStream(match { it.songId == "dQw4w9WgXcQ" }) } returns ResolutionResult(
            songId = "dQw4w9WgXcQ",
            streamUrl = "https://cdn.lofiq.test/direct_yt.m4a",
            mimeType = "audio/mp4",
            bitrateKbps = 128,
            providerId = "youtube"
        )

        val resolver = YouTubeResolver(ytMeta, ytExtractor, validator)
        val res = resolver.resolve(
            ResolveRequest(
                songId = "yt_dQw4w9WgXcQ",
                songTitle = "Selected Track",
                artistName = "Artist",
                language = "Malayalam"
            )
        )

        assertEquals("https://cdn.lofiq.test/direct_yt.m4a", res.streamUrl)
        coVerify(exactly = 0) { ytMeta.searchSongs(any(), any()) }
    }

    @Test
    fun `TrackIdentityMatcher and JioSaavnProviderAdapter reject title-only, artist, duration, language, BGM, and instrumental mismatches while accepting verified equivalent`() = runEngineTest {
        // 1. Symmetric single-word candidate title mismatch ("Tere" vs "Tere Bina")
        val singleTokenEval = TrackIdentityMatcher.evaluate(
            requestedTitle = "Tere Bina",
            requestedArtist = "A.R. Rahman",
            requestedDurationSec = 309,
            candidate = TrackIdentityMatcher.CandidateTrack(
                providerId = "youtube",
                providerTrackId = "x1",
                title = "Tere",
                artist = "A.R. Rahman",
                durationSeconds = 300
            )
        )
        assertFalse(singleTokenEval.isAccepted)

        // 2. BGM, instrumental, artist conflict, duration mismatch, and language conflict rejections
        assertFalse(
            TrackIdentityMatcher.evaluate(
                requestedTitle = "Illuminati",
                requestedArtist = "Dabzee, Sushin Shyam",
                requestedDurationSec = 212,
                requestedLanguage = "Malayalam",
                candidate = TrackIdentityMatcher.CandidateTrack(
                    providerId = "youtube",
                    providerTrackId = "v1",
                    title = "Illuminati BGM Theme",
                    artist = "Sushin Shyam",
                    durationSeconds = 210
                )
            ).isAccepted
        )
        assertFalse(
            TrackIdentityMatcher.evaluate(
                requestedTitle = "Illuminati",
                requestedArtist = "Dabzee",
                requestedDurationSec = 212,
                requestedLanguage = "Malayalam",
                candidate = TrackIdentityMatcher.CandidateTrack(
                    providerId = "youtube",
                    providerTrackId = "v2",
                    title = "Illuminati (Instrumental Version)",
                    artist = "Dabzee",
                    durationSeconds = 212
                )
            ).isAccepted
        )
        assertFalse(
            TrackIdentityMatcher.evaluate(
                requestedTitle = "Uyire",
                requestedArtist = "Sid Sriram",
                requestedDurationSec = 240,
                requestedLanguage = "Malayalam",
                candidate = TrackIdentityMatcher.CandidateTrack(
                    providerId = "jiosaavn",
                    providerTrackId = "js_hi",
                    title = "Uyire",
                    artist = "Other Singer",
                    durationSeconds = 240,
                    language = "Hindi"
                )
            ).isAccepted
        )
        assertFalse(
            TrackIdentityMatcher.evaluate(
                requestedTitle = "Kuthanthram",
                requestedArtist = "Vedan",
                requestedDurationSec = 220,
                candidate = TrackIdentityMatcher.CandidateTrack(
                    providerId = "youtube",
                    providerTrackId = "v3",
                    title = "Kuthanthram",
                    artist = "Vedan",
                    durationSeconds = 480
                )
            ).isAccepted
        )

        // 3. JioSaavnProviderAdapter rejects Hindi candidate for Malayalam request & accepts verified Malayalam match
        val saavnClient = mockk<JioSaavnClient>(relaxed = true)
        coEvery { saavnClient.searchSongs(any(), any()) } returns listOf(
            JioSaavnSong(
                id = "js_wrong_lang",
                title = "Uyire",
                artist = "Sid Sriram",
                album = "Hindi Single",
                durationSeconds = 240,
                language = "Hindi",
                encryptedMediaUrl = "enc1"
            ),
            JioSaavnSong(
                id = "js_ok_ml",
                title = "Uyire",
                artist = "Sid Sriram, M. Jayachandran",
                album = "Gauthamante Radham",
                durationSeconds = 242,
                language = "Malayalam",
                encryptedMediaUrl = "enc2"
            )
        )
        coEvery { saavnClient.resolveStreamUrl(match { it.id == "js_ok_ml" }, any()) } returns "https://saavn.lofiq.test/uyire_ml.mp4"
        coEvery { saavnClient.resolveStreamUrl(match { it.id == "js_wrong_lang" }, any()) } returns "https://saavn.lofiq.test/uyire_hi.mp4"

        val adapter = JioSaavnProviderAdapter(saavnClient, testDispatchers)
        val resolved = adapter.resolve(
            ResolveRequest(
                songId = "yt_abc12345678",
                songTitle = "Uyire",
                artistName = "Sid Sriram",
                durationSeconds = 240,
                language = "Malayalam"
            )
        )
        assertEquals("https://saavn.lofiq.test/uyire_ml.mp4", resolved.streamUrl)
        assertEquals("Uyire", resolved.resolvedTitle)
    }

    @Test
    fun `ResolutionCache and ResolverManager reject mismatched titles, legacy policy versions, and URL-expired streams while recovering cleanly`() = runEngineTest {
        val dao = mockk<MetadataCacheDao>(relaxed = true)
        val json = Json { ignoreUnknownKeys = true }
        val cache = ResolutionCache(dao, json, testDispatchers)

        // 1. Legacy pre-v6 disk entry must be rejected & deleted silently
        val legacyJson = json.encodeToString(
            ResolutionResult(
                songId = "s_legacy",
                streamUrl = "https://cdn.lofiq.test/legacy.m4a",
                mimeType = "audio/mp4",
                bitrateKbps = 320,
                providerId = "jiosaavn",
                cachePolicyVersion = 5
            )
        )
        coEvery { dao.get("res_v6_s_legacy_HIGH") } returns CachedMetadataEntity("res_v6_s_legacy_HIGH", legacyJson, 100L, 0L)
        assertNull(cache.get("s_legacy_HIGH"))
        coVerify(exactly = 1) { dao.delete("res_v6_s_legacy_HIGH") }

        // 2. Embedded YouTube expire= timestamp in past must be treated as expired
        val urlExpired = ResolutionResult(
            songId = "s_url_exp",
            streamUrl = "https://rr1---sn.googlevideo.com/videoplayback?expire=1000000000&id=abc",
            mimeType = "audio/mp4",
            bitrateKbps = 128,
            providerId = "youtube"
        )
        assertTrue(urlExpired.isExpired)
        cache.put("s_url_exp_HIGH", urlExpired)
        assertNull(cache.get("s_url_exp_HIGH"))

        // 3. ResolverManager rejects cached result whose resolvedTitle mismatches request & recovers via fresh provider resolution
        cache.put(
            "s1_HIGH",
            ResolutionResult(
                songId = "s1",
                streamUrl = "https://cdn.lofiq.test/wrong.m4a",
                mimeType = "audio/mp4",
                bitrateKbps = 320,
                providerId = "jiosaavn",
                resolvedTitle = "Completely Different Wrong Song",
                resolvedArtist = "Wrong Artist"
            )
        )
        val freshProvider = mockk<com.lofiq.resolver.providers.ProviderAdapter>(relaxed = true)
        every { freshProvider.providerId } returns "jiosaavn"
        every { freshProvider.displayName } returns "JioSaavn"
        coEvery { freshProvider.canHandle(any()) } returns true
        coEvery { freshProvider.resolve(any()) } returns ResolutionResult(
            songId = "s1",
            streamUrl = "https://cdn.lofiq.test/right.m4a",
            mimeType = "audio/mp4",
            bitrateKbps = 320,
            providerId = "jiosaavn",
            resolvedTitle = "Koode Song",
            resolvedArtist = "Right Artist"
        )
        val validator = mockk<StreamValidator>(relaxed = true)
        coEvery { validator.validateStream(any(), any()) } returns true

        val manager = ResolverManager(setOf(freshProvider), cache, validator, testDispatchers)
        val fresh = manager.resolve(
            ResolveRequest(
                songId = "s1",
                songTitle = "Koode Song",
                artistName = "Right Artist"
            )
        )
        assertEquals("https://cdn.lofiq.test/right.m4a", fresh.streamUrl)
        assertEquals("Koode Song", fresh.resolvedTitle)
    }

    @Test
    fun `snapshot restoration revalidates autoplay items while preserving manual queue and explicit playlist items`() = runEngineTest {
        val snapDao = mockk<QueueSnapshotDao>(relaxed = true)
        val seed = SongEntity("ml1", "Malayalam Seed", "Artist", "Malayalam Album", 220, "", "", "", "jiosaavn", "HIGH", 1L)
        val manualNext = SongEntity("manual_bgm", "Deliberate BGM", "Composer", "Score", 150, "", "", "", "jiosaavn", "HIGH", 1L)
        val invalidAuto = SongEntity("hi_bad", "Hindi Auto Song", "Artist", "Hindi Album", 200, "", "", "", "jiosaavn", "HIGH", 1L)
        val validAuto = SongEntity("ml2", "Malayalam Valid Song", "Artist", "Malayalam Album", 210, "", "", "", "jiosaavn", "HIGH", 1L)

        coEvery { snapDao.getSnapshotItems() } returns listOf(
            QueueSnapshotEntity("ml1", 0, true),
            QueueSnapshotEntity("manual_bgm", 1, false),
            QueueSnapshotEntity("hi_bad", 2, false),
            QueueSnapshotEntity("ml2", 3, false)
        )
        coEvery { snapDao.getPersistedQueue() } returns listOf(seed, manualNext, invalidAuto, validAuto)

        val snapshotMetaJson = Json.encodeToString(
            mapOf(
                "schemaVersion" to 2
            )
        )
        val p = mockk<LofiQPreferences>(relaxed = true)
        every { p.repeatMode } returns MutableStateFlow(PlaybackRepeatMode.OFF)
        every { p.shuffleEnabled } returns MutableStateFlow(false)
        every { p.crossfadeDurationSec } returns MutableStateFlow(8)
        every { p.audioQuality } returns MutableStateFlow(AudioQuality.HIGH)
        every { p.wasExplicitlyStopped } returns MutableStateFlow(false)
        every { p.lastPlayedPositionMs } returns MutableStateFlow(12_000L)
        every { p.smartAutoplayEnabled } returns MutableStateFlow(true)
        every { p.queueSessionMetadataJson } returns MutableStateFlow(
            """{"schemaVersion":2,"sourceType":"SINGLE_SONG","lockedLanguageName":"MALAYALAM","lockedMoodName":"NEUTRAL","isSpecialContentSession":false,"itemMeta":[{"orderIndex":0,"tier":"CONTEXT_TRACK","originalIndex":0,"addedAtMs":1},{"orderIndex":1,"tier":"MANUAL_PLAY_NEXT","originalIndex":1,"addedAtMs":2},{"orderIndex":2,"tier":"AUTOPLAY_RECOMMENDATION","originalIndex":2,"addedAtMs":3},{"orderIndex":3,"tier":"AUTOPLAY_RECOMMENDATION","originalIndex":3,"addedAtMs":4}]}"""
        )
        assertTrue(snapshotMetaJson.isNotBlank())

        val restoredEngine = buildEngine(customPrefs = p, customSnapshotDao = snapDao)
        try {
            runCurrent()
            val restoredIds = restoredEngine.playerState.value.queue.map { it.id }
            assertEquals(listOf("ml1", "manual_bgm", "ml2"), restoredIds)
            assertFalse("Invalid Hindi autoplay entry must be pruned on snapshot restore", restoredIds.contains("hi_bad"))
            assertTrue("Manual Play Next entry (even BGM) must be preserved", restoredIds.contains("manual_bgm"))
            assertFalse("Cold-boot restore must stay paused", restoredEngine.playerState.value.isPlaying)
        } finally {
            restoredEngine.release()
        }
    }

    @Test
    fun `MusicRepository getRelatedSongs and empty refill enforce deduplication, safe stop, manual queue protection, and pause during resolution`() = runEngineTest {
        // 1. MusicRepository.getRelatedSongs blocks cross-provider canonical duplicate of seed & repeated candidates
        val ytMeta = mockk<YouTubeMetadataProvider>(relaxed = true)
        val dupYoutubeSeed = song("yt_xyz12345678", "Parayuvaan", "Sid Sriram, Neha Nair", "Ishq", "Malayalam", 266L, "youtube")
        val dupSaavnCopy = song("saavn_999", "Parayuvaan", "Sid Sriram", "Ishq", "Malayalam", 266L, "jiosaavn")
        val validRel = song("saavn_1001", "Aaradhike", "Sooraj Santhosh", "Ambili", "Malayalam", 250L, "jiosaavn")

        coEvery { ytMeta.fetchRadioPage(any(), any(), any()) } returns mockk(relaxed = true) {
            every { songs } returns emptyList()
            every { continuationToken } returns null
        }
        coEvery { ytMeta.searchSongs(any(), any()) } returns emptyList()
        coEvery { ytMeta.fetchRadioSongs(any(), any()) } returns listOf(dupSaavnCopy, validRel)

        val repo = MusicRepository(
            youTubeMetadataProvider = ytMeta,
            jioSaavnClient = mockk(relaxed = true),
            songDao = mockk(relaxed = true),
            dispatchers = testDispatchers
        )
        // Exercise youtube radio fallback path returning duplicate Saavn copy + valid track
        coEvery { ytMeta.fetchRadioSongs("xyz12345678", any()) } returns listOf(dupSaavnCopy, validRel)
        val related = repo.getRelatedSongs(dupYoutubeSeed, limit = 10)
        assertEquals(listOf("saavn_1001"), related.map { it.id })
        assertFalse(related.any { it.id == "saavn_999" || it.id == dupYoutubeSeed.id })

        // 2. Manual queue + Pause during stream resolution + Crossfade identity preservation
        val delayedResolve = CompletableDeferred<ResolutionResult>()
        coEvery { resolverManager.resolve(any()) } coAnswers {
            val req = firstArg<ResolveRequest>()
            if (req.songId == "ml_slow") delayedResolve.await() else ResolutionResult(
                songId = req.songId,
                streamUrl = "https://cdn.lofiq.test/${req.songId}.m4a",
                mimeType = "audio/mp4",
                bitrateKbps = 320,
                providerId = "jiosaavn",
                resolvedTitle = req.songTitle,
                resolvedArtist = req.artistName
            )
        }
        coEvery { queueEngineMock.fetchNextRecommendedTracks(any(), any(), any(), any(), any(), any(), any(), any()) } returns
            QueueRecommendationResult(emptyList(), emptyList(), DiscoveryLanguage.MALAYALAM, QueueMood.NEUTRAL)

        engine.playSong(song("ml_slow", "Slow Malayalam", "Artist", "Album", "Malayalam"), QueueSourceType.SINGLE_SONG)
        runCurrent()
        engine.pause()
        runCurrent()
        delayedResolve.complete(
            ResolutionResult("ml_slow", "https://cdn.lofiq.test/ml_slow.m4a", "audio/mp4", 220_000L, 320, AudioQuality.HIGH, "jiosaavn")
        )
        runCurrent()
        assertFalse(slotA.isPlaying)
        assertEquals(PlaybackIntent.USER_PAUSED, engine.getPlaybackIntent())

        // Crossfade identity & manual Play Next tier preservation on active session
        val s1 = song("ml_1", "Song One", "Artist One", "Album One", "Malayalam", 60L)
        val sManual = song("hi_manual", "Manual Hindi Song", "Artist Two", "Album Two", "Hindi", 60L)
        engine.playQueue(listOf(s1), 0, QueueSourceType.SINGLE_SONG)
        runCurrent()
        engine.playNextInQueue(sManual)
        runCurrent()

        val items = engine.playerState.value.queueItems
        assertEquals(listOf("ml_1", "hi_manual"), items.map { it.song.id })
        assertEquals(QueueItemTier.MANUAL_PLAY_NEXT, items[1].tier)

        slotA.durationMs = 60_000L
        slotA.positionMs = 11_000L
        advanceTimeBy(300L)
        runCurrent()
        slotA.positionMs = 53_000L
        advanceTimeBy(8_500L)
        runCurrent()

        assertSame(playerB, engine.activePlayer)
        assertEquals("hi_manual", engine.currentSong?.id)
        assertEquals("hi_manual", slotB.items.firstOrNull()?.mediaId)
    }
}
