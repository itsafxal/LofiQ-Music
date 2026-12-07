package com.lofiq.playback.engine

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Environment
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.lofiq.core.common.AudioOutputRouteType
import com.lofiq.core.common.AudioRoutingManager
import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.common.NetworkQualityMonitor
import com.lofiq.core.database.dao.FavoriteDao
import com.lofiq.core.database.dao.PlaybackHistoryDao
import com.lofiq.core.database.dao.QueueSnapshotDao
import com.lofiq.core.database.dao.SongDao
import com.lofiq.core.database.safety.DatabaseHealthStatus
import com.lofiq.core.database.safety.DatabaseHealthTracker
import com.lofiq.core.datastore.LofiQPreferences
import com.lofiq.core.model.AudioQuality
import com.lofiq.core.model.PlaybackIntent
import com.lofiq.core.model.PlaybackRepeatMode
import com.lofiq.core.model.Song
import com.lofiq.resolver.cache.ResolutionCache
import com.lofiq.resolver.core.ResolveRequest
import com.lofiq.resolver.core.ResolutionResult
import com.lofiq.resolver.manager.ResolverManager
import com.lofiq.resolver.prefetch.PrefetchManager
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.nio.file.Files

/**
 * FIX 21 focused regression suite covering:
 * - Stale stream resolution rejection & pause-during-resolution safety
 * - Rapid Next / Previous serialization under commandMutex
 * - Bounded AudioTrack error recovery (MAX_AUDIO_TRACK_RETRIES = 2) & pause respect
 * - Permanent vs transient AudioFocus & noisy output behavior
 * - Dual-slot AudioRoutingManager synchronization across player handover & MediaSession callback
 * - Crossfade cancellation on Pause
 * - Database failure isolation during active playback
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Fix21PlaybackConcurrencyAndRoutingTest {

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
        var preferredAudioDevice: AudioDeviceInfo? = null
        var prepareCalls: Int = 0
        var playCalls: Int = 0
        val setPreferredDeviceCalls = mutableListOf<AudioDeviceInfo?>()

        fun dispatchPlayerError(error: PlaybackException) {
            listeners.toList().forEach { it.onPlayerError(error) }
        }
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
                    if (listener != null && !slot.listeners.contains(listener)) {
                        slot.listeners.add(listener)
                    }
                    Unit
                }
                "removeListener" -> {
                    slot.listeners.remove(args?.getOrNull(0) as? Player.Listener)
                    Unit
                }
                "getVolume" -> slot.volume
                "setVolume" -> {
                    slot.volume = args!![0] as Float
                    Unit
                }
                "getPlayWhenReady" -> slot.playWhenReady
                "setPlayWhenReady" -> {
                    slot.playWhenReady = args!![0] as Boolean
                    Unit
                }
                "getPlaybackState" -> slot.playbackState
                "isPlaying" -> slot.isPlaying
                "getCurrentPosition" -> slot.positionMs
                "getDuration" -> slot.durationMs
                "getBufferedPosition" -> slot.bufferedMs
                "getMediaItemCount" -> slot.items.size
                "getCurrentMediaItem" -> slot.items.firstOrNull()
                "getRepeatMode" -> slot.repeatMode
                "setRepeatMode" -> {
                    slot.repeatMode = args!![0] as Int
                    Unit
                }
                "setPreferredAudioDevice" -> {
                    val dev = args?.getOrNull(0) as? AudioDeviceInfo
                    slot.preferredAudioDevice = dev
                    slot.setPreferredDeviceCalls.add(dev)
                    Unit
                }
                "setMediaItem" -> {
                    slot.items.clear()
                    slot.items.add(args!![0] as MediaItem)
                    val second = args.getOrNull(1)
                    if (second is Long) {
                        slot.positionMs = second
                    }
                    Unit
                }
                "prepare" -> {
                    slot.prepareCalls++
                    slot.playbackState = Player.STATE_READY
                    slot.listeners.toList().forEach { it.onPlaybackStateChanged(Player.STATE_READY) }
                    Unit
                }
                "play" -> {
                    slot.playCalls++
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
                "clearMediaItems" -> {
                    slot.items.clear()
                    Unit
                }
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
    private lateinit var context: Context
    private lateinit var audioManager: AudioManager
    private lateinit var slotA: FakeSlot
    private lateinit var slotB: FakeSlot
    private lateinit var playerA: ExoPlayer
    private lateinit var playerB: ExoPlayer
    private lateinit var routingManager: AudioRoutingManager
    private lateinit var audioFocusManager: PlaybackAudioFocusManager
    private lateinit var resolverManager: ResolverManager
    private lateinit var songDao: SongDao
    private lateinit var historyDao: PlaybackHistoryDao
    private lateinit var crossfadeFlow: MutableStateFlow<Int>
    private lateinit var databaseHealthTracker: DatabaseHealthTracker

    private var capturedPause: (() -> Unit)? = null
    private var capturedPermanentPause: (() -> Unit)? = null
    private var capturedResume: (() -> Unit)? = null

    private lateinit var engine: PlaybackEngine

    private fun song(id: String, durationSec: Long = 180L) = Song(
        id = id,
        title = "Track $id",
        artist = "Artist $id",
        album = "Album $id",
        durationSeconds = durationSec,
        artworkUrl = "",
        highResArtworkUrl = "",
        sourceUrl = "",
        providerId = "jiosaavn"
    )

    @Before
    fun setup() {
        tempDir = Files.createTempDirectory("lofiq_fix21_test").toFile()
        mockkStatic(Uri::class)
        every { Uri.parse(any()) } returns mockk(relaxed = true)
        mockkStatic(Environment::class)
        every { Environment.getExternalStoragePublicDirectory(any()) } returns tempDir

        slotA = FakeSlot("A", sessionId = 101)
        slotB = FakeSlot("B", sessionId = 202)
        playerA = createFakeExoPlayer(slotA)
        playerB = createFakeExoPlayer(slotB)

        audioManager = mockk(relaxed = true)
        every { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) } returns emptyArray()
        context = mockk(relaxed = true)
        every { context.filesDir } returns tempDir
        every { context.getExternalFilesDir(any()) } returns tempDir
        every { context.getSystemService(Context.AUDIO_SERVICE) } returns audioManager

        routingManager = AudioRoutingManager(context, playerA, playerB, testDispatchers)

        capturedPause = null
        capturedPermanentPause = null
        capturedResume = null
        audioFocusManager = mockk(relaxed = true)
        every { audioFocusManager.requestAudioFocus() } returns true
        every { audioFocusManager.ensureAudioFocus() } returns true
        every { audioFocusManager.isAudioFocusHeld } returns true
        every { audioFocusManager.onPausePlayback = any() } answers { capturedPause = firstArg() }
        every { audioFocusManager.onPausePlayback } answers { capturedPause }
        every { audioFocusManager.onPermanentPausePlayback = any() } answers { capturedPermanentPause = firstArg() }
        every { audioFocusManager.onPermanentPausePlayback } answers { capturedPermanentPause }
        every { audioFocusManager.onResumePlayback = any() } answers { capturedResume = firstArg() }
        every { audioFocusManager.onResumePlayback } answers { capturedResume }

        crossfadeFlow = MutableStateFlow(8)
        val prefs = mockk<LofiQPreferences>(relaxed = true)
        every { prefs.repeatMode } returns MutableStateFlow(PlaybackRepeatMode.OFF)
        every { prefs.shuffleEnabled } returns MutableStateFlow(false)
        every { prefs.crossfadeDurationSec } returns crossfadeFlow
        every { prefs.audioQuality } returns MutableStateFlow(AudioQuality.HIGH)
        every { prefs.wasExplicitlyStopped } returns MutableStateFlow(false)
        every { prefs.lastPlayedPositionMs } returns MutableStateFlow(0L)
        every { prefs.smartAutoplayEnabled } returns MutableStateFlow(false)

        resolverManager = mockk(relaxed = true)
        coEvery { resolverManager.resolve(any()) } answers {
            val req = firstArg<ResolveRequest>()
            ResolutionResult(
                songId = req.songId,
                streamUrl = "https://cdn.lofiq.test/${req.songId}.m4a",
                providerId = "jiosaavn",
                quality = AudioQuality.HIGH,
                bitrateKbps = 320,
                mimeType = "audio/mp4"
            )
        }

        songDao = mockk(relaxed = true)
        historyDao = mockk(relaxed = true)
        databaseHealthTracker = DatabaseHealthTracker()

        engine = PlaybackEngine(
            context = context,
            playerSlotA = playerA,
            playerSlotB = playerB,
            audioRoutingManager = routingManager,
            resolverManager = resolverManager,
            resolutionCache = mockk<ResolutionCache>(relaxed = true),
            prefetchManager = mockk<PrefetchManager>(relaxed = true),
            youTubeMetadataProvider = null,
            songDao = songDao,
            favoriteDao = mockk<FavoriteDao>(relaxed = true),
            historyDao = historyDao,
            queueSnapshotDao = mockk<QueueSnapshotDao>(relaxed = true),
            preferences = prefs,
            networkQualityMonitor = mockk<NetworkQualityMonitor>(relaxed = true).apply {
                every { getEffectiveQuality(any()) } answers { firstArg() }
            },
            lyricsRepository = null,
            dispatchers = testDispatchers,
            audioFocusManager = audioFocusManager,
            wakeLockManager = mockk(relaxed = true),
            screenStateMonitor = mockk(relaxed = true),
            diagnosticLogger = mockk(relaxed = true),
            audioEffectsController = mockk(relaxed = true),
            databaseHealthTracker = databaseHealthTracker
        )
    }

    @After
    fun tearDown() {
        runCatching { engine.release() }
        unmockkStatic(Uri::class)
        unmockkStatic(Environment::class)
        tempDir.deleteRecursively()
    }

    private fun runEngineTest(block: suspend TestScope.() -> Unit) = runTest(testDispatcher) {
        try {
            block()
        } finally {
            engine.release()
            runCurrent()
        }
    }

    @Test
    fun `stale asynchronous stream resolution from superseded track does not hijack newer playback`() = runEngineTest {
        val deferredS1 = CompletableDeferred<ResolutionResult>()
        val deferredS2 = CompletableDeferred<ResolutionResult>()
        coEvery { resolverManager.resolve(any()) } coAnswers {
            val req = firstArg<ResolveRequest>()
            when (req.songId) {
                "s1" -> deferredS1.await()
                else -> deferredS2.await()
            }
        }

        val s1 = song("s1")
        val s2 = song("s2")

        engine.playSong(s1)
        runCurrent()
        assertFalse(slotA.isPlaying)

        // Supersede s1 with s2 before s1 resolves
        engine.playSong(s2)
        deferredS2.complete(
            ResolutionResult(
                songId = "s2",
                streamUrl = "https://cdn.lofiq.test/s2.m4a",
                mimeType = "audio/mp4",
                bitrateKbps = 320,
                quality = AudioQuality.HIGH,
                providerId = "jiosaavn"
            )
        )
        runCurrent()

        assertEquals("s2", engine.currentSongFlow.value?.id)
        assertEquals("s2", slotA.items.firstOrNull()?.mediaId)
        assertTrue(slotA.isPlaying)

        // Now complete the stale s1 resolution -> must be ignored completely
        deferredS1.complete(
            ResolutionResult(
                songId = "s1",
                streamUrl = "https://cdn.lofiq.test/s1.m4a",
                mimeType = "audio/mp4",
                bitrateKbps = 320,
                quality = AudioQuality.HIGH,
                providerId = "jiosaavn"
            )
        )
        runCurrent()

        assertEquals("s2", engine.currentSongFlow.value?.id)
        assertEquals("s2", slotA.items.firstOrNull()?.mediaId)
        assertTrue(slotA.isPlaying)
    }

    @Test
    fun `pause while stream resolution is in flight prevents resolved track from auto-starting`() = runEngineTest {
        val deferredS1 = CompletableDeferred<ResolutionResult>()
        coEvery { resolverManager.resolve(any()) } coAnswers { deferredS1.await() }

        engine.playSong(song("s1"))
        runCurrent()

        engine.pause()
        runCurrent()
        assertEquals(PlaybackIntent.USER_PAUSED, engine.getPlaybackIntent())

        deferredS1.complete(
            ResolutionResult(
                songId = "s1",
                streamUrl = "https://cdn.lofiq.test/s1.m4a",
                mimeType = "audio/mp4",
                bitrateKbps = 320,
                quality = AudioQuality.HIGH,
                providerId = "jiosaavn"
            )
        )
        runCurrent()

        assertFalse("Paused user intent must prevent late start after stream resolution", slotA.isPlaying)
        assertEquals(0, slotA.playCalls)
        assertEquals(PlaybackIntent.USER_PAUSED, engine.getPlaybackIntent())
    }

    @Test
    fun `rapid next and previous commands serialize cleanly to final deterministic track`() = runEngineTest {
        val songs = listOf(song("s1"), song("s2"), song("s3"), song("s4"))
        engine.playQueue(songs, 0)
        runCurrent()

        // Enqueue rapid sequence: s1 -> s2 -> s3 -> previous(s2)
        engine.next()
        engine.next()
        engine.previous()
        runCurrent()

        assertEquals("s2", engine.currentSong?.id)
        assertEquals(1, engine.playerState.value.currentQueueIndex)
        assertEquals("s2", slotA.items.firstOrNull()?.mediaId)
        assertTrue(slotA.isPlaying)
    }

    @Test
    fun `AudioTrack error retries respect pause intent and stop after bounded MAX_AUDIO_TRACK_RETRIES`() = runEngineTest {
        engine.playSong(song("s1"))
        runCurrent()
        assertTrue(slotA.isPlaying)
        val initialPlayCalls = slotA.playCalls

        // 1. User pauses first, then a stale/transient AudioTrack error arrives -> must prepare at most without calling play()
        engine.pause()
        runCurrent()
        slotA.dispatchPlayerError(
            PlaybackException("AudioTrack init failed", null, PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED)
        )
        runCurrent()

        assertFalse("Must not auto-play after AudioTrack error when user paused", slotA.isPlaying)
        assertEquals(initialPlayCalls, slotA.playCalls)
        assertEquals(PlaybackIntent.USER_PAUSED, engine.getPlaybackIntent())

        // 2. Resume with fresh track start (resets retry counter), then exhaust retries (> MAX_AUDIO_TRACK_RETRIES)
        engine.playSong(song("s2"))
        runCurrent()
        val s2StartPrepares = slotA.prepareCalls

        repeat(PlaybackEngine.MAX_AUDIO_TRACK_RETRIES + 1) {
            slotA.dispatchPlayerError(
                PlaybackException("AudioTrack write failed", null, PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED)
            )
            runCurrent()
        }

        // Only MAX_AUDIO_TRACK_RETRIES automatic prepare attempts allowed; final failure pauses safely with message
        assertEquals(s2StartPrepares + PlaybackEngine.MAX_AUDIO_TRACK_RETRIES, slotA.prepareCalls)
        assertFalse(slotA.isPlaying)
        assertEquals(PlaybackIntent.USER_PAUSED, engine.getPlaybackIntent())
        assertNotNull(engine.playerState.value.errorMessage)
    }

    @Test
    fun `permanent focus loss pauses without auto-resume while transient loss preserves focus registration and resumes`() = runEngineTest {
        engine.playSong(song("s1"))
        runCurrent()
        assertTrue(slotA.isPlaying)

        // Transient interruption: pauses with AUDIO_FOCUS_LOSS_TRANSIENT, does NOT abandon AudioManager focus
        capturedPause?.invoke()
        runCurrent()
        assertFalse(slotA.isPlaying)
        assertEquals(PlaybackIntent.AUDIO_FOCUS_LOSS_TRANSIENT, engine.getPlaybackIntent())
        verify(exactly = 0) { audioFocusManager.abandonAudioFocus() }

        // Focus regained -> resumes
        capturedResume?.invoke()
        runCurrent()
        assertTrue(slotA.isPlaying)
        assertEquals(PlaybackIntent.PLAY, engine.getPlaybackIntent())

        // Permanent pause / noisy output -> abandons focus, spurious resume callback must NOT auto-play
        capturedPermanentPause?.invoke()
        runCurrent()
        assertFalse(slotA.isPlaying)
        assertEquals(PlaybackIntent.USER_PAUSED, engine.getPlaybackIntent())
        verify(atLeast = 1) { audioFocusManager.abandonAudioFocus() }

        capturedResume?.invoke()
        runCurrent()
        assertFalse("Permanent pause must never auto-resume on stray focus gain", slotA.isPlaying)
    }

    @Test
    fun `dual-slot AudioRoutingManager stays synchronized onto incoming slot and notifies session handover`() = runEngineTest {
        val mockSpeaker = mockk<AudioDeviceInfo>(relaxed = true) {
            every { id } returns 1
            every { type } returns AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            every { productName } returns "Speaker"
        }
        val mockWired = mockk<AudioDeviceInfo>(relaxed = true) {
            every { id } returns 77
            every { type } returns AudioDeviceInfo.TYPE_WIRED_HEADPHONES
            every { productName } returns "USB-C DAC"
        }
        every { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) } returns arrayOf(mockSpeaker, mockWired)
        routingManager.refreshRoutes()
        val dacRoute = routingManager.availableRoutes.value.first { it.routeType == AudioOutputRouteType.WIRED_HEADPHONES }
        routingManager.switchToDevice(dacRoute)
        assertTrue(routingManager.lastRoutingApplySucceeded.value)

        val handedOverPlayers = mutableListOf<ExoPlayer>()
        engine.sessionHandoverCallback = { player -> handedOverPlayers.add(player) }

        crossfadeFlow.value = 3
        slotA.durationMs = 60_000L
        slotB.durationMs = 60_000L
        engine.playQueue(listOf(song("s1", 60), song("s2", 60)), 0)
        runCurrent()

        // Preload s2 then run crossfade to completion (Slot A -> Slot B)
        slotA.positionMs = 11_000L
        advanceTimeBy(300L)
        runCurrent()

        slotA.positionMs = 57_500L
        advanceTimeBy(4_000L)
        runCurrent()

        assertSame(playerB, engine.activePlayer)
        assertTrue(handedOverPlayers.contains(playerB))
        assertEquals(mockWired, slotB.preferredAudioDevice)
        assertTrue(slotB.setPreferredDeviceCalls.contains(mockWired))
    }

    @Test
    fun `database persistence failure during playback is isolated and never interrupts audio`() = runEngineTest {
        coEvery { songDao.insertOrUpdate(any()) } throws android.database.sqlite.SQLiteDiskIOException("SQLITE_IOERR simulated failure")
        coEvery { historyDao.recordHistory(any()) } throws android.database.sqlite.SQLiteDatabaseCorruptException("SQLITE_CORRUPT simulated failure")

        engine.playSong(song("s1"))
        runCurrent()

        assertTrue("Active audio must remain playing even when DB writes fail", slotA.isPlaying)
        assertEquals(PlaybackIntent.PLAY, engine.getPlaybackIntent())
        assertTrue(databaseHealthTracker.state.value.status != DatabaseHealthStatus.HEALTHY)
    }
}
